package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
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

    @Test
    fun an_svg_picture_draws_in_the_box_of_its_image() {
        for (attrs in listOf("width='10' height='10'", "viewBox='0 0 10 10'", "width='10' height='10' viewBox='0 0 10 10'")) {
            val r = drawSvg("<image width='50' height='50' href='${url(square(attrs))}'/>")
            r.assertPixel(magenta, 25, 25, attrs)
            r.assertPixel(magenta, 48, 48, attrs)
            r.assertPixel(white, 52, 25, attrs)
        }
        // Another aspect ratio is centred, sliced, or stretched.
        val wide = url(square("width='20' height='10'"))
        val fit = drawSvg("<image width='100' height='100' href='$wide'/>")
        fit.assertPixel(magenta, 25, 50)
        fit.assertPixel(white, 25, 20)
        fit.assertPixel(white, 75, 50)
        drawSvg("<image width='100' height='100' preserveAspectRatio='xMinYMin slice' href='$wide'/>").assertPixel(magenta, 90, 90)
        drawSvg("<image width='100' height='100' preserveAspectRatio='none' href='$wide'/>").assertPixel(magenta, 25, 90)
        // What leaves the picture is cut to it, its own size stands when the image gives none, and opacity applies once.
        val large = url("<svg xmlns='http://www.w3.org/2000/svg' width='10' height='10'><rect width='90' height='90' fill='#f0f'/><rect width='90' height='90' fill='#f0f'/></svg>")
        val cut = drawSvg("<image x='20' y='20' opacity='.5' href='$large'/>")
        cut.assertPixel(0xFF7FFF, 25, 25)
        cut.assertPixel(white, 35, 25)
        // An feImage reads it too.
        val filtered = drawSvg("<filter id='f' x='0' y='0' width='1' height='1'><feImage href='$wide' preserveAspectRatio='none'/></filter><rect width='100' height='100' filter='url(#f)'/>")
        filtered.assertPixel(magenta, 25, 50, "feImage")
    }

    @Test
    fun a_picture_loads_no_file_and_one_that_holds_itself_ends() {
        val self = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><rect width="50" height="100" fill="#f0f"/><image href="a.svg" x="50" width="50" height="50"/></svg>"""
        var loads = 0
        val r = drawSvg("<image href='a.svg' width='100' height='100'/>", load = { loads++; self.encodeToByteArray() })
        r.assertPixel(magenta, 25, 50)
        r.assertPixel(white, 60, 10, "the inner picture may not load a file")
        assertEquals(1, loads)
    }

    private fun images(svg: SvgImage, canvas: RecordingCanvas = RecordingCanvas(), load: ((String) -> ByteArray?)? = null) =
        canvas.also { svg.render(it, KiteMatrix.IDENTITY, load) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().map { it.image }

    @Test
    fun a_picture_decodes_once_for_all_its_draws() {
        val svg = SvgImage.parse("<svg width='100' height='100'><defs><image id='i' href='a.png' width='10' height='10'/></defs>${"<use href='#i'/>".repeat(10)}</svg>".encodeToByteArray())!!
        var loads = 0
        val load = { _: String -> loads++; KiteDataUrl.decode(RED_PNG)!!.bytes }
        val drawn = (1..3).flatMap { images(svg, load = load) }
        assertEquals(30, drawn.size)
        assertEquals(1, loads)
        // drawImage hands over a view of the picture, whose samples are the one decode's.
        for (image in drawn) assertSame(drawn[0].pixelBytes, image.pixelBytes)
        // A data URL as well, and the text pass shares it.
        val inline = SvgImage.parse("<svg width='100' height='100'><image href='$RED_PNG' width='10' height='10'/></svg>".encodeToByteArray())!!
        inline.textContent(KiteMatrix.IDENTITY)
        assertSame(images(inline).single().pixelBytes, images(inline).single().pixelBytes)
    }

    /** Two frames of 8 by 8, red then green. */
    private val gif = "data:image/gif;base64,R0lGODlhCAAIAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQECgAAACwAAAAACAAIAAAIDwABCBxIsKDBgwgTKkwYEAAh+QQFCgABACwAAAAACAAIAIEAyAAAAAAAAAAAAAAIDwABCBxIsKDBgwgTKkwYEAA7"

    /** The picture draws the frame that a player put it on. */
    @Test
    fun an_animated_picture_draws_the_frame_of_its_player() {
        val svg = SvgImage.parse("<svg width='100' height='100'><image href='$gif' width='100' height='100'/></svg>".encodeToByteArray())!!
        fun draw() = KiteRasterCanvas(100, 100).also { svg.render(it, KiteMatrix.IDENTITY) }.toRaster()
        draw().assertPixel(0xFF0000, 50, 50)
        val animation = svg.animations().single()
        assertTrue(animation.prepare())
        animation.frameIndex = 1
        draw().assertPixel(0x00C800, 50, 50)
        assertSame(animation, svg.animations().single())
    }

    /** A viewer asks for the animations before it draws the page (#1298). */
    @Test
    fun the_animations_are_known_before_a_draw() {
        val inner = url("<svg xmlns='http://www.w3.org/2000/svg' width='8' height='8'><image href='$gif' width='8' height='8'/></svg>")
        for (body in listOf(
            "<image href='$gif' width='100' height='100'/>",
            "<defs><image id='i' href='$gif' width='100' height='100'/></defs><use href='#i'/>",
            "<filter id='f' x='0' y='0' width='1' height='1'><feImage href='$gif' preserveAspectRatio='none'/></filter><rect width='100' height='100' filter='url(#f)'/>",
            "<image href='$inner' width='100' height='100'/>",
        )) {
            val svg = SvgImage.parse("<svg width='100' height='100'>$body</svg>".encodeToByteArray())!!
            fun draw() = KiteRasterCanvas(100, 100).also { svg.render(it, KiteMatrix.IDENTITY) }.toRaster()
            val animation = svg.animations().single()
            draw().assertPixel(0xFF0000, 50, 50, body)
            assertTrue(animation.prepare())
            animation.frameIndex = 1
            draw().assertPixel(0x00C800, 50, 50, body)
        }
        val file = SvgImage.parse("<svg width='100' height='100'><image href='a.gif' width='10' height='10'/></svg>".encodeToByteArray())!!
        assertEquals(2, file.animations({ KiteDataUrl.decode(gif)!!.bytes }).single().frameCount)
    }

    /** The SVGs in an SVG keep their pictures in its cache, so all of them share one budget (#1356). */
    @Test
    fun the_svgs_in_an_svg_share_its_pictures() {
        fun inner(size: Int) = url("<svg xmlns='http://www.w3.org/2000/svg' width='$size' height='10'><image href='$RED_PNG' width='10' height='10'/></svg>")
        val svg = SvgImage.parse("<svg width='100' height='100'><image href='${inner(10)}'/><image href='${inner(11)}'/></svg>".encodeToByteArray())!!
        val drawn = images(svg)
        assertEquals(2, drawn.size)
        assertSame(drawn[0].pixelBytes, drawn[1].pixelBytes)
        // A file that the outer SVG loaded is none for the inner one.
        val file = url("<svg xmlns='http://www.w3.org/2000/svg' width='10' height='10'><image href='a.png' width='10' height='10'/></svg>")
        val outer = SvgImage.parse("<svg width='100' height='100'><image href='a.png' width='10' height='10'/><image href='$file'/></svg>".encodeToByteArray())!!
        assertEquals(1, images(outer, load = { KiteDataUrl.decode(RED_PNG)!!.bytes }).size)
    }

    @Test
    fun a_file_that_was_missing_is_asked_for_again() {
        val svg = SvgImage.parse("<svg width='100' height='100'><image href='a.png' width='10' height='10'/></svg>".encodeToByteArray())!!
        assertTrue(images(svg, load = { null }).isEmpty())
        assertTrue(images(svg).isEmpty())
        assertEquals(1, images(svg, load = { KiteDataUrl.decode(RED_PNG)!!.bytes }).size)
    }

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
        // A size that is negative or no length counts as none.
        for (bad in listOf("-5", "x")) sprite("width='$bad' height='$bad'").assertPixel(magenta, 5, 5, bad)
        sprite("", size = "width='-5' height='x'").assertPixel(magenta, 90, 90)
        // The size is the referenced svg's alone, not of one inside it.
        val inner = drawSvg("<defs><svg id='s' width='10' height='10'><svg width='5' height='5'><rect width='99' height='99' fill='#f0f'/></svg></svg></defs><use href='#s' width='100' height='100'/>")
        inner.assertPixel(magenta, 3, 3)
        inner.assertPixel(white, 20, 20)
    }
}
