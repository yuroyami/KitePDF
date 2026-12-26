package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** A length that keeps its percentage apart, until the box that it is a part of is known. */
internal class CssLength(val px: Double, val percent: Double) {
    fun of(whole: Double): Double = px + percent * whole / 100
    fun mix(to: CssLength, p: Double): CssLength = CssLength(px + (to.px - px) * p, percent + (to.percent - percent) * p)

    companion object {
        val ZERO = CssLength(0.0, 0.0)

        fun parse(raw: String, fontSize: Double): CssLength? {
            val s = raw.trim()
            if (s.endsWith('%')) return s.dropLast(1).toDoubleOrNull()?.takeIf { it.isFinite() }?.let { CssLength(0.0, it) }
            return SvgImage.lengthOrNull(s, SvgUnits(fontSize))?.takeIf { it.isFinite() }?.let { CssLength(it, 0.0) }
        }
    }
}

/**
 * One function of a CSS transform list, in a form that mixes with another of its kind (CSS
 * Transforms 1, 12, and 2 for the functions in space, whose part on the page is taken).
 */
internal class CssTransformItem(val kind: Kind, val numbers: DoubleArray, val x: CssLength = CssLength.ZERO, val y: CssLength = CssLength.ZERO) {
    /** The turns are in degrees. [TURN_X] and [TURN_Y] turn out of the page, which narrows what is seen. */
    enum class Kind { TRANSLATE, SCALE, ROTATE, SKEW_X, SKEW_Y, SKEW, TURN_X, TURN_Y, MATRIX }

    fun matrix(width: Double, height: Double): KiteMatrix {
        fun rad(i: Int) = numbers[i] * PI / 180
        return when (kind) {
            Kind.TRANSLATE -> KiteMatrix.translation(x.of(width), y.of(height))
            Kind.SCALE -> KiteMatrix.scaling(numbers[0], numbers[1])
            Kind.ROTATE -> KiteMatrix(cos(rad(0)), sin(rad(0)), -sin(rad(0)), cos(rad(0)), 0.0, 0.0)
            Kind.SKEW_X -> KiteMatrix(1.0, 0.0, tan(rad(0)), 1.0, 0.0, 0.0)
            Kind.SKEW_Y -> KiteMatrix(1.0, tan(rad(0)), 0.0, 1.0, 0.0, 0.0)
            Kind.SKEW -> KiteMatrix(1.0, tan(rad(1)), tan(rad(0)), 1.0, 0.0, 0.0)
            Kind.TURN_X -> KiteMatrix.scaling(1.0, cos(rad(0)))
            Kind.TURN_Y -> KiteMatrix.scaling(cos(rad(0)), 1.0)
            Kind.MATRIX -> KiteMatrix(numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5])
        }
    }

    /** The function of the same kind that does nothing. */
    fun nothing(): CssTransformItem = CssTransformItem(
        kind,
        when (kind) {
            Kind.SCALE -> doubleArrayOf(1.0, 1.0)
            Kind.MATRIX -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            else -> DoubleArray(numbers.size)
        },
    )
}

internal object CssTransform {

    /**
     * Reads a `transform` value, or null when it is in error. `none` is the empty list. An attribute's
     * numbers without units pass too. A [lenient] reading, for the attribute, is never null: a function
     * in error goes by the plain numbers in it, or does nothing.
     */
    fun parse(raw: String, fontSize: Double, lenient: Boolean = false): List<CssTransformItem>? {
        val s = raw.trim()
        if (s == "none" || s.isEmpty()) return emptyList()
        val out = ArrayList<CssTransformItem>()
        var i = 0
        while (i < s.length) {
            val open = s.indexOf('(', i)
            val close = s.indexOf(')', if (lenient && open >= 0) open else i)
            if (open < 0 || close < open) return if (lenient) out else null
            var name = s.substring(i, open).trim(' ', '\t', '\n', '\r', ',').lowercase()
            if (lenient) name = name.takeLastWhile { !it.isWhitespace() && it != ',' }
            val text = s.substring(open + 1, close)
            val item = arguments(text)?.let { item(name, it, fontSize) } ?: if (lenient) plainly(name, text, fontSize) else return null
            if (item != null) out += item
            i = close + 1
            while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++
        }
        return out
    }

