package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.css.StyleResolver
import io.github.yuroyami.kitepdf.svg.SvgLiveMotion

/**
 * The animations of the SVGs in a script's tree (#1378): one [SvgLiveMotion] for each outermost
 * `svg`, which holds the clock that `pauseAnimations()` and `setCurrentTime()` work on, and the
 * calls and events that began an animation.
 *
 * The live tree never holds a value of an animation, so a script reads its own attributes back.
 * What the page draws moves by itself: the copy of the tree that the layout gets carries where each
 * clock is, and no frame touches the tree or its version.
 *
 * @param now the clock of the window, in milliseconds.
 */
internal class SvgMotionHost(
    private val dom: ScriptDom,
    private val outermost: (KiteXmlNode.Element) -> KiteXmlNode.Element?,
    private val host: (KiteXmlNode.Element) -> StyleResolver.LiveSvgHost?,
    private val keyframes: () -> List<String>,
    private val now: () -> Long,
) {
    private var live: Map<KiteXmlNode.Element, SvgLiveMotion> = emptyMap()
    private var seen = -1
    private var loaded = false

    /** Whether a script listens for the events of an animation, so the host has to wake for them. */
    private var heard = false

    /** What the layout's tree was last given. */
    private var given: Map<KiteXmlNode.Element, Map<String, String>> = emptyMap()

    /** Copies of elements with the values that they have now, each made once so that `animVal` answers one object. */
    private val shadows = HashMap<KiteXmlNode.Element, HashMap<String, KiteXmlNode.Element>>()

    /** The motions of the SVGs that the tree has now. One that comes in later starts its own clock then. */
    private fun sync(): Collection<SvgLiveMotion> {
        if (seen == dom.version) return live.values
        seen = dom.version
        val next = LinkedHashMap<KiteXmlNode.Element, SvgLiveMotion>()
        val pending = arrayListOf(dom.root)
        while (pending.isNotEmpty()) {
            val e = pending.removeAt(pending.lastIndex)
            if (e.tag == "svg" && outermost(e) === e) {
                next[e] = live[e]?.also { it.treeChanged() } ?: SvgLiveMotion(e, { host(e)?.style }, keyframes, { host(e)?.font })
                continue
            }
            for (i in e.children.indices.reversed()) (e.children[i] as? KiteXmlNode.Element)?.let(pending::add)
        }
        live = next
        if (loaded) for (m in next.values) m.begin(now())
        return next.values
    }

    private fun of(el: KiteXmlNode.Element): SvgLiveMotion? {
        sync()
        return outermost(el)?.let { live[it] }
    }

    /** The document has loaded, so the clocks run (SVG 2, 5.11.2). */
    fun begin() {
        loaded = true
        for (m in sync()) m.begin(now())
    }

    /** Whether the page shows other clocks, or another call, than the scripts left now. */
    fun changed(): Boolean = marks() != given

    private fun marks(): Map<KiteXmlNode.Element, Map<String, String>> {
        val at = now()
        val out = HashMap<KiteXmlNode.Element, Map<String, String>>()
        for (m in sync()) out += m.marks(at)
        return out
    }

    /** Writes the clocks into the layout's copy of the tree, by [copies]. */
    fun write(copies: Map<KiteXmlNode.Element, KiteXmlNode.Element>) {
        given = marks()
        for ((el, marks) in given) copies[el]?.let { it.attrs += marks }
    }

    /** What an event of [name] at [target] begins or ends. */
    private fun event(target: KiteXmlNode.Element, name: String, bubbles: Boolean) {
        val motion = of(target) ?: return
        val chain = ArrayList<KiteXmlNode.Element>()
        var at: KiteXmlNode.Element? = target
        while (at != null) {
            chain += at
            at = if (bubbles) at.parent else null
        }
        motion.event(name, chain, now())
    }

    /** Begins the animation that the link around [target] names, if it names one (SVG Animations 2, 2.5). */
    fun follow(target: KiteXmlNode.Element): Boolean {
        val motion = of(target) ?: return false
        var at: KiteXmlNode.Element? = target
        while (at != null && at.tag != "a") at = at.parent
        val id = at?.attrs?.get("href")?.trim()?.takeIf { it.startsWith("#") }?.substring(1) ?: return false
        val animation = dom.byId(id)?.takeIf { motion.isAnimation(it, now()) } ?: return false
        motion.call(animation, end = false, 0.0, now())
        return true
    }

    /** What an animation gives [name] of [el] now, or null. */
    fun valueOf(el: KiteXmlNode.Element, name: String): String? = of(el)?.valueOf(el, name, now())

    /** What happened to the animations since the last call, as `[id, event, count, ...]` for the scripts. */
    fun happenings(): List<Any> = if (!heard) emptyList() else sync().flatMap { m ->
        m.happenings(now()).flatMap { listOf(dom.idOf(it.element), it.name, it.repeat) }
    }

    /** How long until a script hears of an animation, or null. */
    fun untilHappening(): Long? = if (!heard) null else sync().mapNotNull { it.untilHappening(now()) }.minOrNull()

    /** Forgets [el], whose tree no script holds any more. */
    fun forget(el: KiteXmlNode.Element) {
        shadows.remove(el)
    }

    /** Answers `K.motion(op, id, ...)`. */
    fun call(args: List<Any?>): Any? {
        val op = args.getOrNull(0) as? String ?: return null
        if (op == "hear") {
            // What happened before anybody listened is told to nobody.
            if (!heard && loaded) for (m in sync()) m.happenings(now())
            heard = true
            return null
        }
        val el = (args.getOrNull(1) as? Double)?.let { dom.element(it.toInt()) } ?: return null
        fun n(i: Int): Double = args.getOrNull(i) as? Double ?: 0.0
        val motion = of(el)
        val at = now()
        return when (op) {
            "time" -> (motion?.currentTime(at) ?: 0L) / 1000.0
            "seek" -> { motion?.seek((n(2) * 1000).toLong(), at); null }
            "pause" -> { motion?.pause(at); null }
            "unpause" -> { motion?.unpause(at); null }
            "paused" -> motion?.isPaused == true
            "begin", "end" -> { motion?.call(el, op == "end", n(2) * 1000, at); null }
            "start" -> motion?.startTime(el, at)?.div(1000)
            "simple" -> motion?.simpleDuration(el, at)?.div(1000)
            "event" -> { event(el, args.getOrNull(2)?.toString().orEmpty(), args.getOrNull(3) == true); null }
            "value" -> motion?.valueOf(el, args.getOrNull(2)?.toString().orEmpty(), at)
            // An element like this one with the value of now in the attribute, for the object that `animVal` answers.
            "shadow" -> {
                val name = args.getOrNull(2)?.toString().orEmpty()
                val value = motion?.valueOf(el, name, at) ?: return null
                val kept = shadows.getOrPut(el) { HashMap() }
                dom.idOf(dom.shadow(el, kept[name], name, value).also { kept[name] = it })
            }
            else -> null
        }
    }
}
