package io.github.yuroyami.kitepdf.core.compression

import io.github.yuroyami.archivekodec.base.ArchiveException
import io.github.yuroyami.archivekodec.codec.brotli.BrotliCodecs
import io.github.yuroyami.archivekodec.security.ArchiveLimits
import io.github.yuroyami.archivekodec.security.DecompressionBombException

/**
 * Brotli (RFC 7932) streams, the form that PDF's BrotliDecode filter stores, with windows of up to
 * 2^30 bytes too, which the filter allows and RFC 7932 does not have.
 */
internal object Brotli {

    /** What a stream gave: the [bytes], and what was wrong with it, or null for a stream that is whole. */
    class Result(val bytes: ByteArray, val damage: String?)

    /**
     * Decode [input]. A damaged stream gives the bytes before the damage, as FlateDecode does since #813.
     * Bytes after the end of the stream are ignored. More than [maxOutputBytes] throws [InflateException].
     */
    fun decode(input: ByteArray, maxOutputBytes: Int): Result {
        // Only the absolute cap counts: a valid Brotli stream can pass any ratio limit.
        val limits = ArchiveLimits {
            maxUncompressedBytes = maxOutputBytes.toLong()
            maxCompressionRatio = Int.MAX_VALUE
        }
        return try {
            Result(BrotliCodecs.decoder(largeWindow = true).decompress(input, limits), null)
        } catch (e: DecompressionBombException) {
            throw InflateException("brotli output exceeds cap: ${e.message}", e)
        } catch (e: ArchiveException) {
            // ArchiveKodec keeps nothing of a damaged Brotli stream and takes no byte after the end, so read it again here.
            BrotliSalvage(input, maxOutputBytes).decode()
        }
    }
}
