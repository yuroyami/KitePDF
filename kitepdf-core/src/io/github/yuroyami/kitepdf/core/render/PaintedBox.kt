package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * What was painted into a box, as pixels, for a canvas that writes a format without the paint
 * itself: a mesh shading in SVG, or a blend mode in XPS. `drawImage(raster.toImageData(), ctm)` on
 * the canvas that the box comes from puts the pixels where the paint would be.
 */
@KiteRawApi
public class PaintedBox(public val raster: KiteRaster, public val ctm: KiteMatrix)

/**
 * Runs [paint] on a canvas of pixels that covers [box] of another canvas, with [pixelsPerUnit]
 * pixels for each unit of that canvas, or fewer where the box is so large that it would take more
 * than [maxPixels]. [paint] gets the matrix from the units of the other canvas to pixels, which goes
 * over the matrix of each draw call: `canvas.fillPath(path, toPixels.concat(ctm), ...)`. Null for an
 * empty box.
 *
 * [host] is asked for the outlines of text in a host font, as [KiteCanvas.hostGlyphOutline] says.
 */
@KiteRawApi
public fun paintBox(
    box: KiteRectangle,
    pixelsPerUnit: Double,
    maxPixels: Int = 16_000_000,
    host: KiteCanvas? = null,
    paint: (canvas: KiteCanvas, toPixels: KiteMatrix) -> Unit,
): PaintedBox? {
    val b = box.normalized()
    val w = b.right - b.left
    val h = b.top - b.bottom
    if (!(w > 0.0 && h > 0.0) || !(w * h).isFiniteNumber()) return null
    var scale = pixelsPerUnit
    if (w * scale * h * scale > maxPixels) scale = sqrt(maxPixels / (w * h))
    // Whole pixels: the box grows to the next one, at its far sides.
    val pw = ceil(w * scale - 1e-6).toInt().coerceIn(1, maxPixels)
    val ph = ceil(h * scale - 1e-6).toInt().coerceIn(1, maxPixels / pw)
    val canvas = KiteRasterCanvas(pw, ph, host?.let { c -> { text, spec -> c.hostGlyphOutline(text, spec) } })
    paint(canvas, KiteMatrix(scale, 0.0, 0.0, scale, -b.left * scale, -b.bottom * scale))
    val coveredW = pw / scale
    val coveredH = ph / scale
    // Row 0 is at the smallest y, whichever way y runs, and an image has its first row at v = 1.
    return PaintedBox(canvas.toRaster(), KiteMatrix(coveredW, 0.0, 0.0, -coveredH, b.left, b.bottom + coveredH))
}

private fun Double.isFiniteNumber(): Boolean = !isNaN() && !isInfinite()
