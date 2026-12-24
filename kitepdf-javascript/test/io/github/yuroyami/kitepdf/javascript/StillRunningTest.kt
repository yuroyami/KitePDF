package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** The time that `onStillRunning` takes to answer is no time of the script (#1273). */
class StillRunningTest {

    /**
     * Runs a script that reads the time [reads] times, a millisecond each, under a budget of 200 ms, and
     * answers each question after [wait] ms. Gives the script's time before each question, and the runner.
     */
    private fun run(reads: Int, documentBudget: Long = 0, wait: Long = 400, answer: Boolean = true): Pair<List<Long>, PdfScriptRunner> {
        var now = 0L
        var answeredAt = 0L
        val gaps = ArrayList<Long>()
        val policy = PdfScriptPolicy(
            budgetMillis = 200, documentBudgetMillis = documentBudget,
            onStillRunning = {
                gaps += now - answeredAt
                now += wait
                answeredAt = now
                answer
            },
        )
        val runner = PdfScriptRunner(PdfDocument.open(formPdf(textField("t"))), policy = policy, clock = { ++now })
        runner.js("0;")
        answeredAt = now
        runner.js("for (var i = 0; i < $reads; i++) { new Date(); for (var j = 0; j < 3000; j++) {} } getField('t').value = 'done';")
        return gaps to runner
    }

    @Test
    fun a_true_answer_gives_a_whole_budget(): TestResult = scriptTest {
        val (gaps, runner) = run(reads = 1200)
        runner.use {
            assertTrue(gaps.size >= 2, "$gaps")
            assertTrue(gaps.all { it in 200..260 }, "$gaps")
            assertEquals("done", runner.formState.value("t"))
        }
    }

    @Test
    fun the_wait_is_not_taken_from_the_documents_budget(): TestResult = scriptTest {
        val (gaps, runner) = run(reads = 60, documentBudget = 3000, wait = 4000)
        runner.use {
            assertTrue(gaps.isNotEmpty())
            assertEquals("done", runner.formState.value("t"), "$gaps ${runner.failures}")
        }
    }

    @Test
    fun a_false_answer_stops_the_script(): TestResult = scriptTest {
        val (gaps, runner) = run(reads = 100_000, answer = false)
        runner.use {
            assertEquals(1, gaps.size)
            assertEquals("", runner.formState.value("t"))
        }
    }
}
