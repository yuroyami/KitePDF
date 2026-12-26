package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubRendition
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl

/**
 * Looks at the files that changed, right before a save: writes the manifest properties that their
 * content asks for (EPUB 3.3, D.1.2), and refuses a book that names what it does not hold or what
 * EPUB does not allow there. The message says which file and what to do.
 */
internal class ContentCheck(private val book: EpubBook) {

    private val spine = HashSet<String>()
    private val idsOf = HashMap<String, Set<String>>()

    fun run() {
        if (book.touched.isEmpty() && book.stale.isEmpty() && !book.spineChanged) return
        for (c in book.chapters()) { spine += c.shown.path; spine += c.named.path }
        for (path in (book.touched + book.stale).toList()) {
            val item = book.itemAt(path) ?: continue
            check(item, strict = path in book.touched)
        }
        reachable()
        book.touched.clear()
        book.stale.clear()
        book.spineChanged = false
    }

    private fun check(item: BookItem, strict: Boolean) {
        val path = item.path
        val found = LinkedHashSet<String>()
        if (item.mediaType == "text/css") {
            val css = book.text(path) ?: return
            for (u in CssEdit.urls(css)) use(path, null, u.url, if (u.isImport) Use.STYLE else Use.CSS, found, strict)
        } else if (book.isMarkup(item) && item.mediaType != EpubBook.NCX) {
            val doc = document(path) ?: return
            val svg = item.mediaType == KiteMediaType.SVG
            for (e in doc.elements()) {
                content(e, svg, found)
                MarkupLinks.of(e) { use(path, e, it.url, kindOf(e, it), found, strict) }
            }
            if (strict && path in spine) fixedLayout(path, doc, svg)
        } else return
        if (book.epub3) item.properties = item.properties.filter { it !in COMPUTED } + COMPUTED.filter { it in found }
    }

    private fun document(path: String): XmlDocument? = book.document(path)

    /** What one element makes of the document that holds it. */
    private fun content(e: XmlElement, svg: Boolean, found: MutableSet<String>) {
        when (e.localName) {
            "script" -> {
                val type = e["type"]?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                if (type.isEmpty() || type == "module" || type in SCRIPT_TYPES) found += "scripted"
            }
            "form" -> found += "scripted"
            "svg" -> if (!svg) found += "svg"
            "math" -> if (!svg) found += "mathml"
            "switch" -> if (e.namespace == PackageSkeleton.OPS) found += "switch"
        }
        if (e.attributes.keys.any { it.length > 2 && it.startsWith("on", ignoreCase = true) && ':' !in it }) found += "scripted"
    }

    private enum class Use { LINK, OTHER, STYLE, CSS, IMAGE, AUDIO, VIDEO, SCRIPT, FRAME, OBJECT, PART }

    private fun kindOf(e: XmlElement, use: LinkUse): Use {
        val attribute = use.attribute?.substringAfter(':')
        if (use.isImport) return Use.STYLE
        if (attribute == null || attribute == "style" || attribute !in MarkupLinks.SINGLE && attribute != "srcset") return Use.CSS
        return when (e.localName.lowercase()) {
            "a", "area" -> if (attribute == "href") Use.LINK else Use.OTHER
            "link" -> if ("stylesheet" in e["rel"].orEmpty().lowercase()) Use.STYLE else Use.OTHER
            "img", "image", "feimage", "input" -> if (attribute == "longdesc") Use.OTHER else Use.IMAGE
            "audio" -> Use.AUDIO
            "video" -> if (attribute == "poster") Use.IMAGE else Use.VIDEO
            "source" -> when (e.parent?.localName) { "video" -> Use.VIDEO; "picture" -> Use.IMAGE; else -> Use.AUDIO }
            "script" -> if (attribute == "src") Use.SCRIPT else Use.OTHER
            "iframe" -> Use.FRAME
            "object" -> if (attribute == "data") Use.OBJECT else Use.OTHER
            "embed" -> Use.VIDEO
            "text", "seq", "body" -> Use.PART
            else -> Use.OTHER
        }
    }

    private fun use(home: String, e: XmlElement?, written: String, use: Use, found: MutableSet<String>, strict: Boolean) {
        val url = written.trim()
        if (url.isEmpty()) return
        if (KiteDataUrl.isDataUrl(url)) {
            if (strict) require(use != Use.LINK && use != Use.FRAME) { "$home links to a data: URL, which EPUB does not allow" }
            return
        }
        if (EpubPaths.isOutside(url)) return outside(home, url, use, found, strict)
        if (!strict) return
        val target = EpubPaths.resolve(home, url) ?: return
        val fragment = url.substringAfter('#', "")
        require(target in book.zip) { "$home names $target, which the book does not have. Add it as a resource, or take the link out" }
        val item = book.itemAt(target)
        require(item != null) { "$home names $target, which the manifest does not list" }
        val document = item.mediaType == KiteMediaType.XHTML || item.mediaType == KiteMediaType.SVG
        if (use == Use.LINK && target != home) require(document && target in spine) { "$home links to $target, which is no chapter. A link can go to a chapter only" }
        if (fragment.isNotEmpty() && item.mediaType == KiteMediaType.XHTML && (use == Use.LINK || use == Use.PART) && ':' !in fragment && '(' !in fragment && '=' !in fragment) {
            val id = WhatwgUrl.percentDecode(fragment).decodeToString()
            require(id in ids(target) || fragment in ids(target)) { "$home links to #$id in $target, which has no element with that id" }
        }
        foreign(home, e, item, use)
    }

