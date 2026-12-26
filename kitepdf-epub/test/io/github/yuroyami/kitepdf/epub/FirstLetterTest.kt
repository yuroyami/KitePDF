package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `::first-letter` and `::first-line` (CSS 2.1, 5.12.1 and 5.12.2; #1188). */
class FirstLetterTest {

    private fun open(body: String, css: String, width: Double = 300.0): EpubDocument = EpubDocument.open(
        EpubFixtures.epub("<style>body, p, div, li { font-size: 12pt; margin: 0 } $css</style>$body"),
        EpubSettings(pageWidth = width + 20.0, pageHeight = 2000.0, margin = 10.0),
    )

    private fun runs(doc: EpubDocument) = RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls
        .filterIsInstance<RecordingCanvas.Call.Glyphs>()

    /** The text drawn [size] points high. */
    private fun textAt(doc: EpubDocument, size: Double): String =
        runs(doc).filter { kotlin.math.abs(it.fontSize - size) < 0.01 }.joinToString("") { r -> r.glyphs.joinToString("") { it.text.orEmpty() } }

    private fun copied(doc: EpubDocument) = doc.pages[0].textContent().let { it.copyText(0, it.plainText.length) }

    private val large = "p::first-letter { font-size: 36pt }"

    @Test
    fun the_first_letter_takes_its_size() {
        val letters = listOf(
            "<p>Hello</p>" to "H",
            "<p>\n  Hello</p>" to "H",
            "<p>\u201CHello</p>" to "\u201CH",
            "<p>\u201C\u2018Hello</p>" to "\u201C\u2018H",
            "<p>I\u2019m here</p>" to "I\u2019",
            "<p>(1) one</p>" to "(1)",
            "<p><em>Hello</em> there</p>" to "H",
            "<p><b><em>\u201CHe</em>llo</b></p>" to "\u201CH",
            "<p>\u201C<em>H</em>ello</p>" to "\u201CH",
            "<p>E\u0301tude</p>" to "E\u0301",
            // Drawn from the left, so the mark comes before its letter.
            "<p>\u05D0\u05B8\u05D1</p>" to "\u05B8\u05D0",
            "<p>\uD835\uDC00bc</p>" to "\uD835\uDC00",
        )
        for ((body, letter) in letters) assertEquals(letter, textAt(open(body, large), 36.0), body)
    }

    @Test
    fun a_block_without_a_letter_first_has_none() {
        for (body in listOf("<p><br/>Hello</p>", "<p>\u2026</p>", "<p> </p><div>Hello</div>")) {
            assertEquals("", textAt(open(body, "$large p { color: red }"), 36.0).trim('\u2026'), body)
        }
    }

    @Test
    fun the_rule_of_a_block_reaches_into_its_first_child() {
        val css = "div::first-letter { font-size: 36pt }"
        assertEquals("H", textAt(open("<div><p>Hello</p><p>World</p></div>", css), 36.0))
        assertEquals("H", textAt(open("<div>Hello<p>World</p></div>", css), 36.0))
        assertEquals("H", textAt(open("<div><div></div><p>Hello</p>World</div>", css), 36.0))
        // The rule of the innermost block wins.
        val both = open("<div><p>Hello</p><p>World</p></div>", "$css p::first-letter { font-size: 24pt }")
        assertEquals("" to "HW", textAt(both, 36.0) to textAt(both, 24.0))
        assertEquals("AB", textAt(open("<ul><li>Ab</li><li>Bc</li></ul>", "li::first-letter { font-size: 36pt }"), 36.0))
        assertEquals("H", textAt(open("<p class='q'>ello</p>", "$large .q::before { content: 'H' }"), 36.0))
    }

    @Test
    fun one_colon_is_enough() {
        assertEquals("H", textAt(open("<p>Hello</p>", "p:first-letter { font-size: 36pt }"), 36.0))
        assertEquals("H", textAt(open("<p>Hello</p>", "p.x, p:FIRST-LETTER { font-size: 36pt }"), 36.0))
    }

    @Test
    fun a_property_that_does_not_apply_is_left_out() {
        val doc = open("<p>Hello</p>", "p::first-letter { display: none; content: 'x'; position: absolute; font-size: 36pt }")
        assertEquals("H", textAt(doc, 36.0))
        assertEquals("Hello", copied(doc))
    }

    @Test
    fun a_drop_cap_stands_beside_the_lines() {
        val text = "Hello there, this is the first paragraph of a chapter, and it goes on for a number of lines beside the letter."
        val doc = open("<p>$text</p>", "p::first-letter { font-size: 36pt; float: left; line-height: 36pt; margin-right: 6pt }", 150.0)
        val all = runs(doc)
        val cap = all.single { it.fontSize == 36.0 }
        assertEquals("H", cap.glyphs.single().text)
        assertEquals(10.0, cap.textToDevice.e, 0.01)
        // The layout gives a box that shrinks to its text a hundredth of a point to spare, here once for the letter and once for its room.
        val right = 10.0 + cap.glyphs.single().advanceWidth * 36.0 / 1000.0 + 6.0 + 0.02
        val starts = all.filter { it.fontSize == 12.0 }.groupBy { it.textToDevice.f }.toList().sortedBy { it.first }.map { (_, r) -> r.minOf { it.textToDevice.e } }
        val lefts = if (all.first { it.fontSize == 12.0 }.textToDevice.f < all.last().textToDevice.f) starts else starts.reversed()
        assertEquals(right, lefts[0], 0.01)
        assertEquals(right, lefts[1], 0.01)
        assertEquals(10.0, lefts.last(), 0.01)
        assertEquals(text, copied(doc))
    }

    @Test
    fun the_word_stays_one_word() {
        for (css in listOf(large, "p::first-letter { font-size: 36pt; float: left }")) {
            for (body in listOf("<p>Hello world</p>", "<p>\n<em>He</em>llo world</p>")) {
                val doc = open(body, css)
                assertEquals("Hello world", copied(doc), "$css $body")
                assertEquals(1, doc.pages[0].textContent().search("Hello").size, "$css $body")
            }
            assertEquals("A small world", copied(open("<p>A small world</p>", css)))
        }
    }

    // ---- ::first-line ----

    private val long = "One two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen."
    private val red = RgbColor(1.0, 0.0, 0.0)

    private fun textIn(doc: EpubDocument, color: RgbColor) =
        runs(doc).filter { it.color == color }.joinToString("") { r -> r.glyphs.joinToString("") { it.text.orEmpty() } }

    @Test
    fun the_first_line_is_as_long_as_the_page_is_wide() {
        for (width in listOf(120.0, 200.0)) {
            val doc = open("<p>$long</p>", "p::first-line { color: red; font-size: 14pt }", width)
            val lines = doc.pages[0].textContent().blocks.flatMap { it.lines }.map { it.text }
            assertTrue(lines.size > 2)
            assertEquals(lines[0].replace(" ", ""), textIn(doc, red).replace(" ", ""), "$width")
            assertEquals(lines[0].replace(" ", ""), textAt(doc, 14.0).replace(" ", ""), "$width")
            assertEquals(long, copied(doc))
            // It breaks where a paragraph all in its style does.
            assertEquals(open("<p>$long</p>", "p { font-size: 14pt }", width).pages[0].textContent().blocks[0].lines[0].text, lines[0])
        }
    }

    @Test
    fun an_element_on_the_first_line_inherits_from_it() {
        val doc = open(
            "<p>One <em>two</em> <b>three</b> four five six seven eight nine ten</p>",
            "p::first-line { color: red; text-transform: uppercase } b { color: blue }", 120.0,
        )
        val first = doc.pages[0].textContent().blocks[0].lines[0].text
        assertTrue(first.startsWith("ONE TWO THREE"), first)
        assertEquals("THREE", textIn(doc, RgbColor(0.0, 0.0, 1.0)).trim())
        assertEquals(first.replace("THREE", "").replace(" ", ""), textIn(doc, red).replace(" ", ""))
        assertTrue(doc.pages[0].textContent().blocks[0].lines[1].text.none { it.isUpperCase() })
    }

    @Test
    fun a_word_that_breaks_goes_on_in_the_style_of_the_block() {
        val doc = open("<p>wonder&#173;ful</p>", "p::first-line { color: red; font-size: 16pt }", 60.0)
        assertEquals("wonder-", textIn(doc, red))
        assertEquals("ful", textAt(doc, 12.0))
        assertEquals("wonderful", copied(doc))
        val hard = open("<p>One<br/>two</p>", "p::first-line { color: red }")
        assertEquals("One", textIn(hard, red))
    }

    @Test
    fun the_first_line_is_as_high_as_its_text() {
        fun tops(css: String) = runs(open("<p>$long</p>", css, 120.0)).map { it.textToDevice.f }.distinct()
        val plain = tops("p { line-height: 1.5 }")
        val large = tops("p { line-height: 1.5 } p::first-line { font-size: 24pt }")
        assertEquals(kotlin.math.abs(plain[2] - plain[1]), kotlin.math.abs(large[2] - large[1]), 0.01)
        assertTrue(kotlin.math.abs(large[1] - large[0]) > kotlin.math.abs(plain[1] - plain[0]) + 1.0)
    }

    @Test
    fun only_the_first_line_of_the_first_block_changes() {
        val doc = open("<div><p>One</p><p>Two</p></div>", "div::first-line { color: red }")
        assertEquals("One", textIn(doc, red))
        val both = open("<p>Hello world</p>", "p::first-line { color: red } p::first-letter { font-size: 36pt }")
        assertEquals("H", textAt(both, 36.0))
        assertEquals("Helloworld", textIn(both, red).replace(" ", ""))
    }
}
