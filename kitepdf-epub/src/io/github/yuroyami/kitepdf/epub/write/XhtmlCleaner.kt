package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.xml.XmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlRaw
import io.github.yuroyami.kitepdf.core.xml.XmlText
import io.github.yuroyami.kitepdf.epub.HtmlParser

/**
 * Turns markup into an XHTML content document that a validator takes (EPUB 3.3, 6.1), and changes
 * only what is wrong: a document without a fault comes back as it was written, byte for byte.
 *
 * An element that HTML dropped becomes the CSS it stood for, an element in a place where it may
 * not stand becomes one that may, with the look it had, and an attribute that HTML does not know
 * goes. For a [converted] book, which was made for another kind of reader, scripts, forms, frames
 * and everything else that only a browser runs go as well.
 */
internal class XhtmlCleaner(private val converted: Boolean) {

    /** The ids that had to change, by what they were, for the links that name them. */
    val renamedIds = LinkedHashMap<String, String>()

    /** The ids in the document, once [clean] ran. */
    val ids = LinkedHashSet<String>()

    /** The number to try next for an id that the document has more than once. */
    private val nextNumbers = HashMap<String, Int>()

    private var mainSeen = false

    /** What the element around says about what may stand in it. */
    private class Place(val phrasing: Boolean, val around: Set<String>) {
        fun with(tag: String, phrasing: Boolean = this.phrasing) = Place(phrasing, if (tag in WATCHED) around + tag else around)
    }

    /**
     * The document of [markup], which is a whole one, HTML when [html] says so. [title] is for a
     * document that has none, and [language] for one that does not name its own.
     */
    fun clean(markup: String, html: Boolean, title: String, language: String?): XmlDocument {
        val text = markup.removePrefix("\uFEFF")
        var doc = if (html || !isWhole(text)) XmlDocument.parse(reparse(text, html)) else XmlDocument.parse(plainDoctype(text))
        if (depthOf(doc.root) > MAX_DEPTH) doc = XmlDocument.parse(reparse(text, html))
        val root = doc.root
        cleanAttributes(root)
        if (root["xmlns"] != PackageSkeleton.XHTML) root["xmlns"] = PackageSkeleton.XHTML
        if (language != null && root["lang"] == null && root["xml:lang"] == null && PackageMetadata.isLanguageTag(language) && (converted || html)) {
            root["lang"] = language
            root["xml:lang"] = language
        }
        // A title without an end can swallow the rest of a damaged page, its body included.
        val body = root.child("body") ?: XmlElement("body").also { root.append(it) }
        val head = root.child("head") ?: XmlElement("head").also { root.insertBefore(it, root.children.first()) }
        cleanHead(head, title)
        moveToHead(body, head)
        cleanAttributes(body)
        children(body, Place(phrasing = false, around = emptySet()))
        followIds(body)
        return doc
    }

    /** Sends the links of the document to the ids that had to change, once every id has its last form. */
    private fun followIds(body: XmlElement) {
        if (renamedIds.isEmpty()) return
        for (e in body.descendants()) {
            val href = e["href"]?.trim() ?: continue
            if (!href.startsWith("#")) continue
            val id = WhatwgUrl.percentDecode(href.drop(1)).decodeToString()
            if (id !in ids) renamedIds[id]?.let { e["href"] = "#$it" }
        }
    }

    /** Whether [text] is a well-formed XHTML document with one head and one body. */
    private fun isWhole(text: String): Boolean {
        if (KiteXml.wellFormednessErrors(text, 1).isNotEmpty()) return false
        val root = runCatching { XmlDocument.parse(text).root }.getOrNull() ?: return false
        return root.name == "html" && root["xmlns"] == PackageSkeleton.XHTML && root.elements.map { it.name } == listOf("head", "body") &&
            root.children.none { it is XmlText && it.text.isNotBlank() }
    }

    /**
     * [text] with the document type of HTML, the only one that EPUB 3 allows (6.1.2). The entities of
     * the type that goes, such as `&nbsp;` of XHTML 1.1, become their characters.
     */
    private fun plainDoctype(text: String): String {
        val at = text.indexOf("<!DOCTYPE", ignoreCase = true)
        val rootAt = ROOT.find(text)?.range?.first ?: return text
        if (at < 0 || at > rootAt) return text
        var end = at
        var inner = 0
        while (end < text.length) {
            if (text[end] == '[') inner++
            if (text[end] == ']') inner--
            if (text[end] == '>' && inner <= 0) { end++; break }
            end++
        }
        if (HTML_DOCTYPE.matches(text.substring(at, end))) return text
        val doc = XmlDocument.parse(text)
        return text.substring(0, at) + "<!DOCTYPE html>" + "\n" + namedEntities(doc.root.copy().markup) + "\n"
    }

    private fun namedEntities(text: String): String = if ('&' !in text) text else ENTITY.replace(text) { m ->
        val name = m.groupValues[1]
        if (name in XML_ENTITIES) m.value else KiteXml.htmlEntity(name)?.let(XmlEscape::text) ?: "&amp;$name;"
    }

    private fun depthOf(root: XmlElement): Int {
        var deepest = 0
        val stack = ArrayList<Iterator<XmlElement>>()
        stack.add(root.elements.iterator())
        while (stack.isNotEmpty()) {
            deepest = maxOf(deepest, stack.size)
            val it = stack.last()
            if (it.hasNext()) stack.add(it.next().elements.iterator()) else stack.removeAt(stack.lastIndex)
        }
        return deepest
    }

    /* ── tag soup into XML ───────────────────────────────────────────── */

