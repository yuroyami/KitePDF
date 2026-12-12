package io.github.yuroyami.kitepdf.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.wcstr
import platform.posix._wfopen
import platform.posix._wremove
import platform.posix.fclose
import platform.posix.fwrite
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** On Windows, a [KiteFileSource] opens a name outside ASCII and reads it at any offset (#1029). */
@OptIn(ExperimentalForeignApi::class)
class KiteFileSourceWindowsTest {

    private val dir = getenv("TEMP")?.toKString() ?: "."

    @Test
    fun it_reads_a_file_with_a_name_outside_ascii_at_each_offset() {
        val bytes = ByteArray(100_000) { (it * 31 + 7).toByte() }
        val path = "$dir\\Zoë-книга-${kotlin.random.Random.nextInt(1_000_000)}.bin"
        val file = _wfopen(path.wcstr, "wb".wcstr) ?: error("cannot create $path")
        try {
            val written = bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file) }
            assertEquals(bytes.size.toLong(), written.convert<Long>())
        } finally {
            fclose(file)
        }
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
            }
            val closed = KiteFileSource(path)
            closed.close()
            closed.close()
            assertFailsWith<IllegalStateException> { closed.read(0, ByteArray(4), 0, 4) }
        } finally {
            _wremove(path.wcstr)
        }
    }

    @Test
    fun a_missing_file_throws() {
        assertFailsWith<KiteFormatException> { KiteFileSource("$dir\\kite-source-missing-${kotlin.random.Random.nextInt()}.pdf") }
    }
}
