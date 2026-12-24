package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.unit.Density
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlinx.coroutines.Job
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.fastForEach
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * How a text selection starts: a long press anchors it at the word under the finger, or at the char
 * where there is no word (#1040). [kiteSelectionDrag] then extends it and ends it. Runs through
 * [androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress],
 * which claims the drag once the long-press fires; pages without
 * `textContent()` make the whole gesture a no-op (the anchor never sets).
 *
 * Claiming the drag is not on its own enough to stop the page moving. The
 * pinch handler reads its pan on the *Initial* pass, before this detector has
 * seen anything at all, and `calculatePan` ignores consumption, so both pan
 * sites would still fire under a selection drag. [KiteDocViewState.beginSelection]
 * therefore raises [KiteDocViewState.isSelectionActive] the moment the long press
 * lands, and the pan sites below gate on it. [KiteDocViewState.endSelectionGesture]
 * releases it again when the drag anchored nothing.
 *
 * A second layer sits in front of that one: `kiteHandleDragGesture` reshapes a
 * selection that already exists by its two thumbs. It gets the press first and
 * only claims one that landed on a thumb, so the long-press path below is
 * untouched everywhere else.
 */
internal fun Modifier.kiteSelectionGestures(
    state: KiteDocViewState,
    haptics: HapticFeedback? = null,
): Modifier {
    if (!state.selectionEnabled) return this
    return kiteHandleDragGesture(state, haptics).kiteMouseSelection(state).pointerInput(state, haptics) {
        detectDragGesturesAfterLongPress(
            onDragStart = onDragStart@{ pos ->
                // The detector also sees a press that a thumb claimed, and a finger held still
                // on the thumb reaches the timeout. That gesture belongs to the thumb (#313).
                if (state.handleDragInProgress) return@onDragStart
                state.beginSelection(pos, wholeWord = true)
                if (state.isSelectionActive) {
                    haptics?.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
            // The view's own box has the drag and its end, so it goes on when the page under it turns.
            onDrag = { change, _ -> change.consume() },
        )
    }
}

/**
 * The drag of a text selection, on the box of the whole view: it extends the selection to the
 * pointer and keeps it when the pointer lifts. The page that the drag started on starts the
 * selection, and in a pager it leaves the composition when a page turns under the drag, so it
 * cannot have the rest of it (#1312). This runs first, on the Initial pass, and takes every move,
 * so no page or strip moves under a pointer that selects.
 */
internal fun Modifier.kiteSelectionDrag(state: KiteDocViewState, haptics: HapticFeedback?): Modifier =
    pointerInput(state, haptics) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // The finger is on the words it is choosing, so the words are covered.
            // The ticks are the channel that is not: a long-press buzz when the
            // anchor lands, then one tick per change of the selected TEXT while
            // dragging. Text, not position: pixels change every frame of a drag,
            // and a tick per frame is a rattle, but the selection growing by a
            // character is exactly as often as the platform text fields tick.
            var ticked: String? = null
            var drags = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.fastFirstOrNull { it.id == down.id } ?: break
                    // The wheel still scrolls the strip under a mouse that selects.
                    if (event.type == PointerEventType.Scroll) continue
                    if (!state.selectionInProgress) {
                        if (!change.pressed) break
                        continue
                    }
                    if (!drags) {
                        drags = true
                        ticked = state.selection?.text
                    }
                    change.consume()
                    if (!change.pressed) break
                    state.dragSelectionTo(change.position)
                    val text = state.selection?.text
                    if (text != null && text != ticked) {
                        ticked = text
                        haptics?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
            } finally {
                // Also when the view leaves between the start of a selection and its first move.
                if (state.selectionInProgress) state.endSelectionGesture()
            }
        }
    }

/** How near to the edge of the view a selection drag brings the text past it. */
internal val SELECTION_EDGE = 24.dp

/**
 * A mouse press that drags on text selects at once, as text does on a desktop. A finger still
 * needs the long press, since its drag scrolls (#411). The selection starts at the press, once
 * the mouse has moved [MOUSE_SELECTION_SLOP], so a click with a hand that shakes still reaches the
 * tap handlers. From the first move on the page holds still for that press: it used to follow the
 * mouse until the selection started, which then began under another letter (#1369). A drag that
 * starts off the text is left to the page, which pans or scrolls with it.
 */
private fun Modifier.kiteMouseSelection(state: KiteDocViewState): Modifier =
    pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.type != PointerType.Mouse) return@awaitEachGesture
            val slop = MOUSE_SELECTION_SLOP.toPx()
            var change = down
            try {
                while ((change.position - down.position).getDistance() <= slop) {
                    change = awaitPointerEvent().changes.fastFirstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (!change.pressed || change.isConsumed) return@awaitEachGesture
                    // This runs before the pan, which sits outside it, so the page never sees a move of this press.
                    // The text is looked up at the first move and not at the press, so a plain click reads none.
                    if (!state.mouseSelects && change.position != down.position) {
                        if (state.handleDragInProgress || !state.isTextAt(down.position)) return@awaitEachGesture
                        state.mouseSelects = true
                    }
                }
                // A drag on a selection thumb belongs to the thumb.
                if (state.handleDragInProgress) return@awaitEachGesture
                state.beginSelection(down.position)
                if (state.selection == null) {
                    state.endSelectionGesture()
                    return@awaitEachGesture
                }
                state.extendSelection(change.position)
                change.consume()
                // [kiteSelectionDrag] has the rest of the drag.
            } finally {
                state.mouseSelects = false
            }
        }
    }

