package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.parser.Lexer
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString

/**
 * Serializes the [PdfObject] model back to spec-compliant PDF syntax
 * (ISO 32000-1 §7.3), the inverse of [io.github.yuroyami.kitepdf.parser.Parser].
 *
 * The output is designed to round-trip exactly through KitePDF's own
 * [Lexer]/[io.github.yuroyami.kitepdf.parser.Parser] and to be accepted by other
 * conformant readers (verified against MuPDF's `mutool`). Two non-obvious
 * constraints drive the formatting choices here:
 *
 *  - **Reals never use exponent notation.** Kotlin's `Double.toString()`
 *    happily emits `1.0E-5`, but PDF reals are digits-and-one-dot only
 *    (§7.3.3) and our lexer rejects the `E`. See [formatReal].
 *  - **Strings and names are escaped losslessly.** A literal string is only
 *    used when every byte is printable ASCII; otherwise we emit a hex string,
 *    so control bytes (and UTF-16BE text) survive without the lexer's
 *    CR→LF normalization corrupting them.
 *
 * Streams are written with a `/Length` that always matches the raw byte count,
 * overriding any stale or indirect `/Length` in the source dictionary.
 */
public object PdfObjectWriter {

    /** Serialize a single object to a fresh byte array. */
    public fun toBytes(obj: PdfObject): ByteArray =
        ByteArrayBuilder().also { writeObject(obj, it) }.toByteArray()

    /** Serialize [obj] into [out], with no surrounding whitespace. */
    public fun writeObject(obj: PdfObject, out: ByteArrayBuilder) {
        when (obj) {
            PdfNull -> out.ascii("null")
            is PdfBoolean -> out.ascii(if (obj.value) "true" else "false")
            is PdfInt -> out.appendLong(obj.value)
            is PdfReal -> out.ascii(formatReal(obj.value))
            is PdfString -> writeString(obj.bytes, out)
            is PdfName -> writeName(obj.value, out)
            is PdfArray -> writeArray(obj, out)
            is PdfDictionary -> writeDictionary(obj, out)
            is PdfStream -> writeStream(obj, out)
            is PdfReference -> {
                out.appendLong(obj.objectNumber); out.byte(' '.code)
                out.appendLong(obj.generation.toLong()); out.ascii(" R")
            }
        }
    }

    /* ─── Reals (§7.3.3) ─────────────────────────────────────────────────── */

    /**
     * Format a double as a PDF real: a sign, digits, an optional dot, and more
     * digits, **never** an exponent. The digits read back as the same value, so
     * a number that an edit does not change stays as it was, a matrix factor
     * like 0.0000123456 too (#1106). NaN/Infinity are not representable in PDF,
     * so they degrade to "0".
     */
    public fun formatReal(d: Double): String {
        if (d.isNaN() || d.isInfinite() || d == 0.0) return "0"
        // The shortest digits, which each platform writes in its own form: 1.0E-7, 1e-7 or 100000.0.
        val text = d.toString()
        val sign = if (d < 0.0) "-" else ""
        val at = text.indexOfFirst { it == 'e' || it == 'E' }
        val mantissa = (if (at < 0) text else text.substring(0, at)).trimStart('-', '+')
        val exponent = if (at < 0) 0 else text.substring(at + 1).trimStart('+').toInt()
        val whole = mantissa.substringBefore('.')
        val digits = whole + mantissa.substringAfter('.', "")
        val point = whole.length + exponent
        val integer = (if (point <= 0) "" else digits.take(point).padEnd(point, '0')).trimStart('0')
        val fraction = (if (point <= 0) "0".repeat(-point) + digits else digits.drop(point)).trimEnd('0')
        // A reader takes digits with no point as an integer, which ends at 2^63.
        val tail = if (fraction.isNotEmpty()) ".$fraction" else if (integer.length > 18) ".0" else ""
        return sign + integer.ifEmpty { "0" } + tail
    }

    /**
     * [formatReal] for a number that KitePDF computed or that an app gives to draw with: six decimals, so
     * 100 / 3 takes no 16 digits, and nine significant digits below 0.1, where a factor of a matrix needs them.
     * What is smaller than 1e-12, as the cosine of a right angle is, is the error of a computation and goes out as 0.
     */
    internal fun formatComputed(d: Double): String {
        if (d.isNaN() || d.isInfinite() || kotlin.math.abs(d) < 1e-12) return "0"
        val neg = d < 0.0
        val v = if (neg) -d else d
        val sign = if (neg) "-" else ""
        if (v >= 1e12) return formatReal(d)
        if (v < 0.1) {
            var scale = 1e9
            while (v * scale < 1e8) scale *= 10
            return formatReal(kotlin.math.round(d * scale) / scale)
        }

        val scale = 1_000_000L
        val scaled = (v * scale + 0.5).toLong()
        val intPart = scaled / scale
        val fracPart = scaled % scale
        if (fracPart == 0L) return sign + intPart.toString()
        val frac = fracPart.toString().padStart(6, '0').trimEnd('0')
        return "$sign$intPart.$frac"
    }

