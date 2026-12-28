package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.font.VerticalForms
import io.github.yuroyami.kitepdf.svg.SvgFrame
import io.github.yuroyami.kitepdf.svg.SvgImage
import io.github.yuroyami.kitepdf.svg.SvgTextContent

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.KiteXmlError

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteResourceSource
import io.github.yuroyami.kitepdf.core.zip.ZipReader

import io.github.yuroyami.kitepdf.epub.css.BoxShadow
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Direction
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.ObjectFit
import io.github.yuroyami.kitepdf.epub.css.READER_ALIGN_PROPERTY
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import io.github.yuroyami.kitepdf.epub.css.StyleRule
import io.github.yuroyami.kitepdf.epub.css.TextOrientation
import io.github.yuroyami.kitepdf.epub.css.UnderlinePosition
import io.github.yuroyami.kitepdf.epub.css.UnderlineSide
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.epub.css.CssBackgroundLayer
import io.github.yuroyami.kitepdf.epub.css.CssBackgroundImage
import io.github.yuroyami.kitepdf.epub.css.CssColor
import io.github.yuroyami.kitepdf.epub.css.GradientStop
import io.github.yuroyami.kitepdf.epub.css.grownRadii
import io.github.yuroyami.kitepdf.epub.css.innerRadii
import io.github.yuroyami.kitepdf.epub.css.Edge
import io.github.yuroyami.kitepdf.epub.css.WritingMode
import io.github.yuroyami.kitepdf.epub.css.roundedRect
import io.github.yuroyami.kitepdf.epub.css.hasDepth
import io.github.yuroyami.kitepdf.epub.css.onPage
import io.github.yuroyami.kitepdf.epub.css.spaceMatrix
import io.github.yuroyami.kitepdf.epub.css.transformMatrix
import io.github.yuroyami.kitepdf.epub.script.CssMatrixParser
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteLineEnd
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.epub.script.CanvasImages
import io.github.yuroyami.kitepdf.epub.script.ScriptLeftovers
import io.github.yuroyami.kitepdf.epub.script.SvgPlace
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.KiteMetadata
import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteSearchHit
import io.github.yuroyami.kitepdf.core.KiteTextRange
import io.github.yuroyami.kitepdf.core.KiteTextRangeHits
import io.github.yuroyami.kitepdf.core.KiteSearchOptions
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.KiteTextBlock
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteDecodedImages
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.NoopCanvas
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.epub.write.BookChanges
import io.github.yuroyami.kitepdf.epub.write.ConvertedBook
import io.github.yuroyami.kitepdf.epub.write.EpubBook
import io.github.yuroyami.kitepdf.epub.write.EpubEditor
import io.github.yuroyami.kitepdf.core.render.layerBox
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * A parsed EPUB, reflowed onto fixed-size pages and rendered through the shared
 * [KiteCanvas] the PDF engine uses. The second document handler on :kitepdf-core.
 *
 * Pipeline: [ZipReader] unzips the OCF container; [HtmlParser] builds a DOM per
 * spine document; the CSS cascade ([StyleResolver], via [BoxBuilder]) turns each
 * into a [LayoutBox] tree; [BoxLayout] resolves the box model (margins, borders,
 * padding, width, inline line breaking with justification) into document-space
 * geometry; [Paginator] slices it into pages; and [EpubPage] paints backgrounds,
 * borders, text and images.
 */
