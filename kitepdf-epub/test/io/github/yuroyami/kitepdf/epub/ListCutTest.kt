package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ListCutTest {

    @Test
    fun a_cut_of_a_cut_holds_what_a_part_of_a_part_holds() {
        val all = (0 until 20).toList()
        assertEquals(all.subList(3, 15).subList(2, 9), all.cut(3, 15).cut(2, 9))
        assertEquals(emptyList(), all.cut(4, 4))
        assertFailsWith<IndexOutOfBoundsException> { all.cut(3, 15)[12] }
        assertFailsWith<IndexOutOfBoundsException> { all.cut(3, 15).cut(0, 13) }
    }

    /** The first list is read once for each item, however many cuts lie between. */
    @Test
    fun many_cuts_read_the_list_itself() {
        var reads = 0
        val source = object : AbstractList<Int>() {
            override val size get() = 50_000
            override fun get(index: Int): Int { reads++; return index }
        }
        var rest: List<Int> = source
        while (rest.size > 1) rest = rest.cut(1, rest.size)
        assertEquals(49_999, rest.single())
        assertEquals(1, reads)
    }
}
