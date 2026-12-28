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

    @Test
    fun a_mask_keeps_no_mask_of_its_own() {
        fun image(entries: String, bytes: String) =
            TestPdf.stream(bytes, "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8 $entries")
        val file = TestPdf.onePage(
            "q 200 0 0 200 0 0 cm /Im Do Q", resources = "/XObject << /Im 5 0 R >>", pageEntries = "/AF [8 0 R]",
            extra = listOf(
                image("/SMask 6 0 R", "ABCDEFGHIJKLMNOP"), image("/SMask 7 0 R", "abcdefghijklmnop"), image("", "NESTEDMASKNESTED"),
                "<< /Type /Filespec /F (SOURCE) >>",
            ),
        )
        val text = textOf(edited(file) { doc -> redactRegion(doc.pages[0], KiteRectangle(0.0, 100.0, 200.0, 200.0), RedactImages.Pixels) })
        for (gone in listOf("NESTED", "SOURCE")) assertFalse(gone in text, gone)
        assertTrue("ijklmnop" in text)
    }

    /** The three full rewrites of [editor]. */
    private fun rewritesOf(editor: PdfEditor): List<ByteArray> = listOf(editor.saveRewritten(), editor.saveRewritten(true), editor.saveLinearized())

    /** An element can name an image or a form as its content, apart from the page that draws it (ISO 32000-1, 14.7.4.3). */
    @Test
    fun the_structure_does_not_bring_back_a_redacted_image() {
        for (typed in listOf("/Type /OBJR", "")) for (images in RedactImages.entries) {
            val file = TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /StructTreeRoot 6 0 R >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /XObject << /Im 5 0 R /Fm 9 0 R /Other 12 0 R >> >> >>",
                    TestPdf.stream("q 100 0 0 100 0 0 cm /Im Do Q /Fm Do q 10 0 0 10 150 150 cm /Other Do Q"),
                    TestPdf.stream("ABCDEFGHIJKLMNOP", "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8 /StructParent 0"),
                    "<< /Type /StructTreeRoot /K 7 0 R /ParentTree << /Nums [0 8 0 R 1 [10 0 R] 2 13 0 R] >> >>",
                    "<< /Type /StructElem /S /Document /P 6 0 R /K [8 0 R 10 0 R 13 0 R << /S /Span /K 1 /Pg 3 0 R /Alt (INPLACE) >>] >>",
                    "<< /Type /StructElem /S /Figure /P 7 0 R /Pg 3 0 R /K << $typed /Obj 5 0 R >> /Alt (PORTRAIT) >>",
                    TestPdf.stream("/P << /MCID 0 >> BDC 0 0 50 50 re f EMC 160 10 20 20 re f", "/Type /XObject /Subtype /Form /BBox [0 0 200 200] /StructParents 1"),
                    "<< /Type /StructElem /S /P /P 7 0 R /Pg 3 0 R /K [<< /Type /MCR /Stm 9 0 R /MCID 0 >>] /ActualText (FORMWORDS) >>",
                    "null",
                    TestPdf.stream("QRSTUVWXYZQRSTUV", "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8 /StructParent 2"),
                    "<< /Type /StructElem /S /Figure /P 7 0 R /Pg 3 0 R /K << $typed /Obj 12 0 R >> /Alt (LANDSCAPE) >>",
                ),
            )
            val editor = PdfDocument.open(file).let { doc -> doc.edit().apply { redactRegion(doc.pages[0], KiteRectangle(0.0, 0.0, 100.0, 60.0), images) } }
            for (out in rewritesOf(editor)) {
                val text = textOf(out)
                for (gone in listOf("ABCDEFGH", "IJKLMNOP", "PORTRAIT", "FORMWORDS", "0 0 50 50")) assertFalse(gone in text, "$gone, $images $typed")
                for (kept in listOf("QRSTUVWXYZQRSTUV", "LANDSCAPE", "INPLACE")) assertTrue(kept in text, "$kept, $images $typed")
                assertEquals(images == RedactImages.Pixels, "ABCD" in text, "the part of the image outside the box, $images")
            }
        }
    }

    /** A title, a pronunciation, an associated file and some attributes repeat what an element shows (ISO 32000-2, 14.7.2 and 14.13). */
    @Test
    fun a_redacted_element_keeps_no_copy_of_its_content() {
        val file = TestPdf.onePage(
            "/Formula << /MCID 0 >> BDC BT /F1 12 Tf 20 100 Td (SECRETSUM) Tj ET EMC /P << /MCID 1 >> BDC BT /F1 12 Tf 20 20 Td (Other) Tj ET EMC",
            resources = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>", pageEntries = "/StructParents 0", catalogEntries = "/StructTreeRoot 5 0 R",
            extra = listOf(
                "<< /Type /StructTreeRoot /K [6 0 R 9 0 R] /ParentTree << /Nums [0 [6 0 R 9 0 R]] >> >>",
                "<< /Type /StructElem /S /Formula /P 5 0 R /Pg 3 0 R /K 0 /T (TITLESUM) /Phoneme (PHONEMESUM) /AF [7 0 R] /A [<< /O /Table /Summary (SUMMARYSUM) /RowSpan 2 >> 0] >>",
                "<< /Type /Filespec /F (sum.mml) /EF << /F 8 0 R >> >>",
                TestPdf.stream("MATHMLSUM", "/Type /EmbeddedFile"),
                "<< /Type /StructElem /S /P /P 5 0 R /Pg 3 0 R /K 1 /T (OTHERTITLE) >>",
            ),
        )
        for (byHit in listOf(false, true)) {
            val editor = PdfDocument.open(file).let { doc ->
                doc.edit().apply {
                    if (byHit) redactHits(doc.pages[0], doc.pages[0].textContent().search("SECRETSUM"))
                    else redactRegion(doc.pages[0], KiteRectangle(10.0, 90.0, 190.0, 120.0))
                }
            }
            for (out in rewritesOf(editor)) {
                val text = textOf(out)
                for (gone in listOf("SECRETSUM", "TITLESUM", "PHONEMESUM", "MATHMLSUM", "SUMMARYSUM")) assertFalse(gone in text, "$gone, by hit $byHit")
                assertTrue("OTHERTITLE" in text, "by hit $byHit")
                val doc = PdfDocument.open(out)
                val element = doc.trailer.getDict("Root", doc)!!.getDict("StructTreeRoot", doc)!!.getArray("K", doc)!![0].resolve(doc) as PdfDictionary
                assertEquals("Formula", element.getName("S"))
                assertEquals(listOf("O", "RowSpan"), (element.getArray("A", doc)!![0].resolve(doc) as PdfDictionary).map.keys.sorted())
            }
        }
    }

    @Test
    fun an_image_on_two_pages_loses_the_text_of_the_redacted_one() {
        val image = TestPdf.stream("ABCDEFGHIJKLMNOP", "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8")
        fun page() = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 5 0 R /Resources << /XObject << /Im 6 0 R >> >> >>"
        fun figure(page: Int, alt: String) = "<< /Type /StructElem /S /Figure /P 7 0 R /Pg $page 0 R /K << /Type /OBJR /Obj 6 0 R >> /Alt ($alt) >>"
        val file = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /StructTreeRoot 7 0 R >>", "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>", page(), page(),
                TestPdf.stream("q 200 0 0 200 0 0 cm /Im Do Q"), image, "<< /Type /StructTreeRoot /K [8 0 R 9 0 R] >>", figure(3, "FIRSTALT"), figure(4, "SECONDALT"),
            ),
        )
        for (images in RedactImages.entries) {
            val out = edited(file) { doc ->
                redactRegion(doc.pages[0], KiteRectangle(0.0, 0.0, 200.0, 60.0), images)
                redactRegion(doc.pages[0], KiteRectangle(0.0, 100.0, 60.0, 160.0), images)
            }
            val text = textOf(out)
            assertFalse("FIRSTALT" in text, "$images")
            assertTrue("SECONDALT" in text, "$images")
            // The element of the page whose image was blanked twice names the copy that the page draws.
            if (images == RedactImages.Pixels) {
                val doc = PdfDocument.open(out)
                val tree = (doc.trailer.getDict("Root", doc)!!).getDict("StructTreeRoot", doc)!!
                val first = tree.getArray("K", doc)!![0].resolve(doc) as PdfDictionary
                val drawn = (doc.pages[0].reference!!.resolve(doc) as PdfDictionary).getDict("Resources", doc)!!.getDict("XObject", doc)!!.map.values.single()
                val kid = first["K"]!!.resolve(doc).let { if (it is PdfArray) it[0].resolve(doc) else it } as PdfDictionary
                assertEquals(drawn, kid["Obj"])
            }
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

    /** The box of a line takes in the reach of its font, and so a part of the lines above and below it. */
    @Test
    fun the_lines_next_to_a_hit_stay() {
        for (rotate in listOf("", "/Rotate 90")) for (leading in listOf(12, 14)) for (inForm in listOf(false, true)) {
            val lines = "BT /F1 12 Tf $leading TL 72 700 Td (before gpqy) Tj T* (SECRETNAME) Tj T* (behind bdlT) Tj ET"
            val font = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"
            val file = TestPdf.onePage(
                if (inForm) "/Fm Do" else lines, resources = if (inForm) "/XObject << /Fm 5 0 R >>" else font,
                pageEntries = rotate, mediaBox = "0 0 612 792",
                extra = listOf(TestPdf.stream(lines, "/Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << $font >>")),
            )
            val out = edited(file) { doc -> redactHits(doc.pages[0], doc.pages[0].textContent().search("SECRETNAME")) }
            val text = textOf(out)
            assertFalse("SECRETNAME" in text)
            for (kept in listOf("before gpqy", "behind bdlT")) assertTrue(kept in text, "$kept, leading $leading, form $inForm $rotate")
        }
    }

    /** The text reader gives a line the box of a usual font, whatever box the font of the line claims. */
    @Test
    fun a_hit_goes_whatever_box_its_font_claims() {
        fun plain(box: String) = "<< /Type /Font /Subtype /Type1 /BaseFont /Odd /FirstChar 32 /LastChar 126 /Widths [${"500 ".repeat(95)}] " +
            "/FontDescriptor << /Type /FontDescriptor /FontName /Odd /Flags 32 /FontBBox [$box] /Ascent 800 /Descent -200 /ItalicAngle 0 /CapHeight 700 /StemV 80 >> >>"
        fun type3(matrix: String, box: String, width: String) = "<< /Type /Font /Subtype /Type3 /FontMatrix [$matrix] /FontBBox [$box] /CharProcs << /a 5 0 R >> " +
            "/Encoding << /Type /Encoding /Differences [${(32..126).joinToString(" ") { "$it /a" }}] >> /FirstChar 32 /LastChar 126 /Widths [${"$width ".repeat(95)}] /ToUnicode 6 0 R >>"
        val cases = listOf("0 -200 1000 3200", "0 -200 1000 10000", "-24 -2960 1454 772", "0 -4000 1000 900").map { plain(it) to "/F1 12 Tf 14 TL 72 700 Td" } + listOf(
            type3("1 0 0 1 0 0", "0 -10 34 40", "25") to "/F1 1 Tf 60 TL 0.24 0 0 0.24 72 700 Tm",
            type3("1 0 0 -1 0 0", "0 -10 34 40", "25") to "/F1 1 Tf 60 TL 0.24 0 0 0.24 72 700 Tm",
            type3("0.01 0 0 0.01 0 0", "0 -200 1000 900", "60") to "/F1 1.2 Tf 2 TL 10 0 0 10 72 700 Tm",
        )
        for ((font, state) in cases) {
            val file = TestPdf.onePage(
                "BT $state (above) Tj T* (SECRET) Tj T* (below) Tj ET", resources = "/Font << /F1 $font >>", mediaBox = "0 0 612 792",
                extra = listOf(
                    TestPdf.stream("25 0 0 0 20 20 d1 0 0 20 20 re f"),
                    TestPdf.stream("begincmap 1 begincodespacerange <00> <FF> endcodespacerange 1 beginbfrange <20> <7E> <0020> endbfrange endcmap"),
                ),
            )
            val out = edited(file) { doc ->
                val hits = doc.pages[0].textContent().search("SECRET")
                assertEquals(1, hits.size, "$font $state")
                redactHits(doc.pages[0], hits)
            }
            assertFalse("SECRET" in PdfDocument.open(out).pages[0].extractText(), "$font $state")
        }
    }

    /** A search for each of several words takes the line of the words, however many calls it needs, and none around it. */
    @Test
    fun a_second_word_of_a_line_takes_no_line_around_it() {
        val fonts = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"
        for (leading in listOf("11", "12", "13", "13.8")) for (inForm in listOf(false, true)) {
            val text = "BT /F1 12 Tf $leading TL 72 700 Td (Line above it) Tj T* (Name John Doe) Tj T* (Line below it) Tj ET"
            val file = TestPdf.onePage(
                if (inForm) "/Fm Do" else text,
                resources = if (inForm) "$fonts /XObject << /Fm 5 0 R >>" else fonts,
                mediaBox = "0 0 612 792",
                extra = if (inForm) listOf(TestPdf.stream(text, "/Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << $fonts >>")) else emptyList(),
            )
            val out = edited(file) { doc ->
                for (word in listOf("John", "Doe", "Name")) redactHits(doc.pages[0], doc.pages[0].textContent().search(word))
            }
            val left = PdfDocument.open(out).pages[0].extractText()
            assertTrue("above" in left && "below" in left, "leading $leading, in a form $inForm: $left")
            assertFalse("John" in left || "Doe" in left, "leading $leading, in a form $inForm: $left")
        }
    }

    /** A cropped figure draws text outside the box of its form, which no page shows but a text reader finds. */
    @Test
    fun text_outside_the_box_of_a_form_goes() {
        val fonts = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >>"
        val form = "/Type /XObject /Subtype /Form /BBox [0 100 200 200]"
        val figure = "BT /F1 12 Tf 20 170 Td (Figure title) Tj ET BT /F1 12 Tf 20 50 Td (John Doe) Tj ET"
        for (nested in listOf(false, true)) for (byHit in listOf(true, false)) {
            val file = TestPdf.onePage(
                "q 1 0 0 1 100 400 cm /Fm Do Q q 1 0 0 1 300 200 cm /Fm Do Q", resources = "$fonts /XObject << /Fm 5 0 R >>", mediaBox = "0 0 612 792",
                extra = listOf(
                    if (nested) TestPdf.stream("/In Do", "$form /Resources << /XObject << /In 6 0 R >> >>") else TestPdf.stream(figure, "$form /Resources << $fonts >>"),
                    TestPdf.stream(figure, "$form /Resources << $fonts >>"),
                ),
            )
            val out = edited(file) { doc ->
                val hit = doc.pages[0].textContent().search("John").first { it.quads.first().left < 200 }
                if (byHit) redactHits(doc.pages[0], listOf(hit)) else redactRegions(doc.pages[0], hit.quads.map(doc.pages[0]::displayToPage))
            }
            val left = PdfDocument.open(out).pages[0].extractText()
            assertEquals(1, Regex("John Doe").findAll(left).count(), "nested $nested, by hit $byHit: $left")
            assertEquals(2, Regex("Figure title").findAll(left).count(), "nested $nested, by hit $byHit: $left")
        }
    }

    /** Mirrored text whose lines run up the page, a little off a quarter turn, keeps its lines apart. */
    @Test
    fun a_hit_in_mirrored_and_turned_text_goes() {
        val names = listOf("above", "alpha SECRET omega", "gamma line four", "delta line five", "kappa line six", "sigma line seven")
        val down = "<< /Type /Font /Subtype /Type0 /BaseFont /V /Encoding /Identity-V /ToUnicode 5 0 R /DescendantFonts " +
            "[<< /Type /Font /Subtype /CIDFontType2 /BaseFont /V /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /DW 1000 >>] >>"
        val map = TestPdf.stream("begincmap 1 begincodespacerange <0000> <FFFF> endcodespacerange 1 beginbfrange <0000> <00FF> <0000> endbfrange endcmap")
        fun hex(t: String) = t.map { it.code.toString(16).padStart(4, '0') }.joinToString("", "<", ">")
        val streams = listOf("-0.0349 0.9994 0.9994 0.0349", "0.1736 0.9848 0.9848 -0.1736", "0 1 1 0").map { m ->
            "BT /F1 10 Tf $m 300 400 Tm " + names.joinToString(" 0 -12 Td ") { "($it) Tj" } + " ET"
        } + ("BT /F2 10 Tf 0.9994 0.0349 0.0349 -0.9994 300 400 Tm " + names.joinToString(" -12 0 Td ") { "${hex(it)} Tj" } + " ET")
        for (stream in streams) {
            val file = TestPdf.onePage(
                stream, resources = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> /F2 $down >>", mediaBox = "0 0 612 792", extra = listOf(map),
            )
            val out = edited(file) { doc ->
                val hits = doc.pages[0].textContent().search("SECRET")
                assertEquals(1, hits.size, stream)
                redactHits(doc.pages[0], hits)
            }
            val left = PdfDocument.open(out).pages[0].extractText()
            assertFalse("SECRET" in left, "$stream: $left")
            assertTrue("sigma" in left && "delta" in left, "$stream: $left")
        }
    }

    /** Text at any angle, skewed, mirrored, raised, in a form, and with a negative size: a hit never stays. */
    @Test
    fun a_hit_goes_however_its_line_is_placed() {
        val r = kotlin.random.Random(7)
        val down = "<< /Type /Font /Subtype /Type0 /BaseFont /V /Encoding /Identity-V /ToUnicode 5 0 R /DescendantFonts " +
            "[<< /Type /Font /Subtype /CIDFontType2 /BaseFont /V /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /DW 1000 >>] >>"
        val map = TestPdf.stream("begincmap 1 begincodespacerange <0000> <FFFF> endcodespacerange 1 beginbfrange <0000> <00FF> <0000> endbfrange endcmap")
        val fonts = "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> /F2 $down >>"
        fun n(v: Double) = (kotlin.math.round(v * 10000) / 10000).toString()
        var found = 0
        // The last ones are mirrored text turned by a quarter, whose box has no thickness, with lines closer and closer.
        repeat(1520) { k ->
            val fixed = k >= 1499
            val angle = if (fixed) 90.0 else if (r.nextInt(3) == 0) r.nextInt(4) * 90.0 else r.nextDouble() * 360
            val c = kotlin.math.cos(angle * kotlin.math.PI / 180); val s = kotlin.math.sin(angle * kotlin.math.PI / 180)
            val skew = if (!fixed && r.nextInt(3) == 0) (r.nextDouble() - .5) * 4 else 0.0
            fun stretch() = if (!fixed && r.nextInt(4) == 0) .2 + r.nextDouble() * 3 else 1.0
            val sx = stretch(); val sy = stretch() * if (fixed || r.nextInt(5) == 0) -1 else 1
            val matrix = listOf(c * sx, s * sx, (c * skew - s) * sy, (s * skew + c) * sy).joinToString(" ", transform = ::n)
            val vertical = !fixed && r.nextInt(5) == 0
            val size = if (fixed) 12 else (4 + r.nextInt(20)) * if (r.nextInt(5) == 0) -1 else 1
            val lead = n(abs(size) * if (fixed) 2.03 - (k - 1499) * 0.09 else 1.1 + r.nextDouble())
            val step = if (vertical) "-$lead 0 Td" else "0 -$lead Td"
            fun str(t: String) = if (vertical) t.map { it.code.toString(16).padStart(4, '0') }.joinToString("", "<", ">") else "($t)"
            val rise = if (!fixed && r.nextInt(4) == 0) r.nextInt(12) - 6 else 0
            val text = "BT /${if (vertical) "F2" else "F1"} $size Tf ${if (!fixed && r.nextInt(4) == 0) 40 + r.nextInt(150) else 100} Tz $rise Ts $matrix 300 400 Tm " +
                "${str("above")} Tj $step ${str("alpha SECRET omega")} Tj $step ${str("below")} Tj ET"
            val form = !fixed && r.nextInt(3) == 0
            val file = TestPdf.onePage(
                if (form) "q 0.8 0.3 -0.3 0.8 40 20 cm /Fm Do Q" else text, resources = "$fonts /XObject << /Fm 6 0 R >>", mediaBox = "0 0 612 792",
                pageEntries = if (r.nextInt(3) == 0) "/Rotate ${90 * r.nextInt(4)}" else "",
                extra = listOf(map, TestPdf.stream(if (form) text else "", "/Type /XObject /Subtype /Form /BBox [-900 -900 1800 1800] /Matrix [0.9 0 0.1 1 5 5] /Resources << $fonts >>")),
            )
            val out = edited(file) { doc ->
                val hits = doc.pages[0].textContent().search("SECRET")
                found += hits.size
                // What went before of the lines next to it takes nothing from a hit.
                if (fixed || k % 2 == 0) for (word in listOf("above", "below")) redactHits(doc.pages[0], doc.pages[0].textContent().search(word))
                redactHits(doc.pages[0], hits)
                if (hits.isEmpty()) redactRegion(doc.pages[0], KiteRectangle(-9000.0, -9000.0, 9000.0, 9000.0))
            }
            assertFalse("SECRET" in PdfDocument.open(out).pages[0].extractText(), "$k: $text")
        }
        assertTrue(found > 1300, "$found hits")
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

    /** A link, a comment, a field and a picture that only a removed page shows go with it, tagged or not. */
    @Test
    fun a_removed_page_takes_what_it_shows_along() {
        for (tagged in listOf(true, false)) {
            fun page(content: Int, annots: String, image: String = "") =
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents $content 0 R /Annots [$annots] /Resources << /XObject << $image >> >> >>"
            val file = TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [8 0 R 9 0 R] >> ${if (tagged) "/StructTreeRoot 13 0 R" else ""} >>",
                    "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
                    page(5, "9 0 R"), page(6, "7 0 R 8 0 R 10 0 R", "/Im 11 0 R /Fm 12 0 R"),
                    TestPdf.stream("q Q"), TestPdf.stream("/Im Do /Fm Do"),
                    "<< /Type /Annot /Subtype /Link /Rect [0 0 9 9] /A << /S /URI /URI (LINKTWO) >> /StructParent 0 >>",
                    "<< /Type /Annot /Subtype /Widget /FT /Ch /T (two) /V (VTWO) /Opt [(VTWO) (OPTTWO)] /MK << /CA (CAPTWO) >> /AA << /K << /S /JavaScript /JS (JSTWO) >> >> /Rect [0 0 90 20] >>",
                    "<< /Type /Annot /Subtype /Widget /FT /Ch /T (one) /V (VONE) /Opt [(VONE) (OPTONE)] /Rect [0 0 90 20] >>",
                    "<< /Type /Annot /Subtype /Text /Rect [0 0 9 9] /Contents (NOTETWO) >>",
                    TestPdf.stream("IMAGEBYTES", "/Type /XObject /Subtype /Image /Width 1 /Height 1 /ColorSpace /DeviceGray /BitsPerComponent 8"),
                    TestPdf.stream("0 0 77 77 re f", "/Type /XObject /Subtype /Form /BBox [0 0 99 99] /StructParents 1"),
                    "<< /Type /StructTreeRoot /K [14 0 R 15 0 R] /ParentTree << /Kids [<< /Nums [0 14 0 R 1 [16 0 R]] >>] >> /IDTree << /Names [(x) 17 0 R] >> >>",
                    "<< /Type /StructElem /S /Link /P 13 0 R /Pg 4 0 R /K [0 ${listOf(7, 8, 10, 11).joinToString(" ") { "<< /Type /OBJR /Obj $it 0 R >>" }} << /Type /MCR /Stm 12 0 R /MCID 0 >>] >>",
                    "<< /Type /StructElem /S /Form /P 13 0 R /Pg 3 0 R /K << /Type /OBJR /Obj 9 0 R >> /Alt (ALTONE) >>",
                    "<< /Type /StructElem /S /P /P 13 0 R /Pg 4 0 R /K 0 /ActualText (PARENTTREEONLY) >>",
                    "<< /Type /StructElem /S /P /P 13 0 R /Pg 4 0 R /K 0 /Alt (IDTREEONLY) >>",
                ),
            )
            val doc = PdfDocument.open(file)
            for (out in rewritesOf(doc.edit().apply { removePage(doc.pages[1]) })) {
                val text = textOf(out)
                for (gone in listOf("LINKTWO", "TWO", "NOTETWO", "IMAGEBYTES", "77 77", "TREEONLY")) assertFalse(gone in text, "$gone, tagged $tagged")
                for (kept in listOf("VONE", "OPTONE") + if (tagged) listOf("ALTONE") else emptyList()) assertTrue(kept in text, kept)
                assertEquals(listOf("one"), PdfDocument.open(out).formFields.map { it.fullyQualifiedName })
            }
        }
    }

    @Test
    fun an_annotation_takes_the_text_of_its_element_along() {
        val file = TestPdf.onePage(
            "q Q", pageEntries = "/Annots [5 0 R 6 0 R]",
            catalogEntries = "/StructTreeRoot 7 0 R /AcroForm << /Fields [5 0 R 6 0 R] >>",
            extra = listOf(
                "<< /Type /Annot /Subtype /Widget /FT /Ch /T (one) /V (VONE) /Opt [(VONE) (OPTONE)] /Rect [0 0 90 20] >>",
                "<< /Type /Annot /Subtype /Widget /FT /Ch /T (two) /V (VTWO) /Rect [0 100 90 120] >>",
                "<< /Type /StructTreeRoot /K [8 0 R 9 0 R] >>",
                "<< /Type /StructElem /S /Form /P 7 0 R /Pg 3 0 R /K << /Type /OBJR /Obj 5 0 R >> /Alt (ALTONE) >>",
                "<< /Type /StructElem /S /Form /P 7 0 R /Pg 3 0 R /K << /Type /OBJR /Obj 6 0 R >> /Alt (ALTTWO) >>",
            ),
        )
        val edits = listOf<PdfEditor.(PdfDocument) -> Unit>(
            { removeAnnotation(it.pages[0], PdfReference(5, 0)) },
            { redactRegion(it.pages[0], KiteRectangle(0.0, 0.0, 50.0, 10.0)) },
        )
        for (edit in edits) for (out in rewritesOf(PdfDocument.open(file).let { doc -> doc.edit().apply { edit(doc) } })) {
            val text = textOf(out)
            for (gone in listOf("VONE", "OPTONE", "ALTONE")) assertFalse(gone in text, gone)
            for (kept in listOf("VTWO", "ALTTWO")) assertTrue(kept in text, kept)
        }
    }

    @Test
    fun a_widget_of_a_field_tree_that_loops_can_be_removed() {
        val file = TestPdf.onePage(
            "q Q", pageEntries = "/Annots [5 0 R]", catalogEntries = "/AcroForm << /Fields [6 0 R] /XFA (XFACOPY) >>",
            extra = listOf(
                "<< /Type /Annot /Subtype /Widget /Rect [0 0 9 9] /Parent 6 0 R >>",
                "<< /T (a) /V (LOOPVALUE) /Parent 7 0 R /Kids [5 0 R] >>",
                "<< /T (b) /Parent 6 0 R /Kids [6 0 R] >>",
            ),
        )
        val out = edited(file) { doc -> assertTrue(removeAnnotation(doc.pages[0], PdfReference(5, 0))) }
        for (gone in listOf("LOOPVALUE", "XFACOPY")) assertFalse(gone in textOf(out), gone)
        assertEquals(0, PdfDocument.open(out).pages[0].annotations.size)
    }
}
