package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.pow
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntRect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLinkKind
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.PdfAction
import io.github.yuroyami.kitepdf.PdfAnnotation
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import androidx.compose.runtime.withFrameMillis
import io.github.yuroyami.kitepdf.core.render.KiteImageAnimation
import kotlinx.coroutines.launch

/**
 * THE KitePDF viewer composable. It draws a [KiteDocument], so a PDF and an
 * EPUB go through the same code path, the same gestures and the same widgets.
 *
 * ```kotlin
 * // Simple: whole document, vertical continuous scroll.
 * KiteDocView(rememberKiteDocViewState(doc), Modifier.fillMaxSize())
 *
 * // Full control: horizontal pager, custom zoom, HUD overlay.
 * val state = rememberKiteDocViewState(doc)
 * KiteDocView(
 *     state = state,
 *     layout = KiteDocLayout.Paged(Orientation.Horizontal),
 *     zoomSpec = KiteZoomSpec(maxZoom = 6f),
 *     overlay = { s ->
 *         KiteNavigationControls(s, Modifier.align(Alignment.BottomCenter))
 *     },
 * )
 * // …and the same state drives widgets OUTSIDE the viewport too:
 * KitePageIndicator(state)
 * ```
 *
 * By default ([KiteRenderSpec.Rasterized]) pages are vector-rendered into an
 * [ImageBitmap] per page, size and settled zoom and then drawn as plain images, so
 * scrolling, panning and pinching never redraw the page itself.
 * Switch to [KiteRenderSpec.Vectorized] for resolution-independent, bitmap-free
 * drawing. See [KiteRenderSpec] for the per-mode knobs and [KiteZoomSpec] for
 * gestures.
 *
 * @param state the hoisted control surface. See [rememberKiteDocViewState]. One view shows a
 *   state at a time; a second view of the same state logs a warning (#656).
 * @param layout continuous strip (any orientation), snap pager (any
 *   orientation), a pager of two-page spreads or a single fixed page. See [KiteDocLayout].
 * @param zoomSpec pinch/double-tap/pan behaviour and zoom bounds. Programmatic
 *   zoom through [KiteDocViewState.setZoom] honours the same bounds, so external
 *   controls (sliders, loupes) work with gestures fully disabled.
 * @param renderSpec how pages become pixels: [KiteRenderSpec.Rasterized]
 *   (bitmap-cached, with quality/memory/crisp-zoom/hairline knobs) or
 *   [KiteRenderSpec.Vectorized] (live vector draw). See [KiteRenderSpec].
 * @param colors page paper + viewport letterbox colours.
 * @param pageSpacing gap between pages (continuous gutter / pager spacing). In
 *   [KiteDocLayout.Spread] it is the gap between two spreads, and the two pages of a spread
 *   touch. A strip shows the pages of an EPUB roll with no gap, whatever this says (#506).
 * @param selectionEnabled whether the reader may select text at all. The
 *   default, true, is the long-press-to-select behaviour with draggable
 *   thumbs. False removes the gesture entirely: no long press selects, no wash
 *   is painted, no thumbs appear, and a selection already on screen is dropped.
 *   Turn it off for a document shown as a picture, a chart, a scan, a trace,
 *   where a text selection means nothing and a stray long press only gets in
 *   the way of panning.
 * @param userScrollEnabled gesture scrolling/swiping of the layout itself, the wheel that turns
 *   the page of a paged layout, a drag past the edge of a page that overflows, and
 *   the page keys of a keyboard once a press gives the view the focus. Panning a page that
 *   overflows is not paging: the finger and the wheel keep it, under [KiteZoomSpec.panEnabled],
 *   also in a strip, which they move inside the page on screen (#1316).
 *   Disable to drive paging exclusively through [KiteDocViewState] (nav buttons).
 * @param onPageRendered fires whenever a page finishes a FRESH screen raster:
 *   once per page and bitmap size, so again at each settled zoom when crisp zoom
 *   is on. It is the bitmap on screen, not an export: it leaves out the form
 *   widgets when a form layer draws them (a `scripts` handler on a PDF), and it
 *   never fires in [KiteRenderSpec.Vectorized] mode (#431). A page that a
 *   [KiteDocLayout.Continuous] strip draws ahead fires it when it is drawn (#654).
 *   Cache hits from the page-bitmap LRU do not re-fire it. The bitmap is the one the viewer's cache
 *   keeps and draws, so treat it as read-only: a host that writes into it changes
 *   the page on screen, and one that recycles it breaks the next frame (#705).
 *   To export a page, or to get a bitmap of your own, use
 *   [KitePageRasterizer.rasterize] with the form state.
 * @param pagePlaceholder shown in a page's slot until its raster is ready, in
 *   [KiteRenderSpec.Rasterized] mode. Defaults to a plain [KiteDocViewColors.pageBackground]
 *   box. A [KiteRenderSpec.Vectorized] page shows its paper instead.
 * @param chapterPlaceholder shown in the slot a chapter holds while it is still
 *   being laid out. A reflowable EPUB reaches this, and so does a PDF of more than
 *   200 pages for its first frames, while it builds its page list off the main
 *   thread. A page of a PDF that a network brings shows it, for chapter 0, until its page object is read. [KiteDocLayout.Spread] pairs pages across the whole book, so it shows the
 *   placeholder until every chapter is laid out. Defaults to an empty
 *   page-coloured box.
 * @param overlay HUD layer drawn over the viewport; receives [state] and a
 *   [BoxScope] for alignment. Widgets here float above the pages:
 *   [KiteNavigationControls], [KitePageIndicator], [KiteThumbnailStrip] or
 *   anything of your own.
 * @param pageOverlay drawn over each page that the layout composes, in the page's own
 *   frame, so it moves and scales with the page. Place an element on a rectangle of the
 *   page with [KitePageOverlayScope.displayRect] or [KitePageOverlayScope.pageRect]. For an
 *   element that keeps its size on screen at any zoom, use [overlay] and
 *   [KiteDocViewState.displayRectToViewport] instead.
 * @param onTap single-tap on the page, reported with the tap position. The tap
 *   does not consume pan/swipe, so it coexists with navigation. Typical use is
 *   toggling a HUD's visibility. Held back until the double-tap window lapses
 *   only when [KiteZoomSpec.doubleTapEnabled] is on. Taps that land on a link
 *   navigate (or go to [onLinkTap]) instead of reaching this callback.
 * @param onLinkTap receives every link the reader taps, in every format, before the viewer
 *   acts on it. Return true to keep the viewer from acting, for example after you open a web
 *   address or show a note in a popup. Return false, or pass null, and the viewer does what the
 *   link asks where it can: it follows a link inside the document, to the place on the page
 *   that the link names, turns the page for a PDF link that names NextPage, PrevPage,
 *   FirstPage or LastPage, and runs a PDF script link in [scripts] when that is set. A web or
 *   mail address goes to [externalLinks], which asks the reader and opens it. Anything else
 *   does nothing, and the tap goes on to [onTap].
 *   [KiteDocLayout.SinglePage] cannot move, so there a link inside the document goes on to
 *   [onTap] too. A form widget's action that the viewer does not perform, such as a web
 *   address or a form submit, comes here as well. See [KiteLinkAction] for what a link gives.
 */
