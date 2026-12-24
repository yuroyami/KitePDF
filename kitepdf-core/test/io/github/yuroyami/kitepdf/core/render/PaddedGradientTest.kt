package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Shadings in the form of the gradients that SVG and XPS have (#1373). */
class PaddedGradientTest {

    private val cover = KiteRectangle(0.0, 0.0, 100.0, 100.0)
    private val everything = KitePath.Builder().apply { rectangle(0.0, 0.0, 100.0, 100.0) }.build()

    private fun table(vararg colors: Int) = KiteFunction.Type0(
        doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0, 0.0, 1.0, 0.0, 1.0), intArrayOf(colors.size), 8,
        doubleArrayOf(0.0, (colors.size - 1).toDouble()), doubleArrayOf(0.0, 1.0, 0.0, 1.0, 0.0, 1.0),
        ByteArray(colors.size * 3) { (colors[it / 3] ushr (16 - 8 * (it % 3))).toByte() },
    )

    private val three = table(0xE01010, 0xFFE000, 0x1030D0)

    private fun axial(coords: DoubleArray, start: Boolean, end: Boolean, f: KiteFunction = three) = KiteShading.Axial(KiteColorSpace.DeviceRGB, null, null, coords, doubleArrayOf(0.0, 1.0), f, start, end)
    private fun radial(coords: DoubleArray, start: Boolean, end: Boolean, f: KiteFunction = three) = KiteShading.Radial(KiteColorSpace.DeviceRGB, null, null, coords, doubleArrayOf(0.0, 1.0), f, start, end)

    /** The colour of the stops at [t], as a reader of SVG or XPS works it out. */
    private fun GradientStops.at(t: Double): RgbColor {
        val i = offsets.indexOfFirst { it >= t }
        if (i < 0) return colors.last()
        if (i == 0) return colors.first()
        val f = (t - offsets[i - 1]) / (offsets[i] - offsets[i - 1])
        fun mix(a: Double, b: Double) = a + (b - a) * f
        return RgbColor(mix(colors[i - 1].r, colors[i].r), mix(colors[i - 1].g, colors[i].g), mix(colors[i - 1].b, colors[i].b))
    }

    /** Draws the gradient with the rules of SVG and XPS alone: its ends go on, and the region cuts it. */
    private fun drawn(g: PaddedGradient): KiteRaster {
        val canvas = KiteRasterCanvas(200, 200)
        val m = KiteMatrix.scaling(2.0, 2.0)
        val steps = IntArray(1024) { i -> g.stops.at(i / 1023.0).let { ((it.r * 255 + 0.5).toInt() shl 16) or ((it.g * 255 + 0.5).toInt() shl 8) or (it.b * 255 + 0.5).toInt() } }
        val shading = when (g) {
            is PaddedGradient.Linear -> axial(doubleArrayOf(g.x0, g.y0, g.x1, g.y1), start = true, end = true, table(*steps))
            is PaddedGradient.Radial -> radial(doubleArrayOf(g.focusX, g.focusY, 0.0, g.centerX, g.centerY, g.radius), start = true, end = true, table(*steps))
        }
        g.region?.let { canvas.pushClip(it, m, evenOdd = true) }
        canvas.fillShading(shading, m, everything)
        return canvas.toRaster()
    }

    /** The pixels next to the edge of the region: a clip is smooth there, and the end of a shading is not. */
    private fun edge(region: KitePath?): BooleanArray {
        val near = BooleanArray(200 * 200)
        if (region == null) return near
        val inside = KiteRasterCanvas(200, 200).apply { fillPath(region, KiteMatrix.scaling(2.0, 2.0), RgbColor.BLACK, evenOdd = true) }.toRaster()
        for (y in 0 until 200) for (x in 0 until 200) {
            val around = (maxOf(y - 1, 0)..minOf(y + 1, 199)).flatMap { v -> (maxOf(x - 1, 0)..minOf(x + 1, 199)).map { u -> inside[u, v] ushr 24 } }
            near[y * 200 + x] = around.min() != 255 && around.max() != 0
        }
        return near
    }

    private fun assertSame(shading: KiteShading, what: String) {
        val expected = KiteRasterCanvas(200, 200).apply { fillShading(shading, KiteMatrix.scaling(2.0, 2.0), everything) }.toRaster()
        val gradient = assertNotNull(shading.toPaddedGradient(cover), what)
        val actual = drawn(gradient)
        val edge = edge(gradient.region)
        val far = expected.pixels.indices.count { i ->
            val a = expected.pixels[i]
            val b = actual.pixels[i]
            !edge[i] && a != b && listOf(24, 16, 8, 0).any { abs((a ushr it and 255) - (b ushr it and 255)) > 4 }
        }
        assertEquals(0, far, "$what: pixels that differ away from the edge")
        assertTrue(expected.pixels.any { it != 0 }, what)
    }

    @Test
    fun an_axial_shading_draws_the_same() {
        for (start in listOf(true, false)) for (end in listOf(true, false)) {
            assertSame(axial(doubleArrayOf(20.0, 30.0, 70.0, 60.0), start, end), "axial $start $end")
            assertSame(axial(doubleArrayOf(80.0, 10.0, 80.0, 90.0), start, end), "upright $start $end")
        }
    }

    @Test
    fun a_radial_shading_draws_the_same() {
        val circles = mapOf(
            "from a point" to doubleArrayOf(50.0, 50.0, 0.0, 50.0, 50.0, 40.0),
            "from a circle" to doubleArrayOf(50.0, 50.0, 15.0, 50.0, 50.0, 40.0),
            "off the middle" to doubleArrayOf(40.0, 45.0, 6.0, 55.0, 50.0, 38.0),
            "inwards" to doubleArrayOf(55.0, 50.0, 38.0, 40.0, 45.0, 6.0),
        )
        for ((name, coords) in circles) for (start in listOf(true, false)) for (end in listOf(true, false)) assertSame(radial(coords, start, end), "$name $start $end")
    }

    @Test
    fun the_stops_are_few_where_the_colours_lie_on_lines() {
        val three = assertIs<PaddedGradient.Linear>(axial(doubleArrayOf(0.0, 0.0, 1.0, 0.0), start = true, end = true).toPaddedGradient(cover))
        assertEquals(listOf(0.0, 0.5, 1.0), three.stops.offsets.toList())
        assertNull(three.region)
        assertEquals(2, axial(doubleArrayOf(0.0, 0.0, 1.0, 0.0), start = true, end = true, table(0x808080, 0x808080)).toPaddedGradient(cover)!!.stops.colors.size)
        val bands = axial(doubleArrayOf(0.0, 0.0, 1.0, 0.0), start = true, end = true, table(*IntArray(64) { if (it % 2 == 0) 0 else 0xFFFFFF })).toPaddedGradient(cover)!!
        assertTrue(bands.stops.colors.size in 64..200, "${bands.stops.colors.size} stops")
    }

    @Test
    fun a_start_circle_moves_the_offsets() {
        val g = assertIs<PaddedGradient.Radial>(radial(doubleArrayOf(50.0, 50.0, 10.0, 50.0, 50.0, 40.0), start = true, end = true).toPaddedGradient(cover))
        assertEquals(listOf(0.0, 0.25, 0.625, 1.0), g.stops.offsets.toList())
        assertEquals(50.0 to 50.0, g.focusX to g.focusY)
        assertNull(g.region)
    }

    @Test
    fun what_has_no_such_form_is_left_to_pixels() {
        assertNull(radial(doubleArrayOf(20.0, 50.0, 5.0, 80.0, 50.0, 20.0), start = false, end = false).toPaddedGradient(cover), "a cone")
        assertNull(radial(doubleArrayOf(20.0, 50.0, 5.0, 25.0, 50.0, 5.0), start = false, end = false).toPaddedGradient(cover), "a tube")
        assertNull(axial(doubleArrayOf(20.0, 50.0, 20.0, 50.0), start = true, end = true).toPaddedGradient(cover), "no axis")
        assertNull(axial(doubleArrayOf(Double.NaN, 50.0, 20.0, 50.0), start = true, end = true).toPaddedGradient(cover), "no number")
    }
}
