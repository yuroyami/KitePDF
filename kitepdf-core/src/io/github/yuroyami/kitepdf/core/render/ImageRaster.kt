package io.github.yuroyami.kitepdf.core.render

import kotlin.math.roundToInt

/**
 * Default allocation ceiling shared by every rasterizing surface in KitePDF:
 * 40 MP already expands to 160 MiB of RGBA, so refuse more before allocating.
 */
public const val KITE_DEFAULT_MAX_RASTER_PIXELS: Long = 40_000_000L

/** Keep the soft-mask remap acceleration from becoming a second huge bitmap. */
private const val MAX_MASK_COLUMN_MAP: Int = 1_000_000

/** The RGBA bytes of one band of rows that [toShrunkRgbaBytes] converts at a time. */
private const val BAND_RGBA_BYTES: Long = 4L * 1024 * 1024

/**
 * Assemble a [Kind.RAW][KiteImageData.Kind.RAW] image's already-decoded samples
 * into a flat RGBA8888 buffer (R,G,B,A per pixel, row-major, no padding) that a
 * platform backend can wrap in a bitmap.
 *
 * Drives every sample through the image's resolved [KiteColorSpace], so it covers:
 *   - DeviceGray / DeviceRGB / DeviceCMYK (PDFium's Adobe CMYK table, [AdobeCmyk])
 *   - Indexed (palette lookup) at any bit depth
 *   - ICCBased / CalGray / CalRGB (device-equivalent fallback)
 *   - 1/2/4/8/16 bits per component, with `/Decode` remapping
 *   - `/ImageMask` stencils tinted by the current fill colour
 *   - `/SMask` and `/Mask` transparency, in both of `/Mask`'s forms
 *
 * An image whose data stops early keeps the rows that are there, and the rest is padding (#1296).
 *
 * Returns null only for things genuinely undecodable here (no pixel data, a
 * colour space that couldn't be resolved) → the caller paints a placeholder.
 */
public fun KiteImageData.toRgbaBytes(): ByteArray? {
    if (packed != null) return unpacked()?.toRgbaBytes()
    val w = width
    val h = height
    if (w <= 0 || h <= 0) return null
    val pixelCountLong = w.toLong() * h.toLong()
    if (pixelCountLong > KITE_DEFAULT_MAX_RASTER_PIXELS) return null
    val pixelCount = pixelCountLong.toInt()

    if (isImageMask) return rasterizeImageMask(w, h)

    val src = pixelBytes ?: return null
    val cs = resolvedColorSpace ?: inferDeviceSpace(src, pixelCount) ?: return null
    val bpc = bitsPerComponent
    when (bpc) {
        1, 2, 4, 8, 16 -> Unit
        else -> return null
    }
    val sourceComponents = if (cs is KiteColorSpace.Indexed) 1 else cs.componentCount
    val sourceRowBytes = packedRowBytes(w, sourceComponents, bpc) ?: return null
    if (src.size.toLong() < sourceRowBytes.toLong() * h) return rgbaOfShortData(src, sourceRowBytes, cs)
    val out = ByteArray(pixelCount * 4)
    val opaque = 0xFF.toByte()

    when {
        // Fast paths for the overwhelmingly common 8-bit device cases (no /Decode).
        decode == null && bpc == 8 && cs === KiteColorSpace.DeviceGray -> {
            val rowBytes = w
            if (src.size.toLong() < rowBytes.toLong() * h) return null
            var i = 0; var o = 0
            repeat(pixelCount) {
                val g = src[i++]; out[o++] = g; out[o++] = g; out[o++] = g; out[o++] = opaque
            }
        }
        decode == null && bpc == 8 && cs === KiteColorSpace.DeviceRGB -> {
            val rowBytes = packedRowBytes(w, 3, 8) ?: return null
            if (src.size.toLong() < rowBytes.toLong() * h) return null
            var i = 0; var o = 0
            repeat(pixelCount) {
                out[o++] = src[i++]; out[o++] = src[i++]; out[o++] = src[i++]; out[o++] = opaque
            }
        }
        // One sample a pixel below 8 bits has at most 16 colours, so each converts once (#477).
        bpc < 8 && sourceComponents == 1 -> {
            if (!unpackFromTable(src, w, h, bpc, sourceRowBytes, cs, out)) return null
        }
        cs is KiteColorSpace.Indexed -> {
            if (!unpackIndexed(src, w, h, bpc, cs, out)) return null
        }
        // An 8-bit grey space, a curve and matrix space and DeviceRGB with /Decode run
        // from tables, so a photo in an ICC or spot space costs a few lookups per pixel
        // instead of a full conversion (#72). DeviceRGB without /Decode took a fast path above.
        bpc == 8 && cs.componentCount == 1 -> unpackGrayTable(src, pixelCount, cs, out)
        bpc == 8 && cs.componentCount == 3 && cs.curveMatrix != null -> unpackCurveMatrix(src, pixelCount, cs, out)
        bpc == 8 && cs === KiteColorSpace.DeviceRGB -> unpackRgbDecode(src, pixelCount, out)
        decode == null && bpc == 8 && cs.componentCount == 4 && cs !is KiteColorSpace.Indexed -> {
            if (!unpackCmyk8(src, pixelCount, cs, out)) return null
        }
        else -> {
            if (!unpackGeneral(src, w, h, bpc, cs, out)) return null
        }
    }
    // The two are mutually exclusive by construction: an image resolves either
    // a colour-key /Mask or an alpha plane (/SMask, or a stencil /Mask), never both.
    applyColorKeyMask(out, cs)
    applySoftMaskAlpha(out)
    unblendMatte(out)
    return out
}

