package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteScriptControl
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.script.KiteScriptEngine
import io.github.yuroyami.kitepdf.core.script.KiteScriptError
import io.github.yuroyami.kitepdf.core.script.KiteScriptException
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.CssPosition
import io.github.yuroyami.kitepdf.epub.css.CssTransform
import io.github.yuroyami.kitepdf.epub.css.matrixInSpace
import io.github.yuroyami.kitepdf.epub.css.StyleBlock
import io.github.yuroyami.kitepdf.epub.css.within
import io.github.yuroyami.kitepdf.epub.css.Display
import io.github.yuroyami.kitepdf.epub.css.FormStates
import io.github.yuroyami.kitepdf.epub.css.FormValues
import io.github.yuroyami.kitepdf.epub.css.MediaQueries
import io.github.yuroyami.kitepdf.epub.css.WritingMode
import io.github.yuroyami.kitepdf.epub.css.walkUnder
import io.github.yuroyami.kitepdf.epub.script.CanvasColor
import io.github.yuroyami.kitepdf.epub.script.CanvasHost
import io.github.yuroyami.kitepdf.epub.script.CanvasSource
import io.github.yuroyami.kitepdf.epub.script.CookieJar
import io.github.yuroyami.kitepdf.epub.script.CssMatrixParser
import io.github.yuroyami.kitepdf.epub.script.DOM_PRELUDE
import io.github.yuroyami.kitepdf.epub.script.FormControls
import io.github.yuroyami.kitepdf.epub.script.RenderedText
import io.github.yuroyami.kitepdf.epub.script.ScriptCascade
import io.github.yuroyami.kitepdf.epub.script.ScriptDom
import io.github.yuroyami.kitepdf.epub.script.ScriptMemory
import io.github.yuroyami.kitepdf.epub.script.ScriptModules
import io.github.yuroyami.kitepdf.epub.script.SvgHost
import io.github.yuroyami.kitepdf.epub.script.SvgPlace
import io.github.yuroyami.kitepdf.epub.script.SvgMotionHost
import io.github.yuroyami.kitepdf.epub.script.TreeChanges
import io.github.yuroyami.kitepdf.epub.script.WhatwgDecoder
import io.github.yuroyami.kitepdf.epub.script.WhatwgEncoding
import io.github.yuroyami.kitepdf.epub.script.WhatwgMimeType
import io.github.yuroyami.kitepdf.epub.script.WhatwgUrl
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.svg.SvgImage
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Runs the scripts of a book's chapters over the library's own parse and layout (#41).
 *
 * Each chapter is a window of its own, with its own engine from [engineFor]. Its scripts see a
 * DOM over the chapter: the document and its elements, events, timers, `console` and an
 * in-memory `localStorage` for the book. They run the first time the chapter opens, in document
 * order, and a script that changes the chapter has it laid out again from the changed tree once
 * the script returns, with the pages that it gains or loses.
 *
 * The document that an `iframe` of a chapter shows from the book is a window of its own too, with
 * an engine from [engineFor] for the chapter, opened and closed with the chapter's (#528). The
 * chapter and its frames see each other as windows of another origin, so a frame's scripts cannot
 * reach the chapter. They talk through `postMessage` and message ports, which the session carries
 * between the engines (#613). With [liveChapters] at one, frames run no script, since their
 * engines would share the thread with the chapter's.
 *
 * Nothing a script does reaches outside the book: there is no `fetch` or `XMLHttpRequest`, a
 * script at an address outside the book does not run, and a change of `location` goes to
 * [onNavigate] listeners as a link would.
 *
 * ```kotlin
 * val session = EpubScriptSession(book, engineFor = { MyEngine() })
 * session.chapterOpened(0)
 * session.tap(book.page(KiteLocation(0, 0)), x = 52.5, y = 90.0)
 * ```
 *
 * The session calls its engines on the caller's thread, so call it from the one thread they
 * belong to. `EpubScriptRunner` of `kitepdf-javascript` opens KiteJS engines on a thread of its
 * own and does that for a viewer, which calls from many threads.
 *
 * The scripts' changes belong to the book: another document over it, at another font size,
 * lays the changed chapters out too. They last as long as the book is open; [close] closes the
 * engines but leaves the changed chapters as they are.
 *
 * At most [liveChapters] chapters keep their scripts running, as a reading system unloads the
 * chapters the reader left (#498), and fewer when what their scripts wrote takes more than half of
 * what they may hold. Opening one more closes the engine of the chapter used least
 * recently, whose pages keep what its scripts made of them. When that chapter opens again, its
 * scripts start over from its own markup, as a page does when it loads again, and so does a
 * chapter that an earlier session's scripts changed. [unloadChapters] closes them all at once.
 *
 * @param engineFor opens the engine of one chapter's scripts, the first time it opens. The
 *   session closes it in [close], or when it makes room for another chapter. An engine that
 *   will not open is a failure of that chapter, whose scripts then do not run. The first script
 *   the session evaluates in it is always the session's own DOM, before any of the book's, so a
 *   host that limits how long the book's scripts run can leave that one out (#554).
 * @param liveChapters how many chapters' engines may be open at once, at least one. One suits
 *   engines that cannot share a thread with another open engine.
 * @param onConsole gets what scripts print with `console`, and what `alert`, `confirm` and
 *   `prompt` would have shown, with the level or the dialog's name.
 * @param clock milliseconds on a clock that only goes forward, for the timers and
 *   `performance.now()`. Leave it unset for the system's own.
 * @param instanceKey a value the app keeps for its reader, such as an install id, which goes into
 *   the book's origin. EPUB 3.3 asks for an origin of each reader's copy, so another reader's
 *   copy of the book cannot reach this one's storage. Without one the session makes a random key,
 *   and the origin lasts as long as the session.
 * @param fontOutlines the outline of a run of text in a host font, in glyph space as
 *   `KiteCanvas.hostGlyphOutline` answers it. A canvas's
 *   `getImageData` and `toDataURL` draw text with it. Without it, text reads back as blank.
 * @param documentMemoryLimitBytes about how many bytes the scripts of the book may hold outside
 *   their engines: the elements, the text and the attributes they write, what they draw on
 *   canvases, their blobs and their messages. It counts for the book, so what a closed chapter
 *   keeps of its scripts counts too. When that needs the room, the chapter that closed first shows
 *   its own markup again, until it opens and its scripts run once more. Past the limit a call that
 *   writes throws a `QuotaExceededError` in the script, and [failures] says so. Zero means no limit.
 */
public class EpubScriptSession(
    document: EpubDocument,
    private val engineFor: (chapter: Int) -> KiteScriptEngine,
    private val onConsole: (level: String, message: String) -> Unit = { _, _ -> },
    clock: (() -> Long)? = null,
    public val liveChapters: Int = Int.MAX_VALUE,
    instanceKey: String? = null,
    private val fontOutlines: ((text: String, font: FontSpec) -> KitePath?)? = null,
    documentMemoryLimitBytes: Long = ScriptMemory.DEFAULT_LIMIT,
) : EpubScriptHandler, AutoCloseable {

    init {
        require(liveChapters >= 1) { "liveChapters must be at least 1: $liveChapters" }
    }

    /** What 0.16.0 had, for code that was compiled against it. */
    @Deprecated("Only for code compiled against 0.16.0", level = DeprecationLevel.HIDDEN)
    public constructor(
        document: EpubDocument,
        engineFor: (chapter: Int) -> KiteScriptEngine,
        onConsole: (level: String, message: String) -> Unit = { _, _ -> },
        clock: (() -> Long)? = null,
        liveChapters: Int = Int.MAX_VALUE,
        instanceKey: String? = null,
        fontOutlines: ((text: String, font: FontSpec) -> KitePath?)? = null,
    ) : this(document, engineFor, onConsole, clock, liveChapters, instanceKey, fontOutlines, ScriptMemory.DEFAULT_LIMIT)

    /** The document whose layout the scripts measure: the one the session was made with, or the last that [attach] took. */
    @kotlin.concurrent.Volatile
    public var document: EpubDocument = document
        private set

    private val started = kotlin.time.TimeSource.Monotonic.markNow()
    private val now: () -> Long = clock ?: { started.elapsedNow().inWholeMilliseconds }

    /** The chapters whose scripts run, the one used least recently first. */
    private val chapters = LinkedHashMap<Int, ChapterWindows>()

    /** The id of the next window that a script can name, and of the next pair of route ends (#613). */
    private var nextWindowId = 1
    private var nextEnd = 2

    /** Each window id's chapter windows and the frame path in them, null for the chapter's own. */
    private val windowsById = HashMap<Int, Pair<ChapterWindows, String?>>()

    /** The window that holds each end of a route between two windows' ports; ends n and n xor 1 pair up. */
    private val routeEnds = HashMap<Int, Int>()

    /** The messages that windows posted to each other, in the order the host hands them on. */
    private val deliveries = ArrayDeque<Delivery>()

    /** A message for the window [window], or for the port at the route end [end] when that is not 0. */
    private class Delivery(val window: Int, val end: Int, val source: Int, val text: String)

    private val lock = KiteLock()
    private val timerListeners = ArrayList<() -> Unit>()
    private val navigationListeners = ArrayList<(String, Boolean) -> Unit>()

    /** True while a script handles what the reader did, until it opens an address outside the book. */
    private var readerActs = false

    /**
     * The book's origin, the same in each chapter and another for another book (#500): a host
     * made from the package's unique identifier and the reader's instance key, so one reader's
     * copy has it each time it opens and another reader's copy has another (#521).
     */
    private val origin: String = "epub://" + originHost(document.epubMetadata.identifier, instanceKey)

    /** `localStorage` and `sessionStorage`, one each for the whole book. */
    private val stores = mapOf("local" to LinkedHashMap<String, String>(), "session" to LinkedHashMap<String, String>())

    /** What the scripts hold outside their engines (`documentMemoryLimitBytes`). */
    private val memory = ScriptMemory(documentMemoryLimitBytes, document.scriptLeftovers)

    /** The UTF-16 code units of the keys and values of each store, against [STORAGE_QUOTA] (#957). */
    private val storeSizes = HashMap<String, Long>()

    /** The cookies that the book's scripts set, one jar for the book as for its storage (#1250). */
    private val cookies = CookieJar()

    private val failureList = ArrayList<KiteScriptException>()

    @kotlin.concurrent.Volatile
    private var failureCopy: List<KiteScriptException> = emptyList()

    @kotlin.concurrent.Volatile
    private var timersWaiting = false

    @kotlin.concurrent.Volatile
    private var closed = false

    /**
     * The scripts that failed since the session opened, newest last: a throw, a parse error or
     * the engine's limit. It keeps the last [MAX_FAILURES], since a timer that throws each time
     * it runs would otherwise grow it for as long as the book is open.
     */
    public val failures: List<KiteScriptException> get() = failureCopy

    override val hasTimers: Boolean get() = timersWaiting

    /**
     * Moves the scripts to [document], another layout of the same book, as `EpubDocument.withSettings`
     * gives one (#1271). Each window keeps its state. One whose viewport has another size then gets a
     * `resize` event (CSSOM View, 13.1). A document over another book changes nothing.
     */
    override suspend fun attach(document: KiteDocument) {
        check(!closed) { "the script session is closed" }
        if (document === this.document || document !is EpubDocument || !document.sharesBookWith(this.document)) return
        this.document = document
        for (scripts in chapters.values.flatMap { it.all }) {
            scripts.steps("resize", "__kite_resize()")
            scripts.commit()
        }
        settle()
    }

    override suspend fun chapterOpened(chapter: Int) {
        val windows = open(chapter) ?: return
        windows.main?.followFragment()
        settle()
    }

    override suspend fun tap(page: io.github.yuroyami.kitepdf.core.KitePage, x: Double, y: Double): Boolean {
        val stage = document.stage ?: return page is EpubPage && tapBookPage(page, x, y)
        // The page of a standalone SVG counts its own pixels (#1377).
        if (stage.image.pages.none { it === page }) return false
        val scripts = open(0)?.main ?: return false
        val motion = stage.image.image.motion ?: return tapElement(scripts, scripts.elementsFromPoint(x, y).firstOrNull(), x, y)
        // A shape that moves is hit where it is drawn, and the ground between the shapes is the svg's (#1378).
        val target = motion.elementsAt(x, y, now()).firstNotNullOfOrNull { scripts.dom.fromLayout[it] } ?: scripts.elementsFromPoint(x, y).lastOrNull()
        return tapElement(scripts, target, x, y)
    }

    private suspend fun tapBookPage(page: EpubPage, x: Double, y: Double): Boolean {
        if (!page.document.sharesBookWith(document)) return false
        val windows = open(page.chapter) ?: return leaveFor(null)
        // A tap on a frame goes to the frame's document, at the point inside the frame (#528).
        var scripts = windows.main
        var at = page
        var px = x
        var py = y
        for (embed in page.embeds) {
            if (x < embed.rect.left || x > embed.rect.right || y < embed.rect.bottom || y > embed.rect.top) continue
            val path = embed.href.substringBefore('#')
            val frame = windows.frames[path] ?: break
            val (w, h) = document.frameViewportOf(page.chapter, path)
            at = document.framePage(page.chapter, path, w, h) ?: break
            scripts = frame
            px = x - embed.rect.left
            py = y - embed.rect.bottom
            break
        }
        if (scripts == null) return leaveFor(null)
        val laid = at.elementAt(px, py)
        // A shape that moves is hit where it is drawn (#1378).
        val moving = laid?.let { at.movingAt(it, px, py, now()) }?.mapNotNull { scripts.dom.fromLayout[it] }
        val target = laid?.let { scripts.dom.fromLayout[it] }?.let { (moving ?: scripts.insideSvg(it, at.svgPlaceOf(laid), px, py)).firstOrNull() ?: it }
        return tapElement(scripts, target, px / PT_PER_PX, py / PT_PER_PX)
    }

    private suspend fun tapElement(scripts: ChapterScripts, hit: KiteXmlNode.Element?, x: Double, y: Double): Boolean {
        val target = hit ?: scripts.dom.root.children.firstOrNull { it is KiteXmlNode.Element } ?: scripts.dom.root
        leaveFor(scripts)
        // A link to an animation begins it, so the viewer has nothing to follow (#1378).
        val prevented = byReader { scripts.steps("tap", "__kite_tap(${scripts.dom.idOf(target)}, $x, $y)") } == "true" ||
            (target as? KiteXmlNode.Element)?.let(scripts.motion::follow) == true
        scripts.commit()
        settle()
        return prevented
    }

    /**
     * The reader tapped in the window [next], or where no script runs for null. A control of another window
     * loses the focus, with the change that the reader made to it (HTML, 6.6.4). Answers false, as no script
     * prevented anything.
     */
    private suspend fun leaveFor(next: ChapterScripts?): Boolean {
        val before = liveTapped()?.takeIf { it !== next }
        tapped = next
        if (before != null) {
            before.steps("blur", "__kite_blur()")
            before.commit()
            if (next == null) settle()
        }
        return false
    }

    /** The window that the reader tapped last, whose focus the viewer follows. */
    private var tapped: ChapterScripts? = null

    override suspend fun focusedControl(): KiteScriptControl? = liveTapped()?.focusedControl()

    private fun liveTapped(): ChapterScripts? = tapped?.takeIf { !closed && it in (chapters[it.chapter]?.all ?: emptyList()) }

    override suspend fun typeText(key: String, text: String): KiteScriptControl? = change(key, "input", "__kite_type()", text)

    override suspend fun chooseOptions(key: String, indices: List<Int>): KiteScriptControl? =
        change(key, "change", "__kite_choose()", indices.map { it.toDouble() })

    override suspend fun blurControl(key: String) { change(key, "blur", "__kite_blur()", null) }

    /** Runs [entry] on the control [key], which reads what the reader did to it from [given]. */
    private suspend fun change(key: String, what: String, entry: String, given: Any?): KiteScriptControl? {
        val scripts = liveTapped() ?: return null
        if (scripts.focusedControl()?.key != key) return null
        scripts.given = given
        try { if (given == null) scripts.steps(what, entry) else byReader { scripts.steps(what, entry) } } finally { scripts.given = null }
        scripts.commit()
        settle()
        return liveTapped()?.focusedControl()?.takeIf { it.key == key }
    }

    override suspend fun pumpTimers(nowMillis: Long): Long? {
        var next: Long? = null
        for (scripts in chapters.values.flatMap { it.all }) {
            if (scripts.timers == 0) continue
            scripts.steps("timers", "__kite_pump(${now()})")
            scripts.tellMotion()
            val wait = scripts.nextTimer()
            scripts.commit()
            scripts.awaited?.let { next = minOf(next ?: Long.MAX_VALUE, it) }
            if (wait != null && wait >= 0) next = minOf(next ?: Long.MAX_VALUE, wait.roundToLong())
        }
        settle()
        // Messages left over from the cap go on at the next pump.
        return if (deliveries.isNotEmpty()) 0 else next
    }

    override fun onTimersChanged(listener: () -> Unit): () -> Unit {
        lock.withLock { timerListeners.add(listener) }
        return { lock.withLock { timerListeners.remove(listener) } }
    }

    override fun onNavigate(listener: (href: String) -> Unit): () -> Unit = onNavigationRequest { href, _ -> listener(href) }

    override fun onNavigationRequest(listener: (href: String, byReader: Boolean) -> Unit): () -> Unit {
        lock.withLock { navigationListeners.add(listener) }
        return { lock.withLock { navigationListeners.remove(listener) } }
    }

    /**
     * Closes every chapter's engine and keeps the session open, as a reading system unloads the
     * chapters it has to. Each keeps what its scripts made of it, and when it is next used its
     * scripts start over from its markup, as when it makes room for another chapter. A host whose
     * engines share one thread with another session's calls it to make room there.
     */
    public fun unloadChapters() {
        if (closed || chapters.isEmpty()) return
        val hadTimers = chapters.values.any { it.timers > 0 }
        for (windows in chapters.values) windows.close()
        chapters.clear()
        deliveries.clear()
        if (hadTimers) timersChanged()
    }

    /** Closes every chapter's engine. The chapters keep what the scripts made of them. */
    override fun close() {
        if (closed) return
        closed = true
        refusals?.invoke()
        for (windows in chapters.values) windows.close()
        chapters.clear()
        deliveries.clear()
        timersWaiting = false
    }

    /**
     * [chapter]'s windows, its own and its frames', run the first time and after their engines
     * were closed to make room; null for a chapter the book does not have or where no script
     * runs, which takes no engine and leaves the others open. The chapter becomes the one used last.
     */
    private suspend fun open(chapter: Int): ChapterWindows? {
        check(!closed) { "the script session is closed" }
        if (chapter !in 0 until document.chapterCount) return null
        chapters.remove(chapter)?.let { windows ->
            chapters[chapter] = windows
            return windows
        }
        if (!document.isScripted(chapter)) return null
        val scripted = document.hasOwnScripts(chapter)
        val all = document.framesOf(chapter)
        // A frame needs an engine beside its chapter's, which an engine that cannot share its thread does not allow.
        val frames = if (liveChapters > 1) all.map { it.first }.filter(document::isScriptedFrame) else emptyList()
        if (!scripted && frames.isEmpty()) return null
        // Room first: an engine that cannot share its thread opens only once the other has closed.
        // The same when those open hold so much that another one could not write.
        var dropped = false
        while (chapters.size >= liveChapters || (chapters.isNotEmpty() && memory.isCrowded())) {
            val eldest = chapters.keys.first()
            chapters.remove(eldest)?.let { if (it.timers > 0) dropped = true; it.close() }
        }
        if (dropped) timersChanged()
        // Its pages move on the clock that its scripts read (#1378).
        document.setScriptClock(chapter, now)
        val windows = ChapterWindows(chapter)
        for ((path, around) in all) { windows.parents[path] = around; windows.known += path }
        chapters[chapter] = windows
        // A frame's document loads before the load event of the document around it (HTML, 4.8.5).
        // Each window is in place before it starts, so the timers it sets count.
        val startFrames: suspend () -> Unit = {
            for (path in frames) ChapterScripts(chapter, path).also { windows.frames[path] = it }.start()
        }
        if (scripted) ChapterScripts(chapter).also { windows.main = it }.start(beforeLoad = startFrames) else startFrames()
        return windows
    }

    /**
     * The windows of one chapter: its own, when its document has scripts, and its frames' (#528).
     * Each window, with or without scripts, has an id that the scripts of the others name it by (#613).
     */
    private inner class ChapterWindows(val chapter: Int) {
        var main: ChapterScripts? = null
        val frames = LinkedHashMap<String, ChapterScripts>()
        val all: List<ChapterScripts> get() = listOfNotNull(main) + frames.values
        val timers: Int get() = all.sumOf { it.timers }

        /** The path of the document around each frame's, null for the chapter's. */
        val parents = HashMap<String, String?>()

        /** The frames whose windows started, or that have no scripts to start. */
        val known = HashSet<String>()
        private val ids = HashMap<String?, Int>()

        /** The id of the window of the frame at [path], or of the chapter's for null. */
        fun idOf(path: String?): Int = ids.getOrPut(path) { nextWindowId++.also { windowsById[it] = this to path } }

        fun live(path: String?): ChapterScripts? = if (path == null) main else frames[path]

        fun close() {
            all.forEach { it.close() }
            for (id in ids.values) windowsById.remove(id)
            routeEnds.values.removeAll { it in ids.values }
        }
    }

    /** The window with scripts that [id] names, or null when it has none or has closed. */
    private fun liveWindow(id: Int): ChapterScripts? {
        val (windows, path) = windowsById[id] ?: return null
        return if (chapters[windows.chapter] === windows) windows.live(path) else null
    }

    /**
     * Hands on the messages that windows posted to each other and runs what each one queued, up
     * to [MAX_DELIVERIES] at a time, then opens the frames that scripts added (#613). It runs after
     * the host's own calls into the scripts, never inside one, so a script that posts goes on first.
     */
    private suspend fun settle() {
        var left = MAX_DELIVERIES
        while (!closed) {
            val d = deliveries.removeFirstOrNull()
            if (d == null) {
                if (openAddedFrames()) continue
                break
            }
            if (left-- == 0) { deliveries.addFirst(d); break }
            val to = if (d.end != 0) routeEnds[d.end] ?: continue else d.window
            val target = liveWindow(to) ?: continue
            target.delivery = d
            target.steps("message", "__kite_deliver()")
            target.delivery = null
            target.steps("timers", "__kite_pump(${now()})")
            target.commit()
        }
        timersChanged()
    }

    /**
     * Starts the window of each scripted frame that a script added to a document, and gives each
     * new frame element its load event. Answers whether anything ran.
     */
    private suspend fun openAddedFrames(): Boolean {
        var ran = false
        for (windows in chapters.values.toList()) {
            for (scripts in windows.all) {
                if (!scripts.framesChanged()) continue
                for (path in scripts.framePaths()) {
                    if (path == scripts.path || !windows.known.add(path)) continue
                    if (path !in windows.parents) windows.parents[path] = scripts.frame
                    if (liveChapters > 1 && document.isScriptedFrame(path) && depthOf(windows, scripts.frame) < MAX_FRAME_DEPTH) {
                        ChapterScripts(windows.chapter, path).also { windows.frames[path] = it }.start()
                    }
                }
                scripts.steps("load", "__kite_frames_loaded()")
                scripts.commit()
                ran = true
            }
        }
        return ran
    }

    private fun depthOf(windows: ChapterWindows, path: String?): Int {
        var depth = 0
        var at = path
        while (at != null && depth <= MAX_FRAME_DEPTH) { at = windows.parents[at]; depth++ }
        return depth
    }

    /** Stops the listening for remote addresses that the book does not name, from the first window on. */
    private var refusals: (() -> Unit)? = null

    private fun recordFailure(failure: KiteScriptException) {
        // A message is cut, and the cause, which holds the engine's value, is not kept, so 100
        // failures of a megabyte each cannot hold 200 MB (#960).
        val message = failure.message.orEmpty()
        val kept = KiteScriptException(if (message.length > MAX_FAILURE_MESSAGE) message.take(MAX_FAILURE_MESSAGE) + "..." else message)
        // A paint of the page on another thread records the remote address that it does not load.
        lock.withLock {
            failureList.add(kept)
            if (failureList.size > MAX_FAILURES) failureList.removeAt(0)
            failureCopy = failureList.toList()
        }
    }

    private fun timersChanged() {
        timersWaiting = chapters.values.any { it.timers > 0 } || deliveries.isNotEmpty()
        lock.withLock { timerListeners.toList() }.forEach { it() }
    }

    /** Runs [block], the scripts' answer to something the reader did. */
    private inline fun <T> byReader(block: () -> T): T {
        readerActs = true
        try { return block() } finally { readerActs = false }
    }

    private fun navigate(href: String) {
        val byReader = readerActs
        // One tap opens one address outside the book, as a browser uses up the activation of a click.
        if (LINK_SCHEME.containsMatchIn(href)) readerActs = false
        lock.withLock { navigationListeners.toList() }.forEach { it(href, byReader) }
    }

    /**
     * One window: its engine, its live tree and what binds the two. The window of a chapter, or,
     * with a [frame], of the document at that path that a frame of the chapter shows (#528). A
     * frame's window has the book's origin and a tree of its own. Its `parent` and `top` are
     * windows of another origin, so its scripts cannot reach the chapter around it, as EPUB 3.3
     * says of a container-constrained script (#613).
     */
    private inner class ChapterScripts(val chapter: Int, val frame: String? = null) {
        /** How a failure names this window. */
        val label: String = if (frame == null) "chapter $chapter" else "chapter $chapter, frame $frame"

        /** The zip path of the window's document, and its folder. */
        val path: String = frame ?: document.chapterPath(chapter)
        val dir: String = frame?.substringBeforeLast('/', "") ?: document.chapterDir(chapter)

        /** Who owns the blob URLs this window's scripts make: the chapter, or a key of the frame's own. */
        val blobKey: Int = if (frame == null) chapter else document.blobUrls.frameKey()

        /** Null when it would not open, so nothing runs here. */
        private val opened: KiteScriptEngine? = try {
            if (refusals == null) refusals = document.scriptsStart { url ->
                recordFailure(KiteScriptException("$url is outside the book, and only a script names it, so it does not load"))
            }
            engineFor(chapter)
        } catch (failure: Throwable) {
            // A QuickJS library that does not load throws an Error, UnsatisfiedLinkError or
            // NoClassDefFoundError, which is a script failure like any other, never the app's end (#830).
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            recordFailure(KiteScriptException("$label: the engine did not open: ${failure.message}", failure))
            null
        }
        val engine: KiteScriptEngine get() = checkNotNull(opened)
        /** The document's media type, which makes it an HTML or an XML one (#541). */
        val contentType: String = document.resourceType(path)?.lowercase() ?: "application/xhtml+xml"
        /** The message that the host hands this window now, which `__kite.delivery` answers (#613). */
        var delivery: Delivery? = null

        /** What the reader did to the control with the focus, a text or a list of options, which `__kite.given` answers (#1280). */
        var given: Any? = null

        /** The control with the focus, where the page of the chapter shows it, when the reader can change it (#1280). */
        fun focusedControl(): KiteScriptControl? {
            val id = call("focus") { engine.evaluate("__kite_active()", "focus")?.toDoubleOrNull()?.toInt() } ?: return null
            val el = dom.node(id) as? KiteXmlNode.Element ?: return null
            val laid = dom.toLayout[el] ?: return null
            for ((index, page) in document.pagesIn(chapter).withIndex()) {
                val embed = if (frame == null) null else page.embeds.firstOrNull { it.href.substringBefore('#') == frame } ?: continue
                val r = (if (embed == null) page.boundsOf(laid) else boundsOf(laid)) ?: continue
                val dx = embed?.rect?.left ?: 0.0
                val dy = embed?.rect?.bottom ?: 0.0
                val rect = KiteRectangle(r.left + dx, r.bottom + dy, r.right + dx, r.top + dy)
                return controls.control(el, "$label#$id", KiteLocation(chapter, index), rect)
            }
            return null
        }

        /** The windows this one names: its own, the one around it or null, and the chapter's. */
        private val windows: ChapterWindows get() = checkNotNull(chapters[chapter])
        private val windowId: Int by lazy { windows.idOf(frame) }

        private var frameVersion = -1

        /** Whether the tree changed since the frames were last looked at, so a frame may have come or gone. */
        fun framesChanged(): Boolean {
            if (!usable || frameVersion == dom.version) return false
            frameVersion = dom.version
            return true
        }

        /** The iframe and object elements of the tree that show a document, in tree order (#613). */
        private fun frameElements(): List<KiteXmlNode.Element> =
            elementsAt(dom.root) { (isHtml(it, "iframe") || isHtml(it, "object")) && document.frameTargetOf(dir, it) != null }

        /**
         * The elements at and under [node] that [keep] takes, in tree order, looking inside a kept one
         * only when [inside], and in the content of a `template` only when [templates]. A loop and a stack of its own, as ScriptDom's walks have, because a script
         * can nest its tree past any call stack: 30,000 levels overflowed it on JS and wasm (#955).
         */
        private fun elementsAt(
            node: KiteXmlNode,
            inside: Boolean = true,
            templates: Boolean = false,
            keep: (KiteXmlNode.Element) -> Boolean,
        ): List<KiteXmlNode.Element> {
            val out = ArrayList<KiteXmlNode.Element>()
            val stack = ArrayList<KiteXmlNode.Element>()
            if (node is KiteXmlNode.Element) stack.add(node)
            while (stack.isNotEmpty()) {
                val e = stack.removeAt(stack.lastIndex)
                if (keep(e)) {
                    out.add(e)
                    if (!inside) continue
                }
                val children = if (templates) dom.markupChildren(e) else e.children
                for (i in children.indices.reversed()) (children[i] as? KiteXmlNode.Element)?.let(stack::add)
            }
            return out
        }

        fun framePaths(): List<String> = frameElements().mapNotNull { document.frameTargetOf(dir, it) }.distinct()

        /** Which window [dest] names: a window's id, or minus a route end for the window that holds it. */
        private fun destination(dest: Int): Int = if (dest >= 0) dest else routeEnds[-dest] ?: 0

        val dom: ScriptDom = ScriptDom(
            if (frame == null) document.sourceChapterTree(chapter) else checkNotNull(document.frameSourceTree(frame)),
            html = contentType == "text/html",
            markup = if (frame == null) document.chapterText(chapter) else document.frameText(frame),
            address = "$origin/$path",
        )

        private var cascade: ScriptCascade? = null

        /** The style of each element from the document element down to [el], in the script's tree. */
        private fun stylesTo(el: KiteXmlNode.Element): List<ComputedStyle> {
            // The rules are those of the last layout, so a style sheet that changed since needs a new one.
            if (dom.sheetsChanged()) layoutForMeasure()
            val document = document
            val versions = listOf(dom.version, document.chapterVersionOf(chapter), if (frame == null) 0 else document.frameVersionOf(chapter, frame))
            val current = cascade?.takeIf { it.document === document && it.versions == versions }
                ?: ScriptCascade(document, versions, resolver()).also { cascade = it }
            return current.stylesTo(el)
        }

        private fun resolver() = if (frame == null) document.scriptStylesOf(chapter) else document.frameStylesOf(chapter, frame)

        private fun styleOf(el: KiteXmlNode.Element): ComputedStyle = stylesTo(el).lastOrNull() ?: resolver().initial()

        /** The text of [el] as the page shows it (HTML, 3.2.7; #1258), or all its text when the page does not show [el]. */
        private fun innerTextOf(el: KiteXmlNode.Element): String {
            val styles = if (dom.isConnected(el)) stylesTo(el) else emptyList()
            if (styles.isEmpty() || styles.any { it.display == Display.NONE }) return dom.textOf(el)
            val resolver = resolver()
            val ancestors = generateSequence(el.parent) { it.parent }.takeWhile { it.parent != null }.toList()
            return RenderedText(
                styleOf = { e, above, parent -> resolver.compute(e, above, parent) },
                tagOf = { e -> dom.nameOf(e).let { if (it.namespace == ScriptDom.XHTML_NS) it.localName else null } },
            ).of(el, ancestors, styles.last())
        }

        /**
         * The offset parent of [el] and where the border box of [el] starts in its padding box, in points
         * (CSSOM View, 7.1; #1264): the nearest positioned element above it, or a `td`, `th` or `table`
         * above an element that is not positioned, or else the body. Null parent for the document
         * element, the body, an element with no box and one of `position: fixed`, whose place is that
         * on the page. A body that is not positioned has its place on the page too, as in browsers.
         */
        private fun offsetsOf(el: KiteXmlNode.Element): Triple<KiteXmlNode.Element?, Double, Double> {
            layoutForMeasure()
            val none = Triple<KiteXmlNode.Element?, Double, Double>(null, 0.0, 0.0)
            if (!dom.isConnected(el)) return none
            val styles = stylesTo(el)
            if (styles.any { it.display == Display.NONE }) return none
            val box = dom.toLayout[el]?.let(::boundsOf)
            val x = box?.left ?: 0.0
            val y = box?.bottom ?: 0.0
            if (isHtml(el, "body")) return none
            if (el.parent === dom.root || styles.last().position == CssPosition.FIXED) return Triple(null, x, y)
            val positioned = styles.last().holdsAbsolute
            var at = el.parent
            var i = styles.size - 2
            while (at != null && at !== dom.root && i >= 0) {
                val style = styles[i--]
                val isBody = isHtml(at, "body")
                val own = style.holdsAbsolute
                val cell = !positioned && (isHtml(at, "td") || isHtml(at, "th") || isHtml(at, "table"))
                if (own || cell || isBody) {
                    if (isBody && !own) return Triple(at, x, y)
                    val outer = dom.toLayout[at]?.let(::boundsOf) ?: return Triple(at, x, y)
                    return Triple(at, x - outer.left - style.borderLeft.effective, y - outer.bottom - style.borderTop.effective)
                }
                at = at.parent
            }
            return Triple(null, x, y)
        }

        /**
         * The boxes that [range] selects, in points: of each element it holds whole, and of the part of
         * each line that the text it holds takes (CSSOM View, 8; #1262). The layout keeps where a glyph is in
         * the text of its element, which is that of its text nodes one after the other.
         */
        private fun rectsOf(range: TreeChanges.LiveRange): List<KiteRectangle> {
            layoutForMeasure()
            if (!dom.isConnected(range.start.node)) return emptyList()
            val out = ArrayList<KiteRectangle>()
            fun text(node: KiteXmlNode, from: Int, to: Int) {
                if (node !is KiteXmlNode.Text || from >= to) return
                val parent = dom.parentOf(node) ?: return
                val laid = dom.toLayout[parent] ?: return
                var before = 0
                for (c in parent.children) { if (c === node) break; if (c is KiteXmlNode.Text) before += c.text.length }
                out += textRectsOf(laid, before + from, before + to)
            }
            val start = range.start
            val end = range.end
            if (start.node === end.node && start.node is KiteXmlNode.Text) {
                text(start.node, start.offset, end.offset)
                return out
            }
            text(start.node, start.offset, dom.changes.lengthOf(start.node))
            for (n in dom.changes.contained(range)) when (n) {
                is KiteXmlNode.Text -> text(n, 0, n.text.length)
                is KiteXmlNode.Element -> dom.toLayout[n]?.let(::boundsOf)?.let(out::add)
                is KiteXmlNode.Comment -> {}
            }
            text(end.node, 0, end.offset)
            return out
        }

        private fun textRectsOf(laid: KiteXmlNode.Element, from: Int, until: Int): List<KiteRectangle> =
            if (frame == null) document.scriptTextRectsOf(chapter, laid, from, until) else document.frameTextRectsOf(chapter, frame, laid, from, until)

        private fun boundsOf(laid: KiteXmlNode.Element): KiteRectangle? =
            if (frame == null) document.scriptBoundsOf(chapter, laid) else document.frameBoundsOf(chapter, frame, laid)

        private fun usesTarget(): Boolean = if (frame == null) document.usesTarget(chapter) else document.frameUsesTarget(chapter, frame)

        /** The canvases of the chapter's scripts and what they drew (#501). */
        val canvases = CanvasHost(
            nodeOf = { dom.node(it) },
            currentColor = { el ->
                if (!dom.isConnected(el)) CanvasColor.BLACK
                else styleOf(el).ink.let { (c, alpha) ->
                    CanvasColor((c.r * 255).roundToInt(), (c.g * 255).roundToInt(), (c.b * 255).roundToInt(), (alpha * 255).roundToInt())
                }
            },
            fontBase = { el -> if (dom.isConnected(el)) styleOf(el).fontSizePt / PT_PER_PX else 10.0 },
            imageOf = ::canvasImage,
            isHtml = ::isHtml,
            changed = { dom.dirty = true },
            images = document.canvasImages,
            load = { href -> document.svgResource(dir, href, chapter) },
            fontOutlines = fontOutlines,
            take = ::take,
            textLost = {
                if (!toldOfText) recordFailure(KiteScriptException("$label: a canvas with thousands of drawings became one image without its text, since the host gives no text outlines"))
                toldOfText = true
            },
        )

        private var toldOfText = false

        /** What this window puts in the book, which outlives it. */
        private val work = document.scriptWork(chapter, frame, canvases.owner, blobKey)

        private fun landed() = document.scriptLeftovers.landed("$chapter/$path", work)

        /** Asks for [bytes] more for the scripts, and tells of the limit when they may not have them. */
        private fun take(bytes: Long): Boolean {
            if (bytes <= 0) return true
            val full = memory.isFull
            if (memory.take(bytes)) return true
            if (!full) recordFailure(KiteScriptException("$label: the scripts of the book hold more than ${memory.limit} bytes outside their engines, the limit of the app"))
            return false
        }

        /** What this window holds, for [memory]. */
        private val held = object : ScriptMemory.Window {
            override fun trim(caches: Boolean): Boolean = canvases.trim(caches)
            override fun bytes(): Long = dom.bytes() + canvases.bytes() + document.blobUrls.bytesOf(blobKey) + imageSizes.keys.sumOf { ScriptMemory.of(it) } +
                deliveries.sumOf { if (it.source == windowId) ScriptMemory.HANDLE + ScriptMemory.of(it.text) else 0L }
        }

        /** The SVG elements of the live tree: their boxes, matrices and lengths, and which one is at a point (#1377). */
        val svg = SvgHost(
            dom,
            host = { root -> if (document.stage != null) null else document.scriptSvgHostOf(chapter, svgRules(), root) },
            styleSheets = { if (document.stage != null) null else svgRules() },
            place = ::svgPlace,
            load = { href -> document.svgResource(dir, href, chapter) },
            layOut = { if (document.stage == null) layoutForMeasure() },
            inDocument = document.stage == null,
        )

        /** The clocks of the SVGs of the live tree, and what their animations wait for (#1378). */
        val motion = SvgMotionHost(
            dom, svg::rootOf,
            host = { root -> if (document.stage != null) null else document.scriptSvgHostOf(chapter, svgRules(), root) },
            keyframes = { if (document.stage != null) emptyList() else io.github.yuroyami.kitepdf.epub.css.keyframesIn(svgRules()) },
            now = now,
        )

        private var svgRulesVersion = -1
        private var svgRulesRead: List<io.github.yuroyami.kitepdf.epub.css.StyleRule> = emptyList()

        /** The style sheets of the page. A change of one shows once the page is laid out, as in [computed]. */
        private fun svgRules(): List<io.github.yuroyami.kitepdf.epub.css.StyleRule> {
            if (svgRulesVersion != dom.version) {
                svgRulesVersion = dom.version
                svgRulesRead = document.scriptRulesOf(chapter, frame)
            }
            return svgRulesRead
        }

        /** Where [root], an outermost `svg`, stands in the window, in CSS pixels. */
        private fun svgPlace(root: KiteXmlNode.Element): SvgPlace? {
            if (document.stage != null) return SvgPlace(KiteMatrix.IDENTITY, svg.geometryOf(root).width, svg.geometryOf(root).height)
            layoutForMeasure()
            val laid = dom.toLayout[root] ?: return null
            return document.scriptSvgPlaceOf(chapter, frame, laid)?.let { SvgPlace(inPixels(it.matrix), it.width, it.height) }
        }

        private fun inPixels(m: KiteMatrix) =
            KiteMatrix(m.a / PT_PER_PX, m.b / PT_PER_PX, m.c / PT_PER_PX, m.d / PT_PER_PX, m.e / PT_PER_PX, m.f / PT_PER_PX)

        /**
         * What [el], an element the layout found at the point in display space, holds there when it is an
         * outermost `svg` that [place] puts on the page: its shapes, the topmost first (#1377).
         */
        fun insideSvg(el: KiteXmlNode.Element, place: SvgPlace?, x: Double, y: Double): List<KiteXmlNode.Element> {
            if (place == null || svg.rootOf(el) !== el) return emptyList()
            return svg.elementsAt(el, inPixels(place.matrix), x / PT_PER_PX, y / PT_PER_PX)
        }

        /** The elements at a point of the window, in CSS pixels, the topmost first (CSSOM View, 5). */
        fun elementsFromPoint(x: Double, y: Double): List<KiteXmlNode.Element> {
            if (document.stage != null) {
                val root = dom.root.children.firstOrNull { it is KiteXmlNode.Element } as? KiteXmlNode.Element ?: return emptyList()
                val (w, h) = document.scriptViewportOf(chapter)
                if (x < 0 || y < 0 || x > w / PT_PER_PX || y > h / PT_PER_PX) return emptyList()
                return (if (svg.rootOf(root) === root) svg.elementsAt(root, x, y) else emptyList()) + root
            }
            layoutForMeasure()
            val laid = document.scriptElementAt(chapter, frame, x * PT_PER_PX, y * PT_PER_PX) ?: return emptyList()
            val el = dom.fromLayout[laid] ?: return emptyList()
            val out = ArrayList(if (svg.rootOf(el) === el) svg.elementsAt(el, x, y) else emptyList())
            // Then the element and those around it whose boxes hold the point. What a box covers of its siblings is not listed.
            var at: KiteXmlNode.Element? = el
            while (at != null && at !== dom.root) {
                val box = dom.toLayout[at]?.let(::boundsOf)
                if (at === el || (box != null && x * PT_PER_PX in box.left..box.right && y * PT_PER_PX in box.bottom..box.top)) out += at
                at = at.parent
            }
            return out
        }

        init {
            // A canvas of a tree that the script and every document let go keeps no context (#885).
            dom.purged = { canvases.forget(it); svg.forget(it); motion.forget(it) }
            dom.listener = svg
        }

        /** The size of each image a canvas drew, by its address, or null for one that does not decode. */
        private val imageSizes = HashMap<String, Pair<Double, Double>?>()

        private fun isHtml(el: KiteXmlNode.Element, localName: String): Boolean =
            dom.nameOf(el).let { it.namespace == ScriptDom.XHTML_NS && it.localName == localName }

        /** An `img` or an SVG `image` as a canvas draws it, or null when it has no picture to draw. */
        private fun canvasImage(el: KiteXmlNode.Element): CanvasSource? {
            val name = dom.nameOf(el)
            val href = when {
                name.namespace == ScriptDom.XHTML_NS && name.localName == "img" -> dom.attr(el, "src")
                name.namespace == ScriptDom.SVG_NS && name.localName == "image" ->
                    dom.attr(el, "href") ?: dom.attr(el, "href", "http://www.w3.org/1999/xlink")
                else -> null
            }?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val size = imageSizes.getOrPut(href) {
                val bytes = if (KiteDataUrl.isDataUrl(href)) KiteDataUrl.decode(href)?.bytes
                else document.svgResource(dir, href, chapter)
                bytes?.let { b ->
                    KiteImageData.fromEncodedImage(b)?.let { it.width.toDouble() to it.height.toDouble() }
                        ?: SvgImage.parse(b)?.let { it.width to it.height }
                }
            } ?: return null
            return CanvasSource.Image(href, size.first, size.second)
        }

        private val controls = FormControls(dom)

        /** The timers and frames its scripts wait on. */
        var timers = 0
            get() = field + if (awaited != null) 1 else 0

        /** How long until the scripts hear of an animation, as the last call left it, or null when they do not (#1378). */
        var awaited: Long? = null
            private set

        /** The fragment of the document's URL, which the book's document keeps for a chapter (#550). */
        private var fragment: String? = if (frame == null) document.fragmentOf(chapter) else null

        private var holdsTree = frame == null

        init {
            if (holdsTree) document.holdTree(chapter, true)
            dom.attributeSet = canvases::attributeSet
            dom.controlContent = controls::shown
            // The layout of the markup shows no control, so the first commit lays the chapter out again.
            if (controls.any()) dom.dirty = true
            dom.canvasContent = { el -> if (isHtml(el, "canvas")) canvases.svgOf(el) else null }
        }

        /** The chapter's URL, with its fragment. */
        fun location(): String = "$origin/" + path + (fragment?.let { "#$it" } ?: "")

        /**
         * Moves to [to], a fragment of this chapter, as navigating to a fragment does (HTML, 7.4.6.4):
         * the URL takes it, the element it indicates becomes the target, and the book's document
         * keeps it for the chapter. Answers the URL before the move.
         */
        fun moveToFragment(to: String): String {
            val old = location()
            fragment = normalizedFragment(to)
            if (frame == null) document.setFragment(chapter, to)
            dom.retarget(fragment, restyle = usesTarget())
            return old
        }

        /**
         * Takes the fragment that the viewer reached in the chapter since its scripts last saw one:
         * the scripts get `popstate`, then `hashchange` as a task (#550).
         */
        suspend fun followFragment() {
            if (frame != null) return
            val reached = document.fragmentOf(chapter) ?: return
            if (reached == fragment) return
            val old = moveToFragment(reached)
            steps("fragment", "__kite_fragment(\"" + old.replace("\\", "\\\\").replace("\"", "\\\"") + "\")")
            commit()
        }

        /** Where the next `document.write` of each script goes: after what the script wrote last. */
        private val writeCursors = HashMap<Int, KiteXmlNode>()

        /** False once the engine or the DOM failed to start, so nothing more runs here. */
        private var usable = opened != null

        /** What the last call that failed threw, until the window has heard of it (#1281). */
        private var thrown: KiteScriptError? = null

        /** Runs [block] against the engine; a failure is recorded, and answers null. */
        inline fun <T> call(what: String, block: () -> T): T? {
            if (!usable) return null
            return try {
                block()
            } catch (failure: KiteScriptException) {
                recordFailure(KiteScriptException("$label, $what: ${failure.message}", failure))
                thrown = failure.error
                null
            }
        }

        /**
         * Runs [entry], one of the prelude's starts, then each callback it has left in a call of
         * its own (#535). The engine runs the promise jobs of a call once it returns, so the jobs
         * of each callback run before the next one, as HTML runs a microtask checkpoint after
         * each callback it invokes. Answers what the steps returned, or null when a call failed.
         * An error of the engine's own that no code of the book is part of has its place in [file].
         * The book's code runs in them, so on the web a long one pauses and lets the page draw (#489).
         */
        suspend fun steps(what: String, entry: String, file: String = what): String? {
            var answer = call(what) { engine.evaluatePausing(entry, file) }
            while (answer == MORE) answer = call(what) { engine.evaluatePausing("__kite_step()", what) }
            tellRejections()
            return answer
        }

        /** True once a promise was rejected with no handler, until the window hears of it (#1267). */
        private var rejections = false

        /** What the engine saw promises rejected with that the DOM did not see, until the DOM takes them. */
        private var unseen: List<Any?> = emptyList()

        /** The promise that a script of the markup ended with, while the DOM takes it. */
        private var result: Any? = null

        /**
         * Tells the window of the promises that were rejected with no handler, once the promise
         * jobs of the call at hand have run (HTML, 8.1.4.7; #1267). One that is rejected meanwhile
         * waits for the next pump.
         */
        private suspend fun tellRejections() {
            unseen = if (usable) engine.takeRejections().map { it.value } else emptyList()
            if (!rejections && unseen.isEmpty()) return
            rejections = false
            var answer = call("rejection") { engine.evaluatePausing("__kite_rejections()", "rejection") }
            while (answer == MORE) answer = call("rejection") { engine.evaluatePausing("__kite_step()", "rejection") }
        }

        /** How long until the window's next timer or animation frame, in milliseconds, or null. */
        fun nextTimer(): Double? = call("timers") { engine.evaluate("__kite_wait()", "timers")?.toDoubleOrNull() }

        /**
         * Hands the layout the tree as the scripts left it, when they changed it, and settles the
         * book's blob URLs: what the tree names stays with it, and what the call revoked goes (#533).
         */
        fun commit() {
            val tree = try {
                if (usable && motion.changed()) dom.dirty = true
                if (dom.dirty) snapshot() else null
            } catch (failure: Throwable) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                recordFailure(KiteScriptException("chapter $chapter, layout: ${failure::class.simpleName}: ${failure.message}", failure))
                null
            }
            if (tree != null) {
                try {
                    if (frame == null) document.replaceChapterTree(chapter, tree) else document.replaceFrameTree(chapter, frame, tree)
                    landed()
                } catch (failure: IllegalStateException) {
                    // The tree before it stays laid out (#955).
                    recordFailure(KiteScriptException("chapter $chapter, layout: ${failure.message}", failure))
                }
            } else if (measured != null) {
                document.announceTreeChange()
            }
            // The blob URLs a measured tree names stay with it, as a committed one's do.
            document.blobUrls.settle(blobKey, tree ?: measured)
            measured = null
            awaited = motion.untilHappening()
        }

        /** The copy of the tree for the layout, in which the animations of its SVGs go on (#1378). */
        private fun snapshot(): KiteXmlNode.Element = dom.snapshot().also { motion.write(dom.toLayout) }

        /** Tells the scripts which animations began, repeated or ended since they were last told. */
        suspend fun tellMotion() {
            val list = motion.happenings()
            if (list.isEmpty()) return
            steps("animation", "__kite_motion([" + list.joinToString(",") { if (it is String) "'" + it + "'" else it.toString() } + "])")
        }

        /** The tree a measurement laid out that no announcement has told the viewers of yet (#874). */
        private var measured: KiteXmlNode.Element? = null

        /**
         * Lays the tree out for a measurement when the scripts changed it, without telling the
         * viewers: the call that measures announces once when it ends, as a browser paints once
         * per frame, so a loop that measures does not make every viewer count its pages (#874).
         */
        fun layoutForMeasure() {
            if (!dom.dirty) return
            val tree = snapshot()
            if (frame == null) document.replaceChapterTree(chapter, tree, announce = false)
            else document.replaceFrameTree(chapter, frame, tree, announce = false)
            landed()
            measured = tree
        }

        fun frameCount(): Int = frameElements().size

        /** Closes the engine, which revokes the blob URLs its scripts made, as a browser does when a page unloads (#533). */
        fun close() {
            if (holdsTree) { holdsTree = false; document.holdTree(chapter, false) }
            runCatching { opened?.close() }
            document.blobUrls.closeChapter(blobKey)
            canvases.release()
            memory.close(held)?.let { document.scriptLeftovers.leave("$chapter/$path", work, it) }
        }

        /** Runs the document's scripts, then [beforeLoad], then the load event. */
        suspend fun start(beforeLoad: suspend () -> Unit = {}) {
            // The layout shows what scripts made of the document before, so it takes this run's
            // tree even when the scripts change nothing.
            val version = if (frame == null) document.chapterVersionOf(chapter) else document.frameVersionOf(chapter, frame)
            if (version > 0) dom.dirty = true
            if (!usable) {
                beforeLoad()
                commit()
                return
            }
            bind()
            try {
                engine.evaluate(DOM_PRELUDE, DOM_FILE)
            } catch (failure: KiteScriptException) {
                // Without its DOM no script of the chapter can run, so none is tried.
                recordFailure(KiteScriptException("$label: the DOM did not start: ${failure.message}", failure))
                usable = false
                beforeLoad()
                commit()
                return
            }
            document.scriptLeftovers.open("$chapter/$path", work)
            memory.open(held)
            // Scripts run here, so `noscript` content does not show, as in a browser that runs them.
            for (noscript in elementsIn(dom.root, "noscript")) dom.remove(null, noscript)
            // A parser makes an element when it reaches its start tag, and a handler attribute takes
            // its place in the listener list then (#539): the elements before a script are made
            // before it runs, those after it once it ran.
            val handlers = ArrayList<Int>()
            val scripts = ArrayList<Pair<KiteXmlNode.Element, Int>>()
            fun walk(e: KiteXmlNode.Element) {
                if (dom.attributes(e).any { it.namespace == null && it.localName.length > 2 && it.localName.startsWith("on") }) handlers.add(dom.idOf(e))
                if (isScript(e)) scripts.add(e to handlers.size) else for (c in e.children) if (c is KiteXmlNode.Element) walk(c)
            }
            walk(dom.root)
            if (handlers.isNotEmpty()) call("markup") { engine.evaluate("__kite_markup([${handlers.joinToString(",")}])", "markup") }
            // These are the parser's: a script that moves one does not make it run before its turn (#935).
            if (scripts.isNotEmpty()) call("parser") { engine.evaluate("__kite_parser_scripts([${scripts.joinToString(",") { dom.idOf(it.first).toString() }}])", "parser") }
            // HTML, 4.12.1.1: a classic script with a src and defer runs after the parse, in order, before
            // DOMContentLoaded, and one with async when it is ready, which for a file of the book is then too.
            val deferred = ArrayList<KiteXmlNode.Element>()
            val async = ArrayList<KiteXmlNode.Element>()
            // A module waits for the parse as a script with defer does, inline too.
            for ((script, reached) in scripts) {
                val external = !sourceOf(script)?.trim().isNullOrEmpty()
                when {
                    kindOf(script) == ScriptKind.MODULE -> if (dom.attr(script, "async") != null) async += script else deferred += script
                    external && dom.attr(script, "async") != null -> async += script
                    external && dom.attr(script, "defer") != null -> deferred += script
                    else -> runScript(script, reached)
                }
            }
            for (script in deferred) runScript(script, handlers.size)
            for (script in async) runScript(script, handlers.size)
            beforeLoad()
            steps("load", "__kite_loaded()")
            motion.begin()
            commit()
        }

        /** The HTML `img` elements with a `src` at and under [node], in tree order. */
        private fun imagesIn(node: KiteXmlNode): List<KiteXmlNode.Element> =
            elementsAt(node) { isHtml(it, "img") && dom.attr(it, "src") != null }

        /** The [tag] elements under [el], in tree order, not looking inside one. */
        private fun elementsIn(el: KiteXmlNode.Element, tag: String): List<KiteXmlNode.Element> {
            val out = ArrayList<KiteXmlNode.Element>()
            el.walkUnder { c ->
                val found = c is KiteXmlNode.Element && c.tag == tag
                if (found) out.add(c as KiteXmlNode.Element)
                !found
            }
            return out
        }

        /**
         * Runs one script, inline or from the zip, once the parser reached the first [reached]
         * elements of the markup with handler attributes. A data block does not run.
         */
        private suspend fun runScript(script: KiteXmlNode.Element, reached: Int) {
            val id = dom.idOf(script)
            val kind = kindOf(script) ?: return
            if (kind != ScriptKind.CLASSIC) {
                call("current") { engine.evaluate("__kite_current(null, $reached)", "current") }
                if (kind == ScriptKind.MODULE) steps(sourceOf(script)?.trim() ?: "module", "__kite_module($id)", DOM_FILE)
                else steps("import map", "__kite_import_map($id)", DOM_FILE)
                return
            }
            val (name, source) = scriptSource(script) ?: return
            call("current") { engine.evaluate("__kite_current($id, $reached)", "current") }
            thrown = null
            call(name) { engine.evaluatePausing(source, name) }
            val failed = thrown
            result = if (failed == null) engine.lastPromise else null
            if (result != null) call("result") { engine.evaluate("__kite_result()", "result") }
            result = null
            call("current") { engine.evaluate("__kite_current(null)", "current") }
            // The window hears of what the script threw, and not of a limit that stopped it (HTML, 8.1.4.3; #1281).
            if (failed != null) {
                thrown = failed
                steps("error", "__kite_script_error()")
                thrown = null
            }
            tellRejections()
        }

        private fun isScript(el: KiteXmlNode.Element): Boolean =
            el.tag == "script" && dom.nameOf(el).namespace.let { it == ScriptDom.XHTML_NS || it == ScriptDom.SVG_NS || it == null }

        /** The address of the file of [script]: HTML's `src`, or the `href` or `xlink:href` of an SVG one (SVG 2, 15.4 and 16.1.6). */
        private fun sourceOf(script: KiteXmlNode.Element): String? =
            if (dom.nameOf(script).namespace != ScriptDom.SVG_NS) dom.attr(script, "src")
            else dom.attr(script, "href") ?: dom.attr(script, "href", ScriptDom.XLINK_NS)

        /** What [script] is (HTML, 4.12.1.1), or null for one that does not run, as a data block. */
        private fun kindOf(script: KiteXmlNode.Element): ScriptKind? {
            val type = dom.attr(script, "type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            return when {
                // A script with nomodule is for a browser that runs no modules.
                type.isEmpty() || type in SCRIPT_TYPES ->
                    ScriptKind.CLASSIC.takeUnless { engine.runsModules && isHtml(script, "script") && dom.attr(script, "nomodule") != null }
                !engine.runsModules -> null
                type == "module" -> ScriptKind.MODULE
                type == "importmap" -> ScriptKind.IMPORT_MAP
                else -> null
            }
        }

        /** The modules of the window, by their URL (#1458). */
        private val modules = ScriptModules(urlOf(path), ::moduleSource)

        /** The URL of the file of the book at [path]. */
        private fun urlOf(path: String): String =
            "$origin/" + WhatwgUrl.percentEncode(path, { WhatwgUrl.inPathSet(it) || it == '%'.code })

        /** What the `src` of each module script of a standalone SVG said, by its URL, as the app gets it. */
        private val moduleAddresses = HashMap<String, String>()

        /** The number of the module that [script] runs in [modules], or null when its address is none. */
        private fun moduleEntry(script: KiteXmlNode.Element): Int? {
            val src = sourceOf(script)?.trim() ?: return modules.entry("${urlOf(path)}#script-${dom.idOf(script)}", dom.textOf(script))
            val url = src.ifEmpty { null }?.let { WhatwgUrl.parse(it, urlOf(path)) }?.href()
            if (url == null) {
                recordFailure(KiteScriptException("$label: a module script has no address in its src: $src"))
                return null
            }
            moduleAddresses[url] = src
            return modules.entry(url)
        }

        /** The text of the module at [url], from the book, a data URL or a blob that a script made. */
        private fun moduleSource(url: String): String {
            val inBook = url.startsWith("$origin/")
            val at = if (inBook) EpubDocument.resolvePath("", url.substring(origin.length + 1)) else url
            val stage = document.stage
            val bytes = when {
                KiteDataUrl.isDataUrl(url) -> KiteDataUrl.decode(url)?.bytes
                // What a standalone SVG loads is the app's to say, whatever the address (#1377).
                stage != null -> stage.load(moduleAddresses[url] ?: if (inBook) url.substring(origin.length + 1) else url)
                    ?: throw KiteScriptException("the app gave no script for $at")
                !inBook && !isBlobUrl(url) -> throw KiteScriptException("$at is outside the book, so it does not run")
                else -> document.resource(at)
            } ?: throw KiteScriptException("$at is not in the book")
            return bytes.decodeToString().removePrefix("\uFEFF")
        }

        /** Runs [source] for a script that inserted it, and answers what it threw: a list of the value, or of null and why it did not parse. */
        private fun evaluateNested(name: String, source: String): List<Any?>? = try {
            engine.evaluate(source, name)
            result = engine.lastPromise
            null
        } catch (failure: KiteScriptException) {
            // A limit that stopped the script stops the one that inserted it too.
            val error = failure.error ?: throw failure
            if (error.name == "SyntaxError" && error.value == null) listOf(null, error.message) else listOf(error.value)
        }

        /**
         * The name and the source of [script]: its text, or the file of the book its src names. Null
         * when the src is outside the book or not in it, which goes on the failure list (#935).
         */
        private fun scriptSource(script: KiteXmlNode.Element): Pair<String, String>? {
            val src = sourceOf(script)?.trim()
            if (src.isNullOrEmpty()) return "$path#script" to dom.textOf(script).also { modules.ran("$path#script", urlOf(path)) }
            document.stage?.let { stage ->
                // What a standalone SVG loads is the app's to say, whatever the address (#1377).
                val code = if (KiteDataUrl.isDataUrl(src)) KiteDataUrl.decode(src)?.bytes else stage.load(src)
                if (code == null) recordFailure(KiteScriptException("$label: the app gave no script for $src"))
                WhatwgUrl.parse(src, urlOf(path))?.let { modules.ran(src, it.href()) }
                return code?.let { src to it.decodeToString().removePrefix("\uFEFF") }
            }
            val at = EpubDocument.resolvePath(dir, src)
            if (isRemoteUrl(at)) {
                recordFailure(KiteScriptException("$label: $src is outside the book, so it does not run"))
                return null
            }
            val bytes = document.resource(at)
            if (bytes == null) {
                recordFailure(KiteScriptException("$label: $src is not in the book"))
                return null
            }
            modules.ran(at, urlOf(at))
            return at to bytes.decodeToString().removePrefix("\uFEFF")
        }

        private fun bind() {
            engine.moduleLoader = modules
            fun node(args: List<Any?>, i: Int): KiteXmlNode? = (args.getOrNull(i) as? Double)?.let { dom.node(it.toInt()) }
            fun element(args: List<Any?>, i: Int): KiteXmlNode.Element? = node(args, i) as? KiteXmlNode.Element
            fun string(args: List<Any?>, i: Int): String = args.getOrNull(i)?.toString().orEmpty()
            fun bytes(args: List<Any?>, i: Int): ByteArray = args.getOrNull(i) as? ByteArray ?: ByteArray(0)
            // A namespace or a prefix, which the prelude passes as the empty string for none.
            fun nullable(args: List<Any?>, i: Int): String? = string(args, i).ifEmpty { null }
            fun flat(a: ScriptDom.Attribute): List<String> = listOf(a.namespace.orEmpty(), a.prefix.orEmpty(), a.localName, a.value)
            fun id(node: KiteXmlNode?): Int? = node?.let(dom::idOf)

            // What each call that writes is about to make the scripts hold: the text it is given and the nodes that it makes.
            fun texts(args: List<Any?>): Long = args.sumOf { if (it is String) ScriptMemory.of(it) else 0L } + ScriptMemory.HANDLE
            fun nodes(args: List<Any?>): Long = texts(args) + ScriptMemory.ELEMENT
            fun markup(args: List<Any?>): Long = texts(args) + args.sumOf { a -> if (a is String) a.count { it == '<' } * ScriptMemory.ELEMENT else 0L }
            val costs = HashMap<String, (List<Any?>) -> Long>()
            for (name in listOf("setAttr", "setAttrNS", "setText", "setState", "splitText", "post", "portPost", "portRoute", "observe", "newWalk", "newRange")) costs[name] = ::texts
            for (name in listOf("create", "createDocument", "createText", "createComment", "createDoctype", "createInstruction", "createCdata", "createFragment")) costs[name] = ::nodes
            for (name in listOf("setHtml", "insertHtml", "write", "parseDocument", "parseFragment")) costs[name] = ::markup
            // An observer keeps the text that was there.
            costs["replaceData"] = { args -> texts(args) + if (dom.changes.observed) node(args, 0)?.let(dom::bytesOf) ?: 0L else 0L }
            costs["clone"] = { args -> node(args, 0)?.let { if (args.getOrNull(1) == true) dom.bytesUnder(it) else dom.bytesOf(it) } ?: 0L }
            costs["blobUrl"] = { args -> ScriptMemory.HANDLE + bytes(args, 0).size }
            costs["imageSize"] = { args -> element(args, 0)?.let { el -> ScriptMemory.of(dom.attr(el, "src").orEmpty()) } ?: 0L }
            fun def(name: String, function: (List<Any?>) -> Any?) {
                val cost = costs[name]
                engine.defineFunction("__kite.$name", if (cost == null) function else { args -> if (take(cost(args))) function(args) else ScriptMemory.REFUSED })
            }
            // The canvas counts for itself. These names are the calls that can answer that the limit refused them.
            def("writes") { costs.keys.toList() + "cv" }
            def("root") { dom.idOf(dom.root) }
            def("version") { dom.treeVersion.toDouble() }
            def("stateVersion") { dom.version.toDouble() }
            def("contentType") { contentType }
            def("kind") { args -> node(args, 0)?.let(dom::kind) }
            def("tag") { args -> element(args, 0)?.tag.orEmpty() }
            def("name") { args -> element(args, 0)?.let(dom::nameOf)?.let { listOf(it.namespace, it.prefix, it.localName) } }
            def("parent") { args -> node(args, 0)?.let(dom::parentOf)?.let(dom::idOf) }
            def("children") { args -> element(args, 0)?.children?.map(dom::idOf) }
            def("elements") { args -> element(args, 0)?.children?.filterIsInstance<KiteXmlNode.Element>()?.map(dom::idOf).orEmpty() }
            def("position") { args -> node(args, 0)?.let { a -> node(args, 1)?.let { b -> dom.position(a, b) } } }
            def("equal") { args -> node(args, 0)?.let { a -> node(args, 1)?.let { b -> dom.equal(a, b) } } }
            def("newNames") { dom.takeWindowNames() }
            def("newDocumentNames") { dom.takeDocumentNames() }
            // The elements that a property of the document, or else of the window, names (HTML, 3.1.7 and 7.2.2.3; #1263).
            def("named") { args ->
                val name = string(args, 0)
                val ofDocument = args.getOrNull(1) == true
                elementsAt(dom.root) { el ->
                    (el.attrs["id"] == name || el.attrs["name"] == name) && name in if (ofDocument) dom.documentNamesOf(el) else dom.windowNamesOf(el)
                }.map(dom::idOf)
            }
            def("content") { args -> element(args, 0)?.let(dom::contentOf)?.let(dom::idOf) }
            // One child or one sibling, so a step through a long list does not take the list across (#1253).
            def("child") { args -> element(args, 0)?.let { dom.child(it, args.getOrNull(1) == true, args.getOrNull(2) == true) }?.let(dom::idOf) }
            def("sibling") { args -> node(args, 0)?.let { dom.sibling(it, args.getOrNull(1) == true, args.getOrNull(2) == true) }?.let(dom::idOf) }
            // An attribute by its local name in no namespace, which is what HTML reflects and reads.
            def("attr") { args -> element(args, 0)?.let { dom.attr(it, string(args, 1)) } }
            def("setAttr") { args -> element(args, 0)?.let { dom.setAttr(it, string(args, 1), string(args, 2)) }; null }
            def("removeAttr") { args -> element(args, 0)?.let { dom.removeAttr(it, string(args, 1)) }; null }
            // An attribute by its namespace and local name, and the first by its qualified name (#545).
            def("attrNS") { args -> element(args, 0)?.let { dom.attr(it, string(args, 2), nullable(args, 1)) } }
            def("setAttrNS") { args ->
                element(args, 0)?.let { dom.setAttr(it, string(args, 3), string(args, 4), nullable(args, 1), nullable(args, 2), args.getOrNull(5) == true) }
                null
            }
            def("removeAttrNS") { args -> element(args, 0)?.let { dom.removeAttr(it, string(args, 2), nullable(args, 1)) }; null }
            def("attrNamed") { args -> element(args, 0)?.let { dom.attrNamed(it, string(args, 1)) }?.let(::flat) }
            def("attrNames") { args -> element(args, 0)?.let(dom::attributes)?.map { it.qualifiedName }.orEmpty() }
            def("attrList") { args -> element(args, 0)?.let(dom::attributes)?.flatMap(::flat).orEmpty() }
            def("text") { args -> node(args, 0)?.let(dom::textOf).orEmpty() }
            def("setText") { args -> node(args, 0)?.let { dom.setText(it, string(args, 1)) }; null }
            def("create") { args -> dom.idOf(dom.createElement(string(args, 0), args.getOrNull(1) as? String, args.getOrNull(2) as? String)) }
            def("createDocument") { dom.idOf(dom.createDocument()) }
            // A document that DOMParser parsed, as HTML or else as XML (#543).
            def("parseDocument") { args -> dom.idOf(dom.parseDocument(string(args, 0), args.getOrNull(1) == true).first) }
            def("xml") { args -> node(args, 0)?.let { if (args.getOrNull(1) == true && it is KiteXmlNode.Element) dom.xmlChildren(it) else dom.xml(it) }.orEmpty() }
            def("target") { args -> node(args, 0)?.let(dom::target) }
            def("doctype") { args -> node(args, 0)?.let(dom::doctype)?.let { listOf(it.name, it.publicId, it.systemId) } }
            def("createText") { args -> dom.idOf(KiteXmlNode.Text(string(args, 0))) }
            def("createComment") { args -> dom.idOf(KiteXmlNode.Comment(string(args, 0))) }
            // The node kinds that only a parse made before, and a document's mode (#546).
            def("createDoctype") { args -> dom.idOf(dom.createDoctype(string(args, 0), string(args, 1), string(args, 2))) }
            def("createInstruction") { args -> dom.idOf(dom.createInstruction(string(args, 0), string(args, 1))) }
            def("createCdata") { args -> dom.idOf(dom.createCdata(string(args, 0))) }
            def("quirks") { args -> element(args, 0)?.let(dom::quirks) == true }
            // A form control's checkedness, selectedness, value and indeterminate flag (#552).
            def("state") { args -> element(args, 0)?.let { dom.state(it, string(args, 1)) } }
            def("setState") { args -> element(args, 0)?.let { dom.setState(it, string(args, 1), args.getOrNull(2) as? String) }; null }
            // A control's value, sanitized by the input type or as a textarea's API value (#605).
            // A CSS transform list as DOMMatrix reads it: its 16 entries and 1 for a 2D one, "relative", or null (#609).
            // A canvas's 2D context, its paths, gradients and patterns (#501).
            def("cv") { args -> canvases.call(args) }
            // The natural size of the picture an image element names, or null when it does not decode (#611).
            def("imageSize") { args -> element(args, 0)?.let(::canvasImage)?.let { listOf(it.width, it.height) } }
            // The img elements with a src at and under a node, which start to load when markup makes them (#611).
            def("images") { args -> node(args, 0)?.let { n -> imagesIn(n).map(dom::idOf) } ?: emptyList<Int>() }
            // The prelude walked the tree itself with four calls here for each node, and each innerHTML
            // looks for the scripts it made, so 30,000 elements outran the budget of a debug native build.
            def("scripts") { args ->
                val templates = args.getOrNull(1) == true
                node(args, 0)?.let { n -> elementsAt(n, inside = false, templates = templates) { dom.kind(it) == 1 && isScript(it) }.map(dom::idOf) } ?: emptyList<Int>()
            }
            def("matrixParse") { args ->
                when (val r = CssMatrixParser.parse(string(args, 0))) {
                    is CssMatrixParser.Result.Matrix -> r.m.toList() + (if (r.is2D) 1.0 else 0.0)
                    CssMatrixParser.Result.Relative -> "relative"
                    CssMatrixParser.Result.Invalid -> null
                }
            }
            // The constraint validation of a control (#1255).
            def("willValidate") { args -> element(args, 0)?.let { FormStates.willValidate(it, dom.selectorTree) } ?: false }
            // The options of a select, those chosen, whether an option is, and the choice of one alone or of none (#1270).
            def("options") { args -> element(args, 0)?.let { dom.selectOptions(it).ids }.orEmpty() }
            def("chosen") { args -> element(args, 0)?.let { dom.selectOptions(it).chosen.map(dom::idOf) }.orEmpty() }
            def("selected") { args -> element(args, 0)?.let(dom::isSelected) ?: false }
            def("choose") { args -> element(args, 0)?.let { dom.choose(it, element(args, 1)) }; null }
            def("problems") { args -> element(args, 0)?.let { FormStates.problems(it, dom.selectorTree) }.orEmpty() }
            def("sanitize") { args -> element(args, 0)?.let { el -> FormValues.sanitize(string(args, 1), string(args, 2)) { dom.attr(el, it) } } ?: string(args, 2) }
            def("createFragment") { dom.idOf(dom.createFragment()) }
            // The script's sweep of the wrappers it holds, and the trees it let go (#885).
            fun ints(args: List<Any?>, i: Int): List<Int> = (args.getOrNull(i) as? List<*>).orEmpty().mapNotNull { (it as? Double)?.toInt() }
            def("sweep") { args -> dom.sweepTrees(ints(args, 0)) }
            def("trees") { args -> dom.trees(ints(args, 0)) }
            def("purge") { args -> ints(args, 0).forEach(dom::purge); null }
            def("insert") { args ->
                val parent = element(args, 0) ?: return@def "HierarchyRequestError"
                val child = node(args, 1) ?: return@def "NotFoundError"
                dom.insert(parent, child, node(args, 2))
            }
            def("replace") { args ->
                val parent = element(args, 0) ?: return@def "HierarchyRequestError"
                val child = node(args, 1) ?: return@def "NotFoundError"
                val old = node(args, 2) ?: return@def "NotFoundError"
                dom.replace(parent, child, old)
            }
            def("insertError") { args ->
                val parent = element(args, 0) ?: return@def "HierarchyRequestError"
                dom.insertError(parent, node(args, 1) ?: return@def "NotFoundError", node(args, 2))
            }
            def("remove") { args ->
                val child = node(args, 1) ?: return@def "NotFoundError"
                dom.remove(element(args, 0), child)
            }
            def("clone") { args -> node(args, 0)?.let { dom.idOf(dom.clone(it, args.getOrNull(1) == true)) } }
            def("byId") { args -> id(dom.byId(string(args, 0))) }
            def("query") { args ->
                val scope = element(args, 0) ?: return@def emptyList<Int>()
                dom.query(scope, string(args, 1), args.getOrNull(2) == true)?.map(dom::idOf)
            }
            def("matches") { args -> element(args, 0)?.let { dom.matches(it, string(args, 1)) } }
            def("closest") { args -> element(args, 0)?.let { dom.closest(it, string(args, 1))?.map(dom::idOf) } }
            def("html") { args -> node(args, 0)?.let { dom.html(it, args.getOrNull(1) == true) }.orEmpty() }
            def("setHtml") { args -> element(args, 0)?.let { dom.setHtml(it, string(args, 1), args.getOrNull(2) == true) } }
            def("insertHtml") { args -> element(args, 0)?.let { dom.insertHtml(it, string(args, 1), string(args, 2), args.getOrNull(3) == true) } }
            def("write") { args ->
                val script = node(args, 0) ?: return@def null
                val scriptId = dom.idOf(script)
                writeCursors[scriptId] = dom.writeAfter(writeCursors[scriptId] ?: script, string(args, 1)) ?: return@def null
                null
            }
            // Text, mutation observers, traversal and ranges (#1262).
            fun int(args: List<Any?>, i: Int): Int = (args.getOrNull(i) as? Double)?.toInt() ?: 0
            fun flag(args: List<Any?>, i: Int): Boolean = args.getOrNull(i) == true
            val changes = dom.changes
            def("replaceAll") { args -> element(args, 0)?.let { dom.replaceAllWith(it, node(args, 1)) }; null }
            def("replaceData") { args -> node(args, 0)?.let { dom.replaceData(it, int(args, 1), int(args, 2), string(args, 3)) }; null }
            def("splitText") { args -> (node(args, 0) as? KiteXmlNode.Text)?.let { dom.idOf(dom.splitText(it, int(args, 1))) } }
            def("normalize") { args -> node(args, 0)?.let(dom::normalize); null }
            def("wholeText") { args -> (node(args, 0) as? KiteXmlNode.Text)?.let(dom::wholeText).orEmpty() }
            def("parseFragment") { args ->
                val (fragment, error) = dom.parseFragment(element(args, 0), string(args, 1), flag(args, 2))
                listOf(id(fragment), error)
            }
            def("observe") { args ->
                val filter = (args.getOrNull(8) as? List<*>)?.map { it.toString() }?.toSet()
                val options = TreeChanges.Options(
                    childList = flag(args, 2), attributes = flag(args, 3), characterData = flag(args, 4), subtree = flag(args, 5),
                    attributeOldValue = flag(args, 6), characterDataOldValue = flag(args, 7), attributeFilter = filter,
                )
                node(args, 1)?.let { changes.observe(int(args, 0), it, options) }
                null
            }
            def("disconnect") { args -> changes.disconnect(int(args, 0)); null }
            def("waitingObservers") { changes.waiting() }
            // The number and the size of the batch of records, whose records a script reads one at a time.
            def("takeRecords") { args -> changes.take(int(args, 0), notifying = flag(args, 1)).let { (batch, size) -> listOf(batch, size) } }
            def("record") { args ->
                changes.record(int(args, 0), int(args, 1))?.let { r ->
                    listOf(
                        r.type, dom.idOf(r.target), r.added.map(dom::idOf), r.removed.map(dom::idOf), id(r.previous), id(r.next),
                        r.name, r.namespace, r.oldValue,
                    )
                }
            }
            def("index") { args -> node(args, 0)?.let(dom::indexOf) ?: 0 }
            def("length") { args -> node(args, 0)?.let(changes::lengthOf) ?: 0 }
            def("following") { args -> node(args, 0)?.let { n -> node(args, 1)?.let { changes.following(n, it, flag(args, 2)) } }?.let(dom::idOf) }
            def("preceding") { args -> node(args, 0)?.let { n -> node(args, 1)?.let { changes.preceding(n, it) } }?.let(dom::idOf) }
            def("newWalk") { args -> node(args, 0)?.let(changes::newWalk) }
            def("walk") { args -> changes.walks[int(args, 0)]?.let { listOf(dom.idOf(it.node), it.before) } }
            def("setWalk") { args ->
                val walk = changes.walks[int(args, 0)] ?: return@def null
                changes.move(walk, node(args, 1) ?: return@def null)
                walk.before = flag(args, 2)
                null
            }
            def("untrack") { args -> for (n in ints(args, 0)) changes.untrack(n); null }
            def("newRange") { args -> node(args, 0)?.let { changes.newRange(it, int(args, 1)) } }
            def("range") { args -> changes.ranges[int(args, 0)]?.let { listOf(dom.idOf(it.start.node), it.start.offset, dom.idOf(it.end.node), it.end.offset) } }
            def("setRange") { args ->
                changes.ranges[int(args, 0)]?.let { r -> node(args, 2)?.let { changes.set(r, end = flag(args, 1), it, int(args, 3)) } }
                null
            }
            def("comparePoints") { args -> node(args, 0)?.let { a -> node(args, 2)?.let { b -> changes.compare(a, int(args, 1), b, int(args, 3)) } } }
            def("contained") { args -> changes.ranges[int(args, 0)]?.let(changes::contained)?.map(dom::idOf).orEmpty() }
            def("rangeText") { args -> changes.ranges[int(args, 0)]?.let(changes::textOf).orEmpty() }
            def("rangeRects") { args -> changes.ranges[int(args, 0)]?.let(::rectsOf).orEmpty().map { r -> listOf(r.left / PT_PER_PX, r.bottom / PT_PER_PX, r.width / PT_PER_PX, r.height / PT_PER_PX) } }
            def("connected") { args -> node(args, 0)?.let(dom::isConnected) ?: false }
            // What a script element that a script inserted runs, and whether it is one that runs (#935).
            def("scriptKind") { args -> element(args, 0)?.let(::kindOf)?.domName }
            def("runsModules") { engine.runsModules }
            def("moduleEntry") { args -> element(args, 0)?.let(::moduleEntry) }
            def("moduleName") { args -> ScriptModules.RUN + int(args, 0) }
            def("moduleRefused") { args -> modules.refused(string(args, 0)) }
            def("importMap") { args -> modules.addImportMap(args.getOrNull(0)) }
            def("evaluate") { args -> evaluateNested(string(args, 0), string(args, 1)) }
            def("scriptSource") { args -> element(args, 0)?.let(::scriptSource)?.let { (name, source) -> listOf(name, source) } }
            def("rect") { args ->
                val live = element(args, 0) ?: return@def null
                val image = svg.rootOf(live)
                if (image != null && (image !== live || document.stage != null)) {
                    val box = if (image === live) document.scriptViewportOf(chapter).let { (w, h) -> KiteRectangle(0.0, 0.0, w / PT_PER_PX, h / PT_PER_PX) }
                    else svg.clientBox(live, image)
                    return@def box?.let { listOf(it.left, it.bottom, it.right - it.left, it.top - it.bottom) }
                }
                if (document.stage != null) return@def null
                // A browser lays the page out again when a script measures after a change (#499).
                layoutForMeasure()
                val laid = dom.toLayout[live] ?: return@def null
                val r = boundsOf(laid) ?: return@def null
                listOf(r.left / PT_PER_PX, r.bottom / PT_PER_PX, r.width / PT_PER_PX, r.height / PT_PER_PX)
            }
            // The geometry of SVG elements, by the name of what is asked (#1377).
            def("svg") { args -> svg.call(args) }
            // The animations of an SVG (#1378).
            def("motion") { args -> motion.call(args) }
            def("fromPoint") { args -> elementsFromPoint(args.getOrNull(0) as? Double ?: 0.0, args.getOrNull(1) as? Double ?: 0.0).map(dom::idOf) }
            def("offsets") { args ->
                element(args, 0)?.let(::offsetsOf)?.let { (parent, x, y) -> listOf(id(parent), x / PT_PER_PX, y / PT_PER_PX) }
            }
            // Where the padding box starts in the border box, which is the widths of its borders (CSSOM View, 6; #1264).
            def("clientOrigin") { args ->
                val el = element(args, 0)?.takeIf(dom::isConnected) ?: return@def listOf(0.0, 0.0)
                val style = styleOf(el)
                if (style.display == Display.NONE || (style.display == Display.INLINE && !isReplaced(el))) listOf(0.0, 0.0)
                else bordersOf(style).let { listOf(it[3] / PT_PER_PX, it[0] / PT_PER_PX) }
            }
            // What the borders take of the border box, across and down, or null for an element without a box. A table counts them in,
            // and so does an inline element, since some of those here are blocks in a browser (`form`, `inline-flex`).
            def("clientInset") { args ->
                val el = element(args, 0)?.takeIf(dom::isConnected) ?: return@def null
                val style = styleOf(el)
                when {
                    style.display == Display.NONE -> null
                    style.display == Display.TABLE || (style.display == Display.INLINE && !isReplaced(el)) || el.tag == "html" -> listOf(0.0, 0.0)
                    else -> bordersOf(style).let { listOf((it[1] + it[3]) / PT_PER_PX, (it[0] + it[2]) / PT_PER_PX) }
                }
            }
            // The declarations of a `style` attribute, given as its text (#1257).
            var block = "" to StyleBlock.parse("")
            fun blockOf(args: List<Any?>): StyleBlock {
                val text = string(args, 0)
                if (block.first != text) block = text to StyleBlock.parse(text)
                return block.second
            }
            def("styleNames") { args -> blockOf(args).declarations.map { it.property } }
            def("styleGet") { args -> blockOf(args).get(string(args, 1))?.let { (value, important) -> listOf(value, important) } }
            def("styleSet") { args -> blockOf(args).with(string(args, 1), string(args, 2), args.getOrNull(3) == true)?.toString() }
            def("styleRemove") { args -> blockOf(args).without(string(args, 1)).toString() }
            def("styleText") { args -> blockOf(args).toString() }
            def("innerText") { args -> element(args, 0)?.let(::innerTextOf).orEmpty() }
            def("computed") { args -> element(args, 0)?.let { computed(it, string(args, 1)) } }
            def("viewport") {
                val (w, h) = if (frame == null) document.scriptViewportOf(chapter) else document.frameViewportOf(chapter, frame)
                listOf(w / PT_PER_PX, h / PT_PER_PX)
            }
            // A media query list on the window of the chapter, with the evaluator of the style sheets' `@media` (#1261).
            def("media") { args ->
                val (w, h) = if (frame == null) document.scriptViewportOf(chapter) else document.frameViewportOf(chapter, frame)
                MediaQueries.matches(string(args, 0), w, h)
            }
            def("mediaText") { args -> MediaQueries.serialize(string(args, 0)) }
            def("now") { now().toDouble() }
            def("console") { args -> onConsole(string(args, 0), string(args, 1)); null }
            // What the script that the host just ran threw, and its name, message, file, line and column (#1281).
            def("rejected") { rejections = true; null }
            def("unseenRejections") { unseen.also { unseen = emptyList() } }
            def("result") { result }
            def("thrown") { thrown?.value }
            def("thrownAt") { thrown?.let { listOf(it.name, it.message, it.fileName, it.lineNumber, it.columnNumber, it.value == null) } }
            def("error") { args -> recordFailure(KiteScriptException("$label: ${string(args, 0)}")); null }
            def("storage") { args -> storage(string(args, 0), string(args, 1), args.getOrNull(2)?.toString(), args.getOrNull(3)?.toString()) }
            // The script's side passes the time of its own `Date.now()`.
            fun time(args: List<Any?>, at: Int): Long = (args.getOrNull(at) as? Number)?.toLong() ?: 0
            def("cookie") { args -> cookies.read(time(args, 0)) }
            def("setCookie") { args -> cookies.set(string(args, 0), time(args, 1)); null }
            def("navigate") { args ->
                // An address under the book's own origin is a path in the book, from its root.
                val href = string(args, 0).let { if (it.startsWith("$origin/")) it.substring(origin.length) else it }
                // A data URL never opens as a page of its own (EPUB Reading Systems 3.3, 3.4), as a
                // browser will not navigate its top frame to one (#514).
                if (KiteDataUrl.isDataUrl(href)) {
                    recordFailure(KiteScriptException("$label: a script may not open a data: URL as a page"))
                    return@def null
                }
                val target = resolveLinkHref(href, path) { EpubDocument.resolvePath(dir, it) }
                // A URL of this document with a fragment moves within it, at once (HTML, 7.4.2.2, step 15): the
                // prelude fires popstate and hashchange on the URL that this answers (#550).
                val hash = href.indexOf('#')
                val old = if (hash >= 0 && target.substringBefore('#') == path) moveToFragment(href.substring(hash + 1)) else null
                // A frame's scripts move within their own document only: the book's place is the reader's (#528).
                // A standalone SVG has no paths, so its reader gets the address as the script wrote it (#1377).
                if (frame == null) navigate(if (document.stage == null) target else string(args, 0).let { if (it.startsWith("$origin/$path#")) it.substring("$origin/$path".length) else it })
                else if (old == null) recordFailure(KiteScriptException("$label: a frame's script may not open another page"))
                old
            }
            def("location") { location() }
            // The URL that setting location.hash to the argument gives, or null when its fragment stays (HTML, 7.10.5.1).
            def("hashUrl") { args ->
                val url = WhatwgUrl.parse(location()) ?: return@def null
                val old = url.fragment
                url.setLocationHash(string(args, 0))
                if (url.fragment == old) null else url.href()
            }
            // Scrolls to the fragment once the document is parsed, which makes its element the target (#550).
            def("indicate") { dom.retarget(fragment, restyle = usesTarget()); null }
            def("origin") { origin }
            // The URL Standard (#520): a parse against an optional base, a setter of the URL class
            // on a serialized URL, and the application/x-www-form-urlencoded parser and serializer
            // over flat name-value lists.
            def("url") { args -> WhatwgUrl.parse(string(args, 0), args.getOrNull(1)?.toString())?.let(::urlParts) }
            def("urlSet") { args -> WhatwgUrl.parse(string(args, 0))?.takeIf { it.set(string(args, 1), string(args, 2)) }?.let(::urlParts) }
            def("formParse") { args -> WhatwgUrl.parseForm(string(args, 0)).flatMap { listOf(it.first, it.second) } }
            def("formSerialize") { args ->
                val flat = (args.getOrNull(0) as? List<*>).orEmpty().map { it?.toString().orEmpty() }
                WhatwgUrl.serializeForm(flat.chunked(2).filter { it.size == 2 }.map { it[0] to it[1] })
            }
            // The Encoding Standard (#532): the encoding a label names, a decoder that goes on from
            // the state the call before it left, the UTF-8 encoder, and forgiving base64. Bytes
            // cross as byte arrays, which a script sees as Uint8Arrays.
            def("encoding") { args -> WhatwgEncoding.forLabel(string(args, 0)) }
            def("decode") { args ->
                val state = (args.getOrNull(3) as? List<*>)?.map { (it as? Double)?.toInt() ?: 0 }
                val decoder = WhatwgDecoder(string(args, 0), args.getOrNull(1) == true, args.getOrNull(2) == true, state)
                listOf(decoder.decode(bytes(args, 4), flush = args.getOrNull(5) == true)) + decoder.state
            }
            def("encode") { args -> WhatwgEncoding.utf8Encode(string(args, 0)) }
            def("encodeInto") { args ->
                val capacity = ((args.getOrNull(1) as? Double) ?: 0.0).coerceIn(0.0, Int.MAX_VALUE.toDouble()).toInt()
                val (read, bytes) = WhatwgEncoding.utf8EncodeInto(string(args, 0), capacity)
                listOf(read, bytes)
            }
            def("atob") { args -> WhatwgEncoding.atob(string(args, 0)) }
            def("btoa") { args -> WhatwgEncoding.btoa(string(args, 0)) }
            def("base64") { args -> Base64.encode(bytes(args, 0)) }
            // The File API (#533): the text a FileReader reads, in the encoding its label names,
            // else the charset of the blob's type, else UTF-8, a byte order mark first; and the
            // book's blob URL store.
            def("blobText") { args ->
                val encoding = args.getOrNull(1)?.toString()?.let(WhatwgEncoding::forLabel)
                    ?: WhatwgMimeType.parse(string(args, 2))?.parameters?.get("charset")?.let(WhatwgEncoding::forLabel)
                    ?: "UTF-8"
                WhatwgEncoding.decode(bytes(args, 0), encoding)
            }
            def("blobUrl") { args -> document.blobUrls.create(origin, blobKey, bytes(args, 0), string(args, 1)) }
            def("revokeBlobUrl") { args -> document.blobUrls.revoke(string(args, 0)); null }
            // Other windows (#613): this one, the one around it and the chapter's, by id; the frames
            // of a document; and messages and port routes between windows, which settle() hands on.
            def("windows") {
                val around = if (frame == null) null else windows.idOf(windows.parents[frame])
                listOf(windowId, around, windows.idOf(null))
            }
            def("windowParent") { args ->
                val id = (args.getOrNull(0) as? Double)?.toInt() ?: return@def null
                val path = windowsById[id]?.takeIf { it.first === windows }?.second ?: return@def id
                windows.idOf(windows.parents[path])
            }
            def("windowLength") { args ->
                val id = (args.getOrNull(0) as? Double)?.toInt() ?: return@def 0
                if (id == windowId) return@def frameElements().size
                liveWindow(id)?.let { return@def it.frameCount() }
                val path = windowsById[id]?.takeIf { it.first === windows }?.second
                windows.parents.values.count { it == path }
            }
            def("frameWindow") { args ->
                val el = element(args, 0) ?: return@def null
                val path = document.frameTargetOf(dir, el) ?: return@def null
                if (path !in windows.parents && path != this.path) windows.parents[path] = frame
                windows.idOf(path)
            }
            def("frames") { args -> element(args, 0)?.let { frameElements().map(dom::idOf) } ?: emptyList<Int>() }
            def("post") { args ->
                val to = (args.getOrNull(0) as? Double)?.toInt() ?: return@def null
                deliveries.addLast(Delivery(to, 0, windowId, string(args, 1)))
                null
            }
            def("given") { given }
            def("fits") { args -> element(args, 0)?.let { controls.fits(it) } }
            def("shownText") { args -> element(args, 0)?.let { FormStates.textOf(it, dom.selectorTree) } }
            def("editable") { args -> element(args, 0)?.let { FormStates.isEditable(it, dom.selectorTree) } ?: false }
            def("maxLength") { args -> element(args, 0)?.let(controls::maxLength) }
            def("delivery") { delivery?.let { listOf(it.end, it.source, it.text) } }
            def("portRoute") { args ->
                val end = nextEnd
                nextEnd += 2
                routeEnds[end] = windowId
                routeEnds[end + 1] = destination((args.getOrNull(0) as? Double)?.toInt() ?: 0)
                end + 1
            }
            def("portMove") { args ->
                val end = (args.getOrNull(0) as? Double)?.toInt() ?: return@def null
                if (end in routeEnds) routeEnds[end] = destination((args.getOrNull(1) as? Double)?.toInt() ?: 0)
                null
            }
            def("portPost") { args ->
                val end = (args.getOrNull(0) as? Double)?.toInt() ?: return@def null
                if (end in routeEnds) deliveries.addLast(Delivery(0, end xor 1, windowId, string(args, 1)))
                null
            }
            def("portClose") { args ->
                val end = (args.getOrNull(0) as? Double)?.toInt() ?: return@def null
                routeEnds.remove(end)
                routeEnds.remove(end xor 1)
                null
            }
            def("timers") { args ->
                timers = (args.getOrNull(0) as? Double)?.toInt() ?: 0
                timersChanged()
                null
            }
        }

        /**
         * What the `URL` class of the prelude reads of [url]: its href, its origin, the parts its
         * getters answer and the raw query. The book's own scheme has a tuple origin, so a URL in
         * the book has the origin that `location.origin` gives.
         */
        private fun urlParts(url: WhatwgUrl): List<String?> = listOf(
            url.href(), originOf(url), url.protocol, url.username, url.password, url.hostWithPort,
            url.hostname, url.portString, url.pathname, url.search, url.hash, url.query,
        )

        /**
         * The origin of [url]. A blob URL that the parser resolves to an entry of the book's store
         * has the origin of the book that made it, as the URL Standard takes the entry's (#533).
         */
        private fun originOf(url: WhatwgUrl): String =
            if (url.scheme == "blob" && document.blobUrls.isLive(url.href())) origin else url.origin(tupleScheme = "epub")

        /** The box that the layout gave [el], or null. */
        private fun boxOf(el: KiteXmlNode.Element): LayoutBox? {
            val laid = dom.toLayout[el] ?: return null
            return if (frame == null) document.scriptBoxOf(chapter, laid) else document.frameBoxOf(chapter, frame, laid)
        }

        /**
         * The style of [el] with the lengths that the page used for it, and in the axes of the page the
         * `width` and the `height` of the box that `box-sizing` names, in points, null where they do not
         * apply to it, and the four margins (CSSOM, 9; #1249).
         */
        private inner class Used(el: KiteXmlNode.Element, computed: ComputedStyle) {
            val style: ComputedStyle
            val width: Double?
            val height: Double?
            val margins: List<Double>

            init {
                layoutForMeasure()
                val box = boxOf(el)
                val parent = el.parent?.let(::boxOf)
                // A percentage is of the content of the box around, which an inline element around has none of.
                val around = generateSequence(el.parent) { it.parent }.firstNotNullOfOrNull(::boxOf)
                val style = if (around == null) computed else computed.within(around.borderBoxWidth - insets(around.style))
                this.style = style
                val drawn = if (box == null && isReplaced(el)) dom.toLayout[el]?.let(::boundsOf) else null
                // The layout of a vertical chapter is the page turned, so its widths run down the page.
                val across = if (style.flow == WritingMode.HORIZONTAL) box?.borderBoxWidth else box?.borderBoxHeight
                val down = if (style.flow == WritingMode.HORIZONTAL) box?.borderBoxHeight else box?.borderBoxWidth
                val (top, right, bottom, left) = paddingsOf(style).zip(bordersOf(style)) { p, b -> p + b }
                fun size(v: Double?, inset: Double) = v?.let { if (style.borderBox != null) it else maxOf(0.0, it - inset) }
                width = size(across ?: drawn?.width, left + right)
                height = size(down ?: drawn?.height, top + bottom)
                // The layout centres a box whose two margins are auto.
                val centred = if (style.marginLeftAuto && style.marginRightAuto && box != null && parent != null) {
                    maxOf(0.0, box.x - parent.x - parent.style.borderLeft.effective - parent.style.paddingLeftPt)
                } else {
                    null
                }
                margins = pageSides(style, style.marginTopPt, centred ?: style.marginRightPt, style.marginBottomPt, centred ?: style.marginLeftPt)
            }

            private fun insets(s: ComputedStyle) = s.borderLeft.effective + s.paddingLeftPt + s.paddingRightPt + s.borderRight.effective
        }

        /**
         * The width of [el] on the page, or its height unless [across], that its [style] sets on its own, or null
         * where the layout has a say in it: an `auto` or a percentage, a table and its parts, which grow with
         * their content, and an item that a flex container stretches or shrinks. The layout makes a box taller
         * for content that does not fit in it, which the `height` of the style does not follow (CSS 2.1, 10.6.3).
         */
        private fun setSize(el: KiteXmlNode.Element, style: ComputedStyle, across: Boolean): Double? {
            // The percentages have their names in the axes of the layout, which a vertical chapter turns.
            val inline = across == (style.flow == WritingMode.HORIZONTAL)
            val asks = style.percents?.keys.orEmpty().any { it.endsWith(if (inline) "width" else "height") || (style.borderBox != null && it.startsWith("padding")) }
            if (asks) return null
            when (style.display) {
                Display.BLOCK, Display.LIST_ITEM, Display.INLINE_BLOCK, Display.FLEX, Display.GRID -> {}
                Display.INLINE -> if (!isReplaced(el)) return null
                else -> return null
            }
            val size = (if (across) style.pageDeclaredWidthPt else style.pageDeclaredHeightPt) ?: return null
            if (!dom.isConnected(el)) return null
            val inFlow = style.position != CssPosition.ABSOLUTE && style.position != CssPosition.FIXED
            if (inFlow && el.parent?.takeIf { it !== dom.root }?.let(::styleOf)?.display == Display.FLEX) return null
            val box = style.borderBox
            val least = if (box == null) (if (across) style.pageMinWidthPt else style.pageMinHeightPt) else if (inline) box.minWidth else box.minHeight
            val most = if (box == null) (if (across) style.pageMaxWidthPt else style.pageMaxHeightPt) else if (inline) box.maxWidth else box.maxHeight
            val sides = if (box == null) 0.0 else paddingsOf(style).zip(bordersOf(style)) { p, b -> p + b }.let { if (across) it[1] + it[3] else it[0] + it[2] }
            return maxOf(minOf(size, most ?: size), least ?: 0.0, sides)
        }

        /** The four sides of [s], given in the axes of its layout, as the page's top, right, bottom and left. */
        private fun pageSides(s: ComputedStyle, top: Double, right: Double, bottom: Double, left: Double): List<Double> = when (s.flow) {
            WritingMode.HORIZONTAL -> listOf(top, right, bottom, left)
            WritingMode.VERTICAL_RL -> listOf(left, top, right, bottom)
            WritingMode.VERTICAL_LR -> listOf(left, bottom, right, top)
        }

        private fun paddingsOf(s: ComputedStyle) = pageSides(s, s.paddingTopPt, s.paddingRightPt, s.paddingBottomPt, s.paddingLeftPt)

        private fun bordersOf(s: ComputedStyle) =
            pageSides(s, s.borderTop.effective, s.borderRight.effective, s.borderBottom.effective, s.borderLeft.effective)

        private fun isReplaced(el: KiteXmlNode.Element): Boolean = dom.nameOf(el).let {
            (it.namespace == ScriptDom.XHTML_NS && it.localName in REPLACED) || (it.namespace == ScriptDom.SVG_NS && it.localName == "svg")
        }

        /** What `getComputedStyle` answers for [property] of [el]: the cascade's value, in CSS pixels. */
        private fun computed(el: KiteXmlNode.Element, property: String): String {
            motion.valueOf(el, property)?.let { return it }
            val style = styleOf(el)
            fun px(pt: Double) = "${(pt / PT_PER_PX * 100).roundToLong() / 100.0}px".replace(".0px", "px")
            fun rgb(c: io.github.yuroyami.kitepdf.core.render.RgbColor, alpha: Double = 1.0): String {
                fun v(x: Double) = (x.coerceIn(0.0, 1.0) * 255).roundToLong()
                return if (alpha >= 1.0) "rgb(${v(c.r)}, ${v(c.g)}, ${v(c.b)})" else "rgba(${v(c.r)}, ${v(c.g)}, ${v(c.b)}, $alpha)"
            }
            /** The four sides of a shorthand, as few of them as say them all (CSSOM, 6.7.2). */
            fun sides(lengths: List<Double>): String {
                val (t, r, b, l) = lengths.map(::px)
                return when {
                    r != l -> "$t $r $b $l"
                    t != b -> "$t $r $b"
                    t != r -> "$t $r"
                    else -> t
                }
            }
            // An element with no box has the lengths of its style, and `auto` for a size without one.
            val used by lazy { if (style.display == Display.NONE || !dom.isConnected(el)) null else Used(el, style) }
            // A percentage and two auto margins are of the box around, which the layout knows. The other sides are as the style has them.
            fun relative(what: String) = style.percents?.keys?.any { it.startsWith(what) } == true
            val margins by lazy {
                val laid = if (relative("margin") || (style.marginLeftAuto && style.marginRightAuto)) used?.margins else null
                laid ?: pageSides(style, style.marginTopPt, style.marginRightPt, style.marginBottomPt, style.marginLeftPt)
            }
            val paddings by lazy { paddingsOf((if (relative("padding")) used?.style else null) ?: style) }
            val borders by lazy { bordersOf(style) }
            return when (property) {
                "display" -> style.display.name.lowercase().replace('_', '-')
                "visibility" -> if (style.visible) "visible" else "hidden"
                "color" -> rgb(style.color, style.colorAlpha)
                "background-color" -> style.backgroundColor?.let { rgb(it.color, it.alpha) } ?: "rgba(0, 0, 0, 0)"
                "font-size" -> px(style.fontSizePt)
                "font-weight" -> if (style.bold) "700" else "400"
                "font-style" -> if (style.italic) "italic" else "normal"
                "opacity" -> style.opacity.toString().removeSuffix(".0")
                "text-align" -> style.textAlign.name.lowercase()
                "position" -> style.position.name.lowercase()
                "float" -> style.cssFloat.name.lowercase()
                "width" -> (setSize(el, style, across = true) ?: used?.width ?: style.pageDeclaredWidthPt)?.let(::px) ?: "auto"
                "height" -> (setSize(el, style, across = false) ?: used?.height ?: style.pageDeclaredHeightPt)?.let(::px) ?: "auto"
                "margin-top" -> px(margins[0])
                "margin-right" -> px(margins[1])
                "margin-bottom" -> px(margins[2])
                "margin-left" -> px(margins[3])
                "margin" -> sides(margins)
                "padding-top" -> px(paddings[0])
                "padding-right" -> px(paddings[1])
                "padding-bottom" -> px(paddings[2])
                "padding-left" -> px(paddings[3])
                "padding" -> sides(paddings)
                "border-top-width" -> px(borders[0])
                "border-right-width" -> px(borders[1])
                "border-bottom-width" -> px(borders[2])
                "border-left-width" -> px(borders[3])
                "border-width" -> sides(borders)
                "line-height" -> style.lineHeightPt?.let(::px) ?: "normal"
                "z-index" -> style.zIndex?.toString() ?: "auto"
                "left" -> style.pageLeftPt?.takeIf { style.position != CssPosition.STATIC }?.let(::px) ?: "auto"
                "top" -> style.pageTopPt?.takeIf { style.position != CssPosition.STATIC }?.let(::px) ?: "auto"
                "transform" -> style.transform?.drop(style.placed.count { it != null })?.takeIf { it.isNotEmpty() }?.let { transformValue(el, it) } ?: "none"
                else -> style.customProperties[property]
                    ?: svg.rootOf(el)?.let { svg.geometryOf(it).styleOf(el, property) }?.let { svgComputed(property, it) } ?: ""
            }
        }

        /** The [value] of an SVG property as a computed style has it: a colour as `rgb()`, a plain number for a length as `px`, anything else as written. */
        private fun svgComputed(property: String, value: String): String {
            if (property == "stroke-width" || property == "stroke-dashoffset") return if (value.toDoubleOrNull() != null) value + "px" else value
            val c = io.github.yuroyami.kitepdf.core.css.CssValues.color(value) ?: return value
            fun v(x: Double) = (x.coerceIn(0.0, 1.0) * 255).roundToLong()
            return "rgb(${v(c.r)}, ${v(c.g)}, ${v(c.b)})"
        }

        /**
         * The resolved value of `transform` (CSSOM, 9): the matrix of [functions] in CSS pixels, as
         * Chromium writes it, with six significant digits (#609). A percentage takes the size of
         * the element's box on the page.
         */
        private fun transformValue(el: KiteXmlNode.Element, functions: List<CssTransform>): String {
            val box = dom.toLayout[el]?.let(::boundsOf)
            val w = box?.width ?: 0.0
            val h = box?.height ?: 0.0
            val m = matrixInSpace(functions, w, h).copyOf()
            for (i in 12..14) m[i] /= PT_PER_PX
            for (i in 3..11 step 4) m[i] *= PT_PER_PX
            // A matrix that leaves the page has all of its 16 numbers.
            if (m.indices.any { (it % 4 in 2..3 || it in 8..11) && abs(m[it] - CssMatrixParser.IDENTITY[it]) > 1e-12 }) {
                return m.joinToString(", ", "matrix3d(", ")") { cssNumber(it) }
            }
            return "matrix(" + listOf(m[0], m[1], m[4], m[5], m[12], m[13]).joinToString(", ") { cssNumber(it) } + ")"
        }
    }

    private fun storage(kind: String, op: String, key: String?, value: String?): Any? {
        val store = stores[kind] ?: return null
        return when (op) {
            "get" -> store[key]
            "set" -> {
                if (key == null || value == null) return null
                // HTML, Web storage: setItem throws QuotaExceededError past the quota, which the
                // prelude raises for this answer. The pairs live on the host's heap, outside the
                // engine's memory limit, so a chapter that stored in a loop filled it (#957).
                val used = storeSizes[kind] ?: 0L
                val after = used - (store[key]?.let { key.length + it.length } ?: 0) + key.length + value.length
                if (after > STORAGE_QUOTA) return "quota"
                store[key] = value
                storeSizes[kind] = after
                null
            }
            "remove" -> {
                store.remove(key)?.let { old -> storeSizes[kind] = (storeSizes[kind] ?: 0L) - key!!.length - old.length }
                null
            }
            "clear" -> { store.clear(); storeSizes[kind] = 0L; null }
            "key" -> key?.toIntOrNull()?.let { store.keys.elementAtOrNull(it) }
            "length" -> store.size
            else -> null
        }
    }

    public companion object {
        /** The HTML elements whose content comes from outside, which have a size also when they are inline (#1249). */
        private val REPLACED = setOf("audio", "button", "canvas", "embed", "iframe", "img", "input", "object", "select", "textarea", "video")

        /** An address with a scheme, which leads out of the book. */
        private val LINK_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

        /** How many failures [failures] keeps. */
        public const val MAX_FAILURES: Int = 100

        /** How many characters of a failure's message [failures] keeps (#960). */
        private const val MAX_FAILURE_MESSAGE = 2000

        /**
         * The UTF-16 code units the keys and values of one storage area may hold, about the 5 MB a
         * browser allows an origin (HTML, Web storage, "user agents should limit the total amount of
         * space allowed for storage areas") (#957).
         */
        private const val STORAGE_QUOTA = 5L * 1024 * 1024

        /** CSS pixels are 0.75 points, the unit of the layout and of display space. */
        private const val PT_PER_PX = 0.75

        /** What a start of the prelude and `__kite_step()` answer while a callback is left to run. */
        private const val MORE = "more"

        /** The file name of the DOM's own code, which the place of an error leaves out. */
        private const val DOM_FILE = "kitepdf-dom.js"

        /** How many messages between windows one host call hands on before it lets the reader draw (#613). */
        private const val MAX_DELIVERIES = 256

        /**
         * The host of a book's origin: 64 bits of an FNV-1a hash of [identifier] and [instanceKey],
         * in hex. Without a key the session makes a random one, and a book without an identifier
         * gets a host of its own each time it opens.
         */
        private fun originHost(identifier: String?, instanceKey: String?): String {
            val id = identifier?.trim()?.takeIf { it.isNotEmpty() }
                ?: return "book-" + kotlin.random.Random.nextLong().toULong().toString(16)
            val key = instanceKey ?: kotlin.random.Random.nextLong().toULong().toString(16)
            var hash = 0xcbf29ce484222325UL
            for (b in (id + "\u0000" + key).encodeToByteArray()) {
                hash = (hash xor (b.toULong() and 0xFFUL)) * 0x100000001b3UL
            }
            return hash.toString(16).padStart(16, '0')
        }

        /** What a script element is, by the name that the DOM has for it (HTML, 4.12.1.1). */
        private enum class ScriptKind(val domName: String) { CLASSIC("classic"), MODULE("module"), IMPORT_MAP("importmap") }

        /** The types of a classic script (HTML, 4.12.1.1). */
        private val SCRIPT_TYPES = setOf(
            "text/javascript", "application/javascript", "application/ecmascript", "text/ecmascript",
            "application/x-javascript", "text/x-javascript", "text/jscript", "text/livescript",
        )
    }
}

/** [v] as C's `%.6g` writes it, which is how Chromium writes a number of a computed matrix (#609). */
internal fun cssNumber(v: Double): String {
    if (v == 0.0) return "0"
    if (!v.isFinite()) return v.toString()
    val a = kotlin.math.abs(v)
    var exp = kotlin.math.floor(kotlin.math.log10(a)).toInt()
    var digits = kotlin.math.round(a / 10.0.pow(exp - 5)).toLong()
    if (digits >= 1_000_000L) { digits /= 10; exp += 1 }
    if (digits < 100_000L) { digits *= 10; exp -= 1 }
    val s = digits.toString()
    val body = when {
        exp < -4 || exp >= 6 -> {
            val mantissa = (s.substring(0, 1) + "." + s.substring(1)).trimEnd('0').trimEnd('.')
            mantissa + "e" + (if (exp < 0) "-" else "+") + kotlin.math.abs(exp).toString().padStart(2, '0')
        }
        exp >= 0 -> {
            val fraction = s.substring(exp + 1).trimEnd('0')
            if (fraction.isEmpty()) s.substring(0, exp + 1) else s.substring(0, exp + 1) + "." + fraction
        }
        else -> ("0." + "0".repeat(-exp - 1) + s).trimEnd('0')
    }
    return if (v < 0) "-$body" else body
}
