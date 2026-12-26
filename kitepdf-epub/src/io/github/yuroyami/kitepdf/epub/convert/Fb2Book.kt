package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.EpubIdentifier
import io.github.yuroyami.kitepdf.epub.EpubSeries
import io.github.yuroyami.kitepdf.epub.write.EpubMetadataEditor
import io.github.yuroyami.kitepdf.epub.HtmlParser

/**
 * A FictionBook 2 book (#946) as an EPUB package: `description/title-info` gives the metadata,
 * each top-level `section` of a body without a name a chapter, the section titles the table of contents,
 * and `binary` elements the images. A body with a name, such as `notes` or `comments`, is one chapter
 * of its own after the main body (#1186). Lenient as the other readers: an unknown element keeps its
 * text, and a broken `binary` is left out with a warning.
 */
internal object Fb2Book {

    /** Whether [bytes] are an FB2 file: XML whose root is `FictionBook`, with a prefix or without. */
    fun isFb2(bytes: ByteArray): Boolean {
        // A comment before the root, a licence say, may be longer than any fixed prefix (#1187).
        var size = 4096
        while (true) {
            val whole = size >= bytes.size
            val root = rootName(TextEncoding.decode(if (whole) bytes else bytes.copyOf(size)))
            if (root != null || whole) return root != null && local(root) == "fictionbook"
            size = if (size > bytes.size / 8) bytes.size else size * 8
        }
    }

    /**
     * The name of the first element of [text], past white space, a declaration, instructions, comments
     * and a document type. Empty for text that is not XML, and null when [text] ends before the name does.
     */
    private fun rootName(text: String): String? {
        var i = 0
        while (true) {
            while (i < text.length && (text[i].isWhitespace() || text[i] == '\uFEFF')) i++
            if (i >= text.length) return null
            if (text[i] != '<') return ""
            val close = when {
                text.startsWith("<!--", i) -> "-->"
                text.startsWith("<?", i) -> "?>"
                // A document type may hold declarations of its own, each with a `>`.
                text.startsWith("<!", i) -> {
                    val inner = text.indexOf('[', i)
                    val end = text.indexOf('>', i)
                    if (end < 0) return null
                    if (inner in 0 until end) "]" else ">"
                }
                else -> {
                    val end = (i + 1 until text.length).firstOrNull { text[it].isWhitespace() || text[it] == '>' || text[it] == '/' } ?: return null
                    return text.substring(i + 1, end)
                }
            }
            val end = text.indexOf(close, i + 2)
            if (end < 0) return null
            i = end + close.length
            if (close == "]") i = text.indexOf('>', i).also { if (it < 0) return null } + 1
        }
    }

    /** The FB2 file inside a ZIP, as `.fb2.zip` books ship, or null. */
    fun fromZip(bytes: ByteArray): ByteArray? = runCatching {
        val zip = ZipReader(bytes)
        val name = zip.names.firstOrNull { it.lowercase().endsWith(".fb2") } ?: return null
        zip.read(name)
    }.getOrNull()

    private class Meta(var title: String = "Untitled", var lang: String? = null, var annotation: String? = null, var cover: String? = null)

