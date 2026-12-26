@file:OptIn(KiteRawApi::class)

package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteSolidPages
import io.github.yuroyami.kitepdf.core.KiteWatchedSource
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity
import io.github.yuroyami.kitepdf.core.withLock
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
 * 7z, TAR or LHA of images (CBR, CB7, CBT) opens the same way, through ArchiveKodec, and so does a
 * TAR in gzip, bzip2, xz or zstd. Open with [open]; the umbrella artifact's `KiteDoc` sniffs and
 * opens it too.
 */
public class CbzDocument private constructor(
    archive: ComicArchive,
    entryNames: List<String>,
    private val fromSource: Boolean,
    private val watched: KiteWatchedSource?,
    /** True while the file still arrives, which [CbzArrival] hands on. */
    arriving: Boolean = false,
) : KiteDocument, KiteSolidPages {

    /** The comic's decoded scans, kept for a page drawn again (#386). */
    private val decoded = CbzImageCache(DECODED_IMAGE_BYTES)

    /** Lightweight source keys outlive decoded scans without retaining the archive (#371). */
    private val imageIdentities = KiteImageIdentity()

    /**
     * What the comic holds now. It changes only while the file still arrives, as a whole, so that a reader on
     * another thread sees one state of it.
     */
    private inner class Content(
        val archive: ComicArchive,
        val names: List<String>,
        val pages: List<CbzPage>,
        /** False while more pages can come. */
        val complete: Boolean,
        val revision: Int,
        val failure: KiteFormatException? = null,
    ) {
        /** Optional ComicInfo.xml declarations, parsed without decoding page images. */
        val metadata: CbzMetadata? by lazilyFrom(watched) {
            // ComicInfo belongs at the ZIP root. A nested file may describe an
            // unrelated bundled archive and must not replace the book metadata.
            infoNameIn(archive)?.let { runCatching { archive.read(it)?.let { bytes -> parseComicInfo(bytes, names.size) } }.getOrNull() }
        }

        /** What ComicInfo says of single pages, which it names by their places among all pages. */
        val pageMetadata: List<CbzPageMetadata> get() = if (complete) metadata?.pages.orEmpty() else emptyList()

        val indexOf: Map<String, Int> by lazy { names.withIndex().associate { (i, name) -> name to i } }
    }

    @kotlin.concurrent.Volatile
    private var content = Content(archive, entryNames, entryNames.map { pageOf(it, archive.solid) }, !arriving, 0)

    internal val archive: ComicArchive get() = content.archive
    internal val entryNames: List<String> get() = content.names

    private fun pageOf(name: String, solid: SolidPages?): CbzPage = CbzPage(
        { content.archive.read(name) }, name, readHeader = { content.archive.readPrefix(name, HEADER_BYTES) },
        decoded = decoded, imageIdentity = imageIdentities.child(name),
        said = { content.let { now -> now.pageMetadata.firstOrNull { it.image == now.indexOf[name] } to now.metadata?.language } },
        fromSource = fromSource, watched = watched,
        solid = solid?.takeIf { name in it },
    )

    /**
     * The pages, in reading order. While the file still arrives, these are the pages that arrived, and a later
     * call can give more (see [CbzArrival]).
     */
    override val pages: List<KitePage> get() = content.pages

    override val pageCount: Int get() = content.pages.size

    /** False while the file still arrives and more pages can come. */
    override val isComplete: Boolean get() = content.complete

    override val chapterRevision: Int get() = content.revision

    override val arrivalFailure: KiteFormatException? get() = content.failure

    private val listeners = KiteLock()
    private var onChange: List<() -> Unit> = emptyList()

    override fun onRevision(listener: () -> Unit): () -> Unit {
        // A comic that is all there never changes.
        if (isComplete) return {}
        // Each registration is an object of its own, so that a listener added twice is removed once.
        val added = { listener() }
        listeners.withLock { onChange = onChange + added }
        return { listeners.withLock { onChange = onChange - added } }
    }

    /** The revision that brought each page that came after the first ones, and the one that took a page away. */
    private val arrivedAt = HashMap<String, Int>()
    private val goneAt = HashMap<String, Int>()

    override fun movedTo(location: KiteLocation, since: Int): KiteLocation {
        val now = content
        if (since >= now.revision || location.chapter != 0) return location
        val (past, gone) = listeners.withLock {
            (now.names + goneAt.keys).sortedWith(NaturalOrder).filter { (arrivedAt[it] ?: 0) <= since && (goneAt[it] ?: Int.MAX_VALUE) > since } to goneAt.keys.toSet()
        }
        val name = past.getOrNull(location.page) ?: return location
        now.indexOf[name]?.let { return KiteLocation(0, it) }
        // The page is gone. The one after it takes its place.
        val next = past.drop(location.page).firstOrNull { it !in gone }?.let(now.indexOf::get) ?: (now.names.size - 1)
        return KiteLocation(0, next.coerceAtLeast(0))
    }

    /** Takes what [archive] holds now, whose pages are [names] in their order. Only [CbzArrival] calls it, on one thread at a time. */
    internal fun arrived(archive: ComicArchive, names: List<String>, complete: Boolean, failure: KiteFormatException? = null) {
        val old = content
        val revision = old.revision + 1
        val pages = names.map { name ->
            // A page stays the same object, by which a viewer keys what it drew, unless its data is another.
            val same = old.indexOf[name]?.takeIf { old.archive.isSame(name, archive) }?.let(old.pages::get)
            same ?: pageOf(name, archive.solid).also { decoded.remove(name) }
        }
        val now = Content(archive, names, pages, complete, revision, failure)
        listeners.withLock {
            for (name in names) {
                if (name !in old.indexOf) arrivedAt[name] = revision
                goneAt.remove(name)
            }
            for (name in old.names) if (name !in now.indexOf) goneAt[name] = revision
        }
        content = now
        val told = listeners.withLock { onChange.also { if (complete) onChange = emptyList() } }
        for (listener in told) listener()
    }

    /** Whether the end of the CBZ is missing. The comic then has the pages whose data is whole, and saving it writes those. */
    override val isCutOff: Boolean get() = archive.isCutOff || arrivalFailure != null

    @KiteRawApi
    override val hasSharedPages: Boolean get() = archive.solid != null

    @KiteRawApi
    override fun isShared(index: Int): Boolean = archive.solid?.contains(entryNames[index]) == true

    @KiteRawApi
    override fun readSizes() { archive.solid?.readAllSizes() }

    @KiteRawApi
    override fun hasThumbnail(index: Int, height: Int): Boolean {
        val solid = archive.solid ?: return true
        val name = entryNames[index]
        return name !in solid || solid.thumbnail(name, height) != null || decoded.get(name) != null
    }

    @KiteRawApi
    override fun readThumbnails(height: Int, cancellation: KiteCancellation) { archive.solid?.readThumbnails(height, cancellation) }

    /** The entry that holds the metadata, whatever its letter case, or null when there is none. */
    internal val infoName: String? get() = infoNameIn(archive)

    private fun infoNameIn(archive: ComicArchive): String? = archive.names.firstOrNull { isComicInfo(it) }

    /** A tar archive made with `tar -c .` starts each name with `./`, and its root is still the root. */
    private fun isComicInfo(name: String): Boolean = name.removePrefix("./").equals("ComicInfo.xml", ignoreCase = true)

    /** Optional ComicInfo.xml declarations, parsed without decoding page images. */
    public val comicMetadata: CbzMetadata? get() = content.metadata

    override val metadata: KiteMetadata
        get() = comicMetadata?.let {
            KiteMetadata(it.title, it.writers, it.language, it.rightToLeft)
        } ?: KiteMetadata()

    /** ComicInfo page bookmarks form the navigation list, in page order. */
    override val outline: List<KiteOutlineItem>
        get() = content.pageMetadata.sortedBy { it.image }.mapNotNull { page ->
            page.bookmark?.let { KiteOutlineItem(it, page.image, target = KiteBookmark.Page(page.image)) }
        }

    /** The page that is the cover: the first one that ComicInfo marks as `FrontCover`, or page 0. */
    public val coverIndex: Int
        get() = content.pageMetadata.filter { CbzPageType.FrontCover in it.types }.minOfOrNull { it.image } ?: 0

    /**
     * An editor for this comic, whose [CbzEditor.save] gives a CBZ with the changes. The document
     * itself does not change. A CBR, CB7 or CBT is edited the same way and saved as a CBZ.
     */
    public fun edit(): CbzEditor = CbzEditor(this)

    public companion object {

        /**
         * Reads [bytes] as a comic archive: a ZIP (CBZ), or a RAR, 7z, TAR or LHA (CBR, CB7, CBT), which
         * ArchiveKodec reads. RAR reads from version 1.5 to 7, compressed and solid archives included.
         *
         * @throws KiteFormatException when the bytes are not a readable archive, the archive
         *   holds no image entries, or its pages cannot be decoded. Its `reason` says which (#1449).
         * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException when the archive is
         *   encrypted: open it with the overload that takes a password.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(bytes: ByteArray): CbzDocument = open(ComicFile(bytes), "", null)

        /**
         * [open] an encrypted comic with its [password], "" for none (#1431), and one that is split into
         * several files with [parts], which gives the other files by their names (#1432). [bytes] can then
         * be any of the files, and the comic opens from the one it starts with.
         *
         * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException when [password] is wrong, or
         *   missing.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(bytes: ByteArray, password: String, parts: KiteFileParts? = null): CbzDocument =
            open(startOf(parts) ?: ComicFile(bytes), password, parts)

        /**
         * [open] from a [KiteByteSource], holding only the archive's directory and the pages that
         * are drawn: each image is read from [source] when its page needs it, so a comic larger
         * than the heap opens (#906). The caller keeps [source] open while it uses the document,
         * and closes it after.
         *
         * @throws KiteFormatException as [open] does.
         * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException as [open] does.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(source: KiteByteSource): CbzDocument = open(ComicFile(source), "", null)

        /** [open] from a [KiteByteSource] with a [password] and [parts], as the overload over bytes does. */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(source: KiteByteSource, password: String, parts: KiteFileParts? = null): CbzDocument =
            open(startOf(parts) ?: ComicFile(source), password, parts)

        /** The file that a split comic starts with, when the caller holds another one of its files. */
        private fun startOf(parts: KiteFileParts?): ComicFile? {
            if (parts == null || parts.startName == parts.fileName) return null
            val start = parts.part(parts.startName)
                ?: throw KiteFormatException("the comic is split into several files, and ${parts.startName} is missing", KiteFailureReason.PartMissing)
            return ComicFile(start)
        }

        private fun open(file: ComicFile, password: String, parts: KiteFileParts?): CbzDocument {
            file.kind()?.let { kind ->
                return open(OtherComicArchive(file, kind, password, parts), kind, file.source != null, file.source)
            }
            val zip = file.zip(password, parts)
            zip.failure?.let { failure ->
                if (failure.reason != KiteFailureReason.Unsupported) throw failure
                throw KiteFormatException("KitePDF does not read this kind of archive (${file.size} bytes)", KiteFailureReason.Unsupported, failure)
            }
            return open(ZipComicArchive(zip), "ZIP", file.source != null, file.source)
        }

        /**
         * [open] a CBZ whose archive [zip] has listed already, so that a caller that looked into the
         * archive first does not list it again: over a network each listing is a request for every
         * page (#1057). What [zip] reads from stays open while the document is used.
         *
         * @throws KiteFormatException when the archive holds no image entries.
         * @throws io.github.yuroyami.kitepdf.core.KiteWrongPasswordException when its pages are locked,
         *   and [zip] has not the password.
         */
        @Throws(io.github.yuroyami.kitepdf.core.KiteFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(zip: ZipReader): CbzDocument = open(ZipComicArchive(zip), "ZIP", fromSource = true, watched = zip.watched)

        /** [open] from a [KiteByteSource], but null instead of an exception on anything unreadable. */
        public fun openOrNull(source: KiteByteSource): CbzDocument? =
            try {
                open(source)
            } catch (_: Exception) {
                null
            }

        /** The entries of [archive] that are pages, in reading order. */
        internal fun pageNames(archive: ComicArchive): List<String> = archive.names
            .filter { !isJunkEntry(it) }
            .filter { it.substringAfterLast('.').lowercase() in CBZ_IMAGE_EXTENSIONS }
            .sortedWith(NaturalOrder)

        /** A comic with the pages [names] that arrived so far. */
        internal fun arriving(archive: ComicArchive, names: List<String>): CbzDocument =
            CbzDocument(archive, names, fromSource = false, watched = null, arriving = true)

        private fun open(archive: ComicArchive, kind: String, fromSource: Boolean, watched: KiteWatchedSource?): CbzDocument {
            val names = pageNames(archive)
            if (archive.names.isEmpty()) throw KiteFormatException("the $kind archive lists no entries: it is empty, or its directory is damaged", KiteFailureReason.Damaged)
            if (names.isEmpty() && archive.isCutOff) throw KiteFormatException("the $kind archive is cut off before the end of its first page", KiteFailureReason.CutOff)
            if (names.isEmpty()) throw KiteFormatException("$kind archive holds no image entries", KiteFailureReason.Unsupported)
            archive.requireReadable(names)
            return CbzDocument(archive, names, fromSource, watched)
        }

        /**
         * "RAR" for a RAR archive, "7z" for a 7z archive, "TAR" for a POSIX or GNU tar archive, and
         * "LHA" for an LHA archive, the containers of `.cbr`, `.cb7` and `.cbt` comics, by their
         * signatures; null for any other bytes (#952). A tar signature sits at offset 257, so pass at
         * least 263 bytes. A TAR in gzip, bzip2, xz or zstd is "TAR" too, when [bytes] hold enough of
         * it to decompress its start, for which the whole file is always enough (#1436).
         */
        public fun archiveKindOf(bytes: ByteArray): String? = ComicFile(bytes).kind()

        /** [archiveKindOf] for a file in [source], of which it reads the start. */
        public fun archiveKindOf(source: KiteByteSource): String? = ComicFile(source).kind()

        internal fun kindBySignature(bytes: ByteArray): String? {
            fun starts(vararg sig: Int) = bytes.size >= sig.size && sig.indices.all { (bytes[it].toInt() and 0xFF) == sig[it] }
            return when {
                starts(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) || starts(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) -> "RAR"
                starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7z"
                isTar(bytes) -> "TAR"
                isLha(bytes) -> "LHA"
                else -> null
            }
        }

        /** The magic "ustar" of a POSIX or GNU header (POSIX.1-2017, pax, "ustar Interchange Format"). */
        internal fun isTar(bytes: ByteArray): Boolean = bytes.size >= 262 && "ustar".indices.all { bytes[257 + it].toInt() == "ustar"[it].code }

        /** The method of the first member at offset 2, such as `-lh5-`, after a header size that is not 0. */
        private fun isLha(bytes: ByteArray): Boolean {
            fun char(at: Int) = bytes[at].toInt().toChar()
            return bytes.size > 21 && bytes[0].toInt() != 0 && char(2) == '-' && char(3) == 'l' && (char(4) == 'h' || char(4) == 'z') && char(6) == '-'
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

/** The decoded scans a comic keeps: 64 MB, one or two large pages. */
private const val DECODED_IMAGE_BYTES = 64L * 1024 * 1024
