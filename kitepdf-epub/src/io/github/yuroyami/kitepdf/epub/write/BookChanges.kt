package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteImageInfo
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.xml.XmlText
import io.github.yuroyami.kitepdf.core.xml.XmlWriter
import io.github.yuroyami.kitepdf.epub.CONTENT_TYPES
import io.github.yuroyami.kitepdf.epub.EpubFlow
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubOrientation
import io.github.yuroyami.kitepdf.epub.EpubPageSpread
import io.github.yuroyami.kitepdf.epub.EpubSpread
import io.github.yuroyami.kitepdf.epub.Woff2Encoder
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl

/** The steps that the builder and the editor share. */
internal class BookChanges(val book: EpubBook) {

    val contents = BookContents(book)
    private val opfDir = EpubPaths.dirOf(book.opfPath)

    /** The style sheets that a chapter made from a fragment gets. In a book that is open, those of its neighbour. */
    var sheets: List<String>? = null

    fun beside(name: String): String = if (opfDir.isEmpty()) name else "$opfDir/$name"

    /* ── files ───────────────────────────────────────────────────────── */

    private val head = 8192

    fun typeOf(path: String, start: ByteArray): String {
        val type = KiteMediaType.of(path, start)
        // The bytes of an Opus file in an Ogg container do not always tell, and the name does.
        return if (type == "audio/ogg" && path.endsWith(".opus", ignoreCase = true)) "audio/ogg; codecs=opus"
        else if (type == "application/xml" || type == "text/html") KiteMediaType.ofName(path) ?: type
        else type
    }

    /** Lists the file at [path], which is in the archive, and answers its item. */
    fun list(path: String, fallback: String?): BookItem {
        val item = book.addItem(path, typeOf(path, book.zip.readPrefix(path, head) ?: ByteArray(0)))
        if (fallback != null) {
            val other = requireNotNull(book.itemAt(fallback)) { "The fallback $fallback is not in the book" }
            item.element["fallback"] = other.id
        }
        book.touched += path
        return item
    }

    /** Gives the file at [path] new [bytes] and, when they are of another type, a name that fits. Answers the name. */
    fun replace(path: String, bytes: ByteArray): String {
        val item = requireNotNull(book.itemAt(path)) { "The book has no file called $path" }
        book.requireUnlocked(path)
        val type = typeOf("", bytes).takeIf { it != KiteMediaType.UNKNOWN } ?: item.mediaType
        require(type == item.mediaType || type in CONTENT_TYPES || item.element["fallback"] != null || book.chapters().none { it.named.path == path }) { "$path is a chapter, which $type cannot be" }
        book.write(path, bytes)
        if (item.mediaType == "text/css" || book.isMarkup(item)) book.touched += path
        if (type == item.mediaType || KiteMediaType.extensionOf(type) == null || family(type) == family(item.mediaType)) return path
        item.element["media-type"] = type
        val extension = KiteMediaType.extensionOf(type)!!
        if (KiteMediaType.ofName(path) == type) return path
        val to = book.freshPath((if ('.' in EpubPaths.nameOf(path)) path.substringBeforeLast('.') else path) + ".$extension")
        book.rename(path, to)
        return to
    }

    /** What two names of one type have in common: a font has several. */
    private fun family(type: String): String = when {
        "font" in type || "opentype" in type -> "font:" + type.substringAfterLast('/').removePrefix("x-").removePrefix("font-").removePrefix("vnd.ms-").replace("opentype", "otf").replace("sfnt", "ttf").replace("truetype", "ttf")
        type.endsWith("javascript") || type.endsWith("ecmascript") -> "script"
        type.startsWith("audio/ogg") -> "audio/ogg"
        else -> type
    }

    /* ── chapters ────────────────────────────────────────────────────── */

    /** What the caller gave as a chapter, read as what it is. */
    private fun chapterText(content: String): Pair<String, Kind> {
        val text = content.removePrefix("\uFEFF")
        val root = ROOT.matchAt(text, rootAt(text))?.groupValues?.get(1)?.lowercase()
        return text to when (root) { "svg" -> Kind.SVG; "html" -> Kind.DOCUMENT; else -> Kind.FRAGMENT }
    }

