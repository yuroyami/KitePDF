package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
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
}
