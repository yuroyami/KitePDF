package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFlow
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubOrientation
import io.github.yuroyami.kitepdf.epub.EpubSpread
import io.github.yuroyami.kitepdf.epub.convert.KindleBook

/**
 * Changes a book that is open, from [EpubDocument.edit].
 *
 * ```kotlin
 * val editor = document.edit()
 * editor.metadata { title = "The Kite, second edition" }
 * editor.removeChapter(3)
 * editor.addChapter("Afterword", "<p>It is still windy.</p>")
 * val bytes = editor.save()
 * ```
 *
 * What nobody changes stays as it is in the file: each other entry byte for byte, and the package
 * document character by character. An EPUB 2 book stays one, and gets everything in the words of
 * EPUB 2. A Kindle, FB2, HTML or text book, which [EpubDocument] opens as well, becomes an EPUB 3
 * book here.
 *
 * A digital signature covers the bytes of the files, so [save] takes the signatures of a changed book
 * out. A save without a change keeps them. [EpubDocument.signatures] says whether there are any, and an
 * [EpubSigner] signs the saved book again.
 *
 * Chapters are counted from 0, as [EpubDocument] counts them, and a number means the chapter that
 * has it when the call is made. Files have their zip paths, such as `OEBPS/images/map.png`. The
 * document that the editor came from does not change: open the saved bytes to see the result.
 */
public class EpubEditor internal constructor(internal val changes: BookChanges) {

    private val book: EpubBook get() = changes.book

    /** The version of the package, `3.0` or `2.0`. */
    public val version: String get() = book.opf.root["version"]?.trim() ?: "2.0"

    /* ── what the book says about itself ─────────────────────────────── */

    /**
     * Changes the metadata. The block starts with what the book has. Only the fields that it sets
     * are written, and the rest of the package document stays as it is. When it changes the
     * identifier, the obfuscated fonts get the key of the new one.
     *
     * @throws IllegalArgumentException when a value is one that EPUB does not allow.
     */
    public fun metadata(block: EpubMetadataEditor.() -> Unit) {
        val was = book.metadata.read()
        val now = book.metadata.read().apply(block)
        book.keepingFonts { book.metadata.apply(was, now) }
        if (now.modifiedGiven) { book.modified = now.modified; if (now.modified != was.modified) book.changed() }
        if (now.identifier != was.identifier) changes.contents.setIdentifier(book.metadata.uniqueId.orEmpty())
    }

    /** The pages of a right-to-left book turn the other way. Null when the book does not say. EPUB 3 only. */
    public var rightToLeft: Boolean?
        get() = when (book.spine["page-progression-direction"]?.trim()) { "rtl" -> true; "ltr" -> false; else -> null }
        set(value) {
            requireEpub3("reading direction")
            if (value != rightToLeft) book.spine["page-progression-direction"] = when (value) { true -> "rtl"; false -> "ltr"; null -> null }
        }

    /**
     * Sets how the whole book is shown. A null leaves that part as it is. EPUB 3 only. Each page of
     * a [EpubLayout.PRE_PAGINATED] book must name its size, see [EpubChapterOptions.viewport].
     * [EpubLayout.ROLL] is written as a fixed layout that scrolls.
     */
    public fun rendition(layout: EpubLayout? = null, orientation: EpubOrientation? = null, spread: EpubSpread? = null, flow: EpubFlow? = null) {
        requireEpub3("fixed layout")
        changes.rendition(layout, orientation, spread, flow)
    }

    /* ── chapters ────────────────────────────────────────────────────── */

    /** How many chapters the book has. */
    public val chapterCount: Int get() = book.chapters().size

    /** The zip path of chapter [index]. */
    public fun chapterPath(index: Int): String = changes.chapter(index).shown.path

    /**
     * The markup of chapter [index] as it is in the file.
     *
     * @throws IllegalArgumentException when the chapter is encrypted, or in an encoding that KitePDF
     *   cannot read. The other edits leave the bytes of such a chapter alone.
     */
    public fun chapterMarkup(index: Int): String {
        val path = chapterPath(index)
        book.requireUnlocked(path)
        return book.textForEdit(path) ?: throw IllegalArgumentException("$path cannot be read")
    }

