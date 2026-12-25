package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `<use>`, `<image>`, `<text>`, gradients and `clip-path`. */
class SvgFeaturesTest {

    private fun calls(svg: String, load: ((String) -> ByteArray?)? = null): List<RecordingCanvas.Call> {
        val img = SvgImage.parse(svg.encodeToByteArray())
        assertNotNull(img, "SVG parses")
        val rc = RecordingCanvas()
        img.render(rc, KiteMatrix.IDENTITY, load)
        return rc.calls
    }

    private fun fills(svg: String, load: ((String) -> ByteArray?)? = null) =
        calls(svg, load).filterIsInstance<RecordingCanvas.Call.Fill>()

    /* ─── use ────────────────────────────────────────────────────────────── */

    @Test
    fun use_paints_the_element_it_points_at() {
        val f = fills(
            """<svg width="100" height="100">
                 <defs><rect id="r" width="10" height="10" fill="red"/></defs>
                 <use href="#r" x="20" y="30"/>
               </svg>""",
        )
        assertEquals(1, f.size, "the defs copy does not paint, the use does")
        assertEquals(20.0, f[0].ctm.e, 1e-9)
        assertEquals(30.0, f[0].ctm.f, 1e-9)
    }

    @Test
    fun use_of_a_symbol_paints_its_children() {
        val f = fills(
            """<svg width="50" height="50">
                 <symbol id="s"><circle cx="5" cy="5" r="4" fill="blue"/></symbol>
                 <use href="#s"/>
               </svg>""",
        )
        assertEquals(1, f.size)
    }

    @Test
    fun a_use_of_a_symbol_is_a_viewport_of_its_view_box() {
        // A 10 by 10 viewBox in a 100 by 50 viewport at (20, 30): a red square from (45, 30) to (95, 80) (#704).
        val calls = calls(
            """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100">
                 <defs><symbol id="s" viewBox="0 0 10 10" fill="red"><rect width="10" height="10"/></symbol></defs>
                 <use href="#s" x="20" y="30" width="100" height="50"/>
               </svg>""",
        )
        val fill = calls.filterIsInstance<RecordingCanvas.Call.Fill>().single()
        assertEquals(RgbColor(1.0, 0.0, 0.0), fill.color, "the symbol's fill reaches its child")
        val b = assertNotNull(fill.path.rectangleBounds(fill.ctm))
        assertEquals(listOf(45.0, 30.0, 95.0, 80.0), listOf(b.left, b.bottom, b.right, b.top).map { kotlin.math.round(it) })
        assertTrue(calls.any { it is RecordingCanvas.Call.PushClip }, "the viewport clips")
        // Without a viewBox the symbol draws in its own units, its paint still inherited.
        val plain = fills("""<svg width="50" height="50"><symbol id="s" fill="red"><rect width="10" height="10"/></symbol><use href="#s"/></svg>""")
        assertEquals(RgbColor(1.0, 0.0, 0.0), plain.single().color)
        // A zero width disables the instance.
        assertTrue(fills("""<svg width="50" height="50"><symbol id="s"><rect width="10" height="10"/></symbol><use href="#s" width="0"/></svg>""").isEmpty())
    }

    @Test
    fun a_use_cycle_stops_instead_of_hanging() {
        val f = fills(
            """<svg width="10" height="10">
                 <g id="a"><use href="#b"/></g>
                 <g id="b"><use href="#a"/><rect width="2" height="2" fill="red"/></g>
               </svg>""",
        )
        assertTrue(f.isNotEmpty(), "the rect still paints")
    }

    @Test
    fun a_multi_node_gradient_cycle_stops_instead_of_overflowing() {
        val drawn = calls(
            """<svg width="10" height="10">
                 <defs>
                   <linearGradient id="a" href="#b"/>
                   <linearGradient id="b" href="#a"/>
                 </defs>
                 <rect width="10" height="10" fill="url(#a)"/>
               </svg>""",
        )
        // Neither gradient has a stop, so they paint nothing (SVG 2, 14.2.4.3).
        assertTrue(drawn.none { it is RecordingCanvas.Call.Fill }, "the cyclic paint server terminates")
    }

    @Test
    fun deeply_nested_id_indexing_does_not_use_the_call_stack() {
        val svg = buildString {
            append("<svg width=\"10\" height=\"10\"><use href=\"#r\"/>")
            repeat(5_000) { append("<g>") }
            append("<rect id=\"r\" width=\"2\" height=\"2\"/>")
            repeat(5_000) { append("</g>") }
            append("</svg>")
        }
        assertTrue(fills(svg).isNotEmpty())
    }

    /* ─── image ──────────────────────────────────────────────────────────── */

    @Test
    fun an_image_from_a_loader_draws() {
        val drawn = calls(
            """<svg width="50" height="50"><image href="pic.bmp" x="5" y="6" width="20" height="10"/></svg>""",
        ) { if (it == "pic.bmp") bmp2x1() else null }
        val image = drawn.filterIsInstance<RecordingCanvas.Call.Image>().singleOrNull()
        assertNotNull(image, "the image draws (got $drawn)")
        assertEquals(20.0, image.ctm.a, 1e-9)
        assertEquals(-10.0, image.ctm.d, 1e-9, "the unit square is flipped for y-down SVG")
        assertEquals(5.0, image.ctm.e, 1e-9)
        assertEquals(16.0, image.ctm.f, 1e-9, "y + height, since the flip moves the origin")
    }

