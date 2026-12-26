package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Lists as HTML, 15.3.7, and CSS Lists 3, 3, set them (#1214, #1217, #1218). */
class ListTest {

    private fun lines(html: String, css: String = "") = layoutOf(html, css).textLines().map { it.text }

    // ---- #1217 ----

    @Test
    fun a_nested_list_has_no_room_around_it() {
        val root = layoutOf("<div><ul><li>a<ul><li>b</li></ul></li><li>c</li></ul></div>")
        val y = root.lineOf("a").yTop
        assertEquals(listOf(y, y + 16.8, y + 33.6), listOf("a", "b", "c").map { root.lineOf(it).yTop }.map { kotlin.math.round(it * 100) / 100 })
        val terms = layoutOf("<dl><dt>x</dt><dd>one<dl><dt>two</dt></dl></dd></dl>")
        assertEquals(terms.lineOf("one").yTop + 16.8, terms.lineOf("two").yTop, 0.01)
    }

    @Test
    fun the_bullet_follows_the_depth() {
        assertEquals(listOf("1. a", "◦ b"), lines("<ol><li>a<ul><li>b</li></ul></li></ol>"))
        assertEquals(listOf("1. a", "◦ b", "▪ c"), lines("<ol><li>a<ul><li>b<ul><li>c</li></ul></li></ul></li></ol>"))
        assertEquals(listOf("• a", "1. b", "▪ c"), lines("<ul><li>a<ol><li>b<ul><li>c</li></ul></li></ol></li></ul>"))
    }

    // ---- #1218 ----

    @Test
    fun the_numbers_of_the_markup() {
        assertEquals(listOf("5. a", "6. b"), lines("""<ol><li value="5">a</li><li>b</li></ol>"""))
        assertEquals(listOf("2. a", "1. b"), lines("""<ol reversed="reversed"><li>a</li><li>b</li></ol>"""))
        assertEquals(listOf("9. a", "8. b"), lines("""<ol reversed="reversed" start="9"><li>a</li><li>b</li></ol>"""))
        assertEquals(listOf("a. a"), lines("""<ol type="a"><li>a</li></ol>"""))
        assertEquals(listOf("IV. x"), lines("""<ol type="I" start="4"><li>x</li></ol>"""))
    }

    @Test
    fun the_type_of_an_item_and_of_the_book() {
        assertEquals(listOf("1. a", "B. b"), lines("""<ol><li>a</li><li type="A">b</li></ol>"""))
        assertEquals(listOf("▪ a"), lines("""<ul type="square"><li>a</li></ul>"""))
        assertEquals(listOf("i. a"), lines("""<ol type="a"><li>a</li></ol>""", "ol{list-style-type:lower-roman}"))
    }

    // ---- #1214 ----

    @Test
    fun a_marker_beside_the_first_line_of_a_child_block() {
        assertEquals(listOf("• a", "• b"), lines("<ul><li><p>a</p></li><li><p>b</p></li></ul>"))
        assertEquals(listOf("• a"), lines("<ul><li><div><p>a</p></div></li></ul>"))
        assertEquals(listOf("• a", "b"), lines("<ul><li><p>a</p><p>b</p></li></ul>"))
        assertEquals(listOf("1. a", "2. b", "3. c"), lines("<ol><li><p>a</p></li><li><h2>b</h2></li><li><p>c</p></li></ol>"))
        assertEquals("• a", lines("<ul><li><table><tr><td>a</td><td>b</td></tr></table></li></ul>").first())
    }

    @Test
    fun the_marker_stands_at_the_edge_of_the_item() {
        val plain = layoutOf("<ul><li>a</li></ul>").lineOf("a")
        val inBlock = layoutOf("""<ul><li><p style="margin-left:20pt">a</p></li></ul>""").lineOf("a")
        assertEquals(plain.left, inBlock.left, 0.01)
        assertEquals(plain.right + 20.0, inBlock.right, 0.01)
        val rtl = layoutOf("""<ul dir="rtl"><li><p>a</p></li></ul>""").lineOf("a")
        assertTrue(rtl.right > 270.0, "right of the item: ${rtl.right}")
    }

    @Test
    fun an_item_that_starts_with_a_list_and_an_empty_one() {
        val both = layoutOf("<ul><li><ul><li>x</li></ul></li></ul>").lineOf("x")
        assertEquals("• ◦ x", both.text)
        val root = layoutOf("<ul><li></li><li>b</li></ul>")
        assertEquals(listOf("•", "• b"), root.textLines().map { it.text })
        assertEquals(root.textLines()[0].yTop + 16.8, root.lineOf("b").yTop, 0.01)
    }

    @Test
    fun text_after_a_block_takes_no_second_marker() {
        assertEquals(listOf("• a", "tail"), lines("<ul><li><p>a</p>tail</li></ul>"))
        assertEquals(listOf("a"), lines("""<ul style="list-style-type:none"><li><p>a</p></li></ul>"""))
    }
}
