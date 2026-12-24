package io.github.yuroyami.kitepdf.content

import io.github.yuroyami.kitepdf.core.ByteReader
import io.github.yuroyami.kitepdf.core.PdfFormatException
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.Lexer
import io.github.yuroyami.kitepdf.parser.Parser
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.Token
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace

/**
 * Content stream parsing (ISO 32000-1 §7.8 + §8 + §9).
 *
 * A content stream is a postfix-operator program: operands come first, then
 * the operator name. We tokenize with the regular [Lexer] (syntax is the same
 * as the body), gather operands on a small stack, and emit one [Operation]
 * per operator we encounter.
 *
 * NOTE: this is just *parsing*. The graphics state machine lives in
 * [io.github.yuroyami.kitepdf.render.PageRenderer], which consumes these
 * operations. Text extraction only inspects which operators were emitted
 * with which operands.
 */
/**
 * One content-stream operation: an [operator] and its [operands].
 *
 * Inline images (`BI … ID … EI`) are NOT operand-based: their data is binary
 * and not tokenizable, so they are represented as a single operation with
 * operator `"BI"` and their entire `BI…EI` source captured in [inlineImage].
 * Re-serialization writes [inlineImage] back verbatim. Regular operations leave
 * it null.
 */
public data class Operation(
    val operator: String,
    val operands: List<PdfObject>,
    val inlineImage: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Operation) return false
        if (operator != other.operator || operands != other.operands) return false
        return if (inlineImage == null) other.inlineImage == null
        else other.inlineImage != null && inlineImage.contentEquals(other.inlineImage)
    }

    override fun hashCode(): Int {
        var r = operator.hashCode()
        r = 31 * r + operands.hashCode()
        r = 31 * r + (inlineImage?.contentHashCode() ?: 0)
        return r
    }
}

public object ContentStreamParser {

    /**
     * Hard cap on operations parsed from one content stream. An adversarial
     * (or repair-path-mangled) stream with hundreds of millions of operators
     * would otherwise allocate an unbounded operation list; past the cap we
     * stop parsing and render what was collected. This is lenient, like every
     * other salvage path here.
     */
    private const val MAX_OPS_PER_STREAM = 5_000_000

    /**
     * Parse the decoded content-stream bytes into a flat list of operations.
     *
     * Recovery (MuPDF parity, north-star gate #1): a single malformed operand or
     * operator must NOT abort the whole page. Any exception thrown while reading a
     * token/object is caught, the offending byte(s) are skipped, and parsing
     * resumes at the next operator. Forward progress is guaranteed: every catch
     * path advances the reader past the position where the failure was observed,
     * so a stubbornly-bad byte can never spin the loop.
     */
    public fun parse(bytes: ByteArray): List<Operation> = parse(bytes, emptyMap())

    /**
     * The `/ColorSpace` resources an inline image may name, for [parse]. The
     * renderer, text extraction and the editor all read inline images through
     * this map, so they split a content stream at the same bytes (#266).
     */
    internal fun colorSpaces(resources: PdfDictionary?, refs: IndirectResolver): ColorSpaces =
        ColorSpaces(runCatching { resources?.getDict("ColorSpace", refs) }.getOrNull()?.map ?: emptyMap(), refs)

    /**
     * The colour spaces that [raw], a `/ColorSpace` resource dictionary, names, each resolved when it is
     * first asked for: a Separation reads a function and an ICCBased a profile, and most streams name
     * few of them (#1055).
     */
    internal class ColorSpaces(val raw: Map<String, PdfObject>, private val refs: IndirectResolver) : AbstractMap<String, KiteColorSpace>() {
        private val spaces = HashMap<String, KiteColorSpace?>()

        override fun get(key: String): KiteColorSpace? {
            spaces[key]?.let { return it }
            if (key in spaces) return null
            val value = raw[key] ?: return null
            return runCatching { KiteColorSpace.resolve(value, refs) }.getOrNull().also { spaces[key] = it }
        }

        override fun containsKey(key: String): Boolean = get(key) != null

        override val entries: Set<Map.Entry<String, KiteColorSpace>>
            get() = raw.keys.mapNotNull { name -> get(name)?.let { name to it } }.toMap().entries
    }

