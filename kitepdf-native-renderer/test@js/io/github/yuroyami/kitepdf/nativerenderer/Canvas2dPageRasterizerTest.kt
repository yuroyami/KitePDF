package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.core.render.RgbColor
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [Canvas2dPageRasterizer] with a page that is of no format of its own (#1387). */
class Canvas2dPageRasterizerTest {

    /** 20 by 10 units of 2 points, with y down and the right half black. */
    private val page = object : KitePage {
        override val displayWidth = 20.0
        override val displayHeight = 10.0
        override val pointsPerUnit = 2.0
        override fun displayToDeviceBase() = KiteMatrix.IDENTITY
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) =
            canvas.fillPath(KitePath.Builder().apply { rectangle(10.0, 0.0, 10.0, 10.0) }.build(), deviceCtm, RgbColor.BLACK, evenOdd = false)
    }

    @Test
    fun the_canvas_has_the_size_of_the_page_and_its_pixels() {
        val canvas = Canvas2dPageRasterizer.renderToCanvas(page, scale = 1.5)
        assertEquals(60 to 30, canvas.width to canvas.height)
        assertEquals(listOf(255, 255, 255, 255), canvas.pixel(10, 15))
        assertEquals(listOf(0, 0, 0, 255), canvas.pixel(50, 15))
    }

    @Test
    fun the_background_and_the_theme_give_the_paper() {
        assertEquals(listOf(0, 0, 0, 0), Canvas2dPageRasterizer.renderToCanvas(page, background = null).pixel(5, 5))
        assertEquals(listOf(0, 0, 255, 255), Canvas2dPageRasterizer.renderToCanvas(page, background = RgbColor(0.0, 0.0, 1.0)).pixel(5, 5))
        val paper = ReaderTheme.Dark.background
        assertEquals(listOf(paper.r, paper.g, paper.b).map { (it * 255).roundToInt() } + 255, Canvas2dPageRasterizer.renderToCanvas(page, theme = ReaderTheme.Dark).pixel(5, 5))
    }

    @Test
    fun an_image_over_the_limit_is_refused() {
        assertFailsWith<IllegalArgumentException> { Canvas2dPageRasterizer.renderToCanvas(page, maxPixels = 799) }
    }

    private fun HTMLCanvasElement.pixel(x: Int, y: Int): List<Int> {
        val data = (getContext("2d") as CanvasRenderingContext2D).getImageData(x.toDouble(), y.toDouble(), 1.0, 1.0).data.asDynamic()
        return List(4) { data[it] as Int }
    }
}
