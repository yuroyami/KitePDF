package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The thumbnail strip follows the current page, but not under the finger of the reader (#1319). */
class ThumbnailFollowSceneTest {

    private fun withStrip(startPage: Int, direction: LayoutDirection = LayoutDirection.Ltr, block: ViewerScene.(LazyListState) -> Unit) {
        val state = KiteDocViewState(evenPdf(60, 200, 300), startPage)
        val list = LazyListState()
        viewerSceneOf(state, 300, 500, direction, content = {
            Box(Modifier.fillMaxSize()) {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged())
                KiteThumbnailStrip(state, Modifier.fillMaxWidth().height(90.dp).align(Alignment.BottomCenter), selectedBorderColor = Color.Red, listState = list)
            }
        }) { block(list) }
    }

    /** The left and the right end of the red outline in the strip, or null while there is none. */
    private fun ViewerScene.outline(): IntRange? {
        val map = pixels()
        val columns = (0 until 300).filter { x -> (412 until 498).any { y -> map[x, y].let { it.red > 0.8f && it.green < 0.3f && it.blue < 0.3f } } }
        return if (columns.isEmpty()) null else columns.first()..columns.last()
    }

    private fun ViewerScene.assertOutlined(name: String) {
        driver.pumpUntil { outline()?.let { it.first >= 1 && it.last <= 298 && it.last - it.first > 30 } == true }
        assertTrue(outline() != null, name)
    }

    @Test
    fun the_strip_shows_the_current_page_when_it_opens_and_when_the_page_changes() {
        for (direction in LayoutDirection.entries) withStrip(40, direction) { list ->
            assertOutlined("$direction: open at page 40")
            assertTrue(list.layoutInfo.visibleItemsInfo.any { it.index == 40 })
            for (page in listOf(25, 26, 27, 28, 0, 59)) {
                driver.runOnUi { state.scrollToPage(page) }
                driver.pumpUntilState { list.layoutInfo.visibleItemsInfo.any { it.index == page } && !list.isScrollInProgress }
                assertOutlined("$direction: page $page")
            }
        }
    }

    /** A page whose thumbnail shows already leaves the strip where it is. */
    @Test
    fun the_strip_holds_still_for_a_page_that_shows() {
        withStrip(0) { list ->
            driver.runOnUi { state.scrollToPage(1) }
            driver.pumpFrames(40)
            assertEquals(0 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun the_strip_stays_with_the_finger_that_drags_it() {
        withStrip(0) { list ->
            driver.pumpFrames(10)
            var x = 280f
            var clock = 50_000L
            scene.sendPointerEvent(PointerEventType.Press, Offset(x, 455f), timeMillis = clock, type = PointerType.Touch)
            fun move(by: Float) {
                x += by
                clock += 30
                scene.sendPointerEvent(PointerEventType.Move, Offset(x, 455f), timeMillis = clock, type = PointerType.Touch)
                driver.pumpFrames(1)
            }
            repeat(4) { move(-20f) }
            fun position(): Float = onTestUiThread { list.layoutInfo.visibleItemsInfo.first().let { it.index * (it.size + 8f) - it.offset } }
            val before = position()
            driver.runOnUi { state.scrollToPage(40) }
            driver.pumpFrames(30)
            assertEquals(before, position(), 0.5f, "the strip left the finger")
            repeat(4) { move(-20f) }
            assertTrue(abs(position() - before - 80f) < 1.5f, "the drag moved the strip by ${position() - before}")
            clock += 500
            scene.sendPointerEvent(PointerEventType.Move, Offset(x, 455f), timeMillis = clock, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, Offset(x, 455f), timeMillis = clock + 10, type = PointerType.Touch)
            driver.pumpFrames(10)
            // The next turn brings the strip along again.
            driver.runOnUi { state.scrollToPage(41) }
            driver.pumpUntilState { list.layoutInfo.visibleItemsInfo.any { it.index == 41 } }
        }
    }
}
