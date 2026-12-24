package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One drawn segment of a path: a line of two points, a quadratic curve of three or a cubic one of four. */
internal class PathPiece(val degree: Int, val xs: DoubleArray, val ys: DoubleArray) {

    fun x(t: Double): Double = at(xs, t)
    fun y(t: Double): Double = at(ys, t)

    private fun at(p: DoubleArray, t: Double): Double {
        val u = 1 - t
        return when (degree) {
            1 -> u * p[0] + t * p[1]
            2 -> u * u * p[0] + 2 * u * t * p[1] + t * t * p[2]
            else -> u * u * u * p[0] + 3 * u * u * t * p[1] + 3 * u * t * t * p[2] + t * t * t * p[3]
        }
    }

    private fun slope(p: DoubleArray, t: Double): Double {
        val u = 1 - t
        return when (degree) {
            1 -> p[1] - p[0]
            2 -> 2 * (u * (p[1] - p[0]) + t * (p[2] - p[1]))
            else -> 3 * (u * u * (p[1] - p[0]) + 2 * u * t * (p[2] - p[1]) + t * t * (p[3] - p[2]))
        }
    }

    /** How fast the point moves at [t]. */
    fun speed(t: Double): Double = hypot(slope(xs, t), slope(ys, t))

    /** Where between 0 and 1 the coordinates [p] turn, in order. */
    fun turns(p: DoubleArray): List<Double> {
        val roots = when (degree) {
            1 -> emptyList()
            2 -> {
                val d = p[0] - 2 * p[1] + p[2]
                if (d == 0.0) emptyList() else listOf((p[0] - p[1]) / d)
            }
            else -> {
                val a = -p[0] + 3 * p[1] - 3 * p[2] + p[3]
                val b = 2 * (p[0] - 2 * p[1] + p[2])
                val c = p[1] - p[0]
                val size = abs(a) + abs(b) + abs(c)
                val disc = b * b - 4 * a * c
                when {
                    size == 0.0 -> emptyList()
                    abs(a) <= size * 1e-12 -> if (b == 0.0) emptyList() else listOf(-c / b)
                    disc < 0.0 -> emptyList()
                    else -> {
                        // The stable form of the quadratic formula, which does not subtract two near numbers.
                        val q = -0.5 * (b + (if (b < 0) -1 else 1) * sqrt(disc))
                        if (q == 0.0) listOf(0.0) else listOf(q / a, c / q)
                    }
                }
            }
        }
        return roots.filter { it > 0.0 && it < 1.0 }.sorted()
    }
}

/** What a script asks of a path that no canvas answers: its exact box, whether it holds a point, and its length (SVG 2, 8.10 and 9). */
internal object PathGeometry {

