package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.NoopCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Gradients on real pixels: stops, units, fill rule, box and fallback (SVG 2, 14.2 and 13.2). */
class SvgGradientPaintTest {
    private val full = "<rect width='100' height='100' fill='url(#g)'/>"
    private val redBlue = "<stop offset='0' stop-color='#f00'/><stop offset='1' stop-color='#00f'/>"

    /** #1346 */
    @Test
    fun even_odd_leaves_the_hole_of_a_gradient_fill_open() {
        val faded = "<stop offset='0' stop-color='#f00' stop-opacity='.5'/><stop offset='1' stop-color='#00f'/>"
        val path = "<path fill='url(#g)' fill-rule='evenodd' d='M0 0H100V100H0Z M25 25H75V75H25Z'/>"
        for (kind in listOf("linearGradient", "radialGradient")) for (stops in listOf(redBlue, faded)) {
            val r = drawSvg("<$kind id='g'>$stops</$kind>$path")
            r.assertPixel(0xFFFFFF, 50, 50, "$kind hole")
            r.assertPixel(0xFFFFFF, 30, 70, "$kind hole")
            val solid = drawSvg("<$kind id='g'>$stops</$kind>$full")
            for ((x, y) in listOf(10 to 50, 50 to 10, 0 to 0, 99 to 99)) r.assertPixel(solid[x, y], x, y, "$kind ring")
        }
    }

    /** #1347: an offset smaller than an earlier one is raised to it, and the order stays (SVG 2, 14.2.4.3). */
    @Test
    fun a_stop_that_goes_back_takes_the_offset_before_it() {
        val r = drawSvg("<linearGradient id='g'><stop offset='0' stop-color='#f00'/><stop offset='0.6' stop-color='#0f0'/><stop offset='0.3' stop-color='#00f'/></linearGradient>$full")
        r.assertPixel(0x7D8200, 30, 50)
        r.assertPixel(0x06F900, 58, 50)
        r.assertPixel(0x0000FF, 90, 50)
        // A stop without an offset has the offset 0, so it takes the one before it too.
        val bare = drawSvg("<linearGradient id='g'><stop offset='0.5' stop-color='#f00'/><stop stop-color='#00f'/></linearGradient>$full")
        bare.assertPixel(0xFF0000, 40, 50, "hard edge")
        bare.assertPixel(0x0000FF, 60, 50, "hard edge")
    }

    /** #1348: the end stops' colours hold outside them (SVG 2, 14.2.2.1). */
    @Test
    fun the_colours_hold_before_the_first_stop_and_after_the_last() {
        val stops = "<stop offset='0.4' stop-color='#f00'/><stop offset='0.6' stop-color='#00f'/>"
        val r = drawSvg("<linearGradient id='g'>$stops</linearGradient>$full")
        r.assertPixel(0xFF0000, 10, 50)
        r.assertPixel(0xFF0000, 35, 50)
        r.assertPixel(0x7D0082, 50, 50)
        r.assertPixel(0x0000FF, 65, 50)
        r.assertPixel(0x0000FF, 90, 50)
        val three = drawSvg("<linearGradient id='g'><stop offset='0.4' stop-color='#f00'/><stop offset='0.5' stop-color='#0f0'/><stop offset='0.6' stop-color='#00f'/></linearGradient>$full")
        three.assertPixel(0xFF0000, 10, 50)
        three.assertPixel(0x0000FF, 90, 50)
        val radial = drawSvg("<radialGradient id='g' r='.5'>$stops</radialGradient>$full")
        radial.assertPixel(0xFF0000, 60, 50, "radial, inside 0.4")
        radial.assertPixel(0x0000FF, 85, 50, "radial, past 0.6")
        val faded = drawSvg("<linearGradient id='g'><stop offset='0.4' stop-color='#f00' stop-opacity='.5'/><stop offset='0.6' stop-color='#f00' stop-opacity='0'/></linearGradient>$full")
        faded.assertPixel(0xFF7F7F, 10, 50, "fade")
        faded.assertPixel(0xFFFFFF, 90, 50, "fade")
        // The spread methods repeat the padded gradient, here 50 units long.
        val repeat = drawSvg("<linearGradient id='g' x2='.5' spreadMethod='repeat'>$stops</linearGradient>$full")
        repeat.assertPixel(0xFF0000, 55, 50, "repeat")
        repeat.assertPixel(0x0000FF, 95, 50, "repeat")
        val reflect = drawSvg("<linearGradient id='g' x2='.5' spreadMethod='reflect'>$stops</linearGradient>$full")
        reflect.assertPixel(0x0000FF, 55, 50, "reflect")
        reflect.assertPixel(0xFF0000, 95, 50, "reflect")
    }

