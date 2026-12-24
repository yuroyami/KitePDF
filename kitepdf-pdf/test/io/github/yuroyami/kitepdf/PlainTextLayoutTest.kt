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
}
