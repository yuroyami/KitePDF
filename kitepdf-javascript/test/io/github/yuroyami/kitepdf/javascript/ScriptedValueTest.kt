package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** A value that a script sets calculates and formats as one the reader types (Acrobat JavaScript, Doc.calculate; #1269). */
class ScriptedValueTest {

    private val dollars = "AFNumber_Format(2, 0, 0, 0, '$', true);"

    private fun button(name: String, source: String) = "/FT /Btn /Ff 65536 /T ($name) /AA << /U ${jsAction(source)} >>"

    /** The fields `price`, `qty` and `total`, and the buttons of the issue. */
    private fun form(calculate: String = "", openAction: String? = null): PdfDocument = PdfDocument.open(
        formPdf(
            textField("price", "0", "F" to dollars) + " /DV (0)",
            textField("qty", "1") + " /DV (1)",
            textField("total", "0", "C" to "$calculate event.value = getField('price').value * getField('qty').value;", "F" to dollars) + " /DV (0)",
            button("set", "getField('price').value = 5;"),
            button("force", "getField('price').value = 7; this.calculateNow(); app.alert(getField('total').value);"),
            button("clear", "this.resetForm();"),
            "/FT /Btn /Ff 65536 /T (reset) /A << /S /ResetForm >>",
            button("off", "this.calculate = false; getField('price').value = 9;"),
            order = "6 0 R",
            catalog = openAction?.let { "/OpenAction ${jsAction(it)}" }.orEmpty(),
        ),
    )

    private fun PdfScriptRunner.shows(price: String, shownPrice: String?, total: String, shownTotal: String?, label: String) {
        val state = formState
        assertEquals(
            listOf(price, shownPrice, total, shownTotal),
            listOf(state.value("price"), state.formattedValue("price"), state.value("total"), state.formattedValue("total")),
            label,
        )
        assertTrue(failures.isEmpty(), "$label: $failures")
    }

    @Test
    fun a_button_a_reset_and_a_commit_end_alike(): TestResult = scriptTest {
        val alerts = ArrayList<String>()
        PdfScriptRunner(form(), onAlert = { alerts += it.message; 1 }).use { runner ->
            runner.setFieldValue("price", "3")
            runner.shows("3", "$3.00", "3", "$3.00", "commit")
            runner.mouseUp("set")
            runner.shows("5", "$5.00", "5", "$5.00", "button")
            runner.mouseUp("force")
            runner.shows("7", "$7.00", "7", "$7.00", "calculateNow")
            assertEquals(listOf("7"), alerts, "the script reads the new total")
            runner.mouseUp("clear")
            runner.shows("0", "$0.00", "0", "$0.00", "resetForm")
            runner.setFieldValue("price", "3")
            runner.runWidgetAction("reset", form().formField("reset")!!.widgets[0].action!!)
            runner.shows("0", "$0.00", "0", "$0.00", "a ResetForm action")
        }
    }

    @Test
    fun an_open_script_and_a_timer_calculate_and_format(): TestResult = scriptTest {
        PdfScriptRunner(form(openAction = "getField('price').value = 5;")).use { runner ->
            runner.documentOpened()
            runner.shows("5", "$5.00", "5", "$5.00", "open script")
        }
        var now = 0L
        PdfScriptRunner(form(openAction = "app.setTimeOut('getField(\"price\").value = 5;', 10);"), clock = { now }).use { runner ->
            runner.documentOpened()
            now = 20
            runner.pumpTimers(now)
            runner.shows("5", "$5.00", "5", "$5.00", "timer")
        }
    }

    @Test
    fun a_calculate_script_that_sets_a_field_starts_no_other_round(): TestResult = scriptTest {
        PdfScriptRunner(form(calculate = "globalThis.rounds = (globalThis.rounds || 0) + 1; getField('qty').value = 1;")).use { runner ->
            runner.mouseUp("set")
            runner.shows("5", "$5.00", "5", "$5.00", "one round")
            assertEquals("1", runner.js("String(globalThis.rounds)"))
        }
    }

    @Test
    fun a_document_that_turns_calculations_off_still_formats(): TestResult = scriptTest {
        PdfScriptRunner(form()).use { runner ->
            runner.setFieldValue("price", "3")
            runner.mouseUp("off")
            runner.shows("9", "$9.00", "3", "$3.00", "this.calculate = false")
        }
    }

    @Test
    fun the_field_with_the_caret_keeps_its_raw_value(): TestResult = scriptTest {
        PdfScriptRunner(form()).use { runner ->
            runner.setFieldValue("price", "3")
            runner.focus("price")
            runner.js("getField('price').value = 4;")
            assertNull(runner.formState.formattedValue("price"))
            assertEquals("$4.00", runner.formState.formattedValue("total"))
            runner.blur("price")
            assertEquals("$4.00", runner.formState.formattedValue("price"))
        }
    }
}
