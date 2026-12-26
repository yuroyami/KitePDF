package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList.Item
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.PaddedGradient
import io.github.yuroyami.kitepdf.core.render.PaintedBox
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.paintBox
import io.github.yuroyami.kitepdf.core.render.pdfStrokeStyle
import io.github.yuroyami.kitepdf.core.render.toImageData
import io.github.yuroyami.kitepdf.core.render.toPaddedGradient
import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.core.text.plainLetters
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Writes a display list as the markup of a fixed page (ECMA-388, 10 to 14).
 *
 * The space of the list is points of the page, and the page has clips, opacity and masks as XPS has
 * them, so most of a list goes over one to one. What XPS cannot say becomes a picture of the area:
 * see [pixels]. Each picture draws again what is under it, so a page with very many of them becomes one
 * picture from some point on: see [MAX_REDRAWN].
 */
internal class XpsListWriter(private val draft: XpsPageDraft, private val list: KiteDisplayList, private val bounds: KiteRectangle) {
    private val pool = draft.pool

    /** Where something was drawn so far. */
    private val behind = ArrayList<KiteRectangle>()

    /** How many pixels the pictures so far painted again. */
    private var redrawn = 0.0

    /** For each mask, the box of everything that is drawn under it, so that it becomes one picture. */
    private val maskBoxes = HashMap<KiteDisplayList.Mask, KiteRectangle>()
    private val maskPictures = HashMap<KiteDisplayList.Mask, MaskPicture>()

    fun write(out: XpsMarkup) {
        findMasks(list.items)
        write(list.items, out, bounds)
    }

    private fun findMasks(items: List<Item>) {
        for (item in items) {
            if (item !is Item.Container) continue
            if (item is Item.Masked) item.box?.let { b -> maskBoxes[item.mask] = maskBoxes[item.mask]?.union(b) ?: b }
            findMasks(item.items)
        }
    }

    /** Writes [items], of which nothing shows outside [within]. */
    private fun write(items: List<Item>, out: XpsMarkup, within: KiteRectangle) {
        // Many producers open the same clip again for each thing they draw, which one canvas holds.
        var clipData: String? = null
        var clipped = XpsMarkup()
        fun closeClip() {
            val data = clipData ?: return
            if (!clipped.isEmpty) out.add("<Canvas Clip=\"").add(data).add("\">").add(clipped).add("</Canvas>")
            clipData = null
            clipped = XpsMarkup()
        }
        var i = 0
        while (i < items.size) {
            val item = items[i++]
            if (item.box == null) continue
            val enough = redrawn > MAX_REDRAWN
            if (needsPixels(item) || (enough && item is Item.Container && blends(item.items))) {
                closeClip()
                val from = i - 1
                var last = from
                var box = item.box!!
                var area = box.area
                if (enough) while (i < items.size) items[i++].box?.let { box = box.union(it) }
                if (enough) last = items.lastIndex
                // What touches goes into one picture, so that a row of shadows is not a picture of the page for each.
                while (i < items.size) {
                    val next = items[i]
                    val nextBox = next.box
                    if (nextBox != null) {
                        val both = box.union(nextBox)
                        if (!needsPixels(next) || both.area > 1.5 * (area + nextBox.area)) break
                        box = both
                        area += nextBox.area
                        last = i
                    }
                    i++
                }
                pixels(items.subList(from, last + 1), box, out)
                continue
            }
            if (item is Item.Clip) {
                val clip = simplest(item, within)
                if (clip.data == null) { closeClip(); write(clip.items, out, clip.within) }
                else {
                    if (clip.data != clipData) { closeClip(); clipData = clip.data }
                    write(clip.items, clipped, clip.within)
                }
                continue
            }
            closeClip()
            if (item is Item.Glyphs) {
                // Runs that go on where the one before ends are one line, as a producer splits a line at each kern.
                var line = lineOf(item, hidden = false)
                behind += item.box!!
                while (i < items.size) {
                    val next = items[i] as? Item.Glyphs ?: break
                    if (next.box != null) {
                        if (needsPixels(next)) break
                        val more = lineOf(next, hidden = false)
                        if (line == null) line = more else if (more != null && !line.goOnWith(more)) { glyphs(line, out); line = more }
                        behind += next.box!!
                    }
                    i++
                }
                if (line != null) glyphs(line, out)
                continue
            }
            when (item) {
                is Item.Fill -> path(out, item.path.data(TO_UNITS.concat(item.ctm), item.evenOdd), hex(item.color, item.alpha), item.alpha)
                is Item.Stroke -> stroke(item, out)
                is Item.Shade -> shade(item, out)
                is Item.Image -> image(item, out)
                is Item.Group -> group(item, out, within)
                is Item.Masked -> masked(item, out, within)
                is Item.Clip, is Item.Glyphs -> {}
            }
            if (item !is Item.Container) behind += item.box!!
        }
        closeClip()
    }

