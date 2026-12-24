package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.epub.css.BorderStyle
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.Edge
import io.github.yuroyami.kitepdf.epub.css.WritingMode
import io.github.yuroyami.kitepdf.epub.css.innerRadii
import io.github.yuroyami.kitepdf.epub.css.roundedRect
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/** One value for each side of a box, on the page's own sides whatever the writing mode. */
internal class PageSides<T>(val top: T, val right: T, val bottom: T, val left: T) {
    companion object {
        /** The page's sides of values that the layout names in its own axes, in a chapter of [mode] (#1237). */
        fun <T> of(mode: WritingMode, blockStart: T, blockEnd: T, lineLeft: T, lineRight: T): PageSides<T> = when (mode) {
            WritingMode.HORIZONTAL -> PageSides(blockStart, lineRight, blockEnd, lineLeft)
            WritingMode.VERTICAL_RL -> PageSides(lineLeft, blockStart, lineRight, blockEnd)
            WritingMode.VERTICAL_LR -> PageSides(lineLeft, blockEnd, lineRight, blockStart)
        }

        fun borders(s: ComputedStyle, mode: WritingMode): PageSides<Edge> =
            of(mode, s.borderTop, s.borderBottom, s.borderLeft, s.borderRight)
    }
}

/**
 * Paints the borders of a box in the styles that CSS Backgrounds 3, 3.2 gives them: `dashed` as
 * dashes twice as long as the border is wide, `dotted` as round dots, `double` as two lines a third
 * of the width each, and every other visible style as a solid line (#1182).
 *
 * [canvas] and [ctm] are those of the page, y up.
 */
internal class BorderPainter(private val canvas: KiteCanvas, private val ctm: KiteMatrix) {

    /**
     * The [borders] of the box [rect] with square corners, each side for itself, cut to [visible],
     * the part of the box on this page. The dashes of a box over several pages run on.
     */
    fun straight(borders: PageSides<Edge>, rect: KiteRectangle, visible: KiteRectangle) {
        val t = borders.top; val r = borders.right; val b = borders.bottom; val l = borders.left
        side(t, visible, rect.left, rect.top - t.effective, rect.right, rect.top, alongX = true, outerFirst = false, before = l, after = r)
        side(b, visible, rect.left, rect.bottom, rect.right, rect.bottom + b.effective, alongX = true, outerFirst = true, before = l, after = r)
        side(l, visible, rect.left, rect.bottom, rect.left + l.effective, rect.top, alongX = false, outerFirst = true, before = b, after = t)
        side(r, visible, rect.right - r.effective, rect.bottom, rect.right, rect.top, alongX = false, outerFirst = false, before = b, after = t)
    }

    /**
     * One side, the rectangle from ([x0], [y0]) to ([x1], [y1]). [outerFirst] tells that the outer
     * edge of the box is at the low end across the side. [before] and [after] are the sides at its
     * low and high ends.
     */
    private fun side(
        edge: Edge, visible: KiteRectangle, x0: Double, y0: Double, x1: Double, y1: Double,
        alongX: Boolean, outerFirst: Boolean, before: Edge, after: Edge,
    ) {
        val w = edge.effective
        if (w <= 0.0 || x1 <= x0 || y1 <= y0) return
        when {
            edge.style == BorderStyle.DASHED || edge.style == BorderStyle.DOTTED -> broken(edge, visible, x0, y0, x1, y1, alongX)
            edge.style == BorderStyle.DOUBLE && w >= THINNEST_DOUBLE_PT -> {
                val third = w / 3.0
                // The inner line stops at the inner lines of the sides it meets.
                val from = before.effective * 2.0 / 3.0
                val to = after.effective * 2.0 / 3.0
                fun line(lowAcross: Boolean, from: Double, to: Double) {
                    if (alongX) fill(edge, visible, x0 + from, if (lowAcross) y0 else y1 - third, x1 - to, if (lowAcross) y0 + third else y1)
                    else fill(edge, visible, if (lowAcross) x0 else x1 - third, y0 + from, if (lowAcross) x0 + third else x1, y1 - to)
                }
                line(outerFirst, 0.0, 0.0)
                line(!outerFirst, from, to)
            }
            else -> fill(edge, visible, x0, y0, x1, y1)
        }
    }

    private fun fill(edge: Edge, visible: KiteRectangle, x0: Double, y0: Double, x1: Double, y1: Double) {
        val l = max(x0, visible.left); val b = max(y0, visible.bottom)
        val r = min(x1, visible.right); val t = min(y1, visible.top)
        if (r <= l || t <= b) return
        canvas.fillPath(KitePath.Builder().apply { rectangle(l, b, r - l, t - b) }.build(), ctm, edge.color, evenOdd = false, alpha = edge.alpha, blendMode = KiteBlendMode.Normal)
    }

