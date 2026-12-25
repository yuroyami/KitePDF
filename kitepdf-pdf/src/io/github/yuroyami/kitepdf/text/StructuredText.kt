package io.github.yuroyami.kitepdf.text

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import io.github.yuroyami.kitepdf.render.PageRenderer
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor

/**
 * Structured text: `pageGlyphs → spans → lines → blocks` (ISO 32000-1
 * §14.8 is the spec basis; MuPDF's `fz_stext_page` is the architectural
 * reference).
 *
 * The renderer text-state-machine already knows how to turn `Tj`/`TJ` plus
 * the text-matrix stack into positioned glyph runs. We hijack it: a
 * recording canvas captures every `drawText` call, then a layout pass
 * clusters those positioned spans into reading order.
 *
 * Use this when:
 *  - you want copy/paste-quality text (preserves spacing, line breaks)
 *  - you need to highlight/search a region of the page
 *  - you need geometric data alongside the text (positions, fonts)
 *
 * For a raw concatenated string, [PdfPage.extractText] is still simpler
 * and cheaper.
 */
public data class PdfStructuredText(
    val pageWidth: Double,
    val pageHeight: Double,
    val blocks: List<PdfTextBlock>,
) {
    /** Flattened plain text. Paragraph breaks become `\n\n`, line breaks `\n`. */
    val plainText: String by lazy {
        blocks.joinToString(separator = "\n\n") { block ->
            block.lines.joinToString(separator = "\n") { it.text }
        }
    }

    /** Every text run in reading order. */
    val spans: List<PdfTextSpan> get() = blocks.flatMap { it.lines.flatMap { l -> l.spans } }
}

/**
 * One paragraph-ish chunk: a vertical run of lines with no big gap.
 * Block boundaries fall where vertical spacing exceeds [GAP_TO_NEW_BLOCK]
 * × the median line height. It is a heuristic, not authoritative, but matches
 * what readers consider "paragraph breaks" in the absence of structure
 * tagging.
 */
public data class PdfTextBlock(
    val bounds: KiteRectangle,
    val lines: List<PdfTextLine>,
)

/**
 * One line of text: spans sharing a baseline, within a small Y slack
 * ([StructuredTextTuning.Y_CLUSTER_TOL] × font size, floored at
 * [StructuredTextTuning.Y_CLUSTER_TOL_MIN_PT]). Spans are stored
 * left-to-right. A column of vertical text (ISO 32000-1, 9.7.4.3) is a line
 * too: its spans run down the page and are stored top to bottom. A line that
 * stands on its head or runs up the page keeps its spans in the order it reads.
 */
