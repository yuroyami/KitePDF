package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.Sha1
import io.github.yuroyami.kitepdf.core.contentUuid
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.toImageFile
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.epub.EpubIdentifier
import io.github.yuroyami.kitepdf.epub.convert.BookPackager
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl

/**
 * Makes a valid EPUB 3 of the package that [BookPackager] puts together for the reader, which
 * holds the markup of a Kindle, FB2, HTML or text book as it came.
 */
internal class ConvertedBook(private val changes: BookChanges) {

    private val book = changes.book

    fun finish() {
        val wanted = changes.contents.contents()
        metadata()
        val language = book.metadata.read().languages.firstOrNull()
        val title = book.metadata.read().title.orEmpty()

        // The names that the book cannot keep: `.html` for XHTML, and what no file system holds.
        val names = HashMap<String, String>()
        val taken = book.items().map { EpubPaths.fold(it.path) }.toHashSet()
        val chapters = book.chapters().map { it.shown }.distinctBy { it.path }
        val nav = changes.contents.navPath
        for (item in book.items()) {
            if (item.path == nav || item.path !in book.zip) continue
            val chapter = chapters.any { it.path == item.path }
            val safe = item.path.split('/').joinToString("/") { EpubPaths.safeName(it) }
            val to = if (chapter && !safe.endsWith(".xhtml")) safe.substringBeforeLast('.') + ".xhtml" else safe
            if (to == item.path) continue
            var free = to
            var n = 2
            while (!taken.add(EpubPaths.fold(free))) free = to.substringBeforeLast('.') + "-${n++}." + to.substringAfterLast('.')
            names[item.path] = free
        }

        // The markup of each chapter, and the ids that it ends up with.
        val ids = HashMap<String, Set<String>>()
        val renamed = HashMap<String, Map<String, String>>()
        for (item in chapters) {
            val cleaner = XhtmlCleaner(converted = true)
            val text = (book.zip.read(item.path) ?: ByteArray(0)).let { TextEncoding.decodeForEdit(it) ?: TextEncoding.decode(it) }
            val doc = cleaner.clean(text, html = item.mediaType != KiteMediaType.XHTML, title = title, language = language)
            book.zip.put(item.path, doc.toByteArray())
            item.element["media-type"] = KiteMediaType.XHTML
            ids[item.path] = cleaner.ids.toSet()
            renamed[item.path] = cleaner.renamedIds
            book.stale += item.path
        }
        for (item in book.items()) if (item.mediaType == "text/css") {
            val css = book.text(item.path).orEmpty()
            val clean = CssEdit.clean(css)
            if (clean != css) book.zip.put(item.path, clean.encodeToByteArray())
        }
        images(names)

        val spine = chapters.map { it.path }.toSet()
        fun idFor(target: String, written: String): String? {
            val id = WhatwgUrl.percentDecode(written).decodeToString()
            val own = ids[target].orEmpty()
            return if (id in own) id else renamed[target]?.get(id)?.takeIf { it in own }
        }
        Unlinker(book).run(null) { home, use ->
            if (home == nav) return@run false
            val url = use.url.trim()
            val link = use.element?.localName == "a" || use.element?.localName == "area"
            if (url.isEmpty()) return@run true
            if (KiteDataUrl.isDataUrl(url)) return@run link
            if (EpubPaths.isOutside(url)) return@run !link
            val target = book.resolve(home, url) ?: return@run true
            if (url.startsWith("#")) return@run link && idFor(home, url.drop(1)) == null
            target !in book.zip || book.itemAt(target) == null || link && target !in spine
        }
        book.rewriteLinks { home, url ->
            val target = book.resolve(home, url) ?: return@rewriteLinks null
            val written = url.substringAfter('#', "")
            val id = if (written.isEmpty() || target !in spine) written else idFor(target, written).orEmpty()
            val to = names[target] ?: target
            if (to == target && id == written) return@rewriteLinks null
            if (url.startsWith("#")) return@rewriteLinks if (id.isEmpty()) null else "#$id"
            EpubPaths.relative(names[home] ?: home, to) + if (id.isEmpty()) "" else "#$id"
        }
        for ((from, to) in names) { book.zip.rename(from, to); if (book.stale.remove(from)) book.stale += to }
        book.manifestChanged()

        fun entry(e: EpubNavEntry): EpubNavEntry? {
            val children = e.children.mapNotNull(::entry)
            val target = e.href?.substringBefore('#')?.takeIf { it in spine }
            val to = target?.let { t ->
                val id = e.href.substringAfter('#', "").let { if (it.isEmpty()) null else idFor(t, it) }
                (names[t] ?: t) + id?.let { "#$it" }.orEmpty()
            }
            if (to == null && children.isEmpty()) return null
            val label = e.label.takeIf { it.isNotBlank() && it != target?.let(EpubPaths::nameOf) }
            return EpubNavEntry(label ?: target?.let { heading(names[it] ?: it) } ?: "Untitled", to, children)
        }
        val contents = wanted.mapNotNull(::entry).ifEmpty { listOf(EpubNavEntry(title, names[spine.first()] ?: spine.first())) }
        nav?.let(book::dropFile)
        changes.contents.addNav(title)
        changes.contents.addNcx()
        changes.contents.setContents(contents)
        changes.contents.reorder()
        changes.landmark("bodymatter", "Start", book.chapters().first().shown.path)
        book.items().firstOrNull { "cover-image" in it.properties }?.let { cover ->
            if (cover.mediaType in ContentCheck.IMAGES) book.metadata.setCoverId(cover.id) else cover.properties = cover.properties - "cover-image"
        }

        identify()
        book.changed()
    }