    /** The drawn segments of [path] in order, a close as the line back to the start. An open subpath gets that line too for [closed]. */
    fun pieces(path: KitePath, closed: Boolean = false): List<PathPiece> {
        val out = ArrayList<PathPiece>(path.segments.size)
        var x = 0.0
        var y = 0.0
        var sx = 0.0
        var sy = 0.0
        fun line(tx: Double, ty: Double) { out += PathPiece(1, doubleArrayOf(x, tx), doubleArrayOf(y, ty)); x = tx; y = ty }
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> {
                if (closed && (x != sx || y != sy)) line(sx, sy)
                x = seg.x; y = seg.y; sx = x; sy = y
            }
            is KitePath.Segment.LineTo -> line(seg.x, seg.y)
            is KitePath.Segment.QuadTo -> {
                out += PathPiece(2, doubleArrayOf(x, seg.x1, seg.x2), doubleArrayOf(y, seg.y1, seg.y2))
                x = seg.x2; y = seg.y2
            }
            is KitePath.Segment.CurveTo -> {
                out += PathPiece(3, doubleArrayOf(x, seg.x1, seg.x2, seg.x3), doubleArrayOf(y, seg.y1, seg.y2, seg.y3))
                x = seg.x3; y = seg.y3
            }
            KitePath.Segment.Close -> line(sx, sy)
        }
        if (closed && (x != sx || y != sy)) line(sx, sy)
        return out
    }

    /**
     * The least box around what [path] draws, as [minX, minY, maxX, maxY]: a curve counts where it
     * goes, not where its control points are. A path of one move alone has the box of that point,
     * and a move after which nothing is drawn does not count beside others. Null for an empty path.
     */
    fun bounds(path: KitePath, matrix: KiteMatrix = KiteMatrix.IDENTITY): DoubleArray? {
        val pieces = pieces(path)
        if (pieces.isEmpty()) {
            val first = path.segments.firstOrNull() as? KitePath.Segment.MoveTo ?: return null
            val x = matrix.transformX(first.x, first.y)
            val y = matrix.transformY(first.x, first.y)
            return doubleArrayOf(x, y, x, y)
        }
        val box = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (p in pieces) {
            val moved = if (matrix == KiteMatrix.IDENTITY) p else PathPiece(
                p.degree,
                DoubleArray(p.xs.size) { matrix.transformX(p.xs[it], p.ys[it]) },
                DoubleArray(p.xs.size) { matrix.transformY(p.xs[it], p.ys[it]) },
            )
            fun add(t: Double) {
                val x = moved.x(t)
                val y = moved.y(t)
                box[0] = min(box[0], x); box[1] = min(box[1], y); box[2] = max(box[2], x); box[3] = max(box[3], y)
            }
            add(0.0)
            add(1.0)
            for (t in moved.turns(moved.xs)) add(t)
            for (t in moved.turns(moved.ys)) add(t)
        }
        return box.takeIf { b -> b.all { it.isFinite() } }
    }

    /**
     * Whether the fill of [pieces], those of a path with its subpaths closed, holds the point under
     * the [evenOdd] or the nonzero rule. A point on the outline is inside, as in browsers.
     */
    fun contains(pieces: List<PathPiece>, x: Double, y: Double, evenOdd: Boolean): Boolean {
        val near = 1e-9 * (1 + abs(x) + abs(y))
        var winding = 0
        for (p in pieces) {
            val lowY = p.ys.min()
            val highY = p.ys.max()
            if (y < lowY - near || y > highY + near || x > p.xs.max() + near) continue
            if (p.degree == 1) {
                if (onLine(p, x, y, near)) return true
                winding += crossing(p, 0.0, 1.0, x, y, near) ?: return true
                continue
            }
            var from = 0.0
            for (to in p.turns(p.ys) + 1.0) {
                winding += crossing(p, from, to, x, y, near) ?: return true
                from = to
            }
        }
        return if (evenOdd) winding and 1 != 0 else winding != 0
    }

    private fun onLine(p: PathPiece, x: Double, y: Double, near: Double): Boolean {
        val dx = p.xs[1] - p.xs[0]
        val dy = p.ys[1] - p.ys[0]
        val square = dx * dx + dy * dy
        val t = if (square == 0.0) 0.0 else (((x - p.xs[0]) * dx + (y - p.ys[0]) * dy) / square).coerceIn(0.0, 1.0)
        return hypot(p.xs[0] + t * dx - x, p.ys[0] + t * dy - y) <= near
    }

    /**
     * What the part of [p] from [from] to [to], over which its y only grows or only falls, adds to
     * the winding number of a ray from the point to the right: 1, -1 or 0. Null for a part that the
     * point lies on.
     */
    private fun crossing(p: PathPiece, from: Double, to: Double, x: Double, y: Double, near: Double): Int? {
        val y0 = p.y(from)
        val y1 = p.y(to)
        // Half open, so a corner between two parts counts once.
        if ((y0 <= y) == (y1 <= y)) return 0
        var a = from
        var b = to
        if (p.degree == 1) {
            a = (y - y0) / (y1 - y0)
        } else {
            repeat(60) {
                val mid = (a + b) / 2
                if ((p.y(mid) <= y) == (y0 <= y)) a = mid else b = mid
            }
        }
        val at = p.x(a)
        if (abs(at - x) <= near) return null
        return if (at < x) 0 else if (y1 > y0) 1 else -1
    }
}

/** The length of a path along its line, and the point at a distance (SVG 2, 9.7). A gap between two subpaths has no length. */
internal class PathLength(path: KitePath) {
    private class Part(val piece: PathPiece, val from: Double, val to: Double, val start: Double, val length: Double)

