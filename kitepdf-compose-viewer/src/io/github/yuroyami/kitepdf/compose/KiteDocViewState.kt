package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.animateScrollBy
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerLayoutInfo
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextRange
import io.github.yuroyami.kitepdf.PdfChoiceSelection
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFieldText
import io.github.yuroyami.kitepdf.PdfFormField
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteScriptControl
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteSearchHit
import io.github.yuroyami.kitepdf.core.KiteTextRange
import io.github.yuroyami.kitepdf.core.KiteTextRangeHits
import io.github.yuroyami.kitepdf.core.KiteLineEnd
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.render.KiteBitmapCache
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.withLock
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Remembers a [KiteDocViewState] for [document]. Hoist it to drive a
 * [KiteDocView] from anywhere: navigation buttons in your top bar, a zoom
 * slider, a HUD overlay. The state object is the single point of control.
 *
 * Takes any [KiteDocument]: a [io.github.yuroyami.kitepdf.PdfDocument], an
 * `EpubDocument`, a comic, an SVG image or an XPS document. One viewer path
 * serves every format.
 *
 * The state is saved with [KiteDocViewState.saver], so the reading position
 * survives a configuration change and the end of the process. The state is
 * the only thing that saves the position: the viewer's scroll containers save
 * nothing of their own. Show it in one [KiteDocView] at a time; see [KiteDocViewState].
 */
@Composable
public fun rememberKiteDocViewState(document: KiteDocument, initialPage: Int = 0): KiteDocViewState =
    rememberSaveable(document, saver = KiteDocViewState.saver(document)) { KiteDocViewState(document, initialPage) }

/**
 * Remembers a [KiteDocViewState] opened at [bookmark], a position saved from an
 * earlier reading session.
 *
 * This is the fast way into a big reflowable book: only the bookmark's chapter
 * is laid out before the page appears, and the rest follows in the background.
 * Take the bookmark back with [KiteDocViewState.currentBookmark].
 *
 * ```kotlin
 * val state = rememberKiteDocViewState(book, savedBookmark)
 * KiteDocView(state, Modifier.fillMaxSize())
 * ```
 */
@Composable
public fun rememberKiteDocViewState(document: KiteDocument, bookmark: KiteBookmark): KiteDocViewState =
    rememberSaveable(document, saver = KiteDocViewState.saver(document)) { KiteDocViewState(document, bookmark) }

/** Remembers a state reopened at a page and continuous scroll offset. */
@Composable
public fun rememberKiteDocViewState(document: KiteDocument, position: KiteScrollPosition): KiteDocViewState =
    rememberSaveable(document, saver = KiteDocViewState.saver(document)) { KiteDocViewState(document, position) }

/**
 * Observable state + control surface of a [KiteDocView].
 *
 * Everything a navigation/zoom widget needs lives here, so widgets are just
 * composables that take a [KiteDocViewState]. Place them inside the viewport
 * (via [KiteDocView]'s `overlay` slot), next to it, or anywhere else in your tree.
 *
 * Reads ([currentPage], [zoom], [panOffset]…) are snapshot-state backed and
 * recompose their readers automatically. Navigation suspends until finished;
 * calls made before the state is attached to a composed [KiteDocView] are
 * remembered and applied on attach.
 *
 * The suspend calls, such as [scrollTo] and [animateZoomTo], may come from any thread. They run
 * on the thread of the [KiteDocView] that shows the state, so do not block that thread to wait
 * for one. The calls that do not suspend, such as [setZoom] and [clearSelection], belong on the
 * main thread.
 *
 * A state is shown by one [KiteDocView] at a time: the view writes its scroll container, zoom
 * range, viewport size and page geometry into the state, and a second view would overwrite them.
 * Widgets such as [KiteThumbnailStrip] and [KiteNavigationControls] may share it with the view.
 * To show one document in two views, give each view a state of its own (#656).
 */
