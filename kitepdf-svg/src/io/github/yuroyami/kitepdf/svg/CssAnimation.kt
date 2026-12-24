package io.github.yuroyami.kitepdf.svg

import kotlin.math.floor

/** One CSS animation of one element (CSS Animations 1). Times are in milliseconds of the document. */
internal class CssAnimation private constructor(
    val name: String,
    /** When it was given to the element. */
    val start: Double,
    private val delay: Double,
    private val duration: Double,
    private val count: Double,
    private val direction: String,
    private val fill: String,
    private val paused: Boolean,
    private val tracks: List<Track>,
) {
    /** One property over the keyframes that set it. A value of null is the one that the element has without the animation. */
    private class Track(val name: String, val offsets: DoubleArray, val values: List<Any?>, val easings: List<AnimationEasing>) {
        val moves: Boolean = (1 until values.size).any { !same(values[it - 1], values[it]) }

        /** The keyframe that the interval at [p] starts at. */
        fun segment(p: Double): Int = offsets.indexOfLast { it <= p }.coerceIn(0, offsets.size - 2)
    }

    /** Where the animation is: [p] of its keyframes, which [backwards] runs down. */
    private class Place(val p: Double, val before: Boolean, val backwards: Boolean, val iterationStart: Double)

    private val active: Double = if (duration == 0.0 || count == 0.0) 0.0 else duration * count

    private fun placeAt(time: Double): Place? {
        val local = (if (paused) start else time) - start - delay
        val before = local < 0
        val after = !before && local >= active
        if (before && fill != "backwards" && fill != "both") return null
        if (after && fill != "forwards" && fill != "both") return null
        // Web Animations 1, 4.9: the active time, the iteration and the way through it.
        val at = if (before) 0.0 else if (after) active else local
        val overall = if (duration == 0.0) (if (before) 0.0 else count) else at / duration
        var iteration = floor(overall)
        var p = overall - iteration
        if (overall == Double.POSITIVE_INFINITY) { iteration = 0.0; p = 1.0 }
        if (p == 0.0 && after && count != 0.0 && overall > 0) { p = 1.0; iteration-- }
        val odd = iteration % 2 != 0.0
        val backwards = when (direction) { "reverse" -> true; "alternate" -> odd; "alternate-reverse" -> !odd; else -> false }
        // A step at the start of the first keyframe waits for the end of the delay.
        return Place(if (backwards) 1 - p else p, before && !backwards, backwards, start + delay + iteration * duration)
    }

    /**
     * What the animation gives its properties at [time], each to [put] as its name, two values and
     * how much of the second counts. [under] is what the property has below the animation.
     */
    fun apply(time: Double, under: (String) -> Any?, put: (String, Any, Any, Double) -> Unit) {
        val place = placeAt(time) ?: return
        for (track in tracks) {
            val i = track.segment(place.p)
            val span = track.offsets[i + 1] - track.offsets[i]
            val part = if (span <= 0.0) 1.0 else (place.p - track.offsets[i]) / span
            val a = track.values[i] ?: under(track.name) ?: continue
            val b = track.values[i + 1] ?: under(track.name) ?: continue
            put(track.name, a, b, track.easings[i].at(part, place.before))
        }
    }

    /** When a property looks different next after [time], or infinity. [time] itself when something moves all the time. */
    fun nextChange(time: Double): Double {
        if (paused) return Double.POSITIVE_INFINITY
        if (time < start + delay) return start + delay
        if (time >= start + delay + active) return Double.POSITIVE_INFINITY
        val end = start + delay + active
        if (!moves) return end
        val place = placeAt(time) ?: return end
        var next = minOf(end, place.iterationStart + duration)
        for (track in tracks) {
            if (!track.moves) continue
            val i = track.segment(place.p)
            // Running down, a place on a keyframe belongs to the interval below it from now on.
            val edge = if (place.backwards) track.offsets[i] else track.offsets[i + 1]
            var q = edge
            if (!same(track.values[i], track.values[i + 1])) {
                val span = track.offsets[i + 1] - track.offsets[i]
                if (span > 0.0) q = track.offsets[i] + span * (track.easings[i].nextJump((place.p - track.offsets[i]) / span, place.backwards) ?: return time)
            }
            next = minOf(next, place.iterationStart + duration * (if (place.backwards) 1 - q else q))
        }
        return if (next > time) next else time
    }

    /** Whether a value is another one at another time. */
    val moves: Boolean = tracks.any { it.moves } && !paused

    /** When it ends for good, or infinity. */
    val end: Double get() = if (paused) 0.0 else start + delay + active

    companion object {
        private fun same(a: Any?, b: Any?): Boolean =
            a === b || (a is AnimationValue && b is AnimationValue && a.text == b.text)

        /**
         * The animations that [style] gives an element, in the order of `animation-name`, the last on
         * top. [startOf] says when the animation of a name began, and [read] reads a value of a
         * property, or answers null for one in error.
         */
        fun of(style: Map<String, String>, sheet: CssMotionSheet, startOf: (String) -> Double, read: (String, String) -> Any?): List<CssAnimation> {
            val names = CssMotionSheet.split(style["animation-name"] ?: return emptyList(), ',').map { it.trim('"', '\'') }
            fun part(name: String, i: Int): String =
                (style[name]?.let { CssMotionSheet.split(it, ',') }?.takeIf { it.isNotEmpty() }?.let { it[i % it.size] } ?: CssMotionSheet.PARTS.getValue(name)).trim()
            return names.mapIndexedNotNull { i, name ->
                val frames = sheet.keyframes[name] ?: return@mapIndexedNotNull null
                if (name == "none") return@mapIndexedNotNull null
                val easing = AnimationEasing.parse(part("animation-timing-function", i)) ?: AnimationEasing.EASE
                val count = part("animation-iteration-count", i).lowercase()
                CssAnimation(
                    name, startOf(name),
                    delay = CssMotionSheet.time(part("animation-delay", i)) ?: 0.0,
                    duration = CssMotionSheet.time(part("animation-duration", i))?.takeIf { it >= 0 } ?: 0.0,
                    count = if (count == "infinite") Double.POSITIVE_INFINITY else count.toDoubleOrNull()?.takeIf { it >= 0 && it.isFinite() } ?: 1.0,
                    direction = part("animation-direction", i).lowercase(),
                    fill = part("animation-fill-mode", i).lowercase(),
                    paused = part("animation-play-state", i).lowercase() == "paused",
                    tracks = tracks(frames, easing, read),
                )
            }
        }

        private fun tracks(frames: List<CssMotionSheet.Keyframe>, easing: AnimationEasing, read: (String, String) -> Any?): List<Track> {
            class Stop(val offset: Double, var value: Any?, val easing: AnimationEasing)
            val stops = LinkedHashMap<String, ArrayList<Stop>>()
            // Keyframes at one place are one: a later value of a property replaces an earlier one, and so does its easing.
            for ((offset, same) in frames.groupBy { it.offset }.toList().sortedBy { it.first }) {
                var own = easing
                for (frame in same) for ((name, value) in frame.declarations) if (name == "animation-timing-function") own = AnimationEasing.parse(value) ?: own
                for (frame in same) for ((name, raw) in frame.declarations) {
                    if (name.startsWith("animation")) continue
                    val value = read(name, raw) ?: continue
                    val list = stops.getOrPut(name) { ArrayList() }
                    val last = list.lastOrNull()
                    if (last != null && last.offset == offset) last.value = value else list += Stop(offset, value, own)
                }
            }
            return stops.map { (name, list) ->
                if (list.first().offset > 0.0) list.add(0, Stop(0.0, null, easing))
                if (list.last().offset < 1.0) list += Stop(1.0, null, easing)
                Track(name, DoubleArray(list.size) { list[it].offset }, list.map { it.value }, list.map { it.easing })
            }
        }
    }
}
