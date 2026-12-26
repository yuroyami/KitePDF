package io.github.yuroyami.kitepdf.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.withFrameMillis
import io.github.yuroyami.kitepdf.PdfAction
import io.github.yuroyami.kitepdf.PdfAnnotation
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfChoiceSelection
import io.github.yuroyami.kitepdf.PdfFieldText
import io.github.yuroyami.kitepdf.PdfFormField
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfScriptHandler
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.floor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import io.github.yuroyami.kitepdf.core.KiteScriptHandler
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The form layer: the widgets of a page, drawn over the page itself and redrawn on their own.
 *
 * A page is rasterized once and kept. A form changes far more often than that: a reader types,
 * and a script may write a field twenty times a second. Rasterizing the page again for each of
 * those would cost a page render per field write, so the page is drawn without its widgets and
 * this layer paints them on top, from the live values in [PdfScriptHandler.formState].
 *
 * Without a handler the layer draws nothing and the page keeps its widgets, so a viewer that runs
 * no scripts behaves exactly as before.
 */
internal fun Modifier.kiteFormLayer(
    page: KitePage,
    scripts: PdfScriptHandler?,
    textMeasurer: TextMeasurer,
    hairlineWidthPx: Float,
    /** Read by the caller so a change repaints this layer and nothing else. */
    @Suppress("UNUSED_PARAMETER") revision: Int,
    /** Remembered per page by the caller: a widget layer that failed once stays off (#333). */
    failure: DrawFailure = DrawFailure(),
    /**
     * The reader theme of the page under the widgets, so a field is not painted in the file's own
     * colours over a dark page (#419). The canvas decorator is page paint only and stays out.
     */
    theme: io.github.yuroyami.kitepdf.core.render.ReaderTheme? = null,
    /**
     * Remembered per page by the caller: the watch on the fonts of the field text of the last draw,
     * kept so that its paragraphs live as long as the page (#595).
     */
    fonts: Array<HostFontWatch?> = arrayOfNulls(1),
    /** False to draw field text through Compose's text, as a browser does. See [KiteDocViewState.hostTextOffMain]. */
    hostLines: Boolean = hostTextAnyThread,
    /** The text field of this page that has the caret, read in the draw (#1305). */
    edited: () -> PdfFieldText? = { null },
): Modifier {
    if (scripts == null || page !is PdfPage) return this
    return drawWithContent {
        drawContent()
        val width = page.displayWidth
        if (width <= 0.0 || size.width <= 0f) return@drawWithContent
        val scale = size.width / width
        if (!scale.isFinite() || scale <= 0.0) return@drawWithContent
        val deviceCtm = KiteMatrix.scaling(scale, scale).concat(page.displayToDeviceBase())
        // Inside this scene's draw pass, as a Vectorized page draws, so field text draws here (#464).
        val base = ComposeCanvas(
            this, textMeasurer, hairlineWidthPx, skipSystemFontText = false, magnification = 1f, inSceneDrawPass = true,
            hostLines = hostLines,
        )
        val canvas = theme?.wrap(base) ?: base
        failure.guard("form layer") {
            val field = edited()
            page.renderAnnotationsTo(canvas, deviceCtm, scripts.formState) {
                it.subtype == PdfAnnotation.Subtype.Widget && it !== field?.annotation
            }
            field?.renderTo(canvas, deviceCtm)
            // Read in the draw, so a font that lands for characters drawn as boxes draws the fields again (#595).
            fonts[0] = base.hostFontWatch()?.takeUnless { it.stale }
        }
    }
}

/**
 * The caret and the selection of the text field that has the caret, over the form layer (#1305). It
 * is a layer of its own, so a caret that blinks does not draw the widgets of the page again.
 */
