package io.github.yuroyami.kitepdf.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A raster step, an element of a knockout group and a kept soft mask paint on a bitmap of their own, which
 * stands somewhere else on the page and is smaller. What fills everything there, and what a batch of text is
 * cut to, is the box of that bitmap in page units, not its size from the corner of the page (#1411).
 */
class ComposeNestedSurfaceTest {

    init {
        ensureComposeBackend()
    }

    private val measurer = TextMeasurer(testFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)

    private val resources = "/Resources << /XObject << /In 5 0 R /Out 6 0 R >> /Font << /F 7 0 R >> " +
        "/Shading << /Sh << /ShadingType 2 /ColorSpace /DeviceRGB /Coords [0 0 100 100] /Extend [true true] " +
        "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >> " +
        "/Cone << /ShadingType 3 /ColorSpace /DeviceRGB /Coords [60 60 4 80 60 8] /Extend [true false] " +
        "/Function << /FunctionType 2 /Domain [0 1] /C0 [1 0 0] /C1 [0 0 1] /N 1 >> >> >> " +
        "/ExtGState << /A << /ca 0.5 >> /B << /BM /Multiply >> /T << /TR << /FunctionType 2 /Domain [0 1] /C0 [1] /C1 [0] /N 1 >> >> " +
        "/M << /SMask << /Type /Mask /S /Luminosity /G 8 0 R >> >> " +
        "/C << /SMask << /Type /Mask /S /Luminosity /G 9 0 R /TR << /FunctionType 2 /Domain [0 1] /C0 [0] /C1 [1] /N 2 >> >> >> >> >>"

    /** A 100 by 100 page that runs [content]. The form /Out is a knockout group that runs [outer], and /In a group over [40 40 95 95] that runs [inner]. */
    private fun page(content: String, inner: String = "", outer: String = "1 0 0 rg 20 20 60 60 re f /In Do", isolated: Boolean = true): ByteArray {
        fun stream(dictionary: String, data: String) = "<< $dictionary $resources /Length ${data.length} >>\nstream\n$data\nendstream"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Contents 4 0 R $resources >>",
            stream("", "0.9 g 0 0 100 100 re f $content"),
            stream("/Type /XObject /Subtype /Form /BBox [40 40 95 95] /Group << /S /Transparency /I $isolated >>", inner),
            stream("/Type /XObject /Subtype /Form /BBox [10 10 100 100] /Group << /S /Transparency /I true /K true >>", outer),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            stream("/Type /XObject /Subtype /Form /BBox [40 40 95 95] /Group << /S /Transparency /CS /DeviceRGB >>", "/Sh sh"),
            stream("/Type /XObject /Subtype /Form /BBox [40 40 95 95] /Group << /S /Transparency /CS /DeviceRGB >>", "0.7 g 50 50 40 40 re f 1 g 60 60 10 10 re f"),
        )
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = objects.mapIndexed { i, body -> out.length.also { out.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append(o.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().encodeToByteArray()
    }

    private fun compose(pdf: ByteArray): IntArray {
        val rasterizer = KitePageRasterizer(Density(1f), LayoutDirection.Ltr, measurer)
        val image = onTestUiThread { rasterizer.rasterize(KitePDF.open(pdf).pages[0], 100, 100) }
        return IntArray(100 * 100).also { image.readPixels(it) }
    }

    /** The pixels of the shared raster canvas, which draws these pages as AWT and Skia do. */
    private fun expected(pdf: ByteArray): IntArray {
        val page = KitePDF.open(pdf).pages[0]
        val canvas = KiteRasterCanvas(100, 100).apply { clear(RgbColor(1.0, 1.0, 1.0)) }
        page.renderTo(canvas, page.displayToDeviceBase())
        return canvas.toRaster().pixels
    }

    private fun wrong(a: IntArray, b: IntArray): Int = a.indices.count { i -> listOf(16, 8, 0).any { abs((a[i] shr it and 0xFF) - (b[i] shr it and 0xFF)) > 8 } }

    @Test
    fun a_shading_fills_the_whole_clip_of_a_nested_surface() {
        val pages = mapOf(
            "in a raster step" to page("/T gs 45 45 40 40 re W n /Sh sh"),
            "in an element of a knockout group" to page("/Out Do", inner = "/Sh sh"),
            "in a non-isolated group" to page("/A gs /In Do", inner = "/B gs 45 45 40 40 re W n /Sh sh", isolated = false),
            "of separate circles" to page("/Out Do", inner = "/Cone sh"),
            "in a mask that two paints share" to page("/M gs 0 0 1 rg 40 40 55 30 re f 0 1 0 rg 40 70 55 25 re f"),
        )
        for ((name, pdf) in pages) {
            // The edges of the circles may mix by another coverage.
            val wrong = wrong(compose(pdf), expected(pdf))
            assertTrue(wrong <= 60, "a shading $name: $wrong wrong pixels")
        }
    }

    @Test
    fun text_in_a_nested_surface_keeps_every_glyph() {
        val text = "BT 0 0 0 rg /F 12 Tf 45 80 Td (HHHH) Tj 0 -30 Td (HHHH) Tj ET"
        fun ink(pdf: ByteArray) = compose(pdf).count { it and 0xFF < 100 }
        val plain = ink(page(text))
        assertTrue(plain > 100, "$plain pixels of text")
        for ((name, pdf) in mapOf("an element" to page("/Out Do", inner = text, outer = "/In Do"), "a raster step" to page("/B gs /In Do", inner = text, isolated = false))) {
            assertTrue(abs(ink(pdf) - plain) <= plain / 20, "$name shows ${ink(pdf)} of $plain pixels")
        }
    }

    /** Without a table filter, as on Android, a curved transfer gates by the pixels of the mask group. */
    @Test
    fun a_mask_with_a_curved_transfer_stands_in_its_place_in_a_nested_surface() {
        val pdf = page("/Out Do", inner = "/C gs 0 0 1 rg 0 0 100 100 re f", outer = "/In Do")
        val image = ImageBitmap(100, 100)
        val page = KitePDF.open(pdf).pages[0]
        CanvasDrawScope().drawOnTestUiThread(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(100f, 100f)) {
            drawRect(Color.White)
            page.renderTo(ComposeCanvas(this, measurer, 1f, false, 1f, maskTables = false, target = image), page.displayToDeviceBase())
        }
        val wrong = wrong(IntArray(100 * 100).also { image.readPixels(it) }, expected(pdf))
        assertTrue(wrong <= 30, "$wrong wrong pixels")
    }
}
