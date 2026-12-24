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
}
