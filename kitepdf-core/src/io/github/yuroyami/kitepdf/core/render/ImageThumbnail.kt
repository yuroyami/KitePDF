package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * This image averaged down by a power of two to no fewer than [minHeight] rows, with its colours
 * converted, as an image of its own that keeps nothing of this one. It is averaged down further when
 * it would take over [maxBytes] bytes. Null when the image does not decode.
 */
@KiteRawApi
public fun KiteImageData.thumbnail(minHeight: Int, maxBytes: Int): KiteImageData? {
    fun side(pixels: Int, factor: Int) = (pixels + factor - 1) / factor
    var factor = 1
    while (factor < 256 && (height / (factor * 2) >= minHeight || side(width, factor).toLong() * side(height, factor) * 4 > maxBytes)) factor *= 2
    val rgba = toShrunkRgbaBytes(factor, factor) ?: return null
    val pixels = rgba.size / 4
    val rgb = ByteArray(pixels * 3)
    var opaque = true
    for (i in 0 until pixels) {
        rgba.copyInto(rgb, i * 3, i * 4, i * 4 + 3)
        if (rgba[i * 4 + 3] != 0xFF.toByte()) opaque = false
    }
    val w = side(width, factor)
    val h = side(height, factor)
    return KiteImageData(
        w, h, 8, "DeviceRGB", KiteImageData.Kind.RAW, ByteArray(0), pixelBytes = rgb,
        softMaskAlpha = if (opaque) null else ByteArray(pixels) { rgba[it * 4 + 3] },
        softMaskWidth = if (opaque) 0 else w, softMaskHeight = if (opaque) 0 else h,
        resolvedColorSpace = KiteColorSpace.DeviceRGB, interpolate = interpolate,
    )
}
