package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.hypot

/**
 * Bold and oblique letters made from a face that has neither (CSS Fonts 4, 2.8, `font-synthesis`;
 * #1185). Advances stay those of the face, as in browsers.
 */
internal object SyntheticOutline {
    /** How far a point moves to the right for each unit above the baseline: the slant of Skia's fake italic. */
    const val SLANT = 0.25

    /** How much a stem gains in ems, half of it on each side, as Skia has it. */
    private const val WEIGHT_EM = 1.0 / 24

    fun of(outline: KitePath, unitsPerEm: Int, bold: Boolean, oblique: Boolean): KitePath {
        val thick = if (bold) embolden(outline, unitsPerEm * WEIGHT_EM / 2) else outline
        return if (oblique) map(thick) { _, x, y -> x + SLANT * y to y } else thick
    }

    /** [path] with each of its points, counted from 0 over the segments, moved by [move]. */
    private inline fun map(path: KitePath, move: (Int, Double, Double) -> Pair<Double, Double>): KitePath {
        val out = KitePath.Builder()
        var n = 0
        for (s in path.segments) when (s) {
            is KitePath.Segment.MoveTo -> move(n++, s.x, s.y).let { (x, y) -> out.moveTo(x, y) }
            is KitePath.Segment.LineTo -> move(n++, s.x, s.y).let { (x, y) -> out.lineTo(x, y) }
            is KitePath.Segment.QuadTo -> {
                val (x1, y1) = move(n++, s.x1, s.y1)
                val (x2, y2) = move(n++, s.x2, s.y2)
                out.quadTo(x1, y1, x2, y2)
            }
            is KitePath.Segment.CurveTo -> {
                val (x1, y1) = move(n++, s.x1, s.y1)
                val (x2, y2) = move(n++, s.x2, s.y2)
                val (x3, y3) = move(n++, s.x3, s.y3)
                out.curveTo(x1, y1, x2, y2, x3, y3)
            }
            KitePath.Segment.Close -> out.close()
        }
        return out.build()
    }

    /**
     * Moves every edge of [path] outward by [by], as FreeType's `FT_Outline_Embolden` does: a point,
     * on the curve or not, goes along the bisector of its two edges, no farther than its shorter
     * edge lets it. The side that is outward comes from the area of the whole glyph, so that
     * a counter, which winds the other way, narrows.
     */
    private fun embolden(path: KitePath, by: Double): KitePath {
        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        val starts = ArrayList<Int>()
        for (s in path.segments) when (s) {
            is KitePath.Segment.MoveTo -> { starts += xs.size; xs += s.x; ys += s.y }
            is KitePath.Segment.LineTo -> { xs += s.x; ys += s.y }
            is KitePath.Segment.QuadTo -> { xs += s.x1; ys += s.y1; xs += s.x2; ys += s.y2 }
            is KitePath.Segment.CurveTo -> { xs += s.x1; ys += s.y1; xs += s.x2; ys += s.y2; xs += s.x3; ys += s.y3 }
            KitePath.Segment.Close -> {}
        }
        if (starts.firstOrNull() != 0) return path
        starts += xs.size
        var area = 0.0
        for (c in 0 until starts.size - 1) for (i in starts[c] until starts[c + 1]) {
            val next = if (i + 1 < starts[c + 1]) i + 1 else starts[c]
            area += xs[i] * ys[next] - xs[next] * ys[i]
        }
        if (area == 0.0) return path
        // The outside of a contour that runs clockwise is on its left.
        val side = if (area > 0) 1.0 else -1.0
        val dx = DoubleArray(xs.size)
        val dy = DoubleArray(xs.size)
        for (c in 0 until starts.size - 1) shiftContour(xs, ys, starts[c], starts[c + 1], by, side, dx, dy)
        return map(path) { i, x, y -> x + dx[i] to y + dy[i] }
    }

    private fun shiftContour(xs: List<Double>, ys: List<Double>, from: Int, to: Int, by: Double, side: Double, dx: DoubleArray, dy: DoubleArray) {
        // The points that stand apart from the one before them; those that do not move with it.
        val corners = ArrayList<Int>()
        for (i in from until to) if (corners.isEmpty() || xs[i] != xs[corners.last()] || ys[i] != ys[corners.last()]) corners += i
        val n = corners.size
        val closed = n > 1 && xs[corners[0]] == xs[corners[n - 1]] && ys[corners[0]] == ys[corners[n - 1]]
        val count = if (closed) n - 1 else n
        if (count < 2) return
        for (k in 0 until count) {
            val p = corners[(k + count - 1) % count]
            val i = corners[k]
            val q = corners[(k + 1) % count]
            val inLength = hypot(xs[i] - xs[p], ys[i] - ys[p])
            val outLength = hypot(xs[q] - xs[i], ys[q] - ys[i])
            val inX = (xs[i] - xs[p]) / inLength
            val inY = (ys[i] - ys[p]) / inLength
            val outX = (xs[q] - xs[i]) / outLength
            val outY = (ys[q] - ys[i]) / outLength
            val turn = inX * outX + inY * outY
            // A point where the outline all but turns back stays.
            if (turn <= -0.9375) continue
            val shiftX = side * (inY + outY)
            val shiftY = -side * (inX + outX)
            val sine = side * (inX * outY - inY * outX)
            val shorter = minOf(inLength, outLength)
            val scale = if (by * -sine <= shorter * (turn + 1)) by / (turn + 1) else shorter / -sine
            dx[i] = shiftX * scale
            dy[i] = shiftY * scale
        }
        if (closed) { dx[corners[n - 1]] = dx[corners[0]]; dy[corners[n - 1]] = dy[corners[0]] }
        var at = 0
        for (i in from until to) {
            while (at + 1 < n && corners[at + 1] <= i) at++
            if (corners[at] != i) { dx[i] = dx[corners[at]]; dy[i] = dy[corners[at]] }
        }
    }
}