@Stable
public class KiteDocViewState(
    public val document: KiteDocument,
    initialPage: Int = 0,
) {
    init {
        // First, before a property below reads Compose's text.
        ensureComposeBackend()
    }

    /** Opens at a saved reading position instead of a page number. */
    public constructor(document: KiteDocument, bookmark: KiteBookmark) : this(document, 0) {
        openAt = bookmark
        // A Flow bookmark names its chapter outright, and the chapter's slot
        // is knowable from the current strip (a gap or its first page), so
        // the first composed frame already shows the target chapter instead
        // of the start of the book (issue #5).
        pendingPage = when (bookmark) {
            is KiteBookmark.Flow -> {
                val chapter = bookmark.chapter.coerceIn(0, (document.chapterCount - 1).coerceAtLeast(0))
                slotFor(KiteLocation(chapter, 0)).coerceAtLeast(0)
            }
            is KiteBookmark.Page -> bookmark.pageIndex.coerceAtLeast(0)
        }
    }

    /** Opens at [position], including the continuous layout's pixel offset. */
    public constructor(document: KiteDocument, position: KiteScrollPosition) : this(document, 0) {
        openScrollAt = position
        pendingPage = slotFor(position.location).coerceAtLeast(0)
        pendingScrollOffset = position.offsetPx
    }

    private var openScrollAt: KiteScrollPosition? = null
    internal var pendingScrollOffset: Int = 0

    /** Where the viewer should start. Resolved on first composition. */
    internal var openAt: KiteBookmark? = null

    /* ── chapters and the item strip ──────────────────────────────────────── */

    /**
     * What [KiteDocument.chapterRevision] was when [strip] was built. The document can change before the strip
     * takes the change, and then the places in the strip are the ones that the document had (#1437).
     */
    private var stripRevision: Int = 0

    /**
     * The strip as of the latest publication. One snapshot value, built again only by
     * [onChapterReady], so a read from any thread sees a whole strip (#429). Every publication
     * tells the readers, even one that left the strip as it was.
     */
    private var strip: List<DocItem> by mutableStateOf(itemsNow(), neverEqualPolicy())

    private fun itemsNow(): List<DocItem> {
        while (true) {
            val revision = document.chapterRevision
            val items = buildItems(document)
            if (document.chapterRevision == revision) return items.also { stripRevision = revision }
        }
    }

    /** Where the page at [location] of the strip as it stands is in the document now. */
    private fun inDocument(location: KiteLocation, since: Int = stripRevision): KiteLocation = document.movedTo(location, since)

    /** Call after a chapter lands, on the composition's thread. */
    internal fun onChapterReady() {
        strip = itemsNow()
    }

    /**
     * What the viewer scrolls through: one entry per laid-out page, plus one
     * page-shaped placeholder for each chapter still being laid out.
     *
     * Built per publication: a chapter laid out but not yet published stays
     * invisible until [onChapterReady], so the pager's count, key and content
     * callbacks always agree on one strip version.
     */
    internal val items: List<DocItem> get() = strip

    /**
     * Takes [list] as the strip that shows this state. A list that starts on a page of its own, and
     * does not come back to where the last one stood, shows that page from the edge of the view at
     * any zoom, so a document whose smallest zoom is above 1 opens at its first line (#1325).
     */
    internal fun attachStrip(list: LazyListScrollAdapter, seed: Pair<Int, Int>, cameBack: Boolean) {
        val reader = currentPage
        adapter = list
        if (cameBack) {
            list.hold(reader)
            return
        }
        val place = StripPlace(seed.first, within = seed.second.toFloat())
        if (zoom != 1f && viewportSize != IntSize.Zero) {
            // The list scrolls there itself, and leaves the pan alone where it can.
            requestInStrip(list, place)
            return
        }
        if (place.staysCurrent) list.hold(reader)
        aligning = place
        alignTries = ALIGN_TRIES
    }

    /** True when the last thing that showed this state was a strip, whose list position is parked. */
    internal val stripParked: Boolean get() = adapter == null && pendingLeadingPage != null

    /** How many slots the strip has. This is what the lists and pagers count. */
    internal val itemCount: Int get() = items.size

    /** Reads the pages of a PDF that a network brings, off this thread (#1058). */
    internal val pageReads: PageReads = PageReads(document)

    /** What reads the pages of a comic that share compressed data, or null when each page reads by itself (#1433). */
    internal val solidReads: SolidReads? = SolidReads.of(document)

    /** Moves when a page's size lands, for the slots that wait for one. */
    private var sizesRead by mutableIntStateOf(0)

    /**
     * The page in slot [index], or null when that slot is a placeholder: its chapter is not laid out, its
     * page is still to be read, or its size is not read yet, which [readPageSize] does.
     */
    internal fun pageAt(index: Int): KitePage? = publishedPage(index)?.takeIf { page ->
        page.isSizeKnown || run {
            // Read before the second look, so a size that lands between the two is not missed.
            sizesRead
            page.isSizeKnown
        }
    }

    private fun publishedPage(index: Int): KitePage? =
        (items.getOrNull(index) as? DocItem.Page)?.let { pageReads.page(inDocument(it.location)) }

    /** [pageAt], after the read that the page may need. Null for a placeholder and after a failed read. */
    internal suspend fun awaitPageAt(index: Int): KitePage? {
        pageAt(index)?.let { return it }
        val read = pageReads.read(locationOf(index) ?: return null)
        backOnComposeThread()
        return if (read) pageAt(index) else null
    }

    /** Reads the size of the page in slot [index] off this thread, so that [pageAt] gives it (#1062). */
    internal suspend fun readPageSize(index: Int) {
        val page = publishedPage(index)?.takeIf { !it.isSizeKnown } ?: return
        solidReads?.takeIf { it.covers(index) }?.let { solid ->
            solid.awaitSize(page)
            sizesRead++
            return
        }
        while (true) {
            withContext(kitepdfRasterDispatcher()) { runCatching { page.displayWidth } }
            backOnComposeThread()
            if (page.isSizeKnown) break
            // The source failed the read, and a slot that is still on the screen asks again (#1053).
            delay(PageReads.RETRY)
        }
        sizesRead++
    }

    /** The chapter whose placeholder is in slot [index], or null for a page. */
    internal fun chapterAt(index: Int): Int? =
        (items.getOrNull(index) as? DocItem.ChapterGap)?.chapter

    /**
     * Width-over-height for a placeholder slot: the first laid-out page's shape,
     * so a gap is the same size as the pages around it. A4-ish when nothing is
     * laid out yet.
     */
    internal fun placeholderAspect(): Float {
        // A comic on a source knows the size of the pages it showed alone, so the search has an end.
        for (i in 0 until minOf(items.size, PLACEHOLDER_SEARCH)) {
            val page = locationOf(i)?.let(pageReads::pageAtHand)?.takeIf { it.isSizeKnown } ?: continue
            return kitePageAspect(page)
        }
        return pageAt(currentPage)?.let(::kitePageAspect) ?: (1f / 1.4142f)
    }

    /**
     * The real page in [slot], or null for a placeholder or an out-of-range slot.
     * Reads only the published strip: it never lays out a chapter (#340).
     */
    public fun locationOf(slot: Int): KiteLocation? = (items.getOrNull(slot) as? DocItem.Page)?.location

    /**
     * The exact published slot of [location], or null while that page is unavailable.
     * Unlike navigation, this never substitutes a placeholder or lays out a chapter.
     */
    public fun slotOf(location: KiteLocation): Int? = slotsByLocation[location]

    private val slotsByLocation: Map<KiteLocation, Int> by androidx.compose.runtime.derivedStateOf {
        buildMap {
            items.forEachIndexed { slot, item -> if (item is DocItem.Page) put(item.location, slot) }
        }
    }

    /** The slot showing [location], or -1 when its chapter is not published. */
    internal fun indexOf(location: KiteLocation): Int = slotOf(location) ?: -1

    /** Only the prefix before the first gap has known global page indices. */
    private val knownGlobalPrefix: Int by androidx.compose.runtime.derivedStateOf {
        items.indexOfFirst { it is DocItem.ChapterGap }.let { if (it < 0) items.size else it }
    }

    private fun slotOf(hit: KiteSearchHit): Int? {
        val location = hit.location
        return if (location != null) slotOf(location)
        else hit.pageIndex.takeIf { it >= 0 && it < knownGlobalPrefix }
    }

    /**
     * Where [location] is now: its own slot, or the placeholder its chapter is
     * still holding. -1 only when the chapter is gone. Use this to follow a
     * reader across a change in the strip, since the slot they are on may be a
     * placeholder that has not become pages yet.
     */
    internal fun slotFor(location: KiteLocation): Int {
        val exact = indexOf(location)
        if (exact >= 0) return exact
        return items.indexOfFirst { it is DocItem.ChapterGap && it.chapter == location.chapter }
    }

    /**
     * The first slot at or after [location]: its own page, its chapter's placeholder, or the
     * next slot in reading order when the location has none, as for an empty chapter. The last
     * slot when nothing follows it (#347).
     */
    internal fun slotAtOrAfter(location: KiteLocation): Int {
        val strip = items
        val exact = slotFor(location)
        if (exact >= 0) return exact
        val next = strip.indexOfFirst { it.anchor >= location }
        return if (next >= 0) next else (strip.size - 1).coerceAtLeast(0)
    }

    /**
     * The reading position of slot [index]: a page's own location, or the first
     * page of the chapter whose placeholder sits there. Null past the strip.
     */
    internal fun anchorAt(index: Int): KiteLocation? = items.getOrNull(index)?.anchor

    /** The chapters of the page slots that the viewer has composed, which are the ones on screen. */
    internal fun chaptersOnScreen(): Set<Int> =
        pageGeometry.keys.mapNotNullTo(HashSet()) { slot -> (items.getOrNull(slot) as? DocItem.Page)?.location?.chapter }

    /**
     * Where the reader in slot [index] is, in terms that survive a change of the strip. A
     * placeholder remembers the side the reader came from, so a chapter the reader paged back
     * onto opens at its last page when it lands (#348).
     */
    internal fun readerAnchorAt(index: Int): ReaderAnchor? = when (val item = items.getOrNull(index)) {
        is DocItem.Page -> ReaderAnchor(item.location)
        is DocItem.ChapterGap -> ReaderAnchor(
            KiteLocation(item.chapter, 0),
            onPlaceholder = true,
            fromEnd = lastReadPage?.let { it.chapter > item.chapter } == true,
        )
        null -> null
    }

    /** The slot [anchor] names in the strip as it stands now. */
    internal fun slotOf(anchor: ReaderAnchor): Int {
        val chapter = anchor.location.chapter
        if (!anchor.onPlaceholder || !document.isChapterReady(chapter)) return slotAtOrAfter(anchor.location)
        val pages = document.pageCountIn(chapter)
        if (pages == 0) {
            // The chapter came out empty: the reader goes on in the direction they were moving.
            if (!anchor.fromEnd) return slotAtOrAfter(anchor.location)
            val before = items.indexOfLast { it.anchor.chapter < chapter }
            return if (before >= 0) before else slotAtOrAfter(anchor.location)
        }
        return slotFor(KiteLocation(chapter, if (anchor.fromEnd) pages - 1 else 0))
    }

    /**
     * The last page, not placeholder, that the reader was on. It tells which side a
     * placeholder was reached from.
     */
    internal var lastReadPage: KiteLocation? = null
        private set

    /** The item the reader is on now: a page, a placeholder, or null in an empty strip. */
    internal fun readerItem(): DocItem? = items.getOrNull(currentPage)

    /** Records the item the reader is on. The viewer calls it whenever that item changes. */
    internal fun noteReaderItem(item: DocItem?) {
        if (item is DocItem.Page) lastReadPage = item.location
    }

    /**
     * Where the reader is. Always exact, even mid-layout, unlike a global page
     * number which cannot exist until the pages before it are counted.
     */
    public val currentLocation: KiteLocation
        get() = anchorAt(currentPage) ?: KiteLocation.START

    /**
     * The leading visible page and how many pixels have scrolled past its
     * leading edge. Unlike [currentLocation], this anchors the viewport edge,
     * not its centre, so a continuous viewport can be restored without a jump.
     * In a zoomed strip the edge is that of the zoomed view, as [scrollTo] puts it back.
     * Reads observe scroll state. Paged and single-page layouts report zero.
     * See [KiteScrollPosition] for the layout and zoom boundaries.
     */
    public val currentScrollPosition: KiteScrollPosition
        get() {
            if (adapter == null) return openScrollAt ?: parkedView ?: listScrollPosition
            val list = adapter as? LazyListScrollAdapter ?: return listScrollPosition
            // The list does not know the zoom, which hides its first lines above the view (#1325).
            if (zoom == 1f && panOnStrip == 0f) return listScrollPosition
            val (slot, offsetPx) = list.slotAt(stripPointAt(list.paddingBefore.toFloat())) ?: return listScrollPosition
            return KiteScrollPosition(anchorAt(slot) ?: KiteLocation.START, offsetPx)
        }

    /** [currentScrollPosition] as the list itself counts it, without the zoom, or the parked one with no viewer. */
    private val listScrollPosition: KiteScrollPosition
        get() {
            val scroll = adapter ?: return openScrollAt ?: KiteScrollPosition(
                anchorAt(inStrip(pendingLeadingPage ?: pendingPage)) ?: KiteLocation.START, pendingScrollOffset,
            )
            return KiteScrollPosition(
                anchorAt(scroll.leadingPage) ?: KiteLocation.START, scroll.scrollOffsetPx,
            )
        }

    /**
     * True while the view scrolls or turns a page, by a gesture or by an animation, and false
     * with no viewer. Reads observe scroll state, so a `snapshotFlow` can wait for the view to
     * settle before it counts [currentLocation] as a place the reader went to, and something
     * that turns pages for the reader can hold off while the reader moves the view.
     */
    public val isScrollInProgress: Boolean
        get() = adapter?.isScrollInProgress == true

    /**
     * A position to save now and reopen with later. Survives a font size, page
     * size or margin change: hand it to [rememberKiteDocViewState].
     *
     * It lays nothing out: on a chapter that is not laid out yet, the reader is at
     * its start, which is the bookmark (#379).
     */
    public fun currentBookmark(): KiteBookmark {
        val here = currentLocation
        if (!document.isChapterReady(here.chapter)) return KiteBookmark.Flow(here.chapter, 0)
        return document.bookmarkOf(here)
    }

    /** True once every chapter is laid out and [pageCount] is final. */
    public val isComplete: Boolean
        get() {
            strip
            return document.isComplete
        }

    /**
     * Pages laid out so far. While a book is still paginating this grows; show
     * it as an approximate total until [isComplete].
     */
    public val knownPageCount: Int
        get() {
            strip
            return document.knownPageCount
        }

    /**
     * Pages in the whole document.
     *
     * Lays out every chapter of a reflowable book, which is the wait the
     * chapter API exists to avoid. Prefer [knownPageCount] with [isComplete].
     */
    public val pageCount: Int get() = document.pageCount

    /** Current zoom factor. 1 = fit. Bounded by [KiteZoomSpec.minZoom]/[maxZoom]. */
    public var zoom: Float by mutableFloatStateOf(1f)
        private set

    /** The viewer's reader theme, which the thumbnail strip draws with (#419). */
    internal var viewerTheme: io.github.yuroyami.kitepdf.core.render.ReaderTheme? by mutableStateOf(null)

    /** The viewer's canvas decorator, which the thumbnail strip draws with (#419). */
    internal var viewerDecorator: KiteCanvasDecorator? by mutableStateOf(null)

    /** How the raster of each page on screen stands, by slot (#430). */
    private val renderStates = mutableStateMapOf<Int, KitePageRenderState>()

    /** How many times the host asked each slot to render again. */
    private val retries = mutableStateMapOf<Int, Int>()

    /**
     * How the raster of the page in slot [pageIndex] stands: loading, ready or failed, or null
     * while that page is not on screen. A host can show a failed page with a retry button in its
     * `pagePlaceholder`. A page that failed keeps the last bitmap it had, and [retryPage] renders
     * it again. Rasterized mode only: a Vectorized page draws on every frame.
     */
    public fun pageRenderState(pageIndex: Int): KitePageRenderState? = renderStates[pageIndex]

    /** Renders the page in slot [pageIndex] again, for example after its raster failed. */
    public fun retryPage(pageIndex: Int) {
        retries[pageIndex] = (retries[pageIndex] ?: 0) + 1
    }

    internal fun retriesOf(pageIndex: Int): Int = retries[pageIndex] ?: 0

    internal fun noteRender(pageIndex: Int, render: KitePageRenderState?) {
        if (render == null) renderStates.remove(pageIndex) else if (renderStates[pageIndex] != render) renderStates[pageIndex] = render
    }

    /** Pan translation in viewport px, applied after [zoom] around the viewport centre. */
    public var panOffset: Offset by mutableStateOf(Offset.Zero)
        internal set

    /**
     * True once zoomed in beyond the minimum (with a small epsilon). A double tap from here goes
     * back to the minimum. Whether a drag pans or turns the page depends on whether the zoomed
     * page overflows the viewport, not on this flag, so a range that does not start at 1 still
     * routes the gestures by what shows (#398).
     */
    public val isZoomed: Boolean get() = zoom > zoomRange.start + EPSILON

    /**
     * True while the zoomed content overflows the viewport on an axis the reader can pan: a
     * one-finger drag then pans the page, and a pager does not swipe (#398).
     */
    internal val overflows: Boolean
        get() {
            if (viewportSize == IntSize.Zero) return false
            val (_, slack) = panRoom(zoom)
            return (panAxes.x && slack.x > EPSILON) || (panAxes.y && slack.y > EPSILON) || (stripHoldsPage && stripPageRoom().let { it.start < it.endInclusive })
        }

    /**
     * True while the host turned the scrolling of a continuous strip off (`userScrollEnabled`).
     * The list then takes no drag and no wheel, and the gestures move it inside the page on
     * screen, as they move an overflowing page of a pager (#1316).
     */
    internal var stripHoldsPage: Boolean = false

    /** True when a strip's slots advance to the left, so its list counts from the right edge. */
    internal var stripAdvancesLeft: Boolean = false

    /**
     * How far, in viewport px along the scroll axis, the strip may move and still show no page but
     * the one at the centre of it where that page can fill the view: back toward the start of the
     * page at most, and on toward its end. That page stays at the centre on the way, so it goes on
     * being the one. [currentPage] counts whole pages of the list, and can name a neighbour that the
     * zoom moved out of view.
     */
    private fun stripPageRoom(): ClosedFloatingPointRange<Float> {
        val list = adapter as? LazyListScrollAdapter ?: return 0f..0f
        val vertical = panAxes == PanAxes.XOnly
        val length = (if (vertical) viewportSize.height else viewportSize.width).toFloat()
        val pan = if (vertical) panOffset.y else panOffset.x
        val shift = pan / zoom.coerceAtLeast(EPSILON)
        val place = list.placeNearest(length / 2f + if (stripAdvancesLeft) shift else -shift) ?: return 0f..0f
        val (from, to) = if (stripAdvancesLeft) length - place.endInclusive to length - place.start else place.start to place.endInclusive
        val centre = length / 2f
        val shownFrom = centre + (from - centre) * zoom + pan
        val shownTo = centre + (to - centre) * zoom + pan
        // Less than a pixel is rounding of the list, not a page that goes on.
        return minOf(0f, length - shownTo + 0.5f)..maxOf(0f, -shownFrom - 0.5f)
    }

    /**
     * Moves the view by [delta] viewport px as a finger, a fling or the wheel asks, and returns what
     * it moved: [panBy], and in a strip that [stripHoldsPage], the strip itself within the page on
     * screen (#1316).
     */
    internal fun moveView(delta: Offset): Offset {
        val panned = panBy(delta)
        if (!stripHoldsPage) return panned
        val list = adapter as? LazyListScrollAdapter ?: return panned
        val vertical = panAxes == PanAxes.XOnly
        val asked = if (vertical) delta.y else delta.x
        if (!asked.isFinite() || asked == 0f || zoom <= 0f) return panned
        val room = stripPageRoom()
        val moved = moveStrip(list, asked.coerceIn(room.start, room.endInclusive))
        return panned + if (vertical) Offset(0f, moved) else Offset(moved, 0f)
    }

    /** Moves what the strip shows by [wanted] viewport px along its axis, as far as the strip goes, and returns what it moved. */
    private fun moveStrip(list: LazyListScrollAdapter, wanted: Float): Float {
        // The pan that shows an end of the strip goes back first, and takes what the list cannot, as StripEndsPan has it.
        val pan = if (panAxes == PanAxes.XOnly) panOffset.y else panOffset.x
        var moved = if (pan != 0f && (wanted > 0f) != (pan > 0f)) panAlongScrollAxis(if (abs(wanted) > abs(pan)) -pan else wanted) else 0f
        val sign = if (stripAdvancesLeft) 1f else -1f
        val rest = wanted - moved
        if (rest != 0f) moved += list.scrollNow(sign * rest / zoom) * sign * zoom
        if (abs(wanted - moved) > EPSILON) moved += panAlongScrollAxis(wanted - moved)
        return moved
    }

    /**
     * Search hits to paint as translucent quads over their pages (colour:
     * [KiteDocViewColors.searchHighlight]). Feed it from `PdfDocument.search`,
     * `EpubDocument.search` or `KiteStructuredText.search` (quads are display-space, as both produce);
     * clear it by assigning an empty list.
     *
     * Every hit here paints in the same colour. For marks that each carry their
     * own colour, or that want a marker in the page margin, use [highlights]
     * instead. Both channels paint, [searchHighlights] first.
     *
     * A hit's location wins over its legacy integer. Without a location, the integer is a
     * global page index and paints only once all preceding chapter sizes are published.
     */
    public var searchHighlights: List<KiteSearchHit> by mutableStateOf(emptyList())

    /** Hits resolved to published slots once per list or strip change (#340, #372). */
    internal val searchHitsByPage: Map<Int, List<KiteSearchHit>> by androidx.compose.runtime.derivedStateOf {
        val groups = LinkedHashMap<Int, MutableList<KiteSearchHit>>()
        for (hit in searchHighlights) slotOf(hit)?.let { groups.getOrPut(it) { ArrayList() }.add(hit) }
        groups
    }

    /**
     * App-owned highlights, each with its own fill colour and its own optional
     * margin marker. Painted over the page after [searchHighlights], in list
     * order, so later entries win where they overlap. Clear by assigning an
     * empty list.
     *
     * ```kotlin
     * state.highlights = notes.map { note ->
     *     KiteHighlight(
     *         hit = KiteSearchHit(note.location, note.quads, note.text),
     *         color = note.category.tint,
     *         edgeMarker = true,
     *     )
     * }
     * ```
     *
     * Save the selection's location with the quads. They survive chapter publication and
     * reopening with the same content and layout, but must be recomputed after a reflow.
     * Unlocated hits follow the global-index fallback of [searchHighlights].
     * See [KiteHighlight] for the per-entry knobs.
     */
    public var highlights: List<KiteHighlight> by mutableStateOf(emptyList())

    /** Marks resolved to published slots, in host order, shared by painting and taps. */
    internal val highlightsByPage: Map<Int, List<KiteHighlight>> by androidx.compose.runtime.derivedStateOf {
        val groups = LinkedHashMap<Int, MutableList<KiteHighlight>>()
        for (highlight in highlights) {
            val range = highlight.range
            if (range == null) {
                slotOf(highlight.hit)?.let { groups.getOrPut(it) { ArrayList() }.add(highlight) }
                continue
            }
            // A range paints on every page its words reach, once their chapters are laid out (#944).
            for (hit in rangeHits(range)?.hits.orEmpty()) {
                slotOf(hit)?.let { groups.getOrPut(it) { ArrayList() }.add(highlight.copy(hit = hit)) }
            }
        }
        groups
    }

    /** Where a range was at the chapter [revision], with the content versions of its chapters then in [versions]. */
    private class FoundRange(val revision: Int, val versions: List<Int>, val hits: KiteTextRangeHits?)

    /** Where each range of [highlights] is in this document's layout, found once a range and state of its chapters (#944). */
    private val foundRanges = HashMap<KiteTextRange, FoundRange>()

    /**
     * [range] in this layout, or null while a chapter it touches is not laid out yet, and for a
     * range whose text is not in the book. A range found once stays found until a script of the
     * book changes a chapter it touches, which moves its words, or adds or takes them (#1309).
     */
    private fun rangeHits(range: KiteTextRange): KiteTextRangeHits? {
        val revision = chapterRevision
        val found = foundRanges[range]
        if (found != null && found.revision == revision) return found.hits
        val chapters = range.start.chapter..range.end.chapter
        // Reading the strip makes the marks wait for a chapter landing in it.
        if (items.isEmpty() || chapters.any { it !in 0 until document.chapterCount || !document.isChapterReady(it) }) return null
        val versions = chapters.map { if (document.pageCountIn(it) == 0) 0 else document.page(KiteLocation(it, 0)).contentVersion }
        val hits = if (found != null && found.versions == versions) found.hits else document.locate(range)
        foundRanges[range] = FoundRange(revision, versions, hits)
        return hits
    }

    /**
     * [selection] as a range of the book's text that survives a reflow, which a [KiteHighlight]
     * built from it keeps on its words (#944). Null on a fixed-layout document, whose quads do not
     * move, and for a selection of no text of the book.
     */
    public fun textRangeOf(selection: KiteTextSelection): KiteTextRange? {
        fun rangeOf(part: KiteTextSelectionPart): KiteTextRange? =
            (part.location ?: locationOf(part.pageIndex))?.let { document.textRangeOf(it, part.start, part.end) }
        // The range goes from the first character of the parts to the last (#1312). Offsets count in the order of
        // the document, so in a table row that a page edge splits, the next page can hold the first one.
        val ranges = selection.parts.mapNotNull(::rangeOf)
        if (ranges.size < 2) return ranges.firstOrNull()
        val order = compareBy<KiteBookmark.Flow>({ it.chapter }, { it.charOffset })
        return document.textRangeOf(ranges.map { it.start }.minWith(order), ranges.map { it.end }.maxWith(order))
    }

    /**
     * The slot the viewport rests on: the snapped page in paged mode. In continuous mode it is the
     * page across the viewport's centre, or, where that page shows in full with others around it,
     * the first page that shows by half. A page that a navigation went to stays the current one
     * until the strip moves.
     *
     * This counts what is on screen. For a PDF, and for a book that has finished
     * laying out, it is the page index. While a reflowable book is still
     * paginating, chapters that are not laid out yet occupy one slot each, so it
     * reads a little low until they land, and then it is exact. Use
     * [currentLocation] when you need the position itself rather than a number.
     */
    public val currentPage: Int
        get() = adapter?.currentPage ?: inStrip(pendingPage)

    /** Explicitly named alias of [currentPage]; includes chapter placeholders. */
    public val currentSlot: Int get() = currentPage

    /**
     * The slots whose page is at least partly in the viewport, in order, counted as [currentPage]
     * counts: the two or three pages a [KiteDocLayout.Continuous] strip shows at once, the pages
     * of a spread, and both pages while a pager turns (#901). It is snapshot state, so a host
     * that records which pages a reader saw watches it with `snapshotFlow`; to count only the
     * pages a reader stopped on, and not every page a fling passes, take it while
     * [isScrollInProgress] is false:
     *
     * ```kotlin
     * snapshotFlow { if (state.isScrollInProgress) null else state.visiblePages }
     *     .filterNotNull().collect { pages -> seen += pages }
     * ```
     */
    public val visiblePages: List<Int> get() = shownPages.value

    /** [visiblePages]. It reads the pan and the scroll, and tells its readers only when the list changes. */
    private val shownPages = androidx.compose.runtime.derivedStateOf {
        val laidOut = adapter?.visibleSlots() ?: return@derivedStateOf listOf(currentPage)
        // The layouts work without the zoom, which moves some of what they lay out off the screen (#1323).
        if (zoom == 1f && panOffset == Offset.Zero) laidOut else laidOut.filter(::inZoomedView).ifEmpty { laidOut }
    }

    /** [slot] clamped into the strip, so a start page past the end opens at the last page (#262). */
    private fun inStrip(slot: Int): Int = slot.coerceIn(0, (itemCount - 1).coerceAtLeast(0))

    /* ── internal wiring (set by KiteDocView during composition) ─────────────── */

    /** The document's script handler, when the host gave the viewer one. */
    internal var scripts: io.github.yuroyami.kitepdf.PdfScriptHandler? by mutableStateOf(null)

    /**
     * Gives the viewer [next] as its script handler. A text field with the caret ends its edit on
     * the handler it began under, which takes the keys typed so far and the blur, and then takes
     * the caret again under [next], which gets the focus. So the keys, the form the page draws and
     * the commit go to one handler (#739). An open choice list is dropped without its draft, as
     * before.
     */
    internal fun replaceScripts(next: io.github.yuroyami.kitepdf.PdfScriptHandler?) {
        val previous = scripts
        if (previous === next) return
        val name = focusedField
        val typing = previous != null && name != null && choiceSession == null
        if (!typing) {
            scripts = next
            return
        }
        val widget = focusedWidget
        val box = focusedWidgetBox
        blurTextField()
        scripts = next
        if (next != null) focusField(name!!, widget, box)
    }

    /** The book's script handler, when the host gave the viewer one (#41). */
    internal var epubScripts: io.github.yuroyami.kitepdf.core.KiteScriptHandler? = null

    /** The control of a book that the reader changes now, and the handler it belongs to (#1280). Written only on the composition's thread. */
    internal var bookControl: BookControl? by mutableStateOf(null)

    /** Waits until the scripts have every key the reader typed into [bookControl]. */
    internal var bookInputSettled: (suspend () -> Unit)? = null

    internal class BookControl(val handler: io.github.yuroyami.kitepdf.core.KiteScriptHandler, val control: KiteScriptControl, val serial: Int) {
        /** What the reader typed while a script moved the focus here, which its input has not taken yet, oldest first (#1422). */
        val waiting = kotlin.collections.ArrayDeque<String>()

        /** The control that lost the focus to this one, whose input may still get a key. */
        var before: String? = null
    }

    /** Shows the keyboard or the options of [control] after a tap, or neither for null. */
    internal fun openBookControl(handler: io.github.yuroyami.kitepdf.core.KiteScriptHandler, control: KiteScriptControl?) {
        bookControl = control?.let { BookControl(handler, it, (bookControl?.serial ?: 0) + 1) }
    }

    /** Opens [control], which a script gave the focus of the control [before], with the [keys] that the scripts have not seen. */
    internal fun moveBookControl(handler: io.github.yuroyami.kitepdf.core.KiteScriptHandler, control: KiteScriptControl, before: String, keys: List<String>) {
        openBookControl(handler, control)
        bookControl?.let { it.before = before; it.waiting.addAll(keys) }
    }

    /** Closes the open control, whose input gives the scripts the last keys and the blur as it leaves. */
    internal fun closeBookControl() {
        bookControl = null
    }

    /** Takes what the scripts say of the open control now, and closes it for null. */
    internal fun updateBookControl(key: String, control: KiteScriptControl?) {
        val open = bookControl?.takeIf { it.control.key == key } ?: return
        bookControl = control?.let { next ->
            BookControl(open.handler, next, open.serial).also { it.before = open.before; it.waiting.addAll(open.waiting) }
        }
    }

    /** Where the open control of a book is in the viewport, in pixels, or null while its page has no place. */
    internal fun bookControlArea(): Rect? {
        val control = bookControl?.control ?: return null
        return displayRectToViewport(slotOf(control.location) ?: return null, control.rect)
    }

    /**
     * The form field that has the caret, or null when none has. A viewer shows the platform
     * keyboard while it is set, and what the reader types goes through the document's scripts.
     */
    public var focusedField: String? by mutableStateOf(null)
        internal set

    /** Where script work is posted, so a long script never runs on the thread that draws. */
    internal var scriptScope: kotlinx.coroutines.CoroutineScope? = null

    /**
     * The viewer's own scope, where a widget beside it starts a navigation, so the navigation ends
     * even when the widget leaves the composition, as a panel closed in its callback does (#663).
     */
    internal var navigationScope: kotlinx.coroutines.CoroutineScope? = null

    /** The lane this state's view calls the scripts on, one call at a time (#365). */
    internal var scriptLane: kotlinx.coroutines.CoroutineDispatcher? = null

    /** What the view does with a link to an address outside the document, from [KiteDocView] (#519). */
    internal var externalLinks: KiteExternalLinks? = null

    /** The platform's opener of addresses, from the view's composition. */
    internal var uriHandler: androidx.compose.ui.platform.UriHandler? = null

    /** Whether the first page of a chapter that is not well-formed XML shows a notice, from [KiteDocView] (#517). */
    internal var showMarkupErrors: Boolean by mutableStateOf(true)

    /** The address that the view asks the reader about before it opens it, or null (#519). */
    internal var pendingExternalLink: String? by mutableStateOf(null)

    /** Whether a script had the reader asked about an address since the reader last tapped the page. */
    internal var scriptLinkAsked = false

    /**
     * The handler whose document open scripts already ran for this state, so a view that leaves
     * and comes back does not run them again (#365). Written on the script lane.
     */
    @kotlin.concurrent.Volatile
    internal var openedScripts: io.github.yuroyami.kitepdf.PdfScriptHandler? = null

    /** Which widget of [focusedField] has the caret: its place in the field's widgets. */
    private var focusedWidget = 0

    /** A widget's slot, and its rectangle in the page's display space: y down, from the page's top-left. */
    internal class WidgetBox(val slot: Int, val rect: Rect)

    /** The widget of [focusedField] that took the caret, or null when that is not known. */
    internal var focusedWidgetBox: WidgetBox? by mutableStateOf(null)
        private set

    /** The widget that takes the reader's input: the one with the caret, or an open choice. */
    internal val inputWidgetBox: WidgetBox? get() = choiceWidgetBox ?: focusedWidgetBox

    /**
     * Brings [box] into view, as [scrollTo] does a search hit: it does not move while it shows. The
     * view calls it when a field takes the caret and when the view gets smaller, as it does for a
     * keyboard (#1304).
     */
    internal suspend fun revealWidget(box: WidgetBox): Unit = onViewerThread {
        // A strip that changes its size first brings its centre back, over some frames (#1041).
        var frames = ALIGN_TRIES
        while (aligning != null && frames-- > 0 && kotlinx.coroutines.currentCoroutineContext()[MonotonicFrameClock] != null) {
            androidx.compose.runtime.withFrameNanos { }
            backOnComposeThread()
        }
        val location = locationOf(box.slot) ?: return@onViewerThread
        reveal(
            location,
            KiteRectangle(box.rect.left.toDouble(), box.rect.top.toDouble(), box.rect.right.toDouble(), box.rect.bottom.toDouble()),
            animate = false,
        )
    }

    /** Whether something in the view has the focus, as the view knows it. */
    internal var hasFocusInside: () -> Boolean = { false }

    /**
     * True after a field gave the caret up while its input still had the focus, as after a tap on
     * the page. The view then takes the focus, which would go with the input otherwise (#1308).
     */
    internal var fieldLeftFocus: Boolean = false

    /**
     * Where the widget with the caret sits in the viewport, in pixels, or null when that is not
     * known. The keyboard input sits there, so the platform keeps the widget in view (#362).
     */
    internal fun focusedWidgetArea(): Rect? {
        val box = focusedWidgetBox ?: return null
        val topLeft = displayToViewport(box.slot, box.rect.left.toDouble(), box.rect.top.toDouble()) ?: return null
        val bottomRight = displayToViewport(box.slot, box.rect.right.toDouble(), box.rect.bottom.toDouble()) ?: return null
        return Rect(topLeft, bottomRight)
    }

    /** One open widget, with transaction data owned by the serial script lane. */
    internal class ChoiceSession(
        val name: String,
        val widget: Int,
        val box: WidgetBox?,
        val handler: io.github.yuroyami.kitepdf.PdfScriptHandler,
    ) {
        var ready by mutableStateOf(false)
        @kotlin.concurrent.Volatile var cancelled = false
        @kotlin.concurrent.Volatile var expectedRevision = handler.formState.fieldRevision(name)
        var acceptedSelection = handler.formState.choiceSelection(name)
        var draft = acceptedSelection
        var dirty = false
        // The request counter belongs to the viewer thread and scopes asynchronous replies.
        var request = 0
    }

    private var choiceSession: ChoiceSession? by mutableStateOf(null)
    internal val choiceInputSession: ChoiceSession? get() = choiceSession
    internal var formInputGeneration: Int by mutableIntStateOf(0)
        private set
    internal val choiceField: String? get() = choiceSession?.name
    internal val choiceWidgetBox: WidgetBox? get() = choiceSession?.box
    internal val choiceWidgetIndex: Int get() = choiceSession?.widget ?: 0
    internal var choiceDraft: PdfChoiceSelection? by mutableStateOf(null)
        private set
    internal var choiceCommitPending: Boolean by mutableStateOf(false)
        private set
    internal var choiceRejected: Boolean by mutableStateOf(false)
        private set
    internal var captureChoiceInput: ((ChoiceSession) -> (suspend () -> Unit)?)? = null
    internal var choiceKeyHandler: ((androidx.compose.ui.input.key.KeyEvent) -> Boolean)? = null

    internal fun choiceWidgetArea(): Rect? {
        val box = choiceWidgetBox ?: return null
        return displayRectToViewport(box.slot, KiteRectangle(
            box.rect.left.toDouble(), box.rect.top.toDouble(), box.rect.right.toDouble(), box.rect.bottom.toDouble(),
        ))
    }

    /** Opens a picker or list, with a text caret only for an editable combo (ISO 32000-1, 12.7.4.4). */
    internal fun openChoice(fieldName: String, widgetIndex: Int = 0, box: WidgetBox? = null) {
        val handler = scripts ?: return
        val field = (document as? PdfDocument)?.formField(fieldName) ?: return
        if (field.type != PdfFormField.FieldType.Choice || handler.formState.isReadOnly(fieldName) || handler.formState.isHidden(fieldName)) return
        if (choiceField == fieldName && choiceWidgetIndex == widgetIndex && choiceSession?.handler === handler) return
        blurFocusedField()
        choiceSession = ChoiceSession(fieldName, widgetIndex, box, handler)
        choiceDraft = handler.formState.choiceSelection(fieldName)
        choiceCommitPending = true
        choiceRejected = false
        if (field.isEditableCombo) focusField(fieldName, widgetIndex, box)
        else focusChoice(requireNotNull(choiceSession))
    }

    /** Establishes the baseline after the previous widget's queued blur has finished. */
    private fun focusChoice(session: ChoiceSession) {
        val work: suspend () -> PdfChoiceSelection? = {
            scriptCall("focus", Unit) { session.handler.focus(session.name, session.widget) }
            session.expectedRevision = session.handler.formState.fieldRevision(session.name)
            session.acceptedSelection = session.handler.formState.choiceSelection(session.name)
            session.draft = session.acceptedSelection
            scriptsRan()
            session.draft
        }
        val answer: (PdfChoiceSelection?) -> Unit = { selection ->
            if (choiceSession === session) {
                session.ready = true
                if (session.request == 0) {
                    choiceDraft = selection
                    choiceCommitPending = false
                }
            }
        }
        val lane = scriptLane
        val scope = scriptScope
        if (lane == null || scope == null) runInPlace { answer(work()) }
        else laneJob(isolatedScriptScope(lane)) {
            val selection = work()
            scope.launch {
                backOnComposeThread()
                answer(selection)
            }
        }
    }

    /** Every row proposal runs selection /K; deferred lists keep its accepted result until blur. */
    internal fun chooseChoice(selection: PdfChoiceSelection, commit: Boolean = true) {
        val session = choiceSession ?: return
        val field = (document as? PdfDocument)?.formField(session.name) ?: return
        val valid = field.validateChoiceSelection(selection)
        if (valid == null || session.handler.formState.isReadOnly(session.name) || session.handler.formState.isHidden(session.name)) {
            choiceRejected = true
            return
        }
        choiceDraft = valid
        choiceRejected = false
        val request = ++session.request
        choiceCommitPending = true
        val handler = session.handler
        val flushInput = captureChoiceInput?.invoke(session)
        val work: suspend () -> Pair<Boolean, PdfChoiceSelection?> = {
            flushInput?.invoke()
            val accepted = if (!choiceIsCurrent(session)) null else scriptCall("choice keystroke", null) {
                handler.choiceKeystroke(session.name, valid, session.draft ?: PdfChoiceSelection(emptyList()))
            }
            val kept = accepted != null && choiceIsCurrent(session)
            if (kept) {
                session.draft = accepted
                session.dirty = true
            }
            val finished = kept && (!commit || commitChoice(session))
            scriptsRan()
            Pair(finished, session.draft)
        }
        val answer: (Pair<Boolean, PdfChoiceSelection?>) -> Unit = { (accepted, draft) ->
            if (choiceSession === session && request == session.request) {
                choiceCommitPending = false
                choiceRejected = !accepted
                choiceDraft = draft
                if (commit) {
                    editingText = null
                    if (!accepted && focusedField == session.name) formInputGeneration++
                }
                if (handler.formState.fieldRevision(session.name) != session.expectedRevision) dismissChoice(commit = false)
            }
        }
        val lane = scriptLane
        val scope = scriptScope
        if (lane == null || scope == null) runInPlace { answer(work()) }
        else laneJob(isolatedScriptScope(lane)) {
            val result = work()
            scope.launch {
                backOnComposeThread()
                answer(result)
            }
        }
    }

    /** Called on the script lane, including before and after a slow user callback. */
    private fun choiceIsCurrent(session: ChoiceSession): Boolean = !session.cancelled &&
        session.handler.formState.fieldRevision(session.name) == session.expectedRevision &&
        !session.handler.formState.isReadOnly(session.name) && !session.handler.formState.isHidden(session.name)

    private suspend fun commitChoice(session: ChoiceSession): Boolean {
        if (!choiceIsCurrent(session)) return false
        val selection = session.draft ?: return false
        val accepted = scriptCall("choice commit", false) { session.handler.commitChoice(session.name, selection) }
        if (accepted) {
            session.expectedRevision = session.handler.formState.fieldRevision(session.name)
            session.acceptedSelection = session.handler.formState.choiceSelection(session.name)
            session.draft = session.acceptedSelection
            session.dirty = false
        } else restoreChoice(session)
        return accepted
    }

    /** Roll back only our own editable keystrokes, preserving newer resets or script writes. */
    private fun restoreChoice(session: ChoiceSession) {
        val accepted = session.acceptedSelection ?: return
        if (session.handler.formState.setChoiceSelection(session.name, accepted, session.expectedRevision)) {
            session.expectedRevision = session.handler.formState.fieldRevision(session.name)
            session.draft = accepted
            session.dirty = false
        }
    }

    /** Finalizes after queued previews, or cancels them and restores accepted editable input. */
    internal fun dismissChoice(commit: Boolean = true) {
        val session = choiceSession ?: return
        fieldLeftFocus = hasFocusInside()
        val flushInput = if (commit) captureChoiceInput?.invoke(session) else null
        if (!commit) {
            session.cancelled = true
            val revision = session.expectedRevision
            if (session.handler.formState.cancelChoiceTransaction(session.name, revision)) session.expectedRevision = revision + 1
        }
        choiceSession = null
        choiceDraft = null
        choiceCommitPending = false
        choiceRejected = false
        choiceKeyHandler = null
        if (focusedField == session.name) {
            formInputGeneration++
            focusedField = null
            focusedWidgetBox = null
            editingText = null
        }
        val work: suspend () -> Unit = {
            if (commit) {
                flushInput?.invoke()
                if (session.dirty) commitChoice(session)
            } else restoreChoice(session)
            scriptCall("blur", Unit) { session.handler.blur(session.name, session.widget) }
            scriptsRan()
        }
        val lane = scriptLane
        if (lane == null) runInPlace(work) else laneJob(isolatedScriptScope(lane)) { work() }
    }

    /** A widget that Tab stops at: an editable text or choice field. */
    private class TabStop(val name: String, val widget: Int, val box: WidgetBox)

    /** The [TabStop]s of the page in [slot], in annotation order. */
    private fun tabStopsOf(slot: Int): List<TabStop> {
        val form = scripts?.formState ?: return emptyList()
        val page = pageAt(slot) as? PdfPage ?: return emptyList()
        // A page whose fields cannot be read acts as a page without fields (#334).
        val widgets = runCatching { page.visibleWidgets(form) }.getOrDefault(emptyList())
        return widgets.mapNotNull { hit ->
            val name = hit.field.fullyQualifiedName
            val editable = hit.field.type == PdfFormField.FieldType.Text || hit.field.type == PdfFormField.FieldType.Choice
            val rect = hit.widget.rect
            if (!editable || rect == null || form.isReadOnly(name)) return@mapNotNull null
            val display = page.pageToDisplay(rect)
            TabStop(name, hit.widgetIndex, WidgetBox(slot, Rect(display.left.toFloat(), display.bottom.toFloat(), display.right.toFloat(), display.top.toFloat())))
        }
    }

    /**
     * Moves the caret to the next editable text or choice widget in annotation order, or the one
     * before it with [backwards]: on this page, else on the nearest page that has one, which then
     * comes into view (#1318). With none left, the caret leaves the field.
     */
    internal fun focusNextFormField(backwards: Boolean = false) {
        if (scripts == null) return
        val name = choiceField ?: focusedField
        val widget = choiceSession?.widget ?: focusedWidget
        var slot = (if (choiceSession != null) choiceWidgetBox else focusedWidgetBox)?.slot ?: currentPage
        blurFocusedField()
        val here = tabStopsOf(slot)
        val at = here.indexOfFirst { it.name == name && it.widget == widget }
        val near = here.getOrNull(if (backwards) at - 1 else at + 1)
        /** The nearest field on the pages after this one. It reads them, which a slow source makes wait (#1062). */
        fun far(): TabStop? {
            repeat(TAB_PAGES) {
                slot += if (backwards) -1 else 1
                if (slot !in 0 until itemCount) return null
                tabStopsOf(slot).let { if (backwards) it.lastOrNull() else it.firstOrNull() }?.let { return it }
            }
            return null
        }
        val scope = scriptScope
        if (scope == null || near != null && near.box.slot in pageGeometry) {
            (near ?: far())?.let { focusField(it.name, it.widget, it.box) }
            return
        }
        val generation = formInputGeneration
        scope.launch {
            val stop = near ?: withContext(kitepdfRasterDispatcher()) { far() } ?: return@launch
            backOnComposeThread()
            if (formInputGeneration != generation) return@launch
            // A field has its place on screen before it takes the caret: a choice opens over its widget.
            if (stop.box.slot !in pageGeometry) revealWidget(stop.box)
            backOnComposeThread()
            if (formInputGeneration == generation) focusField(stop.name, stop.widget, stop.box)
        }
    }

    /** Puts the caret in one widget of a field, telling the document's scripts that it took the focus. */
    internal fun focusField(fieldName: String, widgetIndex: Int = 0, box: WidgetBox? = null) {
        val field = (document as? PdfDocument)?.formField(fieldName)
        if (field?.type == PdfFormField.FieldType.Choice &&
            (!field.isEditableCombo || choiceField != fieldName || choiceWidgetIndex != widgetIndex)) {
            openChoice(fieldName, widgetIndex, box)
            return
        }
        if (focusedField == fieldName && focusedWidget == widgetIndex) return
        if (choiceField != fieldName) blurFocusedField() else blurTextField()
        formInputGeneration++
        fieldSelection = null
        caretMove = null
        focusedWidgetBox = box
        focusedField = fieldName
        focusedWidget = widgetIndex
        val handler = scripts ?: return
        // What the field held when it took the caret, which a blur commits only if the reader changed (#783).
        valueAtFocus = handler.formState.value(fieldName) ?: ""
        val choice = choiceSession
        if (choice != null && choice.name == fieldName) focusChoice(choice)
        else post("focus") { handler.focus(fieldName, widgetIndex) }
    }

    /**
     * Takes the caret out of the focused field and commits what the reader sees in it: the
     * document's keystroke, validate, calculate and format scripts run on the whole value, as
     * they do when a reader leaves a field.
     *
     * The commit runs on a scope of its own. The view may be leaving, and its scope with it, and
     * the value the reader typed must not be lost with them (#365).
     */
    internal fun blurFocusedField() {
        if (choiceSession != null) dismissChoice() else blurTextField()
    }

    /** [blurFocusedField] for a field whose input lost the focus to something else, which keeps it. */
    internal fun blurWithoutFocus() {
        blurFocusedField()
        fieldLeftFocus = false
    }

    /** The value of [focusedField] when it took the caret; the live form state follows each keystroke. */
    private var valueAtFocus: String? = null

    private fun blurTextField(commit: Boolean = true) {
        val name = focusedField ?: return
        fieldLeftFocus = hasFocusInside()
        formInputGeneration++
        focusedField = null
        focusedWidgetBox = null
        val typed = editingText
        editingText = null
        val atFocus = valueAtFocus
        valueAtFocus = null
        val widget = focusedWidget
        val handler = scripts ?: return
        val work: suspend () -> Unit = {
            // Only a value the reader changed commits, as PDFium's CFFL_FormField::CommitData checks
            // IsDataChanged and pdf.js compares with the last committed value: passing through a field
            // runs no commit keystroke, validate, calculate or format script, only the blur (#783).
            val changed = typed != null && typed != atFocus
            if (commit && changed) scriptCall("commit", false) {
                if ((document as? PdfDocument)?.formField(name)?.isEditableCombo == true) {
                    handler.commitChoice(name, PdfChoiceSelection(emptyList(), freeText = typed!!))
                } else handler.commit(name, typed!!)
            }
            scriptCall("blur", Unit) { handler.blur(name, widget) }
            scriptsRan()
        }
        val lane = scriptLane
        if (lane == null) runInPlace(work) else laneJob(isolatedScriptScope(lane)) { work() }
    }

    /**
     * Runs each page's open and close scripts as the reader lands on pages, with the page's index
     * in the document (ISO 32000-1, 12.6.3, Table 195). A page counts once the scroll or the page
     * turn settles on it, so a swipe that comes back runs nothing, and a fling runs the scripts of
     * the page it stops on only. The page that is open closes when the view leaves (#366).
     */
    internal suspend fun runPageScripts(
        handler: io.github.yuroyami.kitepdf.PdfScriptHandler,
        lane: kotlinx.coroutines.CoroutineDispatcher,
    ) {
        var open: Int? = null
        try {
            androidx.compose.runtime.snapshotFlow { if (adapter?.isScrollInProgress == true) null else currentLocation.page }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { page ->
                    withContext(lane) {
                        open?.let { previous -> scriptCall("pageClosed", Unit) { handler.pageClosed(previous) } }
                        open = page
                        scriptCall("pageOpened", Unit) { handler.pageOpened(page) }
                        scriptsRan()
                    }
                    // The flow takes its next snapshot on the thread this returns on (#443).
                    backOnComposeThread()
                }
        } finally {
            val last = open
            // The view is leaving and its scope with it, so the close runs on a scope of its own.
            if (last != null) {
                laneJob(isolatedScriptScope(lane)) { scriptCall("pageClosed", Unit) { handler.pageClosed(last) } }
            }
        }
    }

    /**
     * Commits the field that has the caret, as leaving it does, and returns once the document's
     * scripts have finished with it and with every call the viewer made to them before.
     *
     * A tap on the host's own button, such as Save or Submit, does not take the caret out of the
     * field. Call this first, so the value the reader typed last has gone through the field's
     * scripts and into the form before the host reads the form.
     */
    public suspend fun commitFocusedField(): Unit = onViewerThread {
        blurFocusedField()
        val lane = scriptLane ?: return@onViewerThread
        // A call that suspends, as a script that pauses on the web does, frees the lane before it
        // ends, so the lane alone is no barrier: wait for every call queued before (#741).
        val queued = laneJobsLock.withLock { laneJobs.toList() }
        queued.forEach { it.join() }
        kotlinx.coroutines.withContext(lane) {}
        backOnComposeThread()
    }

    /** What the reader sees in the focused field, which a keystroke script may not have answered for yet. */
    internal var editingText: String? by mutableStateOf(null)

    /** What the input of [focusedField] has selected, which the form layer draws, or null before the input is there (#1305). */
    internal var fieldSelection: TextRange? by mutableStateOf(null)

    /** Whether the caret of [focusedField] is in the shown part of its blink. */
    internal var caretShown: Boolean by mutableStateOf(true)

    /** A tap in [focusedField] that puts the insertion point at [offset]. The input takes it. */
    internal class CaretMove(val offset: Int)

    internal var caretMove: CaretMove? by mutableStateOf(null)

    /** The layout of the focused field that was drawn last, and what it was made from. */
    private class FieldLayout(val page: PdfPage, val name: String, val widget: Int, val text: String, val revision: Int, val layout: PdfFieldText?)

    private var fieldLayout: FieldLayout? = null

    /** Where the letters of [focusedField] are on [page], the page of [slot], or null when the caret is not on it. */
    private fun fieldTextOn(page: PdfPage, slot: Int): PdfFieldText? {
        val name = focusedField ?: return null
        val handler = scripts ?: return null
        if (focusedWidgetBox?.slot != slot) return null
        val text = editingText ?: handler.formState.value(name) ?: ""
        val revision = handler.formState.revision
        val kept = fieldLayout
        if (kept != null && kept.page === page && kept.name == name && kept.widget == focusedWidget && kept.text == text && kept.revision == revision) {
            return kept.layout
        }
        val layout = try {
            page.visibleWidgets(handler.formState).firstOrNull { it.field.fullyQualifiedName == name && it.widgetIndex == focusedWidget }
                ?.let { page.fieldText(it, text, handler.formState) }
        } catch (failure: Exception) {
            io.github.yuroyami.kitepdf.core.kiteWarn { "form: the text of $name cannot be laid out: ${failure.message}" }
            null
        }
        fieldLayout = FieldLayout(page, name, focusedWidget, text, revision, layout)
        return layout
    }

    /** The letters of the text field with the caret for the form layer of [page], the page of [slot], or null when it is not on it. */
    internal fun editedTextOn(page: PdfPage, slot: Int): PdfFieldText? = if (fieldSelection == null) null else fieldTextOn(page, slot)

    /** What the caret layer of [page], the page of [slot], draws of the text field with the caret, or null when it is not on it. */
    internal fun editedFieldOn(page: PdfPage, slot: Int): EditedField? {
        val selection = fieldSelection ?: return null
        return fieldTextOn(page, slot)?.let { EditedField(it, selection, selection.collapsed && caretShown) }
    }

    /** Puts the insertion point of [focusedField] at the letter nearest to the point ([x], [y]) of [page], the page of [slot]. */
    internal fun moveCaretTo(page: PdfPage, slot: Int, x: Double, y: Double) {
        fieldTextOn(page, slot)?.let { caretMove = CaretMove(it.offsetAt(x, y)) }
    }

    /**
     * Runs [work] on the script lane, or here when there is no view to give one. The form's own
     * listener publishes what the work changed (#357), so nothing here writes state that
     * composition reads from the script thread (#364). A handler that fails is logged under
     * [what] (#365).
     */
    internal fun post(what: String, work: suspend () -> Unit) {
        val scope = scriptScope
        val lane = scriptLane
        if (scope == null || lane == null) {
            runInPlace {
                scriptCall(what, Unit) { work() }
                scriptsRan()
            }
            return
        }
        track(scope.launch(lane) {
            scriptCall(what, Unit) { work() }
            scriptsRan()
        })
    }

    /** The calls the viewer queued on the script lane that may not have finished yet (#741). */
    private val laneJobs = ArrayList<kotlinx.coroutines.Job>()
    private val laneJobsLock = io.github.yuroyami.kitepdf.core.KiteLock()

    /** Keeps [job] until it ends, so [commitFocusedField] can wait for it. */
    private fun track(job: kotlinx.coroutines.Job) {
        laneJobsLock.withLock {
            laneJobs.removeAll { !it.isActive }
            laneJobs.add(job)
        }
    }

    /** Launches [block] in [scope] and keeps its job, as [post] does. */
    private fun laneJob(scope: kotlinx.coroutines.CoroutineScope, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        track(scope.launch(block = block))
    }

    /** Wakes the timer pump, which sleeps while no timer waits. Set by the pump (#368). */
    @kotlin.concurrent.Volatile
    internal var timerWake: kotlinx.coroutines.channels.SendChannel<Unit>? = null

    /** Tells the timer pump that the scripts ran, because a script may have set a timer (#368). */
    internal fun scriptsRan() {
        timerWake?.trySend(Unit)
    }

    /** Wakes the pump of a book's timers, as [timerWake] does a document's (#41). */
    @kotlin.concurrent.Volatile
    internal var epubTimerWake: kotlinx.coroutines.channels.SendChannel<Unit>? = null

    /** Tells the pump of a book's timers that its scripts ran (#41). */
    internal fun epubScriptsRan() {
        epubTimerWake?.trySend(Unit)
    }

    /**
     * How many times the book's scripts changed its chapters, as [KiteDocument.chapterRevision]
     * last said (#41). Written only on the composition's thread, by [followChapterChanges].
     */
    internal var chapterRevision: Int by mutableIntStateOf(0)

    /**
     * Takes the page counts again each time the book's scripts change a chapter, since a change
     * can add or take pages, and draws the pages on screen again through [contentVersionOf] (#41).
     */
    internal suspend fun followChapterChanges() {
        val book = document
        book.revisions().collect {
            backOnComposeThread()
            val changes = book.chapterRevision
            if (changes == chapterRevision) return@collect
            chapterRevision = changes
            layLostChaptersOut()
            publishNow()
        }
    }

    /**
     * Lays out again each chapter with pages in the strip whose layout went, as when the scripts of
     * the book needed the memory of a chapter that the reader left. Its pages stay until then, where
     * a placeholder in their place would move the page numbers. While [loadChapters] runs, the
     * placeholders are its own to fill.
     */
    private suspend fun layLostChaptersOut() {
        val tried = HashSet<Int>()
        while (true) {
            val lost = items.firstOrNull {
                val chapter = it.anchor.chapter
                (it is DocItem.Page || loaderDone) && chapter !in tried && !document.isChapterReady(chapter)
            } ?: return
            tried += lost.anchor.chapter
            prepareChapterGuarded(lost.anchor.chapter)
            backOnComposeThread()
        }
    }

    /**
     * The shape of [page] for a slot. It reads [chapterRevision], so a slot takes the new size of a page
     * that a script resized: the page of an SVG stays one object while its size changes (#1377).
     */
    internal fun aspectOf(page: KitePage): Float = if (chapterRevision < 0) 1f else kitePageAspect(page)

    /** A visit to a fragment of a chapter, which a serial number tells apart from an earlier one to the same fragment (#550). */
    internal class FragmentVisit(val serial: Int, val chapter: Int, val fragment: String)

    /**
     * The fragment the reader last went to, through a link, the table of contents, a bookmark or a
     * script (#550). Written only on the composition's thread, by [scrollTo].
     */
    internal var fragmentVisit: FragmentVisit? by mutableStateOf(null)
    private var fragmentVisits = 0

    /**
     * Follows the chapter that the reader reaches, once a scroll has settled on it, on [lane]: gives
     * the book the fragment the reader went to there, so that `:target` matches its element (#550),
     * then runs the chapter's scripts when it has some and [handler] is set (#41). The handler runs
     * a chapter's scripts the first time only, and takes a new fragment each time.
     */
    internal suspend fun followChapters(
        book: KiteDocument,
        handler: io.github.yuroyami.kitepdf.core.KiteScriptHandler?,
        lane: kotlinx.coroutines.CoroutineDispatcher,
    ) {
        // A visit counts once: a scroll away and back keeps what a script made of the fragment since.
        var taken = 0
        androidx.compose.runtime.snapshotFlow {
            if (adapter?.isScrollInProgress == true) null
            else currentLocation.chapter.let { chapter -> chapter to fragmentVisit?.takeIf { it.chapter == chapter } }
        }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { (chapter, visit) ->
                withContext(lane) {
                    if (visit != null && visit.serial != taken) {
                        taken = visit.serial
                        scriptCall("setFragment", Unit) { book.setFragment(chapter, visit.fragment) }
                    }
                    if (handler != null && scriptCall("isScripted", false) { book.isScripted(chapter) }) {
                        scriptCall("chapterOpened", Unit) { handler.chapterOpened(chapter) }
                        epubScriptsRan()
                    }
                }
                // The flow takes its next snapshot on the thread this returns on (#443).
                backOnComposeThread()
            }
    }

    /**
     * Changes whenever the form does, so the field layer repaints and the page bitmap does not.
     * A script that writes a field twenty times a second costs twenty overlay draws. Written
     * only on the composition's thread, by [KiteFormRevision].
     */
    internal var formRevision: Int by mutableIntStateOf(0)

    /**
     * How many of the book's remote resources have landed, as [KiteDocument.resourceRevision] last
     * said (#38). Written only on the composition's thread, by [followRemoteArrivals].
     */
    internal var remoteArrivals: Int by mutableIntStateOf(0)

    /**
     * How many times a font landed for the host-font text of each page after the page drew, as
     * its [HostFontWatch] said (#595). Written only on the composition's thread, by [hostFontsLanded].
     */
    private val hostFontLandings = mutableStateMapOf<KitePage, Int>()

    /** Counts a font that landed for [page]'s host-font text, so the page draws again with it (#595). */
    internal fun hostFontsLanded(page: KitePage) {
        hostFontLandings[page] = (hostFontLandings[page] ?: 0) + 1
    }

    /**
     * What [page]'s pixels depend on besides the viewer's own settings: for an EPUB page, the
     * remote pictures of its chapter that have landed since it painted (#38), and the changes its
     * scripts made to its chapter (#41); for any page, the fonts that landed for its host-font
     * text since it drew (#595). It reads [remoteArrivals] and [chapterRevision], so a landing or a
     * change composes the pages on screen again, and a page whose chapter changed draws again.
     */
    internal fun contentVersionOf(page: KitePage): Int {
        // Every count only grows, so their sum moves whenever one does (#41).
        if (remoteArrivals < 0 || chapterRevision < 0) return 0
        val fonts = hostFontLandings[page] ?: 0
        return fonts + layerRevision + page.contentVersion
    }

    /**
     * Whether animated GIF, APNG and WebP images of a book or a comic (#939), and the animations of
     * an SVG (#1378), play while their page is on screen. Null, the default, follows the platform's
     * reduced-motion setting: they play unless the reader asked for less motion. False shows each
     * image's first frame and an SVG without its animations, as a render outside the viewer does;
     * true plays them whatever the platform says.
     */
    public var animateImages: Boolean? by mutableStateOf(null)

    /**
     * The most memory, in bytes, that the decoded frames of one animated image take while it plays
     * (#1453). One that needs more decodes at the size at which it draws, and one that still needs
     * more decodes its next frames while it plays. A change counts for the pages that show after it.
     */
    public var animationMemory: Long = io.github.yuroyami.kitepdf.core.render.KiteImageAnimation.DEFAULT_MAX_BYTES
        set(value) {
            require(value > 0) { "animationMemory must be above 0, not $value" }
            field = value
        }

    /** What [KiteDocView] read of the platform's reduced-motion setting, written during composition. */
    internal var platformReducedMotion: Boolean by mutableStateOf(false)

    /** Whether the pages play their animated images now: [animateImages], or the platform's setting. */
    internal val playsAnimations: Boolean get() = animateImages ?: !platformReducedMotion

    /** The pages that move, with their clocks (#1378). A page that stands still has no entry. */
    private var motions by mutableStateOf<Map<KitePage, PageMotion>>(emptyMap())

    /** Keeps [found], the motion that [page] has now, and answers with its clock. */
    internal fun keepMotion(page: KitePage, found: io.github.yuroyami.kitepdf.core.KiteMotion?): PageMotion? {
        if (found == null) {
            if (page in motions) motions = motions - page
            return null
        }
        motions[page]?.let { it.update(found); return it }
        val fresh = PageMotion(found)
        // A new layout of a book gives new pages, so the clocks of the oldest pages go.
        motions = motions.entries.toList().takeLast(MAX_MOTIONS - 1).associate { it.toPair() } + (page to fresh)
        return fresh
    }

    /** The clock of [page], if it has moved in this viewer. */
    internal fun motionKeptOf(page: KitePage): PageMotion? = motions[page]

    /** The frames each page's animated images show, as a number that changes with any of them (#939). */
    private val animationFrames = mutableStateMapOf<KitePage, Int>()

    /** Records the frames [animations] of [page] are on, so the page draws again, and finds a bitmap of them it drew before. */
    internal fun showAnimationFrames(page: KitePage, animations: List<io.github.yuroyami.kitepdf.core.render.KiteImageAnimation>) {
        var signature = 0
        for (a in animations) signature = signature * 31 + a.frameIndex
        if (signature == 0) animationFrames.remove(page) else animationFrames[page] = signature
    }

    /** Forgets the frames of [page], whose animations stopped. */
    internal fun forgetAnimationFrames(page: KitePage) {
        animationFrames.remove(page)
    }

    /**
     * What the frames of [page]'s animated images add to [contentVersionOf] for its slot: 0 on the
     * first frames, so a still page and a page outside the viewer find the same bitmap. The same
     * frames give the same number, so a loop draws from bitmaps it drew before (#939).
     */
    internal fun animationVersionOf(page: KitePage): Int = (animationFrames[page] ?: 0) * ANIMATION_VERSION_STEP

    /** What the bitmap of each page's slot was last drawn with, or failed with: [contentVersionOf] and [animationVersionOf]. */
    private val drawnVersions = mutableStateMapOf<KitePage, Int>()

    /** The slot of [page] is done with [version], or shows [page] no longer when null. */
    internal fun noteDrawn(page: KitePage, version: Int?) {
        if (version == null) drawnVersions.remove(page) else drawnVersions[page] = version
    }

    /** Whether the slot of [page] shows what the page is now, so the next frame of an animation cancels no bitmap. */
    internal fun isDrawn(page: KitePage): Boolean = drawnVersions[page] == contentVersionOf(page) + animationVersionOf(page)

    /** Counts the layer changes, so each page draws again and no bitmap of the old states is found (#938). */
    private var layerRevision by mutableIntStateOf(0)

    /**
     * The layer states of a PDF, which its pages render with (#938): [io.github.yuroyami.kitepdf.PdfDocument.layers],
     * null for a document without layers or of another format. Snapshot state, for a layer panel.
     */
    public val layers: io.github.yuroyami.kitepdf.PdfOptionalContent?
        get() {
            layerRevision
            return (document as? io.github.yuroyami.kitepdf.PdfDocument)?.layers
        }

    /**
     * Renders the pages with [layers], built from [KiteDocViewState.layers] with
     * [io.github.yuroyami.kitepdf.PdfOptionalContent.withVisible] or another of its calls; null
     * goes back to the document's defaults. The pages on screen draw again with the new states,
     * and their text, search and selection follow. Nothing happens for a document of another format.
     */
    public fun setLayers(layers: io.github.yuroyami.kitepdf.PdfOptionalContent?) {
        val pdf = document as? io.github.yuroyami.kitepdf.PdfDocument ?: return
        pdf.layers = layers
        layerRevision++
    }

    /** Switches the layer [id] on or off and renders the pages again, as a layer panel does. */
    public fun setLayerVisible(id: String, visible: Boolean) {
        val current = layers ?: return
        setLayers(current.withVisible(id, visible))
    }

    /** Copies [KiteDocument.resourceRevision] into [remoteArrivals] for as long as the view shows this state (#38). */
    internal suspend fun followRemoteArrivals() {
        val book = document
        book.revisions().collect {
            backOnComposeThread()
            remoteArrivals = book.resourceRevision
        }
    }

    internal var adapter: KiteScrollAdapter? by mutableStateOf(null)
    internal var pendingPage: Int = initialPage.coerceAtLeast(0)

    init {
        // A large PDF builds its page list in the background, so the strip holds a placeholder
        // at first. A page it cannot hold yet opens like a saved position, once the list exists (#387).
        if (initialPage > 0 && document.chapterCount == 1 && !document.isChapterReady(0)) {
            openAt = KiteBookmark.Page(initialPage)
        }
    }

    /**
     * The first visible slot when a continuous layout detached, which [pendingScrollOffset]
     * is measured from. Null when that slot is [pendingPage]. [pendingPage] stays the slot
     * the reader is on, so the reading position does not move on detach (#258).
     */
    internal var pendingLeadingPage: Int? = null

    /**
     * True once the strip holds the pages of the whole document: every chapter is laid out and
     * published, or the loader has laid out all it can and a chapter that failed stays a
     * placeholder. Spreads pair pages from the strip only then (#337).
     */
    internal val stripSettled: Boolean
        get() = (isComplete && itemCount == knownPageCount) ||
            // A comic that still arrives has no chapter to lay out, and gets more pages (#1437).
            (loaderDone && (document.isComplete || firstPendingSlot() != null))

    /** Set once the chapter loader has laid out every chapter it can. */
    private var loaderDone: Boolean by mutableStateOf(false)

    /** False while the viewer shows one fixed page, which navigation does not turn (#336). */
    internal val canNavigate: Boolean get() = adapter !is FixedPageAdapter

    /** The slot of the first chapter that is not laid out yet, or null when every chapter is. */
    internal fun firstPendingSlot(): Int? {
        val chapter = (0 until document.chapterCount).firstOrNull { !document.isChapterReady(it) } ?: return null
        return slotFor(KiteLocation(chapter, 0)).takeIf { it >= 0 }
    }

    /** What [currentScrollPosition] was when a zoomed strip left, whose own list stood elsewhere (#1325). */
    private var parkedView: KiteScrollPosition? = null

    /** Remembers the position of a viewer that is not attached. */
    internal fun park(page: Int, leadingPage: Int? = null, offsetPx: Int = 0, slotLength: Int = 0, view: KiteScrollPosition? = null) {
        parkedView = view
        parkedReveal = null
        pendingPage = page
        pendingLeadingPage = leadingPage
        pendingScrollOffset = offsetPx
        parkedSlotLength = slotLength
    }

    /**
     * The axis of the continuous strip this state was last shown in. A strip on the other axis
     * converts the scroll offset by the two lengths of the leading slot (#352).
     */
    internal var stripOrientation: androidx.compose.foundation.gestures.Orientation? = null

    /** The continuous strip's cross axis in px less its padding, or 0 when no strip shows. */
    internal var stripCrossPx: Int = 0

    /** Where the strip's cross axis starts in the view, past the padding on its left or its top. */
    internal var stripCrossStartPx: Int = 0

    /** The strip's padding across the view and down it, both sides together. */
    internal var stripPaddingPx: IntSize = IntSize.Zero

    /** The longest a continuous slot may be on the scroll axis, when the strip fits whole pages (#437). */
    internal var stripLengthLimitPx: Int = Int.MAX_VALUE

    /** The slots whose bitmap a continuous strip drew ahead (#437). Tests read it. */
    @kotlin.concurrent.Volatile
    internal var prefetchedPages: Set<Int> = emptySet()

    /** The length of the leading slot on the scroll axis when a continuous strip parked. */
    private var parkedSlotLength: Int = 0

    /**
     * Where a new continuous list for this state starts: the leading slot, and the offset into it
     * on [orientation]'s axis. A slot [crossPx] across, and no longer than [lengthLimitPx], is as
     * long as the strip will lay it out.
     */
    internal fun stripSeed(
        orientation: androidx.compose.foundation.gestures.Orientation,
        crossPx: Int,
        lengthLimitPx: Int = Int.MAX_VALUE,
    ): Pair<Int, Int> {
        val old = stripOrientation
        val at = if (old == null || old == orientation) listScrollPosition else currentScrollPosition
        val index = inStrip(slotFor(at.location))
        val oldLength = (adapter as? LazyListScrollAdapter)?.leadingSlotLength ?: parkedSlotLength
        val page = pageAt(index)
        if (old == null || old == orientation || oldLength <= 0 || crossPx <= 0 || page == null) return index to at.offsetPx
        val newLength = stripSlotLength(orientation == androidx.compose.foundation.gestures.Orientation.Vertical, kitePageAspect(page), crossPx, lengthLimitPx)
        return index to (at.offsetPx.toLong() * newLength / oldLength).toInt().coerceIn(0, newLength)
    }

    /**
     * The bounds that [setZoom], [animateZoomTo] and [resetZoom] clamp into: those of the view's
     * [KiteZoomSpec] after the layout's own rule, so a [KiteDocLayout.Continuous] strip starts at 1
     * whatever lower minimum the spec asks for (#398). Snapshot state: a zoom slider that reads it
     * recomposes when the spec or the layout changes it (#900).
     */
    public var zoomRange: ClosedFloatingPointRange<Float> by mutableStateOf(1f..8f)
        private set

    /**
     * The zoom the host asked for while no view showed this state, as it asked for it. [zoom] holds
     * it clamped into the range of the last view, or the default one, and the next view clamps it
     * into its own (#1313).
     */
    private var zoomAskedBeforeView: Float? = null

    /** The zoom a view of [range] shows this state at when it appears. */
    internal fun openingZoom(range: ClosedFloatingPointRange<Float>): Float =
        (zoomAskedBeforeView ?: zoom).coerceIn(range.start, range.endInclusive)

    /** Takes [range] from the view that shows this state, and brings the zoom into it. */
    internal fun takeZoomRange(range: ClosedFloatingPointRange<Float>) {
        zoomRange = range
        val asked = zoomAskedBeforeView
        zoomAskedBeforeView = null
        if (asked != null) applyZoom(asked, Offset.Unspecified)
        else if (zoom !in range) setZoom(zoom)
    }

    /**
     * The viewport's size in px. A change keeps the point of the page at the viewport's centre
     * where it can, and fits the pan into the new bounds, so a zoomed page never ends up outside a
     * smaller viewport, whether it shrank from a resize, a split screen or a rotation (#399). A
     * strip scrolls its list there (#1041). A view at the very start of the strip, or of a page
     * that scrolls down a pager, stays at that start.
     */
    internal var viewportSize: IntSize
        get() = viewportSizeState
        set(value) {
            // The viewer sets it from a measure, which must not follow the pan and the zoom read here.
            androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { resize(viewportSizeState, value) }
        }
    private var viewportSizeState by mutableStateOf(IntSize.Zero)

    /** Whether the parent of the view gives its width and its height no bound, as one that scrolls does (#1315). */
    private var freeWidth by mutableStateOf(false)
    private var freeHeight by mutableStateOf(false)

    /** Takes from the view's measure on which axes its parent gives a bound. */
    internal fun takeBounds(width: Boolean, height: Boolean) {
        freeWidth = !width
        freeHeight = !height
    }

    /** The bounds that a view of [size] has: [size], or [androidx.compose.ui.unit.Constraints.Infinity] on an axis with none. */
    internal fun boundsIn(size: IntSize): IntSize = IntSize(
        if (freeWidth) androidx.compose.ui.unit.Constraints.Infinity else size.width,
        if (freeHeight) androidx.compose.ui.unit.Constraints.Infinity else size.height,
    )

    /**
     * The least size of the current slot of a pager. A page shorter than the view has a slot of its
     * own size where the parent gives no bound, and once it is zoomed it needs the whole view (#1315).
     */
    internal val zoomedSlot: IntSize
        get() = if (zoom == 1f || (!freeWidth && !freeHeight)) IntSize.Zero
        else IntSize(if (freeWidth) viewportSize.width else 0, if (freeHeight) viewportSize.height else 0)

    private fun resize(old: IntSize, new: IntSize) {
        if (new == old) return
        val measured = old.width > 0 && old.height > 0 && new.width > 0 && new.height > 0
        when {
            !measured -> {
                viewportSizeState = new
                if (panOffset != Offset.Zero) panOffset = clampPan(panOffset, zoom)
                alignStrip()
            }
            panAxes == PanAxes.Both -> resizePager(old, new)
            else -> resizeStrip(old, new)
        }
    }

    /** Keeps the point at the centre of a pager's view from a view of [old] to one of [new] (#1310). */
    private fun resizePager(old: IntSize, new: IntSize) {
        val from = shownIn(old)
        val pan = panOffset
        val atTop = from != null && from.height > old.height && pan.y >= panBounds(old, from, zoom).let { (centred, slack) -> centred.y + slack.y } - EPSILON
        viewportSizeState = new
        val to = shownIn(new)
        if (from == null || to == null) {
            // A placeholder, whose content is the view: its pan goes with the size of a page.
            panOffset = clampPan(pan * (minOf(new.width, new.height).toFloat() / minOf(old.width, old.height)), zoom)
            return
        }
        // Content that is centred and unpanned stays so, with no rounding to move it.
        if (pan == Offset.Zero && from.height <= old.height && to.height <= new.height) return
        val point = Offset(old.width / 2f, old.height / 2f) - pan / zoom
        val at = Offset(
            to.left + (point.x - from.left) / from.width * to.width,
            to.top + (point.y - from.top) / from.height * to.height,
        )
        val wanted = (Offset(new.width / 2f, new.height / 2f) - at) * zoom
        panOffset = clampPan(if (atTop) wanted.copy(y = Float.MAX_VALUE) else wanted, zoom)
    }

    /**
     * Keeps the point at the centre of a strip's view from a view of [old] to one of [new] (#1041).
     * The list keeps its offset in pixels, but the slots it counts from change their length. The
     * geometry of the slots is still that of the old view here: a layout reports it once it is done.
     * A run of resizes keeps the place that the first one found, or every step would round it to a
     * whole pixel and take the next place from there.
     */
    private fun resizeStrip(old: IntSize, new: IntSize) {
        val vertical = panAxes == PanAxes.XOnly
        val list = adapter as? LazyListScrollAdapter
        val reader = list?.heldPage ?: currentPage
        val oldLength = (if (vertical) old.height else old.width).toFloat()
        val centre = stripPointAt(oldLength / 2f)
        val start = stripPointAt(0f)
        val places = pageGeometry.mapValues { (_, rect) -> stripRangeOf(rect, oldLength) }
        val pan = panOffset
        val run = resizeRun?.takeIf { list != null && it.list === list && (aligning === it.place || it.stood == standing(list)) }
        resizeRun = null
        viewportSizeState = new
        val aspect = pageAt(reader)?.let(::kitePageAspect) ?: 1f
        fun across(size: IntSize) = if (vertical) size.width.toFloat() else size.height * aspect
        val ratio = across(new) / across(old)
        val across = if (vertical) Offset(pan.x * ratio, 0f) else Offset(0f, pan.y * ratio)
        val held = places.entries.minByOrNull { (_, place) -> maxOf(place.start - centre, centre - place.endInclusive, 0f) }
        val slot = run?.place?.slot ?: held?.key
        val page = slot?.let(::pageAt)
        val length = held?.value?.let { it.endInclusive - it.start } ?: 0f
        if (list == null || page == null || (run == null && length <= 0f)) {
            panOffset = clampPan(pan * ratio, zoom)
            return
        }
        panOffset = clampPan(across, zoom)
        fun request(place: StripPlace, share: Float?) {
            requestInStrip(list, place, reader)
            resizeRun = ResizeRun(list, place, share)
        }
        val first = places[0]
        if (if (run != null) run.share == null else first != null && first.start >= start - 0.5f) {
            request(StripPlace(0), share = null)
            return
        }
        val crossGrew = if (vertical) new.width - old.width else new.height - old.height
        val lengthGrew = if (vertical) new.height - old.height else new.width - old.width
        val slotLength = if (stripCrossPx > 0) stripSlotLength(
            vertical, kitePageAspect(page), (stripCrossPx + crossGrew).coerceAtLeast(1),
            if (stripLengthLimitPx == Int.MAX_VALUE) Int.MAX_VALUE else (stripLengthLimitPx + lengthGrew).coerceAtLeast(1),
        ).toFloat() else length * ratio
        val share = run?.share ?: ((centre - held!!.value.start) / length).coerceIn(0f, 1f)
        val newLength = (if (vertical) new.height else new.width).toFloat()
        request(StripPlace(slot, within = share * slotLength, at = newLength / 2f, slotLength = slotLength, onlyIfScrolls = true), share)
    }

    /**
     * The place that a resize keeps at the centre of the strip: [share] of the way through the slot
     * of [place], or the start of the strip when it is null. The next resize keeps it too while the
     * view stands as the last one left it (#1041).
     */
    private class ResizeRun(val list: LazyListScrollAdapter, val place: StripPlace, val share: Float?) {
        /** How the view stood once [place] was in it, see [standing], or null before that. */
        var stood: List<Any>? = null
    }

    private var resizeRun: ResizeRun? = null

    /** Where the strip stands: it is another value once the reader scrolls, pans or zooms. */
    private fun standing(list: LazyListScrollAdapter): List<Any> = listOf(list.standing, panOffset, zoom)

    /* ── places in a strip ─────────────────────────────────────────────── */

    /**
     * A place to bring into a strip's view: the point [within] list px past the leading edge of
     * [slot], at [at] viewport px past the leading edge of the view, or past the strip's leading
     * padding when it is null. The list scrolls there, and at an end of the strip, where a zoomed
     * list cannot scroll far enough, the pan does the rest (#1325).
     */
    private class StripPlace(
        val slot: Int,
        val within: Float = 0f,
        val at: Float? = null,
        /** The length that the slot will have, or 0 when the list lays it out so already. */
        val slotLength: Float = 0f,
        /** Leaves the pan alone in a strip that is shorter than the view. */
        val onlyIfScrolls: Boolean = false,
    ) {
        /** Whether [slot] is the current page once it shows here. One scrolled past its start may have left the next to be it. */
        val staysCurrent: Boolean get() = at != null || within <= 0f
    }

    /** The place that the next measure of the list brings into view, see [alignStrip]. */
    private var aligning: StripPlace? = null

    /** How many more measures [aligning] waits for its slot to get its length. */
    private var alignTries = 0

    /** The pan along the scroll axis of a strip, positive toward its end's side of the view, whichever way it runs. */
    private val panOnStrip: Float
        get() = if (panAxes == PanAxes.XOnly) panOffset.y else if (stripAdvancesLeft) -panOffset.x else panOffset.x

    /** The point of the list, in its px from the leading edge of its viewport, that shows [at] viewport px past the leading edge of the view. */
    private fun stripPointAt(at: Float): Float {
        val centre = (if (panAxes == PanAxes.XOnly) viewportSize.height else viewportSize.width) / 2f
        return centre + (at - centre - panOnStrip) / zoom.coerceAtLeast(EPSILON)
    }

    /** Where the list's [point] shows, the inverse of [stripPointAt]. */
    private fun shownStripPoint(point: Float): Float {
        val centre = (if (panAxes == PanAxes.XOnly) viewportSize.height else viewportSize.width) / 2f
        return centre + (point - centre) * zoom + panOnStrip
    }

    /** From where to where a slot at [rect] lies along the strip, in a list [length] px long. */
    private fun stripRangeOf(rect: Rect, length: Float): ClosedFloatingPointRange<Float> = when {
        panAxes == PanAxes.XOnly -> rect.top..rect.bottom
        stripAdvancesLeft -> length - rect.right..length - rect.left
        else -> rect.left..rect.right
    }

    /** The part of the list on screen, in its px from the leading edge of its viewport, or null for all of it. */
    internal fun stripWindow(): ClosedFloatingPointRange<Float>? {
        if (viewportSize == IntSize.Zero || (zoom == 1f && panOnStrip == 0f)) return null
        val length = (if (panAxes == PanAxes.XOnly) viewportSize.height else viewportSize.width).toFloat()
        return stripPointAt(0f)..stripPointAt(length)
    }

    /** How far past the leading edge of its slot the list scrolls to bring [place] into view at the present zoom and pan. */
    private fun listOffsetFor(list: LazyListScrollAdapter, place: StripPlace): Int {
        if (viewportSize == IntSize.Zero) return place.within.roundToInt()
        val padding = list.paddingBefore.toFloat()
        return (padding + place.within - stripPointAt(place.at ?: padding)).roundToInt()
    }

    /** How far past its place [place] shows, in viewport px, or 0 while its slot is not laid out. */
    private fun missOf(list: LazyListScrollAdapter, place: StripPlace): Float {
        val start = list.placeOf(place.slot)?.start ?: return 0f
        return shownStripPoint(start + place.within) - (place.at ?: list.paddingBefore.toFloat())
    }

    /** Moves the pan along the strip by [delta], positive toward the end's side of the view. */
    private fun panStripBy(delta: Float): Float =
        if (panAxes != PanAxes.XOnly && stripAdvancesLeft) -panAlongScrollAxis(-delta) else panAlongScrollAxis(delta)

    /**
     * Brings [place] into view at the list's next measure, in the same frame, and keeps [reader]
     * the current page while it shows.
     */
    private fun requestInStrip(list: LazyListScrollAdapter, place: StripPlace, reader: Int = place.slot) {
        aligning = place
        alignTries = ALIGN_TRIES
        list.requestPlace(place.slot, listOffsetFor(list, place), reader, holds = reader != place.slot || place.staysCurrent)
    }

    /**
     * Pans the rest of the way to the place that [requestInStrip] asked for, once the list has
     * measured. The strip calls it from its own measure, so no frame shows the view between.
     */
    internal fun alignStrip() {
        val place = aligning ?: return
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            val list = adapter as? LazyListScrollAdapter ?: return@withoutReadObservation
            if (viewportSize == IntSize.Zero) return@withoutReadObservation
            val laidOut = list.placeOf(place.slot)
            if (laidOut == null || (place.slotLength > 0f && abs(laidOut.endInclusive - laidOut.start - place.slotLength) > 1.5f)) {
                if (--alignTries <= 0) aligning = null
                return@withoutReadObservation
            }
            aligning = null
            settleStrip(list, place)
            resizeRun?.let { if (it.place === place) it.stood = standing(list) }
        }
    }

    private fun settleStrip(list: LazyListScrollAdapter, place: StripPlace) {
        if (place.onlyIfScrolls && !list.canScroll) return
        val miss = missOf(list, place)
        if (abs(miss) > 0.5f) panStripBy(-miss)
    }

    /** Scrolls the strip to [place], and leaves its slot the current page. */
    private suspend fun showInStrip(list: LazyListScrollAdapter, place: StripPlace, animate: Boolean) {
        aligning = null
        // A list that no measure has given a size yet waits for one here, and with it the view gets its own.
        if (viewportSize == IntSize.Zero) list.scrollToPageOffset(place.slot, place.within.roundToInt())
        if (animate) {
            list.animateScrollToPageOffset(place.slot, listOffsetFor(list, place))
            val miss = missOf(list, place)
            if (abs(miss) > 0.5f) panStripAnimated(-miss)
        } else {
            list.scrollToPageOffset(place.slot, listOffsetFor(list, place))
            settleStrip(list, place)
        }
        if (place.staysCurrent) list.hold(place.slot) else list.letGo()
    }

    /** [panStripBy] over some frames. Returns the distance it moved. */
    private suspend fun panStripAnimated(delta: Float): Float {
        var moved = 0f
        var asked = 0f
        animate(0f, delta) { value, _ ->
            moved += panStripBy(value - asked)
            asked = value
        }
        return moved
    }

    /**
     * Scrolls a strip by [delta] viewport px toward its end over some frames, the list first and
     * the pan at an end of the strip for the rest, and returns the distance it moved (#1325).
     */
    internal suspend fun animateStripBy(delta: Float): Float {
        val list = adapter as? LazyListScrollAdapter ?: return 0f
        val scrolled = list.animateScrollBy(delta / zoom.coerceAtLeast(EPSILON)) * zoom
        val rest = delta - scrolled
        return if (abs(rest) > 0.5f) scrolled - panStripAnimated(-rest) else scrolled
    }

    /**
     * Per-page on-screen geometry in UNTRANSFORMED viewport space (before the
     * zoom/pan `graphicsLayer`): page slots report their rects during layout
     * and remove them on dispose. [hitTest] inverts the layer transform onto
     * this space, so the map never needs to update on zoom/pan alone.
     */
    internal val pageGeometry = mutableStateMapOf<Int, Rect>()

    /**
     * True when slot [index] shows in the viewport at the current zoom and pan, by the geometry
     * its layout reported. A slot with no geometry yet counts as shown.
     */
    internal fun inZoomedView(index: Int): Boolean {
        val rect = pageGeometry[index] ?: return true
        val size = viewportSize
        if (size == IntSize.Zero || zoom <= 0f) return true
        // The viewport in content space: the zoom layer scales about the centre, then pans.
        val centre = Offset(size.width / 2f, size.height / 2f)
        val topLeft = centre + (Offset.Zero - centre - panOffset) / zoom
        val bottomRight = centre + (Offset(size.width.toFloat(), size.height.toFloat()) - centre - panOffset) / zoom
        return rect.overlaps(Rect(topLeft, bottomRight))
    }

    /**
     * The part of slot [index] that shows in the viewport at the current zoom and pan, in the
     * slot's own pixels, or null when none of it shows or its geometry is not known yet (#375).
     */
    internal fun visiblePartOf(index: Int): Rect? {
        val rect = pageGeometry[index] ?: return null
        val size = viewportSize
        if (size == IntSize.Zero || zoom <= 0f) return null
        // The viewport in content space, as in inZoomedView.
        val centre = Offset(size.width / 2f, size.height / 2f)
        val topLeft = centre + (Offset.Zero - centre - panOffset) / zoom
        val bottomRight = centre + (Offset(size.width.toFloat(), size.height.toFloat()) - centre - panOffset) / zoom
        val shown = rect.intersect(Rect(topLeft, bottomRight))
        if (shown.width <= 0f || shown.height <= 0f) return null
        return shown.translate(-rect.left, -rect.top)
    }

    /**
     * The viewport-filling content node INSIDE the zoom/pan layer, the anchor
     * page slots measure their rects against (continuous mode; paged/single
     * slots compute their letterbox rect directly from constraints).
     */
    internal var contentCoordinates: LayoutCoordinates? = null

    /** Pan axes the active layout allows (continuous mode keeps its scroll axis native). */
    internal var panAxes: PanAxes = PanAxes.Both

    /**
     * The page-bitmap LRU: outlives individual page composables, dies
     * with the state. Recreated when the render spec's budget changes.
     */
    private var bitmapCache: PageBitmapCache? = null
    private var bitmapCacheBudget = -1L

    internal fun bitmapCacheFor(budgetBytes: Long): PageBitmapCache? {
        if (budgetBytes <= 0L) {
            // A cache the host turned off lets go of the bitmaps it held (#395).
            bitmapCache = null
            bitmapCacheBudget = 0L
            return null
        }
        if (bitmapCacheBudget != budgetBytes) {
            bitmapCache = PageBitmapCache(budgetBytes)
            bitmapCacheBudget = budgetBytes
        }
        return bitmapCache
    }

    /** The rasterizers that draw this state's pages, for [dropCaches] to clear their glyph masks. */
    private val rasterizers = LinkedHashSet<KitePageRasterizer>()

    /** Registers [rasterizer] while it is in the composition. */
    @androidx.compose.runtime.Composable
    internal fun RegisterRasterizer(rasterizer: KitePageRasterizer) {
        androidx.compose.runtime.DisposableEffect(this, rasterizer) {
            rasterizers += rasterizer
            onDispose { rasterizers -= rasterizer }
        }
    }

    /** The page bitmaps the cache holds now. For tests. */
    internal val cachedBitmapCount: Int get() = bitmapCache?.size ?: 0

    /**
     * Frees the viewer's caches for a low-memory signal (#903): the page bitmaps of every page
     * that is not on screen, the images that [KiteRenderSpec.Vectorized] converted, and the glyph
     * masks of the rasterizers. The pages on screen keep their bitmaps and their deep-zoom tiles,
     * so nothing on screen flashes or draws again, and a page that comes back draws again and
     * fills the cache as before. With [document] true it also calls the document's own drop calls,
     * [io.github.yuroyami.kitepdf.PdfDocument.dropDecodedImageCache], `dropOperationCache` and
     * `dropFontCache`, for a PDF.
     *
     * ```kotlin
     * // Android: in an Activity or Application
     * override fun onTrimMemory(level: Int) { super.onTrimMemory(level); state.dropCaches() }
     * // iOS: on UIApplicationDidReceiveMemoryWarningNotification
     * state.dropCaches()
     * ```
     */
    public fun dropCaches(document: Boolean = true) {
        val onScreen = visiblePages.mapNotNullTo(HashSet<Any>()) { pageAt(it) }
        bitmapCache?.retainOnly(onScreen)
        vectorImageCache?.clear()
        for (rasterizer in rasterizers.toList()) rasterizer.glyphMasks.clear()
        if (document) {
            (this.document as? io.github.yuroyami.kitepdf.PdfDocument)?.let { pdf ->
                pdf.dropDecodedImageCache()
                pdf.dropOperationCache()
                pdf.dropFontCache()
            }
        }
    }

    /** One converted-image budget for all vector slots, including pages recycled by the strip (#371). */
    private var vectorImageCache: KiteBitmapCache<ImageBitmap>? = null
    private var vectorImageCacheBudget = 0L

    internal fun vectorImageCacheFor(budgetBytes: Long): KiteBitmapCache<ImageBitmap>? {
        if (budgetBytes <= 0L || vectorImageCacheBudget != budgetBytes) {
            vectorImageCache?.clear()
            vectorImageCache = if (budgetBytes > 0L) KiteBitmapCache(budgetBytes) else null
            vectorImageCacheBudget = budgetBytes.coerceAtLeast(0L)
        }
        return vectorImageCache
    }

    /* ── zoom ─────────────────────────────────────────────────────────────── */

    /**
     * Sets [zoom] immediately, clamped to the active [KiteZoomSpec] range. A zoom that is not a
     * finite number, such as a fit ratio of 0 / 0 taken before layout, is ignored (#338).
     *
     * @param focal viewport-space point to keep visually stationary (e.g. the
     *   pinch centroid or double-tap position). Unspecified = viewport centre.
     */
    public fun setZoom(zoom: Float, focal: Offset = Offset.Unspecified) {
        // A zoom request takes over from a zoom animation still running (#405).
        stopZoomAnimation()
        applyZoom(zoom, focal)
    }

    private fun applyZoom(zoom: Float, focal: Offset) {
        if (!zoom.isFinite()) return
        if (attachedViews == 0) zoomAskedBeforeView = zoom
        val new = zoom.coerceIn(zoomRange.start, zoomRange.endInclusive)
        val old = this.zoom
        if (new == old) return
        val stationary = focal.isSpecified && focal.x.isFinite() && focal.y.isFinite()
        panOffset = if (stationary && viewportSize != IntSize.Zero) {
            // Keep the focal point stationary: screen = centre + (content-centre)·zoom + pan
            val centre = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
            val f = focal - centre
            clampPan((panOffset - f) * (new / old) + f, new)
        } else {
            clampPan(panOffset, new)
        }
        this.zoom = new
    }

    /**
     * Animates zoom to [target] (clamped), keeping [focal] stationary throughout. A target that is
     * not finite is ignored.
     *
     * One zoom animation runs at a time. A new one takes over, and a finger on the page, [setZoom],
     * [panBy] or [resetZoom] stops it where it is (#405). This call then throws a
     * `CancellationException`, as a Compose scroll animation does when it is interrupted.
     */
    public suspend fun animateZoomTo(
        target: Float,
        focal: Offset = Offset.Unspecified,
        animationSpec: AnimationSpec<Float> = spring(),
    ): Unit = onViewerThread {
        if (!target.isFinite()) return@onViewerThread
        if (attachedViews == 0) {
            // No view to animate in: its range is not known yet, so the zoom keeps the whole of the request.
            setZoom(target, focal)
            return@onViewerThread
        }
        val clamped = target.coerceIn(zoomRange.start, zoomRange.endInclusive)
        // With no view and no frame clock there is nothing to animate on: the zoom goes to its target (#659).
        if (kotlinx.coroutines.currentCoroutineContext()[MonotonicFrameClock] == null) {
            stopZoomAnimation()
            applyZoom(clamped, focal)
            return@onViewerThread
        }
        kotlinx.coroutines.coroutineScope {
            stopZoomAnimation()
            val job = coroutineContext[kotlinx.coroutines.Job]
            zoomAnimation = job
            try {
                animate(zoom, clamped, animationSpec = animationSpec) { value, _ -> applyZoom(value, focal) }
            } finally {
                if (zoomAnimation === job) zoomAnimation = null
            }
        }
    }

    /** The zoom animation that runs now, so a finger or a zoom request can stop it. */
    private var zoomAnimation: kotlinx.coroutines.Job? = null

    private fun stopZoomAnimation() {
        zoomAnimation?.cancel()
        zoomAnimation = null
    }

    /**
     * Snaps back to fit, zoom 1, clamped into the zoom range, and recentres. A range that starts
     * below 1 lets a reader zoom out, but a page turn still shows the page at fit (#398).
     */
    public fun resetZoom() {
        stopZoomAnimation()
        zoomAskedBeforeView = null
        zoom = 1f.coerceIn(zoomRange.start, zoomRange.endInclusive)
        panOffset = Offset.Zero
    }

    /**
     * Pans by [delta] (viewport px), clamped to the zoomed content bounds.
     * Returns the portion actually consumed. The gesture layer hands the
     * remainder back to the underlying scroll container. A delta that is not
     * finite is ignored.
     */
    public fun panBy(delta: Offset): Offset {
        if (!delta.x.isFinite() || !delta.y.isFinite()) return Offset.Zero
        // A finger that pans takes over from a zoom animation still running (#405).
        stopZoomAnimation()
        val allowed = Offset(
            if (panAxes.x) delta.x else 0f,
            if (panAxes.y) delta.y else 0f,
        )
        val old = panOffset
        panOffset = clampPan(old + allowed, zoom)
        return panOffset - old
    }

    /**
     * Moves the pan along a continuous strip's scroll axis by [delta] viewport px, within the
     * zoomed strip's bounds, and returns what it moved. Only the strip's ends use it: a
     * one-finger pan leaves that axis to the list (#397).
     */
    internal fun panAlongScrollAxis(delta: Float): Float {
        if (!delta.isFinite() || delta == 0f) return 0f
        stopZoomAnimation()
        val old = panOffset
        val vertical = panAxes == PanAxes.XOnly
        panOffset = clampPan(if (vertical) Offset(old.x, old.y + delta) else Offset(old.x + delta, old.y), zoom)
        return if (vertical) panOffset.y - old.y else panOffset.x - old.x
    }

    /**
     * [offset] kept inside the pan bounds at [zoom]. The bounds follow the content, not the
     * viewport: on each axis the zoomed content may move by half of what it overflows the
     * viewport, around the pan that centres it. So a letterboxed page that still fits one axis
     * does not move on it, and never slides into empty margins (#400).
     */
    internal fun clampPan(offset: Offset, zoom: Float): Offset {
        val (centred, slack) = panRoom(zoom)
        return Offset(
            offset.x.coerceIn(centred.x - slack.x, centred.x + slack.x),
            offset.y.coerceIn(centred.y - slack.y, centred.y + slack.y),
        )
    }

    /** Per axis at [zoom]: the pan that centres the content, and how far it may move from there. */
    private fun panRoom(zoom: Float): Pair<Offset, Offset> =
        panBounds(viewportSize, panContent() ?: Rect(0f, 0f, viewportSize.width.toFloat(), viewportSize.height.toFloat()), zoom)

    /** [panRoom] for [content] in a view of [size]. */
    private fun panBounds(size: IntSize, content: Rect, zoom: Float): Pair<Offset, Offset> {
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        val centred = Offset(-zoom * (content.center.x - width / 2f), -zoom * (content.center.y - height / 2f))
        val slack = Offset(
            ((zoom * content.width - width) / 2f).coerceAtLeast(0f),
            ((zoom * content.height - height) / 2f).coerceAtLeast(0f),
        )
        return centred to slack
    }

    /**
     * What a pager shows before zoom: the union of the rectangles of its current page or spread.
     * Null in a continuous strip, whose content spans the viewport, and before the first layout.
     */
    private fun panContent(): Rect? {
        if (panAxes != PanAxes.Both) return null
        if (placeIn != null && viewportSize != IntSize.Zero) return shownIn(viewportSize)
        return pageGeometry.values.fold(null) { union: Rect?, rect -> union?.including(rect) ?: rect }
    }

    /**
     * Where a pager or a single page draws the page in a slot in a view of a given size, before the
     * zoom and the pan, or null for a placeholder. Its layout sets it. It holds for any slot and
     * size, also before the page has a layout there, where [pageGeometry] has only what is laid out.
     */
    internal var placeIn: ((slot: Int, view: IntSize) -> Rect?)? by mutableStateOf(null)

    /** The union of the pages that a pager shows at rest now, in a view of [size], or null for placeholders. */
    private fun shownIn(size: IntSize): Rect? {
        val place = placeIn ?: return null
        val slots = (adapter as? SpreadScrollAdapter)?.currentSpread ?: listOf(currentPage)
        return slots.fold(null) { union: Rect?, slot -> place(slot, size)?.let { union?.including(it) ?: it } ?: union }
    }

    private fun Rect.including(other: Rect): Rect =
        Rect(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))

    /* ── text selection ────────────────────────────────────────────── */

    /**
     * The active text selection, or null. Set by the long-press-drag gesture,
     * and by a mouse press and drag on text; observe via snapshot reads or
     * [onSelectionChange]. The viewer never touches the clipboard itself. Read
     * [KiteTextSelection.text] and copy in the app (see the sample's selection
     * actions). On a desktop, bind Ctrl or Cmd with C to that copy.
     */
    public var selection: KiteTextSelection? by mutableStateOf(null)
        internal set

    /**
     * The carets at the start and the end of [selection], each in the display space of its own page, set
     * with it. The handles sit on them in every direction of text (#406).
     */
    internal var selectionCarets: Pair<io.github.yuroyami.kitepdf.core.KiteCaret?, io.github.yuroyami.kitepdf.core.KiteCaret?>? = null
        private set

    /**
     * True while text selection owns the pointer, and while the selection it
     * produced is still on screen.
     *
     * [KiteDocView] yields to it: one-finger pan and the list/pager's own scrolling
     * are both suppressed while this is set, so a drag that began as a
     * selection never slides the page out from under the finger, and the page
     * stays put afterwards while the user acts on the selected text.
     * Two-finger pinch zoom is unaffected, and so is the mouse wheel over a
     * continuous layout (#594).
     *
     * It goes true the instant the long press fires, which is BEFORE
     * [selection] exists (the hit test and the text extraction still have to
     * run), and it stays true after the finger lifts. [clearSelection] turns it
     * off, and so does a long press that never anchored anything (an empty page
     * region), which releases the lock when that drag ends.
     */
    public var isSelectionActive: Boolean by mutableStateOf(false)
        private set

    /** True while a mouse press on text waits to become a selection, or is one: the page does not pan under it (#1369). */
    internal var mouseSelects: Boolean = false

    /** True when the last pointer to press or move over the view was a mouse, as [kitePointerKind] keeps it. */
    internal var mousePointer: Boolean by mutableStateOf(false)

    /**
     * True while a selection holds the strip's own scrolling. The hold is against a finger, whose
     * drag would slide the page from under the words. The strip never drags with a mouse, so for
     * a mouse the hold would only stop the wheel, and the page could not move until a click
     * cleared the selection (#594).
     */
    internal val selectionHoldsScroll: Boolean
        get() = isSelectionActive && !mousePointer

    /**
     * True only while the finger is still down on the long-press drag that is
     * building the selection; false the moment it lifts.
     *
     * This is the flag a selection menu should gate on. [isSelectionActive]
     * deliberately stays true after the finger lifts (it keeps the page from
     * drifting while the user acts on the words), so it cannot distinguish
     * "still choosing" from "chosen". A popup shown while this is true covers
     * the very words the finger is trying to reach; [KiteSelectionMenu] waits
     * for it to drop.
     */
    public var selectionInProgress: Boolean by mutableStateOf(false)
        private set

    /**
     * True while a thumb drag reshapes the selection. A finger held still on a thumb also
     * reaches the long-press timeout, and the long press underneath must leave it alone (#313).
     */
    internal var handleDragInProgress: Boolean = false
        private set

    /** Fires on every selection change, including clearing (null). */
    public var onSelectionChange: ((KiteTextSelection?) -> Unit)? = null

    private var selectionAllowed by mutableStateOf(true)

    /**
     * Whether text selection is offered at all, set from [KiteDocView]'s
     * `selectionEnabled`.
     *
     * Off is a hard off: the long-press gesture is not attached in the first
     * place, and the entry points below refuse as well, so nothing can produce
     * a selection. Switching it off drops a selection already on screen, which
     * also hands back the pan and scroll locks that selection was holding.
     */
    internal var selectionEnabled: Boolean
        get() = selectionAllowed
        set(value) {
            if (selectionAllowed == value) return
            selectionAllowed = value
            if (!value) clearSelection()
        }

    /**
     * The fixed end of an active drag: a page, and the flattened chars [start] to [end] on it, which
     * the selection always holds: one char, or the word of a long press (#1040). A location, not a
     * slot, so a chapter landing mid-drag does not strand it (#350).
     */
    private class SelectionAnchor(val location: KiteLocation, val start: Int, val end: Int)

    private var selectionAnchor: SelectionAnchor? = null

    /** Whole pages between the ends of the drag, so each is read once and not on every move (#1312). */
    private val wholePages = HashMap<KiteLocation, SelectedText>()

    /** A part of a selection, and how the last line of its page ends when the part goes to that end. */
    private class SelectedText(val part: KiteTextSelectionPart, val endOfPage: KiteLineEnd?)

    /** Where the pointer that drags a selection is, or null while none does, and where it took it up. */
    internal var selectionPointer: Offset? by mutableStateOf(null)
        private set
    private var selectionPointerStart: Offset? = null

    /** From the pointer to the end of the selection it drags: a thumb is held beside its caret, and a word is not. */
    internal var selectionGrab: Offset = Offset.Zero
        private set

    public fun clearSelection() {
        selectionAnchor = null
        wholePages.clear()
        selectionPointer = null
        isSelectionActive = false
        selectionInProgress = false
        handleDragInProgress = false
        selectionCarets = null
        if (selection != null) {
            selection = null
            onSelectionChange?.invoke(null)
        }
    }

    /**
     * The bounds of [selection] in viewport pixels, under the current zoom and pan, or null without
     * a selection or while none of its pages has a place on screen. It reads snapshot state, so a menu
     * placed by it follows the page as it moves (#408).
     */
    public val selectionBounds: androidx.compose.ui.geometry.Rect?
        get() {
            val sel = selection ?: return null
            var left = Float.POSITIVE_INFINITY
            var top = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            var bottom = Float.NEGATIVE_INFINITY
            for (part in sel.parts) for (quad in part.quads) {
                for ((x, y) in listOf(quad.left to quad.bottom, quad.right to quad.top)) {
                    // A pager places only its current page, and the menu goes to the part that shows there.
                    val point = displayToViewport(part.pageIndex, x, y) ?: continue
                    left = minOf(left, point.x)
                    top = minOf(top, point.y)
                    right = maxOf(right, point.x)
                    bottom = maxOf(bottom, point.y)
                }
            }
            return if (left <= right && top <= bottom) androidx.compose.ui.geometry.Rect(left, top, right, bottom) else null
        }

    /** Whether a selection that starts at [viewportOffset] has a char to start on. */
    internal fun isTextAt(viewportOffset: Offset): Boolean {
        if (!selectionEnabled) return false
        val (pageIndex, x, y) = hitTestDisplay(viewportOffset) ?: return false
        return textAt(pageIndex)?.charIndexAt(x, y) != null
    }

    /**
     * Anchors a selection at the char under [viewportOffset], or with [wholeWord], as a long press
     * does, at the word there (#1040). A press on a space or on punctuation hits no word, and
     * takes its char.
     */
    internal fun beginSelection(viewportOffset: Offset, wholeWord: Boolean = false) {
        if (!selectionEnabled) return
        selectionAnchor = null
        wholePages.clear()
        selectionPointerStart = null
        selectionGrab = Offset.Zero
        val (pageIndex, x, y) = hitTestDisplay(viewportOffset) ?: return
        // A page without text, such as a scan or a comic page, never takes the lock, so the
        // press still pans it (#408).
        val text = textAt(pageIndex)?.takeIf { it.blocks.isNotEmpty() } ?: return
        // Claim the gesture before the char lookup. A press between the words of a page with
        // text anchors nothing, and pan has to be off for the whole drag all the same.
        // `endSelectionGesture` hands the lock back if nothing anchored.
        isSelectionActive = true
        selectionInProgress = true
        val location = anchorAt(pageIndex) ?: return
        val idx = text.charIndexAt(x, y) ?: return
        val word = if (wholeWord) text.wordAt(x, y) else null
        val anchor = SelectionAnchor(location, word?.start ?: idx, word?.endInclusive ?: idx)
        selectionAnchor = anchor
        applySelection(listOf(partOf(text, pageIndex, anchor.start, anchor.end)), text, text)
    }

    /**
     * Builds [page]'s text on the raster dispatcher. A page keeps its text once built, so the
     * selection gesture then finds it ready instead of building it on the main thread (#380).
     * A failure is left to the gesture, which reads the text again and says why it cannot.
     */
    internal suspend fun prepareText(page: KitePage) {
        try {
            withContext(kitepdfRasterDispatcher()) { page.textContent() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
        }
    }

    /** The text of the page in slot [index], or null when it cannot be read: such a page acts as one without text (#334). */
    private fun textAt(index: Int): KiteStructuredText? {
        val page = pageAt(index) ?: return null
        // Its chapter would lay out here on the UI thread (#377). The page is on screen, so its
        // raster or its draw is bringing the content back; until then it acts as a page without text.
        if (!page.isContentLoaded) return null
        return try {
            page.textContent()
        } catch (failure: Throwable) {
            kiteWarn { "selection: the text of page $index cannot be read: ${failure.message}" }
            null
        }
    }

    /**
     * The pointer that drags the selection is at [viewportOffset]: extends the selection to it, and
     * keeps the point for [scrollUnderSelection].
     */
    internal fun dragSelectionTo(viewportOffset: Offset) {
        if (selectionPointerStart == null) selectionPointerStart = viewportOffset
        selectionPointer = viewportOffset
        val point = viewportOffset + selectionGrab
        // Past the edge of the view, the selection ends at the edge until the page under it moves.
        extendSelection(
            Offset(
                point.x.coerceIn(0f, (viewportSize.width - 1f).coerceAtLeast(0f)),
                point.y.coerceIn(0f, (viewportSize.height - 1f).coerceAtLeast(0f)),
            ),
        )
    }

    /**
     * Drag: extend from the anchor to the char under [viewportOffset], over the page breaks between
     * the two (#1312). Points past the pages or off any line keep the last state, and so does a
     * point more than [SELECTION_PAGES] pages away.
     */
    internal fun extendSelection(viewportOffset: Offset) {
        val anchor = selectionAnchor ?: return
        val fixed = indexOf(anchor.location)
        val (pageIndex, x, y) = hitTestDisplay(viewportOffset) ?: return
        if (fixed < 0 || abs(pageIndex - fixed) > SELECTION_PAGES) return
        val text = textAt(pageIndex) ?: return
        val idx = text.charIndexAt(x, y) ?: return
        if (pageIndex == fixed) {
            applySelection(listOf(partOf(text, fixed, minOf(anchor.start, idx), maxOf(anchor.end, idx))), text, text)
            return
        }
        val home = wholeTextOf(fixed) ?: return
        val forward = pageIndex > fixed
        val parts = ArrayList<SelectedText>()
        parts += if (forward) partOf(home, fixed, anchor.start, home.charCount - 1) else partOf(text, pageIndex, idx, text.charCount - 1)
        for (slot in minOf(fixed, pageIndex) + 1 until maxOf(fixed, pageIndex)) {
            // A chapter that is not laid out has no pages yet, and a page of pictures has no text.
            val location = locationOf(slot) ?: continue
            val whole = wholePages[location] ?: wholeTextOf(slot)?.takeIf { it.charCount > 0 }
                ?.let { partOf(it, slot, 0, it.charCount - 1) }?.also { wholePages[location] = it }
            if (whole != null) parts += if (whole.part.pageIndex == slot) whole else SelectedText(whole.part.copy(pageIndex = slot), whole.endOfPage)
        }
        parts += if (forward) partOf(text, pageIndex, 0, idx) else partOf(home, fixed, 0, anchor.end)
        applySelection(parts, if (forward) home else text, if (forward) text else home)
    }

    /**
     * The text of a page inside the selection. Such a page was on screen, so it has its text as a
     * rule; one whose chapter went out of memory since lays out again, since a copy without it would
     * lose a page of words (#1312).
     */
    private fun wholeTextOf(slot: Int): KiteStructuredText? = textAt(slot) ?: try {
        pageAt(slot)?.textContent()
    } catch (failure: Throwable) {
        kiteWarn { "selection: the text of page $slot cannot be read: ${failure.message}" }
        null
    }

    /**
     * How the pointer of a selection pulls at the edges of the view: -1 to 1 on each axis, 0 away from
     * them. A press near an edge pulls only once it goes nearer to it, so a selection that starts
     * there does not run off.
     */
    private fun selectionPull(edge: Float): Offset {
        val at = selectionPointer ?: return Offset.Zero
        val from = selectionPointerStart ?: return Offset.Zero
        if (selection == null || edge <= 0f) return Offset.Zero
        fun pull(at: Float, from: Float, length: Float): Float {
            if (length <= 0f) return 0f
            val before = minOf(edge, from - PULL_SLACK * edge, length / 4)
            val after = minOf(edge, length - from - PULL_SLACK * edge, length / 4)
            return when {
                at < before -> ((at - before) / edge).coerceIn(-1f, 0f)
                at > length - after -> ((at - length + after) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
        }
        return Offset(pull(at.x, from.x, viewportSize.width.toFloat()), pull(at.y, from.y, viewportSize.height.toFloat()))
    }

    /**
     * Brings more text under a selection drag that rests at an edge of the view (#1312): a strip
     * scrolls, a page larger than the view pans, and a pager turns its page after a moment, to the
     * next one from the bottom or from the side the pages go to. [edge] is how far in from the edge that
     * begins, in pixels, and [turn] turns the page of a pager, or null in a layout that has no turns.
     */
    internal suspend fun scrollUnderSelection(edge: Float, forwardIsLeft: Boolean, turn: (suspend (forward: Boolean) -> Unit)?) {
        androidx.compose.runtime.snapshotFlow { selectionPull(edge).let { sign(it.x).toInt() to sign(it.y).toInt() } }
            .distinctUntilChanged()
            .collectLatest { (x, y) ->
                if (x == 0 && y == 0) return@collectLatest
                backOnComposeThread()
                val forward = if (y != 0) y > 0 else (x > 0) != forwardIsLeft
                var rested = 0L
                var last = androidx.compose.runtime.withFrameNanos { it }
                while (selectionInProgress) {
                    val now = androidx.compose.runtime.withFrameNanos { it }
                    val step = ((now - last) / 1_000_000L).coerceIn(0L, 100L)
                    last = now
                    val pull = selectionPull(edge)
                    // A tenth of the full speed at the inner border of the edge, and all of it at the border of the view.
                    fun speed(pull: Float) = if (pull == 0f) 0f else -sign(pull) * (0.1f + 0.9f * abs(pull)) * edge * PULL_EDGES_PER_SECOND * step / 1000f
                    val asked = Offset(speed(pull.x), speed(pull.y))
                    val list = adapter as? LazyListScrollAdapter
                    val vertical = panAxes == PanAxes.XOnly
                    var moved = panBy(if (list == null) asked else if (vertical) asked.copy(y = 0f) else asked.copy(x = 0f))
                    if (list != null) moved += moveStrip(list, if (vertical) asked.y else asked.x).let { if (vertical) Offset(0f, it) else Offset(it, 0f) }
                    if (moved.getDistance() > EPSILON) {
                        rested = 0L
                    } else {
                        rested += step
                        if (turn != null && rested >= PULL_REST_MS) {
                            rested = 0L
                            // A pointer that leaves the edge must not stop the pager between two pages.
                            withContext(NonCancellable) { turn(forward) }
                            backOnComposeThread()
                            last = androidx.compose.runtime.withFrameNanos { it }
                        }
                    }
                    if (!selectionInProgress) break
                    // The page moved under a pointer that did not.
                    selectionPointer?.let(::dragSelectionTo)
                }
            }
    }

    /**
     * The long-press drag ended or was cancelled. A gesture that selected
     * something keeps [isSelectionActive] until [clearSelection]: the page must
     * not drift while the user reaches for a copy button. A gesture that
     * anchored nothing (long press on a margin, or on a page with no text
     * layer) gives pan and scrolling straight back.
     */
    internal fun endSelectionGesture() {
        selectionInProgress = false
        handleDragInProgress = false
        selectionPointer = null
        selectionPointerStart = null
        wholePages.clear()
        if (selection == null) isSelectionActive = false
    }

    /**
     * A finished selection's [edge] thumb was grabbed: that end now follows the
     * finger and the OTHER end becomes the fixed anchor.
     *
     * From here the drag is the long-press drag, character for character:
     * [extendSelection] keeps running the hit test, and because it orders the
     * two indices, hauling one thumb past the other swaps the ends instead of
     * collapsing the selection. A no-op when nothing is selected.
     */
    internal fun beginHandleDrag(edge: KiteSelectionHandleEdge, grab: Offset = Offset.Zero) {
        if (!selectionEnabled) return
        val parts = selection?.parts ?: return
        val fixed = if (edge == KiteSelectionHandleEdge.Start) parts.last() else parts.first()
        val location = fixed.location ?: anchorAt(fixed.pageIndex) ?: return
        val char = if (edge == KiteSelectionHandleEdge.Start) fixed.end else fixed.start
        selectionAnchor = SelectionAnchor(location, char, char)
        selectionPointerStart = null
        selectionGrab = grab
        isSelectionActive = true
        selectionInProgress = true
        handleDragInProgress = true
    }

    /**
     * Where the [edge] thumb of the active selection sits, in viewport pixels,
     * or null when nothing is selected (or the page has no geometry yet).
     *
     * The point is at the caret of that end, halfway across its line and a
     * quarter of a char inside the selection, rather than on whatever a
     * [KiteSelectionHandlePainter] drew around it. That keeps the grab target
     * the same for every painter and every direction of text, and it doubles
     * as the text position a drag maps back to, so grabbing a thumb never
     * nudges the selection by itself (#406).
     */
    internal fun handlePoint(edge: KiteSelectionHandleEdge): Offset? {
        val sel = selection ?: return null
        val caret = (if (edge == KiteSelectionHandleEdge.Start) selectionCarets?.first else selectionCarets?.second) ?: return null
        // A quarter of the char inside its caret: the boundary itself belongs to the char next to
        // it too, and a still grab there would add that char to the selection.
        val along = caret.position + (caret.inside - caret.position) * 0.25
        val across = (caret.from + caret.to) / 2.0
        val page = (if (edge == KiteSelectionHandleEdge.Start) sel.parts.first() else sel.parts.last()).pageIndex
        return if (caret.vertical) displayToViewport(page, across, along) else displayToViewport(page, along, across)
    }

    /**
     * Which thumb a press at [viewportOffset] grabs, or null for a press that
     * misses both by more than [radiusPx]. The nearer thumb wins a tie, which
     * matters on a one-word selection where the two overlap.
     */
    internal fun handleAt(viewportOffset: Offset, radiusPx: Float): KiteSelectionHandleEdge? {
        var best: KiteSelectionHandleEdge? = null
        var bestDistance = radiusPx
        for (edge in KiteSelectionHandleEdge.entries) {
            val point = handlePoint(edge) ?: continue
            val distance = (point - viewportOffset).getDistance()
            if (distance <= bestDistance) {
                bestDistance = distance
                best = edge
            }
        }
        return best
    }

    /** The chars [start] to [end] of [text], the text of the page in [slot]. */
    private fun partOf(text: KiteStructuredText, slot: Int, start: Int, end: Int): SelectedText = SelectedText(
        KiteTextSelectionPart(
            pageIndex = slot,
            start = start,
            end = end,
            // As a reader copies it: a wrapped paragraph is one line, a hyphenated word whole (#438).
            text = text.copyText(start, end),
            quads = text.quadsFor(start, end),
            location = locationOf(slot),
        ),
        if (end >= text.charCount - 1) text.blocks.lastOrNull()?.lines?.lastOrNull()?.end else null,
    )

    /** Shows [selected], the selection in reading order, whose first page has the text [first] and whose last has [last]. */
    private fun applySelection(selected: List<SelectedText>, first: KiteStructuredText, last: KiteStructuredText) {
        val parts = selected.map { it.part }
        val shown = selection?.parts
        if (shown != null && shown.size == parts.size && shown.indices.all { shown[it].start == parts[it].start && shown[it].end == parts[it].end && shown[it].pageIndex == parts[it].pageIndex }) return
        val head = parts.first()
        selectionCarets = first.caretAt(head.start, after = false) to last.caretAt(parts.last().end, after = true)
        val sel = KiteTextSelection(head.pageIndex, head.start, head.end, joinedText(selected), head.quads, head.location, parts)
        selection = sel
        onSelectionChange?.invoke(sel)
    }

    /** The text of [selected], where the line that a page ends with joins the next page as it joins the next line of its paragraph (#1312). */
    private fun joinedText(selected: List<SelectedText>): String {
        if (selected.size == 1) return selected[0].part.text
        return buildString(selected.sumOf { it.part.text.length + 1 }) {
            for ((i, piece) in selected.withIndex()) {
                append(piece.part.text)
                if (i < selected.lastIndex) when (piece.endOfPage) {
                    KiteLineEnd.SPACE -> append(' ')
                    KiteLineEnd.HYPHEN, KiteLineEnd.NONE -> Unit
                    else -> append('\n')
                }
            }
        }
    }

    /* ── hit testing ──────────────────────────────────────────────────────── */

    /**
     * [hitTestDisplay] run backwards: a display-space point on [pageIndex] to
     * the viewport pixel it is painted at. Null when that page has no laid-out
     * geometry.
     */
    internal fun displayToViewport(pageIndex: Int, x: Double, y: Double): Offset? {
        if (viewportSize == IntSize.Zero || zoom <= 0f) return null
        val rect = pageGeometry[pageIndex] ?: return null
        val page = pageAt(pageIndex) ?: return null
        if (rect.width <= 0f || rect.height <= 0f || page.displayWidth <= 0.0 || page.displayHeight <= 0.0) return null
        val content = Offset(
            rect.left + (x / page.displayWidth).toFloat() * rect.width,
            rect.top + (y / page.displayHeight).toFloat() * rect.height,
        )
        val centre = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
        return centre + (content - centre) * zoom + panOffset
    }

    /**
     * [hitTestDisplay] run backwards for a rectangle: [rect], in the display space of the page
     * [pageIndex], to the viewport pixels it is painted at under the current zoom and pan. Null
     * while that page has no place in the layout: a paged layout places only its current page.
     *
     * It reads snapshot state, so an element placed with it in the viewer's `overlay` follows
     * the page as it scrolls and zooms, and keeps its own size. To draw at the page's scale
     * instead, use the viewer's `pageOverlay` (#30).
     */
    public fun displayRectToViewport(pageIndex: Int, rect: KiteRectangle): Rect? {
        val corner = displayToViewport(pageIndex, minOf(rect.left, rect.right), minOf(rect.bottom, rect.top)) ?: return null
        val opposite = displayToViewport(pageIndex, maxOf(rect.left, rect.right), maxOf(rect.bottom, rect.top)) ?: return null
        return Rect(corner, opposite)
    }

    /**
     * [hitTest] run backwards for a rectangle: [rect], in the page space of the page [pageIndex],
     * such as the rectangle of a PDF annotation, to the viewport pixels it is painted at. Null
     * while that page has no place in the layout. See [displayRectToViewport].
     */
    public fun pageRectToViewport(pageIndex: Int, rect: KiteRectangle): Rect? {
        val page = pageAt(pageIndex) ?: return null
        return displayRectToViewport(pageIndex, page.pageToDisplay(rect))
    }

    /**
     * Maps a viewport point to the page under it, in the page's display space: points from the
     * top-left corner of the page as it is shown, y down, with its rotation applied, whatever
     * the format. Null when the point lands on background or spacing.
     *
     * Search hits, [highlights] and the geometry of
     * [io.github.yuroyami.kitepdf.core.KiteStructuredText] use this space, so a point from here
     * can mark the page where the reader tapped. [hitTest] gives the page's own space instead
     * (#432).
     */
    public fun hitTestDisplay(viewportOffset: Offset): KitePageHit? {
        if (viewportSize == IntSize.Zero || zoom <= 0f) return null
        val centre = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
        val content = centre + (viewportOffset - centre - panOffset) / zoom
        for ((index, rect) in pageGeometry) {
            if (rect.width <= 0f || rect.height <= 0f || !rect.contains(content)) continue
            val page = pageAt(index) ?: continue
            return KitePageHit(
                index,
                (content.x - rect.left) / rect.width * page.displayWidth,
                (content.y - rect.top) / rect.height * page.displayHeight,
                locationOf(index),
            )
        }
        return null
    }

    /**
     * Maps a viewport point (the space gesture callbacks like `onTap` report
     * in) to the page under it, or null when it lands on background/spacing.
     *
     * Inverts the zoom/pan layer first (the layer scales around the viewport
     * centre, then translates by [panOffset], the same math [setZoom]'s focal
     * logic composes), locates the page slot from the geometry the layout
     * reported, then maps display-space points through the inverse of
     * [KitePage.displayToDeviceBase] into page space: PDF pages get user
     * space (y-up, rotation unfolded), EPUB pages their document space. To
     * mark the page where the reader tapped, use [hitTestDisplay].
     */
    public fun hitTest(viewportOffset: Offset): KitePageHit? {
        val (index, devX, devY) = hitTestDisplay(viewportOffset) ?: return null
        val page = pageAt(index) ?: return null
        val inv = page.displayToDeviceBase().invert() ?: return null
        val (x, y) = inv.transformPoint(devX, devY)
        return KitePageHit(index, x, y, locationOf(index))
    }

    /**
     * The topmost app-owned highlight under a viewport tap, or null on unmarked paper.
     * Uses the same display-space geometry as painting, including page rotation, zoom and pan.
     * Search results are intentionally excluded: only [highlights] belong to the host's marks.
     */
    public fun highlightAt(viewportOffset: Offset): KiteHighlight? {
        val (page, x, y) = hitTestDisplay(viewportOffset) ?: return null
        return highlightsByPage[page].orEmpty().asReversed().firstOrNull { highlight ->
            highlight.hit.quads.any { quad ->
                val rect = quad.normalized()
                x >= rect.left && x <= rect.right && y >= rect.bottom && y <= rect.top
            }
        }
    }

    /* ── navigation ───────────────────────────────────────────────────────── */

    /** The composition's thread of the viewer that shows this state, and a context that runs there. */
    private class ViewerThread(val marker: Any, val context: CoroutineContext)

    @kotlin.concurrent.Volatile
    private var viewerThread: ViewerThread? = null

    /**
     * Makes the calling thread this state's viewer thread until the caller is cancelled. The
     * viewer that shows this state calls it from an effect, which starts on the composition's
     * thread.
     */
    internal suspend fun attachViewerThread() {
        val context = kotlinx.coroutines.currentCoroutineContext()
        val viewer = ViewerThread(
            currentThreadMarker(),
            (context[ContinuationInterceptor] ?: EmptyCoroutineContext) + (context[MonotonicFrameClock] ?: EmptyCoroutineContext),
        )
        viewerThread = viewer
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            if (viewerThread === viewer) viewerThread = null
        }
    }

    /**
     * Runs [block] on the thread of the viewer that shows this state, with the viewer's frame
     * clock, so a host may call the suspend API from any thread (#429). On that thread it runs in
     * place. With no viewer it runs in place too, and a navigation waits for the viewer.
     */
    private suspend fun <T> onViewerThread(block: suspend () -> T): T {
        val viewer = viewerThread
        if (viewer == null) return block()
        if (currentThreadMarker() == viewer.marker) {
            // A coroutine on the viewer's thread that no composition started, as in viewModelScope,
            // lifecycleScope, a Swing scope or MainScope(), has no frame clock, and an animation
            // would throw for want of one (#659). It takes the viewer's, and stays on its thread.
            val clock = viewer.context[MonotonicFrameClock]
            if (clock == null || kotlinx.coroutines.currentCoroutineContext()[MonotonicFrameClock] != null) return block()
            return withContext(clock) { block() }
        }
        return withContext(viewer.context) {
            backOnComposeThread()
            block()
        }
    }

    /** Jumps to [slot] without animation. Slots include chapter placeholders. */
    public suspend fun scrollToSlot(slot: Int): Unit = scrollToPage(slot)

    /** Animates to [slot]. Slots include chapter placeholders. */
    public suspend fun animateScrollToSlot(slot: Int): Unit = animateScrollToPage(slot)

    /** Jumps to slot [page] (coerced into range) without animation. See [scrollToSlot]. */
    public suspend fun scrollToPage(page: Int): Unit = onViewerThread {
        navigations++
        turnTo(page, animate = false)
    }

    /** Shows slot [page], coerced into range, and completes the change of page with its reset of the pan and the zoom. */
    private suspend fun turnTo(page: Int, animate: Boolean) {
        val target = page.coerceIn(0, (itemCount - 1).coerceAtLeast(0))
        leaveSelectionFor(target)
        park(target)
        when (val scroll = adapter) {
            null -> Unit
            is LazyListScrollAdapter -> showInStrip(scroll, StripPlace(target), animate)
            else -> {
                if (animate) scroll.animateScrollToPage(target) else scroll.scrollToPage(target)
                scroll.landedSlot?.let(::land)
            }
        }
    }

    /** The page or the spread that a pager landed on last, by its first page. */
    private var landedOn: KiteLocation? = null

    /** Whether another page starts at fit again: [KiteZoomSpec.resetZoomOnPageChange] of the view. */
    internal var resetsZoomOnTurn: Boolean = true

    /** Notes where a pager appears, which is not a change of page: a zoom the host set before stays (#403). */
    internal fun appearOn(slot: Int) {
        landedOn = anchorAt(slot)
    }

    /**
     * Takes the landing of a pager on [slot]: another page recentres the pan and, per spec, the zoom.
     * It is compared by location and not by slot, because a chapter that lands moves the slot while
     * the reader stays on the same content, and that must not cost them their zoom. A navigation
     * calls it before it returns, so a zoom that the host sets next stays (#1324), and the pager
     * calls it for a swipe.
     */
    internal fun land(slot: Int) {
        val location = anchorAt(slot)
        if (location != landedOn) {
            landedOn = location
            panOffset = Offset.Zero
            if (resetsZoomOnTurn) resetZoom()
        }
        // A link to a place on the page shows that place at the top, as far as the pan goes (#433).
        takeLandingPan()?.let { panOffset = it }
    }

    /** Animates to slot [page] (coerced into range). */
    public suspend fun animateScrollToPage(page: Int): Unit = onViewerThread {
        navigations++
        turnTo(page, animate = true)
    }

    /**
     * Brings the display-space height [y] of the page in [slot] to the top of the viewport, at the
     * reader's zoom and pan, as a link to a place on a page asks (#433). A vertical strip scrolls
     * there. A horizontal strip turns to the page and pans across it, and a pager does the same
     * once it lands. The view goes as far as the page lets it. Without [y] it turns to the page.
     * [animate] false jumps there.
     */
    internal suspend fun scrollToPagePoint(slot: Int, y: Double?, animate: Boolean = true): Unit = onViewerThread {
        val page = if (y == null) null else awaitPageAt(slot)
        suspend fun toPage() = if (animate) animateScrollToPage(slot) else scrollToPage(slot)
        if (y == null || !y.isFinite() || page == null || page.displayHeight <= 0.0) {
            toPage()
            return@onViewerThread
        }
        val continuous = adapter as? LazyListScrollAdapter
        if (continuous == null) {
            // A pager recentres the pan when it lands on another page, so the landing pans then.
            if (pageGeometry.containsKey(slot) && adapter?.isScrollInProgress != true) {
                panToShowAtTop(slot, y)?.let { panOffset = it }
            } else {
                landing = slot to y
                toPage()
            }
            return@onViewerThread
        }
        if (stripOrientation == androidx.compose.foundation.gestures.Orientation.Horizontal) {
            toPage()
            panToShowAtTop(slot, y)?.let { panOffset = it }
            return@onViewerThread
        }
        // With fit PAGE a slot can be shorter than its page across the strip gives, so its length
        // comes from the strip's own cross axis (#437).
        val length = if (stripLengthLimitPx < Int.MAX_VALUE && stripCrossPx > 0) {
            stripSlotLength(vertical = true, aspect = kitePageAspect(page), cross = stripCrossPx, lengthLimitPx = stripLengthLimitPx)
        } else {
            continuous.verticalSlotLength(kitePageAspect(page)) { pageAt(it)?.let(::kitePageAspect) }
        }
        if (length == null) {
            toPage()
            return@onViewerThread
        }
        leaveSelectionFor(slot)
        val within = ((y / page.displayHeight).coerceIn(0.0, 1.0) * length).toFloat()
        park(slot, offsetPx = within.roundToInt())
        showInStrip(continuous, StripPlace(slot, within), animate)
    }

    /** A height on a page that a link asks a pager to show at the top once it lands there (#433). */
    private var landing: Pair<Int, Double>? = null

    /**
     * The pan that shows the height a link asked for, now that the pager landed, or null. The
     * request is spent either way, so no later landing uses it.
     */
    internal fun takeLandingPan(): Offset? {
        val (slot, y) = landing ?: return null
        landing = null
        return panToShowAtTop(slot, y)
    }

    /**
     * The pan that brings the display-space height [y] of the page in [slot] to the top of the
     * viewport at the present zoom, inside the pan bounds, or null before the page has a place.
     */
    private fun panToShowAtTop(slot: Int, y: Double): Offset? {
        // Where the pager will draw the page: just after a jump it has not drawn it there yet.
        val rect = placeIn?.invoke(slot, viewportSize) ?: pageGeometry[slot] ?: return null
        val page = pageAt(slot) ?: return null
        if (page.displayHeight <= 0.0 || viewportSize == IntSize.Zero) return null
        val centre = viewportSize.height / 2f
        val at = rect.top + (y / page.displayHeight).coerceIn(0.0, 1.0).toFloat() * rect.height
        // A content point shows at centre + (point - centre) * zoom + pan, as hitTestDisplay inverts.
        return clampPan(Offset(panOffset.x, -(centre + (at - centre) * zoom)), zoom)
    }

    /**
     * Drops a selection on another slot than [slot]. A selection holds the scroll and the pan
     * while the reader acts on its words, so one left behind by a navigation would lock the page
     * the reader went to, and the selection menu would offer words they cannot see (#407).
     */
    private fun leaveSelectionFor(slot: Int) {
        val selected = selection
        // A drag that turns the page goes on with its selection there (#1312).
        if (selected != null && !selectionInProgress && selected.parts.none { it.pageIndex == slot }) clearSelection()
    }

    /**
     * The location a programmatic navigation is flying toward, or null. A
     * publication that lands mid-flight corrects toward this instead of the
     * pager's transient raw slot, so navigation wins the race by design.
     */
    internal var navigationTarget: KiteLocation? = null

    /**
     * Jumps to [location], laying out its chapter first if needed.
     *
     * Prefer this over [scrollToPage] on a reflowable book: a location is exact
     * whatever has been laid out so far, while a page number is not. A location
     * that does not exist (stale bookmark, empty or out-of-range chapter)
     * goes to the nearest real slot and still counts as done: the last page of
     * its chapter when the page is past the chapter's end, else the next slot in
     * reading order.
     */
    public suspend fun scrollTo(location: KiteLocation, animate: Boolean = false): Unit = onViewerThread {
        scrollToLocation(location, animate, 0)
    }

    private suspend fun scrollToLocation(location: KiteLocation, animate: Boolean, offsetPx: Int) {
        navigationTarget = location
        try {
            prepareFor(location)
            val index = navigableSlot(location)
            val continuous = adapter as? LazyListScrollAdapter
            if (!animate && continuous != null) {
                leaveSelectionFor(index)
                park(index, offsetPx = offsetPx)
                showInStrip(continuous, StripPlace(index, within = offsetPx.toFloat()), animate = false)
            } else {
                if (animate) survivingPublication(location, index) { slot, move -> if (move) animateScrollToPage(slot) else scrollToPage(slot) } else scrollToPage(index)
                if (adapter == null) pendingScrollOffset = offsetPx
            }
        } finally {
            navigationTarget = null
        }
    }

    /**
     * Lets [go] animate to [index], the slot of [location], as one navigation. A chapter that lands
     * meanwhile publishes a new strip, and its correction snaps the container, which interrupts the
     * animation with a cancellation that is not the caller's. The turn then goes on against the new
     * strip, so a page turn while a book still lays out is not lost (#629). After some
     * interruptions [go] is asked to jump, with false.
     */
    private suspend fun survivingPublication(location: KiteLocation, index: Int, go: suspend (slot: Int, animate: Boolean) -> Unit) {
        var slot = index
        repeat(INTERRUPTED_TURN_TRIES) {
            val corrections = publicationCorrections
            val mine = navigations + 1
            try {
                go(slot, true)
                return
            } catch (interrupted: CancellationException) {
                // The caller's own cancellation goes on up, and so does an interruption by a newer
                // navigation: only a publication's correction makes the turn go on.
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (navigations != mine || publicationCorrections == corrections) throw interrupted
                backOnComposeThread()
                slot = navigableSlot(location)
            }
        }
        go(slot, false)
    }

    /**
     * The slot for [location], or the nearest real one when it has none: the last page of its
     * chapter for a page past the end, else the next slot in reading order (#347).
     */
    private fun navigableSlot(location: KiteLocation): Int {
        val exact = indexOf(location)
        if (exact >= 0) return exact
        val chapter = location.chapter
        if (chapter < document.chapterCount && document.isChapterReady(chapter)) {
            val last = document.pageCountIn(chapter) - 1
            if (last >= 0 && location.page > last) return slotFor(KiteLocation(chapter, last))
        }
        return slotAtOrAfter(location)
    }

    /**
     * Restores a page and scroll offset. Continuous layouts apply [position]'s
     * offset on their scroll axis; the other layouts navigate to its page.
     * Calls before composition are retained for the initial list measurement.
     */
    public suspend fun scrollTo(position: KiteScrollPosition): Unit = onViewerThread {
        scrollToLocation(position.location, animate = false, offsetPx = position.offsetPx)
    }

    /**
     * Brings [hit] into view: a search hit, or the [KiteHighlight.hit] of a highlight (#1311). The
     * view moves as little as it takes to show all of the hit with a small margin, along and across
     * the pages, at the present zoom, and not at all while the hit shows. A hit on another page of a
     * pager turns to it first, which resets the zoom as any turn does
     * ([KiteZoomSpec.resetZoomOnPageChange]). A hit larger than the view shows from its start.
     */
    public suspend fun scrollTo(hit: KiteSearchHit, animate: Boolean = false): Unit = onViewerThread {
        val location = hit.location ?: hit.pageIndex.takeIf { it >= 0 }?.let { document.locationOf(it) } ?: return@onViewerThread
        val quads = hit.quads.map { it.normalized() }
        if (quads.isEmpty()) scrollToLocation(location, animate, 0)
        else reveal(
            location,
            KiteRectangle(quads.minOf { it.left }, quads.minOf { it.bottom }, quads.maxOf { it.right }, quads.maxOf { it.top }),
            animate,
        )
    }

    /**
     * Brings [rect] of the page at [location] into view, as [scrollTo] does a search hit (#1311).
     * [rect] is in the page's display space, as the quads of a hit and the rectangles of
     * [displayRectToViewport] are.
     */
    public suspend fun scrollTo(location: KiteLocation, rect: KiteRectangle, animate: Boolean = false): Unit = onViewerThread {
        reveal(location, rect.normalized(), animate)
    }

    private suspend fun reveal(location: KiteLocation, rect: KiteRectangle, animate: Boolean, fromPageTop: Boolean = false) {
        navigationTarget = location
        try {
            prepareFor(location)
            val slot = navigableSlot(location)
            val page = pageAt(slot)
            if (page == null || locationOf(slot) != location || !rect.left.isFinite() || !rect.top.isFinite() || !rect.right.isFinite() || !rect.bottom.isFinite()) {
                scrollToLocation(location, animate, 0)
                return
            }
            // The rectangle as shares of the page, which hold at any size.
            val width = page.displayWidth.coerceAtLeast(1.0)
            val height = page.displayHeight.coerceAtLeast(1.0)
            val part = Rect(
                (rect.left / width).coerceIn(0.0, 1.0).toFloat(), (rect.bottom / height).coerceIn(0.0, 1.0).toFloat(),
                (rect.right / width).coerceIn(0.0, 1.0).toFloat(), (rect.top / height).coerceIn(0.0, 1.0).toFloat(),
            )
            if (adapter == null || viewportSize == IntSize.Zero) {
                // No view has measured the page yet. One that is about to does so here.
                scrollToPage(slot)
                if (adapter == null || viewportSize == IntSize.Zero) {
                    parkedReveal = ParkedReveal(location, part)
                    return
                }
            }
            suspend fun show(slot: Int, move: Boolean) {
                navigations++
                val list = adapter as? LazyListScrollAdapter
                if (list != null) revealInStrip(list, slot, part, move, fromPageTop) else revealInPager(slot, part, move)
            }
            if (animate) survivingPublication(location, slot, ::show) else show(slot, false)
        } finally {
            navigationTarget = null
        }
    }

    /** A part of the page at [location] that a navigation asked for before a view showed the document (#1311). */
    private class ParkedReveal(val location: KiteLocation, val part: Rect)

    private var parkedReveal: ParkedReveal? = null

    /**
     * Brings the part of a page that a navigation asked for before there was a view into the view
     * that shows the page now. The view calls it from its measure, before the pages have theirs, so
     * the first frame shows it.
     */
    internal fun revealParked() {
        val parked = parkedReveal ?: return
        if (adapter == null || viewportSize == IntSize.Zero) return
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            val slot = slotOf(parked.location)
            val list = adapter as? LazyListScrollAdapter
            // The strip has its padding and its direction here, and takes the part from its own measure.
            parkedReveal = null
            when {
                slot == null -> Unit
                list != null -> {
                    val view = viewportSize
                    val vertical = panAxes == PanAxes.XOnly
                    val cross = if (vertical) view.width - stripPaddingPx.width else view.height - stripPaddingPx.height
                    val limit = if (stripLengthLimitPx == Int.MAX_VALUE) Int.MAX_VALUE
                    else (if (vertical) view.height - stripPaddingPx.height else view.width - stripPaddingPx.width).coerceAtLeast(1)
                    val to = stripRevealOf(list, slot, parked.part, cross, limit, fromPageTop = true) ?: return@withoutReadObservation
                    panOffset = clampPan(panOffset + to.pan, zoom)
                    to.place?.let { requestInStrip(list, it) }
                }
                slot in ((adapter as? SpreadScrollAdapter)?.currentSpread ?: listOf(currentPage)) ->
                    pagerRevealOf(slot, parked.part)?.let { panOffset = clampPan(panOffset + it, zoom) }
            }
        }
    }

    private suspend fun revealInPager(slot: Int, part: Rect, animate: Boolean) {
        if (slot != currentPage) {
            if (!canNavigate) return
            turnTo(slot, animate)
        }
        panTo(clampPan(panOffset + (pagerRevealOf(slot, part) ?: return), zoom), animate)
    }

    /** How far the pan of a pager moves to show [part] of the page in [slot], or null before the page has a place. */
    private fun pagerRevealOf(slot: Int, part: Rect): Offset? {
        val place = placeIn?.invoke(slot, viewportSize) ?: pageGeometry[slot] ?: return null
        val centre = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
        fun shown(x: Float, y: Float) = centre + (Offset(place.left + x * place.width, place.top + y * place.height) - centre) * zoom + panOffset
        val from = shown(part.left, part.top)
        val to = shown(part.right, part.bottom)
        return Offset(
            moveToShow(from.x, to.x, 0f, viewportSize.width.toFloat()),
            moveToShow(from.y, to.y, 0f, viewportSize.height.toFloat()),
        )
    }

    private suspend fun revealInStrip(list: LazyListScrollAdapter, slot: Int, part: Rect, animate: Boolean, fromPageTop: Boolean) {
        val to = stripRevealOf(list, slot, part, stripCrossPx, stripLengthLimitPx, fromPageTop)
        if (to == null) {
            turnTo(slot, animate)
            return
        }
        if (to.place != null) {
            leaveSelectionFor(slot)
            park(slot)
            showInStrip(list, to.place, animate)
        }
        panTo(clampPan(panOffset + to.pan, zoom), animate)
    }

    /** What brings a part of a page into the view of a strip: the place to scroll to, or null for none, and the pan across. */
    private class StripReveal(val place: StripPlace?, val pan: Offset)

    /**
     * What shows [part] of the page in [slot] in a strip whose slots are [cross] px across and no
     * longer than [lengthLimit], or null before the strip has a size.
     */
    private fun stripRevealOf(list: LazyListScrollAdapter, slot: Int, part: Rect, cross: Int, lengthLimit: Int, fromPageTop: Boolean): StripReveal? {
        val vertical = panAxes == PanAxes.XOnly
        val aspect = pageAt(slot)?.let(::kitePageAspect) ?: return null
        val length = if (cross > 0) stripSlotLength(vertical, aspect, cross, lengthLimit) else 0
        if (length == 0 || viewportSize == IntSize.Zero) return null
        val (from, to) = when {
            vertical -> part.top to part.bottom
            stripAdvancesLeft -> 1f - part.right to 1f - part.left
            else -> part.left to part.right
        }
        val view = (if (vertical) viewportSize.height else viewportSize.width).toFloat()
        val padding = list.paddingBefore.toFloat()
        // Where the page starts in the view: where it is, or at the edge for a page out of sight.
        val now = list.placeOf(slot)?.takeUnless { fromPageTop }?.let { shownStripPoint(it.start) }
        val start = now ?: padding
        val shownFrom = start + from * length * zoom
        val move = moveToShow(shownFrom, start + to * length * zoom, padding, view - list.paddingAfter)
        val place = if (now == null || move != 0f) StripPlace(slot, within = from * length, at = shownFrom + move) else null
        // Across the strip the page sits in the middle, and the pan moves it.
        val across = stripPageCross(vertical, aspect, cross, length)
        val first = stripCrossStartPx + (cross - across) / 2f
        val centre = (if (vertical) viewportSize.width else viewportSize.height) / 2f
        val pan = if (vertical) panOffset.x else panOffset.y
        fun shown(share: Float) = centre + (first + share * across - centre) * zoom + pan
        val (left, right) = if (vertical) part.left to part.right else part.top to part.bottom
        val aside = moveToShow(shown(left), shown(right), 0f, centre * 2f)
        return StripReveal(place, if (vertical) Offset(aside, 0f) else Offset(0f, aside))
    }

    /**
     * How far what shows [from] and [to] moves to lie inside [low]..[high] with a margin: 0 when it
     * lies there now, and to the start of the room when it is larger than that.
     */
    private fun moveToShow(from: Float, to: Float, low: Float, high: Float): Float {
        if (from >= low - 0.5f && to <= high + 0.5f) return 0f
        val margin = (high - low) * REVEAL_MARGIN
        val first = low + margin
        val last = high - margin
        val target = if (to - from > last - first) first else from.coerceIn(first, last - (to - from))
        return target - from
    }

    private suspend fun panTo(pan: Offset, animate: Boolean) {
        if ((pan - panOffset).getDistance() <= 0.5f) return
        if (!animate) {
            panBy(pan - panOffset)
            return
        }
        val from = panOffset
        var asked = from
        animate(0f, 1f) { share, _ ->
            val next = from + (pan - from) * share
            panBy(next - asked)
            asked = next
        }
    }

    /**
     * Jumps to a saved reading position, laying out only its chapter. A [KiteBookmark.Flow] shows
     * its page from the top, and scrolls on as far as it takes to show the line of its letter.
     */
    public suspend fun scrollTo(bookmark: KiteBookmark, animate: Boolean = false): Unit = onViewerThread {
        // Cover the locate window too: a publication during locate() must
        // already correct toward the bookmark's chapter, not the old slot.
        if (bookmark is KiteBookmark.Flow) {
            navigationTarget = flowTarget(bookmark)
            bookmark.fragment?.let { fragmentVisit = FragmentVisit(++fragmentVisits, bookmark.chapter, it) }
        }
        try {
            val location = locateGuarded(bookmark) ?: return@onViewerThread
            publishChapter()
            // A fragment can sit far down a page, as in a long scrolled chapter, so the view goes to its height (#505).
            val top = if (bookmark is KiteBookmark.Flow && bookmark.fragment != null) {
                withContext(kitepdfRasterDispatcher()) { runCatching { document.topOf(bookmark) }.getOrNull() }
            } else null
            val line = if (top == null && bookmark is KiteBookmark.Flow && bookmark.charOffset > 0) lineOf(bookmark, location) else null
            if (line != null) {
                reveal(location, line, animate, fromPageTop = true)
            } else if (top == null) {
                val shown = currentPage
                scrollTo(location, animate)
                // A pager that shows the page already keeps the pan, which may be far down it (#1311).
                if (bookmark is KiteBookmark.Flow && currentPage == shown && locationOf(shown) == location && adapter !is LazyListScrollAdapter) {
                    panToShowAtTop(shown, 0.0)?.let { panTo(it, animate) }
                }
            } else {
                prepareFor(location)
                scrollToPagePoint(navigableSlot(location), top, animate)
            }
        } finally {
            navigationTarget = null
        }
    }

    /** The rectangle of the letter that [bookmark] names on the page at [location], or null when the document does not say (#1311). */
    private suspend fun lineOf(bookmark: KiteBookmark.Flow, location: KiteLocation): KiteRectangle? =
        withContext(kitepdfRasterDispatcher()) {
            runCatching {
                val letter = document.textRangeOf(bookmark, bookmark.copy(charOffset = bookmark.charOffset + 1)) ?: return@runCatching null
                document.locate(letter)?.hits?.firstOrNull { it.location == location }?.quads?.firstOrNull()?.normalized()
            }.getOrNull()
        }.also { backOnComposeThread() }

    private fun flowTarget(bookmark: KiteBookmark.Flow): KiteLocation =
        KiteLocation(bookmark.chapter.coerceIn(0, (document.chapterCount - 1).coerceAtLeast(0)), 0)

    /**
     * [KiteDocument.locate] off the main thread, or null when the layout it needs failed (#331).
     * Where layout runs on the UI thread, the target chapter first lays out in slices, so neither
     * locate nor topOf lays it out in one task (#682).
     */
    private suspend fun locateGuarded(bookmark: KiteBookmark): KiteLocation? {
        if (layoutPausesForFrames && bookmark is KiteBookmark.Flow && document.chapterCount > 0) {
            if (!prepareChapterGuarded(flowTarget(bookmark).chapter)) return null
        }
        return locateNow(bookmark)
    }

    private suspend fun locateNow(bookmark: KiteBookmark): KiteLocation? = try {
        withContext(kitepdfRasterDispatcher()) { document.locate(bookmark) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        if (bookmark is KiteBookmark.Flow) onComposeThread { failedChapters += flowTarget(bookmark).chapter }
        kiteWarn { "navigation: $bookmark could not be resolved: ${failure.message ?: failure::class.simpleName}" }
        null
    }

    /** Counts the navigations that move the container, so a turn knows a newer one interrupted it (#629). */
    private var navigations = 0

    /** Counts the corrections a publication makes to the container, which interrupt an animation (#629). */
    private var publicationCorrections = 0

    /** How many [KiteDocView]s show this state now, which should be one (#656). */
    internal var attachedViews: Int = 0

    /** How many times the pages built their text and link nodes, and their field nodes, for a test (#666). */
    internal var accessNodeBuilds: Int = 0
    internal var widgetNodeBuilds: Int = 0

    /** Chapters whose layout threw. They stay placeholders, and nothing lays them out again (#331). */
    private val failedChapters = HashSet<Int>()

    /**
     * Lays [chapter] out off the main thread, unless it is ready or failed before. Returns false
     * when its layout throws: the failure is logged once and the chapter keeps its placeholder,
     * where an exception used to end the host app (#331).
     */
    internal suspend fun prepareChapterGuarded(chapter: Int): Boolean {
        if (chapter in failedChapters) return false
        if (document.isChapterReady(chapter)) return true
        return try {
            awaitRemoteLayout(chapter)
            if (layoutPausesForFrames) prepareInSlices(chapter)
            else withContext(kitepdfRasterDispatcher()) { document.prepareChapter(chapter) }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            onComposeThread { failedChapters += chapter }
            kiteWarn { "layout: chapter $chapter failed: ${failure.message ?: failure::class.simpleName}" }
            false
        }
    }

    /**
     * Waits at most [remoteWait] for the remote fonts, and the remote images whose markup gives no
     * size, that size [chapter]'s layout, when the book has a fetcher (#38). Whatever lands later
     * keeps fetching: a picture with a declared size paints once it lands, and the rest show in
     * the next document over the book, so the chapter keeps its pages. A URL that a wait gave up
     * on is not waited for again, so a stalled font delays one chapter, not each (#492).
     */
    private suspend fun awaitRemoteLayout(chapter: Int) {
        // A PDF fetches nothing, and would only make two thread hops here (#693).
        if (document is io.github.yuroyami.kitepdf.PdfDocument) return
        withContext(kitepdfRasterDispatcher()) { document.awaitLayoutResources(chapter, remoteWait) }
        backOnComposeThread()
    }

    /** How long a chapter waits for the remote resources that size its layout (#38). */
    internal var remoteWait: Duration = REMOTE_WAIT

    /**
     * True when a chapter lays out on the UI thread in slices, with a frame drawn between two. In a
     * browser layout cannot leave the UI thread, and a chapter laid out in one call stalled the
     * page for its whole layout (#389).
     */
    internal var layoutPausesForFrames: Boolean = rastersOnUiThread

    /**
     * True where the pages draw host-font text without Compose's text, off the UI thread (#131).
     * A browser draws it through Compose's text, and a test sets this false to draw as one (#595).
     */
    internal var hostTextOffMain: Boolean = hostTextAnyThread

    /** The time a slice of [prepareInSlices] may take before a frame is drawn. */
    internal var layoutSlice: Duration = LAYOUT_SLICE

    /**
     * Lays [chapter] out in steps, each a block of it or a stage such as its pages, and waits for
     * the next frame once a slice has taken [layoutSlice], so the page keeps drawing while a
     * chapter lands (#389). Outside a composition, where no frames come, it yields instead.
     */
    private suspend fun prepareInSlices(chapter: Int) {
        var slice = TimeSource.Monotonic.markNow()
        document.prepareChapter(chapter) {
            if (slice.elapsedNow() >= layoutSlice) {
                if (coroutineContext[MonotonicFrameClock] != null) withFrameNanos { } else yield()
                slice = TimeSource.Monotonic.markNow()
            }
        }
    }

    /** Publishes freshly laid-out chapters at the next frame. See [publishNow]. */
    internal suspend fun publishChapter() {
        onComposeThread { publishNow() }
    }

    /**
     * Publishes freshly laid-out chapters to the strip and keeps the reader on the same
     * content, in one block on the main thread with no suspension point in it.
     *
     * Capture, bump and correction cannot be split up. A suspension between them let the
     * composition react to the new strip first, and in an app the correction was cancelled
     * together with the loader (#343). The correction goes through the container's request
     * API, which applies at the next measure of the same frame, so no scroll in progress can
     * refuse it. It runs only where the container's own key matching would put the reader on
     * other content, so a landing the keys handle leaves a drag or a fling alone (#342).
     */
    internal fun publishNow() {
        val adapter = adapter
        val captured = adapter?.captureAnchor()
        val readerSlot = captured?.slot ?: pendingPage
        val reader = navigationTarget?.let { ReaderAnchor(it) } ?: readerAnchorAt(readerSlot)
        val keyedSlot = if (captured != null) adapter.keyedSlot else -1
        val keyed = items.getOrNull(keyedSlot)
        val parkedLeading = if (adapter == null) pendingLeadingPage?.let { readerAnchorAt(it) } else null
        val selected = selection?.let { sel -> sel to sel.parts.map { it.location ?: locationOf(it.pageIndex) } }
        val since = stripRevision

        onChapterReady()

        fun moved(anchor: ReaderAnchor) = ReaderAnchor(inDocument(anchor.location, since), anchor.onPlaceholder, anchor.fromEnd)
        selected?.let { (sel, locations) -> moveSelection(sel, locations.map { at -> at?.let { inDocument(it, since) } }) }
        val target = reader?.let { slotOf(moved(it)) } ?: return
        if (adapter == null) {
            pendingPage = target
            pendingLeadingPage = parkedLeading?.let { slotOf(moved(it)) }
            return
        }
        if (captured == null) return
        // A navigation in flight wins: its target goes to the leading edge, as the jump puts it.
        if (navigationTarget != null) {
            publicationCorrections++
            showNow(adapter, target, 0)
            return
        }
        // Where the container's own key matching puts the reader: it finds the key of its anchor
        // slot again, but only within a window around the old index.
        val keyedAfter = keyed?.let { item -> items.indexOfFirst { it.key == item.key } } ?: -1
        val keyedLands = if (adapter.followsKeys && keyedAfter >= 0 && abs(keyedAfter - keyedSlot) < KEY_REACH) keyedAfter else keyedSlot
        val readerLands = keyedLands + (readerSlot - keyedSlot)
        if (readerLands != target) {
            publicationCorrections++
            adapter.requestSlot(target, captured)
        } else {
            adapter.expectSlot(target, keyedLands)
        }
    }

    /** Publishes when a ready chapter still holds a placeholder, as it does when someone else laid it out (#341). */
    private fun publishIfStale() {
        if (items.any { it is DocItem.ChapterGap && document.isChapterReady(it.chapter) }) publishNow()
    }

    /** Keeps the selection on its words after the strip changed, and tells the host (#350). */
    private fun moveSelection(sel: KiteTextSelection, locations: List<KiteLocation?>) {
        val slots = locations.map { location -> location?.let { indexOf(it) } ?: -1 }
        when {
            slots.any { it < 0 } -> clearSelection()
            slots.indices.any { slots[it] != sel.parts[it].pageIndex } -> {
                val parts = sel.parts.mapIndexed { i, part -> part.copy(pageIndex = slots[i]) }
                val next = KiteTextSelection(slots[0], sel.start, sel.end, sel.text, sel.quads, sel.location, parts)
                selection = next
                onSelectionChange?.invoke(next)
            }
        }
    }

    /**
     * Lays out every chapter that is not ready, the one nearest the reader first, and publishes
     * each as it lands.
     *
     * One loader serves a viewer for as long as it shows this state. It asks where the reader is
     * after every chapter, so it follows them without restarting, where a restart per chapter
     * left abandoned layouts running on the pool (#378). It publishes whenever the strip is
     * behind the document, as it is when someone else laid chapters out, so no ready chapter
     * stays a placeholder (#341). A chapter whose layout fails stays a placeholder (#331).
     */
    internal suspend fun loadChapters() {
        var around = onComposeThread {
            publishIfStale()
            readerChapter()
        }
        // A chapter whose layout returned without making it ready is left to a later navigation.
        val declined = HashSet<Int>()
        while (true) {
            val next = loadOrder(document.chapterCount, around).firstOrNull {
                !document.isChapterReady(it) && it !in failedChapters && it !in declined
            } ?: break
            // Away from the reader, a layout on the UI thread waits until the view rests (#389).
            if (layoutWaitsForRest && abs(next - around) > 1 && onComposeThread { restedMotion != motion() }) {
                awaitRest()
                around = onComposeThread {
                    publishIfStale()
                    readerChapter()
                }
                continue
            }
            if (prepareChapterGuarded(next) && !document.isChapterReady(next)) declined += next
            around = onComposeThread {
                publishIfStale()
                readerChapter()
            }
        }
        onComposeThread {
            publishIfStale()
            loaderDone = true
        }
    }

    private fun readerChapter(): Int = (navigationTarget ?: currentLocation).chapter

    /**
     * True when a chapter away from the reader lays out only while the view rests. Where layout
     * runs on the UI thread, as in a browser, a layout during a scroll or a pinch stalls it (#389).
     * The reader's chapter and its neighbours lay out at once in any case.
     */
    internal var layoutWaitsForRest: Boolean = rastersOnUiThread

    /** How long the view stays still before a chapter away from the reader lays out. */
    internal var restMillis: Long = REST_MILLIS

    /** The motion of the view when it last rested, or null. */
    private var restedMotion: List<Any?>? = null

    /** What moves the view: a scroll in progress, the scroll position, the zoom and the pan. */
    private fun motion(): List<Any?> = listOf(adapter?.isScrollInProgress == true, currentScrollPosition, zoom, panOffset)

    /** Waits until the view has not moved for [restMillis], and returns on the composition's thread. */
    private suspend fun awaitRest() {
        while (true) {
            androidx.compose.runtime.snapshotFlow { adapter?.isScrollInProgress == true }.first { !it }
            val before = onComposeThread { motion() }
            delay(restMillis)
            backOnComposeThread()
            val after = onComposeThread { motion() }
            if (after == before && after[0] == false) {
                restedMotion = after
                return
            }
        }
    }

    /**
     * Resolves the saved position the state was opened with, then drops it.
     *
     * A drag before the jump lands means the reader chose where to be, so the saved position is
     * dropped rather than pulling them back later. The jump goes through the container's
     * request API, which a scroll in progress cannot refuse (#344). A cancellation before the
     * jump keeps the position, and the next attach tries again.
     */
    internal suspend fun openSavedPosition() {
        val scrollAt = openScrollAt
        val mark = openAt
        if (scrollAt == null && mark == null) return
        opening = true
        try {
            val target = when {
                userMovedWhileOpening -> null
                scrollAt != null -> scrollAt.location
                else -> {
                    if (mark is KiteBookmark.Flow) navigationTarget = flowTarget(mark)
                    locateGuarded(mark!!)
                }
            }
            if (target != null && !userMovedWhileOpening) {
                navigationTarget = target
                prepareFor(target)
            }
            onComposeThread {
                if (target != null && !userMovedWhileOpening) jumpNow(navigableSlot(target), scrollAt?.offsetPx ?: 0)
                openScrollAt = null
                openAt = null
            }
        } finally {
            navigationTarget = null
            opening = false
        }
    }

    /** True while [openSavedPosition] runs. */
    private var opening = false

    /** True once the reader dragged the viewer, which cancels a pending open (#344). */
    private var userMovedWhileOpening = false

    /** The viewer calls this when a finger starts to drag its list or pager. */
    internal fun onUserDrag() {
        userMovedWhileOpening = true
        // The reader took over: a landing no longer pulls them toward the saved position.
        if (opening) navigationTarget = null
    }

    /** Puts [slot] at the leading edge, [offsetPx] past it, at the next measure, or parks it. */
    private fun jumpNow(slot: Int, offsetPx: Int) {
        val adapter = adapter
        if (adapter == null) {
            park(slot, offsetPx = offsetPx)
            return
        }
        pendingPage = slot
        showNow(adapter, slot, offsetPx)
    }

    /** Puts [slot] at the leading edge of the view, [offsetPx] past it in a strip, at the next measure. */
    private fun showNow(adapter: KiteScrollAdapter, slot: Int, offsetPx: Int) {
        if (adapter is LazyListScrollAdapter) requestInStrip(adapter, StripPlace(slot, within = offsetPx.toFloat()))
        else adapter.requestSlot(slot, ScrollAnchor(slot))
    }

    /** Test-only: attach [adapter] as the paged adapter. */
    internal fun attachPagedForTest(adapter: KiteScrollAdapter) { this.adapter = adapter }

    /** Test-only: [slotFor] without widening its visibility story. */
    internal fun slotForTest(location: KiteLocation): Int = slotFor(location)

    /**
     * Lays out [location]'s chapter off the main thread if needed, and makes
     * sure the published strip shows it. The background loader can lay a
     * chapter out moments before its publication lands; skipping on raw
     * readiness alone would leave navigation reading a stale strip where the
     * target does not exist yet.
     */
    private suspend fun prepareFor(location: KiteLocation) {
        val chapter = location.chapter
        if (chapter !in 0 until document.chapterCount) return
        // Ready and published, as pages or, for an empty chapter, as nothing (#347).
        val published = items.none { it is DocItem.ChapterGap && it.chapter == chapter }
        if (document.isChapterReady(chapter) && published) return
        if (!prepareChapterGuarded(chapter)) return
        publishChapter()
    }

    /**
     * The next page in reading order, crossing into the following chapter and
     * laying it out when the current one runs out. Chapters with no pages are
     * skipped (#347).
     */
    public suspend fun nextPage(): Unit = onViewerThread {
        val target = locationAfter(currentLocation) ?: return@onViewerThread
        scrollTo(target, animate = true)
    }

    /** The previous page in reading order, crossing back a chapter if needed and skipping empty ones. */
    public suspend fun previousPage(): Unit = onViewerThread {
        val target = locationBefore(currentLocation) ?: return@onViewerThread
        scrollTo(target, animate = true)
    }

    /**
     * The location after [here] in reading order, or null at the end. Chapters are laid out off
     * the main thread to count their pages. One that failed or is not ready keeps its
     * placeholder, which is then the next slot.
     */
    private suspend fun locationAfter(here: KiteLocation): KiteLocation? {
        if (prepareChapterGuarded(here.chapter) && document.isChapterReady(here.chapter) &&
            here.page + 1 < document.pageCountIn(here.chapter)
        ) {
            return KiteLocation(here.chapter, here.page + 1)
        }
        for (chapter in here.chapter + 1 until document.chapterCount) {
            if (skipsChapter(chapter)) continue
            if (!prepareChapterGuarded(chapter) || !document.isChapterReady(chapter)) return KiteLocation(chapter, 0)
            if (document.pageCountIn(chapter) > 0) return KiteLocation(chapter, 0)
        }
        return null
    }

    /**
     * Whether [nextPage] and [previousPage] go past the chapters of a book that its spine leaves out
     * of the linear reading order (`linear="no"`, EPUB 3.3; #928). Off by default. A link, a table of
     * contents entry or a bookmark into such a chapter still opens it.
     */
    public var skipsNonLinearChapters: Boolean = false

    private fun skipsChapter(chapter: Int): Boolean =
        skipsNonLinearChapters && runCatching { !document.isLinear(chapter) }.getOrDefault(false)

    /** The location before [here] in reading order, or null at the start. See [locationAfter]. */
    private suspend fun locationBefore(here: KiteLocation): KiteLocation? {
        if (here.page > 0) return KiteLocation(here.chapter, here.page - 1)
        for (chapter in here.chapter - 1 downTo 0) {
            if (skipsChapter(chapter)) continue
            if (!prepareChapterGuarded(chapter) || !document.isChapterReady(chapter)) return KiteLocation(chapter, 0)
            val pages = document.pageCountIn(chapter)
            if (pages > 0) return KiteLocation(chapter, pages - 1)
        }
        return null
    }

    internal data class PanAxes(val x: Boolean, val y: Boolean) {
        companion object {
            val Both = PanAxes(x = true, y = true)
            val XOnly = PanAxes(x = true, y = false)
            val YOnly = PanAxes(x = false, y = true)
        }
    }

    /**
     * What a saved state holds: the page and scroll offset of a fixed-layout page, or a bookmark
     * in a reflowable book, which survives a change of font or page size. A chapter that is not
     * laid out yet saves its start, so saving never lays one out.
     */
    private fun savedPosition(): List<Any> {
        val at = currentScrollPosition
        val chapter = at.location.chapter
        val mark = if (document.isChapterReady(chapter)) document.bookmarkOf(at.location) else null
        return if (mark is KiteBookmark.Flow) {
            listOf(SAVED_FLOW, mark.chapter, mark.charOffset, mark.fragment ?: "")
        } else {
            listOf(SAVED_SCROLL, chapter, at.location.page, at.offsetPx)
        }
    }

    public companion object {
        private const val EPSILON = 0.001f

        /** A slot of a strip that fits whole pages gets its new length one frame after the view does. */
        private const val ALIGN_TRIES = 6

        /** The share of the view that stays free around a place that a navigation brings into view. */
        private const val REVEAL_MARGIN = 0.05f

        /** How many pages Tab looks through for the next field: a form reads ahead that far, and a long book with one form does not hold the key up. */
        private const val TAB_PAGES = 100

        /** How many slots from the start a placeholder looks through for the shape of a page. */
        private const val PLACEHOLDER_SEARCH = 32

        /** How far a selection reaches from the page it starts on, which bounds the text that one drag holds (#1312). */
        private const val SELECTION_PAGES = 200

        /** How much nearer to an edge, as a part of the edge zone, a drag that starts in the zone goes before it scrolls. */
        private const val PULL_SLACK = 0.25f

        /** The full speed under a selection drag, in edge zones a second. */
        private const val PULL_EDGES_PER_SECOND = 30f

        /** How long a selection drag rests at an edge before the page of a pager turns, and between two turns. */
        private const val PULL_REST_MS = 700L

        /**
         * How far a lazy container searches for a key it anchors on, in slots. Compose looks
         * within 100 slots of the old index (`LazyLayoutNearestRangeState`), and a landing that
         * moves the key further is corrected by hand.
         */
        private const val KEY_REACH = 90

        /** How long the view must rest before a chapter away from the reader lays out on the UI thread (#389). */
        private const val REST_MILLIS = 400L

        /** Half a frame at 60 Hz: the rest of the frame is the page's own work (#389). */
        private val LAYOUT_SLICE = 8.milliseconds

        /** A remote font or image that sizes a chapter delays its layout this long at most (#38). */
        private val REMOTE_WAIT = 2000.milliseconds

        private const val SAVED_SCROLL = 0
        private const val SAVED_FLOW = 1

        /**
         * Saves the reading position of a state for [document], so it survives a configuration
         * change and the end of the process. [rememberKiteDocViewState] uses it. The viewer's
         * scroll containers save nothing of their own, so a host that builds its own state saves
         * it with this:
         *
         * ```kotlin
         * val state = rememberSaveable(book, saver = KiteDocViewState.saver(book)) { KiteDocViewState(book) }
         * ```
         *
         * It saves the position only: the page and scroll offset of a fixed-layout document, or
         * a bookmark in a reflowable book. The zoom and a selection start again.
         */
        public fun saver(document: KiteDocument): Saver<KiteDocViewState, Any> = listSaver(
            save = { it.savedPosition() },
            restore = { saved ->
                val a = (saved[1] as Int).coerceAtLeast(0)
                val b = (saved[2] as Int).coerceAtLeast(0)
                if (saved[0] == SAVED_FLOW) {
                    KiteDocViewState(document, KiteBookmark.Flow(a, b, (saved[3] as String).ifEmpty { null }))
                } else {
                    KiteDocViewState(document, KiteScrollPosition(KiteLocation(a, b), (saved[3] as Int).coerceAtLeast(0)))
                }
            },
        )
    }
}

/**
 * Where the reader is, in terms that survive a change of the strip: a page, or the placeholder
 * of a chapter together with the side the reader came from.
 */
internal class ReaderAnchor(
    val location: KiteLocation,
    /** True when [location] names a placeholder, whose chapter was not laid out. */
    val onPlaceholder: Boolean = false,
    /** True for a placeholder reached by moving backwards: its chapter opens at its last page. */
    val fromEnd: Boolean = false,
)

/**
 * Where a slot sits in the viewport: its offset from the leading edge in pixels for a list, the
 * fraction of a page it is scrolled by for a pager.
 */
internal class ScrollAnchor(val slot: Int, val offsetPx: Int = 0, val pageFraction: Float = 0f)

/**
 * The page under a viewport point, and a point on that page.
 *
 * From [KiteDocViewState.hitTest], the point is in the page's own space. For a PDF
 * that is the page's user space, y-up, with rotation unfolded, in the file's own
 * coordinates: a page whose crop box does not start at 0 gives points offset by
 * that start. For an EPUB page it is display points, y-up from the page's
 * bottom-left. Other formats use their own page space.
 *
 * From [KiteDocViewState.hitTestDisplay], the point is in display space for every
 * format: points from the top-left corner of the page as it is shown, y down. That
 * is the space of search hits and highlights (#432).
 */
public data class KitePageHit(
    /** The viewer slot when this result was produced. Use [location] after publication. */
    val pageIndex: Int,
    val x: Double,
    val y: Double,
    /** Exact page in the current layout; always present on viewer-produced results. */
    val location: KiteLocation? = null,
) {
    /** Legacy constructor for callers that do not yet carry a location. */
    public constructor(pageIndex: Int, x: Double, y: Double) : this(pageIndex, x, y, null)

    /** Keeps the original copy signature and preserves this result's location. */
    public fun copy(pageIndex: Int = this.pageIndex, x: Double = this.x, y: Double = this.y): KitePageHit =
        KitePageHit(pageIndex, x, y, location)
}

/** The part of a [KiteTextSelection] on one page: its chars [start] to [end], inclusive, with their [text] and their [quads] (#1312). */
public data class KiteTextSelectionPart(
    /** The viewer slot when this selection was produced. Persist [location] instead. */
    val pageIndex: Int,
    val start: Int,
    val end: Int,
    val text: String,
    val quads: List<KiteRectangle>,
    /** Exact page in this layout, as [KiteTextSelection.location]. */
    val location: KiteLocation? = null,
)

/**
 * A finalized or in-progress text selection, on one page or over several.
 *
 * [text] is the whole of it as a reader copies it
 * ([io.github.yuroyami.kitepdf.core.KiteStructuredText.copyText]): `\n\n`
 * between blocks, and a wrapped paragraph of a book as one line. A page break counts as the line
 * break it falls on: a space inside a paragraph of a book, else `\n`.
 *
 * [parts] has one entry for each page with selected text, in reading order. [pageIndex], [start],
 * [end], [quads] and [location] are those of the first part, so they describe all of a selection on
 * one page. [start]/[end] are INCLUSIVE flattened char
 * indices into that page's [io.github.yuroyami.kitepdf.core.KiteStructuredText]
 * reading order; [quads] are display-space, one per line touched.
 */
public data class KiteTextSelection(
    /** The viewer slot when this selection was produced. Persist [location] instead. */
    val pageIndex: Int,
    val start: Int,
    val end: Int,
    val text: String,
    val quads: List<io.github.yuroyami.kitepdf.core.KiteRectangle>,
    /** Exact page in this layout. A reflow changes both this coordinate and the quads. */
    val location: KiteLocation? = null,
    /** The selection page by page, in reading order: never empty, and one entry for a selection on one page (#1312). */
    val parts: List<KiteTextSelectionPart> = listOf(KiteTextSelectionPart(pageIndex, start, end, text, quads, location)),
) {
    /** The constructor of a selection on one page. */
    public constructor(pageIndex: Int, start: Int, end: Int, text: String, quads: List<KiteRectangle>, location: KiteLocation? = null) :
        this(pageIndex, start, end, text, quads, location, listOf(KiteTextSelectionPart(pageIndex, start, end, text, quads, location)))

    /** Legacy constructor for callers that do not yet carry a location. */
    public constructor(pageIndex: Int, start: Int, end: Int, text: String, quads: List<KiteRectangle>) :
        this(pageIndex, start, end, text, quads, null)

    /** Keeps the original copy signature and preserves this selection's location. */
    public fun copy(
        pageIndex: Int = this.pageIndex,
        start: Int = this.start,
        end: Int = this.end,
        text: String = this.text,
        quads: List<KiteRectangle> = this.quads,
    ): KiteTextSelection = copy(pageIndex, start, end, text, quads, location)

    /** Keeps the copy signature from before [parts], and preserves the parts of a selection over several pages. */
    public fun copy(
        pageIndex: Int = this.pageIndex,
        start: Int = this.start,
        end: Int = this.end,
        text: String = this.text,
        quads: List<KiteRectangle> = this.quads,
        location: KiteLocation? = this.location,
    ): KiteTextSelection =
        if (parts.size > 1) KiteTextSelection(pageIndex, start, end, text, quads, location, parts)
        else KiteTextSelection(pageIndex, start, end, text, quads, location)
}

/**
 * One entry of [KiteDocViewState.highlights]: where to paint ([hit]) plus how to
 * paint it.
 *
 * [KiteSearchHit] stays a pure text-search result, with no idea colours exist;
 * this wraps one with the viewer's paint choices. Build the hit yourself from
 * quads you already hold, or take it straight out of `PdfDocument.search`,
 * `EpubDocument.search` or `KiteStructuredText.search`.
 *
 * @param hit the page index and the display-space quads to cover.
 * @param color fill for those quads. Null (the default) paints
 *   [KiteDocViewColors.searchHighlight], exactly what [KiteDocViewState.searchHighlights]
 *   does, so wrapping a plain hit changes nothing on screen.
 * @param edgeMarker also paint a small rounded marker in one page margin,
 *   level with this highlight. It tells a reader a note lives on this
 *   page without them having to find the highlighted words. Every dimension is
 *   a fraction of the rendered page width, so it keeps its proportions in a
 *   thumbnail and at deep zoom alike, and its inner edge is clamped past the
 *   highlighted quads so it never paints over the words. On a page whose text
 *   reaches into that margin, leaving no room, nothing is drawn.
 * @param edgeMarkerColor fill for that marker. Null (the default) falls back to
 *   [color], and then to [KiteDocViewColors.searchHighlight]. A marker usually
 *   wants a stronger, opaque colour than the translucent fill next to it.
 * @param edgeMarkerSide which margin carries the marker. [KiteMarkerSide.End]
 *   is the pre-0.5.1 behaviour and stays the default.
 */
@Immutable
public data class KiteHighlight(
    val hit: KiteSearchHit,
    val color: Color? = null,
    val edgeMarker: Boolean = false,
    val edgeMarkerColor: Color? = null,
    val edgeMarkerSide: KiteMarkerSide = KiteMarkerSide.End,
    /** Stable host identity, returned intact by [KiteDocViewState.highlightAt]. */
    val id: String? = null,
    /**
     * The words of a reflowable book this highlight covers (#944). When set, the viewer finds
     * them in the current layout with [io.github.yuroyami.kitepdf.core.KiteDocument.locate] and
     * paints their quads on each page they reach, so the highlight follows its words through a
     * change of font, page size or margins; [hit] is then only a placeholder. A range whose text
     * is no longer in the book paints nothing.
     */
    val range: KiteTextRange? = null,
) {
    /** A highlight of [hit], with the original signature for existing callers. */
    public constructor(
        hit: KiteSearchHit, color: Color?, edgeMarker: Boolean, edgeMarkerColor: Color?, edgeMarkerSide: KiteMarkerSide, id: String?,
    ) : this(hit, color, edgeMarker, edgeMarkerColor, edgeMarkerSide, id, null)

    /** A highlight of the words of [range], wherever the current layout puts them (#944). */
    public constructor(
        range: KiteTextRange,
        color: Color? = null,
        edgeMarker: Boolean = false,
        edgeMarkerColor: Color? = null,
        edgeMarkerSide: KiteMarkerSide = KiteMarkerSide.End,
        id: String? = null,
    ) : this(KiteSearchHit(-1, emptyList(), range.text), color, edgeMarker, edgeMarkerColor, edgeMarkerSide, id, range)

    /** Keeps the original copy signature and preserves this highlight's range. */
    public fun copy(
        hit: KiteSearchHit = this.hit,
        color: Color? = this.color,
        edgeMarker: Boolean = this.edgeMarker,
        edgeMarkerColor: Color? = this.edgeMarkerColor,
        edgeMarkerSide: KiteMarkerSide = this.edgeMarkerSide,
        id: String? = this.id,
    ): KiteHighlight = KiteHighlight(hit, color, edgeMarker, edgeMarkerColor, edgeMarkerSide, id, range)

    /** The page of [hit], in its current layout, when the producer supplied it. */
    public val location: KiteLocation? get() = hit.location
}

/**
 * Which page margin an edge marker is painted in.
 *
 * Named Start/End rather than Left/Right deliberately: these are the page's
 * margins in reading order, and a host that lays out RTL books can map its own
 * notion of "outer margin" onto them without this enum lying about geometry.
 * In the viewer's display space Start is the left margin and End is the right.
 */
public enum class KiteMarkerSide { Start, End }

/* ── scroll adapters: one state API over LazyList and Pager backends ──────── */

internal interface KiteScrollAdapter {
    val currentPage: Int
    val leadingPage: Int get() = currentPage
    val scrollOffsetPx: Int get() = 0
    suspend fun scrollToPage(page: Int)
    suspend fun animateScrollToPage(page: Int)

    /**
     * The reader's slot and where it sits in the viewport, taken before the strip changes. Null
     * for a layout that does not follow chapter landings.
     */
    fun captureAnchor(): ScrollAnchor? = null

    /** The slot whose key the container keeps in place when the strip changes under it. */
    val keyedSlot: Int get() = currentPage

    /** True when [slot] shows in the viewport now, and not only as a page composed ahead of it. */
    fun shows(slot: Int): Boolean = slot == currentPage

    /** The slot a pager rests on, or the first page of the spread it rests on. Null for a layout with no turns. */
    val landedSlot: Int? get() = null

    /** The slots that are at least partly in the viewport, in order (#901). */
    fun visibleSlots(): List<Int> = listOf(currentPage)

    /** True while a drag, a fling or an animation moves the container, so its page is not settled. */
    val isScrollInProgress: Boolean get() = false

    /**
     * True while a page turn that code started, not a finger, moves the container. A pager takes
     * the press of a tap to stop its scroll, so a pager turns its own drag off meanwhile (#455).
     */
    val isTurning: Boolean get() = false

    /**
     * False when the container keeps its index, not its key, at its next measure: always for a
     * container without keys, and while a correction waits for that measure.
     */
    val followsKeys: Boolean get() = true

    /**
     * Puts [slot] where [anchor] was, at the next measure. It does not suspend, so nothing can
     * cancel it between a change of the strip and the measure that shows it (#343).
     */
    fun requestSlot(slot: Int, anchor: ScrollAnchor) {}

    /**
     * Tells the container where its own key matching will put the reader, [slot], and its
     * leading edge, [leadingSlot], at the next measure. Until that measure its index still
     * counts slots of the old strip, so [currentPage] and [leadingPage] answer these instead:
     * a navigation that starts in between must not start from other content.
     */
    fun expectSlot(slot: Int, leadingSlot: Int) {}
}

/**
 * Continuous mode. The current page is the first one of which at least half shows, or which fills
 * half the view when it is longer than that: the page at the top of a view that shows several, and
 * the page across the centre of a view of long pages. It used to be the page nearest the centre,
 * while every navigation puts its page at the leading edge, so with several pages on screen a turn
 * back went nowhere and a saved bookmark opened one page on (#1301, #1317).
 *
 * A navigation holds its page the current one until the strip moves, because at the end of the
 * strip the page cannot get to the leading edge.
 */
internal class LazyListScrollAdapter(
    private val listState: LazyListState,
    /** The part of the list on screen when the view is zoomed, in px from the list's leading edge, or null for all of it. */
    private val window: () -> ClosedFloatingPointRange<Float>? = { null },
    /** What [paddingBefore] is until the list measures. */
    private val openingPadding: Int = 0,
    /** What [paddingAfter] is until the list measures. */
    private val openingPaddingAfter: Int = 0,
) : KiteScrollAdapter {
    override val isScrollInProgress: Boolean get() = listState.isScrollInProgress

    /** Holds the scroll of the strip as a finger on it does, while [block] runs. For the tests. */
    internal suspend fun holdScroll(block: suspend () -> Unit) = listState.scroll(androidx.compose.foundation.MutatePriority.UserInput) { block() }

    override fun shows(slot: Int): Boolean = listState.layoutInfo.visibleItemsInfo.any { it.index == slot }

    // The list lays out items in its content padding and beyond the edge too; only those that reach into the viewport count.
    override fun visibleSlots(): List<Int> {
        val info = listState.layoutInfo
        val part = window() ?: 0f..(info.viewportEndOffset - info.viewportStartOffset).toFloat()
        return info.visibleItemsInfo.filter { shownLength(it, info, part) > 0f }.map { it.index }
    }

    /** How much of [item] lies in [part] of the list. */
    private fun shownLength(item: androidx.compose.foundation.lazy.LazyListItemInfo, info: LazyListLayoutInfo, part: ClosedFloatingPointRange<Float>): Float {
        val start = (item.offset - info.viewportStartOffset).toFloat()
        return minOf(start + item.size, part.endInclusive) - maxOf(start, part.start)
    }

    /** The strip's padding before its first slot, on the scroll axis. */
    val paddingBefore: Int
        get() = listState.layoutInfo.let { if (it.viewportSize == IntSize.Zero) openingPadding else it.beforeContentPadding }

    /** The strip's padding after its last slot, on the scroll axis. */
    val paddingAfter: Int
        get() = listState.layoutInfo.let { if (it.viewportSize == IntSize.Zero) openingPaddingAfter else it.afterContentPadding }

    /** The first slot in the view and how far past its start the list stands. */
    val standing: Pair<Int, Int> get() = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset

    /** False when the whole strip fits the list, so it has nowhere to scroll. */
    val canScroll: Boolean get() = listState.canScrollForward || listState.canScrollBackward

    /** The first slot that ends past [point], in px from the leading edge of the list, and how far past its own leading edge the point is. */
    fun slotAt(point: Float): Pair<Int, Int>? {
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.offset - info.viewportStartOffset + it.size > point + 0.5f } ?: return null
        return item.index to (point - (item.offset - info.viewportStartOffset)).roundToInt().coerceAtLeast(0)
    }

    /** The length of the leading slot on the scroll axis, or null before the list has measured it. */
    val leadingSlotLength: Int? get() = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == leadingPage }?.size
    override val leadingPage: Int
        get() {
            expected?.let { (_, lead, before) -> if (listState.layoutInfo === before) return lead }
            return listState.firstVisibleItemIndex
        }
    override val scrollOffsetPx: Int get() = listState.firstVisibleItemScrollOffset
    suspend fun scrollToPageOffset(page: Int, offsetPx: Int) = listState.scrollToItem(page, offsetPx)

    suspend fun animateScrollToPageOffset(page: Int, offsetPx: Int) = listState.animateScrollToItem(page, offsetPx)

    /** Scrolls the strip by [px], back toward its start when [px] is negative. Returns the distance it moved (#661). */
    suspend fun animateScrollBy(px: Float): Float = listState.animateScrollBy(px)

    /** Moves the strip by [px] in this frame, back toward its start when [px] is negative, and returns the distance it moved. */
    fun scrollNow(px: Float): Float = listState.dispatchRawDelta(px)

    /** From where to where [slot] lies along the scroll axis in the list's own px, from the leading edge of the view, or null out of view. */
    fun placeOf(slot: Int): ClosedFloatingPointRange<Float>? {
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == slot } ?: return null
        val start = (item.offset - info.viewportStartOffset).toFloat()
        return start..start + item.size
    }

    /** The place of the slot at [point], in the list's own px as [placeOf] gives it, or of the nearest slot when [point] is between two. */
    fun placeNearest(point: Float): ClosedFloatingPointRange<Float>? {
        val info = listState.layoutInfo
        val at = point + info.viewportStartOffset
        val item = info.visibleItemsInfo.minByOrNull { maxOf(it.offset - at, at - (it.offset + it.size), 0f) } ?: return null
        val start = (item.offset - info.viewportStartOffset).toFloat()
        return start..start + item.size
    }

    /**
     * The height of the slot of a page of [aspect] in this vertical strip, from the width of a slot
     * in view, whose page's aspect [aspectOf] gives, or null with no page in view.
     */
    fun verticalSlotLength(aspect: Float, aspectOf: (Int) -> Float?): Int? {
        for (item in listState.layoutInfo.visibleItemsInfo) {
            val shown = aspectOf(item.index) ?: continue
            val cross = (item.size * shown).roundToInt()
            return stripSlotLength(vertical = true, aspect = aspect, cross = cross)
        }
        return null
    }

    /**
     * A slot asked for through [requestSlot], with the layout it was asked against. Until the
     * list measures again its layout info still describes the old strip, and the requested slot
     * is where the reader is.
     */
    private var requested: Pair<Int, LazyListLayoutInfo>? = null

    /** The reader's and the leading slot that key matching gives at the next measure, and the layout they replace. */
    private var expected: Triple<Int, Int, LazyListLayoutInfo>? = null

    /**
     * The page a navigation went to, which stays the current one while the list stands where it
     * left it. [index] and [offset] are where that is, read at the first measure after it.
     */
    private class Held(val slot: Int, val before: LazyListLayoutInfo?) {
        var index: Int = -1
        var offset: Int = 0
    }

    private var held by mutableStateOf<Held?>(null)

    /** Makes [slot] the current page until the strip moves. */
    fun hold(slot: Int) {
        held = Held(slot, before = null)
    }

    /** Leaves the current page to where the strip stands. */
    fun letGo() {
        held = null
    }

    /**
     * The page that is held while the list stands, or null once it moved. A resize can put that page
     * out of view, and the resize back brings it in again, so it is not always the current one (#1041).
     */
    val heldPage: Int?
        get() {
            val held = held ?: return null
            // Until the list measures again it still stands where the request found it.
            if (listState.layoutInfo === held.before) return held.slot
            if (held.index < 0) {
                held.index = listState.firstVisibleItemIndex
                held.offset = listState.firstVisibleItemScrollOffset
            }
            return held.slot.takeIf { listState.firstVisibleItemIndex == held.index && listState.firstVisibleItemScrollOffset == held.offset }
        }

    private fun heldSlot(info: LazyListLayoutInfo, part: ClosedFloatingPointRange<Float>): Int? {
        val slot = heldPage ?: return null
        if (info === held?.before) return slot
        val item = info.visibleItemsInfo.firstOrNull { it.index == slot } ?: return null
        return slot.takeIf { shownLength(item, info, part) > 0f }
    }

    /**
     * The current page: the one across the centre of the view, or, where that one shows in full with
     * others around it, the first that shows by half (#1301). The list's layout changes on every
     * scroll frame, and this changes only when another page takes over, so a reader recomposes only
     * then (#374).
     */
    private val shownSlot = androidx.compose.runtime.derivedStateOf {
        val info = listState.layoutInfo
        val visible = info.visibleItemsInfo
        if (visible.isEmpty()) return@derivedStateOf held?.slot ?: listState.firstVisibleItemIndex
        val part = window() ?: 0f..(info.viewportEndOffset - info.viewportStartOffset).toFloat()
        val length = part.endInclusive - part.start
        heldSlot(info, part)?.let { return@derivedStateOf it }
        fun share(item: androidx.compose.foundation.lazy.LazyListItemInfo): Float =
            shownLength(item, info, part) / minOf(item.size.toFloat(), length).coerceAtLeast(1f)
        val middle = (part.start + part.endInclusive) / 2f + info.viewportStartOffset
        val central = visible.firstOrNull { it.offset + it.size > middle } ?: visible.last()
        if (shownLength(central, info, part) < central.size - 0.5f) return@derivedStateOf central.index
        visible.firstOrNull { share(it) >= 0.5f }?.index ?: central.index
    }

    override val currentPage: Int
        get() {
            // An open request or expectation reads the layout until the list measures again, a
            // frame at most, and then it is dropped.
            requested?.let { (slot, before) -> if (listState.layoutInfo === before) return slot else requested = null }
            expected?.let { (slot, _, before) -> if (listState.layoutInfo === before) return slot else expected = null }
            return shownSlot.value
        }

    override val keyedSlot: Int get() = leadingPage

    // A request makes the list forget the key it anchors on until it measures again.
    override val followsKeys: Boolean get() = requested?.let { (_, before) -> listState.layoutInfo !== before } ?: true

    override fun captureAnchor(): ScrollAnchor {
        val slot = currentPage
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == slot }
        // An item the list has not measured yet was placed by a request, at its own offset.
        return ScrollAnchor(slot, offsetPx = item?.offset ?: -listState.firstVisibleItemScrollOffset)
    }

    override fun requestSlot(slot: Int, anchor: ScrollAnchor) = requestPlace(slot, -anchor.offsetPx, slot)

    /** Scrolls [offsetPx] past the leading edge of [slot] at the next measure, with [reader] the current page. */
    fun requestPlace(slot: Int, offsetPx: Int, reader: Int, holds: Boolean = reader != slot || offsetPx <= 0) {
        requested = reader to listState.layoutInfo
        expected = null
        // A long page that scrolls past the edge may leave the next one to be the current page.
        held = if (holds) Held(reader, listState.layoutInfo) else null
        listState.requestScrollToItem(slot, offsetPx)
    }

    override fun expectSlot(slot: Int, leadingSlot: Int) {
        expected = Triple(slot, leadingSlot, listState.layoutInfo)
        // The strip renumbers its slots under the page a navigation went to.
        val info = listState.layoutInfo
        val part = window() ?: 0f..(info.viewportEndOffset - info.viewportStartOffset).toFloat()
        held = if (heldSlot(info, part) != null) Held(slot, info) else null
    }

    override suspend fun scrollToPage(page: Int) {
        listState.scrollToItem(page)
        hold(page)
    }

    override suspend fun animateScrollToPage(page: Int) {
        listState.animateScrollToItem(page)
        hold(page)
    }
}

