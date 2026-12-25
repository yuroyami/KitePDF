package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/**
 * An axial or a radial shading in the form that SVG and XPS have for a gradient: colours along a
 * line, or from a point out to one circle, where the first and the last colour go on without end.
 *
 * A shading of PDF can say more (ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4). It can start at a circle in
 * place of a point, which only moves the offsets, and it can stop at either end, which [region] says.
 */
@KiteRawApi
public sealed class PaddedGradient {

    /** The colours by offset from 0 to 1: as few as keep every colour between them within half a level of 255. */
    public abstract val stops: GradientStops

    /** Where the shading paints, to clip to with the even-odd rule, or null when it paints everywhere. */
    public abstract val region: KitePath?

    /** Colours along the line from ([x0], [y0]) to ([x1], [y1]). */
    @KiteRawApi
    public class Linear internal constructor(
        public val x0: Double, public val y0: Double, public val x1: Double, public val y1: Double,
        override val stops: GradientStops, override val region: KitePath?,
    ) : PaddedGradient()

    /** Colours from the point ([focusX], [focusY]) out to the circle around ([centerX], [centerY]), which holds the point. */
    @KiteRawApi
    public class Radial internal constructor(
        public val centerX: Double, public val centerY: Double, public val radius: Double, public val focusX: Double, public val focusY: Double,
        override val stops: GradientStops, override val region: KitePath?,
    ) : PaddedGradient()
}

/**
 * This shading as a [PaddedGradient], or null when it has no such form: a mesh, a function of two
 * values, an axis of no length, and two circles of which neither holds the other, which draw a cone.
 * [paintBox] is for those. [cover] is the box to paint, in the space of the shading. The background and
 * the box of the shading are not in the result.
 */
@KiteRawApi
public fun KiteShading.toPaddedGradient(cover: KiteRectangle): PaddedGradient? = when (this) {
    is KiteShading.Axial -> axial(this, cover.normalized())
    is KiteShading.Radial -> radial(this, cover.normalized())
    else -> null
}

private fun axial(shading: KiteShading.Axial, cover: KiteRectangle): PaddedGradient? {
    val (x0, y0, x1, y1) = shading.coords
    val dx = x1 - x0
    val dy = y1 - y0
    val length2 = dx * dx + dy * dy
    if (!(length2 > 0.0) || !length2.isFinite()) return null
    val region = if (shading.extendStart && shading.extendEnd) null else {
        // The corners of the box by how far along the axis they are, and how far to its side.
        val xs = doubleArrayOf(cover.left, cover.right, cover.right, cover.left)
        val ys = doubleArrayOf(cover.bottom, cover.bottom, cover.top, cover.top)
        val along = DoubleArray(4) { ((xs[it] - x0) * dx + (ys[it] - y0) * dy) / length2 }
        val aside = DoubleArray(4) { ((ys[it] - y0) * dx - (xs[it] - x0) * dy) / length2 }
        val from = if (shading.extendStart) minOf(along.min(), 0.0) else 0.0
        val to = if (shading.extendEnd) maxOf(along.max(), 1.0) else 1.0
        KitePath.Builder().apply {
            moveTo(x0 + from * dx - aside.min() * dy, y0 + from * dy + aside.min() * dx)
            lineTo(x0 + to * dx - aside.min() * dy, y0 + to * dy + aside.min() * dx)
            lineTo(x0 + to * dx - aside.max() * dy, y0 + to * dy + aside.max() * dx)
            lineTo(x0 + from * dx - aside.max() * dy, y0 + from * dy + aside.max() * dx)
            close()
        }.build()
    }
    return PaddedGradient.Linear(x0, y0, x1, y1, fewestStops(shading, 0.0, reversed = false) ?: return null, region)
}

