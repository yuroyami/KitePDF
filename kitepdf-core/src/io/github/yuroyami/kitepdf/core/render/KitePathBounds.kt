package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.Cap
import io.github.yuroyami.kitecanvas.vector.Join
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.StrokeStyle
import io.github.yuroyami.kitecanvas.vector.strokeOutline
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/** The box of this path's points under [matrix] as a [KiteRectangle], or null for a path with no finite point. */
public fun KitePath.rectangleBounds(matrix: KiteMatrix = KiteMatrix.IDENTITY): KiteRectangle? =
    bounds(matrix)?.let { KiteRectangle(it.minX, it.minY, it.maxX, it.maxY) }

/**
 * The box under [matrix] of what stroking this path with [style] paints, without its dashes, or null
 * for a path with no finite point. A mitre counts as far as its corner is sharp, and a thin line as
 * the pixel that a canvas draws at least.
 */
public fun KitePath.strokedBounds(style: StrokeStyle, matrix: KiteMatrix = KiteMatrix.IDENTITY): KiteRectangle? {
    val box = rectangleBounds(matrix) ?: return null
    // The corner of a square cap is the diagonal of half the width away.
    val reach = style.width / 2 * if (style.cap == Cap.Square) sqrt(2.0) else 1.0
    val x = maxOf(1.0, reach * hypot(matrix.a, matrix.c))
    val y = maxOf(1.0, reach * hypot(matrix.b, matrix.d))
    val around = KiteRectangle(box.left - x, box.bottom - y, box.right + x, box.top + y)
    if (style.join != Join.Miter || !(style.width > 0.0)) return around
    val scale = hypot(hypot(matrix.a, matrix.b), hypot(matrix.c, matrix.d))
    val solid = StrokeStyle(width = style.width, cap = style.cap, join = style.join, miterLimit = style.miterLimit)
    val outline = strokeOutline(solid, tolerance = if (scale > 0.0) 0.25 / scale else 0.1)
    return outline.rectangleBounds(matrix)?.union(around) ?: around
}

/**
 * The box to give a transparency group on a page that covers this rectangle of the device: [ink],
 * the box of what the group paints there, out to whole pixels and cut to the page. A canvas makes the
 * layer of a group as large as its box, so a small group of a large page costs its own pixels alone
 * (#1368). [ink] is null for a group that paints nothing, which still gets one pixel, and reaches to
 * infinity where that is not known, which gives the page.
 */
public fun KiteRectangle.layerBox(ink: KiteRectangle?): KiteRectangle {
    if (ink == null) return KiteRectangle(left, bottom, left + 1.0, bottom + 1.0)
    if (ink.left.isNaN() || ink.bottom.isNaN() || ink.right.isNaN() || ink.top.isNaN()) return this
    val box = KiteRectangle(maxOf(left, floor(ink.left)), maxOf(bottom, floor(ink.bottom)), minOf(right, ceil(ink.right)), minOf(top, ceil(ink.top)))
    return if (box.right > box.left && box.top > box.bottom) box else layerBox(null)
}