public class EpubDocument internal constructor(
    private val parsed: ParsedEpub,
    /** Page size, font size and margin. Change at runtime via [withSettings]. */
    public val settings: EpubSettings,
    private val pageStart: KiteBookmark.Flow? = null,
) : KiteDocument {

    internal val zip: ZipReader get() = parsed.zip

    /** The standalone SVG whose scripts run through this book, or null for a book (#1377). */
    internal var stage: SvgStage? = null

    init {
        parsed.remote.retain()
    }

    private var closed = false

    /**
     * Ends this document's share of the book (#887). The documents that [withSettings] makes share
     * one parse and one store of remote resources, so the fetches it started are cancelled when the
     * last document over the book closes, not when the first does. Drops the chapters this
     * document laid out. Safe to call twice; a fetch asked for after it starts nothing.
     */
    override fun close() {
        if (!tableLock.withLock { if (closed) false else { closed = true; true } }) return
        tableLock.withLock {
            for (c in parsed.spineIndices) live[c] = null
            liveBytes = 0L
        }
        parsed.remote.release()
    }

    /**
     * An editor over the book as it was opened, to change it and save it as an EPUB (#1375). A book
     * from [openFb2], [openMobi], [openChm], [openHtml] or [openText] becomes an EPUB 3 book in it. This
     * document stays as it is. Keep the source of the book open until the last save.
     */
    public fun edit(): EpubEditor = EpubEditor(BookChanges(EpubBook.open(parsed.zip)).also { if (ConvertedBook.isOne(it.book)) ConvertedBook(it).finish() })

    /**
     * The digital signatures of the book in the order of `META-INF/signatures.xml` (EPUB 3.3,
     * 4.2.6.3.6). [EpubSignature.validate] checks one, and an
     * [EpubSigner][io.github.yuroyami.kitepdf.epub.write.EpubSigner] adds one.
     */
    public val signatures: List<EpubSignature> by lazy { EpubSignature.of(parsed.zip) }

    /** Whether the book came from [openFb2], [openMobi], [openChm], [openHtml] or [openText], so that [edit] makes a new EPUB of it. */
    @io.github.yuroyami.kitepdf.core.KiteRawApi
    public val isConverted: Boolean by lazy { ConvertedBook.isOne(EpubBook.open(parsed.zip)) }

    /** EPUB-specific metadata (title, authors, cover path, reading direction). */
    public val epubMetadata: EpubMetadata get() = parsed.metadata

    /** Whether the end of the EPUB file is missing. [missingChapters] says which chapters went with it (#1438). */
    override val isCutOff: Boolean get() = parsed.zip.isCutOff

    /**
     * The files that the reading order of the book names and the archive does not hold, as paths in the
     * archive. The book leaves those chapters out. Empty for a whole book.
     */
    public val missingChapters: List<String> get() = parsed.missing

    /** Navigation tree from EPUB 3 nav.xhtml or EPUB 2 toc.ncx (empty if none). */
    public val tableOfContents: TableOfContents get() = parsed.navigation.contents

    /**
     * The pages of the print edition that the book marks, in reading order, each with the label that
     * is printed on it: the `page-list` of an EPUB 3 book, or the `pageList` of `toc.ncx` (#1219).
     * Empty when the book marks none. To go to a page, give [bookmarkOf] the entry's `href` with its
     * fragment, and [printPageOf] says which page a place in the book is on.
     */
    public val pageList: List<TocEntry> get() = parsed.navigation.pages

    /**
     * The places that the publisher names, such as the cover, the contents and the start of the
     * text: the `landmarks` of an EPUB 3 book, or the `guide` of an EPUB 2 book (#1219).
     */
    public val landmarks: List<EpubLandmark> get() = parsed.navigation.landmarks

    /**
     * The label of the page of the print edition that [location] shows, or null when [pageList] has
     * nothing up to it (#1219). It is the first page whose mark is on that page of the screen, and
     * without a mark there, the last one before it. Lays out the chapter of [location] and no other.
     */
    public fun printPageOf(location: KiteLocation): String? {
        val chapter = location.chapter
        var before: String? = null
        for (mark in pageList) {
            if (mark.spineIndex < 0 || mark.spineIndex > chapter) continue
            if (mark.spineIndex == chapter) {
                val summary = summaryOf(chapter) ?: return before
                val page = mark.fragment?.let { anchorYIn(summary, it) }?.let { localPageOf(summary, it) } ?: 0
                if (page == location.page) return mark.label
                if (page > location.page) continue
            }
            before = mark.label
        }
        return before
    }

    /** Format-neutral title/authors/language for [KiteDocument] viewers. */
    override val metadata: KiteMetadata
        get() = KiteMetadata(
            title = parsed.metadata.title,
            authors = parsed.metadata.creators,
            language = parsed.metadata.language,
            rightToLeft = parsed.metadata.rightToLeft,
        )

    /**
     * Format-neutral outline for [KiteDocument] viewers: [tableOfContents] with
     * each href turned into a [KiteBookmark] target.
     *
     * Building this lays nothing out, so a table of contents opens instantly on
     * a book that is still paginating. `pageIndex` is filled in only once the
     * book is fully laid out; navigate by `target` and the viewer prepares that
     * one chapter on tap.
     */
    override val outline: List<KiteOutlineItem>
        get() {
            val resolved = isComplete
            // One list for each state of the book, so a panel that reads it on every
            // recomposition neither builds it nor flattens it again (#391). A script edit or a
            // :target change lays a chapter out again, so the state counts the shared book's tree
            // revision and its pages too, or later entries kept the old page numbers (#888).
            val key = OutlineKey(resolved, parsed.treeRevision, knownPageCount)
            outlineCache?.let { (forKey, list) -> if (forKey == key) return list }
            fun href(e: TocEntry): String? =
                e.href?.let { if (e.fragment != null) "$it#${e.fragment}" else it }
            fun map(e: TocEntry): KiteOutlineItem = KiteOutlineItem(
                title = e.label,
                pageIndex = if (resolved) href(e)?.let { pageIndexOfHref(it) } else null,
                children = e.children.map(::map),
                target = href(e)?.let { bookmarkOf(it) },
            )
            return parsed.navigation.contents.entries.map(::map).also { outlineCache = key to it }
        }

    /** What an [outline] was built for: whether the book was laid out, its tree revision and its page count. */
    private data class OutlineKey(val resolved: Boolean, val revision: Int, val pages: Int)

    /** The last [outline], and the state of the book it was built for. */
    @kotlin.concurrent.Volatile
    private var outlineCache: Pair<OutlineKey, List<KiteOutlineItem>>? = null

    public val pageWidth: Double get() = settings.pageWidth
    public val pageHeight: Double get() = settings.pageHeight
    public val fontSize: Double get() = settings.fontSize
    public val margin: Double get() = settings.margin

    private val contentWidth: Double get() = settings.pageWidth - 2 * settings.margin
    private val pageContentHeight: Double get() = settings.pageHeight - 2 * settings.margin

    /**
     * True for a pre-paginated (fixed-layout) book, a roll included: one page per chapter, no
     * reflow. A book that mixes fixed and reflowable chapters is false, and [renditionOf] tells its
     * chapters apart.
     */
    public val isFixedLayout: Boolean get() = parsed.allFixed

    /**
     * How [chapter] asks to be shown: the rendition properties of its spine entry, and the
     * book's for the rest. A chapter whose layout is [EpubLayout.PRE_PAGINATED] is one page at
     * the size it declares, and the others reflow, in the same book (#37).
     *
     * @throws IndexOutOfBoundsException when [chapter] is not a chapter of the book.
     */
    public fun renditionOf(chapter: Int): EpubRendition = parsed.renditions[chapter]

    /** The flow that the book's `rendition:flow` and `rendition:layout` ask for, as [settings] allow (#693). */
    override val readingFlow: io.github.yuroyami.kitepdf.core.KiteReadingFlow get() {
        val rendition = epubMetadata.rendition
        if (rendition.isRoll) return io.github.yuroyami.kitepdf.core.KiteReadingFlow.ROLL
        if (settings.scrolled == false) return io.github.yuroyami.kitepdf.core.KiteReadingFlow.PAGED
        return when (rendition.flow) {
            EpubFlow.SCROLLED_CONTINUOUS -> io.github.yuroyami.kitepdf.core.KiteReadingFlow.SCROLLED_CONTINUOUS
            EpubFlow.SCROLLED_DOC -> io.github.yuroyami.kitepdf.core.KiteReadingFlow.SCROLLED_DOC
            EpubFlow.AUTO, EpubFlow.PAGINATED ->
                if (settings.scrolled == true) io.github.yuroyami.kitepdf.core.KiteReadingFlow.SCROLLED_CONTINUOUS
                else io.github.yuroyami.kitepdf.core.KiteReadingFlow.PAGED
        }
    }

    /** The side from the chapter's `rendition:spread` and `rendition:page-spread-*` properties (#693). */
    override fun spreadSideOf(location: KiteLocation, landscape: Boolean): io.github.yuroyami.kitepdf.core.KitePageSide? {
        val rendition = runCatching { renditionOf(location.chapter) }.getOrNull() ?: return null
        when (rendition.spread) {
            EpubSpread.NONE -> return io.github.yuroyami.kitepdf.core.KitePageSide.ALONE
            EpubSpread.LANDSCAPE -> if (!landscape) return io.github.yuroyami.kitepdf.core.KitePageSide.ALONE
            EpubSpread.AUTO, EpubSpread.BOTH -> Unit
        }
        if (location.page != 0) return null
        return when (rendition.pageSpread) {
            EpubPageSpread.LEFT -> io.github.yuroyami.kitepdf.core.KitePageSide.LEFT
            EpubPageSpread.RIGHT -> io.github.yuroyami.kitepdf.core.KitePageSide.RIGHT
            EpubPageSpread.CENTER -> io.github.yuroyami.kitepdf.core.KitePageSide.ALONE
            null -> null
        }
    }

    /**
     * Whether [chapter] is in the book's linear reading order: false when its spine entry says
     * `linear="no"`, as an answer key, a pop-up note or a gallery can (EPUB 3.3, the itemref
     * element; #928). The chapter stays a chapter of the book, so a link, a table of contents entry
     * or a bookmark into it still opens it; a reader may only leave it out when paging through.
     *
     * @throws IndexOutOfBoundsException when [chapter] is not a chapter of the book.
     */
    override fun isLinear(chapter: Int): Boolean = parsed.linear[chapter]

    /**
     * Whether [chapter] is scripted: its manifest item has the `scripted` property, its
     * document has a `script` element (#40), or one of its frames shows a document of the book
     * whose scripts run (#528). Without a script handler such a chapter shows what
     * its markup shows, `noscript` content included; [EpubScriptSession], or `EpubScriptRunner`
     * of `kitepdf-javascript`, runs its scripts over this library's own layout (#235). Reads the
     * chapter's markup once, and does not lay it out.
     *
     * @throws IndexOutOfBoundsException when [chapter] is not a chapter of the book.
     */
    override fun isScripted(chapter: Int): Boolean = parsed.isScripted(chapter)

    /**
     * Where [chapter]'s document breaks the rules of XML, or an empty list for a well-formed one
     * and for one that the manifest serves as `text/html` (#517). EPUB 3.3 requires an XHTML or
     * SVG content document to be well-formed XML, and EPUB Reading Systems 3.3 asks a reading
     * system to treat one that is not as in error. KitePDF still lays out what it can of such a
     * chapter, and `KiteDocView` reports the errors on the chapter's first page. Reads the
     * chapter's markup once, does not lay it out, and gives at most 20 errors.
     *
     * @throws IndexOutOfBoundsException when [chapter] is not a chapter of the book.
     */
    override fun markupErrors(chapter: Int): List<KiteXmlError> = parsed.markupErrors(chapter)

    /** Whether [chapter]'s own document runs scripts, not only the documents of its frames (#528). */
    internal fun hasOwnScripts(chapter: Int): Boolean = parsed.hasOwnScripts(chapter)

    /** The scripted chapters, in reading order (#40). Reads the markup of every chapter once. */
    public val scriptedChapters: List<Int> get() = parsed.spineIndices.filter(parsed::isScripted)

    /**
     * Whether [chapter] names a resource outside the book's container by an `http` or `https`
     * URL (EPUB 3.3, 3.6): its manifest item has the `remote-resources` property (EPUB 3.3, D.6.4),
     * or its markup or styles name one for an image, a video poster, a background or a font (#38).
     * Reads the chapter's markup and styles once, and does not lay it out.
     *
     * @throws IndexOutOfBoundsException when [chapter] is not a chapter of the book.
     */
    public fun hasRemoteResources(chapter: Int): Boolean = parsed.hasRemoteResources(chapter)

    /**
     * Fetches [chapter]'s remote resources through [EpubSettings.resourceFetcher], and returns once
     * each has landed or failed (#38). Only `https` URLs are fetched (EPUB Reading Systems 3.3, 3.3).
     * Returns at once without a fetcher, or for a chapter the book does not have.
     *
     * Layout never waits for the network on its own. An image whose width and height the markup
     * gives keeps that room, and its page paints the picture once its bytes land, which
     * [remoteArrivals] and [EpubPage.remoteVersion] announce. An image without both, and a font,
     * size the layout, so a chapter laid out before they land keeps their absence for the life of
     * this document, which keeps its pages and its page count. [layoutOnly] fetches just those.
     * [awaitLayoutResources] waits for them within a time limit, for a caller that lays [chapter]
     * out next. Without [layoutOnly], it fetches every one the chapter names, an `url()` of a rule
     * that matches no element included.
     *
     * The fetches belong to the book, not to the caller: cancelling this call stops the wait,
     * and the bytes still land for the next paint and the next document over the book.
     */
    public suspend fun fetchRemoteResources(chapter: Int, layoutOnly: Boolean = false) {
        val fetcher = settings.resourceFetcher ?: return
        if (chapter !in parsed.spineIndices) return
        val refs = parsed.remoteRefs(chapter)
        val pending = (if (layoutOnly) refs.layout else refs.all).mapNotNull { parsed.remote.request(it, fetcher) }
        for (fetch in pending) fetch.await()
    }

    /**
     * Fetches the remote resources that size [chapter]'s layout, its fonts and its images without
     * both a width and a height, and waits at most [wait] for them, for a caller that lays
     * [chapter] out next (#38). Returns once each has landed or failed, or once [wait] has passed,
     * and at once without [EpubSettings.resourceFetcher] or for a chapter the book does not have.
     *
     * A URL is waited for once per book. When a wait runs out, the URLs still in flight are left
     * out of every later wait, of this document and of any other over the book, so a font server
     * that hangs delays the first chapter that names the font by [wait], and not each chapter
     * after it (#492). Their fetches go on, and what lands shows in the next document over
     * the book, since this one keeps the layout it made without it. The viewer of
     * `kitepdf-compose-viewer` waits two seconds before it lays a chapter out.
     */
    override suspend fun awaitLayoutResources(chapter: Int, wait: Duration) {
        val fetcher = settings.resourceFetcher ?: return
        if (chapter !in parsed.spineIndices) return
        parsed.remote.awaitLayout(parsed.remoteRefs(chapter).layout, fetcher, wait)
    }

    /**
     * How many of the book's remote resources have landed, for every document over the book
     * (#38). A viewer collects it, and draws a page again when that page's
     * [EpubPage.remoteVersion] has moved.
     */
    public val remoteArrivals: StateFlow<Int> get() = parsed.remote.arrivals

    /**
     * How many times the book's scripts changed a chapter, for every document over the book
     * (#41). A viewer collects it, takes each chapter's page count again, since a change can add
     * or take pages, and draws a page again when its [EpubPage.chapterVersion] has moved. The
     * document that the scripts run over has the chapter's new pages ready when this moves.
     */
    public val chapterChanges: StateFlow<Int> get() = parsed.chapterChanges

    /** True: a book's links name their places by href (#693). */
    override val resolvesHrefs: Boolean get() = true

    /** The value of [chapterChanges] (#693). */
    override val chapterRevision: Int get() = parsed.chapterChanges.value

    /** The value of [remoteArrivals] (#693). */
    override val resourceRevision: Int get() = parsed.remote.arrivals.value

    override fun onRevision(listener: () -> Unit): () -> Unit {
        // Unconfined runs the listener on the thread that moved the count.
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            kotlinx.coroutines.flow.merge(parsed.chapterChanges.drop(1), parsed.remote.arrivals.drop(1)).collect { listener() }
        }
        return { job.cancel() }
    }

    /** How many times scripts changed [chapter], which its pages answer as [EpubPage.chapterVersion] (#41). */
    internal fun chapterVersionOf(chapter: Int): Int = stage?.version ?: parsed.treeVersion(chapter) + parsed.framesVersion(chapter)

    /**
     * The tree the layout reads for [chapter]: its document as parsed, or the last tree its scripts
     * gave it (#41). The caller must not change it: the layout may be reading it on another thread.
     */
    internal fun chapterTree(chapter: Int): KiteXmlNode.Element = parsed.layoutSpine(chapter).tree

    /**
     * [chapter]'s document as parsed, whatever its scripts made of it since: what a chapter's
     * scripts start from, as a browser loads a page from its file (#498). The caller must not
     * change it.
     */
    internal fun sourceChapterTree(chapter: Int): KiteXmlNode.Element = parsed.spine(chapter).tree

    /** The text of [chapter]'s document, which its scripts' DOM reads for what [sourceChapterTree] drops (#544, #546). */
    internal fun chapterText(chapter: Int): String = parsed.chapterText(chapter)

    /**
     * Whether [other] shows the same book as this document, as one of [withSettings] does: the two
     * share the book's files and what its scripts change (#41). Two documents opened from the same
     * bytes do not.
     */
    public fun sharesBookWith(other: EpubDocument): Boolean = other.parsed === parsed

    /** The book's blob URL store, which every document over it shares (#533). */
    internal val blobUrls: BlobUrlStore get() = parsed.blobs

    /** What the scripts of closed chapters left in the book, which every session over it counts. */
    internal val scriptLeftovers get() = parsed.scriptLeftovers

    /**
     * What a window of [chapter], or of the frame of it that shows [frame], puts in the book: its tree, the
     * canvas images whose hrefs start with [canvases], and the blobs of [blobKey]. An SVG document keeps
     * its tree. It holds the book and not this document.
     */
    internal fun scriptWork(chapter: Int, frame: String?, canvases: String, blobKey: Int): ScriptLeftovers.Work {
        val parsed = parsed
        val isStage = stage != null
        return object : ScriptLeftovers.Work {
            override val chapter: Int get() = chapter
            override val canDrop: Boolean get() = !isStage
            override fun drop() {
                parsed.dropTree(chapter, frame)
                parsed.blobs.unpin(blobKey)
            }
            override fun free() {
                parsed.canvasImages.retainOnly(canvases, emptySet())
                // The blobs of a chapter go by its number, so those of the next tree took their place.
                if (frame != null) parsed.blobs.unpin(blobKey)
            }
        }
    }

    /** The window a script of [chapter] sees, in points: a fixed page's viewport, else a page's content box (#41). */
    internal fun scriptViewportOf(chapter: Int): Pair<Double, Double> = stage?.viewport
        ?: if (parsed.isFixed(chapter)) viewportOf(chapter) else contentWidth to pageContentHeight

    /** The cascade of a script's own tree for [chapter], under the rules the chapter was last laid out with (#41). */
    internal fun scriptStylesOf(chapter: Int): StyleResolver {
        val (width, height) = scriptViewportOf(chapter)
        return resolverFor(parsed.layoutSpine(chapter).rules, width, height, directionFor(chapter), chapter, vertical = !parsed.isFixed(chapter))
    }

    /** The style sheets that [chapter], or the frame of it showing [frame], was last laid out with (#1377). */
    internal fun scriptRulesOf(chapter: Int, frame: String?): List<StyleRule> =
        (if (frame == null) parsed.layoutSpine(chapter) else parsed.frameLayoutSpine(chapter, frame))?.rules.orEmpty()

    /** The scripts of [chapter] run on [clock], and its pages move on it (#1378). */
    internal fun setScriptClock(chapter: Int, clock: () -> Long) {
        stage?.let { it.image.clock = clock } ?: parsed.setScriptClock(chapter, clock)
    }

    internal fun scriptTimeOf(chapter: Int): Long? = parsed.scriptTime(chapter)

    internal fun showsSvg(url: String): Boolean = parsed.namesSvg(url)

    /** What [rules] declare for the elements of [svg], and the font around it, for an outermost `svg` of a script's own tree for [chapter] (#1377). */
    internal fun scriptSvgHostOf(chapter: Int, rules: List<StyleRule>, svg: KiteXmlNode.Element): StyleResolver.LiveSvgHost {
        val (width, height) = scriptViewportOf(chapter)
        return StyleResolver(
            rules, rootSizeOf(chapter), width, directionFor(chapter), height,
            readerRules = readerRulesOf(chapter), useAuthorCss = settings.usePublisherCss, fixedSizeScale = fixedSizeScaleOf(chapter),
        ).liveSvgHost(svg)
    }

    /** The cascade of [chapter] under [rules], in a window [width] by [height] points. */
    private fun resolverFor(rules: List<StyleRule>, width: Double, height: Double, direction: Direction, chapter: Int, vertical: Boolean) = StyleResolver(
        rules, rootSizeOf(chapter), width, direction, height,
        readerRules = readerRulesOf(chapter), useAuthorCss = settings.usePublisherCss, fixedSizeScale = fixedSizeScaleOf(chapter), vertical = vertical,
    )

    /**
     * Where [element], an element of the tree [chapter] was laid out from, is on the first page
     * that shows it, in display space, or null when no page does (#41).
     */
    internal fun scriptBoundsOf(chapter: Int, element: KiteXmlNode.Element): KiteRectangle? {
        for (page in pagesIn(chapter)) page.boundsOf(element)?.let { return it }
        return null
    }

    /** What [href], as an `<a>` of an `<svg>` in [chapter] or in the frame of it showing [frame] writes it, links to (#1377). */
    internal fun svgLinkOf(chapter: Int, frame: String?, href: String): String {
        val dir = frame?.substringBeforeLast('/', "") ?: chapterDir(chapter)
        return resolveLinkHref(href, frame ?: chapterPath(chapter)) { resolvePath(dir, it) }
    }

    /** The place of [svg], an outermost `<svg>` of the tree [chapter] was laid out from, on the first page that shows it (#1377). */
    internal fun scriptSvgPlaceOf(chapter: Int, frame: String?, svg: KiteXmlNode.Element): SvgPlace? {
        if (frame != null) {
            val (width, height) = frameViewportOf(chapter, frame)
            return framePage(chapter, frame, width, height)?.svgPlaceOf(svg)
        }
        for (page in pagesIn(chapter)) page.svgPlaceOf(svg)?.let { return it }
        return null
    }

    /**
     * The innermost element of [chapter] at the point, in display space, on the first page that has
     * more than the chapter's `body` there, with that page (#1377).
     */
    internal fun scriptElementAt(chapter: Int, frame: String?, x: Double, y: Double): KiteXmlNode.Element? {
        val pages = if (frame == null) pagesIn(chapter) else frameViewportOf(chapter, frame).let { (w, h) -> listOfNotNull(framePage(chapter, frame, w, h)) }
        var outer: KiteXmlNode.Element? = null
        for (page in pages) {
            val hit = page.elementAt(x, y) ?: continue
            if (hit.tag != "body" && hit.tag != "html") return hit
            if (outer == null) outer = hit
        }
        return outer
    }

    /** The box that [element] has in the layout of [chapter], as [scriptBoundsOf] finds the element, or null when it has none of its own, such as an inline element (#1249). */
    internal fun scriptBoxOf(chapter: Int, element: KiteXmlNode.Element): LayoutBox? {
        for (page in pagesIn(chapter)) page.boxOf(element)?.let { return it }
        return null
    }

    /** The parts of lines that the chars [from] until [until] of [element]'s own text take, as [scriptBoundsOf] places a box (#1262). */
    internal fun scriptTextRectsOf(chapter: Int, element: KiteXmlNode.Element, from: Int, until: Int): List<KiteRectangle> {
        val out = ArrayList<KiteRectangle>()
        for (page in pagesIn(chapter)) page.textRectsOf(element, from, until, out)
        return out
    }

    /**
     * Lays [chapter] out from [tree] from now on, as its scripts changed it, and tells every
     * viewer of the book once the new pages are ready (#41). [tree] belongs to the layout from
     * here: the caller makes a new one for the next change. This document lays the chapter out
     * on the caller's thread; another document over the book does it when it next needs it.
     */
    internal fun replaceChapterTree(chapter: Int, tree: KiteXmlNode.Element, announce: Boolean = true) {
        require(chapter in parsed.spineIndices) { "no chapter $chapter" }
        stage?.let { return it.replace(tree) }
        val previous = parsed.scriptedSpine(chapter)
        try {
            parsed.replaceTree(chapter, tree)
            prepareChapter(chapter)
        } catch (failure: Throwable) {
            // A tree that does not lay out, as one too deep for the stack, leaves the tree before it
            // in place, and the caller records the failure: a broken book never stops the reader (#955).
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            parsed.restoreTree(chapter, previous)
            runCatching { prepareChapter(chapter) }
            throw IllegalStateException("the chapter's new tree did not lay out: ${failure::class.simpleName}: ${failure.message}", failure)
        }
        if (announce) parsed.announceTreeChange()
    }

    /** Tells the documents over the book that a chapter changed, as [replaceChapterTree] does (#874). */
    internal fun announceTreeChange() {
        parsed.announceTreeChange()
    }

    /**
     * The fragment of [chapter]'s URL without its `#`, percent-encoded as a URL keeps it, or null
     * before the reader reached one (#550). The chapter's scripts read it as `location.hash`, and
     * the element it names is the one `:target` matches.
     */
    public fun fragmentOf(chapter: Int): String? {
        require(chapter in parsed.spineIndices) { "no chapter $chapter" }
        return parsed.fragment(chapter)
    }

    /**
     * Makes [fragment] the fragment of [chapter]'s URL, as a viewer does when the reader goes to a
     * place in the chapter through a link, the table of contents or a bookmark (#550). The element
     * it names becomes the chapter's target. A chapter whose style sheets use `:target` is laid
     * out again, and [chapterChanges] moves; any other chapter keeps its pages. A script session
     * takes the new fragment the next time [EpubScriptHandler.chapterOpened] runs for the chapter,
     * and its scripts get `popstate` and `hashchange` then. Lays out the chapter.
     */
    override fun setFragment(chapter: Int, fragment: String) {
        require(chapter in parsed.spineIndices) { "no chapter $chapter" }
        val normalized = normalizedFragment(fragment)
        if (!parsed.setFragment(chapter, normalized)) return
        // A script session marks the target in its own tree, which it gives the layout.
        if (parsed.treeHeld(chapter) || !usesTarget(chapter)) return
        replaceChapterTree(chapter, withTarget(parsed.layoutSpine(chapter).tree, normalized))
    }

    /** Whether a style rule of [chapter] holds a `:target`, so that a change of target restyles it (#550). */
    internal fun usesTarget(chapter: Int): Boolean = parsed.layoutSpine(chapter).rules.any { rule -> rule.selectors.any { it.usesTarget } }

    /** A script session holds [chapter]'s live tree while [held], and marks its target itself (#550). */
    internal fun holdTree(chapter: Int, held: Boolean): Unit = parsed.holdTree(chapter, held)

    /* ── frames (#528) ─────────────────────────────────────────────────── */

    /** A frame's layout, for one size and one tree version of its document. */
    private data class FrameKey(val chapter: Int, val path: String, val width: Double, val height: Double, val version: Int)

    private val frameLock = KiteLock()

    /** The frames laid out last, the one used least recently first. */
    private val frameRenders = LinkedHashMap<FrameKey, PageRender>()

    /**
     * The document that a frame of [chapter] shows from [href], laid out at [width] by [height]
     * points, or null when the frame shows nothing: a URL outside the book, or no document there.
     * The layout reads the tree that the frame's scripts gave it last.
     */
    internal fun frameRender(chapter: Int, href: String, width: Double, height: Double): PageRender? {
        val path = framePathOf(href) ?: return null
        val key = FrameKey(chapter, path, width, height, parsed.frameVersion(chapter, path))
        frameLock.withLock { frameRenders.remove(key)?.let { frameRenders[key] = it; return it } }
        val laid = layFrame(chapter, path, width, height) ?: return null
        return frameLock.withLock {
            frameRenders.keys.removeAll { it.chapter == chapter && it.path == path && it.version != key.version }
            frameRenders.getOrPut(key) { laid }.also { while (frameRenders.size > MAX_FRAME_RENDERS) frameRenders.remove(frameRenders.keys.first()) }
        }
    }

    /** The path a frame's [href] names in the book, or null for a URL outside it, which shows nothing. */
    private fun framePathOf(href: String): String? {
        if (KiteDataUrl.isDataUrl(href)) return href
        val path = href.substringBefore('#')
        if (path.isEmpty() || (!isBlobUrl(path) && FRAME_SCHEME.containsMatchIn(path))) return null
        return parsed.storedPath(path)
    }

    private fun layFrame(chapter: Int, path: String, width: Double, height: Double): PageRender? {
        val sp = parsed.frameLayoutSpine(chapter, path) ?: return null
        val language = ownLanguageOf(sp.tree) ?: parsed.metadata.language?.takeIf { it.isNotBlank() }
        val resolver = StyleResolver(
            sp.rules, rootSizeOf(chapter), width, directionOf(sp.tree), height,
            readerRules = readerRulesOf(chapter), useAuthorCss = settings.usePublisherCss, fixedSizeScale = fixedSizeScaleOf(chapter), vertical = false,
        )
        val image: (String) -> KiteImageData? = { p -> loadImage(p) { url -> layoutBytes(chapter, url) } }
        val svg: (String) -> SvgImage? = { p -> loadSvg(p) { url -> layoutBytes(chapter, url) } }
        fun shows(p: String) = if (parsed.namesSvg(p)) svg(p) != null else image(p) != null
        val build = BoxBuilder(resolver, sp.path, parsed::mediaTypeOf, true, canvasImages::get, parsed::hasFile, ::shows) { href -> parsed.storedPath(resolvePath(sp.docDir, href)) }.start(sp.tree)
        while (!build.step()) Unit
        val root = checkNotNull(build.box)
        val fonts = if (sp.localFaces.isEmpty()) parsed.fonts else parsed.fonts.with(sp.localFaces)
        BoxLayout(image, svg, height, fonts, language, lineScaleOf(chapter), isSvg = parsed::namesSvg).layout(root, width, height)
        return Paginator.paginateFixed(root, width, height, true)
    }

    /**
     * The page that paints the frame of [chapter] showing [href] at [width] by [height] points,
     * or null when it shows nothing. [ancestors] are the documents of the frames around it, which
     * it does not show again.
     */
    internal fun framePage(chapter: Int, href: String, width: Double, height: Double, ancestors: Set<String> = emptySet(), moment: EpubMoment? = null): EpubPage? {
        val path = framePathOf(href) ?: return null
        if (path in ancestors || ancestors.size >= MAX_FRAME_DEPTH || width <= 0.0 || height <= 0.0) return null
        if (parsed.frameSpine(path) == null) return null
        return EpubPage(this, chapter, 0, width, height, EpubPage.FrameView(path, ancestors + path), moment)
    }

    /**
     * The size of the frame of [chapter] that shows [path], in points: its content box on the
     * chapter's pages or in another frame, else the 300 by 150 CSS pixels of a frame that sets none.
     */
    internal fun frameViewportOf(chapter: Int, path: String): Pair<Double, Double> {
        for (page in pagesIn(chapter)) page.frameSize(path)?.let { return it }
        val renders = frameLock.withLock { frameRenders.filterKeys { it.chapter == chapter }.values.toList() }
        for (render in renders) frameSizeIn(render, path)?.let { return it }
        return EMBED_DEFAULT_WIDTH_PT to EMBED_DEFAULT_HEIGHT_PT
    }

    /** The document that the frame of [chapter] showing [path] holds before its scripts run, or null (#528). */
    internal fun frameSourceTree(path: String): KiteXmlNode.Element? = parsed.frameSpine(path)?.tree

    internal fun frameText(path: String): String = parsed.frameText(path)

    internal fun frameVersionOf(chapter: Int, path: String): Int = parsed.frameVersion(chapter, path)

    /** [scriptStylesOf] for the frame of [chapter] showing [path] (#1258). */
    internal fun frameStylesOf(chapter: Int, path: String): StyleResolver {
        val (width, height) = frameViewportOf(chapter, path)
        val sp = parsed.frameLayoutSpine(chapter, path)
        return resolverFor(sp?.rules.orEmpty(), width, height, directionOf(sp?.tree), chapter, vertical = false)
    }

    /** Where [element] of the frame's laid-out tree is in the frame, in the frame's display space (#528). */
    internal fun frameBoundsOf(chapter: Int, path: String, element: KiteXmlNode.Element): KiteRectangle? {
        val (width, height) = frameViewportOf(chapter, path)
        return framePage(chapter, path, width, height)?.boundsOf(element)
    }

    /** [scriptBoxOf] in the frame of [chapter] showing [path] (#1249). */
    internal fun frameBoxOf(chapter: Int, path: String, element: KiteXmlNode.Element): LayoutBox? {
        val (width, height) = frameViewportOf(chapter, path)
        return framePage(chapter, path, width, height)?.boxOf(element)
    }

    /** [scriptTextRectsOf] in the frame of [chapter] showing [path] (#1262). */
    internal fun frameTextRectsOf(chapter: Int, path: String, element: KiteXmlNode.Element, from: Int, until: Int): List<KiteRectangle> {
        val (width, height) = frameViewportOf(chapter, path)
        return ArrayList<KiteRectangle>().also { framePage(chapter, path, width, height)?.textRectsOf(element, from, until, it) }
    }

    internal fun frameUsesTarget(chapter: Int, path: String): Boolean =
        parsed.frameLayoutSpine(chapter, path)?.rules?.any { rule -> rule.selectors.any { it.usesTarget } } == true

    /** Lays the frame of [chapter] showing [path] out from [tree] from now on, and tells every viewer (#528). */
    internal fun replaceFrameTree(chapter: Int, path: String, tree: KiteXmlNode.Element, announce: Boolean = true) {
        parsed.replaceFrameTree(chapter, path, tree)
        if (announce) parsed.announceTreeChange()
    }

    /**
     * The documents in the book that frames and objects of [chapter] show, those inside them
     * included, outermost first, each with the path of the document around it: null for the
     * chapter (#528, #612, #613). Read from the trees the layout has.
     */
    internal fun framesOf(chapter: Int): List<Pair<String, String?>> {
        val out = LinkedHashMap<String, String?>()
        fun scan(tree: KiteXmlNode.Element, dir: String, ancestors: Set<String>, around: String?) {
            val found = ArrayList<String>()
            fun walk(e: KiteXmlNode.Element) {
                embeddedSource(e)?.takeIf { !FRAME_SCHEME.containsMatchIn(it) }?.let { src ->
                    val path = parsed.storedPath(resolvePath(dir, src).substringBefore('#'))
                    if (path !in ancestors && path !in out && path !in found && ancestors.size < MAX_FRAME_DEPTH) found += path
                }
                for (c in e.children) if (c is KiteXmlNode.Element) walk(c)
            }
            walk(tree)
            for (path in found) {
                val sp = parsed.frameLayoutSpine(chapter, path) ?: continue
                out[path] = around
                scan(sp.tree, sp.docDir, ancestors + path, path)
            }
        }
        val sp = parsed.layoutSpine(chapter)
        scan(sp.tree, sp.docDir, setOf(sp.path), null)
        return out.toList()
    }

    /** Whether the document at [path] has scripts that run when a frame shows it (#528). */
    internal fun isScriptedFrame(path: String): Boolean = parsed.isScriptedFrame(path)

    /**
     * The path of the document that [e], an iframe or an object of a document in [dir], shows,
     * or null when it shows none of the book: for an object, none that the book has (#613).
     */
    internal fun frameTargetOf(dir: String, e: KiteXmlNode.Element): String? {
        val src = embeddedSource(e) ?: return null
        val path = framePathOf(if (KiteDataUrl.isDataUrl(src)) src else parsed.storedPath(resolvePath(dir, src))) ?: return null
        return if (e.tag == "object" && !parsed.hasFile(path)) null else path
    }

    /**
     * [chapter]'s media overlay: the clips of its synchronised narration, in document order, or
     * null when the chapter has none (#36). Parsed on first use, without laying the chapter out.
     * [locateFragment] finds each clip's text on the page.
     *
     * @throws IndexOutOfBoundsException when [chapter] is not a chapter of the book.
     */
    public fun mediaOverlayOf(chapter: Int): EpubMediaOverlay? = parsed.mediaOverlay(chapter)

    /**
     * Where the element that [href] names is on screen: the page that shows its first line, and
     * one rectangle per line of it on that page (#36). [href] is a zip path with a fragment, as
     * [EpubOverlayClip.textHref] and [EpubPage.links] give it. An element without text of its own
     * gives its page from the anchor map, with no rectangle. Null when the book has no such
     * chapter or element. Lays out the chapter.
     */
    public fun locateFragment(href: String): EpubFragmentBox? {
        val id = href.substringAfter('#', "").takeIf { it.isNotEmpty() } ?: return null
        val chapter = chapterOfPath(href.substringBefore('#')) ?: return null
        val element = idOf(chapter, id)
        for ((index, page) in pagesIn(chapter).withIndex()) {
            val rects = page.rectsOf(element)
            if (rects.isNotEmpty()) return EpubFragmentBox(KiteLocation(chapter, index), rects)
        }
        val summary = summaryOf(chapter) ?: return null
        val y = anchorYIn(summary, id) ?: return null
        return EpubFragmentBox(KiteLocation(chapter, localPageOf(summary, y)), emptyList())
    }

    /**
     * What a speech engine says for the element that [href] names: the text of that element in
     * reading order, as [EpubPage.readingOrder] gives it, with the pronunciation hints of its
     * spans (#525). A reading aloud speaks it for a media overlay clip without audio. An element
     * over several pages gives the items of each page in turn. Images are left out. Empty when
     * the book has no such chapter or element, or the element has no text. Lays out the chapter.
     */
    public fun readingOrderOf(href: String): List<KiteReadingItem> {
        val id = href.substringAfter('#', "").takeIf { it.isNotEmpty() } ?: return emptyList()
        val chapter = chapterOfPath(href.substringBefore('#')) ?: return emptyList()
        return idOf(chapter, id).let { element -> pagesIn(chapter).flatMap { it.readingItems(element) } }
    }

    /**
     * Marks the element that [href] names as the one being read aloud, as EPUB Reading Systems
     * 3.3, 9.2.3 asks (#525). The element gets the book's `media:active-class`,
     * and the root element of its chapter gets the `media:playback-active-class` while
     * [playing]. One element of the book holds the mark at a time, so a new call takes it off
     * the last one. Null takes it off. A class that the document gave the element itself stays.
     *
     * Only a chapter whose style rules use one of the two classes is laid out again, and
     * [chapterChanges] moves. A chapter whose tree a script session holds is not marked.
     *
     * @return whether the style rules of the chapter use the active class, so the element shows
     *   the book's own style for it.
     */
    public fun markNarration(href: String?, playing: Boolean): Boolean = parsed.narrationLock.withLock {
        val narration = parsed.metadata.narration
        val target = href?.let { h ->
            val id = h.substringAfter('#', "").takeIf { it.isNotEmpty() }
            val chapter = chapterOfPath(h.substringBefore('#'))
            if (id == null || chapter == null) null else NarrationMark(chapter, idOf(chapter, id), playing)
        }
        val old = parsed.narrationMark
        val same = old != null && target != null && old.chapter == target.chapter && old.id == target.id && old.playing == target.playing
        if (!same && (old != null || target != null)) {
            if (old != null && old.chapter != target?.chapter) restyleNarration(old.chapter, old, null)
            parsed.narrationMark = target?.let { restyleNarration(it.chapter, old?.takeIf { o -> o.chapter == it.chapter }, it) }
        }
        target != null && usesClass(target.chapter, narration.activeClass)
    }

    /**
     * Takes [old] off [chapter] and puts [new] on it, in a new tree when the chapter's rules use
     * one of the book's narration classes, and returns [new] with what it added.
     */
    private fun restyleNarration(chapter: Int, old: NarrationMark?, new: NarrationMark?): NarrationMark? {
        val narration = parsed.metadata.narration
        val active = narration.activeClass
        val playback = narration.playbackActiveClass
        if (parsed.treeHeld(chapter) || !(usesClass(chapter, active) || usesClass(chapter, playback))) return new
        val root = copyLayoutTree(parsed.layoutSpine(chapter).tree)
        val document = documentElement(root)
        if (old != null) {
            if (old.activeAdded && active != null) elementWithId(root, old.id)?.let { removeClass(it, active) }
            if (old.playbackAdded && playback != null) removeClass(document, playback)
        }
        val marked = new?.copy(
            activeAdded = active != null && elementWithId(root, new.id)?.let { addClass(it, active) } == true,
            playbackAdded = playback != null && new.playing && addClass(document, playback),
        )
        replaceChapterTree(chapter, root)
        return marked
    }

    /** The `html` element of a layout tree. */
    private fun documentElement(root: KiteXmlNode.Element): KiteXmlNode.Element =
        if (root.tag == "html") root else root.children.firstOrNull { it is KiteXmlNode.Element && it.tag == "html" } as? KiteXmlNode.Element ?: root

    /** Whether a style rule of [chapter] can match on the class [name] (#525). */
    private fun usesClass(chapter: Int, name: String?): Boolean =
        name != null && parsed.layoutSpine(chapter).rules.any { rule -> rule.selectors.any { it.mentionsClass(name) } }

    /**
     * The reader-origin cascade layer built from [settings]: universal rules
     * that outrank author-important, so the user's font/color/justify choice
     * always wins. Empty for all-default settings (zero cascade impact).
     */
    private val readerRules: List<StyleRule> by lazy { readerRules(settings.justify) }

    /** [readerRules] for a pre-paginated chapter (#1189). */
    private val fixedReaderRules: List<StyleRule> by lazy { if (settings.justify == null) readerRules else readerRules(justify = null) }

    private fun readerRules(justify: Boolean?): List<StyleRule> {
        val css = buildString {
            settings.fontFamily?.let {
                val fam = when (it) {
                    ReaderFontFamily.SERIF -> "serif"
                    ReaderFontFamily.SANS_SERIF -> "sans-serif"
                    ReaderFontFamily.MONOSPACE -> "monospace"
                }
                append("*{font-family:$fam}")
                // Code keeps its monospace face and columns; what is inside it follows it (#855).
                if (it != ReaderFontFamily.MONOSPACE) append("pre,code,kbd,samp,tt{font-family:monospace}pre *,code *,kbd *,samp *,tt *{font-family:inherit}")
            }
            // A forced text colour could sit on an author background of the same
            // lightness, so the reader drops backgrounds with it (#253).
            settings.textColor?.let { append("*{${io.github.yuroyami.kitepdf.epub.css.READER_COLOR_PROPERTY}:${cssColor(it)};background-color:transparent;background:transparent}") }
            // Body text only: a heading, a table cell or a centred block keeps its own alignment (#855).
            justify?.let { append("body,p,li,dd,dt,blockquote{$READER_ALIGN_PROPERTY:${if (it) "justify" else "start"}}") }
            settings.hyphenate?.let { append("*{hyphens:${if (it) "auto" else "manual"}}") }
        }
        return if (css.isEmpty()) emptyList() else CssParser.parse(css, Origin.READER)
    }

    private fun cssColor(c: RgbColor): String {
        fun hex(v: Double) = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
            .toString(16).padStart(2, '0')
        return "#${hex(c.r)}${hex(c.g)}${hex(c.b)}"
    }

    /* ── chapter state ────────────────────────────────────────────────────── */

    /** Guards the tables below. Never held while a chapter is being laid out. */
    private val tableLock = KiteLock()

    /**
     * The pixels that scripts wrote into canvases, which the pages paint (#610). They live with the
     * parse the chapter trees belong to, so a document made by [withSettings] paints them too (#854).
     */
    internal val canvasImages: CanvasImages get() = parsed.canvasImages

    /** One per chapter, held for that chapter's layout so it happens once. */
    private val chapterLocks: Array<KiteLock> = Array(parsed.spineCount) { KiteLock() }

    /**
     * What a laid-out chapter keeps for good: enough to count its pages, find
     * an anchor, and turn a location into a bookmark and back, without the
     * pages themselves. A few numbers per page, however long the chapter.
     */
    private class ChapterSummary(
        val pageCount: Int,
        /** Document-space top of each page, for anchor and offset lookups. */
        val startYs: DoubleArray,
        /** Characters of text on each page, the unit a flow bookmark counts in. */
        val textLengths: IntArray,
        val readerStartPage: Int,
        /** Element ids in the chapter with their document-space y, in tree order. */
        val anchors: List<Pair<String, Double>>,
        /** Document-space y of the chapter root, where a link to the spine item lands. */
        val rootY: Double,
        /** The size every page of the chapter has, so a page answers it without its pages. */
        val pageWidth: Double,
        val pageHeight: Double,
        /** The margin of the chapter's pages, and whether they are in vertical writing. */
        val margin: Double,
        val vertical: Boolean,
        /** What the chapter's pages cost in memory, by [estimateBytes]. */
        val bytes: Long,
    )

    /** A chapter whose pages are in memory, with what was derived from them. */
    private class LiveChapter(
        val pages: List<PageRender>,
        /** What [pages] cost in memory, by [estimateBytes]. */
        val bytes: Long,
        /** Structured text per page, built on first use, dropped with the pages. */
        val structured: Array<KiteStructuredText?>,
        /** Link rects per page, built on first use, dropped with the pages. */
        val links: Array<List<EpubLink>?>,
        /** The tick of the last use; the smallest is the first to drop. 0 for never used. */
        var lastUse: Long,
    )

    /** One per chapter, null until that chapter has been laid out once. */
    private val summaries = arrayOfNulls<ChapterSummary>(parsed.spineCount)

    /**
     * The chapters whose pages are in memory. A slot goes back to null when
     * [EpubSettings.layoutCacheBytes] needs the room; the chapter is laid out
     * again on its next use (#218).
     */
    private val live = arrayOfNulls<LiveChapter>(parsed.spineCount)

    /** The estimated bytes the live chapters hold, kept under the budget. */
    private var liveBytes = 0L

    /** The chapters on screen, which the budget never drops (#377). */
    private var kept: Set<Int> = emptySet()

    /** The chapters each viewer keeps, under [tableLock]; [kept] is their union (#658). */
    private val keptBy = HashMap<Any, Set<Int>>()

    /** Ticks on every use of a chapter's pages, to stamp [LiveChapter.lastUse]. */
    private var useClock = 0L

    /**
     * One [EpubPage] per location, created with the chapter's summary and kept
     * for the life of the document. A viewer keys its bitmap cache and its
     * state producers on the page object, so a fresh object per lookup was a
     * cache miss and a re-raster on every recomposition (#221).
     */
    private val pageObjects = arrayOfNulls<List<EpubPage>>(parsed.spineCount)

    /**
     * The tree version of [ParsedEpub.treeVersion] that each chapter's summary and pages were laid
     * out from. A chapter whose scripts gave it a newer tree is laid out again (#41).
     */
    private val laidVersions = IntArray(parsed.spineCount)

    // Box tree per spine: depends on font size + column width, so it is built
    // per layout, including the layout that brings a dropped chapter back. The
    // DOM and CSS it is built from are parsed once per chapter and live in
    // ParsedEpub, shared by every re-layout. The tree is most of what a
    // laid-out chapter weighs, so it is never kept past pagination.
    private fun buildDocRoot(chapter: Int, showsPicture: (String) -> Boolean): BlockBox {
        val build = docRootBuild(chapter, showsPicture)
        while (!build.step()) Unit
        return checkNotNull(build.box)
    }

    /**
     * How much the book's absolute font sizes grow in [chapter]: the reader's size against CSS's
     * `medium` of 12 points. A pre-paginated chapter places its text by coordinates, so it keeps them.
     */
    private fun fixedSizeScaleOf(chapter: Int): Double =
        if (parsed.isFixed(chapter)) 1.0 else settings.fontSize / CSS_MEDIUM_PT

    /**
     * The root font size of [chapter]: the reader's, or CSS's `medium` in a pre-paginated chapter,
     * whose text the author placed for that size (#1189).
     */
    private fun rootSizeOf(chapter: Int): Double = if (parsed.isFixed(chapter)) CSS_MEDIUM_PT else settings.fontSize

    /** The reader's own style rules for [chapter]: one whose text is placed by coordinates keeps its alignment (#1189). */
    private fun readerRulesOf(chapter: Int): List<StyleRule> = if (parsed.isFixed(chapter)) fixedReaderRules else readerRules

    /** How much taller the reader makes the lines of [chapter]: not at all in a pre-paginated one (#1189). */
    private fun lineScaleOf(chapter: Int): Double = if (parsed.isFixed(chapter)) 1.0 else settings.lineHeightScale

    /**
     * Whether [chapter]'s layout fits its content to the width of the page: a reflowable page
     * draws nothing past its content box. A pre-paginated chapter places its content by coordinates.
     */
    private fun fitsWidth(chapter: Int): Boolean = !parsed.isFixed(chapter)

    /** [buildDocRoot] as steps, each the next child of a block element (#389). */
    private fun docRootBuild(chapter: Int, showsPicture: (String) -> Boolean, onResolver: (StyleResolver) -> Unit = {}): BoxBuilder.Run {
        val sp = parsed.layoutSpine(chapter)
        val (layoutWidth, layoutHeight) =
            if (parsed.isFixed(chapter)) viewportOf(chapter) else contentWidth to pageContentHeight
        val resolver = StyleResolver(
            sp.rules, rootSizeOf(chapter), layoutWidth, directionFor(chapter), layoutHeight,
            readerRules = readerRulesOf(chapter), useAuthorCss = settings.usePublisherCss, fixedSizeScale = fixedSizeScaleOf(chapter),
            vertical = !parsed.isFixed(chapter),
        )
        onResolver(resolver)
        return BoxBuilder(resolver, sp.path, parsed::mediaTypeOf, parsed.tracksElements(chapter), canvasImages::get, parsed::hasFile, showsPicture) { href -> parsed.storedPath(resolvePath(sp.docDir, href)) }.start(sp.tree)
    }

    /**
     * One chapter's box tree under a fresh root. Layout starts each chapter at
     * y = 0, so a chapter's geometry never depends on the chapters before it.
     */
    private fun chapterRoot(chapter: Int, docRoot: BlockBox): BlockBox =
        BlockBox(ComputedStyle.initial(settings.fontSize, direction = directionFor(chapter)), listOf(docRoot.also { it.onPage = true }))

    private fun fixedSpine(chapter: Int, showsPicture: (String) -> Boolean): FixedSpine? {
        if (!parsed.isFixed(chapter)) return null
        val (w, h) = viewportOf(chapter)
        return FixedSpine(buildDocRoot(chapter, showsPicture), w, h)
    }

    /** A fixed-layout chapter's page size: what it declares, else the reader's. */
    private fun viewportOf(chapter: Int): Pair<Double, Double> =
        parsed.layoutSpine(chapter).viewport?.resolve(settings.pageWidth, settings.pageHeight) ?: (settings.pageWidth to settings.pageHeight)

    /**
     * The document's language: the first chapter's own `lang`, else the OPF
     * `dc:language`. Null falls back to the en-US patterns in [BoxLayout].
     */
    internal val documentLanguage: String? by lazy { languageFor(0) }

    /**
     * The hyphenation language for one chapter: the `lang` / `xml:lang` on
     * that chapter's `<html>` or `<body>` (the parser folds both onto the
     * `lang` key), else the OPF `dc:language`. Each spine document carries its
     * own, so a bilingual anthology hyphenates each chapter with its own
     * patterns. The chapter is already parsed by every caller (pagination has
     * its tree in hand), so this reads nothing new.
     *
     * The fallback to `dc:language` goes beyond EPUB Reading Systems 3.3, 3.7, which says a
     * reading system must not assume a document's language from the package. It stays for
     * hyphenation alone, which runs only when the book or the reader asks for it, so a book
     * whose chapters forgot their `lang` still hyphenates in its language (#564). The base
     * direction does not use it: see [directionFor].
     */
    internal fun languageFor(chapter: Int): String? {
        val tree = if (chapter !in 0 until parsed.spineCount) null else parsed.spine(chapter).tree
        return tree?.let(::ownLanguageOf) ?: parsed.metadata.language?.takeIf { it.isNotBlank() }
    }

    /** The `lang` or `xml:lang` that [tree] gives its `html` or `body` element, or null. */
    private fun ownLanguageOf(tree: KiteXmlNode.Element): String? {
        val html = tree.children.filterIsInstance<KiteXmlNode.Element>()
            .firstOrNull { it.tag == "html" }
        val body = html?.children?.filterIsInstance<KiteXmlNode.Element>()
            ?.firstOrNull { it.tag == "body" }
        return html?.attrs?.get("lang")?.takeIf { it.isNotBlank() }
            ?: html?.attrs?.get("xml:lang")?.takeIf { it.isNotBlank() }
            ?: body?.attrs?.get("lang")?.takeIf { it.isNotBlank() }
            ?: body?.attrs?.get("xml:lang")?.takeIf { it.isNotBlank() }
    }

    /**
     * The direction [chapter] reads in where it declares none, by `dir` or CSS: its own language's,
     * else left to right. The package's `dc:language` has no say, as EPUB Reading Systems 3.3,
     * 3.7 forbids a reading system to assume a document's base direction from the package
     * (#564). The spine's page progression orders the pages and has no say either (#512).
     */
    private fun directionFor(chapter: Int): Direction = directionOf(
        if (chapter !in 0 until parsed.spineCount) null else parsed.spine(chapter).tree,
    )

    /** The direction of a document whose tree is [tree] where it declares none: see [directionFor]. */
    private fun directionOf(tree: KiteXmlNode.Element?): Direction =
        if (isRightToLeftLanguage(tree?.let(::ownLanguageOf))) Direction.RTL else Direction.LTR

    /**
     * The faces [chapter] lays out with: the book's embedded fonts, plus any
     * `@font-face` the chapter declares in its own inline `<style>`. Keeping the
     * inline ones chapter-local is what makes a chapter's layout independent of
     * which chapters were laid out before it.
     */
    private fun fontsFor(chapter: Int): FontRegistry {
        val spine = parsed.layoutSpine(chapter)
        if (parsed.hasRemoteFonts(chapter)) {
            // A remote face is what the chapter's first layout found, for good, so a layout
            // after the budget dropped the chapter shapes its text the same way (#38).
            val faces = (parsed.fontFaceRules + spine.faceRules).mapNotNull { (rule, dir) ->
                parsed.loadFace(rule, dir) { url -> layoutBytes(chapter, url) }
            }
            return FontRegistry(faces)
        }
        val local = spine.localFaces
        return if (local.isEmpty()) parsed.fonts else parsed.fonts.with(local)
    }

    /**
     * Lays out and paginates one chapter, on its own. Every spine item starts
     * on a fresh page, which is what readers expect and what lets a chapter be
     * laid out without the ones before it.
     *
     * Pure: it reads the parse and the settings, and returns new objects. Two
     * calls for the same chapter produce equal pages, so it is safe to run
     * chapters in any order or on any thread.
     */
    private fun paginateChapter(chapter: Int): Laid {
        val layout = ChapterLayout(chapter)
        while (!layout.step()) Unit
        return layout.laid
    }

    /**
     * [paginateChapter] as steps: the parse of the chapter, each child of a block element as its
     * box tree builds, each child of a block in normal flow as it lays out, and the pages.
     * [prepareChapter] with a checkpoint calls the checkpoint between two steps, so that a thread
     * that must draw frames can stop there (#389).
     */
    private inner class ChapterLayout(private val chapter: Int) {
        init {
            tableLock.withLock { chapterLayouts++ }
        }

        private val fonts = fontsFor(chapter)
        /** A chapter that scripts run in keeps the boxes a tap can land on (#41). */
        private val hits = parsed.tracksElements(chapter)
        /** Each picture once per layout, however many elements name it (#560). */
        private val images = HashMap<String, KiteImageData?>()
        private val svgs = HashMap<String, SvgImage?>()
        private val image: (String) -> KiteImageData? = { path ->
            if (path in images) images[path] else loadImage(path) { url -> layoutBytes(chapter, url) }.also { images[path] = it }
        }
        private val svg: (String) -> SvgImage? = { path ->
            if (path in svgs) svgs[path] else loadSvg(path) { url -> layoutBytes(chapter, url) }.also { svgs[path] = it }
        }
        private fun shows(path: String): Boolean = if (parsed.namesSvg(path)) svg(path) != null else image(path) != null
        private var stage = 0
        private var build: BoxBuilder.Run? = null
        private var docRoot: BlockBox? = null
        private var root: BlockBox? = null
        private var run: BoxLayout.Run? = null
        private var resolver: StyleResolver? = null
        /** The chapter's own writing mode, once its box tree is built (#507). */
        private var vertical = false
        private var verticalLr = false

        /** The chapter's pages, once [step] has returned true. */
        lateinit var laid: Laid

        /** Takes the next step, and returns true once [laid] is set. */
        fun step(): Boolean {
            when (stage) {
                0 -> {
                    val spine = fixedSpine(chapter, ::shows)
                    if (spine != null) {
                        BoxLayout(image, svg, spine.height, fonts, languageFor(chapter), lineScaleOf(chapter), isSvg = parsed::namesSvg, inFlow = false)
                            .layout(spine.root, spine.width, spine.height)
                        laid = Laid(listOf(Paginator.paginateFixed(spine.root, spine.width, spine.height, hits)), spine.root)
                        return true
                    }
                    // Parsing the chapter's document and its style sheets, once for the book.
                    parsed.spine(chapter)
                }
                1 -> build = docRootBuild(chapter, ::shows) { resolver = it }
                2 -> if (!checkNotNull(build).step()) return false
                3 -> {
                    val built = checkNotNull(checkNotNull(build).box)
                    val mode = checkNotNull(resolver).principalMode
                    resolver = null
                    vertical = mode != WritingMode.HORIZONTAL
                    verticalLr = mode == WritingMode.VERTICAL_LR
                    // Vertical writing swaps the budgets: the inline (line-length) budget is
                    // the page content HEIGHT and each page holds contentWidth of columns.
                    val inlineBudget = if (vertical) pageContentHeight else contentWidth
                    val blockBudget = if (vertical) contentWidth else pageContentHeight
                    val chapterRoot = chapterRoot(chapter, built)
                    build = null
                    docRoot = built
                    root = chapterRoot
                    run = BoxLayout(
                        image, svg, blockBudget, fonts, languageFor(chapter),
                        settings.lineHeightScale, vertical = vertical, isSvg = parsed::namesSvg, fitToWidth = fitsWidth(chapter),
                    ).start(chapterRoot, inlineBudget, blockBudget)
                }
                4 -> if (!checkNotNull(run).step()) return false
                5 -> {
                    val pages = if (!vertical && isScrolled(chapter)) {
                        listOf(Paginator.paginateScrolled(checkNotNull(root), settings.pageWidth, settings.pageHeight, settings.margin, hits))
                    } else Paginator.paginate(
                        checkNotNull(root), settings.pageWidth, settings.pageHeight, settings.margin,
                        vertical = vertical, verticalLr = verticalLr, hits = hits,
                    )
                    // A reader-selected break for paginated reflowable text (EPUB 3.3, 8.3).
                    val cursor = pageStart
                    if (!vertical && !isScrolled(chapter) && cursor != null &&
                        cursor.chapter == chapter && cursor.fragment == null && cursor.charOffset > 0
                    ) {
                        val anchor = pageStartBox(checkNotNull(root), pages, cursor.charOffset)
                        if (anchor != null) {
                            anchor.first.pageStartOffset = anchor.second
                            run = BoxLayout(
                                image, svg, pageContentHeight, fonts, languageFor(chapter),
                                settings.lineHeightScale, isSvg = parsed::namesSvg, fitToWidth = fitsWidth(chapter),
                            ).start(checkNotNull(root), contentWidth, pageContentHeight)
                            stage = 6
                            return false
                        }
                    }
                    finish(pages)
                    return true
                }
                6 -> if (!checkNotNull(run).step()) return false
                else -> {
                    val pages = Paginator.paginate(
                        checkNotNull(root), settings.pageWidth, settings.pageHeight, settings.margin,
                        hits = hits,
                    )
                    finish(pages)
                    return true
                }
            }
            stage++
            return false
        }

        private fun finish(pages: List<PageRender>) {
            // A spine document with nothing to paint contributed no page when the
            // whole book shared one box tree. Keep that: do not invent a blank page.
            // An embedded document is something to show, even with no fallback (#41).
            // So is a chapter that scripts run in, which they may fill once it shows (#41).
            val blank = !hits && pages.size == 1 && pages[0].lines.isEmpty() && pages[0].images.isEmpty() &&
                pages[0].decoBoxes.isEmpty() && pages[0].embedBoxes.isEmpty() &&
                // A page that is only a background, such as a cover on a body with a height, is something to show.
                (pages[0].canvasBox?.borderBoxHeight ?: 0.0) <= 0.0
            laid = Laid(if (blank) emptyList() else pages, checkNotNull(docRoot))
        }
    }

    /** A top-level text cursor; atomic/table/column content keeps its normal pagination. */
    private fun pageStartBox(root: BlockBox, pages: List<PageRender>, offset: Int): Pair<TextBlockBox, Int>? {
        val allowed = HashSet<TextBlockBox>()
        fun visit(box: LayoutBox) {
            when (box) {
                is TextBlockBox -> if (!box.inColumns && box.runs.none { it.box != null } && box.lines.none { it.boxes.isNotEmpty() || it.images.isNotEmpty() || it.maths.isNotEmpty() }) allowed.add(box)
                is BlockBox -> if (!box.inColumns && box.embed == null &&
                    box.style.position == io.github.yuroyami.kitepdf.epub.css.CssPosition.STATIC &&
                    box.style.cssFloat == io.github.yuroyami.kitepdf.epub.css.CssFloat.NONE
                ) for (child in box.children) visit(child)
                else -> Unit
            }
        }
        visit(root)
        var seen = 0
        for (page in pages) for (line in page.lines) {
            if (offset < seen + line.sourceLength) {
                val owner = line.owner ?: return null
                return if (owner in allowed) owner to (line.sourceStart + offset - seen) else null
            }
            seen += line.sourceLength
        }
        return null
    }

    /**
     * True when reflowable [chapter] scrolls as one page: [EpubSettings.scrolled] when the reader
     * set it, else the chapter's `rendition:flow`, its spine entry's over the book's (#505).
     */
    internal fun isScrolled(chapter: Int): Boolean = settings.scrolled ?: when (renditionOf(chapter).flow) {
        EpubFlow.SCROLLED_CONTINUOUS, EpubFlow.SCROLLED_DOC -> true
        EpubFlow.AUTO, EpubFlow.PAGINATED -> false
    }

    /** One chapter's pages with the box tree they came from, for its anchors. */
    private class Laid(val pages: List<PageRender>, val root: BlockBox)

    /* ── the chapter API ──────────────────────────────────────────────────── */

    override val chapterCount: Int get() = parsed.spineCount

    override fun isChapterReady(chapter: Int): Boolean {
        if (chapter !in parsed.spineIndices) return false
        // A chapter whose scripts gave it a new tree is laid out again (#41).
        val version = parsed.treeVersion(chapter)
        return tableLock.withLock { summaries[chapter] != null && laidVersions[chapter] == version }
    }

    /**
     * Lays out one chapter. This is where a book's time goes, so it is also the
     * only thing a reader has to wait for: opening at chapter 20 prepares
     * chapter 20, not chapters 0 to 20.
     *
     * Pages laid out this way count as never used: a loader that walks the
     * whole book behind the reader must not push the chapter being read out
     * of the budget, so these are the first to drop.
     */
    override fun prepareChapter(chapter: Int) {
        if (chapter !in parsed.spineIndices) return
        if (isChapterReady(chapter)) return
        // Per-chapter lock: two callers for one chapter share a single layout,
        // two callers for different chapters do not wait on each other.
        chapterLocks[chapter].withLock {
            if (isChapterReady(chapter)) return
            // Read before the layout reads the tree: a tree that changes meanwhile leaves the chapter stale, not wrong (#41).
            val version = parsed.treeVersion(chapter)
            publishPrepared(chapter, paginateChapter(chapter), version)
        }
    }

    /**
     * Lays [chapter] out a step at a time, each step the parse of the chapter, its box tree, a
     * child of a block in normal flow, or its pages, and calls [checkpoint] between two (#389).
     * A viewer on a thread that must draw frames suspends in [checkpoint] once a frame's share
     * of time is used, and the layout goes on after the frame. No lock is held across a
     * checkpoint, so two callers for one chapter may each lay it out; the first to finish
     * publishes its pages, as [prepareChapter] would.
     */
    override suspend fun prepareChapter(chapter: Int, checkpoint: suspend () -> Unit) {
        if (chapter !in parsed.spineIndices) return
        if (isChapterReady(chapter)) return
        val version = parsed.treeVersion(chapter)
        val layout = ChapterLayout(chapter)
        while (!layout.step()) checkpoint()
        chapterLocks[chapter].withLock {
            if (isChapterReady(chapter)) return
            publishPrepared(chapter, layout.laid, version)
        }
    }

    /**
     * Under [chapterLocks]: makes [laid], laid out from tree [version], [chapter]'s pages, counted
     * as never used so the budget drops them first.
     */
    private fun publishPrepared(chapter: Int, laid: Laid, version: Int) {
        val summary = summarize(laid)
        tableLock.withLock {
            summaries[chapter] = summary
            pageObjects[chapter] = pageObjectsFor(chapter, summary, pageObjects[chapter])
            laidVersions[chapter] = version
            publishLive(chapter, laid.pages, summary, lastUse = 0L)
        }
    }

    /**
     * [chapter]'s pages, in memory. Lays the chapter out when they are not,
     * whether never or dropped by the budget, and stamps them used so the
     * budget drops other chapters first.
     */
    private fun livePages(chapter: Int): List<PageRender> {
        fun current(version: Int): List<PageRender>? = tableLock.withLock {
            live[chapter]?.takeIf { laidVersions[chapter] == version }?.let { it.lastUse = ++useClock; it.pages }
        }
        current(parsed.treeVersion(chapter))?.let { return it }
        chapterLocks[chapter].withLock {
            val version = parsed.treeVersion(chapter)
            current(version)?.let { return it }
            val laid = paginateChapter(chapter)
            // The summary and the page objects exist from the first layout of a tree; only a
            // chapter that was never prepared, or whose scripts changed its tree, builds them here.
            val known = tableLock.withLock { summaries[chapter]?.takeIf { laidVersions[chapter] == version } }
            val fresh = if (known == null) summarize(laid) else null
            return tableLock.withLock {
                val summary = if (fresh != null) {
                    summaries[chapter] = fresh
                    pageObjects[chapter] = pageObjectsFor(chapter, fresh, pageObjects[chapter])
                    fresh
                } else {
                    checkNotNull(known)
                }
                laidVersions[chapter] = version
                publishLive(chapter, laid.pages, summary, lastUse = ++useClock)
                laid.pages
            }
        }
    }

    /**
     * One permanent page object per page of [chapter], sized from its summary. A layout of a new
     * tree keeps each object of [previous] whose page is still there at the same size, so a
     * viewer's caches keyed on it stay (#41).
     */
    private fun pageObjectsFor(chapter: Int, summary: ChapterSummary, previous: List<EpubPage>? = null): List<EpubPage> =
        List(summary.pageCount) { i ->
            previous?.getOrNull(i)?.takeIf { it.hasSize(summary.pageWidth, summary.pageHeight) }
                ?: EpubPage(this, chapter, i, summary.pageWidth, summary.pageHeight)
        }

    /** Under [tableLock]: installs [pages] as [chapter]'s live pages, then trims to the budget. */
    private fun publishLive(chapter: Int, pages: List<PageRender>, summary: ChapterSummary, lastUse: Long) {
        live[chapter]?.let { liveBytes -= it.bytes }
        live[chapter] = LiveChapter(pages, summary.bytes, arrayOfNulls(pages.size), arrayOfNulls(pages.size), lastUse)
        liveBytes += summary.bytes
        trimToBudget()
    }

    /**
     * Keeps [chapters] in memory past the budget, so that a gesture or a draw on the screen
     * does not lay a chapter out again on the UI thread (#377). The chapters kept before are
     * dropped again when the budget needs the room.
     */
    override fun keepChapters(chapters: Set<Int>) {
        keepChapters(NO_OWNER, chapters)
    }

    /**
     * Keeps [chapters] for [owner], one of the viewers of this book, beside the chapters of the
     * others: the book keeps them all (#658). An empty set lets go of the owner's.
     */
    override fun keepChapters(owner: Any, chapters: Set<Int>) {
        tableLock.withLock {
            if (chapters.isEmpty()) keptBy.remove(owner) else keptBy[owner] = chapters.toSet()
            kept = keptBy.values.flatMapTo(HashSet()) { it }
            parsed.scriptLeftovers.keep(owner, chapters.toSet())
            trimToBudget()
        }
    }

    /**
     * Under [tableLock]: drops the least recently used chapters until the live
     * set fits [EpubSettings.layoutCacheBytes]. One chapter always stays,
     * however large: a book that is one spine document has nothing smaller
     * to drop. A chapter in [kept] stays too, even past the budget.
     */
    private fun trimToBudget() {
        val budget = settings.layoutCacheBytes
        while (liveBytes > budget) {
            var victim = -1
            var oldest = Long.MAX_VALUE
            var count = 0
            for (c in parsed.spineIndices) {
                val entry = live[c] ?: continue
                count++
                if (c in kept) continue
                if (entry.lastUse < oldest) {
                    oldest = entry.lastUse
                    victim = c
                }
            }
            if (count <= 1 || victim < 0) return
            liveBytes -= live[victim]?.bytes ?: 0L
            live[victim] = null
        }
    }

    /** The summary of [chapter], laying it out first. Null off the spine. */
    private fun summaryOf(chapter: Int): ChapterSummary? {
        if (chapter !in parsed.spineIndices) return null
        prepareChapter(chapter)
        return tableLock.withLock { summaries[chapter] }
    }

    /** What a chapter keeps for good, read off its pages and box tree once. */
    private fun summarize(laid: Laid): ChapterSummary {
        val pages = laid.pages
        val anchors = ArrayList<Pair<String, Double>>()
        // The line of an inline element comes first, since a box around it only gives where its text starts (#1219).
        val boxes = ArrayList<Pair<String, Double>>()
        collectAnchors(laid.root, { id, y -> anchors.add(id to y) }) { id, y -> boxes.add(id to y) }
        anchors.addAll(boxes)
        return ChapterSummary(
            pageCount = pages.size,
            startYs = DoubleArray(pages.size) { pages[it].startY },
            textLengths = IntArray(pages.size) { textLengthOf(pages[it]) },
            readerStartPage = if (pageStart == null) -1 else pages.indexOfFirst { page -> page.lines.any { it.readerPageStart } },
            anchors = anchors,
            rootY = laid.root.y,
            pageWidth = pages.firstOrNull()?.pageWidth ?: settings.pageWidth,
            pageHeight = pages.firstOrNull()?.pageHeight ?: settings.pageHeight,
            margin = pages.firstOrNull()?.margin ?: settings.margin,
            vertical = pages.firstOrNull()?.vertical ?: false,
            bytes = estimateBytes(pages),
        )
    }

    /**
     * What [pages] hold in memory: [BYTES_PER_GLYPH] per glyph (measured on
     * the JVM over the corpus, an estimate everywhere), what every
     * image on them holds and the size of every SVG file they draw, each counted
     * once, and [BYTES_PER_PAGE] for each page. A chapter of SVG images
     * counted as nothing, so no budget ever dropped it (#396).
     */
    private fun estimateBytes(pages: List<PageRender>): Long {
        var glyphs = 0L
        var imageBytes = 0L
        val seen = HashSet<KiteImageData>()
        val seenSvg = HashSet<String>()
        fun count(image: KiteImageData?) {
            if (image != null && seen.add(image)) {
                imageBytes += image.retainedBytes()
            }
        }
        // A floor for the tree the parse of an SVG file keeps: its size in the book.
        fun countSvg(zipPath: String) {
            if (zipPath.isNotEmpty() && seenSvg.add(zipPath)) imageBytes += parsed.sizeOf(zipPath)
        }
        for (page in pages) {
            for (line in page.lines) {
                for (run in line.runs) glyphs += run.glyphs.size
                for (m in line.maths) glyphs += m.box.items.size
                for (im in line.images) {
                    count(im.image)
                    if (im.svg != null) countSvg(im.zipPath)
                }
            }
            for (box in page.images) {
                count(box.image)
                if (box.svg != null) countSvg(box.zipPath)
            }
        }
        return glyphs * BYTES_PER_GLYPH + imageBytes + pages.size * BYTES_PER_PAGE
    }

    /** Whether [chapter]'s document has been read and parsed yet. */
    internal fun isChapterParsed(chapter: Int): Boolean = parsed.isSpineParsed(chapter)

    /** How many stylesheet files this book has parsed, however many chapters link them. */
    internal val stylesheetsParsed: Int get() = parsed.sheetsParsed

    /** How many font files this book has parsed, however many chapters declare them. */
    internal val fontFilesParsed: Int get() = parsed.fontFilesParsed

    /** Whether [chapter]'s pages are in memory right now. For tests and diagnostics. */
    internal fun isChapterLive(chapter: Int): Boolean =
        chapter in parsed.spineIndices && tableLock.withLock { live[chapter] } != null

    /** How many times a chapter was laid out, again after a drop included. For tests and diagnostics. */
    internal var chapterLayouts: Int = 0
        private set

    /** How many chapters hold their pages in memory. For tests and diagnostics. */
    internal val liveChapterCount: Int
        get() = tableLock.withLock { live.count { it != null } }

    /** [chapter]'s page objects, laying it out first. Empty for a chapter off the spine. */
    internal fun pagesIn(chapter: Int): List<EpubPage> {
        if (summaryOf(chapter) == null) return emptyList()
        return tableLock.withLock { pageObjects[chapter] } ?: emptyList()
    }

    override fun pageCountIn(chapter: Int): Int = summaryOf(chapter)?.pageCount ?: 0

    override fun page(location: KiteLocation): EpubPage {
        val pages = pagesIn(location.chapter)
        return pages.getOrNull(location.page)
            ?: throw IndexOutOfBoundsException(
                "no page $location: chapter ${location.chapter} has ${pages.size} page(s)",
            )
    }

    /* ── what a page reads from its chapter ───────────────────────────────── */

    /** Brings [chapter]'s pages into memory, laying the chapter out again if the budget dropped it. */
    internal fun loadChapter(chapter: Int) {
        if (chapter in parsed.spineIndices) livePages(chapter)
    }

    /** Page [index] of [chapter] to paint, in memory, laid out again if it was dropped. */
    internal fun render(chapter: Int, index: Int): PageRender {
        val pages = livePages(chapter)
        pages.getOrNull(index)?.let { return it }
        // A script can take pages from its chapter while a viewer still shows the last of them,
        // which then shows nothing until the viewer has the new page count (#41).
        if (parsed.treeVersion(chapter) > 0) {
            return PageRender(0.0, emptyList(), emptyList(), emptyList(), settings.pageWidth, settings.pageHeight, settings.margin)
        }
        throw IllegalStateException("chapter $chapter laid out to ${pages.size} page(s), page $index expected")
    }

    /**
     * A per-page value derived from its render, kept with the live chapter so
     * it is built once and dropped with the pages. A chapter dropped between
     * the build and the store hands the value back unshared, which is correct
     * and merely unlucky.
     */
    private fun <T : Any> derived(
        chapter: Int,
        index: Int,
        slot: (LiveChapter) -> Array<T?>,
        build: (PageRender) -> T,
    ): T {
        tableLock.withLock { live[chapter]?.let { slot(it).getOrNull(index) } }?.let { return it }
        val page = render(chapter, index)
        val built = build(page)
        return tableLock.withLock {
            val entry = live[chapter] ?: return@withLock built
            // A value is kept only in the layout it was built from: a script edit or a :target
            // change that laid the chapter out again meanwhile has pages of its own (#890).
            if (entry.pages.getOrNull(index) !== page) return@withLock built
            val cells = slot(entry)
            // A page past the end of a chapter that a script shortened keeps nothing (#41).
            if (index !in cells.indices) return@withLock built
            cells[index] ?: built.also { cells[index] = it }
        }
    }

    internal fun structuredTextOf(chapter: Int, index: Int, build: (PageRender) -> KiteStructuredText): KiteStructuredText =
        derived(chapter, index, { it.structured }, build)

    internal fun linksOf(chapter: Int, index: Int, build: (PageRender) -> List<EpubLink>): List<EpubLink> =
        derived(chapter, index, { it.links }, build)

    override val isComplete: Boolean
        get() = tableLock.withLock { summaries.all { it != null } }

    override val knownPageCount: Int
        get() = tableLock.withLock { summaries.sumOf { it?.pageCount ?: 0 } }

    /**
     * The global index of [location]. Null while any earlier chapter is still
     * unlaid, because the pages before it have not been counted yet.
     */
    override fun pageIndexOf(location: KiteLocation): Int? = tableLock.withLock {
        if (location.chapter !in parsed.spineIndices) return@withLock null
        var offset = 0
        for (c in 0 until location.chapter) offset += (summaries[c] ?: return@withLock null).pageCount
        val own = summaries[location.chapter] ?: return@withLock null
        if (location.page !in 0 until own.pageCount) return@withLock null
        offset + location.page
    }

    /** The location of a global index, or null past what is laid out so far. */
    override fun locationOf(pageIndex: Int): KiteLocation? = tableLock.withLock {
        if (pageIndex < 0) return@withLock null
        var remaining = pageIndex
        for (c in parsed.spineIndices) {
            val own = summaries[c] ?: return@withLock null
            if (remaining < own.pageCount) return@withLock KiteLocation(c, remaining)
            remaining -= own.pageCount
        }
        null
    }

    /**
     * The location of the book's page [pageIndex], laying out chapters in order until one holds
     * it. Without the layout the index names no page, and it read as the start of the book (#349).
     * An index past the end gives the last page.
     */
    private fun pageLocation(pageIndex: Int): KiteLocation {
        var remaining = pageIndex.coerceAtLeast(0)
        var last = KiteLocation(0, 0)
        for (c in parsed.spineIndices) {
            val pages = summaryOf(c)?.pageCount ?: continue
            if (remaining < pages) return KiteLocation(c, remaining)
            remaining -= pages
            if (pages > 0) last = KiteLocation(c, pages - 1)
        }
        return last
    }

    /* ── whole-document views (these lay out everything) ──────────────────── */

    private fun prepareAll() {
        for (c in parsed.spineIndices) prepareChapter(c)
    }

    /** `chapterPageOffset[c]` is the global index of chapter `c`'s first page. */
    private fun chapterPageOffsets(): IntArray = tableLock.withLock {
        val offsets = IntArray(parsed.spineCount + 1)
        for (c in parsed.spineIndices) offsets[c + 1] = offsets[c] + (summaries[c]?.pageCount ?: 0)
        offsets
    }

    /**
     * Every page, in reading order. Lays out the whole book; for a big EPUB
     * that is the slow path the chapter API exists to avoid. The objects are
     * the ones [page] answers, and only what the budget keeps stays in memory.
     */
    override val pages: List<EpubPage>
        get() {
            prepareAll()
            return buildList { for (c in parsed.spineIndices) addAll(pagesIn(c)) }
        }

    /** Pages in the whole book. Lays it out; see [pages]. */
    override val pageCount: Int
        get() {
            prepareAll()
            return knownPageCount
        }

    /**
     * A copy of this book re-laid-out with new [settings], reusing the parse (no
     * re-unzip / re-parse of HTML, CSS or fonts). Use for reader controls that
     * change font size, margins or page size at runtime, much cheaper than [open].
     */
    public fun withSettings(settings: EpubSettings): EpubDocument = withSettings(settings, null)

    /**
     * Reflow with an optional [pageStart] for this layout. In horizontal paginated body text,
     * the cursor starts a new page at a safe word boundary. A cursor inside a word moves back
     * to its start. [locate] of the supplied cursor returns that page, even when the word
     * spans several pages at the new size. Earlier text stays on preceding pages.
     *
     * Fixed, scrolled, vertical, table, float, column and atomic inline targets keep ordinary
     * pagination. Fragments and out-of-range offsets are ignored. Only the target chapter is
     * anchored. See [EPUB 3.3, 8.3](https://www.w3.org/TR/epub-33/#sec-reflowable-layouts).
     */
    public fun withSettings(settings: EpubSettings, pageStart: KiteBookmark.Flow?): EpubDocument =
        EpubDocument(parsed, settings, pageStart)

    /** Shorthand for [withSettings] changing only the body font size (points). */
    public fun withFontSize(fontSize: Double): EpubDocument = withSettings(settings.copy(fontSize = fontSize))

    /** Shorthand for [withSettings] changing the page size, e.g. on resize / rotation. */
    public fun withPageSize(pageWidth: Double, pageHeight: Double): EpubDocument =
        withSettings(settings.copy(pageWidth = pageWidth, pageHeight = pageHeight))

    /** Shorthand for [withSettings] changing only the page margin (points). */
    public fun withMargin(margin: Double): EpubDocument = withSettings(settings.copy(margin = margin))

    /**
     * Find [needle] across the book, lazily page by page (a UI can show
     * incremental results). Same matching rules as [KiteStructuredText.search]:
     * case-insensitive by default, line breaks read as one space, a
     * hyphenated line break joins directly, matches never cross blocks.
     * Each hit carries its chapter/page location in this layout and its global
     * page index. The sequence lays the book out a chapter at a time, so the hits of a
     * chapter come before the next one is laid out. The text of each chapter it has read
     * stays in memory, so a later search lays out again only the chapters that hold a hit (#1050).
     */
    public fun search(needle: String, ignoreCase: Boolean = true): Sequence<KiteSearchHit> =
        search(needle, KiteSearchOptions(ignoreCase = ignoreCase))

    /** [search] by [options]: case, whole words and diacritics, as [KiteStructuredText.search] takes them (#943). */
    public fun search(needle: String, options: KiteSearchOptions): Sequence<KiteSearchHit> = sequence {
        if (needle.isEmpty()) return@sequence
        var before = 0
        for (chapter in parsed.spineIndices) {
            // The text is read right after the layout, so the budget must not drop these pages first.
            if (!isChapterReady(chapter)) loadChapter(chapter)
            val pages = pagesIn(chapter)
            val known = searchText(chapter, pages)
            for ((i, page) in pages.withIndex()) {
                if (known.getOrNull(i)?.holds(needle, options) == false) continue
                yieldAll(page.textContent().search(needle, options, pageIndex = before + i, location = page.location))
            }
            before += pages.size
        }
    }

    /** The text of [pages], the pages of [chapter], read once for each tree the chapter had. */
    private fun searchText(chapter: Int, pages: List<EpubPage>): List<PageText> {
        val version = tableLock.withLock {
            searchTexts[chapter]?.takeIf { it.version == laidVersions[chapter] }?.let { return it.pages }
            laidVersions[chapter]
        }
        val texts = pages.map { PageText(it.textContent()) }
        tableLock.withLock { searchTexts[chapter] = ChapterText(version, texts) }
        return texts
    }

    /** The text of the pages of a chapter laid out from its tree of [version]. */
    private class ChapterText(val version: Int, val pages: List<PageText>)

    /** The text of each chapter that a [search] has read, under [tableLock]. It is small beside the pages, and outlives them. */
    private val searchTexts = arrayOfNulls<ChapterText>(parsed.spineCount)

    /** The lines of a page by block, without their places: enough to tell whether a search finds anything there. */
    private class PageText(content: KiteStructuredText) {
        private val blocks = content.blocks.map { block -> block.lines.map { it.text to it.end } }

        /** Asks [KiteStructuredText.search] itself, so that the rules of the match are the same. */
        fun holds(needle: String, options: KiteSearchOptions): Boolean {
            val nowhere = KiteRectangle(0.0, 0.0, 0.0, 0.0)
            val placeless = KiteStructuredText(
                blocks.map { lines -> KiteTextBlock(lines.map { (text, end) -> KiteTextLine(text, nowhere, DoubleArray(text.length + 1), end = end) }) },
            )
            return placeless.search(needle, options).isNotEmpty()
        }
    }

    /* ── href -> page navigation ─────────────────────────────────────────── */

    /**
     * `spinePath` and `spinePath#id` -> zero-based page index. Spine starts map
     * to the page holding the spine root's top; anchors to the page holding
     * their box's top, or for an inline id, the top of its line.
     */
    private var anchorCache: Pair<Int, Map<String, Int>>? = null

    /** [buildAnchorPages], built again once scripts gave a chapter a new tree (#41). */
    private val anchorPages: Map<String, Int>
        get() {
            val revision = parsed.treeRevision
            tableLock.withLock { anchorCache?.takeIf { it.first == revision } }?.let { return it.second }
            val built = buildAnchorPages()
            tableLock.withLock { anchorCache = revision to built }
            return built
        }

    private fun buildAnchorPages(): Map<String, Int> {
        prepareAll()
        val offsets = chapterPageOffsets()
        val map = HashMap<String, Int>()
        parsed.spinePaths.forEachIndexed { i, path ->
            val summary = tableLock.withLock { summaries[i] } ?: return@forEachIndexed
            val base = offsets[i]
            map.getOrPut(path) { base + localPageOf(summary, summary.rootY) }
            for ((id, y) in summary.anchors) map.getOrPut("$path#$id") { base + localPageOf(summary, y) }
        }
        return map
    }

    /** Chapter-local document y to a page index inside that chapter. */
    private fun localPageOf(summary: ChapterSummary, y: Double): Int {
        // A fixed chapter has one page, so it gives 0 here.
        val starts = summary.startYs
        var p = 0
        for (k in starts.indices) if (starts[k] <= y + 1e-9) p = k else break
        return p
    }

    /** The chapter a zip path belongs to, or null when it is not on the spine. */
    private fun chapterOfPath(path: String): Int? =
        parsed.storedPath(path).let { stored -> parsed.spinePaths.indexOfFirst { it == stored } }.takeIf { it >= 0 }

    /**
     * The element an internal link points at, to show a note, a glossary entry or a
     * citation in place instead of turning the page (#227). Reads the markup of the
     * target's chapter only, and does not lay it out.
     *
     * [href] is a link as [EpubPage.links] gives it, `zipPath#fragment`. Returns null for
     * an external URL, a link without a fragment, or a fragment the chapter lacks.
     *
     * ```kotlin
     * val link = page.links.first { it.kind == EpubLinkKind.NOTE_REFERENCE }
     * book.linkTarget(link.href)?.let { note -> showNote(note.text) }
     * ```
     */
    public fun linkTarget(href: String): EpubLinkTarget? {
        val fragment = href.substringAfter('#', "").takeIf { it.isNotEmpty() } ?: return null
        val chapter = chapterOfPath(href.substringBefore('#')) ?: return null
        return linkTargetIn(parsed.layoutSpine(chapter).tree, chapter, href, fragment)
    }

    /** What the link [href] on a page of [chapter] is for. */
    internal fun linkKind(chapter: Int, href: String): EpubLinkKind =
        parsed.layoutSpine(chapter).linkKinds[href] ?: EpubLinkKind.LINK

    /**
     * Where this book's salvage warnings go, each with the page it came from (#899), or null for the
     * process's [io.github.yuroyami.kitepdf.core.KiteWarnings.sink]. Drawing a page and reading its
     * text report here. It must be thread-safe: pages may render at once.
     */
    @kotlin.concurrent.Volatile
    public var warnings: io.github.yuroyami.kitepdf.core.KiteWarningListener? = null

    /**
     * A reading position for an internal href (`chapter3.xhtml#part-two`), built
     * without laying anything out. Resolve it with [locate], which prepares that
     * one chapter. This is the cheap half of following a link.
     */
    override fun bookmarkOf(href: String): KiteBookmark.Flow? {
        val clean = href.trim()
        val chapter = chapterOfPath(clean.substringBefore('#')) ?: return null
        val fragment = clean.substringAfter('#', "").takeIf { it.isNotEmpty() }
        return KiteBookmark.Flow(chapter, charOffset = 0, fragment = fragment)
    }

    /**
     * A position that survives a re-flow: the chapter, plus how far into its
     * text the page starts. Change the font size and the same words keep the
     * same offset, even though they move to another page.
     */
    override fun bookmarkOf(location: KiteLocation): KiteBookmark.Flow {
        val summary = summaryOf(location.chapter) ?: return KiteBookmark.Flow(location.chapter, 0)
        var offset = 0
        for (i in 0 until location.page.coerceAtMost(summary.pageCount)) offset += summary.textLengths[i]
        return KiteBookmark.Flow(location.chapter, offset)
    }

    /**
     * Where [bookmark] sits now. A [KiteBookmark.Flow] prepares its chapter and
     * no other; a fragment wins over an offset, and both clamp into range rather
     * than failing. A [KiteBookmark.Page] counts the pages of the whole book, so
     * it lays out the chapters before its page, in order, and clamps to the last
     * page. Save a book's position as a Flow bookmark, as [bookmarkOf] gives.
     */
    override fun locate(bookmark: KiteBookmark): KiteLocation {
        val chapter = bookmark.chapter.coerceIn(0, (chapterCount - 1).coerceAtLeast(0))
        if (bookmark is KiteBookmark.Page) return pageLocation(bookmark.pageIndex)
        val flow = bookmark as KiteBookmark.Flow
        val summary = summaryOf(chapter) ?: return KiteLocation(chapter, 0)
        val last = summary.pageCount - 1
        if (last < 0) return KiteLocation(chapter, 0)

        flow.fragment?.let { id ->
            val y = anchorYIn(summary, id)
            if (y != null) return KiteLocation(chapter, localPageOf(summary, y))
        }
        if (flow == pageStart && summary.readerStartPage >= 0) return KiteLocation(chapter, summary.readerStartPage)
        if (flow.charOffset <= 0) return KiteLocation(chapter, 0)
        var seen = 0
        for (i in 0..last) {
            val length = summary.textLengths[i]
            if (flow.charOffset < seen + length || i == last) return KiteLocation(chapter, i)
            seen += length
        }
        return KiteLocation(chapter, last)
    }

    /** Where page [index] of [chapter] starts in the chapter's text, as [KiteBookmark.Flow.charOffset] counts, or -1 off the spine. */
    internal fun pageSourceStart(chapter: Int, index: Int): Int {
        val summary = summaryOf(chapter) ?: return -1
        var offset = 0
        for (i in 0 until index.coerceAtMost(summary.pageCount)) offset += summary.textLengths[i]
        return offset
    }

    /** The chapters whose texts [sourceText] keeps, the most recent last (#944). */
    private val sourceTexts = LinkedHashMap<Int, Pair<Int, IntArray>>()

    /**
     * [chapter]'s text by its offsets, one code point for each offset: the char that a page shows
     * there, or a space where none does, as for white space the layout collapsed (#944).
     */
    private fun sourceText(chapter: Int): IntArray {
        // A script that changes the chapter changes its text, so the text is kept for one version of it (#1309).
        val version = chapterVersionOf(chapter)
        tableLock.withLock { sourceTexts[chapter] }?.let { (of, cps) -> if (of == version) return cps }
        val summary = summaryOf(chapter) ?: return IntArray(0)
        val total = summary.textLengths.sum()
        val cps = IntArray(total) { ' '.code }
        for (p in 0 until summary.pageCount) {
            for (block in page(KiteLocation(chapter, p)).textContent().blocks) for (line in block.lines) {
                val offsets = line.sourceOffsets ?: continue
                var k = 0
                while (k < line.text.length) {
                    val c = line.text[k]
                    val pair = c.isHighSurrogate() && k + 1 < line.text.length && line.text[k + 1].isLowSurrogate()
                    val cp = if (pair) 0x10000 + ((c.code - 0xD800) shl 10) + (line.text[k + 1].code - 0xDC00) else c.code
                    val o = offsets[k]
                    if (o in 0 until total) cps[o] = cp
                    k += if (pair) 2 else 1
                }
            }
        }
        tableLock.withLock {
            sourceTexts[chapter] = version to cps
            while (sourceTexts.size > SOURCE_TEXTS) sourceTexts.remove(sourceTexts.keys.first())
        }
        return cps
    }

    private fun textOf(cps: IntArray, from: Int, until: Int): String = buildString {
        for (i in from.coerceIn(0, cps.size) until until.coerceIn(0, cps.size)) {
            val cp = cps[i]
            if (cp < 0x10000) append(cp.toChar()) else append((0xD800 + ((cp - 0x10000) ushr 10)).toChar()).append((0xDC00 + ((cp - 0x10000) and 0x3FF)).toChar())
        }
    }

    /** The text from [start] until [end], the chapters joined by a line break (#944). */
    private fun textBetween(start: KiteBookmark.Flow, end: KiteBookmark.Flow): String = buildString {
        for (chapter in start.chapter..end.chapter) {
            val cps = sourceText(chapter)
            if (chapter > start.chapter) append('\n')
            append(textOf(cps, if (chapter == start.chapter) start.charOffset else 0, if (chapter == end.chapter) end.charOffset else cps.size))
        }
    }

    /**
     * The range of the page at [location] from the flattened char [start] to [endInclusive]: from
     * the first char of the book's text among them to the last (#944).
     */
    override fun textRangeOf(location: KiteLocation, start: Int, endInclusive: Int): KiteTextRange? {
        if (location.chapter !in 0 until chapterCount) return null
        val text = page(location).textContent()
        var from = Int.MAX_VALUE
        var to = -1
        for (i in minOf(start, endInclusive)..maxOf(start, endInclusive)) {
            val o = text.sourceOffsetAt(i)
            if (o < 0) continue
            from = minOf(from, o); to = maxOf(to, o)
        }
        if (to < 0) return null
        // The last char may be the first half of a pair, whose second half has the same offset.
        return textRangeOf(KiteBookmark.Flow(location.chapter, from), KiteBookmark.Flow(location.chapter, to + 1))
    }

    /** The text from [start] until [end], with [RANGE_CONTEXT] characters of context on each side (#944). */
    override fun textRangeOf(start: KiteBookmark.Flow, end: KiteBookmark.Flow): KiteTextRange? {
        if (start.chapter !in 0 until chapterCount || end.chapter !in 0 until chapterCount) return null
        if (end.chapter < start.chapter || end.chapter == start.chapter && end.charOffset <= start.charOffset) return null
        val s = KiteBookmark.Flow(start.chapter, start.charOffset.coerceAtMost(sourceText(start.chapter).size))
        val e = KiteBookmark.Flow(end.chapter, end.charOffset.coerceAtMost(sourceText(end.chapter).size))
        val before = sourceText(s.chapter)
        val after = sourceText(e.chapter)
        return KiteTextRange(
            s, e, collapse(textBetween(s, e)),
            prefix = collapse(textOf(before, s.charOffset - RANGE_CONTEXT, s.charOffset)).trimStart(),
            suffix = collapse(textOf(after, e.charOffset, e.charOffset + RANGE_CONTEXT)).trimEnd(),
        )
    }

    /**
     * Where [range] is in this layout (#944). When its offsets no longer hold its text, its quote
     * is looked for in the chapters it names, the place whose context matches best winning; null
     * when the quote is in none of them.
     */
    override fun locate(range: KiteTextRange): KiteTextRangeHits? {
        val first = range.start.chapter
        val last = range.end.chapter
        if (first !in 0 until chapterCount || last !in first until chapterCount) return null
        val want = collapse(range.text).trim()
        if (want.isEmpty()) return null
        val s = KiteBookmark.Flow(first, range.start.charOffset.coerceAtMost(sourceText(first).size))
        val e = KiteBookmark.Flow(last, range.end.charOffset.coerceAtMost(sourceText(last).size))
        if ((last > first || e.charOffset > s.charOffset) && collapse(textBetween(s, e)).trim() == want) {
            return KiteTextRangeHits(range, hitsBetween(s, e), repaired = false)
        }
        var best: Triple<Int, Int, Int>? = null // chapter, start, end
        var bestScore = -1
        for (chapter in first..last) {
            val cps = sourceText(chapter)
            val (folded, map) = collapseWithMap(textOf(cps, 0, cps.size))
            var at = folded.indexOf(want)
            while (at >= 0) {
                val from = map[at]
                val until = map[at + want.length - 1] + 1
                val score = commonSuffix(collapse(textOf(cps, from - RANGE_CONTEXT * 2, from)).trimEnd(), range.prefix.trimEnd()) +
                    commonPrefix(collapse(textOf(cps, until, until + RANGE_CONTEXT * 2)).trimStart(), range.suffix.trimStart())
                if (score > bestScore) { bestScore = score; best = Triple(chapter, from, until) }
                at = folded.indexOf(want, at + 1)
            }
        }
        val (chapter, from, until) = best ?: return null
        val moved = textRangeOf(KiteBookmark.Flow(chapter, from), KiteBookmark.Flow(chapter, until)) ?: return null
        return KiteTextRangeHits(moved, hitsBetween(moved.start, moved.end), repaired = true)
    }

    /** One hit for each page with text from [start] until [end], in reading order (#944). */
    private fun hitsBetween(start: KiteBookmark.Flow, end: KiteBookmark.Flow): List<KiteSearchHit> {
        val hits = ArrayList<KiteSearchHit>()
        for (chapter in start.chapter..end.chapter) {
            val summary = summaryOf(chapter) ?: continue
            val from = if (chapter == start.chapter) start.charOffset else 0
            val until = if (chapter == end.chapter) end.charOffset else Int.MAX_VALUE
            var pageStart = 0
            for (p in 0 until summary.pageCount) {
                val pageEnd = pageStart + summary.textLengths[p]
                if (pageEnd > from && pageStart < until) {
                    val location = KiteLocation(chapter, p)
                    val text = page(location).textContent()
                    val ranges = text.charRangesOfSource(from, until)
                    val quads = ranges.flatMap { text.quadsFor(it.first, it.last) }
                    if (quads.isNotEmpty()) {
                        hits += KiteSearchHit(pageIndexOf(location) ?: -1, quads, ranges.joinToString(" ") { text.copyText(it.first, it.last) }, location)
                    }
                }
                pageStart = pageEnd
            }
        }
        return hits
    }

    /**
     * The height of the element that [bookmark]'s fragment names, from the top of the page that
     * [locate] gives for it, or null without a fragment, for an id the chapter lacks, and in
     * vertical writing (#505).
     */
    override fun topOf(bookmark: KiteBookmark): Double? {
        val flow = bookmark as? KiteBookmark.Flow ?: return null
        val id = flow.fragment ?: return null
        val summary = summaryOf(flow.chapter.coerceIn(0, (chapterCount - 1).coerceAtLeast(0))) ?: return null
        if (summary.vertical || summary.pageCount == 0) return null
        val y = anchorYIn(summary, id) ?: return null
        return summary.margin + (y - summary.startYs[localPageOf(summary, y)])
    }

    /**
     * Chapter-local y of the element that [fragment] names, or null when the chapter has none. The id
     * is the fragment as written, else the fragment percent-decoded (HTML, 7.4.6.4; #1220).
     */
    private fun anchorYIn(summary: ChapterSummary, fragment: String): Double? {
        val at = summary.anchors.firstOrNull { it.first == fragment }
            ?: percentDecode(fragment).takeIf { it != fragment }?.let { id -> summary.anchors.firstOrNull { it.first == id } }
        return at?.second
    }

    /** The id that [fragment] names in [chapter]: as written when an element has it, else percent-decoded (#1220). */
    private fun idOf(chapter: Int, fragment: String): String {
        val id = percentDecode(fragment)
        return if (id == fragment || elementById(parsed.layoutSpine(chapter).tree, fragment) != null) fragment else id
    }

    /**
     * Characters of the book's text on one page, the unit [KiteBookmark.Flow.charOffset] counts
     * in. It counts characters, not glyphs, so a ligature or an added hyphen moves no position (#434).
     */
    private fun textLengthOf(page: PageRender): Int =
        page.lines.sumOf { it.sourceLength }

    /** Gives [marks] the ids of the inline elements in [box], each with the top of its line, and [sink] those of the boxes. */
    private fun collectAnchors(box: LayoutBox, marks: (String, Double) -> Unit, sink: (String, Double) -> Unit) {
        when (box) {
            is BlockBox -> {
                for (id in box.anchors) sink(id, box.y)
                for (c in box.children) collectAnchors(c, marks, sink)
            }
            is TableBox -> {
                for (id in box.anchors) sink(id, box.y)
                for (r in box.rows) {
                    for (id in r.anchors) sink(id, r.y)
                    for (cell in r.cells) collectAnchors(cell, marks, sink)
                }
            }
            is ImageBox -> for (id in box.anchors) sink(id, box.y)
            // An inline-block that holds blocks keeps its ids in its own boxes (#840).
            is TextBlockBox -> {
                InlineMarks.place(box.marks, box.lines, marks)
                for (line in box.lines) for (b in line.boxes) collectAnchors(b, marks, sink)
            }
            else -> {}
        }
    }

    /**
     * Zero-based page of an internal href: `path.xhtml`, `path.xhtml#id`
     * (paths zip-root-relative, as [EpubPage.links] and [TocEntry] carry
     * them). Null for unknown targets and external URLs. An unknown fragment
     * falls back to its document's first page.
     */
    internal fun pageIndexOfHref(href: String): Int? {
        val clean = href.trim()
        val path = clean.substringBefore('#')
        val frag = clean.substringAfter('#', "")
        return if (frag.isNotEmpty()) anchorPages["$path#$frag"] ?: anchorPages["$path#${percentDecode(frag)}"] ?: anchorPages[path]
        else anchorPages[path]
    }

    /**
     * Zero-based page of an internal href: `path.xhtml` or `path.xhtml#id`,
     * zip-root-relative, exactly as [EpubPage.links] and [TocEntry] carry
     * them. Null for unknown targets and external URLs; an unknown fragment
     * falls back to its document's first page. This is the navigation half
     * of a link tap: viewers scroll to the returned page.
     */
    public fun pageOf(href: String): Int? = pageIndexOfHref(href)

    /**
     * The bytes of the book's file at [path], a zip path as [EpubMedia.sources], [EpubMedia.poster]
     * and [EpubLink.href] give it, or null when the book has no such file. The feed for a player of
     * the book's media (#29). A fragment after `#` is ignored. A `data:` URL, as a page gives one
     * for a resource the document carries in itself, gives the bytes it holds (#514). A file of over
     * 128 MiB gives null: [openResource] reads one of any size.
     */
    public fun resource(path: String): ByteArray? = parsed.read(path)

    /**
     * The file at [path], as [resource] takes it, as a source that reads it piece by piece, or null
     * when the book has no such file. The memory it takes does not grow with the file, so a player can
     * read a long video from it (#1439). A file that the book stores without compression, as most
     * videos are, reads equally fast at any place. In a compressed one, a read behind the last one
     * decodes the file again from its start.
     */
    public fun openResource(path: String): KiteResourceSource? = parsed.open(path)

    /** The media type that the manifest gives the file at [path], or null when it gives none. */
    public fun resourceType(path: String): String? = parsed.mediaTypeOf(path.substringBefore('#'))

    /**
     * The zip path of [chapter]'s document, as [resource] takes it, for a host that reads or shows
     * the chapter's own markup (#41). Throws [IndexOutOfBoundsException] for a chapter the book
     * does not have.
     */
    public fun chapterPath(chapter: Int): String = parsed.spinePaths[chapter]

    /** The samples of the pictures drawn last. The pages hold the files only. */
    private val decodedPictures = KiteDecodedImages(DECODED_PICTURE_BYTES)

    /**
     * The image at [zipPath], or the first item of its manifest fallback chain that decodes (#27).
     * A remote URL in the chain reads the bytes [remote] gives for it (#38). An image without a
     * readable row draws as a placeholder, when nothing after it in the chain has pixels (#1452).
     */
    private fun loadImage(zipPath: String, remote: (String) -> ByteArray?): KiteImageData? {
        var placeholder: KiteImageData? = null
        for (path in listOf(zipPath) + parsed.fallbackPaths(zipPath)) {
            val image = bytesAt(path, remote)?.let { KiteImageData.fromEncodedImage(it, name = path, cache = decodedPictures) }
                ?.withIdentity(parsed.imageIdentities.child(path)) ?: continue
            if (image.kind == KiteImageData.Kind.RAW) return image
            if (placeholder == null) placeholder = image
        }
        return placeholder
    }

    private fun loadSvg(zipPath: String, remote: (String) -> ByteArray?): SvgImage? =
        bytesAt(zipPath, remote)?.let { SvgImage.parse(it) }

    /** The bytes of the file at [path] in the archive, or, for a remote URL, those [remote] gives (#38). */
    private fun bytesAt(path: String, remote: (String) -> ByteArray?): ByteArray? =
        if (isRemoteUrl(path)) remote(path) else parsed.read(path)

    private val pinLock = KiteLock()

    /** Per chapter, the remote bytes its first layout found, by URL; null for a URL that had not landed. */
    private val pinned = arrayOfNulls<HashMap<String, ByteArray?>>(parsed.spineCount)

    /**
     * The bytes of the remote resource [url] as [chapter]'s layout sees them: what had landed when
     * the chapter's first layout asked, for the life of this document (#38). A chapter laid out
     * again after the budget dropped it then makes the same pages, so its page count holds. A miss
     * starts the fetch, so the next document over the book finds the bytes.
     */
    private fun layoutBytes(chapter: Int, url: String): ByteArray? {
        pinLock.withLock { pinned[chapter]?.let { if (it.containsKey(url)) return it[url] } }
        val bytes = parsed.remote.bytes(url)
        if (bytes == null) requestRemote(url)
        return pinLock.withLock {
            val chapterPins = pinned[chapter] ?: HashMap<String, ByteArray?>().also { pinned[chapter] = it }
            if (chapterPins.containsKey(url)) chapterPins[url] else bytes.also { chapterPins[url] = it }
        }
    }

    /**
     * The bytes of the remote resource [url] for a paint of [chapter]: what has landed so far. A
     * miss starts the fetch, and [chapter]'s [EpubPage.remoteVersion] moves when it lands (#38).
     */
    private fun paintBytes(chapter: Int, url: String): ByteArray? {
        parsed.remote.notePainter(url, chapter)
        return parsed.remote.bytes(url) ?: run {
            requestRemote(url)
            null
        }
    }

    /**
     * Whether this document may load the remote [url]: once a script of the book ran, only one that the
     * files of the book name, unless [EpubSettings.remoteResourcesFromScripts] allows the others. An
     * address that a script made can carry whatever the script knows to its server.
     */
    private fun allowsRemote(url: String): Boolean =
        !parsed.scriptsRan || settings.remoteResourcesFromScripts || parsed.namesRemote(url)

    /** Starts the fetch of [url] through this document's fetcher, if it has one and the book may load [url]. */
    private fun requestRemote(url: String) {
        val fetcher = settings.resourceFetcher ?: return
        if (allowsRemote(url)) parsed.remote.request(url, fetcher) else parsed.remote.refuse(url)
    }

    /**
     * [href], a source or a track of a media element, or null for a remote one that only a script named,
     * as a player would load it.
     */
    internal fun mediaAddress(href: String): String? {
        if (!isRemoteUrl(href) || allowsRemote(href.substringBefore('#'))) return href
        parsed.remote.refuse(href.substringBefore('#'))
        return null
    }

    /** Says that scripts of the book run from now on, and calls [refused] with each remote address that they alone name. */
    internal fun scriptsStart(refused: (String) -> Unit): () -> Unit {
        parsed.scriptsRan = true
        return parsed.remote.onRefused(refused)
    }

    /** How many remote resources [chapter] painted before they landed have landed since (#38). */
    internal fun remoteVersionOf(chapter: Int): Int = parsed.remote.versionOf(chapter)

    private val backgroundLock = KiteLock()

    /** Decoded pictures that pages paint by path, oldest use first, within [BACKGROUND_BYTES] (#28). */
    private val backgrounds = LinkedHashMap<String, Any?>()
    private var backgroundBytes = 0L

    /**
     * The picture that [chapter] paints from [zipPath], a decoded raster or a parsed SVG, or null:
     * a `background-image`, or a remote image whose box its markup sized (#38). A page paints
     * these on every render, so the document keeps them within a budget. A remote picture that may
     * still land is not kept, so the paint after it lands finds it.
     */
    internal fun paintPicture(zipPath: String, chapter: Int): Any? {
        backgroundLock.withLock {
            if (backgrounds.containsKey(zipPath)) return backgrounds.remove(zipPath).also { backgrounds[zipPath] = it }
        }
        val remote = isRemoteUrl(zipPath)
        val bytes: (String) -> ByteArray? = { url -> paintBytes(chapter, url) }
        val picture: Any? = if (parsed.namesSvg(zipPath)) loadSvg(zipPath, bytes) else loadImage(zipPath, bytes)
        if (remote && settings.resourceFetcher != null && parsed.remote.mayLand(zipPath) && allowsRemote(zipPath)) return picture
        val size = (picture as? KiteImageData)?.let { it.retainedBytes() } ?: 1024L
        backgroundLock.withLock {
            if (size > BACKGROUND_BYTES) return picture
            backgrounds.remove(zipPath)?.let { backgroundBytes -= sizeOfBackground(it) }
            backgrounds[zipPath] = picture
            backgroundBytes += size
            val oldest = backgrounds.entries.iterator()
            while (backgroundBytes > BACKGROUND_BYTES && oldest.hasNext()) {
                val entry = oldest.next()
                if (entry.key == zipPath) continue
                backgroundBytes -= sizeOfBackground(entry.value)
                oldest.remove()
            }
        }
        return picture
    }

    private fun sizeOfBackground(picture: Any?): Long =
        (picture as? KiteImageData)?.let { it.retainedBytes() } ?: 1024L

    /**
     * Reads a file an `<image>` inside an SVG points at, resolved against the
     * directory that SVG lives in. Fixed-layout comics wrap each page's JPEG
     * in an SVG, so this is how those pages get their picture.
     */
    internal fun svgResource(baseDir: String, href: String, chapter: Int): ByteArray? =
        resolvePath(baseDir, href.substringBefore('#')).let { path ->
            if (isRemoteUrl(path)) paintBytes(chapter, path) else parsed.read(path)
        }

    /** The directory of [chapter]'s own document, for inline SVG references. */
    internal fun chapterDir(chapter: Int): String = parsed.spine(chapter).docDir

    public companion object {
        /**
         * What one laid-out glyph costs, with its share of lines, runs and DOM:
         * measured at 165 to 200 bytes per character on the JVM over the
         * corpus, rounded down because Android objects are smaller.
         */
        private const val BYTES_PER_GLYPH = 160L

        /** A floor for what a page holds besides its glyphs and images: the page and its lists. An estimate. */
        private const val BYTES_PER_PAGE = 2048L

        /** CSS's `medium` font size, 16 px, the size a book's own sizes are written against. */
        private const val CSS_MEDIUM_PT = 12.0

        @Throws(io.github.yuroyami.kitepdf.epub.EpubFormatException::class)
        public fun open(
            bytes: ByteArray,
            pageWidth: Double = 400.0,
            pageHeight: Double = 640.0,
            fontSize: Double = 12.0,
            margin: Double = 36.0,
        ): EpubDocument = open(bytes, EpubSettings(pageWidth, pageHeight, fontSize, margin))

        /**
         * Open [bytes] at [settings]. Reads the container, the OPF and the table
         * of contents; chapters parse and lay out when something asks for them.
         *
         * @throws EpubFormatException when the bytes are not a readable EPUB,
         *   with a message naming the first structural failure (missing
         *   container.xml, missing OPF, empty spine, no readable documents).
         */
        @Throws(io.github.yuroyami.kitepdf.epub.EpubFormatException::class)
        public fun open(bytes: ByteArray, settings: EpubSettings): EpubDocument =
            EpubDocument(ParsedEpub.parse(bytes), settings)

        /**
         * A plain text file as a book (#947): decoded by its BOM, then as UTF-8, then by the
         * WHATWG fallback (windows-1252), each run of blank lines starting a paragraph. Other line
         * breaks are kept, or joined into the paragraph with [joinLines]. A long file splits into
         * chapters at paragraph ends, and a long paragraph at a line end or a space, so the first
         * page shows before the rest is laid out.
         */
        public fun openText(bytes: ByteArray, settings: EpubSettings = EpubSettings(), title: String = "Text", joinLines: Boolean = false): EpubDocument =
            open(io.github.yuroyami.kitepdf.epub.convert.TextBook.convert(bytes, title, joinLines), settings)

        /**
         * An HTML or XHTML page as a book of one chapter (#947), parsed as a `text/html` chapter of
         * a book is. Each style sheet, image, font, script or frame it needs by a relative URL comes
         * from [resources], given the URL as the page writes it, and so do the files that a style
         * sheet needs, by their URL from the page. Without [resources] they are left out. Scripts
         * run only when [settings] asks, as for a book.
         */
        public fun openHtml(bytes: ByteArray, settings: EpubSettings = EpubSettings(), resources: ((String) -> ByteArray?)? = null): EpubDocument =
            open(io.github.yuroyami.kitepdf.epub.convert.HtmlBook.convert(bytes, null, resources), settings)

        /**
         * A FictionBook 2 book (#946), an `.fb2` file or an `.fb2.zip` that holds one, laid out as a
         * book: its title, authors, language and annotation as metadata, each top-level section
         * a chapter, the section titles the table of contents, its `binary` images, and the notes
         * body with the links that go to it.
         *
         * @throws EpubFormatException when [bytes] are not an FB2 book.
         */
        @Throws(EpubFormatException::class)
        public fun openFb2(bytes: ByteArray, settings: EpubSettings = EpubSettings()): EpubDocument {
            val fb2 = if (io.github.yuroyami.kitepdf.epub.convert.Fb2Book.isFb2(bytes)) bytes
            else io.github.yuroyami.kitepdf.epub.convert.Fb2Book.fromZip(bytes) ?: throw EpubFormatException("not a FictionBook 2 file")
            return open(io.github.yuroyami.kitepdf.epub.convert.Fb2Book.convert(fb2), settings)
        }

        /** Whether [bytes] are an FB2 book, or a ZIP that holds one (#946). */
        public fun isFb2(bytes: ByteArray): Boolean =
            io.github.yuroyami.kitepdf.epub.convert.Fb2Book.isFb2(bytes) || io.github.yuroyami.kitepdf.epub.convert.Fb2Book.fromZip(bytes) != null

        /**
         * A Kindle book without DRM (#948), a `.mobi` or an `.azw3`, laid out as a book. A KF8 book,
         * or the KF8 half of a joint file, keeps its XHTML parts, style sheets, images, fonts and
         * table of contents; an older MOBI 6 book is cut into chapters at its page breaks, with its
         * `filepos` links and `recindex` images. The title, authors, language, description and
         * cover come from the EXTH records.
         *
         * @throws EpubFormatException when [bytes] are no MOBI book, when the book is protected by
         *   DRM, which is never removed, or when its text cannot be read.
         */
        @Throws(EpubFormatException::class)
        public fun openMobi(bytes: ByteArray, settings: EpubSettings = EpubSettings()): EpubDocument =
            open(io.github.yuroyami.kitepdf.epub.convert.MobiBook.convert(bytes), settings)

        /** Whether [bytes] are a Palm database of type `BOOKMOBI`: a MOBI, AZW or AZW3 book (#948). */
        public fun isMobi(bytes: ByteArray): Boolean = io.github.yuroyami.kitepdf.epub.convert.MobiBook.isMobi(bytes)

        /**
         * A Windows help file (#1448), a `.chm`, laid out as a book: its HTML pages in the order of its
         * table of contents, with their pictures, style sheets and links, and then the pages that the
         * contents leave out. A page that does not name its encoding is read in the Windows code page of
         * the language of the file. The title and the language come from the file.
         *
         * @throws EpubFormatException when [bytes] are no help file, or a damaged one.
         */
        @Throws(EpubFormatException::class)
        public fun openChm(bytes: ByteArray, settings: EpubSettings = EpubSettings()): EpubDocument =
            open(io.github.yuroyami.kitepdf.epub.convert.ChmBook.convert(bytes), settings)

        /** Whether [bytes] start with `ITSF`, as a Windows help file does (#1448). */
        public fun isChm(bytes: ByteArray): Boolean = io.github.yuroyami.kitepdf.epub.convert.ChmFile.isChm(bytes)

        /** [open], but null instead of [EpubFormatException] on a malformed book. */
        public fun openOrNull(bytes: ByteArray, settings: EpubSettings = EpubSettings()): EpubDocument? =
            try { open(bytes, settings) } catch (_: EpubFormatException) { null }

        /**
         * Open the book in [source] at [settings], holding only the container's directory and the
         * entries that layout reads, so a book larger than the heap opens. Each entry is read from
         * [source] when a chapter, a style sheet, a font or an image needs it, so the caller keeps
         * [source] open until it drops the document, and closes it after.
         *
         * @throws EpubFormatException when the source is not a readable EPUB.
         */
        public fun open(source: KiteByteSource, settings: EpubSettings): EpubDocument =
            EpubDocument(ParsedEpub.parse(source), settings)

        /**
         * Open the book in a container that [zip] has listed already, so that a caller that looked
         * into it first does not list it again (#1057). What [zip] reads from stays open while the
         * document is used.
         *
         * @throws EpubFormatException when the container is not a readable EPUB.
         */
        @Throws(io.github.yuroyami.kitepdf.epub.EpubFormatException::class)
        public fun open(zip: io.github.yuroyami.kitepdf.core.zip.ZipReader, settings: EpubSettings): EpubDocument =
            EpubDocument(ParsedEpub.parse(zip), settings)

        /** [open] from a [KiteByteSource], but null instead of [EpubFormatException] on a malformed book. */
        public fun openOrNull(source: KiteByteSource, settings: EpubSettings = EpubSettings()): EpubDocument? =
            try { open(source, settings) } catch (_: EpubFormatException) { null }

        /**
         * Resolve a relative href against [baseDir], normalizing `.`/`..` + percent-decode. An
         * absolute http or https URL names a resource outside the container, and stays a URL
         * without its fragment (EPUB 3.3, 3.6, #38).
         */
        internal fun resolvePath(baseDir: String, href: String): String {
            val trimmed = href.trim()
            if (isRemoteUrl(trimmed)) return trimmed.substringBefore('#')
            // A data URL carries its resource with it, so it is its own path (#514), and a blob
            // URL names a blob of the book's scripts, which the book's blob URL store holds (#533).
            if (KiteDataUrl.isDataUrl(trimmed) || isBlobUrl(trimmed)) return trimmed
            val clean = percentDecode(href.substringBefore('#').substringBefore('?'))
            val stack = ArrayList<String>()
            if (!clean.startsWith("/") && baseDir.isNotEmpty()) for (seg in baseDir.split('/')) if (seg.isNotEmpty()) stack.add(seg)
            for (seg in clean.split('/')) when (seg) {
                "", "." -> {}
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                else -> stack.add(seg)
            }
            return stack.joinToString("/")
        }

        internal fun percentDecode(s: String): String {
            if ('%' !in s) return s
            val bytes = ArrayList<Byte>(s.length)
            var i = 0
            while (i < s.length) {
                if (s[i] == '%' && i + 2 < s.length) {
                    val hi = hexVal(s[i + 1]); val lo = hexVal(s[i + 2])
                    if (hi >= 0 && lo >= 0) { bytes.add(((hi shl 4) or lo).toByte()); i += 3; continue }
                }
                // The text up to the next escape as one, since a character may be a pair of surrogates.
                val end = s.indexOf('%', i + 1).let { if (it < 0) s.length else it }
                for (b in s.substring(i, end).encodeToByteArray()) bytes.add(b)
                i = end
            }
            return bytes.toByteArray().decodeToString()
        }

        private fun hexVal(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'; in 'a'..'f' -> c - 'a' + 10; in 'A'..'F' -> c - 'A' + 10; else -> -1
        }
    }
}

