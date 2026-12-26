package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitepdf.core.zip.ZipReader
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.getpid
import platform.posix.remove
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** On Apple, Linux and Android Native, a [KiteFileSource] reads a file at any offset, as the readers on a source need (#1029). */
@OptIn(ExperimentalForeignApi::class)
class KiteFileSourcePosixTest {

    private val tempDir: String = (getenv("TMPDIR")?.toKString()?.trimEnd('/') ?: "/tmp") + "/"

    private fun tempFile(name: String, bytes: ByteArray): String {
        val path = tempDir + "kite-source-${getpid()}-$name"
        val file = fopen(path, "wb") ?: error("cannot create $path")
        try {
            val written = bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file) }
            assertEquals(bytes.size.toLong(), written.convert<Long>())
        } finally {
            fclose(file)
        }
        return path
    }

    @Test
    fun it_reads_the_bytes_at_each_offset_and_ends_with_the_file() {
        val bytes = ByteArray(100_000) { (it * 31 + 7).toByte() }
        val path = tempFile("offsets.bin", bytes)
        try {
            KiteFileSource(path).use { source ->
                assertEquals(bytes.size.toLong(), source.size)
                for (at in listOf(0, 1, 16_383, 16_384, 99_990)) {
                    val into = ByteArray(32)
                    val n = source.read(at.toLong(), into, 4, 20)
                    val want = minOf(20, bytes.size - at)
                    assertEquals(want, n, "at $at")
                    assertContentEquals(bytes.copyOfRange(at, at + want), into.copyOfRange(4, 4 + want), "at $at")
                }
                assertEquals(-1, source.read(bytes.size.toLong(), ByteArray(4), 0, 4))
                assertFailsWith<IndexOutOfBoundsException> { source.read(0, ByteArray(4), 2, 3) }
            }
        } finally {
            remove(path)
        }
    }

    @Test
    fun a_zip_reader_on_it_reads_every_entry() {
        val entries = (1..20).associate { "e$it.txt" to "entry $it ".repeat(it * 300).encodeToByteArray() }
        val path = tempFile("entries.zip", storedZip(entries))
        try {
            KiteFileSource(path).use { source ->
                val zip = ZipReader(source)
                assertEquals(entries.keys, zip.names)
                for ((name, body) in entries) assertContentEquals(body, zip.read(name), name)
            }
        } finally {
            remove(path)
        }
    }

    @Test
    fun a_missing_file_throws_and_a_closed_source_refuses_reads() {
        assertFailsWith<KiteFormatException> { KiteFileSource(tempDir + "kite-source-missing-${getpid()}.pdf") }
        val path = tempFile("closed.bin", ByteArray(10) { it.toByte() })
        try {
            val source = KiteFileSource(path)
            source.close()
            source.close()
            assertFailsWith<IllegalStateException> { source.read(0, ByteArray(4), 0, 4) }
        } finally {
            remove(path)
        }
    }

    /** A zip of stored entries (APPNOTE 6.3.10, 4.3), so the test needs no compressor. */
    private fun storedZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayBuilder()
        val central = ByteArrayBuilder()
        fun u16(b: ByteArrayBuilder, v: Int) { b.append(byteArrayOf(v.toByte(), (v shr 8).toByte())) }
        fun u32(b: ByteArrayBuilder, v: Long) { u16(b, (v and 0xFFFF).toInt()); u16(b, ((v shr 16) and 0xFFFF).toInt()) }
        for ((name, body) in entries) {
            val offset = out.size().toLong()
            val crc = crc32(body)
            val nameBytes = name.encodeToByteArray()
            u32(out, 0x04034b50); u16(out, 10); u16(out, 0); u16(out, 0); u16(out, 0); u16(out, 0)
            u32(out, crc); u32(out, body.size.toLong()); u32(out, body.size.toLong())
            u16(out, nameBytes.size); u16(out, 0); out.append(nameBytes); out.append(body)
            u32(central, 0x02014b50); u16(central, 20); u16(central, 10); u16(central, 0); u16(central, 0)
            u16(central, 0); u16(central, 0); u32(central, crc); u32(central, body.size.toLong())
            u32(central, body.size.toLong()); u16(central, nameBytes.size); u16(central, 0); u16(central, 0)
            u16(central, 0); u16(central, 0); u32(central, 0); u32(central, offset); central.append(nameBytes)
        }
        val centralOffset = out.size().toLong()
        val centralBytes = central.toByteArray()
        out.append(centralBytes)
        u32(out, 0x06054b50); u16(out, 0); u16(out, 0); u16(out, entries.size); u16(out, entries.size)
        u32(out, centralBytes.size.toLong()); u32(out, centralOffset); u16(out, 0)
        return out.toByteArray()
    }

    private fun crc32(bytes: ByteArray): Long {
        var crc = 0xFFFFFFFFL
        for (b in bytes) {
            crc = crc xor (b.toLong() and 0xFF)
            repeat(8) { crc = if (crc and 1L != 0L) (crc ushr 1) xor 0xEDB88320L else crc ushr 1 }
        }
        return crc xor 0xFFFFFFFFL
    }

    @Test
    fun a_target_writes_at_a_position_and_cuts_the_file() {
        val bytes = ByteArray(1000) { it.toByte() }
        val path = tempFile("target.bin", bytes)
        try {
            KiteFileTarget(path).use { target ->
                assertEquals(1000L, target.size)
                target.write(1000, bytes, 10, 50)
                target.write(5, bytes, 100, 1)
                assertEquals(1050L, target.size)
                assertFailsWith<IndexOutOfBoundsException> { target.write(0, bytes, 990, 11) }
                target.truncate(1020)
            }
            KiteFileSource(path).use { source ->
                assertEquals(1020L, source.size)
                val want = bytes.copyOf(1020).also { bytes.copyInto(it, 1000, 10, 30); it[5] = bytes[100] }
                assertContentEquals(want, ByteArray(1020).also { source.read(0, it, 0, 1020) })
            }
            assertFailsWith<KiteFormatException> { KiteFileTarget("$path.missing") }
        } finally {
            remove(path)
        }
    }
}