    /** The function [name] with the numbers in [text] that it can take, whatever stands between them, or null for none. */
    private fun plainly(name: String, text: String, fontSize: Double): CssTransformItem? {
        val numbers = SvgImage.numbers(text).map { it.toString() }
        val most = when (name) {
            "matrix" -> 6
            "rotate" -> if (numbers.size >= 3) 3 else 1
            "translate", "scale" -> 2
            else -> 1
        }
        return if (numbers.isEmpty()) null else item(name, numbers.take(most), fontSize)
    }

    /** The arguments in [text]: numbers with their units, and a comma or white space or, as in a path, nothing between them. Null for anything else. */
    private fun arguments(text: String): List<String>? {
        val out = ArrayList<String>()
        var i = 0
        fun space() { while (i < text.length && text[i].isWhitespace()) i++ }
        space()
        while (i < text.length) {
            val from = i
            i = SvgImage.numberEnd(text, i)
            if (i == from) return null
            while (i < text.length && (text[i].isLetter() || text[i] == '%')) i++
            out += text.substring(from, i)
            space()
            if (i < text.length && text[i] == ',') {
                i++
                space()
                if (i == text.length) return null
            }
        }
        return out
    }

    /** An angle in degrees. A number without a unit counts as degrees. */
    fun angle(raw: String): Double? {
        val s = raw.trim().lowercase()
        val unit = s.takeLastWhile { it.isLetter() }
        val v = s.dropLast(unit.length).toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return when (unit) {
            "", "deg" -> v
            "rad" -> v * 180 / PI
            "grad" -> v * 0.9
            "turn" -> v * 360
            else -> null
        }
    }

    private fun number(raw: String): Double? =
        (if (raw.endsWith('%')) raw.dropLast(1).toDoubleOrNull()?.div(100) else raw.toDoubleOrNull())?.takeIf { it.isFinite() }

    private fun item(name: String, args: List<String>, fontSize: Double): CssTransformItem? {
        fun translate(x: String?, y: String?): CssTransformItem? = CssTransformItem(
            CssTransformItem.Kind.TRANSLATE, DoubleArray(0),
            if (x == null) CssLength.ZERO else CssLength.parse(x, fontSize) ?: return null,
            if (y == null) CssLength.ZERO else CssLength.parse(y, fontSize) ?: return null,
        )
        fun numbers(kind: CssTransformItem.Kind, vararg v: Double?): CssTransformItem? =
            if (v.any { it == null }) null else CssTransformItem(kind, DoubleArray(v.size) { v[it]!! })
        fun arg(i: Int): String = args.getOrElse(i) { "" }
        return when (name) {
            "translate" -> if (args.size > 2) null else translate(arg(0), args.getOrNull(1))
            "translatex" -> translate(arg(0), null)
            "translatey" -> translate(null, arg(0))
            "translate3d" -> translate(arg(0), arg(1))
            "translatez", "perspective" -> translate(null, null)
            "scale" -> if (args.size > 2) null else numbers(CssTransformItem.Kind.SCALE, number(arg(0)), number(args.getOrElse(1) { arg(0) }))
            "scale3d" -> numbers(CssTransformItem.Kind.SCALE, number(arg(0)), number(arg(1)))
            "scalex" -> numbers(CssTransformItem.Kind.SCALE, number(arg(0)), 1.0)
            "scaley" -> numbers(CssTransformItem.Kind.SCALE, 1.0, number(arg(0)))
            "scalez" -> numbers(CssTransformItem.Kind.SCALE, 1.0, 1.0)
            "rotate" -> {
                val turn = numbers(CssTransformItem.Kind.ROTATE, angle(arg(0))) ?: return null
                // The attribute may name a centre, and the function is then a matrix in CSS (CSS Transforms 1, 7.1).
                if (args.size == 1) turn else if (args.size != 3) null else {
                    val cx = number(args[1]) ?: return null
                    val cy = number(args[2]) ?: return null
                    val m = KiteMatrix.translation(cx, cy).concat(turn.matrix(0.0, 0.0).concat(KiteMatrix.translation(-cx, -cy)))
                    ofMatrix(m)
                }
            }
            "rotatez" -> numbers(CssTransformItem.Kind.ROTATE, angle(arg(0)))
            "rotatex" -> numbers(CssTransformItem.Kind.TURN_X, angle(arg(0)))
            "rotatey" -> numbers(CssTransformItem.Kind.TURN_Y, angle(arg(0)))
            "rotate3d" -> {
                val x = number(arg(0)) ?: return null
                val y = number(arg(1)) ?: return null
                val z = number(arg(2)) ?: return null
                val a = angle(arg(3)) ?: return null
                val kind = when {
                    x == 0.0 && y == 0.0 -> CssTransformItem.Kind.ROTATE
                    y == 0.0 && z == 0.0 -> CssTransformItem.Kind.TURN_X
                    x == 0.0 && z == 0.0 -> CssTransformItem.Kind.TURN_Y
                    else -> return null
                }
                numbers(kind, if (x + y + z < 0) -a else a)
            }
            "skewx" -> numbers(CssTransformItem.Kind.SKEW_X, angle(arg(0)))
            "skewy" -> numbers(CssTransformItem.Kind.SKEW_Y, angle(arg(0)))
            "skew" -> numbers(CssTransformItem.Kind.SKEW, angle(arg(0)), if (args.size > 1) angle(args[1]) else 0.0)
            "matrix" -> if (args.size != 6) null else numbers(CssTransformItem.Kind.MATRIX, *Array(6) { number(args[it]) })
            "matrix3d" -> if (args.size != 16) null else numbers(CssTransformItem.Kind.MATRIX, *Array(6) { number(args[intArrayOf(0, 1, 4, 5, 12, 13)[it]]) })
            else -> null
        }
    }

