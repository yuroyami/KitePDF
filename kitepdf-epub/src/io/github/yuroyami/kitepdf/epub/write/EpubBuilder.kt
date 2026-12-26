package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.epub.EpubFlow
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubOrientation
import io.github.yuroyami.kitepdf.epub.EpubSpread
import io.github.yuroyami.kitepdf.epub.convert.BookPackager

/**
 * Makes an EPUB 3 book (#1375).
 *
 * ```kotlin
 * val book = EpubBuilder()
 *     .metadata {
 *         title = "The Kite"; language = "en"
 *         creators += EpubContributor("Ada Writer", role = "aut", sortName = "Writer, Ada")
 *     }
 *     .stylesheet("book.css", "p { text-indent: 1em }")
 *     .cover(jpeg)
 *     .chapter("One", "<p>It was windy.</p>")
 *     .chapter("Two", xhtmlDocument)
 *     .resource("images/map.png", png)
 *     .build()
 * ```
 *
 * All files stand in one folder, and a name here, such as `images/map.png`, counts from there. So
 * does a link in a chapter that has no folder in its own name. The contents, the landmarks, the
 * `toc.ncx` for old readers, the media types and the properties of the manifest come from what
 * the book holds.
 *
 * The same input gives the same bytes when [EpubMetadataEditor.modified] is set. Without it, the
 * time of the build goes into the book, which EPUB 3 requires.
 */
public class EpubBuilder {

    private val said = EpubMetadataEditor()
    private val steps = ArrayList<Build.() -> Unit>()
    private var cover: Pair<ByteArray, String>? = null
    private var contents: List<EpubNavEntry>? = null
    private var pages: List<EpubNavEntry> = emptyList()
    private val landmarks = ArrayList<Triple<String, String, String>>()
    private var rendition: Build.() -> Unit = {}
    private var rightToLeft: Boolean? = null
    private var vertical: Boolean = false
    private var packsFonts: Boolean = false
    private var overlay: Triple<String?, String?, String?> = Triple(null, null, null)

    /** The state of one [build]. */
    private class Build(val changes: BookChanges) {
        val book get() = changes.book
        val entries = ArrayList<EpubNavEntry>()
        val fonts = ArrayList<String>()
        var sheets: List<String> = emptyList()
        var contentsPage: String? = null
        fun path(name: String): String = changes.beside(name)
    }

    private fun step(action: Build.() -> Unit): EpubBuilder = apply { steps += action }

    /** Sets fields of the metadata. A book needs a title and a language. Further calls go on with what is there. */
    public fun metadata(block: EpubMetadataEditor.() -> Unit): EpubBuilder = apply { said.block() }

    /** Adds a style sheet. The chapters that come after it as fragments get a link to it. */
    public fun stylesheet(name: String, css: String): EpubBuilder = step {
        add(name, null) { book.zip.put(it, css.encodeToByteArray()) }
        book.itemAt(path(name))!!.element["media-type"] = "text/css"
        sheets = sheets + path(name)
    }

    /**
     * Adds a font file, for an `@font-face` in a style sheet. With [obfuscate], its start is
     * scrambled with a key from the identifier of the book, as some font licences ask. This keeps
     * nobody from the font who wants it.
     */
    public fun font(name: String, bytes: ByteArray, obfuscate: Boolean = false): EpubBuilder = step {
        add(name, null) { book.zip.put(it, bytes) }
        require(book.itemAt(path(name))!!.mediaType.let { "font" in it || "opentype" in it }) { "$name is no font file" }
        if (obfuscate) fonts += path(name)
    }

    /**
     * Packs the TrueType and OpenType fonts of the book as WOFF2, see [EpubEditor.packFonts]. The style sheets
     * go on naming the fonts as they were added.
     */
    public fun packFonts(): EpubBuilder = apply { packsFonts = true }

    /** Sets the cover image, a JPEG, PNG, GIF or WebP file, and gives the book a page that shows it. */
    public fun cover(image: ByteArray, alt: String = "Cover"): EpubBuilder = apply { cover = image to alt }

    /**
     * Adds a chapter. [content] is the inside of a `body`, a whole XHTML document or an SVG
     * drawing; which one it is, its first element tells. Markup that is not valid is repaired.
     * The [title] becomes the title of the document and an entry in the contents, and stands
     * nowhere on the page. A null one gives no entry.
     */
    public fun chapter(title: String?, content: String, options: EpubChapterOptions.() -> Unit = {}): EpubBuilder {
        val given = EpubChapterOptions().apply(options)
        return step {
            changes.sheets = sheets
            val path = changes.insertChapter(book.chapters().size, title, content, given, EpubPaths.dirOf(book.opfPath))
            if (book.itemAt(path)!!.mediaType != "image/svg+xml") for (s in vertical(this)) changes.linkSheet(path, s)
            if (!title.isNullOrBlank() && given.inContents) entries += EpubNavEntry(title, path)
        }
    }

