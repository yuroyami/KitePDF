package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.toRaster
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** A `clip-path` that is a basic shape (CSS Masking 1, 5.1; #1464). The boxes and the counts of pixels are Chromium's. */
class SvgClipShapeTest {
    private fun assertInk(what: String, box: List<Int>, ink: Int, content: String, viewBox: String = "") {
        val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='120' height='120' $viewBox>$content</svg>"
        val raster = SvgDocument.open(svg.encodeToByteArray()).pages.single().toRaster(scale = 96.0 / 72.0)
        val inked = (0 until raster.height).flatMap { y -> (0 until raster.width).map { it to y } }.filter { (x, y) ->
            val p = raster[x, y]
            (p shr 16 and 0xff) * 0.299 + (p shr 8 and 0xff) * 0.587 + (p and 0xff) * 0.114 < 200
        }
        val found = listOf(inked.minOf { it.first }, inked.minOf { it.second }, inked.maxOf { it.first } + 1, inked.maxOf { it.second } + 1)
        assertTrue(found.zip(box).all { (a, b) -> abs(a - b) <= 1 }, "$what: $found, not $box")
        assertTrue(abs(inked.size - ink) <= ink / 50, "$what: ${inked.size} pixels, not $ink")
    }

    @Test
    fun a_basic_shape_clips_an_element() {
        assertInk("a circle", listOf(30, 30, 70, 70), 1280, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:circle(20px at 30px 30px)'/>")
        assertInk("percentages", listOf(24, 20, 96, 80), 3661, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:circle(50% at 50% 50%)'/>")
        assertInk("a circle of no size", listOf(30, 20, 90, 80), 2847, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:circle()'/>")
        assertInk("an inset of the stroke box", listOf(10, 10, 110, 90), 8000, "<rect x='20' y='20' width='80' height='60' fill='red' stroke='blue' stroke-width='20' style='clip-path:inset(0)'/>")
        assertInk("the view box", listOf(20, 20, 50, 50), 806, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:circle(20px at 30px 30px) view-box'/>")
        assertInk("the fill box", listOf(30, 30, 90, 70), 2400, "<rect x='10' y='10' width='40' height='30' fill='red' style='clip-path:inset(5px) fill-box'/>", viewBox = "viewBox='0 0 60 60'")
        assertInk("an ellipse to its sides", listOf(20, 20, 100, 68), 3257, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:ellipse(farthest-side closest-side at 30% 40%)'/>")
        assertInk("an ellipse from an edge", listOf(40, 30, 100, 50), 956, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:ellipse(30px 10px at right 30px top 20px)'/>")
        assertInk("four insets", listOf(40, 25, 90, 65), 2000, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:inset(5px 10px 15px 20px)'/>")
        assertInk("round corners", listOf(28, 26, 92, 74), 2871, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:inset(10% round 10px 20px)'/>")
        assertInk("corners that meet", listOf(20, 20, 100, 80), 4162, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:inset(0 round 30px / 10px 60px)'/>")
        assertInk("a polygon", listOf(20, 20, 100, 80), 2440, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:polygon(0 0, 100% 0, 50% 100%)'/>")
        assertInk("a polygon with a hole", listOf(20, 20, 100, 80), 4000, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:polygon(evenodd, 0 0, 80px 0, 80px 60px, 0 60px, 0 0, 20px 20px, 60px 20px, 60px 40px, 20px 40px, 20px 20px)'/>")
        assertInk("a path", listOf(20, 20, 60, 50), 610, """<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:path("M0 0H40V30Z")'/>""")
        assertInk("a value that does not read", listOf(20, 20, 100, 80), 4800, "<rect x='20' y='20' width='80' height='60' fill='red' style='clip-path:circle(nonsense)'/>")
        assertInk("a box alone", listOf(20, 20, 100, 80), 4800, "<rect x='20' y='20' width='80' height='60' fill='red' stroke='blue' stroke-width='20' style='clip-path:fill-box'/>")
        assertInk("a group", listOf(45, 21, 85, 59), 880, "<g style='clip-path:circle(20px)'><rect x='20' y='20' width='40' height='40' fill='red'/><rect x='70' y='20' width='40' height='40' fill='red'/></g>")
        assertInk("a transform", listOf(50, 50, 90, 90), 1280, "<rect x='0' y='0' width='40' height='40' fill='red' transform='translate(30 30) scale(2)' style='clip-path:circle(10px at 20px 20px)'/>")
        assertInk("the attribute", listOf(30, 30, 70, 70), 1280, "<rect x='20' y='20' width='80' height='60' fill='red' clip-path='circle(20px at 30px 30px)'/>")
    }

    /** What clips the outermost svg counts in its own pixels, outside its viewBox, whatever it draws. */
    @Test
    fun a_shape_of_the_outermost_svg_counts_from_its_box() {
        fun assertRoot(box: List<Int>, ink: Int, clip: String, defs: String = "") {
            for (view in listOf("", "viewBox='0 0 60 60'", "viewBox='0 0 120 120'")) {
                assertInk("$clip $view", box, ink, "$defs<rect width='120' height='120' fill='red'/>", "$view style='clip-path:$clip'")
            }
        }
        assertRoot(listOf(30, 30, 90, 90), 3600, "inset(25%)")
        assertRoot(listOf(40, 40, 80, 80), 1257, "circle(20px)")
        assertRoot(listOf(10, 10, 40, 30), 600, "url(#c)", "<clipPath id='c'><rect x='10' y='10' width='30' height='20'/></clipPath>")
        assertRoot(listOf(30, 30, 90, 90), 3600, "url(#c)", "<clipPath id='c' clipPathUnits='objectBoundingBox'><rect x='.25' y='.25' width='.5' height='.5'/></clipPath>")
    }

    @Test
    fun a_shape_on_a_clip_path_cuts_it() {
        val clip = "<clipPath id='c' style='clip-path:inset(10px)'><rect x='20' y='20' width='40' height='90'/></clipPath>"
        assertInk("a shape on a clip path", listOf(30, 30, 60, 70), 1200, "$clip<rect x='20' y='20' width='80' height='60' fill='red' clip-path='url(#c)'/>")
    }

    /** Each of the elements has a box of its own, so none of them can use the outline of another. */
    @Test
    fun a_long_shape_on_many_elements_ends() {
        // Its corners lie in one pixel, so that the time is that of the reading and not of the drawing.
        val shape = "polygon(${(0 until 20_000).joinToString { "0.${it % 7}px 0.${it % 11}px" }})"
        val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='40' height='40'><style>rect{clip-path:$shape}</style>" +
            (0 until 3_000).joinToString("") { "<rect x='${it / 100.0}' width='9' height='9'/>" } + "</svg>"
        val started = TimeSource.Monotonic.markNow()
        SvgDocument.open(svg.encodeToByteArray()).pages.single().toRaster()
        assertTrue(started.elapsedNow() < 40.seconds, "${started.elapsedNow()}")
    }

    @Test
    fun a_shape_that_leaves_nothing_shows_nothing() {
        for (shape in listOf("circle(0)", "inset(50%)", "inset(80px 0)", "polygon(0 0)")) {
            val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><rect width="40" height="40" style="clip-path:$shape"/></svg>"""
            val raster = SvgDocument.open(svg.encodeToByteArray()).pages.single().toRaster(scale = 96.0 / 72.0)
            assertEquals(0, (0 until 1600).count { raster[it % 40, it / 40] and 0xffffff != 0xffffff }, shape)
        }
    }

    @Test
    fun a_value_that_does_not_read_clips_nothing() {
        for (shape in listOf("circle(-1px)", "circle(1px 2px)", "ellipse(1px)", "inset()", "inset(1px round)", "polygon(1px)", "polygon()", "path(M0 0)", "path('')", "circle(1px at top 10px)", "circle(1px) url(#a)", "blob(1px)", "circle(1px at top top)")) {
            val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><rect width="40" height="40" style="clip-path:$shape"/></svg>"""
            val raster = SvgDocument.open(svg.encodeToByteArray()).pages.single().toRaster(scale = 96.0 / 72.0)
            assertEquals(1600, (0 until 1600).count { raster[it % 40, it / 40] and 0xffffff == 0 }, shape)
        }
    }
}
