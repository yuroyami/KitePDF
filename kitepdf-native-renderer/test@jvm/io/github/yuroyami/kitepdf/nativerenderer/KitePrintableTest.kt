package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfImage
import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.print.PageFormat
import java.awt.print.Paper
import java.awt.print.Printable
import java.awt.print.PrinterJob
import java.io.ByteArrayOutputStream
import javax.print.DocFlavor
import javax.print.StreamPrintServiceFactory
import javax.print.attribute.HashPrintRequestAttributeSet
import javax.print.attribute.standard.Copies
import javax.print.attribute.standard.MediaPrintableArea
import javax.print.attribute.standard.MediaSizeName
import javax.print.attribute.standard.PageRanges
import javax.print.attribute.standard.Sides
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A document prints through `java.awt.print` as it should print, not as it shows (#951): a
 * print-only layer and annotation appear and a screen-only one does not (ISO 32000-1, 8.11.4.4 and
 * 12.5.3), the file's print preferences become the job's attributes (12.2), and a whole job reaches
 * a PostScript print service, one page each.
 */
class KitePrintableTest {

    /**
     * Page one, 200 by 200: a blue square on the layer that only prints, a red one on the layer that
     * only shows, and three square annotations, green that only prints (NoView and Print), magenta
     * that only shows (no Print flag) and black that does both. Page two is landscape.
     */
    private fun fixture(): ByteArray {
        fun square(r: Double, g: Double, b: Double) = "$r $g $b rg 0 0 40 40 re f"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [5 0 R 6 0 R] /D << /Order [5 0 R 6 0 R] /OFF [5 0 R] " +
                "/AS [<< /Event /Print /OCGs [5 0 R 6 0 R] /Category [/Print] >>] >> >> " +
                "/ViewerPreferences << /NumCopies 3 /Duplex /DuplexFlipLongEdge /PrintPageRange [1 1] >> >>",
            "<< /Type /Pages /Kids [3 0 R 12 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R " +
                "/Resources << /Properties << /P 5 0 R /S 6 0 R >> >> /Annots [7 0 R 8 0 R 9 0 R] >>",
            stream("/OC /P BDC 0 0 1 rg 10 10 40 40 re f EMC /OC /S BDC 1 0 0 rg 60 10 40 40 re f EMC"),
            "<< /Type /OCG /Name (Print only) /Usage << /Print << /PrintState /ON >> >> >>",
            "<< /Type /OCG /Name (Screen only) /Usage << /Print << /PrintState /OFF >> >> >>",
            "<< /Type /Annot /Subtype /Square /Rect [110 110 150 150] /F 36 /AP << /N 10 0 R >> >>",
            "<< /Type /Annot /Subtype /Square /Rect [110 10 150 50] /F 0 /AP << /N 11 0 R >> >>",
            "<< /Type /Annot /Subtype /Square /Rect [10 110 50 150] /F 4 /AP << /N 13 0 R >> >>",
            formStream(square(0.0, 1.0, 0.0)),
            formStream(square(1.0, 0.0, 1.0)),
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 150] /Contents 14 0 R /Resources << >> >>",
            formStream(square(0.0, 0.0, 0.0)),
            stream("0 0 0 rg 10 10 280 130 re f"),
        )
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        for ((i, body) in objects.withIndex()) {
            offsets += out.length
            out.append("${i + 1} 0 obj\n$body\nendobj\n")
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append(o.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().encodeToByteArray()
    }

    private fun stream(content: String) = "<< /Length ${content.length} >>\nstream\n$content\nendstream"
    private fun formStream(content: String) = "<< /Type /XObject /Subtype /Form /BBox [0 0 40 40] /Length ${content.length} >>\nstream\n$content\nendstream"

    private fun format(size: Double) = PageFormat().apply {
        paper = Paper().apply { setSize(size, size); setImageableArea(0.0, 0.0, size, size) }
    }

    private fun printed(doc: PdfDocument): BufferedImage {
        val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, 200, 200)
        assertEquals(Printable.PAGE_EXISTS, KitePrintable(doc, format(200.0)).print(g, format(200.0), 0))
        g.dispose()
        return image
    }

    /** The colour at a point of the page, in PDF space with y up. */
    private fun BufferedImage.at(x: Int, y: Int): Int = getRGB(x, 199 - y) and 0xFFFFFF

    @Test
    fun a_page_prints_its_print_layers_and_annotations_and_shows_its_screen_ones() {
        val doc = PdfDocument.open(fixture())
        val screen = AwtPdfRasterizer.renderToImage(doc.pages[0], 1.0)
        val print = printed(doc)
        assertEquals(0xFFFFFF, screen.at(30, 30), "the print-only layer shows on screen")
        assertEquals(0x0000FF, print.at(30, 30), "the print-only layer prints")
        assertEquals(0xFF0000, screen.at(80, 30), "the screen-only layer shows")
        assertEquals(0xFFFFFF, print.at(80, 30), "the screen-only layer prints")
        assertEquals(0xFFFFFF, screen.at(130, 130), "the NoView annotation shows")
        assertEquals(0x00FF00, print.at(130, 130), "the NoView and Print annotation prints")
        assertEquals(0xFF00FF, screen.at(130, 30), "an annotation without the Print flag shows")
        assertEquals(0xFFFFFF, print.at(130, 30), "an annotation without the Print flag prints")
        assertEquals(0x000000, screen.at(30, 130), "the Print annotation shows")
        assertEquals(0x000000, print.at(30, 130), "the Print annotation prints")
        assertEquals(Printable.NO_SUCH_PAGE, KitePrintable(doc).print(BufferedImage(1, 1, 1).createGraphics(), format(200.0), 2))
    }

    @Test
    fun the_files_print_preferences_become_the_jobs_attributes() {
        val doc = PdfDocument.open(fixture())
        val set = KitePrintable.attributesOf(doc)
        assertEquals(3, (set.get(Copies::class.java) as Copies).value)
        assertEquals(Sides.TWO_SIDED_LONG_EDGE, set.get(Sides::class.java))
        assertEquals(PageRanges(1, 1), set.get(PageRanges::class.java))
        val pageable = KitePrintable(doc, format(400.0))
        assertEquals(2, pageable.numberOfPages)
        assertEquals(PageFormat.PORTRAIT, pageable.getPageFormat(0).orientation)
        assertEquals(PageFormat.LANDSCAPE, pageable.getPageFormat(1).orientation, "a wide page turns")
    }

    @Test
    fun a_job_prints_each_page_to_a_postscript_service() {
        val factory = StreamPrintServiceFactory.lookupStreamPrintServiceFactories(DocFlavor.SERVICE_FORMATTED.PAGEABLE, "application/postscript")
        assertTrue(factory.isNotEmpty(), "the JDK has a PostScript stream print service")
        val out = ByteArrayOutputStream()
        val job = PrinterJob.getPrinterJob()
        job.printService = factory[0].getPrintService(out)
        job.setPageable(KitePrintable(PdfDocument.open(fixture()), job.defaultPage()))
        job.print()
        val ps = out.toByteArray().decodeToString()
        assertTrue(ps.startsWith("%!PS"), ps.take(40))
        assertEquals(2, Regex("""(?m)^%%Page: """).findAll(ps).count(), "one PostScript page for each page")
    }

    /** The darkness of each device row under the middle of a page that draws [content], through graphics of [scale] pixels to the point. */
    private fun rows(content: String, scale: Double, draw: (PdfDocument, java.awt.Graphics2D) -> Unit): List<Int> {
        val side = (200 * scale).toInt()
        val image = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, side, side)
        g.scale(scale, scale)
        val pdf = io.github.yuroyami.kitepdf.writer.PdfBuilder().page(width = 200.0, height = 200.0) { raw(content) }.build()
        draw(PdfDocument.open(pdf), g)
        g.dispose()
        return (0 until side).map { 255 - (image.getRGB(side / 2, it) and 0xFF) }.filter { it > 0 }
    }

    /** A job on the JDK's PostScript stream service, and the bytes it writes. */
    private fun postScriptJob(out: ByteArrayOutputStream): PrinterJob = PrinterJob.getPrinterJob().apply {
        printService = StreamPrintServiceFactory
            .lookupStreamPrintServiceFactories(DocFlavor.SERVICE_FORMATTED.PAGEABLE, "application/postscript")[0].getPrintService(out)
    }

    private fun a4(content: String) =
        PdfDocument.open(PdfBuilder().page(width = 595.0, height = 842.0) { raw(content) }.build())

    /** The paper that the reader picks in the dialog is the one the pages are laid out for (#1334). */
    @Test
    fun a_job_prints_on_the_paper_that_its_attributes_name() {
        val out = ByteArrayOutputStream()
        val attributes = HashPrintRequestAttributeSet(MediaSizeName.ISO_A3)
        KitePrintable.print(a4("1 0 0 rg 0 0 595 842 re f\n"), postScriptJob(out), attributes, null)
        val ps = out.toByteArray().decodeToString()
        val sheet = assertNotNull(Regex("""/PageSize \[ *([\d.]+) +([\d.]+)""").find(ps), "a page size").destructured.toList().map { it.toDouble() }
        assertTrue(sheet[0] in 840.0..843.0 && sheet[1] in 1189.0..1192.0, "the paper is $sheet")
    }

    @Test
    fun a_page_fills_the_printable_area_of_the_attributes() {
        val job = postScriptJob(ByteArrayOutputStream())
        /** The box of the ink, in points, of an A4 page filled with black on the sheet of [attributes]. */
        fun ink(attributes: HashPrintRequestAttributeSet): List<Int> {
            val format = KitePrintable.pageFormatOf(job, attributes)
            val image = BufferedImage(format.width.toInt() + 1, format.height.toInt() + 1, BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, image.width, image.height)
            KitePrintable(a4("0 g 0 0 595 842 re f\n"), format).print(g, format, 0)
            g.dispose()
            val dark = (0 until image.width * image.height).filter { image.getRGB(it % image.width, it / image.width) and 0xFF < 128 }
            return listOf(dark.minOf { it % image.width }, dark.minOf { it / image.width }, dark.maxOf { it % image.width } + 1, dark.maxOf { it / image.width } + 1)
        }
        // 5 mm is 14.2 points, so the page has 566.9 points of the 595 that it is wide: a scale of 0.95.
        val narrow = ink(HashPrintRequestAttributeSet(MediaSizeName.ISO_A4).apply { add(MediaPrintableArea(5f, 5f, 200f, 287f, MediaPrintableArea.MM)) })
        assertTrue(narrow[0] in 13..15 && narrow[2] in 580..582 && narrow[2] - narrow[0] in 566..568, "margins of 5 mm: $narrow")
        // The service has margins of half an inch, where a default page has an inch on each side.
        val full = ink(HashPrintRequestAttributeSet(MediaSizeName.ISO_A3))
        assertTrue(full[2] - full[0] in 768..772 && full[3] - full[1] in 1087..1091, "A3 without a printable area: $full")
        assertTrue(KitePrintable.pageFormatOf(job, HashPrintRequestAttributeSet()).let { it.imageableWidth > 0.85 * it.width }, "no paper named")
    }

    /** A mesh takes its pixels from the printer, so its edge is as sharp as a path's (#1335). */
    @Test
    fun a_mesh_prints_at_the_resolution_of_the_printer() {
        val triangle = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 255.toByte(), 0, 0, 0, 0, 0, 0, 255.toByte(), 0, 0, 0)
        val hex = triangle.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } + ">"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /Shading << /S 5 0 R >> >> >>",
            stream("/S sh"),
            "<< /ShadingType 4 /ColorSpace /DeviceRGB /BitsPerCoordinate 8 /BitsPerComponent 8 /BitsPerFlag 8 " +
                "/Decode [0 200 0 200 0 1 0 1 0 1] /Filter /ASCIIHexDecode /Length ${hex.length} >>\nstream\n$hex\nendstream",
        )
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = objects.mapIndexed { i, body -> out.length.also { out.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 6\n0000000000 65535 f \n")
        for (o in offsets) out.append(o.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        val doc = PdfDocument.open(out.toString().encodeToByteArray())
        val side = 800
        val image = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, side, side)
        g.scale(4.0, 4.0)
        KitePrintable(doc, format(200.0)).print(g, format(200.0), 0)
        g.dispose()
        // The long edge runs down the diagonal, one pixel a row, not in steps of 4.
        val ends = (100 until 700).map { y -> (0 until side).last { x -> image.getRGB(x, y) and 0xFFFFFF != 0xFFFFFF } }
        assertTrue(ends.zipWithNext().all { (a, b) -> b - a in 0..2 } && ends.distinct().size > 300, "the edge moves by ${ends.zipWithNext().map { (a, b) -> b - a }.distinct()}")
    }

    /** The PostScript print of the JDK draws the page again for each translucent paint, with the images it has. */
    @Test
    fun a_page_that_draws_again_keeps_its_images() {
        val image = PdfImage.gray(ByteArray(200 * 200) { it.toByte() }, 200, 200)
        val doc = PdfDocument.open(
            PdfBuilder().page(width = 200.0, height = 200.0) { drawImage(image, 0.0, 0.0, 200.0, 200.0) }.page(width = 200.0, height = 200.0) { }.build(),
        )
        val printable = KitePrintable(doc, format(200.0))
        val g = BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB).createGraphics()
        repeat(2) {
            printable.print(g, format(200.0), 0)
            assertEquals(200L * 200 * 4, printable.bitmaps.heldBytes, "one bitmap after ${it + 1} draws")
        }
        printable.print(g, format(200.0), 1)
        assertEquals(0, printable.bitmaps.heldBytes, "the next page lets it go")
        g.dispose()
    }

    /** ISO 32000-1, 8.4.3.2: a line of width 0 is the thinnest the device draws, and the device is the printer (#1336). */
    @Test
    fun a_hairline_is_one_dot_of_the_printer() {
        for (dpi in listOf(300, 600)) {
            val hairline = rows("0 w 0 G 20 100.03 m 180 100.03 l S\n", dpi / 72.0) { doc, g -> KitePrintable(doc, format(200.0)).print(g, format(200.0), 0) }
            assertTrue(hairline.size in 1..2 && hairline.sum() in 200..300, "a width of 0 at $dpi dpi: $hairline")
            val thin = rows("0.05 w 0 G 20 100.03 m 180 100.03 l S\n", dpi / 72.0) { doc, g -> KitePrintable(doc, format(200.0)).print(g, format(200.0), 0) }
            assertTrue(thin.size in 1..2 && thin.sum() in 20..130, "a width of 0.05 at $dpi dpi: $thin")
        }
        // The canvas of a component on a 2x display.
        val screen = rows("0 w 0 G 20 100.25 m 180 100.25 l S\n", 2.0) { doc, g -> doc.pages[0].renderTo(AwtCanvas(g), doc.pages[0].displayToDeviceBase()) }
        assertTrue(screen.size in 1..2 && screen.sum() in 200..300, "at a scale of 2: $screen")
    }
}
