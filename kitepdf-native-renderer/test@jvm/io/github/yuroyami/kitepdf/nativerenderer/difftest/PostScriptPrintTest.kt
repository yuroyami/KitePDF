package io.github.yuroyami.kitepdf.nativerenderer.difftest

import io.github.yuroyami.kitepdf.KitePDF
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.nativerenderer.AwtPdfRasterizer
import io.github.yuroyami.kitepdf.nativerenderer.KitePrintable
import java.awt.image.BufferedImage
import java.awt.print.PrinterJob
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.print.DocFlavor
import javax.print.StreamPrintServiceFactory
import javax.print.attribute.HashPrintRequestAttributeSet
import javax.print.attribute.standard.MediaPrintableArea
import javax.print.attribute.standard.MediaSizeName
import javax.print.attribute.standard.PageRanges
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/**
 * A document printed through a [PrinterJob] to PostScript, which Ghostscript draws, is the page that the
 * screen shows (#951). Skipped without `gs`.
 */
class PostScriptPrintTest {

    private fun ghostscript(): Boolean =
        runCatching { ProcessBuilder("gs", "--version").redirectErrorStream(true).start().run { inputStream.readBytes(); waitFor() } }.getOrNull() == 0

    /** Page one of [pdf], printed on A4 to its edges, as Ghostscript draws the sheet at 72 dpi. */
    private fun printed(pdf: File, dir: File): BufferedImage {
        val out = ByteArrayOutputStream()
        val job = PrinterJob.getPrinterJob()
        job.printService = StreamPrintServiceFactory
            .lookupStreamPrintServiceFactories(DocFlavor.SERVICE_FORMATTED.PAGEABLE, "application/postscript")[0].getPrintService(out)
        val attributes = HashPrintRequestAttributeSet(MediaSizeName.ISO_A4).apply {
            add(MediaPrintableArea(0f, 0f, 210f, 297f, MediaPrintableArea.MM))
            add(PageRanges(1))
        }
        KitePrintable.print(KitePDF.open(pdf.readBytes()), job, attributes, null)
        val ps = File(dir, "${pdf.nameWithoutExtension}.ps").apply { writeBytes(out.toByteArray()) }
        val png = File(dir, "${pdf.nameWithoutExtension}.png")
        val gs = ProcessBuilder(
            "gs", "-q", "-dSAFER", "-dBATCH", "-dNOPAUSE", "-sDEVICE=png16m", "-r72", "-dTextAlphaBits=4", "-dGraphicsAlphaBits=4",
            "-sOutputFile=${png.path}", ps.path,
        ).redirectErrorStream(true).start()
        val log = gs.inputStream.readBytes().decodeToString()
        assertTrue(gs.waitFor() == 0 && png.isFile, "gs: $log")
        return ImageIO.read(png)
    }

    @Test
    fun a_printed_page_is_the_page_on_screen() {
        assumeTrue("Ghostscript is not installed.", ghostscript())
        val corpus = Corpus.repoCorpus("pdf")
        assumeTrue("The PDF corpus is not here.", corpus != null)
        val dir = Files.createTempDirectory("kitepdf-print").toFile()
        try {
            // The four smallest: the JDK draws a page again for each gradient on it, so the larger ones take a minute.
            val scores = corpus!!.listFiles { f -> f.name.endsWith(".pdf") }.orEmpty().sortedBy { it.length() }.asSequence().mapNotNull { pdf ->
                val page = runCatching { KitePDF.open(pdf.readBytes()).pages[0] }.getOrNull() ?: return@mapNotNull null
                // An upright page that A4 holds at its own size, or nearly, so both sides draw at one scale.
                if (page.displayWidth !in 590.0..600.0 || page.displayHeight !in 836.0..846.0) return@mapNotNull null
                val screen = AwtPdfRasterizer.renderToImage(page, 1.0)
                val sheet = printed(pdf, dir)
                val w = minOf(screen.width, sheet.width)
                val h = minOf(screen.height, sheet.height)
                pdf.name to ImageDiff.compare(screen.getSubimage(0, 0, w, h), sheet.getSubimage(0, 0, w, h)).meanAbsError
            }.take(4).toList()
            assertTrue(scores.isNotEmpty(), "the corpus has an A4 document")
            println(scores.joinToString("\n") { (name, score) -> "print $name $score" })
            assertTrue(scores.all { it.second < 0.01 }, "$scores")
        } finally {
            dir.deleteRecursively()
        }
    }
}
