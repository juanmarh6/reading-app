package com.example.readingapp.data

import android.graphics.BitmapFactory
import android.text.Html
import com.example.readingapp.EpubMetadata
import org.w3c.dom.Element
import java.io.File
import java.io.FileOutputStream
import org.xml.sax.InputSource
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

object EpubBookParser {
    private const val DC_NS = "http://purl.org/dc/elements/1.1/"

    /**
     * Strictly validates that [file] is a well-formed EPUB package: a readable ZIP
     * with a valid OCF `META-INF/container.xml` that declares a package document
     * actually present in the archive, and that package document is well-formed XML.
     *
     * Throws [IllegalArgumentException] when any of those checks fail. Parser
     * fallback (see [metadata]) is not validation: it intentionally tolerates a
     * bare ZIP, so callers must gate permanent import on this function.
     */
    fun requireValidEpub(file: File) {
        require(file.isFile) { "EPUB is not a regular file" }
        val zip = try {
            ZipFile(file)
        } catch (e: java.util.zip.ZipException) {
            throw IllegalArgumentException("not a valid ZIP archive", e)
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("unreadable EPUB archive", e)
        }
        zip.use { archive ->
            val containerEntry = archive.getEntry("META-INF/container.xml")
                ?: throw IllegalArgumentException("missing META-INF/container.xml")
            val containerDoc = runCatching {
                archive.getInputStream(containerEntry).use { secureBuilder().parse(it) }
            }.getOrElse { throw IllegalArgumentException("malformed OCF container.xml", it) }
            val fullPath = (0 until containerDoc.getElementsByTagNameNS("*", "rootfile").length)
                .mapNotNull { containerDoc.getElementsByTagNameNS("*", "rootfile").item(it) as? Element }
                .mapNotNull { it.getAttribute("full-path").takeIf(String::isNotBlank) }
                .firstOrNull()
                ?: throw IllegalArgumentException("container.xml declares no package document")
            val packagePath = resolveInsidePackage("", fullPath)
                ?: throw IllegalArgumentException("invalid package document path")
            val packageEntry = archive.getEntry(packagePath)
                ?: throw IllegalArgumentException("package document missing from archive")
            val packageDoc = runCatching {
                archive.getInputStream(packageEntry).use { secureBuilder().parse(it) }
            }.getOrElse { throw IllegalArgumentException("malformed package document", it) }
            require(packageDoc.documentElement != null) { "empty package document" }
        }
    }

    fun metadata(file: File): EpubMetadata = ZipFile(file).use { zip ->
        val opfPath = packagePath(zip) ?: return@use EpubMetadata(file.nameWithoutExtension, "", null, null)
        val document = parse(zip, opfPath) ?: return@use EpubMetadata(file.nameWithoutExtension, "", null, null)
        val root = document.documentElement
        val items = root.getElementsByTagNameNS("*", "item")
        val byId = (0 until items.length).mapNotNull { items.item(it) as? Element }.associateBy { it.getAttribute("id") }
        val coverItem = (0 until items.length).mapNotNull { items.item(it) as? Element }
            .firstOrNull { it.getAttribute("properties").split(Regex("\\s+")).contains("cover-image") }
        val metaNodes = root.getElementsByTagNameNS("*", "meta")
        val legacyCoverId = (0 until metaNodes.length).mapNotNull { metaNodes.item(it) as? Element }
            .firstOrNull { it.getAttribute("name").equals("cover", true) }?.getAttribute("content")
        val cover = coverItem ?: byId[legacyCoverId]
        val coverPath = cover?.getAttribute("href")?.let { resolveInsidePackage(opfPath, it) }
            ?.let { extractImage(zip, it, file) }
        val title = root.getElementsByTagNameNS(DC_NS, "title").item(0)?.textContent?.trim().orEmpty()
        val creator = root.getElementsByTagNameNS(DC_NS, "creator").item(0)?.textContent?.trim().orEmpty()
        val identifiers = root.getElementsByTagNameNS(DC_NS, "identifier")
        val isbn = (0 until identifiers.length).mapNotNull { identifiers.item(it) as? Element }
            .mapNotNull { element -> element.textContent?.filter(Char::isLetterOrDigit)?.takeIf { normalized ->
                normalized.matches(Regex("(?:[0-9]{9}[0-9Xx]|[0-9]{13})"))
            } }.firstOrNull()
        EpubMetadata(title.ifBlank { file.nameWithoutExtension }, creator, coverPath, isbn)
    }

