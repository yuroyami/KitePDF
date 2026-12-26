package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A box that shrinks to fit its content is as wide as the pictures and formulas in it (CSS 2.1, 10.3.5 and 17.5.2.2; #1201). */
class PictureRoomTest {

    private fun size(html: String): Pair<Double, Double> {
        val root = layoutOf(html, width = 304.0)
        root.all().filterIsInstance<ImageBox>().firstOrNull()?.let { return it.drawWidth to it.drawHeight }
        return root.textLines().flatMap { it.images }.first().let { it.width to it.height }
    }

    private fun assertSize(w: Double, h: Double, html: String) {
        val (width, height) = size(html)
        assertEquals(w, width, 0.1, html)
        assertEquals(h, height, 0.1, html)
    }

    @Test
    fun a_floated_box_is_as_wide_as_its_picture() {
        for (style in listOf("", "display:block")) {
            assertSize(300.0, 225.0, """<div style="float:left">${picture("style=\"$style\"")}</div><p>words after</p>""")
            assertSize(300.0, 225.0, """<div style="float:left">${picture("style=\"$style\"")}<p>cap</p></div>""")
        }
        assertSize(120.0, 90.0, """<div style="float:left">${picture("style=\"width:120pt\"")}</div>""")
        val root = layoutOf("""<div id="f" style="float:left">${picture("style=\"display:block;width:120pt\"")}<p style="margin:0">${"word ".repeat(9)}</p></div>""", width = 304.0)
        assertTrue(root.byId("f").borderBoxWidth >= 120.0)
    }

    @Test
    fun a_wide_picture_shrinks_to_the_room_and_no_further() {
        val (w, _) = size("""<table cellspacing="0" cellpadding="0"><tr><td>${picture()}</td><td>short</td></tr></table>""")
        assertTrue(w in 270.0..285.0, "the room beside the other cell: $w")
        assertSize(150.0, 112.5, """<div style="width:150pt"><div style="float:left">${picture()}</div></div>""")
    }

    @Test
    fun a_picture_with_a_width_in_percent_does_not_widen_its_column() {
        val words = "word ".repeat(20).trim()
        for (style in listOf("width:100%", "width:50%", "max-width:100%", "display:block;width:100%", "display:block;max-width:100%")) {
            fun left(cell: String): Double {
                val html = """<table cellspacing="0" cellpadding="0"><tr><td $cell>${picture("style=\"$style\"")}<br/>w</td><td>$words</td></tr></table>"""
                return layoutOf(html, width = 304.0).textLines().first { "word" in it.text }.left
            }
            assertEquals(91.2, left("style=\"width:30%\""), 0.1, style)
            assertEquals(60.0, left("style=\"width:60pt\""), 0.1, style)
            assertTrue(left("") < 180.0, "$style: ${left("")}")
        }
    }

    @Test
    fun the_other_boxes_that_shrink_to_fit() {
        assertSize(300.0, 225.0, """<div style="display:inline-block"><div>${picture()}</div></div>""")
        assertSize(300.0, 225.0, """<div style="display:flex"><div>${picture()}</div></div>""")
        assertSize(300.0, 225.0, """<div style="position:relative;height:300pt"><div style="position:absolute;right:0">${picture()}</div></div>""")
    }

    @Test
    fun a_formula_is_measured_at_its_width() {
        val sum = "<math><mrow><mi>a</mi><mo>+</mo><mi>b</mi><mo>+</mo><mi>c</mi><mo>=</mo><mn>100000</mn></mrow></math>"
        val root = layoutOf("""<table><tr><td id="c">$sum</td><td>${"word ".repeat(60)}</td></tr></table>""", width = 304.0)
        val math = root.textLines().flatMap { it.maths }.single()
        assertTrue(root.byId("c").borderBoxWidth >= math.box.width, "${root.byId("c").borderBoxWidth} for ${math.box.width}")
    }
}
