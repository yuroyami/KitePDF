package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.epub.CssScan
import io.github.yuroyami.kitepdf.epub.HtmlParser
import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import io.github.yuroyami.kitepdf.epub.css.StyleRule
import io.github.yuroyami.kitepdf.epub.write.EpubBook
import io.github.yuroyami.kitepdf.epub.write.XhtmlCleaner

/**
 * Makes the drawings in the text of a page stand alone. On its page an inline `svg` takes the rules of the page, the
 * colour and font around it, and the symbols of other drawings. A Kindle file holds it as a file of its own, which sees
 * none of these, so they are written into it.
 */
internal class KindleStyles(private val book: EpubBook) {

    /** What the page declares for the box of a drawing, by property, whether a rule names its tag, and the [style] that the drawing had. */
    class Box(val declared: Map<String, String>, val namesTag: Boolean, val style: String?)

    private val sheets = HashMap<String, List<StyleRule>>()

    /** Writes into each drawing of [doc], the page at [home], what it takes from the page, and answers the box of each. */
    fun settle(home: String, doc: XmlDocument): Map<XmlElement, Box> {
        val drawings = drawingsOf(doc)
        if (drawings.isEmpty()) return emptyMap()
        val tree = HtmlParser.parse(doc.root.copy().markup, keepNames = true)
        val twins = twinsOf(tree)
        val boxes = HashMap<XmlElement, Box>()
        if (twins.size == drawings.size) {
            val resolver = StyleResolver(rulesOf(home, doc), ROOT_FONT, PAGE_WIDTH, refHeightPt = PAGE_HEIGHT)
            for ((drawing, twin) in drawings.zip(twins)) {
                boxes[drawing] = resolver.boxOf(twin).let { (declared, named) -> Box(declared, named, drawing["style"]?.let { styleOf(it) { name -> name !in INSIDE } }) }
                val parts = listOf(drawing) + drawing.descendants()
                val others = withDescendants(twin)
                if (parts.size != others.size) continue
                // What the `img` in its place does already, such as a transform, must not happen inside it again.
                drawing["style"]?.let { own -> drawing["style"] = styleOf(own) { it in INSIDE || it == "overflow" || it.startsWith("--") } }
                val host = resolver.liveSvgHost(twin)
                // The size of its own text, which an `em` or a percentage of the drawing counts from the text around it.
                val size = (others.getOrNull(1)?.let(resolver::liveSvgHost) ?: host).font.size
                for ((part, other) in parts.zip(others)) {
                    val font = if (part === drawing) "font-size: ${if (size % 1.0 == 0.0) size.toLong().toString() else size.toString()}px" else null
                    val given = listOfNotNull(host.style?.invoke(other), part["style"]?.trim()?.trimEnd(';')?.takeIf { it.isNotEmpty() }, font)
                    if (given.isNotEmpty()) part["style"] = given.joinToString("; ")
                }
            }
        }
        share(drawings)
        return boxes
    }

    /** The declarations of [style] whose property [keep] takes. */
    private fun styleOf(style: String, keep: (String) -> Boolean): String? = CssParser.parse("*{$style}", Origin.INLINE).flatMap { it.declarations }
        .filter { keep(it.property) }.joinToString(";") { "${it.property}:${it.value}" + if (it.important) " !important" else "" }.ifEmpty { null }

    /** Copies into each drawing the elements of other drawings that it names. */
    private fun share(drawings: List<XmlElement>) {
        if (drawings.size < 2) return
        var left = MAX_SHARED
        val sizes = HashMap<XmlElement, Int>()
        val homes = HashMap<String, Pair<XmlElement, XmlElement>>()
        for (d in drawings) for (e in sequenceOf(d) + d.descendants()) e["id"]?.let { if (it !in homes) homes[it] = d to e }
        // All copies are made first, so that none holds what another drawing got.
        val given = drawings.map { d ->
            val taken = LinkedHashMap<String, XmlElement>()
            val pending = arrayListOf(d)
            while (pending.isNotEmpty()) {
                val from = pending.removeAt(pending.lastIndex)
                for (e in sequenceOf(from) + from.descendants()) for ((name, value) in e.attributes) {
                    if ('#' !in value) continue
                    val ids = if (name == "href" || name.endsWith(":href")) listOfNotNull(value.trim().takeIf { it.startsWith("#") }?.drop(1))
                        else LOCAL_URL.findAll(value).map { it.groupValues[1] }.toList()
                    for (id in ids) {
                        val (home, element) = homes[id] ?: continue
                        if (home === d || id in taken || element === home) continue
                        val size = sizes.getOrPut(element) { 1 + element.descendants().count() }
                        if (size > left) continue
                        left -= size
                        taken[id] = element.copy()
                        pending += element
                    }
                }
            }
            taken.values
        }
        for ((d, elements) in drawings.zip(given)) {
            if (elements.isEmpty()) continue
            val prefix = if (d.prefix.isEmpty()) "" else "${d.prefix}:"
            val defs = XmlElement("${prefix}defs")
            d.append(defs)
            for (e in elements) defs.append(e)
        }
    }

