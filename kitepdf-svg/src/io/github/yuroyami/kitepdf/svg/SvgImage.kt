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
import io.github.yuroyami.kitepdf.core.render.KiteImageAnimation
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.layerBox
import io.github.yuroyami.kitepdf.core.render.pdfStrokeStyle
import io.github.yuroyami.kitepdf.core.render.strokedBounds
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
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
import kotlin.math.floor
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
 * typeface, because SVG ships no font file of its own. It stands in the order of the
 * Unicode Bidirectional Algorithm, with `direction` and `unicode-bidi`, and follows
 * `letter-spacing`, `word-spacing`, `textLength`, `dominant-baseline`, `baseline-shift`
 * and `text-decoration`.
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
    /** What [inherited] gives a copy, or a tree of a script, whose root the document does not know. */
    private val given: SvgInherited? = null,
    /** The pictures of its `<image>`s that it read. A copy shares them, so an animated one shows the frame of its player there too. */
    private val pictures: SvgPictureCache = SvgPictureCache(PICTURE_BYTES),
    /** True where [viewBox] is the size of a picture that has none, which fills any box (see [inUsedBox]). */
    private val stretches: Boolean = false,
) {

    /** What the outermost `<svg>` inherits from the document around it. */
    internal val inherited: SvgInherited by lazy { given ?: SvgInherited(siblings?.hostVariables?.invoke(root), siblings?.hostFont?.invoke(root)) }

    /** The `<svg>` element that this image draws, which a host finds the image of an element by. */
    @KiteRawApi
    public val source: KiteXmlNode.Element get() = root

    internal val styles: SvgStyles by lazy { SvgStyles(root, hostStyle, inherited.variables, live, CssMedia(width, height)) }

    /**
     * The opacity that the document around the SVG gives the box of the outermost `<svg>`, so that it does not
     * apply twice (#1414). An animation puts another one on a copy, which then applies as its share of this one.
     */
    private var boxOpacity: Double? = null
        get() = if (siblings == null) null else field ?: SvgStyles.alphaValue(styleOrAttr(root, "opacity"))

    /** The transform that the document gives that box, as [boxOpacity] is its opacity (#1463). */
    private var boxTransform: KiteMatrix? = null
        get() = if (siblings == null) null else field ?: transformOf(root, resolvePaint(root, rootPaint, container = true), 0)

    /** What [m], the transform of the outermost `<svg>`, still has to do inside the box that the document transforms. */
    private fun insideBox(m: KiteMatrix?): KiteMatrix? {
        val box = boxTransform ?: return m
        return if (m == box) null else box.invert()?.concat(m ?: KiteMatrix.IDENTITY)
    }

    /**
     * Whether what lies outside the viewport shows, which it does for an outermost `<svg>` of a document with
     * `overflow: visible` (CSS Overflow 3, 3; SVG 2, 14.3.3). A file of its own fills its page.
     */
    private val spills: Boolean
        get() = siblings != null && styleOrAttr(root, "overflow")?.trim()?.lowercase() == "visible"

    /** Whether an id led into another SVG, whose elements have the styles of that SVG. */
    private var usesSiblings = false

    /** The units an element without a font size of its own or of an ancestor's has. The root's size gives the rem. */
    internal val baseUnits: SvgUnits get() = if (live) unitsNow() else fixedUnits
    private val fixedUnits: SvgUnits by lazy { unitsNow() }

    private fun unitsNow(): SvgUnits {
        // An outermost svg of a document counts from the font around it (#1421), and a file of its own is its own root.
        inherited.font?.let { return SvgUnits(em = it.size, rem = it.rootSize, width = width, height = height) }
        val initial = SvgUnits(width = width, height = height)
        return SvgUnits(rem = resolvePaint(root, Paint(units = initial)).fontSize, width = width, height = height)
    }

    /** The units of the `width` and `height` of the root, which count from its own font size as every length of an element does (CSS Values 4, 6.1). */
    private fun rootUnits(): SvgUnits = unitsNow().let { it.withFont(resolvePaint(root, Paint(units = it)).fontSize) }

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
        return SvgImage(copy, width, height, hasIntrinsicSize, box ?: viewBox, hostStyle, images, live = true, siblings, inherited, pictures, stretches && box == null)
            .also { it.boxOpacity = boxOpacity; it.boxTransform = boxTransform }
    }

    /**
     * This image for a box of [width] by [height] CSS pixels that a layout gave it. That box is the viewport of an
     * outermost `<svg>`: its viewBox fits into it, and without one its content keeps its size (SVG 2, 8.2). A clip
     * path, a mask and a filter of the `<svg>` count in its pixels. The SVG of a picture that has no viewBox fills
     * the box instead, which an `<img>` does.
     */
    @KiteRawApi
    public fun inUsedBox(width: Double, height: Double): SvgImage = inUsedBox(width, height, stretch = siblings == null)

    /** [inUsedBox] that fills the box with an image without a viewBox for [stretch]. */
    internal fun inUsedBox(width: Double, height: Double, stretch: Boolean): SvgImage {
        val same = abs(width - this.width) < 1e-6 && abs(height - this.height) < 1e-6
        if (same || !(width > 0.0 && height > 0.0) || !width.isFinite() || !height.isFinite()) return this
        val fills = stretches || stretch && viewBox?.let { it[2] > 0 && it[3] > 0 } != true
        val box = if (fills && !stretches) doubleArrayOf(0.0, 0.0, this.width, this.height) else viewBox
        return SvgImage(root, width, height, hasIntrinsicSize, box, hostStyle, images, live, siblings, inherited, pictures, fills)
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
     * draw, which is what a self-contained file uses. A picture that was read stays with this
     * image for its next draws, within a budget of bytes, so every call resolves an `href` alike.
     */
    public fun render(
        canvas: KiteCanvas,
        ctm: KiteMatrix,
        loadResource: ((String) -> ByteArray?)? = null,
    ): Unit = render(canvas, ctm, Resources(loadResource), stop = null)

    /**
     * [render] that asks [loadPicture] for the decoded picture of an `<image>` or an `<feImage>`
     * first, by its `href`. A host that draws many SVGs keeps their pictures within one budget of
     * its own that way. [loadResource] reads the ones it answers null for, such as another SVG.
     */
    public fun render(
        canvas: KiteCanvas,
        ctm: KiteMatrix,
        loadResource: ((String) -> ByteArray?)?,
        loadPicture: ((String) -> KiteImageData?)?,
    ): Unit = render(canvas, ctm, Resources(loadResource, loadPicture), stop = null)

    /** Whether the `<svg>` has a viewBox, which fits its content into any box. Without one the content keeps its size. */
    @KiteRawApi
    public val hasViewBox: Boolean get() = viewBox?.let { it[2] > 0 && it[3] > 0 } == true

    /** Whether a clip, a mask or a filter of the outermost `<svg>` of a document applies to the whole box that its page paints. */
    @KiteRawApi
    public val hasBoxEffect: Boolean
        get() = siblings != null && BOX_EFFECTS.any { name -> styleOrAttr(root, name)?.trim()?.lowercase().let { it != null && it != "none" } }

    /** [render] of the outermost `<svg>` of a document with [frame], what the page paints around it, inside its clip, its mask and its filter. */
    @KiteRawApi
    public fun render(
        canvas: KiteCanvas,
        ctm: KiteMatrix,
        loadResource: ((String) -> ByteArray?)?,
        loadPicture: ((String) -> KiteImageData?)?,
        frame: SvgFrame,
    ): Unit = render(canvas, ctm, Resources(loadResource, loadPicture), stop = null, frame = frame)

    /** [render] that stops before the next element once [stop] reads true (#370). [depth] is how deep the walk around this image is already. */
    internal fun render(
        canvas: KiteCanvas,
        ctm: KiteMatrix,
        load: Resources,
        stop: KiteCancellation?,
        depth: Int = 0,
        pictureDepth: Int = 0,
        frame: SvgFrame? = null,
    ) {
        // One budget of elements for the whole render, the <use> instances included (#991).
        val budget = stop as? RenderBudget ?: RenderBudget(stop)
        val vb = viewBox?.takeIf { it[2] > 0 && it[3] > 0 }
        val fit = outerFit()
        // The outermost svg of a document clips to its box unless its overflow is visible (#1414).
        // With a frame that clip is inside the frame and the effects, see [paintFramed].
        val clip = frame == null && if (siblings != null) !spills else fit?.slice == true
        if (clip) canvas.pushClip(KitePath.Builder().apply { rectangle(0.0, 0.0, width, height) }.build(), ctm, evenOdd = false)
        try {
            rootPaint = Paint(units = baseUnits, viewport = ctm, viewportWidth = vb?.get(2) ?: width, viewportHeight = vb?.get(3) ?: height, pictureDepth = pictureDepth, frame = frame)
            walk(root, if (fit == null) ctm else compose(ctm, fit.matrix), rootPaint, canvas, load, depth, stop = budget)
        } finally {
            if (clip) canvas.popClip()
        }
    }

    /**
     * Where the links of the image are, in the space of [ctm]: each `<a>` with an `href` over
     * the box of what it draws, and the box of each element with an `id` (#433).
     */
    internal fun links(ctm: KiteMatrix): SvgLinkCanvas = SvgLinkCanvas().also { render(it, ctm, Resources(), stop = null) }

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

    /**
     * The animated pictures of this image and of the SVGs in it, each still on its first frame until
     * a player moves it (#939). It reads the pictures that no draw has read yet, with [loadResource]
     * and [loadPicture] as [render] takes them, and keeps them for the draws, so call it off the main thread.
     */
    public fun animations(
        loadResource: ((String) -> ByteArray?)? = null,
        loadPicture: ((String) -> KiteImageData?)? = null,
    ): List<KiteImageAnimation> {
        val out = LinkedHashSet<KiteImageAnimation>()
        moving(Resources(loadResource, loadPicture), 0, out)
        return out.toList()
    }

    private fun moving(load: Resources, depth: Int, out: MutableSet<KiteImageAnimation>) {
        for (href in pictureNames()) {
            // The one picture format of the web that never moves is not worth a decode here.
            if (href.startsWith("data:image/jp", ignoreCase = true) || JPEG_NAME.containsMatchIn(href)) continue
            val picture = pictureOf(href, load) ?: continue
            cacheOf(load).animationOf(href, picture)?.let(out::add)
            if (depth < MAX_PICTURE_NESTING) picture.svg?.moving(Resources(cache = cacheOf(load)), depth + 1, out)
        }
    }

    /** The `href` of each `<image>`, and of each `<feImage>` that names a picture. */
    private fun pictureNames(): Set<String> {
        val out = LinkedHashSet<String>()
        val pending = arrayListOf(root)
        while (pending.isNotEmpty()) {
            val el = pending.removeAt(pending.lastIndex)
            if (el.tag.lowercase() in PICTURES) el.attrs["href"]?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("#") }?.let(out::add)
            for (i in el.children.indices.reversed()) (el.children[i] as? KiteXmlNode.Element)?.let(pending::add)
        }
        return out
    }

    /**
     * Where the pictures of `<image>` and `<feImage>` come from: files by [bytes], and decoded ones by
     * [picture]. An SVG inside another keeps its own in the [cache] of the outermost, so a file of many
     * SVGs has one budget (#1356).
     */
    internal class Resources(
        val bytes: ((String) -> ByteArray?)? = null, val picture: ((String) -> KiteImageData?)? = null, val cache: SvgPictureCache? = null,
    )

    private fun cacheOf(load: Resources): SvgPictureCache = load.cache ?: pictures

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
        /** What the relative units of a length resolve to here, the font size of the element among them. */
        val units: SvgUnits = SvgUnits(),
        val fontSpec: FontSpec = FontSpec.SansSerif,
        val textAnchor: String? = null,
        /** `letter-spacing` and `word-spacing` in user units, inherited (CSS Text 3, 8). */
        val letterSpacing: Double = 0.0,
        val wordSpacing: Double = 0.0,
        /** `dominant-baseline`, inherited (SVG 2, 11.10.2). */
        val dominantBaseline: String = "auto",
        /** `direction: rtl`, inherited. */
        val rightToLeft: Boolean = false,
        /** Whether the white space of a text stays, by `white-space` or `xml:space`, inherited. */
        val keepsSpace: Boolean = false,
        /** The lines that `text-decoration` draws here, each with the paint of the element that asks for them. */
        val decorations: List<TextDecoration> = emptyList(),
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
        /** `paint-order`, inherited (SVG 2, 13.8; #1361). */
        val order: List<SvgStyles.PaintStep> = SvgStyles.PaintStep.entries,
        /** `vector-effect: non-scaling-stroke` of this element, which does not inherit: the stroke is in the units of the picture (SVG 2, 8.13). */
        val fixedStroke: Boolean = false,
        /** The author's length of this element's path, which its dashes count in, or null (SVG 2, 9.6). */
        val pathLength: Double? = null,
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
        /** How many `<image>` elements this picture is inside, which bounds an SVG that holds SVGs (#1356). */
        val pictureDepth: Int = 0,
        /** What the page paints around the outermost svg, for that element alone. */
        val frame: SvgFrame? = null,
        /** The uses the walk is inside, each with its target after it, for the cycle check of drawUse (#991). */
        val useTargets: List<KiteXmlNode.Element> = emptyList(),
        /** The size that a `<use>` gives the `<svg>` it references, for that element alone (#1371). */
        val useSize: UseSize? = null,
        /** The custom properties of an element that a `<use>` shows, which inherits them from there. Null for one in its own place. */
        val variables: SvgVariables? = null,
        /** What the variables of this render may still take. */
        val variableBudget: SvgVariables.Budget = SvgVariables.Budget(),
    ) {
        val fontSize: Double get() = units.em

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

    /** The `text-decoration` of one element: its lines and the paint that they take (SVG 2, 11.10.3). */
    internal class TextDecoration(val lines: Set<String>, val paint: Paint)

    /** The `width` and `height` of a `<use>` in user units, each null when it has none to give. */
    internal data class UseSize(val width: Double?, val height: Double?)

    // The canvas travels as a parameter, exactly like ctm and Paint: a field
    // here made render() non-reentrant, so two concurrent renders of the same
    // SvgImage hijacked each other's destination and silently dropped shapes.
    private fun walk(
        el: KiteXmlNode.Element,
        parentCtm: KiteMatrix,
        parent: Paint,
        canvas: KiteCanvas,
        load: Resources,
        depth: Int,
        stop: KiteCancellation? = null,
    ) {
        if (stop?.isCancelled() == true) return
        if (depth > MAX_DEPTH) return                       // a backstop under the cycle check of drawUse
        if (stop is RenderBudget && !stop.take()) return
        val scope = scopeUnder(el, parent)
        // A document has no box for an svg that its styles do not display, and the attribute says nothing there (SVG 2, 14.6).
        if (isDisplayNone(el, scope) && !(el === root && siblings != null)) return
        val container = el.tag.lowercase() in CONTAINERS
        val resolved = resolvePaint(el, parent, container)
        val ctm = transformOf(el, resolved, depth).let { if (el === root) insideBox(it) else it }?.let { compose(parentCtm, it) } ?: parentCtm
        // SVG 1.1, 14.5: a container's opacity composites its children once, as
        // one offscreen group, so where two of its shapes overlap no darker seam
        // shows (#91). A single shape's own opacity stays a per-paint alpha, unless
        // it paints both a fill and a stroke: opacity applies to the element as a
        // whole, so the inner half of the stroke must not stack on the fill (CSS
        // Color 4, 3.2; #720). A filter applies the opacity itself, after it runs.
        val opacity = (SvgStyles.alphaValue(styleOrAttr(el, "opacity", scope)) ?: 1.0).let { own ->
            val box = if (el === root) boxOpacity else null
            if (box == null) own else if (box > 0.0) (own / box).coerceAtMost(1.0) else 1.0
        }
        val ownOpacity = if (container) 1.0 else opacity
        val shapeGroup = !container && ownOpacity < 1.0 && styleOrAttr(el, "filter", scope) == null &&
            (resolved.fill != null || resolved.fillRef != null) && (resolved.stroke != null || resolved.strokeRef != null) && resolved.strokeW > 0.0
        val paint = if (shapeGroup) resolved.copy(opacity = parent.opacity) else resolved
        val groupAlpha = if (container) opacity else if (shapeGroup) ownOpacity else 1.0
        // Compositing and Blending 1, 3.2 and 3.3: mix-blend-mode blends what the element draws
        // with what is under it, and isolation stops the blends inside a group at its edge.
        val blend = blendModeOf(styleOrAttr(el, "mix-blend-mode", scope))
        val group = groupAlpha < 1.0 || blend != KiteBlendMode.Normal ||
            (container && styleOrAttr(el, "isolation", scope)?.trim()?.lowercase() == "isolate")
        val clips = clipPathsOf(el, ctm, paint, canvas, load, (stop as? RenderBudget)?.clips ?: ClipWork(stop))
        // Filter Effects 1, 7.1: the filter applies to what the element draws, before its clip, mask and opacity. So
        // the clips open around its result, or it would see no more of the element than they leave.
        val filter = filterOf(el, paint, parent, container, load)
        val late = if (filter != null && canvas !is SvgLinkCanvas) clips else emptyList()
        val early = if (late.isEmpty()) clips else emptyList()
        for (clip in early) canvas.pushClip(clip.path, KiteMatrix.IDENTITY, evenOdd = clip.evenOdd)
        if (group) {
            canvas.beginTransparencyGroup(
                groupBox(parent.viewport, canvas, stop, framed = paint.frame != null) { steps -> if (paint.frame != null) ANYWHERE else inkOf(el, ctm, paint, load, depth, steps) }, KiteMatrix.IDENTITY,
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
        val mask = maskOf(el, paint, load)
        val outside = boxSpace(el, ctm, paint)
        val draw = {
            if (filter == null) paintElement(el, ctm, paint, canvas, load, depth, stop)
            else paintFiltered(el, ctm, outside, paint, filter, late, canvas, load, depth, stop)
        }
        try {
            if (mask == null) {
                draw()
            } else {
                canvas.applySoftMask(
                    mask.kind, mask.region, outside,
                    render = draw,
                    renderMask = { maskCanvas -> drawMask(mask, outside, paint, maskCanvas, load, depth, stop) },
                )
            }
        } finally {
            links?.leave { if (paint.visible) areaOf(el, ctm, paint) else null }
            if (noted) links?.close()
            if (group) canvas.endTransparencyGroup()
            repeat(early.size) { canvas.popClip() }
        }
    }

    private fun paintElement(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: Resources,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        when (el.tag.lowercase()) {
            "svg" -> if (el === root) {
                val draw = { for (c in el.children) if (c is KiteXmlNode.Element) walk(c, ctm, paint, canvas, load, depth + 1, stop) }
                if (paint.frame == null) draw() else paintFramed(paint.frame, paint, canvas, draw)
            } else {
                drawNestedSvg(el, ctm, paint, canvas, load, depth, stop)
            }
            "g", "a" ->
                for (c in el.children) if (c is KiteXmlNode.Element) walk(c, ctm, paint, canvas, load, depth + 1, stop)
            "switch" -> firstPassingChild(el)?.let { walk(it, ctm, paint, canvas, load, depth + 1, stop) }
            "use" -> drawUse(el, ctm, paint, canvas, load, depth, stop)
            "image" -> drawImage(el, ctm, paint, canvas, load, depth, stop)
            "text" -> drawText(el, ctm, paint, canvas, load, depth, stop)
            "line" -> drawShape(el, lineOf(el, paint), ctm, paint, canvas, load, depth, stop, fills = false, marks = true)
            // A path, a polyline and a polygon carry markers (SVG 2, 13.7).
            else -> shapeOf(el, paint)?.let { path ->
                drawShape(el, path, ctm, paint, canvas, load, depth, stop, fills = true, marks = el.tag.lowercase() in MARKABLE)
            }
        }
    }

    /** Paints [frame] and then the outermost svg with [draw], cut to its box as in [render]. */
    private fun paintFramed(frame: SvgFrame, paint: Paint, canvas: KiteCanvas, draw: () -> Unit) {
        frame.paint(canvas)
        if (spills) return draw()
        if (frame.content != null) canvas.pushClip(frame.content, frame.contentSpace, evenOdd = false)
        else canvas.pushClip(KitePath.Builder().apply { rectangle(0.0, 0.0, width, height) }.build(), paint.viewport, evenOdd = false)
        try {
            draw()
        } finally {
            canvas.popClip()
        }
    }

    /** Paints the fill, the stroke and the markers of a shape in its `paint-order`. */
    private fun drawShape(
        el: KiteXmlNode.Element, path: KitePath, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas,
        load: Resources, depth: Int, stop: KiteCancellation?, fills: Boolean, marks: Boolean,
    ) {
        for (step in paint.order) when (step) {
            SvgStyles.PaintStep.Fill -> if (fills) fillShape(path, ctm, paint, canvas, load, depth, stop)
            SvgStyles.PaintStep.Stroke -> strokeShape(path, ctm, paint, canvas, load, depth, stop)
            SvgStyles.PaintStep.Markers -> if (marks) drawMarkers(el, path, ctm, paint, canvas, load, depth, stop)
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
        load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        val start = markerFor(el, "marker-start")
        val mid = markerFor(el, "marker-mid")
        val end = markerFor(el, "marker-end")
        if (start == null && mid == null && end == null) return
        val vertices = verticesOf(path)
        if (vertices.isEmpty()) return
        // A marker in the units of the stroke stands on the path where a non-scaling stroke is drawn (SVG 2, 8.13; #1361).
        val hostVertices = toHostOf(paint, ctm)?.let { verticesOf(transformPath(path, it)) }
        for ((i, v) in vertices.withIndex()) {
            val marker = when (i) {
                0 -> start
                vertices.lastIndex -> end
                else -> mid
            } ?: continue
            val onStroke = hostVertices?.getOrNull(i)
            val inStroke = (marker.attrs["markerUnits"] ?: marker.attrs["markerunits"])?.trim() != "userSpaceOnUse"
            if (onStroke != null && inStroke) drawMarker(marker, onStroke, i == 0, paint.viewport, paint, canvas, load, depth, stop)
            else drawMarker(marker, v, i == 0, ctm, paint, canvas, load, depth, stop)
        }
    }

    private fun drawMarker(
        marker: KiteXmlNode.Element, v: Vertex, first: Boolean, ctm: KiteMatrix, shapePaint: Paint, canvas: KiteCanvas,
        load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        // A marker that a shape inside it uses again is cut off, as a use cycle is.
        if (shapePaint.useTargets.any { it === marker }) return
        fun attr(name: String) = marker.attrs[name] ?: marker.attrs[name.lowercase()]
        val mw = attr("markerWidth")?.let { parseLen(it, shapePaint.units, shapePaint.viewportWidth) } ?: 3.0
        val mh = attr("markerHeight")?.let { parseLen(it, shapePaint.units, shapePaint.viewportHeight) } ?: 3.0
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
        var inherited = rootPaint.copy(patterns = shapePaint.patterns, maskDepth = shapePaint.maskDepth, filterDepth = shapePaint.filterDepth, pictureDepth = shapePaint.pictureDepth)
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
    internal fun isDisplayNone(el: KiteXmlNode.Element, scope: SvgVariables? = null): Boolean =
        styleOrAttr(el, "display", scope)?.trim() == "none"

    /**
     * A nested `<svg>` opens a new viewport (SVG 1.1, 7.9, #176): the box at its
     * x and y, width by height, clips what it holds, and its own viewBox maps
     * into that box. `overflow` visible or auto lets the content out of it. A zero width or height draws nothing. A percentage
     * resolves against its nearest containing viewport. The size of a `<use>` that references the
     * element stands for its own, side by side (SVG 2, 5.6; #1371).
     */
    private fun drawNestedSvg(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: Resources,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        nestedViewport(el, paint)?.let { drawViewport(it, ctm, canvas, load, depth, stop) }
    }

    /**
     * The viewport that a nested `<svg>` or a used `<symbol>`, [el], opens: a [w] by [h] box at
     * ([x], [y]) in the user space around it, and [content], the map from the space of its content
     * to that user space. [paint] has the percentage bases of the content.
     */
    private class Viewport(
        val el: KiteXmlNode.Element, val x: Double, val y: Double, val w: Double, val h: Double,
        val content: KiteMatrix, val paint: Paint,
    )

    private fun viewportOf(el: KiteXmlNode.Element, x: Double, y: Double, w: Double, h: Double, paint: Paint): Viewport? {
        if (!(w > 0.0 && h > 0.0) || !w.isFinite() || !h.isFinite()) return null
        val vb = (el.attrs["viewBox"] ?: el.attrs["viewbox"])?.let { numbers(it) }?.takeIf { it.size >= 4 && it[2] > 0 && it[3] > 0 }
        val origin = KiteMatrix.translation(x, y)
        val content = if (vb == null) origin
        else compose(origin, viewBoxFit(vb, w, h, el.attrs["preserveAspectRatio"] ?: el.attrs["preserveaspectratio"]).matrix)
        return Viewport(el, x, y, w, h, content, paint.copy(viewportWidth = vb?.get(2) ?: w, viewportHeight = vb?.get(3) ?: h, useSize = null))
    }

    /** The [name] side of a viewport that [el] gives, or null when it gives none it can use: auto, junk, or a negative length, which counts as auto (SVG 2, 7). Chrome draws nothing for that one. */
    internal fun viewportSide(el: KiteXmlNode.Element, name: String, paint: Paint, whole: Double): Double? =
        el.attrs[name]?.let { lengthIn(it, paint.units, whole) }?.takeIf { it >= 0.0 && it.isFinite() }

    /** The viewport of the nested svg [el], or null when it has no area. */
    private fun nestedViewport(el: KiteXmlNode.Element, paint: Paint): Viewport? {
        fun size(name: String, whole: Double): Double = viewportSide(el, name, paint, whole) ?: whole
        return viewportOf(
            el, num(el, "x", paint), num(el, "y", paint),
            paint.useSize?.width ?: size("width", paint.viewportWidth), paint.useSize?.height ?: size("height", paint.viewportHeight), paint,
        )
    }

    /**
     * The viewport of [symbol] as the use [el] shows it (SVG 1.1, 5.5 and 5.6; SVG 2, 5.6; #704): the
     * use's width by height, 100% when absent, the symbol's viewBox fitted into it by its
     * preserveAspectRatio, and the symbol's own presentation attributes inherited by its children.
     * [paint] is the use's. Null when it has no area.
     */
    private fun symbolViewport(el: KiteXmlNode.Element, symbol: KiteXmlNode.Element, paint: Paint): Viewport? {
        fun size(name: String, whole: Double): Double = viewportSide(el, name, paint, whole) ?: whole
        val own = resolvePaint(symbol, underUse(el, paint), container = true).copy(useTargets = paint.useTargets + el + symbol)
        return viewportOf(
            symbol, num(el, "x", paint), num(el, "y", paint), size("width", paint.viewportWidth), size("height", paint.viewportHeight), own,
        )
    }

    /** Draws the children of [v]'s element, clipped to its box unless `overflow` lets them out. */
    private fun drawViewport(
        v: Viewport, ctm: KiteMatrix, canvas: KiteCanvas, load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        val clip = clipsOverflow(v.el)
        if (clip) canvas.pushClip(KitePath.Builder().apply { rectangle(0.0, 0.0, v.w, v.h) }.build(), compose(ctm, KiteMatrix.translation(v.x, v.y)), evenOdd = false)
        try {
            val content = compose(ctm, v.content)
            for (c in v.el.children) if (c is KiteXmlNode.Element) walk(c, content, v.paint, canvas, load, depth + 1, stop)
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
        load: Resources,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        val id = el.attrs["href"]?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() } ?: return
        val target = find(id, el) ?: return
        // SVG 2, 5.6: a use whose reference leads back to itself or to an ancestor in the instance
        // tree is in error and renders nothing, as browsers do. Without this a group that used itself
        // three times walked 3^15 groups before the depth limit stopped it (#991).
        if (refersBack(el, target, paint)) return
        // <symbol> is invisible on its own but paints through <use> as a new viewport.
        if (target.tag.lowercase() == "symbol") {
            val viewport = symbolViewport(el, target, paint) ?: return
            val links = canvas as? SvgLinkCanvas
            links?.reading?.enter(target, viewport.paint.visible, links.tiles > 0, instance = true)
            try {
                drawViewport(viewport, ctm, canvas, load, depth, stop)
            } finally {
                links?.leave { null }
            }
        } else {
            val moved = compose(ctm, KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint)))
            walk(target, moved, targetPaint(el, target, paint), canvas, load, depth + 1, stop)
        }
    }

    /** [paint], that of the use [el], with the custom properties that its instance inherits (SVG 2, 5.6; #1345). */
    internal fun underUse(el: KiteXmlNode.Element, paint: Paint): Paint =
        if (paint.variables != null) paint else paint.copy(variables = stylesOf(el).scopeOf(el))

    /** What [target] inherits from the use [el] that references it, whose own paint is [paint]. */
    internal fun targetPaint(el: KiteXmlNode.Element, target: KiteXmlNode.Element, paint: Paint): Paint {
        fun size(name: String, whole: Double) = viewportSide(el, name, paint, whole)
        return underUse(el, paint).copy(
            useTargets = paint.useTargets + el + target,
            useSize = if (target.tag.lowercase() != "svg") null
            else UseSize(size("width", paint.viewportWidth), size("height", paint.viewportHeight)),
        )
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

        /** The steps left for measuring what groups paint. A group in a group is measured again, so they are counted (#1368). */
        val boxSteps = intArrayOf(MAX_BOX_STEPS)

        /** What the clip paths of the render may still take (#1420). */
        val clips = ClipWork(this)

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

    /** `<image>`: a `data:` URI, or another file when the caller can load one. */
    private fun drawImage(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: Resources,
        depth: Int,
        stop: KiteCancellation?,
    ) {
        if (!paint.visible) return
        val href = el.attrs["href"]?.trim() ?: return
        val picture = pictureOf(href, load) ?: return
        val (w, h) = imageSize(el, paint) { picture } ?: return
        val origin = compose(ctm, KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint)))
        drawPicture(href, picture, el.attrs["preserveAspectRatio"] ?: el.attrs["preserveaspectratio"], w, h, origin, paint.opacity, paint, canvas, load, depth, stop)
    }

    /**
     * Draws [picture] into the box of [w] by [h] whose top left corner is the origin of [origin]. Its
     * intrinsic size is its viewBox, which the preserveAspectRatio [par] fits into the box: xMidYMid
     * meet by default, none stretches, slice covers and clips (SVG 1.1, 5.7 and 7.8; SVG 2, 12.2; #710).
     */
    private fun drawPicture(
        href: String, picture: SvgPicture, par: String?, w: Double, h: Double, origin: KiteMatrix, alpha: Double, paint: Paint,
        canvas: KiteCanvas, load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        if (!(w > 0.0 && h > 0.0) || !w.isFinite() || !h.isFinite()) return
        val svg = picture.svg?.inBox(w, h)
        val iw = svg?.width ?: picture.width
        val ih = svg?.height ?: picture.height
        if (!(iw > 0.0 && ih > 0.0)) return
        val fit = viewBoxFit(doubleArrayOf(0.0, 0.0, iw, ih), w, h, par)
        val placed = compose(origin, fit.matrix)
        if (fit.slice) canvas.pushClip(box(w, h), origin, evenOdd = false)
        try {
            // The image's unit square has row 0 at v=1, and SVG's y grows down, so the placement
            // matrix flips y the way a y-down page does.
            val square = compose(placed, KiteMatrix(iw, 0.0, 0.0, -ih, 0.0, ih))
            // An animated picture draws the frame its player is on.
            val bitmap = cacheOf(load).animationOf(href, picture)?.currentFrame(square) ?: picture.bitmap
            if (bitmap != null) {
                canvas.drawImage(bitmap.withInterpolate(paint.smoothImages && bitmap.interpolate), square, alpha)
            } else {
                svg?.let { drawInner(it, placed, alpha, paint, canvas, load, depth, stop) }
            }
        } finally {
            if (fit.slice) canvas.popClip()
        }
    }

    /**
     * Draws [svg], which an `<image>` names, clipped to its own box, in the secure static mode of SVG
     * Integration, 2.2.5: nothing moves, no script runs and no other file is read (#1399). Its opacity
     * applies to it as a whole. Its elements count in the budget of the render that it is a part of, and
     * its levels go on from [depth]: with levels of its own, two images inside each other overflowed the
     * stack of a small thread (#1412). A link pass notes its box alone, since it is one picture there.
     */
    private fun drawInner(
        svg: SvgImage, placed: KiteMatrix, alpha: Double, paint: Paint, canvas: KiteCanvas, load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        val box = box(svg.width, svg.height)
        if (canvas is SvgLinkCanvas) return canvas.fillPath(box, placed, RgbColor.BLACK, evenOdd = false)
        if (paint.pictureDepth >= MAX_PICTURE_NESTING || depth >= MAX_DEPTH) return
        canvas.pushClip(box, placed, evenOdd = false)
        val group = alpha < 1.0
        if (group) {
            canvas.beginTransparencyGroup(
                KiteRectangle(0.0, 0.0, svg.width, svg.height), placed,
                isolated = true, knockout = false, alpha = alpha, blendMode = KiteBlendMode.Normal,
            )
        }
        try {
            svg.render(canvas, placed, Resources(cache = cacheOf(load)), stop, depth + 1, paint.pictureDepth + 1)
        } finally {
            if (group) canvas.endTransparencyGroup()
            canvas.popClip()
        }
    }

    /** This SVG for a box of [w] by [h], which gives a side that neither the SVG nor its viewBox gives (CSS Images 3, 4.3). */
    private fun inBox(w: Double, h: Double): SvgImage {
        if (viewBox != null && viewBox[2] > 0 && viewBox[3] > 0) return this
        val units = rootUnits()
        val mine = root.attrs["width"]?.let { lenOrNull(it, units) } ?: w
        val high = root.attrs["height"]?.let { lenOrNull(it, units) } ?: h
        return if (mine == width && high == height) this else SvgImage(root, mine, high, hasIntrinsicSize, viewBox)
    }

    private fun box(w: Double, h: Double): KitePath = KitePath.Builder().apply { rectangle(0.0, 0.0, w, h) }.build()

    /** The picture at [href]: from the host, kept from an earlier draw, from a `data:` URL, or from [load]. Null when there is none to read. */
    internal fun pictureOf(href: String, load: Resources): SvgPicture? {
        if (href.isEmpty()) return null
        (images?.invoke(href) ?: load.picture?.invoke(href))?.let { return SvgPicture(it) }
        // An SVG inside another loads no file, not even one that the outer SVG has in the shared cache.
        if (load.cache != null && !KiteDataUrl.isDataUrl(href)) return null
        return cacheOf(load).get(href) {
            val bytes = if (KiteDataUrl.isDataUrl(href)) KiteDataUrl.decode(href)?.bytes else load.bytes?.invoke(href)
            bytes?.let { SvgPicture.of(it, href.takeUnless(KiteDataUrl::isDataUrl)) }
        }
    }

    /**
     * The width and the height of the `<image>` [el], or null when it has no area. A missing, auto or
     * unreadable size is auto: it takes the intrinsic size of [picture], or the other side through the
     * intrinsic aspect ratio (#263). An explicit zero still disables rendering (SVG 2, 12.2, #177).
     */
    private fun imageSize(el: KiteXmlNode.Element, paint: Paint, picture: () -> SvgPicture?): Pair<Double, Double>? {
        val cssW = el.attrs["width"]?.let { imageSizeOrNull(it, paint.units, paint.viewportWidth) }
        val cssH = el.attrs["height"]?.let { imageSizeOrNull(it, paint.units, paint.viewportHeight) }
        val size = if (cssW != null && cssH != null) cssW to cssH else {
            val image = picture() ?: return null
            val iw = image.width
            val ih = image.height
            (cssW ?: cssH?.let { if (ih > 0.0) it * iw / ih else iw } ?: iw) to (cssH ?: cssW?.let { if (iw > 0.0) it * ih / iw else ih } ?: ih)
        }
        return size.takeIf { (w, h) -> w > 0.0 && h > 0.0 && w.isFinite() && h.isFinite() }
    }

    /**
     * One laid-out run of `<text>`: its glyphs in the order in which they are seen, its paint and where it starts on
     * its baseline. [lift] is how far the glyphs hang under that, [stretch] how much wider than the font has them they
     * are, and [rotate] turns the run about its start, in degrees clockwise: only a run of one character has that.
     * [ids] are those of the tspans it is inside, outermost first (#523).
     */
    private class TextRun(
        val paint: Paint, val x: Double, val y: Double, val lift: Double, val stretch: Double, val glyphs: List<TextGlyph>, val width: Double,
        val rotate: Double, val ids: List<String>, val owner: KiteXmlNode.Element, val order: SvgTextOrder,
    ) {
        /** The em box, in the space of the text before the run turns. */
        val box: DoubleArray get() = paint.fontSize.let { doubleArrayOf(x, y + lift - 0.8 * it, x + width, y + lift + 0.2 * it) }
    }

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
    private fun layoutText(el: KiteXmlNode.Element, paint: Paint, depth: Int): List<TextRun> = runsOf(el, layoutChars(el, paint, depth))

    /** One UTF-16 unit of a `<text>`, with the element that holds it and where [layoutChars] put it. */
    internal class TextChar(
        val char: Char, val paint: Paint, val ids: List<String>, val onPath: TextPathPlace?, val owner: KiteXmlNode.Element,
        /** How far `baseline-shift` and `alignment-baseline` move the character down. */
        val shift: Double,
        /** Each `unicode-bidi` around the character, the outermost first. */
        val scopes: List<SvgBidiScope>,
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

        /** The character with its low surrogate. */
        var codePoint = char.code

        /** Whether it draws as one with the character before it, as a low surrogate and a combining mark do. */
        var joined = false

        /** The advance of the font in thousandths of an em, and the spacing that [advance] has besides. */
        var width = 0.0
        var spacing = 0.0

        /** The room after the character that `textLength` gives it, and how much wider it draws. */
        var after = 0.0
        var stretch = 1.0

        /** The bidi level, the text chunk, the place in that from the left, and what the `dx` so far have moved it. */
        var level = 0
        var chunk = 0
        var visual = 0
        var moved = 0.0

        /** Whether it draws in a run of its own, as each character on a path does. */
        var alone = false

        val isRtl: Boolean get() = level and 1 == 1
        val startsChunk: Boolean get() = x != null || y != null

        /** How far under its place `dominant-baseline` hangs the glyph. */
        val lift: Double get() = (SvgText.baseline(paint.dominantBaseline, paint.fontSpec) ?: 0.0) * paint.fontSize
    }

    /** The characters of [layoutText] in order, each at its own place, which the text methods of the DOM ask for (#1377). */
    internal fun layoutChars(el: KiteXmlNode.Element, paint: Paint, depth: Int): List<TextChar> {
        val chars = ArrayList<TextChar>()
        val fits = ArrayList<SvgTextFit>()
        // Whether a space here collapses into the one before, or into the start of the text.
        var afterSpace = true
        /** The letters of a flag in the cluster so far. */
        var flags = 0
        fun add(c: TextChar) {
            val before = chars.lastOrNull()
            if (before != null && c.char.isLowSurrogate() && before.char.isHighSurrogate()) {
                val cp = 0x10000 + ((before.char.code - 0xD800) shl 10) + (c.char.code - 0xDC00)
                before.codePoint = cp
                c.codePoint = cp
                val last = chars.getOrNull(chars.size - 2)?.codePoint
                before.joined = last != null && SvgText.joins(cp, last, flags)
                c.joined = true
                flags = if (!SvgText.isFlagLetter(cp)) 0 else if (before.joined) 2 else 1
            } else {
                c.joined = before != null && SvgText.joins(c.codePoint, before.codePoint, flags)
                if (!c.char.isHighSurrogate()) flags = 0
            }
            chars += c
        }
        fun collect(node: KiteXmlNode.Element, p: Paint, d: Int, ids: List<String>, onPath: TextPathPlace?, shift: Double, scopes: List<SvgBidiScope>) {
            if (d > MAX_DEPTH) return
            val first = chars.size
            for (child in node.children) when (child) {
                is KiteXmlNode.Comment -> Unit
                is KiteXmlNode.Text -> for (raw in child.text) {
                    val ch = if (raw == '\n' || raw == '\r' || raw == '\t') ' ' else raw
                    if (ch == ' ' && afterSpace && !p.keepsSpace) continue
                    add(TextChar(ch, p, ids, onPath, node, shift, scopes))
                    afterSpace = ch == ' ' && !p.keepsSpace
                }
                is KiteXmlNode.Element -> {
                    val tag = child.tag.lowercase()
                    // An `a` in a text is a span of it (SVG 2, 11.1.1, #1398).
                    if (tag !in TEXT_PARTS && tag != "a" || isDisplayNone(child)) continue
                    val id = child.attrs["id"]?.takeIf { it.isNotEmpty() }
                    val childPaint = resolvePaint(child, p)
                    // A textPath sets its characters along a path (SVG 1.1, 10.13; #940); one inside another does not nest.
                    val place = if (tag == "textpath" && onPath == null) textPathPlace(child, childPaint) ?: onPath else onPath
                    collect(
                        child, childPaint, d + 1, if (id == null) ids else ids + id, place,
                        shift + baselineShiftOf(child, childPaint, p), bidiScopeOf(child, childPaint)?.let { scopes + it } ?: scopes,
                    )
                }
            }
            // An `a` has no x of its own, nor any other of these lists.
            if (node.tag.equals("a", ignoreCase = true)) return
            // The children ran first and hold the nearer values, so only gaps are filled.
            val own = chars.subList(first, chars.size)
            // A value goes to a character and not to its second surrogate. One for the rest of a cluster is lost (SVG 2, 11.5).
            val places by lazy(LazyThreadSafetyMode.NONE) { own.filter { !it.char.isLowSurrogate() } }
            fun fill(values: List<Double>?, get: (TextChar) -> Double?, set: (TextChar, Double) -> Unit) {
                values?.forEachIndexed { i, v -> places.getOrNull(i)?.let { if (!it.joined && get(it) == null) set(it, v) } }
            }
            fill(lengthList(node.attrs["x"], p.units, p.viewportWidth), { it.x }) { c, v -> c.x = v }
            fill(lengthList(node.attrs["y"], p.units, p.viewportHeight), { it.y }) { c, v -> c.y = v }
            fill(lengthList(node.attrs["dx"], p.units, p.viewportWidth), { it.dx }) { c, v -> c.dx = v }
            fill(lengthList(node.attrs["dy"], p.units, p.viewportHeight), { it.dy }) { c, v -> c.dy = v }
            node.attrs["rotate"]?.let { numbers(it) }?.takeIf { it.isNotEmpty() }?.let { angles ->
                fill(List(places.size) { angles[minOf(it, angles.lastIndex)] }, { it.rotate }) { c, v -> c.rotate = v }
            }
            (node.attrs["textLength"] ?: node.attrs["textlength"])?.let { lengthIn(it, p.units, p.viewportWidth) }?.takeIf { it > 0.0 && it.isFinite() }?.let { length ->
                val adjust = node.attrs["lengthAdjust"] ?: node.attrs["lengthadjust"]
                if (chars.size > first) fits += SvgTextFit(first, chars.size, length, stretches = adjust?.trim() == "spacingAndGlyphs")
            }
        }
        val scope = bidiScopeOf(el, paint)
        val above = Paint(units = paint.units, fontSpec = paint.fontSpec, dominantBaseline = paint.dominantBaseline)
        collect(el, paint, depth, emptyList(), null, baselineShiftOf(el, paint, above), if (scope?.kind == "bidi-override" || scope?.kind == "isolate-override") listOf(scope) else emptyList())
        if (afterSpace && chars.isNotEmpty()) chars.removeAt(chars.lastIndex)
        SvgTextPlacing(chars, paint.rightToLeft, plaintext = scope?.kind == "plaintext").place(fits)
        return chars
    }

    /** The scope that `unicode-bidi` of [el] opens in its text, or null. */
    private fun bidiScopeOf(el: KiteXmlNode.Element, paint: Paint): SvgBidiScope? =
        styleOrAttr(el, "unicode-bidi", paint.variables)?.trim()?.lowercase()?.takeIf { it in SvgBidiScope.KINDS }?.let { SvgBidiScope(it, paint.rightToLeft) }

    /**
     * How far down `alignment-baseline` and `baseline-shift` move [el], painted with [paint], inside [parent] (CSS
     * Inline 3, 4.2). A sub- or superscript moves by the parts of the parent's em that the specification names for a
     * font which does not say it, and a percentage is of the font size, as in browsers.
     */
    private fun baselineShiftOf(el: KiteXmlNode.Element, paint: Paint, parent: Paint): Double {
        val scope = paint.variables
        val aligned = styleOrAttr(el, "alignment-baseline", scope)?.trim()?.lowercase()?.takeIf { it != "auto" && it != "baseline" }
            ?.let { SvgText.baseline(it, paint.fontSpec) }
        val own = SvgText.baseline(paint.dominantBaseline, paint.fontSpec) ?: 0.0
        val down = if (aligned == null) 0.0 else (aligned - own) * paint.fontSize
        return down - when (val raw = styleOrAttr(el, "baseline-shift", scope)?.trim()?.lowercase()) {
            null, "baseline" -> 0.0
            "sub" -> -parent.fontSize / 5
            "super" -> parent.fontSize / 3
            else -> lengthIn(raw, paint.units, paint.fontSize)?.takeIf { it.isFinite() } ?: 0.0
        }
    }

    /** The runs of [chars], the characters of [text], by the first character of each. */
    private fun runsOf(text: KiteXmlNode.Element, chars: List<TextChar>): List<TextRun> {
        val runs = ArrayList<TextRun>()
        var from = 0
        while (from < chars.size) {
            var to = from + 1
            while (to < chars.size && chars[to].chunk == chars[from].chunk) to++
            // The characters of one text chunk from left to right.
            val line = arrayOfNulls<Int>(to - from)
            var count = 0
            for (k in from until to) if (!chars[k].joined) { line[chars[k].visual] = k; count++ }
            val seen = line.take(count).filterNotNull()
            val made = ArrayList<TextRun>()
            var i = 0
            while (i < seen.size) {
                var j = i + 1
                while (j < seen.size && goesOn(chars, seen[j - 1], seen[j])) j++
                // A space with a place of its own draws nothing, and yet it parts two words of the text.
                if (!chars[seen[i]].pathHidden) for (part in inOrder(chars, seen.subList(i, j))) made += runOf(text, chars, part)
                i = j
            }
            runs += if (made.size > 1) made.sortedBy { it.order.first } else made
            from = to
        }
        return runs
    }

    /**
     * [seen] in parts between which no character of another run stands in the text, so that each part has one place
     * in the reading order. In `abc`, a Hebrew word and `12` with the word in a colour of its own, `abc 12` draws in one go and is two parts.
     */
    private fun inOrder(chars: List<TextChar>, seen: List<Int>): List<List<Int>> {
        val from = seen.min()
        val mine = BooleanArray(seen.max() - from + 1).also { for (k in seen) it[k - from] = true }
        // How many characters of other runs stand before each place.
        val others = IntArray(mine.size + 1)
        for (k in mine.indices) others[k + 1] = others[k] + if (mine[k] || chars[from + k].joined) 0 else 1
        if (others.last() == 0) return listOf(seen)
        val parts = ArrayList<List<Int>>()
        var start = 0
        for (i in 1..seen.size) if (i == seen.size || others[seen[i] - from] != others[seen[i - 1] - from]) {
            parts += seen.subList(start, i)
            start = i
        }
        return parts
    }

    /** Whether the character at [b] draws in one run with the one at [a], which is seen before it: nothing moves it away from the pen. */
    private fun goesOn(chars: List<TextChar>, a: Int, b: Int): Boolean {
        val p = chars[a]
        val q = chars[b]
        val later = if (b > a) q else p
        return !p.alone && !q.alone && p.paint === q.paint && p.ids == q.ids && p.moved == q.moved && p.penY == q.penY && p.stretch == q.stretch &&
            (p.rotate ?: 0.0) == 0.0 && (q.rotate ?: 0.0) == 0.0 && (later.dx ?: 0.0) == 0.0 && (later.dy ?: 0.0) == 0.0
    }

    /** The run of the characters at [seen], from left to right. */
    private fun runOf(text: KiteXmlNode.Element, chars: List<TextChar>, seen: List<Int>): TextRun {
        val c = chars[seen.first()]
        val glyphs = seen.mapIndexed { n, at ->
            val ch = chars[at]
            // What the pen moves besides the advance of the font, before the run is stretched.
            val next = seen.getOrNull(n + 1)?.let(chars::get)
            val room = ch.spacing + (if (next == null) 0.0 else ((if (ch.isRtl) 0.0 else ch.after) + (if (next.isRtl) next.after else 0.0)) / ch.stretch)
            var end = at + 1
            while (end < chars.size && chars[end].joined) end++
            SvgText.glyph(n, if (end == at + 1) ch.char.toString() else buildString { for (k in at until end) append(chars[k].char) }, ch.width, room)
        }
        val last = chars[seen.last()]
        return TextRun(
            c.paint, c.penX, c.penY, c.lift, c.stretch, glyphs, last.penX + last.advance - c.penX, c.rotate ?: 0.0, c.ids, c.owner,
            SvgTextOrder(text, c.chunk, seen.toIntArray(), BooleanArray(seen.size) { chars[seen[it]].isRtl }),
        )
    }

    /**
     * A path flattened to a polyline, measured along its length, for `textPath` (#940): [at] gives
     * the point at a distance and the direction there in degrees, or null off the path.
     */
    internal class MeasuredPath(private val xs: DoubleArray, private val ys: DoubleArray, jumps: Set<Int>) {
        private val lengths = DoubleArray(xs.size).also { l -> for (i in 1 until xs.size) l[i] = l[i - 1] + if (i in jumps) 0.0 else kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]) }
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
            /** [path]'s subpaths one after the other, each curve in 32 steps. The way from one to the next has no length. */
            fun of(path: KitePath): MeasuredPath {
                val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
                val jumps = HashSet<Int>()
                var cx = 0.0; var cy = 0.0; var sx = 0.0; var sy = 0.0
                fun add(x: Double, y: Double) { xs += x; ys += y; cx = x; cy = y }
                for (seg in path.segments) when (seg) {
                    is KitePath.Segment.MoveTo -> { if (xs.isNotEmpty()) jumps += xs.size; add(seg.x, seg.y); sx = seg.x; sy = seg.y }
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
                return MeasuredPath(xs.toDoubleArray(), ys.toDoubleArray(), jumps)
            }
        }
    }

    /** Where a textPath sets its characters: its measured path and the startOffset along it. */
    internal class TextPathPlace(val path: MeasuredPath, val start: Double)

    /** The place that the textPath [el] names, by `href`, `xlink:href` or SVG 2's `path`, or null when it names none. */
    private fun textPathPlace(el: KiteXmlNode.Element, paint: Paint): TextPathPlace? {
        val named = if (el.attrs["path"] != null) null else (el.attrs["href"] ?: el.attrs["xlink:href"])?.trim()?.removePrefix("#")?.let { find(it, el) }
        val shape = el.attrs["path"]?.let { parsePath(it) }
            ?: named?.let { target ->
                // The referenced element's own transform applies to the path (SVG 1.1, 10.13.1).
                val d = shapeOf(target, paint) ?: return null
                transformOf(target, resolvePaint(target, paint), 0)?.let { transformPath(d, it) } ?: d
            }
            ?: return null
        val measured = MeasuredPath.of(shape)
        val offset = el.attrs["startOffset"] ?: el.attrs["startoffset"]
        val start = offset?.let { raw ->
            // A plain distance counts in the author's length of the path, where it gives one (SVG 2, 11.8.1 and 9.6).
            val unit = if (raw.trim().endsWith('%')) 1.0 else named?.let(::pathLengthOf)?.takeIf { it > 0.0 }?.let { measured.length / it } ?: 1.0
            parseLen(raw, paint.units, measured.length) * unit
        } ?: 0.0
        return TextPathPlace(measured, start)
    }

    /** Turns a run by its own rotation about its start, or the identity. */
    private fun turnOf(run: TextRun): KiteMatrix {
        if (run.rotate == 0.0) return KiteMatrix.IDENTITY
        val th = run.rotate * PI / 180.0
        val rot = KiteMatrix(cos(th), sin(th), -sin(th), cos(th), 0.0, 0.0)
        return compose(KiteMatrix.translation(run.x, run.y), compose(rot, KiteMatrix.translation(-run.x, -run.y)))
    }

    /** The map from the text space of [run] to user space. Text space is y-up; SVG is y-down, so the run is flipped in place. */
    private fun textSpaceOf(run: TextRun): KiteMatrix = compose(turnOf(run), KiteMatrix(run.stretch, 0.0, 0.0, -1.0, run.x, run.y + run.lift))

    private fun drawText(
        el: KiteXmlNode.Element,
        ctm: KiteMatrix,
        paint: Paint,
        canvas: KiteCanvas,
        load: Resources,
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
                val goesOn = before?.let { it.rotate == 0.0 && run.rotate == 0.0 && it.y == run.y && maxOf(run.x - it.x - it.width, it.x - run.x - run.width) <= run.paint.fontSize } == true
                if (link !== linked || !goesOn) {
                    if (linked != null) links.close()
                    link?.let { links.open(it.attrs["href"]?.trim(), null) }
                    linked = link
                }
                before = run
            }
            val p = run.paint
            if (links == null && p.decorations.isEmpty() && run.glyphs.all { it.text.isBlank() }) continue
            if (links != null) for (id in run.ids) links.open(null, id)
            val spans = if (links != null) links.reading.enterSpans(el, run.owner, links.tiles > 0) else 0
            val toUser = textSpaceOf(run)
            links?.order = run.order
            // The lines take the size and the place of the text that they decorate, and the paint of the element
            // that asks for them. Those under and over the text are under its letters (CSS Text Decoration 3, 2.8).
            fun lines(over: Boolean) {
                if (links != null) return
                for (d in p.decorations) for ((name, bottom) in TEXT_LINE_PLACES) {
                    if (name !in d.lines || over != (name == "line-through")) continue
                    val line = KitePath.Builder().apply { rectangle(0.0, bottom * p.fontSize, run.width / run.stretch, TEXT_LINE_WIDTH * p.fontSize) }.build()
                    val shape = transformPath(line, toUser)
                    fillShape(shape, ctm, d.paint, canvas, load, depth, stop)
                    strokeShape(shape, ctm, d.paint, canvas, load, depth, stop)
                }
            }
            lines(over = false)
            val stroked = p.strokeW > 0.0 && (p.stroke != null || p.strokeRef != null)
            fun glyphs(color: RgbColor, alpha: Double) = canvas.drawGlyphs(
                run.glyphs, p.fontSize, unitsPerEm = 1000, hasOutlines = false,
                fontSpec = p.fontSpec, textToDevice = compose(ctm, toUser), color = color, alpha = alpha,
            )
            // A paint server fill and a stroke need the outline of the text, which the host face gives.
            val outline = if (p.fillRef != null || stroked) runOutline(run, canvas)?.let { transformPath(it, toUser) } else null
            for (step in p.order) when (step) {
                SvgStyles.PaintStep.Fill -> when {
                    p.fillRef == null -> p.fill?.let { glyphs(it, p.opacity * p.fillOpacity * p.fillAlpha) }
                    outline != null -> fillShape(outline, ctm, p, canvas, load, depth, stop)
                    !stroked -> glyphs(p.fill ?: RgbColor.BLACK, p.opacity * p.fillOpacity * p.fillAlpha)
                }
                SvgStyles.PaintStep.Stroke -> when {
                    outline != null -> strokeShape(outline, ctm, p, canvas, load, depth, stop)
                    // The text of the image has these words from the fill already.
                    links != null && p.fillRef == null && p.fill != null -> {}
                    // With no outline, the text paints filled, as a stroked PDF run does.
                    stroked -> glyphs(p.stroke ?: p.current, p.opacity * p.strokeOpacity * p.strokeAlpha)
                }
                SvgStyles.PaintStep.Markers -> Unit
            }
            lines(over = true)
            links?.order = null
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

    /**
     * The regions that `clip-path="url(#id)"` of [el] cuts it to, one inside the other: that of the
     * clip path, then that of the clip path which clips it, and so on (CSS Masking 1, 5.1; #1389).
     * One that comes round to a clip path before it adds nothing, and neither does one of [inside], the
     * clip paths whose children lead here. [work] is what the render has for all of them, and [left] how many children the clip of one element may still have.
     */
    internal fun clipPathsOf(
        el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas, load: Resources, work: ClipWork,
        inside: List<KiteXmlNode.Element> = emptyList(), left: IntArray = intArrayOf(MAX_CLIP_CHILDREN),
    ): List<ClipRegion> {
        val space = boxSpace(el, ctm, paint)
        val defs = ArrayList<KiteXmlNode.Element>()
        var shape: List<ClipRegion> = emptyList()
        var from = el
        while (defs.size + inside.size < MAX_DEPTH) {
            val value = styleOrAttr(from, "clip-path", if (from === el) paint.variables else null)
            // A shape ends the row, and also on a clip path it counts from the element that is clipped.
            work.shapeOf(value)?.let { shape = clipShapeOf(it, el, space, paint, work) }
            val def = urlRef(value)?.let { find(it, from) } ?: break
            if (def.tag.lowercase() != "clippath" || defs.any { it === def } || inside.any { it === def }) break
            defs += def
            from = def
        }
        // Each of them has the user space and the bounding box of the element that is clipped.
        return defs.flatMapIndexed { i, def -> clipPathOf(def, el, space, paint, canvas, load, work, inside + defs.subList(0, i + 1), left) } + shape
    }

    /** The region of [shape], which counts from a box of [el] (CSS Masking 1, 5.1; #1464). One that does not read clips nothing. */
    private fun clipShapeOf(shape: SvgClipShape, el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint, work: ClipWork): List<ClipRegion> {
        val box = when {
            el === root -> paint.frame?.box(shape.box, width, height) ?: SvgBox(0.0, 0.0, width, height)
            shape.box == "view-box" -> SvgBox(0.0, 0.0, paint.viewportWidth, paint.viewportHeight)
            else -> ownBox(el, paint, 0, stroke = shape.box == null || shape.box in STROKED)?.let { SvgBox(it[0], it[1], it[2] - it[0], it[3] - it[1]) } ?: return NOTHING
        }
        val key = listOf(shape, box.x, box.y, box.width, box.height, ctm, paint.units)
        work.known(key)?.let { return it }
        // One rule can give a long shape to each element, and each has a box of its own. To read a character costs more than a step of a cut.
        if (!work.take(shape.text.length.coerceAtMost(Int.MAX_VALUE / 4) * 4)) return emptyList()
        val region = shape.path(box, paint.units, this) ?: return emptyList()
        return listOf(ClipRegion(transformPath(region.path, ctm), region.evenOdd)).also { work.keep(key, it) }
    }

    /**
     * The space that the clip, the mask and the filter of [el] count in, whose content draws under [ctm]. An outermost
     * svg is a box of its page, so they count in the pixels of that box, outside its viewBox and from the corner of its
     * border box (CSS Masking 1, 6.4; #1463, #1468).
     */
    private fun boxSpace(el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint): KiteMatrix {
        if (el !== root) return ctm
        val space = rootFit()?.invert()?.let { compose(ctm, it) } ?: ctm
        return paint.frame?.inset?.let { compose(space, KiteMatrix.translation(-it[3], -it[0])) } ?: space
    }

    /** The regions that together make the clip path [def] for [el], one inside the other, already in device space. */
    private fun clipPathOf(
        def: KiteXmlNode.Element, el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas, load: Resources, work: ClipWork,
        inside: List<KiteXmlNode.Element>, left: IntArray,
    ): List<ClipRegion> {
        // objectBoundingBox units map the clip's 0..1 box onto the element's own
        // bounds (SVG 1.1, 14.3.5, #174). With no area there is nothing to show.
        var clipCtm = ctm
        if ((def.attrs["clipPathUnits"] ?: def.attrs["clippathunits"])?.trim() == "objectBoundingBox") {
            val b = boundsOfElement(el, paint, load) ?: return NOTHING
            clipCtm = compose(ctm, KiteMatrix(b[2] - b[0], 0.0, 0.0, b[3] - b[1], b[0], b[1]))
        }
        // The clip path's own transform maps its coordinate system (SVG 1.1, 14.3.5; CSS Masking 1,
        // 6.1), inside the bounding box units, before each child's (#727).
        // This adds a user-space transform, not a viewport. Percentages inside
        // clip content still use the viewport's extent (SVG 2, 8.11, #177).
        val key = listOf(def, clipCtm, paint.viewport, paint.viewportWidth, paint.viewportHeight, inside)
        work.known(key)?.let { return it }
        val clipPaint = clipPaintOf(def, paint)
        transformOf(def, clipPaint, 0)?.let { clipCtm = compose(clipCtm, it) }
        // CSS Masking 1, 6.1 and 6.2: each child is a region under its own clip-rule, an inherited
        // property, and the clip path is the union of the regions (#731).
        val defRule = styleOrAttr(def, "clip-rule")
        val areas = ArrayList<List<ClipRegion>>()
        for (c in def.children) {
            if (c !is KiteXmlNode.Element) continue
            if (--left[0] < 0) break
            // A child that is not displayed or not visible adds nothing (CSS Masking 1, 6.1; #1415).
            if (isDisplayNone(c)) continue
            val childPaint = resolvePaint(c, clipPaint)
            val m = compose(clipCtm, transformOf(c, childPaint, 0) ?: KiteMatrix.IDENTITY)
            val evenOdd = (styleOrAttr(c, "clip-rule") ?: defRule)?.trim()?.lowercase() == "evenodd"
            areas += clipAreasOf(c, m, childPaint, evenOdd, canvas, load, work, inside, left)
        }
        // A clip path that yields no geometry clips everything away rather than
        // nothing, so content can never flood past a clip it was given (#175).
        return (areas.singleOrNull() ?: listOf(unionOf(areas, work))).also { if (left[0] >= 0) work.keep(key, it) }
    }

    /** All that is in one of [areas] at least, each of them the regions that it lies in, one inside the other. */
    private fun unionOf(areas: List<List<ClipRegion>>, work: ClipWork): ClipRegion = when {
        areas.isEmpty() -> NOTHING[0]
        areas.all { it.size == 1 } -> if (areas.size == 1) areas[0][0] else ClipRegion(ClipUnion.of(areas.map { it[0].path to it[0].evenOdd }), evenOdd = false)
        else -> ClipRegion(ClipCut.of(areas, work), evenOdd = false)
    }

    /**
     * The paint a `<clipPath>` gives its children. They inherit from the clip path's
     * own ancestors, not from the element that uses it (SVG 1.1, 14.3.5, #269).
     * Percentages keep [user]'s viewport, and the limits on nesting count on from it.
     */
    private fun clipPaintOf(def: KiteXmlNode.Element, user: Paint): Paint {
        val chain = generateSequence(def) { it.parent }.take(MAX_DEPTH).toList().asReversed()
        var p = Paint(
            units = baseUnits, viewport = user.viewport, viewportWidth = user.viewportWidth, viewportHeight = user.viewportHeight,
            patterns = user.patterns, maskDepth = user.maskDepth, filterDepth = user.filterDepth, pictureDepth = user.pictureDepth,
        )
        for (e in chain) p = resolvePaint(e, p, container = true)
        return p
    }

    /**
     * The device-space areas one child of a `<clipPath>` contributes under [m], each as its shape and the regions
     * that the child's own `clip-path` cuts it to (CSS Masking 1, 6.1; #1420). The letters of a text are as
     * [canvas] draws them.
     */
    private fun clipAreasOf(
        c: KiteXmlNode.Element, m: KiteMatrix, paint: Paint, evenOdd: Boolean, canvas: KiteCanvas, load: Resources, work: ClipWork,
        inside: List<KiteXmlNode.Element>, left: IntArray,
    ): List<List<ClipRegion>> {
        val areas: List<List<ClipRegion>> = when (c.tag.lowercase()) {
            // A use contributes the shape it references, moved by its x and y (#175).
            "use" -> {
                val target = c.attrs["href"]?.trim()?.removePrefix("#")?.let { find(it, c) }
                if (target == null || target.tag.lowercase() == "use" || isDisplayNone(target)) return emptyList()
                val targetPaint = resolvePaint(target, paint)
                val moved = compose(
                    compose(m, KiteMatrix.translation(num(c, "x", paint), num(c, "y", paint))),
                    transformOf(target, targetPaint, 0) ?: KiteMatrix.IDENTITY,
                )
                clipAreasOf(target, moved, targetPaint, evenOdd, canvas, load, work, inside, left)
            }
            // Text clips to the outlines of its letters (CSS Masking 1, 6.1; #1343). A canvas that has none
            // for the face clips each run to its em box, the same stand-in PDF text clipping uses.
            "text" -> layoutText(c, paint, 0).filter { it.paint.visible }.map { run ->
                val shape = runOutline(run, canvas)?.let { transformPath(it, compose(m, textSpaceOf(run))) }
                    ?: transformPath(KitePath.Builder().apply { val b = run.box; rectangle(b[0], b[1], b[2] - b[0], b[3] - b[1]) }.build(), compose(m, turnOf(run)))
                listOf(ClipRegion(shape, evenOdd))
            }
            else -> if (!paint.visible) emptyList() else shapeOf(c, paint)?.let { listOf(listOf(ClipRegion(transformPath(it, m), evenOdd))) } ?: emptyList()
        }
        if (areas.isEmpty()) return areas
        val clips = clipPathsOf(c, m, paint, canvas, load, work, inside, left)
        if (clips.isEmpty()) return areas
        // The letters of a text are cut together, so they stay one area.
        return listOf((areas.singleOrNull() ?: listOf(unionOf(areas, work))) + clips)
    }

    /**
     * The object bounding box of [el], [minX, minY, maxX, maxY] in its own user space, or null when it
     * has no area (SVG 2, 8.10). [paint] is the element's own.
     */
    private fun boundsOfElement(el: KiteXmlNode.Element, paint: Paint, load: Resources): DoubleArray? {
        // The outermost svg of a document counts as a box of its page (CSS Masking 1, 6.4; Filter Effects 1, 8; #1463).
        if (el === root && width > 0 && height > 0) {
            return paint.frame?.box(null, width, height)?.let { doubleArrayOf(0.0, 0.0, it.width, it.height) } ?: doubleArrayOf(0.0, 0.0, width, height)
        }
        return extentOf(el, paint, load, 0, intArrayOf(MAX_RENDER_ELEMENTS))?.takeIf { it[2] > it[0] && it[3] > it[1] }
    }

    /**
     * The box of [el]'s geometry, also one of no width or height, which still counts in the box of a
     * group: a shape's, an image's, the em boxes of a text's runs, or what the children of a
     * container have together, with each viewport and transform between (#1351).
     */
    private fun extentOf(el: KiteXmlNode.Element, paint: Paint, load: Resources, depth: Int, budget: IntArray): DoubleArray? {
        if (depth > MAX_DEPTH || --budget[0] < 0) return null
        /** The boxes of [children], whose space [t] maps to this element's. */
        fun together(children: List<KiteXmlNode>, inherited: Paint, t: KiteMatrix): DoubleArray? {
            var acc: DoubleArray? = null
            for (c in children) {
                if (c !is KiteXmlNode.Element) continue
                val p = resolvePaint(c, inherited)
                if (isDisplayNone(c, p.variables)) continue
                val own = extentOf(c, p, load, depth + 1, budget) ?: continue
                acc = union(acc, mapBounds(own, transformOf(c, p, depth + 1)?.let { compose(t, it) } ?: t))
            }
            return acc
        }
        return when (el.tag.lowercase()) {
            // The root has its viewport's own space already.
            "svg" -> if (el === root) together(el.children, paint, KiteMatrix.IDENTITY)
            else nestedViewport(el, paint)?.let { together(el.children, it.paint, it.content) }
            "g", "a" -> together(el.children, paint, KiteMatrix.IDENTITY)
            "switch" -> together(listOfNotNull(firstPassingChild(el)), paint, KiteMatrix.IDENTITY)
            "use" -> {
                val target = el.attrs["href"]?.trim()?.removePrefix("#")?.let { find(it, el) } ?: return null
                if (refersBack(el, target, paint)) return null
                if (target.tag.lowercase() == "symbol") symbolViewport(el, target, paint)?.let { together(target.children, it.paint, it.content) }
                else together(listOf(target), targetPaint(el, target, paint), KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint)))
            }
            "image" -> {
                val (w, h) = imageSize(el, paint) { el.attrs["href"]?.let { pictureOf(it.trim(), load) } } ?: return null
                val x = num(el, "x", paint)
                val y = num(el, "y", paint)
                doubleArrayOf(x, y, x + w, y + h)
            }
            "text" -> layoutText(el, paint, 0).fold(null as DoubleArray?) { acc, run ->
                union(acc, mapBounds(run.box, turnOf(run)))
            }
            "line" -> extentOf(lineOf(el, paint))
            else -> shapeOf(el, paint)?.let { extentOf(it) }
        }
    }

    /** The device box for a layer whose content paints [ink] on the picture that [viewport] places (#1368). */
    private fun groupBox(viewport: KiteMatrix, canvas: KiteCanvas, stop: KiteCancellation?, framed: Boolean = false, ink: (IntArray) -> KiteRectangle?): KiteRectangle {
        val b = mapBounds(doubleArrayOf(0.0, 0.0, width, height), viewport)
        val picture = KiteRectangle(b[0], b[1], b[2], b[3])
        // A link pass makes no layer.
        if (canvas is SvgLinkCanvas || stop !is RenderBudget) return picture
        val inked = ink(stop.boxSteps)
        if (!spills && !framed) return picture.layerBox(inked)
        // The viewport is no limit here (#1414). Ink that is not known gets as much room again on each side.
        return if (inked == null) picture.layerBox(null)
        else if (inked != ANYWHERE) KiteRectangle(floor(inked.left), floor(inked.bottom), ceil(inked.right), ceil(inked.top))
        else KiteRectangle(b[0] - picture.width, b[1] - picture.height, b[2] + picture.width, b[3] + picture.height)
    }

    /**
     * The device box of all that [el] paints under [ctm], its strokes among it: null when it paints
     * nothing, and [ANYWHERE] when that is not known, since text reaches past its em boxes, and a
     * filter and a marker past their element. A clip and a mask only take away, so they do not count.
     * [steps] bounds the work.
     */
    private fun inkOf(el: KiteXmlNode.Element, ctm: KiteMatrix, paint: Paint, load: Resources, depth: Int, steps: IntArray): KiteRectangle? {
        if (depth > MAX_DEPTH) return null
        if (--steps[0] < 0) return ANYWHERE
        if (styleOrAttr(el, "filter", paint.variables)?.trim()?.lowercase().let { it != null && it != "none" }) return ANYWHERE
        fun child(c: KiteXmlNode.Element, inherited: Paint, t: KiteMatrix): KiteRectangle? {
            val p = resolvePaint(c, inherited, c.tag.lowercase() in CONTAINERS)
            if (isDisplayNone(c, p.variables)) return null
            return inkOf(c, transformOf(c, p, depth + 1)?.let { compose(t, it) } ?: t, p, load, depth + 1, steps)
        }
        fun together(children: List<KiteXmlNode>, inherited: Paint, t: KiteMatrix): KiteRectangle? {
            var acc: KiteRectangle? = null
            for (c in children) {
                val own = (c as? KiteXmlNode.Element)?.let { child(it, inherited, t) } ?: continue
                acc = acc?.union(own) ?: own
                if (acc == ANYWHERE) break
            }
            return acc
        }
        fun within(v: Viewport?): KiteRectangle? {
            val box = v?.let { together(it.el.children, it.paint, compose(ctm, it.content)) } ?: return null
            if (!clipsOverflow(v.el)) return box
            val port = mapBounds(doubleArrayOf(v.x, v.y, v.x + v.w, v.y + v.h), ctm)
            return KiteRectangle(maxOf(box.left, port[0]), maxOf(box.bottom, port[1]), minOf(box.right, port[2]), minOf(box.top, port[3]))
                .takeIf { it.left <= it.right && it.bottom <= it.top }
        }
        return when (val tag = el.tag.lowercase()) {
            "svg" -> if (el === root) together(el.children, paint, ctm) else within(nestedViewport(el, paint))
            "g", "a" -> together(el.children, paint, ctm)
            "switch" -> together(listOfNotNull(firstPassingChild(el)), paint, ctm)
            "use" -> {
                val target = el.attrs["href"]?.trim()?.removePrefix("#")?.let { find(it, el) } ?: return null
                if (refersBack(el, target, paint)) null
                else if (target.tag.lowercase() == "symbol") within(symbolViewport(el, target, paint))
                else child(target, targetPaint(el, target, paint), compose(ctm, KiteMatrix.translation(num(el, "x", paint), num(el, "y", paint))))
            }
            "text" -> ANYWHERE
            "image" -> {
                if (!paint.visible) return null
                val (w, h) = imageSize(el, paint) { el.attrs["href"]?.let { pictureOf(it.trim(), load) } } ?: return null
                val x = num(el, "x", paint)
                val y = num(el, "y", paint)
                val b = mapBounds(doubleArrayOf(x, y, x + w, y + h), ctm)
                // A canvas may move the edges of a picture to whole pixels.
                KiteRectangle(b[0] - 1.0, b[1] - 1.0, b[2] + 1.0, b[3] + 1.0)
            }
            else -> {
                if ((tag in MARKABLE || tag == "line") && MARKERS.any { markerFor(el, it) != null }) return ANYWHERE
                if (!paint.visible) return null
                val path = (if (tag == "line") lineOf(el, paint) else shapeOf(el, paint)) ?: return null
                steps[0] -= path.segments.size
                val stroked = paint.strokeW > 0.0 && (paint.stroke != null || paint.strokeRef != null)
                when {
                    stroked && paint.fixedStroke -> ANYWHERE
                    stroked -> path.strokedBounds(pdfStrokeStyle(paint.strokeW, paint.lineCap, paint.lineJoin, paint.miterLimit), ctm)
                    tag != "line" && (paint.fill != null || paint.fillRef != null) -> path.rectangleBounds(ctm)
                    else -> null
                }
            }
        }
    }

    private fun union(a: DoubleArray?, b: DoubleArray): DoubleArray =
        if (a == null) b else doubleArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))

    /** The value of [name] that [el] has, with `inherit` followed up the tree. Null for none and for the other keywords of every property. */
    private fun givenOf(el: KiteXmlNode.Element, name: String, scope: SvgVariables?): String? {
        var at: KiteXmlNode.Element = el
        while (true) {
            val value = styleOrAttr(at, name, if (at === el) scope else null) ?: return null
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
        // The paint of a gradient or a pattern is that of the shape, whose variables it does not see.
        val scope = if (attribute == "transform") paint.variables else null
        fun value(of: KiteXmlNode.Element, name: String) = styleOrAttr(of, name, if (of === el) scope else null)
        var from = el
        while (value(from, "transform").equals("inherit", ignoreCase = true)) from = from.parent ?: break
        val declared = value(from, SvgStyles.DECLARED_TRANSFORM)?.takeUnless { it.lowercase() in CssTransform.WIDE }
            ?.let { CssTransform.parse(it, paint.fontSize) }
        val list = declared ?: (if (attribute == "transform") value(from, attribute) else el.attrs[attribute.lowercase()] ?: el.attrs[attribute])
            ?.takeUnless { it.lowercase() in CssTransform.WIDE }?.let { CssTransform.parse(it, paint.fontSize, lenient = true) }
        val before = SEPARATE.mapNotNull { name -> givenOf(el, name, scope)?.let { CssTransform.property(name, it, paint.fontSize) } }
        if (list == null && before.isEmpty()) return null
        val placed = givenOf(el, "transform-origin", scope)
        // The outermost svg turns as a box of the page when a style says so. Its attribute stays inside the viewBox.
        val plain = before.isEmpty() && placed == null && givenOf(el, "transform-box", scope) in VIEW_BOX && (el !== root || declared == null)
        if (plain && list.orEmpty().none { it.x.isShare || it.y.isShare }) return CssTransform.matrixOf(list.orEmpty(), 0.0, 0.0)
        val box = transformBox(el, paint, depth)
        val m = CssTransform.matrixOf(before.flatten() + list.orEmpty(), box.width, box.height)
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

    private fun rootFit(): KiteMatrix? = outerFit()?.matrix

    /** How the viewBox of the outermost svg lies in its box. */
    internal fun outerFit(): Fit? = viewBox?.takeIf { it[2] > 0 && it[3] > 0 }
        ?.let { viewBoxFit(it, width, height, if (stretches) "none" else root.attrs["preserveAspectRatio"] ?: root.attrs["preserveaspectratio"]) }

    /** What the percentages and the origin of a transform of [el] count from: its viewport, or its own box by `transform-box` (CSS Transforms 1, 5). */
    internal fun transformBox(el: KiteXmlNode.Element, paint: Paint, depth: Int): SvgBox {
        if (el === root) return SvgBox(0.0, 0.0, width, height)
        val own = when (givenOf(el, "transform-box", paint.variables)) {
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
        val key = BoxKey(el, paint.copy(viewport = KiteMatrix.IDENTITY, variableBudget = NO_BUDGET), stroke)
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

    internal fun lineOf(el: KiteXmlNode.Element, paint: Paint): KitePath = KitePath.Builder().apply {
        moveTo(num(el, "x1", paint), num(el, "y1", paint))
        lineTo(num(el, "x2", paint), num(el, "y2", paint))
    }.build()

    /** The geometry of one shape element, in its own user coordinates. A line has no region to clip to. */
    internal fun shapeOf(el: KiteXmlNode.Element, paint: Paint): KitePath? = when (el.tag.lowercase()) {
        "path" -> el.attrs["d"]?.let { parsePath(it) }
        "rect" -> rect(el.attrs, paint)
        "circle" -> ellipse(num(el, "cx", paint), num(el, "cy", paint), num(el, "r", paint), num(el, "r", paint))
        "ellipse" -> ellipse(el, paint)
        "polygon" -> el.attrs["points"]?.let { polyline(it, close = true) }
        "polyline" -> el.attrs["points"]?.let { polyline(it, close = false) }
        else -> null
    }

    private fun fillShape(
        path: KitePath, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas, load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        if (!paint.visible || path.segments.isEmpty()) return
        // The alpha of the colour is not that of a gradient or a pattern before it.
        val alpha = paint.opacity * paint.fillOpacity
        val gradient = paint.fillRef?.let { gradientFor(it, path, paint) }
        val pattern = if (gradient == null) paint.fillRef?.let { patternFor(it, path, paint) } else null
        if (gradient != null) {
            paintGradient(gradient.first, gradient.second, path, ctm, alpha, canvas, paint.evenOdd)
        } else if (pattern != null) {
            paintPattern(pattern, path, paint.evenOdd, ctm, alpha, paint, canvas, load, depth, stop)
        } else {
            paint.fill?.let { canvas.fillPath(path, ctm, it, paint.evenOdd, alpha * paint.fillAlpha, KiteBlendMode.Normal) }
        }
    }

    /**
     * The map to the space of the picture's own viewport, where a non-scaling stroke is drawn, once the shape
     * went through every transform on the way (SVG 2, 8.13; #1361). Null for a stroke that scales.
     */
    private fun toHostOf(paint: Paint, ctm: KiteMatrix): KiteMatrix? =
        if (paint.fixedStroke) paint.viewport.invert()?.let { compose(it, ctm) } else null

    /** The dashes of the stroke of [path] and where in them it starts, or null when they leave nothing of it. */
    internal fun dashesOf(path: KitePath, paint: Paint): Pair<List<Double>?, Double>? {
        // The dashes count in the author's length of the path (SVG 2, 9.6).
        val unit = if (paint.dash == null || paint.pathLength == null) 1.0
        else (MeasuredPath.of(path).length / paint.pathLength).takeIf { it > 0.0 && it.isFinite() } ?: 1.0
        val dash = when {
            // A path of the length 0 scales its dashes without end: the first one that has a length covers all of it.
            paint.pathLength == 0.0 -> paint.dash?.let { d -> if (d.indexOfFirst { it > 0.0 } % 2 == 1) return null else null }
            unit == 1.0 -> paint.dash
            else -> paint.dash?.map { it * unit }
        }
        return dash to paint.dashPhase * unit
    }

    private fun strokeShape(
        shape: KitePath, shapeCtm: KiteMatrix, paint: Paint, canvas: KiteCanvas, load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        // SVG 1.1, 11.4: a stroke width of 0 paints no stroke. The canvas would draw the PDF
        // hairline for it, one device pixel wide (#292).
        if (!paint.visible || shape.segments.isEmpty() || paint.strokeW <= 0.0 || (paint.stroke == null && paint.strokeRef == null)) return
        val toHost = toHostOf(paint, shapeCtm)
        val path = if (toHost == null) shape else transformPath(shape, toHost)
        val ctm = if (toHost == null) shapeCtm else paint.viewport
        val (dash, dashOffset) = dashesOf(path, paint) ?: return
        val alpha = paint.opacity * paint.strokeOpacity
        // A gradient stroke fills the outline of the stroke. Its bounding box units are those
        // of the shape's own geometry (SVG 1.1, 7.11), so the gradient maps as for the fill.
        val strokeGradient = paint.strokeRef?.let { gradientFor(it, shape, paint) }
        // A pattern stroke fills the outline of the stroke too, with the shape's bounding box.
        val strokePattern = if (strokeGradient == null) paint.strokeRef?.let { patternFor(it, shape, paint) } else null
        if (strokeGradient != null || strokePattern != null) {
            val scale = sqrt(ctm.a * ctm.a + ctm.b * ctm.b + ctm.c * ctm.c + ctm.d * ctm.d)
            val outline = path.strokeOutline(
                pdfStrokeStyle(paint.strokeW, paint.lineCap, paint.lineJoin, paint.miterLimit, dash, dashOffset),
                // Fine enough for a file, which a reader enlarges: a tenth of a pixel at 7 times the size (#1412).
                tolerance = if (scale > 0.0) 0.02 / scale else 0.01,
            )
            if (outline.isEmpty()) return
            if (strokeGradient != null) {
                val toUser = strokeGradient.second
                paintGradient(strokeGradient.first, if (toHost == null) toUser else compose(toHost, toUser), outline, ctm, alpha, canvas)
            } else if (strokePattern != null) {
                paintPattern(if (toHost == null) strokePattern else strokePattern.under(toHost), outline, false, ctm, alpha, paint, canvas, load, depth, stop)
            }
            return
        }
        val middle = paint.strokeRef?.let { strokeColorOf(it, paint) }
        (middle ?: paint.stroke)?.let {
            canvas.strokePath(
                path, ctm, it, paint.strokeW, if (middle == null) alpha * paint.strokeAlpha else alpha, KiteBlendMode.Normal,
                dashArray = dash, dashPhase = dashOffset,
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
    ) {
        /** The same tiles where [t] moves the shape's user space to. */
        fun under(t: KiteMatrix) = PatternTile(def, content, x, y, w, h, compose(t, toUser), contentMatrix)
    }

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
            x = attr("x")?.let { parseLen(it, paint.units, paint.viewportWidth) } ?: 0.0
            y = attr("y")?.let { parseLen(it, paint.units, paint.viewportHeight) } ?: 0.0
            w = attr("width")?.let { parseLen(it, paint.units, paint.viewportWidth) } ?: 0.0
            h = attr("height")?.let { parseLen(it, paint.units, paint.viewportHeight) } ?: 0.0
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
        canvas: KiteCanvas, load: Resources, depth: Int, stop: KiteCancellation?,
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
                    groupBox(paint.viewport, canvas, stop) { region.rectangleBounds(ctm) }, KiteMatrix.IDENTITY,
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
    private fun maskOf(el: KiteXmlNode.Element, paint: Paint, load: Resources): MaskRef? {
        val id = urlRef(styleOrAttr(el, "mask", paint.variables)) ?: return null
        if (paint.maskDepth >= MAX_MASK_NESTING) return null
        val def = find(id, el)?.takeIf { it.tag.lowercase() == "mask" } ?: return null
        fun attr(name: String): String? = (def.attrs[name] ?: def.attrs[name.lowercase()])?.trim()
        val userUnits = attr("maskUnits") == "userSpaceOnUse"
        val contentBox = attr("maskContentUnits") == "objectBoundingBox"
        val box = if (!userUnits || contentBox) boundsOfElement(el, paint, load) else null
        // With objectBoundingBox units, an element with no area shows nothing (SVG 1.1, 14.4).
        val empty = KiteRectangle(0.0, 0.0, 0.0, 0.0)
        val region = if (userUnits) {
            val x = parseLen(attr("x") ?: "-10%", paint.units, paint.viewportWidth)
            val y = parseLen(attr("y") ?: "-10%", paint.units, paint.viewportHeight)
            val w = parseLen(attr("width") ?: "120%", paint.units, paint.viewportWidth)
            val h = parseLen(attr("height") ?: "120%", paint.units, paint.viewportHeight)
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
        load: Resources, depth: Int, stop: KiteCancellation?,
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
    private fun filterOf(
        el: KiteXmlNode.Element, paint: Paint, parent: Paint, container: Boolean, load: Resources,
    ): FilterUse? {
        val raw = styleOrAttr(el, "filter", paint.variables)?.trim() ?: return null
        if (raw.isEmpty() || raw.equals("none", ignoreCase = true)) return null
        if (paint.filterDepth >= MAX_FILTER_NESTING) return null
        val items = filterItems(raw) ?: return null
        val box = boundsOfElement(el, paint, load)
        // A function has no region of its own, so the shadows of a box of the page count too.
        val around = paint.frame?.reach?.takeIf { el === root }
        val painted = if (box == null || around == null) box else doubleArrayOf(box[0] - around[3], box[1] - around[0], box[2] + around[1], box[3] + around[2])
        val stages = ArrayList<FilterStage>()
        for (item in items) {
            stages += if (item.startsWith("url(", ignoreCase = true)) {
                filterStage(urlRef(item) ?: return null, el, box, paint) ?: return null
            } else {
                // A function widens what the stage before it gave, so a blur after a blur keeps its spread.
                functionStage(item, painted, stages.lastOrNull()?.region, paint) ?: return null
            }
        }
        if (stages.isEmpty()) return null
        val blank = stages.any { !(it.region[2] > it.region[0] && it.region[3] > it.region[1]) }
        val region = stages.map { it.region }.reduce { a, b ->
            doubleArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))
        }
        // A shape folds its own opacity into its paint, which must wait until the filter has run.
        val alpha = if (container) 1.0 else SvgStyles.alphaValue(styleOrAttr(el, "opacity", paint.variables)) ?: 1.0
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
            val x = parseLen(attr("x") ?: "-10%", paint.units, paint.viewportWidth)
            val y = parseLen(attr("y") ?: "-10%", paint.units, paint.viewportHeight)
            val w = parseLen(attr("width") ?: "120%", paint.units, paint.viewportWidth)
            val h = parseLen(attr("height") ?: "120%", paint.units, paint.viewportHeight)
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
        fun left(raw: String?): Double? = raw?.let { if (box) bx + fraction(it, 0.0) * bw else parseLen(it, paint.units, paint.viewportWidth) }
        fun top(raw: String?): Double? = raw?.let { if (box) by + fraction(it, 0.0) * bh else parseLen(it, paint.units, paint.viewportHeight) }
        fun width(raw: String?): Double? = raw?.let { if (box) fraction(it, 0.0) * bw else parseLen(it, paint.units, paint.viewportWidth) }
        fun height(raw: String?): Double? = raw?.let { if (box) fraction(it, 0.0) * bh else parseLen(it, paint.units, paint.viewportHeight) }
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
        fun length(raw: String): Double? = lengthOrNull(raw, paint.units)
        var spread = 0.0
        val p: FilterPrimitive = when (name) {
            "blur" -> {
                val sigma = if (args.isEmpty()) 0.0 else length(args)?.takeIf { it >= 0.0 } ?: return null
                spread = 3 * sigma
                FilterPrimitive.Blur(sigma, sigma)
            }
            "drop-shadow" -> {
                val parts = SvgStyles.words(args)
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
     * Draws [el] through [filter], which counts in the space of [outside] (see [boxSpace]). Its content paints into a raster step over the filter region,
     * the filter runs on those pixels, and the result lands at the element's own opacity, inside
     * the region. A canvas without raster steps draws the element as it is, unless a filter of
     * the chain has no primitives and so shows nothing. [clips] cut the result.
     */
    private fun paintFiltered(
        el: KiteXmlNode.Element, ctm: KiteMatrix, outside: KiteMatrix, paint: Paint, filter: FilterUse, clips: List<ClipRegion>, canvas: KiteCanvas,
        load: Resources, depth: Int, stop: KiteCancellation?,
    ) {
        if (filter.blank) return
        val r = filter.region
        canvas.pushClip(KitePath.Builder().apply { rectangle(r[0], r[1], r[2] - r[0], r[3] - r[1]) }.build(), outside, evenOdd = false)
        val ran = try {
            canvas.rasterStep(KiteRectangle(r[0], r[1], r[2], r[3]), outside) { scope ->
                runFilter(scope, el, ctm, outside, filter, clips, canvas, load, depth, stop)
                true
            }
        } finally {
            canvas.popClip()
        }
        // A filter without primitives makes transparent black, which the element's own paint is not.
        if (!ran && filter.stages.none { it.primitives.isEmpty() }) cutTo(clips, canvas) { paintElement(el, ctm, paint, canvas, load, depth, stop) }
    }

    /** Runs [draw] inside [clips]. */
    private inline fun cutTo(clips: List<ClipRegion>, canvas: KiteCanvas, draw: () -> Unit) {
        for (clip in clips) canvas.pushClip(clip.path, KiteMatrix.IDENTITY, evenOdd = clip.evenOdd)
        try {
            draw()
        } finally {
            repeat(clips.size) { canvas.popClip() }
        }
    }

    private fun runFilter(
        scope: KiteRasterScope, el: KiteXmlNode.Element, ctm: KiteMatrix, outside: KiteMatrix, filter: FilterUse, clips: List<ClipRegion>, canvas: KiteCanvas,
        load: Resources, depth: Int, stop: KiteCancellation?,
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
            feImage(scope, p, box, outside, content, canvas, load, depth, stop)?.let { if (shrink > 1.0) FilterImage.of(it, w, h) else FilterImage.of(it) }
        }
        for (stage in filter.stages) {
            if (stop?.isCancelled() == true) return
            image = FilterContext(image, toPixels, stage.region, fill, stroke, images, stop).run(stage.primitives)
        }
        cutTo(clips, canvas) { scope.draw(image.toRaster(scope.width, scope.height), alpha = filter.alpha) }
    }

    /**
     * The pixels of an feImage (Filter Effects 1, 15.18): an element, drawn as `<use>` would draw
     * it in the filtered element's user space, moved to the top left corner of [box], the
     * subregion, as browsers draw it; or an image file fitted into [box] by its `preserveAspectRatio`.
     */
    private fun feImage(
        scope: KiteRasterScope, p: FilterPrimitive.Image, box: DoubleArray, ctm: KiteMatrix, paint: Paint, canvas: KiteCanvas,
        load: Resources, depth: Int, stop: KiteCancellation?,
    ): KiteRaster? {
        val href = p.href
        if (href.startsWith("#")) {
            val target = find(href.drop(1), p.element) ?: return null
            val moved = compose(ctm, KiteMatrix.translation(box[0], box[1]))
            return scope.render { walk(target, moved, paint.copy(filterDepth = paint.filterDepth + 1), canvas, load, depth + 1, stop) }
        }
        val picture = pictureOf(href, load) ?: return null
        val origin = compose(ctm, KiteMatrix.translation(box[0], box[1]))
        val w = box[2] - box[0]
        val h = box[3] - box[1]
        return scope.render { drawPicture(href, picture, p.preserveAspectRatio, w, h, origin, 1.0, paint.copy(smoothImages = true), canvas, load, depth, stop) }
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
        SvgGradient.parse(def, ::find, ::styleOrAttr) { raw, name -> lengthIn(raw, paint.units, percentageBase(name, paint)) }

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
    private fun boundsOf(path: KitePath): DoubleArray? = extentOf(path)?.takeIf { it[2] > it[0] && it[3] > it[1] }

    /** [boundsOf] that also answers for a path of no width or height, and null only for an empty one. */
    private fun extentOf(path: KitePath): DoubleArray? {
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
        if (path.segments.isEmpty()) return null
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
    internal fun styleOrAttr(el: KiteXmlNode.Element, name: String, scope: SvgVariables? = null): String? = stylesOf(el).value(el, name, scope)

    /** The styles of the SVG that holds [el]. */
    private fun stylesOf(el: KiteXmlNode.Element): SvgStyles = (if (usesSiblings) siblings?.holderOf(el, root)?.styles else null) ?: styles

    /** The custom properties of [el] inside [parent], or null where they are those of its place in the document. */
    internal fun scopeUnder(el: KiteXmlNode.Element, parent: Paint): SvgVariables? =
        parent.variables?.let { stylesOf(el).scopeUnder(it, el, parent.variableBudget) }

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
        val scope = scopeUnder(el, p)
        fun declaration(name: String): String? = styleOrAttr(el, name, scope)?.takeUnless { it.equals("inherit", ignoreCase = true) }
        val colorRaw = declaration("color")?.takeUnless { it.trim().equals("currentcolor", ignoreCase = true) }
        // CssValues.color answers null for transparent, whose alpha of 0 then hides the black (CSS Color 4, 6.3).
        val currentAlpha = colorRaw?.let { CssValues.alpha(it) } ?: p.currentAlpha
        val current = colorRaw?.let { CssValues.color(it) ?: if (CssValues.alpha(it) == 0.0) RgbColor.BLACK else null } ?: p.current
        val fillRaw = declaration("fill")?.let { usablePaint(it, el, p) }
        val strokeRaw = declaration("stroke")?.let { usablePaint(it, el, p) }
        // em lengths resolve against this element's font size, and font-size itself
        // against the parent's (#178).
        val fontSize = declaration("font-size")?.trim()?.let { value ->
            val step = SvgStyles.FONT_STEPS[value.lowercase()]
            if (step != null) return@let step * p.fontSize
            val raw = SvgStyles.FONT_SIZES[value.lowercase()] ?: value
            // In the font size of the root a rem is the initial one (CSS Values 4, 6.1.1).
            lengthIn(raw, if (el === root && inherited.font == null) SvgUnits(p.units.em, SvgUnits.INITIAL_FONT, p.units.width, p.units.height) else p.units, p.fontSize)
        }?.takeIf { it >= 0.0 && it.isFinite() }?.coerceAtLeast(NO_SIZE) ?: p.fontSize
        val units = if (fontSize == p.fontSize) p.units else p.units.withFont(fontSize)
        fun spacing(name: String, inherited: Double): Double = when (val raw = declaration(name)?.trim()?.lowercase()) {
            null -> inherited
            "normal" -> 0.0
            else -> lengthIn(raw, units, fontSize)?.takeIf { it.isFinite() } ?: inherited
        }
        val made = Paint(
            fill = paintValue(fillRaw, p.fill, current),
            stroke = paintValue(strokeRaw, p.stroke, current),
            strokeW = declaration("stroke-width")?.let { parseLen(it, units, percentageBase("stroke-width", p)) } ?: p.strokeW,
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
            units = units,
            fontSpec = fontSpecOf(
                declaration("font-family"), declaration("font-weight"),
                declaration("font-style"), p.fontSpec, unknown = if (siblings == null) null else KiteFontFamily.Serif,
            ),
            textAnchor = declaration("text-anchor") ?: p.textAnchor,
            letterSpacing = spacing("letter-spacing", p.letterSpacing), wordSpacing = spacing("word-spacing", p.wordSpacing),
            dominantBaseline = declaration("dominant-baseline")?.trim()?.lowercase() ?: p.dominantBaseline,
            rightToLeft = when (declaration("direction")?.trim()?.lowercase()) {
                "rtl" -> true
                "ltr" -> false
                else -> p.rightToLeft
            },
            keepsSpace = declaration("white-space")?.let { it.trim().lowercase() in SvgStyles.KEPT_SPACE } ?: when (el.attrs["space"] ?: el.attrs["xml:space"]) {
                "preserve" -> true
                "default" -> false
                else -> p.keepsSpace
            },
            decorations = p.decorations,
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
                else -> dashArrayOf(raw, units, percentageBase("stroke-dasharray", p))
            },
            dashOffset = declaration("stroke-dashoffset")?.trim()?.takeIf { it != "inherit" }
                ?.let { parseLen(it, units, percentageBase("stroke-dashoffset", p)) } ?: p.dashOffset,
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
            order = declaration("paint-order")?.let { SvgStyles.paintOrderOf(it) } ?: p.order,
            fixedStroke = declaration("vector-effect")?.contains("non-scaling-stroke", ignoreCase = true) == true,
            pathLength = pathLengthOf(el),
            viewport = p.viewport,
            viewportWidth = p.viewportWidth, viewportHeight = p.viewportHeight,
            patterns = p.patterns, maskDepth = p.maskDepth, filterDepth = p.filterDepth, pictureDepth = p.pictureDepth, frame = p.frame?.takeIf { el === root },
            useTargets = p.useTargets,
            useSize = if (el.tag.lowercase() == "svg") p.useSize else null,
            variables = scope, variableBudget = p.variableBudget,
        )
        // It is not inherited, and yet the text of every element inside has the lines (CSS Text Decoration 3, 2).
        val lines = declaration("text-decoration")?.lowercase()?.split(' ')?.filter { it in SvgStyles.TEXT_LINES }
        return if (lines.isNullOrEmpty()) made else made.copy(decorations = p.decorations + TextDecoration(lines.toSet(), made))
    }

    /** The `pathLength` of [el], or null without a usable one: a negative value is in error (SVG 2, 9.6). */
    private fun pathLengthOf(el: KiteXmlNode.Element): Double? =
        (el.attrs["pathLength"] ?: el.attrs["pathlength"])?.trim()?.toDoubleOrNull()?.takeIf { it >= 0.0 && it.isFinite() }

    /**
     * `stroke-dasharray` (SVG 1.1, 11.4): an odd list repeats to make it even,
     * and `none`, a negative value or an all-zero list means solid.
     */
    private fun dashArrayOf(raw: String, units: SvgUnits, reference: Double): List<Double>? {
        val s = raw.trim()
        if (s == "none") return null
        val values = SvgStyles.words(s).map { parseLen(it, units, reference) }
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
        val rx = a["rx"]?.let { lengthIn(it, paint.units, paint.viewportWidth) }?.takeIf { it >= 0 }
        val ry = a["ry"]?.let { lengthIn(it, paint.units, paint.viewportHeight) }?.takeIf { it >= 0 }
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
        a[k]?.let { parseLen(it, paint.units, percentageBase(k, paint)) } ?: 0.0

    /** SVG 2, section 8.9: x/width, y/height, and normalized-diagonal bases. */
    private fun percentageBase(name: String, paint: Paint): Double = when (name) {
        "x", "x1", "x2", "cx", "fx", "rx", "width" -> paint.viewportWidth
        "y", "y1", "y2", "cy", "fy", "ry", "height" -> paint.viewportHeight
        else -> sqrt((paint.viewportWidth * paint.viewportWidth + paint.viewportHeight * paint.viewportHeight) / 2.0)
    }

    public companion object {
        /** Where the under edge of each line of `text-decoration` is, in em over the baseline, and how thick they are: as the lines of a book's text. */
        private val TEXT_LINE_PLACES = listOf("underline" to -0.15, "overline" to 0.8, "line-through" to 0.3)
        private const val TEXT_LINE_WIDTH = 0.05

        /** A `<use>` chain deeper than this is a cycle; stop rather than hang. The SVGs in the `<image>`s of others share it, and it keeps a render inside 512 KB of stack. */
        internal const val MAX_DEPTH = 32

        /** The most elements one render walks, every <use> instance counted (#991). */
        internal const val MAX_RENDER_ELEMENTS = 500_000

        /** The region of a clip that hides everything. */
        private val NOTHING = listOf(ClipRegion(KitePath(emptyList()), false))

        /** The boxes that count the stroke of an element (CSS Masking 1, 5.1). */
        private val STROKED = setOf("stroke-box", "border-box", "margin-box")

        /** The most children of clip paths that the clip of one element reads, those of the clips on its children among them. */
        private val BOX_EFFECTS = listOf("clip-path", "mask", "filter")
        private const val MAX_CLIP_CHILDREN = 100_000

        /** The most tiles one pattern fill draws, as for a PDF tiling pattern. */
        private const val MAX_PATTERN_TILES = 20_000.0

        /** How deep an SVG in an `<image>` may hold another one. */
        private const val MAX_PICTURE_NESTING = 4

        /** The elements that show a picture. */
        private val PICTURES = setOf("image", "feimage")

        private val JPEG_NAME = Regex("\\.jpe?g(?:[?#]|$)", RegexOption.IGNORE_CASE)

        /** The most bytes of decoded pictures one SVG keeps, those of the SVGs in it included. */
        private const val PICTURE_BYTES = 32L * 1024 * 1024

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

        /** Stands for the budget of any render in the key of a box. */
        private val NO_BUDGET = SvgVariables.Budget(0)

        internal val CONTAINERS = setOf("svg", "g", "a", "switch", "use")

        /** The box of what may paint anywhere. */
        private val ANYWHERE = KiteRectangle(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)

        /** The most elements and path segments one render measures for the boxes of its groups. */
        private const val MAX_BOX_STEPS = 200_000

        private val MARKERS = listOf("marker-start", "marker-mid", "marker-end")

        /** Shapes that carry markers, besides a line (SVG 2, 13.7). */
        private val MARKABLE = setOf("path", "polyline", "polygon")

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
            inherited: SvgInherited? = null,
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
            fun sized(units: SvgUnits): SvgImage? {
                val givenW = svg.attrs["width"]?.let { lenOrNull(it, units) }
                val givenH = svg.attrs["height"]?.let { lenOrNull(it, units) }
                // The viewBox gives the svg its aspect ratio, so one given side makes the other
                // (SVG 2, 8.2, #566). Its extent stands for a size only when neither side is given.
                val ratio = vb?.takeIf { it[2] > 0 && it[3] > 0 }?.let { it[3] / it[2] }
                val w = givenW ?: givenH?.let { h -> ratio?.let { h / it } } ?: vb?.get(2) ?: 300.0
                val h = givenH ?: givenW?.let { w -> ratio?.let { w * it } } ?: vb?.get(3) ?: 150.0
                if (!w.isFinite() || !h.isFinite() || w <= 0 || h <= 0) return null
                return SvgImage(svg, w, h, givenW != null || givenH != null || ratio == null, vb, hostStyle, images, live, siblings, inherited)
            }
            val image = sized(SvgUnits()) ?: return null
            // Only the image knows the font size of its root, which a size in em, rem, ex or ch counts from (#1421).
            return if (FONT_UNIT.containsMatchIn("${svg.attrs["width"]} ${svg.attrs["height"]}")) sized(image.rootUnits()) else image
        }

        /** A number in a unit that counts from a font. */
        private val FONT_UNIT = Regex("[0-9.](?:r?em|ex|ch)\\b", RegexOption.IGNORE_CASE)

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

        /**
         * A root width or height in user units, or null for a percentage, for junk and for a part of the
         * window, such as `40vw`, which only the page around the image knows.
         */
        private fun lenOrNull(raw: String, units: SvgUnits): Double? =
            lengthOrNull(raw, units.copy(width = Double.NaN, height = Double.NaN))?.takeIf { it.isFinite() || raw.trim().toDoubleOrNull() != null }

        /**
         * A list of lengths such as `x="10 20 30"`, or null when the attribute is absent,
         * empty, or holds a value it cannot read (then the attribute is ignored).
         */
        private fun lengthList(raw: String?, units: SvgUnits, reference: Double): List<Double>? {
            val parts = raw?.let { SvgStyles.words(it) }?.takeIf { it.isNotEmpty() } ?: return null
            return parts.map { part -> lengthIn(part, units, reference) ?: return null }
        }

        /** An `<image>` width or height in user units, or null for `auto` and for a value it cannot read. */
        internal fun imageSizeOrNull(raw: String, units: SvgUnits, reference: Double): Double? {
            val s = raw.trim()
            return if (s == "auto") null else lengthIn(s, units, reference)
        }

        internal fun parseLen(raw: String, units: SvgUnits, reference: Double): Double =
            lengthIn(raw, units, reference) ?: 0.0

        /** A length or a percentage of [reference] in user units, or null for a value it cannot read. */
        internal fun lengthIn(raw: String, units: SvgUnits, reference: Double): Double? {
            val s = raw.trim()
            return if (s.endsWith('%')) {
                s.dropLast(1).toDoubleOrNull()?.takeIf { it.isFinite() }?.let { it * reference / 100.0 }
            } else lengthOrNull(s, units, reference)
        }

        /**
         * A length in user units, which are CSS pixels: 96 to the inch, so a point
         * is 4/3 of one (SVG 2, 8.9; CSS Values 3, 6.2), and the relative units are those of
         * [units] (#178). A math function such as `calc()` gives a length or a plain number, with
         * its percentages of [reference] (CSS Values 4, 10; #1345).
         * Null for a percentage, which needs the viewport, and for junk.
         */
        internal fun lengthOrNull(raw: String, units: SvgUnits, reference: Double = Double.NaN): Double? {
            val s = raw.trim()
            val last = s.lastOrNull() ?: return null
            // Kotlin/Native throws and catches an exception for a text that is no number, so one with a unit is not tried.
            if (last in '0'..'9' || last == '.') return s.toDoubleOrNull()
            // A size with one of these names is in error, and not left out.
            if (s.endsWith("NaN") || s.endsWith("Infinity")) return s.toDoubleOrNull()
            if (last == ')') {
                // The shared reader counts in points, of 4/3 user units each.
                val points = CssValues.length(s, units.em * 0.75, units.rem * 0.75, reference * 0.75, units.width * 0.75, units.height * 0.75)
                return (points?.let { it * 4.0 / 3.0 } ?: CssValues.number(s))?.takeIf { it.isFinite() }
            }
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
                "em" -> value * units.em
                "rem" -> value * units.rem
                "ex", "ch" -> value * units.em / 2.0
                "vw" -> value * units.width / 100.0
                "vh" -> value * units.height / 100.0
                "vmin" -> value * minOf(units.width, units.height) / 100.0
                "vmax" -> value * maxOf(units.width, units.height) / 100.0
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

        private val GENERIC = mapOf(
            "serif" to KiteFontFamily.Serif, "ui-serif" to KiteFontFamily.Serif, "sans-serif" to KiteFontFamily.SansSerif, "system-ui" to KiteFontFamily.SansSerif,
            "ui-sans-serif" to KiteFontFamily.SansSerif, "monospace" to KiteFontFamily.Monospace, "ui-monospace" to KiteFontFamily.Monospace,
        )
        private val SANS_NAMES = listOf("sans", "arial", "helvetica", "verdana", "tahoma", "segoe", "calibri", "gothic", "system-ui")
        private val SERIF_NAMES = listOf("serif", "times", "georgia", "garamond")

        /** A text of size 0 shows nothing, and its lengths in em have a size to count from. */
        private const val NO_SIZE = 1e-6

        /**
         * The font that the properties name. A family that says nothing of its kind is [unknown], which a document
         * draws as the text around the SVG, or that of [inherited] when it is null.
         */
        internal fun fontSpecOf(family: String?, weight: String?, style: String?, inherited: FontSpec, unknown: KiteFontFamily? = null): FontSpec {
            if (family == null && weight == null && style == null) return inherited
            val fam = family?.lowercase()?.let { list ->
                val names = list.split(',')
                // A document takes the first generic family, whatever the names before it say.
                (if (unknown == null) null else names.firstNotNullOfOrNull { GENERIC[it.trim()] }) ?: names.firstNotNullOfOrNull { f ->
                    when {
                        "mono" in f || "courier" in f || "consol" in f -> KiteFontFamily.Monospace
                        SANS_NAMES.any { it in f } -> KiteFontFamily.SansSerif
                        SERIF_NAMES.any { it in f } -> KiteFontFamily.Serif
                        else -> null
                    }
                } ?: unknown
            } ?: inherited.family
            val bold = weight?.let { it == "bold" || it == "bolder" || (it.toIntOrNull() ?: 400) >= 600 } ?: inherited.bold
            val italic = style?.let { it == "italic" || it.startsWith("oblique") } ?: inherited.italic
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
            var begun = false
            try {
            while (t.hasCmd()) {
                val cmd = t.cmd()
                val rel = cmd.isLowerCase()
                // Path data that does not start with a moveto is in error from its start (SVG 2, 9.3.2 and 9.5.4).
                if (!begun && cmd.uppercaseChar() != 'M') throw PathEnd
                when (cmd.uppercaseChar()) {
                    'M' -> {
                        var first = true
                        while (t.hasNum()) {
                            var x = t.num(); var y = t.num()
                            if (rel) { x += cx; y += cy }
                            cx = x; cy = y
                            if (first) { b.moveTo(cx, cy); sx = cx; sy = cy; begun = true; first = false } else b.lineTo(cx, cy)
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
                    // A figure may go on after a z without an m. It starts where the closed one did, and a z closes
                    // it too (SVG 2, 9.3.4; #1419).
                    'Z' -> if (prev.uppercaseChar() != 'Z') { b.close(); cx = sx; cy = sy }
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