@Composable
public fun KiteDocView(
    state: KiteDocViewState,
    modifier: Modifier = Modifier,
    layout: KiteDocLayout = KiteDocLayout.Default,
    zoomSpec: KiteZoomSpec = KiteZoomSpec(),
    renderSpec: KiteRenderSpec = KiteRenderSpec.Default,
    colors: KiteDocViewColors = KiteDocViewColors(),
    pageSpacing: Dp = 8.dp,
    userScrollEnabled: Boolean = true,
    selectionEnabled: Boolean = true,
    onPageRendered: ((pageIndex: Int, image: ImageBitmap) -> Unit)? = null,
    pagePlaceholder: (@Composable (pageIndex: Int) -> Unit)? = null,
    chapterPlaceholder: (@Composable (chapter: Int) -> Unit)? = null,
    overlay: (@Composable BoxScope.(KiteDocViewState) -> Unit)? = null,
    pageOverlay: (@Composable KitePageOverlayScope.() -> Unit)? = null,
    onTap: ((Offset) -> Unit)? = null,
    onLinkTap: ((KiteLinkAction) -> Boolean)? = null,
    /**
     * Runs the document's own scripts, when the host wants them run. `kitepdf-javascript`
     * provides one; without it nothing in a document runs, which is the default.
     *
     * With a handler the viewer fires the document and page triggers, draws the form from its
     * live values, sends a tap on a widget to it, and pumps the timers a script set.
     */
    scripts: io.github.yuroyami.kitepdf.PdfScriptHandler? = null,
    /** Called before links for a saved highlight. Return true to consume the tap. */
    onHighlightTap: ((KiteHighlight) -> Boolean)? = null,
    /**
     * Runs the scripts of a book's chapters, or of an SVG, when the host wants them run (#41, #1377).
     * `EpubScriptRunner` and `SvgScriptRunner` of `kitepdf-javascript` are such handlers; without one a
     * scripted chapter shows what its markup shows, which is the default.
     *
     * With a handler the viewer runs a scripted chapter's scripts when the reader first reaches
     * it, gives each tap on one of its pages to the scripts before it follows a link there, and
     * follows the link only when no script prevented the tap. It pumps the timers the scripts
     * set, follows a change of `location` as a link, and takes the page counts again and draws
     * a page again when a script changed its chapter.
     */
    epubScripts: io.github.yuroyami.kitepdf.core.KiteScriptHandler? = null,
    /**
     * What the viewer does with a link to an address outside the document, such as a web page,
     * that [onLinkTap] does not take. By default it asks the reader, then opens a web or mail
     * address through the platform. Null opens nothing. See [KiteExternalLinks].
     */
    externalLinks: KiteExternalLinks? = KiteExternalLinks(),
    /**
     * Whether the first page of a book's chapter whose markup is not well-formed XML shows a
     * notice that says so, as EPUB Reading Systems 3.3 asks (#517). The page still shows what
     * could be laid out. `EpubDocument.markupErrors` gives the errors themselves.
     */
    showMarkupErrors: Boolean = true,
) {
    val scriptScope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val scriptLane = remember { newScriptLane() }
    // A continuous strip does not zoom out below fit: it would shrink into a band (#398).
    val zoomFloor = if (layout is KiteDocLayout.Continuous) maxOf(1f, zoomSpec.minZoom) else zoomSpec.minZoom
    val zoomRange = zoomFloor..maxOf(zoomFloor, zoomSpec.maxZoom)
    // The platform's reduced-motion setting, which animated images follow unless the host says (#939).
    val reducedMotion = platformPrefersReducedMotion()
    SideEffect {
        state.platformReducedMotion = reducedMotion
        state.replaceScripts(scripts)
        state.epubScripts = epubScripts
        state.scriptScope = scriptScope
        state.navigationScope = scriptScope
        state.scriptLane = scriptLane
        state.externalLinks = externalLinks
        state.showMarkupErrors = showMarkupErrors
        state.uriHandler = uriHandler
        if (externalLinks == null) state.pendingExternalLink = null
        // The thumbnail strip draws pages as the viewer does: with its theme and its decorator (#419).
        state.viewerTheme = colors.theme
        state.viewerDecorator = when (renderSpec) {
            is KiteRenderSpec.Rasterized -> renderSpec.canvasDecorator
            is KiteRenderSpec.Vectorized -> renderSpec.canvasDecorator
        }
        state.selectionEnabled = selectionEnabled
        // Vectorized mode keeps no page bitmaps, so it lets go of the ones a raster mode kept (#395).
        if (renderSpec !is KiteRenderSpec.Rasterized) state.bitmapCacheFor(0L)
        state.vectorImageCacheFor((renderSpec as? KiteRenderSpec.Vectorized)?.imageCacheBudgetBytes ?: 0L)
        state.panAxes = when (layout) {
            is KiteDocLayout.Continuous -> when (layout.orientation) {
                Orientation.Vertical -> KiteDocViewState.PanAxes.XOnly
                Orientation.Horizontal -> KiteDocViewState.PanAxes.YOnly
            }
            else -> KiteDocViewState.PanAxes.Both
        }
        // A strip that the host keeps from scrolling still moves inside a page that overflows (#1316).
        state.stripHoldsPage = layout is KiteDocLayout.Continuous && !userScrollEnabled
        state.stripAdvancesLeft = layout is KiteDocLayout.Continuous && layout.orientation == Orientation.Horizontal && layout.reverseLayout
        state.resetsZoomOnTurn = zoomSpec.resetZoomOnPageChange
        state.takeZoomRange(zoomRange)
    }

    // Crisp zoom: the raster resolution follows the zoom level, but only after
    // the gesture settles, GPU-scaling the existing bitmap in between. Only the
    // rasterized path re-renders on settle; vector draws are resolution-free.
    val rerasterizeOnZoom = (renderSpec as? KiteRenderSpec.Rasterized)?.rerasterizeOnZoom == true
    // A Vectorized page draws again at each settled zoom too, so its images and hairlines follow
    // the pixels on screen (#418).
    val tracksZoom = rerasterizeOnZoom || renderSpec is KiteRenderSpec.Vectorized
    // Each state has a settled zoom of its own, which starts at the zoom that state opens at: a new
    // document in the same view used to draw its first pages at the zoom of the old one (#1307).
    val settledZoom by key(state) {
        // Read once and not watched: the zoom changes in every frame of a pinch, which composes nothing.
        val opening = remember { if (tracksZoom) Snapshot.withoutReadObservation { state.openingZoom(zoomRange) } else 1f }
        produceState(opening, tracksZoom) {
            if (!tracksZoom) {
                value = 1f
                return@produceState
            }
            snapshotFlow { state.zoom }.collectLatest { z ->
                delay(ZOOM_SETTLE_DEBOUNCE_MS)
                backOnComposeThread()
                value = z
            }
        }
    }

    // A host may navigate from any thread: its calls come to this one (#429).
    LaunchedEffect(state) { state.attachViewerThread() }
    // The saved position, in an effect of its own, so a drag or a failure while it resolves
    // cannot stop the loader below (#344).
    LaunchedEffect(state, state.document) { state.openSavedPosition() }
    // Lay the rest of the book out behind the reader. One loader for as long as this state is
    // shown: it follows the reader by itself, so it is not keyed on a value read here (#343).
    LaunchedEffect(state, state.document) { state.loadChapters() }
    LaunchedEffect(state) { state.pageReads.load() }
    // A remote picture that lands draws the pages that painted it again (#38).
    LaunchedEffect(state, state.document) { state.followRemoteArrivals() }
    // A chapter that the book's scripts changed takes its pages again and draws again (#41).
    LaunchedEffect(state, state.document) { state.followChapterChanges() }
    // Which side the reader reached a placeholder from, so its chapter lands on the right page (#348).
    // It follows the item, not the slot number: a placeholder that becomes a page keeps its slot.
    LaunchedEffect(state) { snapshotFlow { state.readerItem() }.collect { state.noteReaderItem(it) } }
    // The chapters on screen stay laid out, so a long press, a link tap or a Vectorized draw on
    // them does not lay a dropped chapter out again on the UI thread (#377).
    // Each view keeps its own chapters, so two views of one book keep both (#658).
    LaunchedEffect(state) { snapshotFlow { state.chaptersOnScreen() }.collect { state.document.keepChapters(state, it) } }
    DisposableEffect(state) { onDispose { state.document.keepChapters(state, emptySet()) } }
    DisposableEffect(state) { onDispose { state.vectorImageCacheFor(0L) } }

    // The handlers whose engine is ready. A tap reaches a script only once its handler has
    // prepared, which on the web is the moment the engine has compiled.
    var preparedScripts by remember { mutableStateOf<io.github.yuroyami.kitepdf.PdfScriptHandler?>(null) }
    var preparedEpubScripts by remember { mutableStateOf<io.github.yuroyami.kitepdf.core.KiteScriptHandler?>(null) }

    // The document's own scripts: its open action once, then each page's as the reader
    // reaches it, and the timers a script set, pumped a frame at a time.
    // Keyed on the state too: a new state for the same document gets its own page scripts (#714).
    LaunchedEffect(scripts, state, state.document) {
        val handler = scripts ?: return@LaunchedEffect
        scriptCall("prepare", Unit) { handler.prepare() }
        preparedScripts = handler
        // A document's own scripts may run for a long time before they show anything, so they
        // run on the script lane and the reader keeps scrolling meanwhile. They run once for each
        // handler, however often this view leaves and comes back (#365).
        withContext(scriptLane) {
            if (state.openedScripts !== handler) {
                state.openedScripts = handler
                scriptCall("documentOpened", Unit) { handler.documentOpened() }
                state.scriptsRan()
            }
        }
        // The page scripts watch the reader with snapshots, which only the composition's thread takes (#443).
        backOnComposeThread()
        // Then each page's open and close scripts, as the reader lands on pages. They take a
        // page's index in the document, which only a PDF has (#366).
        if (state.document is PdfDocument) state.runPageScripts(handler, scriptLane)
    }
    // A field that has the caret when the view leaves commits what the reader typed and lets go
    // of the caret, even when its input never took the focus (#365).
    DisposableEffect(state) { onDispose { state.blurFocusedField() } }
    // So does a control of a book, also when the book loses its scripts (#1280).
    DisposableEffect(state, epubScripts) { onDispose { state.closeBookControl() } }
    // A second view of one state overwrites the first one's adapter, zoom range and geometry (#656).
    DisposableEffect(state) {
        state.attachedViews++
        if (state.attachedViews > 1) {
            io.github.yuroyami.kitepdf.core.kiteWarn { "viewer: a KiteDocViewState is shown by ${state.attachedViews} views; give each view a state of its own" }
        }
        onDispose { state.attachedViews-- }
    }
    KiteScriptTimers(state, scripts, scriptLane)
    KiteEpubScriptTimers(state, epubScripts, scriptLane)
    KiteFormRevision(state, scripts)

    // Keep callbacks fresh without restarting pointer input during a press or a selection.
    val currentHighlightTap by rememberUpdatedState(onHighlightTap)
    val currentLinkTap by rememberUpdatedState(onLinkTap)
    val currentTap by rememberUpdatedState(onTap)
    val currentScripts by rememberUpdatedState(scripts?.takeIf { it === preparedScripts })
    val currentEpubScripts by rememberUpdatedState(epubScripts?.takeIf { it === preparedEpubScripts })
    val tapScope = rememberCoroutineScope()

    // The book's scripts: a scripted chapter's run when the reader reaches it, and a change of
    // location that one asks for goes the way of a link (#41).
    // Keyed on the state too, so a new state for the same book follows its own chapters (#714).
    LaunchedEffect(epubScripts, state, state.document) {
        val book = state.document
        // A PDF runs its scripts through `scripts`, and has no chapters to follow (#693).
        if (book is PdfDocument) return@LaunchedEffect
        // Without scripts the book still takes the fragment the reader goes to, for `:target` (#550).
        val handler = epubScripts ?: return@LaunchedEffect state.followChapters(book, null, scriptLane)
        scriptCall("prepare", Unit) { handler.prepare() }
        // The scripts go on over a new layout of their book, such as one at another font size (#1271).
        withContext(scriptLane) { scriptCall("attach", Unit) { handler.attach(book) } }
        backOnComposeThread()
        preparedEpubScripts = handler
        val stop = handler.onNavigationRequest { href, byReader ->
            tapScope.launch { followOverlayLink(state, tapScope, currentLinkTap, state.currentPage, href, KiteRectangle(0.0, 0.0, 0.0, 0.0), fromScript = !byReader) }
        }
        try {
            backOnComposeThread()
            state.followChapters(book, handler, scriptLane)
        } finally {
            stop()
        }
    }

    val linkAwareTap: (Offset) -> Unit = remember(state, tapScope) {
        /** [started] says that the tap started an animation, so it is no tap on the page for the host. */
        fun tapAsUsual(offset: Offset, started: Boolean) {
            if (!handleWidgetTap(state, currentScripts, offset, tapScope, currentLinkTap)) {
                state.blurFocusedField()
                val highlight = state.highlightAt(offset)
                val consumed = highlight != null && currentHighlightTap?.invoke(highlight) == true
                val linkConsumed = !consumed && handleLinkTap(state, tapScope, currentLinkTap, offset)
                if (!consumed && !linkConsumed && !started) {
                    currentTap?.invoke(offset)
                }
            }
        }
        { offset ->
            state.clearSelection()
            state.scriptLinkAsked = false
            val scripted = scriptedTap(state, currentEpubScripts, offset)
            if (scripted == null) {
                state.closeBookControl()
                tapMotion(state, tapScope, offset, scripted = false) { started -> tapAsUsual(offset, started) }
            } else {
                // The scripts see the tap first; a link there is followed only when none prevented it (#41).
                val (handler, page, point) = scripted
                tapScope.launch {
                    // The keys that the reader typed before the tap reach the scripts before it.
                    state.bookInputSettled?.invoke()
                    val (prevented, control) = withContext(scriptLane) {
                        val prevented = scriptCall("tap", false) { handler.tap(page, point.x.toDouble(), point.y.toDouble()) }
                        prevented to scriptCall("focusedControl", null) { handler.focusedControl() }
                    }
                    state.epubScriptsRan()
                    backOnComposeThread()
                    state.openBookControl(handler, control)
                    // The scripts' own clock starts the animations that wait for a tap (#1378).
                    if (!prevented) tapAsUsual(offset, started = false)
                }
            }
        }
    }

    // A link that an element of the page overlay opens goes the way of a tapped link (#41).
    // Snapshot state: an overlay that reads it recomposes when its page comes on screen or leaves (#709).
    val overlayOnScreen: (Int) -> Boolean = remember(state) { { pageIndex -> pageIndex in state.visiblePages } }
    val overlayLinks: (Int, String, KiteRectangle) -> Boolean = remember(state, tapScope) {
        { pageIndex, href, rect -> followOverlayLink(state, tapScope, currentLinkTap, pageIndex, href, rect) }
    }

    // Keys page and zoom once the view has the focus, which a press on it gives (#411). A press
    // never takes the focus from something inside the view, such as the caret of a form field.
    val keyFocus = remember { FocusRequester() }
    val focusInside = remember { booleanArrayOf(false) }
    // The input of a field leaves with the caret and would take the focus with it, and then no key
    // turns a page until the next press on one (#1308).
    val editing = state.focusedField != null || state.choiceField != null
    DisposableEffect(state) {
        val inside = { focusInside[0] }
        state.hasFocusInside = inside
        // Left over from a view that went away with the caret in it. This one has no focus to give back.
        state.fieldLeftFocus = false
        onDispose { if (state.hasFocusInside === inside) state.hasFocusInside = { false } }
    }
    LaunchedEffect(state, editing) {
        if (editing || !state.fieldLeftFocus) return@LaunchedEffect
        state.fieldLeftFocus = false
        keyFocus.requestFocus()
    }
    // A selection drag that rests at an edge brings the text past it (#1312).
    val haptics = LocalHapticFeedback.current
    val selectionEdge = with(LocalDensity.current) { SELECTION_EDGE.toPx() }
    LaunchedEffect(state, layout, selectionEdge) {
        val (forwardIsLeft, spread) = when (layout) {
            is KiteDocLayout.Paged -> (layout.orientation == Orientation.Horizontal && layout.reverseLayout) to false
            is KiteDocLayout.Spread -> (layout.orientation == Orientation.Horizontal && layout.reverseLayout) to true
            is KiteDocLayout.Continuous -> (layout.orientation == Orientation.Horizontal && layout.reverseLayout) to false
            is KiteDocLayout.SinglePage -> false to false
        }
        val pager = layout is KiteDocLayout.Paged || layout is KiteDocLayout.Spread
        state.scrollUnderSelection(selectionEdge, forwardIsLeft, if (pager) ({ forward -> state.turn(forward, spread) }) else null)
    }
    // A field that takes the caret comes into view, and stays in it when the view gets smaller, as
    // for a keyboard (#1304). A reader who then moves the page away from the field is left alone.
    LaunchedEffect(state) {
        var last: Pair<KiteDocViewState.WidgetBox?, IntSize> = null to IntSize.Zero
        snapshotFlow { state.inputWidgetBox to state.viewportSize }.collect { now ->
            val (box, size) = now
            val (lastBox, lastSize) = last
            last = now
            val shrank = size.width < lastSize.width || size.height < lastSize.height
            if (box != null && (box !== lastBox || shrank && box.slot in state.visiblePages)) {
                try {
                    state.revealWidget(box)
                } catch (interrupted: CancellationException) {
                    // A drag of the reader took the scroll. The next field still comes into view.
                    currentCoroutineContext().ensureActive()
                }
                backOnComposeThread()
            }
        }
    }
    val wheel = remember(state, layout, userScrollEnabled, zoomSpec.panEnabled, tapScope) {
        WheelPaging(state, layout, enabled = userScrollEnabled, panEnabled = zoomSpec.panEnabled, scope = tapScope)
    }
    Box(
        modifier
            .background(colors.viewportBackground)
            .clipToBounds()
            .layout { measurable, constraints ->
                // Before the pages measure, so a strip still stands where the reader left it (#1041).
                state.takeBounds(constraints.hasBoundedWidth, constraints.hasBoundedHeight)
                if (constraints.hasFixedWidth && constraints.hasFixedHeight) state.viewportSize = IntSize(constraints.maxWidth, constraints.maxHeight)
                state.revealParked()
                val content = measurable.measure(constraints)
                state.viewportSize = IntSize(content.width, content.height)
                state.revealParked()
                layout(content.width, content.height) { content.place(0, 0) }
            }
            .onFocusChanged { focusInside[0] = it.hasFocus }
            .focusRequester(keyFocus)
            .onKeyEvent { event ->
                // A field with the caret keeps its keys, even the ones it does not use.
                if (state.focusedField != null || state.choiceField != null || state.bookControl != null) return@onKeyEvent false
                val action = keyAction(event, layout, paging = userScrollEnabled, zooming = zoomSpec.pinchEnabled)
                    ?: return@onKeyEvent false
                tapScope.launch { action(state) }
                true
            }
            .focusable()
            .kiteWheelPaging(wheel)
            .kitePointerKind(state)
            .kiteSelectionDrag(state, haptics)
            .pointerInput(keyFocus) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!focusInside[0]) keyFocus.requestFocus()
                }
            },
    ) {
        // The keyboard input of the field with the caret: inside this box, so the host's layout
        // never sees it, and first, so the pages above it take every tap (#362).
        KiteFormInput(state, scripts, scriptLane)
        KiteBookTextInput(state, scriptLane)
        if (state.itemCount > 0) {
            // A new state gets a new layout, containers and all, so nothing of the old document's
            // strip reaches the new one's pages (#346).
            key(state) {
                val layoutRasterizer = rememberLayoutRasterizer(state, renderSpec)
                CompositionLocalProvider(
                    LocalKitePageOverlay provides pageOverlay,
                    LocalViewerTap provides linkAwareTap,
                    LocalOverlayLinks provides overlayLinks,
                    LocalOverlayOnScreen provides overlayOnScreen,
                    LocalLayoutRasterizer provides layoutRasterizer,
                ) {
                    when (layout) {
                        is KiteDocLayout.Continuous -> ContinuousLayout(
                            // A roll shows its pages with no gap between them (EPUB 3.4, #506).
                            state, layout, zoomSpec, renderSpec, colors, if (state.document.isRoll()) 0.dp else pageSpacing,
                            userScrollEnabled, settledZoom, onPageRendered, pagePlaceholder,
                            chapterPlaceholder, linkAwareTap,
                        )
                        is KiteDocLayout.Paged -> PagedLayout(
                            state, layout, zoomSpec, renderSpec, colors, pageSpacing,
                            userScrollEnabled, settledZoom, onPageRendered, pagePlaceholder,
                            chapterPlaceholder, linkAwareTap, wheel,
                        )
                        is KiteDocLayout.Spread -> SpreadLayout(
                            state, layout, zoomSpec, renderSpec, colors, pageSpacing,
                            userScrollEnabled, settledZoom, onPageRendered, pagePlaceholder,
                            chapterPlaceholder, linkAwareTap, wheel,
                        )
                        is KiteDocLayout.SinglePage -> SinglePageLayout(
                            state, layout, zoomSpec, renderSpec, colors,
                            settledZoom, onPageRendered, pagePlaceholder, chapterPlaceholder, linkAwareTap,
                        )
                    }
                }
            }
        }
        KiteChoiceInput(state, scripts)
        KiteBookFocusRing(state)
        KiteBookChoice(state, scriptLane)
        overlay?.invoke(this, state)
        KiteExternalLinkPrompt(state)
    }
}

/**
 * The book's script handler, the page and the display-space point that a tap at [offset] goes to,
 * when it lands on a page of a scripted chapter whose content is in memory; else null (#41).
 */
internal fun scriptedTap(
    state: KiteDocViewState,
    handler: io.github.yuroyami.kitepdf.core.KiteScriptHandler?,
    offset: Offset,
): Triple<io.github.yuroyami.kitepdf.core.KiteScriptHandler, KitePage, Offset>? {
    if (handler == null) return null
    val hit = state.hitTestDisplay(offset) ?: return null
    val page = state.pageAt(hit.pageIndex) ?: return null
    if (page is PdfPage) return null
    // A page whose content is not in memory would lay its chapter out here on the UI thread (#377).
    if (!page.isContentLoaded) return null
    val chapter = hit.location?.chapter ?: return null
    val scripted = runCatching { state.document.isScripted(chapter) }.getOrDefault(false)
    return if (scripted) Triple(handler, page, Offset(hit.x.toFloat(), hit.y.toFloat())) else null
}

/**
 * Consumes a tap that lands on a link. PDF pages hit-test their Link annotations (topmost drawn
 * last, so scanned in reverse) in user space; EPUB, XPS and SVG pages hit-test their links in
 * display space. Every link goes to [onLinkTap] first. When that does not take it, a link inside
 * the document moves the view to its target, a PDF page-turn link turns the page, and a PDF
 * script link runs in the view's scripts. Returns true when the tap was consumed.
 */
internal fun handleLinkTap(
    state: KiteDocViewState,
    scope: kotlinx.coroutines.CoroutineScope,
    onLinkTap: ((KiteLinkAction) -> Boolean)?,
    offset: Offset,
): Boolean = try {
    linkTap(state, scope, onLinkTap, offset)
} catch (failure: Throwable) {
    // A page whose links cannot be read acts as a page without links (#334).
    io.github.yuroyami.kitepdf.core.kiteWarn { "tap: the links of a page cannot be read: ${failure.message}" }
    false
}

private fun linkTap(
    state: KiteDocViewState,
    scope: kotlinx.coroutines.CoroutineScope,
    onLinkTap: ((KiteLinkAction) -> Boolean)?,
    offset: Offset,
): Boolean {
    val hit = state.hitTest(offset) ?: return false
    val tapped = state.pageAt(hit.pageIndex)
    // A page whose content is not in memory would lay its chapter out here on the UI thread
    // (#377). Its raster or its draw brings the content back; until then it has no links.
    if (tapped != null && !tapped.isContentLoaded) return false
    when (val page = tapped) {
        is PdfPage -> {
            val doc = state.document as? PdfDocument ?: return false
            for (ann in page.annotations.asReversed()) {
                if (ann.subtype != PdfAnnotation.Subtype.Link || ann.isHidden) continue
                val r = page.annotationArea(ann)
                if (hit.x < r.left || hit.x > r.right || hit.y < r.bottom || hit.y > r.top) continue
                val rawDest = ann.rawDestination
                    ?: (ann.action as? PdfAction.GoTo)?.destination
                val destination = doc.resolveDestination(rawDest)
                val targetPage = destination?.pageIndex
                val empty = io.github.yuroyami.kitepdf.core.parser.PdfDictionary(emptyMap())
                val action = ann.action
                    ?: rawDest?.let { PdfAction.GoTo(it, raw = empty) }
                    ?: ann.uri?.let { PdfAction.Uri(it, isMap = false, raw = empty) }
                    ?: return false
                val scripts = state.scripts
                val lane = state.scriptLane
                val turn = (action as? PdfAction.Named)?.name?.takeIf { it.turnsPage() }
                val navigates = state.canNavigate && (targetPage != null || turn != null)
                val runsScript = action is PdfAction.JavaScript && scripts != null && lane != null
                val link = KiteLinkAction.Pdf(
                    action, hit.pageIndex, page.pageToDisplay(r),
                    targetPage?.let { KiteBookmark.Page(it) }, followedByViewer = navigates || runsScript,
                )
                // The host sees every link first, and may keep the viewer from acting on it.
                if (onLinkTap?.invoke(link) == true) return true
                when {
                    navigates && targetPage != null -> {
                        // A link to a place on the page scrolls to that place, not to the top (#433).
                        scope.launch { state.scrollToPagePoint(targetPage, state.awaitPageAt(targetPage)?.let { destination.topOn(it) }) }
                    }
                    // A page turn that a link names, the viewer performs itself (#433).
                    navigates && turn != null -> scope.launch { state.turnPage(turn) }
                    // A script link runs in the document's scripts, when the view has a handler (#433).
                    runsScript && action is PdfAction.JavaScript && scripts != null && lane != null -> scope.launch(lane) {
                        scriptCall("runAction", Unit) { scripts.runAction(action) }
                        state.scriptsRan()
                    }
                    // An address outside the document, which the reader may open (#519).
                    else -> return state.offerExternalLink(link.uri)
                }
                return true
            }
            return false
        }
        else -> {
            // An XPS or SVG page gives plain links: an address, or a page and a height on it (#433).
            val links = page?.hyperlinks.orEmpty()
            if (links.isEmpty()) return false
            val (_, x, y) = state.hitTestDisplay(offset) ?: return false
            for (link in links.asReversed()) {
                val r = link.rect
                if (x < r.left || x > r.right || y < r.bottom || y > r.top) continue
                // An EPUB link names its place by href (#693). The host may show a note or an
                // entry in place instead (#277, #444).
                val href = link.href
                if (href != null) return followHref(state, scope, onLinkTap, hit.pageIndex, href, link.kind, r)
                val target = link.target
                val navigates = target != null && state.canNavigate
                if (onLinkTap?.invoke(KiteLinkAction.Plain(link, hit.pageIndex, navigates)) == true) return true
                if (target == null) return state.offerExternalLink(link.uri)
                // A view of one fixed page cannot move, so the tap goes on to onTap.
                if (!navigates) return false
                scope.launch {
                    if (target is KiteBookmark.Page) {
                        // The height can mean reading the target page, so it is found off the main thread.
                        val top = withContext(kitepdfRasterDispatcher()) { runCatching { link.targetY }.getOrNull() }
                        state.scrollToPagePoint(target.pageIndex, top)
                    } else {
                        state.scrollTo(target, animate = true)
                    }
                }
                return true
            }
            return false
        }
    }
}

