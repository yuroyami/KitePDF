package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.css.CssValues
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import kotlin.math.abs
import kotlin.math.sqrt

/** How the values of an attribute or a property are read and mixed (SVG 2, the animation type of each property). */
internal enum class AnimationKind { NUMBER, LENGTH, NUMBERS, LENGTHS, COLOR, PATH, TEXT }

/** What the lengths and colours of one element resolve against. */
internal class AnimationUnits(
    val fontSize: Double,
    val viewportWidth: Double,
    val viewportHeight: Double,
    /** Set where a percentage is a fraction and not a part of the viewport: the coordinates of a gradient, a stop, a mask. */
    val fractions: Boolean,
    /** The value of `currentColor`. */
    val current: String,
) {
    /** What 100% of the attribute [name] is (SVG 2, 8.9). */
    fun whole(name: String): Double = when {
        fractions -> 1.0
        name in HORIZONTAL -> viewportWidth
        name in VERTICAL -> viewportHeight
        else -> sqrt((viewportWidth * viewportWidth + viewportHeight * viewportHeight) / 2)
    }

    private companion object {
        val HORIZONTAL = setOf("x", "x1", "x2", "cx", "fx", "dx", "rx", "width", "refx", "markerwidth", "startoffset", "textlength")
        val VERTICAL = setOf("y", "y1", "y2", "cy", "fy", "dy", "ry", "height", "refy", "markerheight")
    }
}

/** One value of an animated attribute, in a form that can be mixed, added and written back. */
internal sealed class AnimationValue {

    /** The value as the attribute or the property holds it. */
    abstract val text: String

    /** Numbers in order, each with its unit: `%`, or nothing for user units. */
    class Numbers(val values: DoubleArray, val units: BooleanArray, val whole: Double, private val commas: Boolean = false) : AnimationValue() {
        override val text: String
            get() = values.indices.joinToString(if (commas) "," else " ") { values[it].toPlainDecimal() + if (units[it]) "%" else "" }

        /** This list with percentages in user units, for a partner that has none. */
        fun plain(): Numbers = if (units.none { it }) this else
            Numbers(DoubleArray(values.size) { if (units[it]) values[it] * whole / 100 else values[it] }, BooleanArray(values.size), whole, commas)

        fun with(numbers: DoubleArray): Numbers = Numbers(numbers, units, whole, commas)
    }

    /** A colour: red, green and blue from 0 to 255, and alpha from 0 to 1. */
    class Color(val r: Double, val g: Double, val b: Double, val a: Double) : AnimationValue() {
        override val text: String
            get() {
                fun part(v: Double) = (v.coerceIn(0.0, 255.0) + 0.5).toInt()
                val rgb = "${part(r)}, ${part(g)}, ${part(b)}"
                return if (a >= 1.0) "rgb($rgb)" else "rgba($rgb, ${a.coerceAtLeast(0.0).toPlainDecimal(4)})"
            }
    }

    /** Path data in absolute commands: the letters, and the numbers of all of them in a row. */
    class Path(val commands: String, val numbers: DoubleArray) : AnimationValue() {
        override val text: String
            get() = buildString {
                var at = 0
                for (c in commands) {
                    if (isNotEmpty()) append(' ')
                    append(c)
                    repeat(argumentsOf(c)) { k ->
                        append(' ')
                        // The two flags of an arc are 0 or 1, and take the nearer one between.
                        if (c == 'A' && (k == 3 || k == 4)) append(if (numbers[at] >= 0.5) '1' else '0') else append(numbers[at].toPlainDecimal())
                        at++
                    }
                }
            }
    }

    /** Anything that has nothing between two values. */
    class Words(override val text: String) : AnimationValue()