/** One fixed-layout spine: its box tree plus the declared viewport it renders at. */
internal class FixedSpine(val root: BlockBox, val width: Double, val height: Double)

/** Draws nothing and keeps each SVG that a page paints, with the matrix it paints it under (#523). */
private class SvgPlacements : KiteCanvas by NoopCanvas {
    val placed = ArrayList<Pair<SvgImage, KiteMatrix>>()
}

/**
 * A tappable link region on an [EpubPage]. [rect] is in display space (y-down;
 * y-min stored in [KiteRectangle.bottom]). [href] is either `zipPath#fragment`
 * (internal, resolve with the document's href navigation) or an external URL.
 * [kind] says what the link is for, such as a note reference, which a reader can
 * open in place with [EpubDocument.linkTarget].
 *
 * The page gives the links of its own markup. Make one for a link that comes from elsewhere,
 * such as a web view over an embedded document that opens a link (#41).
 */
public class EpubLink(
    public val rect: io.github.yuroyami.kitepdf.core.KiteRectangle,
    public val href: String,
    public val kind: EpubLinkKind = EpubLinkKind.LINK,
)

/** Generic font family a reader app can force via [EpubSettings.fontFamily]. */
public enum class ReaderFontFamily { SERIF, SANS_SERIF, MONOSPACE }

