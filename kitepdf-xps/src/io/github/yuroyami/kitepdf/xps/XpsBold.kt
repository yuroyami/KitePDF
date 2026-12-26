package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.render.pdfStrokeStyle

/** The look of `StyleSimulations="BoldSimulation"` (ECMA-388, 12.1), as outlines of their own. */
internal class XpsBold {
    private val outlines = HashMap<Pair<XpsFont?, Int>, KitePath>()

    /** The bold form of [outline], glyph [gid] of [font], kept so that a canvas can cache its raster. */
    fun outline(font: XpsFont?, gid: Int, outline: KitePath, unitsPerEm: Int): KitePath =
        outlines.getOrPut(font to gid) { embolden(outline, unitsPerEm * 0.02) }

    companion object {
        /**
         * [outline] and the area of its stroke of [width], as one shape under the nonzero rule, so a half
         * transparent fill covers each point once (#1366). Both have to be wound the same way, or they
         * would cancel where they overlap.
         */
        fun embolden(outline: KitePath, width: Double): KitePath {
            val stroke = outline.strokeOutline(pdfStrokeStyle(width), width / 40)
            if (stroke.isEmpty()) return outline
            val turned = if (area(outline) * area(stroke) < 0) reversed(outline) else outline
            return KitePath(turned.segments + stroke.segments)
        }

        /** A contour as its start and its segments, each as its points, of which the last is where it ends. */
        private fun contours(path: KitePath): List<List<List<Pair<Double, Double>>>> {
            val out = ArrayList<ArrayList<List<Pair<Double, Double>>>>()
            var start = 0.0 to 0.0
            var open = false
            fun add(points: List<Pair<Double, Double>>) {
                // A segment after a close goes on from the start of the closed contour.
                if (!open) { out += arrayListOf(listOf(start)); open = true }
                out.last() += points
            }
            for (s in path.segments) when (s) {
                is KitePath.Segment.MoveTo -> { start = s.x to s.y; open = false }
                is KitePath.Segment.LineTo -> add(listOf(s.x to s.y))
                is KitePath.Segment.QuadTo -> add(listOf(s.x1 to s.y1, s.x2 to s.y2))
                is KitePath.Segment.CurveTo -> add(listOf(s.x1 to s.y1, s.x2 to s.y2, s.x3 to s.y3))
                KitePath.Segment.Close -> open = false
            }
            return out
        }

        /** The area that the contours go round, above 0 for one direction and below 0 for the other. */
        private fun area(path: KitePath): Double = contours(path).sumOf { contour ->
            val p = contour.flatten()
            p.indices.sumOf { i -> val a = p[i]; val b = p[(i + 1) % p.size]; a.first * b.second - b.first * a.second }
        }

        private fun reversed(path: KitePath): KitePath = KitePath.Builder().apply {
            for (contour in contours(path)) {
                val points = contour.last().last()
                moveTo(points.first, points.second)
                for (i in contour.indices.reversed()) {
                    if (i == 0) break
                    val end = contour[i - 1].last()
                    val c = contour[i]
                    when (c.size) {
                        1 -> lineTo(end.first, end.second)
                        2 -> quadTo(c[0].first, c[0].second, end.first, end.second)
                        else -> curveTo(c[1].first, c[1].second, c[0].first, c[0].second, end.first, end.second)
                    }
                }
                close()
            }
        }.build()
    }
}
