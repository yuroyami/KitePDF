package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.kiteWarn
import kotlin.math.abs
import kotlin.math.roundToInt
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
 * as every canvas draws nothing for it, and so is one that is off the page or outside its clip.
 *
 * The tree is flatter than the drawing, with the same picture. Many PDF files clip to the page before
 * each paint, and a reader of files stops at some depth, so a writer that repeated every clip would
 * write a large file that may not show. Here a clip or a group that changes nothing is not there, an
 * upright rectangle is one [Item.Clip] with those around it, and what follows under the same clip goes
 * into the same [Item.Clip]. A paint is in 28 of them at most, and past that a clip is its box.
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
public class KiteDisplayList private constructor(
    private val bounds: KiteRectangle?,
    private val pixelsPerUnit: Double,
    private val hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)?,
    /** Whether black lies under the drawing, as it does under a mask that reads colour. */
    private val onBlack: Boolean,
) : KiteCanvas {

    public constructor(
        bounds: KiteRectangle? = null,
        pixelsPerUnit: Double = 2.0,
        hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null,
    ) : this(bounds, pixelsPerUnit, hostOutlines, onBlack = false)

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

        /** A box around all it can touch without the clips around it. It can be larger than that. Null for nothing. */
        internal abstract val reach: KiteRectangle?

        /** [reach] and what a canvas of pixels can paint around it. */
        internal open val inked: KiteRectangle? get() = reach

        /** Whether a mode other than Normal reads what lies under it. */
        internal abstract val blends: Boolean

        /** Whether nothing of it shows outside [region] in the part that [cut] leaves. */
        internal open fun isInside(region: KiteRectangle, cut: KiteRectangle?): Boolean = inked?.overlap(cut)?.isIn(region) != false

        /** [KiteCanvas.fillPath]. */
        @KiteRawApi
        public class Fill internal constructor(
            public val path: KitePath, public val ctm: KiteMatrix, public val color: RgbColor, public val evenOdd: Boolean,
            public val alpha: Double, public val blendMode: KiteBlendMode, internal val cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? get() = reach.cutTo(cut)
            override val reach: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) { boxOf(path, ctm) }
            override val blends: Boolean get() = blendMode != KiteBlendMode.Normal
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = canvas.fillPath(path, over.concat(ctm), color, evenOdd, alpha, blendMode)
        }

        /** [KiteCanvas.strokePath]. */
        @KiteRawApi
        public class Stroke internal constructor(
            public val path: KitePath, public val ctm: KiteMatrix, public val color: RgbColor, public val lineWidth: Double,
            public val alpha: Double, public val blendMode: KiteBlendMode, public val dashArray: List<Double>?, public val dashPhase: Double,
            public val lineCap: Int, public val lineJoin: Int, public val miterLimit: Double, internal val cut: KiteRectangle?,
        ) : Item() {
            /** Around the outline of the line. */
            private val exact: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) {
                val scale = sqrt(abs(ctm.a * ctm.d - ctm.b * ctm.c))
                // The dashes are left out, because the whole line holds them.
                val outline = if (lineWidth > 0.0) path.strokeOutline(pdfStrokeStyle(lineWidth, lineCap, lineJoin, miterLimit), 0.5 / scale) else path
                // A line of no width still draws the thinnest line that the device has.
                boxOf(outline, ctm)?.grown(0.5)
            }
            override val box: KiteRectangle? get() = exact.cutTo(cut)

            // The outline of each line of a map takes too long to know that it is on the page. A square cap reaches
            // the diagonal of half the width, and a miter as far as its limit lets it.
            override val reach: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) {
                val widest = sqrt(ctm.a * ctm.a + ctm.b * ctm.b + ctm.c * ctm.c + ctm.d * ctm.d)
                val far = if (lineJoin == 0 && path.segments.size > 2) maxOf(miterLimit, 1.5) else 1.5
                boxOf(path, ctm)?.grown(0.5 + maxOf(lineWidth, 0.0) / 2 * widest * far)
            }
            override val blends: Boolean get() = blendMode != KiteBlendMode.Normal
            override fun isInside(region: KiteRectangle, cut: KiteRectangle?): Boolean = super.isInside(region, cut) || exact?.overlap(cut)?.isIn(region) != false
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit =
                canvas.strokePath(path, over.concat(ctm), color, lineWidth, alpha, blendMode, dashArray, dashPhase, lineCap, lineJoin, miterLimit)
        }

        /** [KiteCanvas.fillShading]. One without a [clipPath] can have a [box] without an end, in a list without bounds. */
        @KiteRawApi
        public class Shade internal constructor(
            public val shading: KiteShading, public val ctm: KiteMatrix, public val clipPath: KitePath?,
            public val alpha: Double, public val blendMode: KiteBlendMode, internal val cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? get() = reach.cutTo(cut)
            override val reach: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) {
                val area = if (clipPath == null) EVERYWHERE else boxOf(clipPath, ctm)
                shading.bbox?.let { area.cutTo(boxOf(it, ctm) ?: NOTHING) ?: NOTHING } ?: area
            }
            override val blends: Boolean get() = blendMode != KiteBlendMode.Normal
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = canvas.fillShading(shading, over.concat(ctm), clipPath, alpha, blendMode)
        }

        /** [KiteCanvas.drawGlyphs]. A run of spaces is here too, with the room of its text as its [box]. */
        @KiteRawApi
        public class Glyphs internal constructor(
            public val glyphs: List<TextGlyph>, public val fontSize: Double, public val unitsPerEm: Int, public val hasOutlines: Boolean,
            public val fontSpec: FontSpec, public val textToDevice: KiteMatrix, public val color: RgbColor,
            public val alpha: Double, public val blendMode: KiteBlendMode, internal val cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? get() = reach.cutTo(cut)
            override val reach: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) {
                val scale = fontSize / unitsPerEm
                var pen = 0.0
                var shapes: KiteRectangle? = null
                var room: KiteRectangle? = null
                for (g in glyphs) {
                    val advance = g.advanceWidth * fontSize / 1000.0
                    if (hasOutlines) {
                        g.outline?.let { boxOf(it, textToDevice.concat(KiteMatrix(scale, 0.0, 0.0, scale, pen + g.xOffset * scale, g.yOffset * scale))) }
                            ?.let { shapes = shapes?.union(it) ?: it }
                    }
                    // The shapes of a host font are its own, so this is the room that a line leaves a glyph.
                    if (shapes == null) {
                        boxOf(KiteRectangle(pen - fontSize * 0.3, -fontSize * 0.4, pen + advance + fontSize * 0.3, fontSize * 1.1), textToDevice)
                            ?.let { room = room?.union(it) ?: it }
                    }
                    pen += advance + g.advanceAdjust
                }
                shapes ?: room
            }
            override val blends: Boolean get() = blendMode != KiteBlendMode.Normal
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit =
                canvas.drawGlyphs(glyphs, fontSize, unitsPerEm, hasOutlines, fontSpec, over.concat(textToDevice), color, alpha, blendMode)
        }

        /** [KiteCanvas.drawImage], and the result of a [KiteCanvas.rasterStep]. */
        @KiteRawApi
        public class Image internal constructor(
            public val image: KiteImageData, public val ctm: KiteMatrix, public val alpha: Double, public val blendMode: KiteBlendMode,
            /** True for the result of a [KiteCanvas.rasterStep], whose pixels the list made, and false for an image of the document. */
            public val isPainted: Boolean, internal val cut: KiteRectangle?,
        ) : Item() {
            override val box: KiteRectangle? get() = reach.cutTo(cut)
            override val reach: KiteRectangle? by lazy(LazyThreadSafetyMode.NONE) { boxOf(UNIT, ctm) }
            /** The edges of an upright image move out to whole pixels, so a clip to the image itself does cut it. */
            override val inked: KiteRectangle? get() = if (ctm.b == 0.0 && ctm.c == 0.0 || ctm.a == 0.0 && ctm.d == 0.0) reach?.grown(1.0) else reach
            override val blends: Boolean get() = blendMode != KiteBlendMode.Normal
            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = canvas.drawImage(image, over.concat(ctm), alpha, blendMode)
        }

        /** An item with others inside. */
        @KiteRawApi
        public sealed class Container : Item() {
            internal val content: ArrayList<Item> = ArrayList()

            /** What was drawn inside, in order. */
            public val items: List<Item> get() = content

            override val box: KiteRectangle? get() = content.fold(null as KiteRectangle?) { all, item -> item.box?.let { all?.union(it) ?: it } ?: all }

            /** Where its content can show, or null when it does not cut it. */
            internal open val limit: KiteRectangle? get() = null

            override val reach: KiteRectangle? get() = content.fold(null as KiteRectangle?) { all, item -> item.reach?.let { all?.union(it) ?: it } ?: all }?.overlap(limit)

            override val inked: KiteRectangle? get() = content.fold(null as KiteRectangle?) { all, item -> item.inked?.let { all?.union(it) ?: it } ?: all }?.overlap(limit)

            override val blends: Boolean get() = content.any { it.blends }

            /** Opens it on [canvas], runs [inside], and closes it. */
            internal abstract fun around(canvas: KiteCanvas, over: KiteMatrix, inside: () -> Unit)

            override fun drawOn(canvas: KiteCanvas, over: KiteMatrix): Unit = around(canvas, over) { for (item in content) item.drawOn(canvas, over) }
        }

        /** What was drawn between [KiteCanvas.pushClip] and [KiteCanvas.popClip]. */
        @KiteRawApi
        public class Clip internal constructor(
            public val path: KitePath, public val ctm: KiteMatrix, public val evenOdd: Boolean,
            /** The clip when it is an upright rectangle, in the space of the list. Null for every other shape. */
            public val rectangle: KiteRectangle? = null,
        ) : Container() {
            internal constructor(rectangle: KiteRectangle) : this(rectangle.toPath(), KiteMatrix.IDENTITY, evenOdd = false, rectangle)

            override val limit: KiteRectangle by lazy(LazyThreadSafetyMode.NONE) { rectangle ?: boxOf(path, ctm) ?: NOTHING }

            override fun around(canvas: KiteCanvas, over: KiteMatrix, inside: () -> Unit) {
                canvas.pushClip(path, over.concat(ctm), evenOdd)
                try { inside() } finally { canvas.popClip() }
            }

            internal fun isSame(other: Clip): Boolean = evenOdd == other.evenOdd && ctm == other.ctm && (path === other.path || path == other.path)
        }

        /** What was drawn between [KiteCanvas.beginTransparencyGroup] and [KiteCanvas.endTransparencyGroup]. */
        @KiteRawApi
        public class Group internal constructor(
            public val bbox: KiteRectangle, public val ctm: KiteMatrix, public val isolated: Boolean, public val knockout: Boolean,
            public val alpha: Double, public val blendMode: KiteBlendMode,
        ) : Container() {
            override val limit: KiteRectangle by lazy(LazyThreadSafetyMode.NONE) { boxOf(bbox, ctm) ?: NOTHING }

            // Blends inside a group on its own read only the group.
            override val blends: Boolean get() = blendMode != KiteBlendMode.Normal || !isolated && super.blends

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

    private enum class Opened { ROOT, CLIP, GROUP, MASK }

    /**
     * What a push opened. [container] is null for the root, for a rectangle, which needs no container of
     * its own, and past [MAX_NESTING]; [content] is then the one of the level before.
     */
    private class Level(
        val opened: Opened, val container: Item.Container?, val content: ArrayList<Item>,
        /** The rectangles that clip over the container, as one. */
        val rectangle: KiteRectangle?,
        /** Where the container can show, without [rectangle]. */
        val around: KiteRectangle?,
        /** How many containers hold [content]. */
        val nested: Int,
    ) {
        /** Where a paint can show. */
        val cut: KiteRectangle? = if (rectangle == null) around else rectangle.cutTo(around) ?: NOTHING

        /** How many containers hold a paint that is cut by [rectangle]. */
        val depth: Int get() = if (rectangle == null) nested else nested + 1
    }

    /** Where the paints of a [rasterStep] go while it renders. */
    private class Forward(val canvas: KiteCanvas, val over: KiteMatrix)

    private val root = ArrayList<Item>()
    private val levels = arrayListOf(Level(Opened.ROOT, null, root, null, bounds?.normalized(), 0))
    private var forward: Forward? = null
    private var lastMask: Pair<Any, Mask>? = null
    private var warned = false

    /** What was drawn, in order. It closes what is still open. */
    public val items: List<Item>
        get() {
            closeTo(1)
            return root
        }

    /** Draws everything again on [canvas], with [over] over every matrix. */
    public fun drawOn(canvas: KiteCanvas, over: KiteMatrix = KiteMatrix.IDENTITY) {
        for (item in items) item.drawOn(canvas, over)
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
        return draw(items)
    }

    private val cut: KiteRectangle? get() = levels.last().cut

    /** Adds a paint, unless it is where nothing shows. One without an area stays, as some viewers draw a line for it. */
    private fun add(item: Item) {
        val clip = cut
        if (clip != null && !clip.hasArea()) return
        if (item.reach?.overlap(clip) != null) append(item)
    }

    /** Puts [item] under the rectangle that clips now, if that cuts anything of it. */
    private fun append(item: Item) {
        val level = levels.last()
        val before = level.content.lastOrNull() as? Item.Clip
        val clip = level.rectangle
        when {
            clip == null -> level.content += item
            before != null && before.rectangle == clip -> before.content += item
            item.isInside(clip, level.around) -> level.content += item
            else -> level.content += Item.Clip(clip).apply { content += item }
        }
    }

    private fun open(opened: Opened, item: Item.Container) {
        val level = levels.last()
        levels += Level(opened, item, item.content, null, level.cut.cutBy(item.limit), level.depth + 1)
    }

    /** Opens a level without a container, for what is nested deeper than any reader goes. */
    private fun openFlat(opened: Opened, rectangle: KiteRectangle?) {
        val level = levels.last()
        levels += Level(opened, null, level.content, rectangle ?: level.rectangle, level.around, level.nested)
    }

    private fun isTooDeep(): Boolean {
        // A rectangle has to fit into the last one.
        if (levels.last().depth + 1 < MAX_NESTING) return false
        if (!warned) kiteWarn { "a drawing nests more than $MAX_NESTING clips, groups and masks; the ones inside are simpler than they should be" }
        warned = true
        return true
    }

    private fun closeTo(size: Int) { while (levels.size > size) close() }

    private fun close() {
        when (val item = levels.removeAt(levels.size - 1).container) {
            is Item.Clip -> closeClip(item)
            is Item.Group -> closeGroup(item)
            is Item.Masked -> if (item.content.isNotEmpty()) append(item)
            null -> {}
        }
    }

    private fun closeClip(clip: Item.Clip) {
        if (clip.content.isEmpty()) return
        val level = levels.last()
        val rectangle = level.rectangle
        val last = level.content.lastOrNull() as? Item.Clip
        // What was drawn before under the same shape and the same rectangle is where this belongs.
        val before = when {
            rectangle == null || clip.isInside(rectangle, level.around) -> last
            last?.rectangle == rectangle -> last.content.lastOrNull() as? Item.Clip
            else -> null
        }
        if (before != null && before.isSame(clip)) before.content += clip.content else append(clip)
    }

    private fun closeGroup(group: Item.Group) {
        val content = group.content
        if (content.isEmpty()) return
        // A group is one element of a knockout group, however many it holds (ISO 32000-1, 11.4.6).
        val isElement = levels.any { (it.container as? Item.Group)?.knockout == true }
        if (!isElement && content.all { it.isInside(group.limit, cut) }) {
            // A group with nothing of its own is what it holds. One thing alone in it knocks out nothing,
            // and a mode that reads what is under it needs the group when that is not the page.
            val only = content.singleOrNull()
            val plain = group.alpha == 1.0 && group.blendMode == KiteBlendMode.Normal
            if (plain && (!group.isolated || content.none { it.blends }) && (!group.knockout || only?.isOne() == true)) return content.forEach(::append)
            only?.let { joined(group, it) }?.let { return append(it) }
        }
        append(group)
    }

    /** Whether it is one element of a group. */
    private fun Item.isOne(): Boolean = this !is Item.Container || this is Item.Group || this is Item.Clip && content.singleOrNull()?.isOne() == true

    /** [item], the only thing in [group], with the opacity and the mode of the group. Null when it needs the group. */
    private fun joined(group: Item.Group, item: Item): Item? {
        val alpha = group.alpha
        val mode = group.blendMode
        return when (item) {
            is Item.Fill -> if (item.blends) null else Item.Fill(item.path, item.ctm, item.color, item.evenOdd, item.alpha * alpha, mode, item.cut)
            is Item.Stroke -> if (item.blends) null else {
                Item.Stroke(item.path, item.ctm, item.color, item.lineWidth, item.alpha * alpha, mode, item.dashArray, item.dashPhase, item.lineCap, item.lineJoin, item.miterLimit, item.cut)
            }
            is Item.Shade -> if (item.blends) null else Item.Shade(item.shading, item.ctm, item.clipPath, item.alpha * alpha, mode, item.cut)
            is Item.Image -> if (item.blends) null else Item.Image(item.image, item.ctm, item.alpha * alpha, mode, item.isPainted, item.cut)
            // Glyphs of a run can lie on each other, and a canvas that draws them one by one shows it.
            is Item.Glyphs, is Item.Masked -> null
            is Item.Clip -> item.content.singleOrNull()?.let { joined(group, it) }?.let { Item.Clip(item.path, item.ctm, item.evenOdd, item.rectangle).apply { content += it } }
            is Item.Group -> if (item.blendMode != KiteBlendMode.Normal) null else {
                Item.Group(item.bbox, item.ctm, item.isolated || group.isolated, item.knockout, item.alpha * alpha, mode).apply { content += item.content }
            }
        }
    }

    /* The canvas. */

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}

    override fun endPage(): Unit = closeTo(1)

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
        val box = (if (path.isFinite()) boxOf(path, ctm) else null) ?: NOTHING
        val level = levels.last()
        when {
            // Under a clip that shows nothing, every shape shows nothing.
            box === NOTHING || path.isUprightRectangle(ctm) -> openFlat(Opened.CLIP, level.rectangle.cutBy(box))
            isTooDeep() -> openFlat(Opened.CLIP, level.rectangle.cutBy(box))
            else -> open(Opened.CLIP, Item.Clip(path, ctm, evenOdd))
        }
    }

    override fun popClip() {
        forward?.let { return it.canvas.popClip() }
        // A pop without its push, such as one inside a group for a clip outside, closes nothing.
        if (levels.last().opened == Opened.CLIP) close()
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double): Unit = drawImage(image, ctm, alpha, KiteBlendMode.Normal)

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        forward?.let { return it.canvas.drawImage(image, it.over.concat(ctm), alpha, blendMode) }
        if (ctm.spans()) add(Item.Image(image, ctm, alpha, blendMode, isPainted = false, cut))
    }

    override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        forward?.let { return it.canvas.beginTransparencyGroup(bbox, it.over.concat(ctm), isolated, knockout, alpha, blendMode) }
        if (isTooDeep()) openFlat(Opened.GROUP, null) else open(Opened.GROUP, Item.Group(bbox, ctm, isolated, knockout, alpha, blendMode))
    }

    override fun endTransparencyGroup() {
        forward?.let { return it.canvas.endTransparencyGroup() }
        // The clips that the group left open end with it.
        val group = levels.indexOfLast { it.opened == Opened.GROUP }
        if (group > levels.indexOfLast { it.opened == Opened.MASK }) closeTo(group)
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
                val list = KiteDisplayList(null, pixelsPerUnit, hostOutlines, kind.readsColor)
                renderMask(list)
                list.drawOn(target, f.over)
            }
        }
        // The renderer hands the same callback for every paint under one mask (#912).
        val mask = lastMask?.takeIf { (key, m) -> key === renderMask && m.kind == kind && m.transfer === transfer }?.second ?: run {
            // Nothing of the mask matters off the page either.
            val list = KiteDisplayList(bounds, pixelsPerUnit, hostOutlines, kind.readsColor)
            renderMask(list)
            Mask(kind, maskBBox, maskCtm, transfer, list.items).also { lastMask = renderMask to it }
        }
        val depth = levels.size
        // Without its mask, content would show that the mask hides.
        if (isTooDeep()) openFlat(Opened.MASK, NOTHING) else open(Opened.MASK, Item.Masked(mask))
        try { render() } finally { closeTo(depth) }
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

                override fun backdrop(): KiteRaster {
                    val under = grid.canvas(hostOutlines)
                    if (onBlack) under.fillPath(KiteRectangle(0.0, 0.0, grid.width.toDouble(), grid.height.toDouble()).toPath(), KiteMatrix.IDENTITY, RgbColor.BLACK, evenOdd = false)
                    val all = KiteRaster(scope.width, scope.height)
                    drawOpen(under, grid.toPixels, 0) {
                        under.rasterStep(region, full) { s ->
                            // The clips that are open there can leave less of the box.
                            val dx = (scope.toPixels.e - s.toPixels.e).roundToInt()
                            val dy = (scope.toPixels.f - s.toPixels.f).roundToInt()
                            s.backdrop()?.let { seen ->
                                for (row in 0 until seen.height) seen.pixels.copyInto(all.pixels, (row + dy) * all.width + dx, row * seen.width, (row + 1) * seen.width)
                            }
                            true
                        }
                    }
                    return all
                }

                override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster = scope.render(initial) {
                    val before = forward
                    forward = Forward(pixels, grid.toPixels)
                    try { content() } finally { forward = before }
                }

                override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
                    add(Item.Image(raster.toImageData(), grid.imageMatrix(x, y, raster.width, raster.height), alpha, blendMode, isPainted = true, cut))
                }
            })
        }
    }

    /** Draws what is there so far from level [depth] on, and runs [inside] with everything that is open now still open. */
    private fun drawOpen(canvas: KiteCanvas, over: KiteMatrix, depth: Int, inside: () -> Unit) {
        for (item in levels[depth].content) item.drawOn(canvas, over)
        // The last of the rectangles over one container has the others in it.
        var last = depth
        while (last + 1 < levels.size && levels[last + 1].container == null) last++
        val next = levels.getOrNull(last + 1)
        val onward = { if (next == null) inside() else next.container!!.around(canvas, over) { drawOpen(canvas, over, last + 1, inside) } }
        val clip = levels[last].rectangle ?: return onward()
        canvas.pushClip(clip.toPath(), over, evenOdd = false)
        try { onward() } finally { canvas.popClip() }
    }
}

