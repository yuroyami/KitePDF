package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.OutlineFont
import io.github.yuroyami.kitepdf.core.font.OutlineFonts
import io.github.yuroyami.kitepdf.core.render.GradientStops
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList.Item
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList.Mask
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteImageFile
import io.github.yuroyami.kitepdf.core.render.KiteImageFiles
import io.github.yuroyami.kitepdf.core.render.PaddedGradient
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.encodeJpeg
import io.github.yuroyami.kitepdf.core.render.encodePng
import io.github.yuroyami.kitepdf.core.render.paintBox
import io.github.yuroyami.kitepdf.core.render.toImageData
import io.github.yuroyami.kitepdf.core.render.toPaddedGradient
import io.github.yuroyami.kitepdf.core.render.toPathData
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Writes the tree of a [KiteDisplayList] as SVG: what draws goes into [body], and what it refers to
 * into [defs]. The space of the list is the user space of the markup.
 *
 * An element that has a clip, a mask, an opacity or a blend mode is a stacking context, and what
 * blends inside it does not see what is outside (Compositing and Blending 1, 2.2 and 3.4). A clip and a
 * soft mask of a PDF hide nothing of that kind. So before anything is written, [arrange] takes each
 * paint with a blend mode out of the clips and masks around it, and gives it the same clips and
 * masks of its own, with the blend mode on the outermost element.
 */
internal class SvgWriter(private val options: SvgOptions, private val bounds: KiteRectangle, private val ids: SvgIds) {

    val defs: StringBuilder = StringBuilder()
    private var out = StringBuilder()

    /** What draws, once [write] is done. */
    val body: CharSequence get() = out

    private val outlines = options.outlines()
    private val fonts = OutlineFonts(outlines)
    private val texts = SvgTextWriter(options.text, ids)

    /** The items of the group that is being written, down to which a blend mode sees. */
    private var layer: List<Item> = emptyList()

    /** The weights of the mask that is being written in grey, or null where colours stay as they are. */
    private var gray: SoftMask.Kind? = null

    fun write(items: List<Item>) {
        countImages(items)
        writeLayer(items)
        if (options.text == SvgTextMode.Text) defs.append(texts.fontFaces())
    }

    private fun writeLayer(items: List<Item>) {
        val before = layer
        layer = items
        writeAll(arrange(items))
        layer = before
    }

    /* The order and the nesting of the elements. */

    /** A clip as it is written. Two of the same text are the same clip. */
    private data class ClipShape(val data: String, val evenOdd: Boolean)

    /** One item, or some [inside] a clip or a mask. */
    private class Node(val item: Item?, val clip: ClipShape?, val mask: Mask?, val inside: List<Piece>)

    /** A node with the blend mode that its outermost element has. */
    private class Piece(val blend: KiteBlendMode, val node: Node)

    private fun arrange(items: List<Item>): List<Piece> = ArrayList<Piece>().also { arrange(items, it) }

    private fun arrange(items: List<Item>, into: ArrayList<Piece>) {
        for (item in items) {
            // Only what the page shows, and text that is there to be found.
            if (item.box == null) continue
            when (item) {
                is Item.Fill -> if (item.alpha > 0.0) into.add(leaf(item, item.blendMode))
                is Item.Stroke -> if (item.alpha > 0.0) into.add(leaf(item, item.blendMode))
                is Item.Shade -> if (item.alpha > 0.0) into.add(leaf(item, item.blendMode))
                is Item.Image -> if (item.alpha > 0.0) into.add(leaf(item, item.blendMode))
                is Item.Glyphs -> if (item.alpha > 0.0 || options.text != SvgTextMode.Outlines) into.add(leaf(item, item.blendMode))
                is Item.Clip -> {
                    val rectangle = item.path.asRectangle(item.ctm)
                    if (rectangle != null && !cuts(rectangle, item.items)) arrange(item.items, into)
                    else wrap(item.items, ClipShape(item.path.toPathData(item.ctm), item.evenOdd), null, into)
                }
                is Item.Masked -> wrap(item.items, null, item.mask, into)
                is Item.Group -> {
                    val layered = item.alpha < 1.0 || item.blendMode != KiteBlendMode.Normal || knocksOut(item) || (item.isolated && blends(item.items))
                    val clip = clipOf(item)
                    when {
                        // What such a group leaves is blended already.
                        layered -> if (item.alpha > 0.0) into.add(leaf(item, if (seesThrough(item)) KiteBlendMode.Normal else item.blendMode))
                        clip != null -> wrap(item.items, clip, null, into)
                        else -> arrange(item.items, into)
                    }
                }
            }
        }
    }

    private fun leaf(item: Item, blend: KiteBlendMode) = Piece(blend, Node(item, null, null, emptyList()))

    /** Puts [items] into a clip or a mask: in one element as far as they do not blend, and each that does in one of its own. */
    private fun wrap(items: List<Item>, clip: ClipShape?, mask: Mask?, into: ArrayList<Piece>) {
        var run = ArrayList<Piece>()
        fun close() {
            if (run.isEmpty()) return
            // A page often draws one thing after the other, each in the same clip.
            val last = into.lastOrNull()?.takeIf { it.blend == KiteBlendMode.Normal && it.node.item == null && it.node.clip == clip && it.node.mask === mask }
            if (last != null) (last.node.inside as ArrayList<Piece>).addAll(run)
            else into.add(Piece(KiteBlendMode.Normal, Node(null, clip, mask, run)))
            run = ArrayList()
        }
        for (piece in arrange(items)) {
            if (piece.blend == KiteBlendMode.Normal) { run.add(piece); continue }
            close()
            into.add(Piece(piece.blend, Node(null, clip, mask, arrayListOf(Piece(KiteBlendMode.Normal, piece.node)))))
        }
        close()
    }