    /** [text] read as the engine reads a chapter, and written as XML. */
    private fun reparse(text: String, html: Boolean): String {
        var root = HtmlParser.parse(text, keepComments = true, keepNames = true, html = html, maxDepth = MAX_DEPTH)
        val top = root.children.filterIsInstance<KiteXmlNode.Element>()
        // A fragment, or a document whose parts are not in place, is put together as HTML's parser does.
        if (!html && (top.size != 1 || top[0].tag != "html" || top[0].children.filterIsInstance<KiteXmlNode.Element>().map { it.tag } != listOf("head", "body"))) {
            root = HtmlParser.parse(text, keepComments = true, keepNames = true, html = true, maxDepth = MAX_DEPTH)
        }
        val out = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n")
        write(root.children.first { it is KiteXmlNode.Element } as KiteXmlNode.Element, out, Dialect.HTML)
        return out.append('\n').toString()
    }

    private enum class Dialect { HTML, SVG, MATH }

    private fun write(e: KiteXmlNode.Element, out: StringBuilder, around: Dialect, inForeign: Boolean = false) {
        val dialect = when (e.tag) { "svg" -> Dialect.SVG; "math" -> Dialect.MATH; else -> around }
        val raw = if (dialect == Dialect.SVG) HtmlTables.SVG_TAGS[e.tag] ?: e.tag else e.tag
        // A name that no element of XML can have, such as o:p without its namespace, keeps its content only.
        val tag = if (XmlEscape.isName(raw) && ':' !in raw) raw else "span"
        out.append('<').append(tag)
        val attributes = LinkedHashMap<String, String>()
        when {
            tag == "html" && around == Dialect.HTML -> { attributes["xmlns"] = PackageSkeleton.XHTML; attributes["xmlns:epub"] = PackageSkeleton.OPS }
            inForeign && dialect == Dialect.HTML -> attributes["xmlns"] = PackageSkeleton.XHTML
            dialect != around && dialect == Dialect.SVG -> { attributes["xmlns"] = SVG; attributes["xmlns:xlink"] = XLINK }
            dialect != around && dialect == Dialect.MATH -> attributes["xmlns"] = MATHML
        }
        for ((name, value) in e.attrs) {
            val lower = name.lowercase()
            val written = when {
                lower.startsWith("xmlns") -> continue
                lower == "xlink:href" && dialect == Dialect.SVG -> "xlink:href"
                lower == "xml:lang" || lower == "xml:space" || lower == "epub:type" -> lower
                ':' in lower -> continue
                dialect == Dialect.SVG -> HtmlTables.SVG_ATTRIBUTES[lower] ?: name
                dialect == Dialect.MATH -> if (lower == "definitionurl") "definitionURL" else lower
                else -> lower
            }
            if (XmlEscape.isName(written) && written !in attributes) attributes[written] = value
        }
        for ((name, value) in attributes) out.append(' ').append(name).append("=\"").append(XmlEscape.attribute(value)).append('"')
        if (e.children.isEmpty() && (tag in HtmlTables.VOID || dialect != Dialect.HTML)) { out.append("/>"); return }
        out.append('>')
        val inner = if (tag == "foreignObject") Dialect.HTML else dialect
        for (c in e.children) when (c) {
            is KiteXmlNode.Element -> write(c, out, inner, inner != dialect)
            is KiteXmlNode.Text -> out.append(XmlEscape.text(c.text))
            is KiteXmlNode.Comment -> if ("--" !in c.text && !c.text.endsWith("-") && !converted) out.append("<!--").append(XmlEscape.text(c.text)).append("-->")
        }
        out.append("</").append(tag).append('>')
    }

    /* ── the head ────────────────────────────────────────────────────── */

    private fun cleanHead(head: XmlElement, title: String) {
        cleanAttributes(head)
        var titled = false
        var charset = false
        for (e in head.elements) {
            val name = e.localName.lowercase()
            if (e.name != name && e.prefix.isEmpty()) e.name = name
            when {
                name == "title" && !titled -> {
                    titled = true
                    if (e.elements.isNotEmpty()) e.text = e.text
                    if (e.text.isBlank()) e.text = title.ifBlank { "Untitled" }
                }
                name == "meta" -> {
                    val equiv = e["http-equiv"]?.trim()?.lowercase()
                    val keep = when {
                        e["charset"] != null -> !charset
                        equiv == "content-type" -> !charset && !converted
                        converted -> e["name"]?.trim()?.lowercase() == "viewport" && e["content"] != null
                        e["name"] != null || equiv != null -> e["content"] != null
                        else -> e["property"] != null || e["itemprop"] != null
                    }
                    if (!keep) { e.remove(ownLine = true); continue }
                    if (e["charset"] != null) { charset = true; if (!e["charset"].equals("utf-8", ignoreCase = true)) e["charset"] = "utf-8" }
                    if (equiv == "content-type") { charset = true; if (!CONTENT_TYPE.matches(e["content"].orEmpty())) e["content"] = "text/html; charset=utf-8" }
                    if (e["scheme"] != null) e["scheme"] = null
                }
                name == "link" -> {
                    val sheet = "stylesheet" in e["rel"].orEmpty().lowercase().split(' ', '\t', '\n')
                    if (e["href"].isNullOrBlank() || e["rel"].isNullOrBlank() || converted && !sheet) { e.remove(ownLine = true); continue }
                    if (converted) { e["rel"] = "stylesheet"; e["type"] = "text/css" }
                }
                name == "style" -> if (converted) {
                    val css = CssEdit.clean(e.text)
                    if (css.isEmpty()) { e.remove(ownLine = true); continue }
                    if (css != e.text) e.text = css
                    e["type"] = "text/css"
                }
                name == "script" || name == "base" || name == "noscript" || name == "template" -> if (converted) { e.remove(ownLine = true); continue }
                e.prefix.isNotEmpty() && !converted -> {}
                else -> { e.remove(ownLine = true); continue }
            }
            cleanAttributes(e)
        }
        for (n in head.children.toList()) if (n is XmlText && n.text.isNotBlank()) n.remove()
        if (!titled) {
            val made = XmlElement("title").also { it.text = title.ifBlank { "Untitled" } }
            val first = head.children.firstOrNull()
            if (first == null) head.append(made) else head.insertBefore(made, first)
        }
    }