/**
 * Follows [href], a link that an element of the page overlay opens over [rect] on page
 * [pageIndex], as [linkTap] follows a tapped link of that page: [onLinkTap] first, then the
 * viewer for a link inside the document (#41). Returns true when the link was taken.
 */
internal fun followOverlayLink(
    state: KiteDocViewState,
    scope: kotlinx.coroutines.CoroutineScope,
    onLinkTap: ((KiteLinkAction) -> Boolean)?,
    pageIndex: Int,
    href: String,
    rect: KiteRectangle,
    fromScript: Boolean = false,
): Boolean {
    // A book resolves the href to a place in it (#693).
    if (state.document.resolvesHrefs && state.pageAt(pageIndex) != null) {
        return followHref(state, scope, onLinkTap, pageIndex, href, KiteLinkKind.LINK, rect, fromScript)
    }
    // Another page has no paths of its own to resolve, so only an address goes to the host.
    val link = io.github.yuroyami.kitepdf.core.KiteLink(rect, uri = href.takeIf { hasScheme(it) })
    return onLinkTap?.invoke(KiteLinkAction.Plain(link, pageIndex, fromScript = fromScript)) == true || state.offerExternalLink(link.uri, fromScript)
}

/**
 * Convenience entry point: remembers its own state internally. Takes any
 * [KiteDocument], so a [PdfDocument] and an
 * `EpubDocument` both go here.
 *
 * ```kotlin
 * KiteDocView(document = doc, modifier = Modifier.fillMaxSize())          // whole document
 * KiteDocView(document = doc, page = 0, modifier = Modifier.fillMaxWidth()) // one page
 * ```
 *
 * @param page index of the single page to show, counted over the whole
 *   document, or `null` (default) for the whole document as a continuous
 *   vertical scroll. A book that is still laying out shows a placeholder until
 *   the chapters before the page are laid out, and an index outside the
 *   document shows its nearest page, as [KiteDocLayout.SinglePage] does.
 * @param background colour painted behind page content. Ignored when [theme]
 *   is set (the theme owns the paper colour).
 * @param theme optional reading theme: [ReaderTheme.Dark] for night mode,
 *   [ReaderTheme.Sepia], or [ReaderTheme.Light]/null for the author's colours.
 *   Applied at render, so switching is instant (no re-layout).
 * @param selectionEnabled whether the reader may select text. See the
 *   state-based [KiteDocView] for what turning it off removes.
 */
@Composable
public fun KiteDocView(
    document: KiteDocument,
    modifier: Modifier = Modifier,
    page: Int? = null,
    background: Color = Color.White,
    theme: ReaderTheme? = null,
    pageSpacing: Dp = 8.dp,
    selectionEnabled: Boolean = true,
    onPageRendered: ((pageIndex: Int, image: ImageBitmap) -> Unit)? = null,
    onTap: ((Offset) -> Unit)? = null,
    onLinkTap: ((KiteLinkAction) -> Boolean)? = null,
) {
    // No check against pageCount here: for a book it lays out every chapter on this thread (#351).
    KiteDocView(
        state = rememberKiteDocViewState(document),
        modifier = modifier,
        layout = if (page != null) KiteDocLayout.SinglePage(page) else KiteDocLayout.Continuous(),
        colors = KiteDocViewColors(pageBackground = background, theme = theme),
        pageSpacing = pageSpacing,
        selectionEnabled = selectionEnabled,
        onPageRendered = onPageRendered,
        onTap = onTap,
        onLinkTap = onLinkTap,
    )
}

/* ── continuous strip ─────────────────────────────────────────────────────── */

@Composable
private fun ContinuousLayout(
    state: KiteDocViewState,
    layout: KiteDocLayout.Continuous,
    zoomSpec: KiteZoomSpec,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    pageSpacing: Dp,
    userScrollEnabled: Boolean,
    settledZoom: Float,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    chapterPlaceholder: (@Composable (chapter: Int) -> Unit)?,
    onTap: ((Offset) -> Unit)?,
) {
    // The state owns the position: the layout is keyed on the state, a strip on the other axis
    // gets a new list too, each list is seeded from the state, and none saves anything of its own
    // (#345, #346, #352). The seed reads the position live: the outgoing list parks its own only
    // from onDispose, which runs after this composition.
    val orientation = layout.orientation
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    // The strip's size less its padding, each side rounded as the list rounds it, so a page drawn
    // ahead has the size its slot will have.
    val padding = layout.contentPadding
    val viewport = state.viewportSize
    val acrossPx = with(density) { padding.calculateStartPadding(direction).roundToPx() + padding.calculateEndPadding(direction).roundToPx() }
    val alongPx = with(density) { padding.calculateTopPadding().roundToPx() + padding.calculateBottomPadding().roundToPx() }
    val vertical = orientation == Orientation.Vertical
    val crossPx = if (vertical) viewport.width - acrossPx else viewport.height - alongPx
    // With fit PAGE a slot is no longer than the viewport on the scroll axis (#437). Until the
    // viewport has a size the strip waits a frame, so no page draws at a size it never keeps.
    val fitsPages = layout.fit == KitePageFit.PAGE
    if (fitsPages && viewport == IntSize.Zero) return
    val lengthPaddingPx = if (vertical) alongPx else acrossPx
    // The slots ask for it in their measure, so they have their new length in the frame that the view
    // changes its size, where the list goes back to its place (#1041).
    val lengthLimit: () -> Int = remember(state, fitsPages, vertical, lengthPaddingPx) {
        {
            val view = state.viewportSize
            if (fitsPages) ((if (vertical) view.height else view.width) - lengthPaddingPx).coerceAtLeast(1) else Int.MAX_VALUE
        }
    }
    val lengthLimitPx = lengthLimit()
    val crossStartPx = with(density) { (if (vertical) padding.calculateLeftPadding(direction) else padding.calculateTopPadding()).roundToPx() }
    SideEffect {
        state.stripCrossPx = crossPx
        state.stripCrossStartPx = crossStartPx
        state.stripPaddingPx = IntSize(acrossPx, alongPx)
        state.stripLengthLimitPx = lengthLimitPx
    }
    // Whether the strip comes back to where it was parked, with its pan, and does not open on a page.
    val cameBack = remember(orientation) { state.stripParked && state.stripOrientation == orientation }
    val seed = remember(orientation) { state.stripSeed(orientation, crossPx, lengthLimitPx) }
    val listState = remember(orientation) { LazyListState(seed.first, seed.second) }
    // One rasterizer for every slot of the strip and for the pages drawn ahead: the bitmap cache
    // key holds the rasterizer's text measurer, so a slot finds what another slot or the strip
    // drew, as the thumbnail strip does (#437, #391). The viewer makes it for every layout (#660).
    val rasterSpec = renderSpec as? KiteRenderSpec.Rasterized
    val rasterizer = LocalLayoutRasterizer.current
    DisposableEffect(state, listState) {
        // A strip on the other axis starts unpanned: the old pan lies on the axis this one scrolls.
        if (state.stripOrientation.let { it != null && it != orientation }) state.panOffset = Offset.Zero
        state.stripOrientation = orientation
        // The strip reads its axis before the viewer's own effect has set it (#1325).
        state.panAxes = if (vertical) KiteDocViewState.PanAxes.XOnly else KiteDocViewState.PanAxes.YOnly
        val before = when {
            vertical -> padding.calculateTopPadding()
            state.stripAdvancesLeft -> padding.calculateRightPadding(direction)
            else -> padding.calculateLeftPadding(direction)
        }
        val beforePx = with(density) { before.roundToPx() }
        val adapter = LazyListScrollAdapter(listState, state::stripWindow, beforePx, lengthPaddingPx - beforePx)
        state.attachStrip(adapter, seed, cameBack)
        onDispose {
            val view = state.takeIf { it.adapter === adapter }?.currentScrollPosition
            state.park(adapter.currentPage, adapter.leadingPage, adapter.scrollOffsetPx, adapter.leadingSlotLength ?: 0, view)
            if (state.adapter === adapter) state.adapter = null
            state.stripCrossPx = 0
            state.stripLengthLimitPx = Int.MAX_VALUE
        }
    }
    LaunchedEffect(state, listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) state.onUserDrag() }
    }
    // Pages drawn ahead. Compose's own prefetch runs on Android only, so once the strip rests it
    // draws as many slots as prefetchPages past the last slot on screen, then as many before the
    // first, into the bitmap cache with the key their slot asks for at zoom 1. A zoomed strip
    // draws nothing ahead: its slots draw at the zoom. A slot that is composed draws itself (#437).
    val cache = rasterSpec?.let { state.bitmapCacheFor(it.cacheBudgetBytes) }
    // A page drawn ahead is the bitmap its slot then shows from the cache, so it is reported here,
    // once, when it is drawn, as onPageRendered promises for each page and size (#654).
    val onPrefetched by rememberUpdatedState(onPageRendered)
    if (rasterSpec != null && rasterizer != null && cache != null && layout.prefetchPages > 0 && crossPx > 0) {
        LaunchedEffect(state, listState, layout, rasterSpec, colors, rasterizer, cache, crossPx, lengthLimitPx) {
            snapshotFlow {
                val visible = listState.layoutInfo.visibleItemsInfo
                if (listState.isScrollInProgress || visible.isEmpty() || state.zoom != 1f) null
                else visible.first().index to visible.last().index
            }.distinctUntilChanged().collectLatest { window ->
                val (first, last) = window ?: return@collectLatest
                delay(PREFETCH_SETTLE_MS)
                val ahead = (last + 1)..(last + layout.prefetchPages)
                val behind = (first - 1) downTo (first - layout.prefetchPages)
                for (index in ahead + behind) {
                    val page = state.pageAt(index) ?: continue
                    if (state.pageRenderState(index) != null) continue
                    val aspect = kitePageAspect(page)
                    val plan = rasterPlanFor(stripBaseSize(vertical, aspect, crossPx, lengthLimitPx), aspect, 1f, rasterSpec)
                    if (plan.raster == IntSize.Zero) continue
                    val drawn = rasterizer.rasterizeCachedOrNull(
                        cache, page, plan.raster.width, plan.raster.height,
                        colors.pageBackground, plan.hairline, colors.theme, index,
                        skipWidgets = state.scripts != null && page is PdfPage,
                        canvasDecorator = rasterSpec.canvasDecorator,
                        priority = { RasterPriority.NEAR },
                        contentVersion = state.contentVersionOf(page),
                    )
                    backOnComposeThread()
                    if (drawn != null) {
                        state.prefetchedPages = state.prefetchedPages + index
                        if (drawn.fresh) onPrefetched?.invoke(index, drawn.bitmap)
                    }
                }
            }
        }
    }

    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val stripEnds = remember(state) { StripEndsPan(state) }
    // Magnifier-style zoom: scale the whole strip around the viewport centre.
    // The scroll axis stays native (the list keeps scrolling while zoomed);
    // pan covers the cross axis, and the scroll axis at the strip's ends only.
    // Gestures sit OUTSIDE the layer so they see untransformed viewport coordinates.
    Box(
        Modifier
            .fillMaxSize()
            .kiteTransformGestures(state, zoomSpec, scope, onTap)
            .kiteSelectionGestures(state, haptics)
            .nestedScroll(stripEnds)
            .graphicsLayer {
                scaleX = state.zoom
                scaleY = state.zoom
                translationX = state.panOffset.x
                translationY = state.panOffset.y
            },
    ) {
        val pageItem: @Composable androidx.compose.foundation.lazy.LazyItemScope.(Int) -> Unit = { index ->
            val page = state.pageAt(index)
            if (page == null) {
                ChapterGapSlot(state, index, layout.orientation, colors, chapterPlaceholder, inStrip = true, lengthLimit = lengthLimit)
            } else {
                ContinuousPageItem(
                    state = state,
                    page = page,
                    pageIndex = index,
                    orientation = layout.orientation,
                    lengthLimit = lengthLimit,
                    settledZoom = settledZoom,
                    renderSpec = renderSpec,
                    colors = colors,
                    onPageRendered = onPageRendered,
                    pagePlaceholder = pagePlaceholder,
                    rasterizer = rasterizer,
                )
            }
        }
        // The list is the untransformed-space anchor page slots measure their
        // hit-test geometry against (it sits inside the layer, so its
        // coordinates never see zoom/pan).
        val anchored = Modifier.fillMaxSize().layout { measurable, constraints ->
            state.revealParked()
            val list = measurable.measure(constraints)
            // The list has its new place, and nothing has drawn yet.
            state.alignStrip()
            layout(list.width, list.height) { list.place(0, 0) }
        }.onGloballyPositioned { state.contentCoordinates = it }
        // The strip's own scrolling yields to a text selection, the same way
        // the pan gesture does: a selection drag must not scroll the page out
        // from under itself, and the page has to stay put while the user acts
        // on the selected text. A mouse keeps the wheel (#594).
        val listScrollEnabled = userScrollEnabled && !state.selectionHoldsScroll
        when (layout.orientation) {
            Orientation.Vertical -> LazyColumn(
                modifier = anchored,
                state = listState,
                verticalArrangement = Arrangement.spacedBy(pageSpacing),
                userScrollEnabled = listScrollEnabled,
                contentPadding = layout.contentPadding,
            ) {
                items(count = state.itemCount, key = { state.items[it].key }) { pageItem(it) }
            }
            Orientation.Horizontal -> LazyRow(
                modifier = anchored,
                state = listState,
                horizontalArrangement = Arrangement.spacedBy(pageSpacing),
                // Compose reads reverseLayout relative to the app's direction; the layout's is absolute (#1238).
                reverseLayout = layout.reverseLayout != (direction == LayoutDirection.Rtl),
                userScrollEnabled = listScrollEnabled,
                contentPadding = layout.contentPadding,
            ) {
                items(count = state.itemCount, key = { state.items[it].key }) { pageItem(it) }
            }
        }
    }
}

/** One page in the strip: fills the cross axis at its natural aspect ratio, no longer than [lengthLimit]. */
@Composable
private fun androidx.compose.foundation.lazy.LazyItemScope.ContinuousPageItem(
    state: KiteDocViewState,
    page: KitePage,
    pageIndex: Int,
    orientation: Orientation,
    lengthLimit: () -> Int,
    settledZoom: Float,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    /** The strip's rasterizer, which every slot shares, or null for a vector strip. */
    rasterizer: KitePageRasterizer?,
) {
    val aspect = state.aspectOf(page)
    val slotDensity = LocalDensity.current
    val sizing = Modifier.stripSlot(orientation, aspect, lengthLimit) {
        with(slotDensity) {
            (if (orientation == Orientation.Vertical) page.displayWidth else page.displayHeight).dp.roundToPx()
        }
    }
    DisposableEffect(state, pageIndex) {
        onDispose { state.pageGeometry.remove(pageIndex) }
    }
    val reportGeometry = Modifier.onGloballyPositioned { coords ->
        val anchor = state.contentCoordinates?.takeIf { it.isAttached } ?: return@onGloballyPositioned
        state.pageGeometry[pageIndex] = anchor.localBoundingBoxOf(coords, clipBounds = false)
    }
    BoxWithConstraints(sizing.then(reportGeometry)) {
        val density = LocalDensity.current
        // fillParentMax* + aspectRatio normally give tight constraints; the
        // fallback covers unbounded hosts.
        val baseSize = when (orientation) {
            Orientation.Vertical -> {
                val w = if (constraints.hasBoundedWidth) constraints.maxWidth
                else with(density) { page.displayWidth.dp.roundToPx() }
                IntSize(w, (w / aspect).roundToInt().coerceAtLeast(1))
            }
            Orientation.Horizontal -> {
                val h = if (constraints.hasBoundedHeight) constraints.maxHeight
                else with(density) { page.displayHeight.dp.roundToPx() }
                IntSize((h * aspect).roundToInt().coerceAtLeast(1), h)
            }
        }
        // Only a page the reader sees at the zoom draws at the settled zoom. The list lays out at
        // zoom 1, so it composes pages that the zoom has pushed out of view (#376).
        val inView by remember(state, pageIndex) { derivedStateOf { state.inZoomedView(pageIndex) } }
        PageSlotContent(
            state, page, pageIndex, baseSize, if (inView) settledZoom else 1f, renderSpec, colors,
            onPageRendered, pagePlaceholder, Modifier.fillMaxSize(), sharedRasterizer = rasterizer,
        )
    }
}

/**
 * One page drawn into its slot, with the live form and the highlights over it. Every layout
 * draws its pages through here, so each one shows what a script or the reader changed in the
 * form, in both render modes (#358). With a form layer the page itself leaves the file's
 * widgets out, so a cleared or hidden field does not show its old appearance underneath.
 */
