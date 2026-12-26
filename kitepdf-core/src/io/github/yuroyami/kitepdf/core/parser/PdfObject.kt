package io.github.yuroyami.kitepdf.core.parser

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.render.IccProfile

/**
 * Sealed hierarchy of PDF value types (ISO 32000-1 §7.3).
 *
 * Numbers split into Int/Real because both syntax and downstream usage care.
 * Strings keep raw bytes. PDF strings are NOT Kotlin Strings; they're byte
 * sequences interpreted via a font's encoding, so the user (or a text
 * extractor) decides how to decode them.
 */
public sealed class PdfObject {

    /** Resolve indirect refs against [refs]; non-refs return themselves. */
    public open fun resolve(refs: IndirectResolver): PdfObject = this

    /**
     * The value where the standard asks for an integer: a [PdfInt], or a [PdfReal] with no fraction,
     * such as `90.0`. ISO 32000-1, 7.3.3 lets a writer put an integer where a real is expected and
     * not the other way round, but the value is clear, and MuPDF and PDFium read it so (#1154). Null
     * for any other object, and for a real that has a fraction, is not finite or does not fit a Long.
     */
    public fun asLongOrNull(): Long? = when (this) {
        is PdfInt -> value
        is PdfReal -> if (value >= -TWO_TO_63 && value < TWO_TO_63) value.toLong().takeIf { it.toDouble() == value } else null
        else -> null
    }
}

/** U+001B, which starts and ends a language code in a text string. */
private const val ESCAPE = '\u001B'

/** 2 to the power of 63, the first whole number past the range of a Long. */
private const val TWO_TO_63 = 9.223372036854775808E18

public object PdfNull : PdfObject() {
    override fun toString(): String = "null"
}

public data class PdfBoolean(val value: Boolean) : PdfObject() {
    override fun toString(): String = value.toString()
}

public data class PdfInt(val value: Long) : PdfObject() {
    override fun toString(): String = value.toString()
}

public data class PdfReal(val value: Double) : PdfObject() {
    override fun toString(): String = value.toString()
}

/**
 * A byte-level PDF string. [bytes] is the raw payload AFTER PDF escape
 * processing (so backslash escapes inside literal strings are already
 * resolved, and hex strings are already decoded to bytes).
 *
 * Whether these bytes are ASCII, UTF-16BE, PDFDocEncoding, or a font-specific
 * encoding is determined by context. asAsciiOrNull() is a convenience for the
 * common case of trailer strings, names of fonts, etc.
 */
public data class PdfString(val bytes: ByteArray) : PdfObject() {