    fun convert(bytes: ByteArray): ByteArray {
        val root = shallow(KiteXml.parse(TextEncoding.decode(bytes))).let { r -> if (local(r.tag) == "fictionbook") r else r.find("fictionbook") ?: r }
        val meta = Meta()
        root.child("description")?.child("title-info")?.let { info ->
            info.child("book-title")?.let { meta.title = textOf(it).trim().ifEmpty { meta.title } }
            info.child("lang")?.let { meta.lang = textOf(it).trim().ifEmpty { null } }
            info.child("annotation")?.let { meta.annotation = blocksOf(it) }
            info.child("coverpage")?.child("image")?.let { meta.cover = hrefOf(it)?.removePrefix("#") }
        }
        val book = BookPackager(meta.title, meta.lang)
        book.metadata.description = meta.annotation
        root.child("description")?.let { fill(book.metadata, it) }
        // The images: base64 inside the file.
        val images = HashMap<String, String>()
        for (bin in root.children("binary")) {
            val id = bin.attrs["id"] ?: continue
            val type = bin.attrs["content-type"] ?: "image/jpeg"
            val data = decodeBase64(textOf(bin))
            if (data == null) { kiteWarn { "fb2: binary $id does not decode and is left out" }; continue }
            val path = "images/" + safe(id)
            book.resource(path, data, type)
            images[id] = path
        }
        meta.cover?.let { images[it] }?.let { book.coverImage = it }

        // A file and the elements it shows. The first body without a name is the book. The rest follow in their
        // order: one with a name holds notes or comments and is one file, and one without is more of the book (#1186).
        val chapters = ArrayList<Pair<String, List<KiteXmlNode.Element>>>()
        val nav = ArrayList<BookPackager.NavEntry>()
        val bodies = root.children("body")
        // A section inside another needs an id, or its entry in the contents goes to the start of the chapter.
        var made = 0
        fun name(section: KiteXmlNode.Element) {
            for (s in section.children("section")) {
                made++
                if (s.attrs["id"] == null && s.child("title") != null) s.attrs = s.attrs + ("id" to "kite-section-$made")
                name(s)
            }
        }
        val main = bodies.firstOrNull { it.attrs["name"].isNullOrBlank() } ?: bodies.firstOrNull { it.attrs["name"] != "notes" } ?: bodies.firstOrNull()
        for (body in listOfNotNull(main) + bodies.filter { it !== main }) {
            val name = body.attrs["name"]?.trim()?.takeIf { it.isNotEmpty() && body !== main }
            val label = body.child("title")?.let(::labelOf)
            val content = body.children.filterIsInstance<KiteXmlNode.Element>()
            if (name != null) {
                var file = "${safe(name)}.xhtml"
                while (file == "nav.xhtml" || file.startsWith("ch") || chapters.any { it.first.equals(file, ignoreCase = true) }) file = "_$file"
                chapters += file to content
                nav += BookPackager.NavEntry(label ?: name.replaceFirstChar { it.uppercaseChar() }, file)
                continue
            }
            val sections = body.children("section")
            sections.forEach(::name)
            val before = content.filter { local(it.tag) != "section" }
            val first = "ch${chapters.size + 1}.xhtml"
            if (sections.isEmpty()) chapters += first to content
            val entries = sections.mapIndexed { i, s ->
                val file = "ch${chapters.size + 1}.xhtml"
                chapters += file to (if (i == 0) before + s else listOf(s))
                navOf(s, file) ?: BookPackager.NavEntry("Chapter ${chapters.size}", file)
            }
            // A further body stands under its own title, as the first one stands under the book's.
            if (body !== main && label != null) nav += BookPackager.NavEntry(label, first, entries) else nav += entries
        }
        // Where each id lives, so a link anywhere goes to the right file.
        val fileOf = HashMap<String, String>()
        for ((file, els) in chapters) for (e in els) collectIds(e, file, fileOf)

        val conv = Converter(images, fileOf)
        for ((file, els) in chapters) {
            val body = StringBuilder()
            for (e in els) conv.block(e, body, 1)
            book.chapter(BookPackager.Chapter(file, page(meta.title, body.toString())))
        }
        nav.forEach(book::nav)
        return book.build()
    }