internal fun Modifier.kiteCaretLayer(
    page: PdfPage,
    /** The wash over the letters that are selected. */
    selectionColor: Color,
    theme: io.github.yuroyami.kitepdf.core.render.ReaderTheme?,
    failure: DrawFailure,
    /** The text field of this page that has the caret, read in the draw. */
    edited: () -> EditedField?,
): Modifier = graphicsLayer().drawBehind {
    val scale = size.width / page.displayWidth
    if (!scale.isFinite() || scale <= 0.0) return@drawBehind
    failure.guard("caret") {
        val field = edited() ?: return@drawBehind
        for (box in field.text.boxesOf(field.selection.min, field.selection.max)) {
            val area = displayRectOf(page, box)
            drawRect(selectionColor, area.topLeft * scale.toFloat(), area.size * scale.toFloat())
        }
        if (field.caretShown) {
            val color = theme?.mapColor?.invoke(field.text.color) ?: field.text.color
            drawCaret(displayRectOf(page, field.text.caretAt(field.selection.end)), scale, 1.dp.toPx(), color)
        }
    }
}

/** What the caret layer draws of the text field with the caret: where its letters are, and what is selected in it. */
internal class EditedField(val text: PdfFieldText, val selection: TextRange, val caretShown: Boolean)

/** Draws the caret of a text field, [width] pixels wide, along [line] of the page's display space, in the colour of the text. */
private fun DrawScope.drawCaret(line: Rect, scale: Double, width: Float, color: RgbColor) {
    val thick = width.coerceAtLeast(1f)
    val shown = Rect(line.topLeft * scale.toFloat(), line.size * scale.toFloat())
    // The line is upright, or lies flat in a field that is turned by 90 degrees.
    val flat = shown.width > shown.height
    drawRect(
        Color(color.r.toFloat(), color.g.toFloat(), color.b.toFloat()),
        if (flat) Offset(shown.left, shown.center.y - thick / 2f) else Offset(shown.center.x - thick / 2f, shown.top),
        if (flat) Size(shown.width, thick) else Size(thick, shown.height),
    )
}

/**
 * Runs the timers a script set, on a frame, for as long as one is waiting.
 *
 * Nothing in a document runs on its own: a script asks for a timer and the viewer decides when to
 * call it, which is what keeps a document from taking the thread. A frame is the right moment,
 * because what a timer does is almost always change what the page shows.
 *
 * With no timer waiting, the pump sleeps and asks for no frame, so a form that is only shown lets
 * the device rest (#368). It wakes when a script sets a timer: the handler reports it through
 * [PdfScriptHandler.onTimersChanged], and the viewer checks after each call it makes itself.
 * Between two timers it sleeps until the next one is due.
 */
@Composable
internal fun KiteScriptTimers(state: KiteDocViewState, scripts: PdfScriptHandler?, lane: CoroutineDispatcher) {
    if (scripts == null) return
    LaunchedEffect(state, scripts, lane) {
        pumpScriptTimers(
            lane, scripts::hasTimers, scripts::pumpTimers, scripts::onTimersChanged,
            wakeAt = { state.timerWake = it }, wakesAt = { state.timerWake === it },
        )
    }
}

/** [KiteScriptTimers] for the scripts of an EPUB, which a book's own handler runs (#41). */
@Composable
internal fun KiteEpubScriptTimers(state: KiteDocViewState, scripts: KiteScriptHandler?, lane: CoroutineDispatcher) {
    if (scripts == null) return
    LaunchedEffect(state, scripts, lane) {
        pumpScriptTimers(
            lane, scripts::hasTimers, scripts::pumpTimers, scripts::onTimersChanged,
            wakeAt = { state.epubTimerWake = it }, wakesAt = { state.epubTimerWake === it },
        )
    }
}

/**
 * The pump of [KiteScriptTimers]: while a timer waits, a frame, then the due timers on [lane],
 * then a sleep until the next one is due. The channel it sleeps on goes to [wakeAt], so a call
 * the viewer makes itself can wake it.
 */
