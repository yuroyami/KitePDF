package io.github.yuroyami.kitepdf.writer

/**
 * Breaks a paragraph into lines for a form field and a free text annotation. A line ends after a
 * space or a zero width space, or beside an ideograph, a kana or a Hangul syllable, except before a closing mark and after
 * an opening one (UAX #14). What is wider than the box between two such places is cut between characters.
 *
 * The length of a line is searched for by doubling and then by halves, and no measurement goes far past the
 * line. So the time grows with the text and not with its square, however long a word is.
 */
internal object TextWrap {

    /** The lines of [text] in [room], without the spaces that they end with. */
    fun lines(text: String, room: Double, widthOf: (String) -> Double): List<String> {
        var start = 0
        return lineEnds(text, room) { from, to -> widthOf(text.substring(from, to)) }.map { end ->
            text.substring(start, end).trimEnd().also { start = end }
        }
    }

    /**
     * Where each line of [text] ends. The spaces that a line ends with belong to it and may hang past
     * [room], as [widthOf] measures the text from its first to its second argument. Empty text has no lines.
     */
    fun lineEnds(text: String, room: Double, widthOf: (Int, Int) -> Double): List<Int> {
        val out = ArrayList<Int>()
        val breaks = places(text, ::mayBreak)
        val cuts = places(text, ::mayCut)

        fun fits(from: Int, to: Int): Boolean {
            var end = to
            while (end > from && text[end - 1] == ' ') end--
            if (end == from) return true
            var part = FIRST_PART
            while (part < end - from) {
                // Letters that join can make a part a little wider than it is inside the whole.
                if (widthOf(from, from + part) > room * 1.1) return false
                part *= 2
            }
            return widthOf(from, end) <= room
        }

        /** The last of [ends], from the index [first] on, whose line from [start] fits, or -1. */
        fun longest(ends: IntArray, first: Int, start: Int): Int {
            if (!fits(start, ends[first])) return -1
            var good = first
            var bad = ends.size
            var step = 1
            while (first + step < ends.size) {
                if (!fits(start, ends[first + step])) { bad = first + step; break }
                good = first + step
                step *= 2
            }
            while (bad - good > 1) {
                val middle = (good + bad) / 2
                if (fits(start, ends[middle])) good = middle else bad = middle
            }
            return good
        }

        var start = 0
        var nextBreak = 0
        var nextCut = 0
        while (start < text.length) {
            while (breaks[nextBreak] <= start) nextBreak++
            val whole = longest(breaks, nextBreak, start)
            val end = if (whole >= 0) breaks[whole] else {
                while (cuts[nextCut] <= start) nextCut++
                cuts[longest(cuts, nextCut, start).coerceAtLeast(nextCut)].coerceAtMost(breaks[nextBreak])
            }
            out += end
            start = end
        }
        return out
    }

    /** The places after the first character of [text] that [allowed] names, and its end. */
    private inline fun places(text: String, allowed: (String, Int) -> Boolean): IntArray {
        val out = IntArray(text.length)
        var n = 0
        for (i in 1..text.length) if (i == text.length || allowed(text, i)) out[n++] = i
        return out.copyOf(n)
    }

    /** Whether a line may end before the character at [i]. */
    private fun mayBreak(text: String, i: Int): Boolean {
        val next = text[i]
        val last = text[i - 1]
        if (next == ' ' || next == PdfText.ZERO_WIDTH_SPACE) return false
        if (last == ' ' || last == PdfText.ZERO_WIDTH_SPACE) return true
        return mayCut(text, i) && (isIdeographic(text, i) || isIdeographic(text, i - 1)) && next !in CLOSING && last !in OPENING
    }

    /** Whether the characters on both sides of [i] are two, and not a surrogate pair or a letter and its mark. */
    private fun mayCut(text: String, i: Int): Boolean {
        val next = text[i]
        if (next.isLowSurrogate() && text[i - 1].isHighSurrogate()) return false
        if (next == ZWJ || text[i - 1] == ZWJ) return false
        return when (next.category) {
            CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> false
            else -> true
        }
    }

    /** Whether the character that has the unit at [i] is one of class ID, CJ, H2 or H3 of UAX #14, or stands among them. */
    private fun isIdeographic(text: String, i: Int): Boolean = when (val c = text[i].code) {
        in 0x2E80..0x31FF, in 0x3200..0x9FFF, in 0xA000..0xA4CF, in 0xAC00..0xD7A3, in 0xF900..0xFAFF, in 0xFE30..0xFE4F, in 0xFF01..0xFF9F -> true
        // Planes 2 and 3 hold ideographs alone: their high surrogates are D840 to D8BF.
        in 0xD840..0xD8BF -> true
        in 0xDC00..0xDFFF -> i > 0 && text[i - 1].code in 0xD840..0xD8BF
        else -> c == 0x3000
    }

    /** More characters than a line often has, so a long word shows that it does not fit by its first part. */
    private const val FIRST_PART = 64
    private const val ZWJ = '\u200D'

    private const val CLOSING = "、。，．・：；？！゛゜ヽヾゝゞ々〻ー〜…‥’”）〕］｝〉》」』】〙〗〟｠｡｣､･ｰﾞﾟ" +
        "ぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶ)]},.!?:;%"
    private const val OPENING = "‘“（〔［｛〈《「『【〘〖〝｟｢([{"
}
