package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import io.github.yuroyami.kitepdf.render.DefaultColorSpaces

/**
 * One place where a page draws an image, as the file holds it (ISO 32000-1, 8.9.5): see
 * [PdfPage.images]. Its data is read when [encoded] or [toRgba] asks for it, not before.
 */
public class PdfPageImage internal constructor(
    private val document: PdfDocument,
    private val stream: PdfStream,
    private val colorSpaces: Map<String, KiteColorSpace>,
    /** The image object, equal for each place that draws the same image, or null for an inline image (8.9.7). */
    public val reference: PdfReference?,
    /**
     * Maps the unit square of the image, whose top row is at `y = 1`, into the user space of the
     * page, so `matrix.a` is the width in points of an upright image.
     */
    public val matrix: KiteMatrix,
) {
    /** The width in pixels (`/Width`). */
    public val width: Int = size("Width")

    /** The height in pixels (`/Height`). */
    public val height: Int = size("Height")

    /** Whether the image is a stencil (`/ImageMask`): one bit a pixel, which the page paints in its fill colour (8.9.6.2). */
    public val isStencil: Boolean = stream.dict.getBoolean("ImageMask", document) == true

    /**
     * The bits of one component of a pixel (`/BitsPerComponent`): 1 for a stencil. When the entry is
     * missing, it is the 1 of a fax or JBIG2 image (Table 89), and else 8, as a JPEG 2000 image may leave it out.
     */
    public val bitsPerComponent: Int = if (isStencil) 1 else stream.dict.getInt("BitsPerComponent", document)?.toInt()
        ?: if (lastFilter() in BILEVEL) 1 else 8

    /**
     * The family of the colour space (8.6.3), such as `DeviceRGB`, `ICCBased` or `Indexed`, or null
     * for a stencil and for a JPEG 2000 image that leaves it to its own data.
     */
    public val colorSpace: String? = if (isStencil) null else family(stream.dict["ColorSpace"])

    /** The filter that the data of the image is stored in, under any others. */
    private fun lastFilter(): String? = when (val f = missingAsNull { stream.dict["Filter"]?.resolve(document) }) {
        is PdfName -> f.value
        is PdfArray -> (missingAsNull { f.lastOrNull()?.resolve(document) } as? PdfName)?.value
        else -> null
    }

    private fun size(key: String): Int = stream.dict.getInt(key, document)?.takeIf { it in 1..Int.MAX_VALUE }?.toInt() ?: 0

    private fun family(value: PdfObject?): String? = when (val space = missingAsNull { value?.resolve(document) }) {
        is PdfName -> FAMILIES[space.value] ?: space.value
        is PdfArray -> (missingAsNull { space.firstOrNull()?.resolve(document) } as? PdfName)?.let { FAMILIES[it.value] ?: it.value }
        else -> null
    }

    /**
     * The image file that the PDF stores, for a JPEG (`/DCTDecode`) or a JPEG 2000 (`/JPXDecode`)
     * image, or null for any other image. Its colours are the ones of the file on its own: the colour
     * space, the `/Decode` array and the soft mask of the PDF are not in it, so [toRgba] can look
     * different.
     */
    public fun encoded(): Encoded? {
        val format = when (lastFilter()) {
            "DCTDecode", "DCT" -> Format.Jpeg
            "JPXDecode" -> Format.Jpeg2000
            else -> return null
        }
        return runCatching { FilterChain.decodeToTerminal(stream).bytes }.getOrNull()?.let { Encoded(format, it) }
    }

    /**
     * The pixels, decoded: [width] by [height] of them, top row first, four bytes each in the order
     * red, green, blue and alpha, not premultiplied. The soft mask or the mask of the image is the
     * alpha, and a stencil is black where the page would paint it. Null when the image cannot be
     * decoded, or is too large for one array. Each call decodes anew.
     */
    public fun toRgba(): ByteArray? {
        val space = if (isStencil) null else named(stream.dict["ColorSpace"]) ?: DefaultColorSpaces.imageSpace(stream.dict["ColorSpace"], colorSpaces, document)
        document.countImageDecode()
        val image = runCatching { KiteImageData.from(stream, document, RgbColor.BLACK, space) }.getOrNull() ?: return null
        val rgba = image.toRgbaBytes() ?: return null
        if (image.width == width && image.height == height) return rgba
        // A mask finer than its image, or a JPEG whose frame says other than the dictionary: the size of the entries counts.
        if (width == 0 || height == 0 || width.toLong() * height > rgba.size.toLong() * 16) return null
        val out = ByteArray(width * height * 4)
        for (y in 0 until height) {
            val row = (y.toLong() * image.height / height).toInt() * image.width
            for (x in 0 until width) rgba.copyInto(out, 4 * (y * width + x), 4 * (row + (x.toLong() * image.width / width).toInt()), 4 * (row + (x.toLong() * image.width / width).toInt()) + 4)
        }
        return out
    }

    /** The colour space of the resources that an inline image names (8.9.7), or null for another value. */
    private fun named(value: PdfObject?): KiteColorSpace? =
        (value as? PdfName)?.value?.takeIf { it !in FAMILIES && it !in FAMILIES.values }?.let { colorSpaces[it] }

    override fun toString(): String = "PdfPageImage(${width}x$height, $colorSpace, reference=$reference)"

    /** An image file inside a PDF: its [format] and its [bytes]. */
    public class Encoded internal constructor(public val format: Format, public val bytes: ByteArray)

    /** The formats that a PDF stores as whole files. */
    public enum class Format { Jpeg, Jpeg2000 }

    private companion object {
        /** The filters of images with one bit a pixel (7.4.6 and 7.4.7), with the short name of inline images. */
        val BILEVEL = setOf("CCITTFaxDecode", "CCF", "JBIG2Decode")

        /** The short names of inline images (Table 94). */
        val FAMILIES = mapOf("G" to "DeviceGray", "RGB" to "DeviceRGB", "CMYK" to "DeviceCMYK", "I" to "Indexed")
    }
}
