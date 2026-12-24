package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfChoiceSelection
import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** `event.source` of a calculation is the field that started it (Acrobat JavaScript, Event.source; #1254). */
class CalculateSourceTest {

    private val names = "event.value = event.source.name + ' ' + event.target.name;"

    private fun runner(): PdfScriptRunner = PdfScriptRunner(
        PdfDocument.open(
            formPdf(
                textField("a"),
                "/FT /Ch /Ff 131072 /T (pick) /Opt [(x) (y)] /V (x)",
                "/FT /Btn /Ff 65536 /T (go) /AA << /U ${jsAction("this.calculateNow();")} >>",
                textField("t", "", "C" to names),
                order = "7 0 R",
            ),
        ),
    )

    @Test
    fun the_changed_field_is_the_source(): TestResult = scriptTest {
        runner().use { runner ->
            runner.setFieldValue("a", "1")
            assertEquals("a t", runner.formState.value("t"), "setFieldValue")
            assertTrue(runner.commitChoice("pick", PdfChoiceSelection(listOf(1))))
            assertEquals("pick t", runner.formState.value("t"), "a choice")
            runner.commit("a", "2")
            assertEquals("a t", runner.formState.value("t"), "the reader")
            runner.mouseUp("go")
            assertEquals("go t", runner.formState.value("t"), "calculateNow of a button")
        }
    }

    @Test
    fun other_events_keep_their_own_field_as_the_source(): TestResult = scriptTest {
        val log = "app.alert(event.name + ' ' + event.source.name);"
        val seen = ArrayList<String>()
        val pdf = formPdf(textField("a", "", "K" to log, "V" to log, "F" to log))
        PdfScriptRunner(PdfDocument.open(pdf), onAlert = { seen += it.message; 1 }).use { it.setFieldValue("a", "1") }
        assertEquals(listOf("Keystroke a", "Validate a", "Format a"), seen)
    }

    /** `net` starts the total and `note` nothing; `count` counts the rounds and never asks for the source. */
    private fun totals(script: String, extra: String = "", validate: String = ""): PdfDocument = PdfDocument.open(
        formPdf(
            textField("net", "10", "V" to validate), textField("note"),
            textField("total", "12", "C" to "globalThis.rounds = (globalThis.rounds || 0) + 1; $extra if (event.source && event.source.name === 'net') event.value = getField('net').value * 1.2;"),
            "/FT /Btn /Ff 65536 /T (go) /AA << /U ${jsAction(script)} >>",
            order = "6 0 R",
        ),
    )

    @Test
    fun each_field_that_a_script_sets_is_a_source(): TestResult = scriptTest {
        for (script in listOf(
            "getField('net').value = 50; getField('note').value = 'done';",
            "getField('note').value = 'busy'; getField('net').value = 50; getField('note').value = 'done';",
            "getField('net').value = 50; this.calculateNow();",
        )) PdfScriptRunner(totals(script)).use { runner ->
            runner.mouseUp("go")
            assertEquals("60", runner.formState.value("total"), script)
            assertEquals(emptyList(), runner.failures.map { it.message })
            assertEquals("2", runner.js("String(globalThis.rounds)"), "one round for each source: $script")
        }
        // A field that the validate script of another one sets is a source next to that one.
        PdfScriptRunner(totals("", validate = "getField('note').value = 'checked';", extra = "if (event.source.name === 'note') getField('note').value = 'counted';")).use { runner ->
            runner.setFieldValue("net", "50")
            assertEquals("60 counted", "${runner.formState.value("total")} ${runner.formState.value("note")}")
        }
    }

    @Test
    fun one_round_does_when_no_script_asks_for_the_source(): TestResult = scriptTest {
        val pdf = formPdf(
            textField("a"), textField("b"), textField("t", "", "C" to "globalThis.rounds = (globalThis.rounds || 0) + 1; event.value = getField('a').value + getField('b').value;"),
            "/FT /Btn /Ff 65536 /T (go) /AA << /U ${jsAction("getField('a').value = 'x'; getField('b').value = 'y';")} >>",
            order = "6 0 R",
        )
        PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
            runner.mouseUp("go")
            assertEquals("xy", runner.formState.value("t"))
            assertEquals("1", runner.js("String(globalThis.rounds)"))
        }
    }
}
