package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * The advance of each character in the standard 14 fonts, for a layout of text that a host face draws (#1353).
 *
 * A document without an embedded font leaves the face to the backend, which takes one with the widths of the
 * standard fonts. A host with no such face, such as a browser, draws the bundled standard faces themselves (#593).
 * So the AFM widths of [Standard14Widths] measure the text both for the line breaks and for the pen.
 *
 * A character finds its width through its PostScript glyph name (Adobe Glyph List). The names of Latin come first
 * from WinAnsi and the Standard encoding, the rest of Latin and Cyrillic from the AFM files, where a Cyrillic letter
 * is `afii10017` to `afii10196`, and Greek and the mathematical signs from the Symbol font.
 */
@KiteRawApi
public object StandardAdvances {

    // The names of the faces, by (bold? 2 : 0) or (italic? 1 : 0).
    private val SERIF = arrayOf("Times-Roman", "Times-Italic", "Times-Bold", "Times-BoldItalic")
    private val SANS = arrayOf("Helvetica", "Helvetica-Oblique", "Helvetica-Bold", "Helvetica-BoldOblique")
    private val MONO = arrayOf("Courier", "Courier-Oblique", "Courier-Bold", "Courier-BoldOblique")

    /** The width of a character that no standard font has. */
    private const val FALLBACK_WIDTH = 500

    /** Courier is monospaced: every glyph advances the same. */
    private const val MONO_WIDTH = 600

    /** The glyph name of each code point. */
    private val names: Map<Int, String> by lazy {
        val m = HashMap<Int, String>(1024)
        fun take(name: String?) {
            val cp = name?.let(GlyphList::unicodeFor) ?: return
            // The AGL gives some names a private-use alias.
            if (cp !in 0xE000..0xF8FF && cp !in m) m[cp] = name
        }
        Encodings.winAnsiEncoding.forEach(::take)
        Encodings.standardEncoding.forEach(::take)
        Standard14Widths.glyphNames("Times-Roman").sorted().forEach(::take)
        Standard14Widths.glyphNames("Symbol").sorted().forEach(::take)
        // The AGL gives the names of these three Greek letters to the signs that look the same.
        m.getOrPut(0x0394) { "Delta" }
        m.getOrPut(0x03A9) { "Omega" }
        m.getOrPut(0x03BC) { "mu" }
        m
    }

    /** The advance of [codePoint] in thousandths of an em, in the standard face that stands in for [spec]. */
    public fun advance1000(codePoint: Int, spec: FontSpec): Int = advance1000(codePoint, spec.family, spec.bold, spec.italic)

    /** The advance of [codePoint] in thousandths of an em, in the standard face of [family]. */
    public fun advance1000(codePoint: Int, family: KiteFontFamily, bold: Boolean, italic: Boolean): Int {
        // Ideographs, full-width forms and emoji are one em (UAX #11).
        if (isWide(codePoint) || isEmoji(codePoint)) return 1000
        val faces = when (family) {
            KiteFontFamily.Monospace -> MONO
            KiteFontFamily.SansSerif -> SANS
            KiteFontFamily.Serif -> SERIF
        }
        names[codePoint]?.let { name ->
            Standard14Widths.widthOf(faces[(if (bold) 2 else 0) or (if (italic) 1 else 0)], name)?.let { return it }
            if (family != KiteFontFamily.Monospace) Standard14Widths.widthOf("Symbol", name)?.let { return it }
        }
        return if (family == KiteFontFamily.Monospace) MONO_WIDTH else FALLBACK_WIDTH
    }

    /**
     * True for the code points of East Asian text that are one em wide, with a line break allowed between two. Outside
     * the Basic Multilingual Plane: Tangut, the kana supplements, Nushu and the ideographs of planes 2 and 3 (#319).
     * Khitan stays out, because its characters join through GSUB.
     */
    public fun isWide(codePoint: Int): Boolean =
        codePoint in 0x1100..0x115F || codePoint in 0x2E80..0x303E || codePoint in 0x3041..0x33FF ||
            codePoint in 0x3400..0x4DBF || codePoint in 0x4E00..0x9FFF || codePoint in 0xA000..0xA4CF ||
            codePoint in 0xAC00..0xD7A3 || codePoint in 0xF900..0xFAFF || codePoint in 0xFE30..0xFE4F ||
            codePoint in 0xFF00..0xFF60 || codePoint in 0xFFE0..0xFFE6 ||
            codePoint in 0x17000..0x18AFF || codePoint in 0x18D00..0x18D7F || codePoint in 0x1AFF0..0x1B2FF || codePoint in 0x20000..0x3FFFD

    /** The pictures of the supplementary plane, which East Asian Width calls wide. */
    private fun isEmoji(codePoint: Int): Boolean =
        codePoint in 0x1F300..0x1F64F || codePoint in 0x1F680..0x1F6FF || codePoint in 0x1F7E0..0x1F7F0 || codePoint in 0x1F900..0x1FAFF
}