    /** Moves the style sheets that stand in the body to the head, where HTML has them. */
    private fun moveToHead(body: XmlElement, head: XmlElement) {
        val sheets = ArrayList<XmlElement>()
        val out = LinkedHashSet<XmlNode>()
        for (e in body.descendants()) {
            val name = e.localName
            val sheet = name == "link" && "stylesheet" in e["rel"].orEmpty().lowercase() && !e["href"].isNullOrBlank()
            if (name == "style" && !insideForeign(e, out) || sheet) {
                sheets += e
                out += e
            } else if (name == "title" && !insideForeign(e, out) || name == "base" || name == "link" && e["itemprop"] == null || name == "meta" && e["itemprop"] == null) out += e
        }
        // Each parent is filled again once, since to take out the parts one by one takes the longer the more there are.
        for (parent in out.mapTo(LinkedHashSet()) { it.parent!! }) {
            val rest = parent.children.filter { it !in out }
            parent.clear()
            for (n in rest) parent.append(n)
        }
        for (e in sheets) {
            if (e.localName == "style" && converted) e.text = CssEdit.clean(e.text)
            if (e.localName == "style" && e.text.isBlank()) continue
            cleanAttributes(e)
            head.append(e, ownLine = true)
        }
    }

    /** Whether [e] is in a drawing or a formula. What is around a part of [out] does not count, as that part leaves it. */
    private fun insideForeign(e: XmlElement, out: Set<XmlNode>): Boolean {
        var p = e.parent
        while (p != null && p !in out) { if (p.localName == "svg" || p.localName == "math") return true; p = p.parent }
        return false
    }

    /* ── the body ────────────────────────────────────────────────────── */

    private fun children(e: XmlElement, place: Place) {
        for (c in e.children.toList()) when (c) {
            is XmlElement -> if (c.parent === e) element(c, place)
            is XmlRaw -> if (!c.isComment && (converted || c.markup.startsWith("</"))) c.remove()
            is XmlText -> {}
        }
    }

