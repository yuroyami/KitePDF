package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A drawing kept as a tree of what was drawn, for a canvas that writes a file. Such a canvas looks at
 * a page before it writes it, to leave out what never shows, to name a font or an image once, and to
 * find the few paints that its format cannot say, which [paintBox] turns into pixels.
 *
 * ```kotlin
 * val list = KiteDisplayList(KiteRectangle(0.0, 0.0, page.displayWidth, page.displayHeight))
 * page.renderTo(list, page.displayToDeviceBase())
 * for (item in list.items) write(item)
 * ```
 *
 * Clips, groups and soft masks hold what was drawn inside them, so they are nested as the elements of
 * a file are. A paint with a number that is none, or under a matrix that flattens it, is left out,
 * as every canvas draws nothing for it.
 *
 * A [rasterStep] works on pixels: the filters of SVG and some transparency groups of PDF. It runs
 * while the drawing is recorded, and its result is in the list as an [Item.Image]. No writer has to
 * know about filters because of that.
 *
 * @param bounds the box that can show, such as the page, in the space that the matrix of a draw call
 *   maps to. Null when there is no limit.
 * @param pixelsPerUnit how fine the result of a [rasterStep] is.
 * @param hostOutlines the outlines of text in a host font, as [KiteCanvas.hostGlyphOutline] has them.
 */
