package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kitecanvas.pixels.PixelLayout
import io.github.yuroyami.kitecanvas.pixels.converted
import io.github.yuroyami.kitecanvas.pixels.skia.toPixelBuffer
import io.github.yuroyami.kitecanvas.pixels.skia.toSkiaImage
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image

internal actual fun straightRgbaImage(rgba: ByteArray, width: Int, height: Int): Image =
    PixelBuffer.ofBytes(rgba, width, height, PixelLayout.RgbaBytes, AlphaKind.Straight).toSkiaImage()

internal actual fun rasterImage(raster: KiteRaster): Image =
    PixelBuffer.ofInts(raster.pixels, raster.width, raster.height, AlphaKind.Straight).toSkiaImage()

internal actual fun straightArgbOf(bitmap: Bitmap): IntArray? =
    runCatching { bitmap.toPixelBuffer().converted(PixelLayout.ArgbInt, AlphaKind.Straight).ints }.getOrNull()

internal actual fun imageCopyOf(bitmap: Bitmap): Image? = runCatching { bitmap.toPixelBuffer().toSkiaImage() }.getOrNull()
