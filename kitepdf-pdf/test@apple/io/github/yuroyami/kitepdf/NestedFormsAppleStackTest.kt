package io.github.yuroyami.kitepdf

import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The nesting limit of the renderer against the stack that it protects. A secondary thread of an
 * Apple platform has a stack of 512 KB, and a [Worker] is such a thread. Kotlin/Native cannot
 * catch a stack overflow, so a limit that is too high ends this test run with a signal (#1069).
 */
class NestedFormsAppleStackTest {

    @OptIn(ObsoleteWorkersApi::class)
    @Test
    fun the_deepest_nesting_fits_the_stack_of_a_secondary_thread() {
        val pdf = deeplyNestedPage(40)
        val worker = Worker.start()
        try {
            val pixels = worker.execute(TransferMode.SAFE, { pdf }) { bytes -> RasterPage(bytes, scale = 1).raster.pixels.size }.result
            assertTrue(pixels == 100 * 100, "the page draws on the small stack")
        } finally {
            worker.requestTermination().result
        }
    }
}
