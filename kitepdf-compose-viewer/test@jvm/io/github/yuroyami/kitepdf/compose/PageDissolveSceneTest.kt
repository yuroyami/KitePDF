package io.github.yuroyami.kitepdf.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A new bitmap of a page covers the old one, and what is behind the page never shows through the
 * two of them. A crossfade let a quarter of it through halfway (#1302).
 */
class PageDissolveSceneTest {

    /**
     * Shows a red page over black, runs [change], and checks the red in the middle in every frame
     * until a fade after it must be over. [change] gives a check that says when the new bitmap landed.
     */
    private fun staysOpaque(queued: Boolean, paper: Color, least: Float, change: (KiteDocViewState, set: (KiteRenderSpec) -> Unit) -> Unit) {
        val document = evenPdf(1, 200, 300) { flood(Color.Red, 200, 300) }
        val state = KiteDocViewState(document)
        var spec by mutableStateOf<KiteRenderSpec>(KiteRenderSpec.Rasterized())
        var rasters = 0
        val (scene, driver) = drivenScene(200, 300, queued) {
            KiteDocView(
                state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), renderSpec = spec,
                colors = KiteDocViewColors(pageBackground = paper, viewportBackground = Color.Black),
                onPageRendered = { _, _ -> rasters++ },
            )
        }
        scene.use {
            driver.pumpUntil { it[100, 150].red > 0.98f }
            driver.pumpFrames(30)
            val before = onTestUiThread { rasters }
            onTestUiThread { change(state) { spec = it } }
            var after = 0
            var frames = 0
            while (after < 30 && frames < 3_000) {
                val red = driver.pumpFrames(1).toComposeImageBitmap().toPixelMap()[100, 150].red
                assertTrue(red >= least, "frame $frames shows a red of $red")
                frames++
                if (onTestUiThread { rasters } > before) after++
            }
            assertTrue(after == 30, "no new bitmap came, so this test shows nothing")
        }
    }

    @Test
    fun the_page_stays_opaque_when_a_zoom_settles() = forBothEffectOrders { queued ->
        staysOpaque(queued, Color.White, 0.98f) { state, _ -> state.setZoom(2f) }
    }

    @Test
    fun the_page_stays_opaque_when_the_render_settings_change() = forBothEffectOrders { queued ->
        staysOpaque(queued, Color.White, 0.98f) { _, set -> set(KiteRenderSpec.Rasterized(quality = 2f)) }
    }

    @Test
    fun a_translucent_paper_keeps_its_page_too() = forBothEffectOrders { queued ->
        staysOpaque(queued, Color(1f, 1f, 1f, 0.5f), 0.98f) { state, _ -> state.setZoom(2f) }
    }
}
