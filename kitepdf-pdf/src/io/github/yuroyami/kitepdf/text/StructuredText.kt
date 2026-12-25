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
 * too: its spans run down the page and are stored top to bottom.
 */
public data class PdfTextLine(
    val bounds: KiteRectangle,
    val spans: List<PdfTextSpan>,
) {
    val text: String by lazy {
        val down = spans.isNotEmpty() && spans.all { it.runsDown }
        val sb = StringBuilder()
        var prevSpan: PdfTextSpan? = null
        for (s in spans) {
            // Insert a synthesised space if there's a visible gap between spans
            // that the source didn't explicitly mark.
            val prev = prevSpan
            if (prev != null) {
                val gap = if (down) prev.bounds.bottom - s.bounds.top else s.bounds.left - prev.bounds.right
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
)

/**
 * True when the glyphs of this horizontal span stand right to left, as a producer that writes
 * right-to-left text in logical order places them. Its text then reads in logical order already,
 * and [visualText] turns it into the left-to-right order of the page that a line puts together.
 */
internal val PdfTextSpan.runsLeft: Boolean
    get() {
        val edges = charEdgePoints ?: return false
        val dx = edges.last().first - edges.first().first
        val dy = edges.last().second - edges.first().second
        return dx < 0.0 && -dx > kotlin.math.abs(dy)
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
        renderer.render(page, KiteMatrix.IDENTITY)

        // A label drawn twice in one place, such as a fake bold, reads once (#642, #643).
        val spans = RedrawnText.drop(withActualText(collector.runs)).mapNotNull { it.toSpan() }
        if (spans.isEmpty()) {
            return PdfStructuredText(page.width, page.height, emptyList())
        }

        // Spans that run down the page, such as vertical CJK text, stack into columns.
        val (down, across) = spans.partition { it.runsDown }
        val blocks = clusterBlocks(clusterLines(across))
        val columnBlocks = clusterColumnBlocks(clusterColumns(down))
        return PdfStructuredText(page.width, page.height, mergeByTop(blocks, columnBlocks))
    }

    /**
     * The runs drawn inside one `/ActualText` sequence read as its text (ISO 32000-1, 14.9.4,
     * #468). The first run carries it, spread evenly over its glyphs, and the others drop out, so
     * a gap between runs puts no space inside the replacement.
     */
    private fun withActualText(runs: List<TextCollectorCanvas.TextRun>): List<TextCollectorCanvas.TextRun> {
        if (runs.none { it.actualText != null }) return runs
        val out = ArrayList<TextCollectorCanvas.TextRun>(runs.size)
        var i = 0
        while (i < runs.size) {
            val run = runs[i]
            val scope = run.actualText
            if (scope == null) { out += run; i++; continue }
            // The replacement is in logical order and joins a line of visual characters, which
            // reads in logical order when it ends, so it stands in visual order meanwhile (#913).
            val parts = codePoints(LogicalOrder.toVisual(scope.text))
            val n = run.glyphs.size
            out += run.copy(glyphs = run.glyphs.mapIndexed { k, g ->
                g.copy(text = parts.subList(parts.size * k / n, parts.size * (k + 1) / n).joinToString(""))
            })
            while (i < runs.size && runs[i].actualText === scope) i++
        }
        return out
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
        val threshold = medianWidth * StructuredTextTuning.GAP_TO_NEW_BLOCK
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
        val sorted = spans.sortedByDescending { it.origin.second }
        val out = mutableListOf<PdfTextLine>()
        val current = mutableListOf<PdfTextSpan>()
        var currentY = Double.NaN
        var currentFontSize = 0.0

        for (s in sorted) {
            val tol = kotlin.math.max(
                StructuredTextTuning.Y_CLUSTER_TOL_MIN_PT,
                currentFontSize * StructuredTextTuning.Y_CLUSTER_TOL,
            )
            if (current.isEmpty() || kotlin.math.abs(s.origin.second - currentY) <= tol) {
                if (current.isEmpty()) {
                    currentY = s.origin.second
                    currentFontSize = s.fontSize
                }
                current.add(s)
            } else {
                out += finishLine(current)
                current.clear()
                current.add(s)
                currentY = s.origin.second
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

    private fun clusterBlocks(lines: List<PdfTextLine>): List<PdfTextBlock> {
        if (lines.isEmpty()) return emptyList()
        // Threshold derives from the line height (≈ font size), not the gap
        // distribution. A gap-based threshold is self-referential and breaks
        // down for 2-line documents (single gap == its own median).
        // "More than one full line of empty space" is the rule of thumb.
        val medianHeight = lines.map { it.bounds.height }.sorted()
            .let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        val threshold = medianHeight * StructuredTextTuning.GAP_TO_NEW_BLOCK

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

    private fun finishBlock(lines: MutableList<PdfTextLine>): PdfTextBlock {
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
            )
        }
    }

    val runs = mutableListOf<TextRun>()

    /** Reads the marked-content id of the content being drawn, when a reading order needs it (#208). */
    var mcid: () -> Int? = { null }

    /** Reads the outermost `/ActualText` around the content being drawn (#468). */
    var actualText: () -> PageRenderer.ActualText? = { null }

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
    override val readsImageSamples: Boolean get() = false
    override fun drawGlyphs(
        glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean,
        fontSpec: FontSpec, textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
    ) {
        runs.add(TextRun(glyphs, fontSpec, fontSize, textToDevice, mcid(), actualText()))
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
