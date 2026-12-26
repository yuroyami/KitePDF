package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test

/** `vector-effect`, `paint-order` and `pathLength` (SVG 2, 8.13, 13.8 and 9.6; #1361). */
class SvgStrokeOptionsTest {
    private val red = 0xFF0000
    private val blue = 0x0000FF
    private val white = 0xFFFFFF

    @Test
    fun a_non_scaling_stroke_keeps_its_width_and_its_dashes() {
        for (effect in listOf("vector-effect='non-scaling-stroke'", "style='vector-effect:non-scaling-stroke'")) {
            val r = drawSvg("<g transform='scale(10)'><path d='M0 5H10' stroke='#f00' stroke-width='4' $effect/></g>")
            r.assertPixel(red, 50, 51, effect)
            r.assertPixel(white, 50, 60, effect)
            r.assertPixel(white, 50, 46, effect)
        }
        val dashed = drawSvg("<g transform='scale(10 1)'><line y1='50' x2='10' y2='50' stroke='#f00' stroke-width='4' stroke-dasharray='20' vector-effect='non-scaling-stroke'/></g>")
        dashed.assertPixel(red, 10, 50)
        dashed.assertPixel(white, 30, 50)
        dashed.assertPixel(red, 50, 50)
        // Under a viewBox the width is in the units of the picture, and it does not inherit.
        drawSvg("<path d='M0 5H10' stroke='#f00' stroke-width='4' vector-effect='non-scaling-stroke'/>", "viewBox='0 0 10 10'").assertPixel(white, 50, 60)
        drawSvg("<g transform='scale(10)' vector-effect='non-scaling-stroke'><path d='M0 5H10' stroke='#f00' stroke-width='4'/></g>").assertPixel(red, 50, 60)
        // A zoomed picture zooms its strokes.
        val canvas = KiteRasterCanvas(200, 200).also { it.clear(RgbColor.WHITE) }
        SvgImage.parse("<svg width='100' height='100'><path d='M0 50H100' stroke='#f00' stroke-width='20' vector-effect='non-scaling-stroke'/></svg>".encodeToByteArray())!!
            .render(canvas, KiteMatrix.scaling(2.0, 2.0))
        canvas.toRaster().assertPixel(red, 100, 117, "zoomed")
        // A gradient stroke has the same outline.
        val gradient = drawSvg("<linearGradient id='g' gradientUnits='userSpaceOnUse'><stop stop-color='#f00'/></linearGradient><g transform='scale(10)'><path d='M0 5H10' stroke='url(#g)' stroke-width='4' vector-effect='non-scaling-stroke'/></g>")
        gradient.assertPixel(red, 50, 51, "gradient")
        gradient.assertPixel(white, 50, 60, "gradient")
    }

    /** A marker in the units of a stroke that does not scale stays as large as the stroke is wide (SVG 2, 8.13 and 13.7.1). */
    @Test
    fun the_marker_of_a_non_scaling_stroke_keeps_its_size() {
        fun drawn(units: String) = drawSvg(
            "<marker id='m' markerWidth='5' markerHeight='5' refY='2.5' $units><rect width='5' height='5' fill='#00f'/></marker>" +
                "<g transform='scale(10)'><path d='M0 5H5' stroke='#f00' stroke-width='4' vector-effect='non-scaling-stroke' marker-end='url(#m)'/></g>",
        )
        val r = drawn("")
        r.assertPixel(blue, 52, 42)
        r.assertPixel(blue, 68, 58)
        r.assertPixel(white, 73, 50)
        r.assertPixel(white, 60, 65)
        // One in user units is in those of the shape: 5 by 5 of them.
        drawn("markerUnits='userSpaceOnUse'").assertPixel(blue, 95, 70)
    }

