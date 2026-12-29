package io.github.yuroyami.kitepdf.epub

/**
 * Which page of a chapter shows each stretch of its text, whose characters count in the order of the
 * document. A page of running text shows one stretch. Beside a float, and in a table row that a page
 * edge splits, it can show several, with the text of other pages between them (#1475).
 */
internal class TextPages private constructor(
    /** In the order of the document. */
    private val stretches: List<Stretch>,
    /** See [startOf]. */
    private val pageStarts: IntArray,
    /** The characters of the text. They are characters, not glyphs, so a ligature or an added hyphen moves no position (#434). */
    val length: Int,
) {
    /** Text on [page] from [start] to the start of the next stretch. [inFlow] is false when floats and absolute boxes hold all of it. */
    private class Stretch(val start: Int, val page: Int, var inFlow: Boolean)

    /**
     * Where the first stretch on [page] with text in the flow starts, else its first one. A float that did
     * not fit the page before is thus not the start of a page that goes on with the text beside it. The first
     * page starts at 0, whatever it shows, and a later page only when it shows no other stretch. A page
     * without text starts where the next one with some does, else at [length], as does one past the last.
     */
    fun startOf(page: Int): Int = pageStarts.getOrElse(page) { length }

    /** The page that shows the character [offset], but the first page for 0, and the last one from [length] on. */
    fun pageOf(offset: Int): Int = when {
        offset <= 0 -> 0
        offset >= length -> pageStarts.lastIndex
        else -> stretches[stretchAt(offset)].page
    }

    /** The pages that show a character from [from] until [until], in order. */
    fun pagesOf(from: Int, until: Int): List<Int> =
        if (from >= minOf(until, length)) emptyList()
        else stretches.drop(stretchAt(from)).takeWhile { it.start < until }.map { it.page }.distinct().sorted()

    /** The last stretch that starts at [offset] or before it, else the first one. */
    private fun stretchAt(offset: Int): Int =
        (-stretches.binarySearch { if (it.start <= offset) -1 else 1 } - 2).coerceAtLeast(0)

    companion object {
        /** The stretches that the lines of [pages] show, once [Paginator] has set where the text of each block starts. */
        fun of(pages: List<PageRender>): TextPages {
            val found = ArrayList<Stretch>()
            var length = 0
            for ((p, page) in pages.withIndex()) for (line in page.lines) {
                val block = line.owner ?: continue
                if (line.sourceLength == 0) continue
                block.stretchesOf(line) { found += Stretch(it, p, block.inFlow) }
                length = maxOf(length, block.chapterOffset(line.sourceStart + line.sourceLength - 1) + 1)
            }
            found.sortBy { it.start }
            val stretches = ArrayList<Stretch>()
            for (next in found) {
                val last = stretches.lastOrNull()
                if (last?.page == next.page) last.inFlow = last.inFlow || next.inFlow else stretches += next
            }
            val pageStarts = IntArray(pages.size) { -1 }
            for (inFlow in listOf(false, true)) for (it in stretches.asReversed()) {
                // The offset 0 leads to the first page, so a later page with another stretch starts at that one.
                if (it.inFlow == inFlow && (it.start > 0 || pageStarts[it.page] < 0)) pageStarts[it.page] = it.start
            }
            var next = length
            for (p in pageStarts.indices.reversed()) if (pageStarts[p] < 0) pageStarts[p] = next else next = pageStarts[p]
            if (pageStarts.isNotEmpty()) pageStarts[0] = 0
            return TextPages(stretches, pageStarts, length)
        }
    }
}