/**
 * How far a mouse goes before its press on text is a selection and not a click. It is less than a
 * letter of small text and more than a hand shakes during a click.
 */
private val MOUSE_SELECTION_SLOP = 3.dp

/**
 * How far from a selection thumb a press still counts as grabbing it.
 *
 * Viewport pixels, so the target stays the same size at any zoom while the
 * marker itself scales with the text. It is also painter-independent: the hit
 * region is the boundary line, not whatever a
 * [KiteSelectionHandlePainter] drew around it.
 */
internal val HandleGrabRadius = 24.dp

/**
 * Reshaping a finished selection by its thumbs.
 *
 * Chained BEFORE the long-press detector and watching the *Initial* pass, so a
 * press that lands on a thumb is claimed before anything else can read it: no
 * long press starts a fresh selection, no tap clears one, and the page cannot
 * move under the drag. A press that misses both thumbs consumes nothing and
 * every other gesture behaves exactly as it did.
 *
 * The finger sits below or beside the boundary it is holding, so the offset
 * between the press and the thumb is captured on grab and reapplied to every
 * drag position. Without it the selection would jump to the fingertip the
 * moment the thumb was touched.
 */
private fun Modifier.kiteHandleDragGesture(
    state: KiteDocViewState,
    haptics: HapticFeedback?,
): Modifier =
    pointerInput(state, haptics) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // Read per gesture, not once per block: the block's keys do not
            // include density, so a display change would freeze a stale radius.
            val edge = state.handleAt(down.position, HandleGrabRadius.toPx()) ?: return@awaitEachGesture
            state.beginHandleDrag(edge, grab = (state.handlePoint(edge) ?: down.position) - down.position)
            haptics?.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            // [kiteSelectionDrag] has the rest of the drag. A press that lifts without a move ends there too.
            down.consume()
        }
    }

/**
 * Zoom/pan gesture layer for [KiteDocView] content.
 *
 * Designed to coexist with the scroll container underneath instead of fighting
 * it:
 *
 *  - **Pinch** is watched on the *Initial* pointer pass; while two or more
 *    fingers are down (and pinch is enabled) all changes are consumed up
 *    front, so the list/pager beneath never interprets a pinch as a fling.
 *  - **Single-finger pan while zoomed** runs on the *Main* pass (*after*
 *    the inner scrollable) and only consumes what that scrollable left over,
 *    clamped to the zoomed content bounds via [KiteDocViewState.panBy]. In paged
 *    mode (pager scroll disabled while zoomed) it owns both axes; in
 *    continuous mode the scroll axis stays native and pan covers the cross
 *    axis.
 *  - **Text selection wins over pan.** While [KiteDocViewState.isSelectionActive]
 *    is set, neither pan site moves the page. Zoom itself is untouched, so a
 *    two-finger pinch still works mid-selection; it is only the translation
 *    that yields.
 *  - **Double-tap** toggles between min zoom and [KiteZoomSpec.doubleTapZoom],
 *    anchored at the tap position.
 *  - **Single-tap** ([onTap]) is reported without consuming pan/swipe. A host
 *    uses it to toggle a HUD. When double-tap is also on, the tap is held back
 *    until the double-tap window lapses; otherwise it fires immediately.
 *  - At minimum zoom with one finger down, nothing is consumed: swipes and
 *    flings reach the pager/list untouched.
 */
