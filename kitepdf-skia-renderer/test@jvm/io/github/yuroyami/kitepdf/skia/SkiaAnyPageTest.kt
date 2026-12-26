package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubPage
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.rasterGeometry
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** [PdfPageRasterizer] with a page of any format (#1387). */
class SkiaAnyPageTest {

    private val pdfPage by lazy {
        val content = "1 0 0 rg 110 60 40 20 re f BT 0 0 1 rg /F1 14 Tf 110 100 Td (Any page) Tj ET"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [50 20 350 220] /CropBox [100 50 260.5 170] /Rotate 90 /UserUnit 1.5 /Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> /Contents 4 0 R >>",
            "<< /Length ${content.length} >>\nstream\n$content\nendstream",
        )
        val body = objects.withIndex().joinToString("") { (i, o) -> "${i + 1} 0 obj\n$o\nendobj\n" }
        PdfDocument.open("%PDF-1.7\n${body}trailer\n<< /Size 5 /Root 1 0 R >>\n".encodeToByteArray()).pages[0]
    }

    private val epubPage: EpubPage by lazy {
        val files = listOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="p.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            "p.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>""",
            "a.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Any page</h1><p style="background:#fc0">Some words of a book.</p></body></html>""",
        )
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip -> for ((name, text) in files) { zip.putNextEntry(ZipEntry(name)); zip.write(text.encodeToByteArray()) } }
        EpubDocument.open(out.toByteArray(), EpubSettings(pageWidth = 300.0, pageHeight = 200.5, margin = 20.0, fontSize = 12.0)).pages[0]
    }

    @Test
    fun a_pdf_page_gives_the_same_bytes_as_a_page_of_any_format_and_as_a_surface_of_its_own() {
        val any: KitePage = pdfPage
        for (scale in listOf(1.0, 1.7)) {
            assertContentEquals(PdfPageRasterizer.encodeToPng(pdfPage, scale), PdfPageRasterizer.encodeToPng(any, scale))
            val geometry = pdfPage.rasterGeometry(scale)
            val expected = drawn(geometry.widthPx, geometry.heightPx, Color.WHITE) { pdfPage.renderTo(SkiaCanvas(it.canvas), geometry.deviceCtm) }
            assertContentEquals(expected, pixels(PdfPageRasterizer.renderToImage(any, scale)))
        }
    }

    @Test
    fun a_book_page_gives_the_image_of_the_call_for_books_and_of_a_surface_of_its_own() {
        val any: KitePage = epubPage
        for (theme in listOf(null, ReaderTheme.Dark)) for (scale in listOf(1.0, 1.7)) {
            assertContentEquals(EpubPageRasterizer.encodeToPng(epubPage, scale, theme = theme), PdfPageRasterizer.encodeToPng(any, scale, theme = theme))
            val paper = theme?.background?.let { Color.makeRGB((it.r * 255 + 0.5).toInt(), (it.g * 255 + 0.5).toInt(), (it.b * 255 + 0.5).toInt()) } ?: Color.WHITE
            val expected = drawn(ceil(300 * scale).toInt(), ceil(200.5 * scale).toInt(), paper) { surface ->
                val canvas = SkiaCanvas(surface.canvas)
                // A book page has y up, and this is the matrix that the call for books has always used.
                epubPage.renderTo(theme?.wrap(canvas) ?: canvas, KiteMatrix(scale, 0.0, 0.0, -scale, 0.0, 200.5 * scale))
            }
            assertContentEquals(expected, pixels(EpubPageRasterizer.renderToImage(epubPage, scale, theme = theme)), "theme $theme at $scale")
        }
    }

    @Test
    fun a_theme_colours_a_pdf_page_too() {
        val any: KitePage = pdfPage
        fun dark() = PdfPageRasterizer.renderToImage(any, theme = ReaderTheme.Dark)
        assertNotEquals(pixels(PdfPageRasterizer.renderToImage(any)).toList(), pixels(dark()).toList())
        val paper = ReaderTheme.Dark.background
        // The bytes of a pixel are BGRA or RGBA, as the platform has it, so Skia reads the colour.
        val first = dark().use { image -> Bitmap.makeFromImage(image).use { it.getColor(0, 0) } }
        assertEquals(listOf(paper.r, paper.g, paper.b).map { (it * 255 + 0.5).toInt() }, listOf(first shr 16 and 255, first shr 8 and 255, first and 255))
    }

    @Test
    fun a_transparent_background_and_the_pixel_limit_hold_for_any_page() {
        val any: KitePage = pdfPage
        assertEquals(listOf<Byte>(0, 0, 0, 0), pixels(PdfPageRasterizer.renderToImage(any, background = 0)).take(4))
        assertFailsWith<IllegalArgumentException> { PdfPageRasterizer.renderToImage(any, maxPixels = 100) }
    }

    private fun drawn(width: Int, height: Int, paper: Int, draw: (Surface) -> Unit): ByteArray =
        Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.clear(paper)
            draw(surface)
            pixels(surface.makeImageSnapshot())
        }

    private fun pixels(image: Image): ByteArray = image.use { Bitmap.makeFromImage(it).use { bitmap -> checkNotNull(bitmap.readPixels()) } }
}
