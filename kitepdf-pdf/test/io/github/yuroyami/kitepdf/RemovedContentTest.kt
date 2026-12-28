package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteSearchHit
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.writer.FlattenMode
import io.github.yuroyami.kitepdf.writer.PdfEditor
import io.github.yuroyami.kitepdf.writer.RedactImages
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What an editor takes out of a document is in no object of the file that it rewrites. */
@OptIn(KiteRawApi::class)
class RemovedContentTest {

    /** Every string and every decoded stream of [file], which holds no more objects than its catalog reaches. */
    private fun textOf(file: ByteArray): String {
        val doc = PdfDocument.open(file)
        val out = StringBuilder()
        val seen = HashSet<Long>()
        fun visit(o: PdfObject?) {
            when (o) {
                is PdfReference -> if (seen.add(o.objectNumber)) visit(o.resolve(doc))
                is PdfString -> out.append(o.bytes.decodeToString()).append('\n').append(o.asText()).append('\n')
                is PdfArray -> o.forEach(::visit)
                is PdfDictionary -> o.map.values.forEach(::visit)
                is PdfStream -> { visit(o.dict); out.append(FilterChain.decode(o).decodeToString()).append('\n') }
                else -> {}
            }
        }
        visit(doc.trailer)
        return out.toString() + file.decodeToString()
    }

    /** The first annotation of the first page. */
    private fun annotationRef(doc: PdfDocument): PdfReference =
        (doc.pages[0].reference!!.resolve(doc) as PdfDictionary).getArray("Annots", doc)!![0] as PdfReference

    private fun edited(file: ByteArray, edit: PdfEditor.(PdfDocument) -> Unit): ByteArray =
        PdfDocument.open(file).let { doc -> doc.edit().apply { edit(doc) }.saveRewritten() }

    /* ─── Annotations ─── */

    private fun comments() = TestPdf.onePage(
        "q Q",
        pageEntries = "/Annots [5 0 R 6 0 R 7 0 R 8 0 R 9 0 R]",
        catalogEntries = "/StructTreeRoot 10 0 R",
        extra = listOf(
            "<< /Type /Annot /Subtype /Highlight /Rect [10 10 50 20] /QuadPoints [10 20 50 20 10 10 50 10] /Contents (HLSECRET) /T (AUTHOR) /Popup 6 0 R >>",
            "<< /Type /Annot /Subtype /Popup /Rect [100 100 150 150] /Parent 5 0 R /Contents (POPUPTEXT) >>",
            "<< /Type /Annot /Subtype /Text /Rect [10 10 30 30] /Contents (REPLYTEXT) /IRT 5 0 R /RT /R >>",
            "<< /Type /Annot /Subtype /Text /Rect [10 10 30 30] /Contents (STATETEXT) /IRT 5 0 R /StateModel (Review) /State (Accepted) >>",
            "<< /Type /Annot /Subtype /Text /Rect [60 60 80 80] /Contents (OTHERTEXT) >>",
            "<< /Type /StructTreeRoot /K 11 0 R >>",
            "<< /Type /StructElem /S /Annot /P 10 0 R /Pg 3 0 R /K << /Type /OBJR /Obj 5 0 R >> >>",
        ),
    )

    @Test
    fun a_removed_comment_takes_its_popup_and_its_review_state_along() {
        val out = edited(comments()) { doc -> assertTrue(removeAnnotation(doc.pages[0], annotationRef(doc))) }
        val text = textOf(out)
        for (gone in listOf("HLSECRET", "AUTHOR", "POPUPTEXT", "STATETEXT", "/Popup")) assertFalse(gone in text, gone)
        val left = PdfDocument.open(out).pages[0].annotations
        assertEquals(listOf("REPLYTEXT", "OTHERTEXT"), left.map { it.contents })
        assertTrue(left.none { it.raw["IRT"] != null || it.raw["RT"] != null }, "a reply answers nothing any more")
    }

    private fun form(second: Boolean = false, xfa: Boolean = false) = TestPdf.onePage(
        "q Q",
        pageEntries = "/Annots [${if (second) "8 0 R 9 0 R" else "5 0 R"} 6 0 R]",
        catalogEntries = "/AcroForm << /Fields [5 0 R 6 0 R] /CO [5 0 R] /DA (/Helv 12 Tf 0 g) ${if (xfa) "/XFA [(datasets) 7 0 R]" else ""} >>",
        extra = listOf(
            if (second) "<< /FT /Tx /T (name) /V (FIELDSECRET) /Kids [8 0 R 9 0 R] >>"
            else "<< /Type /Annot /Subtype /Widget /FT /Tx /T (name) /V (FIELDSECRET) /Rect [20 100 120 120] /F 4 /P 3 0 R /AP << /N 10 0 R >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (other) /V (OTHERVALUE) /Rect [20 20 120 40] /F 4 /P 3 0 R >>",
            TestPdf.stream("<xfa:data><name>FIELDSECRET</name><other>OTHERVALUE</other></xfa:data>"),
            "<< /Type /Annot /Subtype /Widget /Parent 5 0 R /Rect [20 100 120 120] /F 4 /P 3 0 R >>",
            "<< /Type /Annot /Subtype /Widget /Parent 5 0 R /Rect [20 150 120 170] /F 4 /P 3 0 R >>",
            TestPdf.stream("0 g 0 0 5 5 re f", "/Type /XObject /Subtype /Form /BBox [0 0 100 20]"),
        ),
    )

