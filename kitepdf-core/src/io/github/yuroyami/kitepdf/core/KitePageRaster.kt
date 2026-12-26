package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.standardFaceOutline
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.ReaderTheme
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.encodeAvif
import io.github.yuroyami.kitepdf.core.render.encodeJpeg
import io.github.yuroyami.kitepdf.core.render.encodeJxl
import io.github.yuroyami.kitepdf.core.render.encodePng
import io.github.yuroyami.kitepdf.core.render.encodeWebp
import io.github.yuroyami.kitepdf.core.render.encodeWebpLossless
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil

/**
 * The size of the image of a [KitePage] and the matrix that draws the page onto it, for an app
 * that makes the surface itself: `page.renderTo(canvas, deviceCtm)` on [widthPx] by [heightPx]
 * pixels. [KitePage.rasterGeometry] gives one.
 *
 * @property widthPx the width in device pixels, at least 1.
 * @property heightPx the height in device pixels, at least 1.
 * @property deviceCtm maps the space of the page onto the pixels, from the top left corner with y down.
 */
public data class KiteRasterGeometry(
    public val widthPx: Int,
    public val heightPx: Int,
    public val deviceCtm: KiteMatrix,
)

/**
 * The size and the matrix for an image of this page at [scale] pixels per point, so
 * `scale = dpi / 72.0`. The page box, its rotation and [KitePage.pointsPerUnit] all count, and each
 * side is rounded up to a whole pixel. A PDF page gets the size and the matrix that its own
 * `PdfPage.rasterGeometry` gives.
 *
 * An image of more than [maxPixels] pixels throws an [IllegalArgumentException], because a document
 * can declare a page of any size, and so does a [scale] that is not finite or not above 0.
 */
public fun KitePage.rasterGeometry(
    scale: Double = 1.0,
    maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
): KiteRasterGeometry {
    require(scale.isFinite() && scale > 0.0) { "scale must be finite and > 0" }
    require(maxPixels > 0L) { "maxPixels must be > 0" }
    val effective = scale * pointsPerUnit
    require(effective.isFinite() && effective > 0.0) { "scale multiplied by the page's unit is not a finite number above 0" }
    val width = ceil(displayWidth * effective)
    val height = ceil(displayHeight * effective)
    // A NaN is in no range.
    require(width in 1.0..Int.MAX_VALUE.toDouble() && height in 1.0..Int.MAX_VALUE.toDouble()) {
        "page raster dimensions are invalid or exceed the platform array limit"
    }
    val widthPx = width.toInt()
    val heightPx = height.toInt()
    require(widthPx.toLong() * heightPx <= maxPixels) {
        "page raster is ${widthPx}x$heightPx pixels; limit is $maxPixels pixels"
    }
    // a.concat(b) applies b first.
    return KiteRasterGeometry(widthPx, heightPx, KiteMatrix.scaling(effective, effective).concat(displayToDeviceBase()))
}

/**
 * This page as pixels, drawn in plain Kotlin by [KiteRasterCanvas], so it works for every format on
 * every target, with no graphics library and no UI. The canvas of the platform is faster where there
 * is one. The call blocks while it draws, so make it off the main thread.
 *
 * ```kotlin
 * val png = document.pages[0].toPng(scale = 2.0)
 * val night = document.pages[0].toPng(scale = 2.0, theme = ReaderTheme.Dark)
 * ```
 *
 * An animated image shows the frame that it stands at.
 *
 * @param scale pixels per point, so `dpi / 72.0`. See [rasterGeometry].
 * @param background the colour under the page, or null for a transparent image.
 * @param theme draws the page in the colours of a reader theme, on the paper of the theme instead of [background].
 * @param maxPixels the most pixels that the image may have. A larger one throws an
 *   [IllegalArgumentException] before anything is allocated, as does a side over 65,536 pixels.
 * @param hostOutlines gives the outline of a piece of text in a font that the page does not carry, in
 *   glyph space with 1000 units to the em and y up. Where it gives null, and without it, the bundled
 *   faces of the standard 14 PDF fonts draw the text. They cover the Latin script, so a character that
 *   they lack stays blank.
 * @param cancellation stops the drawing once it reads true. The image then holds what was drawn so
 *   far, so do not use it.
 */
