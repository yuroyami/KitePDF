package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.NoopCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.layerBox
import io.github.yuroyami.kitepdf.core.render.pdfStrokeStyle
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import io.github.yuroyami.kitepdf.core.render.strokedBounds
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.abs
import kotlin.math.hypot

internal data class XpsResource(val node: KiteXmlNode.Element, val base: String)

/** The resources that an element can name: its [own] and those of the elements around it, which it does not copy (ECMA-388, 14.2.4). */
internal class XpsResources(private val own: Map<String, XpsResource>, private val parent: XpsResources?) {
    operator fun get(key: String): XpsResource? {
        var at: XpsResources? = this
        while (at != null) {
            at.own[key]?.let { return it }
            at = at.parent
        }
        return null
    }

    companion object {
        val NONE = XpsResources(emptyMap(), null)
    }
}

/**
 * The work of a page that its file can multiply. The size of the markup bounds the elements of the page itself,
 * so they are not counted: only what a visual brush draws again, resource dictionaries, and tiles (#1364).
 */
internal class XpsRenderBudget {
    private var repeated = REPEATED
    private var visuals = 0

    /** Runs [block], the drawing of a visual brush, with its work counted. */
    fun visual(block: () -> Unit) {
        visuals++
        try { block() } finally { visuals-- }
    }

    /** Whether [count] elements, brushes or glyphs may be drawn. */
    fun take(count: Int = 1): Boolean = visuals == 0 || takeRepeated(count)

    private val weights = HashMap<KiteXmlNode.Element, Int>()

    /**
     * Whether [el] may be drawn, or used as a brush or a geometry. The first time is one step, since the file has
     * the markup of it once. After that it counts by the length of that markup, without the elements that it
     * holds, and a long path more than its length, since a canvas may sort all of its edges in one row of pixels.
     */
    fun take(el: KiteXmlNode.Element): Boolean {
        if (visuals == 0) return true
        weights[el]?.let { return takeRepeated(it) }
        val chars = charsOf(el)
        weights[el] = (1 + maxOf(0, chars - FREE_CHARS) / STEP_CHARS + chars * chars / LONG_CHARS).coerceAtMost(REPEATED.toLong()).toInt()
        return takeRepeated()
    }

    private fun charsOf(el: KiteXmlNode.Element): Long {
        var chars = 0L
        val pending = arrayListOf(el)
        while (pending.isNotEmpty()) {
            val at = pending.removeAt(pending.lastIndex)
            chars += at.tag.length + at.attrs.values.sumOf { it.length.toLong() }
            // The elements of a page that a canvas holds are counted when they are drawn, and resources when they are read.
            for (child in at.elements()) if (child.tag !in COUNTED && !child.tag.endsWith(".resources")) pending += child
        }
        return chars
    }

    /** Counts work that can multiply outside a visual brush too. */
    fun takeRepeated(count: Int = 1): Boolean {
        if (count <= repeated) { repeated -= count; return true }
        repeated = 0
        warnOnce("the work of visual brushes and resource dictionaries of a page ends after $REPEATED steps")
        return false
    }

    private var tiles = TILES

    /** One more tile of a brush. The tiles have a count of their own, so a pattern costs no other element its place (#1364). */
    fun takeTile(): Boolean = tiles > 0 && tiles-- > 0

    private val warned = HashSet<String>()

    /** Tells the app once a page that a limit cut something off. */
    fun warnOnce(message: String) {
        if (warned.add(message)) kiteWarn { "xps: $message" }
    }

    companion object {
        /** The most elements, brushes and glyphs that the visual brushes of a page draw, and dictionaries that it reads. */
        const val REPEATED: Int = 500_000

        /** How many characters of markup, such as the data of a path, are part of the first step, and how many make one more. */
        private const val FREE_CHARS = 64
        private const val STEP_CHARS = 32

        /** The square of the characters that makes one more step, from about two thousand characters. */
        private const val LONG_CHARS = 1L shl 22

        /** The elements that are drawn one by one. */
        private val COUNTED = setOf("canvas", "path", "glyphs", "alternatecontent")

        /** The most tiles of all brushes of a page. */
        const val TILES: Int = 500_000
    }
}

