package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals

/** Printing takes an annotation filter and a cancellation, as the screen does (#1082). */
class PrintOptionsTest {

    /** A page that fills a square, with a highlight and a widget that print and a note that does not. */
    private val page = PdfDocument.open(
        TestPdf.onePage(
            "0 0 50 50 re f",
            pageEntries = "/Annots [5 0 R 6 0 R 7 0 R]",
            extra = listOf(
                "<< /Type /Annot /Subtype /Highlight /Rect [10 100 60 120] /F 4 /AP << /N 8 0 R >> >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (a) /Rect [100 100 160 120] /F 4 /AP << /N 9 0 R >> >>",
                "<< /Type /Annot /Subtype /Square /Rect [10 150 60 170] /F 0 /AP << /N 8 0 R >> >>",
                TestPdf.stream("1 0 0 rg 0 0 50 20 re f", "/Type /XObject /Subtype /Form /BBox [0 0 50 20]"),
                TestPdf.stream("0 0 1 rg 0 0 60 20 re f", "/Type /XObject /Subtype /Form /BBox [0 0 60 20]"),
            ),
        ),
    ).pages[0]

    private fun fills(draw: (RecordingCanvas) -> Unit): Int = RecordingCanvas().also(draw).calls.count { it is RecordingCanvas.Call.Fill }

    @Test
    fun a_filter_chooses_among_the_annotations_that_print() {
        val go = KiteCancellation { false }
        assertEquals(3, fills { page.renderForPrint(it, KiteMatrix.IDENTITY) })
        assertEquals(3, fills { page.renderForPrint(it, KiteMatrix.IDENTITY, null, go) })
        assertEquals(2, fills { c -> page.renderForPrint(c, KiteMatrix.IDENTITY, null, go) { it.subtype == PdfAnnotation.Subtype.Widget } })
        assertEquals(1, fills { page.renderForPrint(it, KiteMatrix.IDENTITY, null, go) { false } })
    }

    @Test
    fun a_cancelled_print_draws_nothing() {
        assertEquals(0, fills { page.renderForPrint(it, KiteMatrix.IDENTITY, null, KiteCancellation { true }) })
    }

    @Test
    fun the_annotations_alone_draw_as_they_print() {
        assertEquals(2, fills { page.renderAnnotationsForPrint(it, KiteMatrix.IDENTITY) })
        assertEquals(3, fills { page.renderAnnotationsTo(it, KiteMatrix.IDENTITY) })
        assertEquals(1, fills { c -> page.renderAnnotationsForPrint(c, KiteMatrix.IDENTITY) { it.subtype == PdfAnnotation.Subtype.Highlight } })
    }
}
