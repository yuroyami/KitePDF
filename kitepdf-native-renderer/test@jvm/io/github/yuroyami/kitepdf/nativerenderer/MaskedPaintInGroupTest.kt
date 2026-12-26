package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.KiteRasterStep
import io.github.yuroyami.kitepdf.difftest.GroupFixtures
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A paint under a soft mask in a group blends with the pixels under it (ISO 32000-1, 11.3.5,
 * 11.4.5 and 11.6.4.3, #1340), on AWT and in plain Kotlin. The Skia and Compose canvases test the
 * same pages in their own modules.
 */
class MaskedPaintInGroupTest {

    @Test
    fun a_masked_paint_in_a_group_keeps_its_blend_mode() {
        for ((isolated, expected) in listOf(false to 0x6E8499, true to 0x7285A6)) {
            val page = KitePDF.open(GroupFixtures.maskedMultiply(isolated).bytes).pages[0]
            val raster = KiteRasterCanvas(200, 200)
            page.renderTo(raster, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 200.0))
            val pixels = mapOf(
                "AWT" to AwtPdfRasterizer.renderToImage(page, 1.0).getRGB(150, 125),
                "KiteRasterCanvas" to raster.toRaster().pixels[125 * 200 + 150],
            )
            for ((canvas, pixel) in pixels) {
                val near = listOf(16, 8, 0).all { abs(((pixel shr it) and 0xFF) - ((expected shr it) and 0xFF)) <= 3 }
                assertTrue(near, "$canvas, isolated=$isolated gives ${(pixel and 0xFFFFFF).toString(16)}, not ${expected.toString(16)}")
            }
        }
    }

    /** A canvas that would work below its full resolution paints the group as a layer, which stays sharp. */
    @Test
    fun a_group_past_the_pixel_budget_is_not_blurred() {
        class Budgeted(val base: KiteRasterCanvas, val scale: Double) : KiteCanvas by base {
            var steps = 0
            var layers = 0
            override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
                layers++
                base.beginTransparencyGroup(bbox, ctm, isolated, knockout, alpha, blendMode)
            }
            override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean = base.rasterStep(region, ctm) { scope ->
                step.run(object : KiteRasterScope by scope {
                    override val toPixels: KiteMatrix = KiteMatrix.scaling(scale, scale).concat(scope.toPixels)
                    override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
                        steps++
                        scope.draw(raster, alpha, blendMode)
                    }
                })
            }
        }
        val page = KitePDF.open(GroupFixtures.maskedMultiply(isolated = true).bytes).pages[0]
        fun paint(scale: Double) = Budgeted(KiteRasterCanvas(200, 200), scale).also { page.renderTo(it, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 200.0)) }
        val full = paint(1.0)
        val half = paint(0.5)
        assertTrue(full.steps > 0, "the group took no raster step, so this test shows nothing")
        assertTrue(half.steps == 0 && half.layers > full.layers, "at half the resolution the group took ${half.steps} steps and ${half.layers} layers")
    }
}