@Composable
private fun PageSlotContent(
    state: KiteDocViewState,
    page: KitePage,
    pageIndex: Int,
    baseSize: IntSize,
    settledZoom: Float,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    modifier: Modifier,
    /** A rasterizer that the layout shares between its slots, or null for one of this slot's own. */
    sharedRasterizer: KitePageRasterizer? = null,
) {
    val drawsForm = state.scripts != null && page is PdfPage
    // The page's text, built off the main thread once the reader rests on the page, so a long
    // press on a dense page does not build it on the main thread (#380).
    if (state.selectionEnabled) {
        LaunchedEffect(state, page, pageIndex) {
            snapshotFlow { state.currentPage == pageIndex && state.adapter?.isScrollInProgress != true }.first { it }
            state.prepareText(page)
        }
    }
    val formTextMeasurer = rememberTextMeasurer()
    val formFailure = remember(page) { DrawFailure() }
    val formFonts = remember(page) { arrayOfNulls<HostFontWatch>(1) }
    val strings = LocalKiteViewerStrings.current
    val slot = Modifier
        .fillMaxSize()
        .kiteFormLayer(
            page, state.scripts, formTextMeasurer,
            // The form layer draws at screen resolution, so a hairline is one screen pixel unless the spec says else.
            (renderSpec as? KiteRenderSpec.Vectorized)?.hairlineWidthPx ?: 1f,
            state.formRevision, formFailure, colors.theme, formFonts, hostLines = state.hostTextOffMain,
            edited = { (page as? PdfPage)?.let { state.editedTextOn(it, pageIndex) } },
        )
        .highlightOverlay(state, page, pageIndex, colors)
        // A screen reader names the page, as the page indicator numbers it (#427).
        .semantics {
            contentDescription = strings.page(pageIndex + 1, if (state.isComplete) state.knownPageCount else null)
            role = Role.Image
        }
    val pageOverlay = LocalKitePageOverlay.current
    // Animated images play while the page shows (#939).
    if (state.playsAnimations) AnimatedImages(state, page, pageIndex, rasterized = renderSpec is KiteRenderSpec.Rasterized)
    // Remote pictures of the page's chapter that landed since it painted (#38), and the frames
    // its animated images are on (#939).
    val contentVersion = state.contentVersionOf(page) + state.animationVersionOf(page)
    if (state.playsAnimations && renderSpec is KiteRenderSpec.Vectorized) PlayedVectorMotion(state, page, pageIndex, contentVersion)
    Box(modifier) {
        when (renderSpec) {
            is KiteRenderSpec.Rasterized -> KitePageRaster(
                page, pageIndex, baseSize, settledZoom, renderSpec, colors,
                onPageRendered, pagePlaceholder, slot,
                cache = state.bitmapCacheFor(renderSpec.cacheBudgetBytes),
                drawsFormLayer = drawsForm,
                state = state,
                contentVersion = contentVersion,
                sharedRasterizer = sharedRasterizer,
            )
            is KiteRenderSpec.Vectorized -> KitePageVector(
                page, renderSpec, colors, slot, skipWidgets = drawsForm, magnification = settledZoom,
                imageCache = state.vectorImageCacheFor(renderSpec.imageCacheBudgetBytes),
                contentVersion = contentVersion,
                hostLines = state.hostTextOffMain,
                onScreen = { pageIndex in state.visiblePages },
                motion = { if (state.playsAnimations) state.motionKeptOf(page) else null },
            )
        }
        if (page is PdfPage && state.focusedWidgetBox?.slot == pageIndex) {
            Box(Modifier.fillMaxSize().kiteCaretLayer(page, colors.selectionHighlight, colors.theme, formFailure) { state.editedFieldOn(page, pageIndex) })
        }
        // What a screen reader finds on the page: its text, links and fields at their places (#427).
        PageSemantics(state, page, pageIndex, Modifier.fillMaxSize())
        if (page !is PdfPage && state.showMarkupErrors) KiteMarkupErrorNotice(state, pageIndex)
        // The host's elements, in the page's frame, so the zoom and pan move them with the page (#30).
        if (pageOverlay != null) PageOverlay(page, pageIndex, pageOverlay, Modifier.fillMaxSize())
    }
}

/**
 * Plays the animated images of [page] while its slot is in the viewport (#939). It decodes their
 * frames off the main thread, within [KiteDocViewState.animationMemory] each, and moves them
 * on the frame clock, so the page draws again only when a frame changes. A page that leaves the
 * viewport goes back to its first frames and starts again when it shows, and one whose images
 * played all their loops stays on their last frames. The frames are dropped when the slot goes.
 * An animation too large for that decodes ahead while it plays (#1453).
 * A [rasterized] page shows each frame before the next one is due, so a page that takes longer to
 * draw than a frame lasts drops frames, and does not start its bitmap again until none is shown.
 */
@Composable
private fun AnimatedImages(state: KiteDocViewState, page: KitePage, pageIndex: Int, rasterized: Boolean) {
    // Read while the images play, so they go on where they are when the app changes how the viewer draws (#1412).
    val waitsForBitmap by rememberUpdatedState(rasterized)
    LaunchedEffect(state, page) {
        // A page whose content is out of memory waits for the render that brings it back, and never brings it back itself.
        while (!page.isContentLoaded) {
            kotlinx.coroutines.delay(CONTENT_POLL_MS)
            backOnComposeThread()
        }
        // The page can leave while its frames decode. The check stops the decode, and the release
        // below drops what it kept, so the decode is inside the same try as the frames it gives (#1285).
        var decoding: List<KiteImageAnimation> = emptyList()
        try {
            suspend fun prepared(from: List<KiteImageAnimation>?): List<KiteImageAnimation> = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext().job
                (from ?: runCatching { page.animations }.getOrDefault(emptyList()).also { decoding = it }).filter { animation ->
                    // A decode that fails keeps the first frame, and a decode that is stopped ends here.
                    runCatching { animation.prepare(state.animationMemory) { job.ensureActive() } }.getOrDefault(false)
                        .also { job.ensureActive() }
                }
            }
            val whole = prepared(null)
            backOnComposeThread()
            val animations = decoding
            if (animations.isEmpty()) return@LaunchedEffect
            // The others decode at the size at which they draw, so the page must have drawn (#1453).
            var large = animations - whole.toSet()
            if (large.isNotEmpty()) {
                snapshotFlow { pageIndex in state.visiblePages && (!waitsForBitmap || state.isDrawn(page)) }.first { it }
                backOnComposeThread()
                repeat(2) { withFrameMillis { } }
                large = large - prepared(large).toSet()
                backOnComposeThread()
            }
            while (true) {
                snapshotFlow { pageIndex in state.visiblePages }.first { it }
                coroutineScope {
                    val ahead = large.map { launch { decodeAhead(it, state.animationMemory) } }
                    val start = withFrameMillis { it }
                    var elapsed = 0L
                    while (pageIndex in state.visiblePages) {
                        var changed = false
                        for (a in animations) if (a.advanceTo(elapsed)) changed = true
                        if (changed) state.showAnimationFrames(page, animations)
                        // Every loop played: the last frames stay until the slot goes. An animation whose
                        // decode has not begun yet counts as finished too, so its decode must have ended.
                        if (ahead.all { it.isCompleted } && animations.all { it.isFinished(elapsed) }) awaitCancellation()
                        if (waitsForBitmap) {
                            snapshotFlow { !waitsForBitmap || state.isDrawn(page) || pageIndex !in state.visiblePages }.first { it }
                            backOnComposeThread()
                        }
                        elapsed = withFrameMillis { it } - start
                    }
                    for (job in ahead) job.cancelAndJoin()
                }
                backOnComposeThread()
                for (a in animations) a.rewind()
                state.showAnimationFrames(page, animations)
            }
        } finally {
            for (a in decoding) a.release()
            state.forgetAnimationFrames(page)
        }
    }
}

/**
 * Decodes the frames of [animation] ahead of the one that shows, in [memory] bytes, until it has
 * played or the caller is cancelled (#1453). The decode waits for the player on a thread of its own.
 * Where there is one thread only, it stops when the memory is full, and starts again as frames go.
 */
private suspend fun decodeAhead(animation: KiteImageAnimation, memory: Long) {
    withContext(newScriptLane()) {
        val job = currentCoroutineContext().job
        while (true) {
            val plays = runCatching {
                animation.decodeAhead(memory, { job.ensureActive() }) {
                    job.ensureActive()
                    pauseThread()
                }
            }.getOrDefault(false)
            job.ensureActive()
            if (!plays || animation.isFinished(0)) return@withContext
            kotlinx.coroutines.delay(AHEAD_POLL_MS)
        }
    }
}

/** How often a target with one thread looks for room to decode more frames. */
private const val AHEAD_POLL_MS = 50L

/** How often a page waits to see its content back in memory before it plays its animated images (#939). */
internal const val CONTENT_POLL_MS = 250L

/* ── snap pager ───────────────────────────────────────────────────────────── */

@Composable
private fun PagedLayout(
    state: KiteDocViewState,
    layout: KiteDocLayout.Paged,
    zoomSpec: KiteZoomSpec,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    pageSpacing: Dp,
    userScrollEnabled: Boolean,
    settledZoom: Float,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    chapterPlaceholder: (@Composable (chapter: Int) -> Unit)?,
    onTap: ((Offset) -> Unit)?,
    wheel: WheelPaging,
) {
    // Seeded from the state and saving nothing of its own; see ContinuousLayout's seed comment.
    val pagerState = remember {
        PagerState(currentPage = state.currentPage.coerceIn(0, (state.itemCount - 1).coerceAtLeast(0))) { state.itemCount }
    }
    val pagerAdapter = remember(pagerState) { PagerScrollAdapter(pagerState) }
    DisposableEffect(state, pagerAdapter) {
        state.adapter = pagerAdapter
        state.appearOn(pagerAdapter.landedSlot)
        onDispose {
            state.park(pagerAdapter.currentPage)
            if (state.adapter === pagerAdapter) state.adapter = null
        }
    }
    LaunchedEffect(state, pagerAdapter) {
        pagerState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    pagerAdapter.dragging = true
                    state.onUserDrag()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> pagerAdapter.dragging = false
            }
        }
    }
    // Landing on another page recentres the pan (and, per spec, the zoom), see KiteDocViewState.land.
    LaunchedEffect(state, pagerState) { snapshotFlow { pagerState.settledPage }.collect { state.land(it) } }

    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    // A drag past the edge of a zoomed page turns it, the way this pager turns (#410).
    val direction = LocalLayoutDirection.current
    val pageTurn = remember(layout) {
        // reverseLayout is absolute: the book's direction, not the app's (#652). It turns a vertical pager around too (#1322).
        PageTurn(layout.orientation, reversed = layout.reverseLayout, spread = false)
    }
    ReportPagePlaces(state, fitWidth = layout.fit == KitePageFit.WIDTH, inPager = true)
    val zoomedSlot by remember(state) { derivedStateOf { state.zoomedSlot } }
    val pagerPlace = remember { NodePlace() }
    val pageContent: @Composable (Int) -> Unit = { index ->
        val isCurrent = index == pagerState.currentPage
        val page = state.pageAt(index)
        val pagePlace = remember { NodePlace() }
        val pageTap = remember(pagePlace, onTap) { pagerTap(pagerPlace, pagePlace, onTap) }
        if (page == null) {
            // The same taps and zoom gestures as a page, so a host's onTap still works here (#409).
            ChapterGapSlot(
                state, index, Orientation.Vertical, colors, chapterPlaceholder, letterboxed = true,
                gestures = (if (isCurrent) pagePlace.modifier.kiteTransformGestures(state, zoomSpec, scope, pageTap) else Modifier).kiteWheelOnPage(wheel),
                zoom = if (isCurrent) ({ state.zoom }) else NO_ZOOM,
                pan = if (isCurrent) ({ state.panOffset }) else NO_PAN,
            )
        } else PageBox(
            page = page,
            pageIndex = index,
            zoom = if (isCurrent) ({ state.zoom }) else NO_ZOOM,
            pan = if (isCurrent) ({ state.panOffset }) else NO_PAN,
            gestures = (if (isCurrent) {
                pagePlace.modifier.kiteTransformGestures(state, zoomSpec, scope, pageTap, pageTurn.takeIf { userScrollEnabled }).kiteSelectionGestures(state, haptics)
            } else Modifier).kiteWheelOnPage(wheel),
            settledZoom = if (isCurrent) settledZoom else 1f,
            renderSpec = renderSpec,
            colors = colors,
            onPageRendered = onPageRendered,
            pagePlaceholder = pagePlaceholder,
            state = state,
            geometryInto = if (isCurrent) state else null,
            fitWidth = layout.fit == KitePageFit.WIDTH,
            inPager = true,
            atLeast = if (isCurrent) zoomedSlot else IntSize.Zero,
        )
    }
    // While the zoomed page overflows the viewport, the pager's own swipe is off so
    // one-finger drags pan the page; paging stays available through
    // KiteDocViewState (nav widgets). An
    // active text selection takes the swipe away too, so the page cannot turn
    // under a selection drag.
    // Read through a derived state, so a zoom frame recomposes the pager only when the flag flips (#373).
    val overflows by remember(state) { derivedStateOf { state.overflows } }
    // A page turn that code started keeps the pager's drag off, so a tap during it reaches the page (#455).
    val turning by remember(pagerAdapter) { derivedStateOf { pagerAdapter.isTurning } }
    // A page the reader cannot pan does not take the swipe away, or a drag would reach neither (#648).
    val pagerScrollEnabled = userScrollEnabled && !(overflows && zoomSpec.panEnabled) && !state.isSelectionActive && !turning
    val pagerModifier = Modifier.fillMaxSize().then(pagerPlace.modifier).kiteStrayTaps(onTap)
    when (layout.orientation) {
        Orientation.Horizontal -> HorizontalPager(
            state = pagerState,
            modifier = pagerModifier,
            pageSpacing = pageSpacing,
            beyondViewportPageCount = layout.offscreenPages,
            userScrollEnabled = pagerScrollEnabled,
            // A slot is shorter than the view only where the parent gives no bound (#1315).
            verticalAlignment = Alignment.Top,
            // Compose reads reverseLayout relative to the app's direction; the layout's is absolute (#652).
            reverseLayout = layout.reverseLayout != (direction == LayoutDirection.Rtl),
            // Semantic keys: a chapter landing before the reader re-anchors
            // the pager on the same content at measure time (issue #5).
            key = { state.items[it].key },
        ) { pageContent(it) }
        Orientation.Vertical -> VerticalPager(
            state = pagerState,
            modifier = pagerModifier,
            pageSpacing = pageSpacing,
            beyondViewportPageCount = layout.offscreenPages,
            userScrollEnabled = pagerScrollEnabled,
            horizontalAlignment = AbsoluteAlignment.Left,
            reverseLayout = layout.reverseLayout,
            key = { state.items[it].key },
        ) { pageContent(it) }
    }
}

/* ── single fixed page ────────────────────────────────────────────────────── */

@Composable
private fun SinglePageLayout(
    state: KiteDocViewState,
    layout: KiteDocLayout.SinglePage,
    zoomSpec: KiteZoomSpec,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    settledZoom: Float,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    chapterPlaceholder: (@Composable (chapter: Int) -> Unit)?,
    onTap: ((Offset) -> Unit)?,
) {
    // The index counts the pages of the whole document, as for a PDF, not the slots of the strip.
    // Each chapter that lands recomposes this: a book that is still laying out places the page
    // once the chapters before it are ready, and shows a placeholder until then (#336).
    val known = state.knownPageCount
    val wanted = when {
        layout.pageIndex < 0 -> 0
        state.isComplete && layout.pageIndex >= known -> (known - 1).coerceAtLeast(0)
        else -> layout.pageIndex
    }
    if (wanted != layout.pageIndex) {
        remember(layout.pageIndex, wanted) {
            io.github.yuroyami.kitepdf.core.kiteWarn {
                "SinglePage(${layout.pageIndex}) is outside the document's $known page(s); showing page $wanted"
            }
        }
    }
    val slot = state.document.locationOf(wanted)?.let { state.slotFor(it) }?.takeIf { it >= 0 }
        ?: state.firstPendingSlot()
        ?: 0
    DisposableEffect(state, slot) {
        val adapter = FixedPageAdapter(slot)
        state.adapter = adapter
        onDispose {
            state.park(adapter.currentPage)
            if (state.adapter === adapter) state.adapter = null
        }
    }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    ReportPagePlaces(state, fitWidth = false, inPager = false)
    val only = state.pageAt(slot)
    if (only == null) {
        // The same taps and zoom gestures as a page, so a host's onTap still works here (#409).
        ChapterGapSlot(
            state, slot, Orientation.Vertical, colors, chapterPlaceholder, letterboxed = true,
            gestures = Modifier.kiteTransformGestures(state, zoomSpec, scope, onTap),
            zoom = { state.zoom },
            pan = { state.panOffset },
        )
        return
    }
    // Each page has a slot of its own, as in a pager: the bitmap and the size of the old page stayed
    // on screen, stretched, while the new one drew (#1314). It goes by the page and not by the slot
    // number, which a chapter landing before the page moves.
    key(state.anchorAt(slot)) {
        PageBox(
            page = only,
            pageIndex = slot,
            zoom = { state.zoom },
            pan = { state.panOffset },
            gestures = Modifier.kiteTransformGestures(state, zoomSpec, scope, onTap).kiteSelectionGestures(state, haptics),
            settledZoom = settledZoom,
            renderSpec = renderSpec,
            colors = colors,
            onPageRendered = onPageRendered,
            pagePlaceholder = pagePlaceholder,
            state = state,
            geometryInto = state,
        )
    }
}

/* ── shared page slot (paged/single): letterbox fit + transform ───────────── */