internal fun Modifier.kiteTransformGestures(
    state: KiteDocViewState,
    spec: KiteZoomSpec,
    scope: CoroutineScope,
    onTap: ((Offset) -> Unit)? = null,
    /** How the pager around this page turns, so a drag past the edge of a zoomed page turns it; null outside a pager. */
    pageTurn: PageTurn? = null,
): Modifier {
    if (!spec.pinchEnabled && !spec.doubleTapEnabled && !spec.panEnabled && onTap == null) return this
    return this
        .pointerInput(state, spec.doubleTapEnabled, spec.doubleTapZoom, spec.minZoom, onTap != null) {
            if (!spec.doubleTapEnabled && onTap == null) return@pointerInput
            detectStillTaps(
                onTap = onTap,
                onDoubleTap = if (spec.doubleTapEnabled) {
                    { tapPosition ->
                        val target = if (state.isZoomed) spec.minZoom else spec.doubleTapZoom
                        scope.launch { state.animateZoomTo(target, focal = tapPosition) }
                    }
                } else null,
                // A selection holds the page still, so a drag moves nothing. It lets the selection go,
                // as a tap does, and the next one moves the page.
                onDrag = { if (state.isSelectionActive) state.clearSelection() },
            )
        }
        // Keyed on every flag the block reads, so a changed flag applies to the next gesture (#404).
        .pointerInput(state, spec.pinchEnabled, spec.panEnabled) {
            if (!spec.pinchEnabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var pinching = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointersDown = event.changes.count { it.pressed }
                    if (pointersDown >= 2) {
                        pinching = true
                        val zoomChange = event.calculateZoom()
                        val centroid = event.calculateCentroid()
                        if (zoomChange != 1f && centroid.isSpecified) {
                            state.setZoom(state.zoom * zoomChange, focal = centroid)
                        }
                        val pan = event.calculatePan()
                        // Zoom still applies above; only the translation yields
                        // to an active selection.
                        if (pan != Offset.Zero && spec.panEnabled && !state.isSelectionActive) {
                            state.panBy(pan)
                        }
                        event.changes.fastForEach { it.consume() }
                    } else if (pinching) {
                        // Fingers lifting off one by one: keep eating the tail of the
                        // gesture so the underlying scrollable doesn't see a sudden
                        // one-finger drag and jump.
                        event.changes.fastForEach { it.consume() }
                    }
                    if (!event.changes.fastAny { it.pressed }) break
                }
            }
        }
        // Ctrl or Cmd with the wheel zooms about the pointer, as a desktop viewer does. A browser
        // sends a trackpad pinch as such a wheel event too (#411).
        .pointerInput(state, spec.pinchEnabled) {
            if (!spec.pinchEnabled) return@pointerInput
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type != PointerEventType.Scroll) continue
                    if (!event.keyboardModifiers.isCtrlPressed && !event.keyboardModifiers.isMetaPressed) continue
                    val change = event.changes.fastFirstOrNull { it.scrollDelta.y != 0f } ?: continue
                    state.setZoom(state.zoom * WHEEL_ZOOM_STEP.pow(-change.scrollDelta.y), focal = change.position)
                    event.changes.fastForEach { it.consume() }
                }
            }
        }
        .pointerInput(state, spec.panEnabled, pageTurn) {
            if (!spec.panEnabled) return@pointerInput
            var fling: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // A finger on the page stops the fling of the last pan.
                fling?.cancel()
                val velocity = VelocityTracker()
                velocity.addPosition(down.uptimeMillis, down.position)
                var panned = false
                var pinched = false
                // How far the finger went on past the edge of the page, along the pager's axis.
                var pastEdge = 0f
                // Where the finger went altogether, on both axes.
                var travelled = Offset.Zero
                while (true) {
                    val event = awaitPointerEvent() // Main pass: after the inner scrollable
                    val pointersDown = event.changes.count { it.pressed }
                    if (pointersDown > 1) pinched = true
                    if (pointersDown == 1 && state.overflows && !state.isSelectionActive && !state.mouseSelects) {
                        event.changes.fastFirstOrNull { it.pressed }?.let { velocity.addPosition(it.uptimeMillis, it.position) }
                        val pan = event.calculatePan()
                        if (pan != Offset.Zero) {
                            travelled += pan
                            val consumed = state.moveView(pan)
                            if (consumed != Offset.Zero) {
                                panned = true
                                event.changes.fastForEach { it.consume() }
                            }
                            if (pageTurn != null) pastEdge += pageTurn.along(pan - consumed)
                        }
                    }
                    if (!event.changes.fastAny { it.pressed }) break
                }
                if (pinched) return@awaitEachGesture
                // A drag that went on past the edge turns the page, as a pager at fit does (#410). A page that
                // fits the pager's axis takes no movement on it, so the drift of a swipe across that axis is all
                // past the edge. Such a swipe scrolls the page and turns nothing, whatever its drift (#1303).
                if (pageTurn != null && abs(pastEdge) >= PAGE_TURN_DRAG.toPx() && pageTurn.leads(travelled)) {
                    val forward = (pastEdge < 0) != pageTurn.reversed
                    scope.launch { state.turn(forward, pageTurn.spread) }
                    return@awaitEachGesture
                }
                if (!panned) return@awaitEachGesture
                // The pan goes on after the finger lifts and slows down, as a scroll does (#410).
                val (vx, vy) = velocity.calculateVelocity()
                val speed = hypot(vx, vy)
                if (speed < MIN_FLING_SPEED.toPx()) return@awaitEachGesture
                fling = scope.launch {
                    var last = 0f
                    AnimationState(0f, speed).animateDecay(exponentialDecay()) {
                        val step = value - last
                        last = value
                        val moved = state.moveView(Offset(vx / speed * step, vy / speed * step))
                        // Both edges reached: nothing is left to move.
                        if (moved == Offset.Zero && step > 0.5f) cancelAnimation()
                    }
                }
            }
        }
}