    /**
     * About the bytes that [ops] hold in memory, for the operation cache of a document:
     * 104 an operation, as measured on a page of path operators, plus the bytes of their
     * strings and inline images.
     */
    internal fun retainedBytes(ops: List<Operation>): Long {
        var total = ops.size * BYTES_PER_OPERATION
        for (op in ops) {
            op.inlineImage?.let { total += it.size }
            // Every operand counts, a number or a name too, so the cache's budget means what it says:
            // a 134 MB operation of five million numbers counted as 104 bytes (#977).
            for (operand in op.operands) total += BYTES_PER_OPERAND + operandBytes(operand)
        }
        return total
    }

    private const val BYTES_PER_OPERATION = 104L

    /** A boxed number or name and its slot in the operand list, on the JVM. */
    private const val BYTES_PER_OPERAND = 28L

    private fun operandBytes(operand: PdfObject): Long = when (operand) {
        is io.github.yuroyami.kitepdf.core.parser.PdfString -> operand.bytes.size.toLong()
        is PdfArray -> operand.items.sumOf { operandBytes(it) + BYTES_PER_OPERAND }
        is PdfDictionary -> operand.map.entries.sumOf { (k, v) -> k.length + 2 * BYTES_PER_OPERAND + operandBytes(v) }
        else -> 0L
    }

    /**
     * The most operands one operator keeps. ISO 32000-1, Annex A: the operator that takes the most is
     * `scn` or `SCN` in a DeviceN space, one per colorant (at most 32, Annex C, Table C.1) and a pattern
     * name. Operators read their operands from the top of the stack, so past this bound the oldest
     * are dropped, as a lenient parser does; MuPDF reports "stack overflow" for such a stream (#977).
     */
    private const val MAX_OPERANDS = 64

    /** Resource names determine inline sample counts (ISO 32000-1, 8.9.7). */
    internal fun parse(bytes: ByteArray, colorSpaces: Map<String, KiteColorSpace>): List<Operation> {
        val ops = mutableListOf<Operation>()
        forEachOperation(bytes, colorSpaces) { ops.add(it); true }
        return ops
    }

    /**
     * Hands each operation of [bytes] to [action] as soon as it is read, so a long stream costs
     * time and no list: the parse keeps one operator's operands at a time, as MuPDF's
     * `pdf_process_stream` does (#978). [parse] collects the same operations, with the same
     * recovery and the same [MAX_OPS_PER_STREAM]. The parse stops when [action] returns false,
     * so a cancelled render does not read the rest of the stream.
     */
    internal fun forEachOperation(bytes: ByteArray, colorSpaces: Map<String, KiteColorSpace>, action: (Operation) -> Boolean) {
        val reader = ByteReader(bytes)
        val lexer = Lexer(reader)
        val parser = Parser(lexer, keywordsAsNull = false)
        var count = 0
        val operandStack = ArrayDeque<PdfObject>()
        var overflowWarned = false

        while (true) {
            // Record where this iteration starts so a failure can guarantee progress.
            val loopStart = reader.pos()
            val tok = try {
                lexer.nextToken()
            } catch (_: Exception) {
                // Lexer choked on garbage (bad hex digit, stray '>', unterminated
                // string, …). Skip forward and retry. The lexer may have already
                // advanced; if it did not, force one byte of progress.
                skipToProgress(reader, loopStart)
                operandStack.clear()
                if (reader.isAtEnd()) break else continue
            }

            when (tok) {
                is Token.Keyword -> {
                    // Inline images need special handling. "BI ... ID ... EI" is a mini stream.
                    if (tok.value == "BI") {
                        try {
                            consumeInlineImage(reader, colorSpaces)
                            // Capture the whole "BI…EI" run verbatim so it survives a
                            // parse → edit → re-serialize round-trip.
                            if (!action(Operation("BI", emptyList(), bytes.copyOfRange(tok.offset, reader.pos())))) return
                            count++
                        } catch (_: Exception) {
                            // Malformed inline image: skip past it best-effort but keep
                            // the rest of the page.
                            skipToProgress(reader, loopStart)
                        }
                        operandStack.clear()
                    } else {
                        if (!action(Operation(tok.value, operandStack.toList()))) return
                        count++
                        operandStack.clear()
                    }
                    if (count >= MAX_OPS_PER_STREAM) return
                }
                Token.EndOfFile -> break
                else -> {
                    // The parser finishes the operand from this token, so no token is lexed twice.
                    try {
                        operandStack.addLast(parser.readOperand(tok))
                        if (operandStack.size > MAX_OPERANDS) {
                            operandStack.removeFirst()
                            if (!overflowWarned) {
                                overflowWarned = true
                                kiteWarn { "content: an operator has more than $MAX_OPERANDS operands; the oldest are dropped" }
                            }
                        }
                    } catch (_: Exception) {
                        // A malformed operand (e.g. "[ ...unterminated", bad number).
                        // Drop the operands accumulated for this operator and skip
                        // the bad token, then continue with the next operator.
                        operandStack.clear()
                        skipToProgress(reader, loopStart)
                    }
                }
            }

            // Absolute backstop against an infinite loop: if a whole iteration made
            // no forward progress for any reason, force one byte forward.
            if (reader.pos() == loopStart && !reader.isAtEnd()) {
                reader.readByte()
            }
        }
    }

