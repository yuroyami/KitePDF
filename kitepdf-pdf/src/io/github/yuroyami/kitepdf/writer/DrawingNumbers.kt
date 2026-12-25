package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/* The numbers of a drawing in a content stream. A page of numbers is most of the file, so each is as short as it can be. */

/** This number with at most [digits] decimals, and without the zero before the dot (ISO 32000-1, 7.3.3). */
internal fun Double.short(digits: Int): String {
    val s = toPlainDecimal(digits)
    return when {
        s.startsWith("0.") -> s.substring(1)
        s.startsWith("-0.") -> "-" + s.substring(2)
        else -> s
    }
}

/** This number as [short] writes it. */
internal fun Double.rounded(digits: Int): Double = if (isFinite()) toPlainDecimal(digits).toDouble() else 0.0

/** This number with about seven digits that count, for the entries of a matrix, which can be tiny. */
internal fun Double.precise(): String {
    var digits = 5
    var limit = 1.0
    while (digits < 9 && abs(this) < limit) { digits++; limit /= 10 }
    return short(digits)
}

/** How many decimals the coordinates of a drawing need whose longer side is [size]: a millionth of it. */
internal fun digitsFor(size: Double): Int {
    var digits = 7
    var s = 0.1
    while (digits > 1 && s < size) { digits--; s *= 10 }
    return digits
}

internal fun outward(v: Double, digits: Int, up: Boolean): Double {
    var scale = 1.0
    repeat(digits) { scale *= 10 }
    // What lies on a line of the grid stays there.
    return if (up) ceil(v * scale - 1e-4) / scale else floor(v * scale + 1e-4) / scale
}

internal val pdfTrue: PdfBoolean = PdfBoolean(true)

/** [v] as an integer where it is one, so that a dictionary stays short. */
internal fun pdfNumber(v: Double): PdfObject = if (v == floor(v) && abs(v) < 1e9) PdfInt(v.toLong()) else PdfReal(v)

internal fun pdfNumbers(vararg v: Double): PdfArray = PdfArray(v.map(::pdfNumber))

/** How much the matrix enlarges, as the side of a square of the same area. */
internal val KiteMatrix.enlarges: Double get() = sqrt(abs(a * d - b * c))

/** Whether the matrix turns, moves, mirrors and scales, and does nothing that would make an ellipse of a circle. */
internal val KiteMatrix.keepsShape: Boolean
    get() {
        val x = a * a + b * b
        val y = c * c + d * d
        return abs(x - y) <= 1e-6 * (x + y) && abs(a * c + b * d) <= 1e-6 * (x + y)
    }

internal fun KiteMatrix.scaledBy(s: Double): KiteMatrix = KiteMatrix(a * s, b * s, c * s, d * s, e, f)
