package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals

/** Lists as HTML, 15.3.7, sets them (#1217). */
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
}
