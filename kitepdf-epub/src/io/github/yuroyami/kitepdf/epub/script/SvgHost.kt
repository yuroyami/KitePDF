package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import io.github.yuroyami.kitepdf.svg.SvgGeometry

/**
 * Where an outermost `svg` stands: the [matrix] from the CSS pixels of its box to those around it, and the size that
 * the layout gave the box, which its viewBox fits into.
 */
internal class SvgPlace(val matrix: KiteMatrix, val width: Double, val height: Double)

/**
 * What the SVG DOM of [DOM_PRELUDE] asks about the SVG in a script's tree (#1377): boxes, matrices,
 * lengths, characters and the element at a point.
 *
 * Each outermost `svg` element has one [SvgGeometry] over the live tree, kept while the tree
 * around it stands, so a loop that sets an attribute and measures costs neither a copy of the tree
 * nor a layout. Only where the image is on the page needs the layout, and that is kept until
 * something outside the image changes.
 *
 * @param host the declarations of the chapter's style sheets for the elements of an outermost `svg`, and the font around it.
 * @param styleSheets what [host] reads, compared by identity to see that the sheets changed.
 * @param place where an outermost `svg` stands in the window, or null when no page shows it. It lays the page out when it has to.
 * @param load the bytes of the file that an `image` names.
 */
