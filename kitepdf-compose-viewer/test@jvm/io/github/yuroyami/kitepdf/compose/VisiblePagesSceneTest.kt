package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

/** KiteDocViewState.visiblePages names every page that is at least partly on screen (#901). */
class VisiblePagesSceneTest {

    /** [count] empty pages of [width] by [height] points. */
    private fun pagesPdf(count: Int, width: Int, height: Int): PdfDocument {
        val kids = (0 until count).joinToString(" ") { "${3 + it} 0 R" }
        val objects = ArrayList<String>()
        objects += "<< /Type /Catalog /Pages 2 0 R >>"
        objects += "<< /Type /Pages /Kids [$kids] /Count $count /MediaBox [0 0 $width $height] >>"
        repeat(count) { objects += "<< /Type /Page /Parent 2 0 R /Resources << >> >>" }
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = objects.mapIndexed { i, body -> sb.length.also { sb.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = sb.length
        sb.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) sb.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(sb.toString().encodeToByteArray())
    }

    @Test
    fun a_strip_that_shows_two_pages_names_both() {
        for (spec in listOf<KiteRenderSpec>(KiteRenderSpec.Rasterized(), KiteRenderSpec.Vectorized())) {
            // Square pages are 400 by 400 slots in a 400 by 600 viewport: page 0 and half of page 1 show.
            val state = KiteDocViewState(pagesPdf(6, 200, 200))
            val (scene, driver) = drivenScene(400, 600, queued = true) {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Continuous(), renderSpec = spec)
            }
            scene.use {
                driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
                driver.pumpFrames(5)
                val name = spec::class.simpleName
                assertEquals(listOf(0, 1), state.visiblePages, name)
                driver.runOnUi { state.scrollToPage(3) }
                driver.pumpFrames(5)
                val now = state.visiblePages
                assertTrue(3 in now && 0 !in now && 1 !in now, "$name: $now")
            }
        }
    }

    @Test
    fun a_pager_names_the_page_it_rests_on() {
        val state = KiteDocViewState(pagesPdf(6, 200, 200))
        val (scene, driver) = drivenScene(300, 300, queued = true) {
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged())
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            driver.pumpFrames(5)
            assertEquals(listOf(0), state.visiblePages)
            driver.runOnUi { state.scrollToPage(4) }
            driver.pumpFrames(5)
            assertEquals(listOf(4), state.visiblePages, "a pager at rest shows one page")
        }
    }

    /** At a zoom the pages on screen are those whose rectangle meets the view, in a strip and in a spread (#1323). */
    @Test
    fun a_zoom_takes_the_pages_it_moves_off_the_screen_away() {
        val overlays = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
        fun check(name: String, state: KiteDocViewState, scene: ViewerScene, width: Int, height: Int, expected: List<Int>) {
            scene.driver.pumpFrames(5)
            val view = androidx.compose.ui.geometry.Rect(0f, 0f, width.toFloat(), height.toFloat())
            val met = onTestUiThread { state.pageGeometry.keys.sorted() }.filter { scene.placeOf(it).overlaps(view) }
            assertEquals(expected, met, "$name: the rectangles")
            assertEquals(expected, onTestUiThread { state.visiblePages }, "$name: visiblePages")
            assertEquals(expected, overlays.filterValues { it }.keys.sorted(), "$name: isOnScreen")
        }
        fun show(state: KiteDocViewState, width: Int, height: Int, layout: KiteDocLayout, block: ViewerScene.() -> Unit) {
            overlays.clear()
            viewerSceneOf(state, width, height, content = {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = layout, pageSpacing = 0.dp, pageOverlay = {
                    overlays[pageIndex] = isOnScreen
                    androidx.compose.runtime.DisposableEffect(pageIndex) { onDispose { overlays.remove(pageIndex) } }
                })
            }, block = block)
        }
        val strip = KiteDocViewState(evenPdf(8, 320, 180))
        show(strip, 320, 640, KiteDocLayout.Continuous()) {
            check("strip", strip, this, 320, 640, listOf(0, 1, 2, 3))
            onTestUiThread { strip.setZoom(4f) }
            check("strip at 4", strip, this, 320, 640, listOf(1, 2))
        }
        val spread = KiteDocViewState(evenPdf(4, 200, 300))
        show(spread, 400, 300, KiteDocLayout.Spread(offscreenPages = 0)) {
            check("spread", spread, this, 400, 300, listOf(0, 1))
            onTestUiThread {
                spread.setZoom(4f)
                spread.panBy(Offset(-10_000f, 0f))
            }
            check("spread at 4", spread, this, 400, 300, listOf(1))
        }
    }

    /** An overlay that asks whether its page is on screen composes when the answer changes, and not in every frame of a pan (#1323). */
    @Test
    fun a_pan_composes_no_overlay_that_asks_whether_its_page_shows() {
        for (layout in listOf(KiteDocLayout.Continuous(), KiteDocLayout.Paged())) {
            var composed = 0
            val state = KiteDocViewState(evenPdf(4, 400, 600))
            viewerSceneOf(state, 400, 600, content = {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = layout, pageOverlay = {
                    composed++
                    if (isOnScreen && pageIndex in state.visiblePages) androidx.compose.foundation.layout.Spacer(Modifier)
                })
            }) {
                onTestUiThread { state.setZoom(3f) }
                driver.pumpFrames(60)
                val before = composed
                repeat(50) {
                    onTestUiThread { state.panBy(Offset(-3f, -2f)) }
                    driver.pumpFrames(1)
                }
                assertTrue(composed - before <= 1, "$layout: ${composed - before} compositions in 50 frames")
            }
        }
    }
}
