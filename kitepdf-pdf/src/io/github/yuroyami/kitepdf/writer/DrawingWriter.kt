package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.OutlineFont
import io.github.yuroyami.kitepdf.core.font.OutlineRun
import io.github.yuroyami.kitepdf.core.font.PlacedGlyph
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList.Item
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.paintBox
import io.github.yuroyami.kitepdf.core.render.toImageData
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Writes the items of a display list as one content stream, with the resources it names.
 *
 * Everything is written in the space of the list, points with y down, so a matrix goes into the
 * coordinates and not into the file. Only what a matrix bends, the pen of a stroke and a gradient,
 * and an image take a `cm`, always inside `q` and `Q`. The matrix of a soft mask is the one that
 * holds when `gs` sets it (ISO 32000-1, 11.6.5.2), so that is the space of the list too, and a form
 * needs no matrix of its own.
 *
 * @param digits the decimals of a coordinate.
 * @param bounds what can show, so that a clip around all of it is left out.
 * @param gray writes each colour as the grey of its CSS luminance, for [DrawingMasks].
 * @param logicalText whether a glyph of several letters has them in reading order, as in every format
 *   but PDF, whose own texts are in the order of the page already.
 * @param inKnockout whether the content is that of a knockout group, where each group inside is one element
 *   (11.4.6), so none may come apart.
 * @param inForm a form starts with the state that its caller happens to have (8.10.1), so nothing is
 *   known of it but what a transparency group resets (11.6.6).
 */