/** The zoom and the pan of a pager slot that is not on screen: none. */
private val NO_ZOOM: () -> Float = { 1f }
private val NO_PAN: () -> androidx.compose.ui.geometry.Offset = { androidx.compose.ui.geometry.Offset.Zero }

/** Tells [state] where a slot of [PageBox] draws its page, for any page and size of the view. */
@Composable
private fun ReportPagePlaces(state: KiteDocViewState, fitWidth: Boolean, inPager: Boolean) {
    val density = LocalDensity.current
    DisposableEffect(state, fitWidth, inPager, density) {
        val places: (Int, IntSize) -> Rect? = { slot, view ->
            state.pageAt(slot)?.let { page ->
                val bounds = state.boundsIn(view)
                val fit = slotFit(state, page, bounds.width, bounds.height, fitWidth, density)
                // A slot of a pager is as long as its page where the parent gives no bound, and starts at the edge.
                pagePlace(
                    fit,
                    if (inPager && bounds.width == Constraints.Infinity) fit.width else view.width,
                    if (inPager && bounds.height == Constraints.Infinity) fit.height else view.height,
                )
            }
        }
        state.placeIn = places
        onDispose { if (state.placeIn === places) state.placeIn = null }
    }
}

/** The size of a page of [aspect] in a slot of [width] by [height]: whole, or as wide as the slot with [fitWidth] ([KitePageFit.WIDTH]). */
private fun pageFit(width: Int, height: Int, aspect: Float, fitWidth: Boolean): IntSize =
    if (fitWidth && width > 0 && height > 0) {
        // As a Float first: a very long page overflows an Int.
        IntSize(width, (width / aspect).coerceIn(1f, Int.MAX_VALUE / 2f).toInt())
    } else fitWithin(width, height, aspect)

/**
 * The size of [page] in a slot of [width] by [height], either of which is [Constraints.Infinity] in
 * a parent that scrolls on that axis. The page is then as long there as its shape asks for (#1315).
 */
private fun slotFit(state: KiteDocViewState, page: KitePage, width: Int, height: Int, fitWidth: Boolean, density: Density): IntSize {
    val aspect = state.aspectOf(page)
    if (width != Constraints.Infinity || (height != Constraints.Infinity && !fitWidth)) return pageFit(width, height, aspect, fitWidth)
    val own = with(density) { page.displayWidth.dp.roundToPx() }.coerceAtLeast(1)
    return IntSize(own, (own / aspect).coerceIn(1f, Int.MAX_VALUE / 2f).toInt())
}

/** Where a page of size [fit] sits in a slot of [width] by [height]: in the middle, or at the top when it is taller (#505). */
private fun pagePlace(fit: IntSize, width: Int, height: Int): Rect? {
    if (fit == IntSize.Zero) return null
    val left = (width - fit.width) / 2f
    val top = if (fit.height > height) 0f else (height - fit.height) / 2f
    return Rect(left, top, left + fit.width, top + fit.height)
}

@Composable
private fun PageBox(
    page: KitePage,
    pageIndex: Int,
    /** The zoom and the pan of the slot's layer, read by the layer itself, so a gesture frame recomposes nothing (#373). */
    zoom: () -> Float,
    pan: () -> androidx.compose.ui.geometry.Offset,
    gestures: Modifier,
    settledZoom: Float,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    /** The state whose search highlights this slot paints. */
    state: KiteDocViewState,
    /** The state to report hit-test geometry into (the on-screen slot only). */
    geometryInto: KiteDocViewState? = null,
    /** Fits the page to the width, its top at the top when it is taller than the slot ([KitePageFit.WIDTH]). */
    fitWidth: Boolean = false,
    /** Whether the slot is one of a pager, whose pages start at the edge of an axis with no bound (#1315). */
    inPager: Boolean = false,
    /** The least size of the slot on an axis with no bound, see [KiteDocViewState.zoomedSlot]. */
    atLeast: IntSize = IntSize.Zero,
) {
    if (geometryInto != null) {
        DisposableEffect(geometryInto, pageIndex) {
            onDispose { geometryInto.pageGeometry.remove(pageIndex) }
        }
    }
    BoxWithConstraints(
        Modifier
            .atLeast(atLeast)
            .fillMaxSize()
            .then(gestures)
            // A page taller than its slot, or a zoomed one, ends at the slot: a vertical pager drew the
            // rest of it over the page beside it (#1370).
            .clipToBounds()
            .graphicsLayer {
                val z = zoom()
                val p = pan()
                scaleX = z
                scaleY = z
                translationX = p.x
                translationY = p.y
            },
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        // A parent that scrolls gives an axis no bound. The slot is then as long as the page on it (#1315).
        val fit = slotFit(state, page, constraints.maxWidth, constraints.maxHeight, fitWidth, density)
        val freeWidth = inPager && !constraints.hasBoundedWidth
        val freeHeight = inPager && !constraints.hasBoundedHeight
        val slotWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else if (freeWidth) fit.width else maxOf(constraints.minWidth, fit.width)
        val slotHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else if (freeHeight) fit.height else maxOf(constraints.minHeight, fit.height)
        val tall = fit.height > slotHeight
        // The page rect in untransformed viewport space follows directly from the constraints, no
        // coordinates walk needed (the layer above never affects it).
        val rect = pagePlace(fit, slotWidth, slotHeight)
        if (geometryInto != null && rect != null) SideEffect { geometryInto.pageGeometry[pageIndex] = rect }
        if (fit != IntSize.Zero) {
            val dpSize = with(density) { DpSize(fit.width.toDp(), fit.height.toDp()) }
            val placed = if (tall) Modifier.wrapContentSize(Alignment.TopCenter, unbounded = true) else {
                Modifier.align(BiasAbsoluteAlignment(if (freeWidth) -1f else 0f, if (freeHeight) -1f else 0f))
            }
            PageSlotContent(
                state, page, pageIndex, fit, settledZoom, renderSpec, colors,
                onPageRendered, pagePlaceholder, placed.size(dpSize),
                sharedRasterizer = LocalLayoutRasterizer.current,
            )
        }
    }
}

/** Gives what it lays out at least [size], as far as the parent lets it. */
private fun Modifier.atLeast(size: IntSize): Modifier = if (size == IntSize.Zero) this else layout { measurable, constraints ->
    val placeable = measurable.measure(
        constraints.copy(
            minWidth = maxOf(constraints.minWidth, minOf(size.width, constraints.maxWidth)),
            minHeight = maxOf(constraints.minHeight, minOf(size.height, constraints.maxHeight)),
        ),
    )
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/* ── the raster slot: bitmap-once-per-bucket, placeholder while pending ───── */

/**
 * Draws [page] as a cached bitmap sized for [baseSize] (its on-screen px at
 * zoom 1) × the active raster scale. Re-rasterizes only when the bucket
 * (size, settled zoom, quality, colours) changes.
 */
@Composable
private fun KitePageRaster(
    page: KitePage,
    pageIndex: Int,
    baseSize: IntSize,
    settledZoom: Float,
    spec: KiteRenderSpec.Rasterized,
    colors: KiteDocViewColors,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    modifier: Modifier,
    /** The state-owned bitmap LRU; null renders uncached. */
    cache: PageBitmapCache? = null,
    /** True when a form layer draws this page's widgets, so the bitmap must leave them out. */
    drawsFormLayer: Boolean = false,
    /** Where the page's render state goes, and its retry count comes from. */
    state: KiteDocViewState? = null,
    /** What the page paints besides the viewer's settings; a new value draws it again (#38). */
    contentVersion: Int = 0,
    /** A rasterizer that the layout shares between its slots, or null for one of this slot's own (#437). */
    sharedRasterizer: KitePageRasterizer? = null,
) {
    // The spec's long-side cap is the sizing authority in this path, so the
    // rasterizer's pixel ceiling must never undercut maxBitmapLongSide².
    val rasterizer = sharedRasterizer ?: rememberKitePageRasterizer(
        maxOf(
            KITE_DEFAULT_MAX_RASTER_PIXELS,
            spec.maxBitmapLongSide.toLong() * spec.maxBitmapLongSide,
        ),
    )
    if (state != null) rasterizer.textOffMain = state.hostTextOffMain
    if (state != null && sharedRasterizer == null) state.RegisterRasterizer(rasterizer)
    val onRendered by rememberUpdatedState(onPageRendered)

    // The slot's size reaches the raster size only once it stops changing: a window drag, a split
    // screen or an animated size would start a raster per frame at sizes never used again. The
    // bitmap on screen is scaled into the slot meanwhile, and a first size is taken at once (#390).
    val latestBase by rememberUpdatedState(baseSize)
    val settledBase by produceState(baseSize, page) {
        snapshotFlow { latestBase }.collectLatest { size ->
            if (size == value) return@collectLatest
            if (value.width > 0 && value.height > 0) {
                delay(RESIZE_SETTLE_DEBOUNCE_MS)
                backOnComposeThread()
            }
            value = size
        }
    }

    val plan = rasterPlanFor(settledBase, kitePageAspect(page), settledZoom, spec)
    val raster = plan.raster
    val hairline = plan.hairline

    // The page the shown bitmap belongs to, so a failed upgrade keeps it for that page only.
    val shownFor = remember { arrayOfNulls<KitePage>(1) }
    val dissolve = remember { PageDissolve() }
    var render by remember { mutableStateOf(KitePageRenderState.Loading) }
    val retry = state?.retriesOf(pageIndex) ?: 0
    val plays = state?.playsAnimations == true
    // Keyed on the paper the page is drawn on, so a background change that a theme hides renders nothing again (#394).
    val paper = paperColor(colors.pageBackground, colors.theme)
    // Keyed on the rasterizer too: a new font environment gives a new one, and the text renders again (#421).
    val rastered by produceState<PageRaster?>(null, page, raster, paper, colors.theme, hairline, cache, drawsFormLayer, spec.canvasDecorator, retry, rasterizer, contentVersion, plays) {
        // Off the main thread: a 10-30ms page raster on the UI thread
        // janks scroll and pinch. The rasterizer runs two pages at once, a page on
        // screen before a page drawn ahead (#370); the bitmap cache turns scroll-back
        // into a lookup, and neighbour prefetch (KiteDocLayout.Paged offscreenPages)
        // hides first-render latency.
        // rasterizeCachedOrNull carries the mandatory failure guard: an
        // exception escaping produceState aborts the HOST APP.
        if (raster == IntSize.Zero) {
            value = null
            state?.noteDrawn(page, contentVersion)
            return@produceState
        }
        render = KitePageRenderState.Loading
        // A page that moves starts with the frame of its time, so its still picture does not flash
        // first (#1378). Its frames are never asked for again, so they stay out of the cache. A page that
        // is in the cache and has not moved yet shows at once, and is asked whether it moves after that.
        val ready = if (state?.motionKeptOf(page) != null) null else rasterizer.cachedOrNull(
            cache, page, raster.width, raster.height, colors.pageBackground, hairline, colors.theme,
            skipWidgets = drawsFormLayer, canvasDecorator = spec.canvasDecorator, contentVersion = contentVersion,
        )
        val known = if (ready == null && page.isContentLoaded) state?.playedMotionOf(page) else null
        suspend fun draw(drawn: KitePage, store: PageBitmapCache?): PageRaster? {
            val result = rasterizer.rasterizeCachedOrNull(
                store, drawn, raster.width, raster.height,
                colors.pageBackground, hairline, colors.theme, pageIndex,
                skipWidgets = drawsFormLayer,
                canvasDecorator = spec.canvasDecorator,
                priority = { rasterPriorityOf(state, pageIndex) },
                contentVersion = contentVersion,
            )
            backOnComposeThread()
            return result
        }
        var time = known?.timeNow() ?: 0L
        val result = ready ?: if (known != null) draw(known.motion.at(time), null) else draw(page, cache)
        if (known != null && result != null) known.bitmap = result.bitmap
        // The next frame of an animated image, or a page that a script draws again, follows the one
        // before it as in a browser. A fade for each would never end (#1302).
        if (result != null) dissolve.landed(listOf(page, raster, paper, colors.theme, hairline, drawsFormLayer, spec.canvasDecorator, rasterizer))
        // A failed upgrade, such as a crisp-zoom raster out of memory, keeps the last good
        // bitmap of this page instead of blanking it, and says it failed (#430).
        value = when {
            result != null -> result.also { shownFor[0] = page }
            shownFor[0] === page -> value?.copy(fresh = false)
            else -> null
        }
        render = if (result != null) KitePageRenderState.Ready else KitePageRenderState.Failed
        state?.noteDrawn(page, contentVersion)
        if (state == null || result == null) return@produceState
        val moving = known ?: state.playedMotionOf(page) ?: return@produceState
        val visible = { pageIndex in state.visiblePages }
        suspend fun frame(at: KitePage): Boolean = draw(at, null)?.let { moving.bitmap = it.bitmap } != null
        if (known == null) {
            snapshotFlow(visible).first { it }
            backOnComposeThread()
            time = moving.timeAt(withFrameMillis { it })
            if (!frame(moving.motion.at(time))) return@produceState
        }
        moving.play(time, visible) { frame(it) }
    }
    val shownRender = render
    if (state != null) {
        DisposableEffect(state, page) {
            onDispose {
                state.noteDrawn(page, null)
                state.motionKeptOf(page)?.bitmap = null
            }
        }
        SideEffect { state.noteRender(pageIndex, shownRender) }
        DisposableEffect(state, pageIndex) { onDispose { state.noteRender(pageIndex, null) } }
    }
    val bitmap = rastered?.bitmap
    // A font that lands for characters the page drew as boxes draws the page again (#595).
    WatchHostFonts(rastered?.fonts, state, page)

    // The page at this zoom in full, which the long-side cap may have cut down. When it has, the
    // part on screen is drawn again at full resolution in tiles, so deep zoom and a tall page stay
    // sharp (#375).
    val full = IntSize((settledBase.width * plan.scale).roundToInt(), (settledBase.height * plan.scale).roundToInt())
    val tiled = state != null && bitmap != null && (full.width > raster.width + 1 || full.height > raster.height + 1)

    // onPageRendered fires only on FRESH rasterization, never on cache hits.
    ReportFreshRaster(rastered) { bmp -> onRendered?.invoke(pageIndex, bmp) }
    // The paper is part of every bitmap, so a translucent one must not lie on another (#1302, #1320).
    val opaque = paper.alpha >= 1f
    var tilePlaces by remember { mutableStateOf<TilePlaces?>(null) }
    Box(modifier) {
        val moving = if (plays) state?.motionKeptOf(page) else null
        PageBitmap(
            bitmap, dissolve, opaque, pageIndex, colors, pagePlaceholder,
            if (opaque) Modifier else Modifier.drawWithContent {
                // The frame of a page that moves replaces the bitmap, as a tile does its part.
                if (moving?.bitmap != null) return@drawWithContent
                val holes = tilePlaces?.path(size)
                if (holes == null) drawContent() else clipPath(holes, ClipOp.Difference) { this@drawWithContent.drawContent() }
            },
        )
        if (moving != null) {
            // Over the bitmap of the slot and without its fade. The frame is read in the draw, so a
            // frame composes nothing, and the last one stays until the next is there (#1378).
            Canvas(Modifier.fillMaxSize()) {
                moving.bitmap?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())) }
            }
        }
        // The tiles of a page that moves would be old before they show, so they wait until it stands still.
        val tiledPage = if (moving == null) page else moving.still
        if (tiled && state != null && tiledPage != null) {
            // A tile draws at the full size, with quality raster pixels to a screen pixel, not at the
            // capped bitmap's ratio, so its hairline follows its own ratio (#665).
            val visualWidth = settledBase.width * (plan.scale / spec.quality)
            val tileHairline = if (spec.preserveHairlines && visualWidth > 0f) max(1f, full.width / visualWidth) else 1f
            PageTiles(
                tiledPage, pageIndex, state, full, settledBase, rasterizer, cache,
                paper, colors, tileHairline, drawsFormLayer, spec.canvasDecorator, contentVersion,
                onPlaces = { tilePlaces = it },
            )
        }
    }
}

/** The raster a slot draws for a page: its size, the hairline width it draws with, and the scale from slot to raster. */
internal class RasterPlan(val raster: IntSize, val hairline: Float, val scale: Float)

/**
 * The raster a slot of [base] px draws for a page of [aspect] at [zoom] under [spec]. The strip
 * computes it from the viewport for a page it draws ahead, so that bitmap has the key its slot
 * asks for (#437).
 */
internal fun rasterPlanFor(base: IntSize, aspect: Float, zoom: Float, spec: KiteRenderSpec.Rasterized): RasterPlan {
    // A zoom that is not finite never reaches here, but the raster size must not round NaN (#338).
    val zoomScale = if (zoom.isFinite()) zoom.coerceAtLeast(0.01f) else 1f
    // Pinches that settle near each other share one raster: the zoom rounds up to a bucket (#375).
    val bucket = zoomBucket(zoomScale)
    val scale = spec.quality * bucket
    // A side that rounds below one pixel keeps one, so every accepted quality gives a page (#422).
    val raster = fitWithin(
        (base.width * scale).roundToInt().coerceAtLeast(if (base.width > 0) 1 else 0),
        (base.height * scale).roundToInt().coerceAtLeast(if (base.height > 0) 1 else 0),
        aspect,
        spec.maxBitmapLongSide,
    )
    // Hairline compensation: the engine draws a zero-width stroke 1 *raster* px wide
    // and floors other strokes at a fifth of that. When the raster is larger than its
    // final on-screen size (supersampling), both must grow by the same ratio or
    // sub-pixel strokes fade in the downscale. (Upscaling can only thicken them, so 1 is safe.)
    // The bucket stands for the zoom here too, so the hairline, part of the raster key, is the same
    // across the bucket. A hairline then shows at most a sixth thinner than one screen pixel.
    val visualWidth = base.width * bucket
    val hairline = if (spec.preserveHairlines && visualWidth > 0f) max(1f, raster.width / visualWidth) else 1f
    return RasterPlan(raster, hairline, scale)
}

