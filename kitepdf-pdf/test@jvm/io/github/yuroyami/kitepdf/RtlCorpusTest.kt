package io.github.yuroyami.kitepdf

import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Arabic Wikipedia booklet reads in logical order, as Poppler's pdftotext gives it (#913). */
class RtlCorpusTest {

    private fun booklet(): PdfDocument {
        val file = listOf("corpus/pdf/public-wikimedia-editing-arabic-wikipedia.pdf", "../corpus/pdf/public-wikimedia-editing-arabic-wikipedia.pdf").map(::File).firstOrNull { it.exists() }
        assumeTrue("the Arabic Wikipedia corpus PDF is not here; run ./kotlin check corpus", file != null)
        return PdfDocument.open(file!!.readBytes())
    }

    @Test
    fun theBookletTitleReadsInLogicalOrder() {
        val page = booklet().pages[1]
        val lines = page.structuredText.blocks.flatMap { it.lines }.map { it.text }
        // pdftotext -f 2 -l 2: "اسم الكتيب" ("booklet title") and "التحرير يف ويكيبيديا العربية".
        assertTrue(lines.any { "اسم الكتيب" in it }, lines.joinToString("\n"))
        val text = page.extractText()
        assertTrue("ويكيبيديا العربية" in text, text)
        assertTrue("اسم الكت" in text, text)
    }

    /**
     * LibreOffice gives each glyph of the cover an `/ActualText` of its own (#1394). The lines are
     * the words of pdftotext. The structured text puts a space beside a replacement that starts
     * with a mark, inside the two words of the fourth line, so the comparison leaves spaces out.
     */
    @Test
    fun the_cover_reads_in_logical_order_as_its_structured_text_does() {
        val page = booklet().pages[0]
        fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val lines = lines(page.extractText())
        assertEquals(
            listOf(
                "التحرير في ويكيبيديا العربية", "الجزء الأول: الأساسيات والمحرر المرئي", "إعداد",
                "عب\u0651\u064Eاد ديراني\u0651\u064Eة", "ساندرا هانبو", "ميشيل بكني", "٢٠٢٢",
            ),
            lines,
        )
        fun letters(lines: List<String>) = lines.map { it.replace(" ", "") }.sorted()
        assertEquals(letters(lines(page.textContent().plainText)), letters(lines))
    }
}
