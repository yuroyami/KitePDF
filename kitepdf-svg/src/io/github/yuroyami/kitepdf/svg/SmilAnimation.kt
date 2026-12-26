package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** Where an animation is in its values: [progress] of its simple duration, after [iteration] whole ones. */
internal class SmilPhase(val progress: Double, val iteration: Long, val frozen: Boolean) {
    companion object {
        /** The phase at [time] of the animation that [timed] times, in [interval], or null when it has no effect then. */
        fun at(timed: SmilTimed, interval: SmilInterval, time: Long): SmilPhase? {
            val frozen = time >= interval.end || time >= interval.playEnd
            if (frozen && !timed.freeze) return null
            val elapsed = (if (frozen) interval.playEnd else time) - interval.begin
            if (timed.dur == SMIL_INDEFINITE) return SmilPhase(0.0, 0, frozen)
            var iteration = elapsed / timed.dur
            var rest = elapsed % timed.dur
            // The end of a repeat freezes at the last value of it, not at the first of the next (SMIL 3, 5.4.5).
            if (frozen && rest == 0L && iteration > 0) { iteration--; rest = timed.dur }
            return SmilPhase(rest.toDouble() / timed.dur, iteration, frozen)
        }
    }
}

/** How the values of an animation follow each other in time (SMIL 3, 12.5: calcMode, keyTimes and keySplines). */
internal class SmilCalc(
    val mode: Mode,
    private val keyTimes: DoubleArray?,
    private val splines: List<AnimationEasing>?,
    private val count: Int,
) {
    enum class Mode { DISCRETE, LINEAR, PACED, SPLINE }

    /** The index of the value before the time, and how far the next one is reached. */
    class Place(val index: Int, val part: Double)

    /** Where [progress] is. [paced] holds the time of each value for [Mode.PACED]. */
    fun place(progress: Double, frozen: Boolean, paced: DoubleArray?): Place {
        if (count < 2) return Place(0, 0.0)
        if (mode == Mode.DISCRETE) {
            // An animation that freezes at the time of a value keeps the one before, as in browsers.
            val p = if (frozen) progress - 1e-7 else progress
            val i = if (keyTimes == null) floor(p * count + 1e-12).toInt() else keyTimes.indexOfLast { it <= p + 1e-12 }
            return Place(i.coerceIn(0, count - 1), 0.0)
        }
        val times = if (mode == Mode.PACED) paced else keyTimes
        if (progress >= 1.0) return Place(count - 2, 1.0)
        val i: Int
        val part: Double
        if (times == null) {
            val at = progress * (count - 1)
            i = floor(at).toInt().coerceIn(0, count - 2)
            part = at - i
        } else {
            i = times.indexOfLast { it <= progress }.coerceIn(0, count - 2)
            val span = times[i + 1] - times[i]
            part = if (span <= 0.0) 1.0 else (progress - times[i]) / span
        }
        return Place(i, splines?.get(i)?.at(part) ?: part)
    }

    /** The progress at which the step from value [index] ends. */
    fun endOf(index: Int, paced: DoubleArray?): Double {
        if (mode == Mode.DISCRETE) return if (index >= count - 1) 1.0 else keyTimes?.get(index + 1) ?: ((index + 1.0) / count)
        val times = if (mode == Mode.PACED) paced else keyTimes
        return times?.get(index + 1) ?: ((index + 1.0) / (count - 1))
    }

    companion object {
        /**
         * Reads the attributes of [el] for [count] values, or answers null when they are in error,
         * which switches the animation off (SVG Animations 2, 2.10).
         */
        fun of(el: KiteXmlNode.Element, count: Int, default: Mode, stepwise: Boolean): SmilCalc? {
            var mode = when (el.attrs["calcmode"]?.trim()) {
                "discrete" -> Mode.DISCRETE
                "linear" -> Mode.LINEAR
                "paced" -> Mode.PACED
                "spline" -> Mode.SPLINE
                else -> default
            }
            var times: DoubleArray? = null
            if (mode != Mode.PACED) el.attrs["keytimes"]?.let { raw ->
                val list = items(raw).map { it.toDoubleOrNull() ?: return null }
                if (list.size != count || list[0] != 0.0 || list.any { it !in 0.0..1.0 }) return null
                if (mode != Mode.DISCRETE && list.last() != 1.0) return null
                for (i in 1 until list.size) if (list[i] < list[i - 1]) return null
                times = list.toDoubleArray()
            }
            var splines: List<AnimationEasing>? = null
            if (mode == Mode.SPLINE) {
                splines = items(el.attrs["keysplines"] ?: return null).map { entry ->
                    val n = entry.split(' ', ',', '\t', '\n', '\r').filter { it.isNotEmpty() }.map { it.toDoubleOrNull() ?: return null }
                    if (n.any { it !in 0.0..1.0 }) return null
                    AnimationEasing.bezier(n) ?: return null
                }
                if (splines.size != count - 1) return null
            }
            if (stepwise && mode != Mode.DISCRETE) { mode = Mode.DISCRETE; splines = null }
            return SmilCalc(mode, times, splines, count)
        }

        /** The entries of a list with semicolons. One at the end adds none. */
        fun items(raw: String): List<String> = raw.split(';').map { it.trim() }.let { if (it.last().isEmpty()) it.dropLast(1) else it }

        /** The time of each of [distances] plus one values when the change runs at one speed, or null when nothing changes. */
        fun paced(distances: List<Double>): DoubleArray? {
            val total = distances.sum()
            if (!(total > 0.0) || !total.isFinite()) return null
            var sum = 0.0
            return DoubleArray(distances.size + 1) { if (it == 0) 0.0 else { sum += distances[it - 1]; if (it == distances.size) 1.0 else sum / total } }
        }
    }
}

