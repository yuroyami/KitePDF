package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.KiteColorSpace
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageSource
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.encodeJpeg
import io.github.yuroyami.kitepdf.core.render.profileBytes
import io.github.yuroyami.kitepdf.core.render.toImageSource
import io.github.yuroyami.kitepdf.core.render.toShrunkRgbaBytes
import kotlin.math.abs

/** An image of the file. A stencil takes the fill colour of the state that draws it. */
internal class ImageXObject(val reference: PdfReference, val isStencil: Boolean, val hasAlpha: Boolean)

/**
 * Writes the images of a drawing as image XObjects (ISO 32000-1, 8.9.5). A JPEG and a JPEG 2000 file
 * go in as they are, and so do samples in a colour space that a PDF can name again. Everything else
 * goes in as the RGB that it draws.
 */
internal object DrawingImages {

    /**
     * [image] as an object, or null when it has no pixels, which a canvas draws as a placeholder.
     * [jpegQuality] is for an image that the drawing itself made out of something else. [shared] makes
     * an object of a part.
     */
    fun write(image: KiteImageData, jpegQuality: Int?, shared: (PdfObject) -> PdfReference): ImageXObject? {
        if (image.kind == KiteImageData.Kind.JPEG) return refusedJpeg(image, shared)
        val source = image.toImageSource()
        val written = (if (source != null && jpegQuality == null) asItIs(image, source, shared) else null)
            ?: pixels(image, jpegQuality ?: if (image.encodedBytes.isNotEmpty()) RECODED_QUALITY else null, shared)
            ?: return null
        return ImageXObject(shared(written), image.isImageMask && "ImageMask" in written.dict.map, "SMask" in written.dict.map)
    }

    /** A JPEG that KitePDF cannot decode, which another reader may show. */
    private fun refusedJpeg(image: KiteImageData, shared: (PdfObject) -> PdfReference): ImageXObject? {
        val header = JpegHeader.read(image.encodedBytes) ?: return null
        val space = deviceSpace(header.components) ?: return null
        val dict = dictionary(header.width, header.height, 8, image.interpolate)
        dict["ColorSpace"] = PdfName(space)
        image.decode?.takeIf { it.size == header.components * 2 }?.let { dict["Decode"] = pdfNumbers(*it) }
        dict["Filter"] = PdfName("DCTDecode")
        return ImageXObject(shared(PdfStreams.raw(image.encodedBytes, dict)), isStencil = false, hasAlpha = false)
    }

    private fun dictionary(width: Int, height: Int, bits: Int, interpolate: Boolean): LinkedHashMap<String, PdfObject> {
        val dict = LinkedHashMap<String, PdfObject>()
        dict["Type"] = PdfName("XObject")
        dict["Subtype"] = PdfName("Image")
        dict["Width"] = PdfInt(width.toLong())
        dict["Height"] = PdfInt(height.toLong())
        dict["BitsPerComponent"] = PdfInt(bits.toLong())
        if (interpolate) dict["Interpolate"] = pdfTrue
        return dict
    }

    private fun deviceSpace(components: Int): String? = when (components) {
        1 -> "DeviceGray"
        3 -> "DeviceRGB"
        4 -> "DeviceCMYK"
        else -> null
    }

    /* The file or the samples that the image was read from. */