    /** #1349: in user space a percentage is a share of the viewport, and so are the defaults (SVG 2, 14.2.2 and 8.9). */
    @Test
    fun user_space_coordinates_read_percentages_units_and_defaults_against_the_viewport() {
        for (viewBox in listOf("", "viewBox='0 0 100 100'", "viewBox='0 0 40 40'")) {
            val shape = "<rect width='100%' height='100%' fill='url(#g)'/>"
            for (coords in listOf("x1='0%' x2='100%'", "")) {
                val r = drawSvg("<linearGradient id='g' gradientUnits='userSpaceOnUse' $coords>$redBlue</linearGradient>$shape", viewBox)
                r.assertPixel(0xF1000E, 5, 50, "$viewBox $coords")
                r.assertPixel(0x7E0081, 50, 50, "$viewBox $coords")
                r.assertPixel(0x0B00F4, 95, 50, "$viewBox $coords")
            }
            for (coords in listOf("cx='50%' cy='50%' r='50%'", "")) {
                val r = drawSvg("<radialGradient id='g' gradientUnits='userSpaceOnUse' $coords>$redBlue</radialGradient>$shape", viewBox)
                r.assertPixel(0xFC0002, 50, 50, "$viewBox radial $coords")
                r.assertPixel(0x7F007F, 75, 50, "$viewBox radial $coords")
            }
        }
        // 10mm is 37.8 user units, as on a rect.
        val mm = drawSvg("<linearGradient id='g' gradientUnits='userSpaceOnUse' x2='10mm'>$redBlue</linearGradient>$full")
        mm.assertPixel(0x7F007F, 19, 50, "mm")
        mm.assertPixel(0x0000FF, 40, 50, "mm")
    }

    /** #1342: the box of a curve is the box of the curve, not of its control points (SVG 2, 8.10). */
    @Test
    fun a_bounding_box_is_tight_around_a_curve() {
        val down = "<linearGradient id='g' x2='0' y2='1'>$redBlue</linearGradient>"
        val quad = drawSvg("$down<path fill='url(#g)' d='M0 75 Q50 -25 100 75Z'/>")
        quad.assertPixel(0xED0012, 50, 28)
        quad.assertPixel(0x7D0082, 50, 50)
        quad.assertPixel(0x0800F7, 50, 73)
        // A cubic of the same height: its control points at y 5 reach only y 22.5.
        val cubic = drawSvg("$down<path fill='url(#g)' d='M0 75 C0 5 100 5 100 75Z'/>")
        cubic.assertPixel(0xF9000A, 50, 23, tolerance = 8)
        // The unit clip square covers the shape's box, so nothing of the band above y 25 comes from it.
        val clip = drawSvg(
            "<clipPath id='c' clipPathUnits='objectBoundingBox'><rect width='1' height='.5'/></clipPath>" +
                "<path fill='#f00' clip-path='url(#c)' d='M0 75 Q50 -25 100 75Z'/>",
        )
        clip.assertPixel(0xFF0000, 50, 48)
        clip.assertPixel(0xFFFFFF, 50, 52)
        // An ellipse from four arcs keeps its box.
        val arcs = drawSvg("$down<path fill='url(#g)' d='M10 50 A40 25 0 0 1 50 25 A40 25 0 0 1 90 50 A40 25 0 0 1 50 75 A40 25 0 0 1 10 50Z'/>")
        arcs.assertPixel(0x7D0082, 50, 50)
        arcs.assertPixel(0xF2000D, 50, 27)
    }

