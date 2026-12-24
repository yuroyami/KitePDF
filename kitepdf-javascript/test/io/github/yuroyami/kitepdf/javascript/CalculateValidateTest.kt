package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** A calculated value goes through its field's validate script before it is stored (#1243). */
class CalculateValidateTest {

    /** What `t` holds and how many alerts came after `a` is set to [a]. */
    private fun totalFor(a: String, validate: String): String {
        var alerts = 0
        val pdf = formPdf(
            textField("a", "0"),
            textField("t", "0", "C" to "event.value = getField('a').value * 10", "V" to validate),
            order = "5 0 R",
        )
        return PdfScriptRunner(PdfDocument.open(pdf), onAlert = { alerts++; 1 }).use { runner ->
            runner.setFieldValue("a", a)
            "${runner.formState.value("t")} alerts=$alerts"
        }
    }

    @Test
    fun a_refused_value_leaves_the_old_one(): TestResult = scriptTest {
        assertEquals("0 alerts=1", totalFor("50", "AFRange_Validate(false, 0, true, 100);"))
    }

    @Test
    fun a_value_in_the_range_is_stored(): TestResult = scriptTest {
        assertEquals("70 alerts=0", totalFor("7", "AFRange_Validate(false, 0, true, 100);"))
    }

    @Test
    fun a_value_the_script_rewrites_is_stored(): TestResult = scriptTest {
        assertEquals("100 alerts=0", totalFor("50", "if (event.value > 100) event.value = 100;"))
    }
}
