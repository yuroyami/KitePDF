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
}