    private fun asItIs(image: KiteImageData, source: KiteImageSource, shared: (PdfObject) -> PdfReference): PdfStream? {
        val dict = dictionary(source.width, source.height, source.bitsPerComponent, image.interpolate)
        if (image.isImageMask) {
            // The reader takes any /Decode that starts at 1 as the inverted one (8.9.6.2).
            dict["ImageMask"] = pdfTrue
            if (image.decode?.firstOrNull() == 1.0) dict["Decode"] = pdfNumbers(1.0, 0.0)
            val rows = rowBytes(source.width, 1, 1)
            return exactly(source.readSamples() ?: return null, rows * source.height)?.let { stream(it, rows, 0, dict) }
        }
        val space = image.resolvedColorSpace ?: return null
        if (!masks(image, source, space, dict, shared)) return null
        val file = source.file
        if (file != null) {
            val name = if (file.profile != null) icc(file.profile!!, file.componentCount, shared) else {
                // An RGB image can come from a file with one component, which stays a file with one.
                if (space.componentCount == file.componentCount) named(space, shared) ?: return null else PdfName(deviceSpace(file.componentCount)!!)
            }
            // A JPEG 2000 file in its own container names its colour space itself (7.4.9).
            if (!file.isJpeg2000 || name !is PdfName || file.componentCount == 4 || !isBoxed(file.bytes)) dict["ColorSpace"] = name
            if (file.isJpeg2000) {
                dict["Filter"] = PdfName("JPXDecode")
            } else {
                image.decode?.let { dict["Decode"] = pdfNumbers(*it) }
                dict["Filter"] = PdfName("DCTDecode")
                if (file.componentCount == 4) file.colorTransform?.let { dict["DecodeParms"] = PdfDictionary(linkedMapOf("ColorTransform" to PdfInt(it.toLong()))) }
            }
            return PdfStreams.raw(file.bytes, dict)
        }
        val name = named(space, shared) ?: return null
        val rows = rowBytes(source.width, source.componentCount, source.bitsPerComponent)
        if (rows * source.height > Int.MAX_VALUE) return null
        val samples = exactly(source.readSamples() ?: return null, rows * source.height) ?: return null
        // A /Matte is a colour of the space of the image (Table 146), so that space stays.
        val plain = image.decode == null && image.softMaskMatte == null && image.colorKeyMask == null && source.bitsPerComponent == 8
        if (plain && space === KiteColorSpace.DeviceRGB) return colours(samples, source.width, source.height, dict)
        if (plain && space === KiteColorSpace.DeviceGray) return grays(samples, source.width, source.height, dict)
        dict["ColorSpace"] = name
        image.decode?.let { dict["Decode"] = pdfNumbers(*it) }
        return stream(samples, rows, if (source.bitsPerComponent == 8 && space !is KiteColorSpace.Indexed) source.componentCount else 0, dict)
    }

    private fun isBoxed(jp2: ByteArray): Boolean = jp2.size > 12 && jp2[4] == 'j'.code.toByte() && jp2[5] == 'P'.code.toByte()

    private fun rowBytes(width: Int, components: Int, bits: Int): Long = (width.toLong() * components * bits + 7) / 8

    /** The first [size] bytes, or null when there are fewer. */
    private fun exactly(samples: ByteArray, size: Long): ByteArray? =
        if (samples.size.toLong() == size) samples else if (samples.size > size) samples.copyOf(size.toInt()) else null

    /** Puts the soft mask or the colour key of [image] into [dict]. False when a PDF cannot say it with these samples. */
    private fun masks(image: KiteImageData, source: KiteImageSource, space: KiteColorSpace, dict: LinkedHashMap<String, PdfObject>, shared: (PdfObject) -> PdfReference): Boolean {
        image.colorKeyMask?.let { key ->
            if (key.size != 2 * space.componentCount) return false
            dict["Mask"] = PdfArray(key.map { PdfInt(it.toLong()) })
        }
        val alpha = image.softMaskAlpha ?: return true
        val w = image.softMaskWidth
        val h = image.softMaskHeight
        val matte = image.softMaskMatte?.let { c ->
            // The samples were blended with the matte, one alpha to a pixel, and the matte is known as RGB only (11.6.5.3).
            if (w != source.width || h != source.height || space !== KiteColorSpace.DeviceRGB) return false
            pdfNumbers(c.r, c.g, c.b)
        }
        if (w <= 0 || h <= 0 || alpha.size < w.toLong() * h) return false
        softMask(alpha, w, h, image.interpolate, matte, shared)?.let { dict["SMask"] = it }
        return true
    }

    private fun softMask(alpha: ByteArray, w: Int, h: Int, interpolate: Boolean, matte: PdfArray?, shared: (PdfObject) -> PdfReference): PdfReference? {
        if (matte == null && (0 until w * h).all { alpha[it].toInt() == -1 }) return null
        val dict = dictionary(w, h, 8, interpolate)
        matte?.let { dict["Matte"] = it }
        return shared(grays(exactly(alpha, w.toLong() * h) ?: return null, w, h, dict))
    }

    /** [space] as an object of a PDF, or null when a canvas is not told enough of it to write it again. */
    private fun named(space: KiteColorSpace, shared: (PdfObject) -> PdfReference): PdfObject? = when (space) {
        KiteColorSpace.DeviceGray -> PdfName("DeviceGray")
        KiteColorSpace.DeviceRGB -> PdfName("DeviceRGB")
        KiteColorSpace.DeviceCMYK -> PdfName("DeviceCMYK")
        is KiteColorSpace.IccBased -> space.profileBytes?.let { icc(it, space.componentCount, shared) }
        else -> null
    }