internal class PagerScrollAdapter(private val pagerState: PagerState) : KiteScrollAdapter {
    override val isScrollInProgress: Boolean get() = pagerState.isScrollInProgress

    private var turns by mutableIntStateOf(0)
    override val isTurning: Boolean get() = turns > 0

    override fun shows(slot: Int): Boolean = pagerState.layoutInfo.visiblePagesInfo.any { it.index == slot }

    override fun visibleSlots(): List<Int> = pagerState.visibleIndexes()

    override val landedSlot: Int get() = pagerState.settledPage

    /** True while a finger drags the pager. A correction then keeps the page offset, so the drag goes on. */
    var dragging: Boolean = false

    /** The layout a correction was asked against. The pager forgets its key until it measures again. */
    private var requestedAgainst: PagerLayoutInfo? = null

    /** The slot that key matching gives at the next measure, and the layout it replaces. */
    private var expected: Pair<Int, PagerLayoutInfo>? = null

    override val followsKeys: Boolean get() = requestedAgainst?.let { pagerState.layoutInfo !== it } ?: true

    override val currentPage: Int
        get() {
            val pending = expected
            if (pending != null) {
                // Read the layout only while an expectation is open, so a reader does not follow every scroll frame.
                if (pagerState.layoutInfo === pending.second) return pending.first
                expected = null
            }
            return pagerState.currentPage
        }

