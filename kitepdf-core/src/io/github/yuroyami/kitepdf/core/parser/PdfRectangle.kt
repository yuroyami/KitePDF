package io.github.yuroyami.kitepdf.core.parser

import io.github.yuroyami.kitepdf.core.KiteRectangle

/**
 * Parse a 4-element PDF rectangle array. Tolerant: a non-numeric entry
 * defaults to 0.0 rather than throwing (lenient salvage). For arrays
 * whose entries may be indirect references, route through the page's
 * box reader instead, which resolves each coordinate.
 *
 * Corners are normalised on the way out, per §7.9.5.
 */
public fun KiteRectangle.Companion.fromPdfArray(arr: PdfArray): KiteRectangle {
    require(arr.size >= 4) { "Rectangle needs 4 numbers, got ${arr.size}" }
    fun n(i: Int): Double = when (val v = arr[i]) {
        is PdfReal -> v.value
        is PdfInt -> v.value.toDouble()
        else -> 0.0
    }
    return KiteRectangle(n(0), n(1), n(2), n(3)).normalized()
}
