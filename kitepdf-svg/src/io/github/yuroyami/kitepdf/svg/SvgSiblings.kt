package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * The inline SVGs of one host document, such as an XHTML page, which share its ids: a gradient or a
 * symbol of one is there for all the others, also when its SVG is not displayed (SVG 2, 5.6 and 13.2).
 * Make one for a document and hand it to each `SvgImage.fromElement`, so the index is built once. The
 * document must not change after the first SVG draws.
 *
 * [document] is any element that holds the SVGs. [hostStyle] gives what the style sheets of the host
 * declare for an element, as a `style` attribute holds it, or null for nothing.
 */
public class SvgSiblings(
    private val document: KiteXmlNode.Element,
    internal val hostStyle: ((KiteXmlNode.Element) -> String?)? = null,
) {
    /** The outermost SVGs, in document order, each with the styles of its elements. */
    private val svgs: Map<KiteXmlNode.Element, Lazy<SvgStyles>> by lazy {
        val out = LinkedHashMap<KiteXmlNode.Element, Lazy<SvgStyles>>()
        val pending = arrayListOf(document)
        while (pending.isNotEmpty()) {
            val el = pending.removeAt(pending.lastIndex)
            if (el.tag.equals("svg", ignoreCase = true)) out[el] = lazy { SvgStyles(el, hostStyle) }
            else for (i in el.children.indices.reversed()) (el.children[i] as? KiteXmlNode.Element)?.let(pending::add)
        }
        out
    }

    /** The elements of the SVGs with an `id`, the first of each id in document order. */
    internal val ids: Map<String, KiteXmlNode.Element> by lazy {
        val out = HashMap<String, KiteXmlNode.Element>()
        for (svg in svgs.keys) for ((id, el) in idsOf(svg)) if (id !in out) out[id] = el
        out
    }

    /** The styles of the SVG that holds [el], or null when that is [own] or none of these. */
    internal fun stylesOf(el: KiteXmlNode.Element, own: KiteXmlNode.Element): SvgStyles? {
        var at: KiteXmlNode.Element? = el
        while (at != null) {
            if (at === own) return null
            svgs[at]?.let { return it.value }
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