    /** #1352: the fallback of a paint server that is not there, or nothing (SVG 2, 13.2). */
    @Test
    fun a_missing_paint_server_takes_its_fallback_or_paints_nothing() {
        val rows = listOf(
            "url(#nope)" to 0xFFFFFF, "url(#nope) #f00" to 0xFF0000, "url(#nope) none" to 0xFFFFFF,
            "url(#nope) currentColor" to 0x00FF00, "url(#empty)" to 0xFFFFFF,
            "url(#notapaint) red" to 0xFF0000, "url(#nope) rgba(255,0,0,.5)" to 0xFF7F7F,
            // A gradient without stops is there and paints as none, so its fallback does not show (SVG 2, 14.2.4.3).
            "url(#empty) red" to 0xFFFFFF, "url(#round) red" to 0xFFFFFF,
        )
        val defs = "<linearGradient id='empty'/><linearGradient id='round' href='#back'/><linearGradient id='back' href='#round'/><g id='notapaint'/>"
        for ((value, expected) in rows) {
            val shapes = listOf(
                "<rect color='#0f0' width='100' height='100' fill='$value'/>",
                "<rect color='#0f0' width='100' height='100' style='fill:$value'/>",
                "<style>.a{fill:$value;color:#0f0}</style><rect class='a' width='100' height='100'/>",
                "<path color='#0f0' d='M0 50H100' stroke-width='20' stroke='$value'/>",
                "<style>.a{stroke:$value;color:#0f0}</style><path class='a' d='M0 50H100' stroke-width='20'/>",
                "<g color='#0f0' fill='$value'><rect width='100' height='100'/></g>",
            )
            for (shape in shapes) drawSvg(defs + shape).assertPixel(expected, 50, 50, shape)
        }
    }

    /** The alpha of a fallback belongs to the fallback, not to the paint server that stands before it (SVG 2, 13.2). */
    @Test
    fun a_paint_server_is_not_faded_by_its_unused_fallback() {
        val tiles = "<pattern id='t' patternUnits='userSpaceOnUse' width='10' height='10'><rect width='10' height='10' fill='#00f'/></pattern>"
        for (fallback in listOf("rgba(0,255,0,.5)", "currentColor", "transparent")) {
            val attrs = "color='transparent' width='100' height='100'"
            val fill = drawSvg("<linearGradient id='g'>$redBlue</linearGradient><rect $attrs fill='url(#g) $fallback'/>")
            fill.assertPixel(0xF1000E, 5, 50, "gradient fill, $fallback")
            drawSvg("$tiles<rect $attrs fill='url(#t) $fallback'/>").assertPixel(0x0000FF, 5, 50, "pattern fill, $fallback")
            val line = "color='transparent' d='M0 40H100V60' fill='none' stroke-width='30'"
            val stroke = drawSvg("<linearGradient id='g'>$redBlue</linearGradient><path $line stroke='url(#g) $fallback'/>")
            stroke.assertPixel(0xF1000E, 5, 40, "gradient stroke, $fallback")
            drawSvg("$tiles<path $line stroke='url(#t) $fallback'/>").assertPixel(0x0000FF, 5, 40, "pattern stroke, $fallback")
        }
    }

    /** #1348: of several stops at one end, the outermost gives the colour outside (SVG 2, 14.2.2.1). */
    @Test
    fun two_stops_at_one_end_give_the_colour_outside() {
        fun stops(a: Double, b: Double) = "<stop offset='$a' stop-color='#f00'/><stop offset='$b' stop-color='#00f'/>"
        val end = drawSvg("<linearGradient id='g' x2='.5'>${stops(1.0, 1.0)}</linearGradient>$full")
        end.assertPixel(0xFF0000, 25, 50, "before the end")
        end.assertPixel(0x0000FF, 75, 50, "past the end")
        val start = drawSvg("<linearGradient id='g' x1='.5'>${stops(0.0, 0.0)}</linearGradient>$full")
        start.assertPixel(0xFF0000, 25, 50, "before the start")
        start.assertPixel(0x0000FF, 75, 50, "past the start")
        // An offset that goes back is raised to the end (#1347).
        val raised = drawSvg("<linearGradient id='g' x2='.5'>${stops(1.0, 0.3)}</linearGradient>$full")
        raised.assertPixel(0x0000FF, 75, 50, "a raised offset")
        val radial = drawSvg("<radialGradient id='g' r='.25'>${stops(1.0, 1.0)}</radialGradient>$full")
        radial.assertPixel(0xFF0000, 60, 50, "inside the circle")
        radial.assertPixel(0x0000FF, 90, 50, "outside the circle")
    }

