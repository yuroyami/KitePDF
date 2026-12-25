package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.epub.EpubLayout

/** Puts the chapters of one book after those of another. */
internal class BookAppend(private val to: BookChanges, private val from: BookChanges) {

    fun run(title: String?) {
        val ours = to.book
        val theirs = from.book
        for (item in theirs.items()) if (item.path in theirs.zip) theirs.requireUnlocked(item.path)
        // Chapters of the other version are written again as a whole, so all of them must be readable before the first change.
        if (theirs.epub3 != ours.epub3) for (item in theirs.items()) if (isDocument(item) && item.path in theirs.zip) theirs.textForEdit(item.path)
        val nav = from.contents.navPath
        val chapters = theirs.chapters()
        val entries = from.contents.contents()
        val pages = from.contents.pages()
        // Their contents become entries of ours. Where it is no chapter, the file does not come along.
        val left = setOfNotNull(nav?.takeIf { n -> chapters.none { it.shown.path == n } }, from.contents.ncxPath)
        if (left.isNotEmpty()) Unlinker(theirs).run(left.map(EpubPaths::nameOf), linksOnly = true) { home, use -> home !in left && EpubPaths.resolve(home, use.url).let { it != null && it in left } }

        val items = theirs.items().distinctBy { it.path }.filter { it.path !in left }
        val local = items.filter { it.path in theirs.zip }
        val common = commonFolder(local.map { it.path })
        val folder = freshFolder()
        val path = HashMap<String, String>()
        for (item in local) path[item.path] = folder + "/" + item.path.removePrefix(common).trimStart('/')
        val ids = HashMap<String, String>()
        for (item in items) ids[item.id] = ours.freshId(item.id)

        val renamed = HashMap<String, Map<String, String>>()
        for (item in items) {
            val target = path[item.path]
            if (target == null) {
                if (EpubPaths.isOutside(item.path) && ours.itemAt(item.path) == null) ours.addRemote(item.path, item.mediaType)
                continue
            }
            var type = item.element["media-type"].orEmpty().trim()
            if (theirs.epub3 != ours.epub3 && isDocument(item)) {
                val (markup, changedIds) = convert(theirs, item)
                ours.zip.put(target, markup)
                if (changedIds.isNotEmpty()) renamed[target] = changedIds
                type = KiteMediaType.XHTML
            } else if (theirs.obfuscation(item.path) != null || item.path in theirs.touched) ours.zip.put(target, theirs.read(item.path)!!)
            else theirs.zip.let { zip -> ours.zip.put(target) { zip.read(item.path) ?: ByteArray(0) } }
            val made = ours.addItem(target, type, id = ids[item.id])
            made.properties = if (ours.epub3) item.properties.filter { it != "nav" && it != "cover-image" && ':' !in it } else emptyList()
            item.element["fallback"]?.trim()?.let { made.element["fallback"] = ids[it] }
            if (ours.epub3) item.element["media-overlay"]?.trim()?.let { made.element["media-overlay"] = ids[it] }
            if (theirs.obfuscation(item.path) != null) ours.obfuscate(target)
            if (ours.epub3) theirs.metadata.refined(item.id, "media:duration")?.let { ours.metadata.setRefined(made.id, "media:duration", it) }
            if (theirs.epub3 != ours.epub3) ours.stale += target
        }
        for ((file, changed) in renamed) ours.rewriteLinks(EpubPaths.nameOf(file)) { home, url ->
            if ('#' !in url || EpubPaths.resolve(home, url) != file) null else changed[url.substringAfter('#')]?.let { url.substringBefore('#') + "#" + it }
        }
        if (ours.epub3) {
            for (name in listOf("media:active-class", "media:playback-active-class")) if (ours.metadata.bookMeta(name) == null) theirs.metadata.bookMeta(name)?.let { ours.metadata.setBookMeta(name, it) }
            ours.sumDurations()
        } else for (item in ours.items()) if (item.mediaType == EpubBook.SMIL) ours.dropFile(item.path)

        val book = ours.rendition()
        for (c in chapters) {
            val shown = theirs.renditionOf(c)
            val properties = c.itemref["properties"].orEmpty().split(' ', '\n', '\t').filter { it.isNotEmpty() && (':' !in it || it.startsWith("rendition:")) }.toMutableList()
            fun over(name: String, theirs: String, ours: String) { if (theirs != ours && properties.none { it.startsWith("rendition:$name-") }) properties += "rendition:$name-$theirs" }
            over("layout", BookChanges.layoutName(shown.layout), BookChanges.layoutName(book.layout))
            if (shown.layout != EpubLayout.REFLOWABLE) {
                over("orientation", BookChanges.orientationName(shown.orientation), BookChanges.orientationName(book.orientation))
                over("spread", BookChanges.spreadName(shown.spread), BookChanges.spreadName(book.spread))
            }
            over("flow", BookChanges.flowName(shown.flow), BookChanges.flowName(book.flow))
            val ref = XmlElement(
                if (ours.spine.prefix.isEmpty()) "itemref" else "${ours.spine.prefix}:itemref", "idref" to ids[c.named.id],
                "linear" to c.itemref["linear"], "properties" to properties.joinToString(" ").takeIf { it.isNotEmpty() && ours.epub3 },
            )
            ours.spine.append(ref, ownLine = true)
        }
        ours.spineChanged = true

        fun moved(e: EpubNavEntry): EpubNavEntry? {
            val children = e.children.mapNotNull(::moved)
            val href = e.href?.let { h ->
                val file = path[h.substringBefore('#')] ?: return@let null
                val id = h.substringAfter('#', "")
                if (id.isEmpty()) file else file + "#" + (renamed[file]?.get(id) ?: id)
            }
            return if (href == null && children.isEmpty()) null else EpubNavEntry(e.label.ifBlank { "Untitled" }, href, children)
        }
        val name = title ?: theirs.metadata.read().title ?: "Untitled"
        to.contents.append(listOf(EpubNavEntry(name, path[chapters.first().shown.path], entries.mapNotNull(::moved))), pages.mapNotNull(::moved))
        ours.changed()
    }

    private fun isDocument(item: BookItem) = item.mediaType == KiteMediaType.XHTML || item.mediaType == "text/html"

    /** The document of [item] in the version of the other book, and the ids that had to change. */
    private fun convert(book: EpubBook, item: BookItem): Pair<ByteArray, Map<String, String>> {
        val cleaner = XhtmlCleaner(converted = false)
        val doc = cleaner.clean(book.textForEdit(item.path)!!, html = item.mediaType == "text/html", title = "Untitled", language = null)
        if (to.book.epub3) return doc.toByteArray() to cleaner.renamedIds
        val old = Xhtml11()
        val text = old.convert(doc)
        return text.encodeToByteArray() to (cleaner.renamedIds.mapValues { old.renamedIds[it.value] ?: it.value } + old.renamedIds)
    }

    private fun freshFolder(): String {
        var n = 2
        fun taken(f: String) = to.book.zip.names.any { it.startsWith("$f/", ignoreCase = true) }
        while (taken(to.beside("book$n"))) n++
        return to.beside("book$n")
    }

    private fun commonFolder(paths: List<String>): String {
        var common = paths.firstOrNull()?.let(EpubPaths::dirOf) ?: return ""
        for (p in paths) while (common.isNotEmpty() && !p.startsWith("$common/")) common = EpubPaths.dirOf(common)
        return common
    }
}
