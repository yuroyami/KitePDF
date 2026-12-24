package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.difftest.CanvasScene
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every call of a canvas, written as SVG and read again, looks as it does when it is drawn straight away (#1376). */
class SvgCanvasScenesTest {

    private val pictures = File("build/svg-scenes")

    private fun svgOf(scene: CanvasScene, text: SvgTextMode): ByteArray {
        val canvas = SvgCanvas(scene.width, scene.height, SvgOptions(text = text, unit = SvgUnit.Pixels, pixelsPerPoint = 2.0))
        scene.draw(canvas, KiteMatrix.IDENTITY)
        return canvas.toByteArray().also { File(pictures, "$text").apply { mkdirs() }.resolve("${scene.name}.svg").writeBytes(it) }
    }

    private fun failures(text: SvgTextMode) = CanvasScenes.failures(pictures = File(pictures, "$text-differs")) { scene ->
        SvgDocument.open(svgOf(scene, text)).pages.single()
    }

    @Test
    fun every_scene_comes_back_with_its_text_as_outlines() {
        assertEquals(emptyList(), failures(SvgTextMode.Outlines))
    }

    @Test
    fun every_scene_comes_back_with_text_over_its_outlines_and_the_text_reads() {
        assertEquals(emptyList(), failures(SvgTextMode.OutlinesWithText))
        for (scene in CanvasScenes.all) {
            val expected = scene.text ?: continue
            val read = SvgDocument.open(svgOf(scene, SvgTextMode.OutlinesWithText)).pages.single().textContent()
            assertEquals(expected.filterNot { it.isWhitespace() }, read?.plainText.orEmpty().filterNot { it.isWhitespace() }, scene.name)
        }
    }

    @Test
    fun every_scene_is_written_with_text_in_fonts_too() {
        for (scene in CanvasScenes.all) SvgDocument.open(svgOf(scene, SvgTextMode.Text))
    }
}
