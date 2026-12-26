package io.github.yuroyami.kitepdf.core.text

import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * Turns bytes into text when nobody can be trusted about the encoding.
 *
 * EPUB says UTF-8 or UTF-16 and nothing else. Real books ship Windows-1252
 * anyway, sometimes while declaring UTF-8, which is why the declaration is
 * treated as a hint rather than an answer.
 *
 * The order of evidence, strongest first:
 *
 * 1. A byte order mark.
 * 2. UTF-16 without one, spotted by the NUL pattern of an ASCII opener.
 * 3. A declaration in the bytes: `<?xml encoding=...?>`, `<meta charset>`,
 *    or the legacy `<meta http-equiv="Content-Type">`.
 * 4. The caller's [hint], e.g. an HTTP `Content-Type`.
 * 5. UTF-8 when most of the bytes above 0x7F form UTF-8 sequences, with U+FFFD for each one that
 *    does not, so one damaged byte costs one character. Anything else is decoded as Windows-1252,
 *    which never fails and covers the Western-European mojibake case.
 *
 * A declared legacy single-byte encoding of the WHATWG Encoding Standard, such as windows-1251,
 * KOI8-R or ISO-8859-15, decodes with its own table, as a browser reads the same file. A declared
 * multi-byte one falls to step 5. So does a declaration of UTF-16, because it was read as single
 * bytes, which UTF-16 text is not (HTML, 13.2.3.2); a [hint] of UTF-16 holds unless the bytes are UTF-8.
 *
 * ```kotlin
 * val html = TextEncoding.decode(zip.read("chapter1.xhtml")!!)
 * ```
 */
public object TextEncoding {

    /** Canonical name of the encoding [decode] would use: see the class doc. */
    public fun sniff(bytes: ByteArray, hint: String? = null): String {
        bomOf(bytes)?.let { return it }
        utf16WithoutBom(bytes)?.let { return it }
        val inside = declaredName(bytes)
        return when (val declared = canonical(inside ?: hint)) {
            CP1252, ISO_8859_15 -> declared
            UTF_16LE, UTF_16BE -> when {
                // A byte of a UTF-16 letter, such as the 04 of Cyrillic, is no character of a text on its own.
                inside == null && bytes.any { it in 0..8 || it in 14..31 } -> declared
                readsAsUtf8(bytes) -> UTF_8
                else -> if (inside == null) declared else CP1252
            }
            else -> if (declared != null && SingleByteEncodings.high(declared) != null) declared
                else if (readsAsUtf8(bytes)) UTF_8 else CP1252
        }
    }

    /** Decode [bytes], guessing the encoding. Never throws; never returns null. */
    public fun decode(bytes: ByteArray, hint: String? = null): String {
        if (bytes.isEmpty()) return ""
        val bom = bomOf(bytes)
        return when (val enc = sniff(bytes, hint)) {
            UTF_16LE -> decodeUtf16(bytes, if (bom != null) 2 else 0, littleEndian = true)
            UTF_16BE -> decodeUtf16(bytes, if (bom != null) 2 else 0, littleEndian = false)
            CP1252 -> decode1252(bytes)
            ISO_8859_15 -> decodeLatin9(bytes)
            UTF_8 -> bytes.decodeToString(if (bom != null) 3 else 0, bytes.size)
            else -> SingleByteEncodings.high(enc)?.let { decodeSingleByte(bytes, it) } ?: bytes.decodeToString(if (enc == UTF_8 && bom != null) 3 else 0, bytes.size)
        }
    }

    /**
     * The text of [bytes] for a file that is about to be written again, or null when they are in an
     * encoding that this library cannot read, which [encodingOf] names. A guess that is good enough
     * to show a page would be saved for good here, so the evidence weighs otherwise than in [decode]:
     *
     * 1. A byte order mark, and UTF-16 without one.
     * 2. The XML declaration, when it names a single-byte encoding.
     * 3. Valid UTF-8, whatever a `meta` says. XML pays no attention to that element.
     * 4. A `meta` that names a single-byte encoding.
     *
     * Bytes that none of these fits are read run by run: a run that is UTF-8 as UTF-8, any other as
     * Windows-1252. So one bad byte does not change how the rest of the file reads.
     */
    @KiteRawApi
    public fun decodeForEdit(bytes: ByteArray): String? = decodeCertain(bytes)
        ?: if (isUnreadable(bytes)) null else RawText.readable(RawText.of(bytes, if (bomOf(bytes) == UTF_8) 3 else 0))

