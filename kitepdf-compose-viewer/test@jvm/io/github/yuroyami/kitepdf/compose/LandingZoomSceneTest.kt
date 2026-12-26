package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.geometry.Offset
import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals

/** A navigation returns once its page has landed, with the reset of the zoom and the pan behind it (#1324). */
class LandingZoomSceneTest {

    private val calls: List<Pair<String, suspend KiteDocViewState.() -> Unit>> = listOf(
        "scrollToPage" to { scrollToPage(4) },
        "animateScrollToPage" to { animateScrollToPage(4) },
        "scrollTo" to { scrollTo(KiteLocation(0, 4)) },
        "nextPage" to { nextPage() },
    )

    @Test
    fun a_zoom_and_a_pan_after_a_navigation_stay() {
        for (layout in listOf(KiteDocLayout.Paged(), KiteDocLayout.Spread(), KiteDocLayout.Continuous())) for (resets in listOf(true, false)) for ((name, call) in calls) {
            val start = if (layout is KiteDocLayout.Spread) 1 else 0
            viewerScene(
                KiteDocViewState(evenPdf(8, 200, 300), initialPage = start), 200, 300,
                layout = layout, zoomSpec = KiteZoomSpec(resetZoomOnPageChange = resets),
            ) {
                driver.runOnUi {
                    state.call()
                    state.setZoom(3f)
                    state.panBy(Offset(-40f, -70f))
                }
                driver.pumpFrames(40)
                val case = "$layout, reset $resets, $name"
                assertEquals(3f, state.zoom, case)
                // A spread of two pages this size is 200 by 150, so at zoom 3 it moves by 75 up and down.
                val pan = if (layout is KiteDocLayout.Continuous) Offset(-40f, 0f) else Offset(-40f, -70f)
                assertEquals(pan, state.panOffset, case)
            }
        }
    }

    /** The zoom that a page turn leaves behind goes as before: with a jump, a turn and a swipe. */
    @Test
    fun a_change_of_page_still_resets_the_zoom() {
        for (layout in listOf(KiteDocLayout.Paged(), KiteDocLayout.Spread())) for (resets in listOf(true, false)) {
            viewerScene(KiteDocViewState(evenPdf(8, 200, 300)), 200, 300, layout = layout, zoomSpec = KiteZoomSpec(resetZoomOnPageChange = resets)) {
                for (turn in 0..2) {
                    onTestUiThread {
                        state.setZoom(3f)
                        state.panBy(Offset(-10_000f, -20f))
                    }
                    driver.pumpFrames(2)
                    val from = state.currentPage
                    when (turn) {
                        0 -> driver.runOnUi { state.scrollToPage(from + 2) }
                        1 -> driver.runOnUi { state.animateScrollToPage(from + 2) }
                        else -> drag(Offset(195f, 150f), Offset(5f, 150f))
                    }
                    driver.pumpUntilState { state.currentPage != from && !state.isScrollInProgress }
                    driver.pumpFrames(5)
                    val name = "$layout, reset $resets, turn $turn"
                    assertEquals(if (resets) 1f else 3f, state.zoom, name)
                    assertEquals(Offset.Zero, state.panOffset, name)
                }
            }
        }
    }
}
