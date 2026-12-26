package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.zip.ZipPackage

/**
 * Changes a comic and saves it as a CBZ. [CbzDocument.edit] makes one:
 *
 * ```kotlin
 * val editor = CbzDocument.open(bytes).edit()
 * editor.metadata { title = "The Storm" }
 * editor.removePage(0)
 * editor.insertPage(4, image)
 * val saved = editor.save()
 * ```
 *
 * The document that it came from does not change, and [save] can be called more than once. A page
 * index means the comic as it is at that call, after the calls before it, and starts at 0.
 *
 * **What stays.** An entry that nobody changed goes into the new archive with its compressed bytes
 * and its time. That is true for every page that keeps its image, also after a move, for the
 * comment of the archive, and for files that are not pages, such as `Thumbs.db`. In `ComicInfo.xml`
 * the elements and attributes that KitePDF does not know stay in their places, and a page that
 * moves takes its record along.
 *
 * **Names.** A reader sorts the pages by file name, so the order of the pages is the order of the
 * names. As many pages as possible keep the name they have. A page that is added or moved gets one
 * between its neighbours, in the folder of the page before it, and only where there is no room do
 * more pages get new names.
 *
 * **ComicInfo.xml.** The page count and the page records follow the pages. A comic without the file
 * gets one when metadata is set, or when a page has a type, a bookmark, a key or a double page. An
 * edit of the pages alone adds none.
 *
 * **Other archives.** A comic from a RAR, 7z or TAR archive is saved as a ZIP with all its files.
 * They are read one at a time while the comic is written. A name that a ZIP must not have, such as
 * one that starts with `/` or `./`, loses that part.
 *
 * Not safe to use from two threads at once.
 */
public class CbzEditor internal constructor(private val comic: CbzDocument) {

    private class Page(
        /** The index in [comic], or -1. */
        val origin: Int,
        /** The name that the page has in the archive, or null for a new one. */
        val name: String?,
        val wish: String?,
        /** The new image, or null when the page has the one it had. */
        val image: ComicImage?,
        /** The record that the page brings from another comic. */
        val record: XmlElement?,
        val changes: Map<String, String?>,
    ) {
        fun with(changes: Map<String, String?>): Page = Page(origin, name, wish, image, record, this.changes + changes)
    }

    private val archive = comic.archive

    /** The name of each entry of a RAR, 7z or TAR archive in the ZIP that it becomes. */
    private val newNames: Map<String, String> = if (archive is ZipComicArchive) emptyMap() else {
        val used = HashSet<String>()
        archive.names.associateWith { name ->
            val safe = PageNames.safeName(name)
            var free = safe
            var n = 1
            while (!used.add(free)) {
                n++
                val dot = safe.lastIndexOf('.').takeIf { it > safe.lastIndexOf('/') + 1 } ?: safe.length
                free = "${safe.substring(0, dot)}_$n${safe.substring(dot)}"
            }
            free
        }
    }

    private val entries: List<String> = comic.entryNames.map { newNames[it] ?: it }
    private var pages: MutableList<Page> = entries.mapIndexedTo(ArrayList()) { i, name -> Page(i, name, null, null, null, emptyMap()) }

    private val info: ByteArray? = comic.infoName?.let(archive::read)
    private val fields: Map<String, String> = comic.comicMetadata?.fields.orEmpty()
    private val metadata = CbzMetadataBuilder(fields)
    private val records: Map<Int, Map<String, String>> =
        comic.comicMetadata?.pages.orEmpty().asReversed().associate { it.image to it.attributes }

    /** How many pages the comic has now. */
    public val pageCount: Int get() = pages.size

    /**
     * Changes the metadata. Each field starts with what the comic says now, and one that [block]
     * does not set stays exactly as it is in the file.
     */
    public fun metadata(block: CbzMetadataBuilder.() -> Unit) { metadata.block() }

    /** Changes what the metadata says about page [index]: its type, its bookmark, its key, or that it is a double page. */
    public fun pageMetadata(index: Int, block: CbzPageMetadataBuilder.() -> Unit) {
        requirePage(index)
        val page = pages[index]
        val changes = CbzPageMetadataBuilder { attribute(page, it) }.apply(block).changes
        if (changes.isNotEmpty()) pages[index] = page.with(changes)
    }