    /** Where the first element of [text] starts, past the XML declaration, the comments and the document type. */
    private fun rootAt(text: String): Int {
        var i = 0
        while (i < text.length) {
            if (text[i].isWhitespace()) { i++; continue }
            val end = when {
                text.startsWith("<?", i) -> text.indexOf("?>", i + 2).let { if (it < 0) it else it + 2 }
                text.startsWith("<!--", i) -> text.indexOf("-->", i + 2).let { if (it < 0) it else it + 3 }
                text.startsWith("<!DOCTYPE", i, ignoreCase = true) -> {
                    val close = text.indexOf('>', i)
                    val subset = text.indexOf('[', i)
                    if (subset < 0 || subset > close) close.let { if (it < 0) it else it + 1 }
                    else subsetEnd(text, subset + 1).let { if (it < 0) it else text.indexOf('>', it).let { e -> if (e < 0) e else e + 1 } }
                }
                else -> return i
            }
            if (end < 0) return i
            i = end
        }
        return i
    }

    /** Where the `]` stands that ends the internal subset from [from] on, past its literals and comments, or -1. */
    private fun subsetEnd(text: String, from: Int): Int {
        var i = from
        while (i in 0 until text.length) {
            val c = text[i]
            if (c == ']') return i
            i = when {
                text.startsWith("<!--", i) -> text.indexOf("-->", i + 4).let { if (it < 0) return it else it + 3 }
                c == '"' || c == '\'' -> text.indexOf(c, i + 1).let { if (it < 0) return it else it + 1 }
                else -> i + 1
            }
        }
        return -1
    }

    enum class Kind { SVG, DOCUMENT, FRAGMENT }

    /**
     * Puts a chapter in front of chapter number [index], or after the last one, and answers its
     * path. The contents are not changed.
     */
    fun insertChapter(index: Int, title: String?, content: String, options: EpubChapterOptions, folder: String): String {
        val (text, kind) = chapterText(content)
        val chapters = book.chapters()
        val extension = if (kind == Kind.SVG) "svg" else "xhtml"
        val given = options.name
        val path = if (given != null) (if (folder.isEmpty()) given else "$folder/$given").also(book::requireFree)
        else book.freshPath((if (folder.isEmpty()) "" else "$folder/") + "chapter-${chapters.size + 1}.$extension")
        options.id?.let { id ->
            require(XmlEscape.isName(id) && ':' !in id) { "'$id' cannot be the id of a chapter" }
            require(book.opf.byId(id) == null) { "The package has an id $id already" }
        }
        val plain = options.pageSpread == null && options.layout == null && options.orientation == null && options.spread == null && options.flow == null
        require(book.epub3 || plain && options.narration.isEmpty()) { "This book is an EPUB 2 book, which has no fixed layouts, spreads or narration" }
        val bytes = document(text, kind, title, path, options, chapters.getOrNull(index - 1) ?: chapters.firstOrNull())
        book.zip.put(path, bytes)
        val before = chapters.getOrNull(index)
        val after = (if (before == null) chapters.lastOrNull() else chapters.getOrNull(index - 1))?.named
        val item = book.addItem(path, if (kind == Kind.SVG) KiteMediaType.SVG else KiteMediaType.XHTML, after = after, id = options.id)
        val ref = XmlElement(
            if (book.spine.prefix.isEmpty()) "itemref" else "${book.spine.prefix}:itemref", "idref" to item.id,
            "linear" to if (options.linear) null else "no", "properties" to spineProperties(options),
        )
        if (before != null) book.spine.insertBefore(ref, before.itemref, ownLine = true)
        else if (chapters.isNotEmpty()) book.spine.insertAfter(ref, chapters.last().itemref, ownLine = true)
        else book.spine.append(ref, ownLine = true)
        book.touched += path
        book.spineChanged = true
        if (options.narration.isNotEmpty()) narrate(path, options.narration)
        return path
    }

