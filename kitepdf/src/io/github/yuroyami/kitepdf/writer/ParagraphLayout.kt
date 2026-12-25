package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.document.BundledHyphenation
import io.github.yuroyami.kitepdf.epub.KiteShaper
import io.github.yuroyami.kitepdf.epub.ShapedLine

/*
 * Shaped text laid out in a box, whatever format it goes into. The writers of PDF and of XPS draw the
 * lines, each with its own calls.
 */

/**
 * A line of a paragraph: [offset] and [stretch] are thousandths of the font size, the first from the left
 * of the box and the second for all the spaces of the line together. [baseline] is below the top of the box.
 */
internal class PlacedLine(val line: ShapedLine, val offset: Double, val stretch: Double, val baseline: Double)

/** A paragraph in its box. [lastBaseline] is 0 without lines, and [overflow] is the text that did not fit. */
internal class LaidOutParagraph(val lines: List<PlacedLine>, val height: Double, val lastBaseline: Double, val overflow: String)

/** Lays [text] out as [paragraph] says it. */
internal fun layOut(
    shaper: KiteShaper, size: Double, width: Double, height: Double, text: String,
    align: TextAlign, lineHeight: Double, language: String?, direction: TextDirection,
): LaidOutParagraph {
    val ascent = shaper.ascent * size / 1000.0
    val descent = shaper.descent * size / 1000.0
    var baseline = ascent
    val lines = ArrayList<PlacedLine>()
    fun done(overflow: String): LaidOutParagraph {
        val last = lines.lastOrNull()?.baseline
        return LaidOutParagraph(lines, last?.plus(descent) ?: 0.0, last ?: 0.0, overflow)
    }
    val hyphenator = language?.let {
        BundledHyphenation.ensure()
        Hyphenator.forLanguage(it)
    }
    val maxWidth = width * 1000.0 / size
    val paragraphs = text.split('\n')
    var consumed = 0
    for ((pi, para) in paragraphs.withIndex()) {
        val rtl = direction.rightToLeft() ?: (Bidi.baseLevel(codePoints(para)) == 1)
        val broken = breakLines(shaper, para, rtl, maxWidth, hyphenator)
        for ((li, b) in broken.withIndex()) {
            if (baseline + descent > height + 0.001) return done(text.substring(consumed + b.start))
            val line = shaper.shape(b.text, rtl, language)
            val lastOfParagraph = li == broken.lastIndex
            val extra = (maxWidth - line.width).coerceAtLeast(0.0)
            val (offset, stretch) = when (align) {
                TextAlign.Left -> 0.0 to 0.0
                TextAlign.Right -> extra to 0.0
                TextAlign.Center -> extra / 2 to 0.0
                TextAlign.Start -> (if (rtl) extra else 0.0) to 0.0
                TextAlign.End -> (if (rtl) 0.0 else extra) to 0.0
                TextAlign.Justify -> if (lastOfParagraph) (if (rtl) extra else 0.0) to 0.0 else 0.0 to extra
            }
            lines += PlacedLine(line, offset, stretch, baseline)
            baseline += lineHeight * size
        }
        consumed += para.length + if (pi < paragraphs.lastIndex) 1 else 0
    }
    return done("")
}

internal fun TextDirection.rightToLeft(): Boolean? = when (this) {
    TextDirection.Auto -> null
    TextDirection.LeftToRight -> false
    TextDirection.RightToLeft -> true
}

/** One line of a paragraph: its text, which starts at [start] of the paragraph. */
private class BrokenLine(val start: Int, val text: String)

/**
 * Greedy line breaking: the longest run of break units whose width without its trailing spaces
 * fits [maxWidth] thousandths of an em. A unit too wide for a line of its own breaks at a
 * hyphenation point, or else between characters.
 */
