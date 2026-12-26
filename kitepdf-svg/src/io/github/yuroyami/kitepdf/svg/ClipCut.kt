package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The union of areas that each are cut by clips of their own, as one path under the nonzero rule
 * (CSS Masking 1, 6.1; #1420). A canvas clip only intersects, so an area with a clip beside one
 * without it has to be worked out here.
 *
 * The outlines become lines. Every line end and every crossing starts a new horizontal band, and inside a
 * band no two lines cross, so walking it from left to right tells which stretches the union holds. The
 * stretches that go on from band to band make one outline.
 */
internal object ClipCut {

    /** One line from its upper to its lower end. [turn] is 1 where the outline runs down it and -1 where it runs up. */
    private class Edge(val region: Int, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val turn: Int) {
        fun at(y: Double): Double = when (y) {
            y0 -> x0
            y1 -> x1
            else -> x0 + (x1 - x0) * (y - y0) / (y1 - y0)
        }
    }

    /** A stretch of the union that grows downwards between two lines. */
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
     * The points that are in every region of one of [areas] at least. Null when that takes more than
     * [MAX_STEPS], which no drawing needs.
     */
    fun of(areas: List<List<SvgImage.ClipRegion>>): KitePath? {
        val regions = areas.flatten().distinct()
        val index = regions.withIndex().associate { (i, r) -> r to i }
        val needs = areas.map { area -> IntArray(area.size) { index.getValue(area[it]) } }
        val edges = ArrayList<Edge>()
        for ((i, r) in regions.withIndex()) if (!edgesOf(r.path, i, edges)) return null
        edges.sortBy { it.y0 }

        var steps = 0
        val cuts = ArrayList<Double>()
        for (e in edges) {
            cuts += e.y0
            cuts += e.y1
        }
        for (i in edges.indices) {
            val a = edges[i]
            for (j in i + 1 until edges.size) {
                val b = edges[j]
                if (b.y0 >= a.y1) break
                if (++steps > MAX_STEPS) return null
                crossing(a, b)?.let(cuts::add)
            }
        }
        cuts.sort()

        val out = KitePath.Builder()
        var strips = ArrayList<Strip>()
        val active = ArrayList<Edge>()
        var next = 0
        var top = cuts.firstOrNull() ?: return KitePath(emptyList())
        val windings = IntArray(regions.size)
        for (bottom in cuts) {
            // Crossings that lie this close are one, up to the rounding of the numbers.
            if (bottom - top <= EPSILON * maxOf(1.0, abs(top))) continue
            val middle = (top + bottom) / 2
            while (next < edges.size && edges[next].y0 < middle) active += edges[next++]
            active.removeAll { it.y1 <= middle }
            steps += active.size + 1
            if (steps > MAX_STEPS) return null
            active.sortBy { it.at(middle) }
            windings.fill(0)
            val going = ArrayList<Strip>()
            var open: Edge? = null
            for (e in active) {
                windings[e.region] += e.turn
                val inside = needs.any { need ->
                    need.all { k -> if (regions[k].evenOdd) windings[k] and 1 != 0 else windings[k] != 0 }
                }
                val from = open
                if (inside && from == null) {
                    open = e
                } else if (!inside && from != null) {
                    open = null
                    if (e.at(middle) > from.at(middle)) going += grow(strips, from, e, top, bottom)
                }
            }
            for (s in strips) if (s !in going) emit(out, s)
            strips = going
            top = bottom
        }
        for (s in strips) emit(out, s)
        return out.build()
    }

    /** The strip of [strips] that goes on between [left] and [right] from [top] to [bottom], or a new one. */
    private fun grow(strips: List<Strip>, left: Edge, right: Edge, top: Double, bottom: Double): Strip {
        val l = left.at(top)
        val r = right.at(top)
        val near = EPSILON * 100 * maxOf(1.0, abs(l), abs(r))
        val old = strips.firstOrNull { it.ys.last() == top && abs(it.left.last() - l) <= near && abs(it.right.last() - r) <= near }
        val s = old ?: Strip(left, right).also { it.add(l, r, top) }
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
            if (out.size > MAX_EDGES) return false
        }
        line(sx, sy)
        return out.all { it.x0.isFinite() && it.x1.isFinite() && it.y0.isFinite() && it.y1.isFinite() }
    }

    /** How many lines keep a curve, whose second derivative is [bend] at most, within [TOLERANCE]. */
    private fun stepsOf(bend: Double): Int = if (bend.isFinite()) ceil(sqrt(bend / (8 * TOLERANCE))).toInt().coerceIn(1, 128) else 1

    /** The farthest a line may stay from its curve, in device units: small enough for a file that a reader enlarges. */
    private const val TOLERANCE = 0.01
    private const val EPSILON = 1e-10
    private const val MAX_EDGES = 50_000
    private const val MAX_STEPS = 20_000_000
}