/**
 * Reader layout settings. All values in points. Change them at runtime with
 * [EpubDocument.withSettings] (or the `withFontSize`/`withPageSize`/`withMargin`
 * shorthands) to re-flow without re-parsing the book.
 *
 * The typography overrides (font family, colors, justification, hyphenation) are applied
 * as a reader-origin cascade layer that outranks author-important CSS: the
 * user's explicit preference beats the publisher's stylesheet. All-default
 * settings change nothing.
 */
public data class EpubSettings(
    val pageWidth: Double = 400.0,
    val pageHeight: Double = 640.0,
    /**
     * Body font size in points. The book's own sizes scale with it: relative ones (`em`, `%`,
     * keywords) follow it, and absolute ones (`pt`, `px`) grow by `fontSize / 12`, so a book that
     * fixes its text at 12pt still grows. A pre-paginated chapter keeps every size: its root is
     * 12 points whatever this says.
     */
    val fontSize: Double = 12.0,
    /** Uniform page margin in points (reflowable books only). */
    val margin: Double = 36.0,
    /**
     * Force the book's text onto a generic family (null = publisher fonts). `pre`, `code`, `kbd`,
     * `samp` and `tt`, and what is inside them, stay monospace, so code keeps its columns (#855).
     */
    val fontFamily: ReaderFontFamily? = null,
    /** Multiplies every line's height (1.0 = as authored). A pre-paginated chapter keeps its own. */
    val lineHeightScale: Double = 1.0,
    /** Force all text to this color (night mode); null = as authored. */
    val textColor: RgbColor? = null,
    /** Painted under everything on every page; null = no page background. */
    val backgroundColor: RgbColor? = null,
    /**
     * true forces justify, false forces start alignment; null = as authored. It reaches body text:
     * the body, paragraphs, list items, definitions and block quotes. Headings, table cells and
     * centred blocks keep the alignment the book gives them, as Readium CSS does (#855), and so
     * does a pre-paginated chapter.
     */
    val justify: Boolean? = null,
    /** False drops the publisher's CSS (author rules + inline styles): UA + reader layers only. */
    val usePublisherCss: Boolean = true,
    /**
     * How much laid-out text the book keeps in memory, as an estimate in bytes.
     *
     * Layout keeps one glyph object per character, so a whole novel costs more
     * than an Android app's heap allows (about 165 bytes per character on the
     * JVM). The chapters the reader has not used for the longest drop their
     * pages first and lay out again on their next use, about a tenth of a
     * second per chapter. Page counts, anchors and bookmarks survive the drop,
     * so navigation never waits. One chapter always stays, so a book that is a
     * single spine document keeps that document whole. 0 keeps only the chapter
     * in use.
     */
    val layoutCacheBytes: Long = 48L * 1024 * 1024,
    /**
     * Hyphenation for the whole book, whatever its CSS says: true breaks long
     * words at line ends, false never does, null follows the book's `hyphens`.
     * Each chapter uses the patterns of its own language. The book is not changed.
     */
    val hyphenate: Boolean? = null,
    /**
     * Fetches the resources that the book names by an absolute `https` URL instead of a file in
     * its container (EPUB 3.3, 3.6, #38). `kitepdf-net` ships one on a Ktor client. Null fetches
     * nothing: a remote image takes its manifest fallback, else keeps the room its markup gives,
     * and a remote font takes the next source of its rule. See [EpubDocument.fetchRemoteResources]
     * for when the bytes count.
     *
     * Once a script of the book runs, only an address that the files of the book name is fetched:
     * see [remoteResourcesFromScripts].
     */
    val resourceFetcher: EpubResourceFetcher? = null,
    /**
     * Whether a reflowable chapter scrolls instead of being cut into pages: true lays each one out
     * as a single page as wide as [pageWidth] and as tall as its content, false always cuts it into
     * pages, and null follows the book's `rendition:flow` (EPUB 3.3, #505). A chapter in vertical
     * writing is always cut into pages, and a pre-paginated chapter is always one page.
     */
    val scrolled: Boolean? = null,
    /**
     * Whether the book's scripts may load resources from addresses of their own through
     * [resourceFetcher], and name a remote source for a media element. A script can put what it knows
     * into such an address, such as the answers of the reader, and so send it to any web server.
     *
     * False, the default, loads only an address that the manifest, the markup or a style sheet of the
     * book names. A script still chooses which of those load, so a book that names many can tell its
     * server a little that way. Any other one gives the `error` event of a picture that does not load,
     * and the `failures` of the script runner name it. A book without scripts does not change.
     */
    val remoteResourcesFromScripts: Boolean = false,
) {
    init {
        require(layoutCacheBytes >= 0L) { "layoutCacheBytes must be >= 0" }
        require(pageWidth.isFinite() && pageWidth > 0.0) { "pageWidth must be finite and > 0" }
        require(pageHeight.isFinite() && pageHeight > 0.0) { "pageHeight must be finite and > 0" }
        require(fontSize.isFinite() && fontSize > 0.0) { "fontSize must be finite and > 0" }
        require(margin.isFinite() && margin >= 0.0) { "margin must be finite and >= 0" }
        require(margin < pageWidth / 2.0 && margin < pageHeight / 2.0) {
            "margin must leave a positive page content area"
        }
        require(lineHeightScale.isFinite() && lineHeightScale > 0.0) {
            "lineHeightScale must be finite and > 0"
        }
    }

    /** What 0.16.0 had, for code that was compiled against it. */
    @Deprecated("Only for code compiled against 0.16.0", level = DeprecationLevel.HIDDEN)
    public constructor(
        pageWidth: Double = 400.0, pageHeight: Double = 640.0, fontSize: Double = 12.0, margin: Double = 36.0,
        fontFamily: ReaderFontFamily? = null, lineHeightScale: Double = 1.0, textColor: RgbColor? = null,
        backgroundColor: RgbColor? = null, justify: Boolean? = null, usePublisherCss: Boolean = true,
        layoutCacheBytes: Long = 48L * 1024 * 1024, hyphenate: Boolean? = null, resourceFetcher: EpubResourceFetcher? = null,
        scrolled: Boolean? = null,
    ) : this(
        pageWidth, pageHeight, fontSize, margin, fontFamily, lineHeightScale,
        textColor, backgroundColor, justify, usePublisherCss, layoutCacheBytes,
        hyphenate, resourceFetcher, scrolled,
        remoteResourcesFromScripts = false,
    )

    /** What 0.16.0 had, for code that was compiled against it. */
    @Deprecated("Only for code compiled against 0.16.0", level = DeprecationLevel.HIDDEN)
    public fun copy(
        pageWidth: Double = this.pageWidth, pageHeight: Double = this.pageHeight, fontSize: Double = this.fontSize,
        margin: Double = this.margin, fontFamily: ReaderFontFamily? = this.fontFamily,
        lineHeightScale: Double = this.lineHeightScale, textColor: RgbColor? = this.textColor,
        backgroundColor: RgbColor? = this.backgroundColor, justify: Boolean? = this.justify,
        usePublisherCss: Boolean = this.usePublisherCss, layoutCacheBytes: Long = this.layoutCacheBytes,
        hyphenate: Boolean? = this.hyphenate, resourceFetcher: EpubResourceFetcher? = this.resourceFetcher,
        scrolled: Boolean? = this.scrolled,
    ): EpubSettings = copy(
        pageWidth, pageHeight, fontSize, margin, fontFamily, lineHeightScale,
        textColor, backgroundColor, justify, usePublisherCss, layoutCacheBytes,
        hyphenate, resourceFetcher, scrolled,
        remoteResourcesFromScripts = remoteResourcesFromScripts,
    )
}