    /**
     * Ensure the reader has advanced past [floor]. If it is still at or before
     * [floor], consume one byte so the outer loop cannot stall on a byte the
     * lexer/parser refuses to consume.
     */
    private fun skipToProgress(reader: ByteReader, floor: Int) {
        if (reader.pos() <= floor && !reader.isAtEnd()) {
            reader.seek(floor)
            reader.readByte()
        }
    }

    /* ─── Inline images (ISO 32000-1 §8.9.7) ──────────────────────────────── */

    private val eiMarker = byteArrayOf('E'.code.toByte(), 'I'.code.toByte())

    /**
     * Inline image: `BI <dict-entries> ID <raw-data> EI`.
     *
     * The reader currently sits just past "BI". We:
     *  1. Lex the dict entries with the real [Lexer] up to the `ID` operator, so
     *     an "ID" byte pair that appears *inside* a dict value (e.g. a hex string
     *     or a name) is never mistaken for the data marker (bug #3).
     *  2. Consume exactly one whitespace byte after `ID`.
     *  3. Terminate the data:
     *       - UNFILTERED images: compute the exact byte length from the geometry
     *         (/W, /H, /BPC, color-space component count) and consume that many
     *         bytes, then expect `EI` (no scanning through binary data).
     *       - Images with a /Length or /L, which PDF 2.0 asks for (ISO 32000-2,
     *         8.9.7, Table 91): the same, with that length.
     *       - Other images: scan for an `EI` that sits at a token boundary and has
     *         page content after it, see [scanForEi].
     */
    private fun consumeInlineImage(reader: ByteReader, colorSpaces: Map<String, KiteColorSpace>) {
        val dict = lexInlineImageDictUpToId(reader)

        // One whitespace byte separates ID from the binary payload (§8.9.7).
        val nb = reader.peek()
        if (nb == ' '.code || nb == '\r'.code || nb == '\n'.code || nb == '\t'.code ||
            nb == 0 || nb == 12
        ) {
            reader.readByte()
        }

        val dataStart = reader.pos()
        val len = unfilteredDataLength(dict, colorSpaces)?.toLong() ?: intOf(dict, "L", "Length")
        if (len != null && len in 0L..(reader.size - dataStart).toLong()) {
            reader.advance(len.toInt())
            if (expectEi(reader)) return
            // EI is not where the length puts it, so the length is wrong for
            // this file (a colour space count can be a guess). Scan from the
            // data start, not from the wrong end point (#254).
            reader.seek(dataStart)
        }
        // Filtered, or geometry unknown/out of range: fall back to a boundary-aware
        // EI scan.
        scanForEi(reader, dataStart)
    }

    /**
     * Lex the inline-image dictionary entries (which follow "BI") until the `ID`
     * operator keyword. Returns the parsed key→value map with keys kept exactly
     * as written (short forms like "W", "BPC", "F", "CS"). The reader is left
     * positioned immediately after the "ID" keyword.
     *
     * Lexing (rather than raw-scanning for the bytes "ID") means an "ID" that
     * occurs inside a value is not a false terminator.
     */
    private fun lexInlineImageDictUpToId(reader: ByteReader): PdfDictionary {
        val lexer = Lexer(reader)
        val parser = Parser(lexer, keywordsAsNull = false)
        val entries = LinkedHashMap<String, PdfObject>()
        while (true) {
            val keyTok = lexer.nextToken()
            when (keyTok) {
                Token.EndOfFile -> return PdfDictionary(entries)
                is Token.Keyword -> {
                    // The only keyword expected here is the "ID" data marker. Anything
                    // else is malformed; stop and let data handling take over.
                    return PdfDictionary(entries)
                }
                is Token.Name -> {
                    val value = parser.readObject()
                    entries[keyTok.value] = value
                }
                else -> {
                    // Unexpected token where a key was expected: malformed dict.
                    // Stop lexing; the reader sits just past this token.
                    return PdfDictionary(entries)
                }
            }
        }
    }

