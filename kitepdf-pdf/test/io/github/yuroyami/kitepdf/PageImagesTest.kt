package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The images of a page, listed without decoding them (#1241). */
class PageImagesTest {

    private fun gray(data: ByteArray, width: Int, height: Int, more: String = "") =
        TestPdf.Stream("/Type /XObject /Subtype /Image /Width $width /Height $height /ColorSpace /DeviceGray /BitsPerComponent 8 $more", data)

    /** Bytes that are no JPEG at all: the list and [PdfPageImage.encoded] do not read them. */
    private val file = ByteArray(40) { (it * 7).toByte() }

    private val document = PdfDocument.open(
        TestPdf.onePage(
            "q 100 0 0 50 10 20 cm /Photo Do Q\n" +
                "q 20 0 0 20 0 0 cm /Masked Do Q\n" +
                "q 1 0 0 1 30 30 cm /Form Do Q\n" +
                "q 10 0 0 10 150 150 cm BI /W 2 /H 1 /BPC 8 /CS /RGB ID \u0001\u0002\u0003\u0004\u0005\u0006 EI Q\n" +
                "q 5 0 0 5 0 100 cm /Photo Do Q",
            resources = "/XObject << /Photo 5 0 R /Masked 6 0 R /Form 8 0 R >>",
            extra = listOf(
                TestPdf.Stream("/Type /XObject /Subtype /Image /Width 300 /Height 200 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode", file),
                gray(byteArrayOf(0, 100, -1), 3, 1, "/SMask 7 0 R"),
                gray(byteArrayOf(-1, 50, 0), 3, 1),
                TestPdf.stream(
                    "q 8 0 0 8 1 2 cm /Stencil Do Q",
                    "/Type /XObject /Subtype /Form /BBox [0 0 50 50] /Matrix [2 0 0 2 0 0] /Resources << /XObject << /Stencil 9 0 R >> >>",
                ),
                TestPdf.Stream("/Type /XObject /Subtype /Image /Width 8 /Height 1 /ImageMask true", byteArrayOf(0x0F)),
            ),
        ),
    )

    @Test
    fun the_list_has_the_order_of_the_content() {
        val images = document.pages[0].images()
        assertEquals(listOf(5L, 6L, 9L, null, 5L), images.map { it.reference?.objectNumber })
        assertEquals(listOf(300 to 200, 3 to 1, 8 to 1, 2 to 1, 300 to 200), images.map { it.width to it.height })
        assertEquals(listOf("DeviceRGB", "DeviceGray", null, "DeviceRGB", "DeviceRGB"), images.map { it.colorSpace })
        assertEquals(listOf(8, 8, 1, 8, 8), images.map { it.bitsPerComponent })
        assertEquals(listOf(false, false, true, false, false), images.map { it.isStencil })
        assertEquals(KiteMatrix(100.0, 0.0, 0.0, 50.0, 10.0, 20.0), images[0].matrix)
        assertEquals(KiteMatrix(16.0, 0.0, 0.0, 16.0, 32.0, 34.0), images[2].matrix, "the stencil is placed through its form")
        assertEquals(images[0].reference, images[4].reference)
        assertEquals(0, document.imageDecodeCount, "the list decodes nothing")
    }

    @Test
    fun an_image_file_comes_as_it_is_stored() {
        val images = document.pages[0].images()
        val jpeg = assertNotNull(images[0].encoded())
        assertEquals(PdfPageImage.Format.Jpeg, jpeg.format)
        assertContentEquals(file, jpeg.bytes)
        assertNull(images[1].encoded())
        assertNull(images[0].toRgba(), "the test's file is no JPEG")
    }

    @Test
    fun the_pixels_have_the_mask_as_alpha() {
        val images = document.pages[0].images()
        fun rgba(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        assertContentEquals(rgba(0, 0, 0, 255, 100, 100, 100, 50, 255, 255, 255, 0), images[1].toRgba())
        assertContentEquals(rgba(1, 2, 3, 255, 4, 5, 6, 255), images[3].toRgba())
        val stencil = assertNotNull(images[2].toRgba())
        assertEquals(listOf(255, 255, 255, 255, 0, 0, 0, 0), (0 until 8).map { stencil[4 * it + 3].toInt() and 0xFF }, "a 0 bit paints")
    }

    @Test
    fun a_fax_image_without_the_entry_has_one_bit() {
        fun image(filter: String) = TestPdf.Stream("/Type /XObject /Subtype /Image /Width 8 /Height 1 /ColorSpace /DeviceGray /Filter $filter", byteArrayOf(0))
        val pdf = TestPdf.onePage(
            "/A Do /B Do /C Do", resources = "/XObject << /A 5 0 R /B 6 0 R /C 7 0 R >>",
            extra = listOf(image("[/FlateDecode /CCITTFaxDecode]"), image("/JBIG2Decode"), image("/JPXDecode")),
        )
        assertEquals(listOf(1, 1, 8), PdfDocument.open(pdf).pages[0].images().map { it.bitsPerComponent })
    }

    @Test
    fun a_form_that_is_drawn_without_end_stops_at_the_work_limit() {
        // 400 times 250,000 operations are five times the limit.
        val pdf = TestPdf.onePage(
            "/Im Do\n" + "/Big Do\n".repeat(400) + "/Im Do", resources = "/XObject << /Im 5 0 R /Big 6 0 R >>",
            extra = listOf(gray(byteArrayOf(0), 1, 1), TestPdf.stream("q Q ".repeat(125_000), "/Type /XObject /Subtype /Form /BBox [0 0 9 9]")),
        )
        assertEquals(1, PdfDocument.open(pdf).pages[0].images().size, "the image after the limit is left out")
    }

    @Test
    fun a_hidden_layer_and_a_form_that_draws_itself_do_not_count() {
        val pdf = TestPdf.onePage(
            "/OC /Off BDC /Im Do EMC /Im Do /Loop Do",
            resources = "/XObject << /Im 6 0 R /Loop 7 0 R >> /Properties << /Off 5 0 R >>",
            catalogEntries = "/OCProperties << /OCGs [5 0 R] /D << /OFF [5 0 R] >> >>",
            extra = listOf(
                "<< /Type /OCG /Name (Off) >>",
                gray(byteArrayOf(0), 1, 1),
                TestPdf.stream("/Im Do /Loop Do", "/Type /XObject /Subtype /Form /BBox [0 0 9 9] /Resources << /XObject << /Im 6 0 R /Loop 7 0 R >> >>"),
            ),
        )
        assertEquals(2, PdfDocument.open(pdf).pages[0].images().size)
    }

    @Test
    fun the_bytes_of_forms_without_operations_count_as_work() {
        // Two forms by turns, so that neither is at hand from the last time: 100 times 4 MB of blanks.
        val blank = TestPdf.stream(" ".repeat(4_000_000), "/Type /XObject /Subtype /Form /BBox [0 0 9 9]")
        val pdf = TestPdf.onePage(
            "/Im Do\n" + "/A Do /B Do\n".repeat(50) + "/Im Do", resources = "/XObject << /Im 5 0 R /A 6 0 R /B 7 0 R >>",
            extra = listOf(gray(byteArrayOf(0), 1, 1), blank, blank),
        )
        assertEquals(1, PdfDocument.open(pdf).pages[0].images().size, "the image after the limit is left out")
    }
}
