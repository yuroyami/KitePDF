package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.standardFaceOutline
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
 * Text in a host font takes its outlines from [hostOutlines], and from the bundled faces of the
 * standard 14 fonts where that gives none, as [io.github.yuroyami.kitepdf.core.font.OutlineFonts] does.
 */
@KiteRawApi
public fun paintBox(
    box: KiteRectangle,
    pixelsPerUnit: Double,
    maxPixels: Int = 16_000_000,
    hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null,
    paint: (canvas: KiteCanvas, toPixels: KiteMatrix) -> Unit,
): PaintedBox? {
    val grid = PixelGrid.of(box, pixelsPerUnit, maxPixels) ?: return null
    val canvas = grid.canvas(hostOutlines)
    paint(canvas, grid.toPixels)
    return PaintedBox(canvas.toRaster(), grid.imageMatrix(0.0, 0.0, grid.width, grid.height))
}

/** The pixels that cover a box of a canvas without pixels. */
internal class PixelGrid private constructor(private val left: Double, private val low: Double, private val scale: Double, val width: Int, val height: Int) {

    /** From the units of the canvas to pixels. Row 0 is at the smallest y, whichever way y runs. */
    val toPixels: KiteMatrix = KiteMatrix(scale, 0.0, 0.0, scale, -left * scale, -low * scale)

    fun canvas(hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)?): KiteRasterCanvas =
        KiteRasterCanvas(width, height) { text, spec -> hostOutlines?.invoke(text, spec) ?: standardFaceOutline(text, spec) }

    /** The `ctm` of an image that covers [w] by [h] pixels from column [x] of row [y]. An image has its first row at v = 1. */
    fun imageMatrix(x: Double, y: Double, w: Int, h: Int): KiteMatrix = KiteMatrix(w / scale, 0.0, 0.0, -h / scale, left + x / scale, low + (y + h) / scale)

    companion object {
        fun of(box: KiteRectangle, pixelsPerUnit: Double, maxPixels: Int): PixelGrid? {
            val b = box.normalized()
            val w = b.right - b.left
            val h = b.top - b.bottom
            if (!(w > 0.0 && h > 0.0) || !(w * h).isFinite()) return null
            var scale = pixelsPerUnit
            if (w * scale * h * scale > maxPixels) scale = sqrt(maxPixels / (w * h))
            // Whole pixels: the box grows to the next one, at its far sides.
            val pw = ceil(w * scale - 1e-6).toInt().coerceIn(1, maxPixels)
            val ph = ceil(h * scale - 1e-6).toInt().coerceIn(1, maxPixels / pw)
            return PixelGrid(b.left, b.bottom, scale, pw, ph)
        }
    }
}
