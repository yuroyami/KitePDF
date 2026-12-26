package io.github.yuroyami.kitepdf.core.filters

import io.github.yuroyami.archivekodec.ArchiveException
import io.github.yuroyami.archivekodec.codec.packbits.PackBits
import io.github.yuroyami.archivekodec.codec.packbits.PackBitsOptions
import io.github.yuroyami.archivekodec.security.ArchiveLimits
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.PdfFormatException
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream

/**
 * PDF stream filters (ISO 32000-1 §7.4).
 *
 * Each stream may have one or more filters applied in sequence (innermost
 * first). The list is in the stream dict's /Filter entry, either a single
 * /Name or an array of /Names. Per-filter parameters live under /DecodeParms.
 *
 * Filter coverage:
 *   - FlateDecode (with TIFF + PNG predictors), ASCIIHexDecode, ASCII85Decode,
 *     RunLengthDecode, LZWDecode, CCITTFaxDecode. ArchiveKodec decodes the
 *     DEFLATE, LZW and run-length data; the rest is implemented here.
 *   - DCTDecode (JPEG), JPXDecode (JPEG 2000) and JBIG2Decode: image codecs,
 *     not byte filters, so they are handled at the image-XObject layer
 *     ([io.github.yuroyami.kitepdf.core.render.KiteImageData]). [FilterChain.decode]
 *     throws on them; [FilterChain.decodeToTerminal] stops at them instead, for a
 *     stream that wraps one in transport filters (ISO 32000-1 §7.4), e.g.
 *     `[/ASCII85Decode /DCTDecode]`.
 *   - Crypt: passes the data through, since the decryption that it names happens as the stream is read (7.4.10, #817).
 */
public class UnsupportedFilterException(public val filterName: String) :
    RuntimeException("Filter not yet implemented: /$filterName")

public interface PdfFilter {
    public val name: String
    public fun decode(input: ByteArray, params: PdfDictionary?): ByteArray
}

/**
 * Result of [FilterChain.decodeToTerminal]: [bytes] decoded up through (not
 * including) the first filter name [FilterChain.decode]'s registry does not
 * handle, plus [terminalParams], that filter's own `/DecodeParms` entry
 * (ISO 32000-1 §7.4, Table 5: the entry aligned with its position in
 * `/Filter`, not necessarily the first dictionary in the array).
 *
 * [terminalParams] is null when every filter was handled, in which case
 * [bytes] is the complete decode and there is no terminal filter left.
 */
public class TerminalDecodeResult(
    public val bytes: ByteArray,
    public val terminalParams: PdfDictionary?,
)

public object FilterChain {

    /**
     * Hard ceiling on any single filter's decoded output (512 MiB).
     *
     * A kilobyte of crafted FlateDecode/LZW/RunLength data can expand to
     * gigabytes and OOM the host app; MuPDF caps this and so do we. Exceeding
     * the cap throws, which the document's lenient resolve path turns into a
     * null object / placeholder image, so the file still opens.
     */
    public const val MAX_DECODED_STREAM: Int = 512 shl 20

    /** ArchiveKodec limits for one filter: the [MAX_DECODED_STREAM] cap and no ratio check. */
    internal fun archiveLimits(): ArchiveLimits = ArchiveLimits {
        maxUncompressedBytes = MAX_DECODED_STREAM.toLong()
        maxCompressionRatio = Int.MAX_VALUE
    }

    /** Apply every filter in this stream's /Filter chain to its raw bytes. */
    public fun decode(stream: PdfStream): ByteArray {
        val dict = stream.dict
        val (filterNames, paramsList) = chainOf(dict)
        if (filterNames.isEmpty()) return stream.rawBytes

        var current = stream.rawBytes
        for ((i, name) in filterNames.withIndex()) {
            val filter = registry[name] ?: run {
                kiteWarn { "filter: $name is not supported" }
                throw UnsupportedFilterException(name)
            }
            current = try {
                filter.decode(current, paramsList[i])
            } catch (e: Exception) {
                kiteWarn { "filter: $name failed: ${e.message}" }
                throw e
            }
        }
        return current
    }

