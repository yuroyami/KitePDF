package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WriterGraphicsStateTest {
    private fun calls(bytes: ByteArray): List<RecordingCanvas.Call> {
        val canvas = RecordingCanvas()
        PdfDocument.open(bytes).pages[0].renderTo(canvas, KiteMatrix.IDENTITY)
        return canvas.calls
    }

    @Test
    fun alphaCapsJoinsAndDashesReachTheReader() {
        val bytes = PdfBuilder().page(100.0, 100.0) {
            save()
            setAlpha(fill = 0.25, stroke = 0.5)
            setFillRgb(1.0, 0.0, 0.0).rectangle(10.0, 10.0, 50.0, 50.0).fill()
            setLineCap(1).setLineJoin(2).setDash(doubleArrayOf(3.0, 2.0), 1.0).setLineWidth(2.0)
            moveTo(0.0, 0.0).curveTo(10.0, 40.0, 60.0, 40.0, 90.0, 0.0).stroke()
            restore()
            setFillRgb(0.0, 0.0, 1.0).rectangle(70.0, 70.0, 10.0, 10.0).fill()
        }.build()
        val all = calls(bytes)
        val fills = all.filterIsInstance<RecordingCanvas.Call.Fill>()
        assertEquals(0.25, fills[0].alpha, 1e-9)
        assertEquals(1.0, fills[1].alpha, 1e-9, "restore brings the full opacity back")
        val stroke = all.filterIsInstance<RecordingCanvas.Call.Stroke>().single()
        assertEquals(0.5, stroke.alpha, 1e-9)
        assertEquals(1, stroke.lineCap)
        assertEquals(2, stroke.lineJoin)
        assertEquals(listOf(3.0, 2.0), stroke.dashArray)
        assertEquals(1.0, stroke.dashPhase, 1e-9)
    }

    @Test
    fun oneGraphicsStateServesEachOpacityPair() {
        val text = PdfBuilder().page(50.0, 50.0) {
            setAlpha(0.5, 0.5); setAlpha(0.5, 0.5); setAlpha(0.2, 1.0)
        }.build(compress = false).decodeToString()
        assertTrue("/GS1" in text && "/GS2" in text && "/GS3" !in text, "two states for two pairs")
        assertTrue("/ca 0.2" in text)
    }

    @Test
    fun outOfRangeValuesAreRefused() {
        assertFailsWith<IllegalArgumentException> { PdfBuilder().page { setAlpha(1.5) } }
        assertFailsWith<IllegalArgumentException> { PdfBuilder().page { setLineCap(3) } }
    }
}
