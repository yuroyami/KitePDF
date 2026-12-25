package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.core.text.WordBreakers
import io.github.yuroyami.kitepdf.document.BundledHyphenation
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
    val shaper = font.shaper
    val ascent = shaper.ascent * size / 1000.0
    val descent = shaper.descent * size / 1000.0
    val top = y + height
    var baseline = top - ascent
    var lines = 0
    var last = Double.NaN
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
            if (baseline - descent < y - 0.001) {
                val rest = text.substring(consumed + b.start)
                return PdfParagraph(lines, top - (last.takeIf { !it.isNaN() }?.minus(descent) ?: top), last.takeIf { !it.isNaN() } ?: top, rest)
            }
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
            drawLine(font, size, x + offset * size / 1000.0, baseline, line, stretch)
            last = baseline
            lines++
            baseline -= lineHeight * size
        }
        consumed += para.length + if (pi < paragraphs.lastIndex) 1 else 0
    }
    val used = if (last.isNaN()) 0.0 else top - (last - descent)
    return PdfParagraph(lines, used, if (last.isNaN()) top else last, "")
}

private fun TextDirection.rightToLeft(): Boolean? = when (this) {
    TextDirection.Auto -> null
    TextDirection.LeftToRight -> false
    TextDirection.RightToLeft -> true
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
        while (next < word.length && (word[next].category == CharCategory.NON_SPACING_MARK || word[next].category == CharCategory.COMBINING_SPACING_MARK || word[next] == '‍')) next++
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
            (c == '-' || c == '‐' || c == '–' || c == '—' || c == '/') && i > start && i + 1 < para.length && para[i + 1].isLetterOrDigit() -> cut(i + 1)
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
