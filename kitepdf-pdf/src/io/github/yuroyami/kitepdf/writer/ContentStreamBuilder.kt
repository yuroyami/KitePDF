package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.render.KiteCanvas

/**
 * Builds a page content stream (ISO 32000-1 §8–§9) from typed drawing
 * operations, emitting the raw operator bytes. Each PDF operator takes its
 * operands first, then the operator keyword: `r g b rg`, `x y m`, `(str) Tj`.
 *
 * Coordinates are in the default user space (origin bottom-left, points).
 * Numbers are formatted without scientific notation (via [PdfObjectWriter]);
 * names and strings are escaped the same way the serializer escapes them.
 *
 * Fonts and images are referenced through [fontResolver] / [imageResolver],
 * which map a [StandardFont] / [PdfImage] to the resource name the owning
 * [PdfBuilder] will register in `/Resources`.
 */
public class ContentStreamBuilder internal constructor(
    private val fontResolver: (StandardFont) -> String,
    private val imageResolver: (PdfImage) -> String = {
        throw UnsupportedOperationException(
            "drawImage() is only available via PdfBuilder.page { } and PdfEditor.stampPage { }; this context doesn't register image resources.",
        )
    },
    private val embeddedResolver: (EmbeddedFont) -> EmbeddedBinding = {
        throw UnsupportedOperationException(
            "Embedded fonts are only available via PdfBuilder.page { } and PdfEditor.stampPage { }; this context doesn't register font resources.",
        )
    },
    private val alphaResolver: (Double, Double) -> String = { _, _ ->
        throw UnsupportedOperationException(
            "setAlpha() is only available via PdfBuilder.page { } and PdfEditor.stampPage { }; this context doesn't register graphics states.",
        )
    },
    private val drawings: DrawingResolver = DrawingResolver.None,
) {
    private var out = ByteArrayBuilder(128)

    // When the current font is an embedded one, show strings are encoded as
    // Identity-H 2-byte glyph codes instead of single-byte text. Null = a
    // standard-14 font is selected (the default single-byte path).
    private var currentEmbedded: EmbeddedBinding? = null

    /** The standard font that the last `Tf` set, whose encoding [showText] writes for. */
    private var currentStandard = StandardFont.Helvetica

    /** The size of the font that the last `Tf` set, which [showGlyphs] scales a text rise by. */
    private var currentSize = 0.0

    /**
     * The resource names that this content uses, for its page to hold those alone (ISO 32000-1,
     * 7.8.3; #1090). The names in [raw] content count too, since it may use a font or an image that
     * other drawing registered.
     */
    internal val resourceNames = HashSet<String>()

    private fun resource(name: String) { resourceNames += name; name(name) }

    /** What [annotate] and [link] put on the page, for its owner to write. */
    internal val annotations = ArrayList<Pair<PdfNewAnnotation, PdfAnnotationInfo>>()

    /* ─── Links and annotations ──────────────────────────────────────────── */

    /**
     * Makes [rect] of the page a link to the address [uri]. An annotation lies over the page in its
     * default user space, whatever [transform] the content has set (ISO 32000-1, 12.5.2).
     */
    public fun link(rect: KiteRectangle, uri: String): ContentStreamBuilder = annotate(PdfNewAnnotation.Link(rect, uri))

    /** Makes [rect] of the page a link to the page [toPage] of the finished document, with [top] as in [PdfNewAnnotation.PageLink]. */
    public fun link(rect: KiteRectangle, toPage: Int, top: Double? = null): ContentStreamBuilder =
        annotate(PdfNewAnnotation.PageLink(rect, toPage, top))

    /** Puts [annotation] on the page, as [PdfEditor.addAnnotation] does. */
    public fun annotate(annotation: PdfNewAnnotation, info: PdfAnnotationInfo = PdfAnnotationInfo()): ContentStreamBuilder = apply {
        annotations += annotation to info
        openTags.lastOrNull()?.let { it.kids += StructureKid.Annotation(this, annotations.lastIndex) }
    }

    /* ─── Structure ──────────────────────────────────────────────────────── */

    /** The elements that [tagged] opened on this page outside any other, in order. */
    internal val structure = ArrayList<PdfTaggedElement>()

    /** The elements that hold what is drawn now, the innermost last, with null for an artifact. */
    private val openTags = ArrayList<PdfTaggedElement?>()

    /** While the content of an element collects in [out], the content before it, or null. */
    private var beforeSequence: ByteArrayBuilder? = null

    /** Whether [out] painted something since the sequence began. */
    private var painted = false

    /** Where [out] is inside a text object: null outside one, or the place of its `BT` in [out], -1 when that came earlier. */
    private var textStart: Int? = null

    /** Whether the sequence painted something before the `BT` at [textStart]. */
    private var paintedBeforeText = false

    /** Whether the content makes a page already. */
    internal var committed = false

    /** The number of marked-content sequences that belong to an element. */
    internal var sequences = 0
        private set

    /**
     * Draws [block] as the content of one element of the document's structure (ISO 32000-1, 14.7),
     * which a screen reader follows: a heading, a paragraph, a figure with [alt] in words. Elements
     * nest, so a [PdfTag.Table] holds rows and a row holds cells, and they read in the order of the
     * calls. A link that [link] adds inside belongs to the element (#1112).
     *
     * ```kotlin
     * tagged(PdfTag.H1) { text(font, 24.0, 72.0, 760.0, "Invoice 1042") }
     * tagged(PdfTag.Figure, alt = "Bar chart of the monthly cost") { drawImage(chart, 72.0, 300.0, 400.0, 200.0) }
     * ```
     *
     * [actualText] replaces the text of the content where that is not what it reads as, and
     * [language] is a BCP 47 tag where it is not the one of the document. The element that comes back
     * goes on elsewhere with [continued].
     *
     * Keep `beginText` and `endText` of one text object on the same side of the call: both inside
     * [block], or both outside.
     */
    public fun tagged(
        tag: PdfTag,
        alt: String? = null,
        actualText: String? = null,
        language: String? = null,
        attributes: PdfTagAttributes? = null,
        block: ContentStreamBuilder.() -> Unit,
    ): PdfTaggedElement {
        check(openTags.isEmpty() || openTags.last() != null) { "An artifact is no part of the structure, so it holds no ${tag.name}" }
        val element = PdfTaggedElement(tag, alt, actualText, language, attributes)
        // What the parent drew so far reads before the new element.
        endSequence()
        val parent = openTags.lastOrNull()
        if (parent != null) parent.kids += StructureKid.Element(element) else structure += element
        return continued(element, block)
    }

    /**
     * Draws [block] as more content of [element], which [tagged] made here or on an earlier page: a
     * paragraph or a table that goes on after a page break.
     */
    public fun continued(element: PdfTaggedElement, block: ContentStreamBuilder.() -> Unit): PdfTaggedElement {
        within(element, block)
        return element
    }

    /**
     * Draws [block] as an artifact, which is no part of what the document says: a rule, a background,
     * a page number (ISO 32000-1, 14.8.2.2). A screen reader passes over it. PDF/UA wants each link
     * inside a [PdfTag.Link], so a document that must conform has none in an artifact.
     */
    public fun artifact(block: ContentStreamBuilder.() -> Unit): ContentStreamBuilder = apply { within(null, block) }

    private fun within(element: PdfTaggedElement?, block: ContentStreamBuilder.() -> Unit) {
        endSequence()
        openTags += element
        beginSequence()
        try {
            block()
        } finally {
            endSequence()
            openTags.removeAt(openTags.lastIndex)
            beginSequence()
        }
    }

    /** Collects what follows on its own, for [endSequence] to mark as the content of the innermost element. */
    private fun beginSequence() {
        if (openTags.isEmpty()) return
        beforeSequence = out
        out = ByteArrayBuilder(128)
        painted = false
        if (textStart != null) textStart = -1
    }

    /**
     * Marks what the sequence drew with its element and an id (14.7.4). One that painted nothing, such
     * as the moves between two rows of a table, goes on unmarked, since a table holds no content.
     */
    private fun endSequence() {
        val before = beforeSequence ?: return
        val all = out.toByteArray()
        out = before
        beforeSequence = null
        // A sequence lies in one text object or outside all of them (14.6.1), so one that ends inside
        // a text object that it began is two, with the `BT` between them.
        val start = textStart ?: -1
        if (start >= 0) {
            mark(all.copyOfRange(0, start), paintedBeforeText)
            op("BT")
            mark(all.copyOfRange(start + BEGIN_TEXT_LENGTH, all.size), painted)
        } else {
            mark(all, painted)
        }
    }

    private fun mark(body: ByteArray, painted: Boolean) {
        val element = openTags.last()
        if (painted) {
            if (element == null) {
                name("Artifact"); op("BMC")
            } else {
                element.kids += StructureKid.Content(this, sequences)
                name(element.tag.name); out.appendAscii("<</MCID ${sequences++}>> "); op("BDC")
            }
        }
        out.append(body)
        if (painted) op("EMC")
    }


    /* ─── Graphics state ─────────────────────────────────────────────────── */

    /**
     * `q`. The text font is graphics state, which `q` saves and `Q` restores (ISO 32000-1, 8.4.2
     * and 9.3.1), so the font that [showText] encodes for is saved with it (#733). A font that
     * [raw] content sets is outside what the builder tracks.
     */
    public fun save(): ContentStreamBuilder {
        savedFonts.add(FontState(currentEmbedded, currentStandard, currentSize))
        return op("q")
    }

    /** `Q`, back to the font that the matching [save] saw; with no matching save, the font stays. */
    public fun restore(): ContentStreamBuilder {
        if (savedFonts.isNotEmpty()) {
            val saved = savedFonts.removeAt(savedFonts.lastIndex)
            currentEmbedded = saved.embedded
            currentStandard = saved.standard
            currentSize = saved.size
        }
        return op("Q")
    }

    private class FontState(val embedded: EmbeddedBinding?, val standard: StandardFont, val size: Double)

    private val savedFonts = ArrayList<FontState>()

    /** Concatenate [a b c d e f] onto the current transformation matrix (`cm`). */
    public fun transform(a: Double, b: Double, c: Double, d: Double, e: Double, f: Double): ContentStreamBuilder {
        num(a); num(b); num(c); num(d); num(e); num(f); return op("cm")
    }

    public fun setLineWidth(w: Double): ContentStreamBuilder { num(w); return op("w") }

    /* ─── Colour ─────────────────────────────────────────────────────────── */

    public fun setFillRgb(r: Double, g: Double, b: Double): ContentStreamBuilder { num(r); num(g); num(b); return op("rg") }
    public fun setStrokeRgb(r: Double, g: Double, b: Double): ContentStreamBuilder { num(r); num(g); num(b); return op("RG") }
    public fun setFillGray(g: Double): ContentStreamBuilder { num(g); return op("g") }
    public fun setStrokeGray(g: Double): ContentStreamBuilder { num(g); return op("G") }
    public fun setFillCmyk(c: Double, m: Double, y: Double, k: Double): ContentStreamBuilder { num(c); num(m); num(y); num(k); return op("k") }
    public fun setStrokeCmyk(c: Double, m: Double, y: Double, k: Double): ContentStreamBuilder { num(c); num(m); num(y); num(k); return op("K") }

    /* ─── Paths ──────────────────────────────────────────────────────────── */

    public fun moveTo(x: Double, y: Double): ContentStreamBuilder { num(x); num(y); return op("m") }
    public fun lineTo(x: Double, y: Double): ContentStreamBuilder { num(x); num(y); return op("l") }
    public fun rectangle(x: Double, y: Double, w: Double, h: Double): ContentStreamBuilder {
        num(x); num(y); num(w); num(h); return op("re")
    }
    /** Appends a cubic Bézier curve from the current point to ([x3], [y3]), with control points ([x1], [y1]) and ([x2], [y2]). */
    public fun curveTo(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double): ContentStreamBuilder {
        num(x1); num(y1); num(x2); num(y2); num(x3); num(y3); return op("c")
    }

    /** Sets the line cap: 0 butt, 1 round, 2 projecting square (ISO 32000-1, 8.4.3.3). */
    public fun setLineCap(style: Int): ContentStreamBuilder {
        require(style in 0..2) { "line cap must be 0, 1 or 2, got $style" }
        num(style.toDouble()); return op("J")
    }

    /** Sets the line join: 0 miter, 1 round, 2 bevel (ISO 32000-1, 8.4.3.4). */
    public fun setLineJoin(style: Int): ContentStreamBuilder {
        require(style in 0..2) { "line join must be 0, 1 or 2, got $style" }
        num(style.toDouble()); return op("j")
    }

    public fun setMiterLimit(limit: Double): ContentStreamBuilder { num(limit); return op("M") }

    /** Sets the dash pattern: on and off lengths in turn, starting [phase] into the pattern. An empty [pattern] draws solid lines. */
    public fun setDash(pattern: DoubleArray, phase: Double = 0.0): ContentStreamBuilder {
        out.appendAscii("[")
        for ((i, v) in pattern.withIndex()) {
            if (i > 0) out.appendAscii(" ")
            out.appendAscii(PdfObjectWriter.formatComputed(v))
        }
        out.appendAscii("] ")
        num(phase); return op("d")
    }

    /**
     * Sets the constant opacity of fills and strokes, each from 0 to 1, through a graphics state resource
     * (`/ca` and `/CA`, ISO 32000-1, 11.6.4.4). [save] and [restore] bring the earlier opacity back.
     */
    public fun setAlpha(fill: Double = 1.0, stroke: Double = 1.0): ContentStreamBuilder {
        require(fill in 0.0..1.0 && stroke in 0.0..1.0) { "alpha must be from 0 to 1, got $fill and $stroke" }
        resource(alphaResolver(fill, stroke)); return op("gs")
    }

    public fun closePath(): ContentStreamBuilder = op("h")
    public fun stroke(): ContentStreamBuilder = op("S")
    public fun fill(): ContentStreamBuilder = op("f")
    public fun fillAndStroke(): ContentStreamBuilder = op("B")
    public fun endPath(): ContentStreamBuilder = op("n")

    /* ─── Clipping ───────────────────────────────────────────────────────── */

    /**
     * Intersect the clipping path with the current path using the nonzero
     * winding rule (`W`). Per the spec, a path-painting operator must follow.
     * Call [endPath] to clip without also painting the path, e.g.
     * `rectangle(...); clip(); endPath()`.
     */
    public fun clip(): ContentStreamBuilder = op("W")

    /** Like [clip], but with the even-odd rule (`W*`). */
    public fun clipEvenOdd(): ContentStreamBuilder = op("W*")

    /* ─── Images ─────────────────────────────────────────────────────────── */

    /**
     * Draw [image] into the rectangle ([x], [y]) → ([x]+[width], [y]+[height])
     * in user space ([x], [y] is the bottom-left corner). Wrapped in its own
     * `q … Q` so the image transform doesn't leak into later drawing. The image is
     * turned upright as its [PdfImage.orientation] says, and [PdfImage.width] and
     * [PdfImage.height] are its size as shown.
     *
     * Only available through [PdfBuilder.page] and [PdfEditor.stampPage]; other
     * contexts throw because they don't register image resources.
     */
    public fun drawImage(image: PdfImage, x: Double, y: Double, width: Double, height: Double): ContentStreamBuilder {
        save()
        // An image XObject is drawn in a 1×1 unit square at the origin; scale it
        // to the requested rectangle. (No Y-flip: top-first raster order is
        // handled by the writer's sample layout.)
        if (image.orientation == 1) transform(width, 0.0, 0.0, height, x, y)
        else image.uprightMatrix.let { m -> transform(m[0] * width, m[1] * height, m[2] * width, m[3] * height, x + m[4] * width, y + m[5] * height) }
        resource(imageResolver(image))
        op("Do")
        return restore()
    }

    /* ─── Drawings ───────────────────────────────────────────────────────── */

    /** Whether a drawing in this content needs the transparent imaging model. */
    internal var hasTransparency = false
        private set

    /**
     * Draws [page], a page of any document that KitePDF opens, into the rectangle with its lower left
     * corner at ([x], [y]). Its text stays text and its shapes stay shapes. The height follows from the
     * [width], and with a [height] of its own the page is stretched to it.
     *
     * The page is in the file once, however often it is drawn, so a logo on every page costs little
     * more than a logo on one. Its links do not come along: [PdfBuilder.link] writes one.
     *
     * Only available through [PdfBuilder.page] and [PdfEditor.stampPage].
     */
    public fun drawing(page: KitePage, x: Double, y: Double, width: Double, height: Double = width * page.displayHeight / page.displayWidth): ContentStreamBuilder {
        PdfCanvas.requireSize(width, height)
        val (name, drawing) = drawings.page(page, maxOf(width / page.displayWidth, height / page.displayHeight))
        return place(name, drawing, x, y, width, height)
    }

    /**
     * Draws what [draw] draws into the rectangle ([x], [y]) → ([x]+[width], [y]+[height]). The canvas
     * is [width] by [height] points, with the origin at its top left corner and y down, and the matrix
     * that [draw] gets says so.
     *
     * A blend mode mixes with what this page painted under the drawing, and not with the white paper,
     * because a page is an isolated group (ISO 32000-1, 11.4.7). Fill the rectangle with white first
     * when the drawing blends with its background.
     *
     * Only available through [PdfBuilder.page] and [PdfEditor.stampPage].
     */
    public fun drawing(x: Double, y: Double, width: Double, height: Double, draw: (canvas: KiteCanvas, ctm: KiteMatrix) -> Unit): ContentStreamBuilder {
        PdfCanvas.requireSize(width, height)
        val (name, drawing) = drawings.drawn(width, height, draw)
        return place(name, drawing, x, y, width, height)
    }

    private fun place(name: String, drawing: PlacedDrawing, x: Double, y: Double, width: Double, height: Double): ContentStreamBuilder {
        if (drawing.hasTransparency) hasTransparency = true
        save()
        out.appendAscii("${(width / drawing.width).precise()} 0 0 ${(-height / drawing.height).precise()} ${x.short(5)} ${(y + height).short(5)} cm\n")
        resource(name)
        op("Do")
        return restore()
    }

    /* ─── Text ───────────────────────────────────────────────────────────── */

    public fun beginText(): ContentStreamBuilder {
        textStart = out.size()
        paintedBeforeText = painted
        painted = false
        return op("BT")
    }
    public fun endText(): ContentStreamBuilder {
        // The text object of an earlier sequence ends between two of them.
        val between = textStart == -1 && beforeSequence != null
        if (between) endSequence()
        textStart = null
        if (!between) painted = painted || paintedBeforeText
        op("ET")
        if (between) beginSequence()
        return this
    }
    public fun setFont(font: StandardFont, size: Double): ContentStreamBuilder {
        currentEmbedded = null
        currentStandard = font
        currentSize = size
        resource(fontResolver(font)); num(size); return op("Tf")
    }

    /**
     * Select an embedded custom [font] at [size]. Subsequent [showText] calls
     * encode their text as Identity-H 2-byte glyph codes for this font, one glyph
     * per character through the font's `cmap`, in the order of the string. The
     * builder does not shape text: no GSUB substitution, no mark positioning and
     * no bidi reordering, so Arabic letters do not join, marks of Devanagari or
     * Thai do not move into place, and right-to-left text runs left to right.
     * Scripts without those needs, CJK among them, render as written (#750). For
     * the others, [showGlyphs] writes glyphs that a shaper placed, and the
     * `shapedText` and `paragraph` calls of the `kitepdf` module shape the text
     * first (#945). The font is registered with the owning [PdfBuilder] on first use.
     */
    public fun setFont(font: EmbeddedFont, size: Double): ContentStreamBuilder {
        val binding = embeddedResolver(font)
        currentEmbedded = binding
        currentSize = size
        resource(binding.resourceName); num(size); return op("Tf")
    }

    /**
     * `TJ` in the current embedded font: each glyph of [glyphs] at its own place, for text that
     * a shaper has already laid out (#945), such as the lines of `KiteShaper` in `kitepdf-epub`
     * or the `shapedText` and `paragraph` calls of the `kitepdf` module.
     *
     * Each [PdfGlyph.x] counts from where the text position stands, and [PdfGlyph.y] from the
     * baseline, both in thousandths of an em, so the builder writes the moves between glyph
     * widths as `TJ` adjustments and a glyph off the baseline with `Ts`. The text of each glyph
     * goes into the font's `/ToUnicode` map. With [actualText], the run is a `/Span` marked-content
     * sequence whose `/ActualText` is that string (ISO 32000-1, 14.9.4), so text extraction gives
     * the logical string of a line whose glyph order no reader can undo.
     *
     * With [whenAmbiguous], the `/Span` is written only when the `/ToUnicode` map cannot give the
     * glyphs' text back: when one glyph id stands for two texts, as a Devanagari vowel sign does
     * in the clusters of two consonants, and the map holds only one of them. A glyph 0 with a text
     * is the box of a character that the font lacks, which the map never gives back, so without an
     * [actualText] the `/Span` holds the texts of the glyphs, one after another (#1091).
     *
     * @throws IllegalStateException when the current font is not an [EmbeddedFont].
     */
    public fun showGlyphs(glyphs: List<PdfGlyph>, actualText: String? = null, whenAmbiguous: Boolean = false): ContentStreamBuilder {
        val emb = currentEmbedded ?: throw IllegalStateException("showGlyphs needs an EmbeddedFont set with setFont")
        val upem = emb.font.ttf.unitsPerEm.toDouble()
        val missing = glyphs.any { it.gid == 0 && it.text.isNotEmpty() }
        val spanText = if (actualText == null) glyphs.takeIf { missing }?.joinToString("") { it.text }
        else actualText.takeIf { !whenAmbiguous || missing || ambiguous(emb.usage, glyphs) }
        if (spanText != null) openSpan(spanText)
        var pen = 0.0
        var rise = 0.0
        val run = StringBuilder()
        var open = false
        fun flush() {
            if (!open) return
            out.appendAscii(run.append("] TJ\n").toString())
            painted = true
            run.clear(); open = false
        }
        for (g in glyphs) {
            if (g.y != rise) {
                flush()
                num(g.y * currentSize / 1000.0); op("Ts")
                rise = g.y
            }
            if (!open) { run.append('['); open = true }
            val gap = g.x - pen
            // TJ subtracts its numbers from the pen, in thousandths of an em.
            if (kotlin.math.abs(gap) > 0.0005) run.append(PdfObjectWriter.formatComputed(-gap)).append(' ')
            run.append('<').append(HEX[(g.gid ushr 12) and 0xF]).append(HEX[(g.gid ushr 8) and 0xF])
                .append(HEX[(g.gid ushr 4) and 0xF]).append(HEX[g.gid and 0xF]).append("> ")
            emb.usage.record(g.gid, g.text)
            // The pen moves by the width the font's /W gives the glyph, rounded as the embedder writes it.
            pen = g.x + kotlin.math.round(emb.font.ttf.advanceWidth(g.gid) * 1000.0 / upem)
        }
        flush()
        if (rise != 0.0) { num(0.0); op("Ts") }
        if (spanText != null) op("EMC")
        return this
    }

    /** Opens a `/Span` whose text is [actualText], whatever its glyphs map to (ISO 32000-1, 14.9.4). */
    private fun openSpan(actualText: String) {
        name("Span")
        out.appendAscii("<</ActualText ")
        PdfObjectWriter.writeObject(PdfString(PdfText.encodeTextString(actualText)), out)
        out.appendAscii(">> ")
        op("BDC")
    }

    /**
     * Whether a glyph of [glyphs] stands for other text than the map of [usage], or an earlier glyph of
     * the run, gives its id, or for none, as a later glyph of a cluster does: the map can give no
     * empty text, and readers write U+FFFD for a glyph that is not in it (#1409).
     */
    private fun ambiguous(usage: EmbeddedFontUsage, glyphs: List<PdfGlyph>): Boolean {
        val run = HashMap<Int, String>()
        for (g in glyphs) {
            val known = usage.textOf(g.gid) ?: run[g.gid]
            if (g.text.isEmpty() || known != null && known != g.text) return true
            run.getOrPut(g.gid) { g.text }
        }
        return false
    }

    /** As [showGlyphs], in its own text object: [glyphs] in [font] at [size], with the line starting at ([x], [y]). */
    public fun glyphs(
        font: EmbeddedFont, size: Double, x: Double, y: Double, glyphs: List<PdfGlyph>, actualText: String? = null, whenAmbiguous: Boolean = false,
    ): ContentStreamBuilder {
        beginText(); setFont(font, size); moveText(x, y); showGlyphs(glyphs, actualText, whenAmbiguous); return endText()
    }
    public fun setLeading(leading: Double): ContentStreamBuilder { num(leading); return op("TL") }
    public fun setCharSpacing(spacing: Double): ContentStreamBuilder { num(spacing); return op("Tc") }
    public fun setWordSpacing(spacing: Double): ContentStreamBuilder { num(spacing); return op("Tw") }
    public fun moveText(tx: Double, ty: Double): ContentStreamBuilder { num(tx); num(ty); return op("Td") }
    public fun nextLine(): ContentStreamBuilder = op("T*")

    /**
     * `Tj` in the current font: the bytes of its encoding for a standard font, one glyph a character
     * for an embedded one, unshaped (see [setFont]).
     *
     * In an embedded font a tab and a line break draw as a space, since `Tj` shows one line. A
     * character that the font lacks draws the font's empty box, and the text gets an `/ActualText`
     * (ISO 32000-1, 14.9.4), so it copies and searches as it was written; [EmbeddedFont.hasGlyph]
     * tells beforehand (#1091). A zero width space draws nothing and stays in the text the same way (#1410).
     */
    public fun showText(text: String): ContentStreamBuilder {
        val emb = currentEmbedded
        val line = if (emb == null) text else PdfText.oneLine(text)
        val shown = line.filter { it != PdfText.ZERO_WIDTH_SPACE }
        var other = shown.length < line.length
        if (emb != null) forEachCodePoint(shown) { cp ->
            val known = emb.usage.textOf(emb.font.glyphIdForCodePoint(cp))
            if (!emb.font.hasGlyph(cp) || known?.isEmpty() == true) other = true
        }
        if (other) openSpan(line)
        if (emb == null) string(shown) else embeddedString(emb, shown)
        op("Tj")
        return if (other) op("EMC") else this
    }

    /**
     * Convenience: draw a single line of [text] in [font] at [size], with its
     * baseline at ([x], [y]). Wraps `BT/Tf/Td/Tj/ET`.
     *
     * A Latin font draws a question mark for a character that WinAnsiEncoding lacks. In
     * [StandardFont.Symbol] and [StandardFont.ZapfDingbats] a character draws the sign of its own,
     * such as a Greek letter or a tick. One that is no sign of the font draws what the font has at its
     * WinAnsi byte, so "4" in ZapfDingbats is a tick as well, and else a question mark in Symbol and a
     * space in ZapfDingbats (#1111).
     */
    public fun text(font: StandardFont, size: Double, x: Double, y: Double, text: String): ContentStreamBuilder {
        beginText(); setFont(font, size); moveText(x, y); showText(text); return endText()
    }

    /** As [text], but with an embedded custom [font] (Identity-H encoded), with no shaping: see [setFont]. */
    public fun text(font: EmbeddedFont, size: Double, x: Double, y: Double, text: String): ContentStreamBuilder {
        beginText(); setFont(font, size); moveText(x, y); showText(text); return endText()
    }

    /**
     * Escape hatch: append literal content-stream source, followed by a newline. A `Tf`, `q` or `Q`
     * in it is outside what the builder tracks, so [showText] keeps encoding for the font it set.
     */
    public fun raw(content: String): ContentStreamBuilder {
        for (name in RESOURCE_NAME.findAll(content)) resourceNames += name.groupValues[1]
        painted = true
        out.append(content.encodeToByteArray()); return nl()
    }

    internal fun toByteArray(): ByteArray = out.toByteArray()

    /* ─── Token emission ─────────────────────────────────────────────────── */

    private fun num(d: Double) { out.appendAscii(PdfObjectWriter.formatComputed(d)); sp() }
    private fun name(n: String) { PdfObjectWriter.writeObject(PdfName(n), out); sp() }
    private fun string(s: String) { PdfObjectWriter.writeObject(PdfString(PdfText.encodeContentString(s, currentStandard)), out); sp() }

    /**
     * Emit [text] as a show string for the embedded [binding]: each Unicode code
     * point becomes its 2-byte big-endian glyph id (the Identity-H code), and the
     * glyph is recorded so the builder can emit its width and ToUnicode mapping.
     */
    private fun embeddedString(binding: EmbeddedBinding, text: String) {
        val bytes = ByteArrayBuilder(text.length * 2)
        forEachCodePoint(text) { cp ->
            val gid = binding.font.glyphIdForCodePoint(cp)
            binding.usage.record(gid, cp)
            bytes.append((gid ushr 8).toByte())
            bytes.append((gid and 0xFF).toByte())
        }
        PdfObjectWriter.writeObject(PdfString(bytes.toByteArray()), out); sp()
    }

    /** Iterate Unicode code points, combining surrogate pairs into one value. */
    private inline fun forEachCodePoint(s: String, action: (Int) -> Unit) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                action(0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00))
                i += 2
            } else {
                action(c.code)
                i++
            }
        }
    }
    private fun op(operator: String): ContentStreamBuilder {
        if (operator in PAINTING) painted = true
        out.appendAscii(operator)
        return nl()
    }
    private fun sp() { out.append(' '.code.toByte()) }
    private fun nl(): ContentStreamBuilder { out.append('\n'.code.toByte()); return this }
}

/** `BT` and its line feed. */
private const val BEGIN_TEXT_LENGTH = 3

/** The operators here that put something on the page. */
private val PAINTING = setOf("S", "f", "B", "Do", "Tj")

private const val HEX = "0123456789ABCDEF"

/** A name of the kind [PdfBuilder] gives its resources, such as `/Im12`. */
private val RESOURCE_NAME = Regex("/([A-Za-z]+[0-9]+)")

/**
 * One glyph that [ContentStreamBuilder.showGlyphs] draws: glyph id [gid] of an [EmbeddedFont], at
 * [x] from the start of the run and [y] above the baseline, both in thousandths of an em, for
 * the characters [text]. The later glyphs of a cluster, which stand for no character of their
 * own, have an empty [text].
 */
public class PdfGlyph(
    public val gid: Int,
    public val x: Double,
    public val y: Double = 0.0,
    public val text: String = "",
)
