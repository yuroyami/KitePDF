package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** The widths that boxes shrink to with floats and indents in them, and how often floats are laid out (#1192). */
class FloatRoomTest {

    private val BlockBox.words: List<String> get() = textLines().map { it.text }

    @Test
    fun an_indent_counts_in_the_width_of_a_float() {
        val number = layoutOf("""<p style="margin:0;text-indent:18pt">some <span style="float:right">[123]</span> text</p>""")
        assertTrue("[123]" in number.words, number.words.toString())
        val cap = layoutOf("""<p style="margin:0;text-indent:18pt"><span id="c" style="float:left">W</span>ords of the text</p>""")
        val letter = cap.lineOf("W")
        assertTrue(cap.lineOf("ords").left >= letter.right - 0.05, "${cap.lineOf("ords").left} ${letter.right}")
        assertTrue(letter.right <= cap.byId("c").let { it.x + it.borderBoxWidth } + 0.05)
    }

    @Test
    fun an_indent_counts_in_the_least_width() {
        val root = layoutOf("""<div style="width:10pt"><p id="f" style="margin:0;float:left;text-indent:18pt">word word</p></div>""", reflow = false)
        val f = root.byId("f")
        assertTrue(f.lineOf("word").right <= f.x + f.borderBoxWidth + 0.05)
    }

    private fun LayoutBox.lineOf(word: String) = textLines().first { word in it.text }

    @Test
    fun a_word_that_fits_exactly_stays_whole() {
        val random = kotlin.random.Random(7)
        fun word(max: Int) = buildString { repeat(random.nextInt(1, max)) { append('a' + random.nextInt(26)) } }
        val broken = ArrayList<String>()
        for (k in 0 until 200) {
            val floats = List(random.nextInt(1, 4)) { word(5) }
            val text = word(7)
            val inner = floats.joinToString("") { """<span style="float:${if (random.nextBoolean()) "left" else "right"}">$it</span>""" }
            for (html in listOf("""<div style="float:left">$inner$text</div>""", """<table><tr><td>$inner$text</td><td>x</td></tr></table>""")) {
                val lines = layoutOf(html).words
                if (text !in lines || floats.any { it !in lines }) broken += "$html: $lines"
            }
        }
        assertEquals(emptyList(), broken)
    }

    @Test
    fun a_box_out_of_the_flow_is_no_narrower_than_its_min_width() {
        for (style in listOf("position:absolute;right:0", "position:absolute;left:0", "float:left", "float:right")) {
            for (reflow in listOf(true, false)) {
                val box = layoutOf("""<div style="position:relative"><div id="f" style="$style;min-width:80pt">word</div>text</div>""", reflow = reflow).byId("f")
                assertEquals(80.0, box.borderBoxWidth, 0.05, style)
            }
        }
        assertEquals(20.0, layoutOf("""<div id="f" style="position:absolute;left:0;max-width:20pt">word word word</div>""").byId("f").borderBoxWidth, 0.05)
    }

    @Test
    fun an_absolute_box_after_a_space_stands_after_the_space() {
        val root = layoutOf("""<p style="margin:0">text <span id="a" style="position:absolute">x</span>more</p>""")
        assertEquals(root.textLines().first { "more" in it.text }.runs.maxOf { it.x }, root.byId("a").x, 0.05)
        val end = layoutOf("""<p style="margin:0">text <span id="a" style="position:absolute">x</span></p>""")
        // The space ends the line there, so it collapses (#1428).
        assertEquals(end.lineOf("text").right, end.byId("a").x, 0.05)
        val rtl = layoutOf("""<p dir="rtl" style="margin:0">אחת <span id="a" style="position:absolute">x</span>שתים</p>""")
        assertEquals(rtl.textLines().first { "שתים" in it.text || "םיתש" in it.text }.runs.minByOrNull { it.x }!!.let { it.x + it.paintWidth }, rtl.byId("a").let { it.x + it.borderBoxWidth }, 0.05)
    }

    @Test
    fun lines_above_a_tall_line_keep_their_floats() {
        // The heights of the lines above a float decide where it goes.
        val tall = picture("style=\"width:40pt;height:40pt\"")
        val root = layoutOf("""<p style="margin:0">one $tall<br/>two $tall<br/>three <span id="f" style="float:right">note</span></p>""")
        assertEquals(root.lineOf("three").yTop, root.byId("f").y, 0.001)
    }

    @Test
    fun a_float_before_a_break_stays_in_the_line_that_the_break_ends() {
        val root = layoutOf("""<p style="margin:0">one <span id="f" style="float:right">two</span><br/>three</p>""")
        assertEquals(1, root.lineOf("one").asides.size)
        assertEquals(0.0, root.byId("f").y, 0.001)
        val text = EpubDocument.open(EpubFixtures.epub("""<p>one <span style="float:right">two</span><br/>three</p>"""), EpubSettings()).page(KiteLocation(0, 0)).textContent()
        assertEquals("one two\nthree", text.copyText(0, text.charCount - 1))
    }

    private fun seconds(block: () -> Unit): Double {
        val start = TimeSource.Monotonic.markNow()
        block()
        return start.elapsedNow().inWholeMilliseconds / 1000.0
    }

    /** How often a layout of [html] sets text blocks. */
    private fun layouts(html: String): Int {
        val root = BoxBuilder(StyleResolver(emptyList(), 12.0, 300.0, refHeightPt = 600.0)) { it }.build(HtmlParser.parse(html))
        val layout = BoxLayout(maxImageHeight = 10_000.0, fitToWidth = true)
        layout.layout(root, 300.0, 600.0)
        return layout.textBlockLayouts
    }

    @Test
    fun a_level_of_nesting_does_not_double_the_work() {
        fun nested(open: String, close: String, n: Int) = open.repeat(n) + "deep words" + close.repeat(n)
        for ((open, close) in listOf(
            "text <span style='white-space:nowrap;float:left;width:90%'>" to "</span>",
            "<div style='float:left;width:3pt;height:9pt'></div><div style='float:right;width:5pt;height:30pt;margin-top:12pt'></div><div style='overflow:hidden'>w words w words " to "</div>",
            "<div style='float:left;width:3pt;height:9pt'></div>w <div style='display:inline-block'>w <p>w</p>" to "</div>",
            "text <table style='float:left'><tr><td>" to "</td></tr></table>",
            "w <span style='position:absolute;right:1pt'>w " to "</span>",
        )) {
            val counts = listOf(4, 8, 16).map { layouts(nested(open, close, it)) }
            assertTrue(counts[2] < 16 * 60, "$open: $counts")
        }
    }

    @Test
    fun the_lines_above_a_float_are_not_set_again() {
        val body = "<p>" + (1..1000).joinToString("<br/>") { """text $it<span style="float:right">n</span>""" } + "</p>"
        val book = EpubFixtures.epub(body)
        val took = seconds { EpubDocument.open(book, EpubSettings()).page(KiteLocation(0, 0)) }
        assertTrue(took < 15.0, "$took s")
    }
}