    /** The name that [bytes] give their encoding in an XML declaration or a `meta`, as written but in lower case, or null. */
    @KiteRawApi
    public fun encodingOf(bytes: ByteArray): String? = declaredName(bytes)

    /** The text of [bytes] when their encoding is beyond doubt, by the order of [decodeForEdit], or null. */
    internal fun decodeCertain(bytes: ByteArray): String? {
        bomOf(bytes)?.let { bom -> return if (bom == UTF_8 && !isValidUtf8(bytes)) null else decode(bytes) }
        if (utf16WithoutBom(bytes) != null) return decode(bytes)
        if (isShifted(bytes)) return null
        val head = headOf(bytes)
        val declared = xmlDeclEncoding(head)
        if (!declared.isNullOrBlank()) {
            val name = canonical(declared)
            if (name == null) return if (bytes.all { it >= 0 }) bytes.decodeToString() else null
            decodeAs(bytes, name)?.let { return it }
        }
        if (isValidUtf8(bytes)) return bytes.decodeToString()
        val meta = canonical(metaCharset(head)) ?: return null
        // Text of a single-byte encoding hardly ever looks like UTF-8. Where most of it does, the meta is stale and a few bytes are bad.
        return if (looksLikeUtf8(bytes)) null else decodeAs(bytes, meta)
    }

    /** Whether [bytes] name an encoding that has no table here, and do not read as anything else. */
    private fun isUnreadable(bytes: ByteArray): Boolean {
        if (isShifted(bytes)) return true
        val head = headOf(bytes)
        val name = xmlDeclEncoding(head) ?: metaCharset(head)
        return !name.isNullOrBlank() && canonical(name) == null
    }

    /** Whether [b] is in an encoding of seven bits that switches its alphabet on the way, so that it looks like ASCII. */
    private fun isShifted(b: ByteArray): Boolean {
        val name = declaredName(b)?.trim() ?: return false
        return name.startsWith("iso-2022") || name.startsWith("csiso2022") || name.startsWith("hz") || name.startsWith("utf-7")
    }

    private fun decodeAs(bytes: ByteArray, name: String): String? = when (name) {
        CP1252 -> decode1252(bytes)
        ISO_8859_15 -> decodeLatin9(bytes)
        else -> SingleByteEncodings.high(name)?.let { decodeSingleByte(bytes, it) }
    }

    /** Whether more of the characters above ASCII in [b] are UTF-8 than are not. */
    private fun looksLikeUtf8(b: ByteArray): Boolean {
        var good = 0
        var bad = 0
        var i = 0
        while (i < b.size) {
            if (b[i] >= 0) { i++; continue }
            val length = utf8Length(b, i)
            if (length > 0) { good++; i += length } else { bad++; i++ }
        }
        return good > bad
    }

    /* ─── Evidence ───────────────────────────────────────────────────────── */

    private fun bomOf(b: ByteArray): String? = when {
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> UTF_8
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> UTF_16LE
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> UTF_16BE
        else -> null
    }

    /**
     * ASCII text stored as UTF-16 is half NUL bytes, all on one side of each
     * pair. That pattern cannot occur in UTF-8 text, which carries no NULs.
     */
    private fun utf16WithoutBom(b: ByteArray): String? {
        val n = minOf(b.size, 64)
        if (n < 4) return null
        var evenZeros = 0
        var oddZeros = 0
        for (i in 0 until n) if (b[i].toInt() == 0) { if (i % 2 == 0) evenZeros++ else oddZeros++ }
        val zeros = evenZeros + oddZeros
        if (zeros * 100 < n * 30) return null
        return if (oddZeros > evenZeros) UTF_16LE else UTF_16BE
    }

    /** The encoding the document names about itself, from its first kilobyte. */
    private fun declaredName(b: ByteArray): String? {
        val head = headOf(b)
        xmlDeclEncoding(head)?.let { return it }
        metaCharset(head)?.let { return it }
        return null
    }