    /** The rules of the page in the order of the cascade (HTML, 4.2.4 and 4.2.6). */
    private fun rulesOf(home: String, doc: XmlDocument): List<StyleRule> {
        val out = ArrayList<StyleRule>()
        for (e in doc.elements()) when (e.localName) {
            "link" -> if (isSheet(e)) e["href"]?.let { out += withMedia(sheets.getOrPut(pathOf(home, it)) { parse(text(pathOf(home, it)), pathOf(home, it)) }, e["media"]) }
            "style" -> out += withMedia(parse(e.text, home), e["media"])
        }
        return out
    }

    private fun parse(css: String, home: String): List<StyleRule> = CssParser.parse(imported(css, home, setOf(home)), Origin.AUTHOR)

    private fun imported(css: String, home: String, on: Set<String>): String = if (on.size > MAX_IMPORTS || !css.contains("@import", ignoreCase = true)) css
        else CssScan.replaceImports(css) { target, media ->
            val path = pathOf(home, target)
            if (path in on) "" else imported(text(path), path, on + path).let { if (media.isEmpty()) it else "@media $media {\n$it\n}" }
        }

    private fun pathOf(home: String, url: String): String = if (KiteDataUrl.isDataUrl(url)) url else book.resolve(home, url).orEmpty()

    private fun text(path: String): String = when {
        KiteDataUrl.isDataUrl(path) -> KiteDataUrl.decode(path)?.bytes
        path in book.zip && !book.isLocked(path) -> book.zip.read(path)
        else -> null
    }?.let { TextEncoding.decode(it) }.orEmpty()

    private fun withMedia(rules: List<StyleRule>, media: String?): List<StyleRule> =
        if (media.isNullOrBlank()) rules else rules.map { StyleRule(it.selectors, it.declarations, it.origin, listOf(media) + it.media) }

    companion object {
        private const val POINTS = 0.75
        private const val ROOT_FONT = 16 * POINTS
        private const val PAGE_WIDTH = 600 * POINTS
        private const val PAGE_HEIGHT = 800 * POINTS
        private const val MAX_IMPORTS = 8

        /** The most elements that the drawings of one page take from each other. */
        private const val MAX_SHARED = 50_000

        /** The properties that a drawing applies inside itself. The others are of its box, which is the one of the `img`. */
        val INSIDE = StyleResolver.SVG_PROPERTIES - StyleResolver.BOX_PROPERTIES - setOf("transform-origin", "mix-blend-mode")

        private val LOCAL_URL = Regex("""url\(\s*["']?#([^"')\s]+)""")

        /** Whether [link] names a style sheet that applies without a choice of the reader. */
        fun isSheet(link: XmlElement): Boolean {
            val rel = link["rel"].orEmpty().lowercase().split(' ', '\t', '\n', '\r')
            return "stylesheet" in rel && "alternate" !in rel
        }

        fun isDrawing(e: XmlElement): Boolean = e.localName == "svg" && e.namespace.let { it == XhtmlCleaner.SVG || it == KindleMarkup.XHTML || it == null }

        /** The outermost drawings of [doc], in its order. */
        private fun drawingsOf(doc: XmlDocument): List<XmlElement> {
            val inside = HashSet<XmlElement>()
            return doc.elements().filter { e ->
                val parent = e.parent
                if (parent != null && parent in inside) { inside += e; false } else if (e.localName == "svg" && isDrawing(e)) inside.add(e) else false
            }.toList()
        }

        private fun twinsOf(tree: KiteXmlNode.Element): List<KiteXmlNode.Element> {
            val out = ArrayList<KiteXmlNode.Element>()
            val pending = arrayListOf(tree)
            while (pending.isNotEmpty()) {
                val e = pending.removeAt(pending.lastIndex)
                if (e.tag == "svg") out += e else e.children.asReversed().forEach { if (it is KiteXmlNode.Element) pending += it }
            }
            return out
        }

        private fun withDescendants(e: KiteXmlNode.Element): List<KiteXmlNode.Element> {
            val out = ArrayList<KiteXmlNode.Element>()
            val pending = arrayListOf(e)
            while (pending.isNotEmpty()) {
                val at = pending.removeAt(pending.lastIndex)
                out += at
                at.children.asReversed().forEach { if (it is KiteXmlNode.Element) pending += it }
            }
            return out
        }
    }
}