    /** Filter present (either /F or /Filter, direct name or non-empty array). */
    private fun isFiltered(dict: PdfDictionary): Boolean {
        val f = dict.map["F"] ?: dict.map["Filter"] ?: return false
        return when (f) {
            is PdfName -> f.value.isNotEmpty()
            is PdfArray -> f.items.isNotEmpty()
            else -> false
        }
    }

    /**
     * Exact byte length of an UNFILTERED inline-image sample stream:
     * ceil(W * bpc * components / 8) * H. Returns null if geometry is missing.
     */
    internal fun unfilteredDataLength(dict: PdfDictionary, colorSpaces: Map<String, KiteColorSpace>): Int? {
        if (isFiltered(dict)) return null
        val w = intOf(dict, "W", "Width") ?: return null
        val h = intOf(dict, "H", "Height") ?: return null
        if (w <= 0 || h <= 0) return null

        val imageMask = boolOf(dict, "IM", "ImageMask") == true
        val bpc = if (imageMask) 1L else (intOf(dict, "BPC", "BitsPerComponent") ?: return null)
        val components = if (imageMask) 1 else colorComponents(dict, colorSpaces) ?: return null
        if (bpc !in 1L..16L) return null

        if (w > Long.MAX_VALUE / bpc) return null
        val samplesPerRow = w * bpc
        if (samplesPerRow > Long.MAX_VALUE / components) return null
        val bitsPerRow = samplesPerRow * components
        if (bitsPerRow > Long.MAX_VALUE - 7L) return null
        val bytesPerRow = (bitsPerRow + 7) / 8
        if (bytesPerRow > Int.MAX_VALUE.toLong() || h > Int.MAX_VALUE / bytesPerRow) return null
        val total = bytesPerRow * h
        return total.toInt()
    }

    /** Number of color components implied by the inline-image color space. */
    private fun colorComponents(dict: PdfDictionary, colorSpaces: Map<String, KiteColorSpace>): Int? {
        val cs = (dict.map["CS"] ?: dict.map["ColorSpace"])
        // An Indexed space may stand here as an array (ISO 32000-1, 8.9.7, Table 94), such as
        // [/I /RGB 255 <...>], and each of its samples is one index (8.6.6.3, #1078).
        if (cs is PdfArray) return if ((cs.getOrNull(0) as? PdfName)?.value in INDEXED_NAMES) 1 else null
        val name = (cs as? PdfName)?.value ?: return null
        return when (name) {
            "G", "DeviceGray", "I", "Indexed" -> 1
            "RGB", "DeviceRGB" -> 3
            "CMYK", "DeviceCMYK" -> 4
            else -> colorSpaces[name]?.componentCount?.takeIf { it > 0 }
        }
    }

    private fun intOf(dict: PdfDictionary, vararg keys: String): Long? {
        for (k in keys) {
            dict.getInt(k)?.let { return it }
        }
        return null
    }

    private fun boolOf(dict: PdfDictionary, vararg keys: String): Boolean? {
        for (k in keys) {
            val v = dict.map[k]
            if (v is PdfBoolean) return v.value
        }
        return null
    }

    /**
     * After the exact data length, consume the `EI` marker and return true.
     * Returns false, with the reader moved, when `EI` is not there.
     */
    private fun expectEi(reader: ByteReader): Boolean {
        // Skip a single optional whitespace byte between data and EI.
        val nb = reader.peek()
        if (nb == ' '.code || nb == '\r'.code || nb == '\n'.code || nb == '\t'.code ||
            nb == 0 || nb == 12
        ) {
            reader.readByte()
        }
        if (!reader.matches(eiMarker, reader.pos())) return false
        reader.advance(2)
        return true
    }