    /**
     * Makes page [index] the cover: it gets the type `FrontCover`, and no other page keeps it. The
     * page does not move. A program that shows page 0 as the cover, whatever its type, needs a
     * [movePage] to 0 too.
     */
    public fun setCover(index: Int) {
        requirePage(index)
        for (i in pages.indices) {
            val raw = attribute(pages[i], PAGE_TYPE)
            val isCover = CbzPageType.FrontCover in ComicFields.pageTypes(raw)
            if (i == index) {
                if (!isCover) pages[i] = pages[i].with(mapOf(PAGE_TYPE to CbzPageType.FrontCover.name))
            } else if (isCover) {
                pages[i] = pages[i].with(mapOf(PAGE_TYPE to withoutFrontCover(raw).ifEmpty { null }))
            }
        }
    }

    /**
     * Adds [image] after the last page. The arguments are those of [CbzBuilder.page], except that
     * [name] is used when it sorts at the place of the page, and otherwise the page is named after
     * the one before it.
     *
     * @throws IllegalArgumentException when [image] is not an image that a comic can hold, or
     *   [name] is not a relative path, or a hidden file.
     */
    public fun addPage(
        image: ByteArray, type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
    ): Unit = insertPage(pages.size, image, type, bookmark, doublePage, key, name)

    /** As above, with an image that is read from [image] while the comic is saved. Keep the source open until then. */
    public fun addPage(
        image: KiteByteSource, type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
    ): Unit = insertPage(pages.size, image, type, bookmark, doublePage, key, name)

    /** As above, with an image that [load] gives. It is called once now, to check the image, and once for each save. */
    public fun addPage(
        type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
        load: () -> ByteArray,
    ): Unit = insertPage(pages.size, type, bookmark, doublePage, key, name, load)

    /** Puts [image] in front of page [index], or after the last page when [index] is [pageCount]. The rest is as in [addPage]. */
    public fun insertPage(
        index: Int, image: ByteArray, type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
    ): Unit = insert(index, { ComicImage.of(image) }, type, bookmark, doublePage, key, name)

    /** As above, with an image that is read from [image] while the comic is saved. Keep the source open until then. */
    public fun insertPage(
        index: Int, image: KiteByteSource, type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
    ): Unit = insert(index, { ComicImage.of(image) }, type, bookmark, doublePage, key, name)

    /** As above, with an image that [load] gives. It is called once now, to check the image, and once for each save. */
    public fun insertPage(
        index: Int, type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
        load: () -> ByteArray,
    ): Unit = insert(index, { ComicImage.of(load) }, type, bookmark, doublePage, key, name)

    private fun insert(
        index: Int, image: () -> ComicImage, type: CbzPageType?, bookmark: String?, doublePage: Boolean, key: String?, name: String?,
    ) {
        require(index in 0..pages.size) { "A page can go to an index from 0 to ${pages.size}, not to $index" }
        val checked = image()
        pages.add(index, Page(-1, null, name?.let { wishedName(it, checked) }, checked, null, pageChanges(type, bookmark, doublePage, key)))
    }

    /**
     * Gives page [index] another [image]. Its type, its bookmark and its name stay, but for the
     * extension of the name when the format is another one.
     *
     * @throws IllegalArgumentException when [image] is not an image that a comic can hold.
     */
    public fun replacePage(index: Int, image: ByteArray): Unit = replace(index) { ComicImage.of(image) }

    /** As above, with an image that is read from [image] while the comic is saved. Keep the source open until then. */
    public fun replacePage(index: Int, image: KiteByteSource): Unit = replace(index) { ComicImage.of(image) }

    /** As above, with an image that [load] gives. It is called once now, to check the image, and once for each save. */
    public fun replacePage(index: Int, load: () -> ByteArray): Unit = replace(index) { ComicImage.of(load) }

    private fun replace(index: Int, image: () -> ComicImage) {
        requirePage(index)
        val old = pages[index]
        val new = image()
        fun named(name: String?) = name?.let { PageNames.withExtension(it, new.extension) }
        pages[index] = Page(old.origin, named(old.name), named(old.wish), new, old.record, old.changes)
    }

