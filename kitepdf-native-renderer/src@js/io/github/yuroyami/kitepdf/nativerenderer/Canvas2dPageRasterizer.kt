package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.rasterGeometry
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlinx.browser.document
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement

/**
 * A page of any format on an HTML canvas of its own, drawn by the browser through [Canvas2dCanvas].
 *
 * ```kotlin
 * val canvas = Canvas2dPageRasterizer.renderToCanvas(doc.pages[0], scale = 2.0)
 * document.body?.appendChild(canvas)
 * ```
 *
 * `toBlob()` or `toDataURL()` of the canvas gives a file.
 */
public object Canvas2dPageRasterizer {

    /**
     * Draws [page] at [scale] pixels per point onto a new canvas of the size that
     * [KitePage.rasterGeometry] gives. A null [background] leaves the canvas transparent. A [theme]
     * draws the page in its colours, on its own paper instead of [background]. An image of more than
     * [maxPixels] pixels throws an [IllegalArgumentException].
     */
    public fun renderToCanvas(
        page: KitePage,
        scale: Double = 1.0,
        background: RgbColor? = RgbColor.WHITE,
        theme: ReaderTheme? = null,
        maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    ): HTMLCanvasElement {
        val geometry = page.rasterGeometry(scale, maxPixels)
        val element = document.createElement("canvas") as HTMLCanvasElement
        element.width = geometry.widthPx
        element.height = geometry.heightPx
        val context = element.getContext("2d") as CanvasRenderingContext2D
        (theme?.background ?: background)?.let { paper ->
            val rgb = paper.opaqueArgb() and 0xFFFFFF
            context.fillStyle = "#" + rgb.toString(16).padStart(6, '0')
            context.fillRect(0.0, 0.0, geometry.widthPx.toDouble(), geometry.heightPx.toDouble())
        }
        val canvas = Canvas2dCanvas(context)
        page.renderTo(theme?.wrap(canvas) ?: canvas, geometry.deviceCtm)
        return element
    }
}