/** The coordinates of one layout node, recorded as it is placed. */
internal class NodePlace {
    private var coordinates: LayoutCoordinates? = null

    /** Goes on the node, in front of the modifiers whose positions it maps. */
    val modifier: Modifier = Modifier.onPlaced { coordinates = it }

    /** [local], a position in [node], as a position in this node, or [local] while either is not placed. */
    fun positionOf(node: NodePlace, local: Offset): Offset {
        val self = coordinates?.takeIf { it.isAttached } ?: return local
        val other = node.coordinates?.takeIf { it.isAttached } ?: return local
        return self.localPositionOf(other, local)
    }
}

/**
 * [onTap] for a page of a pager, with the position in the pager rather than in the page. A page
 * moves during a turn, and a host that finds the edge from the position must read the place
 * that the reader tapped (#455). At rest the two positions are the same.
 */
internal fun pagerTap(pager: NodePlace, page: NodePlace, onTap: ((Offset) -> Unit)?): ((Offset) -> Unit)? =
    onTap?.let { tap -> { local -> tap(pager.positionOf(page, local)) } }

/**
 * Reports a tap that no page took, at its place in the pager. Only the current page has
 * gestures, so a tap on a page that slides in during a turn, or on the gap between two pages,
 * lands here (#455). A page's own tap detector consumes the press first, so no tap fires twice.
 */
internal fun Modifier.kiteStrayTaps(onTap: ((Offset) -> Unit)?): Modifier =
    if (onTap == null) this else pointerInput(onTap) { detectStillTaps(onTap = onTap) }

/**
 * Compose's detectTapGestures without the drags. That one takes any press that nothing consumed for a
 * tap, and a drag that finds the page at its end is one that nothing consumes, so two of them zoomed
 * the page as a double tap does (#1316). Such a drag goes to [onDrag] when it lifts, and it is no part
 * of a tap: a press after it starts a tap of its own.
 */
