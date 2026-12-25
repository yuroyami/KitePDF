package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/** No end in sight. A time here is in microseconds, so a tenth of a second repeats without a drift. */
internal const val SMIL_INDEFINITE: Long = Long.MAX_VALUE

/** One entry of a `begin` or `end` list (SMIL 3, 5.4.1). */
internal sealed class SmilCondition {
    /** A time from the start of the document. */
    class At(val time: Long) : SmilCondition()

    /** A begin or an end of another animation, or its repeat number [repeat]. */
    class Sync(val base: KiteXmlNode.Element, val end: Boolean, val repeat: Int, val offset: Long) : SmilCondition()

    /** An event that reaches [base]. */
    class Event(val base: KiteXmlNode.Element, val name: String, val offset: Long) : SmilCondition()

    /** `indefinite`: a script or a link gives the time. */
    object Open : SmilCondition()

    companion object {
        /** Reads a list. An entry that is in error counts for nothing, and the others stay (SVG Animations 2, 2.7). */
        fun list(raw: String, own: KiteXmlNode.Element, byId: (String) -> KiteXmlNode.Element?): List<SmilCondition> =
            raw.split(';').mapNotNull { one(it.trim(), own, byId) }

        private fun one(s: String, own: KiteXmlNode.Element, byId: (String) -> KiteXmlNode.Element?): SmilCondition? {
            if (s.isEmpty()) return null
            if (s == "indefinite") return Open
            if (s[0].isDigit() || s[0] in "+-.") return signed(s)?.let(::At)
            var head = s
            var offset = 0L
            // An id may hold a dash, so the sign is the first one that a time follows.
            for (i in s.indices) if (s[i] == '+' || s[i] == '-') {
                val time = signed(s.substring(i)) ?: continue
                head = s.substring(0, i).trimEnd()
                offset = time
                break
            }
            var dot = -1
            for (i in head.indices) if (head[i] == '.' && (i == 0 || head[i - 1] != '\\')) { dot = i; break }
            val base = if (dot < 0) null else byId(head.substring(0, dot).replace("\\", "")) ?: return null
            val event = head.substring(dot + 1)
            val timed = base != null && base.tag in SMIL_TAGS
            return when {
                event == "begin" || event == "beginEvent" -> if (timed) Sync(base, end = false, repeat = 0, offset = offset) else null
                event == "end" || event == "endEvent" -> if (timed) Sync(base, end = true, repeat = 0, offset = offset) else null
                event.startsWith("repeat(") -> {
                    val n = event.substring(7).removeSuffix(")").trim().toIntOrNull()?.takeIf { it > 0 } ?: return null
                    if (timed) Sync(base, end = false, repeat = n, offset = offset) else null
                }
                // accessKey() and wallclock() name nothing that a picture knows.
                event.isEmpty() || !event.all { it.isLetterOrDigit() || it == '_' } -> null
                else -> Event(base ?: own, event.lowercase(), offset)
            }
        }

        private fun signed(s: String): Long? {
            val negative = s.startsWith('-')
            val time = clock(if (negative || s.startsWith('+')) s.substring(1).trim() else s) ?: return null
            return if (negative) -time else time
        }

        /** A clock value in microseconds: `02:30:03`, `00:10.5`, `3.2h`, `45min`, `30s`, `5ms` or `12.467` (SMIL 3, 5.4.1). */
        fun clock(raw: String): Long? {
            val s = raw.trim()
            if (s.isEmpty() || !(s[0].isDigit() || s[0] == '.')) return null
            fun micros(text: String, unit: Double): Long? {
                if (text.isEmpty() || !text.all { it.isDigit() || it == '.' }) return null
                val v = (text.toDoubleOrNull() ?: return null) * unit
                return if (v < LONGEST) (v + 0.5).toLong() else null
            }
            if (':' in s) {
                val parts = s.split(':')
                if (parts.size !in 2..3) return null
                val seconds = micros(parts.last(), 1e6)?.takeIf { it < 60_000_000 } ?: return null
                val minutes = parts[parts.size - 2].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
                val hours = if (parts.size == 3) parts[0].toIntOrNull()?.takeIf { it in 0..1_000_000 } ?: return null else 0
                return (hours * 3600L + minutes * 60L) * 1_000_000 + seconds
            }
            return when {
                s.endsWith("ms") -> micros(s.dropLast(2), 1e3)
                s.endsWith("min") -> micros(s.dropLast(3), 6e7)
                s.endsWith("h") -> micros(s.dropLast(1), 3.6e9)
                s.endsWith("s") -> micros(s.dropLast(1), 1e6)
                else -> micros(s, 1e6)
            }
        }

        /** A thousand years, so that a sum of a few times stays inside a Long. */
        private const val LONGEST = 3.2e16
    }
}