private suspend fun pumpScriptTimers(
    lane: CoroutineDispatcher,
    hasTimers: () -> Boolean,
    pump: suspend (Long) -> Long?,
    onTimersChanged: (() -> Unit) -> () -> Unit,
    wakeAt: (SendChannel<Unit>?) -> Unit,
    wakesAt: (SendChannel<Unit>) -> Boolean,
) {
    val wake = Channel<Unit>(Channel.CONFLATED)
    wakeAt(wake)
    val stop = scriptCall("onTimersChanged", {}) { onTimersChanged { wake.trySend(Unit) } }
    try {
        while (true) {
            if (!scriptCall("hasTimers", false) { hasTimers() }) {
                wake.receive()
                continue
            }
            val frameTime = withFrameMillis { it }
            val wait = withContext(lane) { scriptCall("pumpTimers", null) { pump(frameTime) } }
            // Sleep until the next timer is due, less the frame the next round waits for,
            // unless a script sets a sooner one in the meantime.
            if (wait != null && wait > FRAME_MILLIS) {
                withTimeoutOrNull(wait - FRAME_MILLIS) { wake.receive() }
            }
        }
    } finally {
        stop()
        if (wakesAt(wake)) wakeAt(null)
    }
}

/** About one frame at 60 frames a second. */
private const val FRAME_MILLIS = 16L

/**
 * Keeps [KiteDocViewState.formRevision] in step with the form, whoever changed it: a tap, a
 * script, a timer or the host. A change can come from any thread, and it is published on the
 * composition's thread, the one that reads it (#357, #364).
 */
@Composable
internal fun KiteFormRevision(state: KiteDocViewState, scripts: PdfScriptHandler?) {
    LaunchedEffect(state, scripts) {
        val form = scripts?.formState ?: return@LaunchedEffect
        val changed = Channel<Unit>(Channel.CONFLATED)
        val stop = form.onChange { changed.trySend(Unit) }
        try {
            state.formRevision = form.revision
            for (signal in changed) {
                // A change on the script thread resumes this loop there (#443).
                backOnComposeThread()
                state.formRevision = form.revision
            }
        } finally {
            stop()
        }
    }
}

/**
 * The field a tap landed on, and what a viewer does with it.
 *
 * A widget is a target like a link: a push button runs its press and release scripts, a check box
 * or a radio button changes the form's value and then runs its release script, and a text field
 * takes the caret (ISO 32000-1, 12.6.3, Table 194). A widget with its own action performs that
 * action on release instead of its release script (#361).
 *
 * The scripts run on the script thread in the order of the taps. An action that moves the viewer
 * comes back to [scope]'s thread, and one that leaves the document goes to [onLinkTap].
 */