/** How the values of an animation are given, which says what it does with the value under it (SMIL 3, 12.5.1). */
internal enum class SmilForm { VALUES, TO, BY }

/** What the `values`, `from`, `to` and `by` of an element say: the raw values in order. */
internal class SmilValues(val form: SmilForm, val raw: List<String>, val by: String?) {
    companion object {
        fun of(el: KiteXmlNode.Element): SmilValues? {
            fun attr(name: String) = el.attrs[name]
            val to = attr("to")
            if (el.tag == "set") return SmilValues(SmilForm.VALUES, listOf(to ?: return null), null)
            val values = attr("values")
            val from = attr("from")
            val by = attr("by")
            return when {
                values != null -> SmilCalc.items(values).takeIf { it.isNotEmpty() }?.let { SmilValues(SmilForm.VALUES, it, null) }
                from != null && to != null -> SmilValues(SmilForm.VALUES, listOf(from, to), null)
                from != null && by != null -> SmilValues(SmilForm.VALUES, listOf(from), by)
                to != null -> SmilValues(SmilForm.TO, listOf(to), null)
                by != null -> SmilValues(SmilForm.BY, listOf(by), null)
                else -> null
            }
        }
    }
}

/** What one animation element does to its target, apart from when. */
internal sealed class SmilEffect(el: KiteXmlNode.Element) {
    protected val sums: Boolean = el.tag != "set" && el.attrs["additive"]?.trim() == "sum"
    protected val accumulates: Boolean = el.tag != "set" && el.attrs["accumulate"]?.trim() == "sum"

    /** The progress after [phase] until which the value stands still, or null when it moves now. 1 when it stands to the end. */
    abstract fun stillUntil(phase: SmilPhase): Double?

    /** Whether the value is another one in the second repeat than in the first, or moves inside one. */
    abstract val moves: Boolean

