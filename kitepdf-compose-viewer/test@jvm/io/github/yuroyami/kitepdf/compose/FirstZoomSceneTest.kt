package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals

/** The zoom a view starts with: the one the host asked for before it, and never that of another document. */
class FirstZoomSceneTest {

    /** A zoom set before the view takes the range of the view's spec, not the default 1 to 8 (#1313). */
    @Test
    fun a_zoom_set_before_the_view_clamps_into_the_range_of_the_view() {
        val cases = listOf(
            Triple(20f, KiteZoomSpec(maxZoom = 32f), 20f),
            Triple(50f, KiteZoomSpec(maxZoom = 32f), 32f),
            Triple(0.5f, KiteZoomSpec(minZoom = 0.25f), 0.5f),
            Triple(6f, KiteZoomSpec(maxZoom = 3f), 3f),
            Triple(3f, KiteZoomSpec(), 3f),
        )
        for ((asked, spec, expected) in cases) forBothEffectOrders { queued ->
            val state = KiteDocViewState(evenPdf(2, 200, 300))
            onTestUiThread { state.setZoom(asked) }
            val (scene, driver) = drivenScene(200, 300, queued) {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), zoomSpec = spec)
            }
            scene.use {
                driver.pumpFrames(5)
                assertEquals(expected, state.zoom, "asked for $asked in ${spec.minZoom}..${spec.maxZoom}")
            }
        }
    }

    /** A zoom asked for is spent once: a reset before the view, or a later change of the spec, does not bring it back. */
    @Test
    fun a_zoom_taken_back_before_the_view_stays_away() {
        val state = KiteDocViewState(evenPdf(2, 200, 300))
        var spec by mutableStateOf(KiteZoomSpec(maxZoom = 10f))
        onTestUiThread {
            state.setZoom(20f)
            state.resetZoom()
        }
        val (scene, driver) = drivenScene(200, 300, queued = true) {
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), zoomSpec = spec)
        }
        scene.use {
            driver.pumpFrames(5)
            assertEquals(1f, state.zoom)
            onTestUiThread { state.setZoom(20f) }
            assertEquals(10f, state.zoom)
            spec = KiteZoomSpec(maxZoom = 32f)
            driver.pumpFrames(5)
            assertEquals(10f, state.zoom, "a zoom the view clamped came back with a wider range")
        }
    }

    /** The first bitmaps of a new state are made for its own zoom, not for the one the old state had (#1307). */
    @Test
    fun a_new_state_renders_at_its_own_zoom_from_the_start() {
        for (saved in listOf(1f, 3f)) forBothEffectOrders { queued ->
            val rendered = java.util.Collections.synchronizedList(ArrayList<Pair<Int, Int>>())
            var state by mutableStateOf(KiteDocViewState(evenPdf(3, 200, 300)))
            val (scene, driver) = drivenScene(200, 300, queued) {
                KiteDocView(
                    state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(),
                    onPageRendered = { page, image -> rendered += page to image.width },
                )
            }
            scene.use {
                driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
                onTestUiThread { state.setZoom(6f) }
                driver.pumpUntilState { rendered.any { it.second > 1000 } }
                driver.pumpFrames(20)
                rendered.clear()
                val next = KiteDocViewState(evenPdf(3, 200, 300))
                onTestUiThread {
                    next.setZoom(saved)
                    state = next
                }
                driver.pumpUntilState { rendered.map { it.first }.toSet() == setOf(0, 1) }
                driver.pumpFrames(60)
                val width = if (saved == 1f) 200 else 672
                assertEquals(listOf(0 to width, 1 to 200), rendered.sortedBy { it.first }, "the new document at zoom $saved")
            }
        }
    }
}