internal fun handleWidgetTap(
    state: KiteDocViewState,
    scripts: PdfScriptHandler?,
    offset: Offset,
    scope: CoroutineScope,
    onLinkTap: ((KiteLinkAction) -> Boolean)? = null,
): Boolean {
    if (scripts == null) return false
    val lane = state.scriptLane ?: return false
    val hit = state.hitTest(offset) ?: return false
    val page = state.pageAt(hit.pageIndex) as? PdfPage ?: return false
    // The widget under the finger, by its reference and with the live visibility (#359, #360).
    val target = try {
        page.widgetAt(hit.x, hit.y, scripts.formState)
    } catch (failure: Throwable) {
        // A page whose fields cannot be read acts as a page without fields (#334).
        io.github.yuroyami.kitepdf.core.kiteWarn { "tap: the fields of a page cannot be read: ${failure.message}" }
        null
    } ?: return false
    val field = target.field
    val name = field.fullyQualifiedName
    if (scripts.formState.isReadOnly(name)) return true
    // The field that had the caret commits first, so this widget's scripts read the totals
    // that commit computes (#363).
    if (state.focusedField != name) state.blurFocusedField()
    val document = state.document as? PdfDocument
    // What the widget does on release, and what its /Next entry chains after it (#361).
    val actions = target.widget.action?.let { action -> document?.let { action.withNext(it) } ?: listOf(action) }.orEmpty()
    // Where the widget sits, in display space, for an action that goes to the host.
    val box = page.pageToDisplay(target.widget.rect ?: io.github.yuroyami.kitepdf.core.KiteRectangle(hit.x, hit.y, hit.x, hit.y))
    // The scripts of a widget may take a while, so they go to the script thread.
    val viewer = scope.coroutineContext[ContinuationInterceptor] ?: EmptyCoroutineContext
    // Each call is guarded, so a handler that fails is logged and the next call still runs (#365).
    scope.launch(lane) {
        scriptCall("mouseDown", Unit) { scripts.mouseDown(name, target.widgetIndex) }
        scriptCall("toggle", Unit) { toggleIfButton(scripts, field, target.widget) }
        // A widget's own action takes the place of its release script (ISO 32000-1, Table 194).
        if (actions.isEmpty()) scriptCall("mouseUp", Unit) { scripts.mouseUp(name, target.widgetIndex) }
        for (action in actions) {
            if (!scriptCall("runWidgetAction", true) { scripts.runWidgetAction(name, action) }) {
                withContext(viewer) {
                    // A viewer dispatcher that never dispatches leaves this on the script thread (#443).
                    backOnComposeThread()
                    performInViewer(state, document, onLinkTap, action, hit.pageIndex, box)
                }
            }
        }
        state.scriptsRan()
    }
    val inputBox = target.widget.rect?.let { KiteDocViewState.WidgetBox(hit.pageIndex, displayRectOf(page, it)) }
    when (field.type) {
        // The insertion point goes to the letter under the finger, also in the field that has the caret (#1305).
        PdfFormField.FieldType.Text -> {
            state.focusField(name, target.widgetIndex, inputBox)
            state.moveCaretTo(page, hit.pageIndex, hit.x, hit.y)
        }
        // A choice opens its own control. Only Combo + Edit takes the text keyboard
        // (ISO 32000-1, 12.7.4.4, Table 229).
        PdfFormField.FieldType.Choice -> {
            state.openChoice(name, target.widgetIndex, inputBox)
            if (!field.isCombo) {
                val rect = target.widget.rect?.normalized()
                // The rows run down the widget, which on a turned page is not down the page unless it turned too.
                val upright = page.annotations.any { it.isNoRotate && page.annotationArea(it) == target.widget.rect }
                val height = if (upright) inputBox?.rect?.height?.toDouble() ?: 0.0 else rect?.height ?: 0.0
                val down = if (upright) page.pageToDisplay(io.github.yuroyami.kitepdf.core.KiteRectangle(hit.x, hit.y, hit.x, hit.y)).bottom - (inputBox?.rect?.top ?: 0f) else (rect?.top ?: 0.0) - hit.y
                val chosen = state.choiceDraft ?: PdfChoiceSelection(emptyList())
                val padding = field.choiceContentPadding(target.widgetIndex)
                val visible = ((height - padding * 2) / field.choiceRowHeight).toInt().coerceAtLeast(1)
                val first = field.choiceOptions.indexOfFirst { it.index == field.choiceTopIndexFor(chosen, visible) }.coerceAtLeast(0)
                val row = rect?.takeIf { down >= padding && down <= height - padding }?.let { floor((down - padding) / field.choiceRowHeight).toInt() }
                val option = row?.takeIf { it >= 0 && it <= visible }?.let { field.choiceOptions.getOrNull(first + it) }
                if (option != null) {
                    val indices = if (field.isMultiSelect) {
                        if (option.index in chosen.indices) chosen.indices - option.index else (chosen.indices + option.index).sorted()
                    } else listOf(option.index)
                    if (indices != chosen.indices) state.chooseChoice(PdfChoiceSelection(indices), field.commitOnSelectionChange)
                }
            }
        }
        else -> state.blurFocusedField()
    }
    return true
}

