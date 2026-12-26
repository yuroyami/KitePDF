package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.archivekodec.codec.ByteSource
import io.github.yuroyami.kitepdf.core.KiteLock
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reads that jump back in a compressed entry (#1439). */
class DecodedEntrySourceTest {
    private val bytes = ByteArray(300_000) { (it * 31 + (it shr 8)).toByte() }
    private var opened = 0

    private fun source(keep: Long) = DecodedEntrySource(bytes.size.toLong(), KiteLock(), keep) {
        opened++
        var at = 0
        ByteSource { into, offset, length ->
            if (at == bytes.size) -1
            else minOf(length, bytes.size - at).also { bytes.copyInto(into, offset, at, at + it); at += it }
        }
    }

    private fun DecodedEntrySource.part(at: Int, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) { val n = read((at + done).toLong(), out, done, length - done); assertTrue(n > 0, "$at + $done"); done += n }
        return out
    }

    /** As a video whose sound lies behind its pictures plays: a piece of one, a piece of the other. */
    private fun interleaved(source: DecodedEntrySource) {
        for (i in 0 until 20) for (at in listOf(i * 5000, 200_000 + i * 5000)) assertContentEquals(bytes.copyOfRange(at, at + 5000), source.part(at, 5000), "$at")
        assertContentEquals(bytes, source.part(0, bytes.size))
        assertEquals(-1, source.read(bytes.size.toLong(), ByteArray(4), 0, 4))
    }

    @Test
    fun an_entry_that_is_read_back_and_forth_decodes_twice() {
        source(keep = 1L shl 20).use { interleaved(it) }
        assertEquals(2, opened)
    }

    @Test
    fun a_large_entry_decodes_again_for_each_step_back() {
        source(keep = 1000).use { interleaved(it) }
        assertTrue(opened > 10, "$opened")
    }
}