    /** `animate`, `set` and `animateColor`. */
    class Attribute private constructor(
        el: KiteXmlNode.Element, private val form: SmilForm, private val values: List<AnimationValue>, private val calc: SmilCalc,
    ) : SmilEffect(el) {

        private val paced: DoubleArray? = if (calc.mode != SmilCalc.Mode.PACED) null else
            SmilCalc.paced(values.zipWithNext { a, b -> AnimationValue.distance(a, b) ?: 1.0 })

        /** The value over [under], which is read only when it counts. */
        fun value(phase: SmilPhase, under: () -> AnimationValue?): AnimationValue? {
            if (form == SmilForm.TO) {
                val to = values[1]
                val from = under() ?: return to
                val place = calc.place(phase.progress, phase.frozen, null)
                val part = if (calc.mode == SmilCalc.Mode.DISCRETE) place.index.toDouble() else place.part
                return AnimationValue.mix(from, to, part, css = false) ?: if (part < 0.5) from else to
            }
            val place = calc.place(phase.progress, phase.frozen, paced)
            val a = values[place.index]
            var v = if (place.part == 0.0) a else values[place.index + 1].let { b ->
                AnimationValue.mix(a, b, place.part, css = false) ?: if (place.part < 0.5) a else b
            }
            if (accumulates && phase.iteration > 0) v = AnimationValue.add(v, values.last(), phase.iteration.toDouble())
            if (!sums && form != SmilForm.BY) return v
            val base = under() ?: return v
            // Words do not add, so the animation replaces them.
            return if (base is AnimationValue.Words || v is AnimationValue.Words) v else AnimationValue.add(base, v)
        }

        override fun stillUntil(phase: SmilPhase): Double? {
            val i = calc.place(phase.progress, phase.frozen, paced).index
            if (calc.mode == SmilCalc.Mode.DISCRETE || i + 1 >= values.size) return calc.endOf(i, paced)
            return if (form != SmilForm.TO && AnimationValue.same(values[i], values[i + 1])) calc.endOf(i, paced) else null
        }

        override val moves: Boolean = form == SmilForm.TO || accumulates || values.zipWithNext().any { (a, b) -> !AnimationValue.same(a, b) }

        companion object {
            fun of(el: KiteXmlNode.Element, name: String, units: AnimationUnits, inherited: () -> String?): Attribute? {
                val given = SmilValues.of(el) ?: return null
                val kind = AnimationValue.kindOf(name)
                fun read(raw: String): AnimationValue? =
                    AnimationValue.parse(name, kind, if (raw.trim() == "inherit") inherited() ?: return null else raw, units)
                val values = given.raw.map { read(it) ?: return null }.toMutableList()
                if (given.by != null) values += AnimationValue.add(values[0], read(given.by) ?: return null)
                when (given.form) {
                    SmilForm.BY -> values.add(0, nothing(values[0]) ?: return null)
                    // The place of the value under the animation, which is not known yet.
                    SmilForm.TO -> values.add(0, values[0])
                    SmilForm.VALUES -> Unit
                }
                if (el.tag == "set") return Attribute(el, SmilForm.VALUES, values, SmilCalc(SmilCalc.Mode.DISCRETE, null, null, 1))
                val calc = SmilCalc.of(el, values.size, SmilCalc.Mode.LINEAR, stepwise = kind == AnimationKind.TEXT) ?: return null
                return Attribute(el, given.form, values, calc)
            }

            private fun nothing(v: AnimationValue): AnimationValue? = when (v) {
                is AnimationValue.Numbers -> v.with(DoubleArray(v.values.size))
                is AnimationValue.Color -> AnimationValue.Color(0.0, 0.0, 0.0, v.a)
                is AnimationValue.Path -> AnimationValue.Path(v.commands, DoubleArray(v.numbers.size))
                is AnimationValue.Words -> null
            }
        }
    }