    /** The box of a group as a clip, or null when nothing in the group reaches past it. */
    private fun clipOf(group: Item.Group): ClipShape? {
        val path = group.bbox.normalized().toPath()
        val rectangle = path.asRectangle(group.ctm)
        return if (rectangle != null && !cuts(rectangle, group.items)) null else ClipShape(path.toPathData(group.ctm), false)
    }

    /** Whether a clip to [rectangle] can hide a part of [items]. */
    private fun cuts(rectangle: KiteRectangle, items: List<Item>): Boolean {
        if (rectangle.holds(bounds)) return false
        return items.any { item ->
            val box = item.box
            when {
                box == null -> false
                // The box of an item is cut to its clips already, so one that stays off the edge was not cut there.
                box.left > rectangle.left + NEAR && box.right < rectangle.right - NEAR && box.bottom > rectangle.bottom + NEAR && box.top < rectangle.top - NEAR -> false
                item is Item.Container -> cuts(rectangle, item.items)
                else -> item.wholeBox()?.let { !rectangle.holds(it) } ?: true
            }
        }
    }

    /** What the item covers without the clips around it, or null when that takes more than a look. */
    private fun Item.wholeBox(): KiteRectangle? = when (this) {
        is Item.Fill -> path.box(ctm)
        is Item.Image -> UNIT.box(ctm)
        is Item.Stroke -> path.box(ctm)?.let { b ->
            val reach = maxOf(lineWidth * 0.5 * maxOf(hypot(ctm.a, ctm.b), hypot(ctm.c, ctm.d)) * (if (lineJoin == 0) maxOf(miterLimit, 1.5) else 1.5), 0.5)
            KiteRectangle(b.left - reach, b.bottom - reach, b.right + reach, b.top + reach)
        }
        else -> null
    }

    /** Whether something in [items] blends with what is under all of them. */
    private fun blends(items: List<Item>): Boolean = items.any { item ->
        when (item) {
            is Item.Fill -> item.blendMode != KiteBlendMode.Normal
            is Item.Stroke -> item.blendMode != KiteBlendMode.Normal
            is Item.Shade -> item.blendMode != KiteBlendMode.Normal
            is Item.Glyphs -> item.blendMode != KiteBlendMode.Normal
            is Item.Image -> item.blendMode != KiteBlendMode.Normal
            is Item.Group -> item.blendMode != KiteBlendMode.Normal || (!item.isolated && blends(item.items))
            is Item.Clip -> blends(item.items)
            is Item.Masked -> blends(item.items)
        }
    }

    /**
     * Whether the knockout flag of [group] shows: only where a paint that lets something through lies
     * over an earlier one (ISO 32000-1, 11.4.6).
     */
    private fun knocksOut(group: Item.Group): Boolean {
        if (!group.knockout) return false
        val before = ArrayList<KiteRectangle>()
        // A clip and a mask are no groups, so what is in them is a part of this one too.
        fun parts(items: List<Item>): Sequence<Item> = items.asSequence().flatMap { if (it is Item.Clip || it is Item.Masked) parts(it.items) else sequenceOf(it) }
        for (item in parts(group.items)) {
            val box = item.box ?: continue
            val solid = when (item) {
                is Item.Fill -> item.alpha >= 1.0 && item.blendMode == KiteBlendMode.Normal
                is Item.Stroke -> item.alpha >= 1.0 && item.blendMode == KiteBlendMode.Normal
                is Item.Shade -> item.alpha >= 1.0 && item.blendMode == KiteBlendMode.Normal
                is Item.Glyphs -> item.alpha >= 1.0 && item.blendMode == KiteBlendMode.Normal
                else -> false
            }
            if (!solid && (before.size > MAX_COMPARED || before.any { it.left < box.right && box.left < it.right && it.bottom < box.top && box.bottom < it.top })) return true
            before.add(box)
        }
        return false
    }

    /* The elements. */

    private fun writeAll(pieces: List<Piece>) {
        var i = 0
        while (i < pieces.size) {
            val piece = pieces[i]
            val item = piece.node.item
            val next = pieces.getOrNull(i + 1)
            if (piece.blend == KiteBlendMode.Normal && item is Item.Glyphs && item.alpha >= 1.0) {
                // A line of text comes in many runs, which can share an element.
                val runs = arrayListOf(item)
                while (true) {
                    val more = pieces.getOrNull(i + runs.size) ?: break
                    val run = more.node.item as? Item.Glyphs ?: break
                    if (more.blend != KiteBlendMode.Normal || run.alpha < 1.0 || run.color != item.color) break
                    runs.add(run)
                }
                writeGlyphs(runs, "")
                i += runs.size
                continue
            }
            val stroke = next?.node?.item
            if (piece.blend == KiteBlendMode.Normal && next?.blend == KiteBlendMode.Normal && item is Item.Fill && stroke is Item.Stroke && sharesElement(item, stroke)) {
                writeFill(item, strokeAttributes(stroke, stroke.ctm.meanScale))
                i += 2
                continue
            }
            write(piece, "")
            i++
        }
    }

