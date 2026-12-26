package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Whole documents in a new PDF, a file written page by page, and pages with units of their own (#1380). */
class PdfBuilderDocumentTest {

    private fun written(build: PdfBuilder.() -> Unit): ByteArray {
        val out = ByteArrayBuilder(1024)
        PdfBuilder.write({ bytes, offset, length -> out.append(bytes, offset, length) }, build)
        return out.toByteArray()
    }

    private fun source(): PdfDocument = PdfDocument.open(
        PdfBuilder()
            .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "One") }
            .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Two") }
            .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Three") }
            .link(KiteRectangle(72.0, 690.0, 200.0, 730.0), toPage = 2, top = 500.0, page = 1)
            .link(KiteRectangle(72.0, 590.0, 200.0, 630.0), toPage = 0, page = 1)
            .outline(listOf(PdfOutlineItem("Second", 1, 650.0), PdfOutlineItem("Third", 2)))
            .pageLabels(listOf(PdfPageLabel(0, PdfPageLabel.Style.LowercaseRoman), PdfPageLabel(2, PdfPageLabel.Style.Decimal, "A-", 5)))
            .setInfo(title = "Source", author = "Ada")
            .build(),
    )

    @Test
    fun a_document_brings_its_links_outline_labels_and_metadata() {
        for (bytes in listOf(PdfBuilder().addDocument(source()).build(), written { addDocument(source()) })) {
            val doc = PdfDocument.open(bytes)
            assertEquals(listOf("i", "ii", "A-5"), doc.pages.map { it.label })
            assertEquals(listOf<Int?>(2, 0), doc.pages[1].annotations.map { doc.resolveDestination(it.rawDestination)?.pageIndex })
            assertEquals(listOf("Second" to 1, "Third" to 2), doc.outline.map { it.title to it.pageIndex })
            assertEquals(142.0, doc.outline[0].targetY!!, 0.01)
            assertEquals("Source", doc.metadata.title)
            assertEquals(listOf("Ada"), doc.metadata.authors)
        }
    }

    @Test
    fun some_pages_after_others_keep_their_labels_and_drop_links_that_lead_out() {
        val doc = PdfDocument.open(PdfBuilder().page { }.addDocument(source(), pages = listOf(2, 1)).build())
        assertEquals(listOf("1", "A-5", "ii"), doc.pages.map { it.label })
        assertEquals(listOf<Int?>(1), doc.pages[2].annotations.map { doc.resolveDestination(it.rawDestination)?.pageIndex })
        assertEquals(listOf("Second" to 2, "Third" to 1), doc.outline.map { it.title to it.pageIndex })
    }

    @Test
    fun a_page_goes_out_before_the_next_one_is_drawn() {
        var length = 0
        val seen = ArrayList<Int>()
        val sink = KiteByteSink { _, _, n -> length += n }
        PdfBuilder.write(sink) {
            repeat(3) { page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Page $it") }; seen += length }
        }
        assertTrue(seen[0] > 0 && seen[1] > seen[0] && seen[2] > seen[1], "$seen")
    }

    @Test
    fun a_file_written_page_by_page_can_be_encrypted() {
        val bytes = written {
            encrypt("secret", random = Random(7))
            addDocument(source())
        }
        assertEquals("Two", PdfDocument.open(bytes, "secret").pages[1].extractText().trim())
        assertFailsWith<IllegalStateException> { written { page { }; encrypt("late", random = Random(7)) } }
        assertFailsWith<IllegalStateException> { written { page { }; xmpMetadata("<x/>") } }
    }

    @Test
    fun a_page_past_the_limit_of_pdf_gets_larger_units() {
        val bytes = PdfBuilder()
            .page(width = 300.0, height = 30_000.0) { text(StandardFont.Helvetica, 24.0, 72.0, 29_000.0, "Far up") }
            .page { }
            .link(KiteRectangle(72.0, 28_990.0, 200.0, 29_030.0), toPage = 0, top = 15_000.0, page = 0)
            .outline(listOf(PdfOutlineItem("Middle", 0, 15_000.0)))
            .build()
        val doc = PdfDocument.open(bytes)
        val page = doc.pages[0]
        assertEquals(3.0, page.userUnit)
        assertEquals(100.0, page.mediaBox.right, 1e-6)
        assertEquals(300.0, page.displayWidth, 1e-6)
        assertEquals(30_000.0, page.displayHeight, 1e-6)
        val line = page.textContent().blocks.single().lines.single()
        // Text lies in the display space of the page, which counts in points whatever the unit is.
        assertEquals(72.0, line.bounds.left, 1.5)
        assertEquals(1000.0, line.bounds.top, 24.0)
        assertEquals(24.0, page.annotations.single().rect.left, 1e-6)
        assertEquals(15_000.0, doc.outline.single().targetY!!, 0.01)
        assertEquals(1.0, doc.pages[1].userUnit)
        // The page of large units goes into another document at its size on paper.
        val again = PdfDocument.open(PdfBuilder().addDocument(doc).build())
        assertEquals(3.0, again.pages[0].userUnit)
        assertEquals(300.0, again.pages[0].displayWidth, 1e-6)
        assertContains(again.pages[0].extractText(), "Far up")
        assertEquals(15_000.0, again.outline.single().targetY!!, 0.01)
    }

    @Test
    fun a_page_is_fitted_on_a_sheet_with_its_links() {
        val doc = PdfDocument.open(PdfBuilder().addDocument(source()) { KitePaperSize(306.0, 500.0) }.build())
        assertEquals(306.0, doc.pages[1].displayWidth, 1e-6)
        val rect = doc.pages[1].annotations[0].rect
        assertEquals(36.0, rect.left, 0.01)
        assertEquals(52.0 + 345.0, rect.bottom, 0.01)
    }
}