/**
 * How many clips, groups and masks hold one paint of a [KiteDisplayList]. ISO 32000-1, Annex C allows 28
 * nested graphics states, and the SVG reader of this library stops 32 elements below the root.
 */
private const val MAX_NESTING = 28

private const val MAX_STEP_PIXELS = 16_000_000

private val UNIT = KiteRectangle(0.0, 0.0, 1.0, 1.0)

/** A clip that shows nothing. */
private val NOTHING = KiteRectangle(0.0, 0.0, 0.0, 0.0)

private val EVERYWHERE = KiteRectangle(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)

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

/** The part of the box inside [clip], where null is no clip. It can have no area. Null when they are apart. */
private fun KiteRectangle.overlap(clip: KiteRectangle?): KiteRectangle? {
    if (clip == null) return this
    return KiteRectangle(maxOf(left, clip.left), maxOf(bottom, clip.bottom), minOf(right, clip.right), minOf(top, clip.top)).takeIf { it.right >= it.left && it.top >= it.bottom }
}

/** The part of the box inside [clip] that has an area, where null is no clip. Null when nothing is left. */
private fun KiteRectangle?.cutTo(clip: KiteRectangle?): KiteRectangle? = this?.overlap(clip)?.takeIf { it.hasArea() }

private fun KiteRectangle.hasArea(): Boolean = right > left && top > bottom

