package io.github.yuroyami.kitepdf.core

import java.io.File
import java.io.RandomAccessFile

/**
 * A file on disk as a [KiteByteSource], read at an offset when a reader asks (#906). Open a
 * document on it with `PdfDocument.open(source)`, `EpubDocument.open(source, settings)`,
 * `CbzDocument.open(source)`, `XpsDocument.open(source)` or `KiteDoc.open(source)`, and the
 * document holds only the parts it has read, so a file larger than the heap opens.
 *
 * The source keeps the file open. Close it after the document that reads it:
 *
 * ```kotlin
 * KiteFileSource(File("/scans/atlas.pdf")).use { source ->
 *     val doc = PdfDocument.open(source)
 *     // ... read the document ...
 * }
 * ```
 *
 * Each read names its place in the file and one runs at a time, so readers on several threads
 * never move each other's place. A read on an interrupted thread reads as any other, and leaves
 * the file open and the thread interrupted. The file must not change while a document reads it.
 *
 * @throws java.io.IOException when [file] cannot be opened for reading.
 */
public class KiteFileSource(file: File) : KiteByteSource, AutoCloseable {

    // Not its channel, which an interrupted thread closes for every other reader (#1052).
    private val file = RandomAccessFile(file, "r")

    override val size: Long = this.file.length()

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        return synchronized(file) {
            file.seek(position)
            file.read(into, offset, length)
        }
    }

    override fun close() {
        file.close()
    }
}