private fun breakLines(shaper: KiteShaper, para: String, rtl: Boolean, maxWidth: Double, hyphenator: Hyphenator?): List<BrokenLine> {
    if (para.isBlank()) return listOf(BrokenLine(0, ""))
    val units = breakUnits(para)
    fun widthOf(s: String) = shaper.shape(s, rtl).width
    val out = ArrayList<BrokenLine>()
    var lineStart = 0
    var lineWidth = 0.0
    var i = 0
    var pendingStart = -1 // the start of a unit cut by a line break, while its rest waits
    while (i < units.size) {
        val (us, ue) = units[i]
        val from = if (pendingStart >= 0) pendingStart else us
        val unit = para.substring(from, ue)
        val trimmed = unit.trimEnd()
        val unitWidth = widthOf(unit)
        val trimmedWidth = if (trimmed.length == unit.length) unitWidth else widthOf(trimmed)
        if (lineWidth + trimmedWidth <= maxWidth || (trimmed.isEmpty())) {
            lineWidth += unitWidth
            pendingStart = -1
            i++
            continue
        }
        // The unit does not fit: try to end this line with a hyphenated part of it.
        val split = hyphenSplit(shaper, rtl, trimmed, maxWidth - lineWidth, hyphenator)
        if (split != null) {
            out += BrokenLine(lineStart, para.substring(lineStart, from + split) + "-")
            lineStart = from + split; lineWidth = 0.0; pendingStart = lineStart
            continue
        }
        if (lineStart < from) {
            out += BrokenLine(lineStart, para.substring(lineStart, from).trimEnd())
            lineStart = from; lineWidth = 0.0
            continue
        }
        // Alone and still too wide: as many characters as fit, at least one.
        val cut = characterSplit(shaper, rtl, trimmed, maxWidth)
        out += BrokenLine(lineStart, para.substring(from, from + cut))
        lineStart = from + cut; lineWidth = 0.0; pendingStart = lineStart
    }
    if (lineStart < para.length) out += BrokenLine(lineStart, para.substring(lineStart).trimEnd())
    return out
}

/** The longest hyphenated prefix of [word] that fits [room] with its hyphen, as a length, or null. */
private fun hyphenSplit(shaper: KiteShaper, rtl: Boolean, word: String, room: Double, hyphenator: Hyphenator?): Int? {
    if (hyphenator == null || room <= 0) return null
    val letters = word.takeWhile { it.isLetter() || it.category == CharCategory.NON_SPACING_MARK }
    if (letters.length < 4) return null
    val points = runCatching { hyphenator.hyphenate(letters) }.getOrDefault(emptyList())
    return points.sortedDescending().firstOrNull { p -> p in 1 until letters.length && shaper.shape(word.substring(0, p) + "-", rtl).width <= room }
}

/** How many characters of [word] fit [maxWidth], never splitting a mark from its base: at least one character. */
private fun characterSplit(shaper: KiteShaper, rtl: Boolean, word: String, maxWidth: Double): Int {
    var best = 0
    var i = 0
    while (i < word.length) {
        var next = i + if (word[i].isHighSurrogate() && i + 1 < word.length) 2 else 1
        while (next < word.length && (word[next].category == CharCategory.NON_SPACING_MARK || word[next].category == CharCategory.COMBINING_SPACING_MARK || word[next] == '\u200D')) next++
        if (best > 0 && shaper.shape(word.substring(0, next), rtl).width > maxWidth) break
        best = next
        i = next
    }
    return best.coerceAtLeast(1)
}

/**
 * The break units of [para], each a range of it: a unit ends after its spaces, after a hyphen,
 * dash or slash that letters follow, and a CJK ideograph is a unit of its own, closing
 * punctuation staying with the ideograph before it.
 */
private fun breakUnits(para: String): List<Pair<Int, Int>> {
    val out = ArrayList<Pair<Int, Int>>()
    var start = 0
    var i = 0
    fun cut(at: Int) { if (at > start) { out += start to at; start = at } }
    while (i < para.length) {
        val c = para[i]
        when {
            c == ' ' || c == '　' -> {
                var j = i
                while (j < para.length && (para[j] == ' ' || para[j] == '　')) j++
                cut(j); i = j
                continue
            }
            (c == '-' || c == '\u2010' || c == '\u2013' || c == '\u2014' || c == '/') && i > start && i + 1 < para.length && para[i + 1].isLetterOrDigit() -> cut(i + 1)
            isIdeograph(c) -> {
                cut(i)
                var j = i + 1
                while (j < para.length && para[j] in CLOSERS) j++
                cut(j); i = j
                continue
            }
        }
        i++
    }
    cut(para.length)
    return out
}

private const val CLOSERS = "、。，．！？：；）」』】〉》〕〗〙〛ー々ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ”’"

private fun isIdeograph(c: Char): Boolean =
    c in '぀'..'ヿ' || c in '㐀'..'䶿' || c in '一'..'鿿' || c in '豈'..'﫿' || c in '가'..'힯'

private fun codePoints(s: String): IntArray {
    val out = ArrayList<Int>(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
            out += 0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00); i += 2
        } else { out += c.code; i++ }
    }
    return out.toIntArray()
}