@KiteRawApi
public class KiteDisplayList(
    private val bounds: KiteRectangle? = null,
    private val pixelsPerUnit: Double = 2.0,
    private val hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null,
) : KiteCanvas {

    /** One thing that was drawn. */
    @KiteRawApi
    public sealed class Item {
        /**
         * What it can touch, cut to the clips around it, in the space of the list. [KiteRectangle.bottom]
         * is the smaller y, whichever way y runs. Null when nothing of it can show.
         */
        public abstract val box: KiteRectangle?

        /** Draws it again, with [over] over every matrix. */
        public abstract fun drawOn(canvas: KiteCanvas, over: KiteMatrix)

        /** [KiteCanvas.fillPath]. */
        @KiteRawApi
        public class Fill internal constructor(
            public val path: KitePath, public val ctm: KiteMatrix, public val color: RgbColor, public val evenOdd: Boolean,
            public val alpha: Double, public val blendMode: KiteBlendMode, cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) { boxOf(path, ctm).cutTo(cut) }
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = canvas.fillPath(path, over.concat(ctm), color, evenOdd, alpha, blendMode)
        }

        /** [KiteCanvas.strokePath]. */
        @KiteRawApi
        public class Stroke internal constructor(
            public val path: KitePath, public val ctm: KiteMatrix, public val color: RgbColor, public val lineWidth: Double,
            public val alpha: Double, public val blendMode: KiteBlendMode, public val dashArray: List<Double>?, public val dashPhase: Double,
            public val lineCap: Int, public val lineJoin: Int, public val miterLimit: Double, cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) {
                val scale = sqrt(abs(ctm.a * ctm.d - ctm.b * ctm.c))
                // The dashes are left out, because the whole line holds them.
                val outline = if (lineWidth > 0.0) path.strokeOutline(pdfStrokeStyle(lineWidth, lineCap, lineJoin, miterLimit), 0.5 / scale) else path
                // A line of no width still draws the thinnest line that the device has.
                boxOf(outline, ctm)?.let { KiteRectangle(it.left - 0.5, it.bottom - 0.5, it.right + 0.5, it.top + 0.5) }.cutTo(cut)
            }
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit =
                canvas.strokePath(path, over.concat(ctm), color, lineWidth, alpha, blendMode, dashArray, dashPhase, lineCap, lineJoin, miterLimit)
        }

        /** [KiteCanvas.fillShading]. */
        @KiteRawApi
        public class Shade internal constructor(
            public val shading: KiteShading, public val ctm: KiteMatrix, public val clipPath: KitePath?,
            public val alpha: Double, public val blendMode: KiteBlendMode, cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) {
                val limit = shading.bbox?.let { boxOf(it, ctm) ?: NOTHING }.let { if (it == null) cut else it.cutTo(cut) ?: NOTHING }
                if (clipPath == null) limit?.takeIf { it !== NOTHING } else boxOf(clipPath, ctm).cutTo(limit)
            }
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = canvas.fillShading(shading, over.concat(ctm), clipPath, alpha, blendMode)
        }

        /** [KiteCanvas.drawGlyphs]. */
        @KiteRawApi
        public class Glyphs internal constructor(
            public val glyphs: List<TextGlyph>, public val fontSize: Double, public val unitsPerEm: Int, public val hasOutlines: Boolean,
            public val fontSpec: FontSpec, public val textToDevice: KiteMatrix, public val color: RgbColor,
            public val alpha: Double, public val blendMode: KiteBlendMode, cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) {
                val scale = fontSize / unitsPerEm
                var pen = 0.0
                var all: KiteRectangle? = null
                for (g in glyphs) {
                    val advance = g.advanceWidth * fontSize / 1000.0
                    val own = if (hasOutlines) {
                        g.outline?.let { boxOf(it, textToDevice.concat(KiteMatrix(scale, 0.0, 0.0, scale, pen + g.xOffset * scale, g.yOffset * scale))) }
                    } else {
                        // The shapes of a host font are its own, so this is the room that a line leaves a glyph.
                        boxOf(KiteRectangle(pen - fontSize * 0.3, -fontSize * 0.4, pen + advance + fontSize * 0.3, fontSize * 1.1), textToDevice)
                    }
                    if (own != null) all = all?.union(own) ?: own
                    pen += advance + g.advanceAdjust
                }
                all.cutTo(cut)
            }
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit =
                canvas.drawGlyphs(glyphs, fontSize, unitsPerEm, hasOutlines, fontSpec, over.concat(textToDevice), color, alpha, blendMode)
        }

        /** [KiteCanvas.drawImage], and the result of a [KiteCanvas.rasterStep]. */
        @KiteRawApi
        public class Image internal constructor(
            public val image: KiteImageData, public val ctm: KiteMatrix, public val alpha: Double, public val blendMode: KiteBlendMode, cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) { boxOf(UNIT, ctm).cutTo(cut) }
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = canvas.drawImage(image, over.concat(ctm), alpha, blendMode)
        }

        /** An item with others inside. */
        @KiteRawApi
        public sealed class Container : Item() {
            internal val content: ArrayList<Item> = ArrayList()

            /** What was drawn inside, in order. */
            public val items: List<Item> get() = content

            override val box: KiteRectangle? get() = content.fold(null as KiteRectangle?) { all, item -> item.box?.let { all?.union(it) ?: it } ?: all }

            /** Opens it on [canvas], runs [inside], and closes it. */
            internal abstract fun around(canvas: KiteCanvas, over: KiteMatrix, inside: () -> Unit)

            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = around(canvas, over) { for (item in content) item.drawOn(canvas, over) }
        }

        /** What was drawn between [KiteCanvas.pushClip] and [KiteCanvas.popClip]. */
        @KiteRawApi
        public class Clip internal constructor(public val path: KitePath, public val ctm: KiteMatrix, public val evenOdd: Boolean) : Container() {
            override fun around(canvas: KiteCanvas, over: KiteMatrix, inside: () -> Unit) {
                canvas.pushClip(path, over.concat(ctm), evenOdd)
                try { inside() } finally { canvas.popClip() }
            }
        }

        /** What was drawn between [KiteCanvas.beginTransparencyGroup] and [KiteCanvas.endTransparencyGroup]. */
        @KiteRawApi
        public class Group internal constructor(
            public val bbox: KiteRectangle, public val ctm: KiteMatrix, public val isolated: Boolean, public val knockout: Boolean,
            public val alpha: Double, public val blendMode: KiteBlendMode,
        ) : Container() {
            override fun around(canvas: KiteCanvas, over: KiteMatrix, inside: () -> Unit) {
                canvas.beginTransparencyGroup(bbox, over.concat(ctm), isolated, knockout, alpha, blendMode)
                try { inside() } finally { canvas.endTransparencyGroup() }
            }
        }

        /** What was drawn under a soft mask: the content of [KiteCanvas.applySoftMask]. */
        @KiteRawApi
        public class Masked internal constructor(public val mask: Mask) : Container() {
            override fun around(canvas: KiteCanvas, over: KiteMatrix, inside: () -> Unit): Unit =
                canvas.applySoftMask(mask.kind, mask.bbox, over.concat(mask.ctm), mask.transfer, render = inside) { target ->
                    for (item in mask.items) item.drawOn(target, over)
                }
        }
    }

    /**
     * A soft mask. A page draws many things under one mask, and each [Item.Masked] of them has the
     * same object here, so a writer can write the mask once.
     */
    @KiteRawApi
    public class Mask internal constructor(
        public val kind: SoftMask.Kind, public val bbox: KiteRectangle, public val ctm: KiteMatrix, public val transfer: KiteMaskTransfer?,
        /** What the mask draws. A [SoftMask.Kind.readsColor] mask has black under it. */
        public val items: List<Item>,
    )

    private class Level(val content: ArrayList<Item>, val clip: KiteRectangle?, val opened: Item.Container?)

    /** Where the paints of a [rasterStep] go while it renders. */
    private class Forward(val canvas: KiteCanvas, val over: KiteMatrix)

    private val root = ArrayList<Item>()
    private val levels = arrayListOf(Level(root, bounds?.normalized(), null))
    private var forward: Forward? = null
    private var lastMask: Pair<Any, Mask>? = null

    /** What was drawn, in order. */
    public val items: List<Item> get() = root

    /** Draws everything again on [canvas], with [over] over every matrix. */
    public fun drawOn(canvas: KiteCanvas, over: KiteMatrix = KiteMatrix.IDENTITY) {
        for (item in root) item.drawOn(canvas, over)
    }

    /**
     * Draws what comes before [last], and [last] itself when [inclusive], inside the clips, groups and
     * masks around it: what lies under a paint that a format cannot blend. False when [last] is not in
     * this list.
     */
    public fun drawUpTo(last: Item, inclusive: Boolean, canvas: KiteCanvas, over: KiteMatrix = KiteMatrix.IDENTITY): Boolean {
        fun draw(items: List<Item>): Boolean {
            for (item in items) {
                if (item === last) {
                    if (inclusive) item.drawOn(canvas, over)
                    return true
                }
                if (item is Item.Container) {
                    var found = false
                    item.around(canvas, over) { found = draw(item.content) }
                    if (found) return true
                } else {
                    item.drawOn(canvas, over)
                }
            }
            return false
        }
        return draw(root)
    }

    private fun add(item: Item) { levels.last().content.add(item) }

    private fun open(item: Item.Container, clip: KiteRectangle?) {
        add(item)
        levels.add(Level(item.content, clip, item))
    }

    private val cut: KiteRectangle? get() = levels.last().clip

    /* The canvas. */

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}

    override fun endPage() { while (levels.size > 1) levels.removeAt(levels.size - 1) }

    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        forward?.let { return it.canvas.fillPath(path, it.over.concat(ctm), color, evenOdd, alpha, blendMode) }
        if (path.isEmpty() || !ctm.spans() || !path.isFinite()) return
        add(Item.Fill(path, ctm, color, evenOdd, alpha, blendMode, cut))
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        forward?.let { return it.canvas.strokePath(path, it.over.concat(ctm), color, lineWidth, alpha, blendMode, dashArray, dashPhase, lineCap, lineJoin, miterLimit) }
        if (path.isEmpty() || !ctm.spans() || !path.isFinite() || !lineWidth.isFinite()) return
        add(Item.Stroke(path, ctm, color, lineWidth, alpha, blendMode, dashArray, dashPhase, lineCap, lineJoin, miterLimit, cut))
    }

    override fun fillShading(shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?, alpha: Double, blendMode: KiteBlendMode) {
        forward?.let { return it.canvas.fillShading(shading, it.over.concat(ctm), clipPath, alpha, blendMode) }
        if (!ctm.spans() || shading is KiteShading.Unsupported || clipPath?.isFinite() == false) return
        add(Item.Shade(shading, ctm, clipPath, alpha, blendMode, cut))
    }

    override fun drawGlyphs(
        glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean, fontSpec: FontSpec,
        textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
    ) {
        forward?.let { return it.canvas.drawGlyphs(glyphs, fontSize, unitsPerEm, hasOutlines, fontSpec, it.over.concat(textToDevice), color, alpha, blendMode) }
        if (glyphs.isEmpty() || !textToDevice.spans() || fontSize == 0.0 || !fontSize.isFinite()) return
        add(Item.Glyphs(glyphs, fontSize, unitsPerEm, hasOutlines, fontSpec, textToDevice, color, alpha, blendMode, cut))
    }

    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? = hostOutlines?.invoke(text, fontSpec)

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        forward?.let { return it.canvas.pushClip(path, it.over.concat(ctm), evenOdd) }
        open(Item.Clip(path, ctm, evenOdd), (if (path.isFinite()) boxOf(path, ctm) else null).cutTo(cut) ?: NOTHING)
    }

    override fun popClip() {
        forward?.let { return it.canvas.popClip() }
        // A pop without its push, such as one inside a group for a clip outside, closes nothing.
        if (levels.last().opened is Item.Clip) levels.removeAt(levels.size - 1)
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double): Unit = drawImage(image, ctm, alpha, KiteBlendMode.Normal)

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        forward?.let { return it.canvas.drawImage(image, it.over.concat(ctm), alpha, blendMode) }
        if (ctm.spans()) add(Item.Image(image, ctm, alpha, blendMode, cut))
    }

    override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        forward?.let { return it.canvas.beginTransparencyGroup(bbox, it.over.concat(ctm), isolated, knockout, alpha, blendMode) }
        open(Item.Group(bbox, ctm, isolated, knockout, alpha, blendMode), boxOf(bbox, ctm).cutTo(cut) ?: NOTHING)
    }

    override fun endTransparencyGroup() {
        forward?.let { return it.canvas.endTransparencyGroup() }
        // The clips that the group left open end with it.
        val group = levels.indexOfLast { it.opened is Item.Group }
        if (group > levels.indexOfLast { it.opened is Item.Masked }) while (levels.size > group) levels.removeAt(levels.size - 1)
    }

    override fun applySoftMask(kind: SoftMask.Kind, maskBBox: KiteRectangle, maskCtm: KiteMatrix, render: () -> Unit, renderMask: (KiteCanvas) -> Unit): Unit =
        applySoftMask(kind, maskBBox, maskCtm, null, render, renderMask)

    override fun applySoftMask(
        kind: SoftMask.Kind, maskBBox: KiteRectangle, maskCtm: KiteMatrix, transfer: KiteMaskTransfer?,
        render: () -> Unit, renderMask: (KiteCanvas) -> Unit,
    ) {
        forward?.let { f ->
            return f.canvas.applySoftMask(kind, maskBBox, f.over.concat(maskCtm), transfer, render) { target ->
                // The mask draws on the canvas it is given, in the space of this one.
                val list = KiteDisplayList(null, pixelsPerUnit, hostOutlines)
                renderMask(list)
                list.drawOn(target, f.over)
            }
        }
        // The renderer hands the same callback for every paint under one mask (#912).
        val mask = lastMask?.takeIf { (key, m) -> key === renderMask && m.kind == kind && m.transfer === transfer }?.second ?: run {
            val list = KiteDisplayList(null, pixelsPerUnit, hostOutlines)
            renderMask(list)
            Mask(kind, maskBBox, maskCtm, transfer, list.items).also { lastMask = renderMask to it }
        }
        val depth = levels.size
        open(Item.Masked(mask), cut)
        try { render() } finally { while (levels.size > depth) levels.removeAt(levels.size - 1) }
    }

    override fun clipDeviceBounds(): KiteRectangle? {
        val f = forward ?: return cut
        return f.canvas.clipDeviceBounds()?.let { b -> f.over.invert()?.let { boxOf(b, it) } }
    }

    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        forward?.let { return it.canvas.rasterStep(region, it.over.concat(ctm), step) }
        val box = boxOf(region, ctm).cutTo(cut) ?: return true
        val grid = PixelGrid.of(box, pixelsPerUnit, MAX_STEP_PIXELS) ?: return true
        val pixels = grid.canvas(hostOutlines)
        val full = grid.toPixels.concat(ctm)
        return pixels.rasterStep(region, full) { scope ->
            // Where the box of the scope is on the canvas of pixels.
            val x = full.e - scope.toPixels.e
            val y = full.f - scope.toPixels.f
            step.run(object : KiteRasterScope {
                override val width: Int get() = scope.width
                override val height: Int get() = scope.height
                override val toPixels: KiteMatrix get() = scope.toPixels

                override fun backdrop(): KiteRaster? {
                    val under = grid.canvas(hostOutlines)
                    var seen: KiteRaster? = null
                    drawOpen(under, grid.toPixels, 0) { under.rasterStep(region, full) { s -> seen = s.backdrop(); true } }
                    return seen
                }

                override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster = scope.render(initial) {
                    val before = forward
                    forward = Forward(pixels, grid.toPixels)
                    try { content() } finally { forward = before }
                }

                override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
                    add(Item.Image(raster.toImageData(), grid.imageMatrix(x, y, raster.width, raster.height), alpha, blendMode, cut))
                }
            })
        }
    }

    /** Draws what is there so far from level [depth] on, and runs [inside] with everything that is open now still open. */
    private fun drawOpen(canvas: KiteCanvas, over: KiteMatrix, depth: Int, inside: () -> Unit) {
        val content = levels[depth].content
        val next = levels.getOrNull(depth + 1)?.opened
        for (item in content) if (item !== next) item.drawOn(canvas, over)
        if (next == null) inside() else next.around(canvas, over) { drawOpen(canvas, over, depth + 1, inside) }
    }
}