/** Pixels up to which an image is padded even when its data does not fill one row. */
private const val MAX_PADDED_ROW_PIXELS: Long = 1_000_000L

/** Whether [src] holds nothing to draw: no byte, or not one whole row of a large image. */
private fun KiteImageData.nothingIn(src: ByteArray, rowBytes: Int): Boolean =
    src.isEmpty() || (src.size < rowBytes && width.toLong() * height > MAX_PADDED_ROW_PIXELS)

/**
 * [toRgbaBytes] for samples [src] that stop before the last row, as in a scan that was cut short.
 * ISO 32000-1 does not say what a reader does then. The rows that are there draw, as in MuPDF,
 * PDFium and Poppler, and the rest holds [KiteImageData.missingSamples] (#1296). Only the rows with
 * data and one row of padding convert, so the padding never exists as samples.
 */
private fun KiteImageData.rgbaOfShortData(src: ByteArray, rowBytes: Int, space: KiteColorSpace?): ByteArray? {
    if (nothingIn(src, rowBytes)) return null
    val rows = minOf(height.toLong(), (src.size.toLong() + rowBytes - 1) / rowBytes + 1).toInt()
    val out = (rowBand(0, rows, src, rowBytes, space, masked = false).toRgbaBytes() ?: return null).copyOf(width * height * 4)
    val row = width * 4
    for (y in rows until height) out.copyInto(out, y * row, (rows - 1) * row, rows * row)
    if (!isImageMask) {
        applySoftMaskAlpha(out)
        unblendMatte(out)
    }
    return out
}

/** The byte that stands for missing samples. A stencil does not paint where its data is missing. */
private val KiteImageData.padding: Byte
    get() = if (!isImageMask) missingSamples else if (decode != null && decode.size >= 2 && decode[0] == 1.0) 0 else 0xFF.toByte()

/** The bytes of [src] from [from] until [to], with [padding] past its end. */
private fun KiteImageData.paddedRange(src: ByteArray, from: Long, to: Long): ByteArray {
    if (to <= src.size) return src.copyOfRange(from.toInt(), to.toInt())
    val out = ByteArray((to - from).toInt())
    val there = (src.size - from).coerceAtLeast(0).toInt()
    if (there > 0) src.copyInto(out, 0, from.toInt(), src.size)
    out.fill(padding, there)
    return out
}

/**
 * [toRgbaBytes], averaged down by [shrinkX] columns and [shrinkY] rows as [shrinkRgba] does.
 * The image converts a band of rows at a time, so a large scan drawn small never becomes one
 * full-size RGBA array, and the pixel limit applies to the smaller output (#381).
 */
public fun KiteImageData.toShrunkRgbaBytes(shrinkX: Int, shrinkY: Int): ByteArray? =
    toShrunkRgbaBytes(shrinkX, shrinkY, BAND_RGBA_BYTES)

/** [toShrunkRgbaBytes] with bands of about [bandBytes] of RGBA. A test makes them small. */
internal fun KiteImageData.toShrunkRgbaBytes(shrinkX: Int, shrinkY: Int, bandBytes: Long, alphaWeighted: Boolean = true): ByteArray? {
    val fx = shrinkX.coerceAtLeast(1)
    val fy = shrinkY.coerceAtLeast(1)
    if (fx == 1 && fy == 1) return toRgbaBytes()
    if (packed != null) return unpacked()?.toShrunkRgbaBytes(fx, fy, bandBytes, alphaWeighted)
    ink?.let { return shrinkInk(it, fx, fy) }
    // A JPEG or JPEG 2000 image decodes at a reduced size first, and the bands average the rest (#381).
    reducedFor(fx, fy)?.let { (reduced, r) -> return reduced.toShrunkRgbaBytes(fx / r, fy / r, bandBytes, alphaWeighted) }
    val w = width
    val h = height
    if (w <= 0 || h <= 0 || w.toLong() * h > Int.MAX_VALUE) return null
    val outWidth = (w + fx - 1) / fx
    val outHeight = (h + fy - 1) / fy
    if (outWidth.toLong() * outHeight > KITE_DEFAULT_MAX_RASTER_PIXELS) return null
    val src = pixelBytes ?: return null
    // The space and the row size come from the whole image, as toRgbaBytes finds them.
    val space = if (isImageMask) null else resolvedColorSpace ?: inferDeviceSpace(src, w * h) ?: return null
    val components = when {
        isImageMask || space is KiteColorSpace.Indexed -> 1
        else -> space?.componentCount ?: return null
    }
    val rowBytes = packedRowBytes(w, components, if (isImageMask) 1 else bitsPerComponent) ?: return null
    val short = src.size.toLong() < rowBytes.toLong() * h
    if (short && nothingIn(src, rowBytes)) return null
    if (!short) shrinkSamples(src, rowBytes, space, fx, fy, outWidth, outHeight)?.let { return it }
    val out = ByteArray(outWidth * outHeight * 4)
    // Whole blocks of shrinkY rows, so each band averages down as the whole image would.
    val bandRows = (bandBytes / (w.toLong() * 4 * fy)).coerceIn(1L, (h / fy + 1).toLong()).toInt() * fy
    // Every band past the end of short data is the same padding, so it converts once.
    var padded: ByteArray? = null
    var y = 0
    while (y < h) {
        val rows = minOf(bandRows, h - y)
        val past = short && softMaskAlpha == null && rows == bandRows && y.toLong() * rowBytes >= src.size
        val shrunk = padded.takeIf { past } ?: run {
            val band = rowBand(y, rows, src, rowBytes, space).toRgbaBytes() ?: return null
            shrinkRgba(band, w, rows, fx, fy, alphaWeighted)
        }
        if (past) padded = shrunk
        shrunk.copyInto(out, (y / fy) * outWidth * 4)
        y += rows
    }
    return out
}