    private fun sharesElement(fill: Item.Fill, stroke: Item.Stroke): Boolean =
        fill.alpha >= 1.0 && stroke.alpha >= 1.0 && fill.ctm == stroke.ctm && stroke.ctm.keepsCircles() &&
            (fill.path === stroke.path || (fill.path.segments.size == stroke.path.segments.size && fill.path.segments == stroke.path.segments))

    /** Writes [piece] with [attributes] on its outermost element, which must not have a `transform` when they hold a clip. */
    private fun write(piece: Piece, attributes: String) {
        val more = if (piece.blend == KiteBlendMode.Normal) attributes else "$attributes style=\"mix-blend-mode:${piece.blend.css}\""
        val node = piece.node
        when (val item = node.item) {
            null -> {
                val reference = if (node.clip != null) " clip-path=\"url(#${clipId(node.clip)})\"" else " mask=\"url(#${maskId(node.mask!!) ?: return})\""
                val only = node.inside.singleOrNull()?.takeIf { node.clip != null && it.blend == KiteBlendMode.Normal }?.node?.item
                if (more.isEmpty() && (only is Item.Fill || (only is Item.Stroke && only.ctm.keepsCircles()))) {
                    write(node.inside.single(), reference)
                } else {
                    out.append("<g").append(reference).append(more).append(">")
                    writeAll(node.inside)
                    out.append("</g>\n")
                }
            }
            is Item.Fill -> writeFill(item, more)
            is Item.Stroke -> writeStroke(item, more)
            is Item.Shade -> writeShade(item, more)
            is Item.Glyphs -> writeGlyphs(listOf(item), more)
            is Item.Image -> writeImage(item.image, item.ctm, item.alpha, more)
            is Item.Group -> writeGroup(item, more)
            is Item.Clip, is Item.Masked -> error("arrange() leaves none")
        }
    }

    private fun color(c: RgbColor): RgbColor {
        val weights = gray ?: return c
        return RgbColor.gray(c.r * weights.red + c.g * weights.green + c.b * weights.blue)
    }

    /** `fill="#c00"`, or nothing for black, which is where a fill starts. */
    private fun fillAttribute(c: RgbColor): String = color(c).toHex().let { if (it == "#000") "" else " fill=\"$it\"" }

    private fun alphaAttribute(name: String, alpha: Double): String =
        if (alpha >= 1.0) "" else " $name=\"${alpha.coerceAtLeast(0.0).toPlainDecimal(4)}\""

    private fun writeFill(item: Item.Fill, more: String) {
        out.append("<path").append(more).append(fillAttribute(item.color)).append(alphaAttribute("fill-opacity", item.alpha))
        if (item.evenOdd) out.append(" fill-rule=\"evenodd\"")
        out.append(" d=\"").append(item.path.toPathData(item.ctm)).append("\"/>\n")
    }

    private fun writeStroke(item: Item.Stroke, more: String) {
        // A stroke has the shape of a pen, which a matrix that scales two directions differently makes an ellipse.
        val even = item.ctm.keepsCircles()
        val scale = item.ctm.meanScale
        out.append("<path").append(more).append(" fill=\"none\"").append(strokeAttributes(item, if (even) scale else 1.0))
            .append(alphaAttribute("stroke-opacity", item.alpha))
        if (even) out.append(" d=\"").append(item.path.toPathData(item.ctm))
        else {
            val most = maxOf(hypot(item.ctm.a, item.ctm.b), hypot(item.ctm.c, item.ctm.d))
            out.append(" transform=\"").append(item.ctm.toTransform()).append("\" d=\"").append(item.path.toPathData(fractionDigits = digitsUnder(most)))
        }
        out.append("\"/>\n")
    }

    /** What the stroke says, with its lengths times [scale]. */
    private fun strokeAttributes(item: Item.Stroke, scale: Double): String = buildString {
        // Under a matrix of its own a length can need more digits than on the page.
        val digits = if (scale == 1.0) digitsUnder(item.ctm.meanScale).coerceAtLeast(3) else 4
        append(" stroke=\"").append(color(item.color).toHex()).append('"')
        // A width of zero is the thinnest line of the device (ISO 32000-1, 8.4.3.2), one pixel. In SVG it
        // is no line, and half a point is one pixel at 144 to the inch.
        val width = if (item.lineWidth <= 0.0) HAIRLINE / item.ctm.meanScale * scale else item.lineWidth * scale
        val text = width.toPlainDecimal(digits).let { if (it == "0") width.toPlainDecimal(9) else it }
        if (text != "1") append(" stroke-width=\"").append(text).append('"')
        if (item.lineCap == 1) append(" stroke-linecap=\"round\"") else if (item.lineCap == 2) append(" stroke-linecap=\"square\"")
        if (item.lineJoin == 1) append(" stroke-linejoin=\"round\"") else if (item.lineJoin == 2) append(" stroke-linejoin=\"bevel\"")
        else {
            val limit = maxOf(item.miterLimit.takeIf { it.isFinite() } ?: 10.0, 1.0)
            if (limit != 4.0) append(" stroke-miterlimit=\"").append(limit.n()).append('"')
        }
        val dashes = item.dashArray
        if (!dashes.isNullOrEmpty() && dashes.all { it.isFinite() && it >= 0.0 } && dashes.any { it > 0.0 }) {
            append(" stroke-dasharray=\"").append(dashes.joinToString(" ") { (it * scale).toPlainDecimal(digits) }).append('"')
            val phase = item.dashPhase * scale
            if (phase.isFinite() && phase != 0.0) append(" stroke-dashoffset=\"").append(phase.toPlainDecimal(digits)).append('"')
        }
    }

