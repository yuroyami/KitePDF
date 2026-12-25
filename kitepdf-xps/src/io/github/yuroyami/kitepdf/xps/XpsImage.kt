package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.contentUuid
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.encodeJpeg
import io.github.yuroyami.kitepdf.core.render.paintBox
import io.github.yuroyami.kitepdf.core.render.KiteImageFile
import io.github.yuroyami.kitepdf.core.render.toImageFile

/**
 * A picture to put on a page. A PNG, a JPEG and a TIFF go into the document as they are; every other
 * format that KitePDF decodes, such as WebP or GIF, becomes a PNG. Use one object for every place
 * that shows the picture: the document holds it once.
 */
public class XpsImage internal constructor(
    internal val bytes: ByteArray,
    internal val extension: String,
    /** The width in pixels. */
    public val width: Int,
    /** The height in pixels. */
    public val height: Int,
) {
    internal val mediaType: String get() = when (extension) { "png" -> "image/png"; "jpg" -> "image/jpeg"; else -> "image/tiff" }

    /** The part it goes to. The same picture always has the same name. */
    internal val part: String by lazy { "Resources/Images/${contentUuid(bytes)}.$extension" }

    /** The width and height of a pixel in units of 1/96 inch, by the density that a reader finds in the file (ECMA-388, 13.4.1). */
    internal val unitX: Double
    internal val unitY: Double

    init {
        val (x, y) = imageDpi(bytes)
        unitX = 96.0 / x
        unitY = 96.0 / y
    }

    public companion object {
        /**
         * Reads a picture file.
         *
         * A photo that its EXIF tag turns comes out upright, which takes a new encoding, as a JPEG in
         * CMYK does, whose colours readers of XPS disagree on.
         *
         * @throws IllegalArgumentException when it cannot be decoded.
         */
        public fun of(bytes: ByteArray): XpsImage {
            val type = imageType(bytes)
            // XPS takes the samples as they are stored, and the turn is lost.
            val turned = type == "jpg" && isTurnedJpeg(bytes)
            val decoded = KiteImageData.fromEncodedImage(bytes, applyOrientation = turned)
            requireNotNull(decoded) { "The picture cannot be decoded" }
            if (type != null && !turned && (type != "jpg" || jpegComponents(bytes) != 4)) return XpsImage(withPlainDensity(bytes, type), type, decoded.width, decoded.height)
            return of(requireNotNull(decoded.toImageFile()) { "The picture cannot be decoded" })
        }

        /** The file of an image, as a JPEG of [quality] when that is not null, the image is no JPEG and nothing shows through it. */
        internal fun of(file: KiteImageFile, quality: Int? = null): XpsImage {
            val raster = if (quality == null || file.extension == "jpg") null else KiteImageData.fromEncodedImage(file.bytes)?.let { image ->
                val (w, h) = file.width.toDouble() to file.height.toDouble()
                paintBox(KiteRectangle(0.0, 0.0, w, h), 1.0, Int.MAX_VALUE) { canvas, toPixels -> canvas.drawImage(image, toPixels.concat(KiteMatrix(w, 0.0, 0.0, -h, 0.0, h)), 1.0) }?.raster
            }
            if (quality != null && raster != null && raster.width == file.width && raster.height == file.height && raster.pixels.all { it ushr 24 == 255 }) {
                return XpsImage(withPlainDensity(raster.encodeJpeg(quality), "jpg"), "jpg", file.width, file.height)
            }
            return XpsImage(withPlainDensity(file.bytes, file.extension), file.extension, file.width, file.height)
        }
    }
}

/** The extension of a format that XPS takes (ECMA-388, 9.1.5), or null for another. */
private fun imageType(b: ByteArray): String? = when {
    b.size < 12 -> null
    b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "png"
    b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "jpg"
    b[0] == 'I'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 42.toByte() -> "tif"
    b[0] == 'M'.code.toByte() && b[1] == 'M'.code.toByte() && b[3] == 42.toByte() -> "tif"
    else -> null
}

private fun ByteArray.at16(i: Int): Int = ((this[i].toInt() and 0xFF) shl 8) or (this[i + 1].toInt() and 0xFF)

/** Calls [use] with the marker, the start and the end of each segment before the pixels of a JPEG. */
private inline fun jpegSegments(b: ByteArray, use: (marker: Int, from: Int, to: Int) -> Unit) {
    var i = 2
    while (i + 4 <= b.size && b[i] == 0xFF.toByte()) {
        val marker = b[i + 1].toInt() and 0xFF
        if (marker == 0xFF) { i++; continue }
        if (marker == 0xDA || marker == 0xD9) return
        val to = i + 2 + b.at16(i + 2)
        if (to > b.size || to < i + 4) return
        use(marker, i, to)
        i = to
    }
}

/** How many inks or colours a JPEG has: 1, 3 or 4. */
private fun jpegComponents(b: ByteArray): Int {
    jpegSegments(b) { marker, from, to ->
        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC && to - from >= 10) return b[from + 9].toInt()
    }
    return 3
}

private fun isExif(b: ByteArray, from: Int, to: Int): Boolean = to - from >= 18 && b.decodeToString(from + 4, from + 8) == "Exif"

private fun isTurnedJpeg(b: ByteArray): Boolean {
    jpegSegments(b) { marker, from, to ->
        if (marker != 0xE1 || !isExif(b, from, to)) return@jpegSegments
        val base = from + 10
        val little = b[base] == 'I'.code.toByte()
        fun u16(i: Int) = if (little) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else b.at16(i)
        val directory = base + if (little) u16(base + 4) else u16(base + 6)
        if (directory + 2 > to) return false
        for (n in 0 until u16(directory)) {
            val entry = directory + 2 + n * 12
            if (entry + 12 > to) return false
            if (u16(entry) == 0x0112) return u16(entry + 8) in 2..8
        }
    }
    return false
}

/**
 * The file without what it says about its density, so that every reader takes a pixel as 1/96 inch.
 * The `Viewbox` of a brush is in those units, and readers disagree on which of two densities in one
 * file counts. A TIFF has one place for it, and stays as it is.
 */
private fun withPlainDensity(b: ByteArray, type: String): ByteArray {
    val dropped = ArrayList<IntRange>()
    var density = -1
    when (type) {
        "jpg" -> jpegSegments(b) { marker, from, to ->
            // Exif, and the block of Photoshop with its resolution (8BIM 0x03ED).
            if (marker == 0xE1 || marker == 0xED) dropped += from until to
            if (marker == 0xE0 && to - from >= 18 && b.decodeToString(from + 4, from + 8) == "JFIF") density = from + 11
        }
        "png" -> {
            var i = 8
            while (i + 12 <= b.size) {
                val size = (b.at16(i) shl 16) or b.at16(i + 2)
                if (size < 0 || size > b.size - i - 12) break
                val name = b.decodeToString(i + 4, i + 8)
                if (name == "pHYs") dropped += i until i + 12 + size
                if (name == "IDAT") break
                i += 12 + size
            }
        }
        else -> return b
    }
    if (dropped.isEmpty() && density < 0) return b
    val source = b.copyOf()
    // One dot to the inch in both directions would be a density too. Unit 1 and 96 dots says what the default is.
    if (density >= 0) byteArrayOf(1, 0, 96, 0, 96).copyInto(source, density)
    if (dropped.isEmpty()) return source
    val out = ByteArray(source.size - dropped.sumOf { it.last - it.first + 1 })
    var from = 0
    var at = 0
    for (r in dropped) { source.copyInto(out, at, from, r.first); at += r.first - from; from = r.last + 1 }
    source.copyInto(out, at, from, source.size)
    return out
}