    /* What becomes pixels. */

    /**
     * Whether [mode] over [box] gives something else than Normal. A page is on white paper, where
     * Multiply and Darken change nothing while nothing else is under them.
     */
    private fun mixes(mode: KiteBlendMode, box: KiteRectangle): Boolean = when (mode) {
        KiteBlendMode.Normal -> false
        KiteBlendMode.Multiply, KiteBlendMode.Darken -> isBehind(box)
        else -> true
    }

    private fun isBehind(box: KiteRectangle): Boolean = behind.any { it.left < box.right && box.left < it.right && it.bottom < box.top && box.bottom < it.top }

    /** Whether [item] is, all of it, something that XPS cannot say where it is now. */
    private fun needsPixels(item: Item): Boolean {
        val box = item.box ?: return false
        return when (item) {
            is Item.Clip -> item.items.any { it.box != null } && item.items.all { it.box == null || needsPixels(it) }
            is Item.Group -> mixes(item.blendMode, box) || (item.knockout && item.items.size > 1) || (item.alpha < 1.0 && blends(item.items))
            is Item.Masked -> blends(item.items)
            is Item.Image -> mixes(item.blendMode, box) || item.image.kind != KiteImageData.Kind.RAW
            is Item.Shade -> mixes(item.blendMode, box) || gradientOf(item) == null
            else -> mixes(blendOf(item), box)
        }
    }

    /** Whether anything in [items] mixes with what is under it in a way of its own. */
    private fun blends(items: List<Item>): Boolean = items.any { item ->
        blendOf(item) != KiteBlendMode.Normal || (item is Item.Group && item.knockout) || (item is Item.Container && blends(item.items))
    }

    /** The blend mode of [item] itself, where a mode that gives the same as Normal for its colour is Normal. */
    private fun blendOf(item: Item): KiteBlendMode {
        fun of(mode: KiteBlendMode, color: RgbColor): KiteBlendMode = when {
            (mode == KiteBlendMode.Multiply || mode == KiteBlendMode.Darken) && color.r + color.g + color.b == 0.0 -> KiteBlendMode.Normal
            (mode == KiteBlendMode.Screen || mode == KiteBlendMode.Lighten) && color.r + color.g + color.b == 3.0 -> KiteBlendMode.Normal
            else -> mode
        }
        return when (item) {
            is Item.Fill -> of(item.blendMode, item.color)
            is Item.Stroke -> of(item.blendMode, item.color)
            is Item.Glyphs -> of(item.blendMode, item.color)
            is Item.Shade -> item.blendMode
            is Item.Image -> item.blendMode
            is Item.Group -> item.blendMode
            is Item.Clip, is Item.Masked -> KiteBlendMode.Normal
        }
    }

    /**
     * Writes [items], which follow each other, as a picture of [box]. The page is drawn there without
     * them and with them, on white paper. The picture holds what the second has and the first has
     * not, so it is clear where they change nothing.
     */
    private fun pixels(items: List<Item>, box: KiteRectangle, out: XpsMarkup) {
        val whole = wholePoints(box)
        fun drawn(last: Item, inclusive: Boolean): PaintedBox? =
            paintBox(whole, pool.pixelsPerPoint, hostOutlines = pool.hostOutlines) { canvas, toPixels ->
                canvas.fillPath(KiteRectangle(whole.left - 9, whole.bottom - 9, whole.right + 9, whole.top + 9).path(), toPixels, RgbColor.WHITE, false)
                list.drawUpTo(last, inclusive, canvas, toPixels)
            }
        for (under in behind) redrawn += 2 * (REDRAW + (under.cutTo(box)?.area ?: 0.0) * pool.pixelsPerPoint * pool.pixelsPerPoint)
        val before = drawn(items.first(), inclusive = false)
        val after = drawn(items.last(), inclusive = true)
        if (before != null && after != null) {
            val over = KiteRaster(after.raster.width, after.raster.height, IntArray(after.raster.pixels.size) { after.raster.pixels[it].let { p -> if (p == before.raster.pixels[it]) 0 else p } })
            if (over.pixels.any { it ushr 24 != 0 }) imageElement(out, over.toImageData(), after.ctm, 1.0)
        }
        fun text(item: Item) {
            if (item is Item.Glyphs && item.box != null) lineOf(item, hidden = true)?.let { glyphs(it, out) }
            if (item is Item.Container) for (i in item.items) text(i)
        }
        for (item in items) text(item)
        behind += box
    }

    /** [box] out to whole points. A viewer moves the edges of a picture onto its pixels, and these are on them already at each whole scale. */
    private fun wholePoints(box: KiteRectangle): KiteRectangle =
        KiteRectangle(floor(box.left + 1e-6), floor(box.bottom + 1e-6), ceil(box.right - 1e-6), ceil(box.top - 1e-6))

    /* What holds others. */

    /** A clip as markup, or with null for [data] when what is around it cuts as much. */
    private class SimpleClip(val data: String?, val items: List<Item>, val within: KiteRectangle)