    /** A pattern inside a pattern's tile draws, and the element of the pattern may name it for its content. */
    @Test
    fun a_pattern_draws_inside_a_pattern() {
        val inner = "<pattern id='in' patternUnits='userSpaceOnUse' width='10' height='10'><rect width='5' height='10' fill='#00f'/></pattern>"
        val outer = "id='g' patternUnits='userSpaceOnUse' width='50' height='50'"
        for (tile in listOf(
            "<pattern $outer fill='url(#in)'><rect width='50' height='50'/></pattern>",
            "<pattern $outer><rect width='50' height='50' fill='url(#in) #0f0'/></pattern>",
        )) {
            val r = drawSvg("$inner$tile$full")
            r.assertPixel(0x0000FF, 22, 25, tile)
            r.assertPixel(0xFFFFFF, 27, 25, tile)
            r.assertPixel(0x0000FF, 72, 75, tile)
        }
    }

    /** A pattern that its own content names again, itself or through another, is in error there (#209). */
    @Test
    fun a_pattern_that_names_itself_paints_its_fallback_or_nothing() {
        val attrs = "patternUnits='userSpaceOnUse' width='50' height='50'"
        for ((fallback, expected) in listOf("#0f0" to 0x00FF00, "none" to 0xFFFFFF, "" to 0xFFFFFF)) {
            val self = drawSvg("<pattern id='g' $attrs><rect width='50' height='50' fill='url(#g) $fallback'/></pattern>$full")
            self.assertPixel(expected, 25, 25, "itself, '$fallback'")
            val own = drawSvg("<pattern id='g' $attrs fill='url(#g) $fallback'><rect width='50' height='50'/></pattern>$full")
            own.assertPixel(expected, 25, 25, "on its element, '$fallback'")
            val pair = drawSvg(
                "<pattern id='g' $attrs><rect width='50' height='50' fill='url(#h)'/></pattern>" +
                    "<pattern id='h' $attrs><rect width='50' height='50' fill='url(#g) $fallback'/></pattern>$full",
            )
            pair.assertPixel(expected, 25, 25, "a pair, '$fallback'")
        }
    }

