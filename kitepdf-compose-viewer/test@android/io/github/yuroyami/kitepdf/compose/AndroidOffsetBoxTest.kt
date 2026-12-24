package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.math.abs
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A soft mask and a group that the canvas paints into a bitmap of only their box look the same
 * in the lower right quarter of the page as in the upper left one (#1329). The JVM test compares
 * such pages with AWT, which Android does not have.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AndroidOffsetBoxTest {

    private fun stream(content: String, dictionary: String = "") = "<< $dictionary /Length ${content.length} >>\nstream\n$content\nendstream"

    /** A page of 200 by 200 points that draws [content], which lies in 0..80 on both axes, at [x], [y]. */
    private fun render(content: String, x: Int, y: Int): PixelMap {
        val gradient = "/FunctionType 2 /Domain [0 1] /N 1"
        val bodies = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << " +
                "/XObject << /Fm 5 0 R >> /ExtGState << /H << /ca 0.5 >> /SM << /SMask << /S /Luminosity /G 6 0 R >> >> >> >> >>",
            stream("0.8 1 0.8 rg 0 0 200 200 re f q 1 0 0 1 $x $y cm $content Q"),
            stream(
                "/M gs 1 0.5 0.5 rg 0 0 80 80 re f /N gs q 0 0 40 80 re W n /G sh Q",
                "/Type /XObject /Subtype /Form /BBox [0 0 80 80] /Group << /S /Transparency /I false >> /Resources << " +
                    "/ExtGState << /M << /BM /Multiply >> /N << /BM /Normal >> >> " +
                    "/Shading << /G << /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 10 0 70] /Extend [true true] /Function << $gradient /C0 [1 0 0] /C1 [0 0 1] >> >> >> >>",
            ),
            stream(
                "/G sh",
                "/Type /XObject /Subtype /Form /BBox [0 0 80 80] /Group << /S /Transparency /CS /DeviceGray >> /Resources << " +
                    "/Shading << /G << /ShadingType 2 /ColorSpace /DeviceGray /Coords [0 10 0 70] /Extend [true true] /Function << $gradient /C0 [0] /C1 [1] >> >> >> >>",
            ),
        )
        val data = StringBuilder("%PDF-1.7\n")
        val offsets = bodies.mapIndexed { index, body -> data.length.also { data.append("${index + 1} 0 obj\n$body\nendobj\n") } }
        val xref = data.length
        data.append("xref\n0 ${bodies.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) data.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        data.append("trailer\n<< /Size ${bodies.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        val page = PdfDocument.open(data.toString().encodeToByteArray()).pages[0]
        val density = Density(1f)
        val measurer = TextMeasurer(createFontFamilyResolver(RuntimeEnvironment.getApplication()), density, LayoutDirection.Ltr)
        return KitePageRasterizer(density, LayoutDirection.Ltr, measurer).rasterize(page, 200, 200).toPixelMap()
    }

    @Test
    fun a_box_in_the_lower_right_quarter_draws_as_one_in_the_upper_left() {
        val contents = listOf(
            "/SM gs 1 0 0 rg 0 0 20 80 re f 20 0 20 80 re f 0 0 1 rg 40 0 20 80 re f 60 0 20 80 re f",
            "/H gs /Fm Do",
        )
        for (content in contents) {
            // The lower right box spans 110..190 on the page's x and 10..90 on its y, the other one the reverse.
            val far = render(content, 110, 10)
            val near = render(content, 10, 110)
            for (x in 5 until 80 step 10) for (y in 5 until 80 step 10) {
                val a = far[110 + x, 110 + y]
                val b = near[10 + x, 10 + y]
                val off = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))
                assertTrue(off < 0.01f, "$content at ($x, $y): $a in the lower right, $b in the upper left")
            }
            val top = far[115, 115]
            val bottom = far[115, 185]
            assertTrue(abs(top.red - bottom.red) + abs(top.blue - bottom.blue) > 0.2f, "$content: the gradient does not show: $top, $bottom")
        }
    }
}
