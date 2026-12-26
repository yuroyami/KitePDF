package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.difftest.MuPdfOracle
import io.github.yuroyami.kitepdf.difftest.MutoolAcceptance
import io.github.yuroyami.kitepdf.difftest.PdfRenderOracle
import io.github.yuroyami.kitepdf.difftest.PdfiumOracle
import io.github.yuroyami.kitepdf.difftest.orOracle
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The corpus, saved as small as possible (#1445), with its JPEG images packed again (#1455) and with
 * Brotli (#1443). Every page draws the same pixels, here and in MuPDF and PDFium.
 */
class PackedSaveCorpusTest {

    private val smallest = PdfSaveOptions(PdfCompression.Flate, PdfJpegPacking.Progressive)

    private fun documents(): List<CorpusSelection.Document> =
        CorpusSelection.configuredDocuments("pdf").also { assumeTrue("no corpus/pdf here; run ./kotlin check corpus", it.isNotEmpty()) }

    private fun document(name: String): File = documents().firstOrNull { it.name == name }?.file.orOracle("corpus/pdf/$name.pdf")

    private fun raster(page: PdfPage): IntArray {
        val width = page.width.toInt().coerceIn(1, 1000)
        val height = page.height.toInt().coerceIn(1, 1000)
        val canvas = KiteRasterCanvas(width, height)
        canvas.clear(RgbColor.WHITE)
        page.renderTo(canvas, KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, height.toDouble()))
        val raster = canvas.toRaster()
        return IntArray(width * height) { raster[it % width, it / width] }
    }

    /** Draws every page of both files, and answers how many there are. */
    private fun assertSamePages(before: ByteArray, after: ByteArray, what: String): Int {
        val old = PdfDocument.open(before)
        val new = PdfDocument.open(after)
        assertEquals(old.pageCount, new.pageCount, what)
        for (i in 0 until old.pageCount) {
            // A page that does not draw fails the test, or two that fail alike would count as the same.
            assertContentEquals(raster(old.pages[i]), raster(new.pages[i]), "$what, page $i")
            assertEquals(old.pages[i].extractText(), new.pages[i].extractText(), "$what, page $i")
        }
        return old.pageCount
    }

    private fun <T> withFile(bytes: ByteArray, block: (File) -> T): T {
        val file = Files.createTempFile("kite-packed-", ".pdf").toFile()
        try {
            file.writeBytes(bytes)
            return block(file)
        } finally {
            file.delete()
        }
    }

    private fun assertSameIn(oracle: PdfRenderOracle, before: File, after: File, page: Int) {
        val old = assertIs<MuPdfOracle.RenderResult.Success>(oracle.renderDetailed(before, page, 72), "${before.name}, page $page").image
        val new = assertIs<MuPdfOracle.RenderResult.Success>(oracle.renderDetailed(after, page, 72), "${before.name} packed, page $page").image
        fun pixels(image: java.awt.image.BufferedImage) = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        assertContentEquals(pixels(old), pixels(new), "${before.name}, page $page in ${oracle.describe()}")
    }

    @Test
    fun the_smallest_save_makes_no_file_larger_and_changes_no_page() {
        var before = 0L
        var after = 0L
        var pages = 0
        for (document in documents()) {
            val file = document.file.readBytes()
            val doc = PdfDocument.open(file)
            val packed = doc.edit().saveRewritten(smallest)
            println("PackedSave: ${document.name}: ${file.size} -> ${packed.size}, plain ${PdfDocument.open(file).edit().saveRewritten().size}")
            assertTrue(packed.size <= file.size, "${document.name}: ${file.size} -> ${packed.size}")
            pages += assertSamePages(file, packed, document.name)
            before += file.size
            after += packed.size
        }
        println("PackedSave: ${documents().size} files with $pages pages, $before -> $after")
    }

    @Test
    fun mupdf_and_pdfium_draw_packed_photos_as_before() {
        val oracles = listOf(MuPdfOracle, PdfiumOracle).onEach { oracle -> oracle.takeIf { it.available }.orOracle(oracle.describe()) }
        var pages = 0
        val packedFiles = ArrayList<String>()
        for (document in documents()) {
            val doc = PdfDocument.open(document.file.readBytes())
            if (doc.pages.none { page -> page.images().any { it.encoded() != null } }) continue
            val plain = doc.edit().saveRewritten()
            for (packing in listOf(PdfJpegPacking.Baseline, PdfJpegPacking.Progressive)) {
                val packed = PdfDocument.open(document.file.readBytes()).edit().saveRewritten(PdfSaveOptions(jpegs = packing))
                assertTrue(packed.size <= plain.size, "${document.name}: ${plain.size} -> ${packed.size}")
                println("PackedSave: ${document.name}, $packing: ${plain.size} -> ${packed.size}, ${doc.pageCount} pages")
                // Equal in size only when no JPEG got smaller, and then every image has its old bytes.
                if (packed.size == plain.size) continue
                packedFiles += document.name
                withFile(packed) { after ->
                    for (oracle in oracles) for (page in 1..doc.pageCount) { assertSameIn(oracle, document.file, after, page); pages++ }
                }
            }
        }
        assertTrue(packedFiles.containsAll(PHOTOS), "$packedFiles")
        println("PackedSave: $pages pages of ${packedFiles.distinct().size} files with photos drawn alike by MuPDF and PDFium")
    }

    @Test
    fun a_file_with_brotli_streams_of_mupdf_reads_as_the_one_that_it_came_from() {
        val mutool = MuPdfOracle.binary.orOracle("mutool")
        for (name in BROTLI) {
            val original = document(name)
            val brotli = withFile(ByteArray(0)) { plain ->
                withFile(ByteArray(0)) { out ->
                    // -d takes the filters off, and -zz writes Brotli, for fonts with -f and images with -i. -Z packs object streams.
                    check(MutoolAcceptance.run(mutool, "clean", "-d", original.path, plain.path).exitCode == 0)
                    check(MutoolAcceptance.run(mutool, "clean", "-gg", "-zz", "-f", "-i", "-Z", plain.path, out.path).exitCode == 0)
                    out.readBytes()
                }
            }
            val text = brotli.toString(Charsets.ISO_8859_1)
            assertTrue("/FlateDecode" !in text, "$name still has Flate")
            for (kind in listOf("/Type/ObjStm", "/Type/XRef")) assertTrue(Regex("<<[^\n]*$kind[^\n]*/BrotliDecode").containsMatchIn(text), "$name: $kind")
            assertSamePages(original.readBytes(), brotli, "$name with Brotli")
        }
    }

    @Test
    fun mupdf_reads_the_brotli_files_of_kitepdf() {
        val mutool = MuPdfOracle.binary.orOracle("mutool")
        for (name in BROTLI) {
            val original = document(name)
            val file = original.readBytes()
            val brotli = PdfDocument.open(file).edit().saveRewritten(PdfSaveOptions(PdfCompression.Brotli))
            val flate = PdfDocument.open(file).edit().saveRewritten(PdfSaveOptions(PdfCompression.Flate))
            println("PackedSave: $name: ${file.size}, Flate ${flate.size}, Brotli ${brotli.size}")
            assertTrue(brotli.size < flate.size, "$name: Flate ${flate.size}, Brotli ${brotli.size}")
            assertSamePages(file, brotli, "$name with Brotli")
            withFile(brotli) { after ->
                // Loads and decodes every object, not only the ones of the page.
                MutoolAcceptance.assertAccepted(MutoolAcceptance.run(mutool, "show", "-o", "${after.path}.txt", after.path, "grep"), name)
                File("${after.path}.txt").delete()
                assertSameIn(MuPdfOracle, original, after, 1)
            }
        }
    }

    private companion object {
        /** Files whose JPEG images get smaller. */
        val PHOTOS = listOf("public-joss-10131", "public-verapdf-device-cmyk", "public-wikimedia-editing-arabic-wikipedia")

        /** Files with embedded fonts and images. */
        val BROTLI = listOf("public-joss-10104", "public-verapdf-subset-font", "public-pdfa-actualtext-ocr")
    }
}
