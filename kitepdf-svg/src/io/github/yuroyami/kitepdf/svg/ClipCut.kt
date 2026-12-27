package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.kiteWarn
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * What the clips of one render may still cost, and the clip paths it has worked out. A file can name one clip path from
 * each of its elements, and each of the children of that can have a clip of its own (#1420).
 */
internal class ClipWork(private val stop: KiteCancellation? = null) {
    private var steps = MAX_STEPS
    private var untilPoll = 0
    private var stopped = false
    private var warned = false

    /** The clip paths of this render by all that decides their outline. */
    private val known = HashMap<List<Any?>, List<SvgImage.ClipRegion>>()

    private var shapeText: String? = null
    private var shape: SvgClipShape? = null

    /** The shape of the value [raw]. One rule can give a long one to each element, which is read once. */
    fun shapeOf(raw: String?): SvgClipShape? {
        if (raw != shapeText) { shape = SvgClipShape.of(raw); shapeText = raw }
        return shape
    }

    /** Takes [n] steps. False when none are left, or when the render was stopped. */
    fun take(n: Int): Boolean {
        // It stays at the first number below zero, since to go on down would come round to a positive one.
        if (steps >= 0) steps -= n
        untilPoll -= n
        if (untilPoll <= 0) {
            untilPoll = POLL_EVERY
            stopped = stopped || stop?.isCancelled() == true
        }
        if (stopped) return false
        if (steps < 0 && !warned) {
            warned = true
            kiteWarn { "svg: the clip paths of one render take more than $MAX_STEPS steps; the rest of the clips on their children are left out" }
        }
        return steps >= 0
    }

    fun known(key: List<Any?>): List<SvgImage.ClipRegion>? = known[key]

    fun keep(key: List<Any?>, regions: List<SvgImage.ClipRegion>) {
        // Each element with a transform of its own has another outline of the clip, so only a few stay.
        if (known.size >= MAX_KNOWN) known.clear()
        known[key] = regions
    }

    private companion object {
        const val MAX_STEPS = 20_000_000
        const val POLL_EVERY = 10_000
        const val MAX_KNOWN = 32
    }
}

/**
 * The union of areas that each are cut by clips of their own, as one path under the nonzero rule
 * (CSS Masking 1, 6.1; #1420). A canvas clip only intersects, so an area with a clip beside one
 * without it has to be worked out here.
 *
 * Each area is worked out alone, so many small ones stay cheap. Its outlines become lines. Every line end and every
 * crossing starts a new horizontal band, and inside a band no two lines cross, so walking it from left to right tells
 * which stretches the area holds. The stretches that go on from band to band make one outline. All of these run the
 * same way round, so the nonzero rule joins them.
 */
internal object ClipCut {

    /** One line from its upper to its lower end. [turn] is 1 where the outline runs down it and -1 where it runs up. */
    private class Edge(val region: Int, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val turn: Int) {
        /** Where the line is in the middle of the band. */
        var x = 0.0

        fun at(y: Double): Double = when (y) {
            y0 -> x0
            y1 -> x1
            else -> x0 + (x1 - x0) * (y - y0) / (y1 - y0)
        }
    }

    /** A stretch of the area that grows downwards between two lines. */
    private class Strip(var leftEdge: Edge, var rightEdge: Edge) {
        val left = ArrayList<Double>()
        val right = ArrayList<Double>()
        val ys = ArrayList<Double>()

        fun add(l: Double, r: Double, y: Double) {
            left += l
            right += r
            ys += y
        }

        fun dropLast() {
            left.removeAt(left.lastIndex)
            right.removeAt(right.lastIndex)
            ys.removeAt(ys.lastIndex)
        }
    }

    /**
     * The points that are in every region of one of [areas] at least. An area that takes more than [work] has left
     * loses the clips on it and keeps its shape.
     */
    fun of(areas: List<List<SvgImage.ClipRegion>>, work: ClipWork): KitePath {
        val out = KitePath.Builder()
        for (area in areas) {
            val strips = cut(area.distinct(), work)
            if (strips != null) for (s in strips) emit(out, s) else out.append(ClipUnion.of(listOf(area[0].path to area[0].evenOdd)))
        }
        return out.build()
    }

    /** The points that are in each of [regions], or null when that takes more than [work] has left. */
    private fun cut(regions: List<SvgImage.ClipRegion>, work: ClipWork): List<Strip>? {
        val all = ArrayList<Edge>()
        // The box that every region reaches into. Nothing of the area is outside it.
        var minX = Double.NEGATIVE_INFINITY
        var minY = Double.NEGATIVE_INFINITY
        var maxX = Double.POSITIVE_INFINITY
        var maxY = Double.POSITIVE_INFINITY
        for ((i, r) in regions.withIndex()) {
            val from = all.size
            if (!edgesOf(r.path, i, all) || !work.take(all.size - from + 1)) return null
            val own = all.subList(from, all.size)
            if (own.isEmpty()) return emptyList()
            minX = maxOf(minX, own.minOf { minOf(it.x0, it.x1) })
            maxX = minOf(maxX, own.maxOf { maxOf(it.x0, it.x1) })
            minY = maxOf(minY, own.minOf { it.y0 })
            maxY = minOf(maxY, own.maxOf { it.y1 })
        }
        if (minX >= maxX || minY >= maxY) return emptyList()
        // A line on the left of the box still tells what is inside, and one on its right does not.
        val edges = all.filter { it.y1 > minY && it.y0 < maxY && minOf(it.x0, it.x1) <= maxX }.sortedBy { it.y0 }

        val cuts = ArrayList<Double>()
        fun cutAt(y: Double) { cuts += y.coerceIn(minY, maxY) }
        for (e in edges) {
            cutAt(e.y0)
            cutAt(e.y1)
        }
        for (i in edges.indices) {
            val a = edges[i]
            for (j in i + 1 until edges.size) {
                val b = edges[j]
                if (b.y0 >= a.y1) break
                if (!work.take(1)) return null
                crossing(a, b)?.let(::cutAt)
            }
            if (cuts.size > MAX_CUTS) return null
        }
        cuts.sort()

        val done = ArrayList<Strip>()
        var strips = ArrayList<Strip>()
        val active = ArrayList<Edge>()
        var next = 0
        var top = cuts.firstOrNull() ?: return done
        val windings = IntArray(regions.size)
        for (bottom in cuts) {
            // Crossings that lie this close are one, up to the rounding of the numbers.
            if (bottom - top <= EPSILON * maxOf(1.0, abs(top))) continue
            val middle = (top + bottom) / 2
            while (next < edges.size && edges[next].y0 < middle) active += edges[next++]
            active.removeAll { it.y1 <= middle }
            for (e in active) e.x = e.at(middle)
            if (!work.take(active.size + 1) || !sort(active, work)) return null
            windings.fill(0)
            // How many of the regions hold the point right of the line.
            var held = 0
            val going = ArrayList<Strip>()
            var open: Edge? = null
            var at = 0
            for (e in active) {
                val evenOdd = regions[e.region].evenOdd
                if (holds(windings[e.region], evenOdd)) held--
                windings[e.region] += e.turn
                if (holds(windings[e.region], evenOdd)) held++
                val inside = held == regions.size
                val from = open
                if (inside && from == null) {
                    open = e
                } else if (!inside && from != null) {
                    open = null
                    if (e.x > from.x) {
                        // Both lists run from left to right, so the search goes on where the last one ended.
                        val l = from.at(top)
                        val r = e.at(top)
                        val near = EPSILON * 100 * maxOf(1.0, abs(l), abs(r))
                        while (at < strips.size && strips[at].left.last() < l - near) at++
                        var k = at
                        while (k < strips.size && strips[k].left.last() <= l + near && abs(strips[k].right.last() - r) > near) k++
                        val old = strips.getOrNull(k)?.takeIf { it.left.last() <= l + near }
                        if (old != null) at = k + 1
                        going += grow(old ?: Strip(from, e).also { it.add(l, r, top) }, from, e, bottom)
                    }
                }
            }
            for (s in strips) if (s.ys.last() != bottom) done += s
            strips = going
            top = bottom
        }
        done += strips
        return done
    }

    private fun holds(winding: Int, evenOdd: Boolean): Boolean = if (evenOdd) winding and 1 != 0 else winding != 0

    /** Puts [active] in order from left to right. It is nearly so from the band before, and each step here is a crossing or a new line. */
    private fun sort(active: ArrayList<Edge>, work: ClipWork): Boolean {
        for (i in 1 until active.size) {
            val e = active[i]
            var k = i
            while (k > 0 && active[k - 1].x > e.x) {
                active[k] = active[k - 1]
                k--
            }
            active[k] = e
            if (k < i && !work.take(i - k)) return false
        }
        return true
    }

    /** Lets [s] go on between [left] and [right] down to [bottom]. */
    private fun grow(s: Strip, left: Edge, right: Edge, bottom: Double): Strip {
        // The same two lines go on, so the point between the bands is none of the outline.
        if (s.leftEdge === left && s.rightEdge === right && s.ys.size > 1) s.dropLast()
        s.leftEdge = left
        s.rightEdge = right
        s.add(left.at(bottom), right.at(bottom), bottom)
        return s
    }

    private fun emit(out: KitePath.Builder, s: Strip) {
        out.moveTo(s.left[0], s.ys[0])
        for (i in s.ys.indices) out.lineTo(s.right[i], s.ys[i])
        for (i in s.ys.indices.reversed()) out.lineTo(s.left[i], s.ys[i])
        out.close()
    }

    private fun KitePath.Builder.append(path: KitePath) {
        for (s in path.segments) when (s) {
            is KitePath.Segment.MoveTo -> moveTo(s.x, s.y)
            is KitePath.Segment.LineTo -> lineTo(s.x, s.y)
            is KitePath.Segment.CurveTo -> curveTo(s.x1, s.y1, s.x2, s.y2, s.x3, s.y3)
            is KitePath.Segment.QuadTo -> quadTo(s.x1, s.y1, s.x2, s.y2)
            KitePath.Segment.Close -> close()
        }
    }

    /** Where [a] and [b] cross strictly inside both, as a y, or null. */
    private fun crossing(a: Edge, b: Edge): Double? {
        val top = maxOf(a.y0, b.y0)
        val bottom = minOf(a.y1, b.y1)
        val before = a.at(top) - b.at(top)
        val after = a.at(bottom) - b.at(bottom)
        if (before == 0.0 || after == 0.0 || (before < 0) == (after < 0)) return null
        return top + (bottom - top) * (before / (before - after))
    }

    /** Adds the lines of [path], a figure without a `z` closed as a fill closes it. False when there are too many. */
    private fun edgesOf(path: KitePath, region: Int, out: MutableList<Edge>): Boolean {
        val from = out.size
        var sx = 0.0
        var sy = 0.0
        var cx = 0.0
        var cy = 0.0
        fun line(x: Double, y: Double) {
            if (y > cy) out += Edge(region, cx, cy, x, y, 1) else if (y < cy) out += Edge(region, x, y, cx, cy, -1)
            cx = x
            cy = y
        }
        for (s in path.segments) {
            when (s) {
                is KitePath.Segment.MoveTo -> { line(sx, sy); cx = s.x; cy = s.y; sx = cx; sy = cy }
                is KitePath.Segment.LineTo -> line(s.x, s.y)
                is KitePath.Segment.CurveTo -> {
                    val x0 = cx
                    val y0 = cy
                    val n = stepsOf(maxOf(hypot(x0 - 2 * s.x1 + s.x2, y0 - 2 * s.y1 + s.y2), hypot(s.x1 - 2 * s.x2 + s.x3, s.y1 - 2 * s.y2 + s.y3)) * 6)
                    for (k in 1..n) {
                        val t = k.toDouble() / n
                        val u = 1 - t
                        if (k == n) line(s.x3, s.y3) else line(
                            u * u * u * x0 + 3 * u * u * t * s.x1 + 3 * u * t * t * s.x2 + t * t * t * s.x3,
                            u * u * u * y0 + 3 * u * u * t * s.y1 + 3 * u * t * t * s.y2 + t * t * t * s.y3,
                        )
                    }
                }
                is KitePath.Segment.QuadTo -> {
                    val x0 = cx
                    val y0 = cy
                    val n = stepsOf(hypot(x0 - 2 * s.x1 + s.x2, y0 - 2 * s.y1 + s.y2) * 2)
                    for (k in 1..n) {
                        val t = k.toDouble() / n
                        val u = 1 - t
                        if (k == n) line(s.x2, s.y2) else line(
                            u * u * x0 + 2 * u * t * s.x1 + t * t * s.x2, u * u * y0 + 2 * u * t * s.y1 + t * t * s.y2,
                        )
                    }
                }
                KitePath.Segment.Close -> line(sx, sy)
            }
            if (out.size - from > MAX_EDGES) return false
        }
        line(sx, sy)
        return (from until out.size).all { k -> out[k].let { it.x0.isFinite() && it.x1.isFinite() && it.y0.isFinite() && it.y1.isFinite() } }
    }

    /** How many lines keep a curve, whose second derivative is [bend] at most, within [TOLERANCE]. */
    private fun stepsOf(bend: Double): Int = if (bend.isFinite()) ceil(sqrt(bend / (8 * TOLERANCE))).toInt().coerceIn(1, 128) else 1

    /** The farthest a line may stay from its curve, in device units: small enough for a file that a reader enlarges. */
    private const val TOLERANCE = 0.01
    private const val EPSILON = 1e-10
    private const val MAX_EDGES = 50_000
    private const val MAX_CUTS = 1_000_000
}
