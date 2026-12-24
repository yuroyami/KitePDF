package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.javascript.SvgScriptRunner
import io.github.yuroyami.kitepdf.svg.SvgDocument
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The scripts of a standalone SVG in `KiteDocView` (#1377): a tap, a timer and a link reach the screen and the app. */
@OptIn(ExperimentalComposeUiApi::class)
class SvgScriptSceneTest {

    private val runners = ArrayList<SvgScriptRunner>()

    @AfterTest
    fun closeRunners() {
        runners.forEach { it.close() }
    }

    private fun open(content: String): Pair<SvgDocument, SvgScriptRunner> {
        val document = SvgDocument.open("""<svg xmlns="http://www.w3.org/2000/svg" width="300" height="200">$content</svg>""".encodeToByteArray())
        return document to SvgScriptRunner(document).also { runners += it }
    }

    private fun isRed(pixels: PixelMap, at: Offset): Boolean = pixels[at.x.toInt(), at.y.toInt()].let { it.red > 0.8f && it.green < 0.2f && it.blue < 0.2f }
    private fun isBlue(pixels: PixelMap, at: Offset): Boolean = pixels[at.x.toInt(), at.y.toInt()].let { it.blue > 0.8f && it.red < 0.2f && it.green < 0.2f }

    @Test
    fun a_tap_on_a_shape_runs_its_script_on_screen() = forBothEffectOrders { queued ->
        val (document, scripts) = open(
            """<rect id="band" width="300" height="60" fill="#f00"/><circle cx="50" cy="140" r="30" fill="#0f0" onclick="document.getElementById('band').setAttribute('fill', '#00f')"/>""",
        )
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            val band = assertNotNull(state.displayRectToViewport(0, KiteRectangle(0.0, 0.0, 300.0, 60.0))).center
            val button = assertNotNull(state.displayRectToViewport(0, KiteRectangle(20.0, 110.0, 80.0, 170.0))).center
            driver.pumpUntil { isRed(it, band) }
            scene.sendPointerEvent(PointerEventType.Press, button, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, button, type = PointerType.Touch)
            driver.pumpUntil { isBlue(it, band) }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
    }

    @Test
    fun a_timer_moves_a_shape_on_screen_by_itself() = forBothEffectOrders { queued ->
        val (document, scripts) = open(
            """<rect width="300" height="200" fill="#f00"/><rect id="r" width="100" height="200" fill="#00f"/>
            <script>setTimeout(function () { document.getElementById('r').setAttribute('x', 200); }, 200);</script>""",
        )
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            val right = assertNotNull(state.displayRectToViewport(0, KiteRectangle(200.0, 0.0, 300.0, 200.0))).center
            driver.pumpUntil { isBlue(it, right) }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
    }

    @Test
    fun a_script_that_grows_the_svg_grows_the_page_on_screen() = forBothEffectOrders { queued ->
        val (document, scripts) = open(
            """<rect width="100%" height="100%" fill="#f00"/><script>setTimeout(function () { document.documentElement.setAttribute('height', 300); }, 200);</script>""",
        )
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            driver.pumpUntilState { state.displayRectToViewport(0, KiteRectangle(0.0, 0.0, 300.0, 300.0))?.let { it.height in 295f..305f } == true && state.pageGeometry.values.any { it.height > 295f } }
            val low = assertNotNull(state.displayRectToViewport(0, KiteRectangle(0.0, 240.0, 300.0, 300.0))).center
            driver.pumpUntil { isRed(it, low) }
        }
    }
}
