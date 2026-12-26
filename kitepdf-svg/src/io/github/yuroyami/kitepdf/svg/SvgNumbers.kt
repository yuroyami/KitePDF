package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The namespaces that the writers name. */
internal const val SVG_NS: String = "http://www.w3.org/2000/svg"
internal const val XLINK_NS: String = "http://www.w3.org/1999/xlink"

/** The `id`s of one file: those that are in use, and new ones that are not. */
internal class SvgIds(private val start: String = "") {
    private val taken = HashSet<String>()
    private val last = HashMap<String, Int>()

    /** Notes [id], and says whether it was free. */
    fun take(id: String): Boolean = taken.add(id)

    operator fun contains(id: String): Boolean = id in taken

    /** A free id that starts with [prefix], such as `clip3`. */
    fun next(prefix: String): String {
        var n = last[prefix] ?: 0
        while (true) {
            val id = start + prefix + ++n
            if (taken.add(id)) { last[prefix] = n; return id }
        }
    }
}

/** A length of a page of points, where a thousandth of a unit does not show. */
internal fun Double.n(): String = toPlainDecimal(3)

/** The digits after the dot that keep a length to a thousandth of a unit after a scale by [scale]. */
internal fun digitsUnder(scale: Double): Int =
    if (scale > 0.0 && scale.isFinite()) (3 + ceil(log10(scale) - 1e-9).toInt()).coerceIn(0, 9) else 3

/** A matrix as `transform` takes it: `translate(x y)` where it only moves, and `matrix(...)` with [digits] that count. */
internal fun KiteMatrix.toTransform(digits: Int = 6): String {
    fun sum(v: Double) = v.toPlainDecimal(4)
    if (a == 1.0 && b == 0.0 && c == 0.0 && d == 1.0) return "translate(${sum(e)} ${sum(f)})"
    val most = maxOf(abs(a), abs(b), maxOf(abs(c), abs(d)))
    val places = if (most > 0.0 && most.isFinite()) (digits - ceil(log10(most)).toInt()).coerceIn(2, 9) else digits
    fun part(v: Double) = v.toPlainDecimal(places)
    return "matrix(${part(a)} ${part(b)} ${part(c)} ${part(d)} ${sum(e)} ${sum(f)})"
}

/** How much a length grows under this matrix: exact when it scales all directions alike. */
internal val KiteMatrix.meanScale: Double get() = sqrt(abs(a * d - b * c))

/** `#1c2d3e`, or `#abc` where that says the same. */
internal fun RgbColor.toHex(): String {
    fun level(v: Double) = if (v.isNaN()) 0 else (v.coerceIn(0.0, 1.0) * 255).roundToInt()
    val digits = intArrayOf(level(r), level(g), level(b))
    val out = StringBuilder(7).append('#')
    if (digits.all { it % 17 == 0 }) for (d in digits) out.append(HEX[d / 17])
    else for (d in digits) out.append(HEX[d shr 4]).append(HEX[d and 15])
    return out.toString()
}

private const val HEX = "0123456789abcdef"

/** The keyword of Compositing and Blending 1, 5.2. */
internal val KiteBlendMode.css: String
    get() = when (this) {
        KiteBlendMode.Normal -> "normal"
        KiteBlendMode.Multiply -> "multiply"
        KiteBlendMode.Screen -> "screen"
        KiteBlendMode.Overlay -> "overlay"
        KiteBlendMode.Darken -> "darken"
        KiteBlendMode.Lighten -> "lighten"
        KiteBlendMode.ColorDodge -> "color-dodge"
        KiteBlendMode.ColorBurn -> "color-burn"
        KiteBlendMode.HardLight -> "hard-light"
        KiteBlendMode.SoftLight -> "soft-light"
        KiteBlendMode.Difference -> "difference"
        KiteBlendMode.Exclusion -> "exclusion"
        KiteBlendMode.Hue -> "hue"
        KiteBlendMode.Saturation -> "saturation"
        KiteBlendMode.Color -> "color"
        KiteBlendMode.Luminosity -> "luminosity"
        // Compositing and Blending 2, 6.1.
        KiteBlendMode.Plus -> "plus-lighter"
    }
