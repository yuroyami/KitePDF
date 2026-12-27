package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.css.CssValues
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** A length that keeps its percentage apart, until the box that it is a part of is known. A [math] function of it has no two parts. */
internal class CssLength(val px: Double, val percent: Double, private val math: ((Double) -> Double)? = null) {
    /** Whether the length depends on the box. */
    val isShare: Boolean get() = percent != 0.0 || math != null

    fun of(whole: Double): Double = math?.invoke(whole) ?: (px + percent * whole / 100)
    fun mix(to: CssLength, p: Double): CssLength =
        if (math != null || to.math != null) CssLength(0.0, 0.0) { of(it) + (to.of(it) - of(it)) * p }
        else CssLength(px + (to.px - px) * p, percent + (to.percent - percent) * p)

    companion object {
        val ZERO = CssLength(0.0, 0.0)

        fun parse(raw: String, fontSize: Double): CssLength? {
            val s = raw.trim()
            if (s.endsWith('%')) return s.dropLast(1).toDoubleOrNull()?.takeIf { it.isFinite() }?.let { CssLength(0.0, it) }
            if (s.endsWith(')')) {
                val units = SvgUnits(fontSize)
                val fixed = SvgImage.lengthOrNull(s, units, 0.0)?.takeIf { it.isFinite() } ?: return null
                return CssLength(fixed, 0.0, if ('%' in s) { whole -> SvgImage.lengthOrNull(s, units, whole) ?: fixed } else null)
            }
            return SvgImage.lengthOrNull(s, SvgUnits(fontSize))?.takeIf { it.isFinite() }?.let { CssLength(it, 0.0) }
        }
    }
}

/**
 * One function of a CSS transform list, in a form that mixes with another of its kind (CSS
 * Transforms 1, 12, and 2 for the functions in space, whose part on the page is taken).
 */
internal class CssTransformItem(val kind: Kind, val numbers: DoubleArray, val x: CssLength = CssLength.ZERO, val y: CssLength = CssLength.ZERO) {
    /**
     * The turns are in degrees. [TURN] has its axis before its angle, and [SPACE] the 16 numbers of a matrix, column
     * by column. [LIFT] moves out of the page after its move in it, and [DEPTH] has what the distance of the eye divides.
     */
    enum class Kind { TRANSLATE, LIFT, SCALE, SCALE_3D, ROTATE, SKEW_X, SKEW_Y, SKEW, TURN, DEPTH, MATRIX, SPACE }

    /** Whether the function stays in the page. */
    val isFlat: Boolean get() = kind != Kind.LIFT && kind != Kind.SCALE_3D && kind != Kind.TURN && kind != Kind.DEPTH && kind != Kind.SPACE

