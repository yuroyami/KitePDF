package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.StyleResolver

/**
 * The styles that a script reads of its tree while neither the tree nor the layout changes. It keeps
 * the styles of the elements above each element read, so a script that measures every paragraph of
 * a chapter does not run the cascade of the body again for each one (#1264).
 *
 * @param document the document that [resolver] is of.
 * @param versions the versions of the tree and of the layout that [resolver] is of.
 */
internal class ScriptCascade(val document: EpubDocument, val versions: List<Int>, private val resolver: StyleResolver) {

    private val above = HashMap<KiteXmlNode.Element, StyleResolver.Read>()

    /** The element read last, which a script asks for its left, its top and its parent in turn. */
    private var last: KiteXmlNode.Element? = null
    private var lastStyles: List<ComputedStyle> = emptyList()

    /** The style of each element from the document element down to [el]. */
    fun stylesTo(el: KiteXmlNode.Element): List<ComputedStyle> {
        if (el === last) return lastStyles
        // The parser's root holds the document, and is no element of it.
        val chain = ArrayList<KiteXmlNode.Element>()
        var at: KiteXmlNode.Element? = el
        while (at != null && at.parent != null) { chain.add(at); at = at.parent }
        val styles = ArrayList<ComputedStyle>(chain.size)
        var read: StyleResolver.Read? = null
        for (i in chain.indices.reversed()) {
            val e = chain[i]
            read = above[e] ?: resolver.read(e, chain.subList(i + 1, chain.size), read).also { if (i > 0) above[e] = it }
            styles.add(read.style)
        }
        last = el
        lastStyles = styles
        return styles
    }
}
