package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.zip.ZipPackage

/**
 * Makes a comic archive (CBZ) from images, one image for each page:
 *
 * ```kotlin
 * val comic = CbzBuilder()
 *     .metadata { title = "The Storm"; series = "Kite"; number = "3" }
 *     .page(cover, type = CbzPageType.FrontCover)
 *     .page(scan, bookmark = "Chapter 1")
 *     .build()
 * ```
 *
 * The pages come in the order of the calls. An image goes into the archive byte for byte, and
 * `ComicInfo.xml` gets the metadata, the page count and a record for each page with the size of its
 * image (ComicInfo 2.1 draft of the Anansi Project). Without [metadata] it says nothing about the
 * comic but its pages.
 *
 * An image is a JPEG, PNG, GIF, BMP, WebP, TIFF, AVIF or JPEG XL file, whatever its name says. Any
 * other bytes throw [IllegalArgumentException] when the page is added. Only the header of the image
 * is checked, since decoding every scan would take as long as reading the comic.
 *
 * The same calls give the same bytes.
 */
public class CbzBuilder {

    private class Page(val image: ComicImage, val name: String?, val changes: Map<String, String?>)

    private val pages = ArrayList<Page>()
    private val info = CbzMetadataBuilder(emptyMap())

    /** Sets metadata. A second call goes on where the first one stopped. */
    public fun metadata(block: CbzMetadataBuilder.() -> Unit): CbzBuilder = apply { info.block() }

    /**
     * Adds [image] as the next page.
     *
     * [type] says what the page is, [bookmark] puts it into the outline of the comic,
     * [doublePage] says that the image is two pages side by side, and [key] is a free text that a
     * program uses to know the page again.
     *
     * [name] is a file name for the archive, which can have a folder and needs no extension. A
     * reader sorts the pages by name, so the names count only when every page has one and they sort
     * in the order of the pages. Otherwise the pages are called `001`, `002` and so on, with the
     * last part of [name] behind the number.
     *
     * @throws IllegalArgumentException when [image] is not an image that a comic can hold, or
     *   [name] is not a relative path, or a hidden file.
     */
    public fun page(
        image: ByteArray, type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
    ): CbzBuilder = add(ComicImage.of(image), type, bookmark, doublePage, key, name)

    /** As above, with an image that is read from [image] while the comic is written. Keep the source open until then. */
    public fun page(
        image: KiteByteSource, type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
    ): CbzBuilder = add(ComicImage.of(image), type, bookmark, doublePage, key, name)

    /**
     * As above, with an image that [load] gives. It is called once now, to check the image, and
     * once each time that the comic is written, and the builder does not keep what it gives. So a
     * comic from a folder of scans never has two of them in memory.
     */
    public fun page(
        type: CbzPageType? = null, bookmark: String? = null, doublePage: Boolean = false,
        key: String? = null, name: String? = null,
        load: () -> ByteArray,
    ): CbzBuilder = add(ComicImage.of(load), type, bookmark, doublePage, key, name)

    private fun add(image: ComicImage, type: CbzPageType?, bookmark: String?, doublePage: Boolean, key: String?, name: String?): CbzBuilder = apply {
        pages.add(Page(image, name?.let { wishedName(it, image) }, pageChanges(type, bookmark, doublePage, key)))
    }

    /**
     * The comic as a CBZ file.
     *
     * @throws IllegalArgumentException when there is no page, because no program opens such a comic.
     */
    public fun build(): ByteArray = ByteArrayBuilder(64 * 1024).also { out -> buildTo { bytes, offset, length -> out.append(bytes, offset, length) } }.toByteArray()

    /** [build] into [sink] in pieces, for a comic larger than the heap. A sink that throws ends the build. */
    public fun buildTo(sink: KiteByteSink) {
        require(pages.isNotEmpty()) { "A comic needs at least one page" }
        val pkg = ZipPackage()
        val records = pages.map { InfoPage(-1, null, it.changes, newImage = true) { it.image.measures } }
        // First, so that a program that streams the comic has the metadata before the pages.
        ComicInfoWriter.write(null, emptyMap(), info.fields, records, pagesChanged = true, always = true)?.let { pkg.put("ComicInfo.xml", it) }
        for ((page, name) in pages.zip(names())) page.image.putInto(pkg, name)
        pkg.write(sink)
    }

    private fun names(): List<String> {
        val own = pages.mapNotNull { it.name }
        val sorted = own.size == pages.size && (1 until own.size).all { NaturalOrder.compare(own[it - 1], own[it]) < 0 }
        if (sorted && own.mapTo(HashSet()) { it.lowercase() }.size == own.size) return own
        return pages.mapIndexed { i, page ->
            val number = PageNames.numbered(i, pages.size)
            if (page.name == null) "$number.${page.image.extension}" else "$number-${page.name.substringAfterLast('/')}"
        }
    }
}

/** The name that a caller asks for, with the extension of the image. */
internal fun wishedName(name: String, image: ComicImage): String {
    require(PageNames.isSafeName(name)) {
        "The page name \"$name\" is not a relative path. Use steps with / between them, and no .. step, colon, backslash or control character"
    }
    val full = PageNames.withExtension(name, image.extension)
    require(PageNames.isPageName(full)) { "A reader skips the file \"$name\", because its name starts with a period or belongs to a system" }
    return full
}

/** What the arguments of a call that adds a page put into its record. */
internal fun pageChanges(type: CbzPageType?, bookmark: String?, doublePage: Boolean, key: String?): Map<String, String?> =
    CbzPageMetadataBuilder { null }.also {
        it.type = type
        it.bookmark = bookmark
        it.doublePage = doublePage
        it.key = key
    }.changes
