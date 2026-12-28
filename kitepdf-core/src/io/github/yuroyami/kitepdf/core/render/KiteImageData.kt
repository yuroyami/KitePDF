package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.imagekodec.ColorTarget
import io.github.yuroyami.imagekodec.ImageFormat
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.codec.Jbig2Decoder
import io.github.yuroyami.imagekodec.codec.JpxDecoder
import io.github.yuroyami.imagekodec.oriented
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWarningKind
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.filters.TerminalDecodeResult
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.withDirectValues

/**
 * One image a document handler produced, ready for a [KiteCanvas]: the samples
 * plus everything needed to read them (colour space, bit depth, `/Decode`,
 * masks). PDF fills it from a `/XObject` `/Image` resource entry (ISO 32000-1
 * §8.9.5); EPUB fills it from a decoded PNG, JPEG or GIF.
 *
 * Treat this image's exposed arrays as immutable while rendering it. A canvas may
 * keep converted pixels across draws. Changed content needs a new image or a new
 * revision identity through [withIdentity], so an earlier bitmap cannot be reused.
 *
 * The decoded byte buffer's interpretation depends on the filter chain:
 *
 *   - `DCTDecode` → decoded by ImageKodec into a [Kind.RAW] image. An image
 *     without a mask keeps only its encoded data and decodes at the size it draws
 *     ([toShrunkRgbaBytes]). A four-component JPEG gives CMYK samples, which the
 *     image's own colour space converts. A JPEG whose headers name a coding
 *     ImageKodec does not decode falls back to [Kind.JPEG] with the file in [encodedBytes].
 *   - `FlateDecode` / `BrotliDecode` / `LZWDecode` / `CCITTFaxDecode` / ASCII / RunLength → pixel
 *     samples already decoded into [pixelBytes]; [toRgbaBytes] assembles RGBA
 *     using [resolvedColorSpace], [bitsPerComponent], and [decode].
 *   - `JBIG2Decode` → decoded in pure Kotlin ([Jbig2Decoder], the generic-region
 *     arithmetic path) into a 1-bpc DeviceGray RAW image; unsupported JBIG2
 *     flavours fall back to [Kind.JBIG2] with the payload in [encodedBytes].
 *   - `JPXDecode` (JPEG 2000) → decoded in pure Kotlin ([JpxDecoder], part 1
 *     baseline) into an 8-bpc RAW image, on demand at the size it draws, as a
 *     JPEG is; unsupported flavours fall back to [Kind.JPEG2000] with the
 *     payload in [encodedBytes].
 *
 * A canvas paints the pixels of a [Kind.RAW] image and draws a placeholder for every
 * other kind, the same on every platform, so a placeholder marks a decoder gap of
 * KitePDF itself and never a difference between hosts (#184). Stencil masks
 * (`/ImageMask true`) carry [isImageMask] and are tinted by [maskFill].
 *
 * Transparency reaches the raster path in three forms: `/SMask` and a stencil
 * `/Mask` both arrive as [softMaskAlpha], and a colour-key `/Mask` arrives as
 * [colorKeyMask]. `/SMask` wins when an image carries both.
 */
