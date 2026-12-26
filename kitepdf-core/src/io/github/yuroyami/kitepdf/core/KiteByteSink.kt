package io.github.yuroyami.kitepdf.core

/**
 * Where a writer puts a file as it makes it, such as a file on disk: the write side of
 * [KiteByteSource].
 *
 * A writer that takes one holds only the part of the file it is working on, so an app can save a
 * file larger than the heap:
 *
 * ```kotlin
 * FileOutputStream(target).use { out ->
 *     editor.save { bytes, offset, length -> out.write(bytes, offset, length) }
 * }
 * ```
 *
 * The caller owns the sink: it closes it after the writer returns. A sink that throws ends the
 * save, and the exception reaches the caller, so a full disk is never a silent half file.
 */
public fun interface KiteByteSink {
    /**
     * Take [length] bytes of [bytes] from [offset]. They follow everything written before. The
     * writer reuses [bytes] after the call, so an implementation that keeps them makes a copy.
     */
    public fun write(bytes: ByteArray, offset: Int, length: Int)
}

/** Take all of [bytes]. */
public fun KiteByteSink.write(bytes: ByteArray) {
    write(bytes, 0, bytes.size)
}