    /**
     * Takes page [index] out, with its image. A comic can be without pages for a while, but not
     * when it is saved.
     */
    public fun removePage(index: Int) {
        requirePage(index)
        pages.removeAt(index)
    }

    /** Moves page [from] so that its index is [to] afterwards. */
    public fun movePage(from: Int, to: Int) {
        requirePage(from)
        requirePage(to)
        pages.add(to, pages.removeAt(from))
    }

    /**
     * Puts the pages in another order: [order] has the index of the page that comes first, then the
     * next, and names each page once.
     */
    public fun setPageOrder(order: List<Int>) {
        require(order.size == pages.size && order.toSet().size == order.size && order.all { it in pages.indices }) {
            "The order must name each page from 0 to ${pages.size - 1} once. Use keepPages to leave pages out"
        }
        pages = order.mapTo(ArrayList(order.size)) { pages[it] }
    }

    /**
     * Keeps the pages at [indices] and takes all others out, to save a part of a comic as one of
     * its own. The pages stay in the order of the comic. The metadata stays too, so give the part
     * a title of its own with [metadata].
     */
    public fun keepPages(indices: Iterable<Int>) {
        val kept = indices.toSet()
        for (i in kept) requirePage(i)
        require(kept.isNotEmpty()) { "A comic needs at least one page" }
        pages = pages.filterIndexedTo(ArrayList(kept.size)) { i, _ -> i in kept }
    }

    /**
     * Adds the pages of [from] at [pages], in that order, after the last page. Each brings its image
     * byte for byte and what the metadata of [from] says about it. A front cover becomes an inner
     * cover, so that the comic keeps its own. The images are read when the comic is saved, so a
     * source that [from] was opened from stays open until then.
     */
    public fun appendPages(from: CbzDocument, pages: Iterable<Int> = 0 until from.pageCount) {
        val chosen = pages.toList()
        for (i in chosen) require(i in 0 until from.pageCount) { "The other comic has pages 0 to ${from.pageCount - 1}, and no page $i" }
        val tree = from.infoName?.let(from.archive::read)?.let(ComicInfoWriter::parse)
        val theirs = tree?.let(ComicInfoWriter::recordsOf).orEmpty()
        for (i in chosen) {
            val entry = from.entryNames[i]
            val record = theirs[i]?.first()?.copy()
            val type = record?.let { ComicInfoWriter.attributeOf(it, PAGE_TYPE) }
            val changes: Map<String, String?> = if (CbzPageType.FrontCover !in ComicFields.pageTypes(type)) emptyMap() else {
                val rest = withoutFrontCover(type)
                mapOf(PAGE_TYPE to rest.ifEmpty { CbzPageType.InnerCover.name })
            }
            this.pages.add(Page(-1, null, PageNames.safeName(entry), ComicImage.of(from, entry), record, changes))
        }
    }

    /**
     * The comic with all changes, as a CBZ file.
     *
     * @throws IllegalArgumentException when no page is left, because no program opens such a comic.
     * @throws io.github.yuroyami.kitepdf.core.KiteFormatException when a file of a RAR, 7z or TAR
     *   archive, or a page of another comic, cannot be decoded.
     */
    public fun save(): ByteArray = ByteArrayBuilder(64 * 1024).also { out -> saveTo { bytes, offset, length -> out.append(bytes, offset, length) } }.toByteArray()

    /**
     * [save] into [sink] in pieces, for a comic larger than the heap. Do not write over the file
     * that the comic was opened from: its pages are read while the new file is written.
     */
    public fun saveTo(sink: KiteByteSink): Unit = changed().write(sink)

    /**
     * Saves the changes into the file that the comic was opened from, without writing the rest of it again (#1441):
     * [target] gets the changed files and a new list of files behind its end. A new title of a large file takes a
     * few kilobytes.
     *
     * No byte that is there now changes. A write that fails is taken back, and this document reads on. What was
     * replaced or removed stays in the file until the next whole save: no reader shows it, but a tool can find it.
     * So use [saveTo] for a file from which something private was taken out. Open the file again
     * before you change it in place a second time. A page that
     * changes its place in the order gets a new name, and its image is written again.
     *
     * @throws IllegalStateException when [target] is not that file, or when the file cannot be changed in place:
     *   it is split, cut off or damaged, or is no ZIP. Nothing is written then.
     * @throws IllegalArgumentException when no page is left.
     */
    public fun saveInPlace(target: KiteByteTarget) {
        check(archive is ZipComicArchive) { "Only a ZIP can be changed in place. Save this comic as a new file with saveTo" }
        changed().writeInPlace(target)
    }

