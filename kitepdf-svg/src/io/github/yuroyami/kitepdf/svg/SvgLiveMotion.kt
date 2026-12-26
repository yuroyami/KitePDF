package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.roundToLong

/**
 * The animations of an SVG that scripts change (#1378): the clock that they pause and set, the
 * animations that they begin and end, and what the events of an animation tell them. A script layer
 * keeps one for each outermost `svg` of its own tree, and gives [marks] to the copy of the tree that
 * it hands to the renderer, whose [SvgMotion] then goes on where this one is.
 *
 * Every time is in milliseconds. The one called `now` is on a clock of the caller, which runs on
 * while the SVG's own is paused. For one thread.
 *
 * @param root the outermost `svg` of the live tree. Say [treeChanged] after a change to it.
 * @param host what the document around the SVG declares for its elements.
 * @param sheets the text of that document's `@keyframes`.
 * @param hostFont the font of that document around the SVG, or null for the initial one.
 */
@KiteRawApi
public class SvgLiveMotion(
    private val root: KiteXmlNode.Element,
    private val host: () -> ((KiteXmlNode.Element) -> String?)?,
    private val sheets: () -> List<String>,
    private val hostFont: () -> SvgHostFont? = { null },
) {
    /** What the SVG's own clock is ahead of the caller's while it runs. */
    private var offset = 0L

    /** The time at which the clock stands: 0 before the document has loaded, and where a script paused it. */
    private var standing: Long? = 0L
    private var begun = false
    private var paused = false

    private val calls = HashMap<KiteXmlNode.Element, ArrayList<SmilInput>>()
    private var starts = HashMap<KiteXmlNode.Element, Map<String, Double>>()
    private var read = false
    private var timeline: SvgTimeline? = null
    private var heardTo = -1L

    /** What the scripts heard of at the very moment [heardTo]. */
    private var told: List<SvgTimeline.Happening> = emptyList()

    /** A call or an event came since, and what it began or ended may be at that same moment. */
    private var stirred = false

    /** Reads the tree again when somebody asks for it next. The clock goes on, and so does each animation that is still there. */
    public fun treeChanged() {
        read = false
    }

    private fun timeline(now: Long): SvgTimeline? {
        if (read) return timeline
        read = true
        val time = currentTime(now).toDouble()
        val found = HashMap<KiteXmlNode.Element, HashMap<String, Double>>()
        val next = SvgTimeline.of(
            root, host(), sheets(), hostFont()?.let { SvgInherited(font = it) }, inputsOf = { calls[it].orEmpty() },
            // An animation of CSS begins when its element first has it (CSS Animations 1, 3).
            startOf = { el, name -> (starts[el]?.get(name) ?: if (begun) time else 0.0).also { found.getOrPut(el) { HashMap() }[name] = it } },
        )
        starts = HashMap(found)
        timeline = next
        return next
    }

    /** Whether anything in the SVG is animated. */
    public fun moves(now: Long): Boolean = timeline(now) != null

    /* ── the clock (SVG 2, 5.11.2) ─────────────────────────────────────── */

    /** The document has loaded, or the SVG came into one that had, so its time runs. */
    public fun begin(now: Long) {
        if (begun) return
        begun = true
        val at = standing ?: 0L
        if (!paused) { standing = null; offset = at - now }
        // What begins with the document is news to its scripts too.
        heardTo = at * 1000 - 1
    }

    /** The time of the SVG's own clock. */
    public fun currentTime(now: Long): Long = maxOf(0L, standing ?: (now + offset))

    public val isPaused: Boolean get() = paused

    public fun pause(now: Long) {
        if (paused) return
        standing = currentTime(now)
        paused = true
    }

    public fun unpause(now: Long) {
        if (!paused) return
        paused = false
        if (begun) { offset = (standing ?: 0L) - now; standing = null }
    }

    /** Sets the SVG's own clock to [millis]. Going back takes back what scripts and events began after it. */
    public fun seek(millis: Long, now: Long) {
        val to = millis.coerceIn(0L, MAX_MILLIS)
        if (to < currentTime(now)) {
            for (list in calls.values) list.removeAll { it.time > to * 1000 }
            read = false
        }
        if (standing != null) standing = to else offset = to - now
        heardTo = to * 1000
        told = emptyList()
        stirred = false
    }

    /* ── the animations (SVG Animations 2, 2.18) ───────────────────────── */

    /** Begins the animation [element], or ends it when [end], [after] milliseconds from now. */
    public fun call(element: KiteXmlNode.Element, end: Boolean, after: Double, now: Long) {
        val t = timeline(now) ?: return
        if (!t.isAnimation(element) || !after.isFinite()) return
        add(listOf(SmilInput(currentTime(now) * 1000, emptySet(), listOf(element), end, (after * 1000).roundToLong())))
    }

    private fun add(inputs: List<SmilInput>) {
        for (input in inputs) {
            val list = calls.getOrPut(input.chain.single()) { ArrayList() }
            list += input
            // A script that begins an animation for each frame does not grow this for ever: the old calls count no more.
            if (list.size > MAX_CALLS) { list.removeAt(0); read = false }
        }
        timeline = timeline?.with(inputs)
        stirred = true
    }

    /** An event called [name] came to the first of [chain], and went up through the rest. Answers whether an animation waited for it. */
    public fun event(name: String, chain: List<KiteXmlNode.Element>, now: Long): Boolean {
        val inputs = timeline(now)?.callsOf(setOf(name.lowercase()), chain, currentTime(now) * 1000).orEmpty()
        if (inputs.isNotEmpty()) add(inputs)
        return inputs.isNotEmpty()
    }

    public fun isAnimation(element: KiteXmlNode.Element, now: Long): Boolean = timeline(now)?.isAnimation(element) == true

    /** When the interval of [element] that runs, or the next one, begins, or null when there is none. */
    public fun startTime(element: KiteXmlNode.Element, now: Long): Double? =
        timeline(now)?.startTime(element, currentTime(now) * 1000)?.let { it / 1000.0 }

    /** The simple duration of [element], or null when it has none or never ends. */
    public fun simpleDuration(element: KiteXmlNode.Element, now: Long): Double? =
        timeline(now)?.simpleDuration(element)?.takeIf { it != SMIL_INDEFINITE }?.let { it / 1000.0 }

    /** What the animations give the attribute or the property [name] of [element] now, as it is written, or null when none does. */
    public fun valueOf(element: KiteXmlNode.Element, name: String, now: Long): String? =
        timeline(now)?.valueOf(element, name.lowercase(), currentTime(now) * 1000)

    /* ── the events (SVG Animations 2, 2.17) ───────────────────────────── */

    /** An event for the scripts: `beginEvent`, `endEvent`, or `repeatEvent` with the count of the iteration that begins. */
    public class Happening internal constructor(public val element: KiteXmlNode.Element, public val name: String, public val repeat: Int)

    /** What happened since this was last asked, in order. */
    public fun happenings(now: Long): List<Happening> {
        if (!begun) return emptyList()
        val to = currentTime(now) * 1000
        val from = if (stirred) heardTo - 1 else heardTo
        if (to <= from) return emptyList()
        val news = timeline(now)?.happenings(from, to).orEmpty()
            .filter { h -> h.time > heardTo || told.none { it.element === h.element && it.name == h.name && it.time == h.time } }
        told = (if (to == heardTo) told else emptyList()) + news.filter { it.time == to }
        heardTo = to
        stirred = false
        return news.map { Happening(it.element, it.name, it.repeat) }
    }

    /** How long until something happens, or null when nothing does by itself. */
    public fun untilHappening(now: Long): Long? {
        if (!begun) return null
        if (stirred) return 0
        if (standing != null) return null
        val time = currentTime(now)
        val next = timeline(now)?.nextHappening(minOf(heardTo, time * 1000)) ?: return null
        return maxOf(0L, (next + 999) / 1000 - time)
    }

    /* ── what the renderer gets ────────────────────────────────────────── */

    /**
     * The attributes that a copy of the tree needs, by the element here that each is a copy of, so that
     * the copy's [SvgMotion] shows the time of this one when it is asked for `now`. Empty when nothing moves.
     */
    public fun marks(now: Long): Map<KiteXmlNode.Element, Map<String, String>> {
        if (timeline(now) == null) return emptyMap()
        val out = HashMap<KiteXmlNode.Element, HashMap<String, String>>()
        fun put(el: KiteXmlNode.Element, name: String, value: String) { out.getOrPut(el) { HashMap() }[name] = value }
        put(root, SvgMotionState.CLOCK, SvgMotionState.textOf(SvgMotionState.Clock(offset, standing)))
        for ((el, list) in calls) if (list.isNotEmpty()) put(el, SvgMotionState.INPUTS, SvgMotionState.textOf(list))
        for ((el, names) in starts) {
            val text = SvgMotionState.textOf(names)
            if (text.isNotEmpty()) put(el, SvgMotionState.STARTS, text)
        }
        return out
    }

    private companion object {
        const val MAX_CALLS = 200
        const val MAX_MILLIS = 32_000_000_000_000L
    }
}
