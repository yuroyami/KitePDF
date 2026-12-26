package io.github.yuroyami.kitepdf.core

/**
 * This number in digits, with a sign and a dot where it needs them and never an exponent, for the
 * formats that read none (ISO 32000-1, 7.3.3) and for those where one costs a character. It is
 * rounded to [fractionDigits], from 0 to 9, and trailing zeros are left out. A number that is not
 * finite becomes `0`. The text is the same on every target, which `toString` does not promise.
 */
@KiteRawApi
public fun Double.toPlainDecimal(fractionDigits: Int = 6): String {
    if (isNaN() || isInfinite()) return "0"
    val negative = this < 0.0
    val v = if (negative) -this else this
    val scale = SCALES[fractionDigits]
    // Scaled, a larger number would not fit in a Long. No coordinate is that large.
    if (v >= 1e18 / scale) return (if (negative) "-" else "") + v.toLong().toString()
    val scaled = (v * scale + 0.5).toLong()
    if (scaled == 0L) return "0"
    val whole = (scaled / scale).toString()
    val fraction = scaled % scale
    val sign = if (negative) "-" else ""
    if (fraction == 0L) return sign + whole
    return sign + whole + "." + fraction.toString().padStart(fractionDigits, '0').trimEnd('0')
}

private val SCALES = longArrayOf(1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000, 1_000_000_000)
