@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWatchedSource
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity
import io.github.yuroyami.kitepdf.core.zip.ZipReader

/**
 * Entry extensions that count as comic pages: what the image decoders read, TIFF, AVIF and JPEG XL
 * included (#755), and HEIC, whose page shows a placeholder until the app installs a decoder
 * (#1291). `KiteDoc.looksLikeCbz` keeps the same set.
 */
internal val CBZ_IMAGE_EXTENSIONS: Set<String> =
    setOf("jpg", "jpeg", "jfif", "png", "gif", "bmp", "webp", "tif", "tiff", "avif", "jxl", "jp2", "jxr", "wdp", "heic", "heif")

/** Directory markers, hidden files and packaging noise: never pages. */
internal fun isJunkEntry(name: String): Boolean {
    if (name.endsWith("/")) return true
    val base = name.substringAfterLast('/')
    if (base.startsWith(".")) return true
    return base.equals("Thumbs.db", ignoreCase = true) ||
        base.equals("desktop.ini", ignoreCase = true) ||
        base.equals("ComicInfo.xml", ignoreCase = true)
}

/**
 * A comic archive: a ZIP of images (CBZ), one page per image, in natural filename order. A RAR,
 * 7z or TAR of images (CBR, CB7, CBT) opens the same way, through ArchiveKodec. Open with [open];
 * the umbrella artifact's `KiteDoc` sniffs and opens it too.
 */
