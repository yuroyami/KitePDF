package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.imagekodec.ImageKodec

/**
 * What the header of an image file says, read without decoding the image. The first few kilobytes
 * are enough for every format but TIFF, which can keep its directory at the end.
 */
@KiteRawApi
public class KiteImageInfo private constructor(
    /** The width in pixels as the image is shown, so after its EXIF orientation. */
    public val width: Int,
    /** The height in pixels as the image is shown, so after its EXIF orientation. */
    public val height: Int,
    /** The media type, such as `image/jpeg`. */
    public val mediaType: String,
    /** Whether pixels can be transparent. */
    public val hasAlpha: Boolean,
    /** Whether it has more than one frame. The start of a file does not always tell. */
    public val isAnimated: Boolean,
) {
    /** The usual extension of a file of this type, without a dot, such as `jpg`. */
    public val extension: String get() = KiteMediaType.extensionOf(mediaType) ?: "bin"

    @KiteRawApi
    public companion object {
        /** The header of the image file that starts with [bytes], or null for anything else and for a damaged one. */
        public fun of(bytes: ByteArray): KiteImageInfo? {
            val info = ImageKodec.probeOrNull(bytes) ?: return null
            if (info.displayWidth <= 0 || info.displayHeight <= 0) return null
            return KiteImageInfo(info.displayWidth, info.displayHeight, KiteMediaType.ofBytes(bytes) ?: return null, info.hasAlpha, info.isAnimated)
        }

        /**
         * Whether [start], the first bytes of an image file, does not hold the EXIF orientation that
         * the file has further on, so that a size read from it can be the one of the picture on its
         * side (#1456). A WebP keeps its `EXIF` chunk behind the picture data, and a flag in its
         * `VP8X` chunk announces it (RFC 9649, 2.7). False for a whole file. The other formats
         * have no such flag, and their orientation usually comes before the pixels.
         */
        public fun orientationFollows(start: ByteArray): Boolean {
            if (start.size < 21 || start.decodeToString(0, 4) != "RIFF" || start.decodeToString(8, 16) != "WEBPVP8X") return false
            if ((start[20].toInt() and 0x08) == 0) return false
            // The RIFF size counts what follows it.
            val whole = 8L + (0..3).fold(0L) { n, i -> n or ((start[4 + i].toLong() and 0xFF) shl (8 * i)) }
            return start.size < whole
        }
    }
}
