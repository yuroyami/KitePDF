package io.github.yuroyami.kitepdf.core.filters

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.base.ArchiveException
import io.github.yuroyami.archivekodec.base.ArchiveFormatException
import io.github.yuroyami.archivekodec.codec.ByteSink
import io.github.yuroyami.archivekodec.codec.ByteSource
import io.github.yuroyami.archivekodec.codec.brotli.BrotliCodecs
import io.github.yuroyami.archivekodec.codec.deflate.InflateException
import io.github.yuroyami.archivekodec.codec.packbits.PackBits
import io.github.yuroyami.archivekodec.codec.packbits.PackBitsOptions
import io.github.yuroyami.archivekodec.security.ArchiveLimits
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.compression.Brotli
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
 *   - BrotliDecode (with the same predictors), the PDF Association's extension of PDF 2.0
 *     (EXTN-BROTLI-1). ArchiveKodec decodes the Brotli data.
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

/** A stream without its byte filters, as [FilterChain.unwrap] gives it. */
@KiteRawApi
public class UnwrappedStream internal constructor(
    /** The data. When [predictor] is not null, it still has that predictor on it. */
    public val bytes: ByteArray,
    /** The parameters of the predictor (ISO 32000-1, 7.4.4.4) that [bytes] still has, or null for none. */
    public val predictor: PdfDictionary?,
    /** The filters that are left, from the first one that is not a byte filter on, such as `DCTDecode`. */
    public val filters: List<String>,
    /** The parameters of each of [filters]. */
    public val filterParams: List<PdfDictionary?>,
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
     * [stream] without the filters at the start of its chain that turn bytes into bytes, for a writer
     * that compresses the data again. The last of them keeps its predictor, because the predicted rows
     * compress better. Null when the chain names a filter that no reader can undo here, or when a
     * filter finds damage, where [decode] gives the readable part: a writer must not replace a damaged
     * stream with that part.
     */
    @KiteRawApi
    public fun unwrap(stream: PdfStream): UnwrappedStream? {
        val (names, params) = runCatching { chainOf(stream.dict) }.getOrElse { return null }
        var current = stream.rawBytes
        for ((i, name) in names.withIndex()) {
            val filter = byteFilters[name]
                ?: return if (name in TERMINALS) UnwrappedStream(current, null, names.drop(i), params.drop(i)) else null
            val read = runCatching { filter.read(current, params[i]) }.getOrElse { return null }
            if (read.damage != null) return null
            val predictor = params[i]?.takeIf { filter.predicts && (it.getInt("Predictor") ?: 1L) != 1L }
            current = when {
                predictor == null -> read.bytes
                i == names.lastIndex -> return UnwrappedStream(read.bytes, predictorOf(predictor), emptyList(), emptyList())
                else -> Predictors.apply(read.bytes, predictor)
            }
        }
        return UnwrappedStream(current, null, emptyList(), emptyList())
    }

    /**
     * Writes what [decode] gives for [stream] to [sink], a piece at a time. Data with no filter, or with
     * FlateDecode alone, goes through with one piece in memory, whatever its size, and so passes the cap of
     * [MAX_DECODED_STREAM]. BrotliDecode holds its window. Any other chain is decoded whole first, under that cap.
     *
     * Returns true when the data was whole. A damaged stream gives its readable part and returns false, and so
     * does a read of the file that fails. What [sink] throws reaches the caller.
     */
    @KiteRawApi
    public fun decodeTo(stream: PdfStream, sink: KiteByteSink): Boolean {
        val (names, params) = runCatching { chainOf(stream.dict) }.getOrElse { e ->
            kiteWarn { "filter: a stream has no filter that can be read: ${e.message}" }
            return false
        }
        // /Crypt says how the stream was encrypted, which its raw bytes no longer are.
        val steps = names.indices.filter { names[it] != "Crypt" }
        val name = steps.singleOrNull()?.takeIf { (params[it]?.getInt("Predictor") ?: 1L) == 1L }?.let(names::get)
        val writer = CountingSink(sink)
        val whole = try {
            when {
                steps.isEmpty() -> copy(stream.rawSource().asArchiveSource(), writer)
                name == "FlateDecode" || name == "Fl" -> inflateTo(stream.rawSource(), writer)
                name == "BrotliDecode" || name == "Br" ->
                    BrotliCodecs.decoder(largeWindow = true).decompress(stream.rawSource().asArchiveSource(), writer, PIECEWISE).let { true }
                else -> false
            }
        } catch (e: Exception) {
            writer.failure?.let { throw it }
            kiteWarn { "filter: ${name ?: "a stream"} stopped after ${writer.written} bytes: ${e.message}" }
            false
        }
        return whole || finishTo(stream, writer)
    }

    /**
     * Writes the rest of what [decode] gives, after the bytes that [writer] has: all of it for a chain that has no
     * decoder for pieces, and the last bytes before the damage for one that has. A damaged stream of a large file
     * goes without these, because [decode] holds the file whole.
     */
    private fun finishTo(stream: PdfStream, writer: CountingSink): Boolean {
        if (writer.written > MAX_SALVAGE || writer.written > 0 && stream.rawSource().size > MAX_SALVAGE) return false
        val open = runCatching { unwrap(stream) }.getOrNull()
        // A filter of an image stays, as in decode, so only the damage of the byte filters counts.
        val bytes = if (open != null && open.predictor == null && open.filters.isEmpty()) open.bytes
            else runCatching { decode(stream) }.getOrElse { e ->
                kiteWarn { "filter: a stream has no more bytes that can be read: ${e.message}" }
                return false
            }
        if (bytes.size > writer.written) writer.write(bytes, writer.written.toInt(), bytes.size - writer.written.toInt())
        return open != null
    }

    private fun copy(from: ByteSource, writer: CountingSink): Boolean {
        val piece = ByteArray(PIECE)
        while (true) {
            val n = from.read(piece, 0, piece.size)
            if (n < 0) return true
            writer.write(piece, 0, n)
        }
    }

    /** The zlib data of [raw]. It is read as raw DEFLATE after its header, because the trailer may be wrong or missing (#813). */
    private fun inflateTo(raw: KiteByteSource, writer: CountingSink): Boolean {
        val head = ByteArray(2)
        // Any other header is for the decoder that finds out what is wrong with it.
        if (raw.size < 2 || raw.read(0, head, 0, 2) != 2) return false
        val cmf = head[0].toInt() and 0xFF
        val flags = head[1].toInt() and 0xFF
        if (cmf and 0x0F != 8 || (cmf shl 8 or flags) % 31 != 0 || flags and 0x20 != 0) return false
        return try {
            copy(Codecs.DEFLATE.source(raw.asArchiveSource(2), PIECEWISE), writer)
        } catch (e: ArchiveFormatException) {
            // The DEFLATE data ended, and what follows it is the trailer, which this decoder refuses. Damage is an InflateException.
            if (e is InflateException || writer.failure != null) throw e
            true
        }
    }

    private fun KiteByteSource.asArchiveSource(from: Long = 0): ByteSource {
        var position = from
        return ByteSource { into, offset, length ->
            if (position >= size) return@ByteSource -1
            val n = read(position, into, offset, length)
            if (n <= 0 && length > 0) throw PdfFormatException("the data ends at $position of $size bytes")
            position += n
            n
        }
    }

    /** Counts what goes to [sink], and keeps what it throws apart from damage of the data. */
    private class CountingSink(private val sink: KiteByteSink) : ByteSink {
        var written = 0L
        var failure: Throwable? = null

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            try {
                sink.write(bytes, offset, length)
            } catch (e: Throwable) {
                failure = e
                throw e
            }
            written += length
        }
    }

    private const val PIECE = 1 shl 16

    /** The most bytes of a damaged stream that [finishTo] decodes a second time. */
    private const val MAX_SALVAGE = 64L shl 20

    /** No limit on the output, because it is not held: a caller stops it in the sink. */
    private val PIECEWISE = ArchiveLimits { maxUncompressedBytes = Long.MAX_VALUE }

    /** The entries of [params] that describe the predictor, without the ones of one filter such as `/EarlyChange`. */
    private fun predictorOf(params: PdfDictionary) = PdfDictionary(params.map.filterKeys { it in PREDICTOR_KEYS })

    private val PREDICTOR_KEYS = setOf("Predictor", "Columns", "Colors", "BitsPerComponent")

    /** The filters that make samples of an image out of the data, which a writer leaves as they are. */
    private val TERMINALS = setOf("DCTDecode", "DCT", "JPXDecode", "JBIG2Decode", "CCITTFaxDecode", "CCF")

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
        // The extension of the PDF Association (EXTN-BROTLI-1). It allows no inline image to use the filter,
        // and names no abbreviation; MuPDF reads /Br, so that a file with one draws there.
        "BrotliDecode" to BrotliFilter,
        "Br" to BrotliFilter,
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

    /** The filters of the [registry] that turn bytes into bytes. `/Crypt` is not one of them, because it says how the stream is encrypted. */
    private val byteFilters: Map<String, ByteFilter> = buildMap {
        fun put(filter: ByteFilter, vararg names: String) = names.forEach { put(it, filter) }
        // Without its salvage, a damaged stream throws.
        put(ByteFilter(predicts = true) { data, _ -> ReadData(Zlib.decode(data, verifyChecksum = false, maxOutputBytes = MAX_DECODED_STREAM), null) }, "FlateDecode", "Fl")
        put(ByteFilter(predicts = true) { data, _ -> BrotliFilter.read(data) }, "BrotliDecode", "Br")
        put(ByteFilter(predicts = true, LzwFilter::read), "LZWDecode", "LZW")
        put(ByteFilter { data, _ -> AsciiHexFilter.read(data) }, "ASCIIHexDecode", "AHx")
        put(ByteFilter { data, _ -> Ascii85Filter.read(data) }, "ASCII85Decode", "A85")
        put(ByteFilter { data, _ -> RunLengthFilter.read(data) }, "RunLengthDecode", "RL")
    }
}

