package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kitecanvas.vector.AlphaMask
import io.github.yuroyami.kitecanvas.vector.Bounds
import io.github.yuroyami.kitecanvas.vector.ColorTable
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.Paint
import io.github.yuroyami.kitecanvas.vector.RasterSurface
import io.github.yuroyami.kitecanvas.vector.Spread
import io.github.yuroyami.kitecanvas.vector.StrokeStyle
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A [KiteCanvas] that paints into [width] by [height] pixels in plain Kotlin, the same on every
 * target. Device space is the pixels: x runs right, y runs down, and (0, 0) is the top left
 * corner of the top left pixel. Edges are anti-aliased.
 *
 * It draws fills, strokes, gradients, images, clips, transparency groups, soft masks and every
 * blend mode, and runs raster steps, so SVG filters work. A text run with outlines paints them.
 * A run without outlines paints the outlines that [hostOutlines] gives, and nothing when it
 * gives none, since this canvas has no fonts of its own.
 *
 * The pixels come from the [RasterSurface] of KiteCanvas.
 *
 * A side over 65,536 pixels, or more than [KITE_DEFAULT_MAX_RASTER_PIXELS] pixels in all, throws
 * an [IllegalArgumentException].
 *
 * ```kotlin
 * val canvas = KiteRasterCanvas(300, 150)
 * svg.render(canvas, KiteMatrix.IDENTITY)
 * val pixels: KiteRaster = canvas.toRaster()
 * ```
 */