    @Test
    fun a_removed_widget_takes_its_field_out_of_the_form() {
        val out = edited(form(xfa = true)) { doc -> assertTrue(removeAnnotation(doc.pages[0], doc.formField("name")!!.fieldReference!!)) }
        assertFalse("FIELDSECRET" in textOf(out))
        assertEquals(listOf("other"), PdfDocument.open(out).formFields.map { it.fullyQualifiedName })
    }

    @Test
    fun a_field_with_another_widget_keeps_its_value() {
        val out = edited(form(second = true)) { doc -> assertTrue(removeAnnotation(doc.pages[0], annotationRef(doc))) }
        val field = assertNotNull(PdfDocument.open(out).formField("name"))
        assertEquals("FIELDSECRET", field.value)
        assertEquals(listOf(150.0), field.widgets.map { it.rect!!.bottom })
    }

    /* ─── The second copy of a form's values ─── */

    @Test
    fun a_changed_form_loses_the_copy_of_its_values() {
        val file = form(xfa = true)
        val changes = mapOf<String, PdfEditor.(PdfDocument) -> Unit>(
            "redact" to { doc -> redactRegion(doc.pages[0], KiteRectangle(10.0, 90.0, 130.0, 130.0)) },
            "set" to { doc -> setTextFieldValue(doc.formField("name")!!, "NEW") },
            "flatten" to { flatten(FlattenMode.Print) },
        )
        for ((name, change) in changes) {
            val out = edited(file, change)
            assertFalse("FIELDSECRET" in textOf(out), name)
            assertEquals(false, PdfDocument.open(out).acroForm?.hasXfa ?: false, name)
        }
        assertEquals(listOf("other"), PdfDocument.open(edited(file, changes.getValue("redact"))).formFields.map { it.fullyQualifiedName })
        // Nothing of the form changed, so nothing of it goes.
        val kept = edited(file) { doc -> redactRegion(doc.pages[0], KiteRectangle(150.0, 180.0, 190.0, 190.0)) }
        assertTrue(PdfDocument.open(kept).acroForm!!.hasXfa)
    }

    /* ─── Images ─── */

    @Test
    fun a_blanked_image_keeps_only_what_draws_it() {
        for (onMask in listOf(false, true)) {
            val extra = "/Metadata 8 0 R /Alternates [<< /Image 7 0 R /DefaultForPrinting true >>] /PieceInfo << /X << /Private 9 0 R >> >>"
            fun image(entries: String, bytes: String) =
                TestPdf.stream(bytes, "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8 $entries")
            val file = TestPdf.onePage(
                "q 200 0 0 200 0 0 cm /Im Do Q",
                resources = "/XObject << /Im 5 0 R >>",
                extra = listOf(
                    image("/SMask 6 0 R /Decode [1 0] /OC 10 0 R ${if (onMask) "" else extra}", "ABCDEFGHIJKLMNOP"),
                    image(if (onMask) extra else "", "abcdefghijklmnop"),
                    image("", "ALTERNATEPICTURE"),
                    TestPdf.stream("XMPPACKET", "/Type /Metadata /Subtype /XML"),
                    TestPdf.stream("PRIVATEPICTURE"),
                    "<< /Type /OCG /Name (Layer) >>",
                ),
            )
            val out = edited(file) { doc -> redactRegion(doc.pages[0], KiteRectangle(0.0, 100.0, 200.0, 200.0), RedactImages.Pixels) }
            val text = textOf(out)
            for (gone in listOf("ABCD", "abcd", "ALTERNATE", "XMPPACKET", "PRIVATE")) assertFalse(gone in text, "$gone, on the mask $onMask")
            for (kept in listOf("IJKLMNOP", "ijklmnop", "Layer", "/Decode")) assertTrue(kept in text, "$kept, on the mask $onMask")
        }
    }

    /* ─── Search hits ─── */

