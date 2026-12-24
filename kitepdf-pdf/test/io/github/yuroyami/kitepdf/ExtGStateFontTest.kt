package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `/Font [font size]` of an ExtGState sets what `Tf` sets (ISO 32000-1, 8.4.5, Table 58; #1070). */
class ExtGStateFontTest {

    private val resources = "/ExtGState << /E << /Font [5 0 R 50] >> >> /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"

    // The code of A draws and reads as B, so text read through another font shows.
    private val times = "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding << /Differences [65 /B] >> >>"

    private fun pdf(content: String) = TestPdf.onePage(content, resources, extra = listOf(times))

    private fun runs(content: String) = TestPdf.calls(pdf(content)).filterIsInstance<RecordingCanvas.Call.Glyphs>()

    @Test
    fun gs_sets_the_font_and_its_size() {
        val run = runs("/E gs BT 10 40 Td (Ag) Tj ET").single()
        assertEquals(50.0, run.fontSize)
        assertEquals(KiteFontFamily.Serif, run.fontSpec.family)
        assertEquals("Bg", run.text)
    }

    @Test
    fun a_later_tf_and_q_win() {
        assertEquals(listOf(12.0, 50.0, 8.0), runs("BT /F 12 Tf q /E gs /F 12 Tf (a) Tj Q q /E gs (b) Tj Q /F 8 Tf (c) Tj ET").map { it.fontSize })
    }

    @Test
    fun an_entry_that_does_not_read_leaves_the_font() {
        for (entry in listOf("[99 0 R 50]", "[5 0 R]", "/F", "[]")) {
            val pdf = TestPdf.onePage(
                "BT /F 12 Tf /E gs (a) Tj ET",
                "/ExtGState << /E << /Font $entry >> >> /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>", extra = listOf(times),
            )
            assertEquals(12.0, TestPdf.calls(pdf).filterIsInstance<RecordingCanvas.Call.Glyphs>().single().fontSize, entry)
        }
    }

    @Test
    fun the_text_reads_through_that_font() {
        val doc = PdfDocument.open(pdf("/E gs BT 10 40 Td (Ag) Tj ET"))
        assertEquals("Bg", doc.pages[0].extractText().trim())
        assertEquals("Bg", doc.pages[0].textContent().plainText.trim())
        val line = doc.pages[0].textContent().blocks.first().lines.first()
        assertTrue(line.bounds.top - line.bounds.bottom > 25, "the line is as tall as 50 point text: ${line.bounds}")
    }

    @Test
    fun a_redaction_finds_the_text_at_that_size() {
        // At 12 points the text would end near x = 25, y = 50; at 50 points its B reaches past (30, 60).
        val doc = PdfDocument.open(pdf("/E gs BT 10 40 Td (A) Tj ET"))
        val out = doc.edit().apply { redactRegion(doc.pages[0], KiteRectangle(30.0, 60.0, 40.0, 65.0)) }.saveRewritten()
        assertEquals("", PdfDocument.open(out).pages[0].extractText().trim())
    }
}