/** The animation elements, by tag as the parser gives it. */
internal val SMIL_TAGS: Set<String> = setOf("animate", "set", "animatetransform", "animatemotion", "animatecolor")

/** The timing attributes of one animation element. */
internal class SmilTimed(
    val element: KiteXmlNode.Element,
    val begins: List<SmilCondition>,
    val ends: List<SmilCondition>,
    /** The simple duration, or [SMIL_INDEFINITE]. */
    val dur: Long,
    val repeatCount: Double?,
    val repeatDur: Long?,
    private val min: Long,
    private val max: Long,
    val restart: Restart,
    val freeze: Boolean,
) {
    enum class Restart { ALWAYS, WHEN_NOT_ACTIVE, NEVER }

    /** Whether an end may still come that is not known now. */
    val openEnd: Boolean = ends.any { it !is SmilCondition.At }

    /** How long the animation plays, from its duration and its repeats alone (SMIL 3, 5.4.5, the intermediate active duration). */
    private val playing: Long = run {
        val counted = when {
            repeatCount == null -> null
            dur == SMIL_INDEFINITE || repeatCount == Double.POSITIVE_INFINITY -> SMIL_INDEFINITE
            else -> (dur * repeatCount).let { if (it >= 9e18) SMIL_INDEFINITE else it.toLong() }
        }
        minOf(counted ?: SMIL_INDEFINITE, repeatDur ?: SMIL_INDEFINITE).let { if (counted == null && repeatDur == null) dur else it }
    }

    /** The interval that starts at [begin] and that an `end` cuts at [end]. */
    fun interval(begin: Long, end: Long): SmilInterval {
        val cut = if (end == SMIL_INDEFINITE) playing else minOf(playing, end - begin)
        val active = if (max < min) cut else minOf(max, maxOf(min, cut))
        return SmilInterval(begin, sum(begin, active), sum(begin, minOf(playing, active)))
    }

    companion object {
        fun of(el: KiteXmlNode.Element, target: KiteXmlNode.Element, byId: (String) -> KiteXmlNode.Element?): SmilTimed {
            fun attr(name: String) = el.attrs[name]?.trim()?.takeIf { it.isNotEmpty() }
            fun duration(name: String): Long? = attr(name)?.let { if (it == "indefinite") SMIL_INDEFINITE else SmilCondition.clock(it)?.takeIf { v -> v > 0 } }
            return SmilTimed(
                el,
                begins = attr("begin")?.let { SmilCondition.list(it, target, byId) } ?: listOf(SmilCondition.At(0)),
                ends = attr("end")?.let { SmilCondition.list(it, target, byId) }.orEmpty(),
                dur = duration("dur") ?: SMIL_INDEFINITE,
                repeatCount = attr("repeatcount")?.let { if (it == "indefinite") Double.POSITIVE_INFINITY else it.toDoubleOrNull()?.takeIf { v -> v > 0 && v.isFinite() } },
                repeatDur = duration("repeatdur"),
                min = duration("min")?.takeIf { it != SMIL_INDEFINITE } ?: 0,
                max = duration("max") ?: SMIL_INDEFINITE,
                restart = when (attr("restart")) { "never" -> Restart.NEVER; "whenNotActive" -> Restart.WHEN_NOT_ACTIVE; else -> Restart.ALWAYS },
                freeze = attr("fill") == "freeze",
            )
        }

        fun sum(a: Long, b: Long): Long = if (a == SMIL_INDEFINITE || b == SMIL_INDEFINITE) SMIL_INDEFINITE else a + b
    }
}

/** One time that an animation runs: from [begin] to [end], and it moves until [playEnd], which a `min` may put before the end. */
internal class SmilInterval(val begin: Long, var end: Long, var playEnd: Long)

/** Something from outside the document that gives a time: an event on [chain], an element and those around it, or a call on one animation. */
internal class SmilInput(
    val time: Long,
    /** The names of the events, in lower case. Empty for a call. */
    val events: Set<String>,
    val chain: List<KiteXmlNode.Element>,
    /** For a call: whether it ends the animation, else it begins it. */
    val end: Boolean = false,
    /** For a call: how long after [time] it counts. */
    val offset: Long = 0,
)

/**
 * The intervals of all the animations of a document (SMIL 3, 5.4: the timing model). It runs the
 * document forward from one begin or end to the next, as far as somebody asks, and remembers the
 * intervals, so an earlier time is a look into a list. It forgets those of long ago, and a schedule
 * for a time before [forgotten] has to start again.
 */
