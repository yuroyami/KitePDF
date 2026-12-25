package io.github.yuroyami.kitepdf.nativerenderer

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.rasterGeometry
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.ReaderTheme

/**
 * Headless rendering on Android. Produces an ARGB_8888 [Bitmap] sized by
 * [KitePage.rasterGeometry] (for a PDF page, rotation, crop box and `/UserUnit` all
 * included), at [scale] device pixels per point. No Compose dependency.
 *
 * It takes a page of any format as a [KitePage], and a [PdfPage] through an
 * overload of its own, which draws the same bitmap.
 *
 * Typical uses:
 *
 *  - Custom View `onDraw(Canvas)` overrides that paint the bitmap onto the
 *    screen.
 *  - Generating cached page thumbnails on disk.
 *  - Pre-rendering pages off the main thread (call from a coroutine on
 *    Dispatchers.Default).
 */
public object AndroidPdfBitmapRenderer {

    /** Render with the default allocation ceiling. */
    public fun renderToBitmap(
        page: PdfPage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
    ): Bitmap = renderToBitmap(page, scale, background, KITE_DEFAULT_MAX_RASTER_PIXELS)

    /** Render with an explicit allocation ceiling. */
    public fun renderToBitmap(
        page: PdfPage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
        maxPixels: Long,
    ): Bitmap = renderToBitmap(page, scale, background, theme = null, maxPixels = maxPixels)

    /**
     * Renders a page of any format at [scale] pixels per point. A [theme] draws the page in its
     * colours, on its own paper instead of [background]. An image of more than [maxPixels] pixels
     * throws an [IllegalArgumentException] before it is allocated.
     */
    public fun renderToBitmap(
        page: KitePage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
        theme: ReaderTheme? = null,
        maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    ): Bitmap {
        val geometry = page.rasterGeometry(scale, maxPixels)
        val bm = Bitmap.createBitmap(geometry.widthPx, geometry.heightPx, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bm)
        canvas.drawColor(theme?.background?.opaqueArgb() ?: background)
        // The canvas knows its bitmap, so a raster step can read the page under it.
        val pdfCanvas = AndroidNativeCanvas(canvas).apply { target = bm }
        page.renderTo(theme?.wrap(pdfCanvas) ?: pdfCanvas, geometry.deviceCtm)
        return bm
    }
}
