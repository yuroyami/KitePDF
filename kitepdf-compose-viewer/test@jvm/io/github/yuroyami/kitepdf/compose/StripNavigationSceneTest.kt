package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where a navigation puts its page in a strip, and which page is the current one there. */
class StripNavigationSceneTest {

    private val vertical = KiteDocLayout.Continuous()
    private val sideways = KiteDocLayout.Continuous(orientation = Orientation.Horizontal)

    /** Runs [block] on the UI thread and lets the strip come to rest. */
    private fun ViewerScene.go(block: suspend () -> Unit) {
        driver.runOnUi { block() }
        driver.pumpUntilState { !state.isScrollInProgress }
        driver.pumpFrames(3)
    }

    @OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
    private fun ViewerScene.press(key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        driver.pumpFrames(2)
        driver.pumpUntilState { !state.isScrollInProgress }
        driver.pumpFrames(60)
    }

    /** The page, or where it starts along the strip. */
    private fun leading(place: Rect, layout: KiteDocLayout.Continuous, width: Int): Float = when {
        layout.orientation == Orientation.Vertical -> place.top
        layout.reverseLayout -> width - place.right
        else -> place.left
    }

    /** Next and previous go one page in every place of a strip with several pages on screen (#1317). */
    @Test
    fun next_and_previous_go_one_page_with_several_on_screen() {
        val cases = listOf(
            Triple(evenPdf(8, 320, 180), vertical, 320 to 640),
            // A4 pages, two and a half on screen.
            Triple(evenPdf(8, 424, 600), sideways, 1000 to 600),
        )
        for ((document, layout, size) in cases) for (animated in listOf(true, false)) {
            val state = KiteDocViewState(document)
            viewerSceneOf(state, size.first, size.second, content = {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = layout, pageSpacing = 0.dp)
            }) {
                val name = "${layout.orientation}, animated $animated"
                assertEquals(0, state.currentPage, "$name: at the start")
                for (page in 1..7) {
                    go { if (animated) state.nextPage() else state.scrollToPage(page) }
                    assertEquals(page, state.currentPage, "$name: next to $page")
                    assertTrue(page in state.visiblePages, "$name: page $page is not on screen: ${state.visiblePages}")
                }
                for (page in 6 downTo 0) {
                    go { if (animated) state.previousPage() else state.scrollToPage(page) }
                    assertEquals(page, state.currentPage, "$name: back to $page")
                }
                assertEquals(0, state.visiblePages.first(), name)
            }
        }
    }

    /** The current page follows the reader's own scroll too: the page at the top, once half of it shows. */
    @Test
    fun the_current_page_is_the_first_that_shows_by_half() {
        val low = KiteDocViewState(evenPdf(8, 320, 180), initialPage = 3)
        viewerSceneOf(low, 320, 640, content = {
            KiteDocView(state = low, modifier = Modifier.fillMaxSize(), pageSpacing = 0.dp)
        }) {
            assertEquals(3, state.currentPage)
            go { state.scrollTo(KiteScrollPosition(state.locationOf(1)!!, 80)) }
            assertEquals(1, state.currentPage)
            go { state.scrollTo(KiteScrollPosition(state.locationOf(1)!!, 100)) }
            assertEquals(2, state.currentPage)
        }
        // With one page and a part of the next on screen, it is the page across the centre.
        viewerScene(KiteDocViewState(evenPdf(6, 200, 300)), 200, 300) {
            go { state.scrollTo(KiteScrollPosition(state.locationOf(2)!!, 140)) }
            assertEquals(2, state.currentPage)
            go { state.scrollTo(KiteScrollPosition(state.locationOf(2)!!, 170)) }
            assertEquals(3, state.currentPage)
        }
    }

    /** A bookmark that is saved and opened over and over stays on its page (#1301). */
    @Test
    fun a_bookmark_does_not_drift_from_open_to_open() {
        val chapter = (0 until 24).joinToString("") { "<p style=\"break-after: page; margin: 0\">Page $it of the chapter</p>" }
        val cases: List<Triple<String, () -> KiteDocument, KiteBookmark>> = listOf(
            Triple("landscape PDF", { evenPdf(20, 320, 180) }, KiteBookmark.Page(5)),
            Triple("portrait PDF", { evenPdf(20, 320, 414) }, KiteBookmark.Page(5)),
            Triple("EPUB", { shortPagedBook(chapter) }, KiteBookmark.Page(5)),
        )
        for ((name, open, start) in cases) {
            var mark = start
            val seen = ArrayList<Int>()
            repeat(5) {
                val state = KiteDocViewState(open(), mark)
                viewerScene(state, 320, 640) {
                    driver.pumpUntilState { state.isComplete && state.currentPage > 0 }
                    driver.pumpFrames(5)
                    seen += state.visiblePages.first { page -> placeOf(page).bottom > 1f }
                    mark = onTestUiThread { state.currentBookmark() }
                }
            }
            assertEquals(List(5) { 5 }, seen, name)
        }
    }

    private fun shortPagedBook(body: String): KiteDocument = io.github.yuroyami.kitepdf.epub.EpubDocument.open(
        multiSpineEpub(listOf(body)),
        io.github.yuroyami.kitepdf.epub.EpubSettings(pageWidth = 320.0, pageHeight = 200.0),
    )

    /** Every navigation puts the leading edge of its page at the edge of the view, at every zoom (#1325). */
    @Test
    fun a_navigation_shows_the_page_from_its_edge_at_any_zoom() {
        for (layout in listOf(vertical, sideways, sideways.copy(reverseLayout = true), vertical.copy(contentPadding = PaddingValues(top = 20.dp)))) for (zoom in listOf(1f, 2f, 4f)) {
            val edge = if (layout.contentPadding.calculateTopPadding() > 0.dp) 20f else 0f
            viewerScene(KiteDocViewState(evenPdf(8, 200, 300)), 200, 300, layout = layout) {
                fun check(page: Int, call: String) {
                    assertEquals(edge, leading(placeOf(page), layout, 200), 2f, "$layout at $zoom: $call")
                    assertEquals(page, state.currentPage, "$layout at $zoom: current after $call")
                }
                onTestUiThread { state.setZoom(zoom) }
                driver.pumpFrames(3)
                go { state.scrollToPage(3) }
                check(3, "scrollToPage")
                go { state.animateScrollToPage(5) }
                check(5, "animateScrollToPage")
                go { state.nextPage() }
                check(6, "nextPage")
                go { state.previousPage() }
                check(5, "previousPage")
                go { state.scrollTo(KiteBookmark.Page(2)) }
                check(2, "scrollTo a bookmark")
                go { state.scrollToPagePoint(4, 0.0, animate = true) }
                check(4, "a link to the top of a page")
                go { state.scrollToPage(0) }
                check(0, "scrollToPage(0)")
                go { state.animateScrollToPage(2) }
                go { state.animateScrollToPage(0) }
                check(0, "animateScrollToPage(0)")
            }
        }
    }

    /** At the end of a zoomed strip the last page still comes to the edge as far as the strip goes (#1325). */
    @Test
    fun the_page_keys_reach_both_ends_of_a_zoomed_strip() {
        for (zoom in listOf(1f, 2f, 4f)) {
            viewerScene(KiteDocViewState(evenPdf(4, 200, 300)), 200, 300) {
                drag(Offset(100f, 150f), Offset(100f, 150f), steps = 1)
                onTestUiThread { state.setZoom(zoom) }
                driver.pumpFrames(3)
                press(Key.MoveEnd)
                assertEquals(0f, placeOf(3).top, 2f, "zoom $zoom: End")
                repeat(8) { press(Key.PageDown) }
                assertEquals(300f, placeOf(3).bottom, 2f, "zoom $zoom: Page Down at the end")
                press(Key.MoveHome)
                assertEquals(0f, placeOf(0).top, 2f, "zoom $zoom: Home")
                press(Key.PageDown)
                assertEquals(-270f, placeOf(0).top, 2f, "zoom $zoom: Page Down")
                repeat(3) { press(Key.PageUp) }
                assertEquals(0f, placeOf(0).top, 2f, "zoom $zoom: Page Up at the start")
            }
        }
    }

    /** The first frame of a view whose smallest zoom is above 1 shows the start of the start page (#1325). */
    @Test
    fun a_view_that_opens_zoomed_shows_the_top_of_its_page() {
        for (start in listOf(0, 3, 7)) for (spec in listOf(KiteZoomSpec(minZoom = 2f), KiteZoomSpec(minZoom = 3f))) {
            val state = KiteDocViewState(evenPdf(8, 200, 300) { page -> flood(if (page == start) Color.Green else Color.Red, 200, 300) }, initialPage = start)
            val (scene, driver) = drivenScene(200, 300, queued = true) {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), zoomSpec = spec, renderSpec = KiteRenderSpec.Vectorized())
            }
            scene.use {
                // The place is right from the first layout on, before any effect of the view has run.
                val tops = ArrayList<Float>()
                repeat(4) {
                    driver.pumpFrames(1)
                    onTestUiThread { state.pageRectToViewport(start, state.pageAt(start)!!.pageBox()) }?.let { tops += it.top }
                }
                assertTrue(tops.isNotEmpty() && tops.all { kotlin.math.abs(it) <= 1f }, "page $start at ${spec.minZoom}: $tops")
            }
        }
    }

    private fun io.github.yuroyami.kitepdf.core.KitePage.pageBox() =
        io.github.yuroyami.kitepdf.core.KiteRectangle(0.0, 0.0, displayWidth, displayHeight)

    /** A scroll position of a zoomed strip goes back to the same view, in the same state and in a new one (#1325). */
    @Test
    fun a_scroll_position_of_a_zoomed_strip_comes_back() {
        viewerScene(KiteDocViewState(evenPdf(8, 200, 300)), 200, 300) {
            go { state.scrollTo(KiteScrollPosition(state.locationOf(3)!!, 200)) }
            onTestUiThread { state.setZoom(2f) }
            driver.pumpFrames(3)
            val before = placeOf(4)
            val saved = onTestUiThread { state.currentScrollPosition }
            go { state.scrollToPage(6) }
            go { state.scrollTo(saved) }
            assertEquals(before.top, placeOf(4).top, 2f)
        }
    }

    /** The next page of a sideways strip is where reverseLayout puts it, whatever the app's direction is (#1238). */
    @Test
    fun a_sideways_strip_runs_as_the_book_does() {
        for (direction in LayoutDirection.entries) for (reversed in listOf(false, true)) {
            val name = "$direction, reversed $reversed"
            val layout = sideways.copy(reverseLayout = reversed)
            var mark: KiteBookmark? = null
            // Pages 100 px wide in a view of 250 px.
            viewerScene(KiteDocViewState(evenPdf(8, 100, 300)), 250, 300, layout = layout, direction = direction) {
                val step = placeOf(1).left - placeOf(0).left
                assertTrue(if (reversed) step < -90f else step > 90f, "$name: page 1 is $step px from page 0")
                assertEquals(0f, leading(placeOf(0), layout, 250), 1f, name)
                go { state.scrollToPage(3) }
                assertEquals(0f, leading(placeOf(3), layout, 250), 1f, "$name: scrollToPage")
                drag(Offset(100f, 150f), Offset(100f, 150f), steps = 1)
                press(if (reversed) Key.DirectionLeft else Key.DirectionRight)
                assertEquals(4, state.currentPage, "$name: the arrow forward")
                press(if (reversed) Key.DirectionRight else Key.DirectionLeft)
                press(if (reversed) Key.DirectionRight else Key.DirectionLeft)
                assertEquals(2, state.currentPage, "$name: the arrow back")
                mark = onTestUiThread { state.currentBookmark() }
                // A drag moves the pages with the finger.
                val before = placeOf(2).left
                drag(Offset(100f, 150f), Offset(if (reversed) 160f else 40f, 150f))
                driver.pumpFrames(30)
                assertTrue(if (reversed) placeOf(3).left > before - 100f else placeOf(3).left < before + 100f, "$name: the drag went the wrong way")
            }
            viewerScene(KiteDocViewState(evenPdf(8, 100, 300), mark!!), 250, 300, layout = layout, direction = direction) {
                driver.pumpFrames(5)
                assertEquals(0f, leading(placeOf(2), layout, 250), 1f, "$name: the bookmark")
                assertEquals(2, state.currentPage, "$name: the bookmark")
            }
        }
    }
}
