package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A chapter of many large pictures holds their files, and the samples of the ones drawn last. */
class PictureMemoryTest {

    private fun used(): Long {
        repeat(3) { System.gc(); Thread.sleep(50) }
        return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    }

    @Test
    fun a_chapter_of_large_png_files_holds_no_samples_that_no_page_draws() {
        val figures = List(30) { n ->
            "OEBPS/f$n.png" to ImageKodec.encodePng(KiteBitmap(1600, 1200, IntArray(1600 * 1200) { (0xFF shl 24) or ((it % 1600 / 100 + n) * 0x010305) }))
        }
        val body = figures.indices.joinToString("") { "<p><img src='f$it.png' alt='Figure $it'/></p>" }
        val file = EpubFixtures.epub(body, extraEntries = figures)
        val before = used()
        val book = EpubDocument.open(file)
        val pages = book.pages.size
        val laid = used() - before
        assertTrue(laid < 10L * 1024 * 1024, "$pages pages hold $laid bytes")
        var drawn = 0
        for (page in book.pages) {
            val images = RecordingCanvas().also { page.renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Image>()
            for (image in images) assertEquals(1600 * 1200 * 4, assertNotNull(image.image.toRgbaBytes()).size)
            drawn += images.size
        }
        assertEquals(30, drawn)
        val after = used() - before
        assertTrue(after < 45L * 1024 * 1024, "after every page was drawn: $after bytes")
        assertEquals(pages, book.pages.size)
    }
}
