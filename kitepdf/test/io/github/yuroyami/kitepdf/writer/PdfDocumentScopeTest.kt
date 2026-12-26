package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfStructElement
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Documents that lay themselves out (#1028). */
class PdfDocumentScopeTest {

    private val lorem = "The quick brown fox jumps over the lazy dog and runs along the river until the evening. "

    private fun open(content: PdfDocumentScope.() -> Unit): PdfDocument = PdfDocument.open(pdfDocument(content = content))

    private fun lines(doc: PdfDocument, page: Int = 0) = doc.pages[page].textContent().blocks.flatMap { it.lines }

    private fun outline(element: PdfStructElement): String =
        element.type + if (element.children.isEmpty()) "" else element.children.joinToString(" ", "(", ")") { outline(it) }

    @Test
    fun text_wraps_inside_the_margins_and_goes_on_over_pages() {
        val text = lorem.repeat(120).trim()
        val doc = open { text(text) }
        assertTrue(doc.pages.size in 2..5, "${doc.pages.size} pages")
        for (page in doc.pages.indices) for (line in lines(doc, page)) {
            assertTrue(line.bounds.left >= 55.0 && line.bounds.right <= 595.28 - 55.0, "'${line.text}' from ${line.bounds.left} to ${line.bounds.right}")
            assertTrue(line.bounds.bottom >= 50.0 && line.bounds.top <= 841.89 - 50.0, "'${line.text}' from ${line.bounds.bottom} to ${line.bounds.top}")
        }
        assertEquals(text, doc.pages.indices.joinToString(" ") { p -> lines(doc, p).joinToString(" ") { it.text.trim() } }, "no word is lost")
        val paragraph = doc.structureTree!!.single().children.single()
        assertEquals(doc.pages.size, paragraph.kids.size, "one paragraph over all pages")
    }

    @Test
    fun a_row_puts_its_cells_side_by_side() {
        val doc = open {
            row {
                width(100.0) { text("fixed") }
                weight(1.0) { text("one") }
                weight(3.0) { text("three") }
            }
            text("below")
        }
        val at = doc.pages[0].structuredText.spans.associateBy { it.text.trim() }
        val shared = (595.28 - 112.0 - 100.0 - 24.0) / 4
        assertEquals(56.0, at.getValue("fixed").bounds.left, 1.0)
        assertEquals(56.0 + 112.0, at.getValue("one").bounds.left, 1.0)
        assertEquals(56.0 + 112.0 + shared + 12.0, at.getValue("three").bounds.left, 1.0)
        assertTrue(abs(at.getValue("one").bounds.bottom - at.getValue("three").bounds.bottom) < 0.1)
        assertTrue(at.getValue("below").bounds.top < at.getValue("one").bounds.bottom)
    }

    @Test
    fun a_table_repeats_its_header_and_keeps_its_structure() {
        val doc = open {
            table(2.0, 1.0) {
                align = listOf(TextAlign.Start, TextAlign.End)
                header("Item", "Price")
                for (i in 1..60) row("Thing $i", "$i.00")
            }
        }
        assertTrue(doc.pages.size > 1)
        for (page in doc.pages) assertTrue(page.extractText().trim().startsWith("Item"), page.extractText().take(40))
        val table = doc.structureTree!!.single().children.single()
        assertEquals("Table", table.type)
        assertEquals(61, table.children.size, "the repeated header is an artifact")
        assertEquals("TR(TH(P) TH(P))", outline(table.children[0]))
        assertEquals("TR(TD(P) TD(P))", outline(table.children[60]))
        val price = doc.pages[0].structuredText.spans.first { it.text.trim() == "7.00" }
        assertEquals(595.28 - 56.0 - 5.0, price.bounds.right, 1.0)
        assertFalse(doc.pages[1].readingOrder().any { "Item" in it.text })
    }

    @Test
    fun a_heading_stays_with_its_text_and_makes_a_bookmark() {
        val doc = open {
            heading(1, "Report")
            canvas(690.0, alt = null) { width, height -> setFillGray(0.9); rectangle(0.0, 0.0, width, height); fill() }
            heading(2, "Results")
            text(lorem.repeat(3))
        }
        assertEquals(2, doc.pages.size)
        assertFalse("Results" in doc.pages[0].extractText())
        assertEquals("Results", lines(doc, 1).first().text.trim())
        val report = doc.outline.single()
        assertEquals("Report", report.title)
        assertEquals(listOf("Results"), report.children.map { it.title })
    }

    @Test
    fun the_header_and_the_footer_know_the_pages() {
        val doc = open {
            header { _, _ -> text("Acme") }
            footer { page, pages -> text("Page $page of $pages", style.copy(align = TextAlign.Center)) }
            text("one"); pageBreak(); text("two"); pageBreak(); text("three")
        }
        assertEquals(3, doc.pages.size)
        for ((i, word) in listOf("one", "two", "three").withIndex()) {
            assertEquals(listOf("Acme", word, "Page ${i + 1} of 3"), lines(doc, i).map { it.text.trim() })
            assertEquals(listOf(word), doc.pages[i].readingOrder().map { it.text }, "a screen reader passes over the header and the footer")
        }
    }

    @Test
    fun lists_pictures_links_and_frames_have_their_place() {
        val doc = open {
            bulletList("first", "second")
            numberedList("alpha")
            image(PdfImage.gray(byteArrayOf(0, -1), 2, 1), alt = "Black and white", width = 100.0, align = TextAlign.Center)
            column(padding = 10.0, background = RgbColor.gray(0.9)) { text("framed", link = "https://example.com") }
            divider()
        }
        val root = doc.structureTree!!.single()
        assertEquals("Document(L(LI(Lbl LBody(P)) LI(Lbl LBody(P))) L(LI(Lbl LBody(P))) Figure P(Link))", outline(root))
        assertEquals(50.0, root.children[2].bbox!!.height, 0.01, "the height follows the picture")
        assertEquals("Black and white", doc.pages[0].readingOrder().single { it.role == KiteRole.IMAGE }.text)
        assertEquals("https://example.com", doc.pages[0].annotations.single().uri)
        assertEquals(66.0, lines(doc).single { it.text.trim() == "framed" }.bounds.left, 1.0)
    }

    @Test
    fun what_is_kept_together_moves_as_a_whole_and_what_is_too_high_still_shows() {
        val doc = open {
            text(lorem.repeat(40))
            keepTogether { for (i in 1..12) text("line $i") }
            canvas(5000.0, alt = "tall") { width, height -> rectangle(0.0, 0.0, width, height); fill() }
        }
        val pageOf = (1..12).map { i -> doc.pages.indices.single { p -> lines(doc, p).any { it.text.trim() == "line $i" } } }
        assertEquals(1, pageOf.toSet().size, "$pageOf")
        assertEquals("tall", doc.pages.last().readingOrder().last().text)
    }

    @Test
    fun a_heading_in_the_page_header_makes_no_bookmark() {
        val doc = open {
            header { _, _ -> heading(1, "Acme") }
            heading(1, "one"); pageBreak(); text("two")
        }
        assertEquals(listOf("one"), doc.outline.map { it.title })
    }

    @Test
    fun a_wide_number_of_a_list_stands_on_one_line() {
        val doc = open { list(null) { for (i in 1..100) item { text("item") } } }
        val read = doc.pages.indices.flatMap { p -> lines(doc, p) }
        val last = read.first { "100." in it.text }
        assertTrue("item" in last.text || read.any { it.text.trim() == "item" && abs(it.bounds.bottom - last.bounds.bottom) < 0.1 }, last.text)
        val left = doc.pages.flatMap { it.structuredText.spans }.filter { it.text.trim() == "item" }.map { it.bounds.left }
        assertTrue(left.size == 100 && left.max() - left.min() < 0.01 && left.first() > last.bounds.left + 20.0, "all items start at one place")
    }

    @Test
    fun cells_that_want_too_much_share_the_room() {
        val doc = open {
            row {
                cell { text("narrow") }
                cell { text(lorem.repeat(3).trim()) }
                cell { text(lorem.uppercase().repeat(3).trim()) }
                weight(1.0) { text("the rest of the row") }
            }
        }
        val spans = doc.pages[0].structuredText.spans.filter { it.text.isNotBlank() }
        assertTrue(spans.all { it.bounds.left >= 55.0 && it.bounds.right <= 595.28 - 55.0 }, spans.toString())
        assertEquals(1, spans.count { "narrow" in it.text })
        assertTrue(spans.any { "the rest of the row" in it.text }, "the cell with a weight keeps the room for its content")
    }

    @Test
    fun a_table_row_that_fits_the_next_page_is_not_split() {
        val doc = open {
            table(1.0) {
                for (i in 1..12) row { cell { for (k in 1..8) text("row $i line $k") } }
            }
        }
        assertTrue(doc.pages.size > 1)
        val pages = doc.pages.map { page -> Regex("row (\\d+) line").findAll(page.extractText()).map { it.groupValues[1] }.toSet() }
        assertEquals(12, pages.sumOf { it.size }, "no row stands on two pages: $pages")
    }

    @Test
    fun a_zero_width_space_ends_a_line_and_draws_nothing() {
        val doc = open { text("ab\u200Bcd " + "wide\u200B".repeat(60)) }
        val read = lines(doc).map { it.text.trim() }
        assertTrue(read.size > 1 && read.none { '?' in it }, "$read")
        assertTrue(read.dropLast(1).all { it.trimEnd('\u200B').endsWith("wide") }, "$read")
    }

    @Test
    fun a_wrong_size_is_refused() {
        assertFailsWith<IllegalArgumentException> { pdfDocument(margin = 400.0) { } }
        assertFailsWith<IllegalArgumentException> { open { heading(7, "x") } }
        assertFailsWith<IllegalArgumentException> { open { table(1.0) { row("a", "b") } } }
        assertEquals(1, open { }.pages.size)
    }
}
