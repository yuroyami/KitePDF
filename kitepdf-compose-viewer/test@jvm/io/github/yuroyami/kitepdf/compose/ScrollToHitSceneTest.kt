package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteSearchHit
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.text.search
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlinx.coroutines.async
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Going to a search hit brings the hit itself into view, and not only its page (#1311). */
class ScrollToHitSceneTest {

    private val layouts = listOf(
        KiteDocLayout.Continuous(), KiteDocLayout.Continuous(fit = KitePageFit.PAGE),
        KiteDocLayout.Continuous(Orientation.Horizontal), KiteDocLayout.Continuous(Orientation.Horizontal, reverseLayout = true),
        KiteDocLayout.Paged(), KiteDocLayout.Paged(fit = KitePageFit.WIDTH), KiteDocLayout.Paged(Orientation.Vertical, reverseLayout = true, fit = KitePageFit.WIDTH),
        KiteDocLayout.Spread(), KiteDocLayout.Spread(reverseLayout = true),
    )

    /** Six pages with "invoice" and a digit near each corner. */
    private fun invoices(width: Int, height: Int): PdfDocument = evenPdf(6, width, height) {
        val right = width - 80.0
        text(StandardFont.Helvetica, 12.0, 10.0, height - 20.0, "invoice1")
        text(StandardFont.Helvetica, 12.0, right, height - 20.0, "invoice2")
        text(StandardFont.Helvetica, 12.0, 10.0, 10.0, "invoice3")
        text(StandardFont.Helvetica, 12.0, right, 10.0, "invoice4")
    }

    private fun ViewerScene.shown(hit: KiteSearchHit): Rect? = onTestUiThread {
        state.slotOf(hit.location!!)?.let { state.displayRectToViewport(it, hit.quads.first()) }
    }

    private fun Rect.inside(width: Int, height: Int) = left >= -1f && top >= -1f && right <= width + 1f && bottom <= height + 1f

    @Test
    fun a_hit_at_each_corner_comes_into_view() {
        // Small views: the bitmaps of a zoomed page are native memory that the heap does not feel.
        for ((page, view) in listOf((595 to 842) to (500 to 300), (595 to 842) to (180 to 350), (300 to 1500) to (180 to 350))) {
            val document = invoices(page.first, page.second)
            val hits = document.search("invoice").toList().filter { it.location!!.page in listOf(0, 3, 5) }
            assertEquals(12, hits.size)
            for (layout in layouts) for (zoom in listOf(1f, 2.5f)) {
                viewerScene(KiteDocViewState(document), view.first, view.second, layout = layout, zoomSpec = KiteZoomSpec(resetZoomOnPageChange = false)) {
                    onTestUiThread { state.setZoom(zoom) }
                    for (hit in hits + hits.take(4).reversed()) {
                        driver.runOnUi { state.scrollTo(hit) }
                        driver.pumpFrames(2)
                        val name = "$page in $view, $layout at $zoom, ${hit.location} ${hit.quads.first()}"
                        val place = shown(hit)
                        assertTrue(place != null && place.inside(view.first, view.second), "$name: $place")
                        // It shows now, so the same call moves nothing.
                        val pan = state.panOffset
                        val scroll = state.currentScrollPosition
                        driver.runOnUi { state.scrollTo(hit) }
                        driver.pumpFrames(1)
                        assertEquals(pan, state.panOffset, "$name: the pan moved")
                        assertEquals(scroll, state.currentScrollPosition, "$name: the strip moved")
                    }
                }
            }
        }
    }

    @Test
    fun an_animated_call_gets_there_too() {
        val document = invoices(595, 842)
        val hits = document.search("invoice").toList()
        for (layout in layouts) {
            viewerScene(KiteDocViewState(document), 360, 300, layout = layout, zoomSpec = KiteZoomSpec(resetZoomOnPageChange = false)) {
                onTestUiThread { state.setZoom(2f) }
                for (hit in listOf(hits[3], hits[14], hits[23], hits[0])) {
                    driver.runOnUi { state.scrollTo(hit, animate = true) }
                    driver.pumpUntilState { !state.isScrollInProgress }
                    driver.pumpFrames(3)
                    val place = shown(hit)
                    assertTrue(place != null && place.inside(360, 300), "$layout, ${hit.location} ${hit.quads.first()}: $place")
                }
            }
        }
    }

    /** A place on the page works as a hit does, and a small move is enough for one just outside. */
    @Test
    fun a_rectangle_moves_the_view_as_little_as_it_takes() {
        viewerScene(KiteDocViewState(evenPdf(4, 200, 600)), 200, 300, direction = LayoutDirection.Rtl) {
            val rect = KiteRectangle(20.0, 310.0, 60.0, 330.0)
            driver.runOnUi { state.scrollTo(KiteLocation(0, 0), rect) }
            driver.pumpFrames(2)
            // 330 at the bottom of a view of 300, with a margin of 15.
            assertEquals(-45f, placeOf(0).top, 1.5f)
            driver.runOnUi { state.scrollTo(KiteLocation(0, 9), rect) }
            driver.pumpFrames(2)
            assertEquals(3, state.currentPage, "a page that is gone goes to the nearest one")
        }
    }

    /** A bookmark into a long page shows the line of its letter, and one at the top of a page its top. */
    @Test
    fun a_flow_bookmark_shows_its_line() {
        val body = (0 until 60).joinToString("") { "<p style=\"margin: 0 0 10px 0\">Paragraph number $it of the chapter.</p>" }
        fun book() = EpubDocument.open(multiSpineEpub(listOf("<p>First</p>", body)), EpubSettings(pageWidth = 300.0, pageHeight = 2_000.0, margin = 20.0))
        for (layout in listOf(KiteDocLayout.Continuous(), KiteDocLayout.Paged(fit = KitePageFit.WIDTH))) {
            val document = book()
            viewerScene(KiteDocViewState(document), 300, 400, layout = layout) {
                driver.pumpUntilState { state.isComplete }
                val hit = document.search("number 41").first()
                val range = assertNotNullRange(document, hit)
                driver.runOnUi { state.scrollTo(KiteBookmark.Flow(range.chapter, range.charOffset)) }
                driver.pumpFrames(3)
                val place = shown(hit)
                assertTrue(place != null && place.top in 0f..400f, "$layout: $place")
                driver.runOnUi { state.scrollTo(KiteBookmark.Flow(1, 0)) }
                driver.pumpFrames(3)
                assertEquals(0f, placeOf(state.currentPage).top, 1f, "$layout")
            }
        }
    }

    private fun assertNotNullRange(document: EpubDocument, hit: KiteSearchHit): KiteBookmark.Flow {
        val text = document.page(hit.location!!).textContent()!!
        val quad = hit.quads.first()
        val at = text.charIndexAt((quad.left + 1), (quad.top + quad.bottom) / 2)!!
        return document.textRangeOf(hit.location!!, at, at)!!.start
    }

    /** A call before a view shows the document is not lost: the first frames show the hit, and not only its page. */
    @Test
    fun a_hit_asked_for_before_there_is_a_view_shows_when_it_appears() {
        val document = invoices(595, 842)
        val hits = document.search("invoice").toList()
        for (layout in layouts) for (zoom in listOf(1f, 2.5f)) for (hit in listOf(hits[15], hits[12], hits[3])) {
            val state = KiteDocViewState(document)
            kotlinx.coroutines.runBlocking {
                state.scrollTo(hit)
                state.setZoom(zoom)
            }
            viewerScene(state, 360, 300, layout = layout, zoomSpec = KiteZoomSpec(resetZoomOnPageChange = false)) {
                val name = "$layout at $zoom, ${hit.location} ${hit.quads.first()}"
                val place = shown(hit)
                assertTrue(place != null && place.inside(360, 300), "$name: $place")
                assertEquals(zoom, state.zoom, name)
                // It was for the first view only.
                driver.runOnUi { state.scrollToPage(0) }
                driver.pumpFrames(5)
                assertEquals(0, state.currentPage, name)
            }
        }
    }

    /** A later navigation replaces the hit that waits for a view. */
    @Test
    fun a_later_navigation_replaces_a_hit_that_waits() {
        val document = invoices(595, 842)
        for (layout in listOf(KiteDocLayout.Continuous(), KiteDocLayout.Paged(fit = KitePageFit.WIDTH))) {
            val state = KiteDocViewState(document)
            kotlinx.coroutines.runBlocking {
                state.scrollTo(document.search("invoice").toList()[15])
                state.scrollToPage(3)
            }
            viewerScene(state, 360, 300, layout = layout) { assertEquals(0f, placeOf(3).top, 1f, "$layout") }
        }
    }

    /** A chapter that lands before the target while the view flies to a letter does not end the call (#629). */
    @Test
    fun an_animated_call_survives_a_chapter_that_lands() {
        val body = (0 until 40).joinToString("") { "<p style=\"margin: 0 0 10px 0\">Paragraph number $it of the chapter.</p>" }
        for (layout in listOf(KiteDocLayout.Continuous(), KiteDocLayout.Paged(fit = KitePageFit.WIDTH))) for (toHit in listOf(false, true)) {
            val book = EpubDocument.open(multiSpineEpub(List(8) { body }), EpubSettings(pageWidth = 300.0, pageHeight = 1_000.0, margin = 20.0))
            val document = LatchedDocument(book, held = 1)
            book.prepareChapter(6)
            val hit = book.search("number 31").first { it.location!!.chapter == 6 }
            val state = KiteDocViewState(document)
            viewerScene(state, 300, 400, layout = layout) {
                val call = onTestUiThread {
                    kotlinx.coroutines.CoroutineScope(TestUiDispatcher).async {
                        if (toHit) state.scrollTo(hit, animate = true) else state.scrollTo(assertNotNullRange(book, hit), animate = true)
                    }
                }
                driver.pumpUntilState { state.isScrollInProgress || call.isCompleted }
                document.release()
                driver.pumpUntilState { call.isCompleted }
                kotlinx.coroutines.runBlocking { call.await() }
                driver.pumpUntilState { state.isComplete }
                driver.pumpFrames(5)
                val place = shown(hit)
                assertTrue(place != null && place.inside(300, 400), "$layout, to a hit $toHit: $place")
            }
        }
    }
}