/**
 * The straight RGBA bitmap a canvas draws with [sampling], of
 * [KiteImageSampling.rasterWidth] by [KiteImageSampling.rasterHeight] pixels.
 * Power-of-two averaging keeps decoding and colour conversion bounded; a filter
 * widened to cover each destination pixel handles the remaining reduction (#626).
 * ISO 32000-1, 8.9.5.3 leaves the interpolation filter to the reader.
 *
 * A same-resolution PDF /SMask without /Matte filters independently of its colour
 * image (11.6.5.3). Embedded opacity, colour keys and matte-corrected colours retain
 * alpha-weighted filtering. Invalid or unsupported samples return null as in [toRgbaBytes].
 */
public fun KiteImageData.toSampledRgbaBytes(sampling: KiteImageSampling): ByteArray? {
    val separate = sampling.targetWidth > 0 && independentSoftMask && ink == null &&
        softMaskWidth == width && softMaskHeight == height
    val rgba = toShrunkRgbaBytes(sampling.shrinkX, sampling.shrinkY, BAND_RGBA_BYTES, alphaWeighted = !separate) ?: return null
    return resampleRgba(
        rgba, sampling.shrunkWidth(width), sampling.shrunkHeight(height),
        sampling.rasterWidth(width), sampling.rasterHeight(height), alphaWeighted = !separate,
    )
}

/**
 * [toShrunkRgbaBytes] for an image whose [ink][KiteImageData.ink] is coarser than its mask (#476).
 * The ink converts to RGBA at its own size, and each output block sums the pixels of the mask's
 * grid, each with its mask alpha and the colour of the ink under it. The result is the ink spread
 * over that grid and then shrunk, as before, but the grid never exists at full size.
 */
private fun KiteImageData.shrinkInk(ink: KiteImageData.InkLayer, fx: Int, fy: Int): ByteArray? {
    val w = width
    val h = height
    val mask = softMaskAlpha ?: return null
    if (softMaskWidth != w || softMaskHeight != h) return null
    val outWidth = (w + fx - 1) / fx
    val outHeight = (h + fy - 1) / fy
    if (outWidth.toLong() * outHeight > KITE_DEFAULT_MAX_RASTER_PIXELS) return null
    // A colour key and an alpha plane never come together, so the ink's colours are all it adds.
    val colours = KiteImageData(
        ink.width, ink.height, 8, colorSpace, kind, ByteArray(0), pixelBytes = ink.samples,
        resolvedColorSpace = resolvedColorSpace, decode = decode, maskFill = maskFill,
    ).toRgbaBytes() ?: return null
    val matte = softMaskMatte?.let { doubleArrayOf(it.r * 255.0, it.g * 255.0, it.b * 255.0) }
    // The ink column under each column of the grid, as KiteImageData spreads the ink.
    val colMap = IntArray(w) { x -> x * ink.width / w }
    val sums = LongArray(outWidth * 4)
    val out = ByteArray(outWidth * outHeight * 4)
    for (oy in 0 until outHeight) {
        val y0 = oy * fy
        val y1 = minOf(h, y0 + fy)
        sums.fill(0)
        for (y in y0 until y1) {
            val inkRow = (y * ink.height / h) * ink.width
            val maskRow = y.toLong() * w
            var x = 0
            var s = 0
            while (x < w) {
                val end = minOf(w, x + fx)
                var r = 0L
                var g = 0L
                var b = 0L
                var a = 0L
                while (x < end) {
                    val m = maskRow + x
                    val alpha = if (m < mask.size) mask[m.toInt()].toInt() and 0xFF else 0xFF
                    val c = (inkRow + colMap[x]) * 4
                    var cr = colours[c].toInt() and 0xFF
                    var cg = colours[c + 1].toInt() and 0xFF
                    var cb = colours[c + 2].toInt() and 0xFF
                    if (matte != null && alpha in 1..254) {
                        cr = unblend(cr, matte[0], alpha)
                        cg = unblend(cg, matte[1], alpha)
                        cb = unblend(cb, matte[2], alpha)
                    }
                    r += cr.toLong() * alpha
                    g += cg.toLong() * alpha
                    b += cb.toLong() * alpha
                    a += alpha
                    x++
                }
                sums[s] += r
                sums[s + 1] += g
                sums[s + 2] += b
                sums[s + 3] += a
                s += 4
            }
        }
        for (ox in 0 until outWidth) {
            val count = (y1 - y0) * (minOf(w, ox * fx + fx) - ox * fx)
            val a = sums[4 * ox + 3]
            val o = (oy * outWidth + ox) * 4
            if (a > 0) {
                out[o] = ((sums[4 * ox] + a / 2) / a).toInt().toByte()
                out[o + 1] = ((sums[4 * ox + 1] + a / 2) / a).toInt().toByte()
                out[o + 2] = ((sums[4 * ox + 2] + a / 2) / a).toInt().toByte()
            }
            out[o + 3] = ((a + count / 2) / count).toInt().toByte()
        }
    }
    return out
}

/** The colour [v] of a sample preblended with matte [m] at [alpha], unblended as [unblendMatte] does. */
private fun unblend(v: Int, m: Double, alpha: Int): Int = (m + (v - m) * 255.0 / alpha).roundToInt().coerceIn(0, 255)

