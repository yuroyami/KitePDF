package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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
 * A side over 65,536 pixels, or more than [KITE_DEFAULT_MAX_RASTER_PIXELS] pixels in all, throws
 * an [IllegalArgumentException].
 *
 * ```kotlin
 * val canvas = KiteRasterCanvas(300, 150)
 * svg.render(canvas, KiteMatrix.IDENTITY)
 * val pixels: KiteRaster = canvas.toRaster()
 * ```
 */
public class KiteRasterCanvas(
    public val width: Int,
    public val height: Int,
    private val hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
) : KiteCanvas {

    init {
        // Each side is bounded too: the scan keeps rows as wide as the canvas, even when the other side is 0.
        require(
            width in 0..MAX_SIDE && height in 0..MAX_SIDE &&
                width.toLong() * height <= KITE_DEFAULT_MAX_RASTER_PIXELS,
        ) {
            "a raster canvas of $width by $height pixels is too large"
        }
    }

    /**
     * Pixels being drawn, premultiplied ARGB, with the clip depth they started at. A layer covers
     * its own device box, [w] by [h] pixels from ([left], [top]), not the whole canvas, so a small
     * group costs its own area (#842).
     */
    private class Layer(val pixels: IntArray, val clipBase: Int, val left: Int, val top: Int, val w: Int, val h: Int) {
        /**
         * The pixels a knockout group started from, or null for a layer whose paints composite
         * over each other: each paint of a knockout group replaces, inside its shape, what the
         * earlier paints left over these (ISO 32000-1, 11.4.6; #759).
         */
        var knockoutBase: IntArray? = null
        val right: Int get() = left + w
        val bottom: Int get() = top + h
        fun index(x: Int, y: Int): Int = (y - top) * w + (x - left)
        fun at(x: Int, y: Int): Int = if (x < left || x >= right || y < top || y >= bottom) 0 else pixels[index(x, y)]
    }

    /**
     * One clip: the coverage of each pixel, combined with the clips under it in the same layer,
     * kept over the box of the clip path only, [stride] pixels wide from ([originLeft], [originTop]).
     * [left], [top], [right] and [bottom] bound the pixels it lets through.
     */
    private class Clip(
        val mask: FloatArray, val originLeft: Int, val originTop: Int, val stride: Int,
        val left: Int, val top: Int, val right: Int, val bottom: Int,
    ) {
        fun at(x: Int, y: Int): Float =
            if (x < left || x >= right || y < top || y >= bottom) 0f else mask[(y - originTop) * stride + (x - originLeft)]
    }

    /** Mask values over a box, as [Clip] keeps them. */
    private class Mask(val values: FloatArray, val left: Int, val top: Int, val w: Int, val h: Int) {
        fun at(x: Int, y: Int): Float =
            if (x < left || x >= left + w || y < top || y >= top + h) 0f else values[(y - top) * w + (x - left)]
    }

    private val layers = ArrayList<Layer>().apply { add(Layer(IntArray(width * height), 0, 0, 0, width, height)) }
    private val clips = ArrayList<Clip?>()
    private val scan = RasterScan(width, height)
    private val images = KiteBitmapCache<IntArray>()

    private val target: Layer get() = layers.last()

    /** The clip that drawing into the current layer goes through, or null for none. */
    private val clip: Clip? get() = if (clips.size > target.clipBase) clips.last() else null

    override fun clipDeviceBounds(): KiteRectangle {
        val layer = target
        var left = layer.left
        var top = layer.top
        var right = layer.left + layer.w
        var bottom = layer.top + layer.h
        clip?.let { c ->
            left = maxOf(left, c.left); top = maxOf(top, c.top)
            right = minOf(right, c.right); bottom = minOf(bottom, c.bottom)
        }
        return KiteRectangle(left.toDouble(), top.toDouble(), maxOf(left, right).toDouble(), maxOf(top, bottom).toDouble())
    }

    /** The pixels as straight ARGB. */
    public fun toRaster(): KiteRaster {
        val src = layers.first().pixels
        return KiteRaster(width, height, IntArray(src.size) { RasterBlend.unpremultiply(src[it]) })
    }

    /**
     * The pixels as ARGB with each colour channel premultiplied by the alpha, as they are kept.
     * A browser canvas keeps the same 8-bit values, so its `getImageData` reads from these.
     */
    public fun toPremultipliedRaster(): KiteRaster = KiteRaster(width, height, layers.first().pixels.copyOf())

    /** Fills every pixel with [color], as a page background. */
    public fun clear(color: RgbColor? = null, alpha: Double = 1.0) {
        val p = color?.let { RasterBlend.pack((it.r * alpha).toFloat(), (it.g * alpha).toFloat(), (it.b * alpha).toFloat(), alpha.toFloat()) } ?: 0
        layers.first().pixels.fill(p)
    }

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}
    override fun endPage() {}

    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? = hostOutlines?.invoke(text, fontSpec)

    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        scan.add(path, ctm)
        paint(evenOdd, solid(color, alpha), blendMode)
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        addStroke(path, ctm, lineWidth, dashArray, dashPhase, lineCap, lineJoin, miterLimit)
        paint(false, solid(color, alpha), blendMode)
    }

    /** Adds the outline of the stroke of [path] to the scan, in device pixels. */
    private fun addStroke(
        path: KitePath, ctm: KiteMatrix, lineWidth: Double, dashArray: List<Double>?, dashPhase: Double,
        lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        val pen = strokePen(ctm, lineWidth)
        val dashes = dashArray?.map { it * pen.dashScale }
        val strokeMatrix = pen.strokeMatrix
        if (strokeMatrix == null) {
            val device = transform(path, pen.pathMatrix)
            scan.add(device.strokeOutline(pen.width, lineCap, lineJoin, miterLimit, dashes, dashPhase * pen.dashScale, tolerance = 0.05), KiteMatrix.IDENTITY)
        } else {
            // The largest stretch, not the area scale, so a curve stays within 0.05 pixels along every axis.
            val scale = strokeMatrix.largestStretch()
            val outline = path.strokeOutline(pen.width, lineCap, lineJoin, miterLimit, dashes, dashPhase * pen.dashScale, tolerance = 0.05 / max(scale, 1e-9))
            scan.add(outline, strokeMatrix)
        }
    }

    override fun fillShading(shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?, alpha: Double, blendMode: KiteBlendMode) {
        if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
        val source = gradient(shading, ctm, alpha) ?: return
        val box = shading.bbox
        if (box != null) pushClip(KitePath.Builder().apply { rectangle(box.left, box.bottom, box.right - box.left, box.top - box.bottom) }.build(), ctm, false)
        try {
            if (clipPath != null) scan.add(clipPath, ctm) else scan.add(everything(), KiteMatrix.IDENTITY)
            paint(false, source, blendMode)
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
        var any = false
        for (glyph in glyphs) {
            val outline = if (hasOutlines) glyph.outline else if (glyph.text.isBlank()) null else hostGlyphOutline(glyph.text, fontSpec)
            if (outline != null && !outline.isEmpty()) {
                // A host-font glyph draws at the pen, as on every canvas (KiteCanvas.drawGlyphs, #904).
                val dx = if (hasOutlines) glyph.xOffset * unitScale else 0.0
                val dy = if (hasOutlines) glyph.yOffset * unitScale else 0.0
                val m = textToDevice
                    .concat(KiteMatrix.translation(pen + dx, dy))
                    .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))
                scan.add(outline, m)
                any = true
            }
            pen += glyph.advanceWidth * fontSize / 1000.0 + glyph.advanceAdjust
        }
        if (any) paint(false, solid(color, alpha), blendMode)
    }

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        val under = clip
        // The mask covers the clip path's device box, cut to the clip under it, not the canvas (#842).
        val box = intersect(deviceBox(path, ctm), under?.let { intArrayOf(it.left, it.top, it.right, it.bottom) } ?: intArrayOf(0, 0, width, height))
        val stride = box[2] - box[0]
        val mask = FloatArray(stride * (box[3] - box[1]))
        var left = width; var top = height; var right = 0; var bottom = 0
        scan.add(path, ctm)
        scan.fill(evenOdd, box[0], box[1], box[2], box[3]) { y, from, to, coverage ->
            for (x in from..to) {
                val c = coverage[x] * (under?.at(x, y) ?: 1f)
                if (c <= 0f) continue
                mask[(y - box[1]) * stride + (x - box[0])] = c
                left = min(left, x); right = max(right, x + 1); top = min(top, y); bottom = max(bottom, y + 1)
            }
        }
        clips.add(if (left < right) Clip(mask, box[0], box[1], stride, left, top, right, bottom) else Clip(FloatArray(0), 0, 0, 0, 0, 0, 0, 0))
    }

    /** The device pixels that the control points of [path] under [ctm] cover, as left, top, right and bottom, inside the canvas. */
    private fun deviceBox(path: KitePath, ctm: KiteMatrix): IntArray {
        var l = Double.POSITIVE_INFINITY; var t = Double.POSITIVE_INFINITY; var r = Double.NEGATIVE_INFINITY; var b = Double.NEGATIVE_INFINITY
        fun add(x: Double, y: Double) {
            val dx = ctm.transformX(x, y); val dy = ctm.transformY(x, y)
            if (dx < l) l = dx; if (dx > r) r = dx; if (dy < t) t = dy; if (dy > b) b = dy
        }
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> add(seg.x, seg.y)
            is KitePath.Segment.LineTo -> add(seg.x, seg.y)
            is KitePath.Segment.CurveTo -> { add(seg.x1, seg.y1); add(seg.x2, seg.y2); add(seg.x3, seg.y3) }
            is KitePath.Segment.QuadTo -> { add(seg.x1, seg.y1); add(seg.x2, seg.y2) }
            KitePath.Segment.Close -> {}
        }
        return boxOf(l, t, r, b)
    }

    /** [l], [t], [r] and [b] rounded out to whole pixels inside the canvas; empty when not finite. */
    private fun boxOf(l: Double, t: Double, r: Double, b: Double): IntArray {
        if (!(l.isFinite() && t.isFinite() && r.isFinite() && b.isFinite()) || r < l || b < t) return intArrayOf(0, 0, 0, 0)
        return intArrayOf(
            floor(l).coerceIn(0.0, width.toDouble()).toInt(), floor(t).coerceIn(0.0, height.toDouble()).toInt(),
            ceil(r).coerceIn(0.0, width.toDouble()).toInt(), ceil(b).coerceIn(0.0, height.toDouble()).toInt(),
        )
    }

    /** The intersection of two boxes of left, top, right and bottom, empty as 0, 0, 0, 0. */
    private fun intersect(a: IntArray, b: IntArray): IntArray {
        val l = max(a[0], b[0]); val t = max(a[1], b[1]); val r = min(a[2], b[2]); val bt = min(a[3], b[3])
        return if (l >= r || t >= bt) intArrayOf(0, 0, 0, 0) else intArrayOf(l, t, r, bt)
    }

    /** Where paints into the current layer can land: the layer's box, cut to its clip. */
    private fun paintBox(): IntArray {
        val layer = target
        val c = clip
        val box = intArrayOf(layer.left, layer.top, layer.right, layer.bottom)
        return if (c == null) box else intersect(box, intArrayOf(c.left, c.top, c.right, c.bottom))
    }

    /** A new transparent layer over [box], with the clip depth now. */
    private fun layerOver(box: IntArray, fill: Int = 0): Layer {
        val w = box[2] - box[0]; val h = box[3] - box[1]
        return Layer(IntArray(w * h).also { if (fill != 0) it.fill(fill) }, clips.size, box[0], box[1], w, h)
    }

    override fun popClip() {
        if (clips.size > target.clipBase) clips.removeAt(clips.size - 1)
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double): Unit = drawImage(image, ctm, alpha, KiteBlendMode.Normal)

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        val inverse = ctm.invert() ?: return
        val sampling = imageSampling(image.width, image.height, ctm, image.interpolate)
        val pixels = images.getOrPut(image, sampling, { it.size.toLong() * 4 }) {
            image.toSampledRgbaBytes(sampling)?.let { bytes ->
                IntArray(bytes.size / 4) { i ->
                    RasterBlend.premultiply(
                        (bytes[i * 4 + 3].toInt() and 255 shl 24) or (bytes[i * 4].toInt() and 255 shl 16) or
                            (bytes[i * 4 + 1].toInt() and 255 shl 8) or (bytes[i * 4 + 2].toInt() and 255),
                    )
                }
            }
        }
        pixels ?: return
        val w = sampling.rasterWidth(image.width)
        val h = sampling.rasterHeight(image.height)
        scan.add(KitePath.Builder().apply { rectangle(0.0, 0.0, 1.0, 1.0) }.build(), ctm)
        paint(false, ImageSource(pixels, w, h, inverse, sampling.smooth, alpha.toFloat()), blendMode)
    }

    override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        val fromBackdrop = !isolated && blendMode == KiteBlendMode.Normal
        groups.add(GroupState(alpha.toFloat(), blendMode, fromBackdrop))
        // The group's layer covers its box under the CTM, cut to where it can composite (#842).
        val b = bbox.normalized()
        val box = intersect(deviceBox(KitePath.Builder().apply { rectangle(b.left, b.bottom, b.right - b.left, b.top - b.bottom) }.build(), ctm), paintBox())
        val layer = layerOver(box)
        // A non-isolated group starts from its backdrop, so a paint inside blends with the page, and
        // at the end the layer mixes with the page by the group's alpha. One with a blend mode of its
        // own starts transparent, as on the other canvases (ISO 32000-1, 11.4.5; #759).
        if (fromBackdrop) copyBackdrop(layer)
        if (knockout) layer.knockoutBase = layer.pixels.copyOf()
        layers.add(layer)
    }

    /** Fills [layer] with the pixels under it, in the layer it opens over. */
    private fun copyBackdrop(layer: Layer) {
        val under = target
        for (y in layer.top until layer.bottom) for (x in layer.left until layer.right) layer.pixels[layer.index(x, y)] = under.at(x, y)
    }

    /**
     * Lays the premultiplied paint ([r], [g], [b], [a]) in [mode] at [i] of [layer] with coverage
     * [k]: over what is there, or in a knockout group over the group's initial pixels, mixed in
     * by the coverage, so a paint replaces the earlier paints of its group inside its shape.
     */
    private fun lay(layer: Layer, i: Int, r: Float, g: Float, b: Float, a: Float, k: Float, mode: KiteBlendMode) {
        val dst = layer.pixels
        val base = layer.knockoutBase
        if (base == null) {
            dst[i] = RasterBlend.over(dst[i], r * k, g * k, b * k, a * k, mode)
            return
        }
        val full = RasterBlend.over(base[i], r, g, b, a, mode)
        dst[i] = if (k >= 1f) full else mix(dst[i], full, k)
    }

    /** [from] towards [to] by [t], channel by channel, both premultiplied ARGB. */
    private fun mix(from: Int, to: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val a = from ushr shift and 0xFF
            val b = to ushr shift and 0xFF
            return (a + (b - a) * t + 0.5f).toInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** A group being drawn; [fromBackdrop] says that its layer started from the pixels under it. */
    private class GroupState(val alpha: Float, val blendMode: KiteBlendMode, val fromBackdrop: Boolean)
    private val groups = ArrayList<GroupState>()

    override fun endTransparencyGroup() {
        val group = groups.removeLastOrNull() ?: return
        val layer = popLayer() ?: return
        // The layer already holds the backdrop, so compositing it over the backdrop would count the
        // backdrop twice where it is not opaque. Mixing takes it out (ISO 32000-1, 11.4.8; #1035).
        if (group.fromBackdrop) mixIn(layer, null, group.alpha) else composite(layer, null, group.alpha, group.blendMode)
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
        // The content starts from the page under it, so each paint blends with the real backdrop in
        // its own mode, and the mask then mixes the result into the page (ISO 32000-1, 11.6.4.3; #764).
        val contentLayer = layerOver(box)
        copyBackdrop(contentLayer)
        layers.add(contentLayer)
        failSafe(layers.size - 1) { render() }
        val content = popLayer() ?: return
        // The renderer hands the same callback while the same mask applies, so a mask rendered under
        // the same clips serves every paint under it, and its group renders once (#912).
        val key = MaskKey(renderMask, kind, transfer, clips.toList(), layers.size)
        val mask = lastMask?.takeIf { it.first == key }?.second ?: run {
            val luminosity = kind.readsColor
            // A luminosity mask composites its group over opaque black (ISO 32000-1, 11.6.5.2).
            layers.add(layerOver(box, if (luminosity) BLACK else 0))
            failSafe(layers.size - 1) { renderMask(this) }
            val maskLayer = popLayer() ?: return
            val values = FloatArray(maskLayer.pixels.size)
            for (i in values.indices) {
                val p = maskLayer.pixels[i]
                val level = if (luminosity) kind.levelOf(p ushr 16 and 0xFF, p ushr 8 and 0xFF, p and 0xFF) else p ushr 24
                values[i] = (transfer?.get(level) ?: level) / 255f
            }
            Mask(values, maskLayer.left, maskLayer.top, maskLayer.w, maskLayer.h).also { lastMask = key to it }
        }
        mixIn(content, mask, 1f)
    }

    /**
     * Mixes [content], a layer that started from the pixels under it, into the current layer by
     * [alpha], [mask] and the clip: the page where they give 0, the content where they give 1. For
     * a paint in Normal this is the masked paint over the page; in another mode it keeps the blend (#764).
     */
    private fun mixIn(content: Layer, mask: Mask?, alpha: Float) {
        val c = clip
        val layer = target
        val dst = layer.pixels
        val box = intersect(paintBox(), intArrayOf(content.left, content.top, content.right, content.bottom))
        for (y in box[1] until box[3]) for (x in box[0] until box[2]) {
            val k = alpha * (mask?.at(x, y) ?: 1f) * (c?.at(x, y) ?: 1f)
            if (k <= 0f) continue
            val i = layer.index(x, y)
            dst[i] = mix(dst[i], content.pixels[content.index(x, y)], k)
        }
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
    private var lastMask: Pair<MaskKey, Mask>? = null

    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        val corners = listOf(region.left to region.bottom, region.right to region.bottom, region.left to region.top, region.right to region.top)
        val xs = corners.map { (x, y) -> ctm.transformX(x, y) }
        val ys = corners.map { (x, y) -> ctm.transformY(x, y) }
        val c = clip
        val left = max(floor(xs.min()).toInt(), c?.left ?: 0).coerceAtLeast(0)
        val top = max(floor(ys.min()).toInt(), c?.top ?: 0).coerceAtLeast(0)
        val right = min(ceil(xs.max()).toInt(), c?.right ?: width).coerceAtMost(width)
        val bottom = min(ceil(ys.max()).toInt(), c?.bottom ?: height).coerceAtMost(height)
        if (left >= right || top >= bottom) return true
        val w = right - left
        val h = bottom - top
        return step.run(object : KiteRasterScope {
            override val width: Int = w
            override val height: Int = h
            override val toPixels: KiteMatrix = KiteMatrix.translation(-left.toDouble(), -top.toDouble()).concat(ctm)

            override fun backdrop(): KiteRaster = crop(target, left, top, w, h)

            // The step's layers cover its own box, not the canvas (#842).
            override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster {
                val pixels = IntArray(w * h)
                if (initial != null) for (i in pixels.indices) pixels[i] = RasterBlend.premultiply(initial.pixels[i])
                layers.add(Layer(pixels, clips.size, left, top, w, h))
                failSafe(layers.size - 1) { content() }
                val layer = popLayer() ?: return KiteRaster(w, h)
                return crop(layer, left, top, w, h)
            }

            override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
                val pixels = IntArray(w * h) { RasterBlend.premultiply(raster.pixels[it]) }
                composite(Layer(pixels, clips.size, left, top, w, h), null, alpha.toFloat(), blendMode)
            }
        })
    }

    /**
     * Runs [block], a callback that paints into the layer at [base]. When it throws, the layers and
     * groups it opened and that layer itself are dropped with what they hold, and the exception goes
     * on: the canvas stays usable, as the other canvases' `finally` keeps them (#765).
     */
    private inline fun failSafe(base: Int, block: () -> Unit) {
        val groupBase = groups.size
        try {
            block()
        } catch (t: Throwable) {
            while (layers.size > base && layers.size >= 2) popLayer()
            while (groups.size > groupBase) groups.removeAt(groups.size - 1)
            throw t
        }
    }

    /** Takes the top layer off, with the clips pushed inside it, or answers null for the page itself. */
    private fun popLayer(): Layer? {
        if (layers.size < 2) return null
        val layer = layers.removeAt(layers.size - 1)
        while (clips.size > layer.clipBase) clips.removeAt(clips.size - 1)
        return layer
    }

    /** Draws the premultiplied pixels of [src], gated by [mask], onto the current layer through its clip, over [src]'s box only. */
    private fun composite(src: Layer, mask: Mask?, alpha: Float, mode: KiteBlendMode) {
        val c = clip
        val layer = target
        val box = intersect(paintBox(), intArrayOf(src.left, src.top, src.right, src.bottom))
        for (y in box[1] until box[3]) {
            for (x in box[0] until box[2]) {
                val p = src.pixels[src.index(x, y)]
                if (p == 0) continue
                val k = alpha * (mask?.at(x, y) ?: 1f) * (c?.at(x, y) ?: 1f)
                if (k <= 0f) continue
                lay(layer, layer.index(x, y), (p ushr 16 and 255) / 255f, (p ushr 8 and 255) / 255f, (p and 255) / 255f, (p ushr 24) / 255f, k, mode)
            }
        }
    }

    /** The pixels of [layer] in a box, as straight ARGB; transparent outside the layer's own box. */
    private fun crop(layer: Layer, left: Int, top: Int, w: Int, h: Int): KiteRaster {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) out[y * w + x] = RasterBlend.unpremultiply(layer.at(left + x, top + y))
        return KiteRaster(w, h, out)
    }

    /** Fills the edges added to the scan with [source], through the clip. */
    private fun paint(evenOdd: Boolean, source: Source, mode: KiteBlendMode) {
        val c = clip
        val layer = target
        val color = FloatArray(4)
        val box = paintBox()
        scan.fill(evenOdd, box[0], box[1], box[2], box[3]) { y, from, to, coverage ->
            for (x in from..to) {
                val k = coverage[x] * (c?.at(x, y) ?: 1f)
                if (k <= 0f) continue
                if (!source.at(x + 0.5, y + 0.5, color)) continue
                lay(layer, layer.index(x, y), color[0], color[1], color[2], color[3], k, mode)
            }
        }
    }

    /** What a paint lays down at a point: premultiplied red, green, blue and alpha, or nothing. */
    private interface Source {
        fun at(x: Double, y: Double, out: FloatArray): Boolean
    }

    private fun solid(color: RgbColor, alpha: Double): Source {
        val a = alpha.coerceIn(0.0, 1.0).toFloat()
        val r = color.r.coerceIn(0.0, 1.0).toFloat() * a
        val g = color.g.coerceIn(0.0, 1.0).toFloat() * a
        val b = color.b.coerceIn(0.0, 1.0).toFloat() * a
        return object : Source {
            override fun at(x: Double, y: Double, out: FloatArray): Boolean {
                out[0] = r; out[1] = g; out[2] = b; out[3] = a
                return true
            }
        }
    }

    /** An axial or radial gradient under [ctm] (ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4), or null for another kind. */
    private fun gradient(shading: KiteShading, ctm: KiteMatrix, alpha: Double): Source? {
        val inverse = ctm.invert() ?: return null
        val stops = shading.sampleStops(GRADIENT_STEPS) ?: return null
        val a = alpha.coerceIn(0.0, 1.0).toFloat()
        val table = Array(stops.colors.size) { i ->
            val col = stops.colors[i]
            floatArrayOf(col.r.toFloat() * a, col.g.toFloat() * a, col.b.toFloat() * a, a)
        }
        fun put(t: Double, out: FloatArray) {
            val e = table[(t.coerceIn(0.0, 1.0) * (table.size - 1) + 0.5).toInt()]
            out[0] = e[0]; out[1] = e[1]; out[2] = e[2]; out[3] = e[3]
        }
        return when (shading) {
            is KiteShading.Axial -> {
                val (ax, ay, bx, by) = shading.coords.let { listOf(it[0], it[1], it[2], it[3]) }
                val dx = bx - ax
                val dy = by - ay
                val len2 = dx * dx + dy * dy
                object : Source {
                    override fun at(x: Double, y: Double, out: FloatArray): Boolean {
                        val u = inverse.transformX(x, y)
                        val v = inverse.transformY(x, y)
                        val t = if (len2 == 0.0) 0.0 else ((u - ax) * dx + (v - ay) * dy) / len2
                        if (t < 0.0 && !shading.extendStart || t > 1.0 && !shading.extendEnd) return false
                        put(t, out)
                        return true
                    }
                }
            }
            is KiteShading.Radial -> {
                val c = shading.coords
                object : Source {
                    override fun at(x: Double, y: Double, out: FloatArray): Boolean {
                        val t = radialT(c, inverse.transformX(x, y), inverse.transformY(x, y), shading.extendStart, shading.extendEnd)
                            ?: return false
                        put(t, out)
                        return true
                    }
                }
            }
            else -> null
        }
    }

    /** The image's pixels mapped by [inverse] from device space to its unit square, row 0 at the top. */
    private class ImageSource(
        private val pixels: IntArray, private val w: Int, private val h: Int,
        private val inverse: KiteMatrix, private val smooth: Boolean, private val alpha: Float,
    ) : Source {
        override fun at(x: Double, y: Double, out: FloatArray): Boolean {
            val u = inverse.transformX(x, y) * w
            val v = (1 - inverse.transformY(x, y)) * h
            val p = if (smooth) bilinear(u - 0.5, v - 0.5) else pixels[v.toInt().coerceIn(0, h - 1) * w + u.toInt().coerceIn(0, w - 1)]
            val k = alpha / 255f
            out[0] = (p ushr 16 and 255) * k
            out[1] = (p ushr 8 and 255) * k
            out[2] = (p and 255) * k
            out[3] = (p ushr 24) * k
            return true
        }

        private fun bilinear(u: Double, v: Double): Int {
            val x0 = floor(u).toInt()
            val y0 = floor(v).toInt()
            val fx = (u - x0).toFloat()
            val fy = (v - y0).toFloat()
            val a = px(x0, y0); val b = px(x0 + 1, y0); val c = px(x0, y0 + 1); val d = px(x0 + 1, y0 + 1)
            var out = 0
            for (shift in intArrayOf(24, 16, 8, 0)) {
                val top = (a ushr shift and 255) * (1 - fx) + (b ushr shift and 255) * fx
                val bottom = (c ushr shift and 255) * (1 - fx) + (d ushr shift and 255) * fx
                out = out or (((top * (1 - fy) + bottom * fy) + 0.5f).toInt().coerceIn(0, 255) shl shift)
            }
            return out
        }

        private fun px(x: Int, y: Int): Int = pixels[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
    }

    private fun everything(): KitePath = KitePath.Builder().apply { rectangle(0.0, 0.0, width.toDouble(), height.toDouble()) }.build()

    private fun transform(path: KitePath, m: KiteMatrix): KitePath {
        val b = KitePath.Builder()
        for (s in path.segments) when (s) {
            is KitePath.Segment.MoveTo -> b.moveTo(m.transformX(s.x, s.y), m.transformY(s.x, s.y))
            is KitePath.Segment.LineTo -> b.lineTo(m.transformX(s.x, s.y), m.transformY(s.x, s.y))
            is KitePath.Segment.QuadTo -> b.quadTo(m.transformX(s.x1, s.y1), m.transformY(s.x1, s.y1), m.transformX(s.x2, s.y2), m.transformY(s.x2, s.y2))
            is KitePath.Segment.CurveTo -> b.curveTo(
                m.transformX(s.x1, s.y1), m.transformY(s.x1, s.y1), m.transformX(s.x2, s.y2), m.transformY(s.x2, s.y2),
                m.transformX(s.x3, s.y3), m.transformY(s.x3, s.y3),
            )
            KitePath.Segment.Close -> b.close()
        }
        return b.build()
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()

        /** The longest side of a canvas, 65,536 pixels, about the most that a browser canvas allows. */
        const val MAX_SIDE = 1 shl 16

        /**
         * The largest factor by which the matrix stretches a length: the largest singular value
         * of its linear part, in the closed form for a 2 by 2 matrix, which cannot overflow.
         */
        fun KiteMatrix.largestStretch(): Double = (hypot(a + d, c - b) + hypot(a - d, c + b)) / 2

        /** Colours a gradient is sampled at, enough that a step is under one level of a byte. */
        const val GRADIENT_STEPS = 1024

        /**
         * The t of the circle that holds ([x], [y]) in the radial shading of [c] (x0, y0, r0,
         * x1, y1, r1): the largest t whose radius is not negative, between 0 and 1 or past an
         * end that extends. Null where no such circle paints.
         */
        fun radialT(c: DoubleArray, x: Double, y: Double, extendStart: Boolean, extendEnd: Boolean): Double? {
            val cdx = c[3] - c[0]
            val cdy = c[4] - c[1]
            val dr = c[5] - c[2]
            val px = x - c[0]
            val py = y - c[1]
            // |p - (c0 + t·cd)| = r0 + t·dr, solved for t.
            val a = cdx * cdx + cdy * cdy - dr * dr
            val b = px * cdx + py * cdy + c[2] * dr
            val cc = px * px + py * py - c[2] * c[2]
            fun ok(t: Double): Boolean = c[2] + t * dr >= 0 && (t in 0.0..1.0 || (t < 0 && extendStart) || (t > 1 && extendEnd))
            if (abs(a) < 1e-12) {
                if (b == 0.0) return null
                val t = cc / (2 * b)
                return if (ok(t)) t else null
            }
            val disc = b * b - a * cc
            if (disc < 0) return null
            val root = sqrt(disc)
            val t1 = (b + root) / a
            val t2 = (b - root) / a
            val hi = max(t1, t2)
            val lo = min(t1, t2)
            return if (ok(hi)) hi else if (ok(lo)) lo else null
        }
    }
}
