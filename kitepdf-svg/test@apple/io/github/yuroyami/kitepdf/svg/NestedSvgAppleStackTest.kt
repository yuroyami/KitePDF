package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The nesting limit of an SVG against the stack that it protects. A secondary thread of an Apple
 * platform has a stack of 512 KB, and a [Worker] is such a thread. Kotlin/Native cannot catch a
 * stack overflow, so a limit that is too high ends this test run with a signal (#1412).
 */
class NestedSvgAppleStackTest {

    @OptIn(ObsoleteWorkersApi::class)
    @Test
    fun the_deepest_images_in_images_fit_the_stack_of_a_secondary_thread() {
        val worker = Worker.start()
        try {
            for (images in listOf(0, 1, 2, 6)) for (kind in NestedSvg.KINDS) {
                val saved = worker.execute(TransferMode.SAFE, { NestedSvg.source(images, kind) }) { bytes ->
                    val page = SvgDocument.open(bytes).pages.single()
                    page.renderTo(KiteRasterCanvas(20, 20), KiteMatrix.IDENTITY)
                    page.toSvg().size
                }.result
                assertTrue(saved > 0, "$images images of $kind")
            }
        } finally {
            worker.requestTermination().result
        }
    }
}