    private fun element(e: XmlElement, place: Place) {
        val parent = e.parent ?: return
        val local = e.localName
        if (local == "svg" || local == "math") { foreign(e); return }
        if (e.prefix.isNotEmpty() && e.namespace != PackageSkeleton.XHTML) {
            if (!converted && e.namespace != null) return
            unwrap(e, place)
            return
        }
        var tag = local.lowercase()
        if (tag != local && tag in HtmlTables.KNOWN) e.name = tag

        // What HTML had once, and what it never had.
        when (tag) {
            "center" -> { become(e, "div", "center"); tag = "div" }
            "font", "big", "tt", "nobr", "blink" -> { fontAttributes(e); become(e, "span", tag); tag = "span" }
            "strike" -> { e.name = "s"; tag = "s" }
            "acronym" -> { e.name = "abbr"; tag = "abbr" }
            "dir" -> { e.name = "ul"; tag = "ul" }
            "xmp", "listing", "plaintext" -> { e.name = "pre"; tag = "pre" }
            "image" -> { e.name = "img"; tag = "img" }
            "marquee", "noframes" -> { e.name = "div"; tag = "div" }
            "applet", "layer", "ilayer", "frameset", "multicol" -> { unwrap(e, place); return }
            "basefont", "bgsound", "frame", "isindex", "keygen", "spacer", "nextid" -> { e.remove(); return }
        }
        if (tag !in HtmlTables.KNOWN && ('-' !in tag || converted)) {
            tag = if (!place.phrasing && hasBlocks(e)) "div" else "span"
            e.name = tag
        }
        if (converted) when (tag) {
            "script", "iframe", "embed", "input", "select", "datalist", "progress", "meter", "template", "param", "track" -> { e.remove(); return }
            "noscript", "object", "canvas", "slot", "picture", "option", "optgroup" -> { unwrap(e, place); return }
            "form", "fieldset", "dialog", "legend", "textarea", "search" -> { if (tag == "textarea") style(e, "white-space: pre-wrap"); e.name = "div"; tag = "div" }
            "button", "label", "output", "time", "data" -> { e.name = "span"; tag = "span" }
            "video", "audio" -> if (e["src"].isNullOrBlank() && e.childrenNamed("source").isEmpty()) { unwrap(e, place); return } else if (e["controls"] == null) e["controls"] = "controls"
            "img" -> if (e["src"].isNullOrBlank()) { e.remove(); return } else if (e["alt"] == null) e["alt"] = ""
            "wbr" -> {}
        }

        // XHTML has no noscript, and an object without data or a parameter without a value say nothing.
        if (tag == "noscript" || tag == "object" && e["data"] == null && e["type"] == null) { unwrap(e, place); return }
        if (tag == "param" && (e["name"] == null || e["value"] == null)) { e.remove(); return }

        // A part of a list, a table or the like outside of what it is part of.
        if (tag in HtmlTables.PARTS && !partIsHome(tag, parent)) {
            if (tag == "li" && !place.phrasing) { gather(e, "ul") { it.localName.equals("li", true) }?.let { element(it, place) }; return }
            if (tag in EMPTY_PARTS) { e.remove(); return }
            tag = become(e, if (place.phrasing) "span" else "div", tag, display = place.phrasing || tag in TABLE_LOOK)
        }

        // What may not stand inside an element further up.
        if (tag == "a" && "a" in place.around || tag == "label" && "label" in place.around || tag == "dfn" && "dfn" in place.around) { e.name = "span"; tag = "span" }
        if (tag == "form" && "form" in place.around) { e.name = "div"; tag = "div" }
        if ((tag == "header" || tag == "footer") && ("header" in place.around || "footer" in place.around || "address" in place.around)) { e.name = "div"; tag = "div" }
        if ("address" in place.around && (tag == "address" || tag in SECTIONING || tag in HtmlTables.HEADINGS)) tag = become(e, "div", tag)
        if (tag == "main") {
            if (mainSeen || place.around.any { it in NO_MAIN }) { e.name = "div"; tag = "div" } else mainSeen = true
        }
        if (tag == "table" && "caption" in place.around) tag = become(e, "div", tag)
        if (tag == "area" && "map" !in place.around) { e.remove(); return }

        // An element that needs flow content around it, in a place for text, becomes a span that looks like it.
        if (place.phrasing && (tag in HtmlTables.FLOW_ONLY)) {
            if (tag == "hr") { e.name = "br"; tag = "br"; for (a in e.attributes.keys) if (a != "id" && a != "class") e[a] = null } else tag = become(e, "span", tag, display = true)
        } else if (!place.phrasing && tag !in HtmlTables.TRANSPARENT && (tag in INLINE || tag == "p" || tag in HtmlTables.HEADINGS || tag == "pre")) {
            // Blocks inside an inline element, or lists and tables inside a paragraph: the outer one becomes a div.
            if (tag in INLINE && hasBlocks(e)) tag = become(e, "div", tag)
            else if (tag == "p" && e.descendants().any { it.localName in STRUCTURES }) tag = become(e, "div", null).also { style(e, "margin: 1em 0") }
        }

        if (tag == "table") tableAttributes(e)
        cleanAttributes(e)
        if (tag == "area" && e["href"] != null && e["alt"] == null) e["alt"] = ""
        if (tag == "bdo" && e["dir"] == null) { e.name = "span"; tag = "span" }
        if (tag == "img" && e["src"] == null && e["srcset"] == null) { e.remove(); return }
        if (tag == "map" && e["name"] != null && e["id"] != null && e["name"] != e["id"]) e["id"] = e["name"]
        if (tag in HtmlTables.VOID) { for (c in e.children.toList()) c.remove(); return }

        // How its children must stand.
        when (tag) {
            "ul", "ol", "menu" -> wrapOthers(e, "li") { it == "li" || it == "script" || it == "template" }
            "dl" -> if (!definitionList(e)) { e.name = "div"; children(e, place.with("div")); return }
            "table" -> table(e)
            "thead", "tbody", "tfoot" -> { e.children.toList().forEach { if (it is XmlText && it.text.isNotBlank()) wrap(listOf(it), "tr") }; wrapOthers(e, "tr") { it == "tr" || it == "script" || it == "template" } }
            "tr" -> wrapOthers(e, "td") { it == "td" || it == "th" || it == "script" || it == "template" }
            "colgroup" -> for (c in e.children.toList()) if (c is XmlElement && c.localName != "col" || c is XmlText && c.text.isNotBlank()) c.remove()
            "figure" -> captions(e)
            "details" -> summary(e)
            "fieldset" -> legend(e)
            "ruby" -> {}
        }
        val phrasing = when (tag) {
            in HtmlTables.TRANSPARENT -> place.phrasing
            "p", "pre", "summary", "legend", "rt", "rp", "rb", "rtc", "option", "textarea", "address" -> tag != "address"
            in HtmlTables.HEADINGS, in INLINE -> true
            else -> false
        }
        children(e, place.with(tag, phrasing))
        if ((tag == "ul" || tag == "ol" || tag == "table") && converted && e.elements.isEmpty()) e.remove()
    }

    /** An SVG drawing or a formula, which HTML's rules do not reach. */
    private fun foreign(e: XmlElement) {
        for (x in listOf(e) + e.descendants().toList()) {
            if (converted) {
                if (x.localName == "script" || x.localName == "foreignObject") { x.remove(); continue }
                for (a in x.attributes.keys) if (a.lowercase().startsWith("on") || ':' in a && a.substringBefore(':') !in setOf("xlink", "xml", "xmlns") || a == "style" && x["style"].isNullOrBlank()) x[a] = null
                // A link here runs code as well as one of HTML does, and an animation can give it that value later.
                for (a in x.attributes.keys) if (a.substringAfter(':') == "href") { val was = x[a].orEmpty(); val now = url(was); if (now != was.trim()) x[a] = now }
                if ((x.localName == "set" || x.localName == "animate") && x["attributeName"]?.trim()?.substringAfter(':') == "href") { x.remove(); continue }
            }
            id(x)
        }
    }

    /** Gives [e] another name, with the look of [was] when that is not null, and answers the name. */
    private fun become(e: XmlElement, tag: String, was: String?, display: Boolean = false): String {
        e.name = tag
        val look = listOfNotNull(if (display && was != null) "display: ${HtmlTables.displayOf(was)}" else null, HtmlTables.LOOK[was])
        if (look.isNotEmpty()) style(e, look.joinToString("; "))
        return tag
    }

    /** Puts [css] in front of the style of [e], which so wins over it. */
    private fun style(e: XmlElement, css: String) {
        val own = e["style"]?.trim()?.trimEnd(';').orEmpty()
        e["style"] = if (own.isEmpty()) css else "$css; $own"
    }