    override fun expectSlot(slot: Int, leadingSlot: Int) {
        expected = slot to pagerState.layoutInfo
    }
    override suspend fun scrollToPage(page: Int) = pagerState.scrollToPage(page)
    override suspend fun animateScrollToPage(page: Int) {
        turns++
        try {
            pagerState.animateScrollToPage(page)
        } finally {
            turns--
        }
    }

    override fun captureAnchor(): ScrollAnchor =
        ScrollAnchor(pagerState.currentPage, pageFraction = pagerState.currentPageOffsetFraction)

    override fun requestSlot(slot: Int, anchor: ScrollAnchor) {
        // Outside a drag the page snaps straight into place: a correction that cancels a settle
        // animation must not leave the pager between two pages.
        requestedAgainst = pagerState.layoutInfo
        expected = null
        pagerState.requestScrollToPage(slot, if (dragging) anchor.pageFraction else 0f)
    }
}

/**
 * Spread mode: pager items are spreads of one or two pages, as [plans] pairs them. Logical page
 * indices stay the public currency ([KiteDocViewState.scrollToPage] etc.); this adapter maps them
 * to spread items ("current" reports the spread's first page in reading order), so
 * nextPage()/previousPage() remain plain index +1/-1 and the visible spread advances once the
 * step leaves it.
 */