internal class SmilSchedule(val timed: List<SmilTimed>, inputs: List<SmilInput> = emptyList()) {

    private class Instance(var time: Long, val source: SmilInterval?, val condition: SmilCondition.Sync?)

    /** A `begin` or an `end` list: the times that the file [written] down, which can be very many, and those that [came] from events and other animations. */
    private class Times(conditions: List<SmilCondition>) {
        private val written = conditions.filterIsInstance<SmilCondition.At>().map { it.time }.toLongArray().also { it.sort() }
        val came = ArrayList<Instance>()
        val size: Int get() = written.size + came.size

        /** The first time from [from] on, or after it when [strictly], or [SMIL_INDEFINITE] for none. */
        fun first(from: Long, strictly: Boolean): Long {
            var low = 0
            var high = written.size
            while (low < high) {
                val mid = (low + high) / 2
                if (written[mid] < from || (strictly && written[mid] == from)) low = mid + 1 else high = mid
            }
            var first = if (low < written.size) written[low] else SMIL_INDEFINITE
            for (i in came) if (i.time < first && (i.time > from || (!strictly && i.time == from))) first = i.time
            return first
        }
    }

    private class State(val timed: SmilTimed) {
        val begins = Times(timed.begins)
        val ends = Times(timed.ends)
        val intervals = ArrayList<SmilInterval>()
        var current: SmilInterval? = null
        var begun = false
        /** When the current interval was seen to begin. A begin before that does not start it again. */
        var begunAt = 0L
    }

    private class Dependent(val state: State, val begin: Boolean, val condition: SmilCondition.Sync)

    private val states = timed.map { State(it) }
    private val byElement = HashMap<KiteXmlNode.Element, State>().also { m -> states.forEach { m[it.timed.element] = it } }
    private val dependents = HashMap<State, ArrayList<Dependent>>()
    private val inputs = inputs.sortedBy { it.time }
    private var nextInput = 0
    private var now = 0L
    /** The steps of the question that is being answered. */
    private var steps = 0
    /** Whether the document stands still from here on, because it asks for work without an end. */
    private var stopped = false
    private val waitingToLook = ArrayDeque<State>()

    init {
        for (s in states) for (begin in listOf(true, false)) for (c in if (begin) s.timed.begins else s.timed.ends) when (c) {
            is SmilCondition.Sync -> byElement[c.base]?.let { dependents.getOrPut(it) { ArrayList() } += Dependent(s, begin, c) }
            else -> Unit
        }
        for (s in states) if (s.current == null) { replace(s, resolve(s)); drain() }
    }

    /* ── the model ─────────────────────────────────────────────────────── */

    /** The next interval of [s] after those it had (SMIL 3, 5.4.5: getFirstInterval and getNextInterval). */
    private fun resolve(s: State): SmilInterval? {
        val t = s.timed
        val last = s.intervals.lastOrNull()
        if (last != null && t.restart == SmilTimed.Restart.NEVER) return null
        var after = last?.end ?: Long.MIN_VALUE
        // An interval of no length does not come again at the same time.
        var strictly = last != null && last.begin == last.end
        var used = last?.end
        repeat(s.begins.size + 1) {
            if (++steps > MAX_STEPS) { stopped = true; return null }
            val begin = s.begins.first(after, strictly)
            if (begin == SMIL_INDEFINITE) return null
            val interval = t.interval(begin, endAfter(s, begin, used) ?: return null)
            if (last != null || interval.end > 0 || (begin == 0L && interval.end == 0L)) return interval
            if (t.restart == SmilTimed.Restart.NEVER) return null
            after = interval.end
            strictly = interval.begin == interval.end
            used = interval.end
        }
        return null
    }

    /** The end that the `end` list gives an interval from [begin], indefinite for none, or null when it lets no such interval be. */
    private fun endAfter(s: State, begin: Long, used: Long?): Long? {
        if (s.timed.ends.isEmpty() && s.ends.size == 0) return SMIL_INDEFINITE
        val end = s.ends.first(begin, strictly = used == begin)
        return if (end == SMIL_INDEFINITE && s.ends.size > 0 && s.timed.ends.isNotEmpty() && !s.timed.openEnd) null else end
    }

    /** Makes [next] the interval of [s] to come, and tells the animations that wait for it. */
    private fun replace(s: State, next: SmilInterval?) {
        val before = s.current
        if (before != null && !s.begun) {
            if (next != null && next.begin == before.begin && next.end == before.end) return
            // It never was, so the times it gave are taken back.
            dependents[s]?.forEach { d -> (if (d.begin) d.state.begins else d.state.ends).came.removeAll { it.source === before } }
        }
        s.current = next
        s.begun = false
        tell(s, next, fresh = true)
    }