public fun KitePage.toRaster(
    scale: Double = 1.0,
    background: RgbColor? = RgbColor.WHITE,
    theme: ReaderTheme? = null,
    maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
    cancellation: KiteCancellation? = null,
): KiteRaster {
    val geometry = rasterGeometry(scale, maxPixels)
    val canvas = KiteRasterCanvas(
        geometry.widthPx, geometry.heightPx,
        { text, spec -> hostOutlines?.invoke(text, spec) ?: standardFaceOutline(text, spec) }, maxPixels,
    )
    (theme?.background ?: background)?.let { canvas.clear(it) }
    val target = theme?.wrap(canvas) ?: canvas
    if (cancellation == null) renderTo(target, geometry.deviceCtm) else renderTo(target, geometry.deviceCtm, cancellation)
    return canvas.toRaster()
}

/** This page as a PNG file. The parameters are those of [toRaster]. */
public fun KitePage.toPng(
    scale: Double = 1.0,
    background: RgbColor? = RgbColor.WHITE,
    theme: ReaderTheme? = null,
    maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
    cancellation: KiteCancellation? = null,
): ByteArray = toRaster(scale, background, theme, maxPixels, hostOutlines, cancellation).encodePng()

/**
 * This page as a JPEG file of [quality] from 1 to 100. JPEG has no alpha, so the page always has a
 * [background]. The other parameters are those of [toRaster].
 */
public fun KitePage.toJpeg(
    scale: Double = 1.0,
    quality: Int = 90,
    background: RgbColor = RgbColor.WHITE,
    theme: ReaderTheme? = null,
    maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
    cancellation: KiteCancellation? = null,
): ByteArray {
    require(quality in 1..100) { "quality must be from 1 to 100, not $quality" }
    return toRaster(scale, background, theme, maxPixels, hostOutlines, cancellation).encodeJpeg(quality)
}

/**
 * This page as a WebP file of [quality] from 0 to 100, or without loss when [lossless], which leaves
 * [quality] unused. A side can have at most 16,383 pixels, and a longer one throws an
 * [IllegalArgumentException]. The other parameters are those of [toRaster], but the call ends with a
 * [CancellationException] once [cancellation] reads true.
 */
public fun KitePage.toWebp(
    scale: Double = 1.0,
    quality: Int = 80,
    lossless: Boolean = false,
    background: RgbColor? = RgbColor.WHITE,
    theme: ReaderTheme? = null,
    maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
    cancellation: KiteCancellation? = null,
): ByteArray {
    require(quality in 0..100) { "quality must be from 0 to 100, not $quality" }
    return toRaster(scale, background, theme, maxPixels, hostOutlines, cancellation)
        .let { if (lossless) it.encodeWebpLossless(cancellation) else it.encodeWebp(quality, cancellation) }
}

/**
 * This page as an AVIF file of [quality] from 0 to 100. This takes the longest of all formats. The
 * other parameters are those of [toRaster], but the call ends with a [CancellationException] once
 * [cancellation] reads true.
 */
public fun KitePage.toAvif(
    scale: Double = 1.0,
    quality: Int = 50,
    background: RgbColor? = RgbColor.WHITE,
    theme: ReaderTheme? = null,
    maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
    cancellation: KiteCancellation? = null,
): ByteArray {
    require(quality in 0..100) { "quality must be from 0 to 100, not $quality" }
    return toRaster(scale, background, theme, maxPixels, hostOutlines, cancellation)
        .encodeAvif(quality, cancellation)
}

/**
 * This page as a JPEG XL file of [quality] from 0 to 100. The other parameters are those of
 * [toRaster], but the call ends with a [CancellationException] once [cancellation] reads true.
 */
public fun KitePage.toJxl(
    scale: Double = 1.0,
    quality: Int = 90,
    background: RgbColor? = RgbColor.WHITE,
    theme: ReaderTheme? = null,
    maxPixels: Long = KITE_DEFAULT_MAX_RASTER_PIXELS,
    hostOutlines: ((text: String, fontSpec: FontSpec) -> KitePath?)? = null,
    cancellation: KiteCancellation? = null,
): ByteArray {
    require(quality in 0..100) { "quality must be from 0 to 100, not $quality" }
    return toRaster(scale, background, theme, maxPixels, hostOutlines, cancellation)
        .encodeJxl(quality, cancellation)
}
