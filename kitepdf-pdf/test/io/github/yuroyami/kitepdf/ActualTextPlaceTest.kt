package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.text.PdfTextSpan
import io.github.yuroyami.kitepdf.text.search
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An `/ActualText` that a file draws as several runs covers the place of all of them on its line
 * (ISO 32000-1, 14.9.4, #1401), so no false space stands beside it and its characters keep their boxes.
 */
class ActualTextPlaceTest {

    // Every glyph is 5 points wide at size 10. E is fatha, a mark of no width; A to D are seen, lam,
    // alef and meem. F reads as "ffi", and the rest as themselves.
    private val cmap = """/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapName /T def
        |1 begincodespacerange <00> <FF> endcodespacerange
        |6 beginbfchar <41> <0633> <42> <0644> <43> <0627> <44> <0645> <45> <064E> <46> <006600660069> endbfchar
        |2 beginbfrange <20> <39> <0020> <61> <7A> <0061> endbfrange
        |endcmap CMapName currentdict /CMap defineresource pop end end""".trimMargin()

    private fun page(content: String): PdfPage {
        val widths = (32..122).joinToString(" ") { if (it == 'E'.code) "0" else "500" }
        val pdf = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 100] /Contents 4 0 R /Resources << /Font << /F1 5 0 R /V 7 0 R >> >> >>",
                TestPdf.stream(content),
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /FirstChar 32 /LastChar 122 /Widths [$widths] /ToUnicode 6 0 R >>",
                TestPdf.stream(cmap),
                // An Identity-V font: each glyph moves the pen down by one em (9.7.4.3).
                "<< /Type /Font /Subtype /Type0 /BaseFont /Test /Encoding /Identity-V /DescendantFonts [8 0 R] >>",
                "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /Test /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> >>",
            ),
        )
        return PdfDocument.open(pdf).pages[0]
    }

    private fun line(content: String, at: String = "20 50 Td") = page("BT /F1 10 Tf $at $content ET")

    private fun actual(text: String, content: String): String {
        val hex = text.map { it.code.toString(16).padStart(4, '0') }.joinToString("")
        return "/Span << /ActualText <feff$hex> >> BDC $content EMC "
    }

    private fun PdfPage.lines(): List<String> = textContent().plainText.lines().filter { it.isNotBlank() }

    private fun PdfPage.span(text: String): PdfTextSpan = structuredText.spans.single { it.text == text }

    /** That the box a search for [text] gives goes from [left] to [right]. */
    private fun PdfPage.assertBox(text: String, left: Double, right: Double) {
        val quad = search(text).single().quads.single()
        assertTrue(abs(quad.left - left) < 0.01 && abs(quad.right - right) < 0.01, "$text stands at $left to $right, and its box is $quad")
    }

    private fun PdfPage.assertEdges(text: String, vararg edges: Double) {
        val found = span(text).charEdgePoints!!.map { it.first }
        assertTrue(found.size == edges.size && found.indices.all { abs(found[it] - edges[it]) < 0.01 }, "the edges of $text: $found")
    }

    @Test
    fun a_mark_drawn_before_its_letter_leaves_no_space_in_the_word() {
        // From left to right: lam, then seen with its fatha drawn first and raised, then alef.
        val page = line("(B) Tj " + actual("\u0633\u064E", "5 3 Td (E) Tj 0 -3 Td (A) Tj") + "5 0 Td (C) Tj")
        assertEquals(listOf("\u0627\u0633\u064E\u0644"), page.lines())
        page.assertBox("\u0644", 20.0, 25.0)
        page.assertBox("\u0633", 25.0, 30.0)
        page.assertBox("\u0627", 30.0, 35.0)
        assertEquals(50.0, page.span("\u064E\u0633").origin.second, "the word stands on the baseline of its letters")
    }

    @Test
    fun a_mark_drawn_after_its_letter_reads_the_same() {
        val page = line("(B) Tj " + actual("\u0633\u064E", "5 0 Td (A) Tj 2 3 Td (E) Tj") + "3 -3 Td (C) Tj")
        assertEquals(listOf("\u0627\u0633\u064E\u0644"), page.lines())
        page.assertBox("\u0633", 25.0, 30.0)
        page.assertBox("\u0627", 30.0, 35.0)
    }

    @Test
    fun two_runs_of_letters_keep_the_boxes_of_their_letters() {
        val page = line(actual("word", "(wo) Tj 11 0 Td (rd) Tj") + "10 0 Td (s) Tj 8 0 Td (x) Tj")
        assertEquals(listOf("words x"), page.lines())
        page.assertEdges("word", 20.0, 25.0, 30.0, 36.0, 41.0)
        page.assertBox("wo", 20.0, 30.0)
    }

    @Test
    fun runs_drawn_from_right_to_left_cover_the_same_place() {
        // The word salam in logical order: each letter stands left of the one before.
        val page = line(actual("\u0633\u0644\u0627\u0645", "(A) Tj -5 0 Td (B) Tj -5 0 Td (C) Tj -5 0 Td (D) Tj") + "20 0 Td (B) Tj", at = "35 50 Td")
        assertEquals(listOf("\u0644\u0633\u0644\u0627\u0645"), page.lines())
        page.assertBox("\u0633\u0644", 30.0, 40.0)
        page.assertBox("\u0645", 20.0, 25.0)
    }

    @Test
    fun a_sequence_over_two_lines_keeps_its_text_on_the_first() {
        val page = line("(so ) Tj " + actual("together", "15 0 Td (to) Tj 10 0 Td (ge) Tj -25 -12 Td (ther) Tj") + "20 0 Td ( now) Tj")
        assertEquals(listOf("so together", "now"), page.lines().map { it.trim() })
        // Its eight letters share the 20 points of the first line, and none stands on the second.
        page.assertBox("together", 35.0, 55.0)
    }

    @Test
    fun a_sequence_with_one_run_on_its_first_line_stays_as_it_was() {
        val page = line(actual("together", "(toge) Tj 0 -12 Td (ther) Tj"))
        assertEquals(listOf("together"), page.lines())
        page.assertBox("together", 20.0, 40.0)
    }

    @Test
    fun a_ligature_and_a_gap_count_as_the_letters_they_stand_for() {
        // "office" has four glyphs, and the space between the words is a move of the pen.
        val page = line(actual("office door", "(oF) Tj 10 0 Td (ce) Tj 15 0 Td (door) Tj"))
        assertEquals(listOf("office door"), page.lines())
        page.assertBox("ffi", 25.0, 30.0)
        page.assertBox("ce", 30.0, 40.0)
        page.assertBox("door", 45.0, 65.0)
    }

    @Test
    fun a_space_glyph_at_the_end_does_not_join_the_next_word() {
        // The replacement leaves out the space that the sequence draws, so the gap has to show it.
        val page = line(actual("one", "(on) Tj 10 0 Td (e ) Tj") + "10 0 Td (two) Tj")
        assertEquals(listOf("one two"), page.lines())
        page.assertBox("one", 20.0, 35.0)
    }

    @Test
    fun a_column_covers_the_runs_down_the_page() {
        // Two runs of one glyph each, down the page, and a glyph after them.
        val ideographs = "\u5B57\u6587"
        val text = actual(ideographs, "<0001> Tj <0002> Tj") + actual("\u66F8", "<0003> Tj")
        val page = page("BT /V 10 Tf 100 80 Td $text ET")
        assertEquals(listOf(ideographs + "\u66F8"), page.lines())
        val edges = page.span(ideographs).charEdgePoints!!.map { it.second }
        assertEquals(3, edges.size)
        assertTrue(abs(edges[0] - edges[1] - 10.0) < 0.01 && abs(edges[1] - edges[2] - 10.0) < 0.01, "each glyph is one em high: $edges")
        assertEquals(edges[2], page.span("\u66F8").charEdgePoints!!.first().second, 0.01)
    }

    @Test
    fun text_turned_a_quarter_covers_its_runs_too() {
        val page = page("BT /F1 10 Tf 0 1 -1 0 50 20 Tm " + actual("word", "(wo) Tj 10 0 Td (rd) Tj") + " ET")
        val edges = page.span("word").charEdgePoints!!.map { it.second }
        assertEquals(listOf(20.0, 25.0, 30.0, 35.0, 40.0), edges.map { kotlin.math.round(it * 100) / 100 })
    }

    @Test
    fun a_replacement_of_two_runs_drawn_twice_in_one_place_reads_once() {
        val pass = actual("word", "1 0 0 1 20 50 Tm (wo) Tj 10 0 Td (rd) Tj")
        assertEquals(listOf("word"), page("BT /F1 10 Tf $pass$pass ET").lines())
    }
}