    /** `animateTransform`: the numbers of one transform function. */
    class Transform private constructor(
        el: KiteXmlNode.Element, private val type: String, private val form: SmilForm, private val values: List<DoubleArray>, private val calc: SmilCalc,
    ) : SmilEffect(el) {

        private fun distance(a: DoubleArray, b: DoubleArray): Double =
            if (type == "translate" || type == "scale") hypot(a[0] - b[0], a[1] - b[1]) else abs(a[0] - b[0])

        private val paced: DoubleArray? = if (calc.mode != SmilCalc.Mode.PACED) null else SmilCalc.paced(values.zipWithNext(::distance))

        /** The transform list over [under], as the attribute holds it. */
        fun value(phase: SmilPhase, under: String): String {
            val place = calc.place(phase.progress, phase.frozen, paced)
            // Animating "to" starts at the numbers of the transform under it when that is one of the same kind.
            val from = if (form == SmilForm.TO) single(under) ?: DoubleArray(values[1].size) { if (type == "scale") 1.0 else 0.0 } else values[place.index]
            var v = when {
                form == SmilForm.TO && calc.mode == SmilCalc.Mode.DISCRETE -> if (place.index == 0) from else values[1]
                place.part == 0.0 -> from
                else -> { val to = values[place.index + 1]; DoubleArray(to.size) { from[it] + (to[it] - from[it]) * place.part } }
            }
            if (accumulates && form != SmilForm.TO && phase.iteration > 0) {
                val step = values.last()
                v = DoubleArray(v.size) { v[it] + step[it] * phase.iteration }
            }
            val own = "$type(" + v.joinToString(" ") { it.toPlainDecimal() } + ")"
            return if ((sums && form != SmilForm.TO) || form == SmilForm.BY) "$under $own".trim() else own
        }

        private fun single(list: String): DoubleArray? {
            val s = list.trim()
            if (s.indexOf('(') != s.lastIndexOf('(') || s.substringBefore('(').trim() != type) return null
            return arguments(type, s.substringAfter('(').substringBefore(')'))
        }

        override fun stillUntil(phase: SmilPhase): Double? {
            val i = calc.place(phase.progress, phase.frozen, paced).index
            if (calc.mode == SmilCalc.Mode.DISCRETE || i + 1 >= values.size) return calc.endOf(i, paced)
            return if (form != SmilForm.TO && values[i].contentEquals(values[i + 1])) calc.endOf(i, paced) else null
        }

        override val moves: Boolean = form == SmilForm.TO || accumulates || values.zipWithNext().any { (a, b) -> !a.contentEquals(b) }

        companion object {
            fun of(el: KiteXmlNode.Element): Transform? {
                val given = SmilValues.of(el) ?: return null
                val type = el.attrs["type"]?.trim() ?: "translate"
                if (type !in setOf("translate", "scale", "rotate", "skewX", "skewY")) return null
                val values = given.raw.map { arguments(type, it) ?: return null }.toMutableList()
                if (given.by != null) {
                    val by = arguments(type, given.by) ?: return null
                    values += DoubleArray(by.size) { values[0][it] + by[it] }
                }
                if (given.form != SmilForm.VALUES) values.add(0, DoubleArray(values[0].size))
                val calc = SmilCalc.of(el, values.size, SmilCalc.Mode.LINEAR, stepwise = false) ?: return null
                return Transform(el, type, given.form, values, calc)
            }

            /** The numbers of [type] with those that may be left out: a scale has two, a translation too, a rotation three. */
            private fun arguments(type: String, raw: String): DoubleArray? {
                val n = SvgImage.numbers(raw)
                if (n.isEmpty() || n.any { !it.isFinite() }) return null
                return when (type) {
                    "translate" -> if (n.size > 2) null else doubleArrayOf(n[0], n.getOrElse(1) { 0.0 })
                    "scale" -> if (n.size > 2) null else doubleArrayOf(n[0], n.getOrElse(1) { n[0] })
                    "rotate" -> if (n.size == 1 || n.size == 3) doubleArrayOf(n[0], n.getOrElse(1) { 0.0 }, n.getOrElse(2) { 0.0 }) else null
                    else -> if (n.size == 1) n else null
                }
            }
        }
    }

