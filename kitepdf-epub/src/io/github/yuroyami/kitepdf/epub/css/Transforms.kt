package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.css.CssValues
import io.github.yuroyami.kitepdf.epub.script.CssMatrixParser
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** One `transform` function (CSS Transforms 1, 13, and 2, 13, #28, #1471). Lengths are in points, angles in degrees. */
internal sealed class CssTransform {
    class Translate(val x: CssOffset, val y: CssOffset, val z: Double = 0.0) : CssTransform()
    class Scale(val x: Double, val y: Double, val z: Double = 1.0) : CssTransform()
    class Rotate(val degrees: Double) : CssTransform()

    /** A turn about the axis ([x], [y], [z]). */
    class Turn(val x: Double, val y: Double, val z: Double, val degrees: Double) : CssTransform()
    class Skew(val x: Double, val y: Double) : CssTransform()
    class Matrix(val m: KiteMatrix) : CssTransform()

    /** The 16 numbers of `matrix3d()`, or of `perspective()`, column by column. */
    class Space(val m: DoubleArray) : CssTransform()

    /** True for a function that stays in the page. */
    val isFlat: Boolean get() = when (this) {
        is Translate -> z == 0.0
        is Scale -> z == 1.0
        is Turn, is Space -> false
        else -> true
    }

    /** This function, which [isFlat], as a matrix, CSS y down, for a box of [w] by [h] that percentages refer to. */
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
        is Turn, is Space -> flatten(inSpace(w, h))
    }

    /** This function as a matrix of space, column by column. */
    fun inSpace(w: Double, h: Double): DoubleArray = when (this) {
        is Turn -> CssMatrixParser.rotation(x, y, z, degrees)
        is Space -> m
        is Rotate -> CssMatrixParser.rotation(0.0, 0.0, 1.0, degrees)
        else -> matrix(w, h).let { f ->
            CssMatrixParser.IDENTITY.copyOf().also {
                it[0] = f.a; it[1] = f.b; it[4] = f.c; it[5] = f.d; it[12] = f.e; it[13] = f.f
                if (this is Translate) it[14] = z
                if (this is Scale) it[10] = z
            }
        }
    }
}

/** The product of [functions], which apply right to left, as a matrix of space for a box of [w] by [h]. */
internal fun matrixInSpace(functions: List<CssTransform>, w: Double, h: Double): DoubleArray =
    functions.fold(CssMatrixParser.IDENTITY) { m, f -> CssMatrixParser.multiply(m, f.inSpace(w, h)) }

/**
 * What the page, the plane at depth 0, shows of [m] seen from the front (CSS Transforms 2, 6). A page has no
 * perspective of its own, so a box in one is as large and as slanted all over as it is at its origin.
 */
private fun flatten(m: DoubleArray): KiteMatrix {
    val w = m[15]
    // Behind the eye.
    if (w <= 0.0) return NOWHERE
    val x = m[12] / w
    val y = m[13] / w
    return KiteMatrix((m[0] - x * m[3]) / w, (m[1] - y * m[3]) / w, (m[4] - x * m[7]) / w, (m[5] - y * m[7]) / w, x, y)
}

/** [functions] as a matrix of space for a box of [w] by [h], about ([ox], [oy], [oz]). */
internal fun spaceMatrix(functions: List<CssTransform>, w: Double, h: Double, ox: Double, oy: Double, oz: Double): DoubleArray {
    fun moved(sign: Double) = CssMatrixParser.IDENTITY.copyOf().also { it[12] = sign * ox; it[13] = sign * oy; it[14] = sign * oz }
    return CssMatrixParser.multiply(CssMatrixParser.multiply(moved(1.0), matrixInSpace(functions, w, h)), moved(-1.0))
}

/**
 * How a box that [own] moves in space shows inside the boxes [around] it, which keep it in their space and which the
 * page shows moved by [shown] (CSS Transforms 2, 5). The canvas is in the plane of those boxes already, so this
 * is the rest of the way. A box that turns its back to the reader shows nothing with [hidesBack]. Null when the boxes
 * around stand on their edge and show nothing.
 */
internal fun matrixInside(around: DoubleArray, shown: KiteMatrix, own: DoubleArray, hidesBack: Boolean): KiteMatrix? {
    val space = CssMatrixParser.multiply(around, own)
    return if (determinant(own) == 0.0 || hidesBack && showsBack(space)) NOWHERE else shown.invert()?.concat(flatten(space))
}

