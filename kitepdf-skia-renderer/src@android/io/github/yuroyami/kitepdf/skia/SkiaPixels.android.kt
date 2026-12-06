package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitepdf.core.render.KiteRaster
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

// Skia premultiplies the straight pixels itself when it draws an UNPREMUL image.

internal actual fun straightRgbaImage(rgba: ByteArray, width: Int, height: Int): Image =
    Image.makeRaster(ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL), rgba, width * 4)

internal actual fun rasterImage(raster: KiteRaster): Image =
    Image.makeRaster(ImageInfo(raster.width, raster.height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), bgraOf(raster.pixels), raster.width * 4)

internal actual fun straightArgbOf(bitmap: Bitmap): IntArray? {
    val info = ImageInfo(bitmap.width, bitmap.height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
    return bitmap.readPixels(info, bitmap.width * 4, 0, 0)?.let(::argbOf)
}

internal actual fun imageCopyOf(bitmap: Bitmap): Image? {
    val info = bitmap.imageInfo
    return bitmap.readPixels(info, info.width * 4, 0, 0)?.let { Image.makeRaster(info, it, info.width * 4) }
}

/** Straight 0xAARRGGBB pixels as the bytes of BGRA_8888. */
private fun bgraOf(argb: IntArray): ByteArray {
    val out = ByteArray(argb.size * 4)
    for (i in argb.indices) {
        val p = argb[i]
        out[4 * i] = p.toByte()
        out[4 * i + 1] = (p ushr 8).toByte()
        out[4 * i + 2] = (p ushr 16).toByte()
        out[4 * i + 3] = (p ushr 24).toByte()
    }
    return out
}

/** The bytes of BGRA_8888 as straight 0xAARRGGBB pixels. */
private fun argbOf(bgra: ByteArray): IntArray = IntArray(bgra.size / 4) { i ->
    (bgra[4 * i].toInt() and 0xFF) or ((bgra[4 * i + 1].toInt() and 0xFF) shl 8) or
        ((bgra[4 * i + 2].toInt() and 0xFF) shl 16) or ((bgra[4 * i + 3].toInt() and 0xFF) shl 24)
}
