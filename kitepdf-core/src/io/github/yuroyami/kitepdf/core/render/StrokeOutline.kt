package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.Cap
import io.github.yuroyami.kitecanvas.vector.Join
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.StrokeStyle
import io.github.yuroyami.kitecanvas.vector.strokeOutline

/**
 * The KiteCanvas [StrokeStyle] of a PDF stroke. The stroker of KiteCanvas follows ISO 32000-1, 8.4.3
 * and 8.5.3.2.
 *
 * - [lineWidth] is the width of the pen in path units (8.4.3.2).
 * - [lineCap] is 0 butt, 1 round or 2 projecting square (8.4.3.3). Another code is butt.
 * - [lineJoin] is 0 miter, 1 round or 2 bevel (8.4.3.4). Another code is miter.
 * - [dashArray] and [dashPhase] follow 8.4.3.6. Null or empty is a solid line.
 */
public fun pdfStrokeStyle(
    lineWidth: Double,
    lineCap: Int = 0,
    lineJoin: Int = 0,
    miterLimit: Double = 10.0,
    dashArray: List<Double>? = null,
    dashPhase: Double = 0.0,
): StrokeStyle = StrokeStyle(
    width = lineWidth,
    cap = when (lineCap) { 1 -> Cap.Round; 2 -> Cap.Square; else -> Cap.Butt },
    join = when (lineJoin) { 1 -> Join.Round; 2 -> Join.Bevel; else -> Join.Miter },
    miterLimit = miterLimit,
    dashes = dashArray?.takeIf { it.isNotEmpty() }?.toDoubleArray(),
    dashPhase = dashPhase,
)

/**
 * The area that stroking this path paints, as a path to fill with the nonzero rule. The codes are
 * those of [pdfStrokeStyle], and curves become lines within [tolerance] path units of the curve.
 */
@Deprecated(
    "Use the strokeOutline of KiteCanvas with pdfStrokeStyle",
    ReplaceWith(
        "strokeOutline(pdfStrokeStyle(lineWidth, lineCap, lineJoin, miterLimit, dashArray, dashPhase), tolerance)",
        "io.github.yuroyami.kitecanvas.vector.strokeOutline",
    ),
)
public fun KitePath.strokeOutline(
    lineWidth: Double,
    lineCap: Int = 0,
    lineJoin: Int = 0,
    miterLimit: Double = 10.0,
    dashArray: List<Double>? = null,
    dashPhase: Double = 0.0,
    tolerance: Double = 0.1,
): KitePath = strokeOutline(pdfStrokeStyle(lineWidth, lineCap, lineJoin, miterLimit, dashArray, dashPhase), tolerance)
