package io.github.yuroyami.kitepdf.core

/**
 * A date and time in UTC, for the formats that write one. A writer takes the time from its caller,
 * so that the same input gives the same file, and [now] is for the caller that wants the clock.
 */
@KiteRawApi
public class CivilTime(
    public val year: Int, public val month: Int, public val day: Int,
    public val hour: Int, public val minute: Int, public val second: Int,
) {
    /** The form that XML Schema calls `dateTime` and W3C-DTF, whole seconds in UTC: `2026-12-24T09:30:00Z`. */
    override fun toString(): String = "${year.toString().padStart(4, '0')}-${two(month)}-${two(day)}T${two(hour)}:${two(minute)}:${two(second)}Z"

    private fun two(v: Int) = v.toString().padStart(2, '0')

    @KiteRawApi
    public companion object {
        /** The time [epochSeconds] after the start of 1970 (Howard Hinnant's days-to-civil). */
        public fun of(epochSeconds: Long): CivilTime {
            val days = epochSeconds.floorDiv(86_400L)
            val seconds = (epochSeconds - days * 86_400L).toInt()
            val z = days + 719_468L
            val era = z.floorDiv(146_097L)
            val dayOfEra = z - era * 146_097L
            val yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
            val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
            val mp = (5 * dayOfYear + 2) / 153
            val day = (dayOfYear - (153 * mp + 2) / 5 + 1).toInt()
            val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
            val year = (yearOfEra + era * 400 + if (month <= 2) 1 else 0).toInt()
            return CivilTime(year, month, day, seconds / 3600, (seconds / 60) % 60, seconds % 60)
        }

        /** The clock of the device. */
        @OptIn(kotlin.time.ExperimentalTime::class)
        public fun now(): CivilTime = of(kotlin.time.Clock.System.now().epochSeconds)
    }
}
