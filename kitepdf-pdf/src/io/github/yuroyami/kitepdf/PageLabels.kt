package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference

/**
 * One `/PageLabels` range entry (ISO 32000-1 §12.4.2 Table 159).
 *
 * - [style]: `null` means "prefix only, no number"
 * - [prefix]: concatenated in front of the formatted number
 * - [start]: first numeric value to use for the first page in this range
 *
 * The range applies to the slice of pages from this entry's key index (in the
 * number tree) up to but not including the next entry's key.
 */
internal data class PageLabelRange(
    val firstPageIndex: Int,
    val style: NumberStyle?,
    val prefix: String,
    val start: Int,
) {
    enum class NumberStyle(val code: String) { Decimal("D"), UppercaseRoman("R"), LowercaseRoman("r"), UppercaseLetters("A"), LowercaseLetters("a") }

    /** Whether [next], the label of the page after this range of [pages] pages, counts on from it. */
    fun continuesIn(next: PageLabelRange, pages: Int): Boolean =
        style == next.style && prefix == next.prefix && (style == null || next.start == start + pages)

    fun labelFor(pageIndex: Int): String {
        val offset = pageIndex - firstPageIndex
        val n = start + offset
        val numberPart = when (style) {
            null -> ""
            NumberStyle.Decimal -> n.toString()
            NumberStyle.UppercaseRoman -> toRoman(n)
            NumberStyle.LowercaseRoman -> toRoman(n).lowercase()
            NumberStyle.UppercaseLetters -> toLetters(n, base = 'A')
            NumberStyle.LowercaseLetters -> toLetters(n, base = 'a')
        }
        return prefix + numberPart
    }

    companion object {
        fun parse(firstPageIndex: Int, dict: PdfDictionary, refs: IndirectResolver): PageLabelRange {
            val style = dict.getName("S", refs)?.let { code -> NumberStyle.entries.firstOrNull { it.code == code } }
            val prefix = dict.getText("P", refs) ?: ""
            val start = dict.getInt("St", refs)?.toInt() ?: 1
            return PageLabelRange(firstPageIndex, style, prefix, start)
        }
    }
}

/**
 * Resolved page-label tree for a document. Indexed by zero-based page number.
 *
 * The PDF format stores labels as a "number tree" (§7.9.7) that compactly
 * encodes piecewise-defined labels: e.g. pages 0–3 get lowercase Roman, 4+
 * get decimal arabic, etc. We flatten that into a sorted list of ranges and
 * binary-search at lookup time.
 */
internal class PageLabelTree(private val ranges: List<PageLabelRange>) {

    val isEmpty: Boolean get() = ranges.isEmpty()

    fun labelOf(pageIndex: Int): String? = rangeOf(pageIndex)?.labelFor(pageIndex)

    /** The label of the page [pageIndex] as a range that starts at it, or null when no range covers it. */
    fun rangeAt(pageIndex: Int): PageLabelRange? =
        rangeOf(pageIndex)?.let { it.copy(firstPageIndex = pageIndex, start = it.start + pageIndex - it.firstPageIndex) }

    /** The range that labels the page, or null before the first. */
    fun rangeOf(pageIndex: Int): PageLabelRange? {
        if (ranges.isEmpty()) return null
        // Find the last range whose firstPageIndex <= pageIndex.
        var lo = 0
        var hi = ranges.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (ranges[mid].firstPageIndex <= pageIndex) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ranges.getOrNull(found)
    }

    companion object {
        private const val MAX_TREE_DEPTH = 64

        /** Empty tree (used when /PageLabels is missing). */
        val EMPTY = PageLabelTree(emptyList())

        fun parse(root: PdfDictionary, refs: IndirectResolver): PageLabelTree {
            val acc = mutableListOf<PageLabelRange>()
            walk(root, refs, acc, 0, HashSet())
            acc.sortBy { it.firstPageIndex }
            return PageLabelTree(acc)
        }

        /**
         * A number tree (ISO 32000-1, 7.9.7) visits each node once, with a depth cap as a
         * backstop. A node whose /Kids listed itself recursed until the stack ran out (#964).
         */
        private fun walk(
            node: PdfDictionary,
            refs: IndirectResolver,
            out: MutableList<PageLabelRange>,
            depth: Int,
            seen: HashSet<PdfReference>,
        ) {
            if (depth > MAX_TREE_DEPTH) return
            val nums = node.getArray("Nums", refs)
            if (nums != null) {
                var i = 0
                while (i + 1 < nums.size) {
                    val key = missingAsNull { nums[i].resolve(refs) }?.asLongOrNull()?.toInt()
                    val valueDict = when (val v = nums[i + 1]) {
                        is PdfReference -> refs.resolve(v) as? PdfDictionary
                        is PdfDictionary -> v
                        else -> null
                    }
                    if (key != null && valueDict != null) {
                        out += PageLabelRange.parse(key, valueDict, refs)
                    }
                    i += 2
                }
            }
            val kids = node.getArray("Kids", refs) ?: return
            for (kid in kids) {
                if (kid is PdfReference && !seen.add(kid)) continue
                val kidDict = when (kid) {
                    is PdfReference -> refs.resolve(kid) as? PdfDictionary
                    is PdfDictionary -> kid
                    else -> null
                } ?: continue
                walk(kidDict, refs, out, depth + 1, seen)
            }
        }
    }
}

/** Convert 1..3999 to uppercase Roman. Values outside that range are formatted as decimal. */
private fun toRoman(n: Int): String {
    if (n !in 1..3999) return n.toString()
    val pairs = listOf(
        1000 to "M", 900 to "CM", 500 to "D", 400 to "CD",
        100 to "C", 90 to "XC", 50 to "L", 40 to "XL",
        10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I",
    )
    var v = n
    return buildString {
        for ((value, sym) in pairs) {
            while (v >= value) { append(sym); v -= value }
        }
    }
}

/**
 * Convert a positive integer to alphabetic labels: 1→A, 26→Z, 27→AA, 52→ZZ,
 * 53→AAA, etc. This is the PDF spec's "spreadsheet column" scheme: the
 * letter repeats `ceil(n/26)` times.
 */
private fun toLetters(n: Int, base: Char): String {
    if (n <= 0) return n.toString()
    val groupSize = 26
    val repeats = (n - 1) / groupSize + 1
    val letterIndex = (n - 1) % groupSize
    val ch = (base.code + letterIndex).toChar()
    return ch.toString().repeat(repeats)
}
