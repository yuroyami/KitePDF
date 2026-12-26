package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas

/**
 * A renderable page from any document handler: the format-neutral
 * `fz_page` equivalent. Both [io.github.yuroyami.kitepdf.PdfPage] and
 * [io.github.yuroyami.kitepdf.epub.EpubPage] implement it, so one viewer /
 * rasterizer path serves every format.
 *
 * All coordinates are in the unit of the page, which is a point (`1pt = 1/72in`) unless
 * [pointsPerUnit] says otherwise, as for a pixel of an SVG image. [displayToDeviceBase] hides
 * the per-format origin convention (PDF is y-up from bottom-left with page
 * rotation; EPUB is y-down from top-left) behind a single mapping onto a
 * top-left-origin, y-down device box `[0, displayWidth] x [0, displayHeight]`.
 */
public interface KitePage {

    /** On-screen page width in units of the page, after any page rotation. */
    public val displayWidth: Double

    /** On-screen page height in units of the page, after any page rotation. */
    public val displayHeight: Double

    /**
     * How many points one unit of [displayWidth] and [displayHeight] is, for a page whose units are
     * not points: `/UserUnit` of a PDF page (ISO 32000-1, 14.11.2), or 0.75 for the pixels of an SVG image. [rasterGeometry] multiplies by
     * it, so an image has the physical size of the page. A viewer that fits the page to its window
     * needs only the ratio of the sides and leaves it out. Always finite and above 0; 1 by default.
     */
    public val pointsPerUnit: Double get() = 1.0

    /**
     * False while [displayWidth] and [displayHeight] would read the page's file first, as the size
     * of a comic page in a [KiteByteSource] does. A source over a network answers slowly, so a
     * viewer shows a placeholder and reads the size off the main thread (#1062). Reading this
     * never reads the file. True by default.
     */
    public val isSizeKnown: Boolean get() = true

    /**
     * Maps unscaled display space onto a top-left-origin, y-down device box
     * `[0, displayWidth] x [0, displayHeight]`. Compose output scaling on top:
     *
     * ```kotlin
     * val ctm = KiteMatrix.scaling(scale, scale).concat(page.displayToDeviceBase())
     * page.renderTo(canvas, ctm)
     * ```
     */
    public fun displayToDeviceBase(): KiteMatrix

