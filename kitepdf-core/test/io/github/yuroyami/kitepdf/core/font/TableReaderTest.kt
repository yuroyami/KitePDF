package io.github.yuroyami.kitepdf.core.font

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TableReaderTest {

    @Test
    fun it_reads_big_endian_numbers_in_turn() {
        val r = TableReader(byteArrayOf(0x12, 0x34, -1, -2, -128, 0, 0, 1))
        assertEquals(0x1234, r.u16())
        assertEquals(-2, r.s16())
        assertEquals(0x80000001L, r.u32())
    }

    /** On JavaScript an array gives nothing there, and no error. */
    @Test
    fun a_read_past_either_end_throws_on_every_platform() {
        val r = TableReader(byteArrayOf(1, 2, 3))
        for (at in listOf(-1, 2, 3, Int.MAX_VALUE)) { r.seek(at); assertFailsWith<IndexOutOfBoundsException>("$at") { r.u16() } }
        r.seek(0)
        assertFailsWith<IndexOutOfBoundsException> { r.u32() }
    }
}
