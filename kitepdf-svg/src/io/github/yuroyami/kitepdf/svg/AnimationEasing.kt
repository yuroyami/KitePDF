package io.github.yuroyami.kitepdf.svg

import kotlin.math.abs
import kotlin.math.floor

/** How the progress of a step of an animation runs: from 0 to 1 in, and out what is drawn (CSS Easing Functions 2). */
internal sealed class AnimationEasing {

    /** The output for [p]. [before] is true in the delay of an animation, where a step at the start has not happened yet. */
    abstract fun at(p: Double, before: Boolean = false): Double

    /**
     * Where after [p], or before it when time runs [backwards], the output jumps next, for an easing
     * that stands still between jumps. Null for one that moves all the time.
     */
    open fun nextJump(p: Double, backwards: Boolean): Double? = null

    object Linear : AnimationEasing() {
        override fun at(p: Double, before: Boolean): Double = p
    }

    /** `cubic-bezier()`, and one entry of `keySplines` (SMIL 3, 12.5.3). */
    class Bezier(private val x1: Double, private val y1: Double, private val x2: Double, private val y2: Double) : AnimationEasing() {

        private fun curve(a: Double, b: Double, t: Double): Double = ((1 - 3 * b + 3 * a) * t + (3 * b - 6 * a)) * t * t + 3 * a * t
        private fun slope(a: Double, b: Double, t: Double): Double = 3 * (1 - 3 * b + 3 * a) * t * t + 2 * (3 * b - 6 * a) * t + 3 * a

        override fun at(p: Double, before: Boolean): Double {
            // Outside 0 to 1 the curve goes on along the line of its end.
            if (p <= 0.0) return if (p == 0.0) 0.0 else p * if (x1 > 0) y1 / x1 else if (y1 == 0.0 && x2 > 0) y2 / x2 else 0.0
            if (p >= 1.0) return if (p == 1.0) 1.0 else 1 + (p - 1) * if (x2 < 1) (y2 - 1) / (x2 - 1) else if (y2 == 1.0 && x1 < 1) (y1 - 1) / (x1 - 1) else 0.0
            var t = p
            repeat(8) {
                val off = curve(x1, x2, t) - p
                if (abs(off) < 1e-9) return curve(y1, y2, t)
                val d = slope(x1, x2, t)
                if (abs(d) < 1e-6) return@repeat
                t = (t - off / d).coerceIn(0.0, 1.0)
            }
            if (abs(curve(x1, x2, t) - p) < 1e-9) return curve(y1, y2, t)
            // x grows with t, so halving the range always ends.
            var low = 0.0
            var high = 1.0
            repeat(50) {
                t = (low + high) / 2
                if (curve(x1, x2, t) < p) low = t else high = t
            }
            return curve(y1, y2, t)
        }
    }

    /** `steps()`: [count] steps, with a jump at the start, at the end, at both or at neither. */
    class Steps(private val count: Int, private val atStart: Boolean, private val atEnd: Boolean) : AnimationEasing() {
        private val jumps = count - 1 + (if (atStart) 1 else 0) + (if (atEnd) 1 else 0)

        override fun at(p: Double, before: Boolean): Double {
            // 1e-9: a time that is a step's own must not fall before it through rounding.
            var step = floor(p * count + 1e-9)
            if (atStart) step++
            if (before && p * count == floor(p * count)) step--
            if (p >= 0 && step < 0) step = 0.0
            if (p <= 1 && step > jumps) step = jumps.toDouble()
            return step / jumps
        }

        override fun nextJump(p: Double, backwards: Boolean): Double {
            val at = p * count
            return if (backwards) ((kotlin.math.ceil(at - 1e-9) - 1).coerceAtLeast(0.0)) / count
            else ((floor(at + 1e-9) + 1).coerceAtMost(count.toDouble())) / count
        }
    }

