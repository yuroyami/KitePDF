package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** `AFSpecial_Keystroke` refuses an unfinished number when the reader leaves the field, and only then (#1272). */
class SpecialKeystrokeTest {

    private fun runner(style: Int, onAlert: () -> Unit = {}) = PdfScriptRunner(
        PdfDocument.open(formPdf(textField("f", "", "K" to "AFSpecial_Keystroke($style)"))),
        onAlert = { onAlert(); 1 },
    )

    @Test
    fun a_commit_takes_a_whole_number_only(): TestResult = scriptTest {
        for ((style, value, accepted) in listOf(
            Triple(0, "12", false), Triple(0, "12345", true), Triple(0, "abcde", false),
            Triple(1, "1234", false), Triple(1, "12345", false), Triple(1, "12345-6789", true), Triple(1, "123456789", true),
            Triple(2, "55", false), Triple(2, "(((-))", false), Triple(2, "5551234567", true), Triple(2, "(555) 123-4567", true), Triple(2, "555-1234", true),
            Triple(3, "1", false), Triple(3, "123456789", true), Triple(3, "123-45-6789", true),
            Triple(0, "", true), Triple(1, "", true), Triple(2, "", true), Triple(3, "", true),
        )) {
            var alerts = 0
            runner(style) { alerts++ }.use { runner ->
                assertEquals(accepted, runner.setFieldValue("f", value), "style $style, '$value'")
                assertEquals(if (accepted) value else "", runner.formState.value("f"), "style $style, '$value'")
                assertEquals(if (accepted) 0 else 1, alerts, "alerts for style $style, '$value'")
            }
        }
    }

    @Test
    fun typing_the_number_is_accepted_at_each_step(): TestResult = scriptTest {
        for ((style, value) in listOf(0 to "12345", 1 to "12345-6789", 2 to "5551234567", 3 to "123-45-6789")) {
            runner(style).use { runner ->
                for (i in value.indices) {
                    runner.formState.setValue("f", value.substring(0, i))
                    val typed = runner.keystroke("f", value[i].toString())
                    assertTrue(typed.accepted, "style $style after ${value.substring(0, i + 1)}")
                    assertEquals(value.substring(0, i + 1), typed.value)
                }
            }
        }
    }
}
