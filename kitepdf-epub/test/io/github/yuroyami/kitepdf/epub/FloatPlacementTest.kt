package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where a float stands, what keeps clear of it, and how wide it is (CSS 2.1, 9.4.1, 9.5 and 10.2). */
class FloatPlacementTest {

    private val words = "words of the paragraph that stands beside the picture and goes on for a while after it so that it needs many lines of text in the column, some of them below the picture where nothing stands beside them any more"

    private fun assertBox(box: LayoutBox, x: Double, y: Double, message: String? = null) {
        assertEquals(x, box.x, 0.05, message)
        assertEquals(y, box.y, 0.05, message)
    }

    // ---- margins (#1190) ----

    @Test
    fun a_float_keeps_its_margins_clear() {
        val margin = "margin:10pt 20pt 10pt 5pt"
        val cases = listOf(
            picture("""id="f" style="float:left;width:50pt;$margin""""),
            """<div id="f" style="float:left;width:50pt;height:37.5pt;$margin"></div>""",
            """<table id="f" style="float:left;width:50pt;$margin;border-spacing:0"><tr><td style="padding:0;height:37.5pt">a</td></tr></table>""",
        )
        for (float in cases) {
            val root = layoutOf("""$float<p style="margin:0">$words</p>""")
            assertBox(root.byId("f"), 5.0, 10.0, float)
            assertEquals(75.0, root.lineOf("words of").left, 0.05, float)
            val below = root.textLines().first { it.yTop >= 57.6 && "words of" !in it.text }
            assertEquals(0.0, below.left, 0.05, "the lines below the float are whole again")
        }
    }

    @Test
    fun a_right_float_keeps_its_margins_clear() {
        val root = layoutOf("""<div id="f" style="float:right;width:50pt;height:40pt;margin:0 5pt 10pt 20pt"></div><p style="margin:0">$words</p>""", width = 328.0)
        assertEquals(323.0, root.byId("f").let { it.x + it.borderBoxWidth }, 0.05)
        assertTrue(root.textLines().filter { it.yTop < 50.0 }.all { it.right <= 253.05 })
    }

    @Test
    fun clear_goes_below_the_bottom_margin() {
        val root = layoutOf("""<div style="float:left;width:50pt;height:50pt;margin-bottom:20pt"></div><p style="margin:0;clear:both">next</p>""")
        assertEquals(70.0, root.lineOf("next").yTop, 0.05)
    }

    @Test
    fun a_negative_margin_pulls_a_float_out() {
        val root = layoutOf("""<div id="f" style="float:left;width:50pt;height:20pt;margin-left:-10pt"></div><p style="margin:0">$words</p>""")
        assertBox(root.byId("f"), -10.0, 0.0)
        assertEquals(40.0, root.lineOf("words of").left, 0.05)
    }

    // ---- side by side (#1223) ----

    @Test
    fun floats_on_one_side_share_a_row() {
        fun float(id: String) = """<div id="$id" style="float:left;width:90pt;height:30pt;margin:0 5pt"></div>"""
        val three = layoutOf(float("a") + float("b") + float("c") + """<p style="margin:0">$words</p>""")
        assertBox(three.byId("a"), 5.0, 0.0)
        assertBox(three.byId("b"), 105.0, 0.0)
        assertBox(three.byId("c"), 205.0, 0.0)
        val drop = layoutOf(float("a") + float("b") + float("c"), width = 250.0)
        assertBox(drop.byId("b"), 105.0, 0.0)
        assertBox(drop.byId("c"), 5.0, 30.0, "the third goes to the next row")
        val pair = layoutOf("""<div>${picture("id=\"a\" style=\"float:left;width:75pt\"")}${picture("id=\"b\" style=\"float:left;width:75pt\"")}<p style="margin:0">text after</p></div>""")
        assertBox(pair.byId("b"), 75.0, 0.0)
        assertEquals(150.0, pair.lineOf("text").left, 0.05)
    }

    @Test
    fun right_floats_go_from_the_right() {
        val root = layoutOf("""<div id="a" style="float:right;width:50pt;height:30pt"></div><div id="b" style="float:right;width:50pt;height:30pt"></div>""")
        assertBox(root.byId("a"), 250.0, 0.0)
        assertBox(root.byId("b"), 200.0, 0.0)
    }

    @Test
    fun a_left_and_a_right_float_never_overlap() {
        val root = layoutOf("""<div id="a" style="float:left;width:200pt;height:30pt"></div><div id="b" style="float:right;width:200pt;height:30pt"></div>""")
        assertBox(root.byId("a"), 0.0, 0.0)
        assertBox(root.byId("b"), 100.0, 30.0)
    }

    @Test
    fun three_floats_of_a_third_share_one_row() {
        val third = """<div style="float:left;width:33%">col</div>"""
        val root = layoutOf("<div>$third$third$third</div>")
        assertEquals(listOf(0.0, 99.0, 198.0), root.textLines().map { it.left.let { x -> kotlin.math.round(x) } })
        assertEquals(1, root.textLines().map { it.yTop }.distinct().size)
    }

    // ---- percentages (#1191) ----

    @Test
    fun a_percentage_is_of_the_parent_once() {
        val body = layoutOf("""<div style="margin:0 12pt"><div id="f" style="float:left;width:60%">left column words here</div></div>""", width = 328.0)
        assertEquals(182.4, body.byId("f").borderBoxWidth, 0.05)
        val inner = layoutOf("""<div style="width:50%"><div id="f" style="float:left;width:60%;padding:0 10%;margin-left:5%">x</div></div>""")
        val f = inner.byId("f")
        assertEquals(120.0, f.borderBoxWidth, 0.05)
        assertEquals(7.5, f.x, 0.05)
        assertEquals(22.5, inner.lineOf("x").left, 0.05)
        assertEquals(80.0, layoutOf("""<div id="f" style="float:left;width:80pt">x</div>""").byId("f").borderBoxWidth, 0.05)
    }

    // ---- formatting contexts (#1193) ----

    @Test
    fun a_table_stands_beside_a_float() {
        val root = layoutOf("""${picture("id=\"f\" style=\"float:left;width:150pt\"")}<table id="t" border="1"><tr><td>cell one</td><td>cell two</td></tr></table>""")
        assertEquals(150.0, root.byId("t").x, 0.05)
        assertEquals(listOf("cell one", "cell two"), root.byId("t").textLines().map { it.text })
    }

    @Test
    fun a_block_picture_stands_beside_a_float_or_below_it() {
        fun second(width: String) = layoutOf("""${picture("style=\"float:left;width:150pt\"")}${picture("id=\"b\" style=\"display:block;width:$width\"")}""").byId("b")
        assertBox(second("100pt"), 150.0, 0.0)
        assertBox(second("200pt"), 0.0, 112.5)
    }

    @Test
    fun a_block_that_clips_stands_beside_a_float() {
        val root = layoutOf("""<div style="float:left;width:150pt;height:30pt"></div><div id="b" style="overflow:hidden;background:#eee">$words</div>""")
        val b = root.byId("b")
        assertBox(b, 150.0, 0.0)
        assertEquals(150.0, b.borderBoxWidth, 0.05)
        assertTrue(b.textLines().all { it.left >= 149.95 })
        val wide = layoutOf("""<div style="float:left;width:150pt;height:30pt"></div><div id="b" style="overflow:hidden;width:200pt">x</div>""")
        assertBox(wide.byId("b"), 0.0, 30.0)
    }

    @Test
    fun a_box_narrows_for_a_lower_float_too() {
        val root = layoutOf(
            """<div style="float:left;width:50pt;height:20pt"></div><div style="float:left;clear:left;width:100pt;height:40pt"></div>""" +
                """<div id="b" style="overflow:hidden;height:50pt">x</div>""",
        )
        assertBox(root.byId("b"), 100.0, 0.0)
    }

    @Test
    fun the_text_of_a_float_ignores_the_floats_around_it() {
        val root = layoutOf(
            """<div style="float:left;width:60%">left column words here</div><div id="r" style="float:right;width:60%">right column words here</div>""",
        )
        val r = root.byId("r")
        assertEquals(listOf("right column words here"), r.textLines().map { it.text })
        assertEquals(r.x, r.textLines().single().left, 0.05)
    }

    @Test
    fun a_plain_paragraph_still_wraps_around_a_float() {
        val root = layoutOf("""<div style="float:left;width:150pt;height:30pt"></div><p id="p" style="margin:0;background:#eee">$words</p>""")
        assertBox(root.byId("p"), 0.0, 0.0, "the background of the paragraph runs under the float")
        assertEquals(150.0, root.lineOf("words of").left, 0.05)
        assertEquals(0.0, root.textLines().last().left, 0.05)
    }

    @Test
    fun a_float_moves_down_with_the_margin_of_the_paragraph_after_it() {
        val root = layoutOf("""<div><div id="f" style="float:left;width:50pt;height:30pt"></div><p style="margin:20pt 0">$words</p></div>""")
        assertEquals(root.lineOf("words of").yTop, root.byId("f").y, 0.05)
    }

    // ---- a line break that clears (#1176) ----

    @Test
    fun a_line_break_clears_the_floats() {
        val float = picture("style=\"float:left;width:50pt\"")
        for (br in listOf("""<br clear="all"/>""", """<br style="clear:both"/>""", """<br clear="left"/>""", """<span><br clear="both"/></span>""")) {
            val root = layoutOf("""<p style="margin:0">${float}text${br}below</p>""")
            assertEquals(50.0, root.lineOf("text").left, 0.05, br)
            assertEquals(0.0, root.lineOf("below").left, 0.05, br)
            assertEquals(37.5, root.lineOf("below").yTop, 0.05, br)
        }
        val other = layoutOf("""<p style="margin:0">${picture("style=\"float:right;width:50pt\"")}text<br clear="left"/>below</p>""")
        assertTrue(other.lineOf("below").yTop < 20.0, "clear: left ignores a right float")
    }

    @Test
    fun a_break_at_the_end_of_its_block_clears_for_what_follows() {
        val root = layoutOf("""${picture("style=\"float:left;width:50pt\"")}text<br clear="all"/><p style="margin:0">next</p>""")
        assertTrue(root.lineOf("next").yTop >= 37.5)
        assertEquals(0.0, root.lineOf("next").left, 0.05)
    }

    @Test
    fun a_break_without_a_box_breaks_nothing() {
        val root = layoutOf("""<p>one<br style="display:none"/>two</p>""")
        assertEquals(1, root.textLines().size)
    }

    @Test
    fun a_word_that_does_not_fit_beside_a_float_goes_below_it() {
        for (side in listOf("left", "right")) {
            val root = layoutOf("""<div id="f" style="float:$side;width:290pt;height:50pt"></div><p style="margin:0">extraordinary words</p>""")
            assertEquals(50.0, root.lineOf("extraordinary words").yTop, 0.05, side)
            assertEquals(0.0, root.lineOf("extraordinary words").left, 0.05, side)
            val whole = layoutOf("""<div style="float:$side;width:300pt;height:50pt"></div><p style="margin:0">a b</p>""")
            assertEquals(50.0, whole.lineOf("a b").yTop, 0.05, side)
        }
        val second = layoutOf("""<div style="float:left;width:240pt;height:50pt"></div><p style="margin:0">short extraordinary words</p>""")
        assertEquals(0.0, second.lineOf("short").yTop, 0.05)
        assertEquals(50.0, second.lineOf("extraordinary words").yTop, 0.05, "the second line goes down, the first one stays")
    }
}