    /**
     * Adds a chapter at the end and answers its path. [content] is the inside of a `body`, a whole
     * XHTML document or an SVG drawing; which one it is, its first element tells. Markup that is
     * not valid is repaired. A chapter with a [title] gets an entry in the contents, and the title
     * goes nowhere else on the page. A fragment gets the style sheets of the chapter before it.
     * Links in it are relative to the folder of that chapter.
     *
     * @throws IllegalArgumentException when the name is taken. What the chapter links to is checked
     *   by [save], so its files can come later.
     */
    public fun addChapter(title: String?, content: String, options: EpubChapterOptions.() -> Unit = {}): String =
        insertChapter(chapterCount, title, content, options)

    /** [addChapter] with the bytes of a document, such as an SVG file. */
    public fun addChapter(title: String?, content: ByteArray, options: EpubChapterOptions.() -> Unit = {}): String =
        insertChapter(
            chapterCount, title,
            requireNotNull(TextEncoding.decodeForEdit(content)) { "The chapter is in the encoding ${TextEncoding.encodingOf(content)}, which KitePDF cannot read. Convert it to UTF-8 first" },
            options,
        )

    /** [addChapter], in front of chapter [index]. */
    public fun insertChapter(index: Int, title: String?, content: String, options: EpubChapterOptions.() -> Unit = {}): String {
        val count = chapterCount
        require(index in 0..count) { "The book has $count chapters, so none can go to $index" }
        val given = EpubChapterOptions().apply(options)
        val neighbour = book.chapters().let { it.getOrNull(index - 1) ?: it.firstOrNull() }
        val folder = EpubPaths.dirOf(neighbour?.shown?.path ?: book.opfPath)
        val path = changes.insertChapter(index, title, content, given, folder)
        if (!title.isNullOrBlank() && given.inContents) changes.contents.insert(index, title, path)
        return path
    }

    /**
     * Gives chapter [index] new [content], as [addChapter] takes it. Its place, its options and its
     * name stay. A link to an id that the new content does not have goes to its start.
     */
    public fun replaceChapter(index: Int, content: String) { changes.replaceChapter(index, content) }

    /**
     * Takes chapter [index] out, with its file, its narration and its entries in the contents, the
     * page list and the landmarks. A link to it in another chapter becomes plain text. Its pictures
     * and other files stay until [removeUnusedResources].
     */
    public fun removeChapter(index: Int) { changes.removeChapters(setOf(index)) }

    /** Moves chapter [from] so that it is number [to]. The contents follow, since they must have the order of the chapters. */
    public fun moveChapter(from: Int, to: Int) {
        val count = chapterCount
        require(from in 0 until count && to in 0 until count) { "The book has $count chapters, so none can go from $from to $to" }
        setChapterOrder((0 until count).toMutableList().also { it.add(to, it.removeAt(from)) })
    }

    /** Puts the chapters in this [order], which names each of them once by its number now. */
    public fun setChapterOrder(order: List<Int>) { changes.order(order) }

    /** Keeps only [chapters], in this order, and takes out the rest and every file that only the rest used. */
    public fun keepChapters(chapters: List<Int>) {
        require(chapters.isNotEmpty()) { "A book needs a chapter" }
        require(chapters.toSet().size == chapters.size) { "A chapter can be kept once only" }
        val count = chapterCount
        for (c in chapters) require(c in 0 until count) { "The book has $count chapters, so there is none at $c" }
        changes.removeChapters((0 until count).toSet() - chapters.toSet())
        val sorted = chapters.sorted()
        changes.order(chapters.map { sorted.indexOf(it) })
        changes.removeUnused()
    }

    /**
     * Adds [chapters] of another book, or all of them, after the last chapter. Its files go to a
     * folder of their own, and its contents under an entry with [title], or with its own title. A
     * fixed layout goes along with the chapters. The reading direction cannot, because EPUB has one
     * for each book. Keep [from] open until the save.
     */
    public fun appendChapters(from: EpubDocument, chapters: List<Int>? = null, title: String? = null) {
        val other = from.edit()
        if (chapters != null) other.keepChapters(chapters)
        BookAppend(changes, other.changes).run(title)
    }

    /**
     * Gives chapter [index] a narration, in place of the one that it has. An empty list takes it
     * away. EPUB 3 only. The names of the sound files are as [EpubBuilder.resource] takes them,
     * relative to the folder of the package document.
     */
    public fun setNarration(index: Int, clips: List<EpubNarrationClip>) { changes.narrate(chapterPath(index), clips) }

    /* ── the other files ─────────────────────────────────────────────── */

    /** The zip paths of all files that the manifest lists, the chapters and the contents with them. */
    public val resourceNames: List<String> get() = book.items().map { it.path }.filter { it in book.zip }.distinct()

