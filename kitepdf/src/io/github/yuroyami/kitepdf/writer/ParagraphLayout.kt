package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.core.text.WordBreakers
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
        val broken = breakLines(para, maxWidth, hyphenator) { shaper.shape(it, rtl).width }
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
internal class BrokenLine(val start: Int, val text: String)

/**
 * Greedy line breaking: the longest run of break units whose width without its trailing spaces, as
 * [widthOf] measures it, fits [maxWidth]. A unit too wide for a line of its own breaks at a
 * hyphenation point, or else between characters.
 *
 * No line shapes much more text than it holds, so a phrase of Thai, which has no spaces, takes
 * a time that grows with its length and not with the square of it (#1138).
 */
internal fun breakLines(para: String, maxWidth: Double, hyphenator: Hyphenator?, widthOf: (String) -> Double): List<BrokenLine> {
    if (para.isBlank()) return listOf(BrokenLine(0, ""))
    val units = breakUnits(para)
    fun widthOf(from: Int, to: Int) = widthOf(para.substring(from, to))
    val out = ArrayList<BrokenLine>()
    var lineStart = 0
    var lineWidth = 0.0
    var i = 0
    var pendingStart = -1 // the start of a unit cut by a line break, while its rest waits
    while (i < units.size) {
        val (us, ue) = units[i]
        val from = if (pendingStart >= 0) pendingStart else us
        var end = ue
        while (end > from && (para[end - 1].isWhitespace() || para[end - 1] == ZERO_WIDTH_SPACE)) end--
        // How much of the unit shows whether it fits: all of it, or a first part that is too wide by far.
        var upTo = minOf(from + FIRST_PART, end)
        var width = widthOf(from, upTo)
        while (upTo < end && lineWidth + width <= maxWidth * 1.1) {
            upTo = minOf(from + 2 * (upTo - from), end)
            width = widthOf(from, upTo)
        }
        if (upTo == end && (lineWidth + width <= maxWidth || end == from)) {
            lineWidth += if (end == ue) width else widthOf(from, ue)
            pendingStart = -1
            i++
            continue
        }
        // The unit does not fit: try to end this line with a hyphenated part of it.
        val split = hyphenSplit(widthOf, para.substring(from, minOf(end, from + LONGEST_WORD)), maxWidth - lineWidth, hyphenator)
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
        val cut = characterSplit(widthOf, para.substring(from, upTo), maxWidth)
        out += BrokenLine(lineStart, para.substring(from, from + cut))
        lineStart = from + cut; lineWidth = 0.0; pendingStart = lineStart
    }
    if (lineStart < para.length) out += BrokenLine(lineStart, para.substring(lineStart).trimEnd())
    return out
}

/** Draws nothing, and a line may end after it (UAX #14, LB8; #1410). */
private const val ZERO_WIDTH_SPACE = '\u200B'

/** The characters of a unit that are measured first, about a line of a book. */
private const val FIRST_PART = 64

/** The letters of a unit that are looked at for a hyphen. No word of a language is longer. */
private const val LONGEST_WORD = 256

/** The longest hyphenated prefix of [word] that fits [room] with its hyphen, as a length, or null. */
private fun hyphenSplit(widthOf: (String) -> Double, word: String, room: Double, hyphenator: Hyphenator?): Int? {
    if (hyphenator == null || room <= 0) return null
    val letters = word.takeWhile { it.isLetter() || it.category == CharCategory.NON_SPACING_MARK }
    if (letters.length < 4) return null
    val points = runCatching { hyphenator.hyphenate(letters) }.getOrDefault(emptyList())
    return points.sortedDescending().firstOrNull { p -> p in 1 until letters.length && widthOf(word.substring(0, p) + "-") <= room }
}

/**
 * How many characters of [word] fit [maxWidth], never splitting a mark from its base: at least one
 * character. A phrase of Thai and its like splits between two syllables where one fits (#1137).
 */
