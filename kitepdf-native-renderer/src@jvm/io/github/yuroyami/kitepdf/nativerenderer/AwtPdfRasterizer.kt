package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.rasterGeometry
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * Headless raster output using AWT + ImageIO: no Skia, no Compose, no
 * native binaries beyond what the JDK already ships. Perfect for:
 *
 *  - CI / server-side PDF → PNG / JPEG conversion
 *  - Embedded thumbnails inside JavaFX / Swing apps
 *  - "I just need a BufferedImage" use cases
 *
 * Each call takes a page of any format as a [KitePage], and a [PdfPage] through an overload of its
 * own, which draws the same image.
 */
public object AwtPdfRasterizer {

    /** Render with the default allocation ceiling. */
    public fun renderToImage(
        page: PdfPage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
    ): BufferedImage = renderToImage(page, scale, background, KITE_DEFAULT_MAX_RASTER_PIXELS)

    /** Render with an explicit allocation ceiling. */
    public fun renderToImage(
        page: PdfPage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
        maxPixels: Long,
    ): BufferedImage = renderToImage(page, scale, background, theme = null, maxPixels = maxPixels)

    /**
     * Renders a page of any format at [scale] pixels per point. A [theme] draws the page in its
     * colours, on its own paper instead of [background]. An image of more than [maxPixels] pixels
     * throws an [IllegalArgumentException] before it is allocated.
     */
    public fun renderToImage(
        page: KitePage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
        theme: ReaderTheme? = null,
        maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    ): BufferedImage {
        val geometry = page.rasterGeometry(scale, maxPixels)
        val w = geometry.widthPx
        val h = geometry.heightPx
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.color = theme?.let { Color(it.background.opaqueArgb()) } ?: background
            g.fillRect(0, 0, w, h)
            // Top-level clip = the surface: offscreen passes (soft masks) size
            // their buffers from g.clip, and image graphics report no device bounds.
            g.clip = java.awt.Rectangle(0, 0, w, h)
            val canvas = AwtCanvas(g)
            page.renderTo(theme?.wrap(canvas) ?: canvas, geometry.deviceCtm)
        } finally {
            g.dispose()
        }
        return img
    }

    /** Returns PNG bytes ready to write to disk / a network response. */
    public fun encodeToPng(
        page: PdfPage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
    ): ByteArray = encodeToPng(page, scale, background, KITE_DEFAULT_MAX_RASTER_PIXELS)

    /** Returns PNG bytes with an explicit allocation ceiling. */
    public fun encodeToPng(
        page: PdfPage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
        maxPixels: Long,
    ): ByteArray = encodeToPng(page, scale, background, theme = null, maxPixels = maxPixels)

    /** A page of any format as PNG bytes. The parameters are those of [renderToImage]. */
    public fun encodeToPng(
        page: KitePage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
        theme: ReaderTheme? = null,
        maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    ): ByteArray {
        val img = renderToImage(page, scale, background, theme, maxPixels)
        val baos = ByteArrayOutputStream()
        ImageIO.write(img, "png", baos)
        return baos.toByteArray()
    }

    /** Returns JPEG bytes. Quality is JDK default; tweak with custom ImageWriter when needed. */
    public fun encodeToJpeg(
        page: PdfPage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
    ): ByteArray = encodeToJpeg(page, scale, background, KITE_DEFAULT_MAX_RASTER_PIXELS)

    /** Returns JPEG bytes with an explicit allocation ceiling. */
    public fun encodeToJpeg(
        page: PdfPage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
        maxPixels: Long,
    ): ByteArray = encodeToJpeg(page, scale, background, theme = null, maxPixels = maxPixels)

    /**
     * A page of any format as JPEG bytes, in the JDK's default quality. The parameters are those
     * of [renderToImage].
     */
    public fun encodeToJpeg(
        page: KitePage,
        scale: Double = 1.0,
        background: Color = Color.WHITE,
        theme: ReaderTheme? = null,
        maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    ): ByteArray {
        // JPEG doesn't support alpha; force opaque RGB.
        val src = renderToImage(page, scale, background, theme, maxPixels)
        val rgb = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB)
        val g = rgb.createGraphics()
        try {
            g.drawImage(src, 0, 0, null)
        } finally {
            g.dispose()
        }
        val baos = ByteArrayOutputStream()
        ImageIO.write(rgb, "jpg", baos)
        return baos.toByteArray()
    }
}
