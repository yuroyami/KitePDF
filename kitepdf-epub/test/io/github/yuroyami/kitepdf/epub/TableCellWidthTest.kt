package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The widths of cells in the automatic table layout (CSS 2.1, 17.5.2.2; #1226), and columns from the right (17.5; #1222). */
class TableCellWidthTest {

    private val css = "table{border-spacing:0} td{padding:0}"

    private fun x(html: String, word: String) = layoutOf(html, css, width = 304.0).lineOf(word).left

    // ---- #1226 ----

    @Test
    fun a_share_of_the_table() {
        for (cell in listOf("width=\"20%\"", "style=\"width:20%\"")) {
            assertEquals(60.8, x("""<table width="100%"><tr><td $cell>a</td><td width="80%">b</td></tr></table>""", "b"), 0.05)
            assertEquals(60.8, x("""<table width="100%"><tr><td $cell>a</td><td>b</td></tr></table>""", "b"), 0.05)
        }
    }

    @Test
    fun a_width_in_points() {
        assertEquals(100.0, x("""<table><tr><td style="width:100pt">a</td><td>b</td></tr></table>""", "b"), 0.05)
        assertEquals(110.0, x("""<table><tr><td style="width:100pt;padding:0 5pt">a</td><td>b</td></tr></table>""", "b"), 0.05)
        assertEquals(100.0, x("""<table width="100%"><tr><td style="width:100pt">a</td><td>b</td></tr></table>""", "b"), 0.05)
    }

    @Test
    fun a_cell_over_two_columns() {
        val html = """<table><tr><td colspan="2" style="width:100pt">a</td><td>c</td></tr><tr><td>x</td><td>y</td><td>z</td></tr></table>"""
        assertEquals(100.0, x(html, "z"), 0.05)
        val share = """<table width="100%"><tr><td colspan="2" width="50%">a</td><td>c</td></tr><tr><td>x</td><td>y</td><td>z</td></tr></table>"""
        assertEquals(152.0, x(share, "z"), 0.05)
        assertEquals(76.0, x(share, "y"), 0.05)
    }

    /** Text as wide as its column stands on one line (#1472). */
    @Test
    fun a_text_that_fits_its_column_exactly() {
        for (words in listOf("ab cd", "nine words", "to be or not", "a quick fox")) {
            val probe = layoutOf("<p>$words</p>", "p{margin:0}", width = 304.0).lineOf(words.substringAfterLast(' '))
            val width = probe.right
            val box = layoutOf("""<table><tr><td style="width:${width}pt">$words $words</td><td>x</td></tr></table>""", css, width = 304.0)
            val lines = box.all().filterIsInstance<TextBlockBox>().first().lines.size
            assertEquals(2, lines, "$words in $width")
            val percent = layoutOf("""<table style="width:${width * 2}pt"><tr><td style="width:50%">$words $words</td><td style="width:50%">x</td></tr></table>""", css, width = 304.0)
            assertEquals(2, percent.all().filterIsInstance<TextBlockBox>().first().lines.size, "$words in half of ${width * 2}")
        }
    }

    @Test
    fun a_width_in_points_holds_over_longer_text_in_another_row() {
        val long = "nine words that would like one line for themselves"
        assertEquals(60.0, x("""<table><tr><td style="width:60pt">a</td><td>b</td></tr><tr><td>$long</td><td>x</td></tr></table>""", "x"), 0.05)
        assertEquals(60.0, x("""<table><tr><td>$long</td><td>x</td></tr><tr><td width="80">a</td><td>b</td></tr></table>""", "b"), 0.05)
        assertEquals(60.0, x("""<table><tr><td width="80">a</td><td>b</td></tr><tr><td>$long</td><td>$long</td></tr></table>""", "b"), 0.05)
        // The longest word of any row is still the least width.
        val word = layoutOf("""<table><tr><td style="width:10pt">a</td><td>b</td></tr><tr><td>unbreakable word</td><td>x</td></tr></table>""", css, width = 304.0)
        assertTrue(word.lineOf("x").left >= word.lineOf("unbreakable").right - 0.05)
    }

    @Test
    fun a_heading_over_the_table_widens_the_columns_without_a_width() {
        val heading = """<tr><td colspan="2">A heading of a few words</td></tr>"""
        assertEquals(30.0, x("""<table>$heading<tr><td style="width:30pt">a</td><td>b</td></tr></table>""", "b"), 0.05)
        val all = """<table>$heading<tr><td style="width:30pt">a</td><td style="width:30pt">b</td></tr></table>"""
        assertTrue(layoutOf(all, css, width = 304.0).textLines().size == 3, "the heading still stands on one line")
    }

    @Test
    fun a_width_below_the_longest_word() {
        val root = layoutOf("""<table><tr><td style="width:10pt">unbreakable word</td><td>b</td></tr></table>""", css)
        assertEquals(listOf("unbreakable", "word"), root.textLines().filter { it.text != "b" }.map { it.text })
    }

    @Test
    fun widths_that_ask_for_more_than_the_room() {
        val root = layoutOf("""<table id="t"><tr><td style="width:400pt">a</td><td style="width:400pt">b</td></tr></table>""", css)
        assertEquals(300.0, root.byId("t").borderBoxWidth, 0.05)
        assertEquals(150.0, root.lineOf("b").left, 0.5)
    }

    @Test
    fun a_nested_table() {
        val inner = """<table id="t"><tr><td style="width:100pt">a</td><td>b</td></tr></table>"""
        val root = layoutOf("""<table><tr><td>$inner</td><td>c</td></tr></table>""", css)
        assertEquals(100.0, root.lineOf("b").left, 0.05)
        assertTrue(root.lineOf("c").left > root.lineOf("b").right - 0.05)
    }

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
