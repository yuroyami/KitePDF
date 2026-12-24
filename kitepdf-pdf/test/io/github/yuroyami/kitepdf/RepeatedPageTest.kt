package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.parser.PdfReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** A page that the page tree names twice is two pages, and a loop still ends (ISO 32000-1, 7.7.3; #1159). */
class RepeatedPageTest {

    private fun page(content: Int) =
        "<< /Type /Page /Parent 2 0 R /Contents $content 0 R /MediaBox [0 0 200 200] /Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> >>"

    private fun text(s: String) = TestPdf.stream("BT /F1 12 Tf 20 100 Td ($s) Tj ET")

    private val repeated = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 5 0 R 3 0 R 7 0 R] /Count 4 >>",
            page(4), text("PAGE1"), page(6), text("PAGE2"), page(8), text("PAGE3"),
        ),
    )

    private fun texts(doc: PdfDocument) = doc.pages.map { it.extractText().trim() }

    @Test
    fun each_place_that_names_a_page_shows_it() {
        val doc = PdfDocument.open(repeated)
        assertEquals(4, doc.pageCount)
        assertEquals(listOf("PAGE1", "PAGE2", "PAGE1", "PAGE3"), texts(doc))
        assertEquals(4, doc.pageCount)
        assertEquals(listOf(0, 1, 2, 3), doc.pages.map { it.index })
        // A destination goes to the first place.
        val destination = io.github.yuroyami.kitepdf.core.parser.PdfArray(listOf(PdfReference(3, 0), io.github.yuroyami.kitepdf.core.parser.PdfName("Fit")))
        assertEquals(0, doc.resolveDestination(destination)?.pageIndex)
    }

    @Test
    fun removing_one_place_keeps_the_other() {
        val doc = PdfDocument.open(repeated)
        val second = doc.edit().apply { removePage(doc.pages[2]) }.saveIncremental()
        assertEquals(listOf("PAGE1", "PAGE2", "PAGE3"), texts(PdfDocument.open(second)))
        val first = doc.edit().apply { removePage(doc.pages[0]) }.saveRewritten()
        assertEquals(listOf("PAGE2", "PAGE1", "PAGE3"), texts(PdfDocument.open(first)))
    }

    @Test
    fun a_node_that_names_itself_or_its_parent_ends() {
        for (kids in listOf("[2 0 R 3 0 R]", "[5 0 R 3 0 R]")) {
            val pdf = TestPdf.build(
                listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids $kids /Count 1 >>", page(4), text("PAGE1"), "<< /Type /Pages /Kids [2 0 R 5 0 R] /Count 1 >>"),
            )
            assertEquals(listOf("PAGE1"), texts(PdfDocument.open(pdf)), kids)
        }
    }

    @Test
    fun nodes_that_each_name_the_next_one_twice_stay_bounded() {
        val levels = 40
        val nodes = (0 until levels).map { "<< /Type /Pages /Kids [${it + 3} 0 R ${it + 3} 0 R] /Count 1 >>" }
        val start = TimeSource.Monotonic.markNow()
        for (last in listOf(page(1), "<< /Type /Pages /Kids [] /Count 0 >>")) {
            val pages = PdfDocument.open(TestPdf.build(listOf("<< /Type /Catalog /Pages 2 0 R >>") + nodes + last)).pages.size
            assertTrue(pages <= 60_000, "$pages pages")
        }
        assertTrue(start.elapsedNow().inWholeSeconds < 20, "took ${start.elapsedNow()}")
    }
}
