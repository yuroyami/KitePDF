package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteImageInfo
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader

/** What a Page record says about the image itself. */
internal class ImageMeasures(val size: Long?, val width: Int, val height: Int)

/** The image of a page that is not in the edited archive under its own name: one that the caller gave, or a page of another comic. */
internal class ComicImage private constructor(
    /** The extension that an entry with this image gets, without a dot. */
    val extension: String,
    private val measure: () -> ImageMeasures?,
    /** The bytes, for an image that a stream writes at once, or null when they are read later. */
    val bytes: ByteArray?,
    /** Puts the image into a package under a name. An image is compressed already, so it is stored. */
    val putInto: (ZipPackage, String) -> Unit,
) {
    val measures: ImageMeasures? by lazy { measure() }

    companion object {
        fun of(bytes: ByteArray): ComicImage {
            val measures = check(bytes.size.toLong(), KiteImageInfo.of(bytes), bytes)
            return ComicImage(extensionOf(bytes), { measures }, bytes) { pkg, name -> pkg.put(name, bytes, compress = false) }
        }

        /** Loads the image once here, to check it, and once each time that the comic is written. */
        fun of(load: () -> ByteArray): ComicImage {
            val bytes = load()
            val size = bytes.size
            val measures = check(size.toLong(), KiteImageInfo.of(bytes), bytes)
            return ComicImage(extensionOf(bytes), { measures }, null) { pkg, name ->
                pkg.put(name, compress = false) {
                    load().also { check(it.size == size) { "The image of $name has ${it.size} bytes now, and had $size when its page was added" } }
                }
            }
        }

        fun of(source: KiteByteSource): ComicImage {
            val head = head(source, minOf(source.size, HEADER_BYTES.toLong()).toInt())
            // A header past the first bytes, such as the directory at the end of a TIFF, needs the whole file.
            val info = if (source.size !in HEADER_BYTES + 1L..MAX_IMAGE_BYTES) KiteImageInfo.of(head)
            else infoOf(head) ?: KiteImageInfo.of(head(source, source.size.toInt()))
            val measures = check(source.size, info, head)
            return ComicImage(extensionOf(head), { measures }, null) { pkg, name -> pkg.put(name, source) }
        }

        /** The page [entry] of the comic [from], which stays open until the comic with the copy is written. */
        fun of(from: CbzDocument, entry: String): ComicImage = ComicImage(
            entry.substringAfterLast('.'), { measuresOf(from.archive, entry) }, null,
        ) { pkg, name -> pkg.put(name, compress = false) { readEntry(from.archive, entry) } }

        /** The header at the start of an image, or null when it needs the whole file: it does not parse yet, or the orientation follows (#1456). */
        private fun infoOf(start: ByteArray): KiteImageInfo? = if (KiteImageInfo.orientationFollows(start)) null else KiteImageInfo.of(start)

        /** The measures of a page that is in [archive], from the start of its entry, or null when its header does not parse. */
        fun measuresOf(archive: ComicArchive, entry: String): ImageMeasures? {
            val info = archive.readPrefix(entry, HEADER_BYTES)?.let { infoOf(it) }
                ?: archive.read(entry)?.let { KiteImageInfo.of(it) } ?: return null
            return ImageMeasures(archive.sizeOf(entry), info.width, info.height)
        }

        /** The bytes of [entry]. An entry that does not decode ends the save, and never becomes an empty page. */
        fun readEntry(archive: ComicArchive, entry: String): ByteArray = archive.read(entry)
            ?: throw KiteFormatException("The file $entry of the comic cannot be read, because it is damaged or uses a compression that KitePDF does not decode")

        /** Refuses what [CbzDocument] would not show as a page. The bytes decide, and never a file name. */
        private fun check(size: Long, info: KiteImageInfo?, head: ByteArray): ImageMeasures {
            val type = KiteMediaType.ofBytes(head)
            require(type == null || KiteMediaType.extensionOf(type) in CBZ_IMAGE_EXTENSIONS) { "A comic page cannot be $type. $ALLOWED" }
            requireNotNull(info) { "The page is not an image, or the header of the image is damaged. $ALLOWED" }
            require(size <= MAX_IMAGE_BYTES) { "The image has $size bytes, and a reader takes at most $MAX_IMAGE_BYTES for one page" }
            return ImageMeasures(size, info.width, info.height)
        }

        private fun extensionOf(head: ByteArray): String = KiteMediaType.ofBytes(head)?.let(KiteMediaType::extensionOf) ?: "jpg"

        private fun head(source: KiteByteSource, length: Int): ByteArray {
            val out = ByteArray(length)
            var done = 0
            while (done < length) {
                val n = source.read(done.toLong(), out, done, length - done)
                require(n > 0) { "The source of the image ended after $done bytes, and says that it has ${source.size}" }
                done += n
            }
            return out
        }

        private const val ALLOWED = "Use JPEG, PNG, GIF, BMP, WebP, TIFF, AVIF or JPEG XL"

        /** The most that the reader inflates for one entry. */
        private const val MAX_IMAGE_BYTES = ZipReader.DEFAULT_MAX_ENTRY_BYTES.toLong()
    }
}
