package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteScriptControl
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.script.KiteScriptEngine
import io.github.yuroyami.kitepdf.core.script.KiteScriptException
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubPage
import io.github.yuroyami.kitepdf.epub.EpubScriptHandler
import io.github.yuroyami.kitepdf.epub.EpubScriptSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What a book's scripts are allowed to do, and for how long (#41).
 *
 * A script inside an EPUB is input from whoever made the file. The defaults are the careful
 * ones: scripts run, and each thing the reader does, opening a chapter, a tap, a round of
 * timers, may keep them busy for five seconds before the engine stops them.
 */
public class EpubScriptPolicy(
    /** Whether the book's scripts run at all. False makes every call a no-op. */
    public val enabled: Boolean = true,
    /**
     * How long one call may run before the engine stops it. Zero means no limit. The DOM the
     * library sets up in a chapter's engine before the book's first script does not count (#554).
     */
    public val budgetMillis: Long = 5_000,
    /**
     * Interpreter steps one engine call may take, as a second line of defence for a loop that
     * never asks the clock. Zero means the clock is the only limit.
     */
    public val instructionBudget: Int = 0,
    /**
     * The most memory each engine of the book may allocate, in bytes: one engine for each live
     * chapter and each of its scripted frames. A book thus holds about
     * [EpubScriptRunner.LIVE_CHAPTERS] times this at most. The memory is native, so a JVM or
     * Android heap limit does not count it (#958).
     */
    public val memoryLimitBytes: Long = KiteJsScriptEngine.SCRIPT_MEMORY_LIMIT,
    /**
     * About how many bytes the scripts of the book may hold outside their engines, on the heap of
     * the app: the elements, the text and the attributes they write, what they draw on canvases,
     * their blobs and their messages. It counts for the whole book, and what a closed chapter keeps
     * of its scripts counts too, until live chapters need the room: then the one that closed first
     * shows its own markup again until it opens. Past the limit a call that writes throws a `QuotaExceededError` in the script, and
     * [EpubScriptRunner.failures] says so. Zero means no limit.
     */
    public val documentMemoryLimitBytes: Long = 96L * 1024 * 1024,
) {
    /** What 0.16.0 had, for code that was compiled against it. */
    @Deprecated("Only for code compiled against 0.16.0", level = DeprecationLevel.HIDDEN)
    public constructor(
        enabled: Boolean = true, budgetMillis: Long = 5_000, instructionBudget: Int = 0,
        memoryLimitBytes: Long = KiteJsScriptEngine.SCRIPT_MEMORY_LIMIT,
    ) : this(enabled, budgetMillis, instructionBudget, memoryLimitBytes, documentMemoryLimitBytes = 96L * 1024 * 1024)

    public companion object {
        /** Scripts never run. */
        public val DENY: EpubScriptPolicy = EpubScriptPolicy(enabled = false)
    }
}

/**
 * Runs the scripts of a book on KiteJS, for `KiteDocView` or any other host (#41).
 *
 * ```kotlin
 * val scripts = EpubScriptRunner(book)
 * KiteDocView(state, epubScripts = scripts)
 * ```
 *
 * The scripts of each chapter run in a window of their own, over the library's own parse and
 * layout: [EpubScriptSession] says what they see. A runner can be called from any thread. It
 * runs every call one at a time and in order, as `PdfScriptRunner` does. Off the web, it runs
 * them on a thread of its own. A KiteJS engine belongs to the thread that opened it, and each
 * chapter's engine opens on a thread of its own, so the call goes there while it runs that
 * chapter's scripts (#498). [close] stops every one of them. On the web, a long script pauses now
 * and then so the page can draw, and the next call waits for it (#489). A listener of [onNavigate] or
 * [onTimersChanged] runs on one of them while a script waits for it, so it hands its work on, as
 * `KiteDocView` does, rather than calling the runner.
 *
 * At most [LIVE_CHAPTERS] chapters keep their engines open: opening another closes the engine of
 * the chapter used least recently, whose scripts start over from its markup when it opens again.
 * On JavaScript and WebAssembly the engine loads before its first use: call [prepare] once and
 * wait for it, as `KiteDocView` does.
 *
 * @param onConsole gets what scripts print with `console`, and what `alert`, `confirm` and
 *   `prompt` would have shown, on one of the runner's threads.
 * @param clock milliseconds on a clock that only goes forward, for the timers, the budget and
 *   `Date.now()`. Leave it unset for the real one; a test sets it so a timer is repeatable.
 * @param instanceKey a value the app keeps for its reader, such as an install id, which makes the
 *   book's origin one of this reader's copy (#521). Without one each runner has an origin of its own.
 * @param fontOutlines the outline of a run of text in a host font, in glyph space as
 *   `KiteCanvas.hostGlyphOutline` answers it. A canvas's `getImageData` and `toDataURL` draw text
 *   with it. Without it, text reads back as blank.
 */
