package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** Date fields and `util.scand` take dates that exist and match the format (#1251, #1259). */
class DateScanTest {

    /** What a date field of [format] stores, shows and alerts after the reader commits [typed]. */
    private fun commit(format: String, typed: String): String {
        var alerts = 0
        val pdf = formPdf(textField("d", "old", "K" to "AFDate_KeystrokeEx('$format')", "F" to "AFDate_FormatEx('$format')"))
        return PdfScriptRunner(PdfDocument.open(pdf), onAlert = { alerts++; 1 }).use { runner ->
            val stored = runner.setFieldValue("d", typed)
            assertEquals(emptyList(), runner.failures.map { it.message })
            if (!stored) "refused ${runner.formState.value("d")} $alerts" else "${runner.formState.formattedValue("d")} $alerts"
        }
    }

    private fun scan(format: String, text: String): String? =
        evalInDocument("(function (d) { return d === null ? 'null' : util.printd('yyyy-mm-dd HH:MM:ss', d); })(util.scand('$format', '$text'))")

    @Test
    fun a_date_that_does_not_exist_or_does_not_match_is_refused(): TestResult = scriptTest {
        for ((format, typed) in listOf(
            "mm/dd/yyyy" to "13/45/2024", "mm/dd/yyyy" to "02/30/2024", "mm/dd/yyyy" to "0/0/2024",
            "dd/mm/yyyy" to "12/31/2024", "HH:MM" to "25:99", "mm/dd/yy" to "01/02/2024abc",
            "dd/mm/yyyy" to "31.12.2024", "mm/dd/yyyy" to "hello", "mm/dd/yyyy" to "02/29/2023",
            "h:MM tt" to "13:00 pm", "mm/dd/yyyy" to "2024-13-01", "mm/dd/yyyy" to "Feb 30, 2024",
            "mmmm d, yyyy" to "Foo 5, 2024", "HH:MM" to "January 5, 2024",
        )) {
            assertEquals("refused old 1", commit(format, typed), "'$typed' under $format")
            assertEquals("null", scan(format, typed), "scand '$typed' under $format")
        }
    }

    @Test
    fun a_date_that_exists_is_taken_and_shown_in_the_format(): TestResult = scriptTest {
        for ((format, typed, shown) in listOf(
            Triple("mm/dd/yyyy", "02/29/2024", "02/29/2024"), Triple("mm/dd/yy", "12/25/1985", "12/25/85"),
            Triple("HH:MM", "23:59", "23:59"), Triple("h:MM tt", "12:05 am", "12:05 am"),
            Triple("mm/dd/yyyy", " 1/5/2024 ", "01/05/2024"), Triple("dd/mm/yyyy", "31/12/2024", "31/12/2024"),
            Triple("mmmm d, yyyy", "January 5, 2024", "January 5, 2024"), Triple("dddd, mmm d, yyyy", "Friday, Jan 5, 2024", "Friday, Jan 5, 2024"),
        )) assertEquals("$shown 0", commit(format, typed), "'$typed' under $format")
    }

    @Test
    fun a_date_written_in_another_usual_way_still_counts(): TestResult = scriptTest {
        for ((format, typed, shown) in listOf(
            Triple("mm/dd/yyyy", "2024-01-15", "01/15/2024"), Triple("mm/dd/yyyy", "2024-01-15T10:30", "01/15/2024"),
            Triple("mm/dd/yyyy", "Jan 15, 2024", "01/15/2024"), Triple("mm/dd/yyyy", "15 January 2024", "01/15/2024"),
            Triple("mm/dd/yyyy", "1/15/2024 10:30", "01/15/2024"), Triple("yyyy-mm-dd", "1/15/2024", "2024-01-15"),
            Triple("dd.mm.yyyy", "5/6/2024", "05.06.2024"), Triple("mmm-yy", "January 2024", "Jan-24"),
            Triple("dd/mm/yyyy", "5/1/85", "05/01/1985"),
            // What String(new Date()) gives, which a calculate script stores.
            Triple("mm/dd/yyyy", "Mon Jan 15 2024 12:00:00 GMT+0000 (Coordinated Universal Time)", "01/15/2024"),
        )) assertEquals("$shown 0", commit(format, typed), "'$typed' under $format")
    }

    /** Hyphens part the numbers as slashes do, in the order of the format; dots do not (#1251). */
    @Test
    fun numbers_with_hyphens_between_them_count_in_the_order_of_the_format(): TestResult = scriptTest {
        for ((format, typed, shown) in listOf(
            Triple("mm/dd/yyyy", "01-15-2024", "01/15/2024"), Triple("mm/dd/yyyy", "1-15-2024", "01/15/2024"),
            Triple("mm/dd/yyyy", "1-15-24 10:30", "01/15/2024"), Triple("dd/mm/yyyy", "15-1-2024", "15/01/2024"),
            Triple("d-mmm-yy", "5-1-2024", "5-Jan-24"),
        )) assertEquals("$shown 0", commit(format, typed), "'$typed' under $format")
        for ((format, typed) in listOf(
            "mm/dd/yyyy" to "13-45-2024", "mm/dd/yyyy" to "02-30-2024", "dd/mm/yyyy" to "12-31-2024", "mm/dd/yyyy" to "01.15.2024",
        )) assertEquals("refused old 1", commit(format, typed), "'$typed' under $format")
    }

    /** A calculate script sets a Date, whose text a time format reads for its time of day alone. */
    @Test
    fun a_time_format_reads_a_text_with_a_time_of_day(): TestResult = scriptTest {
        val pdf = formPdf(textField("t", "", "C" to "event.value = new Date(2024, 0, 15, 10, 30)", "F" to "AFTime_FormatEx('HH:MM')"), textField("a", "1"), order = "4 0 R")
        PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
            assertTrue(runner.setFieldValue("a", "2"))
            assertEquals("10:30", runner.formState.formattedValue("t"))
            assertEquals(emptyList(), runner.failures.map { it.message })
        }
        for ((format, typed, shown) in listOf(
            Triple("HH:MM", "2024-01-15T22:05", "22:05"), Triple("HH:MM", "1/15/2024 9:05 pm", "21:05"), Triple("HH:MM", "10:30:15", "10:30"),
            Triple("HH:MM", "9:05 pm", "21:05"), Triple("h:MM tt", "21:05", "9:05 pm"), Triple("HH:MM:ss", "9:05", "09:05:00"),
        )) assertEquals("$shown 0", commit(format, typed), "'$typed' under $format")
        for ((format, typed) in listOf(
            "HH:MM" to "2024-01-15", "HH:MM" to "1/15/2024", "HH:MM" to "10:30:99", "h:MM tt" to "25:00", "HH:MM" to "10:30abc", "HH:MM" to "noon",
        )) assertEquals("refused old 1", commit(format, typed), "'$typed' under $format")
    }

    /** The date of a PDF ends with the offset of its zone (ISO 32000-1, 7.9.4), which the numbered format 0 leaves out. */
    @Test
    fun a_pdf_date_with_a_zone_is_read(): TestResult = scriptTest {
        for (zone in listOf("", "Z", "Z00\\'00\\'", "-05\\'00\\'", "+01\\'00", "+0530", "-05")) {
            assertEquals("2024-01-15 10:30:00", scan("D:yyyymmddHHMMss", "D:20240115103000$zone"), "zone '$zone'")
        }
        for (tail in listOf("x", "-", "-05\\'00\\'x")) assertEquals("null", scan("D:yyyymmddHHMMss", "D:20240115103000$tail"), tail)
        assertEquals("null", scan("mm/dd/yyyy", "01/15/2024-05\\'00\\'"), "no other format takes a zone")
        val pdf = formPdf(textField("d")).decodeToString().replace("/Root 1 0 R", "/Root 1 0 R /Info << /ModDate (D:20240115103000-05'00') >>").encodeToByteArray()
        PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
            assertEquals("2024-01-15 10:30", runner.js("util.printd('yyyy-mm-dd HH:MM', util.scand(0, this.modDate))"))
        }
    }
}
