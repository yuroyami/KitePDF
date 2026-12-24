package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.Standard14Widths
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor

/** [page] with [text] in the middle of its bottom margin, which is [margin] high. */
internal class NumberedPage(private val page: KitePage, private val text: String, private val margin: Double) : KitePage by page {

    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {
        page.renderTo(canvas, deviceCtm)
        number(canvas, deviceCtm)
    }

    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation) {
        page.renderTo(canvas, deviceCtm, cancellation)
        if (!cancellation.isCancelled()) number(canvas, deviceCtm)
    }

    private fun number(canvas: KiteCanvas, deviceCtm: KiteMatrix) {
        val display = page.displayToDeviceBase().invert()?.let(deviceCtm::concat) ?: return
        val size = minOf(MOST_SIZE / page.pointsPerUnit, margin * 0.5)
        val glyphs = text.map { TextGlyph(byteOffset = 0, byteCount = 1, gid = 0, text = it.toString(), advanceWidth = widthInHelvetica(it), outline = null, isWordSpace = it == ' ') }
        val width = glyphs.sumOf { it.advanceWidth } * size / 1000
        val at = KiteMatrix(1.0, 0.0, 0.0, -1.0, (page.displayWidth - width) / 2, page.displayHeight - margin / 2 + size * 0.35)
        canvas.drawGlyphs(glyphs, size, 1000, false, FontSpec.SansSerif, display.concat(at), RgbColor.BLACK)
    }

    private companion object {
        const val MOST_SIZE = 9.0
    }
}

/** How wide [c] is in Helvetica, or about that for a letter that it does not have, in thousandths of the size. */
internal fun widthInHelvetica(c: Char): Double {
    if (c in 'a'..'z' || c in 'A'..'Z') return (Standard14Widths.widthOf("Helvetica", c.toString()) ?: 556).toDouble()
    val name = NAMES[c]
    if (name != null) return (Standard14Widths.widthOf("Helvetica", name) ?: 556).toDouble()
    return if (c >= '\u2E80' && c < '\uFB00') 1000.0 else 556.0
}

private val NAMES: Map<Char, String> = mapOf(
    ' ' to "space", '\u00A0' to "space", '-' to "hyphen", '/' to "slash", '.' to "period", ',' to "comma", ':' to "colon", ';' to "semicolon", '!' to "exclam",
    '(' to "parenleft", ')' to "parenright", '[' to "bracketleft", ']' to "bracketright", '|' to "bar", '\u2019' to "quoteright", '\u2018' to "quoteleft",
    '\u201C' to "quotedblleft", '\u201D' to "quotedblright", '\u2013' to "endash", '\u2014' to "emdash", '\u2022' to "bullet",
) + listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine").mapIndexed { i, name -> '0' + i to name }