/** What is left of a clip after another one: [NOTHING] when nothing is, and [box] when there was no clip. */
private fun KiteRectangle?.cutBy(box: KiteRectangle?): KiteRectangle? = if (this == null) box else if (box == null) this else cutTo(box) ?: NOTHING

/** Whether it lies in [region], but for less than anyone can see. */
private fun KiteRectangle.isIn(region: KiteRectangle): Boolean =
    left >= region.left - 0.001 && right <= region.right + 0.001 && bottom >= region.bottom - 0.001 && top <= region.top + 0.001

private fun KiteRectangle.grown(by: Double) = KiteRectangle(left - by, bottom - by, right + by, top + by)

private fun KiteRectangle.toPath(): KitePath = KitePath.Builder().apply { rectangle(left, bottom, width, height) }.build()

/** Whether the path is one rectangle whose sides run along the axes after [m]. */
private fun KitePath.isUprightRectangle(m: KiteMatrix): Boolean {
    if (!(m.b == 0.0 && m.c == 0.0 || m.a == 0.0 && m.d == 0.0)) return false
    val xs = ArrayList<Double>(5)
    val ys = ArrayList<Double>(5)
    for ((i, s) in segments.withIndex()) when (s) {
        is KitePath.Segment.MoveTo -> if (i == 0) { xs += s.x; ys += s.y } else if (i != segments.size - 1) return false
        is KitePath.Segment.LineTo -> { xs += s.x; ys += s.y }
        KitePath.Segment.Close -> if (i < segments.size - 2) return false
        else -> return false
    }
    // The way back to the start can be written out.
    if (xs.size == 5 && xs[4] == xs[0] && ys[4] == ys[0]) { xs.removeAt(4); ys.removeAt(4) }
    if (xs.size != 4) return false
    return xs[0] == xs[1] && ys[1] == ys[2] && xs[2] == xs[3] && ys[3] == ys[0] || ys[0] == ys[1] && xs[1] == xs[2] && ys[2] == ys[3] && xs[3] == xs[0]
}
