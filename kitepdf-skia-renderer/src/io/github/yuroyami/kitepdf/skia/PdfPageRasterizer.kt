package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.rasterGeometry
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.core.render.RgbColor
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/**
 * Headless raster output for a page of any format using Skia (no Compose). A
 * [PdfPage] has overloads of its own, which draw the same image as those for a
 * [KitePage].
 *
 * Typical use cases:
 *
 *  - Server-side thumbnail / preview generation
 *  - "PDF → PNG" CLI converters
 *  - CI screenshot baselines for visual regression tests
 *  - Embedding rendered PDF previews into non-Compose JVM UIs (AWT, Swing,
 *    JavaFX) by drawing the returned [Image] / [ByteArray] through their
 *    own image APIs.
 *
 * The result is a sRGB raster sized by [KitePage.rasterGeometry] (for a PDF
 * page, rotation, crop box and `/UserUnit` all included), at [scale] device
 * pixels per point. Pass `scale = 2.0` for retina / "2× density" thumbnails.
 */
public object PdfPageRasterizer {

    /**
     * Render [page] into a freshly-allocated Skia [Image]. The caller owns
     * the returned object and should call `close()` (or use [encodeToPng])
     * once done. Skia images hold off-heap memory.
     */
    public fun renderToImage(
        page: PdfPage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
    ): Image = renderToImage(page, scale, background, KITE_DEFAULT_MAX_RASTER_PIXELS)

    /** [renderToImage] with an explicit allocation ceiling. */
    public fun renderToImage(
        page: PdfPage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
        maxPixels: Long,
    ): Image = renderToImage(page, scale, background, theme = null, maxPixels = maxPixels)

    /**
     * Renders a page of any format into a new Skia [Image] at [scale] pixels per point. The caller
     * owns the image and closes it. A [theme] draws the page in its colours, on its own paper
     * instead of [background], where 0 is transparent. An image of more than [maxPixels] pixels
     * throws an [IllegalArgumentException] before it is allocated.
     */
    public fun renderToImage(
        page: KitePage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
        theme: ReaderTheme? = null,
        maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    ): Image {
        val geometry = page.rasterGeometry(scale, maxPixels)
        val surface = Surface.makeRasterN32Premul(geometry.widthPx, geometry.heightPx)
        try {
            val skCanvas = surface.canvas
            val paper = theme?.background?.let(::skiaColor) ?: background
            if (paper != 0) skCanvas.clear(paper)

            val canvas = SkiaCanvas(skCanvas)
            page.renderTo(theme?.wrap(canvas) ?: canvas, geometry.deviceCtm)
            return surface.makeImageSnapshot()
        } finally {
            surface.close()
        }
    }

    /** Convenience: render and return PNG bytes. */
    public fun encodeToPng(
        page: PdfPage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
    ): ByteArray = encodeToPng(page, scale, background, KITE_DEFAULT_MAX_RASTER_PIXELS)

    /** [encodeToPng] with an explicit allocation ceiling. */
    public fun encodeToPng(
        page: PdfPage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
        maxPixels: Long,
    ): ByteArray = encodeToPng(page, scale, background, theme = null, maxPixels = maxPixels)

    /** A page of any format as PNG bytes. The parameters are those of [renderToImage]. */
    public fun encodeToPng(
        page: KitePage,
        scale: Double = 1.0,
        background: Int = Color.WHITE,
        theme: ReaderTheme? = null,
        maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    ): ByteArray {
        val image = renderToImage(page, scale, background, theme, maxPixels)
        try {
            val data = image.encodeToData(EncodedImageFormat.PNG)
                ?: error("Skia: failed to encode page to PNG")
            try {
                return data.bytes
            } finally {
                data.close()
            }
        } finally {
            image.close()
        }
    }

    /** [c] as an opaque ARGB int, the shape a Skia colour is. */
    private fun skiaColor(c: RgbColor): Int {
        fun ch(v: Double) = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
        return (0xFF shl 24) or (ch(c.r) shl 16) or (ch(c.g) shl 8) or ch(c.b)
    }
}