    /** The value of `translate`, `rotate` or `scale` (CSS Transforms 2, 5) as the function that it stands for, or null when it is in error. */
    fun property(name: String, raw: String, fontSize: Double): List<CssTransformItem>? {
        val s = raw.trim().lowercase()
        if (s == "none") return emptyList()
        val words = s.split(SPACES)
        return when (name) {
            // The third value goes out of the page.
            "translate", "scale" -> if (words.size > 3) null else item(name, words.take(2), fontSize)
            else -> {
                val turn = words.singleOrNull { it.last().isLetter() && it.length > 1 } ?: words.singleOrNull() ?: return null
                val axis = words - turn
                when (axis.size) {
                    0 -> item("rotate", listOf(turn), fontSize)
                    1 -> if (axis[0] in AXES) item("rotate" + axis[0], listOf(turn), fontSize) else null
                    3 -> item("rotate3d", axis + turn, fontSize)
                    else -> null
                }
            }
        }?.let(::listOf)
    }

    /**
     * Whether a style sheet may give [name] the value [raw]. The numbers of a `transform` may be without
     * units, as in the attribute and as librsvg reads them. Those of the other properties may not, as in
     * CSS, where only a zero needs none.
     */
    fun isValid(name: String, raw: String): Boolean {
        val s = raw.trim().lowercase()
        if (s in WIDE) return true
        fun lengths() = s.split(SPACES).all { w -> w.toDoubleOrNull().let { it == null || it == 0.0 } }
        return when (name) {
            "transform" -> parse(s, 16.0) != null
            "transform-origin" -> origin(s, 16.0) != null && lengths()
            "transform-box" -> s in BOXES
            "translate" -> property(name, s, 16.0) != null && lengths()
            "rotate" -> property(name, s, 16.0) != null && (s == "none" || s.split(SPACES).any { it.length > 1 && it.last().isLetter() })
            else -> property(name, s, 16.0) != null
        }
    }

    /** [m] around the [origin] in [box], whose corner is where the origin counts from (CSS Transforms 1, 5 and 6). */
    fun around(m: KiteMatrix, origin: Pair<CssLength, CssLength>?, box: SvgBox): KiteMatrix {
        val x = box.x + (origin?.first?.of(box.width) ?: 0.0)
        val y = box.y + (origin?.second?.of(box.height) ?: 0.0)
        if (x == 0.0 && y == 0.0) return m
        return KiteMatrix.translation(x, y).concat(m).concat(KiteMatrix.translation(-x, -y))
    }

    /** The origin of a box of CSS. That of every other element of an SVG is its corner (CSS Transforms 1, 6). */
    val CENTRE: Pair<CssLength, CssLength> = CssLength(0.0, 50.0) to CssLength(0.0, 50.0)

    /** The keywords that every property takes. */
    val WIDE: Set<String> = setOf("inherit", "initial", "unset", "revert", "revert-layer")
    private val BOXES = setOf("view-box", "fill-box", "stroke-box", "content-box", "border-box")
    private val AXES = setOf("x", "y", "z")
    private val SPACES = Regex("\\s+")

    fun ofMatrix(m: KiteMatrix): CssTransformItem = CssTransformItem(CssTransformItem.Kind.MATRIX, doubleArrayOf(m.a, m.b, m.c, m.d, m.e, m.f))

    fun matrixOf(list: List<CssTransformItem>, width: Double, height: Double): KiteMatrix {
        var m = KiteMatrix.IDENTITY
        for (item in list) m = m.concat(item.matrix(width, height))
        return m
    }