/**
 * One reflowed EPUB page: paints backgrounds/borders, then text lines and images.
 *
 * A page object is permanent (#221) and holds no layout of its own: what it
 * paints comes from [EpubDocument.render], which lays the chapter out again
 * when the memory budget had dropped it (#218). What a viewer asks without
 * painting (size, location) is answered from the constructor, so composing a
 * page never lays anything out.
 */
public class EpubPage internal constructor(
    private val doc: EpubDocument,
    /** The spine item this page belongs to. */
    public val chapter: Int,
    /** This page's index inside its chapter. */
    private val index: Int,
    private val pageWidth: Double,
    private val pageHeight: Double,
    /** The frame this page paints, when it is the page of a frame's document rather than of [chapter] (#528). */
    private val frame: FrameView? = null,
    /** The time that this page shows, for one that [motion] gave, or null for the page as it stands (#1378). */
    private val moment: EpubMoment? = null,
) : KitePage {

    /** The document of a frame of [chapter], and the documents of the frames around it, its own included (#528). */
    internal class FrameView(val path: String, val documents: Set<String>)

    /**
     * The book this page belongs to, for the bytes of its resources: a player that plays an
     * element of [media] reads its sources with [EpubDocument.resource] (#31).
     */
    public val document: EpubDocument get() = doc

    /** The laid-out page, fetched per operation: holding it would defeat the budget. */
    private fun laidOut(): PageRender = frame?.let { doc.frameRender(chapter, it.path, pageWidth, pageHeight) ?: EMPTY_FRAME }
        ?: doc.render(chapter, index)

    /** Whether this page's chapter lays out in a vertical writing mode, and whether its columns run left to right (#863). */
    internal val isVertical: Boolean get() = laidOut().vertical
    internal val isVerticalLr: Boolean get() = laidOut().verticalLr

    /** The content box of the frame showing [path] on this page, in points, or null when the page has none (#528). */
    internal fun frameSize(path: String): Pair<Double, Double>? = frameSizeIn(laidOut(), path)

    /** Paints this frame's page under [ctm], with no page of its own around it (#528). */
    internal fun paintFrame(canvas: KiteCanvas, ctm: KiteMatrix, cancellation: KiteCancellation?) {
        val page = laidOut()
        if (page.vertical) renderVerticalTo(page, canvas, ctm, cancellation, nested = true)
        else renderHorizontalTo(page, canvas, ctm, cancellation, nested = true)
    }

    /**
     * Paints the document that [box] embeds into its content box at ([left], [bottom]), clipped to
     * it, when that is a document of the book: a frame's (#528), or an object's (#612). Answers
     * whether [box] embeds a document.
     */
    private fun paintFrameBox(canvas: KiteCanvas, ctm: KiteMatrix, box: ImageBox, left: Double, bottom: Double, cancellation: KiteCancellation?): Boolean {
        val info = box.embed ?: return false
        // A page paints a bounded number of frames in all, not only a bounded depth of them, as
        // Chromium and WebKit stop adding frames at 1,000: a document that frames another k times,
        // eight levels down, painted k^7 frames (#987). The count rides on the cancellation.
        val budget = cancellation as? FrameBudget ?: FrameBudget(cancellation)
        if (++budget.frames > MAX_FRAMES_PAINTED) return true
        val inner = doc.framePage(chapter, info.href, box.drawWidth, box.drawHeight, frame?.documents ?: setOf(doc.chapterPath(chapter)), moment) ?: return true
        val clip = KitePath.Builder().apply { rectangle(left, bottom, box.drawWidth, box.drawHeight) }.build()
        canvas.pushClip(clip, ctm, evenOdd = false)
        inner.paintFrame(canvas, ctm.concat(KiteMatrix.translation(left, bottom)), budget)
        canvas.popClip()
        return true
    }

    /** The caller's cancellation, and the frames a paint has drawn under it (#987). */
    private class FrameBudget(private val outer: KiteCancellation?) : KiteCancellation {
        var frames = 0
        override fun isCancelled(): Boolean = outer?.isCancelled() == true
    }

    /** Whether this page object has the size [width] by [height], so a new layout of its chapter can keep it (#41). */
    internal fun hasSize(width: Double, height: Double): Boolean = pageWidth == width && pageHeight == height

    /**
     * How many times the book's scripts changed this page's chapter (#41). A viewer that drew the
     * page at another value draws it again; [EpubDocument.chapterChanges] says when to look.
     */
    public val chapterVersion: Int get() = doc.chapterVersionOf(chapter)

    /** [remoteVersion] plus [chapterVersion], which a viewer keys its drawing on (#693). */
    override val contentVersion: Int get() = remoteVersion + chapterVersion

    /** The [links] of this page, each with its [EpubLink.href] and kind (#693). */
    override val hyperlinks: List<io.github.yuroyami.kitepdf.core.KiteLink>
        get() = links.map { link ->
            io.github.yuroyami.kitepdf.core.KiteLink(
                link.rect,
                uri = link.href.takeIf { SCHEME.containsMatchIn(it) },
                href = link.href,
                kind = link.kind.toKite(),
            )
        }

    /**
     * Where [element] is on this page, in display space: its boxes, and the text and images
     * inside it, together. Null when the page shows none of it (#41).
     */
    internal fun boundsOf(element: KiteXmlNode.Element): io.github.yuroyami.kitepdf.core.KiteRectangle? {
        val page = laidOut()
        if (!page.shows(element)) return null
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        fun add(r: io.github.yuroyami.kitepdf.core.KiteRectangle) {
            left = minOf(left, r.left); top = minOf(top, r.bottom); right = maxOf(right, r.right); bottom = maxOf(bottom, r.top)
        }
        val outOfFlow = page.hitBoxes.mapNotNullTo(HashSet()) { box -> box.source?.takeIf { box.style.outOfFlow } }
        fun inside(e: KiteXmlNode.Element?): Boolean {
            var at = e
            while (at != null) {
                if (at === element) return true
                // A float or an absolute box is no part of the box of the element it left (CSSOM View, 6).
                if (at in outOfFlow) return false
                at = at.parent
            }
            return false
        }
        if (!page.vertical) {
            val pageBottom = page.startY + page.pageHeight - 2 * page.margin
            for (box in page.hitBoxes) {
                if (box.source !== element) continue
                val boxTop = maxOf(box.y, page.startY)
                val boxBottom = minOf(box.bottom, pageBottom)
                if (boxBottom < boxTop) continue
                val x = page.margin + box.x
                add(movedRect(KiteRectangle(x, displayY(page, boxTop), x + box.borderBoxWidth, displayY(page, boxBottom)), displayTransformAt(page, box.decoRank)))
            }
        }
        for (line in page.lines) {
            fun rectOf(start: Double, end: Double): KiteRectangle = partOf(page, line, start, end)
            for (run in line.runs) if (!run.isAnnotation && inside(run.element)) {
                fun reach(sides: List<BoxSide>) = sides.reach({ inside(it.element) }) { it.element === element }
                add(rectOf(run.x - reach(run.opens), run.x + run.paintWidth + reach(run.closes)))
            }
            for (image in line.images) if (inside(image.element)) {
                fun reach(sides: List<BoxSide>) = sides.reach({ inside(it.element) }) { it.element === element }
                val long = if (page.vertical) image.height else image.width
                // A picture has a box of its own. An element around it is as high as the line.
                add(
                    if (image.element === element) pictureRect(page, line, image)
                    else partOf(page, line, image.x - image.before - reach(image.opens), image.x + long + image.after + reach(image.closes), image),
                )
            }
        }
        return if (left > right) null else KiteRectangle(left, top, right, bottom)
    }

    /**
     * Where the page shows [line] from [start] to [end] along it, as high as the line, in display space. In vertical
     * writing the line is a column, and the text runs down the page. The transforms around the line move it, and so
     * does the one of [image], a picture of the line, for that picture.
     */
    private fun partOf(page: PageRender, line: PositionedLine, start: Double, end: Double, image: PlacedImage? = null): KiteRectangle {
        val rect = if (page.vertical) {
            val a = columnX(page, line.yTop)
            val b = columnX(page, line.yTop + line.height)
            KiteRectangle(minOf(a, b), page.margin + start, maxOf(a, b), page.margin + end)
        } else {
            KiteRectangle(page.margin + start, displayY(page, line.yTop), page.margin + end, displayY(page, line.yTop + line.height))
        }
        return movedRect(rect, displayTransformAt(page, line, image))
    }

    /** The border box of [image], a picture of [line], in display space. */
    private fun pictureRect(page: PageRender, line: PositionedLine, image: PlacedImage): KiteRectangle =
        movedRect(image.frame?.let { displayRect(page, it) } ?: inlineImageRect(page, line, image), displayTransformAt(page, line, image))

    /** The box of [element] on this page, or null when the page has none that is the element's own (#1249). */
    internal fun boxOf(element: KiteXmlNode.Element): LayoutBox? = laidOut().hitBoxes.firstOrNull { it.source === element }

    /**
     * Adds to [out] where this page shows the chars [from] until [until] of the text of [element]'s own
     * text nodes, one box for each line (#1262).
     */
    internal fun textRectsOf(element: KiteXmlNode.Element, from: Int, until: Int, out: MutableList<KiteRectangle>) {
        val page = laidOut()
        if (!page.shows(element)) return
        for (line in page.lines) {
            val origins = line.origins ?: continue
            var left = Double.POSITIVE_INFINITY
            var right = Double.NEGATIVE_INFINITY
            for (run in line.runs) {
                if (run.isAnnotation || run.element !== element) continue
                val sources = run.sources ?: continue
                var x = run.x
                for ((i, g) in run.glyphs.withIndex()) {
                    val end = x + g.advanceWidth * run.fontSize / 1000.0
                    // A glyph that the layout added, such as a hyphen, has no place in the text, and a ligature has one for each letter.
                    val source = sources[i]
                    val inside = source >= 0 && (source until source + maxOf(1, codePointCount(g.text))).any { k -> (origins.getOrNull(k) ?: -1).let { it >= 0 && it in from until until } }
                    if (inside) { left = minOf(left, x); right = maxOf(right, end) }
                    x = end
                }
            }
            if (left > right) continue
            out += partOf(page, line, left, right)
        }
    }

    /**
     * The innermost element painted at ([x], [y]) on this page, in display space, or null where
     * no element is (#41). Only a chapter that scripts run in keeps its elements, so in any other
     * chapter this is null. The paint on top wins: text over the box it sits in, and a positioned
     * box over what it covers. The boxes of a vertical page are not searched, only its text.
     */
    internal fun elementAt(x: Double, y: Double): KiteXmlNode.Element? {
        val page = laidOut()
        var best: KiteXmlNode.Element? = null
        var bestRank = Int.MIN_VALUE
        fun offer(element: KiteXmlNode.Element?, rank: Int, rect: io.github.yuroyami.kitepdf.core.KiteRectangle) {
            if (element == null || rank < bestRank) return
            if (x < rect.left || x > rect.right || y < rect.bottom || y > rect.top) return
            best = element
            bestRank = rank
        }
        if (!page.vertical) {
            val pageBottom = page.startY + page.pageHeight - 2 * page.margin
            // Tree order, so of two boxes painted at one rank the inner one, which comes later, wins.
            for (box in page.hitBoxes) {
                val top = maxOf(box.y, page.startY)
                val bottom = minOf(box.bottom, pageBottom)
                if (bottom <= top || box.borderBoxWidth <= 0.0) continue
                val left = page.margin + box.x
                val rect = movedRect(
                    io.github.yuroyami.kitepdf.core.KiteRectangle(left, displayY(page, top), left + box.borderBoxWidth, displayY(page, bottom)),
                    displayTransformAt(page, box.decoRank),
                )
                offer(box.source, if (box is ImageBox) box.contentRank else box.decoRank, rect)
            }
        }
        for (line in page.lines) {
            // The boxes around the text or a picture reach past it, the inner ones in the outer ones.
            fun offerAround(opens: List<BoxSide>, closes: List<BoxSide>, start: Double, end: Double, image: PlacedImage?) {
                val around = (opens + closes).mapNotNull { it.box.element }.distinct()
                for (e in around.sortedBy { e -> generateSequence(e) { it.parent }.count() }) {
                    fun reach(sides: List<BoxSide>) = sides.reach({ it.element === e }) { it.element === e }
                    offer(e, line.paintRank, partOf(page, line, start - reach(opens), end + reach(closes), image))
                }
            }
            for (run in line.runs) if (!run.isAnnotation) {
                offerAround(run.opens, run.closes, run.x, run.x + run.paintWidth, null)
                offer(run.element, line.paintRank, partOf(page, line, run.x, run.x + run.paintWidth))
            }
            for (image in line.images) {
                offerAround(image.opens, image.closes, image.x - image.before, image.x + (if (page.vertical) image.height else image.width) + image.after, image)
                offer(image.element, line.paintRank, pictureRect(page, line, image))
            }
        }
        return best
    }

    /** False while the layout budget has dropped this page's chapter (#377). */
    override val isContentLoaded: Boolean get() = doc.isChapterLive(chapter)

    /** Lays this page's chapter out again when the layout budget dropped it (#377). */
    override fun loadContent() {
        doc.loadChapter(chapter)
    }

    /**
     * True when a run of this page's text has no embedded outlines, which is the case for every
     * run of a book without fonts of its own. Null when an SVG on the page may draw text of its
     * own, and false otherwise (#131).
     */
    override val drawsHostFontText: Boolean?
        get() {
            val page = laidOut()
            // A formula draws its glyphs in a host font too (#32).
            if (page.lines.any { line -> line.maths.isNotEmpty() || line.runs.any { !it.hasOutlines && it.glyphs.isNotEmpty() } }) return true
            val svg = page.images.any { it.svg != null || it.zipPath.endsWith(".svg", true) } ||
                page.lines.any { line -> line.images.any { it.svg != null || it.zipPath.endsWith(".svg", true) } }
            return if (svg) null else false
        }

    /** One rectangle per line of the text inside the element [id] on this page, in display space (#36). */
    internal fun rectsOf(id: String): List<io.github.yuroyami.kitepdf.core.KiteRectangle> {
        val page = laidOut()
        val out = ArrayList<io.github.yuroyami.kitepdf.core.KiteRectangle>()
        for (line in page.lines) {
            var start = Double.POSITIVE_INFINITY
            var end = Double.NEGATIVE_INFINITY
            for (run in line.runs) {
                if (run.isAnnotation || id !in run.ids) continue
                start = minOf(start, run.x)
                end = maxOf(end, run.x + run.paintWidth)
            }
            if (start > end) continue
            // A transformed box moves the element with its paint (#28).
            out += partOf(page, line, start, end)
        }
        // An element inside an SVG on the page, by the lines of its text or the box of what it draws (#523).
        // An id is unique, so one the page's own lines hold is in no SVG, and the page is not painted again.
        if (out.isEmpty()) for (svg in svgTexts(page)) out += svg.rectsOf(id)
        return out
    }

    /**
     * The folder an image's SVG resolves its own links against: the folder of the image file
     * at [zipPath], or the chapter's folder for an `<svg>` written in the chapter (RFC 3986,
     * 5.2, #276). Block and inline images use the same rule (#425).
     */
    private fun resourceDir(zipPath: String): String =
        if (zipPath.isEmpty()) doc.chapterDir(chapter) else zipPath.substringBeforeLast('/', "")

    /** Reads files an SVG references, relative to [baseDir] inside the archive, or at an https URL (#38). */
    private fun svgLoader(baseDir: String): (String) -> ByteArray? =
        { href -> doc.svgResource(baseDir, href, chapter) }

    /** The decoded picture that an SVG in [baseDir] names, from the pictures the document keeps for all its pages (#1298). */
    private fun svgPictures(baseDir: String): (String) -> KiteImageData? =
        { href -> (doc.paintPicture(EpubDocument.resolvePath(baseDir, href), chapter) as? KiteImageData)?.takeIf { it.kind == KiteImageData.Kind.RAW } }

    /**
     * How many remote resources that this page's chapter painted before their bytes landed have
     * landed since (#38). A viewer that keeps the pixels of a page draws it again when this moves,
     * so a remote image with a declared size appears in its box. It counts for the whole chapter,
     * and reads no layout.
     */
    public val remoteVersion: Int get() = doc.remoteVersionOf(chapter)

    /**
     * Paints the remote picture at [url] in the box from ([left], [bottom]), [width] by [height],
     * once its bytes have landed, and returns false while they have not (#38).
     */
    private fun paintRemoteImage(
        canvas: KiteCanvas, deviceCtm: KiteMatrix, url: String,
        width: Double, height: Double, left: Double, bottom: Double, objectFit: ObjectFit,
    ): Boolean {
        if (width <= 0.0 || height <= 0.0) return false
        val picture = doc.paintPicture(url, chapter) ?: return false
        val image = picture as? KiteImageData
        val svg = picture as? SvgImage
        val iw = svg?.width ?: image?.width?.toDouble() ?: return false
        val ih = svg?.height ?: image?.height?.toDouble() ?: return false
        if (iw <= 0.0 || ih <= 0.0) return false
        paintImage(canvas, deviceCtm, image, svg, width, height, left, bottom, objectFit, resourceDir(url))
        return true
    }

    /** True for a picture that its layout sized without bytes, which a paint reads from the remote store (#38). */
    private fun paintsRemote(image: KiteImageData?, svg: SvgImage?, path: String): Boolean =
        image == null && svg == null && isRemoteUrl(path)

    /** Where this page sits: its chapter, and its index inside that chapter. */
    public val location: KiteLocation get() = KiteLocation(chapter, index)
    override val displayWidth: Double get() = pageWidth
    override val displayHeight: Double get() = pageHeight

    @Deprecated("Renamed to displayWidth, which every KitePage answers", ReplaceWith("displayWidth"))
    public val width: Double get() = displayWidth

    @Deprecated("Renamed to displayHeight, which every KitePage answers", ReplaceWith("displayHeight"))
    public val height: Double get() = displayHeight

    /** EPUB is y-down from top-left, so the base is a straight vertical flip. */
    override fun displayToDeviceBase(): KiteMatrix = KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, displayHeight)

    /**
     * Display-space (top-left, y-down) y of a document-space y. The single
     * source of the page's vertical mapping: painting ([renderTo]) flips it
     * to y-up, extraction ([textContent]) uses it directly.
     */
    private fun displayY(page: PageRender, docY: Double): Double = page.margin + (docY - page.startY)

    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix): Unit = scoped { render(canvas, deviceCtm, null) }

    /** [renderTo] that stops between two paint steps, such as two lines, once [cancellation] reads true (#370). */
    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation): Unit =
        scoped { render(canvas, deviceCtm, cancellation) }

    /** Runs [block] with its warnings going to the book's listener, with this page's index in the book when it is known (#899). */
    private inline fun <T> scoped(block: () -> T): T {
        val listener = doc.warnings ?: return block()
        return io.github.yuroyami.kitepdf.core.KiteWarningScope.with(listener, doc, doc.pageIndexOf(KiteLocation(chapter, index)), block)
    }

    private fun render(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?) {
        val page = laidOut()
        // An image decode reads the cancellation too, so one large image cannot hold the render (#905).
        val finished = io.github.yuroyami.kitepdf.core.runCancellableDecodes(cancellation) {
            if (page.vertical) renderVerticalTo(page, canvas, deviceCtm, cancellation) else renderHorizontalTo(page, canvas, deviceCtm, cancellation)
        }
        // The stopped decode left the page open.
        if (!finished) canvas.endPage()
    }

    private fun renderHorizontalTo(page: PageRender, canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?, nested: Boolean = false) {
        if (!nested) canvas.beginPage(displayWidth, displayHeight, deviceCtm)
        val margin = page.margin
        val startY = page.startY
        val bandBottom = startY + (displayHeight - 2 * margin)
        fun yUp(docY: Double) = displayHeight - displayY(page, docY)

        paintPageBackground(page, canvas, deviceCtm, nested)

        // The matrix of the steps being painted: the page's, or a transformed box's inside its stretch (#28).
        var ctm = deviceCtm
        val saved = OpenTransforms()

        fun paintLine(line: PositionedLine) {
            val base = yUp(line.yTop + line.ascent)
            for (run in line.runs) {
                val tm = KiteMatrix.translation(margin + run.x, base + run.baselineShift)
                paintRunBackground(run, canvas, ctm.concat(tm))
            }
            for (run in line.runs) {
                if (!run.visible) continue
                val tm = KiteMatrix.translation(margin + run.x, base + run.baselineShift)
                if (run.glyphs.isNotEmpty()) canvas.drawGlyphs(
                    run.glyphs, run.fontSize, unitsPerEm = run.unitsPerEm, hasOutlines = run.hasOutlines,
                    fontSpec = run.fontSpec, textToDevice = ctm.concat(tm),
                    color = run.color, alpha = run.alpha, blendMode = KiteBlendMode.Normal,
                )
                paintRunLines(run, canvas, vertical = false) { shift -> ctm.concat(KiteMatrix.translation(margin + run.x, base + shift)) }
            }
            // Inline images: bottom on the baseline, next to the text runs.
            for (im in line.images) {
                if (im.visible) paintLineImage(page, im, canvas, ctm, saved, margin + im.x, base + im.rise, cancellation)
            }
            // Formulas: their baselines on the line's (#32).
            for (m in line.maths) if (m.visible) paintMath(canvas, ctm, m, margin + m.x, base)
        }

        paintInOrder(
            page, cancellation,
            // An svg with a clip, a mask or a filter paints its box inside them (#1468).
            deco = { box -> if ((box as? ImageBox)?.svg?.hasBoxEffect != true) paintBox(page, box, canvas, ctm) },
            line = ::paintLine,
            begin = { scope ->
                if (scope.kind == EffectKind.TRANSFORM) {
                    val outer = ctm
                    displayTransform(page, scope.box, saved.boxes)?.let { ctm = saved.startOf(it, ctm).concat(yUpMatrix(it.matrix)) }
                    saved.open(scope.box, outer)
                } else openEffect(page, canvas, ctm, deviceCtm, scope)
            },
            end = { scope -> if (scope.kind == EffectKind.TRANSFORM) ctm = saved.close() else closeEffect(canvas, scope) },
            image = { box -> paintImageBox(page, box, canvas, ctm, cancellation) },
        )
        if (!nested) canvas.endPage()
    }

    /**
     * Vertical-rl painting: the logical layout maps onto physical
     * columns advancing right-to-left, the inline axis running down the page.
     * Full-width glyphs stand upright, centred on the column's em axis;
     * everything else rotates 90 degrees clockwise around the shared baseline.
     */
    private fun renderVerticalTo(page: PageRender, canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation?, nested: Boolean = false) {
        if (!nested) canvas.beginPage(displayWidth, displayHeight, deviceCtm)
        val margin = page.margin
        val startY = page.startY
        val bandBottom = startY + (displayWidth - 2 * margin)
        fun colX(v: Double) = columnX(page, v)

        paintPageBackground(page, canvas, deviceCtm, nested)

        var ctm = deviceCtm
        val saved = OpenTransforms()
        fun paintLine(line: PositionedLine) {
            // CSS Writing Modes 4, 6.3 and 6.4: line-over is the right side in both
            // vertical modes, which in vertical-lr is the line's block-end side. So a
            // vertical-lr baseline sits the line's ascent before its end (#261), and a
            // line taller than the page keeps that over side, which holds the ink, on
            // the page. A positive shift moves toward line-over.
            fun axisX(shift: Double): Double = colX(
                if (page.verticalLr) minOf(line.yTop + line.height, bandBottom) - line.ascent + shift
                else line.yTop + line.ascent - shift,
            )
            fun runTransform(run: PlacedRun, shift: Double = run.baselineShift): KiteMatrix = ctm.concat(KiteMatrix(
                0.0, -1.0, 1.0, 0.0, axisX(shift), displayHeight - margin - run.x,
            ))
            for (run in line.runs) paintRunBackground(run, canvas, runTransform(run))
            for (run in line.runs) {
                if (!run.visible) continue
                // The horizontal baseline maps to a vertical em axis at this x
                // (a positive baselineShift moves toward the line-over side, so
                // ruby lands to the RIGHT of its base column).
                val xAxis = axisX(run.baselineShift)
                var pen = margin + run.x // display-y pen, running down the page
                val combined = run.combined
                if (combined != null) {
                    // A tate-chu-yoko composition stands upright, side by side across the column's em
                    // and squeezed into it when wider, centred in its advance down the column as an
                    // upright character is (#508).
                    val width = combined.sumOf { it.advanceWidth } * run.fontSize / 1000.0
                    val scale = if (width > run.fontSize) run.fontSize / width else 1.0
                    val x0 = xAxis + UPRIGHT_CENTER * run.fontSize - width * scale / 2.0
                    val baseline = pen + run.paintWidth / 2.0 + UPRIGHT_CENTER * run.fontSize
                    canvas.drawGlyphs(
                        combined, run.fontSize, unitsPerEm = run.unitsPerEm, hasOutlines = run.hasOutlines, fontSpec = run.fontSpec,
                        textToDevice = ctm.concat(KiteMatrix(scale, 0.0, 0.0, 1.0, x0, displayHeight - baseline)),
                        color = run.color, alpha = run.alpha, blendMode = KiteBlendMode.Normal,
                    )
                    paintRunLines(run, canvas, vertical = true) { shift -> runTransform(run, shift) }
                    continue
                }
                var k = 0
                while (k < run.glyphs.size) {
                    val g = run.glyphs[k]
                    if (isUpright(g, run)) {
                        val advPt = g.advanceWidth * run.fontSize / 1000.0
                        // Counter-rotated in place: centred on the em axis, the em
                        // box straddling the axis by the nominal ascent/descent.
                        // A system-font glyph draws with no offset, so its centring moves its origin (#508).
                        val shifted = !run.hasOutlines && g.xOffset != 0.0
                        val x0 = xAxis + UPRIGHT_CENTER * run.fontSize - advPt / 2.0 + (if (shifted) g.xOffset * run.fontSize / 1000.0 else 0.0)
                        val baseline = pen + advPt / 2.0 + UPRIGHT_CENTER * run.fontSize
                        // A host face draws the vertical form of a comma, a bracket or a dash (#1144).
                        val drawn = if (run.hasOutlines) run.glyphs.subList(k, k + 1) else VerticalForms.of(listOf(if (shifted) g.copy(xOffset = 0.0) else g))
                        canvas.drawGlyphs(
                            drawn, run.fontSize, unitsPerEm = run.unitsPerEm,
                            hasOutlines = run.hasOutlines, fontSpec = run.fontSpec,
                            textToDevice = ctm.concat(KiteMatrix.translation(x0, displayHeight - baseline)),
                            color = run.color, alpha = run.alpha, blendMode = KiteBlendMode.Normal,
                        )
                        pen += advPt
                        k++
                    } else {
                        // Rotated segment: one call whose pen advances down the page.
                        var j = k
                        var segAdv = 0.0
                        while (j < run.glyphs.size && !isUpright(run.glyphs[j], run)) {
                            segAdv += run.glyphs[j].advanceWidth * run.fontSize / 1000.0
                            j++
                        }
                        val tm = KiteMatrix(0.0, -1.0, 1.0, 0.0, xAxis, displayHeight - pen)
                        canvas.drawGlyphs(
                            run.glyphs.subList(k, j), run.fontSize, unitsPerEm = run.unitsPerEm,
                            hasOutlines = run.hasOutlines, fontSpec = run.fontSpec,
                            textToDevice = ctm.concat(tm),
                            color = run.color, alpha = run.alpha, blendMode = KiteBlendMode.Normal,
                        )
                        pen += segAdv
                        k = j
                    }
                }
                paintRunLines(run, canvas, vertical = true) { shift -> runTransform(run, shift) }
            }
            // Replaced content stays upright. Its physical width occupies the
            // line-over side of the baseline, while its height advances the inline pen.
            for (im in line.images) {
                if (im.visible) paintLineImage(page, im, canvas, ctm, saved, axisX(im.rise), displayHeight - margin - im.x - im.height, cancellation)
            }
        }

        paintInOrder(
            page, cancellation,
            // An svg with a clip, a mask or a filter paints its box inside them (#1468).
            deco = { box -> if ((box as? ImageBox)?.svg?.hasBoxEffect != true) paintBox(page, box, canvas, ctm) },
            line = ::paintLine,
            begin = { scope ->
                if (scope.kind == EffectKind.TRANSFORM) {
                    val outer = ctm
                    displayTransform(page, scope.box, saved.boxes)?.let { ctm = saved.startOf(it, ctm).concat(yUpMatrix(it.matrix)) }
                    saved.open(scope.box, outer)
                } else openEffect(page, canvas, ctm, deviceCtm, scope)
            },
            end = { scope -> if (scope.kind == EffectKind.TRANSFORM) ctm = saved.close() else closeEffect(canvas, scope) },
            image = { box -> paintImageBox(page, box, canvas, ctm, cancellation) },
        )
        if (!nested) canvas.endPage()
    }

    /**
     * Paints the backgrounds and borders, the lines and the block images of [page] in the order
     * that [Paginator] numbered them, which follows CSS 2.1, Appendix E (#172). Stops before the
     * next step once [cancellation] reads true.
     */
    private fun paintInOrder(
        page: PageRender,
        cancellation: KiteCancellation?,
        deco: (LayoutBox) -> Unit,
        line: (PositionedLine) -> Unit,
        image: (ImageBox) -> Unit,
        begin: (EffectScope) -> Unit = {},
        end: (EffectScope) -> Unit = {},
    ) {
        // Each step is its rank, then its kind, then its index in the page's list.
        val steps = LongArray(page.decoBoxes.size + page.lines.size + page.images.size)
        var n = 0
        fun step(rank: Int, kind: Int, index: Int) { steps[n++] = (rank.toLong() shl 32) or (kind.toLong() shl 30) or index.toLong() }
        page.decoBoxes.forEachIndexed { i, box -> step(box.decoRank, 0, i) }
        page.lines.forEachIndexed { i, l -> step(l.paintRank, 1, i) }
        page.images.forEachIndexed { i, box -> step(box.contentRank, 2, i) }
        steps.sort()
        // A box that paints as one group owns a stretch of ranks, so its group or clip opens
        // before the first step in the stretch and closes after the last. Stretches nest (#28).
        val scopes = effectScopes(page)
        val open = ArrayList<EffectScope>()
        var next = 0
        try {
            for (s in steps) {
                if (cancellation?.isCancelled() == true) return
                val rank = (s ushr 32).toInt()
                while (open.isNotEmpty() && open.last().last < rank) end(open.removeAt(open.lastIndex))
                while (next < scopes.size && scopes[next].first <= rank) {
                    val scope = scopes[next++]
                    if (scope.last < rank) continue
                    begin(scope)
                    open += scope
                }
                val index = (s and 0x3FFFFFFF).toInt()
                // A box with visibility hidden keeps its room and paints nothing of its own (CSS 2.1, 11.2).
                // Each run of a line knows its own visibility (#1197).
                when ((s ushr 30 and 3).toInt()) {
                    0 -> page.decoBoxes[index].let { if (it.style.visible) deco(it) }
                    1 -> line(page.lines[index])
                    else -> page.images[index].let { if (it.style.visible) image(it) }
                }
            }
        } finally {
            // A cancelled render still leaves the canvas balanced.
            while (open.isNotEmpty()) end(open.removeAt(open.lastIndex))
        }
    }

    /** What an effect stretch does to its steps, outermost first where stretches start together (#28). */
    private enum class EffectKind { TRANSFORM, GROUP, CLIP }

    /** The ranks that one box paints through a transform, a transparency group or a clip (#28). */
    private class EffectScope(val box: LayoutBox, val kind: EffectKind, val first: Int, val last: Int) {
        val clip: Boolean get() = kind == EffectKind.CLIP
    }

    /** The effect stretches on [page], outer ones first where they start at the same rank. */
    private fun effectScopes(page: PageRender): List<EffectScope> {
        if (page.effectBoxes.isEmpty()) return emptyList()
        val scopes = ArrayList<EffectScope>()
        for (box in page.effectBoxes) {
            if (box.lastRank < box.decoRank) continue
            // A transform moves the box and all it holds, so it comes first.
            if (box.style.transform != null) scopes += EffectScope(box, EffectKind.TRANSFORM, box.decoRank, box.lastRank)
            if (box.style.opacity < 1.0) scopes += EffectScope(box, EffectKind.GROUP, box.decoRank, box.lastRank)
            // Overflow clips the content, not the box's own background and border, which paint first.
            if (box.style.clipsOverflow && box.lastRank > box.decoRank) scopes += EffectScope(box, EffectKind.CLIP, box.decoRank + 1, box.lastRank)
        }
        // Of two that start and end together, the box around opens first with all of its effects.
        return scopes.sortedWith(compareBy<EffectScope> { it.first }.thenByDescending { it.last }.thenBy { it.box.decoRank }.thenBy { it.kind.ordinal })
    }

    /**
     * Where a box is on a page, in the page's y-up space: [rect] is the whole border box, [visible]
     * the part of it on this page, and [band] what the page shows of the chapter, over the whole
     * sheet across it. [borders] are on the sides of the page.
     */
    private class BoxPlace(
        val rect: KiteRectangle, val visible: KiteRectangle, val band: KiteRectangle, val borders: PageSides<Edge>,
        /** The corner radii of the border box, or null for square corners. */
        val radii: DoubleArray?,
    ) {
        /** Whether the box goes on past this page. */
        val sliced: Boolean get() = visible.left > rect.left || visible.right < rect.right || visible.bottom > rect.bottom || visible.top < rect.top

        /** The rectangle inside the border box by [sides], and its corner radii. */
        fun inside(sides: PageSides<Double>): Pair<KiteRectangle, DoubleArray?> =
            KiteRectangle(rect.left + sides.left, rect.bottom + sides.bottom, rect.right - sides.right, rect.top - sides.top) to
                innerRadii(radii, sides.left, sides.top, sides.right, sides.bottom)
    }

    /** The place of [box] on [page], turned with the columns of a vertical one (#1235, #1236). */
    private fun placeOf(page: PageRender, box: LayoutBox): BoxPlace {
        val alongLine = page.margin + box.x
        val lineEnd = alongLine + box.borderBoxWidth
        val rect: KiteRectangle
        val band: KiteRectangle
        if (page.vertical) {
            fun across(from: Double, to: Double): Pair<Double, Double> = columnX(page, from).let { a -> columnX(page, to).let { b -> minOf(a, b) to maxOf(a, b) } }
            val (left, right) = across(box.y, box.bottom)
            val (first, last) = across(page.startY, page.startY + displayWidth - 2 * page.margin)
            rect = KiteRectangle(left, displayHeight - lineEnd, right, displayHeight - alongLine)
            band = KiteRectangle(first, 0.0, last, displayHeight)
        } else {
            fun yUp(docY: Double) = displayHeight - displayY(page, docY)
            rect = KiteRectangle(alongLine, yUp(box.bottom), lineEnd, yUp(box.y))
            band = KiteRectangle(0.0, yUp(page.startY + displayHeight - 2 * page.margin), displayWidth, yUp(page.startY))
        }
        val visible = if (page.vertical) {
            KiteRectangle(maxOf(rect.left, band.left), rect.bottom, minOf(rect.right, band.right), rect.top)
        } else {
            KiteRectangle(rect.left, maxOf(rect.bottom, band.bottom), rect.right, minOf(rect.top, band.top))
        }
        return BoxPlace(
            rect, visible, band, PageSides.borders(box.style, modeOf(page)),
            box.style.radii?.resolve(rect.right - rect.left, rect.top - rect.bottom),
        )
    }

    /** The part of [box] on [page], in display space with the smaller y in bottom, or null for none. */
    private fun displayRect(page: PageRender, box: LayoutBox): KiteRectangle? {
        val from = maxOf(box.y, page.startY)
        val to = minOf(box.bottom, page.startY + (if (page.vertical) displayWidth else displayHeight) - 2 * page.margin)
        if (to <= from || box.borderBoxWidth <= 0.0) return null
        val start = page.margin + box.x
        val end = start + box.borderBoxWidth
        if (!page.vertical) return KiteRectangle(start, displayY(page, from), end, displayY(page, to))
        val a = columnX(page, from)
        val b = columnX(page, to)
        return KiteRectangle(minOf(a, b), start, maxOf(a, b), end)
    }

    private fun modeOf(page: PageRender): WritingMode = when {
        !page.vertical -> WritingMode.HORIZONTAL
        page.verticalLr -> WritingMode.VERTICAL_LR
        else -> WritingMode.VERTICAL_RL
    }

    /** Paints the picture of a block image in its content box, inside the border and padding (#101). */
    private fun paintImageBox(page: PageRender, box: ImageBox, canvas: KiteCanvas, ctm: KiteMatrix, cancellation: KiteCancellation?) {
        val inset = imageInset(box.style)
        val (content, radii) = placeOf(page, box).inside(PageSides.of(modeOf(page), inset.blockStart, inset.blockEnd, inset.inlineStart, inset.inlineEnd))
        val left = content.left
        val bottom = content.top - box.drawHeight
        // Rounded corners clip the picture to its content box, with the corners made smaller by the insets (#28).
        val shape = radii?.let { KitePath.Builder().apply { roundedRect(left, bottom, left + box.drawWidth, bottom + box.drawHeight, it) }.build() }
        val svg = box.svg
        if (svg != null && svg.hasBoxEffect) {
            return paintImage(canvas, ctm, null, svg, box.drawWidth, box.drawHeight, left, bottom, box.style.objectFit, resourceDir(box.zipPath),
                frame = svgFrame(page, box, svg, shape, ctm))
        }
        if (shape != null) canvas.pushClip(shape, ctm, evenOdd = false)
        when {
            paintFrameBox(canvas, ctm, box, left, bottom, cancellation) -> Unit
            // A remote picture whose bytes have landed fills its box (#38).
            paintsRemote(box.image, box.svg, box.zipPath) &&
                paintRemoteImage(canvas, ctm, box.zipPath, box.drawWidth, box.drawHeight, left, bottom, box.style.objectFit) -> Unit
            box.media != null && box.image == null -> paintMediaPlaceholder(canvas, ctm, left, bottom, box.drawWidth, box.drawHeight)
            else -> paintImage(canvas, ctm, box.image, box.svg, box.drawWidth, box.drawHeight,
                left, bottom, box.style.objectFit, resourceDir(box.zipPath), smooth = box.style.smoothImages)
        }
        if (shape != null) canvas.popClip()
    }

    /** What [box] paints around [svg], in the units of the SVG, with [content] as the shape of its rounded corners. */
    private fun svgFrame(page: PageRender, box: ImageBox, svg: SvgImage, content: KitePath?, ctm: KiteMatrix): SvgFrame {
        val s = box.style
        val unit = if (box.drawWidth > 0.0) svg.width / box.drawWidth else 1.0
        fun units(top: Double, right: Double, bottom: Double, left: Double) = listOf(top * unit, right * unit, bottom * unit, left * unit)
        // The place of the box has its physical sides, which a vertical column turns from those of the style.
        val borders = placeOf(page, box).borders
        val inset = imageInset(s)
        val all = PageSides.of(modeOf(page), inset.blockStart, inset.blockEnd, inset.inlineStart, inset.inlineEnd)
        val margin = PageSides.of(modeOf(page), s.marginTopPt, s.marginBottomPt, s.marginLeftPt, s.marginRightPt)
        val (t, r, b, l) = listOf(borders.top.effective, borders.right.effective, borders.bottom.effective, borders.left.effective)
        val shadows = s.shadows.filter { !it.inset }
        fun reach(offset: (BoxShadow) -> Double) = shadows.maxOfOrNull { it.spread + it.blur + offset(it) }?.coerceAtLeast(0.0) ?: 0.0
        return SvgFrame(
            units(t, r, b, l), units(all.top - t, all.right - r, all.bottom - b, all.left - l),
            units(margin.top, margin.right, margin.bottom, margin.left),
            units(reach { -it.y }, reach { it.x }, reach { it.y }, reach { -it.x }), content, ctm,
        ) { on -> paintBox(page, box, on, ctm) }
    }

    /** Paints a picture of a line with its lower left corner at ([left], [bottom]), as a group when its opacity is below 1 (CSS Color 4, 3.2; #1414). */
    private fun paintLineImage(
        page: PageRender, im: PlacedImage, canvas: KiteCanvas, outer: KiteMatrix, saved: OpenTransforms, left: Double, bottom: Double, cancellation: KiteCancellation?,
    ) {
        val ctm = lineTransform(page, im, saved.boxes, left, displayHeight - bottom - im.height)
            ?.let { saved.startOf(it, outer).concat(yUpMatrix(it.matrix)) } ?: outer
        val group = im.opacity < 1.0
        if (group) {
            canvas.beginTransparencyGroup(
                KiteRectangle(0.0, 0.0, displayWidth, displayHeight), ctm,
                isolated = true, knockout = false, alpha = im.opacity, blendMode = KiteBlendMode.Normal,
            )
        }
        if (im.frame != null) {
            if (im.frame.svg?.hasBoxEffect != true) paintBox(page, im.frame, canvas, ctm)
            paintImageBox(page, im.frame, canvas, ctm, cancellation)
        } else if (paintsRemote(im.image, im.svg, im.zipPath)) {
            paintRemoteImage(canvas, ctm, im.zipPath, im.width, im.height, left, bottom, im.objectFit)
        } else {
            paintImage(canvas, ctm, im.image, im.svg, im.width, im.height, left, bottom, im.objectFit, resourceDir(im.zipPath), smooth = im.smooth)
        }
        if (group) canvas.endTransparencyGroup()
    }

    /**
     * Opens [scope]'s effect: a clip to the padding box of its box with the corners inside its
     * border, or a group over what the box and its content paint, with the box's opacity. [ctm] is the
     * matrix of the box, with the transforms around it, and [pageCtm] the one of the page.
     */
    private fun openEffect(page: PageRender, canvas: KiteCanvas, ctm: KiteMatrix, pageCtm: KiteMatrix, scope: EffectScope) {
        if (scope.clip) {
            val place = placeOf(page, scope.box)
            val b = place.borders
            val (area, radii) = place.inside(PageSides(b.top.effective, b.right.effective, b.bottom.effective, b.left.effective))
            val path = KitePath.Builder().apply { roundedRect(area.left, area.bottom, area.right, area.top, radii) }.build()
            canvas.pushClip(path, ctm, evenOdd = false)
        } else {
            // The page stays where it is when a transform moves the box (#1413).
            val whole = KiteRectangle(0.0, 0.0, displayWidth, displayHeight)
            val area = KitePath.Builder().apply { rectangle(0.0, 0.0, displayWidth, displayHeight) }.build().rectangleBounds(pageCtm)
            val ink = if (area == null) null else groupInk(page, scope)
            canvas.beginTransparencyGroup(
                if (ink == null || area == null) whole else area.layerBox(ink.rectangleBounds(ctm)), if (ink == null) pageCtm else KiteMatrix.IDENTITY,
                isolated = true, knockout = false, alpha = scope.box.style.opacity, blendMode = KiteBlendMode.Normal,
            )
        }
    }

    /**
     * The boxes, their shadows and the pictures that [scope] paints, as rectangles of the page's y-up
     * space, or null when more than those paint there: text, whose glyphs reach past their line, an
     * SVG or a frame, or a box with a transform (#1368).
     */
    private fun groupInk(page: PageRender, scope: EffectScope): KitePath? {
        val ranks = scope.first..scope.last
        if (page.lines.any { it.paintRank in ranks }) return null
        if (page.effectBoxes.any { it !== scope.box && it.style.transform != null && it.decoRank in ranks }) return null
        val ink = KitePath.Builder()
        for (box in page.decoBoxes) {
            if (box.decoRank !in ranks || !box.style.visible) continue
            val rect = placeOf(page, box).rect
            ink.rectangle(rect.left, rect.bottom, rect.width, rect.height)
            for (shadow in box.style.shadows) {
                val grow = maxOf(0.0, shadow.spread + shadow.blur / 2)
                ink.rectangle(rect.left - grow + shadow.x, rect.bottom - grow - shadow.y, rect.width + 2 * grow, rect.height + 2 * grow)
            }
        }
        for (box in page.images) {
            if (box.contentRank !in ranks || !box.style.visible) continue
            if (box.svg != null || box.image == null || box.embed != null) return null
            val inset = imageInset(box.style)
            val (content, _) = placeOf(page, box).inside(PageSides.of(modeOf(page), inset.blockStart, inset.blockEnd, inset.inlineStart, inset.inlineEnd))
            // A canvas may move the edges of a picture to whole pixels.
            ink.rectangle(content.left - 1.0, content.top - box.drawHeight - 1.0, box.drawWidth + 2.0, box.drawHeight + 2.0)
        }
        return ink.build()
    }

    private fun closeEffect(canvas: KiteCanvas, scope: EffectScope) {
        if (scope.clip) canvas.popClip() else canvas.endTransparencyGroup()
    }

    /** A transform in display space, [matrix], which starts where the innermost [levels] of the transformed boxes around have not moved the page yet. */
    private class SpacePlace(val levels: Int, val matrix: KiteMatrix)

    /** The boxes with a transform that the painter is in, outermost first, each with the matrix from before it. */
    private class OpenTransforms {
        val boxes = ArrayList<LayoutBox>()
        private val before = ArrayList<KiteMatrix>()

        /** Where [place] starts, with [now] as the matrix inside all of them. */
        fun startOf(place: SpacePlace, now: KiteMatrix): KiteMatrix = if (place.levels == 0) now else before[before.size - place.levels]

        fun open(box: LayoutBox, matrix: KiteMatrix) { boxes += box; before += matrix }

        fun close(): KiteMatrix { boxes.removeAt(boxes.lastIndex); return before.removeAt(before.lastIndex) }
    }

    /**
     * [box]'s `transform` in the display space of [page], y down, about its `transform-origin`
     * in its border box, both on the sides of the page also in vertical writing (#28). [holders] are the boxes with a
     * transform around it, outermost first. Null without a transform.
     */
    private fun displayTransform(page: PageRender, box: LayoutBox, holders: List<LayoutBox>): SpacePlace? {
        if (box.style.transform == null) return null
        val rect = placeOf(page, box).rect
        val w = rect.right - rect.left
        val h = rect.top - rect.bottom
        val (ox, oy) = box.style.transformOrigin
        return placed(page, box.style, holders, w, h, rect.left + ox.resolve(w), displayHeight - rect.top + oy.resolve(h))
    }

    /**
     * The `transform` of [style], a box or a picture with its origin at ([x], [y]). The boxes of [holders] that keep
     * it in their space with `transform-style: preserve-3d` turn it with them, so it starts where their space
     * does, and it shows also when they stand on their edge or hide their back (CSS Transforms 2, 5).
     */
    private fun placed(page: PageRender, style: ComputedStyle, holders: List<LayoutBox>, w: Double, h: Double, x: Double, y: Double): SpacePlace {
        val functions = style.transform.orEmpty()
        // The boxes that keep it in their space, innermost first.
        val around = ArrayList<LayoutBox>()
        if (style.transformsAround.isNotEmpty() && !(style.transformsAround + functions).all { it.isFlat }) {
            var inner = style
            for (box in holders.asReversed()) {
                if (inner.transformsAround.isEmpty()) break
                around += box
                inner = box.style
            }
        }
        if (around.isEmpty()) return SpacePlace(0, transformMatrix(functions, w, h, x, y, style.hidesBack, style.transformOriginZ))
        // About the origin of the box itself, where a perspective is exact.
        var space = spaceMatrix(functions, w, h, 0.0, 0.0, style.transformOriginZ)
        var hasDepth = hasDepth(space)
        for (box in around) {
            val rect = placeOf(page, box).rect
            val bw = rect.right - rect.left
            val bh = rect.top - rect.bottom
            val (ox, oy) = box.style.transformOrigin
            val outer = spaceMatrix(box.style.transform.orEmpty(), bw, bh, rect.left + ox.resolve(bw) - x, displayHeight - rect.top + oy.resolve(bh) - y, box.style.transformOriginZ)
            hasDepth = hasDepth && hasDepth(outer)
            space = CssMatrixParser.multiply(outer, space)
        }
        return SpacePlace(around.size, KiteMatrix.translation(x, y).concat(onPage(space, hasDepth, style.hidesBack)).concat(KiteMatrix.translation(-x, -y)))
    }

    /** The boxes with a transform whose paint stretch holds [rank]. Stretches nest, so by first rank they run from the outermost in. */
    private fun transformedBoxes(page: PageRender, rank: Int): List<LayoutBox> =
        page.effectBoxes.filter { it.style.transform != null && rank >= it.decoRank && rank <= it.lastRank }.sortedBy { it.decoRank }

    /** The `transform` of a picture of a line with its content box at ([left], [top]), in display space, about the origin in its border box, or null without one. */
    private fun lineTransform(page: PageRender, im: PlacedImage, holders: List<LayoutBox>, left: Double, top: Double): SpacePlace? {
        val style = im.moved ?: return null
        val inset = imageInset(style).let { PageSides.of(modeOf(page), it.blockStart, it.blockEnd, it.inlineStart, it.inlineEnd) }
        val w = im.width + inset.left + inset.right
        val h = im.height + inset.top + inset.bottom
        val (ox, oy) = style.transformOrigin
        return placed(page, style, holders, w, h, left - inset.left + ox.resolve(w), top - inset.top + oy.resolve(h))
    }

    /** [m], a matrix of the display space with y down, as the same motion of the page space with y up. */
    private fun yUpMatrix(m: KiteMatrix): KiteMatrix =
        KiteMatrix(m.a, -m.b, -m.c, m.d, m.c * displayHeight + m.e, displayHeight - m.d * displayHeight - m.f)

    /**
     * The transforms of the boxes whose paint stretch holds [rank], outermost applied last, in
     * display space. Null when none holds it (#28).
     */
    private fun displayTransformAt(page: PageRender, rank: Int): KiteMatrix? = displayTransformsAt(page, rank).takeIf { it.size > 1 }?.last()

    /** What the page has moved by after none of the transformed boxes that hold [rank], after the outermost one, and so on to all of them. */
    private fun displayTransformsAt(page: PageRender, rank: Int): List<KiteMatrix> {
        val moved = arrayListOf(KiteMatrix.IDENTITY)
        // An inner box moves first, inside the space its outer box then moves.
        val holders = transformedBoxes(page, rank)
        for ((i, box) in holders.withIndex()) moved += displayTransform(page, box, holders.subList(0, i))?.let { moved[moved.size - 1 - it.levels].concat(it.matrix) } ?: moved.last()
        return moved
    }

    /** The transforms that move [image], a picture of [line], or all of the line without one, in display space. */
    private fun displayTransformAt(page: PageRender, line: PositionedLine, image: PlacedImage?): KiteMatrix? {
        val im = image?.takeIf { it.moved != null } ?: return displayTransformAt(page, line.paintRank)
        val around = displayTransformsAt(page, line.paintRank)
        val rect = inlineImageRect(page, line, im)
        val own = lineTransform(page, im, transformedBoxes(page, line.paintRank), rect.left, rect.bottom) ?: return around.last()
        return around[around.size - 1 - own.levels].concat(own.matrix)
    }

    /** The bounding box of [r], a display-space rectangle with the smaller y in bottom, moved by [m]. */
    private fun movedRect(r: KiteRectangle, m: KiteMatrix?): KiteRectangle {
        if (m == null) return r
        val xs = DoubleArray(4)
        val ys = DoubleArray(4)
        for ((i, p) in listOf(r.left to r.bottom, r.right to r.bottom, r.left to r.top, r.right to r.top).withIndex()) {
            xs[i] = m.transformX(p.first, p.second)
            ys[i] = m.transformY(p.first, p.second)
        }
        return KiteRectangle(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /**
     * CSS Writing Modes 4, 3 and 7.2: image orientation/dimensions are physical.
     * CSS Images 3, 4.3.2 and 4.5: cover and contain keep the intrinsic aspect and centre the
     * content, as the initial `object-position` does. Cover fills the replaced element's box
     * and is clipped to it in every writing mode; contain fits inside it and leaves the rest
     * of the box empty (#100, #170, #490).
     */
    private fun paintImage(
        canvas: KiteCanvas, deviceCtm: KiteMatrix, image: KiteImageData?, svg: SvgImage?,
        width: Double, height: Double, left: Double, bottom: Double, objectFit: ObjectFit, baseDir: String,
        /** False for `image-rendering: pixelated` and its kin: an enlarged image keeps hard pixel edges (#936). */
        smooth: Boolean = true,
        /** What the box paints around [svg] when a clip, a mask or a filter of the SVG applies to it too. */
        frame: SvgFrame? = null,
    ) {
        val intrinsicW = svg?.width ?: image?.width?.toDouble() ?: return
        val intrinsicH = svg?.height ?: image?.height?.toDouble() ?: return
        if (width <= 0 || height <= 0 || intrinsicW <= 0 || intrinsicH <= 0) return
        val cover = objectFit == ObjectFit.COVER
        val scale = when (objectFit) {
            ObjectFit.COVER -> maxOf(width / intrinsicW, height / intrinsicH)
            ObjectFit.CONTAIN -> minOf(width / intrinsicW, height / intrinsicH)
            ObjectFit.FILL -> null
        }
        val dw = scale?.let { intrinsicW * it } ?: width
        val dh = scale?.let { intrinsicH * it } ?: height
        val x = left + (width - dw) / 2.0
        val y = bottom + (height - dh) / 2.0
        if (cover) {
            val clip = KitePath.Builder().apply { rectangle(left, bottom, width, height) }.build()
            canvas.pushClip(clip, deviceCtm, evenOdd = false)
        }
        try {
            if (svg != null) {
                val m = KiteMatrix(dw / intrinsicW, 0.0, 0.0, -dh / intrinsicH, x, y + dh)
                if (canvas is SvgPlacements) canvas.placed += svg to deviceCtm.concat(m)
                else if (moment?.render(svg, canvas, deviceCtm.concat(m), svgLoader(baseDir), svgPictures(baseDir), frame) != true) {
                    if (frame != null) svg.render(canvas, deviceCtm.concat(m), svgLoader(baseDir), svgPictures(baseDir), frame)
                    else svg.render(canvas, deviceCtm.concat(m), svgLoader(baseDir), svgPictures(baseDir))
                }
            } else if (image != null) {
                val m = deviceCtm.concat(KiteMatrix(dw, 0.0, 0.0, dh, x, y))
                // An animated image draws the frame its player is on (#939).
                val shown = image.animation?.currentFrame(m) ?: image
                canvas.drawImage(if (smooth) shown else shown.withInterpolate(false), m)
            }
        } finally {
            if (cover) canvas.popClip()
        }
    }

    /** Paints formula [m] with its baseline at ([x], [baseline]) in the page's y-up space (#32). */
    private fun paintMath(canvas: KiteCanvas, ctm: KiteMatrix, m: PlacedMath, x: Double, baseline: Double) {
        for (item in m.box.items) when (item) {
            is MathItem.Glyphs -> canvas.drawGlyphs(
                item.glyphs, item.fontSize, unitsPerEm = 1000, hasOutlines = false, fontSpec = item.spec,
                textToDevice = ctm.concat(KiteMatrix.translation(x + item.x, baseline - item.y)).concat(KiteMatrix.scaling(1.0, item.scaleY)),
                color = m.color, alpha = m.alpha, blendMode = KiteBlendMode.Normal,
            )
            is MathItem.Rule -> {
                val left = x + item.x
                val top = baseline - item.y
                val rect = KitePath.Builder().apply {
                    moveTo(left, top); lineTo(left + item.width, top); lineTo(left + item.width, top - item.height); lineTo(left, top - item.height); close()
                }.build()
                canvas.fillPath(rect, ctm, m.color, evenOdd = false, alpha = m.alpha, blendMode = KiteBlendMode.Normal)
            }
            is MathItem.Stroke -> {
                val line = KitePath.Builder().apply {
                    item.points.forEachIndexed { i, (px, py) -> if (i == 0) moveTo(x + px, baseline - py) else lineTo(x + px, baseline - py) }
                }.build()
                canvas.strokePath(line, ctm, m.color, item.width, lineCap = 1, lineJoin = 1, alpha = m.alpha)
            }
        }
    }

    /** CSS 2.1, section 14.2: every inline fragment paints its own background, with its alpha (#253). */
    private fun paintRunBackground(run: PlacedRun, canvas: KiteCanvas, ctm: KiteMatrix) {
        val box = run.box
        if (box != null) {
            if (box.style.visible) paintInlineBox(box, run, canvas, ctm)
            return
        }
        if (!run.visible) return
        run.backgroundColor?.let {
            rectFill(canvas, ctm, 0.0, -0.2 * run.fontSize, run.paintWidth, run.fontSize, it.color, it.alpha)
        }
    }

    /**
     * The box of an inline-block (#840) or of another inline element (#1466): the background over the
     * border box, which the layout placed, then each border edge that paints.
     */
    private fun paintInlineBox(box: InlineBox, run: PlacedRun, canvas: KiteCanvas, ctm: KiteMatrix) {
        val w = run.paintWidth
        val bottom = run.boxBottom
        val height = run.boxHeight
        box.background?.let { rectFill(canvas, ctm, 0.0, bottom, w, height, it.color, it.alpha) }
        val rect = KiteRectangle(0.0, bottom, w, bottom + height)
        val right = if (run.boxRight) box.borderRight else Edge.NONE
        val left = if (run.boxLeft) box.borderLeft else Edge.NONE
        BorderPainter(canvas, ctm).straight(PageSides(box.lineOver, right, box.lineUnder, left), rect, rect)
    }

    /**
     * CSS Text Decoration 3: a line keeps the colour and size of the element that draws
     * it (2.3, 2.5). An underline or an overline stays on the line's baseline unless that
     * element is raised itself; a line-through crosses the text it decorates (#271, #578). [at] places
     * the run's start at a baseline shifted toward line-over.
     */
    private fun paintRunLines(run: PlacedRun, canvas: KiteCanvas, vertical: Boolean, at: (shift: Double) -> KiteMatrix) {
        run.underline?.let {
            val ctm = at(if (it.raised) run.baselineShift else 0.0)
            rectFill(canvas, ctm, 0.0, underlineEm(it.position, vertical) * it.sizePt, run.paintWidth, it.sizePt * 0.05, it.color, it.alpha)
        }
        run.lineThrough?.let {
            rectFill(canvas, at(run.baselineShift), 0.0, 0.3 * run.fontSize, run.paintWidth, it.sizePt * 0.05, it.color, it.alpha)
        }
        run.overline?.let {
            val ctm = at(if (it.raised) run.baselineShift else 0.0)
            rectFill(canvas, ctm, 0.0, overlineEm(it.position, vertical) * it.sizePt, run.paintWidth, it.sizePt * 0.05, it.color, it.alpha)
        }
    }

    /**
     * Where an underline's lower edge sits, in ems of its decorating element up from the baseline,
     * toward line-over (CSS Text Decoration 3, 3.4, #508). `auto` keeps it just under the baseline,
     * where descenders cross it, and `under` clears the descenders of a 0.25 em deep face. Vertical
     * text puts `under` and `left` on the left, the line-under side, and `right` past the right edge
     * of the column, where an upright glyph's em box ends at [UPRIGHT_CENTER] + 0.5.
     */
    private fun underlineEm(position: UnderlinePosition, vertical: Boolean): Double = when {
        vertical && position.side == UnderlineSide.RIGHT -> UPRIGHT_CENTER + 0.55
        position.under || vertical && position.side == UnderlineSide.LEFT -> -0.3
        else -> -0.15
    }

    /**
     * Where an overline's lower edge sits, in ems of its decorating element up from the baseline,
     * toward line-over (CSS Text Decoration 3, 2.4, #578): just over the layout's em box, which ends
     * 0.8 em up in horizontal text and at the right edge of the column in vertical text. A vertical
     * underline that [position] moves to the right sends the overline to the left (3.4).
     */
    private fun overlineEm(position: UnderlinePosition, vertical: Boolean): Double = when {
        !vertical -> 0.8
        position.side == UnderlineSide.RIGHT -> -0.3
        else -> UPRIGHT_CENTER + 0.55
    }

    /**
     * Logical block position to the column's physical x. `vertical-rl` (the
     * usual tategaki) starts at the right edge and works left; `vertical-lr`
     * starts at the left and works right.
     */
    private fun columnX(page: PageRender, v: Double): Double {
        val span = v - page.startY
        return if (page.verticalLr) page.margin + span else displayWidth - page.margin - span
    }

    /**
     * Upright in vertical flow, as the run's text-orientation says: with `mixed` the full-width
     * (CJK) codepoints stand and the rest rotate (CSS Writing Modes 3, 5.1, #508).
     */
    private fun isUpright(g: io.github.yuroyami.kitepdf.core.font.TextGlyph, run: PlacedRun): Boolean = when (run.orientation) {
        TextOrientation.UPRIGHT -> true
        TextOrientation.SIDEWAYS -> false
        TextOrientation.MIXED -> g.text.isNotEmpty() && FontMetrics.isWide(codePointAt(g.text, 0))
    }

    /**
     * The background under everything, over the whole page: the reader's colour, else the one that
     * the book gives the canvas with `html` or `body` (CSS Backgrounds 3, 2.11.1 and 2.11.2;
     * #1174). A picture of the canvas is sized and placed in the page, on each page alike. A frame
     * shows the reader's colour through it.
     */
    private fun paintPageBackground(page: PageRender, canvas: KiteCanvas, ctm: KiteMatrix, nested: Boolean) {
        val whole = KitePath.Builder().apply {
            moveTo(0.0, 0.0); lineTo(displayWidth, 0.0); lineTo(displayWidth, displayHeight); lineTo(0.0, displayHeight); close()
        }.build()
        val reader = doc.settings.backgroundColor
        if (reader != null) {
            if (!nested) canvas.fillPath(whole, ctm, reader, evenOdd = false)
            return
        }
        val style = page.canvasBox?.style ?: return
        style.backgroundColor?.let { canvas.fillPath(whole, ctm, it.color, evenOdd = false, alpha = it.alpha, blendMode = KiteBlendMode.Normal) }
        if (style.backgroundLayers.isEmpty()) return
        canvas.pushClip(whole, ctm, evenOdd = false)
        try {
            paintLayers(style, canvas, ctm, BackgroundArea(0.0, displayWidth, 0.0, displayHeight, 0.0, 0.0, displayWidth, displayHeight))
        } finally {
            canvas.popClip()
        }
    }

    /**
     * Paints the shadows, the background and the borders of [box], in every writing mode: these
     * properties are of the page's own sides (CSS Writing Modes 3, 7.6; #1235). A box that goes on
     * past the page is cut to the page's band.
     */
    private fun paintBox(page: PageRender, box: LayoutBox, canvas: KiteCanvas, ctm: KiteMatrix) {
        val s = box.style
        val place = placeOf(page, box)
        val rect = place.rect
        val seen = place.visible
        if (seen.right <= seen.left || seen.top <= seen.bottom) return
        fun rectangleOf(r: KiteRectangle) = KitePath.Builder().apply { rectangle(r.left, r.bottom, r.right - r.left, r.top - r.bottom) }.build()
        // A rounded shape or a shadow draws whole, so the band cuts it. Straight parts cut themselves.
        val cut = place.sliced && (place.radii != null || s.shadows.isNotEmpty())
        if (cut) canvas.pushClip(rectangleOf(place.band), ctm, evenOdd = false)
        try {
            paintShadows(canvas, ctm, s, rect.left, rect.bottom, rect.right, rect.top, place.radii)
            if (!box.backgroundOnPage) s.backgroundColor?.let { bg ->
                val shape = place.radii?.let { KitePath.Builder().apply { roundedRect(rect.left, rect.bottom, rect.right, rect.top, it) }.build() } ?: rectangleOf(seen)
                canvas.fillPath(shape, ctm, bg.color, evenOdd = false, alpha = bg.alpha, blendMode = KiteBlendMode.Normal)
            }
            if (s.backgroundLayers.isNotEmpty() && !box.backgroundOnPage) {
                if (place.sliced && !cut) canvas.pushClip(rectangleOf(place.band), ctm, evenOdd = false)
                paintBackgroundLayers(box, canvas, ctm, place)
                if (place.sliced && !cut) canvas.popClip()
            }
            val borders = BorderPainter(canvas, ctm)
            if (place.radii != null) borders.rounded(place.borders, rect, place.radii) else borders.straight(place.borders, rect, seen)
        } finally {
            if (cut) canvas.popClip()
        }
    }

    /**
     * [box]'s background layers, over its colour and under its border, the first on top (#503).
     * Each is sized and placed in the padding box, repeated as the style asks, and cut to the
     * border box, with that box's rounded corners (CSS Backgrounds 3, 3; #28). Only the part of
     * the box that shows on this page takes tiles.
     */
    private fun paintBackgroundLayers(box: LayoutBox, canvas: KiteCanvas, ctm: KiteMatrix, place: BoxPlace) {
        val s = box.style
        val rect = place.rect
        val pl = rect.left + place.borders.left.effective
        val pr = rect.right - place.borders.right.effective
        val pt = rect.top - place.borders.top.effective
        val pb = rect.bottom + place.borders.bottom.effective
        if (pr <= pl || pt <= pb) return
        val seen = place.visible
        val area = BackgroundArea(seen.left, seen.right, seen.bottom, seen.top, pl, pb, pr, pt)
        val border = KitePath.Builder().apply { roundedRect(rect.left, rect.bottom, rect.right, rect.top, place.radii) }.build()
        canvas.pushClip(border, ctm, evenOdd = false)
        try {
            paintLayers(s, canvas, ctm, area)
        } finally {
            canvas.popClip()
        }
    }

    /** The background layers of [style] in [area]. The first is on top, so the last paints first. */
    private fun paintLayers(style: ComputedStyle, canvas: KiteCanvas, ctm: KiteMatrix, area: BackgroundArea) {
        for (layer in style.backgroundLayers.asReversed()) when (val image = layer.image) {
            is CssBackgroundImage.LinearGradient -> paintGradientLayer(canvas, ctm, layer, image, style.ink, area)
            is CssBackgroundImage.Url -> paintBackgroundImage(canvas, ctm, layer, image.url, area)
        }
    }

    /**
     * Where a box's background layers go, in the page's y-up space: the part of the border box on
     * this page, from ([left], [visibleBottom]) to ([right], [visibleTop]), and the padding box, from ([pl], [pb]) to ([pr], [pt]), which places and sizes the layers.
     */
    private class BackgroundArea(
        val left: Double, val right: Double, val visibleBottom: Double, val visibleTop: Double,
        val pl: Double, val pb: Double, val pr: Double, val pt: Double,
    ) {
        val width: Double get() = pr - pl
        val height: Double get() = pt - pb

        /**
         * The tiles of [layer], [tw] by [th], that meet the visible part of the box, as the left
         * edges of their columns and the tops of their rows. A layer that does not repeat on an
         * axis has one there. Null past [MAX_BACKGROUND_TILES].
         */
        fun tiles(layer: CssBackgroundLayer, tw: Double, th: Double): Pair<List<Double>, List<Double>>? {
            // A percentage lines that point of the tile up with that point of the area. CSS y runs down.
            val x0 = pl + (if (layer.x.percent) (width - tw) * layer.x.value else layer.x.value)
            val top0 = pt - (if (layer.y.percent) (height - th) * layer.y.value else layer.y.value)
            fun starts(origin: Double, step: Double, from: Double, to: Double, repeat: Boolean): List<Double> {
                if (!repeat) return listOf(origin)
                var first = origin - kotlin.math.ceil((origin - from) / step) * step
                val out = ArrayList<Double>()
                while (first < to && out.size < MAX_BACKGROUND_TILES) { out += first; first += step }
                return out
            }
            val xs = starts(x0, tw, left, right, layer.repeatX)
            // Tops of the rows, from the top of the visible part down.
            val tops = starts(-top0, th, -visibleTop, -visibleBottom, layer.repeatY).map { -it }
            return if (xs.size * tops.size > MAX_BACKGROUND_TILES) null else xs to tops
        }
    }

    /**
     * A background picture, sized from its own size in CSS pixels where `background-size` says
     * auto, and tiled over the visible part of the box when it repeats.
     */
    private fun paintBackgroundImage(canvas: KiteCanvas, ctm: KiteMatrix, layer: CssBackgroundLayer, url: String, area: BackgroundArea) {
        // A stylesheet's url is absolute already, with a leading slash; a style attribute's is the document's.
        val path = EpubDocument.resolvePath(doc.chapterDir(chapter), url)
        val picture = doc.paintPicture(path, chapter)
        // Only an element has a placeholder. A background without pixels shows what is under it.
        val image = (picture as? KiteImageData)?.takeIf { it.kind == KiteImageData.Kind.RAW }
        val svg = picture as? SvgImage
        val iw = (svg?.width ?: image?.width?.toDouble() ?: return) * CSS_PX
        val ih = (svg?.height ?: image?.height?.toDouble() ?: return) * CSS_PX
        if (iw <= 0.0 || ih <= 0.0) return
        val areaW = area.width
        val areaH = area.height
        val size = layer.size
        val (tw, th) = when {
            size.cover -> maxOf(areaW / iw, areaH / ih).let { iw * it to ih * it }
            size.contain -> minOf(areaW / iw, areaH / ih).let { iw * it to ih * it }
            else -> {
                val w = size.width?.resolve(areaW)
                val h = size.height?.resolve(areaH)
                when {
                    w != null && h != null -> w to h
                    w != null -> w to w * ih / iw
                    h != null -> h * iw / ih to h
                    else -> iw to ih
                }
            }
        }
        if (tw <= 0.0 || th <= 0.0 || !tw.isFinite() || !th.isFinite()) return
        val (xs, tops) = area.tiles(layer, tw, th) ?: return
        for (x in xs) for (t in tops) {
            paintImage(canvas, ctm, image, svg, tw, th, x, t - th, ObjectFit.FILL, path.substringBeforeLast('/', ""))
        }
    }

    /**
     * A `linear-gradient` layer, tiled by its `background-size` (#503). A gradient has no size of
     * its own, so an auto side, `cover` and `contain` take the area's (CSS Backgrounds 3, 3.9).
     * A `currentColor` stop takes [current], the colour of the box.
     */
    private fun paintGradientLayer(
        canvas: KiteCanvas, ctm: KiteMatrix, layer: CssBackgroundLayer,
        gradient: CssBackgroundImage.LinearGradient, current: CssColor, area: BackgroundArea,
    ) {
        val size = layer.size
        val whole = size.cover || size.contain
        val tw = if (whole) area.width else size.width?.resolve(area.width) ?: area.width
        val th = if (whole) area.height else size.height?.resolve(area.height) ?: area.height
        if (!(tw > 0.0) || !(th > 0.0) || !tw.isFinite() || !th.isFinite()) return
        val (xs, tops) = area.tiles(layer, tw, th) ?: return
        for (x in xs) for (t in tops) paintGradientTile(canvas, ctm, gradient, current, x, t - th, x + tw, t)
    }

    /**
     * One tile of a `linear-gradient`, from ([x0], [y0]) to ([x1], [y1]) in y-up space. Stops of
     * one alpha paint as one axial shading at that alpha. The shading has no alpha of its own, so
     * stops that differ in alpha paint in bands across the gradient line: a band between stops of
     * one alpha is a shading or a solid fill, and one whose alpha changes is a run of thin solid
     * strips, each of the colour the stops blend to there in premultiplied space, as CSS Images 3,
     * 3.5.3 says, so a fade to `transparent` keeps its colour (#503).
     */
    private fun paintGradientTile(
        canvas: KiteCanvas, ctm: KiteMatrix, gradient: CssBackgroundImage.LinearGradient, current: CssColor,
        x0: Double, y0: Double, x1: Double, y1: Double,
    ) {
        val w = x1 - x0
        val h = y1 - y0
        val radians = gradient.angleFor(w, h) * kotlin.math.PI / 180.0
        val sin = kotlin.math.sin(radians)
        val cos = kotlin.math.cos(radians)
        // CSS Images 3, 3.1.1: the line runs through the centre, long enough that its ends touch the corners.
        val length = kotlin.math.abs(w * sin) + kotlin.math.abs(h * cos)
        if (length <= 0.0) return
        // 0 degrees points up, and y runs up here. The line starts at (sx, sy).
        val sx = (x0 + x1) / 2 - sin * length / 2
        val sy = (y0 + y1) / 2 - cos * length / 2
        fun along(t: Double) = doubleArrayOf(sx + sin * length * t, sy + cos * length * t)
        val stops = gradient.stops.map { if (it.color == null) GradientStop(current.color, current.alpha * it.alpha, it.position) else it }
        val colors = stops.map { it.color ?: current.color }
        val at = stopPositions(stops, length)
        val alpha = stops.first().alpha
        val tile = KitePath.Builder().apply { rectangle(x0, y0, w, h) }.build()
        if (stops.all { kotlin.math.abs(it.alpha - alpha) <= 1e-6 }) {
            if (alpha <= 0.0) return
            val shading = KiteShading.Axial(
                KiteColorSpace.DeviceRGB, background = null, bbox = null, coords = along(0.0) + along(1.0), domain = doubleArrayOf(0.0, 1.0),
                function = gradientFunction(colors, at) ?: return, extendStart = true, extendEnd = true,
            )
            canvas.fillShading(shading, ctm, tile, alpha = alpha, blendMode = KiteBlendMode.Normal)
            return
        }
        // The part of the tile between t0 and t1 along the line: a strip across the line, cut to the tile.
        fun band(t0: Double, t1: Double): KitePath? {
            val reach = w + h
            val a = along(t0)
            val b = along(t1)
            val corners = listOf(
                a[0] + cos * reach to a[1] - sin * reach, b[0] + cos * reach to b[1] - sin * reach,
                b[0] - cos * reach to b[1] + sin * reach, a[0] - cos * reach to a[1] + sin * reach,
            )
            val cut = clipToRect(corners, x0, y0, x1, y1)
            if (cut.size < 3) return null
            return KitePath.Builder().apply {
                moveTo(cut[0].first, cut[0].second)
                for (k in 1 until cut.size) lineTo(cut[k].first, cut[k].second)
                close()
            }.build()
        }
        fun solid(t0: Double, t1: Double, color: RgbColor, a: Double) {
            if (a <= 0.0 || t1 - t0 <= 1e-9) return
            band(t0, t1)?.let { canvas.fillPath(it, ctm, color, evenOdd = false, alpha = a, blendMode = KiteBlendMode.Normal) }
        }
        // Before the first stop and after the last, the colour stays flat.
        solid(0.0, at.first(), colors.first(), stops.first().alpha)
        for (k in 0 until stops.lastIndex) {
            val t0 = at[k]
            val t1 = at[k + 1]
            if (t1 - t0 <= 1e-9) continue
            val c0 = colors[k]
            val c1 = colors[k + 1]
            val a0 = stops[k].alpha
            val a1 = stops[k + 1].alpha
            if (kotlin.math.abs(a0 - a1) <= 1e-6) {
                if (a0 <= 0.0) continue
                if (c0 == c1) { solid(t0, t1, c0, a0); continue }
                val path = band(t0, t1) ?: continue
                val shading = KiteShading.Axial(
                    KiteColorSpace.DeviceRGB, background = null, bbox = null, coords = along(t0) + along(t1), domain = doubleArrayOf(0.0, 1.0),
                    function = KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, doubleArrayOf(c0.r, c0.g, c0.b), doubleArrayOf(c1.r, c1.g, c1.b), 1.0),
                    extendStart = true, extendEnd = true,
                )
                canvas.fillShading(shading, ctm, path, alpha = a0, blendMode = KiteBlendMode.Normal)
                continue
            }
            val strips = kotlin.math.ceil((t1 - t0) * length / GRADIENT_STRIP_PT).toInt().coerceIn(2, MAX_GRADIENT_STRIPS)
            for (i in 0 until strips) {
                val f = (i + 0.5) / strips
                val a = a0 + (a1 - a0) * f
                if (a <= 0.0) continue
                fun mix(v0: Double, v1: Double) = ((v0 * a0 * (1 - f) + v1 * a1 * f) / a).coerceIn(0.0, 1.0)
                solid(t0 + (t1 - t0) * i / strips, t0 + (t1 - t0) * (i + 1) / strips, RgbColor(mix(c0.r, c1.r), mix(c0.g, c1.g), mix(c0.b, c1.b)), a)
            }
        }
        solid(at.last(), 1.0, colors.last(), stops.last().alpha)
    }

    /**
     * Where each stop sits along the gradient line, from 0 to 1 (and past them for a stop outside
     * the line): a stop without a position halfway between its neighbours that have one, and no
     * stop before the one before it (CSS Images 3, 3.5.3).
     */
    private fun stopPositions(stops: List<GradientStop>, length: Double): DoubleArray {
        val positions = arrayOfNulls<Double>(stops.size)
        for ((i, stop) in stops.withIndex()) positions[i] = stop.position?.resolve(length)?.div(length)
        if (positions[0] == null) positions[0] = 0.0
        if (positions[stops.lastIndex] == null) positions[stops.lastIndex] = 1.0
        var i = 1
        while (i < stops.size) {
            if (positions[i] == null) {
                val start = i - 1
                var end = i
                while (positions[end] == null) end++
                val from = positions[start]!!
                val to = positions[end]!!
                for (k in start + 1 until end) positions[k] = from + (to - from) * (k - start) / (end - start)
                i = end
            }
            i++
        }
        var max = Double.NEGATIVE_INFINITY
        return DoubleArray(stops.size) { k -> maxOf(positions[k]!!, max).also { max = it } }
    }

    /** The colour of the gradient along its line, from 0 to 1: a straight blend between each pair of [colors], at [at]. */
    private fun gradientFunction(colors: List<RgbColor>, at: DoubleArray): KiteFunction? {
        // The function runs over 0 to 1: the colour before the first stop and after the last stays flat.
        val points = ArrayList<Pair<Double, RgbColor>>()
        if (at.first() > 0.0) points += 0.0 to colors.first()
        for (k in colors.indices) points += at[k].coerceIn(0.0, 1.0) to colors[k]
        if (at.last() < 1.0) points += 1.0 to colors.last()
        if (points.size < 2) return null
        fun rgb(c: RgbColor) = doubleArrayOf(c.r, c.g, c.b)
        val segments = (0 until points.size - 1).map { k ->
            KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, rgb(points[k].second), rgb(points[k + 1].second), 1.0)
        }
        if (segments.size == 1) return segments[0]
        val bounds = DoubleArray(points.size - 2) { k -> points[k + 1].first }
        val encode = DoubleArray(segments.size * 2) { k -> if (k % 2 == 0) 0.0 else 1.0 }
        return KiteFunction.Type3(doubleArrayOf(0.0, 1.0), null, segments, bounds, encode)
    }

    /**
     * The outer `box-shadow`s of a box, the first listed on top, outside its border box only
     * (CSS Backgrounds 3, 7.1.1). A blur is a few rings that fade out, not a real gaussian (#28).
     */
    private fun paintShadows(
        canvas: KiteCanvas, ctm: KiteMatrix, s: ComputedStyle,
        left: Double, bottom: Double, right: Double, top: Double, radii: DoubleArray?,
    ) {
        val outer = s.shadows.filter { !it.inset && it.alpha > 0.0 }
        if (outer.isEmpty()) return
        val outside = KitePath.Builder().apply {
            rectangle(-displayWidth, -displayHeight, displayWidth * 3, displayHeight * 3)
            roundedRect(left, bottom, right, top, radii)
        }.build()
        canvas.pushClip(outside, ctm, evenOdd = true)
        try {
            for (shadow in outer.asReversed()) {
                val color = shadow.color ?: s.color
                val alpha = if (shadow.color == null) shadow.alpha * s.colorAlpha else shadow.alpha
                val rings = if (shadow.blur > 0.0) SHADOW_RINGS else 1
                for (k in 0 until rings) {
                    // Inside k + 1 rings the alpha is k + 1 shares of the shadow's own, so the blur
                    // fades evenly from its outer ring to the core. Rings of one colour stack alike in any order.
                    val before = alpha * k / rings
                    val after = alpha * (k + 1) / rings
                    val layer = 1.0 - (1.0 - after) / (1.0 - before)
                    // From half the blur outside the shadow's edge to half the blur inside it. CSS y runs down.
                    val grow = shadow.spread + if (rings == 1) 0.0 else shadow.blur / 2 - shadow.blur * k / (rings - 1)
                    val l = left - grow + shadow.x
                    val r = right + grow + shadow.x
                    val b = bottom - grow - shadow.y
                    val t = top + grow - shadow.y
                    if (r <= l || t <= b) continue
                    val shape = KitePath.Builder().apply { roundedRect(l, b, r, t, grownRadii(radii, grow)) }.build()
                    canvas.fillPath(shape, ctm, color, evenOdd = false, alpha = layer, blendMode = KiteBlendMode.Normal)
                }
            }
        } finally {
            canvas.popClip()
        }
    }

    /**
     * A grey box, for a media element without a poster (#29). It draws no play button, because a
     * page plays nothing by itself: a player such as `kitepdf-media` draws its own control over
     * the box (#31). [left] and [bottom] are in the page's y-up space, as [paintImage] takes them.
     */
    private fun paintMediaPlaceholder(canvas: KiteCanvas, deviceCtm: KiteMatrix, left: Double, bottom: Double, width: Double, height: Double) {
        if (width <= 0.0 || height <= 0.0) return
        rectFill(canvas, deviceCtm, left, bottom, width, height, MEDIA_PLACEHOLDER)
    }

    /**
     * The `<video>` and `<audio>` elements on this page, in painting order, each with its box, its
     * sources and its flags (#29). A player that an app places over [EpubMedia.rect] plays what the
     * page shows the poster or the placeholder of.
     */
    public val media: List<EpubMedia> get() = buildMedia(laidOut())

    /**
     * The animated images of this page, block and inline, each once (#939). Empty while the page's
     * content is out of memory: reading them never lays a dropped chapter out again.
     */
    override val animations: List<io.github.yuroyami.kitepdf.core.render.KiteImageAnimation>
        get() {
            if (!isContentLoaded) return emptyList()
            val page = laidOut()
            val out = LinkedHashSet<io.github.yuroyami.kitepdf.core.render.KiteImageAnimation>()
            fun add(image: KiteImageData?, svg: SvgImage?, zipPath: String) {
                image?.animation?.let(out::add)
                // An SVG reads its pictures here, since a viewer asks before the first draw of the page (#1298).
                val dir = resourceDir(zipPath)
                svg?.animations(svgLoader(dir), svgPictures(dir))?.let(out::addAll)
            }
            for (box in page.images) add(box.image, box.svg, box.zipPath)
            for (line in page.lines) for (im in line.images) add(im.image, im.svg, im.zipPath)
            return out.toList()
        }

    /** This page at [moment]. */
    internal fun at(moment: EpubMoment): EpubPage = EpubPage(doc, chapter, index, pageWidth, pageHeight, frame, moment)

    @kotlin.concurrent.Volatile
    private var moves: EpubMotion? = null

    /**
     * The animations of the SVGs on this page, SMIL and CSS, all on one clock: an `svg` in the text,
     * and an SVG file that an `img`, a background or an inline frame shows (#1378). Null when none
     * moves, and while the page's content is out of memory: reading it never lays a dropped chapter
     * out again. The page itself paints the pictures without their animations.
     */
    override val motion: io.github.yuroyami.kitepdf.core.KiteMotion?
        get() {
            if (moment != null || !isContentLoaded) return null
            val page = laidOut()
            if (!mayMove(page)) return null
            val placements = SvgPlacements()
            render(placements, displayToDeviceBase(), null)
            val moving = LinkedHashSet<SvgImage>()
            for ((svg, _) in placements.placed) if (svg !in moving && svg.motion != null) moving += svg
            if (moving.isEmpty()) return null
            val images = moving.toList()
            moves?.takeIf { it.isOf(images) }?.let { return it }
            return EpubMotion(this, images, clock = { doc.scriptTimeOf(chapter) }).also { moves = it }
        }

    /** Whether [page] shows an SVG at all, so a page of text pays only this look. */
    private fun mayMove(page: PageRender): Boolean =
        page.images.any { it.svg != null } || page.embedBoxes.isNotEmpty() || page.lines.any { line -> line.images.any { it.svg != null } } ||
            page.decoBoxes.any { box -> box.style.backgroundLayers.any { layer -> (layer.image as? CssBackgroundImage.Url)?.let { doc.showsSvg(it.url) } == true } }

    /** The elements at ([x], [y]) of the page inside [svg], an outermost `<svg>` of it that moves, as it looks at [millis], or null for one that stands still. */
    internal fun movingAt(svg: KiteXmlNode.Element, x: Double, y: Double, millis: Long): List<KiteXmlNode.Element>? =
        svgPointsAt(x, y).firstOrNull { it.first.source === svg }?.let { (image, px, py) -> image.motion?.elementsAt(px, py, millis) }

    /** The `svg` elements of the text whose picture covers ([x], [y]) in display space, in painting order, each with the point in its own space. */
    internal fun svgPointsAt(x: Double, y: Double): List<Triple<SvgImage, Double, Double>> = svgPlaces(laidOut()).mapNotNull { (svg, m) ->
        val det = m.a * m.d - m.b * m.c
        if (det == 0.0 || !det.isFinite()) return@mapNotNull null
        val dx = x - m.e
        val dy = y - m.f
        val px = (dx * m.d - dy * m.c) / det
        val py = (dy * m.a - dx * m.b) / det
        if (px in 0.0..svg.width && py in 0.0..svg.height) Triple(svg, px, py) else null
    }

    private fun buildMedia(page: PageRender): List<EpubMedia> = page.images.mapNotNull { box ->
        val info = box.media ?: return@mapNotNull null
        EpubMedia(
            imageRect(page, box),
            info.kind,
            info.sources.mapNotNull { source -> doc.mediaAddress(source.href)?.let { EpubMediaSource(it, source.type ?: doc.resourceType(it)) } },
            info.poster?.let(doc::mediaAddress), info.controls, info.autoplay, info.loop, info.muted, info.id,
            info.tracks.filter { doc.mediaAddress(it.href) != null },
        )
    }

    /**
     * The inline frames and the HTML objects on this page, in document order, each with its box
     * and the document it embeds (#40). The page paints a frame's document of the book in its box
     * (#528) and an object's fallback children in its own, so an app can place a web view over
     * [EpubEmbed.rect] for the rest.
     */
    public val embeds: List<EpubEmbed> get() = buildEmbeds(laidOut())

    private fun buildEmbeds(page: PageRender): List<EpubEmbed> {
        // Where this page's share of the block axis ends: its height, or its width in vertical writing.
        val end = page.startY + (if (page.vertical) page.pageWidth else page.pageHeight) - 2 * page.margin
        return page.embedBoxes.mapNotNull { box ->
            val info = box.embed ?: return@mapNotNull null
            var whole = true
            val rect = if (box is ImageBox) imageRect(page, box) else {
                // An object's content box, cut to this page, as the engine lays it out on both axes.
                val s = box.style
                val inlineStart = page.margin + box.x + s.borderLeft.effective + s.paddingLeftPt
                val inlineSize = box.borderBoxWidth - s.borderLeft.effective - s.paddingLeftPt - s.paddingRightPt - s.borderRight.effective
                val contentTop = box.y + s.borderTop.effective + s.paddingTopPt
                val contentBottom = box.bottom - s.paddingBottomPt - s.borderBottom.effective
                val top = maxOf(contentTop, page.startY)
                val bottom = minOf(contentBottom, end)
                if (bottom <= top || inlineSize <= 0.0) return@mapNotNull null
                whole = top == contentTop && bottom == contentBottom
                if (page.vertical) {
                    val a = columnX(page, top)
                    val b = columnX(page, bottom)
                    io.github.yuroyami.kitepdf.core.KiteRectangle(minOf(a, b), inlineStart, maxOf(a, b), inlineStart + inlineSize)
                } else {
                    io.github.yuroyami.kitepdf.core.KiteRectangle(inlineStart, displayY(page, top), inlineStart + inlineSize, displayY(page, bottom))
                }
            }
            EpubEmbed(rect, info.kind, info.href, info.type, info.id, whole)
        }
    }

    /** The content box of the block image [box] on [page], in display space. */
    private fun imageRect(page: PageRender, box: ImageBox): io.github.yuroyami.kitepdf.core.KiteRectangle {
        val inset = imageInset(box.style)
        val (left, top) = if (page.vertical) {
            minOf(columnX(page, box.y + inset.blockStart), columnX(page, box.bottom - inset.blockEnd)) to page.margin + box.x + inset.inlineStart
        } else {
            (page.margin + box.x + inset.inlineStart) to displayY(page, box.y + inset.blockStart)
        }
        return io.github.yuroyami.kitepdf.core.KiteRectangle(left, top, left + box.drawWidth, top + box.drawHeight)
    }

    private fun rectFill(
        canvas: KiteCanvas, ctm: KiteMatrix, x: Double, yBottom: Double, w: Double, h: Double,
        color: RgbColor, alpha: Double = 1.0,
    ) {
        if (w <= 0.0 || h <= 0.0) return
        val path = KitePath.Builder().apply { rectangle(x, yBottom, w, h) }.build()
        canvas.fillPath(path, ctm, color, evenOdd = false, alpha = alpha, blendMode = KiteBlendMode.Normal)
    }

    /* ── links ───────────────────────────────────────────────────────────── */

    /**
     * The tappable link regions on this page, in display space (same rect
     * convention as [KiteStructuredText]: y-min in `bottom`, y-max in `top`,
     * y measured downward). One rect per line a link touches; consecutive
     * same-target runs on a line merge into one rect. Internal targets are
     * `zipPath#fragment` strings resolvable via `EpubDocument.pageIndexOfHref`;
     * external URLs are verbatim.
     */
    public val links: List<EpubLink> get() = doc.linksOf(chapter, index) { page -> buildLinks(page) }

    /** A part of a line that can be in a link: from [start] to [end] along the line, and its own box for a [picture]. */
    private class LinkPart(val start: Double, val end: Double, val href: String?, val picture: KiteRectangle? = null, val image: PlacedImage? = null)

    private fun buildLinks(page: PageRender): List<EpubLink> {
        val out = ArrayList<EpubLink>()
        for (line in page.lines) {
            // A vertical line is a column: the run extent goes down the page
            // and the line's own thickness goes across it.
            val acrossLow: Double
            val acrossHigh: Double
            if (page.vertical) {
                val a = columnX(page, line.yTop)
                val b = columnX(page, line.yTop + line.height)
                acrossLow = minOf(a, b); acrossHigh = maxOf(a, b)
            } else {
                acrossLow = displayY(page, line.yTop); acrossHigh = acrossLow + line.height
            }
            // The text, the pictures and the formulas of the line (#1206), in their order along it.
            val parts = ArrayList<LinkPart>()
            for (r in line.runs) if (!r.isAnnotation && r.visible) {
                // The padding and the border of a link are in it.
                val before = if (r.href == null) 0.0 else r.opens.reach({ it.href == r.href }, InlineBox::isLink)
                val after = if (r.href == null) 0.0 else r.closes.reach({ it.href == r.href }, InlineBox::isLink)
                // A place without text counts for the sides of the link there.
                if (r.glyphs.isEmpty() && before + after <= 0.0) continue
                parts += LinkPart(page.margin + r.x - before, runEnd(page, r) + after, r.href)
            }
            for (m in line.maths) if (m.visible) parts += LinkPart(page.margin + m.x, page.margin + m.x + m.box.width, m.href)
            for (im in line.images) if (im.visible) {
                val box = im.frame?.let { displayRect(page, it) } ?: inlineImageRect(page, line, im)
                // The room of the link goes from the margins of the picture to its own sides.
                fun room(sides: List<BoxSide>, own: Double) =
                    if (im.href == null || sides.none { it.box.href == im.href }) 0.0 else own + sides.reach({ it.href == im.href }, InlineBox::isLink)
                val margins = im.margins
                val before = room(im.opens, margins.first)
                val after = room(im.closes, margins.second)
                parts += if (page.vertical) {
                    LinkPart(box.bottom - before, box.top + after, im.href, KiteRectangle(box.left, box.bottom - before, box.right, box.top + after), im)
                } else {
                    LinkPart(box.left - before, box.right + after, im.href, KiteRectangle(box.left - before, box.bottom, box.right + after, box.top), im)
                }
            }
            parts.sortBy { it.start }
            var i = 0
            while (i < parts.size) {
                val href = parts[i].href
                if (href == null) { i++; continue }
                var j = i
                // A picture that a transform of its own moves is a link where it stands.
                fun stands(part: LinkPart) = part.image?.moved == null
                if (stands(parts[i])) while (j + 1 < parts.size && parts[j + 1].href == href && stands(parts[j + 1])) j++
                val start = parts[i].start
                val end = parts[j].end
                // A picture alone in its link is the link; with text beside it the link is as high as the line.
                val alone = parts[i].picture.takeIf { i == j }
                out.add(
                    EpubLink(
                        // A transformed box moves its links with its paint (#28).
                        rect = movedRect(
                            alone ?: if (page.vertical) KiteRectangle(acrossLow, start, acrossHigh, end) else KiteRectangle(start, acrossLow, end, acrossHigh),
                            displayTransformAt(page, line, parts[i].image.takeIf { i == j }),
                        ),
                        href = href,
                        kind = doc.linkKind(chapter, href),
                    ),
                )
                i = j + 1
            }
        }
        // A block lifted out of an inline <a> is part of that link, so its
        // whole box is clickable, cut to this page (#214, #1234).
        for (box in page.linkBoxes) {
            val href = box.linkHref ?: continue
            if (!box.style.visible) continue
            val rect = displayRect(page, box) ?: continue
            out.add(EpubLink(rect = movedRect(rect, displayTransformAt(page, box.decoRank)), href = href, kind = doc.linkKind(chapter, href)))
        }
        // The links inside an <svg> written in the chapter, each over what it draws (SVG 2, 16.1).
        for ((svg, m) in svgPlaces(page)) {
            for ((raw, rect) in svg.linkAreas(m)) {
                val href = doc.svgLinkOf(chapter, frame?.path, raw)
                out.add(EpubLink(rect, href, doc.linkKind(chapter, href)))
            }
        }
        return out
    }

    private fun runEnd(page: PageRender, r: PlacedRun): Double =
        page.margin + r.x + r.glyphs.sumOf { it.advanceWidth } * r.fontSize / 1000.0

    /* ── accessibility ───────────────────────────────────────────────────── */

    /**
     * What this page says, in the order a reader that speaks would say it:
     * one item per block of text or per image, each carrying the role its
     * source element declared (`<h2>` is a heading, `<li>` a list item).
     *
     * Left out: anything marked `aria-hidden="true"` or `role="presentation"`,
     * and an image with `alt=""`, which is how authors mark decoration.
     *
     * An `<svg>` written in the chapter gives its name, and then the text and the named
     * pictures in it, unless its role is `img` (#1390).
     *
     * Order is the page's own top-to-bottom, which is document order for
     * everything except boxes deliberately overlapped by absolute positioning.
     * An absolute box with no `top` or `bottom` reads where it stands in the document.
     *
     * ```kotlin
     * for (item in page.readingOrder()) speak(item.role, item.text)
     * ```
     */
    override fun readingOrder(): List<KiteReadingItem> = readingItems(null)

    /**
     * The reading order of the page, or with an [id], of the text of the element with that id
     * only, and of none of its images (#525).
     */
    internal fun readingItems(id: String?): List<KiteReadingItem> {
        val page = laidOut()
        // Each item with the height it reads at, and its place in the document among those at one height.
        val out = ArrayList<Triple<Double, Int, KiteReadingItem>>()
        var owner: TextBlockBox? = null
        var speech: SpeechHint? = null
        var top = 0.0
        var order = 0
        val words = StringBuilder()
        var lastEnd = KiteLineEnd.SPACE
        // Where the words are on the page, for a screen reader's focus (#427).
        var bounds: KiteRectangle? = null

        fun flushText() {
            val o = owner
            if (o != null && words.isNotEmpty()) {
                readingItem(o.semantics, words.toString(), speech, bounds)?.let { out.add(Triple(top, order, it)) }
            }
            words.clear()
            bounds = null
        }

        // The text of an <svg> written in the chapter, and the pictures in it, follow the name of the <svg> (#1390).
        val drawings by lazy { svgPlaces(page) }
        // An <image> without a name is left out: the <svg> around it is a picture already, as the usual cover page has it.
        fun inside(svg: SvgImage?): List<KiteReadingItem> =
            if (svg == null) emptyList() else drawings.firstOrNull { it.first === svg }?.let { (_, m) -> svg.readingOrder(m, itself = false) }.orEmpty()
                .filterNot { it.role == KiteRole.IMAGE && it.text.isEmpty() && it.description == null }

        for (part in textParts(page)) {
            val line = part.line
            val lineRuns = line.runs.filter { part.holds(it.x) && (id == null || id in it.ids) }
            val lineMaths = line.maths.filter { part.holds(it.x) && (id == null || id in it.ids) }
            if (id != null && lineRuns.isEmpty() && lineMaths.isEmpty()) continue
            // A float that its author names or hides is read, or not, on its own.
            val own = line.owner
            val of = if (own !== part.owner && own?.semantics?.let { it.hidden || it.label != null } == true) own else part.owner
            if (of !== owner) { flushText(); owner = of; speech = null; top = part.top; order = line.readOrder }
            // A pronunciation splits the text, so its phoneme covers exactly its own span. A block
            // that a label replaces is one item, whatever its runs say (#39).
            val spans = if (owner?.semantics?.label != null) listOf(LinePart(null, lineRuns, lineMaths)) else speechParts(lineRuns, lineMaths)
            for ((hint, runs, maths) in spans) {
                if (hint !== speech) { flushText(); speech = hint; top = part.top; order = line.readOrder }
                extractLine(page, line, runs, maths = maths)?.let { text ->
                    if (words.isNotEmpty() && lastEnd != KiteLineEnd.NONE) words.append(' ')
                    words.append(text.text)
                    lastEnd = part.end
                    val box = movedLine(text, displayTransformAt(page, line.paintRank)).bounds
                    bounds = bounds?.union(box) ?: box
                }
            }
            if (id != null) continue
            for (img in line.images) {
                if (!part.holds(img.x) || img.alt?.isEmpty() == true) continue   // decorative
                val box = movedRect(inlineImageRect(page, line, img), displayTransformAt(page, line, img))
                val drawing = img.svg?.takeIf { img.zipPath.isEmpty() }
                val said = drawing?.source?.let(::svgSaid)
                out.add(Triple(line.readTop, line.readOrder, KiteReadingItem(KiteRole.IMAGE, img.alt.orEmpty(), bounds = box, description = said?.description?.takeIf { it != img.alt })))
                for (item in inside(drawing)) out.add(Triple(line.readTop, line.readOrder, item))
            }
        }
        flushText()

        if (id == null) for (img in page.images) {
            val sem = img.semantics ?: continue
            if (sem.hidden) continue
            val box = movedRect(imageRect(page, img), displayTransformAt(page, img.contentRank))
            out.add(Triple(img.readTop, img.readOrder, KiteReadingItem(KiteRole.IMAGE, sem.label.orEmpty(), sourceType = sem.epubType, bounds = box, description = sem.description)))
            for (item in inside(img.svg?.takeIf { img.zipPath.isEmpty() })) out.add(Triple(img.readTop, img.readOrder, item))
        }
        return out.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
    }

    /**
     * Where the painter draws the inline picture [img] of [line], in display space: on the
     * baseline of a horizontal line, or from the line-over side of a vertical one.
     */
    private fun inlineImageRect(page: PageRender, line: PositionedLine, img: PlacedImage): KiteRectangle {
        if (page.vertical) {
            val bandBottom = page.startY + (displayWidth - 2 * page.margin)
            val x = columnX(
                page,
                if (page.verticalLr) minOf(line.yTop + line.height, bandBottom) - line.ascent + img.rise else line.yTop + line.ascent - img.rise,
            )
            val top = page.margin + img.x
            return KiteRectangle(x, top, x + img.width, top + img.height)
        }
        val baseline = displayY(page, line.yTop + line.ascent) - img.rise
        val left = page.margin + img.x
        return KiteRectangle(left, baseline - img.height, left + img.width, baseline)
    }

    private fun readingItem(sem: BoxSemantics?, text: String, speech: SpeechHint?, bounds: KiteRectangle?): KiteReadingItem? {
        if (sem?.hidden == true) return null
        val spoken = (sem?.label ?: text).trim()
        if (spoken.isEmpty()) return null
        return KiteReadingItem(
            sem?.role ?: KiteRole.TEXT, spoken, sem?.headingLevel ?: 0, sem?.epubType, speech?.phoneme, speech?.alphabet,
            bounds = bounds,
        )
    }

    /** The runs and the formulas of a line that one pronunciation covers, or that have none. */
    private data class LinePart(val hint: SpeechHint?, val runs: List<PlacedRun>, val maths: List<PlacedMath>)

    /** The [runs] and [maths] of a line in reading order, cut where the pronunciation they belong to changes. */
    private fun speechParts(runs: List<PlacedRun>, maths: List<PlacedMath>): List<LinePart> {
        val parts = ArrayList<LinePart>()
        var partRuns = ArrayList<PlacedRun>()
        var partMaths = ArrayList<PlacedMath>()
        var hint: SpeechHint? = null
        fun cut(next: SpeechHint?) {
            if ((partRuns.isNotEmpty() || partMaths.isNotEmpty()) && next !== hint) {
                parts += LinePart(hint, partRuns, partMaths)
                partRuns = ArrayList()
                partMaths = ArrayList()
            }
            hint = next
        }
        val formulas = maths.sortedBy { it.x }
        var next = 0
        fun formulasBefore(limit: Double) {
            while (next < formulas.size && formulas[next].x < limit) formulas[next++].let { cut(it.speech); partMaths += it }
        }
        for (run in runs.filter { !it.isAnnotation && it.glyphs.isNotEmpty() }.sortedBy { it.x }) {
            formulasBefore(run.x)
            cut(run.speech)
            partRuns += run
        }
        formulasBefore(Double.POSITIVE_INFINITY)
        if (partRuns.isNotEmpty() || partMaths.isNotEmpty()) parts += LinePart(hint, partRuns, partMaths)
        return parts
    }

    /* ── structured text (extraction / search) ───────────────────────────── */

    /** Built once per live chapter and dropped with its pages, so search over a book stays bounded. */
    override fun textContent(): KiteStructuredText =
        scoped { doc.structuredTextOf(chapter, index) { page -> buildStructuredText(page) } }

    /**
     * A stretch of [line] in the reading order of a page: what starts from [from] and before [to].
     * It reads in the paragraph [owner], which is another one than the line's own for a floated span,
     * and joins the text after it as [end] says. [top] is the top of the line of that paragraph.
     */
    private class TextPart(val owner: TextBlockBox?, val line: PositionedLine, val from: Double, val to: Double, var end: KiteLineEnd, val top: Double) {
        fun holds(x: Double) = x >= from && x < to
    }

    /**
     * The text of [page] in reading order. The lines of an inline-block that holds blocks (#840), and
     * those of a float or an absolute box in the text (#1192), read where the box stands in its line,
     * between the text before it and the text after it.
     */
    private fun textParts(page: PageRender): List<TextPart> {
        val out = ArrayList<TextPart>()
        val shown = page.lines.toHashSet()
        fun linesOf(box: LayoutBox, into: MutableCollection<PositionedLine>) {
            when (box) {
                is BlockBox -> for (c in box.children) linesOf(c, into)
                is TableBox -> for (r in box.rows) for (cell in r.cells) linesOf(cell, into)
                is TextBlockBox -> into.addAll(box.lines)
                else -> {}
            }
        }
        fun read(line: PositionedLine, owner: TextBlockBox?, top: Double) {
            fun part(from: Double, to: Double, end: KiteLineEnd) {
                // A run starts at the end of the one before it but for the rounding.
                val part = TextPart(owner, line, from - READ_EPSILON, to - READ_EPSILON, end, top)
                if (line.runs.any { !it.isAnnotation && it.glyphs.isNotEmpty() && part.holds(it.x) } ||
                    line.maths.any { part.holds(it.x) } || line.images.any { part.holds(it.x) }
                ) out += part
            }
            val rtl = line.owner?.style?.direction == io.github.yuroyami.kitepdf.epub.css.Direction.RTL
            // Where the boxes at one x stand in the text.
            val places = HashMap<LayoutBox, Int>()
            if (line.asides.isNotEmpty() && line.blocks.isNotEmpty()) {
                line.owner?.runs?.forEachIndexed { i, run -> (run.aside ?: run.block)?.let { places[it] = i } }
            }
            val items = (line.blocks.map { LineAside(it, it.x) } + line.asides)
                .sortedWith(compareBy<LineAside> { if (rtl) -it.x else it.x }.thenBy { places[it.box] ?: 0 })
            // How far the line is read, from its left or, in right-to-left text, from its right.
            var from = Double.NEGATIVE_INFINITY
            var to = Double.POSITIVE_INFINITY
            var boxRead = false
            for (item in items) {
                val b = item.box
                val aside = b.style.outOfFlow
                val own = ArrayList<PositionedLine>()
                linesOf(b, own)
                if (aside && own.none { it in shown }) continue
                // An icon without text parts no words.
                if (!aside && own.isEmpty() && (b as? BlockBox)?.children?.isEmpty() == true) continue
                if (rtl) part(maxOf(from, item.x), to, item.before) else part(from, minOf(to, item.x), item.before)
                val before = out.size
                // A floated span is part of the paragraph's text, so a drop cap and the letters after it are one word.
                val inText = b.style.fromLine && b is BlockBox && b.children.all { it is TextBlockBox }
                for (l in own) if (l in shown) { if (inText) read(l, owner, top) else read(l, l.owner, l.readTop) }
                boxRead = out.size > before
                if (inText && boxRead) out.last().end = item.after
                if (rtl) to = minOf(to, item.x) else from = maxOf(from, if (aside) item.x else b.x + b.borderBoxWidth)
            }
            val before = out.size
            part(from, to, line.end)
            // A break after a box that ends the line is still a break.
            if (out.size == before && boxRead && (line.end == KiteLineEnd.HARD || line.end == KiteLineEnd.SPACE)) out.last().end = line.end
        }
        val inner = HashSet<PositionedLine>()
        for (line in page.lines) for (b in line.boxes) linesOf(b, inner)
        for (line in page.lines) if (line !in inner) read(line, line.owner, line.readTop)
        return out
    }

    /**
     * Blocks = consecutive page lines sharing one owning [TextBlockBox];
     * lines rebuild their text from the placed runs (in x order, ruby
     * overlays excluded), restoring the collapsed inter-word spaces from the
     * pen gaps, since spaces are never drawn as glyphs.
     */
    private fun buildStructuredText(page: PageRender): KiteStructuredText {
        val blocks = ArrayList<KiteTextBlock>()
        var curOwner: TextBlockBox? = null
        var curLines = ArrayList<KiteTextLine>()
        fun flush() {
            if (curLines.isNotEmpty()) { blocks.add(KiteTextBlock(curLines)); curLines = ArrayList() }
        }
        // Where each line starts in the chapter's text, for the offsets of its chars (#944). A frame's page has none.
        var at = if (frame == null) doc.pageSourceStart(chapter, index) else -1
        val starts = HashMap<PositionedLine, Int>()
        for (line in page.lines) {
            starts[line] = at
            if (at >= 0) at += line.sourceLength
        }
        for (part in textParts(page)) {
            val line = part.line
            val text = extractLine(page, line, sourceAt = starts[line] ?: -1, from = part.from, to = part.to, end = part.end) ?: continue
            if (part.owner !== curOwner) { flush(); curOwner = part.owner }
            curLines += movedLine(text, displayTransformAt(page, line.paintRank))
        }
        flush()
        // The text an SVG draws reads where the SVG stands, before the first block below its own (#523).
        for (svg in svgTexts(page)) for (block in svg.text.blocks) {
            val top = block.lines.first().bounds.bottom
            val at = if (page.vertical) blocks.size else blocks.indexOfFirst { it.lines.first().bounds.bottom > top }.takeIf { it >= 0 } ?: blocks.size
            blocks.add(at, block)
        }
        return KiteStructuredText(blocks)
    }

    /**
     * The text of each `<svg>` element that [page] paints, in display space (#523): one written in
     * the chapter, or the root of an SVG spine item. An SVG file that an `<img>` shows is a picture,
     * and its text is not the page's, as in a browser. The page paints itself into a canvas that
     * keeps each SVG with its matrix, so the text lands where the picture does, moved by any
     * transform around it. A page without such an element costs nothing.
     */
    private fun svgTexts(page: PageRender): List<SvgTextContent> = svgPlaces(page).map { (svg, m) -> svg.textContent(m) }

    /** Each `<svg>` element that [page] paints, with the matrix from its CSS pixels to display space. */
    private fun svgPlaces(page: PageRender): List<Pair<SvgImage, KiteMatrix>> {
        val elements = HashSet<SvgImage>()
        for (box in page.images) if (box.zipPath.isEmpty()) box.svg?.let(elements::add)
        for (line in page.lines) for (im in line.images) if (im.zipPath.isEmpty()) im.svg?.let(elements::add)
        if (elements.isEmpty()) return emptyList()
        val placements = SvgPlacements()
        // Painting maps the page's y-up space to the device. This flip makes the device the display space.
        render(placements, displayToDeviceBase(), null)
        return placements.placed.filter { it.first in elements }
    }

    /** Where this page paints [svg], an outermost `<svg>` of its chapter's tree, or null when it does not (#1377). */
    internal fun svgPlaceOf(svg: KiteXmlNode.Element): SvgPlace? =
        svgPlaces(laidOut()).firstOrNull { it.first.source === svg }?.let { (image, m) -> SvgPlace(m, image.width, image.height) }

    /**
     * [line] moved by [m] when [m] only moves and scales, so its char edges stay in order along
     * it. The text of a turned, skewed or mirrored box stays where the layout put it (#28).
     */
    private fun movedLine(line: KiteTextLine, m: KiteMatrix?): KiteTextLine {
        if (m == null || m.b != 0.0 || m.c != 0.0 || m.a <= 0.0 || m.d <= 0.0) return line
        // The edges of a column run down the page.
        val edges = DoubleArray(line.charEdges.size) { if (line.vertical) m.d * line.charEdges[it] + m.f else m.a * line.charEdges[it] + m.e }
        return KiteTextLine(line.text, movedRect(line.bounds, m), edges, line.vertical, line.end, line.sourceOffsets)
    }

    /**
     * The text of [line] in reading order with the edges of its chars. With [sourceAt], the
     * chapter offset where the line's text starts, each char also gets its offset in the chapter's
     * text, or -1 for one the layout added (#944). [from] and [to] keep the part of the line
     * between them, which then ends as [end] says, for the text on either side of an inline-block
     * that holds blocks (#840).
     */
    private fun extractLine(
        page: PageRender, line: PositionedLine, only: List<PlacedRun> = line.runs, sourceAt: Int = -1, maths: List<PlacedMath> = line.maths,
        from: Double = Double.NEGATIVE_INFINITY, to: Double = Double.POSITIVE_INFINITY, end: KiteLineEnd = line.end,
    ): KiteTextLine? {
        val runs = only
            .filter { !it.isAnnotation && it.glyphs.isNotEmpty() && it.x >= from && it.x < to }
            .sortedBy { it.x }
        // A formula reads as its linear text, spread over its width, where it stands in the line (#32).
        val formulas = maths.filter { it.x >= from && it.x < to }.sortedBy { it.x }
        if (runs.isEmpty() && formulas.isEmpty()) return null
        val sb = StringBuilder()
        val edges = ArrayList<Double>()
        val srcs = ArrayList<Int>()
        var penEnd = Double.NaN
        var penSize = 0.0
        var nextMath = 0
        fun formulasBefore(limit: Double) {
            while (nextMath < formulas.size && formulas[nextMath].x < limit) {
                val m = formulas[nextMath++]
                val x = page.margin + m.x
                if (!penEnd.isNaN() && x - penEnd > penSize * SPACE_GAP_EM && sb.isNotEmpty() && sb.last() != ' ') {
                    edges.add(penEnd); sb.append(' '); srcs.add(-1)
                }
                for (k in m.text.indices) { edges.add(x + m.box.width * k / m.text.length); sb.append(m.text[k]); srcs.add(-1) }
                penEnd = x + m.box.width
            }
        }
        for (run in runs) {
            formulasBefore(run.x)
            var x = page.margin + run.x
            // Spaces the layout kept, two or more in preserved white space or the ones a line
            // starts with, are each a space char spanning its share of their room (#576).
            val n = run.spacesBefore
            val leading = penEnd.isNaN() && sb.isEmpty() && only === line.runs && from == Double.NEGATIVE_INFINITY
            if (n >= 2 && !penEnd.isNaN() || n >= 1 && leading) {
                val from = if (penEnd.isNaN()) x - run.spacesWidth else penEnd
                for (k in 0 until n) { edges.add(from + (x - from) * k / n); sb.append(' '); srcs.add(-1) }
            } else if (!penEnd.isNaN() && x - penEnd > minOf(run.fontSize, penSize) * SPACE_GAP_EM && sb.isNotEmpty() && sb.last() != ' ') {
                // Words are separate runs with a pen gap where the collapsed space
                // was; restore it as one space char spanning the gap. The smaller of
                // the two sizes judges the gap, since either side may hold the space (#259).
                edges.add(penEnd); sb.append(' '); srcs.add(-1)
            }
            for ((gi, g) in run.glyphs.withIndex()) {
                val gw = g.advanceWidth * run.fontSize / 1000.0
                val t = g.text
                val base = if (sourceAt >= 0) run.sources?.getOrNull(gi) ?: -1 else -1
                var cp = 0
                // A ligature glyph carries several chars: split its advance evenly.
                for (k in t.indices) {
                    edges.add(x + gw * k / t.length); sb.append(t[k])
                    // A glyph's chars follow each other in the text from where the glyph's text starts.
                    val o = if (base >= 0) sourceAt + (base - line.sourceStart) + cp else -1
                    srcs.add(if (o >= sourceAt && o < sourceAt + line.sourceLength) o else -1)
                    if (!(t[k].isHighSurrogate() && k + 1 < t.length && t[k + 1].isLowSurrogate())) cp++
                }
                x += gw
            }
            penEnd = x
            penSize = run.fontSize
        }
        formulasBefore(Double.MAX_VALUE)
        if (sb.isEmpty()) return null
        edges.add(penEnd)
        if (page.vertical) {
            // A column: the char edges run DOWN the page, and the line's own
            // extent is the column's width across it.
            val a = columnX(page, line.yTop)
            val b = columnX(page, line.yTop + line.height)
            return KiteTextLine(
                text = sb.toString(),
                bounds = io.github.yuroyami.kitepdf.core.KiteRectangle(
                    minOf(a, b), edges.first(), maxOf(a, b), edges.last(),
                ),
                charEdges = edges.toDoubleArray(),
                vertical = true,
                end = end,
                sourceOffsets = if (sourceAt >= 0) srcs.toIntArray() else null,
            )
        }
        val top = displayY(page, line.yTop)
        // The layout placed each right-to-left run reversed, so the line stands in visual order;
        // its text reads in logical order, at the paragraph's own direction, with its edges
        // following the logical chars (#933).
        val visualEdges = edges.toDoubleArray()
        val paraLevel = line.owner?.style?.direction?.let { if (it == Direction.RTL) 1 else 0 }
        val logical = io.github.yuroyami.kitepdf.core.text.Bidi.logicalOrder(sb, paraLevel)
        val text = if (logical == null) sb.toString() else buildString(sb.length) { for (i in logical.first) append(sb[i]) }
        val charEdges = if (logical == null) visualEdges else io.github.yuroyami.kitepdf.core.text.Bidi.logicalEdges(visualEdges, logical.first, logical.second)
        return KiteTextLine(
            text = text,
            // Display-space rect: y-min lives in [KiteRectangle.bottom] (see KiteStructuredText).
            bounds = io.github.yuroyami.kitepdf.core.KiteRectangle(visualEdges.first(), top, visualEdges.last(), top + line.height),
            charEdges = charEdges,
            end = end,
            sourceOffsets = if (sourceAt < 0) null else if (logical == null) srcs.toIntArray() else IntArray(srcs.size) { srcs[logical.first[it]] },
        )
    }

    private companion object {
        /** Pen-gap threshold (in em) that reads as a collapsed word space. */
        const val SPACE_GAP_EM = 0.15

        /** How far, in points, rounding may set a run before the place its line is cut at. */
        const val READ_EPSILON = 1e-6

        /** What a frame paints when its document is gone: nothing. */
        val EMPTY_FRAME = PageRender(0.0, emptyList(), emptyList(), emptyList(), 0.0, 0.0, 0.0)
    }
}