    private fun tell(s: State, interval: SmilInterval?, fresh: Boolean) {
        val waiting = dependents[s] ?: return
        for (d in waiting) {
            val list = (if (d.begin) d.state.begins else d.state.ends).came
            if (interval != null) {
                val time = timeOf(s.timed, interval, d.condition)
                val known = if (fresh) null else list.firstOrNull { it.source === interval && it.condition === d.condition }
                if (known != null) known.time = time else list += Instance(time, interval, d.condition)
            }
            waitingToLook += d.state
        }
    }

    /** Looks at every animation whose lists changed, one after the other, so a chain of a thousand needs no deep stack. */
    private fun drain() {
        var looks = 0
        while (waitingToLook.isNotEmpty()) {
            // Animations that move each other's begin back and back never agree.
            if (++looks > MAX_LOOKS) { waitingToLook.clear(); stopped = true; return }
            refresh(waitingToLook.removeFirst())
        }
    }

    private fun timeOf(t: SmilTimed, interval: SmilInterval, c: SmilCondition.Sync): Long = when {
        c.end -> SmilTimed.sum(interval.end, c.offset)
        c.repeat > 0 -> if (t.dur == SMIL_INDEFINITE || interval.begin + t.dur * c.repeat >= interval.playEnd) SMIL_INDEFINITE
            else interval.begin + t.dur * c.repeat + c.offset
        else -> interval.begin + c.offset
    }

    /** Looks at [s] again after its lists changed. */
    private fun refresh(s: State) {
        val current = s.current
        if (current == null || !s.begun) {
            val next = resolve(s)
            if (current == null && next == null) return
            replace(s, next)
        } else if (s.timed.ends.isNotEmpty() || s.ends.size > 0) {
            val end = endAfter(s, current.begin, null) ?: return
            val changed = s.timed.interval(current.begin, end)
            // What is past does not change, so an end that comes late counts now.
            changed.end = maxOf(changed.end, now)
            changed.playEnd = minOf(maxOf(changed.playEnd, minOf(now, current.playEnd)), changed.end)
            if (changed.end == current.end) return
            current.end = changed.end
            current.playEnd = changed.playEnd
            tell(s, current, fresh = false)
        }
    }

    /** When something happens to [s] next. */
    private fun nextOf(s: State): Long {
        val current = s.current ?: return SMIL_INDEFINITE
        if (!s.begun) return maxOf(current.begin, now)
        return minOf(current.end, restartOf(s, current))
    }

    private fun restartOf(s: State, current: SmilInterval): Long {
        if (s.timed.restart != SmilTimed.Restart.ALWAYS || s.begins.size < 2) return SMIL_INDEFINITE
        return s.begins.first(s.begunAt, strictly = true).let { if (it < current.end) it else SMIL_INDEFINITE }
    }

    /** The time of the next step, or [SMIL_INDEFINITE] when there is none. */
    private fun next(): Long {
        if (stopped) return SMIL_INDEFINITE
        var first = if (nextInput < inputs.size) maxOf(inputs[nextInput].time, now) else SMIL_INDEFINITE
        for (s in states) first = minOf(first, nextOf(s))
        return first
    }

    private fun step(time: Long) {
        now = time
        while (nextInput < inputs.size && inputs[nextInput].time <= time) take(inputs[nextInput++], time)
        for (s in states) while (nextOf(s) == time) {
            if (++steps > MAX_STEPS) { stopped = true; return }
            val current = s.current ?: break
            if (!s.begun) {
                s.begun = true
                s.begunAt = time
                s.intervals += current
                if (s.intervals.size > 2 * KEPT_INTERVALS) {
                    s.intervals.subList(0, KEPT_INTERVALS).clear()
                    forgotten = maxOf(forgotten, s.intervals.first().begin)
                }
                // Times that a finished interval left behind are of no more use.
                if (s.begins.came.size > KEPT_TIMES) s.begins.came.removeAll { it.source != null && it.time < current.begin }
                if (s.ends.came.size > KEPT_TIMES) s.ends.came.removeAll { it.source != null && it.time < current.begin }
            } else {
                if (time < current.end) {
                    current.end = time
                    current.playEnd = minOf(current.playEnd, time)
                    tell(s, current, fresh = false)
                }
                replace(s, resolve(s))
            }
            drain()
        }
    }

