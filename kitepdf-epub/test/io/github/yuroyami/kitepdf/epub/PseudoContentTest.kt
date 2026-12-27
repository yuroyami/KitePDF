package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `::before` / `::after` generated content. String literals (with CSS
 * escapes) and `attr(x)` render; `counter()`/`url()` values leave the rule
 * inert; other pseudo-elements are still dropped without breaking the sheet.
 */
class PseudoContentTest {

    /**
     * Extracted plain text (spaces restored by the extraction; the raw
     * glyph stream never contains space glyphs). A render pass still runs so
     * pseudo content is also proven paintable.
     */
    private fun drawnText(body: String, css: String): String {
        val doc = EpubDocument.open(EpubFixtures.epub("<body><style>$css</style>$body</body>"))
           
        for (page in doc.pages) RecordingCanvas().also { page.renderTo(it) }
        return doc.pages.joinToString("\n") { it.textContent().plainText }
    }

    @Test
    fun before_and_after_inject_around_inline_content() {
        val text = drawnText(
            "<p>He said <q>hello</q> softly</p>",
            """q::before{content:"\201C"} q::after{content:"\201D"}""",
        )
        assertTrue("“hello”" in text, "quote marks wrap the q content (got: $text)")
    }

    @Test
    fun before_prepends_to_a_block_element() {
        val text = drawnText("<h2>Title</h2>", """h2::before{content:"Chapter "}""")
        assertTrue("Chapter Title" in text, "got: $text")
    }

    @Test
    fun attr_reads_the_originating_elements_attribute() {
        val text = drawnText(
            """<p title="Note">body</p>""",
            """p::after{content:" [" attr(title) "]"}""",
        )
        assertTrue("body [Note]" in text, "got: $text")
    }

    @Test
    fun url_values_are_inert_and_a_counter_prints_its_value() {
        val base = drawnText("<h2>Title</h2>", "")
        // A counter never reset or incremented is made at 0 where it is used (CSS Lists and Counters 3, 4.4.1; #934).
        val counted = drawnText("<h2>Title</h2>", """h2::before{content:counter(ch) ". "}""")
        assertTrue("0. Title" in counted, "got: $counted")
        assertEquals(base, drawnText("<h2>Title</h2>", """h2::before{content:url(x.png)}"""))
        assertEquals(base, drawnText("<h2>Title</h2>", """h2::before{content:none}"""))
    }

    @Test
    fun single_colon_legacy_syntax_works() {
        val text = drawnText("<h2>Title</h2>", """h2:before{content:"* "}""")
        assertTrue("* Title" in text, "got: $text")
    }

    @Test
    fun other_pseudo_elements_stay_dropped_without_breaking_the_rule_group() {
        // ::first-line is dropped; the plain selector in the same group survives.
        val text = drawnText("<p>alpha</p>", """p::first-line{color:red}""")
        assertTrue("alpha" in text)
    }

    @Test
    fun block_display_pseudo_becomes_its_own_line() {
        val doc = EpubDocument.open(
            EpubFixtures.epub(
                """<body><style>p::before{content:"HEAD";display:block}</style><p>body text</p></body>""",
            ),
        )
        val blocks = doc.pages[0].textContent().blocks
        assertEquals(2, blocks.size, "the block pseudo is its own text block")
        assertEquals("HEAD", blocks[0].lines.single().text)
        assertTrue(blocks[1].lines.first().text.startsWith("body"))
    }

    @Test
    fun pseudo_content_is_searchable_and_extractable() {
        val doc = EpubDocument.open(
            EpubFixtures.epub(
                """<body><style>h2::before{content:"Chapter "}</style><h2>One</h2></body>""",
            ),
        )
        assertTrue(doc.search("Chapter One").toList().isNotEmpty())
    }

    @Test
    fun later_rule_of_equal_specificity_wins() {
        val text = drawnText("<h2>T</h2>", """h2::before{content:"a "} h2::before{content:"b "}""")
        assertTrue("b T" in text, "got: $text")
        assertFalse("a " in text)
    }

