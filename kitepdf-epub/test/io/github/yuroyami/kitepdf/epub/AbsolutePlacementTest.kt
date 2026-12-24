package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where an absolute or a relative box stands, and how large it is (CSS 2.1, 9.3.2, 10.3.7 and 10.6.4). */
class AbsolutePlacementTest {

    private fun assertBox(box: LayoutBox, x: Double, y: Double, message: String? = null) {
        assertEquals(x, box.x, 0.05, message)
        assertEquals(y, box.y, 0.05, message)
    }

    private fun holder(inner: String) = """<div id="cb" style="position:relative;width:200pt;height:100pt">$inner</div>"""

    // ---- #1170 ----

    @Test
    fun right_alone_places_a_box_as_wide_as_its_text() {
        val root = layoutOf(holder("""<div style="position:absolute;right:10pt;top:10pt">12</div>"""))
        assertEquals(190.0, root.lineOf("12").right, 0.05)
        assertEquals(10.0, root.lineOf("12").yTop, 0.05)
    }

    @Test
    fun long_text_wraps_at_the_container() {
        val root = layoutOf(holder("""<div id="b" style="position:absolute;right:0">${"word ".repeat(30)}</div>"""))
        assertBox(root.byId("b"), 0.0, 0.0)
        assertEquals(200.0, root.byId("b").borderBoxWidth, 0.05)
        assertTrue(root.byId("b").textLines().size > 2)
    }

    @Test
    fun no_offset_keeps_the_place_in_the_flow() {
        val body = "<div style=\"margin:0 12pt\"><p style=\"margin:0\">before</p>%s<p style=\"margin:0\">after</p></div>"
        val block = layoutOf(body.replace("%s", """<div id="b" style="position:absolute">text</div>"""))
        assertBox(block.byId("b"), 12.0, 16.8)
        assertEquals(16.8, block.lineOf("after").yTop, 0.05)
        val inline = layoutOf("""<p style="margin:0">before <span id="b" style="position:absolute">text</span>after</p>""")
        assertEquals("before after", inline.lineOf("after").text)
        val b = inline.byId("b")
        assertEquals(0.0, b.y, 0.05)
        assertTrue(b.x > 20.0 && b.x < inline.lineOf("after").right, "at its place in the line: ${b.x}")
    }

    @Test
    fun auto_margins_share_the_room_between_the_offsets() {
        fun box(style: String) = layoutOf(holder("""<div id="b" style="position:absolute;$style">x</div>""")).byId("b")
        assertBox(box("left:0;right:0;margin:auto;width:50pt"), 75.0, 0.0)
        assertBox(box("left:0;right:20pt;margin-left:auto;width:50pt"), 130.0, 0.0)
        assertBox(box("inset:0;margin:auto;width:50pt;height:20pt"), 75.0, 40.0)
        assertBox(box("left:10pt;top:10pt;margin:5pt;width:50pt"), 15.0, 15.0)
        assertBox(box("right:10pt;bottom:10pt;margin:5pt;width:50pt;height:20pt"), 135.0, 65.0)
    }

    @Test
    fun both_offsets_of_an_axis_give_the_size() {
        val b = layoutOf(holder("""<div id="b" style="position:absolute;left:10pt;right:20pt;top:10pt;bottom:30pt"><div id="c" style="position:absolute;bottom:0;right:0;width:10pt;height:10pt"></div></div>"""))
        assertEquals(170.0, b.byId("b").borderBoxWidth, 0.05)
        assertEquals(60.0, b.byId("b").borderBoxHeight, 0.05)
        assertBox(b.byId("c"), 170.0, 60.0, "a box inside measures from the full height")
    }

    @Test
    fun a_box_with_all_its_offsets_keeps_its_place() {
        val b = layoutOf("""<div id="b" style="position:absolute;left:40pt;top:50pt;width:120pt">text</div>""", reflow = false).byId("b")
        assertBox(b, 40.0, 50.0)
        assertEquals(120.0, b.borderBoxWidth, 0.05)
    }

    @Test
    fun right_to_left_text_keeps_the_right_edge() {
        val root = layoutOf("""<div dir="rtl"><p style="margin:0">x</p><div id="b" style="position:absolute">text</div></div>""")
        assertEquals(300.0, root.byId("b").let { it.x + it.borderBoxWidth }, 0.05)
    }

    // ---- percentages (#1191, #1210) ----

    @Test
    fun a_percent_width_is_of_the_containing_block() {
        val page = layoutOf("""<div id="b" style="position:absolute;width:50%">x</div>""", width = 450.0, reflow = false)
        assertEquals(225.0, page.byId("b").borderBoxWidth, 0.05)
        val inner = layoutOf(holder("""<div id="b" style="position:absolute;width:25%">x</div>"""))
        assertEquals(50.0, inner.byId("b").borderBoxWidth, 0.05)
    }

    @Test
    fun percent_offsets_are_of_the_width_and_of_the_height() {
        val page = layoutOf(
            """<div id="a" style="position:absolute;left:10%;top:10%;width:225pt;height:300pt"><div id="b" style="position:absolute;left:50%;top:50%;height:50%">x</div></div>""",
            width = 450.0, reflow = false,
        )
        assertBox(page.byId("a"), 45.0, 60.0)
        assertBox(page.byId("b"), 45.0 + 112.5, 60.0 + 150.0)
        assertEquals(150.0, page.byId("b").borderBoxHeight, 0.05)
        val child = layoutOf(holder("""<div id="b" style="position:absolute;left:50%;top:50%">x</div>"""))
        assertBox(child.byId("b"), 100.0, 50.0)
        val low = layoutOf("""<div id="b" style="position:absolute;bottom:10%;height:20pt">x</div>""", width = 450.0, reflow = false)
        assertEquals(520.0, low.byId("b").y, 0.05)
    }

    @Test
    fun percent_offsets_of_a_relative_box() {
        val root = layoutOf("""<div style="width:200pt"><div id="b" style="position:relative;left:50%;top:10%">x</div></div>""")
        assertBox(root.byId("b"), 100.0, 0.0, "a share of an auto height moves nothing")
        val tall = layoutOf("""<div style="width:200pt;height:100pt"><div id="b" style="position:relative;top:10%">x</div></div>""")
        assertBox(tall.byId("b"), 0.0, 10.0)
    }

    @Test
    fun a_box_as_wide_as_its_text_counts_how_the_text_is_set() {
        for (style in listOf("font-variant:small-caps", "letter-spacing:4pt", "word-spacing:12pt", "font-weight:bold;letter-spacing:2pt;font-variant:small-caps")) {
            val box = layoutOf(holder("""<h2 id="b" style="position:absolute;font-size:12pt;$style">The Dubliners</h2>""")).byId("b")
            // Small capitals and wide letters read with other cases and spaces, and still on one line.
            assertEquals(listOf("thedubliners"), box.textLines().map { line -> line.text.filter { it.isLetter() }.lowercase() }, style)
        }
    }
}