    /** Clips to rectangles, one right in the other, are one clip to what they share. */
    private fun simplest(clip: Item.Clip, within: KiteRectangle): SimpleClip {
        var item = clip
        var cut = within
        while (true) {
            val box = rectangleOf(item.path, item.ctm)
            if (box == null) {
                // A shape of its own. The rectangles around it so far still have to cut.
                if (item !== clip && cut != within) return SimpleClip(rectangleData(cut), listOf(item), cut)
                val shape = item.path.bounds(item.ctm)
                val inner = if (shape == null) cut else cut.cutTo(KiteRectangle(shape.minX, shape.minY, shape.maxX, shape.maxY)) ?: cut
                return SimpleClip(item.path.data(TO_UNITS.concat(item.ctm), item.evenOdd), item.items, inner)
            }
            // The box of the item is not null, so something is left.
            cut = cut.cutTo(box) ?: return SimpleClip(null, emptyList(), cut)
            val only = item.items.singleOrNull() as? Item.Clip ?: break
            if (only.box == null || needsPixels(only)) break
            item = only
        }
        return SimpleClip(if (cut == within) null else rectangleData(cut), item.items, cut)
    }

    private fun group(group: Item.Group, out: XpsMarkup, within: KiteRectangle) {
        // A group ends at its box, as the layer does that holds it.
        val box = rectangleOf(group.bbox.path(), group.ctm)
        val inner = box?.let { within.cutTo(it) } ?: within
        val content = XpsMarkup()
        write(group.items, content, inner)
        if (content.isEmpty) return
        val opacity = if (group.alpha < 1.0) " Opacity=\"${group.alpha.coerceAtLeast(0.0).toPlainDecimal(4)}\"" else ""
        val clip = if (inner == within) "" else " Clip=\"${rectangleData(inner)}\""
        if (opacity.isEmpty() && clip.isEmpty()) out.add(content) else out.add("<Canvas$opacity$clip>").add(content).add("</Canvas>")
    }

    /** A mask as a picture: only its alpha counts. Null when it hides all or nothing, which [hides] tells. */
    private class MaskPicture(val image: XpsImage?, val box: KiteRectangle, val hides: Boolean)

    /** An opacity mask takes the alpha of a brush (ECMA-388, 14.5), so one that reads colour becomes a picture with that alpha. */
    private fun masked(item: Item.Masked, out: XpsMarkup, within: KiteRectangle) {
        val mask = maskPictures.getOrPut(item.mask) { picture(item.mask, wholePoints(maskBoxes.getValue(item.mask))) }
        if (mask.hides) return
        val content = XpsMarkup()
        write(item.items, content, within)
        if (content.isEmpty) return
        val image = mask.image
        if (image == null) { out.add(content); return }
        draft.images += image
        out.add("<Canvas><Canvas.OpacityMask>").add(imageBrush(image, mask.box.inUnits().let { viewport(it.left, it.bottom, it.width, it.height) }, null)).add("</Canvas.OpacityMask>").add(content).add("</Canvas>")
    }

    private fun picture(mask: KiteDisplayList.Mask, box: KiteRectangle): MaskPicture {
        val painted = paintBox(box, pool.pixelsPerPoint, hostOutlines = pool.hostOutlines) { canvas, toPixels ->
            canvas.applySoftMask(
                mask.kind, mask.bbox, toPixels.concat(mask.ctm), mask.transfer,
                render = { canvas.fillPath(box.path(), toPixels, RgbColor.WHITE, false) },
            ) { target -> for (i in mask.items) i.drawOn(target, toPixels) }
        } ?: return MaskPicture(null, box, hides = true)
        val pixels = painted.raster.pixels
        if (pixels.all { it ushr 24 == 0 }) return MaskPicture(null, box, hides = true)
        if (pixels.all { it ushr 24 == 255 }) return MaskPicture(null, box, hides = false)
        // The colour is all the same, so the file is small.
        val white = KiteRaster(painted.raster.width, painted.raster.height, IntArray(pixels.size) { pixels[it] or 0xFFFFFF })
        val m = painted.ctm
        return MaskPicture(pool.use(white.toImageData()), KiteRectangle(m.e, m.f + m.d, m.e + m.a, m.f), hides = false)
    }

    /* What draws. */

    private fun path(out: XpsMarkup, data: String, fill: String, alpha: Double) {
        if (data.isEmpty() || alpha <= 0.0) return
        out.add("<Path Data=\"").add(data).add("\" Fill=\"").add(fill).add("\"/>")
    }