/**
 * [toShrunkRgbaBytes] for an image of one sample a pixel at 1, 2, 4 or 8 bits, without an alpha plane
 * or a colour key, as a scanned page is: the colour of each pixel then depends on its sample alone.
 * [toRgbaBytes] gives the colour of each sample value, and each block sums those colours as
 * [shrinkRgba] sums its pixels. The pixels are the same, without a pass over full-size RGBA, which
 * was half the time of a scanned page (#462). Null when the image does not qualify.
 */
private fun KiteImageData.shrinkSamples(
    src: ByteArray, rowBytes: Int, space: KiteColorSpace?, fx: Int, fy: Int, outWidth: Int, outHeight: Int,
): ByteArray? {
    if (softMaskAlpha != null || colorKeyMask != null) return null
    val bits = if (isImageMask) 1 else bitsPerComponent
    if (bits != 1 && bits != 2 && bits != 4 && bits != 8) return null
    if (!isImageMask && space !is KiteColorSpace.Indexed && space?.componentCount != 1) return null
    if (width.toLong() * bits > Int.MAX_VALUE) return null
    val colours = sampleColours(bits, space) ?: return null
    // The channels of each colour times its alpha, as shrinkRgba weights a pixel, and then the alpha.
    val weighted = LongArray(colours.size) { i ->
        val alpha = colours[i or 3].toLong() and 0xFF
        if (i and 3 == 3) alpha else (colours[i].toLong() and 0xFF) * alpha
    }
    // A 1-bit block of a power-of-two width counts its set bits a byte at a time.
    val ones = if (bits == 1 && fx and (fx - 1) == 0) IntArray(outWidth) else null
    val sums = LongArray(outWidth * 4)
    val out = ByteArray(outWidth * outHeight * 4)
    for (oy in 0 until outHeight) {
        val y0 = oy * fy
        val y1 = minOf(height, y0 + fy)
        if (ones != null) {
            ones.fill(0)
            for (y in y0 until y1) countOnes(src, y * rowBytes, fx, ones)
            // A block of n pixels with k set bits holds n - k pixels of colour 0 and k of colour 1.
            for (ox in 0 until outWidth) {
                val n = (minOf(width, ox * fx + fx) - ox * fx).toLong() * (y1 - y0)
                val k = ones[ox].toLong()
                for (c in 0 until 4) sums[4 * ox + c] = (n - k) * weighted[c] + k * weighted[4 + c]
            }
        } else {
            sums.fill(0)
            for (y in y0 until y1) addSamples(src, y * rowBytes, bits, fx, weighted, sums)
        }
        for (ox in 0 until outWidth) {
            val count = (y1 - y0) * (minOf(width, ox * fx + fx) - ox * fx)
            val a = sums[4 * ox + 3]
            val o = (oy * outWidth + ox) * 4
            if (a > 0) {
                out[o] = ((sums[4 * ox] + a / 2) / a).toInt().toByte()
                out[o + 1] = ((sums[4 * ox + 1] + a / 2) / a).toInt().toByte()
                out[o + 2] = ((sums[4 * ox + 2] + a / 2) / a).toInt().toByte()
            }
            out[o + 3] = ((a + count / 2) / count).toInt().toByte()
        }
    }
    return out
}

/** The RGBA that [toRgbaBytes] gives each of the 2^[bits] sample values of this image, in order. */
private fun KiteImageData.sampleColours(bits: Int, space: KiteColorSpace?): ByteArray? =
    KiteImageData(
        width = 1 shl bits, height = 1, bitsPerComponent = bitsPerComponent, colorSpace = colorSpace, kind = kind,
        encodedBytes = ByteArray(0), pixelBytes = everySample(bits), resolvedColorSpace = space, decode = decode,
        isImageMask = isImageMask, maskFill = maskFill,
    ).toRgbaBytes()

/** Adds the set bits of the 1-bit row at [start] to the block of [fx] pixels that each lies in. [fx] is a power of two. */
private fun KiteImageData.countOnes(src: ByteArray, start: Int, fx: Int, ones: IntArray) {
    val whole = width / 8
    val tail = width % 8
    // The bits of the last byte that lie past the right edge do not count.
    val last = if (tail == 0) 0 else src[start + whole].toInt() and (0xFF shl (8 - tail)) and 0xFF
    if (fx >= 8) {
        val bytesPerBlock = fx / 8
        for (i in 0 until whole) ones[i / bytesPerBlock] += (src[start + i].toInt() and 0xFF).countOneBits()
        if (tail != 0) ones[whole / bytesPerBlock] += last.countOneBits()
        return
    }
    val perByte = 8 / fx
    val mask = (1 shl fx) - 1
    for (i in 0..whole) {
        val b = if (i < whole) src[start + i].toInt() and 0xFF else last
        if (b == 0) continue
        for (j in 0 until minOf(perByte, ones.size - i * perByte)) {
            ones[i * perByte + j] += ((b ushr (8 - fx * (j + 1))) and mask).countOneBits()
        }
    }
}

/** Adds the weighted colour of each sample of the row at [start] to the sums of its block of [fx] pixels. */
private fun KiteImageData.addSamples(src: ByteArray, start: Int, bits: Int, fx: Int, weighted: LongArray, sums: LongArray) {
    val mask = (1 shl bits) - 1
    var x = 0
    var s = 0
    while (x < width) {
        val end = if (fx >= width - x) width else x + fx
        var r = 0L
        var g = 0L
        var b = 0L
        var a = 0L
        while (x < end) {
            val sample = if (bits == 8) {
                src[start + x].toInt() and 0xFF
            } else {
                val bit = x * bits
                (src[start + (bit ushr 3)].toInt() ushr (8 - bits - (bit and 7))) and mask
            }
            val c = 4 * sample
            r += weighted[c]
            g += weighted[c + 1]
            b += weighted[c + 2]
            a += weighted[c + 3]
            x++
        }
        sums[s] += r
        sums[s + 1] += g
        sums[s + 2] += b
        sums[s + 3] += a
        s += 4
    }
}