internal suspend fun PointerInputScope.detectStillTaps(
    onTap: ((Offset) -> Unit)?,
    onDoubleTap: ((Offset) -> Unit)? = null,
    onDrag: (() -> Unit)? = null,
): Unit = awaitEachGesture {
    val first = awaitLift(awaitFirstDown()) ?: return@awaitEachGesture
    if (first.dragged) {
        onDrag?.invoke()
        return@awaitEachGesture
    }
    val next = if (onDoubleTap == null) null else awaitNextDown(first.change)
    if (next == null) {
        onTap?.invoke(first.change.position)
        return@awaitEachGesture
    }
    val second = awaitLift(next)
    if (second != null && !second.dragged) {
        onDoubleTap?.invoke(second.change.position)
        return@awaitEachGesture
    }
    // The second press was a drag, so the first one is a tap of its own.
    onTap?.invoke(first.change.position)
    if (second != null) onDrag?.invoke()
}

/** The end of a press that nothing took: the event that lifted it, and whether it had moved like a drag. */
private class Lift(val change: PointerInputChange, val dragged: Boolean)

/** Waits until [down] lifts, or returns null when something else takes it or it leaves the node. */
private suspend fun AwaitPointerEventScope.awaitLift(down: PointerInputChange): Lift? {
    down.consume()
    var dragged = false
    while (true) {
        val changes = awaitPointerEvent().changes
        val at = changes.fastFirstOrNull { it.id == down.id }?.position
        if (at != null && (at - down.position).getDistance() > viewConfiguration.touchSlop) dragged = true
        if (changes.fastAll { it.changedToUp() }) {
            changes[0].consume()
            return Lift(changes[0], dragged)
        }
        if (changes.fastAny { it.isConsumed || it.isOutOfBounds(size, extendedTouchPadding) }) return null
        // A parent can take the event after this node has seen it.
        if (awaitPointerEvent(PointerEventPass.Final).changes.fastAny { it.isConsumed }) return null
    }
}

/** The press that makes a double tap with the one that [up] lifted, or null when none comes in time. */
private suspend fun AwaitPointerEventScope.awaitNextDown(up: PointerInputChange): PointerInputChange? =
    withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
        val earliest = up.uptimeMillis + viewConfiguration.doubleTapMinTimeMillis
        var down: PointerInputChange
        do down = awaitFirstDown() while (down.uptimeMillis < earliest)
        down
    }

/**
 * How the pager around a page turns: along [orientation], with the next page before the
 * current one when [reversed], and by whole spreads when [spread].
 */
internal class PageTurn(val orientation: Orientation, val reversed: Boolean, val spread: Boolean) {
    /** The part of [delta] along the pager's axis. */
    fun along(delta: Offset): Float = if (orientation == Orientation.Horizontal) delta.x else delta.y

    /** True when [travel] goes more along the pager's axis than across it. */
    fun leads(travel: Offset): Boolean =
        abs(along(travel)) > abs(if (orientation == Orientation.Horizontal) travel.y else travel.x)

    override fun equals(other: Any?): Boolean =
        other is PageTurn && other.orientation == orientation && other.reversed == reversed && other.spread == spread

    override fun hashCode(): Int = orientation.hashCode() * 31 + reversed.hashCode() * 7 + spread.hashCode()
}

/** How far past the edge of a zoomed page a drag goes to turn the page. */
private val PAGE_TURN_DRAG = 64.dp

/** The slowest release that flings a pan, per second. */
private val MIN_FLING_SPEED = 50.dp

/**
 * Turns to the next or the previous page in reading order, or to the next or the previous
 * whole spread when [spread] is true. [KiteDocViewState.nextPage] moves one page, which inside a
 * spread can be the other page of the same spread.
 */
internal suspend fun KiteDocViewState.turn(forward: Boolean, spread: Boolean) {
    val spreads = (adapter as? SpreadScrollAdapter)?.takeIf { spread }
    if (spreads == null) {
        if (forward) nextPage() else previousPage()
        return
    }
    spreads.neighbourSpreadPage(forward)?.let { animateScrollToPage(it) }
}

