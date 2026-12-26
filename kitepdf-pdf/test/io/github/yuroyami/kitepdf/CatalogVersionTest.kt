package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals

/** The later of the header's version and the catalog's counts (ISO 32000-1, 7.7.2, Table 28; #1168). */
class CatalogVersionTest {

    private fun file(header: String, catalogVersion: String = ""): ByteArray =
        ("$header\n1 0 obj << /Type /Catalog /Pages 2 0 R $catalogVersion >> endobj\n2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n" +
            "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 9 9] >> endobj\n4 0 obj /2.0 endobj\ntrailer << /Root 1 0 R >>\n").encodeToByteArray()

    private fun version(header: String, catalogVersion: String = "") = PdfDocument.open(file(header, catalogVersion)).version

    @Test
    fun the_later_version_counts() {
        assertEquals("1.7", version("%PDF-1.4", "/Version /1.7"))
        assertEquals("1.7", version("%PDF-1.7", "/Version /1.4"))
        assertEquals("2.0", version("%PDF-1.7", "/Version 4 0 R"))
        assertEquals("1.10", version("%PDF-1.9", "/Version /1.10"))
        assertEquals("1.4", version("%PDF-1.4"))
        assertEquals("1.4", version("%PDF-1.4", "/Version /latest"))
    }

    @Test
    fun the_version_is_only_the_number() {
        assertEquals("1.4", version("%PDF-1.4 %abc"))
        assertEquals("1.3", version("%PDF-1.3\r"))
        assertEquals("1.4", version("no header"))
        assertEquals("1.7", version("no header", "/Version /1.7"))
    }

    @Test
    fun an_incremental_save_keeps_the_later_version() {
        val editor = PdfDocument.open(TestPdf.onePage("", catalogEntries = "/Version /2.0")).edit()
        editor.setInfo(title = "changed")
        assertEquals("2.0", PdfDocument.open(editor.saveIncremental()).version)
    }
}
