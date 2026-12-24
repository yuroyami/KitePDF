package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertNull

/** The nesting limit of the renderer against a stack of 512 KB, the one of a secondary thread on Apple platforms (#1069). */
class NestedFormsStackTest {

    @Test
    fun the_deepest_nesting_fits_a_small_stack() {
        val pdf = deeplyNestedPage(40)
        var failure: Throwable? = null
        val worker = Thread(null, { failure = runCatching { RasterPage(pdf, scale = 1) }.exceptionOrNull() }, "small stack", 512L * 1024)
        worker.start()
        worker.join()
        assertNull(failure, "$failure")
    }
}
