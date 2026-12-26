package io.github.yuroyami.kitepdf.crypto

import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.PdfFormatException

/**
 * Bytes that a cipher makes in order, [chunks] one after the other, so a stream of any size is encrypted or decrypted
 * with one chunk in memory (#1440). It is for one reader. A read that goes back starts the chunks again.
 */
internal class CipherSource private constructor(override val size: Long, private val chunks: Sequence<ByteArray>) : KiteByteSource {
    private var rest = chunks.iterator()
    private var chunk = ByteArray(0)
    private var chunkStart = 0L

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        if (length == 0) return 0
        if (position < chunkStart) {
            rest = chunks.iterator()
            chunk = ByteArray(0)
            chunkStart = 0
        }
        while (position >= chunkStart + chunk.size) {
            chunkStart += chunk.size
            chunk = if (rest.hasNext()) rest.next() else throw PdfFormatException("the data ends at $chunkStart of $size bytes")
        }
        val from = (position - chunkStart).toInt()
        val n = minOf(length.toLong(), (chunk.size - from).toLong(), size - position).toInt()
        chunk.copyInto(into, offset, from, from + n)
        return n
    }

    companion object {
        /** A whole number of AES blocks. */
        private const val CHUNK = 1 shl 16

        /** [data] under RC4, which encrypts and decrypts alike. */
        fun rc4(key: ByteArray, data: KiteByteSource): KiteByteSource = CipherSource(
            data.size,
            sequence {
                val state = Rc4.State(key)
                for (piece in piecesOf(data, 0, data.size)) yield(piece.also { state.process(it, it) })
            },
        )

        /** What [Aes.decryptCbc] gives for [data]: its first 16 bytes are the IV, and its last byte counts the padding. */
        fun aesDecrypted(key: ByteArray, data: KiteByteSource): KiteByteSource {
            val end = data.size - data.size % 16
            if (end <= 16) return CipherSource(0, emptySequence())
            val last = Aes.decryptCbc(key, bytesOf(data, end - 32, 32), removePadding = false)
            return CipherSource(
                end - 16 - Aes.paddingOf(last),
                sequence {
                    val iv = bytesOf(data, 0, 16)
                    val aes = KitePDF.crypto.aes(key)
                    for (piece in piecesOf(data, 16, end)) yield(piece.also { aes.decryptCbc(iv, it, 0, it.size) })
                },
            )
        }

        /** What [Aes.encryptCbc] gives for [data]. */
        fun aesEncrypted(key: ByteArray, iv: ByteArray, data: KiteByteSource): KiteByteSource {
            val padding = (16 - data.size % 16).toInt()
            return CipherSource(
                16 + data.size + padding,
                sequence {
                    yield(iv.copyOf())
                    val chain = iv.copyOf()
                    val aes = KitePDF.crypto.aes(key)
                    val whole = data.size - data.size % CHUNK
                    for (piece in piecesOf(data, 0, whole)) yield(piece.also { aes.encryptCbc(chain, it, 0, it.size) })
                    val left = bytesOf(data, whole, (data.size - whole).toInt())
                    val end = left.copyOf(left.size + padding)
                    end.fill(padding.toByte(), left.size)
                    aes.encryptCbc(chain, end, 0, end.size)
                    yield(end)
                },
            )
        }

        /** The bytes of [data] from [from] to [to], in new arrays of [CHUNK] bytes, the last one shorter. */
        private fun piecesOf(data: KiteByteSource, from: Long, to: Long): Sequence<ByteArray> = sequence {
            var at = from
            while (at < to) {
                val piece = bytesOf(data, at, minOf(CHUNK.toLong(), to - at).toInt())
                at += piece.size
                yield(piece)
            }
        }

        private fun bytesOf(data: KiteByteSource, from: Long, count: Int): ByteArray {
            val out = ByteArray(count)
            var done = 0
            while (done < count) {
                val n = data.read(from + done, out, done, count - done)
                if (n <= 0) throw PdfFormatException("the data ends at ${from + done} of ${data.size} bytes")
                done += n
            }
            return out
        }
    }
}