    /** Patterns in patterns cannot multiply their tiles without bound (#209). */
    @Test
    fun nested_patterns_end_within_the_budget_of_a_render() {
        val levels = (1..6).joinToString("") { i ->
            "<pattern id='p$i' patternUnits='userSpaceOnUse' width='.9' height='.9'><rect width='100' height='100' fill='url(#p${i + 1})'/></pattern>"
        }
        val body = "$levels<pattern id='p7' width='1' height='1'/><rect width='100' height='100' fill='url(#p1)'/>"
        var clips = 0
        val canvas = object : KiteCanvas by NoopCanvas {
            override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) { clips++ }
        }
        SvgImage.parse("<svg width='100' height='100'>$body</svg>".encodeToByteArray())!!.render(canvas, KiteMatrix.IDENTITY)
        assertTrue(clips in 12_000..600_000, "$clips clips")
    }

    /** The outlines of text filled with a pattern count in the budget too, and stop when the render is cancelled. */
    @Test
    fun nested_patterns_in_text_end_within_the_budget_of_a_render() {
        val levels = (1..6).joinToString("") { i ->
            "<pattern id='p$i' patternUnits='userSpaceOnUse' width='.9' height='.9'><text y='100' font-size='100' fill='url(#p${i + 1})'>M</text></pattern>"
        }
        val body = "$levels<pattern id='p7' width='1' height='1'/><text y='100' font-size='100' fill='url(#p1)'>M</text>"
        val svg = SvgImage.parse("<svg width='100' height='100'>$body</svg>".encodeToByteArray())!!
        var clips = 0
        val canvas = object : KiteCanvas by NoopCanvas {
            override val resolvesGlyphOutlines: Boolean get() = true
            override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath =
                KitePath.Builder().apply { rectangle(0.0, 0.0, 1000.0, 1000.0) }.build()
            override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
                check(++clips <= 600_000) { "The render goes on past its budget." }
            }
        }
        svg.render(canvas, KiteMatrix.IDENTITY)
        assertTrue(clips >= 1_000, "$clips clips")
        clips = 0
        svg.render(canvas, KiteMatrix.IDENTITY, SvgImage.Resources(), stop = { clips >= 100 })
        assertTrue(clips in 100..200, "$clips clips after a cancellation")
    }

    /** An inline SVG finds an id of another one in its document, styled by that one's own sheet. */
    @Test
    fun an_id_of_another_svg_in_the_document_is_found() {
        val html = KiteXml.parse(
            "<html><div><svg id='defs' style='display:none'><style>.s{stop-color:#00f}</style><linearGradient id='g'>" +
                "<stop class='s'/><stop class='s' offset='1'/></linearGradient><rect id='r' width='100' height='100' fill='url(#g)'/></svg></div>" +
                "<p><svg id='a' width='100' height='100'><rect width='100' height='100' fill='url(#g)'/></svg></p>" +
                "<svg id='b' width='100' height='100'><use href='#r'/></svg></html>",
        )
        for (id in listOf("a", "b")) drawInline(html, id).assertPixel(0x0000FF, 50, 50, id)
    }

    /** Draws the inline SVG [id] of the document [html]. */
    private fun drawInline(html: KiteXmlNode.Element, id: String): KiteRaster =
        KiteRasterCanvas(100, 100).also { inlineSvg(html, id).render(it, KiteMatrix.IDENTITY) }.toRaster()

    private fun inlineSvg(html: KiteXmlNode.Element, id: String): SvgImage {
        val pending = arrayListOf(html)
        while (pending.isNotEmpty()) {
            val el = pending.removeAt(0)
            if (el.tag == "svg" && el.attrs["id"] == id) return SvgImage.fromElement(el, SvgSiblings(html))!!
            pending += el.children.filterIsInstance<KiteXmlNode.Element>()
        }
        error("No SVG $id")
    }

    /** What an element borrowed from another SVG names is first looked up in its own SVG, not in the one that draws it. */
    @Test
    fun a_reference_in_a_borrowed_element_starts_in_its_own_svg() {
        fun flat(id: String, color: String) = "<linearGradient id='$id'><stop stop-color='$color'/></linearGradient>"
        val rect = "<rect width='100' height='100'"
        val half = "<rect width='50' height='100'/>"
        val sprite = flat("a", "#0f0") + flat("late", "#0f0") + "<linearGradient id='chain' href='#a'/>" +
            "<pattern id='tile' width='1' height='1'>$rect fill='#0f0'/></pattern><pattern id='tiles' href='#tile'/>" +
            "<clipPath id='clip'>$half</clipPath><mask id='mask'><g fill='#fff'>$half</g></mask><g id='inner'>$rect fill='#0f0'/></g>" +
            "<filter id='flood'><feFlood flood-color='#0f0'/></filter>" +
            "<symbol id='gradient'>$rect fill='url(#a)'/></symbol><symbol id='chained'>$rect fill='url(#chain)'/></symbol>" +
            "<symbol id='pattern'>$rect fill='url(#tiles)'/></symbol><symbol id='used'><use href='#inner'/></symbol>" +
            "<symbol id='stroke'><path d='M50 0V100' stroke-width='100' stroke='url(#a)'/></symbol>" +
            "<symbol id='filtered'>$rect filter='url(#flood)'/></symbol>" +
            "<symbol id='clipped'>$rect fill='#0f0' clip-path='url(#clip)'/></symbol><symbol id='masked'>$rect fill='#0f0' mask='url(#mask)'/></symbol>" +
            "<marker id='marker' markerUnits='userSpaceOnUse' markerWidth='100' markerHeight='100'>$rect fill='#0f0'/></marker>" +
            "<symbol id='marked'><path d='M0 0V1' marker-start='url(#marker)'/></symbol>" +
            "<g id='picture'>$rect fill='#0f0'/></g><filter id='image' x='0' y='0' width='1' height='1'><feImage href='#picture'/></filter>" +
            "<symbol id='pictured'>$rect filter='url(#image)'/></symbol>" +
            "<symbol id='plain'>$rect/></symbol>"
        val own = flat("a", "#f00") + flat("tile", "#f00") + "<clipPath id='clip'/><mask id='mask'/><g id='inner'/><filter id='flood'/>" +
            "<marker id='marker'/><g id='picture'/>"
        fun draw(body: String) = drawInline(
            KiteXml.parse("<html><svg id='sprite' style='display:none'>$sprite</svg><svg id='s' width='100' height='100'>$own$body</svg></html>"), "s",
        )
        for (id in listOf("gradient", "chained", "pattern", "used", "stroke", "filtered", "clipped", "masked", "marked", "pictured")) {
            draw("<use href='#$id'/>").assertPixel(0x00FF00, 25, 50, id)
        }
        // A text on a path starts where the path of its own SVG does, 60 down and not 20.
        fun textOnPath(defs: String, body: String): Double {
            val html = KiteXml.parse("<html><svg>$defs</svg><svg id='s' width='100' height='100'><path id='way' d='M0 20H100'/>$body</svg></html>")
            val canvas = RecordingCanvas()
            inlineSvg(html, "s").render(canvas, KiteMatrix.IDENTITY)
            return canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().first().textToDevice.f
        }
        val text = "<text id='t'><textPath href='#way'>x</textPath></text>"
        assertEquals(60.0, textOnPath("<path id='way' d='M0 60H100'/>$text", "<use href='#t'/>"), 1e-6)
        assertEquals(20.0, textOnPath("<path id='way' d='M0 60H100'/>", text), 1e-6)
        // What the use itself declares stands in the SVG that draws, and so does what its shapes name.
        draw("<use href='#plain' fill='url(#a)'/>").assertPixel(0xFF0000, 25, 50, "the paint of the use")
        draw("$rect fill='url(#a)'/>").assertPixel(0xFF0000, 25, 50, "an own shape")
        draw("<use href='#gradient'/>$rect fill='url(#a)'/>").assertPixel(0xFF0000, 25, 50, "an own shape after a borrowed one")
    }

    /** #1350: the initial stroke is none, for a line too (SVG 2, 13.5.1). */
    @Test
    fun a_line_without_a_stroke_does_not_show() {
        for (stroke in listOf("stroke='none'", "", "style='stroke:none'", "stroke='url(#nope)'", "fill='#f00'")) {
            drawSvg("<line x1='0' y1='50' x2='100' y2='50' $stroke stroke-width='10'/>").assertPixel(0xFFFFFF, 50, 50, stroke)
        }
        drawSvg("<g stroke='#f00'><line x1='0' y1='50' x2='100' y2='50' stroke-width='10'/></g>").assertPixel(0xFF0000, 50, 50)
    }

    /** #1382: currentColor in a stop is the color of the stop, which it inherits like any element. */
    @Test
    fun a_stop_in_the_current_color_takes_the_color_it_inherits() {
        for (stop in listOf(
            "<g color='#f00'><linearGradient id='g'><stop stop-color='currentColor'/></linearGradient></g>",
            "<linearGradient id='g' color='#f00'><stop style='stop-color:currentcolor'/></linearGradient>",
            "<linearGradient id='g'><stop color='#f00' stop-color='currentColor'/></linearGradient>",
            "<style>stop{color:#f00}</style><linearGradient id='g'><stop stop-color='currentColor'/></linearGradient>",
            "<linearGradient id='g' color='#f00'><stop color='inherit' stop-color='currentColor'/></linearGradient>",
        )) drawSvg("$stop<g color='#00f'>$full</g>").assertPixel(0xFF0000, 50, 50, stop)
        val half = "<linearGradient id='g' color='rgba(255,0,0,.5)'><stop stop-color='currentColor'/></linearGradient>$full"
        drawSvg(half).assertPixel(0xFF7F7F, 50, 50, half)
        drawSvg("<linearGradient id='g'><stop stop-color='currentColor'/></linearGradient>$full").assertPixel(0x000000, 50, 50, "the initial color")
    }

    /** #1367: a vector with no length and an end circle with no radius paint the last stop (SVG 2, 14.2.2 and 14.2.3). */
    @Test
    fun a_gradient_with_no_length_paints_its_last_stop() {
        val faded = "<stop offset='0' stop-color='#f00'/><stop offset='1' stop-color='#00f' stop-opacity='.5'/>"
        for (gradient in listOf(
            "linearGradient id='g' x1='.5' y1='.5' x2='.5' y2='.5'",
            "linearGradient id='g' gradientUnits='userSpaceOnUse' x1='50' y1='50' x2='50' y2='50' spreadMethod='repeat'",
            "radialGradient id='g' r='0'",
            "radialGradient id='g' r='0' fx='.2'",
        )) {
            val name = gradient.substringBefore(' ')
            val r = drawSvg("<$gradient>$redBlue</$name>$full")
            for ((x, y) in listOf(5 to 5, 50 to 50, 95 to 95)) r.assertPixel(0x0000FF, x, y, gradient)
            drawSvg("<$gradient>$faded</$name>$full").assertPixel(0x7F7FFF, 20, 80, gradient)
            drawSvg("<$gradient>$redBlue</$name><path d='M0 50H100' stroke='url(#g)' stroke-width='20'/>").assertPixel(0x0000FF, 50, 50, "$gradient stroke")
        }
    }
}
