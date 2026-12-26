package io.github.yuroyami.kitepdf.core

/**
 * A file that a save can change in place: the write side of [KiteByteSource] that writes at a position (#1441).
 * `KiteFileTarget` is one for a file on disk, on the JVM, Android and the native targets.
 *
 * The caller owns the target and closes it after the save. A target that throws ends the save, and the exception
 * reaches the caller.
 */
public interface KiteByteTarget {
    /** The length of the file in bytes, as it stands now. */
    public val size: Long

    /**
     * Writes [length] bytes of [bytes] from [offset] at [position], which is [size] at most. The file grows when
     * they reach past its end. The writer uses [bytes] again after the call.
     */
    public fun write(position: Long, bytes: ByteArray, offset: Int, length: Int)

    /** Cuts the file to [size] bytes, which is less than it has. */
    public fun truncate(size: Long)
}