    /* ─── Strings (§7.3.4) ───────────────────────────────────────────────── */

    private fun writeString(bytes: ByteArray, out: ByteArrayBuilder) {
        val literalSafe = bytes.all { (it.toInt() and 0xFF) in 0x20..0x7E }
        if (literalSafe) writeLiteralString(bytes, out) else writeHexString(bytes, out)
    }

    private fun writeLiteralString(bytes: ByteArray, out: ByteArrayBuilder) {
        out.byte('('.code)
        for (b in bytes) {
            when (val i = b.toInt() and 0xFF) {
                '('.code -> { out.byte('\\'.code); out.byte('('.code) }
                ')'.code -> { out.byte('\\'.code); out.byte(')'.code) }
                '\\'.code -> { out.byte('\\'.code); out.byte('\\'.code) }
                else -> out.byte(i)
            }
        }
        out.byte(')'.code)
    }

    private fun writeHexString(bytes: ByteArray, out: ByteArrayBuilder) {
        out.byte('<'.code)
        for (b in bytes) appendHex2(b.toInt() and 0xFF, out)
        out.byte('>'.code)
    }

    /* ─── Names (§7.3.5) ─────────────────────────────────────────────────── */

    /**
     * A name is a sequence of bytes (ISO 32000-1, 7.3.5). One of characters up to U+00FF, as the
     * lexer reads every name, is written a byte for each character, so a parsed name comes back
     * as it was. One with a character above U+00FF is text, and is written as its UTF-8 bytes,
     * where keeping each character's low byte changed the name (#742).
     */
    private fun writeName(value: String, out: ByteArrayBuilder) {
        out.byte('/'.code)
        val bytes = if (value.any { it.code > 0xFF }) value.encodeToByteArray() else null
        val count = bytes?.size ?: value.length
        for (i in 0 until count) {
            val c = if (bytes != null) bytes[i].toInt() and 0xFF else value[i].code
            if (c in 0x21..0x7E && !Lexer.isDelimiter(c) && c != '#'.code) {
                out.byte(c)
            } else {
                out.byte('#'.code)
                appendHex2(c, out)
            }
        }
    }

    /* ─── Composites ─────────────────────────────────────────────────────── */

    private fun writeArray(arr: PdfArray, out: ByteArrayBuilder) {
        out.byte('['.code)
        for ((i, item) in arr.items.withIndex()) {
            if (i != 0) out.byte(' '.code)
            writeObject(item, out)
        }
        out.byte(']'.code)
    }

    private fun writeDictionary(dict: PdfDictionary, out: ByteArrayBuilder) {
        out.ascii("<<")
        for ((k, v) in dict.map) {
            out.byte(' '.code)
            writeName(k, out)
            out.byte(' '.code)
            writeObject(v, out)
        }
        out.ascii(" >>")
    }

    private fun writeStream(stream: PdfStream, out: ByteArrayBuilder) {
        val bytes = stream.rawBytes
        writeStreamStart(stream.dict, bytes.size.toLong(), out)
        out.append(bytes)
        out.ascii("\nendstream")
    }

    /** The dictionary of a stream of [length] bytes, up to the first of them. */
    internal fun writeStreamStart(dict: PdfDictionary, length: Long, out: ByteArrayBuilder) {
        // /Length must reflect the actual payload; overwrite whatever was there
        // (including an indirect reference, which would dangle once relocated).
        // Written inline (no map clone / PdfInt / PdfDictionary wrapper) while
        // emitting byte-identical output (Length keeps its original slot if present).
        out.ascii("<<")
        var wroteLength = false
        for ((k, v) in dict.map) {
            out.byte(' '.code)
            writeName(k, out)
            out.byte(' '.code)
            if (k == "Length") {
                out.appendLong(length); wroteLength = true
            } else {
                writeObject(v, out)
            }
        }
        if (!wroteLength) {
            out.byte(' '.code); writeName("Length", out); out.byte(' '.code)
            out.appendLong(length)
        }
        out.ascii(" >>")
        out.ascii("\nstream\n")
    }

    /* ─── Low-level helpers ──────────────────────────────────────────────── */

    private const val HEX = "0123456789ABCDEF"

    private fun appendHex2(byteValue: Int, out: ByteArrayBuilder) {
        out.byte(HEX[(byteValue shr 4) and 0xF].code)
        out.byte(HEX[byteValue and 0xF].code)
    }

    // All callers pass pure-ASCII tokens (keywords, numbers, punctuation), so
    // write char low-bytes directly instead of allocating a ByteArray per token.
    private fun ByteArrayBuilder.ascii(s: String) = appendAscii(s)
    private fun ByteArrayBuilder.byte(i: Int) = append((i and 0xFF).toByte())
}