    fun matrix(width: Double, height: Double): KiteMatrix {
        fun rad(i: Int) = numbers[i] * PI / 180
        return when (kind) {
            Kind.TRANSLATE -> KiteMatrix.translation(x.of(width), y.of(height))
            Kind.SCALE -> KiteMatrix.scaling(numbers[0], numbers[1])
            Kind.ROTATE -> KiteMatrix(cos(rad(0)), sin(rad(0)), -sin(rad(0)), cos(rad(0)), 0.0, 0.0)
            Kind.SKEW_X -> KiteMatrix(1.0, 0.0, tan(rad(0)), 1.0, 0.0, 0.0)
            Kind.SKEW_Y -> KiteMatrix(1.0, tan(rad(0)), 0.0, 1.0, 0.0, 0.0)
            Kind.SKEW -> KiteMatrix(1.0, tan(rad(1)), tan(rad(0)), 1.0, 0.0, 0.0)
            Kind.MATRIX -> KiteMatrix(numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5])
            Kind.LIFT, Kind.SCALE_3D, Kind.TURN, Kind.DEPTH, Kind.SPACE -> CssTransform.flatten(inSpace(width, height))
        }
    }

    /** The function as a matrix of space, column by column (CSS Transforms 2, 13). */
    fun inSpace(width: Double, height: Double): DoubleArray {
        val out = DoubleArray(16) { if (it % 5 == 0) 1.0 else 0.0 }
        when (kind) {
            Kind.LIFT -> { out[12] = x.of(width); out[13] = y.of(height); out[14] = numbers[0] }
            Kind.SCALE_3D -> for (i in 0..2) out[i * 5] = numbers[i]
            Kind.DEPTH -> out[11] = -numbers[0]
            Kind.SPACE -> return numbers
            Kind.TURN -> {
                val long = sqrt(numbers[0] * numbers[0] + numbers[1] * numbers[1] + numbers[2] * numbers[2])
                if (long == 0.0) return out
                val axis = DoubleArray(3) { numbers[it] / long }
                val s = sin(numbers[3] * PI / 180)
                val c = cos(numbers[3] * PI / 180)
                for (col in 0..2) for (row in 0..2) out[col * 4 + row] = axis[col] * axis[row] * (1 - c) + when {
                    col == row -> c
                    (col + 1) % 3 == row -> axis[3 - col - row] * s
                    else -> -axis[3 - col - row] * s
                }
            }
            else -> matrix(width, height).let { out[0] = it.a; out[1] = it.b; out[4] = it.c; out[5] = it.d; out[12] = it.e; out[13] = it.f }
        }
        return out
    }

    /** The function of the same kind that does nothing. */
    fun nothing(): CssTransformItem = CssTransformItem(
        kind,
        when (kind) {
            Kind.SCALE -> doubleArrayOf(1.0, 1.0)
            Kind.SCALE_3D -> doubleArrayOf(1.0, 1.0, 1.0)
            Kind.TURN -> doubleArrayOf(numbers[0], numbers[1], numbers[2], 0.0)
            Kind.SPACE -> DoubleArray(16) { if (it % 5 == 0) 1.0 else 0.0 }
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
            val close = if (lenient) s.indexOf(')', maxOf(open, 0)) else closing(s, open)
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

    /** Where the parenthesis at [open] closes, after those in it, or -1. */
    private fun closing(s: String, open: Int): Int {
        if (open < 0) return -1
        var depth = 0
        for (k in open until s.length) if (s[k] == '(') depth++ else if (s[k] == ')' && --depth == 0) return k
        return -1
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
            if (i == from) {
                // A math function, or `none`.
                while (i < text.length && text[i].isLetter()) i++
                if (i == from) return null
                if (i < text.length && text[i] == '(') i = closing(text, i) + 1
                if (i <= from) return null
            }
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
        if (s.endsWith(')')) {
            // The shared reader counts lengths, so a degree is a point here.
            if (UNIT.findAll(s).any { it.groupValues[1] !in ANGLES }) return null
            return CssValues.length(ANGLE.replace(s) { "${angle(it.value)}pt" }, 0.0, 0.0, 0.0)?.takeIf { it.isFinite() }
        }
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

    private fun plain(raw: String): Double? = (if (raw.endsWith(')')) CssValues.number(raw) else raw.toDoubleOrNull())?.takeIf { it.isFinite() }

    /** A number, or a share of 1 in percent. */
    private fun number(raw: String): Double? = when {
        raw.endsWith('%') -> raw.dropLast(1).toDoubleOrNull()?.div(100)?.takeIf { it.isFinite() }
        raw.endsWith(')') && '%' in raw -> if (UNIT.findAll(raw).any { it.groupValues[1] != "%" }) null else CssValues.length(raw, 0.0, 0.0, 1.0)?.takeIf { it.isFinite() }
        else -> plain(raw)
    }

    private fun item(name: String, args: List<String>, fontSize: Double): CssTransformItem? {
        fun translate(x: String?, y: String?): CssTransformItem? = CssTransformItem(
            CssTransformItem.Kind.TRANSLATE, DoubleArray(0),
            if (x == null) CssLength.ZERO else CssLength.parse(x, fontSize) ?: return null,
            if (y == null) CssLength.ZERO else CssLength.parse(y, fontSize) ?: return null,
        )
        fun numbers(kind: CssTransformItem.Kind, vararg v: Double?): CssTransformItem? =
            if (v.any { it == null }) null else CssTransformItem(kind, DoubleArray(v.size) { v[it]!! })
        fun arg(i: Int): String = args.getOrElse(i) { "" }
        fun turn(x: Double?, y: Double?, z: Double?, a: Double?): CssTransformItem? = numbers(CssTransformItem.Kind.TURN, x, y, z, a)
        // A percentage has nothing to count from out of the page.
        fun depth(s: String): Double? = CssLength.parse(s, fontSize)?.takeIf { !it.isShare }?.px
        return when (name) {
            "translate" -> if (args.size > 2) null else translate(arg(0), args.getOrNull(1))
            "translatex" -> translate(arg(0), null)
            "translatey" -> translate(null, arg(0))
            "translate3d" -> if (args.size != 3) null else translate(arg(0), arg(1))?.let { lifted(it, depth(arg(2)) ?: return null) }
            "translatez" -> if (args.size != 1) null else translate(null, null)?.let { lifted(it, depth(arg(0)) ?: return null) }
            // A depth below one pixel counts as one (CSS Transforms 2, 13.1).
            "perspective" -> if (arg(0).equals("none", ignoreCase = true)) numbers(CssTransformItem.Kind.DEPTH, 0.0)
                else numbers(CssTransformItem.Kind.DEPTH, depth(arg(0))?.takeIf { it >= 0 }?.let { 1 / max(it, 1.0) })
            "scale" -> if (args.size > 2) null else numbers(CssTransformItem.Kind.SCALE, number(arg(0)), number(args.getOrElse(1) { arg(0) }))
            "scale3d" -> numbers(CssTransformItem.Kind.SCALE_3D, number(arg(0)), number(arg(1)), number(arg(2)))
            "scalex" -> numbers(CssTransformItem.Kind.SCALE, number(arg(0)), 1.0)
            "scaley" -> numbers(CssTransformItem.Kind.SCALE, 1.0, number(arg(0)))
            "scalez" -> numbers(CssTransformItem.Kind.SCALE_3D, 1.0, 1.0, number(arg(0)))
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
            "rotatex" -> turn(1.0, 0.0, 0.0, angle(arg(0)))
            "rotatey" -> turn(0.0, 1.0, 0.0, angle(arg(0)))
            "rotate3d" -> {
                val x = plain(arg(0)) ?: return null
                val y = plain(arg(1)) ?: return null
                val z = plain(arg(2)) ?: return null
                val a = angle(arg(3)) ?: return null
                if (x == 0.0 && y == 0.0) numbers(CssTransformItem.Kind.ROTATE, if (z == 0.0) 0.0 else if (z < 0) -a else a) else turn(x, y, z, a)
            }
            "skewx" -> numbers(CssTransformItem.Kind.SKEW_X, angle(arg(0)))
            "skewy" -> numbers(CssTransformItem.Kind.SKEW_Y, angle(arg(0)))
            "skew" -> numbers(CssTransformItem.Kind.SKEW, angle(arg(0)), if (args.size > 1) angle(args[1]) else 0.0)
            "matrix" -> if (args.size != 6) null else numbers(CssTransformItem.Kind.MATRIX, *Array(6) { plain(args[it]) })
            "matrix3d" -> if (args.size != 16) null else numbers(CssTransformItem.Kind.SPACE, *Array(16) { plain(args[it]) })
            else -> null
        }
    }

    /** The value of `translate`, `rotate` or `scale` (CSS Transforms 2, 5) as the function that it stands for, or null when it is in error. */
    fun property(name: String, raw: String, fontSize: Double): List<CssTransformItem>? {
        val s = raw.trim().lowercase()
        if (s == "none") return emptyList()
        val words = words(s)
        return when (name) {
            "translate", "scale" -> if (words.size > 3) null else item(if (words.size == 3) name + "3d" else name, words, fontSize)
            else -> {
                val turn = words.singleOrNull { it.last().isLetter() && it.length > 1 || it.last() == ')' && ANGLE in it } ?: words.singleOrNull() ?: return null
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
        fun lengths() = words(s).all { w -> w.toDoubleOrNull().let { it == null || it == 0.0 } }
        return when (name) {
            "transform" -> parse(s, 16.0) != null
            "transform-origin" -> origin(s, 16.0) != null && lengths()
            "transform-box" -> s in BOXES
            "translate" -> property(name, s, 16.0) != null && lengths()
            "rotate" -> property(name, s, 16.0) != null && (s == "none" || words(s).any { it.length > 1 && (it.last().isLetter() || it.last() == ')') })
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
    private val ANGLES = setOf("deg", "grad", "rad", "turn")
    private val ANGLE = Regex("[0-9.]+(?:e[+-]?[0-9]+)?(?:deg|grad|rad|turn)")

    /** The unit after a number. */
    private val UNIT = Regex("[0-9.](?:e[+-]?[0-9]+)?([a-z]+|%)")

    /** The words of [s] between white space or commas, with a function and what is in it as one of them. */
    private fun words(s: String): List<String> {
        val out = ArrayList<String>()
        var from = 0
        var depth = 0
        for (k in 0..s.length) {
            val c = if (k < s.length) s[k] else ' '
            if (c == '(') depth++ else if (c == ')') depth--
            if (k < s.length && (depth > 0 || !(c.isWhitespace() || c == ','))) continue
            if (k > from) out += s.substring(from, k)
            from = k + 1
        }
        return out
    }

    fun ofMatrix(m: KiteMatrix): CssTransformItem = CssTransformItem(CssTransformItem.Kind.MATRIX, doubleArrayOf(m.a, m.b, m.c, m.d, m.e, m.f))

    /** The move [m], and [z] out of the page with it. */
    private fun lifted(m: CssTransformItem, z: Double): CssTransformItem = CssTransformItem(CssTransformItem.Kind.LIFT, doubleArrayOf(z), m.x, m.y)

    /**
     * What the page, the plane at depth 0, shows of [m], a matrix of space, seen from the front (CSS Transforms 2, 6).
     * A page has no perspective, so an element in one is as large and as slanted all over as it is at its origin.
     */
    fun flatten(m: DoubleArray): KiteMatrix {
        val w = m[15]
        // Behind the eye.
        if (w <= 0) return KiteMatrix(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val x = m[12] / w
        val y = m[13] / w
        return KiteMatrix((m[0] - x * m[3]) / w, (m[1] - y * m[3]) / w, (m[4] - x * m[7]) / w, (m[5] - y * m[7]) / w, x, y)
    }

    fun matrixOf(list: List<CssTransformItem>, width: Double, height: Double): KiteMatrix {
        // The functions of space work together: one can turn back what another turned out of the page (#1471).
        if (list.any { !it.isFlat }) return flatten(list.map { it.inSpace(width, height) }.reduce { a, b ->
            DoubleArray(16) { at -> (0..3).sumOf { a[it * 4 + at % 4] * b[at / 4 * 4 + it] } }
        })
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
            out += if (from.kind == CssTransformItem.Kind.MATRIX || from.kind == CssTransformItem.Kind.SPACE) ofMatrix(mix(from.matrix(width, height), to.matrix(width, height), p)) else CssTransformItem(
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
        // Seen from its edge, a turned box is flat but for the rounding.
        if (abs(det) <= 1e-12 * (m.a * m.a + m.b * m.b + m.c * m.c + m.d * m.d)) return null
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
        val words = words(raw.trim().lowercase())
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