    companion object {

        /** The kind of the attribute or property [name], in lower case. */
        fun kindOf(name: String): AnimationKind = KINDS[name] ?: AnimationKind.TEXT

        /** Reads [raw] as a value of [name], or null when it is in error. */
        fun parse(name: String, kind: AnimationKind, raw: String, units: AnimationUnits): AnimationValue? {
            val s = raw.trim()
            return when (kind) {
                AnimationKind.TEXT -> Words(s)
                AnimationKind.COLOR -> color(name, s, units)
                AnimationKind.PATH -> path(if (s.startsWith("path(")) s.substring(5).trim().removeSuffix(")").trim().trim('"', '\'') else s)
                    ?: if (s == "none" || s.isEmpty()) Words("") else null
                AnimationKind.NUMBER -> {
                    val percent = s.endsWith('%')
                    val v = (if (percent) s.dropLast(1) else s).toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
                    numbers(name, listOf(if (percent) v / 100 else v), units)
                }
                AnimationKind.LENGTH -> lengths(name, listOf(s), units) ?: keyword(s)
                AnimationKind.NUMBERS -> SvgImage.numbers(s).takeIf { n -> n.isNotEmpty() && n.all { it.isFinite() } }?.let { numbers(name, it.asList(), units) }
                AnimationKind.LENGTHS -> lengths(name, s.split(' ', ',', '\t', '\n', '\r').filter { it.isNotEmpty() }, units) ?: keyword(s)
            }
        }

        /** `none`, `auto` and such a word, which has nothing between it and a length. Other text is in error. */
        private fun keyword(s: String): AnimationValue? = if (s.lowercase() in KEYWORDS) Words(s) else null

        private val KEYWORDS = setOf("none", "auto", "normal", "xx-small", "x-small", "small", "medium", "large", "x-large", "xx-large", "smaller", "larger")

        private fun numbers(name: String, v: List<Double>, units: AnimationUnits) =
            Numbers(v.toDoubleArray(), BooleanArray(v.size), units.whole(name))

        private fun lengths(name: String, parts: List<String>, units: AnimationUnits): Numbers? {
            if (parts.isEmpty()) return null
            val percent = BooleanArray(parts.size) { parts[it].endsWith('%') }
            val values = DoubleArray(parts.size) {
                val part = if (percent[it]) parts[it].dropLast(1) else parts[it]
                (if (percent[it]) part.toDoubleOrNull() else SvgImage.lengthOrNull(part, SvgUnits(units.fontSize)))?.takeIf { v -> v.isFinite() } ?: return null
            }
            return Numbers(values, percent, units.whole(name))
        }

        private fun color(name: String, s: String, units: AnimationUnits): AnimationValue? {
            val raw = if (s.equals("currentcolor", ignoreCase = true)) units.current else s
            if (raw.equals("transparent", ignoreCase = true)) return Color(0.0, 0.0, 0.0, 0.0)
            val rgb = CssValues.color(raw)
            if (rgb != null) return Color(rgb.r * 255.0, rgb.g * 255.0, rgb.b * 255.0, CssValues.alpha(raw) ?: 1.0)
            // A paint may be none or a reference, which has nothing between it and a colour.
            return if ((name == "fill" || name == "stroke") && (raw == "none" || raw.startsWith("url("))) Words(raw) else null
        }

        fun argumentsOf(command: Char): Int = when (command) {
            'Z' -> 0
            'H', 'V' -> 1
            'M', 'L', 'T' -> 2
            'S', 'Q' -> 4
            'C' -> 6
            'A' -> 7
            else -> 0
        }

        /** The commands of [d] with absolute coordinates and none left out, or null when it is in error or empty. */
        private fun path(d: String): Path? {
            val commands = StringBuilder()
            val out = ArrayList<Double>()
            var i = 0
            var x = 0.0
            var y = 0.0
            var startX = 0.0
            var startY = 0.0
            var command = ' '
            fun skip() { while (i < d.length && (d[i].isWhitespace() || d[i] == ',')) i++ }
            fun number(): Double? {
                skip()
                val end = SvgImage.numberEnd(d, i)
                if (end == i) return null
                return d.substring(i, end).toDoubleOrNull().also { i = end }
            }
            fun flag(): Double? {
                skip()
                return when (d.getOrNull(i)) { '0' -> 0.0; '1' -> 1.0; else -> null }.also { i++ }
            }
            while (true) {
                skip()
                if (i >= d.length) break
                if (d[i].isLetter()) command = d[i++]
                else when (command) {
                    // More pairs after a move are lines.
                    'M' -> command = 'L'
                    'm' -> command = 'l'
                    'Z', 'z', ' ' -> return null
                }
                val upper = command.uppercaseChar()
                if (upper !in "MLHVCSQTAZ" || (commands.isEmpty() && upper != 'M')) return null
                val relative = command != upper
                commands.append(upper)
                val dx = if (relative) x else 0.0
                val dy = if (relative) y else 0.0
                when (upper) {
                    'Z' -> { x = startX; y = startY }
                    'H' -> { x = (number() ?: return null) + dx; out += x }
                    'V' -> { y = (number() ?: return null) + dy; out += y }
                    'A' -> {
                        repeat(3) { out += number() ?: return null }
                        repeat(2) { out += flag() ?: return null }
                        x = (number() ?: return null) + dx
                        y = (number() ?: return null) + dy
                        out += x; out += y
                    }
                    else -> {
                        repeat(argumentsOf(upper) / 2) {
                            x = (number() ?: return null) + dx
                            y = (number() ?: return null) + dy
                            out += x; out += y
                        }
                        if (upper == 'M') { startX = x; startY = y }
                    }
                }
            }
            return if (commands.isEmpty()) null else Path(commands.toString(), out.toDoubleArray())
        }

        /**
         * The value [p] of the way from [a] to [b], or null when there is nothing between them. [css]
         * mixes as CSS does: colours by their premultiplied parts (CSS Color 4, 12.3), and lists of
         * dashes of two lengths repeated until they match (CSS Values 4, 3.1).
         */
        fun mix(a: AnimationValue, b: AnimationValue, p: Double, css: Boolean): AnimationValue? = when {
            a is Numbers && b is Numbers -> {
                val same = a.values.size == b.values.size && a.units.contentEquals(b.units)
                val x = if (same) a else a.plain()
                val y = if (same) b else b.plain()
                when {
                    x.values.size == y.values.size -> x.with(DoubleArray(x.values.size) { x.values[it] + (y.values[it] - x.values[it]) * p })
                    !css -> null
                    else -> {
                        val n = commonMultiple(x.values.size, y.values.size)
                        if (n > MAX_DASHES) null else Numbers(
                            DoubleArray(n) { val v = x.values[it % x.values.size]; v + (y.values[it % y.values.size] - v) * p }, BooleanArray(n), x.whole,
                        )
                    }
                }
            }
            a is Color && b is Color -> {
                val alpha = a.a + (b.a - a.a) * p
                if (!css || (a.a == b.a && a.a != 0.0)) Color(a.r + (b.r - a.r) * p, a.g + (b.g - a.g) * p, a.b + (b.b - a.b) * p, alpha)
                else if (alpha <= 0.0) Color(0.0, 0.0, 0.0, 0.0)
                else {
                    fun part(x: Double, y: Double) = (x * a.a + (y * b.a - x * a.a) * p) / alpha
                    Color(part(a.r, b.r), part(a.g, b.g), part(a.b, b.b), alpha)
                }
            }
            a is Path && b is Path && a.commands == b.commands -> Path(a.commands, DoubleArray(a.numbers.size) { a.numbers[it] + (b.numbers[it] - a.numbers[it]) * p })
            else -> null
        }

        /** [b], [times] over, on top of [a], or [a] when the two do not add. */
        fun add(a: AnimationValue, b: AnimationValue, times: Double = 1.0): AnimationValue = when {
            a is Numbers && b is Numbers && a.values.size == b.values.size -> {
                val same = a.units.contentEquals(b.units)
                val x = if (same) a else a.plain()
                val y = if (same) b else b.plain()
                x.with(DoubleArray(x.values.size) { x.values[it] + y.values[it] * times })
            }
            a is Color && b is Color -> Color(a.r + b.r * times, a.g + b.g * times, a.b + b.b * times, if (times == 0.0) a.a else (a.a + b.a * times).coerceAtMost(1.0))
            a is Path && b is Path && a.commands == b.commands -> Path(a.commands, DoubleArray(a.numbers.size) { a.numbers[it] + b.numbers[it] * times })
            else -> a
        }

        /** How far [a] is from [b] for `calcMode="paced"`, or null for values without a distance (SVG Animations 2, 2.12). */
        fun distance(a: AnimationValue, b: AnimationValue): Double? = when {
            a is Numbers && b is Numbers && a.values.size == b.values.size -> {
                val x = a.plain()
                val y = b.plain()
                if (x.values.size == 1) abs(x.values[0] - y.values[0]) else sqrt(x.values.indices.sumOf { (x.values[it] - y.values[it]).let { d -> d * d } })
            }
            a is Color && b is Color -> sqrt((a.r - b.r) * (a.r - b.r) + (a.g - b.g) * (a.g - b.g) + (a.b - b.b) * (a.b - b.b))
            else -> null
        }

        /** Whether nothing moves between [a] and [b]. */
        fun same(a: AnimationValue, b: AnimationValue): Boolean = a === b || a.text == b.text

        private fun commonMultiple(a: Int, b: Int): Int {
            var x = a
            var y = b
            while (y != 0) { val r = x % y; x = y; y = r }
            return a / x * b
        }

        private const val MAX_DASHES = 10_000

        private val KINDS: Map<String, AnimationKind> = HashMap<String, AnimationKind>().apply {
            fun all(kind: AnimationKind, names: String) = names.split(' ').forEach { put(it, kind) }
            all(
                AnimationKind.NUMBER,
                "opacity fill-opacity stroke-opacity stop-opacity flood-opacity stroke-miterlimit offset pathlength scale seed " +
                    "surfacescale diffuseconstant specularconstant specularexponent azimuth elevation pointsatx pointsaty pointsatz z limitingconeangle " +
                    "k1 k2 k3 k4 slope intercept amplitude exponent bias divisor",
            )
            all(
                AnimationKind.LENGTH,
                "x y x1 y1 x2 y2 cx cy r rx ry fx fy fr width height stroke-width stroke-dashoffset font-size letter-spacing word-spacing " +
                    "refx refy markerwidth markerheight startoffset textlength",
            )
            all(AnimationKind.LENGTHS, "stroke-dasharray dx dy")
            all(AnimationKind.NUMBERS, "points viewbox values stddeviation basefrequency tablevalues kernelmatrix rotate order radius kernelunitlength")
            all(AnimationKind.COLOR, "fill stroke color stop-color flood-color lighting-color")
            put("d", AnimationKind.PATH)
        }
    }
}
