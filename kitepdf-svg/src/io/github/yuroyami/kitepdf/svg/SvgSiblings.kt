package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * The inline SVGs of one host document, such as an XHTML page, which share its ids: a gradient or a
 * symbol of one is there for all the others, also when its SVG is not displayed (SVG 2, 5.6 and 13.2).
 * Make one for a document and hand it to each `SvgImage.fromElement`, so the index is built once. The
 * document must not change after the first SVG draws.
 *
 * [document] is any element that holds the SVGs. [hostStyle] gives what the style sheets of the host
 * declare for an element, as a `style` attribute holds it, or null for nothing. [keyframes] is the
 * text of the `@keyframes` rules of those sheets, which move the elements too (#1378). [hostVariables]
 * gives the custom properties that an outermost SVG inherits, by their names, with each `var()` in a
 * value replaced (CSS Variables 1, 2), or null for none.
 */
public class SvgSiblings(
    private val document: KiteXmlNode.Element,
    internal val hostStyle: ((KiteXmlNode.Element) -> String?)? = null,
    internal val keyframes: List<String> = emptyList(),
    internal val hostVariables: ((KiteXmlNode.Element) -> Map<String, String>?)? = null,
) {
    /** One outermost SVG, with the styles of its elements and those of them that have an `id`. */
    internal class Holder(svg: KiteXmlNode.Element, siblings: SvgSiblings) {
        val styles: SvgStyles by lazy {
            val size = SvgImage.fromElement(svg)
            SvgStyles(svg, siblings.hostStyle, siblings.hostVariables?.invoke(svg), media = CssMedia(size?.width ?: 300.0, size?.height ?: 150.0))
        }
        val ids: Map<String, KiteXmlNode.Element> by lazy { idsOf(svg) }
    }

    /** The outermost SVGs, in document order. */
    private val svgs: Map<KiteXmlNode.Element, Holder> by lazy {
        val out = LinkedHashMap<KiteXmlNode.Element, Holder>()
        val pending = arrayListOf(document)
        while (pending.isNotEmpty()) {
            val el = pending.removeAt(pending.lastIndex)
            if (el.tag.equals("svg", ignoreCase = true)) out[el] = Holder(el, this)
            else for (i in el.children.indices.reversed()) (el.children[i] as? KiteXmlNode.Element)?.let(pending::add)
        }
        out
    }

    /** The elements of the SVGs with an `id`, the first of each id in document order. */
    internal val ids: Map<String, KiteXmlNode.Element> by lazy {
        val out = HashMap<String, KiteXmlNode.Element>()
        for (svg in svgs.values) for ((id, el) in svg.ids) if (id !in out) out[id] = el
        out
    }

    /** The SVG that holds [el], or null when that is [own] or none of these. */
    internal fun holderOf(el: KiteXmlNode.Element, own: KiteXmlNode.Element): Holder? {
        var at: KiteXmlNode.Element? = el
        while (at != null) {
            if (at === own) return null
            svgs[at]?.let { return it }
            at = at.parent
        }
        return null
    }
}

/** The elements in [root] with an `id`, the first of each id in document order. */
internal fun idsOf(root: KiteXmlNode.Element): Map<String, KiteXmlNode.Element> {
    val out = LinkedHashMap<String, KiteXmlNode.Element>()
    val pending = ArrayList<KiteXmlNode.Element>()
    pending.add(root)
    while (pending.isNotEmpty()) {
        val el = pending.removeAt(pending.lastIndex)
        el.attrs["id"]?.let { if (it.isNotEmpty() && it !in out) out[it] = el }
        // Reverse push preserves document order while keeping traversal
        // iterative: hostile SVG nesting must not consume the call stack.
        for (i in el.children.indices.reversed()) {
            (el.children[i] as? KiteXmlNode.Element)?.let(pending::add)
        }
    }
    return out
}