    /**
     * Paints the page into [canvas] under [deviceCtm]. Without one the page draws upright at one pixel a
     * point, whichever way its own y axis runs (#1339).
     */
    public fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix = displayToDeviceBase())

    /**
     * [renderTo] that stops early once [cancellation] reads true: the page returns with the
     * canvas closed and what it painted so far. A viewer passes it so a page the reader
     * scrolled past stops rendering. A format that renders its pages quickly ignores it.
     */
    public fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation): Unit =
        renderTo(canvas, deviceCtm)

    /**
     * True when the page draws text in a host font, because the text has no outlines of its
     * own, and false when it draws none. Null when the page does not know before it draws. A
     * rasterizer that draws host-font text on one thread only goes there at once for a page
     * that says true, instead of drawing the page twice (#131).
     */
    public val drawsHostFontText: Boolean? get() = null

    /**
     * False when the content of this page is not in memory, so that drawing the page or reading
     * its text would lay its chapter out on the calling thread first. A document that drops
     * laid-out chapters to stay within a memory budget answers false for a page of a dropped
     * chapter. Reading it lays nothing out. True by default.
     */
    public val isContentLoaded: Boolean get() = true

    /**
     * Brings the content of this page back into memory: lays its chapter out again when a
     * memory budget dropped it. It blocks while it does that, so call it off the main thread.
     * Does nothing by default.
     */
    public fun loadContent() {}

    /**
     * The animated images this page draws, each still on its first frame until a player moves it
     * (#939): an animated GIF, APNG or WebP of a book or a comic. Empty for a page without one,
     * and by default. A page answers once it has laid out or drawn, so read it after a render.
     */
    public val animations: List<io.github.yuroyami.kitepdf.core.render.KiteImageAnimation> get() = emptyList()

    /**
     * How this page moves with time, or null when it stands still, as by default (#1378): the page
     * of an animated SVG, or of a book that holds one. [renderTo] of this page draws the picture
     * without its animations, and [KiteMotion.at] gives the page as a time makes it. The answer may
     * be another one after [contentVersion] or the revision of the chapter moved.
     */
    public val motion: KiteMotion? get() = null

    /**
     * Structured text for extraction / search / selection, in display space
     * (see [KiteStructuredText] for the coordinate convention), or `null`
     * when the handler does not expose it. Both handlers implement this:
     * EPUB pages natively, PDF pages by adapting their structured text.
     */
    public fun textContent(): KiteStructuredText? = null

    /**
     * The text of this page as one string, or an empty string for a page without text, as a comic
     * page is. A page gives the [KiteStructuredText.plainText] of its [textContent] by default. A
     * PDF page gives its strings in the order of its content instead.
     */
    public fun extractText(): String = textContent()?.plainText ?: ""

    /**
     * This page's content in the order a reader that speaks would say it, each item with the
     * role its source gave it: the elements of an EPUB page or an SVG image, the structure of a
     * tagged PDF page or an XPS page, the picture of a comic page (#208, #1390). A page of a format
     * without any of it gives the blocks of its [textContent], and none when it has no text.
     */
    public fun readingOrder(): List<KiteReadingItem> = textContent()?.readingItems().orEmpty()

    /**
     * The links of this page, each with its area and where it leads (#433): an address, or a place
     * in the document. A link of a PDF page can also hold another action, such as a script, and
     * `PdfPage.annotations` has those too.
     */
    public val hyperlinks: List<KiteLink> get() = emptyList()

    /**
     * A number that moves when something changes what this page draws after it was laid out, such
     * as a remote picture that landed or a script that changed the chapter (#693). A viewer adds
     * it to the key of its cached drawing. 0 for a page whose drawing never changes.
     */
    public val contentVersion: Int get() = 0
}

/**
 * Format-neutral document metadata, for a viewer's title bar / info panel.
 * PDF fills it from `/Info` and XMP; EPUB from the OPF `dc:` elements.
 */
public data class KiteMetadata(
    val title: String? = null,
    val authors: List<String> = emptyList(),
    /** BCP-47 language tag when the document declares one. */
    val language: String? = null,
    /**
     * True when pages progress right-to-left (EPUB
     * `page-progression-direction="rtl"`, PDF `/ViewerPreferences /Direction
     * /R2L`). A paged viewer should put page N+1 visually LEFT of page N.
     */
    val rightToLeft: Boolean = false,
)

/**
 * One node of a format-neutral outline (PDF bookmarks / EPUB table of
 * contents), for a viewer's navigation panel.
 */
public class KiteOutlineItem(
    public val title: String,
    /**
     * Zero-based target page, or null when the destination is unresolvable OR
     * not laid out yet. Navigate by [target] instead when the document may
     * still be laying out.
     */
    public val pageIndex: Int?,
    public val children: List<KiteOutlineItem> = emptyList(),
    /**
     * Where this entry points, in a form that needs no layout to build and only
     * its own chapter to resolve. Null when the destination is unresolvable.
     */
    public val target: KiteBookmark? = null,
) {
    private var top: Lazy<Double?>? = null

    /** An entry that leads to a height on its page: [targetY] finds it, on the first use of the property. */
    public constructor(title: String, pageIndex: Int?, children: List<KiteOutlineItem>, target: KiteBookmark?, targetY: () -> Double?) :
        this(title, pageIndex, children, target) {
        top = lazy(targetY)
    }

    /**
     * The height on the target page, in display space, that the entry brings to the top of the view,
     * or null for the top of the page and where only [KiteDocument.topOf] of [target] says it.
     */
    public val targetY: Double? get() = top?.value
}