/**
 * Rows [y] until [y] + [rows] of this image, as an image of their own. The alpha plane is taken
 * at the image's size, with the same resampling that [applySoftMaskAlpha] does for the whole image,
 * or left out without [masked].
 */
private fun KiteImageData.rowBand(
    y: Int, rows: Int, src: ByteArray, rowBytes: Int, space: KiteColorSpace?, masked: Boolean = true,
): KiteImageData {
    val alpha = softMaskAlpha?.takeIf { masked && softMaskWidth > 0 && softMaskHeight > 0 && softMaskWidth.toLong() * softMaskHeight <= Int.MAX_VALUE }
        ?.let { mask ->
            val mw = softMaskWidth
            val mh = softMaskHeight
            ByteArray(width * rows).also { band ->
                var i = 0
                for (row in y until y + rows) {
                    val sameSize = mw == width && mh == height
                    val rowBase = if (sameSize) row.toLong() * width else (row.toLong() * mh / height) * mw
                    for (x in 0 until width) {
                        val index = rowBase + if (sameSize) x.toLong() else x.toLong() * mw / width
                        band[i++] = if (index < mask.size) mask[index.toInt()] else 0xFF.toByte()
                    }
                }
            }
        }
    return KiteImageData(
        width = width, height = rows, bitsPerComponent = bitsPerComponent, colorSpace = colorSpace, kind = kind,
        encodedBytes = encodedBytes, pixelBytes = paddedRange(src, y.toLong() * rowBytes, (y.toLong() + rows) * rowBytes),
        softMaskAlpha = alpha, softMaskWidth = if (alpha != null) width else 0, softMaskHeight = if (alpha != null) rows else 0,
        resolvedColorSpace = space ?: resolvedColorSpace, decode = decode, isImageMask = isImageMask, maskFill = maskFill,
        colorKeyMask = colorKeyMask, softMaskMatte = softMaskMatte.takeIf { masked }, interpolate = interpolate,
    )
}

/**
 * ISO 32000-1, 11.6.5.3: a sample preblended with the matte colour m holds
 * c' = m + a * (c - m), so c = m + (c' - m) / a. The blend is undone on the RGB
 * result, as pdf.js does. A fully transparent pixel keeps its samples.
 */
private fun KiteImageData.unblendMatte(rgba: ByteArray) {
    val matte = softMaskMatte ?: return
    if (softMaskAlpha == null) return
    val m = doubleArrayOf(matte.r * 255.0, matte.g * 255.0, matte.b * 255.0)
    var i = 0
    while (i + 3 < rgba.size) {
        val a = rgba[i + 3].toInt() and 0xFF
        if (a in 1..254) {
            for (c in 0..2) {
                val v = rgba[i + c].toInt() and 0xFF
                rgba[i + c] = unblend(v, m[c], a).toByte()
            }
        }
        i += 4
    }
}

/** Indexed: each sample is a palette index (no normalisation). Any bit depth. */
private fun KiteImageData.unpackIndexed(
    src: ByteArray, w: Int, h: Int, bpc: Int, cs: KiteColorSpace.Indexed, out: ByteArray,
): Boolean {
    val rowBytes = packedRowBytes(w, 1, bpc) ?: return false
    if (src.size.toLong() < rowBytes.toLong() * h) return false
    val opaque = 0xFF.toByte()
    // /Decode for Indexed remaps the sample range to an index range; default is
    // [0, 2^bpc - 1] which is the identity (sample IS the index).
    val maxval = (1 shl bpc) - 1
    val dmin = decode?.getOrNull(0)
    val dmax = decode?.getOrNull(1)
    var o = 0
    for (y in 0 until h) {
        var bit = y.toLong() * rowBytes * 8
        for (x in 0 until w) {
            val sample = readBits(src, bit, bpc); bit += bpc
            val index = if (dmin != null && dmax != null)
                (dmin + sample.toDouble() * (dmax - dmin) / maxval).roundToInt()
            else sample
            val rgb = cs.colorAt(index)
            out[o++] = (rgb.r * 255.0).roundToInt().toByte()
            out[o++] = (rgb.g * 255.0).roundToInt().toByte()
            out[o++] = (rgb.b * 255.0).roundToInt().toByte()
            out[o++] = opaque
        }
    }
    return true
}

/**
 * One sample a pixel at 1, 2 or 4 bits: each of the 2, 4 or 16 sample values converts once,
 * through [unpackIndexed] or [unpackGeneral] as a pixel of it would, and each pixel copies the
 * colour of its sample. The general path converted every pixel through doubles, 8.4 million times
 * for a bilevel Letter page at 300 dpi, and a calibrated space made an [RgbColor] for each (#477).
 */
private fun KiteImageData.unpackFromTable(
    src: ByteArray, w: Int, h: Int, bpc: Int, rowBytes: Int, cs: KiteColorSpace, out: ByteArray,
): Boolean {
    val values = 1 shl bpc
    val colours = ByteArray(values * 4)
    val converted = if (cs is KiteColorSpace.Indexed) {
        unpackIndexed(everySample(bpc), values, 1, bpc, cs, colours)
    } else {
        unpackGeneral(everySample(bpc), values, 1, bpc, cs, colours)
    }
    if (!converted) return false
    val mask = values - 1
    val perByte = 8 / bpc
    var o = 0
    for (y in 0 until h) {
        var i = y * rowBytes
        var x = 0
        while (x < w) {
            val b = src[i++].toInt()
            val end = minOf(w, x + perByte)
            var shift = 8 - bpc
            while (x < end) {
                val c = 4 * ((b ushr shift) and mask)
                out[o++] = colours[c]; out[o++] = colours[c + 1]; out[o++] = colours[c + 2]; out[o++] = colours[c + 3]
                shift -= bpc
                x++
            }
        }
    }
    return true
}

