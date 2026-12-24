package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** A trigger performs its action and every action that `/Next` chains after it (ISO 32000-1, 12.6.2; #1278). */
class ActionChainTest {

    private val first = "getField('t').value = 'first';"
    private val second = "getField('t').value += ' second';"

    /** One chain for the open action, the page's open action and the mouse up event of the button `go`. */
    private fun form(chain: String, extra: String = "<< >>"): PdfDocument = PdfDocument.open(
        pdfOf(
            "<< /Type /Catalog /Pages 2 0 R /OpenAction $chain /AcroForm << /Fields [4 0 R 5 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 400 400] >>",
            "<< /Type /Page /Parent 2 0 R /Annots [4 0 R 5 0 R] /AA << /O $chain >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (t) /V (old) /DV (old) /Rect [0 0 90 20] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Btn /Ff 65536 /T (go) /Rect [0 30 90 50] /AA << /U $chain >> >>",
            extra,
        ),
    )

    private suspend fun check(chain: String, expected: String, extra: String = "<< >>", requests: List<PdfScriptRequest> = emptyList()) {
        for ((trigger, run) in listOf<Pair<String, suspend (PdfScriptRunner) -> Unit>>(
            "document open" to { it.documentOpened() },
            "page open" to { it.pageOpened(0) },
            "mouse up" to { it.mouseUp("go") },
        )) {
            val asked = ArrayList<PdfScriptRequest>()
            PdfScriptRunner(form(chain, extra), onRequest = { asked += it }).use { runner ->
                run(runner)
                assertEquals(expected, runner.formState.value("t"), "$trigger of $chain")
                assertTrue(runner.failures.isEmpty(), "${runner.failures}")
                assertEquals(if (trigger == "document open") requests.filter { it !is PdfScriptRequest.GoTo } else requests, asked, trigger)
            }
        }
    }

    @Test
    fun a_script_after_a_go_to_runs(): TestResult = scriptTest {
        check("<< /S /GoTo /D [3 0 R /Fit] /Next ${jsAction("getField('t').value = 'ran';")} >>", "ran", requests = listOf(PdfScriptRequest.GoTo(0, null)))
    }

    @Test
    fun scripts_in_a_chain_run_in_order(): TestResult = scriptTest {
        check(jsAction(first, jsAction(second)), "first second")
        check(jsAction(first, "[${jsAction(second)} ${jsAction(second)}]"), "first second second")
    }

    @Test
    fun a_chain_that_points_back_at_itself_stops(): TestResult = scriptTest {
        check("6 0 R", "first second", extra = jsAction(first, jsAction(second, "6 0 R")))
    }

    @Test
    fun a_reset_and_a_request_are_performed_too(): TestResult = scriptTest {
        check(jsAction(first, "<< /S /ResetForm >>"), "old")
        check(
            jsAction(first, "<< /S /URI /URI (https://example.com/) /Next << /S /Named /N /Print >> >>"), "first",
            requests = listOf(PdfScriptRequest.LaunchUrl("https://example.com/"), PdfScriptRequest.Print),
        )
    }

    @Test
    fun a_hide_action_hides_what_it_names(): TestResult = scriptTest {
        for ((target, hide) in listOf("(t)" to true, "4 0 R" to true, "[(t) (none)]" to true, "(t)" to false)) {
            PdfScriptRunner(form("<< /S /Hide /T $target ${if (hide) "" else "/H false"} >>")).use { runner ->
                if (!hide) runner.formState.setHidden("t", true)
                runner.mouseUp("go")
                assertEquals(hide, runner.formState.isHidden("t"), "$target, hide $hide")
            }
        }
    }
}
