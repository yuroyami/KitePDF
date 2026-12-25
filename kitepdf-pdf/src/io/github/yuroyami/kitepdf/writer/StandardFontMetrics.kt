package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.font.Encodings
import io.github.yuroyami.kitepdf.core.font.Standard14Widths

/**
 * Width of [text] set in this [StandardFont] at [fontSize], in text-space units
 * (points when the font size is in points), the writer-side counterpart of a
 * reader's glyph-advance sum.
 *
 * Characters are mapped through WinAnsi (the implicit encoding for the
 * non-symbolic standard-14 fonts) to glyph names, then summed from the AFM
 * widths in [Standard14Widths]. Characters with no WinAnsi glyph (or any glyph
 * absent from the metrics) fall back to [fallbackWidth] thousandths-of-em.
 * In Symbol and ZapfDingbats a character counts as the sign of its own that
 * [ContentStreamBuilder.text] draws for it, whose rule for the others applies (#1111).
 *
 * Use it to lay out or truncate text before drawing, e.g. fit a string into a
 * column and append an ellipsis when it overflows.
 */
public fun StandardFont.stringWidth(text: String, fontSize: Double, fallbackWidth: Int = 500): Double {
    // A zero width space draws nothing (#1410).
    if (PdfText.ZERO_WIDTH_SPACE in text) return stringWidth(text.filter { it != PdfText.ZERO_WIDTH_SPACE }, fontSize, fallbackWidth)
    SymbolText.of(this)?.let { symbols -> return text.sumOf { symbols.width(symbols.codeOrDefault(it)) } / 1000.0 * fontSize }
    var total = 0
    for (ch in text) {
        // The byte the writer draws the character with, so the width is of what is drawn (#670).
        val glyph = PdfText.winAnsiCode(ch)?.let { Encodings.winAnsiEncoding[it] }
        val w = glyph?.let { Standard14Widths.widthOf(baseFont, it) } ?: fallbackWidth
        total += w
    }
    return total / 1000.0 * fontSize
}