/** Each of the 2^[bits] sample values in order, packed as a row of an image is. */
private fun everySample(bits: Int): ByteArray {
    val values = 1 shl bits
    val samples = ByteArray((values * bits + 7) / 8)
    for (v in 0 until values) {
        val bit = v * bits
        samples[bit / 8] = (samples[bit / 8].toInt() or (v shl (8 - bits - bit % 8))).toByte()
    }
    return samples
}

/** General path: normalise each component to [0,1], apply /Decode, then toRgb. */
private fun KiteImageData.unpackGeneral(
    src: ByteArray, w: Int, h: Int, bpc: Int, cs: KiteColorSpace, out: ByteArray,
): Boolean {
    val comps = cs.componentCount
    if (comps <= 0) return false
    val rowBytes = packedRowBytes(w, comps, bpc) ?: return false
    if (src.size.toLong() < rowBytes.toLong() * h) return false
    val maxval = ((1 shl bpc) - 1).toDouble()
    val compBuf = DoubleArray(comps)
    val range = sampleRanges(cs, comps)
    val opaque = 0xFF.toByte()
    // A tint transform or a calibrated curve costs far more than a lookup, and photographs repeat
    // their colours, so each distinct sample tuple converts once, as MuPDF's colour cache does (#798).
    val cache = if (comps * bpc <= 62 && w.toLong() * h > 64) ColourCache(w.toLong() * h, comps * bpc) else null
    var o = 0
    for (y in 0 until h) {
        var bit = y.toLong() * rowBytes * 8
        for (x in 0 until w) {
            var key = 0L
            for (c in 0 until comps) {
                val sample = readBits(src, bit, bpc); bit += bpc
                key = (key shl bpc) or sample.toLong()
                compBuf[c] = range[2 * c] + sample * (range[2 * c + 1] - range[2 * c]) / maxval
            }
            var packed = cache?.get(key) ?: -1
            if (packed < 0) {
                val rgb = cs.toRgb(compBuf)
                packed = ((rgb.r * 255.0).roundToInt().coerceIn(0, 255) shl 16) or
                    ((rgb.g * 255.0).roundToInt().coerceIn(0, 255) shl 8) or (rgb.b * 255.0).roundToInt().coerceIn(0, 255)
                cache?.put(key, packed)
            }
            out[o++] = (packed shr 16).toByte()
            out[o++] = (packed shr 8).toByte()
            out[o++] = packed.toByte()
            out[o++] = opaque
        }
    }
    return true
}

/**
 * A bounded map from a packed sample tuple to its RGB colour, open addressing over primitive
 * arrays so a lookup allocates nothing. It empties itself when three quarters full, so an image of
 * more distinct colours than it holds still converts each pixel at most once per fill.
 */
private class ColourCache(pixels: Long, keyBits: Int) {
    /**
     * A key of 16 bits or fewer, such as a duotone at 8 bits, indexes a table that holds every tuple,
     * so even an image of noise converts each tuple once.
     */
    private val direct = keyBits <= 16 && pixels >= (1L shl keyBits) / 4

    /** Twice the pixels, so a small image does not pay for the largest table, up to 65,536 slots. */
    private val bits = if (direct) keyBits else (64 - (pixels * 2 - 1).countLeadingZeroBits()).coerceIn(7, 16)
    private val capacity = 1 shl bits
    private val keys = LongArray(if (direct) 0 else capacity)
    private val colours = IntArray(capacity) { -1 }
    private var count = 0

    /** The colour of [key], or -1. */
    fun get(key: Long): Int {
        if (direct) return colours[key.toInt()]
        var i = slot(key)
        while (true) {
            val colour = colours[i]
            if (colour < 0) return -1
            if (keys[i] == key) return colour
            i = (i + 1) and (capacity - 1)
        }
    }

    fun put(key: Long, colour: Int) {
        if (direct) {
            colours[key.toInt()] = colour
            return
        }
        if (count >= capacity / 4 * 3) {
            colours.fill(-1)
            count = 0
        }
        var i = slot(key)
        while (colours[i] >= 0 && keys[i] != key) i = (i + 1) and (capacity - 1)
        if (colours[i] < 0) count++
        keys[i] = key
        colours[i] = colour
    }

    private fun slot(key: Long): Int {
        val mixed = key * -7046029254386353131L
        return (mixed ushr (64 - bits)).toInt()
    }
}

/**
 * An 8-bit four-component image through the integer conversion of its space, DeviceCMYK or
 * a CMYK ICC table, instead of one conversion through doubles for each pixel. A run of
 * equal pixels converts once, as the flat areas of a photograph and a scan often are.
 */
private fun unpackCmyk8(src: ByteArray, pixelCount: Int, cs: KiteColorSpace, out: ByteArray): Boolean {
    if (src.size.toLong() < pixelCount.toLong() * 4) return false
    val opaque = 0xFF.toByte()
    var have = false
    var last = 0
    var rgb = 0
    var i = 0
    var o = 0
    repeat(pixelCount) {
        val c = src[i].toInt() and 0xFF
        val m = src[i + 1].toInt() and 0xFF
        val y = src[i + 2].toInt() and 0xFF
        val k = src[i + 3].toInt() and 0xFF
        i += 4
        val packed = (c shl 24) or (m shl 16) or (y shl 8) or k
        if (!have || packed != last) {
            rgb = cs.cmyk8(c, m, y, k)
            last = packed
            have = true
        }
        out[o++] = (rgb shr 16).toByte()
        out[o++] = (rgb shr 8).toByte()
        out[o++] = rgb.toByte()
        out[o++] = opaque
    }
    return true
}

