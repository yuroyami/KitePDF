package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList

/**
 * A canvas whose drawing becomes a page of a PDF. The origin is the top left corner and y runs down,
 * [width] by [height] points, so a draw call with the identity matrix draws in points.
 *
 * [PdfBuilder.drawnPage] is the short way to one. This is the long way, for drawing that a block
 * cannot hold, such as a `suspend` layout:
 *
 * ```kotlin
 * val canvas = builder.newPageCanvas(400.0, 300.0)
 * chart.drawOn(canvas)
 * builder.addPage(canvas)
 * ```
 *
 * The canvas keeps what it is given and writes it when the page is added. Shapes, text, gradients,
 * images, transparency groups and soft masks go into the file as what they are, and text can be
 * searched and copied. A [KiteCanvas.rasterStep] works on pixels, so its result is an image.
 */
public class PdfCanvas internal constructor(
    /** The width of the page in points. */
    public val width: Double,
    /** The height of the page in points. */
    public val height: Double,
    internal val list: KiteDisplayList,
) : KiteCanvas by list {
    internal companion object {
        fun of(width: Double, height: Double, options: PdfDrawingOptions, scale: Double = 1.0): PdfCanvas {
            requireSize(width, height)
            return PdfCanvas(width, height, KiteDisplayList(KiteRectangle(0.0, 0.0, width, height), options.pixelsPerPoint * scale, options.hostOutlines))
        }

        fun requireSize(width: Double, height: Double): Unit =
            require(width > 0.0 && height > 0.0 && (width + height).isFinite()) { "a page needs a width and a height above 0, got $width by $height" }
    }
}
