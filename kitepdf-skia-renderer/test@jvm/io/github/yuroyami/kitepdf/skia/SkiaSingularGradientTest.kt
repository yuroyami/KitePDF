package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteFunction
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A gradient whose matrix has no inverse, or none in the numbers of Skia (#1416). */
class SkiaSingularGradientTest {

    private val redToBlue = KiteFunction.Type2(doubleArrayOf(0.0, 1.0), null, doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0), 1.0)

    private fun axial(size: Double) =
        KiteShading.Axial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(0.0, 0.0, size, 0.0), doubleArrayOf(0.0, 1.0), redToBlue, extendStart = true, extendEnd = true)

    private fun radial(size: Double) =
        KiteShading.Radial(KiteColorSpace.DeviceRGB, null, null, doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, size), doubleArrayOf(0.0, 1.0), redToBlue, extendStart = true, extendEnd = true)

    private fun rect(size: Double) = KitePath.Builder().apply { rectangle(0.0, 0.0, size, size) }.build()

    /** The pixels of a white page of 20 by 20 that [paint] draws on. */
    private fun page(paint: (SkiaCanvas) -> Unit): (Int, Int) -> Int {
        val surface = Surface.makeRasterN32Premul(20, 20)
        surface.canvas.clear(-1)
        val canvas = SkiaCanvas(surface.canvas)
        canvas.beginPage(20.0, 20.0, KiteMatrix.IDENTITY)
        paint(canvas)
        canvas.endPage()
        val bitmap = Bitmap().apply { allocN32Pixels(20, 20) }
        surface.readPixels(bitmap, 0, 0)
        return { x, y -> bitmap.getColor(x, y) }
    }

    @Test
    fun a_gradient_under_a_singular_matrix_leaves_the_rest_of_the_page() {
        val matrices = listOf(
            KiteMatrix(0.0, 0.0, 0.0, 1.0, 0.0, 0.0), KiteMatrix(1.0, 0.0, 0.0, 0.0, 0.0, 0.0), KiteMatrix(0.0, 0.0, 0.0, 0.0, 5.0, 5.0),
            KiteMatrix(1.0, 1.0, 1.0, 1.0 + 1e-9, 0.0, 0.0), KiteMatrix(1.0, 0.0, 0.0, 1e-12, 0.0, 0.0), KiteMatrix(1e-7, 0.0, 0.0, 1e-7, 0.0, 0.0),
            KiteMatrix(1e-30, 0.0, 0.0, 1e-30, 0.0, 0.0), KiteMatrix(1e30, 0.0, 0.0, 1e30, 0.0, 0.0), KiteMatrix(1e-200, 0.0, 0.0, 1e-100, 0.0, 0.0),
        )
        for (m in matrices) for (shading in listOf(axial(10.0), radial(10.0))) for (clip in listOf(null, rect(10.0))) {
            val pixel = page { canvas ->
                canvas.fillShading(shading, m, clip, 1.0)
                canvas.fillPath(rect(20.0), KiteMatrix.IDENTITY, RgbColor(0.0, 1.0, 0.0), evenOdd = false)
            }
            assertEquals(0xFF00FF00.toInt(), pixel(10, 10), "$shading under $m")
        }
    }

    @Test
    fun a_gradient_in_very_small_units_still_paints() {
        // 20 pixels are 2e9 units.
        for (shading in listOf(axial(2e9), radial(2e9))) {
            val pixel = page { it.fillShading(shading, KiteMatrix.scaling(1e-8, 1e-8), rect(2e9), 1.0) }
            for (x in listOf(2, 10, 17)) {
                val blue = (x + 0.5) / 20 * 255
                val p = pixel(x, 0)
                assertTrue((p and 255) - blue in -4.0..4.0 && (p ushr 16 and 255) - (255 - blue) in -4.0..4.0, "($x, 0): ${p.toUInt().toString(16)}")
            }
        }
    }
}