public class KiteRasterCanvas internal constructor(
    public val width: Int,
    public val height: Int,
    private val hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)?,
    maxPixels: Long,
) : KiteCanvas {

    public constructor(
        width: Int,
        height: Int,
        hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
    ) : this(width, height, hostOutlines, KITE_DEFAULT_MAX_RASTER_PIXELS)

    init {
        // Each side is bounded too: the scan keeps rows as wide as the canvas, even when the other side is 0.
        require(
            width in 0..MAX_SIDE && height in 0..MAX_SIDE &&
                width.toLong() * height <= maxPixels,
        ) {
            "a raster canvas of $width by $height pixels is too large"
        }
    }


    private val target = RasterSurface(width, height, maxPixels)

    /** The surface to draw on, without the clip that [popClip] left on it. */
    private val surface: RasterSurface get() {
        takeEndedClipOff()
        return target
    }

    private fun takeEndedClipOff() {
        if (ended == null) return
        ended = null
        target.popClip()
    }

    /**
     * A clip that has ended and is still on the surface. A PDF that Word writes sets the page as the
     * clip again for every piece of text, and each new clip costs the surface a mask of the whole
     * page. So a clip stays until the next call, and the same clip set again takes it over.
     */
    private var ended: Clip? = null

    /** One clip of the surface: what [pushClip] got. Each has an identity of its own. */
    private class Clip(val path: KitePath, val ctm: KiteMatrix, val evenOdd: Boolean) {
        fun isOf(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean): Boolean =
            evenOdd == this.evenOdd && ctm == this.ctm && path.segments == this.path.segments
    }

    private val images = KiteBitmapCache<IntArray>()

    /**
     * One object for each clip that the surface holds, so a rendered soft mask can tell whether it
     * still applies under the same clips. [bases] holds, for each open group or capture, the count
     * of clips under it: the surface drops the clips of a layer when the layer closes.
     */
    private val clips = ArrayList<Clip>()
    private val bases = ArrayList<Int>()
    private val clipBase: Int get() = bases.lastOrNull() ?: 0

    /** For each entry of [bases], whether its paints go to the layer of a knockout group. */
    private val knockouts = ArrayList<Boolean>()
    private val knockingOut: Boolean get() = knockouts.lastOrNull() == true

    /**
     * The groups being drawn: the depth of [bases] at which each one opened, and for a group that is
     * an element of a knockout group its alpha, which its end applies.
     */
    private class OpenGroup(val depth: Int, val elementAlpha: Double?)
    private val groups = ArrayList<OpenGroup>()

    override fun clipDeviceBounds(): KiteRectangle {
        val b = surface.paintBounds()
        return KiteRectangle(b.minX, b.minY, b.maxX, b.maxY)
    }

    /** The pixels as straight ARGB. */
    public fun toRaster(): KiteRaster = KiteRaster(width, height, surface.toPixelBuffer().ints)

    /**
     * The pixels as ARGB with each colour channel premultiplied by the alpha, as they are kept.
     * A browser canvas keeps the same 8-bit values, so its `getImageData` reads from these.
     */
    public fun toPremultipliedRaster(): KiteRaster = KiteRaster(width, height, surface.snapshot().ints)

    /** Fills every pixel with [color], as a page background. */
    public fun clear(color: RgbColor? = null, alpha: Double = 1.0) {
        if (color == null) surface.clear() else surface.clear(color.r, color.g, color.b, alpha)
    }

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}
    override fun endPage() {}

    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? = hostOutlines?.invoke(text, fontSpec)

    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        surface.fill(path, ctm, solid(color, alpha), evenOdd, blendMode)
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        // A width of 0 is one device pixel, and any other pen is at least a fifth of one (pdfStrokePen).
        val base = pdfStrokeStyle(lineWidth, lineCap, lineJoin, miterLimit, dashArray, dashPhase)
        val style = StrokeStyle(
            base.width, base.cap, base.join, base.miterLimit, base.dashes, base.dashPhase,
            zeroWidthPx = 1.0, minWidthPx = THIN_LINE_FLOOR,
        )
        surface.stroke(path, ctm, solid(color, alpha), style, blendMode)
    }

    override fun fillShading(shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?, alpha: Double, blendMode: KiteBlendMode) {
        if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
        if (ctm.invert() == null) return
        val stops = shading.sampleStops(GRADIENT_STEPS) ?: return
        val a = alpha.coerceIn(0.0, 1.0)
        val table = ColorTable(stops.colors.map { Paint.Solid(it.r, it.g, it.b, a) })
        fun spread(extend: Boolean) = if (extend) Spread.Pad else Spread.None
        // The gradient lives in the space of the fill transform, so the paint carries what the path does not.
        val paintTransform = if (clipPath != null) KiteMatrix.IDENTITY else ctm
        val paint = when (shading) {
            is KiteShading.Axial -> shading.coords.let { c ->
                Paint.LinearGradient(c[0], c[1], c[2], c[3], table, spread(shading.extendStart), spread(shading.extendEnd), paintTransform)
            }
            is KiteShading.Radial -> shading.coords.let { c ->
                Paint.RadialGradient(
                    c[0], c[1], c[2], c[3], c[4], c[5], table, spread(shading.extendStart), spread(shading.extendEnd), paintTransform,
                )
            }
            else -> return
        }
        val box = shading.bbox
        if (box != null) pushClip(KitePath.Builder().apply { rectangle(box.left, box.bottom, box.right - box.left, box.top - box.bottom) }.build(), ctm, false)
        try {
            if (clipPath != null) surface.fill(clipPath, ctm, paint, false, blendMode)
            else surface.fill(everything(), KiteMatrix.IDENTITY, paint, false, blendMode)
        } finally {
            if (box != null) popClip()
        }
    }

    override fun drawGlyphs(
        glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean, fontSpec: FontSpec,
        textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
    ) {
        val unitScale = if (hasOutlines) fontSize / unitsPerEm else fontSize / 1000.0
        var pen = 0.0
        // One path for the run, so two glyphs that overlap composite once.
        val run = ArrayList<KitePath.Segment>()
        for (glyph in glyphs) {
            val outline = if (hasOutlines) glyph.outline else if (glyph.text.isBlank()) null else hostGlyphOutline(glyph.text, fontSpec)
            if (outline != null && !outline.isEmpty()) {
                // A host-font glyph draws at the pen, as on every canvas (KiteCanvas.drawGlyphs, #904).
                val dx = if (hasOutlines) glyph.xOffset * unitScale else 0.0
                val dy = if (hasOutlines) glyph.yOffset * unitScale else 0.0
                val m = textToDevice
                    .concat(KiteMatrix.translation(pen + dx, dy))
                    .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))
                transform(outline, m, run)
            }
            pen += glyph.advanceWidth * fontSize / 1000.0 + glyph.advanceAdjust
        }
        if (run.isNotEmpty()) surface.fill(KitePath(run), KiteMatrix.IDENTITY, solid(color, alpha), false, blendMode)
    }

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        val again = ended?.takeIf { it.isOf(path, ctm, evenOdd) }
        if (again != null) ended = null else surface.pushClip(path, ctm, evenOdd)
        clips.add(again ?: Clip(path, ctm, evenOdd))
    }

    override fun popClip() {
        takeEndedClipOff()
        if (clips.size > clipBase) ended = clips.removeAt(clips.size - 1) else target.popClip()
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double): Unit = drawImage(image, ctm, alpha, KiteBlendMode.Normal)

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        if (ctm.invert() == null) return
        val sampling = imageSampling(image.width, image.height, ctm, image.interpolate)
        val pixels = images.getOrPut(image, sampling, { it.size.toLong() * 4 }) {
            image.toSampledRgbaBytes(sampling)?.let { bytes ->
                IntArray(bytes.size / 4) { i ->
                    premultiply(
                        (bytes[i * 4 + 3].toInt() and 255 shl 24) or (bytes[i * 4].toInt() and 255 shl 16) or
                            (bytes[i * 4 + 1].toInt() and 255 shl 8) or (bytes[i * 4 + 2].toInt() and 255),
                    )
                }
            }
        } ?: return
        val buffer = PixelBuffer.ofInts(pixels, sampling.rasterWidth(image.width), sampling.rasterHeight(image.height), AlphaKind.Premultiplied)
        surface.drawPixels(buffer, ctm, alpha, sampling.smooth, blendMode)
    }

    override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        // The group's layer covers its box under the CTM, cut to where it can composite (#842).
        val b = bbox.normalized()
        val box = KitePath.Builder().apply { rectangle(b.left, b.bottom, b.right - b.left, b.top - b.bottom) }.build().bounds(ctm)
            ?: Bounds(0.0, 0.0, 0.0, 0.0)
        // A non-isolated group in Normal starts from its backdrop and mixes back by its alpha (ISO 32000-1,
        // 11.4.5 and 11.4.8; #759, #1035). The surface does both.
        // An element of a knockout group does not start from the earlier paints of that group, and
        // [popElement] composites it.
        val element = knockingOut
        if (element) surface.pushLayer(1.0, blendMode, box, isolated = true, knockout = knockout)
        else surface.pushLayer(alpha, blendMode, box, isolated, knockout)
        groups.add(OpenGroup(bases.size, alpha.takeIf { element }))
        bases.add(clips.size)
        knockouts.add(knockout)
    }

    override fun endTransparencyGroup() {
        val group = groups.removeLastOrNull() ?: return
        if (group.elementAlpha == null) {
            surface.popLayer()
        } else {
            // Without the clips of the group, its paint bounds are the box of its layer.
            while (clips.size > clipBase) popClip()
            val (left, top, w, h) = paintBox()
            if (w > 0 && h > 0) popElement(surface.snapshot(left, top, w, h).ints, left, top, w, h, group.elementAlpha) else surface.popLayer()
        }
        closeTo(group.depth)
    }

    /**
     * Ends the open layer, which holds one element of a knockout group, with the premultiplied
     * [pixels] of its box in it. ISO 32000-1, 11.4.6: the element composites with the backdrop that
     * the group started from, and the result replaces the earlier paints by the element's shape. The
     * alpha of a pixel is its shape, and [alpha], scaled by [mask], is its opacity. The surface keeps
     * the backdrop of a knockout layer and mixes by the mask that it gets, so the shape is that mask
     * and the pixels carry the opacity alone (#1386).
     */
    private fun popElement(pixels: IntArray, left: Int, top: Int, w: Int, h: Int, alpha: Double, mask: AlphaMask? = null) {
        val shape = FloatArray(w * h)
        val colors = IntArray(w * h)
        for (i in shape.indices) {
            val p = pixels[i]
            shape[i] = (p ushr 24) / 255f
            if (p ushr 24 == 0) continue
            val opacity = alpha.coerceIn(0.0, 1.0) * (mask?.values?.get(i) ?: 1f)
            colors[i] = premultiply((opacity * 255 + 0.5).toInt() shl 24 or (unpremultiply(p) and 0xFFFFFF))
        }
        surface.writePixels(PixelBuffer.ofInts(colors, w, h, AlphaKind.Premultiplied), left, top)
        surface.popLayer(AlphaMask(left, top, w, h, shape))
    }

    override fun applySoftMask(kind: SoftMask.Kind, maskBBox: KiteRectangle, maskCtm: KiteMatrix, render: () -> Unit, renderMask: (KiteCanvas) -> Unit): Unit =
        applySoftMask(kind, maskBBox, maskCtm, null, render, renderMask)

    override fun applySoftMask(
        kind: SoftMask.Kind, maskBBox: KiteRectangle, maskCtm: KiteMatrix, transfer: KiteMaskTransfer?,
        render: () -> Unit, renderMask: (KiteCanvas) -> Unit,
    ) {
        // The content and the mask cover where the content can composite, not the canvas (#842). A
        // luminosity mask's backdrop can show outside its box, so the mask's box does not bound them.
        val box = paintBox()
        // An element of a knockout group sees none of the earlier paints of that group (11.4.6, #1386).
        val element = knockingOut
        val content = maskedContent(box, element, render)
        // The renderer hands the same callback while the same mask applies, so a mask rendered under
        // the same clips serves every paint under it, and its group renders once (#912).
        val key = MaskKey(renderMask, kind, transfer, clips.toList(), bases.size)
        val mask = keptMask(key) ?: keepMask(key, box, renderedMask(box, kind.readsColor, renderMask))
        compositeMasked(content, box, mask, element)
    }

    // A mask can hold a mask, and each level keeps the frames of what renders it, so these steps are
    // functions of their own, which are off the stack while the mask renders (#1069).

    /** What [render] paints inside [box], for a soft mask to gate. */
    private fun maskedContent(box: IntArray, element: Boolean, render: () -> Unit): PixelBuffer {
        val (left, top, w, h) = box
        // The content starts from the page under it, so each paint blends with the real backdrop in
        // its own mode, and the mask then mixes the result into the page (ISO 32000-1, 11.6.4.3; #764).
        return capture(left, top, w, h, if (element) null else surface.snapshot(left, top, w, h)) { render() }
    }

    private fun keptMask(key: MaskKey): AlphaMask? = lastMask?.takeIf { it.first == key }?.second

    private fun keepMask(key: MaskKey, box: IntArray, drawn: IntArray): AlphaMask =
        AlphaMask(box[0], box[1], box[2], box[3], maskValues(drawn, key.kind, key.transfer)).also { lastMask = key to it }

    private fun renderedMask(box: IntArray, luminosity: Boolean, renderMask: (KiteCanvas) -> Unit): IntArray =
        capture(box[0], box[1], box[2], box[3], if (luminosity) blackOver(box) else null) { renderMask(this) }.ints

    /** A luminosity mask composites its group over opaque black (ISO 32000-1, 11.6.5.2). */
    private fun blackOver(box: IntArray): PixelBuffer =
        PixelBuffer.ofInts(IntArray(box[2] * box[3]) { BLACK }, box[2], box[3], AlphaKind.Premultiplied)

    private fun compositeMasked(content: PixelBuffer, box: IntArray, mask: AlphaMask, element: Boolean) {
        val (left, top, w, h) = box
        val bounds = Bounds(left.toDouble(), top.toDouble(), (left + w).toDouble(), (top + h).toDouble())
        if (element) {
            surface.pushLayer(1.0, KiteBlendMode.Normal, bounds)
            popElement(content.ints, left, top, w, h, 1.0, mask)
            return
        }
        // A layer from the backdrop that holds the content mixes into the page by the mask and the clip.
        surface.pushLayer(1.0, KiteBlendMode.Normal, bounds, isolated = false)
        surface.writePixels(content, left, top)
        surface.popLayer(mask)
    }

    private fun maskValues(drawn: IntArray, kind: SoftMask.Kind, transfer: KiteMaskTransfer?): FloatArray {
        val luminosity = kind.readsColor
        val values = FloatArray(drawn.size)
        for (i in values.indices) {
            val p = drawn[i]
            val level = if (luminosity) kind.levelOf(p ushr 16 and 0xFF, p ushr 8 and 0xFF, p and 0xFF) else p ushr 24
            values[i] = (transfer?.get(level) ?: level) / 255f
        }
        return values
    }

    /**
     * What a rendered mask depends on: the renderer's callback, which stands for the mask group in
     * its coordinate system, the kind, the transfer, the clips it rendered under, each the same
     * object while it stays, and the depth of layers, as a mask inside a group renders for that group.
     */
    private data class MaskKey(
        val render: Any, val kind: SoftMask.Kind, val transfer: KiteMaskTransfer?, val clips: List<Any?>, val depth: Int,
    ) {
        override fun equals(other: Any?): Boolean = other is MaskKey && other.render === render && other.kind == kind &&
            other.transfer === transfer && other.depth == depth && other.clips.size == clips.size &&
            clips.indices.all { other.clips[it] === clips[it] }
        override fun hashCode(): Int = depth
    }

    /** The last mask this canvas rendered, with what it depends on. */
    private var lastMask: Pair<MaskKey, AlphaMask>? = null

    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        val corners = listOf(region.left to region.bottom, region.right to region.bottom, region.left to region.top, region.right to region.top)
        val xs = corners.map { (x, y) -> ctm.transformX(x, y) }
        val ys = corners.map { (x, y) -> ctm.transformY(x, y) }
        val (pl, pt, pw, ph) = paintBox()
        val left = max(floor(xs.min()).toInt(), pl)
        val top = max(floor(ys.min()).toInt(), pt)
        val right = min(ceil(xs.max()).toInt(), pl + pw)
        val bottom = min(ceil(ys.max()).toInt(), pt + ph)
        if (left >= right || top >= bottom) return true
        val w = right - left
        val h = bottom - top
        return step.run(object : KiteRasterScope {
            override val width: Int = w
            override val height: Int = h
            override val toPixels: KiteMatrix = KiteMatrix.translation(-left.toDouble(), -top.toDouble()).concat(ctm)

            override fun backdrop(): KiteRaster = straight(surface.snapshot(left, top, w, h).ints, w, h)

            // The step's buffers cover its own box, not the canvas (#842).
            override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster {
                val start = initial?.let { r -> PixelBuffer.ofInts(IntArray(w * h) { premultiply(r.pixels[it]) }, w, h, AlphaKind.Premultiplied) }
                return straight(capture(left, top, w, h, start, content).ints, w, h)
            }

            override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
                val pixels = IntArray(w * h) { premultiply(raster.pixels[it]) }
                val bounds = Bounds(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
                if (knockingOut) {
                    surface.pushLayer(1.0, blendMode, bounds)
                    popElement(pixels, left, top, w, h, alpha)
                    return
                }
                surface.pushLayer(alpha, blendMode, bounds)
                surface.writePixels(PixelBuffer.ofInts(pixels, w, h, AlphaKind.Premultiplied), left, top)
                surface.popLayer()
            }
        })
    }

    /**
     * Runs [content] into a new buffer over a box of the canvas, as [RasterSurface.capture] does. When
     * [content] throws, the groups and clips it opened are dropped with the buffer, and the exception
     * goes on: the canvas stays usable, as the other canvases' `finally` keeps them (#765).
     */
    private fun capture(left: Int, top: Int, w: Int, h: Int, initial: PixelBuffer?, content: () -> Unit): PixelBuffer {
        val depth = bases.size
        val groupDepth = groups.size
        bases.add(clips.size)
        knockouts.add(false)
        try {
            return surface.capture(left, top, w, h, initial) {
                content()
                // A clip that ended inside goes before the buffer closes.
                takeEndedClipOff()
            }
        } finally {
            // When the content threw, its clips went with its buffer.
            ended = null
            closeCapture(depth, groupDepth)
        }
    }

    /** The surface closes the layers that the content of a capture left open, with their clips. */
    private fun closeCapture(depth: Int, groupDepth: Int) {
        while (groups.size > groupDepth) groups.removeAt(groups.size - 1)
        closeTo(depth)
    }

    /** Drops the bookkeeping of the layers above [depth] and of the clips inside them. */
    private fun closeTo(depth: Int) {
        if (bases.size <= depth) return
        val keep = bases[depth]
        while (bases.size > depth) {
            bases.removeAt(bases.size - 1)
            knockouts.removeAt(knockouts.size - 1)
        }
        while (clips.size > keep) clips.removeAt(clips.size - 1)
    }

    /** Where paints can land now, as left, top, width and height. */
    private fun paintBox(): IntArray {
        val b = surface.paintBounds()
        val l = b.minX.toInt()
        val t = b.minY.toInt()
        return intArrayOf(l, t, b.maxX.toInt() - l, b.maxY.toInt() - t)
    }

    private fun solid(color: RgbColor, alpha: Double): Paint.Solid = Paint.Solid(color.r, color.g, color.b, alpha)

    private fun everything(): KitePath = KitePath.Builder().apply { rectangle(0.0, 0.0, width.toDouble(), height.toDouble()) }.build()

    /** Adds the segments of [path] under [m] to [out]. An affine map of a curve's control points maps the curve. */
    private fun transform(path: KitePath, m: KiteMatrix, out: MutableList<KitePath.Segment>) {
        for (s in path.segments) out.add(
            when (s) {
                is KitePath.Segment.MoveTo -> KitePath.Segment.MoveTo(m.transformX(s.x, s.y), m.transformY(s.x, s.y))
                is KitePath.Segment.LineTo -> KitePath.Segment.LineTo(m.transformX(s.x, s.y), m.transformY(s.x, s.y))
                is KitePath.Segment.QuadTo -> KitePath.Segment.QuadTo(m.transformX(s.x1, s.y1), m.transformY(s.x1, s.y1), m.transformX(s.x2, s.y2), m.transformY(s.x2, s.y2))
                is KitePath.Segment.CurveTo -> KitePath.Segment.CurveTo(
                    m.transformX(s.x1, s.y1), m.transformY(s.x1, s.y1), m.transformX(s.x2, s.y2), m.transformY(s.x2, s.y2),
                    m.transformX(s.x3, s.y3), m.transformY(s.x3, s.y3),
                )
                KitePath.Segment.Close -> KitePath.Segment.Close
            },
        )
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()

        /** The longest side of a canvas, 65,536 pixels, about the most that a browser canvas allows. */
        const val MAX_SIDE = 1 shl 16

        /** Colours a gradient is sampled at, enough that a step is under one level of a byte. */
        const val GRADIENT_STEPS = 1024

        /** The thinnest pen of a width above 0, in device pixels: MuPDF's 2 / (8 + 2) at 8 bits of anti-aliasing. */
        const val THIN_LINE_FLOOR = 0.2

        /** A straight ARGB pixel as premultiplied, each channel rounded. */
        fun premultiply(argb: Int): Int {
            val a = argb ushr 24
            if (a == 255) return argb
            if (a == 0) return 0
            val r = ((argb ushr 16 and 255) * a + 127) / 255
            val g = ((argb ushr 8 and 255) * a + 127) / 255
            val b = ((argb and 255) * a + 127) / 255
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        /** A premultiplied ARGB pixel as straight, each channel rounded. */
        fun unpremultiply(p: Int): Int {
            val a = p ushr 24
            if (a == 255 || a == 0) return if (a == 0) 0 else p
            val r = min(255, ((p ushr 16 and 255) * 255 + a / 2) / a)
            val g = min(255, ((p ushr 8 and 255) * 255 + a / 2) / a)
            val b = min(255, ((p and 255) * 255 + a / 2) / a)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        /** [premultiplied] pixels, [w] by [h], as a straight raster. */
        fun straight(premultiplied: IntArray, w: Int, h: Int): KiteRaster = KiteRaster(w, h, IntArray(w * h) { unpremultiply(premultiplied[it]) })
    }
}
