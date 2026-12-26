package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.NoopCanvas
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.text.search
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A document reads a profile and an image once for the renders that share them, and no image for text alone (#1049, #1051, #1086). */
class ResourceReuseTest {

    private fun PdfDocument.draw(canvas: RecordingCanvas = RecordingCanvas()) = canvas.also { pages[0].renderTo(it, KiteMatrix.IDENTITY) }

    // ICC profiles

    /** A matrix profile whose red and green colorants change places, so its colours are not those of sRGB. */
    private fun swappedProfile(): ByteArray {
        fun be(v: Int) = ByteArray(4) { (v ushr (24 - 8 * it)).toByte() }
        fun xyz(x: Double, y: Double, z: Double) = "XYZ ".encodeToByteArray() + ByteArray(4) + be((x * 65536).toInt()) + be((y * 65536).toInt()) + be((z * 65536).toInt())
        val curve = "curv".encodeToByteArray() + ByteArray(4) + be(1) + byteArrayOf(2, 0) // a gamma of 2
        val tags = listOf(
            "rXYZ" to xyz(0.3851, 0.7169, 0.0971), "gXYZ" to xyz(0.4361, 0.2225, 0.0139), "bXYZ" to xyz(0.1431, 0.0606, 0.7141),
            "rTRC" to curve, "gTRC" to curve, "bTRC" to curve, "wtpt" to xyz(0.9642, 1.0, 0.8249),
        )
        var at = 128 + 4 + tags.size * 12
        var table = be(tags.size)
        var body = ByteArray(0)
        for ((name, data) in tags) {
            table += name.encodeToByteArray() + be(at) + be(data.size)
            body += data
            at += data.size
        }
        val head = be(at) + ByteArray(8) + "mntrRGB XYZ ".encodeToByteArray()
        return head + ByteArray(128 - head.size) + table + body
    }

    @Test
    fun a_profile_that_many_forms_name_is_read_once() {
        val forms = 20
        val names = (0 until forms).joinToString(" ") { "/F$it ${6 + it} 0 R" }
        val document = PdfDocument.open(TestPdf.onePage(
            (0 until forms).joinToString(" ") { "/F$it Do" }, resources = "/XObject << $names >>",
            extra = listOf(TestPdf.Stream("/N 3 /Filter /FlateDecode", Zlib.encode(swappedProfile()))) + List(forms) {
                TestPdf.stream(
                    "/CS0 cs 1 0 0 sc $it 0 1 1 re f",
                    "/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Resources << /ColorSpace << /CS0 [/ICCBased 5 0 R] >> >>",
                )
            },
        ))
        repeat(2) {
            val fills = document.draw().calls.filterIsInstance<RecordingCanvas.Call.Fill>()
            assertEquals(forms, fills.size)
            val color = fills.map { it.color }.distinct().single()
            assertTrue(color.g > 0.9 && color.r < 0.5, "red in this profile is green: $color")
        }
        assertEquals(1, document.iccProfileReadCount)
        document.close()
        document.draw()
        assertEquals(2, document.iccProfileReadCount, "a closed document gave its profiles back")
    }

    // Images

    private val image = "/Type /XObject /Subtype /Image /Width 8 /Height 8 /BitsPerComponent 8 /ColorSpace /DeviceGray"
    private fun page(content: String, vararg objects: Any) =
        PdfDocument.open(TestPdf.onePage(content, resources = "/XObject << /Im1 5 0 R >> /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>", extra = objects.toList()))

    @Test
    fun an_image_with_a_mask_decodes_once() {
        val mask = TestPdf.Stream("/Type /XObject /Subtype /Image /Width 8 /Height 8 /BitsPerComponent 1 /ImageMask true", ByteArray(8) { 0x55 })
        val document = page("/Im1 Do", TestPdf.Stream("$image /Mask 6 0 R", ByteArray(64)), mask)
        repeat(6) { document.draw() }
        assertEquals(1, document.imageDecodeCount)
    }

    @Test
    fun a_stencil_decodes_once_for_each_colour() {
        val document = page(
            "1 0 0 rg /Im1 Do 0 0 1 rg /Im1 Do 1 0 0 rg /Im1 Do",
            TestPdf.Stream("/Type /XObject /Subtype /Image /Width 8 /Height 8 /BitsPerComponent 1 /ImageMask true", ByteArray(8) { 0x55 }),
        )
        repeat(2) {
            val fills = document.draw().calls.filterIsInstance<RecordingCanvas.Call.Image>().map { it.image.maskFill }
            assertEquals(fills[0], fills[2])
            assertNotEquals(fills[0], fills[1])
        }
        assertEquals(2, document.imageDecodeCount)
    }

    @Test
    fun an_image_over_the_budget_is_kept_only_while_a_caller_holds_it() {
        val document = page("/Im1 Do", TestPdf.Stream(image, ByteArray(64) { it.toByte() }))
        document.imageCacheBudgetBytes = 10
        val outer = document.keepLargeImage()
        document.keepLargeImage().use { repeat(6) { document.draw() } }
        document.draw()
        assertEquals(1, document.imageDecodeCount, "the outer handle still holds it")
        assertEquals(0L, document.decodedImageBytes, "it does not count as cached")
        document.dropDecodedImageCache()
        document.draw()
        assertEquals(2, document.imageDecodeCount, "an app low on memory gets the image back at once")
        repeat(2) { outer.close() }
        repeat(2) { document.draw() }
        assertEquals(4, document.imageDecodeCount)
        // The second close above did not take the hold of a later caller away.
        document.keepLargeImage().use { repeat(3) { document.draw() } }
        assertEquals(5, document.imageDecodeCount)
    }

    @Test
    fun text_extraction_decodes_no_image() {
        val inline = "q 10 0 0 10 80 80 cm BI /W 1 /H 1 /CS /G /BPC 8 /F /AHx ID 80> EI Q"
        val text = "BT 3 Tr /F1 12 Tf 10 50 Td (Hidden words) Tj ET"
        val document = page("q 100 0 0 100 0 0 cm /Im1 Do Q $inline $text", TestPdf.Stream("$image /Filter /FlateDecode", Zlib.encode(ByteArray(64))))
        assertEquals("Hidden words", document.pages[0].structuredText.plainText.trim())
        assertEquals(1, document.pages[0].search("words").size)
        assertEquals(0, document.imageDecodeCount)
    }

    @Test
    fun a_figure_that_is_an_image_keeps_its_place_in_the_reading_order() {
        fun pdf(space: String) = PdfDocument.open(TestPdf.build(listOf(
            "<< /Type /Catalog /Pages 2 0 R /MarkInfo << /Marked true >> /StructTreeRoot 6 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /StructParents 0 /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>",
            TestPdf.stream("/Figure <</MCID 0>> BDC q 40 0 0 20 10 30 cm /Im1 Do Q EMC"),
            TestPdf.Stream("/Type /XObject /Subtype /Image /Width 8 /Height 8 /BitsPerComponent 8 /ColorSpace $space", ByteArray(64)),
            "<< /Type /StructTreeRoot /K 7 0 R /ParentTree << /Nums [0 [7 0 R]] >> >>",
            "<< /Type /StructElem /S /Figure /P 6 0 R /Pg 3 0 R /Alt (A photo) /K 0 >>",
        )))
        val document = pdf("/DeviceGray")
        val figure = document.pages[0].readingOrder().single()
        assertEquals(KiteRole.IMAGE, figure.role)
        assertEquals(KiteRectangle(10.0, 50.0, 50.0, 70.0), figure.bounds)
        assertEquals(0, document.imageDecodeCount)
        // An image in the colorant None paints nothing, so it marks no place (ISO 32000-1, 8.6.6.4).
        val none = pdf("[/Separation /None /DeviceGray << /FunctionType 2 /Domain [0 1] /C0 [1] /C1 [0] /N 1 >>]")
        assertEquals(null, none.pages[0].readingOrder().singleOrNull()?.bounds)
    }

    @Test
    fun a_wrapped_canvas_passes_its_answer_on_and_a_painting_one_gets_the_samples() {
        val document = page("/Im1 Do", TestPdf.Stream(image, ByteArray(64)))
        val seen = ArrayList<KiteImageData>()
        val places = object : KiteCanvas by NoopCanvas {
            override val readsImageSamples: Boolean get() = false
            override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) { seen += image }
        }
        document.pages[0].renderTo(object : KiteCanvas by places {}, KiteMatrix.IDENTITY)
        assertEquals(0, document.imageDecodeCount)
        assertEquals(listOf(8, 8), seen.single().let { listOf(it.width, it.height) })
        assertEquals(KiteImageData.Kind.UNKNOWN, seen.single().kind)
        assertEquals(KiteImageData.Kind.RAW, document.draw().calls.filterIsInstance<RecordingCanvas.Call.Image>().single().image.kind)
        assertEquals(1, document.imageDecodeCount)
    }
}