/**
 * What the bitmap of a slot goes through as new ones land: [under] shows in full, null for the
 * placeholder, and [over] fades in on it. The old bitmap keeps its full alpha until the new one
 * covers it, since two half-transparent ones let what is behind the page through (#1302).
 */
private class PageDissolve {
    var under: ImageBitmap? by mutableStateOf(null)
    var over: ImageBitmap? by mutableStateOf(null)
    val alpha = Animatable(1f)

    private var drawnWith: List<Any?>? = null
    private var fades = true

    /** A raster landed, drawn with [inputs]. One that differs from the last in the content of the page alone does not fade. */
    fun landed(inputs: List<Any?>) {
        fades = inputs != drawnWith
        drawnWith = inputs
    }

    /** Brings [bitmap] on screen, with a fade where the last raster asks for one and it is [opaque]. */
    suspend fun show(bitmap: ImageBitmap?, opaque: Boolean) {
        // A fade that a newer bitmap cut short ends here.
        over?.let { under = it }
        over = null
        if (bitmap === under) return
        if (bitmap != null && opaque && fades) {
            alpha.snapTo(0f)
            over = bitmap
            alpha.animateTo(1f, tween(durationMillis = PAGE_FADE_MS))
        }
        under = bitmap
        over = null
    }
}

/** The page's whole bitmap, faded in once it lands, or the placeholder until then. */
@Composable
private fun PageBitmap(
    bitmap: ImageBitmap?,
    dissolve: PageDissolve,
    /** False with a translucent paper, which would show twice in a fade, so the new bitmap replaces the old one. */
    opaque: Boolean,
    pageIndex: Int,
    colors: KiteDocViewColors,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    modifier: Modifier,
) {
    LaunchedEffect(bitmap, opaque) { dissolve.show(bitmap, opaque) }
    Box(Modifier.fillMaxSize().then(modifier)) {
        val under = dissolve.under
        if (under != null) {
            // The raster has the page's shape up to rounding, so it fills the slot. Fitted, a
            // raster of a pixel or two kept its rounded shape and drew as a sliver (#422).
            Canvas(Modifier.fillMaxSize()) { drawImage(under, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())) }
        } else if (pagePlaceholder != null) {
            pagePlaceholder(pageIndex)
        } else {
            // The theme's paper, so night mode does not flash white before a page lands (#419).
            Box(Modifier.fillMaxSize().background(paperColor(colors.pageBackground, colors.theme)))
        }
        // Read in the draw, so a fade draws frames and composes none. The alpha is the paint's own:
        // a layer would hold the bitmap at the slot's resolution, soft while the page is zoomed.
        dissolve.over?.let { over ->
            Canvas(Modifier.fillMaxSize()) { drawImage(over, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), alpha = dissolve.alpha.value) }
        }
    }
}

/** The tiles that are ready on a page, and where they lie in its slot, whose pixels the page's own scale by [sx] and [sy]. */
private class TilePlaces(private val bitmaps: Map<IntRect, ImageBitmap>, private val sx: Float, private val sy: Float) {

    /** The place of [tile]. Two tiles that meet round their shared edge the same way, so no seam shows between them. */
    fun placeOf(tile: IntRect): IntRect = IntRect(
        (tile.left / sx).roundToInt(), (tile.top / sy).roundToInt(), (tile.right / sx).roundToInt(), (tile.bottom / sy).roundToInt(),
    )

    /** The part of a slot of [size] that tiles cover, or null for none. */
    fun path(size: Size): Path? {
        if (bitmaps.isEmpty() || size.isEmpty()) return null
        val path = Path()
        for (tile in bitmaps.keys) {
            val place = placeOf(tile)
            if (place.width > 0 && place.height > 0) path.addRect(Rect(place.left.toFloat(), place.top.toFloat(), place.right.toFloat(), place.bottom.toFloat()))
        }
        return path
    }
}

/**
 * The part of [page] on screen, drawn at the full resolution [full] in tiles of [TILE_PX]
 * pixels over the page's capped bitmap, in a slot of [slot] pixels (#375). The tiles follow
 * a pan once it rests, the tile nearest the middle of the view first. They go through the
 * render gate and the bitmap cache like a page, so a tile that scrolls back is a lookup.
 */
@Composable
private fun PageTiles(
    page: KitePage,
    pageIndex: Int,
    state: KiteDocViewState,
    full: IntSize,
    slot: IntSize,
    rasterizer: KitePageRasterizer,
    cache: PageBitmapCache?,
    paper: Color,
    colors: KiteDocViewColors,
    hairline: Float,
    drawsFormLayer: Boolean,
    canvasDecorator: KiteCanvasDecorator?,
    contentVersion: Int,
    /** Hears where the tiles lie, and null once they go, so a translucent page can leave them out (#1320). */
    onPlaces: (TilePlaces?) -> Unit,
) {
    if (slot.width <= 0 || slot.height <= 0 || full.width <= 0 || full.height <= 0) return
    // The part on screen, once the view rests on it: a pan does not start tiles on every frame.
    val shown by produceState<Rect?>(null, state, pageIndex) {
        snapshotFlow { state.visiblePartOf(pageIndex) }.collectLatest { part ->
            delay(TILE_SETTLE_MS)
            backOnComposeThread()
            value = part
        }
    }
    val sx = full.width.toFloat() / slot.width
    val sy = full.height.toFloat() / slot.height
    val tiles = remember(shown, full, slot) { shown?.let { tilesOver(it, sx, sy, full) }.orEmpty() }
    // The tiles follow every input the whole page follows: a form layer that comes or goes, or a
    // rasterizer of a new font environment, drops the tiles drawn under the old one (#662).
    val bitmaps = remember(page, full, paper, colors.theme, hairline, drawsFormLayer, rasterizer, canvasDecorator, contentVersion) { mutableStateMapOf<IntRect, ImageBitmap>() }
    // The tiles share the converted images, so an image over several tiles converts once for the zoom (#1300).
    val images = remember(page, full) { io.github.yuroyami.kitepdf.core.render.KiteBitmapCache<ImageBitmap>(TILE_IMAGE_BYTES) }
    DisposableEffect(images) { onDispose { images.clear() } }
    LaunchedEffect(page, full, tiles, paper, colors.theme, hairline, drawsFormLayer, rasterizer, canvasDecorator, contentVersion) {
        // A tile that left the view gives its memory back; the cache keeps it for a return.
        bitmaps.keys.retainAll(tiles.toSet())
        if (shown == null) return@LaunchedEffect
        // tilesOver gives the tiles nearest the middle of the view first.
        val missing = tiles.filterNot { it in bitmaps }
        // They also share one decode of an image too large for the document's cache (#1049).
        val held = if (missing.size > 1) (state.document as? io.github.yuroyami.kitepdf.PdfDocument)?.keepLargeImage() else null
        try {
            for (tile in missing) {
                val result = rasterizer.rasterizeCachedOrNull(
                    cache, page, full.width, full.height, colors.pageBackground, hairline, colors.theme, pageIndex,
                    skipWidgets = drawsFormLayer,
                    canvasDecorator = canvasDecorator,
                    priority = { rasterPriorityOf(state, pageIndex) },
                    region = tile,
                    contentVersion = contentVersion,
                    images = images,
                )
                backOnComposeThread()
                if (result != null) bitmaps[tile] = result.bitmap
            }
        } finally {
            held?.close()
        }
    }
    val places = remember(bitmaps, sx, sy) { TilePlaces(bitmaps, sx, sy) }
    DisposableEffect(places) {
        onPlaces(places)
        onDispose { onPlaces(null) }
    }
    Canvas(Modifier.fillMaxSize()) {
        for ((tile, bmp) in bitmaps) {
            val place = places.placeOf(tile)
            if (place.width <= 0 || place.height <= 0) continue
            drawImage(bmp, dstOffset = place.topLeft, dstSize = place.size)
        }
    }
}

/**
 * The tiles of a page drawn [full] that meet [part] of its slot, which the page's pixels scale by
 * [sx] and [sy], nearest the middle of [part] first. Past [MAX_TILES] the cap leaves out the tiles
 * farthest from the middle, not the bottom rows of the view (#898).
 */
internal fun tilesOver(part: Rect, sx: Float, sy: Float, full: IntSize): List<IntRect> {
    val firstColumn = (part.left * sx / TILE_PX).toInt().coerceAtLeast(0)
    val lastColumn = ((part.right * sx - 1) / TILE_PX).toInt().coerceAtMost((full.width - 1) / TILE_PX)
    val firstRow = (part.top * sy / TILE_PX).toInt().coerceAtLeast(0)
    val lastRow = ((part.bottom * sy - 1) / TILE_PX).toInt().coerceAtMost((full.height - 1) / TILE_PX)
    val out = ArrayList<IntRect>()
    for (row in firstRow..lastRow) for (column in firstColumn..lastColumn) {
        out += IntRect(column * TILE_PX, row * TILE_PX, minOf((column + 1) * TILE_PX, full.width), minOf((row + 1) * TILE_PX, full.height))
    }
    val middle = part.center
    // Stable, so tiles as near as each other keep their reading order.
    return out.sortedBy { (Offset(it.center.x / sx, it.center.y / sy) - middle).getDistanceSquared() }.take(MAX_TILES)
}

/** The side of a tile in pixels: large enough that a phone screen needs a dozen at most (#375). */
internal const val TILE_PX = 1024

/**
 * The most tiles of one page at once, which bounds the memory of a very large view. A 5K view
 * at quality 2 needs 84 at zoom 3, and a view needs them all to show no stretched bitmap (#898).
 */
internal const val MAX_TILES = 128

/** The most bytes of converted images the tiles of a page share: a letter page at 400 dpi takes 57 MB. */
private const val TILE_IMAGE_BYTES = 64L * 1024 * 1024

/** How long a pan rests before the tiles follow it. */
private const val TILE_SETTLE_MS = 120L

/**
 * Calls [report] once for each fresh bitmap in [rastered]. The effect reads the value
 * it is keyed on, not the live state. A raster that lands while the effect for the old
 * value starts would otherwise be reported by that effect and again by the effect for
 * the new value (#229).
 */
@Composable
internal fun ReportFreshRaster(rastered: PageRaster?, report: (ImageBitmap) -> Unit) {
    LaunchedEffect(rastered) {
        rastered?.let { (bmp, fresh) -> if (fresh) report(bmp) }
    }
}

/**
 * Counts a font that lands for [page]'s host-font text in [state] once [fonts] goes stale, so the
 * page and its thumbnail draw again with it (#595). A browser draws a box for a character until
 * Compose has downloaded a face for it.
 */
@Composable
internal fun WatchHostFonts(fonts: HostFontWatch?, state: KiteDocViewState?, page: KitePage) {
    if (fonts == null || state == null) return
    LaunchedEffect(fonts, state, page) {
        snapshotFlow { fonts.stale }.first { it }
        // The flow can end its wait on the thread that marked the paragraphs (#443).
        backOnComposeThread()
        state.hostFontsLanded(page)
    }
}

/* ── the vector slot: live content-stream draw, no bitmap ─────────────────── */

/**
 * Draws [page] straight into a live [Canvas]
 * at the slot's layout resolution. No intermediate bitmap, so memory stays low.
 * Zoom/pan are applied by the enclosing `graphicsLayer` (strip-level in
 * continuous mode, per-page in paged/single). In continuous mode a gesture frame
 * only moves that layer, so the page does not redraw; in the paged layouts a
 * gesture frame recomposes the page slot, and the page redraws with it (#373).
 * Once a zoom settles, the page draws again at it: image sampling and the
 * hairline follow the pixels on screen, not the pixels of the slot (#418).
 *
 * `onPageRendered` is intentionally not honoured here: there is no [ImageBitmap]
 * to hand back. Use [KiteRenderSpec.Rasterized] (or [KitePageRasterizer] directly) if
 * you need the rendered bitmap.
 */
@Composable
private fun KitePageVector(
    page: KitePage,
    spec: KiteRenderSpec.Vectorized,
    colors: KiteDocViewColors,
    modifier: Modifier,
    /** True when a form layer draws this page's widgets, so the page must leave them out. */
    skipWidgets: Boolean = false,
    /** The settled zoom the layer shows the page at, which image sampling and hairlines follow. */
    magnification: Float = 1f,
    /** The viewer's bounded store holds bitmap pixels and non-owning image IDs, never source images. */
    imageCache: io.github.yuroyami.kitepdf.core.render.KiteBitmapCache<ImageBitmap>? = null,
    /** What the page paints besides the viewer's settings; a new value draws it again (#38). */
    contentVersion: Int = 0,
    /** False to draw host-font text through Compose's text, as a browser does. See [KiteDocViewState.hostTextOffMain]. */
    hostLines: Boolean = hostTextAnyThread,
    /** Whether the page's slot is in the viewport: snapshot state, read only when its content is out of memory. */
    onScreen: () -> Boolean = { true },
    /** The clock of a page that moves, whose frame is drawn in place of the page (#1378). */
    motion: () -> PageMotion? = { null },
) {
    val textMeasurer = rememberTextMeasurer()
    val theme = colors.theme
    val failure = remember(page) { DrawFailure() }
    // The watch on the fonts of the page's last draw, kept here so that its paragraphs live as long as the page (#595).
    val fonts = remember(page) { arrayOfNulls<HostFontWatch>(1) }
    // A page whose chapter the layout budget dropped would lay it out here, on the UI thread
    // (#377). It shows its paper instead, and its chapter comes back on the raster dispatcher.
    var loads by remember(page) { mutableIntStateOf(0) }
    // A load that throws is not tried again for this page, as the loader keeps a failed chapter a
    // placeholder (#331), and a load that the budget drops at once, as for a neighbour that a pager
    // composes off screen, is tried again only when the slot comes on screen or leaves it (#679).
    var failed by remember(page) { mutableStateOf(false) }
    val shown by remember(page) { derivedStateOf(onScreen) }
    if (!page.isContentLoaded && !failed) {
        LaunchedEffect(page, loads, shown) {
            val loaded = withContext(kitepdfRasterDispatcher()) { runCatching { page.loadContent() } }
            backOnComposeThread()
            if (loaded.isFailure) {
                failed = true
                io.github.yuroyami.kitepdf.core.kiteWarn { "render: the content of a page cannot load: ${loaded.exceptionOrNull()?.message}" }
            } else if (page.isContentLoaded) {
                loads++
            }
        }
    }
    // A layer of its own, so an overlay change above it, a hit, a highlight, the selection or a
    // form value, records the overlay again and not the page (#372).
    Canvas(modifier.graphicsLayer()) {
        val paper = theme?.background?.let { Color(it.r.toFloat(), it.g.toFloat(), it.b.toFloat()) } ?: colors.pageBackground
        drawRect(paper)
        // The count of loads is read first, so the page draws again once its content is back,
        // and the content version, so it draws again once a remote picture lands (#38).
        if (loads < 0 || contentVersion < 0 || !page.isContentLoaded) return@Canvas
        // Snapshot state, read in the draw: a frame draws this layer again and composes nothing.
        val moving = motion()
        val drawn = moving?.frame ?: page
        val began = kotlin.time.TimeSource.Monotonic.markNow()
        val w = size.width
        val h = size.height
        val scale = if (page.displayWidth > 0.0) w / page.displayWidth else 0.0
        if (!scale.isFinite() || scale <= 0.0 || w <= 0f || h <= 0f) return@Canvas
        // displayToDeviceBase() maps page space onto a top-left, Y-down device box
        // (PDF folds in the display-box origin + /Rotate; EPUB its top-left flip).
        val deviceCtm = KiteMatrix.scaling(scale, scale).concat(page.displayToDeviceBase())
        // The page ends at its slot, as the bitmap's edge ends it in Rasterized mode: content
        // outside the page, such as bleed, never paints the gap or the next page (#417).
        clipRect {
            // The page draws here, inside this scene's draw pass, on the thread that draws the
            // scene's own text with this measurer, so its host text draws there too (#464).
            val base = ComposeCanvas(
                this, textMeasurer, spec.hairlineWidthPx, skipSystemFontText = false, magnification = magnification,
                bitmaps = imageCache ?: io.github.yuroyami.kitepdf.core.render.KiteBitmapCache(),
                inSceneDrawPass = true, hostLines = hostLines,
            )
            val themed = theme?.wrap(base) ?: base
            val target = spec.canvasDecorator?.invoke(themed) ?: themed
            failure.guard("page") {
                if (skipWidgets && page is PdfPage) {
                    page.renderTo(target, deviceCtm, formState = null, cancellation = NEVER_CANCELLED) {
                        it.subtype != PdfAnnotation.Subtype.Widget
                    }
                } else {
                    drawn.renderTo(target, deviceCtm)
                }
                // Read in the draw, so a font that lands for characters drawn as boxes draws the page again (#595).
                fonts[0] = base.hostFontWatch()?.takeUnless { it.stale }
            }
        }
        moving?.drawMillis = began.elapsedNow().inWholeMilliseconds
        // Paper over whatever the failed draw left, so the page shows as blank, not half drawn.
        if (failure.failed) drawRect(paper)
    }
}

