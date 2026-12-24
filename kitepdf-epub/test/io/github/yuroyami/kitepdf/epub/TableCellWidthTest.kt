package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Columns from the right (CSS 2.1, 17.5; #1222). */
class TableCellWidthTest {

    // ---- #1222 ----

    private val rtl = "table{border-spacing:0} td{padding:0;width:50pt;text-align:left}"

    private fun columns(html: String, css: String = rtl): Map<String, Double> =
        layoutOf(html, css, width = 304.0).all().filterIsInstance<BlockBox>().filter { it.source?.tag == "td" }.associate { it.textLines().first().text to it.x }

    @Test
    fun the_first_column_is_at_the_right() {
        val cases = listOf(
            """<table dir="rtl"><tr><td>one</td><td>two</td></tr></table>""",
            """<div dir="rtl"><table><tr><td>one</td><td>two</td></tr></table></div>""",
            """<table dir="rtl"><col width="100"/><col/><tr><td>one</td><td>two</td></tr></table>""",
        )
        for (html in cases) {
            val at = columns(html)
            assertTrue(at.getValue("one") > at.getValue("two"), "$html $at")
        }
    }

    @Test
    fun spans_run_from_the_right() {
        val at = columns(
            """<table dir="rtl"><tr><td colspan="2">wide</td><td rowspan="2">tall</td></tr><tr><td>a</td><td>b</td></tr></table>""",
        )
        assertEquals(at.getValue("wide"), at.getValue("b"), 0.05)
        assertEquals(at.getValue("wide") + 50.0, at.getValue("a"), 0.05)
        assertEquals(at.getValue("wide") - 50.0, at.getValue("tall"), 0.05)
    }

    @Test
    fun collapsed_borders_meet_the_cells_beside_them() {
        val root = layoutOf(
            """<table dir="rtl" style="border-collapse:collapse"><tr><td id="a" style="border:1pt solid">a</td><td id="b" style="border:3pt solid">b</td></tr></table>""", rtl,
        )
        val a = root.byId("a").style
        val b = root.byId("b").style
        // b stands at the left of a, so its right border and a's left one share the edge, and the wider one wins.
        assertEquals(0.0, a.borderLeft.effective)
        assertEquals(1.0, a.borderRight.effective)
        assertEquals(3.0, b.borderRight.effective)
        assertEquals(3.0, b.borderLeft.effective)
    }
}