    private fun take(input: SmilInput, time: Long) {
        for (s in states) {
            val active = s.begun && s.current.let { it != null && time < it.end }
            fun begin(at: Long) {
                if (active && s.timed.restart != SmilTimed.Restart.ALWAYS) return
                if (s.intervals.isNotEmpty() && s.timed.restart == SmilTimed.Restart.NEVER) return
                s.begins.came += Instance(at, null, null)
                refresh(s)
                drain()
            }
            fun end(at: Long) {
                if (!active) return
                s.ends.came += Instance(at, null, null)
                refresh(s)
                drain()
            }
            if (input.events.isEmpty()) {
                if (input.chain.firstOrNull() === s.timed.element) if (input.end) end(time + input.offset) else begin(time + input.offset)
                continue
            }
            // An event that both begins and ends an animation ends the one that runs, else begins one.
            val matches = { c: SmilCondition -> c is SmilCondition.Event && c.name in input.events && input.chain.any { it === c.base } }
            for (c in s.timed.ends) if (matches(c)) end(time + (c as SmilCondition.Event).offset)
            for (c in s.timed.begins) if (matches(c)) begin(time + (c as SmilCondition.Event).offset)
        }
    }

    /* ── the answers ───────────────────────────────────────────────────── */

    /** The intervals before this time may be gone. */
    var forgotten: Long = Long.MIN_VALUE
        private set

    /** Whether the last [advance] did not come as far as it was asked. Another one goes on from there. */
    var isBehind: Boolean = false
        private set

    /** Runs the document up to [time], with what happens at that time, or as far as [ENOUGH_STEPS] bring it. */
    fun advance(time: Long) {
        steps = 0
        isBehind = false
        val from = now
        while (true) {
            val next = next()
            if (next == SMIL_INDEFINITE || next > time) break
            if (steps > ENOUGH_STEPS) {
                if (now - from >= SLOWEST) { isBehind = true; return }
                stopped = true
                break
            }
            step(next)
        }
        if (time > now) now = time
    }

    /** Whether the document ends after a bounded number of steps. False for two animations that start each other for ever. */
    fun settle(): Boolean {
        repeat(SETTLE_STEPS) {
            val next = next()
            if (next == SMIL_INDEFINITE) return true
            step(next)
        }
        return false
    }

    /** The intervals of animation [index] that have begun so far, without those before [forgotten]. */
    fun intervals(index: Int): List<SmilInterval> = states[index].intervals

    /** The interval of [index] that [time] is in or after, or null before the first. Call [advance] before. */
    fun intervalAt(index: Int, time: Long): SmilInterval? = states[index].intervals.let { it.getOrNull(firstAfter(it, time) - 1) }

    /** The place in [list] of the first interval that begins after [time]. */
    private fun firstAfter(list: List<SmilInterval>, time: Long): Int {
        var low = 0
        var high = list.size
        while (low < high) {
            val mid = (low + high) / 2
            if (list[mid].begin <= time) low = mid + 1 else high = mid
        }
        return low
    }

    /** When [index] begins or ends next after [time], or [SMIL_INDEFINITE]. Call [advance] before. */
    fun nextEvent(index: Int, time: Long): Long {
        val s = states[index]
        var first = SMIL_INDEFINITE
        val at = intervalAt(index, time)
        if (at != null) for (t in longArrayOf(at.playEnd, at.end)) if (t > time) first = minOf(first, t)
        s.intervals.getOrNull(firstAfter(s.intervals, time))?.let { first = minOf(first, it.begin) }
        s.current?.let { if (!s.begun && it.begin > time) first = minOf(first, it.begin) }
        if (now >= time) nextOf(s).let { if (it > time) first = minOf(first, it) }
        return first
    }

    /** The begin of the interval that [index] is in, or of the next one, as `getStartTime` answers it, or null for none. */
    fun startTime(index: Int, time: Long): Long? {
        val s = states[index]
        return s.current?.begin ?: intervalAt(index, time)?.takeIf { it.end > time }?.begin
    }

    private companion object {
        /** The steps after which one question has its answer. A loader of 36 animations that start each other takes an hour and a half for them. */
        const val ENOUGH_STEPS = 400_000
        /** A document that comes less far than this in [ENOUGH_STEPS] stands still: animations that start each other in no time never end. */
        const val SLOWEST = 1_000_000L
        /** The same for what happens at one time. */
        const val MAX_STEPS = 2 * ENOUGH_STEPS
        const val KEPT_INTERVALS = 1_000
        const val MAX_LOOKS = 200_000
        const val SETTLE_STEPS = 2_000
        const val KEPT_TIMES = 64
    }
}
