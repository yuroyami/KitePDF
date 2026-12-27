package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.render.KiteCanvas

/**
 * What the page of a book paints around an outermost `<svg>`, which is a CSS box there. The clip, the
 * mask and the filter of the `<svg>` apply to all of that box and count from its border box (CSS Masking 1,
 * 5.1 and 6.4; Filter Effects 1, 8; #1468).
 *
 * @param border the widths of the border in units of the image: top, right, bottom, left.
 * @param padding those of the padding.
 * @param margin those of the margin.
 * @param reach how far what [paint] draws goes past the border box, such as a shadow.
 * @param content the shape that the drawing is cut to in the space of [contentSpace], for round corners. Null for the plain box.
 * @param contentSpace the space of [content] in that of the canvas.
 * @param paint paints the shadows, the background and the borders.
 */
@KiteRawApi
public class SvgFrame(
    internal val border: List<Double>,
    internal val padding: List<Double>,
    internal val margin: List<Double>,
    internal val reach: List<Double>,
    internal val content: KitePath?,
    internal val contentSpace: KiteMatrix,
    internal val paint: (KiteCanvas) -> Unit,
) {
    /** From the border box to the content box, side by side. */
    internal val inset: List<Double> = border.indices.map { border[it] + padding[it] }

    /** The box [name] of an image [width] by [height], counted from the corner of the border box. An SVG box names a CSS box here (CSS Masking 1, 5.1). */
    internal fun box(name: String?, width: Double, height: Double): SvgBox {
        val w = width + inset[1] + inset[3]
        val h = height + inset[0] + inset[2]
        val by = when (name) {
            "content-box", "fill-box" -> inset
            "padding-box" -> border
            "margin-box" -> margin.map { -it }
            else -> return SvgBox(0.0, 0.0, w, h)
        }
        return SvgBox(by[3], by[0], w - by[1] - by[3], h - by[0] - by[2])
    }
}
