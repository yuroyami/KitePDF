package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import io.github.yuroyami.kitepdf.compose.EdtImageComposeScene as ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import androidx.compose.foundation.gestures.Orientation

/**
 * A pan on a zoomed page goes on after the finger lifts, and in a pager a drag past the edge of
 * a zoomed page turns the page. The pan stopped dead, and the reader had to zoom out to turn (#410).
 */
class ZoomedPanSceneTest {

    /** [count] 200 x 300 pages. */
    private fun pagesPdf(count: Int): PdfDocument {
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        fun add(body: String) {
            offsets.add(sb.length)
            sb.append("${offsets.size} 0 obj\n$body\nendobj\n")
        }
        add("<< /Type /Catalog /Pages 2 0 R >>")
        add("<< /Type /Pages /Kids [${(0 until count).joinToString(" ") { "${it + 3} 0 R" }}] /Count $count /MediaBox [0 0 200 300] >>")
        repeat(count) { add("<< /Type /Page /Parent 2 0 R /Resources << >> >>") }
        val xref = sb.length
        sb.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) sb.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(sb.toString().encodeToByteArray())
    }

    private var clock = 1_000L

    /** A finger drag from [fromX] to [toX] at y 150, [steps] moves of [msPerStep] each, and a release. */
    private fun drag(scene: ImageComposeScene, fromX: Float, toX: Float, steps: Int, msPerStep: Long) {
        scene.sendPointerEvent(PointerEventType.Press, Offset(fromX, 150f), timeMillis = clock, type = PointerType.Touch)
        for (step in 1..steps) {
            clock += msPerStep
            scene.sendPointerEvent(PointerEventType.Move, Offset(fromX + (toX - fromX) * step / steps, 150f), timeMillis = clock, type = PointerType.Touch)
        }
        scene.sendPointerEvent(PointerEventType.Release, Offset(toX, 150f), timeMillis = clock, type = PointerType.Touch)
    }

    private fun withZoomedPager(
        direction: LayoutDirection = LayoutDirection.Ltr,
        userScrollEnabled: Boolean = true,
        zoomSpec: KiteZoomSpec = KiteZoomSpec(),
        layout: KiteDocLayout.Paged = KiteDocLayout.Paged(),
        block: (ImageComposeScene, KiteDocViewState, SceneTestDriver) -> Unit,
    ) {
        val state = KiteDocViewState(pagesPdf(3))
        ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = layout, userScrollEnabled = userScrollEnabled, zoomSpec = zoomSpec)
            }
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            onTestUiThread { state.setZoom(3f) }
            driver.pumpFrames(5)
            block(scene, state, driver)
        }
    }

    @Test
    fun a_quick_pan_goes_on_after_the_finger_lifts() {
        withZoomedPager { scene, state, driver ->
            drag(scene, 150f, 100f, steps = 5, msPerStep = 8)
            val atRelease = state.panOffset.x
            driver.pumpFrames(20)
            assertTrue(state.panOffset.x < atRelease - 5f, "the pan stopped at ${atRelease}: ${state.panOffset.x}")
            assertEquals(0, state.currentPage)
        }
    }

    @Test
    fun a_press_stops_a_fling() {
        withZoomedPager { scene, state, driver ->
            drag(scene, 150f, 100f, steps = 5, msPerStep = 8)
            driver.pumpFrames(2)
            scene.sendPointerEvent(PointerEventType.Press, Offset(100f, 150f), timeMillis = clock, type = PointerType.Touch)
            driver.pumpFrames(2)
            val held = state.panOffset
            driver.pumpFrames(20)
            assertEquals(held, state.panOffset, "the fling went on under the finger")
            scene.sendPointerEvent(PointerEventType.Release, Offset(100f, 150f), timeMillis = clock, type = PointerType.Touch)
        }
    }

    @Test
    fun a_drag_past_the_edge_of_a_zoomed_page_turns_it() {
        withZoomedPager { scene, state, driver ->
            // The page is 600 px wide at zoom 3, so the pan reaches the right edge 200 px from the centre.
            drag(scene, 190f, 10f, steps = 30, msPerStep = 30)
            driver.pumpFrames(30)
            assertEquals(0, state.currentPage, "a drag inside the page turned it")
            drag(scene, 190f, 10f, steps = 30, msPerStep = 30)
            driver.pumpUntilState { state.currentPage == 1 }
            assertEquals(1, state.currentPage)
        }
    }

    @Test
    fun in_a_right_to_left_pager_a_drag_past_the_left_edge_turns_forward() {
        // A right-to-left book pages to the left, in a right-to-left app as in any other (#652).
        withZoomedPager(LayoutDirection.Rtl, layout = KiteDocLayout.Paged(reverseLayout = true)) { scene, state, driver ->
            drag(scene, 10f, 190f, steps = 30, msPerStep = 30)
            driver.pumpFrames(30)
            drag(scene, 10f, 190f, steps = 30, msPerStep = 30)
            driver.pumpUntilState { state.currentPage == 1 }
            assertEquals(1, state.currentPage)
        }
    }

    /** With userScrollEnabled false, a drag past the edge pans but never turns the page (#650). */
    @Test
    fun with_user_scroll_off_a_drag_past_the_edge_does_not_turn() {
        withZoomedPager(userScrollEnabled = false) { scene, state, driver ->
            drag(scene, 190f, 10f, steps = 30, msPerStep = 30)
            driver.pumpFrames(30)
            val panned = state.panOffset.x
            assertTrue(panned < -50f, "the drag did not pan the page: $panned")
            drag(scene, 190f, 10f, steps = 30, msPerStep = 30)
            driver.pumpFrames(60)
            assertEquals(0, state.currentPage, "a drag turned the page with user scroll off")
        }
    }

    /** With userScrollEnabled false, the wheel still pans a page that overflows (#650). */
    @Test
    fun with_user_scroll_off_the_wheel_still_pans() {
        withZoomedPager(userScrollEnabled = false) { scene, state, driver ->
            val before = state.panOffset.y
            onTestUiThread {
                scene.sendPointerEvent(
                    androidx.compose.ui.input.pointer.PointerEventType.Scroll, androidx.compose.ui.geometry.Offset(100f, 150f),
                    scrollDelta = androidx.compose.ui.geometry.Offset(0f, 1f),
                    type = androidx.compose.ui.input.pointer.PointerType.Mouse,
                )
            }
            driver.pumpFrames(10)
            assertTrue(state.panOffset.y < before - 1f, "the wheel did not pan: ${state.panOffset.y}")
            assertEquals(0, state.currentPage)
        }
    }

    /** A page the reader cannot pan does not hold the swipe, so a drag still turns it (#648). */
    @Test
    fun with_pan_off_a_zoomed_page_still_swipes() {
        val spec = KiteZoomSpec(pinchEnabled = false, doubleTapEnabled = false, panEnabled = false, maxZoom = 4f)
        withZoomedPager(zoomSpec = spec) { scene, state, driver ->
            drag(scene, 190f, 10f, steps = 20, msPerStep = 10)
            driver.pumpUntilState { state.currentPage == 1 }
        }
    }

    /** A swipe down a zoomed page that drifts to the side scrolls the page and never turns it (#1303). */
    @Test
    fun a_slanted_drag_across_the_pager_scrolls_and_does_not_turn() {
        // The drag, and the pan that puts the page at the edge the drift goes past.
        for ((orientation, drift) in listOf(Orientation.Horizontal to Offset(-80f, 0f), Orientation.Vertical to Offset(0f, -80f))) {
            val horizontal = orientation == Orientation.Horizontal
            val along = if (horizontal) Offset(0f, -240f) else Offset(-170f, 0f)
            viewerScene(KiteDocViewState(evenPdf(4, 200, 300)), 200, 300, layout = KiteDocLayout.Paged(orientation)) {
                onTestUiThread {
                    state.setZoom(6f)
                    state.panBy(if (horizontal) Offset(-10_000f, 10_000f) else Offset(10_000f, -10_000f))
                }
                driver.pumpFrames(3)
                val before = state.panOffset
                drag(Offset(185f, 280f), Offset(185f, 280f) + along + drift)
                driver.pumpFrames(60)
                assertEquals(0, state.currentPage, "$orientation: a drag across the pager turned the page")
                val moved = state.panOffset - before
                assertTrue(if (horizontal) moved.y < -200f else moved.x < -130f, "$orientation: the drag did not scroll the page: $moved")
            }
        }
    }

    /** Past the edge of a zoomed page, a drag brings in the page that a swipe at fit brings in (#1322). */
    @Test
    fun a_drag_past_the_edge_turns_as_a_swipe_at_fit_does() {
        val layouts = listOf(Orientation.Horizontal, Orientation.Vertical).flatMap { orientation ->
            listOf(false, true).flatMap { reversed ->
                listOf(KiteDocLayout.Paged(orientation, reverseLayout = reversed), KiteDocLayout.Spread(orientation, reverseLayout = reversed))
            }
        }
        for (layout in layouts) {
            val horizontal = (layout as? KiteDocLayout.Paged)?.orientation == Orientation.Horizontal ||
                (layout as? KiteDocLayout.Spread)?.orientation == Orientation.Horizontal
            val from = if (horizontal) Offset(195f, 150f) else Offset(100f, 290f)
            val to = if (horizontal) Offset(5f, 150f) else Offset(100f, 10f)
            val landed = listOf(1f, 3f).map { zoom ->
                var page = -1
                viewerScene(KiteDocViewState(evenPdf(9, 200, 300), initialPage = 4), 200, 300, layout = layout) {
                    onTestUiThread {
                        state.setZoom(zoom)
                        state.panBy(if (horizontal) Offset(-10_000f, 0f) else Offset(0f, -10_000f))
                    }
                    driver.pumpFrames(3)
                    drag(from, to)
                    driver.pumpUntilState { !state.isScrollInProgress && state.currentPage != 4 }
                    page = state.currentPage
                }
                page
            }
            assertEquals(landed[0], landed[1], "$layout: a swipe at fit lands on page ${landed[0]}, a drag past the edge on ${landed[1]}")
        }
    }

    /** With userScrollEnabled false, a drag and the wheel move a strip inside the page on screen only (#1316). */
    @Test
    fun with_user_scroll_off_a_zoomed_strip_moves_inside_its_page() {
        for (orientation in listOf(Orientation.Vertical, Orientation.Horizontal)) {
            for (direction in LayoutDirection.entries) {
                val vertical = orientation == Orientation.Vertical
                // A page of the shape of the view fills it on both axes.
                viewerScene(
                    KiteDocViewState(evenPdf(5, 200, 300), initialPage = 2), 200, 300,
                    layout = KiteDocLayout.Continuous(orientation), userScrollEnabled = false, direction = direction,
                ) {
                    val name = "$orientation $direction"
                    onTestUiThread { state.setZoom(2f) }
                    driver.pumpFrames(3)
                    fun edges() = placeOf(2).let { if (vertical) it.top to it.bottom else it.left to it.right }
                    val length = if (vertical) 300f else 200f
                    val before = edges().first
                    val towardStart = if (vertical) Offset(0f, 100f) else Offset(100f, 0f)
                    drag(Offset(60f, 100f), Offset(60f, 100f) + towardStart)
                    assertTrue(edges().first > before + 40f, "$name: the drag did not move the page: from $before to ${edges().first}")
                    repeat(6) { drag(Offset(60f, 100f), Offset(60f, 100f) + towardStart) }
                    driver.pumpFrames(30)
                    assertEquals(0f, edges().first, 1.5f, "$name: the drag did not stop at the start of the page")
                    repeat(8) { drag(Offset(160f, 200f), Offset(160f, 200f) - towardStart) }
                    driver.pumpFrames(30)
                    assertEquals(length, edges().second, 1.5f, "$name: the drag did not stop at the end of the page")
                    // The wheel moves it too, and stops at the same edges.
                    val spin = if (vertical) Offset(0f, -1f) else Offset(-1f, 0f)
                    notch(spin, Offset(100f, 150f))
                    driver.pumpFrames(5)
                    assertTrue(edges().second > length + 20f, "$name: the wheel did not move the page: ${edges()}")
                    repeat(20) { notch(spin, Offset(100f, 150f)) }
                    driver.pumpFrames(30)
                    assertEquals(0f, edges().first, 1.5f, "$name: the wheel did not stop at the start of the page")
                    assertEquals(2, state.currentPage, "$name: the strip left its page")
                }
            }
        }
    }

    /** Two drags that find the page at its end are no double tap, and one is no tap, but a click after one is (#1316). */
    @Test
    fun a_drag_that_moves_nothing_is_no_tap() {
        val state = KiteDocViewState(evenPdf(1, 200, 300))
        val taps = ArrayList<Offset>()
        viewerSceneOf(state, 200, 300, content = {
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), userScrollEnabled = false, onTap = { taps += it })
        }) {
            repeat(3) { drag(Offset(60f, 100f), Offset(60f, 200f), steps = 3) }
            click(Offset(100f, 150f))
            driver.pumpUntilState { taps.isNotEmpty() }
            driver.pumpFrames(30)
            assertEquals(listOf(Offset(100f, 150f)), taps)
            assertEquals(1f, state.zoom, "the drags zoomed the page")
        }
    }

    /** With userScrollEnabled false, a strip of pages that fit the view stays where it is (#1316). */
    @Test
    fun with_user_scroll_off_a_strip_at_fit_does_not_scroll() {
        viewerScene(KiteDocViewState(evenPdf(5, 200, 300), initialPage = 2), 200, 300, userScrollEnabled = false) {
            val before = placeOf(2)
            drag(Offset(100f, 250f), Offset(100f, 50f))
            notch(Offset(0f, 3f), Offset(100f, 150f))
            driver.pumpFrames(30)
            assertEquals(before, placeOf(2))
        }
    }

    /** The first click after a pan is a tap, also where the pan ended (#1316). */
    @Test
    fun a_click_where_a_drag_ended_is_a_tap() {
        for (type in listOf(PointerType.Mouse, PointerType.Touch)) {
            for (layout in listOf(KiteDocLayout.Paged(), KiteDocLayout.Continuous())) {
                val state = KiteDocViewState(evenPdf(2, 200, 300))
                val taps = java.util.Collections.synchronizedList(ArrayList<Offset>())
                viewerSceneOf(state, 200, 300, content = {
                    KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = layout, onTap = { taps += it })
                }) {
                    onTestUiThread { state.setZoom(3f) }
                    driver.pumpFrames(3)
                    val end = Offset(60f, 150f)
                    drag(Offset(160f, 150f), end, type = type)
                    assertTrue(state.panOffset.x < -50f, "$type $layout: the drag did not pan: ${state.panOffset}")
                    click(end, type)
                    driver.pumpUntilState { taps.isNotEmpty() }
                    driver.pumpFrames(30)
                    assertEquals(listOf(end), taps.toList(), "$type $layout")
                    assertEquals(3f, state.zoom, "$type $layout: the drag and the click zoomed the page")
                }
            }
        }
    }

    /** With userScrollEnabled false, a zoomed strip of unequal pages keeps the page on screen, and can go back in it (#1316). */
    @Test
    fun with_user_scroll_off_a_strip_of_unequal_pages_stays_in_its_page() {
        for (start in 0..2) {
            for (wheel in listOf(false, true)) {
                val state = KiteDocViewState(sizedPdf(595 to 842, 842 to 595, 595 to 842), initialPage = start)
                viewerScene(state, 1200, 800, userScrollEnabled = false) {
                    val name = "page $start with the ${if (wheel) "wheel" else "finger"}"
                    onTestUiThread { state.setZoom(2f) }
                    driver.pumpFrames(3)
                    fun atCentre() = onTestUiThread { state.hitTestDisplay(Offset(600f, 400f)) }?.pageIndex
                    val shown = atCentre()!!
                    fun move(up: Boolean) = repeat(16) {
                        if (wheel) notch(Offset(0f, if (up) -4f else 4f), Offset(600f, 400f))
                        else drag(Offset(600f, if (up) 150f else 650f), Offset(600f, if (up) 650f else 150f), steps = 5)
                        driver.pumpFrames(2)
                        assertEquals(shown, atCentre(), "$name: the strip left its page")
                    }
                    move(up = true)
                    assertEquals(0f, placeOf(shown).top, 1.5f, "$name: the start of the page")
                    move(up = false)
                    assertEquals(800f, placeOf(shown).bottom, 1.5f, "$name: the end of the page")
                    move(up = true)
                    assertEquals(0f, placeOf(shown).top, 1.5f, "$name: back at the start of the page")
                }
            }
        }
    }
}