private fun characterSplit(widthOf: (String) -> Double, word: String, maxWidth: Double): Int {
    // The places where the word may split, each the end of a base with its marks.
    val places = ArrayList<Int>()
    var i = 0
    while (i < word.length) {
        var next = i + if (word[i].isHighSurrogate() && i + 1 < word.length) 2 else 1
        while (next < word.length && (word[next].category == CharCategory.NON_SPACING_MARK || word[next].category == CharCategory.COMBINING_SPACING_MARK || word[next] == '\u200D')) next++
        places += next
        i = next
    }
    // The last place whose text fits. A longer text is never narrower, but for a kern or a ligature.
    fun lastFit(at: List<Int>): Int {
        var fits = -1
        var tooWide = at.size
        while (tooWide - fits > 1) {
            val middle = (fits + tooWide) / 2
            if (widthOf(word.substring(0, at[middle])) <= maxWidth) fits = middle else tooWide = middle
        }
        return at.getOrElse(fits) { 0 }
    }
    val syllables = WordBreakers.syllableStarts(word)
    if (syllables != null) {
        val cut = lastFit(places.filter { it < word.length && syllables[it] })
        if (cut > 0) return cut
    }
    return maxOf(lastFit(places), places.firstOrNull() ?: 1)
}

/**
 * The break units of [para], each a range of it: a unit ends after its spaces of any width, after a hyphen,
 * dash or slash that letters follow, and a CJK ideograph is a unit of its own. Closing
 * punctuation stays with the ideograph before it, and opening punctuation goes with what
 * follows it, whatever that is, so no line ends with it (UAX #14, LB13 and LB14; #1130).
 */
private fun breakUnits(para: String): List<Pair<Int, Int>> {
    val out = ArrayList<Pair<Int, Int>>()
    var start = 0
    var i = 0
    fun cut(at: Int) { if (at > start) { out += start to at; start = at } }
    while (i < para.length) {
        val c = para[i]
        when {
            c == ' ' || c == '　' || c == ZERO_WIDTH_SPACE -> {
                var j = i
                while (j < para.length && (para[j] == ' ' || para[j] == '　' || para[j] == ZERO_WIDTH_SPACE)) j++
                cut(j); i = j
                continue
            }
            (c == '-' || c == '\u2010' || c == '\u2013' || c == '\u2014' || c == '/') && i > start && i + 1 < para.length && para[i + 1].isLetterOrDigit() -> cut(i + 1)
            c in OPENERS || isIdeograph(c) -> {
                // The openers before this character are a unit with it. A narrow one stays with the
                // word before it, as the bracket of "f(x)" does (LB30).
                var opened = i
                while (opened > start && para[opened - 1] in OPENERS) opened--
                if (para[opened] !in NARROW_OPENERS) cut(opened)
                if (c in OPENERS) { i++; continue }
                var j = i + 1
                while (j < para.length && para[j] in CLOSERS) j++
                cut(j); i = j
                continue
            }
        }
        i++
    }
    cut(para.length)
    // A phrase of Thai and its like has a unit for each word, when the app has a breaker (#1137).
    val words = WordBreakers.wordStarts(para)
    if (words.isEmpty()) return out
    var w = 0
    return out.flatMap { (from, to) ->
        while (w < words.size && words[w] <= from) w++
        val cuts = arrayListOf(from)
        while (w < words.size && words[w] < to) cuts += words[w++]
        cuts.zip(cuts.drop(1) + to)
    }
}

/** The opening marks of UAX #14, class OP, and the opening quotes, that Chinese and Japanese text uses. */
private const val NARROW_OPENERS = "“‘([{"
private const val OPENERS = "（「『【〈《〔〖〘〚［｛｢〝$NARROW_OPENERS"

private const val CLOSERS = "、。，．！？：；）」』】〉》〕〗〙〛ー々ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ”’)]},.!?:;・…‥％℃ゝゞヽヾ"

private fun isIdeograph(c: Char): Boolean =
    c in '぀'..'ヿ' || c in '㐀'..'䶿' || c in '一'..'鿿' || c in '豈'..'﫿' || c in '가'..'힯'

internal fun codePoints(s: String): IntArray {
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