    /** Puts what [e] holds in its place, and goes on with it there. */
    private fun unwrap(e: XmlElement, place: Place) {
        val parent = e.parent ?: return
        val inside = e.children.toList()
        val only = inside.singleOrNull()
        if (only != null) {
            only.remove()
            e.replaceWith(only)
        } else {
            for (n in inside) { n.remove(); parent.insertBefore(n, e) }
            e.remove()
        }
        for (n in inside) if (n is XmlElement && n.parent === parent) element(n, place)
    }

    private fun wrap(nodes: List<XmlNode>, tag: String): XmlElement {
        val made = XmlElement(tag)
        nodes.first().replaceWith(made)
        for (n in nodes) { n.remove(); made.append(n) }
        return made
    }

    /** Wraps every run of content of [e] whose elements [allowed] does not accept into a new [tag]. */
    private fun wrapOthers(e: XmlElement, tag: String, allowed: (String) -> Boolean) {
        val inside = e.children.toList()
        if (inside.none { if (it is XmlElement) !allowed(it.localName.lowercase()) else !it.isSpace() }) return
        // All children go back in one after the other, since to find the place of each would take the longer the more there are.
        e.clear()
        var made: XmlElement? = null
        // White space that belongs to the run only when more of the run follows it.
        val space = ArrayList<XmlNode>()
        fun flush() { for (n in space) e.append(n); space.clear() }
        for (n in inside) when {
            n is XmlElement && allowed(n.localName.lowercase()) -> { made = null; flush(); e.append(n) }
            n is XmlElement || !n.isSpace() -> {
                val home = made ?: XmlElement(tag).also { made = it; flush(); e.append(it); if (tag == "li") style(it, "list-style-type: none") }
                for (s in space) home.append(s)
                space.clear()
                home.append(n)
            }
            else -> space.add(n)
        }
        flush()
    }

    private fun XmlNode.isSpace(): Boolean = this is XmlRaw || this is XmlText && text.isBlank()

    /** Wraps [e] and the siblings after it that [same] accepts into a new [tag]. */
    private fun gather(e: XmlElement, tag: String, same: (XmlElement) -> Boolean): XmlElement? {
        if (e.parent == null) return null
        val run = ArrayList<XmlNode>()
        var n: XmlNode? = e
        while (n != null && (n is XmlElement && same(n) || n.isSpace())) { run.add(n); n = n.nextSibling }
        while (run.last().isSpace()) run.removeAt(run.lastIndex)
        return wrap(run, tag)
    }

    private fun partIsHome(tag: String, parent: XmlElement): Boolean {
        val p = parent.localName.lowercase()
        return when (tag) {
            "li" -> p == "ul" || p == "ol" || p == "menu" || p == "dir"
            "dt", "dd" -> p == "dl" || p == "div" && parent.parent?.localName == "dl"
            "caption", "colgroup", "thead", "tbody", "tfoot" -> p == "table"
            "col" -> p == "colgroup" || p == "table"
            "tr" -> p == "table" || p == "thead" || p == "tbody" || p == "tfoot"
            "td", "th" -> p == "tr"
            "figcaption" -> p == "figure"
            "legend" -> p == "fieldset"
            "summary" -> p == "details"
            "rb", "rtc", "rp", "rt" -> p == "ruby" || p == "rtc"
            "option", "optgroup" -> p == "select" || p == "datalist" || p == "optgroup"
            "source" -> p == "audio" || p == "video" || p == "picture"
            "track" -> p == "audio" || p == "video"
            "param" -> p == "object"
            else -> false
        }
    }

    /** Puts the children of [dl] in the order HTML asks for, or answers false when it is no list of definitions. */
    private fun definitionList(dl: XmlElement): Boolean {
        for (n in dl.children.toList()) if (n is XmlText && n.text.isNotBlank()) wrap(listOf(n), "dd")
        val names = dl.elements.map { it.localName.lowercase() }.filter { it != "script" && it != "template" }
        if (names.all { it == "div" }) return names.isNotEmpty() || !converted
        if ("div" in names || names.any { it != "dt" && it != "dd" }) {
            if (names.none { it == "dt" }) return false
            wrapOthers(dl, "dd") { it == "dt" || it == "dd" }
        }
        val now = dl.elements.map { it.localName.lowercase() }.filter { it == "dt" || it == "dd" }
        if (now.firstOrNull() != "dt") return false
        if (now.last() != "dd") dl.append(XmlElement("dd"))
        return true
    }

    /** The parts of [table] in the order of HTML 4.9.1: a caption, the columns, a head, the bodies and a foot. */
    private fun table(table: XmlElement) {
        val home = table.parent!!
        for (n in table.children.toList()) {
            val name = (n as? XmlElement)?.localName?.lowercase()
            when {
                n.isSpace() -> {}
                name in TABLE_CHILDREN || name == "script" || name == "template" -> {}
                name == "td" || name == "th" -> {}
                // What stands loose in a table shows above it (HTML, 13.2.6.4.9).
                else -> { n.remove(); home.insertBefore(n, table); if (n is XmlElement) element(n, Place(phrasing = false, around = emptySet())) }
            }
        }
        if (table.elements.any { it.localName == "td" || it.localName == "th" }) wrapOthers(table, "tr") { it != "td" && it != "th" }
        if (table.elements.any { it.localName == "col" }) wrapOthers(table, "colgroup") { it != "col" }
        val parts = table.elements
        if (parts.any { it.localName == "tr" } && parts.any { it.localName == "tbody" || it.localName == "tfoot" }) wrapOthers(table, "tbody") { it != "tr" }
        var head = false
        for (p in table.childrenNamed("caption").drop(1)) { p.remove(); home.insertBefore(p, table); become(p, "div", null); element(p, Place(phrasing = false, around = emptySet())) }
        for (p in table.childrenNamed("thead")) if (head || table.elements.takeWhile { it !== p }.any { it.localName == "tbody" || it.localName == "tr" }) p.name = "tbody" else head = true
        val feet = table.childrenNamed("tfoot")
        for (p in feet.drop(1)) p.name = "tbody"
        val order = listOf("caption", "colgroup", "thead", "tbody", "tfoot")
        fun rank(e: XmlElement) = when (val n = e.localName) { "tr", "script", "template" -> 3; else -> order.indexOf(n) }
        val now = table.elements
        val sorted = now.sortedBy(::rank)
        if (now.indices.any { now[it] !== sorted[it] }) {
            for (p in now) p.remove()
            for (p in sorted) table.append(p)
        }
        if (table.childrenNamed("thead").isNotEmpty() && table.childrenNamed("tr").isNotEmpty()) wrapOthers(table, "tbody") { it != "tr" }
    }