    /** Gives chapter [index] new content, and keeps its place, its name and its options. */
    fun replaceChapter(index: Int, content: String): String {
        val chapter = chapter(index)
        val path = chapter.shown.path
        book.requireUnlocked(path)
        val (text, kind) = chapterText(content)
        val old = book.document(path)
        val title = old?.root?.child("head")?.child("title")?.text?.trim()?.takeIf { it.isNotEmpty() }
        val wasIds = old?.elements()?.mapNotNull { it["id"] }?.toSet().orEmpty()
        val options = EpubChapterOptions().also { o ->
            if (kind == Kind.FRAGMENT) old?.root?.child("head")?.elements?.firstOrNull { it.localName == "meta" && it["name"] == "viewport" }?.get("content")?.let { v ->
                val n = NUMBER.findAll(v).map { it.value.toInt() }.toList()
                if (n.size >= 2 && n[0] > 0 && n[1] > 0) o.viewport(n[0], n[1])
            }
        }
        val bytes = document(text, kind, title, path, options, chapter)
        val now = XmlDocument.parse(bytes).elements().mapNotNull { it["id"] }.toSet()
        val gone = wasIds - now
        book.write(path, bytes)
        val type = if (kind == Kind.SVG) KiteMediaType.SVG else KiteMediaType.XHTML
        var to = path
        if (chapter.shown.mediaType != type) {
            chapter.shown.element["media-type"] = type
            to = book.freshPath(path.substringBeforeLast('.') + if (kind == Kind.SVG) ".svg" else ".xhtml")
            book.rename(path, to)
        }
        book.touched += to
        if (gone.isNotEmpty()) {
            fun lost(home: String, url: String) = '#' in url && book.resolve(home, url) == to && WhatwgUrl.percentDecode(url.substringAfter('#')).decodeToString() in gone
            for (item in book.items().filter { it.mediaType == EpubBook.SMIL }) Unlinker(book).overlay(item) { lost(item.path, it.url) }
            // A link to a place that is no more goes to the start of the chapter.
            book.rewriteLinks(EpubPaths.nameOf(to)) { home, url -> if (home != to && lost(home, url)) url.substringBefore('#') else null }
            contents.renumber()
        }
        return to
    }

    fun chapter(index: Int): BookChapter {
        val all = book.chapters()
        require(index in all.indices) { "The book has ${all.size} chapters, so there is none at $index" }
        return all[index]
    }

    private fun spineProperties(o: EpubChapterOptions): String? = listOfNotNull(
        when (o.pageSpread) { EpubPageSpread.LEFT -> "page-spread-left"; EpubPageSpread.RIGHT -> "page-spread-right"; EpubPageSpread.CENTER -> "rendition:page-spread-center"; null -> null },
        o.layout?.let { "rendition:layout-" + layoutName(it) },
        (o.flow ?: EpubFlow.SCROLLED_CONTINUOUS.takeIf { o.layout == EpubLayout.ROLL })?.let { "rendition:flow-" + flowName(it) },
        o.orientation?.let { "rendition:orientation-" + it.name.lowercase() },
        o.spread?.let { "rendition:spread-" + it.name.lowercase() },
    ).joinToString(" ").ifEmpty { null }

    /** The bytes of the document for [text], in the version of the book. */
    private fun document(text: String, kind: Kind, title: String?, path: String, options: EpubChapterOptions, neighbour: BookChapter?): ByteArray {
        val name = title?.trim()?.ifEmpty { null } ?: book.metadata.read().title ?: "Untitled"
        if (kind == Kind.SVG) {
            require(options.scripts.isEmpty()) { "The scripts of an SVG chapter go into its markup" }
            val doc = runCatching { XmlDocument.parse(text) }.getOrElse { throw IllegalArgumentException("The SVG of the chapter is not well formed: ${it.message}") }
            if (doc.root.namespace == null) doc.root["xmlns"] = XhtmlCleaner.SVG
            require(doc.root.namespace == XhtmlCleaner.SVG) { "The svg element of the chapter is not in the namespace of SVG" }
            if (doc.root["xmlns:xlink"] == null && "xlink:" in text) doc.root["xmlns:xlink"] = XhtmlCleaner.XLINK
            options.viewport?.let { (w, h) -> if (doc.root["viewBox"] == null) doc.root["viewBox"] = "0 0 $w $h" }
            return doc.toByteArray()
        }
        val language = options.language ?: book.metadata.read().languages.firstOrNull()
        val markup = if (kind == Kind.DOCUMENT) text else wrap(text, name, language, options, neighbour, path)
        val doc = XhtmlCleaner(converted = false).clean(markup, html = false, title = name, language = language)
        finish(doc, path, kind, options, language)
        return if (book.epub3) doc.toByteArray() else Xhtml11().convert(doc).encodeToByteArray()
    }

