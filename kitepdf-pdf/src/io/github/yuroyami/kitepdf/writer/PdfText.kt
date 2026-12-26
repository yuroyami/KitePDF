package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.font.Encodings
import io.github.yuroyami.kitepdf.core.font.GlyphList

/**
 * Encoders for the two distinct kinds of PDF string the writer produces.
 *
 * They are NOT interchangeable: a *text string* (metadata, outlines, form
 * values, per §7.9.2.2) is decoded by the consumer via UTF-16BE/PDFDocEncoding
 * auto-detection, whereas a *content-stream show string* (the operand of `Tj`)
 * is decoded byte-by-byte through the current font's single-byte encoding, so
 * UTF-16BE there would render as garbage.
 */
internal object PdfText {

    /**
     * Encode a text string (§7.9.2.2): pure-ASCII stays single-byte
     * (PDFDocEncoding-compatible); anything else becomes UTF-16BE with a BOM,
     * which [io.github.yuroyami.kitepdf.core.parser.PdfString.asText] decodes back.
     */
    fun encodeTextString(s: String): ByteArray {
        if (s.all { it.code < 0x80 }) {
            return ByteArray(s.length) { s[it].code.toByte() }
        }
        val out = ByteArrayBuilder(2 + s.length * 2)
        out.append(0xFE.toByte())
        out.append(0xFF.toByte())
        for (ch in s) {
            out.append((ch.code ushr 8).toByte())
            out.append((ch.code and 0xFF).toByte())
        }
        return out.toByteArray()
    }

    /**
     * Encode a content-stream show string for a standard font through WinAnsiEncoding, which the
     * writer's font dictionaries name (ISO 32000-1, Annex D.2): U+2019 is 0x92 and U+20AC 0x80. A
     * character that WinAnsi lacks becomes '?', and so does a C1 control, which WinAnsi would draw
     * as one of its symbols (#670). A zero width space is left out, as it draws nothing (#1410).
     * Showing other Unicode needs an embedded font.
     */
    fun encodeContentString(s: String): ByteArray {
        val shown = visible(s)
        return ByteArray(shown.length) { (winAnsiCode(shown[it]) ?: '?'.code).toByte() }
    }

    private fun visible(s: String): String = if (ZERO_WIDTH_SPACE in s) s.filter { it != ZERO_WIDTH_SPACE } else s

    /**
     * [encodeContentString] for [font]. Symbol and ZapfDingbats have encodings of their own (ISO
     * 32000-1, Annex D.5 and D.6), so there a character is the code of its sign: U+03B1 is 0x61 in
     * Symbol and U+2714 is 0x34 in ZapfDingbats. A character that is no sign of the font stands for its
     * WinAnsi byte, as it did before the signs were known, so "4" is a tick too. Where the font has
     * nothing at that byte either, Symbol draws a question mark and ZapfDingbats, which has none, a
     * space (#1111).
     */
    fun encodeContentString(s: String, font: StandardFont): ByteArray {
        val symbols = SymbolText.of(font) ?: return encodeContentString(s)
        val shown = visible(s)
        return ByteArray(shown.length) { symbols.codeOrDefault(shown[it]).toByte() }
    }

    /** U+200B, which ends a line where it stands and draws nothing (UAX #14, class ZW). */
    const val ZERO_WIDTH_SPACE: Char = '\u200B'

    /** [s] with a space for each tab and each line break, since one line has no place for them (#1091). */
    fun oneLine(s: String): String = if (s.none { it in BREAKS }) s else s.replace("\r\n", " ").map { if (it in BREAKS) ' ' else it }.joinToString("")

    private const val BREAKS = "\t\n\u000B\u000C\r\u0085\u2028\u2029"

    /** [s] with a line feed for each line break and a space for each tab, as a form field draws it. */
    fun spaced(s: String): String = if (s.none { it in BREAKS }) s else
        s.replace("\r\n", "\n").map { if (it == '\t') ' ' else if (it in BREAKS) '\n' else it }.joinToString("")

    /**
     * Whether a standard font can draw all of [s] once [spaced], so [encodeContentString] puts no '?'
     * in place of a character (#1092). It cannot draw a control character that is neither a tab nor a line break.
     */
    fun drawable(s: String): Boolean = s.all { it in BREAKS || winAnsiCode(it) != null }

    /** The WinAnsiEncoding byte that draws [ch], or null when the encoding has none (#670). */
    fun winAnsiCode(ch: Char): Int? = WIN_ANSI[ch.code]

    private val WIN_ANSI: Map<Int, Int> by lazy {
        val m = HashMap<Int, Int>()
        for (code in 0..255) {
            val name = Encodings.winAnsiEncoding[code] ?: continue
            val cp = GlyphList.unicodeFor(name) ?: continue
            m.getOrPut(cp) { code }
        }
        // Latin-1 and WinAnsi agree from 0xA0 on, where WinAnsi also names a no-break space and a
        // soft hyphen by the glyphs of a space and a hyphen.
        for (code in 0xA0..0xFF) m.getOrPut(code) { code }
        m
    }
}
