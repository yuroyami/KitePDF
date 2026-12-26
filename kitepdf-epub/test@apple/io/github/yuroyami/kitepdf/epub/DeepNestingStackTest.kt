package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The depth limit of [HtmlParser] against the stack that it protects. A secondary thread of an
 * Apple platform has a stack of 512 KB, and a [Worker] is such a thread. Kotlin/Native cannot
 * catch a stack overflow, so a limit that is too high ends this test run with a signal (#450).
 */
class DeepNestingStackTest {

    @Test
    fun the_heaviest_layout_at_the_depth_limit_fits_the_stack_of_a_secondary_thread() {
        // Flex and grid containers take the most stack for each level of all the layouts.
        val open = """<div style="display:flex"><div style="display:grid">"""
        val text = readOnSmallStack(open.repeat(500) + "deep words" + "</div></div>".repeat(500))
        assertTrue("deep words" in text && "After." in text, "the chapter lays out on the small stack: $text")
    }

    @Test
    fun every_nested_layout_fits_the_stack_of_a_secondary_thread() {
        for ((name, body) in nestedLayouts) assertTrue("After." in readOnSmallStack(body), name)
    }

    @Test
    fun a_deeply_nested_fb2_book_opens_on_the_stack_of_a_secondary_thread() {
        for ((name, book) in nestedFb2()) assertTrue("deep words" in onSmallStack(book) { bytes, settings -> EpubDocument.openFb2(bytes, settings) }, name)
    }

    /** Lays out, draws and reads [body] and a last paragraph on a thread with a small stack. */
    private fun readOnSmallStack(body: String): String =
        onSmallStack(EpubFixtures.epub("$body<p>After.</p>")) { bytes, settings -> EpubDocument.open(bytes, settings) }

    @OptIn(ObsoleteWorkersApi::class)
    private fun onSmallStack(book: ByteArray, open: (ByteArray, EpubSettings) -> EpubDocument): String {
        val worker = Worker.start()
        try {
            return worker.execute(TransferMode.SAFE, { book to open }) { (bytes, open) ->
                val doc = open(bytes, EpubSettings(pageWidth = 400.0, pageHeight = 600.0, margin = 36.0))
                (0 until doc.pageCountIn(0)).joinToString("\n") {
                    val page = doc.page(KiteLocation(0, it))
                    page.renderTo(RecordingCanvas(), KiteMatrix.IDENTITY)
                    page.textContent().plainText
                }
            }.result
        } finally {
            worker.requestTermination().result
        }
    }
}
