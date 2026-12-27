package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.css.CssValues
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** One two-dimensional `transform` function (CSS Transforms 1, 13, #28). Lengths are in points, angles in degrees. */
internal sealed class CssTransform {
    class Translate(val x: CssOffset, val y: CssOffset) : CssTransform()
    class Scale(val x: Double, val y: Double) : CssTransform()
    class Rotate(val degrees: Double) : CssTransform()
    class Skew(val x: Double, val y: Double) : CssTransform()
    class Matrix(val m: KiteMatrix) : CssTransform()

    /** This function as a matrix, CSS y down, for a box of [w] by [h] that percentages refer to. */
    fun matrix(w: Double, h: Double): KiteMatrix = when (this) {
        is Translate -> KiteMatrix(1.0, 0.0, 0.0, 1.0, x.resolve(w), y.resolve(h))
        is Scale -> KiteMatrix(x, 0.0, 0.0, y, 0.0, 0.0)
        is Rotate -> {
            // Clockwise on screen, where y runs down.
            val r = degrees * PI / 180.0
            KiteMatrix(cos(r), sin(r), -sin(r), cos(r), 0.0, 0.0)
        }
        is Skew -> KiteMatrix(1.0, tan(y * PI / 180.0), tan(x * PI / 180.0), 1.0, 0.0, 0.0)
        is Matrix -> m
    }
}

/**
 * The matrix of [functions] with its origin at ([ox], [oy]), in the space of the box, y down: the
 * point p goes to origin + f1(f2(... (p - origin))), since the functions apply right to left.
 */
internal fun transformMatrix(functions: List<CssTransform>, w: Double, h: Double, ox: Double, oy: Double): KiteMatrix {
    var m = KiteMatrix.IDENTITY
    for (f in functions) m = m.concat(f.matrix(w, h))
    return KiteMatrix.translation(ox, oy).concat(m).concat(KiteMatrix.translation(-ox, -oy))
}

/** Reads `transform` and `transform-origin`. Lengths go through [length], which knows the element's font, with what a percentage counts from. */
internal class TransformParser(private val length: (String, Double) -> Double?) {

    /** A `transform` list, an empty list for `none`, or null when it does not read and the value is dropped. */
    fun transform(value: String): List<CssTransform>? {
        val v = value.trim()
        if (v.equals("none", ignoreCase = true)) return emptyList()
        val out = ArrayList<CssTransform>()
        var i = 0
        while (i < v.length) {
            if (v[i].isWhitespace()) { i++; continue }
            val open = v.indexOf('(', i)
            if (open < 0) return null
            // An argument can have parentheses of its own, as `calc()` does.
            val commas = arrayListOf(open)
            var close = open
            var depth = 0
            do {
                when (v[close]) { '(' -> depth++; ')' -> depth--; ',' -> if (depth == 1) commas += close }
                close++
            } while (depth > 0 && close < v.length)
            if (depth > 0) return null
            commas += --close
            val name = v.substring(i, open).trim().lowercase()
            val args = commas.zipWithNext { from, to -> v.substring(from + 1, to).trim() }.filter { it.isNotEmpty() }
            out += function(name, args) ?: return null
            i = close + 1
        }
        return out
    }

    /** The property `translate`, `rotate` or `scale` (CSS Transforms 2, 5), empty for `none`, or null when it does not read. */
    fun translate(value: String): List<CssTransform>? = own(value) { w -> if (w.size > 3 || w.size == 3 && length(w[2], 0.0) == null) null else function("translate", w.take(2)) }

    fun rotate(value: String): List<CssTransform>? = own(value) { w ->
        // The angle comes before or after its axis, a letter or three numbers.
        val at = w.indexOfLast { it != "0" && angle(it) != null }
        if (at != 0 && at != w.lastIndex) null else (w - w[at]).let { axis ->
            when (axis.size) {
                0 -> function("rotate", w)
                1 -> if (axis[0].lowercase() in AXES) function("rotate" + axis[0].lowercase(), listOf(w[at])) else null
                3 -> function("rotate3d", axis + w[at])
                else -> null
            }
        }
    }

    fun scale(value: String): List<CssTransform>? = own(value) { w -> if (w.size > 3 || w.size == 3 && number(w[2]) == null) null else function("scale", w.take(2)) }

    private fun own(value: String, read: (List<String>) -> CssTransform?): List<CssTransform>? {
        val v = value.trim()
        if (v.equals("none", ignoreCase = true)) return emptyList()
        // A function such as `calc()` is one word, with the spaces in it.
        val words = CssParser.splitTopLevel(v.replace(SPACES, " "), ' ').filter { it.isNotBlank() }
        return if (words.isEmpty()) null else read(words)?.let(::listOf)
    }

    private fun isMath(token: String): Boolean = MATH.any { token.startsWith(it, ignoreCase = true) }

    /** A number, or a share of 1 in percent. */
    private fun number(token: String): Double? = when {
        token.endsWith('%') -> token.dropLast(1).trim().toDoubleOrNull()?.div(100.0)
        isMath(token) && '%' in token -> if (UNIT.findAll(token).any { it.groupValues[1] != "%" }) null else length(token, 1.0)
        else -> CssValues.number(token)
    }

    private fun function(name: String, args: List<String>): CssTransform? {
        fun offset(s: String): CssOffset? =
            if (s.endsWith('%')) s.dropLast(1).trim().toDoubleOrNull()?.let { CssOffset(it / 100.0, true) }
            else length(s, 0.0)?.let { fixed -> if (isMath(s) && '%' in s) CssOffset(fixed, false) { length(s, it) } else CssOffset(fixed, false) }
        return when (name) {
            "translate" -> if (args.size in 1..2) CssTransform.Translate(offset(args[0]) ?: return null, args.getOrNull(1)?.let { offset(it) ?: return null } ?: CssOffset.ZERO) else null
            "translatex" -> args.singleOrNull()?.let { offset(it) }?.let { CssTransform.Translate(it, CssOffset.ZERO) }
            "translatey" -> args.singleOrNull()?.let { offset(it) }?.let { CssTransform.Translate(CssOffset.ZERO, it) }
            "scale" -> if (args.size in 1..2) {
                val x = number(args[0]) ?: return null
                CssTransform.Scale(x, args.getOrNull(1)?.let { number(it) ?: return null } ?: x)
            } else null
            "scalex" -> args.singleOrNull()?.let { number(it) }?.let { CssTransform.Scale(it, 1.0) }
            // What goes out of the page changes nothing in it, and a turn out of it narrows what is seen (CSS Transforms 2, 13).
            "translate3d" -> if (args.size == 3 && length(args[2], 0.0) != null) function("translate", args.take(2)) else null
            "translatez" -> args.singleOrNull()?.let { length(it, 0.0) }?.let { CssTransform.Translate(CssOffset.ZERO, CssOffset.ZERO) }
            "scale3d" -> if (args.size == 3 && number(args[2]) != null) function("scale", args.take(2)) else null
            "scalez" -> args.singleOrNull()?.let(::number)?.let { CssTransform.Scale(1.0, 1.0) }
            "rotatex" -> args.singleOrNull()?.let(::angle)?.let { CssTransform.Scale(1.0, cos(it * PI / 180.0)) }
            "rotatey" -> args.singleOrNull()?.let(::angle)?.let { CssTransform.Scale(cos(it * PI / 180.0), 1.0) }
            "rotate3d" -> {
                if (args.size != 4) return null
                val (x, y, z) = args.take(3).map { number(it) ?: return null }
                val turn = angle(args[3]) ?: return null
                when {
                    x == 0.0 && y == 0.0 -> CssTransform.Rotate(if (z == 0.0) 0.0 else if (z < 0) -turn else turn)
                    y == 0.0 && z == 0.0 -> function("rotatex", listOf(args[3]))
                    x == 0.0 && z == 0.0 -> function("rotatey", listOf(args[3]))
                    else -> null
                }
            }
            "scaley" -> args.singleOrNull()?.let { number(it) }?.let { CssTransform.Scale(1.0, it) }
            "rotate", "rotatez" -> args.singleOrNull()?.let { angle(it) }?.let { CssTransform.Rotate(it) }
            "skew" -> if (args.size in 1..2) CssTransform.Skew(angle(args[0]) ?: return null, args.getOrNull(1)?.let { angle(it) ?: return null } ?: 0.0) else null
            "skewx" -> args.singleOrNull()?.let { angle(it) }?.let { CssTransform.Skew(it, 0.0) }
            "skewy" -> args.singleOrNull()?.let { angle(it) }?.let { CssTransform.Skew(0.0, it) }
            "matrix" -> {
                val n = args.map { number(it) ?: return null }
                // The translation of matrix() is in CSS pixels.
                if (n.size == 6) CssTransform.Matrix(KiteMatrix(n[0], n[1], n[2], n[3], n[4] * 0.75, n[5] * 0.75)) else null
            }
            "matrix3d" -> if (args.size == 16) function("matrix", listOf(0, 1, 4, 5, 12, 13).map(args::get)) else null
            else -> null
        }
    }

    /** An angle in degrees: `deg`, `grad`, `rad` or `turn`, a bare 0, or a math function of them. */
    private fun angle(token: String): Double? {
        val t = token.trim().lowercase()
        if (isMath(t)) {
            if (UNIT.findAll(t).any { it.groupValues[1] !in ANGLES }) return null
            // The functions count angles as they count lengths, here with a point for each degree.
            return length(ANGLE.replace(t) { "${angle(it.value)}pt" }, 0.0)
        }
        fun num(suffix: String) = t.removeSuffix(suffix).trim().toDoubleOrNull()
        return when {
            t.endsWith("deg") -> num("deg")
            t.endsWith("grad") -> num("grad")?.times(0.9)
            t.endsWith("rad") -> num("rad")?.times(180.0 / PI)
            t.endsWith("turn") -> num("turn")?.times(360.0)
            t == "0" -> 0.0
            else -> null
        }
    }

    /** `transform-origin` with one or two values, keywords or offsets, as x then y. */
    fun origin(value: String, background: BackgroundParser): Pair<CssOffset, CssOffset>? =
        background.position(value.trim().split(' ').filter { it.isNotEmpty() }.take(2).joinToString(" "))

    private companion object {
        val SPACES = Regex("\\s+")
        val AXES = setOf("x", "y", "z")
        val MATH = listOf("calc(", "min(", "max(", "clamp(")
        val ANGLES = setOf("deg", "grad", "rad", "turn")
        val ANGLE = Regex("[0-9.]+(?:deg|grad|rad|turn)")

        /** The unit after a number. */
        val UNIT = Regex("[0-9.]([a-zA-Z]+|%)")
    }
}
