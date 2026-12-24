package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * How one [SvgImage] moves: its SMIL animations and its CSS animations on one clock, whose zero is
 * the start of the document (#1378). [KitePage.motion][io.github.yuroyami.kitepdf.core.KitePage.motion]
 * is the way to it for an app.
 *
 * It never changes, so many threads may draw many times at once. A tap makes a new one, with
 * [tapped].
 */
@KiteRawApi
public class SvgMotion private constructor(
    private val image: SvgImage,
    private val timeline: SvgTimeline,
    private val stages: Stages,
    private val clock: SvgMotionState.Clock,
    /** The elements under the pointer since the last tap, the innermost first. */
    private val hovered: List<KiteXmlNode.Element>,
) {
    /** When the last change is, or null when the picture moves for ever or its clock stands. */
    public val durationMillis: Long? by lazy {
        if (clock.paused != null) 0L else timeline.duration?.let { maxOf(0L, (it + 999) / 1000 - clock.offset) }
    }

    /** When the picture looks different next after [millis], the next millisecond while it moves smoothly, or null when it never does again by itself. */
    public fun nextChange(millis: Long): Long? {
        if (clock.paused != null) return null
        val change = timeline.nextChange(timeOf(millis)) ?: return null
        return maxOf(millis + 1, (change + 999) / 1000 - clock.offset)
    }

    private fun timeOf(millis: Long): Long = (clock.paused ?: (millis + clock.offset)).coerceIn(0L, MAX_MILLIS) * 1000

    /** [SvgImage.render] of the picture as it looks at [millis]. */
    public fun render(
        canvas: KiteCanvas, ctm: KiteMatrix, millis: Long, loadResource: ((String) -> ByteArray?)? = null, stop: KiteCancellation? = null,
    ): Unit = at(millis) { it.image.render(canvas, ctm, loadResource, stop) }

    /** Runs [block] on the picture of [millis], which is [block]'s alone while it runs. */
    internal fun <T> at(millis: Long, block: (Stage) -> T): T {
        val time = timeOf(millis)
        val stage = stages.take(time)
        try {
            stage.show(timeline, time)
            return block(stage)
        } catch (failure: Throwable) {
            stage.broken = true
            throw failure
        } finally {
            stages.give(stage)
        }
    }

    /**
     * The motion after a tap at ([x], [y]), in the space of the image, at [millis]: the animations
     * that wait for a click or a pointer over an element begin or end, and so does one that a link
     * around the point names (SVG Animations 2, 2.5). Null when the tap changes nothing.
     */
    public fun tapped(x: Double, y: Double, millis: Long): SvgMotion? {
        val chain = at(millis) { stage ->
            var el = stage.geometry.elementAt(x, y)
            val out = ArrayList<KiteXmlNode.Element>()
            while (el != null) { stage.originalOf(el)?.let { out += it }; el = el.parent }
            out
        }
        val time = timeOf(millis)
        val calls = ArrayList<SmilInput>()
        val left = hovered.filter { h -> chain.none { it === h } }
        if (left.isNotEmpty()) calls += timeline.callsOf(LEAVING, left, time)
        val entered = chain.filter { c -> hovered.none { it === c } }
        if (entered.isNotEmpty()) calls += timeline.callsOf(ENTERING, entered, time)
        calls += timeline.callsOf(TAPPING, chain, time)
        chain.firstOrNull { it.tag == "a" }?.attrs?.get("href")?.trim()?.takeIf { it.startsWith("#") }
            ?.let { image.byId(it.substring(1)) }?.takeIf(timeline::isAnimation)
            ?.let { calls += SmilInput(time, emptySet(), listOf(it)) }
        if (calls.isEmpty()) return null
        return SvgMotion(image, timeline.with(calls), stages, clock, chain)
    }

    /** The elements of the SVG at ([x], [y]), in the space of the image, as it looks at [millis], the topmost first. */
    public fun elementsAt(x: Double, y: Double, millis: Long): List<KiteXmlNode.Element> =
        at(millis) { stage -> stage.geometry.elementsAt(x, y).mapNotNull(stage::originalOf) }

    internal companion object {
        /** A thousand years. */
        private const val MAX_MILLIS = 32_000_000_000_000L

        val ENTERING = setOf("mouseover", "mouseenter", "pointerover", "pointerenter")
        val LEAVING = setOf("mouseout", "mouseleave", "pointerout", "pointerleave")
        val TAPPING = setOf(
            "mousemove", "pointermove", "mousedown", "pointerdown", "touchstart", "mouseup", "pointerup", "touchend", "click", "activate", "domactivate", "focusin", "focus",
        )

        fun of(image: SvgImage): SvgMotion? {
            val host: ((KiteXmlNode.Element) -> String?)? = if (image.isHosted) image::hosted else null
            val timeline = SvgTimeline.of(image.root, host, image.keyframes) ?: return null
            return SvgMotion(image, timeline, Stages(image), SvgMotionState.clockOf(image.root), emptyList())
        }
    }

    /** The copies of the tree that frames are made in. As many threads draw at once as ask, and two copies wait for the next. */
    internal class Stages(private val image: SvgImage) {
        private val lock = KiteLock()
        private val idle = ArrayList<Stage>()

        /** A copy for the caller alone, the one that shows [time] when there is one. */
        fun take(time: Long): Stage = lock.withLock {
            val i = idle.indexOfFirst { it.time == time }.let { if (it >= 0) it else idle.lastIndex }
            if (i < 0) null else idle.removeAt(i)
        } ?: Stage(image)

        fun give(stage: Stage) {
            if (!stage.broken) lock.withLock { if (idle.size < KEPT) idle += stage }
        }

        private companion object {
            const val KEPT = 2
        }
    }

    /**
     * A copy of the tree with the values of one time in its attributes. From one time to the next
     * only the elements that move change, so a frame of a map with one blinking dot costs the dot.
     * One thread has it at a time, so no other sees it half changed.
     */
    internal class Stage(private val original: SvgImage) {
        private val originals = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()
        private val copies = HashMap<KiteXmlNode.Element, KiteXmlNode.Element>()
        private val root = copy(original.root)
        private val host: ((KiteXmlNode.Element) -> String?)? =
            if (original.isHosted) { el -> originals[el]?.let(original::hosted) } else null

        var image: SvgImage = original.over(root, host)
            private set

        private var measured: SvgGeometry? = null

        /** Where the elements are at this time. */
        val geometry: SvgGeometry get() = measured ?: SvgGeometry(root, host).also { it.siblings = original.siblings; measured = it }

        /** The time that the copy shows, or -1. */
        var time: Long = -1L
            private set
        private var shown: SvgTimeline? = null
        private var frames: List<SvgTimeline.Frame?> = emptyList()

        /** Set when a render ended in the middle, so nothing is known of the copy. */
        var broken: Boolean = false

        fun originalOf(el: KiteXmlNode.Element): KiteXmlNode.Element? = originals[el]

        /** Copies the elements and shares everything in them that no frame changes. A stack of its own, for a tree of any depth. */
        private fun copy(root: KiteXmlNode.Element): KiteXmlNode.Element {
            fun one(el: KiteXmlNode.Element) = KiteXmlNode.Element(el.tag, el.attrs, ArrayList(el.children.size)).also { originals[it] = el; copies[el] = it }
            val top = one(root)
            // Above the picture there is nothing of it, but a style may inherit from there.
            top.parent = root.parent
            val pending = arrayListOf(root to top)
            while (pending.isNotEmpty()) {
                val (from, to) = pending.removeAt(pending.lastIndex)
                for (child in from.children) {
                    if (child !is KiteXmlNode.Element) { to.children += child; continue }
                    val c = one(child)
                    c.parent = to
                    to.children += c
                    if (child.children.isNotEmpty()) pending += child to c
                }
            }
            return top
        }

        /** Makes the copy look as [timeline] says for [time]. */
        fun show(timeline: SvgTimeline, time: Long) {
            if (shown === timeline && this.time == time) return
            val next = timeline.frames(time)
            // First what gives the elements their boxes, then the transforms, which may turn around those.
            for ((i, target) in timeline.targets.withIndex()) {
                val before = frames.getOrNull(i)
                val frame = next[i]
                if (before == null && frame == null) continue
                set(target.element, attributesOf(target.element, frame))
            }
            for ((i, target) in timeline.targets.withIndex()) {
                val transform = next[i]?.transform ?: continue
                val text = transformOf(target, transform) ?: continue
                val copy = copies.getValue(target.element)
                set(target.element, copy.attrs + ("style" to declared(copy.attrs["style"], text)))
            }
            frames = next
            shown = timeline
            this.time = time
        }

        private fun attributesOf(el: KiteXmlNode.Element, frame: SvgTimeline.Frame?): Map<String, String> {
            if (frame == null || (frame.attributes.isEmpty() && frame.properties.isEmpty())) return el.attrs
            val out = el.attrs + frame.attributes
            if (frame.properties.isEmpty()) return out
            // At the end of the own style a declaration wins over every one that is not important, as an animation does (CSS Cascade 4, 6.1).
            return out + ("style" to declared(el.attrs["style"], frame.properties.entries.joinToString(";") { "${it.key}:${it.value}" }))
        }

        private fun declared(style: String?, more: String): String = if (style.isNullOrBlank()) more else "$style;$more"

        private fun set(el: KiteXmlNode.Element, attrs: Map<String, String>) {
            val copy = copies.getValue(el)
            val before = copy.attrs
            if (before == attrs) return
            copy.attrs = attrs
            if (before["class"] != attrs["class"] && image.styles.looksAround("class")) image.styles.forgetAll() else image.styles.forget(copy)
            if (before["id"] != attrs["id"]) image.forgetIds()
            measured?.attributeChanged(copy, if (before["id"] != attrs["id"]) "id" else if (before["class"] != attrs["class"]) "class" else "style")
            if (copy === root && (before["viewbox"] != attrs["viewbox"])) { image = original.over(root, host); measured = null }
        }

        /** The declaration that gives [target] its transform, or null when it keeps its own. */
        private fun transformOf(target: SvgTimeline.Target, transform: SvgTimeline.Transform): String? {
            val copy = copies.getValue(target.element)
            if (!transform.replaces) {
                val motion = transform.motion ?: return null
                return "transform:${text(motion)} ${geometry.styleOf(copy, "transform").orEmpty()}"
            }
            var m: KiteMatrix
            if (copy === root) {
                // The outermost svg turns as a box of the page, outside of its viewBox.
                m = transform.css(SvgBox(0.0, 0.0, image.width, image.height))
                val fit = image.viewBox?.takeIf { it[2] > 0 && it[3] > 0 }?.let {
                    image.viewBoxFit(it, image.width, image.height, root.attrs["preserveAspectRatio"] ?: root.attrs["preserveaspectratio"]).matrix
                }
                if (fit != null) m = (SvgGeometry.inverse(fit) ?: KiteMatrix.IDENTITY).concat(m).concat(fit)
            } else {
                val own = if (target.ownBox) geometry.boundingBox(copy)?.let { SvgBox(it.left, it.bottom, it.right - it.left, it.top - it.bottom) } ?: SvgBox(0.0, 0.0, 0.0, 0.0) else null
                m = transform.css(own ?: geometry.unitsOf(copy).let { SvgBox(0.0, 0.0, it[1], it[2]) })
            }
            transform.motion?.let { m = it.concat(m) }
            // The origin is in the matrix, so nothing may turn around one again.
            return "transform:${text(m)};transform-origin:0 0;transform-box:view-box;translate:none;rotate:none;scale:none;offset-path:none"
        }

        private fun text(m: KiteMatrix): String =
            "matrix(" + doubleArrayOf(m.a, m.b, m.c, m.d, m.e, m.f).joinToString(" ") { it.toPlainDecimal(9) } + ")"
    }
}

/**
 * What a script layer writes into the tree that it hands to the renderer, so that a new reading of
 * the tree goes on where the last one was (#1378): the clock, on the `svg`, the begins and ends that
 * came from outside, on each animation, and when its CSS animations began, on each element.
 */
internal object SvgMotionState {
    const val CLOCK = "kite-clock"
    const val INPUTS = "kite-inputs"
    const val STARTS = "kite-starts"

    /** The document is [offset] milliseconds ahead of the clock that the caller has, or stands at [paused]. */
    class Clock(val offset: Long, val paused: Long?)

    fun clockOf(root: KiteXmlNode.Element): Clock {
        val s = root.attrs[CLOCK] ?: return Clock(0, null)
        return if (s.startsWith("=")) Clock(0, s.substring(1).toLongOrNull() ?: 0) else Clock(s.toLongOrNull() ?: 0, null)
    }

    fun textOf(clock: Clock): String = if (clock.paused != null) "=${clock.paused}" else clock.offset.toString()

    fun inputsOf(el: KiteXmlNode.Element): List<SmilInput> = el.attrs[INPUTS]?.split(' ')?.mapNotNull { entry ->
        val (time, offset) = entry.drop(1).split('/').map { it.toLongOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
        SmilInput(time ?: return@mapNotNull null, emptySet(), listOf(el), end = entry[0] == 'e', offset = offset ?: 0)
    }.orEmpty()

    fun textOf(calls: List<SmilInput>): String = calls.joinToString(" ") { (if (it.end) "e" else "b") + it.time + "/" + it.offset }

    /** Names come from CSS and have no slash or space of their own, or they are not kept. */
    fun textOf(starts: Map<String, Double>): String =
        starts.filter { (name, at) -> at != 0.0 && '/' !in name && ' ' !in name }.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}/${it.value.toPlainDecimal()}" }

    fun startsOf(el: KiteXmlNode.Element): Map<String, Double> = el.attrs[STARTS]?.split(' ')?.mapNotNull { entry ->
        val at = entry.lastIndexOf('/')
        if (at <= 0) null else entry.substring(at + 1).toDoubleOrNull()?.let { entry.substring(0, at) to it }
    }?.toMap().orEmpty()
}
