package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A spread fits the width of the view, as a page of a pager can (#1239). */
@OptIn(InternalComposeUiApi::class)
class SpreadFitSceneTest {

    private fun ViewerScene.assertPlace(expected: Rect, slot: Int, name: String) {
        val at = placeOf(slot)
        assertTrue(
            listOf(at.left - expected.left, at.top - expected.top, at.right - expected.right, at.bottom - expected.bottom).all { abs(it) <= 1.5f },
            "$name: page $slot shows at $at and not at $expected",
        )
    }

    private fun ViewerScene.pageDown() {
        scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyUp))
        driver.pumpFrames(3)
    }

    /**
     * Five 100 x 200 pages in a view of 400 x 300. Two pages are 200 wide each and 400 high, so the
     * spread goes 100 below the view, and a page alone fills the width, 800 high.
     */
    @Test
    fun a_spread_fits_the_width_and_turns_at_its_end() {
        for (reverse in listOf(false, true)) for (coverAlone in listOf(false, true)) {
            val name = "reversed $reverse, cover alone $coverAlone"
            val spreads = if (coverAlone) listOf(listOf(0), listOf(1, 2), listOf(3, 4)) else listOf(listOf(0, 1), listOf(2, 3), listOf(4))
            val layout = KiteDocLayout.Spread(reverseLayout = reverse, firstPageAlone = coverAlone, fit = KitePageFit.WIDTH)
            viewerScene(KiteDocViewState(evenPdf(5, 100, 200)), 400, 300, layout = layout, zoomSpec = KiteZoomSpec(doubleTapEnabled = false)) {
                driver.pumpUntilState { state.stripSettled && state.pageGeometry.keys.toSet() == spreads[0].toSet() }
                fun assertSpread(spread: List<Int>, top: Float, step: String) {
                    if (spread.size == 1) assertPlace(Rect(0f, top, 400f, top + 800f), spread[0], "$name, $step")
                    else for ((side, slot) in (if (reverse) spread.reversed() else spread).withIndex()) {
                        assertPlace(Rect(200f * side, top, 200f * side + 200f, top + 400f), slot, "$name, $step")
                    }
                }
                val centre = Offset(200f, 150f)
                click(centre)
                driver.pumpFrames(3)
                for ((index, spread) in spreads.withIndex()) {
                    val last = if (spread.size == 1) 500f else 100f
                    assertSpread(spread, 0f, "at its start")
                    // A drag, the wheel and Page Down in turn go down the spread, to its end and no further.
                    var guard = 0
                    while (placeOf(spread[0]).top > -last + 1f) {
                        check(guard++ < 40) { "$name: spread $spread does not reach its end: ${placeOf(spread[0])}" }
                        when (index) {
                            0 -> drag(Offset(200f, 250f), Offset(200f, 130f))
                            1 -> notch(Offset(0f, 1f), centre)
                            else -> pageDown()
                        }
                        driver.pumpFrames(2)
                    }
                    assertSpread(spread, -last, "at its end")
                    assertEquals(spread[0], state.currentPage, "$name: the spread turned on the way")
                    val next = spreads.getOrNull(index + 1) ?: break
                    if (index == 0) notch(Offset(0f, 1f), centre) else pageDown()
                    driver.pumpUntilState { state.pageGeometry.keys.toSet() == next.toSet() && state.currentPage == next[0] && !state.isScrollInProgress }
                    driver.pumpFrames(10)
                }
            }
        }
    }

    /** Pages of two heights start at one top once either is taller than the view, and a low spread is centred. */
    @Test
    fun the_pages_of_a_spread_share_their_top() {
        viewerScene(KiteDocViewState(sizedPdf(100 to 200, 100 to 50, 100 to 100, 100 to 50)), 400, 300, layout = KiteDocLayout.Spread(fit = KitePageFit.WIDTH)) {
            driver.pumpUntilState { state.stripSettled && state.pageGeometry.size == 2 }
            assertPlace(Rect(0f, 0f, 200f, 400f), 0, "tall")
            assertPlace(Rect(200f, 0f, 400f, 100f), 1, "tall")
            driver.runOnUi { state.scrollToPage(2) }
            driver.pumpUntilState { state.pageGeometry.keys.toSet() == setOf(2, 3) }
            assertPlace(Rect(0f, 50f, 200f, 250f), 2, "low")
            assertPlace(Rect(200f, 100f, 400f, 200f), 3, "low")
        }
    }

    /** The bitmap of a page longer than the view covers the page down to its end. */
    @Test
    fun a_tall_spread_draws_down_to_its_end() {
        val pdf = evenPdf(2, 100, 200) { page -> flood(if (page == 0) androidx.compose.ui.graphics.Color.Red else androidx.compose.ui.graphics.Color.Blue, 100, 200) }
        viewerScene(KiteDocViewState(pdf), 400, 300, layout = KiteDocLayout.Spread(fit = KitePageFit.WIDTH)) {
            driver.pumpUntilState { state.stripSettled && state.pageGeometry.size == 2 }
            onTestUiThread { state.moveView(Offset(0f, -100f)) }
            driver.pumpUntil { shot ->
                listOf(5, 150, 295).all { y -> shot[100, y].let { it.red > 0.9f && it.blue < 0.1f } && shot[300, y].let { it.blue > 0.9f && it.red < 0.1f } }
            }
        }
    }
}