public data class PdfTextLine(
    val bounds: KiteRectangle,
    val spans: List<PdfTextSpan>,
) {
    val text: String by lazy {
        val spans = upright().spans
        val down = spans.isNotEmpty() && spans.all { it.runsDown }
        val sb = StringBuilder()
        var prevSpan: PdfTextSpan? = null
        for (s in spans) {
            // Insert a synthesised space if there's a visible gap between spans
            // that the source didn't explicitly mark.
            val prev = prevSpan
            if (prev != null) {
                val gap = prev.gapTo(s, down)
                val threshold = kotlin.math.max(
                    StructuredTextTuning.SPACE_GAP_MIN_PT,
                    prev.fontSize * StructuredTextTuning.SPACE_GAP,
                )
                if (gap > threshold && sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
            }
            sb.append(s.visualText)
            prevSpan = s
        }
        // A right-to-left line stands in visual order; it reads in logical order (#913).
        LogicalOrder.fromVisual(sb.toString().trimEnd())
    }
}

/** Whether the spans of this line are turned by a half turn or run up the page. */
internal val PdfTextLine.isFlipped: Boolean get() = spans.isNotEmpty() && spans.all { it.isFlipped }

/** This line, or after a half turn of the page when it [isFlipped], so that its text runs right or down. */
internal fun PdfTextLine.upright(): PdfTextLine = if (isFlipped) flipped() else this

internal fun PdfTextLine.flipped(): PdfTextLine = PdfTextLine(bounds.flipped(), spans.map { it.flipped() })

/**
 * One renderer-`drawText` worth of glyphs that share font, size, and
 * baseline. Position is the device-space origin (where the baseline
 * starts).
 */
public data class PdfTextSpan(
    val text: String,
    val fontSpec: FontSpec,
    /**
     * Effective font size in points: the `Tf` size times the text-matrix
     * scale. Producers that set `Tf` to 1 and scale via `Tm` report the
     * rendered size here, not 1.0.
     */
    val fontSize: Double,
    /** Baseline-space origin in PDF user units. */
    val origin: Pair<Double, Double>,
    /** Approximate bounding box (baseline + ascender heuristic). */
    val bounds: KiteRectangle,
    /**
     * `text.length + 1` user-space baseline points: entry `i` is where char
     * `i` starts, the last entry where the run ends. A multi-char glyph
     * (ligature) splits its advance evenly across its chars. Null when the
     * producer didn't record geometry (the [KiteTextAdapter] falls back to
     * an even split of [bounds]).
     */
    val charEdgePoints: List<Pair<Double, Double>>? = null,
) {
    /**
     * How far the text rise lifts [origin] off the baseline of the line (ISO 32000-1, 9.3.7). A shaped
     * line sets one for each letter that a font places higher, so lines go by [baseline] (#1134).
     */
    internal var lift: Pair<Double, Double> = 0.0 to 0.0

    /** The height of the baseline on the page, without the rise. */
    internal val baseline: Double get() = origin.second - lift.second
}

/**
 * True when the glyphs of this horizontal span stand right to left, as a producer that writes
 * right-to-left text in logical order places them. Its text then reads in logical order already,
 * and [visualText] turns it into the left-to-right order of the page that a line puts together.
 */
internal val PdfTextSpan.runsLeft: Boolean
    get() {
        if (isFlipped) return false
        val edges = charEdgePoints ?: return false
        val dx = edges.last().first - edges.first().first
        val dy = edges.last().second - edges.first().second
        return dx < 0.0 && -dx > kotlin.math.abs(dy)
    }

/**
 * Whether the glyphs of this span stand on their heads, or its baseline runs up the page. A half turn
 * makes such a span run right or down, so the same clustering serves all four quarter turns (#1126).
 *
 * The letters stand above their baseline by the box that [TextCollectorCanvas.TextRun.toSpan] builds,
 * four fifths of an em over it and one below. That tells a turned line from right-to-left text.
 */
internal val PdfTextSpan.isFlipped: Boolean
    get() {
        val edges = charEdgePoints ?: return false
        val (x0, y0) = edges.first()
        val (x1, y1) = edges.last()
        val dx = x1 - x0
        val dy = y1 - y0
        return if (kotlin.math.abs(dy) > kotlin.math.abs(dx)) dy > 0.0 && x0 + x1 > bounds.left + bounds.right
        else dx < 0.0 && y0 + y1 > bounds.bottom + bounds.top
    }

/** This span after a half turn of the page about its origin. */
internal fun PdfTextSpan.flipped(): PdfTextSpan = copy(
    origin = -origin.first to -origin.second,
    bounds = bounds.flipped(),
    charEdgePoints = charEdgePoints?.map { (x, y) -> -x to -y },
).also { it.lift = -lift.first to -lift.second }

private fun KiteRectangle.flipped() = KiteRectangle(-right, -top, -left, -bottom)

/** The angle in radians, up to an eighth of a turn, by which the baseline leans off the nearest quarter turn, or null without one. */
internal val PdfTextSpan.skew: Double?
    get() {
        val edges = charEdgePoints ?: return null
        val dx = edges.last().first - edges.first().first
        val dy = edges.last().second - edges.first().second
        if (dx == 0.0 && dy == 0.0) return null
        val quarter = kotlin.math.PI / 2
        val angle = kotlin.math.atan2(dy, dx)
        return angle - kotlin.math.round(angle / quarter) * quarter
    }

/** The room between this span and [next], which stands right of it or, when they run [down] the page, below it. */
internal fun PdfTextSpan.gapTo(next: PdfTextSpan, down: Boolean): Double {
    val plain = if (down) bounds.bottom - next.bounds.top else next.bounds.left - bounds.right
    val skew = skew ?: return plain
    if (kotlin.math.abs(skew) < StructuredTextTuning.LEVEL) return plain
    // On a leaning baseline the boxes of the spans reach into each other, so measure along it (#1139).
    val mine = charEdgePoints ?: return plain
    val others = next.charEdgePoints ?: return plain
    val ux = if (down) kotlin.math.sin(skew) else kotlin.math.cos(skew)
    val uy = if (down) -kotlin.math.cos(skew) else kotlin.math.sin(skew)
    fun along(p: Pair<Double, Double>) = p.first * ux + p.second * uy
    return minOf(along(others.first()), along(others.last())) - maxOf(along(mine.first()), along(mine.last()))
}

/** The span's text as its glyphs stand on the page, left to right (#913). */
internal val PdfTextSpan.visualText: String get() = if (runsLeft) text.reversed() else text

/**
 * True when this span's baseline runs down the page: vertical writing, or text
 * turned a quarter turn clockwise. Such spans stack into columns, not lines.
 */
internal val PdfTextSpan.runsDown: Boolean
    get() {
        val edges = charEdgePoints ?: return false
        val dx = edges.last().first - edges.first().first
        val dy = edges.last().second - edges.first().second
        return dy < 0.0 && -dy > kotlin.math.abs(dx)
    }

/**
 * Tunables for the structured-text clustering pass. PDF text has no
 * inherent line/paragraph notion. These heuristics work well for the
 * common case (running text in horizontal writing mode) and degrade
 * gracefully for headings, tabular data, and rotated runs.
 */
internal object StructuredTextTuning {
    /**
     * Y-position tolerance (× font size) under which spans are considered the
     * same line, floored at [Y_CLUSTER_TOL_MIN_PT]. A line is a shared
     * BASELINE, so this is a small slack for numeric jitter, not a fraction of
     * the line height: dense layouts (charts, tables) put distinct rows less
     * than 1.5pt apart, and fonts with padded em boxes make any generous
     * size-scaled tolerance swallow them (#23).
     */
    const val Y_CLUSTER_TOL = 0.05

    /** Floor for the Y tolerance, in points, so tiny sizes keep some slack. */
    const val Y_CLUSTER_TOL_MIN_PT = 0.5

    /**
     * Gap (× font size) between spans above which a word space is synthesised,
     * floored at [SPACE_GAP_MIN_PT]. Word gaps in dense small text run well
     * under a quarter em when the font pads its em box (the #23 family);
     * calibrated against mutool on normal documents and against 0.7.0 output
     * on charts, where the zero-error zone is 0.05-0.12.
     */
    const val SPACE_GAP = 0.10

    /** Floor for the space gap, in points, so kerning slivers never space. */
    const val SPACE_GAP_MIN_PT = 0.25

    /**
     * Vertical gap (× median line height) above which we open a new block.
     * 1.0 means "more than one full line of empty space". Empirically this is a
     * solid paragraph-break indicator for running text.
     */
    const val GAP_TO_NEW_BLOCK = 1.0

    /**
     * The widest gap (× median line height) that counts as the line spacing of a page when most of its
     * lines stand that far apart. Double spacing leaves about 1.3.
     */
    const val WIDEST_LINE_SPACING = 2.0

    /** How far two gaps (× median line height) differ and still are one line spacing. */
    const val SPACING_TOL = 0.05

    /** The largest size of a superscript or subscript, as a part of the size of the text it stands by. */
    const val SCRIPT_SIZE = 0.85

    /** The smallest size of a script, in the same measure. An initial over two lines is 2.7 times its text. */
    const val SCRIPT_SIZE_MIN = 0.45

    /**
     * The most letters of a script of several words when text starts above and below the end of its base,
     * and the most of one without a word gap, as a line of Chinese has none.
     */
    const val SCRIPT_LETTERS = 8
    const val SCRIPT_WORD = 24

    /** How far the baseline of a script lies from that of its text, at most, in ems of the text. */
    const val SCRIPT_SHIFT = 0.6

    /** How far a script stands from the text before it, at most, in ems of the text. */
    const val SCRIPT_GAP = 0.15

    /** The skew in radians, a hundredth of a degree, under which a baseline counts as level. */
    const val LEVEL = 0.00017

    /** Skews that lie less than this apart, a quarter of a degree in radians, belong to one tilted text. */
    const val SKEW_STEP = 0.0044

    /**
     * The narrowest gutter between two columns of text, in ems of the larger text beside it. A word
     * gap of justified text stays under it. An initial, so many times the size of the text of the page
     * at least, counts with the size of that text.
     */
    const val GUTTER = 1.0
    const val INITIAL_SIZE = 1.9

    /**
     * What tells columns of running text from the cells of a table: at least this many lines on both sides
     * of the gutter, which on average hold this many words and are this many ems wide.
     */
    const val COLUMN_LINES = 3
    const val COLUMN_WORDS = 4
    const val COLUMN_WIDTH = 9.0

    /** A line under this part of the usual width of its column, such as a page number, does not count for the average. */
    const val COLUMN_STUB = 0.25

    /** How often the content may go from one column to the other, and how many gutters a region tries, the widest first. */
    const val COLUMN_CHANGES = 2
    const val GUTTERS_TRIED = 3

    /**
     * X tolerance (× font size) under which spans that run down the page share a
     * column. A column is a shared centre line, and the next column sits a full
     * em or more away, so a quarter em absorbs glyphs that sit off the line.
     */
    const val COLUMN_X_TOL = 0.25
}

/**
 * One-shot extractor: runs the PageRenderer text-state-machine against a
 * recording canvas and clusters the captured runs.
 */
internal object StructuredTextExtractor {

    fun extract(page: PdfPage): PdfStructuredText {
        val collector = TextCollectorCanvas()
        val renderer = PageRenderer(collector, accessDocument(page))
        collector.actualText = { renderer.currentActualText }
        collector.rise = { renderer.currentRise }
        renderer.render(page, KiteMatrix.IDENTITY)

        // A label drawn twice in one place, such as a fake bold, reads once (#642, #643).
        val spans = RedrawnText.drop(withActualText(collector.runs)).mapNotNull { it.toSpan() }
        if (spans.isEmpty()) {
            return PdfStructuredText(page.width, page.height, emptyList())
        }

        // Text that stands on its head or runs up the page clusters after a half turn (#1126).
        val (flipped, plain) = spans.partition { it.isFlipped }
        val turned = cluster(flipped.map { it.flipped() }).map { block -> finishBlock(block.lines.map { it.flipped() }) }
        return PdfStructuredText(page.width, page.height, mergeByTop(cluster(plain), turned))
    }

    /** Clusters [spans] by the lean of their baselines, so the lines of a tilted scan stay whole (#1139). */
    private fun cluster(spans: List<PdfTextSpan>): List<PdfTextBlock> {
        var out = emptyList<PdfTextBlock>()
        for ((skew, group) in bySkew(spans)) {
            out = mergeByTop(out, if (skew == 0.0) clusterLevel(group) else clusterTilted(group, skew))
        }
        return out
    }

    /** [spans] grouped by [PdfTextSpan.skew], each group with the skew that the middle of its text has. */
    private fun bySkew(spans: List<PdfTextSpan>): List<Pair<Double, List<PdfTextSpan>>> {
        val skews = spans.map { it.skew ?: 0.0 }
        if (skews.all { kotlin.math.abs(it) < StructuredTextTuning.LEVEL }) return listOf(0.0 to spans)
        val order = spans.indices.sortedBy { skews[it] }
        val out = ArrayList<Pair<Double, List<PdfTextSpan>>>()
        var from = 0
        for (k in 1..order.size) {
            if (k < order.size && skews[order[k]] - skews[order[k - 1]] <= StructuredTextTuning.SKEW_STEP) continue
            val group = order.subList(from, k)
            var half = group.sumOf { spans[it].text.length } / 2
            val middle = group.first { half -= spans[it].text.length; half < 0 || it == group.last() }
            val skew = skews[middle].let { if (kotlin.math.abs(it) < StructuredTextTuning.LEVEL) 0.0 else it }
            out += skew to group.sorted().map { spans[it] }
            from = k
        }
        return out
    }

    /** Clusters [spans] as they stand after a turn by -[skew], which makes their baselines level. */
    private fun clusterTilted(spans: List<PdfTextSpan>, skew: Double): List<PdfTextBlock> {
        val cos = kotlin.math.cos(skew)
        val sin = kotlin.math.sin(skew)
        fun turn(p: Pair<Double, Double>) = p.first * cos + p.second * sin to p.second * cos - p.first * sin
        val sources = HashMap<PdfTextSpan, PdfTextSpan>()
        val level = spans.map { s ->
            // The bounds are the hull of a leaning box, whose own sides follow from the sides of the hull.
            val w = s.bounds.width
            val h = s.bounds.height
            val lean = kotlin.math.abs(sin)
            val scale = maxOf(cos * cos - sin * sin, 0.1)
            val halfWidth = maxOf(w * cos - h * lean, 0.0) / scale / 2
            val halfHeight = maxOf(h * cos - w * lean, 0.0) / scale / 2
            val (x, y) = turn((s.bounds.left + s.bounds.right) / 2 to (s.bounds.bottom + s.bounds.top) / 2)
            s.copy(
                origin = turn(s.origin),
                bounds = KiteRectangle(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight),
                charEdgePoints = s.charEdgePoints?.map(::turn),
            ).also { it.lift = turn(s.lift); sources[it] = s }
        }
        return clusterLevel(level).map { block ->
            finishBlock(block.lines.map { line -> line.spans.map { sources.getValue(it) }.let { PdfTextLine(hull(it.map { s -> s.bounds }), it) } })
        }
    }

    private fun clusterLevel(spans: List<PdfTextSpan>): List<PdfTextBlock> {
        // Spans that run down the page, such as vertical CJK text, stack into columns.
        val (down, across) = spans.partition { it.runsDown }
        val lines = joinScripts(clusterLines(across))
        val order = HashMap<Pair<Double, Double>, Int>()
        for ((i, s) in across.withIndex()) order[s.origin] = i
        return mergeByTop(splitColumns(lines, order, bodySize(across)).flatMap { clusterBlocks(it) }, clusterColumnBlocks(clusterColumns(down)))
    }

    /** The size that most characters of [spans] have. */
    private fun bodySize(spans: List<PdfTextSpan>): Double {
        val counts = HashMap<Double, Int>()
        for (s in spans) counts[s.fontSize] = (counts[s.fontSize] ?: 0) + s.text.length
        return counts.maxByOrNull { it.value }?.key ?: 0.0
    }

    /**
     * Cuts [lines], in order from the top, where columns of running text start and end, and gives each
     * column on its own, in reading order (#1141). A gutter is a strip that stays empty over several
     * lines with running text on both sides, as [parts] tests it. The rows of a table have such strips
     * too, but the page draws them row by row, while it draws one column after the other. [order] is
     * the place of each span in the content, by its origin, and [body] the size of the text of the page.
     */
    private fun splitColumns(lines: List<PdfTextLine>, order: Map<Pair<Double, Double>, Int>, body: Double): List<List<PdfTextLine>> {
        if (lines.size < StructuredTextTuning.COLUMN_LINES) return listOf(lines)
        // The spans of a table row stand together in the content, so a gap inside one is no gutter.
        val free = lines.map { line ->
            val places = line.spans.mapNotNull { order[it.origin] }
            FreeSpace.of(line, isRow = places.isNotEmpty() && places.max() - places.min() < line.spans.size, body)
        }
        val out = ArrayList<List<PdfTextLine>>()
        var whole = 0
        var i = 0
        while (i < lines.size) {
            // Take lines for as long as a strip stays empty in all of them.
            var end = i + 1
            var held = free[i]
            while (end < lines.size) {
                val left = held.cut(free[end])
                if (!left.inside) break
                held = left
                end++
            }
            val region = lines.subList(i, end)
            val sides = if (region.size < StructuredTextTuning.COLUMN_LINES) null else held.strips().sortedBy { it.first - it.second }
                .take(StructuredTextTuning.GUTTERS_TRIED).firstNotNullOfOrNull { parts(region, it, order) }
            if (sides != null) {
                if (i > whole) out += lines.subList(whole, i)
                for (side in sides) out += splitColumns(side, order, body)
                whole = end
            }
            i = end
        }
        if (whole < lines.size) out += lines.subList(whole, lines.size)
        return out
    }

    /**
     * What the text of one or more lines leaves empty, from the left: place `k` goes from [from] to [to],
     * with text of the size [room] beside it. The first and the last one have no text on their far side.
     */
    private class FreeSpace(private val from: DoubleArray, private val to: DoubleArray, private val room: DoubleArray) {
        /** Whether one of the places has text on both sides. */
        val inside: Boolean get() = from.indices.any { it.isGutter() }

        private fun Int.isGutter() = from[this] != Double.NEGATIVE_INFINITY && to[this] != Double.POSITIVE_INFINITY

        fun strips(): List<Pair<Double, Double>> = from.indices.filter { it.isGutter() }.map { from[it] to to[it] }

        /** The places that both this and [other] leave empty. */
        fun cut(other: FreeSpace): FreeSpace {
            val out = Builder(from.size + 2)
            var i = 0
            var j = 0
            while (i < from.size && j < other.from.size) {
                out.add(maxOf(from[i], other.from[j]), minOf(to[i], other.to[j]), maxOf(room[i], other.room[j]))
                if (to[i] < other.to[j]) i++ else j++
            }
            return out.build()
        }

        private class Builder(size: Int) {
            private val from = ArrayList<Double>(size)
            private val to = ArrayList<Double>(size)
            private val room = ArrayList<Double>(size)

            fun add(a: Double, b: Double, size: Double) {
                if (b - a < size * StructuredTextTuning.GUTTER || b <= a) return
                from += a; to += b; room += size
            }

            fun build() = FreeSpace(from.toDoubleArray(), to.toDoubleArray(), room.toDoubleArray())
        }

        companion object {
            private fun room(size: Double, body: Double) = if (size >= body * StructuredTextTuning.INITIAL_SIZE) body else size

            /** What [line] leaves empty, only on its two sides when it [isRow]. */
            fun of(line: PdfTextLine, isRow: Boolean, body: Double): FreeSpace {
                val out = Builder(line.spans.size + 1)
                var right = Double.NEGATIVE_INFINITY
                var size = 0.0
                // The spans of a line stand from left to right.
                for (s in line.spans) {
                    if (s.text.isBlank()) continue
                    if (right == Double.NEGATIVE_INFINITY) out.add(right, s.bounds.left, 0.0)
                    else if (!isRow) out.add(right, s.bounds.left, maxOf(room(size, body), room(s.fontSize, body)))
                    if (s.bounds.right > right) { right = s.bounds.right; size = s.fontSize }
                }
                out.add(right, Double.POSITIVE_INFINITY, 0.0)
                return out.build()
            }
        }
    }

    /** The two sides of [strip] in reading order, or null when one of them is no column of running text. */
    private fun parts(lines: List<PdfTextLine>, strip: Pair<Double, Double>, order: Map<Pair<Double, Double>, Int>): List<List<PdfTextLine>>? {
        val middle = (strip.first + strip.second) / 2
        fun isLeft(s: PdfTextSpan) = (s.bounds.left + s.bounds.right) / 2 < middle
        // Two columns change sides once in the content, and a footnote or a figure twice more. Cells of several lines do at each row.
        val sided = lines.flatMap { it.spans }.filter { it.text.isNotBlank() }.map { (order[it.origin] ?: 0) to isLeft(it) }.sortedBy { it.first }
        val changes = (1 until sided.size).count { sided[it].second != sided[it - 1].second }
        if (changes > StructuredTextTuning.COLUMN_CHANGES + lines.size / 20) return null
        fun side(left: Boolean) = lines.mapNotNull { line ->
            line.spans.filter { isLeft(it) == left }
                .takeIf { spans -> spans.any { it.text.isNotBlank() } }?.let { finishLine(it.toMutableList()) }
        }
        val left = side(true)
        val right = side(false)
        if (!isRunningText(left) || !isRunningText(right)) return null
        // A page of right-to-left text starts with its right column.
        fun rightToLeft(line: PdfTextLine) = line.spans.any { s -> s.text.any { it in '\u0590'..'\u08FF' || it in '\uFB1D'..'\uFEFC' } }
        return if (lines.count(::rightToLeft) * 2 > lines.size) listOf(right, left) else listOf(left, right)
    }

    private fun isRunningText(lines: List<PdfTextLine>): Boolean {
        if (lines.size < StructuredTextTuning.COLUMN_LINES) return false
        val stub = lines.map { it.bounds.width }.sorted()[lines.size / 2] * StructuredTextTuning.COLUMN_STUB
        val full = lines.filter { it.bounds.width >= stub }
        val ems = full.sumOf { it.bounds.width / it.spans.maxOf { s -> s.fontSize } }
        if (ems < full.size * StructuredTextTuning.COLUMN_WIDTH) return false
        // Chinese and Japanese put no space between words: two characters count as one.
        val words = full.sumOf { line ->
            val text = line.text
            maxOf(text.split(' ').count { it.isNotEmpty() }, text.count { it in '\u3040'..'\u9FFF' } / 2)
        }
        return words >= full.size * StructuredTextTuning.COLUMN_WORDS
    }

    /**
     * The runs drawn inside one `/ActualText` sequence read as its text (ISO 32000-1, 14.9.4,
     * #468): one run for each line of the sequence, whose characters share out the places of the
     * characters that it draws, so a gap between its runs puts no space inside the replacement and
     * the gap to the next run is the real one (#1114).
     */
    private fun withActualText(runs: List<TextCollectorCanvas.TextRun>): List<TextCollectorCanvas.TextRun> {
        if (runs.none { it.actualText != null }) return runs
        val out = ArrayList<TextCollectorCanvas.TextRun>(runs.size)
        var i = 0
        while (i < runs.size) {
            val scope = runs[i].actualText
            if (scope == null) { out += runs[i++]; continue }
            val lines = ArrayList<ReplacedLine>()
            while (i < runs.size && runs[i].actualText === scope) {
                val run = runs[i++]
                if (run.glyphs.isEmpty()) continue
                if (lines.lastOrNull()?.add(run) != true) lines += ReplacedLine(run)
            }
            val text = codePoints(scope.text)
            val drawn = lines.sumOf { it.count }
            var from = 0
            var before = 0
            for ((k, line) in lines.withIndex()) {
                before += line.count
                val to = if (k == lines.lastIndex) text.size else cutNear(text, text.size * before / drawn, from)
                // The replacement is in logical order and joins a line of visual characters, which
                // reads in logical order when it ends, so it stands in visual order meanwhile (#913).
                out += line.replacedBy(codePoints(LogicalOrder.toVisual(text.subList(from, to).joinToString(""))))
                from = to
            }
        }
        return out
    }

    /** Where to cut [text] between two lines: at [at], or after a space close to it. */
    private fun cutNear(text: List<String>, at: Int, from: Int): Int {
        for (d in 0..text.size / 8) {
            for (cut in intArrayOf(at + d, at - d)) if (cut in from + 1..text.size && text[cut - 1] == " ") return cut
        }
        return at.coerceIn(from, text.size)
    }

    /** The runs of one `/ActualText` sequence that share the baseline of [first], which the replacement takes the place of. */
    private class ReplacedLine(private val first: TextCollectorCanvas.TextRun) {
        private val m = first.textMatrix
        private val square = m.a * m.a + m.b * m.b
        private val em = kotlin.math.abs(first.fontSize) * kotlin.math.sqrt(m.c * m.c + m.d * m.d)

        /** Where each character drawn starts and ends along the baseline, in the text space of [first]. */
        private val places = ArrayList<Pair<Double, Double>>()

        /** The characters drawn, a glyph without text counted as one. */
        val count: Int get() = places.size

        init { place(first) }

        /** Adds [run], or returns false when it stands on another baseline. */
        fun add(run: TextCollectorCanvas.TextRun): Boolean {
            val t = run.textMatrix
            if (square <= 0.0 || first.fontSize == 0.0 || t.a * m.a + t.b * m.b <= 0.0) return false
            // The rise of a letter keeps it on its line, however high it stands (#1134).
            val dx = t.e - t.c * run.rise - (m.e - m.c * first.rise)
            val dy = t.f - t.d * run.rise - (m.f - m.d * first.rise)
            val off = kotlin.math.abs(dx * m.b - dy * m.a) / kotlin.math.sqrt(square)
            if (off > em * StructuredTextTuning.SCRIPT_SHIFT) return false
            place(run)
            return true
        }

        private fun place(run: TextCollectorCanvas.TextRun) {
            val t = run.textMatrix
            fun along(x: Double) = if (run === first || square <= 0.0) x else ((t.transformX(x, 0.0) - m.e) * m.a + (t.transformY(x, 0.0) - m.f) * m.b) / square
            var pen = 0.0
            for (g in run.glyphs) {
                val advance = g.advanceWidth * run.fontSize / 1000.0 + g.advanceAdjust
                val n = maxOf(1, g.text.length)
                for (k in 0 until n) places += along(pen + advance * k / n) to along(pen + advance * (k + 1) / n)
                pen += advance
            }
        }

        /** [first] with a glyph for each of [parts], from the start of the line to its end. */
        fun replacedBy(parts: List<String>): TextCollectorCanvas.TextRun {
            val glyph = first.glyphs.first()
            if (first.fontSize == 0.0) return first.copy(glyphs = listOf(glyph.copy(text = parts.joinToString(""))))
            val ordered = places.map { (a, b) -> minOf(a, b) to maxOf(a, b) }.sortedBy { it.first }
            val edges = DoubleArray(ordered.size + 1) { if (it < ordered.size) ordered[it].first else ordered.maxOf { p -> p.second } }
            fun edge(part: Int): Double {
                val at = (edges.size - 1).toDouble() * part / maxOf(1, parts.size)
                val i = at.toInt().coerceAtMost(edges.size - 2)
                return edges[i] + (edges[i + 1] - edges[i]) * (at - i)
            }
            return first.copy(
                glyphs = parts.indices.map { k ->
                    glyph.copy(text = parts[k], advanceWidth = (edge(k + 1) - edge(k)) * 1000.0 / first.fontSize, advanceAdjust = 0.0)
                },
                textMatrix = m.concat(KiteMatrix.translation(edges[0], 0.0)),
            )
        }
    }

    /** [text] split into code points, a surrogate pair kept whole. */
    private fun codePoints(text: String): List<String> {
        val out = ArrayList<String>(text.length)
        var i = 0
        while (i < text.length) {
            val pair = text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
            out += text.substring(i, if (pair) i + 2 else i + 1)
            i += if (pair) 2 else 1
        }
        return out
    }

    /**
     * Group spans that run down the page into columns: spans whose boxes share a
     * centre line, within [StructuredTextTuning.COLUMN_X_TOL]. Columns come right to
     * left, the order vertical CJK text reads in, and keep their spans top to bottom.
     */
    private fun clusterColumns(spans: List<PdfTextSpan>): List<PdfTextLine> {
        fun centre(s: PdfTextSpan) = (s.bounds.left + s.bounds.right) / 2.0
        val out = mutableListOf<PdfTextLine>()
        val current = mutableListOf<PdfTextSpan>()
        var currentX = Double.NaN
        var currentFontSize = 0.0
        fun finish() {
            current.sortByDescending { it.bounds.top }
            out += PdfTextLine(hull(current.map { it.bounds }), current.toList())
            current.clear()
        }
        for (s in spans.sortedByDescending { centre(it) }) {
            val tol = kotlin.math.max(
                StructuredTextTuning.Y_CLUSTER_TOL_MIN_PT,
                currentFontSize * StructuredTextTuning.COLUMN_X_TOL,
            )
            if (current.isNotEmpty() && kotlin.math.abs(centre(s) - currentX) > tol) finish()
            if (current.isEmpty()) {
                currentX = centre(s)
                currentFontSize = s.fontSize
            }
            current.add(s)
        }
        if (current.isNotEmpty()) finish()
        return out
    }

    /**
     * Group columns, right to left, into blocks. A new block opens where the gap
     * to the previous column is wider than [StructuredTextTuning.GAP_TO_NEW_BLOCK]
     * × the median column width, or where the two columns share no height.
     */
    private fun clusterColumnBlocks(columns: List<PdfTextLine>): List<PdfTextBlock> {
        if (columns.isEmpty()) return emptyList()
        val medianWidth = columns.map { it.bounds.width }.sorted()[columns.size / 2]
        val threshold = blockGap(medianWidth, columns.zipWithNext { a, b -> a.bounds.left - b.bounds.right })
        val blocks = mutableListOf<PdfTextBlock>()
        val current = mutableListOf<PdfTextLine>()
        for (column in columns) {
            val prev = current.lastOrNull()
            if (prev != null && (
                    prev.bounds.left - column.bounds.right > threshold + 0.001 ||
                        column.bounds.top < prev.bounds.bottom || column.bounds.bottom > prev.bounds.top
                    )
            ) {
                blocks += finishBlock(current)
                current.clear()
            }
            current.add(column)
        }
        if (current.isNotEmpty()) blocks += finishBlock(current)
        return blocks
    }

    /** Both kinds of block in one reading order: the block that starts higher comes first. */
    private fun mergeByTop(lines: List<PdfTextBlock>, columns: List<PdfTextBlock>): List<PdfTextBlock> {
        if (columns.isEmpty()) return lines
        if (lines.isEmpty()) return columns
        val out = ArrayList<PdfTextBlock>(lines.size + columns.size)
        var i = 0
        var j = 0
        while (i < lines.size || j < columns.size) {
            out += if (j >= columns.size || (i < lines.size && lines[i].bounds.top >= columns[j].bounds.top)) lines[i++]
            else columns[j++]
        }
        return out
    }

    private fun hull(boxes: List<KiteRectangle>): KiteRectangle = KiteRectangle(
        left = boxes.minOf { it.left },
        bottom = boxes.minOf { it.bottom },
        right = boxes.maxOf { it.right },
        top = boxes.maxOf { it.top },
    )

    private fun accessDocument(page: PdfPage): PdfDocument {
        // Visibility shim. PdfPage's `document` field is private. Use
        // the public reflection-free path: the page's resources resolver
        // already routes through the document.
        // We just need the document for the PageRenderer constructor.
        return DocumentAccessor.documentOf(page)
    }

    private fun clusterLines(spans: List<PdfTextSpan>): List<PdfTextLine> {
        // Group by Y; PDF Y increases upwards, so we sort descending so the
        // first line in output order is the topmost on the page.
        val sorted = spans.sortedByDescending { it.baseline }
        val out = mutableListOf<PdfTextLine>()
        val current = mutableListOf<PdfTextSpan>()
        var currentY = Double.NaN
        var currentFontSize = 0.0

        for (s in sorted) {
            val tol = kotlin.math.max(
                StructuredTextTuning.Y_CLUSTER_TOL_MIN_PT,
                currentFontSize * StructuredTextTuning.Y_CLUSTER_TOL,
            )
            if (current.isEmpty() || kotlin.math.abs(s.baseline - currentY) <= tol) {
                if (current.isEmpty()) {
                    currentY = s.baseline
                    currentFontSize = s.fontSize
                }
                current.add(s)
            } else {
                out += finishLine(current)
                current.clear()
                current.add(s)
                currentY = s.baseline
                currentFontSize = s.fontSize
            }
        }
        if (current.isNotEmpty()) out += finishLine(current)
        return out
    }

    private fun finishLine(spans: MutableList<PdfTextSpan>): PdfTextLine {
        spans.sortBy { it.bounds.left }
        val left = spans.minOf { it.bounds.left }
        val right = spans.maxOf { it.bounds.right }
        val bottom = spans.minOf { it.bounds.bottom }
        val top = spans.maxOf { it.bounds.top }
        return PdfTextLine(KiteRectangle(left, bottom, right, top), spans.toList())
    }

    /**
     * The gap between two lines above which a block ends: one line height, [height], or the line spacing
     * of the page when that is wider (#1119). A spacing is a gap that at least two pairs of lines share,
     * and no other gap is as common, so three lines or more vouch for it. One gap alone says nothing: the
     * gap between two paragraphs of a line each looks the same as double spacing.
     */
    private fun blockGap(height: Double, gaps: List<Double>): Double {
        val base = height * StructuredTextTuning.GAP_TO_NEW_BLOCK
        val slack = height * StructuredTextTuning.SPACING_TOL
        val sorted = gaps.sorted()
        var best = 1
        var spacing = 0.0
        var from = 0
        for (to in sorted.indices) {
            while (sorted[to] - sorted[from] > slack) from++
            if (to - from + 1 > best) {
                best = to - from + 1
                spacing = sorted[to]
            }
        }
        return if (spacing <= height * StructuredTextTuning.WIDEST_LINE_SPACING) maxOf(base, spacing) else base
    }

    /**
     * Moves each superscript and subscript into the line it belongs to (#1135). A span is a script when
     * it is clearly smaller than a span of a line close by and starts where that one ends. The rows of a
     * dense chart have one size and start at an edge of their own, so they stay apart (#23). Two lines
     * that start at one base are its superscript and its subscript only when both are short: beside the
     * big first letter of a paragraph, or a big number, they are lines of text.
     */
    private fun joinScripts(lines: List<PdfTextLine>): List<PdfTextLine> {
        if (lines.size < 2) return lines
        val sizes = DoubleArray(lines.size) { i -> lines[i].spans.maxOf { it.fontSize } }
        // The spans of each line in the order of their right edges, made when a script looks for one there.
        val byRight = arrayOfNulls<List<PdfTextSpan>>(lines.size)
        fun touches(before: PdfTextSpan, s: PdfTextSpan) =
            kotlin.math.abs(s.bounds.left - before.bounds.right) <= before.fontSize * StructuredTextTuning.SCRIPT_GAP
        fun isSmallBeside(s: PdfTextSpan, b: PdfTextSpan) = s.fontSize <= b.fontSize * StructuredTextTuning.SCRIPT_SIZE && touches(b, s)
        // The base of a span in a line, by its place in [byRight], or -1.
        fun baseIn(s: PdfTextSpan, line: Int, shift: Double): Int {
            val ends = byRight[line] ?: lines[line].spans.sortedBy { it.bounds.right }.also { byRight[line] = it }
            val reach = sizes[line] * StructuredTextTuning.SCRIPT_GAP
            val first = ends.binarySearch { if (it.bounds.right < s.bounds.left - reach) -1 else 1 }.inv()
            for (k in first until ends.size) {
                val b = ends[k]
                if (b.bounds.right > s.bounds.left + reach) return -1
                // The big first letter of a paragraph is no base for the small lines beside it.
                if (s.fontSize >= b.fontSize * StructuredTextTuning.SCRIPT_SIZE_MIN && shift <= b.fontSize * StructuredTextTuning.SCRIPT_SHIFT && isSmallBeside(s, b)) return k
            }
            return -1
        }
        fun baseOf(s: PdfTextSpan, own: Int): Base? {
            for (step in intArrayOf(-1, 1)) {
                var i = own + step
                while (i in lines.indices) {
                    val shift = kotlin.math.abs(lines[i].spans[0].baseline - s.baseline)
                    if (s.fontSize <= sizes[i] * StructuredTextTuning.SCRIPT_SIZE && shift <= sizes[i] * StructuredTextTuning.SCRIPT_SHIFT) {
                        val k = baseIn(s, i, shift)
                        if (k >= 0) return Base(i, k)
                    }
                    // The lines are in order from the top, so the ones after a far one are farther.
                    if (shift > sizes[i]) break
                    i += step
                }
            }
            return null
        }
        // Whether the line of a base has text between two places, where its next word stands.
        fun hasText(line: PdfTextLine, left: Double, right: Double): Boolean {
            var k = line.spans.binarySearch { if (it.bounds.left < left) -1 else 1 }.inv()
            while (k < line.spans.size && line.spans[k].bounds.left < right) if (line.spans[k++].text.isNotBlank()) return true
            return false
        }
        // Whether the small text of [line] from its span [from] on is longer than a script of [base], which
        // [baseLine] holds. It ends at a wide gap, at text of the size of the base, and where the base's line goes on.
        fun runsOn(line: PdfTextLine, from: Int, base: PdfTextSpan, baseLine: PdfTextLine): Boolean {
            var letters = 0
            var words = 1
            for (k in from until line.spans.size) {
                val s = line.spans[k]
                if (s.fontSize > base.fontSize * StructuredTextTuning.SCRIPT_SIZE) return false
                if (k > from) {
                    val end = line.spans[k - 1].bounds.right
                    val gap = s.bounds.left - end
                    if (gap > s.fontSize) return false
                    if (gap > s.fontSize * StructuredTextTuning.SPACE_GAP) {
                        if (line !== baseLine && hasText(baseLine, end - gap / 4, s.bounds.left)) return false
                        words++
                    }
                }
                for (c in s.text) {
                    if (!c.isWhitespace()) letters++ else if (letters > 0) words++
                    if (letters > (if (words > 1) StructuredTextTuning.SCRIPT_LETTERS else StructuredTextTuning.SCRIPT_WORD)) return true
                }
            }
            return false
        }
        val bases = lines.map { arrayOfNulls<Base>(it.spans.size) }
        val beside = HashMap<Base, Beside>()
        for ((own, line) in lines.withIndex()) for ((k, s) in line.spans.withIndex()) {
            // A span that follows another of its own line goes where that one went.
            if (k > 0 && touches(line.spans[k - 1], s)) { bases[own][k] = bases[own][k - 1]; continue }
            val base = baseOf(s, own) ?: continue
            bases[own][k] = base
            beside.getOrPut(base) { Beside() }.add(own, runsOn(line, k, byRight[base.line]!![base.span], lines[base.line]))
        }
        if (beside.isEmpty()) return lines
        // The line of the base itself may go on beside it in small text.
        for ((base, by) in beside) {
            val b = byRight[base.line]!![base.span]
            val line = lines[base.line]
            val reach = b.fontSize * StructuredTextTuning.SCRIPT_GAP
            var k = line.spans.binarySearch { if (it.bounds.left < b.bounds.right - reach) -1 else 1 }.inv()
            while (k < line.spans.size && line.spans[k].bounds.left <= b.bounds.right + reach) {
                if (line.spans[k] !== b && isSmallBeside(line.spans[k], b)) by.add(base.line, runsOn(line, k, b, line))
                k++
            }
        }
        val spans = List(lines.size) { ArrayList<PdfTextSpan>() }
        for ((own, line) in lines.withIndex()) for ((k, s) in line.spans.withIndex()) {
            val base = bases[own][k]?.takeUnless { beside[it]?.areLines == true }
            spans[base?.line ?: own].add(s)
        }
        return spans.filter { it.isNotEmpty() }.map { finishLine(it) }
    }

    /** A span that scripts stand by: its line, and its place in that line by the right edges. */
    private data class Base(val line: Int, val span: Int)

    /** The lines whose small text starts at one [Base]. */
    private class Beside {
        private var first = -1
        private var several = false
        private var long = false

        fun add(line: Int, runsOn: Boolean) {
            if (first >= 0 && line != first) several = true
            first = line
            long = long || runsOn
        }

        /** Whether they are lines of text beside a big letter, and no scripts. */
        val areLines: Boolean get() = several && long
    }

    private fun clusterBlocks(lines: List<PdfTextLine>): List<PdfTextBlock> {
        if (lines.isEmpty()) return emptyList()
        val medianHeight = lines.map { it.bounds.height }.sorted()
            .let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        val threshold = blockGap(medianHeight, lines.zipWithNext { a, b -> a.bounds.bottom - b.bounds.top })

        val blocks = mutableListOf<PdfTextBlock>()
        val current = mutableListOf<PdfTextLine>()
        for (line in lines) {
            if (current.isEmpty()) {
                current.add(line)
                continue
            }
            val prev = current.last()
            val gap = prev.bounds.bottom - line.bounds.top
            if (gap > threshold + 0.001) {
                blocks += finishBlock(current)
                current.clear()
            }
            current.add(line)
        }
        if (current.isNotEmpty()) blocks += finishBlock(current)
        return blocks
    }

    private fun finishBlock(lines: List<PdfTextLine>): PdfTextBlock {
        val left = lines.minOf { it.bounds.left }
        val right = lines.maxOf { it.bounds.right }
        val bottom = lines.minOf { it.bounds.bottom }
        val top = lines.maxOf { it.bounds.top }
        return PdfTextBlock(KiteRectangle(left, bottom, right, top), lines.toList())
    }
}

/**
 * Canvas that records every `drawText` call. Path and image ops are
 * dropped, unless [inkBoxes] asks for their boxes.
 */
internal class TextCollectorCanvas : KiteCanvas {
    data class TextRun(
        val glyphs: List<TextGlyph>,
        val fontSpec: FontSpec,
        val fontSize: Double,
        val textMatrix: KiteMatrix,
        /** The marked-content id the run was drawn in, which a tagged PDF's structure names (#208). */
        val mcid: Int? = null,
        /** The outermost `/ActualText` the run was drawn in, which replaces its text (#468). */
        val actualText: PageRenderer.ActualText? = null,
        /** The text rise, which [textMatrix] holds already. */
        val rise: Double = 0.0,
    ) {
        fun toSpan(): PdfTextSpan? {
            if (glyphs.isEmpty()) return null

            // Advance per ISO 32000-1 §9.4.4: the displacement of each glyph is
            //   ((w0 - Tj/1000) * Tfs + Tc + Tw) * Th
            // The renderer bakes Tc/Tw into TextGlyph.advanceAdjust and carries
            // Th (Tz) on the matrix X basis, so summing here needs neither.
            var advance = 0.0
            // Local (text-space) x boundary per char, for selection/search
            // quads. A multi-char glyph splits its advance evenly; a glyph
            // with no text (no Unicode) widens the previous boundary.
            val localEdges = ArrayList<Double>(glyphs.size + 1)
            localEdges.add(0.0)
            for (g in glyphs) {
                val glyphAdvance = g.advanceWidth * fontSize / 1000.0 + g.advanceAdjust
                val n = g.text.length
                if (n == 0) {
                    advance += glyphAdvance
                    localEdges[localEdges.size - 1] = advance
                } else {
                    for (k in 1..n) localEdges.add(advance + glyphAdvance * k / n)
                    advance += glyphAdvance
                }
            }

            // Origin and bounds come from the *full* text-rendering matrix, so
            // rotation/skew (b, c) and non-uniform scale are honoured, not just
            // e/f and scaleX. Build the local box in text space then map its
            // corners through the matrix and take the axis-aligned hull.
            val originX = textMatrix.e
            val originY = textMatrix.f
            val ascender = fontSize * 0.8
            val descender = fontSize * 0.2

            // Local (text-space) corners of the glyph run box: x in [0, advance],
            // y in [-descender, ascender]. Map each through the matrix.
            val corners = listOf(
                textMatrix.transformPoint(0.0, -descender),
                textMatrix.transformPoint(advance, -descender),
                textMatrix.transformPoint(advance, ascender),
                textMatrix.transformPoint(0.0, ascender),
            )
            val left = corners.minOf { it.first }
            val right = corners.maxOf { it.first }
            val bottom = corners.minOf { it.second }
            val top = corners.maxOf { it.second }

            val text = glyphs.joinToString("") { it.text }
            val edgePoints = localEdges.map { textMatrix.transformPoint(it, 0.0) }
            // Effective size: Tf size times the matrix Y-basis length. Producers often
            // write `/F1 1 Tf` and carry the real size in Tm (#22). The advance and
            // ascender math above stays in raw Tf units; the matrix applies the rest.
            val effectiveSize = fontSize * textMatrix.scaleY()
            return PdfTextSpan(
                text = text,
                fontSpec = fontSpec,
                fontSize = if (effectiveSize.isFinite() && effectiveSize > 0.0) effectiveSize else fontSize,
                origin = originX to originY,
                bounds = KiteRectangle(
                    left = left,
                    bottom = bottom,
                    right = right,
                    top = top,
                ),
                charEdgePoints = if (edgePoints.size == text.length + 1) edgePoints else null,
            ).also { if (rise != 0.0) it.lift = textMatrix.c * rise to textMatrix.d * rise }
        }
    }

    val runs = mutableListOf<TextRun>()

    /** Reads the marked-content id of the content being drawn, when a reading order needs it (#208). */
    var mcid: () -> Int? = { null }

    /** Reads the outermost `/ActualText` around the content being drawn (#468). */
    var actualText: () -> PageRenderer.ActualText? = { null }

    /** Reads the text rise of the text being drawn (#1134). */
    var rise: () -> Double = { 0.0 }

    /**
     * When set, the device box of every path and image drawn, by the marked-content id it
     * belongs to, so a reading order can place content that is not text (#427).
     */
    var inkBoxes: MutableMap<Int, KiteRectangle>? = null

    // The box of each open clip, cut by the ones outside it, while inkBoxes is set. Null is empty.
    private val clips = ArrayDeque<KiteRectangle?>()

    private fun ink(path: KitePath?, ctm: KiteMatrix) {
        val boxes = inkBoxes ?: return
        val id = mcid() ?: return
        val box = clipped(boxOf(path, ctm)) ?: return
        boxes[id] = boxes[id]?.union(box) ?: box
    }

    /** [box] cut by the open clips, or null when nothing of it shows. */
    private fun clipped(box: KiteRectangle?): KiteRectangle? {
        box ?: return null
        if (clips.isEmpty()) return box
        val clip = clips.last() ?: return null
        val cut = KiteRectangle(maxOf(box.left, clip.left), maxOf(box.bottom, clip.bottom), minOf(box.right, clip.right), minOf(box.top, clip.top))
        return cut.takeIf { it.left <= it.right && it.bottom <= it.top }
    }

    /** The device box of [path], or of the unit square an image fills when it is null. */
    private fun boxOf(path: KitePath?, ctm: KiteMatrix): KiteRectangle? = (path ?: UNIT_SQUARE).rectangleBounds(ctm)

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}
    override fun endPage() {}
    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode): Unit = ink(path, ctm)
    override fun strokePath(path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode, dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double): Unit = ink(path, ctm)
    override val resolvesGlyphOutlines: Boolean get() = false
    override fun drawGlyphs(
        glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean,
        fontSpec: FontSpec, textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
    ) {
        runs.add(TextRun(glyphs, fontSpec, fontSize, textToDevice, mcid(), actualText(), rise()))
    }
    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        if (inkBoxes != null) clips.addLast(clipped(boxOf(path, ctm)))
    }
    override fun popClip() {
        if (inkBoxes != null) clips.removeLastOrNull()
    }

    // A shading fills its clip path. With none, it fills a clip region this canvas cannot see, so it adds no box.
    override fun fillShading(shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?, alpha: Double, blendMode: KiteBlendMode) {
        if (clipPath != null) ink(clipPath, ctm)
    }
    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double): Unit = ink(null, ctm)

    private companion object {
        val UNIT_SQUARE = KitePath.Builder().apply { rectangle(0.0, 0.0, 1.0, 1.0) }.build()
    }
}

/**
 * Tiny accessor that gets the [PdfDocument] from a [PdfPage] without
 * widening the page's API surface. The renderer needs the document to
 * resolve indirect resource refs.
 */
internal object DocumentAccessor {
    fun documentOf(page: PdfPage): PdfDocument = page.internalDocument
}
