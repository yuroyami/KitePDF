package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A shading of type 1 paints its domain once, with no seam in it and nothing past its edges
 * (ISO 32000-1, 8.7.4.5.2, #126, #1331).
 */
class FunctionShadingSeamTest {

    /** The domain under [ctm] is a sheared box: (0, 0), (128, 32), (152, 128) and (24, 96). */
    private val ctm = KiteMatrix(128.0, 32.0, 24.0, 96.0, 0.0, 0.0)

    @Test
    fun an_opaque_paint_covers_the_domain_and_nothing_else() {
        covers(paint(ramp, doubleArrayOf(0.0, 1.0, 0.0, 1.0)), alpha = 255)
    }

    @Test
    fun a_descending_domain_covers_the_same_box() {
        covers(paint(ramp, doubleArrayOf(1.0, 0.0, 1.0, 0.0)), alpha = 255)
    }

    @Test
    fun a_translucent_paint_paints_each_pixel_once() {
        covers(paint(ramp, doubleArrayOf(0.0, 1.0, 0.0, 1.0), alpha = 0.5), alpha = 128)
    }

    @Test
    fun a_flat_function_is_one_colour_under_a_blend_mode() {
        // Cyan times yellow is green.
        for ((alpha, expected) in listOf(1.0 to 0x00FF00, 0.5 to 0x80FF00)) {
            val r = paint(flat, doubleArrayOf(0.0, 1.0, 0.0, 1.0), alpha, KiteBlendMode.Multiply, RgbColor(1.0, 1.0, 0.0))
            inside { x, y ->
                val got = r[x, y] and 0xFFFFFF
                assertTrue(listOf(16, 8, 0).all { abs((got shr it and 255) - (expected shr it and 255)) <= 1 }, "alpha $alpha, ($x, $y): ${got.toString(16)}")
            }
        }
    }

    /** ISO 32000-1, 11.4.6: the shading replaces the earlier paint of the group evenly (#1403). */
    @Test
    fun a_translucent_shading_replaces_the_paints_of_a_knockout_group_evenly() {
        val canvas = KiteRasterCanvas(160, 136)
        canvas.clear(RgbColor.WHITE)
        val all = KiteRectangle(0.0, 0.0, 160.0, 136.0)
        canvas.beginTransparencyGroup(all, KiteMatrix.IDENTITY, isolated = true, knockout = true, alpha = 1.0, blendMode = KiteBlendMode.Normal)
        val page = KitePath.Builder().apply { rectangle(0.0, 0.0, 160.0, 136.0) }.build()
        canvas.fillPath(page, KiteMatrix.IDENTITY, RgbColor(1.0, 0.0, 0.0), evenOdd = false)
        val shading = KiteShading.FunctionBased(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(0.0, 1.0, 0.0, 1.0), KiteMatrix.IDENTITY, flat)
        canvas.fillShading(shading, ctm, clipPath = null, alpha = 0.5, blendMode = KiteBlendMode.Normal)
        canvas.endTransparencyGroup()
        val r = canvas.toRaster()
        // Half cyan over the white page, with no red of the earlier paint in it.
        inside { x, y ->
            val got = r[x, y] and 0xFFFFFF
            assertTrue(listOf(16, 8, 0).all { abs((got shr it and 255) - (0x80FFFF shr it and 255)) <= 2 }, "($x, $y): ${got.toString(16)}")
        }
        outside { x, y -> assertEquals(0xFF0000, r[x, y] and 0xFFFFFF, "outside, ($x, $y)") }
    }

    private val ramp = function(doubleArrayOf(0.0, 0.0, 0.5), doubleArrayOf(1.0, 1.0, 0.5))
    private val flat = function(doubleArrayOf(0.0, 1.0, 1.0), doubleArrayOf(0.0, 1.0, 1.0))

    private fun function(c0: DoubleArray, c1: DoubleArray) = KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, c0, c1, 1.0)

    private fun paint(
        function: KiteFunction, domain: DoubleArray, alpha: Double = 1.0,
        blendMode: KiteBlendMode = KiteBlendMode.Normal, backdrop: RgbColor? = null,
    ): KiteRaster {
        val shading = KiteShading.FunctionBased(KiteColorSpace.DeviceRGB, null, null, domain, KiteMatrix.IDENTITY, function)
        val canvas = KiteRasterCanvas(160, 136)
        if (backdrop != null) canvas.clear(backdrop)
        assertTrue(canvas.paintComplexShading(shading, ctm, clipPath = null, alpha = alpha, blendMode = blendMode))
        return canvas.toRaster()
    }

    /** Fails unless [r] has [alpha] in the box and none outside it, a pixel of slack at the edge. */
    private fun covers(r: KiteRaster, alpha: Int) {
        inside { x, y -> assertEquals(alpha.toDouble(), (r[x, y] ushr 24).toDouble(), 1.0, "inside, ($x, $y)") }
        outside { x, y -> assertEquals(0, r[x, y] ushr 24, "outside, ($x, $y)") }
        // The first parameter is the red channel, and it grows along the box, whatever its order in the domain.
        val (left, right) = (r[20, 30] shr 16 and 255) to (r[125, 60] shr 16 and 255)
        assertTrue(abs(left - right) > 150, "the ramp runs from $left to $right")
    }

    /** Runs [check] for each pixel that lies in the box by more than a pixel. */
    private fun inside(check: (Int, Int) -> Unit) = pixels { x, y, depth -> if (depth > 1.0) check(x, y) }

    private fun outside(check: (Int, Int) -> Unit) = pixels { x, y, depth -> if (depth < -1.0) check(x, y) }

    /** Calls [visit] with how deep the centre of each pixel lies in the box, in pixels, negative outside it. */
    private fun pixels(visit: (Int, Int, Double) -> Unit) {
        val back = ctm.invert()!!
        val det = ctm.a * ctm.d - ctm.b * ctm.c
        for (y in 0 until 136) for (x in 0 until 160) {
            val u = back.transformX(x + 0.5, y + 0.5)
            val v = back.transformY(x + 0.5, y + 0.5)
            // One unit of u is det / |column v| pixels across the edges it crosses, and the same for v.
            visit(x, y, minOf(minOf(u, 1 - u) * det / ctm.scaleY(), minOf(v, 1 - v) * det / ctm.scaleX()))
        }
    }
}
