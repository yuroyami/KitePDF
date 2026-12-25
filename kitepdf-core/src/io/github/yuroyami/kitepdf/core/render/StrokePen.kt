package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.StrokeFloor
import io.github.yuroyami.kitecanvas.vector.strokePen as canvasStrokePen

/** The stroke pen moved to KiteCanvas. This alias keeps source compatibility for one release cycle. */
@Deprecated(
    "Moved to KiteCanvas",
    ReplaceWith("KiteStrokePen", "io.github.yuroyami.kitecanvas.vector.KiteStrokePen"),
)
public typealias KiteStrokePen = io.github.yuroyami.kitecanvas.vector.KiteStrokePen

/**
 * The pen for a stroke [lineWidth] user units wide under [ctm].
 *
 * - A matrix that keeps circles round strokes in device space, with the width and the
 *   dashes scaled by the matrix.
 * - Any other invertible matrix strokes the path in user space under the matrix, so the
 *   stroker of the canvas draws the elliptical pen. MuPDF strokes the same way.
 * - A singular matrix strokes in device space, scaled by the mean length of its columns.
 *
 * Every canvas shares one floor, so a page has the same weight on every backend (#109, #110):
 *
 * - A line width of 0 is [hairlinePx] device pixels wide. ISO 32000-1, 8.4.3.2 makes it the
 *   thinnest line the device can render, one device pixel.
 * - Any other pen thinner than a fifth of [hairlinePx] widens to that fifth. The spec sets no
 *   floor here. A fifth of a pixel is the anti-alias unit that MuPDF widens every stroke to
 *   (`fz_draw_stroke_path_aux` in draw-device.c), so a rule of 0.15 units at 72 dpi stays a light
 *   line and does not become a solid pixel. MuPDF also draws a width of 0 at this fifth.
 *
 * A canvas that draws a raster larger than its final size passes the ratio of the two as
 * [hairlinePx], so both widths hold at the final size. An elliptical pen is measured as
 * MuPDF measures it, by the square root of the determinant of [ctm].
 */
public fun pdfStrokePen(ctm: KiteMatrix, lineWidth: Double, hairlinePx: Double = 1.0): io.github.yuroyami.kitecanvas.vector.KiteStrokePen =
    canvasStrokePen(ctm, lineWidth, pdfStrokeFloor(hairlinePx))

/** The floors of [pdfStrokePen], for a surface that makes the pen itself. */
internal fun pdfStrokeFloor(hairlinePx: Double = 1.0): StrokeFloor =
    StrokeFloor(zeroWidthPx = hairlinePx, minWidthPx = hairlinePx * THIN_LINE_FLOOR)

/** The pen for a stroke [lineWidth] user units wide under [ctm], with the PDF floors of [pdfStrokePen]. */
@Deprecated("Renamed to pdfStrokePen", ReplaceWith("pdfStrokePen(ctm, lineWidth, hairlinePx)"))
public fun strokePen(ctm: KiteMatrix, lineWidth: Double, hairlinePx: Double = 1.0): io.github.yuroyami.kitecanvas.vector.KiteStrokePen =
    pdfStrokePen(ctm, lineWidth, hairlinePx)

/** The thinnest pen of a width above 0, as a fraction of the hairline: MuPDF's 2 / (8 + 2) at 8 bits of anti-aliasing. */
private const val THIN_LINE_FLOOR = 0.2