public class KiteImageData internal constructor(
    public val width: Int,
    public val height: Int,
    public val bitsPerComponent: Int,
    public val colorSpace: String,
    public val kind: Kind,
    /**
     * Encoded bytes, for the kinds that the shared decoders refused. A PDF's JPEG that is a
     * [Kind.RAW] image decoding at the size it draws keeps its file here too. Its headers were
     * read when it loaded, not its data, so its first decode can still fail; the image then
     * draws as a placeholder (#475, #184). Every other [Kind.RAW] image leaves this empty.
     */
    public val encodedBytes: ByteArray,
    pixelBytes: ByteArray? = null,
    softMaskAlpha: ByteArray? = null,
    public val softMaskWidth: Int = 0,
    public val softMaskHeight: Int = 0,
    /**
     * The image's colour space resolved against the document (Indexed palettes,
     * ICCBased component counts, etc.). Null for stencil masks and when it could
     * not be resolved (then [toRgbaBytes] infers a device space from the data).
     */
    public val resolvedColorSpace: KiteColorSpace? = null,
    /** `/Decode` array (per-component min/max remap), or null for the identity map. */
    public val decode: DoubleArray? = null,
    /** True for `/ImageMask` stencils: 1-bpc, painted with [maskFill]. */
    public val isImageMask: Boolean = false,
    /** Fill colour to tint an [isImageMask] stencil (the graphics-state fill colour). */
    public val maskFill: RgbColor? = null,
    /**
     * Colour-key `/Mask` ranges (ISO 32000-1 §8.9.6): 2 × n integers, a min
     * and a max per colour component, in the image's SOURCE sample values
     * (before `/Decode` and colour conversion). A pixel whose every component
     * falls inside its range is fully transparent. Null unless the image carries
     * an array-valued `/Mask` and no `/SMask`.
     */
    public val colorKeyMask: IntArray? = null,
    /**
     * The `/Matte` colour of the `/SMask`, converted to RGB. When it is set, the
     * colour samples were preblended with it (ISO 32000-1, 11.6.5.3), and
     * [toRgbaBytes] undoes that blend. Null when the soft mask has no `/Matte`.
     */
    public val softMaskMatte: RgbColor? = null,
    /**
     * The `/Interpolate` entry of ISO 32000-1, Table 89: the image asks to stay smooth
     * when enlarged (see [imageSampling]). Images from EPUB, SVG, XPS and CBZ files set
     * it, because browsers smooth an enlarged image by default.
     */
    public val interpolate: Boolean = false,
    /** The encoded samples of a [Kind.RAW] image that decodes when a draw needs it, in place of [pixelBytes]. */
    internal val samples: KiteImageSamples? = null,
    /** The coarser samples of an image that its mask's grid carries, in place of [pixelBytes] (#476). */
    internal val ink: InkLayer? = null,
    /**
     * The file of a JPEG or JPEG 2000 image that a soft mask or a stencil made decode at once. Nothing here reads it: a
     * canvas that writes a PDF puts it into the new file as it came ([toImageSource]; #1380).
     */
    internal val original: KiteImageSamples? = null,
    /** Eight bits of the samples that [pixelBytes] does not hold when its data stops early (#1296). */
    internal val missingSamples: Byte = 0,
    /** The file that the samples and the soft mask decode from when a draw needs them, in place of [pixelBytes] and [softMaskAlpha]. */
    internal val packed: KitePackedImage? = null,
) {

    /**
     * The [samples] of an image of [width] by [height] pixels, [components] samples of 8 bits a
     * pixel, that is drawn on the finer grid of its mask. A pixel of the grid takes the sample under it.
     */
    internal class InkLayer(val width: Int, val height: Int, val components: Int, val samples: ByteArray)

    /** A non-owning key for platform bitmaps; unrelated factory results start independently. */
    internal var bitmapIdentity: KiteImageIdentity = KiteImageIdentity()
        private set

    private val storedPixels: ByteArray? = pixelBytes

    private val storedAlpha: ByteArray? = softMaskAlpha

    /**
     * Soft-mask alpha (ISO 32000-1 §11.6.5.2), normalised to 8-bit grayscale:
     * one byte per pixel, 0 = transparent, 255 = opaque, row-major over
     * [softMaskWidth]×[softMaskHeight]. Null when the image carries neither a
     * `/SMask` nor a stencil `/Mask`.
     *
     * A stencil `/Mask` (§8.9.6) is flattened into this same plane, so both
     * masking forms composite through one path. The plane may be larger or
     * smaller than the image; the raster path resamples it.
     */
    public val softMaskAlpha: ByteArray? get() = storedAlpha ?: if (softMaskWidth > 0) packed?.decode()?.storedAlpha else null

    /** A PDF /SMask is a separate image, unlike opacity embedded in PNG or JPX samples (#626). */
    internal var independentSoftMask: Boolean = false
        private set

    /**
     * The frames of an animated GIF, APNG, WebP, AVIF or JPEG XL, or null for a still image (#939).
     * The image is the first frame; a player moves [KiteImageAnimation.frameIndex], and a book or a
     * comic page then draws [KiteImageAnimation.currentFrame] in its place.
     */
    public var animation: KiteImageAnimation? = null
        internal set

    /**
     * A shallow view carrying [identity] for a platform bitmap cache. Reconstructed images
     * of one immutable resource can share a bitmap without the cache retaining their source
     * samples. This copies no pixel arrays and changes no rendering behaviour (#371).
     *
     * Reuse an identity only for equal pixels and interpretation: dimensions, masks,
     * colour space, decode ranges and stencil tint must match. A resource edit needs a new
     * identity or revision child. The arrays exposed by this image must remain unchanged
     * while the identity is reused. Assign the source identity before [withIntent], which
     * derives a distinct identity when its colour conversion changes the pixels.
     */
    public fun withIdentity(identity: KiteImageIdentity): KiteImageData =
        if (bitmapIdentity == identity) this else copy(identity = identity)

    /**
     * Pixel bytes, populated for [Kind.RAW] (already run through the filter chain). A PDF's
     * JPEG or JPEG 2000 image without a mask keeps only its encoded data, and each read of
     * this decodes it at full size. A draw calls [toShrunkRgbaBytes] instead, which decodes
     * the image at the size it draws (#381).
     * Treat the returned samples as read-only; see the image's identity contract above.
     */
    public val pixelBytes: ByteArray? get() = storedPixels ?: samples?.decode(1)?.bytes ?: ink?.let(::spreadInk) ?: packed?.decode()?.storedPixels

    /** The samples of [ink] spread over this image's grid, each pixel taking the sample under it. */
    private fun spreadInk(ink: InkLayer): ByteArray {
        val comps = ink.components
        val out = ByteArray(width * height * comps)
        // The source column of each target column, so a pixel costs an array read and no divide.
        val colMap = IntArray(width) { x -> x * ink.width / width }
        var o = 0
        for (y in 0 until height) {
            val rowBase = (y * ink.height / height) * ink.width
            for (x in 0 until width) {
                var s = (rowBase + colMap[x]) * comps
                repeat(comps) { out[o++] = ink.samples[s++] }
            }
        }
        return out
    }

    /**
     * The bytes that this image holds in memory: its samples, its encoded data and its soft
     * mask. A PDF's JPEG or JPEG 2000 image without a mask holds only its encoded data (#381).
     */
    public fun retainedBytes(): Long =
        (if (samples?.holds(encodedBytes) == true) 0 else encodedBytes.size).toLong() +
            (storedPixels?.size ?: 0) + (samples?.encodedSize ?: 0) + (storedAlpha?.size ?: 0) + (ink?.samples?.size ?: 0) + (original?.encodedSize ?: 0) + (packed?.encodedSize ?: 0)

    /** This image with its samples in memory, decoded once for both planes, or null when they do not decode. */
    internal fun unpacked(): KiteImageData? {
        val source = packed ?: return this
        return source.decode()?.let { copy(identity = bitmapIdentity, decoded = it) }
    }

    /**
     * This image decoded with each side divided by the largest of 1, 2, 4 and 8 that divides both
     * shrink factors, so that the rest of the shrink is a whole number too (#1297), as an image of
     * its own, with that divisor. Null for an image that holds its samples already.
     */
    internal fun reducedFor(shrinkX: Int, shrinkY: Int): Pair<KiteImageData, Int>? {
        val source = samples ?: return null
        var r = 1
        while (r < 8 && shrinkX % (r * 2) == 0 && shrinkY % (r * 2) == 0) r *= 2
        val decoded = source.decode(r) ?: return null
        return KiteImageData(
            decoded.width, decoded.height, 8, colorSpace, Kind.RAW, ByteArray(0), pixelBytes = decoded.bytes,
            resolvedColorSpace = resolvedColorSpace, decode = decode, maskFill = maskFill, interpolate = interpolate,
        ) to r
    }

    /**
     * This image with [interpolate] set to [on]: false draws an enlarged image with nearest
     * pixels, as `image-rendering: pixelated` and a canvas with smoothing off ask (#936).
     */
    public fun withInterpolate(on: Boolean): KiteImageData =
        if (on == interpolate) this else copy(interpolate = on, identity = bitmapIdentity)

    /** The images [withIntent] made from this one, two per intent. */
    private var renderings: Array<KiteImageData?>? = null

    /**
     * This image with its colours converting through [intent], with or without black point
     * compensation (ISO 32000-1, 8.6.5.8). An image whose colour space does not depend on
     * them returns itself. The image made for an intent is kept, so a cache keyed by the
     * image still finds it the next time.
     */
    public fun withIntent(intent: KiteRenderingIntent, blackPointCompensation: Boolean = true): KiteImageData {
        val space = resolvedColorSpace?.withIntent(intent, blackPointCompensation)
        if (space === resolvedColorSpace) return this
        val all = renderings ?: arrayOfNulls<KiteImageData>(8).also { renderings = it }
        val slot = 2 * intent.ordinal + if (blackPointCompensation) 1 else 0
        return all[slot] ?: copy(
            resolvedColorSpace = space,
            identity = bitmapIdentity.rendering(intent, blackPointCompensation),
        ).also { all[slot] = it }
    }

    /**
     * This image with its samples read through the ICC [profile], the profile that a container
     * names for an image apart from the file, such as an XPS `ColorConvertedBitmap` (ECMA-388; #895).
     * It takes the place of a profile in the image file. This image itself comes back when the
     * profile does not parse, does not describe three components, is sRGB, or the image holds no
     * decoded RGB samples.
     */
    public fun withIccProfile(profile: ByteArray): KiteImageData {
        if (kind != Kind.RAW || resolvedColorSpace !== KiteColorSpace.DeviceRGB || isImageMask) return this
        val parsed = IccProfile.parse(profile)?.takeIf { it.componentCount == 3 && !it.isIdentity } ?: return this
        return copy(resolvedColorSpace = KiteColorSpace.IccBased(parsed))
    }

    /** The image that [themedLineArt] made for a theme, and that theme's colour map, or null before the first. */
    internal var lineArt: Pair<(RgbColor) -> RgbColor, KiteImageData>? = null

    internal fun copy(
        interpolate: Boolean = this.interpolate,
        resolvedColorSpace: KiteColorSpace? = this.resolvedColorSpace,
        identity: KiteImageIdentity = KiteImageIdentity(),
        maskFill: RgbColor? = this.maskFill,
        decoded: KiteImageData = this,
        packed: KitePackedImage? = if (decoded === this) this.packed else null,
    ): KiteImageData = KiteImageData(
        width = width, height = height, bitsPerComponent = bitsPerComponent, colorSpace = colorSpace, kind = kind,
        encodedBytes = encodedBytes, pixelBytes = decoded.storedPixels,
        softMaskAlpha = decoded.storedAlpha, softMaskWidth = softMaskWidth, softMaskHeight = softMaskHeight,
        resolvedColorSpace = resolvedColorSpace, decode = decode, isImageMask = isImageMask, maskFill = maskFill,
        colorKeyMask = colorKeyMask, softMaskMatte = softMaskMatte, interpolate = interpolate, samples = samples, ink = ink, original = original,
        missingSamples = missingSamples, packed = packed,
    ).also {
        it.bitmapIdentity = identity
        it.independentSoftMask = independentSoftMask
        it.animation = animation
    }

    public enum class Kind {
        /** Pixel data already flat in [pixelBytes] (Flate/LZW/CCITT/ASCII/RLE), or decoding at the size it draws. The one kind a canvas paints. */
        RAW,
        /** A JPEG the shared decoder refused; [encodedBytes] is the complete file. Draws as a placeholder. */
        JPEG,
        /** Unused: CCITT decodes through the filter chain into [RAW]. Kept for API stability. */
        CCITT,
        /** A JBIG2 payload the pure-Kotlin decoder could not handle (MMR/Huffman/halftone). Draws as a placeholder. */
        JBIG2,
        /** A JPEG 2000 stream the pure-Kotlin decoder refused. Draws as a placeholder. */
        JPEG2000,
        /** Filter chain not recognised. Draws as a placeholder. */
        UNKNOWN,
    }

    public companion object {

        /**
         * An image of [width] by [height] pixels that was never decoded, of [Kind.UNKNOWN]. A renderer
         * hands it to a canvas that only needs the place of an image ([KiteCanvas.readsImageSamples]).
         */
        public fun undecoded(width: Int, height: Int): KiteImageData = KiteImageData(
            width = width, height = height, bitsPerComponent = 8, colorSpace = "DeviceGray",
            kind = Kind.UNKNOWN, encodedBytes = ByteArray(0),
        )

        /**
         * Pull a stream from a /XObject /Image resource entry into a [KiteImageData].
         * [refs] (when provided) resolves indirect `/ColorSpace`, `/SMask` and
         * `/Mask` references; [fillColor] tints `/ImageMask` stencils (pass the
         * current graphics-state fill colour).
         */
        public fun from(
            stream: PdfStream,
            refs: IndirectResolver? = null,
            fillColor: RgbColor? = null,
        ): KiteImageData = from(stream, refs, fillColor, null)

        /**
         * Decode an inline image with its resource [colorSpace] already resolved.
         * Unlike image XObjects, inline images may name a colour space in the
         * current resource dictionary (ISO 32000-1, 8.9.7). Null keeps the normal
         * stream-dictionary lookup; stencil masks still use [fillColor].
         */
        public fun from(
            stream: PdfStream,
            refs: IndirectResolver?,
            fillColor: RgbColor?,
            colorSpace: KiteColorSpace?,
        ): KiteImageData {
            // Any value here may be a reference (ISO 32000-1, 7.3.10): an indirect /Width read as absent (#1075).
            val source = direct(stream, refs)
            val dict = source.dict
            val width = positiveDimension(dict, "Width") ?: 0
            val height = positiveDimension(dict, "Height") ?: 0
            val isMask = (dict["ImageMask"] as? PdfBoolean)?.value == true ||
                (dict["IM"] as? PdfBoolean)?.value == true
            val bpc = if (isMask) {
                1
            } else {
                when (val declared = dict.getInt("BitsPerComponent")) {
                    null -> 8
                    1L, 2L, 4L, 8L, 16L -> declared.toInt()
                    else -> 0 // preserve the distinction between absent and invalid
                }
            }
            val csObj = dict["ColorSpace"] ?: dict["CS"]
            val cs = colorSpaceName(csObj)
            val resolvedCs = if (isMask) null else colorSpace ?: resolveColorSpace(csObj, refs)
            val decodeArr = readDecode(dict["Decode"] ?: dict["D"])

            // `/SMask` wins over `/Mask` when an image carries both, so exactly
            // one of the two masking forms is ever loaded.
            val hasSMask = hasSoftMask(dict)
            val (alpha, smW, smH) =
                if (hasSMask) loadSoftMask(dict, refs) else loadStencilMask(dict, refs)
            // Without its mask, the image would cover what the mask keeps free (#1294).
            if (smW < 0) return KiteImageData(width, height, bpc, cs, Kind.UNKNOWN, encodedBytes = ByteArray(0))
            val colorKey = if (hasSMask) null else loadColorKeyMask(dict, refs)
            val matte = if (hasSMask && !isMask) loadMatte(dict, refs, resolvedCs) else null

            val filters = extractFilterNames(dict["Filter"] ?: dict["F"])
            val kind = pickKind(filters)
            val image = when (kind) {
                Kind.RAW -> {
                    val fax = if (filters.lastOrNull() in FAX_FILTERS) lastFilterParams(dict, filters.size) else null
                    // Decode failures (garbled streams) degrade to a
                    // placeholder rather than aborting the whole page.
                    val pixels = runCatching { FilterChain.decode(withFaxRows(source, fax, filters.size, height)) }.onFailure { e ->
                        kiteWarn { "image: decode fell back to placeholder: ${e.message}" }
                    }.getOrNull()
                    val components = if (isMask || resolvedCs is KiteColorSpace.Indexed) 1 else resolvedCs?.componentCount ?: 0
                    val expected = (packedRowBytes(width, components, bpc) ?: 0).toLong() * height
                    if (pixels != null && pixels.size < expected) kiteWarn { "image: ${pixels.size} bytes of $expected, the rest is padding" }
                    KiteImageData(
                        width, height, bpc, cs, kind,
                        encodedBytes = ByteArray(0), pixelBytes = pixels,
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = resolvedCs, decode = decodeArr,
                        isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey,
                        // The rows that a fax does not hold are white paper, which is 1 unless /BlackIs1 (7.4.6, Table 11).
                        missingSamples = if (filters.lastOrNull() in FAX_FILTERS && (fax?.get("BlackIs1") as? PdfBoolean)?.value != true) 0xFF.toByte() else 0,
                    )
                }
                // JPEG (`DCTDecode`): decode in pure Kotlin to a colour-managed
                // RAW image so it renders on every backend AND picks up the
                // `/SMask` alpha via [toRgbaBytes] (the old platform path ignored
                // it). Falls back to the encoded [Kind.JPEG] path when the native
                // decoder cannot read damaged or unsupported image data.
                Kind.JPEG -> {
                    // Prefix filters, e.g. /Filter [/ASCII85Decode /DCTDecode], must
                    // be undone before the bytes are a JFIF file at all (D-5).
                    val terminal = jpegOf(source).let { TerminalDecodeResult(withEndOfImage(it.bytes), it.terminalParams) }
                    // ISO 32000-1, 8.9.5.2: /ColorSpace and /Decode belong to the image, not to
                    // its filter. The decoder returns RGB, which holds the samples of a grey or a
                    // three-component JPEG exactly, so those keep the declared space (#72).
                    val declared = if (isMask) null else resolvedCs
                    val declaredComps = if (declared is KiteColorSpace.Indexed) 1 else declared?.componentCount ?: 0
                    val frameComps = jpegFrame(terminal.bytes)?.get(2)
                    // 7.4.8, Table 13: a four-component JPEG decodes to CMYK samples, normal ink as
                    // stored, which ImageKodec's RGB has lost. JpegInk reads them, and they keep
                    // the declared space too (#470).
                    val ink = if (declaredComps == 4 && frameComps == 4) {
                        runCatching { JpegInk.layout(terminal.bytes, terminal.terminalParams?.getInt("ColorTransform")?.toInt()) }.getOrNull()
                    } else {
                        null
                    }
                    val keepsSpace = declared != null && frameComps == declaredComps &&
                        (declaredComps == 1 || declaredComps == 3 || ink != null)
                    // The image keeps its encoded data and decodes at the size it draws (#381). A
                    // mask, a colour key or a palette needs exact samples, and a reduced decode
                    // averages them, so such an image decodes in full here as before.
                    val lazy = if (alpha == null && colorKey == null && !isMask && declared !is KiteColorSpace.Indexed) {
                        KiteImageSamples.jpeg(terminal.bytes, gray = keepsSpace && declaredComps == 1, ink)
                    } else {
                        null
                    }
                    val original = if (lazy != null || alpha == null || isMask || declared is KiteColorSpace.Indexed) null else {
                        KiteImageSamples.jpeg(terminal.bytes, gray = keepsSpace && declaredComps == 1, ink)
                    }
                    val inked = if (lazy == null && ink != null) JpegInk.decode(terminal.bytes, ink, 1) else null
                    val bm = if (lazy != null || inked != null) null else decodeOrNull { ImageKodec.decode(terminal.bytes, cancellationCheck = decodeCheck()) }
                    // The RGB of a four-component JPEG is converted already, so it stays device RGB.
                    val keep = keepsSpace && (lazy != null || inked != null || (bm != null && ink == null))
                    // The file stays in encodedBytes as well, the same array. If the first draw finds data
                    // that ImageKodec cannot decode, the image draws as a placeholder (#475, #184).
                    if (lazy != null) KiteImageData(
                        lazy.width, lazy.height, 8, if (keep) cs else "DeviceRGB", Kind.RAW, encodedBytes = terminal.bytes,
                        resolvedColorSpace = if (keep) declared else KiteColorSpace.DeviceRGB, decode = if (keep) decodeArr else null,
                        maskFill = fillColor, samples = lazy,
                    ) else if (inked != null) KiteImageData(
                        inked.width, inked.height, 8, cs, Kind.RAW, encodedBytes = ByteArray(0), pixelBytes = inked.bytes,
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = declared, decode = decodeArr,
                        isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey, original = original,
                    ) else if (bm != null) KiteImageData(
                        bm.width, bm.height, 8, if (keep) cs else "DeviceRGB", Kind.RAW,
                        encodedBytes = ByteArray(0), pixelBytes = if (keep && declaredComps == 1) bm.toGrayBytes() else bm.toRgbBytes(),
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = if (keep) declared else KiteColorSpace.DeviceRGB, decode = if (keep) decodeArr else null,
                        isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey, original = original,
                    ) else KiteImageData(
                        width, height, bpc, cs, kind, terminal.bytes,
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = resolvedCs, decode = decodeArr,
                        isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey,
                    )
                }
                // JBIG2 (`JBIG2Decode`): pure-Kotlin bilevel decode (§6 arithmetic path)
                // into a 1-bpc RAW image. Needs the shared `/JBIG2Globals`
                // stream from `/DecodeParms`. Falls back to the encoded kind on failure.
                Kind.JBIG2 -> {
                    // Same prefix-filter requirement as JPEG above, plus the
                    // globals lookup keyed off the JBIG2 filter's own
                    // /DecodeParms entry (see loadJbig2Globals) (D-5).
                    val terminal = terminalBytesOf(source)
                    val globals = loadJbig2Globals(terminal.terminalParams, dict["DecodeParms"], refs)
                    val decoded = decodeOrNull { Jbig2Decoder.decode(terminal.bytes, globals, width, height, cancellationCheck = decodeCheck()) }
                    // Its samples are those of any image of one bit, in the space of the dictionary (ISO
                    // 32000-1, 7.4.7 and 8.9.5.2). A space of more components cannot read them (#1288).
                    val declared = resolvedCs?.takeIf { it is KiteColorSpace.Indexed || it.componentCount == 1 }
                    if (decoded != null) KiteImageData(
                        width, height, 1, if (declared != null) cs else "DeviceGray", Kind.RAW,
                        encodedBytes = ByteArray(0), pixelBytes = decoded,
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = if (isMask) null else declared ?: KiteColorSpace.DeviceGray,
                        decode = decodeArr, isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey,
                    ) else KiteImageData(
                        width, height, bpc, cs, kind, terminal.bytes,
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = resolvedCs, decode = decodeArr,
                        isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey,
                    )
                }
                // JPX (`JPXDecode`): pure-Kotlin JPEG 2000 decode into an
                // 8-bpc RAW image. A cdef opacity channel becomes the soft-mask
                // alpha when /SMaskInData asks for it. Unsupported flavours fall
                // back to the encoded kind (platform code may still handle them).
                Kind.JPEG2000 -> {
                    // Same prefix-filter requirement as JPEG above (D-5).
                    val terminal = terminalBytesOf(source)
                    // ISO 32000-1, 8.9.5.2, Table 89: a /ColorSpace in the dictionary overrides the space
                    // in the data, and the samples are read in it. The decoder returns one or three
                    // components as stored unless the file converts them, so those keep the declared
                    // space when the counts match (#808). /Decode is ignored for JPX (7.4.9, #72).
                    val declared = if (isMask) null else resolvedCs
                    val declaredComps = if (declared is KiteColorSpace.Indexed) 1 else declared?.componentCount ?: 0
                    val asStored = declared != null && (declaredComps == 1 || declaredComps == 3) && jpxStoresSamples(terminal.bytes)
                    // Four components are read as stored, past the decoder's colour stage, which would
                    // turn the fourth into opacity or convert the ink to RGB.
                    val inkSpace = declaredComps == 4 && !isMask
                    // So are two, or more than four, which the decoder has no space for (#1292), and the
                    // indices of a palette, which it would stretch to 0 to 255 (#1293).
                    val palette = declared as? KiteColorSpace.Indexed
                    val asComponents = declaredComps == 2 || declaredComps > 4 || (palette != null && asStored)
                    fun keeps(decodedSpace: String): Boolean =
                        if (decodedSpace == "DeviceCMYK") inkSpace
                        else asStored && declaredComps == (if (decodedSpace == "DeviceRGB") 3 else 1)
                    fun spaceOf(decodedSpace: String): KiteColorSpace? = when {
                        keeps(decodedSpace) -> declared
                        decodedSpace == "DeviceRGB" -> KiteColorSpace.DeviceRGB
                        else -> KiteColorSpace.DeviceGray
                    }
                    // The image keeps its encoded data and decodes at the size it draws (#381), unless
                    // a mask, a colour key or its own opacity channel needs the samples now. A palette
                    // needs exact indices, which a reduced decode averages, so it decodes in full.
                    val unmasked = alpha == null && colorKey == null && !isMask
                    val lazyInk = if (inkSpace && unmasked) KiteImageSamples.jpxCmyk(terminal.bytes) else null
                    val stored = if (lazyInk != null || (!inkSpace && !asComponents)) null else decodeOrNull {
                        ImageKodec.decodeJpxComponents(terminal.bytes, cancellationCheck = decodeCheck())
                    }?.takeIf { it.componentCount == declaredComps }
                    val lazy = lazyInk ?: if (stored == null && unmasked && palette == null) {
                        KiteImageSamples.jpx(terminal.bytes)
                    } else {
                        null
                    }
                    // An opacity channel of its own makes this null, and the pixels are written then.
                    val original = if (lazy != null || alpha == null || isMask || asComponents || palette != null) null else {
                        (if (inkSpace) KiteImageSamples.jpxCmyk(terminal.bytes) else null) ?: KiteImageSamples.jpx(terminal.bytes)
                    }
                    val raw = if (lazy != null || stored != null) null else decodeOrNull { JpxDecoder.decode(terminal.bytes, cancellationCheck = decodeCheck()) }
                    if (stored != null) KiteImageData(
                        stored.width, stored.height, 8, cs, Kind.RAW, encodedBytes = ByteArray(0),
                        pixelBytes = if (palette != null) indicesOf(stored.samples, stored.bitDepths[0]) else stored.samples,
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = declared, colorKeyMask = colorKey, maskFill = fillColor, original = original,
                    ) else if (lazy != null) KiteImageData(
                        lazy.width, lazy.height, 8, if (keeps(lazy.colorSpace)) cs else lazy.colorSpace, Kind.RAW, encodedBytes = ByteArray(0),
                        resolvedColorSpace = spaceOf(lazy.colorSpace),
                        maskFill = fillColor, samples = lazy,
                    ) else if (raw != null) {
                        val smaskRaw = dict["SMaskInData"]
                        val smaskInData = (if (smaskRaw is io.github.yuroyami.kitepdf.core.parser.PdfReference) refs?.resolve(smaskRaw) else smaskRaw)
                            ?.asLongOrNull()?.toInt() ?: 0
                        val useAlpha = smaskInData != 0 && raw.alpha != null
                        KiteImageData(
                            raw.width, raw.height, 8, if (keeps(raw.colorSpace)) cs else raw.colorSpace, Kind.RAW,
                            encodedBytes = ByteArray(0), pixelBytes = raw.pixelBytes,
                            softMaskAlpha = if (useAlpha) raw.alpha else alpha,
                            softMaskWidth = if (useAlpha) raw.width else smW,
                            softMaskHeight = if (useAlpha) raw.height else smH,
                            softMaskMatte = if (useAlpha) null else matte,
                            resolvedColorSpace = if (isMask) null else spaceOf(raw.colorSpace),
                            isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey, original = original,
                        )
                    } else KiteImageData(
                        width, height, bpc, cs, kind, terminal.bytes,
                        softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                        resolvedColorSpace = resolvedCs, decode = decodeArr,
                        isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey,
                    )
                }
                // For the remaining encoded kinds, hand the raw bytes through:
                // platform code (or a future native decoder) interprets them.
                else -> KiteImageData(
                    width, height, bpc, cs, kind, source.rawBytes,
                    softMaskAlpha = alpha, softMaskWidth = smW, softMaskHeight = smH, softMaskMatte = matte,
                    resolvedColorSpace = resolvedCs, decode = decodeArr,
                    isImageMask = isMask, maskFill = fillColor, colorKeyMask = colorKey,
                )
            }
            // A mask, stencil or soft, is usually finer than the layer it masks, so
            // the composite is built on the mask's grid (#75).
            val interpolate = ((dict["Interpolate"] ?: dict["I"]) as? PdfBoolean)?.value == true
            return image.alignedToMaskGrid().withInterpolate(interpolate).also {
                it.independentSoftMask = hasSMask && alpha != null && image.softMaskAlpha === alpha && matte == null
            }
        }

        /**
         * Build an image from a self-contained encoded file, as shipped by EPUB /
         * CBZ / SVG `<image>` (rather than pulled from a PDF `/XObject` stream).
         * The format and pixel dimensions are sniffed from the bytes.
         *
         * PNG, GIF, BMP, JPEG, JPEG 2000, JPEG XR, TIFF, WebP, AVIF and JPEG XL are decoded in
         * pure Kotlin by the shared ImageKodec engine into a [Kind.RAW] image that
         * renders on every backend. A HEIC file is too when the app has installed ImageKodec's
         * HEIC module, and reads as null without it (#1291). A JPEG
         * the codec refuses becomes a [Kind.JPEG] image with the
         * file in [encodedBytes], which draws as a placeholder (#184). Unrecognised formats
         * return null, so callers degrade gracefully by skipping the image.
         *
         * The image comes upright: its EXIF orientation is applied, as CSS Images 3's initial
         * `image-orientation: from-image` asks of a book's or a page's images (#826).
         */
        public fun fromEncodedImage(bytes: ByteArray): KiteImageData? = fromEncodedImage(bytes, applyOrientation = true)

        /**
         * As the other [fromEncodedImage], with the EXIF orientation applied only when
         * [applyOrientation] is set; false keeps the samples in their stored order.
         */
        public fun fromEncodedImage(bytes: ByteArray, applyOrientation: Boolean): KiteImageData? =
            fromEncodedImage(bytes, applyOrientation, convertColor = true)

        /**
         * As the other [fromEncodedImage]. With [convertColor], as a browser draws them, the
         * samples come through the colour the file declares: its ICC profile, a PNG's `sRGB`,
         * `gAMA`, `cHRM` and `cICP` chunks, to sRGB (#833). Without it they stay as stored, for a
         * container that names a profile of its own for them, as an XPS `ColorConvertedBitmap`
         * does, which [withIccProfile] then applies.
         */
        public fun fromEncodedImage(bytes: ByteArray, applyOrientation: Boolean, convertColor: Boolean): KiteImageData? =
            fromEncodedImage(bytes, applyOrientation, convertColor, name = null)

        /**
         * As the other [fromEncodedImage], for a file that has a [name], such as its path in a book.
         * The warnings about a damaged picture give it.
         *
         * A damaged PNG, GIF, BMP, WebP or TIFF gives the rows that can be read, and the rest is transparent.
         * A damaged JPEG gives the part that decodes, and the rest is gray. A picture of these
         * formats without one readable row is an image of its size that draws as a placeholder (#1452).
         */
        public fun fromEncodedImage(bytes: ByteArray, applyOrientation: Boolean, convertColor: Boolean, name: String?): KiteImageData? =
            decodeFile(bytes, applyOrientation, convertColor, name, quiet = false)

        /**
         * As [fromEncodedImage], for a picture that a page holds and may never draw: once the file is
         * known to decode, the image keeps the file and drops the samples. A draw decodes them again,
         * through [cache]. An image whose samples take no more than its file, or very little, keeps them.
         */
        @KiteRawApi
        public fun fromEncodedImage(bytes: ByteArray, name: String?, cache: KiteDecodedImages): KiteImageData? {
            val image = decodeFile(bytes, applyOrientation = true, convertColor = true, name, quiet = false) ?: return null
            val pixels = image.storedPixels ?: return image
            val size = pixels.size.toLong() + (image.storedAlpha?.size ?: 0)
            if (image.samples != null || size <= maxOf(bytes.size, SMALL_SAMPLES)) return image
            return KiteImageData(
                image.width, image.height, image.bitsPerComponent, image.colorSpace, Kind.RAW, ByteArray(0),
                softMaskWidth = image.softMaskWidth, softMaskHeight = image.softMaskHeight,
                resolvedColorSpace = image.resolvedColorSpace, interpolate = image.interpolate,
                packed = KitePackedImage(bytes, name, cache),
            ).also { it.animation = image.animation }
        }

        /** The bytes of samples that are too few to decode twice for. */
        private const val SMALL_SAMPLES = 64 * 1024

        /** [fromEncodedImage]. With [quiet], a damaged file that was warned about before draws without another warning. */
        internal fun decodeFile(bytes: ByteArray, applyOrientation: Boolean, convertColor: Boolean, name: String?, quiet: Boolean): KiteImageData? {
            val target = if (convertColor) ColorTarget.Srgb() else ColorTarget.Source
            return when (ImageFormat.sniff(bytes)) {
                null -> null
                ImageFormat.JP2 -> encodedSamples(bytes, applyOrientation, jpx = true, target)
                    ?: decodeOrNull { ImageKodec.decode(bytes, applyOrientation, target, cancellationCheck = decodeCheck()) }?.toKiteImageData()
                ImageFormat.TIFF ->
                    decodeOrNull { ImageKodec.decode(bytes, applyOrientation, target, cancellationCheck = decodeCheck()) }?.toKiteImageData()
                        ?: readablePart(bytes, applyOrientation, target, name, quiet)
                ImageFormat.JPEG -> {
                    // Such a file decodes to a picture with gray blocks, so nothing but this tells of the damage.
                    if (jpegEndsEarly(bytes)) kiteWarn(KiteWarningKind.Image) { "${name ?: "an image"}: the JPEG is cut off, so a part of the picture can be gray" }
                    encodedSamples(bytes, applyOrientation, jpx = false, target, name)?.let { return it }
                    decodeOrNull { ImageKodec.decode(bytes, applyOrientation, target, cancellationCheck = decodeCheck()) }?.let { return it.toKiteImageData() }
                    // A damaged or unsupported JPEG stream keeps
                    // its file and draws as a placeholder (#184), at its upright size.
                    val (fw, fh) = jpegFrame(bytes) ?: return null
                    val swap = applyOrientation && swapsAxes(bytes)
                    val w = if (swap) fh else fw
                    val h = if (swap) fw else fh
                    if (w <= 0 || h <= 0) return null
                    KiteImageData(
                        width = w, height = h, bitsPerComponent = 8,
                        colorSpace = "DeviceRGB", kind = Kind.JPEG, encodedBytes = bytes, interpolate = true,
                    )
                }
                // Every other format ImageKodec knows. One without a decoder, as HEIC is until an app
                // installs its module, reads as null (#1291).
                else -> decodeOrNull { ImageKodec.decode(bytes, applyOrientation, target, cancellationCheck = decodeCheck()) }?.toKiteImageData()
                    ?.also { it.animation = KiteImageAnimation.of(bytes, applyOrientation, convertColor) }
                    ?: readablePart(bytes, applyOrientation, target, name, quiet)
            }
        }

        /**
         * The rows that can be read of a PNG, GIF, BMP, WebP or TIFF file whose decode failed, with the rest
         * transparent, or an image that draws as a placeholder when there are none (#1452). Null for
         * another format and for a file whose header does not parse.
         */
        private fun readablePart(bytes: ByteArray, applyOrientation: Boolean, target: ColorTarget, name: String?, quiet: Boolean): KiteImageData? {
            val info = ImageKodec.probeOrNull(bytes)?.takeIf { it.format in SALVAGED && it.width > 0 && it.height > 0 } ?: return null
            var damage: String? = null
            val part = decodeOrNull {
                runCatching { ImageKodec.decodePartial(bytes, cancellationCheck = decodeCheck()) }.onFailure { damage = it.message }.getOrThrow()
            }
            val rows = part?.readableRows ?: 0
            if (!quiet) kiteWarn(KiteWarningKind.Image) {
                "${name ?: "an image"}: the ${info.format} of ${info.width} by ${info.height} pixels is damaged, " +
                    "and $rows of its rows can be read: ${damage ?: part?.damage?.message}"
            }
            if (part == null || rows == 0) {
                val upright = applyOrientation && info.orientation.swapsAxes
                return if (upright) undecoded(info.height, info.width) else undecoded(info.width, info.height)
            }
            return decodeOrNull {
                val profile = info.colorProfile
                val coloured = if (target is ColorTarget.Srgb && profile != null) ImageKodec.convertToSrgb(part.bitmap, profile, target.intent, decodeCheck()) else part.bitmap
                (if (applyOrientation) coloured.oriented(info.orientation) else coloured).toKiteImageData()
            }
        }

        /** The formats that [ImageKodec.decodePartial] reads a part of, where a decode throws. */
        private val SALVAGED = setOf(ImageFormat.PNG, ImageFormat.GIF, ImageFormat.BMP, ImageFormat.WEBP, ImageFormat.TIFF)

        /** Whether the JPEG [b] has a scan and no end marker after it, as a file that was cut off (ITU-T T.81, B.1.1.3). */
        private fun jpegEndsEarly(b: ByteArray): Boolean {
            fun u8(i: Int) = b[i].toInt() and 0xFF
            var i = 2
            while (i + 3 < b.size && u8(i) == 0xFF && u8(i + 1) != 0xDA) {
                i += if (u8(i + 1) == 0xFF) 1 else 2 + ((u8(i + 2) shl 8) or u8(i + 3))
            }
            if (i + 3 >= b.size || u8(i) != 0xFF) return false
            // In a scan, a byte 0xFF is followed by 0 or a restart marker, so this pair is the marker.
            for (at in b.size - 2 downTo i) if (u8(at) == 0xFF && u8(at + 1) == 0xD9) return false
            return true
        }

        /**
         * A JPEG or JPEG 2000 file kept encoded, which a draw decodes at the size it draws, as a
         * PDF's are (#381). A comic page drawn as a thumbnail then never holds its full-size
         * samples, and the small image stays in a cache for the next draw (#839). A JPEG comes turned
         * by its orientation at that size too (#1451). Null for a JPEG 2000 file that its orientation
         * must turn, and for one whose headers name a coding ImageKodec does not decode, which then
         * decodes in full as before.
         */
        private fun encodedSamples(
            bytes: ByteArray, applyOrientation: Boolean, jpx: Boolean, target: ColorTarget, name: String? = null,
        ): KiteImageData? {
            val info = runCatching { ImageKodec.probe(bytes) }.getOrNull() ?: return null
            if (jpx && applyOrientation && info.orientation != io.github.yuroyami.imagekodec.Orientation.Normal) return null
            // A JPEG 2000 decode at a reduced size does not convert colour, so one with a profile decodes in full (#833).
            if (jpx && target is ColorTarget.Srgb && info.colorProfile != null) return null
            val lazy = (if (jpx) KiteImageSamples.jpx(bytes) else KiteImageSamples.jpeg(bytes, gray = false, target = target, upright = applyOrientation, name = name)) ?: return null
            val gray = lazy.colorSpace == "DeviceGray"
            return KiteImageData(
                lazy.width, lazy.height, 8, if (gray) "DeviceGray" else "DeviceRGB", Kind.RAW, encodedBytes = bytes,
                resolvedColorSpace = if (gray) KiteColorSpace.DeviceGray else KiteColorSpace.DeviceRGB,
                interpolate = true, samples = lazy,
            )
        }

        /**
         * Whether the EXIF orientation of the image file [bytes] turns it a quarter, so its upright
         * width is its stored height (#826). [bytes] may be the start of the file only, as long as
         * it holds the EXIF segment; false when it cannot tell.
         */
        public fun swapsAxes(bytes: ByteArray): Boolean =
            runCatching { ImageKodec.probe(bytes).orientation.swapsAxes }.getOrDefault(false)

        /**
         * The stored width and height of the image file [bytes] from its header, before any EXIF
         * orientation, which [swapsAxes] tells; null when it is no image ImageKodec knows. It
         * decodes no pixels, and [bytes] may be the start of the file only (#1287).
         */
        public fun encodedSize(bytes: ByteArray): Pair<Int, Int>? =
            runCatching { ImageKodec.probe(bytes) }.getOrNull()?.let { it.width to it.height }?.takeIf { (w, h) -> w > 0 && h > 0 }

        /**
         * Width, height and component count of a JPEG from its first SOF marker, or
         * null if [b] is not a JPEG. Walks the segment markers rather than assuming SOF
         * sits right after SOI (real files carry APPn/DQT segments first).
         */
        private fun jpegFrame(b: ByteArray): IntArray? {
            if (b.size < 4 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) return null
            var i = 2
            while (i + 1 < b.size) {
                if ((b[i].toInt() and 0xFF) != 0xFF) { i++; continue }
                var marker = b[i + 1].toInt() and 0xFF
                i += 2
                while (marker == 0xFF && i < b.size) { marker = b[i].toInt() and 0xFF; i++ } // fill bytes
                if (marker == 0xD8 || marker == 0xD9 || marker in 0xD0..0xD7) continue // no length payload
                if (i + 1 >= b.size) break
                val len = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                // SOF0..SOF15 carry the frame size, except DHT(C4)/JPG(C8)/DAC(CC).
                if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                    if (i + 7 >= b.size) return null
                    val height = ((b[i + 3].toInt() and 0xFF) shl 8) or (b[i + 4].toInt() and 0xFF)
                    val width = ((b[i + 5].toInt() and 0xFF) shl 8) or (b[i + 6].toInt() and 0xFF)
                    return intArrayOf(width, height, b[i + 7].toInt() and 0xFF)
                }
                if (len < 2) break
                i += len
            }
            return null
        }

        private fun resolveColorSpace(obj: PdfObject?, refs: IndirectResolver?): KiteColorSpace? {
            if (obj == null) return null
            return if (refs != null) {
                runCatching { KiteColorSpace.resolve(obj, refs) }.getOrNull()
            } else {
                // Without a resolver we can only recognise the device families by
                // name (Indexed/ICCBased need the document to fetch their data).
                when (colorSpaceName(obj)) {
                    "DeviceRGB", "RGB", "CalRGB" -> KiteColorSpace.DeviceRGB
                    "DeviceGray", "G", "CalGray" -> KiteColorSpace.DeviceGray
                    "DeviceCMYK", "CMYK" -> KiteColorSpace.DeviceCMYK
                    else -> null
                }
            }
        }

        private fun readDecode(obj: PdfObject?): DoubleArray? {
            val arr = obj as? PdfArray ?: return null
            if (arr.isEmpty()) return null
            val out = DoubleArray(arr.size) { i ->
                when (val v = arr[i]) {
                    is PdfReal -> v.value
                    is PdfInt -> v.value.toDouble()
                    else -> 0.0
                }
            }
            // Table 89: /Decode holds pairs of numbers. One that is not finite makes it unusable, and
            // the image reads with its default range, as with an array of the wrong length: a real of
            // 310 digits was Infinity, the sample map gave NaN, and roundToInt failed the page (#805).
            return out.takeIf { d -> d.all { it.isFinite() } }
        }

        /** [stream] with the values of its dictionary direct, where there is a resolver to read them with (#1075). */
        private fun direct(stream: PdfStream, refs: IndirectResolver?): PdfStream = if (refs == null) stream else stream.withDirectValues(refs)

        /** Convert an untrusted PDF integer without wrapping a Long into Int. */
        private fun positiveDimension(dict: PdfDictionary, key: String): Int? =
            dict.getInt(key)
                ?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }
                ?.toInt()

        /**
         * Decode an image's `/SMask` (ISO 32000-1 §11.6.5.2), a DeviceGray image
         * whose samples ARE the base image's per-pixel alpha, into a normalised
         * 8-bit grayscale buffer (0 = transparent, 255 = opaque).
         *
         * The mask is an ordinary image, so it takes the decoders a base image
         * takes (every filter chain, JPEG, JPEG 2000 and JBIG2), any bit depth, and its
         * own `/Decode` (#73, #74). A mask that still cannot decode is logged and
         * leaves the image opaque.
         */
        private fun loadSoftMask(
            dict: PdfDictionary,
            refs: IndirectResolver?,
        ): Triple<ByteArray?, Int, Int> {
            val none = Triple<ByteArray?, Int, Int>(null, 0, 0)
            val raw = dict["SMask"] ?: return none
            val mask = when {
                raw is PdfStream -> raw
                refs != null -> runCatching { raw.resolve(refs) }.getOrNull() as? PdfStream ?: return none
                else -> return none
            }
            return softMaskPlane(direct(mask, refs), refs)
        }

        /** The indices of a palette image of [bits] bits, which ImageKodec stretched to the range 0 to 255 (#1293). */
        private fun indicesOf(samples: ByteArray, bits: Int): ByteArray {
            if (bits >= 8) return samples
            val top = (1 shl bits) - 1
            return ByteArray(samples.size) { (((samples[it].toInt() and 0xFF) * top + 127) / 255).toByte() }
        }

        /** The samples of the mask image [mask] as an 8-bit alpha plane, or no mask when they cannot be read. */
        private fun softMaskPlane(mask: PdfStream, refs: IndirectResolver?): Triple<ByteArray?, Int, Int> {
            val none = Triple<ByteArray?, Int, Int>(null, 0, 0)
            val mdict = mask.dict
            val mw = positiveDimension(mdict, "Width") ?: return none
            val mh = positiveDimension(mdict, "Height") ?: return none
            if (mw.toLong() * mh > MAX_MASK_SOURCE) return tooLarge(mw, mh)
            val shrink = maskShrink(mw, mh)
            // The codecs shrink by 2, 4 or 8.
            val reduction = listOf(1, 2, 4).firstOrNull { it >= shrink } ?: 8
            val decoded: Triple<ByteArray, Int, Int> = when (pickKind(extractFilterNames(mdict["Filter"]))) {
                Kind.RAW -> {
                    val bytes = runCatching { FilterChain.decode(mask) }.getOrNull()
                    val bpc = (mdict.getInt("BitsPerComponent") ?: 8L).toInt()
                    bytes?.let { grayPlane(it, bpc, mw, mh, shrink) }
                }
                Kind.JPEG -> decodeOrNull {
                    val jpeg = jpegOf(mask).bytes
                    if (reduction == 1) ImageKodec.decode(jpeg, cancellationCheck = decodeCheck())
                    else ImageKodec.decodeReduced(jpeg, reduction, colorTarget = ColorTarget.Source, cancellationCheck = decodeCheck())
                }
                    ?.takeIf { it.width.toLong() * it.height <= MAX_MASK_SAMPLES }
                    ?.let { bm ->
                        val rgb = bm.toRgbBytes()
                        Triple(ByteArray(bm.width * bm.height) { rgb[it * 3] }, bm.width, bm.height)
                    }
                Kind.JPEG2000 -> decodeOrNull { JpxDecoder.decode(terminalBytesOf(mask).bytes, reduction, cancellationCheck = decodeCheck()) }
                    ?.takeIf { it.width.toLong() * it.height in 1..MAX_MASK_SAMPLES }
                    ?.let { jpx ->
                        val n = (jpx.pixelBytes.size / (jpx.width * jpx.height)).coerceAtLeast(1)
                        Triple(ByteArray(jpx.width * jpx.height) { jpx.pixelBytes[it * n] }, jpx.width, jpx.height)
                    }
                // One bit of DeviceGray a pixel, where 1 is white and so opaque (7.4.7, 11.6.5.3; #1289).
                Kind.JBIG2 -> decodeStencilBits(mask, mdict, mw, mh, refs)?.let { grayPlane(it, 1, mw, mh, shrink) }
                else -> null
            } ?: run {
                kiteWarn { "image: the soft mask could not be decoded, so the image paints opaque" }
                return none
            }
            val (alpha, aw, ah) = decoded
            // /Decode maps each sample before it becomes alpha, so [1 0] inverts it (#74).
            val dec = readDecode(mdict["Decode"] ?: mdict["D"])
            if (dec != null && dec.size >= 2 && (dec[0] != 0.0 || dec[1] != 1.0)) {
                for (i in alpha.indices) {
                    val v = dec[0] + (alpha[i].toInt() and 0xFF) / 255.0 * (dec[1] - dec[0])
                    alpha[i] = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt().toByte()
                }
            }
            return Triple(alpha, aw, ah)
        }

        /** The `/DecodeParms` of the last of [filters] filters of [dict] (ISO 32000-1, 7.3.8.2, Table 5), or null. */
        private fun lastFilterParams(dict: PdfDictionary, filters: Int): PdfDictionary? = when (val parms = dict["DecodeParms"]) {
            is PdfDictionary -> parms.takeIf { filters == 1 }
            is PdfArray -> parms.getOrNull(filters - 1) as? PdfDictionary
            else -> null
        }

        /**
         * [stream] with the `/Rows` of its fax parameters [fax], the ones of the last of [filters]
         * filters, raised to the image's [height]: MuPDF and PDFium decode past `/Rows` when the image
         * has more rows (#1296).
         */
        private fun withFaxRows(stream: PdfStream, fax: PdfDictionary?, filters: Int, height: Int): PdfStream {
            val rows = fax?.getInt("Rows") ?: return stream
            if (rows !in 1 until height) return stream
            val raised = PdfDictionary(LinkedHashMap(fax.map).apply { put("Rows", PdfInt(height.toLong())) })
            val parms = (stream.dict["DecodeParms"] as? PdfArray)?.let { PdfArray(it.items.toMutableList().apply { set(filters - 1, raised) }) } ?: raised
            return PdfStream(PdfDictionary(LinkedHashMap(stream.dict.map).apply { put("DecodeParms", parms) }), stream.rawBytes)
        }

        /**
         * One byte per sample from [bpc]-bit rows (each row starts on a byte), scaled to 0..255 and
         * averaged down by [shrink] on each side, with the size of the plane. The samples that [data]
         * is too short for are 0, so the image does not show there (#1296). Null for no data.
         */
        private fun grayPlane(data: ByteArray, bpc: Int, w: Int, h: Int, shrink: Int): Triple<ByteArray, Int, Int>? {
            if (data.isEmpty() || bpc !in SAMPLE_BITS) return null
            if (bpc == 8 && shrink == 1) return Triple(data.copyOf(w * h), w, h)
            val rowBytes = (w.toLong() * bpc + 7) / 8
            // Read past the end as 0, not padded: the size of the plane comes from an untrusted file.
            fun byteAt(i: Long): Int = if (i < data.size) data[i.toInt()].toInt() and 0xFF else 0
            val max = (1 shl minOf(bpc, 8)) - 1
            return averagedPlane(w, h, shrink) { x, y ->
                val row = y * rowBytes
                if (bpc >= 8) {
                    byteAt(row + x * (bpc / 8)) // the high byte of a 16-bit sample
                } else {
                    val bit = x.toLong() * bpc
                    val v = (byteAt(row + (bit ushr 3)) shr (8 - bpc - (bit and 7).toInt())) and max
                    v * 255 / max
                }
            }
        }

        /** The plane of the [sample]s, 0 to 255, of a [w] by [h] image, averaged down by [shrink] on each side, with its size. */
        private inline fun averagedPlane(w: Int, h: Int, shrink: Int, sample: (x: Int, y: Int) -> Int): Triple<ByteArray, Int, Int> {
            val outW = (w - 1) / shrink + 1
            val outH = (h - 1) / shrink + 1
            val out = ByteArray(outW * outH)
            for (oy in 0 until outH) {
                val y0 = oy * shrink
                val y1 = minOf(h, y0 + shrink)
                for (ox in 0 until outW) {
                    val x0 = ox * shrink
                    val x1 = minOf(w, x0 + shrink)
                    var sum = 0
                    for (y in y0 until y1) for (x in x0 until x1) sum += sample(x, y)
                    val n = (x1 - x0) * (y1 - y0)
                    out[oy * outW + ox] = ((sum + n / 2) / n).toByte()
                }
            }
            return Triple(out, outW, outH)
        }

        /** By how much each side of a mask of [w] by [h] pixels averages down, so that its plane holds at most [MAX_MASK_SAMPLES] (#1294). */
        private fun maskShrink(w: Int, h: Int): Int {
            var f = 1
            while (((w - 1L) / f + 1) * ((h - 1L) / f + 1) > MAX_MASK_SAMPLES) f++
            return f
        }

        /** Stands for a mask that is too large to read, which is not the same as no mask. The image then draws as a placeholder. */
        private fun tooLarge(w: Int, h: Int): Triple<ByteArray?, Int, Int> {
            kiteWarn { "image: a mask of $w by $h pixels is too large, so the image draws as a placeholder" }
            return Triple(null, -1, -1)
        }

        /**
         * The `/Matte` of an image's `/SMask` as RGB (ISO 32000-1, 11.6.5.3). It has one
         * component per component of the image's own colour space, so it is null when
         * that space is unknown or indexed, or when the count does not match.
         */
        private fun loadMatte(dict: PdfDictionary, refs: IndirectResolver?, cs: KiteColorSpace?): RgbColor? {
            if (cs == null || cs is KiteColorSpace.Indexed) return null
            val raw = dict["SMask"] ?: return null
            val mask = (if (raw is PdfStream || refs == null) raw else runCatching { raw.resolve(refs) }.getOrNull())
                as? PdfStream ?: return null
            val matte = readDecode(direct(mask, refs).dict["Matte"]) ?: return null
            if (matte.size != cs.componentCount) return null
            return runCatching { cs.toRgb(matte) }.getOrNull()
        }

        /**
         * True when the image dictionary carries a `/SMask` worth reading. A
         * present-but-empty entry (`null`, `/None`) counts as absent, so a
         * `/Mask` next to it is still honoured.
         */
        private fun hasSoftMask(dict: PdfDictionary): Boolean {
            val v = dict["SMask"] ?: return false
            return v !== PdfNull && (v as? PdfName)?.value != "None"
        }

        /**
         * Decode a stencil `/Mask` (ISO 32000-1 §8.9.6) into the same 8-bit
         * alpha plane [loadSoftMask] produces, so both masking forms composite
         * through one tested path.
         *
         * The mask is a 1-bit image XObject that says which of the base image's
         * pixels may be painted. With the default `/Decode [0 1]` a 0 sample
         * paints (alpha 255) and a 1 sample is masked out (alpha 0); `/Decode
         * [1 0]` on the mask stream swaps the two. The mask has its own
         * resolution, which the raster path resamples.
         *
         * Scope: masks the filter chain decodes (Flate, LZW, CCITT, …) and
         * JBIG2 masks, which is what scanner output carries. Anything else, or a
         * mask that fails to decode, returns no mask, leaving the image painted
         * unmasked rather than blanking the page. A mask with
         * more than 1 bit per sample and no stencil flag is read as a soft mask.
         */
        private fun loadStencilMask(
            dict: PdfDictionary,
            refs: IndirectResolver?,
        ): Triple<ByteArray?, Int, Int> {
            val none = Triple<ByteArray?, Int, Int>(null, 0, 0)
            val raw = dict["Mask"] ?: return none
            val mask = when {
                raw is PdfStream -> raw
                refs != null -> runCatching { raw.resolve(refs) }.getOrNull() as? PdfStream ?: return none
                else -> return none
            }.let { direct(it, refs) }
            val mdict = mask.dict
            val isStencil = (mdict["ImageMask"] as? PdfBoolean)?.value == true ||
                (mdict["IM"] as? PdfBoolean)?.value == true
            // §8.9.6 requires /ImageMask true. A 1-bit stream without the flag is
            // still read as a stencil. A deeper one can only be a soft mask under
            // the wrong key, so its samples become alpha, as in MuPDF (#160).
            if (!isStencil && (mdict.getInt("BitsPerComponent") ?: 8L) != 1L) return softMaskPlane(mask, refs)
            val mw = positiveDimension(mdict, "Width") ?: return none
            val mh = positiveDimension(mdict, "Height") ?: return none
            // Untrusted dimensions: refuse to read a mask no real scan needs.
            if (mw.toLong() * mh > MAX_MASK_SOURCE) return tooLarge(mw, mh)
            val bits = decodeStencilBits(mask, mdict, mw, mh, refs)?.takeIf { it.isNotEmpty() } ?: return none
            val rowBytes = (mw + 7) / 8
            val invert = readDecode(mdict["Decode"] ?: mdict["D"])
                ?.let { it.size >= 2 && it[0] == 1.0 } == true
            val (alpha, aw, ah) = averagedPlane(mw, mh, maskShrink(mw, mh)) { x, y ->
                val at = y.toLong() * rowBytes + (x ushr 3)
                // Where the stencil's data is missing, the image is masked out (#1296).
                if (at >= bits.size) 0 else {
                    val bit = (bits[at.toInt()].toInt() shr (7 - (x and 7))) and 1
                    if ((bit == 1) == invert) 255 else 0
                }
            }
            return Triple(alpha, aw, ah)
        }

        /** The stencil's 1-bit samples, packed MSB-first per byte-aligned row. */
        private fun decodeStencilBits(
            mask: PdfStream,
            mdict: PdfDictionary,
            mw: Int,
            mh: Int,
            refs: IndirectResolver?,
        ): ByteArray? = when (pickKind(extractFilterNames(mdict["Filter"] ?: mdict["F"]))) {
            Kind.RAW -> runCatching { FilterChain.decode(mask) }.getOrNull()
            // JBIG2 stencils are the common case in MRC scans. The decoder
            // already emits PDF's convention (0 = the marked, painted sample).
            // Same prefix-filter requirement as an image's own JBIG2Decode (D-5).
            Kind.JBIG2 -> {
                val terminal = terminalBytesOf(mask)
                val globals = loadJbig2Globals(terminal.terminalParams, mdict["DecodeParms"], refs)
                decodeOrNull { Jbig2Decoder.decode(terminal.bytes, globals, mw, mh, cancellationCheck = decodeCheck()) }
            }
            else -> null
        }

        /**
         * [terminalBytesOf] for a `DCTDecode` stream, from its first start marker on: a producer that
         * writes two line ends after `stream` leaves a byte before the data (#1290). A file of three
         * components without an Adobe marker gets one that says what `/ColorTransform 0` says, since
         * that is where the decoder looks (ISO 32000-1, 7.4.8, Table 13; #1286).
         */
        private fun jpegOf(stream: PdfStream): TerminalDecodeResult {
            val terminal = terminalBytesOf(stream)
            val found = terminal.bytes
            val start = (0 until minOf(found.size - 1, MAX_JPEG_LEAD)).firstOrNull { found[it] == 0xFF.toByte() && found[it + 1] == 0xD8.toByte() } ?: 0
            val jpeg = if (start == 0) found else found.copyOfRange(start, found.size)
            val stored = terminal.terminalParams?.getInt("ColorTransform") == 0L && jpegFrame(jpeg)?.get(2) == 3 && !hasAdobeMarker(jpeg)
            return TerminalDecodeResult(if (stored) jpeg.copyOf(2) + ADOBE_NO_TRANSFORM + jpeg.copyOfRange(2, jpeg.size) else jpeg, terminal.terminalParams)
        }

        /** Whether an APP14 segment of Adobe stands before the first scan of [jpeg]. */
        private fun hasAdobeMarker(jpeg: ByteArray): Boolean {
            var i = 2
            while (i + 3 < jpeg.size) {
                if (jpeg[i] != 0xFF.toByte()) { i++; continue }
                val marker = jpeg[i + 1].toInt() and 0xFF
                if (marker == 0xFF) { i++; continue }
                if (marker == 0xDA) return false
                if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD9) { i += 2; continue }
                val length = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
                if (marker == 0xEE && length >= 14 && i + 9 <= jpeg.size && jpeg.decodeToString(i + 4, i + 9) == "Adobe") return true
                i += 2 + maxOf(length, 2)
            }
            return false
        }

        /** The bytes in which the start marker of a JPEG is looked for. */
        private const val MAX_JPEG_LEAD = 1024

        /** The APP14 segment of Adobe, version 100, with a transform of 0: the components are stored as they are. */
        private val ADOBE_NO_TRANSFORM = byteArrayOf(-1, 0xEE.toByte(), 0, 14, 'A'.code.toByte(), 'd'.code.toByte(), 'o'.code.toByte(), 'b'.code.toByte(), 'e'.code.toByte(), 0, 100, 0, 0, 0, 0, 0)

        /**
         * [FilterChain.decodeToTerminal], defensively: a malformed `/Filter` or
         * `/DecodeParms` shape falls back to the stream's own raw bytes and no
         * terminal params, the same as an unfiltered stream, rather than
         * aborting the image.
         */
        private fun terminalBytesOf(stream: PdfStream): TerminalDecodeResult =
            runCatching { FilterChain.decodeToTerminal(stream) }
                .getOrElse { TerminalDecodeResult(stream.rawBytes, null) }

        /**
         * [jpeg] with an EOI marker at its end (ITU-T T.81, B.1.1.3) when none is near it, as libjpeg
         * reads a file that was cut short: ImageKodec refuses one without, and most of the picture is
         * there (#1148).
         */
        private fun withEndOfImage(jpeg: ByteArray): ByteArray {
            if (jpegFrame(jpeg) == null) return jpeg
            for (i in maxOf(0, jpeg.size - 1024)..jpeg.size - 2) if (jpeg[i] == 0xFF.toByte() && jpeg[i + 1] == 0xD9.toByte()) return jpeg
            return jpeg + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        }

        /**
         * Read a colour-key `/Mask` (ISO 32000-1 §8.9.6): an array of 2 × n
         * source-sample bounds. Anything malformed (odd length, non-integer
         * entries) is dropped, leaving the image opaque.
         */
        private fun loadColorKeyMask(dict: PdfDictionary, refs: IndirectResolver?): IntArray? {
            val raw = dict["Mask"] ?: return null
            val arr = when {
                raw is PdfArray -> raw
                refs != null -> runCatching { raw.resolve(refs) }.getOrNull() as? PdfArray ?: return null
                else -> return null
            }
            // The caller's dictionary holds its values direct already, the items of this array too.
            if (arr.isEmpty() || arr.size % 2 != 0) return null
            val out = IntArray(arr.size)
            for (i in arr.indices) out[i] = arr[i].asLongOrNull()?.toInt() ?: return null
            return out
        }

        /**
         * Resample a masked image up onto its mask's own pixel grid when the
         * mask, stencil or soft, is the finer of the two. A soft edge cut at
         * high resolution over a small photo is the same case as a scan (#75).
         * A mask that is finer in one direction only keeps its detail there, and
         * the image keeps its own in the other (#1332).
         *
         * Both are mapped to the same unit square, so either grid composites
         * faithfully, but they are not equally good: MRC scans (the layered
         * form scanners produce) put a 300 dpi stencil over a 75 dpi block of
         * ink, and resampling the stencil DOWN to the ink would throw away the
         * glyph shapes that carry the text. Resampling the ink UP loses
         * nothing, because a flat ink layer holds no detail of its own.
         *
         * Only 8-bpc [Kind.RAW] samples move (which covers JPX, JPEG and Flate
         * ink layers). Anything else keeps its grid and is composited by the
         * raster path's nearest-neighbour remap, which still paints the right
         * pixels, just more coarsely. [MAX_ALIGNED_SAMPLES] caps the work,
         * since both sizes come from an untrusted file. A larger mask averages
         * down to fit, since the grid of a coarse ink would lose its shapes.
         */
        private fun KiteImageData.alignedToMaskGrid(): KiteImageData {
            // The mask check comes first: reading the samples of an image that decodes on demand decodes it.
            val mask = softMaskAlpha
            if (mask == null || kind != Kind.RAW || isImageMask) return this
            val src = pixelBytes ?: return this
            if (bitsPerComponent != 8 || width <= 0 || height <= 0) return this
            if (softMaskWidth <= width && softMaskHeight <= height) return this
            if (mask.size < softMaskWidth.toLong() * softMaskHeight) return this
            val comps = resolvedColorSpace?.componentCount ?: (src.size / (width * height))
            if (comps !in 1..4 || src.isEmpty()) return this
            var f = 1
            while (maxOf((softMaskWidth - 1L) / f + 1, width.toLong()) * maxOf((softMaskHeight - 1L) / f + 1, height.toLong()) > MAX_ALIGNED_SAMPLES) {
                f++
                if ((softMaskWidth - 1) / f < width && (softMaskHeight - 1) / f < height) return this
            }
            val (fitted, mw, mh) = if (f == 1) Triple(mask, softMaskWidth, softMaskHeight) else {
                averagedPlane(softMaskWidth, softMaskHeight, f) { x, y -> mask[y * softMaskWidth + x].toInt() and 0xFF }
            }
            val gw = maxOf(mw, width)
            val gh = maxOf(mh, height)
            val onGrid = if (gw == mw && gh == mh) fitted else ByteArray(gw * gh) { i ->
                fitted[((i / gw).toLong() * mh / gh).toInt() * mw + ((i % gw).toLong() * mw / gw).toInt()]
            }
            // The grid holds the ink's own size and is within the limit, so the padding of short data is too (#1296).
            val whole = width * height * comps
            // The ink keeps its own size: a draw spreads it over the mask's grid at the size it
            // draws, so a page drawn smaller never holds a full copy on that grid (#476).
            return KiteImageData(
                width = gw, height = gh, bitsPerComponent = 8, colorSpace = colorSpace,
                kind = Kind.RAW, encodedBytes = ByteArray(0),
                softMaskAlpha = onGrid, softMaskWidth = gw, softMaskHeight = gh, softMaskMatte = softMaskMatte,
                resolvedColorSpace = resolvedColorSpace, decode = decode,
                isImageMask = false, maskFill = maskFill, colorKeyMask = colorKeyMask, interpolate = interpolate,
                ink = InkLayer(width, height, comps, if (src.size < whole) src.copyOf(whole) else src), original = original,
            )
        }

        /** Ceiling on the samples of a mask in its file: an A0 plan at 300 dpi has 139 million. It caps what a broken file can ask for. */
        private const val MAX_MASK_SOURCE = 400_000_000L

        /** Ceiling on the samples of the plane that a mask becomes (a 600 dpi A4 page is about 35 million). */
        private const val MAX_MASK_SAMPLES = 40_000_000L

        /** Ceiling on the composite grid an image may be resampled up to. */
        private const val MAX_ALIGNED_SAMPLES = 16_000_000L

        /**
         * The shared JBIG2 globals stream, decoded. [parms] is the JBIG2
         * filter's own `/DecodeParms` entry, already picked out by
         * [terminalBytesOf] / [FilterChain.decodeToTerminal] at the position
         * aligned with `/JBIG2Decode` in `/Filter` (ISO 32000-1 §7.4, Table
         * 5), so a chain such as `[/FlateDecode /JBIG2Decode]` with
         * `/DecodeParms [null << /JBIG2Globals 7 0 R >>]` reads the second
         * entry rather than guessing at the whole array's shape here too.
         *
         * A bare (non-array) `/DecodeParms` is positionally valid only at
         * index 0 (`extractDecodeParms`), so [parms] is null whenever a
         * writer puts a bare dictionary on a chain where JBIG2Decode is not
         * the first filter, out of spec but not rare. When that happens,
         * [rawDecodeParms], the stream's whole unresolved `/DecodeParms`
         * value, is searched by content for a `/JBIG2Globals` key instead:
         * the same recovery the pre-D-5 code did unconditionally, now used
         * only once the positional read comes up empty, so a correctly
         * positioned array is never second-guessed.
         */
        private fun loadJbig2Globals(
            parms: PdfDictionary?,
            rawDecodeParms: PdfObject?,
            refs: IndirectResolver?,
        ): ByteArray? {
            fun res(o: PdfObject?) = if (refs != null && o != null) runCatching { o.resolve(refs) }.getOrNull() else o
            val found = parms ?: when (val d = res(rawDecodeParms)) {
                is PdfDictionary -> d
                is PdfArray -> d.mapNotNull { res(it) as? PdfDictionary }.firstOrNull { it["JBIG2Globals"] != null }
                else -> null
            } ?: return null
            val gs = res(found["JBIG2Globals"]) as? PdfStream ?: return null
            return runCatching { FilterChain.decode(gs) }.getOrNull() ?: gs.rawBytes
        }

        private fun colorSpaceName(obj: PdfObject?): String = when (obj) {
            is PdfName -> obj.value
            is PdfArray -> (obj.firstOrNull() as? PdfName)?.value ?: "DeviceRGB"
            else -> "DeviceRGB"
        }

        private fun extractFilterNames(value: PdfObject?): List<String> = when (value) {
            null -> emptyList()
            is PdfName -> listOf(value.value)
            is PdfArray -> value.mapNotNull { (it as? PdfName)?.value }
            else -> emptyList()
        }

        private fun pickKind(filters: List<String>): Kind {
            // The outermost filter (last in the chain) decides what the bytes look like.
            for (filter in filters.reversed()) {
                when (filter) {
                    "DCTDecode", "DCT" -> return Kind.JPEG
                    "JPXDecode" -> return Kind.JPEG2000
                    "JBIG2Decode" -> return Kind.JBIG2
                    // CCITTFaxDecode is decoded by the filter chain → raw pixels.
                    else -> { /* raw-wrapper or unknown: keep scanning */ }
                }
            }
            return if (filters.isEmpty()) Kind.RAW
            else if (filters.all { it in OK_RAW_WRAPPERS }) Kind.RAW
            else Kind.UNKNOWN
        }

        private val FAX_FILTERS = setOf("CCITTFaxDecode", "CCF")

        private val SAMPLE_BITS = setOf(1, 2, 4, 8, 16)

        private val OK_RAW_WRAPPERS = setOf(
            "FlateDecode", "Fl", "BrotliDecode", "Br", "ASCIIHexDecode", "AHx", "ASCII85Decode", "A85",
            "RunLengthDecode", "RL", "LZWDecode", "LZW", "CCITTFaxDecode", "CCF",
        )
    }
}
