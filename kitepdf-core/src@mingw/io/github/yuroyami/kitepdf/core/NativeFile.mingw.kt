package io.github.yuroyami.kitepdf.core

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.windows.CloseHandle
import platform.windows.CreateFileW
import platform.windows.DWORDVar
import platform.windows.ERROR_HANDLE_EOF
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_SHARE_READ
import platform.windows.GENERIC_READ
import platform.windows.GetFileSizeEx
import platform.windows.GetLastError
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.LARGE_INTEGER
import platform.windows.OPEN_EXISTING
import platform.windows.OVERLAPPED
import platform.windows.ReadFile

// CreateFileW takes the path as UTF-16, so a name outside the ANSI code page opens (as #1027 fixed for openFile).
@OptIn(ExperimentalForeignApi::class)
internal actual fun openNativeFile(path: String): NativeFile {
    val handle = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ.convert(), null, OPEN_EXISTING.convert(), FILE_ATTRIBUTE_NORMAL.convert(), null)
    if (handle == null || handle == INVALID_HANDLE_VALUE) {
        throw KiteFormatException("cannot open file: $path (Windows error ${GetLastError()})")
    }
    val size = memScoped {
        val value = alloc<LARGE_INTEGER>()
        if (GetFileSizeEx(handle, value.ptr) == 0) {
            val failure = GetLastError()
            CloseHandle(handle)
            throw KiteFormatException("cannot size file: $path (Windows error $failure)")
        }
        value.QuadPart
    }
    return WindowsFile(handle, size)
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
            throw KiteFormatException("cannot read $length bytes at $position (Windows error $failure)")
        }
        read.value.toInt()
    }

    override fun close() {
        CloseHandle(handle)
    }
}
