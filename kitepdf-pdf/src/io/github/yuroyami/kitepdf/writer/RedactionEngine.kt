package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.content.Operation
import io.github.yuroyami.kitepdf.core.font.PdfFont
import io.github.yuroyami.kitepdf.core.font.PdfVerticalMetrics
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.render.Type3Data

/**
 * The content-stream transform behind true region redaction.
 *
 * It replays the renderer's graphics + text state machine (CTM via `q/Q/cm`,
 * the text matrix via `BT/Td/TD/Tm/T*`, font metrics via [PdfFont.layoutBytes])
 * to compute each shown run's box in page user space. Any run (or any string
 * inside a `TJ` array, or any image) whose box intersects a redaction
 * rectangle has its **bytes removed** from the output and replaced by an
 * equivalent text-space advance, so the remaining text keeps its position while
 * the redacted text is genuinely gone (not merely covered).
 *
 * The decision is deliberately conservative: a run is dropped if its box
 * *touches* a rectangle, so partial overlaps over-remove rather than risk
 * leaving redacted content. The math mirrors `PageRenderer` exactly; if it
 * drifts, redaction could mis-judge a position, so the two must stay in sync.
 *
 * Two categories of removed content are reported back to the caller so it can
 * finish the job at the document level (the engine only rewrites the content
 * stream, it can't touch resource dicts or nested objects):
 *
 *  - [droppedImageNames] / [survivingImageNames]: image XObject names whose
 *    draw op was removed vs. still drawn. The caller prunes the dropped ones
 *    from `/Resources /XObject` so the reachability GC drops the image stream.
 *  - [formXObjectHits]: one entry per `Do` invocation of a form XObject, carrying
 *    the redaction rectangles mapped into that form's own coordinate space and
 *    whether the invocation paints into a region at all, so the caller can recurse
 *    in and redact there (content inside a form XObject is otherwise never
 *    reached) without disturbing the invocations that no region touches.
 *
 * Vector paths get the same treatment as text. A signature or a chart drawn as
 * line art IS its coordinates, so a path whose ink reaches a region has its
 * construction operators removed along with its painting operator, rather than
 * being covered by the black box. The hit test is per SEGMENT (each `l`, curve
 * or `re` edge on its own), not one bounding box for the whole path: a box for
 * the whole path would call a page-spanning rectangle a hit for any region on
 * the page, since its own bounding box covers the entire page (see
 * [pathIntersectsRedaction]). One documented limit remains: a path that also
 * sets a clip keeps its coordinates (see [paintPath] for why). A stroke's ink is
 * padded by the pen of the last `w` and `M`, or of an ExtGState's `/LW` and `/ML`
 * at a `gs` (#633), or the inherited default (see below).
 *
 * A form XObject invocation is a save/restore around the form's content (ISO
 * 32000-1, 8.10.2): every graphics state parameter in effect at the `Do`,
 * including line width and miter limit, is in scope inside the form unless the
 * form's own content sets a new value, and nothing the form sets leaks back out.
 * The caller that descends into a form (see [FormHit]) is expected to construct
 * the nested [RedactionEngine] with [initialLineWidth] and [initialMiterLimit]
 * taken from its own current pen, exactly as `PageRenderer` carries the whole
 * graphics state into `renderFormXObjectInner` and changes only the CTM. Left at
 * the constructor defaults, a stroke that inherits its width would be judged
 * with the wrong pen and could survive inside a redacted region.
 */