    private val pieces = PathGeometry.pieces(path)
    private val first = path.segments.firstOrNull() as? KitePath.Segment.MoveTo
    private val parts = ArrayList<Part>()

    /** The whole length. */
    val total: Double

    init {
        var sum = 0.0
        fun add(p: PathPiece, from: Double, to: Double, length: Double) {
            if (length > 0.0 && length.isFinite()) { parts += Part(p, from, to, sum, length); sum += length }
        }
        // Halves a curve until the rule of five points agrees with itself on the two halves.
        fun split(p: PathPiece, from: Double, to: Double, whole: Double, depth: Int) {
            val mid = (from + to) / 2
            val left = gauss(p, from, mid)
            val right = gauss(p, mid, to)
            if (depth == 0 || abs(left + right - whole) <= 1e-10 * (1 + whole)) {
                add(p, from, mid, left)
                add(p, mid, to, right)
            } else {
                split(p, from, mid, left, depth - 1)
                split(p, mid, to, right, depth - 1)
            }
        }
        for (p in pieces) {
            if (p.degree == 1) add(p, 0.0, 1.0, hypot(p.xs[1] - p.xs[0], p.ys[1] - p.ys[0]))
            else split(p, 0.0, 1.0, gauss(p, 0.0, 1.0), 12)
        }
        total = sum
    }

    /** The point [distance] along the path as x and y, and after them the angle in radians in which the path runs there. */
    fun along(distance: Double): DoubleArray {
        val point = at(distance) ?: return doubleArrayOf(0.0, 0.0, 0.0)
        val d = if (distance.isNaN()) 0.0 else distance.coerceIn(0.0, total)
        val part = parts.lastOrNull { it.start <= d } ?: return doubleArrayOf(point.first, point.second, 0.0)
        // Two near points instead of the slope: a curve whose control point lies on its end has none there.
        val step = part.length * 1e-5
        val from = max(part.start, d - step)
        val to = min(part.start + part.length, d + step)
        val a = at(from) ?: point
        // The far end of a part is the near end of the next one, which may be elsewhere after a move.
        val b = at(min(to, part.start + part.length * (1 - 1e-9))) ?: point
        return doubleArrayOf(point.first, point.second, kotlin.math.atan2(b.second - a.second, b.first - a.first))
    }

    /** The point [distance] along the path, held between its ends, or null for a path with no point. */
    fun at(distance: Double): Pair<Double, Double>? {
        val last = parts.lastOrNull() ?: return pieces.firstOrNull()?.let { it.xs[0] to it.ys[0] } ?: first?.let { it.x to it.y }
        val d = if (distance.isNaN()) 0.0 else distance.coerceIn(0.0, total)
        var low = 0
        var high = parts.lastIndex
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (parts[mid].start <= d) low = mid else high = mid - 1
        }
        val part = parts[low]
        if (part === last && d >= total) return part.piece.x(1.0) to part.piece.y(1.0)
        val rest = d - part.start
        var t = part.from + (part.to - part.from) * (rest / part.length)
        if (part.piece.degree > 1) repeat(8) {
            val speed = part.piece.speed(t)
            if (speed > 0.0) t = (t - (gauss(part.piece, part.from, t) - rest) / speed).coerceIn(part.from, part.to)
        }
        return part.piece.x(t) to part.piece.y(t)
    }

    private companion object {
        /** The length of [p] between two parameters by Gauss and Legendre's rule of five points. */
        fun gauss(p: PathPiece, from: Double, to: Double): Double {
            val half = (to - from) / 2
            val mid = (to + from) / 2
            var sum = 0.0
            for (i in NODES.indices) sum += WEIGHTS[i] * p.speed(mid + half * NODES[i])
            return sum * half
        }

        val NODES = doubleArrayOf(0.0, 0.5384693101056831, -0.5384693101056831, 0.906179845938664, -0.906179845938664)
        val WEIGHTS = doubleArrayOf(0.5688888888888889, 0.47862867049936647, 0.47862867049936647, 0.23692688505618908, 0.23692688505618908)
    }
}