/**
 * The plain wheel turns the page of a [KiteDocLayout.Paged] or [KiteDocLayout.Spread] layout
 * (#592). Down goes forward in reading order and up goes back, whichever way the pages advance.
 * One wheel gesture turns one page: the events of a spun wheel or of a trackpad flick and its
 * slowing tail come close together, so the next turn waits for a pause of
 * [WHEEL_TURN_PAUSE_MILLIS]. A gesture that goes more sideways than down is the pager's.
 * [enabled] turns it off.
 *
 * In a pager or a single page, the wheel moves a page that overflows the view, a zoomed page or
 * a page fit to the width ([KitePageFit.WIDTH], #505). Once the page is at its edge, the next
 * wheel gesture turns it, so the reader scrolls down a chapter and then on into the next one.
 *
 * A vertical pager of Compose takes the plain wheel itself, and turns only when one gesture moves
 * it by about half a page. So in a vertical layout each page takes the wheel first, through
 * [kiteWheelOnPage] and the same [wheel], and the turns are those of a horizontal one (#1321).
 *
 * A strip scrolls with the wheel itself. With [enabled] false it does not, and the wheel then
 * moves the view inside the page on screen, as in a pager (#1316).
 */
internal fun Modifier.kiteWheelPaging(wheel: WheelPaging): Modifier =
    if (wheel.idle) this else pointerInput(wheel) {
        awaitPointerEventScope {
            while (true) {
                // Main pass: after the pages and the pager, so the wheel goes on reaching whatever takes it.
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Scroll) continue
                // A page of a vertical layout had this event already.
                if (wheel.takenByPage) wheel.takenByPage = false else wheel.take(event, this)
            }
        }
    }

/** The wheel over one page of a vertical pager, which gets it before the pager does. See [kiteWheelPaging]. */
internal fun Modifier.kiteWheelOnPage(wheel: WheelPaging?): Modifier =
    if (wheel == null || wheel.idle || !wheel.vertical) this else pointerInput(wheel) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Scroll) continue
                wheel.takenByPage = true
                wheel.take(event, this)
            }
        }
    }

/** One view's plain wheel: what it does in [layout], and the gesture it is in. See [kiteWheelPaging]. */
internal class WheelPaging(
    private val state: KiteDocViewState,
    private val layout: KiteDocLayout,
    /** Whether the wheel turns pages: the view's `userScrollEnabled`. */
    private val enabled: Boolean,
    /** [KiteZoomSpec.panEnabled]: the wheel pans a page that overflows only where the finger does (#648). */
    panEnabled: Boolean,
    private val scope: CoroutineScope,
) {
    /** Whether a turn goes by whole spreads, or null where the wheel turns nothing. */
    private val turnsSpread: Boolean? = when (layout) {
        is KiteDocLayout.Paged -> false
        is KiteDocLayout.Spread -> true
        else -> null
    }.takeIf { enabled }

    // Panning a page that overflows is not paging, so it stays on when [enabled] is false; only
    // the turn follows it (#650).
    private val pans = panEnabled && (layout !is KiteDocLayout.Continuous || !enabled)

    /** True when the pages of the layout advance down or up. */
    val vertical: Boolean = when (layout) {
        is KiteDocLayout.Paged -> layout.orientation == Orientation.Vertical
        is KiteDocLayout.Spread -> layout.orientation == Orientation.Vertical
        else -> false
    }

    /**
     * True for a vertical pager that runs up. Compose's pager turns to the wrong side for a wheel
     * event there, so at the ends of the document the event does not go on to it.
     */
    private val runsUp: Boolean = vertical && when (layout) {
        is KiteDocLayout.Paged -> layout.reverseLayout
        is KiteDocLayout.Spread -> layout.reverseLayout
        else -> false
    }

    /** True when the wheel has nothing to do here. */
    val idle: Boolean get() = turnsSpread == null && !pans

    /** Set by a page that took an event, for the handler around the pager, which sees the event next. */
    var takenByPage: Boolean = false

    private var last = -1L
    private var armed = true
    private var turned = false
    private var sumX = 0f
    private var sumY = 0f

    fun take(event: PointerEvent, density: Density) {
        val step = with(density) { WHEEL_PAN_PER_NOTCH.toPx() } / wheelUnitsPerNotch
        val change = event.changes.firstOrNull() ?: return
        val time = change.uptimeMillis
        if (last < 0 || time < last || time - last > WHEEL_TURN_PAUSE_MILLIS) {
            armed = true
            turned = false
            sumX = 0f
            sumY = 0f
        }
        last = time
        // The pager may consume part of a sideways gesture; it still counts toward the gesture's direction.
        sumX += change.scrollDelta.x
        sumY += change.scrollDelta.y
        if (change.isConsumed) return
        if (event.keyboardModifiers.isCtrlPressed || event.keyboardModifiers.isMetaPressed) return
        // The tail of the gesture that turned the page does not move the new one.
        if (turned) {
            change.consume()
            return
        }
        // Whether the page overflows decides, not how far the zoom is from its minimum (#1306).
        val overflows = state.overflows
        if (pans && overflows) {
            val moved = state.moveView(Offset(-change.scrollDelta.x * step, -change.scrollDelta.y * step))
            // A gesture that moved the page does not turn it too, even once the page stops at its edge.
            if (moved != Offset.Zero) {
                change.consume()
                armed = false
                return
            }
            // At either end of a vertical pager the container around the viewer may take it.
            if (turnsSpread == null || !vertical || runsUp || !armed || canTurn(sumY > 0f)) change.consume()
        } else if (overflows && state.isZoomed) return
        val spread = turnsSpread ?: return
        if (abs(sumY) <= abs(sumX)) return
        if (armed && vertical && !canTurn(sumY > 0f)) {
            if (runsUp) change.consume()
            return
        }
        change.consume()
        if (!armed || abs(sumY) < WHEEL_TURN_DELTA) return
        armed = false
        turned = true
        val forward = sumY > 0f
        scope.launch { state.turn(forward, spread) }
    }

    /** False at the end of the document on the side that a turn goes to. */
    private fun canTurn(forward: Boolean): Boolean {
        val spreads = state.adapter as? SpreadScrollAdapter
        if (spreads != null) return spreads.neighbourSpreadPage(forward) != null
        val slot = state.currentPage + if (forward) 1 else -1
        return slot in 0 until state.itemCount
    }
}