    private fun stroke(s: Item.Stroke, out: XpsMarkup) {
        if (s.alpha <= 0.0) return
        val scale = sqrt(abs(s.ctm.a * s.ctm.d - s.ctm.b * s.ctm.c))
        // A width of 0 draws nothing in XPS, and the thinnest line there is on a canvas.
        val width = if (s.lineWidth > 0.0) s.lineWidth else HAIRLINE / scale
        val dashes = s.dashArray?.takeIf { d -> d.any { it > 0.0 } && d.all { it >= 0.0 && it.isFinite() } }
        if (s.lineJoin == 0 && width * scale > 0.3 && passesMiterLimit(s.path, s.miterLimit)) {
            // XPS cuts the point of a sharp corner at the limit, where a canvas takes all of it off (ECMA-388, 18.6.8).
            val outline = s.path.strokeOutline(pdfStrokeStyle(width, s.lineCap, 0, s.miterLimit, dashes, s.dashPhase), 0.02 / scale)
            return path(out, outline.data(TO_UNITS.concat(s.ctm), evenOdd = false), hex(s.color, s.alpha), s.alpha)
        }
        val ctm = TO_UNITS.concat(s.ctm)
        // The pen is round only under a matrix that keeps angles. Else the matrix goes along, without its size, for the digits.
        val keeps = ctm.keepsAngles
        val size = ctm.reach
        val data = s.path.data(if (keeps) ctm else KiteMatrix.scaling(size, size), evenOdd = true)
        if (data.isEmpty()) return
        out.add("<Path Data=\"").add(data).add("\" Stroke=\"").add(hex(s.color, s.alpha))
            .add("\" StrokeThickness=\"").add((width * size).toPlainDecimal(5)).add("\"")
        val cap = when (s.lineCap) { 1 -> "Round"; 2 -> "Square"; else -> null }
        if (cap != null) out.add(" StrokeStartLineCap=\"$cap\" StrokeEndLineCap=\"$cap\"")
        when (s.lineJoin) {
            1 -> out.add(" StrokeLineJoin=\"Round\"")
            2 -> out.add(" StrokeLineJoin=\"Bevel\"")
            else -> if (s.miterLimit != 10.0) out.add(" StrokeMiterLimit=\"").add(s.miterLimit.coerceAtLeast(1.0).toPlainDecimal(4)).add("\"")
        }
        if (dashes != null) {
            out.add(" StrokeDashArray=\"").add(XpsPageScope.dashMarkup(dashes, width)).add("\"")
            if (s.dashPhase != 0.0) out.add(" StrokeDashOffset=\"").add((s.dashPhase / width).toPlainDecimal(5)).add("\"")
            if (cap != null) out.add(" StrokeDashCap=\"$cap\"")
        }
        if (!keeps) out.add(" RenderTransform=\"").add(ctm.concat(KiteMatrix.scaling(1 / size, 1 / size)).markup()).add("\"")
        out.add("/>")
    }

    private fun gradientOf(s: Item.Shade): PaddedGradient? {
        val box = s.box ?: return null
        val back = s.ctm.invert() ?: return null
        val cover = box.path().bounds(back) ?: return null
        return s.shading.toPaddedGradient(KiteRectangle(cover.minX, cover.minY, cover.maxX, cover.maxY))
    }

    private fun shade(s: Item.Shade, out: XpsMarkup) {
        val gradient = gradientOf(s) ?: return
        if (s.alpha <= 0.0) return
        val ctm = TO_UNITS.concat(s.ctm)
        val data = s.clipPath?.data(ctm, evenOdd = false) ?: rectangleData(s.box!!)
        if (data.isEmpty()) return
        // The box of the shading cuts it too. The box of the item is in it already when it stands straight.
        val cut = s.shading.bbox?.takeIf { s.clipPath != null || rectangleOf(it.path(), s.ctm) == null }?.path()?.data(ctm, evenOdd = false)
        if (cut != null) out.add("<Canvas Clip=\"").add(cut).add("\">")
        out.add("<Path Data=\"").add(data).add("\"")
        if (s.alpha < 1.0) out.add(" Opacity=\"").add(s.alpha.toPlainDecimal(4)).add("\"")
        gradient.region?.let { out.add(" Clip=\"").add(it.data(ctm, evenOdd = true)).add("\"") }
        fun point(m: KiteMatrix, x: Double, y: Double) = "${num(m.transformX(x, y))},${num(m.transformY(x, y))}"
        val common = " MappingMode=\"Absolute\" SpreadMethod=\"Pad\" ColorInterpolationMode=\"SRgbLinearInterpolation\""
        val (tag, own) = when (gradient) {
            is PaddedGradient.Linear -> {
                // An affine map of a linear gradient is one too, across the lines of one colour. So it needs no transform,
                // which some readers leave out.
                val vx = gradient.x1 - gradient.x0
                val vy = gradient.y1 - gradient.y0
                val back = ctm.invert() ?: KiteMatrix.IDENTITY
                val wx = (back.a * vx + back.b * vy) / (vx * vx + vy * vy)
                val wy = (back.c * vx + back.d * vy) / (vx * vx + vy * vy)
                val x = ctm.transformX(gradient.x0, gradient.y0)
                val y = ctm.transformY(gradient.x0, gradient.y0)
                val square = wx * wx + wy * wy
                "LinearGradientBrush" to " StartPoint=\"${num(x)},${num(y)}\" EndPoint=\"${num(x + wx / square)},${num(y + wy / square)}\""
            }
            is PaddedGradient.Radial -> {
                val straight = abs(ctm.b) + abs(ctm.c) <= 1e-6 * ctm.reach
                val size = ctm.reach
                val place = if (straight || ctm.keepsAngles) ctm else KiteMatrix.scaling(size, size)
                val transform = if (place === ctm) "" else " Transform=\"${ctm.concat(KiteMatrix.scaling(1 / size, 1 / size)).markup()}\""
                val rx = num(gradient.radius * if (straight) abs(ctm.a) else size)
                val ry = num(gradient.radius * if (straight) abs(ctm.d) else size)
                "RadialGradientBrush" to " Center=\"${point(place, gradient.centerX, gradient.centerY)}\" GradientOrigin=\"${point(place, gradient.focusX, gradient.focusY)}\" RadiusX=\"$rx\" RadiusY=\"$ry\"$transform"
            }
        }
        out.add("><Path.Fill><$tag$own$common><$tag.GradientStops>")
        val stops = gradient.stops
        for (i in stops.offsets.indices) out.add("<GradientStop Color=\"").add(hex(stops.colors[i])).add("\" Offset=\"").add(stops.offsets[i].toPlainDecimal(6)).add("\"/>")
        out.add("</$tag.GradientStops></$tag></Path.Fill></Path>")
        if (cut != null) out.add("</Canvas>")
    }