    /**
     * The list [p] of the way from [a] to [b] (CSS Transforms 1, 11): function by function while the
     * kinds agree, a missing one as one that does nothing, and from the first two that differ on as
     * two matrices. [width] and [height] are those of the reference box.
     */
    fun mix(a: List<CssTransformItem>, b: List<CssTransformItem>, p: Double, width: Double, height: Double): List<CssTransformItem> {
        val out = ArrayList<CssTransformItem>()
        val n = max(a.size, b.size)
        for (i in 0 until n) {
            val from = a.getOrNull(i) ?: b[i].nothing()
            val to = b.getOrNull(i) ?: a[i].nothing()
            if (from.kind != to.kind) {
                out += ofMatrix(mix(matrixOf(a.drop(i), width, height), matrixOf(b.drop(i), width, height), p))
                return out
            }
            out += if (from.kind == CssTransformItem.Kind.MATRIX) ofMatrix(mix(from.matrix(width, height), to.matrix(width, height), p)) else CssTransformItem(
                from.kind, DoubleArray(from.numbers.size) { from.numbers[it] + (to.numbers[it] - from.numbers[it]) * p },
                from.x.mix(to.x, p), from.y.mix(to.y, p),
            )
        }
        return out
    }

    /** The parts of a matrix that mix one by one: it is a move, a turn, a slant along x and a scale (CSS Transforms 2, 11). */
    private class Parts(val x: Double, val y: Double, var sx: Double, var sy: Double, var angle: Double, val slant: Double)

    private fun parts(m: KiteMatrix): Parts? {
        val det = m.a * m.d - m.b * m.c
        if (det == 0.0) return null
        var sx = sqrt(m.a * m.a + m.b * m.b)
        // A matrix that mirrors turns over the axis that it moves least.
        if (det < 0 && m.a < m.d) sx = -sx
        val sy = det / sx
        return Parts(m.e, m.f, sx, sy, atan2(m.b / sx, m.a / sx) * 180 / PI, (m.a * m.c + m.b * m.d) / (sx * sy))
    }

    private fun mix(a: KiteMatrix, b: KiteMatrix, p: Double): KiteMatrix {
        if (p == 0.0) return a
        if (p == 1.0) return b
        // A matrix that flattens has no parts, so the two change over half way.
        val x = parts(a) ?: return if (p < 0.5) a else b
        val y = parts(b) ?: return if (p < 0.5) a else b
        // One mirrored in x and one in y are the same but for half a turn.
        if ((x.sx < 0 && y.sy < 0) || (x.sy < 0 && y.sx < 0)) { x.sx = -x.sx; x.sy = -x.sy; x.angle += if (x.angle < 0) 180 else -180 }
        // Turns the short way round.
        if (x.angle == 0.0) x.angle = 360.0
        if (y.angle == 0.0) y.angle = 360.0
        if (abs(x.angle - y.angle) > 180) if (x.angle > y.angle) x.angle -= 360 else y.angle -= 360
        fun at(u: Double, v: Double) = u + (v - u) * p
        val turn = at(x.angle, y.angle) * PI / 180
        return KiteMatrix.translation(at(x.x, y.x), at(x.y, y.y))
            .concat(KiteMatrix(cos(turn), sin(turn), -sin(turn), cos(turn), 0.0, 0.0))
            .concat(KiteMatrix(1.0, 0.0, at(x.slant, y.slant), 1.0, 0.0, 0.0))
            .concat(KiteMatrix.scaling(at(x.sx, y.sx), at(x.sy, y.sy)))
    }

    /** The two lengths of `transform-origin`, or null when it is in error. */
    fun origin(raw: String, fontSize: Double): Pair<CssLength, CssLength>? {
        val words = raw.trim().lowercase().split(' ', '\t', '\n', ',').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 3) return null
        var x: CssLength? = null
        var y: CssLength? = null
        val rest = ArrayList<CssLength>()
        val centre = CssLength(0.0, 50.0)
        for (w in words.take(2)) when (w) {
            "left" -> x = CssLength.ZERO
            "right" -> x = CssLength(0.0, 100.0)
            "top" -> y = CssLength.ZERO
            "bottom" -> y = CssLength(0.0, 100.0)
            "center" -> rest += centre
            else -> rest += CssLength.parse(w, fontSize) ?: return null
        }
        for (v in rest) if (x == null) x = v else if (y == null) y = v else return null
        return (x ?: centre) to (y ?: centre)
    }
}