    private fun wrap(fragment: String, title: String, language: String?, options: EpubChapterOptions, neighbour: BookChapter?, path: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"").append(PackageSkeleton.XHTML).append("\" xmlns:epub=\"").append(PackageSkeleton.OPS).append('"')
        if (language != null) XmlEscape.attribute(language).let { append(" lang=\"$it\" xml:lang=\"$it\"") }
        append(">\n<head>\n<title>").append(XmlEscape.text(title)).append("</title>\n")
        for (sheet in sheets ?: sheetsOf(neighbour)) append("<link rel=\"stylesheet\" type=\"text/css\" href=\"").append(XmlEscape.attribute(EpubPaths.relative(path, sheet))).append("\"/>\n")
        append("</head>\n<body>\n")
        val type = options.type?.trim()?.takeIf { it.isNotEmpty() }
        if (type != null) append("<section epub:type=\"").append(XmlEscape.attribute(type)).append('"').append(ROLES[type]?.let { " role=\"$it\"" }.orEmpty()).append(">\n")
        append(fragment)
        if (type != null) append("\n</section>")
        append("\n</body>\n</html>\n")
    }

    private fun sheetsOf(chapter: BookChapter?): List<String> {
        val item = chapter?.shown?.takeIf { it.mediaType == KiteMediaType.XHTML } ?: return emptyList()
        val doc = runCatching { XmlDocument.parse(book.zip.read(item.path) ?: return emptyList()) }.getOrNull() ?: return emptyList()
        return doc.root.child("head")?.childrenNamed("link").orEmpty()
            .filter { "stylesheet" in it["rel"].orEmpty() }.mapNotNull { book.resolve(item.path, it["href"] ?: return@mapNotNull null) }.filter { it in book.zip }
    }

    /** Puts what the options ask for into the head and the body of [doc]. */
    private fun finish(doc: XmlDocument, path: String, kind: Kind, options: EpubChapterOptions, language: String?) {
        val head = doc.root.child("head")!!
        val body = doc.root.child("body")!!
        options.viewport?.let { (w, h) ->
            val meta = head.elements.firstOrNull { it.localName == "meta" && it["name"] == "viewport" } ?: XmlElement("meta", "name" to "viewport").also { head.append(it, ownLine = true) }
            meta["content"] = "width=$w, height=$h"
        }
        for (script in options.scripts) head.append(XmlElement("script", "src" to EpubPaths.relative(path, beside(script))), ownLine = true)
        if (kind == Kind.DOCUMENT) {
            if (options.language != null && language != null) { doc.root["lang"] = language; doc.root["xml:lang"] = language }
            val type = options.type?.trim()?.takeIf { it.isNotEmpty() }
            if (type != null && body["epub:type"] == null) {
                if (doc.root.namespaceOf("epub") != PackageSkeleton.OPS) doc.root["xmlns:epub"] = PackageSkeleton.OPS
                body["epub:type"] = type
            }
        }
        if (body.elements.isEmpty() && body.text.isBlank()) body.append(XmlElement("p"))
    }

    /** Plain [text] as a fragment: an empty line ends a paragraph, and the other line breaks stay. */
    fun paragraphs(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').joinToString("\n") { line -> if (line.all { it == ' ' || it == '\t' }) "" else line }.split("\n\n")
        .map { it.trim('\n') }.filter { it.isNotBlank() }
        .joinToString("\n") { p -> "<p>" + p.split('\n').joinToString("<br/>") { XmlEscape.text(it.trim()) } + "</p>" }

    /** Adds a link to the style sheet at [sheet] to the chapter at [path], after those it has. */
    fun linkSheet(path: String, sheet: String) = book.edit(path) { doc ->
        val head = doc.root.child("head")
        if (head == null || doc.root.localName != "html") false else {
            val href = EpubPaths.relative(path, sheet)
            if (head.childrenNamed("link").any { it["href"] == href }) false else {
                val name = if (head.prefix.isEmpty()) "link" else "${head.prefix}:link"
                head.append(XmlElement(name, "rel" to "stylesheet", "type" to "text/css", "href" to href), ownLine = true)
                true
            }
        }
    }

    fun rendition(layout: EpubLayout?, orientation: EpubOrientation?, spread: EpubSpread?, flow: EpubFlow?) {
        fun set(name: String, value: String) { if (book.metadata.bookMeta("rendition:$name") != value) book.metadata.setBookMeta("rendition:$name", value) }
        layout?.let { set("layout", layoutName(it)) }
        orientation?.let { set("orientation", orientationName(it)) }
        spread?.let { set("spread", spreadName(it)) }
        (flow ?: EpubFlow.SCROLLED_CONTINUOUS.takeIf { layout == EpubLayout.ROLL })?.let { set("flow", flowName(it)) }
        if (layout != null && layout != EpubLayout.REFLOWABLE) for (c in book.chapters()) book.touched += c.shown.path
    }

    /**
     * Refuses entries that go to a file that is no chapter, or to an id that it does not have, and
     * entries that go back in the book, since a table of contents and a page list have the order of
     * the text (EPUB 3.3, 7.4.2 and 7.4.3).
     */
    fun checkEntries(entries: List<EpubNavEntry>) {
        val chapters = HashMap<String, Int>()
        book.chapters().forEachIndexed { i, c -> chapters.getOrPut(c.shown.path) { i } }
        val ids = HashMap<String, Map<String, Int>>()
        var last = 0 to -1
        var before = ""
        fun check(e: EpubNavEntry) {
            require(e.label.isNotBlank()) { "An entry of the navigation needs a label" }
            require(e.href != null || e.children.isNotEmpty()) { "The entry ${e.label} has neither a target nor entries under it" }
            e.href?.let { href ->
                val path = href.substringBefore('#')
                require(path in chapters) { "The entry ${e.label} goes to $path, which is no chapter of the book" }
                val id = href.substringAfter('#', "")
                val at = if (id.isEmpty()) -1 else ids.getOrPut(path) { idsIn(path) }[id]
                require(at != null) { "The entry ${e.label} goes to #$id in $path, which has no element with that id" }
                val place = chapters.getValue(path) to at
                require(place.first > last.first || place.first == last.first && place.second >= last.second) {
                    "The entry ${e.label} goes to $href, which stands before the target of the entry $before. Entries have the order of the text"
                }
                last = place
                before = e.label
            }
            e.children.forEach(::check)
        }
        entries.forEach(::check)
    }

    /** The ids of the document at [path], each with its number in the order of the text. */
    private fun idsIn(path: String): Map<String, Int> {
        val out = HashMap<String, Int>()
        val doc = book.zip.read(path)?.let { runCatching { XmlDocument.parse(it) }.getOrNull() } ?: return out
        doc.elements().forEachIndexed { i, e -> e["id"]?.let { id -> out.getOrPut(id) { i } } }
        return out
    }

    /* ── narration ───────────────────────────────────────────────────── */

    /** Writes the media overlay of the chapter at [path] (EPUB 3.3, 9.2), in place of the one it has. */
    fun narrate(path: String, clips: List<EpubNarrationClip>) {
        require(book.epub3) { "This book is an EPUB 2 book, which has no narration" }
        val item = book.itemAt(path)!!
        val old = item.element["media-overlay"]?.trim()?.let(book::itemWithId)
        item.element["media-overlay"] = null
        if (old != null && book.items().none { it.element["media-overlay"]?.trim() == old.id }) book.dropFile(old.path)
        if (clips.isNotEmpty()) {
            val smil = book.freshPath(path.substringBeforeLast('.') + ".smil")
            fun clock(v: Double) = v.toPlainDecimal(3) + "s"
            val xml = XmlWriter(indent = "  ").declaration().element("smil", "xmlns" to "http://www.w3.org/ns/SMIL", "xmlns:epub" to PackageSkeleton.OPS, "version" to "3.0") {
                element("body") {
                    clips.forEachIndexed { i, clip ->
                        element("par", "id" to "par${i + 1}") {
                            empty("text", "src" to EpubPaths.relative(smil, path) + "#" + clip.fragment)
                            empty("audio", "src" to EpubPaths.relative(smil, beside(clip.audio)), "clipBegin" to clock(clip.begin), "clipEnd" to clock(clip.end))
                        }
                    }
                }
            }.toString() + "\n"
            book.zip.put(smil, xml.encodeToByteArray())
            val made = book.addItem(smil, EpubBook.SMIL)
            book.itemAt(path)!!.element["media-overlay"] = made.id
            book.metadata.setRefined(made.id, "media:duration", clock(clips.sumOf { it.end - it.begin }))
            if (book.metadata.bookMeta("media:active-class") == null) book.metadata.setBookMeta("media:active-class", "-epub-media-overlay-active")
            book.touched += smil
            styleNarration(path)
        }
        book.sumDurations()
    }

    /** Gives a chapter without any style one for the element that is read, or the narration would show nothing. */
    private fun styleNarration(path: String) {
        val head = runCatching { XmlDocument.parse(book.zip.read(path) ?: return) }.getOrNull()?.root?.child("head") ?: return
        if (head.childrenNamed("style").isNotEmpty() || head.childrenNamed("link").any { "stylesheet" in it["rel"].orEmpty() }) return
        val css = ".${book.metadata.bookMeta("media:active-class")} { background-color: #FFE97F; }\n".encodeToByteArray()
        val name = beside("narration.css")
        val sheet = if (book.zip.read(name)?.contentEquals(css) == true) name else book.freshPath(name).also { book.zip.put(it, css); book.addItem(it, "text/css") }
        linkSheet(path, sheet)
    }

    /* ── the cover ───────────────────────────────────────────────────── */

    fun setCover(image: ByteArray, alt: String) {
        val info = KiteImageInfo.of(image)
        val type = info?.mediaType ?: KiteMediaType.ofBytes(image)
        require(type != null && type in ContentCheck.IMAGES && type != KiteMediaType.SVG && info != null) { "A cover is a JPEG, PNG, GIF or WebP image, and these bytes are none" }
        require(book.epub3 || type != "image/webp") { "This book is an EPUB 2 book, which cannot show a WebP image" }
        val have = coverItem()
        if (have != null && have.mediaType == KiteMediaType.SVG && book.chapters().any { it.shown.path == have.path }) {
            // The cover is a chapter of its own, so the chapter stays and shows the new picture.
            val path = book.freshPath(have.path.substringBeforeLast('.') + ".${info.extension}")
            book.zip.put(path, image)
            markCover(book.addItem(path, type))
            replace(have.path, coverDrawing(EpubPaths.relative(have.path, path), info.width, info.height, alt).encodeToByteArray())
            return
        }
        if (have != null) {
            val path = replace(have.path, image)
            markCover(book.itemAt(path)!!)
            return
        }
        val path = book.freshPath(beside("cover.${info.extension}"))
        book.zip.put(path, image)
        markCover(book.addItem(path, type))
        val options = EpubChapterOptions().also { o ->
            o.name = EpubPaths.nameOf(book.freshPath(beside("cover.xhtml")))
            if (book.rendition().layout != EpubLayout.REFLOWABLE) o.viewport(info.width, info.height)
        }
        val saved = sheets
        sheets = emptyList()
        val page = insertChapter(0, "Cover", wrapCover(EpubPaths.relative(beside(options.name!!), path), alt), options, opfDir)
        sheets = saved
        if (contents.landmarks().isNotEmpty() || contents.navPath != null || !book.epub3) landmark("cover", "Cover", page)
    }

    private fun coverDrawing(href: String, width: Int, height: Int, alt: String): String =
        "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"0 0 $width $height\"><title>${XmlEscape.text(alt.ifBlank { "Cover" })}</title>" +
            "<image width=\"$width\" height=\"$height\" xlink:href=\"${XmlEscape.attribute(href)}\"/></svg>\n"

    private fun wrapCover(href: String, alt: String): String =
        "<html xmlns=\"${PackageSkeleton.XHTML}\" xmlns:epub=\"${PackageSkeleton.OPS}\"><head><title>Cover</title><style>body { margin: 0; text-align: center; } img { max-width: 100%; max-height: 100vh; }</style></head>" +
            "<body epub:type=\"cover\"><div><img src=\"${XmlEscape.attribute(href)}\" alt=\"${XmlEscape.attribute(alt)}\"/></div></body></html>"

    private fun markCover(item: BookItem) {
        if (book.epub3) for (i in book.items()) if ("cover-image" in i.properties && i.element !== item.element) i.properties = i.properties - "cover-image"
        if (book.epub3 && "cover-image" !in item.properties) item.properties = item.properties + "cover-image"
        if (book.metadata.bookMeta("cover") != item.id) book.metadata.setCoverId(item.id)
    }

    private fun coverItem(): BookItem? {
        book.items().firstOrNull { "cover-image" in it.properties && it.path in book.zip }?.let { return it }
        book.metadata.bookMeta("cover")?.let(book::itemWithId)?.takeIf { it.mediaType.startsWith("image/") && it.path in book.zip }?.let { return it }
        // Else the one picture on the page that the landmarks call the cover.
        val page = contents.landmarks().firstOrNull { it.first == "cover" }?.third?.substringBefore('#') ?: return null
        val images = LinkedHashSet<String>()
        val doc = runCatching { XmlDocument.parse(book.zip.read(page) ?: return null) }.getOrNull() ?: return null
        for (e in doc.elements()) if (e.localName == "img" || e.localName == "image") (e["src"] ?: e["xlink:href"] ?: e["href"])?.let { book.resolve(page, it) }?.let(images::add)
        return images.singleOrNull()?.let(book::itemAt)?.takeIf { it.mediaType.startsWith("image/") }
    }

    /** Sets the landmark of [type], or takes it out with a null [href]. */
    fun landmark(type: String, label: String?, href: String?) {
        val now = contents.landmarks().mapNotNull { (t, l, h) -> h?.let { Triple(t, l, it) } }
        val at = now.indexOfFirst { type in it.first.split(' ') }
        val made = href?.let { Triple(type, label?.takeIf { l -> l.isNotBlank() } ?: type, it) }
        val next = when {
            at >= 0 -> now.take(at) + listOfNotNull(made) + now.drop(at + 1)
            type == "cover" -> listOfNotNull(made) + now
            else -> now + listOfNotNull(made)
        }
        if (next != now) contents.setLandmarks(next)
    }

    /* ── taking chapters out and moving them ─────────────────────────── */

    fun removeChapters(indices: Set<Int>) {
        if (indices.isEmpty()) return
        val all = book.chapters()
        for (i in indices) require(i in all.indices) { "The book has ${all.size} chapters, so there is none at $i" }
        require(indices.size < all.size) { "A book needs a chapter, so the last one cannot go" }
        val left = all.filterIndexed { i, _ -> i !in indices }.flatMap { listOf(it.shown.path, it.named.path) }.toSet()
        val gone = LinkedHashSet<String>()
        val nav = contents.navPath
        for (i in indices) {
            all[i].itemref["id"]?.trim()?.let(book.metadata::forget)
            all[i].itemref.remove(ownLine = true)
            for (p in listOf(all[i].shown.path, all[i].named.path)) if (p !in left) gone += p
        }
        book.spineChanged = true
        if (book.chapters().none { it.itemref["linear"]?.trim() != "no" }) book.chapters().first().itemref["linear"] = null
        contents.prune { it.substringBefore('#') in gone }
        val names = gone.map(EpubPaths::nameOf)
        Unlinker(book).run(names, linksOnly = true) { home, use -> home !in gone && book.resolve(home, use.url).let { it != null && it in gone } }
        // A file that another one shows inside itself stays for that.
        val shown = book.links(names) { home, use -> home !in gone && use.element?.localName !in setOf("a", "area", "text", "seq", "body") }
        val files = gone.filter { it != nav && it !in shown }
        for (item in book.items().filter { it.mediaType == EpubBook.SMIL }) Unlinker(book).overlay(item) { use -> book.resolve(item.path, use.url).let { it != null && it in files } }
        for (path in files) book.dropFile(path)
        book.changed()
    }

    /** Puts the chapters in the order that [order] gives by their numbers now. */
    fun order(order: List<Int>) {
        val refs = book.chapters().map { it.itemref }
        require(order.size == refs.size && order.toSet() == refs.indices.toSet()) { "The order must name each of the ${refs.size} chapters once" }
        if (order == refs.indices.toList()) return
        val marks = refs.map { r -> XmlElement("mark").also { book.spine.insertBefore(it, r); r.remove() } }
        for (i in marks.indices) { book.spine.insertBefore(refs[order[i]], marks[i]); marks[i].remove() }
        book.spineChanged = true
        contents.reorder()
    }

    /**
     * Packs each TrueType and OpenType font that gets smaller than the ZIP makes it as WOFF2, and answers the new names.
     * The ones in [except] stay, and so do obfuscated ones, and the ones that another package of the file lists too.
     */
    fun packFonts(except: Collection<String> = emptyList()): List<String> {
        val out = ArrayList<String>()
        // A style that nobody can read can name a font, and would lose it.
        if (book.items().any { book.isLocked(it.path) && (it.mediaType == "text/css" || book.isMarkup(it)) }) return out
        for (path in book.items().map { it.path }.distinct()) {
            if (path in except || path !in book.zip || book.isShared(path) || book.isLocked(path) || book.obfuscation(path) != null) continue
            if (!Woff2Encoder.isSfnt(book.zip.readPrefix(path, 4) ?: continue)) continue
            val font = book.zip.read(path) ?: continue
            val packed = Woff2Encoder.encode(font) ?: continue
            if (packed.size >= minOf(font.size, Zlib.encode(font).size)) continue
            val name = EpubPaths.nameOf(path)
            val to = book.freshPath(path.dropLast(name.length) + name.substringBeforeLast('.') + ".woff2")
            book.nameWoff2(path)
            book.write(path, packed)
            book.rename(path, to)
            book.itemAt(to)!!.element["media-type"] = "font/woff2"
            book.manifestChanged()
            out += to
        }
        return out
    }

    /** Takes out every file that nothing in the book leads to, and answers their names. */
    fun removeUnused(): List<String> {
        val used = HashSet<String>()
        val queue = ArrayList<BookItem>()
        fun use(item: BookItem?) { if (item != null && used.add(item.id)) queue += item }
        val coverId = book.metadata.bookMeta("cover")
        for (item in book.items()) if ("nav" in item.properties || "cover-image" in item.properties || item.id == coverId || item.path == contents.ncxPath) use(item)
        for (c in book.chapters()) { use(c.named); use(c.shown) }
        for (ref in book.spine.childrenNamed("itemref")) use(ref["idref"]?.trim()?.let(book::itemWithId))
        for (e in book.opf.root.elements) if (e.localName != "manifest") for (x in e.descendants()) {
            if (x.localName == "link" || x.localName == "reference") x["href"]?.let { book.resolve(book.opfPath, it) }?.let { use(book.itemAt(it)) }
            x["handler"]?.trim()?.let { use(book.itemWithId(it)) }
        }
        val scripts = ArrayList<String>()
        fun drain() {
            while (queue.isNotEmpty()) {
                val item = queue.removeAt(queue.lastIndex)
                item.element["fallback"]?.trim()?.let { use(book.itemWithId(it)) }
                item.element["media-overlay"]?.trim()?.let { use(book.itemWithId(it)) }
                fun follow(url: String) { use(book.itemAt(book.resolve(item.path, url) ?: url.trim().substringBefore('#'))) }
                if (item.path !in book.zip || book.isLocked(item.path)) continue
                if (item.mediaType == "text/css") for (u in CssEdit.urls(book.text(item.path).orEmpty())) follow(u.url)
                else if (book.isMarkup(item)) {
                    val doc = runCatching { XmlDocument.parse(book.zip.read(item.path)!!) }.getOrNull() ?: continue
                    MarkupLinks.all(doc) { follow(it.url) }
                    for (e in doc.elements()) if (e.localName == "script") scripts += e.text
                } else if (item.mediaType.endsWith("script")) scripts += book.text(item.path).orEmpty()
            }
        }
        drain()
        // A script can load a file by a name that it puts together, so a file that one names stays.
        var more = scripts.isNotEmpty()
        while (more) {
            more = false
            for (item in book.items()) if (item.id !in used && scripts.any { EpubPaths.nameOf(item.path) in it }) { use(item); more = true }
            drain()
        }
        val gone = book.items().filter { it.id !in used }
        val kept = book.items().filter { it.id in used }.map { it.path }.toSet()
        for (item in gone) if (item.path in kept) { item.element.remove(ownLine = true); book.manifestChanged() } else book.dropFile(item.path)
        if (gone.any { it.mediaType == EpubBook.SMIL }) book.sumDurations()
        return gone.map { it.path }.filter { it !in kept && it !in book.zip }.distinct()
    }

    companion object {
        private val ROOT = Regex("<(?:[\\w.-]+:)?([\\w.-]+)")
        private val NUMBER = Regex("\\d+")

        /** The roles of DPUB-ARIA 1.1 that say on a section what the `epub:type` of that name does. */
        private val ROLES: Map<String, String> = listOf(
            "abstract", "acknowledgments", "afterword", "appendix", "bibliography", "chapter", "colophon", "conclusion", "credit", "credits",
            "dedication", "endnotes", "epigraph", "epilogue", "errata", "foreword", "glossary", "index", "introduction", "part", "preface", "prologue",
        ).associateWith { "doc-$it" }

        fun layoutName(layout: EpubLayout): String = if (layout == EpubLayout.REFLOWABLE) "reflowable" else "pre-paginated"
        fun flowName(flow: EpubFlow): String = flow.name.lowercase().replace('_', '-')
        fun orientationName(v: EpubOrientation): String = v.name.lowercase()
        fun spreadName(v: EpubSpread): String = v.name.lowercase()
    }
}
