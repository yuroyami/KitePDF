package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement

/** One URL in a file of the book: the element and the attribute that hold it, or null for the attribute when CSS does. */
internal class LinkUse(val element: XmlElement?, val attribute: String?, val url: String, val isImport: Boolean = false)

/**
 * The URLs in the markup of a book, to read and to change: XHTML, SVG, SMIL, the NCX, the package
 * document and `encryption.xml`. The CSS inside the markup counts too.
 */
internal object MarkupLinks {

    /** The attributes that hold one URL, by local name. `cite` and `longdesc` name documents as well. */
    val SINGLE = setOf("href", "src", "poster", "data", "textref", "altimg", "cite", "longdesc", "background", "action", "formaction", "URI")

    private val SETS = setOf("srcset", "imagesrcset")

    /** Calls [visit] for each URL of [e] itself. */
    fun of(e: XmlElement, visit: (LinkUse) -> Unit) {
        for ((name, value) in e.attributes) ofAttribute(e, name, value, visit)
        if (e.localName == "style") for (u in CssEdit.urls(e.text)) visit(LinkUse(e, null, u.url, u.isImport))
    }

    /** Calls [visit] for each URL in the attribute [name] of [e], whose value is [value]. */
    fun ofAttribute(e: XmlElement, name: String, value: String, visit: (LinkUse) -> Unit) {
        val local = name.substringAfter(':')
        when {
            name.startsWith("xmlns") -> {}
            // `data` holds a URL only on an object.
            local == "data" && e.localName != "object" -> {}
            local in SINGLE && ':' !in name || local == "href" || local == "textref" || local == "src" -> visit(LinkUse(e, name, value))
            local in SETS -> for (candidate in candidates(value)) visit(LinkUse(e, name, candidate.first))
            name == "style" -> for (u in CssEdit.urls(value)) visit(LinkUse(e, name, u.url, u.isImport))
            local in PRESENTATION && value.contains("url(", ignoreCase = true) -> for (u in CssEdit.urls(value)) visit(LinkUse(e, name, u.url))
        }
    }

    fun all(doc: XmlDocument, visit: (LinkUse) -> Unit) { for (e in doc.elements()) of(e, visit) }

    /** Gives each URL that [map] has a new value for that value, and answers whether there was one. */
    fun rewrite(doc: XmlDocument, map: (LinkUse) -> String?): Boolean {
        var changed = false
        for (e in doc.elements().toList()) {
            for ((name, value) in e.attributes) {
                val local = name.substringAfter(':')
                val new = when {
                    name.startsWith("xmlns") || local == "data" && e.localName != "object" -> null
                    local in SINGLE && ':' !in name || local == "href" || local == "textref" || local == "src" -> map(LinkUse(e, name, value))
                    local in SETS -> {
                        var any = false
                        candidates(value).joinToString(", ") { (url, rest) -> (map(LinkUse(e, name, url))?.also { any = true } ?: url) + rest }.takeIf { any }
                    }
                    name == "style" || local in PRESENTATION && value.contains("url(", ignoreCase = true) ->
                        CssEdit.rewrite(value) { map(LinkUse(e, name, it.url, it.isImport)) }.takeIf { it != value }
                    else -> null
                }
                if (new != null && new != value) { e[name] = new; changed = true }
            }
            if (e.localName == "style") {
                val css = e.text
                val new = CssEdit.rewrite(css) { map(LinkUse(e, null, it.url, it.isImport)) }
                if (new != css) { e.text = new; changed = true }
            }
        }
        return changed
    }

    /** The candidates of a `srcset`: each URL, and its descriptor with the space before it (HTML, 4.8.4.2.1). */
    private fun candidates(value: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < value.length) {
            while (i < value.length && (value[i].isWhitespace() || value[i] == ',')) i++
            val start = i
            while (i < value.length && !value[i].isWhitespace()) i++
            if (i == start) break
            var url = value.substring(start, i)
            if (url.endsWith(',')) { out.add(url.trimEnd(',') to ""); continue }
            val end = value.indexOf(',', i).let { if (it < 0) value.length else it }
            val rest = value.substring(i, end).trim()
            url = url.trimEnd(',')
            out.add(url to if (rest.isEmpty()) "" else " $rest")
            i = end
        }
        return out
    }

    /** The SVG attributes that can hold a `url()` (SVG 2, 6.6). */
    private val PRESENTATION = setOf("fill", "stroke", "filter", "mask", "clip-path", "marker-start", "marker-mid", "marker-end", "marker", "cursor")
}
