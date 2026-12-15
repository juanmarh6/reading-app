package com.example.readingapp.data

import com.example.readingapp.Book
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalBookImporterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun validEpubImportSucceedsPreservesFileExtractsMetadataAndPersistsOnce() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        val epubBytes = buildValidEpubBytes(
            title = "The Dispossessed",
            author = "Ursula K. Le Guin",
            isbn = "9780061054884",
        )
        val persisted = mutableListOf<Book>()

        val imported = LocalBookImporter.import(
            targetDir = targetDir,
            displayName = "dispossessed.epub",
            mimeType = "application/epub+zip",
            openStream = { ByteArrayInputStream(epubBytes) },
            persist = { persisted += it },
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "epub-valid-1" },
        )

        assertEquals(1, persisted.size)
        assertEquals(imported, persisted.single())
        assertEquals("epub-valid-1", imported.id)
        assertEquals("The Dispossessed", imported.title)
        assertEquals("Ursula K. Le Guin", imported.author)
        assertEquals("9780061054884", imported.isbn)
        assertEquals("epub", imported.format)
        val permanentFile = File(imported.filePath)
        assertTrue(permanentFile.isFile)
        assertEquals(targetDir.canonicalFile, permanentFile.parentFile?.canonicalFile)
        assertArrayEquals(epubBytes, permanentFile.readBytes())
    }

    @Test
    fun malformedZipAndInvalidEpubFailClosedWithoutLeftoverFiles() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        var persistCalls = 0

        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "broken.epub",
                mimeType = "application/epub+zip",
                openStream = { ByteArrayInputStream("not a zip archive".toByteArray(Charsets.UTF_8)) },
                persist = { persistCalls++ },
                ioDispatcher = Dispatchers.Unconfined,
                idGenerator = { "epub-not-zip" },
            )
            fail("Expected malformed non-ZIP EPUB to fail")
        } catch (_: IllegalArgumentException) {
            // Expected fail-closed validation failure.
        }

        val bareZip = buildZipBytes("chapter1.xhtml" to "<html/>")
        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "bare.epub",
                mimeType = "application/zip",
                openStream = { ByteArrayInputStream(bareZip) },
                persist = { persistCalls++ },
                ioDispatcher = Dispatchers.Unconfined,
                idGenerator = { "epub-bare-zip" },
            )
            fail("Expected bare ZIP without container.xml to fail")
        } catch (_: IllegalArgumentException) {
            // Expected fail-closed validation failure.
        }

        assertEquals(0, persistCalls)
        assertTrue("Expected zero leftover files in targetDir", targetDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun epubMetadataFailureAfterCoverExtractionCleansUpBookAndCover() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        val epubBytes = buildValidEpubBytes(title = "Parse Failure", author = "Author")
        var persistCalls = 0

        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "parse-fail.epub",
                mimeType = "application/epub+zip",
                openStream = { ByteArrayInputStream(epubBytes) },
                persist = { persistCalls++ },
                ioDispatcher = Dispatchers.Unconfined,
                parseEpubMetadata = { file ->
                    File(file.parentFile, "${file.nameWithoutExtension}-cover.jpg").writeBytes(byteArrayOf(1, 2, 3))
                    throw IOException("corrupt package metadata")
                },
                idGenerator = { "epub-parse-fail" },
            )
            fail("Expected metadata parsing failure to propagate")
        } catch (e: IOException) {
            assertEquals("corrupt package metadata", e.message)
        }

        assertEquals(0, persistCalls)
        assertTrue("Expected zero leftover files/covers in targetDir", targetDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun persistFailureOnValidEpubDeletesPermanentFileAndExtractedCover() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        val existingUnrelated = File(targetDir, "existing-book.epub").apply { writeText("keep") }
        val epubBytes = buildValidEpubBytes(title = "Persist Failure", author = "Author")
        var createdCover: File? = null
        var createdBookFile: File? = null

        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "persist-fail.epub",
                mimeType = "application/epub+zip",
                openStream = { ByteArrayInputStream(epubBytes) },
                persist = { book ->
                    createdBookFile = File(book.filePath)
                    assertTrue(createdBookFile!!.isFile)
                    assertTrue(createdCover!!.isFile)
                    throw IllegalStateException("DAO write failed")
                },
                ioDispatcher = Dispatchers.Unconfined,
                parseEpubMetadata = { file ->
                    val parsed = EpubBookParser.metadata(file)
                    val cover = File(file.parentFile, "${file.nameWithoutExtension}-cover.png")
                    cover.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
                    createdCover = cover
                    parsed.copy(coverPath = cover.absolutePath)
                },
                idGenerator = { "epub-dao-fail" },
            )
            fail("Expected persist failure to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("DAO write failed", e.message)
        }

        assertFalse("Permanent EPUB should be deleted", createdBookFile!!.exists())
        assertFalse("Extracted cover should be deleted", createdCover!!.exists())
        assertEquals(listOf(existingUnrelated.name), targetDir.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun cancellationDuringPersistCleansUpPermanentEpubAndCoverAndRethrows() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        val epubBytes = buildValidEpubBytes(title = "Cancelled Book", author = "Author")
        val persistEntered = CompletableDeferred<Unit>()
        val holdPersist = CompletableDeferred<Unit>()
        var createdBookFile: File? = null
        var createdCover: File? = null
        var caughtCancellation: CancellationException? = null

        val job = launch(Dispatchers.Default) {
            try {
                LocalBookImporter.import(
                    targetDir = targetDir,
                    displayName = "cancelled.epub",
                    mimeType = "application/epub+zip",
                    openStream = { ByteArrayInputStream(epubBytes) },
                    persist = { book ->
                        createdBookFile = File(book.filePath)
                        persistEntered.complete(Unit)
                        holdPersist.await()
                    },
                    ioDispatcher = Dispatchers.IO,
                    parseEpubMetadata = { file ->
                        val parsed = EpubBookParser.metadata(file)
                        val cover = File(file.parentFile, "${file.nameWithoutExtension}-cover.png")
                        cover.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
                        createdCover = cover
                        parsed.copy(coverPath = cover.absolutePath)
                    },
                    idGenerator = { "epub-cancel-1" },
                )
            } catch (c: CancellationException) {
                caughtCancellation = c
                throw c
            }
        }

        persistEntered.await()
        assertTrue(createdBookFile!!.isFile)
        assertTrue(createdCover!!.isFile)
        job.cancel()
        job.join()

        assertTrue("Expected CancellationException to be rethrown", caughtCancellation != null)
        assertFalse("Permanent EPUB should be deleted on cancellation", createdBookFile!!.exists())
        assertFalse("Extracted cover should be deleted on cancellation", createdCover!!.exists())
        assertTrue("Expected zero orphan files in targetDir", targetDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun validPdfImportSucceedsAndPersistFailureDeletesPermanentPdf() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        val pdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
        val persisted = mutableListOf<Book>()

        val imported = LocalBookImporter.import(
            targetDir = targetDir,
            displayName = "Architecture Notes.pdf",
            mimeType = "application/pdf",
            openStream = { ByteArrayInputStream(pdfBytes) },
            persist = { persisted += it },
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "pdf-valid-1" },
        )

        assertEquals(1, persisted.size)
        assertEquals("Architecture Notes", imported.title)
        assertEquals("pdf", imported.format)
        val permanentPdf = File(imported.filePath)
        assertTrue(permanentPdf.isFile)
        assertArrayEquals(pdfBytes, permanentPdf.readBytes())

        var failedPdfFile: File? = null
        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "Broken Persist.pdf",
                mimeType = "application/pdf",
                openStream = { ByteArrayInputStream(pdfBytes) },
                persist = { book ->
                    failedPdfFile = File(book.filePath)
                    assertTrue(failedPdfFile!!.isFile)
                    throw IllegalStateException("PDF persist failed")
                },
                ioDispatcher = Dispatchers.Unconfined,
                idGenerator = { "pdf-fail-1" },
            )
            fail("Expected PDF persist failure to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("PDF persist failed", e.message)
        }

        assertFalse("Permanent PDF should be deleted on persist failure", failedPdfFile!!.exists())
        assertEquals(listOf(permanentPdf.name), targetDir.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun emptyOrInvalidPdfFailsClosedWithoutLeavingFiles() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        var persistCalls = 0

        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "empty.pdf",
                mimeType = "application/pdf",
                openStream = { ByteArrayInputStream(ByteArray(0)) },
                persist = { persistCalls++ },
                ioDispatcher = Dispatchers.Unconfined,
                idGenerator = { "pdf-empty" },
            )
            fail("Expected empty PDF to fail")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "fake.pdf",
                mimeType = "application/pdf",
                openStream = { ByteArrayInputStream("<html>not a pdf</html>".toByteArray(Charsets.UTF_8)) },
                persist = { persistCalls++ },
                ioDispatcher = Dispatchers.Unconfined,
                idGenerator = { "pdf-fake" },
            )
            fail("Expected non-PDF payload to fail")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        assertEquals(0, persistCalls)
        assertTrue(targetDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun unsupportedFormatOrMimeFailsWithoutCreatingFilesOrOpeningStream() = runBlocking {
        val targetDir = tempFolder.newFolder("library")
        var streamOpened = false
        var persistCalls = 0

        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "notes.txt",
                mimeType = "text/plain",
                openStream = {
                    streamOpened = true
                    ByteArrayInputStream(byteArrayOf(1, 2, 3))
                },
                persist = { persistCalls++ },
                ioDispatcher = Dispatchers.Unconfined,
                idGenerator = { "unsupported-1" },
            )
            fail("Expected unsupported format to fail")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        try {
            LocalBookImporter.import(
                targetDir = targetDir,
                displayName = "",
                mimeType = null,
                openStream = {
                    streamOpened = true
                    ByteArrayInputStream(byteArrayOf(1, 2, 3))
                },
                persist = { persistCalls++ },
                ioDispatcher = Dispatchers.Unconfined,
                idGenerator = { "unsupported-2" },
            )
            fail("Expected missing extension and mime to fail")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        assertFalse("Stream should not be opened for unsupported format", streamOpened)
        assertEquals(0, persistCalls)
        assertTrue(targetDir.listFiles().orEmpty().isEmpty())
    }

    private fun buildValidEpubBytes(
        title: String,
        author: String,
        isbn: String? = null,
    ): ByteArray {
        val isbnElement = isbn?.let { "<dc:identifier>$it</dc:identifier>" }.orEmpty()
        val packageXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="id">urn:uuid:test</dc:identifier>
                $isbnElement
                <dc:title>$title</dc:title>
                <dc:creator>$author</dc:creator>
                <dc:language>en</dc:language>
              </metadata>
              <manifest>
                <item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="c1"/></spine>
            </package>
        """.trimIndent()
        return buildZipBytes(
            "META-INF/container.xml" to CONTAINER_XML,
            "OPS/content.opf" to packageXml,
            "OPS/chapter1.xhtml" to "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hello</p></body></html>",
        )
    }

    private fun buildZipBytes(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private companion object {
        val CONTAINER_XML =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
                "<rootfiles><rootfile full-path=\"OPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>" +
                "</container>"
    }
}
