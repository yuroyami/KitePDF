package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The reference box of an element's CSS transform, asked when the element is as the time makes it. */
internal class SvgBox(val x: Double, val y: Double, val width: Double, val height: Double)

/**
 * All the animations of one SVG, SMIL and CSS, read once from its tree, which it never changes. It
 * answers which attributes, properties and transforms the time gives which element, and when they
 * change next. Times are in microseconds of the document. Safe from any thread.
 */
internal class SvgTimeline private constructor(
    val root: KiteXmlNode.Element,
    private val timed: List<SmilTimed>,
    private val inputs: List<SmilInput>,
    /** The elements that move, each with what moves it. */
    val targets: List<Target>,
    /** The CSS animations that began, to go on when a script changed the tree. */
    val sheetTargets: Map<KiteXmlNode.Element, List<CssAnimation>>,
    /** One for all the timelines of a tree, because they share what the targets keep. */
    private val lock: KiteLock = KiteLock(),
) {
    /** One `animate` of one attribute: the [index] of its timing. */
    internal class Use(val index: Int, val effect: SmilEffect)

    /** One element that moves. */
    class Target internal constructor(
        val element: KiteXmlNode.Element,
        internal val values: MutableMap<String, MutableList<Use>>,
        internal val base: (String) -> Any?,
        internal val sheet: List<CssAnimation>,
        /** False for an element that nobody can see at any time, such as one in a definition that nothing uses. It moves, and no frame is drawn for it, except when it starts or ends one that is seen (#1412). */
        internal val isSeen: Boolean = true,
    )

    /** What the time gives one element: attributes and properties as they are written, and a transform. */
    class Frame(val attributes: Map<String, String>, val properties: Map<String, String>, val transform: Transform?)

    /** The transform that the time gives. The CSS functions wait for the reference box. */
    class Transform internal constructor(
        /** The motion of `animateMotion`, around everything else. */
        val motion: KiteMatrix?,
        private val lists: Map<String, Triple<List<CssTransformItem>, List<CssTransformItem>, Double>>,
        private val origin: Pair<CssLength, CssLength>?,
        private val offset: KiteMatrix?,
    ) {
        /** Whether CSS says the transform, which then replaces the one of the attribute. */
        val replaces: Boolean get() = lists.isNotEmpty() || offset != null

        fun css(box: SvgBox): KiteMatrix {
            fun part(name: String): KiteMatrix = lists[name]?.let { (a, b, p) ->
                CssTransform.matrixOf(CssTransform.mix(a, b, p, box.width, box.height), box.width, box.height)
            } ?: KiteMatrix.IDENTITY
            // CSS Transforms 2, 9: translate, rotate, scale, offset and transform in this order, around the origin.
            var m = part("translate").concat(part("rotate")).concat(part("scale"))
            if (offset != null) m = m.concat(offset)
            m = m.concat(part("transform"))
            return CssTransform.around(m, origin, box)
        }
    }

    private var schedule = SmilSchedule(timed, inputs)

    /** Runs the schedule up to [time]. One that forgot what was at [from] starts again. */
    private fun advance(time: Long, from: Long = time) {
        if (from < schedule.forgotten) schedule = SmilSchedule(timed, inputs)
        schedule.advance(time)
    }

    /** The animations that one that somebody sees waits for, and those that these wait for. */
    private val timers: Set<Int> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val places = HashMap<KiteXmlNode.Element, Int>()
        timed.forEachIndexed { i, t -> places[t.element] = i }
        val out = HashSet<Int>()
        val open = ArrayList<Int>()
        for (target in targets) if (target.isSeen) for (list in target.values.values) list.mapTo(open) { it.index }
        while (open.isNotEmpty()) {
            val t = timed[open.removeAt(open.lastIndex)]
            for (list in listOf(t.begins, t.ends)) for (c in list) {
                val base = (c as? SmilCondition.Sync)?.let { places[it.base] } ?: continue
                if (out.add(base)) open += base
            }
        }
        out
    }

    /** The places in [targets], those deepest in the tree first: the box of a group is around what moves in it. */
    val innerFirst: List<Int> by lazy { targets.indices.sortedByDescending { i -> generateSequence(targets[i].element) { it.parent }.count() } }

    /** This timeline with [more] that happened. */
    fun with(more: List<SmilInput>): SvgTimeline = SvgTimeline(root, timed, inputs + more, targets, sheetTargets, lock)

    /* ── the values ────────────────────────────────────────────────────── */

    /** What [time] gives each of [targets], in the same order. Null for one that is as it is without animation. */
    fun frames(time: Long): List<Frame?> = lock.withLock {
        advance(time)
        targets.map { frame(it, time) }
    }

    /** The effects on one attribute that count at [time], the later begin on top, then the later in the document (SMIL 3, 12.3). */
    private fun active(list: List<Use>, time: Long): List<Pair<SmilEffect, SmilPhase>> {
        val found = ArrayList<Triple<Use, SmilPhase, Long>>()
        for (use in list) {
            val interval = schedule.intervalAt(use.index, time) ?: continue
            found += Triple(use, SmilPhase.at(timed[use.index], interval, time) ?: continue, interval.begin)
        }
        return (if (found.size < 2) found else found.sortedBy { it.third }).map { it.first.effect to it.second }
    }

    private fun smil(target: Target, name: String, time: Long): AnimationValue? {
        var value: AnimationValue? = null
        for ((effect, phase) in active(target.values[name] ?: return null, time)) {
            val under = value
            value = (effect as SmilEffect.Attribute).value(phase) { under ?: target.base(name) as? AnimationValue }
        }
        return value
    }

    private fun frame(target: Target, time: Long): Frame? {
        val attributes = HashMap<String, String>()
        val properties = HashMap<String, String>()
        val values = HashMap<String, AnimationValue>()
        var motion: KiteMatrix? = null
        for ((name, list) in target.values) when (name) {
            MOTION -> for ((effect, phase) in active(list, time)) motion = (effect as SmilEffect.Motion).value(phase, motion ?: KiteMatrix.IDENTITY)
            in TRANSFORMS -> {
                var text: String? = null
                for ((effect, phase) in active(list, time)) text = (effect as SmilEffect.Transform).value(phase, text ?: target.element.attrs[name].orEmpty())
                if (text != null) attributes[name] = text
            }
            else -> smil(target, name, time)?.let { values[name] = it }
        }
        val lists = HashMap<String, Triple<List<CssTransformItem>, List<CssTransformItem>, Double>>()
        var origin: Pair<CssLength, CssLength>? = null
        var distance: CssLength? = null
        for (animation in target.sheet) animation.apply(
            time / 1000.0,
            under = { name ->
                values[name] ?: lists[name]?.let { (a, b, p) -> if (p < 0.5) a else b }
                    ?: (if (name == ORIGIN) origin else if (name == DISTANCE) distance else null) ?: target.base(name)
            },
        ) { name, a, b, p ->
            when (name) {
                in LISTS -> @Suppress("UNCHECKED_CAST") (lists.put(name, Triple(a as List<CssTransformItem>, b as List<CssTransformItem>, p)))
                ORIGIN -> @Suppress("UNCHECKED_CAST") {
                    val x = a as Pair<CssLength, CssLength>
                    val y = b as Pair<CssLength, CssLength>
                    origin = x.first.mix(y.first, p) to x.second.mix(y.second, p)
                }
                DISTANCE -> distance = (a as CssLength).mix(b as CssLength, p)
                else -> values[name] = mixed(name, a as AnimationValue, b as AnimationValue, p)
            }
        }
        for ((name, value) in values) {
            val text = if (name in PARTS_OF_ONE && value is AnimationValue.Numbers) value.with(doubleArrayOf(value.values[0].coerceIn(0.0, 1.0))).text else value.text
            if (name in SvgStyles.PROPERTIES && name !in SvgStyles.CSS_ONLY) properties[name] = text else attributes[name] = text
        }
        // An element with an animation stays on its path before and after that.
        val offset = if (distance == null && lists.isEmpty() && target.sheet.isEmpty()) null else offset(target, distance)
        var transform: Transform? = null
        if (lists.isNotEmpty() || offset != null || motion != null || origin != null) {
            // The parts that CSS gives and no animation touches stay as they are.
            if (lists.isNotEmpty() || offset != null || origin != null) for (name in LISTS) if (name !in lists) {
                @Suppress("UNCHECKED_CAST")
                val list = target.base(name) as? List<CssTransformItem>
                if (!list.isNullOrEmpty()) lists[name] = Triple(list, list, 0.0)
            }
            @Suppress("UNCHECKED_CAST")
            transform = Transform(motion, lists, origin ?: target.base(ORIGIN) as? Pair<CssLength, CssLength>, offset)
        }
        if (attributes.isEmpty() && properties.isEmpty() && transform == null) return null
        return Frame(attributes, properties, transform)
    }

    private fun mixed(name: String, a: AnimationValue, b: AnimationValue, p: Double): AnimationValue {
        AnimationValue.mix(a, b, p, css = true)?.let { return it }
        // An element that is visible at one end is so all the way between (CSS Display 4, 4).
        if (name == "visibility" && a.text != b.text && (a.text == "visible" || b.text == "visible")) {
            return if (p <= 0.0) a else if (p >= 1.0) b else if (a.text == "visible") a else b
        }
        if (name == "display" && (a.text == "none") != (b.text == "none")) {
            return if (p <= 0.0) a else if (p >= 1.0) b else if (a.text == "none") b else a
        }
        return if (p < 0.5) a else b
    }

    /** Where `offset-distance` puts the element on its `offset-path` (Motion Path 1). */
    private fun offset(target: Target, distance: CssLength?): KiteMatrix? {
        val path = target.base(PATH) as? PathLength ?: return null
        val at = path.along((distance ?: target.base(DISTANCE) as? CssLength ?: CssLength.ZERO).of(path.total))
        val words = (target.base(TURN) as? String ?: "auto").lowercase().split(' ').filter { it.isNotEmpty() }
        var angle = words.firstNotNullOfOrNull { CssTransform.angle(it) }?.let { it * PI / 180 } ?: 0.0
        if ("reverse" in words) angle += at[2] + PI else if ("auto" in words || words.isEmpty()) angle += at[2]
        return KiteMatrix(cos(angle), sin(angle), -sin(angle), cos(angle), at[0], at[1])
    }

    /** The value that [time] gives the attribute [name] of [element], as text, or null when no animation gives it one. */
    fun valueOf(element: KiteXmlNode.Element, name: String, time: Long): String? = lock.withLock {
        val target = targets.firstOrNull { it.element === element } ?: return null
        advance(time)
        val frame = frame(target, time) ?: return null
        frame.attributes[name] ?: frame.properties[name]
    }

    /* ── the time ──────────────────────────────────────────────────────── */

    /** When the picture looks different next after [time], [time] itself while it moves all the time, or null when it never does again by itself. */
    fun nextChange(time: Long): Long? = lock.withLock {
        advance(time)
        if (schedule.isBehind) return time
        var next = SMIL_INDEFINITE
        // One that nobody sees can be what starts one that somebody does.
        for (i in timers) next = minOf(next, schedule.nextEvent(i, time))
        for (target in targets) if (target.isSeen) {
            for (list in target.values.values) for (use in list) {
                next = minOf(next, schedule.nextEvent(use.index, time))
                next = minOf(next, nextInside(use, time))
                if (next <= time) return time
            }
            for (animation in target.sheet) {
                val change = animation.nextChange(time / 1000.0)
                if (change.isInfinite()) continue
                // Rounded up, so that at the time of the change it has happened.
                next = minOf(next, kotlin.math.ceil(change * 1000 - 1e-3).toLong())
                if (next <= time) return time
            }
        }
        if (next == SMIL_INDEFINITE) null else next
    }

    /** When the value of a running animation changes next inside its simple duration. */
    private fun nextInside(use: Use, time: Long): Long {
        val t = timed[use.index]
        val interval = schedule.intervalAt(use.index, time) ?: return SMIL_INDEFINITE
        if (time >= interval.playEnd || t.dur == SMIL_INDEFINITE || !use.effect.moves) return SMIL_INDEFINITE
        val phase = SmilPhase.at(t, interval, time) ?: return SMIL_INDEFINITE
        val still = use.effect.stillUntil(phase) ?: return time
        val start = interval.begin + (time - interval.begin) / t.dur * t.dur
        val at = start + kotlin.math.ceil(still * t.dur - 1e-6).toLong()
        return if (at > time) at else time
    }

    /** When the last change is, or null when the picture moves for ever. */
    val duration: Long? by lazy {
        lock.withLock {
            // The end is a question about the whole document, so a schedule of its own runs through it.
            val whole = SmilSchedule(timed, inputs)
            if (!whole.settle()) return@lazy null
            var last = 0L
            for (target in targets) if (target.isSeen) {
                for (list in target.values.values) for (use in list) {
                    for (interval in whole.intervals(use.index)) {
                        last = maxOf(last, interval.begin)
                        val moves = use.effect.moves && timed[use.index].dur != SMIL_INDEFINITE
                        if (interval.playEnd != SMIL_INDEFINITE) last = maxOf(last, interval.playEnd) else if (moves) return@lazy null
                        if (interval.end != SMIL_INDEFINITE) last = maxOf(last, interval.end)
                    }
                }
                for (animation in target.sheet) {
                    if (animation.end.isInfinite()) { if (animation.moves) return@lazy null } else last = maxOf(last, (animation.end * 1000).toLong())
                }
            }
            last
        }
    }

    /* ── what happens ──────────────────────────────────────────────────── */

    /** The animations that an event named in [names] on [chain] begins or ends, as calls, which need no event any more. */
    fun callsOf(names: Set<String>, chain: List<KiteXmlNode.Element>, time: Long): List<SmilInput> {
        val out = ArrayList<SmilInput>()
        for (t in timed) for (end in listOf(true, false)) for (c in if (end) t.ends else t.begins) {
            if (c is SmilCondition.Event && c.name in names && chain.any { it === c.base }) out += SmilInput(time, emptySet(), listOf(t.element), end, c.offset)
        }
        return out
    }

    fun isAnimation(element: KiteXmlNode.Element): Boolean = timed.any { it.element === element }

    fun startTime(element: KiteXmlNode.Element, time: Long): Long? = lock.withLock {
        advance(time)
        val i = timed.indexOfFirst { it.element === element }
        if (i < 0) null else schedule.startTime(i, time)
    }

    fun simpleDuration(element: KiteXmlNode.Element): Long? = timed.firstOrNull { it.element === element }?.dur

    /** Something that a script hears of: [name] is `beginEvent`, `endEvent` or `repeatEvent`. */
    class Happening(val element: KiteXmlNode.Element, val name: String, val repeat: Int, val time: Long)

    /** What begins, repeats and ends after [from] and not after [to], in order. */
    fun happenings(from: Long, to: Long): List<Happening> = lock.withLock {
        advance(to, from)
        val out = ArrayList<Happening>()
        for ((i, t) in timed.withIndex()) for (interval in schedule.intervals(i)) {
            if (interval.begin > to) break
            if (interval.end <= from) continue
            if (interval.begin > from) out += Happening(t.element, "beginEvent", 0, interval.begin)
            if (t.dur != SMIL_INDEFINITE) {
                var n = maxOf(1L, (from - interval.begin) / t.dur + 1)
                while (interval.begin + n * t.dur < interval.playEnd && interval.begin + n * t.dur <= to && out.size < MAX_HAPPENINGS) {
                    out += Happening(t.element, "repeatEvent", n.toInt(), interval.begin + n * t.dur)
                    n++
                }
            }
            if (interval.end <= to) out += Happening(t.element, "endEvent", 0, interval.end)
        }
        out.sortedBy { it.time }
    }

    /** When something that a script hears of happens next after [time], or null. */
    fun nextHappening(time: Long): Long? = lock.withLock {
        advance(time)
        if (schedule.isBehind) return time
        var next = SMIL_INDEFINITE
        for ((i, t) in timed.withIndex()) {
            next = minOf(next, schedule.nextEvent(i, time))
            val interval = schedule.intervalAt(i, time) ?: continue
            if (time < interval.playEnd && t.dur != SMIL_INDEFINITE) {
                val at = interval.begin + ((time - interval.begin) / t.dur + 1) * t.dur
                if (at < interval.playEnd) next = minOf(next, at)
            }
        }
        if (next == SMIL_INDEFINITE) null else next
    }

    companion object {
        private const val MOTION = "\u0000motion"
        private const val ORIGIN = "transform-origin"
        private const val DISTANCE = "offset-distance"
        private const val PATH = "offset-path"
        private const val TURN = "offset-rotate"
        private const val MAX_HAPPENINGS = 1000
        private const val MAX_KEYFRAME_VALUES = 1_000_000
        private val TRANSFORMS = setOf("transform", "gradienttransform", "patterntransform")
        private val LISTS = setOf("translate", "rotate", "scale", "transform")
        private val PARTS_OF_ONE = setOf("opacity", "fill-opacity", "stroke-opacity", "stop-opacity", "flood-opacity")

        /** Elements whose percentages are parts of the box they paint, unless they say otherwise. */
        private val FRACTIONS = setOf("lineargradient", "radialgradient", "stop", "pattern", "mask", "filter")

        /** What an attribute or a property is when nobody says it (SVG 2, the initial values). */
        private val VIEWPORTS = setOf("svg", "symbol", "marker", "pattern", "image")
        private val INITIAL: Map<String, String> = mapOf(
            "opacity" to "1", "fill-opacity" to "1", "stroke-opacity" to "1", "stop-opacity" to "1", "flood-opacity" to "1", "fill" to "black",
            "stroke" to "none", "stroke-width" to "1", "stroke-miterlimit" to "4", "stroke-dasharray" to "none", "font-size" to "16",
            "color" to "black", "stop-color" to "black", "flood-color" to "black", "lighting-color" to "white", "visibility" to "visible",
            "display" to "inline", "fill-rule" to "nonzero", "clip-rule" to "nonzero",
            "marker" to "none", "marker-start" to "none", "marker-mid" to "none", "marker-end" to "none", "overflow" to "visible",
            "stroke-linecap" to "butt", "stroke-linejoin" to "miter", "text-anchor" to "start",
            "markerwidth" to "3", "markerheight" to "3", "stddeviation" to "0", "points" to "", "viewbox" to "",
        )

        /**
         * The timeline of the SVG under [root], or null when nothing in it moves, which one pass over
         * the tree finds out. [host] gives the declarations of the document around the SVG for an
         * element, and [sheets] the text of its rules about motion. [inputsOf] gives the calls that an
         * animation element had, and [startOf] when the CSS animation of a name began on an element.
         */
        fun of(
            root: KiteXmlNode.Element,
            host: ((KiteXmlNode.Element) -> String?)?,
            sheets: List<String>,
            inherited: SvgInherited? = null,
            inputsOf: (KiteXmlNode.Element) -> List<SmilInput> = SvgMotionState::inputsOf,
            startOf: (KiteXmlNode.Element, String) -> Double = { el, name -> SvgMotionState.startsOf(el)[name] ?: 0.0 },
        ): SvgTimeline? {
            val animations = ArrayList<KiteXmlNode.Element>()
            val texts = ArrayList(sheets)
            var turns = false
            val pending = arrayListOf(root)
            val all = ArrayList<KiteXmlNode.Element>()
            while (pending.isNotEmpty()) {
                val e = pending.removeAt(pending.lastIndex)
                all += e
                if (e.tag in SMIL_TAGS) animations += e
                if (e.tag == "style") {
                    val text = e.children.joinToString("") { (it as? KiteXmlNode.Text)?.text.orEmpty() }
                    if ("keyframes" in text || CssMotionSheet.mentions(text)) texts += text
                }
                if (ORIGIN in e.attrs || e.attrs["style"]?.contains(ORIGIN) == true) turns = true
                for (i in e.children.indices.reversed()) (e.children[i] as? KiteXmlNode.Element)?.let(pending::add)
            }
            val moving = texts.any { "keyframes" in it }
            if (animations.isEmpty() && !moving) return null
            return Builder(root, host, inherited, all, animations, if (moving || turns || texts.any { ORIGIN in it } || (host != null && sheets.isNotEmpty())) texts else null, inputsOf, startOf).build()
        }

        /** The box attributes that a gradient has when it does not say them. */
        private fun initialOf(el: KiteXmlNode.Element, name: String): String = when {
            el.tag == "lineargradient" && name == "x2" -> "100%"
            // The browser's own sheet clips what makes a viewport (SVG 2, 8.8 and 14.3.7).
            name == "overflow" && el.tag in VIEWPORTS -> "hidden"
            el.tag == "radialgradient" && (name == "cx" || name == "cy" || name == "r") -> "50%"
            else -> INITIAL[name] ?: if (AnimationValue.kindOf(name) == AnimationKind.TEXT) "" else "0"
        }
    }

    private class Builder(
        private val root: KiteXmlNode.Element,
        private val host: ((KiteXmlNode.Element) -> String?)?,
        inherited: SvgInherited?,
        private val all: List<KiteXmlNode.Element>,
        private val animations: List<KiteXmlNode.Element>,
        /** Null when no style says anything of motion. */
        sheets: List<String>?,
        private val inputsOf: (KiteXmlNode.Element) -> List<SmilInput>,
        private val startOf: (KiteXmlNode.Element, String) -> Double,
    ) {
        private val geometry = SvgGeometry(root, host).also { it.inherited = inherited }
        private val sheet = if (sheets == null) null else CssMotionSheet(sheets, geometry.width, geometry.height)
        private val ids: Map<String, KiteXmlNode.Element> by lazy(LazyThreadSafetyMode.NONE) {
            HashMap<String, KiteXmlNode.Element>().also { m -> for (e in all) e.attrs["id"]?.let { if (it !in m) m[it] = e } }
        }

        private val units = HashMap<KiteXmlNode.Element, AnimationUnits>()

        private fun unitsOf(el: KiteXmlNode.Element): AnimationUnits = units.getOrPut(el) {
            val u = geometry.unitsOf(el)
            val fractions = el.tag in FRACTIONS && listOf("gradientunits", "patternunits", "maskunits", "filterunits").none { el.attrs[it] == "userSpaceOnUse" }
            AnimationUnits(u[0], u[1], u[2], fractions, geometry.styleOf(el, "color")?.takeUnless { it.equals("currentcolor", ignoreCase = true) } ?: "black")
        }

        /** The value of [name] that [el] has without animation, as text. */
        private fun baseText(el: KiteXmlNode.Element, name: String): String =
            (if (name in SvgStyles.PROPERTIES && name !in SvgStyles.CSS_ONLY) geometry.styleOf(el, name) else el.attrs[name])?.trim()?.takeIf { it.isNotEmpty() } ?: initialOf(el, name)

        /** Reads what a declaration in a keyframe, or the style under it, says of [name]. */
        private fun read(el: KiteXmlNode.Element, name: String, raw: String): Any? {
            val u = unitsOf(el)
            return when (name) {
                "transform" -> CssTransform.parse(raw, u.fontSize)
                "translate", "rotate", "scale" -> CssTransform.property(name, raw, u.fontSize)
                ORIGIN -> CssTransform.origin(raw, u.fontSize)
                DISTANCE -> CssLength.parse(raw, u.fontSize)
                "transform-box", PATH, TURN -> null
                else -> if (name.startsWith("--")) null else when (raw.lowercase()) {
                    "inherit" -> el.parent?.let { baseText(it, name) }
                    "initial" -> initialOf(el, name)
                    "unset", "revert" -> null
                    else -> raw
                }?.let { text ->
                    AnimationValue.parse(name, AnimationValue.kindOf(name), text, u)
                }
            }
        }

        fun build(): SvgTimeline? {
            val timed = ArrayList<SmilTimed>()
            val inputs = ArrayList<SmilInput>()
            val effects = LinkedHashMap<KiteXmlNode.Element, MutableMap<String, MutableList<Use>>>()
            for (el in animations) {
                val target = (el.attrs["href"]?.trim()).let { if (it == null) el.parent else ids[it.removePrefix("#")] }?.takeUnless { it.tag.startsWith('#') } ?: continue
                val attribute = el.attrs["attributename"]?.trim()?.substringAfterLast(':')?.lowercase().orEmpty()
                val name = when {
                    el.tag == "animatemotion" -> MOTION
                    attribute.isEmpty() || attribute == "id" || attribute.startsWith("on") || attribute == "style" -> null
                    // A transform is a list, which only animateTransform moves (SVG Animations 2, 2.13).
                    (el.tag == "animatetransform") != (attribute in TRANSFORMS) -> null
                    else -> attribute
                }
                // An element without an effect still begins and ends, and others wait for it.
                val index = timed.size
                timed += SmilTimed.of(el, target, ids::get)
                inputs += inputsOf(el)
                if (name == null) continue
                val effect = when (name) {
                    MOTION -> SmilEffect.Motion.of(el) { href -> ids[href.trim().removePrefix("#")]?.let(geometry::outlineOf) }
                    in TRANSFORMS -> SmilEffect.Transform.of(el)
                    else -> SmilEffect.Attribute.of(el, name, unitsOf(target)) { target.parent?.let { baseText(it, name) } }
                } ?: continue
                effects.getOrPut(target) { LinkedHashMap() }.getOrPut(name) { ArrayList() } += Use(index, effect)
            }
            val styled = LinkedHashMap<KiteXmlNode.Element, List<CssAnimation>>()
            val motions = HashMap<KiteXmlNode.Element, Map<String, String>>()
            var values = 0
            if (sheet != null && sheet.keyframes.isNotEmpty()) for (el in all) {
                // An element past this stands still, so that a small file cannot ask for work without an end (#1412).
                if (values > MAX_KEYFRAME_VALUES) break
                val hosted = host?.invoke(el)
                if (!sheet.hasRules && hosted == null && el.attrs["style"]?.contains("animation") != true) continue
                val style = sheet.of(el, hosted)
                if ("animation-name" !in style) continue
                val list = CssAnimation.of(style, sheet, { startOf(el, it) }) { name, raw -> values++; read(el, name, raw) }
                if (list.isEmpty()) continue
                styled[el] = list
                motions[el] = style
            }
            if (effects.isEmpty() && styled.isEmpty()) return null
            for (el in effects.keys) if (sheet != null && el !in motions) motions[el] = sheet.of(el, host?.invoke(el))
            val targets = (effects.keys + styled.keys).map { el ->
                val style = motions[el].orEmpty()
                val known = HashMap<String, Any?>()
                SvgTimeline.Target(
                    el, effects[el] ?: LinkedHashMap(),
                    base = { name -> known.getOrPut(name) { base(el, name, style) } },
                    sheet = styled[el].orEmpty(),
                    isSeen = isSeen(el) { e -> effects[e]?.containsKey("display") == true || e in styled },
                )
            }
            return SvgTimeline(root, timed, inputs, targets, styled)
        }

        /** What the attributes and the sheets lead to with a `#`, or null when an escape in one keeps this from telling. */
        private val references: Set<String>? by lazy {
            val out = HashSet<String>()
            fun read(text: String): Boolean {
                var at = text.indexOf('#')
                while (at >= 0) {
                    var end = at + 1
                    while (end < text.length && !text[end].isWhitespace() && text[end] !in "\"');,") end++
                    if (text.indexOfAny(charArrayOf('%', '\\'), at + 1).let { it in 0 until end }) return false
                    out += text.substring(at + 1, end)
                    at = text.indexOf('#', end)
                }
                return true
            }
            val readable = all.all { e ->
                e.attrs.values.all(::read) && (e.tag != "style" || e.children.all { it !is KiteXmlNode.Text || read(it.text) })
            }
            out.takeIf { readable }
        }

        /** Whether [el] can show: not in what is drawn only where something refers to it, when nothing does, and in nothing with `display: none`, unless [mayShow] says that this can change. */
        private fun isSeen(el: KiteXmlNode.Element, mayShow: (KiteXmlNode.Element) -> Boolean): Boolean {
            var e = el
            while (true) {
                val defines = e.tag in SvgGeometry.NEVER_DRAWN
                // `display` says nothing about a definition, a stop of a gradient or a step of a filter (SVG 2, 5.8 and 14.2.4).
                if (!defines && e.tag != "stop" && !e.tag.startsWith("fe") && !mayShow(e) && geometry.styleOf(e, "display")?.trim() == "none") return false
                // Another SVG of the same book can refer to every id.
                val id = e.attrs["id"]
                if (id != null && (host != null || references?.contains(id) != false)) return true
                if (defines) return false
                if (e === root) return true
                e = e.parent ?: return true
            }
        }

        private fun base(el: KiteXmlNode.Element, name: String, style: Map<String, String>): Any? = when (name) {
            "transform" -> geometry.styleOf(el, SvgStyles.DECLARED_TRANSFORM)?.let { CssTransform.parse(it, unitsOf(el).fontSize) }
                ?: geometry.styleOf(el, name)?.let { CssTransform.parse(it, unitsOf(el).fontSize, lenient = true) }.orEmpty()
            "translate", "rotate", "scale" -> geometry.styleOf(el, name)?.let { read(el, name, it) } ?: emptyList<CssTransformItem>()
            ORIGIN -> geometry.styleOf(el, ORIGIN)?.let { CssTransform.origin(it, unitsOf(el).fontSize) }
                // The outermost svg is a box of CSS, whose origin is its middle (CSS Transforms 1, 6).
                ?: if (el === root) CssTransform.CENTRE else CssLength.ZERO to CssLength.ZERO
            DISTANCE -> CssLength.parse(style[DISTANCE] ?: "0", unitsOf(el).fontSize) ?: CssLength.ZERO
            TURN -> style[TURN]
            PATH -> style[PATH]?.trim()?.takeIf { it.startsWith("path(") }
                ?.let { PathLength(SvgImage.parsePathData(it.substring(5).removeSuffix(")").trim().trim('"', '\''))) }
            else -> read(el, name, baseText(el, name))
        }
    }
}