    private fun outside(home: String, url: String, use: Use, found: MutableSet<String>, strict: Boolean) {
        val path = url.substringBefore('#')
        val type = KiteMediaType.ofName(path.substringBefore('?'))
        val font = use == Use.CSS && type?.startsWith("font/") == true
        when (use) {
            Use.LINK, Use.OTHER, Use.PART -> return
            Use.AUDIO, Use.VIDEO, Use.CSS -> if (font || use != Use.CSS) {
                found += "remote-resources"
                if (strict && book.itemAt(path) == null) book.addRemote(path, type ?: if (use == Use.AUDIO) "audio/mpeg" else "video/mp4")
                return
            }
            else -> {}
        }
        if (book.itemAt(path) != null) { found += "remote-resources"; return }
        if (strict) throw IllegalArgumentException("$home shows $url, which is outside the book. EPUB allows that for sound, video and fonts only. Add the file as a resource")
    }

    private fun ids(path: String): Set<String> = idsOf.getOrPut(path) { document(path)?.elements()?.mapNotNull { it["id"] }?.toSet().orEmpty() }

    /** EPUB 3.3, 3.4: a type that not every reading system shows needs a fallback of one that they do, but for some uses. */
    private fun foreign(home: String, e: XmlElement?, item: BookItem, use: Use) {
        val allowed = when (use) {
            Use.IMAGE -> isImage(item.mediaType)
            Use.AUDIO -> isAudio(item.mediaType) || e?.localName == "source" && e.parent!!.childrenNamed("source").any { s -> s["src"]?.let { EpubPaths.resolve(home, it) }?.let(book::itemAt)?.let { isAudio(it.mediaType) } == true }
            Use.FRAME -> item.mediaType == KiteMediaType.XHTML || item.mediaType == KiteMediaType.SVG
            Use.OBJECT -> isCore(item.mediaType) || e != null && e.elements.any { it.localName != "param" }
            Use.STYLE -> item.mediaType == "text/css"
            Use.SCRIPT -> item.mediaType in SCRIPT_TYPES || e?.get("type")?.let { it.lowercase() !in SCRIPT_TYPES && it != "module" } == true
            Use.CSS -> isImage(item.mediaType) || !item.mediaType.startsWith("image/")
            else -> true
        }
        require(allowed || book.fallbacksOf(item).any { isCore(it.mediaType) }) {
            "$home uses ${item.path} of the type ${item.mediaType}, which not every reading system shows. Give the resource a fallback, or another format"
        }
    }

    private fun isImage(type: String) = type in IMAGES
    private fun isAudio(type: String) = type in AUDIO || type.replace(" ", "") == "audio/ogg;codecs=opus"
    private fun isCore(type: String) = isImage(type) || isAudio(type) || type in OTHER_CORE || type in SCRIPT_TYPES

    /** A page of a fixed layout names its size (EPUB 3.3, 8.2.2.6). */
    private fun fixedLayout(path: String, doc: XmlDocument, svg: Boolean) {
        val chapter = book.chapters().firstOrNull { it.shown.path == path } ?: return
        if (book.renditionOf(chapter).layout == EpubLayout.REFLOWABLE) return
        if (svg) {
            require(doc.root["viewBox"] != null) { "$path is a page of a fixed layout, so its svg element needs a viewBox" }
            return
        }
        val size = doc.root.child("head")?.elements?.firstOrNull { it.localName == "meta" && it["name"]?.trim()?.lowercase() == "viewport" }?.get("content").orEmpty()
        val parts = size.split(',', ';').associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim() }
        require(listOf("width", "height").all { (parts[it]?.removeSuffix("px")?.toDoubleOrNull() ?: 0.0) > 0 }) {
            "$path is a page of a fixed layout, so it needs a size: set viewport(width, height) for the chapter"
        }
    }

    /** What is outside the reading order must have a link to it (EPUB 3.3, 5.7.2). */
    private fun reachable() {
        if (!book.epub3) return
        val hidden = book.chapters().filter { it.itemref["linear"]?.trim() == "no" }
        if (hidden.isEmpty()) return
        val linked = HashSet<String>()
        for (item in book.items().distinctBy { it.path }) if (item.mediaType == KiteMediaType.XHTML || item.mediaType == KiteMediaType.SVG) {
            val bytes = book.zip.read(item.path) ?: continue
            if (!book.mayNameAny(bytes, hidden.map { EpubPaths.nameOf(it.shown.path) })) continue
            document(item.path)?.let { doc -> for (e in doc.elements()) if (e.localName == "a" || e.localName == "area") (e["href"] ?: e["xlink:href"])?.let { EpubPaths.resolve(item.path, it) }?.let { if (it != item.path) linked += it } }
        }
        for (c in hidden) if (c.shown.path !in linked && c.named.path !in linked) {
            require(c.shown.path !in book.touched) { "${c.shown.path} is outside the reading order, and no chapter and no entry of the contents links to it" }
            // The chapter that led there is gone. In the reading order, readers still find it.
            c.itemref["linear"] = null
        }
    }

    companion object {
        /** The properties that the content decides, in the order that [check] writes them. */
        val COMPUTED = listOf("scripted", "svg", "mathml", "remote-resources", "switch")
        private val SCRIPT_TYPES = setOf("text/javascript", "application/javascript", "application/ecmascript", "text/ecmascript", "application/x-javascript")
        val IMAGES = setOf("image/png", "image/jpeg", "image/gif", "image/svg+xml", "image/webp")
        private val AUDIO = setOf("audio/mpeg", "audio/mp4")
        private val OTHER_CORE = setOf(KiteMediaType.XHTML, "text/css", EpubBook.SMIL, EpubBook.NCX, "application/pls+xml")
    }
}
