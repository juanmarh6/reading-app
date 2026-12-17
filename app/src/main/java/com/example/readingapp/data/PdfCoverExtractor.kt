package com.example.readingapp.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the first page of a local PDF into a compact JPEG cover image so
 * imported PDFs display an immediate visual cover even when offline or absent
 * from external metadata catalogs.
 *
 * Best-effort: returns null on any rendering error, encrypted PDF, or
 * non-Android JVM test runtime without ever blocking book import.
 */
object PdfCoverExtractor {
    private const val TARGET_MAX_WIDTH = 480
    private const val TARGET_MAX_HEIGHT = 720

    fun extractPageCount(pdfFile: File): Int? = runCatching {
        if (!pdfFile.isFile || !pdfFile.canRead()) return null
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.pageCount.takeIf { it > 0 }
            }
        }
    }.getOrNull()

    fun extractFirstPageCover(pdfFile: File): String? = runCatching {
        if (!pdfFile.isFile || !pdfFile.canRead()) return null
        val target = File(pdfFile.parentFile, "${pdfFile.nameWithoutExtension}-cover.jpg")
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                if (renderer.pageCount <= 0) return null
                renderer.openPage(0).use { page ->
                    val pageWidth = page.width.coerceAtLeast(1)
                    val pageHeight = page.height.coerceAtLeast(1)
                    val scale = minOf(
                        TARGET_MAX_WIDTH.toFloat() / pageWidth.toFloat(),
                        TARGET_MAX_HEIGHT.toFloat() / pageHeight.toFloat(),
                        2f,
                    ).coerceAtLeast(0.1f)
                    val outWidth = (pageWidth * scale).toInt().coerceIn(64, TARGET_MAX_WIDTH)
                    val outHeight = (pageHeight * scale).toInt().coerceIn(64, TARGET_MAX_HEIGHT)
                    val bitmap = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(bitmap).drawColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        FileOutputStream(target).use { out ->
                            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)) {
                                target.delete()
                                return null
                            }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
        target.absolutePath
    }.getOrNull()
}