    /**
     * A box without text, as a book draws a rule, a bullet or a bar with it (#1470). The places of the text
     * and the red boxes are those of Chromium in points, whose edges are on whole pixels.
     */
    @Test
    fun a_box_without_text_takes_its_place_and_paints() {
        for ((css, body, texts, red) in listOf(
            listOf("h2::after{content:'';display:block;width:40pt;height:3pt;background:#f00;margin:6pt auto}", "<h2>ab</h2><p>cd</p>", "ab 0 0, cd 0 30", "54.75 21 95.25 24"),
            listOf("p::before{content:'';display:block}", "<p>ab</p><p>cd</p>", "ab 0 0, cd 0 15", ""),
            listOf("div::after{content:'';display:table;clear:both}", "<div><p>ab</p></div><p>cd</p>", "ab 0 0, cd 0 15", ""),
            listOf("p::before{content:'';display:inline-block;width:8pt;height:8pt;background:#f00;margin-right:4pt}", "<p>ab</p>", "ab 12 0", "0 3 8.25 11.25"),
            listOf("i::before{content:'';display:inline-block;width:8pt;height:8pt;background:#f00}", "<p>ab<i>cd</i></p>", "ab 0 0, cd 19.32 0", "11.25 3 19.5 11.25"),
            listOf("p{position:relative}p::after{content:'';position:absolute;left:10pt;top:5pt;width:20pt;height:4pt;background:#f00}", "<p>ab</p><p>cd</p>", "ab 0 0, cd 0 15", "9.75 5.25 30 24"),
            listOf("p::before{content:'';float:left;width:20pt;height:10pt;background:#f00}", "<p>ab</p>", "ab 20 0", "0 0 20.25 9.75"),
            listOf("p::before{content:'';padding:0 6pt;background:#f00}", "<p>ab</p>", "ab 12 0", "0 0.75 12 13.5"),
            listOf("p{display:flex}p::before{content:'';width:12pt;background:#f00}", "<p>ab</p>", "ab 12 0", "0 0 12 15"),
            listOf("p::before{content:'';display:inline-block;margin-right:12pt}", "<p>ab</p>", "ab 12 0", ""),
            listOf("p::before{content:none;display:block;height:10pt;background:#f00}", "<p>ab</p>", "ab 0 0", ""),
        )) {
            val sheet = "body,p,h2,div{margin:0;font:12pt/15pt serif}i{font-style:normal}$css"
            val page = EpubDocument.open(EpubFixtures.epub("<body><style>$sheet</style>$body</body>"), EpubSettings(pageWidth = 150.0, pageHeight = 200.0, margin = 0.0)).pages[0]
            val first = page.textContent().blocks.first().lines.first().bounds
            val found = page.textContent().blocks.flatMap { it.lines }.associate { it.text.trim() to (it.charEdges.first() to first.top - it.bounds.top) }
            for (text in texts.split(", ")) {
                val (word, x, y) = text.split(' ')
                val line = found.entries.firstOrNull { word in it.key } ?: error("no $word in $found of $css")
                if (line.key == word) assertEquals(x.toDouble(), line.value.first, 0.1, "$word of $css")
                assertEquals(y.toDouble(), kotlin.math.abs(line.value.second), 0.1, "line of $word in $css")
            }
            val canvas = KiteRasterCanvas(600, 800)
            canvas.clear(RgbColor(1.0, 1.0, 1.0))
            page.renderTo(canvas, KiteMatrix(4.0, 0.0, 0.0, -4.0, 0.0, 800.0))
            val raster = canvas.toRaster()
            val at = (0 until 480_000).filter { val c = raster[it % 600, it / 600]; c shr 16 and 0xFF > 200 && c shr 8 and 0xFF < 60 && c and 0xFF < 60 }
            if (red.isEmpty()) { assertEquals(0, at.size, "red of $css"); continue }
            assertTrue(at.isNotEmpty(), "no red of $css")
            val box = listOf(at.minOf { it % 600 }, at.minOf { it / 600 }, at.maxOf { it % 600 } + 1, at.maxOf { it / 600 } + 1).map { it / 4.0 }
            for ((w, b) in red.split(' ').map(String::toDouble).zip(box)) assertEquals(w, b, 1.0, "$box of $css")
        }
    }
}
