package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Pictures inside an SVG: other SVGs (#1356), one decode for each picture (#1298), and a referenced svg (#1371). */
class SvgInnerImageTest {
    private val magenta = 0xFF00FF
    private val white = 0xFFFFFF
    private fun url(svg: String) = "data:image/svg+xml," + svg.replace("#", "%23").replace("<", "%3C").replace(">", "%3E").replace("\"", "'").replace("'", "%27").replace(" ", "%20")
    private fun square(attrs: String) = "<svg xmlns='http://www.w3.org/2000/svg' $attrs><rect width='10' height='10' fill='#f0f'/></svg>"

    private fun images(svg: SvgImage, canvas: RecordingCanvas = RecordingCanvas(), load: ((String) -> ByteArray?)? = null) =
        canvas.also { svg.render(it, KiteMatrix.IDENTITY, load) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().map { it.image }

    /** #1371: the use's width and height override those of the svg it references (SVG 2, 5.6). */
    @Test
    fun a_use_resizes_the_svg_it_references() {
        fun sprite(use: String, box: String = "viewBox='0 0 10 10'", size: String = "width='10' height='10'") =
            drawSvg("<defs><svg id='s' $box $size><rect width='10' height='10' fill='#f0f'/></svg></defs><use href='#s' $use/>")
        sprite("width='100' height='100'").assertPixel(magenta, 90, 90)
        sprite("width='100%' height='100%'").assertPixel(magenta, 90, 90)
        // One side alone: a viewport of 100 by 10, the square fitted in its middle.
        val wide = sprite("width='100'")
        wide.assertPixel(magenta, 50, 5)
        wide.assertPixel(white, 5, 5)
        wide.assertPixel(white, 50, 20)
        sprite("").assertPixel(white, 20, 5)
        sprite("width='auto' height='auto'").assertPixel(magenta, 5, 5)
        // The size is the referenced svg's alone, not of one inside it.
        val inner = drawSvg("<defs><svg id='s' width='10' height='10'><svg width='5' height='5'><rect width='99' height='99' fill='#f0f'/></svg></svg></defs><use href='#s' width='100' height='100'/>")
        inner.assertPixel(magenta, 3, 3)
        inner.assertPixel(white, 20, 20)
    }
}