    private fun headOf(b: ByteArray): String = buildString(minOf(b.size, HEAD)) {
        for (i in 0 until minOf(b.size, HEAD)) {
            val c = b[i].toInt() and 0xFF
            append(if (c == 0) ' ' else c.toChar())   // NUL-strip so UTF-16 still reads
        }
    }.lowercase()

    private fun xmlDeclEncoding(head: String): String? {
        val start = head.indexOf("<?xml")
        if (start < 0) return null
        val end = head.indexOf("?>", start).let { if (it < 0) head.length else it }
        return attributeValue(head.substring(start, end), "encoding")
    }

    private fun metaCharset(head: String): String? {
        var at = head.indexOf("<meta")
        while (at >= 0) {
            val end = head.indexOf('>', at).let { if (it < 0) head.length else it }
            val tag = head.substring(at, end)
            attributeValue(tag, "charset")?.let { return it }
            if ("http-equiv" in tag) {
                val content = attributeValue(tag, "content")
                val cs = content?.substringAfter("charset=", "")?.trim()
                if (!cs.isNullOrEmpty()) return cs.trim(';', '"', '\'', ' ')
            }
            at = head.indexOf("<meta", at + 5)
        }
        return null
    }

    /** `name=value`, quoted or bare, out of one already-lowercased tag. */
    private fun attributeValue(tag: String, name: String): String? {
        var i = tag.indexOf(name)
        while (i >= 0) {
            // Reject a suffix match, e.g. "content" inside "http-content".
            val before = if (i == 0) ' ' else tag[i - 1]
            if (before.isWhitespace() || before == '<') {
                var j = i + name.length
                while (j < tag.length && tag[j].isWhitespace()) j++
                if (j < tag.length && tag[j] == '=') {
                    j++
                    while (j < tag.length && tag[j].isWhitespace()) j++
                    if (j >= tag.length) return null
                    val quote = tag[j]
                    return if (quote == '"' || quote == '\'') {
                        val close = tag.indexOf(quote, j + 1)
                        if (close < 0) null else tag.substring(j + 1, close)
                    } else {
                        val close = tag.indexOfFirst(j) { it.isWhitespace() || it == '>' || it == '/' }
                        tag.substring(j, close)
                    }
                }
            }
            i = tag.indexOf(name, i + 1)
        }
        return null
    }

    private inline fun String.indexOfFirst(from: Int, pred: (Char) -> Boolean): Int {
        for (k in from until length) if (pred(this[k])) return k
        return length
    }

    private fun canonical(name: String?): String? = when (name?.trim()?.trim('"', '\'')?.lowercase()) {
        null, "" -> null
        "utf-8", "utf8", "us-ascii", "ascii" -> UTF_8
        // WHATWG Encoding, 5.2: ISO-8859-15 is an encoding of its own. Read as UTF-8 and then as
        // windows-1252, its eight differing bytes came out wrong, so œ read as ½ and € as ¤ (#878).
        "iso-8859-15", "iso8859-15", "iso_8859-15", "latin9", "latin-9", "l9", "csisolatin9", "iso885915" -> ISO_8859_15
        "utf-16", "utf-16le", "utf16", "utf16le", "unicode" -> UTF_16LE
        "utf-16be", "utf16be" -> UTF_16BE
        "windows-1252", "cp1252", "cp-1252", "iso-8859-1", "iso8859-1", "latin1", "latin-1" -> CP1252
        // Every other single-byte label of the WHATWG Encoding Standard names its own table (#878).
        else -> SingleByteEncodings.forLabel(name.trim().trim('"', '\'').lowercase())
    }

    /* ─── Decoders ───────────────────────────────────────────────────────── */

    private fun decodeUtf16(b: ByteArray, from: Int, littleEndian: Boolean): String {
        val n = (b.size - from) / 2
        val chars = CharArray(n)
        for (i in 0 until n) {
            val lo = b[from + i * 2].toInt() and 0xFF
            val hi = b[from + i * 2 + 1].toInt() and 0xFF
            chars[i] = (if (littleEndian) (hi shl 8) or lo else (lo shl 8) or hi).toChar()
        }
        return chars.concatToString()
    }

