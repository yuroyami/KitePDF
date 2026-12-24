package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.svg.SvgDocument
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An animated SVG moves in the viewer, alone and in a book, and the viewer draws nothing while it stands still (#1378). */
@OptIn(ExperimentalComposeUiApi::class)
class SvgMotionSceneTest {

    /** How often a page was drawn. */
    private val draws = AtomicInteger()

    private fun rasterized(slow: Long = 0) = KiteRenderSpec.Rasterized(canvasDecorator = { canvas -> draws.incrementAndGet(); Thread.sleep(slow); canvas })
    private fun vector() = KiteRenderSpec.Vectorized(canvasDecorator = { canvas -> draws.incrementAndGet(); canvas })

    private fun svg(animation: String) = SvgDocument.open(
        """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200"><rect width="200" height="200" fill="#f00">$animation</rect></svg>""".encodeToByteArray(),
    )

    /** The first change comes after the fade that brings the page in, and stays long: a scene runs three times as fast as the clock on the wall, which the viewer sleeps by. */
    private val once = """<set attributeName="fill" to="#0f0" begin="1s" dur="5s"/><set attributeName="fill" to="#00f" begin="6s"/>"""
    private val always = """<animate attributeName="fill" values="#f00;#0f0" calcMode="discrete" dur="0.4s" repeatCount="indefinite"/>"""

    private fun PixelMap.centre(): Color = this[width / 2, height / 2]
    private fun Color.isRed() = red > 0.8f && green < 0.3f && blue < 0.3f
    private fun Color.isGreen() = green > 0.8f && red < 0.3f && blue < 0.3f
    private fun Color.isBlue() = blue > 0.8f && red < 0.3f && green < 0.3f

    private fun show(document: KiteDocument, queued: Boolean, render: KiteRenderSpec, animate: Boolean = true, body: (EdtImageComposeScene, SceneTestDriver) -> Unit) {
        lateinit var state: KiteDocViewState
        draws.set(0)
        val (scene, driver) = drivenScene(200, 200, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), renderSpec = render)
        }
        scene.use {
            state.animateImages = animate
            body(scene, driver)
        }
    }

    /** The scene asks for no frame and draws no page while [frames] pass. */
    private fun rests(scene: EdtImageComposeScene, driver: SceneTestDriver, frames: Int = 40) {
        // The frames that the viewer still needs to open the page, which have breaks between them.
        var quiet = 0
        driver.pumpUntilState { quiet = if (scene.hasInvalidations()) 0 else quiet + 1; quiet > 60 }
        val before = draws.get()
        repeat(frames) {
            driver.pumpFrames(1)
            assertTrue(!scene.hasInvalidations(), "frame $it of a page at rest asks for another")
        }
        assertEquals(before, draws.get(), "a page at rest is not drawn")
    }

    private fun playsAndEnds(document: () -> KiteDocument, render: KiteRenderSpec) = forBothEffectOrders { queued ->
        show(document(), queued, render) { scene, driver ->
            driver.pumpUntil { it.centre().isRed() }
            driver.pumpUntil { it.centre().isGreen() }
            driver.pumpUntil { it.centre().isBlue() }
            rests(scene, driver)
            assertTrue(driver.pumpFrames(1).toComposeImageBitmap().toPixelMap().centre().isBlue(), "the last frame stays")
        }
    }

    @Test
    fun an_svg_drawn_as_bitmaps_moves_and_then_rests() = playsAndEnds({ svg(once) }, rasterized())

    @Test
    fun an_svg_drawn_as_vectors_moves_and_then_rests() = playsAndEnds({ svg(once) }, vector())

    @Test
    fun an_svg_in_the_text_of_a_book_moves_and_then_rests() = playsAndEnds(
        {
            val body = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200" style="display:block"><rect width="200" height="200" fill="#f00">$once</rect></svg>"""
            EpubDocument.open(multiSpineEpub(listOf(body)), EpubSettings(pageWidth = 200.0, pageHeight = 200.0, margin = 0.0))
        },
        rasterized(),
    )

    /** No frame shows the paper between two of the pictures. */
    @Test
    fun an_endless_animation_loops_without_a_gap() = forBothEffectOrders { queued ->
        show(svg(always), queued, rasterized()) { _, driver ->
            driver.pumpUntil { it.centre().isGreen() }
            repeat(3) {
                for (red in listOf(true, false)) driver.pumpUntil { pixels ->
                    val c = pixels.centre()
                    assertTrue(c.isRed() || c.isGreen(), "a frame shows $c")
                    if (red) c.isRed() else c.isGreen()
                }
            }
        }
    }

    /** Each picture is finished and shown, though the next is due before that. */
    @Test
    fun an_svg_that_draws_slowly_still_moves() = forBothEffectOrders { queued ->
        show(svg("""<animate attributeName="x" values="0;1" dur="1s" repeatCount="indefinite"/>$once"""), queued, rasterized(slow = 120)) { _, driver ->
            driver.pumpUntil { it.centre().isGreen() || it.centre().isBlue() }
            driver.pumpUntil { it.centre().isBlue() }
        }
    }

    @Test
    fun with_animation_off_the_first_picture_stays() = forBothEffectOrders { queued ->
        for (render in listOf(rasterized(), vector())) show(svg(always), queued, render, animate = false) { scene, driver ->
            driver.pumpUntil { it.centre().isRed() }
            rests(scene, driver)
        }
    }

    @Test
    fun an_animation_that_waits_for_a_tap_rests_until_it() = forBothEffectOrders { queued ->
        for (render in listOf(rasterized(), vector())) {
            show(svg("""<set attributeName="fill" to="#0f0" begin="click"/>"""), queued, render) { scene, driver ->
                driver.pumpUntil { it.centre().isRed() }
                rests(scene, driver)
                scene.sendPointerEvent(PointerEventType.Press, Offset(100f, 100f), type = PointerType.Mouse, buttons = PointerButtons(isPrimaryPressed = true))
                scene.sendPointerEvent(PointerEventType.Release, Offset(100f, 100f), type = PointerType.Mouse, buttons = PointerButtons())
                driver.pumpUntil { it.centre().isGreen() }
                rests(scene, driver)
            }
        }
    }
}