/** FixedPage/Canvas/Path/Glyphs traversal, ECMA-388 §§10-14 and §16. */
internal class XpsRenderer(
    private val packageData: XpsPackage,
    private val pagePart: String,
    /** Stops the render before the next element once it reads true (#370). */
    private val cancellation: io.github.yuroyami.kitepdf.core.KiteCancellation? = null,
) {
    private var pageBox = KiteRectangle(0.0, 0.0, 816.0, 1056.0)
    private var pageCtm = KiteMatrix.IDENTITY
    private var textLines: MutableList<XpsPlacedRun>? = null
    private var linkPass: XpsLinkPass? = null
    private var reading: XpsReadingPass? = null

    /** Whether the pass reads the boxes of what it draws, which the clips around it cut. */
    private val boxes: Boolean get() = linkPass != null || reading != null

    /** An element with a link or a name that the link pass is inside, with the box of what it draws so far. */
    private class Marked(val uri: String?, val name: String?) {
        var linkBox: KiteRectangle? = null
        var nameBox: KiteRectangle? = null
    }
    private val marked = ArrayList<Marked>()
    // The box of each open clip in display space, cut by the ones outside it. Null is empty.
    private val clipBoxes = ArrayList<KiteRectangle?>()
    private val budget = XpsRenderBudget()
    private val bold = XpsBold()
    private val activeVisuals = HashSet<KiteXmlNode.Element>()
    private val brushes = XpsBrushes(
        packageData, budget, page = { rectangle(pageBox).rectangleBounds(pageCtm) }, cancelled = { cancellation?.isCancelled() == true },
    ) { resource, canvas, ctm, scope, depth ->
        if (activeVisuals.add(resource.node)) {
            try { budget.visual { walk(resource.node, resource.base, scope, canvas, ctm, depth) } }
            finally { activeVisuals.remove(resource.node) }
        } else kiteWarn { "xps: recursive visual brush skipped" }
    }

    fun render(root: KiteXmlNode.Element, canvas: KiteCanvas, ctm: KiteMatrix) {
        pageBox = KiteRectangle(0.0, 0.0, root.number("width", 816.0), root.number("height", 1056.0))
        pageCtm = ctm
        walk(root, pagePart, XpsResources.NONE, canvas, ctm, 0)
    }

    fun text(root: KiteXmlNode.Element, ctm: KiteMatrix): KiteStructuredText {
        val lines = ArrayList<XpsPlacedRun>()
        textLines = lines
        render(root, NoopCanvas, ctm)
        return XpsTextLines.group(lines)
    }

    /**
     * The links and the named elements of the page, each over the box of the geometry it draws
     * inside its clips, in the space of [ctm] (#433). Nothing is painted and no brush is read.
     */
    fun links(root: KiteXmlNode.Element, ctm: KiteMatrix): XpsLinkPass {
        val pass = XpsLinkPass()
        linkPass = pass
        render(root, NoopCanvas, ctm)
        return pass
    }

    /**
     * The text of the page as [text] reads it, with the element that each piece of it came from,
     * and the pictures between, in the space of [ctm] (#1390).
     */
    fun reading(root: KiteXmlNode.Element, ctm: KiteMatrix): XpsReadingPass {
        val pass = XpsReadingPass()
        reading = pass
        textLines = ArrayList()
        render(root, NoopCanvas, ctm)
        return pass
    }

    /** The part of [box] that the open clips show, or null when they hide all of it. */
    private fun shown(box: KiteRectangle?): KiteRectangle? =
        if (box == null || clipBoxes.isEmpty()) box else clipBoxes.last()?.let { cut(box, it) }

    /** Adds [box] to the innermost open link and to every open named element. */
    private fun mark(box: KiteRectangle?) {
        val shown = shown(box) ?: return
        var linked = false
        for (i in marked.indices.reversed()) {
            val m = marked[i]
            if (m.uri != null && !linked) {
                m.linkBox = m.linkBox?.union(shown) ?: shown
                linked = true
            }
            if (m.name != null) m.nameBox = m.nameBox?.union(shown) ?: shown
        }
    }

    private fun cut(a: KiteRectangle, b: KiteRectangle): KiteRectangle? =
        KiteRectangle(maxOf(a.left, b.left), maxOf(a.bottom, b.bottom), minOf(a.right, b.right), minOf(a.top, b.top))
            .takeIf { it.left <= it.right && it.bottom <= it.top }

    private fun walk(
        el: KiteXmlNode.Element, base: String, inherited: XpsResources,
        canvas: KiteCanvas, parent: KiteMatrix, depth: Int,
    ) {
        if (cancellation?.isCancelled() == true) return
        if (depth > MAX_DEPTH) { budget.warnOnce("elements nested deeper than $MAX_DEPTH are left out"); return }
        if (!budget.take(el)) return
        try {
            val scope = resources(el, base, inherited)
            val ctm = parent.concat(transform(el, scope, "rendertransform"))
            val clip = geometry(el, "clip", scope)
            val opacity = el.number("opacity", 1.0).coerceIn(0.0, 1.0)
            // A clip is the geometry's fill area, without its unfilled figures (ECMA-388, 11.2.1, #268).
            if (clip != null) canvas.pushClip(clip.fill, ctm.concat(clip.transform), clip.evenOdd)
            // The link pass notes FixedPage.NavigateUri and Name, and the clips, as it goes (#433).
            val pass = linkPass
            val mark = if (pass == null) null else {
                val uri = el.attrs["fixedpage.navigateuri"]?.trim()?.takeIf { it.isNotEmpty() }
                val name = el.attrs["name"]?.trim()?.takeIf { it.isNotEmpty() }
                if (uri != null || name != null) Marked(uri, name).also { marked += it } else null
            }
            reading?.open(el)
            if (boxes && clip != null) {
                val box = clip.fill.rectangleBounds(ctm.concat(clip.transform))
                val outer = clipBoxes.lastOrNull()
                clipBoxes += if (clipBoxes.isEmpty()) box else if (box == null || outer == null) null else cut(box, outer)
            }
            try {
                if (opacity < 1.0) {
                    val page = rectangle(pageBox).rectangleBounds(pageCtm)
                    // A text pass and a link pass make no layer.
                    if (page == null || textLines != null || pass != null) canvas.beginTransparencyGroup(pageBox, pageCtm, isolated = true, alpha = opacity)
                    else canvas.beginTransparencyGroup(page.layerBox(inkOf(el, base, scope, ctm, depth)), KiteMatrix.IDENTITY, isolated = true, alpha = opacity)
                }
                try {
                    val paint = {
                        when (el.tag) {
                            "fixedpage", "canvas" -> for (child in el.elements()) {
                                if ('.' !in child.tag) walk(child, base, scope, canvas, ctm, depth + 1)
                            }
                            "path" -> drawPath(el, base, scope, canvas, ctm, depth)
                            "glyphs" -> drawGlyphs(el, base, scope, canvas, ctm, depth)
                            "alternatecontent" -> {
                                // XpsCompatibility has chosen already. One is left here only when the
                                // page does not declare its prefix, and then its fallback is what is usable.
                                val fallback = el.elements().firstOrNull { it.tag == "fallback" }
                                for (child in fallback?.elements().orEmpty()) walk(child, base, scope, canvas, ctm, depth + 1)
                            }
                        }
                    }
                    val mask = property(el, "opacitymask", base, scope)
                    if (mask != null && textLines == null && pass == null) {
                        canvas.applySoftMask(SoftMask.Kind.Alpha, pageBox, pageCtm, paint) { maskCanvas ->
                            val inverse = ctm.invert()
                            val maskPath = rectangle(pageBox).let { if (inverse == null) it else transformPath(it, inverse.concat(pageCtm)) }
                            brushes.fill(mask, maskPath, false, maskCanvas, ctm, scope, depth + 1)
                        }
                    } else paint()
                } finally { if (opacity < 1.0) canvas.endTransparencyGroup() }
            } finally {
                if (clip != null) canvas.popClip()
                if (boxes && clip != null) clipBoxes.removeAt(clipBoxes.lastIndex)
                reading?.close()
                if (pass != null && mark != null) {
                    marked.removeAt(marked.lastIndex)
                    mark.uri?.let { uri -> mark.linkBox?.let { pass.links += uri to it } }
                    mark.name?.let { name -> mark.nameBox?.let { pass.names.getOrPut(name) { it } } }
                }
            }
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            // A cancelled image decode stops the render; it is not an unreadable element (#905).
            throw cancelled
        } catch (_: Exception) {
            kiteWarn { "xps: skipped unreadable ${el.tag} element" }
        }
    }

    /** The elements left to measure for the boxes of groups. A group in a group is measured again, so they are counted. */
    private var inkSteps = 20_000

    /**
     * The device box of what [el] paints under [ctm], its own transform included, for the layer of its
     * opacity (#1368): null when it paints nothing, and [ANYWHERE] when that is not known, as for text
     * or for content with resources of its own. A clip and an opacity mask only take away.
     */
    private fun inkOf(el: KiteXmlNode.Element, base: String, scope: XpsResources, ctm: KiteMatrix, depth: Int): KiteRectangle? {
        if (depth > 64) return null
        if (--inkSteps < 0) return ANYWHERE
        fun together(children: List<KiteXmlNode.Element>): KiteRectangle? {
            var acc: KiteRectangle? = null
            for (child in children) {
                if ('.' in child.tag) continue
                val own = if (child.elements().any { it.tag == "${child.tag}.resources" }) ANYWHERE
                else inkOf(child, base, scope, ctm.concat(transform(child, scope, "rendertransform")), depth + 1)
                if (own != null) acc = acc?.union(own) ?: own
                if (acc == ANYWHERE) break
            }
            return acc
        }
        return when (el.tag) {
            "fixedpage", "canvas" -> together(el.elements())
            "alternatecontent" -> together(el.elements().firstOrNull { it.tag == "fallback" }?.elements().orEmpty())
            "path" -> {
                val geo = geometry(el, "data", scope) ?: return null
                val m = ctm.concat(geo.transform)
                val fill = if (property(el, "fill", base, scope) == null) null else geo.fill.rectangleBounds(m)
                if (property(el, "stroke", base, scope) == null) return fill
                val square = STROKE_CAPS.any { el.attrs[it] == "Square" }
                val style = pdfStrokeStyle(
                    el.number("strokethickness", 1.0).coerceAtLeast(0.0), if (square) 2 else 1, joinCode(el), el.number("strokemiterlimit", 10.0),
                )
                // The pen has its width in the space of the path, outside the transform of its geometry.
                val stroke = transformPath(geo.stroke, geo.transform).strokedBounds(style, ctm)
                if (fill != null && stroke != null) fill.union(stroke) else fill ?: stroke
            }
            "glyphs" -> ANYWHERE
            else -> null
        }
    }

    private fun joinCode(el: KiteXmlNode.Element): Int = when (el.attrs["strokelinejoin"]) { "Round" -> 1; "Bevel" -> 2; else -> 0 }

    private fun drawPath(
        el: KiteXmlNode.Element, base: String, scope: XpsResources,
        canvas: KiteCanvas, ctm: KiteMatrix, depth: Int,
    ) {
        if (textLines != null && reading == null) return
        val geo = geometry(el, "data", scope) ?: return
        if (boxes) {
            // The area is the geometry that the path fills or strokes.
            val m = ctm.concat(geo.transform)
            val fill = if (property(el, "fill", base, scope) != null) geo.fill.rectangleBounds(m) else null
            val stroke = if (property(el, "stroke", base, scope) == null) null else geo.stroke.rectangleBounds()?.let { box ->
                val half = el.number("strokethickness", 1.0).coerceAtLeast(0.0) / 2
                rectangle(KiteRectangle(box.left - half, box.bottom - half, box.right + half, box.top + half)).rectangleBounds(m)
            }
            val box = if (fill != null && stroke != null) fill.union(stroke) else fill ?: stroke
            reading?.drew(shown(box), image = property(el, "fill", base, scope)?.node?.tag == "imagebrush") ?: mark(box)
            return
        }
        val fillPath = transformPath(geo.fill, geo.transform)
        val strokePath = transformPath(geo.stroke, geo.transform)
        property(el, "fill", base, scope)?.let { brushes.fill(it, fillPath, geo.evenOdd, canvas, ctm, scope, depth + 1) }
        val strokeBrush = property(el, "stroke", base, scope) ?: return
        val stroke = brushes.solid(strokeBrush)
        val width = el.number("strokethickness", 1.0).coerceAtLeast(0.0)
        val dashes = el.attrs["strokedasharray"]?.let(::numbers)?.map { it * width }?.takeIf { d -> d.any { it > 0.0 } }
        // ECMA-388, 11.1: StrokeDashCap caps both ends of each dash, StrokeStartLineCap and
        // StrokeEndLineCap the two ends of each open figure, each Flat by default (#747). A canvas
        // takes one cap: a dashed stroke takes the dash cap, as most of its ends are dash ends, and a
        // solid one strokes flat and adds the start and end caps where they are not one cap.
        val start = el.attrs["strokestartlinecap"]
        val end = el.attrs["strokeendlinecap"]
        val oneCap = dashes != null || (start == end && start != "Triangle")
        val lineCap = if (dashes != null) capCode(el.attrs["strokedashcap"]) else if (oneCap) capCode(start) else 0
        val lineJoin = joinCode(el)
        if (stroke == null) {
            // ECMA-388, 11.1: Path.Stroke is a brush of any kind, which paints the area of the stroke.
            // A gradient, image or visual brush fills the stroke's outline, its caps, joins and dashes
            // included, as PDF (#284) and SVG (#286) strokes with a pattern do (#746).
            if (width <= 0.0) return
            val outline = strokePath.strokeOutline(
                pdfStrokeStyle(width, lineCap, lineJoin, el.number("strokemiterlimit", 10.0), dashes, el.number("strokedashoffset", 0.0) * width),
            )
            val area = if (oneCap) outline else KitePath(outline.segments + figureCaps(strokePath, width / 2, start, end).segments)
            brushes.fill(strokeBrush, area, false, canvas, ctm, scope, depth + 1)
            return
        }
        canvas.strokePath(
            strokePath, ctm, stroke.color, width, alpha = stroke.alpha,
            dashArray = dashes,
            dashPhase = el.number("strokedashoffset", 0.0) * width,
            lineCap = lineCap,
            lineJoin = lineJoin,
            miterLimit = el.number("strokemiterlimit", 10.0),
        )
        if (!oneCap && width > 0.0) {
            val caps = figureCaps(strokePath, width / 2, start, end)
            if (caps.segments.isNotEmpty()) canvas.fillPath(caps, ctm, stroke.color, false, stroke.alpha)
        }
    }

    /** The canvas cap of an XPS cap name: Round is 1, Square 2, Flat 0, and Triangle, which no canvas has, round. */
    private fun capCode(name: String?): Int = when (name) { "Round", "Triangle" -> 1; "Square" -> 2; else -> 0 }

    /** The start and end caps of each open figure of [path], as shapes to fill, for a stroke of half width [half]. */
    private fun figureCaps(path: KitePath, half: Double, start: String?, end: String?): KitePath {
        val b = KitePath.Builder()
        var sx = 0.0; var sy = 0.0; var sdx = 0.0; var sdy = 0.0
        var x = 0.0; var y = 0.0; var dx = 0.0; var dy = 0.0
        var open = false
        var started = false
        fun finish() {
            if (open && started) {
                cap(b, sx, sy, -sdx, -sdy, half, start)
                cap(b, x, y, dx, dy, half, end)
            }
            open = false; started = false
        }
        fun step(fromX: Double, fromY: Double, toX: Double, toY: Double, endDx: Double, endDy: Double) {
            if (!started && (toX != fromX || toY != fromY)) { sdx = toX - fromX; sdy = toY - fromY; started = true }
            if (endDx != 0.0 || endDy != 0.0) { dx = endDx; dy = endDy }
        }
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> { finish(); sx = seg.x; sy = seg.y; x = seg.x; y = seg.y; open = true }
            is KitePath.Segment.LineTo -> { step(x, y, seg.x, seg.y, seg.x - x, seg.y - y); x = seg.x; y = seg.y }
            is KitePath.Segment.CurveTo -> {
                val first = if (seg.x1 != x || seg.y1 != y) seg.x1 to seg.y1 else seg.x2 to seg.y2
                step(x, y, first.first, first.second, seg.x3 - seg.x2, seg.y3 - seg.y2)
                if (seg.x3 == seg.x2 && seg.y3 == seg.y2) { dx = seg.x3 - seg.x1; dy = seg.y3 - seg.y1 }
                x = seg.x3; y = seg.y3
            }
            is KitePath.Segment.QuadTo -> {
                val first = if (seg.x1 != x || seg.y1 != y) seg.x1 to seg.y1 else seg.x2 to seg.y2
                step(x, y, first.first, first.second, seg.x2 - seg.x1, seg.y2 - seg.y1)
                x = seg.x2; y = seg.y2
            }
            KitePath.Segment.Close -> { open = false; started = false; x = sx; y = sy }
            else -> {}
        }
        finish()
        return b.build()
    }

    /** A cap of [name] at ([x], [y]) facing ([dx], [dy]), added to [b]: nothing for Flat. */
    private fun cap(b: KitePath.Builder, x: Double, y: Double, dx: Double, dy: Double, half: Double, name: String?) {
        val len = hypot(dx, dy)
        if (len == 0.0 || !len.isFinite()) return
        val ux = dx / len * half; val uy = dy / len * half
        val nx = -uy; val ny = ux
        when (name) {
            "Square" -> {
                b.moveTo(x + nx, y + ny); b.lineTo(x + nx + ux, y + ny + uy); b.lineTo(x - nx + ux, y - ny + uy); b.lineTo(x - nx, y - ny); b.close()
            }
            "Triangle" -> { b.moveTo(x + nx, y + ny); b.lineTo(x + ux, y + uy); b.lineTo(x - nx, y - ny); b.close() }
            "Round" -> {
                val k = 0.5522847498
                b.moveTo(x + nx, y + ny)
                b.curveTo(x + nx + ux * k, y + ny + uy * k, x + ux + nx * k, y + uy + ny * k, x + ux, y + uy)
                b.curveTo(x + ux - nx * k, y + uy - ny * k, x - nx + ux * k, y - ny + uy * k, x - nx, y - ny)
                b.close()
            }
        }
    }

    private fun drawGlyphs(
        el: KiteXmlNode.Element, base: String, scope: XpsResources,
        canvas: KiteCanvas, ctm: KiteMatrix, depth: Int,
    ) {
        val font = el.attrs["fonturi"]?.let { packageData.font(base, it) }
        // A cluster names its glyphs by a count, so without a bound a few letters of markup would make many (#1364).
        val most = el.attrs["unicodestring"].orEmpty().length + el.attrs["indices"].orEmpty().length
        val run = layoutGlyphs(el, font, textLines == null && linkPass == null && canvas.resolvesGlyphOutlines, most)
        if (run.fontSize <= 0 || !budget.take(run.glyphs.size)) return
        textLines?.let { lines -> extract(run, ctm)?.let { placed -> lines += placed; reading?.text(placed) }; return }
        if (linkPass != null) {
            // Each glyph's advance, from 0.2 em below the baseline to 0.8 em above it, as text boxes are.
            var box: KiteRectangle? = null
            for (placed in run.glyphs) {
                val width = placed.glyph.advanceWidth * run.fontSize / 1000.0
                val glyph = rectangle(KiteRectangle(0.0, -run.fontSize * 0.2, width, run.fontSize * 0.8)).rectangleBounds(ctm.concat(placed.transform))
                if (glyph != null) box = box?.union(glyph) ?: glyph
            }
            mark(box)
            return
        }
        val brush = property(el, "fill", base, scope) ?: return
        val solid = brushes.solid(brush)
        // Substitute text has no outline to fill with the brush. It stays readable in
        // one colour that stands for the brush (lenient salvage, #267).
        val substitute by lazy { brushes.representative(brush) }
        for (position in run.glyphs) {
            val transform = ctm.concat(position.transform)
            // A bold look that the font does not have is part of the outline, for each kind of brush (#1366).
            val glyph = position.glyph.let { plain ->
                val outline = plain.outline
                if (outline == null || !run.spec.bold || !run.embedded) plain
                else plain.copy(outline = bold.outline(font, plain.gid, outline, run.unitsPerEm))
            }
            val outline = glyph.outline
            if (solid != null) {
                canvas.drawGlyphs(listOf(glyph), run.fontSize, run.unitsPerEm, run.embedded, run.spec,
                    transform, solid.color, solid.alpha)
            } else if (outline != null) {
                val path = transformPath(outline, position.transform.concat(
                    KiteMatrix.scaling(run.fontSize / run.unitsPerEm, run.fontSize / run.unitsPerEm)))
                brushes.fill(brush, path, false, canvas, ctm, scope, depth + 1)
            } else {
                canvas.drawGlyphs(listOf(glyph), run.fontSize, run.unitsPerEm, run.embedded, run.spec,
                    transform, substitute.color, substitute.alpha)
            }
        }
    }

    private fun extract(run: XpsGlyphRun, ctm: KiteMatrix): XpsPlacedRun? {
        // The glyphs advance along the x axis of the element, which a transform can turn down the page (#1132).
        val vertical = abs(ctm.b) > abs(ctm.a)
        fun along(x: Double, y: Double): Double = ctm.transformPoint(x, y).let { if (vertical) it.second else it.first }
        val text = StringBuilder()
        val edges = ArrayList<Double>()
        val points = ArrayList<Pair<Double, Double>>()
        var last = 0.0
        var at = 0
        while (at < run.glyphs.size) {
            val position = run.glyphs[at]
            val chars = position.glyph.text
            var end = at + 1
            while (end < run.glyphs.size && run.glyphs[end].glyph.text.isEmpty()) end++
            if (chars.isEmpty()) { at = end; continue }
            val tail = run.glyphs[end - 1]
            val from = along(position.penX, position.penY)
            val to = along(tail.penX + tail.advance, tail.penY)
            for (i in chars.indices) edges.add(from + (to - from) * i / chars.length)
            last = to
            text.append(chars)
            for (index in at until end) {
                val placed = run.glyphs[index]
                val transform = ctm.concat(placed.transform)
                val width = placed.glyph.advanceWidth * run.fontSize / 1000.0
                for (x in listOf(0.0, width)) {
                    points.add(transform.transformPoint(x, -run.fontSize * 0.2))
                    points.add(transform.transformPoint(x, run.fontSize * 0.8))
                }
                points.add(ctm.transformPoint(placed.penX, placed.penY))
                points.add(ctm.transformPoint(placed.penX + placed.advance, placed.penY))
            }
            at = end
        }
        if (text.isEmpty()) return null
        edges.add(last)
        val line = KiteTextLine(text.toString(), KiteRectangle(points.minOf { it.first }, points.minOf { it.second },
            points.maxOf { it.first }, points.maxOf { it.second }), edges.toDoubleArray(), vertical)
        val first = run.glyphs.first()
        val across = if (vertical) ctm.c else ctm.d
        val straight = minOf(abs(ctm.a), abs(ctm.b)) <= maxOf(abs(ctm.a), abs(ctm.b)) * 0.01
        return XpsPlacedRun(
            line, edges.first(), last, ctm.transformPoint(first.penX, first.penY).let { if (vertical) it.first else it.second },
            run.fontSize * hypot(ctm.c, ctm.d), if (!straight || across == 0.0) 0 else if (across > 0) 1 else -1,
        )
    }

    /** The dictionaries of other parts that this render read, by the name of the part. */
    private val dictionaries = HashMap<String, KiteXmlNode.Element?>()

    private fun resources(el: KiteXmlNode.Element, base: String, parent: XpsResources): XpsResources {
        val local = el.elements().firstOrNull { it.tag == "${el.tag}.resources" } ?: return parent
        val own = HashMap<String, XpsResource>()
        // The page has the text of its own dictionaries once, but each element can name the same part again.
        fun read(dictionary: KiteXmlNode.Element, dictionaryBase: String, seen: Set<String>, depth: Int) {
            if (depth > 32 || !budget.takeRepeated()) return
            val named = seen.isNotEmpty()
            val source = dictionary.attrs["source"]?.let { resolvePart(dictionaryBase, it) }
            if (source != null && source.lowercase() !in seen) {
                dictionaries.getOrPut(source) { packageData.xml(source) }?.let { read(it, source, seen + source.lowercase(), depth + 1) }
            }
            for (child in dictionary.elements()) {
                if (!(if (named) budget.takeRepeated() else budget.take())) return
                if (child.tag == "resourcedictionary.mergeddictionaries") {
                    for (nested in child.elements()) read(nested, dictionaryBase, seen, depth + 1)
                } else child.attrs["key"]?.let { own[it] = XpsResource(child, dictionaryBase) }
            }
        }
        for (dictionary in local.elements()) read(dictionary, base, emptySet(), 0)
        return if (own.isEmpty()) parent else XpsResources(own, parent)
    }

    private fun geometry(el: KiteXmlNode.Element, name: String, scope: XpsResources): XpsGeometry? {
        el.attrs[name]?.let { raw ->
            resourceKey(raw)?.let { key -> return scope[key]?.node?.takeIf(budget::take)?.let(XpsPaths::parse) }
            return XpsPaths.parse(raw)
        }
        return el.elements().firstOrNull { it.tag == "${el.tag}.$name" }?.elements()?.firstOrNull()?.let(XpsPaths::parse)
    }
}