/** Shows nothing. */
private val NOWHERE = KiteMatrix(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)

/**
 * The matrix of [functions] with its origin at ([ox], [oy]), in the space of the box, y down: the
 * point p goes to origin + f1(f2(... (p - origin))), since the functions apply right to left. A box that turns its
 * back to the reader shows nothing with [hidesBack], `backface-visibility: hidden` (CSS Transforms 2, 10). It turns
 * with the boxes [around] it that keep it in their space. [oz] is how far the origin stands before the page.
 */
internal fun transformMatrix(functions: List<CssTransform>, w: Double, h: Double, ox: Double, oy: Double, hidesBack: Boolean = false, around: List<CssTransform> = emptyList(), oz: Double = 0.0): KiteMatrix {
    var m = KiteMatrix.IDENTITY
    if (hidesBack && around.isNotEmpty() && showsBack(matrixInSpace(around + functions, w, h))) m = NOWHERE
    else if (functions.all { it.isFlat }) for (f in functions) m = m.concat(f.matrix(w, h))
    // The functions of space work together: one can turn back what another turned out of the page.
    else {
        val space = spaceMatrix(functions, w, h, 0.0, 0.0, oz)
        // A box without depth or on its edge shows nothing (CSS Transforms 1, 3).
        m = if (determinant(space) == 0.0 || hidesBack && around.isEmpty() && showsBack(space)) NOWHERE else flatten(space)
    }
    return KiteMatrix.translation(ox, oy).concat(m).concat(KiteMatrix.translation(-ox, -oy))
}

/** Whether the front of a box that [m] moves faces away: the depth of its normal has turned round. */
private fun showsBack(m: DoubleArray): Boolean = minor(m, 2, 2) * determinant(m) < 0.0

private fun determinant(m: DoubleArray): Double = (0..3).sumOf { col -> (if (col % 2 == 0) 1 else -1) * m[col * 4] * minor(m, col, 0) }