/**
 * A damaged stream gives the bytes decoded before the damage, as MuPDF, Poppler and PDFium give them
 * and as [FlateFilter] does since #813: one bad byte lost the whole page (#1148).
 */
private fun warnPartial(filter: String, what: String, kept: Int) {
    kiteWarn { "filter: $filter: $what; keeping the $kept bytes decoded before it" }
}

/** What a [ByteFilter] read: the [bytes], and what stopped it early, or null when nothing did. */
internal class ReadData(val bytes: ByteArray, val damage: String?)

/** A filter that [FilterChain.unwrap] can undo. [read] leaves the predictor on the data, which only a filter that [predicts] has. */
private class ByteFilter(val predicts: Boolean = false, val read: (ByteArray, PdfDictionary?) -> ReadData)

/** What a filter called [filter] gives for this, with a warning when the data was damaged. */
internal fun ReadData.salvaged(filter: String): ByteArray {
    damage?.let { warnPartial(filter, it, bytes.size) }
    return bytes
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
        return Predictors.apply(inflated, params)
    }
}

/* ─── BrotliDecode ────────────────────────────────────────────────────────── */

/**
 * `/BrotliDecode`: RFC 7932 data with no header of its own, and the predictor parameters of FlateDecode
 * (EXTN-BROTLI-1, an extension of ISO 32000-2, 7.4.4).
 */
