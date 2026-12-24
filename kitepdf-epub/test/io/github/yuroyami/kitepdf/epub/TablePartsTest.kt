package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The defaults of a table's parts (CSS 2.1, 17.2 and 17.4.1, and HTML, 15.3.8; #1228), and their ids as link targets (#1227). */
class TablePartsTest {

    private val css = "table{border-spacing:0} td{padding:0}"
    private fun y(html: String, word: String) = layoutOf(html, css).lineOf(word).yTop

    @Test
    fun a_cell_stands_in_the_middle_of_its_row() {
        fun table(attrs: String, cell: String = "") = "<table><tr $attrs><td $cell>a</td><td>1<br/>2<br/>3</td></tr></table>"
        for (html in listOf(table(""), table("").replace("<tr", "<tbody><tr").replace("</tr>", "</tr></tbody>"))) assertEquals(y(html, "2"), y(html, "a"), 0.01)
        assertEquals(y(table(""), "3"), y(table("style='vertical-align:bottom'"), "a"), 0.01)
        assertEquals(y(table(""), "3"), y(table("valign='bottom'"), "a"), 0.01)
        assertEquals(y(table(""), "1"), y(table("", "style='vertical-align:top'"), "a"), 0.01)
        assertEquals(y(table(""), "1"), y(table("valign='bottom'", "valign='top'"), "a"), 0.01)
        val group = "<table><tbody style='vertical-align:bottom'><tr><td>a</td><td>1<br/>2<br/>3</td></tr></tbody></table>"
        assertEquals(y(group, "3"), y(group, "a"), 0.01)
    }

    @Test
    fun a_foot_prints_last_and_a_head_first() {
        fun lines(html: String) = layoutOf(html).textLines().sortedBy { it.yTop }.map { it.text }
        assertEquals(listOf("body", "foot"), lines("<table><tfoot><tr><td>foot</td></tr></tfoot><tbody><tr><td>body</td></tr></tbody></table>"))
        assertEquals(listOf("head", "body"), lines("<table><tbody><tr><td>body</td></tr></tbody><thead><tr><td>head</td></tr></thead></table>"))
        assertEquals(
            listOf("one", "body", "two", "foot"),
            lines("<table><tfoot><tr><td>foot</td></tr></tfoot><thead><tr><td>one</td></tr></thead><tbody><tr><td>body</td></tr></tbody><thead><tr><td>two</td></tr></thead></table>"),
        )
    }

    @Test
    fun a_caption_below_the_table() {
        fun html(style: String) = "<table $style><caption>cap</caption><tr><td>cell</td></tr></table>"
        assertTrue(y(html(""), "cap") < y(html(""), "cell"))
        assertTrue(y(html("style='caption-side:bottom'"), "cap") > y(html("style='caption-side:bottom'"), "cell"))
    }

    @Test
    fun the_parts_are_link_targets() {
        for (collapse in listOf("separate", "collapse")) {
            val rows = (1..80).joinToString("") { "<tr id='r$it'><td id='d$it'>cell $it</td></tr>" }
            val body = "<p>first</p>" + "<p>filler</p>".repeat(30) +
                "<table id='t' style='border-collapse:$collapse'><caption id='c'>cap</caption><thead id='h'><tr><td>head</td></tr></thead><tbody id='b'>$rows</tbody></table>"
            val doc = EpubDocument.open(EpubFixtures.epub(body))
            fun pageOf(id: String) = doc.pageOf("OEBPS/chapter1.xhtml#$id")
            fun pageWith(text: String) = doc.pages.indexOfFirst { text in it.textContent().plainText }
            assertTrue(pageWith("cell 70") > pageWith("head"))
            assertEquals(pageWith("cell 70"), pageOf("r70"))
            assertEquals(pageOf("d70"), pageOf("r70"))
            assertEquals(pageWith("head"), pageOf("t"))
            assertEquals(pageWith("head"), pageOf("h"))
            assertEquals(pageWith("cell 1\n").takeIf { it >= 0 } ?: pageWith("cell 1"), pageOf("b"))
            assertEquals(pageWith("cap"), pageOf("c"))
        }
    }
}
