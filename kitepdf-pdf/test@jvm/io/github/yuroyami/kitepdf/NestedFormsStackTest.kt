package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertNull

/** The nesting limit of the renderer against a stack of 512 KB, the one of a secondary thread on Apple platforms (#1069). */
class NestedFormsStackTest {

    @Test
    fun the_deepest_nesting_fits_a_small_stack() {
        drawOnSmallStack(deeplyNestedPage(40))
    }

    /** The look for blend modes follows every form, past those that draw (#1079). */
    @Test
    fun the_look_for_blend_modes_fits_a_small_stack() {
        val group = "/Group << /S /Transparency /I true >>"
        val chain = List(4000) { form("/Y Do", "$group /Resources << /XObject << /Y ${6 + it} 0 R >> >>") }
        drawOnSmallStack(smallPage("/X Do", "/XObject << /X 5 0 R >>", chain + form("0 0 100 100 re f")))
    }

    private fun drawOnSmallStack(pdf: ByteArray) {
        var failure: Throwable? = null
        val worker = Thread(null, { failure = runCatching { RasterPage(pdf, scale = 1) }.exceptionOrNull() }, "small stack", 512L * 1024)
        worker.start()
        worker.join()
        assertNull(failure, "$failure")
    }
}