/**
 * Each component's value at the lowest and the highest sample, as pairs: the
 * `/Decode` entry, else the space's own range. ISO 32000-1, Table 90: that is 0
 * to 100 for Lab lightness (#76).
 */
private fun KiteImageData.sampleRanges(cs: KiteColorSpace, comps: Int): DoubleArray {
    val dec = decode
    return DoubleArray(2 * comps) { i ->
        val c = i / 2
        when {
            dec != null && dec.size >= 2 * (c + 1) -> dec[i]
            i % 2 == 0 -> cs.componentMin(c)
            else -> cs.componentMax(c)
        }
    }
}

/** An 8-bit one-component image through a 256-entry table of the space's own colours. */
private fun KiteImageData.unpackGrayTable(src: ByteArray, pixelCount: Int, cs: KiteColorSpace, out: ByteArray) {
    val range = sampleRanges(cs, 1)
    val table = ByteArray(256 * 3)
    val comp = DoubleArray(1)
    for (s in 0..255) {
        comp[0] = range[0] + s * (range[1] - range[0]) / 255.0
        val rgb = cs.toRgb(comp)
        table[3 * s] = (rgb.r * 255.0).roundToInt().toByte()
        table[3 * s + 1] = (rgb.g * 255.0).roundToInt().toByte()
        table[3 * s + 2] = (rgb.b * 255.0).roundToInt().toByte()
    }
    var o = 0
    for (i in 0 until pixelCount) {
        val t = 3 * (src[i].toInt() and 0xFF)
        out[o++] = table[t]; out[o++] = table[t + 1]; out[o++] = table[t + 2]; out[o++] = 0xFF.toByte()
    }
}

/**
 * An 8-bit image in a curve and matrix space, such as an ICC matrix profile: a
 * table per tone curve, the matrix, then a table of the sRGB encoding. The result
 * matches the full conversion to within one level.
 */
private fun KiteImageData.unpackCurveMatrix(src: ByteArray, pixelCount: Int, cs: KiteColorSpace, out: ByteArray) {
    val model = cs.curveMatrix ?: return
    val range = sampleRanges(cs, 3)
    val lin = Array(3) { c ->
        FloatArray(256) { v -> model.curves[c](range[2 * c] + v * (range[2 * c + 1] - range[2 * c]) / 255.0).toFloat() }
    }
    val m = FloatArray(9) { model.toLinearSrgb[it].toFloat() }
    val encode = SRGB_ENCODE
    val top = (SRGB_ENCODE_STEPS - 1).toFloat()
    var p = 0
    var o = 0
    repeat(pixelCount) {
        val r = lin[0][src[p].toInt() and 0xFF]
        val g = lin[1][src[p + 1].toInt() and 0xFF]
        val b = lin[2][src[p + 2].toInt() and 0xFF]
        p += 3
        for (k in 0 until 3) {
            val v = (m[3 * k] * r + m[3 * k + 1] * g + m[3 * k + 2] * b).coerceIn(0f, 1f)
            out[o++] = encode[(v * top + 0.5f).toInt()]
        }
        out[o++] = 0xFF.toByte()
    }
}

/** An 8-bit DeviceRGB image with a `/Decode` array: one table per component. */
private fun KiteImageData.unpackRgbDecode(src: ByteArray, pixelCount: Int, out: ByteArray) {
    val range = sampleRanges(KiteColorSpace.DeviceRGB, 3)
    val table = Array(3) { c ->
        ByteArray(256) { v -> ((range[2 * c] + v * (range[2 * c + 1] - range[2 * c]) / 255.0).coerceIn(0.0, 1.0) * 255.0).roundToInt().toByte() }
    }
    var p = 0
    var o = 0
    repeat(pixelCount) {
        out[o++] = table[0][src[p++].toInt() and 0xFF]
        out[o++] = table[1][src[p++].toInt() and 0xFF]
        out[o++] = table[2][src[p++].toInt() and 0xFF]
        out[o++] = 0xFF.toByte()
    }
}

/** Linear steps of the sRGB encoding table: fine enough that the steep start stays within a level. */
private const val SRGB_ENCODE_STEPS = 65536

/** The sRGB encoding of linear value i / (steps - 1), as a byte. */
private val SRGB_ENCODE: ByteArray by lazy {
    ByteArray(SRGB_ENCODE_STEPS) { (srgbEncode(it / (SRGB_ENCODE_STEPS - 1).toDouble()) * 255.0).roundToInt().toByte() }
}

/**
 * Render an `/ImageMask` stencil: a 1-bpc bitmap where (with the default
 * `/Decode [0 1]`) a 0 sample paints the current fill colour and a 1 sample is
 * transparent. `/Decode [1 0]` inverts the sense.
 */
