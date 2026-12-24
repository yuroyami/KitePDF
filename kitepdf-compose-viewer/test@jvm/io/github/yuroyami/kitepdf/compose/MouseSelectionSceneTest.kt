package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import io.github.yuroyami.kitepdf.compose.EdtImageComposeScene as ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A mouse press and drag on text selects at once. It needed a press held for the long-press
 * timeout, as a finger does (#411).
 */
@OptIn(ExperimentalComposeUiApi::class)
class MouseSelectionSceneTest {

    private fun withTextPage(block: (ImageComposeScene, KiteDocViewState, SceneTestDriver) -> Unit) {
        val builder = PdfBuilder()
        builder.page(width = 200.0, height = 300.0) { text(StandardFont.Helvetica, 14.0, 20.0, 250.0, "Select these words") }
        val state = KiteDocViewState(KitePDF.open(builder.build()))
        ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged())
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            block(scene, state, driver)
        }
    }

    /** Presses at [from], moves to [to] in steps, and releases, as [type]. The text runs along display y 40 to 50. */
    private fun drag(scene: ImageComposeScene, from: Offset, to: Offset, type: PointerType) {
        val pressed = PointerButtons(isPrimaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Press, from, type = type, buttons = pressed)
        for (step in 1..6) {
            scene.sendPointerEvent(PointerEventType.Move, from + (to - from) * (step / 6f), type = type, buttons = pressed)
        }
        scene.sendPointerEvent(PointerEventType.Release, to, type = type, buttons = PointerButtons())
    }

    @Test
    fun a_mouse_drag_on_text_selects_at_once() {
        withTextPage { scene, state, driver ->
            val from = assertNotNull(state.displayToViewport(0, 21.0, 45.0))
            val to = assertNotNull(state.displayToViewport(0, 130.0, 45.0))
            drag(scene, from, to, PointerType.Mouse)
            driver.pumpFrames(3)
            val text = assertNotNull(state.selection?.text, "the mouse drag selected nothing")
            assertTrue(text.startsWith("Sel"), "selected \"$text\"")
        }
    }

    @Test
    fun a_finger_drag_does_not_select_without_the_long_press() {
        withTextPage { scene, state, driver ->
            val from = assertNotNull(state.displayToViewport(0, 21.0, 45.0))
            val to = assertNotNull(state.displayToViewport(0, 130.0, 45.0))
            drag(scene, from, to, PointerType.Touch)
            driver.pumpFrames(3)
            assertNull(state.selection)
        }
    }

    @Test
    fun a_mouse_drag_off_the_text_and_a_click_select_nothing() {
        withTextPage { scene, state, driver ->
            val blankFrom = assertNotNull(state.displayToViewport(0, 60.0, 200.0))
            val blankTo = assertNotNull(state.displayToViewport(0, 150.0, 200.0))
            drag(scene, blankFrom, blankTo, PointerType.Mouse)
            driver.pumpFrames(3)
            assertNull(state.selection, "a drag off the text selected")
            assertEquals(false, state.isSelectionActive, "a drag off the text kept the selection lock")
            val on = assertNotNull(state.displayToViewport(0, 21.0, 45.0))
            drag(scene, on, on, PointerType.Mouse)
            driver.pumpFrames(3)
            assertNull(state.selection, "a click selected")
        }
    }

    /** Five lines of 12 pt text, which run from x 20, on three pages. */
    private fun linesPdf() = evenPdf(4, 200, 300) {
        listOf("alpha beta gamma", "for1 alpha betas", "one two three four", "delta park lines").forEachIndexed { line, text ->
            text(StandardFont.Helvetica, 12.0, 20.0, 250.0 - 40 * line, text)
        }
    }

    /**
     * From the middle of the letter under a press to the middle of the letter under the release,
     * at any zoom, in any layout and at any speed: exactly the letters between, and a page that
     * stays where it is (#1369).
     */
    @Test
    fun a_mouse_drag_selects_from_the_press_and_does_not_move_the_page() {
        val cases = listOf(
            KiteDocLayout.Continuous() to listOf(1f, 2f, 3f),
            KiteDocLayout.Paged() to listOf(1f, 2f, 3f),
            KiteDocLayout.Paged(fit = KitePageFit.WIDTH) to listOf(1f, 2f),
            KiteDocLayout.Spread(reverseLayout = true) to listOf(1f, 3f),
        )
        for ((layout, zooms) in cases) for (zoom in zooms) {
            viewerScene(KiteDocViewState(linesPdf()), 400, 400, layout = layout) {
                onTestUiThread { state.setZoom(zoom) }
                driver.pumpFrames(3)
                val text = state.pageAt(0)!!.textContent()!!
                // The line nearest the middle of the view, which the zoom keeps on screen.
                val line = text.blocks.flatMap { it.lines }.minBy { line ->
                    kotlin.math.abs(onTestUiThread { state.displayToViewport(0, 100.0, (line.bounds.bottom + line.bounds.top) / 2)!!.y } - 200f)
                }
                val y = (line.bounds.bottom + line.bounds.top) / 2
                fun middleOf(char: Int) = onTestUiThread {
                    assertNotNull(state.displayToViewport(0, (line.charEdges[char] + line.charEdges[char + 1]) / 2, y))
                }
                // Off the edges of the view, where a drag moves the page on purpose (#1312).
                val shown = line.text.indices.filter { middleOf(it).x in 30f..370f && middleOf(it).y in 30f..370f }
                assertTrue(shown.size >= 6, "$layout at $zoom: only the letters $shown show")
                val first = shown.first()
                for ((from, to) in listOf(first to first + 5, first + 5 to first, first to first + 1)) for (move in listOf(1f, 4f, 12f)) {
                    val name = "$layout at $zoom, letters $from to $to, moves of $move px"
                    val pan = state.panOffset
                    val scrolled = state.currentScrollPosition
                    val a = middleOf(from)
                    val b = middleOf(to)
                    drag(a, b, steps = kotlin.math.ceil((b - a).getDistance() / move).toInt(), type = PointerType.Mouse)
                    val expected = line.text.substring(minOf(from, to), maxOf(from, to) + 1)
                    assertEquals(expected, state.selection?.text, name)
                    driver.pumpFrames(20)
                    assertEquals(pan, state.panOffset, "$name: the page moved")
                    assertEquals(scrolled, state.currentScrollPosition, "$name: the strip moved")
                    onTestUiThread { state.clearSelection() }
                }
            }
        }
    }

    /** A drag from blank paper still pans a zoomed page, and a click that shakes by a pixel is still a tap (#1369). */
    @Test
    fun a_mouse_drag_off_the_text_pans_and_a_shaky_click_taps() {
        val state = KiteDocViewState(linesPdf())
        val taps = java.util.Collections.synchronizedList(ArrayList<Offset>())
        viewerSceneOf(state, 400, 400, content = {
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), onTap = { taps += it })
        }) {
            onTestUiThread { state.setZoom(3f) }
            driver.pumpFrames(3)
            val blank = Offset(200f, 330f)
            assertNull(state.pageAt(0)!!.textContent()!!.let { text -> onTestUiThread { state.hitTestDisplay(blank) }?.let { text.charIndexAt(it.x, it.y) } })
            drag(blank, blank - Offset(100f, 0f), type = PointerType.Mouse)
            assertEquals(-100f, state.panOffset.x, 1f)
            assertNull(state.selection)
            val word = state.pageAt(0)!!.textContent()!!.blocks.flatMap { it.lines }.last()
            val on = onTestUiThread { word.charEdges.toList().map { state.displayToViewport(0, it, (word.bounds.bottom + word.bounds.top) / 2)!! } }.minBy { kotlin.math.abs(it.x - 200f) }
            assertTrue(on.x in 5f..395f && on.y in 5f..395f, "the last line is not in view: $on")
            drag(on, on + Offset(1f, 1f), steps = 1, type = PointerType.Mouse)
            driver.pumpUntilState { taps.isNotEmpty() }
            assertNull(state.selection, "a click selected")
        }
    }

    /** A selection holds the page still, and a swipe that finds it so lets the selection go (#1316). */
    @Test
    fun a_swipe_clears_a_selection() {
        for (layout in listOf(KiteDocLayout.Paged(), KiteDocLayout.Continuous())) {
            viewerScene(KiteDocViewState(linesPdf()), 400, 400, layout = layout) {
                onTestUiThread { state.setZoom(3f) }
                driver.pumpFrames(3)
                val lines = state.pageAt(0)!!.textContent()!!.blocks.flatMap { it.lines }
                val on = onTestUiThread {
                    lines.flatMap { line -> line.charEdges.toList().map { state.displayToViewport(0, it, (line.bounds.bottom + line.bounds.top) / 2)!! } }
                }.minBy { (it - Offset(200f, 200f)).getDistance() }
                drag(on, on + Offset(60f, 0f), type = PointerType.Mouse)
                assertNotNull(state.selection, "$layout: the mouse selected nothing")
                val pan = state.panOffset
                val swipe = Offset(300f, 200f) to Offset(150f, 200f)
                // Long moves: a frame of a loaded machine takes longer than a long press, which selects a word.
                drag(swipe.first, swipe.second, steps = 3)
                assertNull(state.selection, "$layout: the swipe left the selection")
                assertEquals(pan, state.panOffset, "$layout: the swipe that cleared the selection moved the page")
                drag(swipe.first, swipe.second)
                assertTrue(state.panOffset.x < pan.x - 50f, "$layout: the next swipe did not move the page")
            }
        }
    }
}
