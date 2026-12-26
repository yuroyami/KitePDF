package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitepdf.core.KiteWarningScope
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.toRaster
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A comic page whose picture is cut off keeps its size and shows the rows that can be read (#1452). */
class CbzDamagedPageTest {

    private val picture = Random(1452).let { random -> KiteBitmap(60, 90, IntArray(60 * 90) { random.nextInt() or (0xFF shl 24) }) }

    @Test
    fun a_cut_page_shows_its_first_rows_at_its_full_size() {
        for ((name, file) in listOf("a.png" to ImageKodec.encodePng(picture), "a.webp" to ImageKodec.encodeWebpLossless(picture))) {
            val page = CbzDocument.open(CbzFixtures.storedZip(listOf(name to file.copyOf(file.size / 2)))).pages[0]
            assertEquals(60.0 to 90.0, page.displayWidth to page.displayHeight, name)
            val warnings = ArrayList<String>()
            val drawn = KiteWarningScope.with({ warnings += it.message }, null, null) { page.toRaster(background = RgbColor.WHITE) }
            val rows = (0 until 90).takeWhile { y -> (0 until 60).all { drawn[it, y] == picture.argb[y * 60 + it] } }.size
            assertTrue(rows in 30..60, "$name: $rows rows")
            assertEquals(0xFFFFFFFF.toInt(), drawn[30, 85], "$name: the rest is the paper")
            assertTrue(warnings.any { name in it && "damaged" in it }, "$name: $warnings")
        }
    }

    @Test
    fun a_page_without_a_readable_row_is_a_gray_box() {
        val page = CbzDocument.open(CbzFixtures.storedZip(listOf("a.png" to ImageKodec.encodePng(picture).copyOf(50)))).pages[0]
        assertEquals(60.0 to 90.0, page.displayWidth to page.displayHeight)
        assertEquals(0xFFE0E0E0.toInt(), page.toRaster()[30, 45])
    }
}