    /** The bytes of the file at [path], a font as it was before its obfuscation, or null when there is none. */
    public fun resource(path: String): ByteArray? {
        book.requireUnlocked(path)
        return book.read(path)
    }

    /**
     * Adds a file, whose type its first bytes and its name tell. A format that not every reading
     * system shows needs the path of a [fallback].
     *
     * @throws IllegalArgumentException when the book has a file of that name, also with other case.
     */
    public fun addResource(path: String, bytes: ByteArray, fallback: String? = null) {
        book.requireFree(path)
        book.zip.put(path, bytes)
        changes.list(path, fallback)
    }

    /** [addResource] for a large file, which is copied in pieces. Keep [source] open until the save. */
    public fun addResource(path: String, source: KiteByteSource, fallback: String? = null) {
        book.requireFree(path)
        book.zip.put(path, source)
        changes.list(path, fallback)
    }

    /** [addResource] with bytes that [load] gives when they are needed, and that the editor does not keep. */
    public fun addResource(path: String, fallback: String? = null, load: () -> ByteArray) {
        book.requireFree(path)
        book.zip.put(path, load = load)
        changes.list(path, fallback)
    }

    /**
     * Gives the file at [path] new [bytes] and answers its path. That is another one when the bytes
     * are of another type, such as a PNG in place of a JPEG, and the links follow. For a chapter,
     * call [replaceChapter].
     */
    public fun replaceResource(path: String, bytes: ByteArray): String {
        require(book.chapters().none { it.shown.path == path }) { "$path is a chapter. Call replaceChapter" }
        require(path != changes.contents.navPath && path != changes.contents.ncxPath) { "$path is the contents. Set tableOfContents" }
        return changes.replace(path, bytes)
    }

    /**
     * Takes the file at [path] out, and everything that shows it: a picture gives way to its
     * alternative text. For a chapter, call [removeChapter].
     */
    public fun removeResource(path: String) {
        require(book.itemAt(path) != null && path in book.zip) { "The book has no file called $path" }
        require(book.chapters().none { it.shown.path == path || it.named.path == path }) { "$path is a chapter. Call removeChapter" }
        require(path != changes.contents.navPath && path != changes.contents.ncxPath) { "$path is the contents, which a book must have" }
        Unlinker(book).run(listOf(EpubPaths.nameOf(path))) { home, use -> book.resolve(home, use.url) == path }
        changes.contents.prune { it.substringBefore('#') == path }
        for (e in book.metadata.element.childrenNamed("link")) if (e["href"]?.let { book.resolve(book.opfPath, it) } == path) e.remove(ownLine = true)
        book.dropFile(path)
    }

    /** Gives the file at [from] the path [to], and changes every link to it. A chapter can have another name as well. */
    public fun renameResource(from: String, to: String) {
        require(book.itemAt(from) != null && from in book.zip) { "The book has no file called $from" }
        if (from == to) return
        if (EpubPaths.fold(from) == EpubPaths.fold(to)) EpubPaths.requireName(to) else book.requireFree(to)
        book.rename(from, to)
    }

    /**
     * Takes out every file that no chapter, style sheet or other used file leads to, and answers their
     * paths. A file that another rendition in the same container lists stays.
     */
    public fun removeUnusedResources(): List<String> = changes.removeUnused()

    /**
     * Packs the TrueType and OpenType fonts of the book as WOFF2 (EPUB 3.3, 3.2), which is smaller than the
     * same font in the ZIP, and answers the paths of the packed files. The style sheets and the manifest name
     * the new files. No glyph changes.
     *
     * A font stays as it is when WOFF2 does not make it smaller, when it is obfuscated or encrypted, when it is
     * a collection or damaged, and when another rendition in the same container lists it. WOFF and WOFF2 fonts
     * stay too. When a style sheet or a chapter is encrypted, all fonts stay, since it could name one of them.
     *
     * @throws IllegalArgumentException when this book is an EPUB 2 book, whose readers do not know WOFF2.
     */
    public fun packFonts(): List<String> {
        requireEpub3("WOFF2 fonts")
        return changes.packFonts()
    }