    public fun asAsciiOrNull(): String? {
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val i = b.toInt() and 0xFF
            if (i > 127) return null
            sb.append(i.toChar())
        }
        return sb.toString()
    }

    /**
     * This string as text. The first bytes name the encoding (ISO 32000-2, 7.9.2.2):
     *
     * - `FE FF`: UTF-16BE.
     * - `EF BB BF`: UTF-8.
     * - `FF FE`: UTF-16LE. The standard does not name it, but writers use it and every reader knows it.
     * - Anything else: PDFDocEncoding (Annex D.3).
     *
     * A language code between two U+001B in a Unicode string is not text, so it is left out.
     */
    public fun asText(): String {
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return withoutLanguageCodes(utf16(high = 0, low = 1))
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return withoutLanguageCodes(utf16(high = 1, low = 0))
        }
        // ISO 32000-2, 7.9.2.2.1: EF BB BF starts a UTF-8 text string, and a string with no byte
        // order mark is PDFDocEncoding (Annex D.3), not Latin-1 (#690).
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return withoutLanguageCodes(bytes.decodeToString(3, bytes.size))
        }
        val table = io.github.yuroyami.kitepdf.core.font.Encodings.pdfDocToUnicode
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            val cp = table.getOrElse(code) { 0 }
            sb.append(if (cp != 0) cp.toChar() else code.toChar())
        }
        return sb.toString()
    }

    /** The UTF-16 units after the byte order mark; [high] and [low] are the places of the two bytes in a unit. */
    private fun utf16(high: Int, low: Int): String {
        val units = CharArray(bytes.size / 2 - 1) { i ->
            val at = 2 + 2 * i
            (((bytes[at + high].toInt() and 0xFF) shl 8) or (bytes[at + low].toInt() and 0xFF)).toChar()
        }
        return units.concatToString()
    }

    /**
     * [text] without its language codes: U+001B, a language of ISO 639 with a country of ISO 3166, U+001B
     * (ISO 32000-1, 7.9.2.2). An escape that starts no such code goes alone, so the text after it stays.
     */
    private fun withoutLanguageCodes(text: String): String {
        if (ESCAPE !in text) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c != ESCAPE) {
                sb.append(c)
                continue
            }
            var end = i
            while (end < text.length && (text[end] in 'a'..'z' || text[end] in 'A'..'Z' || text[end] in '0'..'9' || text[end] == '-' || text[end] == '_')) end++
            if (end > i && end < text.length && text[end] == ESCAPE) i = end + 1
        }
        return sb.toString()
    }

    override fun equals(other: Any?): Boolean =
        other is PdfString && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = "(${asAsciiOrNull() ?: "<${bytes.size} bytes>"})"
}

/**
 * PDF Name (always starts with "/"). Stored without the leading slash.
 *
 * A name is bytes (ISO 32000-1, 7.3.5), and a parsed name holds one character per byte, U+0000
 * to U+00FF. The writer gives such a name back byte for byte; a name built with a character above
 * U+00FF is written as its UTF-8 bytes, the form the standard asks for a name that stands for text.
 */
public data class PdfName(val value: String) : PdfObject() {
    override fun toString(): String = "/$value"
}

public data class PdfArray(val items: List<PdfObject>) : PdfObject(), List<PdfObject> by items {
    override fun toString(): String = items.joinToString(prefix = "[", postfix = "]", separator = " ")
}

public data class PdfDictionary(val map: Map<String, PdfObject>) : PdfObject(), Map<String, PdfObject> by map {

    public fun getName(key: String): String? = (map[key] as? PdfName)?.value
    /** The integer at [key], as [asLongOrNull] reads it: a real with no fraction, such as `90.0`, counts (#1154). */
    public fun getInt(key: String): Long? = map[key]?.asLongOrNull()
    public fun getReal(key: String): Double? = when (val v = map[key]) {
        is PdfReal -> v.value
        is PdfInt -> v.value.toDouble()
        else -> null
    }
    public fun getDict(key: String, refs: IndirectResolver? = null): PdfDictionary? {
        val raw = map[key] ?: return null
        val resolved = refs?.let { raw.resolve(it) } ?: raw
        return resolved as? PdfDictionary
    }
    public fun getArray(key: String, refs: IndirectResolver? = null): PdfArray? {
        val raw = map[key] ?: return null
        val resolved = refs?.let { raw.resolve(it) } ?: raw
        return resolved as? PdfArray
    }
    public fun getRef(key: String): PdfReference? = map[key] as? PdfReference

    override fun toString(): String = map.entries.joinToString(
        prefix = "<<", postfix = ">>", separator = " ",
    ) { (k, v) -> "/$k $v" }
}

/**
 * A stream object: a dictionary describing the stream + the raw (still-encoded)
 * bytes. Decoding is deferred until someone calls a filter on it.
 *
 * A stream of a document opened from a `KiteByteSource` holds no copy of its bytes: it reads
 * them from the source each time [rawBytes] is read, so a file with large streams that no page
 * draws does not hold them (ISO 32000-1, 7.3.8.1 places the body at an offset of its own). Read
 * [rawBytes] once into a local where it is needed twice.
 */
