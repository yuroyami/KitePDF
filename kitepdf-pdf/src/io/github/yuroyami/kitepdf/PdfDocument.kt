package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.content.Operation
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.KiteOutlineItem

import io.github.yuroyami.kitepdf.core.ByteReader
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.currentThreadId
import io.github.yuroyami.kitepdf.core.render.IccProfile
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.PdfFormatException
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.font.PdfFont
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity
import io.github.yuroyami.kitepdf.crypto.Decryptor
import io.github.yuroyami.kitepdf.crypto.StandardSecurityHandler
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.Lexer
import io.github.yuroyami.kitepdf.parser.Parser
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.render.DefaultColorSpaces
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.parser.PdfFile
import io.github.yuroyami.kitepdf.parser.PdfRepair
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.parser.Token
import io.github.yuroyami.kitepdf.parser.XrefEntry
import io.github.yuroyami.kitepdf.parser.XrefParser
import io.github.yuroyami.kitepdf.writer.PdfEditor

/**
 * A loaded PDF document. Construct with [open].
 *
 * ```
 * val doc = PdfDocument.open(bytes)                        // unencrypted
 * val doc = PdfDocument.open(bytes, "secret".encodeToByteArray())
 *
 * println("${doc.pageCount} pages, PDF ${doc.version}")
 * println(doc.pages[0].extractText())
 *
 * // Editing returns a writer; the document itself is immutable.
 * val editor = doc.edit()
 * editor.setInfo(title = "Reviewed")
 * val updated: ByteArray = editor.saveIncremental()
 * ```
 *
 * Holds the raw byte buffer, or the [io.github.yuroyami.kitepdf.core.KiteByteSource]
 * it was opened from, plus the xref table; pages and indirect objects are
 * resolved lazily and cached.
 *
 * Thread-safe for concurrent reads and rendering after construction:
 * object resolution parses from per-call readers and synchronizes only its
 * caches, so multiple threads may render pages of the same document,
 * including the same page, simultaneously.
 */
