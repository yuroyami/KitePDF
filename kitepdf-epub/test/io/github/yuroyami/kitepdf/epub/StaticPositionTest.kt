package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The static position of an absolute box, the place that it would have in the flow (CSS 2.1, 10.3.7; #1428).
 * The places are what Chromium gives in a column of 300 points.
 */
class StaticPositionTest {

    private val box = """<span id="a" style="position:absolute">x</span>"""
    private fun float(side: String) = """<div style="float:$side;width:40pt;height:60pt"></div>"""
    private fun p(inner: String, style: String = "") = """<p style="margin:0;$style">$inner</p>"""

    /** The start side of the box in [html]: its left side, or in a column from right to left its right side. */
    private fun start(html: String, rtl: Boolean): Double {
        val markup = if (rtl) html.replace(Regex("text(?!-)"), "אחת") else html
        val a = layoutOf("""<div dir="${if (rtl) "rtl" else "ltr"}">$markup</div>""", "#a{text-indent:0}").byId("a")
        return if (rtl) a.x + a.borderBoxWidth else a.x
    }

    /** The box in [html] stands [from] points after the start of the column, in both directions. */
    private fun assertStart(from: Double, html: String) {
        assertEquals(from, start(html, rtl = false), 0.05, html)
        assertEquals(300 - from, start(html, rtl = true), 0.05, "from the right: $html")
    }

    @Test
    fun the_first_box_of_a_paragraph_stands_after_the_indent() {
        assertStart(30.0, p("${box}text", "text-indent:30pt"))
        assertStart(30.0, p(box, "text-indent:30pt"))
        assertStart(30.0, p(box, "text-indent:10%"))
        assertStart(0.0, p("text<br/>$box", "text-indent:30pt"))
        assertStart(30.0, """<div style="text-indent:30pt">$box</div>""")
        assertStart(30.0, p("$box${picture("style=\"width:20pt;height:20pt\"")}", "text-indent:30pt"))
    }

    @Test
    fun a_line_without_text_starts_beside_the_floats() {
        for (rtl in listOf(false, true)) {
            val side = float(if (rtl) "right" else "left")
            val other = float(if (rtl) "left" else "right")
            fun from(html: String) = start(html, rtl).let { if (rtl) 300 - it else it }
            assertEquals(40.0, from(side + p(box)), 0.05)
            assertEquals(0.0, from(other + p(box)), 0.05)
            assertEquals(40.0, from(p(side.replace("div", "span") + box)), 0.05)
            assertEquals(70.0, from(side + p(box, "text-indent:30pt")), 0.05)
            assertEquals(40.0, from(side + p("text<br/>$box")), 0.05)
            assertEquals(40.0, from(side + p("$box<br/>text")), 0.05)
            assertEquals(150.0, from(float("left") + float("right") + p(box, "text-align:center")), 0.05)
        }
    }

    @Test
    fun a_box_after_the_last_break_stands_in_the_next_line() {
        val root = layoutOf(p("text<br/>$box"))
        assertEquals(root.lineOf("text").let { it.yTop + it.height }, root.byId("a").y, 0.05)
        assertEquals(0.0, root.byId("a").x, 0.05)
        val before = layoutOf(p("text$box<br/>"))
        assertEquals(0.0, before.byId("a").y, 0.05)
        assertEquals(before.lineOf("text").right, before.byId("a").x, 0.05)
    }

    /** Also where text follows, and with no text before the break (#1465). */
    @Test
    fun a_box_after_a_break_stands_in_the_line_of_the_break() {
        val hung = """<span id="a" style="float:left;width:40pt;height:9pt"></span>"""
        for (rtl in listOf(false, true)) for (what in listOf(box, hung)) for (before in listOf("<br/>", "<br/><br/>", "more<br/>", "more<br/><br/>")) {
            val html = """<div dir="${if (rtl) "rtl" else "ltr"}">${p("$before${what}text")}</div>"""
            val root = layoutOf(html)
            assertEquals(root.lineOf("text").yTop, root.byId("a").y, 0.05, html)
            assertTrue(root.byId("a").y > 0, html)
        }
    }

    @Test
    fun a_space_that_ends_the_line_has_no_width() {
        for (rtl in listOf(false, true)) {
            val markup = if (rtl) "אחת" else "text"
            fun check(html: String, space: Boolean) {
                val root = layoutOf("""<div dir="${if (rtl) "rtl" else "ltr"}">$html</div>""")
                val a = root.byId("a")
                val texts = root.textLines().flatMap { it.runs }.filter { run -> run.sources != null && run.glyphs.any { it.text != "x" && it.text.isNotBlank() } }
                val gap = if (rtl) texts.minOf { it.x } - a.x - a.borderBoxWidth else a.x - texts.maxOf { it.x + it.paintWidth }
                assertEquals(if (space) 3.0 else 0.0, gap, 0.05, html)
            }
            check(p("$markup $box"), space = false)
            check(p("$markup $box "), space = false)
            check(p("$markup <b>$box</b>"), space = false)
            check(p("$markup $box<span style='position:absolute'>x</span>"), space = false)
            check(p("$markup $box", "text-align:center"), space = false)
            // White space that is kept does not collapse.
            check(p("$markup $box", "white-space:pre-wrap"), space = false)
        }
    }

    @Test
    fun a_space_before_more_text_counts() {
        for (rtl in listOf(false, true)) for (html in listOf(p("text ${box}more"), p("text $box more"))) {
            val markup = if (rtl) html.replace("text", "אחת").replace("more", "שתים") else html
            val root = layoutOf("""<div dir="${if (rtl) "rtl" else "ltr"}">$markup</div>""")
            val a = root.byId("a")
            val runs = root.textLines().first { it.runs.size > 1 || it.glyphsOf() > 3 }.runs.filter { it.sources != null }
            if (rtl) assertEquals(runs.minByOrNull { it.x }!!.let { it.x + it.paintWidth }, a.x + a.borderBoxWidth, 0.05, html)
            else assertEquals(runs.maxOf { it.x }, a.x, 0.05, html)
        }
    }

    private fun PositionedLine.glyphsOf() = runs.sumOf { it.glyphs.size }

    @Test
    fun a_line_without_text_starts_where_its_alignment_puts_it() {
        assertStart(150.0, p(box, "text-align:center"))
        assertStart(300.0, p(box, "text-align:end"))
        assertStart(0.0, p(box, "text-align:justify"))
        assertStart(180.0, p(box, "text-align:center;text-indent:30pt"))
    }

    /** The box of a block has its place under the text before it, which is a line of its own with no indent. */
    @Test
    fun a_block_ignores_the_indent_and_the_floats() {
        val block = """<div id="a" style="position:absolute">x</div>"""
        assertStart(0.0, float("left") + block)
        assertStart(0.0, float("right") + block)
        assertStart(0.0, """<div style="text-indent:30pt">${block}text</div>""")
        assertStart(0.0, """<div style="text-indent:30pt">$block</div>""")
    }

    @Test
    fun the_marker_of_a_list_item_is_none_of_its_text() {
        for (inner in listOf(box, "${box}text")) assertStart(30.0, """<ul style="margin:0;padding:0 30pt"><li>$inner</li></ul>""")
    }

    @Test
    fun a_box_after_the_break_that_ends_the_text_stands_below_it_as_a_block_too() {
        for ((lines, html) in listOf(
            1 to "<br/>X", 1 to "text<br/>X", 2 to "text<br/><br/>X", 2 to "<br/><br/>X", 1 to "textX", 1 to "text<br/>Xmore", 2 to "text<br/>more<br/>X", 0 to "X",
            1 to "<span style='white-space:pre'>text\n</span>X", 2 to "<span style='white-space:pre'>text\n\n</span>X", 1 to "<span style='white-space:pre'>\n</span>X",
        )) for (block in listOf(true, false)) {
            val root = layoutOf(p(html.replace("X", if (block) box.replace("absolute", "absolute;display:block") else box), "font-size:10pt;line-height:20pt"))
            val expected = if (html == "textX" && !block) 0 else lines
            assertEquals(20.0 * expected, root.byId("a").y, 0.05, "$block $html")
        }
    }
}