public class PdfStream private constructor(
    public val dict: PdfDictionary,
    private val stored: ByteArray?,
    private val body: (() -> ByteArray)?,
    private val pieces: (() -> KiteByteSource)?,
) : PdfObject() {

    public constructor(dict: PdfDictionary, rawBytes: ByteArray) : this(dict, rawBytes, null, null)

    /**
     * A stream whose raw bytes [body] reads when asked, each time, such as from the file that
     * holds it. [body] throws as a damaged stream does, so a decode of it fails as one would.
     */
    public constructor(dict: PdfDictionary, body: () -> ByteArray) : this(dict, null, body, null)

    /**
     * A stream whose raw bytes [body] reads whole, and [pieces] a piece at a time, each time one asks. Both give the
     * same bytes. A stream of any size then goes from the file that holds it to another without an array of its size (#1440).
     */
    @KiteRawApi
    public constructor(dict: PdfDictionary, body: () -> ByteArray, pieces: () -> KiteByteSource) : this(dict, null, body, pieces)

    /** The raw, still-encoded bytes. A stream that reads them on demand reads them again on each call. */
    public val rawBytes: ByteArray get() = stored ?: body!!.invoke()

    /**
     * [rawBytes] for a caller that reads them a piece at a time, which for a stream of a file on disk needs no array
     * of their size. Each call gives a new source, for one reader that reads it from the start to the end.
     */
    @KiteRawApi
    public fun rawSource(): KiteByteSource = pieces?.invoke() ?: ByteArraySource(rawBytes)

    /** This stream with [dict] for its dictionary, and the same raw bytes, which it does not read. */
    @KiteRawApi
    public fun withDictionary(dict: PdfDictionary): PdfStream = PdfStream(dict, stored, body, pieces)

    public operator fun component1(): PdfDictionary = dict

    public operator fun component2(): ByteArray = rawBytes

    public fun copy(dict: PdfDictionary = this.dict, rawBytes: ByteArray = this.rawBytes): PdfStream = PdfStream(dict, rawBytes)

    override fun equals(other: Any?): Boolean =
        other === this || other is PdfStream && dict == other.dict && rawBytes.contentEquals(other.rawBytes)

    override fun hashCode(): Int = 31 * dict.hashCode() + rawBytes.contentHashCode()

    override fun toString(): String =
        if (stored != null) "stream(${stored.size} bytes, dict=$dict)" else "stream(on demand, dict=$dict)"
}

private class ByteArraySource(private val bytes: ByteArray) : KiteByteSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= bytes.size) return -1
        val n = minOf(length.toLong(), bytes.size - position).toInt()
        bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
        return n
    }
}

/** "N G R": an indirect object reference. Use [resolve] with the document's resolver. */
public data class PdfReference(val objectNumber: Long, val generation: Int) : PdfObject() {

    /**
     * The object, or [PdfNull] when the file has none by that number: ISO 32000-1, 7.3.10
     * reads a reference to a missing object as null, so one missing entry is skipped and
     * the page around it still draws (#581).
     */
    override fun resolve(refs: IndirectResolver): PdfObject = refs.resolve(this) ?: PdfNull

    override fun toString(): String = "$objectNumber $generation R"
}

/**
 * Functional interface implemented by the document's xref-driven object cache. Resolving an
 * object through it is raw object-model access, so it takes the [KiteRawApi] opt-in, as
 * `PdfDocument.resolve` does (#712).
 */
public fun interface IndirectResolver {
    @KiteRawApi
    public fun resolve(ref: PdfReference): PdfObject?

    /**
     * The ICC profile that the stream [ref] names holds (ISO 32000-1, 8.6.5.5), or null when it
     * cannot be read. [read] reads it. A document reads each profile once and answers from what it
     * kept, since a press file names one large profile in each of its forms (#1051). This default
     * keeps nothing and reads each time.
     */
    public fun iccProfile(ref: PdfReference, read: () -> IccProfile?): IccProfile? = read()
}
