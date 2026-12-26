package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.epub.KiteShaper
import io.github.yuroyami.kitepdf.epub.ShapedLine

/**
 * A font that a [PdfBuilder] page both embeds and shapes text in (#945): the [EmbeddedFont] that
 * the PDF carries and the [KiteShaper] of the same program. Load once and reuse it.
 *
 * ```kotlin
 * val font = ShapedFont.load(notoNaskhBytes)
 * PdfBuilder().page {
 *     shapedText(font, 24.0, 72.0, 700.0, "سلام")
 *     paragraph(font, 11.0, x = 72.0, y = 72.0, width = 300.0, height = 600.0, text = article)
 * }
 * ```
 *
 * It is a [PdfTextFont] too, so the value of a form field and a free text can draw in it (#1092).
 */
public class ShapedFont private constructor(public val font: EmbeddedFont, public val shaper: KiteShaper) : PdfTextFont {
    override val embeddedFont: EmbeddedFont get() = font

    override fun layOut(text: String): PdfGlyphLine = shaper.shape(text).toGlyphs(0.0)

    public companion object {
        /** As [EmbeddedFont.load], with the shaper of the same face. */
        public fun load(fontBytes: ByteArray, name: String? = null, subset: Boolean = true, faceIndex: Int = 0): ShapedFont =
            ShapedFont(EmbeddedFont.load(fontBytes, name, subset, faceIndex), KiteShaper.load(fontBytes, faceIndex))
    }
}

/** The paragraph direction of shaped text: from its first strong character, or set. */
public enum class TextDirection { Auto, LeftToRight, RightToLeft }

/** Where the lines of a [paragraph] sit in its box. [Start] and [End] follow the paragraph direction. */
public enum class TextAlign { Start, End, Left, Right, Center, Justify }

/**
 * What [paragraph] laid out: the number of [lines] it drew, the [height] they took from the top
 * of the box, the baseline of the last line, and the text that did not fit, which an app
 * continues on the next page. [overflow] is empty when everything fit.
 */
public class PdfParagraph(
    public val lines: Int,
    public val height: Double,
    public val lastBaseline: Double,
    public val overflow: String,
)

/**
 * One line of [text] in [font] at [size], shaped and ordered for display, with its baseline
 * starting at ([x], [y]) on the left (#945). Arabic letters join, marks sit on their bases, and a
 * right-to-left line runs from the right. Text extraction gives back [text]: each glyph maps to
 * its characters in the font's `/ToUnicode`, in display order, as readers expect of a line drawn
 * right to left. A line that the map cannot give back carries `/ActualText`: one where a glyph
 * id stands for two texts, as a Devanagari vowel sign does in the clusters of two consonants.
 *
 * @return the width of the line in user space.
 */
public fun ContentStreamBuilder.shapedText(
    font: ShapedFont, size: Double, x: Double, y: Double, text: String, direction: TextDirection = TextDirection.Auto,
): Double {
    val line = font.shaper.shape(text, direction.rightToLeft())
    drawLine(font, size, x, y, line, 0.0)
    return line.width * size / 1000.0
}

/**
 * [text] laid out in the box whose lower left corner is ([x], [y]), [width] wide and [height]
 * high (#945). Each line is shaped as [shapedText] shapes one.
 *
 * Lines break after a space or a zero width space (U+200B), after a hyphen or dash, and around CJK ideographs, and at each
 * line feed, which starts a new paragraph. A word wider than the line breaks at its hyphenation
 * points for [language] (a BCP 47 tag, such as `en-US`; null for none) with a hyphen added, and
 * otherwise between its characters. Thai, Lao, Khmer and Burmese break at the words that a breaker of
 * [WordBreakers] finds, and without one between two syllables (#1137). Baselines are [lineHeight] times [size] apart, the first
 * the font's ascent below the top. [align] places each line; [TextAlign.Justify] widens the
 * spaces of every line but the last of a paragraph.
 *
 * Lines are drawn until the next one would go below the box. The text from that line on comes
 * back as [PdfParagraph.overflow].
 */
public fun ContentStreamBuilder.paragraph(
    font: ShapedFont,
    size: Double,
    x: Double,
    y: Double,
    width: Double,
    height: Double,
    text: String,
    align: TextAlign = TextAlign.Start,
    lineHeight: Double = 1.2,
    language: String? = null,
    direction: TextDirection = TextDirection.Auto,
): PdfParagraph {
    val laidOut = layOut(font.shaper, size, width, height, text, align, lineHeight, language, direction)
    val top = y + height
    for (l in laidOut.lines) drawLine(font, size, x + l.offset * size / 1000.0, top - l.baseline, l.line, l.stretch)
    return PdfParagraph(laidOut.lines.size, laidOut.height, top - laidOut.lastBaseline, laidOut.overflow)
}

/** [line] at ([x], [y]), its spaces widened by [stretch] thousandths of an em in all. */
internal fun ContentStreamBuilder.drawLine(font: ShapedFont, size: Double, x: Double, y: Double, line: ShapedLine, stretch: Double) {
    if (line.glyphs.isEmpty()) return
    val drawn = line.toGlyphs(stretch)
    glyphs(font.font, size, x, y, drawn.glyphs, drawn.actualText, whenAmbiguous = drawn.whenAmbiguous)
}

/** The glyphs of the line with the text that each one stands for, its spaces widened by [stretch] in all. */
private fun ShapedLine.toGlyphs(stretch: Double): PdfGlyphLine {
    val spaces = glyphs.count { it.text == " " }
    val per = if (spaces > 0) stretch / spaces else 0.0
    var seen = 0
    val drawn = glyphs.map { g ->
        // A right-to-left glyph of several characters, such as lam-alef, maps to them in display order,
        // so a reader that reverses the right-to-left runs of a line, as Poppler and KitePDF do, reads them right.
        val text = if (g.rightToLeft && g.text.length > 1) reversed(g.text) else g.text
        val shifted = PdfGlyph(g.gid, g.x + per * seen, g.y, text)
        if (g.text == " ") seen++
        shifted
    }
    // Readers put a line drawn right to left back in logical order themselves, and reverse an /ActualText
    // too, so a span carries one only where that reordering cannot give back the text, or where the font's
    // /ToUnicode already maps a glyph to other text, as a Devanagari vowel sign drawn for two consonants.
    val visual = drawn.joinToString("") { it.text }
    val recovered = Bidi.logicalOrder(visual, if (rightToLeft) 1 else 0)?.first
        ?.let { order -> CharArray(order.size) { visual[order[it]] }.concatToString() } ?: visual
    return PdfGlyphLine(drawn, width + stretch, text, whenAmbiguous = recovered == text)
}

/** [s] with its characters in reverse order, a surrogate pair kept as one. */
private fun reversed(s: String): String {
    val out = StringBuilder(s.length)
    var i = s.length
    while (i > 0) {
        val c = s[i - 1]
        if (c.isLowSurrogate() && i > 1 && s[i - 2].isHighSurrogate()) { out.append(s[i - 2]).append(c); i -= 2 } else { out.append(c); i-- }
    }
    return out.toString()
}
