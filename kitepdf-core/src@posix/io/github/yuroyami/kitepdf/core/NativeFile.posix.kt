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
import platform.posix.O_WRONLY
import platform.posix.errno
import platform.posix.fstat
import platform.posix.stat

@OptIn(ExperimentalForeignApi::class)
internal actual fun openNativeFile(path: String): NativeFile {
    val fd = open(path, O_RDONLY)
    return PosixFile(fd, sizeOf(fd, path))
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun openNativeOutput(path: String): NativeOutput {
    val fd = open(path, O_WRONLY)
    return PosixOutput(fd, sizeOf(fd, path))
}

@OptIn(ExperimentalForeignApi::class)
private fun open(path: String, flags: Int): Int {
    val fd = platform.posix.open(path, flags)
    if (fd < 0) throw KiteFormatException("cannot open file: $path (errno $errno)", KiteFailureReason.ReadFailed)
    return fd
}

/** The size of the file at [path], open as [fd], which it closes when it cannot tell. */
@OptIn(ExperimentalForeignApi::class)
private fun sizeOf(fd: Int, path: String): Long = memScoped {
    val info = alloc<stat>()
    if (fstat(fd, info.ptr) != 0) {
        val failure = errno
        platform.posix.close(fd)
        throw KiteFormatException("cannot size file: $path (errno $failure)", KiteFailureReason.ReadFailed)
    }
    info.st_size.convert<Long>()
}

/** Reads up to [length] bytes at the 64-bit [offset] of [fd] into [buffer]. Returns the count, or -1 with errno set. */
@OptIn(ExperimentalForeignApi::class)
internal expect fun preadAt(fd: Int, buffer: CPointer<ByteVar>, length: Int, offset: Long): Long

/** Writes up to [length] bytes of [buffer] at the 64-bit [offset] of [fd]. Returns the count, or -1 with errno set. */
@OptIn(ExperimentalForeignApi::class)
internal expect fun pwriteAt(fd: Int, buffer: CPointer<ByteVar>, length: Int, offset: Long): Long

/** Cuts [fd] to the 64-bit [size]. Returns 0, or -1 with errno set. */
internal expect fun truncateTo(fd: Int, size: Long): Int

@OptIn(ExperimentalForeignApi::class)
private class PosixOutput(private val fd: Int, override val size: Long) : NativeOutput {

    override fun writeAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val n = bytes.usePinned { pwriteAt(fd, it.addressOf(offset), length, position) }
            if (n >= 0L) return n.toInt()
            val failure = errno
            if (failure != EINTR) throw KiteFormatException("cannot write $length bytes at $position (errno $failure)", KiteFailureReason.ReadFailed)
        }
    }

    override fun truncate(size: Long) {
        if (truncateTo(fd, size) != 0) throw KiteFormatException("cannot cut the file to $size bytes (errno $errno)", KiteFailureReason.ReadFailed)
    }

    override fun close() {
        platform.posix.close(fd)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class PosixFile(private val fd: Int, override val size: Long) : NativeFile {

    override fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val n = into.usePinned { preadAt(fd, it.addressOf(offset), length, position) }
            if (n >= 0L) return n.toInt()
            // A signal can interrupt the read before it copies anything; ask again.
            val failure = errno
            if (failure != EINTR) throw KiteFormatException("cannot read $length bytes at $position (errno $failure)", KiteFailureReason.ReadFailed)
        }
    }

    override fun close() {
        platform.posix.close(fd)
    }
}
