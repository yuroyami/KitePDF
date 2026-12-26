package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Points of a stroke that differ by rounding are one point, so a corner of [AwtCanvas] has no false tip. */
class AwtStrokeCornerTest {

    /** A closed corner, sharper than the miter limit, whose last point is [end]. It is one of `Tsuru_wiki-2b.svg`. */
    private fun corner(end: Double) = path {
        moveTo(16.299, 16.0781)
        lineTo(21.8368, -463.58462)
        lineTo(-80.2948, -222.8454)
        lineTo(end, 16.0781)
        close()
    }

    @Test
    fun a_closed_corner_ignores_a_rounding_error() {
        val exact = awt(corner(16.299))
        assertContentEquals(exact, awt(corner(16.299000000000202)), "the sum of the steps in the drawing")
        assertContentEquals(exact, awt(corner(16.29900001)), "a rounding error of a Float")
        assertTrue(darkest(exact, fromRow = 36) < 40, "the corner ends flat, as in Chromium, MuPDF and librsvg")
    }

    @Test
    fun both_canvases_draw_the_same_corner() {
        val raster = KiteRasterCanvas(SIDE, SIDE).apply { clear(RgbColor.WHITE); stroke(corner(16.299000000000202)) }.toRaster().pixels
        val awt = awt(corner(16.299000000000202))
        val far = awt.indices.count { abs((awt[it] and 255) - (raster[it] and 255)) > 24 }
        assertEquals(0, far, "pixels that differ by more than an edge")
    }

    @Test
    fun a_repeated_point_adds_no_corner() {
        val plain = awt(path { moveTo(8.0, 4.0); lineTo(10.0, 24.0); lineTo(12.0, 4.0) })
        assertContentEquals(plain, awt(path { moveTo(8.0, 4.0); lineTo(10.0, 24.0); lineTo(10.0, 24.0); lineTo(12.0, 4.0) }), "a line")
        assertContentEquals(
            plain, awt(path { moveTo(8.0, 4.0); lineTo(10.0, 24.0); curveTo(10.0, 24.0, 10.0, 24.0, 10.0, 24.0); lineTo(12.0, 4.0) }), "a curve",
        )
        assertContentEquals(plain, awt(path { moveTo(8.0, 4.0); lineTo(8.0, 4.0); lineTo(10.0, 24.0); lineTo(12.0, 4.0) }), "at the start")
    }

    @Test
    fun a_path_of_one_point_stays_a_dot() {
        val dot = awt(path { moveTo(16.0, 16.0); lineTo(16.0, 16.0) }, width = 8.0, cap = 1)
        assertEquals(0, dot[32 * SIDE + 32] and 255, "a round cap draws a dot")
        assertContentEquals(dot, awt(path { moveTo(16.0, 16.0); lineTo(16.0, 16.0); lineTo(16.0, 16.0) }, width = 8.0, cap = 1))
    }

    @Test
    fun a_path_without_repeats_is_not_copied() {
        val square = path { rectangle(4.0, 4.0, 10.0, 10.0) }
        assertSame(square, square.withoutRepeats(SCALE))
        // Two points that are 0.01 pixels apart are two points.
        val close = path { moveTo(0.0, 0.0); lineTo(5.0, 0.0); lineTo(5.0, 0.005); lineTo(9.0, 9.0) }
        assertSame(close, close.withoutRepeats(SCALE))
        assertEquals(3, close.withoutRepeats(KiteMatrix.scaling(0.001, 0.001)).segments.size, "one point at a small scale")
    }

    private fun path(build: KitePath.Builder.() -> Unit): KitePath = KitePath.Builder().apply(build).build()

    private fun KiteCanvas.stroke(path: KitePath, width: Double = 2.0, cap: Int = 0) =
        strokePath(path, SCALE, RgbColor(0.0, 0.0, 0.0), width, 1.0, KiteBlendMode.Normal, null, 0.0, cap, 0, 4.0)

    private fun awt(path: KitePath, width: Double = 2.0, cap: Int = 0): IntArray {
        val image = BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, SIDE, SIDE)
        AwtCanvas(g).stroke(path, width, cap)
        g.dispose()
        return image.getRGB(0, 0, SIDE, SIDE, null, 0, SIDE)
    }

    /** How dark the darkest pixel is from the row [fromRow] down, 0 to 255. */
    private fun darkest(pixels: IntArray, fromRow: Int): Int = (fromRow * SIDE until pixels.size).maxOf { 255 - (pixels[it] and 255) }

    private companion object {
        const val SIDE = 64
        val SCALE = KiteMatrix.scaling(2.0, 2.0)
    }
}
