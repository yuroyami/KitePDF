package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.rectangleBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The layer of a block with opacity is as large as what the block paints (#1368). */
class EpubGroupBoxTest {
    /** Draws [content] with the boxes that the renderer gives its groups, and again with the box of the whole canvas. */
    private fun assertSamePixels(what: String, content: (KiteCanvas) -> Unit): List<KiteRectangle> {
        val boxes = ArrayList<KiteRectangle>()
        fun drawn(whole: Boolean): KiteRaster {
            val raster = KiteRasterCanvas(WIDTH, HEIGHT)
            raster.clear(RgbColor.WHITE)
            content(object : KiteCanvas by raster {
                override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
                    val box = KitePath.Builder().apply { rectangle(bbox.left, bbox.bottom, bbox.width, bbox.height) }.build().rectangleBounds(ctm)!!
                    if (!whole) boxes += box
                    raster.beginTransparencyGroup(if (whole) KiteRectangle(0.0, 0.0, WIDTH.toDouble(), HEIGHT.toDouble()) else box, KiteMatrix.IDENTITY, isolated, knockout, alpha, blendMode)
                }
            })
            return raster.toRaster()
        }
        val tight = drawn(false)
        val large = drawn(true)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) assertEquals(large[x, y], tight[x, y], "$what at ($x, $y)")
        return boxes
    }

    private fun assertBox(l: Double, b: Double, r: Double, t: Double, actual: KiteRectangle, what: String) = assertTrue(
        listOf(l - actual.left, b - actual.bottom, actual.right - r, actual.top - t).all { it in -1e-6..1.0 }, "$what: $actual",
    )

    private fun boxes(body: String): List<KiteRectangle> {
        val settings = EpubSettings(pageWidth = WIDTH.toDouble(), pageHeight = HEIGHT.toDouble())
        val page = EpubDocument.open(EpubFixtures.epub(body), settings).pages.first()
        return assertSamePixels(body) { page.renderTo(it, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, HEIGHT.toDouble())) }
    }

    private val block = "background:#f00;width:40pt;height:20pt"

    @Test
    fun a_block_without_text_has_the_box_of_its_paint() {
        val plain = boxes("<div style='opacity:.5;$block'></div>").single()
        assertTrue(plain.width in 40.0..41.0 && plain.height in 20.0..21.0, "$plain")
        val shadow = boxes("<div style='opacity:.5;$block;box-shadow:10pt 5pt 4pt 2pt #000'></div>").single()
        assertBox(plain.left, plain.bottom, plain.right + 14.0, plain.top + 9.0, shadow, "a shadow")
        val nested = boxes("<div style='opacity:.5'><div style='$block'></div><div style='opacity:.5;$block'></div></div>")
        assertTrue(nested[0].height in 40.0..42.0, "the outer group: $nested")
        assertTrue(nested[1].height in 20.0..21.0, "the inner group: $nested")
    }

    @Test
    fun a_block_of_a_vertical_page_has_the_box_of_its_paint() {
        for (mode in listOf("vertical-rl", "vertical-lr")) {
            val block = "<div style='opacity:.5;background:#f00;width:20pt;height:40pt;box-shadow:10pt 5pt 4pt 2pt #000'></div>"
            val box = boxes("<body style='writing-mode:$mode'>$block</body>").single()
            assertTrue(box.width < WIDTH && box.height < HEIGHT, "$mode: $box")
        }
    }

    @Test
    fun a_block_with_text_or_a_transform_keeps_the_page() {
        for (inner in listOf("<p>text</p>", "<div style='$block;transform:rotate(20deg)'></div>")) {
            val box = boxes("<div style='opacity:.5'>$inner</div>").single()
            assertEquals(KiteRectangle(0.0, 0.0, WIDTH.toDouble(), HEIGHT.toDouble()), box, inner)
        }
        boxes("<div style='opacity:.5;$block;transform:rotate(20deg)'></div>")
    }

    private companion object {
        const val WIDTH = 200
        const val HEIGHT = 200
    }
}