    /* Clips. */

    private val clips = HashMap<ClipShape, String>()

    private fun clipId(clip: ClipShape): String = clips.getOrPut(clip) {
        ids.next("c").also { id ->
            defs.append("<clipPath id=\"").append(id).append("\"><path")
            if (clip.evenOdd) defs.append(" clip-rule=\"evenodd\"")
            defs.append(" d=\"").append(clip.data).append("\"/></clipPath>\n")
        }
    }

    /** Writes [inside] in the [clips] given, with [more] on the outermost element. [inside] gets what goes on its own element. */
    private fun within(clips: List<ClipShape>, more: String, inside: (attributes: String) -> Unit) {
        for ((i, clip) in clips.withIndex()) {
            out.append("<g clip-path=\"url(#").append(clipId(clip)).append(")\"").append(if (i == 0) more else "").append(">")
        }
        inside(if (clips.isEmpty()) more else "")
        repeat(clips.size) { out.append("</g>\n") }
    }

    /* Gradients. */

    private val gradients = HashMap<String, String>()

    private fun writeShade(item: Item.Shade, more: String) {
        val box = item.box ?: return
        val shape = item.clipPath?.toPathData(item.ctm) ?: box.toPath().toPathData()
        val limits = ArrayList<ClipShape>()
        item.shading.bbox?.let { limits.add(ClipShape(it.normalized().toPath().toPathData(item.ctm), false)) }
        val gradient = item.ctm.invert()?.let { box.toPath().box(it) }?.let { item.shading.toPaddedGradient(it) }
        if (gradient == null) {
            // The edge stays a line: the pixels go past it, and a clip cuts them.
            limits.add(ClipShape(shape, false))
            within(limits, more) { rest ->
                writePixels(box, item.alpha, rest) { canvas, toPixels -> canvas.fillShading(item.shading, toPixels.concat(item.ctm), null, 1.0, KiteBlendMode.Normal) }
            }
            return
        }
        gradient.region?.let { limits.add(ClipShape(it.toPathData(item.ctm), true)) }
        within(limits, more) { rest ->
            out.append("<path").append(rest).append(" fill=\"url(#").append(gradientId(gradient, item.ctm)).append(")\"")
                .append(alphaAttribute("fill-opacity", item.alpha)).append(" d=\"").append(shape).append("\"/>\n")
        }
    }

    private fun gradientId(gradient: PaddedGradient, ctm: KiteMatrix): String {
        // A line of equal colour stays at right angles to the axis, and a circle a circle, under such a matrix alone.
        val even = ctm.keepsCircles()
        val m = if (even) ctm else KiteMatrix.IDENTITY
        val digits = if (even) 3 else digitsUnder(maxOf(hypot(ctm.a, ctm.b), hypot(ctm.c, ctm.d))).coerceAtLeast(3)
        fun x(x: Double, y: Double) = m.transformX(x, y).toPlainDecimal(digits)
        fun y(x: Double, y: Double) = m.transformY(x, y).toPlainDecimal(digits)
        val name: String
        val markup = buildString {
            append(" gradientUnits=\"userSpaceOnUse\"")
            when (gradient) {
                is PaddedGradient.Linear -> {
                    name = "linearGradient"
                    append(" x1=\"").append(x(gradient.x0, gradient.y0)).append("\" y1=\"").append(y(gradient.x0, gradient.y0))
                    append("\" x2=\"").append(x(gradient.x1, gradient.y1)).append("\" y2=\"").append(y(gradient.x1, gradient.y1)).append('"')
                }
                is PaddedGradient.Radial -> {
                    name = "radialGradient"
                    val cx = x(gradient.centerX, gradient.centerY); val cy = y(gradient.centerX, gradient.centerY)
                    val fx = x(gradient.focusX, gradient.focusY); val fy = y(gradient.focusX, gradient.focusY)
                    append(" cx=\"").append(cx).append("\" cy=\"").append(cy).append("\" r=\"")
                    append((gradient.radius * if (even) ctm.meanScale else 1.0).toPlainDecimal(digits)).append('"')
                    if (fx != cx || fy != cy) append(" fx=\"").append(fx).append("\" fy=\"").append(fy).append('"')
                }
            }
            if (!even) append(" gradientTransform=\"").append(ctm.toTransform()).append('"')
            append('>')
            stops(gradient.stops)
        }
        return gradients.getOrPut("$name$markup") {
            ids.next("p").also { defs.append('<').append(name).append(" id=\"").append(it).append('"').append(markup).append("</").append(name).append(">\n") }
        }
    }

    private fun StringBuilder.stops(stops: GradientStops) {
        fun stop(offset: Double, c: RgbColor) {
            append("<stop offset=\"").append(offset.toPlainDecimal(5)).append("\" stop-color=\"").append(color(c).toHex()).append("\"/>")
        }
        val n = stops.offsets.size
        if (n == 0) return
        // KitePDF stretches stops that do not start at 0 and end at 1 (#1348).
        if (stops.offsets[0] > 0.0) stop(0.0, stops.colors[0])
        for (i in 0 until n) stop(stops.offsets[i], stops.colors[i])
        if (stops.offsets[n - 1] < 1.0) stop(1.0, stops.colors[n - 1])
    }

    /* Images. */

