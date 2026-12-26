package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFormatException
import java.io.File
import java.io.InputStream

/**
 * The bytes of [stream], or a [KiteFormatException] once they pass [maxBytes], before memory runs out (#829).
 *
 * [expected] is the length the caller thinks the stream has, or 0. When it is right the bytes go into
 * one array of that length, so the read needs no more memory than the document (#1158). A stream that
 * ends early gives what it had, and one that goes on is read on in pieces, which join once at the end.
 */
internal fun readBounded(stream: InputStream, maxBytes: Int, what: String, expected: Long = 0L): ByteArray {
    require(maxBytes >= 0) { "maxBytes is 0 or more, not $maxBytes" }
    val pieces = ArrayList<ByteArray>()
    var piece = ByteArray(if (expected in 1L..maxBytes.toLong()) expected.toInt() else PIECE)
    var filled = 0
    var total = 0L
    while (true) {
        if (filled == piece.size) {
            // Full: one more byte tells whether the stream ends here, without another piece.
            val next = stream.read()
            if (next < 0) break
            pieces += piece
            piece = ByteArray(PIECE)
            piece[0] = next.toByte()
            filled = 1
            total++
        } else {
            val n = stream.read(piece, filled, piece.size - filled)
            if (n < 0) break
            filled += n
            total += n
        }
        if (total > maxBytes) throw tooLarge(what, maxBytes)
    }
    if (pieces.isEmpty()) return if (filled == piece.size) piece else piece.copyOf(filled)
    val out = ByteArray(total.toInt())
    var at = 0
    for (part in pieces) { part.copyInto(out, at); at += part.size }
    piece.copyInto(out, at, 0, filled)
    return out
}

/** The bytes of [file], refused before a byte is read when its length passes [maxBytes]. */
internal fun readBounded(file: File, maxBytes: Int): ByteArray {
    val length = file.length()
    if (length > maxBytes) throw tooLarge("the file ${file.path} ($length bytes)", maxBytes)
    return file.inputStream().use { readBounded(it, maxBytes, "the file ${file.path}", expected = length) }
}

internal fun tooLarge(what: String, maxBytes: Int): KiteFormatException =
    KiteFormatException("$what is larger than $maxBytes bytes, the limit of this call; pass a larger maxBytes to open it", KiteFailureReason.TooLarge)

/** How much a stream of unknown length reads into one array. */
private const val PIECE = 256 * 1024