    private fun vertical(build: Build): List<String> = if (vertical) listOf(build.path(VERTICAL)) else emptyList()

    /** [chapter] with the bytes of a document, such as an SVG file. */
    public fun chapter(title: String?, content: ByteArray, options: EpubChapterOptions.() -> Unit = {}): EpubBuilder =
        chapter(title, TextEncoding.decodeForEdit(content) ?: TextEncoding.decode(content), options)

    /** Adds a chapter of plain text. An empty line ends a paragraph, and the other line breaks stay. */
    public fun textChapter(title: String?, text: String, options: EpubChapterOptions.() -> Unit = {}): EpubBuilder {
        val given = EpubChapterOptions().apply(options)
        return step {
            changes.sheets = sheets
            val path = changes.insertChapter(book.chapters().size, title, changes.paragraphs(text).ifEmpty { "<p></p>" }, given, EpubPaths.dirOf(book.opfPath))
            for (s in vertical(this)) changes.linkSheet(path, s)
            if (!title.isNullOrBlank() && given.inContents) entries += EpubNavEntry(title, path)
        }
    }

    /** Shows the table of contents as a page of the book, at this place between the chapters, under the heading [title]. */
    public fun contentsPage(title: String = "Contents"): EpubBuilder = step {
        require(contentsPage == null) { "A book has one table of contents" }
        contentsPage = title
        val nav = changes.contents.addNav(title)
        val ref = XmlElement("itemref", "idref" to nav.id, "properties" to if (book.rendition().layout != EpubLayout.REFLOWABLE) "rendition:layout-reflowable" else null)
        book.spine.append(ref, ownLine = true)
    }

    /**
     * Adds any other file: a picture, a sound, a video or a script. Its first bytes and its name
     * tell its type. A format that not every reading system shows needs the name of a [fallback],
     * which is added before it.
     */
    public fun resource(name: String, bytes: ByteArray, fallback: String? = null): EpubBuilder = step { add(name, fallback) { book.zip.put(it, bytes) } }

    /** [resource] for a large file, which is copied in pieces. Keep [source] open until the build. */
    public fun resource(name: String, source: KiteByteSource, fallback: String? = null): EpubBuilder = step { add(name, fallback) { book.zip.put(it, source) } }

    /** [resource] with bytes that [load] gives when they are needed, and that the builder does not keep. */
    public fun resource(name: String, fallback: String? = null, load: () -> ByteArray): EpubBuilder = step { add(name, fallback) { book.zip.put(it, load = load) } }

    private fun Build.add(name: String, fallback: String?, put: (String) -> Unit) {
        book.requireFree(path(name))
        put(path(name))
        changes.list(path(name), fallback?.let(::path))
    }

    /** Sets the table of contents, in place of one entry for each chapter. The entries go to names, such as `one.xhtml#part`. */
    public fun tableOfContents(entries: List<EpubNavEntry>): EpubBuilder = apply { contents = entries }

    /** Sets the pages of the print edition, each a label and the place where the page starts. */
    public fun pageList(pages: List<EpubNavEntry>): EpubBuilder = apply { this.pages = pages }

    /**
     * Names the place of [type], such as `bodymatter` or `index`, for the buttons of reading systems.
     * The cover, the page with the contents and the start of the text have theirs already.
     */
    public fun landmark(type: String, label: String, href: String): EpubBuilder = apply { landmarks += Triple(type, label, href) }

    /**
     * Sets how the whole book is shown. Each page of a [EpubLayout.PRE_PAGINATED] book must name
     * its size, see [EpubChapterOptions.viewport]. [EpubLayout.ROLL] is written as a fixed layout
     * that scrolls.
     */
    public fun rendition(layout: EpubLayout? = null, orientation: EpubOrientation? = null, spread: EpubSpread? = null, flow: EpubFlow? = null): EpubBuilder =
        apply { rendition = { changes.rendition(layout, orientation, spread, flow) } }

    /** Whether the pages turn from right to left, as in an Arabic, Hebrew or vertical Japanese book. */
    public fun rightToLeft(value: Boolean = true): EpubBuilder = apply { rightToLeft = value }

    /** Sets the text in columns from top to bottom, the first one on the right, and turns the pages from right to left. */
    public fun vertical(): EpubBuilder = apply { vertical = true; if (rightToLeft == null) rightToLeft = true }