    @Test
    fun an_image_from_a_data_uri_draws_with_no_loader() {
        val uri = "data:image/bmp;base64," + base64(bmp2x1())
        val drawn = calls("""<svg width="10" height="10"><image href="$uri" width="4" height="4"/></svg>""")
        assertTrue(drawn.any { it is RecordingCanvas.Call.Image }, "got $drawn")
    }

    @Test
    fun image_percentage_coordinates_and_dimensions_use_their_axis() {
        val image = calls(
            """<svg width="200" height="100"><image href="pic.bmp" x="10%" y="20%" width="50%" height="40%" preserveAspectRatio="none"/></svg>""",
        ) { bmp2x1() }.filterIsInstance<RecordingCanvas.Call.Image>().single()
        assertEquals(100.0, image.ctm.a, 1e-9)
        assertEquals(-40.0, image.ctm.d, 1e-9)
        assertEquals(20.0, image.ctm.e, 1e-9)
        assertEquals(60.0, image.ctm.f, 1e-9)
    }

    @Test
    fun an_image_fits_its_box_by_preserve_aspect_ratio() {
        // SVG 2, 12.2: the picture's intrinsic size is its viewBox; a 2 by 1 picture in a 100 by 100 box (#710).
        fun drawn(par: String) = calls("<svg width='100' height='100'><image href='pic.bmp' width='100' height='100' $par/></svg>") { bmp2x1() }
        val meet = drawn("").filterIsInstance<RecordingCanvas.Call.Image>().single()
        assertEquals(listOf(100.0, -50.0, 0.0, 75.0), listOf(meet.ctm.a, meet.ctm.d, meet.ctm.e, meet.ctm.f), "100 by 50 at y = 25")
        val none = drawn("preserveAspectRatio='none'").filterIsInstance<RecordingCanvas.Call.Image>().single()
        assertEquals(listOf(100.0, -100.0, 0.0, 100.0), listOf(none.ctm.a, none.ctm.d, none.ctm.e, none.ctm.f))
        val sliced = drawn("preserveAspectRatio='xMidYMid slice'")
        val slice = sliced.filterIsInstance<RecordingCanvas.Call.Image>().single()
        assertEquals(listOf(200.0, -100.0, -50.0, 100.0), listOf(slice.ctm.a, slice.ctm.d, slice.ctm.e, slice.ctm.f), "200 by 100 at x = -50")
        assertTrue(sliced.any { it is RecordingCanvas.Call.PushClip }, "slice clips to the box")
        val top = drawn("preserveAspectRatio='xMinYMin meet'").filterIsInstance<RecordingCanvas.Call.Image>().single()
        assertEquals(50.0, top.ctm.f, 1e-9, "at the top")
    }

    @Test
    fun explicit_zero_image_dimensions_disable_rendering() {
        for (dimensions in listOf(
            "width='0%' height='50%'", "width='50%' height='0%'",
            "width='0' height='10'", "width='10' height='0'",
        )) {
            val drawn = calls("<svg width='200' height='100'><image href='pic.bmp' $dimensions/></svg>") { bmp2x1() }
            assertTrue(drawn.none { it is RecordingCanvas.Call.Image }, dimensions)
        }
        for (dimensions in listOf("", "width='auto' height='auto'", "width='' height=''", "width='wide' height='tall'")) {
            val image = calls("<svg width='200' height='100'><image href='pic.bmp' $dimensions/></svg>") { bmp2x1() }
                .filterIsInstance<RecordingCanvas.Call.Image>().single()
            assertEquals(2.0, image.ctm.a, 1e-9, dimensions)
            assertEquals(-1.0, image.ctm.d, 1e-9, dimensions)
        }
    }

    @Test
    fun one_auto_image_side_follows_the_intrinsic_aspect_ratio() {
        // #263: the 2 by 1 image keeps its shape when only one side is given.
        for ((dimensions, size) in listOf("width='40'" to (40.0 to 20.0), "height='40'" to (80.0 to 40.0), "width='40' height=''" to (40.0 to 20.0))) {
            val image = calls("<svg width='200' height='100'><image href='pic.bmp' $dimensions/></svg>") { bmp2x1() }
                .filterIsInstance<RecordingCanvas.Call.Image>().single()
            assertEquals(size.first, image.ctm.a, 1e-9, dimensions)
            assertEquals(-size.second, image.ctm.d, 1e-9, dimensions)
        }
    }

    /* ─── text ───────────────────────────────────────────────────────────── */

