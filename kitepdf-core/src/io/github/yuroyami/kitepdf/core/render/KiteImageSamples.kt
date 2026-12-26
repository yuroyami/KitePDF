package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ColorTarget
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.Orientation
import io.github.yuroyami.imagekodec.codec.JpxDecoder
import io.github.yuroyami.kitepdf.core.KiteWarningKind
import io.github.yuroyami.kitepdf.core.kiteWarn

/**
 * The samples of a JPEG or JPEG 2000 image, kept encoded until a draw needs them (#381). A draw
 * decodes them at the size it needs: ImageKodec shrinks a JPEG inside its inverse DCT and
 * drops the finest wavelet levels of a JPEG 2000 image, so the full-size samples never exist
 * for an image drawn smaller than its pixels. Nothing is kept between decodes.
 */
internal class KiteImageSamples private constructor(
    private val bytes: ByteArray,
    /** The width of the full-size samples. */
    val width: Int,
    /** The height of the full-size samples. */
    val height: Int,
    private val jpx: Boolean,
    /** For a JPEG: one grey sample a pixel, else three RGB samples. A JPEG 2000 image decides itself. */
    private val gray: Boolean,
    /** For a four-component JPEG of a PDF: its headers, so that it decodes to four CMYK samples a pixel (#470). */
    private val ink: JpegInk.Layout?,
    /** The colour space the samples come in, `DeviceGray`, `DeviceRGB` or `DeviceCMYK`. */
    val colorSpace: String,
    /** What a JPEG's samples convert to: as stored for a PDF's, sRGB through its profile for a file of its own (#833). */
    private val target: ColorTarget = ColorTarget.Source,
    /** For a JPEG 2000 image: true to decode its components as stored, four CMYK samples a pixel (#808). */
    private val stored: Boolean = false,
    /** True for a JPEG whose EXIF orientation turns it. The samples come out upright, so they differ from those in the file (#1451). */
    val isTurned: Boolean = false,
    /** The name of the file, for a warning. */
    private val name: String? = null,
) {
    /** What a PDF says of a four-component JPEG without an Adobe marker (ISO 32000-1, Table 13), or null. */
    val colorTransform: Int? get() = ink?.colorTransform

    /** The bytes this holds: the encoded image. */
    val encodedSize: Int get() = bytes.size

    /** The encoded image. */
    val file: ByteArray get() = bytes

    /** True for a JPEG 2000 image, false for a JPEG. */
    val isJpx: Boolean get() = jpx

    /** True when the samples are ink, which only the colour space of a PDF turns into colours. */
    val isInk: Boolean get() = colorSpace == "DeviceCMYK"

    /** True when the profile in the file applies to the samples, as a browser applies it. */
    val usesProfile: Boolean get() = target is ColorTarget.Srgb

    /** True when [other] is the very array of the encoded image this holds, so it is not counted twice. */
    fun holds(other: ByteArray): Boolean = other === bytes

    /**
     * True once the data failed to decode. Every reduction reads all of the entropy-coded data,
     * so a file that failed once fails again, and a draw goes straight to its fallback. A race
     * only costs one more decode that fails.
     */
    private var failed = false

    /** The samples with each side divided by [reduction], 1, 2, 4 or 8, or null when they do not decode. */
    fun decode(reduction: Int): Decoded? {
        if (failed) return null
        val decoded = try {
            if (jpx && stored) {
                ImageKodec.decodeJpxComponents(bytes, reduction, cancellationCheck = decodeCheck())
                    .takeIf { it.componentCount == 4 }?.let { Decoded(it.width, it.height, it.samples) }
            } else if (jpx) {
                JpxDecoder.decode(bytes, reduction, cancellationCheck = decodeCheck())?.let { Decoded(it.width, it.height, inSpace(it)) }
            } else if (ink != null) {
                JpegInk.decode(bytes, ink, reduction)
            } else {
                val bitmap = ImageKodec.decodeReduced(bytes, reduction, applyOrientation = isTurned, colorTarget = target, cancellationCheck = decodeCheck())
                Decoded(bitmap.width, bitmap.height, if (gray) bitmap.toGrayBytes() else bitmap.toRgbBytes())
            }
        } catch (cancelled: DecodeCancelled) {
            // A cancelled decode says nothing of the data, so the next draw decodes it again (#905).
            throw cancelled
        } catch (damaged: Exception) {
            kiteWarn(KiteWarningKind.Image) { "${name ?: "an image"}: the ${if (jpx) "JPEG 2000 file" else "JPEG"} of $width by $height pixels does not decode: ${damaged.message}" }
            null
        } catch (outOfMemory: Throwable) {
            // Running out of memory at this size says nothing of the data: a smaller decode may fit.
            return null
        }
        if (decoded == null) failed = true
        return decoded
    }

    /**
     * The samples of [result] in [colorSpace], which the headers gave. They agree for every file
     * whose headers the decoder reads as they say; a file they do not agree on still draws, its
     * grey spread to RGB or its RGB weighed down to grey.
     */
    private fun inSpace(result: JpxDecoder.Result): ByteArray {
        if (result.colorSpace == colorSpace) return result.pixelBytes
        val n = result.width * result.height
        val src = result.pixelBytes
        return if (colorSpace == "DeviceRGB") {
            ByteArray(n * 3) { src[it / 3] }
        } else {
            ByteArray(n) {
                val r = src[it * 3].toInt() and 0xFF
                val g = src[it * 3 + 1].toInt() and 0xFF
                val b = src[it * 3 + 2].toInt() and 0xFF
                ((r * 30 + g * 59 + b * 11 + 50) / 100).toByte()
            }
        }
    }

    class Decoded(val width: Int, val height: Int, val bytes: ByteArray)

    companion object {
        /**
         * [bytes], a JPEG, as samples that decode on demand, or null when its headers name a
         * coding ImageKodec does not decode. Nothing decodes here:
         * a check at an eighth read every entropy-coded byte, about a third of the page's render
         * time, and the draw read them again (#475). A file whose data then fails to decode fails
         * at its first draw, and the image draws as a placeholder (#184). With [ink], the samples
         * are CMYK. With [upright], they come turned by the EXIF orientation of the file (#1451).
         */
        fun jpeg(
            bytes: ByteArray, gray: Boolean, ink: JpegInk.Layout? = null, target: ColorTarget = ColorTarget.Source, upright: Boolean = false,
            name: String? = null,
        ): KiteImageSamples? {
            val info = runCatching { ImageKodec.probe(bytes) }.getOrNull() ?: return null
            if (!info.isDecodable || info.width <= 0 || info.height <= 0) return null
            val space = if (ink != null) "DeviceCMYK" else if (gray) "DeviceGray" else "DeviceRGB"
            val turned = upright && info.orientation != Orientation.Normal
            val width = if (turned) info.displayWidth else info.width
            val height = if (turned) info.displayHeight else info.height
            return KiteImageSamples(bytes, width, height, jpx = false, gray, ink, space, target, isTurned = turned, name = name)
        }

        /**
         * [bytes], a JPEG 2000 image without an opacity channel, as samples that decode on
         * demand, or null when it does not decode or carries opacity. The headers tell whether
         * it comes out grey or RGB, so nothing decodes here, as for a JPEG (#475, #744); a file
         * whose data then fails fails at its first draw. Only when the headers leave the space
         * open does a decode at an eighth tell it.
         */
        fun jpx(bytes: ByteArray): KiteImageSamples? {
            val info = runCatching { ImageKodec.probe(bytes) }.getOrNull() ?: return null
            if (!info.isDecodable || info.width <= 0 || info.height <= 0 || info.hasAlpha) return null
            val space = jpxDecodedSpace(bytes) ?: run {
                val check = decodeOrNull { JpxDecoder.decode(bytes, 8, cancellationCheck = decodeCheck()) } ?: return null
                if (check.alpha != null) return null
                check.colorSpace
            }
            return KiteImageSamples(bytes, info.width, info.height, jpx = true, gray = false, ink = null, space)
        }

        /**
         * [bytes], a JPEG 2000 image of four components, as its stored samples that decode on
         * demand, CMYK, or null when its headers give another count. The decoder's own colour
         * stage would turn the fourth component into opacity or convert the ink to RGB, so these
         * skip it, and the PDF's `/ColorSpace` reads them (ISO 32000-1, 8.9.5.2, #808).
         */
        fun jpxCmyk(bytes: ByteArray): KiteImageSamples? {
            if (jpxComponentCount(bytes) != 4) return null
            val info = runCatching { ImageKodec.probe(bytes) }.getOrNull() ?: return null
            if (!info.isDecodable || info.width <= 0 || info.height <= 0) return null
            return KiteImageSamples(bytes, info.width, info.height, jpx = true, gray = false, ink = null, "DeviceCMYK", stored = true)
        }
    }
}
