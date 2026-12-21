package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A reflowable page shows nothing past its content box, so a word or a table wider than the
 * page must fit it: a long word breaks at the edge of its line (#1037), and a wide table
 * narrows its columns (#1038).
 */
class PageOverflowTest {

    private val margin = 36.0
    private val pageWidth = 400.0
    private val contentRight = pageWidth - margin

    private fun open(body: String, fontSize: Double): EpubDocument = EpubDocument.open(
        EpubFixtures.epub(body),
        EpubSettings(pageWidth = pageWidth, pageHeight = 4000.0, margin = margin, fontSize = fontSize),
    )

    /** The right edge of everything [doc]'s pages draw: glyphs, fills and strokes, and text lines. */
    private fun rightmost(doc: EpubDocument): Double {
        var right = Double.NEGATIVE_INFINITY
        for (page in doc.pages) {
            val canvas = RecordingCanvas()
            page.renderTo(canvas, KiteMatrix.IDENTITY)
            for (call in canvas.calls) when (call) {
                is RecordingCanvas.Call.Glyphs -> {
                    val end = call.textToDevice.e + call.glyphs.sumOf { it.advanceWidth * call.fontSize / 1000.0 }
                    right = maxOf(right, end)
                }
                is RecordingCanvas.Call.Fill -> call.path.rectangleBounds(call.ctm)?.let { right = maxOf(right, it.right) }
                is RecordingCanvas.Call.Stroke -> call.path.rectangleBounds(call.ctm)?.let { right = maxOf(right, it.right + call.lineWidth / 2) }
                else -> {}
            }
            for (block in page.textContent().blocks) for (line in block.lines) right = maxOf(right, line.bounds.right)
        }
        return right
    }

    // Digits and an underscore give the word no hyphenation point and no break opportunity.
    private val longWord = "ID_" + "0123456789abcdef".repeat(5)

    /**
     * The book's own CSS that turns off the break of a long word: the default style sheet breaks
     * one, as `overflow-wrap: break-word` on `html` asks.
     */
    private val noBreakCss = listOf("", "overflow-wrap:normal", "word-wrap:normal", "word-break:normal; overflow-wrap:normal")

    @Test
    fun a_word_wider_than_the_page_breaks_at_the_content_edge() {
        for (size in listOf(12.0, 29.0)) for (css in noBreakCss) {
            val doc = open("""<body style="$css"><p>Before <b>$longWord</b> after.</p></body>""", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size, \"$css\": drawn to ${rightmost(doc)}, the content box ends at $contentRight")
            val text = doc.pages.joinToString("") { it.textContent().plainText }.filter { !it.isWhitespace() }
            assertTrue(longWord in text, "font size $size, \"$css\": every letter of the word is kept, in order")
        }
    }

    @Test
    fun a_long_word_in_a_bordered_box_stays_inside_the_box() {
        // The box's content edge is the content box less its 2pt border and 10pt padding.
        val inner = contentRight - 12.0
        for (size in listOf(12.0, 29.0)) for (css in noBreakCss) {
            val doc = open("""<body><div style="border:2px solid black; padding:10px; $css"><p><b>$longWord</b></p></div></body>""", size)
            val lines = doc.pages.flatMap { p -> p.textContent().blocks.flatMap { it.lines } }
            assertTrue(lines.size > 1, "font size $size, \"$css\": the word wraps")
            assertTrue(lines.all { it.bounds.right <= inner + 0.5 }, "font size $size, \"$css\": line ends ${lines.map { it.bounds.right }}")
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size, \"$css\": drawn to ${rightmost(doc)}")
        }
    }

    @Test
    fun a_long_word_in_a_one_cell_table_stays_inside_the_page() {
        // A box drawn as a table of one cell: the cell is as wide as its longest word.
        for (size in listOf(12.0, 29.0)) for (css in noBreakCss) {
            val doc = open("""<body style="$css"><table style="border:2px solid black"><tr><td><b>$longWord</b></td></tr></table></body>""", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size, \"$css\": drawn to ${rightmost(doc)}")
        }
    }

    @Test
    fun a_word_that_fits_a_line_of_its_own_is_never_cut() {
        // Words of 4 to 14 characters each fit a line of their own, so every line holds whole words.
        // Their digits keep hyphenation out of the test.
        val words = (4..14).flatMap { n -> listOf("w" + "1234567890123".take(n - 1), "x" + "9876543210987".take(n - 1)) }
        for (size in listOf(12.0, 29.0)) {
            val doc = open("""<body><p>${words.joinToString(" ")}</p></body>""", size)
            val lines = doc.pages.flatMap { p -> p.textContent().blocks.flatMap { it.lines } }
            for (line in lines) for (w in line.text.split(' ').filter { it.isNotBlank() }) {
                assertTrue(w in words, "font size $size: line \"${line.text}\" cuts a word")
            }
        }
    }

    @Test
    fun a_long_word_in_a_pre_block_stays_inside_the_page() {
        for (size in listOf(12.0, 29.0)) for (css in noBreakCss) {
            val doc = open("""<body><pre style="$css">x = $longWord</pre></body>""", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size, \"$css\": drawn to ${rightmost(doc)}")
        }
    }

    private val wideTable = """
        <table style="border-collapse:collapse">
          <tr><th style="border:1px solid black; padding:4px">Measurement</th><th style="border:1px solid black; padding:4px">Specification</th>
              <th style="border:1px solid black; padding:4px">Tolerance</th><th style="border:1px solid black; padding:4px">Calibration</th>
              <th style="border:1px solid black; padding:4px">Verification</th></tr>
          <tr><td style="border:1px solid black; padding:4px">A1</td><td style="border:1px solid black; padding:4px">B1</td>
              <td style="border:1px solid black; padding:4px">C1</td><td style="border:1px solid black; padding:4px">D1</td>
              <td style="border:1px solid black; padding:4px">E1</td></tr>
        </table>
    """.trimIndent()

    @Test
    fun a_table_wider_than_the_page_shrinks_to_the_content_box() {
        for (size in listOf(12.0, 29.0)) {
            val doc = open("<body>$wideTable</body>", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size: drawn to ${rightmost(doc)}, the content box ends at $contentRight")
            val text = doc.pages.joinToString("") { it.textContent().plainText }.filter { !it.isWhitespace() }
            val order = listOf("A1", "B1", "C1", "D1", "E1").map { text.indexOf(it) }
            assertTrue(order.all { it >= 0 } && order == order.sorted(), "font size $size: cells in reading order: $text")
        }
    }

    @Test
    fun a_table_with_a_width_larger_than_the_page_shrinks_to_the_content_box() {
        val doc = open(
            """<body><table width="600" style="border:1px solid black"><tr><td>Left</td><td>Right</td></tr></table></body>""",
            12.0,
        )
        assertTrue(rightmost(doc) <= contentRight + 0.5, "drawn to ${rightmost(doc)}")
    }

    @Test
    fun a_wide_table_inside_a_table_cell_stays_inside_the_page() {
        for (size in listOf(12.0, 29.0)) {
            val doc = open("""<body><table style="border:1px solid black"><tr><td>$wideTable</td></tr></table></body>""", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size: drawn to ${rightmost(doc)}")
        }
    }

    @Test
    fun a_narrow_table_inside_a_table_cell_keeps_its_words_whole() {
        val doc = open("""<body><table><tr><td><table><tr><td>deep words</td><td>more</td></tr></table></td></tr></table></body>""", 12.0)
        val lines = doc.pages[0].textContent().blocks.flatMap { it.lines }.map { it.text.trim() }
        assertEquals(listOf("deep words", "more"), lines)
    }

    @Test
    fun a_link_in_a_narrowed_table_stays_on_its_text() {
        val table = wideTable.replace(">E1<", "><a href=\"https://example.com/e1\">E1</a><")
        for (size in listOf(12.0, 29.0)) {
            val page = open("<body>$table</body>", size).pages.first { p -> p.links.isNotEmpty() }
            val link = page.links.single().rect
            val line = page.textContent().blocks.flatMap { it.lines }.single { it.text.trim() == "E1" }.bounds
            assertTrue(link.right <= contentRight + 0.5, "font size $size: the link ends at ${link.right}")
            assertEquals(line.left, link.left, 0.5, "font size $size: the link starts on its text")
            assertEquals(line.right, link.right, 0.5, "font size $size: the link ends on its text")
        }
    }

    @Test
    fun a_table_that_fits_keeps_its_columns() {
        val doc = open("""<body><table><tr><td>One</td><td>Two</td></tr></table></body>""", 12.0)
        val lines = doc.pages[0].textContent().blocks.flatMap { it.lines }
        assertEquals(listOf("One", "Two"), lines.map { it.text.trim() })
        assertTrue(lines[0].bounds.right < lines[1].bounds.left, "the cells sit side by side")
    }

    // #1039: nowrap text and wide blocks.
    private val sentence = "Every word of this sentence fits a line, but the whole sentence does not fit on one line"

    /** Whether two lines on one row of [doc]'s first page overlap across the page. */
    private fun overlappingLines(doc: EpubDocument): List<String> {
        val lines = doc.pages.flatMap { p -> p.textContent().blocks.flatMap { it.lines } }
        val out = ArrayList<String>()
        for (i in lines.indices) for (j in i + 1 until lines.size) {
            val a = lines[i].bounds
            val b = lines[j].bounds
            val sameRow = minOf(a.top, b.top) - maxOf(a.bottom, b.bottom) > 1.0
            val across = minOf(a.right, b.right) - maxOf(a.left, b.left) > 0.5
            if (sameRow && across) out += "'${lines[i].text}' and '${lines[j].text}'"
        }
        return out
    }

    @Test
    fun a_nowrap_paragraph_wider_than_the_page_wraps_inside_it() {
        for (size in listOf(12.0, 29.0)) {
            val doc = open("""<body><p style="white-space:nowrap">$sentence</p><h1 style="white-space:nowrap">$sentence</h1></body>""", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size: drawn to ${rightmost(doc)}")
            val text = doc.pages.joinToString(" ") { it.textContent().plainText }.replace(Regex("\\s+"), " ")
            assertTrue(sentence in text, "font size $size: every word is kept, in order")
        }
    }

    @Test
    fun a_nowrap_line_that_fits_stays_on_one_line() {
        val doc = open("""<body><p style="white-space:nowrap">Short words stay together</p></body>""", 12.0)
        assertEquals(listOf("Short words stay together"), doc.pages[0].textContent().blocks.flatMap { it.lines }.map { it.text.trim() })
    }

    @Test
    fun nowrap_cells_of_a_narrowed_table_stay_inside_their_cells() {
        val table = wideTable.replace("padding:4px\">", "padding:4px; white-space:nowrap\">")
            .replace(">A1<", ">first cell text<").replace(">B1<", ">second cell text<")
        for (size in listOf(12.0, 29.0)) {
            val doc = open("<body>$table</body>", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size: drawn to ${rightmost(doc)}")
            val overlaps = overlappingLines(doc)
            assertTrue(overlaps.isEmpty(), "font size $size: cells overlap: $overlaps")
        }
    }

    @Test
    fun a_block_wider_than_the_page_stays_inside_it() {
        val blocks = listOf(
            """<div style="width:600px; border:1px solid black">A box with a fixed width</div>""",
            """<div style="min-width:40em; border:1px solid black">A box with a minimum width</div>""",
            """<pre style="width:600px; border:1px solid black">code in a fixed box</pre>""",
            """<div style="border:1px solid black"><svg xmlns="http://www.w3.org/2000/svg" width="600" height="40"><rect width="600" height="40" fill="red"/></svg></div>""",
            """<table style="border:1px solid black"><tr><td>Cell</td><td><svg xmlns="http://www.w3.org/2000/svg" width="600" height="40"><rect width="600" height="40" fill="red"/></svg></td></tr></table>""",
        )
        for (size in listOf(12.0, 29.0)) for (block in blocks) {
            val doc = open("<body>$block</body>", size)
            assertTrue(rightmost(doc) <= contentRight + 0.5, "font size $size, $block: drawn to ${rightmost(doc)}")
        }
    }
}