    private fun icc(profile: ByteArray, components: Int, shared: (PdfObject) -> PdfReference): PdfObject = PdfArray(
        listOf(
            PdfName("ICCBased"),
            shared(PdfStreams.flate(profile, linkedMapOf("N" to PdfInt(components.toLong()), "Alternate" to PdfName(deviceSpace(components) ?: "DeviceRGB")))),
        ),
    )

    /* The pixels that the image draws. */

    private fun pixels(image: KiteImageData, jpegQuality: Int?, shared: (PdfObject) -> PdfReference): PdfStream? {
        var shrink = 1
        while (image.width.toLong() / shrink * (image.height / shrink) > KITE_DEFAULT_MAX_RASTER_PIXELS) shrink *= 2
        val rgba = image.toShrunkRgbaBytes(shrink, shrink) ?: return null
        val w = (image.width + shrink - 1) / shrink
        val h = (image.height + shrink - 1) / shrink
        val alpha = ByteArray(w * h) { rgba[it * 4 + 3] }
        val dict = dictionary(w, h, 8, image.interpolate)
        softMask(alpha, w, h, image.interpolate, null, shared)?.let { dict["SMask"] = it }
        if (jpegQuality != null) {
            val argb = IntArray(w * h) { i -> (0xFF shl 24) or ((rgba[i * 4].toInt() and 0xFF) shl 16) or ((rgba[i * 4 + 1].toInt() and 0xFF) shl 8) or (rgba[i * 4 + 2].toInt() and 0xFF) }
            val jpeg = KiteRaster(w, h, argb).encodeJpeg(jpegQuality)
            dict["ColorSpace"] = PdfName(deviceSpace(JpegHeader.read(jpeg)?.components ?: 3) ?: "DeviceRGB")
            dict["Filter"] = PdfName("DCTDecode")
            return PdfStreams.raw(jpeg, dict)
        }
        return colours(ByteArray(w * h * 3) { rgba[it / 3 * 4 + it % 3] }, w, h, dict)
    }

    /** RGB samples in the smallest form that holds them all: grey, a palette (8.6.6.3), or RGB. */
    private fun colours(rgb: ByteArray, w: Int, h: Int, dict: LinkedHashMap<String, PdfObject>): PdfStream {
        val n = w * h
        fun color(i: Int) = ((rgb[i * 3].toInt() and 0xFF) shl 16) or ((rgb[i * 3 + 1].toInt() and 0xFF) shl 8) or (rgb[i * 3 + 2].toInt() and 0xFF)
        val palette = LinkedHashMap<Int, Int>()
        var gray = true
        var last = -1
        for (i in 0 until n) {
            val c = color(i)
            if (c == last) continue
            last = c
            if (gray && (c ushr 16 != (c and 0xFF) || (c ushr 8 and 0xFF) != (c and 0xFF))) gray = false
            if (palette.size <= 256) palette.getOrPut(c) { palette.size }
            if (!gray && palette.size > 256) break
        }
        if (gray) return grays(ByteArray(n) { rgb[it * 3] }, w, h, dict)
        if (palette.size > 256) {
            dict["ColorSpace"] = PdfName("DeviceRGB")
            return stream(rgb, w * 3L, 3, dict)
        }
        return indexed(w, h, palette, "DeviceRGB", dict) { palette.getValue(color(it)) }
    }

    /** Grey samples, one byte each. Black and white take a bit, and a few levels a palette. */
    private fun grays(gray: ByteArray, w: Int, h: Int, dict: LinkedHashMap<String, PdfObject>): PdfStream {
        val used = BooleanArray(256)
        for (v in gray) used[v.toInt() and 0xFF] = true
        val levels = (0..255).filter { used[it] }
        // A soft mask is always DeviceGray (Table 145), so its few levels have to be evenly spaced to take fewer bits.
        val bits = intArrayOf(1, 2, 4).firstOrNull { b -> levels.all { it % (255 / ((1 shl b) - 1)) == 0 } }
        dict["ColorSpace"] = PdfName("DeviceGray")
        if (bits == null) return stream(gray, w.toLong(), 1, dict)
        val step = 255 / ((1 shl bits) - 1)
        dict["BitsPerComponent"] = PdfInt(bits.toLong())
        return stream(packed(w, h, bits) { (gray[it].toInt() and 0xFF) / step }, rowBytes(w, 1, bits), 0, dict)
    }

