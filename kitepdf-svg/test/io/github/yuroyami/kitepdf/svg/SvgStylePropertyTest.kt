package io.github.yuroyami.kitepdf.svg

import kotlin.test.Test

/** Every presentation attribute is a CSS property, and the other way round (SVG 2, 6.6 and 6.7). */
class SvgStylePropertyTest {
    private val marker = """<marker id="m" markerWidth="20" markerHeight="20" refX="10" refY="10" markerUnits="userSpaceOnUse"><rect width="20" height="20" fill="#f00"/></marker>"""

    /** #1357: each way to give a marker, with and without a style element. */
    @Test
    fun markers_draw_from_a_style_attribute_a_rule_and_an_attribute_beside_a_rule() {
        val rows = listOf(
            """<path d="M10 50H50" stroke="#000" marker-end="url(#m)"/>""",
            """<path d="M10 50H50" style="stroke:#000;marker-end:url(#m)"/>""",
            """<path d="M10 50H50" style="stroke:#000;marker:url(#m)"/>""",
            """<style>.a{stroke:#000}</style><path class="a" d="M10 50H50" marker-end="url(#m)"/>""",
            """<style>.a{marker-end:url(#m)}</style><path class="a" d="M10 50H50" stroke="#000"/>""",
            """<style>.a{marker:url(#m)}</style><path class="a" d="M10 50H50" stroke="#000"/>""",
        )
        for (row in rows) drawSvg(marker + row).assertPixel(0xFF0000, 55, 45, row)
        // A later shorthand resets the longhand, and a stronger longhand wins over a shorthand.
        val none = """<style>.a{marker-end:url(#m);marker:none}</style><path class="a" d="M10 50H50"/>"""
        drawSvg(marker + none).assertPixel(0xFFFFFF, 55, 45, none)
        val end = """<style>path{marker:none}.a{marker-end:url(#m)}</style><path class="a" d="M10 50H50"/>"""
        drawSvg(marker + end).assertPixel(0xFF0000, 55, 45, end)
    }

    @Test
    fun clip_rule_applies_from_a_style_attribute_and_beside_a_rule() {
        val hole = "d='M0 0H100V100H0Z M25 25H75V75H25Z'"
        val rows = listOf(
            "<clipPath id='c'><path clip-rule='evenodd' $hole/></clipPath>",
            "<clipPath id='c'><path style='clip-rule:evenodd' $hole/></clipPath>",
            "<style>.x{fill:#000}</style><clipPath id='c'><path clip-rule='evenodd' $hole/></clipPath>",
            "<style>.x{clip-rule:EvenOdd}</style><clipPath id='c'><path class='x' $hole/></clipPath>",
        )
        for (row in rows) {
            val r = drawSvg("$row<rect width='100' height='100' fill='#f00' clip-path='url(#c)'/>")
            r.assertPixel(0xFFFFFF, 50, 50, row)
            r.assertPixel(0xFF0000, 10, 50, row)
        }
    }

    @Test
    fun overflow_visible_shows_what_leaves_a_symbol_and_a_nested_svg() {
        val rect = "<rect width='80' height='80' fill='#f00'/>"
        val rows = listOf(
            "<symbol id='s' overflow='visible'>$rect</symbol><use href='#s' width='20' height='20'/>",
            "<style>.x{fill:#000}</style><symbol id='s' overflow='visible'>$rect</symbol><use href='#s' width='20' height='20'/>",
            "<symbol id='s' overflow='visible' style='overflow:visible'>$rect</symbol><use href='#s' width='20' height='20'/>",
            "<svg width='20' height='20' overflow='visible'>$rect</svg>",
            "<svg width='20' height='20' style='overflow:visible'>$rect</svg>",
        )
        for (row in rows) drawSvg(row).assertPixel(0xFF0000, 50, 50, row)
        val clipped = "<svg width='20' height='20'>$rect</svg>"
        drawSvg(clipped).assertPixel(0xFFFFFF, 50, 50, clipped)
    }

    /** #1360: transparent is a colour, transparent black (CSS Color 4, 6.3). */
    @Test
    fun transparent_paints_nothing_wherever_it_is_written() {
        val shape = "width='100' height='100'"
        val rows = listOf(
            "<rect $shape fill='transparent'/>",
            "<rect $shape style='fill:transparent'/>",
            "<style>.a{fill:Transparent}</style><rect class='a' $shape/>",
            "<g stroke='#f00' stroke-width='90'><rect $shape fill='none' stroke='transparent'/></g>",
            "<g stroke='#f00' stroke-width='90'><rect $shape fill='none' style='stroke:transparent'/></g>",
            "<rect $shape style='color:transparent;fill:currentColor'/>",
        )
        for (row in rows) drawSvg(row).assertPixel(0xFFFFFF, 50, 50, row)
        val fade = "<linearGradient id='g'><stop offset='0' style='stop-color:transparent'/><stop offset='1' style='stop-color:transparent'/></linearGradient>" +
            "<rect $shape fill='url(#g)'/>"
        drawSvg(fade).assertPixel(0xFFFFFF, 50, 50, fade)
    }

    /** #1354: an opacity is a number or a percentage (CSS Color 4, 3.1). */
    @Test
    fun opacities_in_percent_fade_the_paint() {
        val flood = "<filter id='f' x='0' y='0' width='1' height='1' color-interpolation-filters='sRGB'><feFlood flood-color='#f00' OPACITY/></filter><rect width='100' height='100' filter='url(#f)'/>"
        val stop = "<linearGradient id='g'><stop stop-color='#f00' OPACITY/></linearGradient><rect width='100' height='100' fill='url(#g)'/>"
        val rows = listOf(
            "opacity" to "<rect width='100' height='100' fill='#f00' OPACITY/>",
            "opacity" to "<g OPACITY><rect width='100' height='100' fill='#f00'/></g>",
            "opacity" to "<rect width='100' height='100' fill='#f00' stroke='#f00' OPACITY/>",
            "fill-opacity" to "<rect width='100' height='100' fill='#f00' OPACITY/>",
            "stroke-opacity" to "<path d='M0 50H100' stroke='#f00' stroke-width='100' OPACITY/>",
            "stop-opacity" to stop,
            "flood-opacity" to flood,
        )
        for ((name, row) in rows) for (form in listOf("$name='50%'", "style='$name:50%'", "$name='.5'")) {
            val body = row.replace("OPACITY", form)
            drawSvg(body).assertPixel(0xFF7F7F, 50, 50, body)
        }
        // Out of range values clamp before they multiply (CSS Color 4, 3.1).
        val clamped = "<rect width='100' height='100' fill='#f00' fill-opacity='200%' opacity='50%'/>"
        drawSvg(clamped).assertPixel(0xFF7F7F, 50, 50, clamped)
    }

    /** Keywords are case-insensitive (CSS Values 4, 2.4). */
    @Test
    fun paint_keywords_read_in_any_case() {
        for (attr in listOf("fill='currentcolor'", "fill='CURRENTCOLOR'", "style='fill:currentcolor'")) {
            drawSvg("<g color='#f00'><rect width='100' height='100' $attr/></g>").assertPixel(0xFF0000, 50, 50, attr)
        }
        drawSvg("<rect width='100' height='100' fill='None'/>").assertPixel(0xFFFFFF, 50, 50)
    }
}
