package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.Sha1

/** An image as a file of its own, to put into another document. */
@KiteRawApi
public class KiteImageFile internal constructor(
    public val bytes: ByteArray,
    /** `image/png`, `image/jpeg`, or `image/jp2` for a caller that takes it. */
    public val mediaType: String,
    public val width: Int,
    public val height: Int,
) {
    /** The usual extension of the file, without a dot. */
    public val extension: String get() = when (mediaType) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        else -> "jp2"
    }
}

/**
 * This image as a file that draws the same: what a canvas that writes SVG, XPS or PDF embeds. Null
 * when the image has no pixels, which a canvas shows as a placeholder.
 *
 * A JPEG passes through with the bytes it came in, so nothing is lost and nothing is decoded. Where
 * its samples mean something else here than in the file, because a PDF gives them a colour space, a
 * mask or a tint, or because its orientation turned it, the pixels are encoded again: as a JPEG when they came from a lossy file and none is
 * transparent, else as a PNG. JPEG 2000 passes through when [jpeg2000] says that the format takes it.
 * An image too large to hold in memory as pixels is halved until it is not.
 */
@KiteRawApi
public fun KiteImageData.toImageFile(jpeg2000: Boolean = false): KiteImageFile? {
    if (kind != KiteImageData.Kind.RAW) return null
    val lazy = samples
    if (lazy != null && !lazy.isInk && !lazy.isTurned && (jpeg2000 || !lazy.isJpx) && decode == null && colorKeyMask == null && softMaskAlpha == null &&
        !isImageMask && (resolvedColorSpace === KiteColorSpace.DeviceRGB || resolvedColorSpace === KiteColorSpace.DeviceGray)
    ) {
        // A PDF ignores the profile and the orientation inside its JPEG, and a browser would apply them.
        val bytes = if (lazy.isJpx || lazy.usesProfile) lazy.file else withoutProfile(lazy.file)
        return KiteImageFile(bytes, if (lazy.isJpx) "image/jp2" else "image/jpeg", width, height)
    }
    var shrink = 1
    while (width.toLong() / shrink * (height / shrink) > KITE_DEFAULT_MAX_RASTER_PIXELS) shrink *= 2
    val rgba = toShrunkRgbaBytes(shrink, shrink) ?: return null
    val w = (width + shrink - 1) / shrink
    val h = (height + shrink - 1) / shrink
    var opaque = true
    val argb = IntArray(w * h) { i ->
        val o = i * 4
        val a = rgba[o + 3].toInt() and 0xFF
        if (a != 255) opaque = false
        (a shl 24) or ((rgba[o].toInt() and 0xFF) shl 16) or ((rgba[o + 1].toInt() and 0xFF) shl 8) or (rgba[o + 2].toInt() and 0xFF)
    }
    val bitmap = KiteBitmap(w, h, argb)
    return if (lazy != null && opaque) KiteImageFile(ImageKodec.encodeJpeg(bitmap, RECODED_QUALITY), "image/jpeg", w, h)
    else KiteImageFile(ImageKodec.encodePng(bitmap), "image/png", w, h)
}

/** The quality of a lossy image that has to be encoded again: high enough that the second loss does not show. */
private const val RECODED_QUALITY = 95

/** [jpeg] without the APP1 and APP2 segments, which hold its orientation and its colour profile. As it is when its segments do not add up. */
private fun withoutProfile(jpeg: ByteArray): ByteArray {
    fun u8(i: Int) = jpeg[i].toInt() and 0xFF
    val kept = ArrayList<IntRange>()
    var i = 2
    var from = 0
    while (i + 3 < jpeg.size) {
        if (u8(i) != 0xFF) return jpeg
        val marker = u8(i + 1)
        if (marker == 0xFF) { i++; continue }
        if (marker == 0xDA) break
        if (marker == 0x01 || marker in 0xD0..0xD8) { i += 2; continue }
        val next = i + 2 + ((u8(i + 2) shl 8) or u8(i + 3))
        if (next > jpeg.size) return jpeg
        if (marker == 0xE1 || marker == 0xE2) { kept += from until i; from = next }
        i = next
    }
    if (kept.isEmpty()) return jpeg
    kept += from until jpeg.size
    val out = ByteArray(kept.sumOf { it.last - it.first + 1 })
    var n = 0
    for (r in kept) { jpeg.copyInto(out, n, r.first, r.last + 1); n += r.last - r.first + 1 }
    return out
}

/**
 * The image files of a document under construction, each once however often it is drawn. It keeps
 * no file: [onNew] gets each new one with its number, counted from 0, and writes it.
 */
@KiteRawApi
public class KiteImageFiles(private val jpeg2000: Boolean = false, private val onNew: (index: Int, file: KiteImageFile) -> Unit) {
    private val byIdentity = HashMap<KiteImageIdentity, Int>()
    private val byContent = HashMap<String, Int>()

    /** The number of the file that draws [image], or -1 when the image has no pixels. */
    public fun add(image: KiteImageData): Int = byIdentity.getOrPut(image.bitmapIdentity) {
        val file = image.toImageFile(jpeg2000) ?: return@getOrPut -1
        // Two pages that name one image each decode it into an image of its own, so the content decides.
        val hash = Sha1.hash(file.bytes).decodeToLatin1()
        byContent[hash] ?: byContent.size.also {
            byContent[hash] = it
            onNew(it, file)
        }
    }

    private fun ByteArray.decodeToLatin1(): String = CharArray(size) { (this[it].toInt() and 0xFF).toChar() }.concatToString()
}