    /** What a chapter calls itself, for an entry of the contents that has a file name for a label. */
    private fun heading(path: String): String? {
        val body = runCatching { XmlDocument.parse(book.zip.read(path) ?: return null) }.getOrNull()?.root?.child("body") ?: return null
        val head = body.descendants().firstOrNull { it.localName in HtmlTables.HEADINGS && it.text.isNotBlank() }
        if (head != null) return head.text.trim()
        val chapters = book.chapters()
        return if (chapters.size == 1) book.metadata.read().title else "Chapter ${chapters.indexOfFirst { it.shown.path == path } + 1}"
    }

    /** Fields that the source had wrong, and that EPUB does not take: a language that is none, a date in words, a UUID that is none. */
    private fun metadata() {
        val was = book.metadata.read()
        val now = book.metadata.read()
        now.languages = was.languages.map { it.trim().replace('_', '-') }.filter { PackageMetadata.isLanguageTag(it) }.distinct().ifEmpty { listOf("und") }
        if (was.title.isNullOrBlank()) now.title = "Untitled"
        now.published = was.published?.trim()?.let { d -> if (PackageMetadata.isDate(d)) d else DATE.find(d)?.value }
        now.creators = was.creators.filter { it.name.isNotBlank() }
        now.contributors = was.contributors.filter { it.name.isNotBlank() }
        now.identifiers = was.identifiers.map { EpubIdentifier(PackageMetadata.repairedIdentifier(it.value), it.scheme) }.filter { it.value.isNotBlank() }
        book.metadata.apply(was, now)
    }

    /** Images that EPUB does not take, such as the BMP of an old Kindle book, become PNG. */
    private fun images(names: MutableMap<String, String>) {
        for (item in book.items()) {
            if (item.path !in book.zip || item.element["href"] == null) continue
            val bytes = if (item.mediaType.startsWith("image/") || item.mediaType == KiteMediaType.UNKNOWN) book.zip.read(item.path) ?: continue else continue
            val type = changes.typeOf(item.path, bytes)
            if (type == KiteMediaType.SVG) { if (item.mediaType != type) item.element["media-type"] = type; svg(item, bytes); continue }
            var file = item.path
            var now = type
            if (type.startsWith("image/") && type !in ContentCheck.IMAGES) {
                val png = runCatching { KiteImageData.fromEncodedImage(bytes)?.toImageFile() }.getOrNull()
                if (png == null) { kiteWarn { "epub: the image ${item.path} cannot be read and is left out" }; names.remove(file); book.dropFile(file); continue }
                book.zip.put(file, png.bytes)
                now = png.mediaType
            }
            if (now != item.mediaType) item.element["media-type"] = now
            // A name that says another type than the file has is a mistake for a validator.
            val extension = KiteMediaType.extensionOf(now) ?: continue
            if (now.startsWith("image/") && KiteMediaType.ofName(names[file] ?: file) != now) {
                val base = (names[file] ?: file).let { if ('.' in EpubPaths.nameOf(it)) it.substringBeforeLast('.') else it }
                var free = "$base.$extension"
                var n = 2
                while (free in book.zip || free in names.values) free = "$base-${n++}.$extension"
                names[file] = free
            }
        }
    }

    /** An SVG image that is not XML is no image for a reading system. */
    private fun svg(item: BookItem, bytes: ByteArray) {
        val good = runCatching { XmlDocument.parse(bytes).root.namespace == XhtmlCleaner.SVG }.getOrDefault(false) &&
            KiteXml.wellFormednessErrors(TextEncoding.decode(bytes), 1).isEmpty()
        if (!good) { kiteWarn { "epub: the drawing ${item.path} is not well formed and is left out" }; book.dropFile(item.path) }
    }

    /** An identifier from the content, so the same book gives the same one each time. */
    private fun identify() {
        val was = book.metadata.read()
        val now = book.metadata.read().also { it.identifier = contentId(book) }
        book.keepingFonts { book.metadata.apply(was, now) }
        changes.contents.setIdentifier(now.identifier!!)
    }

    companion object {
        private val DATE = Regex("""\d{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12]\d|3[01]))?)?""")

        fun isOne(book: EpubBook): Boolean = book.metadata.uniqueId == BookPackager.CONVERTED_ID

        /** A UUID from what [book] holds, for a book that nobody gave an identifier. Of a very large file, its start counts. */
        fun contentId(book: EpubBook): String {
            val parts = ArrayList<ByteArray>()
            parts += book.opf.toByteArray()
            for (name in book.zip.names) if (name != book.opfPath) {
                parts += name.encodeToByteArray()
                parts += Sha1.hash(book.zip.readPrefix(name, 1 shl 20) ?: ByteArray(0))
            }
            return "urn:uuid:" + contentUuid(*parts.toTypedArray())
        }
    }
}