    /**
     * Like [decode], but stops at the first filter name absent from the
     * registry instead of throwing. `DCTDecode`, `JPXDecode` and `JBIG2Decode`
     * are image codecs, not byte filters (ISO 32000-1 §7.4), so a stream that
     * wraps one in transport filters, e.g. `[/ASCII85Decode /DCTDecode]`, can
     * never finish through [decode]. The image-XObject layer calls this
     * instead, decodes the terminal filter itself, and uses
     * [TerminalDecodeResult.terminalParams] for that filter's own parameters.
     */
    public fun decodeToTerminal(stream: PdfStream): TerminalDecodeResult {
        val dict = stream.dict
        val (filterNames, paramsList) = chainOf(dict)
        if (filterNames.isEmpty()) return TerminalDecodeResult(stream.rawBytes, null)

        var current = stream.rawBytes
        for ((i, name) in filterNames.withIndex()) {
            val filter = registry[name] ?: return TerminalDecodeResult(current, paramsList[i])
            current = try {
                filter.decode(current, paramsList[i])
            } catch (e: Exception) {
                kiteWarn { "filter: $name failed: ${e.message}" }
                throw e
            }
        }
        return TerminalDecodeResult(current, null)
    }

    /**
     * The filters of [dict] and the parameters of each. The document resolves references to these
     * entries as it reads the stream (ISO 32000-1, 7.3.10), so any value left here that is not of the
     * types of Table 5 (7.3.8.2) names no filter, and a warning says so (#1153).
     */
    private fun chainOf(dict: PdfDictionary): Pair<List<String>, List<PdfDictionary?>> = try {
        val names = extractFilterNames(dict["Filter"])
        names to if (names.isEmpty()) emptyList() else extractDecodeParms(dict["DecodeParms"], names.size)
    } catch (e: PdfFormatException) {
        kiteWarn { "filter: ${e.message}" }
        throw e
    }

    /** An entry whose value is null is the same as an absent one (ISO 32000-1, 7.3.7). */
    private fun extractFilterNames(value: PdfObject?): List<String> = when (value) {
        null, PdfNull -> emptyList()
        is PdfName -> listOf(value.value)
        is PdfArray -> value.map { (it as? PdfName)?.value ?: throw PdfFormatException("/Filter entry not a Name") }
        else -> throw PdfFormatException("/Filter must be Name or Array of Names")
    }

    private fun extractDecodeParms(value: PdfObject?, count: Int): List<PdfDictionary?> = when (value) {
        null, PdfNull -> List(count) { null }
        is PdfDictionary -> List(count) { i -> if (i == 0) value else null }
        is PdfArray -> List(count) { i ->
            val v = value.getOrNull(i)
            if (v == null || v == PdfNull) null
            else v as? PdfDictionary ?: throw PdfFormatException("/DecodeParms entry not dict/null")
        }
        else -> throw PdfFormatException("/DecodeParms must be dict or array")
    }

    private val registry: Map<String, PdfFilter> = mapOf(
        "FlateDecode" to FlateFilter,
        "Fl" to FlateFilter,
        // ISO 32000-1, 7.4.10: the crypt filter is applied with the decryption, before the stream
        // reaches the chain, and /Identity passes the data through, so here it does nothing (#817).
        "Crypt" to CryptFilter,
        "ASCIIHexDecode" to AsciiHexFilter,
        "AHx" to AsciiHexFilter,
        "ASCII85Decode" to Ascii85Filter,
        "A85" to Ascii85Filter,
        "RunLengthDecode" to RunLengthFilter,
        "RL" to RunLengthFilter,
        "LZWDecode" to LzwFilter,
        "LZW" to LzwFilter,
        "CCITTFaxDecode" to CcittFaxFilter,
        "CCF" to CcittFaxFilter,
    )
}

/**
 * A damaged stream gives the bytes decoded before the damage, as MuPDF, Poppler and PDFium give them
 * and as [FlateFilter] does since #813: one bad byte lost the whole page (#1148).
 */
internal fun warnPartial(filter: String, what: String?, kept: Int) {
    kiteWarn { "filter: $filter: $what; keeping the $kept bytes decoded before it" }
}

/* ─── Crypt ───────────────────────────────────────────────────────────────── */

/** `/Crypt`: decryption happens as the stream is read, so in the chain the data passes through (7.4.10). */
internal object CryptFilter : PdfFilter {
    override val name: String = "Crypt"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray = input
}

/* ─── FlateDecode ─────────────────────────────────────────────────────────── */