/**
 * Keeps [KiteDocViewState.mousePointer] on the kind of the last pointer over the view: a mouse
 * that moves or presses there, or a finger or a pen that presses. A selection holds the strip's
 * scrolling only against a finger or a pen, so a mouse keeps the wheel (#594). It reads the
 * events on the Initial pass, before the strip sees them, and consumes nothing.
 */
internal fun Modifier.kitePointerKind(state: KiteDocViewState): Modifier =
    pointerInput(state) {
        awaitPointerEventScope {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull() ?: continue
                when (change.type) {
                    PointerType.Mouse -> state.mousePointer = true
                    PointerType.Touch, PointerType.Stylus, PointerType.Eraser -> if (change.pressed) state.mousePointer = false
                }
            }
        }
    }

/** How far one wheel notch moves a page that overflows the view. */
private val WHEEL_PAN_PER_NOTCH = 64.dp

/** The quiet time after which the wheel can turn the next page. */
private const val WHEEL_TURN_PAUSE_MILLIS = 150L

/**
 * How far down or up a wheel gesture goes to turn the page: half a notch on the desktop, where a
 * trackpad sends parts of a notch. A browser reports pixels, about 100 to a notch.
 */
private const val WHEEL_TURN_DELTA = 0.5f

/** The zoom factor of one wheel notch with Ctrl or Cmd held. A trackpad sends parts of a notch. */
private const val WHEEL_ZOOM_STEP = 1.1f

/**
 * Moves the view by about one view, with [byView], or by a step along the vertical reading axis,
 * instead of turning the page (#661): a vertical strip scrolls, and the page of a pager or a
 * single page pans while it overflows the view. Returns false when nothing moved, at the edge of
 * the page or where the axis is horizontal, so the key turns the page instead.
 */
