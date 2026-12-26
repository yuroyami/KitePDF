package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The value of a text field may be a stream, which decodes as a text string (ISO 32000-1, 12.7.4.3; #1165). */
class StreamFieldValueTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    private val utf16 = byteArrayOf(-2, -1) + "Привет".flatMap { listOf((it.code shr 8).toByte(), it.code.toByte()) }

    private val doc = PdfDocument.open(
        TestPdf.onePage(
            "", pageEntries = "/Annots [5 0 R 6 0 R 7 0 R 9 0 R 10 0 R]",
            catalogEntries = "/AcroForm << /Fields [5 0 R 6 0 R 7 0 R 8 0 R 10 0 R] /DA (/Helv 9 Tf 0 g) >>",
            extra = listOf(
                field("plain", "/V 11 0 R /DV 12 0 R", 0), field("flate", "/V 12 0 R", 20), field("wide", "/V 13 0 R", 40),
                "<< /FT /Tx /T (parent) /V 11 0 R /Kids [9 0 R] >>", field("kid", "/Parent 8 0 R", 60), field("broken", "/V 14 0 R", 80),
                TestPdf.Stream("", "long text".encodeToByteArray()),
                TestPdf.Stream("/Filter /FlateDecode", Zlib.encode("packed text".encodeToByteArray())),
                TestPdf.Stream("", utf16), TestPdf.Stream("/Filter /NoSuchFilter", "x".encodeToByteArray()),
            ),
        ),
    )

    private fun field(name: String, entries: String, y: Int) =
        "<< /Type /Annot /Subtype /Widget /F 4 /FT /Tx /T ($name) $entries /Rect [0 $y 190 ${y + 15}] >>"

    @Test
    fun a_field_reads_its_stream_and_one_that_is_broken_hides_no_other() {
        val warned = ArrayList<String>()
        KiteWarnings.sink = { warned.add(it) }
        assertEquals("long text", doc.formField("plain")?.value)
        assertEquals("packed text", doc.formField("plain")?.defaultValue)
        assertEquals("packed text", doc.formField("flate")?.value)
        assertEquals("Привет", doc.formField("wide")?.value)
        assertEquals("long text", doc.formField("parent.kid")?.value)
        assertNull(doc.formField("broken")!!.value)
        assertTrue(warned.any { "stream" in it }, "$warned")
    }

    @Test
    fun a_reset_the_appearance_and_the_exports_use_the_text() {
        val state = PdfFormState(doc)
        state.setValue("plain", "typed")
        state.resetForm(listOf("plain"))
        assertEquals("packed text", state.value("plain"))
        val canvas = RecordingCanvas()
        doc.pages[0].renderTo(canvas, KiteMatrix.IDENTITY)
        val text = canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().joinToString(" ") { it.text }
        assertTrue("long text" in text && "packed text" in text, text)
        val xfdf = doc.exportXfdf()
        assertTrue("<value>long text</value>" in xfdf && "Привет" in xfdf, xfdf)
        assertTrue("(long text)" in doc.exportFdf().decodeToString())
    }
}