    private fun captions(figure: XmlElement) {
        val all = figure.childrenNamed("figcaption")
        for (c in all.drop(1)) c.name = "div"
        val caption = all.firstOrNull() ?: return
        val content = figure.children.filterNot { it.isSpace() }
        if (content.first() !== caption && content.last() !== caption) { caption.remove(); figure.append(caption) }
    }

    private fun legend(set: XmlElement) {
        val all = set.childrenNamed("legend")
        for (l in all.drop(1)) l.name = "div"
        val first = all.firstOrNull() ?: return
        if (set.children.first { !it.isSpace() } !== first) { first.remove(); set.insertBefore(first, set.children.first()) }
    }

    private fun summary(details: XmlElement) {
        val all = details.childrenNamed("summary")
        for (s in all.drop(1)) s.name = "div"
        val first = all.firstOrNull() ?: XmlElement("summary").also { it.text = "\u2026"; if (details.children.isEmpty()) details.append(it) else details.insertBefore(it, details.children.first()) }
        val content = details.children.first { !it.isSpace() }
        if (content !== first) { first.remove(); details.insertBefore(first, details.children.first()) }
    }

    /** Whether [e] holds an element that needs flow content around it. */
    private fun hasBlocks(e: XmlElement): Boolean = e.elements.any {
        val n = it.localName.lowercase()
        n in HtmlTables.FLOW_ONLY || n == "li" || n != "svg" && n != "math" && hasBlocks(it)
    }

    /* ── attributes ──────────────────────────────────────────────────── */

    private fun id(e: XmlElement) {
        val id = e["id"] ?: return
        var now = id.trim().split(' ', '\t', '\n', '\r', '\u000C').filter { it.isNotEmpty() }.joinToString("-")
        if (now.isEmpty()) { e["id"] = null; return }
        if (now in ids) {
            if (now == id) { e["id"] = null; return }
            var n = nextNumbers[now] ?: 2
            while ("$now-$n" in ids) n++
            nextNumbers[now] = n + 1
            now = "$now-$n"
        }
        ids += now
        if (now != id) { renamedIds.getOrPut(id) { now }; e["id"] = now }
    }

    private fun cleanAttributes(e: XmlElement) {
        val tag = e.localName
        for ((name, value) in e.attributes) {
            if (name.startsWith("xmlns")) {
                if (tag != "html" && name == "xmlns" && value == PackageSkeleton.XHTML && converted) e[name] = null
                continue
            }
            if (':' in name) {
                val keep = when {
                    name == "xml:lang" || name == "epub:type" -> value.isNotBlank()
                    converted -> false
                    // Of the names of XML itself, XHTML has only the language.
                    else -> !name.startsWith("xml:") && e.namespaceOf(name.substringBefore(':')) != null
                }
                if (name == "xml:id" && e["id"] == null) e["id"] = value
                if (!keep) e[name] = null
                continue
            }
            val lower = name.lowercase()
            if (obsolete(e, tag, lower, value.trim())) { e[name] = null; continue }
            val keep = if (converted) HtmlTables.keeps(tag, lower) else '-' in tag || HtmlTables.allows(tag, lower)
            if (!keep) { e[name] = null; continue }
            if (lower != name) { e[name] = null; if (e[lower] == null) e[lower] = value }
            checked(e, tag, lower, value)
        }
        // The two ways to say the language must agree (EPUB 3.3, 6.1.4).
        val lang = e["lang"]
        val xmlLang = e["xml:lang"]
        for (a in listOf("lang", "xml:lang")) e[a]?.let { if (it.isNotEmpty() && !PackageMetadata.isLanguageTag(it)) e[a] = null }
        if (lang != null && xmlLang != null && !lang.equals(xmlLang, ignoreCase = true)) e["lang"] = e["xml:lang"]
        id(e)
    }