internal class DrawingWriter(
    private val pool: DrawingPool,
    private val digits: Int,
    private val bounds: KiteRectangle,
    private val gray: Boolean,
    private val logicalText: Boolean,
    private val inKnockout: Boolean = false,
    inForm: Boolean,
) {
    private val out = ByteArrayBuilder(1024)
    private val paths = DrawingPaths(out, digits)

    /** What the state of the reader is. Null is not known. */
    private data class State(
        val fill: String? = null, val stroke: String? = null,
        val width: String? = null, val cap: String? = null, val join: String? = null, val miter: String? = null, val dash: String? = null,
        val fillAlpha: Double = 1.0, val strokeAlpha: Double = 1.0, val blend: KiteBlendMode = KiteBlendMode.Normal, val mask: PdfReference? = null,
        val font: String? = null, val spacing: String? = null, val rise: String? = null,
    )

    private var state = if (inForm) State() else State("0 g", "0 G", "1", "0", "0", "10", "[] 0", spacing = "0", rise = "0")
    private val saved = ArrayList<State>()

    /** The alpha and the blend mode of a group of one paint, which that paint takes over. */
    private class Over(val alpha: Double, val blend: KiteBlendMode?)

    fun toByteArray(): ByteArray { endText(); return out.toByteArray() }

    /** Whether something here is not simply painted over what is there. */
    var hasTransparency: Boolean = false
        private set

    /* Resources (7.8.3). */

    private val named = LinkedHashMap<String, LinkedHashMap<String, PdfObject>>()
    private val names = HashMap<Any, String>()

    private fun name(category: String, prefix: String, value: PdfObject): String = names.getOrPut(category to value) {
        val entries = named.getOrPut(category) { LinkedHashMap() }
        "$prefix${entries.size + 1}".also { entries[it] = value }
    }

    fun resources(): PdfDictionary = PdfDictionary(named.mapValuesTo(LinkedHashMap()) { PdfDictionary(it.value) })

    /* Operators. */

    private fun write(s: String) { out.appendAscii(s) }
    private fun line(s: String) { out.appendAscii(s); out.appendAscii("\n") }

    private fun save() { endText(); saved.add(state); line("q") }
    private fun restore() { endText(); state = saved.removeAt(saved.lastIndex); line("Q") }

    private fun matrix(m: KiteMatrix) = line("${m.a.precise()} ${m.b.precise()} ${m.c.precise()} ${m.d.precise()} ${m.e.short(digits + 1)} ${m.f.short(digits + 1)} cm")

    /** The compositing of the next paint (11.6.4), set through a graphics state resource where it changes. */
    private fun composite(alpha: Double, blend: KiteBlendMode, stroke: Boolean = false, mask: PdfReference? = state.mask) {
        val a = (if (alpha.isFinite()) alpha.coerceIn(0.0, 1.0) else 1.0).rounded(4)
        val entries = LinkedHashMap<String, PdfObject>()
        if (stroke) { if (a != state.strokeAlpha) entries["CA"] = pdfNumber(a) } else if (a != state.fillAlpha) entries["ca"] = pdfNumber(a)
        if (blend != state.blend) {
            // PDF has no mode that adds two layers (ISO 32000-1, 11.3.5), so such a paint is a plain one.
            entries["BM"] = PdfName((if (blend == KiteBlendMode.Plus) KiteBlendMode.Normal else blend).name)
        }
        if (mask != null && mask != state.mask) entries["SMask"] = mask
        if (entries.isEmpty()) return
        hasTransparency = true
        state = state.copy(
            fillAlpha = if (stroke) state.fillAlpha else a, strokeAlpha = if (stroke) a else state.strokeAlpha, blend = blend, mask = mask,
        )
        line("/${name("ExtGState", "G", PdfDictionary(entries))} gs")
    }

    private fun color(c: RgbColor, stroke: Boolean) {
        val seen = if (gray) DrawingMasks.grayOf(c) else c
        fun level(v: Double) = (if (v.isFinite()) v.coerceIn(0.0, 1.0) else 0.0).short(4)
        val r = level(seen.r); val g = level(seen.g); val b = level(seen.b)
        val set = if (r == g && g == b) (if (stroke) "$r G" else "$r g") else if (stroke) "$r $g $b RG" else "$r $g $b rg"
        if (set == (if (stroke) state.stroke else state.fill)) return
        state = if (stroke) state.copy(stroke = set) else state.copy(fill = set)
        line(set)
    }

    /* The tree. */

    fun items(items: List<Item>) = items(items, null)

    /** Covers all that can show with [color]. */
    fun paper(color: RgbColor) {
        save()
        color(color, stroke = false)
        if (paths.write(rectangle(bounds), KiteMatrix.IDENTITY, PathUse.Fill)) line("f")
        restore()
    }

    private fun items(items: List<Item>, over: Over?) {
        var i = 0
        while (i < items.size) {
            val item = items[i++]
            if (!shows(item)) continue
            when (item) {
                is Item.Fill -> {
                    // A fill and the stroke of the same path are one operator, when neither shows through the other.
                    val stroke = items.getOrNull(i) as? Item.Stroke
                    if (over == null && !inKnockout && stroke != null && shows(stroke) && isOutlineOf(stroke, item)) { i++; fillAndStroke(item, stroke) } else fill(item, over)
                }
                is Item.Stroke -> stroke(item, over)
                is Item.Shade -> shade(item, over)
                is Item.Glyphs -> {
                    // A column comes glyph by glyph, because each has a place of its own.
                    val column = ArrayList<Item.Glyphs>().apply { add(item) }
                    while (i < items.size && (items[i] as? Item.Glyphs)?.let { it.isBelow(column.last()) } == true) column += items[i++] as Item.Glyphs
                    val alone = column.size == 1 && item.glyphs.singleOrNull()?.let { standsInColumn(it.text) } == true
                    val like = if (alone) lastColumn ?: nextColumn(items, i) else null
                    glyphs(item, over, column, isColumn = like != null && item.textToDevice.turnsAs(like))
                }
                is Item.Image -> image(item, over)
                is Item.Clip -> {
                    // A page clips again and again to one path, once for each thing that it draws.
                    val same = ArrayList<Item>().apply { add(item) }
                    while (i < items.size && (items[i] as? Item.Clip)?.let { it.path == item.path && it.ctm == item.ctm && it.evenOdd == item.evenOdd } == true) same += items[i++]
                    clipped(item.path, item.ctm, item.evenOdd) { for (one in same) items((one as Item.Clip).items, over) }
                }
                is Item.Group -> group(item, alone = false)
                is Item.Masked -> {
                    val same = ArrayList<Item>().apply { add(item) }
                    while (i < items.size && (items[i] as? Item.Masked)?.mask === item.mask) same += items[i++]
                    if (pool.isDeep) {
                        pixels(same, bounds, 1.0, KiteBlendMode.Normal)
                        continue
                    }
                    val mask = pool.mask(item.mask, digits, bounds)
                    save()
                    composite(state.fillAlpha, state.blend, mask = mask)
                    for (one in same) if (shows(one)) asOne((one as Item.Masked).items)
                    restore()
                }
            }
        }
    }

    /** Whether anything of [item] can be seen, or read: a space paints nothing and is a part of the text. */
    private fun shows(item: Item): Boolean = when (item) {
        is Item.Glyphs -> item.box != null || (item.glyphs.none { it.outline != null } && item.hasOutlines && item.glyphs.any { it.text.isNotEmpty() })
        is Item.Clip -> !item.path.isEmpty() && item.path.bounds(item.ctm)?.let { (it.minX + it.minY + it.maxX + it.maxY).isFinite() } == true && item.items.any(::shows)
        is Item.Container -> item.items.any(::shows)
        else -> item.box != null
    }

    /** The one paint that [items] come to, through the clips around it, or null when there are more. */
    private fun soleLeaf(items: List<Item>): Item? {
        val item = items.filter(::shows).singleOrNull() ?: return null
        return when (item) {
            is Item.Clip -> soleLeaf(item.items)
            is Item.Container -> null
            else -> item
        }
    }

    /** [items] under a soft mask, which applies to what they come to and not to each of them. */
    private fun asOne(items: List<Item>) {
        if (soleLeaf(items) != null) return items(items, null)
        val only = items.filter(::shows).singleOrNull()
        if (only is Item.Group) return group(only, alone = true)
        form(items, bounds, isolated = !blends(items), knockout = false, 1.0, KiteBlendMode.Normal)
    }

    /**
     * A transparency group (11.4). [alone] keeps it a group of the file even where its paints could
     * stand by themselves.
     */
    private fun group(group: Item.Group, alone: Boolean) {
        val box = boxUnder(group.bbox, group.ctm)?.cutTo(bounds) ?: return
        val items = group.items
        val leaf = soleLeaf(items)
        val leafBlend = leaf?.let(::blendOf) ?: KiteBlendMode.Normal
        val over = when {
            leaf == null -> null
            // The glyphs of a run can lie on each other, and a reader may show it when each has the opacity.
            leaf is Item.Glyphs && leaf.glyphs.size > 1 && (group.alpha < 1.0 || group.blendMode != KiteBlendMode.Normal) -> null
            // What one paint blends with in an isolated group is nothing, so its own mode has no effect.
            group.isolated || leafBlend == KiteBlendMode.Normal -> Over(group.alpha, group.blendMode)
            group.blendMode == KiteBlendMode.Normal -> Over(group.alpha, null)
            else -> null
        }
        val plain = !alone && !inKnockout && !group.knockout && group.alpha >= 1.0 && group.blendMode == KiteBlendMode.Normal && (!group.isolated || !blends(items))
        if (over != null || plain) return clipped(rectangle(group.bbox), group.ctm, evenOdd = false) { items(items, over) }
        // The box of the form is upright, so a turned one is a clip inside.
        val upright = group.ctm.b == 0.0 && group.ctm.c == 0.0 || group.ctm.a == 0.0 && group.ctm.d == 0.0
        form(items, box, group.isolated || !blends(items), group.knockout, group.alpha, group.blendMode, if (upright) null else group)
    }

    private fun form(items: List<Item>, box: KiteRectangle, isolated: Boolean, knockout: Boolean, alpha: Double, blend: KiteBlendMode, turned: Item.Group? = null) {
        if (pool.isDeep) return pixels(items, box, alpha, blend, turned)
        composite(alpha, blend)
        val form = pool.form(box, isolated, knockout, digits, gray, logicalText) { inside ->
            if (turned == null) inside.items(items) else inside.clipped(rectangle(turned.bbox), turned.ctm, evenOdd = false) { inside.items(items) }
        }
        draw(form)
    }

    private fun draw(form: PdfReference) {
        endText()
        hasTransparency = true
        line("/${name("XObject", "X", form)} Do")
    }

    /** [items] as an image, for what sits in more forms than readers open. */
    private fun pixels(items: List<Item>, box: KiteRectangle, alpha: Double, blend: KiteBlendMode, turned: Item.Group? = null) {
        val area = shownBox(items)?.cutTo(box) ?: return
        val options = pool.options
        val drawn = paintBox(area, options.pixelsPerPoint, hostOutlines = options.hostOutlines) { canvas, toPixels ->
            if (turned != null) canvas.pushClip(rectangle(turned.bbox), toPixels.concat(turned.ctm), evenOdd = false)
            for (item in items) item.drawOn(canvas, toPixels)
            if (turned != null) canvas.popClip()
        } ?: return
        image(drawn.raster.toImageData(), drawn.ctm, painted = true, alpha, blend)
    }

    private inline fun clipped(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean, inside: () -> Unit) {
        if (paths.covers(path, ctm, bounds)) return inside()
        save()
        if (!paths.write(path, ctm, PathUse.Fill)) line("0 0 0 0 re")
        line(if (evenOdd) "W* n" else "W n")
        inside()
        restore()
    }

    /* Paths (8.5). */

    private fun fill(item: Item.Fill, over: Over?) {
        endText()
        composite(item.alpha * (over?.alpha ?: 1.0), over?.blend ?: item.blendMode)
        color(item.color, stroke = false)
        if (paths.write(item.path, item.ctm, PathUse.Fill)) line(if (item.evenOdd) "f*" else "f")
    }

    private fun isOutlineOf(stroke: Item.Stroke, fill: Item.Fill): Boolean =
        stroke.path == fill.path && stroke.ctm == fill.ctm && stroke.ctm.keepsShape && dashes(stroke) == null &&
            stroke.alpha >= 1.0 && fill.alpha >= 1.0 && stroke.blendMode == KiteBlendMode.Normal && fill.blendMode == KiteBlendMode.Normal

    private fun fillAndStroke(fill: Item.Fill, stroke: Item.Stroke) {
        endText()
        composite(1.0, KiteBlendMode.Normal)
        composite(1.0, KiteBlendMode.Normal, stroke = true)
        color(fill.color, stroke = false)
        color(stroke.color, stroke = true)
        pen(stroke, stroke.ctm.enlarges)
        if (paths.write(fill.path, fill.ctm, PathUse.Stroke)) line(if (fill.evenOdd) "B*" else "B")
    }

    private fun stroke(item: Item.Stroke, over: Over?) {
        endText()
        composite(item.alpha * (over?.alpha ?: 1.0), over?.blend ?: item.blendMode, stroke = true)
        color(item.color, stroke = true)
        val scale = item.ctm.enlarges
        val use = if (dashes(item) == null) PathUse.Stroke else PathUse.DashedStroke
        if (item.ctm.keepsShape) {
            pen(item, scale)
            if (paths.write(item.path, item.ctm, use)) line("S")
            return
        }
        // The pen is an ellipse here (8.4.3.2). The scale goes into the numbers, so that the matrix only bends.
        save()
        matrix(item.ctm.scaledBy(1 / scale))
        pen(item, scale)
        if (paths.write(item.path, KiteMatrix.scaling(scale, scale), use)) line("S")
        restore()
    }

    /** The dashes, or null for a solid line: also for numbers that no dash pattern can have (8.4.3.6). */
    private fun dashes(item: Item.Stroke): List<Double>? =
        item.dashArray?.takeIf { d -> d.isNotEmpty() && d.all { it >= 0.0 && it.isFinite() } && d.sum() > 0.0 }

    private fun pen(item: Item.Stroke, scale: Double) {
        val given = maxOf(item.lineWidth, 0.0) * scale
        val width = given.short(digits + 1).let { if (it == "0" && given > 0.0) given.short(9) else it }
        val cap = item.lineCap.coerceIn(0, 2).toString()
        val join = item.lineJoin.coerceIn(0, 2).toString()
        val dashes = dashes(item)
        val dash = if (dashes == null) "[] 0" else {
            // An odd pattern runs twice before it starts again.
            val length = dashes.sum() * (if (dashes.size % 2 == 0) 1 else 2)
            val phase = if (item.dashPhase.isFinite()) item.dashPhase.mod(length) else 0.0
            dashes.joinToString(" ", "[", "] ") { (it * scale).short(digits + 1) } + (phase * scale).short(digits + 1)
        }
        if (width != state.width) line("$width w")
        if (cap != state.cap) line("$cap J")
        if (join != state.join) line("$join j")
        var miter = state.miter
        if (join == "0") {
            miter = (if (item.miterLimit.isFinite()) maxOf(item.miterLimit, 1.0) else 10.0).short(4)
            if (miter != state.miter) line("$miter M")
        }
        if (dash != state.dash) line("$dash d")
        state = state.copy(width = width, cap = cap, join = join, miter = miter, dash = dash)
    }

    /* Gradients (8.7.4). */

    private fun shade(item: Item.Shade, over: Over?) {
        val shading = pool.shading(item.shading, gray) ?: return
        val alpha = item.alpha * (over?.alpha ?: 1.0)
        val blend = over?.blend ?: item.blendMode
        if (item.shading is KiteShading.PatchMesh && (alpha < 1.0 || blend != KiteBlendMode.Normal) && !pool.isDeep) {
            // Readers paint a patch as small pieces that overlap a little, so it is one opaque thing first.
            val box = item.box?.cutTo(bounds) ?: return
            val whole = pool.form(box, isolated = true, knockout = false, digits, gray, logicalText) { it.shade(item, shading, 1.0, KiteBlendMode.Normal) }
            composite(alpha, blend)
            return draw(whole)
        }
        shade(item, shading, alpha, blend)
    }

    private fun shade(item: Item.Shade, shading: PdfReference, alpha: Double, blend: KiteBlendMode) {
        endText()
        composite(alpha, blend)
        save()
        val clip = item.clipPath
        if (clip != null) {
            if (!paths.write(clip, item.ctm, PathUse.Fill)) line("0 0 0 0 re")
            line("W n")
        }
        matrix(item.ctm)
        line("/${name("Shading", "S", shading)} sh")
        restore()
    }

    /* Images (8.9). */

    private fun image(item: Item.Image, over: Over?) = image(item.image, item.ctm, item.isPainted, item.alpha * (over?.alpha ?: 1.0), over?.blend ?: item.blendMode)

    fun image(image: KiteImageData, ctm: KiteMatrix, painted: Boolean, alpha: Double = 1.0, blend: KiteBlendMode = KiteBlendMode.Normal) {
        val written = pool.image(image, painted)
        if (written == null) {
            if (painted) return
            pool.warn("an image that KitePDF cannot decode is a placeholder")
            // The placeholder of the canvas that draws pixels, so that the page looks as it does there.
            val box = boxUnder(KiteRectangle(0.0, 0.0, 1.0, 1.0), ctm)?.cutTo(bounds) ?: return
            val drawn = paintBox(box, pool.options.pixelsPerPoint) { canvas, toPixels -> canvas.drawImage(image, toPixels.concat(ctm)) } ?: return
            return image(drawn.raster.toImageData(), drawn.ctm, painted = true, alpha, blend)
        }
        if (written.hasAlpha) hasTransparency = true
        endText()
        composite(alpha, blend)
        if (written.isStencil) color(image.maskFill ?: RgbColor.BLACK, stroke = false)
        save()
        matrix(ctm)
        line("/${name("XObject", "X", written.reference)} Do")
        restore()
    }

    /* Text (9.4). */

    private var inText = false

    /** The linear part of the text matrix, and where the line starts, in the numbers that are in the file. */
    private var turn = ""
    private var lineX = 0.0
    private var lineY = 0.0

    private fun endText() {
        if (!inText) return
        line("ET")
        inText = false
    }

    private fun placed(item: Item.Glyphs): OutlineRun? {
        val given = if (logicalText) item.glyphs.map { g -> displayOrder(g.text).let { if (it == g.text) g else g.copy(text = it) } } else item.glyphs
        return pool.fonts.outlines.place(given, item.fontSize, item.unitsPerEm, item.hasOutlines, item.fontSpec, item.textToDevice)
    }

    /** Whether this is one character of an East Asian script that stands under [above], as in vertical writing. */
    private fun Item.Glyphs.isBelow(above: Item.Glyphs): Boolean {
        val glyph = glyphs.singleOrNull() ?: return false
        val before = above.glyphs.singleOrNull() ?: return false
        if (!standsInColumn(glyph.text) || !standsInColumn(before.text)) return false
        val m = above.textToDevice
        val n = textToDevice
        val same = fontSize == above.fontSize && unitsPerEm == above.unitsPerEm && hasOutlines == above.hasOutlines && fontSpec == above.fontSpec &&
            color == above.color && alpha == above.alpha && blendMode == above.blendMode && m.a == n.a && m.b == n.b && m.c == n.c && m.d == n.d
        if (!same) return false
        val back = m.invert() ?: return false
        val size = abs(fontSize)
        return -back.transformY(n.e, n.f) in size * 0.3..size * 3 && abs(back.transformX(n.e, n.f)) < size
    }

    /** The matrix of the last column, or null when the last text of an East Asian script ran along a line. */
    private var lastColumn: KiteMatrix? = null

    /**
     * The matrix of the column that comes next in [items], from [from] on, or null when the next text of an East
     * Asian script runs along a line. A character whose reading is drawn beside it comes alone, and at the top of
     * the first column only the text after it tells how it goes on. The next few items are enough, and a page
     * of single characters stays quick.
     */
    private fun nextColumn(items: List<Item>, from: Int): KiteMatrix? {
        var above: Item.Glyphs? = null
        for (k in from until minOf(items.size, from + 24)) {
            val next = items[k] as? Item.Glyphs ?: continue
            if (above != null && next.isBelow(above)) return next.textToDevice
            if (next.glyphs.size > 1 && next.glyphs.any { standsInColumn(it.text) }) return next.textToDevice.takeIf { placed(next)?.let(::columns) != null }
            above = next
        }
        return null
    }

    /** Whether text goes the same way under both matrices. A dash is often turned to lie along its column. */
    private fun KiteMatrix.turnsAs(other: KiteMatrix): Boolean {
        val along = a * other.a + b * other.b
        return along > 0.0 && abs(a * other.b - b * other.a) < 0.01 * along && c * other.c + d * other.d > 0.0
    }

    /** The glyphs of [column] as one run in the space of the first. */
    private fun stacked(first: OutlineRun, column: List<Item.Glyphs>): OutlineRun {
        val back = first.textToDevice.invert() ?: return first
        val glyphs = ArrayList(first.glyphs)
        for (item in column.drop(1)) {
            val run = placed(item) ?: continue
            val x = back.transformX(run.textToDevice.e, run.textToDevice.f)
            val y = back.transformY(run.textToDevice.e, run.textToDevice.f)
            for (g in run.glyphs) glyphs += PlacedGlyph(g.gid, x + g.x, y + g.y, g.advance)
        }
        return OutlineRun(first.font, first.fontSize, first.textToDevice, glyphs)
    }

    /** Shows [item], or [column], the characters under each other that it starts. [isColumn] says that one character is a column too. */
    private fun glyphs(item: Item.Glyphs, over: Over?, column: List<Item.Glyphs>, isColumn: Boolean) {
        val first = placed(item) ?: return
        val run = if (column.size == 1) first else stacked(first, column)
        if (!item.hasOutlines) {
            for (g in run.glyphs) {
                val text = run.font.textOf(g.gid)
                if (run.font.outlineOf(g.gid) == null && text.isNotBlank()) pool.warn("no font has the letter \"$text\" of ${item.fontSpec.name}, so it does not show")
            }
        }
        val alpha = item.alpha * (over?.alpha ?: 1.0)
        val blend = over?.blend ?: item.blendMode
        // One text object is one shape to the reader (9.3.8), so only text that covers what it touches shares one.
        val covers = alpha >= 1.0 && blend == KiteBlendMode.Normal && state.mask == null
        if (!covers || pool.options.textAsOutlines) endText()
        composite(alpha, blend)
        color(item.color, stroke = false)
        if (pool.options.textAsOutlines) {
            outlines(run)
        } else {
            val columns = columns(run) ?: if (isColumn) listOf(run.glyphs.indices) else null
            if (columns != null) lastColumn = run.textToDevice
            else if (run.glyphs.size > 1 && item.glyphs.any { standsInColumn(it.text) } && lastColumn?.turnsAs(run.textToDevice) == true) lastColumn = null
            if (columns == null) show(run) else for (part in columns) show(run, part)
            if (run.glyphs.any { !run.font.holds(it.gid) }) { endText(); outlines(run, onlyLoose = true) }
        }
        if (!covers) endText()
    }

    /** Fills the outlines of [run], or with [onlyLoose] those that its font cannot hold. */
    private fun outlines(run: OutlineRun, onlyLoose: Boolean = false) {
        val scale = run.fontSize / run.font.unitsPerEm
        var any = false
        for (g in run.glyphs) {
            if (onlyLoose && run.font.holds(g.gid)) continue
            val outline = run.font.outlineOf(g.gid) ?: continue
            if (paths.write(outline, run.textToDevice.concat(KiteMatrix(scale, 0.0, 0.0, scale, g.x, g.y)), PathUse.Fill)) any = true
        }
        if (any) line("f")
    }

    /**
     * The parts of [run] whose glyphs stand below each other around one axis, or null for a run along the
     * line. As a column in the vertical writing mode, its text is read from top to bottom, and the columns
     * from right to left. The axis is the middle of each glyph, as the mode has it by default (9.7.4.3).
     */
    private fun columns(run: OutlineRun): List<IntRange>? {
        val glyphs = run.glyphs
        if (glyphs.size < 2) return null
        val unit = 1000.0 / run.fontSize
        if (glyphs.first().y - glyphs.last().y <= abs(glyphs.last().x - glyphs.first().x)) return null
        for (i in 1 until glyphs.size) if (glyphs[i].y >= glyphs[i - 1].y) return null
        fun middle(i: Int) = glyphs[i].x * unit + pool.fonts.widthOf(run.font, glyphs[i].gid) / 2
        val columns = ArrayList<IntRange>()
        var from = 0
        for (i in 1..glyphs.size) if (i == glyphs.size || abs(middle(i) - middle(from)) > 1) { columns += from until i; from = i }
        return columns
    }

    /** Shows [run], or only its glyphs in [column], from top to bottom. */
    private fun show(run: OutlineRun, column: IntRange? = null) {
        val glyphs = if (column == null) run.glyphs else run.glyphs.slice(column)
        val font = run.font
        // The scale of the matrix goes into the font size, so that the usual text needs no matrix but the turn of the page.
        val scale = run.textToDevice.enlarges
        val sizeText = (run.fontSize * scale).short(digits + 1).let { if (it == "0") (run.fontSize * scale).short(9) else it }
        val size = sizeText.toDouble()
        if (!(size > 0.0)) return
        if (!inText) { line("BT"); inText = true; turn = "" }
        val fontSet = "/${name("Font", "F", pool.fonts.reference(font, column != null))} $sizeText Tf"
        if (fontSet != state.font) { line(fontSet); state = state.copy(font = fontSet) }

        val m = run.textToDevice.scaledBy(1 / scale)
        val startX = glyphs.first().x * scale + if (column == null) 0.0 else pool.fonts.widthOf(font, glyphs.first().gid) * size / 2000
        val startY = if (column == null) 0.0 else glyphs.first().y * scale + COLUMN_ORIGIN * size / 1000
        position(m, m.transformX(startX, startY), m.transformY(startX, startY))

        // Everything below is in thousandths of the size, from the first glyph on.
        val unit = 1000.0 / size
        val first = glyphs.first()
        val at = DoubleArray(glyphs.size) { (if (column == null) glyphs[it].x - first.x else glyphs[it].y - first.y) * scale * unit }
        val spacing = if (column == null) usualGap(font, run, at) else 0.0
        val spacingText = (spacing / unit).short(4)
        if (spacingText != state.spacing) { line("$spacingText Tc"); state = state.copy(spacing = spacingText) }
        val between = spacingText.toDouble() * unit

        var pen = 0.0
        var text = ByteArrayBuilder(run.glyphs.size * 2)
        var array = ByteArrayBuilder(run.glyphs.size * 2 + 16)
        var moves = false
        fun closeString() { if (text.size() > 0) { literal(array, text.toByteArray()); text = ByteArrayBuilder(16) } }
        fun flush() {
            if (moves) { closeString(); out.append('['.code.toByte()); out.append(array.toByteArray()); line("]TJ") }
            else if (text.size() > 0) { literal(out, text.toByteArray()); line("Tj") }
            text = ByteArrayBuilder(16); array = ByteArrayBuilder(16); moves = false
        }
        for ((i, g) in glyphs.withIndex()) {
            val rise = if (column == null) (g.y * scale).short(digits) else "0"
            if (rise != state.rise) { flush(); line("$rise Ts"); state = state.copy(rise = rise) }
            val gap = at[i] - pen
            if (abs(gap) > SMALLEST_MOVE) {
                // TJ takes its numbers off the pen (Table 109).
                val move = (-gap).short(1)
                closeString()
                array.appendAscii(move)
                moves = true
                pen -= move.toDouble()
            }
            text.append((g.gid ushr 8).toByte()); text.append(g.gid.toByte())
            pen += if (column == null) pool.fonts.widthOf(font, g.gid) + between else -1000.0
        }
        flush()
    }

    /** Moves the text line to ([x], [y]), with `Td` while the text turns the same way. */
    private fun position(m: KiteMatrix, x: Double, y: Double) {
        val linear = "${m.a.short(6)} ${m.b.short(6)} ${m.c.short(6)} ${m.d.short(6)}"
        val inverse = if (linear == turn) KiteMatrix(m.a, m.b, m.c, m.d, 0.0, 0.0).invert() else null
        if (inverse == null) {
            val tx = x.short(digits); val ty = y.short(digits)
            line("$linear $tx $ty Tm")
            turn = linear; lineX = tx.toDouble(); lineY = ty.toDouble()
            return
        }
        val dx = inverse.transformX(x - lineX, y - lineY).short(digits)
        val dy = inverse.transformY(x - lineX, y - lineY).short(digits)
        line("$dx $dy Td")
        val wx = dx.toDouble(); val wy = dy.toDouble()
        lineX += m.a * wx + m.c * wy
        lineY += m.b * wx + m.d * wy
    }

    /** The gap that more than half of the glyphs of the run have after them, letter spacing, or 0. */
    private fun usualGap(font: OutlineFont, run: OutlineRun, at: DoubleArray): Double {
        if (at.size < 4) return 0.0
        val counts = HashMap<Int, Int>()
        for (i in 0 until at.size - 1) {
            val gap = ((at[i + 1] - at[i] - pool.fonts.widthOf(font, run.glyphs[i].gid)) * 10).roundToInt()
            val count = (counts[gap] ?: 0) + 1
            counts[gap] = count
            if (count * 2 > at.size - 1) return if (abs(gap) <= SMALLEST_MOVE * 10) 0.0 else gap / 10.0
        }
        return 0.0
    }

    /** [bytes] as a literal string, which is half as long as one in hexadecimal digits (7.3.4.2). */
    private fun literal(to: ByteArrayBuilder, bytes: ByteArray) {
        to.append('('.code.toByte())
        for (b in bytes) when (b.toInt()) {
            '('.code, ')'.code, '\\'.code -> { to.append('\\'.code.toByte()); to.append(b) }
            // A bare carriage return reads as a line feed.
            '\r'.code -> to.appendAscii("\\r")
            else -> to.append(b)
        }
        to.append(')'.code.toByte())
    }

    companion object {
        /** A third of a thousandth of the font size cannot be seen, and most of them are noise of the numbers. */
        private const val SMALLEST_MOVE = 0.35

        /** Whether [text] is of an East Asian script, which starts at the CJK radicals, or a dash or dots that go with one. */
        private fun standsInColumn(text: String): Boolean = text.isNotEmpty() && (text[0] >= '\u2E80' || text[0] in '\u2010'..'\u2027')

        /** How far above the origin of a glyph its place in a column starts, which is the `/DW2` of a font that has none (Table 117). */
        private const val COLUMN_ORIGIN = 880.0

        private fun blendOf(leaf: Item): KiteBlendMode = when (leaf) {
            is Item.Fill -> leaf.blendMode
            is Item.Stroke -> leaf.blendMode
            is Item.Shade -> leaf.blendMode
            is Item.Glyphs -> leaf.blendMode
            is Item.Image -> leaf.blendMode
            is Item.Group -> leaf.blendMode
            else -> KiteBlendMode.Normal
        }

        /** Whether a paint in [items] mixes with what lies under them. */
        fun blends(items: List<Item>): Boolean = items.any { item ->
            blendOf(item) != KiteBlendMode.Normal || (item is Item.Container && !(item is Item.Group && item.isolated) && blends(item.items))
        }
    }
}
