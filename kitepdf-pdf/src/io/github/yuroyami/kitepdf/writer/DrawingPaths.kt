package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteRectangle

/** What a path is written for, which decides what may be left out of it. */
internal enum class PathUse { Fill, Stroke, DashedStroke }

/** Writes paths as path construction operators (ISO 32000-1, 8.5.2), every coordinate rounded to [digits] decimals. */
internal class DrawingPaths(private val out: ByteArrayBuilder, private val digits: Int) {

    /** One subpath: its points, two for a line and six for a curve, from its first point on. */
    private class Subpath(val x: Double, val y: Double) {
        val steps = ArrayList<DoubleArray>()
        var closed = false
    }

    /** Writes [path] under [m]. False when nothing is left of it to paint. */
    fun write(path: KitePath, m: KiteMatrix, use: PathUse): Boolean {
        var any = false
        for (sub in subpaths(path, m)) {
            // A single point fills nothing, and a stroke draws it only when it is closed (8.5.3.2).
            if (sub.steps.isEmpty() && (use == PathUse.Fill || !sub.closed)) continue
            any = true
            if (!rectangle(sub, use)) segments(sub, use)
        }
        return any
    }

    private fun subpaths(path: KitePath, m: KiteMatrix): List<Subpath> {
        val all = ArrayList<Subpath>()
        var open: Subpath? = null
        // The current point before the matrix, which a quadratic needs, and where the subpath began.
        var x = 0.0; var y = 0.0; var startX = 0.0; var startY = 0.0
        fun px(x: Double, y: Double) = limit(m.transformX(x, y)).rounded(digits)
        fun py(x: Double, y: Double) = limit(m.transformY(x, y)).rounded(digits)
        fun start(toX: Double, toY: Double): Subpath = Subpath(px(toX, toY), py(toX, toY)).also { all += it; open = it; startX = toX; startY = toY; x = toX; y = toY }
        fun curve(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double) {
            (open ?: start(x, y)).steps += doubleArrayOf(px(x1, y1), py(x1, y1), px(x2, y2), py(x2, y2), px(x3, y3), py(x3, y3))
            x = x3; y = y3
        }
        for (s in path.segments) when (s) {
            is KitePath.Segment.MoveTo -> start(s.x, s.y)
            is KitePath.Segment.LineTo -> {
                val sub = open ?: if (all.isEmpty()) { start(s.x, s.y); continue } else start(x, y)
                sub.steps += doubleArrayOf(px(s.x, s.y), py(s.x, s.y))
                x = s.x; y = s.y
            }
            is KitePath.Segment.QuadTo -> curve(
                x + (s.x1 - x) * 2 / 3, y + (s.y1 - y) * 2 / 3, s.x2 + (s.x1 - s.x2) * 2 / 3, s.y2 + (s.y1 - s.y2) * 2 / 3, s.x2, s.y2,
            )
            is KitePath.Segment.CurveTo -> curve(s.x1, s.y1, s.x2, s.y2, s.x3, s.y3)
            KitePath.Segment.Close -> { open?.closed = true; open = null; x = startX; y = startY }
        }
        return all
    }

    private fun rectangle(sub: Subpath, use: PathUse): Boolean {
        val r = corners(sub, use == PathUse.Fill) ?: return false
        // `re` runs along x first (8.5.2.1). A rectangle that runs along y first starts at its second
        // corner instead, which keeps its direction, and moves the start of the dashes.
        val alongX = r[1] == r[3]
        if (!alongX && use == PathUse.DashedStroke) return false
        val from = if (alongX) 0 else 2
        val w = r[(from + 2) % 8] - r[from]
        val h = r[(from + 5) % 8] - r[(from + 3) % 8]
        if (use != PathUse.Fill && (w == 0.0 || h == 0.0)) return false
        number(r[from]); number(r[from + 1]); number(w); number(h)
        operator("re")
        return true
    }

    private fun segments(sub: Subpath, use: PathUse) {
        number(sub.x); number(sub.y); operator("m")
        var x = sub.x
        var y = sub.y
        val last = sub.steps.lastIndex
        for ((i, s) in sub.steps.withIndex()) {
            if (s.size == 2) {
                // The fill and `h` draw the line back to the start themselves.
                val toStart = i == last && s[0] == sub.x && s[1] == sub.y && last > 0
                if (use == PathUse.Fill && (toStart || (s[0] == x && s[1] == y))) continue
                number(s[0]); number(s[1]); operator("l")
            } else {
                val first = s[0] == x && s[1] == y
                val second = s[2] == s[4] && s[3] == s[5]
                if (!first) { number(s[0]); number(s[1]) }
                if (first || !second) { number(s[2]); number(s[3]) }
                number(s[4]); number(s[5])
                operator(if (first) "v" else if (second) "y" else "c")
            }
            x = s[s.size - 2]; y = s[s.size - 1]
        }
        if (sub.closed && use != PathUse.Fill) operator("h")
    }

    private fun number(v: Double) { out.appendAscii(v.short(digits)); out.appendAscii(" ") }
    private fun operator(o: String) { out.appendAscii(o); out.appendAscii("\n") }

    companion object {
        /** Beyond this a reader may run out of its own numbers, and no page is as large (Annex C). */
        private fun limit(v: Double): Double = v.coerceIn(-1e7, 1e7)

        /** The four corners of a subpath that is a rectangle along the axes, or null. */
        private fun corners(sub: Subpath, fill: Boolean): DoubleArray? {
            val back = sub.steps.size == 4 && sub.steps[3].size == 2 && sub.steps[3][0] == sub.x && sub.steps[3][1] == sub.y
            if (!(sub.steps.size == 3 || back) || !(sub.closed || fill)) return null
            val p = DoubleArray(8)
            p[0] = sub.x; p[1] = sub.y
            for (i in 0 until 3) {
                val s = sub.steps[i]
                if (s.size != 2) return null
                p[2 + i * 2] = s[0]; p[3 + i * 2] = s[1]
            }
            val alongX = p[1] == p[3] && p[2] == p[4] && p[5] == p[7] && p[6] == p[0]
            val alongY = p[0] == p[2] && p[3] == p[5] && p[4] == p[6] && p[7] == p[1]
            return if (alongX || alongY) p else null
        }
    }

    /** Whether the clip to [path] under [m] leaves all of [box], so that nobody would miss it. */
    fun covers(path: KitePath, m: KiteMatrix, box: KiteRectangle): Boolean {
        val sub = subpaths(path, m).singleOrNull() ?: return false
        val r = corners(sub, fill = true) ?: return false
        var unit = 1.0
        repeat(digits) { unit /= 10 }
        return minOf(r[0], r[4]) <= box.left + unit && maxOf(r[0], r[4]) >= box.right - unit &&
            minOf(r[1], r[5]) <= box.bottom + unit && maxOf(r[1], r[5]) >= box.top - unit
    }
}
