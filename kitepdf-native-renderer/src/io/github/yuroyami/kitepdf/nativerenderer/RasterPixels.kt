package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kitecanvas.pixels.PixelLayout
import io.github.yuroyami.kitepdf.core.render.KiteRaster

/** This raster's pixels as a straight ARGB buffer over the same array. Does not copy. */
internal fun KiteRaster.asPixelBuffer(): PixelBuffer = PixelBuffer.ofInts(pixels, width, height, AlphaKind.Straight)

/** Straight RGBA bytes from core, [width] by [height] with no row padding, as a buffer over the same array. Does not copy. */
internal fun straightRgba(rgba: ByteArray, width: Int, height: Int): PixelBuffer =
    PixelBuffer.ofBytes(rgba, width, height, PixelLayout.RgbaBytes, AlphaKind.Straight)
