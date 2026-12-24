package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The box that a renderer gives a transparency group (#1368). */
class LayerBoxTest {
    private fun line(vararg p: Double) = KitePath.Builder().apply {
        moveTo(p[0], p[1])
        for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
    }.build()

    private fun assertBox(l: Double, b: Double, r: Double, t: Double, actual: KiteRectangle?) {
        val near = actual != null && listOf(l - actual.left, b - actual.bottom, r - actual.right, t - actual.top).all { abs(it) < 1e-6 }
        assertTrue(near, "$actual")
    }

    @Test
    fun a_stroke_reaches_half_its_width_and_a_cap_its_corner() {
        val path = line(10.0, 20.0, 50.0, 20.0)
        assertBox(5.0, 15.0, 55.0, 25.0, path.strokedBounds(pdfStrokeStyle(10.0, lineJoin = 1)))
        assertBox(10.0, 30.0, 110.0, 50.0, path.strokedBounds(pdfStrokeStyle(10.0, lineJoin = 1), KiteMatrix.scaling(2.0, 2.0)))
        assertTrue(path.strokedBounds(pdfStrokeStyle(10.0, lineCap = 2))!!.right >= 57.0)
        // A canvas draws a thin line at least one pixel wide.
        assertBox(9.0, 19.0, 51.0, 21.0, path.strokedBounds(pdfStrokeStyle(0.0)))
        assertNull(KitePath(emptyList()).strokedBounds(pdfStrokeStyle(1.0)))
    }

    @Test
    fun a_mitre_counts_up_to_its_limit() {
        val sharp = line(0.0, 0.0, 100.0, 5.0, 0.0, 10.0)
        // The corner has a slope of 1 in 20, so its mitre is about 20 half widths long.
        assertTrue(sharp.strokedBounds(pdfStrokeStyle(4.0, miterLimit = 30.0))!!.right in 139.0..141.0)
        assertBox(-2.0, -2.0, 102.0, 12.0, sharp.strokedBounds(pdfStrokeStyle(4.0, miterLimit = 5.0)))
    }

    @Test
    fun a_layer_is_whole_pixels_of_the_page() {
        val page = KiteRectangle(10.0, 10.0, 200.0, 300.0)
        assertEquals(KiteRectangle(20.0, 30.0, 41.0, 52.0), page.layerBox(KiteRectangle(20.5, 30.0, 40.1, 51.9)))
        assertEquals(KiteRectangle(10.0, 10.0, 41.0, 300.0), page.layerBox(KiteRectangle(-5.0, -5.0, 40.1, 900.0)))
        val pixel = KiteRectangle(10.0, 10.0, 11.0, 11.0)
        assertEquals(pixel, page.layerBox(null))
        assertEquals(pixel, page.layerBox(KiteRectangle(500.0, 20.0, 600.0, 30.0)))
        val anywhere = KiteRectangle(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
        assertEquals(page, page.layerBox(anywhere))
        assertEquals(page, page.layerBox(KiteRectangle(Double.NaN, 0.0, 1.0, 1.0)))
    }
}