    /** `animateMotion`: a way through points or along a path (SVG Animations 2, 2.14). */
    class Motion private constructor(
        el: KiteXmlNode.Element,
        private val form: SmilForm,
        /** The points in order, for a motion without a path or one that jumps. */
        private val points: List<DoubleArray>,
        private val path: PathLength?,
        /** Parts of the length of [path], one for each value. */
        private val keyPoints: DoubleArray?,
        private val calc: SmilCalc,
    ) : SmilEffect(el) {
        private val rotate = el.attrs["rotate"]?.trim().orEmpty()
        private val angle = rotate.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0

        private val paced: DoubleArray? = if (calc.mode != SmilCalc.Mode.PACED || path != null) null else
            SmilCalc.paced(points.zipWithNext { a, b -> hypot(a[0] - b[0], a[1] - b[1]) })

        private val last: DoubleArray =
            if (path == null || calc.mode == SmilCalc.Mode.DISCRETE) points.last() else path.along((keyPoints?.last() ?: 1.0) * path.total)

        /** What the motion does to the target, over [under]. */
        fun value(phase: SmilPhase, under: KiteMatrix): KiteMatrix {
            val at: DoubleArray
            if (path != null && calc.mode != SmilCalc.Mode.DISCRETE || keyPoints != null) {
                val along = if (keyPoints == null) phase.progress else calc.place(phase.progress, phase.frozen, null).let { p ->
                    keyPoints[p.index] + if (p.part == 0.0) 0.0 else (keyPoints[p.index + 1] - keyPoints[p.index]) * p.part
                }
                at = path!!.along(along * path.total)
            } else {
                val place = calc.place(phase.progress, phase.frozen, paced)
                val a = points[place.index]
                val b = points.getOrNull(place.index + 1) ?: a
                val from = if (points.size > 1 && a === b) points[place.index - 1] else a
                at = doubleArrayOf(a[0] + (b[0] - a[0]) * place.part, a[1] + (b[1] - a[1]) * place.part, atan2(b[1] - from[1], b[0] - from[0]))
            }
            var x = at[0]
            var y = at[1]
            if (accumulates && form != SmilForm.TO && phase.iteration > 0) { x += last[0] * phase.iteration; y += last[1] * phase.iteration }
            val turn = when (rotate) {
                "auto" -> at[2]
                "auto-reverse" -> at[2] + PI
                else -> angle * PI / 180
            }
            val own = if (turn == 0.0) KiteMatrix.translation(x, y) else KiteMatrix(cos(turn), sin(turn), -sin(turn), cos(turn), x, y)
            return if ((sums && form != SmilForm.TO) || form == SmilForm.BY) SvgImage.compose(under, own) else own
        }

        override fun stillUntil(phase: SmilPhase): Double? =
            if (calc.mode == SmilCalc.Mode.DISCRETE) calc.endOf(calc.place(phase.progress, phase.frozen, null).index, null)
            else if (keyPoints != null) {
                val i = calc.place(phase.progress, phase.frozen, null).index
                if (i + 1 < keyPoints.size && keyPoints[i] == keyPoints[i + 1]) calc.endOf(i, null) else null
            } else if (!moves) 1.0 else null

        override val moves: Boolean = accumulates || (path != null && path.total > 0) || points.zipWithNext().any { (a, b) -> !a.contentEquals(b) }

        companion object {
            /** [pathOf] gives the outline of the element that an `mpath` names. */
            fun of(el: KiteXmlNode.Element, pathOf: (String) -> io.github.yuroyami.kitecanvas.vector.KitePath?): Motion? {
                val mpath = el.children.firstOrNull { it is KiteXmlNode.Element && it.tag == "mpath" } as KiteXmlNode.Element?
                val shape = if (mpath != null) mpath.attrs["href"]?.let(pathOf) ?: return null
                    else el.attrs["path"]?.let { SvgImage.parsePathData(it) }
                val mode = SmilCalc.Mode.PACED
                if (shape == null) {
                    val given = SmilValues.of(el) ?: return null
                    val points = given.raw.map { point(it) ?: return null }.toMutableList()
                    if (given.by != null) { val by = point(given.by) ?: return null; points += doubleArrayOf(points[0][0] + by[0], points[0][1] + by[1]) }
                    if (given.form != SmilForm.VALUES) points.add(0, doubleArrayOf(0.0, 0.0))
                    val calc = SmilCalc.of(el, points.size, mode, stepwise = false) ?: return null
                    return Motion(el, given.form, points, null, null, calc)
                }
                val length = PathLength(shape)
                if (length.at(0.0) == null) return null
                val discrete = el.attrs["calcmode"]?.trim() == "discrete"
                val keys = el.attrs["keypoints"]?.let { raw ->
                    SmilCalc.items(raw).map { it.toDoubleOrNull()?.takeIf { v -> v in 0.0..1.0 } ?: return null }.toDoubleArray()
                }
                if (keys != null) {
                    // Points have no time without keyTimes, and one speed has no use for them.
                    if ("keytimes" !in el.attrs || keys.isEmpty()) return null
                    val timed = if (el.attrs["calcmode"]?.trim() in setOf(null, "paced")) KiteXmlNode.Element(el.tag, el.attrs + ("calcmode" to "linear")) else el
                    return Motion(el, SmilForm.VALUES, listOf(doubleArrayOf(0.0, 0.0)), length, keys, SmilCalc.of(timed, keys.size, mode, stepwise = false) ?: return null)
                }
                val pieces = PathGeometry.pieces(shape)
                val corners = if (!discrete || pieces.isEmpty()) listOf(length.along(0.0)) else
                    listOf(length.along(0.0)) + pieces.map { doubleArrayOf(it.x(1.0), it.y(1.0), 0.0) }
                val calc = if (discrete) SmilCalc.of(el, corners.size, mode, stepwise = false) ?: return null else SmilCalc(SmilCalc.Mode.PACED, null, null, 1)
                return Motion(el, SmilForm.VALUES, corners, length, null, calc)
            }

            private fun point(raw: String): DoubleArray? = SvgImage.numbers(raw).takeIf { it.size == 2 && it.all { v -> v.isFinite() } }
        }
    }
}
