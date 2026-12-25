package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.text.search
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Right-to-left text reads in logical order, whatever order its producer wrote it in (#913). */
class RtlTextOrderTest {

    // 0x41 to 0x44 are seen, lam, alef and meem: the word salam, "سلام".
    private val cmap = """/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapName /T def
        |1 begincodespacerange <00> <FF> endcodespacerange
        |9 beginbfchar <45> <064E> <41> <0633> <42> <0644> <43> <0627> <44> <0645> <20> <0020> <31> <0031> <32> <0032> <33> <0033> endbfchar
        |endcmap CMapName currentdict /CMap defineresource pop end end""".trimMargin()

    private fun page(content: String): PdfPage {
        val pdf = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 100] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
                TestPdf.stream(content),
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /FirstChar 32 /LastChar 69 /Widths [${List(38) { 500 }.joinToString(" ")}] /ToUnicode 6 0 R >>",
                TestPdf.stream(cmap),
            ),
        )
        return PdfDocument.open(pdf).pages[0]
    }

    @Test
    fun a_word_written_in_visual_order_reads_in_logical_order() {
        // Left to right on the page: meem, alef, lam, seen.
        val page = page("BT /F1 10 Tf 20 50 Td (DCBA) Tj ET")
        assertEquals("سلام", page.extractText())
        assertEquals("سلام", page.structuredText.blocks.single().lines.single().text)
    }

    @Test
    fun numbers_inside_keep_their_own_order() {
        // Logically "salam 123"; on a right-to-left line the number stands at the left.
        val page = page("BT /F1 10 Tf 20 50 Td (123 DCBA) Tj ET")
        assertEquals("سلام 123", page.extractText())
        assertEquals("سلام 123", page.structuredText.blocks.single().lines.single().text)
    }

    @Test
    fun glyphs_placed_right_to_left_are_already_in_logical_order() {
        // A producer that writes logical order places each glyph left of the one before.
        val page = page("BT /F1 10 Tf 100 50 Td (A) Tj -5 0 Td (B) Tj -5 0 Td (C) Tj -5 0 Td (D) Tj ET")
        assertEquals("سلام", page.extractText())
        assertEquals("سلام", page.structuredText.blocks.single().lines.single().text)
    }

    @Test
    fun latin_text_is_left_as_it_was() {
        val page = page("BT /F1 10 Tf 20 50 Td (123) Tj ET")
        assertEquals("123", page.extractText())
    }

    @Test
    fun a_search_finds_the_word_and_highlights_its_glyphs() {
        val page = page("BT /F1 10 Tf 20 50 Td (DCBA) Tj ET")
        val hits = page.search("سلام")
        assertEquals(1, hits.size, "found: $hits")
        val quad = hits.single().quads.single()
        assertTrue(quad.left >= 19.0 && quad.right <= 41.0 && quad.right - quad.left > 15.0, "the quad covers the four glyphs: $quad")
    }

    @Test
    fun a_mark_before_its_base_in_visual_order_follows_it_in_logical_order() {
        // A shaper reverses a whole cluster, so fatha stands before seen on the page: "سَلام".
        val page = page("BT /F1 10 Tf 20 50 Td (DCBEA) Tj ET")
        assertEquals("\u0633\u064E\u0644\u0627\u0645", page.extractText())
    }

    @Test
    fun words_placed_from_right_to_left_keep_the_order_of_their_letters() {
        // Each word stands left of the one before, and its letters run from left to right on the page.
        assertEquals("سلام لا", page("BT /F1 10 Tf 60 50 Td (DCBA) Tj ET BT /F1 10 Tf 45 50 Td (CB) Tj ET").extractText())
        assertEquals("سلام لا", page("BT /F1 10 Tf 60 50 Td (DCBA) Tj -15 0 Td (CB) Tj ET").extractText())
        assertEquals("سلام لا سلام", page("BT /F1 10 Tf 60 50 Td (DCBA) Tj -15 0 Td (CB) Tj -25 0 Td (DCBA) Tj ET").extractText())
        // The space of a word stands on its left.
        assertEquals("سلام لا", page("BT /F1 10 Tf 60 50 Td ( DCBA) Tj -10 0 Td (CB) Tj ET").extractText())
    }

    @Test
    fun a_row_around_a_number_reads_from_the_right() {
        assertEquals("سلام 123 لا", page("BT /F1 10 Tf 60 50 Td (DCBA) Tj -20 0 Td (123) Tj -15 0 Td (CB) Tj ET").extractText())
        // A word in two shows, each right of the one before.
        assertEquals("سلام 123 سلام", page("BT /F1 10 Tf 60 50 Td (DC) Tj (BA) Tj -20 0 Td (123) Tj -25 0 Td (DC) Tj (BA) Tj ET").extractText())
    }

    @Test
    fun words_whose_letters_are_placed_right_to_left_stay_in_logical_order() {
        val word = "(A) Tj -5 0 Td (B) Tj -5 0 Td (C) Tj -5 0 Td (D) Tj"
        assertEquals("سلام سلام", page("BT /F1 10 Tf 100 50 Td $word -10 0 Td $word ET").extractText())
    }

    @Test
    fun a_line_of_thousands_of_words_keeps_the_order_of_each() {
        val count = 5_000
        val page = page("BT /F1 10 Tf 200000 50 Td " + "(DCBA) Tj -25 0 Td ".repeat(count) + "ET")
        assertEquals(List(count) { "سلام" }.joinToString(" "), page.extractText())
    }
}
