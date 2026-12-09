package io.github.yuroyami.kitepdf.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.SEEK_END
import platform.posix.errno
import platform.posix.lseek
import platform.posix.pread

/**
 * A file on disk as a [KiteByteSource], read at an offset when a reader asks (#1029). Open a
 * document on it with `PdfDocument.open(source)`, `EpubDocument.open(source, settings)`,
 * `CbzDocument.open(source)`, `XpsDocument.open(source)` or `KiteDoc.open(source)`, and the
 * document holds only the parts it has read, so a file larger than memory opens on iOS too.
 *
 * The source keeps the file open. Close it after the document that reads it:
 *
 * ```kotlin
 * KiteFileSource("/path/to/atlas.pdf").use { source ->
 *     val doc = PdfDocument.open(source)
 *     // ... read the document ...
 * }
 * ```
 *
 * From Swift, pass `url.path` of a file URL, and call `close()` when the document is gone.
 * Reads use `pread`, so readers on several threads never move each other's place. The file must
 * not change while a document reads it.
 *
 * @throws KiteFormatException when [path] cannot be opened for reading.
 */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
public class KiteFileSource @Throws(KiteFormatException::class) constructor(path: String) : KiteByteSource, AutoCloseable {

    private var fd: Int = platform.posix.open(path, O_RDONLY or O_CLOEXEC)

    override val size: Long

    init {
        if (fd < 0) throw KiteFormatException("cannot open file: $path (errno $errno)")
        val end = lseek(fd, 0L, SEEK_END)
        if (end < 0L) {
            val failure = errno
            close()
            throw KiteFormatException("cannot size file: $path (errno $failure)")
        }
        size = end
    }

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || length > into.size - offset) {
            throw IndexOutOfBoundsException("offset $offset and length $length do not fit an array of ${into.size}")
        }
        check(fd >= 0) { "the file source is closed" }
        if (position >= size) return -1
        if (length == 0) return 0
        while (true) {
            val n = into.usePinned { pread(fd, it.addressOf(offset), length.convert(), position) }.convert<Long>()
            if (n >= 0L) return n.toInt()
            // A signal can interrupt the read before it copies anything; ask again.
            if (errno != EINTR) throw KiteFormatException("cannot read $length bytes at $position (errno $errno)")
        }
    }

    override fun close() {
        if (fd >= 0) {
            platform.posix.close(fd)
            fd = -1
        }
    }
}