    private fun image(item: Item.Image, out: XpsMarkup) = imageElement(out, item.image, item.ctm, item.alpha)

    /** An image has its first row at v = 1 of the unit square that [ctm] maps. */
    private fun imageElement(out: XpsMarkup, data: KiteImageData, ctm: KiteMatrix, alpha: Double) {
        if (alpha <= 0.0) return
        val m = TO_UNITS.concat(ctm).concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 1.0))
        val w = hypot(m.a, m.b)
        val h = hypot(m.c, m.d)
        // Thinner than a coordinate can say.
        if (w < 0.002 || h < 0.002) return
        val image = pool.use(crisp(data, max(w / data.width, h / data.height) / UNITS_PER_POINT)) ?: return
        draft.images += image
        val slack = 1e-6 * (w + h)
        val straight = m.a > 0 && m.d > 0 && abs(m.b) <= slack && abs(m.c) <= slack
        out.add("<Path Data=\"").add(UNIT.data(m, evenOdd = true)).add("\"")
        if (alpha < 1.0) out.add(" Opacity=\"").add(alpha.toPlainDecimal(4)).add("\"")
        out.add("><Path.Fill>")
        out.add(
            if (straight) imageBrush(image, viewport(m.e, m.f, w, h), null)
            else imageBrush(image, viewport(0.0, 0.0, w, h), m.concat(KiteMatrix.scaling(1 / w, 1 / h))),
        )
        out.add("</Path.Fill></Path>")
    }

    /**
     * [data] with more pixels when one of its own covers [size] points and has to keep its edges.
     * A reader of XPS smooths what it enlarges, and a tiny picture then becomes a blur.
     */
    private fun crisp(data: KiteImageData, size: Double): KiteImageData {
        if (data.interpolate || size <= 2.0) return data
        val k = minOf(ceil(size * 4), 32.0, floor(sqrt(4e6 / data.width / data.height)))
        if (k < 3.0) return data
        val w = data.width.toDouble()
        val h = data.height.toDouble()
        // The canvas keeps the edges of an image that it draws at more than twice its size.
        return paintBox(KiteRectangle(0.0, 0.0, w, h), k) { canvas, toPixels ->
            canvas.drawImage(data, toPixels.concat(KiteMatrix(w, 0.0, 0.0, -h, 0.0, h)), 1.0)
        }?.raster?.toImageData() ?: data
    }

    /** The place of a picture. It has more decimals than a path, or a viewer finds an edge just past a pixel and makes the picture one pixel larger. */
    private fun viewport(vararg sides: Double): String = sides.joinToString(",") { it.toPlainDecimal(6) }

    private fun imageBrush(image: XpsImage, viewport: String, transform: KiteMatrix?): String =
        "<ImageBrush ImageSource=\"${partUri(image.part)}\" Viewbox=\"0,0,${num(image.width * image.unitX)},${num(image.height * image.unitY)}\"" +
            " Viewport=\"$viewport\" ViewboxUnits=\"Absolute\" ViewportUnits=\"Absolute\"" + (transform?.let { " Transform=\"${it.markup()}\"" } ?: "") + "/>"

    /* Text. */

    /** One glyph of a line by its place in it, in hundredths of the font size, from left to right. [NO_GLYPH] is a gap between words. */
    private class Placed(val gid: Int, val text: String, val pen: Double, val advance: Double, val x: Double, val y: Double)

    /** A line of glyphs in one font, one size and one colour. [matrix] goes from units along the line to the page, without a size. */
    private class Line(val font: XpsOutlinePart, val em: Double, val matrix: KiteMatrix, val fill: String, val opacity: String, val glyphs: ArrayList<Placed>) {
        val end: Double get() = glyphs.last().let { it.pen + it.advance }

        /** Whether it draws nothing and is there for a search. */
        val isHidden: Boolean get() = fill.length == 9 && fill.startsWith("#00")

        /** Takes [next] in when it goes on where this line ends, or ends where it starts, as a line of right-to-left words does. */
        fun goOnWith(next: Line): Boolean {
            if (next.font !== font || next.fill != fill || opacity.isNotEmpty() || next.opacity.isNotEmpty() || abs(next.em - em) > 1e-4 * em) return false
            if (abs(next.matrix.a - matrix.a) > 1e-5 || abs(next.matrix.b - matrix.b) > 1e-5 || abs(next.matrix.c - matrix.c) > 1e-5 || abs(next.matrix.d - matrix.d) > 1e-5) return false
            // What shows through would show twice where two glyphs overlap.
            if (fill.length == 9 && !isHidden) return false
            val back = matrix.invert() ?: return false
            val dx = back.transformX(next.matrix.e, next.matrix.f) / em * 100
            val dy = back.transformY(next.matrix.e, next.matrix.f) / em * 100
            if (abs(dy) > 0.2) return false
            val moved = next.glyphs.map { g -> Placed(g.gid, g.text, g.pen + dx, g.advance, g.x + dx, g.y) }
            when {
                dx - end in -25.0..150.0 -> glyphs += moved
                glyphs[0].pen - next.end - dx in -25.0..150.0 -> glyphs.addAll(0, moved)
                else -> return false
            }
            return true
        }
    }

    /** The run of [item] as a line, or null when it has no place. A [hidden] one draws nothing and is there for a search. */
    private fun lineOf(item: Item.Glyphs, hidden: Boolean): Line? {
        if (item.alpha <= 0.0 && !hidden) return null
        val run = pool.outlineFonts.place(item.glyphs, item.fontSize, item.unitsPerEm, item.hasOutlines, item.fontSpec, item.textToDevice) ?: return null
        val texts = run.glyphs.map { plainText(plainLetters(run.font.textOf(it.gid))) }
        // From the space of an element, where y runs down, to the page.
        val m = TO_UNITS.concat(run.textToDevice).concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 0.0))
        val k = sqrt(abs(m.a * m.d - m.b * m.c))
        if (!(k > 0.0)) return null
        val percent = 100.0 / run.fontSize
        var pen = 0.0
        val placed = run.glyphs.mapIndexedTo(ArrayList()) { i, g ->
            Placed(g.gid, texts[i], pen, g.advance * percent, g.x * percent, g.y * percent).also { pen += it.advance }
        }
        val fill = if (hidden) hex(item.color, 0.0) else if (item.glyphs.size == 1) hex(item.color, item.alpha) else hex(item.color)
        // Glyphs that overlap show through each other when each has an alpha of its own.
        val opacity = if (!hidden && item.alpha < 1.0 && item.glyphs.size > 1) " Opacity=\"${item.alpha.toPlainDecimal(4)}\"" else ""
        return Line(pool.part(run.font), run.fontSize * k, m.concat(KiteMatrix.scaling(1 / k, 1 / k)), fill, opacity, placed)
    }

    /**
     * [line] with a gap where two words stand apart without a space, as TeX sets them. A line that is
     * spaced out all along has none.
     */
    private fun withGaps(line: Line): List<Placed> {
        val glyphs = line.glyphs
        val apart = BooleanArray(glyphs.size) { i ->
            if (i == 0) return@BooleanArray false
            val a = glyphs[i - 1]
            val b = glyphs[i]
            val gap = b.x - a.x - line.font.advanceOf(a.gid)
            gap > 18.0 && !a.text.endsWith(' ') && !b.text.startsWith(' ') && a.text.isNotEmpty() && b.text.isNotEmpty()
        }
        val many = apart.count { it }
        if (many == 0 || (glyphs.size > 4 && many > glyphs.size / 2)) return glyphs
        val out = ArrayList<Placed>(glyphs.size + many)
        glyphs.forEachIndexed { i, g ->
            if (apart[i]) out += Placed(NO_GLYPH, " ", g.pen, 0.0, g.x, 0.0)
            out += g
        }
        return out
    }

    private fun glyphs(line: Line, out: XpsMarkup) {
        val part = line.font
        val em = line.em
        val m = line.matrix
        draft.fonts += part
        loose(line, out)
        val straight = abs(m.a - 1) <= 1e-6 && abs(m.d - 1) <= 1e-6 && abs(m.b) <= 1e-6 && abs(m.c) <= 1e-6
        val matrix = if (straight) null else m.markup()
        for ((rtl, all) in directions(withGaps(line))) {
            val glyphs = ArrayList<Placed>(all.size)
            var gap = false
            for (g in all) {
                if (g.gid == NO_GLYPH) {
                    // The space goes to the glyph after it. MuPDF knows only the last character of a glyph,
                    // so a space at the end of a word would cost the word a letter there.
                    gap = true
                } else {
                    glyphs += if (gap) Placed(g.gid, " " + g.text, g.pen, g.advance, g.x, g.y) else g
                    gap = false
                }
            }
            if (glyphs.all { it.text.isBlank() && part.font.outlineOf(it.gid) == null }) continue
            val first = glyphs[0]
            val start = if (rtl) first.pen + first.advance else first.pen
            val run = glyphs.mapIndexed { i, g ->
                // The next origin, wherever a kern puts it. A right-to-left run counts to the left.
                val next = glyphs.getOrNull(i + 1)
                if (rtl) {
                    val at = start - g.pen - g.advance
                    // The glyph ends where its natural width ends, not where the next one starts (ECMA-388, 12.1.6.2).
                    XpsRunGlyph(g.gid, g.text, at, next?.let { start - it.pen - it.advance } ?: (at + g.advance), g.pen + g.advance - part.advanceOf(g.gid) - g.x, g.y)
                } else XpsRunGlyph(g.gid, g.text, g.pen - start, (next?.pen ?: (g.pen + g.advance)) - start, g.x - g.pen, g.y)
            }
            val x = start / 100.0 * em
            out.add("<Glyphs OriginX=\"").add(num(x + if (straight) m.e else 0.0)).add("\" OriginY=\"").add(num(if (straight) m.f else 0.0))
                .add("\" FontRenderingEmSize=\"").add(em.toPlainDecimal(4)).add("\" FontUri=\"").later { partUri(part.part) }.add("\"")
            out.add(runAttributes(part, run, bold = false, sideways = false))
            if (rtl) out.add(" BidiLevel=\"1\"")
            out.add(" Fill=\"").add(line.fill).add("\"").add(line.opacity)
            if (matrix != null) out.add(" RenderTransform=\"").add(matrix).add("\"")
            out.add("/>")
        }
    }

    /** The glyphs of [line] that its font cannot hold, as paths. */
    private fun loose(line: Line, out: XpsMarkup) {
        if (line.isHidden) return
        val font = line.font.font
        val percent = line.em / 100
        val scale = line.em / font.unitsPerEm
        for (g in line.glyphs) {
            if (g.gid == NO_GLYPH || font.holds(g.gid)) continue
            // The space of a line has y down, and that of an outline y up.
            val data = font.outlineOf(g.gid)?.data(line.matrix.concat(KiteMatrix(scale, 0.0, 0.0, -scale, g.x * percent, -g.y * percent)), evenOdd = false)
            if (data.isNullOrEmpty()) continue
            out.add("<Path Data=\"").add(data).add("\" Fill=\"").add(line.fill).add("\"").add(line.opacity).add("/>")
        }
    }

    /**
     * The glyphs of a line in the order that they read, in pieces of one direction. A canvas gets
     * them from left to right, whatever the script, and an element of XPS holds the text as it reads.
     */
    private fun directions(line: List<Placed>): List<Pair<Boolean, List<Placed>>> {
        val visual = StringBuilder()
        val glyphOf = ArrayList<Int>()
        line.forEachIndexed { i, g -> visual.append(g.text); repeat(g.text.length) { glyphOf += i } }
        val (order, levels) = Bidi.logicalOrder(visual) ?: return listOf(false to line)
        val out = ArrayList<Pair<Boolean, ArrayList<Placed>>>()
        val done = BooleanArray(line.size)
        for (char in order) {
            val i = glyphOf[char]
            if (done[i]) continue
            done[i] = true
            val rtl = levels[char] % 2 == 1
            if (out.lastOrNull()?.first != rtl) out += rtl to ArrayList()
            out.last().second += line[i]
        }
        // A glyph without text, such as the second half of a letter, draws on its own.
        val left = line.indices.filter { !done[it] }.map { line[it] }
        if (left.isNotEmpty()) out += false to ArrayList(left)
        return out
    }

    private companion object {
        const val NO_GLYPH = -1

        /** The pixels after which the rest of a page becomes one picture. That is a few seconds of work. */
        const val MAX_REDRAWN = 1e8

        /** What it costs to look at something that is not in a picture, in pixels. */
        const val REDRAW = 50.0

        /** The width of the thinnest line, in points: a pixel at 144 to the inch. */
        const val HAIRLINE = 0.5
        val UNIT: KitePath = KitePath.Builder().apply { rectangle(0.0, 0.0, 1.0, 1.0) }.build()
    }
}