internal fun resourceKey(raw: String): String? = raw.trim().takeIf {
    it.startsWith("{StaticResource ") && it.endsWith('}')
}?.removePrefix("{StaticResource ")?.dropLast(1)?.trim()

/** How deep elements may nest, brushes and the elements inside them included. */
private const val MAX_DEPTH = 64

/** The box of what may paint anywhere. */
private val ANYWHERE = KiteRectangle(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)

private val STROKE_CAPS = listOf("strokestartlinecap", "strokeendlinecap", "strokedashcap")

internal fun property(el: KiteXmlNode.Element, name: String, base: String, scope: XpsResources): XpsResource? {
    el.attrs[name]?.let { raw ->
        resourceKey(raw)?.let { return scope[it] }
        return XpsResource(KiteXmlNode.Element("solidcolorbrush", mapOf("color" to raw)), base)
    }
    return el.elements().firstOrNull { it.tag == "${el.tag}.$name" }?.elements()?.firstOrNull()?.let { XpsResource(it, base) }
}

internal fun transform(el: KiteXmlNode.Element, scope: XpsResources, name: String = "transform"): KiteMatrix {
    el.attrs[name]?.let { raw ->
        matrix(raw)?.let { return it }
        resourceKey(raw)?.let { key -> scope[key]?.node?.attrs?.get("matrix")?.let(::matrix)?.let { return it } }
    }
    return el.elements().firstOrNull { it.tag == "${el.tag}.$name" }?.elements()?.firstOrNull()
        ?.attrs?.get("matrix")?.let(::matrix) ?: KiteMatrix.IDENTITY
}

internal fun rectangle(box: KiteRectangle): KitePath = KitePath.Builder().apply {
    rectangle(box.left, box.bottom, box.width, box.height)
}.build()

internal fun transformPath(path: KitePath, matrix: KiteMatrix): KitePath = KitePath(path.segments.map { segment ->
    fun p(x: Double, y: Double) = matrix.transformPoint(x, y)
    when (segment) {
        is KitePath.Segment.MoveTo -> p(segment.x, segment.y).let { KitePath.Segment.MoveTo(it.first, it.second) }
        is KitePath.Segment.LineTo -> p(segment.x, segment.y).let { KitePath.Segment.LineTo(it.first, it.second) }
        is KitePath.Segment.QuadTo -> {
            val a = p(segment.x1, segment.y1); val b = p(segment.x2, segment.y2)
            KitePath.Segment.QuadTo(a.first, a.second, b.first, b.second)
        }
        is KitePath.Segment.CurveTo -> {
            val a = p(segment.x1, segment.y1); val b = p(segment.x2, segment.y2); val c = p(segment.x3, segment.y3)
            KitePath.Segment.CurveTo(a.first, a.second, b.first, b.second, c.first, c.second)
        }
        KitePath.Segment.Close -> KitePath.Segment.Close
    }
})

