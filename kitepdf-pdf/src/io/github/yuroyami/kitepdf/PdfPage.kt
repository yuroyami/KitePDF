package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteRectangle

import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteStructuredText

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.render.AppearancePlacement
import io.github.yuroyami.kitepdf.render.PageRenderer
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.text.TextExtractor

/**
 * A single PDF page. Obtained from [PdfDocument.pages]; not constructed directly.
 *
 * ```
 * val page = doc.pages[0]
 * println("${page.width} x ${page.height} pt, rotation ${page.rotation}°")
 * println(page.extractText())
 * for (link in page.annotations) { /* … */ }
 *
 * // Paint into any backend implementing KiteCanvas (see :kitepdf-compose-viewer etc.):
 * page.renderTo(canvas, deviceCtm = page.displayToDeviceBase())
 * ```
 */
public class PdfPage internal constructor(
    private val document: PdfDocument,
    private val node: PdfDictionary,
    private val inherited: PageInheritable,
    /** Zero-based position in the document's flat page list. */
    public val index: Int,
    /**
     * The page's own indirect reference (its entry in the parent's `/Kids`).
     * `null` only for the unusual case of a kid inlined directly in `/Kids`.
     * The writer needs this to target the page object for edits. A blank page
     * that stands for a kid that is no dictionary keeps the kid's reference,
     * so it can be removed, though it names no page dictionary (#585).
     */
    @property:KiteRawApi public val reference: PdfReference? = null,
    /**
     * False when a read of the source failed while the page was built, so [node] can lack what the
     * file has. Its content then stays out of the document's cache, which a page built later reads
     * under the same object number (#1053).
     */
    private val whole: Boolean = true,
) : KitePage {

    /** The raw page dictionary. The writer uses it to rebuild the page on edit. */
    internal val dictionary: PdfDictionary get() = node

    /**
     * Display label from `/PageLabels` (e.g. "iii", "A-1", "12"). Falls back
     * to the one-based index as a string when the document doesn't define
     * its own labels.
     */
    public val label: String
        get() = document.pageLabels.labelOf(index) ?: (index + 1).toString()

    /**
     * Tolerant box reader: resolves the named array through the document
     * resolver (so an INDIRECT /MediaBox etc. is honoured), then resolves each
     * of the four coordinate entries through the resolver to a number. A
     * missing or non-numeric coordinate defaults to 0.0 rather than throwing.
     * A single garbage entry must not break a whole page (lenient-salvage).
     */
    private fun readBox(key: String): KiteRectangle? = boxOf(missingAsNull { node.getArray(key, document) })

    /** [readBox] for an array already in hand, such as one the page inherits from the page tree. */
    private fun boxOf(arr: PdfArray?): KiteRectangle? {
        if (arr == null || arr.size < 4) return null
        fun coord(i: Int): Double {
            val raw = arr[i]
            val v = if (raw is PdfReference) document.resolve(raw) else raw
            return when (v) {
                is PdfReal -> v.value
                is PdfInt -> v.value.toDouble()
                else -> 0.0
            }
        }
        // Page boxes are rectangle arrays too, so the same §7.9.5 any-order rule applies. A
        // reversed /MediaBox would otherwise give the page a negative width and height.
        return KiteRectangle(coord(0), coord(1), coord(2), coord(3)).normalized()
    }

    /**
     * Page box in PDF user-space units (1/72 inch). [left, bottom, right, top].
     *
     * ISO 32000-1, 7.7.3.3 makes `/MediaBox` required and inheritable. A damaged page with no
     * usable box, whether missing, shorter than four numbers or empty, gets a US Letter box of
     * 612 x 792 with a warning, as MuPDF does, so the page still shows (#330).
     */
    public val mediaBox: KiteRectangle by document.lazily {
        val box = readBox("MediaBox") ?: boxOf(inherited.mediaBox)
        if (box != null && box.right > box.left && box.top > box.bottom) return@lazily box
        kiteWarn { "page ${index + 1}: no usable /MediaBox, so it is shown as US Letter" }
        KiteRectangle(0.0, 0.0, 612.0, 792.0)
    }

    public val cropBox: KiteRectangle by document.lazily {
        readBox("CropBox") ?: boxOf(inherited.cropBox) ?: mediaBox
    }

    /**
     * Region the page is to be clipped to for production-style output
     * (printing with bleed). Defaults to [cropBox] when `/BleedBox` is
     * absent. ISO 32000-1 §14.11.2.
     */
    public val bleedBox: KiteRectangle by document.lazily {
        readBox("BleedBox") ?: cropBox
    }

    /** Intended dimensions of the finished page after trimming. Defaults to [cropBox]. */
    public val trimBox: KiteRectangle by document.lazily {
        readBox("TrimBox") ?: cropBox
    }

    /** Extent of meaningful content (excluding margins, crop marks). Defaults to [cropBox]. */
    public val artBox: KiteRectangle by document.lazily {
        readBox("ArtBox") ?: cropBox
    }

    public val rotation: Int
        get() = (missingAsNull { node["Rotate"]?.resolve(document) }?.asLongOrNull() ?: inherited.rotate ?: 0).toInt()

    /**
     * [rotation] normalised into `{0, 90, 180, 270}`: reduced modulo 360 into
     * `[0, 360)` then snapped to the nearest right angle (defensive: in
     * practice the value is already a multiple of 90).
     */
    public val rotationNormalized: Int
        get() {
            val r = ((rotation % 360) + 360) % 360
            return (((r + 45) / 90) * 90) % 360
        }

    @KiteRawApi
    public val resources: PdfDictionary?
        get() = missingAsNull { node.getDict("Resources", document) } ?: inherited.resources

    /**
     * Multiplier for user-space units on this page (PDF 1.6+, §14.8.1). Default
     * 1.0: each unit is 1/72 inch. A `/UserUnit` of 2.0 means each unit is
     * 2/72 inch, doubling the effective page size for the same coordinate
     * stream. Useful for very large pages (architectural drawings, posters).
     * A value that is not a positive number counts as 1.0.
     */
    public val userUnit: Double get() = when (val unit = node.resolved("UserUnit", document)) {
        is PdfInt -> unit.value.toDouble()
        is PdfReal -> unit.value
        else -> 1.0
    }.takeIf { it.isFinite() && it > 0.0 } ?: 1.0

    /**
     * [mediaBox] width, in units of the page ([userUnit]). This is the sheet, NOT what a
     * viewer shows: it ignores `/CropBox` and `/Rotate`. For the on-screen size use
     * [displayWidth].
     */
    public val width: Double get() = mediaBox.right - mediaBox.left

    /** [mediaBox] height, in units of the page. See [width] for why this is not [displayHeight]. */
    public val height: Double get() = mediaBox.top - mediaBox.bottom

    /**
     * The region to display: [cropBox] clamped to [mediaBox] bounds (their
     * intersection). Falls back to [mediaBox] when the intersection is empty or
     * degenerate (zero/negative width or height).
     */
    public val displayBox: KiteRectangle by document.lazily {
        val m = mediaBox
        val c = cropBox
        val left = maxOf(m.left, c.left)
        val bottom = maxOf(m.bottom, c.bottom)
        val right = minOf(m.right, c.right)
        val top = minOf(m.top, c.top)
        if (right > left && top > bottom) KiteRectangle(left, bottom, right, top) else m
    }

    /** Width of [displayBox] in units of the page, after applying [rotationNormalized] (dimensions swap at 90/270). */
    public val rotatedWidth: Double
        get() = if (rotationNormalized == 90 || rotationNormalized == 270) displayBox.height else displayBox.width

    /** Height of [displayBox] in units of the page, after applying [rotationNormalized] (dimensions swap at 90/270). */
    public val rotatedHeight: Double
        get() = if (rotationNormalized == 90 || rotationNormalized == 270) displayBox.width else displayBox.height

    /** The on-screen width in points: [rotatedWidth] times [userUnit] (ISO 32000-1, 7.7.3.3, Table 30; #1166). */
    override val displayWidth: Double get() = rotatedWidth * userUnit

    /** The on-screen height in points: [rotatedHeight] times [userUnit]. */
    override val displayHeight: Double get() = rotatedHeight * userUnit

    /** [pageToDeviceBase] in points: it maps the page onto `[0, displayWidth] x [0, displayHeight]`. */
    override fun displayToDeviceBase(): KiteMatrix {
        val unit = userUnit
        return if (unit == 1.0) pageToDeviceBase() else KiteMatrix.scaling(unit, unit).concat(pageToDeviceBase())
    }

    /**
     * [rect] in the user space of this page, which [PdfEditor][io.github.yuroyami.kitepdf.writer.PdfEditor] and an
     * annotation count in, for one in display space, which a search hit and a selection count in. The two
     * differ on every page, as display space has its origin at the top left and y growing down, and
     * `/Rotate`, `/CropBox` and `/UserUnit` play a part too. [pageToDisplay] is the way back.
     */
    public fun displayToPage(rect: KiteRectangle): KiteRectangle = mapped(rect, displayToDeviceBase().invert() ?: KiteMatrix.IDENTITY)

    /**
     * [rect] in display space, with the smaller y in [KiteRectangle.bottom] as a search hit has it, for one in the
     * user space of this page. [displayToPage] is the way back.
     */
    public fun pageToDisplay(rect: KiteRectangle): KiteRectangle = mapped(rect, displayToDeviceBase())

    /** The box around [rect] through [matrix]. A page turns by quarters only, so two corners give it. */
    private fun mapped(rect: KiteRectangle, matrix: KiteMatrix): KiteRectangle {
        val (x0, y0) = matrix.transformPoint(rect.left, rect.bottom)
        val (x1, y1) = matrix.transformPoint(rect.right, rect.top)
        return KiteRectangle(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
    }

    /**
     * The unscaled user-space -> device base transform, with the device origin
     * at the top-left and y growing downward. The resulting device box is
     * `[0, rotatedWidth] x [0, rotatedHeight]`, in units of the page. Compose
     * additional scaling on top of this to fit a target surface. A viewer takes
     * [displayToDeviceBase], which counts in points.
     *
     * Verified against pdf.js viewport math for [KiteMatrix]`(a, b, c, d, e, f)`.
     */
    public fun pageToDeviceBase(): KiteMatrix {
        val b = displayBox
        val x0 = b.left
        val y0 = b.bottom
        val x1 = b.right
        val y1 = b.top
        return when (rotationNormalized) {
            90 -> KiteMatrix(0.0, 1.0, 1.0, 0.0, -y0, -x0)
            180 -> KiteMatrix(-1.0, 0.0, 0.0, 1.0, x1, -y0)
            270 -> KiteMatrix(0.0, -1.0, -1.0, 0.0, y1, x1)
            else -> KiteMatrix(1.0, 0.0, 0.0, -1.0, -x0, y1)
        }
    }

    /**
     * Decoded content-stream bytes (FlateDecode etc. applied). May be empty.
     * If /Contents is an array, the chunks are concatenated with a separating
     * newline (per ISO 32000-1 §7.8.2: "The effect is as if all of the streams
     * in the array were concatenated"). A `/Contents` that is null or of a type no
     * content can have is an empty page, which still draws its annotations (#583).
     */
    public val contentBytes: ByteArray
        get() = contentCache ?: kept({ contentCache = it }) {
            PageContents.concatenated(node["Contents"]) { document.resolve(it) }
                ?: ByteArray(0).also { kiteWarn { "page $index: /Contents is not a stream or an array" } }
        }

    /** What [read] gives, handed to [keep] unless a read of the source failed meanwhile, so that the next call reads again (#1053). */
    private inline fun <T> kept(keep: (T) -> Unit, read: () -> T): T {
        val since = document.failedReads
        val value = read()
        if (document.failedReads == since) {
            keep(value)
            document.pageCachesFilled(this)
        }
        return value
    }

    /**
     * What this page keeps once it is read: its decoded content and its text. The document keeps
     * them for the pages used last only, and [PdfDocument.dropPageCaches] frees them all, so a
     * search through a long document does not keep each page's text for the life of the document
     * (#819).
     */
    @kotlin.concurrent.Volatile
    private var contentCache: ByteArray? = null

    @kotlin.concurrent.Volatile
    private var readingCache: Pair<Int, List<io.github.yuroyami.kitepdf.core.KiteReadingItem>>? = null

    /** About how many bytes the caches of this page take. */
    internal fun cachedBytes(): Long =
        (contentCache?.size ?: 0) + ((textCache?.second?.weight ?: 0L) + (readingCache?.second?.sumOf { it.text.length.toLong() } ?: 0L) * 2)

    /** Drops [contentBytes], the structured text and the reading order; each is read again when next asked. */
    internal fun dropCaches() {
        contentCache = null
        textCache = null
        readingCache = null
    }

    /**
     * Hands each operation of the page's content to [action], in order. Operations the
     * document has cached replay from the cache. A content stream longer than
     * [PdfDocument.streamedContentBytes] is parsed as it is drawn, one operation at a time, and never
     * becomes a list: its list would take about 16 bytes for each byte of content and could not
     * fit the cache anyway, so a 4 MB plot needed 220 MB and was parsed again at every render
     * (#978). A shorter one goes through [operations] and its cache. The walk stops when
     * [action] returns false.
     */
    internal fun forEachOperation(
        colorSpaces: Map<String, io.github.yuroyami.kitepdf.core.render.KiteColorSpace>,
        action: (io.github.yuroyami.kitepdf.content.Operation) -> Boolean,
    ) {
        val number = reference?.objectNumber?.takeIf { whole }
        val cached = number?.let { document.cachedOperations(it) }
            ?: if (contentBytes.size > document.streamedContentBytes) {
                return io.github.yuroyami.kitepdf.content.ContentStreamParser.forEachOperation(contentBytes, colorSpaces, action)
            } else operations(colorSpaces)
        for (op in cached) if (!action(op)) return
    }

    /**
     * The parsed operations of this page's content, through the document's cache (#118).
     * [colorSpaces] names the colour spaces an inline image may use, so every reader
     * splits the content at the same bytes (#266).
     */
    internal fun operations(colorSpaces: Map<String, io.github.yuroyami.kitepdf.core.render.KiteColorSpace>): List<io.github.yuroyami.kitepdf.content.Operation> {
        val parse = { io.github.yuroyami.kitepdf.content.ContentStreamParser.parse(contentBytes, colorSpaces) }
        val number = reference?.objectNumber?.takeIf { whole } ?: return parse()
        return document.operations(number, parse)
    }

    /**
     * The page's text as one string, in the order of its content stream. Text inside form
     * XObjects counts, and `/ActualText` replaces the text it marks. Use [structuredText] for
     * positions and reading order.
     *
     * A label that the page draws twice in one place reads once. A fake bold fills a label and
     * then strokes it, or fills it again a fraction of a point aside, and a halo strokes it under
     * its fill, each pass a string of its own (ISO 32000-1, 9.4.3). A string drops out when an
     * earlier string drew the same text at the same size and in the same direction, with both of
     * its ends less than a tenth of an em away, as the renderer places them (9.4.4, #644).
     */
    override fun extractText(): String = scoped { TextExtractor.extract(this) }

    /** Runs [block] with its warnings going to the document's listener, with this page (#899). */
    private inline fun <T> scoped(block: () -> T): T =
        io.github.yuroyami.kitepdf.core.KiteWarningScope.with(document.warnings, document, index, block)

    /**
     * Structured text: spans clustered into lines, lines clustered into
     * blocks. Use this when you need geometry (selection rectangles,
     * search highlights) alongside the text. For a plain string, prefer
     * [extractText].
     *
     * Text in every render mode counts, invisible and outlined text too (ISO 32000-1,
     * 9.3.6, #274). So a label that the page draws twice in one place, as a fake bold
     * that fills and then strokes it does, would read twice. A glyph drawn again
     * within a tenth of an em of the same glyph, at the same size and in the same
     * direction, drops out instead, and the label reads once (#642, #643).
     */
    public val structuredText: io.github.yuroyami.kitepdf.text.PdfStructuredText
        get() = textFor(document.layersVersion).first

    /** The structured text and its display-space form, for one layer state of the document (#938). */
    @kotlin.concurrent.Volatile
    private var textCache: Triple<Int, io.github.yuroyami.kitepdf.text.PdfStructuredText, Lazy<KiteStructuredText>>? = null

    private fun textFor(version: Int): Pair<io.github.yuroyami.kitepdf.text.PdfStructuredText, Lazy<KiteStructuredText>> {
        textCache?.let { (v, st, kite) -> if (v == version) return st to kite }
        return kept({ (st, kite) -> textCache = Triple(version, st, kite) }) {
            val st = scoped { io.github.yuroyami.kitepdf.text.StructuredTextExtractor.extract(this) }
            st to document.lazily { io.github.yuroyami.kitepdf.text.KiteTextAdapter.toKite(st, displayToDeviceBase()) }
        }
    }

    /**
     * Format-neutral structured text in DISPLAY space (y-down, rotation
     * folded in): [structuredText] pushed through [displayToDeviceBase] by the
     * Display-space adapter. Built once and memoized; powers the shared search /
     * selection / copy path a viewer uses for every format.
     */
    private val kiteTextContent: KiteStructuredText
        get() = textFor(document.layersVersion).second.value

    override fun textContent(): KiteStructuredText = kiteTextContent

    /**
     * This page's content in the order a screen reader says it (#208). A tagged page follows its
     * structure tree: one item per paragraph, heading, list item, table cell, caption or figure,
     * with the role its structure type gives, and artifacts such as running heads left out. A
     * page without tagged content gives its text blocks in layout order.
     */
    override fun readingOrder(): List<io.github.yuroyami.kitepdf.core.KiteReadingItem> = readingItems

    private val readingItems: List<io.github.yuroyami.kitepdf.core.KiteReadingItem>
        get() {
            // One layer state's items, as the text cache keeps one state's text (#1060).
            val version = document.layersVersion
            readingCache?.let { (v, items) -> if (v == version) return items }
            return kept({ readingCache = version to it }) { io.github.yuroyami.kitepdf.text.PdfReadingOrder.of(this, document) }
        }

    /** Internal accessor used by the structured-text extractor to reach the document resolver. */
    internal val internalDocument: PdfDocument get() = document

    /**
     * The action the page's `/AA /O` entry names, run when the page opens
     * (ISO 32000-1 §12.6.3, Table 195). Null when the page defines none.
     *
     * A viewer runs it when the page becomes the current one. Documents that put
     * a whole program in a page use this trigger to start it.
     */
    public val openAction: PdfAction? by document.lazily {
        PdfAction.parse(node.getDict("AA", document)?.getDict("O", document), document)
    }

    /**
     * The action the page's `/AA /C` entry names, run when the page closes
     * (ISO 32000-1 §12.6.3, Table 195). Null when the page defines none.
     */
    public val closeAction: PdfAction? by document.lazily {
        PdfAction.parse(node.getDict("AA", document)?.getDict("C", document), document)
    }

    /**
     * The form field whose widget covers the point, in page space, or null when none does.
     *
     * A viewer uses it to decide what a tap hit: a push button to press, a check box to toggle,
     * a text field to put the caret in. The topmost widget wins, as it does for links. See
     * [widgetAt] for the widget itself.
     */
    public fun formFieldAt(x: Double, y: Double): PdfFormField? = widgetAt(x, y)?.field

    /**
     * The form widget under a point in page space, with its field, or null when none is there.
     *
     * The topmost widget wins, as it does for links. It is matched by its object reference, not
     * by its rectangle, so a tap acts on the widget under the finger: a form that repeats a
     * layout on every page edits the field of this page, and each button of a radio group is its
     * own (#359). With a [formState], a widget that a script hid lets the tap through to what
     * lies below it, and one that a script showed again takes it (#360).
     *
     * The widget's area is its [annotationArea], and the `rect` of the widget returned is that area.
     */
    public fun widgetAt(x: Double, y: Double, formState: PdfFormState? = null): PdfWidgetHit? {
        val owners = document.widgetOwners
        for ((reference, annotation) in annotationEntries.asReversed()) {
            if (annotation.subtype != PdfAnnotation.Subtype.Widget) continue
            val (field, index) = reference?.let { owners[it] } ?: continue
            val hidden = formState?.hiddenOverride(field.fullyQualifiedName, index) ?: annotation.isHidden
            if (hidden) continue
            val rect = annotationArea(annotation)
            if (x < rect.left || x > rect.right || y < rect.bottom || y > rect.top) continue
            return PdfWidgetHit(field, field.widgets[index].at(rect), index)
        }
        return null
    }

    /**
     * The widgets of this page that show, in `/Annots` order, each with its field, as [widgetAt]
     * finds them: with a [formState], a widget that a script hid is left out and one that it
     * showed again is in (#360). One pass over the annotations, where a [widgetAt] for each
     * widget walks them once per widget (#666).
     */
    public fun visibleWidgets(formState: PdfFormState? = null): List<PdfWidgetHit> {
        val owners = document.widgetOwners
        val out = ArrayList<PdfWidgetHit>()
        for ((reference, annotation) in annotationEntries) {
            if (annotation.subtype != PdfAnnotation.Subtype.Widget) continue
            val (field, index) = reference?.let { owners[it] } ?: continue
            val hidden = formState?.hiddenOverride(field.fullyQualifiedName, index) ?: annotation.isHidden
            if (!hidden) out += PdfWidgetHit(field, field.widgets[index].at(annotationArea(annotation)), index)
        }
        return out
    }

    /**
     * The area that [annotation], one of [annotations], covers on this page, in page space. It is
     * the annotation's `rect`, unless its appearance keeps its own size ([PdfAnnotation.isNoZoom])
     * or stays upright on a page with a `/Rotate` ([PdfAnnotation.isNoRotate]). A viewer hits and
     * marks the annotation here, where it draws (ISO 32000-1, 12.5.3, Table 165).
     */
    public fun annotationArea(annotation: PdfAnnotation): KiteRectangle =
        AppearancePlacement.area(annotation, rotationNormalized, document)

    /**
     * Where the letters of [text] are in the widget [hit], a text field that a reader edits, for a
     * viewer that draws a caret and a selection in it and moves the insertion point to a tap. The
     * page shows [text] in the look it gives a value that a reader types, with the colour that
     * [formState] holds. Null for a field that is not a text field, and for a widget that
     * [formState] or its own flags hide.
     *
     * ```kotlin
     * val layout = page.fieldText(hit, "value", state)
     * val caret = layout?.caretAt(layout.offsetAt(x, y))
     * ```
     */
    public fun fieldText(hit: PdfWidgetHit, text: String, formState: PdfFormState? = null): PdfFieldText? {
        val field = hit.field
        val reference = hit.widget.reference
        if (field.type != PdfFormField.FieldType.Text || reference == null) return null
        val annotation = annotationEntries.firstOrNull { it.first == reference }?.second ?: return null
        if (formState?.hiddenOverride(field.fullyQualifiedName, hit.widgetIndex) ?: annotation.isHidden) return null
        return PdfFieldText.of(this, formState, annotation, field, text)
    }

    /**
     * The indirect references of this page's annotations, in the order `/Annots` lists them.
     * A caller that has an annotation's reference, such as a form field's widget, uses this to
     * find which page holds it, without building every annotation.
     */
    @property:KiteRawApi
    public val annotationReferences: List<PdfReference> by document.lazily {
        node.getArray("Annots", document)?.filterIsInstance<PdfReference>() ?: emptyList()
    }

    /**
     * Annotations attached to this page (links, highlights, etc.). Parsed from
     * the page's `/Annots` array; empty when the page has none.
     */
    public val annotations: List<PdfAnnotation> by document.lazily { annotationEntries.map { it.second } }

    /**
     * The links of this page that lead to an address or to a page of this document, as every format
     * gives them. A link of a PDF can also run a script, turn the page or open another file, and then
     * it is in [annotations] alone, with its [PdfAction].
     */
    override val hyperlinks: List<KiteLink> get() = linksIn(document)

    /** The page's annotations in `/Annots` order, each with the reference that reaches it, or null for an inline one. */
    internal val annotationEntries: List<Pair<PdfReference?, PdfAnnotation>> by document.lazily {
        val arr = node.getArray("Annots", document) ?: return@lazily emptyList()
        arr.mapNotNull { item ->
            val dict = when (item) {
                is PdfDictionary -> item
                is PdfReference -> document.resolve(item) as? PdfDictionary
                else -> null
            } ?: return@mapNotNull null
            try {
                (item as? PdfReference) to PdfAnnotation.parse(dict, document)
            } catch (failure: Exception) {
                // One broken annotation is skipped. The others still draw and still take taps (#334).
                io.github.yuroyami.kitepdf.core.kiteWarn { "annotation: one cannot be read and is skipped: ${failure.message}" }
                null
            }
        }
    }

    /**
     * The images that the page draws, in the order of its content: those inside form XObjects and
     * inline images count, and an image that is drawn twice is there twice, with the same
     * [PdfPageImage.reference]. An image on a layer that is off is not there, and neither is one that
     * only an annotation, a pattern or a glyph draws. No image is decoded for the list (#1241).
     *
     * ```kotlin
     * val scan = page.images().maxByOrNull { it.width.toLong() * it.height }
     * val jpeg = scan?.encoded()?.takeIf { it.format == PdfPageImage.Format.Jpeg }?.bytes
     * ```
     */
    public fun images(): List<PdfPageImage> = io.github.yuroyami.kitepdf.render.PageImages(document, this).find()

    /**
     * Render this page into a [KiteCanvas] (typically the Compose binding's
     * `ComposeCanvas`). [deviceCtm] is applied on top of user-space. Pass
     * [displayToDeviceBase] for a 1pt = 1pt rendering, or that matrix with a
     * scale in front to fit a UI surface. The y axis of a PDF runs up, so the
     * identity matrix draws the page mirrored.
     */
    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {
        PageRenderer(canvas, document).render(this, deviceCtm)
    }

    /** [renderTo] that stops between operators once [cancellation] reads true (#188). */
    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation) {
        PageRenderer(canvas, document, null, cancellation).render(this, deviceCtm)
    }

    /**
     * [renderTo] with the form state, the annotation filter and a [cancellation] that stops
     * the render between operators once it reads true. The page returns with the canvas
     * closed and what it painted so far (#188).
     */
    public fun renderTo(
        canvas: KiteCanvas,
        deviceCtm: KiteMatrix,
        formState: PdfFormState?,
        cancellation: KiteCancellation,
        annotations: (PdfAnnotation) -> Boolean = { true },
    ) {
        PageRenderer(canvas, document, formState, cancellation).render(this, deviceCtm, annotations)
    }

    /**
     * [renderTo], drawing only the annotations [annotations] accepts. `{ false }`
     * renders the page content alone: for printing or exporting without markup,
     * a clean thumbnail, or an editor that redraws its annotation layer on its own.
     *
     * ```kotlin
     * page.renderTo(canvas, ctm) { false }                                          // no annotations
     * page.renderTo(canvas, ctm) { it.subtype != PdfAnnotation.Subtype.Highlight }  // hide highlights
     * ```
     */
    public fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, annotations: (PdfAnnotation) -> Boolean) {
        PageRenderer(canvas, document).render(this, deviceCtm, annotations)
    }

    /**
     * Paints the page as it prints, not as it shows (#951): an annotation draws when its Print flag
     * is set and its Hidden flag is not, whatever its NoView flag (ISO 32000-1, 12.5.3), and each
     * layer takes its print state (8.11.4.4), unless the host set [PdfDocument.layers]. The form
     * draws from [formState] as it does on screen. A print path calls this in place of [renderTo].
     */
    public fun renderForPrint(canvas: KiteCanvas, deviceCtm: KiteMatrix, formState: PdfFormState? = null) {
        PageRenderer(canvas, document, formState).also { it.forPrint = true }.render(this, deviceCtm) { true }
    }

    /**
     * [renderForPrint] that stops between operators once [cancellation] reads true, as [renderTo]
     * does, and draws only the annotations [annotations] accepts out of those that print (#1082).
     * These are the choices of a print dialog:
     *
     * ```kotlin
     * page.renderForPrint(canvas, ctm, state, job) { it.subtype == PdfAnnotation.Subtype.Widget }  // the document and its form
     * page.renderForPrint(canvas, ctm, state, job)                                                  // with the markup too
     * ```
     */
    public fun renderForPrint(
        canvas: KiteCanvas,
        deviceCtm: KiteMatrix,
        formState: PdfFormState?,
        cancellation: KiteCancellation,
        annotations: (PdfAnnotation) -> Boolean = { true },
    ) {
        PageRenderer(canvas, document, formState, cancellation).also { it.forPrint = true }.render(this, deviceCtm, annotations)
    }

    /**
     * [renderTo] with the form being filled: a widget whose field has a value in [formState] is
     * drawn from that value, and a field the state hides is not drawn. Pass null to render the
     * file as it arrived.
     *
     * ```kotlin
     * val state = PdfFormState(doc)
     * state.setValue("name", "Ada")
     * page.renderTo(canvas, ctm, state)   // the box shows Ada, whatever the file stores
     * ```
     */
    public fun renderTo(
        canvas: KiteCanvas,
        deviceCtm: KiteMatrix,
        formState: PdfFormState?,
        annotations: (PdfAnnotation) -> Boolean = { true },
    ) {
        PageRenderer(canvas, document, formState).render(this, deviceCtm, annotations)
    }

    /**
     * Draws only the annotations [annotations] accepts, with none of the page's own content.
     *
     * A viewer that keeps the drawn page and paints the form on top of it uses this: the page is
     * rasterized once without its widgets, and a field a script changes is redrawn on its own.
     *
     * ```kotlin
     * page.renderTo(canvas, ctm) { it.subtype != PdfAnnotation.Subtype.Widget }  // the page
     * page.renderAnnotationsTo(overlay, ctm, state) { it.subtype == PdfAnnotation.Subtype.Widget }
     * ```
     */
    public fun renderAnnotationsTo(
        canvas: KiteCanvas,
        deviceCtm: KiteMatrix,
        formState: PdfFormState? = null,
        annotations: (PdfAnnotation) -> Boolean = { true },
    ) {
        PageRenderer(canvas, document, formState).renderAnnotations(this, deviceCtm, annotations)
    }

    /**
     * [renderAnnotationsTo] as [renderForPrint] draws them: the annotations that print, in the print
     * state of their layers, for an app that prints the page and its annotations on separate layers (#1082).
     */
    public fun renderAnnotationsForPrint(
        canvas: KiteCanvas,
        deviceCtm: KiteMatrix,
        formState: PdfFormState? = null,
        annotations: (PdfAnnotation) -> Boolean = { true },
    ) {
        PageRenderer(canvas, document, formState).also { it.forPrint = true }.renderAnnotations(this, deviceCtm, annotations)
    }
}

/** A form widget found under a point, with the field it shows. See [PdfPage.widgetAt]. */
public class PdfWidgetHit internal constructor(
    /** The field the widget belongs to. */
    public val field: PdfFormField,
    /** The widget under the point: one button of a radio group, not its first. */
    public val widget: PdfFormField.Widget,
    /** Where [widget] is in [PdfFormField.widgets], which a script handler takes to run that widget's scripts. */
    public val widgetIndex: Int,
)
