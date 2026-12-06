package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitepdf.core.render.KiteRaster
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image

// The raw-pixel hand-off of the canvas. KiteCanvas has no Skia hand-off for Android, so Android keeps its own.

/** Straight RGBA bytes, [width] by [height] with no row padding, as a Skia image. Throws when Skia refuses them. */
internal expect fun straightRgbaImage(rgba: ByteArray, width: Int, height: Int): Image

/** The straight ARGB pixels of [raster] as a Skia image. Throws when Skia refuses them. */
internal expect fun rasterImage(raster: KiteRaster): Image

/** The pixels of the BGRA_8888 unpremultiplied [bitmap] as straight ARGB, or null when Skia cannot read them. */
internal expect fun straightArgbOf(bitmap: Bitmap): IntArray?

/** A copy of the pixels of the N32 premultiplied [bitmap] as an image, or null when Skia cannot read them. */
internal expect fun imageCopyOf(bitmap: Bitmap): Image?