    private val pages = listOf(
        "", "/Rotate 90", "/Rotate 180", "/Rotate 270", "/CropBox [30 40 580 780]", "/CropBox [30 40 580 780] /Rotate 90 /UserUnit 2",
    )

    private fun searched(entries: String) = TestPdf.onePage(
        "BT /F1 12 Tf 72 700 Td (Name:) Tj ET BT /F1 12 Tf 110 700 Td (SECRETNAME) Tj ET BT /F1 12 Tf 72 90 Td (Footer) Tj ET",
        resources = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>",
        pageEntries = entries, mediaBox = "0 0 612 792",
    )

    @Test
    fun a_search_hit_is_redacted_where_it_was_found() {
        for (entries in pages) {
            val out = edited(searched(entries)) { doc ->
                val hits = doc.pages[0].textContent().search("SECRETNAME")
                assertEquals(1, hits.size, entries)
                redactHits(doc.pages[0], hits)
            }
            assertFalse("SECRETNAME" in textOf(out), entries)
            val text = PdfDocument.open(out).pages[0].extractText()
            assertTrue("Name:" in text && "Footer" in text, "$entries: $text")
        }
    }

    @Test
    fun a_hit_of_another_page_is_left_out() {
        val out = edited(searched("")) { doc ->
            redactHits(doc.pages[0], doc.pages[0].textContent().search("SECRETNAME").map { KiteSearchHit(5, it.quads, it.text) })
        }
        assertTrue("SECRETNAME" in PdfDocument.open(out).pages[0].extractText())
    }

    @Test
    fun display_space_and_page_space_convert_both_ways() {
        val rect = KiteRectangle(110.0, 200.0, 194.0, 212.0)
        for (entries in pages) {
            val page = PdfDocument.open(searched(entries)).pages[0]
            val shown = page.pageToDisplay(rect)
            assertTrue(shown.left < shown.right && shown.bottom < shown.top, entries)
            val back = page.displayToPage(shown)
            for ((a, b) in listOf(rect.left to back.left, rect.bottom to back.bottom, rect.right to back.right, rect.top to back.top)) {
                assertTrue(abs(a - b) < 1e-6, "$entries: $rect and $back")
            }
        }
    }

    /* ─── Removed pages ─── */

    @Test
    fun a_removed_page_leaves_no_text_in_the_structure() {
        fun page(content: Int, key: Int) = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents $content 0 R /StructParents $key >>"
        val file = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /MarkInfo << /Marked true >> /StructTreeRoot 7 0 R >>",
                "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
                page(5, 0), page(6, 1),
                TestPdf.stream("/P << /MCID 0 >> BDC EMC"),
                TestPdf.stream("/P << /MCID 0 >> BDC EMC"),
                "<< /Type /StructTreeRoot /K 8 0 R /ParentTree << /Nums [0 [9 0 R] 1 [10 0 R]] >> >>",
                "<< /Type /StructElem /S /Document /P 7 0 R /K [9 0 R 10 0 R 11 0 R 12 0 R] /Alt (WHOLEALT) /ActualText (BOTHPAGES) >>",
                "<< /Type /StructElem /S /P /P 8 0 R /Pg 3 0 R /K 0 /Alt (ALTONE) /T (TITLEONE) >>",
                "<< /Type /StructElem /S /P /P 8 0 R /Pg 4 0 R /K 0 /Alt (ALTTWO) /T (TITLETWO) /E (LONGTWO) >>",
                "<< /Type /StructElem /S /Figure /P 8 0 R /K [<< /Type /MCR /Pg 4 0 R /MCID 1 >>] /ActualText (FIGURETWO) >>",
                "<< /Type /StructElem /S /P /P 8 0 R /K [<< /Type /MCR /Pg 3 0 R /MCID 1 >> << /Type /MCR /Pg 4 0 R /MCID 2 >>] /ActualText (SPLITTEXT) /Alt (SPLITALT) >>",
            ),
        )
        val doc = PdfDocument.open(file)
        val editor = doc.edit()
        val order = doc.pages.map { it.reference!! }
        editor.removePage(doc.pages[1])
        val rewrites = listOf(editor.saveRewritten(), editor.saveRewritten(true), editor.saveLinearized())
        for (out in rewrites) {
            val text = textOf(out)
            for (gone in listOf("BOTHPAGES", "ALTTWO", "TITLETWO", "LONGTWO", "FIGURETWO", "SPLITTEXT")) assertFalse(gone in text, gone)
            for (kept in listOf("WHOLEALT", "ALTONE", "TITLEONE", "SPLITALT")) assertTrue(kept in text, kept)
        }
        // The page comes back, and its text with it.
        editor.setPageOrder(order)
        assertTrue("ALTTWO" in textOf(editor.saveRewritten()))
    }
}
