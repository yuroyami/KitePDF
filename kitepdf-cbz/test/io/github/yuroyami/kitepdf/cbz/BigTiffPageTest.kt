package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.toRaster
import kotlin.test.Test
import kotlin.test.assertEquals

/** A BigTIFF is a page of a comic, with the size and the pixels that libtiff reads (#1457). */
class BigTiffPageTest {

    @Test
    fun a_big_tiff_is_a_page_of_its_size() {
        val f = BigTiffFixture
        val page = CbzDocument.open(CbzFixtures.storedZip(listOf("p1.tif" to f.file))).pages.single()
        assertEquals(f.WIDTH.toDouble() to f.HEIGHT.toDouble(), page.displayWidth to page.displayHeight)
        val drawn = page.toRaster()
        assertEquals(f.WIDTH to f.HEIGHT, drawn.width to drawn.height)
        val rgb = f.rgb
        for (y in 0 until f.HEIGHT) for (x in 0 until f.WIDTH) {
            val at = (y * f.WIDTH + x) * 3
            val expected = (0xFF shl 24) or ((rgb[at].toInt() and 0xFF) shl 16) or ((rgb[at + 1].toInt() and 0xFF) shl 8) or (rgb[at + 2].toInt() and 0xFF)
            assertEquals(expected, drawn[x, y], "pixel $x, $y")
        }
    }
}
