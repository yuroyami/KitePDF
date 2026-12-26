package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What the reader filled in goes into the file with one call, every option of a list box included (#1109). */
class FormStateSaveTest {

    private fun form(): PdfDocument = PdfDocument.open(
        TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R 6 0 R 9 0 R 10 0 R 11 0 R] /DA (/Helv 10 Tf 0 g) /DR << /Font << /Helv 13 0 R >> >> >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] /Annots [4 0 R 5 0 R 7 0 R 8 0 R 9 0 R 10 0 R 11 0 R] >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (name) /Rect [10 270 150 290] /F 4 >>",
                "<< /Type /Annot /Subtype /Widget /FT /Btn /T (agree) /Rect [10 240 30 260] /F 4 /AS /Off /AP << /N << /Yes 12 0 R /Off 12 0 R >> >> >>",
                "<< /FT /Btn /Ff 32768 /T (size) /V /Off /Kids [7 0 R 8 0 R] >>",
                "<< /Type /Annot /Subtype /Widget /Parent 6 0 R /Rect [10 210 30 230] /F 4 /AS /Off /AP << /N << /Small 12 0 R /Off 12 0 R >> >> >>",
                "<< /Type /Annot /Subtype /Widget /Parent 6 0 R /Rect [40 210 60 230] /F 4 /AS /Off /AP << /N << /Large 12 0 R /Off 12 0 R >> >> >>",
                "<< /Type /Annot /Subtype /Widget /FT /Ch /Ff 131072 /T (city) /Opt [[(p) (Paris)] [(r) (Rome)]] /Rect [10 180 150 200] /F 4 >>",
                "<< /Type /Annot /Subtype /Widget /FT /Ch /Ff 2097152 /T (colours) /Opt [(red) (green) (blue)] /V (green) /I [1] /Rect [10 100 150 170] /F 4 >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /Ff 8192 /T (secret) /Rect [10 70 150 90] /F 4 >>",
                TestPdf.stream("", "/Type /XObject /Subtype /Form /BBox [0 0 20 20]"),
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            ),
        ),
    )

    @Test
    fun one_call_saves_every_kind_of_field_and_no_password() {
        val doc = form()
        val state = PdfFormState(doc)
        state.setValue("name", "Ada")
        state.setValue("agree", "Yes")
        state.setValue("size", "Large")
        state.setValue("city", "r")
        assertTrue(state.setChoiceSelection("colours", PdfChoiceSelection(listOf(0, 2))))
        state.setValue("secret", "hunter2")
        val editor = doc.edit()
        assertEquals(listOf("secret"), editor.applyFormState(state))
        val saved = PdfDocument.open(editor.saveIncremental())
        assertEquals(
            listOf("Ada", "Yes", "Large", "r", "red", null),
            listOf("name", "agree", "size", "city", "colours", "secret").map { saved.formField(it)!!.value },
        )
        assertEquals(listOf(0, 2), saved.formField("colours")!!.choiceSelection.indices)
        val text = PdfDocument.open(saved.edit().apply { flatten() }.saveRewritten()).pages[0].extractText()
        for (shown in listOf("Ada", "Rome", "red", "blue")) assertTrue(shown in text, "$shown in $text")
    }

    @Test
    fun an_empty_selection_takes_the_old_one_out_of_the_file() {
        val doc = form()
        val saved = PdfDocument.open(doc.edit().apply { setChoiceSelection(doc.formField("colours")!!, PdfChoiceSelection(emptyList())) }.saveIncremental())
        val field = saved.formField("colours")!!
        assertEquals(emptyList(), field.choiceSelection.indices)
        assertEquals(listOf(null, null), listOf(field.fieldDict["V"], field.fieldDict["I"]))
    }

    @Test
    fun a_selection_that_the_field_cannot_hold_is_refused() {
        val doc = form()
        assertFailsWith<IllegalArgumentException> { doc.edit().setChoiceSelection(doc.formField("colours")!!, PdfChoiceSelection(listOf(7))) }
        assertFailsWith<IllegalArgumentException> { doc.edit().setChoiceSelection(doc.formField("city")!!, PdfChoiceSelection(listOf(0, 1))) }
    }
}