private const val MAX_STEP_PIXELS = 16_000_000

private val UNIT = KiteRectangle(0.0, 0.0, 1.0, 1.0)

/** A clip that shows nothing. */
private val NOTHING = KiteRectangle(0.0, 0.0, 0.0, 0.0)

/** Whether the matrix is made of numbers and does not flatten what it maps. */
private fun KiteMatrix.spans(): Boolean {
    val area = a * d - b * c
    return area.isFinite() && area != 0.0 && (e + f).isFinite()
}

private fun KitePath.isFinite(): Boolean = segments.all { s ->
    when (s) {
        is KitePath.Segment.MoveTo -> (s.x + s.y).isFinite()
        is KitePath.Segment.LineTo -> (s.x + s.y).isFinite()
        is KitePath.Segment.QuadTo -> (s.x1 + s.y1 + s.x2 + s.y2).isFinite()
        is KitePath.Segment.CurveTo -> (s.x1 + s.y1 + s.x2 + s.y2 + s.x3 + s.y3).isFinite()
        KitePath.Segment.Close -> true
    }
}

private fun boxOf(path: KitePath, m: KiteMatrix): KiteRectangle? = path.bounds(m)?.let { KiteRectangle(it.minX, it.minY, it.maxX, it.maxY) }

private fun boxOf(r: KiteRectangle, m: KiteMatrix): KiteRectangle? {
    val xs = doubleArrayOf(m.transformX(r.left, r.bottom), m.transformX(r.right, r.bottom), m.transformX(r.left, r.top), m.transformX(r.right, r.top))
    val ys = doubleArrayOf(m.transformY(r.left, r.bottom), m.transformY(r.right, r.bottom), m.transformY(r.left, r.top), m.transformY(r.right, r.top))
    if (!(xs.sum() + ys.sum()).isFinite()) return null
    return KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
}

/** The part of the box inside [clip], where null is no clip. Null when nothing is left. */
private fun KiteRectangle?.cutTo(clip: KiteRectangle?): KiteRectangle? {
    if (this == null) return null
    val b = if (clip == null) this else KiteRectangle(maxOf(left, clip.left), maxOf(bottom, clip.bottom), minOf(right, clip.right), minOf(top, clip.top))
    return b.takeIf { it.right > it.left && it.top > it.bottom }
}