    private val files = ArrayList<KiteImageFile?>()
    private val imageFiles = KiteImageFiles { _, file -> files.add(file) }
    private val uses = HashMap<Int, Int>()
    private val imageIds = HashMap<Int, String>()

    /** Counts how often each image draws, so that one which draws once stands where it draws. */
    private fun countImages(items: List<Item>) {
        for (item in items) when (item) {
            is Item.Image -> if (item.box != null) imageFiles.add(item.image).let { uses[it] = (uses[it] ?: 0) + 1 }
            is Item.Container -> countImages(item.items)
            else -> {}
        }
    }

    private fun writeImage(source: KiteImageData, ctm: KiteMatrix, alpha: Double, more: String) {
        val image = gray?.let { source.inGray(it) } ?: source
        val index = imageFiles.add(image)
        if (index < 0) {
            // An image that cannot be decoded draws as every canvas draws it.
            val box = UNIT.box(ctm)?.cutTo(bounds) ?: return
            return writePixels(box, 1.0, more) { canvas, toPixels -> canvas.drawImage(source, toPixels.concat(ctm), alpha) }
        }
        // Table 89: an image without /Interpolate keeps hard edges when it is enlarged, and imageSampling
        // starts that at twice its size. A browser smooths unless it is told.
        val hard = !source.interpolate && maxOf(hypot(ctm.a, ctm.b) / source.width, hypot(ctm.c, ctm.d) / source.height) > 1.0
        val rest = alphaAttribute("opacity", alpha) + (if (hard) " image-rendering=\"pixelated\"" else "") + more
        // The first row of an image is at the top of the unit square, and y runs down here.
        val place = ctm.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 1.0))
        val again = (uses[index] ?: 1) > 1
        val known = imageIds[index]
        if (known == null) {
            val file = files[index] ?: return
            files[index] = null
            val (data, mask) = dataOf(file)
            if (again) {
                val id = ids.next("i").also { imageIds[index] = it }
                defs.append("<image id=\"").append(id).append("\" width=\"1\" height=\"1\"").append(mask).append(data).append("\n")
            } else {
                out.append("<image")
                if (mask.isEmpty() && place.b == 0.0 && place.c == 0.0 && place.a > 0.0 && place.d > 0.0) {
                    out.append(" x=\"").append(place.e.n()).append("\" y=\"").append(place.f.n())
                        .append("\" width=\"").append(place.a.toPlainDecimal(4)).append("\" height=\"").append(place.d.toPlainDecimal(4)).append('"')
                } else {
                    out.append(" width=\"1\" height=\"1\" transform=\"").append(place.toTransform()).append('"').append(mask)
                }
                out.append(rest).append(data).append("\n")
                return
            }
        }
        out.append("<use href=\"#").append(imageIds.getValue(index)).append("\" transform=\"").append(place.toTransform()).append('"').append(rest).append("/>\n")
    }

    /** The end of the element that shows [file], and the attribute for its mask when its transparency is an image of its own. */
    private fun dataOf(file: KiteImageFile): Pair<String, String> {
        fun end(type: String, bytes: ByteArray) = " preserveAspectRatio=\"none\" href=\"data:$type;base64,${Base64.encode(bytes)}\"/>"
        val quality = options.jpegQuality
        if (quality != null && file.mediaType == "image/png") {
            val raster = KiteImageData.fromEncodedImage(file.bytes)?.toRaster()
            if (raster != null) {
                val clear = raster.pixels.any { it ushr 24 != 255 }
                val jpeg = KiteRaster(raster.width, raster.height, IntArray(raster.pixels.size) { raster.pixels[it] or (255 shl 24) }).encodeJpeg(quality)
                if (!clear) {
                    if (jpeg.size < file.bytes.size) return end("image/jpeg", jpeg) to ""
                } else {
                    val levels = KiteRaster(raster.width, raster.height, IntArray(raster.pixels.size) { i -> (raster.pixels[i] ushr 24).let { (255 shl 24) or (it shl 16) or (it shl 8) or it } }).encodePng()
                    if (jpeg.size + levels.size < file.bytes.size) {
                        val id = ids.next("m")
                        defs.append("<mask id=\"").append(id).append("\" maskUnits=\"userSpaceOnUse\" x=\"0\" y=\"0\" width=\"1\" height=\"1\"><image width=\"1\" height=\"1\"")
                            .append(end("image/png", levels)).append("</mask>\n")
                        return end("image/jpeg", jpeg) to " mask=\"url(#$id)\""
                    }
                }
            }
        }
        return end(file.mediaType, file.bytes) to ""
    }

    private fun KiteImageData.toRaster(): KiteRaster? {
        val rgba = toRgbaBytes() ?: return null
        return KiteRaster(width, height, IntArray(width * height) { i ->
            val o = i * 4
            ((rgba[o + 3].toInt() and 0xFF) shl 24) or ((rgba[o].toInt() and 0xFF) shl 16) or ((rgba[o + 1].toInt() and 0xFF) shl 8) or (rgba[o + 2].toInt() and 0xFF)
        })
    }

    /** This image in the grey that [weights] make of its colours, or as it is when it is grey. */
    private fun KiteImageData.inGray(weights: SoftMask.Kind): KiteImageData {
        val raster = toRaster() ?: return this
        if (raster.pixels.all { p -> p ushr 24 == 0 || ((p shr 16 and 0xFF) == (p and 0xFF) && (p shr 8 and 0xFF) == (p and 0xFF)) }) return this
        for ((i, p) in raster.pixels.withIndex()) {
            val level = weights.levelOf(p shr 16 and 0xFF, p shr 8 and 0xFF, p and 0xFF)
            raster.pixels[i] = (p and (255 shl 24)) or (level shl 16) or (level shl 8) or level
        }
        return raster.toImageData().withInterpolate(interpolate)
    }

    /** What [paint] draws in [box], as an image. */
    private fun writePixels(box: KiteRectangle, alpha: Double, more: String, paint: (canvas: KiteCanvas, toPixels: KiteMatrix) -> Unit) {
        val painted = paintBox(wholePixels(box), options.pixelsPerPoint, hostOutlines = outlines, paint = paint) ?: return
        writeImage(painted.raster.toImageData(), painted.ctm, alpha, more)
    }

    /** [box] out to whole pixels of the page, so that a screen of the same density shows them as they are. */
    private fun wholePixels(box: KiteRectangle): KiteRectangle {
        val d = options.pixelsPerPoint
        return KiteRectangle(floor(box.left * d + 1e-6) / d, floor(box.bottom * d + 1e-6) / d, ceil(box.right * d - 1e-6) / d, ceil(box.top * d - 1e-6) / d)
    }

    /* Groups. */

    private fun writeGroup(group: Item.Group, more: String) {
        val box = group.box ?: return
        val inside = blends(group.items)
        if (seesThrough(group)) {
            // An element with an opacity or a blend mode hides what is under it from the paints inside
            // (Compositing and Blending 1, 3.4). So this shows what comes out of it all.
            val whole = wholePixels(box)
            // The image that comes out stands inside the clips and masks around the group, so those do not cut the group here.
            fun pixels(withGroup: Boolean) = paintBox(whole, options.pixelsPerPoint, hostOutlines = outlines) { canvas, toPixels ->
                drawBefore(layer, group, canvas, toPixels)
                if (withGroup) group.drawOn(canvas, toPixels)
            }
            val under = pixels(withGroup = false) ?: return
            val all = pixels(withGroup = true) ?: return
            return writeImage(difference(under.raster, all.raster).toImageData(), all.ctm, 1.0, more)
        }
        if (knocksOut(group)) {
            // SVG has no knockout groups. This one starts from nothing, so its pixels are its own.
            return writePixels(box, group.alpha, more) { canvas, toPixels ->
                canvas.beginTransparencyGroup(group.bbox, toPixels.concat(group.ctm), isolated = true, knockout = true)
                for (item in group.items) item.drawOn(canvas, toPixels)
                canvas.endTransparencyGroup()
            }
        }
        out.append("<g").append(more)
        if (inside && group.alpha >= 1.0 && group.blendMode == KiteBlendMode.Normal) out.append(" style=\"isolation:isolate\"")
        out.append(alphaAttribute("opacity", group.alpha))
        clipOf(group)?.let { out.append(" clip-path=\"url(#").append(clipId(it)).append(")\"") }
        out.append(">\n")
        writeLayer(group.items)
        out.append("</g>\n")
    }

    /** Whether paints of [group] blend with what is under it, and the group is more than a list of them. */
    private fun seesThrough(group: Item.Group): Boolean =
        !group.isolated && (group.alpha < 1.0 || group.blendMode != KiteBlendMode.Normal || group.knockout) && blends(group.items)

    /**
     * Draws what comes before [last] in [items], each in the clips and masks around it. True when [last] is there.
     * The groups around it are plain lists, or they would be the [layer].
     */
    private fun drawBefore(items: List<Item>, last: Item, canvas: KiteCanvas, over: KiteMatrix): Boolean {
        for (item in items) {
            if (item === last) return true
            if (item !is Item.Container || !item.holds(last)) { item.drawOn(canvas, over); continue }
            when (item) {
                is Item.Clip -> {
                    canvas.pushClip(item.path, over.concat(item.ctm), item.evenOdd)
                    drawBefore(item.items, last, canvas, over)
                    canvas.popClip()
                }
                is Item.Masked -> item.mask.let { mask ->
                    canvas.applySoftMask(mask.kind, mask.bbox, over.concat(mask.ctm), mask.transfer, render = { drawBefore(item.items, last, canvas, over) }) { target ->
                        for (part in mask.items) part.drawOn(target, over)
                    }
                }
                is Item.Group -> {
                    canvas.pushClip(item.bbox.normalized().toPath(), over.concat(item.ctm), evenOdd = false)
                    drawBefore(item.items, last, canvas, over)
                    canvas.popClip()
                }
            }
            return true
        }
        return false
    }

    /** The pixels that make [all] of [under] when they are drawn over it. */
    private fun difference(under: KiteRaster, all: KiteRaster): KiteRaster {
        val out = IntArray(all.pixels.size)
        for (i in out.indices) {
            val from = under.pixels[i]
            val to = all.pixels[i]
            if (from == to) continue
            val before = (from ushr 24) / 255.0
            val after = (to ushr 24) / 255.0
            // Over something opaque the result stands alone. Over less, as much alpha as was missing.
            val alpha = if (before >= 1.0) 1.0 else ((after - before) / (1.0 - before)).coerceIn(0.0, 1.0)
            if (alpha == 0.0) continue
            var pixel = (alpha * 255.0 + 0.5).toInt() shl 24
            for (shift in intArrayOf(16, 8, 0)) {
                val c = ((to ushr shift and 0xFF) * after - (from ushr shift and 0xFF) * before * (1.0 - alpha)) / alpha
                pixel = pixel or ((c + 0.5).toInt().coerceIn(0, 255) shl shift)
            }
            out[i] = pixel
        }
        return KiteRaster(all.width, all.height, out)
    }

    private fun Item.Container.holds(other: Item): Boolean = items.any { it === other || (it is Item.Container && it.holds(other)) }

    /* Soft masks. */

    private val masks = HashMap<Mask, String?>()

    /** The id of the element for [mask], or null when it lets nothing through. */
    private fun maskId(mask: Mask): String? = masks.getOrPut(mask) { writeMask(mask) }

    private fun writeMask(mask: Mask): String? {
        val kind = mask.kind
        val everywhere = mask.transfer != null && mask.transfer!![0] != 0
        // Outside its box a mask is as if nothing was drawn, and there the transfer function counts too.
        val region = if (everywhere) bounds else mask.bbox.normalized().toPath().box(mask.ctm)?.cutTo(bounds) ?: return null
        val outBefore = out
        val grayBefore = gray
        out = StringBuilder()
        var alpha = !kind.readsColor
        if (kind.readsColor && blends(mask.items)) {
            // The paints blend with the black under the mask, which only pixels can hold here.
            alpha = true
            gray = null
            writePixels(region, 1.0, "") { canvas, toPixels ->
                val inner = KiteDisplayList(null, options.pixelsPerPoint, outlines)
                inner.applySoftMask(kind, mask.bbox, mask.ctm, mask.transfer, render = {
                    inner.fillPath(region.toPath(), KiteMatrix.IDENTITY, RgbColor.BLACK, evenOdd = false)
                }) { target -> for (item in mask.items) item.drawOn(target, KiteMatrix.IDENTITY) }
                inner.drawOn(canvas, toPixels)
            }
        } else {
            // The weights of PDF are not those of CSS (ISO 32000-1, 11.5.3; CSS Masking 1, 7.1), and a grey
            // is the same in both. Every step up to the luminosity is linear, so it can be taken of each colour first.
            gray = if (kind == SoftMask.Kind.Luminosity || (kind.readsColor && mask.transfer != null)) kind else null
            val clip = mask.bbox.normalized().toPath().let { path -> if (path.asRectangle(mask.ctm) == null || everywhere) ClipShape(path.toPathData(mask.ctm), false) else null }
            mask.transfer?.let { transfer ->
                val id = ids.next("t")
                val function = if (transfer.isNearlyLinear) " type=\"linear\" slope=\"${transfer.slope.toPlainDecimal(4)}\" intercept=\"${transfer.offset.toPlainDecimal(4)}\""
                else " type=\"table\" tableValues=\"${(0..255).joinToString(" ") { (transfer[it] / 255.0).n() }}\""
                defs.append("<filter id=\"").append(id).append("\" filterUnits=\"userSpaceOnUse\"").append(region.attributes()).append(" color-interpolation-filters=\"sRGB\"><feComponentTransfer>")
                if (alpha) defs.append("<feFuncA").append(function).append("/>")
                else for (channel in "RGB") defs.append("<feFunc").append(channel).append(function).append("/>")
                defs.append("</feComponentTransfer></filter>\n")
                out.append("<g filter=\"url(#").append(id).append(")\">")
                // Nothing drawn is black in a mask that reads colour. In the other kind it is clear, and a filter needs something to work on.
                out.append("<path").append(if (alpha) " fill-opacity=\"0\"" else "").append(" d=\"").append(region.toPath().toPathData()).append("\"/>")
            }
            within(listOfNotNull(clip), "") { writeLayer(mask.items) }
            if (mask.transfer != null) out.append("</g>")
        }
        val content = out
        out = outBefore
        gray = grayBefore
        val id = ids.next("m")
        defs.append("<mask id=\"").append(id).append("\" maskUnits=\"userSpaceOnUse\"").append(region.attributes())
        if (alpha) defs.append(" mask-type=\"alpha\"")
        defs.append(">\n").append(content).append("</mask>\n")
        return id
    }

    /* Text. */

    private val glyphIds = HashMap<OutlineFont, HashMap<Int, String?>>()

    private fun writeGlyphs(items: List<Item.Glyphs>, more: String) {
        val runs = items.mapNotNull { fonts.place(it.glyphs, it.fontSize, it.unitsPerEm, it.hasOutlines, it.fontSpec, it.textToDevice)?.let { run -> SvgTextRunPart(run, it.fontSpec) } }
        if (runs.isEmpty()) return
        val paint = fillAttribute(items[0].color) + alphaAttribute("opacity", items[0].alpha) + more
        if (options.text == SvgTextMode.Text) {
            // Inside a mask too: a browser draws the text of a mask as any other.
            texts.write(out, runs, paint)
            if (items[0].alpha > 0.0) writeOutlines(runs, paint, onlyLoose = true)
            return
        }
        if (items[0].alpha > 0.0) writeOutlines(runs, paint)
        if (options.text == SvgTextMode.OutlinesWithText && gray == null) texts.write(out, runs, " fill-opacity=\"0\"")
    }

    /** Fills the outlines of [runs], or with [onlyLoose] those that a font cannot hold. */
    private fun writeOutlines(runs: List<SvgTextRunPart>, paint: String, onlyLoose: Boolean = false) {
        var i = 0
        while (i < runs.size) {
            val first = runs[i].run
            val units = first.font.unitsPerEm
            val scale = first.fontSize / units
            val space = first.textToDevice.concat(KiteMatrix(scale, 0.0, 0.0, scale, 0.0, 0.0))
            val back = space.invert()
            val digits = if (units >= 500) 1 else 3
            val uses = StringBuilder()
            var next = i
            while (next < runs.size) {
                val run = runs[next].run
                if (next > i && (back == null || run.font.unitsPerEm != units || run.fontSize != first.fontSize || !run.textToDevice.turnsAs(first.textToDevice))) break
                val dx = if (next == i) 0.0 else back!!.transformX(run.textToDevice.e, run.textToDevice.f)
                val dy = if (next == i) 0.0 else back!!.transformY(run.textToDevice.e, run.textToDevice.f)
                for (glyph in run.glyphs) {
                    if (onlyLoose && run.font.holds(glyph.gid)) continue
                    val id = glyphId(run.font, glyph.gid, digits) ?: continue
                    val x = (dx + glyph.x / scale).toPlainDecimal(digits)
                    val y = (dy + glyph.y / scale).toPlainDecimal(digits)
                    uses.append("<use href=\"#").append(id).append('"')
                    if (x != "0") uses.append(" x=\"").append(x).append('"')
                    if (y != "0") uses.append(" y=\"").append(y).append('"')
                    uses.append("/>")
                }
                next++
            }
            if (uses.isNotEmpty()) out.append("<g").append(paint).append(" transform=\"").append(space.toTransform(8)).append("\">").append(uses).append("</g>\n")
            i = next
        }
    }

    /** The id of the shape of a glyph, or null for one that draws nothing. */
    private fun glyphId(font: OutlineFont, gid: Int, digits: Int): String? = glyphIds.getOrPut(font) { HashMap() }.getOrPut(gid) {
        val outline = font.outlineOf(gid)?.takeUnless { it.isEmpty() } ?: return@getOrPut null
        ids.next("g").also { defs.append("<path id=\"").append(it).append("\" d=\"").append(outline.toPathData(fractionDigits = digits)).append("\"/>\n") }
    }

    companion object {
        /** How far apart two edges are that count as one, in points. */
        private const val NEAR = 0.01
        private const val HAIRLINE = 0.5
        /** A knockout group with more parts than this is not compared part by part. */
        private const val MAX_COMPARED = 500
        private val UNIT = KiteRectangle(0.0, 0.0, 1.0, 1.0).toPath()

        private fun KiteRectangle.holds(other: KiteRectangle): Boolean =
            other.left >= left - NEAR && other.right <= right + NEAR && other.bottom >= bottom - NEAR && other.top <= top + NEAR

        private fun KiteRectangle.cutTo(clip: KiteRectangle): KiteRectangle? =
            KiteRectangle(maxOf(left, clip.left), maxOf(bottom, clip.bottom), minOf(right, clip.right), minOf(top, clip.top)).takeIf { it.right > it.left && it.top > it.bottom }

        private fun KiteRectangle.attributes(): String = " x=\"${left.n()}\" y=\"${bottom.n()}\" width=\"${width.n()}\" height=\"${height.n()}\""

        private fun KitePath.box(m: KiteMatrix): KiteRectangle? =
            bounds(m)?.let { KiteRectangle(it.minX, it.minY, it.maxX, it.maxY) }?.takeIf { (it.left + it.bottom + it.right + it.top).isFinite() }

        /** Whether the two matrices differ in where they start alone. */
        private fun KiteMatrix.turnsAs(other: KiteMatrix): Boolean {
            val near = 1e-6 * (abs(a) + abs(b) + abs(c) + abs(d))
            return abs(a - other.a) <= near && abs(b - other.b) <= near && abs(c - other.c) <= near && abs(d - other.d) <= near
        }
    }
}

