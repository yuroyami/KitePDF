package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.KiteTextBlock
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/**
 * What the glyphs of a run are in the text around them: the place of each character in [text], in [places], and
 * whether it runs from right to left. The glyphs of a run come from left to right, which is not the order of the
 * words in Hebrew or Arabic. The runs of one [chunk] are one line, whichever of them comes first there.
 */
internal class SvgTextOrder(private val text: KiteXmlNode.Element, private val chunk: Int, val places: IntArray, val rtl: BooleanArray) {
    val first: Int = places.min()
    val hasRtl: Boolean = rtl.any { it }

    fun sharesLine(other: SvgTextOrder): Boolean = text === other.text && chunk == other.chunk
}

/** One run of glyphs that an SVG draws, with the ids of the elements around it (#523). */
internal class SvgTextRun(
    val glyphs: List<TextGlyph>,
    val fontSize: Double,
    val textToDevice: KiteMatrix,
    val box: KiteRectangle,
    val ids: List<String>,
    /** The logical order of the glyphs, or null when they come in it. */
    val order: SvgTextOrder? = null,
) : SvgReadPart

/**
 * The text an [SvgImage] draws, in the space that [SvgImage.textContent] was given (#523).
 *
 * A line is the runs of glyphs along one baseline, as a `<text>` and its `<tspan>`s draw them,
 * with a space where the runs leave a gap. A block is the lines set one under another a line
 * apart, as a paragraph written as one `<text>` per line is. SVG has no paragraphs of its own,
 * so the lines are grouped the way a reader sees them.
 *
 * Rectangles keep the smaller y in [KiteRectangle.bottom], as [KiteStructuredText] does.
 */
