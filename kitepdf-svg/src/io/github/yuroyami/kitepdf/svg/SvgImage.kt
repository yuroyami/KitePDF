package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.css.CssValues
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.pdfStrokeStyle
import io.github.yuroyami.kitepdf.core.render.sampleStops
import io.github.yuroyami.kitepdf.core.render.spreadOver
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * An SVG image, painted as vectors into the shared [KiteCanvas] rather than
 * rasterised, so it stays crisp at any scale. This is what draws the
 * illustrations, cover art and diagrams that ship inside EPUBs and comics;
 * [SvgDocument] wraps it when the `.svg` file IS the document.
 *
 * ```kotlin
 * val svg = SvgImage.parse(bytes) ?: return
 * svg.render(canvas, KiteMatrix.scaling(2.0, 2.0))
 * ```
 *
 * Drawn: `<svg>` (width/height/viewBox), `<g>`, `<use>`, `<path>` (every `d`
 * command including elliptical arcs), `<rect>` (+ rx/ry), `<circle>`,
 * `<ellipse>`, `<line>`, `<polyline>`, `<polygon>`, `<text>` and `<image>`;
 * `fill`, `stroke`, `stroke-width`, `opacity`, `fill-opacity`,
 * `stroke-opacity`, `fill-rule`, `display` and `visibility` with inheritance;
 * `transform`, and in a style the functions and units of CSS with `transform-origin`,
 * `transform-box`, `translate`, `rotate` and `scale`; linear and radial
 * gradients and `<pattern>` tiles as paint; `clip-path`; and `mask`, by
 * luminance or by alpha. Embedded `<style>` rules support type, universal,
 * class, ID and attribute selectors, the combinators, and the pseudo-classes
 * about where an element stands, with specificity, source order and
 * `!important` (SVG 1.1, section 6), and `@media`, `@supports`, `@layer` and
 * `@keyframes`. External stylesheets are not interpreted.
 *
 * Text is measured against standard-font metrics and drawn through a host
 * typeface, because SVG ships no font file of its own.
 *
 * `filter` draws through [KiteCanvas.rasterStep]: a `<filter>` with any of the seventeen
 * primitives of Filter Effects 1, in linearRGB or sRGB, and the filter functions such as
 * `blur()` and `drop-shadow()`. A canvas without raster steps draws the element unfiltered.
 *
 * It draws the picture without its animations. [SvgDocument] plays them through
 * [KitePage.motion][io.github.yuroyami.kitepdf.core.KitePage.motion].
 */
