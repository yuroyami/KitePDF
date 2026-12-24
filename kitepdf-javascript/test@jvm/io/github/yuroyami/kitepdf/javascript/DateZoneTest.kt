package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

/** A date with no time is a local date in every time zone (#1259). */
class DateZoneTest {

    @Test
    fun an_iso_date_keeps_its_day() {
        val before = TimeZone.getDefault()
        try {
            for (zone in listOf("America/New_York", "UTC", "Asia/Tokyo")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                val pdf = formPdf(textField("d", "", "K" to "AFDate_KeystrokeEx('mm/dd/yyyy')", "F" to "AFDate_FormatEx('mm/dd/yyyy')"))
                PdfScriptRunner(PdfDocument.open(pdf)).use { runner ->
                    val offset = -TimeZone.getDefault().getOffset(1_705_276_800_000L) / 60_000
                    assertEquals("$offset", runner.js("String(new Date(2024, 0, 15).getTimezoneOffset())"), "the scripts run in $zone")
                    runner.setFieldValue("d", "2024-01-15")
                    assertEquals("01/15/2024", runner.formState.formattedValue("d"), zone)
                    assertEquals("15", runner.js("String(util.scand('mm/dd/yyyy', '2024-01-15').getDate())"), zone)
                }
            }
        } finally {
            TimeZone.setDefault(before)
        }
    }
}
