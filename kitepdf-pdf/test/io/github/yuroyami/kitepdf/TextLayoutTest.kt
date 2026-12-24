package io.github.yuroyami.kitepdf

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How runs of text form lines, words and blocks, by their place on the page. */
class TextLayoutTest {

    private fun page(content: String, extra: String = ""): PdfPage =
        KitePDF.open(RawPdf.page(content.encodeToByteArray(), annots = extra)).pages[0]

    // --- #1114

    @Test
    fun a_replacement_covers_every_run_of_its_sequence() {
        val page = page("BT /F1 12 Tf 72 700 Td /Span << /ActualText (difficult) >> BDC (di) Tj (ffi) Tj (cult) Tj EMC ( word) Tj ET")
        assertEquals("difficult word", page.structuredText.plainText)
        assertEquals(1, page.search("difficult word").size)
        val quad = page.search("cult").single().quads.single()
        assertEquals(90.7, quad.left, 0.1)
        assertEquals(109.3, quad.right, 0.1)
    }

    @Test
    fun a_replacement_of_two_lines_reads_on_both() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td /Span << /ActualText (one two three four) >> BDC (ono two) Tj 0 -14 Td (threo four) Tj EMC 0 -14 Td (after) Tj ET",
        )
        assertEquals("one two\nthree four\nafter", page.structuredText.plainText.lines().joinToString("\n") { it.trim() })
        assertEquals(1, page.search("three four").size)
    }

    // --- #1119

    @Test
    fun a_double_spaced_paragraph_is_one_block() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td (A thesis about com-) Tj 0 -27.6 Td (pression of the text) Tj 0 -27.6 Td (that is double spaced) Tj ET",
        )
        assertEquals(1, page.structuredText.blocks.size)
        assertEquals(1, page.search("compression").size)
        assertEquals(1, page.search("text that is").size)
    }

    @Test
    fun an_empty_line_parts_two_single_spaced_paragraphs() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td (one) Tj 0 -14 Td (two) Tj 0 -14 Td (three) Tj 0 -28 Td (four) Tj 0 -14 Td (five) Tj 0 -14 Td (six) Tj ET",
        )
        assertEquals(listOf(3, 3), page.structuredText.blocks.map { it.lines.size })
    }

    // --- #1126

    @Test
    fun a_page_turned_any_way_reads_the_same_lines() {
        val lines = listOf("First line of the page", "Second line of the page", "Third line is longer than others", "Fourth")
        // The matrix of each quarter turn, with the lines 14 points apart towards the foot of the page as it shows.
        val pages = mapOf(
            0 to { i: Int -> "1 0 0 1 72 ${700 - 14 * i}" },
            90 to { i: Int -> "0 1 -1 0 ${92 + 14 * i} 72" },
            180 to { i: Int -> "-1 0 0 -1 540 ${92 + 14 * i}" },
            270 to { i: Int -> "0 -1 1 0 ${520 - 14 * i} 720" },
        )
        val quads = pages.map { (turn, at) ->
            val content = lines.withIndex().joinToString(" ") { (i, line) -> "BT /F1 12 Tf ${at(i)} Tm ($line) Tj ET" }
            val page = page(content, "/Rotate $turn")
            assertEquals(lines, page.structuredText.plainText.lines(), "at $turn")
            assertEquals(lines, page.textContent().plainText.lines(), "at $turn")
            page.search("Second line").single().quads.single()
        }
        for (quad in quads) {
            assertEquals(12.0, abs(quad.top - quad.bottom), 0.5, "$quads")
            assertEquals(quads[0].left, quad.left, 0.5, "$quads")
            assertEquals(quads[0].right, quad.right, 0.5, "$quads")
            assertEquals(quads[0].top, quad.top, 0.5, "$quads")
        }
    }

    // --- #1135

    @Test
    fun scripts_stay_on_the_line_of_their_text() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td (E = mc) Tj /F1 8 Tf 5 Ts (2) Tj 0 Ts /F1 12 Tf ( and H) Tj /F1 8 Tf -3 Ts (2) Tj 0 Ts " +
                "/F1 12 Tf (O are known) Tj ET",
        )
        assertEquals("E = mc2 and H2O are known", page.structuredText.plainText)
        assertEquals("E = mc2 and H2O are known", page.extractText())
        for (word in listOf("mc2", "H2O")) assertEquals(1, page.search(word).size, word)
    }

    @Test
    fun small_text_of_another_line_stays_there() {
        // The caption starts under the end of the title, and its rows keep their own lines.
        val page = page("BT /F1 12 Tf 72 700 Td (Title) Tj /F1 8 Tf 25 -9 Td (caption) Tj 0 -1.5 Td (caption) Tj ET")
        assertTrue(page.structuredText.plainText.lines().filter { it.isNotBlank() }.size == 3, page.structuredText.plainText)
    }
}