/**
 * Keeps a draw in the Compose draw pass from ending the host app, as the raster guard does for
 * rasters (#333). An exception there reaches the platform's uncaught-exception handler. A failed
 * draw is logged once, and the same page is not parsed again on every frame.
 */
internal class DrawFailure {
    var failed: Boolean = false
        private set

    inline fun guard(what: String, draw: () -> Unit) {
        if (failed) return
        try {
            draw()
        } catch (error: Throwable) {
            failed = true
            io.github.yuroyami.kitepdf.core.kiteWarn { "render: the $what failed to draw: ${error.message ?: error::class.simpleName}" }
        }
    }
}

/**
 * Paints the overlay layer for [pageIndex] over the slot content: the
 * single-colour [KiteDocViewState.searchHighlights], then the individually coloured
 * [KiteDocViewState.highlights] with their optional margin markers, then the active
 * selection on top.
 *
 * Quads are display-space points; the slot shows the whole display box, so the
 * mapping is one uniform scale. It is the same math the vector path and
 * [KiteDocViewState.hitTest] use, inverted. Display rectangles keep y-min in
 * `bottom` (y grows downward), so `bottom` is the TOP edge.
 */
private fun Modifier.highlightOverlay(
    state: KiteDocViewState,
    page: KitePage,
    pageIndex: Int,
    colors: KiteDocViewColors,
): Modifier = drawWithContent {
    drawContent()
    if (page.displayWidth <= 0.0 || page.displayHeight <= 0.0) return@drawWithContent
    val sx = size.width / page.displayWidth.toFloat()
    val sy = size.height / page.displayHeight.toFloat()

    fun quad(q: io.github.yuroyami.kitepdf.core.KiteRectangle, color: Color) = drawRect(
        color = color,
        topLeft = Offset((q.left * sx).toFloat(), (q.bottom * sy).toFloat()),
        size = Size(((q.right - q.left) * sx).toFloat(), ((q.top - q.bottom) * sy).toFloat()),
    )

    for (hit in state.searchHitsByPage[pageIndex].orEmpty()) {
        for (q in hit.quads) quad(q, colors.searchHighlight)
    }
    for (highlight in state.highlightsByPage[pageIndex].orEmpty()) {
        val hit = highlight.hit
        if (hit.quads.isEmpty()) continue
        // Null colour means "behave exactly like searchHighlights", so wrapping
        // a plain hit in a KiteHighlight changes nothing on screen.
        val fill = highlight.color ?: colors.searchHighlight
        for (q in hit.quads) quad(q, fill)
        if (highlight.edgeMarker) {
            drawEdgeMarker(hit.quads, sx, sy, highlight.edgeMarkerColor ?: fill, highlight.edgeMarkerSide)
        }
    }
    val selected = state.selection?.parts
    selected?.firstOrNull { it.pageIndex == pageIndex }?.let { part ->
        for (q in part.quads) quad(q, colors.selectionHighlight)
        // Each handle shows on the page that its end of the selection is on.
        val (start, end) = state.selectionCarets ?: return@let
        drawSelectionHandles(
            start.takeIf { selected.first() === part } to end.takeIf { selected.last() === part }, sx, sy, colors.selectionHandle,
            colors.selectionHandlePainter ?: KiteSelectionHandleDefaults.CaretAndDot,
        )
    }
}

/**
 * The two grab markers that bound the active selection, placed on the carets at
 * its logical start and end. The marker's look
 * comes from [painter] ([KiteDocViewColors.selectionHandlePainter], defaulting to
 * [KiteSelectionHandleDefaults.CaretAndDot]); this function owns only the
 * placement math.
 *
 * They are grab targets, not only indicators: a press within
 * [HandleGrabRadius] of either marker drags that end of the selection while the
 * other end stays anchored. The grab region is this placement, the boundary
 * line itself, no matter what [painter] draws around it, so a custom marker
 * cannot end up unreachable.
 */
private fun DrawScope.drawSelectionHandles(
    carets: Pair<io.github.yuroyami.kitepdf.core.KiteCaret?, io.github.yuroyami.kitepdf.core.KiteCaret?>?,
    sx: Float,
    sy: Float,
    color: Color,
    painter: KiteSelectionHandlePainter,
) {
    val (start, end) = carets ?: return
    // Each end sits on its own caret: the logical start and end of the selected text, which is
    // on the right of a right-to-left run and across the column of a vertical one (#406).
    with(painter) {
        for ((edge, caret) in listOf(KiteSelectionHandleEdge.Start to start, KiteSelectionHandleEdge.End to end)) {
            if (caret == null) continue
            if (caret.vertical) {
                drawColumnHandle(
                    edge = edge,
                    y = (caret.position * sy).toFloat(),
                    left = (caret.from * sx).toFloat(),
                    right = (caret.to * sx).toFloat(),
                    color = color,
                )
            } else {
                drawHandle(
                    edge = edge,
                    x = (caret.position * sx).toFloat(),
                    top = (caret.from * sy).toFloat(),
                    bottom = (caret.to * sy).toFloat(),
                    color = color,
                )
            }
        }
    }
}

/**
 * The margin marker for one highlight: a rounded pill against the page's outer
 * edge, level with the highlighted text ([quads], display-space).
 *
 * Every dimension is a fraction of the rendered page width, so the marker keeps
 * its proportions on a thumbnail, on a phone and at deep zoom alike. Its left
 * edge is clamped past the rightmost quad, which keeps it in the margin instead
 * of over the words; on a page whose text runs right into that margin, leaving
 * no room, nothing is drawn rather than a marker across the glyphs.
 */
private fun DrawScope.drawEdgeMarker(
    quads: List<io.github.yuroyami.kitepdf.core.KiteRectangle>,
    sx: Float,
    sy: Float,
    color: Color,
    side: KiteMarkerSide,
) {
    var top = Float.MAX_VALUE
    var bottom = -Float.MAX_VALUE
    var textRight = 0f
    var textLeft = Float.MAX_VALUE
    for (q in quads) {
        top = minOf(top, (q.bottom * sy).toFloat())
        bottom = maxOf(bottom, (q.top * sy).toFloat())
        textRight = maxOf(textRight, (q.right * sx).toFloat())
        textLeft = minOf(textLeft, (q.left * sx).toFloat())
    }
    if (!top.isFinite() || !bottom.isFinite()) return

    val width = size.width * EDGE_MARKER_WIDTH_FRACTION
    val gutter = width * EDGE_MARKER_GUTTER_RATIO
    // Same clamp on both sides, mirrored: the marker stays in its margin, and a
    // page whose text runs into that margin gets nothing rather than a pill
    // across the glyphs.
    val left: Float
    val right: Float
    when (side) {
        KiteMarkerSide.End -> {
            right = size.width - gutter
            left = maxOf(right - width, textRight + gutter)
        }
        KiteMarkerSide.Start -> {
            left = gutter
            right = minOf(left + width, textLeft - gutter)
        }
    }
    if (left >= right) return

    // A one-word highlight is only a few px tall in a thumbnail; floor the pill
    // so it stays a visible mark rather than a dash.
    val height = maxOf(bottom - top, width * EDGE_MARKER_MIN_HEIGHT_RATIO)
    val slack = (size.height - height).coerceAtLeast(0f)
    val y = ((top + bottom) / 2f - height / 2f).coerceIn(0f, slack)
    drawRoundRect(
        color = color,
        topLeft = Offset(left, y),
        size = Size(right - left, height),
        cornerRadius = CornerRadius((right - left) / 2f),
    )
}

/** Margin-marker width, as a fraction of the rendered page width. */
private const val EDGE_MARKER_WIDTH_FRACTION = 0.02f

/** Marker clearance from the page edge and from the text, in marker widths. */
private const val EDGE_MARKER_GUTTER_RATIO = 0.5f

/** Shortest a marker may be, in marker widths. */
private const val EDGE_MARKER_MIN_HEIGHT_RATIO = 3f

private const val ZOOM_SETTLE_DEBOUNCE_MS = 220L

/** How long a page slot's size must hold before its raster follows it (#390). */
private const val RESIZE_SETTLE_DEBOUNCE_MS = 220L

/** How long a strip rests before it draws pages ahead, so a scroll that only pauses starts no raster (#437). */
private const val PREFETCH_SETTLE_MS = 150L

/** Fade-in duration for a freshly rasterized page bitmap. */
private const val PAGE_FADE_MS = 160

/** The cancellation of a live draw, which nothing cancels. */
private val NEVER_CANCELLED = io.github.yuroyami.kitepdf.core.KiteCancellation { false }

/**
 * The slot a chapter occupies while it is still being laid out, or a page of a remote PDF while it
 * is read: one page-shaped
 * box, so the strip has a sensible length and scrolling into an unread part of
 * the book does not hit a wall.
 */
@Composable
private fun ChapterGapSlot(
    state: KiteDocViewState,
    index: Int,
    orientation: Orientation,
    colors: KiteDocViewColors,
    chapterPlaceholder: (@Composable (chapter: Int) -> Unit)?,
    /** True in the continuous strip, where the slot's length follows its shape and must stay representable. */
    inStrip: Boolean = false,
    /** The longest the slot may be on the strip's scroll axis, when the strip fits whole pages (#437). */
    lengthLimit: () -> Int = NO_LIMIT,
    /** True in a pager, where the slot fills the viewport and the placeholder is fitted inside it as a page is. */
    letterboxed: Boolean = false,
    /** A pager slot's taps and zoom gestures, and the zoom and pan it draws at, as a page's. */
    gestures: Modifier = Modifier,
    zoom: () -> Float = NO_ZOOM,
    pan: () -> androidx.compose.ui.geometry.Offset = NO_PAN,
) {
    val chapter = state.chapterAt(index) ?: state.locationOf(index)?.chapter ?: return
    // A page whose size is not read yet waits here too (#1062).
    LaunchedEffect(state, index) { state.readPageSize(index) }
    val aspect = state.placeholderAspect()
    if (letterboxed) {
        // The shape of the page that replaces it, so the slot does not jump when the chapter lands (#353).
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .then(gestures)
                .graphicsLayer {
                    val z = zoom()
                    val p = pan()
                    scaleX = z
                    scaleY = z
                    translationX = p.x
                    translationY = p.y
                },
            contentAlignment = Alignment.Center,
        ) {
            val fit = fitWithin(constraints.maxWidth, constraints.maxHeight, aspect)
            if (fit == IntSize.Zero) return@BoxWithConstraints
            val size = with(LocalDensity.current) { DpSize(fit.width.toDp(), fit.height.toDp()) }
            Box(Modifier.size(size).background(paperColor(colors.pageBackground, colors.theme)), contentAlignment = Alignment.Center) {
                chapter?.let { chapterPlaceholder?.invoke(it) }
            }
        }
        return
    }
    val sizing = if (inStrip) {
        Modifier.stripSlot(orientation, aspect, lengthLimit) { 1 }
    } else {
        Modifier
            .then(if (orientation == Orientation.Vertical) Modifier.fillMaxWidth() else Modifier.fillMaxHeight())
            .aspectRatio(aspect)
    }
    Box(
        sizing.background(paperColor(colors.pageBackground, colors.theme)),
        contentAlignment = Alignment.Center,
    ) {
        chapter?.let { chapterPlaceholder?.invoke(it) }
    }
}

/**
 * Sizes a slot of the continuous strip: the full cross axis, and the length that the page's
 * [aspect] gives. Compose packs constraints into one Long, so a slot far longer than wide
 * cannot be represented and threw in measure (#332). Such a page is capped at the longest
 * length Compose can hold, keeps its shape, and is centred on the cross axis. A strip that fits
 * whole pages caps the length at [lengthLimit] the same way (#437). [naturalCrossPx] sizes a
 * strip whose cross axis is unbounded.
 */
private fun Modifier.stripSlot(
    orientation: Orientation,
    aspect: Float,
    lengthLimit: () -> Int = NO_LIMIT,
    naturalCrossPx: () -> Int,
): Modifier =
    layout { measurable, constraints ->
        val vertical = orientation == Orientation.Vertical
        val bounded = if (vertical) constraints.hasBoundedWidth else constraints.hasBoundedHeight
        val cross = (if (!bounded) naturalCrossPx() else if (vertical) constraints.maxWidth else constraints.maxHeight)
            .coerceAtLeast(1)
        val length = stripSlotLength(vertical, aspect, cross, lengthLimit())
        val pageCross = stripPageCross(vertical, aspect, cross, length)
        val placeable = measurable.measure(
            if (vertical) {
                androidx.compose.ui.unit.Constraints.fixed(pageCross, length)
            } else {
                androidx.compose.ui.unit.Constraints.fixed(length, pageCross)
            },
        )
        layout(if (vertical) cross else length, if (vertical) length else cross) {
            val offset = (cross - pageCross) / 2
            placeable.place(if (vertical) offset else 0, if (vertical) 0 else offset)
        }
    }

/** The length limit of a strip that fits the width of its pages. */
private val NO_LIMIT: () -> Int = { Int.MAX_VALUE }

/** More than any length Compose can represent, to keep the Float to Int step in range. */
private const val MAX_SLOT_LENGTH = 1_000_000f

/** The length a strip slot asks for on the scroll axis, for a page of [aspect] that is [cross] px across. */
private fun wantedSlotLength(vertical: Boolean, aspect: Float, cross: Int): Int =
    // As a Float first: a very long page overflows an Int.
    (if (vertical) cross / aspect else cross * aspect).coerceIn(1f, MAX_SLOT_LENGTH).roundToInt()

/**
 * The length a strip slot gets on the scroll axis: [wantedSlotLength], capped to what Compose can
 * hold and to [lengthLimitPx].
 */
internal fun stripSlotLength(vertical: Boolean, aspect: Float, cross: Int, lengthLimitPx: Int = Int.MAX_VALUE): Int {
    val wanted = wantedSlotLength(vertical, aspect, cross)
    val fitted = if (vertical) {
        androidx.compose.ui.unit.Constraints.fitPrioritizingWidth(cross, cross, wanted, wanted)
    } else {
        androidx.compose.ui.unit.Constraints.fitPrioritizingHeight(wanted, wanted, cross, cross)
    }
    return minOf(if (vertical) fitted.maxHeight else fitted.maxWidth, lengthLimitPx.coerceAtLeast(1))
}

/** How far across the strip a page reaches in a slot [length] long: the whole [cross], or less when the length was capped. */
internal fun stripPageCross(vertical: Boolean, aspect: Float, cross: Int, length: Int): Int =
    if (length >= wantedSlotLength(vertical, aspect, cross)) cross
    else (if (vertical) length * aspect else length / aspect).roundToInt().coerceIn(1, cross)

/** The size a strip gives a page of [aspect] when the strip is [cross] px across, as its slot's constraints fix it (#437). */
internal fun stripBaseSize(vertical: Boolean, aspect: Float, cross: Int, lengthLimitPx: Int): IntSize {
    val across = cross.coerceAtLeast(1)
    val pageCross = stripPageCross(vertical, aspect, across, stripSlotLength(vertical, aspect, across, lengthLimitPx))
    return if (vertical) IntSize(pageCross, (pageCross / aspect).roundToInt().coerceAtLeast(1))
    else IntSize((pageCross * aspect).roundToInt().coerceAtLeast(1), pageCross)
}

/**
 * Lets the reader reach the ends of a zoomed strip (#397). The zoom scales the strip around the
 * viewport centre, so with the list at its start or its end a band of the zoomed content lies
 * outside the viewport. The drag the list cannot use there moves the page along the scroll
 * axis instead, within that band, and a drag back spends that pan before the list scrolls. The
 * list works in its own unscaled pixels, and the pan in viewport pixels, hence the zoom factor.
 */
private class StripEndsPan(private val state: KiteDocViewState) : NestedScrollConnection {

    private fun along(offset: Offset): Float = if (state.panAxes == KiteDocViewState.PanAxes.XOnly) offset.y else offset.x

    private fun offsetAlong(value: Float): Offset =
        if (state.panAxes == KiteDocViewState.PanAxes.XOnly) Offset(0f, value) else Offset(value, 0f)

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        val drag = along(available)
        val pan = along(state.panOffset)
        if (drag == 0f || pan == 0f || (drag > 0f) == (pan > 0f)) return Offset.Zero
        // A drag back toward the list takes the page back first.
        val wanted = drag * state.zoom
        val moved = state.panAlongScrollAxis(if (kotlin.math.abs(wanted) > kotlin.math.abs(pan)) -pan else wanted)
        return offsetAlong(moved / state.zoom)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        val drag = along(available)
        if (drag == 0f) return Offset.Zero
        return offsetAlong(state.panAlongScrollAxis(drag * state.zoom) / state.zoom)
    }
}

/* ── spread pager: two pages per item, like an open book ───────────── */

/**
 * Two-page spreads. Pairing is by page index, so inserting a chapter would
 * re-pair the whole book under the reader. Spreads therefore lay the document
 * out fully before composing; they are meant for fixed-layout content anyway.
 */
