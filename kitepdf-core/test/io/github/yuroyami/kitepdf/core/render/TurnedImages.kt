package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageMetadata
import io.github.yuroyami.imagekodec.KiteBitmap

/** An EXIF block that holds nothing but [orientation], 1 to 8 (tag 274 of TIFF 6.0, big-endian). */
internal fun turnedBy(orientation: Int): ImageMetadata = ImageMetadata {
    exif = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
}

/** A smooth picture that differs from each of its turns and mirrors. */
internal fun lopsidedPicture(width: Int, height: Int): KiteBitmap = KiteBitmap(width, height, IntArray(width * height) { i ->
    val x = i % width
    val y = i / width
    val r = x * 255 / width
    val g = y * 255 / height
    val b = if (x < width / 2 && y < height / 2) 200 else 40
    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
})
