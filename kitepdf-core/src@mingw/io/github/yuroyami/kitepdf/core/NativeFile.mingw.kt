package io.github.yuroyami.kitepdf.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readValue
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.windows.CloseHandle
import platform.windows.CreateFileW
import platform.windows.DWORDVar
import platform.windows.ERROR_HANDLE_EOF
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_BEGIN
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.GetFileSizeEx
import platform.windows.GetLastError
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.LARGE_INTEGER
import platform.windows.OPEN_EXISTING
import platform.windows.OVERLAPPED
import platform.windows.ReadFile
import platform.windows.SetEndOfFile
import platform.windows.SetFilePointerEx
import platform.windows.WriteFile

// CreateFileW takes the path as UTF-16, so a name outside the ANSI code page opens (as #1027 fixed for openFile).
@OptIn(ExperimentalForeignApi::class)
internal actual fun openNativeFile(path: String): NativeFile {
    // A target of the same file can be open too: a save in place writes behind what a document reads (#1441).
    val handle = open(path, GENERIC_READ, FILE_SHARE_READ or FILE_SHARE_WRITE)
    return WindowsFile(handle, sizeOf(handle, path))
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun openNativeOutput(path: String): NativeOutput {
    val handle = open(path, GENERIC_WRITE.convert(), FILE_SHARE_READ)
    return WindowsOutput(handle, sizeOf(handle, path))
}

@OptIn(ExperimentalForeignApi::class)
private fun open(path: String, access: UInt, share: Int): HANDLE {
    val handle = CreateFileW(path, access, share.convert(), null, OPEN_EXISTING.convert(), FILE_ATTRIBUTE_NORMAL.convert(), null)
    if (handle == null || handle == INVALID_HANDLE_VALUE) {
        throw KiteFormatException("cannot open file: $path (Windows error ${GetLastError()})", KiteFailureReason.ReadFailed)
    }
    return handle
}

/** The size of the file at [path], open as [handle], which it closes when it cannot tell. */
@OptIn(ExperimentalForeignApi::class)
private fun sizeOf(handle: HANDLE, path: String): Long = memScoped {
    val value = alloc<LARGE_INTEGER>()
    if (GetFileSizeEx(handle, value.ptr) == 0) {
        val failure = GetLastError()
        CloseHandle(handle)
        throw KiteFormatException("cannot size file: $path (Windows error $failure)", KiteFailureReason.ReadFailed)
    }
    value.QuadPart
}

@OptIn(ExperimentalForeignApi::class)
private class WindowsOutput(private val handle: HANDLE, override val size: Long) : NativeOutput {

    override fun writeAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int = memScoped {
        val at = alloc<OVERLAPPED>()
        at.Offset = (position and 0xFFFFFFFFL).convert()
        at.OffsetHigh = (position ushr 32).convert()
        val written = alloc<DWORDVar>()
        val ok = bytes.usePinned { WriteFile(handle, it.addressOf(offset), length.convert(), written.ptr, at.ptr) }
        if (ok == 0) throw KiteFormatException("cannot write $length bytes at $position (Windows error ${GetLastError()})", KiteFailureReason.ReadFailed)
        written.value.toInt()
    }

    override fun truncate(size: Long) {
        memScoped {
            val to = alloc<LARGE_INTEGER>()
            to.QuadPart = size
            if (SetFilePointerEx(handle, to.readValue(), null, FILE_BEGIN.convert()) == 0 || SetEndOfFile(handle) == 0) {
                throw KiteFormatException("cannot cut the file to $size bytes (Windows error ${GetLastError()})", KiteFailureReason.ReadFailed)
            }
        }
    }

    override fun close() {
        CloseHandle(handle)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class WindowsFile(private val handle: HANDLE, override val size: Long) : NativeFile {

    // ReadFile with an OVERLAPPED reads at its offset, so no shared file pointer is moved first.
    override fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int = memScoped {
        val at = alloc<OVERLAPPED>()
        at.Offset = (position and 0xFFFFFFFFL).convert()
        at.OffsetHigh = (position ushr 32).convert()
        val read = alloc<DWORDVar>()
        val ok = into.usePinned { ReadFile(handle, it.addressOf(offset), length.convert(), read.ptr, at.ptr) }
        if (ok == 0) {
            val failure = GetLastError()
            if (failure == ERROR_HANDLE_EOF.convert<UInt>()) return@memScoped 0
            throw KiteFormatException("cannot read $length bytes at $position (Windows error $failure)", KiteFailureReason.ReadFailed)
        }
        read.value.toInt()
    }

    override fun close() {
        CloseHandle(handle)
    }
}