internal class SpreadScrollAdapter(
    private val pagerState: PagerState,
    private val plans: SpreadPlans,
    /** The page the reader was on, so a pager that comes back keeps the second page of a spread. */
    initialPage: Int = plans.current.firstPageOf(pagerState.currentPage),
) : KiteScrollAdapter {
    override val isScrollInProgress: Boolean get() = pagerState.isScrollInProgress

    private var turns by mutableIntStateOf(0)
    override val isTurning: Boolean get() = turns > 0

    override fun shows(slot: Int): Boolean {
        val spread = plans.current.spreadOf(slot)
        return pagerState.layoutInfo.visiblePagesInfo.any { it.index == spread }
    }

    override fun visibleSlots(): List<Int> {
        val plan = plans.current
        return pagerState.visibleIndexes().flatMap { spread -> plan.spreads.getOrNull(spread)?.toList().orEmpty() }
    }

    /**
     * The last logically-requested page. Within one spread, +1 must actually
     * advance (0 -> 1 stays on spread 0, the next +1 reaches spread 1), so
     * the adapter remembers it; a user swipe onto another spread supersedes
     * it and "current" snaps back to that spread's first page. It is snapshot
     * state, so a step inside one spread reaches every observer (#402).
     */
    private var logical by mutableIntStateOf(initialPage)

    override val currentPage: Int
        get() {
            val plan = plans.current
            return if (plan.spreadOf(logical) == pagerState.currentPage) logical else plan.firstPageOf(pagerState.currentPage)
        }

    override suspend fun scrollToPage(page: Int) {
        logical = page
        pagerState.scrollToPage(plans.current.spreadOf(page))
    }

    override suspend fun animateScrollToPage(page: Int) {
        logical = page
        turns++
        try {
            pagerState.animateScrollToPage(plans.current.spreadOf(page))
        } finally {
            turns--
        }
    }

    override val landedSlot: Int get() = plans.current.firstPageOf(pagerState.settledPage)

    /** The pages of the current spread. */
    val currentSpread: List<Int> get() = plans.current.spreads.getOrNull(pagerState.currentPage)?.toList().orEmpty()

    /** The first page of the spread after or before the current one, or null at that end of the book. */
    fun neighbourSpreadPage(forward: Boolean): Int? {
        val plan = plans.current
        val spread = plan.spreadOf(currentPage) + if (forward) 1 else -1
        return if (spread in 0 until plan.size) plan.firstPageOf(spread) else null
    }

    /**
     * Shows [plan] from the next measure, on the spread that holds the page the reader is on. A
     * turned device or a new pairing setting changes the plan (#37).
     */
    fun replan(plan: SpreadPlan) {
        val page = currentPage
        plans.current = plan
        logical = page
        pagerState.requestScrollToPage(plan.spreadOf(page))
    }
}