/** The rings that stand in for the gaussian of a `box-shadow` blur (#28). */
private const val SHADOW_RINGS = 6

/** The background pictures a document keeps decoded (#28). */
private const val BACKGROUND_BYTES = 32L * 1024 * 1024

/** The most samples of drawn pictures that a book keeps, in bytes. */
private const val DECODED_PICTURE_BYTES = 32L * 1024 * 1024

/** The most copies of a repeated background picture one box paints; a pattern of tiny tiles draws none. */
private const val MAX_BACKGROUND_TILES = 4096

/** How many frame layouts a document keeps (#528). */
private const val MAX_FRAME_RENDERS = 16

/** How deep frames nest before the innermost shows nothing, as a browser stops a loop of frames (#528). */
internal const val MAX_FRAME_DEPTH = 8

/** The most frames one paint of a page draws, at every depth together (#987). */
private const val MAX_FRAMES_PAINTED = 1000

/** A URL with a scheme, which a frame does not show unless it is a data or blob URL (#528). */
private val FRAME_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

/**
 * The address of the document that [e] embeds: an iframe's `src`, or the `data` of an object
 * whose type is HTML or XHTML, by its `type` or by its name (#528, #612). Null for any other.
 */
internal fun embeddedSource(e: KiteXmlNode.Element): String? = embeddedSource(e.tag, e.attrs)