private fun KiteImageData.rasterizeImageMask(w: Int, h: Int): ByteArray? {
    val src = pixelBytes ?: return null
    val rowBytes = packedRowBytes(w, 1, 1) ?: return null
    if (src.size.toLong() < rowBytes.toLong() * h) return rgbaOfShortData(src, rowBytes, null)
    val fill = maskFill ?: RgbColor.BLACK
    val fr = (fill.r * 255.0).roundToInt().toByte()
    val fg = (fill.g * 255.0).roundToInt().toByte()
    val fb = (fill.b * 255.0).roundToInt().toByte()
    val invert = decode != null && decode.size >= 2 && decode[0] == 1.0
    val out = ByteArray((w.toLong() * h * 4L).toInt())
    var o = 0
    for (y in 0 until h) {
        val rowStart = y * rowBytes
        for (x in 0 until w) {
            val bit = (src[rowStart + (x ushr 3)].toInt() shr (7 - (x and 7))) and 1
            val paint = if (invert) bit == 1 else bit == 0
            if (paint) {
                out[o++] = fr; out[o++] = fg; out[o++] = fb; out[o++] = 0xFF.toByte()
            } else {
                out[o++] = 0; out[o++] = 0; out[o++] = 0; out[o++] = 0
            }
        }
    }
    return out
}

/** Read [count] bits (1..16) MSB-first starting at absolute bit position [bitPos]. */
private fun readBits(data: ByteArray, bitPos: Long, count: Int): Int {
    var v = 0
    var p = bitPos
    repeat(count) {
        val byteIdx = (p ushr 3).toInt()
        val shift = 7 - (p and 7).toInt()
        val b = if (byteIdx < data.size) (data[byteIdx].toInt() shr shift) and 1 else 0
        v = (v shl 1) or b
        p++
    }
    return v
}

/** Infer a device colour space from the bytes-per-pixel when none was resolved. */
private fun KiteImageData.inferDeviceSpace(src: ByteArray, pixelCount: Int): KiteColorSpace? {
    if (bitsPerComponent != 8 || pixelCount == 0) return null
    return when (src.size / pixelCount) {
        1 -> KiteColorSpace.DeviceGray
        3 -> KiteColorSpace.DeviceRGB
        4 -> KiteColorSpace.DeviceCMYK
        else -> null
    }
}

/**
 * Colour-key masking (ISO 32000-1 §8.9.6): clear the alpha of every pixel
 * whose components all fall inside their `/Mask` range. The comparison is made
 * on the SOURCE samples, before `/Decode` and colour conversion, as the spec
 * requires, so this re-reads [KiteImageData.pixelBytes] rather than judging the
 * assembled RGB.
 *
 * A range list that does not match the image's component count (a JPEG the
 * decoder handed back in another colour space, a malformed array) is ignored,
 * leaving the image opaque.
 */
private fun KiteImageData.applyColorKeyMask(rgba: ByteArray, cs: KiteColorSpace) {
    val ranges = colorKeyMask ?: return
    val src = pixelBytes ?: return
    val comps = cs.componentCount
    if (ranges.size != 2 * comps) return
    val bpc = bitsPerComponent
    val rowBytes = packedRowBytes(width, comps, bpc) ?: return
    if (src.size < rowBytes.toLong() * height) return
    var a = 3
    for (y in 0 until height) {
        var bit = y.toLong() * rowBytes * 8
        for (x in 0 until width) {
            var inside = true
            for (c in 0 until comps) {
                val sample = readBits(src, bit, bpc); bit += bpc
                if (sample < ranges[2 * c] || sample > ranges[2 * c + 1]) inside = false
            }
            if (inside) rgba[a] = 0
            a += 4
        }
    }
}

/**
 * Overwrite the alpha channel of an assembled RGBA buffer with the image's
 * soft-mask, if present. The mask is sampled with nearest-neighbour when its
 * dimensions differ from the image's (PDF permits a different-resolution mask).
 * Carries a stencil `/Mask` too, which arrives as the same plane. No-op when
 * the image has neither, leaving every pixel opaque.
 */
private fun KiteImageData.applySoftMaskAlpha(rgba: ByteArray) {
    val mask = softMaskAlpha ?: return
    val mw = softMaskWidth
    val mh = softMaskHeight
    if (mw <= 0 || mh <= 0) return
    val maskPixels = mw.toLong() * mh.toLong()
    if (maskPixels > Int.MAX_VALUE.toLong()) return
    var a = 3
    // Common case: mask matches image resolution. Walk it linearly, with no
    // per-pixel integer divides for the (mx, my) remap.
    if (mw == width && mh == height) {
        val n = (width.toLong() * height).toInt()
        var m = 0
        while (m < n) {
            rgba[a] = if (m < mask.size) mask[m] else 0xFF.toByte()
            a += 4; m++
        }
        return
    }
    // Mismatched resolution: precompute the per-column source index once (exact
    // same values as x*mw/width) so the inner loop does an array read instead of
    // an integer divide on every pixel.
    val colMap = if (width <= MAX_MASK_COLUMN_MAP) {
        IntArray(width) { x -> (x.toLong() * mw / width).toInt() }
    } else {
        null
    }
    for (y in 0 until height) {
        val my = (y.toLong() * mh / height).toInt()
        val rowBase = my.toLong() * mw
        for (x in 0 until width) {
            val mx = colMap?.get(x) ?: (x.toLong() * mw / width).toInt()
            val idx = rowBase + mx
            rgba[a] = if (idx < mask.size.toLong()) mask[idx.toInt()] else 0xFF.toByte()
            a += 4
        }
    }
}

/** The bytes of one row of samples, which starts on a byte (ISO 32000-1, 8.9.5.2), or null when they pass an [Int]. */
internal fun packedRowBytes(width: Int, components: Int, bitsPerComponent: Int): Int? {
    if (width <= 0 || components <= 0 || bitsPerComponent <= 0) return null
    val samples = width.toLong() * components.toLong()
    if (samples > (Long.MAX_VALUE - 7L) / bitsPerComponent) return null
    val bits = samples * bitsPerComponent
    val bytes = (bits + 7L) / 8L
    return if (bytes <= Int.MAX_VALUE.toLong()) bytes.toInt() else null
}
