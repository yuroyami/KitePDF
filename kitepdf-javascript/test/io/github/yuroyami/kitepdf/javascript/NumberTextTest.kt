package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** A text with no number is no amount, and the letters after a number are not part of it (#1276). */
class NumberTextTest {

    @Test
    fun afMakeNumber_reads_the_number_a_text_starts_with(): TestResult = scriptTest {
        for ((text, expected) in listOf(
            "N/A" to "null", "TBD" to "null", "?" to "null", "-" to "null", "none" to "null", "Free" to "null", "" to "null",
            "5 pieces" to "5", "12 each" to "12", "3 m2" to "3", "12 USD" to "12", "1e3 kg" to "1000",
            "\$5" to "5", "-\$1,234.50" to "-1234.5", "\$-5" to "-5", "1,234.56" to "1234.56", "1e3" to "1000", "2.5E-1" to "0.25",
            "3,5" to "3.5", "1 234.5" to "1234.5", ".5" to "0.5", "5." to "5", "10-20" to "null", "1.2.3" to "null",
        )) assertEquals(expected, evalInDocument("String(AFMakeNumber('$text'))"), "'$text'")
    }

    @Test
    fun a_formatted_field_shows_nothing_for_a_text_without_a_number(): TestResult = scriptTest {
        for ((format, expected) in listOf("AFNumber_Format(2, 0, 0, 0, '\$', true)" to "\$25.00", "AFPercent_Format(2, 0)" to "2,500.00%")) {
            val pdf = formPdf(
                textField("n", "0"),
                textField("ratio", "", "C" to "var n = Number(getField('n').value); event.value = n === 0 ? 'N/A' : 100 / n;", "F" to format),
                textField("sum", "", "C" to "AFSimple_Calculate('SUM', ['n', 'ratio'])"),
                order = "5 0 R 6 0 R",
            )
            PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
                runner.setFieldValue("n", "0")
                assertEquals("N/A", runner.formState.value("ratio"))
                assertEquals("", runner.formattedValue("ratio"), format)
                assertEquals("0", runner.formState.value("sum"), "a text counts as 0 in a sum")
                runner.setFieldValue("n", "4")
                assertEquals(expected, runner.formattedValue("ratio"), format)
            }
        }
    }
}
