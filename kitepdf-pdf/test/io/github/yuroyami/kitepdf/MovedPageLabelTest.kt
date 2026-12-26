package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.writer.PdfEditor
import io.github.yuroyami.kitepdf.writer.PdfPageLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** A page keeps its label when the pages around it move (ISO 32000-1, 12.4.2; #1105). */
class MovedPageLabelTest {

    private fun document(labels: String, pages: Int = 3) = PdfDocument.open(
        TestPdf.build(
            listOf("<< /Type /Catalog /Pages 2 0 R $labels >>", "<< /Type /Pages /Kids [${(3 until 3 + pages).joinToString(" ") { "$it 0 R" }}] /Count $pages >>") +
                List(pages) { "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${100 + it} 200] >>" },
        ),
    )

    private val book = document("/PageLabels << /Nums [0 << /S /r >> 2 << /S /D >>] >>")

    /** The width of each page, which tells it apart, with its label. */
    private fun labels(doc: PdfDocument = book, edit: PdfEditor.() -> Unit): List<String> =
        PdfDocument.open(doc.edit().apply(edit).saveRewritten()).pages.map { "${it.mediaBox.width.toInt()}:${it.label}" }

    @Test
    fun a_page_keeps_its_label() {
        assertEquals(listOf("101:ii", "102:1"), labels { removePage(book.pages[0]) })
        assertEquals(listOf("102:1", "101:ii", "100:i"), labels { setPageOrder(book.pages.map { it.reference!! }.reversed()) })
        assertEquals(listOf("100:i", "102:1"), labels { removePage(book.pages[1]) })
        assertEquals(listOf("101:ii", "102:1", "100:i"), labels { removePage(book.pages[0]); insertPageAt(2, book.pages[0].reference!!) })
    }

    @Test
    fun a_page_of_another_document_brings_its_own_label_or_none() {
        val plain = document("", pages = 1)
        val named = document("/PageLabels << /Nums [0 << /S /A /P (App-) /St 3 >>] >>", pages = 1)
        assertEquals(listOf("100:", "100:i", "101:ii", "102:1"), labels { insertPageAt(0, graftPage(plain, 0)) })
        assertEquals(listOf("100:i", "101:ii", "102:1", "100:App-C"), labels { appendPage(named, 0) })
        assertEquals(listOf("100:i", "101:ii", "102:1", "100:App-C"), labels { mergeDocument(named) })
    }

    @Test
    fun labels_that_the_caller_sets_win_and_a_document_without_labels_gets_none() {
        assertEquals(listOf("101:p1", "102:p2"), labels { removePage(book.pages[0]); setPageLabels(listOf(PdfPageLabel(0, prefix = "p"))) })
        assertEquals(listOf("101:p2", "102:p3"), labels { setPageLabels(listOf(PdfPageLabel(0, prefix = "p"))); removePage(book.pages[0]) })
        val plain = document("")
        val saved = PdfDocument.open(plain.edit().apply { removePage(plain.pages[0]); mergeDocument(book) }.saveRewritten())
        assertFalse("PageLabels" in saved.catalog)
    }

    @Test
    fun ranges_that_count_on_join() {
        val saved = PdfDocument.open(book.edit().apply { setPageOrder(book.pages.map { it.reference!! }) }.saveRewritten())
        assertEquals(4, saved.catalog.getDict("PageLabels", saved)!!.getArray("Nums", saved)!!.size)
    }

    @Test
    fun a_page_in_two_places_leaves_the_label_of_the_other_place() {
        val twice = PdfDocument.open(
            TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /PageLabels << /Nums [0 << /S /r >> 2 << /S /D >>] >> >>", "<< /Type /Pages /Kids [3 0 R 4 0 R 3 0 R] /Count 3 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 200] >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 101 200] >>",
                ),
            ),
        )
        assertEquals(listOf("101:ii", "100:1"), labels(twice) { removePage(twice.pages[0]) })
        assertEquals(listOf("100:i", "101:ii"), labels(twice) { removePage(twice.pages[2]) })
        assertEquals(listOf("101:ii", "100:1", "100:i"), labels(twice) { removePage(twice.pages[0]); insertPageAt(2, twice.pages[0].reference!!) })
    }
}
