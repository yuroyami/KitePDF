package io.github.yuroyami.kitepdf.core.crypto

import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * A UTCTime (two-digit year, RFC 5280, 4.1.2.5.1) or a GeneralizedTime, with the zone that it was
 * written in: [zoneSign] is `Z`, `+` or `-`, and `+` with no offset when the text names no zone.
 */
@KiteRawApi
public class Asn1Time(
    public val year: Int, public val month: Int, public val day: Int,
    public val hour: Int, public val minute: Int, public val second: Int,
    public val zoneSign: Char, public val zoneHour: Int, public val zoneMinute: Int,
) {
    /** The seconds since 1970 in UTC, by the days-from-civil count of the proleptic Gregorian calendar. */
    public val seconds: Long
        get() {
            val y = year - if (month <= 2) 1 else 0
            val era = (if (y >= 0) y else y - 399) / 400
            val yoe = y - era * 400
            val mp = (month + 9) % 12
            val doy = (153 * mp + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            val days = era * 146097L + doe - 719468
            val offset = if (zoneSign == 'Z') 0 else (zoneHour * 3600 + zoneMinute * 60) * (if (zoneSign == '-') -1 else 1)
            return days * 86400 + hour * 3600 + minute * 60 + second - offset
        }

    @KiteRawApi
    public companion object {
        /** The time that [text] writes, or null when it does not read. */
        public fun parse(text: String?): Asn1Time? = runCatching {
            val t = text?.trim() ?: return null
            val digits = t.takeWhile { it in '0'..'9' }
            val full = when (digits.length) {
                10, 12 -> (if (digits.substring(0, 2).toInt() < 50) "20" else "19") + digits
                in 0..3 -> return null
                else -> digits
            }.padEnd(14, '0')
            val rest = t.substring(digits.length).dropWhile { it == '.' || it == ',' || it in '0'..'9' }
            val sign = rest.firstOrNull()?.takeIf { it == 'Z' || it == '+' || it == '-' }
            val zoned = sign == '+' || sign == '-'
            fun two(at: Int, range: IntRange) = full.substring(at, at + 2).toInt().coerceIn(range)
            Asn1Time(
                full.substring(0, 4).toInt(), two(4, 1..12), two(6, 1..31), two(8, 0..23), two(10, 0..59), two(12, 0..59),
                sign ?: '+', if (zoned) rest.substring(1, 3).toInt().coerceIn(0, 23) else 0, if (zoned) rest.substring(3, 5).toInt().coerceIn(0, 59) else 0,
            )
        }.getOrNull()
    }
}

/** [text], an ASN.1 time, as seconds since 1970 in UTC, or null when it does not read. */
@KiteRawApi
public fun asn1Seconds(text: String?): Long? = Asn1Time.parse(text)?.seconds