    fun chapters(file: File): List<String> = ZipFile(file).use { zip ->
        val opfPath = packagePath(zip) ?: return@use emptyList()
        val document = parse(zip, opfPath) ?: return@use emptyList()
        val root = document.documentElement
        val items = root.getElementsByTagNameNS("*", "item")
        val paths = (0 until items.length).mapNotNull { items.item(it) as? Element }.associate { it.getAttribute("id") to it.getAttribute("href") }
        val refs = root.getElementsByTagNameNS("*", "itemref")
        (0 until refs.length).mapNotNull { refs.item(it) as? Element }
            .mapNotNull { paths[it.getAttribute("idref")] }
            .mapNotNull { resolveInsidePackage(opfPath, it) }
            .mapNotNull { path -> zip.getEntry(path)?.let { entry -> zip.getInputStream(entry).bufferedReader().use { Html.fromHtml(it.readText(), Html.FROM_HTML_MODE_COMPACT).toString().trim() } } }
            .filter(String::isNotBlank)
    }

    private fun packagePath(zip: ZipFile): String? {
        val container = zip.getEntry("META-INF/container.xml") ?: return null
        val doc = zip.getInputStream(container).use { secureBuilder().parse(it) }
        val roots = doc.getElementsByTagNameNS("*", "rootfile")
        val path = (0 until roots.length).mapNotNull { roots.item(it) as? Element }.firstOrNull()?.getAttribute("full-path")
        return path?.let { resolveInsidePackage("", it) }?.takeIf { zip.getEntry(it) != null }
    }

    private fun parse(zip: ZipFile, path: String) = runCatching {
        zip.getInputStream(zip.getEntry(path)).use { secureBuilder().parse(it) }
    }.getOrNull()

    private fun secureBuilder() = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }.newDocumentBuilder().apply {
        setEntityResolver { _, _ -> InputSource(java.io.StringReader("")) }
    }

    private fun resolveInsidePackage(baseFile: String, href: String): String? = runCatching {
        val decoded = java.net.URLDecoder.decode(href.substringBefore('#').substringBefore('?'), Charsets.UTF_8.name())
        require(!decoded.startsWith('/') && !decoded.contains('\\'))
        val base = baseFile.substringBeforeLast('/', "")
        val normalized = java.nio.file.Paths.get(if (base.isEmpty()) decoded else "$base/$decoded").normalize()
        require(!normalized.isAbsolute && normalized.none { it.toString() == ".." })
        normalized.toString()
    }.getOrNull()

    private fun extractImage(zip: ZipFile, path: String, source: File): String? = runCatching {
        val entry = zip.getEntry(path) ?: return null
        require(entry.size in 1..(12L * 1024 * 1024))
        val target = File(source.parentFile, "${source.nameWithoutExtension}-cover.${path.substringAfterLast('.', "img")}")
        val bytes = zip.getInputStream(entry).use { it.readNBytes(12 * 1024 * 1024 + 1) }
        require(bytes.size in 1..(12 * 1024 * 1024))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0)
        FileOutputStream(target).use { it.write(bytes) }
        target.absolutePath
    }.onFailure { android.util.Log.w("ReadingMetadata", "bookId=${source.nameWithoutExtension} reason=cover_extract_invalid") }.getOrNull()
}
