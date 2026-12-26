package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The size of an AVIF or a JPEG XL page allocates under 1 MiB, so it decodes no picture (#1287). */
class CbzSizeAllocationTest {

    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun allocated(block: () -> Unit): Long {
        val before = threads.getThreadAllocatedBytes(Thread.currentThread().id)
        block()
        return threads.getThreadAllocatedBytes(Thread.currentThread().id) - before
    }

    @Test
    fun a_size_decodes_no_picture() {
        val picture = KiteBitmap(800, 600, IntArray(800 * 600) { if (it % 800 < 400) 0xFFC02020.toInt() else 0xFF2020C0.toInt() })
        val comic = CbzFixtures.comic("1.avif" to ImageKodec.encodeAvif(picture), "2.jxl" to ImageKodec.encodeJxl(picture))
        // The first document loads the classes; the second is measured.
        CbzDocument.open(comic).pages.forEach { it.displayWidth }
        for (page in CbzDocument.open(comic).pages) {
            val bytes = allocated { assertEquals(800.0 to 600.0, page.displayWidth to page.displayHeight) }
            assertTrue(bytes < 1024 * 1024, "allocated $bytes bytes for a size")
        }
    }
}