@Composable
private fun SpreadLayout(
    state: KiteDocViewState,
    layout: KiteDocLayout.Spread,
    zoomSpec: KiteZoomSpec,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    pageSpacing: Dp,
    userScrollEnabled: Boolean,
    settledZoom: Float,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    chapterPlaceholder: (@Composable (chapter: Int) -> Unit)?,
    onTap: ((Offset) -> Unit)?,
    wheel: WheelPaging,
) {
    // Spreads pair pages across the whole book, so they wait until every chapter is laid out and
    // on the strip. Until then the chapter placeholder shows, and the loader lays the book out
    // behind it, off this thread. Reading pageCount here laid the book out on this thread (#337).
    if (!state.stripSettled) {
        val scope = rememberCoroutineScope()
        val slot = state.currentPage.takeIf { state.pageAt(it) == null } ?: state.firstPendingSlot() ?: state.currentPage
        ChapterGapSlot(
            state, slot, Orientation.Vertical, colors, chapterPlaceholder, letterboxed = true,
            gestures = Modifier.kiteTransformGestures(state, zoomSpec, scope, onTap),
            zoom = { state.zoom },
            pan = { state.panOffset },
        )
        return
    }
    // Pages pair as the document declares, and the plan follows a turned device (#37).
    val landscape = state.viewportSize.let { it.width > it.height }
    val strip = state.items
    val plan = remember(strip, layout.firstPageAlone, layout.reverseLayout, landscape) { spreadPlan(state, layout, landscape) }
    val plans = remember { SpreadPlans(plan) }
    // Seeded from the state and saving nothing of its own; see ContinuousLayout's seed comment.
    val pagerState = remember {
        PagerState(currentPage = plan.spreadOf(state.currentPage).coerceIn(0, (plan.size - 1).coerceAtLeast(0))) { plans.current.size }
    }
    DisposableEffect(state, pagerState) {
        // The page the state holds, which the pager's last adapter parked when it left (#402).
        val adapter = SpreadScrollAdapter(pagerState, plans, initialPage = state.currentPage)
        state.adapter = adapter
        state.appearOn(adapter.landedSlot)
        onDispose {
            state.park(adapter.currentPage)
            if (state.adapter === adapter) state.adapter = null
        }
    }
    SideEffect {
        if (plans.current !== plan) (state.adapter as? SpreadScrollAdapter)?.replan(plan) ?: run { plans.current = plan }
    }
    // Landing on another spread recentres the pan and, per spec, resets the zoom. A spread is
    // compared by its first page (#403).
    LaunchedEffect(state, pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { state.land(plans.current.firstPageOf(it)) }
    }
    val fitWidth = layout.fit == KitePageFit.WIDTH
    val density = LocalDensity.current
    val places: (Int, IntSize) -> Rect? = remember(state, plans, layout.reverseLayout, fitWidth, density) {
        { slot, view ->
            val spread = plans.current.spreadOf(slot)
            plans.current.spreads.getOrNull(spread)?.takeIf { slot in it }?.let { pages ->
                val side = plans.current.sideOf(spread)
                val bounds = state.boundsIn(view)
                val halves = if (pages.size > 1 || side != null) 2 else 1
                val size = spreadSize(state, pages.toList().mapNotNull { state.pageAt(it) }, halves, bounds.width, bounds.height, fitWidth, density)
                spreadPlaces(state, pages[0], pages.getOrNull(1), side, layout.reverseLayout, size, fitWidth)[slot]
            }
        }
    }
    DisposableEffect(state, places) {
        state.placeIn = places
        onDispose { if (state.placeIn === places) state.placeIn = null }
    }

    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    // A drag past the edge of a zoomed spread turns it, the way this pager turns (#410).
    val direction = LocalLayoutDirection.current
    val pageTurn = remember(layout) {
        // reverseLayout is absolute: the book's direction, not the app's (#652). It turns a vertical pager around too (#1322).
        PageTurn(layout.orientation, reversed = layout.reverseLayout, spread = true)
    }
    // Read through a derived state, so a zoom frame recomposes the pager only when the flag flips (#373).
    val overflows by remember(state) { derivedStateOf { state.overflows } }
    // A spread turn that code started keeps the pager's drag off, so a tap during it reaches the page (#455).
    val turning by remember(state) { derivedStateOf { (state.adapter as? SpreadScrollAdapter)?.isTurning == true } }
    // A page the reader cannot pan does not take the swipe away, or a drag would reach neither (#648).
    val pagerScrollEnabled = userScrollEnabled && !(overflows && zoomSpec.panEnabled) && !state.isSelectionActive && !turning
    val pagerPlace = remember { NodePlace() }
    val zoomedSlot by remember(state) { derivedStateOf { state.zoomedSlot } }
    val spreadContent: @Composable (Int) -> Unit = spreadContent@{ spread ->
        val isCurrent = spread == pagerState.currentPage
        val pages = plans.current.spreads.getOrNull(spread) ?: return@spreadContent
        val spreadPlace = remember { NodePlace() }
        val spreadTap = remember(spreadPlace, onTap) { pagerTap(pagerPlace, spreadPlace, onTap) }
        SpreadBox(
            state = state,
            leftIndex = pages[0],
            rightIndex = pages.getOrNull(1),
            loneSide = plans.current.sideOf(spread),
            reverseOrder = layout.reverseLayout,
            fitWidth = fitWidth,
            zoom = if (isCurrent) ({ state.zoom }) else NO_ZOOM,
            pan = if (isCurrent) ({ state.panOffset }) else NO_PAN,
            gestures = (if (isCurrent) {
                spreadPlace.modifier.kiteTransformGestures(state, zoomSpec, scope, spreadTap, pageTurn.takeIf { userScrollEnabled }).kiteSelectionGestures(state, haptics)
            } else Modifier).kiteWheelOnPage(wheel),
            recordGeometry = isCurrent,
            atLeast = if (isCurrent) zoomedSlot else IntSize.Zero,
            settledZoom = if (isCurrent) settledZoom else 1f,
            renderSpec = renderSpec,
            colors = colors,
            onPageRendered = onPageRendered,
            pagePlaceholder = pagePlaceholder,
            chapterPlaceholder = chapterPlaceholder,
        )
    }
    val pagerModifier = Modifier.fillMaxSize().then(pagerPlace.modifier).kiteStrayTaps(onTap)
    when (layout.orientation) {
        Orientation.Horizontal -> HorizontalPager(
            state = pagerState,
            modifier = pagerModifier,
            pageSpacing = pageSpacing,
            beyondViewportPageCount = layout.offscreenPages,
            userScrollEnabled = pagerScrollEnabled,
            // A slot is shorter than the view only where the parent gives no bound (#1315).
            verticalAlignment = Alignment.Top,
            // Compose reads reverseLayout relative to the app's direction; the layout's is absolute (#652).
            reverseLayout = layout.reverseLayout != (direction == LayoutDirection.Rtl),
        ) { spreadContent(it) }
        Orientation.Vertical -> VerticalPager(
            state = pagerState,
            modifier = pagerModifier,
            pageSpacing = pageSpacing,
            beyondViewportPageCount = layout.offscreenPages,
            userScrollEnabled = pagerScrollEnabled,
            horizontalAlignment = AbsoluteAlignment.Left,
            reverseLayout = layout.reverseLayout,
        ) { spreadContent(it) }
    }
}

/** The left edge and the width of the half of a spread, or of all of it, that the page in [slot] sits in, in a view [width] px wide. */
private fun spreadRegion(slot: Int, first: Int, second: Int?, loneSide: SpreadSide?, reverse: Boolean, width: Int): Pair<Int, Int> {
    val onLeft = when {
        second != null -> (slot == first) != reverse
        loneSide == null -> return 0 to width
        else -> loneSide == SpreadSide.LEFT
    }
    return if (onLeft) 0 to width / 2 else width / 2 to width - width / 2
}

/**
 * The size of a spread of [pages] in [halves] halves, in a slot of [width] by [height], either of
 * which is [Constraints.Infinity] in a parent that scrolls on that axis (#1315).
 */
private fun spreadSize(state: KiteDocViewState, pages: List<KitePage>, halves: Int, width: Int, height: Int, fitWidth: Boolean, density: Density): IntSize {
    val across = when {
        width != Constraints.Infinity -> width
        height != Constraints.Infinity && !fitWidth -> halves * (pages.maxOfOrNull { fitWithin(Int.MAX_VALUE, height, state.aspectOf(it)).width } ?: height)
        else -> halves * (pages.maxOfOrNull { with(density) { it.displayWidth.dp.roundToPx() } } ?: 1)
    }
    if (height != Constraints.Infinity) return IntSize(across, height)
    return IntSize(across, pages.maxOfOrNull { fitWithin(across / halves, Int.MAX_VALUE, state.aspectOf(it)).height } ?: across)
}

/**
 * Where the pages of a spread sit in a view of size [view], by slot, without those that have no page
 * yet. Each is centred in its region, except that both start at the top when one is taller than the
 * view, as one can be with [fitWidth] (#1239).
 */
private fun spreadPlaces(state: KiteDocViewState, first: Int, second: Int?, loneSide: SpreadSide?, reverse: Boolean, view: IntSize, fitWidth: Boolean): Map<Int, Rect> {
    val fits = listOfNotNull(first, second).mapNotNull { slot ->
        val (left, width) = spreadRegion(slot, first, second, loneSide, reverse, view.width)
        val fit = state.pageAt(slot)?.let { pageFit(width, view.height, state.aspectOf(it), fitWidth) } ?: IntSize.Zero
        if (fit == IntSize.Zero) null else Triple(slot, left + (width - fit.width) / 2f, fit)
    }
    val tall = fits.any { (_, _, fit) -> fit.height > view.height }
    return fits.associate { (slot, left, fit) ->
        val top = if (tall) 0f else (view.height - fit.height) / 2f
        slot to Rect(left, top, left + fit.width, top + fit.height)
    }
}

/**
 * One spread: reading-order pages [leftIndex] and [rightIndex] (null for a
 * page shown alone) letterboxed into the viewport halves. LTR shows [leftIndex]
 * on the left; [reverseOrder] (right-to-left books) shows it on the RIGHT. A
 * lone page sits in the half of [loneSide], with the other half empty, or
 * centres across the full width when it asked for no side (#504).
 */
@Composable
private fun SpreadBox(
    state: KiteDocViewState,
    leftIndex: Int,
    rightIndex: Int?,
    loneSide: SpreadSide?,
    reverseOrder: Boolean,
    /** Fits the spread to the width, its top at the top when it is taller than the slot ([KitePageFit.WIDTH], #1239). */
    fitWidth: Boolean,
    zoom: () -> Float,
    pan: () -> Offset,
    gestures: Modifier,
    recordGeometry: Boolean,
    /** The least size of the slot on an axis with no bound, see [KiteDocViewState.zoomedSlot]. */
    atLeast: IntSize,
    settledZoom: Float,
    renderSpec: KiteRenderSpec,
    colors: KiteDocViewColors,
    onPageRendered: ((Int, ImageBitmap) -> Unit)?,
    pagePlaceholder: (@Composable (Int) -> Unit)?,
    chapterPlaceholder: (@Composable (chapter: Int) -> Unit)?,
) {
    if (recordGeometry) {
        DisposableEffect(state, leftIndex, rightIndex) {
            onDispose {
                state.pageGeometry.remove(leftIndex)
                rightIndex?.let { state.pageGeometry.remove(it) }
            }
        }
    }
    // Pages are placed from the physical left, as their hit rectangles are, so a right-to-left
    // app does not draw a page on one side and hit-test it on the other (#401).
    BoxWithConstraints(
        Modifier
            .atLeast(atLeast)
            .fillMaxSize()
            .then(gestures)
            // As in PageBox: a zoomed spread ends at its slot while another one turns in (#1370).
            .clipToBounds()
            .graphicsLayer {
                val z = zoom()
                val p = pan()
                scaleX = z
                scaleY = z
                translationX = p.x
                translationY = p.y
            },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        val density = LocalDensity.current
        // A parent that scrolls gives an axis no bound. The spread is then as large as its pages on it (#1315).
        val pages = listOfNotNull(leftIndex, rightIndex).mapNotNull { state.pageAt(it) }
        val halves = if (rightIndex != null || loneSide != null) 2 else 1
        val (fullW, fullH) = spreadSize(state, pages, halves, constraints.maxWidth, constraints.maxHeight, fitWidth, density)

        @Composable
        fun slot(pageIndex: Int, rect: Rect?) {
            val page = state.pageAt(pageIndex)
            if (page == null) {
                val (regionLeft, regionWidth) = spreadRegion(pageIndex, leftIndex, rightIndex, loneSide, reverseOrder, fullW)
                // A chapter whose layout failed stays a placeholder, in its half of the spread.
                val region = with(density) { DpSize(regionWidth.toDp(), fullH.toDp()) }
                Box(Modifier.absoluteOffset(x = with(density) { regionLeft.toDp() }).size(region)) {
                    ChapterGapSlot(state, pageIndex, Orientation.Vertical, colors, chapterPlaceholder, letterboxed = true)
                }
                return
            }
            if (rect == null) return
            val fit = IntSize(rect.width.roundToInt(), rect.height.roundToInt())
            if (recordGeometry) SideEffect { state.pageGeometry[pageIndex] = rect }
            val dpOffset = with(density) { DpSize(rect.left.toInt().toDp(), rect.top.toInt().toDp()) }
            val dpSize = with(density) { DpSize(fit.width.toDp(), fit.height.toDp()) }
            Box(
                Modifier
                    .absoluteOffset(x = dpOffset.width, y = dpOffset.height)
                    // A page fitted to the width may be longer than the view.
                    .wrapContentSize(AbsoluteAlignment.TopLeft, unbounded = true)
                    .size(dpSize),
            ) {
                PageSlotContent(
                    state, page, pageIndex, fit, settledZoom, renderSpec, colors,
                    onPageRendered, pagePlaceholder, Modifier.fillMaxSize(),
                    sharedRasterizer = LocalLayoutRasterizer.current,
                )
            }
        }

        // The size of the spread where the parent has none to give, since offset pages take no room.
        Spacer(Modifier.size(with(density) { DpSize(fullW.toDp(), fullH.toDp()) }))
        val places = spreadPlaces(state, leftIndex, rightIndex, loneSide, reverseOrder, IntSize(fullW, fullH), fitWidth)
        for (index in listOfNotNull(leftIndex, rightIndex)) slot(index, places[index])
    }
}

/**
 * [zoom] rounded up to the next step of a quarter of an octave: 1, 1.19, 1.41, 1.68, 2 and so on.
 * A raster at the bucket is at most 19% wider than the page on screen, so it stays sharp, and
 * pinches that settle at 1.37 and 1.41 share one raster (#375).
 */
internal fun zoomBucket(zoom: Float): Float {
    // A zoom a rounding error above a step stays on that step, so zoom 1 stays 1.
    val steps = kotlin.math.ceil(kotlin.math.log2(zoom.toDouble()) * ZOOM_STEPS_PER_OCTAVE - 1e-3)
    return 2.0.pow(steps / ZOOM_STEPS_PER_OCTAVE).toFloat()
}

private const val ZOOM_STEPS_PER_OCTAVE = 4.0

/** Whether [this] is an EPUB roll, whose pages show as one strip with no gap (EPUB 3.4, #506). */
internal fun io.github.yuroyami.kitepdf.core.KiteDocument.isRoll(): Boolean =
    runCatching { readingFlow }.getOrNull() == io.github.yuroyami.kitepdf.core.KiteReadingFlow.ROLL

/**
 * The rasterizer that every slot of a layout shares, for a [KiteRenderSpec.Rasterized] view. The
 * bitmap cache key holds its text measurer, so a pager page that comes back finds the bitmap that
 * an earlier slot drew, where a rasterizer of the slot's own missed it and rendered again (#660).
 */
internal val LocalLayoutRasterizer = androidx.compose.runtime.staticCompositionLocalOf<KitePageRasterizer?> { null }

@Composable
private fun rememberLayoutRasterizer(state: KiteDocViewState, renderSpec: KiteRenderSpec): KitePageRasterizer? {
    val spec = renderSpec as? KiteRenderSpec.Rasterized ?: return null
    val rasterizer = rememberKitePageRasterizer(maxOf(KITE_DEFAULT_MAX_RASTER_PIXELS, spec.maxBitmapLongSide.toLong() * spec.maxBitmapLongSide))
    rasterizer.textOffMain = state.hostTextOffMain
    state.RegisterRasterizer(rasterizer)
    return rasterizer
}

/**
 * Follows [href], a link of a book on page [pageIndex] over [rect]: [onLinkTap] first, then the
 * viewer for a place inside the book, then the reader for an address outside it (#41, #693).
 * A bookmark needs no layout to build, and following it lays out the target chapter alone.
 */
private fun followHref(
    state: KiteDocViewState,
    scope: kotlinx.coroutines.CoroutineScope,
    onLinkTap: ((KiteLinkAction) -> Boolean)?,
    pageIndex: Int,
    href: String,
    kind: KiteLinkKind,
    rect: KiteRectangle,
    fromScript: Boolean = false,
): Boolean {
    val target = if (hasScheme(href)) null else state.document.bookmarkOf(href)
    val navigates = target != null && state.canNavigate
    val action = KiteLinkAction.Epub(href, kind, pageIndex, rect, target, navigates, fromScript)
    if (onLinkTap?.invoke(action) == true) return true
    if (target == null) return state.offerExternalLink(action.uri, fromScript)
    if (!navigates) return false
    scope.launch { state.scrollTo(target, animate = true) }
    return true
}
