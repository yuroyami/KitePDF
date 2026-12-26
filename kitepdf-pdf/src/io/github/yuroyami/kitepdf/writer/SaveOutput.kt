package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.PdfFormatException
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.crypto.Md5

/**
 * Where a save writes its file: one object after the other to [sink], and a stream a piece at a time, so a save
 * holds no more than the object it is at (#1440). [idSeed] goes in front of the file in its [digest].
 */
internal class SaveOutput(private val sink: KiteByteSink, idSeed: ByteArray) {
    private val hash = Md5.State().apply { update(idSeed) }

    /** The bytes written so far, which is the offset of the next one. */
    var size = 0L
        private set

    fun append(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        hash.update(bytes, offset, length)
        sink.write(bytes, offset, length)
        size += length
    }

    fun append(text: String): Unit = append(text.encodeToByteArray())

    fun append(write: (ByteArrayBuilder) -> Unit): Unit = append(ByteArrayBuilder(1024).also(write).toByteArray())

    /** The bytes of [source]. */
    fun append(source: KiteByteSource) {
        val size = source.size
        val piece = ByteArray(minOf(size, PIECE.toLong()).toInt())
        var at = 0L
        while (at < size) {
            val n = source.read(at, piece, 0, minOf(piece.size.toLong(), size - at).toInt())
            // The dictionary in front of them says how many there are.
            if (n <= 0) throw PdfFormatException("the data of a stream ends at $at of $size bytes")
            append(piece, 0, n)
            at += n
        }
    }

    /** [value] as the indirect object [number] (ISO 32000-1, 7.3.10). */
    fun writeObject(number: Long, generation: Int, value: PdfObject) {
        append("$number $generation obj\n")
        if (value is PdfStream) {
            val body = value.rawSource()
            append { PdfObjectWriter.writeStreamStart(value.dict, body.size, it) }
            append(body)
            append("\nendstream")
        } else {
            append { PdfObjectWriter.writeObject(value, it) }
        }
        append("\nendobj\n")
    }

    /** The MD5 of the seed and of the file so far. It can be asked once. */
    fun digest(): ByteArray {
        hash.finish()
        return hash.digest()
    }

    companion object {
        private const val PIECE = 1 shl 16

        /** [source] as one array. */
        fun bytesOf(source: KiteByteSource): ByteArray {
            if (source.size > Int.MAX_VALUE - 8L) throw PdfFormatException("${source.size} bytes are more than an array holds")
            val out = ByteArrayBuilder(source.size.toInt())
            SaveOutput({ bytes, offset, length -> out.append(bytes, offset, length) }, ByteArray(0)).append(source)
            return out.toByteArray()
        }
    }
}
