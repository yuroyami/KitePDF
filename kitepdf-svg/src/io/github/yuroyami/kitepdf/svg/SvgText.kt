package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.StandardAdvances
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.text.Bidi

/**
 * `<text>` support: SVG carries no font file, so the run is measured against
 * the standard-font metrics and handed to the canvas with no outlines, which
 * is the same route EPUB takes for a font it did not embed. The backend picks
 * a host typeface from the [FontSpec].
 */
internal object SvgText {

    /** The advance of [codePoint] in thousandths of an em. A mark and a control take no room of their own. */
    fun advance1000(codePoint: Int, spec: FontSpec): Double =
        if (takesNoRoom(codePoint)) 0.0 else StandardAdvances.advance1000(codePoint, spec).toDouble()

    private fun takesNoRoom(codePoint: Int): Boolean = codePoint >= 0x300 && when (Bidi.classify(codePoint)) {
        Bidi.NSM, Bidi.BN, in Bidi.LRE..Bidi.PDI -> true
        else -> false
    }

    /**
     * Whether [codePoint] draws as one with the character before it, whose cluster holds [before] and ends with
     * [last]: a combining mark, a variation selector, and the parts of an emoji (UAX #29, 3.1.1). [flags] is how
     * many letters of a flag the cluster has.
     */
    fun joins(codePoint: Int, last: Int, flags: Int): Boolean = when {
        codePoint < 0x300 -> false
        codePoint == ZWJ || Bidi.classify(codePoint) == Bidi.NSM -> last > ' '.code
        codePoint in 0x1F3FB..0x1F3FF -> isPicture(last) || last == EMOJI_STYLE
        last == ZWJ -> isPicture(codePoint)
        else -> isFlagLetter(codePoint) && flags == 1
    }

    fun isFlagLetter(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF

    private fun isPicture(codePoint: Int): Boolean = codePoint in 0x2600..0x27BF || codePoint in 0x1F300..0x1FAFF

    /** Lay [text] out into glyphs with metric advances (1/1000 em), one for each code point. */
    fun glyphs(text: String, spec: FontSpec): List<TextGlyph> {
        val out = ArrayList<TextGlyph>(text.length)
        var i = 0
        while (i < text.length) {
            val cp = codePointAt(text, i)
            val end = i + if (cp > 0xFFFF) 2 else 1
            out += glyph(i, text.substring(i, end), advance1000(cp, spec))
            i = end
        }
        return out
    }

    fun glyph(at: Int, text: String, width: Double, adjust: Double = 0.0): TextGlyph = TextGlyph(
        byteOffset = at, byteCount = 1, gid = -1, text = text,
        advanceWidth = width, outline = null,
        isWordSpace = text == " ", advanceAdjust = adjust,
    )

    fun codePointAt(text: CharSequence, i: Int): Int {
        val high = text[i]
        val pair = high.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
        return if (pair) 0x10000 + ((high.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00) else high.code
    }

    /** Total advance of [glyphs] at [fontSize], in user units. */
    fun width(glyphs: List<TextGlyph>, fontSize: Double): Double =
        glyphs.sumOf { it.advanceWidth } * fontSize / 1000.0

    /** `text-anchor`: how far left of the anchor the run starts. */
    fun anchorShift(anchor: String?, runWidth: Double): Double = when (anchor?.trim()) {
        "middle" -> -runWidth / 2.0
        "end" -> -runWidth
        else -> 0.0
    }

    /**
     * The ascent and descent, in em, of the faces whose widths stand in for a font:
     * those of Liberation Sans, Serif and Mono, which browsers use for Helvetica, Times and Courier.
     */
    fun metrics(spec: FontSpec): Pair<Double, Double> = when (spec.family) {
        KiteFontFamily.SansSerif -> 0.905 to 0.212
        KiteFontFamily.Serif -> 0.891 to 0.216
        KiteFontFamily.Monospace -> 0.833 to 0.3
    }

    /** The height of the letter x in those faces, in em. */
    private fun xHeight(spec: FontSpec): Double = if (spec.family == KiteFontFamily.Serif) 0.459 else 0.528

    /**
     * How far [baseline] is above the alphabetic one, in em, or null for a name that is none (CSS Inline 3, 4.1). A
     * canvas gives no baselines of a host face, so they are the usual fractions, as browsers have them.
     */
    fun baseline(baseline: String, spec: FontSpec): Double? {
        val (ascent, descent) = metrics(spec)
        return when (baseline) {
            "middle" -> xHeight(spec) / 2
            "central" -> (ascent - descent) / 2
            "hanging" -> ascent * 0.8
            "mathematical" -> ascent / 2
            "text-top", "text-before-edge", "before-edge" -> ascent
            "text-bottom", "ideographic", "text-after-edge", "after-edge" -> -descent
            "auto", "baseline", "alphabetic", "use-script", "no-change", "reset-size" -> 0.0
            else -> null
        }
    }

    private const val ZWJ = 0x200D
    private const val EMOJI_STYLE = 0xFE0F
}
