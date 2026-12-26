package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.KiteTextBlock
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.abs
import kotlin.math.floor

/**
 * The text of one `Glyphs` element as a [line] of its own, with where it stands, in display space.
 *
 * @property from where its first letter starts along the line: x, or y for a line that runs down or up the page.
 * @property to where its last letter ends.
 * @property baseline the place of its baseline across the line.
 * @property size the font size.
 * @property down 1 when the line below it has a larger [baseline], -1 when a smaller one, and 0 for text at a slant,
 * which joins no other.
 */
internal class XpsPlacedRun(val line: KiteTextLine, val from: Double, val to: Double, val baseline: Double, val size: Double, val down: Int) {
    val low: Double get() = minOf(from, to)
    val high: Double get() = maxOf(from, to)
    val backwards: Boolean get() = to < from
}

/**
 * Joins the runs of a page into lines and paragraphs, since a producer starts a new `Glyphs` element at each
 * change of font, colour or size, and some do it at each word or kerned pair (ECMA-388, 12.1; #1145).
 */
internal object XpsTextLines {

    /** The [runs] that stand on one baseline. */
    class Line(first: XpsPlacedRun, at: Int) {
        val runs = arrayListOf(first)
        val baseline = first.baseline
        val vertical = first.line.vertical
        val down = first.down
        var size = first.size
        var low = first.low
        var high = first.high
        /** Which run of the page came last into the line. */
        var lastAt = at

        /** Whether [run], number [at] of the page, goes on this line: it has the baseline, and it stands beside what is there. */
        fun takes(run: XpsPlacedRun, at: Int): Boolean {
            if (run.line.vertical != vertical || run.down != down) return false
            if (abs(run.baseline - baseline) > slack(size)) return false
            val em = maxOf(size, run.size)
            // The next column stands on the same baseline, so a run that did not follow the line has to be close.
            val reach = em * if (at == lastAt + 1) 4.0 else 1.0
            if (run.low > high + reach || run.high < low - reach) return false
            // Text over text, such as a shadow, is no part of the line.
            if (run.low >= high - em * 0.5 || run.high <= low + em * 0.5) return true
            return runs.takeLast(LOOK_BACK).none { minOf(it.high, run.high) - maxOf(it.low, run.low) > em * 0.5 }
        }

        fun add(run: XpsPlacedRun, at: Int) {
            runs += run
            size = maxOf(size, run.size)
            low = minOf(low, run.low)
            high = maxOf(high, run.high)
            lastAt = at
        }

        /** The runs in the order that they are read. */
        private fun inOrder(): List<XpsPlacedRun> {
            if (runs.size == 1) return runs
            val letters = runs.sumOf { if (it.backwards) -it.line.text.length else it.line.text.length }
            val sorted = runs.sortedBy { it.low + it.high }
            val base = if (letters < 0) sorted.asReversed() else sorted
            // Neighbours that run against the line, such as Latin words in Arabic, are read from their own end.
            val out = ArrayList<XpsPlacedRun>(base.size)
            var i = 0
            while (i < base.size) {
                var end = i + 1
                if (base[i].backwards != (letters < 0)) while (end < base.size && base[end].backwards != (letters < 0)) end++
                out += if (end > i + 1) base.subList(i, end).asReversed() else base.subList(i, end)
                i = end
            }
            return out
        }

        fun join(): KiteTextLine {
            val ordered = inOrder()
            if (ordered.size == 1) return ordered[0].line
            val text = StringBuilder()
            val edges = ArrayList<Double>()
            var before: XpsPlacedRun? = null
            for (run in ordered) {
                if (before != null) {
                    // What is empty between the two, whichever way they run.
                    val gap = maxOf(run.low - before.high, before.low - run.high)
                    if (gap > maxOf(SPACE_MIN, minOf(before.size, run.size) * 0.1) && !text.last().isWhitespace() && !run.line.text.first().isWhitespace()) {
                        text.append(' ')
                        edges += before.to
                    }
                }
                text.append(run.line.text)
                for (i in run.line.text.indices) edges += run.line.charEdges[i]
                before = run
            }
            edges += ordered.last().to
            val bounds = ordered.map { it.line.bounds }.reduce(KiteRectangle::union)
            return KiteTextLine(text.toString(), bounds, edges.toDoubleArray(), vertical)
        }

        /** Whether [next] is the line below this one in a paragraph: less than a line away, and over or under it. */
        fun leadsTo(next: Line): Boolean {
            if (next.vertical != vertical || next.down != down || down == 0) return false
            val step = (next.baseline - baseline) * down
            // The ascent and the descent of a line are together about its font size.
            return step > 0 && step <= size * 0.2 + next.size * 0.8 + maxOf(size, next.size) && next.low < high && next.high > low
        }
    }

    /** [runs] as the text of a page. */
    fun group(runs: List<XpsPlacedRun>): KiteStructuredText =
        KiteStructuredText(blocks(runs).map { block -> KiteTextBlock(block.map { it.join() }) })

    /** The lines that [runs] make, by the paragraph they are in. */
    fun blocks(runs: List<XpsPlacedRun>): List<List<Line>> {
        val lines = ArrayList<Line>()
        // The lines by their baseline, in steps of a point.
        val places = HashMap<Long, ArrayList<Line>>()
        for ((at, run) in runs.withIndex()) {
            if (run.down == 0 || !run.baseline.isFinite()) { lines += Line(run, at); continue }
            val last = lines.lastOrNull()
            val slack = slack(run.size)
            val line = last?.takeIf { it.takes(run, at) }
                ?: (floor(run.baseline - slack).toLong()..floor(run.baseline + slack).toLong()).firstNotNullOfOrNull { place ->
                    places[place]?.takeLast(LOOK_BACK)?.lastOrNull { it.takes(run, at) }
                }
            if (line != null) line.add(run, at)
            else Line(run, at).let { lines += it; places.getOrPut(floor(run.baseline).toLong()) { ArrayList() } += it }
        }
        val blocks = ArrayList<List<Line>>()
        var block = ArrayList<Line>()
        var before: Line? = null
        for (line in lines) {
            if (before != null && !before.leadsTo(line)) {
                blocks.add(block)
                block = ArrayList()
            }
            block += line
            before = line
        }
        if (block.isNotEmpty()) blocks.add(block)
        return blocks
    }

    /** How far the baselines of one line of the font size [size] may stand apart, in points: a file can give any size, and each point is a place to look at. */
    private fun slack(size: Double): Double = (size * 0.05).coerceIn(0.5, 4.0)

    /** The smallest gap that reads as a space, in points, so kerning gives none. */
    private const val SPACE_MIN = 0.25

    /** How many lines of one height and how many runs of a line are looked at, which bounds a hostile page. */
    private const val LOOK_BACK = 64
}