    private fun indexed(w: Int, h: Int, palette: Map<Int, Int>, base: String, dict: LinkedHashMap<String, PdfObject>, indexOf: (Int) -> Int): PdfStream {
        val table = ByteArrayBuilder(palette.size * 3)
        for (c in palette.keys) { table.append((c ushr 16).toByte()); table.append((c ushr 8).toByte()); table.append(c.toByte()) }
        val bits = if (palette.size <= 2) 1 else if (palette.size <= 4) 2 else if (palette.size <= 16) 4 else 8
        dict["ColorSpace"] = PdfArray(listOf(PdfName("Indexed"), PdfName(base), PdfInt(palette.size - 1L), PdfString(table.toByteArray())))
        dict["BitsPerComponent"] = PdfInt(bits.toLong())
        return stream(packed(w, h, bits, indexOf), rowBytes(w, 1, bits), 0, dict)
    }

    private fun packed(w: Int, h: Int, bits: Int, value: (Int) -> Int): ByteArray {
        if (bits == 8) return ByteArray(w * h) { value(it).toByte() }
        val row = rowBytes(w, 1, bits).toInt()
        val out = ByteArray(row * h)
        for (y in 0 until h) for (x in 0 until w) {
            val at = y * row + x * bits / 8
            out[at] = (out[at].toInt() or (value(y * w + x) shl (8 - bits - x * bits % 8))).toByte()
        }
        return out
    }

    /**
     * The compressed stream of [samples]. With [pixelBytes], each row is also tried as the difference
     * from its neighbours (7.4.4.4), which photographs and gradients take well and flat colours do not.
     */
    private fun stream(samples: ByteArray, row: Long, pixelBytes: Int, dict: LinkedHashMap<String, PdfObject>): PdfStream {
        val rowBytes = row.toInt()
        val rows = if (rowBytes == 0) 0 else samples.size / rowBytes
        var data: ByteArray? = null
        if (pixelBytes > 0 && rows > 1) {
            // A large image is judged by some rows out of its middle, so that it is compressed once.
            val judged = if (samples.size > JUDGED_BYTES) {
                val some = (JUDGED_BYTES / rowBytes).coerceIn(1, rows)
                samples.copyOfRange((rows - some) / 2 * rowBytes, ((rows - some) / 2 + some) * rowBytes)
            } else samples
            val plain = Zlib.encode(judged)
            val filtered = Zlib.encode(predicted(judged, rowBytes, pixelBytes))
            if (filtered.size < plain.size) {
                data = if (judged === samples) filtered else Zlib.encode(predicted(samples, rowBytes, pixelBytes))
                dict["DecodeParms"] = PdfDictionary(
                    linkedMapOf("Predictor" to PdfInt(15), "Colors" to PdfInt(pixelBytes.toLong()), "Columns" to PdfInt(rowBytes.toLong() / pixelBytes)),
                )
            } else if (judged === samples) data = plain
        }
        dict["Filter"] = PdfName("FlateDecode")
        return PdfStreams.raw(data ?: Zlib.encode(samples), dict)
    }

    /** [samples] with the PNG filter before each row whose differences are the smallest, as the PNG specification advises (12.8). */
    private fun predicted(samples: ByteArray, rowBytes: Int, pixelBytes: Int): ByteArray {
        val rows = samples.size / rowBytes
        val out = ByteArray(rows * (rowBytes + 1))
        val tries = Array(5) { ByteArray(rowBytes) }
        for (y in 0 until rows) {
            val at = y * rowBytes
            val sums = LongArray(5)
            for (x in 0 until rowBytes) {
                val v = samples[at + x].toInt() and 0xFF
                val left = if (x >= pixelBytes) samples[at + x - pixelBytes].toInt() and 0xFF else 0
                val up = if (y > 0) samples[at - rowBytes + x].toInt() and 0xFF else 0
                val corner = if (y > 0 && x >= pixelBytes) samples[at - rowBytes + x - pixelBytes].toInt() and 0xFF else 0
                for (f in 0 until 5) {
                    val d = (v - when (f) { 0 -> 0; 1 -> left; 2 -> up; 3 -> (left + up) / 2; else -> paeth(left, up, corner) }).toByte()
                    tries[f][x] = d
                    sums[f] += abs(d.toInt()).toLong()
                }
            }
            var best = 0
            for (f in 1 until 5) if (sums[f] < sums[best]) best = f
            out[y * (rowBytes + 1)] = best.toByte()
            tries[best].copyInto(out, y * (rowBytes + 1) + 1)
        }
        return out
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val pa = abs(b - c)
        val pb = abs(a - c)
        val pc = abs(a + b - 2 * c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }

    /** The quality of a photograph that has to be encoded again: high enough that the second loss does not show. */
    private const val RECODED_QUALITY = 95
    private const val JUDGED_BYTES = 1 shl 20
}