    /**
     * Boundary-aware `EI` scan for filtered (or geometry-unknown) inline images.
     *
     * An `EI` is accepted only when it looks like the operator and not a stray
     * byte pair inside the payload:
     *   - it is at the start of the data OR preceded by a whitespace byte, AND
     *   - it is followed by whitespace, EOF, or a delimiter, AND
     *   - page content follows it, see [contentFollows]: compressed data can hold
     *     a space, `EI` and a space by chance, and the image and the rest of its
     *     data then ran as page operators (#1078).
     * The whitespace-before requirement is relaxed to "start of data" so a
     * payload ending flush against `EI` (…dataEI) is matched (bug #2).
     *
     * If content follows none before the `BI` of the next image or the end, the first at a boundary
     * ends the image: a page may go on with an operator that this parser does not know, and the
     * next image and all between would be lost with it. The `BI` also keeps the scans of a page with
     * many such images linear.
     * If no boundary-valid `EI` exists, fall back to the first raw `EI` so the
     * scan cannot run to EOF and swallow the remainder of the page. If there is
     * none at all, position at EOF.
     */
    private fun scanForEi(reader: ByteReader, dataStart: Int) {
        val bytes = reader.bytes
        var i = dataStart
        var firstRaw = -1
        var firstAtBoundary = -1
        while (i <= bytes.size - 2) {
            if (bytes[i + 1] == 'I'.code.toByte() && (bytes[i] == 'E'.code.toByte() || bytes[i] == 'B'.code.toByte())) {
                val prevOk = i == dataStart ||
                    Lexer.isWhitespace(bytes[i - 1].toInt() and 0xFF)
                val after = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
                val nextOk = after == -1 ||
                    Lexer.isWhitespace(after) ||
                    Lexer.isDelimiter(after)
                if (bytes[i] == 'B'.code.toByte()) {
                    if (prevOk && nextOk && firstRaw >= 0) break
                    i++
                    continue
                }
                if (firstRaw < 0) firstRaw = i
                if (prevOk && nextOk) {
                    if (contentFollows(bytes, i + 2)) {
                        reader.seek(i + 2)
                        return
                    }
                    if (firstAtBoundary < 0) firstAtBoundary = i
                }
            }
            i++
        }
        reader.seek(if (firstAtBoundary >= 0) firstAtBoundary + 2 else if (firstRaw >= 0) firstRaw + 2 else bytes.size)
    }

    /**
     * Whether the bytes from [at] read as page content: no control byte but white space (a NUL is one,
     * ISO 32000-1, 7.2.2, Table 1) and no byte past ASCII among the first few outside a string, and
     * the first keyword is an operator of Annex A.
     */
    private fun contentFollows(bytes: ByteArray, at: Int): Boolean {
        for (i in at until minOf(at + PROBED_BYTES, bytes.size)) {
            val b = bytes[i].toInt() and 0xFF
            if (b == '('.code) break // a string holds any byte
            if (b !in 0x20..0x7E && !Lexer.isWhitespace(b)) return false
        }
        // A bounded copy, so a string that never ends costs a few bytes for each EI and not the rest of the page.
        val end = minOf(at + PROBED_TOKENS_BYTES, bytes.size)
        val lexer = Lexer(ByteReader(bytes.copyOfRange(at, end)))
        while (true) {
            val token = try {
                lexer.nextToken()
            } catch (_: PdfFormatException) {
                // A token that the copy cuts off says nothing against the content.
                return end < bytes.size
            }
            when (token) {
                Token.EndOfFile -> return true
                is Token.Keyword -> if (token.value !in OPERAND_KEYWORDS) {
                    return token.value in OPERATORS || (end < bytes.size && at + token.offset + token.value.length >= end)
                }
                else -> Unit
            }
        }
    }

    private const val PROBED_BYTES = 12
    private const val PROBED_TOKENS_BYTES = 256

    private val INDEXED_NAMES = setOf("I", "Indexed")

    private val OPERAND_KEYWORDS = setOf("true", "false", "null")

    /** The operators of a content stream (ISO 32000-1, Annex A), without `ID` and `EI`, which only an inline image has. */
    private val OPERATORS = (
        "b B b* B* BDC BI BMC BT BX c cm CS cs d d0 d1 Do DP EMC ET EX f F f* G g gs h i j J K k l m M MP n q Q re RG rg ri " +
            "s S SC sc SCN scn sh T* Tc Td TD Tf Tj TJ TL Tm Tr Ts Tw Tz v w W W* y ' \""
        ).split(' ').toSet()
}
