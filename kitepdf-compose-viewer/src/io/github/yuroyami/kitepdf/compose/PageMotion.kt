package io.github.yuroyami.kitepdf.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KiteMotion
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.kiteWarn
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The clock and the motion of one page that moves, such as an animated SVG (#1378). The state of
 * the viewer keeps it for as long as it shows the document, so a page that scrolls away and comes
 * back is where its time has gone to meanwhile, as in a browser. Used on the composition's thread.
 */
internal class PageMotion(private var given: KiteMotion) {

    /** What the page does now: what the document says, and what a tap made of it. */
    var motion: KiteMotion by mutableStateOf(given)
        private set

    /** The frame on screen in a slot that draws bitmaps, or null before the first and while no slot shows the page. */
    var bitmap: ImageBitmap? by mutableStateOf(null)

    /** The page of the frame on screen in a slot that draws vectors. */
    var frame: KitePage? by mutableStateOf(null)

    /** The page as it stays, once nothing moves any more, else null. */
    var still: KitePage? by mutableStateOf(null)

    /** How long the last draw in the scene took, in milliseconds. */
    var drawMillis: Long = 0L

    private var zero: Long? = null
    private var last = 0L

    /** The document gives [now]. The same as before keeps what taps did, and another one starts from what the scripts made. */
    fun update(now: KiteMotion) {
        if (now === given) return
        given = now
        motion = now
    }

    fun tapped(next: KiteMotion) {
        motion = next
    }

    /** The time of the page at the frame [frameMillis] of the screen. It never runs back, not even on another screen with another clock. */
    fun timeAt(frameMillis: Long): Long {
        motion.currentMillis?.let { last = it; return it }
        val start = zero ?: frameMillis.also { zero = it }
        val time = frameMillis - start
        if (time < last) { zero = frameMillis - last; return last }
        last = time
        return time
    }

    /** The time the page was last asked for. */
    fun timeNow(): Long = motion.currentMillis ?: last

    /**
     * Draws the page again with [draw] each time it changes after [shown], the time that is on screen,
     * while [visible]. A frame that takes long is finished and shown, and the next one is that of
     * the time it is then, so a heavy picture drops frames and never falls behind. Nothing is asked
     * of the screen while nothing changes. It ends when the caller is cancelled or a draw fails.
     */
    suspend fun play(shown: Long, visible: () -> Boolean, draw: suspend (KitePage) -> Boolean) {
        var time = shown
        while (true) {
            val playing = motion
            // A schedule of thousands of parts is not for the thread of the app.
            val next = withContext(kitepdfRasterDispatcher()) {
                try {
                    playing.nextChange(time)
                } catch (failure: Throwable) {
                    if (failure is CancellationException) throw failure
                    kiteWarn { "motion: the next change of a page is not known: $failure" }
                    null
                }
            }
            backOnComposeThread()
            if (next == null) {
                still = playing.at(time)
                try {
                    snapshotFlow { motion }.first { it !== playing }
                    backOnComposeThread()
                } finally {
                    still = null
                }
            }
            snapshotFlow(visible).first { it }
            backOnComposeThread()
            var now = timeAt(withFrameMillis { it })
            if (next != null) {
                if (next - now > LONG_WAIT_MS) {
                    withTimeoutOrNull(next - now - LONG_WAIT_MS / 2) { snapshotFlow { motion }.first { it !== playing } }
                    backOnComposeThread()
                    now = timeAt(withFrameMillis { it })
                }
                while (motion === playing && now < next) now = timeAt(withFrameMillis { it })
                if (!visible()) continue
            }
            time = now
            val began = TimeSource.Monotonic.markNow()
            if (!draw(motion.at(time))) return
            // Where a draw holds the thread of the app, the app gets as much time as the picture.
            val took = maxOf(drawMillis, if (rastersOnUiThread) began.elapsedNow().inWholeMilliseconds else 0L)
            if (took > FRAME_MS) {
                delay(took.coerceAtMost(MAX_REST_MS))
                backOnComposeThread()
            }
        }
    }

    private companion object {
        /** A change later than this is waited for without frames, so a picture that blinks once a second lets the screen rest. */
        const val LONG_WAIT_MS = 50L

        /** A draw shorter than this leaves the frame enough time for the app. */
        const val FRAME_MS = 8L
        const val MAX_REST_MS = 500L
    }
}

/** The most clocks a viewer keeps: more than any layout shows pages at once. */
internal const val MAX_MOTIONS = 64

/** The motion of [page] when the viewer plays it, or null for one that stands still. It looks at the document off the main thread. */
internal suspend fun KiteDocViewState.playedMotionOf(page: KitePage): PageMotion? {
    // No PDF page moves, and one look at the pool for each would hold its raster up.
    if (!playsAnimations || page is PdfPage) return null
    val found = withContext(kitepdfRasterDispatcher()) {
        try {
            page.motion
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            kiteWarn { "motion: a page does not say how it moves: $failure" }
            null
        }
    }
    backOnComposeThread()
    return keepMotion(page, found)
}

/** Plays the motion of [page] in a slot that draws it as vectors: each change draws the slot again (#1378). */
@Composable
internal fun PlayedVectorMotion(state: KiteDocViewState, page: KitePage, pageIndex: Int, contentVersion: Int) {
    LaunchedEffect(state, page, contentVersion) {
        // The slot brings the content back itself, and a page without it does not say how it moves.
        while (!page.isContentLoaded) {
            delay(CONTENT_POLL_MS)
            backOnComposeThread()
        }
        val moving = state.playedMotionOf(page) ?: return@LaunchedEffect
        val visible = { pageIndex in state.visiblePages }
        snapshotFlow(visible).first { it }
        backOnComposeThread()
        val shown = moving.timeAt(withFrameMillis { it })
        moving.frame = moving.motion.at(shown)
        moving.play(shown, visible) { frame -> moving.frame = frame; true }
    }
}

/**
 * Gives the moving page under [offset] a tap, which may start an animation, and runs [then] with
 * whether it did (#1378). A page that stands still, or that the scripts of the document look after,
 * runs [then] at once.
 */
internal fun tapMotion(state: KiteDocViewState, scope: CoroutineScope, offset: Offset, scripted: Boolean, then: (Boolean) -> Unit) {
    val hit = if (scripted || !state.playsAnimations) null else state.hitTestDisplay(offset)
    val moving = hit?.let { state.pageAt(it.pageIndex) }?.let(state::motionKeptOf) ?: return then(false)
    scope.launch {
        val before = moving.motion
        val time = moving.timeAt(withFrameMillis { it })
        val after = withContext(kitepdfRasterDispatcher()) {
            try {
                before.tapped(hit.x, hit.y, time)
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                kiteWarn { "motion: a tap on a page failed: $failure" }
                null
            }
        }
        backOnComposeThread()
        if (after != null) moving.tapped(after)
        then(after != null)
    }
}
