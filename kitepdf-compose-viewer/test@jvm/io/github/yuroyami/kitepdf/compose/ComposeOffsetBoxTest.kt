package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.difftest.GroupFixtures
import io.github.yuroyami.kitepdf.nativerenderer.AwtPdfRasterizer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Content that the Compose canvas paints into a bitmap of only the box it needs draws wherever
 * that box is on the page, as on AWT (ISO 32000-1, 11.4.5 and 11.6.5.2, #1329). The pages keep
 * their paints in the lower right quarter, where a box taken for one at the page's corner holds
 * none of them.
 */
class ComposeOffsetBoxTest {

    private val density = Density(1f)
    private val measurer = TextMeasurer(testFontFamilyResolver(), density, LayoutDirection.Ltr)

    /** The colour of the page at each pixel, as 0xRRGGBB. */
    private fun ImageBitmap.rgb(): (Int, Int) -> Int {
        val map = toPixelMap()
        return { x, y ->
            val c = map[x, y]
            ((c.red * 255 + 0.5f).toInt() shl 16) or ((c.green * 255 + 0.5f).toInt() shl 8) or (c.blue * 255 + 0.5f).toInt()
        }
    }

    private fun far(a: Int, b: Int, by: Int): Boolean = listOf(16, 8, 0).any { abs(((a shr it) and 0xFF) - ((b shr it) and 0xFF)) > by }

    @Test
    fun every_paint_in_the_lower_right_quarter_draws_as_on_awt() {
        val failures = ArrayList<String>()
        for (fixture in GroupFixtures.lowerRight()) for (scale in listOf(1, 2)) {
            val page = KitePDF.open(fixture.bytes).pages[0]
            val rasterizer = KitePageRasterizer(density, LayoutDirection.Ltr, measurer)
            val compose = onTestUiThread { rasterizer.rasterize(page, 200 * scale, 200 * scale) }.rgb()
            val awt = AwtPdfRasterizer.renderToImage(page, scale.toDouble())
            // The middle of each part, away from the antialiased edges.
            for (x in listOf(125, 140, 160, 175)) for (y in listOf(125, 150, 175)) {
                val a = compose(x * scale, y * scale)
                val b = awt.getRGB(x * scale, y * scale) and 0xFFFFFF
                if (far(a, b, 4)) failures += "${fixture.name} at $scale, ($x, $y): Compose ${a.toString(16)}, AWT ${b.toString(16)}"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun a_masked_paint_in_a_group_keeps_its_blend_mode() {
        for ((isolated, expected) in listOf(false to 0x6E8499, true to 0x7285A6)) {
            val page = KitePDF.open(GroupFixtures.maskedMultiply(isolated).bytes).pages[0]
            val rasterizer = KitePageRasterizer(density, LayoutDirection.Ltr, measurer)
            val pixel = onTestUiThread { rasterizer.rasterize(page, 200, 200) }.rgb()(150, 125)
            assertTrue(!far(pixel, expected, 3), "isolated=$isolated gives ${pixel.toString(16)}, not ${expected.toString(16)}")
        }
    }

    /** The page drawn as a rasterizer draws it, by glyph coverage, with the bundled faces so that each glyph has an outline. */
    private fun text(nested: Boolean): Int {
        val letters = "BT /F1 40 Tf 120 30 Td (Hi) Tj ET"
        val font = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"
        fun form(content: String, resources: String, knockout: Boolean) = "<< /Type /XObject /Subtype /Form /BBox [110 10 190 90] " +
            "/Group << /S /Transparency /I true /K $knockout >> /Resources << $resources >> /Length ${content.length} >>\nstream\n$content\nendstream"
        val outer = "1 1 0 rg 110 10 80 80 re f 0 g " + if (nested) "/Fm2 Do" else letters
        val pdf = rawPdf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Fm1 5 0 R >> >> /Contents 4 0 R >>",
                "<< /Length 7 >>\nstream\n/Fm1 Do\nendstream",
                form(outer, "$font /XObject << /Fm2 6 0 R >>", knockout = true),
                form(letters, font, knockout = false),
            ),
        )
        val bitmap = ImageBitmap(200, 200)
        CanvasDrawScope().drawOnTestUiThread(density, LayoutDirection.Ltr, Canvas(bitmap), Size(200f, 200f)) {
            drawRect(Color.White, size = size)
            val canvas = ComposeCanvas(
                this, measurer, 1f, false, magnification = 1f, target = bitmap, glyphMasks = GlyphMaskCache(), hostFace = { false }, batchText = true,
            )
            KitePDF.open(pdf).pages[0].renderTo(canvas, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 200.0))
            canvas.flushText()
        }
        val rgb = bitmap.rgb()
        return (110 until 190).sumOf { x -> (110 until 190).count { y -> (rgb(x, y) shr 8) and 0xFF < 64 } }
    }

    @Test
    fun text_in_a_group_of_a_knockout_group_draws() {
        val plain = text(nested = false)
        val nested = text(nested = true)
        assertTrue(plain > 100, "the control draws letters, $plain dark pixels")
        assertTrue(abs(nested - plain) <= plain / 10, "the nested group draws $nested dark pixels, the control $plain")
    }

    private fun rawPdf(objects: List<String>): ByteArray {
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = objects.mapIndexed { i, body -> out.length.also { out.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append("${o.toString().padStart(10, '0')} 00000 n \n")
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().encodeToByteArray()
    }
}
