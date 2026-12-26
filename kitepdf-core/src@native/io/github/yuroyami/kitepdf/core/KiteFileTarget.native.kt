package io.github.yuroyami.kitepdf.core

/**
 * A file on disk that a save changes in place, such as with `CbzEditor.saveInPlace` (#1441). Name the file that the
 * document was opened from. The file must exist. Close the target after the save:
 *
 * ```kotlin
 * KiteFileTarget("/path/to/atlas.cbz").use { editor.saveInPlace(it) }
 * ```
 *
 * From Swift, pass `url.path` of a file URL, and call `close()` after the save.
 *
 * @throws KiteFormatException when [path] is not there or cannot be opened for writing.
 */
public class KiteFileTarget @Throws(KiteFormatException::class) constructor(path: String) : KiteByteTarget, AutoCloseable {

    private var file: NativeOutput? = openNativeOutput(path)

    override var size: Long = file!!.size
        private set

    override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || length > bytes.size - offset) {
            throw IndexOutOfBoundsException("offset $offset and length $length do not fit an array of ${bytes.size}")
        }
        val open = checkNotNull(file) { "the file target is closed" }
        var done = 0
        while (done < length) {
            val n = open.writeAt(position + done, bytes, offset + done, length - done)
            if (n <= 0) throw KiteFormatException("cannot write ${length - done} bytes at ${position + done}", KiteFailureReason.ReadFailed)
            done += n
            size = maxOf(size, position + done)
        }
    }

    override fun truncate(size: Long) {
        checkNotNull(file) { "the file target is closed" }.truncate(size)
        this.size = size
    }

    override fun close() {
        file?.close()
        file = null
    }
}

/** A file of the platform that is open for writing. */
internal interface NativeOutput {
    /** The size when it was opened. */
    val size: Long

    /** Writes up to [length] bytes of [bytes] from [offset] at [position]. Returns the count, or throws a [KiteFormatException]. */
    fun writeAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int

    fun truncate(size: Long)

    fun close()
}

internal expect fun openNativeOutput(path: String): NativeOutput
