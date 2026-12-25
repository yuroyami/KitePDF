package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.nativerenderer.difftest.AnyPages
import io.github.yuroyami.kitepdf.rasterGeometry
import io.github.yuroyami.kitepdf.svg.SvgDocument
import java.awt.Color
import java.awt.Rectangle
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [AwtPdfRasterizer] with a page of any format (#1387). */
class AwtAnyPageTest {

    /** A page with a media box off the origin, a crop box, a rotation and a user unit (ISO 32000-1, 14.11.2). */
    private fun turnedPage(userUnit: String): PdfPage {
        val content = "1 0 0 rg 110 60 40 20 re f 0 0 1 rg 200 120 30 30 re f"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [50 20 350 220] /CropBox [100 50 260.5 170] /Rotate 90 /UserUnit $userUnit /Resources << >> /Contents 4 0 R >>",
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
        )
        return PdfDocument.open(("%PDF-1.7\n" + objects.withIndex().joinToString("") { (i, o) -> "${i + 1} 0 obj\n$o\nendobj\n" } + "trailer\n<< /Size 5 /Root 1 0 R >>\n").encodeToByteArray()).pages[0]
    }

    @Test
    fun a_pdf_page_gives_the_same_bytes_as_a_page_of_any_format() {
        for (unit in listOf("1", "2.5", "0", "-3")) {
            val pdf = turnedPage(unit)
            val any: KitePage = pdf
            for (scale in listOf(1.0, 1.7)) {
                assertContentEquals(AwtPdfRasterizer.encodeToPng(pdf, scale), AwtPdfRasterizer.encodeToPng(any, scale), "unit $unit at $scale")
                assertContentEquals(AwtPdfRasterizer.encodeToJpeg(pdf, scale, Color.YELLOW), AwtPdfRasterizer.encodeToJpeg(any, scale, Color.YELLOW), "unit $unit at $scale")
            }
        }
        val image = AwtPdfRasterizer.renderToImage(turnedPage("2.5") as KitePage)
        assertEquals(300 to 402, image.width to image.height)
    }

    @Test
    fun pages_of_the_corpus_are_what_the_pdf_page_draws_on_a_surface_of_its_own_size() {
        for (named in AnyPages.pdf(perDocument = 2)) {
            val page = named.page as PdfPage
            val geometry = page.rasterGeometry(1.0)
            val expected = BufferedImage(geometry.widthPx, geometry.heightPx, BufferedImage.TYPE_INT_ARGB)
            val g = expected.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, expected.width, expected.height)
            g.clip = Rectangle(0, 0, expected.width, expected.height)
            page.renderTo(AwtCanvas(g), geometry.deviceCtm)
            g.dispose()
            assertContentEquals(pixels(expected), pixels(AwtPdfRasterizer.renderToImage(page)), "${named.name}, the call for a PDF page")
            assertContentEquals(pixels(expected), pixels(AwtPdfRasterizer.renderToImage(named.page)), "${named.name}, the call for any page")
        }
    }

    @Test
    fun a_theme_brings_its_paper_and_its_colours() {
        val page = svg("""<svg xmlns="http://www.w3.org/2000/svg" width="20pt" height="10pt" viewBox="0 0 20 10"><rect width="10" height="10"/></svg>""")
        val image = AwtPdfRasterizer.renderToImage(page, background = Color.GREEN, theme = ReaderTheme.Dark)
        assertEquals(ReaderTheme.Dark.background.opaqueArgb(), image.getRGB(15, 5))
        assertEquals(ReaderTheme.Dark.mapColor(RgbColor.BLACK).opaqueArgb(), image.getRGB(5, 5))
    }

    @Test
    fun a_background_without_alpha_and_the_pixel_limit_hold_for_any_page() {
        val page = svg("""<svg xmlns="http://www.w3.org/2000/svg" width="20pt" height="10pt" viewBox="0 0 20 10"><rect width="10" height="10"/></svg>""")
        assertEquals(0, AwtPdfRasterizer.renderToImage(page, background = Color(0, 0, 0, 0)).getRGB(15, 5))
        assertFailsWith<IllegalArgumentException> { AwtPdfRasterizer.renderToImage(page, scale = 2.0, maxPixels = 799) }
        assertEquals(40, AwtPdfRasterizer.renderToImage(page, scale = 2.0, maxPixels = 800).width)
    }

    private fun svg(markup: String): KitePage = SvgDocument.open(markup.encodeToByteArray()).pages.single()

    private fun pixels(image: BufferedImage): IntArray = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
}
