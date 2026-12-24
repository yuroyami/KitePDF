package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfAction
import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.TestResult

/** The field scripts and the tooltip belong to the field, not to its widgets (ISO 32000-1, 12.7.3.1; #1151). */
class FieldScriptsTest {

    private val calculate = "/C ${jsAction("event.value = Number(this.getField('a').value) + 1;")}"
    private val format = "/F ${jsAction("event.value = event.value + ' EUR';")}"

    /** The field `a`, and the field `total` as object 5, whose other objects are [more], from 6 on. */
    private fun form(total: String, vararg more: String, fields: String = "4 0 R 5 0 R"): PdfDocument = PdfDocument.open(
        pdfOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [$fields] /CO [5 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 400 400] >>",
            "<< /Type /Page /Parent 2 0 R >>",
            "<< /Subtype /Widget /FT /Tx /T (a) /V (1) /Rect [0 0 50 20] >>",
            total, *more,
        ),
    )

    private fun checkTotal(document: PdfDocument, name: String, label: String): Unit = PdfScriptRunner(document).use { runner ->
        assertEquals("The total", document.formField(name)?.tooltip, label)
        runner.runCalculations()
        assertEquals("2 EUR", runner.formattedValue(name), label)
        runner.setFieldValue("a", "41")
        assertEquals("42 EUR", runner.formattedValue(name), label)
    }

    @Test
    fun a_field_with_two_widgets_has_its_scripts_and_tooltip(): TestResult = scriptTest {
        val field = "/FT /Tx /T (total) /V (0) /TU (The total) /AA << $calculate $format >>"
        checkTotal(form("<< /Subtype /Widget /Rect [0 50 50 70] $field >>"), "total", "merged")
        checkTotal(
            form(
                "<< $field /Kids [6 0 R 7 0 R] >>",
                "<< /Subtype /Widget /Parent 5 0 R /Rect [0 50 50 70] >>",
                "<< /Subtype /Widget /Parent 5 0 R /Rect [0 80 50 100] >>",
            ),
            "total", "two widgets",
        )
    }

    @Test
    fun a_field_takes_its_scripts_and_tooltip_from_its_parent_field(): TestResult = scriptTest {
        checkTotal(
            form(
                "<< /Subtype /Widget /Parent 6 0 R /FT /Tx /T (total) /V (0) /Rect [0 50 50 70] /AA << $format >> >>",
                "<< /T (sums) /TU (The total) /AA << $calculate /F ${jsAction("event.value = 'parent';")} >> /Kids [5 0 R] >>",
                fields = "4 0 R 6 0 R",
            ),
            "sums.total", "parent",
        )
    }

    @Test
    fun a_widgets_own_script_wins_and_mouse_scripts_stay_with_the_widget() {
        val field = form(
            "<< /FT /Tx /T (total) /AA << /K ${jsAction("field")} /V ${jsAction("field")} /U ${jsAction("field")} >> /Kids [6 0 R 7 0 R] >>",
            "<< /Subtype /Widget /Parent 5 0 R /Rect [0 50 50 70] /AA << /K ${jsAction("widget")} /D ${jsAction("widget")} >> >>",
            "<< /Subtype /Widget /Parent 5 0 R /Rect [0 80 50 100] >>",
        ).formField("total")!!
        fun source(action: PdfAction?) = (action as? PdfAction.JavaScript)?.script
        assertEquals("widget", source(field.additionalActions?.keystroke))
        assertEquals("field", source(field.additionalActions?.validate))
        assertEquals("widget", source(field.additionalActions?.mouseDown))
        assertNull(field.additionalActions?.mouseUp)
        assertNull(field.widgets[1].additionalActions)
    }

    @Test
    fun a_radio_group_gives_its_tooltip() {
        val document = form(
            "<< /FT /Btn /Ff 49152 /T (pay) /TU (Payment method) /Kids [6 0 R 7 0 R] >>",
            "<< /Subtype /Widget /Parent 5 0 R /Rect [0 50 50 70] >>",
            "<< /Subtype /Widget /Parent 5 0 R /Rect [0 80 50 100] >>",
        )
        assertEquals("Payment method", document.formField("pay")?.tooltip)
    }
}