/** [rect], in [page]'s own space, as a rectangle in its display space: y down, from the page's top-left. */
private fun displayRectOf(page: KitePage, rect: io.github.yuroyami.kitepdf.core.KiteRectangle): Rect {
    val toDisplay = page.displayToDeviceBase()
    val corners = listOf(
        toDisplay.transformPoint(rect.left, rect.bottom),
        toDisplay.transformPoint(rect.right, rect.top),
        toDisplay.transformPoint(rect.left, rect.top),
        toDisplay.transformPoint(rect.right, rect.bottom),
    )
    return Rect(
        corners.minOf { it.first }.toFloat(),
        corners.minOf { it.second }.toFloat(),
        corners.maxOf { it.first }.toFloat(),
        corners.maxOf { it.second }.toFloat(),
    )
}

/**
 * Performs a widget action that moves the viewer: a go-to in this document or a page-turn named
 * action. Any other action, such as a link, a submit or a print, goes to the host's [onLinkTap],
 * with the widget's page and its [box] in display space.
 */
private suspend fun performInViewer(
    state: KiteDocViewState,
    document: PdfDocument?,
    onLinkTap: ((KiteLinkAction) -> Boolean)?,
    action: PdfAction,
    pageIndex: Int,
    box: io.github.yuroyami.kitepdf.core.KiteRectangle,
) {
    fun toHost() {
        val link = KiteLinkAction.Pdf(action, pageIndex, box, target = null)
        if (onLinkTap?.invoke(link) != true) state.offerExternalLink(link.uri)
    }
    when (action) {
        is PdfAction.GoTo -> {
            val page = document?.resolveDestination(action.destination)?.pageIndex
            if (page != null) state.animateScrollToPage(page) else toHost()
        }
        is PdfAction.Named -> if (action.name.turnsPage()) state.turnPage(action.name) else toHost()
        else -> toHost()
    }
}

/** True for the named actions that turn the page: next, previous, first and last (ISO 32000-1, Table 212). */
internal fun PdfAction.NamedActionType.turnsPage(): Boolean =
    this == PdfAction.NamedActionType.NextPage || this == PdfAction.NamedActionType.PrevPage ||
        this == PdfAction.NamedActionType.FirstPage || this == PdfAction.NamedActionType.LastPage

/** Turns the page as the named action [name] asks. Does nothing for a name that is not a page turn. */
internal suspend fun KiteDocViewState.turnPage(name: PdfAction.NamedActionType) {
    when (name) {
        PdfAction.NamedActionType.NextPage -> nextPage()
        PdfAction.NamedActionType.PrevPage -> previousPage()
        PdfAction.NamedActionType.FirstPage -> animateScrollToPage(0)
        PdfAction.NamedActionType.LastPage -> animateScrollToPage(itemCount - 1)
        else -> Unit
    }
}

/**
 * A check box turns on and off. A radio button turns on, and a tap on the selected one turns it
 * off unless the group keeps one button selected at all times (NoToggleToOff, #440). The value
 * is the on state of the widget under the finger, so each button of a group selects itself
 * (ISO 32000-1, 12.7.4.2.4, #359).
 */
private suspend fun toggleIfButton(scripts: PdfScriptHandler, field: PdfFormField, widget: PdfFormField.Widget) {
    if (field.type != PdfFormField.FieldType.Button) return
    if ((field.flags and PUSH_BUTTON) != 0) return
    val name = field.fullyQualifiedName
    val on = widget.onStateName ?: field.widgets.firstOrNull { it.onStateName != null }?.onStateName ?: "Yes"
    if (scripts.formState.value(name) != on) {
        scripts.commit(name, on)
    } else if ((field.flags and RADIO) == 0 || (field.flags and NO_TOGGLE_TO_OFF) == 0) {
        scripts.commit(name, "Off")
    }
}

/** `/Ff` bit 17: a push button, which has no state to toggle. */
private const val PUSH_BUTTON = 1 shl 16

/** `/Ff` bit 16: one of a radio group. */
private const val RADIO = 1 shl 15

/** `/Ff` bit 15: a radio group that keeps one button selected, so a tap on it changes nothing. */
private const val NO_TOGGLE_TO_OFF = 1 shl 14
