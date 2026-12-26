package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.svg.SvgImage
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A gradient between one point or two equal circles paints nothing in a PDF (ISO 32000-1,
 * 8.7.4.5.3 and 8.7.4.5.4), and the last stop colour in an SVG (SVG 2, 14.2.2), on AWT (#1367).
 */
class DegenerateGradientTest {

    private fun draw(paint: (AwtCanvas) -> Unit): BufferedImage {
        val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, 200, 200)
        g.clip = java.awt.Rectangle(0, 0, 200, 200)
        val canvas = AwtCanvas(g)
        canvas.beginPage(200.0, 200.0, KiteMatrix.IDENTITY)
        paint(canvas)
        canvas.endPage()
        g.dispose()
        return image
    }

    @Test
    fun the_shadings_paint_nothing() {
        val f = KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), 1.0)
        val domain = doubleArrayOf(0.0, 1.0)
        val axial = KiteShading.Axial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(50.0, 50.0, 50.0, 50.0), domain, f, extendStart = true, extendEnd = true)
        val radial = KiteShading.Radial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(150.0, 50.0, 20.0, 150.0, 50.0, 20.0), domain, f, extendStart = true, extendEnd = true)
        for (shading in listOf(axial, radial)) {
            val image = draw { it.fillShading(shading, KiteMatrix.IDENTITY, null) }
            for ((x, y) in listOf(5 to 5, 50 to 50, 150 to 50, 190 to 190)) assertEquals(-1, image.getRGB(x, y), "${shading::class.simpleName} at $x, $y")
        }
    }

    @Test
    fun the_svg_gradient_paints_its_last_stop() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200"><linearGradient id="g" x1=".5" y1=".5" x2=".5" y2=".5">""" +
            """<stop stop-color="#f00"/><stop offset="1" stop-color="#00f"/></linearGradient><rect width="200" height="200" fill="url(#g)"/></svg>"""
        val image = draw { SvgImage.parse(svg.encodeToByteArray())!!.render(it, KiteMatrix.IDENTITY) }
        for ((x, y) in listOf(5 to 5, 100 to 100, 190 to 190)) assertEquals(0xFF0000FF.toInt(), image.getRGB(x, y), "at $x, $y")
    }
}
