package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * Calls [visit] with each node under this element, in tree order, and goes into an element only when [visit]
 * answers true. A script nests a tree of any depth, so the walk keeps its own stack instead of the call stack (#955).
 */
internal inline fun KiteXmlNode.Element.walkUnder(visit: (KiteXmlNode) -> Boolean) {
    val open = arrayListOf(this)
    var next = IntArray(16)
    while (open.isNotEmpty()) {
        val at = open.lastIndex
        val child = open[at].children.getOrNull(next[at]++)
        if (child == null) {
            open.removeAt(at)
        } else if (visit(child) && child is KiteXmlNode.Element) {
            open.add(child)
            if (open.size > next.size) next = next.copyOf(next.size * 2)
            next[open.lastIndex] = 0
        }
    }
}