public class SvgImage private constructor(
    internal val root: KiteXmlNode.Element,
    /**
     * Intrinsic size in px: from width and height, a missing one from the other and the
     * viewBox's ratio, else the viewBox extent, else 300x150.
     */
    public val width: Double,
    public val height: Double,
    /**
     * False when the root gives neither a width nor a height, only a viewBox: the image then has
     * an intrinsic ratio and no intrinsic size, and a layout gives it the width of its box (CSS
     * 2.1, 10.3.2, #569). True when [width] and [height] are a size of its own.
     */
    public val hasIntrinsicSize: Boolean,
    internal val viewBox: DoubleArray?, // minX, minY, w, h
    /** What the style sheets of the document that includes this SVG declare for each element (#509). */
    private val hostStyle: ((KiteXmlNode.Element) -> String?)? = null,
    /** Images the host already holds decoded, by the `href` of an `<image>`, asked before any file. */
    internal val images: ((String) -> KiteImageData?)? = null,
    /** True over a tree that a script changes, whose [SvgGeometry] says what to read again (#1377). */
    private val live: Boolean = false,
    /** The SVGs of the document that includes this one, whose ids it can name. */
    internal val siblings: SvgSiblings? = null,
) {

    /** The `<svg>` element that this image draws, which a host finds the image of an element by. */
    @KiteRawApi
    public val source: KiteXmlNode.Element get() = root

    internal val styles: SvgStyles by lazy { SvgStyles(root, hostStyle, live, CssMedia(width, height)) }

    /** Whether an id led into another SVG, whose elements have the styles of that SVG. */
    private var usesSiblings = false

    /** Every element carrying an `id`, for `<use>`, gradients and `clip-path`. */
    private val ownIds: Map<String, KiteXmlNode.Element>
        get() = if (live) liveIds ?: idsOf(root).also { liveIds = it } else fixedIds
    private val fixedIds: Map<String, KiteXmlNode.Element> by lazy { idsOf(root) }
    private var liveIds: Map<String, KiteXmlNode.Element>? = null

    /**
     * How the image moves with time, or null when it stands still, which one pass over the tree
     * finds out when this is first read (#1378).
     */
    @KiteRawApi
    public val motion: SvgMotion? by lazy { SvgMotion.of(this) }

    /** The text of the `@keyframes` rules of the document around the SVG. */
    internal val keyframes: List<String> get() = siblings?.keyframes.orEmpty()

    /** What the document around the SVG declares for [el]. */
    internal fun hosted(el: KiteXmlNode.Element): String? = hostStyle?.invoke(el)
    internal val isHosted: Boolean get() = hostStyle != null

    /** This image over the tree [copy], which changes, with the size of this one, its neighbours in the document, and the viewBox that [copy] has now. */
    internal fun over(copy: KiteXmlNode.Element, hostStyle: ((KiteXmlNode.Element) -> String?)?): SvgImage {
        val box = copy.attrs["viewbox"]?.let(::numbers)?.takeIf { it.size >= 4 && it.all(Double::isFinite) }?.copyOf(4)
        return SvgImage(copy, width, height, hasIntrinsicSize, box ?: viewBox, hostStyle, images, live = true, siblings)
    }

    /** The element of this SVG with [id]. [find] looks in the others of the document too. */
    internal fun byId(id: String): KiteXmlNode.Element? = ownIds[id]

    /** Reads the ids of a live tree again, after a script changed one. */
    internal fun forgetIds() {
        liveIds = null
    }

    /**
     * The element with [id] that [from] names: one of the SVG that holds [from], which `<use>` may have
     * borrowed from another SVG of the document, else the first in the document.
     */
    internal fun find(id: String, from: KiteXmlNode.Element): KiteXmlNode.Element? {
        if (siblings == null) return ownIds[id]
        val ids = (if (usesSiblings) siblings.holderOf(from, root)?.ids else null) ?: ownIds
        return ids[id] ?: siblings.ids[id]?.also { usesSiblings = true }
    }

    /**
     * Paint the SVG into [canvas]; [ctm] maps the (0,0)-(width,height) viewport
     * to device space.
     *
     * [loadResource] resolves an `<image href>` that points at another file,
     * relative to wherever this SVG came from. Without it only `data:` images
     * draw, which is what a self-contained file uses.
     */
    public fun render(
        canvas: KiteCanvas,
        ctm: KiteMatrix,
        loadResource: ((String) -> ByteArray?)? = null,
    ): Unit = render(canvas, ctm, loadResource, stop = null)

    /** [render] that stops before the next element once [stop] reads true (#370). [depth] is how deep the walk around this image is already. */
    internal fun render(
        canvas: KiteCanvas,
        ctm: KiteMatrix,
        loadResource: ((String) -> ByteArray?)?,
        stop: KiteCancellation?,
        depth: Int = 0,
    ) {
        // One budget of elements for the whole render, the <use> instances included (#991).
        val budget = stop as? RenderBudget ?: RenderBudget(stop)
        val vb = viewBox
        if (vb == null || vb[2] <= 0 || vb[3] <= 0) {
            rootPaint = Paint(viewport = ctm, viewportWidth = width, viewportHeight = height)
            walk(root, ctm, rootPaint, canvas, loadResource, depth, stop = budget)
            return
        }
        val fit = viewBoxFit(vb, width, height, root.attrs["preserveAspectRatio"] ?: root.attrs["preserveaspectratio"])
        if (fit.slice) canvas.pushClip(KitePath.Builder().apply { rectangle(0.0, 0.0, width, height) }.build(), ctm, evenOdd = false)
        try {
            rootPaint = Paint(viewport = ctm, viewportWidth = vb[2], viewportHeight = vb[3])
            walk(root, compose(ctm, fit.matrix), rootPaint, canvas, loadResource, depth, stop = budget)
        } finally {
            if (fit.slice) canvas.popClip()
        }
    }

    /**
     * Where the links of the image are, in the space of [ctm]: each `<a>` with an `href` over
     * the box of what it draws, and the box of each element with an `id` (#433).
     */
    internal fun links(ctm: KiteMatrix): SvgLinkCanvas = SvgLinkCanvas().also { render(it, ctm, loadResource = null, stop = null) }

    /**
     * The text this image draws, where [render] with [ctm] draws it (#523): its lines for search
     * and selection, and where the text of each element with an `id` is. Text inside a pattern
     * tile, a mask or a clip path is not the image's text, and text that a clip hides is left out.
     */
    public fun textContent(ctm: KiteMatrix): SvgTextContent = SvgTextContent.of(links(ctm))

    /**
     * What a screen reader says of this image, in document order, where [render] with [ctm] draws it: its
     * pictures with their names and descriptions, its text, and the roles that the source gives (SVG-AAM 1.0,
     * #1390). [SvgPage.readingOrder] is the one of a file of its own.
     *
     * @param itself false for only what is inside the `<svg>`, for a host that names the image by its own rules.
     */
    @KiteRawApi
    public fun readingOrder(ctm: KiteMatrix, itself: Boolean = true): List<KiteReadingItem> =
        SvgReadingOrder(::find, if (itself) null else root).items(links(ctm).reading)

    /**
     * The `href` of each `<a>` this image draws, as written, with the box of what the link holds where
     * [render] with [ctm] draws it (#1377). A link to an animation begins it and leads nowhere, so it is not here.
     */
    @KiteRawApi
    public fun linkAreas(ctm: KiteMatrix): List<Pair<String, KiteRectangle>> =
        links(ctm).links.filter { (href, _) -> !href.startsWith("#") || byId(href.substring(1))?.tag !in SMIL_TAGS }

    internal class Fit(val matrix: KiteMatrix, val slice: Boolean)

    /**
     * The matrix that fits [vb] into a [w] by [h] viewport under
     * `preserveAspectRatio` (SVG 1.1, 7.8). The default, `xMidYMid meet`, is a
     * uniform scale that shows the whole viewBox, centred, so a circle stays a
     * circle (#97). `slice` fills the viewport instead and needs its clip.
     */
    internal fun viewBoxFit(vb: DoubleArray, w: Double, h: Double, par: String?): Fit {
        val sx = w / vb[2]
        val sy = h / vb[3]
        val parts = par?.trim()?.split(' ', '\t', '\n')?.filter { it.isNotEmpty() && it != "defer" } ?: emptyList()
        val align = (parts.getOrNull(0) ?: "xMidYMid").lowercase()
        val toOrigin = KiteMatrix.translation(-vb[0], -vb[1])
        if (align == "none") return Fit(compose(KiteMatrix.scaling(sx, sy), toOrigin), slice = false)
        val slice = parts.getOrNull(1)?.lowercase() == "slice"
        val scale = if (slice) maxOf(sx, sy) else minOf(sx, sy)
        val fx = when { "xmin" in align -> 0.0; "xmax" in align -> 1.0; else -> 0.5 }
        val fy = when { "ymin" in align -> 0.0; "ymax" in align -> 1.0; else -> 0.5 }
        val shift = KiteMatrix.translation((w - vb[2] * scale) * fx, (h - vb[3] * scale) * fy)
        return Fit(compose(shift, compose(KiteMatrix.scaling(scale, scale), toOrigin)), slice)
    }

    /** The paint the render began with, which a marker's content inherits through the marker's own ancestors. */
    internal var rootPaint = Paint()

    internal data class Paint(
        val fill: RgbColor? = RgbColor.BLACK,
        val stroke: RgbColor? = null,
        val strokeW: Double = 1.0,
        val opacity: Double = 1.0,
        val evenOdd: Boolean = false,
        val current: RgbColor = RgbColor.BLACK,
        /** The alpha of `color`, which `currentColor` carries along. */
        val currentAlpha: Double = 1.0,
        /** The gradients and patterns that `url(#id)` names where the paint is declared. [fill] and [stroke] then hold their fallbacks. */
        val fillRef: KiteXmlNode.Element? = null,
        val strokeRef: KiteXmlNode.Element? = null,
        val fillOpacity: Double = 1.0,
        val strokeOpacity: Double = 1.0,
        /** The alpha of the fill and stroke colours themselves, as `rgba()` or `#rrggbbaa` give it (#723). */
        val fillAlpha: Double = 1.0,
        val strokeAlpha: Double = 1.0,
        val fontSize: Double = 16.0,
        val fontSpec: FontSpec = FontSpec.SansSerif,
        val textAnchor: String? = null,
        val visible: Boolean = true,
        /**
         * `image-rendering`, inherited: false for `pixelated`, `crisp-edges` and SVG 1.1's
         * `optimizeSpeed`, which draw an enlarged image with hard pixel edges (CSS Images 3; #936).
         */
        val smoothImages: Boolean = true,
        val dash: List<Double>? = null,
        val dashOffset: Double = 0.0,
        val lineCap: Int = 0,
        val lineJoin: Int = 0,
        /** SVG's initial `stroke-miterlimit` is 4, not PDF's 10. */
        val miterLimit: Double = 4.0,
        /** The viewport's own matrix, which a group's offscreen bounds are given in. */
        val viewport: KiteMatrix = KiteMatrix.IDENTITY,
        /** Percentage bases in current viewport user units (SVG 2, section 8.9). */
        val viewportWidth: Double = 0.0,
        val viewportHeight: Double = 0.0,
        /** The patterns whose tiles the walk is inside, which end a pattern that names itself (#209). */
        val patterns: List<KiteXmlNode.Element> = emptyList(),
        /** How many masks the walk is inside, which bounds their nesting (#209). */
        val maskDepth: Int = 0,
        /** How many filters the walk is inside, which bounds a filter whose feImage draws itself (#209). */
        val filterDepth: Int = 0,
        /** The uses the walk is inside, each with its target after it, for the cycle check of drawUse (#991). */
        val useTargets: List<KiteXmlNode.Element> = emptyList(),
    ) {
        /**
         * Where in the dashes the line starts, never below 0: a canvas takes no negative phase, as a
         * PDF takes none, and SVG 2, 13.5.6 allows a negative offset, which is the same dashes later on.
         */
        val dashPhase: Double
            get() {
                val sum = if (dashOffset < 0) dash?.sum() ?: 0.0 else 0.0
                return if (sum > 0 && sum.isFinite()) dashOffset.mod(sum) else dashOffset
            }
    }

    // The canvas travels as a parameter, exactly like ctm and Paint: a field
    // here made render() non-reentrant, so two concurrent renders of the same
    // SvgImage hijacked each other's destination and silently dropped shapes.
    private fun walk(
        el: KiteXmlNode.Element,
        parentCtm: KiteMatrix,
        parent: Paint,
        canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?,
        depth: Int,
        stop: KiteCancellation? = null,
    ) {
        if (stop?.isCancelled() == true) return
        if (depth > MAX_DEPTH) return                       // a backstop under the cycle check of drawUse
        if (stop is RenderBudget && !stop.take()) return
        if (isDisplayNone(el)) return
        val container = el.tag.lowercase() in CONTAINERS
        val resolved = resolvePaint(el, parent, container)
        val ctm = transformOf(el, resolved, depth)?.let { compose(parentCtm, it) } ?: parentCtm
        // SVG 1.1, 14.5: a container's opacity composites its children once, as
        // one offscreen group, so where two of its shapes overlap no darker seam
        // shows (#91). A single shape's own opacity stays a per-paint alpha, unless
        // it paints both a fill and a stroke: opacity applies to the element as a
        // whole, so the inner half of the stroke must not stack on the fill (CSS
        // Color 4, 3.2; #720). A filter applies the opacity itself, after it runs.
        val opacity = SvgStyles.alphaValue(styleOrAttr(el, "opacity")) ?: 1.0
        val ownOpacity = if (container) 1.0 else opacity
        val shapeGroup = !container && ownOpacity < 1.0 && styleOrAttr(el, "filter") == null &&
            (resolved.fill != null || resolved.fillRef != null) && (resolved.stroke != null || resolved.strokeRef != null) && resolved.strokeW > 0.0
        val paint = if (shapeGroup) resolved.copy(opacity = parent.opacity) else resolved
        val groupAlpha = if (container) opacity else if (shapeGroup) ownOpacity else 1.0
        // Compositing and Blending 1, 3.2 and 3.3: mix-blend-mode blends what the element draws
        // with what is under it, and isolation stops the blends inside a group at its edge.
        val blend = blendModeOf(styleOrAttr(el, "mix-blend-mode"))
        val group = groupAlpha < 1.0 || blend != KiteBlendMode.Normal ||
            (container && styleOrAttr(el, "isolation")?.trim()?.lowercase() == "isolate")
        val clip = clipPathOf(el, ctm, paint)
        if (clip != null) canvas.pushClip(clip.path, KiteMatrix.IDENTITY, evenOdd = clip.evenOdd)
        if (group) {
            canvas.beginTransparencyGroup(
                KiteRectangle(0.0, 0.0, width, height), parent.viewport,
                isolated = true, knockout = false, alpha = groupAlpha, blendMode = blend,
            )
        }
        // A link pass notes each link and each element with an id around what it draws (#433).
        val links = canvas as? SvgLinkCanvas
        val href = if (links != null && el.tag.lowercase() == "a") el.attrs["href"]?.trim()?.takeIf { it.isNotEmpty() } else null
        val id = if (links != null) el.attrs["id"]?.takeIf { it.isNotEmpty() } else null
        val noted = href != null || id != null
        if (noted) links?.open(href, id)
        links?.reading?.enter(el, paint.visible, links.tiles > 0)
        val mask = maskOf(el, paint)
        // Filter Effects 1, 7.1: the filter applies to what the element draws, before its clip, mask and opacity.
        val filter = filterOf(el, paint, parent, container)
        val draw = {
            if (filter == null) paintElement(el, ctm, paint, canvas, load, depth, stop)
            else paintFiltered(el, ctm, paint, filter, canvas, load, depth, stop)
        }
        try {
            if (mask == null) {
                draw()
            } else {
                canvas.applySoftMask(
                    mask.kind, mask.region, ctm,
                    render = draw,
                    renderMask = { maskCanvas -> drawMask(mask, ctm, paint, maskCanvas, load, depth, stop) },
                )
            }
        } finally {
            links?.leave { if (paint.visible) areaOf(el, ctm, paint) else null }
            if (noted) links?.close()
            if (group) canvas.endTransparencyGroup()
            if (clip != null) canvas.popClip()
        }
    }

    private fun paintElement(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        when (el.tag.lowercase()) {
            "svg" -> if (el === root) {
                for (c in el.children) if (c is KiteXmlNode.Element) walk(c, ctm, paint, canvas, load, depth + 1, stop)
            } else {
                drawNestedSvg(el, ctm, paint, canvas, load, depth, stop)
            }
            "g", "a" ->
                for (c in el.children) if (c is KiteXmlNode.Element) walk(c, ctm, paint, canvas, load, depth + 1, stop)
            "switch" -> firstPassingChild(el)?.let { walk(it, ctm, paint, canvas, load, depth + 1, stop) }
            "use" -> drawUse(el, ctm, paint, canvas, load, depth, stop)
            "image" -> drawImage(el, ctm, paint, canvas, load, depth, stop)
            "text" -> drawText(el, ctm, paint, canvas, load, depth, stop)
            "path" -> el.attrs["d"]?.let { val path = parsePath(it); paintShape(path, ctm, paint, canvas, load = load, depth = depth, stop = stop); drawMarkers(el, path, ctm, paint, canvas, load, depth, stop) }
            "rect" -> paintShape(rect(el.attrs, paint), ctm, paint, canvas, load = load, depth = depth, stop = stop)
            "circle" -> paintShape(
                ellipse(num(el, "cx", paint), num(el, "cy", paint), num(el, "r", paint), num(el, "r", paint)),
                ctm, paint, canvas, load = load, depth = depth, stop = stop,
            )
            "ellipse" -> paintShape(
                ellipse(el, paint),
                ctm, paint, canvas, load = load, depth = depth, stop = stop,
            )
            "line" -> {
                val path = KitePath.Builder().apply {
                    moveTo(num(el, "x1", paint), num(el, "y1", paint))
                    lineTo(num(el, "x2", paint), num(el, "y2", paint))
                }.build()
                paintShape(path, ctm, paint, canvas, fills = false, load = load, depth = depth, stop = stop)
                drawMarkers(el, path, ctm, paint, canvas, load, depth, stop)
            }
            "polyline" -> el.attrs["points"]?.let { val path = polyline(it, close = false); paintShape(path, ctm, paint, canvas, load = load, depth = depth, stop = stop); drawMarkers(el, path, ctm, paint, canvas, load, depth, stop) }
            "polygon" -> el.attrs["points"]?.let { val path = polyline(it, close = true); paintShape(path, ctm, paint, canvas, load = load, depth = depth, stop = stop); drawMarkers(el, path, ctm, paint, canvas, load, depth, stop) }
        }
    }

    /** A vertex of a shape, where a marker stands, with the directions in and out of it in degrees, or null at an end (#941). */
    private class Vertex(val x: Double, val y: Double, val inAngle: Double?, val outAngle: Double?)

    /** The vertices of [path] (SVG 2, 13.7.3): each segment's end, a subpath's start, and the start again where a subpath closes. */
    private fun verticesOf(path: KitePath): List<Vertex> {
        val points = ArrayList<DoubleArray>()      // x, y, angle in, angle out (NaN when none)
        var cx = 0.0; var cy = 0.0; var sx = 0.0; var sy = 0.0
        fun angle(dx: Double, dy: Double): Double = if (dx == 0.0 && dy == 0.0) Double.NaN else kotlin.math.atan2(dy, dx) * 180.0 / kotlin.math.PI
        fun segment(x: Double, y: Double, start: Double, end: Double) {
            points.lastOrNull()?.let { if (it[3].isNaN()) it[3] = start }
            points += doubleArrayOf(x, y, end, Double.NaN)
            cx = x; cy = y
        }
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> { points += doubleArrayOf(seg.x, seg.y, Double.NaN, Double.NaN); cx = seg.x; cy = seg.y; sx = seg.x; sy = seg.y }
            is KitePath.Segment.LineTo -> { val a = angle(seg.x - cx, seg.y - cy); segment(seg.x, seg.y, a, a) }
            is KitePath.Segment.CurveTo -> {
                val start = angle(seg.x1 - cx, seg.y1 - cy).takeIf { !it.isNaN() } ?: angle(seg.x2 - cx, seg.y2 - cy)
                val end = angle(seg.x3 - seg.x2, seg.y3 - seg.y2).takeIf { !it.isNaN() } ?: angle(seg.x3 - seg.x1, seg.y3 - seg.y1)
                segment(seg.x3, seg.y3, start, end)
            }
            is KitePath.Segment.QuadTo -> segment(seg.x2, seg.y2, angle(seg.x1 - cx, seg.y1 - cy), angle(seg.x2 - seg.x1, seg.y2 - seg.y1))
            KitePath.Segment.Close -> { val a = angle(sx - cx, sy - cy); segment(sx, sy, a, a) }
        }
        // A zero-length segment takes the direction of the segment before it, or after it (SVG 2, 13.7.4).
        for (i in points.indices) {
            if (points[i][2].isNaN()) points[i][2] = points[i][3]
            if (points[i][3].isNaN()) points[i][3] = points.getOrNull(i + 1)?.get(2)?.takeIf { !it.isNaN() } ?: points[i][2]
            if (points[i][2].isNaN()) points[i][2] = points[i][3]
        }
        return points.map { Vertex(it[0], it[1], it[2].takeIf { a -> !a.isNaN() }, it[3].takeIf { a -> !a.isNaN() }) }
    }

    /** The marker that [el] or its nearest ancestor names for [property], `marker` standing for all three (marker properties inherit). */
    private fun markerFor(el: KiteXmlNode.Element, property: String): KiteXmlNode.Element? {
        var at: KiteXmlNode.Element? = el
        while (at != null) {
            val value = styleOrAttr(at, property) ?: styleOrAttr(at, "marker")
            if (value != null) {
                if (value.trim().lowercase() == "none") return null
                return urlRef(value)?.let { find(it, at) }?.takeIf { it.tag.lowercase() == "marker" }
            }
            at = at.parent
        }
        return null
    }

    /**
     * The markers of a `path`, `line`, `polyline` or `polygon` (SVG 2, 13.7; SVG 1.1, 11.6): `marker-start`
     * at the first vertex, `marker-mid` at each between and `marker-end` at the last (#941).
     */
    internal fun drawMarkers(
        el: KiteXmlNode.Element, path: KitePath, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ) {
        val start = markerFor(el, "marker-start")
        val mid = markerFor(el, "marker-mid")
        val end = markerFor(el, "marker-end")
        if (start == null && mid == null && end == null) return
        val vertices = verticesOf(path)
        if (vertices.isEmpty()) return
        for ((i, v) in vertices.withIndex()) {
            val marker = when (i) {
                0 -> start
                vertices.lastIndex -> end
                else -> mid
            } ?: continue
            drawMarker(marker, v, i == 0, ctm, paint, canvas, load, depth, stop)
        }
    }

    private fun drawMarker(
        marker: KiteXmlNode.Element, v: Vertex, first: Boolean, ctm: KiteMatrix, shapePaint: Paint, canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ) {
        // A marker that a shape inside it uses again is cut off, as a use cycle is.
        if (shapePaint.useTargets.any { it === marker }) return
        fun attr(name: String) = marker.attrs[name] ?: marker.attrs[name.lowercase()]
        val mw = attr("markerWidth")?.let { parseLen(it, shapePaint.fontSize, shapePaint.viewportWidth) } ?: 3.0
        val mh = attr("markerHeight")?.let { parseLen(it, shapePaint.fontSize, shapePaint.viewportHeight) } ?: 3.0
        if (!(mw > 0.0 && mh > 0.0)) return
        val units = if (attr("markerUnits")?.trim() == "userSpaceOnUse") 1.0 else shapePaint.strokeW
        // The bisector of the two directions at a corner, the one direction at an end (SVG 2, 13.7.4).
        val orient = attr("orient")?.trim()?.lowercase() ?: "0"
        val angle = when (orient) {
            "auto", "auto-start-reverse" -> {
                val a = v.inAngle; val b = v.outAngle
                val dir = when {
                    a != null && b != null -> {
                        var d = b - a
                        while (d > 180) d -= 360
                        while (d < -180) d += 360
                        a + d / 2
                    }
                    else -> a ?: b ?: 0.0
                }
                if (orient == "auto-start-reverse" && first) dir + 180.0 else dir
            }
            else -> orient.removeSuffix("deg").toDoubleOrNull() ?: 0.0
        }
        val vb = attr("viewBox")?.let { numbers(it) }?.takeIf { it.size >= 4 && it[2] > 0 && it[3] > 0 }
        val view = vb?.let { viewBoxFit(it, mw, mh, attr("preserveAspectRatio")).matrix } ?: KiteMatrix.IDENTITY
        val refX = attr("refX")?.toDoubleOrNull() ?: 0.0
        val refY = attr("refY")?.toDoubleOrNull() ?: 0.0
        val ref = view.transformPoint(refX, refY)
        val r = angle * kotlin.math.PI / 180.0
        val placed = compose(
            compose(
                compose(ctm, KiteMatrix(kotlin.math.cos(r), kotlin.math.sin(r), -kotlin.math.sin(r), kotlin.math.cos(r), v.x, v.y)),
                KiteMatrix.scaling(units, units),
            ),
            KiteMatrix.translation(-ref.first, -ref.second),
        )
        // The content inherits from the marker's ancestors, not from the shape (SVG 2, 13.7.2).
        val chain = generateSequence(marker.parent) { it.parent }.toList().reversed()
        var inherited = rootPaint.copy(patterns = shapePaint.patterns, maskDepth = shapePaint.maskDepth, filterDepth = shapePaint.filterDepth)
        for (a in chain) inherited = resolvePaint(a, inherited, container = true)
        val markerPaint = resolvePaint(marker, inherited, container = true)
            .copy(viewportWidth = vb?.get(2) ?: mw, viewportHeight = vb?.get(3) ?: mh, useTargets = shapePaint.useTargets + marker)
        val clip = clipsOverflow(marker)
        if (clip) canvas.pushClip(KitePath.Builder().apply { rectangle(0.0, 0.0, mw, mh) }.build(), placed, evenOdd = false)
        try {
            val content = compose(placed, view)
            for (c in marker.children) if (c is KiteXmlNode.Element) walk(c, content, markerPaint, canvas, load, depth + 1, stop)
        } finally {
            if (clip) canvas.popClip()
        }
    }

    /** Whether the viewport of a nested `<svg>`, a `<symbol>` or a `<marker>` clips, which `overflow` decides (SVG 2, 3.8). */
    internal fun clipsOverflow(el: KiteXmlNode.Element): Boolean {
        val overflow = styleOrAttr(el, "overflow")?.trim()?.lowercase()
        return overflow != "visible" && overflow != "auto"
    }

    /** Display removes the subtree; inherited visibility can be overridden below it. */
    internal fun isDisplayNone(el: KiteXmlNode.Element): Boolean =
        styleOrAttr(el, "display")?.trim() == "none"

    /**
     * A nested `<svg>` opens a new viewport (SVG 1.1, 7.9, #176): the box at its
     * x and y, width by height, clips what it holds, and its own viewBox maps
     * into that box. `overflow` visible or auto lets the content out of it. A zero width or height draws nothing. A percentage
     * resolves against its nearest containing viewport.
     */
    private fun drawNestedSvg(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        fun size(name: String, whole: Double): Double {
            val raw = el.attrs[name]?.trim() ?: return whole
            return parseLen(raw, paint.fontSize, whole)
        }
        val w = size("width", paint.viewportWidth)
        val h = size("height", paint.viewportHeight)
        if (w <= 0.0 || h <= 0.0) return
        val origin = compose(ctm, KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint)))
        val vb = (el.attrs["viewBox"] ?: el.attrs["viewbox"])?.let { numbers(it) }?.takeIf { it.size >= 4 && it[2] > 0 && it[3] > 0 }
        val inner = if (vb == null) origin
        else compose(origin, viewBoxFit(vb, w, h, el.attrs["preserveAspectRatio"] ?: el.attrs["preserveaspectratio"]).matrix)
        val innerPaint = paint.copy(viewportWidth = vb?.get(2) ?: w, viewportHeight = vb?.get(3) ?: h)
        val clip = clipsOverflow(el)
        if (clip) canvas.pushClip(KitePath.Builder().apply { rectangle(0.0, 0.0, w, h) }.build(), origin, evenOdd = false)
        try {
            for (c in el.children) if (c is KiteXmlNode.Element) walk(c, inner, innerPaint, canvas, load, depth + 1, stop)
        } finally {
            if (clip) canvas.popClip()
        }
    }

    /**
     * `<use href="#id">`: draw the referenced element again, offset by x/y.
     * The reference's own attributes still win over the ones inherited here.
     */
    private fun drawUse(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        val id = el.attrs["href"]?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() } ?: return
        val target = find(id, el) ?: return
        // SVG 2, 5.6: a use whose reference leads back to itself or to an ancestor in the instance
        // tree is in error and renders nothing, as browsers do. Without this a group that used itself
        // three times walked 3^15 groups before the depth limit stopped it (#991).
        if (refersBack(el, target, paint)) return
        val moved = compose(ctm, KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint)))
        val inner = paint.copy(useTargets = paint.useTargets + el + target)
        // <symbol> is invisible on its own but paints through <use> as a new viewport (SVG 1.1, 5.5
        // and 5.6; SVG 2, 5.6; #704): the use's width by height, 100% when absent, the symbol's
        // viewBox fitted into it by its preserveAspectRatio, clipped unless overflow is visible, and
        // the symbol's own presentation attributes inherited by its children.
        if (target.tag.lowercase() == "symbol") {
            fun size(name: String, whole: Double): Double = el.attrs[name]?.trim()?.let { parseLen(it, paint.fontSize, whole) } ?: whole
            val w = size("width", paint.viewportWidth)
            val h = size("height", paint.viewportHeight)
            if (!(w > 0.0 && h > 0.0) || !w.isFinite() || !h.isFinite()) return
            val vb = (target.attrs["viewBox"] ?: target.attrs["viewbox"])?.let { numbers(it) }?.takeIf { it.size >= 4 && it[2] > 0 && it[3] > 0 }
            val content = if (vb == null) moved
            else compose(moved, viewBoxFit(vb, w, h, target.attrs["preserveAspectRatio"] ?: target.attrs["preserveaspectratio"]).matrix)
            val symbolPaint = resolvePaint(target, inner, container = true)
                .copy(viewportWidth = vb?.get(2) ?: w, viewportHeight = vb?.get(3) ?: h)
            val clip = clipsOverflow(target)
            if (clip) canvas.pushClip(KitePath.Builder().apply { rectangle(0.0, 0.0, w, h) }.build(), moved, evenOdd = false)
            val links = canvas as? SvgLinkCanvas
            links?.reading?.enter(target, symbolPaint.visible, links.tiles > 0, instance = true)
            try {
                for (c in target.children) if (c is KiteXmlNode.Element) walk(c, content, symbolPaint, canvas, load, depth + 1, stop)
            } finally {
                links?.leave { null }
                if (clip) canvas.popClip()
            }
        } else {
            walk(target, moved, inner, canvas, load, depth + 1, stop)
        }
    }

    /**
     * Whether [target] is or holds [use], a use that the walk is inside, or the target of one: drawing
     * it would start again what is not done yet, as browsers read SVG 2, 5.6 (#1393).
     */
    internal fun refersBack(use: KiteXmlNode.Element, target: KiteXmlNode.Element, paint: Paint): Boolean =
        holds(target, use) || paint.useTargets.any { holds(target, it) }

    private fun holds(outer: KiteXmlNode.Element, inner: KiteXmlNode.Element): Boolean {
        var at: KiteXmlNode.Element? = inner
        while (at != null) {
            if (at === outer) return true
            at = at.parent
        }
        return false
    }

    /**
     * The caller's cancellation and the elements one render has walked, <use> instances included. A
     * valid chain of uses can still grow: ten uses of the previous group on each of seven levels draw
     * 10^7 shapes, so past [MAX_RENDER_ELEMENTS] the render stops with a warning and the page draws
     * what it has, as XPS's page budget does (#991).
     */
    internal class RenderBudget(private val outer: KiteCancellation?) : KiteCancellation {
        private var elements = 0
        private var spent = false

        fun take(): Boolean {
            if (++elements <= MAX_RENDER_ELEMENTS) return true
            if (!spent) {
                spent = true
                kiteWarn { "svg: more than $MAX_RENDER_ELEMENTS elements in one render; the rest is dropped" }
            }
            return false
        }

        override fun isCancelled(): Boolean = spent || outer?.isCancelled() == true
    }

    /** What an `<image>` or an `<feImage>` shows: [pixels], or the [drawing] of another SVG. One of the two is there. */
    internal class Picture(val pixels: KiteImageData?, val drawing: SvgImage?) {
        val width: Double get() = pixels?.width?.toDouble() ?: drawing!!.width
        val height: Double get() = pixels?.height?.toDouble() ?: drawing!!.height
    }

    private val drawingLock = KiteLock()

    /** The SVGs that the images of this one show, by their address. */
    private val drawings = HashMap<String, SvgImage>()

    /** The picture at [href]: one of the host, in a `data:` URL, or another file when [load] can read one. */
    internal fun pictureAt(href: String, load: ((String) -> ByteArray?)?): Picture? {
        images?.invoke(href)?.let { return Picture(it, null) }
        drawingLock.withLock { drawings[href] }?.let { return Picture(null, it) }
        val bytes = (if (KiteDataUrl.isDataUrl(href)) KiteDataUrl.decode(href)?.bytes else load?.invoke(href)) ?: return null
        KiteImageData.fromEncodedImage(bytes)?.let { return Picture(it, null) }
        val drawing = if (isSvg(bytes)) parse(bytes) else null
        if (drawing == null) return null
        drawingLock.withLock {
            // A script that writes a new picture for each frame does not keep them all.
            if (drawings.size >= MAX_DRAWINGS) drawings.clear()
            drawings[href] = drawing
        }
        return Picture(null, drawing)
    }

    /** `<image>`: a `data:` URI, or another file when the caller can load one. */
    private fun drawImage(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        if (!paint.visible) return
        val href = el.attrs["href"]?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val picture = pictureAt(href, load) ?: return
        // A missing, auto or unreadable size is auto: it takes the intrinsic size,
        // or the other side through the intrinsic aspect ratio (#263). An explicit
        // zero still disables rendering (SVG 2, 12.2, #177).
        val iw = picture.width
        val ih = picture.height
        val cssW = el.attrs["width"]?.let { imageSizeOrNull(it, paint.fontSize, paint.viewportWidth) }
        val cssH = el.attrs["height"]?.let { imageSizeOrNull(it, paint.fontSize, paint.viewportHeight) }
        val w = cssW ?: cssH?.let { if (ih > 0.0) it * iw / ih else iw } ?: iw
        val h = cssH ?: cssW?.let { if (iw > 0.0) it * ih / iw else ih } ?: ih
        val origin = compose(ctm, KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint)))
        val par = el.attrs["preserveAspectRatio"] ?: el.attrs["preserveaspectratio"]
        drawPicture(picture, w, h, par, origin, paint.opacity, paint.smoothImages, canvas, depth, stop)
    }

    /**
     * Draws [picture] in the box of [w] by [h] at the corner of [origin]. Its intrinsic size is its
     * viewBox, which preserveAspectRatio, [par], fits into the box: xMidYMid meet by default, none
     * stretches, slice covers and clips (SVG 1.1, 5.7 and 7.8; SVG 2, 12.2; #710).
     */
    private fun drawPicture(
        picture: Picture, w: Double, h: Double, par: String?, origin: KiteMatrix, opacity: Double, smooth: Boolean,
        canvas: KiteCanvas, depth: Int, stop: KiteCancellation?,
    ) {
        if (!(w > 0.0 && h > 0.0) || !w.isFinite() || !h.isFinite()) return
        val drawing = picture.drawing?.inBox(w, h)
        val iw = drawing?.width ?: picture.width
        val ih = drawing?.height ?: picture.height
        if (!(iw > 0.0 && ih > 0.0)) return
        val fit = viewBoxFit(doubleArrayOf(0.0, 0.0, iw, ih), w, h, par)
        val place = compose(origin, fit.matrix)
        if (fit.slice) canvas.pushClip(box(w, h), origin, evenOdd = false)
        try {
            if (drawing != null) {
                drawing.drawInside(canvas, place, opacity, depth, stop)
            } else {
                // The image's unit square has row 0 at v=1, and SVG's y grows down, so the
                // placement matrix flips y the way a y-down page does.
                val pixels = picture.pixels!!
                canvas.drawImage(pixels.withInterpolate(smooth && pixels.interpolate), compose(place, KiteMatrix(iw, 0.0, 0.0, -ih, 0.0, ih)), opacity)
            }
        } finally {
            if (fit.slice) canvas.popClip()
        }
    }

    /**
     * Draws this SVG as the picture of an `<image>` in another, in the secure static mode of SVG
     * Integration, 2.2.5: nothing moves, no script runs and no other file is read (#1399). Its
     * elements count in the budget of the render that it is a part of, and its levels go on from [depth]:
     * with levels of its own, two images inside each other overflowed the stack of a small thread (#1412).
     */
    private fun drawInside(canvas: KiteCanvas, ctm: KiteMatrix, opacity: Double, depth: Int, stop: KiteCancellation?) {
        // Its links and its words are not those of the image around it, for which it is one picture.
        if (canvas is SvgLinkCanvas) return canvas.fillPath(box(width, height), ctm, RgbColor.BLACK, evenOdd = false)
        if (depth >= MAX_DEPTH) return
        // An SVG clips what leaves it. One that is opaque in part needs a group, so that its shapes do not show each other.
        canvas.pushClip(box(width, height), ctm, evenOdd = false)
        if (opacity < 1.0) {
            canvas.beginTransparencyGroup(
                KiteRectangle(0.0, 0.0, width, height), ctm, isolated = true, knockout = false, alpha = opacity, blendMode = KiteBlendMode.Normal,
            )
        }
        try {
            render(canvas, ctm, loadResource = null, stop, depth + 1)
        } finally {
            if (opacity < 1.0) canvas.endTransparencyGroup()
            canvas.popClip()
        }
    }

    /** This SVG for a box of [w] by [h], which gives a side that neither the SVG nor its viewBox gives (CSS Images 3, 4.3). */
    private fun inBox(w: Double, h: Double): SvgImage {
        if (viewBox != null && viewBox[2] > 0 && viewBox[3] > 0) return this
        val mine = root.attrs["width"]?.let(::lenOrNull) ?: w
        val high = root.attrs["height"]?.let(::lenOrNull) ?: h
        return if (mine == width && high == height) this else SvgImage(root, mine, high, hasIntrinsicSize, viewBox)
    }

    private fun box(w: Double, h: Double): KitePath = KitePath.Builder().apply { rectangle(0.0, 0.0, w, h) }.build()

    /**
     * One laid-out run of `<text>`: its characters, paint and where it starts. [rotate]
     * turns the run about its start, in degrees clockwise, and only a single-character
     * run has one. [ids] are those of the tspans it is inside, outermost first (#523).
     */
    private class TextRun(
        val paint: Paint, val x: Double, val y: Double, val glyphs: List<TextGlyph>, val width: Double,
        val rotate: Double = 0.0, val ids: List<String> = emptyList(), val owner: KiteXmlNode.Element? = null,
    )

    /**
     * Lays out `<text>` and its nested `<tspan>`s as one stream of characters.
     * White space collapses across the whole element, so the one space before
     * a tspan survives and advances the pen (SVG 1.1, 10.15, #98).
     *
     * The x, y, dx, dy and rotate lists of an element give its n-th character its
     * own position, and the nearest element with a value for a character wins. A
     * rotate list repeats its last value (SVG 1.1, 10.4 and 10.5, #181). Each
     * absolute position starts a text chunk, which `text-anchor` aligns as one
     * piece (10.9.1). A nested tspan is laid out as a run of its own.
     */
    private fun layoutText(el: KiteXmlNode.Element, paint: Paint, depth: Int): List<TextRun> = runsOf(layoutChars(el, paint, depth))

    /** One addressable character of a `<text>`, with the element that holds it and where [layoutChars] put it. */
    internal class TextChar(
        val char: Char, val paint: Paint, val ids: List<String>, val onPath: TextPathPlace?, val owner: KiteXmlNode.Element,
    ) {
        var x: Double? = null
        var y: Double? = null
        var dx: Double? = null
        var dy: Double? = null
        var rotate: Double? = null
        var penX = 0.0
        var penY = 0.0
        var advance = 0.0
        var pathHidden = false
    }

    /** The characters of [layoutText] in order, each at its own place, which the text methods of the DOM ask for (#1377). */
    internal fun layoutChars(el: KiteXmlNode.Element, paint: Paint, depth: Int): List<TextChar> {
        val chars = ArrayList<TextChar>()
        var afterSpace = true
        fun collect(node: KiteXmlNode.Element, p: Paint, d: Int, ids: List<String>, onPath: TextPathPlace?) {
            if (d > MAX_DEPTH) return
            val first = chars.size
            for (child in node.children) when (child) {
                is KiteXmlNode.Comment -> Unit
                is KiteXmlNode.Text -> for (raw in child.text) {
                    val ch = if (raw == '\n' || raw == '\r' || raw == '\t') ' ' else raw
                    if (ch != ' ') { chars.add(TextChar(ch, p, ids, onPath, node)); afterSpace = false }
                    else if (!afterSpace) { chars.add(TextChar(' ', p, ids, onPath, node)); afterSpace = true }
                }
                is KiteXmlNode.Element -> {
                    val tag = child.tag.lowercase()
                    // An `a` in a text is a span of it (SVG 2, 11.1.1, #1398).
                    if (tag !in TEXT_PARTS && tag != "a" || isDisplayNone(child)) continue
                    val id = child.attrs["id"]?.takeIf { it.isNotEmpty() }
                    val childPaint = resolvePaint(child, p)
                    // A textPath sets its characters along a path (SVG 1.1, 10.13; #940); one inside another does not nest.
                    val place = if (tag == "textpath" && onPath == null) textPathPlace(child, childPaint) ?: onPath else onPath
                    collect(child, childPaint, d + 1, if (id == null) ids else ids + id, place)
                }
            }
            // An `a` has no x of its own, nor any other of these lists.
            if (node.tag.equals("a", ignoreCase = true)) return
            // The children ran first and hold the nearer values, so only gaps are filled.
            val own = chars.subList(first, chars.size)
            fun fill(values: List<Double>?, get: (TextChar) -> Double?, set: (TextChar, Double) -> Unit) {
                values?.forEachIndexed { i, v -> own.getOrNull(i)?.let { if (get(it) == null) set(it, v) } }
            }
            fill(lengthList(node.attrs["x"], p.fontSize, p.viewportWidth), { it.x }) { c, v -> c.x = v }
            fill(lengthList(node.attrs["y"], p.fontSize, p.viewportHeight), { it.y }) { c, v -> c.y = v }
            fill(lengthList(node.attrs["dx"], p.fontSize, p.viewportWidth), { it.dx }) { c, v -> c.dx = v }
            fill(lengthList(node.attrs["dy"], p.fontSize, p.viewportHeight), { it.dy }) { c, v -> c.dy = v }
            node.attrs["rotate"]?.let { numbers(it) }?.takeIf { it.isNotEmpty() }?.let { angles ->
                fill(List(own.size) { angles[minOf(it, angles.lastIndex)] }, { it.rotate }) { c, v -> c.rotate = v }
            }
        }
        collect(el, paint, depth, emptyList(), null)
        if (chars.lastOrNull()?.char == ' ') chars.removeAt(chars.lastIndex)

        var penX = 0.0
        var penY = 0.0
        var k0 = 0
        while (k0 < chars.size) {
            val c = chars[k0]
            val place = c.onPath
            if (place == null) {
                c.x?.let { penX = it }
                c.y?.let { penY = it }
                penX += c.dx ?: 0.0
                penY += c.dy ?: 0.0
                c.penX = penX
                c.penY = penY
                c.advance = SvgText.advance(c.char, c.paint.fontSpec, c.paint.fontSize)
                penX += c.advance
                k0++
                continue
            }
            // The characters of one textPath: each one's midpoint at its distance along the path from
            // startOffset, text-anchor working on that distance, and turned to the tangent there. One
            // whose midpoint lies off the path is not drawn (SVG 1.1, 10.13.3).
            var k1 = k0
            while (k1 < chars.size && chars[k1].onPath === place) k1++
            var along = 0.0
            for (k in k0 until k1) {
                val ch = chars[k]
                along += ch.dx ?: 0.0
                ch.advance = SvgText.advance(ch.char, ch.paint.fontSpec, ch.paint.fontSize)
                ch.penX = along
                along += ch.advance
            }
            val shift = place.start + SvgText.anchorShift(c.paint.textAnchor, along)
            for (k in k0 until k1) {
                val ch = chars[k]
                val mid = shift + ch.penX + ch.advance / 2
                val at = place.path.at(mid)
                if (at == null) { ch.pathHidden = true; continue }
                val (px, py, angle) = at
                val r = angle * PI / 180.0
                ch.penX = px - cos(r) * ch.advance / 2
                ch.penY = py - sin(r) * ch.advance / 2
                ch.rotate = angle
                ch.x = ch.penX
                ch.y = ch.penY
            }
            // The text after it goes on where the path's text ends.
            place.path.at(shift + along)?.let { (ex, ey, _) -> penX = ex; penY = ey } ?: run { val e = place.path.end(); penX = e.first; penY = e.second }
            k0 = k1
        }
        // text-anchor moves each chunk by its own advance, as the chunk's first character asks.
        var chunk = 0
        while (chunk < chars.size) {
            if (chars[chunk].onPath != null) { chunk++; continue }
            var end = chunk + 1
            while (end < chars.size && chars[end].onPath == null && chars[end].x == null && chars[end].y == null) end++
            val last = chars[end - 1]
            val shift = SvgText.anchorShift(chars[chunk].paint.textAnchor, last.penX + last.advance - chars[chunk].penX)
            for (k in chunk until end) chars[k].penX += shift
            chunk = end
        }
        return chars
    }

    private fun runsOf(chars: List<TextChar>): List<TextRun> {
        val runs = ArrayList<TextRun>()
        var i = 0
        while (i < chars.size) {
            val c = chars[i]
            val rotate = c.rotate ?: 0.0
            var j = i + 1
            // A run goes on while nothing moves its next character away from the pen.
            while (j < chars.size && rotate == 0.0 && chars[j].paint === c.paint && chars[j].ids == c.ids &&
                chars[j].x == null && chars[j].y == null && (chars[j].dx ?: 0.0) == 0.0 &&
                (chars[j].dy ?: 0.0) == 0.0 && (chars[j].rotate ?: 0.0) == 0.0
            ) j++
            val text = buildString { for (k in i until j) append(chars[k].char) }
            // A space with a place of its own draws nothing, and yet it parts two words of the text.
            if (!c.pathHidden) {
                val glyphs = SvgText.glyphs(text, c.paint.fontSpec)
                runs.add(TextRun(c.paint, c.penX, c.penY, glyphs, SvgText.width(glyphs, c.paint.fontSize), rotate, c.ids, c.owner))
            }
            i = j
        }
        return runs
    }

    /**
     * A path flattened to a polyline, measured along its length, for `textPath` (#940): [at] gives
     * the point at a distance and the direction there in degrees, or null off the path.
     */
    internal class MeasuredPath(private val xs: DoubleArray, private val ys: DoubleArray) {
        private val lengths = DoubleArray(xs.size).also { l -> for (i in 1 until xs.size) l[i] = l[i - 1] + kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]) }
        val length: Double get() = lengths.lastOrNull() ?: 0.0

        fun at(distance: Double): Triple<Double, Double, Double>? {
            if (xs.size < 2 || distance < 0.0 || distance > length) return null
            var i = 1
            while (i < lengths.lastIndex && lengths[i] < distance) i++
            val seg = lengths[i] - lengths[i - 1]
            val t = if (seg > 0.0) (distance - lengths[i - 1]) / seg else 0.0
            val angle = kotlin.math.atan2(ys[i] - ys[i - 1], xs[i] - xs[i - 1]) * 180.0 / PI
            return Triple(xs[i - 1] + (xs[i] - xs[i - 1]) * t, ys[i - 1] + (ys[i] - ys[i - 1]) * t, angle)
        }

        fun end(): Pair<Double, Double> = (xs.lastOrNull() ?: 0.0) to (ys.lastOrNull() ?: 0.0)

        companion object {
            /** [path]'s first subpath and those after it as one line, each curve in 32 steps. */
            fun of(path: KitePath): MeasuredPath {
                val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
                var cx = 0.0; var cy = 0.0; var sx = 0.0; var sy = 0.0
                fun add(x: Double, y: Double) { xs += x; ys += y; cx = x; cy = y }
                for (seg in path.segments) when (seg) {
                    is KitePath.Segment.MoveTo -> { if (xs.isEmpty()) add(seg.x, seg.y) else { cx = seg.x; cy = seg.y }; sx = seg.x; sy = seg.y }
                    is KitePath.Segment.LineTo -> add(seg.x, seg.y)
                    is KitePath.Segment.CurveTo -> {
                        val x0 = cx; val y0 = cy
                        for (k in 1..32) {
                            val t = k / 32.0; val u = 1 - t
                            add(u * u * u * x0 + 3 * u * u * t * seg.x1 + 3 * u * t * t * seg.x2 + t * t * t * seg.x3,
                                u * u * u * y0 + 3 * u * u * t * seg.y1 + 3 * u * t * t * seg.y2 + t * t * t * seg.y3)
                        }
                    }
                    is KitePath.Segment.QuadTo -> {
                        val x0 = cx; val y0 = cy
                        for (k in 1..32) {
                            val t = k / 32.0; val u = 1 - t
                            add(u * u * x0 + 2 * u * t * seg.x1 + t * t * seg.x2, u * u * y0 + 2 * u * t * seg.y1 + t * t * seg.y2)
                        }
                    }
                    KitePath.Segment.Close -> add(sx, sy)
                }
                return MeasuredPath(xs.toDoubleArray(), ys.toDoubleArray())
            }
        }
    }

    /** Where a textPath sets its characters: its measured path and the startOffset along it. */
    internal class TextPathPlace(val path: MeasuredPath, val start: Double)

    /** The place that the textPath [el] names, by `href`, `xlink:href` or SVG 2's `path`, or null when it names none. */
    private fun textPathPlace(el: KiteXmlNode.Element, paint: Paint): TextPathPlace? {
        val shape = el.attrs["path"]?.let { parsePath(it) }
            ?: (el.attrs["href"] ?: el.attrs["xlink:href"])?.trim()?.removePrefix("#")?.let { find(it, el) }?.let { target ->
                // The referenced element's own transform applies to the path (SVG 1.1, 10.13.1).
                val d = shapeOf(target, paint) ?: return null
                transformOf(target, resolvePaint(target, paint), 0)?.let { transformPath(d, it) } ?: d
            }
            ?: return null
        val measured = MeasuredPath.of(shape)
        val offset = el.attrs["startOffset"] ?: el.attrs["startoffset"]
        val start = offset?.trim()?.let { if (it.endsWith('%')) (it.removeSuffix("%").toDoubleOrNull() ?: 0.0) / 100.0 * measured.length else parseLen(it, paint.fontSize, measured.length) } ?: 0.0
        return TextPathPlace(measured, start)
    }

    /** Turns a run by its own rotation about its start, or the identity. */
    private fun turnOf(run: TextRun): KiteMatrix {
        if (run.rotate == 0.0) return KiteMatrix.IDENTITY
        val th = run.rotate * PI / 180.0
        val rot = KiteMatrix(cos(th), sin(th), -sin(th), cos(th), 0.0, 0.0)
        return compose(KiteMatrix.translation(run.x, run.y), compose(rot, KiteMatrix.translation(-run.x, -run.y)))
    }

    private fun drawText(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        if (depth > MAX_DEPTH) return
        // A link pass notes the tspans with an id around the runs they hold, as it does elements (#523).
        val links = canvas as? SvgLinkCanvas
        var linked: KiteXmlNode.Element? = null
        var before: TextRun? = null
        for (run in layoutText(el, paint, depth)) {
            if (!run.paint.visible) continue
            if (links != null) {
                // The runs of one `a` that go on along a line are one area, and those on another line are an area each.
                val link = linkOf(run, el)
                val goesOn = before?.let { it.rotate == 0.0 && run.rotate == 0.0 && it.y == run.y && abs(it.x + it.width - run.x) <= run.paint.fontSize } == true
                if (link !== linked || !goesOn) {
                    if (linked != null) links.close()
                    link?.let { links.open(it.attrs["href"]?.trim(), null) }
                    linked = link
                }
                before = run
            }
            if (links == null && run.glyphs.all { it.text.isBlank() }) continue
            if (links != null) for (id in run.ids) links.open(null, id)
            val spans = if (links != null && run.owner != null) links.reading.enterSpans(el, run.owner, links.tiles > 0) else 0
            // Text space is y-up; SVG is y-down, so the run is flipped in place.
            val toUser = compose(turnOf(run), KiteMatrix(1.0, 0.0, 0.0, -1.0, run.x, run.y))
            val p = run.paint
            val plainFill = p.fill != null && p.fillRef == null
            val stroked = p.strokeW > 0.0 && (p.stroke != null || p.strokeRef != null)
            fun glyphs(color: RgbColor, alpha: Double) = canvas.drawGlyphs(
                run.glyphs, p.fontSize, unitsPerEm = 1000, hasOutlines = false,
                fontSpec = p.fontSpec, textToDevice = compose(ctm, toUser), color = color, alpha = alpha,
            )
            if (plainFill) glyphs(p.fill!!, p.opacity * p.fillOpacity * p.fillAlpha)
            if (p.fillRef != null || stroked) {
                // A paint server fill and a stroke need the outline of the text, which the host face gives.
                val outline = runOutline(run, canvas)
                when {
                    outline != null -> paintShape(
                        transformPath(outline, toUser), ctm,
                        if (plainFill) p.copy(fill = null, fillRef = null) else p, canvas, load = load, depth = depth, stop = stop,
                    )
                    // The text of the image has these words from the fill already.
                    links != null && plainFill -> {}
                    // With no outline, the text paints filled, as a stroked PDF run does.
                    stroked -> glyphs(p.stroke ?: p.current, p.opacity * p.strokeOpacity * p.strokeAlpha)
                    else -> glyphs(p.fill ?: RgbColor.BLACK, p.opacity * p.fillOpacity * p.fillAlpha)
                }
            }
            repeat(spans) { links?.reading?.leave() }
            if (links != null) repeat(run.ids.size) { links.close() }
        }
        if (linked != null) links?.close()
    }

    /** The innermost `a` with an address around [run] inside [text], or null. */
    private fun linkOf(run: TextRun, text: KiteXmlNode.Element): KiteXmlNode.Element? =
        generateSequence(run.owner) { it.parent }.takeWhile { it !== text }
            .firstOrNull { it.tag.equals("a", ignoreCase = true) && !it.attrs["href"].isNullOrBlank() }

    /**
     * The outline of [run] in text space, y up from the start of its baseline, from the host
     * face [canvas] draws it in. Null when the canvas has no outlines for that face.
     */
    private fun runOutline(run: TextRun, canvas: KiteCanvas): KitePath? {
        if (!canvas.resolvesGlyphOutlines) return null
        val size = run.paint.fontSize
        val b = KitePath.Builder()
        var pen = 0.0
        for (glyph in run.glyphs) {
            if (glyph.text.isNotBlank()) {
                val outline = canvas.hostGlyphOutline(glyph.text, run.paint.fontSpec) ?: return null
                for (seg in transformPath(outline, KiteMatrix(size / 1000, 0.0, 0.0, size / 1000, pen, 0.0)).segments) when (seg) {
                    is KitePath.Segment.MoveTo -> b.moveTo(seg.x, seg.y)
                    is KitePath.Segment.LineTo -> b.lineTo(seg.x, seg.y)
                    is KitePath.Segment.CurveTo -> b.curveTo(seg.x1, seg.y1, seg.x2, seg.y2, seg.x3, seg.y3)
                    is KitePath.Segment.QuadTo -> b.quadTo(seg.x1, seg.y1, seg.x2, seg.y2)
                    KitePath.Segment.Close -> b.close()
                }
            }
            pen += glyph.advanceWidth * size / 1000 + glyph.advanceAdjust
        }
        return b.build()
    }

    /** A clip path's region: [path] under [evenOdd] or the nonzero rule. */
    internal class ClipRegion(val path: KitePath, val evenOdd: Boolean)

    /** The clip path an element's `clip-path="url(#id)"` names, already in device space. */
    internal fun clipPathOf(el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint): ClipRegion? {
        val id = urlRef(styleOrAttr(el, "clip-path")) ?: return null
        val def = find(id, el) ?: return null
        if (def.tag.lowercase() != "clippath") return null
        // objectBoundingBox units map the clip's 0..1 box onto the element's own
        // bounds (SVG 1.1, 14.3.5, #174). With no area there is nothing to show.
        var clipCtm = ctm
        if ((def.attrs["clipPathUnits"] ?: def.attrs["clippathunits"])?.trim() == "objectBoundingBox") {
            val b = boundsOfElement(el, paint, 0) ?: return ClipRegion(KitePath(emptyList()), false)
            clipCtm = compose(ctm, KiteMatrix(b[2] - b[0], 0.0, 0.0, b[3] - b[1], b[0], b[1]))
        }
        // The clip path's own transform maps its coordinate system (SVG 1.1, 14.3.5; CSS Masking 1,
        // 6.1), inside the bounding box units, before each child's (#727).
        // This adds a user-space transform, not a viewport. Percentages inside
        // clip content still use the viewport's extent (SVG 2, 8.11, #177).
        val clipPaint = clipPaintOf(def, paint)
        transformOf(def, clipPaint, 0)?.let { clipCtm = compose(clipCtm, it) }
        // CSS Masking 1, 6.1 and 6.2: each child is a region under its own clip-rule, an inherited
        // property, and the clip path is the union of the regions (#731).
        val defRule = styleOrAttr(def, "clip-rule")
        val regions = ArrayList<ClipRegion>()
        for (c in def.children) {
            if (c !is KiteXmlNode.Element) continue
            val childPaint = resolvePaint(c, clipPaint)
            val m = compose(clipCtm, transformOf(c, childPaint, 0) ?: KiteMatrix.IDENTITY)
            val evenOdd = (styleOrAttr(c, "clip-rule") ?: defRule)?.trim()?.lowercase() == "evenodd"
            for (part in clipShapesOf(c, m, childPaint)) regions += ClipRegion(part, evenOdd)
        }
        // A clip path that yields no geometry clips everything away rather than
        // nothing, so content can never flood past a clip it was given (#175).
        if (regions.isEmpty()) return ClipRegion(KitePath(emptyList()), false)
        if (regions.size == 1) return regions[0]
        return ClipRegion(ClipUnion.of(regions.map { it.path to it.evenOdd }), evenOdd = false)
    }

    /**
     * The paint a `<clipPath>` gives its children. They inherit from the clip path's
     * own ancestors, not from the element that uses it (SVG 1.1, 14.3.5, #269).
     * Percentages keep [user]'s viewport, and the limits on nesting count on from it.
     */
    private fun clipPaintOf(def: KiteXmlNode.Element, user: Paint): Paint {
        val chain = generateSequence(def) { it.parent }.take(MAX_DEPTH).toList().asReversed()
        var p = Paint(
            viewport = user.viewport, viewportWidth = user.viewportWidth, viewportHeight = user.viewportHeight,
            patterns = user.patterns, maskDepth = user.maskDepth, filterDepth = user.filterDepth,
        )
        for (e in chain) p = resolvePaint(e, p, container = true)
        return p
    }

    /** The device-space geometry one child of a `<clipPath>` contributes under [m]. */
    private fun clipShapesOf(c: KiteXmlNode.Element, m: KiteMatrix, paint: Paint): List<KitePath> = when (c.tag.lowercase()) {
        // A use contributes the shape it references, moved by its x and y (#175).
        "use" -> {
            val target = c.attrs["href"]?.trim()?.removePrefix("#")?.let { find(it, c) }
            val targetPaint = target?.let { resolvePaint(it, paint) }
            val shape = targetPaint?.let { shapeOf(target, it) }
            if (targetPaint == null || shape == null) {
                emptyList()
            } else {
                val moved = compose(
                    compose(m, KiteMatrix.translation(num(c, "x", paint), num(c, "y", paint))),
                    transformOf(target, targetPaint, 0) ?: KiteMatrix.IDENTITY,
                )
                listOf(transformPath(shape, moved))
            }
        }
        // Text has no outlines here, so each run clips to its em box, the same
        // stand-in PDF text clipping uses for a font it has no outlines for.
        "text" -> layoutText(c, paint, 0).map { run ->
            val fs = run.paint.fontSize
            transformPath(KitePath.Builder().apply { rectangle(run.x, run.y - 0.8 * fs, run.width, fs) }.build(), compose(m, turnOf(run)))
        }
        else -> shapeOf(c, paint)?.let { listOf(transformPath(it, m)) } ?: emptyList()
    }

    /** [minX, minY, maxX, maxY] of [el] in its own user space: a shape's, or its children's for a group. */
    private fun boundsOfElement(el: KiteXmlNode.Element, paint: Paint, depth: Int, budget: IntArray = intArrayOf(MAX_RENDER_ELEMENTS)): DoubleArray? {
        if (depth > MAX_DEPTH || --budget[0] < 0) return null
        shapeOf(el, paint)?.let { return boundsOf(it) }
        val children = when (el.tag.lowercase()) {
            "g", "svg", "a", "symbol" -> el.children.filterIsInstance<KiteXmlNode.Element>()
            "switch" -> listOfNotNull(firstPassingChild(el))
            "use" -> {
                val target = el.attrs["href"]?.trim()?.removePrefix("#")?.let { find(it, el) } ?: return null
                if (refersBack(el, target, paint)) return null
                val targetPaint = resolvePaint(target, paint).copy(useTargets = paint.useTargets + el + target)
                val tb = boundsOfElement(target, targetPaint, depth + 1, budget) ?: return null
                val moved = KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint))
                return mapBounds(tb, transformOf(target, targetPaint, depth + 1)?.let { compose(moved, it) } ?: moved)
            }
            else -> return null
        }
        var acc: DoubleArray? = null
        for (c in children) {
            val childPaint = resolvePaint(c, paint)
            val cb = boundsOfElement(c, childPaint, depth + 1, budget)
                ?.let { b -> transformOf(c, childPaint, depth + 1)?.let { mapBounds(b, it) } ?: b } ?: continue
            val a = acc
            acc = if (a == null) cb else doubleArrayOf(minOf(a[0], cb[0]), minOf(a[1], cb[1]), maxOf(a[2], cb[2]), maxOf(a[3], cb[3]))
        }
        return acc
    }

    /** The value of [name] that [el] has, with `inherit` followed up the tree. Null for none and for the other keywords of every property. */
    private fun givenOf(el: KiteXmlNode.Element, name: String): String? {
        var at: KiteXmlNode.Element = el
        while (true) {
            val value = styleOrAttr(at, name) ?: return null
            if (!value.equals("inherit", ignoreCase = true)) return value.takeUnless { it.lowercase() in CssTransform.WIDE }
            at = at.parent ?: return null
        }
    }

    /**
     * The matrix that [el] has of its own, or null for none: `translate`, `rotate`, `scale` and `transform`
     * in this order, around `transform-origin` in the `transform-box` (CSS Transforms 1, 3 and 6, and 2, 9;
     * #1344). Each of them may come from a style (#182). [paint] is that of [el]. [attribute] is where a
     * gradient or a pattern keeps its `transform`. The renderer, the clip paths, [SvgGeometry] and the frames
     * of an animation all ask here.
     */
    internal fun transformOf(el: KiteXmlNode.Element, paint: Paint, depth: Int, attribute: String = "transform"): KiteMatrix? {
        var from = el
        while (styleOrAttr(from, "transform").equals("inherit", ignoreCase = true)) from = from.parent ?: break
        val declared = styleOrAttr(from, SvgStyles.DECLARED_TRANSFORM)?.takeUnless { it.lowercase() in CssTransform.WIDE }
            ?.let { CssTransform.parse(it, paint.fontSize) }
        val list = declared ?: (if (attribute == "transform") styleOrAttr(from, attribute) else el.attrs[attribute.lowercase()] ?: el.attrs[attribute])
            ?.takeUnless { it.lowercase() in CssTransform.WIDE }?.let { CssTransform.parse(it, paint.fontSize, lenient = true) }
        val before = SEPARATE.mapNotNull { name -> givenOf(el, name)?.let { CssTransform.property(name, it, paint.fontSize) } }
        if (list == null && before.isEmpty()) return null
        val placed = givenOf(el, "transform-origin")
        // The outermost svg turns as a box of the page when a style says so. Its attribute stays inside the viewBox.
        val plain = before.isEmpty() && placed == null && givenOf(el, "transform-box") in VIEW_BOX && (el !== root || declared == null)
        if (plain && list.orEmpty().none { it.x.percent != 0.0 || it.y.percent != 0.0 }) return CssTransform.matrixOf(list.orEmpty(), 0.0, 0.0)
        val box = transformBox(el, paint, depth)
        var m = KiteMatrix.IDENTITY
        for (part in before) m = m.concat(CssTransform.matrixOf(part, box.width, box.height))
        m = m.concat(CssTransform.matrixOf(list.orEmpty(), box.width, box.height))
        val origin = placed?.let { CssTransform.origin(it, paint.fontSize) } ?: if (el === root) CssTransform.CENTRE else null
        return CssTransform.around(m, origin, box).let { if (el === root) insideViewBox(it) else it }
    }

    /** [m], a matrix of the outermost svg as a box of the page, as one inside its viewBox (CSS Transforms 1, 6). */
    private fun insideViewBox(m: KiteMatrix): KiteMatrix {
        val fit = rootFit() ?: return m
        return (fit.invert() ?: return m).concat(m).concat(fit)
    }

    /** The way back from [insideViewBox]. */
    internal fun outsideViewBox(m: KiteMatrix): KiteMatrix {
        val fit = rootFit() ?: return m
        return fit.concat(m).concat(fit.invert() ?: return m)
    }

    private fun rootFit(): KiteMatrix? = viewBox?.takeIf { it[2] > 0 && it[3] > 0 }
        ?.let { viewBoxFit(it, width, height, root.attrs["preserveAspectRatio"] ?: root.attrs["preserveaspectratio"]).matrix }

    /** What the percentages and the origin of a transform of [el] count from: its viewport, or its own box by `transform-box` (CSS Transforms 1, 5). */
    internal fun transformBox(el: KiteXmlNode.Element, paint: Paint, depth: Int): SvgBox {
        if (el === root) return SvgBox(0.0, 0.0, width, height)
        val own = when (givenOf(el, "transform-box")) {
            "fill-box", "content-box" -> ownBox(el, paint, depth, stroke = false)
            "stroke-box", "border-box" -> ownBox(el, paint, depth, stroke = true)
            else -> return SvgBox(0.0, 0.0, paint.viewportWidth, paint.viewportHeight)
        } ?: return SvgBox(0.0, 0.0, 0.0, 0.0)
        return SvgBox(own[0], own[1], own[2] - own[0], own[3] - own[1])
    }

    private data class BoxKey(val el: KiteXmlNode.Element, val paint: Paint, val stroke: Boolean)

    /** The boxes that transforms turn around. A group in a group asks for the same ones again and again. */
    private val ownBoxes = HashMap<BoxKey, DoubleArray?>()
    private val boxLock = KiteLock()

    /** How many more elements the boxes may take, so that a few uses of uses do not hold up a page. */
    private var boxWork = MAX_BOX_ELEMENTS

    /** Whether a transform turned around the content of its element, so that a change of the content moves it. */
    internal val measuresContent: Boolean get() = boxLock.withLock { ownBoxes.isNotEmpty() }

    /** Measures again, after the tree changed. */
    internal fun forgetBoxes(): Unit = boxLock.withLock {
        ownBoxes.clear()
        boxWork = MAX_BOX_ELEMENTS
    }

    private fun ownBox(el: KiteXmlNode.Element, paint: Paint, depth: Int, stroke: Boolean): DoubleArray? {
        val key = BoxKey(el, paint.copy(viewport = KiteMatrix.IDENTITY), stroke)
        val left = boxLock.withLock {
            if (key in ownBoxes) return ownBoxes[key]
            boxWork
        }
        if (left <= 0) return null
        val (box, work) = SvgGeometry.contentBox(this, el, paint, depth, stroke, minOf(left, MAX_RENDER_ELEMENTS))
        boxLock.withLock {
            ownBoxes[key] = box
            boxWork -= work
        }
        return box
    }

    /** The box around [b] after [t] moves its four corners. */
    private fun mapBounds(b: DoubleArray, t: KiteMatrix): DoubleArray {
        val xs = DoubleArray(4)
        val ys = DoubleArray(4)
        for ((i, x) in doubleArrayOf(b[0], b[2], b[0], b[2]).withIndex()) {
            val y = if (i < 2) b[1] else b[3]
            xs[i] = t.a * x + t.c * y + t.e
            ys[i] = t.b * x + t.d * y + t.f
        }
        return doubleArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /**
     * The one child a `<switch>` renders: the first whose conditional attributes
     * all pass (SVG 1.1, 5.9, #173). This renderer supports no extensions and no
     * foreign objects, so a child that needs either fails and the fallback after
     * it draws. SVG 2 dropped `requiredFeatures`, so it always passes, as in
     * browsers. With no user locale to ask, English is the system language.
     */
    internal fun firstPassingChild(sw: KiteXmlNode.Element): KiteXmlNode.Element? {
        for (c in sw.children) {
            if (c !is KiteXmlNode.Element) continue
            val tag = c.tag.lowercase()
            if (tag !in RENDERABLE || tag == "foreignobject") continue
            fun attr(name: String) = c.attrs[name] ?: c.attrs[name.lowercase()]
            if (attr("requiredExtensions") != null) continue
            val languages = attr("systemLanguage")
            if (languages != null && languages.split(',').none { it.trim().lowercase().substringBefore('-') == "en" }) continue
            return c
        }
        return null
    }

    /** Where a shape or an image that paints nothing is, under [ctm], or null for any other element. */
    private fun areaOf(el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint): KiteRectangle? {
        val image = el.tag.equals("image", ignoreCase = true)
        val box = (if (image) boundsOf(rect(el.attrs, paint)) else shapeOf(el, paint)?.let(::boundsOf)) ?: return null
        return mapBounds(box, ctm).let { KiteRectangle(it[0], it[1], it[2], it[3]) }
    }

    /** The geometry of one shape element, in its own user coordinates. */
    internal fun shapeOf(el: KiteXmlNode.Element, paint: Paint): KitePath? = when (el.tag.lowercase()) {
        "path" -> el.attrs["d"]?.let { parsePath(it) }
        "rect" -> rect(el.attrs, paint)
        "circle" -> ellipse(num(el, "cx", paint), num(el, "cy", paint), num(el, "r", paint), num(el, "r", paint))
        "ellipse" -> ellipse(el, paint)
        "polygon" -> el.attrs["points"]?.let { polyline(it, close = true) }
        "polyline" -> el.attrs["points"]?.let { polyline(it, close = false) }
        else -> null
    }

    private fun paintShape(
        path: KitePath, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas, fills: Boolean = true,
        // Without defaults, since a caller that leaves them out would draw pattern tiles past the budget.
        load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ) {
        if (!paint.visible || path.segments.isEmpty()) return
        // A line has no area to fill. Its stroke is none unless it has one, like any shape's (SVG 2, 13.5.1).
        if (fills) {
            val gradient = paint.fillRef?.let { gradientFor(it, path, paint) }
            val pattern = if (gradient == null) paint.fillRef?.let { patternFor(it, path, paint) } else null
            if (gradient != null) {
                paintGradient(gradient.first, gradient.second, path, ctm, paint.opacity * paint.fillOpacity, canvas, paint.evenOdd)
            } else if (pattern != null) {
                paintPattern(pattern, path, paint.evenOdd, ctm, paint.opacity * paint.fillOpacity, paint, canvas, load, depth, stop)
            } else {
                paint.fill?.let {
                    canvas.fillPath(path, ctm, it, paint.evenOdd, paint.opacity * paint.fillOpacity * paint.fillAlpha, KiteBlendMode.Normal)
                }
            }
        }
        // SVG 1.1, 11.4: a stroke width of 0 paints no stroke. The canvas would draw the PDF
        // hairline for it, one device pixel wide (#292).
        if (paint.strokeW <= 0.0) return
        // A gradient stroke fills the outline of the stroke. Its bounding box units are those
        // of the shape's own geometry (SVG 1.1, 7.11), so the gradient maps as for the fill.
        val strokeGradient = paint.strokeRef?.let { gradientFor(it, path, paint) }
        // A pattern stroke fills the outline of the stroke too, with the shape's bounding box.
        val strokePattern = if (strokeGradient == null) paint.strokeRef?.let { patternFor(it, path, paint) } else null
        if (strokeGradient != null || strokePattern != null) {
            val scale = sqrt(ctm.a * ctm.a + ctm.b * ctm.b + ctm.c * ctm.c + ctm.d * ctm.d)
            val outline = path.strokeOutline(
                pdfStrokeStyle(paint.strokeW, paint.lineCap, paint.lineJoin, paint.miterLimit, paint.dash, paint.dashPhase),
                // Fine enough for a file, which a reader enlarges: a tenth of a pixel at 7 times the size (#1412).
                tolerance = if (scale > 0.0) 0.02 / scale else 0.01,
            )
            if (outline.isEmpty()) return
            if (strokeGradient != null) {
                paintGradient(strokeGradient.first, strokeGradient.second, outline, ctm, paint.opacity * paint.strokeOpacity, canvas)
            } else if (strokePattern != null) {
                paintPattern(strokePattern, outline, false, ctm, paint.opacity * paint.strokeOpacity, paint, canvas, load, depth, stop)
            }
            return
        }
        val middle = paint.strokeRef?.let { strokeColorOf(it, paint) }
        (middle ?: paint.stroke)?.let {
            canvas.strokePath(
                path, ctm, it, paint.strokeW, paint.opacity * paint.strokeOpacity * (if (middle == null) paint.strokeAlpha else 1.0), KiteBlendMode.Normal,
                dashArray = paint.dash, dashPhase = paint.dashPhase,
                lineCap = paint.lineCap, lineJoin = paint.lineJoin, miterLimit = paint.miterLimit,
            )
        }
    }

    /**
     * Fills [region], a path in user space under [ctm], with the gradient [g], whose
     * space maps to user space by [local]. The spread method continues the gradient over
     * the whole region (SVG 1.1, 13.2.2), and the opacity of the stops fades it through a
     * luminosity soft mask of their alphas (13.2.4). A gradient transform without an
     * inverse paints nothing.
     */
    private fun paintGradient(
        g: SvgGradient.Parsed, local: KiteMatrix, region: KitePath, ctm: KiteMatrix, alpha: Double, canvas: KiteCanvas,
        evenOdd: Boolean = false,
    ) {
        if (evenOdd) {
            // fillShading fills by the nonzero rule, so the even-odd rule goes in a clip (SVG 2, 13.4.2;
            // #1346). The box filled in it is larger than the shape, so the clip alone makes the edge.
            val b = boundsOf(region) ?: return
            val w = b[2] - b[0]
            val h = b[3] - b[1]
            canvas.pushClip(region, ctm, evenOdd = true)
            try {
                val box = KitePath.Builder().apply { rectangle(b[0] - w / 8, b[1] - h / 8, w * 1.25, h * 1.25) }.build()
                paintGradient(g, local, box, ctm, alpha, canvas)
            } finally {
                canvas.popClip()
            }
            return
        }
        val inverse = local.invert() ?: return
        // The canvas maps the fill region by the gradient's matrix, so the region goes in gradient space.
        val inGradient = transformPath(region, inverse)
        val gradientCtm = compose(ctm, local)
        val b = boundsOf(inGradient) ?: return
        val box = KiteRectangle(b[0], b[1], b[2], b[3])
        val shading = g.shading.spreadOver(g.spread, box)
        val opacity = g.opacity?.spreadOver(g.spread, box)
        if (opacity == null) {
            canvas.fillShading(shading, gradientCtm, inGradient, alpha, KiteBlendMode.Normal)
            return
        }
        canvas.applySoftMask(
            SoftMask.Kind.Luminosity, box, gradientCtm,
            render = { canvas.fillShading(shading, gradientCtm, inGradient, alpha, KiteBlendMode.Normal) },
            renderMask = { it.fillShading(opacity, gradientCtm, inGradient) },
        )
    }

    /**
     * A `<pattern>` paint server, its `href` chain resolved (SVG 1.1, 13.3): the element whose
     * children draw, the tile in pattern space, the map from pattern space to the shape's user
     * space, and the map from content to the tile, whose origin is the tile's top-left corner.
     */
    private class PatternTile(
        /** The pattern that the shape names, which its href chain may complete. */
        val def: KiteXmlNode.Element,
        val content: KiteXmlNode.Element,
        val x: Double, val y: Double, val w: Double, val h: Double,
        val toUser: KiteMatrix,
        val contentMatrix: KiteMatrix,
    )

    /**
     * The tile that [server] gives a shape of outline [path], or null when it is no pattern.
     */
    private fun patternFor(server: KiteXmlNode.Element, path: KitePath, paint: Paint): PatternTile? {
        // Attributes and children a pattern lacks come from the one its href names (SVG 1.1, 13.3).
        val chain = ArrayList<KiteXmlNode.Element>()
        var def: KiteXmlNode.Element? = server
        while (def != null && def.tag.lowercase() == "pattern" && chain.size < MAX_HREF_CHAIN && def !in chain) {
            chain += def
            def = def.let { at -> at.attrs["href"]?.trim()?.removePrefix("#")?.let { find(it, at) } }
        }
        if (chain.isEmpty()) return null
        fun attr(name: String): String? = chain.firstNotNullOfOrNull { it.attrs[name] ?: it.attrs[name.lowercase()] }?.trim()
        val content = chain.firstOrNull { e -> e.children.any { it is KiteXmlNode.Element } } ?: chain.first()
        val box = boundsOf(path)
        val x: Double; val y: Double; val w: Double; val h: Double
        if (attr("patternUnits") == "userSpaceOnUse") {
            x = attr("x")?.let { parseLen(it, paint.fontSize, paint.viewportWidth) } ?: 0.0
            y = attr("y")?.let { parseLen(it, paint.fontSize, paint.viewportHeight) } ?: 0.0
            w = attr("width")?.let { parseLen(it, paint.fontSize, paint.viewportWidth) } ?: 0.0
            h = attr("height")?.let { parseLen(it, paint.fontSize, paint.viewportHeight) } ?: 0.0
        } else {
            // objectBoundingBox, the default: fractions of the shape's own box, which must have an area.
            box ?: return null
            x = box[0] + fraction(attr("x"), 0.0) * (box[2] - box[0])
            y = box[1] + fraction(attr("y"), 0.0) * (box[3] - box[1])
            w = fraction(attr("width"), 0.0) * (box[2] - box[0])
            h = fraction(attr("height"), 0.0) * (box[3] - box[1])
        }
        val viewBox = attr("viewBox")?.let { numbers(it) }?.takeIf { it.size >= 4 && it[2] > 0 && it[3] > 0 }
        val contentMatrix = when {
            viewBox != null -> viewBoxFit(viewBox, w, h, attr("preserveAspectRatio")).matrix
            attr("patternContentUnits") == "objectBoundingBox" -> {
                box ?: return null
                KiteMatrix.scaling(box[2] - box[0], box[3] - box[1])
            }
            else -> KiteMatrix.IDENTITY
        }
        val toUser = serverTransform(chain, "patternTransform", paint) ?: KiteMatrix.IDENTITY
        return PatternTile(chain.first(), content, x, y, w, h, toUser, contentMatrix)
    }

    /**
     * Fills [region], a path in user space under [ctm], with the tiles of [t] that meet it. Each
     * tile clips its content, and the fill's [alpha] applies once to the whole fill. A tile of no
     * area paints nothing, and so does a fill that would need more than [MAX_PATTERN_TILES] tiles.
     */
    private fun paintPattern(
        t: PatternTile, region: KitePath, evenOdd: Boolean, ctm: KiteMatrix, alpha: Double, paint: Paint,
        canvas: KiteCanvas, load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ) {
        if (!(t.w > 0.0 && t.h > 0.0 && t.w.isFinite() && t.h.isFinite())) return
        val inverse = t.toUser.invert() ?: return
        val b = boundsOf(transformPath(region, inverse)) ?: return
        val m0 = kotlin.math.floor((b[0] - t.x) / t.w)
        val m1 = ceil((b[2] - t.x) / t.w)
        val n0 = kotlin.math.floor((b[1] - t.y) / t.h)
        val n1 = ceil((b[3] - t.y) / t.h)
        val tiles = (m1 - m0) * (n1 - n0)
        if (!tiles.isFinite() || tiles <= 0.0 || tiles > MAX_PATTERN_TILES) return
        val patternCtm = compose(ctm, t.toUser)
        // The content inherits from the pattern's own ancestors, as a clip path's does.
        val contentPaint = clipPaintOf(t.content, paint.copy(patterns = paint.patterns + t.def))
        canvas.pushClip(region, ctm, evenOdd)
        // The text of a tile is paint, so a text pass leaves it out (#523).
        val marks = canvas as? SvgLinkCanvas
        marks?.let { it.tiles++ }
        try {
            if (alpha < 1.0) {
                canvas.beginTransparencyGroup(
                    KiteRectangle(0.0, 0.0, width, height), paint.viewport,
                    isolated = true, knockout = false, alpha = alpha, blendMode = KiteBlendMode.Normal,
                )
            }
            try {
                for (n in n0.toInt() until n1.toInt()) for (m in m0.toInt() until m1.toInt()) {
                    if (stop?.isCancelled() == true) return
                    // The tiles of a pattern in a pattern multiply, so they count as elements do (#209).
                    if (paint.patterns.isNotEmpty() && stop is RenderBudget && !stop.take()) return
                    val ox = t.x + m * t.w
                    val oy = t.y + n * t.h
                    canvas.pushClip(KitePath.Builder().apply { rectangle(ox, oy, t.w, t.h) }.build(), patternCtm, evenOdd = false)
                    try {
                        val tileCtm = compose(patternCtm, compose(KiteMatrix.translation(ox, oy), t.contentMatrix))
                        for (c in t.content.children) if (c is KiteXmlNode.Element) walk(c, tileCtm, contentPaint, canvas, load, depth + 1, stop)
                    } finally {
                        canvas.popClip()
                    }
                }
            } finally {
                if (alpha < 1.0) canvas.endTransparencyGroup()
            }
        } finally {
            marks?.let { it.tiles-- }
            canvas.popClip()
        }
    }

    /**
     * A `mask="url(#id)"` (SVG 1.1, 14.4): the `<mask>` element, whether its luminance or its
     * alpha masks, its region in the element's user space, and the map for its content.
     */
    private class MaskRef(
        val def: KiteXmlNode.Element,
        val kind: SoftMask.Kind,
        val region: KiteRectangle,
        val contentMatrix: KiteMatrix,
    )

    /**
     * The mask of [el], or null when it names none. A mask inside the content of two masks is
     * not applied, so a mask that names itself ends (#209).
     */
    private fun maskOf(el: KiteXmlNode.Element, paint: Paint): MaskRef? {
        val id = urlRef(styleOrAttr(el, "mask")) ?: return null
        if (paint.maskDepth >= MAX_MASK_NESTING) return null
        val def = find(id, el)?.takeIf { it.tag.lowercase() == "mask" } ?: return null
        fun attr(name: String): String? = (def.attrs[name] ?: def.attrs[name.lowercase()])?.trim()
        val userUnits = attr("maskUnits") == "userSpaceOnUse"
        val contentBox = attr("maskContentUnits") == "objectBoundingBox"
        val box = if (!userUnits || contentBox) boundsOfElement(el, paint, 0) else null
        // With objectBoundingBox units, an element with no area shows nothing (SVG 1.1, 14.4).
        val empty = KiteRectangle(0.0, 0.0, 0.0, 0.0)
        val region = if (userUnits) {
            val x = parseLen(attr("x") ?: "-10%", paint.fontSize, paint.viewportWidth)
            val y = parseLen(attr("y") ?: "-10%", paint.fontSize, paint.viewportHeight)
            val w = parseLen(attr("width") ?: "120%", paint.fontSize, paint.viewportWidth)
            val h = parseLen(attr("height") ?: "120%", paint.fontSize, paint.viewportHeight)
            KiteRectangle(x, y, x + w, y + h)
        } else if (box == null) {
            empty
        } else {
            val bw = box[2] - box[0]
            val bh = box[3] - box[1]
            val x = box[0] + fraction(attr("x"), -0.1) * bw
            val y = box[1] + fraction(attr("y"), -0.1) * bh
            KiteRectangle(x, y, x + fraction(attr("width"), 1.2) * bw, y + fraction(attr("height"), 1.2) * bh)
        }
        val contentMatrix = if (!contentBox) KiteMatrix.IDENTITY else if (box == null) KiteMatrix.scaling(0.0, 0.0) else {
            KiteMatrix(box[2] - box[0], 0.0, 0.0, box[3] - box[1], box[0], box[1])
        }
        // CSS Masking 1, 7.1: mask-type picks the alpha of the content over its luminance.
        val kind = if (styleOrAttr(def, "mask-type")?.trim() == "alpha") SoftMask.Kind.Alpha else SoftMask.Kind.CssLuminance
        return MaskRef(def, kind, region, contentMatrix)
    }

    /** Draws the content of [mask] onto [canvas], clipped to the mask's region. */
    private fun drawMask(
        mask: MaskRef, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ) {
        val r = mask.region
        if (!(r.right > r.left && r.top > r.bottom)) return
        val contentPaint = clipPaintOf(mask.def, paint.copy(maskDepth = paint.maskDepth + 1))
        canvas.pushClip(KitePath.Builder().apply { rectangle(r.left, r.bottom, r.right - r.left, r.top - r.bottom) }.build(), ctm, evenOdd = false)
        try {
            val contentCtm = compose(ctm, mask.contentMatrix)
            for (c in mask.def.children) if (c is KiteXmlNode.Element) walk(c, contentCtm, contentPaint, canvas, load, depth + 1, stop)
        } finally {
            canvas.popClip()
        }
    }

    /**
     * What an element's `filter` asks for (Filter Effects 1, #209): [stages] run one after the
     * other, each reading what the one before gave, over [region], the union of their regions in
     * the element's user space as left, top, right and bottom. [blank] is a filter that shows
     * nothing. The element's own [alpha] applies after the filter, and its content paints with
     * [content], which leaves that alpha out.
     */
    private class FilterUse(
        val stages: List<FilterStage>,
        val region: DoubleArray,
        val blank: Boolean,
        val alpha: Double,
        val content: Paint,
    )

    /** One `<filter>` or one filter function: its primitives over its own region. */
    private class FilterStage(val primitives: List<FilterPrimitive>, val region: DoubleArray)

    /**
     * The filters of [el], or null when it has none or when its `filter` is invalid: a reference
     * to anything but a `<filter>`, or a function this renderer does not know. An invalid value
     * is ignored, so the element draws without a filter (Filter Effects 1, 7.1 and 13).
     */
    private fun filterOf(el: KiteXmlNode.Element, paint: Paint, parent: Paint, container: Boolean): FilterUse? {
        val raw = styleOrAttr(el, "filter")?.trim() ?: return null
        if (raw.isEmpty() || raw.equals("none", ignoreCase = true)) return null
        if (paint.filterDepth >= MAX_FILTER_NESTING) return null
        val items = filterItems(raw) ?: return null
        val box = filterBoxOf(el, paint)
        val stages = ArrayList<FilterStage>()
        for (item in items) {
            stages += if (item.startsWith("url(", ignoreCase = true)) {
                filterStage(urlRef(item) ?: return null, el, box, paint) ?: return null
            } else {
                // A function widens what the stage before it gave, so a blur after a blur keeps its spread.
                functionStage(item, box, stages.lastOrNull()?.region, paint) ?: return null
            }
        }
        if (stages.isEmpty()) return null
        val blank = stages.any { !(it.region[2] > it.region[0] && it.region[3] > it.region[1]) }
        val region = stages.map { it.region }.reduce { a, b ->
            doubleArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))
        }
        // A shape folds its own opacity into its paint, which must wait until the filter has run.
        val alpha = if (container) 1.0 else SvgStyles.alphaValue(styleOrAttr(el, "opacity")) ?: 1.0
        val content = (if (container) paint else paint.copy(opacity = parent.opacity)).copy(filterDepth = paint.filterDepth + 1)
        return FilterUse(stages, region, blank, alpha, content)
    }

    /** The `url()` references and functions of a `filter` value, or null when one is malformed. */
    private fun filterItems(raw: String): List<String>? {
        val out = ArrayList<String>()
        var i = 0
        while (i < raw.length) {
            if (raw[i].isWhitespace() || raw[i] == ',') { i++; continue }
            val open = raw.indexOf('(', i)
            if (open < 0) return null
            var nesting = 0
            var close = open
            while (close < raw.length) {
                if (raw[close] == '(') nesting++
                if (raw[close] == ')' && --nesting == 0) break
                close++
            }
            if (close >= raw.length) return null
            out += raw.substring(i, close + 1).trim()
            i = close + 1
        }
        return out
    }

    /**
     * The box [el] filters with, [minX, minY, maxX, maxY] in its user space: its geometry, or for
     * text the em boxes of its runs, as a text clip uses them.
     */
    private fun filterBoxOf(el: KiteXmlNode.Element, paint: Paint): DoubleArray? {
        boundsOfElement(el, paint, 0)?.let { return it }
        if (el.tag.lowercase() != "text") return null
        var acc: DoubleArray? = null
        for (run in layoutText(el, paint, 0)) {
            val fs = run.paint.fontSize
            val b = mapBounds(doubleArrayOf(run.x, run.y - 0.8 * fs, run.x + run.width, run.y + 0.2 * fs), turnOf(run))
            val a = acc
            acc = if (a == null) b else doubleArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))
        }
        return acc
    }

    /**
     * The `<filter>` [id] names, for an element of bounding box [box] (Filter Effects 1, 7.2 and
     * 7.3). The region defaults to the box widened by a tenth on each side. An element without a
     * box gets an empty region under objectBoundingBox units, which shows nothing, as in a
     * browser. A filter takes nothing from one its `href` names: Filter Effects 1 dropped the
     * attribute, and browsers ignore it. Null when [id], which [el] names, is no filter.
     */
    private fun filterStage(id: String, el: KiteXmlNode.Element, box: DoubleArray?, paint: Paint): FilterStage? {
        val def = find(id, el)?.takeIf { it.tag.lowercase() == "filter" } ?: return null
        fun attr(name: String): String? = (def.attrs[name] ?: def.attrs[name.lowercase()])?.trim()
        val bx = box?.get(0) ?: 0.0
        val by = box?.get(1) ?: 0.0
        val bw = box?.let { it[2] - it[0] } ?: 0.0
        val bh = box?.let { it[3] - it[1] } ?: 0.0
        val region = if (attr("filterUnits") == "userSpaceOnUse") {
            val x = parseLen(attr("x") ?: "-10%", paint.fontSize, paint.viewportWidth)
            val y = parseLen(attr("y") ?: "-10%", paint.fontSize, paint.viewportHeight)
            val w = parseLen(attr("width") ?: "120%", paint.fontSize, paint.viewportWidth)
            val h = parseLen(attr("height") ?: "120%", paint.fontSize, paint.viewportHeight)
            doubleArrayOf(x, y, x + w, y + h)
        } else if (box == null || bw <= 0.0 || bh <= 0.0) {
            doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        } else {
            val x = bx + fraction(attr("x"), -0.1) * bw
            val y = by + fraction(attr("y"), -0.1) * bh
            doubleArrayOf(x, y, x + fraction(attr("width"), 1.2) * bw, y + fraction(attr("height"), 1.2) * bh)
        }
        val units = FilterUnits(attr("primitiveUnits") == "objectBoundingBox", bx, by, bw, bh, paint)
        val primitives = def.children.filterIsInstance<KiteXmlNode.Element>().mapNotNull { primitiveOf(it, units, paint) }
        return FilterStage(primitives, region)
    }

    /**
     * Lengths of the primitives of one filter in the element's user space: plain user units, or
     * fractions of the bounding box ([bx], [by], [bw], [bh]) under objectBoundingBox (7.3).
     */
    private inner class FilterUnits(
        val box: Boolean, val bx: Double, val by: Double, val bw: Double, val bh: Double, val paint: Paint,
    ) {
        fun x(v: Double) = if (box) v * bw else v
        fun y(v: Double) = if (box) v * bh else v
        fun z(v: Double) = if (box) v * sqrt((bw * bw + bh * bh) / 2) else v
        fun positionX(v: Double) = if (box) bx + v * bw else v
        fun positionY(v: Double) = if (box) by + v * bh else v
        fun left(raw: String?): Double? = raw?.let { if (box) bx + fraction(it, 0.0) * bw else parseLen(it, paint.fontSize, paint.viewportWidth) }
        fun top(raw: String?): Double? = raw?.let { if (box) by + fraction(it, 0.0) * bh else parseLen(it, paint.fontSize, paint.viewportHeight) }
        fun width(raw: String?): Double? = raw?.let { if (box) fraction(it, 0.0) * bw else parseLen(it, paint.fontSize, paint.viewportWidth) }
        fun height(raw: String?): Double? = raw?.let { if (box) fraction(it, 0.0) * bh else parseLen(it, paint.fontSize, paint.viewportHeight) }
    }

    /** One filter primitive element as a [FilterPrimitive], or null for an element that is not one. */
    private fun primitiveOf(e: KiteXmlNode.Element, units: FilterUnits, paint: Paint): FilterPrimitive? {
        fun attr(name: String): String? = (e.attrs[name] ?: e.attrs[name.lowercase()])?.trim()
        fun number(name: String, fallback: Double): Double = attr(name)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fallback
        fun pair(name: String, fallback: Double): DoubleArray {
            val v = attr(name)?.let { finiteNumbers(it) } ?: DoubleArray(0)
            val first = v.getOrNull(0) ?: fallback
            return doubleArrayOf(first, v.getOrNull(1) ?: first)
        }
        // The colours a primitive names resolve against its own ancestors, as a clip path's content does.
        val own = clipPaintOf(e, paint)
        fun colorOf(name: String, opacityName: String?, fallback: String): Pair<FloatArray, Double> {
            val raw = styleOrAttr(e, name)?.takeUnless { it == "inherit" } ?: fallback
            val current = raw.equals("currentColor", ignoreCase = true)
            val rgb = if (current) own.current else CssValues.color(raw) ?: CssValues.color(fallback) ?: RgbColor.BLACK
            val alpha = if (current) 1.0 else CssValues.alpha(raw) ?: 1.0
            val opacity = opacityName?.let { SvgStyles.alphaValue(styleOrAttr(e, it)) } ?: 1.0
            return floatArrayOf(rgb.r.toFloat(), rgb.g.toFloat(), rgb.b.toFloat()) to (alpha * opacity).coerceIn(0.0, 1.0)
        }
        val p: FilterPrimitive = when (e.tag.lowercase()) {
            "fegaussianblur" -> pair("stdDeviation", 0.0).let { FilterPrimitive.Blur(units.x(it[0]), units.y(it[1])) }
            "feoffset" -> FilterPrimitive.Offset(units.x(number("dx", 0.0)), units.y(number("dy", 0.0)))
            "feflood" -> colorOf("flood-color", "flood-opacity", "black").let { FilterPrimitive.Flood(it.first, it.second) }
            "femerge" -> FilterPrimitive.Merge(
                e.children.filterIsInstance<KiteXmlNode.Element>().filter { it.tag.lowercase() == "femergenode" }.map { it.attrs["in"]?.trim() },
            )
            "feblend" -> FilterPrimitive.Blend(attr("mode")?.lowercase() ?: "normal")
            "fecomposite" -> FilterPrimitive.Composite(
                attr("operator")?.lowercase() ?: "over",
                doubleArrayOf(number("k1", 0.0), number("k2", 0.0), number("k3", 0.0), number("k4", 0.0)),
            )
            "fecolormatrix" -> {
                val values = attr("values")?.let { finiteNumbers(it) }
                FilterPrimitive.ColorMatrix(
                    when (attr("type")?.lowercase() ?: "matrix") {
                        "saturate" -> FilterContext.saturate(values?.getOrNull(0) ?: 1.0)
                        "huerotate" -> FilterContext.hueRotate(values?.getOrNull(0) ?: 0.0)
                        "luminancetoalpha" -> FilterContext.LUMINANCE_TO_ALPHA
                        // A matrix of any other length is an error, and the primitive passes its input through.
                        else -> if (values == null) null else values.takeIf { it.size == 20 }
                    },
                )
            }
            "fecomponenttransfer" -> {
                val functions = arrayOfNulls<(Float) -> Float>(4)
                for (child in e.children.filterIsInstance<KiteXmlNode.Element>()) {
                    val channel = when (child.tag.lowercase()) { "fefuncr" -> 0; "fefuncg" -> 1; "fefuncb" -> 2; "fefunca" -> 3; else -> continue }
                    fun cattr(name: String) = (child.attrs[name] ?: child.attrs[name.lowercase()])?.trim()
                    fun cnum(name: String, fallback: Double) = cattr(name)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fallback
                    functions[channel] = FilterContext.transfer(
                        cattr("type")?.lowercase() ?: "identity", cattr("tableValues")?.let { finiteNumbers(it) } ?: DoubleArray(0),
                        cnum("slope", 1.0), cnum("intercept", 0.0), cnum("amplitude", 1.0), cnum("exponent", 1.0), cnum("offset", 0.0),
                    )
                }
                FilterPrimitive.ComponentTransfer(functions)
            }
            "fedropshadow" -> {
                val deviation = pair("stdDeviation", 2.0)
                val (rgb, opacity) = colorOf("flood-color", "flood-opacity", "black")
                FilterPrimitive.DropShadow(
                    units.x(number("dx", 2.0)), units.y(number("dy", 2.0)), units.x(deviation[0]), units.y(deviation[1]), rgb, opacity,
                )
            }
            "femorphology" -> pair("radius", 0.0).let {
                FilterPrimitive.Morphology(units.x(it[0]), units.y(it[1]), erode = attr("operator")?.lowercase() != "dilate")
            }
            "fetile" -> FilterPrimitive.Tile()
            "feimage" -> FilterPrimitive.Image(e, attr("href") ?: return null, attr("preserveAspectRatio"))
            "feturbulence" -> {
                val base = pair("baseFrequency", 0.0)
                // A negative frequency is an error, which disables the primitive: it draws transparent black.
                FilterPrimitive.Turbulence(
                    if (base[0] < 0.0 || base[1] < 0.0) 0.0 else base[0], if (base[0] < 0.0 || base[1] < 0.0) 0.0 else base[1],
                    number("numOctaves", 1.0).toInt(), number("seed", 0.0),
                    attr("stitchTiles") == "stitch", attr("type") == "fractalNoise",
                )
            }
            "feconvolvematrix" -> {
                val order = pair("order", 3.0).map { it.toInt() }
                val ox = order[0]
                val oy = order[1]
                // A kernel of the wrong length is an error, and so is one past MAX_KERNEL: either passes its input through.
                val kernel = attr("kernelMatrix")?.let { finiteNumbers(it) }?.takeIf { ox > 0 && oy > 0 && it.size == ox * oy && it.size <= MAX_KERNEL }
                val sum = kernel?.sum() ?: 0.0
                val divisor = number("divisor", if (sum == 0.0) 1.0 else sum).takeIf { it != 0.0 } ?: 1.0
                val tx = attr("targetX")?.toIntOrNull()?.takeIf { it in 0 until ox } ?: (ox / 2)
                val ty = attr("targetY")?.toIntOrNull()?.takeIf { it in 0 until oy } ?: (oy / 2)
                FilterPrimitive.Convolve(
                    ox, oy, kernel, divisor, number("bias", 0.0), tx, ty,
                    attr("edgeMode")?.lowercase() ?: "duplicate", attr("preserveAlpha") == "true",
                )
            }
            "fedisplacementmap" -> {
                fun channel(name: String) = when (attr(name)?.uppercase()) { "R" -> 0; "G" -> 1; "B" -> 2; else -> 3 }
                // The scale is a length of the primitive units on both axes.
                FilterPrimitive.Displacement(if (units.box) number("scale", 0.0) * sqrt(units.bw * units.bh) else number("scale", 0.0), channel("xChannelSelector"), channel("yChannelSelector"))
            }
            "fediffuselighting", "fespecularlighting" -> {
                val specular = e.tag.lowercase() == "fespecularlighting"
                val (rgb, _) = colorOf("lighting-color", null, "white")
                val light = e.children.filterIsInstance<KiteXmlNode.Element>().firstOrNull { it.tag.lowercase() in LIGHT_SOURCES }?.let { l ->
                    fun lnum(name: String, fallback: Double) = (l.attrs[name] ?: l.attrs[name.lowercase()])?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fallback
                    FilterPrimitive.LightSource(
                        l.tag.lowercase(), lnum("azimuth", 0.0), lnum("elevation", 0.0),
                        units.positionX(lnum("x", 0.0)), units.positionY(lnum("y", 0.0)), units.z(lnum("z", 0.0)),
                        units.positionX(lnum("pointsAtX", 0.0)), units.positionY(lnum("pointsAtY", 0.0)), units.z(lnum("pointsAtZ", 0.0)),
                        lnum("specularExponent", 1.0), (l.attrs["limitingConeAngle"] ?: l.attrs["limitingconeangle"])?.trim()?.toDoubleOrNull(),
                    )
                }
                FilterPrimitive.Lighting(
                    specular, number("surfaceScale", 1.0),
                    if (specular) number("specularConstant", 1.0) else number("diffuseConstant", 1.0),
                    number("specularExponent", 1.0).coerceIn(1.0, 128.0), rgb, light,
                )
            }
            else -> return null
        }
        p.input = attr("in")
        p.input2 = attr("in2")
        p.result = attr("result")
        p.x = units.left(attr("x"))
        p.y = units.top(attr("y"))
        p.width = units.width(attr("width"))
        p.height = units.height(attr("height"))
        p.linear = linearFilters(e)
        return p
    }

    /** `color-interpolation-filters`, which inherits: false for sRGB, and true for linearRGB, its initial value, or auto. */
    private fun linearFilters(e: KiteXmlNode.Element): Boolean {
        var at: KiteXmlNode.Element? = e
        var steps = 0
        while (at != null && steps++ < MAX_DEPTH) {
            when (styleOrAttr(at, "color-interpolation-filters")?.lowercase()) {
                "srgb" -> return false
                "linearrgb", "auto" -> return true
            }
            at = at.parent
        }
        return true
    }

    /**
     * A filter function (Filter Effects 1, 13) as the primitives it stands for, in sRGB. Its
     * region is [before], the region of the stage before it, or else the element's box widened
     * by its stroke, and then widened by what a blur or a shadow spreads. Null for a function
     * this renderer does not know or arguments it cannot read.
     */
    private fun functionStage(item: String, box: DoubleArray?, before: DoubleArray?, paint: Paint): FilterStage? {
        val name = item.substringBefore('(').trim().lowercase()
        val args = item.substringAfter('(').substringBeforeLast(')').trim()
        fun amount(fallback: Double): Double? {
            if (args.isEmpty()) return fallback
            return if (args.endsWith('%')) args.dropLast(1).trim().toDoubleOrNull()?.div(100.0) else args.toDoubleOrNull()
        }
        fun length(raw: String): Double? = lengthOrNull(raw, paint.fontSize)
        var spread = 0.0
        val p: FilterPrimitive = when (name) {
            "blur" -> {
                val sigma = if (args.isEmpty()) 0.0 else length(args)?.takeIf { it >= 0.0 } ?: return null
                spread = 3 * sigma
                FilterPrimitive.Blur(sigma, sigma)
            }
            "drop-shadow" -> {
                val parts = filterArguments(args)
                val lengths = parts.mapNotNull { length(it) }
                val color = parts.firstOrNull { length(it) == null }
                if (lengths.size !in 2..3 || parts.size - lengths.size > 1) return null
                val sigma = lengths.getOrNull(2)?.takeIf { it >= 0.0 } ?: 0.0
                val rgb = color?.let { if (it.equals("currentColor", true)) paint.current else CssValues.color(it) ?: return null } ?: paint.current
                val alpha = color?.let { if (it.equals("currentColor", true)) 1.0 else CssValues.alpha(it) } ?: 1.0
                spread = 3 * sigma + maxOf(kotlin.math.abs(lengths[0]), kotlin.math.abs(lengths[1]))
                FilterPrimitive.DropShadow(lengths[0], lengths[1], sigma, sigma, floatArrayOf(rgb.r.toFloat(), rgb.g.toFloat(), rgb.b.toFloat()), alpha)
            }
            "grayscale" -> FilterPrimitive.ColorMatrix(FilterContext.grayscale(amount(1.0) ?: return null))
            "sepia" -> FilterPrimitive.ColorMatrix(FilterContext.sepia(amount(1.0) ?: return null))
            "saturate" -> FilterPrimitive.ColorMatrix(FilterContext.saturate(amount(1.0)?.takeIf { it >= 0.0 } ?: return null))
            "hue-rotate" -> FilterPrimitive.ColorMatrix(FilterContext.hueRotate(if (args.isEmpty()) 0.0 else angleOf(args) ?: return null))
            "invert" -> {
                val a = (amount(1.0) ?: return null).coerceIn(0.0, 1.0)
                val f = FilterContext.transfer("table", doubleArrayOf(a, 1 - a), 1.0, 0.0, 1.0, 1.0, 0.0)
                FilterPrimitive.ComponentTransfer(arrayOf(f, f, f, null))
            }
            "opacity" -> {
                val a = (amount(1.0) ?: return null).coerceIn(0.0, 1.0)
                FilterPrimitive.ComponentTransfer(arrayOf(null, null, null, FilterContext.transfer("table", doubleArrayOf(0.0, a), 1.0, 0.0, 1.0, 1.0, 0.0)))
            }
            "brightness" -> {
                val a = amount(1.0)?.takeIf { it >= 0.0 } ?: return null
                val f = FilterContext.transfer("linear", DoubleArray(0), a, 0.0, 1.0, 1.0, 0.0)
                FilterPrimitive.ComponentTransfer(arrayOf(f, f, f, null))
            }
            "contrast" -> {
                val a = amount(1.0)?.takeIf { it >= 0.0 } ?: return null
                val f = FilterContext.transfer("linear", DoubleArray(0), a, -0.5 * a + 0.5, 1.0, 1.0, 0.0)
                FilterPrimitive.ComponentTransfer(arrayOf(f, f, f, null))
            }
            else -> return null
        }
        p.linear = false
        val stroke = if (paint.stroke != null || paint.strokeRef != null) paint.strokeW else 0.0
        val b = before ?: box?.let { doubleArrayOf(it[0] - stroke, it[1] - stroke, it[2] + stroke, it[3] + stroke) }
            ?: return FilterStage(listOf(p), doubleArrayOf(0.0, 0.0, 0.0, 0.0))
        return FilterStage(listOf(p), doubleArrayOf(b[0] - spread, b[1] - spread, b[2] + spread, b[3] + spread))
    }

    /** The space-separated arguments of a function, a nested function such as `rgb()` kept whole. */
    private fun filterArguments(args: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var nesting = 0
        for (c in args) {
            if (c == '(') nesting++
            if (c == ')') nesting--
            if ((c.isWhitespace() || c == ',') && nesting == 0) {
                if (current.isNotEmpty()) { out += current.toString(); current.clear() }
            } else {
                current.append(c)
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    /** A CSS angle in degrees: deg, rad, grad or turn, or a bare zero. */
    private fun angleOf(raw: String): Double? {
        val s = raw.trim().lowercase()
        return when {
            s.endsWith("deg") -> s.dropLast(3).toDoubleOrNull()
            s.endsWith("grad") -> s.dropLast(4).toDoubleOrNull()?.times(0.9)
            s.endsWith("rad") -> s.dropLast(3).toDoubleOrNull()?.times(180 / PI)
            s.endsWith("turn") -> s.dropLast(4).toDoubleOrNull()?.times(360.0)
            else -> s.toDoubleOrNull()?.takeIf { it == 0.0 }
        }
    }

    /**
     * Draws [el] through [filter]. Its content paints into a raster step over the filter region,
     * the filter runs on those pixels, and the result lands at the element's own opacity, inside
     * the region. A canvas without raster steps draws the element as it is, unless a filter of
     * the chain has no primitives and so shows nothing.
     */
    private fun paintFiltered(
        el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint, filter: FilterUse, canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ) {
        if (filter.blank) return
        val r = filter.region
        canvas.pushClip(KitePath.Builder().apply { rectangle(r[0], r[1], r[2] - r[0], r[3] - r[1]) }.build(), ctm, evenOdd = false)
        val ran = try {
            canvas.rasterStep(KiteRectangle(r[0], r[1], r[2], r[3]), ctm) { scope ->
                runFilter(scope, el, ctm, filter, canvas, load, depth, stop)
                true
            }
        } finally {
            canvas.popClip()
        }
        // A filter without primitives makes transparent black, which the element's own paint is not.
        if (!ran && filter.stages.none { it.primitives.isEmpty() }) paintElement(el, ctm, paint, canvas, load, depth, stop)
    }

    private fun runFilter(
        scope: KiteRasterScope, el: KiteXmlNode.Element, ctm: KiteMatrix, filter: FilterUse, canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ) {
        val content = filter.content
        val drawn = scope.render { paintElement(el, ctm, content, canvas, load, depth, stop) }
        var toPixels = scope.toPixels
        // A filter keeps four floats a pixel for each result, so a large region runs at a lower
        // resolution. The raster shrinks as integers on its way to floats, so no float image is ever
        // larger than the budget (#992).
        val pixels = scope.width.toLong() * scope.height
        val shrink = if (pixels > FILTER_MAX_PIXELS) sqrt(pixels.toDouble() / FILTER_MAX_PIXELS) else 1.0
        val w = if (shrink > 1.0) maxOf(1, (scope.width / shrink).toInt()) else scope.width
        val h = if (shrink > 1.0) maxOf(1, (scope.height / shrink).toInt()) else scope.height
        var image = FilterImage.of(drawn, w, h)
        if (shrink > 1.0) {
            toPixels = KiteMatrix.scaling(w.toDouble() / scope.width, h.toDouble() / scope.height).concat(toPixels)
        }
        fun flat(color: RgbColor?, opacity: Double): FloatArray? =
            color?.let { floatArrayOf(it.r.toFloat(), it.g.toFloat(), it.b.toFloat(), (content.opacity * opacity).toFloat().coerceIn(0f, 1f)) }
        val fill = if (content.fillRef == null) flat(content.fill, content.fillOpacity * content.fillAlpha) else null
        val stroke = if (content.strokeRef == null) flat(content.stroke, content.strokeOpacity * content.strokeAlpha) else null
        val images = { p: FilterPrimitive.Image, box: DoubleArray ->
            feImage(scope, p, box, ctm, content, canvas, load, depth, stop)?.let { if (shrink > 1.0) FilterImage.of(it, w, h) else FilterImage.of(it) }
        }
        for (stage in filter.stages) {
            if (stop?.isCancelled() == true) return
            image = FilterContext(image, toPixels, stage.region, fill, stroke, images, stop).run(stage.primitives)
        }
        scope.draw(image.toRaster(scope.width, scope.height), alpha = filter.alpha)
    }

    /**
     * The pixels of an feImage (Filter Effects 1, 15.18): an element, drawn as `<use>` would draw
     * it in the filtered element's user space, moved to the top left corner of [box], the
     * subregion, as browsers draw it; or an image file fitted into [box] by its `preserveAspectRatio`.
     */
    private fun feImage(
        scope: KiteRasterScope, p: FilterPrimitive.Image, box: DoubleArray, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas,
        load: ((String) -> ByteArray?)?, depth: Int, stop: KiteCancellation?,
    ): KiteRaster? {
        val href = p.href
        if (href.startsWith("#")) {
            val target = find(href.drop(1), p.element) ?: return null
            val moved = compose(ctm, KiteMatrix.translation(box[0], box[1]))
            return scope.render { walk(target, moved, paint.copy(filterDepth = paint.filterDepth + 1), canvas, load, depth + 1, stop) }
        }
        val picture = pictureAt(href, load) ?: return null
        val origin = compose(ctm, KiteMatrix.translation(box[0], box[1]))
        return scope.render {
            drawPicture(picture, box[2] - box[0], box[3] - box[1], p.preserveAspectRatio, origin, opacity = 1.0, smooth = true, canvas, depth, stop)
        }
    }

    /** A number or a percentage as a fraction, such as `0.5` or `50%`, or [fallback] when absent or not one. */
    private fun fraction(raw: String?, fallback: Double): Double {
        val s = raw?.trim() ?: return fallback
        val v = if (s.endsWith("%")) s.dropLast(1).trim().toDoubleOrNull()?.div(100.0) else s.toDoubleOrNull()
        return v?.takeIf { it.isFinite() } ?: fallback
    }

    /**
     * The colour a gradient stroke paints with when the gradient cannot map onto the
     * shape: the gradient's middle. A shape with no area has no bounding box for the
     * gradient, and dropping the stroke made a shape whose only paint it was vanish (#90).
     */
    private fun strokeColorOf(def: KiteXmlNode.Element, paint: Paint): RgbColor? {
        return parseGradient(def, paint)?.shading?.sampleStops(3)?.colors?.get(1)
    }

    /** The gradient at [def], its user space coordinates read against the viewport of the shape that uses it. */
    private fun parseGradient(def: KiteXmlNode.Element, paint: Paint): SvgGradient.Parsed? =
        SvgGradient.parse(def, ::find, ::styleOrAttr) { raw, name -> lengthIn(raw, paint.fontSize, percentageBase(name, paint)) }

    /**
     * The shading that the gradient [def] gives a shape of outline [path], plus the matrix from the
     * gradient's space to the shape's user space. `objectBoundingBox` units
     * (the default) map the gradient's 0..1 box onto the shape's own bounds.
     */
    private fun gradientFor(def: KiteXmlNode.Element, path: KitePath, paint: Paint): Pair<SvgGradient.Parsed, KiteMatrix>? {
        val g = parseGradient(def, paint) ?: return null
        var m = KiteMatrix.IDENTITY
        if (g.objectBoundingBox) {
            val b = boundsOf(path) ?: return null
            m = compose(m, KiteMatrix(b[2] - b[0], 0.0, 0.0, b[3] - b[1], b[0], b[1]))
        }
        val chain = ArrayList<KiteXmlNode.Element>()
        var at: KiteXmlNode.Element? = def
        while (at != null && chain.size < MAX_HREF_CHAIN && chain.none { it === at }) {
            chain += at
            at = at.attrs["href"]?.trim()?.removePrefix("#")?.let { id -> find(id, chain.last()) }
        }
        serverTransform(chain, "gradientTransform", paint)?.let { m = compose(m, it) }
        return g to m
    }

    /**
     * The transform of a gradient or a pattern: of the first in its `href` [chain] that has one, with the
     * origin of that element. [attribute] is the presentation attribute of `transform` there (SVG 2, 8.5).
     */
    private fun serverTransform(chain: List<KiteXmlNode.Element>, attribute: String, paint: Paint): KiteMatrix? {
        val holder = chain.firstOrNull { el ->
            attribute in el.attrs || attribute.lowercase() in el.attrs || styleOrAttr(el, SvgStyles.DECLARED_TRANSFORM) != null ||
                SEPARATE.any { styleOrAttr(el, it) != null }
        } ?: return null
        return transformOf(holder, paint, 0, attribute)
    }

    /**
     * [minX, minY, maxX, maxY] of the path's geometry, or null when it has no area. A curve counts
     * where it reaches, not its control points (SVG 2, 8.10; #1342).
     */
    private fun boundsOf(path: KitePath): DoubleArray? {
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        fun add(x: Double, y: Double) {
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        // The point where the current curve starts, and where its subpath does.
        var cx = 0.0
        var cy = 0.0
        var sx = 0.0
        var sy = 0.0
        fun cubic(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) {
            fun at(p0: Double, p1: Double, p2: Double, p3: Double, t: Double): Double {
                val u = 1 - t
                return u * u * u * p0 + 3 * u * u * t * p1 + 3 * u * t * t * p2 + t * t * t * p3
            }
            for (t in extremes(cx, x1, x2, x) + extremes(cy, y1, y2, y)) add(at(cx, x1, x2, x, t), at(cy, y1, y2, y, t))
        }
        for (seg in path.segments) {
            when (seg) {
                is KitePath.Segment.MoveTo -> { cx = seg.x; cy = seg.y; sx = cx; sy = cy }
                is KitePath.Segment.LineTo -> { cx = seg.x; cy = seg.y }
                is KitePath.Segment.CurveTo -> { cubic(seg.x1, seg.y1, seg.x2, seg.y2, seg.x3, seg.y3); cx = seg.x3; cy = seg.y3 }
                is KitePath.Segment.QuadTo -> {
                    // The same curve as a cubic: each control point two thirds of the way to the quadratic's.
                    cubic(
                        cx + (seg.x1 - cx) * 2 / 3, cy + (seg.y1 - cy) * 2 / 3,
                        seg.x2 + (seg.x1 - seg.x2) * 2 / 3, seg.y2 + (seg.y1 - seg.y2) * 2 / 3, seg.x2, seg.y2,
                    )
                    cx = seg.x2; cy = seg.y2
                }
                KitePath.Segment.Close -> { cx = sx; cy = sy }
            }
            add(cx, cy)
        }
        if (maxX <= minX || maxY <= minY) return null
        return doubleArrayOf(minX, minY, maxX, maxY)
    }

    /** Where one coordinate of a cubic curve turns back, as values of t strictly inside 0 to 1. */
    private fun extremes(p0: Double, p1: Double, p2: Double, p3: Double): List<Double> {
        // Both control values between the ends: the curve stays between them too.
        if (minOf(p1, p2) >= minOf(p0, p3) && maxOf(p1, p2) <= maxOf(p0, p3)) return emptyList()
        // The derivative over 3: a t^2 + b t + c.
        val a = p3 - 3 * p2 + 3 * p1 - p0
        val b = 2 * (p2 - 2 * p1 + p0)
        val c = p1 - p0
        val scale = maxOf(abs(a), abs(b), abs(c))
        val roots = if (abs(a) <= scale * 1e-12) {
            if (b == 0.0) emptyList() else listOf(-c / b)
        } else {
            val d = b * b - 4 * a * c
            if (d < 0.0) emptyList() else sqrt(d).let { listOf((-b + it) / (2 * a), (-b - it) / (2 * a)) }
        }
        return roots.filter { it > 0.0 && it < 1.0 }
    }

    /** [path] with every point pushed through [m]. */
    internal fun transformPath(path: KitePath, m: KiteMatrix): KitePath {
        fun tx(x: Double, y: Double) = m.a * x + m.c * y + m.e
        fun ty(x: Double, y: Double) = m.b * x + m.d * y + m.f
        val b = KitePath.Builder()
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> b.moveTo(tx(seg.x, seg.y), ty(seg.x, seg.y))
            is KitePath.Segment.LineTo -> b.lineTo(tx(seg.x, seg.y), ty(seg.x, seg.y))
            is KitePath.Segment.CurveTo -> b.curveTo(
                tx(seg.x1, seg.y1), ty(seg.x1, seg.y1),
                tx(seg.x2, seg.y2), ty(seg.x2, seg.y2),
                tx(seg.x3, seg.y3), ty(seg.x3, seg.y3),
            )
            is KitePath.Segment.QuadTo -> b.quadTo(
                tx(seg.x1, seg.y1), ty(seg.x1, seg.y1),
                tx(seg.x2, seg.y2), ty(seg.x2, seg.y2),
            )
            else -> b.close()
        }
        return b.build()
    }

    /** The author's cascaded value, including embedded sheets (SVG 1.1, 6.4). */
    internal fun styleOrAttr(el: KiteXmlNode.Element, name: String): String? {
        val owner = if (usesSiblings) siblings?.holderOf(el, root)?.styles else null
        return (owner ?: styles).value(el, name)
    }

    /** The id inside `url(#id)`, or null when the value is not one. */
    private fun urlRef(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (!s.startsWith("url(", ignoreCase = true)) return null
        return s.drop("url(".length).substringBefore(')').trim().trim('"', '\'').removePrefix("#")
            .takeIf { it.isNotEmpty() }
    }

    internal fun resolvePaint(el: KiteXmlNode.Element, p: Paint, container: Boolean = false): Paint {
        // Inherited paint properties use the parent's computed value, including
        // relative lengths and paint-server references (CSS 2.2, 6.2, #89).
        fun declaration(name: String): String? = styleOrAttr(el, name)?.takeUnless { it.equals("inherit", ignoreCase = true) }
        val colorRaw = declaration("color")?.takeUnless { it.trim().equals("currentcolor", ignoreCase = true) }
        // CssValues.color answers null for transparent, whose alpha of 0 then hides the black (CSS Color 4, 6.3).
        val currentAlpha = colorRaw?.let { CssValues.alpha(it) } ?: p.currentAlpha
        val current = colorRaw?.let { CssValues.color(it) ?: if (CssValues.alpha(it) == 0.0) RgbColor.BLACK else null } ?: p.current
        val fillRaw = declaration("fill")?.let { usablePaint(it, el, p) }
        val strokeRaw = declaration("stroke")?.let { usablePaint(it, el, p) }
        // em lengths resolve against this element's font size, and font-size itself
        // against the parent's (#178).
        val fontSize = declaration("font-size")?.trim()?.let { raw ->
            if (raw.endsWith('%')) raw.dropLast(1).toDoubleOrNull()?.let { p.fontSize * it / 100.0 } else lengthOrNull(raw, p.fontSize)
        }?.takeIf { it > 0.0 && it.isFinite() } ?: p.fontSize
        return Paint(
            fill = paintValue(fillRaw, p.fill, current),
            stroke = paintValue(strokeRaw, p.stroke, current),
            strokeW = declaration("stroke-width")?.let { parseLen(it, fontSize, percentageBase("stroke-width", p)) } ?: p.strokeW,
            // A container's opacity composites it as a group in walk, so only a
            // single shape multiplies its own opacity into the paint (#91).
            opacity = if (container) p.opacity else (SvgStyles.alphaValue(declaration("opacity")) ?: 1.0) * p.opacity,
            evenOdd = when (declaration("fill-rule")) {
                "evenodd" -> true
                "nonzero" -> false
                else -> p.evenOdd
            },
            current = current, currentAlpha = currentAlpha,
            fillRef = if (fillRaw != null) urlRef(fillRaw)?.let { find(it, el) } else p.fillRef,
            strokeRef = if (strokeRaw != null) urlRef(strokeRaw)?.let { find(it, el) } else p.strokeRef,
            fillOpacity = SvgStyles.alphaValue(declaration("fill-opacity")) ?: p.fillOpacity,
            strokeOpacity = SvgStyles.alphaValue(declaration("stroke-opacity")) ?: p.strokeOpacity,
            fillAlpha = paintAlpha(fillRaw, p.fillAlpha, currentAlpha),
            strokeAlpha = paintAlpha(strokeRaw, p.strokeAlpha, currentAlpha),
            fontSize = fontSize,
            fontSpec = fontSpecOf(
                declaration("font-family"), declaration("font-weight"),
                declaration("font-style"), p.fontSpec,
            ),
            textAnchor = declaration("text-anchor") ?: p.textAnchor,
            visible = when (declaration("visibility")) {
                "hidden", "collapse" -> false
                "visible" -> true
                else -> p.visible
            },
            smoothImages = when (declaration("image-rendering")?.trim()?.lowercase()) {
                "pixelated", "crisp-edges", "optimizespeed", "-webkit-optimize-contrast" -> false
                "auto", "smooth", "high-quality", "optimizequality" -> true
                else -> p.smoothImages
            },
            // SVG 1.1, 11.4: the stroke properties are inherited like the rest (#92).
            dash = when (val raw = declaration("stroke-dasharray")?.trim()) {
                null, "inherit" -> p.dash
                else -> dashArrayOf(raw, fontSize, percentageBase("stroke-dasharray", p))
            },
            dashOffset = declaration("stroke-dashoffset")?.trim()?.takeIf { it != "inherit" }
                ?.let { parseLen(it, fontSize, percentageBase("stroke-dashoffset", p)) } ?: p.dashOffset,
            lineCap = when (declaration("stroke-linecap")?.trim()) {
                "butt" -> 0
                "round" -> 1
                "square" -> 2
                else -> p.lineCap
            },
            lineJoin = when (declaration("stroke-linejoin")?.trim()) {
                "miter", "miter-clip", "arcs" -> 0
                "round" -> 1
                "bevel" -> 2
                else -> p.lineJoin
            },
            miterLimit = declaration("stroke-miterlimit")?.toDoubleOrNull()?.takeIf { it >= 1.0 } ?: p.miterLimit,
            viewport = p.viewport,
            viewportWidth = p.viewportWidth, viewportHeight = p.viewportHeight,
            patterns = p.patterns, maskDepth = p.maskDepth, filterDepth = p.filterDepth, useTargets = p.useTargets,
        )
    }

    /**
     * `stroke-dasharray` (SVG 1.1, 11.4): an odd list repeats to make it even,
     * and `none`, a negative value or an all-zero list means solid.
     */
    private fun dashArrayOf(raw: String, fontSize: Double, reference: Double): List<Double>? {
        val s = raw.trim()
        if (s == "none") return null
        val values = s.split(',', ' ', '\t', '\n').filter { it.isNotBlank() }.map { parseLen(it, fontSize, reference) }
        if (values.isEmpty() || values.any { it < 0.0 } || values.all { it == 0.0 }) return null
        return if (values.size % 2 == 1) values + values else values
    }

    private fun isUrl(raw: String): Boolean = raw.startsWith("url(", ignoreCase = true)

    /** What follows the `url()` of a paint, a colour or `none`, which paints when the paint server cannot. */
    private fun fallbackOf(raw: String): String = raw.substringAfter(')', "").trim().let {
        when {
            it.isEmpty() || it.equals("none", ignoreCase = true) -> "none"
            it.equals("currentcolor", ignoreCase = true) -> "currentColor"
            else -> it
        }
    }

    /**
     * A `fill` or `stroke` as declared, or only its fallback when its `url()` names no pattern and no
     * gradient, since that reference is not valid (SVG 2, 13.2; #1352).
     * So is one to a pattern that already draws around this element, itself or through others, and one
     * nested deeper than [MAX_PATTERN_NESTING] (#209).
     */
    private fun usablePaint(raw: String, el: KiteXmlNode.Element, p: Paint): String {
        if (!isUrl(raw)) return raw
        val def = urlRef(raw)?.let { find(it, el) }
        val usable = def != null && when (def.tag.lowercase()) {
            "pattern" -> p.patterns.size < MAX_PATTERN_NESTING && p.patterns.none { it === def }
            // One without stops is there and paints as none, so the fallback does not stand in for it (SVG 2, 14.2.4.3).
            "lineargradient", "radialgradient" -> { if (!SvgGradient.hasStops(def, ::find)) return "none"; true }
            else -> false
        }
        return if (usable) raw else fallbackOf(raw)
    }

    private fun paintValue(raw: String?, inherited: RgbColor?, current: RgbColor): RgbColor? = when {
        raw == null -> inherited
        raw == "none" -> null
        // CSS Color 4, 6.3: transparent black, which paints nothing, not the inherited paint (#723).
        raw.trim().equals("transparent", ignoreCase = true) -> null
        raw == "currentColor" -> current
        isUrl(raw) -> paintValue(fallbackOf(raw), null, current)
        else -> CssValues.color(raw) ?: inherited
    }

    /**
     * The alpha of the colour [raw] names, which multiplies with `fill-opacity` or `stroke-opacity`
     * (SVG 2, 13.2; CSS Color 4, 4.2 and 5.2; #723): that of `color` for `currentColor`, and that of the
     * fallback for a paint server, which a gradient or a pattern that paints does not use.
     */
    private fun paintAlpha(raw: String?, inherited: Double, current: Double): Double = when {
        raw == null -> inherited
        raw == "currentColor" -> current
        raw == "none" -> 1.0
        isUrl(raw) -> paintAlpha(fallbackOf(raw), 1.0, current)
        else -> CssValues.color(raw)?.let { CssValues.alpha(raw)?.coerceIn(0.0, 1.0) ?: 1.0 } ?: inherited
    }

    // ---- shape builders (user coordinates) ----------------------------------

    private fun rect(a: Map<String, String>, paint: Paint): KitePath {
        val x = pLen(a, "x", paint); val y = pLen(a, "y", paint)
        val w = pLen(a, "width", paint); val h = pLen(a, "height", paint)
        // SVG 2, 10.2: no width or height disables the rect, and a negative one is an error (#561).
        if (!(w > 0.0) || !(h > 0.0)) return KitePath(emptyList())
        val radii = radii(a, paint)
        val rx = radii.first.coerceIn(0.0, w / 2); val ry = radii.second.coerceIn(0.0, h / 2)
        val b = KitePath.Builder()
        if (rx <= 0.0 || ry <= 0.0) {
            b.moveTo(x, y); b.lineTo(x + w, y); b.lineTo(x + w, y + h); b.lineTo(x, y + h); b.close()
        } else {
            val k = 0.5522847498
            b.moveTo(x + rx, y)
            b.lineTo(x + w - rx, y); b.curveTo(x + w - rx + rx * k, y, x + w, y + ry - ry * k, x + w, y + ry)
            b.lineTo(x + w, y + h - ry); b.curveTo(x + w, y + h - ry + ry * k, x + w - rx + rx * k, y + h, x + w - rx, y + h)
            b.lineTo(x + rx, y + h); b.curveTo(x + rx - rx * k, y + h, x, y + h - ry + ry * k, x, y + h - ry)
            b.lineTo(x, y + ry); b.curveTo(x, y + ry - ry * k, x + rx - rx * k, y, x + rx, y)
            b.close()
        }
        return b.build()
    }

    /**
     * The `rx` and `ry` of a rectangle or an ellipse. One that is missing, `auto` or negative takes the
     * length of the other, and is 0 without one (SVG 2, geometry properties, `rx`; #1392).
     */
    private fun radii(a: Map<String, String>, paint: Paint): Pair<Double, Double> {
        val rx = a["rx"]?.let { lengthIn(it, paint.fontSize, paint.viewportWidth) }?.takeIf { it >= 0 }
        val ry = a["ry"]?.let { lengthIn(it, paint.fontSize, paint.viewportHeight) }?.takeIf { it >= 0 }
        return (rx ?: ry ?: 0.0) to (ry ?: rx ?: 0.0)
    }

    private fun ellipse(el: KiteXmlNode.Element, paint: Paint): KitePath {
        val (rx, ry) = radii(el.attrs, paint)
        return ellipse(num(el, "cx", paint), num(el, "cy", paint), rx, ry)
    }

    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double): KitePath {
        if (rx <= 0 || ry <= 0) return KitePath(emptyList())
        val k = 0.5522847498
        val b = KitePath.Builder()
        b.moveTo(cx + rx, cy)
        b.curveTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
        b.curveTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
        b.curveTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
        b.curveTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
        b.close()
        return b.build()
    }

    private fun polyline(points: String, close: Boolean): KitePath {
        val nums = numbers(points)
        val b = KitePath.Builder()
        var i = 0
        var first = true
        while (i + 1 < nums.size) {
            val x = nums[i]; val y = nums[i + 1]; i += 2
            if (first) { b.moveTo(x, y); first = false } else b.lineTo(x, y)
        }
        if (close && !first) b.close()
        return b.build()
    }

    // ---- helpers ------------------------------------------------------------

    internal fun num(el: KiteXmlNode.Element, k: String, paint: Paint) = pLen(el.attrs, k, paint)
    private fun pLen(a: Map<String, String>, k: String, paint: Paint) =
        a[k]?.let { parseLen(it, paint.fontSize, percentageBase(k, paint)) } ?: 0.0

    /** SVG 2, section 8.9: x/width, y/height, and normalized-diagonal bases. */
    private fun percentageBase(name: String, paint: Paint): Double = when (name) {
        "x", "x1", "x2", "cx", "fx", "rx", "width" -> paint.viewportWidth
        "y", "y1", "y2", "cy", "fy", "ry", "height" -> paint.viewportHeight
        else -> sqrt((paint.viewportWidth * paint.viewportWidth + paint.viewportHeight * paint.viewportHeight) / 2.0)
    }

    public companion object {
        /** A `<use>` chain deeper than this is a cycle; stop rather than hang. The SVGs in the `<image>`s of others share it, and it keeps a render inside 512 KB of stack. */
        internal const val MAX_DEPTH = 32

        /** The most elements one render walks, every <use> instance counted (#991). */
        internal const val MAX_RENDER_ELEMENTS = 500_000

        /** The most tiles one pattern fill draws, as for a PDF tiling pattern. */
        private const val MAX_PATTERN_TILES = 20_000.0

        /** The longest `href` chain a pattern follows. */
        private const val MAX_HREF_CHAIN = 16

        /** How many patterns deep a pattern still draws. */
        private const val MAX_PATTERN_NESTING = 4

        /** How many masks deep a mask still applies. */
        private const val MAX_MASK_NESTING = 2

        /** How many filters deep a filter still applies, which ends an feImage that draws its own element. */
        private const val MAX_FILTER_NESTING = 4

        /**
         * The most pixels a filter runs on. Each result keeps four floats a pixel, so a larger
         * region runs at a lower resolution and scales back up.
         */
        private const val FILTER_MAX_PIXELS = 4_000_000L

        /** The most values a convolution kernel may have, as Skia allows, which bounds the work a pixel. */
        private const val MAX_KERNEL = 256

        /** The light sources of feDiffuseLighting and feSpecularLighting. */
        private val LIGHT_SOURCES = setOf("fedistantlight", "fepointlight", "fespotlight")

        /** The blend mode a CSS `mix-blend-mode` names, or normal for a name it does not know. */
        private fun blendModeOf(raw: String?): KiteBlendMode = when (raw?.trim()?.lowercase()) {
            "multiply" -> KiteBlendMode.Multiply
            "screen" -> KiteBlendMode.Screen
            "overlay" -> KiteBlendMode.Overlay
            "darken" -> KiteBlendMode.Darken
            "lighten" -> KiteBlendMode.Lighten
            "color-dodge" -> KiteBlendMode.ColorDodge
            "color-burn" -> KiteBlendMode.ColorBurn
            "hard-light" -> KiteBlendMode.HardLight
            "soft-light" -> KiteBlendMode.SoftLight
            "difference" -> KiteBlendMode.Difference
            "exclusion" -> KiteBlendMode.Exclusion
            "hue" -> KiteBlendMode.Hue
            "saturation" -> KiteBlendMode.Saturation
            "color" -> KiteBlendMode.Color
            "luminosity" -> KiteBlendMode.Luminosity
            // Compositing and Blending 2, 6.1.
            "plus-lighter" -> KiteBlendMode.Plus
            else -> KiteBlendMode.Normal
        }

        /** Elements whose opacity composites their children as one group. */
        private val SEPARATE = listOf("translate", "rotate", "scale")

        /** The values of `transform-box` that mean the viewport, which is the initial one for an SVG element. */
        private val VIEW_BOX = setOf(null, "view-box")

        /** The most elements that one image measures for the boxes of its transforms. */
        private const val MAX_BOX_ELEMENTS = 1_000_000

        /** The spans of a text. An `a` in one is another (see [isTextPart]). */
        private val TEXT_PARTS = setOf("tspan", "textpath")

        /** Whether [el] is a part of the text around it, which has no place and no transform of its own. */
        internal fun isTextPart(el: KiteXmlNode.Element): Boolean = when (el.tag.lowercase()) {
            in TEXT_PARTS -> true
            "a" -> generateSequence(el.parent) { it.parent }.any { it.tag.equals("text", ignoreCase = true) }
            else -> false
        }

        /** How many SVGs an image keeps for its `<image>`s. */
        private const val MAX_DRAWINGS = 64

        internal val CONTAINERS = setOf("svg", "g", "a", "switch", "use")

        /** Direct children a `<switch>` may choose between. */
        internal val RENDERABLE = setOf(
            "svg", "g", "a", "switch", "use", "image", "text", "path", "rect",
            "circle", "ellipse", "line", "polyline", "polygon", "foreignobject",
        )

        /** True when [bytes] open like an SVG file, or like an `.svgz`, which is one in gzip. */
        public fun isSvg(bytes: ByteArray): Boolean {
            if (KiteGzip.isGzip(bytes)) return KiteGzip.decodeStart(bytes).let { it.isNotEmpty() && !KiteGzip.isGzip(it) && isSvg(it) }
            val head = TextEncoding.decode(bytes.copyOfRange(0, minOf(bytes.size, 512)))
            if (head.contains("<svg")) return true
            // XML 1.0, 2.8: the prolog, a declaration, comments, processing instructions and a
            // DOCTYPE whose internal subset may be any length, comes before the root element, so
            // an Illustrator export puts <svg past the first 512 bytes (#740).
            val window = TextEncoding.decode(bytes.copyOfRange(0, minOf(bytes.size, PROLOG_WINDOW)))
            return rootElementName(window)?.substringAfter(':') == "svg"
        }

        /** How far [isSvg] reads to get past a long prolog. */
        private const val PROLOG_WINDOW = 1 shl 16

        /** The name of the first element of [xml] after its prolog, or null when the prolog does not end in it. */
        private fun rootElementName(xml: String): String? {
            var i = 0
            val n = xml.length
            while (i < n) {
                val c = xml[i]
                when {
                    c.isWhitespace() || c == '\uFEFF' -> i++
                    xml.startsWith("<?", i) -> i = xml.indexOf("?>", i + 2).takeIf { it >= 0 }?.plus(2) ?: return null
                    xml.startsWith("<!--", i) -> i = xml.indexOf("-->", i + 4).takeIf { it >= 0 }?.plus(3) ?: return null
                    xml.startsWith("<!", i) -> {
                        // A DOCTYPE: its quoted literals and its internal subset may hold a '>'.
                        var j = i + 2
                        var depth = 0
                        while (j < n) {
                            val d = xml[j]
                            if (d == '"' || d == '\'') { j = xml.indexOf(d, j + 1).takeIf { it >= 0 } ?: return null }
                            else if (d == '[') depth++
                            else if (d == ']') depth--
                            else if (d == '>' && depth <= 0) break
                            j++
                        }
                        if (j >= n) return null
                        i = j + 1
                    }
                    c == '<' -> {
                        var j = i + 1
                        while (j < n && !xml[j].isWhitespace() && xml[j] != '>' && xml[j] != '/') j++
                        return xml.substring(i + 1, j)
                    }
                    else -> return null
                }
            }
            return null
        }

        /** Parse a whole `.svg` file, or null when there is no `<svg>` in it. */
        public fun parse(bytes: ByteArray): SvgImage? {
            val root = runCatching { KiteXml.parse(TextEncoding.decode(bytes)) }.getOrNull() ?: return null
            return findSvg(root)?.let { fromElement(it) }
        }

        /** Build from an already-parsed `<svg>` element (inline SVG in XHTML). */
        public fun fromElement(svg: KiteXmlNode.Element): SvgImage? = fromElement(svg, null)

        /**
         * Build from an `<svg>` element that a host document includes, such as an inline SVG in
         * XHTML, whose style sheets style its elements too (#509). [hostStyle] gives what the
         * host's style sheets declare for an element, as a `style` attribute holds it, or null for
         * nothing. Those declarations outrank presentation attributes and yield to the SVG's own
         * `<style>` rules, which come later in the document, unless they are important.
         */
        public fun fromElement(svg: KiteXmlNode.Element, hostStyle: ((KiteXmlNode.Element) -> String?)?): SvgImage? =
            fromElement(svg, hostStyle, null)

        /**
         * [fromElement] whose `<image>` elements ask [images] for their picture first, by their
         * `href`, so a host that holds an image decoded hands it over without a file.
         */
        public fun fromElement(
            svg: KiteXmlNode.Element,
            hostStyle: ((KiteXmlNode.Element) -> String?)?,
            images: ((String) -> KiteImageData?)?,
        ): SvgImage? = build(svg, hostStyle, images)

        /**
         * [fromElement] for an inline SVG of the document that [siblings] indexes, with the styles
         * that document gives it. A paint, a `<use>` or a clip path can name an element of another
         * SVG there, also of one that is not displayed.
         */
        public fun fromElement(svg: KiteXmlNode.Element, siblings: SvgSiblings): SvgImage? =
            build(svg, siblings.hostStyle, siblings = siblings)

        internal fun build(
            svg: KiteXmlNode.Element,
            hostStyle: ((KiteXmlNode.Element) -> String?)?,
            images: ((String) -> KiteImageData?)? = null,
            live: Boolean = false,
            siblings: SvgSiblings? = null,
        ): SvgImage? {
            if (!svg.tag.equals("svg", true)) return null
            // The XHTML parser lower-cases attribute names, so camelCase SVG
            // attributes (viewBox) arrive as "viewbox".
            val vb = (svg.attrs["viewBox"] ?: svg.attrs["viewbox"])?.let { s ->
                val n = numbers(s)
                if (n.size >= 4 && n.take(4).all(Double::isFinite)) {
                    doubleArrayOf(n[0], n[1], n[2], n[3])
                } else {
                    null
                }
            }
            val givenW = svg.attrs["width"]?.let { lenOrNull(it) }
            val givenH = svg.attrs["height"]?.let { lenOrNull(it) }
            // The viewBox gives the svg its aspect ratio, so one given side makes the other
            // (SVG 2, 8.2, #566). Its extent stands for a size only when neither side is given.
            val ratio = vb?.takeIf { it[2] > 0 && it[3] > 0 }?.let { it[3] / it[2] }
            val w = givenW ?: givenH?.let { h -> ratio?.let { h / it } } ?: vb?.get(2) ?: 300.0
            val h = givenH ?: givenW?.let { w -> ratio?.let { w * it } } ?: vb?.get(3) ?: 150.0
            if (!w.isFinite() || !h.isFinite() || w <= 0 || h <= 0) return null
            return SvgImage(svg, w, h, givenW != null || givenH != null || ratio == null, vb, hostStyle, images, live, siblings)
        }

        internal fun findSvg(el: KiteXmlNode.Element): KiteXmlNode.Element? {
            val pending = ArrayList<KiteXmlNode.Element>()
            pending.add(el)
            while (pending.isNotEmpty()) {
                val current = pending.removeAt(pending.lastIndex)
                if (current.tag.equals("svg", true)) return current
                for (i in current.children.indices.reversed()) {
                    (current.children[i] as? KiteXmlNode.Element)?.let(pending::add)
                }
            }
            return null
        }

        /** A root width or height in user units, or null for a percentage or junk. */
        private fun lenOrNull(raw: String): Double? = lengthOrNull(raw, 16.0)

        /**
         * A list of lengths such as `x="10 20 30"`, or null when the attribute is absent,
         * empty, or holds a value it cannot read (then the attribute is ignored).
         */
        private fun lengthList(raw: String?, fontSize: Double, reference: Double): List<Double>? {
            val parts = raw?.trim()?.split(LIST_SEPARATOR)?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() } ?: return null
            return parts.map { part -> lengthIn(part, fontSize, reference) ?: return null }
        }

        private val LIST_SEPARATOR = Regex("[ \\t\\n\\u000B\\u000C\\r,]+")

        /** An `<image>` width or height in user units, or null for `auto` and for a value it cannot read. */
        internal fun imageSizeOrNull(raw: String, fontSize: Double, reference: Double): Double? {
            val s = raw.trim()
            return if (s == "auto") null else lengthIn(s, fontSize, reference)
        }

        internal fun parseLen(raw: String, fontSize: Double = 16.0, reference: Double = 0.0): Double =
            lengthIn(raw, fontSize, reference) ?: 0.0

        /** A length or a percentage of [reference] in user units, or null for a value it cannot read. */
        private fun lengthIn(raw: String, fontSize: Double, reference: Double): Double? {
            val s = raw.trim()
            return if (s.endsWith('%')) {
                s.dropLast(1).toDoubleOrNull()?.takeIf { it.isFinite() }?.let { it * reference / 100.0 }
            } else lengthOrNull(s, fontSize)
        }

        /**
         * A length in user units, which are CSS pixels: 96 to the inch, so a point
         * is 4/3 of one (SVG 2, 8.9; CSS Values 3, 6.2), and em is [fontSize] (#178).
         * Null for a percentage, which needs the viewport, and for junk.
         */
        internal fun lengthOrNull(raw: String, fontSize: Double): Double? {
            val s = raw.trim()
            s.toDoubleOrNull()?.let { return it }
            val unit = s.takeLastWhile { it.isLetter() || it == '%' }
            val value = s.dropLast(unit.length).trim().toDoubleOrNull() ?: return null
            return when (unit.lowercase()) {
                "px" -> value
                "pt" -> value * 4.0 / 3.0
                "pc" -> value * 16.0
                "in" -> value * 96.0
                "cm" -> value * 96.0 / 2.54
                "mm" -> value * 96.0 / 25.4
                "q" -> value * 96.0 / 101.6
                "em" -> value * fontSize
                "ex" -> value * fontSize / 2.0
                else -> null
            }
        }

        internal fun numbers(s: String): DoubleArray {
            val out = ArrayList<Double>()
            var i = 0
            val n = s.length
            while (i < n) {
                val end = numberEnd(s, i)
                if (end > i) {
                    s.substring(i, end).toDoubleOrNull()?.let { out.add(it) }
                    i = end
                } else i++
            }
            return out.toDoubleArray()
        }

        /** [numbers] when every one is finite, else null: a list attribute with `1e400` in it is in error (#737). */
        private fun finiteNumbers(s: String): DoubleArray? = numbers(s).takeIf { a -> a.all { it.isFinite() } }

        /**
         * The end of the number that starts at [from] in [s], or [from] when none does. SVG 2, 9.3.9:
         * a number has one dot at most, so `.5.5` is two numbers, and an exponent needs a digit (#696).
         */
        internal fun numberEnd(s: String, from: Int): Int {
            var i = from
            val n = s.length
            if (i < n && (s[i] == '-' || s[i] == '+')) i++
            val intStart = i
            while (i < n && s[i].isDigit()) i++
            var digits = i > intStart
            if (i < n && s[i] == '.') {
                val fracStart = i + 1
                var j = fracStart
                while (j < n && s[j].isDigit()) j++
                if (j > fracStart || digits) { i = j; digits = digits || j > fracStart }
            }
            if (!digits) return from
            if (i < n && (s[i] == 'e' || s[i] == 'E')) {
                var j = i + 1
                if (j < n && (s[j] == '-' || s[j] == '+')) j++
                val expStart = j
                while (j < n && s[j].isDigit()) j++
                if (j > expStart) i = j
            }
            return i
        }

        // Compose A ∘ B (apply B first, then A) in PDF affine convention.
        internal fun compose(a: KiteMatrix, b: KiteMatrix): KiteMatrix = KiteMatrix(
            a.a * b.a + a.c * b.b,
            a.b * b.a + a.d * b.b,
            a.a * b.c + a.c * b.d,
            a.b * b.c + a.d * b.d,
            a.a * b.e + a.c * b.f + a.e,
            a.b * b.e + a.d * b.f + a.f,
        )

        /** The matrix of a `transform` attribute, with what is in error in it left out. */
        internal fun parseTransform(s: String): KiteMatrix = CssTransform.matrixOf(CssTransform.parse(s, 16.0, lenient = true).orEmpty(), 0.0, 0.0)

        internal fun fontSpecOf(family: String?, weight: String?, style: String?, inherited: FontSpec): FontSpec {
            if (family == null && weight == null && style == null) return inherited
            val fam = family?.lowercase()?.let { f ->
                when {
                    "mono" in f || "courier" in f -> KiteFontFamily.Monospace
                    "sans" in f || "arial" in f || "helvetica" in f -> KiteFontFamily.SansSerif
                    "serif" in f || "times" in f || "georgia" in f -> KiteFontFamily.Serif
                    else -> null
                }
            } ?: inherited.family
            val bold = weight?.let { it == "bold" || (it.toIntOrNull() ?: 400) >= 600 } ?: inherited.bold
            val italic = style?.let { it == "italic" || it == "oblique" } ?: inherited.italic
            return FontSpec(fam, bold, italic, family ?: inherited.name)
        }

        /** The commands of an SVG path's `d` attribute, up to the first one in error (SVG 2, 9.5.4). */
        public fun parsePathData(d: String): KitePath = parsePath(d)

        /**
         * The advance of [text] at [fontSize] in user units, as `<text>` lays it out: in the standard-font
         * metrics for the family, weight and style that `font-family`, `font-weight` and `font-style` name.
         */
        public fun textAdvance(text: String, fontFamily: String?, fontWeight: String?, fontStyle: String?, fontSize: Double): Double =
            SvgText.width(SvgText.glyphs(text, fontSpecOf(fontFamily, fontWeight, fontStyle, FontSpec.SansSerif)), fontSize)

        // ---- SVG path `d` parser --------------------------------------------

        private fun parsePath(d: String): KitePath {
            val b = KitePath.Builder()
            val t = PathScanner(d)
            var cx = 0.0; var cy = 0.0     // current point
            var sx = 0.0; var sy = 0.0     // subpath start
            var pcx = 0.0; var pcy = 0.0   // last cubic control (for S)
            var pqx = 0.0; var pqy = 0.0   // last quad control (for T)
            var prev = ' '
            var open = false
            try {
            while (t.hasCmd()) {
                val cmd = t.cmd()
                val rel = cmd.isLowerCase()
                when (cmd.uppercaseChar()) {
                    'M' -> {
                        var first = true
                        while (t.hasNum()) {
                            var x = t.num(); var y = t.num()
                            if (rel) { x += cx; y += cy }
                            cx = x; cy = y
                            if (first) { b.moveTo(cx, cy); sx = cx; sy = cy; open = true; first = false } else b.lineTo(cx, cy)
                        }
                    }
                    'L' -> while (t.hasNum()) { var x = t.num(); var y = t.num(); if (rel) { x += cx; y += cy }; cx = x; cy = y; b.lineTo(cx, cy) }
                    'H' -> while (t.hasNum()) { var x = t.num(); if (rel) x += cx; cx = x; b.lineTo(cx, cy) }
                    'V' -> while (t.hasNum()) { var y = t.num(); if (rel) y += cy; cy = y; b.lineTo(cx, cy) }
                    'C' -> while (t.hasNum()) {
                        var x1 = t.num(); var y1 = t.num(); var x2 = t.num(); var y2 = t.num(); var x = t.num(); var y = t.num()
                        if (rel) { x1 += cx; y1 += cy; x2 += cx; y2 += cy; x += cx; y += cy }
                        b.curveTo(x1, y1, x2, y2, x, y); pcx = x2; pcy = y2; cx = x; cy = y
                    }
                    'S' -> while (t.hasNum()) {
                        var x2 = t.num(); var y2 = t.num(); var x = t.num(); var y = t.num()
                        if (rel) { x2 += cx; y2 += cy; x += cx; y += cy }
                        val x1 = if (prev.uppercaseChar() in "CS") 2 * cx - pcx else cx
                        val y1 = if (prev.uppercaseChar() in "CS") 2 * cy - pcy else cy
                        b.curveTo(x1, y1, x2, y2, x, y); pcx = x2; pcy = y2; cx = x; cy = y; prev = cmd
                    }
                    'Q' -> while (t.hasNum()) {
                        var x1 = t.num(); var y1 = t.num(); var x = t.num(); var y = t.num()
                        if (rel) { x1 += cx; y1 += cy; x += cx; y += cy }
                        b.quadTo(x1, y1, x, y); pqx = x1; pqy = y1; cx = x; cy = y
                    }
                    'T' -> while (t.hasNum()) {
                        var x = t.num(); var y = t.num()
                        if (rel) { x += cx; y += cy }
                        val x1 = if (prev.uppercaseChar() in "QT") 2 * cx - pqx else cx
                        val y1 = if (prev.uppercaseChar() in "QT") 2 * cy - pqy else cy
                        b.quadTo(x1, y1, x, y); pqx = x1; pqy = y1; cx = x; cy = y; prev = cmd
                    }
                    'A' -> while (t.hasNum()) {
                        val rx = t.num(); val ry = t.num(); val rot = t.num(); val large = t.flag(); val sweep = t.flag()
                        var x = t.num(); var y = t.num()
                        if (rel) { x += cx; y += cy }
                        arcTo(b, cx, cy, rx, ry, rot, large, sweep, x, y); cx = x; cy = y
                    }
                    'Z' -> { if (open) { b.close(); cx = sx; cy = sy; open = false } }
                    // An unknown command is in error, and ends the path (SVG 2, 9.5.4).
                    else -> throw PathEnd
                }
                prev = cmd
            }
            } catch (_: PathEnd) {
                // The path draws up to the last command read without error.
            }
            return b.build()
        }

        /** Append an elliptical arc (SVG endpoint parameterisation) as cubic béziers. */
        private fun arcTo(
            b: KitePath.Builder, x0: Double, y0: Double, rxIn: Double, ryIn: Double,
            rotDeg: Double, large: Boolean, sweep: Boolean, x: Double, y: Double,
        ) {
            // SVG 1.1, F.6.2: an arc that ends where it starts is omitted (#701).
            if (x0 == x && y0 == y) return
            var rx = abs(rxIn); var ry = abs(ryIn)
            if (rx == 0.0 || ry == 0.0) { b.lineTo(x, y); return }
            val phi = rotDeg * PI / 180.0
            val cosP = cos(phi); val sinP = sin(phi)
            val dx = (x0 - x) / 2.0; val dy = (y0 - y) / 2.0
            val x1p = cosP * dx + sinP * dy
            val y1p = -sinP * dx + cosP * dy
            var lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry)
            if (lambda > 1.0) { val s = sqrt(lambda); rx *= s; ry *= s }
            val sign = if (large != sweep) 1.0 else -1.0
            var num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
            if (num < 0) num = 0.0
            val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
            val co = if (den == 0.0) 0.0 else sign * sqrt(num / den)
            val cxp = co * rx * y1p / ry
            val cyp = -co * ry * x1p / rx
            val cxc = cosP * cxp - sinP * cyp + (x0 + x) / 2.0
            val cyc = sinP * cxp + cosP * cyp + (y0 + y) / 2.0
            val t1 = angle(1.0, 0.0, (x1p - cxp) / rx, (y1p - cyp) / ry)
            var dTheta = angle((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
            if (!sweep && dTheta > 0) dTheta -= 2 * PI
            if (sweep && dTheta < 0) dTheta += 2 * PI
            val segs = ceil(abs(dTheta) / (PI / 2.0)).toInt().coerceAtLeast(1)
            val delta = dTheta / segs
            val tk = 4.0 / 3.0 * kotlin.math.tan(delta / 4.0)
            var theta = t1
            for (s in 0 until segs) {
                val cosT = cos(theta); val sinT = sin(theta)
                val cosT2 = cos(theta + delta); val sinT2 = sin(theta + delta)
                val e1x = cxc + rx * cosP * cosT - ry * sinP * sinT
                val e1y = cyc + rx * sinP * cosT + ry * cosP * sinT
                val e2x = cxc + rx * cosP * cosT2 - ry * sinP * sinT2
                val e2y = cyc + rx * sinP * cosT2 + ry * cosP * sinT2
                val d1x = -rx * cosP * sinT - ry * sinP * cosT
                val d1y = -rx * sinP * sinT + ry * cosP * cosT
                val d2x = -rx * cosP * sinT2 - ry * sinP * cosT2
                val d2y = -rx * sinP * sinT2 + ry * cosP * cosT2
                b.curveTo(e1x + tk * d1x, e1y + tk * d1y, e2x - tk * d2x, e2y - tk * d2y, e2x, e2y)
                theta += delta
            }
        }

        private fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = ux * vx + uy * vy
            val len = sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
            var a = kotlin.math.acos((dot / len).coerceIn(-1.0, 1.0))
            if (ux * vy - uy * vx < 0) a = -a
            return a
        }
    }

    /** Cursor over an SVG path `d` string: command letters + numbers with SVG's lax separators. */
    private class PathScanner(private val s: String) {
        private var i = 0
        private fun skipSep() { while (i < s.length && (s[i] == ',' || s[i].isWhitespace())) i++ }
        fun hasCmd(): Boolean { skipSep(); return i < s.length }
        fun cmd(): Char { skipSep(); return s[i++] }
        fun hasNum(): Boolean {
            skipSep()
            if (i >= s.length) return false
            val c = s[i]
            return c.isDigit() || c == '-' || c == '+' || c == '.'
        }
        /** The next number, or [PathEnd] when none can be read: the path ends there (SVG 2, 9.5.4; #696). */
        fun num(): Double {
            skipSep()
            val end = numberEnd(s, i)
            val v = if (end > i) s.substring(i, end).toDoubleOrNull() else null
            if (v == null || !v.isFinite()) throw PathEnd
            i = end
            return v
        }

        /** An arc flag: exactly one character, `0` or `1`, so `0110` is two flags and a number (SVG 2, 9.3.9). */
        fun flag(): Boolean {
            skipSep()
            if (i >= s.length || (s[i] != '0' && s[i] != '1')) throw PathEnd
            return s[i++] == '1'
        }
    }

    /** Ends a path at the first command in error, which keeps what was read before it (SVG 2, 9.5.4). */
    private object PathEnd : RuntimeException() {
        private fun readResolve(): Any = PathEnd
    }

}