public class PdfDocument private constructor(
    private val headerVersion: String,
    private val file: PdfFile,
    entries: Map<Long, XrefEntry>,
    @property:KiteRawApi public val trailer: PdfDictionary,
    private val security: StandardSecurityHandler?,
    isRepaired: Boolean = false,
) : IndirectResolver, KiteDocument {

    /**
     * The version of PDF that the document conforms to, such as `1.7`: the header's, or the
     * catalog's `/Version` when that one is later, as an incremental update states it because it
     * cannot change the header (ISO 32000-1, 7.5.2 and 7.7.2, Table 28; #1168). A file with no
     * readable header counts as `1.4`.
     */
    public val version: String by file.lazily {
        val stated = runCatching { (catalog["Version"]?.resolve(this) as? PdfName)?.value }.getOrNull()
            ?.let(::versionNumber) ?: return@lazily headerVersion
        if (isLaterVersion(stated, headerVersion)) stated else headerVersion
    }

    /**
     * Where each object of the file lies (ISO 32000-1, 7.5.4 and 7.5.8). When an object is not
     * where its entry says, the entries that are wrong are replaced once, by a scan of the file (#1169).
     */
    @KiteRawApi
    public val xref: Map<Long, XrefEntry> get() = table

    /** How many reads the document's source has failed; see [PdfFile.failedReads]. */
    internal val failedReads: Int get() = file.failedReads

    /** [PdfFile.lazily], for the pages. */
    internal fun <T> lazily(initializer: () -> T): Lazy<T> = file.lazily(initializer)

    /** The value of [xref]. A repair replaces the map whole, so a thread that reads it sees one or the other. */
    @kotlin.concurrent.Volatile
    private var table: Map<Long, XrefEntry> = entries

    /**
     * True when a byte scan rebuilt [xref], or corrected it, because the file's own table was broken.
     * An incremental save then appends a table of its own instead of naming the broken one (#586).
     */
    @kotlin.concurrent.Volatile
    internal var isRepaired: Boolean = isRepaired
        private set

    /**
     * A copy of the document's bytes. Mutating it cannot affect this
     * document; for zero-copy access use [rawBytes]. A document opened from a
     * [io.github.yuroyami.kitepdf.core.KiteByteSource] reads the whole source
     * into it on each call, and one larger than an array holds throws
     * [UnsupportedOperationException].
     */
    public val bytes: ByteArray get() = file.array?.copyOf() ?: file.bytes()

    /**
     * The live backing array, zero-copy. Mutating it corrupts lazy object
     * resolution, which is why touching it takes the [KiteRawApi] opt-in.
     * A document opened from a [io.github.yuroyami.kitepdf.core.KiteByteSource]
     * has no backing array, so each call reads the whole source into a new one,
     * and one larger than an array holds throws [UnsupportedOperationException].
     */
    @property:KiteRawApi
    public val rawBytes: ByteArray get() = file.bytes()

    /** True if the document is encrypted. */
    public val isEncrypted: Boolean get() = security != null

    /** True if [open] found a working password for an encrypted doc. */
    public val isAuthenticated: Boolean get() = security?.isAuthenticated ?: true

    init {
        security?.references = this
    }

    /** The security handler, for the write path ([PdfEditor] re-encrypts staged objects). */
    internal val securityHandler: StandardSecurityHandler? get() = security

    /**
     * Guards the resolution caches ([objectCache], [objStreamCache],
     * [activelyResolving]) and the decoded-image cache. Parsing itself runs
     * OUTSIDE the lock on per-call [ByteReader]s, so concurrent page renders
     * proceed in parallel; on a race the first non-null write wins.
     */
    private val lock = KiteLock()
    private val objectCache = LinkedHashMap<Long, PdfObject?>()

    /**
     * The bytes of the streams [objectCache] holds. Each holds its own copy of its body, so past
     * [OBJECT_STREAM_BYTES] the streams resolved first leave, and resolve again from the file when
     * asked; dictionaries and arrays are small and stay (#820).
     */
    private var cachedStreamBytes = 0L

    /** The numbers of the streams that count in [cachedStreamBytes], in the order they were resolved. */
    private val cachedStreams = ArrayDeque<Long>()

    /** [cachedStreamBytes], for a test. */
    internal val heldStreamBytes: Long get() = lock.withLock { cachedStreamBytes }

    /** How many cached objects [trimStreams] has looked at, for a test. */
    internal var trimSteps = 0
        private set

    /**
     * Under [lock]: drops the streams resolved first until those cached fit [budget]. It looks at
     * streams alone, since a tagged document has tens of thousands of dictionaries here (#1061).
     */
    private fun trimStreams(budget: Long) {
        while (cachedStreamBytes > budget) {
            val number = cachedStreams.removeFirstOrNull() ?: return
            trimSteps++
            val stream = objectCache.remove(number) as? PdfStream ?: continue
            cachedStreamBytes -= stream.rawBytes.size
        }
    }

    /**
     * Frees the stream objects this document has resolved, each of which holds a copy of its
     * bytes, for example when the app runs low on memory. A stream resolves again from the file
     * when it is next read (#820).
     */
    public fun dropObjectCache() {
        lock.withLock { trimStreams(0L) }
    }

    /** The pages that keep their decoded content or text, the one used last at the end (#819). */
    private val pagesWithCaches = ArrayList<PdfPage>()

    /** How many pages keep their content or text now, for a test. */
    internal val pagesHoldingCaches: Int get() = lock.withLock { pagesWithCaches.size }

    /** About how many bytes those pages keep, for a test. */
    internal val pageCacheBytes: Long get() = lock.withLock { pagesWithCaches.sumOf { it.cachedBytes() } }

    /**
     * Notes that [page] keeps its decoded content or its text now. Past [PAGES_WITH_CACHES] pages or
     * [PAGE_CACHE_BYTES] bytes, those used longest ago drop them, but never [page] itself, so a search or a reader that stops on each page of a
     * long document holds a few pages' text, not every page's.
     */
    internal fun pageCachesFilled(page: PdfPage) {
        val dropped = lock.withLock {
            pagesWithCaches.remove(page)
            pagesWithCaches.add(page)
            var bytes = pagesWithCaches.sumOf { it.cachedBytes() }
            var gone = 0
            while (gone < pagesWithCaches.lastIndex && (pagesWithCaches.size - gone > PAGES_WITH_CACHES || bytes > PAGE_CACHE_BYTES)) {
                bytes -= pagesWithCaches[gone++].cachedBytes()
            }
            pagesWithCaches.subList(0, gone).let { out -> out.toList().also { out.clear() } }
        }
        for (old in dropped) old.dropCaches()
    }

    /**
     * Frees the decoded content, the structured text and the reading order that the pages of this
     * document keep, for example when the app runs low on memory. A page reads them again when
     * next asked (#819).
     */
    public fun dropPageCaches() {
        val held = lock.withLock { pagesWithCaches.toList().also { pagesWithCaches.clear() } }
        for (page in held) page.dropCaches()
    }
    private val objStreamCache = HashMap<Long, ObjectStream>()

    /** True once a wrong index of an object stream was reported, which a file has for many objects at once (#1160). */
    @kotlin.concurrent.Volatile
    private var wrongIndexReported = false

    /** The document catalog (/Root in the trailer): a raw dictionary, which takes the [KiteRawApi] opt-in. */
    @property:KiteRawApi
    public val catalog: PdfDictionary by file.lazily {
        val rootRef = trailer.getRef("Root")
            ?: throw PdfFormatException("Trailer has no /Root reference")
        resolve(rootRef) as? PdfDictionary
            ?: throw PdfFormatException("/Root did not resolve to a dictionary")
    }

    /**
     * Document /Info dictionary (title, author, dates, …). Returns an empty
     * info object if the trailer has no /Info or it doesn't resolve.
     */
    public val info: PdfDocumentInfo by file.lazily {
        val raw = trailer["Info"] ?: return@lazily PdfDocumentInfo()
        val dict = when (raw) {
            is PdfReference -> resolve(raw) as? PdfDictionary
            is PdfDictionary -> raw
            else -> null
        } ?: return@lazily PdfDocumentInfo()
        PdfDocumentInfo.parse(dict, this)
    }

    /**
     * Document permissions (ISO 32000-1 §7.6.3.2 Table 22). Always allow-all
     * for unencrypted documents; reflects the `/P` bit-flags from the security
     * handler otherwise.
     */
    public val permissions: PdfPermissions by file.lazily {
        PdfPermissions.from(security)
    }

    /**
     * Raw XMP metadata packet as a UTF-8 string, or `null` if the catalog has
     * no `/Metadata` stream (or it doesn't resolve to one).
     */
    public val xmpMetadataXml: String? by file.lazily {
        val raw = catalog["Metadata"] ?: return@lazily null
        val stream = when (raw) {
            is PdfReference -> resolve(raw) as? PdfStream
            is PdfStream -> raw
            else -> null
        } ?: return@lazily null
        // The metadata stream is optional (ISO 32000-1, 14.3.2), so one that does not decode reads as
        // no XMP, and metadata falls back to /Info; it threw from every read of metadata (#801).
        val bytes = try {
            io.github.yuroyami.kitepdf.core.filters.FilterChain.decode(stream)
        } catch (e: Exception) {
            kiteWarn { "metadata: the /Metadata stream cannot be decoded: ${e.message}" }
            return@lazily null
        }
        // XMP packets are UTF-8. Skip a leading BOM if present.
        val start = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) 3 else 0
        bytes.decodeToString(start)
    }

    /**
     * Parsed XMP metadata. Extracts the common Dublin Core / Adobe PDF /
     * XMP-basic properties. Falls back to the trailer `/Info` dict when XMP
     * is absent. Call [info] explicitly if you need both views.
     */
    public val xmp: PdfXmpMetadata? by file.lazily {
        xmpMetadataXml?.let { PdfXmpMetadata.parse(it) }
    }

    /**
     * All pages in document order, from the catalog's /Pages tree.
     *
     * The list is built on first use. For a document opened from a
     * [io.github.yuroyami.kitepdf.core.KiteByteSource] it takes its size from the `/Count` of the
     * tree and reads each page when that one is first asked for, so page 1 over a network does not
     * wait for the object of every page (#1058). Going through the list, or asking where a
     * destination leads, still reads the whole tree. The size stays the declared one all the same,
     * so an index that a caller took from it stays good: a slot past the pages of the tree is a
     * blank page, as in a viewer that already laid the slots out (#329).
     */
    override val pages: List<PdfPage> get() = countedPages ?: allPages

    /** Every page that the page tree holds, from a walk of the whole tree, which also makes [pageRefToIndex]. */
    private val allPages: List<PdfPage> by file.lazily {
        val since = failedReads
        buildPageList().also { if (failedReads == since) pagesInitialized = true }
    }

    /**
     * The pages of a source by the declared count, or null for a file in memory and for a count that
     * cannot be true. One that is lower than the number of kids, which only empty nodes could
     * explain, would hide pages for good, so the walk of the tree decides there.
     */
    private val countedPages: CountedPages? by file.lazily {
        if (!file.streamsOnDemand) return@lazily null
        val kids = catalog.getDict("Pages", this)?.getArray("Kids", this)?.size ?: 0
        declaredPageCount?.takeIf { it > 0 && it >= kids }?.let(::CountedPages)
    }

    /** Set inside the [allPages] initializer so [pageCount] and [countedPages] know that the walk is done. */
    @kotlin.concurrent.Volatile
    private var pagesInitialized = false

    /**
     * Number of pages. Before [pages] materializes this reads the root
     * `/Pages /Count`, so a 10,000-page document answers a UI badge
     * without constructing 10,000 page objects. Once [pages] exists its size
     * is authoritative.
     *
     * A damaged file can declare a count its page tree does not hold. A missing
     * or negative `/Count`, or one larger than the number of objects in the
     * file, falls through to the tree walk. Any other declared count is
     * trusted until [pages] exists, so use [pageCountIn] for the exact count.
     */
    override val pageCount: Int
        get() = countedPages?.size ?: if (pagesInitialized) allPages.size else declaredCountOrWalk()

    private fun declaredCountOrWalk(): Int {
        val declared = runCatching {
            catalog.getDict("Pages", this)?.getInt("Count", this)?.toInt()
        }.getOrNull()
        // Every page is an object of its own, so a count above the object count cannot be true.
        return if (declared != null && declared >= 0 && declared <= xref.size) declared else allPages.size
    }

    /**
     * The pages the page tree really holds. `/Count` is the number of leaves under a page
     * tree node (ISO 32000-1, 7.7.3.2), and a damaged file can declare more or fewer than
     * it has, so the leaves decide. A viewer that trusted a larger count read past the end
     * of [pages] (#329). The list of a source gives a blank page there instead, so its count
     * needs no walk (#1058).
     */
    override fun pageCountIn(chapter: Int): Int = if (chapter == 0) pages.size else 0

    /**
     * The `/Count` of the root page tree node when it is possible, else null. Read once: the
     * viewer asks [isChapterReady] often.
     */
    private val declaredPageCount: Int? by file.lazily {
        runCatching { catalog.getDict("Pages", this)?.getInt("Count", this)?.toInt() }.getOrNull()
            ?.takeIf { it >= 0 && it <= xref.size }
    }

    /**
     * True while the page list of a large document is not built. Then its one chapter is not
     * ready, so a viewer shows a placeholder and builds the list off the main thread with
     * [prepareChapter], instead of building thousands of page objects in its first frame (#387).
     * A document whose `/Count` is small, missing or impossible builds its list on first use,
     * unless it reads from a source: a read may wait for a network, whatever the count (#1062).
     */
    private fun pageListDeferred(): Boolean =
        !pagesInitialized && countedPages == null && (file.streamsOnDemand || (declaredPageCount ?: 0) > DEFERRED_PAGE_LIST_ABOVE)

    override fun isChapterReady(chapter: Int): Boolean = chapter != 0 || !pageListDeferred()

    /** Builds the page list, which is the layout of the one chapter of a PDF. */
    override fun prepareChapter(chapter: Int) {
        if (chapter != 0) return
        // A box may be an object of its own (ISO 32000-1, 7.3.10), so a source reads each here, off the main thread.
        if (file.streamsOnDemand) for (page in pages) runCatching { page.displayBox } else pages
    }

    override val isComplete: Boolean get() = !pageListDeferred()

    /**
     * Each widget annotation's field, and the widget's place among the field's widgets, by the
     * widget's object reference. A tap finds its widget here instead of by rectangle (#359).
     */
    internal val widgetOwners: Map<PdfReference, Pair<PdfFormField, Int>> by file.lazily {
        val owners = HashMap<PdfReference, Pair<PdfFormField, Int>>()
        for (field in formFields) {
            field.widgets.forEachIndexed { index, widget ->
                widget.reference?.let { owners.getOrPut(it) { field to index } }
            }
        }
        owners
    }

    /** Indirect-object-number → zero-based page index. Built alongside [allPages].
     *  Written only inside the synchronized [allPages] lazy, a map of its own for each walk, so
     *  a walk that a failed read cut short leaves no index behind; readers touch [allPages]
     *  first, so the map is complete and immutable by the time anyone reads it. */
    @kotlin.concurrent.Volatile
    private var pageRefToIndex: Map<Long, Int> = emptyMap()

    /**
     * Decoded image XObjects keyed by object number: a logo stamped 40
     * times or a background shared by every page decodes once per document.
     * An /ImageMask stencil enters it once for each colour it is painted in. It holds at
     * most [imageCacheBudgetBytes], and its order runs from the image used
     * least recently to the one used most recently.
     */
    private val decodedImageCache = LinkedHashMap<ImageKey, KiteImageData>()

    /**
     * An image XObject and its [variant]: the default colour spaces it was decoded under when they
     * replace its own, since ISO 32000-1, 8.6.5.6 substitutes per resource dictionary (#803), or the
     * fill colour a stencil is painted in. Null for an image that is the same everywhere.
     */
    private data class ImageKey(val objectNumber: Long, val variant: String?)

    /** Image keys survive decoded-cache eviction without keeping this document or its bytes (#371). */
    private val imageIdentities = KiteImageIdentity()

    /** The bytes that the images in [decodedImageCache] hold. */
    internal var decodedImageBytes = 0L
        private set

    /**
     * The most bytes of decoded images that this document keeps, so that an image
     * drawn again, on another page or at another zoom, does not decode again. The
     * image used least recently leaves first, and an image larger than the whole
     * budget is not kept, so it decodes again on every render, except between the
     * renders that share a [keepLargeImage]. The default is
     * [DEFAULT_IMAGE_CACHE_BUDGET_BYTES]; 0 keeps no image. Lower it for a small heap,
     * and call [dropDecodedImageCache] when the app runs low on memory.
     */
    public var imageCacheBudgetBytes: Long = DEFAULT_IMAGE_CACHE_BUDGET_BYTES
        set(value) {
            lock.withLock {
                field = value.coerceAtLeast(0L)
                trimImageCache()
            }
        }

    /** Test hook: actual image decodes performed by the renderer. */
    internal var imageDecodeCount = 0
        private set

    /** How many [keepLargeImage] calls are open. */
    private var largeImageHolds = 0

    /** The image over the budget that was decoded last, while [largeImageHolds] is not 0. */
    private var largeImage: Pair<ImageKey, KiteImageData>? = null

    /**
     * Keeps the image over [imageCacheBudgetBytes] that a page drew last until the returned handle
     * closes, so that several renders of one page, such as the tiles of a deep zoom, decode a large
     * scan once and not once each (#1049). One image is in memory during each of those renders
     * anyway, so the peak does not grow. Close the handle after the last render; closing it twice is safe.
     */
    public fun keepLargeImage(): AutoCloseable {
        lock.withLock { largeImageHolds++ }
        var open = true
        return AutoCloseable {
            lock.withLock {
                if (open) {
                    open = false
                    if (--largeImageHolds == 0) largeImage = null
                }
            }
        }
    }

    internal fun cachedImage(objectNumber: Long, variant: String? = null): KiteImageData? = lock.withLock {
        // Put the image back at the end, as the one used most recently.
        val key = ImageKey(objectNumber, variant)
        decodedImageCache.remove(key)?.also { decodedImageCache[key] = it } ?: largeImage?.takeIf { it.first == key }?.second
    }

    /**
     * The identity of image XObject [objectNumber] for this document. A converted bitmap of the
     * image outlives its decoded samples under it (#371, #465).
     */
    internal fun imageIdentity(objectNumber: Long): KiteImageIdentity = imageIdentities.child(objectNumber.toString())

    /** The identity of an inline image whose pixels follow from its bytes alone, [key] naming them (#465). */
    internal fun inlineImageIdentity(key: String): KiteImageIdentity = imageIdentities.child("inline").child(key)

    /** First writer wins; racing decoders converge on one instance. */
    internal fun cacheImage(objectNumber: Long, variant: String? = null, decode: () -> KiteImageData): KiteImageData {
        val since = failedReads
        val image = decode()
        // Without the identity too, under which a canvas keeps the converted bitmap (#1053).
        return if (failedReads != since) image else keepImage(objectNumber, image, variant)
    }

    private fun keepImage(objectNumber: Long, image: KiteImageData, variant: String?): KiteImageData = lock.withLock {
        val key = ImageKey(objectNumber, variant)
        decodedImageCache[key]?.let { return@withLock it }
        // Only images whose pixels are independent of the drawing state enter here, or whose [variant]
        // names the state they depend on. Each variant has an identity of its own.
        val identity = imageIdentity(objectNumber)
        val identified = image.withIdentity(if (variant == null) identity else identity.child("variant").child(variant))
        val bytes = identified.retainedBytes()
        if (bytes > imageCacheBudgetBytes) {
            if (largeImageHolds > 0) largeImage = key to identified
            return@withLock identified
        }
        decodedImageCache[key] = identified
        decodedImageBytes += bytes
        trimImageCache()
        identified
    }

    /** Removes the images used least recently until the cache fits its budget. Call it with [lock] held. */
    private fun trimImageCache() {
        val images = decodedImageCache.values.iterator()
        while (decodedImageBytes > imageCacheBudgetBytes && images.hasNext()) {
            decodedImageBytes -= images.next().retainedBytes()
            images.remove()
        }
    }

    internal fun countImageDecode() {
        lock.withLock { imageDecodeCount++ }
    }

    /**
     * Drops the decoded images, page operations, fonts and colour profiles this document keeps, as the
     * app that opened it does once it lets it go (#887). A page read after it decodes again. Safe to call twice.
     */
    override fun close() {
        lock.withLock { iccProfiles.clear() }
        dropDecodedImageCache()
        dropOperationCache()
        dropFontCache()
        dropObjectCache()
        dropPageCaches()
    }

    /**
     * Frees every decoded image that this document keeps, for example when the app
     * runs low on memory. An image decodes again when it is next drawn.
     */
    public fun dropDecodedImageCache() {
        lock.withLock {
            decodedImageCache.clear()
            decodedImageBytes = 0L
            largeImage = null
        }
    }

    /**
     * Parsed content, keyed by the object number of the page, form or Type 3 glyph
     * that holds it, in order from the content used least recently (#118).
     */
    private val operationCache = LinkedHashMap<Long, CachedOperations>()

    private class CachedOperations(val operations: List<Operation>, val bytes: Long)

    /** The estimated bytes of the operations in [operationCache]. */
    internal var cachedOperationBytes = 0L
        private set

    /** Test hook: content streams parsed through [operations]. */
    internal var operationParseCount = 0
        private set

    /**
     * The most bytes of parsed content that this document keeps, so that a page drawn
     * again, at another zoom or after a scroll back, does not parse its content again,
     * and a form drawn many times parses once. A dense page of 100,000 operators takes
     * about 12 MB. The content used least recently leaves first, and content larger
     * than the whole budget is not kept. The default is
     * [DEFAULT_OPERATION_CACHE_BUDGET_BYTES]; 0 keeps none. Lower it for a small heap,
     * and call [dropOperationCache] when the app runs low on memory.
     */
    public var operationCacheBudgetBytes: Long = DEFAULT_OPERATION_CACHE_BUDGET_BYTES
        set(value) {
            lock.withLock {
                field = value.coerceAtLeast(0L)
                trimOperationCache()
            }
        }

    /**
     * Page content longer than this, decoded, is drawn as it is parsed and never kept as a list
     * (#978). Its list would take about 16 bytes for each byte, the default budget of the
     * operation cache for 1 MiB, so it could not be kept anyway. Tests lower or raise it.
     */
    internal var streamedContentBytes: Int = 1 shl 20

    /** The cached operations of object [objectNumber], or null on a miss, which parses nothing. */
    internal fun cachedOperations(objectNumber: Long): List<Operation>? = lock.withLock {
        operationCache.remove(objectNumber)?.let { hit ->
            operationCache[objectNumber] = hit
            hit.operations
        }
    }

    /**
     * The operations of the content that object [objectNumber] holds. On a miss, [parse]
     * makes them outside the lock, and the first result stored wins.
     */
    internal fun operations(objectNumber: Long, parse: () -> List<Operation>): List<Operation> {
        val since = failedReads
        lock.withLock {
            operationCache.remove(objectNumber)?.let { hit ->
                // Put it back at the end, as the content used most recently.
                operationCache[objectNumber] = hit
                return hit.operations
            }
        }
        val parsed = parse()
        val bytes = ContentStreamParser.retainedBytes(parsed)
        return lock.withLock {
            operationParseCount++
            operationCache[objectNumber]?.let { return@withLock it.operations }
            if (bytes <= operationCacheBudgetBytes && failedReads == since) {
                operationCache[objectNumber] = CachedOperations(parsed, bytes)
                cachedOperationBytes += bytes
                trimOperationCache()
            }
            parsed
        }
    }

    /** Removes the content used least recently until the cache fits its budget. Call it with [lock] held. */
    private fun trimOperationCache() {
        val entries = operationCache.values.iterator()
        while (cachedOperationBytes > operationCacheBudgetBytes && entries.hasNext()) {
            cachedOperationBytes -= entries.next().bytes
            entries.remove()
        }
    }

    /**
     * Frees the parsed content that this document keeps, for example when the app runs
     * low on memory. A page parses again when it is next drawn.
     */
    public fun dropOperationCache() {
        lock.withLock {
            operationCache.clear()
            cachedOperationBytes = 0L
        }
    }

    /**
     * Parsed fonts, keyed by the object number of the font dictionary, in order from the
     * font used least recently (#383).
     */
    private val fontCache = LinkedHashMap<Long, PdfFont>()

    /** The estimated bytes of the fonts in [fontCache]. */
    internal var cachedFontBytes = 0L
        private set

    /** Test hook: fonts built through [font]. */
    internal var fontParseCount = 0
        private set

    /**
     * The most bytes of parsed fonts that this document keeps, so that a page drawn again, a
     * thumbnail or a text extraction does not parse its fonts again. A font counts as about
     * twice its embedded program, so a 10 MB CJK font takes about 20 MB. The font used least
     * recently leaves first, and a font larger than the whole budget is not kept. The default
     * is [DEFAULT_FONT_CACHE_BUDGET_BYTES]; 0 keeps none. Lower it for a small heap, and call
     * [dropFontCache] when the app runs low on memory.
     */
    public var fontCacheBudgetBytes: Long = DEFAULT_FONT_CACHE_BUDGET_BYTES
        set(value) {
            lock.withLock {
                field = value.coerceAtLeast(0L)
                trimFontCache()
            }
        }

    /**
     * The font of the dictionary that object [objectNumber] holds. On a miss, [build] makes it
     * outside the lock, and the first font stored wins.
     */
    internal fun font(objectNumber: Long, build: () -> PdfFont): PdfFont {
        val since = failedReads
        lock.withLock {
            fontCache.remove(objectNumber)?.let { hit ->
                // Put it back at the end, as the font used most recently.
                fontCache[objectNumber] = hit
                return hit
            }
        }
        val built = build()
        val bytes = built.retainedBytes
        return lock.withLock {
            fontParseCount++
            fontCache[objectNumber]?.let { return@withLock it }
            if (bytes <= fontCacheBudgetBytes && failedReads == since) {
                fontCache[objectNumber] = built
                cachedFontBytes += bytes
                trimFontCache()
            }
            built
        }
    }

    /** Removes the fonts used least recently until the cache fits its budget. Call it with [lock] held. */
    private fun trimFontCache() {
        val fonts = fontCache.values.iterator()
        while (cachedFontBytes > fontCacheBudgetBytes && fonts.hasNext()) {
            cachedFontBytes -= fonts.next().retainedBytes
            fonts.remove()
        }
    }

    /**
     * Frees the parsed fonts that this document keeps, for example when the app runs low on
     * memory. A font parses again when a page that uses it is next drawn.
     */
    public fun dropFontCache() {
        lock.withLock {
            fontCache.clear()
            cachedFontBytes = 0L
        }
    }

    /** The ICC profiles read last, by the object number of their stream, null for one that cannot be read. */
    private val iccProfiles = LinkedHashMap<Long, IccProfile?>()

    /** Test hook: ICC profiles read through [iccProfile]. */
    internal var iccProfileReadCount = 0
        private set

    /**
     * The profile of the stream that [ref] names, read once for the document, as its fonts are
     * (#383), so 200 forms that name one press profile do not inflate it 200 times (#1051).
     */
    override fun iccProfile(ref: PdfReference, read: () -> IccProfile?): IccProfile? {
        val key = ref.objectNumber
        lock.withLock { if (key in iccProfiles) return iccProfiles.remove(key).also { iccProfiles[key] = it } }
        val since = failedReads
        val profile = read()
        lock.withLock {
            iccProfileReadCount++
            // A read of the source that failed can work the next time (#1053).
            if (failedReads == since) {
                iccProfiles[key] = profile
                if (iccProfiles.size > KEPT_ICC_PROFILES) iccProfiles.remove(iccProfiles.keys.first())
            }
        }
        return profile
    }

    /**
     * Parsed `/PageLabels` number tree, or empty if the catalog doesn't have
     * one. Drives [PdfPage.label].
     */
    internal val pageLabels: PageLabelTree by file.lazily {
        val labels = catalog.getDict("PageLabels", this) ?: return@lazily PageLabelTree.EMPTY
        PageLabelTree.parse(labels, this)
    }

    /**
     * Named-destination catalog (`/Dests` legacy dict + `/Names /Dests` name
     * tree). Used by [resolveDestination].
     */
    private val destCatalog: DestinationCatalog by file.lazily {
        DestinationCatalog.build(catalog, this)
    }

    /**
     * The PDF bookmark tree, with every `/Outlines` field intact (destination,
     * colour, style, open/closed). Top-level entries come from the catalog
     * `/Outlines /First` chain; empty when the document has no bookmarks.
     *
     * For the format-neutral tree a viewer navigates by, with destinations
     * already resolved to page indices, use [outline] instead.
     */
    public val bookmarks: List<PdfOutline> by file.lazily {
        PdfOutline.buildTree(catalog, this)
    }

    @Deprecated("Renamed to bookmarks, to stop it reading as a plural of the neutral `outline`", ReplaceWith("bookmarks"))
    public val outlines: List<PdfOutline> get() = bookmarks

    /**
     * Format-neutral metadata for [KiteDocument] viewers: `/Info` values,
     * falling back to XMP where `/Info` is silent, plus the catalog `/Lang`.
     */
    override val metadata: KiteMetadata by file.lazily {
        KiteMetadata(
            title = info.title ?: xmp?.title,
            authors = info.author?.let { listOf(it) } ?: xmp?.authors ?: emptyList(),
            language = language,
            rightToLeft = viewerPreferences.direction == PdfViewerPreferences.ReadingDirection.RightToLeft,
        )
    }

    /**
     * Format-neutral outline for [KiteDocument] viewers: [bookmarks] with each
     * destination resolved to a zero-based page index (null when unresolvable).
     */
    override val outline: List<KiteOutlineItem> by file.lazily {
        fun map(nodes: List<PdfOutline>, depth: Int): List<KiteOutlineItem> =
            if (depth > 64) emptyList()
            else nodes.map { node ->
                val place = resolveDestination(node.rawDestination)
                val page = place?.pageIndex
                KiteOutlineItem(
                    title = node.title,
                    pageIndex = page,
                    children = map(node.children, depth + 1),
                    target = null,
                    targetY = { page?.let(pages::getOrNull)?.let(place::topOn) },
                )
            }
        map(bookmarks, 0)
    }

    /** Initial UI panel hint (`/PageMode`). [PageMode.UseNone] when absent. */
    public val pageMode: PageMode get() = PageMode.fromName(catalog.getName("PageMode", this))

    /** Initial page-layout hint (`/PageLayout`). [PageLayout.SinglePage] when absent. */
    public val pageLayout: PageLayout get() = PageLayout.fromName(catalog.getName("PageLayout", this))

    /**
     * Viewer-preferences hints (`/ViewerPreferences`). Returns
     * [PdfViewerPreferences.DEFAULT] when the catalog doesn't carry the dict.
     */
    public val viewerPreferences: PdfViewerPreferences by file.lazily {
        val dict = catalog.getDict("ViewerPreferences", this) ?: return@lazily PdfViewerPreferences.DEFAULT
        PdfViewerPreferences.parse(dict, this)
    }

    /**
     * Article threads (`/Threads`). Each thread is a reading-order sequence
     * of bead rectangles on pages. Readers use them to jump between columns
     * in a multi-column layout. Empty list when the catalog has no /Threads.
     */
    public val articleThreads: List<PdfArticleThread> by file.lazily {
        allPages  // touch to populate pageRefToIndex
        PdfArticleThread.parseAll(catalog, this, pageRefToIndex)
    }

    /** [address], a link of this document, seen from the base address of the catalog, `/URI /Base`, when it has one (#1162). */
    internal fun webAddress(address: String): String {
        val base = missingAsNull { catalog.getDict("URI", this)?.getText("Base", this) } ?: return address
        return UriReference.resolve(address, base)
    }

    /** Document language tag (BCP 47), e.g. "en-US", "fr-CA". `null` when /Lang is absent. */
    public val language: String? get() = catalog.getText("Lang", this)

    /** The logical structure of a tagged PDF, its root elements in logical order, or null without one (#208). */
    internal val structureElements: List<io.github.yuroyami.kitepdf.text.StructElement>? by file.lazily {
        io.github.yuroyami.kitepdf.text.StructureTree.parse(this)
    }

    /**
     * The tag tree of a tagged PDF (ISO 32000-1, 14.7.2): its root structure elements in logical
     * order, each with its type, its replacement and alternate text, its language and its kids,
     * or null when the document has no structure tree (#640). A kid that is marked content names
     * its page and its marked-content id. [PdfPage.readingOrder] flattens the same tree.
     */
    public val structureTree: List<PdfStructElement>? by file.lazily {
        allPages // fills pageRefToIndex
        structureElements?.map { PdfStructElement.of(it, pageRefToIndex) }
    }

    /**
     * The catalog's `/OpenAction`, run when the document opens (ISO 32000-1
     * §12.6.2). Null when the document defines none.
     *
     * The entry may be an action or a destination. A destination is reported as
     * a [PdfAction.GoTo] carrying it, so a caller handles one type either way.
     */
    public val openAction: PdfAction? by file.lazily {
        when (val entry = catalog["OpenAction"]?.resolve(this)) {
            null -> null
            is PdfDictionary -> PdfAction.parse(entry, this)
            // An array or a name here is a destination, not an action (§12.3.2.2).
            else -> PdfAction.GoTo(destination = entry, raw = PdfDictionary(emptyMap()))
        }
    }

    /**
     * The scripts of the catalog's `/AA` dictionary: the five document triggers
     * of ISO 32000-1 §12.6.3, Table 197. Null when the catalog has no `/AA`.
     */
    public val additionalActions: PdfDocumentActions? by file.lazily {
        PdfDocumentActions.parse(catalog, this)
    }

    /**
     * Document-level JavaScript scripts from `/Names /JavaScript`. Map keys
     * are the script names; values are the JS source. Empty when none.
     */
    public val documentJavaScripts: Map<String, String> by file.lazily {
        val names = catalog.getDict("Names", this) ?: return@lazily emptyMap()
        val jsTree = names.getDict("JavaScript", this) ?: return@lazily emptyMap()
        val entries = io.github.yuroyami.kitepdf.parser.NameTreeWalker.collect(jsTree, this)
        val out = LinkedHashMap<String, String>()
        for ((name, value) in entries) {
            val dict = when (value) {
                is PdfReference -> resolve(value) as? PdfDictionary
                is PdfDictionary -> value
                else -> null
            } ?: continue
            val action = PdfAction.parse(dict, this)
            if (action is PdfAction.JavaScript) out[name] = action.script
        }
        out
    }

    /** Whether [stream] is still ciphertext, because the document was opened without its password (#1149). */
    internal fun isLocked(stream: PdfStream): Boolean = security?.locks(stream.dict) == true

    /**
     * Embedded file attachments. These are typically the document author's
     * supplementary files: source artwork, datasets, XML schemas, etc.
     * Empty list when the document has no /EmbeddedFiles name tree. A file that is only on a page, as
     * a file attachment annotation, is not here: see [pageAttachments].
     */
    public val attachments: List<PdfAttachment> by file.lazily {
        PdfAttachment.parseAll(catalog, this)
    }

    /**
     * The files of the file attachment annotations, the paper clips, of all pages in page order (ISO
     * 32000-1, 12.5.6.15). It reads the annotations of every page, so call it off the main thread for a
     * long document; [PdfAnnotation.attachment] gives the file of one annotation.
     */
    public fun pageAttachments(): List<PdfAttachment> = pages.flatMap { page -> page.annotations.mapNotNull { it.attachment } }

    /**
     * Tagged-PDF accessibility metadata. `null` when the document has no
     * `/MarkInfo` dict, which means it is not tagged.
     */
    public val markInfo: PdfMarkInfo? by file.lazily {
        PdfMarkInfo.parse(catalog.getDict("MarkInfo", this), this)
    }

    /**
     * The layer states that rendering and text extraction follow (#938): [optionalContent], the
     * document's default configuration, until a host sets others, built from it with
     * [PdfOptionalContent.withVisible], [PdfOptionalContent.withConfiguration] or
     * [PdfOptionalContent.forEvent]. A content stream, an XObject and an annotation on a group that
     * is off neither draw nor give text. Setting it to null goes back to the defaults. Pages drawn
     * before the change keep what they drew; a viewer draws them again.
     */
    public var layers: PdfOptionalContent?
        get() = layerOverride ?: optionalContent
        set(value) {
            layerOverride = value
            layersVersion++
        }

    @kotlin.concurrent.Volatile
    private var layerOverride: PdfOptionalContent? = null

    /**
     * The layer states a print follows (#951): the ones a host set in [layers], else the default
     * configuration's states for the Print event (ISO 32000-1, 8.11.4.4).
     */
    internal val printLayers: PdfOptionalContent?
        get() = layerOverride ?: optionalContent?.forEvent("Print")

    /**
     * Where this document's salvage warnings go, each with the page it came from (#899), or null
     * for the process's [io.github.yuroyami.kitepdf.core.KiteWarnings.sink]. Drawing a page and
     * reading its text report here, and so does opening the document with the [open] overload
     * that takes a listener. It must be thread-safe: pages may render at once.
     */
    @kotlin.concurrent.Volatile
    public var warnings: io.github.yuroyami.kitepdf.core.KiteWarningListener? = null

    /** Moves each time [layers] is set, so a page's text follows the new states. */
    @kotlin.concurrent.Volatile
    internal var layersVersion: Int = 0

    /**
     * Optional Content / layers metadata (read-only). `null` when the
     * catalog has no `/OCProperties`.
     */
    public val optionalContent: PdfOptionalContent? by file.lazily {
        // Lenient salvage: an unreadable configuration leaves every layer visible (#252).
        runCatching { PdfOptionalContent.parse(catalog, this) }.getOrNull()
    }

    /**
     * The first output intent of the catalog as `[/ICCBased profile]` and its space, when the
     * profile is a CMYK profile that KitePDF can read, else null. The renderer uses it as
     * `/DefaultCMYK` wherever the resources name none, as MuPDF does (ISO 32000-1, 14.11.5, #312).
     */
    internal val cmykOutputIntent: DefaultColorSpaces.OutputIntent? by file.lazily {
        runCatching {
            val intent = catalog.getArray("OutputIntents", this)?.firstOrNull()?.resolve(this) as? PdfDictionary
            val profile = intent?.get("DestOutputProfile") ?: return@runCatching null
            val source = PdfArray(listOf(PdfName("ICCBased"), profile))
            val space = KiteColorSpace.resolve(source, this)
            if (space is KiteColorSpace.IccBased && space.componentCount == 4) DefaultColorSpaces.OutputIntent(source, space) else null
        }.getOrNull()
    }

    /**
     * Interactive form (AcroForm) catalog metadata. `null` when the
     * catalog has no `/AcroForm` entry. The document carries no
     * interactive form fields.
     */
    public val acroForm: PdfAcroForm? by file.lazily {
        PdfAcroForm.parse(catalog, this)
    }

    /**
     * Flattened interactive-form fields (the AcroForm field tree's terminal
     * fields, with inheritable attributes resolved). Empty when the document
     * has no form. Drives form-filling via [io.github.yuroyami.kitepdf.writer.PdfEditor].
     */
    public val formFields: List<PdfFormField> by file.lazily {
        PdfFormField.collect(catalog, this)
    }

    /**
     * The digital signatures of the document, one for each signed signature field, in the
     * order of [formFields]. A signature field that is not signed yet is not listed.
     */
    public val signatures: List<PdfSignature> by file.lazily {
        formFields.filter { it.type == PdfFormField.FieldType.Signature }.mapNotNull { PdfSignature.of(it, this) }
    }

    /** The file's bytes, zero-copy for an array, for code in this module that only reads them. */
    internal val fileBytes: ByteArray get() = file.bytes()

    /**
     * The length of the file in bytes, without reading a source, for code that holds the whole
     * file in one array. A source larger than that throws [UnsupportedOperationException] (#906).
     */
    internal val fileSize: Int get() = file.arraySize()

    /** A new cursor on the file. */
    internal fun fileReader(): ByteReader = file.reader()

    /** The byte at [index] of the file, or -1 outside it. */
    internal fun fileByteAt(index: Long): Int = file.byteAt(index)

    /** The whole file, for a save that copies it a piece at a time. */
    internal fun fileSource(): io.github.yuroyami.kitepdf.core.KiteByteSource = file.asSource()

    /**
     * The document as it was when the file ended at byte [end]: the revision that a signature
     * covers. It shares this document's security handler, since every revision of a file keeps
     * one encryption. Null when those bytes do not hold a readable revision (#448).
     */
    internal fun revisionEndingAt(end: Long): PdfDocument? = runCatching {
        if (end <= 0 || end > file.size) return null
        val revision = file.prefix(end)
        val chain = parseWithPrevChain(revision.reader())
        PdfDocument(headerVersion, revision, chain.entries, chain.trailer, security).takeIf { isStructurallyUsable(it) }
    }.getOrNull()

    /**
     * The values of the form as XFDF (ISO 19444-1; #950): `<xfdf><fields><field name>`, nested as
     * the field names are, each value in a `<value>`, several for a list box. [sourceFile] goes
     * in `<f href>`. A push button and a signature hold no value and are left out.
     */
    public fun exportXfdf(sourceFile: String? = null): String = FormData.xfdf(this, sourceFile)

    /**
     * The values of the form as FDF (ISO 32000-1, 12.7.7; #950): a catalog whose `/FDF` holds
     * `/Fields`, each with its partial name `/T`, its `/V` and its `/Kids`, and `/F` naming
     * [sourceFile]. A check box or radio button state is a name, a text a string.
     */
    public fun exportFdf(sourceFile: String? = null): ByteArray = FormData.fdf(this, sourceFile)

    /** Look up a form field by its fully-qualified name; null if not present. */
    public fun formField(fullyQualifiedName: String): PdfFormField? =
        formFields.firstOrNull { it.fullyQualifiedName == fullyQualifiedName }

    /**
     * Which page a field is drawn on, counting from zero, or null when no page holds its widget.
     * A field with widgets on several pages reports the first one, which is what a script's
     * `field.page` reports too.
     */
    public fun pageIndexOfField(field: PdfFormField): Int? {
        val wanted = field.widgets.mapNotNull { it.reference }.toSet()
        if (wanted.isEmpty()) return null
        for ((index, page) in pages.withIndex()) {
            if (page.annotationReferences.any { it in wanted }) return index
        }
        return null
    }

    /**
     * Resolve a `/Dest` (on a Link annotation or outline) or `/A /D` (a GoTo
     * action's destination) to a typed [PdfDestination]. Accepts any of:
     * an explicit array, a name pointing into the catalog's name-tree, or a
     * dict containing `/D` (a wrapped destination). Returns `null` when the
     * destination can't be resolved.
     */
    public fun resolveDestination(raw: PdfObject?): PdfDestination? {
        // Touch [allPages] to ensure pageRefToIndex is populated.
        allPages
        return DestinationParser.resolve(raw, destCatalog, this, pageRefToIndex)
    }

    /** The explicit destination array that [raw] is or names, with the page as it is written. */
    internal fun explicitDestination(raw: PdfObject?): PdfArray? = DestinationParser.expand(raw, destCatalog, this) as? PdfArray

    /* ─── Editing / writing ──────────────────────────────────────────────── */

    /**
     * Start an immutable incremental-update transaction. Edits are appended to
     * the original bytes (see [PdfEditor]); this document is never mutated.
     * Editing an encrypted document writes fresh AES IVs, so [random] is
     * required there and must be backed by the caller's platform CSPRNG. Plain
     * documents do not consume randomness.
     */
    public fun edit(random: kotlin.random.Random? = null): PdfEditor {
        return PdfEditor(this, random)
    }

    /* ─── IndirectResolver ───────────────────────────────────────────────── */

    @KiteRawApi
    override fun resolve(ref: PdfReference): PdfObject? {
        lock.withLock { objectCache[ref.objectNumber] }?.let { return it }
        val before = table
        val since = failedReads
        val entry = before[ref.objectNumber] ?: return null
        // Lenient salvage: a single corrupt object must not abort the whole
        // document (MuPDF resolves objects best-effort). On any parse failure we
        // cache null and keep going; the page walk and renderers tolerate nulls.
        // The parse runs OUTSIDE the lock (fresh readers); racing threads
        // may parse the same object once each and the first non-null cache
        // write wins (a cached null stays retryable, as before).
        val resolved: PdfObject? = runCatching {
            try {
                read(entry)
            } catch (e: PdfFormatException) {
                // The object is not where the table says. A read that the source failed is no
                // damage of the file, and it has a cause.
                val corrected = if (e.cause == null && correctTable(before)) table[ref.objectNumber] else null
                read(corrected ?: throw e)
            }
        }.onFailure { e ->
            kiteWarn { "resolve: object ${ref.objectNumber} failed: ${e.message}" }
        }.getOrNull()
        return lock.withLock {
            val existing = objectCache[ref.objectNumber]
            if (existing != null) existing
            else if (failedReads != since) resolved
            else {
                objectCache[ref.objectNumber] = resolved
                // A stream of a source holds no copy of its bytes, so it costs nothing to keep (#906).
                if (resolved is PdfStream && !file.streamsOnDemand) {
                    cachedStreamBytes += resolved.rawBytes.size
                    cachedStreams.addLast(ref.objectNumber)
                    trimStreams(OBJECT_STREAM_BYTES)
                }
                resolved
            }
        }
    }

    private fun read(entry: XrefEntry): PdfObject? = when (entry) {
        is XrefEntry.Free -> null
        is XrefEntry.InUse -> resolveInPlace(entry)
        is XrefEntry.Compressed -> resolveFromObjectStream(entry)
    }

    /**
     * True from the moment [open] trusts the file's own table, until the one scan that may correct
     * it ran. A table that a scan built, and the table of a revision, stay as they are.
     */
    @kotlin.concurrent.Volatile
    private var correctable = false

    /** Held by the thread that scans, so the others wait for the corrected table. */
    private val correctionLock = KiteLock()

    /** The thread that scans, or null. Its own lookups fail at once instead of waiting for themselves. */
    @kotlin.concurrent.Volatile
    private var correctingThread: Long? = null

    /**
     * Whether [table] is another one than [seen], which an object was not found with, after the one
     * scan of the file that a document may make (#1169). MuPDF repairs a file at the first object
     * that is not where the table says, and loads it again (`pdf_cache_object`). Here each entry that
     * still leads to its object stays, so an object that an update deleted does not come back.
     */
    private fun correctTable(seen: Map<Long, XrefEntry>): Boolean {
        if (!correctable) return table !== seen
        if (correctingThread == currentThreadId()) return false
        return correctionLock.withLock {
            if (correctable) {
                correctingThread = currentThreadId()
                try {
                    kiteWarn { "resolve: an object is not where the xref says, correcting the xref by byte scan" }
                    correctable = !replaceWrongEntries()
                } catch (e: Exception) {
                    // A source that failed may work at the next lookup.
                    if (e !is PdfFormatException || e.cause == null) correctable = false
                } finally {
                    correctingThread = null
                }
            }
            table !== seen
        }
    }

    /** False, and [table] stays, when the source failed a read, which says nothing about an entry (#1053). */
    private fun replaceWrongEntries(): Boolean {
        val since = failedReads
        val found = PdfRepair.rebuild(file.reader(), file.streamsOnDemand) { num, gen, stream ->
            maybeDecrypt(num, gen, stream) as PdfStream
        }.entries
        val old = table
        val inPlace = HashMap<Long, XrefEntry>()
        for ((num, entry) in old) {
            val other = found[num] ?: continue
            if (entry !is XrefEntry.InUse || other == entry || (other is XrefEntry.InUse && other.offset == entry.offset)) continue
            if (other is XrefEntry.Compressed && other.containingObjectStream !in old) continue
            if (runCatching { resolveInPlace(entry) }.isFailure) inPlace[num] = other
        }
        if (inPlace.isNotEmpty()) table = old + inPlace
        // An object stream is found through the entries above, so its members come second.
        val inStreams = HashMap<Long, XrefEntry>()
        for ((num, entry) in old) {
            val other = found[num] ?: continue
            if (entry !is XrefEntry.Compressed) continue
            if (other is XrefEntry.Compressed && other.containingObjectStream == entry.containingObjectStream) continue
            if (runCatching { num in objectStream(entry.containingObjectStream) }.getOrDefault(false)) continue
            if (other is XrefEntry.Compressed && other.containingObjectStream !in old) continue
            inStreams[num] = other
        }
        if (inStreams.isNotEmpty()) table = table + inStreams
        if (failedReads != since) {
            table = old
            return false
        }
        if (table !== old) isRepaired = true
        return true
    }

    /**
     * Cycle guard: objectNumber -> ids of the threads currently parsing it.
     * A cycle is when the SAME thread re-enters the resolution of an object
     * it is already parsing (A -> /Length -> A); a DIFFERENT thread resolving
     * the same object concurrently is legitimate (both parse, the cache
     * reconciles). A set per object keeps cycle detection alive for every
     * concurrent thread; the old single-owner map left any thread that lost
     * the claim parsing with no guard at all, so a cyclic object could still
     * recurse that thread to a stack overflow.
     */
    private val activelyResolving = HashMap<Long, MutableSet<Long>>()

    /** Claims currently held per thread; doubles as that thread's resolution depth. */
    private val resolutionDepth = HashMap<Long, Int>()

    /**
     * Runs [block] with [objectNumber] claimed for the calling thread. Throws
     * [ResolutionLimitException] when this thread already holds the claim (a true
     * cycle) or when its resolution chain is absurdly deep (a crafted file can
     * nest indirections thousands of levels; a stack overflow is an
     * uncatchable crash on Kotlin/Native). The claim is released on every exit
     * path, including a throw from the first statement of [block].
     */
    private fun <T> withCycleClaim(objectNumber: Long, block: () -> T): T {
        val me = currentThreadId()
        lock.withLock {
            val owners = activelyResolving.getOrPut(objectNumber) { HashSet() }
            if (!owners.add(me)) {
                throw ResolutionLimitException("cyclic object reference $objectNumber")
            }
            val depth = (resolutionDepth[me] ?: 0) + 1
            if (depth > MAX_RESOLUTION_DEPTH) {
                owners.remove(me)
                if (owners.isEmpty()) activelyResolving.remove(objectNumber)
                throw ResolutionLimitException(
                    "object $objectNumber exceeds resolution depth $MAX_RESOLUTION_DEPTH"
                )
            }
            resolutionDepth[me] = depth
        }
        try {
            return block()
        } finally {
            lock.withLock {
                activelyResolving[objectNumber]?.let { owners ->
                    owners.remove(me)
                    if (owners.isEmpty()) activelyResolving.remove(objectNumber)
                }
                val d = (resolutionDepth[me] ?: 1) - 1
                if (d <= 0) resolutionDepth.remove(me) else resolutionDepth[me] = d
            }
        }
    }

    private fun resolveInPlace(entry: XrefEntry.InUse): PdfObject =
        // H6: cyclic indirect /Length (A->B->A) would recurse to a StackOverflow
        // (a hard crash on Kotlin/Native). withCycleClaim throws on same-thread
        // re-entry; the runCatching inside resolve() then caches null.
        withCycleClaim(entry.objectNumber) {
            // Per-call reader: the old shared seek-based reader interleaved
            // positions across threads and produced garbage parses.
            val localReader = file.reader()
            localReader.seek(entry.offset)
            val parser = Parser(Lexer(localReader), resolver = this, streamsOnDemand = file.streamsOnDemand)
            val indirect = parser.readIndirectObject()
            // M9: a stale/wrong xref offset can land us on a different object.
            // Reject a number mismatch (throw -> cached null) rather than silently
            // returning the WRONG object under the requested object number.
            if (indirect.number != entry.objectNumber) {
                throw PdfFormatException(
                    "xref offset for object ${entry.objectNumber} parsed object ${indirect.number}"
                )
            }
            maybeDecrypt(indirect.number, indirect.generation, indirect.value)
        }

    private fun maybeDecrypt(objNum: Long, genNum: Int, value: PdfObject): PdfObject {
        val s = security ?: return value
        if (!s.isAuthenticated) return value
        return Decryptor.decryptIndirect(objNum, genNum, value, s, streamsOnDemand = file.streamsOnDemand)
    }

    private fun resolveFromObjectStream(entry: XrefEntry.Compressed): PdfObject? {
        val stream = objectStream(entry.containingObjectStream)
        // The object number in the stream's header decides, and the index is a shortcut to it (ISO
        // 32000-1, 7.5.7): the member at a wrong index stood in for the object, so a page came back
        // as the catalog or as another page (#1160).
        val index = stream.indexOf(entry.objectNumber, entry.indexInObjectStream)
        if (index != entry.indexInObjectStream && !wrongIndexReported) {
            wrongIndexReported = true
            kiteWarn { "xref: object ${entry.objectNumber} is not at index ${entry.indexInObjectStream} of ObjStm ${entry.containingObjectStream}; looking it up by its number" }
        }
        if (index < 0) throw PdfFormatException("ObjStm ${entry.containingObjectStream} does not hold object ${entry.objectNumber}")
        return stream.members[index]
    }

    /**
     * The members of one object stream. [numbers] holds the object number of each, from the header
     * pairs (ISO 32000-1, 7.5.7), and [members] the value of each index that parsed.
     */
    private class ObjectStream(val numbers: LongArray, val members: Map<Int, PdfObject>) {
        /** The index of each number, for a file whose indices are wrong. The first of two members with one number counts, as in MuPDF. */
        private val indexByNumber: Map<Long, Int> by lazy {
            HashMap<Long, Int>(numbers.size).also { for (i in numbers.indices) if (numbers[i] !in it) it[numbers[i]] = i }
        }

        fun indexOf(objectNumber: Long, likely: Int): Int =
            if (likely in numbers.indices && numbers[likely] == objectNumber) likely else indexByNumber[objectNumber] ?: -1

        operator fun contains(objectNumber: Long): Boolean = objectNumber in indexByNumber
    }

    private fun objectStream(number: Long): ObjectStream {
        lock.withLock { objStreamCache[number] }?.let { return it }
        val since = failedReads
        // Claim the container: the cache above is written only after the
        // decode returns, so a crafted ObjStm whose /Length resolves to a
        // member of the same stream re-enters this miss path without bound.
        // The claim turns that re-entry into an exception, which the
        // parser's /Length salvage swallows (it falls back to the endstream
        // scan) and resolve()'s runCatching turns into a cached null.
        val decoded = withCycleClaim(number) {
            decodeObjectStream(number) // outside the lock
        }
        return lock.withLock {
            objStreamCache[number] ?: decoded.also { if (failedReads == since) objStreamCache[number] = it }
        }
    }

    /**
     * Decode an /ObjStm (object stream). See PDF 1.5+ §7.5.7. The decoded body
     * starts with N pairs of (objNum, offset) integers, then the N objects
     * concatenated. We parse the header and slice each object out.
     */
    private fun decodeObjectStream(objStreamRef: Long): ObjectStream {
        // Look up directly via xref (avoid recursion through resolve cache).
        val entry = table[objStreamRef] as? XrefEntry.InUse
            ?: throw PdfFormatException("ObjStm $objStreamRef not in xref as in-use")
        val localReader = file.reader() // per-call reader
        localReader.seek(entry.offset)
        val parser = Parser(Lexer(localReader), resolver = this)
        val indirect = parser.readIndirectObject()
        if (indirect.number != objStreamRef) {
            throw PdfFormatException("xref offset for ObjStm $objStreamRef parsed object ${indirect.number}")
        }
        // An object stream is encrypted as a whole, with its own object number, and its members are
        // not encrypted again (ISO 32000-1, 7.5.7 and 7.6.2). Its ciphertext went to Flate, so an
        // encrypted file whose page tree sits in an object stream did not open (#793).
        val stream = maybeDecrypt(objStreamRef, entry.generation, indirect.value) as? PdfStream
            ?: throw PdfFormatException("ObjStm $objStreamRef is not a stream")
        val n = stream.dict.getInt("N")?.toInt()
            ?: throw PdfFormatException("ObjStm $objStreamRef missing /N")
        val first = stream.dict.getInt("First")?.toInt()
            ?: throw PdfFormatException("ObjStm $objStreamRef missing /First")

        val decoded = FilterChain.decode(stream)
        // Each header pair takes at least four bytes, two integers and two separators (ISO
        // 32000-1, 7.5.7), so /N past a quarter of the stream is damage. IntArray(n) came first
        // and a 600-byte file with /N 300000000 allocated 3.4 GB before the header ran out (#968).
        if (n < 0 || n > decoded.size / 4) throw PdfFormatException("ObjStm $objStreamRef /N $n for ${decoded.size} bytes")

        // Parse the header (N pairs of integers) from the decoded bytes. The
        // object number says which object a member is, and the index in the
        // cross-reference stream only where to look first.
        val headerParser = Lexer(ByteReader(decoded))
        val numbers = LongArray(n)
        val offsets = IntArray(n)
        for (i in 0 until n) {
            val numberTok = headerParser.nextToken() as? Token.Integer
                ?: throw PdfFormatException("ObjStm header: expected obj num")
            numbers[i] = numberTok.value
            val offsetTok = headerParser.nextToken() as? Token.Integer
                ?: throw PdfFormatException("ObjStm header: expected obj offset")
            offsets[i] = offsetTok.value.toInt()
        }

        // For each object, parse from (first + offsets[i]). One ByteReader over
        // the decoded buffer, seeked per member. The members share the buffer.
        val out = HashMap<Int, PdfObject>(n)
        val objReader = ByteReader(decoded)
        for (i in 0 until n) {
            // Each member has its own offset (7.5.7), so one that points past the stream or does
            // not parse says nothing about the others: it resolves to null, as an in-file object
            // that does not parse does, and the rest of the stream still resolves (#804).
            try {
                objReader.seek(first + offsets[i])
                out[i] = Parser(Lexer(objReader)).readObject()
            } catch (e: PdfFormatException) {
                kiteWarn { "ObjStm $objStreamRef: member $i cannot be read: ${e.message}" }
            }
        }
        return ObjectStream(numbers, out)
    }

    /* ─── Page tree ──────────────────────────────────────────────────────── */

    private fun buildPageList(): List<PdfPage> {
        val pagesRef = catalog.getRef("Pages")
            ?: throw PdfFormatException("Catalog has no /Pages reference")
        val rootNode = resolve(pagesRef) as? PdfDictionary
            ?: throw PdfFormatException("/Pages did not resolve to a dictionary")
        val acc = mutableListOf<PdfPage>()
        val walk = PageTreeWalk(failedReads).apply { path.add(pagesRef.objectNumber) }
        walkPageTree(rootNode, inherited = PageInheritable(), out = acc, walk = walk, depth = 0)
        val counted = countedPages
        if (counted != null && counted.size != acc.size) {
            kiteWarn { "pages: the tree declares ${counted.size} pages and holds ${acc.size}; the declared count stays" }
            while (acc.size > counted.size) acc.removeAt(acc.lastIndex)
            while (acc.size < counted.size) acc.add(counted.held(acc.size, null) ?: blankPage(acc.size))
            walk.indices.values.removeAll { it >= counted.size }
        }
        pageRefToIndex = walk.indices
        return acc
    }

    /**
     * What a walk of the page tree has entered: [path], the nodes from the root to the current one,
     * and [seen], every kid so far. [repeats] is how many kids it entered again, or that have no number,
     * [indices] the place of each page by its object number, and [since] the failed reads at its start.
     */
    private class PageTreeWalk(val since: Int) {
        val indices = HashMap<Long, Int>()
        val path = HashSet<Long>()
        val seen = HashSet<Long>()
        var repeats = 0
    }

    /**
     * Recursively flatten the page tree. A node that is its own ancestor is a cycle and is skipped.
     * A page that the tree names again is a page again at that place (ISO 32000-1, 7.7.3: the kids are
     * a list in order, and `/Count` counts the leaves), as MuPDF, PDFium and Poppler show it (#1159).
     * A small file whose nodes each name the next one twice would grow by a power of two per level,
     * so past [MAX_REPEATED_KIDS] a kid counts only once, and the depth has a cap of its own. A kid
     * that is no reference, against 7.7.3.2, has no number to know it by, and one array of them can
     * stand in many nodes, so each of them counts as repeated.
     *
     * Every kid that is not a page tree node is a page, as MuPDF reads it: a dictionary
     * without `/Type /Page` is read as one, and a kid that is no dictionary is a blank
     * page that keeps the kid's reference. So one broken kid does not move every page
     * after it to the index, label and destinations of the page before (#585).
     */
    private fun walkPageTree(
        node: PdfDictionary,
        inherited: PageInheritable,
        out: MutableList<PdfPage>,
        walk: PageTreeWalk,
        depth: Int,
        sourceRef: PdfReference? = null,
    ) {
        if (depth > MAX_PAGE_TREE_DEPTH) return
        val merged = inherited.merge(node, this)
        when {
            isPageTreeNode(node) -> {
                val kids = node.getArray("Kids", this) ?: return
                for (kidObj in kids) {
                    val kidRef = kidObj as? PdfReference
                    val number = kidRef?.objectNumber
                    if (number != null && number in walk.path) continue // cycle guard
                    if ((number == null || !walk.seen.add(number)) && ++walk.repeats > MAX_REPEATED_KIDS) {
                        if (walk.repeats == MAX_REPEATED_KIDS + 1) kiteWarn { "pages: the page tree repeats more than $MAX_REPEATED_KIDS kids; the rest is dropped" }
                        continue
                    }
                    val kidDict = (if (kidRef != null) resolve(kidRef) else kidObj) as? PdfDictionary
                    if (kidDict == null) {
                        kiteWarn { "pages: kid ${kidRef?.objectNumber ?: "inline"} is not a dictionary, kept as a blank page" }
                        addPage(BLANK_PAGE, merged, out, walk, kidRef)
                        continue
                    }
                    if (number != null) walk.path.add(number)
                    walkPageTree(kidDict, merged, out, walk, depth + 1, kidRef)
                    if (number != null) walk.path.remove(number)
                }
            }
            // The root of the tree is a page only when it says so; a kid is one unless it is a node.
            node.getName("Type") == "Page" || depth > 0 -> addPage(node, merged, out, walk, sourceRef)
        }
    }

    /** A node with kids, not a page (ISO 32000-1, 7.7.3.2), also where a damaged `/Type` does not say which. */
    private fun isPageTreeNode(node: PdfDictionary): Boolean {
        val type = node.getName("Type")
        return type == "Pages" || (type != "Page" && node["Kids"] != null)
    }

    /**
     * Page [index] by the `/Count` of the nodes before it, the number of leaves under each
     * (ISO 32000-1, 7.7.3.2), as MuPDF finds it (`pdf_lookup_page_loc_imp`). It reads the nodes on
     * the way and the page, and no page before it in a node whose kids are all pages. Null when a
     * count is missing, leads nowhere or is lower than the kids it counts, which only a walk of the
     * whole tree can settle.
     */
    private fun pageByCount(index: Int): PdfPage? {
        var node = catalog.getDict("Pages", this)?.takeIf(::isPageTreeNode) ?: return null
        var inherited = PageInheritable().merge(node, this)
        var left = index
        val since = failedReads
        fun page(kid: PdfObject, dict: PdfDictionary?): PdfPage {
            val given = if (dict != null) inherited.merge(dict, this) else inherited
            return PdfPage(this, dict ?: BLANK_PAGE, given, index, kid as? PdfReference, whole = failedReads == since)
        }
        repeat(MAX_PAGE_TREE_DEPTH) {
            val kids = node.getArray("Kids", this) ?: return null
            if (node.getInt("Count", this) == kids.size.toLong() && kidsLookLikePages(kids, left)) {
                val kid = kids.getOrNull(left) ?: return null
                val dict = kid.resolve(this) as? PdfDictionary
                if (dict == null || !isPageTreeNode(dict)) return page(kid, dict)
            }
            var next: PdfDictionary? = null
            for (kid in kids) {
                val dict = kid.resolve(this) as? PdfDictionary
                if (dict == null || !isPageTreeNode(dict)) {
                    if (left == 0) return page(kid, dict)
                    left--
                    continue
                }
                val count = dict.getInt("Count", this)?.takeIf { it >= (dict.getArray("Kids", this)?.size ?: 0) } ?: return null
                if (left < count) {
                    next = dict
                    break
                }
                left -= count.toInt()
            }
            node = next ?: return null
            inherited = inherited.merge(node, this)
        }
        return null
    }

    /**
     * True when each of the first [before] of [kids], in a node that counts as many leaves as kids,
     * stands for one page. A node of two pages next to an empty node gives that count too, so up to
     * [CHECKED_KIDS] kids are all read. Reading each of a few hundred costs a request for each over a
     * network, so of a longer array the first and the last kid speak for the others.
     */
    private fun kidsLookLikePages(kids: PdfArray, before: Int): Boolean {
        val checked = if (before <= CHECKED_KIDS) 0 until minOf(before, kids.size) else listOf(0, kids.size - 1)
        return checked.none { (kids[it].resolve(this) as? PdfDictionary)?.let(::isPageTreeNode) == true }
    }

    /** The page of an index that the page tree does not hold. */
    private fun blankPage(index: Int, whole: Boolean = true): PdfPage =
        PdfPage(this, BLANK_PAGE, PageInheritable(), index, null, whole)

    /**
     * True when page [index] is at hand, so that [pages] gives it without a read of the source. For
     * a document whose bytes a network brings, a viewer reads the other pages off its UI thread and
     * shows a placeholder until then (#1058). Always true for a file in memory.
     */
    @KiteRawApi
    public fun isPageRead(index: Int): Boolean = countedPages?.isRead(index) ?: true

    /**
     * The pages of a document whose bytes come from a source, [size] of them by the count that the
     * tree declares, each found when it is first asked for (#1058). An index that the tree does
     * not hold, which a damaged count allows, gives a blank page (#329). Once a walk of the whole
     * tree is done, the pages are the ones that it found, which destinations go by.
     */
    private inner class CountedPages(override val size: Int) : AbstractList<PdfPage>(), RandomAccess {
        private val found = HashMap<Int, PdfPage>()

        override fun get(index: Int): PdfPage {
            if (index !in 0 until size) throw IndexOutOfBoundsException("page $index of $size")
            if (pagesInitialized) return allPages[index]
            lock.withLock { found[index] }?.let { return it }
            val since = failedReads
            val page = missingAsNull { pageByCount(index) }
                // A count that a failed read hides is no reason to read the whole tree.
                ?: if (failedReads == since) allPages[index] else blankPage(index, whole = false)
            return lock.withLock { found[index] ?: page.also { if (failedReads == since) found[index] = it } }
        }

        fun isRead(index: Int): Boolean = pagesInitialized || lock.withLock { index in found }

        /** The page at [index] when it was found already, as the kid [ref]. */
        fun held(index: Int, ref: PdfReference?): PdfPage? = lock.withLock { found[index] }?.takeIf { it.reference == ref }

        // Every page is asked for, so one walk of the tree serves better than a lookup for each.
        override fun iterator(): Iterator<PdfPage> = allPages.iterator()
    }

    private fun addPage(node: PdfDictionary, inherited: PageInheritable, out: MutableList<PdfPage>, walk: PageTreeWalk, ref: PdfReference?) {
        val index = out.size
        // The page that a reader of the counted list already holds, with what it has read.
        out.add(countedPages?.held(index, ref) ?: PdfPage(this, node, inherited, index, ref, whole = failedReads == walk.since))
        // A destination that names a page the tree lists twice goes to its first place.
        if (ref != null && ref.objectNumber !in walk.indices) walk.indices[ref.objectNumber] = index
    }

    /* ─── Companion: open() ──────────────────────────────────────────────── */

    public companion object {

        /**
         * Backstop for non-cyclic but absurdly deep reference chains: a
         * crafted file can nest indirections thousands of levels deep, and a
         * stack overflow is an uncatchable crash on Kotlin/Native. A parse
         * resolves again only for a stream's indirect /Length and an object
         * stream's container, and an object stream's /Length is never in an
         * object stream (ISO 32000-1, 7.5.7), so a conforming file nests about
         * four levels. One level takes 10.6 KB of stack in a debug native
         * build, so 256 levels needed 2.7 MB, more than the main thread of a
         * Windows executable has, and the depth test ended the mingwX64 run
         * with STATUS_STACK_OVERFLOW. 32 levels take 340 KB.
         */
        private const val MAX_RESOLUTION_DEPTH = 32

        /** The default of [imageCacheBudgetBytes]: 32 MB, a small share of a 192 MB Android heap. */
        public const val DEFAULT_IMAGE_CACHE_BUDGET_BYTES: Long = 32L * 1024 * 1024

        /** The default of [operationCacheBudgetBytes]: 16 MB, enough for one dense page or many plain ones. */
        public const val DEFAULT_OPERATION_CACHE_BUDGET_BYTES: Long = 16L * 1024 * 1024

        /** A document names a few profiles at most; one with a table for CMYK takes about a megabyte. */
        private const val KEPT_ICC_PROFILES = 16

        /** The default of [fontCacheBudgetBytes]: 32 MB, enough for one large CJK font and many subset fonts. */
        public const val DEFAULT_FONT_CACHE_BUDGET_BYTES: Long = 32L * 1024 * 1024

        /**
         * The declared page count above which the page list waits for [prepareChapter]. Building a
         * page object took about 10 to 20 microseconds on a desktop JVM, so 200 pages fit in a frame.
         */
        private const val DEFERRED_PAGE_LIST_ABOVE = 200

        @Throws(io.github.yuroyami.kitepdf.core.PdfFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(
            bytes: ByteArray,
            password: ByteArray = byteArrayOf(),
            allowInvalidPassword: Boolean = false,
        ): PdfDocument = open(PdfFile(bytes), password, allowInvalidPassword)

        /**
         * Opens a PDF from [source], which holds the file, such as a file on disk, and stays open
         * for as long as the document lives; close it after the document. The parser reads the
         * trailer and the cross-reference (ISO 32000-1, 7.5.4 and 7.5.5) from the source, then
         * each object at its offset when something asks for it, through a few cached pages, and
         * a stream keeps where its body lies and reads it when it is decoded. So a file larger
         * than the heap opens, and a stream that no page draws is never fetched. A file whose
         * cross-reference is broken is repaired by a scan of the whole source, a page at a time.
         *
         * [password] opens an encrypted file as the String overload of [open] does. A source may
         * pass 2 GiB, since a cross-reference entry gives an offset in ten digits (7.5.4), though
         * one stream body must fit an array to decode. Saving or signing the document reads the
         * whole source again, since an incremental update appends to the original bytes (7.5.6),
         * so for a source larger than one array holds, [bytes], [rawBytes], a save and a check of
         * a signature throw [UnsupportedOperationException].
         */
        @Throws(io.github.yuroyami.kitepdf.core.PdfFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(source: io.github.yuroyami.kitepdf.core.KiteByteSource, password: String? = null): PdfDocument {
            val file = PdfFile(source)
            return withPassword(password ?: "", allowInvalidPassword = false) { pw, allow -> open(file, pw, allow) }
        }

        /** [open] from a [io.github.yuroyami.kitepdf.core.KiteByteSource], but null instead of an exception on a malformed or unauthenticated file. */
        public fun openOrNull(source: io.github.yuroyami.kitepdf.core.KiteByteSource, password: String? = null): PdfDocument? = try {
            open(source, password)
        } catch (_: Exception) {
            null
        }

        private fun open(file: PdfFile, password: ByteArray, allowInvalidPassword: Boolean): PdfDocument {
            val reader = file.reader()
            // Header garbage is tolerated; a missing %PDF- marker is not fatal.
            val version = runCatching { parseHeader(reader) }.getOrElse { "1.4" }

            // A structurally-good but unauthenticated encrypted document must NOT
            // be handed back silently; its streams/strings decode to ciphertext
            // garbage. Signal it unless the caller opted into read-only access.
            fun refuseIfLocked(security: StandardSecurityHandler?) {
                if (security.needsPassword && !allowInvalidPassword) {
                    throw KiteWrongPasswordException(
                        "PDF is encrypted and the supplied password did not authenticate " +
                            "(pass allowInvalidPassword=true to open read-only)."
                    )
                }
            }
            fun finish(doc: PdfDocument): PdfDocument {
                refuseIfLocked(doc.security)
                return doc
            }

            // Whether the table says that the file holds an /Encrypt object, which a scan may then not find.
            var encryptListed = false

            // Fast path: trust the cross-reference chain, but validate that it
            // actually yields a resolvable catalog + page tree. A wrong-offset or
            // truncated xref silently produces garbage, so we probe before trusting.
            // A wrong password is certain as soon as /Encrypt is read, whose object number was checked,
            // and it says nothing about the table: the repair read the whole file twice first (#1156).
            val normal = runCatching {
                val m = parseWithPrevChain(reader)
                // An /Encrypt object that the table lacks may still be in the file, which only a scan tells.
                val encrypt = (m.trailer["Encrypt"] as? PdfReference)?.objectNumber
                encryptListed = encrypt?.let(m.entries::get).let { it != null && it !is XrefEntry.Free }
                if (encrypt != null && encrypt != 0L && encrypt !in m.entries) {
                    require(PdfRepair.rebuild(reader, file.streamsOnDemand).entries[encrypt] == null) { "xref lacks the /Encrypt dictionary" }
                }
                val sec = buildSecurityHandler(m.entries, m.trailer, file, password)
                refuseIfLocked(sec)
                val doc = PdfDocument(version, file, m.entries, m.trailer, sec)
                require(isStructurallyUsable(doc) || isCatalogLocked(doc)) { "xref did not resolve a page tree" }
                doc
            }.onFailure { if (it is KiteWrongPasswordException) throw it }.getOrNull()
            // Without the password an object in an encrypted object stream cannot be read, which is no damage.
            if (normal != null) return normal.also { it.correctable = !it.security.needsPassword }

            // Recovery path: rebuild the xref by scanning the raw bytes, and take the first
            // catalog that leads to a page tree. A file with none is no document, so it fails
            // here instead of at its first use (#584).
            kiteWarn { "open: xref chain unusable, rebuilding by byte scan" }
            var repaired = try {
                PdfRepair.rebuild(reader, file.streamsOnDemand)
            } catch (e: PdfFormatException) {
                throw noDocument(reader, e.message.orEmpty(), e)
            }
            val sec = buildSecurityHandler(repaired.entries, repaired.trailer, file, password, encryptListed)
            // Repair reads the members of each object stream, which an encrypted file stores as
            // ciphertext, so once the handler authenticates it reads them again, decrypted (#793).
            if (sec != null && sec.isAuthenticated) {
                repaired = PdfRepair.rebuild(reader, file.streamsOnDemand) { num, gen, stream -> Decryptor.decryptIndirect(num, gen, stream, sec) as PdfStream }
            }
            val candidates = repaired.roots.asSequence().map { root ->
                finish(PdfDocument(version, file, repaired.entries, repaired.trailerWith(root), sec, isRepaired = true))
            }
            return candidates.firstOrNull { isStructurallyUsable(it) }
                // Without its password an encrypted file reads its objects as ciphertext, so
                // its catalog cannot be checked; it opens read-only, as the caller asked.
                ?: candidates.first().takeIf { it.isEncrypted && !it.isAuthenticated }
                ?: throw noDocument(reader, "Repair found no catalog that leads to a page tree")
        }

        /**
         * The failure of a file that not even a scan finds a document in, with its reason (#1449). A PDF starts
         * with `%PDF-` and ends with `%%EOF` (ISO 32000-1, 7.5.2 and 7.5.5), so one without its end is cut off.
         */
        private fun noDocument(reader: ByteReader, message: String, cause: Throwable? = null): PdfFormatException {
            if (cause is PdfFormatException && cause.reason == KiteFailureReason.ReadFailed) return cause
            fun holds(marker: String, from: Long, to: Long): Boolean {
                val bytes = marker.encodeToByteArray()
                return (from.coerceAtLeast(0)..minOf(to, reader.sizeLong - bytes.size)).any { at -> bytes.indices.all { reader.byteAt(at + it) == bytes[it].toInt() } }
            }
            val reason = when {
                !holds("%PDF-", 0, 1024) -> KiteFailureReason.Unsupported
                !holds("%%EOF", reader.sizeLong - 1024, reader.sizeLong) -> KiteFailureReason.CutOff
                else -> KiteFailureReason.Damaged
            }
            val what = if (reason == KiteFailureReason.CutOff) "$message. The file is cut off: its end is missing" else message
            return PdfFormatException(what, reason, cause)
        }

        /**
         * [open] with [warnings] as the document's [PdfDocument.warnings], which also receives the
         * warnings of the open itself, such as a repaired cross-reference table (#899).
         */
        @Throws(io.github.yuroyami.kitepdf.core.PdfFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(bytes: ByteArray, password: String, warnings: io.github.yuroyami.kitepdf.core.KiteWarningListener?): PdfDocument =
            io.github.yuroyami.kitepdf.core.KiteWarningScope.with(warnings, null, null) { open(bytes, password) }.also { it.warnings = warnings }

        /**
         * [open] with a String password, which is tried as UTF-8 first. ISO 32000-2 wants SASLprep for
         * revisions 5 and 6, but every reader, MuPDF included, uses plain UTF-8. When that does not
         * authenticate and the password has a character outside ASCII, it is tried once more in
         * PDFDocEncoding, which revisions 2 to 4 use (ISO 32000-1, 7.6.3.3, Algorithm 2). The ByteArray
         * overload takes a password in any other encoding.
         *
         * A document that encrypts only its attachments opens without a password (7.6.5, `/AuthEvent
         * /EFOpen`): [isAuthenticated] is false, and [PdfAttachment.bytes] of such a file throws.
         */
        @Throws(io.github.yuroyami.kitepdf.core.PdfFormatException::class, io.github.yuroyami.kitepdf.core.KiteWrongPasswordException::class)
        public fun open(
            bytes: ByteArray,
            password: String,
            allowInvalidPassword: Boolean = false,
        ): PdfDocument {
            val file = PdfFile(bytes)
            return withPassword(password, allowInvalidPassword) { pw, allow -> open(file, pw, allow) }
        }

        /** Tries [password] as UTF-8, then in PDFDocEncoding, as the String overload of [open] says. */
        private inline fun withPassword(
            password: String,
            allowInvalidPassword: Boolean,
            open: (ByteArray, Boolean) -> PdfDocument,
        ): PdfDocument {
            val utf8 = password.encodeToByteArray()
            if (password.all { it.code <= 0x7F }) return open(utf8, allowInvalidPassword)
            val legacy = pdfDocBytes(password) ?: return open(utf8, allowInvalidPassword)
            val first = try {
                open(utf8, allowInvalidPassword)
            } catch (e: KiteWrongPasswordException) {
                return try {
                    open(legacy, allowInvalidPassword)
                } catch (_: KiteWrongPasswordException) {
                    throw e
                }
            }
            if (first.isEncrypted && !first.isAuthenticated) {
                // The first try opened without the key, as the caller or the file allows.
                val second = open(legacy, allowInvalidPassword)
                if (second.isAuthenticated) return second
            }
            return first
        }

        /**
         * [text] in PDFDocEncoding (Annex D.3), or null when it holds a character the encoding lacks. It
         * agrees with Latin-1 from U+00A1 up, except U+00AD, but has the euro sign, the bullet, the
         * dashes and the curly quotes at places of its own (#1161).
         */
        private fun pdfDocBytes(text: String): ByteArray? {
            val table = io.github.yuroyami.kitepdf.core.font.Encodings.pdfDocToUnicode
            return ByteArray(text.length) { i ->
                val code = table.indexOf(text[i].code)
                if (code < 0) return null
                code.toByte()
            }
        }

        /** [open], but null instead of an exception on a malformed or unauthenticated file. */
        public fun openOrNull(
            bytes: ByteArray,
            password: ByteArray = byteArrayOf(),
            allowInvalidPassword: Boolean = false,
        ): PdfDocument? = try {
            open(bytes, password, allowInvalidPassword)
        } catch (_: Exception) {
            null
        }

        /**
         * Cheap structural probe used to decide whether the parsed xref is good
         * enough or we must fall back to repair. Resolves /Root and the /Pages
         * root node only (not the full tree), keeping lazy-open semantics.
         */
        private fun isStructurallyUsable(doc: PdfDocument): Boolean = runCatching {
            val pagesRef = doc.catalog.getRef("Pages") ?: return@runCatching false
            doc.resolve(pagesRef) is PdfDictionary
        }.getOrDefault(false)

        /** Whether the catalog of [doc] lies in an object stream that needs the password, so it cannot be probed (#1156). */
        private fun isCatalogLocked(doc: PdfDocument): Boolean = doc.security.needsPassword && runCatching {
            val entry = doc.table[(doc.trailer["Root"] as PdfReference).objectNumber] as XrefEntry.Compressed
            (doc.resolve(PdfReference(entry.containingObjectStream, 0)) as PdfStream).dict.getName("Type") == "ObjStm"
        }.getOrDefault(false)

        private val StandardSecurityHandler?.needsPassword: Boolean
            get() = this != null && !isAuthenticated && !opensWithoutPassword

        /**
         * Build a [StandardSecurityHandler] if /Encrypt is present in the trailer.
         * Returns null for unencrypted documents, and throws [PdfFormatException] when [entries] has
         * the /Encrypt object, or the table of a damaged file had it ([encryptListed]), and its
         * dictionary cannot be read. The object is resolved
         * via the already-merged xref [entries] (works for repaired docs too).
         *
         * A reference to an object that the file does not have is null (ISO 32000-1, 7.3.10), and a
         * number is no dictionary, so such a file has no encryption, as MuPDF, PDFium and Poppler read it.
         */
        private fun buildSecurityHandler(
            entries: Map<Long, XrefEntry>,
            trailer: PdfDictionary,
            file: PdfFile,
            password: ByteArray,
            encryptListed: Boolean = false,
        ): StandardSecurityHandler? {
            // A file whose encryption dictionary cannot be read is not a file without one: its
            // pages came out blank and its title as noise, with isEncrypted false (#1169).
            val encryptDict = when (val encryptObj = trailer["Encrypt"]) {
                null, PdfNull -> return null
                is PdfDictionary -> encryptObj
                is PdfReference -> when (entries[encryptObj.objectNumber]) {
                    null, is XrefEntry.Free -> if (encryptListed) null else return null
                    else -> resolveDirect(file, entries, encryptObj) as? PdfDictionary
                }
                else -> return null
            } ?: throw PdfFormatException("The /Encrypt dictionary cannot be read")
            val fileIdFirst = (trailer["ID"] as? PdfArray)?.let {
                (it.firstOrNull() as? io.github.yuroyami.kitepdf.core.parser.PdfString)?.bytes
            } ?: ByteArray(0)
            // The entries may be references as in any dictionary (ISO 32000-1, 7.3.10; #1164).
            fun resolved(value: PdfObject, depth: Int): PdfObject = when {
                value is PdfReference -> resolveDirect(file, entries, value) ?: PdfNull
                value is PdfDictionary && depth < 3 -> PdfDictionary(value.map.mapValues { resolved(it.value, depth + 1) })
                else -> value
            }
            // The single password the user supplies is tried as BOTH the user and
            // the owner password (either one authenticates the document).
            return StandardSecurityHandler(
                resolved(encryptDict, 0) as PdfDictionary,
                fileIdFirst,
                userPassword = password,
                ownerPassword = password,
            )
        }

        /**
         * Resolve a direct (in-file) indirect reference using the
         * merged xref, without a full [PdfDocument] resolver. Used for /Encrypt,
         * which must be an unencrypted in-file dictionary (never in an ObjStm).
         */
        private fun resolveDirect(
            file: PdfFile,
            entries: Map<Long, XrefEntry>,
            ref: PdfReference,
        ): PdfObject? {
            val entry = entries[ref.objectNumber] as? XrefEntry.InUse ?: return null
            val reader = file.reader()
            return runCatching {
                reader.seek(entry.offset)
                Parser(Lexer(reader)).readIndirectObject().takeIf { it.number == ref.objectNumber }?.value
            }.getOrNull()
        }

        /**
         * Walk the xref-section chain via /Prev links (ISO 32000-1 §7.5.6).
         *
         * PDFs with incremental updates store newer changes in appended xref
         * sections whose trailers point back to the previous one with /Prev.
         * The most-recent entry for an object number wins; older sections fill
         * in objects the newer sections didn't touch. We also pick up /Root
         * from the newest trailer that defines it.
         */
        private fun parseWithPrevChain(reader: ByteReader): io.github.yuroyami.kitepdf.parser.XrefAndTrailer {
            val visited = HashSet<Long>()
            val merged = HashMap<Long, XrefEntry>()
            var newestTrailer: PdfDictionary? = null

            var startOffset = XrefParser.findStartXref(reader)
            var safetyCounter = 0
            while (startOffset >= 0 && safetyCounter < MAX_PREV_HOPS) {
                if (!visited.add(startOffset)) break   // cycle guard
                val section = XrefParser(reader).parseFromOffset(startOffset)

                // Hybrid-reference files (§7.5.8.4): a classic xref section may carry
                // a /XRefStm pointing at a cross-reference stream that holds the
                // entries for compressed objects (listed as free in the classic
                // table). Overlay those onto this section before merging.
                var sectionEntries: Map<Long, XrefEntry> = section.entries
                val xrefStm = section.trailer.getInt("XRefStm")
                if (xrefStm != null && xrefStm >= 0 && visited.add(xrefStm)) {
                    val stm = runCatching { XrefParser(reader).parseFromOffset(xrefStm) }.getOrNull()
                    if (stm != null) {
                        val combined = HashMap(section.entries)
                        for ((num, e) in stm.entries) {
                            val existing = combined[num]
                            if (existing == null || existing is XrefEntry.Free) combined[num] = e
                        }
                        sectionEntries = combined
                    }
                }

                // Newer sections were visited first; fill in gaps from older ones.
                for ((num, entry) in sectionEntries) {
                    if (num !in merged) merged[num] = entry
                }
                if (newestTrailer == null) newestTrailer = section.trailer
                // /Prev and /XRefStm are byte offsets, which in a source may pass 2 GiB (7.5.5, 7.5.8.4).
                val prev = section.trailer.getInt("Prev") ?: -1L
                startOffset = prev
                safetyCounter++
            }
            if (startOffset >= 0 && safetyCounter >= MAX_PREV_HOPS) {
                kiteWarn { "xref: more than $MAX_PREV_HOPS sections; the older ones are not read" }
            }
            val trailer = newestTrailer
                ?: throw PdfFormatException("No xref section yielded a trailer")
            return io.github.yuroyami.kitepdf.parser.XrefAndTrailer(merged, trailer)
        }

        /**
         * A backstop on /Prev chain length, far above any real file: the cycle guard ends a loop,
         * and each section takes bytes of the file. At 32 a long-lived signed form, which adds a
         * section for each save, signature and timestamp, lost its oldest objects silently (#810).
         */
        private const val MAX_PREV_HOPS = 100_000

        /** Bound on page-tree recursion depth. The bound guards against adversarial or cyclic /Kids. */
        private const val MAX_PAGE_TREE_DEPTH = 50

        /**
         * How many kids of the page tree may name an object that the tree named before. A book repeats
         * a cover or a blank page a few times, and a form its page once for each copy.
         */
        private const val MAX_REPEATED_KIDS = 50_000

        /** The most kids of a page tree node that a lookup by `/Count` reads one by one (see [kidsLookLikePages]). */
        private const val CHECKED_KIDS = 8

        /** The page a kid that is no dictionary stands for: nothing but what its parent gives it (#585). */
        private val BLANK_PAGE = PdfDictionary(mapOf("Type" to PdfName("Page")))

        private fun parseHeader(reader: ByteReader): String {
            // The header may have up to 1024 leading bytes of garbage before %PDF-.
            val signature = "%PDF-".encodeToByteArray()
            for (i in 0 until minOf(1024L, reader.sizeLong - signature.size).toInt()) {
                if (reader.matches(signature, at = i)) {
                    val start = i + signature.size
                    val text = CharArray(8) { reader.byteAt(start + it).coerceAtLeast(0).toChar() }.concatToString()
                    return versionNumber(text) ?: throw PdfFormatException("PDF header without a version")
                }
            }
            throw PdfFormatException("PDF header not found")
        }

        /** The version number that [text] starts with, such as `1.4` of `1.4 %comment`, or null (#1168). */
        private fun versionNumber(text: String): String? = VERSION_NUMBER.find(text)?.value

        private val VERSION_NUMBER = Regex("^[0-9]+\\.[0-9]+")

        private fun isLaterVersion(a: String, b: String): Boolean {
            val (majorA, minorA) = a.split('.').map { it.toLongOrNull() ?: 0L }
            val (majorB, minorB) = b.split('.').map { it.toLongOrNull() ?: 0L }
            return if (majorA != majorB) majorA > majorB else minorA > minorB
        }
    }
}

/**
 * Attributes inherited down the page tree (ISO 32000-1 §7.7.3.4): a child
 * page that doesn't set its own /MediaBox, /CropBox, /Resources, or /Rotate
 * inherits from the nearest ancestor that does.
 */
internal data class PageInheritable(
    val mediaBox: PdfArray? = null,
    val cropBox: PdfArray? = null,
    val resources: PdfDictionary? = null,
    val rotate: Long? = null,
) {
    /** Each value may be indirect (ISO 32000-1, 7.3.10), and a missing one is null (#273). */
    fun merge(node: PdfDictionary, refs: IndirectResolver): PageInheritable = PageInheritable(
        mediaBox = missingAsNull { node.getArray("MediaBox", refs) } ?: mediaBox,
        cropBox = missingAsNull { node.getArray("CropBox", refs) } ?: cropBox,
        resources = missingAsNull { node.getDict("Resources", refs) } ?: resources,
        rotate = missingAsNull { node["Rotate"]?.resolve(refs) }?.asLongOrNull() ?: rotate,
    )
}

/**
 * An object that names itself, or a chain of references too deep to follow. The file is as its
 * writer made it, so this is no sign of a wrong cross-reference table, and starts no repair (#1169).
 */
private class ResolutionLimitException(message: String) : RuntimeException(message)

/** How many pages keep their decoded content and text at once (#819). */
private const val PAGES_WITH_CACHES = 32

/** The bytes of decoded content and text those pages keep together, past which the ones used longest ago drop theirs. */
internal const val PAGE_CACHE_BYTES: Long = 16L shl 20

/** The bytes of stream objects a document keeps resolved, past which the first resolved leave (#820). */
private const val OBJECT_STREAM_BYTES: Long = 32L shl 20
