package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfStructElement
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A structure tree that the reader gives back (ISO 32000-1, 14.7 and 14.8; #1112). */
class TaggedBuilderTest {

    private fun ContentStreamBuilder.line(y: Double, text: String) = text(StandardFont.Helvetica, 12.0, 20.0, y, text)

    private fun outline(element: PdfStructElement): String =
        element.type + if (element.children.isEmpty()) "" else element.children.joinToString(" ", "(", ")") { outline(it) }

    private val image = PdfImage.gray(byteArrayOf(0), 1, 1)

    @Test
    fun the_tags_the_words_and_the_language_read_back() {
        val bytes = PdfBuilder().language("en").setInfo(title = "Invoice").page {
            tagged(PdfTag.H1) { line(700.0, "Invoice 1042") }
            tagged(PdfTag.P, language = "de") { line(600.0, "Guten Tag") }
            tagged(PdfTag.Figure, alt = "A chart", attributes = PdfTagAttributes(bounds = KiteRectangle(20.0, 300.0, 120.0, 400.0))) {
                drawImage(image, 20.0, 300.0, 100.0, 100.0)
            }
            artifact { line(20.0, "1") }
        }.build()
        val document = PdfDocument.open(bytes)
        assertEquals("en", document.language)
        assertEquals(true, document.markInfo?.marked)
        val root = document.structureTree!!.single()
        assertEquals("Document(H1 P Figure)", outline(root))
        assertEquals("de", root.children[1].language)
        assertEquals("A chart", root.children[2].alt)
        assertEquals(KiteRectangle(20.0, 300.0, 120.0, 400.0), root.children[2].bbox)
        val order = document.pages[0].readingOrder()
        assertEquals(listOf(KiteRole.HEADING, KiteRole.TEXT, KiteRole.IMAGE), order.map { it.role })
        assertEquals(listOf("Invoice 1042", "Guten Tag", "A chart"), order.map { it.text }, "the page number is an artifact")
    }

    @Test
    fun a_table_nests_and_goes_on_over_a_page_break() {
        lateinit var table: PdfTaggedElement
        lateinit var cell: PdfTaggedElement
        fun ContentStreamBuilder.row(y: Double, tag: PdfTag, vararg texts: String) {
            tagged(PdfTag.TR) { for (text in texts) cell = tagged(tag) { setLineWidth(1.0); line(y, text) } }
        }
        val bytes = PdfBuilder()
            .page { table = tagged(PdfTag.Table) { row(700.0, PdfTag.TH, "Item", "Price"); row(680.0, PdfTag.TD, "Paper", "a long") } }
            .page { continued(cell) { line(700.0, "description") }; continued(table) { row(660.0, PdfTag.TD, "Ink", "9") } }
            .build(compress = false)
        val document = PdfDocument.open(bytes)
        assertEquals("Document(Table(TR(TH TH) TR(TD TD) TR(TD TD)))", outline(document.structureTree!!.single()))
        assertEquals(listOf("Item", "Price", "Paper", "a long"), document.pages[0].readingOrder().map { it.text })
        assertEquals(listOf("description", "Ink", "9"), document.pages[1].readingOrder().map { it.text })
        val text = bytes.decodeToString()
        assertEquals(2, Regex("/Scope */Column").findAll(text).count(), "a header cell says which cells it is for")
        assertFalse("/Table <</MCID" in text || "/TR <</MCID" in text, "a table holds cells and no content")
    }

    /** Lines of one paragraph are one sequence, however many text objects draw them. */
    @Test
    fun a_paragraph_of_many_lines_is_one_sequence() {
        val bytes = PdfBuilder().page { tagged(PdfTag.P) { fillGrayBox(); for (i in 0 until 5) line(700.0 - 14 * i, "line $i") } }.build(compress = false)
        val document = PdfDocument.open(bytes)
        assertEquals(1, document.structureTree!!.single().children.single().kids.size)
        assertEquals(1, Regex("BDC").findAll(document.pages[0].contentBytes.decodeToString()).count())
        assertTrue("line 0" in document.pages[0].readingOrder().single().text && "line 4" in document.pages[0].readingOrder().single().text)
    }

    /** A sequence lies in one text object or outside all of them (14.6.1), and an element inside another cuts the outer one in two. */
    @Test
    fun a_span_inside_a_paragraph_keeps_its_place() {
        val bytes = PdfBuilder().page {
            tagged(PdfTag.P) {
                fillGrayBox()
                beginText(); setFont(StandardFont.Helvetica, 12.0); moveText(20.0, 700.0)
                showText("one ")
                tagged(PdfTag.Span, actualText = "two") { showText("2") }
                showText(" three")
                endText()
            }
        }.build(compress = false)
        val document = PdfDocument.open(bytes)
        assertEquals("one two three", document.pages[0].readingOrder().single().text)
        val content = document.pages[0].contentBytes.decodeToString().lines().map { it.substringAfterLast(' ') }.filter { it in setOf("BT", "ET", "BDC", "EMC") }
        assertEquals("BDC EMC BT BDC EMC BDC EMC BDC EMC ET", content.joinToString(" "))
    }

    private fun ContentStreamBuilder.fillGrayBox() { setFillGray(0.9); rectangle(10.0, 690.0, 100.0, 20.0); fill(); setFillGray(0.0) }

    @Test
    fun a_link_joins_its_element() {
        val bytes = PdfBuilder().page {
            tagged(PdfTag.P) { tagged(PdfTag.Link, alt = "The site") { line(700.0, "example"); link(KiteRectangle(20.0, 695.0, 80.0, 715.0), "https://example.com") } }
        }.build()
        val document = PdfDocument.open(bytes)
        val annotation = document.pages[0].annotations.single()
        assertEquals("The site", annotation.contents)
        val key = (document.pages[0].dictionary.getArray("Annots", document)!!.single().resolve(document) as PdfDictionary).getInt("StructParent")!!
        val root = document.catalog.getDict("StructTreeRoot", document)!!
        val numbers = root.getDict("ParentTree", document)!!.getArray("Nums", document)!!
        val owner = numbers[numbers.indexOfFirst { it is PdfInt && it.value == key } + 1].resolve(document) as PdfDictionary
        assertEquals("Link", owner.getName("S"))
        assertTrue("OBJR" in owner["K"].toString())
    }

    /** Each note has an id of its own, in the element and in the name tree (PDF/UA-1, 7.9; ISO 32000-1, 14.7.2). */
    @Test
    fun a_note_has_an_id() {
        val document = PdfDocument.open(PdfBuilder().page { tagged(PdfTag.P) { line(700.0, "text"); for (i in 1..12) tagged(PdfTag.Note) { line(700.0 - 20 * i, "$i") } } }.build())
        val names = document.catalog.getDict("StructTreeRoot", document)!!.getDict("IDTree", document)!!.getArray("Names", document)!!
        val ids = names.filterIsInstance<PdfString>().map { it.asText() }
        assertEquals(12, ids.toSet().size)
        assertEquals(ids.sorted(), ids, "a name tree is sorted")
        for (i in 0 until 12) assertEquals(ids[i], ((names[2 * i + 1].resolve(document) as PdfDictionary)["ID"] as PdfString).asText())
    }

    @Test
    fun a_document_without_tags_is_written_as_before() {
        fun build(): ByteArray = PdfBuilder().page { line(700.0, "plain"); drawImage(image, 1.0, 1.0, 9.0, 9.0) }.build(compress = false)
        val text = build().decodeToString()
        assertContentEquals(build(), build())
        for (word in listOf("StructTreeRoot", "MarkInfo", "/Lang", "BDC", "StructParents")) assertFalse(word in text, word)
        assertNull(PdfDocument.open(build()).structureTree)
    }

    @Test
    fun tagged_content_makes_one_page_only() {
        val builder = PdfBuilder()
        val plain = builder.newPageContent().apply { line(700.0, "letterhead") }
        builder.addPage(content = plain).addPage(content = plain)
        val tagged = builder.newPageContent().apply { tagged(PdfTag.P) { line(700.0, "text") } }
        builder.addPage(content = tagged)
        assertFailsWith<IllegalArgumentException> { builder.addPage(content = tagged) }
        assertEquals(3, PdfDocument.open(builder.build()).pages.size)
    }

    @Test
    fun an_artifact_holds_no_element() {
        assertFailsWith<IllegalStateException> { PdfBuilder().page { artifact { tagged(PdfTag.P) { } } } }
    }
}
