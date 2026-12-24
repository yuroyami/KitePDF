package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import io.github.yuroyami.kitepdf.difftest.orSkip
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Real pages of all kinds, drawn into a new PDF and drawn again: the same picture and the same text (#1380). */
class PdfCanvasCorpusTest {

    /** What each page is here for. */
    private val pages = listOf(
        "kusamakura-embedded-vertical" to 3, // vertical Japanese
        "public-wikimedia-editing-arabic-wikipedia" to 14, // Arabic, soft masks with a matte
        "public-joss-10076" to 3, "public-joss-10115" to 5, "public-joss-10131" to 3, "public-joss-10142" to 3,
        "public-joss-10147" to 4, "public-joss-10245" to 3, "public-joss-10314" to 3, "public-joss-10329" to 2,
        "public-joss-10383" to 0, "public-joss-10383" to 4, "public-joss-10400" to 0, "public-joss-10812" to 4, // figures and photographs
        "public-joss-ogre-relativity" to 2, "public-joss-ryacas-algebra" to 1, // mathematics
        "public-pdfa-colorburn" to 0, // blend modes
        "public-pdfa-column-reading-order" to 0,
        "public-pdfa-default-rgb-inheritance" to 0, "public-pdfa-pdf20-black-point-compensation" to 0, // calibrated colour
        "public-pdfa-pdf20-page-output-intent" to 1, "public-verapdf-device-cmyk" to 0, // CMYK
        "public-pdfa-vertical-text" to 0, // vertical text in a font that the file does not carry
        "public-verapdf-subset-font" to 0, "public-verapdf-ua1-form" to 0, "kitepdf-jbig2-arithmetic-halftone" to 0,
    )

    /**
     * Pages whose text comes out in another order, because the structure tree orders the text of the
     * source, and a canvas is not given it (ISO 32000-1, 14.8.2.3). The letters are the same.
     */
    private val reordered = setOf("public-wikimedia-editing-arabic-wikipedia")

    /** The renderer turns the long vowel mark into the form of a dash for a column, so it comes back as a dash. */
    private fun text(page: KitePage) = page.textContent()?.plainText.orEmpty().filterNot(Char::isWhitespace).replace('\u30FC', '\u2014')

    @Test
    fun a_page_of_a_pdf_looks_and_reads_the_same_when_it_is_drawn_into_another() {
        val files = CorpusSelection.configuredDocuments("pdf").associate { it.name to it.file }
        val here = pages.filter { it.first in files }
        assumeTrue("the public corpus is not here; run ./kotlin check corpus", here.size >= 20)
        val failures = ArrayList<String>()
        for ((name, index) in here) {
            val page = PdfDocument.open(files.getValue(name).readBytes()).pages[index]
            val again = PdfDocument.open(PdfBuilder().addPage(page).build()).pages.single()
            val difference = ImageDiff.compare(CanvasScenes.drawn(again, 1.5), CanvasScenes.drawn(page, 1.5)).largestTileError
            if (difference > 0.01) failures += "$name $index: the worst tile is off by $difference"
            val (before, after) = text(page) to text(again)
            val same = if (name in reordered) before.toList().sorted() == after.toList().sorted() else before == after
            if (!same) failures += "$name $index: the text changed from\n$before\nto\n$after"
        }
        assertEquals("", failures.joinToString("\n"))
    }

    /** The page alone, as qpdf cuts it out of its file, against the page that a canvas wrote. */
    @Test
    fun a_page_of_text_is_not_larger_than_it_was() {
        val file = CorpusSelection.configuredDocuments("pdf").firstOrNull { it.name == "public-joss-10604" }?.file.orSkip("public-joss-10604.pdf")
        val qpdf = Oracles.program("qpdf").orOracle("qpdf")
        val alone = File.createTempFile("alone", ".pdf").apply { deleteOnExit() }
        Oracles.run(qpdf.path, file.path, "--pages", ".", "1", "--", alone.path)
        val drawn = PdfBuilder().addPage(PdfDocument.open(file.readBytes()).pages[0]).build()
        kotlin.test.assertTrue(drawn.size <= alone.length(), "${drawn.size} bytes, and ${alone.length()} before")
    }
}
