package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.KiteFormatException
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A document of known length reads into one array, and one of another length still reads whole (#1158). */
class BoundedReadTest {

    private val data = Random(7).nextBytes(700_001)

    /** Notes the room each read has, which is the array the bytes go into. */
    private class Watched(bytes: ByteArray) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        val rooms = ArrayList<Int>()
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int { rooms += b.size; return inner.read(b, off, minOf(len, 9_999)) }
    }

    @Test
    fun a_known_length_reads_into_one_array() {
        val stream = Watched(data)
        assertContentEquals(data, readBounded(stream, 1 shl 20, "it", expected = data.size.toLong()))
        assertEquals(setOf(data.size), stream.rooms.toSet())
    }

    @Test
    fun a_wrong_length_still_gives_every_byte() {
        for (expected in listOf(-1L, 0L, 1L, 300_000L, 700_000L, 700_002L, 1_000_000L, Long.MAX_VALUE)) {
            assertContentEquals(data, readBounded(Watched(data), 1 shl 20, "it", expected), "expected $expected")
        }
        assertEquals(0, readBounded(Watched(ByteArray(0)), 10, "it", expected = 5).size)
    }

    @Test
    fun the_limit_holds_whatever_the_length_says() {
        assertContentEquals(data, readBounded(Watched(data), data.size, "it"))
        for (expected in listOf(0L, 700_000L)) assertFailsWith<KiteFormatException> { readBounded(Watched(data), data.size - 1, "it", expected) }
    }
}
