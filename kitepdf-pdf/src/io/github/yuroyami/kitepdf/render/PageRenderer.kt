package io.github.yuroyami.kitepdf.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.PdfAnnotation.Subtype
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.content.Operation
import io.github.yuroyami.kitepdf.core.font.PdfFont
import io.github.yuroyami.kitepdf.core.font.PdfVerticalMetrics
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.font.VerticalForms
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.render.ExtGState
import io.github.yuroyami.kitepdf.core.render.GraphicsStack
import io.github.yuroyami.kitepdf.core.render.GraphicsState
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitepdf.core.render.KitePattern
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.KiteRenderingIntent
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.KiteTransfer
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.TextState
import io.github.yuroyami.kitepdf.core.render.applyExtGState
import io.github.yuroyami.kitepdf.core.render.pdfStrokeStyle
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import io.github.yuroyami.kitepdf.core.render.withColorRendering
import io.github.yuroyami.kitepdf.missingAsNull

/**
 * The content-stream interpreter. It translates parsed [Operation]s into
 * `KiteCanvas` draw calls while maintaining the full PDF graphics-state stack
 * (ISO 32000-1 §8 + §9).
 *
 * Architecture mirrors MuPDF's pdf_processor / pdf_op_run.c:
 *   1. Walk operations one by one.
 *   2. Mutate the [GraphicsStack] for state-changing ops.
 *   3. Accumulate path construction in a [KitePath.Builder].
 *   4. On paint operators, hand the path off to the device.
 *   5. Inside `BT…ET`, run the text state machine (Tm/Tlm/Tj/TJ/'/" etc.).
 *
 * The interpreter is *single-pass and stateless w.r.t. previous pages*: every
 * call to [render] starts with a fresh state stack.
 */