    /** A dashed or a dotted side: one stroke down its middle, from the left or from the top. */
    private fun broken(edge: Edge, visible: KiteRectangle, x0: Double, y0: Double, x1: Double, y1: Double, alongX: Boolean) {
        val w = edge.effective
        val dotted = edge.style == BorderStyle.DOTTED
        val length = if (alongX) x1 - x0 else y1 - y0
        // A round dot reaches half its width past its centre, so the centres stay that far inside.
        val inset = if (dotted) min(w, length) / 2.0 else 0.0
        val pattern = pattern(w, length - 2 * inset, dotted, closed = false)
        val across = if (alongX) (y0 + y1) / 2.0 else (x0 + x1) / 2.0
        if (alongX && (across < visible.bottom || across > visible.top) || !alongX && (across < visible.left || across > visible.right)) return
        // How far the visible part starts and ends along the side, which runs down when it is upright.
        val from = max(inset, if (alongX) visible.left - x0 else y1 - visible.top)
        val to = min(length - inset, if (alongX) visible.right - x0 else y1 - visible.bottom)
        if (to < from) return
        val path = KitePath.Builder().apply {
            if (alongX) { moveTo(x0 + from, across); lineTo(x0 + to, across) } else { moveTo(across, y1 - from); lineTo(across, y1 - to) }
        }.build()
        stroke(edge, path, w, pattern, phase = from - inset)
    }

    private fun stroke(edge: Edge, path: KitePath, width: Double, pattern: List<Double>, phase: Double = 0.0) {
        canvas.strokePath(
            path, ctm, edge.color, width, alpha = edge.alpha, dashArray = pattern,
            dashPhase = phase % pattern.sum(), lineCap = if (edge.style == BorderStyle.DOTTED) ROUND_CAP else BUTT_CAP,
        )
    }

    /**
     * The dash array for a line [length] long and [w] wide. The gaps stretch so that a whole number
     * of dashes fits, with one at each end of an open line. A dot is a dash of no length with round
     * ends.
     */
    private fun pattern(w: Double, length: Double, dotted: Boolean, closed: Boolean): List<Double> {
        val dash = if (dotted) 0.0 else 2.0 * w
        val step = if (dotted) 2.0 * w else 4.0 * w
        if (closed) return max(1.0, round(length / step)).let { n -> listOf(dash, max(length / n - dash, w)) }
        val gaps = if (dotted) round(length / step) else floor((length - dash) / step)
        if (gaps < 1.0) return listOf(dash, step - dash)
        return listOf(dash, (length - dash) / gaps - dash)
    }

    /**
     * The [borders] of the box [rect] with the corner [radii], as one ring in the colour and the
     * style of the first side with a width (CSS Backgrounds 3, 5.2; #28).
     */
    fun rounded(borders: PageSides<Edge>, rect: KiteRectangle, radii: DoubleArray) {
        val sides = listOf(borders.top, borders.right, borders.bottom, borders.left)
        val edge = sides.firstOrNull { it.effective > 0.0 } ?: return
        val t = borders.top.effective; val r = borders.right.effective
        val b = borders.bottom.effective; val l = borders.left.effective
        /** Adds the box with [f] of each border cut off, and tells whether any of it is left. */
        fun KitePath.Builder.inset(f: Double): Boolean {
            val left = rect.left + l * f; val right = rect.right - r * f
            val bottom = rect.bottom + b * f; val top = rect.top - t * f
            if (left >= right || bottom >= top) return false
            roundedRect(left, bottom, right, top, innerRadii(radii, l * f, t * f, r * f, b * f))
            return true
        }
        // A border wider than the box fills it.
        fun ring(outer: Double, inner: Double) {
            val path = KitePath.Builder().apply { if (inset(outer)) inset(inner) }.build()
            canvas.fillPath(path, ctm, edge.color, evenOdd = true, alpha = edge.alpha, blendMode = KiteBlendMode.Normal)
        }
        when (edge.style) {
            BorderStyle.DASHED, BorderStyle.DOTTED -> {
                if (sides.any { it.effective <= 0.0 }) {
                    // Without a full ring there is no one line to follow, so the sides stay straight inside the corners.
                    canvas.pushClip(KitePath.Builder().apply { inset(0.0) }.build(), ctm, evenOdd = false)
                    straight(borders, rect, rect)
                    canvas.popClip()
                    return
                }
                val path = KitePath.Builder()
                if (!path.inset(0.5)) return ring(0.0, 1.0)
                // Each corner takes a quarter of an ellipse, about as long as one of its mean radius, in place of its two sides.
                val mid = innerRadii(radii, l / 2, t / 2, r / 2, b / 2) ?: radii
                val around = 2 * (rect.right - rect.left - (l + r) / 2) + 2 * (rect.top - rect.bottom - (t + b) / 2) - mid.sum() * (1.0 - PI / 4)
                stroke(edge, path.build(), edge.effective, pattern(edge.effective, around, edge.style == BorderStyle.DOTTED, closed = true))
            }
            BorderStyle.DOUBLE -> if (edge.effective < THINNEST_DOUBLE_PT) ring(0.0, 1.0) else {
                ring(0.0, 1.0 / 3.0)
                ring(2.0 / 3.0, 1.0)
            }
            else -> ring(0.0, 1.0)
        }
    }

    private companion object {
        /** 3 px: a narrower `double` border has no room for two lines and a gap, and draws solid. */
        const val THINNEST_DOUBLE_PT = 2.25
        const val BUTT_CAP = 0
        const val ROUND_CAP = 1
    }
}
