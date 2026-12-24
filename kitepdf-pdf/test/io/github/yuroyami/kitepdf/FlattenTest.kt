package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.writer.FlattenMode
import io.github.yuroyami.kitepdf.writer.PdfNewAnnotation
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** PdfEditor.flatten draws annotations into the page and takes them off it (#949). */
class FlattenTest {

    private fun box(color: String) = TestPdf.stream("$color rg 0 0 40 20 re f", "/Type /XObject /Subtype /Form /BBox [0 0 40 20]")

    /**
     * A page with a filled text field, a checked check box, a stamp, a hidden stamp and a stamp
     * that does not print, each drawn with a coloured box.
     */
    private fun form(): ByteArray = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R] /DA (/Helv 10 Tf 0 g) /DR << /Font << /Helv 13 0 R >> >> >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 6 0 R /Annots [4 0 R 5 0 R 7 0 R 8 0 R 9 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (Name) /Rect [10 150 110 170] /F 4 /DA (/Helv 10 Tf 0 g) /V (Ada) /AP << /N 10 0 R >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Btn /T (Agree) /Rect [10 110 50 130] /F 4 /V /Yes /AS /Yes /AP << /N << /Yes 11 0 R /Off 12 0 R >> >> >>",
            TestPdf.stream("0 0 1 rg 150 150 20 20 re f"),
            "<< /Type /Annot /Subtype /Stamp /Rect [10 60 50 80] /F 4 /AP << /N 14 0 R >> >>",
            "<< /Type /Annot /Subtype /Stamp /Rect [60 60 100 80] /F 6 /AP << /N 14 0 R >> >>",
            "<< /Type /Annot /Subtype /Stamp /Rect [110 60 150 80] /F 0 /AP << /N 14 0 R >> >>",
            box("0 1 0"),
            box("1 0 0"),
            box("1 1 1"),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            box("1 0 1"),
        ),
    )

    private fun render(doc: PdfDocument, annotations: Boolean = true): KiteRaster {
        val canvas = KiteRasterCanvas(200, 200)
        canvas.clear(RgbColor.WHITE)
        doc.pages[0].renderTo(canvas, KiteMatrix.IDENTITY) { annotations }
        return canvas.toRaster()
    }

    /** The pixel at page point ([x], [y]): with the identity matrix a raster row is a page y. */
    private fun KiteRaster.at(x: Int, y: Int) = this[x, y] and 0xFFFFFF

    @Test
    fun the_flattened_page_looks_as_it_did_with_its_annotations() {
        val doc = PdfDocument.open(form())
        val out = PdfDocument.open(doc.edit().apply { flatten() }.saveRewritten())
        val before = render(doc)
        val after = render(out)
        for ((x, y) in listOf(30 to 160, 30 to 120, 30 to 70, 160 to 160, 80 to 70, 130 to 70)) {
            assertEquals(before.at(x, y), after.at(x, y), "($x, $y)")
        }
        // The page content alone, with no annotation drawn, holds what was flattened.
        val content = render(out, annotations = false)
        assertEquals(0xFF0000, content.at(30, 120), "the checked state is drawn")
        assertEquals(0xFF00FF, content.at(30, 70), "the printing stamp is drawn")
        assertEquals(0xFFFFFF, content.at(80, 70), "the hidden stamp is left out")
        assertEquals(0xFFFFFF, content.at(130, 70), "the stamp that does not print is left out")
        assertEquals(0, out.formFields.size)
        assertNull(out.catalog["AcroForm"], "a form with no field left goes")
        assertEquals(2, out.pages[0].annotations.size, "the hidden and the unprinted stamps stay as annotations")
    }

    @Test
    fun a_value_filled_in_the_same_editor_is_what_is_drawn() {
        val doc = PdfDocument.open(form())
        val editor = doc.edit()
        editor.setTextFieldValue(doc.formFields.single { it.fullyQualifiedName == "Name" }, "Grace")
        val out = PdfDocument.open(editor.apply { flatten(widgetsOnly = true) }.saveRewritten())
        assertTrue("Grace" in out.pages[0].extractText(), out.pages[0].extractText())
        assertEquals(3, out.pages[0].annotations.size, "the stamps stay with widgetsOnly")
    }

    @Test
    fun the_display_mode_draws_what_shows_on_screen() {
        val doc = PdfDocument.open(form())
        val out = PdfDocument.open(doc.edit().apply { flatten(FlattenMode.Display) }.saveRewritten())
        val after = render(out, annotations = false)
        assertEquals(0xFF00FF, after.at(130, 70), "a stamp that does not print still shows on screen")
        assertEquals(0xFFFFFF, after.at(80, 70), "the hidden stamp is left out")
    }

    /** One page with a stamp whose dictionary has [stampKeys], drawn by the stream [look], and the catalog's [catalogKeys]. */
    private fun stamped(look: TestPdf.Stream, stampKeys: String = "", catalogKeys: String = ""): PdfDocument = PdfDocument.open(
        TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R $catalogKeys >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R] >>",
                "<< /Type /Annot /Subtype /Stamp /F 4 /Rect [10 60 50 80] $stampKeys /AP << /N 5 0 R >> >>",
                look,
                "<< /Type /OCG /Name (Stamps) >>",
                "<< /Type /OCG /Name (Forms) >>",
            ),
        ),
    )

    private fun flattened(doc: PdfDocument) = PdfDocument.open(doc.edit().apply { flatten() }.saveRewritten())

    @Test
    fun an_appearance_without_a_subtype_or_a_box_is_drawn_too() {
        for (keys in listOf("/BBox [0 0 40 20]", "", "/Subtype /Form")) {
            val doc = stamped(TestPdf.stream("1 0 1 rg 0 0 40 20 re f", keys))
            val out = flattened(doc)
            assertEquals(0xFF00FF, render(doc).at(30, 70), "$keys before")
            assertEquals(0xFF00FF, render(out).at(30, 70), "$keys after")
            val form = out.pages[0].resources!!.getDict("XObject", out)!!.map.values.single().resolve(out) as PdfStream
            assertEquals("Form", form.dict.getName("Subtype"))
            assertEquals(4, form.dict.getArray("BBox", out)?.size)
        }
    }

    @Test
    fun a_stamp_stays_on_its_layer() {
        fun look(keys: String) = TestPdf.stream("1 0 1 rg 0 0 40 20 re f", "/Type /XObject /Subtype /Form /BBox [0 0 40 20] $keys")
        fun layers(off: String) = "/OCProperties << /OCGs [6 0 R 7 0 R] /D << /OFF [$off] >> >>"
        for (own in listOf("", "/OC 7 0 R", "/OC 7 0 R /Matrix [0.5 0 0 0.5 3 3]")) {
            val hidden = flattened(stamped(look(own), "/OC 6 0 R", layers("6 0 R")))
            assertEquals(0xFFFFFF, render(hidden).at(30, 70), "the layer is off: $own")
            hidden.layers = hidden.layers!!.let { all -> all.withVisible(all.groups.single { it.name == "Stamps" }.id, true) }
            assertEquals(0xFF00FF, render(hidden).at(30, 70), "the layer is on: $own")
        }
        val both = flattened(stamped(look("/OC 7 0 R"), "/OC 6 0 R", layers("7 0 R")))
        assertEquals(0xFFFFFF, render(both).at(30, 70), "the layer of the appearance itself counts too")
    }

    @Test
    fun the_pages_that_the_editor_added_are_flattened_too() {
        val doc = PdfDocument.open(form())
        val editor = doc.edit()
        editor.mergeDocument(PdfDocument.open(form()))
        editor.appendPage(PdfDocument.open(form()), 0)
        editor.insertPageAt(0, editor.graftPage(PdfDocument.open(form()), 0))
        editor.flatten()
        val out = PdfDocument.open(editor.saveRewritten())
        assertEquals(4, out.pages.size)
        for (page in out.pages) assertTrue(page.annotations.none { it.subtype == PdfAnnotation.Subtype.Widget }, "page ${page.index}")
        assertEquals(0, out.formFields.size)
    }

    @Test
    fun an_added_page_takes_the_edits_that_a_page_of_the_document_takes() {
        val doc = PdfDocument.open(form())
        val editor = doc.edit()
        val added = editor.appendPage(PdfDocument.open(form()), 0)
        editor.stampPage(added) { text(StandardFont.Helvetica, 12.0, 20.0, 20.0, "STAMPED") }
        editor.rotatePage(added, 90)
        editor.redactRegions(added, listOf(KiteRectangle(140.0, 140.0, 180.0, 180.0)))
        val note = editor.addAnnotation(added, PdfNewAnnotation.Highlight(listOf(20.0, 30.0, 60.0, 30.0, 20.0, 18.0, 60.0, 18.0)))
        assertTrue(editor.removeAnnotation(added, note))
        val out = PdfDocument.open(editor.saveRewritten())
        assertEquals(90, out.pages[1].rotation)
        assertTrue("STAMPED" in out.pages[1].extractText(), out.pages[1].extractText())
        assertTrue("STAMPED" !in out.pages[0].extractText())
        assertEquals(0x0000FF, render(out).at(160, 160), "the first page keeps its square")
    }

    /** Two pages with one field each, and one field, `both`, with a widget on each. */
    private fun twoPages(): ByteArray = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [5 0 R 6 0 R 7 0 R] /DA (/Helv 10 Tf 0 g) >> >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 200 200] >>",
            "<< /Type /Page /Parent 2 0 R /Annots [5 0 R 8 0 R] >>",
            "<< /Type /Page /Parent 2 0 R /Annots [6 0 R 9 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (kept) /Rect [10 150 110 170] /F 4 /V (KEPTV) /AP << /N 10 0 R >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (secret) /Rect [10 150 110 170] /F 4 /V (SECRETV) /AP << /N 11 0 R >> >>",
            "<< /FT /Tx /T (both) /V (BOTHV) /Kids [8 0 R 9 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /Parent 7 0 R /Rect [10 100 110 120] /F 4 /AP << /N 10 0 R >> >>",
            "<< /Type /Annot /Subtype /Widget /Parent 7 0 R /Rect [10 100 110 120] /F 4 /AP << /N 10 0 R >> >>",
            box("0 1 0"),
            TestPdf.stream("% SECRETLOOK", "/Type /XObject /Subtype /Form /BBox [0 0 40 20]"),
        ),
    )

    @Test
    fun the_fields_of_a_removed_page_leave_the_file() {
        for (linear in listOf(false, true)) for (flat in listOf(false, true)) {
            val doc = PdfDocument.open(twoPages())
            val editor = doc.edit()
            editor.removePage(doc.pages[1])
            if (flat) editor.flatten()
            val bytes = if (linear) editor.saveLinearized() else editor.saveRewritten()
            assertTrue("SECRET" !in bytes.decodeToString(), "flattened: $flat, linearized: $linear")
            val out = PdfDocument.open(bytes)
            assertEquals(if (flat) emptyList() else listOf("kept", "both"), out.formFields.map { it.fullyQualifiedName })
            if (flat) assertNull(out.catalog["AcroForm"]) else assertEquals("BOTHV", out.formField("both")!!.value)
        }
    }

    @Test
    fun a_page_that_comes_back_after_a_save_has_its_fields() {
        val doc = PdfDocument.open(twoPages())
        val editor = doc.edit()
        editor.removePage(doc.pages[1])
        assertEquals(1, PdfDocument.open(editor.saveIncremental()).formField("both")!!.widgets.size)
        editor.saveRewritten()
        editor.insertPageAt(1, doc.pages[1].reference!!)
        val out = PdfDocument.open(editor.saveRewritten())
        assertEquals("SECRETV", out.formField("secret")!!.value)
        assertEquals(2, out.formField("both")!!.widgets.size)
    }

    /** A drop-down list and a list box with paired options, and a drop-down list whose value no option has. */
    private fun choices(need: Boolean): ByteArray {
        fun look(text: String) = TestPdf.stream("BT /Helv 10 Tf 2 5 Td ($text) Tj ET", "/Type /XObject /Subtype /Form /BBox [0 0 100 20] /Resources << /Font << /Helv 13 0 R >> >>")
        return TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R 6 0 R] /NeedAppearances $need /DA (/Helv 10 Tf 0 g) /DR << /Font << /Helv 13 0 R >> >> >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [7 0 R 5 0 R 6 0 R] >>",
                "<< /FT /Ch /Ff 131072 /T (combo) /Opt [[(a) (Alpha)] [(b) (Beta)]] /V (b) /Kids [7 0 R] >>",
                "<< /Type /Annot /Subtype /Widget /FT /Ch /T (list) /Opt [[(x) (Xylo)] [(y) (Yoyo)]] /V (y) /Rect [10 80 110 130] /F 4 /AP << /N 9 0 R >> >>",
                "<< /Type /Annot /Subtype /Widget /FT /Ch /Ff 131072 /T (odd) /Opt [[(p) (Papa)]] /V (Quebec) /Rect [10 40 110 60] /F 4 /AP << /N 10 0 R >> >>",
                "<< /Type /Annot /Subtype /Widget /Parent 4 0 R /Rect [10 150 110 170] /F 4 /AP << /N 8 0 R >> >>",
                look("Beta"), look("Yoyo"), look("Quebec"),
                TestPdf.stream(""), TestPdf.stream(""),
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            ),
        )
    }

    @Test
    fun a_choice_field_flattens_to_the_text_of_its_option() {
        for (need in listOf(true, false)) {
            val doc = PdfDocument.open(choices(need))
            val lines = PdfDocument.open(doc.edit().apply { flatten() }.saveRewritten()).pages[0].extractText().lines().map { it.trim() }.filter { it.isNotEmpty() }
            assertTrue(listOf("Beta", "Yoyo", "Quebec").all { it in lines } && "b" !in lines && "y" !in lines, "$need: $lines")
            if (need) assertTrue("Xylo" in lines, "a list box shows its other rows: $lines")
        }
    }
}