internal class SvgHost(
    private val dom: ScriptDom,
    private val host: (KiteXmlNode.Element) -> StyleResolver.LiveSvgHost?,
    private val styleSheets: () -> Any?,
    private val place: (KiteXmlNode.Element) -> SvgPlace?,
    private val load: ((String) -> ByteArray?)?,
    /** Lays the page out when it has changed, which is when [styleSheets] takes a new sheet. */
    private val layOut: () -> Unit,
    /** False when an outermost `svg` is the whole page, in its own size and with its transform. */
    private val inDocument: Boolean = true,
) : ScriptDom.Listener {

    private var sheetsChanged = false

    /** [hosted] when what is outside the image has a say in it, [styled] when a style sheet has one in its elements. */
    private class Held(val geometry: SvgGeometry, val hosted: Boolean, val styled: Boolean, val sheets: Any?, val sizedOutside: Boolean)

    private val held = HashMap<KiteXmlNode.Element, Held>()
    private val places = HashMap<KiteXmlNode.Element, SvgPlace?>()

    /** Answers for elements in no `svg`, such as a path that a script made to measure. */
    private val loose: SvgGeometry by lazy { SvgGeometry(KiteXmlNode.Element("svg", emptyMap())) }

    /** The outermost `svg` that holds [el] through SVG elements alone, [el] itself included, or null. */
    fun rootOf(el: KiteXmlNode.Element): KiteXmlNode.Element? {
        var root: KiteXmlNode.Element? = null
        var at: KiteXmlNode.Element? = el
        while (at != null && dom.nameOf(at).namespace == ScriptDom.SVG_NS) {
            if (at.tag == "svg") root = at
            at = at.parent
        }
        return root
    }

    fun geometryOf(root: KiteXmlNode.Element): SvgGeometry {
        if (sheetsChanged) { sheetsChanged = false; layOut() }
        val sheets = styleSheets()
        val now = held[root]?.takeIf { it.sheets === sheets } ?: host(root).let { outside ->
            // The font around the image can change with any element above it, as a style sheet's answer can.
            Held(SvgGeometry(root, outside?.style, load, outside?.font), outside != null, outside?.style != null, sheets, isSizedOutside(root, outside?.style))
                .also { held[root] = it }
        }
        if (!inDocument) return now.geometry
        val box = if (now.sizedOutside && dom.isConnected(root)) placed(root) else null
        now.geometry.placeInDocument(box?.width, box?.height)
        return now.geometry
    }

    /** Whether the layout has a say in the size of [root]. A size in numbers needs no layout, which a script that measures as it builds would wait for. */
    private fun isSizedOutside(root: KiteXmlNode.Element, style: ((KiteXmlNode.Element) -> String?)?): Boolean =
        listOf("width", "height").any { root.attrs[it]?.let(OWN_SIZE::matches) != true } ||
            listOfNotNull(root.attrs["style"], style?.invoke(root)).any { css -> SIZE_NAMES.any { it in css.lowercase() } }

    private fun placed(root: KiteXmlNode.Element): SvgPlace? = if (root in places) places[root] else place(root).also { places[root] = it }

    private fun placeOf(root: KiteXmlNode.Element): KiteMatrix? = placed(root)?.matrix

    /* ── changes to the tree ───────────────────────────────────────────── */

    override fun attributeChanged(el: KiteXmlNode.Element, name: String) = changed(el, el) { it.attributeChanged(el, name) }

    override fun childChanged(parent: KiteXmlNode.Element, child: KiteXmlNode.Element) {
        held.remove(child)
        changed(parent, child) { it.childChanged(parent, child) }
    }

    override fun textChanged(parent: KiteXmlNode.Element) = changed(parent, parent) { it.textChanged(parent) }

    private inline fun changed(at: KiteXmlNode.Element, what: KiteXmlNode.Element, tell: (SvgGeometry) -> Unit) {
        if (what.tag == "style" || what.tag == "link" || at.tag == "style") sheetsChanged = true
        if (held.isEmpty() && places.isEmpty()) return
        val root = rootOf(at)
        // The layout sizes and places the outermost svg by what is outside it and by its own attributes.
        if (root == null || at === root || what.tag == "style" || at.tag == "style") places.clear()
        if (root == null) {
            // A selector of the chapter may look at any element above the image.
            val hosted = held.filterValues { it.hosted }.keys
            for (r in hosted) held.remove(r)
            return
        }
        val h = held[root] ?: return
        // A new geometry makes a new resolver too, whose child counts are kept.
        if (h.styled) held.remove(root) else tell(h.geometry)
    }

    /** Forgets [el], whose tree no script holds any more. */
    fun forget(el: KiteXmlNode.Element) {
        held.remove(el)
        places.remove(el)
    }

    /* ── what the window sees ──────────────────────────────────────────── */

    /** Where [el], an element inside an image, is in the window, in CSS pixels, or null when it does not show. */
    fun clientBox(el: KiteXmlNode.Element, root: KiteXmlNode.Element): KiteRectangle? {
        if (!dom.isConnected(root)) return null
        val box = geometryOf(root).imageBox(el) ?: return null
        val m = placeOf(root) ?: return null
        val xs = doubleArrayOf(m.transformX(box.left, box.bottom), m.transformX(box.right, box.bottom), m.transformX(box.right, box.top), m.transformX(box.left, box.top))
        val ys = doubleArrayOf(m.transformY(box.left, box.bottom), m.transformY(box.right, box.bottom), m.transformY(box.right, box.top), m.transformY(box.left, box.top))
        return KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /** The elements of the image of [root] at the point of the window, the topmost first, when [place] puts the image there. */
    fun elementsAt(root: KiteXmlNode.Element, place: KiteMatrix?, x: Double, y: Double): List<KiteXmlNode.Element> {
        val m = place ?: return emptyList()
        val det = m.a * m.d - m.b * m.c
        if (det == 0.0) return emptyList()
        val dx = x - m.e
        val dy = y - m.f
        return geometryOf(root).elementsAt((m.d * dx - m.c * dy) / det, (m.a * dy - m.b * dx) / det)
    }

    fun elementsAt(root: KiteXmlNode.Element, x: Double, y: Double): List<KiteXmlNode.Element> = elementsAt(root, placeOf(root), x, y)

    /* ── the calls of the prelude ──────────────────────────────────────── */

    /** The number and the unit, in lower case, of a CSS length or angle, or null when [text] is neither. */
    private fun quantity(text: String): List<Any>? {
        val (number, unit) = QUANTITY.matchEntire(text)?.destructured ?: return null
        val n = number.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return listOf(n, unit.lowercase())
    }

    /** Answers `K.svg(op, id, ...)`: a number, a list of them, or null where the DOM has its own answer. */
    fun call(args: List<Any?>): Any? {
        val op = args.getOrNull(0) as? String ?: return null
        if (op == "numbers") return SvgGeometry.numbers(args.getOrNull(1)?.toString().orEmpty()).toList()
        if (op == "quantity") return quantity(args.getOrNull(1)?.toString().orEmpty())
        val el = (args.getOrNull(1) as? Double)?.let { dom.element(it.toInt()) } ?: return null
        fun n(i: Int): Double = args.getOrNull(i) as? Double ?: 0.0
        fun flag(i: Int): Boolean = args.getOrNull(i) == true
        val root = rootOf(el)
        val shown = root != null && dom.isConnected(root)
        val g = if (root != null) geometryOf(root) else loose
        // A tree outside every svg is measured once and forgotten, since nothing tells of its changes.
        if (root == null) g.reset()
        return when (op) {
            "bbox" -> if (shown) g.boundingBox(el, flag(2), flag(3), flag(4), flag(5))?.let(::sides) else null
            "ctm" -> if (shown) entries(g.viewportMatrix(el)) else null
            "screen" -> if (shown) entries((placeOf(root) ?: KiteMatrix.IDENTITY).concat(g.imageMatrix(el))) else null
            "length" -> g.length(el)
            "point" -> g.pointAt(el, n(2))?.toList()
            "fill" -> shown && g.isInFill(el, n(2), n(3))
            "stroke" -> shown && g.isInStroke(el, n(2), n(3))
            "chars" -> if (shown) g.charCount(el) else 0
            "advance" -> if (shown) g.textLength(el, n(2).toInt(), n(3).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()) else 0.0
            "char" -> if (!shown) null else g.charPlace(el, n(2).toInt())?.let {
                listOf(it.startX, it.startY, it.endX, it.endY) + sides(it.box) + it.rotation
            }
            "charAt" -> if (shown) g.charAt(el, n(2), n(3)) else -1
            "in" -> if (!shown) emptyList<Int>() else {
                val x = n(2)
                val y = n(3)
                val area = KiteRectangle(x, y, x + n(4), y + n(5))
                val within = (args.getOrNull(7) as? Double)?.let { dom.element(it.toInt()) } ?: el
                inside(within).filter { g.isIn(area, el, it, flag(6)) }.map(dom::idOf)
            }
            "units" -> g.unitsOf(el).toList()
            else -> null
        }
    }

    private fun inside(el: KiteXmlNode.Element): List<KiteXmlNode.Element> {
        val out = ArrayList<KiteXmlNode.Element>()
        val pending = arrayListOf(el)
        while (pending.isNotEmpty()) {
            val e = pending.removeAt(pending.lastIndex)
            out += e
            for (i in e.children.indices.reversed()) (e.children[i] as? KiteXmlNode.Element)?.let(pending::add)
        }
        return out
    }

    private fun sides(r: KiteRectangle) = listOf(r.left, r.bottom, r.right - r.left, r.top - r.bottom)

    private fun entries(m: KiteMatrix) = listOf(m.a, m.b, m.c, m.d, m.e, m.f)

    private companion object {
        /** A `width` or a `height` that the attribute alone decides. */
        val OWN_SIZE = Regex("\\s*\\+?[0-9.]+(?:px)?\\s*")
        val SIZE_NAMES = listOf("width", "height", "size")
        val QUANTITY = Regex("[ \\t\\r\\n\\u000c]*([+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)(%|[a-zA-Z]*)[ \\t\\r\\n\\u000c]*")
    }
}