    /** Adds a style sheet at [path] and a link to it in [chapters], or in all of them. */
    public fun addStylesheet(path: String, css: String, chapters: List<Int>? = null) {
        val all = book.chapters()
        val to = (chapters ?: all.indices.toList()).map { changes.chapter(it) }
        addResource(path, css.encodeToByteArray())
        book.itemAt(path)!!.element["media-type"] = "text/css"
        for (c in to) if (c.shown.mediaType == KiteMediaType.XHTML && !book.isLocked(c.shown.path)) changes.linkSheet(c.shown.path, path)
    }

    /**
     * Sets the cover. An image that the book has as its cover is replaced where it is. A book
     * without one also gets a page that shows it, in front of the first chapter.
     */
    public fun setCover(image: ByteArray, alt: String = "Cover") { changes.setCover(image, alt) }

    /* ── navigation ──────────────────────────────────────────────────── */

    /** The table of contents, which a book must have. Its entries go to chapters by their zip paths. */
    public var tableOfContents: List<EpubNavEntry>
        get() = changes.contents.contents()
        set(value) { changes.checkEntries(value); changes.contents.setContents(value) }

    /** The pages of the print edition, each a label and the place where the page starts. Empty for a book without. */
    public var pageList: List<EpubNavEntry>
        get() = changes.contents.pages()
        set(value) { changes.checkEntries(value); changes.contents.setPages(value) }

    /** Gives entry [index] of the contents, counted from the top through all levels, the text [label]. */
    public fun setTocLabel(index: Int, label: String) { changes.contents.setLabel(index, label) }

    /**
     * Names the place of [type], such as `cover`, `toc` or `bodymatter`, for the button of a reading
     * system that goes there. [href] is a zip path with an optional `#` and id, or null to take the
     * landmark out.
     */
    public fun setLandmark(type: String, label: String?, href: String?) {
        if (href != null) changes.checkEntries(listOf(EpubNavEntry(label ?: type, href)))
        changes.landmark(type, label, href)
    }

    /* ── saving ──────────────────────────────────────────────────────── */

    /**
     * The book as a file. Without a change since the last save, the bytes are the same ones.
     *
     * @throws IllegalArgumentException when a new chapter names a file or a place that the book
     *   does not have, or uses what EPUB does not allow.
     */
    public fun save(): ByteArray {
        val out = ByteArrayBuilder(64 * 1024)
        saveTo { bytes, offset, length -> out.append(bytes, offset, length) }
        return out.toByteArray()
    }

    /**
     * [save] into [sink], without the whole file in memory. Do not write over the file that the book
     * was opened from: its files are read while the new book is written. Write to another file and
     * put it in the place of the old one afterwards.
     */
    public fun saveTo(sink: KiteByteSink) {
        ContentCheck(book).run()
        book.write(sink)
    }

    /**
     * Saves the changes into the file that the book was opened from, without writing the rest of it again (#1441):
     * [target] gets the changed files and a new list of files behind its end. A new title of a large file takes a
     * few kilobytes.
     *
     * No byte that is there now changes. A write that fails is taken back, and this document reads on. What was
     * replaced or removed stays in the file until the next whole save: no reader shows it, but a tool can find it.
     * So use [saveTo] for a file from which something private was taken out. Open the file again
     * before you change it in place a second time. The `mimetype`
     * stays the first file and stays uncompressed.
     *
     * @throws IllegalStateException when [target] is not that file, or when the file cannot be changed in place:
     *   it is cut off or damaged, or the book was no EPUB. Nothing is written then.
     * @throws IllegalArgumentException as [save] does.
     */
    public fun saveInPlace(target: KiteByteTarget) {
        ContentCheck(book).run()
        book.writeInPlace(target)
    }

    /**
     * The book as a Kindle file, an `.azw3` in the KF8 format, with its chapters, styles, pictures, fonts, cover, table
     * of contents and metadata. Kindle devices from 2011 on open it, and so does [EpubDocument.openMobi].
     *
     * KF8 holds JPEG, PNG and GIF pictures and TrueType and OpenType fonts, so a picture or a font of another type is
     * converted. It has no scripts, no sound and no video: a player gives way to the text inside it. A drawing in a chapter
     * becomes a picture of its own.
     *
     * @throws IllegalArgumentException as [save] does, and when the book is too large for the format.
     */
    public fun saveAsKindle(compression: KindleCompression = KindleCompression.PALM_DOC): ByteArray {
        val copy = EpubBook.open(ZipReader(save()))
        return KindleBook(copy, BookContents(copy), compression).write()
    }

    private fun requireEpub3(what: String) = require(book.epub3) { "This book is an EPUB 2 book, which has no $what" }
}