public class CbzDocument private constructor(
    internal val archive: ComicArchive,
    internal val entryNames: List<String>,
    fromSource: Boolean,
    private val watched: KiteWatchedSource?,
) : KiteDocument {

    /** The comic's decoded scans, kept for a page drawn again (#386). */
    private val decoded = CbzImageCache(DECODED_IMAGE_BYTES)

    /** Lightweight source keys outlive decoded scans without retaining the archive (#371). */
    private val imageIdentities = KiteImageIdentity()

    override val pages: List<KitePage> = entryNames.mapIndexed { index, name ->
        CbzPage(
            { archive.read(name) }, name, readHeader = { archive.readPrefix(name, HEADER_BYTES) },
            decoded = decoded, imageIdentity = imageIdentities.child(name),
            said = { comicMetadata.let { comic -> comic?.pages?.firstOrNull { it.image == index } to comic?.language } },
            fromSource = fromSource, watched = watched,
        )
    }

    override val pageCount: Int get() = pages.size

    /** The entry that holds the metadata, whatever its letter case, or null when there is none. */
    internal val infoName: String? get() = archive.names.firstOrNull { isComicInfo(it) }

    /** A tar archive made with `tar -c .` starts each name with `./`, and its root is still the root. */
    private fun isComicInfo(name: String): Boolean = name.removePrefix("./").equals("ComicInfo.xml", ignoreCase = true)

    /** Optional ComicInfo.xml declarations, parsed without decoding page images. */
    public val comicMetadata: CbzMetadata? by lazilyFrom(watched) {
        // ComicInfo belongs at the ZIP root. A nested file may describe an
        // unrelated bundled archive and must not replace the book metadata.
        infoName?.let { runCatching { archive.read(it)?.let { bytes -> parseComicInfo(bytes, pageCount) } }.getOrNull() }
    }

    override val metadata: KiteMetadata
        get() = comicMetadata?.let {
            KiteMetadata(it.title, it.writers, it.language, it.rightToLeft)
        } ?: KiteMetadata()

    /** ComicInfo page bookmarks form the navigation list, in page order. */
    override val outline: List<KiteOutlineItem>
        get() = comicMetadata?.pages?.sortedBy { it.image }?.mapNotNull { page ->
            page.bookmark?.let { KiteOutlineItem(it, page.image, target = KiteBookmark.Page(page.image)) }
        } ?: emptyList()

    /** The page that is the cover: the first one that ComicInfo marks as `FrontCover`, or page 0. */
    public val coverIndex: Int
        get() = comicMetadata?.pages?.filter { CbzPageType.FrontCover in it.types }?.minOfOrNull { it.image } ?: 0

    /**
     * An editor for this comic, whose [CbzEditor.save] gives a CBZ with the changes. The document
     * itself does not change. A CBR, CB7 or CBT is edited the same way and saved as a CBZ.
     */
    public fun edit(): CbzEditor = CbzEditor(this)

    public companion object {

        /**
         * Reads [bytes] as a comic archive: a ZIP (CBZ), or a RAR, 7z or TAR (CBR, CB7, CBT), which
         * ArchiveKodec reads. A RAR 4 archive opens only when its pages are stored, not compressed.
         *
         * @throws KiteFormatException when the bytes are not a readable archive, the archive
         *   holds no image entries, or its pages cannot be decoded.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(bytes: ByteArray): CbzDocument {
            archiveKindOf(bytes)?.let { kind -> return open(OtherComicArchive.open(bytes, kind), kind) }
            val zip = runCatching { ZipReader(bytes) }.getOrNull()
                ?: throw KiteFormatException("not a readable ZIP archive (${bytes.size} bytes)")
            return open(zip)
        }

        /**
         * [open] from a [KiteByteSource], holding only the archive's directory and the pages that
         * are drawn: each image is read from [source] when its page needs it, so a comic larger
         * than the heap opens (#906). The caller keeps [source] open while it uses the document,
         * and closes it after.
         *
         * @throws KiteFormatException as [open] does.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(source: KiteByteSource): CbzDocument = open(KiteWatchedSource(source))

        private fun open(source: KiteWatchedSource): CbzDocument {
            val head = ByteArray(minOf(source.size, KIND_HEAD_BYTES.toLong()).toInt())
            var got = 0
            while (got < head.size) {
                val n = runCatching { source.read(got.toLong(), head, got, head.size - got) }.getOrDefault(-1)
                if (n <= 0) break
                got += n
            }
            archiveKindOf(head.copyOf(got))?.let { kind -> return open(OtherComicArchive.open(source, kind), kind, fromSource = true, watched = source) }
            val zip = runCatching { ZipReader(source) }.getOrNull()
                ?: throw KiteFormatException("not a readable ZIP archive (${source.size} bytes)")
            return open(zip)
        }

        /**
         * [open] a CBZ whose archive [zip] has listed already, so that a caller that looked into the
         * archive first does not list it again: over a network each listing is a request for every
         * page (#1057). What [zip] reads from stays open while the document is used.
         *
         * @throws KiteFormatException when the archive holds no image entries.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class)
        public fun open(zip: ZipReader): CbzDocument = open(ZipComicArchive(zip), "ZIP", fromSource = true, watched = zip.watched)

        /** [open] from a [KiteByteSource], but null instead of an exception on anything unreadable. */
        public fun openOrNull(source: KiteByteSource): CbzDocument? =
            try {
                open(source)
            } catch (_: Exception) {
                null
            }

        private fun open(archive: ComicArchive, kind: String, fromSource: Boolean = false, watched: KiteWatchedSource? = null): CbzDocument {
            val names = archive.names
                .filter { !isJunkEntry(it) }
                .filter { it.substringAfterLast('.').lowercase() in CBZ_IMAGE_EXTENSIONS }
                .sortedWith(NaturalOrder)
            if (archive.names.isEmpty()) throw KiteFormatException("the $kind archive lists no entries: it is empty, or its directory is damaged")
            if (names.isEmpty()) throw KiteFormatException("$kind archive holds no image entries")
            // A RAR 4 archive lists compressed pages that it cannot decode: say so now, not with blank pages.
            if (archive is OtherComicArchive) archive.requireReadable(names.first(), kind)
            return CbzDocument(archive, names, fromSource, watched)
        }

        /**
         * "RAR" for a RAR 4 or RAR 5 archive, "7z" for a 7z archive and "TAR" for a POSIX or GNU
         * tar archive, the containers of `.cbr`, `.cb7` and `.cbt` comics, by their signatures;
         * null for any other bytes (#952). A tar signature sits at offset 257, so pass at least
         * 263 bytes.
         */
        public fun archiveKindOf(bytes: ByteArray): String? {
            fun at(offset: Int, vararg sig: Int) =
                bytes.size >= offset + sig.size && sig.indices.all { (bytes[offset + it].toInt() and 0xFF) == sig[it] }
            fun starts(vararg sig: Int) = at(0, *sig)
            return when {
                starts(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) || starts(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) -> "RAR"
                starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7z"
                at(257, 0x75, 0x73, 0x74, 0x61, 0x72) -> "TAR" // "ustar"
                else -> null
            }
        }

        /** [open], but null instead of an exception on anything unreadable. */
        public fun openOrNull(bytes: ByteArray): CbzDocument? =
            try {
                open(bytes)
            } catch (_: Exception) {
                null
            }
    }
}

/**
 * How much of an entry the size read inflates: every header that ImageDims reads, and the
 * metadata that a JPEG usually puts before its size. A header past it falls back to the whole entry.
 */
internal const val HEADER_BYTES = 128 * 1024

/** How much of a source [CbzDocument.archiveKindOf] needs: up to the tar signature at offset 257. */
private const val KIND_HEAD_BYTES = 512

/** The decoded scans a comic keeps: 64 MB, one or two large pages. */
private const val DECODED_IMAGE_BYTES = 64L * 1024 * 1024