public class PageRenderer(
    canvas: KiteCanvas,
    private val resolver: IndirectResolver,
    /**
     * The document's live form values, when a reader is filling the form. A widget whose field
     * has a value here is drawn from that value, not from the appearance the file stores, and a
     * field this state hides is not drawn at all. Null renders the file as it arrived.
     */
    private val formState: io.github.yuroyami.kitepdf.PdfFormState? = null,
) {

    /** [PageRenderer] whose render stops between operators once [cancellation] reads true (#188). */
    public constructor(
        canvas: KiteCanvas,
        resolver: IndirectResolver,
        formState: io.github.yuroyami.kitepdf.PdfFormState?,
        cancellation: io.github.yuroyami.kitepdf.core.KiteCancellation?,
    ) : this(canvas, resolver, formState) {
        this.cancellation = cancellation
    }

    /** Stops the render between operators once it reads true (#188). */
    private var cancellation: io.github.yuroyami.kitepdf.core.KiteCancellation? = null

    /**
     * Renders the page as it prints (#951): each annotation by its Print and Hidden flags, not its
     * NoView flag (ISO 32000-1, 12.5.3), and the layers in their print states (8.11.4.4).
     */
    internal var forPrint: Boolean = false

    /** A text field's widget and the value a reader edits in it, which it draws in place of the value of the form (#1305). */
    internal var editedText: Pair<io.github.yuroyami.kitepdf.PdfAnnotation, String>? = null

    /**
     * The canvas the content draws on: the caller's, or a [KnockoutCanvas] over it while a
     * non-isolated knockout group whose paints blend renders (#308).
     */
    private var canvas: KiteCanvas = canvas


    /** The document's cache of parsed content, when [resolver] is a whole document (#118). */
    private val document: io.github.yuroyami.kitepdf.PdfDocument? = resolver as? io.github.yuroyami.kitepdf.PdfDocument

    /** The operations of the content that object [objectNumber] holds, from the document's cache when there is one. */
    private fun cachedOperations(objectNumber: Long?, parse: () -> List<Operation>): List<Operation> =
        objectNumber?.let { number -> document?.operations(number, parse) } ?: parse()

    // W/W* push a clip on the canvas, but the canvas keeps its own clip stack
    // separate from the PDF q/Q graphics-state stack. Track how many clips are
    // active so Q can pop exactly the ones pushed since its matching q,
    // otherwise clips leak past Q and can wrongly clip the rest of the page.
    private var activeClipCount = 0
    private val clipSaveStack = ArrayDeque<Int>()

    // W/W* mark the current path as a *pending* clip; per §8.5.4 the clip only
    // takes effect AFTER the next path-painting operator (S/f/B/n/…) has painted.
    // 0 = none, 1 = W (nonzero), 2 = W* (even-odd). Applied and cleared by the
    // painting op via [applyPendingClip].
    private var pendingClip = 0

    // Type3 fonts: parsed char-proc data per font instance, plus the
    // d1-uncolored flag. While true (inside a d1 glyph proc) every colour
    // operator is a spec no-op so the glyph paints with the caller's fill
    // colour (§9.6.5).
    private var type3Data = HashMap<PdfFont, Type3Data?>()
    /** Colour operators are ignored: in a d1 Type 3 glyph (9.6.5) and in an uncoloured tiling cell (8.7.3.3). */
    private var type3IgnoreColor = false

    // Text render modes 4..7: glyph outlines accumulate here in USER
    // space across the whole BT..ET block; ET intersects the union with the
    // clip (§9.3.3: the text clip applies after the text object ends and
    // persists to the enclosing Q, which activeClipCount already models).
    private var pendingTextClip: KitePath.Builder? = null

    /** How many Type 3 char procs are running, so a stray `d1` in page content clips nothing. */
    private var type3Depth = 0

    /** An XObject with the indirect object number it resolved from (null for
     *  the rare ref-less inline entry). The number keys the decoded caches. */
    public class XObjectSlot(public val objectNumber: Long?, public val stream: PdfStream)

    /**
     * What one content stream draws with: the entries of its `/Resources` dictionary [dict], each
     * read when an operator first names it, as MuPDF looks a resource up (ISO 32000-1, 7.8.3). A
     * writer that gives every page one dictionary of all its fonts and images made each page load
     * them all (#1055).
     */
    private inner class StreamResources(dict: PdfDictionary?) {
        val colorSpaces: ColorSpaceTable = ColorSpaceTable(ContentStreamParser.colorSpaces(dict, resolver))
        val properties: Map<String, PdfObject> by lazy(LazyThreadSafetyMode.NONE) { entries("Properties") }

        /**
         * The operations of the streams that borrow these resources, a form or a Type 3 glyph without
         * its own, by object number (#1088). They stay within the budget of the document's cache.
         */
        private val borrowed = HashMap<Long, List<Operation>>()
        private var borrowedBytes = 0L

        private val resources = dict
        private val fonts by lazy(LazyThreadSafetyMode.NONE) { Entries(entries("Font"), ::loadFont) }
        private val xobjects by lazy(LazyThreadSafetyMode.NONE) { Entries(entries("XObject"), ::loadXObject) }
        private val extGStates by lazy(LazyThreadSafetyMode.NONE) { Entries(entries("ExtGState"), ::loadExtGState) }
        private val shadings by lazy(LazyThreadSafetyMode.NONE) { Entries(entries("Shading")) { loadShading(it, resources, colorSpaces) } }
        private val patterns by lazy(LazyThreadSafetyMode.NONE) { Entries(entries("Pattern")) { loadPattern(it, resources, colorSpaces) } }

        private fun entries(category: String): Map<String, PdfObject> = resources?.getDict(category, resolver)?.map ?: emptyMap()

        fun font(name: String?): PdfFont? = fonts[name]
        fun xobject(name: String): XObjectSlot? = xobjects[name]
        fun extGState(name: String): ExtGStateUse? = extGStates[name]
        fun shading(name: String): KiteShading? = shadings[name]
        fun pattern(name: String): KitePattern? = patterns[name]

        fun borrowedOperations(objectNumber: Long?, parse: () -> List<Operation>): List<Operation> {
            borrowed[objectNumber]?.let { return it }
            val parsed = parse()
            val bytes = ContentStreamParser.retainedBytes(parsed)
            if (objectNumber != null && borrowedBytes + bytes <= (document?.operationCacheBudgetBytes ?: 0L)) {
                borrowed[objectNumber] = parsed
                borrowedBytes += bytes
            }
            return parsed
        }
    }

    /** A graphics state parameter dictionary: its [state], and the font that its `/Font` sets, if any (#1070). */
    private inner class ExtGStateUse(val state: ExtGState, private val fontEntry: ExtGStateFont?) {
        val fontSize: Double get() = fontEntry?.size ?: 0.0
        val font: PdfFont? by lazy(LazyThreadSafetyMode.NONE) { fontEntry?.let { loadFont(it.font) } }
    }

    /** The entries of one resource category, each made by [load] when it is first named, and kept, also when it does not read. */
    private class Entries<V : Any>(private val raw: Map<String, PdfObject>, private val load: (PdfObject) -> V?) {
        private val loaded = HashMap<String, V?>()

        operator fun get(name: String?): V? {
            loaded[name]?.let { return it }
            val value = raw[name] ?: return null
            if (name == null || name in loaded) return null
            return load(value).also { loaded[name] = it }
        }
    }

    /** The resources of each form that has its own, by the form's object number, so a form drawn N times (stamps, icons) reads them once. */
    private var formResourceCache = HashMap<Long, StreamResources>()

    /** The resources of the page being drawn, also those of the forms and Type 3 fonts without their own (ISO 32000-1, 7.8.3, #767). */
    private var pageStreamResources: StreamResources = StreamResources(null)

    /** The resources of each Type 3 font that has its own (#1088). */
    private var type3Resources = HashMap<Type3Data, StreamResources>()

    /** The table of each soft mask transfer function, built once per function. */
    private var maskTransfers = HashMap<KiteFunction, KiteMaskTransfer>()

    // ─── Optional content (layers) ───────────────────────────────────────────
    // Marked-content sections introduced by `BDC /OC <ocg>` are suppressed when
    // the referenced OCG/OCMD is hidden in the document's default configuration
    // (ISO 32000-1 §8.11). markedContentStack tracks every open BMC/BDC so EMC
    // pops the matching one; ocHiddenDepth counts how many open sections are
    // currently hiding content. Painting is skipped while it is > 0.
    private val markedContentStack = ArrayDeque<MarkedSection>()
    private var ocHiddenDepth = 0

    /**
     * One open marked-content section: whether it hides its content, its marked-content id
     * (ISO 32000-1, 14.7.4.2), [NO_MCID] for none, or [ARTIFACT] for an `/Artifact`, and whether
     * a form opened it (#208).
     */
    private class MarkedSection(val hidden: Boolean, val id: Int, val inForm: Boolean = false, val actualText: ActualText? = null)

    /** The `/ActualText` of one marked-content sequence: it replaces the text drawn inside (ISO 32000-1, 14.9.4). */
    internal class ActualText(val text: String)

    /** The outermost `/ActualText` around the content being drawn, or null (#468). */
    internal val currentActualText: ActualText?
        get() = markedContentStack.firstOrNull { it.actualText != null }?.actualText

    /**
     * The marked-content id of the page content being drawn, which a tagged PDF's structure
     * points at, or null. Null inside an artifact. The ids a form gives belong to the form's own
     * stream, so inside a form the id is the one the page put around it (#208, #427).
     */
    internal val currentMcid: Int?
        get() {
            var id: Int? = null
            for (i in markedContentStack.indices.reversed()) {
                val section = markedContentStack[i]
                if (section.id == ARTIFACT) return null
                if (id == null && section.id >= 0 && !section.inForm) id = section.id
            }
            return id
        }

    // Nesting past MAX_MARKED_CONTENT_DEPTH is counted here, not stored (#166).
    private var markedContentOverflow = 0

    // True once this page dropped a clip past MAX_CLIP_DEPTH, so it warns once (#335).
    private var clipCapWarned = false

    /** The deepest marked-content nesting the last render stored. For tests. */
    internal var deepestMarkedContent: Int = 0
        private set

    // Where the content stream being interpreted starts: a Q never pops
    // clipSaveStack, which grows by one per q, below clipSaveFloor, and an EMC
    // never pops markedContentStack below markedContentFloor. See StreamScope.
    private var clipSaveFloor = 0
    private var markedContentFloor = 0

    /**
     * The face for text whose font is missing from the resources: Helvetica,
     * the substitute ISO 32000-1, 9.6.2.2 asks for and the one MuPDF uses, so
     * the text paints and advances by real widths (#139, #142).
     */
    private val missingFont: PdfFont by lazy {
        PdfFont.from(
            PdfDictionary(linkedMapOf<String, PdfObject>(
                "Type" to PdfName("Font"), "Subtype" to PdfName("Type1"), "BaseFont" to PdfName("Helvetica"),
            )),
            resolver,
        )
    }
    private var optionalContent: io.github.yuroyami.kitepdf.PdfOptionalContent? = null

    /** The page's default (initial) CTM. Pattern matrices are relative to it. */
    private var pageBaseCtm: KiteMatrix = KiteMatrix.IDENTITY

    /**
     * The default space of the content stream being run: the page's, a form's once its
     * /Matrix applies, a tiling cell's or a Type 3 glyph's. A pattern matrix maps to it
     * (ISO 32000-1, 8.7.3.1), so a pattern inside a form moves with the form (#93).
     */
    private var patternBaseCtm: KiteMatrix = KiteMatrix.IDENTITY

    /** The page crop box, so a soft mask whose /BBox cannot be read still covers only the page (#255). */
    private var pageCropBox: io.github.yuroyami.kitepdf.core.KiteRectangle? = null

    /** How far the page shows turned, which an annotation with NoRotate does not follow (#1080). */
    private var pageRotation: Int = 0

    /** Form-XObject nesting depth. It guards self/transitively-recursive `Do`. */
    private var formDepth = 0

    /**
     * Operations dispatched for the current page, including every tiling-cell
     * and form-XObject replay. Once past [MAX_DISPATCHED_OPS], [dispatch]
     * becomes a no-op so an adversarial stream (millions of ops, or a small
     * pattern replayed thousands of times) terminates instead of rendering
     * forever. The page finishes with whatever was painted.
     */
    private var dispatchedOps = 0L

    /** True once [cancellation] read true: every later operator is skipped. */
    private var cancelled = false

    /** True while content must not be painted (inside a hidden OC section). */
    private fun ocHidden(): Boolean = ocHiddenDepth > 0

    /**
     * The page's own resources, kept for the fallback the spec asks for: a
     * form XObject or a Type3 char proc with no `/Resources` of its own reads
     * the page's (ISO 32000-1, 7.8.3 and 9.6.5), rather than seeing nothing.
     */
    private var pageResources: PdfDictionary? = null

    /**
     * Paints only the annotations [annotations] accepts, and none of the page's own content.
     *
     * A viewer that keeps a drawn page and redraws its form on top uses this: the page is
     * rasterized once without its widgets, and each changed field is painted over it, so a value
     * a script writes twenty times a second costs twenty small redraws and not twenty pages.
     */
    public fun renderAnnotations(
        page: PdfPage,
        deviceCtm: KiteMatrix = defaultDeviceCtm(page),
        annotations: (io.github.yuroyami.kitepdf.PdfAnnotation) -> Boolean = { true },
    ) {
        // Its warnings reach the document's listener, with the page (#899).
        io.github.yuroyami.kitepdf.core.KiteWarningScope.with(page.internalDocument.warnings, page.internalDocument, page.index) {
            // An image decode reads the cancellation too, so one large image cannot hold the render (#905).
            val finished = io.github.yuroyami.kitepdf.core.runCancellableDecodes(cancellation) {
                renderAnnotationsScoped(page, deviceCtm, annotations)
            }
            if (!finished) cancelled = true
        }
    }

    private fun renderAnnotationsScoped(
        page: PdfPage,
        deviceCtm: KiteMatrix,
        annotations: (io.github.yuroyami.kitepdf.PdfAnnotation) -> Boolean,
    ) {
        if (pageResources !== page.resources) {
            pageResources = page.resources
            pageStreamResources = StreamResources(page.resources)
            blendingForms.clear()
            maskingForms.clear()
        }
        optionalContent = if (forPrint) page.internalDocument.printLayers else page.internalDocument.layers
        activeClipCount = 0
        clipSaveStack.clear()
        pendingClip = 0
        pageBaseCtm = deviceCtm
        patternBaseCtm = deviceCtm
        pageCropBox = page.displayBox
        pageRotation = page.rotationNormalized
        pageDeviceBounds = deviceBounds(page.displayBox, deviceCtm)
        formDepth = 0
        dispatchedOps = 0L
        markedContentStack.clear()
        ocHiddenDepth = 0
        clipCapWarned = false
        nestingCapWarned = false
        canvas.beginPage(page.rotatedWidth, page.rotatedHeight, deviceCtm)
        try {
            renderAnnotations(page, GraphicsStack(GraphicsState(ctm = deviceCtm)), annotations)
        } finally {
            canvas.endPage()
        }
    }

    /**
     * Paints [page] under [deviceCtm], then the annotations that [annotations]
     * accepts. `{ false }` leaves the page content on its own (#133).
     */
    public fun render(
        page: PdfPage,
        deviceCtm: KiteMatrix = defaultDeviceCtm(page),
        annotations: (io.github.yuroyami.kitepdf.PdfAnnotation) -> Boolean = { true },
    ) {
        // Its warnings reach the document's listener, with the page (#899).
        io.github.yuroyami.kitepdf.core.KiteWarningScope.with(page.internalDocument.warnings, page.internalDocument, page.index) {
            // An image decode reads the cancellation too, so one large image cannot hold the render (#905).
            val finished = io.github.yuroyami.kitepdf.core.runCancellableDecodes(cancellation) {
                renderScoped(page, deviceCtm, annotations)
            }
            if (!finished) cancelled = true
        }
    }

    private fun renderScoped(
        page: PdfPage,
        deviceCtm: KiteMatrix,
        annotations: (io.github.yuroyami.kitepdf.PdfAnnotation) -> Boolean,
    ) {
        if (pageResources !== page.resources) {
            pageResources = page.resources
            pageStreamResources = StreamResources(page.resources)
            blendingForms.clear()
            maskingForms.clear()
        }
        val resources = pageStreamResources
        val state = GraphicsStack(GraphicsState(ctm = deviceCtm))
        activeClipCount = 0
        clipSaveStack.clear()
        pendingClip = 0
        pageBaseCtm = deviceCtm
        patternBaseCtm = deviceCtm
        pageCropBox = page.displayBox
        pageRotation = page.rotationNormalized
        pageDeviceBounds = deviceBounds(page.displayBox, deviceCtm)
        formDepth = 0
        dispatchedOps = 0L
        cancelled = false
        optionalContent = if (forPrint) page.internalDocument.printLayers else page.internalDocument.layers
        markedContentStack.clear()
        ocHiddenDepth = 0
        clipCapWarned = false
        nestingCapWarned = false
        markedContentOverflow = 0
        deepestMarkedContent = 0
        clipSaveFloor = 0
        markedContentFloor = 0
        // A stray d1 on an earlier page must not freeze this page's colours (#52).
        type3IgnoreColor = false
        val pathBuilder = KitePath.Builder()

        // Size the device surface for the ROTATED page: pageToDeviceBase() maps
        // into [0,rotatedWidth] x [0,rotatedHeight], so width/height must be
        // swapped for /Rotate 90/270 to match.
        canvas.beginPage(page.rotatedWidth, page.rotatedHeight, deviceCtm)
        var grouped = false
        try {
            grouped = beginPageGroup(page, deviceCtm, annotations)
            // One operation at a time: a long content stream is drawn as it is parsed (#978).
            page.forEachOperation(resources.colorSpaces) { op ->
                dispatch(op, state, pathBuilder, resources)
                // Past the operator budget or once cancelled, dispatch draws nothing more, so the parse can stop.
                !cancelled && dispatchedOps <= MAX_DISPATCHED_OPS
            }
            // Page content may leave the graphics stack unbalanced (a stray `cm`
            // with no matching q/Q). Annotations must render on a clean page CTM,
            // not that leftover state, else an unbalanced cm skews every annotation.
            // Also drop any clips the page content left active.
            while (activeClipCount > 0) { canvas.popClip(); activeClipCount-- }
            // Nor may an unclosed q or hidden layer in the page content reach the
            // annotations: their visibility is their own (ISO 32000-1, 12.5.2, #53).
            clipSaveStack.clear()
            clipSaveFloor = 0
            pendingClip = 0
            markedContentStack.clear()
            markedContentFloor = 0
            markedContentOverflow = 0
            ocHiddenDepth = 0
            renderAnnotations(page, GraphicsStack(GraphicsState(ctm = deviceCtm)), annotations)
        } finally {
            if (grouped) {
                while (activeClipCount > 0) { canvas.popClip(); activeClipCount-- }
                canvas.endTransparencyGroup()
            }
            canvas.endPage()
        }
    }

    /**
     * Opens the group that the page is (ISO 32000-1, 11.4.7), and says whether it did. The page is an
     * isolated group, whatever its `/Group` says, so the paper takes no part in a blend: a paint in
     * Screen on bare paper shows in its own colour, where a blend with white gives white (#1064).
     *
     * The group costs a layer of the page, so it opens only where it shows: when a paint of the page
     * or of an annotation can use a mode that white paper changes. It also stays closed when an
     * overprint or a group that is not isolated has to read what is under it and the canvas cannot
     * read that inside a layer.
     */
    private fun beginPageGroup(
        page: PdfPage, deviceCtm: KiteMatrix, annotations: (io.github.yuroyami.kitepdf.PdfAnnotation) -> Boolean,
    ): Boolean {
        val appearances by lazy(LazyThreadSafetyMode.NONE) { page.annotations.filter(annotations).mapNotNull { it.appearanceStream?.dict } }
        val named = namesIn(page)
        fun uses(scan: BlendScan): Boolean = scan.reaches(pageResources, named) || appearances.any { scan.reachesForm(it) }
        if (!uses(BlendScan(state = ::blendsWithPaper))) return false
        val box = page.displayBox
        fun begin() = canvas.beginTransparencyGroup(box, deviceCtm, isolated = true, knockout = false, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        fun readsBackdrop(): Boolean {
            val x = (box.left + box.right) / 2
            val y = (box.bottom + box.top) / 2
            return canvas.rasterStep(io.github.yuroyami.kitepdf.core.KiteRectangle(x, y, x + 1, y + 1), deviceCtm) { it.backdrop() != null }
        }
        val needsBackdrop = uses(BlendScan(state = ::overprints, form = ::isOpenGroup)) && readsBackdrop()
        begin()
        if (!needsBackdrop || readsBackdrop()) return true
        canvas.endTransparencyGroup()
        return false
    }

    /**
     * Every name that the content of [page] holds, so a scan of its resources looks at nothing that
     * the page leaves alone: a dictionary that many pages share names every image of them. The names
     * come from the operations when the document keeps them, else from the bytes, which costs no
     * second parse. Null when the content writes a name with an escape (ISO 32000-1, 7.3.5) or outside ASCII.
     */
    private fun namesIn(page: PdfPage): Set<String>? {
        val names = HashSet<String>()
        val kept = page.reference?.let { page.internalDocument.cachedOperations(it.objectNumber) }
        if (kept != null) {
            for (op in kept) for (operand in op.operands) if (operand is PdfName) names.add(operand.value)
            return names
        }
        val bytes = page.contentBytes
        var i = 0
        while (i < bytes.size) {
            if (bytes[i++] != '/'.code.toByte()) continue
            val start = i
            while (i < bytes.size && isRegularCharacter(bytes[i].toInt())) if (bytes[i] < 0 || bytes[i++] == '#'.code.toByte()) return null
            names.add(bytes.decodeToString(start, i))
        }
        return names
    }

    /** True for a byte that goes on a name: neither white space nor a delimiter (ISO 32000-1, 7.2.2). */
    private fun isRegularCharacter(byte: Int): Boolean = byte !in 0..32 && byte.toChar() !in "()<>[]{}/%"

    /* ─── Optional-content visibility ────────────────────────────────────────── */

    /**
     * The id of a `BDC` section: [ARTIFACT] for an `/Artifact` tag, else the `/MCID` of its
     * property list, given inline or by a name in `/Properties`, else [NO_MCID] (#208).
     */
    private fun markedContentId(tag: PdfName?, operand: PdfObject?, properties: Map<String, PdfObject>): Int {
        if (tag?.value == "Artifact") return ARTIFACT
        val list = when (operand) {
            is PdfName -> properties[operand.value] ?: pageStreamResources.properties[operand.value]
            else -> operand
        } ?: return NO_MCID
        val dict = missingAsNull { list.resolve(resolver) } as? PdfDictionary ?: return NO_MCID
        val id = (dict["MCID"] as? PdfInt)?.value ?: return NO_MCID
        return if (id in 0..Int.MAX_VALUE) id.toInt() else NO_MCID
    }

    /** The `/ActualText` of a `BDC` property list, given inline or named in `/Properties`, or null. */
    private fun actualTextOf(operand: PdfObject?, properties: Map<String, PdfObject>): ActualText? {
        val list = when (operand) {
            is PdfName -> properties[operand.value] ?: pageStreamResources.properties[operand.value]
            else -> operand
        } ?: return null
        val dict = missingAsNull { list.resolve(resolver) } as? PdfDictionary ?: return null
        val text = missingAsNull { dict["ActualText"]?.resolve(resolver) } as? PdfString ?: return null
        return ActualText(text.asText())
    }

    /** Whether a `BDC /OC <operand>` introduces a hidden section. */
    private fun isOcOperandHidden(operand: PdfObject?, properties: Map<String, PdfObject>): Boolean {
        val oc = optionalContent ?: return false
        val target = when (operand) {
            // A nested stream whose own resources lack the name reads the page's (#56).
            is PdfName -> properties[operand.value] ?: pageStreamResources.properties[operand.value]
            else -> operand
        } ?: return false
        return !isOcObjectVisible(target, oc)
    }

    /** Whether an XObject's own `/OC` entry (if any) is currently visible. */
    private fun isXObjectOcHidden(stream: PdfStream): Boolean {
        val oc = optionalContent ?: return false
        val ocObj = stream.dict["OC"] ?: return false
        return !isOcObjectVisible(ocObj, oc)
    }

    /** Resolve an OCG or OCMD object and decide if it is visible by default. */
    private fun isOcObjectVisible(obj: PdfObject, oc: io.github.yuroyami.kitepdf.PdfOptionalContent): Boolean =
        OptionalContentVisibility.isVisible(obj, oc, resolver)

    /** An entry of /Resources /Shading, in the default space of [colorSpaces] when it names a device family. */
    private fun loadShading(value: PdfObject, resources: PdfDictionary?, colorSpaces: Map<String, KiteColorSpace>): KiteShading? =
        KiteShading.parse(DefaultColorSpaces.shading(value, resources, colorSpaces, resolver, outputIntent), resolver)

    /**
     * An entry of /Resources /Pattern. PatternType 1 (tiling)
     * parses to [KitePattern.Tiling] and [renderTilingPattern] replays its cell
     * content stream across the fill region (bounded by [MAX_TILES]);
     * PatternType 2 (shading) parses to [KitePattern.Shading] and paints
     * through [KiteCanvas.fillShading].
     */
    private fun loadPattern(value: PdfObject, resources: PdfDictionary?, colorSpaces: Map<String, KiteColorSpace>): KitePattern? =
        KitePattern.parse(DefaultColorSpaces.pattern(value, resources, colorSpaces, resolver, outputIntent), resolver, emptyMap())

    /** An entry of /Resources /ExtGState. */
    private fun loadExtGState(value: PdfObject): ExtGStateUse? =
        (value.resolve(resolver) as? PdfDictionary)?.let { ExtGStateUse(ExtGState.parse(it, resolver), ExtGStateFont.of(it, resolver)) }

    /**
     * Paint each annotation (ISO 32000-1 §12.5.5). Order: the spec says page
     * content first, then annotations on top. Per annotation:
     *   - If /AP /N is present, render the Form XObject mapped into the
     *     annotation's /Rect (spec §12.5.5 explains the bbox transform).
     *   - Otherwise paint a thin bounding rectangle in the annotation's
     *     colour so the annotation isn't invisible. (Highlight gets a
     *     yellow translucent fill; Link gets a thin border.)
     */

    private fun renderAnnotations(
        page: io.github.yuroyami.kitepdf.PdfPage,
        state: GraphicsStack,
        accept: (io.github.yuroyami.kitepdf.PdfAnnotation) -> Boolean,
    ) {
        for (annot in page.annotations) {
            if (!accept(annot)) continue
            try {
                renderAnnotation(annot, state)
            } catch (failure: Exception) {
                // One annotation that cannot be drawn is skipped, and the page and the other
                // annotations still draw (#441). The drawing it started unwinds on its own.
                kiteWarn { "annotation: one cannot be drawn and is skipped: ${failure.message}" }
            }
        }
    }

    private fun renderAnnotation(annot: io.github.yuroyami.kitepdf.PdfAnnotation, state: GraphicsStack) {
        if (isHiddenNow(annot)) return
        // Invisible hides only a non-standard subtype with no handler (§12.5.3, #64).
        if (annot.isInvisible && annot.subtype == Subtype.Other) return
        // Popup annotations are only shown when their parent is opened, never
        // painted inline by a viewer.
        if (annot.subtype == Subtype.Popup) return
        // An annotation on a switched-off layer is skipped (§12.5.2, #54).
        val oc = optionalContent
        val ocEntry = annot.raw["OC"]
        if (oc != null && ocEntry != null && !isOcObjectVisible(ocEntry, oc)) return
        // A form being filled draws from the live value, not from the appearance the file
        // stores, because that one still shows what the field held when it was written.
        val liveAppearance = liveWidgetAppearance(annot) ?: neededAppearance(annot)
        val stream = annot.appearanceStream
        when {
            liveAppearance != null -> renderAppearance(liveAppearance, annot, state)
            // The stream brings its own transparency, so /CA plays no part (Table 170, #1063).
            stream != null -> renderAppearance(stream, annot, state, noZoom = annot.isNoZoom)
            // A state-keyed appearance whose /AS names no entry paints nothing (#59).
            hasStateAppearances(annot) -> Unit
            else -> withOpacity(annot, state) { synthesizeAppearance(annot, state) }
        }
    }

    /**
     * Draws with [draw] the shapes that stand for [annot], which has no appearance stream, as one object
     * at its `/CA` (ISO 32000-1, 12.5.6.2, Table 170, #1063). The icon of a note or a stamp takes its
     * opacity in [renderAppearance], and a widget or a link is no markup annotation, so has none.
     */
    private fun withOpacity(annot: io.github.yuroyami.kitepdf.PdfAnnotation, state: GraphicsStack, draw: () -> Unit) {
        val opacity = if (annot.subtype in SHAPE_ANNOTATIONS) opacityOf(annot) else 1.0
        if (opacity >= 1.0) return draw()
        // A highlight multiplies onto the page (#60), so its group does.
        val mode = if (annot.subtype == Subtype.Highlight) KiteBlendMode.Multiply else KiteBlendMode.Normal
        val ctm = state.current.ctm
        val box = shapeBox(annot, ctm) ?: return
        canvas.beginTransparencyGroup(box, ctm, isolated = true, knockout = false, alpha = opacity, blendMode = mode)
        try {
            draw()
        } finally {
            canvas.endTransparencyGroup()
        }
    }

    /**
     * The part of the page that the shapes of [synthesizeAppearance] for [annot] can mark, or null when
     * they lie off the page. Each of 500 highlights composites a layer, so the layer has to be as small
     * as the shape.
     */
    private fun shapeBox(annot: io.github.yuroyami.kitepdf.PdfAnnotation, ctm: KiteMatrix): io.github.yuroyami.kitepdf.core.KiteRectangle? {
        val points = when (annot.subtype) {
            Subtype.Highlight, Subtype.Underline, Subtype.StrikeOut, Subtype.Squiggly -> annot.quadPoints?.takeIf { it.size >= 8 }
            Subtype.Line, Subtype.Polygon, Subtype.PolyLine -> annot.vertices
            Subtype.Ink -> annot.inkLists?.flatten()
            else -> null
        }
        val rect = annot.rect
        val xs = points?.filterIndexed { i, _ -> i % 2 == 0 }?.takeIf { it.isNotEmpty() } ?: listOf(rect.left, rect.right)
        val ys = points?.filterIndexed { i, _ -> i % 2 == 1 }?.takeIf { it.isNotEmpty() } ?: listOf(rect.bottom, rect.top)
        val outline = KitePath.Builder().apply { rectangle(xs.min(), ys.min(), xs.max() - xs.min(), ys.max() - ys.min()) }.build()
        // The line of a strikeout is 0.06 of the height of the text wide, and so less than that of its diagonal.
        val lined = annot.subtype == Subtype.StrikeOut || annot.subtype == Subtype.Underline || annot.subtype == Subtype.Squiggly
        val width = maxOf(borderWidthOf(annot), if (lined) 0.06 * kotlin.math.hypot(xs.max() - xs.min(), ys.max() - ys.min()) else 0.0)
        return inkBounds(outline, GraphicsState(ctm = ctm, lineWidth = width), stroked = true)
    }

    /**
     * Whether [annot] is hidden: by the live form when a script hid its field or showed it again,
     * else by its own `/F` Hidden or NoView flag (§12.5.3). A tap on a widget is decided the same
     * way, so a reader never taps a widget they cannot see (#360).
     */
    private fun isHiddenNow(annot: io.github.yuroyami.kitepdf.PdfAnnotation): Boolean {
        val state = formState
        if (state != null && annot.subtype == Subtype.Widget) {
            val name = io.github.yuroyami.kitepdf.PdfFormField.qualifiedNameOf(annot.raw, resolver)
            if (name != null) state.hiddenOverride(name, annot.raw)?.let { return it }
        }
        return if (forPrint) !annot.isPrinted else annot.isHidden
    }

    /**
     * The appearance a widget gets from [formState], or null when the state says nothing about it
     * and the file's own appearance applies.
     */
    private fun liveWidgetAppearance(annot: io.github.yuroyami.kitepdf.PdfAnnotation): PdfStream? {
        if (annot.subtype != Subtype.Widget) return null
        val edited = editedText?.takeIf { it.first === annot }?.second
        if (edited != null) return editedAppearance(annot, edited)
        val state = formState ?: return null
        val name = io.github.yuroyami.kitepdf.PdfFormField.qualifiedNameOf(annot.raw, resolver) ?: return null
        val color = state.textColor(name)
        // What the format script made of the value is what the field shows (ISO 32000-1, 12.6.3; #758).
        val shown = state.formattedValue(name)
        if (!state.isChanged(name) && color == null && shown == null) return null
        if (state.isChanged(name)) choiceAppearance(annot, state.choiceSelection(name))?.let { return it }
        return io.github.yuroyami.kitepdf.writer.FieldAppearance.synthesize(
            annot.raw, annot.rect.width, annot.rect.height, resolver, acroFormDict, valueOverride = shown ?: state.value(name) ?: "",
            textColor = color,
        )
    }

    /** The interactive form dictionary, which holds the defaults of its fields (ISO 32000-1, 12.7.2, Table 218), or null. */
    private val acroFormDict: PdfDictionary? by lazy { runCatching { document?.acroForm?.raw }.getOrNull() }

    /** The appearance of the text field [annot] while a reader edits [text] in it. */
    private fun editedAppearance(annot: io.github.yuroyami.kitepdf.PdfAnnotation, text: String): PdfStream? {
        val name = io.github.yuroyami.kitepdf.PdfFormField.qualifiedNameOf(annot.raw, resolver)
        return io.github.yuroyami.kitepdf.writer.FieldAppearance.synthesize(
            annot.raw, annot.rect.width, annot.rect.height, resolver, acroFormDict,
            valueOverride = text, textColor = name?.let { formState?.textColor(it) },
        )
    }

    /** Whether the form's `/NeedAppearances` is true, read once per renderer. */
    private val formNeedsAppearances: Boolean by lazy {
        runCatching { document?.acroForm?.needAppearances == true }.getOrDefault(false)
    }

    /**
     * ISO 32000-1, 12.7.2, Table 218: with `/NeedAppearances` true the reader constructs the
     * appearances of the form's widgets, so a text or choice field draws from its value, `/DA` and
     * `/MK`, not from a stored appearance a server left stale when it wrote `/V` (#910). Check
     * boxes, radio buttons and push buttons keep their stored appearances, which do not show `/V`
     * text. Null when the flag is clear or [annot] is no such widget.
     */
    private fun neededAppearance(annot: io.github.yuroyami.kitepdf.PdfAnnotation): PdfStream? {
        if (annot.subtype != Subtype.Widget || !formNeedsAppearances) return null
        val type = io.github.yuroyami.kitepdf.writer.FieldAppearance.fieldTypeOf(annot.raw, resolver)
        if (type != "Tx" && type != "Ch") return null
        return choiceAppearance(annot) ?: io.github.yuroyami.kitepdf.writer.FieldAppearance.synthesize(
            annot.raw, annot.rect.width, annot.rect.height, resolver, acroFormDict,
        )
    }

    /** The label and selected rows of a choice field, shared by loaded and changed widgets. */
    private fun choiceAppearance(
        annot: io.github.yuroyami.kitepdf.PdfAnnotation,
        selection: io.github.yuroyami.kitepdf.PdfChoiceSelection? = null,
    ): PdfStream? {
        val name = io.github.yuroyami.kitepdf.PdfFormField.qualifiedNameOf(annot.raw, resolver) ?: return null
        val field = document?.formField(name)?.takeIf { it.type == io.github.yuroyami.kitepdf.PdfFormField.FieldType.Choice } ?: return null
        return ChoiceAppearance.build(field, selection ?: field.choiceSelection, annot.raw, annot.rect.width, annot.rect.height, resolver, acroFormDict)
    }

    /** `/CA`, the constant opacity of a markup annotation without an appearance stream (ISO 32000-1, Table 170), 1 when absent. */
    private fun opacityOf(annot: io.github.yuroyami.kitepdf.PdfAnnotation): Double =
        when (val ca = annot.raw["CA"]?.resolve(resolver)) {
            is PdfInt -> ca.value.toDouble()
            is PdfReal -> ca.value
            else -> 1.0
        }.coerceIn(0.0, 1.0)

    private fun hasStateAppearances(annot: io.github.yuroyami.kitepdf.PdfAnnotation): Boolean =
        missingAsNull { annot.raw.getDict("AP", resolver)?.get("N")?.resolve(resolver) } is PdfDictionary

    /**
     * Map a Form XObject appearance to fill the annotation's /Rect, per
     * ISO 32000-1 §12.5.5 Algorithm 8.1:
     *   1. Transform the appearance /BBox corners by the appearance /Matrix.
     *   2. Take the smallest upright rectangle enclosing those corners, the
     *      "transformed appearance box".
     *   3. Compute matrix A mapping that transformed box onto /Rect.
     * We concat A into the CTM; the form's own /Matrix is then applied by
     * [renderFormXObjectInner] when it draws the content (so the two compose to
     * BBox → transformed-box → Rect). Previously /Matrix was ignored, so a
     * rotated/skewed appearance landed off its /Rect.
     *
     * [AppearancePlacement] works the matrix out, NoZoom and NoRotate included.
     */
    private fun renderAppearance(
        appearance: PdfStream,
        annot: io.github.yuroyami.kitepdf.PdfAnnotation,
        state: GraphicsStack,
        noZoom: Boolean = false,
        opacity: Double = 1.0,
    ) {
        val mapping = AppearancePlacement.matrix(appearance, annot, noZoom, pageRotation, resolver)

        // The opacity applies once, to the finished appearance, not to each paint in it (#163).
        val grouped = opacity < 1.0
        if (grouped) {
            canvas.beginTransparencyGroup(
                bbox = AppearancePlacement.area(annot, pageRotation, resolver), ctm = state.current.ctm, isolated = true, knockout = false,
                alpha = opacity, blendMode = KiteBlendMode.Normal,
            )
        }
        state.save()
        state.replace(state.current.copy(ctm = state.current.ctm.concat(mapping)))
        try {
            renderFormXObject(appearance, state)
        } finally {
            state.restore()
            if (grouped) canvas.endTransparencyGroup()
        }
    }

    /**
     * Synthesize an annotation's appearance when it has no `/AP` stream
     * (ISO 32000-1 §12.5.5 says a conforming viewer "should" generate one). Uses
     * the annotation's own geometry (`/QuadPoints`, `/Vertices`/`/L`, `/InkList`)
     * so markup lands on the marked text/region rather than the whole /Rect.
     */
    private fun synthesizeAppearance(
        annot: io.github.yuroyami.kitepdf.PdfAnnotation,
        state: GraphicsStack,
    ) {
        val ctm = state.current.ctm
        val rect = annot.rect
        val quads = annot.quadPoints
        when (annot.subtype) {
            Subtype.Highlight -> {
                val color = annot.color ?: RgbColor(1.0, 1.0, 0.0)
                forEachQuad(quads, rect) { c ->
                    val p = KitePath.Builder().apply {
                        moveTo(c[0], c[1]); lineTo(c[2], c[3]); lineTo(c[4], c[5]); lineTo(c[6], c[7]); close()
                    }.build()
                    // A highlight multiplies onto the page, so text under it stays
                    // black and paper takes the colour, as MuPDF draws it (#60).
                    canvas.fillPath(p, ctm, color, false, blendMode = KiteBlendMode.Multiply)
                }
            }
            Subtype.Underline, Subtype.StrikeOut, Subtype.Squiggly -> {
                val color = annot.color ?: RgbColor.BLACK
                val frac = if (annot.subtype == Subtype.StrikeOut) 0.5 else 0.08
                forEachQuad(quads, rect) { c ->
                    // The line follows the quadrilateral's own bottom edge, raised by
                    // frac of its height, so it stays on rotated text (#61).
                    val line = KitePath.Builder().apply {
                        moveTo(c[6] + (c[0] - c[6]) * frac, c[7] + (c[1] - c[7]) * frac)
                        lineTo(c[4] + (c[2] - c[4]) * frac, c[5] + (c[3] - c[5]) * frac)
                    }.build()
                    val height = kotlin.math.hypot(c[0] - c[6], c[1] - c[7])
                    canvas.strokePath(line, ctm, color, (height * 0.06).coerceAtLeast(0.6))
                }
            }
            // Borders stroke at their declared width and dash (ISO 32000-1, 12.5.4,
            // Table 166), and a square or circle keeps its stroke inside its rectangle (#62).
            Subtype.Square -> {
                val w = borderWidthOf(annot)
                val p = KitePath.Builder().apply {
                    rectangle(rect.left + w / 2, rect.bottom + w / 2, (rect.width - w).coerceAtLeast(0.0), (rect.height - w).coerceAtLeast(0.0))
                }.build()
                annot.interiorColor?.let { canvas.fillPath(p, ctm, it, false) }
                strokeBorder(annot, p, ctm, w)
            }
            Subtype.Circle -> {
                val w = borderWidthOf(annot)
                val inset = io.github.yuroyami.kitepdf.core.KiteRectangle(
                    rect.left + w / 2, rect.bottom + w / 2,
                    maxOf(rect.left + w / 2, rect.right - w / 2), maxOf(rect.bottom + w / 2, rect.top - w / 2),
                )
                val p = ellipsePath(inset)
                annot.interiorColor?.let { canvas.fillPath(p, ctm, it, false) }
                strokeBorder(annot, p, ctm, w)
            }
            Subtype.Line -> annot.vertices?.let { v ->
                if (v.size >= 4) {
                    val line = KitePath.Builder().apply { moveTo(v[0], v[1]); lineTo(v[2], v[3]) }.build()
                    strokeBorder(annot, line, ctm, borderWidthOf(annot))
                }
            }
            Subtype.Polygon, Subtype.PolyLine -> annot.vertices?.let { v ->
                val p = polyPath(v, close = annot.subtype == Subtype.Polygon)
                if (p != null) {
                    if (annot.subtype == Subtype.Polygon) annot.interiorColor?.let { canvas.fillPath(p, ctm, it, false) }
                    strokeBorder(annot, p, ctm, borderWidthOf(annot))
                }
            }
            Subtype.Ink -> annot.inkLists?.forEach { stroke ->
                polyPath(stroke, close = false)?.let { strokeBorder(annot, it, ctm, borderWidthOf(annot)) }
            }
            // A form widget with no /AP: draw its box, its border and its value from the field's
            // own entries, the way §12.7.3.3 describes and MuPDF does on page load. Without this
            // a form written without appearance streams renders as an empty sheet (#127).
            Subtype.Widget -> {
                val appearance = choiceAppearance(annot) ?: io.github.yuroyami.kitepdf.writer.FieldAppearance.synthesize(
                    annot.raw, rect.width, rect.height, resolver, acroFormDict,
                )
                if (appearance != null) renderAppearance(appearance, annot, state)
            }
            Subtype.Link -> {
                // §12.5.4: a declared width of 0 means "no visible border", which is what a link
                // styled as coloured text asks for. Drawing one anyway put a box around every such
                // link. Null means undeclared, where the spec default of 1 applies, so it still
                // draws. The 0.5 stroke is this renderer's own hairline for the default case.
                val declared = annot.borderWidth
                if (declared == null || declared > 0.0) {
                    val p = KitePath.Builder()
                        .apply { rectangle(rect.left, rect.bottom, rect.width, rect.height) }
                        .build()
                    canvas.strokePath(p, ctm, annot.color ?: RgbColor(0.0, 0.3, 0.8), declared ?: 0.5)
                }
            }
            // Notes, attachments, carets, stamps and free text have no geometry to draw from,
            // so each gets a small appearance of its own, as MuPDF draws them on load (#164).
            Subtype.Text, Subtype.FileAttachment, Subtype.Caret, Subtype.Stamp, Subtype.FreeText ->
                io.github.yuroyami.kitepdf.writer.AnnotationAppearance.synthesize(annot, resolver)?.let {
                    renderAppearance(it, annot, state, noZoom = annot.isNoZoom, opacity = opacityOf(annot))
                }
            else -> { /* other annotations: nothing without /AP */ }
        }
    }

    /** The declared border width, or the default of 1 (ISO 32000-1, 12.5.4). */
    private fun borderWidthOf(annot: io.github.yuroyami.kitepdf.PdfAnnotation): Double =
        annot.borderWidth?.takeIf { it >= 0.0 } ?: 1.0

    /** Strokes [path] at [width], dashed when the border style says so. A width of 0 draws no border. */
    private fun strokeBorder(annot: io.github.yuroyami.kitepdf.PdfAnnotation, path: KitePath, ctm: KiteMatrix, width: Double) {
        if (width <= 0.0) return
        val dashed = annot.borderStyle == "D" || (annot.borderStyle == null && annot.borderDash != null)
        canvas.strokePath(
            path, ctm, annot.color ?: RgbColor.BLACK, width,
            dashArray = if (dashed) annot.borderDash ?: listOf(3.0) else null,
        )
    }

    /**
     * Invoke [block] once per /QuadPoints quadrilateral, with its corners in path
     * order: upper-left, upper-right, lower-right, lower-left. The array lists
     * them upper-left, upper-right, lower-left, lower-right, which is what
     * producers write whatever ISO 32000-1, Table 179 says. The region is the
     * quadrilateral itself, not its bounding box (#61). With no quads, [rect]
     * is the one quadrilateral.
     */
    private inline fun forEachQuad(
        quads: List<Double>?, rect: io.github.yuroyami.kitepdf.core.KiteRectangle,
        block: (corners: DoubleArray) -> Unit,
    ) {
        if (quads != null && quads.size >= 8) {
            var i = 0
            while (i + 7 < quads.size) {
                block(doubleArrayOf(
                    quads[i], quads[i + 1], quads[i + 2], quads[i + 3],
                    quads[i + 6], quads[i + 7], quads[i + 4], quads[i + 5],
                ))
                i += 8
            }
        } else {
            val top = rect.bottom + rect.height
            val right = rect.left + rect.width
            block(doubleArrayOf(rect.left, top, right, top, right, rect.bottom, rect.left, rect.bottom))
        }
    }

    /** Four-Bézier ellipse inscribed in [rect]. */
    private fun ellipsePath(rect: io.github.yuroyami.kitepdf.core.KiteRectangle): KitePath {
        val cx = rect.left + rect.width / 2; val cy = rect.bottom + rect.height / 2
        val rx = rect.width / 2; val ry = rect.height / 2
        val k = 0.5522847498
        return KitePath.Builder().apply {
            moveTo(cx + rx, cy)
            curveTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
            curveTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
            curveTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
            curveTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
            close()
        }.build()
    }

    /** Build a polyline/polygon path from alternating x/y values. */
    private fun polyPath(coords: List<Double>, close: Boolean): KitePath? {
        if (coords.size < 4) return null
        val b = KitePath.Builder()
        b.moveTo(coords[0], coords[1])
        var i = 2
        while (i + 1 < coords.size) { b.lineTo(coords[i], coords[i + 1]); i += 2 }
        if (close) b.close()
        return b.build()
    }

    /** The CMYK output intent of the document, the DefaultCMYK of resources that name none (#312). */
    private val outputIntent: DefaultColorSpaces.OutputIntent? get() = document?.cmykOutputIntent

    /**
     * The colour spaces that /Resources /ColorSpace names, each resolved when it is first named. An
     * entry that names a device family selects that family, so the default for it applies (ISO 32000-1,
     * 8.6.5.6), and without a usable DefaultCMYK the output intent is it (#312).
     */
    private inner class ColorSpaceTable(private val declared: ContentStreamParser.ColorSpaces) : AbstractMap<String, KiteColorSpace>() {
        private val spaces = HashMap<String, KiteColorSpace?>()

        override fun get(key: String): KiteColorSpace? {
            spaces[key]?.let { return it }
            if (key in spaces) return null
            return find(key).also { spaces[key] = it }
        }

        override fun containsKey(key: String): Boolean = get(key) != null

        private fun find(name: String): KiteColorSpace? {
            if (name == "DefaultCMYK") {
                val own = declared[name]
                val intent = outputIntent ?: return own
                return own?.takeIf { DefaultColorSpaces.isUsable(it, KiteColorSpace.DeviceCMYK) } ?: intent.space
            }
            if (name in DefaultColorSpaces.KEYS) return declared[name]
            val device = declared.raw[name]?.let { DefaultColorSpaces.deviceFamily(it, resolver) } ?: return declared[name]
            return DefaultColorSpaces.substitute(device, this)
        }

        override val entries: Set<Map.Entry<String, KiteColorSpace>>
            get() = (declared.raw.keys + "DefaultCMYK").mapNotNull { name -> get(name)?.let { name to it } }.toMap().entries

        /**
         * The default entries as the file writes them, usually references. They name the substitution, so
         * an image decoded under them is shared by every draw under the same ones (#803).
         */
        val defaults: String by lazy(LazyThreadSafetyMode.NONE) { DefaultColorSpaces.KEYS.sorted().joinToString(";") { "$it=${declared.raw[it] ?: ""}" } }
    }

    /**
     * Decode an image XObject through the per-document cache: keyed by
     * the indirect object number, so a logo stamped 40 times (or a background
     * shared by every page) decodes once per document. /ImageMask stencils are
     * tinted by the CURRENT fill colour, so their decoded form is
     * state-dependent: never cached. Ref-less images skip the cache too.
     *
     * So do images carrying a `/Mask`. Those are the ink layer of an MRC scan:
     * one use per page, resampled onto the stencil's grid, so caching them
     * would pin tens of megabytes per page of a scanned book for a reuse that
     * never comes. This matches how `/ImageMask` stencils are already treated.
     *
     * An image in a device space that a default of [colorSpaces] replaces can meet other defaults
     * on another page, so it is cached under the image and the default entries together (#803).
     * The output intent is the same on every page, so an image that only it replaces is cached
     * under the image alone.
     */
    private fun decodeImageCached(slot: XObjectSlot, fillColor: RgbColor, colorSpaces: Map<String, KiteColorSpace>): KiteImageData {
        val doc = resolver as? io.github.yuroyami.kitepdf.PdfDocument
        val key = slot.objectNumber
        val dict = slot.stream.dict
        // An indirect /ImageMask is one too, or the stencil would stay cached in its first colour (#1075).
        val stencil = (missingAsNull { dict["ImageMask"]?.resolve(resolver) } as? io.github.yuroyami.kitepdf.core.parser.PdfBoolean)?.value == true
        val masked = stencil || dict["Mask"] != null
        val defaultSpace = if (stencil) null else DefaultColorSpaces.imageSpace(dict["ColorSpace"], colorSpaces, resolver)
        if (defaultSpace != null && doc != null && key != null && !masked && DefaultColorSpaces.onlyOutputIntent(colorSpaces, outputIntent)) {
            doc.cachedImage(key)?.let { return it }
            doc.countImageDecode()
            return doc.cacheImage(key, KiteImageData.from(slot.stream, resolver, fillColor, defaultSpace))
        }
        if (defaultSpace != null) {
            val defaults = (colorSpaces as? ColorSpaceTable)?.defaults
            if (doc == null || key == null || masked || defaults == null) {
                doc?.countImageDecode()
                return KiteImageData.from(slot.stream, resolver, fillColor, defaultSpace)
            }
            doc.cachedImage(key, defaults)?.let { return it }
            doc.countImageDecode()
            return doc.cacheImage(key, KiteImageData.from(slot.stream, resolver, fillColor, defaultSpace), defaults)
        }
        if (doc == null || key == null || masked) {
            doc?.countImageDecode()
            val image = KiteImageData.from(slot.stream, resolver, fillColor)
            if (doc == null || key == null) return image
            // Not kept decoded, but the same pixels on every draw, so a converted bitmap is reused (#465).
            // A stencil is painted in the fill colour, which is part of its pixels.
            val id = doc.imageIdentity(key)
            return image.withIdentity(if (stencil) id.child(fillKey(fillColor)) else id)
        }
        doc.cachedImage(key)?.let { return it }
        doc.countImageDecode()
        return doc.cacheImage(key, KiteImageData.from(slot.stream, resolver, fillColor))
    }

    /**
     * Decode an inline image captured verbatim as `BI … ID <data> EI` (§8.9.7).
     * Parses the abbreviated dictionary, slices the raw data, and builds an
     * [KiteImageData] driven through the normal raster path. The fill colour of [s]
     * tints an inline `/ImageMask` stencil, and its intent converts the colours.
     */
    private fun decodeInlineImage(
        blob: ByteArray,
        s: GraphicsState,
        colorSpaces: Map<String, KiteColorSpace>,
    ): KiteImageData? {
        if (blob.size < 4) return null
        val reader = io.github.yuroyami.kitepdf.core.ByteReader(blob)
        reader.seek(2) // skip "BI"
        val lexer = io.github.yuroyami.kitepdf.core.parser.Lexer(reader)
        val parser = io.github.yuroyami.kitepdf.parser.Parser(lexer)
        val entries = LinkedHashMap<String, PdfObject>()
        while (true) {
            val tok = lexer.nextToken()
            if (tok is io.github.yuroyami.kitepdf.core.parser.Token.Keyword && tok.value == "ID") break
            if (tok == io.github.yuroyami.kitepdf.core.parser.Token.EndOfFile) return null
            if (tok !is io.github.yuroyami.kitepdf.core.parser.Token.Name) return null
            entries[normalizeInlineKey(tok.value)] = runCatching { parser.readObject() }.getOrNull() ?: return null
        }
        var dataStart = reader.pos()
        val w0 = if (dataStart < blob.size) blob[dataStart].toInt() and 0xFF else -1
        if (w0 == ' '.code || w0 == '\n'.code || w0 == '\r'.code || w0 == '\t'.code) dataStart++
        var dataEnd = blob.size - 2 // before the trailing "EI"
        while (dataEnd > dataStart) {
            val c = blob[dataEnd - 1].toInt() and 0xFF
            if (c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code) dataEnd-- else break
        }
        if (dataEnd < dataStart) return null
        // Exact sample length preserves whitespace-valued final samples as well
        // as embedded EI bytes in resource-named spaces (ISO 32000-1, 8.9.7).
        val exactLength = ContentStreamParser.unfilteredDataLength(PdfDictionary(entries), colorSpaces)
        if (exactLength != null && exactLength <= blob.size - 2 - dataStart) {
            dataEnd = dataStart + exactLength
        }
        val data = blob.copyOfRange(dataStart, dataEnd)
        entries["Length"] = PdfInt(data.size.toLong())
        val stream = PdfStream(PdfDictionary(entries), data)
        val colorName = (entries["ColorSpace"] as? PdfName)?.value
        val colorSpace = colorName?.let { namedColorSpace(it, colorSpaces) }
            ?: DefaultColorSpaces.imageSpace(entries["ColorSpace"], colorSpaces, resolver)
        val image = runCatching { KiteImageData.from(stream, resolver, s.fillColor, colorSpace) }.getOrNull() ?: return null
        // In a device space with no default in force, the bytes alone give the pixels, and the fill
        // colour too for a stencil. The same inline image then reuses its converted bitmap (#465).
        val doc = resolver as? io.github.yuroyami.kitepdf.PdfDocument
        val device = entries["ColorSpace"] == null ||
            (colorName in DEVICE_SPACE_NAMES && namedColorSpace(colorName!!, colorSpaces) in DEVICE_SPACES)
        val identified = if (doc != null && device) {
            val stencil = (entries["ImageMask"] as? io.github.yuroyami.kitepdf.core.parser.PdfBoolean)?.value == true
            val key = "${blob.size}:${fnv64(blob)}" + if (stencil) ":${fillKey(s.fillColor)}" else ""
            image.withIdentity(doc.inlineImageIdentity(key))
        } else {
            image
        }
        return identified.withIntent(imageIntent(stream.dict, s), s.blackPointCompensation)
    }

    /** The fill colour that a stencil is painted in, as part of an image identity. */
    private fun fillKey(color: RgbColor): String = "fill:${color.r},${color.g},${color.b}"

    /** The 64-bit FNV-1a hash of [bytes]. */
    private fun fnv64(bytes: ByteArray): String {
        var h = -0x340d631b7bdddcdbL
        for (b in bytes) {
            h = h xor (b.toLong() and 0xFF)
            h *= 0x100000001b3L
        }
        return h.toULong().toString(16)
    }

    /** Expand the abbreviated inline-image dictionary keys (§8.9.7 Table 92). */
    private fun normalizeInlineKey(k: String): String = when (k) {
        "W" -> "Width"; "H" -> "Height"; "BPC" -> "BitsPerComponent"
        "CS" -> "ColorSpace"; "F" -> "Filter"; "IM" -> "ImageMask"
        "D" -> "Decode"; "DP" -> "DecodeParms"; "I" -> "Interpolate"
        else -> k
    }

    /**
     * Render a child content stream inside a Form XObject (ISO 32000-1 §8.10).
     * When the form has a `/Group` dict with `/S /Transparency`, the
     * rendering is wrapped in a transparency group so its compositing
     * happens onto an offscreen layer that's blended back at the end.
     */
    private fun renderFormXObject(
        formStream: PdfStream,
        parentState: GraphicsStack,
        /** The form's indirect object number; null (annotation appearances,
         *  ref-less entries) skips the resource cache. */
        objectNumber: Long? = null,
    ) {
        // A form that draws itself, or a ring of forms, paints nothing when it comes round, as
        // MuPDF's cycle check for XObjects does. The object number tells it, since the resolver may
        // read the stream again; a form without a number is told by its stream (#1069).
        val key: Any = objectNumber ?: formStream
        if (isBeingDrawn(key) || !canNest()) return
        activeForms.addLast(key)
        formDepth++
        dispatchedOps += formDrawCost(formDepth)
        try {
            renderFormXObjectInner(formStream, parentState, objectNumber)
        } finally {
            formDepth--
            activeForms.removeLast()
        }
    }

    private fun isBeingDrawn(key: Any): Boolean = activeForms.any { it === key || (it is Long && it == key) }

    /** The forms being drawn, each by its object number, or by its stream when it has none (#1069). */
    private val activeForms = ArrayDeque<Any>()

    // True once this page left out content past MAX_FORM_DEPTH, so it warns once (#1069).
    private var nestingCapWarned = false

    /** Whether one more content stream may start inside the current one. Warns the first time it may not. */
    private fun canNest(): Boolean {
        if (formDepth < MAX_FORM_DEPTH) return true
        if (!nestingCapWarned) {
            nestingCapWarned = true
            kiteWarn { "render: content nested more than $MAX_FORM_DEPTH streams deep is left out" }
        }
        return false
    }

    private fun isTransparencyGroup(form: PdfStream): Boolean =
        form.dict.getDict("Group", resolver)?.getName("S") == "Transparency"

    /** What [renderFormXObjectInner] draws: a form as its dictionary and the state around it give it. */
    private class FormContent(
        val bbox: io.github.yuroyami.kitepdf.core.KiteRectangle,
        val resources: StreamResources,
        /** True for a form whose /Group is a transparency group. */
        val isGroup: Boolean,
        /** The group's isolation as declared, and as [KiteCanvas.beginTransparencyGroup] takes it. */
        val declaredIsolated: Boolean,
        val isolated: Boolean,
        val knockout: Boolean,
        val blends: Boolean,
        /** Whether an isolated group that blends also has a soft mask in it. */
        val masks: Boolean,
        /** The matrix, the alpha and the blend mode that the group composites with. */
        val ctm: KiteMatrix,
        val alpha: Double,
        val blendMode: KiteBlendMode,
        readOperations: () -> List<Operation>,
    ) {
        val operations by lazy(LazyThreadSafetyMode.NONE, readOperations)
    }

    private fun readForm(formStream: PdfStream, around: GraphicsState, objectNumber: Long?): FormContent {
        // Both may be indirect arrays (ISO 32000-1, 7.3.10, #273).
        val formMatrix = missingAsNull { formStream.dict.getArray("Matrix", resolver) }?.let { arr ->
            KiteMatrix(
                arr.getOrNull(0).toDouble(), arr.getOrNull(1).toDouble(),
                arr.getOrNull(2).toDouble(), arr.getOrNull(3).toDouble(),
                arr.getOrNull(4).toDouble(), arr.getOrNull(5).toDouble(),
            )
        } ?: KiteMatrix.IDENTITY
        val bbox = missingAsNull { formStream.dict.getArray("BBox", resolver) }?.let { arr ->
            io.github.yuroyami.kitepdf.core.KiteRectangle(
                arr.getOrNull(0).toDouble(), arr.getOrNull(1).toDouble(),
                arr.getOrNull(2).toDouble(), arr.getOrNull(3).toDouble(),
            )
        } ?: io.github.yuroyami.kitepdf.core.KiteRectangle(0.0, 0.0, 1000.0, 1000.0)
        val ownResources = formStream.dict.getDict("Resources", resolver) != null
        fun read() = StreamResources(formStream.dict.getDict("Resources", resolver))
        // Keyed by object number so lookups don't deep-hash the stream's dictionary. A form without
        // /Resources takes those of the page it is drawn on (ISO 32000-1, 7.8.3, #767).
        val res = when {
            !ownResources -> pageStreamResources
            objectNumber != null -> formResourceCache.getOrPut(objectNumber) { read() }
            else -> read()
        }
        val groupDict = formStream.dict.getDict("Group", resolver)
        val isTransparencyGroup = groupDict?.getName("S") == "Transparency"
        // Isolation only shows when a paint inside blends in a mode other than Normal (#125).
        // Without such a paint, a group that needs a layer anyway takes the cheaper transparent
        // one, and a group at full alpha in Normal paints straight onto the page.
        val blends = isTransparencyGroup && formBlends(formStream.dict, objectNumber)
        val declaredIsolated = (groupDict?.get("I") as? io.github.yuroyami.kitepdf.core.parser.PdfBoolean)?.value ?: false
        return FormContent(
            bbox = bbox, resources = res, isGroup = isTransparencyGroup,
            declaredIsolated = declaredIsolated,
            isolated = if (blends) declaredIsolated else around.fillAlpha < 1.0 || around.blendMode != KiteBlendMode.Normal,
            knockout = (groupDict?.get("K") as? io.github.yuroyami.kitepdf.core.parser.PdfBoolean)?.value ?: false,
            blends = blends,
            masks = blends && declaredIsolated && formMasks(formStream.dict, objectNumber),
            ctm = around.ctm.concat(formMatrix), alpha = around.fillAlpha, blendMode = around.blendMode,
            readOperations = {
                val parse = { ContentStreamParser.parse(io.github.yuroyami.kitepdf.PageContents.decodeNested(formStream, "form XObject"), res.colorSpaces) }
                // A form with resources of its own parses the same way wherever it is drawn, so its
                // operations come from the document's cache. Without them it reads the page's (#118), and
                // parses once for that page.
                if (ownResources) cachedOperations(objectNumber, parse) else res.borrowedOperations(objectNumber, parse)
            },
        )
    }

    private fun renderFormXObjectInner(
        formStream: PdfStream,
        parentState: GraphicsStack,
        objectNumber: Long?,
    ) {
        val form = readForm(formStream, parentState.current, objectNumber)
        parentState.save()
        enterForm(form, parentState)
        val savedPatternBase = patternBaseCtm
        patternBaseCtm = form.ctm
        try {
            if (!paintedExactly(form, parentState)) paintFormInLayer(form, parentState)
        } finally {
            patternBaseCtm = savedPatternBase
            parentState.restore()
        }
    }

    /** Puts [state] as the content of [form] starts with it. */
    private fun enterForm(form: FormContent, state: GraphicsStack) {
        state.replace(state.current.copy(ctm = form.ctm))
        if (form.isGroup) {
            // The group's constant alpha + blend mode apply ONCE, to the composite
            // of the whole group onto the backdrop (§11.4.5). If we also left them
            // on the state, every paint inside would multiply them again (double
            // application). They go to the group, and the in-group state resets to
            // alpha=1 / Normal so inner paints composite plainly onto the group's
            // backdrop. ISO 32000-1, 11.6.6: the soft mask resets to None inside the
            // group too. The transfer function maps the finished group (10.4), so it stays outside as
            // well: each object inside mapped its colour once more (#1087).
            state.replace(state.current.copy(
                fillAlpha = 1.0, strokeAlpha = 1.0, blendMode = KiteBlendMode.Normal,
                softMask = null, softMaskCtm = null, transfer = null,
            ))
        }
    }

    // A non-isolated group whose paints blend needs the backdrop's part taken out
    // before it composites in its own alpha and blend mode, and a knockout group
    // composites each object with the backdrop (11.4.8, #308). Where the canvas can
    // read the backdrop, that is exact; elsewhere the group paints as a layer.
    // An isolated group has no backdrop part, and needs a raster only for a soft mask in it (#1340).
    private fun paintedExactly(form: FormContent, state: GraphicsStack): Boolean = when {
        !form.isGroup || !form.blends -> false
        form.declaredIsolated ->
            !form.knockout && !elementOfKnockout && form.masks && compositeAlone(form) { paintFormContent(form, state) }
        else ->
            (form.knockout || form.alpha < 1.0 || form.blendMode != KiteBlendMode.Normal) &&
                compositeExactly(form) { paintFormContent(form, state) }
    }

    private fun paintFormInLayer(form: FormContent, state: GraphicsStack) {
        if (form.isGroup) {
            canvas.beginTransparencyGroup(
                bbox = form.bbox, ctm = form.ctm,
                isolated = form.isolated, knockout = form.knockout,
                alpha = form.alpha, blendMode = form.blendMode,
            )
        }
        val outerElement = elementOfKnockout
        if (form.isGroup) elementOfKnockout = form.knockout
        try {
            paintFormContent(form, state)
        } finally {
            elementOfKnockout = outerElement
            if (form.isGroup) canvas.endTransparencyGroup()
        }
    }

    /**
     * Paints the content of [form] once. An exactly composited group paints it more than once, so it
     * leaves the state, the clips and the scopes as it found them.
     */
    private fun paintFormContent(form: FormContent, state: GraphicsStack) {
        state.save()
        // Clip the form's content to its /BBox (§8.10.1) so it cannot overdraw
        // outside the intended region.
        canvas.pushClip(boxPath(form.bbox), state.current.ctm, false)
        val clipBase = activeClipCount
        // A pending W/W* is scoped to the content stream that issued it; don't let
        // one leak in from (or out to) the caller across the form boundary.
        val savedPendingClip = pendingClip
        pendingClip = 0
        val scope = openScope()
        try {
            runStream(form.operations, state, form.resources)
        } finally {
            closeScope(scope, state)
            pendingClip = savedPendingClip
            // Drop any clips the form's content left unbalanced, then the BBox clip.
            popClipsTo(clipBase)
            canvas.popClip()
            state.restore()
        }
    }

    /** Runs [operations], the content of one stream, from an empty path. */
    private fun runStream(operations: List<Operation>, state: GraphicsStack, resources: StreamResources) {
        val path = KitePath.Builder()
        for (op in operations) dispatch(op, state, path, resources)
    }

    /** Pops the clips above [count], which a stream left open. */
    private fun popClipsTo(count: Int) {
        while (activeClipCount > count) { canvas.popClip(); activeClipCount-- }
    }

    private fun boxPath(box: io.github.yuroyami.kitepdf.core.KiteRectangle): KitePath = KitePath.Builder().apply {
        rectangle(box.left, box.bottom, box.right - box.left, box.top - box.bottom)
    }.build()

    /**
     * Composites [form], a non-isolated group whose paints blend, as ISO 32000-1, 11.4.8 does, through
     * a raster step over its box (#308). [content] paints over a copy of the backdrop
     * and alone, and [GroupRasters.withoutBackdrop] takes the backdrop's part out. A knockout
     * group paints each of its objects through a [KnockoutCanvas] instead, three times each,
     * so it declines when the count of its painting operators would take more
     * than [KNOCKOUT_PIXEL_BUDGET] pixels of renders. The result lands in the group's own
     * alpha and blend mode. Returns false, having drawn nothing, when the canvas cannot
     * read the backdrop, past that budget, for a knockout group inside another one, and
     * for a group inside [MAX_EXACT_GROUPS] of them.
     */
    private fun compositeExactly(form: FormContent, content: () -> Unit): Boolean {
        val host = canvas
        if (form.knockout && host is KnockoutCanvas) return false
        // Each such group paints its content two or three times, so those nested in it paint 2^n times.
        if (exactGroups >= MAX_EXACT_GROUPS) return false
        exactGroups++
        try {
            return host.rasterStep(form.bbox, form.ctm) { scope -> compositeIn(scope, form, host, content) }
        } finally {
            exactGroups--
        }
    }

    /** The groups that [compositeExactly] is painting, one inside the other. */
    private var exactGroups = 0

    private fun compositeIn(scope: KiteRasterScope, form: FormContent, host: KiteCanvas, content: () -> Unit): Boolean {
        if (form.knockout && pastKnockoutBudget(scope, form)) return false
        val backdrop = scope.backdrop() ?: return false
        val group = if (form.knockout) knockedOut(scope, backdrop, host, content) else withoutBackdrop(scope, backdrop, content)
        scope.draw(group, form.alpha, form.blendMode)
        return true
    }

    private fun pastKnockoutBudget(scope: KiteRasterScope, form: FormContent): Boolean =
        3L * form.operations.count { it.operator in PAINTING_OPERATORS } * scope.width * scope.height > KNOCKOUT_PIXEL_BUDGET

    private fun withoutBackdrop(scope: KiteRasterScope, backdrop: KiteRaster, content: () -> Unit): KiteRaster {
        val over = scope.render(backdrop, content)
        val alone = scope.render(null, content)
        return GroupRasters.withoutBackdrop(backdrop, over, alone)
    }

    private fun knockedOut(scope: KiteRasterScope, backdrop: KiteRaster, host: KiteCanvas, content: () -> Unit): KiteRaster {
        val objects = KnockoutCanvas(host, scope, backdrop)
        canvas = objects
        try {
            content()
        } finally {
            canvas = host
        }
        return objects.group.result()
    }

    /** True while the objects painted are elements of a knockout group that paints as a layer. */
    private var elementOfKnockout = false

    /**
     * Paints [form], an isolated group that blends under a soft mask, into a raster of its own over
     * its box. The mask scales the shape of a paint, which still blends with what the group
     * holds under it (ISO 32000-1, 11.3.5, 11.4.5 and 11.6.4.3), and most canvases can read that
     * in a raster but not in a layer (#1340). [content] paints once, and the result lands in the
     * group's own alpha and blend mode. Returns false, having drawn nothing, when the canvas
     * has no raster steps or would work below its full resolution to save memory, which blurs the
     * group, and inside a knockout group, where the group is one of its objects.
     */
    private fun compositeAlone(form: FormContent, content: () -> Unit): Boolean {
        val host = canvas
        if (host is KnockoutCanvas) return false
        return host.rasterStep(form.bbox, form.ctm) { scope ->
            if (areaScale(scope.toPixels) < areaScale(form.ctm) * FULL_RESOLUTION) return@rasterStep false
            scope.draw(scope.render(null, content), form.alpha, form.blendMode)
            true
        }
    }

    /**
     * Paints one elementary object of a group, [paint]. Inside a non-isolated knockout group
     * whose paints blend, the object goes to the [KnockoutCanvas], which paints it more than
     * once, so [state] goes back to where it was before each time (ISO 32000-1, 11.4.6, #308).
     */
    private inline fun element(state: GraphicsStack, crossinline paint: () -> Unit) {
        val objects = canvas as? KnockoutCanvas
        if (objects == null || objects.inElement) {
            paint()
            return
        }
        val before = state.current
        objects.element(reset = { state.replace(before) }) { paint() }
    }

    /** A number, which an item of an array may give as a reference (ISO 32000-1, 7.3.10, #1075), or 0. */
    private fun PdfObject?.toDouble(): Double = when (val v = if (this is PdfReference) missingAsNull { resolve(resolver) } else this) {
        is PdfInt -> v.value.toDouble()
        is PdfReal -> v.value
        else -> 0.0
    }

    /** An entry of /Resources /Font. The document parses a font once for every render of every page that uses it (#383). */
    private fun loadFont(ref: PdfObject): PdfFont {
        val font = (ref as? PdfReference)?.let { reference -> document?.font(reference.objectNumber) { PdfFont.from(ref, resolver) } }
            ?: PdfFont.from(ref, resolver)
        if (font.subtype == "Type3" && font !in type3Data) {
            val dict = ref.resolve(resolver) as? PdfDictionary
            type3Data[font] = dict?.let { Type3Data.parse(it, resolver) }
        }
        return font
    }

    /**
     * An entry of /Resources /XObject, a stream. It keeps the indirect object number, which keys the
     * per-document decoded caches. Inline (ref-less) entries decode uncached.
     */
    private fun loadXObject(raw: PdfObject): XObjectSlot? =
        (raw.resolve(resolver) as? PdfStream)?.let { XObjectSlot((raw as? PdfReference)?.objectNumber, it) }

    /**
     * Default device transform: unscaled user-space → device with the origin at
     * the TOP-LEFT (y-down), honouring the display box origin and normalized
     * /Rotate. Delegates to [PdfPage.pageToDeviceBase] so /Rotate, a non-zero
     * MediaBox origin, and CropBox are all folded in (they were previously
     * ignored by the old `KiteMatrix(1,0,0,-1,0,height)`).
     */
    private fun defaultDeviceCtm(page: PdfPage): KiteMatrix =
        page.pageToDeviceBase()

    /* ─── Operator dispatch ──────────────────────────────────────────────── */

    // The operators that may start another content stream, through a form, a tiling cell, a Type 3 glyph or
    // a soft mask, each go to a function of their own. A debug build for Kotlin/Native gives the locals of
    // every branch a place in the frame, so one function for all the operators took 512 KB of stack in
    // 28 nested forms (#1069). The functions between one stream and the next stay small for that reason.
    private fun dispatch(
        op: Operation,
        state: GraphicsStack,
        path: KitePath.Builder,
        res: StreamResources,
    ) {
        if (++dispatchedOps > MAX_DISPATCHED_OPS || cancelled) return
        // A caller that gave up on the render stops it between operators, as MuPDF's cookie does (#188).
        if (dispatchedOps and 31L == 0L && cancellation?.isCancelled() == true) {
            cancelled = true
            return
        }
        // d1 (uncolored) Type3 glyph procs and uncoloured pattern cells must not change colour state.
        if (type3IgnoreColor && op.operator in TYPE3_COLOR_OPS) return
        when (op.operator) {
            "S", "s", "f", "F", "f*", "B", "B*", "b", "b*" -> paintPath(op.operator, path, state)
            "Tj", "'", "\"", "TJ" -> showTextOperator(op.operator, op.operands, state)
            "Do" -> paintXObject(op.operands, state, res)
            "sh" -> paintShadingOperator(op.operands, state, res)
            "BI" -> paintInlineImage(op, state, res)
            else -> setState(op, state, path, res)
        }
    }

    /** Runs an operator that paints nothing: it sets the state, builds the path or marks content. */
    private fun setState(op: Operation, state: GraphicsStack, path: KitePath.Builder, res: StreamResources) {
        val a = op.operands
        when (op.operator) {
            // Type3 glyph metrics operators (§9.6.5): d0 declares a coloured
            // glyph (nothing to do: wx/wy come from /Widths); d1 declares an
            // uncoloured one, so colour operators are ignored from here on.
            "d0" -> Unit
            "d1" -> {
                type3IgnoreColor = true
                // The d1 box clips the glyph (ISO 32000-1, 9.6.5, #144). A box with no area clips nothing.
                if (type3Depth > 0 && a.size >= 6) {
                    val llx = num(a, 2); val lly = num(a, 3); val urx = num(a, 4); val ury = num(a, 5)
                    if (urx > llx && ury > lly) {
                        val box = KitePath.Builder().apply { rectangle(llx, lly, urx - llx, ury - lly) }.build()
                        canvas.pushClip(box, state.current.ctm, evenOdd = false)
                        activeClipCount++
                    }
                }
            }
            // ─── State stack ──────────────────────────────────────────────
            "q" -> { state.save(); clipSaveStack.addLast(activeClipCount) }
            "Q" -> {
                // A Q never pops past the start of the stream that issued it (ISO
                // 32000-1, 8.4.4), so a form's extra Q cannot reach its caller (#48).
                if (clipSaveStack.size <= clipSaveFloor) return
                state.restore()
                val target = clipSaveStack.removeLast()
                while (activeClipCount > target) { canvas.popClip(); activeClipCount-- }
            }
            "cm" -> {
                val m = KiteMatrix(num(a, 0), num(a, 1), num(a, 2), num(a, 3), num(a, 4), num(a, 5))
                state.replace(state.current.copy(ctm = state.current.ctm.concat(m)))
            }
            // A bare `w` (no operand) must keep the current width, not reset to 0
            // (which would render every subsequent stroke as a hairline). Only
            // update when an operand is actually present.
            "w" -> if (a.isNotEmpty()) state.replace(state.current.copy(lineWidth = num(a, 0)))
            // A missing operand leaves the parameter alone, as it does for w (#137).
            "J" -> if (a.isNotEmpty()) state.replace(state.current.copy(lineCap = num(a, 0).toInt()))
            "j" -> if (a.isNotEmpty()) state.replace(state.current.copy(lineJoin = num(a, 0).toInt()))
            "M" -> if (a.isNotEmpty()) state.replace(state.current.copy(miterLimit = num(a, 0)))
            "d" -> {
                // dash: [ array ] phase d. The array holds on/off lengths (user units).
                val arr = a.getOrNull(0) as? io.github.yuroyami.kitepdf.core.parser.PdfArray
                val dashes = arr?.let { ar -> List(ar.size) { ar.getOrNull(it).toDouble() } }
                state.replace(state.current.copy(
                    dashArray = dashes?.takeIf { ds -> ds.isNotEmpty() && ds.any { it > 0.0 } },
                    dashPhase = num(a, 1),
                ))
            }

            // ─── Color ────────────────────────────────────────────────────
            // g/rg/k (and stroke variants) also RESET the active colour space
            // to the corresponding device family (§8.6.8). Otherwise a later bare
            // `sc`/`scn` would still see a stale non-device space and misread the
            // component count.
            "g", "rg", "k" -> {
                val s = state.current
                val space = DefaultColorSpaces.substitute(deviceSpaceOf(op.operator), res.colorSpaces).withIntent(s.renderingIntent, s.blackPointCompensation)
                state.replace(s.copy(fillColor = deviceColor(space, a), fillColorSpace = space, fillPattern = null, fillComponents = components(space, a)))
            }
            "G", "RG", "K" -> {
                val s = state.current
                val space = DefaultColorSpaces.substitute(deviceSpaceOf(op.operator), res.colorSpaces).withIntent(s.renderingIntent, s.blackPointCompensation)
                state.replace(s.copy(strokeColor = deviceColor(space, a), strokeColorSpace = space, strokePattern = null, strokeComponents = components(space, a)))
            }
            // cs/CS select the colour space for subsequent sc/scn/SC/SCN. Without them a
            // non-device space (e.g. CoreGraphics' ICCBased-RGB on iOS-generated PDFs) stayed
            // at the default DeviceGray, so `r g b SCN` was read as gray(r), turning the pink
            // ECG grid white. Per ISO 32000-1 §8.6.8 selecting a space resets the colour to its
            // initial value (black) until the next sc/scn sets components.
            "cs" -> {
                val s = state.current
                val name = (a.firstOrNull() as? io.github.yuroyami.kitepdf.core.parser.PdfName)?.value
                val csp = (name?.let { namedColorSpace(it, res.colorSpaces) } ?: KiteColorSpace.DeviceGray)
                    .withIntent(s.renderingIntent, s.blackPointCompensation)
                state.replace(s.copy(fillColorSpace = csp, fillColor = csp.defaultColor(), fillPattern = initialPattern(name, csp), fillComponents = null))
            }
            "CS" -> {
                val s = state.current
                val name = (a.firstOrNull() as? io.github.yuroyami.kitepdf.core.parser.PdfName)?.value
                val csp = (name?.let { namedColorSpace(it, res.colorSpaces) } ?: KiteColorSpace.DeviceGray)
                    .withIntent(s.renderingIntent, s.blackPointCompensation)
                state.replace(s.copy(strokeColorSpace = csp, strokeColor = csp.defaultColor(), strokePattern = initialPattern(name, csp), strokeComponents = null))
            }
            // A new intent converts the current colours again, as MuPDF converts them when it paints (#201).
            "ri" -> {
                val name = (a.firstOrNull() as? PdfName)?.value
                state.replace(state.current.withColorRendering(KiteRenderingIntent.fromPdfName(name), state.current.blackPointCompensation))
            }

            // ─── Path construction ───────────────────────────────────────
            "m" -> path.moveTo(num(a, 0), num(a, 1))
            "l" -> path.lineTo(num(a, 0), num(a, 1))
            "c" -> path.curveTo(num(a, 0), num(a, 1), num(a, 2), num(a, 3), num(a, 4), num(a, 5))
            "v" -> path.curveToV(num(a, 0), num(a, 1), num(a, 2), num(a, 3))
            "y" -> path.curveToY(num(a, 0), num(a, 1), num(a, 2), num(a, 3))
            "h" -> path.close()
            "re" -> path.rectangle(num(a, 0), num(a, 1), num(a, 2), num(a, 3))

            // `n` paints nothing but still ends the path object, as [paintPath] does.
            "n" -> { applyPendingClip(path, state); path.reset() }

            // ─── Clipping (marked pending; applied after the *next* paint) ──
            "W" -> if (!path.isEmpty()) pendingClip = 1
            "W*" -> if (!path.isEmpty()) pendingClip = 2

            // ─── Text state ──────────────────────────────────────────────
            // BT resets ONLY the text matrices (Tm/Tlm → identity, §9.4.1). All
            // other text-state params (char/word spacing, horizontal scale,
            // leading, rise, render mode, plus the current font/size) persist
            // across text objects (§9.3.1); they belong to the graphics state.
            "BT" -> {
                pendingTextClip = null
                state.mutateText {
                    it.copy(textMatrix = KiteMatrix.IDENTITY, lineMatrix = KiteMatrix.IDENTITY)
                }
            }
            "ET" -> {
                // Apply the accumulated modes-4..7 text clip.
                val clip = pendingTextClip
                pendingTextClip = null
                if (clip != null) {
                    val built = clip.build()
                    if (!built.isEmpty()) {
                        // Built in device space, so the CTM at ET cannot move it (#146).
                        canvas.pushClip(built, KiteMatrix.IDENTITY, evenOdd = false)
                        activeClipCount++
                    }
                }
            }
            "Tf" -> {
                val fontName = (a.getOrNull(0) as? PdfName)?.value
                val fontSize = num(a, 1)
                val resolved = res.font(fontName) ?: missingFont.also {
                    kiteWarn { "render: font $fontName missing from /Resources" }
                }
                state.mutateText { it.copy(font = resolved, fontSize = fontSize) }
            }
            "Tc" -> state.mutateText { it.copy(charSpacing = num(a, 0)) }
            "Tw" -> state.mutateText { it.copy(wordSpacing = num(a, 0)) }
            "Tz" -> state.mutateText { it.copy(horizontalScaling = num(a, 0)) }
            "TL" -> state.mutateText { it.copy(leading = num(a, 0)) }
            "Ts" -> state.mutateText { it.copy(rise = num(a, 0)) }
            "Tr" -> state.mutateText { it.copy(renderingMode = num(a, 0).toInt()) }

            // ─── Text positioning ────────────────────────────────────────
            "Td" -> moveText(state, num(a, 0), num(a, 1), setLeading = false)
            "TD" -> moveText(state, num(a, 0), num(a, 1), setLeading = true)
            "Tm" -> state.mutateText {
                val m = KiteMatrix(num(a, 0), num(a, 1), num(a, 2), num(a, 3), num(a, 4), num(a, 5))
                it.copy(textMatrix = m, lineMatrix = m)
            }
            "T*" -> moveText(state, 0.0, -state.current.text.leading, setLeading = false)

            // ─── Extended graphics state (`gs <name>`) ───────────────────
            "gs" -> {
                val name = (a.firstOrNull() as? PdfName)?.value ?: return
                val ext = res.extGState(name) ?: return
                state.replace(state.current.applyExtGState(ext.state))
                ext.font?.let { font -> state.mutateText { it.copy(font = font, fontSize = ext.fontSize) } }
            }

            // ─── Marked content (optional-content visibility) ────────────
            "BDC" -> {
                if (markedContentStack.size >= MAX_MARKED_CONTENT_DEPTH) { markedContentOverflow++; return }
                val tag = a.getOrNull(0) as? PdfName
                val hidden = tag?.value == "OC" && isOcOperandHidden(a.getOrNull(1), res.properties)
                markedContentStack.addLast(MarkedSection(
                    hidden, markedContentId(tag, a.getOrNull(1), res.properties), inForm = formDepth > 0,
                    actualText = actualTextOf(a.getOrNull(1), res.properties),
                ))
                if (hidden) ocHiddenDepth++
                if (markedContentStack.size > deepestMarkedContent) deepestMarkedContent = markedContentStack.size
            }
            "BMC" -> {
                if (markedContentStack.size >= MAX_MARKED_CONTENT_DEPTH) { markedContentOverflow++; return }
                val tag = a.getOrNull(0) as? PdfName
                markedContentStack.addLast(MarkedSection(false, if (tag?.value == "Artifact") ARTIFACT else NO_MCID))
                if (markedContentStack.size > deepestMarkedContent) deepestMarkedContent = markedContentStack.size
            }
            "EMC" -> {
                if (markedContentOverflow > 0) { markedContentOverflow--; return }
                if (markedContentStack.size <= markedContentFloor) return
                val wasHidden = markedContentStack.removeLast().hidden
                if (wasHidden && ocHiddenDepth > 0) ocHiddenDepth--
            }

            // ─── Colour-space-aware fill/stroke ──────────────────────────
            // SCN/scn with a Pattern colour space pushes a pattern name as
            // the last operand. We sniff that here and stash a Shading
            // pattern as the current fill source; non-pattern operands fall
            // back to the existing rgb/cmyk/gray paths.
            "scn" -> handleScnFill(a, res, state, stroke = false)
            "SCN" -> handleScnFill(a, res, state, stroke = true)
            "sc" -> handleScFill(a, state, stroke = false)
            "SC" -> handleScFill(a, state, stroke = true)

            // Other operators (marked-content BDC/BMC/EMC, etc.)
            // are silently skipped.
            else -> { /* unknown */ }
        }
    }

    /**
     * Runs a path-painting operator, which ends the path object: it paints, unless hidden optional
     * content suppresses it, then applies any pending W/W* clip (8.5.4: the clip uses this same
     * path), then clears the path.
     */
    private fun paintPath(operator: String, path: KitePath.Builder, state: GraphicsStack) {
        if (operator == "s" || operator == "b" || operator == "b*") path.close()
        if (!ocHidden()) element(state) { paintShape(operator, path, state) }
        applyPendingClip(path, state)
        path.reset()
    }

    private fun paintShape(operator: String, path: KitePath.Builder, state: GraphicsStack) {
        when (operator) {
            "f", "F" -> paintFill(path, state, evenOdd = false)
            "f*" -> paintFill(path, state, evenOdd = true)
            "S", "s" -> paintStroke(path, state)
            "B", "b" -> fillAndStroke(path, state, evenOdd = false)
            "B*", "b*" -> fillAndStroke(path, state, evenOdd = true)
        }
    }

    /** Runs a text-showing operator (ISO 32000-1, 9.4.3, Table 109). */
    private fun showTextOperator(operator: String, a: List<PdfObject>, state: GraphicsStack) {
        if (operator != "Tj" && operator != "TJ") startNextLine(operator, a, state)
        val shown = if (operator == "\"") a.lastOrNull() else a.firstOrNull()
        if (operator == "TJ") {
            if (shown is PdfArray) element(state) { showTextArray(state, shown) }
        } else if (shown is PdfString) {
            showString(state, shown)
        }
    }

    private fun showString(state: GraphicsStack, string: PdfString) = element(state) { showText(state, string.bytes) }

    /** What `'` and `"` do before they show their string (ISO 32000-1, 9.4.3, Table 109). */
    private fun startNextLine(operator: String, a: List<PdfObject>, state: GraphicsStack) {
        if (operator == "\"") state.mutateText { it.copy(wordSpacing = num(a, 0), charSpacing = num(a, 1)) }
        moveText(state, 0.0, -state.current.text.leading, setLeading = false)
    }

    private fun showTextArray(state: GraphicsStack, array: PdfArray) {
        for (item in array) when (item) {
            is PdfString -> showText(state, item.bytes)
            is PdfReal -> adjustTextX(state, -item.value)
            is PdfInt -> adjustTextX(state, -item.value.toDouble())
            else -> { /* ignore */ }
        }
    }

    /** Runs `Do`: paints an image or a form XObject (ISO 32000-1, 8.8). */
    private fun paintXObject(a: List<PdfObject>, state: GraphicsStack, res: StreamResources) {
        val slot = shownXObject(a, res) ?: return
        when (slot.stream.dict.getName("Subtype")) {
            "Image" -> paintImageXObject(slot, state, res)
            "Form" -> element(state) { paintFormXObject(slot, state) }
        }
    }

    /** The XObject that the operand of `Do` names, or null when it is missing or hidden optional content. */
    private fun shownXObject(a: List<PdfObject>, res: StreamResources): XObjectSlot? {
        val name = (a.firstOrNull() as? PdfName)?.value ?: return null
        val slot = res.xobject(name) ?: run {
            kiteWarn { "render: XObject $name missing from /Resources" }
            return null
        }
        // Skip when inside a hidden OC section or the XObject's own /OC is off.
        return slot.takeUnless { ocHidden() || isXObjectOcHidden(slot.stream) }
    }

    private fun paintImageXObject(slot: XObjectSlot, state: GraphicsStack, res: StreamResources) {
        val image = decodeImageCached(slot, state.current.fillColor, res.colorSpaces)
            .withIntent(imageIntent(slot.stream.dict, state.current), state.current.blackPointCompensation)
        if (paintsNothing(image, state.current)) return
        // The image's own soft mask takes the place of the current one (Table 89, #1076).
        val masked = if (hasOwnSoftMask(slot.stream.dict)) state.current.copy(softMask = null, softMaskCtm = null) else state.current
        element(state) { withSoftMask(masked) { paintImage(image, state.current) } }
    }

    // A transparency group takes the soft mask once, on its composited
    // result, not once per object inside it (ISO 32000-1, 11.6.6, #66).
    private fun paintFormXObject(slot: XObjectSlot, state: GraphicsStack) {
        if (isTransparencyGroup(slot.stream)) {
            withSoftMask(state.current) { renderFormXObject(slot.stream, state, slot.objectNumber) }
        } else {
            renderFormXObject(slot.stream, state, slot.objectNumber)
        }
    }

    /** Runs `sh`: paints a shading over the current clip (ISO 32000-1, 8.7.4.2). */
    private fun paintShadingOperator(a: List<PdfObject>, state: GraphicsStack, res: StreamResources) {
        if (ocHidden()) return
        val name = (a.firstOrNull() as? PdfName)?.value ?: return
        val shading = res.shading(name) ?: return
        val s = state.current
        // sh paints under the active soft mask like every other painting
        // operator (ISO 32000-1, 11.6.5.1, #65).
        // A mesh rasterizes over its own box, which sh does not cut, so it is cut to the page: a
        // mesh that runs past the page counted in full against its pixel budget and drew soft (#795).
        val meshClip = if (shading is KiteShading.TriangleMesh || shading is KiteShading.PatchMesh) pageClipIn(s.ctm) else null
        element(state) {
            withSoftMask(s) {
                fillShadingInBBox(
                    shading.withIntent(s.renderingIntent, s.blackPointCompensation), s.ctm,
                    clipPath = meshClip, alpha = s.fillAlpha, blendMode = s.blendMode,
                )
            }
        }
    }

    /** Runs an inline image, `BI` to `EI` (ISO 32000-1, 8.9.7). */
    private fun paintInlineImage(op: Operation, state: GraphicsStack, res: StreamResources) {
        if (ocHidden()) return
        val blob = op.inlineImage ?: return
        val img = decodeInlineImage(blob, state.current, res.colorSpaces) ?: return
        if (paintsNothing(img, state.current)) return
        element(state) { withSoftMask(state.current) { paintImage(img, state.current) } }
    }

    /**
     * Apply a clip marked by a preceding W/W* now that the path-painting
     * operator has run (§8.5.4). The clip uses the current path at the CTM in
     * effect and intersects the existing clip. Cleared afterwards.
     */
    private fun applyPendingClip(path: KitePath.Builder, state: GraphicsStack) {
        if (pendingClip == 0) return
        val evenOdd = pendingClip == 2
        pendingClip = 0
        if (path.isEmpty()) return
        // A content stream can push clips without end, and each one is a save on the canvas.
        // Past the cap they are dropped with one warning, as the other nesting caps do (#335).
        if (activeClipCount >= MAX_CLIP_DEPTH) {
            if (!clipCapWarned) {
                clipCapWarned = true
                kiteWarn { "render: more than $MAX_CLIP_DEPTH clips are active, so later clips are dropped" }
            }
            return
        }
        canvas.pushClip(path.build(), state.current.ctm, evenOdd)
        activeClipCount++
    }

    /**
     * The pattern a newly selected colour space starts with. A Pattern space's
     * initial colour is no pattern at all, which paints nothing until `scn`
     * names one (ISO 32000-1, 8.6.8, #148). Any other space starts with none.
     */
    private fun initialPattern(name: String?, csp: KiteColorSpace): KitePattern? =
        if (name == "Pattern" || (csp as? KiteColorSpace.Unsupported)?.name == "Pattern") KitePattern.Unsupported else null

    /**
     * [path] with its degenerate subpaths, those whose every point is the same,
     * settled per ISO 32000-1, 8.5.3.2: round caps paint one as a dot, drawn as
     * a zero-length line so every backend agrees (#135), and butt or square caps
     * paint nothing (#134). Null when nothing is left to stroke.
     */
    private fun strokeable(path: KitePath, lineCap: Int): KitePath? {
        val segs = path.segments
        var start = 0
        var degenerate = false
        while (start < segs.size) {
            val end = subpathEnd(segs, start)
            if (isDegenerate(segs, start, end)) { degenerate = true; break }
            start = end
        }
        if (!degenerate) return path
        val out = ArrayList<KitePath.Segment>(segs.size)
        start = 0
        while (start < segs.size) {
            val end = subpathEnd(segs, start)
            if (!isDegenerate(segs, start, end)) {
                for (k in start until end) out.add(segs[k])
            } else if (lineCap == 1) {
                val p = segs[start] as KitePath.Segment.MoveTo
                out.add(KitePath.Segment.MoveTo(p.x, p.y))
                out.add(KitePath.Segment.LineTo(p.x, p.y))
            }
            start = end
        }
        return if (out.isEmpty()) null else KitePath(out)
    }

    /** Index just past the subpath that starts at [from]: the next move, or the end. */
    private fun subpathEnd(segs: List<KitePath.Segment>, from: Int): Int {
        var k = from + 1
        while (k < segs.size && segs[k] !is KitePath.Segment.MoveTo) k++
        return k
    }

    /** A move followed only by segments that never leave its point. A lone move is not a subpath. */
    private fun isDegenerate(segs: List<KitePath.Segment>, from: Int, end: Int): Boolean {
        val m = segs[from] as? KitePath.Segment.MoveTo ?: return false
        if (end - from < 2) return false
        for (k in from + 1 until end) {
            val stays = when (val s = segs[k]) {
                is KitePath.Segment.LineTo -> s.x == m.x && s.y == m.y
                is KitePath.Segment.CurveTo ->
                    s.x1 == m.x && s.y1 == m.y && s.x2 == m.x && s.y2 == m.y && s.x3 == m.x && s.y3 == m.y
                is KitePath.Segment.QuadTo -> s.x1 == m.x && s.y1 == m.y && s.x2 == m.x && s.y2 == m.y
                is KitePath.Segment.MoveTo, KitePath.Segment.Close -> true
            }
            if (!stays) return false
        }
        return true
    }

    /** Whether the image [dict] brings a soft mask, as `/SMask` or in its JPEG 2000 data (ISO 32000-1, 11.6.5.3 and Table 89). */
    private fun hasOwnSoftMask(dict: PdfDictionary): Boolean =
        missingAsNull { dict["SMask"]?.resolve(resolver) } is PdfStream ||
            (isJpeg2000(dict) && ((missingAsNull { dict["SMaskInData"]?.resolve(resolver) } as? PdfInt)?.value ?: 0L) in 1L..2L)

    /** Whether the last filter of [dict] is JPXDecode, the only one whose data can hold a mask (ISO 32000-1, Table 89). */
    private fun isJpeg2000(dict: PdfDictionary): Boolean {
        val filter = missingAsNull { dict["Filter"]?.resolve(resolver) }
        val last = if (filter is io.github.yuroyami.kitepdf.core.parser.PdfArray) missingAsNull { filter.items.lastOrNull()?.resolve(resolver) } else filter
        return (last as? PdfName)?.value == "JPXDecode"
    }

    /**
     * An image in a None separation, or a stencil mask painting a None
     * separation's colour, has no effect on the page (ISO 32000-1, 8.6.6.4).
     */
    private fun paintsNothing(image: KiteImageData, s: GraphicsState): Boolean =
        image.resolvedColorSpace?.paintsNothing == true ||
            (image.maskFill != null && s.fillColorSpace.paintsNothing)

    private fun fillAndStroke(path: KitePath.Builder, state: GraphicsStack, evenOdd: Boolean) =
        fillAndStroke(state, { path.takeUnless { it.isEmpty() }?.build() }, { paintFill(path, state, evenOdd) }, { paintStroke(path, state) })

    /**
     * Paints [fill] and then [stroke] of one operator, over the shape that [shape] gives. ISO 32000-1,
     * 11.7.4.4: the two are a knockout group, so the stroke replaces the fill under it, and a transparent
     * stroke does not show it. An opaque Normal stroke looks the same without the group. A pair that
     * overprints reads the page under it, which a group would hide, so it paints as two objects (#1072).
     */
    private fun fillAndStroke(state: GraphicsStack, shape: () -> KitePath?, fill: () -> Unit, stroke: () -> Unit) {
        val s = state.current
        fun blendsItself(pattern: KitePattern?) = (pattern as? KitePattern.Shading)?.extGState?.blendMode != null
        val plain = (s.fillAlpha >= 1.0 && s.strokeAlpha >= 1.0 && s.blendMode == KiteBlendMode.Normal) ||
            s.fillColorSpace.paintsNothing || s.strokeColorSpace.paintsNothing ||
            // A pattern cell can be transparent itself, and a mask makes the stroke so.
            (s.strokeAlpha >= 1.0 && s.blendMode == KiteBlendMode.Normal && s.strokePattern == null && s.softMask == null) ||
            blendsItself(s.fillPattern) || blendsItself(s.strokePattern) ||
            Overprint.inks(s, fill = true, outputIntent?.space) != null || Overprint.inks(s, fill = false, outputIntent?.space) != null
        val bounds = if (plain) null else shape()?.let { inkBounds(it, s, stroked = true) }
        if (bounds == null) {
            fill()
            stroke()
            return
        }
        withSoftMask(s) {
            canvas.beginTransparencyGroup(bounds, s.ctm, isolated = true, knockout = true, alpha = 1.0, blendMode = s.blendMode)
            val outer = knockingOut
            knockingOut = true
            // Each part keeps its alpha. The mask, the transfer and the blend mode are the group's.
            state.replace(s.copy(blendMode = KiteBlendMode.Normal, softMask = null, softMaskCtm = null, transfer = null))
            try {
                fill()
                stroke()
            } finally {
                state.replace(s)
                knockingOut = outer
                canvas.endTransparencyGroup()
            }
        }
    }

    /** True while the group of [fillAndStroke] is open, where the cells of a pattern must land as one object. */
    private var knockingOut = false

    private fun paintFill(path: KitePath.Builder, state: GraphicsStack, evenOdd: Boolean) {
        if (path.isEmpty()) return
        val s = state.current
        // ISO 32000-1, 8.6.6.4: painting in a None separation has no effect (#82).
        if (s.fillColorSpace.paintsNothing) return
        val built = path.build()
        withSoftMask(s) {
            val pat = s.fillPattern
            when {
                // The pattern /Matrix maps pattern space to the default space of the stream that
                // set the colour, not the current user space (§8.7.3.1), so s.ctm plays no part.
                pat is KitePattern.Shading -> paintShadingPattern(pat, built, s, evenOdd, stroke = false)
                pat is KitePattern.Tiling -> renderTilingPattern(pat, built, s, evenOdd, s.fillAlpha, s.fillColor)
                pat != null -> {
                    // Unsupported pattern. Skip rather than paint the default
                    // colour, which would flood e.g. a full-page background black.
                }
                else -> {
                    val paint = { mode: KiteBlendMode -> canvas.fillPath(built, s.ctm, s.fillColor, evenOdd, alpha = s.fillAlpha, blendMode = mode) }
                    if (!overprinted(built, s, fill = true, paint)) paint(s.blendMode)
                }
            }
        }
    }

    /**
     * The dash array a canvas strokes [s] with: ISO 32000-1, 8.4.3.6 asks for entries that are
     * nonnegative and not all zero, so an array with a negative or non-finite entry is solid, as
     * the pure-Kotlin stroker drew it, where AWT and Skia drew nothing (#770).
     */
    private fun dashOf(s: GraphicsState): List<Double>? =
        s.dashArray?.takeIf { d -> d.isNotEmpty() && d.all { it >= 0.0 && it.isFinite() } && d.any { it > 0.0 } }

    /** The dash phase of [s] wrapped into one period of its pattern, so a negative one is the same distance back on every canvas (#770). */
    private fun dashPhaseOf(s: GraphicsState): Double {
        val d = dashOf(s) ?: return 0.0
        val period = d.sum() * (if (d.size % 2 == 1) 2 else 1)
        val phase = s.dashPhase.takeIf { it.isFinite() } ?: return 0.0
        if (!(period > 0.0) || !period.isFinite()) return 0.0
        val wrapped = phase % period
        return if (wrapped < 0.0) wrapped + period else wrapped
    }

    private fun paintStroke(path: KitePath.Builder, state: GraphicsStack) {
        if (path.isEmpty()) return
        val s = state.current
        if (s.strokeColorSpace.paintsNothing) return
        val built = strokeable(path.build(), s.lineCap) ?: return
        withSoftMask(s) {
            val pat = s.strokePattern
            when {
                pat is KitePattern.Shading || pat is KitePattern.Tiling -> strokeWithPattern(pat, built, s)
                pat != null -> {
                    // Unsupported pattern. Skip rather than paint a stale colour.
                }
                else -> {
                    val paint = { mode: KiteBlendMode ->
                        canvas.strokePath(
                            built, s.ctm, s.strokeColor, strokeWidth(s),
                            alpha = s.strokeAlpha, blendMode = mode,
                            dashArray = dashOf(s), dashPhase = dashPhaseOf(s),
                            lineCap = s.lineCap, lineJoin = s.lineJoin, miterLimit = s.miterLimit,
                        )
                    }
                    if (!overprinted(built, s, fill = false, paint)) paint(s.blendMode)
                }
            }
        }
    }

    /**
     * Paints [paint], the fill or the stroke of [path] in [s], under overprint mode 1 when [s]
     * asks for it (ISO 32000-1, 8.6.7, #201). Returns false, having drawn nothing, when the paint
     * does not overprint, or overprints as a plain paint would, or the canvas cannot read its
     * backdrop. The caller then paints as usual. [paint] takes the blend mode to paint in.
     */
    private fun overprinted(path: KitePath, s: GraphicsState, fill: Boolean, paint: (KiteBlendMode) -> Unit): Boolean {
        val inks = Overprint.inks(s, fill, outputIntent?.space) ?: return false
        // A paint that sets no ink leaves every ink of the backdrop, so it changes nothing.
        if (inks.paintsNothing) return true
        // A paint that sets every ink replaces the backdrop, as a plain paint does.
        if (inks.replacesAll) return false
        // A knockout group paints each object over its own backdrop already (#308).
        if (canvas is KnockoutCanvas) return false
        // Under a reading theme the pixels hold the colours of the theme, not the inks of the page (#1067).
        // Multiply adds ink to what is there too, and the theme turns it round for dark paper.
        if (canvas.recolors) {
            if (s.blendMode != KiteBlendMode.Normal) return false
            paint(KiteBlendMode.Multiply)
            return true
        }
        val region = inkBounds(path, s, stroked = !fill) ?: return false
        return Overprint.paint(canvas, region, s.ctm, inks, s.blendMode) { paint(s.blendMode) }
    }

    /**
     * Strokes [path] in the pattern colour [pat]: the pattern fills the area the stroke
     * covers, with its width, dashes, caps and joins (ISO 32000-1, 8.7.3.1 and 8.5.3.2, #284).
     */
    private fun strokeWithPattern(pat: KitePattern, path: KitePath, s: GraphicsState) {
        val ctm = s.ctm
        val det = kotlin.math.abs(ctm.a * ctm.d - ctm.b * ctm.c)
        if (!(det > 0.0) || !det.isFinite()) return
        // A width of 0 is the thinnest line the device can show, one pixel (8.4.3.2).
        val width = if (s.lineWidth > 0.0) s.lineWidth else 1.0 / kotlin.math.sqrt(det)
        // A saved file is looked at larger than it was drawn, so curves flatten to a fiftieth of a device pixel (#1412). The Frobenius norm bounds the largest scale of the CTM.
        val scale = kotlin.math.sqrt(ctm.a * ctm.a + ctm.b * ctm.b + ctm.c * ctm.c + ctm.d * ctm.d)
        val outline = path.strokeOutline(
            pdfStrokeStyle(width, s.lineCap, s.lineJoin, s.miterLimit, dashOf(s), dashPhaseOf(s)), tolerance = 0.02 / scale,
        )
        if (outline.isEmpty()) return
        when (pat) {
            is KitePattern.Shading -> paintShadingPattern(pat, outline, s, evenOdd = false, stroke = true)
            is KitePattern.Tiling -> renderTilingPattern(pat, outline, s, evenOdd = false, alpha = s.strokeAlpha, color = s.strokeColor)
            else -> Unit
        }
    }

    /** Paints [shading] over [under], both clipped to the shading's /BBox, which lives in shading space (ISO 32000-1, Table 78, #154, #1083). */
    private fun fillShadingInBBox(
        shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?, alpha: Double, blendMode: KiteBlendMode, under: () -> Unit = {},
    ) {
        val box = shading.bbox?.takeIf { it.right > it.left && it.top > it.bottom }
        if (box != null) {
            val rect = KitePath.Builder().apply { rectangle(box.left, box.bottom, box.right - box.left, box.top - box.bottom) }.build()
            canvas.pushClip(rect, ctm, evenOdd = false)
        }
        try {
            under()
            canvas.fillShading(shading, ctm, clipPath, alpha = alpha, blendMode = blendMode)
        } finally {
            if (box != null) canvas.popClip()
        }
    }

    /**
     * A shading pattern fill. The pattern's own graphics state is in effect
     * (ISO 32000-1, Table 76, #158), its /Background covers the region first
     * (Table 78 limits that to pattern fills, never `sh`, #155), and the
     * shading then paints, both clipped to its box. The two are one colour for each point,
     * so an alpha or a blend mode applies to their result, not to each (#1074). The matrix
     * of [pat] maps to the device, as [handleScnFill] left it.
     */
    private fun paintShadingPattern(pat: KitePattern.Shading, region: KitePath, s: GraphicsState, evenOdd: Boolean, stroke: Boolean) {
        val ps = pat.extGState?.let { s.applyExtGState(it) } ?: s
        val alpha = if (stroke) ps.strokeAlpha else ps.fillAlpha
        val background = pat.shading.background
        val bounds = if (background == null) null else inkBounds(region, s, stroked = false)
        val grouped = bounds != null && (alpha < 1.0 || ps.blendMode != KiteBlendMode.Normal)
        // The region is the path under the CTM at the paint operator (8.5.3.1). Only the
        // shading follows the pattern matrix, so the two cannot share one matrix (#93).
        canvas.pushClip(region, s.ctm, evenOdd)
        try {
            if (grouped) canvas.beginTransparencyGroup(bounds!!, s.ctm, isolated = true, knockout = false, alpha = alpha, blendMode = ps.blendMode)
            try {
                val shading = pat.shading.withIntent(ps.renderingIntent, ps.blackPointCompensation)
                val ownAlpha = if (grouped) 1.0 else alpha
                val ownMode = if (grouped) KiteBlendMode.Normal else ps.blendMode
                fillShadingInBBox(shading, pat.matrix, null, ownAlpha, ownMode) {
                    // The clip cuts the background to the region.
                    if (background != null && bounds != null) {
                        val box = KitePath.Builder().apply { rectangle(bounds.left, bounds.bottom, bounds.right - bounds.left, bounds.top - bounds.bottom) }.build()
                        canvas.fillPath(box, s.ctm, background, evenOdd = false, alpha = ownAlpha, blendMode = ownMode)
                    }
                }
            } finally {
                if (grouped) canvas.endTransparencyGroup()
            }
        } finally {
            canvas.popClip()
        }
    }

    /** The box in user space that the fill or the stroke of [path] in [s] can mark on the page, or null when it marks nothing there. */
    private fun inkBounds(path: KitePath, s: GraphicsState, stroked: Boolean): io.github.yuroyami.kitepdf.core.KiteRectangle? {
        val box = path.rectangleBounds() ?: return null
        val det = kotlin.math.abs(s.ctm.a * s.ctm.d - s.ctm.b * s.ctm.c)
        if (!(det > 0.0) || !det.isFinite()) return null
        // The stroke reaches past the path by half its width, more at a miter join or a square cap,
        // and antialiasing by a pixel more.
        val pixel = 1.0 / kotlin.math.sqrt(det)
        val reach = if (!stroked) 0.0 else maxOf(s.lineWidth, pixel) / 2 * maxOf(if (s.lineJoin == 0) s.miterLimit else 1.0, 1.5)
        val grow = reach + 2 * pixel
        val page = pageClipIn(s.ctm)?.rectangleBounds() ?: return io.github.yuroyami.kitepdf.core.KiteRectangle(box.left - grow, box.bottom - grow, box.right + grow, box.top + grow)
        // Two pixels past the page too, so its edge stays inside.
        val edge = 2 * pixel
        val left = maxOf(box.left - grow, page.left - edge)
        val bottom = maxOf(box.bottom - grow, page.bottom - edge)
        val right = minOf(box.right + grow, page.right + edge)
        val top = minOf(box.top + grow, page.top + edge)
        return if (left < right && bottom < top) io.github.yuroyami.kitepdf.core.KiteRectangle(left, bottom, right, top) else null
    }

    /**
     * Fill [clipPath] with a tiling pattern (ISO 32000-1 §8.7.3): clip to the
     * region, then replay the pattern cell's content stream at every
     * `/XStep`,`/YStep` offset that intersects the region. The matrix of [pat]
     * maps to the device, as [handleScnFill] left it. An uncoloured
     * pattern (PaintType 2) paints in [color], the colour the `scn` operands gave,
     * and its cell cannot set a colour of its own (ISO 32000-1, 8.7.3.3, #94).
     */
    private fun renderTilingPattern(
        pat: KitePattern.Tiling, clipPath: KitePath, s: GraphicsState, evenOdd: Boolean, alpha: Double,
        color: RgbColor,
    ) {
        val cells = tilingRange(pat, clipPath, s) ?: return
        // A cell that paints with its own pattern, or a ring of patterns that name each other, is not
        // in the spec, so it is salvage: a pattern already painting paints nothing when it comes round
        // again, and cell nesting counts toward the form depth. Without this the render recursed until
        // the stack ran out (#972).
        // A ring moves the pattern to a new place each time round, so its matrix does not count.
        val placeless = pat.copy(matrix = KiteMatrix.IDENTITY)
        if (!canNest() || !activeTilings.add(placeless)) return
        formDepth++
        try {
            if (cells.count > FINE_TILES && renderFineTiling(pat, clipPath, s, evenOdd, alpha, color, cells)) return
            if (!cells.canReplay) {
                kiteWarn { "pattern: a fill of ${cells.count} cells is left out, as the canvas cannot repeat the pixels of one" }
                return
            }
            renderTilingCells(pat, clipPath, s, evenOdd, alpha, color, cells)
        } finally {
            formDepth--
            activeTilings.remove(placeless)
        }
    }

    /**
     * The cells of a tiling pattern that a fill needs, by column [i0] to [i1] and by row [j0] to [j1], and the
     * part of the device, [area], that they fill. The lattice is unbounded, so the numbers can pass an Int.
     */
    private class TilingRange(val i0: Double, val i1: Double, val j0: Double, val j1: Double, val area: DoubleArray) {
        val count: Double get() = (i1 - i0 + 1) * (j1 - j0 + 1)

        /** Whether the cells are few enough to draw each of them. */
        val canReplay: Boolean
            get() = count <= MAX_TILES && i0 >= Int.MIN_VALUE && i1 <= Int.MAX_VALUE && j0 >= Int.MIN_VALUE && j1 <= Int.MAX_VALUE
    }

    /** The cells of [pat] that can touch the fill of [clipPath], or null when there are none. */
    private fun tilingRange(pat: KitePattern.Tiling, clipPath: KitePath, s: GraphicsState): TilingRange? {
        val xs = pat.xStep
        val ys = pat.yStep
        if (xs == 0.0 || ys == 0.0) return null
        val toPattern = pat.matrix.invert() ?: return null
        // Only the part of the fill on the page can show, so the cells are counted there: a fill that
        // ran far past the page counted cells that nothing draws and reached the limit (#769).
        val dev = deviceBounds(clipPath, s.ctm)?.let { b -> pageDeviceBounds?.let { p -> intersectBounds(b, p) } ?: b } ?: return null

        // Map the region's device-space corners into pattern space to find the
        // range of tile indices that can intersect it.
        val corners = listOf(
            toPattern.transformPoint(dev[0], dev[1]), toPattern.transformPoint(dev[2], dev[1]),
            toPattern.transformPoint(dev[0], dev[3]), toPattern.transformPoint(dev[2], dev[3]),
        )
        val pMinX = corners.minOf { it.first }; val pMaxX = corners.maxOf { it.first }
        val pMinY = corners.minOf { it.second }; val pMaxY = corners.maxOf { it.second }
        val axs = kotlin.math.abs(xs); val ays = kotlin.math.abs(ys)
        // The lattice is unbounded (ISO 32000-1, 8.7.3.1), so the range is weighed in Double before
        // any Int is taken: Int spans of a saturated range wrapped, two spans of -1 made a count of
        // 1, and the loops then ran over 1.8e19 cells (#971).
        // Cell i spans i * XStep + BBox.left to i * XStep + BBox.right, so it can touch the fill only
        // when that span overlaps it, both ends strict: the inclusive ends replayed a ring of cells
        // past the fill on every side, 9 to 16 cells for a fill of one cell's size (#774).
        val fi0 = kotlin.math.floor((pMinX - pat.bbox.right) / axs) + 1
        val fi1 = kotlin.math.ceil((pMaxX - pat.bbox.left) / axs) - 1
        val fj0 = kotlin.math.floor((pMinY - pat.bbox.top) / ays) + 1
        val fj1 = kotlin.math.ceil((pMaxY - pat.bbox.bottom) / ays) - 1
        if (!(fi1 >= fi0 && fj1 >= fj0)) return null
        return TilingRange(fi0, fi1, fj0, fj1, dev)
    }

    /**
     * Fills [clipPath] with [cells], very many of them, of [pat]: the cell draws once, into pixels, and
     * each pixel of the fill takes the mean of what it covers of the lattice (#1073). MuPDF and
     * PDFium repeat a bitmap of the cell too, and ISO 32000-1, 8.7.3.1 knows no limit to the count.
     * Returns false, having drawn nothing, when the canvas has no pixels to give, or fewer than the
     * page has and the cells are few enough to draw each of them.
     *
     * A cell drawn this way takes more of the stack than one that is replayed, so only [MAX_FINE_TILINGS]
     * draw inside each other, and the cells inside those are replayed (#1069).
     */
    private fun renderFineTiling(
        pat: KitePattern.Tiling, clipPath: KitePath, s: GraphicsState, evenOdd: Boolean, alpha: Double,
        color: RgbColor, cells: TilingRange,
    ): Boolean {
        if (fineTilings >= MAX_FINE_TILINGS) return false
        val period = cellsOfOnePeriod(pat, cells.area) ?: return false
        canvas.pushClip(clipPath, s.ctm, evenOdd)
        // One object to a knockout group, as the cells of [renderTilingCells] are.
        val grouped = opensTilingGroup(s, alpha) && beginTilingGroup(clipPath, s, alpha)
        fineTilings++
        try {
            val area = cells.area
            return canvas.rasterStep(io.github.yuroyami.kitepdf.core.KiteRectangle(area[0], area[1], area[2], area[3]), KiteMatrix.IDENTITY) { scope ->
                val tiled = if (cells.canReplay && scaleOf(scope.toPixels) < 0.999) null else tiledPixels(scope, pat, color, period)
                // The fill's alpha and blend mode apply once, to the whole pattern fill (#156).
                if (tiled != null) {
                    if (grouped) scope.draw(tiled) else scope.draw(tiled, alpha, s.blendMode)
                }
                tiled != null
            }
        } finally {
            fineTilings--
            if (grouped) canvas.endTransparencyGroup()
            canvas.popClip()
        }
    }

    /** The fills of [renderFineTiling] that are open, one inside the other. */
    private var fineTilings = 0

    /** The cells of [pat] whose box reaches into the period from the pattern's origin to one step, or null when they are many. */
    private fun cellsOfOnePeriod(pat: KitePattern.Tiling, area: DoubleArray): TilingRange? {
        val xs = kotlin.math.abs(pat.xStep)
        val ys = kotlin.math.abs(pat.yStep)
        val cells = TilingRange(
            kotlin.math.floor(-pat.bbox.right / xs) + 1, kotlin.math.ceil((xs - pat.bbox.left) / xs) - 1,
            kotlin.math.floor(-pat.bbox.top / ys) + 1, kotlin.math.ceil((ys - pat.bbox.bottom) / ys) - 1, area,
        )
        return cells.takeIf { it.count <= FINE_TILES && kotlin.math.abs(it.i0) <= FINE_TILES && kotlin.math.abs(it.j0) <= FINE_TILES }
    }

    /** How the cell of [renderFineTiling] draws: its size in pixels, the maps from the pattern to those pixels and to the device, and from the pixels of the fill to the pattern. */
    private class CellPlan(val width: Int, val height: Int, val toCell: KiteMatrix, val toDevice: KiteMatrix, val toPattern: KiteMatrix)

    private fun cellPlan(scope: KiteRasterScope, pat: KitePattern.Tiling): CellPlan? {
        val xs = kotlin.math.abs(pat.xStep)
        val ys = kotlin.math.abs(pat.yStep)
        val toPixels = scope.toPixels.concat(pat.matrix)
        val toPattern = toPixels.invert() ?: return null
        val toDevice = scope.toPixels.invert() ?: return null
        // Larger than on the page, so that a mean over part of a cell pixel stays exact enough.
        val pixelsX = kotlin.math.hypot(toPixels.a, toPixels.b) * xs
        val pixelsY = kotlin.math.hypot(toPixels.c, toPixels.d) * ys
        if (!(pixelsX > 0.0 && pixelsY > 0.0)) return null
        val width = cellSide(pixelsX, scope.width)
        val height = cellSide(pixelsY, scope.height)
        val toCell = KiteMatrix(width / xs, 0.0, 0.0, height / ys, 0.0, 0.0)
        return CellPlan(width, height, toCell, toDevice.concat(toCell), toPattern)
    }

    /** The lattice of [pat] over the box of [scope], from one drawing of [period]. */
    private fun tiledPixels(scope: KiteRasterScope, pat: KitePattern.Tiling, color: RgbColor, period: TilingRange): KiteRaster? {
        val plan = cellPlan(scope, pat) ?: return null
        val savedScale = cellScale
        cellScale *= scaleOf(plan.toDevice) / scaleOf(pat.matrix)
        val raster = try {
            scope.render(null) { paintTilingCells(pat, color, plan.toDevice, period) }
        } finally {
            cellScale = savedScale
        }
        return CellPixels(raster, plan.width, plan.height).tile(scope.width, scope.height, plan.toCell.concat(plan.toPattern))
    }

    /** The side in pixels at which a cell of [pixels] on the page draws, in a raster that has [room]: twice the size, and at least 16. */
    private fun cellSide(pixels: Double, room: Int): Int {
        val factor = maxOf(2.0, kotlin.math.ceil(MIN_CELL_SIDE / pixels))
        return kotlin.math.round(pixels * factor).coerceIn(1.0, room.toDouble().coerceAtLeast(1.0)).toInt()
    }

    /** How much larger than on the page the cell of [renderFineTiling] draws now. A thin line has a least width on the page. */
    private var cellScale = 1.0

    /**
     * The line width of [s] for the canvas. A canvas gives a width of 0 one pixel and every other
     * line a fifth of one at least, which in an enlarged cell are [cellScale] times as much.
     */
    private fun strokeWidth(s: GraphicsState): Double {
        if (cellScale == 1.0) return s.lineWidth
        val pixel = cellScale / scaleOf(s.ctm)
        return if (!pixel.isFinite()) s.lineWidth else if (s.lineWidth > 0.0) maxOf(s.lineWidth, pixel / 5) else pixel
    }

    /** How much larger [m] makes a length, as the mean over both directions. */
    private fun scaleOf(m: KiteMatrix): Double = kotlin.math.sqrt(kotlin.math.abs(m.a * m.d - m.b * m.c))

    /** The tiling patterns whose cells are being painted, for the cycle check of [renderTilingPattern]. */
    private val activeTilings = HashSet<KitePattern.Tiling>()

    /** What a tiling pattern's cell draws with, loaded once a render for each pattern (#774). */
    private class TilingCell(val resources: StreamResources, val ops: List<Operation>)

    /** By the content and resource objects of the pattern, which its copies in other places share; a hash of them would walk both on each lookup. */
    private val tilingCells = ArrayList<Pair<KitePattern.Tiling, TilingCell>>()

    private fun tilingCell(pat: KitePattern.Tiling): TilingCell = tilingCells.firstOrNull { it.first.contentBytes === pat.contentBytes && it.first.resources === pat.resources }?.second ?: run {
        val res = StreamResources(pat.resources)
        TilingCell(res, ContentStreamParser.parse(pat.contentBytes, res.colorSpaces)).also { tilingCells += pat to it }
    }

    private fun renderTilingCells(
        pat: KitePattern.Tiling, clipPath: KitePath, s: GraphicsState, evenOdd: Boolean, alpha: Double,
        color: RgbColor, cells: TilingRange,
    ) {
        canvas.pushClip(clipPath, s.ctm, evenOdd)
        // The fill's alpha and blend mode apply once, to the whole pattern fill,
        // not again to each cell's own paints (#156).
        val grouped = opensTilingGroup(s, alpha) && beginTilingGroup(clipPath, s, alpha)
        try {
            paintTilingCells(pat, color, pat.matrix, cells)
        } finally {
            if (grouped) canvas.endTransparencyGroup()
            canvas.popClip()
        }
    }

    /** Paints [cells] of the lattice of [pat], whose space [patternCtm] maps to the device. */
    private fun paintTilingCells(pat: KitePattern.Tiling, color: RgbColor, patternCtm: KiteMatrix, cells: TilingRange) {
        // The cell's resources and operators load once a render for each pattern, as a form's do,
        // not again for each fill (#774).
        val cell = tilingCell(pat)
        val uncolored = pat.paintType == 2
        // ISO 32000-1, 8.7.3.1, Table 75: the pattern's box clips each cell, so a
        // cell that draws past it cannot flood the fill (#95).
        val cellBox = boxPath(pat.bbox)
        val clipBase = activeClipCount
        // A pending W/W* belongs to the enclosing stream, not the tile cell.
        val savedPendingClip = pendingClip
        pendingClip = 0
        val savedPatternBase = patternBaseCtm
        val savedIgnore = type3IgnoreColor
        type3IgnoreColor = uncolored
        val savedKnockout = knockingOut
        knockingOut = false
        try {
            cells@ for (j in cells.j0.toInt()..cells.j1.toInt()) for (i in cells.i0.toInt()..cells.i1.toInt()) {
                // A spent operator budget or a cancelled render ends the lattice too: dispatch alone
                // returns at once, but each cell still pushed a clip and built its state (#971).
                if (cancelled || dispatchedOps > MAX_DISPATCHED_OPS) break@cells
                // Table 75: a step may be negative, and the lattice is the same as for its absolute
                // value, which the index range is weighed by; the signed step placed the mirror image
                // of the cells the fill needs, which the fill clip cut away (#771).
                val tileCtm = patternCtm.concat(KiteMatrix.translation(i * kotlin.math.abs(pat.xStep), j * kotlin.math.abs(pat.yStep)))
                renderTilingCell(cell, cellBox, tileCtm, color.takeIf { uncolored })
                // Drop any clips the tile's content left unbalanced.
                popClipsTo(clipBase)
                pendingClip = 0
            }
        } finally {
            pendingClip = savedPendingClip
            patternBaseCtm = savedPatternBase
            type3IgnoreColor = savedIgnore
            knockingOut = savedKnockout
        }
    }

    private fun opensTilingGroup(s: GraphicsState, alpha: Double): Boolean = alpha < 1.0 || s.blendMode != KiteBlendMode.Normal || knockingOut

    /** Opens the group that a fill in [alpha] and the blend mode of [s] paints its cells into. False when the fill has no box. */
    private fun beginTilingGroup(clipPath: KitePath, s: GraphicsState, alpha: Double): Boolean {
        val box = deviceBounds(clipPath, KiteMatrix.IDENTITY) ?: return false
        canvas.beginTransparencyGroup(
            io.github.yuroyami.kitepdf.core.KiteRectangle(box[0], box[1], box[2], box[3]), s.ctm,
            isolated = true, knockout = false, alpha = alpha, blendMode = s.blendMode,
        )
        return true
    }

    /** Draws one cell under [ctm], in [color] when the pattern is uncoloured. It leaves the clip of [box] and any of its own to the caller. */
    private fun renderTilingCell(cell: TilingCell, box: KitePath, ctm: KiteMatrix, color: RgbColor?) {
        patternBaseCtm = ctm
        canvas.pushClip(box, ctm, false)
        activeClipCount++
        val scope = openScope()
        try {
            runStream(cell.ops, tileState(ctm, color), cell.resources)
        } finally {
            closeScope(scope, null)
        }
    }

    private fun tileState(ctm: KiteMatrix, color: RgbColor?): GraphicsStack = GraphicsStack(
        if (color != null) GraphicsState(ctm = ctm, fillColor = color, strokeColor = color) else GraphicsState(ctm = ctm),
    )

    /** The device bounds of the page's crop box, which bound the cells a pattern fill counts (#769). */
    private var pageDeviceBounds: DoubleArray? = null

    /** The page's device box as a path in the user space of [ctm], or null when [ctm] has no inverse. */
    private fun pageClipIn(ctm: KiteMatrix): KitePath? {
        val d = pageDeviceBounds ?: return null
        val inverse = ctm.invert() ?: return null
        return KitePath.Builder().apply {
            moveTo(inverse.transformX(d[0], d[1]), inverse.transformY(d[0], d[1]))
            lineTo(inverse.transformX(d[2], d[1]), inverse.transformY(d[2], d[1]))
            lineTo(inverse.transformX(d[2], d[3]), inverse.transformY(d[2], d[3]))
            lineTo(inverse.transformX(d[0], d[3]), inverse.transformY(d[0], d[3]))
            close()
        }.build()
    }

    /** The device bounds of [box] under [ctm]. */
    private fun deviceBounds(box: io.github.yuroyami.kitepdf.core.KiteRectangle, ctm: KiteMatrix): DoubleArray? =
        deviceBounds(KitePath.Builder().apply { rectangle(box.left, box.bottom, box.right - box.left, box.top - box.bottom) }.build(), ctm)

    /** The overlap of two device bounds, or null when they do not meet. */
    private fun intersectBounds(a: DoubleArray, b: DoubleArray): DoubleArray? {
        val out = doubleArrayOf(maxOf(a[0], b[0]), maxOf(a[1], b[1]), minOf(a[2], b[2]), minOf(a[3], b[3]))
        return if (out[0] <= out[2] && out[1] <= out[3]) out else null
    }

    /** Axis-aligned device-space bounds of [path] under [ctm], or null if empty. */
    private fun deviceBounds(path: KitePath, ctm: KiteMatrix): DoubleArray? {
        var minX = Double.POSITIVE_INFINITY; var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY
        var any = false
        fun acc(x: Double, y: Double) {
            val (dx, dy) = ctm.transformPoint(x, y)
            if (dx < minX) minX = dx; if (dx > maxX) maxX = dx
            if (dy < minY) minY = dy; if (dy > maxY) maxY = dy
            any = true
        }
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> acc(seg.x, seg.y)
            is KitePath.Segment.LineTo -> acc(seg.x, seg.y)
            is KitePath.Segment.CurveTo -> { acc(seg.x1, seg.y1); acc(seg.x2, seg.y2); acc(seg.x3, seg.y3) }
            is KitePath.Segment.QuadTo -> { acc(seg.x1, seg.y1); acc(seg.x2, seg.y2) }
            KitePath.Segment.Close -> {}
        }
        return if (any) doubleArrayOf(minX, minY, maxX, maxY) else null
    }

    /**
     * A soft mask as [withSoftMask] hands it to the canvas: its box, its matrix, its transfer and the
     * callback that renders its group. While the same mask applies in the same coordinate system,
     * which only another `gs` or a restore changes, the same object comes back, so a canvas that
     * keeps the mask it rendered for a callback renders it once for every paint under it (#912).
     */
    private class MaskPaint(
        val mask: SoftMask.MaskGroup,
        val baseCtm: KiteMatrix,
        val maskBBox: io.github.yuroyami.kitepdf.core.KiteRectangle,
        val maskCtm: KiteMatrix,
        val transfer: KiteMaskTransfer?,
        val renderMask: (KiteCanvas) -> Unit,
    )

    private var lastMaskPaint: MaskPaint? = null

    /**
     * Wrap [paint] in a soft-mask layer when the current graphics state has
     * one active. Without an SMask the lambda is invoked directly. With an
     * SMask, the canvas's [KiteCanvas.applySoftMask] gets two callbacks:
     * one that draws the content, one that re-renders the mask group into
     * a separate layer, blended via `DstIn`.
     */
    private fun withSoftMask(state: GraphicsState, unmapped: () -> Unit) {
        // The transfer function maps the paint's colours before the mask gates it (ISO 32000-1, 10.4, #909).
        val transfer = state.transfer
        val paint = if (transfer == null) unmapped else ({ withTransfer(transfer, unmapped) })
        val memo = maskPaintOf(state)
        if (memo == null) {
            paint(); return
        }
        val mask = memo.mask
        // Without a transfer function, the overload that every canvas and wrapper knows.
        // A wrapper that delegates with `by` sends the other overload past itself.
        if (memo.transfer == null) {
            canvas.applySoftMask(mask.kind, memo.maskBBox, memo.maskCtm, paint, memo.renderMask)
        } else {
            canvas.applySoftMask(mask.kind, memo.maskBBox, memo.maskCtm, memo.transfer, paint, memo.renderMask)
        }
    }

    /** The soft mask of [state], or null when it has none. */
    private fun maskPaintOf(state: GraphicsState): MaskPaint? {
        val mask = state.softMask as? SoftMask.MaskGroup ?: return null
        // The mask lives in the coordinate system in force when gs set it, so a
        // later cm moves the content, never the mask (ISO 32000-1, 11.6.5.2, #67).
        val baseCtm = state.softMaskCtm ?: state.ctm
        return lastMaskPaint?.takeIf { it.mask === mask && it.baseCtm == baseCtm } ?: maskPaint(mask, baseCtm).also { lastMaskPaint = it }
    }

    /**
     * Paints [paint] with each colour component mapped through [transfer] (#909): the paint renders
     * alone into a raster of the page, which is mapped and then drawn. A canvas without raster steps
     * paints it unmapped, as before.
     */
    private fun withTransfer(transfer: KiteTransfer, paint: () -> Unit) {
        val drawn = canvas.rasterStep(pageBoxIn(pageBaseCtm), pageBaseCtm) { scope ->
            val raster = scope.render(null, paint)
            val px = raster.pixels
            for (i in px.indices) if (px[i] ushr 24 != 0) px[i] = transfer.map(px[i])
            scope.draw(raster, 1.0, KiteBlendMode.Normal)
            true
        }
        if (!drawn) paint()
    }

    private fun maskPaint(mask: SoftMask.MaskGroup, baseCtm: KiteMatrix): MaskPaint {
        // The mask group has its own /BBox + /Matrix the renderer should
        // honour. We pass them along so the backend's saveLayer can size
        // the offscreen correctly.
        val maskMatrix = missingAsNull { mask.group.dict.getArray("Matrix", resolver) }?.let { arr ->
            KiteMatrix(
                arr.getOrNull(0).toDouble(), arr.getOrNull(1).toDouble(),
                arr.getOrNull(2).toDouble(), arr.getOrNull(3).toDouble(),
                arr.getOrNull(4).toDouble(), arr.getOrNull(5).toDouble(),
            )
        } ?: KiteMatrix.IDENTITY
        val maskCtm = baseCtm.concat(maskMatrix)
        // /TR maps each value of the group to the mask value, and /BC is the backdrop
        // that a luminosity group composites over (ISO 32000-1, 11.6.5.2, Table 144, #68).
        val transfer = mask.transfer?.let { f ->
            maskTransfers.getOrPut(f) { KiteMaskTransfer.of { f.evaluate(doubleArrayOf(it))[0] } }
        }
        val backdrop = if (mask.kind == SoftMask.Kind.Luminosity) maskBackdrop(mask) else null
        // Where the group paints nothing, the mask value is that of the backdrop: black
        // for a luminosity mask, transparent for an alpha mask, then through /TR.
        val backdropLevel = kotlin.math.round((backdrop?.let { 0.30 * it.r + 0.59 * it.g + 0.11 * it.b } ?: 0.0) * 255)
            .toInt().let { transfer?.get(it) ?: it }
        // The box may be an indirect array (ISO 32000-1, 7.3.10). A box that
        // cannot be read must not cut the content away: it covers the page (#255).
        // A backdrop that lets the content through also covers the page.
        val groupBox = missingAsNull { mask.group.dict.getArray("BBox", resolver) }
            ?.takeIf { it.size >= 4 }?.let { arr ->
                io.github.yuroyami.kitepdf.core.KiteRectangle(
                    arr.getOrNull(0).toDouble(), arr.getOrNull(1).toDouble(),
                    arr.getOrNull(2).toDouble(), arr.getOrNull(3).toDouble(),
                )
            }
        val maskBBox = if (groupBox != null && (backdropLevel == 0 || pageCropBox == null)) groupBox else pageBoxIn(maskCtm)
        val renderMask = { childCanvas: KiteCanvas ->
            // A backend starts a luminosity mask on black, so a backdrop of another
            // colour paints over the whole page before the group does. Some backends
            // mask past the mask box, and there the backdrop must show too.
            if (backdrop != null) {
                paintMaskBackdrop(childCanvas, if (pageCropBox != null) pageBoxIn(maskCtm) else maskBBox, maskCtm, backdrop)
            }
            // Recurse into the same renderer pipeline but onto whatever
            // canvas the backend handed us. The mask group's content
            // stream is rendered with a fresh graphics state. The spec
            // says soft masks render onto a transparent backdrop with
            // their own state stack (§11.6.5).
            renderMaskGroup(mask.group, childCanvas, baseCtm)
        }
        return MaskPaint(mask, baseCtm, maskBBox, maskCtm, transfer, renderMask)
    }

    /** The /BC colour of a luminosity mask in RGB, or null when it is black or absent. */
    private fun maskBackdrop(mask: SoftMask.MaskGroup): RgbColor? {
        val components = mask.backdrop ?: return null
        // The components are in the colour space of the group (ISO 32000-1, Table 144).
        val cs = missingAsNull { mask.group.dict.getDict("Group", resolver) }?.get("CS")
        val space = cs?.let { missingAsNull { KiteColorSpace.resolve(it, resolver) } } ?: when (components.size) {
            3 -> KiteColorSpace.DeviceRGB
            4 -> KiteColorSpace.DeviceCMYK
            else -> KiteColorSpace.DeviceGray
        }
        val rgb = space.toRgb(DoubleArray(space.componentCount) { components.getOrElse(it) { 0.0 } })
        return rgb.takeUnless { it.r <= 0.0 && it.g <= 0.0 && it.b <= 0.0 }
    }

    /**
     * True when a paint inside [form] can blend in a mode other than Normal, so the isolation
     * of its group shows (ISO 32000-1, 11.4.5). With Normal paints alone, an isolated group
     * looks the same painted straight onto the page. The mode can come from any stream that the
     * form reaches: a nested form, a tiling cell or a Type 3 glyph, with its own resources or those
     * of the page, and from the graphics state of a shading pattern (#1079).
     */
    private fun formBlends(form: PdfDictionary, objectNumber: Long?): Boolean =
        objectNumber?.let { blendingForms[it] } ?: BlendScan(blendingForms, state = ::blendsOtherThanNormal).reachesForm(form, objectNumber)

    /** What [formBlends] found for the objects of the page being drawn, by object number. */
    private var blendingForms = HashMap<Long, Boolean>()

    /** True when a graphics state that [form] can reach holds a soft mask (ISO 32000-1, 11.6.5.2). */
    private fun formMasks(form: PdfDictionary, objectNumber: Long?): Boolean =
        objectNumber?.let { maskingForms[it] }
            ?: BlendScan(maskingForms, state = { gs -> missingAsNull { gs["SMask"]?.resolve(resolver) } is PdfDictionary }).reachesForm(form, objectNumber)

    /** What [formMasks] found for the objects of the page being drawn, by object number. */
    private var maskingForms = HashMap<Long, Boolean>()

    /**
     * Looks through the graphics states that a content stream can reach by its resources, in nested
     * forms, tiling cells, Type 3 glyphs and shading patterns, for one that [state] accepts, and
     * through the forms for one that [form] accepts. It looks into each object once, so a ring ends,
     * and it keeps the dictionaries left to look into in a list, since a file can nest them deeper
     * than a thread's stack is. What it finds about each object goes into [known], where a later scan
     * for the same thing reads it. Past [MAX_BLEND_SCAN] objects the answer is yes, which is always
     * drawn right and only slower.
     */
    private inner class BlendScan(
        val known: HashMap<Long, Boolean>? = null,
        val state: (PdfDictionary) -> Boolean,
        val form: (PdfDictionary, Long?) -> Boolean = { _, _ -> false },
    ) {
        /** The objects looked into, by number, each with the object whose resources name it. */
        private val seen = HashMap<Long, Long?>()

        /** Resources left to look into, and the object they belong to. */
        private val pending = ArrayDeque<Pair<PdfDictionary, Long?>>()

        /** Whether [dict], a form, reaches one through its own resources, or through the page's when it has none. */
        fun reachesForm(dict: PdfDictionary, objectNumber: Long? = null): Boolean {
            if (form(dict, objectNumber)) return true
            if (objectNumber != null) seen[objectNumber] = null
            val shared = sharedResources(dict)
            if (shared != null) {
                known?.get(shared)?.let { reached ->
                    if (objectNumber != null) known[objectNumber] = reached
                    return reached
                }
                seen[shared] = objectNumber
            }
            return reaches(missingAsNull { dict.getDict("Resources", resolver) } ?: pageResources, owner = shared ?: objectNumber)
        }

        /**
         * The object number of the resource dictionary of [dict], when it names one by reference. Many forms
         * can share one, and a scan looks into it once for all of them.
         */
        private fun sharedResources(dict: PdfDictionary): Long? = (dict["Resources"] as? PdfReference)?.let { -2 - it.objectNumber }

        /** Whether [resources] of [owner] reach one, of which only the entries in [named] count when it is not null. */
        fun reaches(resources: PdfDictionary?, named: Set<String>? = null, owner: Long? = null): Boolean {
            if (resources == null) return false
            if (resources === pageResources && named == null) seen[PAGE_RESOURCES] = owner
            pending.addLast(resources to owner)
            var looked = 0
            var names = named
            while (pending.isNotEmpty()) {
                val (next, of) = pending.removeLast()
                if (++looked > MAX_BLEND_SCAN || holds(next, of, names)) {
                    // Every object on the way to it reaches it too.
                    var n = of
                    while (n != null && known != null && known.put(n, true) != true) n = seen[n]
                    pending.clear()
                    return true
                }
                names = null
            }
            if (known != null) for (n in seen.keys) known[n] = false
            return false
        }

        /** Whether an entry of [resources] is one. The resources of the streams among them join [pending]. */
        private fun holds(resources: PdfDictionary, owner: Long?, named: Set<String>?): Boolean {
            fun any(category: String, test: (PdfObject, Long?) -> Boolean): Boolean =
                missingAsNull { resources.getDict(category, resolver) }?.map?.any { (name, entry) ->
                    if (named != null && name !in named) return@any false
                    val number = (entry as? PdfReference)?.objectNumber
                    if (number != null) {
                        known?.get(number)?.let { return@any it }
                        if (number in seen) return@any false
                        seen[number] = owner
                    }
                    if (seen.size > MAX_BLEND_SCAN) return@any true
                    missingAsNull { entry.resolve(resolver) }?.let { test(it, number) } == true
                } == true
            // The resources of the page count once: a second stream that borrows them adds nothing.
            fun look(dict: PdfDictionary, number: Long?): Boolean {
                val shared = sharedResources(dict)
                if (shared != null) {
                    known?.get(shared)?.let { reached ->
                        if (reached && number != null) known[number] = true
                        return reached
                    }
                    if (shared in seen) return false
                }
                val own = missingAsNull { dict.getDict("Resources", resolver) }
                if (own != null) {
                    if (shared != null) seen[shared] = number ?: owner
                    pending.addLast(own to (shared ?: number ?: owner))
                } else if (PAGE_RESOURCES !in seen) {
                    seen[PAGE_RESOURCES] = number ?: owner
                    pageResources?.let { pending.addLast(it to (number ?: owner)) }
                }
                return false
            }
            return any("ExtGState") { it, _ -> it is PdfDictionary && state(it) } ||
                any("Pattern") { it, number ->
                    when (it) {
                        is PdfStream -> look(it.dict, number)
                        is PdfDictionary -> missingAsNull { it.getDict("ExtGState", resolver) }?.let(state) == true
                        else -> false
                    }
                } ||
                any("Font") { it, number -> it is PdfDictionary && it.getName("Subtype") == "Type3" && look(it, number) } ||
                any("XObject") { it, number ->
                    it is PdfStream && it.dict.getName("Subtype") == "Form" && (form(it.dict, number) || look(it.dict, number))
                }
        }
    }

    /** The modes that the /BM of [gs] names, one or an array of them (ISO 32000-1, Table 58). */
    private fun blendModesOf(gs: PdfDictionary): List<String> = when (val bm = missingAsNull { gs["BM"]?.resolve(resolver) }) {
        is PdfName -> listOf(bm.value)
        is io.github.yuroyami.kitepdf.core.parser.PdfArray -> bm.items.mapNotNull { (missingAsNull { it.resolve(resolver) } as? PdfName)?.value }
        else -> emptyList()
    }

    private fun blendsOtherThanNormal(gs: PdfDictionary): Boolean = blendModesOf(gs).any { it != "Normal" && it != "Compatible" }

    /** True when [gs] names a mode that gives another colour over white paper than over nothing. */
    private fun blendsWithPaper(gs: PdfDictionary): Boolean = blendModesOf(gs).any { it !in PAPER_NEUTRAL_MODES }

    /** True when [gs] turns overprint on, which reads the colours under a paint (ISO 32000-1, 8.6.7). */
    private fun overprints(gs: PdfDictionary): Boolean =
        listOf("OP", "op").any { (missingAsNull { gs[it]?.resolve(resolver) } as? io.github.yuroyami.kitepdf.core.parser.PdfBoolean)?.value == true }

    /** True when [form] is a transparency group that is not isolated and whose paints blend, which reads its backdrop (11.4.8). */
    private fun isOpenGroup(form: PdfDictionary, objectNumber: Long?): Boolean {
        val group = missingAsNull { form.getDict("Group", resolver) }?.takeIf { it.getName("S") == "Transparency" } ?: return false
        val isolated = (missingAsNull { group["I"]?.resolve(resolver) } as? io.github.yuroyami.kitepdf.core.parser.PdfBoolean)?.value == true
        return !isolated && formBlends(form, objectNumber)
    }

    /**
     * Draws [image] with the alpha and the blend mode of [s] (ISO 32000-1, 11.3.5). A Normal
     * image goes through the overload that every canvas and wrapper knows: a wrapper that
     * delegates with `by` sends the other overload past itself (#290).
     */
    private fun paintImage(image: KiteImageData, s: GraphicsState) {
        if (image.isImageMask && s.fillPattern != null) {
            paintStencilPattern(image, s)
            return
        }
        val paint = {
            if (s.blendMode == KiteBlendMode.Normal) {
                canvas.drawImage(image, s.ctm, s.fillAlpha)
            } else {
                canvas.drawImage(image, s.ctm, s.fillAlpha, s.blendMode)
            }
        }
        if (canvas !is KnockoutCanvas && Overprint.image(canvas, image, s, outputIntent?.space, paint)) return
        paint()
    }

    /**
     * A stencil mask painted while the fill colour is a pattern: the mask gates the pattern, which
     * paints through it (ISO 32000-1, 8.9.6.2 and 8.7.3.1), as MuPDF clips to the mask and shows
     * the pattern. It painted the flat default colour of the Pattern space, black (#780).
     */
    private fun paintStencilPattern(image: KiteImageData, s: GraphicsState) {
        val pat = s.fillPattern
        if (pat !is KitePattern.Shading && pat !is KitePattern.Tiling) return // unsupported: paint nothing, as a path does
        val unit = KitePath.Builder().apply { rectangle(0.0, 0.0, 1.0, 1.0) }.build()
        canvas.applySoftMask(
            SoftMask.Kind.Alpha, io.github.yuroyami.kitepdf.core.KiteRectangle(0.0, 0.0, 1.0, 1.0), s.ctm,
            render = {
                when (pat) {
                    is KitePattern.Shading -> paintShadingPattern(pat, unit, s, evenOdd = false, stroke = false)
                    is KitePattern.Tiling -> renderTilingPattern(pat, unit, s, false, s.fillAlpha, s.fillColor)
                    else -> {}
                }
            },
            renderMask = { mask -> mask.drawImage(image, s.ctm, 1.0) },
        )
    }

    /** The page crop box in the space [maskCtm] maps to the device, for a mask box that cannot be read. */
    private fun pageBoxIn(maskCtm: KiteMatrix): io.github.yuroyami.kitepdf.core.KiteRectangle {
        val crop = pageCropBox ?: return UNBOUNDED_MASK_BOX
        val toMask = maskCtm.invert()?.concat(pageBaseCtm) ?: return crop
        val xs = DoubleArray(4); val ys = DoubleArray(4)
        for ((i, corner) in listOf(crop.left to crop.bottom, crop.right to crop.bottom, crop.right to crop.top, crop.left to crop.top).withIndex()) {
            xs[i] = toMask.transformX(corner.first, corner.second)
            ys[i] = toMask.transformY(corner.first, corner.second)
        }
        return io.github.yuroyami.kitepdf.core.KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
    }

    private fun paintMaskBackdrop(target: KiteCanvas, b: io.github.yuroyami.kitepdf.core.KiteRectangle, maskCtm: KiteMatrix, color: RgbColor) {
        val box = KitePath.Builder().apply { rectangle(b.left, b.bottom, b.right - b.left, b.top - b.bottom) }.build()
        target.fillPath(box, maskCtm, color, evenOdd = false, alpha = 1.0, blendMode = KiteBlendMode.Normal)
    }

    private fun renderMaskGroup(formStream: PdfStream, target: KiteCanvas, baseCtm: KiteMatrix) {
        // The state starts from the CALLER's CTM (device transform included:
        // starting from IDENTITY rendered the mask unflipped and unscaled,
        // which a symmetric 72-dpi fixture hid and the 96-dpi harness caught);
        // the group's own /Matrix is applied by the form pipeline itself, so
        // pre-concatenating it here would double it.
        // A group already rendering, whose content set its own mask again with gs, paints nothing
        // when it comes round (ISO 32000-1, 11.6.5 has no such cycle, so this is salvage, as MuPDF's
        // cycle list for xobjects is). The sub-renderer takes this one's form depth, operator budget
        // and cancellation, so mask nesting counts as form nesting, a mask spends the page's budget,
        // and a cancelled raster stops in its masks too (#973).
        if (activeMaskGroups.any { it === formStream } || cancelled) return
        activeMaskGroups.add(formStream)
        val sub = maskRenderer(target)
        try {
            sub.renderFormXObjectExternally(formStream, freshState(baseCtm))
        } finally {
            leaveMaskGroup(sub)
        }
    }

    // Functions of their own, so that their frames are gone while a mask renders, which can hold masks (#1069).
    private fun freshState(ctm: KiteMatrix) = GraphicsStack(GraphicsState(ctm = ctm))

    private fun leaveMaskGroup(sub: PageRenderer) {
        activeMaskGroups.removeAt(activeMaskGroups.lastIndex)
        dispatchedOps = sub.dispatchedOps
        nestingCapWarned = sub.nestingCapWarned
        if (sub.cancelled) cancelled = true
    }

    // We need a sub-renderer so the mask paints into [target] rather
    // than the page canvas. The cleanest thing is to construct a
    // throwaway PageRenderer instance and let it run the form-xobject
    // pipeline; that reuses every operator handler and resource walk.
    private fun maskRenderer(target: KiteCanvas): PageRenderer {
        val sub = PageRenderer(target, resolver)
        sub.cancellation = cancellation
        sub.formDepth = formDepth
        sub.nestingCapWarned = nestingCapWarned
        sub.exactGroups = exactGroups
        sub.fineTilings = fineTilings
        sub.dispatchedOps = dispatchedOps
        sub.activeMaskGroups = activeMaskGroups
        // The group is a form of this page: it reads the page's resources when it has none, hides the
        // layers that are off, and a mask inside it covers the same page (11.6.5.2, #1084).
        sub.pageResources = pageResources
        sub.pageStreamResources = pageStreamResources
        sub.optionalContent = optionalContent
        sub.forPrint = forPrint
        sub.pageCropBox = pageCropBox
        sub.pageBaseCtm = pageBaseCtm
        sub.pageDeviceBounds = pageDeviceBounds
        // What this renderer has read, it need not read again for each paint under the mask.
        sub.formResourceCache = formResourceCache
        sub.blendingForms = blendingForms
        sub.maskingForms = maskingForms
        sub.type3Data = type3Data
        sub.type3Resources = type3Resources
        sub.maskTransfers = maskTransfers
        return sub
    }

    /** The soft mask groups being rendered, shared with the sub-renderers of nested masks (#973). */
    private var activeMaskGroups = ArrayList<PdfStream>()

    /**
     * Public entry to render a form xobject onto this renderer's canvas
     * from an outer caller (the soft-mask path). Body delegates to the
     * existing [renderFormXObject] private path so we don't duplicate
     * resource loading + group setup.
     */
    internal fun renderFormXObjectExternally(formStream: PdfStream, state: GraphicsStack) {
        renderFormXObject(formStream, state)
    }

    /**
     * Handle `scn` (fill) / `SCN` (stroke). When the corresponding colour
     * space is `/Pattern`, the last operand is a `/PatternName`; we look
     * it up and stash it on the graphics state. For non-pattern colour
     * spaces we promote the components to RGB via the active colour space.
     */
    private fun handleScnFill(
        a: List<io.github.yuroyami.kitepdf.core.parser.PdfObject>,
        res: StreamResources,
        state: GraphicsStack,
        stroke: Boolean,
    ) {
        // Pattern name is always the last operand for Pattern colour-space.
        val nameOp = a.lastOrNull() as? PdfName
        if (nameOp != null) {
            // Use the parsed pattern when we have it; otherwise mark it
            // Unsupported so the fill is skipped rather than collapsing to the
            // default (black) colour and flooding the region.
            // The matrix maps to the default space of the stream that names the pattern, and a form or a
            // glyph that inherits the colour keeps that space (8.7.3.1, #1077). So the state holds the
            // pattern with its matrix to the device.
            val pat = when (val named = res.pattern(nameOp.value) ?: KitePattern.Unsupported) {
                is KitePattern.Tiling -> named.copy(matrix = patternBaseCtm.concat(named.matrix))
                is KitePattern.Shading -> named.copy(matrix = patternBaseCtm.concat(named.matrix))
                else -> named
            }
            // With [/Pattern base], the operands before the name are the colour of an
            // uncoloured pattern, in the base space (ISO 32000-1, 8.7.3.3, #94).
            val space = if (stroke) state.current.strokeColorSpace else state.current.fillColorSpace
            val base = (space as? KiteColorSpace.Unsupported)?.patternBase
            val color = if (base != null && a.size > 1) base.toRgb(DoubleArray(a.size - 1) { num(a, it) }) else null
            state.replace(
                if (stroke) state.current.copy(strokePattern = pat, strokeColor = color ?: state.current.strokeColor)
                else state.current.copy(fillPattern = pat, fillColor = color ?: state.current.fillColor),
            )
            return
        }
        // Numeric operands: dispatch through the active colour space.
        val cs = if (stroke) state.current.strokeColorSpace else state.current.fillColorSpace
        val comps = DoubleArray(a.size) { i ->
            when (val v = a[i]) {
                is io.github.yuroyami.kitepdf.core.parser.PdfInt -> v.value.toDouble()
                is io.github.yuroyami.kitepdf.core.parser.PdfReal -> v.value
                else -> 0.0
            }
        }
        val rgb = cs.toRgb(comps)
        state.replace(
            if (stroke) state.current.copy(strokeColor = rgb, strokePattern = null, strokeComponents = comps)
            else state.current.copy(fillColor = rgb, fillPattern = null, fillComponents = comps),
        )
    }

    private fun handleScFill(
        a: List<io.github.yuroyami.kitepdf.core.parser.PdfObject>,
        state: GraphicsStack,
        stroke: Boolean,
    ) {
        // `sc` / `SC` only carry numeric components (no Pattern colour-space).
        val cs = if (stroke) state.current.strokeColorSpace else state.current.fillColorSpace
        val comps = DoubleArray(a.size) { i ->
            when (val v = a[i]) {
                is io.github.yuroyami.kitepdf.core.parser.PdfInt -> v.value.toDouble()
                is io.github.yuroyami.kitepdf.core.parser.PdfReal -> v.value
                else -> 0.0
            }
        }
        val rgb = cs.toRgb(comps)
        state.replace(
            if (stroke) state.current.copy(strokeColor = rgb, strokePattern = null, strokeComponents = comps)
            else state.current.copy(fillColor = rgb, fillPattern = null, fillComponents = comps),
        )
    }

    /* ─── Text state machine ─────────────────────────────────────────────── */

    private fun moveText(state: GraphicsStack, tx: Double, ty: Double, setLeading: Boolean) {
        state.mutateText { t ->
            // ISO 32000-1 §9.4.2: Tlm_new = translate(tx,ty) × Tlm (row-vector form),
            // i.e. the offset is in UNSCALED TEXT SPACE. Apply the translation first,
            // then the line matrix, so its scale/rotation transform the offset. (concat
            // applies its argument first, so this is lineMatrix.concat(translation).)
            // The reverse order silently works only when Tm has unit scale; with the
            // font size baked into Tm (Tf size 1, scale in Tm) it collapsed line spacing.
            val moved = t.lineMatrix.concat(KiteMatrix.translation(tx, ty))
            t.copy(
                lineMatrix = moved,
                textMatrix = moved,
                leading = if (setLeading) -ty else t.leading,
            )
        }
    }

    /** Show one byte string, calling the canvas per text run and advancing Tm. */
    private fun showText(state: GraphicsStack, bytes: ByteArray) {
        val t = state.current.text
        if (bytes.isEmpty()) return
        // Text shown before any Tf uses the missing-font substitute as well.
        val font = t.font ?: missingFont

        // Type3 fonts draw by replaying char-proc content streams.
        val data = type3Data[font]
        if (data != null) {
            showTextType3(state, font, bytes, t, data, textToUser(t))
            return
        }

        val run = layOutText(state, font, bytes, t, textToUser(t))
        if (!run.hidden) paintText(run, state)
        state.mutateText { it.copy(textMatrix = it.textMatrix.concat(run.advance)) }
    }

    /**
     * Text space to user space: the text matrix, Tz and Ts, without the CTM. Since `concat(other)` applies
     * `other` first, the horizontal scaling (Tz) on x and the rise (Ts) on y go in before the text matrix, so
     * condensed or expanded type has the right glyph proportions, not just the right spacing. Stroking uses
     * this and the CTM apart, so the stroke width scales by the CTM only, as the spec prescribes.
     */
    private fun textToUser(t: TextState): KiteMatrix =
        t.textMatrix.concat(KiteMatrix(t.horizontalScaling / 100.0, 0.0, 0.0, 1.0, 0.0, t.rise))

    /**
     * One string laid out in a font whose glyphs are outlines or the host's, with what painting it needs. The
     * soft mask of a paint can hold a page of its own, so the layout is done, and its frame gone, when the
     * painting starts (#1069).
     */
    private class TextRun(
        val font: PdfFont,
        val text: TextState,
        /** True inside hidden optional content, where the text only moves the pen. */
        val hidden: Boolean,
        val fills: Boolean,
        val strokes: Boolean,
        /** The glyphs, and the same ones as a column shows them. */
        val glyphs: List<TextGlyph>,
        val painted: List<TextGlyph>,
        val vertical: VerticalRun?,
        /** The glyphs with the outlines to stroke, clip and fill with a pattern, of [shapeUnits] to the em. */
        val shapes: List<TextGlyph>,
        val shapeUnits: Int,
        /** Whether [shapes] have outlines at all. */
        val hasShapes: Boolean,
        val patternFill: Boolean,
        val overprintFill: Boolean,
        /** The maps from user space and from text space to the device, and from text space to user space. */
        val pageMatrix: KiteMatrix,
        val textToDevice: KiteMatrix,
        val textToUser: KiteMatrix,
        /** How far the run moves the text matrix. */
        val advance: KiteMatrix,
    ) {
        val unitsPerEm: Int get() = font.unitsPerEm ?: 1000
    }

    private fun layOutText(
        state: GraphicsStack, font: PdfFont, bytes: ByteArray, t: TextState, textToUser: KiteMatrix,
    ): TextRun {
        val textMatrix = t.textMatrix
        val hScale = t.horizontalScaling / 100.0
        // Text render mode (Tr, §9.3.3): 3 = invisible; 7 = clip only (no paint).
        //   fill component:   modes 0,2,4,6
        //   stroke component: modes 1,2,5,6
        //   clip component:   modes 4,5,6,7  (accumulate glyph outlines to clip)
        val mode = t.renderingMode
        val doFill = mode == 0 || mode == 2 || mode == 4 || mode == 6
        val doStroke = mode == 1 || mode == 2 || mode == 5 || mode == 6
        // Modes 4..7 accumulate the glyph outlines into a clip applied at ET
        // (§9.3.3). Mode 7 clips without painting.
        val doClip = mode >= 4
        // ONE glyph layout per run: fill, stroke, clip and the Tm
        // advance all read the same list. Outlines are resolved only when
        // something below actually consumes them.
        val hidden = ocHidden()
        val resolveOutlines = !hidden &&
            ((doFill && canvas.resolvesGlyphOutlines) ||
                ((doStroke || doClip) && font.hasOutlines))
        val laidOut = font.layoutBytes(bytes, resolveOutlines)
        // §9.4.4: per-glyph displacement includes Tc, and Tw on single-byte 0x20
        // (layoutBytes already encodes that rule in isWordSpace). Bake both into
        // the glyphs so every pen loop downstream applies them uniformly.
        val glyphs = if (t.charSpacing == 0.0 && t.wordSpacing == 0.0) laidOut
        else laidOut.map {
            it.copy(advanceAdjust = t.charSpacing + (if (it.isWordSpace) t.wordSpacing else 0.0))
        }
        // Writing mode 1 stacks the glyphs down the page, each from its own origin (9.7.4.3).
        val vertical = font.verticalMetrics(bytes)?.takeIf { it.size == glyphs.size && it.isNotEmpty() }
            ?.let { verticalRun(it, glyphs, t, textMatrix, hScale) }
        // A host face draws a column in its vertical presentation forms, and extraction keeps the text (#471).
        val painted = if (vertical != null && !font.hasOutlines) VerticalForms.of(glyphs) else glyphs

        // A pattern fills the glyph shapes, as it fills a path (ISO 32000-1, 8.7.3.1 and 9.3.6).
        val fillPattern = state.current.fillPattern
        val patternFill = doFill && canvas.resolvesGlyphOutlines &&
            (fillPattern is KitePattern.Shading || fillPattern is KitePattern.Tiling)
        // A font without a program strokes, clips and fills with a pattern through the
        // outlines of the host face that stands in for it (ISO 32000-1, 9.3.6 and 9.6.2.2, #85).
        val overprintFill = doFill && canvas.resolvesGlyphOutlines &&
            Overprint.inks(state.current, fill = true, outputIntent?.space) != null
        val hostShapes = if (!hidden && (doStroke || doClip || patternFill || overprintFill) && !font.hasOutlines) hostOutlined(painted, font) else null
        val shapes = hostShapes ?: glyphs
        val shapeUnits = if (hostShapes != null) HOST_UNITS_PER_EM else font.unitsPerEm ?: 1000
        if (doClip && !hidden) accumulateTextClip(shapes, font, t, textToUser, state.current.ctm, shapeUnits, vertical?.placements)
        return TextRun(
            font, t, hidden, doFill, doStroke, glyphs, painted, vertical, shapes, shapeUnits,
            hasShapes = font.hasOutlines || hostShapes != null, patternFill = patternFill, overprintFill = overprintFill,
            pageMatrix = state.current.ctm, textToDevice = state.current.ctm.concat(textToUser), textToUser = textToUser,
            // Advance Tm by the total width of this run. The advance is in text space,
            // so translate first then apply the text matrix (see moveText), otherwise a
            // size-in-Tm run advances in output space and the next run on the line overlaps.
            advance = if (vertical != null) KiteMatrix.translation(0.0, vertical.displacement)
            else KiteMatrix.translation(totalAdvance(glyphs, t), 0.0),
        )
    }

    private fun paintText(run: TextRun, state: GraphicsStack) {
        // Text mode 2 and 6 fill and stroke as one operator, as B does (#1072).
        if (run.fills && run.strokes && canvas.resolvesGlyphOutlines && run.hasShapes) {
            fillAndStroke(state, { shapesOf(run)?.build() }, { fillText(run, state) }, { strokeText(run, state) })
        } else {
            fillText(run, state)
            strokeText(run, state)
        }
    }

    private fun fillText(run: TextRun, state: GraphicsStack) {
        if (run.fills && !state.current.fillColorSpace.paintsNothing && state.current.fillPattern !is KitePattern.Unsupported) {
            // Without any glyph shape, the run keeps the colour the pattern falls back to.
            val shapePath = if (run.patternFill) shapesOf(run) else null
            if (shapePath != null) paintFill(shapePath, state, evenOdd = false)
            else withSoftMask(state.current) { fillGlyphs(run, state.current) }
        } else if (!canvas.resolvesGlyphOutlines) {
            // A canvas that reads text gets the runs that fill nothing too: an OCR layer
            // (mode 3), outlined and clipping text are text all the same (9.3.6, #274).
            drawRun(run, state.current.fillColor, state.current.fillAlpha, run.unitsPerEm, run.font.hasOutlines, state.current.blendMode)
        }
    }

    private fun fillGlyphs(run: TextRun, s: GraphicsState) {
        val paint = { mode: KiteBlendMode -> drawRun(run, s.fillColor, s.fillAlpha, run.unitsPerEm, run.font.hasOutlines, mode) }
        val bounds = if (run.overprintFill) shapesOf(run)?.build() else null
        if (bounds == null || !overprinted(bounds, s, fill = true, paint)) paint(s.blendMode)
    }

    private fun strokeText(run: TextRun, state: GraphicsStack) {
        if (!run.strokes || state.current.strokeColorSpace.paintsNothing) return
        if (run.hasShapes) {
            strokeTextGlyphs(state, run.text, run.shapes, run.shapeUnits, run.textToUser, run.vertical?.placements)
        } else if (!run.fills && canvas.resolvesGlyphOutlines) {
            // This canvas has no host outlines, and a filled run beats a blank one.
            withSoftMask(state.current) {
                drawRun(run, state.current.strokeColor, state.current.strokeAlpha, HOST_UNITS_PER_EM, false, state.current.blendMode)
            }
        }
    }

    private fun shapesOf(run: TextRun): KitePath.Builder? =
        glyphShapes(run.shapes, run.text, run.textToUser, run.shapeUnits, run.vertical?.placements)

    // One run to the canvas. A vertical run goes glyph by glyph to a canvas that
    // paints, and as one column to a canvas that reads text, so its line runs down.
    private fun drawRun(run: TextRun, color: RgbColor, alpha: Double, unitsPerEm: Int, hasOutlines: Boolean, blendMode: KiteBlendMode) {
        val vertical = run.vertical
        val size = run.text.fontSize
        when {
            vertical == null -> canvas.drawGlyphs(
                run.glyphs, size, unitsPerEm, hasOutlines, run.font.fontSpec, run.textToDevice, color,
                alpha = alpha, blendMode = blendMode,
            )
            canvas.resolvesGlyphOutlines -> for ((i, glyph) in run.painted.withIndex()) {
                canvas.drawGlyphs(
                    listOf(glyph), size, unitsPerEm, hasOutlines, run.font.fontSpec,
                    run.pageMatrix.concat(vertical.placements[i]), color,
                    alpha = alpha, blendMode = blendMode,
                )
            }
            else -> canvas.drawGlyphs(
                vertical.column, size, unitsPerEm, hasOutlines, run.font.fontSpec,
                run.pageMatrix.concat(vertical.columnMatrix), color,
                alpha = alpha, blendMode = blendMode,
            )
        }
    }

    /**
     * One run in vertical writing (ISO 32000-1, 9.7.4.3), placed as MuPDF places it.
     * [placements] maps text space to user space for each glyph, with the glyph's
     * horizontal origin at the pen minus its position vector. [displacement] is how far
     * the run moves the pen down the column. [column] and [columnMatrix] are the same
     * run for a canvas that reads text: one line down the page, each glyph advancing by
     * its vertical displacement along a matrix turned a quarter turn clockwise.
     */
    private class VerticalRun(
        val placements: List<KiteMatrix>,
        val displacement: Double,
        val column: List<TextGlyph>,
        val columnMatrix: KiteMatrix,
    )

    private fun verticalRun(
        metrics: List<PdfVerticalMetrics>,
        glyphs: List<TextGlyph>,
        t: TextState,
        textMatrix: KiteMatrix,
        hScale: Double,
    ): VerticalRun {
        // 9.4.4: ty = w1y x Tfs + Tc (+ Tw), and Th applies to tx only, so neither the
        // pen nor the origin shift scales with Tz. The glyph itself still does.
        val size = t.fontSize / 1000.0
        val glyphScale = KiteMatrix(hScale, 0.0, 0.0, 1.0, 0.0, t.rise)
        val placements = ArrayList<KiteMatrix>(glyphs.size)
        var penY = 0.0
        for ((i, glyph) in glyphs.withIndex()) {
            val m = metrics[i]
            val origin = KiteMatrix.translation(-m.originX * kotlin.math.abs(size), penY - m.originY * size)
            placements.add(textMatrix.concat(origin).concat(glyphScale))
            penY += m.displacement * size + glyph.advanceAdjust
        }
        // The reading line sits 0.3 em left of the first glyph's centre line, so a
        // reader's usual 0.2 em descent and 0.8 em ascent cover the column evenly.
        val first = metrics[0]
        val lineX = (glyphs[0].advanceWidth * hScale / 2.0 - first.originX) * size - 0.3 * t.fontSize
        val column = glyphs.mapIndexed { i, glyph ->
            glyph.copy(advanceWidth = -metrics[i].displacement, advanceAdjust = -glyph.advanceAdjust)
        }
        val columnMatrix = textMatrix.concat(KiteMatrix.translation(lineX, t.rise)).concat(QUARTER_TURN_CLOCKWISE)
        return VerticalRun(placements, penY, column, columnMatrix)
    }

    /**
     * The outlines of [glyphs] in user space as one path, placed the way
     * [strokeTextGlyphs] places them, or null when no glyph has an outline.
     */
    private fun glyphShapes(
        glyphs: List<TextGlyph>,
        t: TextState,
        textToUser: KiteMatrix,
        unitsPerEm: Int,
        /** Per-glyph text-to-user matrices of a vertical run, which replace the pen. */
        placements: List<KiteMatrix>?,
    ): KitePath.Builder? {
        val unitScale = t.fontSize / unitsPerEm
        val advanceScale = t.fontSize / 1000.0
        val builder = KitePath.Builder()
        var penX = 0.0
        for ((i, glyph) in glyphs.withIndex()) {
            val outline = glyph.outline
            if (outline != null && !outline.isEmpty()) {
                val toUser = if (placements != null) glyphToUser(placements[i], 0.0, glyph, unitScale)
                else glyphToUser(textToUser, penX, glyph, unitScale)
                appendPath(builder, transformPath(outline, toUser))
            }
            penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust
        }
        return builder.takeUnless { it.isEmpty() }
    }

    /**
     * Stroke the glyph outlines for the current run (render modes 1/2/5/6).
     * Builds each glyph's outline into user space (glyph units → unitScale →
     * pen advance → [textToUser]) and strokes it under s.ctm with the current
     * stroke colour/width, so modes 1/2 actually stroke rather than falling back
     * to a plain fill. A font without embedded outlines arrives with the host
     * outlines [hostOutlined] gave it, at [unitsPerEm] 1000.
     */
    private fun strokeTextGlyphs(
        state: GraphicsStack,
        t: TextState,
        /** The run's glyphs, laid out ONCE by [showText] (outlines resolved). */
        glyphs: List<TextGlyph>,
        unitsPerEm: Int,
        textToUser: KiteMatrix,
        /** Per-glyph text-to-user matrices of a vertical run, which replace the pen. */
        placements: List<KiteMatrix>? = null,
    ) {
        val s = state.current
        when (val pat = s.strokePattern) {
            null -> Unit
            // The pattern fills the stroke of every glyph at once, as it does for a path (#284).
            is KitePattern.Shading, is KitePattern.Tiling -> {
                val shapes = glyphShapes(glyphs, t, textToUser, unitsPerEm, placements) ?: return
                withSoftMask(s) { strokeWithPattern(pat, shapes.build(), s) }
                return
            }
            // An unsupported pattern paints nothing, as for a path, rather than a stale colour.
            else -> return
        }
        val unitScale = t.fontSize / unitsPerEm
        val advanceScale = t.fontSize / 1000.0
        var penX = 0.0
        // Build each glyph outline into USER space (glyph units → unitScale →
        // pen advance → text-to-user), then stroke it with s.ctm so the stroke
        // width scales by the CTM only, the pure user-space width the spec wants.
        for ((i, glyph) in glyphs.withIndex()) {
            val outline = glyph.outline
            if (outline != null && !outline.isEmpty()) {
                val toUser = if (placements != null) glyphToUser(placements[i], 0.0, glyph, unitScale)
                else glyphToUser(textToUser, penX, glyph, unitScale)
                val userPath = transformPath(outline, toUser)
                withSoftMask(s) {
                    val paint = { mode: KiteBlendMode ->
                        canvas.strokePath(
                            userPath, s.ctm, s.strokeColor, strokeWidth(s),
                            alpha = s.strokeAlpha, blendMode = mode,
                            dashArray = dashOf(s), dashPhase = dashPhaseOf(s),
                            lineCap = s.lineCap, lineJoin = s.lineJoin, miterLimit = s.miterLimit,
                        )
                    }
                    if (!overprinted(userPath, s, fill = false, paint)) paint(s.blendMode)
                }
            }
            penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust
        }
    }

    /**
     * Modes 4..7: add this run's glyph shapes to [pendingTextClip] in device
     * space, so a matrix change before ET cannot move the clip (#146). A font
     * with no embedded outlines adds the host outlines [hostOutlined] gave its
     * glyphs, or an em box per glyph on a canvas without them, since a clip
     * that is too big beats clipping everything away. An empty outline, such
     * as a space's, adds nothing (ISO 32000-1, 9.3.6, #87).
     */
    private fun accumulateTextClip(
        glyphs: List<TextGlyph>,
        font: PdfFont,
        t: TextState,
        textToUser: KiteMatrix,
        ctm: KiteMatrix,
        unitsPerEm: Int,
        /** Per-glyph text-to-user matrices of a vertical run, which replace the pen. */
        placements: List<KiteMatrix>? = null,
    ) {
        val builder = pendingTextClip ?: KitePath.Builder().also { pendingTextClip = it }
        val unitScale = t.fontSize / unitsPerEm
        val advanceScale = t.fontSize / 1000.0
        val textToDevice = ctm.concat(textToUser)
        var penX = 0.0
        for ((i, glyph) in glyphs.withIndex()) {
            // A vertical run places each glyph's horizontal origin itself; otherwise the pen does.
            val placement = placements?.let { ctm.concat(it[i]) }
            val outline = glyph.outline
            if (outline != null) {
                if (!outline.isEmpty()) {
                    val toDevice = if (placement != null) glyphToUser(placement, 0.0, glyph, unitScale)
                    else glyphToUser(textToDevice, penX, glyph, unitScale)
                    appendPath(builder, transformPath(outline, toDevice))
                }
            } else if (!font.hasOutlines && glyph.advanceWidth > 0.0) {
                val w = glyph.advanceWidth * advanceScale
                val box = KitePath.Builder().apply {
                    rectangle(0.0, -0.2 * t.fontSize, w, t.fontSize)
                }.build()
                appendPath(builder, transformPath(box, placement ?: textToDevice.concat(KiteMatrix.translation(penX, 0.0))))
            }
            penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust
        }
    }

    /**
     * [glyphs] with the outlines of the host face [canvas] draws [font] in, at
     * [HOST_UNITS_PER_EM]. A blank glyph gets an empty outline. Null on a canvas
     * that has no host outlines or does not paint.
     */
    private fun hostOutlined(glyphs: List<TextGlyph>, font: PdfFont): List<TextGlyph>? {
        if (!canvas.resolvesGlyphOutlines) return null
        return glyphs.map { glyph ->
            val outline = if (glyph.text.isBlank()) EMPTY_OUTLINE
            else canvas.hostGlyphOutline(glyph.text, font.fontSpec) ?: return null
            glyph.copy(outline = outline)
        }
    }

    /** Append every segment of [path] to [b] (subpaths stay separate). */
    private fun appendPath(b: KitePath.Builder, path: KitePath) {
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> b.moveTo(seg.x, seg.y)
            is KitePath.Segment.LineTo -> b.lineTo(seg.x, seg.y)
            is KitePath.Segment.CurveTo -> b.curveTo(seg.x1, seg.y1, seg.x2, seg.y2, seg.x3, seg.y3)
            is KitePath.Segment.QuadTo -> b.quadTo(seg.x1, seg.y1, seg.x2, seg.y2)
            KitePath.Segment.Close -> b.close()
        }
    }

    /** Apply [m] to every coordinate of [path], returning a new path. */
    private fun transformPath(path: KitePath, m: KiteMatrix): KitePath {
        val b = KitePath.Builder()
        fun p(x: Double, y: Double): Pair<Double, Double> = m.transformPoint(x, y)
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> { val (x, y) = p(seg.x, seg.y); b.moveTo(x, y) }
            is KitePath.Segment.LineTo -> { val (x, y) = p(seg.x, seg.y); b.lineTo(x, y) }
            is KitePath.Segment.CurveTo -> {
                val (x1, y1) = p(seg.x1, seg.y1); val (x2, y2) = p(seg.x2, seg.y2); val (x3, y3) = p(seg.x3, seg.y3)
                b.curveTo(x1, y1, x2, y2, x3, y3)
            }
            is KitePath.Segment.QuadTo -> {
                val (x1, y1) = p(seg.x1, seg.y1); val (x2, y2) = p(seg.x2, seg.y2)
                b.quadTo(x1, y1, x2, y2)
            }
            KitePath.Segment.Close -> b.close()
        }
        return b.build()
    }

    /**
     * TJ numeric adjustment: shift the text-cursor by [thousandthsOfEm] of em. In
     * vertical writing it moves down the column, with no horizontal scaling (9.4.3).
     */
    private fun adjustTextX(state: GraphicsStack, thousandthsOfEm: Double) {
        val t = state.current.text
        val shift = thousandthsOfEm / 1000.0 * t.fontSize
        val move = if (t.font?.isVertical == true) KiteMatrix.translation(0.0, shift)
        else KiteMatrix.translation(shift * (t.horizontalScaling / 100.0), 0.0)
        state.mutateText {
            // Text-space offset: translate first, then the text matrix (see moveText).
            it.copy(textMatrix = it.textMatrix.concat(move))
        }
    }

    /**
     * Sum of per-glyph advances, including Tc/Tw/Th adjustments, from the run's
     * already-laid-out [glyphs]. Tc/Tw arrive baked into
     * [TextGlyph.advanceAdjust] by [showText], so this and every canvas pen
     * loop advance by the same per-glyph amount.
     */
    private fun totalAdvance(glyphs: List<TextGlyph>, t: TextState): Double {
        var advance = 0.0
        val sizeFactor = t.fontSize / 1000.0
        val hScale = t.horizontalScaling / 100.0
        for (g in glyphs) {
            advance += (g.advanceWidth * sizeFactor + g.advanceAdjust) * hScale
        }
        return advance
    }

    /**
     * Show a text run in a Type3 font. Each byte's glyph is a content
     * stream replayed like a small form XObject under
     * `CTM x textToUser x pen x fontSize x FontMatrix`, with the font's own
     * /Resources (a char proc with no /Resources of its own reads the
     * page's, as the spec asks). The pen advances by
     * `width x FontMatrix.a x fontSize` plus
     * Tc/Tw, matching §9.6.5's glyph-space widths.
     */
    private fun showTextType3(
        state: GraphicsStack,
        font: PdfFont,
        bytes: ByteArray,
        t: TextState,
        data: Type3Data,
        textToUser: KiteMatrix,
    ) {
        val hidden = ocHidden()
        // ISO 32000-2, 9.3.6: render modes 3 and 7 draw no Type 3 glyph, though the
        // pen still advances (#86).
        val invisible = t.renderingMode == 3 || t.renderingMode == 7
        // A canvas that reads text cannot read the glyph drawings, so it gets the run as text.
        val readsText = !canvas.resolvesGlyphOutlines
        if (readsText && !hidden) reportType3Text(state, font, bytes, t, data, textToUser)
        var penX = 0.0
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            val proc = data.nameForCode[code]?.let { data.charProcs[it] }
            if (!hidden && !invisible && !readsText && proc != null && canNest()) {
                val glyphToUser = textToUser
                    .concat(KiteMatrix.translation(penX, 0.0))
                    .concat(KiteMatrix.scaling(t.fontSize, t.fontSize))
                    .concat(data.fontMatrix)
                replayType3Proc(proc, data.charProcObjects[data.nameForCode[code]], data, state, glyphToUser)
            }
            var adv = data.widthFor(code) * data.fontMatrix.a * t.fontSize + t.charSpacing
            if (code == 0x20) adv += t.wordSpacing
            penX += adv
        }
        val hScale = t.horizontalScaling / 100.0
        state.mutateText {
            it.copy(textMatrix = it.textMatrix.concat(KiteMatrix.translation(penX * hScale, 0.0)))
        }
    }

    /**
     * Hands a Type 3 run to a canvas that reads text, with each glyph's text from the
     * font's encoding or `/ToUnicode` and its advance from `/Widths` and `/FontMatrix`,
     * in thousandths of an em (ISO 32000-1, 9.6.5, #274).
     */
    private fun reportType3Text(
        state: GraphicsStack,
        font: PdfFont,
        bytes: ByteArray,
        t: TextState,
        data: Type3Data,
        textToUser: KiteMatrix,
    ) {
        val glyphs = font.layoutBytes(bytes, false).map { glyph ->
            val code = bytes.getOrNull(glyph.byteOffset)?.toInt()?.and(0xFF) ?: 0
            glyph.copy(
                advanceWidth = data.widthFor(code) * data.fontMatrix.a * 1000.0,
                advanceAdjust = t.charSpacing + (if (glyph.isWordSpace) t.wordSpacing else 0.0),
            )
        }
        canvas.drawGlyphs(
            glyphs, t.fontSize, 1000, false, font.fontSpec, state.current.ctm.concat(textToUser),
            state.current.fillColor, alpha = state.current.fillAlpha, blendMode = state.current.blendMode,
        )
    }

    /** The resources that the glyphs of [data] draw with: the font's, read once, or the page's (ISO 32000-1, 9.6.5, Table 112, #1088). */
    private fun type3ResourcesOf(data: Type3Data): StreamResources =
        if (data.resources == null) pageStreamResources else type3Resources.getOrPut(data) { StreamResources(data.resources) }

    private fun replayType3Proc(
        proc: PdfStream,
        procObject: Long?,
        data: Type3Data,
        parentState: GraphicsStack,
        glyphToUser: KiteMatrix,
    ) {
        val res = type3ResourcesOf(data)

        parentState.save()
        parentState.replace(parentState.current.copy(
            ctm = parentState.current.ctm.concat(glyphToUser),
        ))
        val savedPatternBase = patternBaseCtm
        patternBaseCtm = parentState.current.ctm
        val savedPendingClip = pendingClip
        pendingClip = 0
        val savedIgnore = type3IgnoreColor
        formDepth++
        type3IgnoreColor = false // each proc decides via its own d1
        type3Depth++
        val clipBase = activeClipCount
        val scope = openScope()
        try {
            runStream(type3Operations(proc, procObject, data, res), parentState, res)
        } finally {
            closeScope(scope, parentState)
            type3IgnoreColor = savedIgnore
            type3Depth--
            patternBaseCtm = savedPatternBase
            pendingClip = savedPendingClip
            formDepth--
            popClipsTo(clipBase)
            parentState.restore()
        }
    }

    private fun type3Operations(proc: PdfStream, procObject: Long?, data: Type3Data, res: StreamResources): List<Operation> {
        val parse = { ContentStreamParser.parse(io.github.yuroyami.kitepdf.PageContents.decodeNested(proc, "Type 3 glyph"), res.colorSpaces) }
        // A glyph drawn many times parses once: for the document when its font has resources of its
        // own (#118), and for the page whose resources it reads when it has none (#1088).
        return if (data.resources != null) cachedOperations(procObject, parse) else res.borrowedOperations(procObject, parse)
    }

    /**
     * What a content stream may leave unbalanced and ISO 32000-1 scopes to it:
     * `q` (8.4.4) and marked content (8.11.3.2). A nested stream, whether a
     * form, a tiling cell or a Type 3 glyph, opens a scope, and closing it undoes
     * whatever the stream left open, so none of it reaches the stream that
     * invoked it (#47, #48, #50, #51). A text object belongs to its stream too (9.4.1), so the clip
     * that text modes 4 to 7 gather waits outside (9.3.6, #1085).
     */
    private class StreamScope(
        val clipSaves: Int, val clipSaveFloor: Int,
        val marked: Int, val markedFloor: Int, val markedOverflow: Int, val hidden: Int,
        val textClip: KitePath.Builder?,
    )

    private fun openScope(): StreamScope {
        val scope = StreamScope(
            clipSaveStack.size, clipSaveFloor,
            markedContentStack.size, markedContentFloor, markedContentOverflow, ocHiddenDepth,
            pendingTextClip,
        )
        pendingTextClip = null
        clipSaveFloor = clipSaveStack.size
        markedContentFloor = markedContentStack.size
        markedContentOverflow = 0
        return scope
    }

    /** Closes [scope], popping the frames of [state] that its unmatched `q`s pushed. */
    private fun closeScope(scope: StreamScope, state: GraphicsStack?) {
        while (clipSaveStack.size > scope.clipSaves) {
            clipSaveStack.removeLast()
            state?.restore()
        }
        clipSaveFloor = scope.clipSaveFloor
        while (markedContentStack.size > scope.marked) markedContentStack.removeLast()
        markedContentFloor = scope.markedFloor
        markedContentOverflow = scope.markedOverflow
        ocHiddenDepth = scope.hidden
        pendingTextClip = scope.textClip
    }

    /* ─── Helpers ────────────────────────────────────────────────────────── */

    private fun num(list: List<PdfObject>, idx: Int): Double = when (val v = list.getOrNull(idx)) {
        is PdfInt -> v.value.toDouble()
        is PdfReal -> v.value
        else -> 0.0
    }

    /**
     * Look up a /ColorSpace name from a Resources entry; fall back to device families. A
     * device family takes the default for it from [dict] (ISO 32000-1, 8.6.5.6).
     */
    private fun namedColorSpace(name: String, dict: Map<String, KiteColorSpace>): KiteColorSpace =
        when (name) {
            "DeviceGray", "G" -> DefaultColorSpaces.substitute(KiteColorSpace.DeviceGray, dict)
            "DeviceRGB", "RGB" -> DefaultColorSpaces.substitute(KiteColorSpace.DeviceRGB, dict)
            "DeviceCMYK", "CMYK" -> DefaultColorSpaces.substitute(KiteColorSpace.DeviceCMYK, dict)
            else -> dict[name] ?: KiteColorSpace.DeviceGray
        }

    /** The device family that the colour operator [operator] (g, rg, k or a stroking form) selects. */
    private fun deviceSpaceOf(operator: String): KiteColorSpace = when (operator) {
        "g", "G" -> KiteColorSpace.DeviceGray
        "rg", "RG" -> KiteColorSpace.DeviceRGB
        else -> KiteColorSpace.DeviceCMYK
    }

    /**
     * The operands of a colour operator in [space], which [GraphicsState.withColorRendering]
     * converts again. A device space converts alike for every intent, so it keeps none.
     */
    private fun components(space: KiteColorSpace, a: List<PdfObject>): DoubleArray? = when (space) {
        // DeviceCMYK keeps its inks, which overprint reads (#201).
        KiteColorSpace.DeviceGray, KiteColorSpace.DeviceRGB -> null
        else -> DoubleArray(a.size) { num(a, it) }
    }

    /**
     * The intent an image converts through: its own `/Intent` when it has one, else the one
     * of the graphics state, as MuPDF chooses (ISO 32000-1, 8.6.5.8 and Table 89).
     */
    private fun imageIntent(dict: PdfDictionary, s: GraphicsState): KiteRenderingIntent =
        (dict["Intent"] as? PdfName)?.let { KiteRenderingIntent.fromPdfName(it.value) } ?: s.renderingIntent

    /** The colour of the operands [a] in [space]. The device families keep their direct forms. */
    private fun deviceColor(space: KiteColorSpace, a: List<PdfObject>): RgbColor = when (space) {
        KiteColorSpace.DeviceGray -> RgbColor.gray(num(a, 0))
        KiteColorSpace.DeviceRGB -> RgbColor(num(a, 0), num(a, 1), num(a, 2))
        else -> space.toRgb(DoubleArray(space.componentCount) { num(a, it) })
    }

    private companion object {
        /** The glyph space of [KiteCanvas.hostGlyphOutline] outlines. */
        const val HOST_UNITS_PER_EM = 1000

        /** Turns the x axis to point down the page: a reading line for a vertical column. */
        val QUARTER_TURN_CLOCKWISE = KiteMatrix(0.0, -1.0, 1.0, 0.0, 0.0, 0.0)

        /** The outline of a blank glyph: it strokes and clips nothing. */
        val EMPTY_OUTLINE: KitePath = KitePath.Builder().build()

        /** Safety cap on tiling-pattern tile count to bound adversarial inputs. */
        // It counts only on a canvas that cannot repeat the pixels of one cell (#1073). Past it a fill
        // paints nothing there. At 20,000 a fine hatch over a Letter page vanished (#769).
        const val MAX_TILES = 250_000L

        /** From this many cells a pattern fill draws one cell and repeats its pixels (#1073). */
        const val FINE_TILES = 2_000

        /** The least side in pixels at which the cell of such a fill draws. */
        const val MIN_CELL_SIDE = 16.0
        /**
         * How deep forms, tiling cells, Type 3 glyphs and soft mask groups may nest in each other.
         * It only protects the stack, since a stream that draws itself is stopped before (#1069).
         * A secondary thread of an Apple platform has 512 KB, the smallest stack KitePDF runs on.
         * A debug build for Kotlin/Native takes 4 KB of it for a form and 11 KB for a soft mask group,
         * measured by `NestedFormsStackTest`.
         */
        const val MAX_FORM_DEPTH = 28

        /** How many exactly composited groups may paint inside each other: 16 or more renders of the innermost. Past it a group paints as a layer. */
        const val MAX_EXACT_GROUPS = 4

        /** How many fills of [renderFineTiling] may draw inside each other. */
        const val MAX_FINE_TILINGS = 2

        /** The markup annotations that [synthesizeAppearance] draws from their own geometry. */
        val SHAPE_ANNOTATIONS = setOf(
            Subtype.Highlight, Subtype.Underline, Subtype.StrikeOut, Subtype.Squiggly, Subtype.Square,
            Subtype.Circle, Subtype.Line, Subtype.Polygon, Subtype.PolyLine, Subtype.Ink,
        )

        /** The blend modes in which white paper leaves the source colour as nothing under it does (ISO 32000-1, 11.3.5). */
        val PAPER_NEUTRAL_MODES = setOf("Normal", "Compatible", "Multiply", "Darken")

        /** The most objects that a [BlendScan] looks into. */
        const val MAX_BLEND_SCAN = 10_000

        /** Stands for the resources of the page among object numbers. */
        const val PAGE_RESOURCES = -1L

        /**
         * The pixels a knockout group composited from rasters may render, three renders of its
         * box for each object: about a second on AWT, or 33 objects over a box of a million
         * pixels. Past it the group paints as a layer.
         */
        const val KNOCKOUT_PIXEL_BUDGET = 100_000_000L

        /** How much of the pixels of a box a raster step must have to count as sharp; a little less than 1 for rounding. */
        const val FULL_RESOLUTION = 0.98

        /** How many times larger [m] makes an area. */
        fun areaScale(m: KiteMatrix): Double = kotlin.math.abs(m.a * m.d - m.b * m.c)

        /** The operators that paint an elementary object (ISO 32000-1, 11.4.6). */
        val PAINTING_OPERATORS = setOf("S", "s", "f", "F", "f*", "B", "B*", "b", "b*", "Tj", "'", "\"", "TJ", "Do", "sh", "BI")

        /** The names of the device colour spaces an inline image can give, abbreviations included. */
        private val DEVICE_SPACE_NAMES = setOf("DeviceGray", "G", "DeviceRGB", "RGB", "DeviceCMYK", "CMYK")
        private val DEVICE_SPACES = setOf(KiteColorSpace.DeviceGray, KiteColorSpace.DeviceRGB, KiteColorSpace.DeviceCMYK)

        /** Clips a page may have active at once. A real page stays far below it (#335). */
        const val MAX_CLIP_DEPTH = 1024

        /** Marked-content nesting stored per page, the same bound as the graphics state (#166). */
        const val MAX_MARKED_CONTENT_DEPTH = 4096

        /** A marked-content section without an id. */
        private const val NO_MCID = -1

        /** An `/Artifact` section, whose content is no part of the structure (ISO 32000-1, 14.8.2.2). */
        private const val ARTIFACT = -2

        /** A soft mask box that bounds nothing, for a group whose /BBox cannot be read (#255). */
        private val UNBOUNDED_MASK_BOX = io.github.yuroyami.kitepdf.core.KiteRectangle(-1.0e7, -1.0e7, 1.0e7, 1.0e7)

        /** Nesting of an OCMD visibility expression before it counts as visible (#55). */
        const val MAX_VISIBILITY_DEPTH = 32

        /** Colour operators ignored inside a d1 (uncolored) Type3 glyph. */
        val TYPE3_COLOR_OPS = setOf("g", "G", "rg", "RG", "k", "K", "cs", "CS", "sc", "SC", "scn", "SCN")
        /**
         * Per-page dispatched-operation budget, counting tiling-pattern and
         * form-XObject replays. A crafted stream can stay under [MAX_TILES]
         * and [MAX_FORM_DEPTH] yet still multiply a few million parsed ops
         * into an effectively unbounded amount of work; this bounds the total.
         */
        const val MAX_DISPATCHED_OPS = 20_000_000L
    }
}

/**
 * Where one glyph's outline lands in user space: the pen position plus the
 * glyph's own offset in font units, the way every canvas places a filled
 * glyph (#141).
 */
internal fun glyphToUser(textToUser: KiteMatrix, penX: Double, glyph: TextGlyph, unitScale: Double): KiteMatrix =
    textToUser
        .concat(KiteMatrix.translation(penX + glyph.xOffset * unitScale, glyph.yOffset * unitScale))
        .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))

/**
 * What a form draw at [depth], 1 for a form of the page, takes from the budget of operations of a page, in the
 * renderer and in text extraction: its state, its clip and its resources cost far more than an operator. A plot
 * in a figure of an imported page stamps its markers some levels deep, so the cost is flat down to
 * [FLAT_COST_DEPTH], and a page has room for two million of them. It grows below that, so forms that each draw
 * the next twice, 20 deep, end after some 10,000 draws and not a million (#1069).
 */
internal fun formDrawCost(depth: Int): Long {
    val below = maxOf(1, depth - FLAT_COST_DEPTH + 1).toLong()
    return 8 * below * below
}

private const val FLAT_COST_DEPTH = 6