public class EpubScriptRunner(
    document: EpubDocument,
    public val policy: EpubScriptPolicy = EpubScriptPolicy(),
    private val onConsole: (level: String, message: String) -> Unit = { _, _ -> },
    private val clock: (() -> Long)? = null,
    private val instanceKey: String? = null,
    private val fontOutlines: ((text: String, font: FontSpec) -> KitePath?)? = null,
) : EpubScriptHandler, AutoCloseable {

    /** The document whose layout the scripts measure: the one the runner was made with, or the last that [attach] took. */
    @kotlin.concurrent.Volatile
    public var document: EpubDocument = document
        private set

    private val startMark = kotlin.time.TimeSource.Monotonic.markNow()
    private fun now(): Long = clock?.invoke() ?: startMark.elapsedNow().inWholeMilliseconds

    /** The thread the runner's engines live on, started by the first call. */
    private val scriptThread = lazy { startScriptThread() }

    @kotlin.concurrent.Volatile
    private var closed = false

    /** When the call in progress started, for the budget: written on the script thread, read on a chapter's. */
    @kotlin.concurrent.Volatile
    private var callStartedAt = 0L

    /** True while a chapter's engine runs the session's own DOM, which the budget leaves out (#554). */
    @kotlin.concurrent.Volatile
    private var settingUp = false

    /** The session, made on the script thread by the first call that needs it. */
    @kotlin.concurrent.Volatile
    private var session: EpubScriptSession? = null

    /**
     * How many calls of this runner the script thread is inside, so its engines stay open while a
     * script runs. A close on another thread reads it, so it is volatile (#862).
     */
    @kotlin.concurrent.Volatile
    private var busy = 0

    /** Unloads the chapters when another runner opens an engine on the thread they share. */
    private val engineUser = EngineUser {
        if (busy > 0) return@EngineUser false
        session?.unloadChapters()
        true
    }

    private val lock = KiteLock()
    private val timerListeners = ArrayList<() -> Unit>()
    private val navigationListeners = ArrayList<(String, Boolean) -> Unit>()

    /** Every script that failed since the runner opened, newest last. */
    public val failures: List<KiteScriptException> get() = session?.failures.orEmpty()

    override val hasTimers: Boolean get() = session?.hasTimers == true

    /** Loads the engine, which on JavaScript and WebAssembly has to happen before the first script. */
    override suspend fun prepare(): Unit = KiteJsScriptEngine.load()

    /**
     * Moves the scripts to [document], another layout of the same book, as `EpubDocument.withSettings`
     * gives one: they keep their state, measure the new layout, and get a `resize` event when their
     * window has another size (#1271). `KiteDocView` calls it when its state gets such a document.
     */
    override suspend fun attach(document: KiteDocument) {
        if (!policy.enabled || document === this.document) return
        call(cancellable = false) {
            it.attach(document)
            this.document = it.document
        }
    }

    override suspend fun chapterOpened(chapter: Int) {
        if (!policy.enabled) return
        // The scripts of a chapter run once, and a tap and a timer need all of them, so a cancelled
        // caller, as a view that leaves, does not stop them. A close and the budget do (#1244).
        call(cancellable = false) { it.chapterOpened(chapter) }
    }

    override suspend fun tap(page: io.github.yuroyami.kitepdf.core.KitePage, x: Double, y: Double): Boolean {
        if (!policy.enabled) return false
        // The page of a standalone SVG is no page of a book, and the session knows whether it is its own (#1377).
        if (page is EpubPage) {
            if (!page.document.sharesBookWith(document)) return false
            // The tap runs the scripts of a chapter that nothing opened yet, and those run to their end
            // although the caller is cancelled, as in chapterOpened (#1244).
            call(cancellable = false) { it.chapterOpened(page.chapter) }
        }
        return call { it.tap(page, x, y) } ?: false
    }

    override suspend fun focusedControl(): KiteScriptControl? {
        if (!policy.enabled) return null
        return call { it.focusedControl() }
    }

    override suspend fun typeText(key: String, text: String): KiteScriptControl? {
        if (!policy.enabled) return null
        return call { it.typeText(key, text) }
    }

    override suspend fun chooseOptions(key: String, indices: List<Int>): KiteScriptControl? {
        if (!policy.enabled) return null
        return call { it.chooseOptions(key, indices) }
    }

    override suspend fun blurControl(key: String) {
        if (policy.enabled) call { it.blurControl(key) }
    }

    override suspend fun pumpTimers(nowMillis: Long): Long? {
        if (!policy.enabled) return null
        return call { it.pumpTimers(nowMillis) }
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
     * Runs [block] with the session on the script thread, and waits for it; null once closed. On a
     * thread of its own no engine can pause, so the call runs to its end there. Where the work runs
     * where it is called, as on the web, a long script pauses and lets the page draw, and the next
     * call waits for it (#489). Without [cancellable] the scripts run to their end although the
     * caller is cancelled (#1244).
     */
    private suspend fun <T> call(cancellable: Boolean = true, block: suspend (EpubScriptSession) -> T): T? {
        if (closed) return null
        val thread = scriptThread.value
        if (thread.isOwnThread) {
            // A call that races a close finds the thread shut down, and is a call after the close (#860).
            // The caller suspends while the script runs, and its cancellation stops the script (#865).
            val token = CallToken()
            return try {
                thread.callSuspending(onCancel = if (cancellable) ({ token.cancelled = true }) else null) {
                    turn { session ->
                        val outer = currentToken
                        currentToken = token
                        try {
                            if (token.cancelled) throw kotlinx.coroutines.CancellationException("the caller was cancelled")
                            runNow { block(session) }
                        } finally {
                            currentToken = outer
                        }
                    }
                }
            } catch (e: IllegalStateException) {
                if (closed) null else throw e
            }
        }
        suspend fun here() = turns.withLock { turn { session -> block(session) } }
        return if (cancellable) here() else kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { here() }
    }

    /** One call of the runner, with the budget started; a [close] that came while it was paused ends it. */
    private inline fun <T> turn(block: (EpubScriptSession) -> T): T? {
        // Counted before the closed check, so a close either sees this call or this call sees the close (#860).
        busy++
        try {
            if (closed) return null
            callStartedAt = now()
            return block(sessionHere())
        } finally {
            busy--
            // A close that came during a call leaves the session to the call that ends last (#858, #862).
            if (closed && busy == 0) closeOnce()
        }
    }

    /** Takes turns where a script may pause, so that no call reaches an engine while its script waits. */
    private val turns = Mutex()


    /** The session, made on first use on the script thread. Each chapter's engine opens on a thread of its own. */
    private fun sessionHere(): EpubScriptSession = session ?: EpubScriptSession(
        document,
        engineFor = {
            check(KiteJsScriptEngine.isLoaded) { KiteJsScriptEngine.NOT_LOADED }
            // Where every engine shares one thread, another runner's engine closes first (#553).
            scriptThread.value.makeRoom(engineUser)
            val thread = startScriptThread()
            OwnDomFirst(ThreadedScriptEngine(thread) {
                // A book's scripts polyfill and patch the built-ins as in a browser, and each chapter has an
                // engine of its own, so the seal would guard nothing (#537).
                KiteJsScriptEngine(
                    instructionBudget = policy.instructionBudget,
                    deadline = ::deadlinePassed,
                    clock = clock,
                    sealBuiltins = false,
                    maxStackBytes = thread.stackBytes,
                    memoryLimitBytes = policy.memoryLimitBytes,
                )
            })
        },
        onConsole = onConsole,
        clock = ::now,
        instanceKey = instanceKey,
        fontOutlines = fontOutlines,
        documentMemoryLimitBytes = policy.documentMemoryLimitBytes,
        liveChapters = if (scriptThread.value.isOwnThread || !KiteJsScriptEngine.oneEnginePerThread) LIVE_CHAPTERS else 1,
    ).also { made ->
        made.onTimersChanged { lock.withLock { timerListeners.toList() }.forEach { it() } }
        made.onNavigationRequest { href, byReader -> lock.withLock { navigationListeners.toList() }.forEach { it(href, byReader) } }
        session = made
    }

    /** The suspending call the script thread runs now, whose caller's cancellation stops its script (#865). */
    @kotlin.concurrent.Volatile
    private var currentToken: CallToken? = null

    /** True once the call in progress has used the policy's time, or the runner is closing. */
    private fun deadlinePassed(): Boolean {
        if (closed) return true
        // The session's own DOM is set up to its end: the next call needs it, whoever asked for it first (#1244).
        if (settingUp) return false
        // The cancellation of the call's caller stops its script too (#865).
        if (currentToken?.cancelled == true) return true
        if (policy.budgetMillis <= 0) return false
        return now() - callStartedAt > policy.budgetMillis
    }

    /**
     * Marks the runner closed and closes its session. It returns at once while a call of the runner
     * is running, also from a callback on a chapter's thread: the running script stops at its next
     * check, and the session closes when the last call ends (#858, #862). Safe from any thread and
     * from two at once, and it never throws (#860).
     */
    override fun close() {
        if (!lock.withLock { if (closed) false else { closed = true; true } }) return
        if (!scriptThread.isInitialized()) return
        if (busy > 0) return
        closeOnce()
    }

    private var sessionClosed = false

    /** Runs [closeHere] once, whichever of [close] and the last call gets here first. */
    private fun closeOnce() {
        if (!lock.withLock { if (sessionClosed) false else { sessionClosed = true; true } }) return
        runCatching { closeHere() }
    }

    private fun closeHere() {
        val thread = scriptThread.value
        try {
            // A script that never reaches its interrupt check holds the thread, and this caller does not wait for it (#996).
            // A call that is running may wait in a host callback for the very thread that closes, such
            // as an alert's dialog on the UI thread, so a close then waits for nothing (#862).
            thread.callWithin(if (busy > 0) 0L else CLOSE_WAIT_MILLIS) {
                try {
                    session?.close()
                } finally {
                    thread.leave(engineUser)
                }
            }
        } finally {
            thread.close()
        }
    }

    /**
     * A chapter's [engine], whose first script, the session's own DOM, runs outside the budget,
     * which starts again once it returns: the budget measures the book's scripts, and the DOM
     * takes hundreds of milliseconds to set up on a slow device (#554). The host functions that
     * the session defines before it are part of the setup too.
     */
    private inner class OwnDomFirst(private val engine: KiteScriptEngine) : KiteScriptEngine by engine {
        private var first = true

        override fun defineFunction(name: String, function: (List<Any?>) -> Any?) {
            if (first) settingUp { engine.defineFunction(name, function) } else engine.defineFunction(name, function)
        }

        override fun defineValue(name: String, value: Any?) {
            if (first) settingUp { engine.defineValue(name, value) } else engine.defineValue(name, value)
        }

        override fun evaluate(source: String, name: String): String? {
            if (!first) return engine.evaluate(source, name)
            first = false
            return settingUp { engine.evaluate(source, name) }
        }

        override suspend fun evaluatePausing(source: String, name: String): String? {
            if (!first) return engine.evaluatePausing(source, name)
            first = false
            return settingUp { engine.evaluatePausing(source, name) }
        }

        private inline fun <T> settingUp(block: () -> T): T {
            settingUp = true
            try {
                return block()
            } finally {
                settingUp = false
                callStartedAt = now()
            }
        }
    }

    public companion object {
        /** How many chapters keep their engines open at once where each has a thread of its own. */
        public const val LIVE_CHAPTERS: Int = 8
    }
}
