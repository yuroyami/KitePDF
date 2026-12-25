package io.github.yuroyami.kitepdf.crypto.sig

import io.github.yuroyami.kitepdf.PdfDate
import io.github.yuroyami.kitepdf.core.crypto.Asn1Time

/** A UTCTime or a GeneralizedTime (RFC 5280, 4.1.2.5) as a [PdfDate], in the zone that it was written in. */
internal fun asn1Date(text: String?): PdfDate? =
    Asn1Time.parse(text)?.let { PdfDate(it.year, it.month, it.day, it.hour, it.minute, it.second, it.zoneSign, it.zoneHour, it.zoneMinute) }

/** [d] as seconds since 1970 in UTC. */
internal fun utcSeconds(d: PdfDate): Long =
    Asn1Time(d.year, d.month, d.day, d.hour, d.minute, d.second, d.tzSign, d.tzHour, d.tzMinute).seconds
