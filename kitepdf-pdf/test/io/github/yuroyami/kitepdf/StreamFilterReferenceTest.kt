package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `/Filter` and `/DecodeParms` may be references, hold references, or be null (ISO 32000-1, 7.3.7,
 * 7.3.8.2 and 7.3.10; #1153).
 */
class StreamFilterReferenceTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    private val text = "BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET".encodeToByteArray()
    private val flate = Zlib.encode(text)

    /** [text] after the PNG predictor None, in rows of four. */
    private val rows = Zlib.encode((text + ByteArray((4 - text.size % 4) % 4) { 32 }).toList().chunked(4).flatMap { listOf<Byte>(0) + it }.toByteArray())

    private fun pdf(dict: String, data: ByteArray, fifth: Any = "null") = TestPdf.build(EncryptedPdf.onePage + TestPdf.Stream(dict, data) + fifth)

    private fun assertPage(dict: String, data: ByteArray, fifth: Any = "null") {
        val bytes = pdf(dict, data, fifth)
        assertEquals("PAGE1", PdfDocument.open(bytes).pages[0].extractText().trim(), "$dict, object 5 is $fifth")
        assertEquals("PAGE1", PdfDocument.open(ArraySource(bytes)).pages[0].extractText().trim(), "$dict, from a source")
    }

    @Test
    fun a_page_decodes_whatever_way_its_filter_is_written() {
        assertPage("/Filter /FlateDecode", flate)
        assertPage("/Filter 5 0 R", flate, "/FlateDecode")
        assertPage("/Filter 5 0 R", flate, "[/FlateDecode]")
        assertPage("/Filter [5 0 R]", flate, "/FlateDecode")
        assertPage("/Filter /FlateDecode /DecodeParms 5 0 R", rows, "<< /Predictor 12 /Columns 4 >>")
        assertPage("/Filter [/FlateDecode] /DecodeParms [5 0 R]", rows, "<< /Predictor 12 /Columns 4 >>")
        assertPage("/Filter /FlateDecode /DecodeParms << /Predictor 12 /Columns 5 0 R >>", rows, "4")
        assertPage("/Filter /FlateDecode /DecodeParms null", flate)
        assertPage("/Filter /FlateDecode /DecodeParms 99 0 R", flate)
        assertPage("/Filter [/FlateDecode] /DecodeParms [99 0 R]", flate)
        assertPage("/Filter null", text)
        assertPage("/Filter 99 0 R", text)
    }

    @Test
    fun an_image_and_an_attachment_decode_too() {
        val image = TestPdf.Stream("/Type /XObject /Subtype /Image /Width 1 /Height 2 /BitsPerComponent 8 /ColorSpace /DeviceGray /Filter 6 0 R", Zlib.encode(byteArrayOf(10, 20)))
        val file = TestPdf.Stream("/Type /EmbeddedFile /Filter [6 0 R]", Zlib.encode("the file".encodeToByteArray()))
        val bytes = TestPdf.onePage(
            "10 0 0 20 0 0 cm /Im Do",
            resources = "/XObject << /Im 5 0 R >>",
            catalogEntries = "/Names << /EmbeddedFiles << /Names [(a) << /Type /Filespec /F (a.txt) /EF << /F 7 0 R >> >>] >> >>",
            extra = listOf(image, "/FlateDecode", file),
        )
        val drawn = TestPdf.calls(bytes).filterIsInstance<RecordingCanvas.Call.Image>().single().image
        assertEquals(1 to 2, drawn.width to drawn.height)
        assertContentEquals("the file".encodeToByteArray(), PdfDocument.open(bytes).attachments.single().bytes)
    }

    @Test
    fun a_filter_that_names_itself_ends_and_one_of_a_wrong_type_warns() {
        val warned = ArrayList<String>()
        KiteWarnings.sink = { warned.add(it) }
        assertEquals("", PdfDocument.open(pdf("/Filter 4 0 R", flate)).pages[0].extractText())
        assertEquals("", PdfDocument.open(pdf("/Filter 12", flate)).pages[0].extractText())
        assertTrue(warned.any { it.startsWith("filter: /Filter must be") }, "$warned")
    }
}
