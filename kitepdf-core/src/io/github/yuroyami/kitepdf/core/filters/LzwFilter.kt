package io.github.yuroyami.kitepdf.core.filters

import io.github.yuroyami.archivekodec.base.ArchiveException
import io.github.yuroyami.archivekodec.codec.lzw.Lzw
import io.github.yuroyami.archivekodec.codec.lzw.LzwOptions
import io.github.yuroyami.kitepdf.core.PdfFormatException
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary

/**
 * LZW (Lempel-Ziv-Welch) decoder for PDF `LZWDecode` filter (ISO 32000-1 §7.4.4).
 * ArchiveKodec's `Lzw` decodes the codes: 9 to 12 bits, MSB-first, 256 = CLEAR, 257 = EOD.
 *
 * Supports the optional `/EarlyChange` parameter (0 = grow at code-width
 * boundary the standard way; 1 = grow one code earlier, the default per spec).
 * Also wraps the TIFF/PNG predictor pass for image streams.
 */
internal object LzwFilter : PdfFilter {
    override val name: String = "LZWDecode"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray = Predictors.apply(read(input, params).salvaged(name), params)

    fun read(input: ByteArray, params: PdfDictionary?): ReadData {
        val options = LzwOptions { earlyChange = (params?.getInt("EarlyChange")?.toInt() ?: 1) != 0 }
        return try {
            val result = Lzw.decode(input, options, limits = FilterChain.archiveLimits(), keepPartialOutput = true)
            ReadData(result.output, result.error?.let { it.message ?: "damaged" })
        } catch (e: ArchiveException) {
            throw PdfFormatException("LZW: ${e.message}")
        }
    }
}
