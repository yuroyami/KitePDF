package io.github.yuroyami.kitepdf.core.compression

import io.github.yuroyami.archivekodec.codec.deflate.InflateOptions
import io.github.yuroyami.archivekodec.wrapper.Zlib as ArchiveZlib
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime

/** The zlib of Apple platforms (#1446). The times are of a debug build, where the Kotlin decoder is slower than in an app. */
class SystemZlibTest {

    private fun content(size: Int): ByteArray {
        val text = StringBuilder()
        var x = 42
        while (text.length < size) {
            x = x * 1_103_515_245 + 12_345
            val a = (x ushr 16) % 60_000 / 100.0
            text.append("q 1 0 0 1 ").append(a).append(" cm BT /F1 9 Tf (word ").append(x ushr 20).append(") Tj ET Q\n")
        }
        return text.toString().encodeToByteArray()
    }

    @Test
    fun a_whole_stream_decodes_as_before() {
        val plain = content(100_000)
        assertContentEquals(plain, systemZlib(Zlib.encode(plain), Int.MAX_VALUE))
        assertContentEquals(plain, Zlib.decode(Zlib.encode(plain)))
    }

    @Test
    fun a_damaged_long_or_followed_stream_goes_to_the_kotlin_decoder() {
        val plain = content(100_000)
        val packed = Zlib.encode(plain)
        assertNull(systemZlib(packed, plain.size - 1))
        assertFailsWith<InflateException> { Zlib.decode(packed, maxOutputBytes = plain.size - 1) }
        assertContentEquals(plain, Zlib.decode(packed + byteArrayOf(13, 10)))
        assertNull(systemZlib(packed.copyOf(packed.size / 2), Int.MAX_VALUE))
        val part = Zlib.decode(packed.copyOf(packed.size / 2), verifyChecksum = false, maxOutputBytes = Int.MAX_VALUE, salvage = true)
        assertContentEquals(plain.copyOf(part.size), part)
        assertTrue(part.size > 1000)
    }

    @Test
    fun the_system_is_faster() {
        for (size in listOf(500, 5000, 200_000)) {
            val packed = Zlib.encode(content(size))
            val rounds = maxOf(8, 4_000_000 / size)
            val kotlin = ArrayList<Double>(); val system = ArrayList<Double>()
            repeat(6) {
                kotlin += measureTime { repeat(rounds) { ArchiveZlib.decompress(packed, InflateOptions { limits = Flate.limits(Int.MAX_VALUE) }) } }.inWholeMicroseconds / rounds.toDouble()
                system += measureTime { repeat(rounds) { systemZlib(packed, Int.MAX_VALUE) } }.inWholeMicroseconds / rounds.toDouble()
            }
            assertTrue(size < 200_000 || system.min() < kotlin.min(), "kotlin $kotlin, system $system")
            println("SYSTEMZLIB plain $size packed ${packed.size}: kotlin ${kotlin.min()} us, system ${system.min()} us")
        }
    }
}