    /** The files of the comic with all changes. */
    private fun changed(): ZipPackage {
        require(pages.isNotEmpty()) { "A comic needs at least one page" }
        val pkg = openPackage()
        val isPage = entries.toHashSet()
        val oldOrder = pkg.names
        val others = oldOrder.filterNot { it in isPage }.mapTo(HashSet()) { it.lowercase() }
        val names = PageNames().assign(pages.map { PageName(it.name, it.wish, it.image?.extension ?: it.name!!.substringAfterLast('.')) }, others)
        val moved = pages.size != entries.size || pages.indices.any { pages[it].origin != it || pages[it].image != null }

        // The names first change to ones that nobody has, because two pages can swap theirs.
        val renamed = ArrayList<Pair<String, String>>()
        val gone = isPage
        for ((i, page) in pages.withIndex()) {
            if (page.image != null) continue
            val old = entries[page.origin]
            gone.remove(old)
            if (old == names[i]) continue
            val between = "kitepdf-moving/$i"
            pkg.rename(old, between)
            renamed.add(between to names[i])
        }
        for (name in gone) pkg.remove(name)
        for ((between, name) in renamed) pkg.rename(between, name)
        for ((i, page) in pages.withIndex()) page.image?.putInto(pkg, names[i])
        if (moved) sortEntries(pkg, oldOrder, entries.toHashSet(), names)

        val infoPages = pages.map { page ->
            InfoPage(page.origin, page.record, page.changes, page.image != null) {
                if (page.image != null) page.image.measures else ComicImage.measuresOf(archive, comic.entryNames[page.origin])
            }
        }
        val newInfo = ComicInfoWriter.write(info, fields, metadata.fields, infoPages, moved)
        if (newInfo != null) {
            val name = comic.infoName?.let { newNames[it] ?: it }
            if (name != null) pkg.put(name, newInfo) else pkg.put("ComicInfo.xml", newInfo, index = 0)
        }
        return pkg
    }

    /** The files of the comic, with nothing read yet. */
    private fun openPackage(): ZipPackage {
        if (archive is ZipComicArchive) return ZipPackage(archive.zip)
        val pages = comic.entryNames.toHashSet()
        return ZipPackage().also { pkg ->
            for ((entry, name) in newNames) {
                pkg.put(name, compress = if (entry in pages) false else null) { ComicImage.readEntry(archive, entry) }
            }
        }
    }

    /**
     * Puts the pages into the archive in their order, for a program that shows the entries as they
     * come. They take the places that the old pages had, and every other file stays where it was.
     */
    private fun sortEntries(pkg: ZipPackage, oldOrder: List<String>, oldPages: Set<String>, names: List<String>) {
        val wanted = ArrayList<String>(pkg.size)
        val last = oldOrder.indexOfLast { it in oldPages }
        var next = 0
        for ((i, name) in oldOrder.withIndex()) {
            if (name !in oldPages) wanted.add(name) else if (next < names.size) wanted.add(names[next++])
            if (i == last) while (next < names.size) wanted.add(names[next++])
        }
        val now = pkg.names.toMutableList()
        for ((i, name) in wanted.withIndex()) {
            if (now[i] == name) continue
            now.remove(name)
            now.add(i, name)
            pkg.move(name, i)
        }
    }

    /** What the record of [page] says now, after the changes. */
    private fun attribute(page: Page, name: String): String? = when {
        name in page.changes -> page.changes[name]
        page.record != null -> ComicInfoWriter.attributeOf(page.record, name)
        else -> records[page.origin]?.get(name.lowercase())
    }

    private fun withoutFrontCover(types: String?): String =
        ComicFields.words(types).filterNot { it.equals(CbzPageType.FrontCover.name, ignoreCase = true) }.joinToString(" ")

    private fun requirePage(index: Int) {
        require(index in pages.indices) { if (pages.isEmpty()) "The comic has no page now" else "The comic has pages 0 to ${pages.size - 1}, and no page $index" }
    }
}
