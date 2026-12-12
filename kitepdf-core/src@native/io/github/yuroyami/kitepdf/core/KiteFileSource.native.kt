package io.github.yuroyami.kitepdf.core

/**
 * A file on disk as a [KiteByteSource], read at an offset when a reader asks (#1029). Open a
 * document on it with `PdfDocument.open(source)`, `EpubDocument.open(source, settings)`,
 * `CbzDocument.open(source)`, `XpsDocument.open(source)` or `KiteDoc.open(source)`, and the
 * document holds only the parts it has read, so a file larger than memory opens.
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
 * Reads are positional (`pread` on Apple and Linux, `pread64` on Android Native, `ReadFile` at an
 * offset on Windows), so readers on several threads never move each other's place. On Windows the
 * path may hold any Unicode name. The file must not change while a document reads it.
 *
 * @throws KiteFormatException when [path] cannot be opened for reading.
 */
public class KiteFileSource @Throws(KiteFormatException::class) constructor(path: String) : KiteByteSource, AutoCloseable {

    private var file: NativeFile? = openNativeFile(path)

    override val size: Long = file!!.size

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || length > into.size - offset) {
            throw IndexOutOfBoundsException("offset $offset and length $length do not fit an array of ${into.size}")
        }
        val open = checkNotNull(file) { "the file source is closed" }
        if (position >= size) return -1
        if (length == 0) return 0
        return open.readAt(position, into, offset, length)
    }

    override fun close() {
        file?.close()
        file = null
    }
}

/** An open file of the platform. Each native family opens and reads it with its own calls. */
internal interface NativeFile {
    val size: Long

    /** Reads up to [length] bytes at [position] into [into] from [offset]. Returns the count, or throws a [KiteFormatException]. */
    fun readAt(position: Long, into: ByteArray, offset: Int, length: Int): Int

    fun close()
}

/*
 * The C calls live in the per-family source sets, not here: the metadata compiler refuses cinterop
 * signatures whose C widths differ between the member targets (off_t, size_t).
 */
internal expect fun openNativeFile(path: String): NativeFile