internal fun KiteRectangle.toPath(): KitePath = KitePath.Builder().apply {
    moveTo(left, bottom); lineTo(right, bottom); lineTo(right, top); lineTo(left, top); close()
}.build()

/** This path under [m] when it is one rectangle with sides along the axes, else null. */
internal fun KitePath.asRectangle(m: KiteMatrix): KiteRectangle? {
    if (segments.size !in 4..6) return null
    val xs = ArrayList<Double>(5)
    val ys = ArrayList<Double>(5)
    for ((i, s) in segments.withIndex()) when (s) {
        is KitePath.Segment.MoveTo -> { if (i != 0) return null; xs.add(m.transformX(s.x, s.y)); ys.add(m.transformY(s.x, s.y)) }
        is KitePath.Segment.LineTo -> { if (i == 0) return null; xs.add(m.transformX(s.x, s.y)); ys.add(m.transformY(s.x, s.y)) }
        KitePath.Segment.Close -> if (i != segments.lastIndex) return null
        else -> return null
    }
    fun same(a: Double, b: Double) = abs(a - b) < 1e-4
    if (xs.size == 5 && same(xs[4], xs[0]) && same(ys[4], ys[0])) { xs.removeAt(4); ys.removeAt(4) }
    if (xs.size != 4) return null
    val across = same(ys[0], ys[1]) && same(xs[1], xs[2]) && same(ys[2], ys[3]) && same(xs[3], xs[0])
    val along = same(xs[0], xs[1]) && same(ys[1], ys[2]) && same(xs[2], xs[3]) && same(ys[3], ys[0])
    if (!across && !along) return null
    val box = KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
    return box.takeIf { (it.left + it.bottom + it.right + it.top).isFinite() }
}
