package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An animated GIF in a chapter and an animated WebP comic page play in the viewer, frame after
 * frame and loop after loop, and show their first frame with animation off (#939).
 */
class AnimatedImageSceneTest {

    /** Two 8 by 8 frames of 100 ms, red then green, looping for ever, written by Pillow. */
    private val gif = Base64.getDecoder().decode("R0lGODlhCAAIAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQECgAAACwAAAAACAAIAAAIDwABCBxIsKDBgwgTKkwYEAAh+QQFCgABACwAAAAACAAIAIEAyAAAAAAAAAAAAAAIDwABCBxIsKDBgwgTKkwYEAA7")
    private val webp = Base64.getDecoder().decode("UklGRoQAAABXRUJQVlA4WAoAAAACAAAABwAABwAAQU5JTQYAAAAAAAAAAABBTk1GKAAAAAAAAAAAAAcAAAcAAGQAAAJWUDhMDwAAAC8HwAEABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAcAAAcAAGQAAABWUDhMDwAAAC8HwAEAB1DkiP4HIqL/AQA=")

    private fun book(): EpubDocument {
        val container = """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">anim</dc:identifier></metadata>
            <manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/><item id="g" href="anim.gif" media-type="image/gif"/></manifest>
            <spine><itemref idref="c1"/></spine></package>"""
        val chapter = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body style="margin:0">""" +
            """<img src="anim.gif" alt="" style="display:block;width:200px;height:200px;image-rendering:pixelated"/></body></html>"""
        val bytes = storedZipOf(listOf(
            "mimetype" to "application/epub+zip".encodeToByteArray(),
            "META-INF/container.xml" to container.encodeToByteArray(),
            "OEBPS/content.opf" to opf.encodeToByteArray(),
            "OEBPS/c1.xhtml" to chapter.encodeToByteArray(),
            "OEBPS/anim.gif" to gif,
        ))
        return EpubDocument.open(bytes, EpubSettings(pageWidth = 200.0, pageHeight = 200.0, margin = 0.0))
    }

    private fun comic(): KiteDocument = CbzDocument.open(storedZipOf(listOf("001.webp" to webp)))

    private fun PixelMap.centre(state: KiteDocViewState): Color? {
        val rect = state.pageGeometry[0] ?: return null
        val pixels = this
        val x = rect.center.x.toInt()
        val y = rect.center.y.toInt()
        if (x !in 0 until pixels.width || y !in 0 until pixels.height) return null
        return pixels[x, y]
    }

    private fun Color.isRed() = red > 0.8f && green < 0.3f && blue < 0.3f
    private fun Color.isGreen() = green > 0.6f && red < 0.3f && blue < 0.3f

    private fun plays(document: KiteDocument, queued: Boolean, render: KiteRenderSpec = KiteRenderSpec.Rasterized()) {
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(200, 200, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), renderSpec = render)
        }
        scene.use {
            state.animateImages = true
            // Frame 1, then frame 2 after its 100 ms, then frame 1 again as the loop starts over.
            driver.pumpUntil { pixels -> pixels.centre(state)?.isRed() == true }
            driver.pumpUntil { pixels -> pixels.centre(state)?.isGreen() == true }
            driver.pumpUntil { pixels -> pixels.centre(state)?.isRed() == true }
            driver.pumpUntil { pixels -> pixels.centre(state)?.isGreen() == true }
        }
    }

    private fun staysStill(document: KiteDocument, queued: Boolean) {
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(200, 200, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged())
        }
        scene.use {
            state.animateImages = false
            driver.pumpUntil { pixels -> pixels.centre(state)?.isRed() == true }
            // Half a second of frames: the first frame stays.
            repeat(30) {
                val shown = driver.pumpFrames(1).toComposeImageBitmap().toPixelMap().centre(state)
                assertTrue(shown?.isRed() == true, "frame $it of a still viewer shows $shown")
            }
        }
    }

    @Test
    fun a_gif_in_a_chapter_plays_and_loops() = forBothEffectOrders { plays(book(), it) }

    @Test
    fun a_webp_comic_page_plays_and_loops() = forBothEffectOrders { plays(comic(), it) }

    /** A frame that is due would start the bitmap again, and none would ever show. */
    @Test
    fun a_page_that_draws_slower_than_its_frames_change_still_moves_on() = forBothEffectOrders { queued ->
        // Three frames of the image pass while the page draws once.
        val slow = KiteRenderSpec.Rasterized(canvasDecorator = { canvas -> Thread.sleep(330); canvas })
        plays(comic(), queued, slow)
    }

    /** A frame that comes before the fade of the last one ends must not keep that one, or memory grows for as long as the page shows. */
    @Test
    fun a_fast_animation_keeps_only_the_last_bitmaps() = forBothEffectOrders { queued ->
        val document = comic()
        val drawn = java.util.concurrent.CopyOnWriteArrayList<java.lang.ref.WeakReference<Any>>()
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(200, 200, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(
                state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), renderSpec = KiteRenderSpec.Rasterized(cacheBudgetBytes = 0),
                onPageRendered = { _, image -> drawn += java.lang.ref.WeakReference<Any>(image) },
            )
        }
        scene.use {
            state.animateImages = true
            driver.pumpUntil { drawn.size >= 24 }
            var held = drawn.size
            // The collector may need more than one round for what was drawn last.
            driver.pumpUntil { System.gc(); held = drawn.count { it.get() != null }; held <= 6 }
            assertTrue(held <= 6, "$held of ${drawn.size} bitmaps are still held")
        }
    }

    /** The animation waited for a bitmap of the page, which no slot made any more. */
    @Test
    fun a_page_goes_on_when_the_viewer_changes_how_it_draws() = forBothEffectOrders { queued ->
        val document = comic()
        lateinit var state: KiteDocViewState
        var render by mutableStateOf<KiteRenderSpec>(KiteRenderSpec.Rasterized())
        val (scene, driver) = drivenScene(200, 200, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), renderSpec = render)
        }
        scene.use {
            state.animateImages = true
            for (spec in listOf(KiteRenderSpec.Rasterized(), KiteRenderSpec.Vectorized(), KiteRenderSpec.Rasterized())) {
                driver.pumpUntil { pixels -> pixels.centre(state)?.isGreen() == true }
                render = spec
                driver.pumpUntil { pixels -> pixels.centre(state)?.isRed() == true }
                driver.pumpUntil { pixels -> pixels.centre(state)?.isGreen() == true }
            }
        }
    }

    @Test
    fun with_animation_off_both_show_their_first_frame() = forBothEffectOrders { queued ->
        staysStill(book(), queued)
        staysStill(comic(), queued)
    }

    /** A GIF of [frames] frames of [side] by [side] pixels, 100 ms each, that takes a moment to decode. */
    private fun longGif(frames: Int, side: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            repeat(frames) { frame ->
                val image = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
                for (y in 0 until side) for (x in 0 until side) image.setRGB(x, y, if ((x xor y) + frame and 32 == 0) 0xFF0000 else 0x00C800)
                writer.writeToSequence(IIOImage(image, null, null), null)
            }
            writer.endWriteSequence()
        }
        writer.dispose()
        return out.toByteArray()
    }

    @Test
    fun a_page_that_leaves_while_its_frames_decode_keeps_none() = forBothEffectOrders { queued ->
        val document = CbzDocument.open(storedZipOf(listOf("001.gif" to longGif(15, 1000), "002.webp" to webp, "003.webp" to webp, "004.webp" to webp, "005.webp" to webp)))
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(200, 200, queued) {
            state = rememberKiteDocViewState(document)
            KiteDocView(state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(offscreenPages = 0))
        }
        scene.use {
            onTestUiThread { state.animateImages = false }
            driver.pumpUntil { 0 in state.pageGeometry }
            driver.pumpFrames(10)
            val animation = onTestUiThread { state.pageAt(0)!!.animations.single() }
            onTestUiThread { state.animateImages = true }
            driver.pumpFrames(2)
            assertFalse(animation.isPrepared, "the frames decoded before the page could leave, so this test shows nothing")
            driver.runOnUi { state.scrollToPage(3) }
            driver.pumpUntilState { 0 !in state.pageGeometry }
            // Longer than the whole decode takes.
            repeat(100) {
                driver.pumpFrames(1)
                Thread.sleep(10)
            }
            assertFalse(animation.isPrepared, "the page left, and its frames stay in memory")
            assertEquals(0L, animation.frameBytes)
        }
    }

    @Test
    fun a_playing_page_shows_only_the_colours_of_its_frames() = forBothEffectOrders { queued ->
        // Over black, so whatever lets the background through is darker than both frames (#1302).
        val state = KiteDocViewState(comic())
        val (scene, driver) = drivenScene(200, 200, queued) {
            KiteDocView(state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), colors = KiteDocViewColors(viewportBackground = Color.Black))
        }
        scene.use {
            onTestUiThread { state.animateImages = true }
            driver.pumpUntil { pixels -> pixels.centre(state)?.isRed() == true }
            driver.pumpUntil { pixels -> pixels.centre(state)?.isGreen() == true }
            var frames = 0
            var turns = 0
            var last: Color? = null
            while (turns < 4 && frames < 2_000) {
                val shown = assertNotNull(driver.pumpFrames(1).toComposeImageBitmap().toPixelMap().centre(state))
                val red = shown.red > 0.98f && shown.green < 0.02f
                val green = shown.red < 0.02f && shown.green in 0.76f..0.8f
                assertTrue(red || green, "frame $frames after $turns turns shows $shown, neither red nor green")
                if (last != null && last != shown) turns++
                last = shown
                frames++
            }
            assertEquals(4, turns, "the page did not play")
        }
    }

    /** A GIF that plays once: eleven red frames of 100 ms, and a green one. */
    private fun redThenGreen(side: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            repeat(12) { frame ->
                val image = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
                image.setRGB(0, 0, side, side, IntArray(side * side) { if (frame < 11) 0xFF0000 else 0x00C800 }, 0, side)
                writer.writeToSequence(IIOImage(image, null, null), null)
            }
            writer.endWriteSequence()
        }
        writer.dispose()
        return out.toByteArray()
    }

    /** Neither the full size nor the size on the screen fits, so the frames decode while they play (#1453). */
    @Test
    fun an_animation_too_large_for_its_memory_plays_to_its_end() = forBothEffectOrders { queued ->
        for (render in listOf(KiteRenderSpec.Rasterized(), KiteRenderSpec.Vectorized())) {
            val state = KiteDocViewState(CbzDocument.open(storedZipOf(listOf("001.gif" to redThenGreen(400)))))
            // Four frames of 200 by 200 pixels.
            state.animationMemory = 640_000
            val (scene, driver) = drivenScene(200, 200, queued) {
                KiteDocView(state, Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), renderSpec = render)
            }
            scene.use {
                onTestUiThread { state.animateImages = true }
                driver.pumpUntil { pixels -> pixels.centre(state)?.isRed() == true }
                val animation = animation(state)
                var most = 0L
                driver.pumpUntil { pixels ->
                    most = maxOf(most, animation.frameBytes)
                    pixels.centre(state)?.isGreen() == true
                }
                assertTrue(most in 160_000L..640_000L, "$most bytes")
                assertFalse(animation.isPrepared)
                assertEquals(11, animation.frameIndex)
                repeat(20) { assertTrue(driver.pumpFrames(1).toComposeImageBitmap().toPixelMap().centre(state)?.isGreen() == true, "the last frame stays") }
                onTestUiThread { state.animateImages = false }
                driver.pumpUntilState { animation.frameBytes == 0L }
                driver.pumpUntil { pixels -> pixels.centre(state)?.isRed() == true }
            }
        }
    }

    private fun animation(state: KiteDocViewState) = onTestUiThread { state.pageAt(0)!!.animations.single() }
}
