package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals

/** `max-width` and `min-width` of a table (CSS Tables 3, 3.9.1; #1427). The widths are what Chromium gives in a column of 300 points. */
class TableLimitsTest {

    private val words = "one two three four five six seven eight nine ten eleven twelve"
    private val long = "Pneumonoultramicroscopicsilicovolcanoconiosis"

    private fun table(style: String, vararg cells: String) =
        """<table id="t" style="$style"><tr>${cells.joinToString("") { "<td>$it</td>" }}</tr></table>"""

    private fun box(html: String): LayoutBox =
        layoutOf(html, "table{border-spacing:0} td{padding:0}").byId("t")

    private fun assertWidth(expected: Double, style: String, vararg cells: String) =
        assertEquals(expected, box(table(style, *cells)).borderBoxWidth, 0.1, style)

    @Test
    fun a_max_width_caps_the_width_of_the_content() {
        assertWidth(150.0, "max-width:150pt", words)
        assertWidth(150.0, "max-width:200px", words)
        assertWidth(17.3, "max-width:150pt", "one")
        assertWidth(150.0, "max-width:150pt;border-spacing:3pt", words, "a b")
    }

    @Test
    fun a_min_width_raises_it() {
        assertWidth(225.0, "min-width:225pt", "one")
        assertWidth(150.0, "width:75pt;min-width:150pt", "one")
    }

    @Test
    fun a_percentage_is_of_the_room_of_the_table() {
        assertWidth(150.0, "max-width:50%", "$words $words")
        assertWidth(150.0, "min-width:50%", "one")
        assertWidth(225.0, "table-layout:fixed;width:50%;min-width:225pt", "one")
    }

    @Test
    fun the_longest_word_outweighs_a_max_width() {
        assertWidth(235.3, "max-width:75pt", long)
        assertWidth(235.3, "max-width:75pt", "a $long b")
        assertWidth(37.5, "table-layout:fixed;width:225pt;max-width:37.5pt", long)
    }

    @Test
    fun a_width_is_kept_inside_the_limits() {
        assertWidth(150.0, "width:225pt;max-width:150pt", words)
        assertWidth(150.0, "width:100%;max-width:150pt", words)
        // The least one wins over the greatest (CSS 2.1, 10.4).
        assertWidth(187.5, "min-width:187.5pt;max-width:150pt", words)
        assertWidth(150.0, "table-layout:fixed;width:225pt;max-width:150pt", words, "b")
        assertWidth(150.0, "table-layout:fixed;width:75pt;min-width:150pt", "one", "b")
    }

    /** The epigraphs of a book are tables in the middle of the column. */
    @Test
    fun auto_margins_share_what_a_max_width_leaves() {
        val t = box(table("max-width:150pt;margin:0 auto", words))
        assertEquals(75.0, t.x, 0.1)
        assertEquals(150.0, t.borderBoxWidth, 0.1)
    }

    @Test
    fun the_limits_hold_where_a_table_shrinks_to_its_content() {
        assertWidth(150.0, "float:left;max-width:150pt", words)
        assertWidth(150.0, "position:absolute;max-width:150pt", words)
        assertWidth(150.0, "display:inline-table;max-width:150pt", words)
        for ((style, cell) in listOf("max-width:150pt" to words, "min-width:150pt" to "one")) {
            val html = """<div id="f" style="float:left">${table(style, cell)}</div>"""
            assertEquals(150.0, box(html).borderBoxWidth, 0.1, "in a float: $style")
            assertEquals(150.0, layoutOf(html, "table{border-spacing:0} td{padding:0}").byId("f").borderBoxWidth, 0.1, "the float: $style")
        }
    }

    /** The sizes of a table are of its border box (HTML, 15.3.8; #1462). */
    @Test
    fun a_table_counts_its_border_and_padding_in_its_size() {
        val frame = "border:3pt solid;padding:6pt"
        for (style in listOf("width:150pt;$frame", "max-width:150pt;$frame", "width:50%;$frame", "table-layout:fixed;width:150pt;$frame", "float:left;width:150pt;$frame", "border-collapse:collapse;width:150pt;border:6pt solid")) {
            assertWidth(150.0, style, words)
        }
        assertWidth(225.0, "min-width:225pt;$frame", "one")
        assertWidth(168.0, "box-sizing:content-box;width:150pt;$frame", words)
        assertEquals(150.0, box("""<table id="t" width="200" style="$frame"><tr><td>$words</td></tr></table>""").borderBoxWidth, 0.1, "the attribute")
    }
}