    /**
     * What goes for the narration of all chapters, see [EpubChapterOptions.narration]: the
     * [narrator], the CSS class of the element that is read, which is
     * `-epub-media-overlay-active` by default, and the class of the document while it plays.
     */
    public fun narration(narrator: String? = null, activeClass: String? = null, playbackActiveClass: String? = null): EpubBuilder =
        apply { overlay = Triple(narrator, activeClass, playbackActiveClass) }

    /**
     * The book as a file. The builder can go on and build again.
     *
     * @throws IllegalArgumentException when the book has no title, language or chapter, when a
     *   chapter names a file or a place that the book does not have, or when it uses what EPUB
     *   does not allow. The message says which.
     */
    public fun build(): ByteArray {
        val out = ByteArrayBuilder(64 * 1024)
        buildTo { bytes, offset, length -> out.append(bytes, offset, length) }
        return out.toByteArray()
    }

    /** [build] into [sink], without the whole file in memory. */
    public fun buildTo(sink: KiteByteSink) {
        require(!said.title.isNullOrBlank()) { "A book needs a title. Set it in metadata { }" }
        require(said.languages.isNotEmpty()) { "A book needs a language. Set it in metadata { }" }
        val book = EpubBook.empty("$FOLDER/package.opf")
        val identifier = said.identifier
        // The book gets its identifier at the end. Until then this one has the place, which would else be an ISBN's.
        said.identifier = BookPackager.CONVERTED_ID
        try { book.metadata.apply(EpubMetadataEditor(), said, fresh = true) } finally { said.identifier = identifier }
        val build = Build(BookChanges(book))
        with(build) {
            rendition(this)
            rightToLeft?.let { book.spine["page-progression-direction"] = if (it) "rtl" else "ltr" }
            if (vertical) {
                add(VERTICAL, null) { book.zip.put(it, VERTICAL_CSS.encodeToByteArray()) }
                book.metadata.setBookMeta("primary-writing-mode", "vertical-rl")
                sheets = listOf(path(VERTICAL))
            }
            overlay.second?.let { book.metadata.setBookMeta("media:active-class", it) }
            overlay.third?.let { book.metadata.setBookMeta("media:playback-active-class", it) }
            overlay.first?.let { book.metadata.setBookMeta("media:narrator", it) }
            for (s in steps) s()
            val chapters = book.chapters().map { it.shown.path }.filter { it != changes.contents.navPath }
            require(chapters.isNotEmpty()) { "A book needs a chapter" }
            navigation(this, chapters)
            if (packsFonts) changes.packFonts(except = fonts)
            if (identifier == null) identify(this, ConvertedBook.contentId(book)) else identify(this, identifier)
            for (font in fonts) book.obfuscate(font)
            if (said.modifiedGiven) book.modified = said.modified
        }
        ContentCheck(book).run()
        book.write(sink)
    }

    private fun navigation(build: Build, chapters: List<String>) = with(build) {
        if (contentsPage == null) changes.contents.addNav(said.title!!)
        changes.contents.addNcx()
        fun moved(e: EpubNavEntry): EpubNavEntry = e.copy(href = e.href?.let(::path), children = e.children.map(::moved))
        val wanted = contents?.map(::moved)?.also { changes.checkEntries(it) } ?: entries.ifEmpty { listOf(EpubNavEntry(said.title!!, chapters.first())) }
        changes.contents.setContents(wanted)
        if (pages.isNotEmpty()) changes.contents.setPages(pages.map(::moved).also { changes.checkEntries(it) })
        cover?.let { (image, alt) -> changes.setCover(image, alt) }
        contentsPage?.let { changes.landmark("toc", it, changes.contents.navPath) }
        val start = book.chapters().firstOrNull { it.shown.path in chapters && it.itemref["linear"] != "no" }
        if (start != null) changes.landmark("bodymatter", "Start", start.shown.path)
        for ((type, label, href) in landmarks) {
            changes.checkEntries(listOf(EpubNavEntry(label, path(href))))
            changes.landmark(type, label, path(href))
        }
    }

    private fun identify(build: Build, value: String) {
        val was = build.book.metadata.read()
        val now = build.book.metadata.read().also { it.identifier = value }
        build.book.metadata.apply(was, now)
        build.changes.contents.setIdentifier(build.book.metadata.uniqueId.orEmpty())
    }

    private companion object {
        const val FOLDER = "EPUB"
        const val VERTICAL = "vertical.css"
        const val VERTICAL_CSS = "html { -webkit-writing-mode: vertical-rl; -epub-writing-mode: vertical-rl; writing-mode: vertical-rl; }\n"
    }
}
