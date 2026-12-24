package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The flow-relative properties share a place in the cascade with the sides they map to (CSS Logical Properties 1; #1181). */
class LogicalPropertyTest {

    private val red = RgbColor(1.0, 0.0, 0.0)

    private fun ltr(style: String) = StyleFixtures.ofP("margin:0;$style")
    private fun rtl(style: String) = StyleFixtures.byId("""<p id="x" dir="rtl" style="margin:0;$style">x</p>""").getValue("x")

    private fun margins(s: ComputedStyle) = listOf(s.marginTopPt, s.marginRightPt, s.marginBottomPt, s.marginLeftPt)
    private fun paddings(s: ComputedStyle) = listOf(s.paddingTopPt, s.paddingRightPt, s.paddingBottomPt, s.paddingLeftPt)
    private fun borders(s: ComputedStyle) = listOf(s.borderTop, s.borderRight, s.borderBottom, s.borderLeft).map { it.effective }

    @Test
    fun margins_and_paddings_follow_the_direction() {
        val style = "margin-block-start:1pt;margin-inline-end:2pt;margin-block-end:3pt;margin-inline-start:4pt"
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), margins(ltr(style)))
        assertEquals(listOf(1.0, 4.0, 3.0, 2.0), margins(rtl(style)))
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), paddings(ltr(style.replace("margin", "padding"))))
        assertEquals(listOf(1.0, 4.0, 3.0, 2.0), paddings(rtl(style.replace("margin", "padding"))))
        val css = StyleFixtures.ofP("margin:0;direction:rtl;margin-inline-start:4pt")
        assertEquals(4.0, css.marginRightPt, "the property direction counts too")
    }

    @Test
    fun the_two_value_shorthands() {
        assertEquals(listOf(1.0, 4.0, 2.0, 3.0), margins(ltr("margin-block:1pt 2pt;margin-inline:3pt 4pt")))
        assertEquals(listOf(1.0, 3.0, 1.0, 3.0), paddings(ltr("padding-block:1pt;padding-inline:3pt")))
        assertEquals(listOf(0.0, 3.0, 0.0, 4.0), margins(rtl("margin-inline:3pt 4pt")))
    }

    @Test
    fun the_later_declaration_wins() {
        assertEquals(24.0, ltr("margin-left:1em;margin-inline-start:2em").marginLeftPt)
        assertEquals(12.0, ltr("margin-inline-start:2em;margin-left:1em").marginLeftPt)
        assertEquals(12.0, ltr("margin-inline-start:2em;margin:1em").marginLeftPt)
        assertEquals(0.0, StyleFixtures.byId("""<ul id="x"><li>x</li></ul>""", "ul{padding-inline-start:0}").getValue("x").paddingLeftPt, "over the user-agent sheet")
    }

    @Test
    fun borders() {
        assertEquals(listOf(0.0, 0.0, 0.0, 3.0), borders(ltr("border-inline-start:3pt solid red")))
        assertEquals(listOf(0.0, 3.0, 0.0, 0.0), borders(rtl("border-inline-start:3pt solid red")))
        assertEquals(red, rtl("border-inline-start:3pt solid red").borderRight.color)
        assertEquals(listOf(2.0, 0.0, 2.0, 0.0), borders(ltr("border-block:2pt solid")))
        assertEquals(listOf(0.0, 2.0, 0.0, 2.0), borders(ltr("border-inline:2pt solid")))
        assertEquals(listOf(1.0, 0.0, 2.0, 0.0), borders(ltr("border-block-style:solid;border-block-width:1pt 2pt")))
        assertEquals(red, ltr("border-block-end:1pt solid;border-block-end-color:red").borderBottom.color)
    }

    @Test
    fun sizes_and_insets() {
        val s = ltr("inline-size:50pt;block-size:60pt;min-inline-size:1pt;max-inline-size:90pt;min-block-size:2pt;max-block-size:91pt")
        assertEquals(listOf<Double?>(50.0, 60.0, 1.0, 90.0, 2.0, 91.0), listOf(s.widthPt, s.heightPt, s.minWidthPt, s.maxWidthPt, s.minHeightPt, s.maxHeightPt))
        val i = ltr("inset-inline-start:4pt;inset-block-end:3pt")
        assertEquals(listOf(null, null, 3.0, 4.0), listOf(i.topPt, i.rightPt, i.bottomPt, i.leftPt))
        val r = rtl("inset-inline:1pt 2pt;inset-block:5pt")
        assertEquals(listOf<Double?>(5.0, 1.0, 5.0, 2.0), listOf(r.topPt, r.rightPt, r.bottomPt, r.leftPt))
        val all = ltr("inset:1pt 2pt 3pt 4pt")
        assertEquals(listOf<Double?>(1.0, 2.0, 3.0, 4.0), listOf(all.topPt, all.rightPt, all.bottomPt, all.leftPt))
    }

    @Test
    fun percentages_autos_and_the_wide_keywords() {
        assertEquals(30.0, ltr("margin-inline-start:10%").within(300.0).marginLeftPt)
        assertEquals(true, ltr("margin-inline:auto").marginLeftAuto)
        assertEquals(true, ltr("margin-inline:auto").marginRightAuto)
        assertEquals(0.0, ltr("margin-left:9pt;margin-inline-start:initial").marginLeftPt)
        val child = StyleFixtures.byId("""<div style="margin-left:7pt"><p id="x">x</p></div>""", "p{margin-inline-start:inherit}").getValue("x")
        assertEquals(7.0, child.marginLeftPt)
        assertNull(ltr("width:9pt;inline-size:auto").widthPt)
    }

    @Test
    fun start_and_end_floats_and_clears() {
        assertEquals(CssFloat.LEFT, ltr("float:inline-start").cssFloat)
        assertEquals(CssFloat.RIGHT, rtl("float:inline-start").cssFloat)
        assertEquals(CssClear.RIGHT, ltr("clear:inline-end").clear)
        assertEquals(TextAlign.START, ltr("text-align:start").textAlign)
    }
}
