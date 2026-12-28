package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.writer.PdfEditor
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A redaction of a sheet of large drawings holds nothing of them once it is done. */
class RedactionHeapTest {

    private fun usedHeap(): Long {
        val runtime = Runtime.getRuntime()
        var used = Long.MAX_VALUE
        repeat(4) {
            System.gc()
            Thread.sleep(50)
            used = minOf(used, runtime.totalMemory() - runtime.freeMemory())
        }
        return used
    }

    @Test
    fun the_operators_of_the_drawings_around_a_hit_go() {
        val font = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"
        val lines = buildString { for (i in 0 until 60_000) append(i % 90).append(" 1 m ").append(i % 70).append(" 90 l S ") }
        val drawings = (0 until 4).map { TestPdf.stream("$lines BT /F1 9 Tf 5 5 Td (label $it) Tj ET", "/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Resources << $font >>") }
        val file = TestPdf.onePage(
            "BT /F1 12 Tf 20 700 Td (SECRET) Tj ET " + (0 until 4).joinToString(" ") { "q 1 0 0 1 ${it * 120} 100 cm /D$it Do Q" },
            resources = "$font /XObject << ${(0 until 4).joinToString(" ") { "/D$it ${it + 5} 0 R" }} >>", mediaBox = "0 0 612 792", extra = drawings,
        )
        val doc = PdfDocument.open(file)
        val editor: PdfEditor = doc.edit()
        val before = usedHeap()
        editor.redactRegions(doc.pages[0], listOf(KiteRectangle(10.0, 690.0, 100.0, 720.0)))
        val held = usedHeap() - before
        assertTrue(held < 8L * 1024 * 1024, "holds ${held / 1024} KiB")
        val left = PdfDocument.open(editor.saveRewritten()).pages[0].extractText()
        assertFalse("SECRET" in left)
        assertTrue("label 3" in left, left)
    }
}
