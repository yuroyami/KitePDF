package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** The five scripts of a document's own life, `/AA` of the catalog (ISO 32000-1, 12.6.3, Table 197; #1252). */
class DocumentEventTest {

    private val log = jsAction("console.println(event.type + ' ' + event.name);")

    private fun form(close: String = log): PdfDocument = PdfDocument.open(
        formPdf(textField("version", "1"), catalog = "/AA << /WS $log /DS $log /WP $log /DP $log /WC $close >>"),
    )

    @Test
    fun each_event_runs_its_script(): TestResult = scriptTest {
        val lines = ArrayList<String>()
        PdfScriptRunner(form(), onConsole = { lines += it }).use { runner ->
            for (event in listOf(PdfDocumentEvent.WillSave, PdfDocumentEvent.DidSave, PdfDocumentEvent.WillPrint)) {
                assertTrue(runner.runDocumentEvent(event).isEmpty())
            }
            runner.documentEvent(PdfDocumentEvent.DidPrint)
            runner.documentEvent(PdfDocumentEvent.WillClose)
        }
        assertEquals(listOf("Doc WillSave", "Doc DidSave", "Doc WillPrint", "Doc DidPrint", "Doc WillClose"), lines)
    }

    @Test
    fun an_event_of_a_document_without_scripts_opens_no_engine(): TestResult = scriptTest {
        PdfScriptRunner(PdfDocument.open(formPdf(textField("version", "1")))).use { runner ->
            for (event in PdfDocumentEvent.entries) assertTrue(runner.runDocumentEvent(event).isEmpty())
        }
    }

    @Test
    fun closing_the_runner_runs_the_close_script_once(): TestResult = scriptTest {
        val lines = ArrayList<String>()
        val runner = PdfScriptRunner(form(), onConsole = { lines += it })
        runner.documentOpened()
        runner.close()
        runner.close()
        assertEquals(listOf("Doc WillClose"), lines)

        lines.clear()
        PdfScriptRunner(form(), onConsole = { lines += it }).use {
            it.documentOpened()
            it.runDocumentEvent(PdfDocumentEvent.WillClose)
        }
        assertEquals(listOf("Doc WillClose"), lines, "the host ran it before")

        lines.clear()
        PdfScriptRunner(form(), onConsole = { lines += it }).use { it.setFieldValue("version", "2") }
        assertEquals(emptyList(), lines, "the document never opened")
    }

    @Test
    fun a_close_script_changes_the_form_and_asks_the_reader_nothing(): TestResult = scriptTest {
        var asked = 0
        val close = jsAction("getField('version').value = 'closed ' + app.alert('Sure?');")
        val runner = PdfScriptRunner(form(close), onAlert = { asked++; 4 })
        runner.documentOpened()
        runner.close()
        assertEquals("closed 1", runner.formState.value("version"))
        assertEquals(0, asked)
    }

    @Test
    fun a_close_script_that_never_ends_stops(): TestResult = scriptTest {
        var now = 0L
        // The clock moves when the script asks for the time, so the test does not wait.
        val runner = PdfScriptRunner(form(jsAction("while (true) new Date();")), policy = PdfScriptPolicy.LONG_RUNNING, clock = { now += 10; now })
        runner.documentOpened()
        runner.close()
        assertTrue(runner.failures.any { "interrupted" in it.message.orEmpty() }, "${runner.failures}")
    }
}
