package io.github.yuroyami.kitepdf.core.compression

import io.github.yuroyami.archivekodec.codec.deflate.DeflateOptions
import io.github.yuroyami.archivekodec.codec.deflate.InflateOptions
import io.github.yuroyami.archivekodec.codec.deflate.Inflate as ArchiveInflate
import io.github.yuroyami.archivekodec.wrapper.Gzip as ArchiveGzip
import io.github.yuroyami.archivekodec.wrapper.GzipHeader
import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * gzip files (RFC 1952), the form of an `.svgz`. The file that [encode] writes holds no name and no
 * time, so the same input gives the same bytes.
 */
@KiteRawApi
public object KiteGzip {

    /** Whether [bytes] start as a gzip file does: the two bytes of its signature, and DEFLATE (2.3.1). */
    public fun isGzip(bytes: ByteArray): Boolean =
        bytes.size >= 10 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte() && bytes[2] == 8.toByte()

    /** A gzip file that holds [data]. */
    public fun encode(data: ByteArray): ByteArray =
        ArchiveGzip.compress(data, GzipHeader.DEFAULT, DeflateOptions { level = 9; usePlatformDeflater = true })

    /** What [input] holds. An [InflateException] when it is damaged or holds more than [maxOutputBytes]. */
    public fun decode(input: ByteArray, maxOutputBytes: Int): ByteArray =
        Flate.archive { ArchiveGzip.decompress(input, Flate.limits(maxOutputBytes)) }

    /**
     * The start of what [input] holds, to see what it is without unpacking all of it: what its first
     * [inputBytes] bytes unpack to. Empty when it is not a gzip file or is damaged at its start.
     */
    public fun decodeStart(input: ByteArray, inputBytes: Int = 8192): ByteArray {
        if (!isGzip(input)) return ByteArray(0)
        val flags = input[3].toInt()
        var at = 10
        // 2.3: the optional fields come in this order.
        if (flags and 4 != 0) {
            if (at + 2 > input.size) return ByteArray(0)
            at += 2 + (input[at].toInt() and 0xFF) + ((input[at + 1].toInt() and 0xFF) shl 8)
        }
        for (field in intArrayOf(8, 16)) if (flags and field != 0) {
            while (at < input.size && input[at] != 0.toByte()) at++
            at++
        }
        if (flags and 2 != 0) at += 2
        if (at >= input.size) return ByteArray(0)
        val options = InflateOptions {
            // DEFLATE unpacks to at most 1032 times its size.
            limits = Flate.limits(inputBytes * 1032 + 1024)
            allowTrailingData = true
            keepPartialOutput = true
        }
        return try {
            Flate.archive { ArchiveInflate.inflate(input, at, minOf(inputBytes, input.size - at), options) }.output
        } catch (_: InflateException) {
            ByteArray(0)
        }
    }
}
