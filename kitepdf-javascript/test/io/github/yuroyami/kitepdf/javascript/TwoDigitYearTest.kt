package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** `util.scand` puts a two-digit year below 50 in this century and the rest in the last, as MuPDF and pdf.js do (#1279). */
class TwoDigitYearTest {

    @Test
    fun a_two_digit_year_from_50_up_is_in_the_twentieth_century(): TestResult = scriptTest {
        for ((typed, year) in listOf("01/05/24" to "2024", "01/05/49" to "2049", "01/05/50" to "1950", "01/05/85" to "1985")) {
            assertEquals("$year-01-05", evalInDocument("util.printd('yyyy-mm-dd', util.scand('mm/dd/yy', '$typed'))"), typed)
        }
        assertEquals("1999", evalInDocument("String(util.scand('yy', '99').getFullYear())"))
        assertEquals("2085", evalInDocument("String(util.scand('mm/dd/yyyy', '01/05/2085').getFullYear())"))
    }

    @Test
    fun a_field_shows_the_right_century(): TestResult = scriptTest {
        val pdf = formPdf(textField("d", "", "F" to "AFDate_FormatEx('mm/dd/yyyy')"))
        PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
            runner.setFieldValue("d", "1/5/85")
            assertEquals("01/05/1985", runner.formState.formattedValue("d"))
        }
    }
}
