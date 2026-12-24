package io.github.yuroyami.kitepdf.core.compression

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KiteGzipTest {

    private val text = ("<svg>" + "<path d='M0 0h10v10z'/>".repeat(5000) + "</svg>").encodeToByteArray()

    @Test
    fun what_goes_in_comes_out_and_the_bytes_are_the_same_each_time() {
        val file = KiteGzip.encode(text)
        assertTrue(KiteGzip.isGzip(file))
        assertTrue(file.size < text.size / 10)
        assertContentEquals(text, KiteGzip.decode(file, 1 shl 20))
        assertContentEquals(file, KiteGzip.encode(text))
        // MTIME is zero, which says that there is no time (RFC 1952, 2.3.1).
        assertEquals(listOf<Byte>(0, 0, 0, 0), file.slice(4..7))
        assertContentEquals(ByteArray(0), KiteGzip.decode(KiteGzip.encode(ByteArray(0)), 10))
    }

    @Test
    fun a_file_that_unpacks_to_more_than_the_limit_is_refused() {
        assertFailsWith<InflateException> { KiteGzip.decode(KiteGzip.encode(text), 1000) }
        assertFailsWith<InflateException> { KiteGzip.decode(KiteGzip.encode(text).copyOf(60), 1 shl 20) }
    }

    @Test
    fun the_start_of_a_file_can_be_read_alone() {
        val file = KiteGzip.encode(text)
        assertEquals("<svg><path", KiteGzip.decodeStart(file).decodeToString(0, 10))
        assertEquals("<svg>", KiteGzip.decodeStart(file, inputBytes = 60).decodeToString().take(5))
        // The same data behind a header with a file name (FLG.FNAME).
        val named = file.copyOf(10).also { it[3] = 8 } + "a.svg".encodeToByteArray() + 0 + file.copyOfRange(10, file.size)
        assertEquals("<svg><path", KiteGzip.decodeStart(named).decodeToString(0, 10))
        assertEquals(0, KiteGzip.decodeStart(text).size)
        assertEquals(0, KiteGzip.decodeStart(file.copyOf(10)).size)
        assertFalse(KiteGzip.isGzip(text))
        assertFalse(KiteGzip.isGzip(ByteArray(0)))
    }
}
