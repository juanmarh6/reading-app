package com.example.readingapp.data.catalog

import com.example.readingapp.data.EpubBookParser
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Strict EPUB validation: a readable ZIP is not enough. The archive must carry a
 * valid OCF container.xml that declares a package document actually present in
 * the archive. Parser fallback tolerates bare ZIPs, so permanent import must be
 * gated on [EpubBookParser.requireValidEpub], exercised here.
 */
class EpubValidationTest {

    @Test fun validEpubPackageIsAccepted() {
        val file = writeZip(
            "META-INF/container.xml" to CONTAINER_XML,
            "OPS/content.opf" to PACKAGE_XML,
        )
        try {
            EpubBookParser.requireValidEpub(file)
        } finally {
            file.delete()
        }
    }

    @Test fun bareZipWithoutContainerIsRejected() {
        val file = writeZip("chapter1.xhtml" to "<html/>")
        try {
            val e = assertThrows(IllegalArgumentException::class.java) { EpubBookParser.requireValidEpub(file) }
            assertTrue(e.message!!.contains("container.xml"))
        } finally {
            file.delete()
        }
    }

    @Test fun nonZipFileIsRejected() {
        val file = File.createTempFile("notazip", ".epub")
        file.writeText("definitely not a zip archive")
        try {
            assertThrows(IllegalArgumentException::class.java) { EpubBookParser.requireValidEpub(file) }
        } finally {
            file.delete()
        }
    }

    @Test fun containerWithoutRootfileIsRejected() {
        val file = writeZip("META-INF/container.xml" to "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles/></container>")
        try {
            val e = assertThrows(IllegalArgumentException::class.java) { EpubBookParser.requireValidEpub(file) }
            assertTrue(e.message!!.contains("no package document"))
        } finally {
            file.delete()
        }
    }

    @Test fun containerDeclaringMissingPackageIsRejected() {
        val file = writeZip("META-INF/container.xml" to CONTAINER_XML)
        try {
            val e = assertThrows(IllegalArgumentException::class.java) { EpubBookParser.requireValidEpub(file) }
            assertTrue(e.message!!.contains("missing from archive"))
        } finally {
            file.delete()
        }
    }

    @Test fun malformedContainerXmlIsRejected() {
        val file = writeZip("META-INF/container.xml" to "<container><unclosed")
        try {
            assertThrows(IllegalArgumentException::class.java) { EpubBookParser.requireValidEpub(file) }
        } finally {
            file.delete()
        }
    }

    private fun writeZip(vararg entries: Pair<String, String>): File {
        val file = File.createTempFile("epub", ".epub")
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }

    private companion object {
        val CONTAINER_XML =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
                "<rootfiles><rootfile full-path=\"OPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>" +
                "</container>"

        val PACKAGE_XML =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\">" +
                "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">" +
                "<dc:identifier id=\"id\">urn:uuid:test</dc:identifier><dc:title>Test</dc:title><dc:language>en</dc:language>" +
                "</metadata>" +
                "<manifest><item id=\"c1\" href=\"chapter1.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>" +
                "<spine><itemref idref=\"c1\"/></spine>" +
                "</package>"
    }
}
