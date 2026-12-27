package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.pdfStrokeStyle
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Where each element of an SVG is, for a script that asks and a tap that lands (#1377): the box of
 * SVG 2, 8.10, the matrices of `getCTM`, the length of a path, whether a point is on an element,
 * the element at a point, and the places of the characters of a text.
 *
 * It reads the same styles and shapes and goes down the tree in the same way as [SvgImage.render],
 * so its answers are about the picture that the renderer draws. One element is read when it is
 * first asked for and kept, so the ten thousandth question about a map costs no more than the first.
 *
 * The tree may change under it. The host that changes it says so, with [attributeChanged],
 * [childChanged] and [textChanged], and only what the change can move is read again. The calls come
 * from one thread at a time.
 *
 * A rectangle here has its smaller y in [KiteRectangle.bottom], as the y of an SVG runs down.
 *
 * @param root the outermost `<svg>`.
 * @param hostStyle what the style sheets of the document around the SVG declare for an element, as
 *   [SvgImage.fromElement] takes it.
 * @param loadResource the bytes of the file that an `<image href>` names, for the size of a picture
 *   that has none of its own.
 * @param hostFont the font of the document around the SVG, which the lengths in `em` and `rem` count
 *   from, or null for the initial one.
 */
@KiteRawApi
public class SvgGeometry(
    public val root: KiteXmlNode.Element,
    private val hostStyle: ((KiteXmlNode.Element) -> String?)? = null,
    private val loadResource: ((String) -> ByteArray?)? = null,
    hostFont: SvgHostFont? = null,
) {
    init {
        require(root.tag.equals("svg", ignoreCase = true)) { "the root must be an <svg> element, not <${root.tag}>" }
    }

    /** The other SVGs of the document around this one, whose elements this one can show. Set before the first question. */
    internal var siblings: SvgSiblings? = null

    /** What [root] inherits from the document, which does not know the root of a copy. Set before the first question. */
    internal var inherited: SvgInherited? = hostFont?.let { SvgInherited(font = it) }

    /** The box that a document gives [root], in CSS pixels. Set before the first question. */
    internal var usedBox: Pair<Double, Double>? = null

    /** Whether the document around [root] draws its box with its transform, so that nothing here counts it. */
    internal var inDocument: Boolean = false

    private var made: SvgImage? = null
    private val nodes = HashMap<KiteXmlNode.Element, Node>()

    /** Moves with each change, so an answer that came through a reference such as `href="#a"` is read again. */
    private var epoch = 0

    /** An `<svg>` that no layout can size, as one with a width of zero, is measured as an empty one. */
    private val image: SvgImage
        get() = made ?: (SvgImage.build(root, hostStyle, live = true, siblings = siblings, inherited = inherited)
            ?: checkNotNull(SvgImage.build(KiteXmlNode.Element("svg", emptyMap()), null, live = true)))
            .let { own -> usedBox?.let { (w, h) -> own.inUsedBox(w, h, stretch = !inDocument) } ?: own }.also { made = it }

    /** The width of the image, in CSS pixels, as [SvgImage.width] gives it. */
    public val width: Double get() = image.width

    /** The height of the image, in CSS pixels. */
    public val height: Double get() = image.height

    /**
     * Counts in the box of [width] by [height] CSS pixels that a document gives [root], as [SvgImage.inUsedBox] does,
     * or in its own size when they are null. The document draws that box with the transform of [root], so
     * [imageMatrix], [imageBox] and [elementAt] count in the box before that transform.
     */
    public fun placeInDocument(width: Double?, height: Double?) {
        val box = if (width != null && height != null) width to height else null
        if (inDocument && box == usedBox) return
        inDocument = true
        usedBox = box
        reset()
    }

    /* ── changes ───────────────────────────────────────────────────────── */

    /** Reads [element] and what is under it again, after its attribute [name] changed. */
    public fun attributeChanged(element: KiteXmlNode.Element, name: String) {
        epoch++
        if (made?.measuresContent == true) return reset()
        val local = name.substringAfterLast(':').lowercase()
        when {
            element === root || element.tag == "style" -> return reset()
            // A selector of the document around the SVG may look at any element from here.
            hostStyle != null && (local == "class" || local == "id") -> return reset()
            made?.styles?.looksAround(local) == true -> return reset()
            local == "id" -> made?.forgetIds()
        }
        forget(element)
        forgetAbove(element.parent)
    }

    /** Reads [parent] again after [child] came into it or went out of it. */
    public fun childChanged(parent: KiteXmlNode.Element, child: KiteXmlNode.Element) {
        epoch++
        if (hostStyle != null || made?.measuresContent == true || made?.styles?.looksAround(null) == true) return reset()
        var ids = false
        val pending = arrayListOf(child)
        while (pending.isNotEmpty()) {
            val e = pending.removeAt(pending.lastIndex)
            if (e.tag == "style") return reset()
            if ("id" in e.attrs) ids = true
            for (c in e.children) if (c is KiteXmlNode.Element) pending += c
        }
        if (ids) made?.forgetIds()
        forget(child)
        nodes[parent]?.children = null
        forgetAbove(parent)
    }

    /** Reads [parent] again after the text in it changed. */
    public fun textChanged(parent: KiteXmlNode.Element) {
        epoch++
        if (parent.tag == "style" || made?.measuresContent == true || made?.styles?.looksAround(null) == true) reset() else forgetAbove(parent)
    }

    /** Reads everything again. */
    public fun reset() {
        epoch++
        made = null
        nodes.clear()
    }

    private fun forget(element: KiteXmlNode.Element) {
        val pending = arrayListOf(element)
        while (pending.isNotEmpty()) {
            val e = pending.removeAt(pending.lastIndex)
            // The style of an element is its own. What it inherits is in the nodes.
            if (e === element) made?.styles?.forget(e)
            nodes.remove(e)
            for (c in e.children) if (c is KiteXmlNode.Element) pending += c
        }
        element.parent?.let { nodes[it]?.children = null }
    }

    /** What the elements from [element] up know of their content goes. Their own places stay. */
    private fun forgetAbove(element: KiteXmlNode.Element?) {
        var at = element
        while (at != null) {
            nodes[at]?.let { it.fillBox = null; it.fillKnown = false; it.chars = null }
            at = at.parent
        }
    }

    /* ── the elements in their places ──────────────────────────────────── */

    /**
     * One element where the walk of the renderer meets it: [toParent] takes its user space to its
     * parent's, [toViewport] to the nearest viewport's and [toImage] to the image's. An instance that
     * a `<use>` makes has nodes of its own, whose [owner] is that `<use>` (SVG 2, 5.6).
     */
    private class Node(
        val el: KiteXmlNode.Element,
        val paint: SvgImage.Paint,
        /** What the children inherit: another paint inside a viewport, whose size their percentages take. */
        val inner: SvgImage.Paint,
        val toParent: KiteMatrix,
        val toViewport: KiteMatrix,
        val toImage: KiteMatrix,
        /** The viewport that clips the content, as a rectangle under a matrix to the image. */
        val window: Pair<DoubleArray, KiteMatrix>?,
        val opensViewport: Boolean,
        val events: String,
        val owner: KiteXmlNode.Element?,
        val uses: List<KiteXmlNode.Element>,
        val depth: Int,
    ) {
        val tag: String = el.tag.lowercase()
        var children: List<Node>? = null
        var fillBox: DoubleArray? = null
        var fillKnown = false
        var chars: List<SvgImage.TextChar>? = null
        var length: PathLength? = null
        var fill: List<PathPiece>? = null
        var stroke: List<PathPiece>? = null
        /** The regions that the element is clipped to, one inside the other. */
        var clips: List<Clip> = emptyList()
        var clipKnown = false
        /** True once an answer kept here came through a reference to another element. */
        var refers = false
        var epoch = 0
        val fromImage: KiteMatrix? by lazy(LazyThreadSafetyMode.NONE) { inverse(toImage) }
        var shape: KitePath? = null
        var shapeKnown = false
    }

    private class Clip(val pieces: List<PathPiece>, val evenOdd: Boolean, val box: DoubleArray?)

    /** [node] without the answers that a change elsewhere may have moved. */
    private fun fresh(node: Node): Node {
        if (node.refers && node.epoch != epoch) {
            node.fillBox = null; node.fillKnown = false; node.chars = null; node.clips = emptyList(); node.clipKnown = false
            if (node.tag == "use") node.children = null
        }
        node.epoch = epoch
        return node
    }

    private fun attribute(el: KiteXmlNode.Element, name: String): String? = el.attrs[name] ?: el.attrs[name.lowercase()]

    private fun boxOf(el: KiteXmlNode.Element): DoubleArray? =
        attribute(el, "viewBox")?.let { SvgImage.numbers(it) }?.takeIf { it.size >= 4 && it[2] > 0 && it[3] > 0 }

    private fun rootNode(): Node = nodes.getOrPut(root) {
        val vb = image.viewBox?.takeIf { it[2] > 0 && it[3] > 0 }
        val fit = image.outerFit()?.matrix ?: KiteMatrix.IDENTITY
        val outside = SvgImage.Paint(units = image.baseUnits, viewportWidth = vb?.get(2) ?: width, viewportHeight = vb?.get(3) ?: height)
        image.rootPaint = outside
        val paint = image.resolvePaint(root, outside, container = true)
        val m = if (inDocument) fit else fit.concat(transformOf(root, paint, 0))
        Node(
            root, paint, paint, m, m, m, doubleArrayOf(0.0, 0.0, width, height) to KiteMatrix.IDENTITY, opensViewport = true,
            events = eventsOf(root, "auto", null), owner = null, uses = emptyList(), depth = 0,
        )
    }

    private fun transformOf(el: KiteXmlNode.Element, paint: SvgImage.Paint, depth: Int): KiteMatrix =
        if (SvgImage.isTextPart(el)) KiteMatrix.IDENTITY else image.transformOf(el, paint, depth) ?: KiteMatrix.IDENTITY

    /** The matrix that [element] has of its own, as the renderer reads it. */
    internal fun ownMatrix(element: KiteXmlNode.Element): KiteMatrix = nodeOf(element).let { transformOf(element, it.paint, it.depth) }

    /** What a transform of [element] counts from. */
    internal fun transformBox(element: KiteXmlNode.Element): SvgBox = nodeOf(element).let { image.transformBox(element, it.paint, it.depth) }

    private fun eventsOf(el: KiteXmlNode.Element, inherited: String, scope: SvgVariables?): String =
        image.styleOrAttr(el, "pointer-events", scope)?.trim()?.lowercase()?.takeUnless { it == "inherit" || it.isEmpty() } ?: inherited

    /** The node of [el] at its own place in the tree. A tree outside the SVG is read as if it stood in its root. */
    private fun nodeOf(el: KiteXmlNode.Element): Node {
        nodes[el]?.let { return fresh(it) }
        val chain = ArrayList<KiteXmlNode.Element>()
        var at: KiteXmlNode.Element? = el
        while (at != null && at !== root && at !in nodes && !at.tag.startsWith('#')) { chain += at; at = at.parent }
        var node = at?.let { nodes[it] } ?: rootNode()
        for (e in chain.asReversed()) node = place(e, node, node.owner, node.uses).also { nodes[e] = it }
        return node
    }

    /**
     * The node of [el] inside [parent], or as the instance that the `<use>` [parent] makes of it. With a
     * paint that is [given], it is without its own transform, which waits for the box of this node.
     */
    private fun place(
        el: KiteXmlNode.Element, parent: Node, owner: KiteXmlNode.Element?, uses: List<KiteXmlNode.Element>, given: SvgImage.Paint? = null,
    ): Node {
        val tag = el.tag.lowercase()
        val ofUse = parent.tag == "use"
        // An instance inherits from its use, a nested svg its size too (SVG 2, 5.6).
        val from = if (!ofUse) parent.inner else if (tag == "symbol") image.underUse(parent.el, parent.paint) else image.targetPaint(parent.el, el, parent.paint)
        val paint = given ?: image.resolvePaint(el, from, tag in SvgImage.CONTAINERS || tag == "symbol")
        // SVG 2, 5.6: the x and y of a use move what it shows, after its own transform.
        var toParent = if (ofUse) KiteMatrix.translation(image.num(parent.el, "x", parent.paint), image.num(parent.el, "y", parent.paint)) else KiteMatrix.IDENTITY
        if (tag != "symbol" && given == null) toParent = toParent.concat(transformOf(el, paint.copy(useTargets = uses), parent.depth + 1))
        var window: Pair<DoubleArray, KiteMatrix>? = null
        var inner = paint
        val opens = tag == "svg" || (tag == "symbol" && ofUse)
        if (opens) {
            // A nested svg takes its own size, and a symbol that of the use (SVG 2, 5.5 and 8.2).
            val sized = if (tag == "svg") el else parent.el
            val base = if (tag == "svg") paint else parent.paint
            fun size(name: String, whole: Double) = image.viewportSide(sized, name, base, whole) ?: whole
            val w = paint.useSize?.width ?: size("width", base.viewportWidth)
            val h = paint.useSize?.height ?: size("height", base.viewportHeight)
            if (tag == "svg") toParent = toParent.concat(KiteMatrix.translation(image.num(el, "x", paint), image.num(el, "y", paint)))
            // One without a size shows nothing, whatever its overflow says.
            if (image.clipsOverflow(el) || w <= 0.0 || h <= 0.0) window = doubleArrayOf(0.0, 0.0, w, h) to parent.toImage.concat(toParent)
            val vb = boxOf(el)
            if (vb != null && w > 0 && h > 0) toParent = toParent.concat(image.viewBoxFit(vb, w, h, attribute(el, "preserveAspectRatio")).matrix)
            inner = paint.copy(viewportWidth = vb?.get(2) ?: w, viewportHeight = vb?.get(3) ?: h, useSize = null)
        }
        return Node(
            el, paint, inner, toParent,
            // The matrix of a viewport's content starts again at the viewport, whose own is in it (SVG 2, 8.10).
            toViewport = (if (parent.opensViewport) parent.toParent else parent.toViewport).concat(toParent),
            toImage = parent.toImage.concat(toParent), window = window, opensViewport = opens || tag == "symbol",
            events = eventsOf(el, parent.events, paint.variables), owner = owner, uses = uses, depth = parent.depth + 1,
        ).also { it.epoch = epoch }
    }

    /** What [node] draws from, in the order it draws: the children that the renderer walks. */
    private fun childrenOf(node: Node): List<Node> {
        fresh(node).children?.let { return it }
        if (node.depth >= SvgImage.MAX_DEPTH) return emptyList()
        val out: List<Node> = when (node.tag) {
            "use" -> {
                node.refers = true
                val target = node.el.attrs["href"]?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() }?.let { image.find(it, node.el) }
                if (target == null || image.refersBack(node.el, target, node.paint.copy(useTargets = node.uses))) emptyList()
                else if (target.tag.lowercase() != "symbol" && !isDrawn(target, image.underUse(node.el, node.paint))) emptyList()
                else listOf(place(target, node, node.owner ?: node.el, node.uses + node.el + target)).filterNot(::isClosed)
            }
            "switch" -> listOfNotNull(image.firstPassingChild(node.el)).filter { isDrawn(it, node.inner) }.map { child(it, node) }
            in HOLDERS -> node.el.children.filterIsInstance<KiteXmlNode.Element>().filter { isDrawn(it, node.inner) }.map { child(it, node) }.filterNot(::isClosed)
            else -> emptyList()
        }
        node.children = out
        return out
    }

    private fun child(el: KiteXmlNode.Element, parent: Node): Node {
        if (parent.owner != null || parent.tag == "use") return place(el, parent, parent.owner, parent.uses)
        nodes[el]?.let { return it }
        return place(el, parent, null, parent.uses).also { nodes[el] = it }
    }

    private fun isDrawn(el: KiteXmlNode.Element, parent: SvgImage.Paint): Boolean =
        el.tag.lowercase().let { it in SvgImage.RENDERABLE || it == "foreignobject" } && !image.isDisplayNone(el, image.scopeUnder(el, parent))

    /** A viewport of no size draws nothing (SVG 2, 8.2). */
    private fun isClosed(node: Node): Boolean = node.window?.first?.let { it[2] <= 0.0 || it[3] <= 0.0 } == true

    /** Whether `display: none` on [el] or above it takes the element out of the picture. */
    private fun isGone(el: KiteXmlNode.Element): Boolean {
        var at: KiteXmlNode.Element? = el
        while (at != null && at !== root && !at.tag.startsWith('#')) { if (image.isDisplayNone(at)) return true; at = at.parent }
        return false
    }

    /* ── boxes ─────────────────────────────────────────────────────────── */

    /**
     * The bounding box of [element] in its own user space (SVG 2, 8.10): the [fill], the [stroke]
     * and the [markers] that count, cut by its clip path for [clipped]. Null for an element that is
     * not displayed or that has no geometry. One that is in the tree and not drawn, such as a shape
     * in `<defs>`, has the box it would have.
     */
    public fun boundingBox(
        element: KiteXmlNode.Element, fill: Boolean = true, stroke: Boolean = false, markers: Boolean = false, clipped: Boolean = false,
    ): KiteRectangle? {
        if (isGone(element)) return null
        val node = nodeOf(element)
        val box = (if (SvgImage.isTextPart(element)) textBox(node) else box(node, Parts(fill, stroke, markers, clipped), Budget()))
            ?: (if (fill) emptyBox(node) else null)
        return box?.let { KiteRectangle(it[0], it[1], it[2], it[3]) }
    }

    /** The bounding box of the fill of [element] in the space of the image, as `getBoundingClientRect` takes it in browsers. Null for an element that does not draw. */
    public fun imageBox(element: KiteXmlNode.Element): KiteRectangle? {
        var at: KiteXmlNode.Element? = element
        // What these hold draws only where something refers to it.
        while (at != null && at !== root) { if (at.tag.lowercase() in NEVER_DRAWN) return null; at = at.parent }
        val box = boundingBox(element) ?: return null
        return moved(doubleArrayOf(box.left, box.bottom, box.right, box.top), nodeOf(element).toImage).let { KiteRectangle(it[0], it[1], it[2], it[3]) }
    }

    private class Parts(val fill: Boolean, val stroke: Boolean, val markers: Boolean, val clipped: Boolean) {
        val plain: Boolean get() = fill && !stroke && !markers && !clipped
    }

    private class Budget(var left: Int = SvgImage.MAX_RENDER_ELEMENTS)

    private fun box(node: Node, parts: Parts, budget: Budget): DoubleArray? {
        fresh(node)
        if (parts.plain && node.fillKnown) return node.fillBox
        if (--budget.left < 0) return null
        var out: DoubleArray? = null
        fun add(b: DoubleArray?) {
            if (b == null) return
            val a = out
            out = if (a == null) b else doubleArrayOf(min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3]))
        }
        if (node.tag == "use" || node.tag == "switch" || node.tag in HOLDERS) {
            for (c in childrenOf(node)) {
                add(box(c, parts, budget)?.let { moved(it, c.toParent) })
                if (c.refers) node.refers = true
            }
        } else {
            if (parts.fill) add(fillOf(node))
            if (parts.stroke) add(strokeBox(node))
            if (parts.markers) add(markerBox(node))
        }
        if (parts.clipped) {
            // The window is in the space before the viewBox, so its box comes back through both matrices.
            node.window?.let { (w, m) -> node.fromImage?.let { inv -> out = out?.let { b -> cut(b, moved(w, inv.concat(m))) } } }
            for (clip in clipsOf(node)) out = out?.let { b -> clip.box?.let { cut(b, it) } }
        }
        if (parts.plain) { node.fillBox = out; node.fillKnown = true }
        return out
    }

    private fun cut(a: DoubleArray, b: DoubleArray): DoubleArray? =
        doubleArrayOf(max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])).takeIf { it[0] <= it[2] && it[1] <= it[3] }

    /** The box of what [node] itself fills: null for a shape that a size of zero disables (SVG 2, 10.2 to 10.4). */
    private fun fillOf(node: Node): DoubleArray? = when (node.tag) {
        "rect", "foreignobject" -> sides(node).takeIf { it[2] > 0 && it[3] > 0 }?.let(::corners)
        "image" -> pictureBox(node)?.takeIf { it[2] > 0 && it[3] > 0 }?.let(::corners)
        "text" -> textBox(node)
        else -> shape(node)?.let { PathGeometry.bounds(it) }
    }

    /** What browsers answer for a shape that draws nothing: its place, with the size it has. */
    private fun emptyBox(node: Node): DoubleArray? = when (node.tag) {
        "rect", "foreignobject" -> corners(sides(node))
        "image" -> pictureBox(node)?.let(::corners)
        "circle", "ellipse" -> {
            val x = image.num(node.el, "cx", node.paint)
            val y = image.num(node.el, "cy", node.paint)
            doubleArrayOf(x, y, x, y)
        }
        else -> null
    }

    private fun sides(node: Node): DoubleArray {
        fun of(name: String) = image.num(node.el, name, node.paint)
        return doubleArrayOf(of("x"), of("y"), of("width"), of("height"))
    }

    private fun corners(s: DoubleArray) = doubleArrayOf(s[0], s[1], s[0] + max(0.0, s[2]), s[1] + max(0.0, s[3]))

    /** The x, y, width and height of an `<image>`. A side that it does not give comes from its picture (SVG 2, 12.2). */
    private fun pictureBox(node: Node): DoubleArray? {
        val el = node.el
        val p = node.paint
        val w = el.attrs["width"]?.let { SvgImage.imageSizeOrNull(it, p.units, p.viewportWidth) }
        val h = el.attrs["height"]?.let { SvgImage.imageSizeOrNull(it, p.units, p.viewportHeight) }
        val x = image.num(el, "x", p)
        val y = image.num(el, "y", p)
        if (w != null && h != null) return doubleArrayOf(x, y, w, h)
        val href = el.attrs["href"]?.trim()?.takeIf { it.isNotEmpty() } ?: return doubleArrayOf(x, y, w ?: 0.0, h ?: 0.0)
        val size = pictures.getOrPut(href) {
            image.pictureOf(href, SvgImage.Resources(loadResource))?.let { it.width to it.height } ?: (0.0 to 0.0)
        }
        val (iw, ih) = size
        return doubleArrayOf(
            x, y,
            w ?: h?.let { if (ih > 0) it * iw / ih else iw } ?: iw,
            h ?: w?.let { if (iw > 0) it * ih / iw else ih } ?: ih,
        )
    }

    private val pictures = HashMap<String, Pair<Double, Double>>()

    /** The geometry of a basic shape or a path, or null for an element that is neither. */
    private fun shape(node: Node): KitePath? {
        if (node.shapeKnown) return node.shape
        node.shapeKnown = true
        node.shape = if (node.tag == "line") {
            fun of(name: String) = image.num(node.el, name, node.paint)
            KitePath.Builder().apply { moveTo(of("x1"), of("y1")); lineTo(of("x2"), of("y2")) }.build()
        } else {
            image.shapeOf(node.el, node.paint)
        }
        return node.shape
    }

    private fun paintsFill(node: Node): Boolean = node.paint.fill != null || node.paint.fillRef != null

    private fun paintsStroke(node: Node): Boolean = node.paint.strokeW > 0.0 && (node.paint.stroke != null || node.paint.strokeRef != null)

    /** The area that a stroke of [node] covers, whether or not it has a paint. */
    private fun strokePieces(node: Node): List<PathPiece> = node.stroke ?: run {
        val p = node.paint
        val path = shape(node)
        if (path == null || p.strokeW <= 0.0) emptyList()
        else image.dashesOf(path, p)?.let { (dash, phase) ->
            PathGeometry.pieces(
                path.strokeOutline(pdfStrokeStyle(p.strokeW, p.lineCap, p.lineJoin, p.miterLimit, dash, phase), tolerance = min(0.05, p.strokeW / 100)),
                closed = true,
            )
        }.orEmpty()
    }.also { node.stroke = it }

    private fun strokeBox(node: Node): DoubleArray? {
        if (!paintsStroke(node)) return null
        if (node.tag == "text") {
            val half = node.paint.strokeW / 2
            return textBox(node)?.let { doubleArrayOf(it[0] - half, it[1] - half, it[2] + half, it[3] + half) }
        }
        return boxAround(strokePieces(node))
    }

    private fun boxAround(pieces: List<PathPiece>): DoubleArray? {
        if (pieces.isEmpty()) return null
        return doubleArrayOf(pieces.minOf { it.xs.min() }, pieces.minOf { it.ys.min() }, pieces.maxOf { it.xs.max() }, pieces.maxOf { it.ys.max() })
    }

    private fun markerBox(node: Node): DoubleArray? {
        if (node.tag !in MARKED) return null
        val path = shape(node) ?: return null
        val canvas = BoxCanvas()
        node.refers = true
        rootNode()
        image.drawMarkers(node.el, path, KiteMatrix.IDENTITY, node.paint, canvas, SvgImage.Resources(), 0, null)
        return canvas.box
    }

    private var clipWork = ClipWork()
    private var clipEpoch = -1

    /** The clip paths worked out since the last change of the document. */
    private fun clipWork(): ClipWork {
        if (clipEpoch != epoch) { clipEpoch = epoch; clipWork = ClipWork() }
        return clipWork
    }

    private fun clipsOf(node: Node): List<Clip> {
        fresh(node)
        if (node.clipKnown) return node.clips
        node.clipKnown = true
        if (image.styleOrAttr(node.el, "clip-path", node.paint.variables) == null) return emptyList()
        node.refers = true
        // No face gives its outlines here, so a text clips to the boxes of its letters.
        node.clips = image.clipPathsOf(node.el, KiteMatrix.IDENTITY, node.paint, BoxCanvas(), SvgImage.Resources(loadResource), clipWork()).map {
            Clip(PathGeometry.pieces(it.path, closed = true), it.evenOdd, PathGeometry.bounds(it.path))
        }
        return node.clips
    }

    /* ── matrices ──────────────────────────────────────────────────────── */

    /** The matrix from the user space of [element] to its nearest viewport, as `getCTM` answers it (SVG 2, 8.10). */
    public fun viewportMatrix(element: KiteXmlNode.Element): KiteMatrix = nodeOf(element).toViewport

    /** The matrix from the user space of [element] to the image, whose top left corner is the origin. */
    public fun imageMatrix(element: KiteXmlNode.Element): KiteMatrix = nodeOf(element).toImage

    /** What the lengths of [element] refer to: the font size, then the width and the height of its viewport, in user units (SVG 2, 8.9). */
    public fun unitsOf(element: KiteXmlNode.Element): DoubleArray {
        val p = nodeOf(element).paint
        return if (element === root) doubleArrayOf(p.fontSize, width, height) else doubleArrayOf(p.fontSize, p.viewportWidth, p.viewportHeight)
    }

    /**
     * The value of the property [name] that the renderer reads for [element], as its style or its
     * attributes write it, or that of the nearest element above for one that inherits. Null when
     * none declares it, or when the renderer does not read that property.
     */
    public fun styleOf(element: KiteXmlNode.Element, name: String): String? {
        var at: KiteXmlNode.Element? = element
        while (at != null) {
            image.styleOrAttr(at, name)?.trim()?.takeIf { it.isNotEmpty() && it != "inherit" }?.let { return it }
            if (name !in INHERITED || at === root) return null
            at = at.parent
        }
        return null
    }

    /* ── paths ─────────────────────────────────────────────────────────── */

    private fun lengthOf(element: KiteXmlNode.Element): PathLength? {
        val node = nodeOf(element)
        node.length?.let { return it }
        val path = shape(node)?.takeIf { it.segments.isNotEmpty() } ?: sides(node).takeIf { node.tag == "rect" && it[2] >= 0 && it[3] >= 0 }?.let {
            // A side of zero stops the drawing. The outline still has a length for browsers.
            KitePath.Builder().apply { rectangle(it[0], it[1], it[2], it[3]) }.build()
        }
        return path?.let { PathLength(it) }?.also { node.length = it }
    }

    /** The outline of a path or a basic shape in its own user space, or null for another element. */
    internal fun outlineOf(element: KiteXmlNode.Element): KitePath? = shape(nodeOf(element))?.takeIf { it.segments.isNotEmpty() }

    /** The length of the outline of [element], a basic shape as the path that SVG 2, 10 gives it, or 0 for another element. */
    public fun length(element: KiteXmlNode.Element): Double = lengthOf(element)?.total ?: 0.0

    /** The point [distance] along the outline of [element], held between its ends, or null when it has no outline. */
    public fun pointAt(element: KiteXmlNode.Element, distance: Double): Pair<Double, Double>? = lengthOf(element)?.at(distance)

    /** Whether the point, in the user space of [element], is in its fill by its `fill-rule`, painted or not. */
    public fun isInFill(element: KiteXmlNode.Element, x: Double, y: Double): Boolean = inFill(nodeOf(element), x, y)

    /** Whether the point, in the user space of [element], is in the area its stroke covers, painted or not. */
    public fun isInStroke(element: KiteXmlNode.Element, x: Double, y: Double): Boolean = inStroke(nodeOf(element), x, y)

    private fun inFill(node: Node, x: Double, y: Double): Boolean {
        val pieces = node.fill ?: PathGeometry.pieces(shape(node) ?: return false, closed = true).also { node.fill = it }
        return PathGeometry.contains(pieces, x, y, node.paint.evenOdd)
    }

    private fun inStroke(node: Node, x: Double, y: Double): Boolean = PathGeometry.contains(strokePieces(node), x, y, evenOdd = false)

    /* ── the element at a point ────────────────────────────────────────── */

    /**
     * The topmost element that takes a tap at the point, in the space of the image, or null where
     * none does: under `pointer-events`, `visibility`, `display`, the clip paths and the viewports
     * (SVG 2, 15.6). What a `<use>` shows answers with the `<use>`, and a character with the
     * `<tspan>` that holds it.
     */
    public fun elementAt(x: Double, y: Double): KiteXmlNode.Element? = ArrayList<KiteXmlNode.Element>().also { hit(rootNode(), x, y, it, all = false) }.firstOrNull()

    /** Every element that takes a tap at the point, the topmost first. */
    public fun elementsAt(x: Double, y: Double): List<KiteXmlNode.Element> =
        ArrayList<KiteXmlNode.Element>().also { hit(rootNode(), x, y, it, all = true) }.distinct()

    /** Adds what [node] has at the point, in image space, to [out], the topmost first. Answers whether the search is over. */
    private fun hit(node: Node, x: Double, y: Double, out: MutableList<KiteXmlNode.Element>, all: Boolean): Boolean {
        val back = fresh(node).fromImage ?: return false
        node.window?.let { (w, m) ->
            val inv = inverse(m) ?: return false
            val wx = inv.transformX(x, y)
            val wy = inv.transformY(x, y)
            if (wx < w[0] || wy < w[1] || wx > w[2] || wy > w[3]) return false
        }
        val ux = back.transformX(x, y)
        val uy = back.transformY(x, y)
        if (clipsOf(node).any { !PathGeometry.contains(it.pieces, ux, uy, it.evenOdd) }) return false
        if (node.tag == "use" || node.tag == "switch" || node.tag in HOLDERS) {
            val children = childrenOf(node)
            for (i in children.indices.reversed()) if (hit(children[i], x, y, out, all) && !all) return true
            if (node.events != "bounding-box" || !inBox(box(node, FILL, Budget()), ux, uy)) return false
            out += node.owner ?: node.el
            return !all
        }
        val found = when (node.tag) {
            // The renderer draws no foreignObject, so a tap goes to what is seen in its place.
            "foreignobject" -> return false
            "text" -> characterAt(node, ux, uy) ?: return false
            else -> if (takes(node, ux, uy)) node.el else return false
        }
        out += node.owner ?: found
        return !all
    }

    /** Whether the shape or picture of [node] takes a pointer at the point in its user space (SVG 2, 15.6). */
    private fun takes(node: Node, x: Double, y: Double): Boolean {
        val mode = node.events
        if (mode == "none") return false
        if (mode == "bounding-box") return inBox(box(node, FILL, Budget()), x, y)
        if (mode !in ANY_VISIBILITY && !node.paint.visible) return false
        if (node.tag == "image") return inBox(box(node, FILL, Budget()), x, y)
        val fill = when (mode) {
            "all", "fill", "visible", "visiblefill" -> true
            "stroke", "visiblestroke" -> false
            else -> node.tag != "line" && paintsFill(node)
        }
        val stroke = when (mode) {
            "all", "stroke", "visible", "visiblestroke" -> true
            "fill", "visiblefill" -> false
            else -> paintsStroke(node)
        }
        // The box answers for most shapes of a large picture without a look at their curves.
        val reach = if (stroke) node.paint.strokeW * max(1.0, node.paint.miterLimit) else 0.0
        val b = box(node, FILL, Budget()) ?: return false
        if (x < b[0] - reach || y < b[1] - reach || x > b[2] + reach || y > b[3] + reach) return false
        return (fill && inFill(node, x, y)) || (stroke && inStroke(node, x, y))
    }

    private fun inBox(b: DoubleArray?, x: Double, y: Double): Boolean = b != null && x >= b[0] && y >= b[1] && x <= b[2] && y <= b[3]

    /** The element of the character of [node], a `<text>`, that the point is on, by the character's cell (SVG 2, 15.6). */
    private fun characterAt(node: Node, x: Double, y: Double): KiteXmlNode.Element? {
        if (node.events == "none") return null
        for (c in charsOf(node).asReversed()) {
            if (c.pathHidden || !inCell(c, x, y)) continue
            val events = if (c.owner === node.el) node.events else ownEvents(c.owner, node)
            val shown = events in ANY_VISIBILITY || c.paint.visible
            val painted = when (events) {
                "none" -> false
                "auto", "painted", "visiblepainted" -> c.paint.fill != null || c.paint.fillRef != null || c.paint.stroke != null || c.paint.strokeRef != null
                else -> true
            }
            if (shown && painted) return c.owner
        }
        return null
    }

    private fun ownEvents(part: KiteXmlNode.Element, text: Node): String {
        val chain = ArrayList<KiteXmlNode.Element>()
        var at: KiteXmlNode.Element? = part
        while (at != null && at !== text.el) { chain += at; at = at.parent }
        return chain.foldRight(text.events) { e, inherited -> eventsOf(e, inherited, null) }
    }

    /**
     * Whether the box of [element] meets [area], or for [enclosed] lies in it whole, an area in the
     * space that `getCTM` maps to for a child of the viewport [viewport], as browsers read
     * `checkIntersection` and `checkEnclosure` (SVG 2, 5.12): that of the image for the root.
     */
    public fun isIn(area: KiteRectangle, viewport: KiteXmlNode.Element, element: KiteXmlNode.Element, enclosed: Boolean): Boolean {
        val tag = element.tag.lowercase()
        if (tag !in GRAPHICS || tag == "g" || isGone(element)) return false
        val b = box(nodeOf(element), FILL, Budget()) ?: return false
        val around = viewport.parent?.takeIf { viewport !== root }?.let { nodeOf(it).toImage } ?: KiteMatrix.IDENTITY
        val m = inverse(around)?.concat(nodeOf(element).toImage) ?: return false
        val xs = doubleArrayOf(m.transformX(b[0], b[1]), m.transformX(b[2], b[1]), m.transformX(b[2], b[3]), m.transformX(b[0], b[3]))
        val ys = doubleArrayOf(m.transformY(b[0], b[1]), m.transformY(b[2], b[1]), m.transformY(b[2], b[3]), m.transformY(b[0], b[3]))
        if (enclosed) return xs.min() >= area.left && xs.max() <= area.right && ys.min() >= area.bottom && ys.max() <= area.top
        if (xs.max() < area.left || xs.min() > area.right || ys.max() < area.bottom || ys.min() > area.top) return false
        // The two shapes are convex, so a side of the turned box parts them or nothing does.
        val ax = doubleArrayOf(area.left, area.right, area.right, area.left)
        val ay = doubleArrayOf(area.bottom, area.bottom, area.top, area.top)
        for (i in 0..1) {
            val nx = ys[i] - ys[i + 1]
            val ny = xs[i + 1] - xs[i]
            if (nx == 0.0 && ny == 0.0) continue
            val mine = DoubleArray(4) { xs[it] * nx + ys[it] * ny }
            val theirs = DoubleArray(4) { ax[it] * nx + ay[it] * ny }
            if (mine.max() < theirs.min() || mine.min() > theirs.max()) return false
        }
        return true
    }

    /* ── text ──────────────────────────────────────────────────────────── */

    private fun charsOf(text: Node): List<SvgImage.TextChar> = fresh(text).chars ?: image.layoutChars(text.el, text.paint, 0).also {
        text.chars = it
        // A textPath takes its places from the path that it names.
        if (it.any { c -> c.onPath != null }) text.refers = true
    }

    /** The characters of [element], a `<text>` or a part of one, where the `<text>` puts them. */
    private fun charsIn(node: Node): List<SvgImage.TextChar> {
        var text: KiteXmlNode.Element? = node.el
        while (text != null && !text.tag.equals("text", ignoreCase = true)) text = text.parent
        if (text == null) return emptyList()
        val all = charsOf(if (text === node.el) node else nodeOf(text))
        if (text === node.el) return all
        return all.filter { c ->
            var at: KiteXmlNode.Element? = c.owner
            while (at != null && at !== node.el && at !== text) at = at.parent
            at === node.el
        }
    }

    private fun ascent(c: SvgImage.TextChar): Double = SvgText.metrics(c.paint.fontSpec).first * c.paint.fontSize
    private fun descent(c: SvgImage.TextChar): Double = SvgText.metrics(c.paint.fontSpec).second * c.paint.fontSize

    /** The cell of a character: its advance wide, and from the ascent to the descent of its font high (SVG 2, 11.1). */
    private fun cell(c: SvgImage.TextChar): DoubleArray {
        val box = doubleArrayOf(c.penX, c.penY + c.lift - ascent(c), c.penX + c.advance, c.penY + c.lift + descent(c))
        return if ((c.rotate ?: 0.0) == 0.0) box else moved(box, turn(c))
    }

    private fun turn(c: SvgImage.TextChar): KiteMatrix {
        val r = (c.rotate ?: 0.0) * PI / 180
        return KiteMatrix.translation(c.penX, c.penY).concat(KiteMatrix(cos(r), sin(r), -sin(r), cos(r), 0.0, 0.0)).concat(KiteMatrix.translation(-c.penX, -c.penY))
    }

    private fun inCell(c: SvgImage.TextChar, x: Double, y: Double): Boolean {
        val r = -(c.rotate ?: 0.0) * PI / 180
        val dx = (x - c.penX) * cos(r) - (y - c.penY) * sin(r)
        val dy = (x - c.penX) * sin(r) + (y - c.penY) * cos(r)
        return dx >= 0 && dx <= c.advance && dy >= c.lift - ascent(c) && dy <= c.lift + descent(c)
    }

    private fun textBox(node: Node): DoubleArray? {
        var out: DoubleArray? = null
        for (c in charsIn(node)) {
            if (c.pathHidden) continue
            val b = cell(c)
            val a = out
            out = if (a == null) b else doubleArrayOf(min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3]))
        }
        return out
    }

    /** How many characters of [element], a `<text>` or a part of one, a script can name: white space that collapses is none (SVG 2, 11.10). */
    public fun charCount(element: KiteXmlNode.Element): Int = charsIn(nodeOf(element)).size

    /** The advances of [count] characters of [element] from [from] on, together. */
    public fun textLength(element: KiteXmlNode.Element, from: Int = 0, count: Int = Int.MAX_VALUE): Double {
        val chars = charsIn(nodeOf(element))
        var sum = 0.0
        for (i in max(0, from) until min(chars.size.toLong(), from.toLong() + count).toInt()) if (!chars[i].joined) sum += chars[i].advance
        return sum
    }

    /** Where character [index] of [element] is, or null when it has no such character. */
    public fun charPlace(element: KiteXmlNode.Element, index: Int): SvgCharPlace? {
        val c = charsIn(nodeOf(element)).getOrNull(index) ?: return null
        if (c.pathHidden) return SvgCharPlace(0.0, 0.0, 0.0, 0.0, KiteRectangle(0.0, 0.0, 0.0, 0.0), 0.0)
        val r = (c.rotate ?: 0.0) * PI / 180
        val b = cell(c)
        // A character that runs from right to left starts at its right side.
        val from = if (c.isRtl) c.advance else 0.0
        val to = c.advance - from
        return SvgCharPlace(
            c.penX + from * cos(r), c.penY + from * sin(r), c.penX + to * cos(r), c.penY + to * sin(r), KiteRectangle(b[0], b[1], b[2], b[3]), c.rotate ?: 0.0,
        )
    }

    /** The last character of [element] whose cell holds the point, in its user space, or -1. */
    public fun charAt(element: KiteXmlNode.Element, x: Double, y: Double): Int =
        charsIn(nodeOf(element)).indexOfLast { !it.pathHidden && inCell(it, x, y) }

    public companion object {
        /**
         * The box of what [el] draws in [image], before a transform of its own, with its strokes for [stroke],
         * and how many elements that took. [paint] is that of [el], [depth] how deep it is, and [limit] the
         * most elements to look at. Nothing is kept, so any thread may ask.
         */
        internal fun contentBox(
            image: SvgImage, el: KiteXmlNode.Element, paint: SvgImage.Paint, depth: Int, stroke: Boolean, limit: Int,
        ): Pair<DoubleArray?, Int> {
            val geometry = SvgGeometry(image.root).also { it.made = image }
            val i = KiteMatrix.IDENTITY
            val above = Node(image.root, paint, paint, i, i, i, null, opensViewport = false, events = "auto", owner = el, uses = paint.useTargets, depth = depth - 1)
            val node = geometry.place(el, above, el, paint.useTargets, given = paint)
            val budget = Budget(limit)
            val box = geometry.box(node, Parts(fill = true, stroke = stroke, markers = false, clipped = false), budget) ?: geometry.emptyBox(node)
            return box?.let { moved(it, node.toParent) } to limit - budget.left
        }

        /** The numbers of [text] as an SVG list writes them, such as `points`, up to the first that is none (SVG 2, 4.2). */
        public fun numbers(text: String): DoubleArray = SvgImage.numbers(text)

        private val FILL = Parts(fill = true, stroke = false, markers = false, clipped = false)

        /** The elements whose content is their box. Those that draw nothing themselves still answer for a script. */
        private val HOLDERS = setOf("svg", "g", "a", "symbol", "defs", "clippath", "mask", "marker", "pattern")

        private val MARKED = setOf("path", "line", "polyline", "polygon")
        private val GRAPHICS = setOf("path", "rect", "circle", "ellipse", "line", "polyline", "polygon", "text", "image", "use")
        internal val NEVER_DRAWN = setOf(
            "defs", "symbol", "marker", "clippath", "mask", "pattern", "lineargradient", "radialgradient", "filter", "title", "desc", "metadata", "style", "script",
        )

        /** The properties of [styleOf] that inherit (SVG 2, appendix L). */
        private val INHERITED = setOf(
            "color", "fill", "stroke", "stroke-width", "fill-opacity", "stroke-opacity", "fill-rule", "clip-rule", "visibility", "font-size",
            "font-family", "font-weight", "font-style", "text-anchor", "stroke-dasharray", "stroke-dashoffset", "stroke-linecap",
            "stroke-linejoin", "stroke-miterlimit", "color-interpolation-filters", "image-rendering", "pointer-events",
        )
        private val ANY_VISIBILITY = setOf("painted", "fill", "stroke", "all")

        /** The box around [b] after [m] moves its corners. */
        private fun moved(b: DoubleArray, m: KiteMatrix): DoubleArray {
            val x0 = m.transformX(b[0], b[1]); val x1 = m.transformX(b[2], b[1]); val x2 = m.transformX(b[0], b[3]); val x3 = m.transformX(b[2], b[3])
            val y0 = m.transformY(b[0], b[1]); val y1 = m.transformY(b[2], b[1]); val y2 = m.transformY(b[0], b[3]); val y3 = m.transformY(b[2], b[3])
            return doubleArrayOf(min(min(x0, x1), min(x2, x3)), min(min(y0, y1), min(y2, y3)), max(max(x0, x1), max(x2, x3)), max(max(y0, y1), max(y2, y3)))
        }

        /** The inverse of [m], or null when it squeezes the plane flat. */
        internal fun inverse(m: KiteMatrix): KiteMatrix? {
            val det = m.a * m.d - m.b * m.c
            if (!det.isFinite() || abs(det) < 1e-300) return null
            return KiteMatrix(m.d / det, -m.b / det, -m.c / det, m.a / det, (m.c * m.f - m.d * m.e) / det, (m.b * m.e - m.a * m.f) / det)
        }
    }

    /** Draws nothing and keeps the box of what it is given. */
    private class BoxCanvas : KiteCanvas {
        var box: DoubleArray? = null
        private val clips = ArrayList<DoubleArray?>()

        private fun add(b: DoubleArray?) {
            b ?: return
            var shown = b
            if (clips.isNotEmpty()) shown = clips.last()?.let { overlap(b, it) } ?: return
            val a = box
            box = if (a == null) shown else doubleArrayOf(min(a[0], shown[0]), min(a[1], shown[1]), max(a[2], shown[2]), max(a[3], shown[3]))
        }

        private fun overlap(a: DoubleArray, b: DoubleArray): DoubleArray? =
            doubleArrayOf(max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])).takeIf { it[0] <= it[2] && it[1] <= it[3] }

        override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}
        override fun endPage() {}
        override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) =
            add(PathGeometry.bounds(path, ctm))

        override fun strokePath(
            path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode,
            dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double,
        ) = add(PathGeometry.bounds(path.strokeOutline(pdfStrokeStyle(lineWidth, lineCap, lineJoin, miterLimit, dashArray, dashPhase), tolerance = 0.05), ctm))

        override fun drawGlyphs(
            glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean,
            fontSpec: FontSpec, textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
        ) {
            val advance = glyphs.sumOf { it.advanceWidth * fontSize / 1000.0 + it.advanceAdjust }
            val (up, down) = SvgText.metrics(fontSpec)
            add(moved(doubleArrayOf(0.0, -down * fontSize, advance, up * fontSize), textToDevice))
        }

        override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) = add(moved(doubleArrayOf(0.0, 0.0, 1.0, 1.0), ctm))

        override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
            val b = PathGeometry.bounds(path, ctm)
            clips += if (clips.isEmpty()) b else clips.last()?.let { c -> b?.let { overlap(it, c) } }
        }

        override fun popClip() {
            clips.removeLastOrNull()
        }
    }
}

/**
 * Where one character of a text is, in the user space of the text (SVG 2, 11.10): the start and the
 * end of its advance on the baseline, the box around its cell, and its turn in degrees.
 */
@KiteRawApi
public class SvgCharPlace internal constructor(
    /** The x of the start of the character on the baseline. */
    public val startX: Double,
    /** The y of the start of the character on the baseline. */
    public val startY: Double,
    /** The x of the end of its advance. */
    public val endX: Double,
    /** The y of the end of its advance. */
    public val endY: Double,
    /** The box around the cell of the character, turned as it is. */
    public val box: KiteRectangle,
    /** How far the character is turned, in degrees clockwise. */
    public val rotation: Double,
)
