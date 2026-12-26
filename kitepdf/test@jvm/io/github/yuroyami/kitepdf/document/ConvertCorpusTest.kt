package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.difftest.EpubCheck
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.MuPdfOracle
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.XpsSchemas
import io.github.yuroyami.kitepdf.difftest.orOracle
import io.github.yuroyami.kitepdf.difftest.orSkip
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Real documents saved as another format (#1380): the pages look the same, the text is the same, the links lead
 * to the same pages, and the programs from outside take the files. The converted files go into the folder that
 * the environment variable `KITEPDF_CONVERT_OUT` names, for a look at them.
 */
class ConvertCorpusTest {

    /** Some pages of a document of the corpus. The dense lines of an engraving with transparency are sampled a little apart, so [slack] is more there. */
    private class Sample(val name: String, val folder: String, val pages: List<Int>, val slack: Double = 0.0)

    private val samples = listOf(
        Sample("public-joss-10604", "pdf", listOf(0, 1)),
        Sample("public-joss-ogre-relativity", "pdf", listOf(0, 2)),
        Sample("public-pdfa-actualtext-ocr", "pdf", listOf(0)),
        Sample("public-wikimedia-editing-arabic-wikipedia", "pdf", listOf(0, 4)),
        Sample("se-lewis-carroll-alices-adventures-in-wonderland", "epub", listOf(0, 3, 12), slack = 0.06),
        Sample("idpf-regime-anticancer-arabic", "epub", listOf(6)),
        Sample("idpf-cole-voyage-of-life", "epub", listOf(0, 1)),
        Sample("gutenberg-11-alice", "mobi", listOf(2, 8)),
    )

    private fun open(sample: Sample): KiteDocument {
        val suffix = if (sample.folder == "mobi") "mobi" else sample.folder
        val file = CorpusSelection.repoCorpus(sample.folder)?.let { File(it, "${sample.name}.$suffix") }?.takeIf { it.isFile }
        return KiteDoc.open(file.orSkip("${sample.name}.$suffix of the corpus").readBytes())
    }

    private fun keep(name: String, bytes: ByteArray): File {
        val folder = System.getenv("KITEPDF_CONVERT_OUT")?.let(::File)
        val file = if (folder != null) File(folder, name) else File.createTempFile("convert", name).apply { deleteOnExit() }
        return file.apply { writeBytes(bytes) }
    }

    /**
     * The letters without their order. A font of the Arabic PDF names its glyphs by their joined forms and
     * leaves the vowel signs to the tags of that PDF, so the forms are taken apart and the signs do not count.
     */
    private fun letters(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).filterNot { it.isWhitespace() || it == '\u00AD' || it.category == CharCategory.NON_SPACING_MARK }.toList().sorted().joinToString("")

    private fun compare(sample: Sample, to: KiteDocFormat, limit: Double): List<String> {
        val source = open(sample)
        val bytes = source.convertTo(to) { pages = sample.pages; if (source is EpubDocument) epub { fixedLayout = true } }
        keep("${sample.name}.${to.name.lowercase()}", bytes)
        val result = KiteDoc.open(bytes)
        val found = ArrayList<String>()
        if (result.pageCount != sample.pages.size) return listOf("${sample.name} has ${result.pageCount} pages")
        for ((at, index) in sample.pages.withIndex()) {
            val before = source.pages[index]
            val after = result.pages[at]
            val a = CanvasScenes.drawn(before, 1.5)
            val b = CanvasScenes.drawn(after, 1.5).let { if (it.width == a.width && it.height == a.height) it else cut(it, a.width, a.height) }
            val diff = ImageDiff.compare(b, a)
            System.getenv("KITEPDF_CONVERT_OUT")?.let { folder ->
                ImageIO.write(a, "png", File(folder, "${sample.name}-$index.png"))
                ImageIO.write(b, "png", File(folder, "${sample.name}-$index-${to.name.lowercase()}.png"))
                File(folder, "${sample.name}-$index.txt").writeText(before.extractText())
                File(folder, "${sample.name}-$index-${to.name.lowercase()}.txt").writeText(after.extractText())
            }
            if (diff.largestTileError > limit + sample.slack) found += "${sample.name} ${index}: a tile is off by ${diff.largestTileError}"
            val (one, other) = letters(before.extractText()) to letters(after.extractText())
            if (one != other) found += "${sample.name} $index: the text went from ${before.extractText().take(300)} to ${after.extractText().take(300)}"
        }
        return found
    }

    /** [image] on white in another size, because a page of a book has whole pixels. */
    private fun cut(image: BufferedImage, width: Int, height: Int): BufferedImage = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).also {
        val g = it.createGraphics()
        g.color = java.awt.Color.WHITE
        g.fillRect(0, 0, width, height)
        g.drawImage(image, 0, 0, null)
        g.dispose()
    }

    @Test
    fun pages_look_and_read_the_same_in_a_pdf() {
        assertEquals("", samples.filter { it.folder != "pdf" }.flatMap { compare(it, KiteDocFormat.Pdf, 0.02) }.joinToString("\n"))
    }

    @Test
    fun pages_look_and_read_the_same_in_an_xps() {
        XpsSchemas.require()
        assertEquals("", samples.flatMap { compare(it, KiteDocFormat.Xps, 0.03) }.joinToString("\n"))
        for (sample in samples) {
            val bytes = open(sample).convertTo(KiteDocFormat.Xps) { pages = sample.pages }
            assertEquals(emptyList(), XpsSchemas.findings(bytes), sample.name)
        }
    }

    @Test
    fun pages_look_and_read_the_same_in_a_book_of_pages() {
        assertEquals("", samples.flatMap { compare(it, KiteDocFormat.Epub, 0.03) }.joinToString("\n"))
    }

    @Test
    fun epubcheck_takes_every_book() {
        EpubCheck.require()
        for (sample in samples) for (images in listOf(false, true)) {
            val book = open(sample).convertTo(KiteDocFormat.Epub) { pages = sample.pages; epub { fixedLayout = true; asImages = images } }
            assertEquals(emptyList(), EpubCheck.findings(book), "${sample.name}, images $images")
        }
        val flowing = open(samples.last()).convertTo(KiteDocFormat.Epub)
        assertEquals(emptyList(), EpubCheck.findings(flowing))
    }

    @Test
    fun the_pdf_tools_take_a_whole_book_and_find_its_text() {
        val qpdf = Oracles.program("qpdf").orOracle("qpdf")
        val mutool = MuPdfOracle.binary.orOracle("mutool")
        val pdftotext = Oracles.program("pdftotext").orOracle("pdftotext")
        val book = open(samples[4]) as EpubDocument
        val sheet = KitePaperSize.A5
        val layout = EpubSettings(fontSize = 11.0, margin = 48.0)
        val file = keep("alice-a5.pdf", book.convertTo(KiteDocFormat.Pdf) { paperSize = sheet; bookLayout = layout; pageNumber = { index, _ -> "${index + 1}" } })
        val check = Oracles.run(qpdf.path, "--check", file.path)
        assertEquals(0, check.exitCode, check.text + check.errors)
        val shown = Oracles.run(mutool.path, "show", file.path, "outline")
        assertTrue("Down the Rabbit" in shown.text, shown.text.take(500))
        assertEquals("", shown.errors)
        val laidOut = book.withSettings(layout.copy(pageWidth = sheet.width, pageHeight = sheet.height, scrolled = false))
        val text = Oracles.run(pdftotext.path, "-enc", "UTF-8", file.path, "-").text.split('\u000C')
        assertEquals(laidOut.pageCount, text.size - 1)
        // Poppler leaves out the hyphen at the end of a line.
        fun plain(text: String) = letters(text).filterNot { it == '-' }
        for (index in 0 until laidOut.pageCount step 7) assertEquals(plain(laidOut.pages[index].extractText() + (index + 1)), plain(text[index]), "page $index")
        val doc = PdfDocument.open(file.readBytes())
        fun places(d: KiteDocument) = d.outline.flatMap { listOf(it) + it.children }.map { it.title to (it.pageIndex ?: it.target?.let { t -> d.pageIndexOf(d.locate(t)) }) }
        assertEquals(places(laidOut), places(doc))
        fun links(d: KiteDocument, i: Int) = d.pages[i].hyperlinks.map { l -> l.uri ?: (l.target ?: l.href?.let(d::bookmarkOf))?.let { t -> d.pageIndexOf(d.locate(t)) } }
        for (index in 0 until laidOut.pageCount) assertEquals(links(laidOut, index), links(doc, index), "page $index")
    }

    @Test
    fun the_recognized_text_of_a_scan_stays_and_is_not_seen() {
        val pdftotext = Oracles.program("pdftotext").orOracle("pdftotext")
        val scan = open(samples[2])
        val words = scan.pages[0].extractText()
        assertTrue(words.isNotBlank())
        val xps = KiteDoc.open(scan.convertTo(KiteDocFormat.Xps))
        val pdf = keep("scan.pdf", xps.convertTo(KiteDocFormat.Pdf))
        assertEquals(letters(words), letters(Oracles.run(pdftotext.path, "-enc", "UTF-8", pdf.path, "-").text.replace("\u000C", "")))
        val svg = scan.convertTo(KiteDocFormat.Svg)
        assertEquals(letters(words), letters(KiteDoc.open(svg).pages[0].extractText()))
    }

    @Test
    fun a_comic_has_one_image_for_each_page() {
        val python = Oracles.python("zipfile").orOracle("Python")
        val source = open(samples[1])
        val file = keep("ogre.cbz", source.convertTo(KiteDocFormat.Cbz) { pages = 0..2; images { height = 1000 } })
        val names = Oracles.run(python.path, "-I", "-c", "import sys,zipfile; z=zipfile.ZipFile(sys.argv[1]); print(z.testzip(), *z.namelist())", file.path).text.trim()
        assertTrue(names.startsWith("None 00001.") && names.endsWith("ComicInfo.xml"), names)
        val comic = CbzDocument.open(file.readBytes())
        assertEquals(3, comic.pageCount)
        for (page in comic.comicMetadata!!.pages) assertTrue((page.imageHeight!! - 1000) in -1..0, "${page.imageHeight}")
        val image = ImageIO.read(java.util.zip.ZipFile(file).use { it.getInputStream(it.entries().nextElement()).readBytes() }.inputStream())
        val drawn = CanvasScenes.drawn(source.pages[0], 1000 / source.pages[0].displayHeight)
        assertEquals(drawn.width.toDouble(), image.width.toDouble(), 1.0)
        assertEquals((drawn.height / 2.0).roundToInt().toDouble(), image.height / 2.0, 1.0)
    }
}
