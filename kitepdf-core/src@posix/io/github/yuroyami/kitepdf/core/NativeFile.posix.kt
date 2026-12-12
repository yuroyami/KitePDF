package io.github.yuroyami.kitepdf.core

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.O_RDONLY
import platform.posix.errno
import platform.posix.fstat
import platform.posix.stat

@OptIn(ExperimentalForeignApi::class)
internal actual fun openNativeFile(path: String): NativeFile {
    val fd = platform.posix.open(path, O_RDONLY)
    if (fd < 0) throw KiteFormatException("cannot open file: $path (errno $errno)")
    val size = memScoped {
        val info = alloc<stat>()
        if (fstat(fd, info.ptr) != 0) {
            val failure = errno
            platform.posix.close(fd)
            throw KiteFormatException("cannot size file: $path (errno $failure)")
        }
        info.st_size.convert<Long>()
    }
    return PosixFile(fd, size)
}

/** Reads up to [length] bytes at the 64-bit [offset] of [fd] into [buffer]. Returns the count, or -1 with errno set. */
@OptIn(ExperimentalForeignApi::class)
internal expect fun preadAt(fd: Int, buffer: CPointer<ByteVar>, length: Int, offset: Long): Long

@OptIn(ExperimentalForeignApi::class)
private class PosixFile(private val fd: Int, override val size: Long) : NativeFile {

    override fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val n = into.usePinned { preadAt(fd, it.addressOf(offset), length, position) }
            if (n >= 0L) return n.toInt()
            // A signal can interrupt the read before it copies anything; ask again.
            val failure = errno
            if (failure != EINTR) throw KiteFormatException("cannot read $length bytes at $position (errno $failure)")
        }
    }

    override fun close() {
        platform.posix.close(fd)
    }
}
