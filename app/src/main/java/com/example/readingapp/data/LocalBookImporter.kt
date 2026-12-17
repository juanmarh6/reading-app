package com.example.readingapp.data

import com.example.readingapp.Book
import com.example.readingapp.EpubMetadata
import com.example.readingapp.data.recommendations.SubjectNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID

/**
 * Imports a user-selected local EPUB or PDF transactionally: resolves and
 * validates the format, copies the stream to permanent storage, validates the
 * body, parses EPUB metadata/cover, and commits via [persist]. Any copy,
 * validation, parsing, persistence failure, or coroutine cancellation deletes
 * the permanent file and any extracted cover before rethrowing.
 */
object LocalBookImporter {
    private const val PDF_HEADER_SCAN_BYTES = 1024

    suspend fun import(
        targetDir: File,
        displayName: String,
        mimeType: String?,
        openStream: () -> InputStream,
        persist: suspend (Book) -> Unit,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        validateEpub: (File) -> Unit = EpubBookParser::requireValidEpub,
        parseEpubMetadata: (File) -> EpubMetadata = EpubBookParser::metadata,
        extractPdfCover: (File) -> String? = PdfCoverExtractor::extractFirstPageCover,
        extractPdfPageCount: (File) -> Int? = PdfCoverExtractor::extractPageCount,
        idGenerator: () -> String = { UUID.randomUUID().toString() },
    ): Book {
        val format = resolveFormat(displayName, mimeType)
        val id = idGenerator()
        val file = File(targetDir, "$id.$format")
        var prepared: Book? = null
        try {
            prepared = withContext(ioDispatcher) {
                prepareLocalBook(
                    file = file,
                    displayName = displayName,
                    format = format,
                    openStream = openStream,
                    validateEpub = validateEpub,
                    parseEpubMetadata = parseEpubMetadata,
                    extractPdfCover = extractPdfCover,
                    extractPdfPageCount = extractPdfPageCount,
                )
            }
            currentCoroutineContext().ensureActive()
            persist(prepared)
            return prepared
        } catch (c: CancellationException) {
            withContext(NonCancellable + ioDispatcher) { cleanupOrphans(prepared, file) }
            throw c
        } catch (e: Exception) {
            withContext(NonCancellable + ioDispatcher) { cleanupOrphans(prepared, file) }
            throw e
        }
    }

    internal fun resolveFormat(displayName: String, mimeType: String?): String {
        val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        return when {
            extension == "pdf" || mime == "application/pdf" -> "pdf"
            extension == "epub" || mime == "application/epub+zip" || mime == "application/zip" -> "epub"
            else -> throw IllegalArgumentException("Unsupported book format")
        }
    }

    private fun prepareLocalBook(
        file: File,
        displayName: String,
        format: String,
        openStream: () -> InputStream,
        validateEpub: (File) -> Unit,
        parseEpubMetadata: (File) -> EpubMetadata,
        extractPdfCover: (File) -> String?,
        extractPdfPageCount: (File) -> Int?,
    ): Book {
        file.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        openStream().use { source ->
            file.outputStream().use { sink -> source.copyTo(sink) }
        }
        var pdfCoverPath: String? = null
        var pdfPageCount: Int? = null
        val metadata = when (format) {
            "epub" -> {
                validateEpub(file)
                parseEpubMetadata(file)
            }
            "pdf" -> {
                requireValidPdf(file)
                pdfCoverPath = extractPdfCover(file)
                pdfPageCount = extractPdfPageCount(file)
                null
            }
            else -> throw IllegalArgumentException("Unsupported book format: $format")
        }
        val fallbackTitle = displayName.substringBeforeLast('.', displayName).trim()
        val title = metadata?.title?.takeIf { it.isNotBlank() && it != file.nameWithoutExtension }
            ?: fallbackTitle
        val author = metadata?.author?.takeIf(String::isNotBlank).orEmpty()
        return Book(
            id = file.nameWithoutExtension,
            title = title,
            author = author,
            filePath = file.absolutePath,
            format = format,
            coverPath = metadata?.coverPath ?: pdfCoverPath,
            isbn = metadata?.isbn,
            subjects = metadata?.subjects?.let(SubjectNormalizer::encodeSubjects),
            language = metadata?.language,
            pageCount = metadata?.pageCount ?: pdfPageCount,
        )
    }

    fun requireValidPdf(file: File) {
        require(file.isFile && file.length() > 0L) { "PDF file is empty" }
        val headerSize = minOf(file.length(), PDF_HEADER_SCAN_BYTES.toLong()).toInt()
        val header = ByteArray(headerSize)
        val read = file.inputStream().use { input ->
            var total = 0
            while (total < headerSize) {
                val count = input.read(header, total, headerSize - total)
                if (count <= 0) break
                total += count
            }
            total
        }
        val prefix = String(header, 0, read, Charsets.ISO_8859_1)
        require(prefix.contains("%PDF-")) { "not a valid PDF file" }
    }

    private fun cleanupOrphans(prepared: Book?, file: File) {
        if (prepared != null) {
            cleanupImportedBook(prepared)
        }
        cleanupFinalCopy(file)
    }
}

/** Deletes the permanent book file and its extracted cover after a failed import. */
fun cleanupImportedBook(book: Book) {
    File(book.filePath).delete()
    book.coverPath?.let { File(it).delete() }
}

/** Deletes a partial final copy plus any cover extracted next to it before the [Book] was built. */
fun cleanupFinalCopy(file: File) {
    file.delete()
    file.parentFile?.listFiles()
        ?.filter { it.name.startsWith("${file.nameWithoutExtension}-cover.") }
        ?.forEach { it.delete() }
}
