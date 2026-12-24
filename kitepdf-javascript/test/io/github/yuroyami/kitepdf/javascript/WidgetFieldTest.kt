package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** `getField("name.n")` gives widget n of a field, as the Acrobat JavaScript reference has it (#1256). */
class WidgetFieldTest {

    @Test
    fun a_number_after_the_name_gives_one_widget(): TestResult = scriptTest {
        PdfScriptRunner(PdfDocument.open(buttonsPdf(listOf("A", "B", "C"), value = "B"))).use { runner ->
            assertEquals(
                "choice.0|radiobutton|B|10,30,30,10|0",
                runner.js("var f = getField('choice.0'); [f.name, f.type, f.value, f.rect.join(), f.page].join('|')"),
            )
            assertEquals("choice.1|60,30,80,10", runner.js("var f = getField('choice.1'); [f.name, f.rect.join()].join('|')"))
            for (name in listOf("choice.3", "choice.x", "choice.", "choice.-1", "choice.1.0", "none.0")) {
                assertEquals("null", runner.js("String(getField('$name'))"), name)
            }
            runner.js("getField('choice.2').checkThisBox(2)")
            assertEquals("C", runner.formState.value("choice"))
            runner.js("getField('choice.0').value = 'A'")
            assertEquals("A", runner.formState.value("choice"), "the value belongs to the field")
            assertEquals(emptyList(), runner.failures.map { it.message })
        }
    }

    @Test
    fun hiding_one_widget_leaves_the_others(): TestResult = scriptTest {
        val doc = PdfDocument.open(buttonsPdf(listOf("A", "B", "C")))
        PdfScriptRunner(doc).use { runner ->
            runner.js("getField('choice.1').display = display.hidden")
            assertEquals("false,true,false", runner.js("[0, 1, 2].map(function (i) { return getField('choice.' + i).hidden }).join()"))
            val state = runner.formState
            assertFalse(state.isHidden("choice", 0))
            assertTrue(state.isHidden("choice", 1))
            assertEquals(listOf(0, 2), doc.pages[0].visibleWidgets(state).filter { it.field.fullyQualifiedName == "choice" }.map { it.widgetIndex })
            runner.js("getField('choice').hidden = false")
            assertFalse(state.isHidden("choice", 1), "the whole field shows again")
        }
    }

    /** A field hidden as a whole, with one of its widgets shown again, takes a choice. */
    @Test
    fun a_choice_field_with_one_widget_shown_takes_a_value(): TestResult = scriptTest {
        val pdf = pdfOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 400 400] >>",
            "<< /Type /Page /Parent 2 0 R /Annots [5 0 R 6 0 R] >>",
            "<< /FT /Ch /Ff 131072 /T (c) /V (B) /Opt [(A) (B)] /Kids [5 0 R 6 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /Parent 4 0 R /Rect [10 10 90 30] >>",
            "<< /Type /Annot /Subtype /Widget /Parent 4 0 R /Rect [10 40 90 60] >>",
        )
        PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
            runner.js("getField('c').hidden = true")
            assertFalse(runner.setFieldValue("c", "A"), "no widget shows")
            runner.js("getField('c.1').hidden = false")
            assertTrue(runner.setFieldValue("c", "A"))
            assertEquals("A", runner.formState.value("c"))
            runner.js("getField('c.0').hidden = false; getField('c').hidden = false; getField('c.0').hidden = getField('c.1').hidden = true")
            assertFalse(runner.setFieldValue("c", "B"), "each widget is hidden on its own")
            assertEquals("A", runner.formState.value("c"))
        }
    }

    @Test
    fun a_field_with_the_full_name_wins(): TestResult = scriptTest {
        // Field "row" has a widget 1 of its own, and "row.1" is a field.
        val pdf = pdfOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 7 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 400 400] >>",
            "<< /Type /Page /Parent 2 0 R /Annots [5 0 R 6 0 R 7 0 R] >>",
            "<< /FT /Tx /T (row) /V (field) /Kids [5 0 R 6 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /Parent 4 0 R /Rect [10 10 90 30] >>",
            "<< /Type /Annot /Subtype /Widget /Parent 4 0 R /Rect [10 40 90 60] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (row.1) /V (exact) /Rect [10 70 90 90] >>",
        )
        PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
            assertEquals("exact", runner.js("getField('row.1').value"))
            assertEquals("field", runner.js("getField('row.0').value"))
        }
    }
}
