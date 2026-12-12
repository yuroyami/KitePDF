package io.github.yuroyami.kitepdf.devicetest

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.nativerenderer.AndroidPdfBitmapRenderer
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * AndroidPdfBitmapRenderer on the graphics stack of a real device. The host tests run the same
 * renderer on Robolectric's copy of that stack, which can differ from what a phone draws (#641).
 */
@RunWith(AndroidJUnit4::class)
class PdfBitmapDeviceTest {
    // A stuck test fails with the stack of the stuck thread, not by running into the CI job's time limit.
    @get:Rule
    val timeout: Timeout = Timeout.builder().withTimeout(120, TimeUnit.SECONDS).withLookingForStuckThread(true).build()

    @Test
    fun aFilledRectangleKeepsItsColourAndPlace() {
        val bitmap = render(testPage("1 0 0 rg 50 50 100 100 re f", ""))
        assertEquals(SIDE, bitmap.width)
        assertEquals(SIDE, bitmap.height)
        bitmap.assertPixel(100, 100, listOf(255, 0, 0))
        bitmap.assertPixel(20, 20, listOf(255, 255, 255))
        // y runs up the page, so the square sits in the lower half of a point at y 60.
        bitmap.assertPixel(100, 60, listOf(255, 0, 0))
        bitmap.assertPixel(100, 160, listOf(255, 255, 255))
    }

    @Test
    fun theScaleSizesTheBitmap() {
        val bitmap = render(testPage("0 0 1 rg 0 0 100 200 re f", ""), scale = 2.0)
        assertEquals(2 * SIDE, bitmap.width)
        assertEquals(2 * SIDE, bitmap.height)
        assertEquals(listOf(0, 0, 255), bitmap.rgbAtPixel(50, 200))
        assertEquals(listOf(255, 255, 255), bitmap.rgbAtPixel(350, 200))
    }

    @Test
    fun aHalfOpaqueGroupBlendsWithThePage() {
        val blue = "0 0 1 rg 0 0 $SIDE $SIDE re f"
        val form = "<< /Type /XObject /Subtype /Form /BBox [0 0 $SIDE $SIDE] " +
            "/Group << /S /Transparency /CS /DeviceRGB >> /Length ${blue.length} >>\nstream\n$blue\nendstream"
        val bitmap = render(
            testPage("/Half gs /G Do", "/XObject << /G 5 0 R >> /ExtGState << /Half << /ca 0.5 >> >>", listOf(form)),
        )
        // Blue at half opacity over white.
        bitmap.assertPixel(100, 100, listOf(128, 128, 255), tolerance = 4)
    }

    @Test
    fun textInAStandardFontDrawsInk() {
        // Helvetica is not embedded, so the device's own font draws it.
        val bitmap = render(
            testPage(
                "BT /F1 48 Tf 20 80 Td (Kite) Tj ET",
                "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>",
            ),
        )
        var dark = 0
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            if (bitmap.rgbAtPixel(x, y).all { it < 96 }) dark++
        }
        assertTrue(dark > 300, "the word drew $dark dark pixels")
    }

    private fun render(bytes: ByteArray, scale: Double = 1.0): Bitmap =
        AndroidPdfBitmapRenderer.renderToBitmap(PdfDocument.open(bytes).pages[0], scale)

    private fun Bitmap.rgbAtPixel(x: Int, y: Int): List<Int> {
        val p = getPixel(x, y)
        return listOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
    }

    /** Asserts the pixel at page point ([x], [y]), with y up, at scale 1. */
    private fun Bitmap.assertPixel(x: Int, y: Int, expected: List<Int>, tolerance: Int = 3) {
        val actual = rgbAtPixel(x, height - 1 - y)
        assertTrue(actual.zip(expected).all { (a, e) -> abs(a - e) <= tolerance }, "pixel ($x, $y): expected $expected, got $actual")
    }

    private companion object {
        /** The side of every test page, in points and in bitmap pixels at scale 1. */
        const val SIDE = 200

        /** A one-page PDF, [SIDE] points square, that draws [content] with [resources]. The [extra] objects are numbered from 5. */
        fun testPage(content: String, resources: String, extra: List<String> = emptyList()): ByteArray {
            val objects = listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $SIDE $SIDE] /Resources << $resources >> /Contents 4 0 R >>",
                "<< /Length ${content.length} >>\nstream\n$content\nendstream",
            ) + extra
            val out = StringBuilder("%PDF-1.7\n")
            val offsets = ArrayList<Int>()
            objects.forEachIndexed { i, body ->
                offsets += out.length
                out.append("${i + 1} 0 obj\n$body\nendobj\n")
            }
            val xref = out.length
            out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
            for (o in offsets) out.append("${o.toString().padStart(10, '0')} 00000 n \n")
            out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
            return out.toString().encodeToByteArray()
        }
    }
}
