package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yuroyami.kitepdf.core.KiteScriptControl
import io.github.yuroyami.kitepdf.core.KiteScriptHandler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Typing into a text field of a book with scripts (#1280), the way [KiteFormInput] types into a
 * field of a PDF: a text field with no colour lies over the control, under the pages, and opens
 * the keyboard. Each key goes to the scripts, which may refuse it or change the text, and the page
 * shows what they leave. Call it next to [KiteFormInput], inside the viewer's box.
 */
@Composable
internal fun KiteBookTextInput(state: KiteDocViewState, lane: CoroutineDispatcher) {
    val open = state.bookControl ?: return
    if (open.control.kind == KiteScriptControl.Kind.Choice) return
    val label = open.control.label ?: LocalKiteViewerStrings.current.formField
    key(open.handler, open.control.key) { BookTextInput(state, open.handler, open.control, open.serial, lane, bookInputOptions(open.control), label) }
}

/** The keyboard that the kind and the `type` of [control] ask for (HTML, 4.10.5.1). */
internal fun bookInputOptions(control: KiteScriptControl): FieldInputOptions {
    val area = control.kind == KiteScriptControl.Kind.TextArea
    val keyboard = when (control.inputType) {
        "password" -> KeyboardType.Password
        "number" -> KeyboardType.Decimal
        "tel" -> KeyboardType.Phone
        "email" -> KeyboardType.Email
        "url" -> KeyboardType.Uri
        else -> KeyboardType.Text
    }
    return FieldInputOptions(
        singleLine = !area,
        keyboard = KeyboardOptions(
            keyboardType = keyboard,
            imeAction = if (area) ImeAction.Default else if (control.inputType == "search") ImeAction.Search else ImeAction.Done,
            autoCorrectEnabled = keyboard == KeyboardType.Text,
        ),
        maxLength = control.maxLength,
    )
}

@Composable
private fun BookTextInput(
    state: KiteDocViewState,
    handler: KiteScriptHandler,
    control: KiteScriptControl,
    serial: Int,
    lane: CoroutineDispatcher,
    options: FieldInputOptions,
    label: String,
) {
    val name = remember { control.key }
    fun current(): Boolean = state.bookControl?.let { it.handler === handler && it.control.key == name } == true
    val requester = remember { FocusRequester() }
    val pipeline = remember { KeystrokePipeline(control.value) }
    var value by remember { mutableStateOf(TextFieldValue(control.value, TextRange(control.value.length))) }
    var hadFocus by remember { mutableStateOf(false) }
    val typed = remember { Channel<Unit>(Channel.CONFLATED) }
    // Whether the scripts have every key, which a tap waits for.
    val idle = remember { MutableStateFlow(true) }
    // The text past the limit of the field, for the field that the scripts may move the focus to (#1422).
    val past = remember { StringBuilder() }
    val held = remember { HeldText(control.value) }
    SideEffect { held.drew(value.text) }

    // The keys that came while a script moved the focus here go to the end of the text.
    fun takeWaiting() {
        val waiting = state.bookControl?.waiting ?: return
        if (waiting.isEmpty()) return
        for (text in waiting) pipeline.typed(Edit(text, pipeline.screen.length, pipeline.screen.length))
        waiting.clear()
        value = TextFieldValue(pipeline.screen, TextRange(pipeline.screen.length))
        idle.value = false
        typed.trySend(Unit)
    }

    // A tap on the field that is open already asks for the keyboard again.
    LaunchedEffect(serial) {
        if (!current()) return@LaunchedEffect
        requester.requestFocus()
        takeWaiting()
    }

    DisposableEffect(state) {
        val settled: suspend () -> Unit = { idle.first { it } }
        state.bookInputSettled = settled
        onDispose {
            if (state.bookInputSettled === settled) state.bookInputSettled = null
            // When the view leaves, the scripts still get the last keys and the change. A tap or a
            // blur that waits for the keys goes on after them.
            val screen = pipeline.screen.takeIf { it != pipeline.confirmed }
            isolatedScriptScope(lane).launch {
                try {
                    if (screen != null) scriptCall("typeText", null) { handler.typeText(name, screen) }
                    scriptCall("blurControl", Unit) { handler.blurControl(name) }
                } finally {
                    idle.value = true
                }
                state.epubScriptsRan()
            }
        }
    }

    // A script that ran for another reason, such as a timer, may have changed the text.
    LaunchedEffect(state.chapterRevision) {
        if (!idle.value) return@LaunchedEffect
        val now = withContext(lane) { scriptCall("focusedControl", null) { handler.focusedControl() } }
        backOnComposeThread()
        if (!idle.value || !current()) return@LaunchedEffect
        if (now != null && now.key != name) return@LaunchedEffect state.openBookControl(handler, now)
        state.updateBookControl(name, now?.takeIf { it.key == name })
        if (now != null && now.key == name && now.value != pipeline.confirmed) {
            val shift = editOf(pipeline.confirmed, now.value)
            pipeline.finish(now.value)
            value = value.movedTo(now.value, shift)
        }
    }

    // One key at a time goes to the scripts, and its answer lands on the composition's thread.
    LaunchedEffect(Unit) {
        for (signal in typed) {
            while (current()) {
                val edit = pipeline.next() ?: break
                val text = edit.applyTo(pipeline.confirmed)
                // The script of a key runs to its end when the field leaves meanwhile. One that moves the
                // focus, as the boxes of a code do, opens the control that has it now.
                val (after, moved) = withContext(lane + NonCancellable) {
                    val after = scriptCall("typeText", null) { handler.typeText(name, text) }
                    after to if (after == null) scriptCall("focusedControl", null) { handler.focusedControl() } else null
                }
                state.epubScriptsRan()
                currentCoroutineContext().ensureActive()
                backOnComposeThread()
                val before = pipeline.screen
                pipeline.answered(after?.value)
                if (pipeline.screen != before) value = value.movedTo(pipeline.screen, editOf(before, pipeline.screen))
                if (moved != null && current()) {
                    // The keys that the scripts have not seen are for the control that has the focus now.
                    state.moveBookControl(handler, moved, name, pipeline.pendingEdits().map { it.change }.filter { it.isNotEmpty() } + characters(past))
                    pipeline.finish(pipeline.confirmed)
                } else state.updateBookControl(name, after)
            }
            past.setLength(0)
            idle.value = true
        }
    }

    fun leave() {
        val scope = isolatedScriptScope(lane)
        val settled = state.bookInputSettled
        scope.launch {
            settled?.invoke()
            withContext(lane) { scriptCall("blurControl", Unit) { handler.blurControl(name) } }
            state.epubScriptsRan()
            backOnComposeThread()
            state.updateBookControl(name, null)
        }
    }

    BasicTextField(
        value = value,
        onValueChange = { next ->
            val previous = value
            if (!current()) {
                // The input of the control that a script moved the focus to is not there yet.
                val added = held.added(previous.text, next.text)
                held.gave(next.text, taken = true)
                state.bookControl?.takeIf { it.handler === handler && it.before == name && added.isNotEmpty() }?.waiting?.addLast(added)
                value = next
                return@BasicTextField
            }
            val max = options.maxLength
            // A shorter text is taken even when it is still too long, so the reader can always delete.
            if (max != null && next.text.length > max && next.text.length > previous.text.length) {
                if (!idle.value) {
                    // The input may still hold the keys past the limit when the next one comes.
                    val change = editOf(previous.text, next.text).change
                    if (change.length > past.length && change.startsWith(past)) past.setLength(0)
                    past.append(change)
                }
                held.gave(next.text, taken = false)
                return@BasicTextField
            }
            held.gave(next.text, taken = true)
            value = next
            if (next.text == previous.text) return@BasicTextField
            past.setLength(0)
            pipeline.typed(editOf(previous.text, next.text))
            idle.value = false
            typed.trySend(Unit)
        },
        singleLine = options.singleLine,
        keyboardOptions = options.keyboard,
        keyboardActions = KeyboardActions(onDone = { leave() }, onSearch = { leave() }),
        visualTransformation = if (options.keyboard.keyboardType == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier
            .overWidget(state::bookControlArea)
            .semantics { contentDescription = label }
            .alpha(0f)
            .focusRequester(requester)
            .onFocusChanged { focus ->
                // Only a field that had the caret can lose it (#356).
                if (focus.isFocused) hadFocus = true
                else if (hadFocus && current()) { hadFocus = false; leave() }
            },
    )
}

/** A ring around the text field of a book that takes the keys, as a browser draws one. */
@Composable
internal fun KiteBookFocusRing(state: KiteDocViewState) {
    val control = state.bookControl?.control ?: return
    if (control.kind == KiteScriptControl.Kind.Choice) return
    Box(Modifier.overWidget(state::bookControlArea).border(2.dp, Color(0xFF4A90D9)))
}

/** The options of a `select` of a book, in the picker of a PDF combo box (#1280). A choice goes to the scripts at once. */
@Composable
internal fun KiteBookChoice(state: KiteDocViewState, lane: CoroutineDispatcher) {
    val open = state.bookControl ?: return
    if (open.control.kind != KiteScriptControl.Kind.Choice) return
    key(open.handler, open.control.key) { BookChoice(state, open.handler, open.control, lane) }
}

/**
 * The text that a text input holds, which can be older than its value: the scripts take the keys, and the input
 * keeps its own text until it draws again.
 */
internal class HeldText(text: String) {
    /** The text that the input gave last, and the one it last drew. It holds one of the two. */
    private var given = text
    private var drawn = text

    /** The text that it holds for sure, or null after a text that its limit refused. */
    private var held: String? = text

    /** The input drew [text]. */
    fun drew(text: String) {
        drawn = text
        held = text
    }

    /** The input gave [text], which was [taken] or refused. */
    fun gave(text: String, taken: Boolean) {
        given = text
        held = text.takeIf { taken }
    }

    /**
     * What a key added to [value] to give [next]. Of an older text that the input still holds, only what
     * follows it is new. An input that loses the focus gives its text once more, and that adds nothing.
     */
    fun added(value: String, next: String): String {
        if (next == held) return ""
        val stale = listOf(given, drawn).filter { it.length in 1 until next.length && next.startsWith(it) }.maxByOrNull { it.length }
        return editOf(stale ?: value, next).change
    }
}

/** The characters of [text], each as a key of its own. */
private fun characters(text: CharSequence): List<String> {
    val out = ArrayList<String>()
    for (c in text) if (c.isLowSurrogate() && out.lastOrNull()?.singleOrNull()?.isHighSurrogate() == true) out[out.lastIndex] += c else out += c.toString()
    return out
}

private fun selected(control: KiteScriptControl): Set<Int> = control.options.indices.filterTo(HashSet()) { control.options[it].isSelected }

@Composable
private fun BookChoice(state: KiteDocViewState, handler: KiteScriptHandler, control: KiteScriptControl, lane: CoroutineDispatcher) {
    val strings = LocalKiteChoiceStrings.current
    val label = control.label ?: LocalKiteViewerStrings.current.formField
    val options = control.options
    val requester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var candidate by remember { mutableIntStateOf(options.indexOfFirst { it.isSelected }.coerceAtLeast(0)) }
    // What the reader has chosen, which the scripts answer later than the reader makes the next choice.
    var chosen by remember { mutableStateOf(selected(control)) }
    val waiting = remember { intArrayOf(0) }
    fun close() = state.updateBookControl(control.key, null)
    fun choose(position: Int) {
        if (options.getOrNull(position)?.isEnabled != true) return
        candidate = position
        chosen = if (!control.isMultiple) setOf(position) else if (position in chosen) chosen - position else chosen + position
        val sent = chosen.sorted()
        waiting[0]++
        if (!control.isMultiple) close()
        // Not in the scope of this list, which has closed by the time the scripts run.
        isolatedScriptScope(scope.coroutineContext.minusKey(kotlinx.coroutines.Job)).launch {
            val after = withContext(lane) { scriptCall("chooseOptions", null) { handler.chooseOptions(control.key, sent) } }
            state.epubScriptsRan()
            backOnComposeThread()
            // An answer to an earlier choice does not have the later ones.
            if (--waiting[0] > 0 || !control.isMultiple) return@launch
            if (after != null) chosen = selected(after)
            state.updateBookControl(control.key, after)
        }
    }
    LaunchedEffect(Unit) { requester.requestFocus() }
    Box(Modifier.fillMaxSize().pointerInput(state, control.key) { detectTapGestures(onTap = { close() }) }) {
        Column(
            Modifier
                .nearChoice(state::bookControlArea, combo = true, rotation = 0)
                .clipToBounds()
                .background(KiteSelectionMenuDefaults.ContainerColor)
                .border(1.dp, Color(0xFF75808F))
                .focusRequester(requester)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.Escape, Key.Tab -> close()
                        Key.Enter, Key.Spacebar -> choose(candidate)
                        Key.MoveHome -> candidate = 0
                        Key.MoveEnd -> candidate = options.lastIndex.coerceAtLeast(0)
                        Key.DirectionDown -> candidate = (candidate + 1).coerceAtMost(options.lastIndex.coerceAtLeast(0))
                        Key.DirectionUp -> candidate = (candidate - 1).coerceAtLeast(0)
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }
                .focusable()
                .semantics { contentDescription = label; isTraversalGroup = true },
        ) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (options.isEmpty()) {
                    BasicText(strings.noOptions, Modifier.padding(12.dp), style = TextStyle(color = KiteSelectionMenuDefaults.ContentColor, fontSize = 14.sp))
                }
                for ((position, option) in options.withIndex()) ChoiceRow(
                    option.label.ifEmpty { strings.emptyOption }, position in chosen, active = position == candidate, enabled = option.isEnabled,
                    multiple = control.isMultiple, height = Modifier.heightIn(min = 44.dp), verticalPadding = 12.dp, fontSize = 14.sp,
                ) { choose(position) }
            }
        }
    }
}