    /** Repairs the [value] of an attribute that HTML knows. */
    private fun checked(e: XmlElement, tag: String, name: String, value: String) {
        val v = value.trim()
        when (name) {
            "dir" -> if (v.lowercase() !in setOf("ltr", "rtl", "auto")) e[name] = null else if (v != v.lowercase()) e[name] = v.lowercase()
            "style" -> {
                val css = if (converted || !CssEdit.isStyle(value)) CssEdit.cleanStyle(value) else value
                if (css.isBlank()) e[name] = null else if (css != value) e[name] = css
            }
            "width", "height" -> if (tag != "svg" && !(v.isNotEmpty() && v.all { it in '0'..'9' })) { e[name] = null; length(v)?.let { style(e, "$name: $it") } }
            "colspan", "rowspan", "span" -> {
                val n = v.toIntOrNull()
                if (n == null || n < (if (name == "rowspan") 0 else 1) || n > (if (name == "rowspan") 65534 else 1000)) e[name] = null else if (v != value || v.startsWith("+")) e[name] = "$n"
            }
            "start", "value" -> if (tag == "ol" || tag == "li") { if (v.toIntOrNull() == null || tag == "li" && e.parent?.localName != "ol") e[name] = null else if (v != value || v.startsWith("+")) e[name] = "${v.toInt()}" }
            "href", "src", "poster" -> if (tag != "base") {
                if (v.isEmpty()) e[name] = null else { val fixed = url(v); if (fixed == null) e[name] = null else if (fixed != value) e[name] = fixed }
            }
            "border" -> {}
            "scope" -> if (v.lowercase() !in setOf("row", "col", "rowgroup", "colgroup")) e[name] = null
            "hidden" -> if (converted && v != "hidden" || v !in HIDDEN) e[name] = "hidden"
            "usemap" -> if (!v.startsWith("#") || v.length < 2) e[name] = null
            "name" -> if (tag == "map" && v.isEmpty()) e[name] = null
            "controls", "loop", "open", "reversed" -> if (converted && v != name) e[name] = name
        }
    }

    /** [v] with every character that a URL cannot have escaped, or null for one that no reader follows. */
    private fun url(written: String): String? {
        // What a browser takes out before it looks for the scheme (URL, 4.4).
        val v = written.trim { it.code <= 0x20 }.filter { it != '\t' && it != '\n' && it != '\r' }
        val scheme = SCHEME.find(v)?.groupValues?.get(1)?.lowercase()
        if (converted && scheme != null && scheme !in setOf("http", "https", "mailto", "tel", "data")) return null
        if ((scheme == "http" || scheme == "https") && !HOST.containsMatchIn(v)) return null
        if (v.none { it in " <>\"{}|\\^`" } && !BAD_PERCENT.containsMatchIn(v)) return v
        val out = StringBuilder()
        for (c in BAD_PERCENT.replace(v, "%25")) when (c) {
            '\\' -> out.append(if (scheme == null) "/" else "%5C")
            in " <>\"{}|^`" -> out.append('%').append(c.code.toString(16).uppercase())
            else -> out.append(c)
        }
        return out.toString()
    }

    private fun length(v: String): String? {
        val t = v.lowercase().removeSuffix("px").trim()
        val n = t.removeSuffix("%").trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        return n.toPlainDecimal() + if (t.endsWith("%")) "%" else "px"
    }

    private fun fontAttributes(e: XmlElement) {
        val css = ArrayList<String>()
        color(e["color"])?.let { css += "color: $it" }
        e["face"]?.trim()?.takeIf { it.isNotEmpty() }?.let { css += "font-family: " + it.split(',').map(String::trim).filter { f -> f.isNotEmpty() }.joinToString(", ") { f -> if (f.all { c -> c.isLetter() || c == '-' }) f else "'" + f.trim('"', '\'').replace("'", "") + "'" } }
        e["size"]?.trim()?.let { size ->
            // HTML, 15.3.4: 1 to 7, or steps from 3.
            val n = (if (size.startsWith("+") || size.startsWith("-")) size.removePrefix("+").toIntOrNull()?.plus(3) else size.toIntOrNull())?.coerceIn(1, 7)
            if (n != null) css += "font-size: " + listOf("x-small", "small", "medium", "large", "x-large", "xx-large", "300%")[n - 1]
        }
        for (a in listOf("color", "face", "size")) e[a] = null
        if (css.isNotEmpty()) style(e, css.joinToString("; "))
    }

    private fun color(v: String?): String? {
        val t = v?.trim()?.lowercase() ?: return null
        return when {
            HEX.matches(t) -> if (t.startsWith("#")) t else "#$t"
            t.isNotEmpty() && t.all { it in 'a'..'z' } -> t
            else -> null
        }
    }

    /** The attributes of a table that its cells show. */
    private fun tableAttributes(table: XmlElement) {
        val cells = ArrayList<XmlElement>()
        fun collect(e: XmlElement) { for (c in e.elements) { val n = c.localName.lowercase(); if (n == "td" || n == "th") cells += c else if (n != "table") collect(c) } }
        collect(table)
        val css = ArrayList<String>()
        val border = table["border"]?.trim()
        if (border != null && border != "" && border != "1") {
            table["border"] = null
            border.removeSuffix("px").toDoubleOrNull()?.takeIf { it > 0 }?.let { style(table, "border: ${it.toPlainDecimal()}px solid"); css += "border: 1px solid" }
        }
        table["cellpadding"]?.let { length(it.trim()) }?.let { css += "padding: $it" }
        if (css.isNotEmpty()) for (c in cells) style(c, css.joinToString("; "))
        for (c in cells) if (c["valign"] == null) {
            var up = c.parent
            while (up != null && up !== table) { val v = up["valign"]; if (v != null) { c["valign"] = v; break }; up = up.parent }
        }
        for (row in table.descendants()) if (row.localName in ROW_PARTS && row["valign"] != null) row["valign"] = null
        table["align"]?.trim()?.lowercase()?.let {
            when (it) { "center", "middle" -> style(table, "margin-left: auto; margin-right: auto"); "left", "right" -> style(table, "float: $it") }
            table["align"] = null
        }
    }