private val KiteRectangle.area: Double get() = width * height

private fun KiteRectangle.path(): KitePath = KitePath.Builder().apply { rectangle(left, bottom, right - left, top - bottom) }.build()

/** What this box shares with [other], or null when that is nothing. */
private fun KiteRectangle.cutTo(other: KiteRectangle): KiteRectangle? {
    val cut = KiteRectangle(maxOf(left, other.left), maxOf(bottom, other.bottom), minOf(right, other.right), minOf(top, other.top))
    return cut.takeIf { it.right > it.left && it.top > it.bottom }
}

/** The geometry of a box in points. */
internal fun rectangleData(box: KiteRectangle): String = box.path().toDataInUnits()

private fun KitePath.toDataInUnits(): String = data(TO_UNITS, evenOdd = true)

/** The rectangle that [path] is under [ctm], or null when it is another shape or stands at an angle. */
internal fun rectangleOf(path: KitePath, ctm: KiteMatrix): KiteRectangle? {
    val xs = ArrayList<Double>(5)
    val ys = ArrayList<Double>(5)
    for ((i, s) in path.segments.withIndex()) when (s) {
        is KitePath.Segment.MoveTo -> if (i == 0) { xs += ctm.transformX(s.x, s.y); ys += ctm.transformY(s.x, s.y) } else if (i != path.segments.lastIndex) return null
        is KitePath.Segment.LineTo -> { xs += ctm.transformX(s.x, s.y); ys += ctm.transformY(s.x, s.y) }
        KitePath.Segment.Close -> {}
        else -> return null
    }
    fun same(a: Double, b: Double) = abs(a - b) < 1e-6
    if (xs.size == 5) { if (!same(xs[0], xs[4]) || !same(ys[0], ys[4])) return null } else if (xs.size != 4) return null
    val across = same(ys[0], ys[1]) && same(xs[1], xs[2]) && same(ys[2], ys[3]) && same(xs[3], xs[0])
    val down = same(xs[0], xs[1]) && same(ys[1], ys[2]) && same(xs[2], xs[3]) && same(ys[3], ys[0])
    if (!across && !down) return null
    return KiteRectangle(minOf(xs[0], xs[2]), minOf(ys[0], ys[2]), maxOf(xs[0], xs[2]), maxOf(ys[0], ys[2]))
}

