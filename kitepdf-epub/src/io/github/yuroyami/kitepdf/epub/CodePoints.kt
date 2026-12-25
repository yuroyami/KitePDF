package io.github.yuroyami.kitepdf.epub

/** The code point at [index] of [text]: a surrogate pair reads as one character (#319). */
internal fun codePointAt(text: CharSequence, index: Int): Int {
    val high = text[index]
    if (high.isHighSurrogate() && index + 1 < text.length) {
        val low = text[index + 1]
        if (low.isLowSurrogate()) return 0x10000 + ((high.code - 0xD800) shl 10) + (low.code - 0xDC00)
    }
    return high.code
}

/** Appends [cp] to [out] as one or two UTF-16 chars. */
internal fun appendCodePoint(out: StringBuilder, cp: Int) {
    if (cp < 0x10000) { out.append(cp.toChar()); return }
    val v = cp - 0x10000
    out.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
}

/** The number of UTF-16 chars that [cp] takes. */
internal fun charCount(cp: Int): Int = if (cp >= 0x10000) 2 else 1

/** How many code points [text] holds, a surrogate pair as one. */
internal fun codePointCount(text: CharSequence): Int {
    var n = 0
    var i = 0
    while (i < text.length) {
        i += charCount(codePointAt(text, i))
        n++
    }
    return n
}

/** The code points of [text], a surrogate pair as one. */
internal fun codePointsOf(text: CharSequence): IntArray {
    val out = IntArray(text.length)
    var n = 0
    var i = 0
    while (i < text.length) {
        val cp = codePointAt(text, i)
        out[n++] = cp
        i += charCount(cp)
    }
    return if (n == out.size) out else out.copyOf(n)
}

/** East Asian Width F, W or H and not Hangul: the characters a segment break vanishes between (CSS Text 3, 4.1.3). */
internal fun eastAsianNoSpace(cp: Int): Boolean =
    (FontMetrics.isWide(cp) || cp in 0xFF61..0xFFDC || cp in 0xFFE8..0xFFEE) && !hangul(cp)

private fun hangul(cp: Int): Boolean =
    cp in 0x1100..0x11FF || cp in 0x3130..0x318F || cp in 0xA960..0xA97F || cp in 0xAC00..0xD7FF || cp in 0xFFA0..0xFFDC