/**
 * A parsed document from any handler: the `fz_document` equivalent. Lets a
 * viewer treat a [io.github.yuroyami.kitepdf.PdfDocument] and an
 * [io.github.yuroyami.kitepdf.epub.EpubDocument] uniformly.
 *
 * A document is CHAPTERS of pages. A PDF is one chapter. A reflowable EPUB is
 * one chapter per spine item, and a chapter can be laid out without the ones
 * before it, so a reader opens at chapter 20 without paginating chapters 0 to
 * 19 first. Everything about chapters has a one-chapter default, so a handler
 * that does not need them implements nothing.
 *
 * Two ways to address a page:
 *
 *  - [KiteLocation] (chapter, page): always available for a ready chapter.
 *  - a global index into [pages]: only once every earlier chapter is ready.
 *
 * A viewer that wants to show a page before the whole document is laid out must
 * work in locations. [pageCount] and [pages] lay out everything.
 */
public interface KiteDocument : AutoCloseable {

    /**
     * Ends the document's background work and drops what it keeps, as the app that opened the
     * document does once it lets it go (#887). An EPUB cancels the remote fetches it started. Safe
     * to call twice. The default does nothing, for a document with no such work.
     */
    override fun close() {}

    /**
     * Number of pages in the whole document.
     *
     * Lays out every chapter. For a large reflowable EPUB that is the expensive
     * call: prefer [chapterCount] with [pageCountIn], or [knownPageCount].
     */
    public val pageCount: Int

    /**
     * The pages, in reading order.
     *
     * Lays out every chapter, like [pageCount]. Use [page] with a
     * [KiteLocation] to reach one page without paying for the rest.
     */
    public val pages: List<KitePage>

    /** Title/authors/language; defaults empty so third-party implementors don't break. */
    public val metadata: KiteMetadata get() = KiteMetadata()

    /**
     * The navigation tree (PDF bookmarks / EPUB table of contents) with
     * destinations resolved to page indices; empty when the document has none.
     */
    public val outline: List<KiteOutlineItem> get() = emptyList()

    /**
     * Why the rest of the document did not come, for one that opened while its file still arrived and whose
     * download then failed. The pages that did arrive stay. Null for any other document (#1437).
     */
    public val arrivalFailure: KiteFormatException? get() = null

    /**
     * Whether the end of the file is missing, as after a download that stopped early. The document then has
     * the part that is there: the whole pages of a comic, or the whole chapters of a book (#1438).
     */
    public val isCutOff: Boolean get() = false

    /* ── chapters ─────────────────────────────────────────────────────────── */

    /** How many chapters. One for a document that does not have them. */
    public val chapterCount: Int get() = 1

    /** True when [chapter] is laid out and its pages can be read. */
    public fun isChapterReady(chapter: Int): Boolean = true

    /**
     * Lays out [chapter] if it is not ready yet. The one expensive call.
     *
     * Blocks until the chapter is ready. Safe to call from any thread and from
     * several at once: callers for the same chapter wait for one layout rather
     * than repeating it. Out-of-range chapters are ignored.
     */
    public fun prepareChapter(chapter: Int) {}

    /**
     * [prepareChapter], with [checkpoint] called between two steps of the layout, so that a
     * caller on a thread that must keep drawing frames, as in a browser, can suspend there and
     * go on after a frame. A document that lays a chapter out in steps calls it; by default the
     * chapter is prepared at once. No lock is held across a checkpoint, so two callers for one
     * chapter may each lay it out, and the first to finish keeps its pages. A wrapper that
     * overrides [prepareChapter] should override this one too: `by` delegation sends it
     * straight to the wrapped document.
     */
    public suspend fun prepareChapter(chapter: Int, checkpoint: suspend () -> Unit): Unit = prepareChapter(chapter)

    /** Pages in [chapter]. Prepares it first. Zero for an empty chapter. */
    public fun pageCountIn(chapter: Int): Int = pageCount