internal suspend fun KiteDocViewState.scrollWithinPage(layout: KiteDocLayout, forward: Boolean, byView: Boolean): Boolean {
    val height = viewportSize.height
    if (height <= 0) return false
    val amount = height * if (byView) PAGE_KEY_SHARE else ARROW_KEY_SHARE
    if (layout is KiteDocLayout.Continuous) {
        if (layout.orientation != Orientation.Vertical) return false
        return abs(animateStripBy(if (forward) amount else -amount)) > 0.5f
    }
    if (!overflows) return false
    val moved = panBy(Offset(0f, if (forward) -amount else amount))
    return abs(moved.y) > 0.5f
}

/** The share of the view that Page Down, Page Up and Space move, so a line of the last view stays in sight. */
private const val PAGE_KEY_SHARE = 0.9f

/** The share of the view that an arrow key moves. */
private const val ARROW_KEY_SHARE = 0.1f

/** The zoom factor of one Ctrl or Cmd with plus or minus. */
private const val KEY_ZOOM_STEP = 1.25f

/**
 * What [event] asks the view to do in [layout], or null for a key the view does not use (#411).
 * Page Down, Space and the arrow keys go forward in reading order, Page Up, Shift with Space and
 * the other arrows go back, and Home and End go to the ends. Along a vertical reading axis, Page
 * Down, Page Up, Space and the up and down arrows first scroll a strip, or pan a page taller than
 * the view, and turn only at its edge (#661). Where pages advance to the left, in
 * a horizontal layout that is reversed, the left arrow goes forward. Ctrl or Cmd
 * with plus, minus and 0 zooms in, out and back to fit. [paging] and [zooming] turn either set off.
 */
internal fun keyAction(
    event: KeyEvent,
    layout: KiteDocLayout,
    paging: Boolean,
    zooming: Boolean,
): (suspend (KiteDocViewState) -> Unit)? {
    if (event.type != KeyEventType.KeyDown) return null
    if (event.isCtrlPressed || event.isMetaPressed) {
        if (!zooming) return null
        return when (event.key) {
            Key.Equals, Key.Plus, Key.NumPadAdd -> { state -> state.animateZoomTo(state.zoom * KEY_ZOOM_STEP) }
            Key.Minus, Key.NumPadSubtract -> { state -> state.animateZoomTo(state.zoom / KEY_ZOOM_STEP) }
            Key.Zero, Key.NumPad0 -> { state -> state.resetZoom() }
            else -> null
        }
    }
    if (!paging) return null
    val spread = layout is KiteDocLayout.Spread
    val next: suspend (KiteDocViewState) -> Unit = { it.turn(forward = true, spread) }
    val previous: suspend (KiteDocViewState) -> Unit = { it.turn(forward = false, spread) }
    val (horizontal, reversed) = when (layout) {
        is KiteDocLayout.Paged -> (layout.orientation == androidx.compose.foundation.gestures.Orientation.Horizontal) to layout.reverseLayout
        is KiteDocLayout.Spread -> (layout.orientation == androidx.compose.foundation.gestures.Orientation.Horizontal) to layout.reverseLayout
        is KiteDocLayout.Continuous -> (layout.orientation == androidx.compose.foundation.gestures.Orientation.Horizontal) to layout.reverseLayout
        else -> false to false
    }
    // reverseLayout is absolute, the book's direction and not the app's (#652, #1238).
    val forwardIsLeft = horizontal && reversed
    // Along a vertical reading axis, a page taller than the view scrolls before it turns, as in a
    // browser: Page Down and Space by about one view, the arrows by a step (#661).
    fun within(forward: Boolean, byView: Boolean): suspend (KiteDocViewState) -> Unit = { state ->
        if (!state.scrollWithinPage(layout, forward, byView)) (if (forward) next else previous)(state)
    }
    return when (event.key) {
        Key.PageDown -> within(forward = true, byView = true)
        Key.DirectionDown -> within(forward = true, byView = false)
        Key.PageUp -> within(forward = false, byView = true)
        Key.DirectionUp -> within(forward = false, byView = false)
        Key.Spacebar -> within(forward = !event.isShiftPressed, byView = true)
        Key.DirectionRight -> if (forwardIsLeft) previous else next
        Key.DirectionLeft -> if (forwardIsLeft) next else previous
        Key.MoveHome -> { state -> state.animateScrollToPage(0) }
        Key.MoveEnd -> { state -> state.animateScrollToPage((state.itemCount - 1).coerceAtLeast(0)) }
        else -> null
    }
}
