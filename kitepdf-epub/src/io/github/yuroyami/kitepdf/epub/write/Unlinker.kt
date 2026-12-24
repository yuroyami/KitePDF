package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlText
import io.github.yuroyami.kitepdf.epub.SmilClock

/**
 * Takes out what the files of a book say about files that go, since EPUB allows no link to nothing
 * (EPUB 3.3, 3.5). A link becomes its text, a picture its alternative text, and a style sheet or a
 * script loses the element that names it.
 */
internal class Unlinker(private val book: EpubBook) {

    /**
     * Unlinks every URL that [gone] accepts, by the file that holds it and where it stands there. With
     * [names], only files that hold one of these file names are read. With [linksOnly], pictures,
     * frames and the like stay.
     */
    fun run(names: Collection<String>?, linksOnly: Boolean = false, gone: (home: String, use: LinkUse) -> Boolean) {
        for (item in book.items().distinctBy { it.path }) {
            if (item.path !in book.zip || book.isLocked(item.path)) continue
            val css = item.mediaType == "text/css"
            if (!css && !book.isMarkup(item) || item.mediaType == EpubBook.NCX) continue
            val bytes = book.zip.read(item.path) ?: continue
            if (!book.mayNameAny(bytes, names)) continue
            file(item, bytes, linksOnly) { gone(item.path, it) }
        }
    }

    fun file(item: BookItem, bytes: ByteArray, linksOnly: Boolean = false, gone: (LinkUse) -> Boolean) {
        val path = item.path
        if (item.mediaType == "text/css") {
            if (linksOnly) return
            val text = TextEncoding.decode(bytes)
            val now = CssEdit.without(text) { gone(LinkUse(null, null, it.url, it.isImport)) }
            if (now != text) { book.write(path, now.encodeToByteArray()); book.stale += path }
        } else if (item.mediaType == EpubBook.SMIL) overlay(item, gone)
        else book.edit(path) { doc -> markup(doc, linksOnly, gone).also { if (it) book.stale += path } }
    }

    fun markup(doc: XmlDocument, linksOnly: Boolean, gone: (LinkUse) -> Boolean): Boolean {
        var changed = false
        for (e in doc.elements().toList()) {
            if (e !== doc.root && e.parent == null) continue
            for ((name, value) in e.attributes) {
                val local = name.substringAfter(':')
                var hit = false
                MarkupLinks.ofAttribute(e, name, value) { if (gone(it)) hit = true }
                if (!hit) continue
                val tag = e.localName.lowercase()
                if (tag == "a" || tag == "area") {
                    for (a in e.attributes.keys) if (a in BookContents.LINK_ONLY || a.substringAfter(':') == "href") e[a] = null
                    changed = true
                    break
                }
                if (linksOnly) continue
                changed = true
                if (name == "style" || value.contains("url(", ignoreCase = true) && local !in MarkupLinks.SINGLE) {
                    e[name] = CssEdit.without(value) { gone(LinkUse(e, name, it.url, it.isImport)) }.ifBlank { null }
                    continue
                }
                if (!lose(e, tag, local, name)) break
            }
            if (!linksOnly && e.localName == "style" && e.parent != null) {
                val css = e.text
                val now = CssEdit.without(css) { gone(LinkUse(e, null, it.url, it.isImport)) }
                if (now != css) { e.text = now; changed = true }
            }
        }
        return changed
    }

    /** Takes out the attribute [name] of [e], or all of [e] when it is nothing without it. Answers whether [e] stays. */
    private fun lose(e: XmlElement, tag: String, local: String, name: String): Boolean {
        when {
            tag == "img" && local == "src" || tag == "image" -> {
                val picture = e.parent?.takeIf { it.localName == "picture" } ?: e
                val alt = if (tag == "img") e["alt"]?.trim().orEmpty() else ""
                val home = picture.parent ?: return false
                if (alt.isNotEmpty()) home.insertBefore(XmlElement(if (e.prefix.isEmpty()) "span" else "${e.prefix}:span").also { it.append(XmlText(alt)) }, picture)
                picture.remove()
                return false
            }
            tag == "source" || tag == "track" || tag == "audio" && local == "src" || tag == "video" && local == "src" -> {
                val media = if (tag == "source" || tag == "track") e.parent else e
                if (media === e) e[name] = null else e.remove()
                if (media != null && (media.localName == "audio" || media.localName == "video") && media["src"] == null && media.childrenNamed("source").isEmpty()) media.remove()
                return media === e && e.parent != null
            }
            tag == "object" -> {
                for (n in e.children.toList()) { n.remove(); if (n !is XmlElement || n.localName != "param") e.parent?.insertBefore(n, e) }
                e.remove()
                return false
            }
            tag == "link" || tag == "script" || tag == "iframe" || tag == "embed" || tag == "use" || tag == "feimage" -> { e.remove(ownLine = tag == "link" || tag == "script"); return false }
            else -> { e[name] = null; return true }
        }
    }

    /** Takes the parts of the overlay [item] out whose text or sound goes, and the overlay with its last part. */
    fun overlay(item: BookItem, gone: (LinkUse) -> Boolean) {
        var empty = false
        var changed = false
        var seconds: Double? = null
        book.edit(item.path) { doc ->
            for (e in doc.elements().toList()) {
                val src = e["src"]
                when {
                    e.localName == "text" && src != null && gone(LinkUse(e, "src", src)) -> { e.parent?.remove(ownLine = true); changed = true }
                    e.localName == "audio" && src != null && gone(LinkUse(e, "src", src)) -> { e.remove(ownLine = true); changed = true }
                    else -> for (name in e.attributes.keys) if (name.endsWith(":textref") && gone(LinkUse(e, name, e[name]!!))) {
                        if (e.localName == "seq") e.remove(ownLine = true) else e[name] = null
                        changed = true
                    }
                }
            }
            if (changed) {
                var again = true
                while (again) {
                    again = false
                    for (s in doc.elements().filter { it.localName == "seq" && it.elements.isEmpty() }.toList()) { s.remove(ownLine = true); again = true }
                }
                empty = doc.elements().none { it.localName == "par" }
                seconds = secondsOf(doc)
            }
            changed
        }
        if (!changed) return
        if (empty) book.dropFile(item.path)
        else if (book.metadata.refined(item.id, "media:duration") != null) seconds?.let { book.metadata.setRefined(item.id, "media:duration", it.toPlainDecimal(3) + "s") }
        book.sumDurations()
    }

    /** How long the clips of an overlay play together, or null when one runs to the end of its file. */
    private fun secondsOf(doc: XmlDocument): Double? {
        var sum = 0.0
        for (a in doc.elements()) if (a.localName == "audio") {
            val end = a["clipEnd"]?.let(SmilClock::seconds) ?: return null
            sum += end - (a["clipBegin"]?.let(SmilClock::seconds) ?: 0.0)
        }
        return sum
    }
}
