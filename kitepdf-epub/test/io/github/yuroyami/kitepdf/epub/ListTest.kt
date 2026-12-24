package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals

/** Lists as HTML, 4.4.5 to 4.4.8 and 15.3.7, sets them (#1217, #1218). */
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
}