internal fun embeddedSource(tag: String, attrs: Map<String, String>): String? {
    val src = when (tag) {
        "iframe" -> attrs["src"]
        "object" -> attrs["data"]?.takeIf { data ->
            val type = attrs["type"]?.substringBefore(';')?.trim()?.lowercase()
            if (type.isNullOrEmpty()) isDocumentPath(data) else type in EMBED_DOCUMENT_TYPES
        }
        else -> null
    }
    return src?.trim()?.takeIf { it.isNotEmpty() }
}

/** The content box of the frame or object showing [path] on [page], in points, or null when the page has none (#528). */
internal fun frameSizeIn(page: PageRender, path: String): Pair<Double, Double>? {
    for (box in page.embedBoxes) {
        if (box !is ImageBox) continue
        val info = box.embed ?: continue
        if (info.href.substringBefore('#') == path) return box.drawWidth to box.drawHeight
    }
    return null
}

/** How wide, in points, each strip of a gradient's alpha fade is at most, up to [MAX_GRADIENT_STRIPS] of them (#503). */
private const val GRADIENT_STRIP_PT = 2.0

/** The most strips one alpha fade of a gradient paints in. */
private const val MAX_GRADIENT_STRIPS = 64

/** The convex polygon [points] cut to the rectangle from ([x0], [y0]) to ([x1], [y1]), one edge at a time (Sutherland and Hodgman). */
private fun clipToRect(points: List<Pair<Double, Double>>, x0: Double, y0: Double, x1: Double, y1: Double): List<Pair<Double, Double>> {
    var poly = points
    // Each edge keeps the points where inside(p) holds, and cuts the polygon where it crosses the edge.
    fun cut(inside: (Pair<Double, Double>) -> Boolean, cross: (Pair<Double, Double>, Pair<Double, Double>) -> Pair<Double, Double>) {
        if (poly.isEmpty()) return
        val out = ArrayList<Pair<Double, Double>>()
        for (k in poly.indices) {
            val p = poly[k]
            val q = poly[(k + 1) % poly.size]
            val pin = inside(p)
            val qin = inside(q)
            if (pin) out += p
            if (pin != qin) out += cross(p, q)
        }
        poly = out
    }
    fun atX(p: Pair<Double, Double>, q: Pair<Double, Double>, x: Double) = x to p.second + (q.second - p.second) * (x - p.first) / (q.first - p.first)
    fun atY(p: Pair<Double, Double>, q: Pair<Double, Double>, y: Double) = p.first + (q.first - p.first) * (y - p.second) / (q.second - p.second) to y
    cut({ it.first >= x0 }) { p, q -> atX(p, q, x0) }
    cut({ it.first <= x1 }) { p, q -> atX(p, q, x1) }
    cut({ it.second >= y0 }) { p, q -> atY(p, q, y0) }
    cut({ it.second <= y1 }) { p, q -> atY(p, q, y1) }
    return poly
}

