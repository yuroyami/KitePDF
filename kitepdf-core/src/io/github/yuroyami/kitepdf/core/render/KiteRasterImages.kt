package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kitepdf.core.KiteCancellation
import kotlin.coroutines.cancellation.CancellationException

/** These pixels as an image that a canvas draws, smoothed when it is scaled. */
public fun KiteRaster.toImageData(): KiteImageData = KiteBitmap(width, height, pixels.copyOf()).toKiteImageData()

/** These pixels as a PNG file, with their alpha. */
public fun KiteRaster.encodePng(): ByteArray = ImageKodec.encodePng(KiteBitmap(width, height, pixels))

/**
 * These pixels as a JPEG file of [quality] from 1 to 100. JPEG has no alpha, so each pixel is
 * first drawn over black, as a browser does for `toDataURL('image/jpeg')`.
 */
public fun KiteRaster.encodeJpeg(quality: Int): ByteArray {
    val opaque = IntArray(pixels.size) { i ->
        val p = pixels[i]
        val a = p ushr 24
        if (a == 255) p else {
            val r = ((p ushr 16 and 255) * a + 127) / 255
            val g = ((p ushr 8 and 255) * a + 127) / 255
            val b = ((p and 255) * a + 127) / 255
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    return ImageKodec.encodeJpeg(KiteBitmap(width, height, opaque), quality.coerceIn(1, 100))
}

/**
 * These pixels as a lossy WebP file of [quality] from 0 to 100, with their alpha. A side can have at
 * most 16,383 pixels, and a longer one throws an [IllegalArgumentException]. The call ends with a
 * [CancellationException] once [cancellation] reads true.
 */
public fun KiteRaster.encodeWebp(quality: Int, cancellation: KiteCancellation? = null): ByteArray =
    ImageKodec.encodeWebp(KiteBitmap(width, height, pixels), quality.coerceIn(0, 100), cancellation.check())

/**
 * These pixels as a WebP file without loss, with their alpha. A side can have at most 16,384 pixels,
 * and a longer one throws an [IllegalArgumentException]. The call ends with a [CancellationException]
 * once [cancellation] reads true.
 */
public fun KiteRaster.encodeWebpLossless(cancellation: KiteCancellation? = null): ByteArray =
    ImageKodec.encodeWebpLossless(KiteBitmap(width, height, pixels), cancellationCheck = cancellation.check())

/**
 * These pixels as an AVIF file of [quality] from 0 to 100, with their alpha. This takes the longest of
 * all formats. The call ends with a [CancellationException] once [cancellation] reads true.
 */
public fun KiteRaster.encodeAvif(quality: Int = 50, cancellation: KiteCancellation? = null): ByteArray =
    ImageKodec.encodeAvif(KiteBitmap(width, height, pixels), quality.coerceIn(0, 100), cancellation.check())

/**
 * These pixels as a JPEG XL file of [quality] from 0 to 100, with their alpha. The call ends with a
 * [CancellationException] once [cancellation] reads true.
 */
public fun KiteRaster.encodeJxl(quality: Int = 90, cancellation: KiteCancellation? = null): ByteArray =
    ImageKodec.encodeJxl(KiteBitmap(width, height, pixels), quality.coerceIn(0, 100), cancellation.check())

/** What ImageKodec calls while it encodes: it throws once this reads true. */
private fun KiteCancellation?.check(): (() -> Unit)? =
    this?.let { { if (it.isCancelled()) throw CancellationException("the image encode was cancelled") } }