    /**
     * The chapters on screen now. A document that drops laid-out chapters to stay within a
     * memory budget keeps these, so a tap, a long press or a draw on the screen does not wait
     * for a layout. A viewer calls it each time the chapters on screen change. Does nothing
     * by default.
     */
    public fun keepChapters(chapters: Set<Int>) {}

    /**
     * [keepChapters] for one of several viewers of this document: each [owner] keeps its own
     * chapters, and the document keeps them all, so two views of one book do not replace each
     * other's chapters, and a view that leaves lets go of its own only (#658). An empty set lets
     * go of the owner's chapters. A viewer passes its own state. By default it calls
     * [keepChapters] with [chapters].
     */
    public fun keepChapters(owner: Any, chapters: Set<Int>) {
        keepChapters(chapters)
    }

    /**
     * The page at [location]. Prepares its chapter first.
     *
     * The same location answers the same object for the life of the document,
     * and [pages] holds those same objects. Viewers key their caches on the
     * page object, so a handler that built a new one per call would defeat
     * every cache above it.
     */
    public fun page(location: KiteLocation): KitePage = pages[location.page]

    /** True once every chapter is laid out, so global page indices are final. */
    public val isComplete: Boolean get() = true

    /** Pages laid out so far. Equals [pageCount] once [isComplete]. */
    public val knownPageCount: Int get() = pageCount

    /**
     * The global index of [location], or null while an earlier chapter is not
     * ready yet and the index cannot be known.
     */
    public fun pageIndexOf(location: KiteLocation): Int? = location.page

    /**
     * The location of a global page index, or null when the index is out of
     * range or not reached yet.
     */
    public fun locationOf(pageIndex: Int): KiteLocation? =
        if (pageIndex in 0 until pageCount) KiteLocation(0, pageIndex) else null

    /** A re-flow-proof position for [location]. Prepares its chapter first. */
    public fun bookmarkOf(location: KiteLocation): KiteBookmark =
        KiteBookmark.Page(location.page)

    /**
     * Where [bookmark] sits in the current layout. Prepares that chapter, and
     * only that chapter. Clamps into range rather than failing.
     */
    public fun locate(bookmark: KiteBookmark): KiteLocation = when (bookmark) {
        is KiteBookmark.Page -> KiteLocation(0, bookmark.pageIndex)
        is KiteBookmark.Flow -> KiteLocation(0, 0)
    }

    /**
     * The display-space height where [bookmark]'s place starts on the page that [locate] gives,
     * or null when the place is the top of that page. A viewer scrolls there, so a link to an
     * element in a long scrolled chapter shows the element, not the start of the chapter (#505).
     */
    public fun topOf(bookmark: KiteBookmark): Double? = null

    /* ── reading and live content (#693) ──────────────────────────────────── */

    /**
     * How the document asks to be read: in pages, or as a scrolled strip. An EPUB book says it
     * in its `rendition:flow` and `rendition:layout` properties. [KiteReadingFlow.PAGED] by default.
     */
    public val readingFlow: KiteReadingFlow get() = KiteReadingFlow.PAGED

    /**
     * The side of a two-page spread that the page at [location] asks for, or null when the
     * document does not say. [landscape] is true when the viewport is wider than high, since a
     * chapter can ask for spreads in landscape only.
     */
    public fun spreadSideOf(location: KiteLocation, landscape: Boolean): KitePageSide? = null

    /**
     * False when [chapter] is outside the linear reading order, as an EPUB chapter with
     * `linear="no"` is. A viewer may skip such a chapter when the reader turns pages. True by default.
     */
    public fun isLinear(chapter: Int): Boolean = true

    /**
     * Where [href] leads inside the document, or null when it leads nowhere in it. [href] is a
     * path inside the document with an optional fragment, as [KiteLink.href] gives one.
     */
    public fun bookmarkOf(href: String): KiteBookmark? = null