/** The determinant of [m] without one column and one row. */
private fun minor(m: DoubleArray, skipCol: Int, skipRow: Int): Double {
    val c = (0..3).filter { it != skipCol }
    val r = (0..3).filter { it != skipRow }
    fun at(i: Int, j: Int) = m[c[i] * 4 + r[j]]
    return at(0, 0) * (at(1, 1) * at(2, 2) - at(1, 2) * at(2, 1)) - at(1, 0) * (at(0, 1) * at(2, 2) - at(0, 2) * at(2, 1)) +
        at(2, 0) * (at(0, 1) * at(1, 2) - at(0, 2) * at(1, 1))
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
    fun translate(value: String): List<CssTransform>? = own(value) { w -> if (w.size > 3) null else function(if (w.size == 3) "translate3d" else "translate", w) }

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

    fun scale(value: String): List<CssTransform>? = own(value) { w -> if (w.size > 3) null else function(if (w.size == 3) "scale3d" else "scale", w) }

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

    private fun offset(s: String): CssOffset? =
        if (s.endsWith('%')) s.dropLast(1).trim().toDoubleOrNull()?.let { CssOffset(it / 100.0, true) }
        else length(s, 0.0)?.let { fixed -> if (isMath(s) && '%' in s) CssOffset(fixed, false) { length(s, it) } else CssOffset(fixed, false) }

    private fun function(name: String, args: List<String>): CssTransform? {
        // A percentage has nothing to count from out of the page.
        fun depth(s: String): Double? = if ('%' in s) null else length(s, 0.0)
        return when (name) {
            "translate" -> if (args.size in 1..2) CssTransform.Translate(offset(args[0]) ?: return null, args.getOrNull(1)?.let { offset(it) ?: return null } ?: CssOffset.ZERO) else null
            "translatex" -> args.singleOrNull()?.let { offset(it) }?.let { CssTransform.Translate(it, CssOffset.ZERO) }
            "translatey" -> args.singleOrNull()?.let { offset(it) }?.let { CssTransform.Translate(CssOffset.ZERO, it) }
            "scale" -> if (args.size in 1..2) {
                val x = number(args[0]) ?: return null
                CssTransform.Scale(x, args.getOrNull(1)?.let { number(it) ?: return null } ?: x)
            } else null
            "scalex" -> args.singleOrNull()?.let { number(it) }?.let { CssTransform.Scale(it, 1.0) }
            "translate3d" -> if (args.size == 3) CssTransform.Translate(offset(args[0]) ?: return null, offset(args[1]) ?: return null, depth(args[2]) ?: return null) else null
            "translatez" -> args.singleOrNull()?.let(::depth)?.let { CssTransform.Translate(CssOffset.ZERO, CssOffset.ZERO, it) }
            "scale3d" -> if (args.size == 3) CssTransform.Scale(number(args[0]) ?: return null, number(args[1]) ?: return null, number(args[2]) ?: return null) else null
            "scalez" -> args.singleOrNull()?.let(::number)?.let { CssTransform.Scale(1.0, 1.0, it) }
            "rotatex" -> args.singleOrNull()?.let(::angle)?.let { CssTransform.Turn(1.0, 0.0, 0.0, it) }
            "rotatey" -> args.singleOrNull()?.let(::angle)?.let { CssTransform.Turn(0.0, 1.0, 0.0, it) }
            "rotate3d" -> {
                if (args.size != 4) return null
                val (x, y, z) = args.take(3).map { CssValues.number(it) ?: return null }
                val turn = angle(args[3]) ?: return null
                if (x == 0.0 && y == 0.0) CssTransform.Rotate(if (z == 0.0) 0.0 else if (z < 0) -turn else turn) else CssTransform.Turn(x, y, z, turn)
            }
            "perspective" -> args.singleOrNull()?.let {
                // A depth below one pixel counts as one, and `none` as no perspective (CSS Transforms 2, 13.1).
                val d = if (it.equals("none", ignoreCase = true)) Double.POSITIVE_INFINITY else depth(it)?.takeIf { d -> d >= 0.0 } ?: return null
                CssTransform.Space(CssMatrixParser.IDENTITY.copyOf().also { m -> m[11] = -1.0 / maxOf(d, 0.75) })
            }
            "scaley" -> args.singleOrNull()?.let { number(it) }?.let { CssTransform.Scale(1.0, it) }
            "rotate", "rotatez" -> args.singleOrNull()?.let { angle(it) }?.let { CssTransform.Rotate(it) }
            "skew" -> if (args.size in 1..2) CssTransform.Skew(angle(args[0]) ?: return null, args.getOrNull(1)?.let { angle(it) ?: return null } ?: 0.0) else null
            "skewx" -> args.singleOrNull()?.let { angle(it) }?.let { CssTransform.Skew(it, 0.0) }
            "skewy" -> args.singleOrNull()?.let { angle(it) }?.let { CssTransform.Skew(0.0, it) }
            "matrix" -> {
                val n = args.map { CssValues.number(it) ?: return null }
                // The translation of matrix() is in CSS pixels.
                if (n.size == 6) CssTransform.Matrix(KiteMatrix(n[0], n[1], n[2], n[3], n[4] * 0.75, n[5] * 0.75)) else null
            }
            "matrix3d" -> {
                val n = args.map { CssValues.number(it) ?: return null }
                if (n.size == 16) CssTransform.Space(DoubleArray(16) { if (it in 12..14) n[it] * 0.75 else if (it == 3 || it == 7 || it == 11) n[it] / 0.75 else n[it] }) else null
            }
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
        background.position(CssParser.splitTopLevel(value.trim().replace(SPACES, " "), ' ').filter { it.isNotEmpty() }.take(2), ::offset)

    /** The third value of `transform-origin`, how far the origin stands before the page, or null when it does not read. */
    fun originDepth(value: String): Double? {
        val words = CssParser.splitTopLevel(value.trim().replace(SPACES, " "), ' ').filter { it.isNotEmpty() }
        return if (words.size < 3) 0.0 else words[2].takeIf { words.size == 3 && '%' !in it }?.let { length(it, 0.0) }
    }

    private companion object {
        val SPACES = Regex("\\s+")
        val AXES = setOf("x", "y", "z")
        val MATH = listOf("calc(", "min(", "max(", "clamp(")
        val ANGLES = setOf("deg", "grad", "rad", "turn")
        val ANGLE = Regex("[0-9.]+(?:e[+-]?[0-9]+)?(?:deg|grad|rad|turn)")

        /** The unit after a number. */
        val UNIT = Regex("[0-9.](?:[eE][+-]?[0-9]+)?([a-zA-Z]+|%)")
    }
}