private fun radial(shading: KiteShading.Radial, cover: KiteRectangle): PaddedGradient? {
    val c = shading.coords
    // From the smaller circle to the larger one.
    val reversed = c[5] < c[2]
    val (x0, y0, r0) = if (reversed) c.copyOfRange(3, 6) else c.copyOfRange(0, 3)
    val (x1, y1, r1) = if (reversed) c.copyOfRange(0, 3) else c.copyOfRange(3, 6)
    val extendSmall = if (reversed) shading.extendEnd else shading.extendStart
    val extendLarge = if (reversed) shading.extendStart else shading.extendEnd
    val apart = hypot(x1 - x0, y1 - y0)
    if (!(r1 > r0 && r0 >= 0.0) || !(apart + r1).isFinite() || apart > (r1 - r0) * (1 - 1e-6)) return null
    // The circles shrink to a point before the smaller one, where the offset of a gradient from a point starts.
    val before = r0 / (r1 - r0)
    val focusX = x0 - before * (x1 - x0)
    val focusY = y0 - before * (y1 - y0)
    val inner = !extendSmall && r0 > 0.0
    val region = if (extendLarge && !inner) null else KitePath.Builder().apply {
        if (extendLarge) {
            // Everything but the smaller circle, which the even-odd rule leaves out.
            val left = minOf(cover.left, x0 - r0); val bottom = minOf(cover.bottom, y0 - r0)
            rectangle(left, bottom, maxOf(cover.right, x0 + r0) - left, maxOf(cover.top, y0 + r0) - bottom)
        } else {
            circle(x1, y1, r1)
        }
        if (inner) circle(x0, y0, r0)
    }.build()
    return PaddedGradient.Radial(x1, y1, r1, focusX, focusY, fewestStops(shading, r0 / r1, reversed) ?: return null, region)
}

/** Eight arcs, which stay within four millionths of the radius. */
private fun KitePath.Builder.circle(cx: Double, cy: Double, r: Double) {
    val k = r * 4.0 / 3.0 * tan(PI / 16)
    moveTo(cx + r, cy)
    for (i in 0 until 8) {
        val a = i * PI / 4
        val b = (i + 1) * PI / 4
        curveTo(
            cx + r * cos(a) - k * sin(a), cy + r * sin(a) + k * cos(a),
            cx + r * cos(b) + k * sin(b), cy + r * sin(b) - k * cos(b),
            cx + r * cos(b), cy + r * sin(b),
        )
    }
    close()
}

/**
 * The colours of an axial or a radial shading by offset from 0 to 1 along its domain, as few as keep
 * every colour between them within half a level of 255. Null for the other shadings.
 */
@KiteRawApi
public fun KiteShading.fewestStops(): GradientStops? = fewestStops(this, 0.0, reversed = false)

/** The colours of [shading] at offsets from [first] to 1, without the ones that a line between their neighbours gives. */
private fun fewestStops(shading: KiteShading, first: Double, reversed: Boolean): GradientStops? {
    val all = shading.sampleStops(SAMPLES)?.colors ?: return null
    if (reversed) all.reverse()
    fun channels(i: Int) = all[i].let { doubleArrayOf(it.r, it.g, it.b) }
    val kept = arrayListOf(0)
    var from = 0
    while (from < all.size - 1) {
        val start = channels(from)
        // The slopes from the last kept stop that pass every colour since within the tolerance.
        val low = DoubleArray(3) { Double.NEGATIVE_INFINITY }
        val high = DoubleArray(3) { Double.POSITIVE_INFINITY }
        var to = from + 1
        for (i in from + 1 until all.size) {
            val color = channels(i)
            val steps = (i - from).toDouble()
            if ((0 until 3).any { (color[it] - start[it]) / steps !in low[it]..high[it] }) break
            to = i
            for (n in 0 until 3) {
                low[n] = max(low[n], (color[n] - TOLERANCE - start[n]) / steps)
                high[n] = minOf(high[n], (color[n] + TOLERANCE - start[n]) / steps)
            }
        }
        kept += to
        from = to
    }
    // Colours that are all the same need no line at all, but a gradient has two stops at least.
    val offsets = kept.map { first + (1.0 - first) * it / (all.size - 1) }
    val colors = kept.map { all[it] }
    if (first == 0.0 || abs(first) < 1e-9) return GradientStops(offsets.toDoubleArray(), colors.toTypedArray())
    return GradientStops(doubleArrayOf(0.0) + offsets, arrayOf(colors[0], *colors.toTypedArray()))
}

private const val SAMPLES = 1025
private const val TOLERANCE = 0.5 / 255