/** Whether [path] has a corner so sharp that its miter is longer than [limit] line widths (ISO 32000-1, 8.4.3.5). */
internal fun passesMiterLimit(path: KitePath, limit: Double): Boolean {
    var x = 0.0; var y = 0.0
    var startX = 0.0; var startY = 0.0
    var first: DoubleArray? = null
    var last: DoubleArray? = null
    fun direction(dx: Double, dy: Double): DoubleArray? = hypot(dx, dy).let { if (it > 1e-9) doubleArrayOf(dx / it, dy / it) else null }
    fun sharp(a: DoubleArray?, b: DoubleArray?): Boolean {
        if (a == null || b == null) return false
        // The miter is 1 / sin(angle / 2) line widths long, and that sine is the cosine of half the turn.
        val half = sqrt(((1.0 + a[0] * b[0] + a[1] * b[1]) / 2.0).coerceAtLeast(0.0))
        return half * limit < 1.0
    }
    /** Goes on to ([toX], [toY]), leaving along [out] and arriving along [arrive]. True at a sharp corner. */
    fun step(toX: Double, toY: Double, out: DoubleArray?, arrive: DoubleArray?): Boolean {
        val corner = sharp(last, out)
        if (first == null) first = out
        if (arrive != null) last = arrive
        x = toX; y = toY
        return corner
    }
    for (s in path.segments) {
        val corner = when (s) {
            is KitePath.Segment.MoveTo -> { x = s.x; y = s.y; startX = x; startY = y; first = null; last = null; false }
            is KitePath.Segment.LineTo -> direction(s.x - x, s.y - y).let { step(s.x, s.y, it, it) }
            is KitePath.Segment.QuadTo -> step(
                s.x2, s.y2, direction(s.x1 - x, s.y1 - y) ?: direction(s.x2 - x, s.y2 - y), direction(s.x2 - s.x1, s.y2 - s.y1) ?: direction(s.x2 - x, s.y2 - y),
            )
            is KitePath.Segment.CurveTo -> step(
                s.x3, s.y3,
                direction(s.x1 - x, s.y1 - y) ?: direction(s.x2 - x, s.y2 - y) ?: direction(s.x3 - x, s.y3 - y),
                direction(s.x3 - s.x2, s.y3 - s.y2) ?: direction(s.x3 - s.x1, s.y3 - s.y1) ?: direction(s.x3 - x, s.y3 - y),
            )
            KitePath.Segment.Close -> {
                val back = direction(startX - x, startY - y)
                val closing = step(startX, startY, back, back)
                val joined = sharp(last, first)
                first = null; last = null
                closing || joined
            }
        }
        if (corner) return true
    }
    return false
}
