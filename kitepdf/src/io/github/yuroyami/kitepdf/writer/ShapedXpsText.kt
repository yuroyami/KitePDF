package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.epub.KiteShaper
import io.github.yuroyami.kitepdf.epub.ShapedGlyph
import io.github.yuroyami.kitepdf.epub.ShapedLine
import io.github.yuroyami.kitepdf.xps.XpsBrush
import io.github.yuroyami.kitepdf.xps.XpsGlyph
import io.github.yuroyami.kitepdf.xps.XpsPageScope
import io.github.yuroyami.kitepdf.xps.XpsTypeface
import kotlin.math.abs

/**
 * A font that a page of an XPS document both embeds and shapes text in: the [XpsTypeface] that the
 * document carries and the [KiteShaper] of the same program. Load it once and use it on every page.
 *
 * ```kotlin
 * val font = ShapedXpsFont.load(notoNaskhBytes)
 * XpsBuilder().page {
 *     shapedText(font, 24.0, 72.0, 100.0, "\u0633\u0644\u0627\u0645")
 *     paragraph(font, 11.0, x = 72.0, y = 140.0, width = 300.0, height = 600.0, text = article)
 * }
 * ```
 */
public class ShapedXpsFont private constructor(public val typeface: XpsTypeface, public val shaper: KiteShaper) {
    public companion object {
        /** As [XpsTypeface.load], with the shaper of the same face. */
        public fun load(fontBytes: ByteArray, faceIndex: Int = 0, subset: Boolean = true): ShapedXpsFont =
            ShapedXpsFont(XpsTypeface.load(fontBytes, faceIndex, subset), KiteShaper.load(fontBytes, faceIndex))
    }
}

/**
 * What [paragraph] laid out on a page of an XPS document: the number of [lines] it drew, the [height]
 * they took from the top of the box, the baseline of the last line, in points from the top of the page,
 * and the text that did not fit, which an app continues on the next page. [overflow] is empty when
 * everything fit.
 */
public class XpsParagraph(
    public val lines: Int,
    public val height: Double,
    public val lastBaseline: Double,
    public val overflow: String,
)

/**
 * One line of [text] in [font] at [size], shaped, with its baseline starting at ([x], [y]) on the left.
 * Arabic letters join, marks sit on their bases, and a right-to-left line runs from the right, as in
 * the PDF call of the same name. The document holds [text] in the order it is read.
 *
 * @return the width of the line in points.
 */
public fun XpsPageScope.shapedText(
    font: ShapedXpsFont, size: Double, x: Double, y: Double, text: String,
    direction: TextDirection = TextDirection.Auto, fill: XpsBrush = XpsBrush.Black, language: String? = null,
): Double {
    val line = font.shaper.shape(text, direction.rightToLeft(), language)
    drawLine(font, size, x, y, line, 0.0, fill, language)
    return line.width * size / 1000.0
}

/**
 * [text] laid out in the box whose upper left corner is ([x], [y]), [width] wide and [height] high. Lines
 * break, hyphenate and align as in the PDF call of the same name, at the same places for the same font,
 * size and width.
 *
 * Lines are drawn until the next one would go below the box. The text from that line on comes back as
 * [XpsParagraph.overflow].
 *
 * @param lineHeight the distance between two baselines, times [size].
 * @param language a BCP 47 tag, such as `en-US`. It chooses the hyphenation, and without one no word is
 *   hyphenated.
 */
public fun XpsPageScope.paragraph(
    font: ShapedXpsFont,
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
    fill: XpsBrush = XpsBrush.Black,
): XpsParagraph {
    val laidOut = layOut(font.shaper, size, width, height, text, align, lineHeight, language, direction)
    for (l in laidOut.lines) drawLine(font, size, x + l.offset * size / 1000.0, y + l.baseline, l.line, l.stretch, fill, language)
    return XpsParagraph(laidOut.lines.size, laidOut.height, y + laidOut.lastBaseline, laidOut.overflow)
}

/** A glyph of a line with its place once the spaces before it are wider. */
private class Spread(val glyph: ShapedGlyph, val x: Double, val advance: Double)

/** [line] at ([x], [y]), its spaces widened by [stretch] thousandths of an em in all. */
private fun XpsPageScope.drawLine(font: ShapedXpsFont, size: Double, x: Double, y: Double, line: ShapedLine, stretch: Double, fill: XpsBrush, language: String?) {
    val spaces = line.glyphs.count { it.text == " " }
    val per = if (spaces > 0) stretch / spaces else 0.0
    var seen = 0
    val glyphs = line.glyphs.map { g -> Spread(g, g.x + per * seen, g.advance + if (g.text == " ") per.also { seen++ } else 0.0) }
    // An element of XPS runs in one direction and holds its text as it is read, so the line goes in as
    // stretches of one direction, in the order of their text (ECMA-388, 12.1.6.4).
    for (run in stretches(glyphs).sortedBy { r -> r.minOf { it.glyph.textStart } }) {
        val rightToLeft = run[0].glyph.rightToLeft
        val ordered = if (rightToLeft) run.asReversed() else run
        val base = ordered.firstOrNull { it.advance > 0.0 } ?: ordered[0]
        val start = if (rightToLeft) base.x + base.advance else base.x
        var pen = start
        val placed = ordered.mapIndexed { i, s ->
            // The pen moves to where the next letter stands. A mark takes no room and hangs from the pen.
            val next = (i + 1 until ordered.size).firstOrNull { ordered[it].advance > 0.0 }?.let { ordered[it] }
            val gid = s.glyph.gid
            val offset = if (rightToLeft) pen - font.typeface.advanceOf(gid) - s.x else s.x - pen
            val advance = when {
                s.advance <= 0.0 -> 0.0
                next == null -> s.advance
                rightToLeft -> pen - (next.x + next.advance)
                else -> next.x - pen
            }.coerceAtLeast(0.0)
            pen += if (rightToLeft) -advance else advance
            XpsGlyph(gid, s.glyph.text, advance, if (abs(offset) < 0.01) 0.0 else offset, s.glyph.y)
        }
        glyphs(placed, x + start * size / 1000.0, y, font.typeface, size, fill, rightToLeft = rightToLeft, language = language)
    }
}

/** [line], from the left, cut where the direction changes and where the text jumps. */
private fun stretches(line: List<Spread>): List<List<Spread>> {
    val out = ArrayList<ArrayList<Spread>>()
    for (s in line) {
        val before = out.lastOrNull()?.last()?.glyph
        val g = s.glyph
        val goesOn = before != null && before.rightToLeft == g.rightToLeft && run {
            // A number in a right-to-left line can stand beside a left-to-right word that is read long before it.
            val from = minOf(before.textStart, g.textStart)
            val to = maxOf(before.textStart, g.textStart)
            line.none { it.glyph.rightToLeft != g.rightToLeft && it.glyph.textStart > from && it.glyph.textStart < to }
        }
        if (goesOn) out.last() += s else out += arrayListOf(s)
    }
    return out
}
