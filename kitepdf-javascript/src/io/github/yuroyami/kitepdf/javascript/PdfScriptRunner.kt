package io.github.yuroyami.kitepdf.javascript

import kotlin.concurrent.Volatile
import io.github.yuroyami.kitepdf.PdfAction
import io.github.yuroyami.kitepdf.PdfChoiceSelection
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormField
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.script.KiteScriptEngine
import io.github.yuroyami.kitepdf.core.script.KiteScriptException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs the JavaScript a PDF carries: its document scripts, the actions of its pages and buttons,
 * and the four scripts a form field runs while it is filled.
 *
 * Scripts see the objects Acrobat defines and Chrome's PDF engine implements: the document's own
 * members as globals, `getField`, `event`, `app`, `util`, `color`, `console`, and the `AF` helper
 * library every form tool calls. A script that works in Chrome's viewer is meant to work here.
 *
 * ```kotlin
 * val state = PdfFormState(doc)
 * PdfScriptRunner(doc, state, onAlert = { alert -> showDialog(alert.message); 1 }).use { runner ->
 *     runner.runDocumentOpen()            // document scripts, then the open action
 *     runner.setFieldValue("price", "12") // keystroke, validate, calculate, format
 *     state.value("total")                // what the form's own script worked out
 * }
 * ```
 *
 * Nothing here touches the file. Values land in [formState], which a viewer draws and the editor
 * saves. One runner belongs to one document.
 *
 * A runner can be called from any thread. A KiteJS engine belongs to the thread that opened it, so
 * the runner opens its engine on a thread of its own and runs every call there, one at a time and
 * in order. [close] stops that thread. The callbacks below run on it too. On JavaScript and
 * WebAssembly the engine loads before its first use: call [prepare] once and wait for it, as
 * `KiteDocView` does. There, a long script that a `suspend` event method runs pauses now and
 * then so the page can draw, and the next call waits for it (#489).
 *
 * Scripts are untrusted input, so [policy] decides whether they run at all and how long they may
 * take, and anything that reaches outside the document arrives at [onRequest] for the host to
 * allow or refuse.
 */
public class PdfScriptRunner(
    private val document: PdfDocument,
    /** Where field values live while the reader has the file open. */
    override val formState: PdfFormState = PdfFormState(document),
    /** What the document's scripts are allowed to do. */
    public val policy: PdfScriptPolicy = PdfScriptPolicy(),
    /** Shows `app.alert`, and answers which button the reader pressed (1 is OK). */
    onAlert: (PdfScriptAlert) -> Int = { 1 },
    /** Receives `console.println`. Chrome's engine drops these; a host may want them. */
    onConsole: (String) -> Unit = {},
    /** Receives everything a script asks for outside the document, such as a link or a submit. */
    onRequest: (PdfScriptRequest) -> Unit = {},
    /** Answers `app.response`, or null when the reader cancelled. */
    onResponse: (PdfScriptPrompt) -> String? = { null },
    /**
     * Where the runner and the scripts read the time, in milliseconds. The budgets are measured
     * with it and `Date.now()` answers from it. Leave it unset for the real clock; a test sets it
     * so a script that measures time behaves the same on every run.
     */
    private val clock: (() -> Long)? = null,
    /**
     * The engine to run the scripts on, instead of a KiteJS engine the runner opens itself. It
     * belongs to the thread that made it, so the runner runs on the caller's thread and the
     * caller keeps every call on that thread.
     */
    engine: KiteScriptEngine? = null,
) : io.github.yuroyami.kitepdf.PdfScriptHandler, AutoCloseable {

    /** The caller's engine, when it gave one. */
    private val engineSource = engine

    /**
     * The engine while it is open: opened when the first script runs rather than when the runner
     * is made, and always on [scriptThread].
     */
    private var openEngine: KiteScriptEngine? = null

    /** The thread the runner's own engine lives on, started by the first call (#355). */
    private val scriptThread = lazy { startScriptThread() }

    /** Read by the deadline check on the script thread, so a close stops a running script (#365). */
    @kotlin.concurrent.Volatile
    private var closed = false

    /** True once the document's own scripts ran, which happens once per runner (#365). */
    private var documentOpenRan = false

    /**
     * How many calls of this runner the script thread is inside, so its engine stays open while a
     * script runs. A close on another thread reads it, so it is volatile (#862).
     */
    @Volatile
    private var busy = 0

    /** Closes the engine when another runner opens one on the thread they share; the next script opens it again. */
    private val engineUser = EngineUser {
        if (busy > 0) return@EngineUser false
        openEngine?.let { engine ->
            openEngine = null
            runCatching { engine.close() }
        }
        true
    }

    /** Runs [block] on the thread the engine belongs to, and waits for it. A script in it never pauses. */
    private fun <T> onScriptThread(block: suspend () -> T): T {
        check(!closed) { "the script runner is closed" }
        // On the web a suspend method's script can be paused, and the engine refuses every call
        // until it ends. A blocking call cannot wait there on the one thread, so it refuses at once,
        // before it moves a clock, records a failure or stores a value past a field's scripts (#879).
        check(pausedRuns == 0) { PAUSED_MESSAGE }
        val counted = { counted { withPausing(false) { runNow { settled(block) } } } }
        return if (engineSource != null) counted() else scriptThread.value.call(counted)
    }

    /**
     * Runs a viewer's call: as [onScriptThread] on a thread of its own, where no engine can pause.
     * Where the work runs where it is called, as on the web, a long script pauses and lets the
     * page draw, and the next call waits for it (#489). Without [cancellable] the scripts run to their
     * end although the caller is cancelled (#1244).
     */
    private suspend fun <T> pausingCall(cancellable: Boolean = true, block: suspend () -> T): T {
        check(!closed) { "the script runner is closed" }
        if (engineSource == null && scriptThread.value.isOwnThread) {
            // The caller suspends while the script runs, and its cancellation stops the script (#865).
            val token = CallToken()
            return scriptThread.value.callSuspending(onCancel = if (cancellable) ({ token.cancelled = true }) else null) {
                counted {
                    val outer = currentToken
                    currentToken = token
                    try {
                        // A call cancelled while it waited in the queue runs nothing.
                        if (token.cancelled) throw kotlinx.coroutines.CancellationException("the caller was cancelled")
                        withPausing(false) { runNow { settled(block) } }
                    } finally {
                        currentToken = outer
                    }
                }
            }
        }
        suspend fun here() = turns.withLock { counted { withPausing(true) { settled(block) } } }
        return if (cancellable) here() else kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { here() }
    }

    /** How many calls of the runner are running, one inside another, as when a callback calls the runner. */
    private var callDepth = 0

    /**
     * Runs one call, and after the outermost one what the values that its scripts set ask for: one
     * round of calculations, then the format scripts, as after a commit (Acrobat JavaScript,
     * Doc.calculate). One round serves however many fields the scripts set, unless a calculate
     * script asks for the field that started it (#1269).
     */
    private suspend fun <T> settled(block: suspend () -> T): T {
        callDepth++
        try {
            val result = block()
            if (callDepth == 1 && policy.enabled) {
                if (changedFields.isNotEmpty()) recalculate(changedFields)
                // A field that a script calculated from inside a format script still has its raw text.
                if (unformatted) formatAll(skipFocused = true)
            }
            return result
        } finally {
            callDepth--
        }
    }

    /** The fields that scripts set since the last round, the one set last at the end (#1269). Null stands for several that no field's event changed. */
    private val changedFields = LinkedHashSet<String?>()

    /** Whether a calculation ran whose fields have not been through their format scripts. */
    private var unformatted = false

    /** The field that has the caret, whose raw value the reader edits, so a script's change does not format it (#758). */
    private var focusedField: String? = null

    /** Notes that a value changed outside a commit. [name] is null for several fields, which the running event changed. */
    private fun noteChange(name: String?) {
        val field = name ?: eventField
        changedFields.remove(field)
        changedFields.add(field)
    }

    /** The calculations that [sources] started, then the format scripts. The values that these scripts set start no other round (#962). */
    private suspend fun recalculate(sources: Collection<String?>) {
        calculateFor(sources)
        formatAll(skipFocused = true)
        changedFields.clear()
    }

    /**
     * A calculation round for each of [sources] in turn, as a viewer that calculates after each
     * change does. Every round comes to the same when no script of the first one read
     * `event.source`, so that one then stands for all of them (#1254, #1269).
     */
    private suspend fun calculateFor(sources: Collection<String?>) {
        host.sourceRead = false
        for ((index, source) in sources.toList().withIndex()) {
            if (index > 0 && !host.sourceRead) return
            calculateAll(source)
        }
    }

    private inline fun <T> counted(block: () -> T): T {
        // Counted before the closed check, so a close either sees this call or this call sees the close (#860).
        busy++
        try {
            // A call that passed the check on its caller's thread before a close opens nothing once on this one.
            check(!closed) { "the script runner is closed" }
            return block()
        } finally {
            busy--
            // A close that came during a call leaves the engine to the call that ends last (#858, #862).
            if (closed && busy == 0) closeOnce()
        }
    }

    private inline fun <T> withPausing(on: Boolean, block: () -> T): T {
        val was = pausing
        pausing = on
        try {
            return block()
        } finally {
            pausing = was
        }
    }

    /** Whether a script that runs now may pause: only in a viewer's call, and where the engine can. */
    private var pausing = false

    /** Takes turns where a script may pause, so that no call reaches the engine while its script waits. */
    private val turns = Mutex()


    private val host = PdfScriptHost(
        document,
        formState,
        // The time the reader takes to answer a dialog is no script time, so the event's clock
        // moves on by it: a reply after the budget stopped the script that asked (#872).
        // The thread that closes the runner may be the one that shows a dialog, so a close script asks nothing.
        PdfScriptHost.Hooks(
            { if (closing) 1 else waiting { onAlert(it) } }, onConsole, onRequest,
            { if (closing) null else waiting { onResponse(it) } },
        ),
    ).also { host ->
        host.clock = { now() }
        host.valueChanged = ::noteChange
        host.timersChanged = { timerLock.withLock { timerListeners.toList() }.forEach { it() } }
    }

    private val timerLock = io.github.yuroyami.kitepdf.core.KiteLock()
    private val timerListeners = ArrayList<() -> Unit>()

    /**
     * The scripts that failed since the runner opened, newest last: the last [MAX_FAILURES] of them,
     * each message cut to [MAX_FAILURE_MESSAGE] characters and with no cause, so a timer that throws
     * a large message every frame cannot fill the heap (#960). [droppedFailures] counts the older ones.
     */
    public val failures: List<KiteScriptException> get() = failureCopy

    /** How many failures [failures] no longer holds, because newer ones took their place (#960). */
    public val droppedFailures: Long get() = (recordedFailures - failureList.size).coerceAtLeast(0)

    private val failureList = ArrayDeque<KiteScriptException>()

    /** Every failure ever recorded, so a caller can take the ones after a point (#960). */
    @kotlin.concurrent.Volatile
    private var recordedFailures = 0L

    /** [failureList] as the other threads may read it: a new list after every failure. */
    @kotlin.concurrent.Volatile
    private var failureCopy: List<KiteScriptException> = emptyList()

    private fun recordFailure(failure: KiteScriptException) {
        val message = failure.message.orEmpty()
        val kept = if (message.length > MAX_FAILURE_MESSAGE) message.take(MAX_FAILURE_MESSAGE) + "..." else message
        // The cause holds the engine's value, a handle that keeps the thrown object alive.
        failureList.addLast(KiteScriptException(kept))
        while (failureList.size > MAX_FAILURES) failureList.removeFirst()
        recordedFailures++
        failureCopy = failureList.toList()
    }

    /** The failures recorded since [before] failures had been, as many as [failures] still holds. */
    private fun failuresSince(before: Long): List<KiteScriptException> {
        val count = (recordedFailures - before).coerceIn(0L, failureList.size.toLong()).toInt()
        return failureList.toList().takeLast(count)
    }
    /** True once an engine opened, so timers may be waiting and a closed engine is opened again. */
    private var started = false

    /** True once the document's own scripts ran, so an engine opened again runs them again. */
    private var documentScriptsRan = false
    private var eventStartedAt: Long = 0
    private var documentSpent: Long = 0

    private val startMark = kotlin.time.TimeSource.Monotonic.markNow()

    /** The time the budgets are measured against: the host's clock, or a monotonic one. */
    private fun now(): Long = clock?.invoke() ?: startMark.elapsedNow().inWholeMilliseconds

    /** The page the reader is on, which `this.pageNum` reports to scripts. */
    public var currentPage: Int
        get() = host.currentPage
        set(value) {
            host.currentPage = value
        }

    /** The name a script sees as `this.documentFileName`. */
    public var fileName: String
        get() = host.fileName
        set(value) {
            host.fileName = value
        }

    /**
     * Opens the engine and gives it the Acrobat API, unless it is open. False when it would not
     * open, which is recorded, so the script does not run.
     */
    private fun ensureEngine(): Boolean {
        if (openEngine != null) return true
        // A runner that runs no script opens no engine: with DENY the reader still fills the form,
        // and a QuickJS that does not load, or another runner's engine on the one web thread, is
        // nothing to it (#894).
        if (!policy.enabled) return false
        val engine = engineSource ?: try {
            check(KiteJsScriptEngine.isLoaded) { KiteJsScriptEngine.NOT_LOADED }
            // Where every engine shares one thread, another runner's engine closes first (#553).
            scriptThread.value.makeRoom(engineUser)
            KiteJsScriptEngine(
                instructionBudget = policy.instructionBudget,
                deadline = { deadlinePassed() },
                clock = clock,
                maxStackBytes = scriptThread.value.stackBytes,
                memoryLimitBytes = policy.memoryLimitBytes,
            )
        } catch (failure: Throwable) {
            // A native library that does not load throws an Error, UnsatisfiedLinkError, not an
            // exception, and the value the call was storing must still be stored (#894).
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            recordFailure(KiteScriptException("the engine did not open: ${failure.message}", failure))
            return false
        }
        // The setup of the Acrobat API is the library's own work, not the document's, so it runs
        // outside the budgets. It ran under the clock of an event that had not started, and five
        // seconds after the runner was made it was stopped, leaving an engine without the API (#869).
        settingUp = true
        try {
            host.calculateNow = { calculateForScript() }
            host.bind(engine)
            engine.evaluate(AcrobatApi.SOURCE, "acrobat-api")
            engine.evaluate(AformApi.SOURCE, "af-helpers")
        } catch (failure: KiteScriptException) {
            // A setup that fails leaves no engine, so the next call tries again.
            recordFailure(failure)
            if (engineSource == null) runCatching { engine.close() }
            return false
        } finally {
            settingUp = false
        }
        val again = started
        started = true
        openEngine = engine
        // An engine that closed to make room for another runner's opens again here. The
        // document's own scripts define what its fields' scripts call, so they run again first, to
        // their end: the call that opened the engine may be cancelled, and the next one needs them (#1244).
        if (again && documentScriptsRan) {
            val token = currentToken
            currentToken = null
            try {
                runNow { withPausing(false) { documentScriptsHere() } }
            } finally {
                currentToken = token
            }
        }
        return true
    }

    /* ─── documents and pages ───────────────────────────────────────────── */

    /** Loads the engine, which on JavaScript and WebAssembly has to happen before the first script. */
    override suspend fun prepare(): Unit = KiteJsScriptEngine.load()

    /**
     * Runs the document's own scripts and then its open action, which is what a viewer does when
     * the file opens (ISO 32000-1 §7.7.4 and §12.6.4.16). They run once for each runner, so a
     * viewer that reports the document open again runs nothing (#365). [runDocumentOpen] runs
     * them again and returns the scripts that failed.
     *
     * A cancelled caller does not stop them: every later script of the document needs what they
     * define, and they do not run again (#1244). [close] and the policy's budgets do stop them.
     */
    override suspend fun documentOpened() {
        pausingCall(cancellable = false) {
            if (!documentOpenRan) {
                documentOpenRan = true
                documentOpenHere()
            }
        }
    }

    override suspend fun pageOpened(pageIndex: Int) {
        pausingCall { pageOpenHere(pageIndex) }
    }

    override suspend fun pageClosed(pageIndex: Int) {
        pausingCall { pageCloseHere(pageIndex) }
    }

    override suspend fun runAction(action: PdfAction.JavaScript) {
        pausingCall { runHere(action) }
    }

    /** The viewer's keystroke: the value the field should show, or null when a script refused it. */
    override suspend fun keystroke(fieldName: String, change: String, selectionStart: Int, selectionEnd: Int): String? {
        val result = pausingCall { keystrokeHere(fieldName, change, selectionStart, selectionEnd) }
        return if (result.accepted) result.value else null
    }

    override suspend fun commit(fieldName: String, value: String): Boolean = pausingCall { commitOnThread(fieldName, value) }

    override val supportsMultipleChoices: Boolean get() = true

    /** Runs only the selection-change event; deferred selection remains outside the live state. */
    override suspend fun choiceKeystroke(fieldName: String, selection: PdfChoiceSelection): PdfChoiceSelection? = pausingCall {
        choiceKeystrokeOnThread(fieldName, selection, formState.choiceSelection(fieldName) ?: PdfChoiceSelection(emptyList()))
    }

    override suspend fun choiceKeystroke(fieldName: String, selection: PdfChoiceSelection, previous: PdfChoiceSelection): PdfChoiceSelection? = pausingCall {
        choiceKeystrokeOnThread(fieldName, selection, previous)
    }

    private suspend fun choiceKeystrokeOnThread(fieldName: String, selection: PdfChoiceSelection, previous: PdfChoiceSelection): PdfChoiceSelection? {
        val field = document.formField(fieldName) ?: return null
        var candidate = field.validateChoiceSelection(selection) ?: return null
        if (formState.isReadOnly(fieldName) || formState.isHidden(fieldName)) return null
        val revision = formState.fieldRevision(fieldName)
        ensureEngine()
        val script = keystrokeScript(fieldName)
        if (policy.enabled && script != null) {
            val info = mutableMapOf<String, Any?>(
                "name" to "Keystroke", "type" to "Field", "field" to fieldName,
                "value" to choiceEventValue(field, previous, face = field.isCombo),
                "change" to choiceEventValue(field, candidate, face = true), "willCommit" to false,
                "selStart" to 0.0, "selEnd" to choiceEventValue(field, previous, face = true).length.toDouble(),
            )
            if (candidate.freeText == null) info["changeEx"] = field.choiceValues(candidate).singleOrNull().orEmpty()
            val result = dispatch(script, "choice selection", info)
            if (!result.rc) return null
            if (candidate.indices.size <= 1) {
                candidate = choiceRewrite(field, candidate, result.change, face = true) ?: return null
            }
        }
        return candidate.takeIf {
            formState.fieldRevision(fieldName) == revision && !formState.isReadOnly(fieldName) && !formState.isHidden(fieldName)
        }
    }

    /** One choice change follows the Acrobat Field event sequence without flattening its values. */
    override suspend fun commitChoice(fieldName: String, selection: PdfChoiceSelection): Boolean = pausingCall {
        commitChoiceOnThread(fieldName, selection)
    }

    public fun runDocumentOpen(): List<KiteScriptException> = onScriptThread { documentOpenHere() }

    private suspend fun documentOpenHere(): List<KiteScriptException> {
        val before = recordedFailures
        closeEventDue = true
        documentScriptsHere()
        // Where a file opens is the viewer's to decide, so a go-to in this chain asks for nothing.
        perform(document.openAction, moves = false) { runAction(it, "openAction") }
        return failuresSince(before)
    }

    /**
     * Runs the script that the document has for [event], from the catalog's `/AA` dictionary (ISO
     * 32000-1, 12.6.3, Table 197), and returns the scripts that failed. A script sees `event.type`
     * `Doc` and the name of [event] as `event.name` (#1252).
     *
     * Only the host knows when it saves or prints, so it calls this before and after. [close] runs
     * the close script of a document whose open event ran, unless this did.
     */
    public fun runDocumentEvent(event: PdfDocumentEvent): List<KiteScriptException> = onScriptThread { documentEventHere(event) }

    /** As [runDocumentEvent], but suspends the caller while the script runs. */
    public suspend fun documentEvent(event: PdfDocumentEvent): List<KiteScriptException> = pausingCall { documentEventHere(event) }

    private suspend fun documentEventHere(event: PdfDocumentEvent): List<KiteScriptException> {
        val before = recordedFailures
        if (event == PdfDocumentEvent.WillClose) closeEventDue = false
        val actions = document.additionalActions
        val action = when (event) {
            PdfDocumentEvent.WillSave -> actions?.willSave
            PdfDocumentEvent.DidSave -> actions?.didSave
            PdfDocumentEvent.WillPrint -> actions?.willPrint
            PdfDocumentEvent.DidPrint -> actions?.didPrint
            PdfDocumentEvent.WillClose -> actions?.willClose
        }
        if (action != null) ensureEngine()
        perform(action) { dispatch(it.script, event.name, mapOf("name" to event.name, "type" to "Doc")) }
        return failuresSince(before)
    }

    /** True from the document's open event until its close event (#1252). */
    private var closeEventDue = false

    /** True while [close] runs the close script. */
    @Volatile
    private var closing = false

    /** Runs the close script of a document that opened, for at most as long as a close waits. */
    private fun closeEventHere() {
        if (!closeEventDue || document.additionalActions?.willClose == null) return
        closing = true
        try {
            runNow { withPausing(false) { settled { documentEventHere(PdfDocumentEvent.WillClose) } } }
        } finally {
            closing = false
        }
    }

    /**
     * Runs every document-level script in the order of their names (ISO 32000-1 §7.7.4). A script
     * that fails is recorded and the ones after it still run.
     */
    public fun runDocumentScripts(): List<KiteScriptException> = onScriptThread { documentScriptsHere() }

    private suspend fun documentScriptsHere(): List<KiteScriptException> {
        val before = recordedFailures
        documentScriptsRan = true
        for ((name, source) in document.documentJavaScripts.entries.sortedBy { it.key }) {
            evaluate(source, name)
        }
        return failuresSince(before)
    }

    /** Runs the page's open script, its `/AA /O` entry (ISO 32000-1 §12.6.3, Table 195). */
    public fun runPageOpen(pageIndex: Int): KiteScriptException? = onScriptThread { pageOpenHere(pageIndex) }

    private suspend fun pageOpenHere(pageIndex: Int): KiteScriptException? {
        currentPage = pageIndex
        val before = recordedFailures
        perform(document.pages.getOrNull(pageIndex)?.openAction) { runAction(it, "page $pageIndex open") }
        return failuresSince(before).firstOrNull()
    }

    /** Runs the page's close script, its `/AA /C` entry. */
    public fun runPageClose(pageIndex: Int): KiteScriptException? = onScriptThread { pageCloseHere(pageIndex) }

    private suspend fun pageCloseHere(pageIndex: Int): KiteScriptException? {
        val before = recordedFailures
        perform(document.pages.getOrNull(pageIndex)?.closeAction) { runAction(it, "page $pageIndex close") }
        return failuresSince(before).firstOrNull()
    }

    /** Runs one JavaScript action, such as a link's or a button's. */
    public fun run(action: PdfAction.JavaScript): String? = onScriptThread { runHere(action) }

    private suspend fun runHere(action: PdfAction.JavaScript): String? {
        ensureEngine()
        return if (!policy.enabled) null else evaluate(action.script, "action")
    }

    private suspend fun runAction(action: PdfAction.JavaScript, name: String): KiteScriptException? {
        ensureEngine()
        if (!policy.enabled) return null
        val before = recordedFailures
        evaluate(action.script, name)
        return failuresSince(before).firstOrNull()
    }

    /**
     * Performs the action of a trigger and the actions that its `/Next` chains after it, in order
     * (ISO 32000-1, 12.6.2, Table 193; #1278). [script] runs a script. A reset or a hide changes the
     * form here, and any other action goes to the host as a request. Without [moves] an action that
     * moves the reader is left out.
     */
    private suspend fun perform(action: PdfAction?, moves: Boolean = true, script: suspend (PdfAction.JavaScript) -> Unit) {
        if (action == null || !policy.enabled) return
        val chain = try {
            action.withNext(document)
        } catch (_: io.github.yuroyami.kitepdf.core.PdfFormatException) {
            // A chain that points at a missing object ends there (#441).
            listOf(action)
        }
        for (step in chain) {
            if (step is PdfAction.JavaScript) script(step)
            else if (!performOnForm(step)) requestOf(step)?.takeIf { moves || it !is PdfScriptRequest.GoTo }?.let(host::request)
        }
    }

    /**
     * Performs a form reset or a hide action, or answers false for any other (ISO 32000-1, 12.7.5.3
     * and 12.6.4.10). [source] is the field whose action it is, or null for the one whose event runs.
     */
    private fun performOnForm(action: PdfAction, source: String? = null): Boolean {
        when {
            action is PdfAction.ResetForm -> {
                formState.resetForm(action)
                noteChange(source)
            }
            action is PdfAction.Unknown && action.type == "Hide" -> {
                val hide = (resolved(action.raw["H"]) as? PdfBoolean)?.value ?: true
                val target = resolved(action.raw["T"])
                if (target is PdfArray) target.forEach { hideTarget(it, hide) } else hideTarget(action.raw["T"], hide)
            }
            else -> return false
        }
        return true
    }

    /** Hides or shows what one `/T` entry of a hide action names: a field by its name, or a widget by its reference. */
    private fun hideTarget(target: PdfObject?, hide: Boolean) {
        val name = (resolved(target) as? PdfString)?.asText()
        for (field in document.formFields) {
            val full = field.fullyQualifiedName
            if (name != null) {
                if (full == name || full.startsWith("$name.")) formState.setHidden(full, hide)
            } else if (target is PdfReference) {
                if (field.fieldReference == target) formState.setHidden(full, hide)
                else field.widgets.forEachIndexed { index, widget -> if (widget.reference == target) formState.setHidden(full, index, hide) }
            }
        }
    }

    private fun resolved(value: PdfObject?): PdfObject? = try {
        if (value is PdfReference) document.resolve(value) else value
    } catch (_: io.github.yuroyami.kitepdf.core.PdfFormatException) {
        null
    }

    /** The request that an action makes of the host, or null for one that no request stands for. */
    private fun requestOf(action: PdfAction): PdfScriptRequest? = when (action) {
        is PdfAction.GoTo -> document.resolveDestination(action.destination)?.pageIndex?.let { PdfScriptRequest.GoTo(it, null) }
        is PdfAction.Named -> when (action.name) {
            PdfAction.NamedActionType.NextPage -> pageRequest(currentPage + 1)
            PdfAction.NamedActionType.PrevPage -> pageRequest(currentPage - 1)
            PdfAction.NamedActionType.FirstPage -> pageRequest(0)
            PdfAction.NamedActionType.LastPage -> pageRequest(document.pageCount - 1)
            PdfAction.NamedActionType.Print -> PdfScriptRequest.Print
            PdfAction.NamedActionType.Other -> PdfScriptRequest.MenuItem(action.nameRaw)
        }
        is PdfAction.Uri -> PdfScriptRequest.LaunchUrl(action.uri)
        is PdfAction.SubmitForm -> PdfScriptRequest.SubmitForm(action.url.orEmpty())
        else -> {
            io.github.yuroyami.kitepdf.core.kiteWarn { "action: a trigger's ${action::class.simpleName} action is not performed" }
            null
        }
    }

    private fun pageRequest(page: Int): PdfScriptRequest? =
        if (page in 0 until document.pageCount) PdfScriptRequest.GoTo(page, null) else null

    /* ─── the form ──────────────────────────────────────────────────────── */

    /**
     * What a keystroke script decided: whether the change is allowed, and what the field would
     * hold if it is.
     */
    public class KeystrokeResult internal constructor(
        /** False when the script refused the change by setting `event.rc` to false. */
        public val accepted: Boolean,
        /** The value after the change, which a script may have rewritten. */
        public val value: String,
    )

    /**
     * Runs a field's keystroke script for one edit, without committing it (ISO 32000-1 §12.6.3).
     * A viewer calls this for each character the reader types, so a script can refuse it.
     *
     * [change] is what is being inserted, and [selectionStart] and [selectionEnd] say what it
     * replaces.
     *
     * With [commit] true it runs the keystroke that ends the edit instead (ISO 32000-1, 12.6.3,
     * Table 196, `K`): `event.willCommit` is true, `event.value` holds the whole value after the
     * change and `event.change` is empty, as the Acrobat JavaScript reference gives them, so a
     * script that refuses the final value refuses it here (#779). Nothing is stored; [setFieldValue]
     * commits, validates and calculates.
     */
    public fun keystroke(
        fieldName: String,
        change: String,
        selectionStart: Int = editingValue(fieldName).length,
        selectionEnd: Int = selectionStart,
        commit: Boolean = false,
    ): KeystrokeResult = onScriptThread {
        if (commit) commitKeystrokeHere(fieldName, mergedValue(fieldName, change, selectionStart, selectionEnd))
        else keystrokeHere(fieldName, change, selectionStart, selectionEnd)
    }

    /** The keystroke that commits [value], without storing it. */
    private suspend fun commitKeystrokeHere(fieldName: String, value: String): KeystrokeResult {
        ensureEngine()
        val script = keystrokeScript(fieldName)
        if (script == null || !policy.enabled) return KeystrokeResult(true, value)
        val result = dispatch(
            script, "keystroke",
            mapOf(
                "name" to "Keystroke", "type" to "Field", "field" to fieldName,
                "value" to value, "change" to "", "willCommit" to true,
            ),
        )
        return KeystrokeResult(result.rc, if (result.rc) result.value else editingValue(fieldName))
    }

    private suspend fun keystrokeHere(fieldName: String, change: String, selectionStart: Int, selectionEnd: Int): KeystrokeResult {
        ensureEngine()
        val script = keystrokeScript(fieldName)
        return if (script == null || !policy.enabled) {
            KeystrokeResult(true, mergedValue(fieldName, change, selectionStart, selectionEnd))
        } else {
            val result = dispatch(
                script, "keystroke",
                mapOf(
                    "name" to "Keystroke", "type" to "Field", "field" to fieldName,
                    "value" to editingValue(fieldName), "change" to change,
                    "selStart" to selectionStart.toDouble(), "selEnd" to selectionEnd.toDouble(),
                    "willCommit" to false,
                ),
            )
            KeystrokeResult(result.rc, if (result.rc) mergedValue(fieldName, result.change, selectionStart, selectionEnd) else editingValue(fieldName))
        }
    }

    /**
     * Commits a value to a field the way a viewer does when the reader leaves it: the keystroke
     * script sees the whole value, then validate, then the value is stored, then every calculate
     * script runs in the form's own order, then the format scripts decide what is shown
     * (ISO 32000-1 §12.6.3 for the triggers and §12.7.2 for the calculation order).
     *
     * Returns false when a script refused the value, in which case nothing was stored.
     */
    public fun setFieldValue(fieldName: String, value: String): Boolean = onScriptThread { commitOnThread(fieldName, value) }

    private suspend fun commitOnThread(fieldName: String, value: String): Boolean {
        ensureEngine()
        val field = document.formField(fieldName) ?: return false
        if (field.type == PdfFormField.FieldType.Choice) {
            val selection = field.choiceSelectionForValue(value) ?: return false
            return commitChoiceOnThread(fieldName, selection)
        }
        if (!policy.enabled) {
            formState.setValue(fieldName, value)
            return true
        }
        // Each script gets the value that the one before it left in event.value, which it may rewrite (#1248).
        var candidate = value
        keystrokeScript(fieldName)?.let { script ->
            val result = dispatch(
                script, "keystroke",
                mapOf(
                    "name" to "Keystroke", "type" to "Field", "field" to fieldName,
                    "value" to value, "change" to "", "willCommit" to true,
                ),
            )
            if (!result.rc) return false
            candidate = result.value
        }
        candidate = validated(field, candidate) ?: return false
        formState.setValue(fieldName, candidate)
        calculateAfter(fieldName)
        formatAll()
        changedFields.clear()
        return true
    }

    /** [value] as the field's validate script leaves it, or null when the script refused it. */
    private suspend fun validated(field: PdfFormField, value: String): String? {
        val action = field.additionalActions?.validate as? PdfAction.JavaScript ?: return value
        val result = dispatch(
            action.script, "validate",
            mapOf("name" to "Validate", "type" to "Field", "field" to field.fullyQualifiedName, "value" to value),
        )
        return if (result.rc) result.value else null
    }

    private suspend fun commitChoiceOnThread(fieldName: String, selection: PdfChoiceSelection): Boolean {
        val field = document.formField(fieldName) ?: return false
        var candidate = field.validateChoiceSelection(selection) ?: return false
        if (formState.isReadOnly(fieldName) || formState.isHidden(fieldName)) return false
        val revision = formState.fieldRevision(fieldName)
        ensureEngine()
        if (policy.enabled) {
            keystrokeScript(fieldName)?.let { script ->
                val result = dispatch(
                    script, "choice commit",
                    mapOf(
                        "name" to "Keystroke", "type" to "Field", "field" to fieldName,
                        "value" to choiceEventValue(field, candidate, face = true),
                        "change" to "", "changeEx" to "", "willCommit" to true,
                    ),
                )
                if (!result.rc) return false
                candidate = choiceRewrite(field, candidate, result.value, face = true) ?: return false
            }
            (field.additionalActions?.validate as? PdfAction.JavaScript)?.let { action ->
                val result = dispatch(
                    action.script, "choice validate",
                    mapOf(
                        "name" to "Validate", "type" to "Field", "field" to fieldName,
                        "value" to choiceEventValue(field, candidate, face = field.isCombo),
                    ),
                )
                if (!result.rc) return false
                candidate = choiceRewrite(field, candidate, result.value, face = field.isCombo) ?: return false
            }
        }
        // A script, another edit or a visibility/read-only change invalidates this transaction.
        // The revision check and store share the state's lock, including the final flag check.
        if (!formState.setChoiceSelection(fieldName, candidate, revision)) return false
        if (policy.enabled) {
            calculateAfter(fieldName)
            formatAll(committed = fieldName)
            changedFields.clear()
        }
        return true
    }

    /** Adobe's event.value uses the combo face value and is empty for a multiple selection. */
    private fun choiceEventValue(field: PdfFormField, selection: PdfChoiceSelection, face: Boolean): String {
        val values = field.choiceValues(selection)
        if (values.size > 1) return ""
        if (!face) return values.singleOrNull().orEmpty()
        return selection.indices.singleOrNull()?.let { index -> field.choiceOptions.firstOrNull { it.index == index }?.label }
            ?: selection.freeText ?: selection.unresolvedValues.singleOrNull().orEmpty()
    }

    private fun choiceRewrite(field: PdfFormField, current: PdfChoiceSelection, value: String, face: Boolean): PdfChoiceSelection? {
        // Acrobat ignores event.value assignments for a list holding multiple selections.
        if (current.indices.size > 1 || value == choiceEventValue(field, current, face)) return current
        if (!face) return field.choiceSelectionForValue(value)
        field.choiceOptions.firstOrNull { it.label == value }?.let { return PdfChoiceSelection(listOf(it.index)) }
        return when {
            field.isEditableCombo -> PdfChoiceSelection(emptyList(), freeText = value)
            value.isEmpty() -> PdfChoiceSelection(emptyList())
            else -> null
        }
    }

    /**
     * Runs every calculate script, in the order of the form's `/CO` array (ISO 32000-1 §12.7.2).
     * A form with no order runs them in the order its fields appear. Then each field whose value
     * changed gets its shown text from its format script (#1269).
     */
    public fun runCalculations(): Unit = onScriptThread {
        ensureEngine()
        if (policy.enabled) recalculate(listOf(null))
    }

    /** `this.calculateNow()`: a round that the field whose script asked for it started (#1254). */
    private fun calculateForScript() {
        // Inside a round this does nothing (#962).
        if (calculating) return
        // The call comes from a script, inside its run, so nothing here may pause. The format
        // scripts run once the call that ran the script ends.
        host.sourceRead = false
        runNow { withPausing(false) { calculateAll(source = eventField) } }
        // A script that asks for the source has yet to hear of the fields that this one set.
        if (!host.sourceRead) changedFields.clear()
    }

    /** The field whose script runs now, or null outside a field's script. */
    private var eventField: String? = null

    /** True while a calculation round runs, so a calculateNow inside it does nothing (#962). */
    private var calculating = false

    /** Whether the document's scripts leave calculations on: `this.calculate` and `app.calculate` (#781). */
    private suspend fun calculationsOn(): Boolean = evaluate("__kiteCalculateOn()", "calculate-flag") != "false"

    /** The calculations after a commit of [fieldName], and of the fields that its scripts set before. */
    private suspend fun calculateAfter(fieldName: String) {
        noteChange(fieldName)
        calculateFor(changedFields)
    }

    /** Runs every calculate script once. [source] is the field that started the round, `event.source` in them (#1254). */
    private suspend fun calculateAll(source: String? = null) {
        // A calculate script that calls calculateNow() started a round inside the running one, and
        // two such fields branched at every level. PDFium and pdf.js ignore such a call, and so does
        // this (CPDFSDK_InteractiveForm::OnCalculate's busy flag, pdf.js's #isCalculating).
        if (calculating) return
        calculating = true
        unformatted = true
        try {
            calculateRound(source)
        } finally {
            calculating = false
        }
    }

    private suspend fun calculateRound(source: String?) {
        for (name in calculationOrder()) {
            val field = document.formField(name) ?: continue
            val action = field.additionalActions?.calculate as? PdfAction.JavaScript ?: continue
            // A script that set this.calculate or app.calculate to false stops the round, even midway (#781).
            if (!calculationsOn()) return
            val before = formState.choiceSelection(name)?.let { choiceEventValue(field, it, face = false) } ?: formState.value(name).orEmpty()
            val result = dispatch(
                action.script, "calculate",
                mapOf("name" to "Calculate", "type" to "Field", "field" to name, "source" to (source ?: name), "value" to before),
            )
            if (!result.rc || formState.choiceSelection(name)?.indices.orEmpty().size > 1) continue
            // A new value goes through the validate script before it is stored, as in PDFium and pdf.js (#1243).
            val value = if (result.value == before) before else validated(field, result.value) ?: continue
            formState.setValue(name, value)
        }
    }

    /**
     * The text a field shows, after its format script has had it. The stored value does not
     * change: a formatted total still calculates as a number.
     */
    public fun formattedValue(fieldName: String): String = onScriptThread { formatOnThread(fieldName) }

    private suspend fun formatOnThread(fieldName: String): String {
        ensureEngine()
        val field = document.formField(fieldName)
        val stored = if (field != null) formState.choiceSelection(fieldName)?.let { choiceEventValue(field, it, face = field.isCombo) }
            ?: formState.value(fieldName).orEmpty() else ""
        if (!policy.enabled) return stored
        val action = field?.additionalActions?.format as? PdfAction.JavaScript ?: return stored
        val result = dispatch(
            action.script, "format",
            mapOf("name" to "Format", "type" to "Field", "field" to fieldName, "value" to stored),
        )
        if (formState.choiceSelection(fieldName)?.indices.orEmpty().size > 1) return stored
        return if (result.rc) result.value else stored
    }

    /** Runs a widget's mouse down script, which is how an on-screen button reports a press. */
    override suspend fun mouseDown(fieldName: String): Unit = widgetEvent(fieldName, "MouseDown") { it.mouseDown }

    /** Runs a widget's mouse up script, which is how an on-screen button reports a release. */
    override suspend fun mouseUp(fieldName: String): Unit = widgetEvent(fieldName, "MouseUp") { it.mouseUp }

    /**
     * Runs a widget's focus script. The field then shows its value as it is, not its formatted text,
     * because the reader edits the value (#758).
     */
    override suspend fun focus(fieldName: String): Unit =
        widgetEvent(fieldName, "Focus", then = { showRaw(fieldName) }) { it.focus }

    /**
     * Runs a widget's blur script, which a viewer fires when the field loses the caret. The field then
     * shows its formatted text again, even when the reader changed nothing (#758).
     */
    override suspend fun blur(fieldName: String): Unit =
        widgetEvent(fieldName, "Blur", then = { showFormatted(fieldName) }) { it.blur }

    /** Runs the mouse down script of one widget of the field, such as one button of a radio group. */
    override suspend fun mouseDown(fieldName: String, widgetIndex: Int): Unit = widgetEvent(fieldName, "MouseDown", widgetIndex) { it.mouseDown }

    /** Runs the mouse up script of one widget of the field. */
    override suspend fun mouseUp(fieldName: String, widgetIndex: Int): Unit = widgetEvent(fieldName, "MouseUp", widgetIndex) { it.mouseUp }

    /** Runs the focus script of one widget of the field. */
    override suspend fun focus(fieldName: String, widgetIndex: Int): Unit =
        widgetEvent(fieldName, "Focus", widgetIndex, then = { showRaw(fieldName) }) { it.focus }

    /** Runs the blur script of one widget of the field. */
    override suspend fun blur(fieldName: String, widgetIndex: Int): Unit =
        widgetEvent(fieldName, "Blur", widgetIndex, then = { showFormatted(fieldName) }) { it.blur }

    /** The field has the caret now, and shows its value as it is. */
    private fun showRaw(fieldName: String) {
        focusedField = fieldName
        formState.setFormattedValue(fieldName, null)
    }

    /** The field lost the caret, and shows its formatted text again. */
    private suspend fun showFormatted(fieldName: String) {
        if (focusedField == fieldName) focusedField = null
        storeFormatted(fieldName)
    }

    /**
     * Performs one action of a widget's `/A` chain. A script runs as the field's mouse up event,
     * which is where Acrobat keeps a button's mouse up script. A form reset is followed by a
     * calculation round, as MuPDF does after one, and a hide action changes the form's visibility.
     */
    override suspend fun runWidgetAction(fieldName: String, action: PdfAction): Boolean = when (action) {
        is PdfAction.JavaScript -> {
            pausingCall {
                ensureEngine()
                if (policy.enabled) fieldEvent(fieldName, "MouseUp", action)
            }
            true
        }
        is PdfAction.ResetForm, is PdfAction.Unknown -> pausingCall {
            ensureEngine()
            performOnForm(action, source = fieldName)
        }
        else -> false
    }

    /** Runs one trigger of a field: of widget [widgetIndex] when given, else of its first widget. */
    private suspend fun widgetEvent(
        fieldName: String,
        eventName: String,
        widgetIndex: Int? = null,
        then: suspend () -> Unit = {},
        select: (io.github.yuroyami.kitepdf.PdfWidgetActions) -> PdfAction?,
    ): Unit = pausingCall {
        ensureEngine()
        val field = if (policy.enabled) document.formField(fieldName) else null
        val actions = if (widgetIndex == null) field?.additionalActions else field?.widgets?.getOrNull(widgetIndex)?.additionalActions
        perform(actions?.let(select)) { fieldEvent(fieldName, eventName, it) }
        then()
    }

    /** Runs [action] as the [eventName] event of the field. Call it on the script thread. */
    private suspend fun fieldEvent(fieldName: String, eventName: String, action: PdfAction.JavaScript) {
        dispatch(
            action.script, eventName.lowercase(),
            mapOf(
                "name" to eventName, "type" to "Field", "field" to fieldName,
                "value" to (formState.value(fieldName) ?: ""),
            ),
        )
    }

    /* ─── timers ────────────────────────────────────────────────────────── */

    /**
     * Runs the timers a script set with `app.setInterval` or `app.setTimeOut` that are due, and
     * returns how long to wait before the next one, or null when none is waiting.
     *
     * The timers run on the runner's clock, the one the budgets use, and [nowMillis] is not
     * read: a timer fires after its delay, counted from the moment a script set it, whatever time
     * base the caller pumps with (#367). Nothing runs on its own: a document cannot take the
     * thread from the host.
     */
    override suspend fun pumpTimers(nowMillis: Long): Long? = pausingCall {
        if (!started || !policy.enabled) return@pausingCall null
        // One pump has a slice of time, and runs each timer at most once; the timers it does not
        // reach stay due, in order, for the next pump, so a document cannot hold the thread (#959).
        val sliceStart = now()
        val ran = HashSet<Int>()
        while (now() - sliceStart < PUMP_SLICE_MILLIS) {
            val code = host.takeDue(now(), ran) ?: break
            evaluate(code, "timer")
        }
        host.nextTimerDue()?.let { next -> (next - now()).coerceAtLeast(0) }
    }

    /** Reports each timer a script sets or clears, from the script thread (#368). */
    override fun onTimersChanged(listener: () -> Unit): () -> Unit {
        timerLock.withLock { timerListeners += listener }
        return { timerLock.withLock { timerListeners -= listener } }
    }

    /** True when a script is waiting on a timer, so a viewer knows to keep pumping. */
    override val hasTimers: Boolean get() = host.hasTimers

    /* ─── the engine ────────────────────────────────────────────────────── */

    private suspend fun dispatch(script: String, name: String, info: Map<String, Any?>): PdfScriptHost.EventResult {
        // An event that never reaches its script, as when the engine would not open, changes nothing.
        val unchanged = PdfScriptHost.EventResult(rc = true, value = info["value"] as? String ?: "", change = info["change"] as? String ?: "")
        val engine = openEngine ?: return unchanged
        try {
            engine.defineValue("__kiteEventInfo", info)
        } catch (e: KiteScriptException) {
            recordFailure(e)
            return unchanged
        }
        // The script runs as a function body, which is where a field's script lives in Acrobat,
        // so its own `var` declarations stay out of the global scope.
        // A script that does not compile, or that the engine stops, never reports, so the event
        // answers with its own values, not with what the event before it left (#751).
        host.expectEvent(unchanged)
        val outer = eventField
        eventField = info["field"] as? String
        try {
            evaluate("__kiteEvent(__kiteEventInfo, function () {\n$script\n})", name)
        } finally {
            eventField = outer
        }
        return host.lastEventResult
    }

    private suspend fun evaluate(source: String, name: String): String? {
        if (!ensureEngine()) return null
        if (!policy.enabled) return null
        val engine = openEngine ?: return null
        // Only the outermost evaluation starts the clocks: a nested one, as a calculateNow inside a
        // calculate script, restarted the deadline of the event around it, so the budget never fired
        // (#962). The document's clock is apart from the event's, which a grant moves (#961).
        val outermost = evaluationDepth == 0
        if (outermost) {
            eventStartedAt = now()
            documentEventStartedAt = eventStartedAt
        }
        evaluationDepth++
        return try {
            if (pausing) {
                pausedRuns++
                try {
                    engine.evaluatePausing(source, name)
                } finally {
                    pausedRuns--
                }
            } else {
                engine.evaluate(source, name)
            }
        } catch (e: KiteScriptException) {
            recordFailure(e)
            null
        } finally {
            evaluationDepth--
            // A promise that a script rejected and that nothing handles, as that of an async function that failed (#1267).
            if (outermost) for (error in engine.takeRejections()) {
                val text = if (error.name.isEmpty()) error.message else "${error.name}: ${error.message}"
                recordFailure(KiteScriptException("unhandled rejection: $text", null, error))
            }
            if (outermost) documentSpent += (now() - documentEventStartedAt).coerceAtLeast(0)
        }
    }

    /** How many evaluations that may pause are running, during which a blocking call refuses (#879). */
    @kotlin.concurrent.Volatile
    private var pausedRuns = 0

    /** How many evaluations are running, one inside another (#962). */
    private var evaluationDepth = 0

    /** When the running outermost event started, for the document's budget, which no grant moves (#961). */
    private var documentEventStartedAt: Long = 0

    /** Runs [block], a wait for the reader, and moves the event's clocks on by the time it took (#872). */
    private fun <T> waiting(block: () -> T): T {
        val started = now()
        try {
            return block()
        } finally {
            val waited = (now() - started).coerceAtLeast(0)
            eventStartedAt += waited
            documentEventStartedAt += waited
        }
    }

    /** True while [ensureEngine] loads the Acrobat API, which no budget counts (#869). */
    private var settingUp = false

    /** The suspending call the script thread runs now, whose caller's cancellation stops its script (#865). */
    @kotlin.concurrent.Volatile
    private var currentToken: CallToken? = null

    /**
     * True when this event, or the whole document, has used the time the policy allows.
     *
     * The clock is only read when there is a budget to compare it against. A policy with no
     * budget is asked this many times a second and would otherwise read the clock each time for
     * an answer that is always the same. It also keeps the clock out of the engine's own speed: a
     * test that fixes the clock so its run is repeatable would otherwise see it move faster the
     * more instructions the engine ran.
     */
    private fun deadlinePassed(): Boolean {
        // The close script has the time that a close waits, whatever the policy's budget (#1252).
        if (closing) return !settingUp && now() - eventStartedAt > CLOSE_WAIT_MILLIS
        // A runner that is closing stops the script it runs at the next check (#365).
        if (closed) return true
        // The set-up is the library's own work, which the next call needs whoever asked for it first (#1244).
        if (settingUp) return false
        // The cancellation of the call's caller stops its script too (#865).
        if (currentToken?.cancelled == true) return true
        if (policy.budgetMillis <= 0 && policy.documentBudgetMillis <= 0) return false
        var now = now()
        if (policy.budgetMillis > 0 && now - eventStartedAt > policy.budgetMillis) {
            val ask = policy.onStillRunning ?: return true
            val elapsed = now - eventStartedAt
            // The time the reader takes to answer is no script time, and the new budget starts at the answer (#1273).
            if (!waiting { ask(elapsed) }) return true
            now = now()
            eventStartedAt = now
        }
        // The running event counts too, so an event that never ends stops once the document's time
        // is used (#961).
        val running = if (evaluationDepth > 0) (now - documentEventStartedAt).coerceAtLeast(0) else 0
        if (policy.documentBudgetMillis > 0 && documentSpent + running > policy.documentBudgetMillis) return true
        return false
    }

    /** The order the form asks for its calculations, its `/CO` array, or the field order. */
    @OptIn(io.github.yuroyami.kitepdf.core.KiteRawApi::class)
    private fun calculationOrder(): List<String> {
        // A /CO that points at a missing object reads as absent, and the field order applies (#441).
        val order = try {
            document.catalog.getDict("AcroForm", document)?.get("CO")?.resolve(document) as? PdfArray
        } catch (_: io.github.yuroyami.kitepdf.core.PdfFormatException) {
            null
        }
        if (order == null || order.isEmpty()) {
            return document.formFields.filter { it.additionalActions?.calculate != null }.map { it.fullyQualifiedName }
        }
        // /CO holds references to the field dictionaries, so the fields are matched by reference.
        val byReference = document.formFields.associateBy { it.fieldReference }
        val names = ArrayList<String>()
        for (entry in order) {
            val reference = entry as? PdfReference ?: continue
            byReference[reference]?.let { names.add(it.fullyQualifiedName) }
        }
        return names
    }

    /**
     * Runs the format script of each field whose shown text is out of date, and keeps the text, which
     * the page draws in place of the value (ISO 32000-1, 12.6.3, Table 196; #758). A field whose value
     * did not change keeps the text it had, so a commit does not run every format script of the form.
     * A choice field keeps no shown text; its script runs only when [committed] is that field. With
     * [skipFocused], the field that has the caret keeps showing its raw value.
     */
    private suspend fun formatAll(committed: String? = null, skipFocused: Boolean = false) {
        unformatted = false
        for (field in document.formFields) {
            if (field.additionalActions?.format == null) continue
            val name = field.fullyQualifiedName
            if (skipFocused && name == focusedField) continue
            if (field.type == PdfFormField.FieldType.Choice) {
                if (name == committed) formatOnThread(name)
                continue
            }
            if (formState.formattedValue(name) == null) storeFormatted(name)
        }
    }

    /** Formats one text field and keeps the result as what it shows. */
    private suspend fun storeFormatted(fieldName: String) {
        val field = document.formField(fieldName) ?: return
        if (field.type == PdfFormField.FieldType.Choice || field.additionalActions?.format == null) return
        val text = formatOnThread(fieldName)
        // Only a script that ran can stand in for the value.
        if (policy.enabled) formState.setFormattedValue(fieldName, text)
    }

    private fun keystrokeScript(fieldName: String): String? =
        (document.formField(fieldName)?.additionalActions?.keystroke as? PdfAction.JavaScript)?.script

    private fun mergedValue(fieldName: String, change: String, start: Int, end: Int): String {
        val current = editingValue(fieldName)
        val from = start.coerceIn(0, current.length)
        val to = end.coerceIn(from, current.length)
        return current.substring(0, from) + change + current.substring(to)
    }

    private fun editingValue(fieldName: String): String {
        val field = document.formField(fieldName)
        if (field?.isEditableCombo == true) {
            formState.choiceSelection(fieldName)?.let { return choiceEventValue(field, it, face = true) }
        }
        return formState.value(fieldName).orEmpty()
    }

    /**
     * Marks the runner closed and closes its engine. It returns at once while a call of the runner
     * is running, also from inside one of its callbacks: the running script stops at its next
     * check, and the engine closes when the last call ends (#858, #862). Safe from any thread and
     * from two at once, and it never throws (#860).
     *
     * The close script of a document whose open event ran runs first, for at most a second (#1252).
     * Its dialogs are not shown, because the thread that closes the runner may be the one that shows
     * them: for a close script that asks the reader something, call [runDocumentEvent] with
     * [PdfDocumentEvent.WillClose] before this.
     */
    override fun close() {
        if (!closeLock.withLock { if (closed) false else { closed = true; true } }) return
        if (busy > 0) return
        closeOnce()
    }

    private val closeLock = io.github.yuroyami.kitepdf.core.KiteLock()
    private var engineClosed = false

    /** Runs [closeHere] once, whichever of [close] and the last call gets here first. */
    private fun closeOnce() {
        if (!closeLock.withLock { if (engineClosed) false else { engineClosed = true; true } }) return
        runCatching { closeHere() }
    }

    private fun closeHere() {
        // Nothing to close when no script ever ran, because no engine was ever opened.
        if (engineSource != null || !scriptThread.isInitialized()) {
            runCatching { closeEventHere() }
            openEngine?.close()
            return
        }
        val thread = scriptThread.value
        try {
            // A script that never reaches its interrupt check, such as one long built-in call, holds
            // the thread: the engine then closes when it returns, and this caller does not wait for
            // it past CLOSE_WAIT_MILLIS, so a host closing on its main thread does not freeze (#996).
            // A call that is running may wait in a host callback for the very thread that closes, such
            // as an alert's dialog on the UI thread, so a close then waits for nothing (#862).
            thread.callWithin(if (busy > 0) 0L else CLOSE_WAIT_MILLIS) {
                try {
                    runCatching { closeEventHere() }
                    openEngine?.close()
                } finally {
                    openEngine = null
                    thread.leave(engineUser)
                }
            }
        } finally {
            thread.close()
        }
    }
}

/**
 * A moment of a document's own life that it can have a script for (ISO 32000-1, 12.6.3, Table 197).
 * [PdfScriptRunner.runDocumentEvent] runs the script. The names are the ones Acrobat gives `event.name`.
 */
public enum class PdfDocumentEvent {
    /** The document is about to be saved, `/WS`. */
    WillSave,

    /** The document was saved, `/DS`. */
    DidSave,

    /** The document is about to be printed, `/WP`. */
    WillPrint,

    /** The document was printed, `/DP`. */
    DidPrint,

    /** The document is about to close, `/WC`. */
    WillClose,
}

/** What a blocking method of a runner says when it is called while a script is paused (#879). */
internal const val PAUSED_MESSAGE = "a script is paused; call the suspend method or wait for it"

/** How long close() waits for a running script to let the engine close, before it leaves the close queued (#996). */
internal const val CLOSE_WAIT_MILLIS = 1_000L

/** How many failures a PDF runner keeps, as the EPUB session does (#960). */
private const val MAX_FAILURES = 100

/** How many characters of a failure's message a runner keeps (#960). */
private const val MAX_FAILURE_MESSAGE = 2000

/** How long one pump of the timers may run before it leaves the rest for the next pump (#959). */
private const val PUMP_SLICE_MILLIS = 50L