public class SvgTextContent private constructor(
    /** The text, in the order the image draws it. */
    public val text: KiteStructuredText,
    private val lineRuns: List<List<SvgTextRun>>,
    private val idBoxes: Map<String, KiteRectangle>,
) {
    /**
     * Where the element with [id] is: one rectangle per line of the text inside it, or the box of
     * what it draws when it draws no text. Empty when no element with that id draws anything.
     */
    public fun rectsOf(id: String): List<KiteRectangle> {
        val rects = lineRuns.mapNotNull { runs ->
            runs.filter { id in it.ids }.map { it.box }.reduceOrNull { a, b -> a.union(b) }
        }
        return rects.ifEmpty { listOfNotNull(idBoxes[id]) }
    }

    /** One run placed on its line: where its text-space x lands along the line and across it. */
    private class Placed(val run: SvgTextRun) {
        private val m = run.textToDevice

        /** A run that goes more up or down than across is a vertical line. */
        val vertical = abs(m.b) > abs(m.a)

        /** Which way the text runs along its line, and which way the next line lies across it. */
        val dir = if (vertical) sign(m.b) else sign(m.a)
        val down = if (vertical) sign(-m.c) else sign(-m.d)

        /** The em, in the device space. */
        val size = run.fontSize * hypot(m.c, m.d)

        fun along(x: Double) = if (vertical) m.b * x + m.f else m.a * x + m.e
        fun across(x: Double) = if (vertical) m.a * x + m.e else m.b * x + m.f
    }

    private class Line(first: Placed) {
        val vertical = first.vertical
        val dir = first.dir
        val down = first.down
        val size = first.size
        val startAcross = first.across(0.0)
        var endAcross = startAcross
        var end = first.along(0.0)

        /** The side of the line where it starts to be seen, while [end] is the other one. */
        private var near = end
        val runs = ArrayList<SvgTextRun>()
        val chars = StringBuilder()
        val starts = ArrayList<Double>()
        val ends = ArrayList<Double>()

        /** Spaces fold to one, and a line starts with none. */
        fun add(c: Char, start: Double, stop: Double) {
            val space = c.isWhitespace()
            if (space && (chars.isEmpty() || chars.last() == ' ')) return
            chars.append(if (space) ' ' else c)
            starts += start
            ends += stop
        }

        fun continues(p: Placed): Boolean {
            if (p.vertical != vertical || p.dir != dir) return false
            val em = minOf(size, p.size)
            if (abs(p.across(0.0) - endAcross) > 0.25 * em) return false
            return follows(p) || (p.along(0.0) - end) * dir > -0.5 * em
        }

        /** Whether [p] is in one text chunk with the last run, and one of the two runs from right to left, so that it may stand before it. */
        private fun follows(p: Placed): Boolean {
            val before = runs.lastOrNull()?.order ?: return false
            val order = p.run.order ?: return false
            return order.sharesLine(before) && (order.hasRtl || before.hasRtl)
        }

        fun take(p: Placed) {
            val em = minOf(size, p.size)
            val edges = DoubleArray(p.run.glyphs.size + 1)
            for ((i, g) in p.run.glyphs.withIndex()) edges[i + 1] = edges[i] + g.advanceWidth * p.run.fontSize / 1000.0 + g.advanceAdjust
            val pen = edges.last()
            val behind = follows(p) && (p.along(pen) - near) * dir <= 0.0
            // The gap to a run that stands before the line so far is on the other side of it.
            val gap = if (behind) (near - p.along(pen)) * dir else (p.along(0.0) - end) * dir
            if (runs.isNotEmpty() && gap > 0.2 * em) if (behind) add(' ', near, p.along(pen)) else add(' ', end, p.along(0.0))
            runs += p.run
            // The characters in the order in which a reader has them.
            val order = p.run.order?.takeIf { it.hasRtl }
            val glyphs = if (order == null) p.run.glyphs.indices.toList() else p.run.glyphs.indices.sortedBy { order.places[it] }
            for (i in glyphs) {
                val t = p.run.glyphs[i].text
                val from = if (order?.rtl?.get(i) == true) edges[i + 1] else edges[i]
                val advance = edges[i] + edges[i + 1] - 2 * from
                for (k in t.indices) add(t[k], p.along(from + advance * k / t.length), p.along(from + advance * (k + 1) / t.length))
            }
            near = if (runs.size == 1 || (p.along(0.0) - near) * dir < 0.0) p.along(0.0) else near
            end = if (order == null && !behind || (p.along(pen) - end) * dir > 0.0) p.along(pen) else end
            endAcross = p.across(pen)
        }

        /** The line, without the spaces it ends with, or null when it holds no text. */
        fun build(): KiteTextLine? {
            while (chars.isNotEmpty() && chars.last() == ' ') {
                chars.setLength(chars.length - 1)
                starts.removeAt(starts.lastIndex)
                ends.removeAt(ends.lastIndex)
            }
            if (chars.isEmpty()) return null
            val edges = DoubleArray(chars.length + 1) { if (it < starts.size) starts[it] else ends.last() }
            val bounds = runs.map { it.box }.reduce { a, b -> a.union(b) }
            return KiteTextLine(chars.toString(), bounds, edges, vertical)
        }

        /** Whether [next] is the line under this one in one paragraph. */
        fun joins(next: Line): Boolean {
            if (next.vertical != vertical || next.dir != dir || next.down != down) return false
            val em = minOf(size, next.size)
            if (maxOf(size, next.size) > 1.5 * em) return false
            val step = (next.startAcross - startAcross) * down
            if (step < 0.5 * em || step > 2.0 * em) return false
            val a0 = minOf(starts.first(), ends.last())
            val a1 = maxOf(starts.first(), ends.last())
            val b0 = minOf(next.starts.first(), next.ends.last())
            val b1 = maxOf(next.starts.first(), next.ends.last())
            return minOf(a1, b1) - maxOf(a0, b0) > -em
        }
    }

    internal companion object {
        fun of(pass: SvgLinkCanvas): SvgTextContent {
            val blocks = blocksOf(pass.texts)
            return SvgTextContent(KiteStructuredText(blocks.map { it.first }), blocks.flatMap { it.second }, pass.ids)
        }

        /** The blocks that [runs] make, each with the runs of its lines. */
        fun blocksOf(runs: List<SvgTextRun>): List<Pair<KiteTextBlock, List<List<SvgTextRun>>>> {
            val lines = ArrayList<Line>()
            for (run in runs) {
                val p = Placed(run)
                val last = lines.lastOrNull()
                if (last != null && last.continues(p)) last.take(p) else lines += Line(p).also { it.take(p) }
            }
            val built = lines.mapNotNull { line -> line.build()?.let { line to it } }
            val blocks = ArrayList<ArrayList<Pair<Line, KiteTextLine>>>()
            for ((i, pair) in built.withIndex()) {
                if (i == 0 || !built[i - 1].first.joins(pair.first)) blocks += ArrayList<Pair<Line, KiteTextLine>>()
                blocks.last() += pair
            }
            return blocks.map { block -> KiteTextBlock(block.map { it.second }) to block.map { it.first.runs } }
        }
    }
}