    /** Whether [name] is an attribute that HTML dropped. Its meaning goes to the style of [e]. */
    private fun obsolete(e: XmlElement, tag: String, name: String, value: String): Boolean {
        val v = value.lowercase()
        when (name) {
            "align" -> when {
                tag == "img" || tag == "object" || tag == "embed" || tag == "iframe" -> when (v) { "left", "right" -> style(e, "float: $v"); "top", "middle", "bottom" -> style(e, "vertical-align: $v") }
                tag == "hr" -> when (v) { "left" -> style(e, "margin-left: 0; margin-right: auto"); "right" -> style(e, "margin-left: auto; margin-right: 0") }
                tag == "caption" -> if (v == "bottom") style(e, "caption-side: bottom") else if (v in ALIGN) style(e, "text-align: $v")
                v == "middle" -> style(e, "text-align: center")
                v in ALIGN -> style(e, "text-align: $v")
            }
            "valign" -> if (v in setOf("top", "middle", "bottom", "baseline")) style(e, "vertical-align: $v")
            "bgcolor" -> color(value)?.let { style(e, "background-color: $it") }
            "text" -> if (tag == "body") color(value)?.let { style(e, "color: $it") } else return false
            "width", "height" -> { if (tag !in SIZED) return false; length(value)?.let { style(e, "$name: $it") } }
            "nowrap" -> style(e, "white-space: nowrap")
            "cellspacing" -> length(value)?.let { style(e, "border-spacing: $it") }
            "hspace" -> length(value)?.let { style(e, "margin-left: $it; margin-right: $it") }
            "vspace" -> length(value)?.let { style(e, "margin-top: $it; margin-bottom: $it") }
            "border" -> { if (tag == "table") return false; value.removeSuffix("px").toDoubleOrNull()?.let { style(e, if (it > 0) "border: ${it.toPlainDecimal()}px solid" else "border: 0") } }
            "clear" -> if (v == "all" || v == "both" || v == "left" || v == "right") style(e, "clear: ${if (v == "all") "both" else v}")
            "size" -> { if (tag != "hr") return false; length(value)?.let { style(e, "height: $it") } }
            "color" -> { if (tag == "link") return false; color(value)?.let { style(e, (if (tag == "hr") "background-color" else "color") + ": $it") } }
            "type" -> {
                if (tag == "ol" && value in setOf("1", "a", "A", "i", "I")) return false
                if (tag != "ul" && tag != "li" && tag != "ol") return false
                val css = when (value) { "1" -> "decimal"; "a" -> "lower-alpha"; "A" -> "upper-alpha"; "i" -> "lower-roman"; "I" -> "upper-roman"; else -> v.takeIf { it in setOf("disc", "circle", "square") } }
                css?.let { style(e, "list-style-type: $it") }
            }
            "name" -> {
                if (tag != "a") return false
                val target = value.split(' ', '\t', '\n').filter { it.isNotEmpty() }.joinToString("-")
                val own = e["id"]
                if (own == null) { if (target.isNotEmpty() && target !in ids) { e["id"] = target; if (target != value) renamedIds[value] = target } }
                else if (own != value && value.isNotEmpty()) renamedIds.getOrPut(value) { own }
            }
            "language" -> if (tag != "script") return false
            else -> return false
        }
        return true
    }

    companion object {
        const val SVG = "http://www.w3.org/2000/svg"
        const val MATHML = "http://www.w3.org/1998/Math/MathML"
        const val XLINK = "http://www.w3.org/1999/xlink"

        /** Deeper than any page needs, and shallow enough for the stack of a phone. */
        const val MAX_DEPTH = 128

        private val WATCHED = setOf("a", "label", "dfn", "form", "header", "footer", "address", "caption", "article", "aside", "nav", "map")
        private val NO_MAIN = setOf("article", "aside", "nav", "header", "footer")
        private val SECTIONING = setOf("article", "aside", "nav", "section")
        private val INLINE = HtmlTables.PHRASING - HtmlTables.TRANSPARENT - HtmlTables.VOID -
            setOf("svg", "math", "script", "template", "select", "datalist", "iframe", "textarea", "picture", "ruby", "link", "meta")
        private val STRUCTURES = setOf("ul", "ol", "dl", "table", "hr", "form", "fieldset", "figure")
        private val EMPTY_PARTS = setOf("col", "colgroup", "source", "track", "param", "base", "title", "style", "head", "option", "optgroup")
        private val TABLE_LOOK = setOf("tr", "td", "th", "thead", "tbody", "tfoot")
        private val TABLE_CHILDREN = setOf("caption", "colgroup", "col", "thead", "tbody", "tfoot", "tr")
        private val ROW_PARTS = setOf("tr", "thead", "tbody", "tfoot")
        private val SIZED = setOf("table", "td", "th", "tr", "col", "colgroup", "hr", "pre", "thead", "tbody", "tfoot", "p", "div", "li", "ul", "ol", "dl", "caption", "span", "h1", "h2", "h3", "h4", "h5", "h6")
        private val ALIGN = setOf("left", "right", "center", "justify")
        private val HIDDEN = setOf("", "hidden", "until-found")
        private val HEX = Regex("#?([0-9a-f]{3}|[0-9a-f]{6})")
        private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
        private val HOST = Regex("^[a-zA-Z]+://[^/?#\\s<>\"{}|\\\\^`]+([/?#]|$)")
        private val BAD_PERCENT = Regex("%(?![0-9a-fA-F]{2})")
        private val ROOT = Regex("<[a-zA-Z_]")
        private val HTML_DOCTYPE = Regex("<!DOCTYPE\\s+html(\\s+SYSTEM\\s+[\"']about:legacy-compat[\"'])?\\s*>", RegexOption.IGNORE_CASE)
        private val CONTENT_TYPE = Regex("\\s*text/html\\s*;\\s*charset=utf-8\\s*", RegexOption.IGNORE_CASE)
        private val ENTITY = Regex("&([a-zA-Z][a-zA-Z0-9]*);")
        private val XML_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos")
    }
}