    /** `linear()`: straight lines between points, whose inputs never go back. */
    class Points(private val xs: DoubleArray, private val ys: DoubleArray) : AnimationEasing() {
        override fun at(p: Double, before: Boolean): Double {
            if (xs.size == 1) return ys[0]
            var i = xs.indexOfLast { it <= p }
            i = i.coerceIn(0, xs.size - 2)
            // Two points at one input: the later one holds from there.
            val span = xs[i + 1] - xs[i]
            return if (span == 0.0) ys[i + 1] else ys[i] + (ys[i + 1] - ys[i]) * (p - xs[i]) / span
        }
    }

    companion object {
        val EASE = Bezier(0.25, 0.1, 0.25, 1.0)

        /** A CSS `<easing-function>`, or null for a value that is none. */
        fun parse(raw: String): AnimationEasing? {
            val s = raw.trim().lowercase()
            when (s) {
                "linear" -> return Linear
                "ease" -> return EASE
                "ease-in" -> return Bezier(0.42, 0.0, 1.0, 1.0)
                "ease-out" -> return Bezier(0.0, 0.0, 0.58, 1.0)
                "ease-in-out" -> return Bezier(0.42, 0.0, 0.58, 1.0)
                "step-start" -> return Steps(1, atStart = true, atEnd = false)
                "step-end" -> return Steps(1, atStart = false, atEnd = true)
            }
            if (!s.endsWith(')')) return null
            val args = s.substringAfter('(', "").dropLast(1).split(',').map { it.trim() }
            return when (s.substringBefore('(').trim()) {
                "cubic-bezier" -> bezier(args.map { it.toDoubleOrNull() ?: return null })
                "steps" -> {
                    val n = args[0].toIntOrNull() ?: return null
                    val where = args.getOrNull(1) ?: "end"
                    if (args.size > 2 || n < (if (where == "jump-none") 2 else 1) || n > MAX_STEPS) return null
                    when (where) {
                        "start", "jump-start" -> Steps(n, atStart = true, atEnd = false)
                        "end", "jump-end" -> Steps(n, atStart = false, atEnd = true)
                        "jump-both" -> Steps(n, atStart = true, atEnd = true)
                        "jump-none" -> Steps(n, atStart = false, atEnd = false)
                        else -> null
                    }
                }
                "linear" -> points(args)
                else -> null
            }
        }

        /** The curve with the control points [n], whose x must be between 0 and 1. */
        fun bezier(n: List<Double>): Bezier? =
            if (n.size != 4 || n.any { !it.isFinite() } || n[0] !in 0.0..1.0 || n[2] !in 0.0..1.0) null else Bezier(n[0], n[1], n[2], n[3])

        private const val MAX_STEPS = 1_000_000

        /** The points of `linear()`: an input may be missing, and one output may hold from one input to another (CSS Easing 2, 2.2). */
        private fun points(args: List<String>): Points? {
            val xs = ArrayList<Double?>()
            val ys = ArrayList<Double>()
            for (arg in args) {
                val words = arg.split(' ', '\t', '\n').filter { it.isNotEmpty() }
                val inputs = words.filter { it.endsWith('%') }.map { (it.dropLast(1).toDoubleOrNull() ?: return null) / 100 }
                val output = words.singleOrNull { !it.endsWith('%') }?.toDoubleOrNull() ?: return null
                if (inputs.size > 2) return null
                if (inputs.isEmpty()) { xs += null; ys += output }
                for (x in inputs) { xs += x; ys += output }
            }
            if (xs.isEmpty()) return null
            if (xs[0] == null) xs[0] = 0.0
            if (xs.last() == null) xs[xs.lastIndex] = 1.0
            var highest = Double.NEGATIVE_INFINITY
            for (i in xs.indices) xs[i]?.let { highest = maxOf(highest, it); xs[i] = highest }
            var i = 0
            while (i < xs.size) {
                if (xs[i] != null) { i++; continue }
                var to = i
                while (xs[to] == null) to++
                val from = xs[i - 1]!!
                val step = (xs[to]!! - from) / (to - i + 1)
                for (k in i until to) xs[k] = from + step * (k - i + 1)
                i = to
            }
            return Points(DoubleArray(xs.size) { xs[it]!! }, ys.toDoubleArray())
        }
    }
}
