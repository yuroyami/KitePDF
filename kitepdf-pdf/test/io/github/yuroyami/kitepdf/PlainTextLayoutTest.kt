package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals

/** Where `extractText` puts its spaces and line breaks: by the place of each show on the page (#1121). */
class PlainTextLayoutTest {

    private fun page(content: String): PdfPage = KitePDF.open(RawPdf.page(content.encodeToByteArray())).pages[0]

    @Test
    fun plain_text_puts_a_space_where_a_move_leaves_a_gap() {
        assertEquals("Item Price Total", page("BT /F1 12 Tf 72 700 Td (Item) Tj 150 0 Td (Price) Tj 100 0 Td (Total) Tj ET").extractText())
        assertEquals(
            "Every word is placed",
            page("BT /F1 12 Tf 72 700 Td (Every) Tj 34 0 Td (word) Tj 31 0 Td (is) Tj 13 0 Td (placed) Tj ET").extractText(),
        )
        assertEquals("Every word", page("BT /F1 12 Tf 72 700 Td (Every) Tj ET BT /F1 12 Tf 106 700 Td (word) Tj ET").extractText())
        assertEquals("kerned", page("BT /F1 12 Tf 72 700 Td [(ke) 20 (rn) -30 (ed)] TJ ET").extractText())
    }

    @Test
    fun plain_text_of_turned_lines_breaks_between_them() {
        val turned = "BT /F1 12 Tf 0 1 -1 0 100 72 Tm (First line) Tj 0 1 -1 0 114 72 Tm (Second) Tj 0 1 -1 0 114 114 Tm (line) Tj ET"
        assertEquals("First line\nSecond line", page(turned).extractText())
    }

    @Test
    fun plain_text_reads_words_that_each_have_an_actual_text() {
        val page = page(
            "/Span << /ActualText (Every) >> BDC BT /F1 12 Tf 72 700 Td (Evory) Tj ET EMC " +
                "/Span << /ActualText (word) >> BDC BT /F1 12 Tf 106 700 Td (ward) Tj ET EMC",
        )
        assertEquals("Every word", page.extractText())
    }

    @Test
    fun plain_text_keeps_a_script_on_its_line() {
        // TeX raises an exponent of 7 points by 3.6 points and lowers an index by 1.5.
        val page = page("BT /F1 10 Tf 72 700 Td (x) Tj /F1 7 Tf 5 3.6 Td (2) Tj /F1 10 Tf 3.9 -3.6 Td ( and y) Tj /F1 7 Tf 27.2 -1.5 Td (1) Tj ET")
        assertEquals("x2 and y1", page.extractText())
        // Two lines of small print set close keep their own lines.
        assertEquals("one\ntwo", page("BT /F1 10 Tf 72 700 Td (one) Tj 20 -4 Td (two) Tj ET").extractText())
    }

    @Test
    fun the_bytes_of_forms_without_operations_count_as_work() {
        val pdf = TestPdf.onePage(
            "BT /F1 12 Tf 72 700 Td (before) Tj ET\n" + "/A Do\n".repeat(100) + "BT /F1 12 Tf 72 600 Td (after) Tj ET", resources = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> /XObject << /A 5 0 R >>",
            extra = listOf(TestPdf.stream(" ".repeat(4_000_000), "/Type /XObject /Subtype /Form /BBox [0 0 9 9]")),
        )
        assertEquals("before", PdfDocument.open(pdf).pages[0].extractText().trim())
    }
}