    @Test
    fun paint_order_puts_the_stroke_under_the_fill() {
        val square = "<rect x='25' y='25' width='50' height='50' fill='#00f' stroke='#f00' stroke-width='20' ORDER/>"
        for ((order, expected) in listOf(
            "paint-order='stroke'" to blue, "style='paint-order:stroke'" to blue, "paint-order='stroke fill markers'" to blue, "paint-order='markers stroke'" to blue,
            "paint-order='normal'" to red, "paint-order='fill'" to red, "paint-order='markers'" to red, "paint-order='junk'" to red, "" to red,
        )) {
            val r = drawSvg(square.replace("ORDER", order))
            r.assertPixel(expected, 30, 50, order)
            r.assertPixel(red, 20, 50, order)
        }
        // It inherits.
        drawSvg("<g paint-order='stroke'>${square.replace("ORDER", "")}</g>").assertPixel(blue, 30, 50, "inherited")
        // The halo of a map label lies under its letters.
        val label = drawSvg("<text y='80' font-size='160' fill='#00f' stroke='#f00' stroke-width='20' paint-order='stroke'>a</text>", glyphs = { squareGlyph() })
        label.assertPixel(blue, 75, 40, "text")
        label.assertPixel(red, 85, 40, "text")
        drawSvg("<text y='80' font-size='160' fill='#00f' stroke='#f00' stroke-width='20'>a</text>", glyphs = { squareGlyph() }).assertPixel(red, 75, 40, "text")
    }

    @Test
    fun paint_order_places_the_markers_too() {
        val marker = "<marker id='m' markerWidth='20' markerHeight='20' refX='10' refY='10' markerUnits='userSpaceOnUse'><rect width='20' height='20' fill='#0f0'/></marker>"
        val path = "<path d='M50 50H100' stroke='#f00' stroke-width='6' marker-start='url(#m)' ORDER/>"
        drawSvg(marker + path.replace("ORDER", "")).assertPixel(0x00FF00, 55, 50, "over the stroke")
        val under = drawSvg(marker + path.replace("ORDER", "paint-order='markers'"))
        under.assertPixel(red, 55, 50, "under the stroke")
        under.assertPixel(0x00FF00, 55, 44, "under the stroke")
    }

    @Test
    fun path_length_sets_the_unit_of_the_dashes() {
        for (shape in listOf(
            "<path d='M0 50H100' pathLength='1' stroke-dasharray='.5'", "<line y1='50' x2='100' y2='50' pathLength='1' stroke-dasharray='.5'",
            "<polyline points='0,50 100,50' pathLength='200' stroke-dasharray='100'", "<path d='M0 50H50M50 50H100' pathLength='1' stroke-dasharray='.5'",
            "<path d='M0 50H100' pathLength='1' stroke-dasharray='.5' stroke-dashoffset='-1'",
            "<path transform='scale(10 1)' d='M0 50H10' pathLength='1' stroke-dasharray='.5' vector-effect='non-scaling-stroke'",
        )) {
            val r = drawSvg("$shape stroke='#f00' stroke-width='4'/>")
            r.assertPixel(red, 20, 50, shape)
            if ("M50" !in shape) r.assertPixel(white, 80, 50, shape)
        }
        // A ring: half of it from its right end, clockwise.
        val ring = drawSvg("<circle cx='50' cy='50' r='40' fill='none' stroke='#f00' stroke-width='6' pathLength='100' stroke-dasharray='50 50'/>")
        ring.assertPixel(red, 50, 90)
        ring.assertPixel(white, 50, 10)
        // A value in error is no value (SVG 2, 9.6.1).
        // Any dash of a path that is 0 long reaches its end.
        drawSvg("<path d='M0 50H100' pathLength='0' stroke-dasharray='5' stroke='#f00' stroke-width='4'/>").let { r -> for (x in 5..95 step 5) r.assertPixel(red, x, 50, "$x") }
        for (bad in listOf("-1", "x")) drawSvg("<path d='M0 50H100' pathLength='$bad' stroke-dasharray='50' stroke='#f00' stroke-width='4'/>").assertPixel(white, 80, 50, bad)
    }
}
