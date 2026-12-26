package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * What an image was read from, for a canvas that writes a PDF. A PDF has the image model that
 * [KiteImageData] comes from (ISO 32000-1, 8.9.5), so it can take the file or the samples as they
 * are, with the colour space, the `/Decode` array and the masks that [KiteImageData] names. Other
 * formats take a [KiteImageFile].
 */
@KiteRawApi
public class KiteImageSource internal constructor(
    /** The width of the samples, which is less than that of the image when its mask is finer. */
    public val width: Int,
    /** The height of the samples. */
    public val height: Int,
    public val bitsPerComponent: Int,
    /** How many components a sample of [readSamples] has: those of the colour space of the image, and 1 for a stencil. */
    public val componentCount: Int,
    /** The JPEG or JPEG 2000 file, or null when the samples came from no such file or mean something else than it says. */
    public val file: Encoded?,
    private val read: () -> ByteArray?,
) {
    /** An encoded image with what its headers do not say. */
    @KiteRawApi
    public class Encoded internal constructor(
        public val bytes: ByteArray,
        /** True for a JPEG 2000 image, false for a JPEG. */
        public val isJpeg2000: Boolean,
        /** 1, 3 or 4. */
        public val componentCount: Int,
        /** The `/ColorTransform` that a PDF gave a JPEG of four components, or null. */
        public val colorTransform: Int?,
        /** The ICC profile in a JPEG that applies to its samples. A PDF ignores it there and takes it as a colour space. */
        public val profile: ByteArray?,
    )

    /** The samples, packed to bytes at the end of each row. Decodes the file when there is one. */
    public fun readSamples(): ByteArray? = read()
}

/** What this image was read from, or null when it has no pixels or its colour space is not known. */
@KiteRawApi
public fun KiteImageData.toImageSource(): KiteImageSource? {
    if (kind != KiteImageData.Kind.RAW || width <= 0 || height <= 0) return null
    val space = resolvedColorSpace
    if (space == null && !isImageMask) return null
    val components = space?.componentCount ?: 1
    val layer = ink
    if (layer != null) return KiteImageSource(layer.width, layer.height, 8, layer.components, fileFor(space)) { layer.samples }
    return KiteImageSource(width, height, bitsPerComponent, components, fileFor(space)) { pixelBytes }
}

private fun KiteImageData.fileFor(space: KiteColorSpace?): KiteImageSource.Encoded? {
    val encoded = samples ?: original ?: return null
    // A PDF ignores the orientation in the file, so only the turned samples draw upright there (#1451).
    if (space == null || encoded.isTurned) return null
    val profile = if (encoded.usesProfile) runCatching { ImageKodec.probe(encoded.file).colorProfile?.icc }.getOrNull() else null
    val components = when {
        encoded.isInk -> 4
        encoded.isJpx -> if (encoded.colorSpace == "DeviceGray") 1 else 3
        else -> jpegComponents(encoded.file)
    }
    // A JPEG of four components without a space of its own was read as RGB, which only the pixels say.
    val fits = components == space.componentCount || (components == 1 && space === KiteColorSpace.DeviceRGB && decode == null && colorKeyMask == null)
    return if (fits) KiteImageSource.Encoded(encoded.file, encoded.isJpx, components, encoded.colorTransform, profile) else null
}

/** The component count in the frame header of [jpeg], or 0. */
private fun jpegComponents(jpeg: ByteArray): Int {
    fun u8(i: Int) = jpeg[i].toInt() and 0xFF
    var i = 2
    while (i + 9 < jpeg.size) {
        if (u8(i) != 0xFF) { i++; continue }
        val marker = u8(i + 1)
        if (marker == 0xFF) { i++; continue }
        if (marker == 0x01 || marker in 0xD0..0xD8) { i += 2; continue }
        if (marker == 0xD9 || marker == 0xDA) return 0
        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) return u8(i + 9)
        i += 2 + ((u8(i + 2) shl 8) or u8(i + 3))
    }
    return 0
}

/** The identity of the image, equal for equal pixels: what a canvas that writes a file keys the images by that it has written. */
@KiteRawApi
public val KiteImageData.contentIdentity: KiteImageIdentity get() = bitmapIdentity

/** The ICC profile of this colour space, or null when its colours convert through an intent that the profile does not say. */
@KiteRawApi
public val KiteColorSpace.IccBased.profileBytes: ByteArray? get() = fileBytes