    /**
     * True when the document's links name their places by href, as an EPUB book does, so that a
     * viewer resolves a link with [bookmarkOf]. False by default.
     */
    public val resolvesHrefs: Boolean get() = false

    /** The markup errors of [chapter]. Empty for a document without markup, and by default. */
    public fun markupErrors(chapter: Int): List<io.github.yuroyami.kitepdf.core.xml.KiteXmlError> = emptyList()

    /** True when [chapter] has scripts of its own, which a [KiteScriptHandler] runs. False by default. */
    public fun isScripted(chapter: Int): Boolean = false

    /**
     * Tells the document that the reader went to [fragment] of [chapter], so that the element
     * there matches the CSS `:target` selector. Does nothing by default.
     */
    public fun setFragment(chapter: Int, fragment: String) {}

    /**
     * Waits up to [wait] for the remote resources that size the layout of [chapter], such as
     * fonts and pictures with no declared size. Returns at once by default.
     */
    public suspend fun awaitLayoutResources(chapter: Int, wait: kotlin.time.Duration) {}

    /**
     * Counts the changes that the document's own scripts made to its chapters, and the pages that a
     * document got while its file still arrived (#1437). A change can add
     * or take pages, so a viewer takes the page counts again when it moves. 0 by default.
     */
    public val chapterRevision: Int get() = 0

    /**
     * Where the page is now that [location] named when [chapterRevision] was [since]. A document whose file
     * still arrives gets pages before the ones it has. By default a page stays where it is.
     */
    public fun movedTo(location: KiteLocation, since: Int): KiteLocation = location

    /**
     * Counts the remote resources that landed since the document opened. A viewer draws a page
     * again when its [KitePage.contentVersion] moved. 0 by default.
     */
    public val resourceRevision: Int get() = 0

    /**
     * Calls [listener] after [chapterRevision] or [resourceRevision] moves, on the thread that
     * moved it, and returns a function that removes the listener. Never calls it by default.
     */
    public fun onRevision(listener: () -> Unit): () -> Unit = {}

    /* ── text ranges (#944) ──────────────────────────────────────────────── */

    /**
     * The text of the page at [location] from the flattened char [start] to [endInclusive] of
     * its [KitePage.textContent], as a range that survives a reflow: what a selection gives.
     * Null for a fixed-layout document, whose pages keep their coordinates, and for a range of
     * chars that has no text of the book, such as a hyphen the layout added.
     */
    public fun textRangeOf(location: KiteLocation, start: Int, endInclusive: Int): KiteTextRange? = null

    /**
     * The text from [start] until [end], each a [KiteBookmark.Flow] offset, as a range with its
     * quote and context, or null for a fixed-layout document or an empty range. The range may
     * cross pages and chapters.
     */
    public fun textRangeOf(start: KiteBookmark.Flow, end: KiteBookmark.Flow): KiteTextRange? = null

    /**
     * Where [range] is in the current layout, with the quads of each page it touches. When the
     * text at its offsets is no longer its [KiteTextRange.text], as after a script changed the
     * chapter or in a new edition, the text is looked for by its quote and context; null when
     * it is not found, so a highlight never lands on other words. Null on a fixed-layout
     * document. This lays out the chapters the range touches.
     */
    public fun locate(range: KiteTextRange): KiteTextRangeHits? = null
}

/** How a document asks to be read (#693). */
public enum class KiteReadingFlow {
    /** One page at a time. */
    PAGED,

    /** One page at a time, each chapter one tall page that fits the width and scrolls down. */
    SCROLLED_DOC,

    /** One scrolled strip of all pages. */
    SCROLLED_CONTINUOUS,

    /** One strip of pages that fill the width with no gap between them, as an EPUB roll. */
    ROLL,
}

/** The side of a two-page spread that a page asks for (#693). */
public enum class KitePageSide {
    LEFT,
    RIGHT,

    /** The page shows alone, with no page next to it. */
    ALONE,
}