    /** The rest of `description` that an EPUB has a place for (FictionBook 2.1: title-info and publish-info). */
    private fun fill(m: EpubMetadataEditor, description: KiteXmlNode.Element) {
        val info = description.child("title-info")
        val print = description.child("publish-info")
        fun text(of: KiteXmlNode.Element?, name: String) = of?.child(name)?.let(::textOf)?.trim()?.takeIf { it.isNotEmpty() }
        fun people(name: String, role: String) = info?.children(name).orEmpty().mapNotNull { person(it, role) }
        m.creators = people("author", "aut")
        m.contributors = people("translator", "trl")
        m.subjects = info?.children("genre").orEmpty().map { textOf(it).trim() }.filter { it.isNotEmpty() } +
            text(info, "keywords").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        m.publisher = text(print, "publisher")
        // The year of the print edition, or else the date the work was written, which its value attribute has in ISO form.
        m.published = text(print, "year") ?: info?.child("date")?.let { it.attrs["value"]?.trim()?.takeIf { v -> v.isNotEmpty() } ?: textOf(it).trim().takeIf { v -> v.isNotEmpty() } }
        m.identifiers = listOfNotNull(text(print, "isbn")?.let { EpubIdentifier(it, "ISBN") })
        val sequence = info?.child("sequence") ?: print?.child("sequence")
        m.series = sequence?.attrs?.get("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { EpubSeries(it, sequence.attrs["number"]?.trim()?.toDoubleOrNull()?.takeIf { n -> n.isFinite() && n >= 0 }) }
    }

    private fun person(e: KiteXmlNode.Element, role: String): EpubContributor? {
        fun part(name: String) = e.child(name)?.let(::textOf)?.trim()?.takeIf { it.isNotEmpty() }
        val given = listOfNotNull(part("first-name"), part("middle-name")).joinToString(" ")
        val last = part("last-name")
        val name = listOf(given, last.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { part("nickname") ?: return null }
        return EpubContributor(name, role, sortName = if (last != null && given.isNotEmpty()) "$last, $given" else null)
    }

    /** The text of [e], with its paragraphs apart. */
    private fun blocksOf(e: KiteXmlNode.Element): String =
        e.children.joinToString(" ") { if (it is KiteXmlNode.Element) textOf(it) else (it as? KiteXmlNode.Text)?.text.orEmpty() }.trim()

    /** An element of the tree that [shallow] reads: its next child, and the element of the new tree that takes its text. */
    private class Level(val source: KiteXmlNode.Element, val holder: KiteXmlNode.Element?, var copy: KiteXmlNode.Element?) {
        var next = 0
    }

    /**
     * A copy of the tree of [root] at most [HtmlParser.MAX_DEPTH] elements deep, since what reads the tree calls itself once
     * for each level (#1417). A deeper element moves up to that level, after what stands before it, and what
     * follows it goes on in another element like the one it stood in, so the text keeps its order.
     */
    private fun shallow(root: KiteXmlNode.Element): KiteXmlNode.Element {
        fun add(tag: String, attrs: Map<String, String>, to: KiteXmlNode.Element): KiteXmlNode.Element =
            KiteXmlNode.Element(tag, attrs).also { it.parent = to; to.children.add(it) }
        val top = KiteXmlNode.Element(root.tag, root.attrs)
        val stack = arrayListOf(Level(root, null, top))
        while (stack.isNotEmpty()) {
            val at = stack.last()
            val child = at.source.children.getOrNull(at.next++)
            if (child == null) { stack.removeAt(stack.lastIndex); continue }
            val holder = at.holder
            if (child !is KiteXmlNode.Element) {
                (at.copy ?: add(at.source.tag, emptyMap(), holder!!).also { at.copy = it }).children.add(child)
            } else if (holder == null) {
                val copy = at.copy!!
                stack.add(Level(child, copy.takeIf { stack.size == HtmlParser.MAX_DEPTH }, add(child.tag, child.attrs, copy)))
            } else {
                val copy = at.copy
                if (copy != null && copy.children.isEmpty() && copy.attrs.isEmpty()) holder.children.removeAt(holder.children.lastIndex)
                at.copy = null
                stack.add(Level(child, holder, add(child.tag, child.attrs, holder)))
            }
        }
        return top
    }

    /** The entry of the table of contents for a [section] with a title, and those of its sections under it. */
    private fun navOf(section: KiteXmlNode.Element, file: String): BookPackager.NavEntry? {
        val label = section.child("title")?.let(::labelOf) ?: return null
        val id = section.attrs["id"]
        val kids = section.children("section").mapNotNull { navOf(it, file) }
        return BookPackager.NavEntry(label, if (id != null) "$file#$id" else file, kids)
    }

    private fun labelOf(title: KiteXmlNode.Element): String? =
        textOf(title).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }

    private fun page(title: String, body: String): String =
        """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>${BookPackager.text(title)}</title>""" +
            "<style>$CSS</style></head><body>$body</body></html>"

    private const val CSS = "p{margin:0;text-indent:1.5em}.subtitle{text-align:center;font-weight:bold;text-indent:0}" +
        ".poem{margin:1em 2em}.stanza{margin:0 0 1em 0}.v{text-indent:0}.epigraph{margin:1em 0 1em 30%;font-style:italic}" +
        ".author{text-align:right;text-indent:0;font-style:italic}.empty{height:1em}h1,h2,h3,h4,h5,h6{text-align:center}"

    private class Converter(val images: Map<String, String>, val fileOf: Map<String, String>) {
        fun block(e: KiteXmlNode.Element, out: StringBuilder, depth: Int) {
            val id = e.attrs["id"]?.let { """ id="${BookPackager.attr(it)}"""" } ?: ""
            when (local(e.tag)) {
                "section" -> { out.append("<section$id>"); for (c in e.children) if (c is KiteXmlNode.Element) block(c, out, depth + 1) else inlineText(c, out); out.append("</section>") }
                "title" -> { val h = "h${depth.coerceIn(1, 6)}"; out.append("<$h$id>"); for (c in e.children) if (c is KiteXmlNode.Element && local(c.tag) == "p") { inline(c, out); out.append(" ") } else inlineNode(c, out); out.append("</$h>") }
                "p" -> { out.append("<p$id>"); inline(e, out); out.append("</p>") }
                "subtitle" -> { out.append("<p class=\"subtitle\"$id>"); inline(e, out); out.append("</p>") }
                "empty-line" -> out.append("<div class=\"empty\"></div>")
                "poem" -> wrap(e, "div class=\"poem\"", "div", out, depth, id)
                "stanza" -> wrap(e, "div class=\"stanza\"", "div", out, depth, id)
                "v" -> { out.append("<p class=\"v\"$id>"); inline(e, out); out.append("</p>") }
                "epigraph" -> wrap(e, "blockquote class=\"epigraph\"", "blockquote", out, depth, id)
                "cite" -> wrap(e, "blockquote", "blockquote", out, depth, id)
                "annotation" -> wrap(e, "div", "div", out, depth, id)
                "text-author" -> { out.append("<p class=\"author\"$id>"); inline(e, out); out.append("</p>") }
                "image" -> image(e, out, block = true)
                "table" -> {
                    out.append("<table$id>")
                    for (tr in e.children) if (tr is KiteXmlNode.Element && local(tr.tag) == "tr") {
                        out.append("<tr>")
                        for (cell in tr.children) if (cell is KiteXmlNode.Element) {
                            val tag = if (local(cell.tag) == "th") "th" else "td"
                            val spans = listOf("colspan", "rowspan").mapNotNull { a -> cell.attrs[a]?.let { " $a=\"${BookPackager.attr(it)}\"" } }.joinToString("")
                            out.append("<$tag$spans>"); inline(cell, out); out.append("</$tag>")
                        }
                        out.append("</tr>")
                    }
                    out.append("</table>")
                }
                // An unknown element keeps its text, as a paragraph.
                else -> { out.append("<div$id>"); for (c in e.children) if (c is KiteXmlNode.Element) block(c, out, depth) else inlineText(c, out); out.append("</div>") }
            }
        }

        private fun wrap(e: KiteXmlNode.Element, open: String, close: String, out: StringBuilder, depth: Int, id: String) {
            out.append("<$open$id>")
            for (c in e.children) if (c is KiteXmlNode.Element) block(c, out, depth) else inlineText(c, out)
            out.append("</$close>")
        }

        fun inline(e: KiteXmlNode.Element, out: StringBuilder) { for (c in e.children) inlineNode(c, out) }

        private fun inlineText(n: KiteXmlNode, out: StringBuilder) {
            if (n is KiteXmlNode.Text && n.text.isNotBlank()) out.append(BookPackager.text(n.text))
        }

        fun inlineNode(n: KiteXmlNode, out: StringBuilder) {
            when (n) {
                is KiteXmlNode.Text -> out.append(BookPackager.text(n.text))
                is KiteXmlNode.Element -> {
                    val tag = when (local(n.tag)) {
                        "emphasis" -> "em"
                        "strong" -> "strong"
                        "strikethrough" -> "del"
                        "sub" -> "sub"
                        "sup" -> "sup"
                        "code" -> "code"
                        "style" -> "span"
                        "a" -> null
                        "image" -> { image(n, out, block = false); return }
                        else -> "span"
                    }
                    if (tag == null) {
                        val href = hrefOf(n) ?: ""
                        val target = if (href.startsWith("#")) (fileOf[href.removePrefix("#")]?.let { "$it$href" } ?: href) else href
                        val note = if (n.attrs["type"] == "note") """ epub:type="noteref"""" else ""
                        out.append("""<a href="${BookPackager.attr(target)}"$note>"""); inline(n, out); out.append("</a>")
                    } else {
                        out.append("<$tag>"); inline(n, out); out.append("</$tag>")
                    }
                }
                else -> {}
            }
        }

        private fun image(e: KiteXmlNode.Element, out: StringBuilder, block: Boolean) {
            val path = hrefOf(e)?.removePrefix("#")?.let { images[it] } ?: return
            val alt = BookPackager.attr(e.attrs["alt"] ?: "")
            if (block) out.append("""<p style="text-align:center;text-indent:0"><img src="$path" alt="$alt"/></p>""")
            else out.append("""<img src="$path" alt="$alt"/>""")
        }
    }

    private fun collectIds(e: KiteXmlNode.Element, file: String, into: MutableMap<String, String>) {
        e.attrs["id"]?.let { if (it !in into) into[it] = file }
        for (c in e.children) if (c is KiteXmlNode.Element) collectIds(c, file, into)
    }

    /** `l:href`, `xlink:href` or `href`: the parser may keep the prefix or drop it. */
    private fun hrefOf(e: KiteXmlNode.Element): String? = e.attrs["l:href"] ?: e.attrs["xlink:href"] ?: e.attrs["href"]
        ?: e.attrs.entries.firstOrNull { it.key.endsWith(":href") }?.value

    private fun local(tag: String): String = tag.substringAfter(':').lowercase()

    private fun KiteXmlNode.Element.child(name: String): KiteXmlNode.Element? =
        children.firstOrNull { it is KiteXmlNode.Element && local(it.tag) == name } as? KiteXmlNode.Element

    private fun KiteXmlNode.Element.children(name: String): List<KiteXmlNode.Element> =
        children.filterIsInstance<KiteXmlNode.Element>().filter { local(it.tag) == name }

    private fun KiteXmlNode.Element.find(name: String): KiteXmlNode.Element? {
        if (local(tag) == name) return this
        for (c in children) if (c is KiteXmlNode.Element) c.find(name)?.let { return it }
        return null
    }

    private fun textOf(el: KiteXmlNode.Element): String = buildString {
        for (c in el.children) when (c) {
            is KiteXmlNode.Text -> append(c.text)
            is KiteXmlNode.Element -> append(textOf(c))
            else -> {}
        }
    }

    private fun safe(id: String): String = id.map { if (it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') it else '_' }.joinToString("")

    /** Base64 of RFC 4648, white space ignored, or null when it does not decode. */
    private fun decodeBase64(s: String): ByteArray? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val out = io.github.yuroyami.kitepdf.core.ByteArrayBuilder(s.length * 3 / 4)
        var acc = 0
        var bits = 0
        for (ch in s) {
            if (ch.isWhitespace() || ch == '=') continue
            val v = alphabet.indexOf(ch)
            if (v < 0) return null
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) { bits -= 8; out.append(((acc ushr bits) and 0xFF).toByte()) }
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }
}