    @Test
    fun text_draws_its_characters() {
        val runs = calls("""<svg width="100" height="20"><text x="4" y="15">Hi</text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(1, runs.size)
        assertEquals("Hi", runs[0].text)
        assertEquals(4.0, runs[0].textToDevice.e, 1e-9)
        assertEquals(15.0, runs[0].textToDevice.f, 1e-9)
        assertEquals(-1.0, runs[0].textToDevice.d, 1e-9, "text space is y-up inside a y-down SVG")
    }

    @Test
    fun a_middle_anchor_centres_the_run() {
        val start = calls("""<svg width="100" height="20"><text x="50" y="10">Hello</text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        val middle = calls("""<svg width="100" height="20"><text x="50" y="10" text-anchor="middle">Hello</text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        assertTrue(middle.textToDevice.e < start.textToDevice.e, "the middle anchor shifts left")
    }

    @Test
    fun a_tspan_can_move_the_pen() {
        val runs = calls(
            """<svg width="100" height="40"><text x="0" y="10">one<tspan x="0" y="30">two</tspan></text></svg>""",
        ).filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf("one", "two"), runs.map { it.text })
        assertEquals(30.0, runs[1].textToDevice.f, 1e-9)
    }

    @Test
    fun a_text_offset_moves_the_first_character() {
        // A 10 by 5 offset on the text element itself (#181).
        val run = calls("""<svg width="100" height="40"><text y="20" dx="10" dy="5">Hi</text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        assertEquals("Hi", run.text)
        assertEquals(10.0, run.textToDevice.e, 1e-9)
        assertEquals(25.0, run.textToDevice.f, 1e-9)
    }

    @Test
    fun position_lists_place_each_character() {
        // SVG 1.1, 10.4: the n-th value of a list belongs to the n-th character (#181).
        val runs = calls("""<svg width="200" height="60"><text x="10 50" y="20" dx="0 0 5" dy="0 0 7">ABC</text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf("A", "B", "C"), runs.map { it.text })
        assertEquals(10.0, runs[0].textToDevice.e, 1e-9)
        assertEquals(50.0, runs[1].textToDevice.e, 1e-9)
        // C follows the advance of B (667 in Helvetica) and adds its own offsets.
        assertEquals(50.0 + 667 * 16 / 1000.0 + 5.0, runs[2].textToDevice.e, 1e-9)
        assertEquals(27.0, runs[2].textToDevice.f, 1e-9)
    }

    @Test
    fun a_tspan_list_wins_only_for_the_characters_it_has_values_for() {
        // SVG 1.1, 10.5: the nearest element with a value for a character wins (#181).
        val runs = calls("""<svg width="200" height="40"><text x="10 30 60" y="20">A<tspan x="100">BC</tspan></text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf("A", "B", "C"), runs.map { it.text })
        assertEquals(listOf(10.0, 100.0, 60.0), runs.map { it.textToDevice.e })
    }

    @Test
    fun rotate_turns_each_character_and_repeats_its_last_value() {
        val runs = calls("""<svg width="200" height="40"><text x="10" y="20" rotate="90">AB</text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf("A", "B"), runs.map { it.text })
        for (run in runs) {
            // Text x runs down the page, and text y (up) runs along +x.
            val m = run.textToDevice
            assertEquals(0.0, m.a, 1e-9); assertEquals(1.0, m.b, 1e-9)
            assertEquals(1.0, m.c, 1e-9); assertEquals(0.0, m.d, 1e-9)
        }
        // The pen still moves along the line: B starts one advance of A (667) later.
        assertEquals(10.0 + 667 * 16 / 1000.0, runs[1].textToDevice.e, 1e-9)
        assertEquals(20.0, runs[1].textToDevice.f, 1e-9)
    }

    @Test
    fun a_middle_anchor_centres_the_whole_chunk_across_tspans() {
        // SVG 1.1, 10.9.1: text-anchor aligns a text chunk, not each tspan.
        val runs = calls("""<svg width="200" height="40"><text x="100" y="20" text-anchor="middle">AB<tspan fill="red">CD</tspan></text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf("AB", "CD"), runs.map { it.text })
        // A, B, C and D in Helvetica at 16: (667 + 667 + 722 + 722) * 16 / 1000.
        assertEquals(100.0 - 44.448 / 2, runs[0].textToDevice.e, 1e-9)
        assertEquals(runs[0].textToDevice.e + (667 + 667) * 16 / 1000.0, runs[1].textToDevice.e, 1e-9)
    }

    /* ─── gradients ──────────────────────────────────────────────────────── */

    private fun gradient(svg: String, id: String): KiteXmlNode.Element {
        val root = KiteXml.parse(svg)
        fun find(el: KiteXmlNode.Element): KiteXmlNode.Element? {
            if (el.attrs["id"] == id) return el
            for (c in el.children) if (c is KiteXmlNode.Element) find(c)?.let { return it }
            return null
        }
        return find(root)!!
    }

    private fun find(svg: String): (String, KiteXmlNode.Element) -> KiteXmlNode.Element? {
        val out = LinkedHashMap<String, KiteXmlNode.Element>()
        fun scan(el: KiteXmlNode.Element) {
            el.attrs["id"]?.let { if (it !in out) out[it] = el }
            for (c in el.children) if (c is KiteXmlNode.Element) scan(c)
        }
        scan(KiteXml.parse(svg))
        return { id, _ -> out[id] }
    }

    @Test
    fun a_linear_gradient_becomes_an_axial_shading() {
        val svg = """
            <svg><linearGradient id="g" x1="0" y1="0" x2="1" y2="0">
              <stop offset="0" stop-color="#ff0000"/><stop offset="1" stop-color="#0000ff"/>
            </linearGradient></svg>
        """.trimIndent()
        val parsed = SvgGradient.parse(gradient(svg, "g"), find(svg))
        assertNotNull(parsed)
        val axial = parsed.shading as KiteShading.Axial
        assertTrue(parsed.objectBoundingBox, "objectBoundingBox is the default")
        assertEquals(listOf(0.0, 0.0, 1.0, 0.0), axial.coords.toList())
        val start = axial.function.evaluate(doubleArrayOf(0.0))
        val end = axial.function.evaluate(doubleArrayOf(1.0))
        assertEquals(1.0, start[0], 1e-9, "red at t=0")
        assertEquals(1.0, end[2], 1e-9, "blue at t=1")
    }

    @Test
    fun a_radial_gradient_becomes_a_radial_shading() {
        val svg = """
            <svg><radialGradient id="g" cx="0.5" cy="0.5" r="0.5">
              <stop offset="0" stop-color="white"/><stop offset="1" stop-color="black"/>
            </radialGradient></svg>
        """.trimIndent()
        val parsed = SvgGradient.parse(gradient(svg, "g"), find(svg))!!
        val radial = parsed.shading as KiteShading.Radial
        assertEquals(listOf(0.5, 0.5, 0.0, 0.5, 0.5, 0.5), radial.coords.toList())
    }

    /** `auto` takes the other radius, and a zero draws nothing (SVG 2, geometry properties, `rx`; #1392). */
    @Test
    fun an_ellipse_with_one_radius_is_a_circle() {
        val inked = { body: String -> drawSvg(body).let { r -> (0 until 100).sumOf { y -> (0 until 100).count { x -> r[x, y] and 0xFFFFFF != 0xFFFFFF } } } }
        val circle = inked("""<circle cx="50" cy="50" r="30"/>""")
        assertTrue(circle > 2800)
        for (radii in listOf("""rx="30" ry="30"""", """rx="30"""", """ry="30"""", """rx="30" ry="auto"""", """rx="auto" ry="30"""", """rx="-1" ry="30"""")) {
            assertEquals(circle, inked("""<ellipse cx="50" cy="50" $radii/>"""), radii)
            assertEquals(circle, inked("""<clipPath id="c"><ellipse cx="50" cy="50" $radii/></clipPath><rect width="100" height="100" clip-path="url(#c)"/>"""), "clip, $radii")
        }
        for (radii in listOf("", """rx="30" ry="0"""", """rx="auto" ry="auto"""")) assertEquals(0, inked("""<ellipse cx="50" cy="50" $radii/>"""), radii)
        val root = SvgImage.parse("""<svg xmlns="http://www.w3.org/2000/svg"><ellipse id="e" cx="50" cy="50" rx="30"/></svg>""".encodeToByteArray())!!
        val box = SvgGeometry(root.source).boundingBox(root.byId("e")!!)!!
        assertEquals(listOf(20.0, 20.0, 60.0, 60.0), listOf(box.left, box.bottom, box.width, box.height))
        // The corners of a rectangle follow the same rule.
        val corner = { radii: String -> drawSvg("""<rect width="100" height="100" $radii/>""")[1, 1] and 0xFFFFFF }
        assertEquals(0xFFFFFF, corner("""rx="auto" ry="30""""))
        assertEquals(0, corner("""rx="0" ry="30""""))
    }

    @Test
    fun the_focal_radius_of_svg_2_sizes_the_start_circle() {
        fun coords(fr: String): List<Double> {
            val svg = """
                <svg><radialGradient id="g" cx="0.5" cy="0.5" r="0.5" fx="0.4" fr="$fr">
                  <stop offset="0" stop-color="white"/><stop offset="1" stop-color="black"/>
                </radialGradient></svg>
            """.trimIndent()
            return (SvgGradient.parse(gradient(svg, "g"), find(svg))!!.shading as KiteShading.Radial).coords.toList()
        }
        assertEquals(listOf(0.4, 0.5, 0.1, 0.5, 0.5, 0.5), coords("0.1"))
        assertEquals(0.0, coords("-0.2")[2], "a negative radius is no circle")
    }

    @Test
    fun hostile_gradient_coordinates_cannot_inject_non_finite_geometry() {
        val svg = """
            <svg><radialGradient id="g" cx="NaN" cy="Infinity" r="-1">
              <stop offset="0" stop-color="white"/><stop offset="1" stop-color="black"/>
            </radialGradient></svg>
        """.trimIndent()
        val radial = SvgGradient.parse(gradient(svg, "g"), find(svg))!!.shading as KiteShading.Radial
        assertEquals(listOf(0.5, 0.5, 0.0, 0.5, 0.5, 0.5), radial.coords.toList())
    }

    @Test
    fun a_gradient_borrows_the_stops_it_references() {
        val svg = """
            <svg>
              <linearGradient id="base"><stop offset="0" stop-color="red"/><stop offset="1" stop-color="lime"/></linearGradient>
              <linearGradient id="g" href="#base" x1="0" y1="0" x2="0" y2="1"/>
            </svg>
        """.trimIndent()
        val parsed = SvgGradient.parse(gradient(svg, "g"), find(svg))!!
        val axial = parsed.shading as KiteShading.Axial
        assertEquals(1.0, axial.function.evaluate(doubleArrayOf(0.0))[0], 1e-9, "red from the referenced stops")
        assertEquals(listOf(0.0, 0.0, 0.0, 1.0), axial.coords.toList(), "its own geometry")
    }

    @Test
    fun a_percentage_offset_reads_as_a_fraction() {
        val svg = """
            <svg><linearGradient id="g">
              <stop offset="0%" stop-color="red"/><stop offset="50%" stop-color="lime"/><stop offset="100%" stop-color="blue"/>
            </linearGradient></svg>
        """.trimIndent()
        val axial = SvgGradient.parse(gradient(svg, "g"), find(svg))!!.shading as KiteShading.Axial
        assertEquals(1.0, axial.function.evaluate(doubleArrayOf(0.5))[1], 1e-9, "lime at the midpoint")
    }

    @Test
    fun a_gradient_fill_still_paints_the_shape() {
        val drawn = calls(
            """<svg width="20" height="20">
                 <linearGradient id="g"><stop offset="0" stop-color="red"/><stop offset="1" stop-color="blue"/></linearGradient>
                 <rect width="20" height="20" fill="url(#g)"/>
               </svg>""",
        )
        assertTrue(drawn.any { it is RecordingCanvas.Call.Fill }, "got $drawn")
    }

    /** [minX, minY, maxX, maxY] of the fill region of [fill] in device space. */
    private fun deviceBounds(fill: RecordingCanvas.Call.Fill): List<Double> {
        val m = fill.ctm
        val points = fill.path.segments.mapNotNull {
            when (it) {
                is KitePath.Segment.MoveTo -> it.x to it.y
                is KitePath.Segment.LineTo -> it.x to it.y
                else -> null
            }
        }.map { (x, y) -> (m.a * x + m.c * y + m.e) to (m.b * x + m.d * y + m.f) }
        return listOf(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })
    }

    private fun assertNear(expected: List<Double>, actual: List<Double>, message: String) =
        assertTrue(expected.zip(actual).all { (e, a) -> kotlin.math.abs(e - a) < 1e-9 }, "$message: expected $expected, got $actual")

    /** Where [fill]'s matrix puts the gradient-space point ([x], [y]). */
    private fun gradientPoint(fill: RecordingCanvas.Call.Fill, x: Double, y: Double) =
        fill.ctm.let { listOf(it.a * x + it.c * y + it.e, it.b * x + it.d * y + it.f) }

    private fun gradientSquare(gradientAttrs: String) = fills(
        """<svg width="100" height="100" viewBox="0 0 50 50">
             <linearGradient id="g" $gradientAttrs><stop offset="0" stop-color="red"/><stop offset="1" stop-color="blue"/></linearGradient>
             <rect x="10" y="10" width="20" height="20" fill="url(#g)"/>
           </svg>""",
    ).single()

    @Test
    fun a_gradient_fill_covers_its_shape_once() {
        // The viewBox scales by 2, so the square covers (20, 20) to (60, 60) on the device.
        val fill = gradientSquare("")
        assertNear(listOf(20.0, 20.0, 60.0, 60.0), deviceBounds(fill), "fill region")
        assertNear(listOf(20.0, 20.0), gradientPoint(fill, 0.0, 0.0), "gradient box origin")
        assertNear(listOf(60.0, 60.0), gradientPoint(fill, 1.0, 1.0), "gradient box corner")
    }

    @Test
    fun a_gradient_transform_moves_the_gradient_but_not_the_shape() {
        val rotated = gradientSquare("gradientTransform='rotate(90)'")
        assertNear(listOf(20.0, 20.0, 60.0, 60.0), deviceBounds(rotated), "fill region")
        // Rotating the unit box by 90 degrees sends (1, 0) to (0, 1), the square's bottom left corner.
        assertNear(listOf(20.0, 60.0), gradientPoint(rotated, 1.0, 0.0), "rotated axis end")

        val user = gradientSquare("gradientUnits='userSpaceOnUse' gradientTransform='translate(5 0)'")
        assertNear(listOf(20.0, 20.0, 60.0, 60.0), deviceBounds(user), "fill region")
        assertNear(listOf(10.0, 0.0), gradientPoint(user, 0.0, 0.0), "user space origin")
    }

    @Test
    fun a_gradient_transform_without_an_inverse_paints_nothing() {
        assertTrue(calls(
            """<svg width="20" height="20">
                 <linearGradient id="g" gradientTransform="scale(0)"><stop offset="0" stop-color="red"/></linearGradient>
                 <rect width="20" height="20" fill="url(#g)"/>
               </svg>""",
        ).none { it is RecordingCanvas.Call.Fill })
    }

    @Test
    fun a_fill_pointing_at_nothing_paints_its_fallback_and_not_the_inherited_colour() {
        val f = fills("""<svg width="10" height="10" fill="red"><rect width="5" height="5" fill="url(#gone)"/><rect width="5" height="5" fill="url(#gone) blue"/></svg>""")
        assertEquals(RgbColor(0.0, 0.0, 1.0), f.single().color)
    }

    /* ─── clip and visibility ────────────────────────────────────────────── */

    @Test
    fun a_clip_path_wraps_the_shape() {
        val drawn = calls(
            """<svg width="30" height="30">
                 <clipPath id="c"><rect width="10" height="10"/></clipPath>
                 <rect width="30" height="30" fill="red" clip-path="url(#c)"/>
               </svg>""",
        )
        val pushAt = drawn.indexOfFirst { it is RecordingCanvas.Call.PushClip }
        val fillAt = drawn.indexOfFirst { it is RecordingCanvas.Call.Fill }
        val popAt = drawn.indexOfFirst { it is RecordingCanvas.Call.PopClip }
        assertTrue(pushAt in 0 until fillAt && fillAt < popAt, "clip brackets the fill (got $drawn)")
    }

    @Test
    fun display_none_and_visibility_hidden_paint_nothing() {
        assertTrue(fills("""<svg width="10" height="10"><rect width="5" height="5" fill="red" display="none"/></svg>""").isEmpty())
        assertTrue(fills("""<svg width="10" height="10"><rect width="5" height="5" fill="red" visibility="hidden"/></svg>""").isEmpty())
    }

    @Test
    fun fill_opacity_multiplies_into_the_alpha() {
        val f = fills("""<svg width="10" height="10"><rect width="5" height="5" fill="red" opacity="0.5" fill-opacity="0.5"/></svg>""")
        assertEquals(0.25, f.single().alpha, 1e-9)
    }

    @Test
    fun a_style_attribute_beats_the_presentation_attribute() {
        val f = fills("""<svg width="10" height="10"><rect width="5" height="5" fill="red" style="fill:#0000ff"/></svg>""")
        assertEquals(1.0, f.single().color.b, 1e-9)
    }

    @Test
    fun the_space_before_a_tspan_survives_and_advances_the_pen() {
        val runs = calls("""<svg width="100" height="40"><text x="0" y="20">Hello <tspan fill="red">world</tspan></text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(2, runs.size)
        assertEquals(0.0, runs[0].textToDevice.e, 1e-9)
        // "Hello " in Helvetica at 16: (722 + 556 + 222 + 222 + 556 + 278) * 16 / 1000.
        assertEquals(40.896, runs[1].textToDevice.e, 1e-9)
        assertEquals("world", runs[1].text)
        assertEquals(1.0, runs[1].color.r, 1e-9, "the tspan keeps its own fill")
    }

    @Test
    fun a_nested_tspan_keeps_its_text() {
        val runs = calls("""<svg width="100" height="40"><text x="0" y="20"><tspan>out<tspan>in</tspan></tspan></text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf("out", "in"), runs.map { it.text })
        assertTrue(runs[1].textToDevice.e > runs[0].textToDevice.e, "the inner run starts where the outer one ends")
    }

    @Test
    fun a_translucent_group_composites_once() {
        val drawn = calls(
            """<svg width="40" height="40"><g opacity="0.5">
                 <rect width="20" height="20" fill="red"/><rect x="5" y="5" width="20" height="20" fill="red"/>
               </g></svg>""",
        )
        val group = drawn.filterIsInstance<RecordingCanvas.Call.PushGroup>().single()
        assertEquals(0.5, group.alpha, 1e-9)
        val f = drawn.filterIsInstance<RecordingCanvas.Call.Fill>()
        assertEquals(listOf(1.0, 1.0), f.map { it.alpha }, "the shapes paint at full alpha inside the group")
        val push = drawn.indexOf(group)
        val pop = drawn.indexOfFirst { it is RecordingCanvas.Call.PopGroup }
        assertTrue(f.all { drawn.indexOf(it) in push..pop }, "the group brackets both shapes (got $drawn)")
    }

    @Test
    fun mix_blend_mode_and_isolation_open_groups() {
        val drawn = calls(
            """<svg width="40" height="40"><g style="isolation: isolate">
                 <rect width="20" height="20" fill="red"/><rect x="5" y="5" width="20" height="20" fill="blue" style="mix-blend-mode: multiply"/>
               </g></svg>""",
        )
        val groups = drawn.filterIsInstance<RecordingCanvas.Call.PushGroup>()
        assertEquals(listOf(KiteBlendMode.Normal, KiteBlendMode.Multiply), groups.map { it.blendMode })
        assertTrue(groups.all { it.isolated && it.alpha == 1.0 })
        val blue = drawn.indexOfFirst { it is RecordingCanvas.Call.Fill && it.color.b > 0.9 }
        assertTrue(drawn.indexOf(groups[1]) < blue, "the multiply group holds the blue square")
    }

    @Test
    fun text_with_no_fill_paints_only_its_stroke() {
        // A canvas with no host outlines paints the text filled in the stroke colour.
        val runs = calls("""<svg width="40" height="40"><text y="20" fill="none" stroke="red">Hi</text></svg>""")
            .filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(1, runs.size)
        assertEquals(1.0, runs.single().color.r, 1e-9)
        assertEquals(0.0, runs.single().color.b, 1e-9)
        val none = calls("""<svg width="40" height="40"><text y="20" fill="none">Hi</text></svg>""")
        assertTrue(none.none { it is RecordingCanvas.Call.Glyphs }, "no fill and no stroke paints nothing")
    }

    @Test
    fun stroked_and_gradient_text_paint_the_host_outline() {
        val rc = RecordingCanvas()
        // Each glyph of the host face is a square 500 units wide, so the pen reads each one.
        val square = KitePath.Builder().apply { rectangle(0.0, 0.0, 500.0, 500.0) }.build()
        val outlined = object : KiteCanvas by rc {
            override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath = square
        }
        val img = SvgImage.parse(
            """<svg width="100" height="40">
                 <linearGradient id="g"><stop offset="0" stop-color="red"/><stop offset="1" stop-color="blue"/></linearGradient>
                 <text x="10" y="30" font-size="20" fill="url(#g)" stroke="green" stroke-width="2">ab</text>
               </svg>""".encodeToByteArray(),
        )
        assertNotNull(img).render(outlined, KiteMatrix.IDENTITY)
        assertTrue(rc.calls.none { it is RecordingCanvas.Call.Glyphs }, "no flat-colour glyphs: ${rc.calls}")
        val stroke = rc.calls.filterIsInstance<RecordingCanvas.Call.Stroke>().single()
        assertEquals(2.0, stroke.lineWidth, 1e-9)
        // Squares of 10 user units up from the baseline at 30; the second starts after the 556 unit advance of "a".
        val b = assertNotNull(stroke.path.rectangleBounds(stroke.ctm))
        assertNear(listOf(10.0, 20.0, 10.0 + 556 * 0.02 + 10.0, 30.0), listOf(b.left, b.bottom, b.right, b.top), "the stroked outline")
        assertTrue(rc.calls.any { it is RecordingCanvas.Call.PushClip || it is RecordingCanvas.Call.Fill }, "the gradient fills the outline")
    }

    @Test
    fun a_gradient_stroke_fills_the_outline_of_the_stroke() {
        val drawn = calls(
            """<svg width="40" height="40">
                 <linearGradient id="g"><stop offset="0" stop-color="red"/><stop offset="1" stop-color="blue"/></linearGradient>
                 <rect x="5" y="5" width="30" height="30" fill="none" stroke="url(#g)" stroke-width="4"/>
               </svg>""",
        )
        assertTrue(drawn.none { it is RecordingCanvas.Call.Stroke }, "no stroke in one flat colour")
        // The outline of a stroke 4 wide around the square, with mitred corners, runs from 3 to 37.
        assertNear(listOf(3.0, 3.0, 37.0, 37.0), deviceBounds(drawn.filterIsInstance<RecordingCanvas.Call.Fill>().single()), "outline")
    }

    @Test
    fun a_gradient_stroke_on_a_shape_without_area_keeps_the_gradient_middle() {
        // A horizontal line has no bounding box height, so the gradient cannot map onto it (#90).
        val drawn = calls(
            """<svg width="40" height="40">
                 <linearGradient id="g"><stop offset="0" stop-color="red"/><stop offset="1" stop-color="blue"/></linearGradient>
                 <line x1="5" y1="20" x2="35" y2="20" stroke="url(#g)" stroke-width="4"/>
               </svg>""",
        )
        val s = drawn.filterIsInstance<RecordingCanvas.Call.Stroke>().single()
        assertEquals(0.5, s.color.r, 1e-3)
        assertEquals(0.5, s.color.b, 1e-3)
        assertEquals(4.0, s.lineWidth, 1e-9)
    }

    /* ─── switch ─────────────────────────────────────────────────────────── */

    @Test
    fun a_switch_paints_only_its_first_passing_child() {
        val f = fills(
            """<svg width="10" height="10"><switch>
                 <rect width="5" height="5" fill="red" requiredExtensions="http://example.org/ext"/>
                 <rect width="5" height="5" fill="lime" systemLanguage="fr"/>
                 <rect width="5" height="5" fill="blue" systemLanguage="en-GB, de"/>
                 <rect width="5" height="5" fill="black"/>
               </switch></svg>""",
        )
        assertEquals(1, f.size, "only one child paints")
        assertEquals(1.0, f[0].color.b, 1e-9, "the first child whose conditions all pass")
    }

    @Test
    fun a_switch_falls_back_past_a_foreign_object() {
        val runs = calls(
            """<svg width="10" height="10"><switch>
                 <foreignObject width="10" height="10"><p xmlns="http://www.w3.org/1999/xhtml">html</p></foreignObject>
                 <text x="0" y="8">fallback</text>
               </switch></svg>""",
        ).filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf("fallback"), runs.map { it.text })
    }

    @Test
    fun a_switch_treats_required_features_as_passing() {
        // The shape a draw.io export uses to hide its "cannot display" warning.
        val runs = calls(
            """<svg width="10" height="10"><switch>
                 <g requiredFeatures="http://www.w3.org/TR/SVG11/feature#Extensibility"/>
                 <text x="0" y="8">Text is not SVG</text>
               </switch></svg>""",
        ).filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertTrue(runs.isEmpty(), "SVG 2 dropped requiredFeatures, so the empty group wins (got $runs)")
    }

    /* ─── clip geometry ──────────────────────────────────────────────────── */

    @Test
    fun a_clip_path_of_use_elements_clips_to_the_referenced_shape() {
        val clip = calls(
            """<svg width="100" height="100">
                 <defs><rect id="r" width="10" height="10"/></defs>
                 <clipPath id="c"><use href="#r" x="20" y="30"/></clipPath>
                 <rect width="100" height="100" fill="red" clip-path="url(#c)"/>
               </svg>""",
        ).filterIsInstance<RecordingCanvas.Call.PushClip>().single()
        assertEquals(listOf(20.0, 30.0, 30.0, 40.0), bounds(clip.path).toList())
    }

    @Test
    fun a_clip_path_of_text_clips_to_the_text() {
        val clip = calls(
            """<svg width="100" height="100"><clipPath id="c"><text x="0" y="20">Hi</text></clipPath><rect width="100" height="100" clip-path="url(#c)"/></svg>""",
        ).filterIsInstance<RecordingCanvas.Call.PushClip>().single()
        val b = bounds(clip.path)
        assertTrue(b[2] < 50.0 && b[3] < 50.0, "the clip is the text's box, not the viewport (got ${b.toList()})")
    }

    @Test
    fun a_clip_path_with_no_geometry_clips_everything() {
        val clip = calls("""<svg width="100" height="100"><clipPath id="c"/><rect width="100" height="100" clip-path="url(#c)"/></svg>""")
            .filterIsInstance<RecordingCanvas.Call.PushClip>().single()
        assertTrue(clip.path.segments.isEmpty(), "an empty clip, never an unclipped shape")
    }

    @Test
    fun an_object_bounding_box_clip_scales_to_the_element() {
        val clip = calls(
            """<svg width="200" height="200">
                 <clipPath id="c" clipPathUnits="objectBoundingBox"><rect width="0.5" height="0.5"/></clipPath>
                 <rect x="20" y="40" width="100" height="100" clip-path="url(#c)"/>
               </svg>""",
        ).filterIsInstance<RecordingCanvas.Call.PushClip>().single()
        assertEquals(listOf(20.0, 40.0, 70.0, 90.0), bounds(clip.path).toList())
    }

    @Test
    fun clip_content_inherits_from_the_clip_paths_own_ancestors() {
        // SVG 1.1, 14.3.5 (#269): 2em is 32 at the root's 16, not 120 at the group's 60.
        val clip = calls(
            """<svg width="200" height="200">
                 <defs><clipPath id="c"><rect width="2em" height="2em"/></clipPath></defs>
                 <g font-size="60" clip-path="url(#c)"><rect width="200" height="200"/></g>
               </svg>""",
        ).filterIsInstance<RecordingCanvas.Call.PushClip>().single()
        assertEquals(listOf(0.0, 0.0, 32.0, 32.0), bounds(clip.path).toList())
        val sized = calls(
            """<svg width="200" height="200" font-size="10">
                 <clipPath id="c" font-size="20"><rect width="2em" height="2em"/></clipPath>
                 <g font-size="60" clip-path="url(#c)"><rect width="200" height="200"/></g>
               </svg>""",
        ).filterIsInstance<RecordingCanvas.Call.PushClip>().single()
        assertEquals(listOf(0.0, 0.0, 40.0, 40.0), bounds(sized.path).toList())
    }

    /* ─── fixtures ───────────────────────────────────────────────────────── */

    private fun bounds(path: KitePath): DoubleArray {
        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> { xs += seg.x; ys += seg.y }
            is KitePath.Segment.LineTo -> { xs += seg.x; ys += seg.y }
            is KitePath.Segment.CurveTo -> { xs += seg.x3; ys += seg.y3 }
            is KitePath.Segment.QuadTo -> { xs += seg.x2; ys += seg.y2 }
            KitePath.Segment.Close -> {}
        }
        return doubleArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
    }


    private fun bmp2x1(): ByteArray {
        val h = ByteArray(54)
        h[0] = 'B'.code.toByte(); h[1] = 'M'.code.toByte()
        fun le32(o: Int, v: Int) { var s = 0; var i = o; while (s < 32) { h[i++] = ((v ushr s) and 0xFF).toByte(); s += 8 } }
        fun le16(o: Int, v: Int) { h[o] = (v and 0xFF).toByte(); h[o + 1] = ((v ushr 8) and 0xFF).toByte() }
        le32(2, 62); le32(10, 54); le32(14, 40); le32(18, 2); le32(22, 1)
        le16(26, 1); le16(28, 24); le32(34, 8)
        return h + byteArrayOf(0, 0, 0xFF.toByte(), 0xFF.toByte(), 0, 0, 0, 0)
    }

    private fun base64(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(alphabet[b0 ushr 2])
            sb.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            sb.append(if (i + 1 < bytes.size) alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            sb.append(if (i + 2 < bytes.size) alphabet[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }
}
