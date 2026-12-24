package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.writer.EmbeddedFont
import io.github.yuroyami.kitepdf.writer.PdfEditor
import io.github.yuroyami.kitepdf.writer.PdfNewAnnotation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `clearNeedAppearances` has to read the staged-or-base view and accept an
 * `/AcroForm` written straight into the catalog, the two shapes its
 * neighbours already handle.
 */
class NeedAppearancesTest {

    private fun acroFormOf(doc: PdfDocument): PdfDictionary? =
        when (val a = doc.catalog["AcroForm"]) {
            is PdfDictionary -> a
            is PdfReference -> doc.resolve(a) as? PdfDictionary
            else -> null
        }

    @Test
    fun clears_need_appearances_written_straight_into_the_catalog() {
        val doc = KitePDF.open(buildFormPdf(inlineAcroForm = true))
        val out = doc.edit().apply {
            setTextFieldValue(doc.formField("FullName")!!, "Ada")
        }.saveIncremental()

        val acro = assertNotNull(acroFormOf(KitePDF.open(out)))
        assertEquals(false, (acro["NeedAppearances"] as? PdfBoolean)?.value)
    }

    @Test
    fun clearing_does_not_clobber_a_staged_acroform() {
        val doc = KitePDF.open(buildFormPdf(inlineAcroForm = false, secondField = true))
        val out = doc.edit().apply {
            // Redacting the second widget stages a pruned /AcroForm /Fields.
            redactRegion(doc.pages[0], KiteRectangle(90.0, 590.0, 410.0, 640.0))
            // The fill must not resurrect it by staging the base AcroForm wholesale.
            setTextFieldValue(doc.formField("FullName")!!, "Ada")
        }.saveRewritten()

        val reopened = KitePDF.open(out)
        assertEquals(listOf("FullName"), reopened.formFields.map { it.fullyQualifiedName })
        val acro = assertNotNull(acroFormOf(reopened))
        assertEquals(false, (acro["NeedAppearances"] as? PdfBoolean)?.value)
    }