public object FlateFilter : PdfFilter {
    override val name: String = "FlateDecode"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray {
        val inflated = Zlib.decode(input, verifyChecksum = false, maxOutputBytes = FilterChain.MAX_DECODED_STREAM, salvage = true)
        val predictor = (params?.getInt("Predictor")?.toInt()) ?: 1
        if (predictor == 1) return inflated
        val columns = (params?.getInt("Columns")?.toInt()) ?: 1
        val colors = (params?.getInt("Colors")?.toInt()) ?: 1
        val bits = (params?.getInt("BitsPerComponent")?.toInt()) ?: 8
        return Predictors.apply(inflated, predictor, columns, colors, bits)
    }
}

/* ─── ASCIIHexDecode ──────────────────────────────────────────────────────── */

public object AsciiHexFilter : PdfFilter {
    override val name: String = "ASCIIHexDecode"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray {
        val out = ByteArrayBuilder(input.size / 2)
        var pending = -1
        for (b in input) {
            val c = b.toInt() and 0xFF
            if (c == '>'.code) break
            val nibble = hexDigit(c)
            if (nibble == null) {
                if (isWhitespace(c)) continue
                warnPartial(name, "bad byte 0x${c.toString(16)}", out.size())
                break
            }
            if (pending < 0) pending = nibble
            else {
                out.append((((pending shl 4) or nibble) and 0xFF).toByte())
                pending = -1
            }
        }
        if (pending >= 0) out.append(((pending shl 4) and 0xFF).toByte())
        return out.toByteArray()
    }

    private fun hexDigit(c: Int): Int? = when (c) {
        in '0'.code..'9'.code -> c - '0'.code
        in 'a'.code..'f'.code -> c - 'a'.code + 10
        in 'A'.code..'F'.code -> c - 'A'.code + 10
        else -> null
    }
    private fun isWhitespace(c: Int) =
        c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32
}

/* ─── ASCII85Decode ───────────────────────────────────────────────────────── */

public object Ascii85Filter : PdfFilter {
    override val name: String = "ASCII85Decode"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray {
        val out = ByteArrayBuilder(input.size * 4 / 5 + 4)
        // Optional <~ prefix; ~> terminator
        var i = 0
        if (input.size >= 2 && input[0] == '<'.code.toByte() && input[1] == '~'.code.toByte()) i = 2

        val group = IntArray(5)
        var groupLen = 0
        while (i < input.size) {
            val c = input[i++].toInt() and 0xFF
            when {
                c == '~'.code -> break
                c == 'z'.code && groupLen == 0 -> {
                    // Special case: 5 zero bytes shorthand.
                    repeat(4) { out.append(0) }
                }
                c in '!'.code..'u'.code -> {
                    group[groupLen++] = c - '!'.code
                    if (groupLen == 5) {
                        flushGroup(group, 5, out)
                        groupLen = 0
                    }
                }
                isWhitespace(c) -> { /* skip */ }
                else -> {
                    warnPartial(name, "bad byte 0x${c.toString(16)}", out.size())
                    break
                }
            }
        }
        if (groupLen > 0) {
            // Pad with 'u' (84) per spec, then emit (groupLen-1) bytes.
            for (k in groupLen until 5) group[k] = 84
            flushGroup(group, groupLen, out)
        }
        return out.toByteArray()
    }

    private fun flushGroup(group: IntArray, valid: Int, out: ByteArrayBuilder) {
        var n = 0L
        for (k in 0 until 5) n = n * 85 + group[k]
        val bytes = byteArrayOf(
            ((n ushr 24) and 0xFF).toByte(),
            ((n ushr 16) and 0xFF).toByte(),
            ((n ushr 8) and 0xFF).toByte(),
            (n and 0xFF).toByte(),
        )
        out.append(bytes, 0, valid - 1)
    }

    private fun isWhitespace(c: Int) =
        c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32
}

/* ─── RunLengthDecode ─────────────────────────────────────────────────────── */

public object RunLengthFilter : PdfFilter {
    override val name: String = "RunLengthDecode"

    /** ArchiveKodec's `PackBits` decodes it, with the length byte 128 as the end of the data. */
    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray {
        val options = PackBitsOptions.PDF_RUN_LENGTH.copy {
            limits = FilterChain.archiveLimits()
            keepPartialOutput = true
        }
        return try {
            val result = PackBits.decode(input, options)
            result.error?.let { warnPartial(name, it.message, result.output.size) }
            result.output
        } catch (e: ArchiveException) {
            throw PdfFormatException("RLE: ${e.message}")
        }
    }
}