    private fun decode1252(b: ByteArray): String {
        val chars = CharArray(b.size)
        for (i in b.indices) {
            val v = b[i].toInt() and 0xFF
            chars[i] = if (v in 0x80..0x9F) CP1252_HIGH[v - 0x80] else v.toChar()
        }
        return chars.concatToString()
    }

    /** A single-byte encoding: ASCII below 0x80, and [high] gives the character of each byte above. */
    private fun decodeSingleByte(b: ByteArray, high: String): String {
        val chars = CharArray(b.size)
        for (i in b.indices) {
            val v = b[i].toInt() and 0xFF
            chars[i] = if (v < 0x80) v.toChar() else high[v - 0x80]
        }
        return chars.concatToString()
    }

    /** ISO-8859-15: ISO-8859-1 with eight code points changed, the euro sign among them. */
    private fun decodeLatin9(b: ByteArray): String {
        val chars = CharArray(b.size)
        for (i in b.indices) {
            val v = b[i].toInt() and 0xFF
            chars[i] = when (v) {
                0xA4 -> '\u20AC'; 0xA6 -> '\u0160'; 0xA8 -> '\u0161'; 0xB4 -> '\u017D'
                0xB8 -> '\u017E'; 0xBC -> '\u0152'; 0xBD -> '\u0153'; 0xBE -> '\u0178'
                else -> v.toChar()
            }
        }
        return chars.concatToString()
    }

    /** RFC 3629 validity, rejecting overlong forms, surrogates and out-of-range. */
    private fun isValidUtf8(b: ByteArray): Boolean {
        var i = 0
        while (i < b.size) {
            if (b[i] >= 0) { i++; continue }
            val length = utf8Length(b, i)
            if (length == 0) return false
            i += length
        }
        return true
    }

    /**
     * Whether [b] is UTF-8, damaged or not: no byte above 0x7F, or more of them inside the sequences
     * of RFC 3629 than outside. Windows-1252 text has almost none inside.
     */
    private fun readsAsUtf8(b: ByteArray): Boolean {
        var inside = 0
        var outside = 0
        var i = 0
        while (i < b.size) {
            if (b[i] >= 0) { i++; continue }
            val length = utf8Length(b, i)
            if (length == 0) { outside++; i++ } else { inside += length; i += length }
        }
        return outside == 0 || inside > outside
    }

    /** The length of the multi-byte sequence at [i], or 0 for none: overlong forms, surrogates and values past U+10FFFF are none. */
    internal fun utf8Length(b: ByteArray, i: Int): Int {
        val c = b[i].toInt() and 0xFF
        val len: Int
        val min: Int
        when (c) {
            in 0xC2..0xDF -> { len = 2; min = 0x80 }
            in 0xE0..0xEF -> { len = 3; min = 0x800 }
            in 0xF0..0xF4 -> { len = 4; min = 0x10000 }
            else -> return 0
        }
        if (i + len > b.size) return 0
        var cp = c and (0x7F ushr len)
        for (k in 1 until len) {
            val cc = b[i + k].toInt() and 0xFF
            if (cc !in 0x80..0xBF) return 0
            cp = (cp shl 6) or (cc and 0x3F)
        }
        return if (cp < min || cp > 0x10FFFF || cp in 0xD800..0xDFFF) 0 else len
    }

    private const val UTF_8 = "UTF-8"
    private const val ISO_8859_15 = "ISO-8859-15"
    private const val UTF_16LE = "UTF-16LE"
    private const val UTF_16BE = "UTF-16BE"
    private const val CP1252 = "windows-1252"
    private const val HEAD = 1024

    /** Windows-1252's 0x80..0x9F, the only range where it differs from Latin-1. */
    internal val CP1252_HIGH = charArrayOf(
        '\u20AC', '\u0081', '\u201A', '\u0192', '\u201E', '\u2026', '\u2020', '\u2021',
        '\u02C6', '\u2030', '\u0160', '\u2039', '\u0152', '\u008D', '\u017D', '\u008F',
        '\u0090', '\u2018', '\u2019', '\u201C', '\u201D', '\u2022', '\u2013', '\u2014',
        '\u02DC', '\u2122', '\u0161', '\u203A', '\u0153', '\u009D', '\u017E', '\u0178',
    )
}
