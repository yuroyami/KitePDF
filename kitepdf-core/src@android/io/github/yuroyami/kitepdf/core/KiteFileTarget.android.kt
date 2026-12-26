package io.github.yuroyami.kitepdf.core

import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/**
 * A file on disk that a save changes in place, such as with `CbzEditor.saveInPlace` (#1441). Name the file that the
 * document was opened from. The file must exist. Close the target after the save:
 *
 * ```kotlin
 * KiteFileTarget(File("/comics/atlas.cbz")).use { editor.saveInPlace(it) }
 * ```
 *
 * @throws java.io.IOException when [file] is not there or cannot be opened for writing.
 */
public class KiteFileTarget(file: File) : KiteByteTarget, AutoCloseable {

    private val file: RandomAccessFile = if (file.isFile) RandomAccessFile(file, "rw") else throw FileNotFoundException("$file is not a file")

    override val size: Long get() = file.length()

    override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
        file.seek(position)
        file.write(bytes, offset, length)
    }

    override fun truncate(size: Long) {
        file.setLength(size)
    }

    override fun close() {
        file.close()
    }
}
