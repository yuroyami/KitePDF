package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlRaw
import io.github.yuroyami.kitepdf.core.xml.XmlText
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl

/**
 * Turns an XHTML document that [XhtmlCleaner] gave into the XHTML 1.1 of an EPUB 2 book (OPS 2.0.1,
 * 2.2), which knows nothing of HTML 5: its elements become a `div` or a `span`, and content that
 * only a browser plays keeps its fallback.
 */
internal class Xhtml11 {

    /** The ids that had to change, since an id of XHTML 1.1 is an XML name without a colon. */
    val renamedIds = LinkedHashMap<String, String>()

    fun convert(doc: XmlDocument): String {
        val root = doc.root
        for (name in root.attributes.keys) if (name != "xmlns" && name != "xml:lang" && name != "lang" && name != "dir") root[name] = null
        root["lang"]?.let { if (root["xml:lang"] == null) root["xml:lang"] = it }
        root["lang"] = null
        val head = root.child("head")!!
        for (e in head.elements) when (e.localName) {
            "meta" -> if (e["charset"] != null || e["name"] == null || e["content"] == null) e.remove(ownLine = true) else keep(e, setOf("name", "content"))
            "style" -> { keep(e, setOf("media")); e["type"] = "text/css" }
            "link" -> keep(e, setOf("href", "rel", "type", "media"))
            "title" -> keep(e, emptySet())
            else -> e.remove(ownLine = true)
        }
        val body = root.child("body")!!
        attributes(body)
        for (e in body.elements) element(e)
        blocks(body)
        if (renamedIds.isNotEmpty()) for (e in body.descendants()) {
            val href = e["href"]?.trim()?.takeIf { it.startsWith("#") } ?: continue
            renamedIds[WhatwgUrl.percentDecode(href.drop(1)).decodeToString()]?.let { e["href"] = "#$it" }
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n$DOCTYPE\n" + root.copy().markup + "\n"
    }

    private fun keep(e: XmlElement, names: Set<String>) { for (name in e.attributes.keys) if (name !in names) e[name] = null }

    private fun element(e: XmlElement) {
        if (e.localName == "svg") {
            // SVG 1.1 wants a size here, which HTML 5 lets an author leave out.
            for (f in e.descendants()) if (f.localName == "foreignObject") for (side in listOf("width", "height")) if (f[side] == null) f[side] = "100%"
            return
        }
        if (e.localName in DROPPED) { e.remove(); return }
        if (e.localName in UNWRAPPED || e.prefix.isNotEmpty()) {
            val inside = e.children.toList()
            for (n in inside) { n.remove(); e.parent!!.insertBefore(n, e) }
            e.remove()
            for (n in inside) if (n is XmlElement) element(n)
            return
        }
        val was = e.localName
        val name = e["name"].orEmpty()
        val now = when (was) {
            in DIVS -> "div"
            in SPANS -> "span"
            in KNOWN -> was
            else -> "span"
        }
        if (now != was) {
            e.name = now
            val look = HtmlTables.LOOK[was]
            if (look != null) e["style"] = look + e["style"]?.let { "; $it" }.orEmpty()
        }
        attributes(e)
        for (c in e.elements) element(c)
        when (now) {
            "blockquote" -> blocks(e)
            "table" -> table(e)
            "ul", "ol" -> if (e.childrenNamed("li").isEmpty()) e.remove()
            "dl" -> for (group in e.childrenNamed("div")) {
                for (n in group.children.toList()) { n.remove(); e.insertBefore(n, group) }
                group.remove()
            }
            "map" -> if (e["id"] == null) e["id"] = nameOf(name)
            "img" -> if (e["alt"] == null) e["alt"] = ""
            "address" -> if (e.descendants().any { it.localName in BLOCKS }) { e.name = "div"; e["style"] = "font-style: italic" + e["style"]?.let { "; $it" }.orEmpty() }
            "dt", "caption" -> inlineOnly(e)
            // An inline element holds no block here, and a link is one too.
            "a", "span", "abbr", "cite", "code", "dfn", "em", "strong", "q", "b", "i", "small", "sub", "sup", "kbd", "samp", "var", "bdo" -> if (e.descendants().any { it.localName in BLOCKS }) {
                val href = e["href"]
                e.name = "div"
                e["href"] = null
                if (href != null) linkInside(e, href)
            }
        }
    }

    /** Makes a span with the look of a block of every block in [e], which may hold inline elements only. */
    private fun inlineOnly(e: XmlElement) {
        if (e.descendants().none { it.localName in BLOCKS }) return
        for (b in e.descendants().toList()) if (b.localName != "svg" && (b.localName in BLOCKS || b.localName in CONTAINERS || b.localName == "col" || b.localName == "colgroup")) {
            val look = HtmlTables.LOOK[b.localName]?.let { "; $it" }.orEmpty()
            b.name = "span"
            b["style"] = "display: block" + look + b["style"]?.let { "; $it" }.orEmpty()
            attributes(b)
        }
    }

    /** Puts a link to [href] around the text of every block in [e], which was a link around them all. */
    private fun linkInside(e: XmlElement, href: String) {
        val run = ArrayList<XmlNode>()
        fun flush() {
            if (run.any { it is XmlElement || it is XmlText && it.text.isNotBlank() }) {
                val a = XmlElement("a", "href" to href)
                e.insertBefore(a, run.first())
                for (n in run) { n.remove(); a.append(n) }
            }
            run.clear()
        }
        for (n in e.children.toList()) if (n is XmlElement && n.localName in BLOCKS || n is XmlElement && n.localName in CONTAINERS) { flush(); linkInside(n as XmlElement, href) } else run += n
        flush()
    }

    /** Puts the loose text and the inline elements of [e] into blocks, which is all it may hold. */
    private fun blocks(e: XmlElement) {
        val run = ArrayList<XmlNode>()
        fun flush() {
            if (run.any { it is XmlElement || it is XmlText && it.text.isNotBlank() }) {
                val div = XmlElement("div")
                e.insertBefore(div, run.first())
                for (n in run) { n.remove(); div.append(n) }
            }
            run.clear()
        }
        for (n in e.children.toList()) if (n is XmlElement && n.localName in BLOCKS || n is XmlRaw) flush() else run += n
        flush()
        if (e.elements.isEmpty()) e.append(XmlElement("div"))
    }

    private fun table(e: XmlElement) {
        for (row in e.descendants().toList()) if (row.localName == "tr" && row.childrenNamed("td").isEmpty() && row.childrenNamed("th").isEmpty()) row.remove()
        for (part in e.elements) if (part.localName in setOf("thead", "tbody", "tfoot") && part.childrenNamed("tr").isEmpty()) part.remove()
        if (e.descendants().none { it.localName == "tr" }) { e.remove(); return }
        // A foot comes before the bodies here, and a table with a head or a foot has a body.
        val foot = e.child("tfoot") ?: return
        val body = e.child("tbody") ?: return
        foot.remove()
        e.insertBefore(foot, body)
    }

    private fun attributes(e: XmlElement) {
        val tag = e.localName
        for ((name, value) in e.attributes) {
            if (name == "hidden") e["style"] = "display: none" + e["style"]?.let { "; $it" }.orEmpty()
            if (name == "type" && (tag == "ol" || tag == "ul" || tag == "li")) {
                val css = when (value) { "a" -> "lower-alpha"; "A" -> "upper-alpha"; "i" -> "lower-roman"; "I" -> "upper-roman"; else -> "decimal" }
                e["style"] = "list-style-type: $css" + e["style"]?.let { "; $it" }.orEmpty()
            }
            if (name == "id") {
                val id = nameOf(value)
                if (id != value) { renamedIds[value] = id; e["id"] = id }
                continue
            }
            if (name in COMMON || name in OWN[tag].orEmpty()) continue
            e[name] = null
        }
        e["lang"]?.let { if (e["xml:lang"] == null) e["xml:lang"] = it; e["lang"] = null }
    }

    private fun nameOf(id: String): String {
        val safe = id.map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == '.') it else '_' }.joinToString("")
        return if (safe.isEmpty() || !(safe[0].isLetter() || safe[0] == '_')) "id-$safe" else safe
    }

    companion object {
        const val DOCTYPE = "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">"
        private val DIVS = setOf("article", "aside", "details", "dialog", "figcaption", "figure", "footer", "header", "hgroup", "main", "menu", "nav", "search", "section", "summary", "form", "fieldset", "legend")
        private val SPANS = setOf("bdi", "data", "mark", "meter", "output", "progress", "s", "time", "u", "button", "label")
        private val UNWRAPPED = setOf("audio", "canvas", "noscript", "picture", "ruby", "rb", "rtc", "rt", "rp", "slot", "video", "math")
        private val DROPPED = setOf("datalist", "embed", "iframe", "input", "param", "script", "select", "source", "template", "textarea", "track", "wbr")
        private val BLOCKS = setOf("address", "blockquote", "div", "dl", "h1", "h2", "h3", "h4", "h5", "h6", "hr", "ol", "p", "pre", "table", "ul", "svg")
        private val KNOWN = BLOCKS + setOf(
            "a", "abbr", "acronym", "area", "b", "bdo", "big", "br", "caption", "cite", "code", "col", "colgroup", "dd", "del", "dfn", "dt", "em", "i", "img", "ins",
            "kbd", "li", "map", "object", "q", "samp", "small", "span", "strong", "sub", "sup", "tbody", "td", "tfoot", "th", "thead", "tr", "tt", "var",
        )
        private val CONTAINERS = setOf("li", "dd", "dt", "td", "th", "tr", "thead", "tbody", "tfoot", "caption")
        private val COMMON = setOf("class", "dir", "id", "lang", "style", "title", "xml:lang")
        private val OWN = mapOf(
            "a" to setOf("href", "hreflang", "rel", "type"), "area" to setOf("alt", "coords", "shape", "href"), "blockquote" to setOf("cite"), "q" to setOf("cite"),
            "col" to setOf("span"), "colgroup" to setOf("span"), "del" to setOf("cite"), "ins" to setOf("cite"),
            "img" to setOf("alt", "src", "width", "height", "usemap"), "map" to emptySet(), "object" to setOf("data", "type", "width", "height"),
            "table" to setOf("border"), "td" to setOf("colspan", "rowspan", "headers"), "th" to setOf("colspan", "rowspan", "headers", "scope"),
        )
    }
}