/** Points in a CSS pixel. */
private const val CSS_PX = 0.75

/** The grey of a media element without a poster. */
private val MEDIA_PLACEHOLDER = RgbColor(0.85, 0.85, 0.85)

/** How many characters of context a [KiteTextRange] keeps on each side of its text (#944). */
private const val RANGE_CONTEXT = 32

/** How many chapters' texts by offset [EpubDocument] keeps for its text ranges (#944). */
private const val SOURCE_TEXTS = 4

/** [s] with each run of white space as one space. */
private fun collapse(s: String): String = collapseWithMap(s).first

/** [collapse] of [s], with the index in [s] of each char of the result. */
private fun collapseWithMap(s: String): Pair<String, IntArray> {
    val sb = StringBuilder(s.length)
    val map = IntArray(s.length)
    var n = 0
    var space = false
    // Offsets count code points: the map gives the code point index of each char.
    var cp = 0
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val pair = c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
        if (c.isWhitespace()) {
            if (!space) { sb.append(' '); map[n++] = cp; space = true }
        } else {
            sb.append(c); map[n++] = cp
            if (pair) { sb.append(s[i + 1]); map[n++] = cp }
            space = false
        }
        i += if (pair) 2 else 1
        cp++
    }
    return sb.toString() to map.copyOf(n)
}

private fun commonPrefix(a: String, b: String): Int { var n = 0; while (n < a.length && n < b.length && a[n] == b[n]) n++; return n }
private fun commonSuffix(a: String, b: String): Int { var n = 0; while (n < a.length && n < b.length && a[a.length - 1 - n] == b[b.length - 1 - n]) n++; return n }

/** The owner of the chapters that [EpubDocument.keepChapters] keeps when the caller names none. */
private val NO_OWNER = Any()

/** A URL scheme at the start of an href, such as `https:`, which marks an address outside the book. */
private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

private fun EpubLinkKind.toKite(): io.github.yuroyami.kitepdf.core.KiteLinkKind = when (this) {
    EpubLinkKind.LINK -> io.github.yuroyami.kitepdf.core.KiteLinkKind.LINK
    EpubLinkKind.NOTE_REFERENCE -> io.github.yuroyami.kitepdf.core.KiteLinkKind.NOTE_REFERENCE
    EpubLinkKind.GLOSSARY_REFERENCE -> io.github.yuroyami.kitepdf.core.KiteLinkKind.GLOSSARY_REFERENCE
    EpubLinkKind.BIBLIOGRAPHY_REFERENCE -> io.github.yuroyami.kitepdf.core.KiteLinkKind.BIBLIOGRAPHY_REFERENCE
}