internal class RedactionEngine(
    private val fonts: Map<String, PdfFont>,
    private val imageXObjectNames: Set<String>,
    private val formXObjectNames: Set<String>,
    private val rectangles: List<KiteRectangle>,
    initialLineWidth: Double = 1.0,
    initialMiterLimit: Double = 10.0,
    initialText: TextState = TextState(),
    /** The Type 3 fonts of the stream's resources by name, which advance by their own widths. */
    private val type3Fonts: Map<String, Type3Data> = emptyMap(),
) {

    /**
     * Whether the regions are the boxes of lines of text, as a search hit has them. Such a box takes in the
     * reach of the font above and below its line, and so a part of the lines next to it, so a run goes only
     * when a region meets the middle third of its height as the text reader measures it, 0.2 em below the
     * baseline to 0.8 em above it, whatever box the font claims.
     */
    var ofLines = false

    /** With [ofLines], the places in the list of the regions that met a run, for the caller to see which did not. */
    var linesMet: MutableSet<Int> = HashSet()

    /** The boxes of the lines of the runs that earlier redactions took out of this stream, in its own space. */
    var removedBefore: List<KiteRectangle> = emptyList()

    /** The same for this redaction. */
    val removedLines = ArrayList<KiteRectangle>()

    /** An image XObject 'Do' invocation was dropped (intersected a region). */
    val droppedImageNames = LinkedHashSet<String>()

    /** An image XObject 'Do' invocation was kept (still drawn on this page). */
    val survivingImageNames = LinkedHashSet<String>()

    /**
     * Whether an image XObject that meets a region keeps its `Do` and is recorded in [imageHits],
     * for the caller to blank the pixels under the regions, instead of losing its `Do` (#926).
     */
    var imagePixels: Boolean = false

    /** One `Do` of an image XObject that meets a region, with the regions in the image's unit square (#926). */
    class ImageHit(val name: String, val opIndex: Int, val unitRects: List<KiteRectangle>)

    /** Every image `Do` that meets a region when [imagePixels] is on. */
    val imageHits = ArrayList<ImageHit>()

    /**
     * One `Do` invocation of a form XObject, carrying the regions mapped into that
     * form's own space and the index of the `Do` in the FILTERED output stream.
     * The index is what lets the caller repoint this one invocation at a redacted
     * clone without touching its siblings.
     *
     * [intersects] says whether this invocation actually paints into a region.
     * A false one needs no redaction and no clone, but the caller still needs to
     * know it exists: it is the reason the form's original object has to stay
     * pristine, since that is what this invocation goes on drawing.
     *
     * [lineWidth] and [miterLimit] are the pen in effect at this `Do`, for the
     * caller to seed the nested engine with (8.10.2): the form's own content may
     * never set either, in which case its strokes are the invoking stream's.
     * [text] is the text state at the `Do`, for the same reason: a form that
     * shows text without its own `Tf` draws in the invoking stream's font.
     */
    data class FormHit(
        val name: String,
        val formRects: List<KiteRectangle>,
        val opIndex: Int,
        val intersects: Boolean,
        val lineWidth: Double,
        val miterLimit: Double,
        val text: TextState,
    )

    /** Every form XObject `Do` invocation seen, one entry per invocation. */
    val formXObjectHits = ArrayList<FormHit>()

    /**
     * Every `gs` that installs a soft mask group whose painted area meets a region, with the
     * regions mapped into the group's own space and the index of the `gs` in the output. The
     * group paints in the space current at the `gs` (ISO 32000-1, 11.6.5.2), and no `Do` reaches
     * it, so the caller redacts it as a form of its own (#631).
     */
    val softMaskHits = ArrayList<FormHit>()

    /**
     * Optional per-form `/Matrix` (default identity). Populated by the caller
     * before [run] so the reported [FormHit.formRects] are in the form's space.
     */
    var formMatrices: Map<String, KiteMatrix> = emptyMap()

    /**
     * The ExtGState resources of the stream by name, parsed as the renderer parses them, so a `gs`
     * that sets `/LW` or `/ML` widens the pen here as it widens the drawn line (ISO 32000-1, 8.4.5,
     * Table 58; #633).
     */
    var extGStates: Map<String, io.github.yuroyami.kitepdf.core.render.ExtGState> = emptyMap()

    /**
     * Optional per-form `/BBox`, in the form's own space. Populated by the caller
     * before [run] so [FormHit.intersects] can be decided. A form the caller could
     * not read a `/BBox` for counts as intersecting: `/BBox` is required
     * (ISO 32000-1, 8.10.2, Table 95), so its absence means a malformed form, and
     * over-redacting is the safe side of that error.
     */
    var formBBoxes: Map<String, KiteRectangle> = emptyMap()

    /**
     * Whether a form that no region meets the `/BBox` of still has content under one. Such content paints
     * nothing, but a text reader finds it. The caller answers it, as it reads the form.
     */
    var reachesOutside: (FormHit) -> Boolean = { false }

    /** Whether anything went, or a form or a soft mask of this stream has content to go. */
    val hasLost: Boolean get() = removals > 0 || formXObjectHits.any { it.intersects } || softMaskHits.isNotEmpty()

    /**
     * The text state of ISO 32000-1, 9.3, with the renderer's defaults: a run shown
     * before any `Tf` draws at 12 points in the missing-font substitute.
     */
    data class TextState(
        val textMatrix: KiteMatrix = KiteMatrix.IDENTITY,
        val lineMatrix: KiteMatrix = KiteMatrix.IDENTITY,
        val font: PdfFont? = null,
        /** The glyph-space widths and matrix of [font] when it is a Type 3 font the renderer draws as one. */
        val type3: Type3Data? = null,
        val fontSize: Double = 12.0,
        val charSpacing: Double = 0.0,
        val wordSpacing: Double = 0.0,
        val horizontalScaling: Double = 100.0,
        val leading: Double = 0.0,
        val rise: Double = 0.0,
        /** How far below and above the baseline the font's ink reaches, in ems (#1017). */
        val bandBottom: Double = DEFAULT_BAND_BOTTOM,
        val bandTop: Double = DEFAULT_BAND_TOP,
        /** `Tr`: modes 1, 2, 5 and 6 stroke the outlines, so the ink reaches half the pen past them (9.3.6). */
        val renderMode: Int = 0,
    )

    /**
     * [lineWidth] and [miterLimit] are graphics state (ISO 32000-1, 8.4.3.2 and
     * 8.4.3.5), so `Q` must put both back.
     */
    private data class GraphicsState(
        val ctm: KiteMatrix = KiteMatrix.IDENTITY,
        val text: TextState = TextState(),
        val lineWidth: Double = 1.0,
        val miterLimit: Double = 10.0,
        /** The pattern a fill or a stroke paints with, from an `scn` or `SCN` that names one, or null (#1012). */
        val fillPattern: String? = null,
        val strokePattern: String? = null,
        /** Clips installed so far, page space; `Q` restores by restoring the state. */
        val clips: List<ClipRecord> = emptyList(),
    )

    /** One installed clip: its boundary segment boxes and their union, in page space. */
    private class ClipRecord(val edges: List<SegmentBounds>, val bbox: SegmentBounds)

    // A `Do` cannot sit inside a text object (8.10.2), so a form starts with no text matrix.
    private var gs = GraphicsState(
        text = initialText.copy(textMatrix = KiteMatrix.IDENTITY, lineMatrix = KiteMatrix.IDENTITY),
        lineWidth = initialLineWidth,
        miterLimit = initialMiterLimit,
    )

    /**
     * The face the renderer draws text in when its font is missing from the
     * resources or no `Tf` came first: Helvetica (ISO 32000-1, 9.6.2.2).
     */
    private val missingFont: PdfFont by lazy {
        PdfFont.from(
            PdfDictionary(linkedMapOf<String, PdfObject>(
                "Type" to PdfName("Font"), "Subtype" to PdfName("Type1"), "BaseFont" to PdfName("Helvetica"),
            )),
            IndirectResolver { null },
        )
    }
    private val stack = ArrayDeque<GraphicsState>()

    /**
     * Construction ops seen since the current path began, held until the painting
     * operator that consumes them says whether they may be written out.
     *
     * Path construction is NOT graphics state (ISO 32000-1, 8.5.1): it lives
     * between a first `m`/`re` and the paint operator, so `q`/`Q` do not touch it.
     */
    private val pathOps = ArrayList<Operation>()

    /**
     * User-space bounds of each SEGMENT built since the current path began: one
     * entry per `l`, per curve, per `h`, and four per `re` (its edges). Kept apart
     * rather than folded into one running box for the whole path, so a small
     * region cannot be swallowed by a large path's aggregate box (see
     * [pathIntersectsRedaction]).
     */
    private val pathSegments = ArrayList<SegmentBounds>()

    /** Where the pen is right now, in user space, as the path is built. */
    private var currentX = 0.0
    private var currentY = 0.0

    /** Where the CURRENT subpath began, for `h` and for `re`'s implicit close. */
    private var subpathStartX = 0.0
    private var subpathStartY = 0.0

    /** True once `W` or `W*` marked the current path as a clip. */
    private var pathClips = false

    /** One segment's user-space bounding box (ISO 32000-1, 8.5.2). */
    private data class SegmentBounds(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double)

    /**
     * The `BDC` operators, by index in the output, whose sequence lost content and whose property
     * list is a named resource: the caller gives each a copy of the list without its replacement
     * text (#1008). An inline list is stripped here.
     */
    val namedPropertyStrips = LinkedHashMap<Int, String>()

    /** The MCIDs of the marked-content sequences that lost content, for the caller's structure tree (#1009). */
    val lostMcids = LinkedHashSet<Int>()

    /** The named property lists of the stream's resources, so a named sequence's MCID can be read (#1009). */
    var namedPropertyLists: Map<String, PdfDictionary> = emptyMap()

    /** How many pieces of content the engine has removed or replaced so far: a glyph run, a path, an image. */
    private var removals = 0

    /** An open marked-content sequence: where its operator sits in the output, and [removals] when it opened. */
    private class MarkedSequence(val removalsAtStart: Int, val outputStart: Int)

    fun run(ops: List<Operation>): List<Operation> {
        noteRemovedBefore()
        val out = ArrayList<Operation>(ops.size)
        val marked = ArrayList<MarkedSequence>()
        for (op in ops) {
            when (op.operator) {
                "BDC", "BMC" -> { marked += MarkedSequence(removals, out.size); out.add(op) }
                "EMC" -> {
                    marked.removeLastOrNull()?.let { seq -> if (lostContent(out, seq)) dropReplacementText(out, seq.outputStart) }
                    out.add(op)
                }
                "q" -> { stack.addLast(gs); out.add(op) }
                "Q" -> { gs = stack.removeLastOrNull() ?: gs; out.add(op) }
                "cm" -> { gs = gs.copy(ctm = gs.ctm.concat(matrix(op))); out.add(op) }
                // A `w` with no operand is malformed, and `num` reads a missing
                // operand as 0. Unguarded, that would silently zero the pen instead
                // of leaving it alone, and a redaction that under-covers ships ink
                // it promised to remove. `PageRenderer` guards this exact operator
                // and keeps the previous width; this mirrors it.
                "w" -> { if (op.operands.isNotEmpty()) gs = gs.copy(lineWidth = num(op, 0)); out.add(op) }
                // `M` has no such guard, matching `PageRenderer`, which reads it the
                // same unguarded way. A malformed or degenerate `M` still cannot
                // under-cover: [pathIntersectsRedaction] floors the miter factor at
                // 1, so the pad never drops below the plain lineWidth/2 body pad.
                "M" -> { gs = gs.copy(miterLimit = num(op, 0)); out.add(op) }
                // A colour that names a pattern paints its content stream (ISO 32000-1, 8.7.3.1).
                "scn" -> { gs = gs.copy(fillPattern = (op.operands.lastOrNull() as? PdfName)?.value); out.add(op) }
                "SCN" -> { gs = gs.copy(strokePattern = (op.operands.lastOrNull() as? PdfName)?.value); out.add(op) }
                "cs", "sc", "g", "rg", "k" -> { gs = gs.copy(fillPattern = null); out.add(op) }
                "CS", "SC", "G", "RG", "K" -> { gs = gs.copy(strokePattern = null); out.add(op) }
                "gs" -> {
                    val name = (op.operands.firstOrNull() as? PdfName)?.value
                    name?.let(stateFonts::get)?.let { setFont(it.font, it.type3, it.size, it.band) }
                    name?.let(extGStates::get)?.let { e ->
                        gs = gs.copy(lineWidth = e.lineWidth ?: gs.lineWidth, miterLimit = e.miterLimit ?: gs.miterLimit)
                        (e.softMask as? io.github.yuroyami.kitepdf.core.render.SoftMask.MaskGroup)?.let { mask -> recordSoftMaskHit(name, mask.group, out.size) }
                    }
                    out.add(op)
                }

                "BT" -> {
                    // BT resets only the two matrices. Tc, Tw, Tz, TL, Ts and the font
                    // are graphics state and carry over (ISO 32000-1, 9.3.1).
                    gs = gs.copy(text = gs.text.copy(textMatrix = KiteMatrix.IDENTITY, lineMatrix = KiteMatrix.IDENTITY))
                    out.add(op)
                }
                "Tf" -> {
                    val fontName = name(op, 0)
                    val band = fontName?.let(fontBands::get)
                    setFont(fonts[fontName] ?: missingFont, type3Fonts[fontName], num(op, 1), band)
                    out.add(op)
                }
                "Tc" -> { gs = gs.copy(text = gs.text.copy(charSpacing = num(op, 0))); out.add(op) }
                "Tw" -> { gs = gs.copy(text = gs.text.copy(wordSpacing = num(op, 0))); out.add(op) }
                "Tz" -> { gs = gs.copy(text = gs.text.copy(horizontalScaling = num(op, 0))); out.add(op) }
                "TL" -> { gs = gs.copy(text = gs.text.copy(leading = num(op, 0))); out.add(op) }
                "Ts" -> { gs = gs.copy(text = gs.text.copy(rise = num(op, 0))); out.add(op) }
                "Tr" -> { gs = gs.copy(text = gs.text.copy(renderMode = num(op, 0).toInt())); out.add(op) }

                "Td" -> { moveText(num(op, 0), num(op, 1), setLeading = false); out.add(op) }
                "TD" -> { moveText(num(op, 0), num(op, 1), setLeading = true); out.add(op) }
                "Tm" -> {
                    val m = matrix(op)
                    gs = gs.copy(text = gs.text.copy(textMatrix = m, lineMatrix = m))
                    out.add(op)
                }
                "T*" -> { moveText(0.0, -gs.text.leading, setLeading = false); out.add(op) }

                "Tj" -> emitShow(bytesOf(op.operands.firstOrNull()), out)
                "'" -> {
                    moveText(0.0, -gs.text.leading, setLeading = false)
                    out.add(Operation("T*", emptyList()))
                    emitShow(bytesOf(op.operands.firstOrNull()), out)
                }
                "\"" -> {
                    val aw = num(op, 0)
                    val ac = num(op, 1)
                    gs = gs.copy(text = gs.text.copy(wordSpacing = aw, charSpacing = ac))
                    out.add(Operation("Tw", listOf(PdfReal(aw))))
                    out.add(Operation("Tc", listOf(PdfReal(ac))))
                    moveText(0.0, -gs.text.leading, setLeading = false)
                    out.add(Operation("T*", emptyList()))
                    emitShow(bytesOf(op.operands.lastOrNull()), out)
                }
                "TJ" -> emitTJ(op.operands.firstOrNull() as? PdfArray, out)

                // Path construction (ISO 32000-1, 8.5.2). Buffered, not emitted:
                // whether these ops may be written out is only known at the paint.
                "m" -> { pathOps.add(op); moveTo(num(op, 0), num(op, 1)) }
                "l" -> { pathOps.add(op); lineTo(num(op, 0), num(op, 1)) }
                "c" -> {
                    pathOps.add(op)
                    curveTo(num(op, 0) to num(op, 1), num(op, 2) to num(op, 3), num(op, 4) to num(op, 5))
                }
                "v", "y" -> { pathOps.add(op); curveTo(num(op, 0) to num(op, 1), num(op, 2) to num(op, 3)) }
                "h" -> { pathOps.add(op); closeSubpath() }
                "re" -> { pathOps.add(op); rectSubpath(num(op, 0), num(op, 1), num(op, 2), num(op, 3)) }

                "W", "W*" -> { pathClips = true; pathOps.add(op) }

                // Path painting (ISO 32000-1, 8.5.3): every one ends the path object.
                "f", "F", "f*", "B", "B*", "b", "b*", "S", "s", "n" -> paintPath(op, out)

                "Do" -> handleDo(op, out)
                "BI" -> if (op.inlineImage == null || !imageBoxIntersects()) out.add(op) else removals++
                "sh" -> if (!shadingIntersectsRedaction()) out.add(op) else removals++

                else -> out.add(op)
            }
        }
        flushUnpaintedPath(out)
        // A sequence the content leaves open still encloses what follows it.
        for (seq in marked.asReversed()) if (lostContent(out, seq)) dropReplacementText(out, seq.outputStart)
        return out
    }

    /**
     * Whether the sequence [seq], up to now, lost anything: a glyph run, a path or an image the
     * engine removed, or a form or a soft mask group in it that paints into a region (#1008).
     */
    private fun lostContent(out: List<Operation>, seq: MarkedSequence): Boolean {
        if (removals > seq.removalsAtStart) return true
        val range = seq.outputStart until out.size
        return formXObjectHits.any { it.intersects && it.opIndex in range } || softMaskHits.any { it.opIndex in range }
    }

    /**
     * ISO 32000-1, 14.9.3 to 14.9.5: `/ActualText` is the content's replacement text, `/Alt` its
     * description and `/E` its expansion, so a sequence that lost content loses them, whole, as the
     * engine removes too much rather than too little (#1008). An inline property list is stripped
     * here; a named one is left to the caller through [namedPropertyStrips].
     */
    private fun dropReplacementText(out: MutableList<Operation>, at: Int) {
        val op = out.getOrNull(at)?.takeIf { it.operator == "BDC" } ?: return
        val props = op.operands.getOrNull(1)
        // The structure element that owns the sequence loses its replacement text too (#1009).
        val mcid = when (props) {
            is PdfDictionary -> props["MCID"]
            is PdfName -> namedPropertyLists[props.value]?.get("MCID")
            else -> null
        }
        mcid?.asLongOrNull()?.toInt()?.let(lostMcids::add)
        when (props) {
            is PdfDictionary -> if (REPLACEMENT_TEXT_KEYS.any { it in props.map }) {
                val stripped = PdfDictionary(LinkedHashMap(props.map).apply { for (k in REPLACEMENT_TEXT_KEYS) remove(k) })
                out[at] = Operation(op.operator, listOf(op.operands[0], stripped))
            }
            is PdfName -> namedPropertyStrips[at] = props.value
            else -> {}
        }
    }

    /* ─── Paths ──────────────────────────────────────────────────────────── */

    /** `m`: start a new subpath. No ink is laid down, so no segment, just a move. */
    private fun moveTo(x: Double, y: Double) {
        currentX = x; currentY = y
        subpathStartX = x; subpathStartY = y
    }

    /** `l`: a straight segment from the current point to `(x, y)` (8.5.2.1). */
    private fun lineTo(x: Double, y: Double) {
        addSegment(listOf(currentX to currentY, x to y))
        currentX = x; currentY = y
    }

    /**
     * `c`/`v`/`y`: a cubic Bezier from the current point through [rest]'s control
     * points. `c` supplies all three explicit points; `v` and `y` each supply the
     * two the spelling doesn't leave implicit (8.5.2.1), so both call this the
     * same way.
     *
     * The curve lies within the convex hull of ALL its control points, including
     * the current point (8.5.2.2), so the segment's box is taken from that whole
     * set, not stitched from point-to-point pieces: a curve can bulge toward the
     * middle of its control polygon, away from every individual edge of it, and
     * only the full set's box is guaranteed to contain that bulge.
     */
    private fun curveTo(vararg rest: Pair<Double, Double>) {
        val points = ArrayList<Pair<Double, Double>>(rest.size + 1)
        points.add(currentX to currentY)
        points.addAll(rest)
        addSegment(points)
        val last = rest.last()
        currentX = last.first; currentY = last.second
    }

    /** `h`: a straight segment back to where the current subpath began (8.5.2.1). */
    private fun closeSubpath() {
        addSegment(listOf(currentX to currentY, subpathStartX to subpathStartY))
        currentX = subpathStartX; currentY = subpathStartY
    }

    /**
     * `re`: a closed rectangular subpath, as its four edges (8.5.2.1 defines it as
     * equivalent to `x y m (x+w) y l (x+w)(y+h) l x (y+h) l h`). Each edge is its
     * own segment: a page-spanning rectangle's edges sit at the page border, so a
     * region over the middle of the page touches none of them, even though the
     * rectangle's own bounding box covers that region entirely.
     */
    private fun rectSubpath(x: Double, y: Double, w: Double, h: Double) {
        val x2 = x + w
        val y2 = y + h
        addSegment(listOf(x to y, x2 to y))
        addSegment(listOf(x2 to y, x2 to y2))
        addSegment(listOf(x2 to y2, x to y2))
        addSegment(listOf(x to y2, x to y))
        currentX = x; currentY = y
        subpathStartX = x; subpathStartY = y
    }

    /** Record one segment's user-space bounding box, tested on its own by [pathIntersectsRedaction]. */
    private fun addSegment(points: List<Pair<Double, Double>>) {
        var minX = points[0].first; var maxX = minX
        var minY = points[0].second; var maxY = minY
        for ((x, y) in points) {
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        pathSegments.add(SegmentBounds(minX, minY, maxX, maxY))
    }

    /**
     * Decide the fate of the path this painting operator consumes.
     *
     * A path whose ink reaches a region is removed outright: its coordinates ARE
     * the content, so painting over it would leave the shape recoverable. The whole
     * path goes, every subpath of it, because one painting operator paints them all
     * and over-removing is the safe side of that call.
     *
     * When the path also sets a clip (`W`/`W*`), the construction is kept and the
     * paint becomes `n` (or `h n`, see below), because everything up to the
     * matching `Q` is clipped by this path (ISO 32000-1, 8.5.4) and dropping it
     * would let all of that escape and paint over the rest of the page. The clip's
     * own coordinates survive, which is the documented price of keeping the clip.
     *
     * `s`, `b` and `b*` close the current subpath before painting (8.5.3), so a
     * bare `n` would lose that close; [CLOSING_PAINT_OPERATORS] gets an explicit
     * `h` first instead. `PageRenderer` closes before computing a pending clip for
     * exactly those three operators and no others, so this mirrors it.
     */
    private fun paintPath(op: Operation, out: MutableList<Operation>) {
        val hit = pathSegments.isNotEmpty() &&
            (pathIntersectsRedaction(strokes = op.operator in STROKING_PAINT_OPERATORS) || patternPaintMeetsRedaction(op.operator))
        when {
            !hit -> { out.addAll(pathOps); out.add(op) }
            pathClips -> {
                removals++
                out.addAll(pathOps)
                if (op.operator in CLOSING_PAINT_OPERATORS) out.add(Operation("h", emptyList()))
                out.add(Operation("n", emptyList()))
            }
            else -> removals++ // construction and paint go together
        }
        // The paint operator is what makes a pending `W` take effect (8.5.4).
        // Record the clip's page-space boundary so a later `sh` can be judged
        // by the region it actually paints.
        if (pathClips && pathSegments.isNotEmpty()) {
            val edges = pathSegments.map { pageBoxOf(it) }
            val bbox = SegmentBounds(
                edges.minOf { it.minX }, edges.minOf { it.minY },
                edges.maxOf { it.maxX }, edges.maxOf { it.maxY },
            )
            gs = gs.copy(clips = gs.clips + ClipRecord(edges, bbox))
        }
        resetPath()
    }

    /** One user-space segment box mapped through the current CTM into page space. */
    private fun pageBoxOf(seg: SegmentBounds): SegmentBounds {
        val corners = listOf(
            gs.ctm.transformPoint(seg.minX, seg.minY), gs.ctm.transformPoint(seg.maxX, seg.minY),
            gs.ctm.transformPoint(seg.minX, seg.maxY), gs.ctm.transformPoint(seg.maxX, seg.maxY),
        )
        return SegmentBounds(
            corners.minOf { it.first }, corners.minOf { it.second },
            corners.maxOf { it.first }, corners.maxOf { it.second },
        )
    }

    /**
     * Does the current clip put a `sh` in reach of a region? `sh` paints the
     * whole clipping region (8.7.4.3), so it is judged by the clip's boundary,
     * the rule paths get: remove when the visible edge crosses a region or the
     * effective clip sits wholly inside one; keep when the clip merely
     * surrounds the region (the black box covers it, like a full-page
     * background) or stays clear of it. Unclipped means page-sized: keep.
     */
    private fun shadingIntersectsRedaction(): Boolean {
        if (rectangles.isEmpty() || gs.clips.isEmpty()) return false
        for (clip in gs.clips) {
            for (e in clip.edges) {
                if (rectangles.any { r -> e.minX < r.right && e.maxX > r.left && e.minY < r.top && e.maxY > r.bottom }) {
                    return true
                }
            }
        }
        // Effective clip: the intersection of every installed clip's box.
        val l = gs.clips.maxOf { it.bbox.minX }
        val b = gs.clips.maxOf { it.bbox.minY }
        val r = gs.clips.minOf { it.bbox.maxX }
        val t = gs.clips.minOf { it.bbox.maxY }
        if (l >= r || b >= t) return true // empty clip paints nothing; dropping is harmless
        return rectangles.any { reg -> l >= reg.left && r <= reg.right && b >= reg.bottom && t <= reg.top }
    }

    /**
     * A stream that ends mid-path (malformed, but real) leaves construction ops
     * buffered. They painted nothing, so emitting them changes no pixels, but their
     * coordinates are content all the same: one in a region is dropped for exactly
     * the reason a painted one is, and one outside every region is written out so
     * the rewrite stays faithful to everything not deliberately removed.
     *
     * A pending `W` is not honoured: a clip only takes effect once a painting
     * operator ends the path object (ISO 32000-1, 8.5.4), and here there is no
     * painting operator and nothing after it left to clip.
     */
    private fun flushUnpaintedPath(out: MutableList<Operation>) {
        val hit = pathSegments.isNotEmpty() && pathIntersectsRedaction(strokes = false)
        if (!hit) out.addAll(pathOps)
        resetPath()
    }

    private fun resetPath() {
        pathOps.clear()
        pathSegments.clear()
        pathClips = false
        currentX = 0.0; currentY = 0.0
        subpathStartX = 0.0; subpathStartY = 0.0
    }

    /**
     * Does the current path's ink touch a region? Tested per SEGMENT (see
     * [pathSegments]), not by one box for the whole path: a full-page background
     * rectangle's four edges each stay far from a region even though the
     * rectangle's OWN bounding box covers it, so testing that one aggregate box
     * would erase page-spanning art for a redaction anywhere on the page. A
     * signature or any shape whose actual ink enters a region still has a segment
     * that does, so it is still removed there; a donut whose hole boundary lies in
     * a region is removed through that subpath's own segments.
     *
     * The pen is padded in USER space, before the CTM maps a segment out, because
     * that is where a line width is measured (ISO 32000-1, 8.4.3.2). Padding
     * afterwards by a single scale factor would under-cover a stroke under an
     * anisotropic CTM: `1 0 0 10 0 0 cm` lays ten times as much ink up the page as
     * across it, and a redaction that under-covers ships ink it promised to remove.
     *
     * Padding by half the line width alone still under-covers: a miter join can
     * extend `miterLimit * lineWidth / 2` from a vertex (8.4.3.5; the default limit
     * is 10, so up to 5x the plain pad). Rather than padding only vertices, every
     * segment is padded by the larger amount: simpler, and the only place it
     * over-covers is a subpath's two open ends, the safe direction. `maxOf(1.0, …)`
     * floors the factor at the plain body pad, so a malformed or explicitly small
     * `M` cannot shrink the pad below what an unstroked segment already gets.
     */
    private fun pathIntersectsRedaction(strokes: Boolean): Boolean {
        if (rectangles.isEmpty() || pathSegments.isEmpty()) return false
        val pad = if (strokes) gs.lineWidth * maxOf(1.0, gs.miterLimit) / 2.0 else 0.0
        return pathSegments.any { seg ->
            boxIntersects(gs.ctm, seg.minX - pad, seg.minY - pad, seg.maxX + pad, seg.maxY + pad)
        }
    }

    /**
     * Whether [paint] fills or strokes with a tiling pattern over an area that meets a region. A
     * tiling pattern's cell is a content stream (ISO 32000-1, 8.7.3.1) that paints everywhere inside
     * the path, the region included, so the path's whole box counts, not its segments, and the
     * paint goes as an image does: a box over the cell would not take its text and images out (#1012).
     */
    private fun patternPaintMeetsRedaction(paint: String): Boolean {
        if (rectangles.isEmpty() || pathSegments.isEmpty()) return false
        val fills = paint in FILLING_PAINT_OPERATORS && gs.fillPattern?.let { it in tilingPatternNames } == true
        val strokes = paint in STROKING_PAINT_OPERATORS && gs.strokePattern?.let { it in tilingPatternNames } == true
        if (!fills && !strokes) return false
        val pad = if (strokes) gs.lineWidth * maxOf(1.0, gs.miterLimit) / 2.0 else 0.0
        return boxIntersects(
            gs.ctm,
            pathSegments.minOf { it.minX } - pad, pathSegments.minOf { it.minY } - pad,
            pathSegments.maxOf { it.maxX } + pad, pathSegments.maxOf { it.maxY } + pad,
        )
    }

    /** How far each font of the stream's resources reaches below and above the baseline, in ems, by name (#1017). */
    var fontBands: Map<String, Pair<Double, Double>> = emptyMap()

    /** A font that a graphics state sets, with what the maps above hold for a font of the resources. */
    class StateFont(val font: PdfFont, val type3: Type3Data?, val size: Double, val band: Pair<Double, Double>?)

    /** The fonts that the graphics states of the stream's resources set, by the name of the state (ISO 32000-1, 8.4.5, Table 58, #1070). */
    var stateFonts: Map<String, StateFont> = emptyMap()

    private fun setFont(font: PdfFont, type3: Type3Data?, size: Double, band: Pair<Double, Double>?) {
        gs = gs.copy(text = gs.text.copy(
            font = font, type3 = type3, fontSize = size,
            bandBottom = band?.first ?: DEFAULT_BAND_BOTTOM, bandTop = band?.second ?: DEFAULT_BAND_TOP,
        ))
    }

    /** The tiling patterns of the stream's resources by name (#1012). */
    var tilingPatternNames: Set<String> = emptySet()

    /* ─── Text showing ───────────────────────────────────────────────────── */

    /** Emit a `Tj`: keep it, or (if redacted) replace with an equivalent advance. */
    private fun emitShow(bytes: ByteArray?, out: MutableList<Operation>) {
        if (bytes == null) return
        // Text before any Tf still draws, in the substitute (PageRenderer.showText).
        val font = gs.text.font ?: missingFont
        val shown = show(bytes, font)
        if (shown.hit) {
            removals++
            compensation(shown)?.let { out.add(Operation("TJ", listOf(PdfArray(listOf(PdfReal(it)))))) }
        } else {
            out.add(Operation("Tj", listOf(PdfString(bytes))))
        }
        moveBy(shown)
    }

    /** Rebuild a `TJ` array, replacing redacted strings with equivalent spacing. */
    private fun emitTJ(array: PdfArray?, out: MutableList<Operation>) {
        if (array == null) return
        val font = gs.text.font ?: missingFont
        val items = ArrayList<PdfObject>(array.items.size)
        for (item in array.items) {
            when (item) {
                is PdfString -> {
                    val shown = show(item.bytes, font)
                    if (shown.hit) {
                        removals++
                        compensation(shown)?.let { items.add(PdfReal(it)) }
                    } else {
                        items.add(item)
                    }
                    moveBy(shown)
                }
                is PdfReal -> { items.add(item); adjustTextX(-item.value) }
                is PdfInt -> { items.add(item); adjustTextX(-item.value.toDouble()) }
                else -> items.add(item)
            }
        }
        out.add(Operation("TJ", listOf(PdfArray(items))))
    }

    /**
     * One shown string: how far it moves the pen in text space, along x, or along y
     * for a [vertical] font, and whether its glyphs touch a region.
     */
    private class Shown(val advance: Double, val vertical: Boolean, val hit: Boolean)

    private fun show(bytes: ByteArray, font: PdfFont): Shown {
        font.verticalMetrics(bytes)?.let { return showVertical(bytes, font, it) }
        val advance = advanceOf(bytes, font)
        return Shown(advance, vertical = false, hit = runIntersectsRedaction(advance))
    }

    /**
     * A string in a font that writes top to bottom (ISO 32000-1, 9.7.4.3), placed as
     * PageRenderer places it: each glyph hangs from the pen by its position vector, and
     * the pen moves by w1y x Tfs + Tc (+ Tw) with no horizontal scaling. Each glyph's
     * box over-covers along the column as [runIntersectsRedaction] does across a line.
     */
    private fun showVertical(bytes: ByteArray, font: PdfFont, metrics: List<PdfVerticalMetrics>): Shown {
        val t = gs.text
        val size = t.fontSize / 1000.0
        val hScale = t.horizontalScaling / 100.0
        val m = gs.ctm.concat(t.textMatrix).concat(KiteMatrix.translation(0.0, t.rise))
        var penY = 0.0
        var hit = false
        val lines = ArrayList<KiteRectangle>()
        var i = 0
        font.forEachGlyphAdvance(bytes) { width, isWordSpace ->
            val v = metrics.getOrNull(i++) ?: return@forEachGlyphAdvance
            // A column has its neighbours to the left and the right.
            val third = width * size * hScale / 3
            val inset = if (ofLines) third else 0.0
            val x = -v.originX * kotlin.math.abs(size)
            val y = penY - v.originY * size
            if ((!hit || ofLines) && rectangles.isNotEmpty()) {
                hit = hit or boxIntersects(m, x0 = x + inset, y0 = y - 0.35 * t.fontSize, x1 = x + width * size * hScale - inset, y1 = y + t.fontSize, ofText = true)
            }
            lines += boxOf(m, x + third, y - 0.35 * t.fontSize, x + 2 * third, y + t.fontSize)
            penY += v.displacement * size + t.charSpacing + (if (isWordSpace) t.wordSpacing else 0.0)
        }
        if (hit) removedLines += lines
        return Shown(penY, vertical = true, hit = hit)
    }

    /** Total text-space advance of [bytes], matching PageRenderer.totalAdvance and showTextType3. */
    private fun advanceOf(bytes: ByteArray, font: PdfFont): Double {
        val t = gs.text
        val sizeFactor = t.fontSize / 1000.0
        val hScale = t.horizontalScaling / 100.0
        var advance = 0.0
        t.type3?.let { type3 ->
            // A Type 3 width is in glyph space, which /FontMatrix maps to text space (ISO 32000-1, 9.6.5).
            for (b in bytes) {
                val code = b.toInt() and 0xFF
                advance += type3.widthFor(code) * type3.fontMatrix.a * t.fontSize + t.charSpacing +
                    (if (code == 0x20) t.wordSpacing else 0.0)
            }
            return advance * hScale
        }
        font.forEachGlyphAdvance(bytes) { width, isWordSpace ->
            advance += (width * sizeFactor + t.charSpacing + (if (isWordSpace) t.wordSpacing else 0.0)) * hScale
        }
        return advance
    }

    /**
     * The TJ number that moves the cursor as [shown] did (the renderer applies
     * `adjustTextX(-number)`), or null when font size / horizontal scale make it
     * ill-defined (then the advance is ~0 anyway). A vertical font's TJ number moves
     * the pen along the column, with no horizontal scaling (ISO 32000-1, 9.4.3).
     */
    private fun compensation(shown: Shown): Double? {
        val denom = if (shown.vertical) gs.text.fontSize else gs.text.fontSize * (gs.text.horizontalScaling / 100.0)
        if (kotlin.math.abs(denom) < 1e-9) return null
        // Six decimals: the rest is the error of the computation, and it goes into the file.
        return kotlin.math.round(-shown.advance * 1e9 / denom) / 1e6
    }

    // Every move below is in text space: translate first, then the text matrix,
    // as PageRenderer does. `concat` applies its argument first (ISO 32000-1, 9.4.2).
    private fun moveBy(shown: Shown) {
        val move = if (shown.vertical) KiteMatrix.translation(0.0, shown.advance) else KiteMatrix.translation(shown.advance, 0.0)
        gs = gs.copy(text = gs.text.copy(textMatrix = gs.text.textMatrix.concat(move)))
    }

    private fun adjustTextX(thousandths: Double) {
        val shift = thousandths / 1000.0 * gs.text.fontSize
        val move = if (gs.text.font?.isVertical == true) KiteMatrix.translation(0.0, shift)
        else KiteMatrix.translation(shift * (gs.text.horizontalScaling / 100.0), 0.0)
        gs = gs.copy(text = gs.text.copy(textMatrix = gs.text.textMatrix.concat(move)))
    }

    private fun moveText(tx: Double, ty: Double, setLeading: Boolean) {
        val moved = gs.text.lineMatrix.concat(KiteMatrix.translation(tx, ty))
        gs = gs.copy(text = gs.text.copy(lineMatrix = moved, textMatrix = moved, leading = if (setLeading) -ty else gs.text.leading))
    }

    /* ─── Geometry ───────────────────────────────────────────────────────── */

    /**
     * Does the current run (text-space x in [0,advance]) touch any redaction rect?
     *
     * The vertical extent is deliberately generous: tall accents (e.g. Å, Ĝ) rise
     * above a typical cap height and descenders (g, y, ç) drop below the baseline,
     * so a tight box could miss glyphs that visually overlap a region and leave
     * them un-redacted. We over-cover with ascent ~1.0em / descent ~0.35em. For a
     * redaction tool, removing slightly too much is correct; missing content is not.
     */
    private fun runIntersectsRedaction(advance: Double): Boolean {
        if (rectangles.isEmpty()) return false
        val fs = gs.text.fontSize
        // The font's own reach, its /FontBBox or a Type 3 font's through /FontMatrix, where it
        // passes the 0.35 em below and 1 em above the baseline that most fonts keep to (#1017).
        val ascent = fs * gs.text.bandTop
        val descent = -fs * gs.text.bandBottom
        val pad = strokePadInTextSpace()
        // The rise is in text space too, under the text matrix (9.3.7).
        val m = gs.ctm.concat(gs.text.textMatrix).concat(KiteMatrix.translation(0.0, gs.text.rise))
        val x0 = minOf(0.0, advance)
        val x1 = maxOf(0.0, advance)
        val hit = if (ofLines) boxIntersects(m, x0, y0 = fs * (0.4 / 3), x1 = x1, y1 = fs * (1.4 / 3), ofText = true)
        else boxIntersects(m, x0 = x0 - pad, y0 = -descent - pad, x1 = x1 + pad, y1 = ascent + pad)
        if (hit) removedLines += boxOf(m, x0, fs * (0.4 / 3), x1, fs * (1.4 / 3))
        return hit
    }

    /**
     * Half the line width in text space when the render mode strokes the glyph outlines (1, 2, 5
     * and 6; ISO 32000-1, 9.3.6), as [pathIntersectsRedaction] pads a stroke; else 0 (#1017).
     */
    private fun strokePadInTextSpace(): Double {
        if (gs.text.renderMode !in STROKING_RENDER_MODES) return 0.0
        val t = gs.text.textMatrix
        val scale = kotlin.math.sqrt(kotlin.math.abs(t.a * t.d - t.b * t.c)).takeIf { it > 1e-9 } ?: return gs.lineWidth
        return gs.lineWidth * maxOf(1.0, gs.miterLimit) / 2.0 / scale
    }

    /**
     * Handle a `Do` XObject invocation. Images intersecting a region are dropped
     * (and their name recorded so the caller can prune the resource entry); every
     * form XObject invocation is recorded as a [FormHit] (kept in the stream: the
     * caller recurses in to redact its content, mapping the region into the form's
     * space) so nested content in a region is never silently retained.
     */
    private fun handleDo(op: Operation, out: MutableList<Operation>) {
        val xobjectName = name(op, 0)
        if (xobjectName != null && xobjectName in imageXObjectNames) {
            if (imageBoxIntersects() && imagePixels) {
                val unit = unitRects()
                if (unit != null) {
                    // The pixels under the regions go, so the sequence around this Do lost content (#1008).
                    removals++
                    imageHits.add(ImageHit(xobjectName, out.size, unit))
                    out.add(op)
                    return
                }
            }
            if (imageBoxIntersects()) {
                droppedImageNames.add(xobjectName)
                removals++
                return // drop the draw op
            }
            survivingImageNames.add(xobjectName)
            out.add(op)
            return
        }
        if (xobjectName != null && xobjectName in formXObjectNames) {
            recordFormHit(xobjectName, out.size)
        }
        out.add(op)
    }

    /**
     * Record a [FormHit] for this form invocation, carrying the redaction
     * rectangles mapped into the form's own coordinate space. The mapping is
     * `formSpace = (ctm ∘ formMatrix)⁻¹` applied to each page-space rect.
     *
     * Every invocation is recorded, whether or not it paints into a region;
     * [FormHit.intersects] carries which. The caller needs both kinds: an
     * invocation that misses every region needs no redaction, but it does need the
     * form's original object left alone, and only the caller knows whether some
     * other invocation of the same form was about to rewrite it.
     *
     * The test is the mapped rects against the form's `/BBox`, the box outside
     * which a form paints nothing (ISO 32000-1, 8.10.2), and then [reachesOutside]. Two conservative fallbacks,
     * because a redaction must never no-op on content it cannot reason about: a
     * singular matrix passes the page-space rects through unchanged and counts as
     * intersecting, and so does a form whose `/BBox` the caller could not read.
     */
    private fun recordFormHit(xobjectName: String, opIndex: Int) {
        val formMatrix = formMatrices[xobjectName] ?: KiteMatrix.IDENTITY
        // model→page transform seen by content drawn inside the form.
        val toPage = gs.ctm.concat(formMatrix)
        val inv = toPage.invert()
        val mapped = ArrayList<KiteRectangle>(rectangles.size)
        for (r in rectangles) {
            if (inv == null) {
                // Can't map into form space. Pass the page-space rect through so
                // the recursion still attempts redaction (conservative).
                mapped.add(r)
                continue
            }
            val corners = listOf(
                inv.transformPoint(r.left, r.bottom), inv.transformPoint(r.right, r.bottom),
                inv.transformPoint(r.left, r.top), inv.transformPoint(r.right, r.top),
            )
            val minX = corners.minOf { it.first }
            val maxX = corners.maxOf { it.first }
            val minY = corners.minOf { it.second }
            val maxY = corners.maxOf { it.second }
            mapped.add(KiteRectangle(left = minX, bottom = minY, right = maxX, top = maxY))
        }
        val bbox = formBBoxes[xobjectName]
        val meets = inv == null || bbox == null || mapped.any { overlaps(it, bbox) }
        val hit = FormHit(xobjectName, mapped, opIndex, meets, gs.lineWidth, gs.miterLimit, gs.text)
        formXObjectHits.add(if (!meets && reachesOutside(hit)) hit.copy(intersects = true) else hit)
    }

    /** Records the soft mask group [group] that the `gs` of [extGStateName] at [opIndex] installs (#631). */
    private fun recordSoftMaskHit(extGStateName: String, group: io.github.yuroyami.kitepdf.core.parser.PdfStream, opIndex: Int) {
        val matrix = (group.dict["Matrix"] as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.let { arr ->
            val v = arr.mapNotNull { (it as? io.github.yuroyami.kitepdf.core.parser.PdfReal)?.value ?: (it as? io.github.yuroyami.kitepdf.core.parser.PdfInt)?.value?.toDouble() }
            if (v.size == 6) KiteMatrix(v[0], v[1], v[2], v[3], v[4], v[5]) else null
        } ?: KiteMatrix.IDENTITY
        val inv = gs.ctm.concat(matrix).invert()
        val mapped = rectangles.map { r ->
            if (inv == null) r else {
                val corners = listOf(
                    inv.transformPoint(r.left, r.bottom), inv.transformPoint(r.right, r.bottom),
                    inv.transformPoint(r.left, r.top), inv.transformPoint(r.right, r.top),
                )
                KiteRectangle(corners.minOf { it.first }, corners.minOf { it.second }, corners.maxOf { it.first }, corners.maxOf { it.second })
            }
        }
        val bbox = (group.dict["BBox"] as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.let { arr ->
            val v = arr.mapNotNull { (it as? io.github.yuroyami.kitepdf.core.parser.PdfReal)?.value ?: (it as? io.github.yuroyami.kitepdf.core.parser.PdfInt)?.value?.toDouble() }
            if (v.size == 4) KiteRectangle(minOf(v[0], v[2]), minOf(v[1], v[3]), maxOf(v[0], v[2]), maxOf(v[1], v[3])) else null
        }
        if (inv != null && bbox != null && mapped.none { overlaps(it, bbox) }) return
        softMaskHits.add(FormHit(extGStateName, mapped, opIndex, true, gs.lineWidth, gs.miterLimit, gs.text))
    }

    /** Do two rectangles share area? Touching edges do not count, as in [boxIntersects]. */
    private fun overlaps(a: KiteRectangle, b: KiteRectangle): Boolean =
        a.left < b.right && a.right > b.left && a.bottom < b.top && a.top > b.bottom

    /** Image XObjects (and inline images) are painted into the unit square under the CTM. */
    private fun imageBoxIntersects(): Boolean {
        if (rectangles.isEmpty()) return false
        return boxIntersects(gs.ctm, 0.0, 0.0, 1.0, 1.0)
    }

    /**
     * The regions mapped into the unit square of an image drawn under the CTM, each clipped to
     * the square, or null when the CTM is singular. A region rotated against the image maps to
     * the box around it, which blanks more pixels, never fewer.
     */
    private fun unitRects(): List<KiteRectangle>? {
        val inv = gs.ctm.invert() ?: return null
        return rectangles.mapNotNull { r ->
            val corners = listOf(
                inv.transformPoint(r.left, r.bottom), inv.transformPoint(r.right, r.bottom),
                inv.transformPoint(r.left, r.top), inv.transformPoint(r.right, r.top),
            )
            val left = corners.minOf { it.first }.coerceAtLeast(0.0)
            val right = corners.maxOf { it.first }.coerceAtMost(1.0)
            val bottom = corners.minOf { it.second }.coerceAtLeast(0.0)
            val top = corners.maxOf { it.second }.coerceAtMost(1.0)
            if (left < right && bottom < top) KiteRectangle(left, bottom, right, top) else null
        }
    }

    /** Map the box [x0,y0,x1,y1] through [m] and test its AABB against every rect. */
    private fun boxIntersects(m: KiteMatrix, x0: Double, y0: Double, x1: Double, y1: Double, ofText: Boolean = false): Boolean {
        val box = boxOf(m, x0, y0, x1, y1)
        var met = false
        for ((i, r) in rectangles.withIndex()) {
            if (overlap(box, r)) {
                if (!ofLines) return true
                met = true
                if (ofText) linesMet.add(i)
            }
        }
        return met
    }

    private fun overlap(a: KiteRectangle, b: KiteRectangle) = a.left < b.right && a.right > b.left && a.bottom < b.top && a.top > b.bottom

    /** The upright box around [x0,y0,x1,y1] mapped through [m]. */
    private fun boxOf(m: KiteMatrix, x0: Double, y0: Double, x1: Double, y1: Double): KiteRectangle {
        val corners = listOf(m.transformPoint(x0, y0), m.transformPoint(x1, y0), m.transformPoint(x0, y1), m.transformPoint(x1, y1))
        return KiteRectangle(corners.minOf { it.first }, corners.minOf { it.second }, corners.maxOf { it.first }, corners.maxOf { it.second })
    }

    /**
     * Notes the regions of [ofLines] whose line an earlier redaction took out, so that they count as met.
     * The thin box of turned text says too little of where its line was, so it never counts.
     */
    private fun noteRemovedBefore() {
        if (!ofLines) return
        for ((i, r) in rectangles.withIndex()) {
            if (minOf(r.width, r.height) >= THIN && removedBefore.any { overlap(it, r) }) linesMet.add(i)
        }
    }

    /* ─── Operand helpers ────────────────────────────────────────────────── */

    private fun matrix(op: Operation) =
        KiteMatrix(num(op, 0), num(op, 1), num(op, 2), num(op, 3), num(op, 4), num(op, 5))

    private fun num(op: Operation, i: Int): Double = when (val v = op.operands.getOrNull(i)) {
        is PdfInt -> v.value.toDouble()
        is PdfReal -> v.value
        else -> 0.0
    }

    private fun name(op: Operation, i: Int): String? = (op.operands.getOrNull(i) as? PdfName)?.value

    private fun bytesOf(o: PdfObject?): ByteArray? = (o as? PdfString)?.bytes
}

/** Painting operators that lay ink down with the pen, so their bounds need padding. */
private val STROKING_PAINT_OPERATORS = setOf("S", "s", "B", "B*", "b", "b*")

/** The painting operators that fill their path (ISO 32000-1, 8.5.3.1, Table 60). */
private val FILLING_PAINT_OPERATORS = setOf("f", "F", "f*", "B", "B*", "b", "b*")

/** Painting operators that close the current subpath before painting (ISO 32000-1, 8.5.3). */
private val CLOSING_PAINT_OPERATORS = setOf("s", "b", "b*")

/** The entries of a marked-content property list that hold the text of its content (ISO 32000-1, 14.9.3 to 14.9.5; #1008). */
internal val REPLACEMENT_TEXT_KEYS: List<String> = listOf("ActualText", "Alt", "E")

/** The reach of a font's ink below and above its baseline, in ems, when its /FontBBox says no more (#1017). */
internal const val DEFAULT_BAND_BOTTOM = -0.35
internal const val DEFAULT_BAND_TOP = 1.0

/** The text render modes that stroke the glyph outlines (ISO 32000-1, 9.3.6, Table 106). */
private val STROKING_RENDER_MODES = setOf(1, 2, 5, 6)

/** A box of a line thinner than this, in points, does not show which line it is of. */
private const val THIN = 0.5