internal object BrotliFilter : PdfFilter {
    override val name: String = "BrotliDecode"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray = Predictors.apply(read(input).salvaged(name), params)

    fun read(input: ByteArray): ReadData = Brotli.decode(input, FilterChain.MAX_DECODED_STREAM).let { ReadData(it.bytes, it.damage) }
}

/* ─── ASCIIHexDecode ──────────────────────────────────────────────────────── */

public object AsciiHexFilter : PdfFilter {
    override val name: String = "ASCIIHexDecode"

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray = read(input).salvaged(name)

    internal fun read(input: ByteArray): ReadData {
        val out = ByteArrayBuilder(input.size / 2)
        var damage: String? = null
        var pending = -1
        for (b in input) {
            val c = b.toInt() and 0xFF
            if (c == '>'.code) break
            val nibble = hexDigit(c)
            if (nibble == null) {
                if (isWhitespace(c)) continue
                damage = "bad byte 0x${c.toString(16)}"
                break
            }
            if (pending < 0) pending = nibble
            else {
                out.append((((pending shl 4) or nibble) and 0xFF).toByte())
                pending = -1
            }
        }
        if (pending >= 0) out.append(((pending shl 4) and 0xFF).toByte())
        return ReadData(out.toByteArray(), damage)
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

    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray = read(input).salvaged(name)

    internal fun read(input: ByteArray): ReadData {
        val out = ByteArrayBuilder(input.size * 4 / 5 + 4)
        var damage: String? = null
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
                    damage = "bad byte 0x${c.toString(16)}"
                    break
                }
            }
        }
        if (groupLen > 0) {
            // Pad with 'u' (84) per spec, then emit (groupLen-1) bytes.
            for (k in groupLen until 5) group[k] = 84
            flushGroup(group, groupLen, out)
        }
        return ReadData(out.toByteArray(), damage)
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
    override fun decode(input: ByteArray, params: PdfDictionary?): ByteArray = read(input).salvaged(name)

    internal fun read(input: ByteArray): ReadData {
        return try {
            val result = PackBits.decode(input, PackBitsOptions.PDF_RUN_LENGTH, limits = FilterChain.archiveLimits(), keepPartialOutput = true)
            ReadData(result.output, result.error?.let { it.message ?: "damaged" })
        } catch (e: ArchiveException) {
            throw PdfFormatException("RLE: ${e.message}")
        }
    }
}
