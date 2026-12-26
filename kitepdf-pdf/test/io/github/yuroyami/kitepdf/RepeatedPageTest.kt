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

    /** A page object means its own place, whatever went before it. */
    @Test
    fun removing_several_places_of_one_page_keeps_the_right_one() {
        val doc = PdfDocument.open(
            TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /PageLabels << /Nums [0 << /P (l) /S /D >>] >> >>",
                    "<< /Type /Pages /Kids [3 0 R 5 0 R 3 0 R 7 0 R 3 0 R] /Count 5 >>",
                    page(4), text("A"), page(6), text("B"), page(8), text("C"),
                ),
            ),
        )
        fun after(vararg removed: Int, order: List<Int>? = null): List<String> {
            val editor = doc.edit()
            order?.let { places -> editor.setPageOrder(places.map { PdfReference(doc.pages[it].reference!!.objectNumber, 0) }) }
            for (i in removed) editor.removePage(doc.pages[i])
            return PdfDocument.open(editor.saveRewritten()).let { saved -> saved.pages.map { it.extractText().trim() + it.label } }
        }
        assertEquals(listOf("Bl2", "Cl4", "Al5"), after(0, 2))
        assertEquals(listOf("Bl2", "Cl4", "Al5"), after(2, 0))
        assertEquals(listOf("Al1", "Bl2", "Cl4"), after(4, 2))
        assertEquals(listOf("Bl2", "Al3", "Cl4"), after(0, 4))
        assertEquals(listOf("Bl2", "Cl4", "Al5"), after(0, 2, order = listOf(0, 1, 2, 3, 4)))
        assertEquals(listOf("Bl2", "Al3", "Cl4", "Al5"), after(0, 0), "a page that is gone takes no other place with it")
    }

    /** Pages that are no references have no number to count by, and one array of them can stand in many nodes. */
    @Test
    fun inline_pages_under_a_repeated_node_stay_bounded() {
        val inline = "<< /Type /Page /MediaBox [0 0 9 9] >> ".repeat(40)
        val catalog = "<< /Type /Catalog /Pages 2 0 R >>"
        for (pdf in listOf(
            TestPdf.build(listOf(catalog, "<< /Type /Pages /Kids [${"3 0 R ".repeat(50_000)}] /Count 1 >>", "<< /Type /Pages /Kids [$inline] /Count 40 >>")),
            // Nodes that are inline themselves and share the array, two for each level.
            TestPdf.build(listOf(catalog, "<< /Type /Pages /Kids 3 0 R /Count 1 >>") + (3..30).map { "[<< /Kids ${it + 1} 0 R >> << /Kids ${it + 1} 0 R >>]" } + "[$inline]"),
        )) {
            val pages = PdfDocument.open(pdf).pages.size
            assertTrue(pages in 40..60_000, "$pages pages")
        }
        val plain = TestPdf.build(listOf(catalog, "<< /Type /Pages /Kids [$inline] /Count 40 >>"))
        assertEquals(40, PdfDocument.open(plain).pages.size)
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
