package io.github.yuroyami.kitepdf.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.O_CREAT
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.ftruncate
import platform.posix.getenv
import platform.posix.getpid
import platform.posix.pwrite
import platform.posix.remove
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** A [KiteFileSource] reads past 4 GiB, where a 32-bit offset would wrap (#1029). */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
class KiteFileSourceLargeOffsetTest {

    @Test
    fun it_reads_bytes_past_four_gib_of_a_sparse_file() {
        val dir = getenv("TMPDIR")?.toKString()?.trimEnd('/') ?: "/tmp"
        val path = "$dir/kite-source-${getpid()}-sparse.bin"
        val size = (5L shl 30) + 123
        val at = (4L shl 30) + 17
        val marker = "past four gib".encodeToByteArray()
        // A sparse file: ftruncate sets the size without writing, so the test needs no disk space.
        val fd = platform.posix.open(path, O_WRONLY or O_CREAT or O_TRUNC, 0x1A4)
        check(fd >= 0) { "cannot create $path" }
        try {
            check(ftruncate(fd, size.convert()) == 0) { "cannot size $path" }
            val written = marker.usePinned { pwrite(fd, it.addressOf(0), marker.size.convert(), at.convert()) }
            check(written.convert<Long>() == marker.size.toLong()) { "cannot write $path" }
        } finally {
            platform.posix.close(fd)
        }
        try {
            KiteFileSource(path).use { source ->
                assertEquals(size, source.size)
                val into = ByteArray(marker.size)
                assertEquals(marker.size, source.read(at, into, 0, into.size))
                // A 32-bit offset would wrap to 17 and read the zeros at the start instead.
                assertContentEquals(marker, into)
                val head = ByteArray(4)
                assertEquals(4, source.read(size - 4, head, 0, 4))
                assertContentEquals(ByteArray(4), head)
                assertEquals(-1, source.read(size, head, 0, 4))
            }
        } finally {
            remove(path)
        }
    }
}
