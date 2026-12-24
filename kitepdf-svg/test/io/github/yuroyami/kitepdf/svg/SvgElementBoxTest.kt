package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The box of each kind of element, which masks, filters, clips and groups work on (SVG 2, 8.10). */
class SvgElementBoxTest {
    private val m = "<mask id='m'><rect width='100' height='100' fill='#fff'/></mask>"
    private val f = "<filter id='f' color-interpolation-filters='sRGB'><feOffset dx='0'/></filter>"
    private val c = "<clipPath id='c' clipPathUnits='objectBoundingBox'><circle cx='.5' cy='.5' r='.5'/></clipPath>"
    private val image = "<image href='$RED_PNG' width='100' height='100' ATTRS/>"
    private val text = "<text x='20' y='60' font-size='40' fill='#f00' ATTRS>aa</text>"

    /** #1351: neither the mask nor the filter changes the picture, so each row draws as its element alone. */
    @Test
    fun an_image_a_text_and_a_line_have_a_box_for_a_mask_a_filter_and_a_clip() {
        for (attrs in listOf("mask='url(#m)'", "filter='url(#f)'", "clip-path='url(#c)'")) {
            fun check(body: String, x: Int, y: Int) =
                drawSvg(m + f + c + body, glyphs = { squareGlyph() }).assertPixel(0xFF0000, x, y, body)
            check(image.replace("ATTRS", attrs), 50, 50)
            check("<g $attrs>${image.replace("ATTRS", "")}</g>", 50, 50)
            check("<image href='$RED_PNG' width='100' $attrs/>", 50, 50)
            check("<image href='$RED_PNG' transform='scale(10)' $attrs/>", 50, 50)
            check(text.replace("ATTRS", attrs), 45, 50)
            check("<g $attrs>${text.replace("ATTRS", "")}</g>", 45, 50)
            check("<text x='95' y='60' font-size='40' text-anchor='end' fill='#f00' $attrs>a<tspan dx='5'>a</tspan></text>", 75, 50)
            check("<line x1='0' y1='10' x2='100' y2='90' stroke='#f00' stroke-width='10' $attrs/>", 50, 50)
            check("<defs><g id='u'>${image.replace("ATTRS", "")}</g></defs><use href='#u' $attrs/>", 50, 50)
        }
        // The box of a group holds its image, not only the shape beside it.
        for (attrs in listOf("mask='url(#m)'", "filter='url(#f)'")) {
            drawSvg("$m$f<g $attrs><rect width='10' height='10'/>${image.replace("ATTRS", "")}</g>").assertPixel(0xFF0000, 90, 90, attrs)
        }
        // A horizontal line is part of the box of its group.
        val under = "$m<g mask='url(#m)'><rect width='10' height='10'/><line x1='0' y1='80' x2='100' y2='80' stroke='#f00' stroke-width='6'/></g>"
        drawSvg(under).assertPixel(0xFF0000, 90, 80, under)
        // What a nested svg draws counts where its viewport puts it, and what does not render not at all.
        val nested = "$m<g mask='url(#m)'><svg x='50' y='50' width='50' height='50' viewBox='0 0 10 10'><rect width='10' height='10' fill='#f00'/></svg></g>"
        drawSvg(nested).assertPixel(0xFF0000, 90, 90, nested)
        val hidden = "<mask id='h' x='0' y='0' width='.5' height='1'><rect width='100' height='100' fill='#fff'/></mask>" +
            "<g mask='url(#h)'><rect width='40' height='40' fill='#f00'/><rect width='100' height='100' display='none'/></g>"
        drawSvg(hidden).assertPixel(0xFFFFFF, 30, 30, hidden)
    }

    /** A box of no area leaves a mask in its units with nothing to show, as CSS Masking 1, 7.6 has it. */
    @Test
    fun a_horizontal_line_has_no_area_for_a_mask_or_a_clip() {
        for (attrs in listOf("mask='url(#m)'", "clip-path='url(#c)'", "filter='url(#f)'")) {
            drawSvg("$m$c$f<line x1='0' y1='50' x2='100' y2='50' stroke='#f00' stroke-width='20' $attrs/>").assertPixel(0xFFFFFF, 50, 50, attrs)
        }
    }

    /** #1343: a clip path takes the outlines of its text, and the box of a run only from a canvas without outlines. */
    @Test
    fun a_clip_path_of_text_has_the_shape_of_its_letters() {
        val svg = "<clipPath id='t'><text x='0' y='80' font-size='80' letter-spacing='0'>aa</text></clipPath><rect width='100' height='100' fill='#f00' clip-path='url(#t)'/>"
        val r = drawSvg(svg, glyphs = { squareGlyph() })
        // Two squares of 40 by 40 on the baseline at 80. The second starts after the 556 units of an a.
        r.assertPixel(0xFF0000, 20, 60, "the first letter")
        r.assertPixel(0xFF0000, 60, 60, "the second letter")
        r.assertPixel(0xFFFFFF, 42, 60, "between them")
        r.assertPixel(0xFFFFFF, 20, 30, "above them")
        val boxes = drawSvg(svg)
        boxes.assertPixel(0xFF0000, 42, 60, "the box")
        boxes.assertPixel(0xFFFFFF, 95, 60, "past the box")
        boxes.assertPixel(0xFFFFFF, 42, 10, "above the box")
    }

    private fun groups(body: String): List<KiteRectangle> {
        val canvas = RecordingCanvas()
        SvgImage.parse("<svg width='1200' height='1200'>$body</svg>".encodeToByteArray())!!.render(canvas, KiteMatrix.IDENTITY)
        return canvas.calls.filterIsInstance<RecordingCanvas.Call.PushGroup>().map { g ->
            KitePath.Builder().apply { rectangle(g.bbox.left, g.bbox.bottom, g.bbox.right - g.bbox.left, g.bbox.top - g.bbox.bottom) }
                .build().rectangleBounds(g.ctm)!!
        }
    }

    private fun assertBox(l: Double, t: Double, r: Double, b: Double, actual: KiteRectangle, what: String) = assertTrue(
        listOf(l - actual.left, t - actual.bottom, actual.right - r, actual.top - b).all { it in -1e-6..1.0 }, "$what: $actual",
    )
}
