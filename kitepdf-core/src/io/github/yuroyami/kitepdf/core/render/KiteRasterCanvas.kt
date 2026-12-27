package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kitecanvas.pixels.PixelLayout
import io.github.yuroyami.kitecanvas.pixels.converted
import io.github.yuroyami.kitecanvas.vector.AlphaMask
import io.github.yuroyami.kitecanvas.vector.Bounds
import io.github.yuroyami.kitecanvas.vector.FillRule
import io.github.yuroyami.kitecanvas.vector.GradientColors
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteColor
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.Paint
import io.github.yuroyami.kitecanvas.vector.PixelRect
import io.github.yuroyami.kitecanvas.vector.RasterSurface
import io.github.yuroyami.kitecanvas.vector.Spread
import io.github.yuroyami.kitecanvas.vector.SurfaceMark
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import kotlin.math.ceil
import kotlin.math.floor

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

    /** One clip of the surface: what [pushClip] got. */
    private class Clip(val path: KitePath, val ctm: KiteMatrix, val evenOdd: Boolean) {
        fun isOf(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean): Boolean =
            evenOdd == this.evenOdd && ctm == this.ctm && path.segments == this.path.segments
    }

    private val images = KiteBitmapCache<PixelBuffer>()

    /** The clips that are open, those of the levels around the innermost group or capture included. */
    private val clips = ArrayList<Clip>()

    /** An open group: the clips and layers of the surface before it, the clips that were open in the level around it, and its kind. */
    private class Group(val before: SurfaceMark, val outerClips: Int, val knockout: Boolean)

    /** The open groups. A [capture] starts a level of its own at [groupBase], so its content cannot close a group around it. */
    private val groups = ArrayList<Group>()
    private var groupBase = 0

    /** The clips that are open in the innermost group or capture. */
    private var openClips = 0

    /** Whether paints now go to the layer of a knockout group. */
    private val knockingOut: Boolean get() = groups.size > groupBase && groups.last().knockout

    override fun clipDeviceBounds(): KiteRectangle {
        val b = surface.paintBounds()
        return KiteRectangle(b.left.toDouble(), b.top.toDouble(), b.right.toDouble(), b.bottom.toDouble())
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
        if (color == null) surface.clear() else surface.clear(KiteColor(color.r, color.g, color.b, alpha))
    }

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}
    override fun endPage() {}

    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? = hostOutlines?.invoke(text, fontSpec)

    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        surface.fill(path, solid(color, alpha), ctm, ruleOf(evenOdd), blendMode = blendMode)
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        // A width of 0 is one device pixel, and any other pen is at least a fifth of one (pdfStrokePen).
        val style = pdfStrokeStyle(lineWidth, lineCap, lineJoin, miterLimit, dashArray, dashPhase)
        surface.stroke(path, solid(color, alpha), style, ctm, THIN_LINES, blendMode = blendMode)
    }

    override fun fillShading(shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?, alpha: Double, blendMode: KiteBlendMode) {
        if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
        if (ctm.invert() == null) return
        val stops = shading.sampleStops(GRADIENT_STEPS) ?: return
        val table = GradientColors.Table(stops.colors.map { KiteColor(it.r, it.g, it.b) })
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
            if (clipPath != null) surface.fill(clipPath, paint, ctm, alpha = alpha, blendMode = blendMode)
            else surface.fill(everything(), paint, alpha = alpha, blendMode = blendMode)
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
        val run = KitePath.Builder()
        for (glyph in glyphs) {
            val outline = if (hasOutlines) glyph.outline else if (glyph.text.isBlank()) null else hostGlyphOutline(glyph.text, fontSpec)
            if (outline != null && !outline.isEmpty()) {
                // A host-font glyph draws at the pen, as on every canvas (KiteCanvas.drawGlyphs, #904).
                val dx = if (hasOutlines) glyph.xOffset * unitScale else 0.0
                val dy = if (hasOutlines) glyph.yOffset * unitScale else 0.0
                val m = textToDevice
                    .concat(KiteMatrix.translation(pen + dx, dy))
                    .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))
                run.addPath(outline, m)
            }
            pen += glyph.advanceWidth * fontSize / 1000.0 + glyph.advanceAdjust
        }
        surface.fill(run.build(), solid(color, alpha), blendMode = blendMode)
    }

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        val again = ended?.takeIf { it.isOf(path, ctm, evenOdd) }
        if (again != null) ended = null else surface.pushClip(path, ctm, ruleOf(evenOdd))
        clips.add(again ?: Clip(path, ctm, evenOdd))
        openClips++
    }

    override fun popClip() {
        if (openClips == 0) return
        takeEndedClipOff()
        ended = clips.removeAt(clips.lastIndex)
        openClips--
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double): Unit = drawImage(image, ctm, alpha, KiteBlendMode.Normal)

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        if (ctm.invert() == null) return
        if (image.kind != KiteImageData.Kind.RAW) return drawPlaceholder(ctm)
        // An upright image covers whole pixels, as on the other canvases (#300, #1338).
        val fitted = gridFitImage(ctm)
        val sampling = imageSampling(image.width, image.height, fitted, image.interpolate)
        val pixels = images.getOrPut(image, sampling, { it.width.toLong() * it.height * 4 }) {
            image.toSampledRgbaBytes(sampling)?.let { bytes ->
                PixelBuffer.ofBytes(bytes, sampling.rasterWidth(image.width), sampling.rasterHeight(image.height), PixelLayout.RgbaBytes, AlphaKind.Straight)
                    .converted(PixelLayout.ArgbInt, AlphaKind.Premultiplied)
            }
        } ?: return drawPlaceholder(ctm)
        surface.drawPixels(pixels, fitted.concat(KiteMatrix.forUnitSquare(pixels.width, pixels.height)), alpha, blendMode, sampling.smooth)
    }

    /** The grey box that stands for an image that did not decode, as every canvas draws it (#184, #1295). */
    private fun drawPlaceholder(ctm: KiteMatrix) {
        val box = KitePath.Builder().apply { rectangle(0.0, 0.0, 1.0, 1.0) }.build()
        fillPath(box, ctm, PLACEHOLDER_FILL, evenOdd = false)
        strokePath(box, ctm, PLACEHOLDER_EDGE, lineWidth = 0.01)
    }

    override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        val before = Group(surface.mark(), openClips, knockout)
        // Such a group looks the same painted straight onto what lies under it (ISO 32000-1, 11.4.8, #1418). In a
        // knockout group its paints would replace each other, so there it is one element, on a layer of its own.
        val plain = !isolated && !knockout && !knockingOut && alpha >= 1.0 && blendMode == KiteBlendMode.Normal
        groups.add(before)
        openClips = 0
        // The group's layer covers its box under the CTM, cut to where it can composite (#842).
        val b = bbox.normalized()
        val box = KitePath.Builder().apply { rectangle(b.left, b.bottom, b.right - b.left, b.top - b.bottom) }.build().bounds(ctm)
            ?: PixelRect.EMPTY.toBounds()
        if (plain) return cutTo(box)
        // A non-isolated group in Normal starts from its backdrop and mixes back by its alpha (ISO 32000-1,
        // 11.4.5 and 11.4.8; #759, #1035). The surface does both.
        // Inside a knockout group, the surface also starts the layer from the backdrop of that group and
        // replaces the earlier paints by the shape of the layer (11.4.6, #1386).
        surface.pushLayer(alpha, blendMode, box, isolated, knockout)
    }

    /** Keeps the paints of a group without a layer in the pixels of its [box], as a layer does. A clip costs time, so there is none where the page is cut to the box already. */
    private fun cutTo(box: Bounds) {
        val left = floor(box.minX)
        val top = floor(box.minY)
        val right = ceil(box.maxX)
        val bottom = ceil(box.maxY)
        val now = surface.paintBounds()
        if (now.isEmpty() || left <= now.left && top <= now.top && right >= now.right && bottom >= now.bottom) return
        surface.pushClip(KitePath.Builder().apply { rectangle(left, top, right - left, bottom - top) }.build(), KiteMatrix.IDENTITY, ruleOf(false))
    }

    override fun endTransparencyGroup() {
        if (groups.size == groupBase) return
        val group = groups.removeAt(groups.lastIndex)
        surface.restore(group.before)
        repeat(openClips) { clips.removeAt(clips.lastIndex) }
        openClips = group.outerClips
    }

    /**
     * Draws the [straight] pixels of [box] as one element of a knockout group (ISO 32000-1, 11.4.6,
     * #1386). The alpha of a pixel is its shape, which replaces the earlier paints of the group.
     * [alpha] and [mask] are its opacity, which changes the colour only. The pixels go through a layer
     * of their own, because the surface keeps shape and opacity apart for a layer and not for pixels.
     */
    private fun drawElement(straight: IntArray, box: PixelRect, alpha: Double, blendMode: KiteBlendMode, mask: AlphaMask? = null) {
        val shape = FloatArray(straight.size) { (straight[it] ushr 24) / 255f }
        val colors = IntArray(straight.size) { straight[it] or BLACK }
        surface.pushLayer(alpha, blendMode, box.toBounds())
        surface.drawPixels(PixelBuffer.ofInts(colors, box.width, box.height, AlphaKind.Opaque), box.left, box.top, mask = AlphaMask(box, shape))
        surface.popLayer(mask)
    }

    override fun applySoftMask(kind: SoftMask.Kind, maskBBox: KiteRectangle, maskCtm: KiteMatrix, render: () -> Unit, renderMask: (KiteCanvas) -> Unit): Unit =
        applySoftMask(kind, maskBBox, maskCtm, null, render, renderMask)

    override fun applySoftMask(
        kind: SoftMask.Kind, maskBBox: KiteRectangle, maskCtm: KiteMatrix, transfer: KiteMaskTransfer?,
        render: () -> Unit, renderMask: (KiteCanvas) -> Unit,
    ) {
        // The content and the mask cover where the content can composite, not the canvas (#842). A
        // luminosity mask's backdrop can show outside its box, so the mask's box does not bound them.
        val box = surface.paintBounds()
        // An element of a knockout group sees none of the earlier paints of that group (11.4.6, #1386).
        val element = knockingOut
        val content = maskedContent(box, element, render)
        // The renderer hands the same callback while the same mask applies, so a mask rendered under
        // the same clips serves every paint under it, and its group renders once (#912).
        val key = MaskKey(renderMask, kind, transfer, surface.mark())
        val mask = keptMask(key) ?: keepMask(key, box, renderedMask(box, kind.readsColor, renderMask))
        compositeMasked(content, box, mask, element)
    }

    // A mask can hold a mask, and each level keeps the frames of what renders it, so these steps are
    // functions of their own, which are off the stack while the mask renders (#1069).

    /** What [render] paints inside [box], for a soft mask to gate. */
    private fun maskedContent(box: PixelRect, element: Boolean, render: () -> Unit): PixelBuffer {
        // The content starts from the page under it, so each paint blends with the real backdrop in
        // its own mode, and the mask then mixes the result into the page (ISO 32000-1, 11.6.4.3; #764).
        return capture(box, if (element) null else surface.snapshot(box)) { render() }
    }

    private fun keptMask(key: MaskKey): AlphaMask? = lastMask?.takeIf { it.first == key }?.second

    private fun keepMask(key: MaskKey, box: PixelRect, drawn: IntArray): AlphaMask =
        AlphaMask(box, maskValues(drawn, key.kind, key.transfer)).also { lastMask = key to it }

    private fun renderedMask(box: PixelRect, luminosity: Boolean, renderMask: (KiteCanvas) -> Unit): IntArray =
        capture(box, if (luminosity) blackOver(box) else null) { renderMask(this) }.ints

    /** A luminosity mask composites its group over opaque black (ISO 32000-1, 11.6.5.2). */
    private fun blackOver(box: PixelRect): PixelBuffer =
        PixelBuffer.ofInts(IntArray(box.width * box.height) { BLACK }, box.width, box.height, AlphaKind.Premultiplied)

    private fun compositeMasked(content: PixelBuffer, box: PixelRect, mask: AlphaMask, element: Boolean) {
        if (element) return drawElement(content.converted(PixelLayout.ArgbInt, AlphaKind.Straight).ints, box, 1.0, KiteBlendMode.Normal, mask)
        // A layer from the backdrop that holds the content mixes into the page by the mask and the clip.
        surface.pushLayer(bounds = box.toBounds(), isolated = false)
        surface.writePixels(content, box.left, box.top)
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
     * its coordinate system, the kind, the transfer, and the clips and layers it rendered under.
     */
    private class MaskKey(private val render: Any, val kind: SoftMask.Kind, val transfer: KiteMaskTransfer?, private val under: SurfaceMark) {
        override fun equals(other: Any?): Boolean =
            other is MaskKey && other.render === render && other.kind == kind && other.transfer === transfer && other.under == under
        override fun hashCode(): Int = under.hashCode()
    }

    /** The last mask this canvas rendered, with what it depends on. */
    private var lastMask: Pair<MaskKey, AlphaMask>? = null

    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        val corners = listOf(region.left to region.bottom, region.right to region.bottom, region.left to region.top, region.right to region.top)
        val xs = corners.map { (x, y) -> ctm.transformX(x, y) }
        val ys = corners.map { (x, y) -> ctm.transformY(x, y) }
        // Far outside of every canvas, and near enough that a width and a height still count.
        fun pixel(at: Double) = at.coerceIn(-FAR, FAR).toInt()
        val reach = PixelRect(pixel(floor(xs.min())), pixel(floor(ys.min())), pixel(ceil(xs.max())), pixel(ceil(ys.max())))
        val box = reach.intersect(surface.paintBounds())
        if (box.isEmpty()) return true
        return step.run(object : KiteRasterScope {
            override val width: Int = box.width
            override val height: Int = box.height
            override val toPixels: KiteMatrix = KiteMatrix.translation(-box.left.toDouble(), -box.top.toDouble()).concat(ctm)

            override fun backdrop(): KiteRaster = straight(surface.snapshot(box))

            // The step's buffers cover its own box, not the canvas (#842).
            override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster {
                return straight(capture(box, initial?.let(::pixelsOf), content))
            }

            override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
                if (knockingOut) drawElement(raster.pixels, box, alpha, blendMode)
                else surface.drawPixels(pixelsOf(raster), box.left, box.top, alpha, blendMode)
            }
        })
    }

    /**
     * Runs [content] into a new buffer over a box of the canvas, as [RasterSurface.capture] does. When
     * [content] throws, the groups and clips it opened are dropped with the buffer, and the exception
     * goes on: the canvas stays usable, as the other canvases' `finally` keeps them (#765).
     */
    private fun capture(box: PixelRect, initial: PixelBuffer?, content: () -> Unit): PixelBuffer {
        val outerBase = groupBase
        val outerClips = openClips
        val allClips = clips.size
        groupBase = groups.size
        openClips = 0
        try {
            return surface.capture(box, initial) {
                content()
                // A clip that ended inside goes before the buffer closes.
                takeEndedClipOff()
            }
        } finally {
            // The surface closes the layers that the content left open, with their clips, and an ended clip too.
            ended = null
            while (clips.size > allClips) clips.removeAt(clips.lastIndex)
            while (groups.size > groupBase) groups.removeAt(groups.lastIndex)
            groupBase = outerBase
            openClips = outerClips
        }
    }

    private fun solid(color: RgbColor, alpha: Double): Paint.Solid = Paint.Solid(KiteColor(color.r, color.g, color.b, alpha))

    private fun ruleOf(evenOdd: Boolean) = if (evenOdd) FillRule.EvenOdd else FillRule.NonZero

    private fun everything(): KitePath = KitePath.Builder().apply { rectangle(0.0, 0.0, width.toDouble(), height.toDouble()) }.build()

    private companion object {
        const val BLACK = 0xFF000000.toInt()

        /** The furthest pixel that a box of a raster step names. */
        const val FAR = 1e9

        /** The grey of the box for an image that did not decode, and of its edge. */
        val PLACEHOLDER_FILL = RgbColor(0xE0 / 255.0, 0xE0 / 255.0, 0xE0 / 255.0)
        val PLACEHOLDER_EDGE = RgbColor(0x88 / 255.0, 0x88 / 255.0, 0x88 / 255.0)

        /** The longest side of a canvas, 65,536 pixels, about the most that a browser canvas allows. */
        const val MAX_SIDE = 1 shl 16

        /** Colours a gradient is sampled at, enough that a step is under one level of a byte. */
        const val GRADIENT_STEPS = 1024

        val THIN_LINES = pdfStrokeFloor()

        /** The straight pixels of [raster]. The surface premultiplies them. */
        fun pixelsOf(raster: KiteRaster): PixelBuffer = PixelBuffer.ofInts(raster.pixels, raster.width, raster.height, AlphaKind.Straight)

        fun straight(pixels: PixelBuffer): KiteRaster =
            KiteRaster(pixels.width, pixels.height, pixels.converted(PixelLayout.ArgbInt, AlphaKind.Straight).ints)
    }
}