    /**
     * `name`, `agree`, `colour` and `city`. Another tool wrote NEWCITY into `city` and left the old
     * picture, with [need] as the flag that asks a reader for new ones (12.7.2, Table 218; #1093).
     */
    private fun staleForm(need: Boolean, city: String = "NEWCITY"): PdfDocument = PdfDocument.open(
        TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R 6 0 R 7 0 R] /NeedAppearances $need /DA (/Helv 10 Tf 0 g) /DR << /Font << /Helv 8 0 R >> >> >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] /Annots [4 0 R 5 0 R 6 0 R 7 0 R] >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (name) /V (OLDNAME) /Rect [10 250 150 270] /F 4 /AP << /N 9 0 R >> >>",
                "<< /Type /Annot /Subtype /Widget /FT /Btn /T (agree) /Rect [10 200 30 220] /F 4 /AS /Off /AP << /N << /Yes 9 0 R /Off 9 0 R >> >> >>",
                "<< /Type /Annot /Subtype /Widget /FT /Ch /Ff 131072 /T (colour) /V (red) /Opt [(red) (blue)] /Rect [10 150 150 170] /F 4 /AP << /N 9 0 R >> >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (city) /V $city /Rect [10 100 150 120] /F 4 /AP << /N 10 0 R >> >>".replace("/V NEWCITY", "/V (NEWCITY)"),
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
                TestPdf.stream("", "/Type /XObject /Subtype /Form /BBox [0 0 140 20]"),
                TestPdf.stream("BT /Helv 10 Tf 2 5 Td (STALECITY) Tj ET", "/Type /XObject /Subtype /Form /BBox [0 0 140 20] /Resources << /Font << /Helv 8 0 R >> >>"),
            ),
        ),
    )

    private fun need(doc: PdfDocument) = (acroFormOf(doc)?.get("NeedAppearances") as? PdfBoolean)?.value

    /** What the page draws once every appearance of the file is part of it. */
    private fun drawn(doc: PdfDocument): String =
        PdfDocument.open(doc.edit().apply { flatten() }.saveRewritten()).pages[0].extractText()

    @Test
    fun a_field_setter_draws_the_other_fields_that_the_flag_calls_old() {
        val setters = mapOf<String, PdfEditor.(PdfDocument) -> Unit>(
            "setTextFieldValue" to { setTextFieldValue(it.formField("name")!!, "NEWNAME") },
            "setCheckbox" to { setCheckbox(it.formField("agree")!!, true) },
            "setChoiceValue" to { setChoiceValue(it.formField("colour")!!, "blue") },
            "importFormData" to { importFormData("<xfdf><fields><field name=\"name\"><value>NEWNAME</value></field></fields></xfdf>".encodeToByteArray()) },
        )
        for ((name, set) in setters) {
            val doc = staleForm(need = true)
            val saved = PdfDocument.open(doc.edit().apply { set(doc) }.saveIncremental())
            assertEquals(false, need(saved), name)
            val text = drawn(saved)
            assertTrue("NEWCITY" in text && "STALECITY" !in text, "$name: $text")
        }
    }

    @Test
    fun a_form_without_the_flag_keeps_the_other_appearances() {
        val doc = staleForm(need = false)
        val saved = PdfDocument.open(doc.edit().apply { setTextFieldValue(doc.formField("name")!!, "NEWNAME") }.saveIncremental())
        for (name in listOf("agree", "colour", "city")) {
            assertEquals(doc.formField(name)!!.widgetDict, saved.formField(name)!!.widgetDict, name)
        }
        assertTrue("STALECITY" in drawn(saved))
    }

    @Test
    fun a_value_without_a_font_for_it_leaves_the_drawing_to_the_reader() {
        val doc = staleForm(need = false)
        val saved = PdfDocument.open(doc.edit().apply { setTextFieldValue(doc.formField("name")!!, "\u041F\u0440\u0438\u0432\u0435\u0442") }.saveIncremental())
        assertEquals("\u041F\u0440\u0438\u0432\u0435\u0442", saved.formField("name")!!.value)
        assertEquals(null, saved.formField("name")!!.widgetDict["AP"], "no appearance of question marks")
        assertEquals(true, need(saved))
    }

    @Test
    fun a_field_that_cannot_be_drawn_keeps_the_flag_for_the_form() {
        val doc = staleForm(need = true, city = "<FEFF041F>")
        val editor = doc.edit()
        editor.setTextFieldValue(doc.formField("name")!!, "NEWNAME")
        assertEquals(true, need(PdfDocument.open(editor.saveIncremental())))
        // A value that the font has the letters of ends it.
        editor.setTextFieldValue(doc.formField("city")!!, "Paris")
        val saved = PdfDocument.open(editor.saveIncremental())
        assertEquals(false, need(saved))
        assertTrue("Paris" in drawn(saved))
    }

    @Test
    fun an_app_font_draws_the_value_and_holds_only_its_glyphs() {
        val doc = staleForm(need = false)
        val font = EmbeddedFont.load(TestFonts.squareAndSpaceTtf(500))
        val editor = doc.edit()
        editor.setTextFieldValue(doc.formField("name")!!, "AAA", font)
        editor.setChoiceValue(doc.formField("colour")!!, "A A", font)
        editor.addAnnotation(doc.pages[0], PdfNewAnnotation.FreeText(KiteRectangle(10.0, 10.0, 200.0, 60.0), "AAAA", font = font))
        val saved = PdfDocument.open(editor.saveIncremental())
        val text = drawn(saved)
        for (expected in listOf("AAA", "A A", "AAAA")) assertTrue(expected in text.lines().map { it.trim() }, "$expected in $text")
    }

    /**
     * One- or two-field AcroForm with `/NeedAppearances true`, either as its
     * own object or written inline into the catalog.
     */
    private fun buildFormPdf(inlineAcroForm: Boolean, secondField: Boolean = false): ByteArray {
        val buf = ByteArrayBuilder()
        val offsets = mutableListOf<Int>()
        fun write(s: String) = buf.append(s.encodeToByteArray())

        val fields = if (secondField) "[5 0 R 6 0 R]" else "[5 0 R]"
        val acro = "<< /Fields $fields /NeedAppearances true /DA (/Helv 12 Tf 0 g) /DR << /Font << /Helv 4 0 R >> >> >>"
        val annots = if (secondField) "[5 0 R 6 0 R]" else "[5 0 R]"

        val acroNum = if (secondField) 7 else 6
        write("%PDF-1.7\n%âãÏÓ\n")
        offsets.add(buf.size())
        val catalogAcro = if (inlineAcroForm) acro else "$acroNum 0 R"
        write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R /AcroForm $catalogAcro >>\nendobj\n")
        offsets.add(buf.size())
        write("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
        offsets.add(buf.size())
        write("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Annots $annots /Resources << >> >>\nendobj\n")
        offsets.add(buf.size())
        write("4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n")
        offsets.add(buf.size())
        write("5 0 obj\n<< /Type /Annot /Subtype /Widget /FT /Tx /T (FullName) /Rect [100 700 400 720] /DA (/Helv 12 Tf 0 g) /P 3 0 R /F 4 >>\nendobj\n")
        if (secondField) {
            offsets.add(buf.size())
            write("6 0 obj\n<< /Type /Annot /Subtype /Widget /FT /Tx /T (Secret) /Rect [100 600 400 620] /DA (/Helv 12 Tf 0 g) /P 3 0 R /F 4 >>\nendobj\n")
        }
        if (!inlineAcroForm) {
            offsets.add(buf.size())
            write("$acroNum 0 obj\n$acro\nendobj\n")
        }

        val size = offsets.size + 1
        val xref = buf.size()
        write("xref\n0 $size\n0000000000 65535 f \n")
        for (off in offsets) write("${off.toString().padStart(10, '0')} 00000 n \n")
        write("trailer\n<< /Size $size /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return buf.toByteArray()
    }

    @Test
    fun an_app_font_without_the_letters_of_a_value_does_not_draw_it() {
        val doc = staleForm(need = false)
        val font = EmbeddedFont.load(TestFonts.squareAndSpaceTtf(500))
        val editor = doc.edit()
        editor.setTextFieldValue(doc.formField("name")!!, "Hello", font)
        val saved = PdfDocument.open(editor.saveIncremental())
        assertEquals(false, need(saved) ?: false, "a standard font has the letters")
        assertTrue("Hello" in drawn(saved))
        editor.setTextFieldValue(doc.formField("name")!!, "A\u041F", font)
        val left = PdfDocument.open(editor.saveIncremental())
        assertEquals(null, left.formField("name")!!.widgetDict["AP"])
        assertEquals(true, need(left))
    }

    @Test
    fun a_control_character_is_never_drawn_as_a_question_mark() {
        val doc = staleForm(need = false)
        fun saved(value: String) = PdfDocument.open(doc.edit().apply { setTextFieldValue(doc.formField("name")!!, value) }.saveIncremental())
        for (value in listOf("a\u0001b", "a\u007Fb")) {
            assertEquals(null, saved(value).formField("name")!!.widgetDict["AP"])
            assertEquals(true, need(saved(value)))
        }
        // A vertical tab and a form feed end a line, and a tab is a space.
        for (value in listOf("a\u000Bb", "a\u000Cb", "a\tb", "a\u2028b", "a\r\nb")) {
            val text = drawn(saved(value))
            assertTrue("a b" in text && "?" !in text, text)
        }
    }

    @Test
    fun a_tab_in_a_comb_field_leaves_its_cell_empty() {
        val doc = PdfDocument.open(
            TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] /DA (/Helv 10 Tf 0 g) >> >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] /Annots [4 0 R] >>",
                    "<< /Type /Annot /Subtype /Widget /FT /Tx /Ff 16777216 /MaxLen 5 /T (comb) /Rect [10 250 150 270] /F 4 >>",
                ),
            ),
        )
        val text = drawn(PdfDocument.open(doc.edit().apply { setTextFieldValue(doc.formField("comb")!!, "a\tb") }.saveIncremental()))
        assertTrue("?" !in text && "a" in text && "b" in text, text)
    }
}