/** The pages of a pager that reach into its viewport, in order, as a page that is turning half in shows. */
private fun PagerState.visibleIndexes(): List<Int> {
    val info = layoutInfo
    // Before its first measure a pager has no pages laid out, and the reader is on its current one.
    return info.visiblePagesInfo.filter { it.offset + info.pageSize > info.viewportStartOffset && it.offset < info.viewportEndOffset }
        .map { it.index }.ifEmpty { listOf(currentPage) }
}

/** Single-page mode: no scrolling at all. */
internal class FixedPageAdapter(private val pageIndex: Int) : KiteScrollAdapter {
    override val currentPage: Int get() = pageIndex
    override suspend fun scrollToPage(page: Int) = Unit
    override suspend fun animateScrollToPage(page: Int) = Unit
}

/** Spaces the frame numbers of [KiteDocViewState.animationVersionOf] away from the small counts of [KiteDocViewState.contentVersionOf]. */
private const val ANIMATION_VERSION_STEP = 1_000_003

/** How many times a page turn goes on after a publication interrupted it, before it jumps (#629). */
private const val INTERRUPTED_TURN_TRIES = 8

/**
 * One value at once, then one each time [KiteDocument.chapterRevision] or
 * [KiteDocument.resourceRevision] moves (#693). Values that come faster than the collector merge.
 */
internal fun KiteDocument.revisions(): kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.callbackFlow {
    val stop = onRevision { trySend(Unit) }
    trySend(Unit)
    awaitClose(stop)
}.conflate()
