package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.parser.withDirectValues
import kotlin.math.pow

/**
 * Colour-space resolution + sample-to-RGB conversion (ISO 32000-1 §8.6).
 *
 * Supported families:
 *   - DeviceGray / DeviceRGB / DeviceCMYK (the device families)
 *   - Indexed (palette lookup; base is one of the device families)
 *   - ICCBased: converts through the profile (see [IccProfile]), and falls
 *     back to `/Alternate` or a device space by `/N` when the profile cannot be read.
 *   - CalGray, CalRGB, Lab: gamma, whitepoint and (for CalRGB) the CIE
 *     matrix are applied through the same XYZ-to-sRGB path.
 *
 * Separation / DeviceN resolve through their tint-transform function (see
 * [DeviceN] below). The Pattern colour space is handled by the renderer,
 * which paints the pattern cell / shading instead of a flat colour.
 *
 * Conversion always lands in [RgbColor] for the renderer; sRGB component
 * values 0..1. Out-of-gamut colours are clamped, never thrown.
 */
public sealed class KiteColorSpace {

    /** Number of input components (1 for Gray, 3 for RGB/Lab, 4 for CMYK). */
    public abstract val componentCount: Int

    /** Convert a sample (one float per component, all in [0,1]) to RGB. */
    public abstract fun toRgb(components: DoubleArray): RgbColor

    /** Default fill colour at "the colour space is set to me": black-equivalent. */
    public open fun defaultColor(): RgbColor = RgbColor.BLACK

    /**
     * True when painting in this space has no effect on the page: a
     * Separation whose colorant is `None` (ISO 32000-1, 8.6.6.4). The renderer
     * skips fills, strokes, text and images in such a space.
     */
    public open val paintsNothing: Boolean get() = false

    /**
     * 8-bit inks of a four-component space as 0xRRGGBB, the path of an 8-bit CMYK image.
     * DeviceCMYK and a CMYK ICC table convert with no allocation.
     */
    internal open fun cmyk8(c: Int, m: Int, y: Int, k: Int): Int {
        val rgb = toRgb(doubleArrayOf(c / 255.0, m / 255.0, y / 255.0, k / 255.0))
        fun byte(v: Double) = (v * 255.0 + 0.5).toInt().coerceIn(0, 255)
        return (byte(rgb.r) shl 16) or (byte(rgb.g) shl 8) or byte(rgb.b)
    }

    /**
     * The value component [index] takes at the lowest and the highest sample:
     * the default `/Decode` of ISO 32000-1, Table 90. That is 0 to 1 except
     * where the space declares its own range, as Lab does.
     */
    internal open fun componentMin(index: Int): Double = 0.0
    internal open fun componentMax(index: Int): Double = 1.0

    /**
     * This space converting through [intent], with or without black point compensation
     * (ISO 32000-1, 8.6.5.8). Only an ICC profile with a table per intent, and a space built
     * on one, converts differently, so every other space returns itself.
     */
    public open fun withIntent(intent: KiteRenderingIntent, blackPointCompensation: Boolean = true): KiteColorSpace = this

    /** The spaces [withIntent] built from this one, two per intent. */
    private var renderings: Array<KiteColorSpace?>? = null

    /** The space of [intent] and [bpc], which [build] makes the first time. */
    internal fun rendering(intent: KiteRenderingIntent, bpc: Boolean, build: () -> KiteColorSpace): KiteColorSpace {
        val all = renderings ?: arrayOfNulls<KiteColorSpace>(8).also { renderings = it }
        val slot = 2 * intent.ordinal + if (bpc) 1 else 0
        return all[slot] ?: build().also { all[slot] = it }
    }

    /**
     * For a space that converts by one tone curve per component, then one matrix to
     * linear sRGB, then the sRGB encoding: those parts, which the raster path runs
     * from tables. Null for every other space.
     */
    internal open val curveMatrix: CurveMatrix? get() = null

    public object DeviceGray : KiteColorSpace() {
        override val componentCount: Int = 1
        override fun toRgb(components: DoubleArray): RgbColor {
            val g = components.getOrElse(0) { 0.0 }.coerceIn(0.0, 1.0)
            return RgbColor(g, g, g)
        }
    }

    public object DeviceRGB : KiteColorSpace() {
        override val componentCount: Int = 3
        override fun toRgb(components: DoubleArray): RgbColor = RgbColor(
            components.getOrElse(0) { 0.0 }.coerceIn(0.0, 1.0),
            components.getOrElse(1) { 0.0 }.coerceIn(0.0, 1.0),
            components.getOrElse(2) { 0.0 }.coerceIn(0.0, 1.0),
        )
    }

    public object DeviceCMYK : KiteColorSpace() {
        override val componentCount: Int = 4

        override fun cmyk8(c: Int, m: Int, y: Int, k: Int): Int = AdobeCmyk.rgb(c, m, y, k)

        /**
         * The conversion of PDFium, which approximates Adobe's from US Web Coated (SWOP) to
         * sRGB and agrees with MuPDF's ICC conversion within a level or two. ISO 32000-1,
         * 8.6.4.4 leaves this conversion to the reader (#299).
         */
        override fun toRgb(components: DoubleArray): RgbColor = AdobeCmyk.toRgb(
            components.getOrElse(0) { 0.0 },
            components.getOrElse(1) { 0.0 },
            components.getOrElse(2) { 0.0 },
            components.getOrElse(3) { 0.0 },
        )

        /** The initial colour, black ink alone (ISO 32000-1, 8.6.4.4), converted like any other. */
        override fun defaultColor(): RgbColor = AdobeCmyk.toRgb(0.0, 0.0, 0.0, 1.0)
    }

    /**
     * Indexed colour space. Each sample is a single byte 0..hival that indexes
     * into [palette]; the palette stores [base.componentCount] bytes per entry.
     */
    public class Indexed(
        public val base: KiteColorSpace,
        public val hival: Int,
        public val palette: ByteArray,
    ) : KiteColorSpace() {
        override val componentCount: Int = 1

        // Resolve the whole palette to RGB once, then every lookup is an array
        // index, with no per-pixel/per-sample DoubleArray alloc or base conversion.
        // ISO 32000-1, 8.6.6.3: a palette byte spans the base space's own range,
        // so a Lab lightness byte of 255 is 100, not 1 (#147).
        private val lut: Array<RgbColor> by lazy {
            val comp = base.componentCount
            val lo = DoubleArray(comp) { base.componentMin(it) }
            val hi = DoubleArray(comp) { base.componentMax(it) }
            // 8.6.6.3: hival is 0 to 255. A larger one sized a table of hival + 1 colours, so a
            // page of a few hundred bytes asked for gigabytes, or wrapped negative (#970).
            Array(hival.coerceIn(0, MAX_HIVAL) + 1) { idx ->
                val off = idx * comp
                if (off + comp > palette.size) RgbColor.BLACK
                else base.toRgb(DoubleArray(comp) { i -> lo[i] + (palette[off + i].toInt() and 0xFF) / 255.0 * (hi[i] - lo[i]) })
            }
        }

        // ISO 32000-1, 8.6.6.3: the operand is an integer index, used unscaled
        // and clamped, not a 0 to 1 fraction (#81).
        override fun toRgb(components: DoubleArray): RgbColor = colorAt(components.getOrElse(0) { 0.0 }.toInt())

        // 8.6.8: selecting the space sets index 0, so the colour is palette entry 0.
        override fun defaultColor(): RgbColor = lut[0]

        /** Direct palette lookup by integer index, clamped to the palette. */
        public fun colorAt(index: Int): RgbColor = lut[index.coerceIn(0, lut.size - 1)]

        override fun withIntent(intent: KiteRenderingIntent, blackPointCompensation: Boolean): KiteColorSpace {
            val b = base.withIntent(intent, blackPointCompensation)
            return if (b === base) this else rendering(intent, blackPointCompensation) { Indexed(b, hival, palette) }
        }
    }

    /**
     * Separation / DeviceN colour space (§8.6.6.4). [componentCount] tint values
     * are fed through [tintTransform] to produce colours in [alternate], which
     * converts them to RGB. Separation is the n=1 special case.
     */
    public class DeviceN(
        override val componentCount: Int,
        public val alternate: KiteColorSpace,
        public val tintTransform: KiteFunction,
        /** Colorant names; a single "None" Separation paints nothing. */
        public val names: List<String>,
    ) : KiteColorSpace() {
        private val isNone = names.size == 1 && names[0] == "None"
        override val paintsNothing: Boolean get() = isNone
        override fun toRgb(components: DoubleArray): RgbColor {
            if (isNone) return RgbColor.WHITE
            val tint = tintTransform.evaluate(components)
            return alternate.toRgb(tint)
        }
        // A separation at full tint (1.0) is its "solid" colour; default to that.
        override fun defaultColor(): RgbColor =
            if (isNone) RgbColor.WHITE else alternate.toRgb(tintTransform.evaluate(DoubleArray(componentCount) { 1.0 }))

        override fun withIntent(intent: KiteRenderingIntent, blackPointCompensation: Boolean): KiteColorSpace {
            val alt = alternate.withIntent(intent, blackPointCompensation)
            return if (alt === alternate) this else rendering(intent, blackPointCompensation) { DeviceN(componentCount, alt, tintTransform, names) }
        }
    }

    /**
     * An `/ICCBased` space whose profile could be read: the colour goes
     * through the profile's tone curves and colorant matrix rather than being
     * treated as device RGB or grey. See [IccProfile] for what is read.
     */
    public class IccBased(private val profile: IccProfile) : KiteColorSpace() {
        override val componentCount: Int = profile.componentCount
        internal val fileBytes: ByteArray? get() = profile.fileBytes
        override fun toRgb(components: DoubleArray): RgbColor = profile.toRgb(components)
        override val curveMatrix: CurveMatrix? get() = profile.curveMatrix
        override fun cmyk8(c: Int, m: Int, y: Int, k: Int): Int = profile.cmyk8(c, m, y, k) ?: super.cmyk8(c, m, y, k)

        override fun withIntent(intent: KiteRenderingIntent, blackPointCompensation: Boolean): KiteColorSpace {
            val p = profile.forRendering(intent, blackPointCompensation)
            return if (p === profile) this else rendering(intent, blackPointCompensation) { IccBased(p) }
        }
    }

    /**
     * CalGray (ISO 32000-1, 8.6.5.2): XYZ = WhitePoint * A^Gamma, then the
     * shared XYZ-to-sRGB conversion. A whitepoint input renders exactly white.
     */
    public class CalGray(
        private val whitePoint: DoubleArray,
        private val gamma: Double,
    ) : KiteColorSpace() {
        override val componentCount: Int = 1
        private val srgb = XyzToSrgb(whitePoint)
        override fun toRgb(components: DoubleArray): RgbColor {
            val a = components.getOrElse(0) { 0.0 }.coerceIn(0.0, 1.0).pow(gamma)
            return srgb.convert(whitePoint[0] * a, whitePoint[1] * a, whitePoint[2] * a)
        }
    }

    /**
     * CalRGB (ISO 32000-1, 8.6.5.3): per-channel Gamma, then the 3x3 CIE
     * Matrix (column-major, per the spec) into XYZ and on to sRGB. With no
     * Matrix the gamma'd channels are treated as sRGB directly, the device
     * behaviour every viewer degrades to for the common matrix-less dict.
     */
    public class CalRGB(
        private val whitePoint: DoubleArray,
        private val gamma: DoubleArray,
        private val matrix: DoubleArray?,
    ) : KiteColorSpace() {
        override val componentCount: Int = 3
        private val srgb = XyzToSrgb(whitePoint)

        override val curveMatrix: CurveMatrix? by lazy {
            val m = matrix ?: return@lazy null
            // /Matrix is column-major: X = m[0] A + m[3] B + m[6] C.
            CurveMatrix(List(3) { c -> { v: Double -> v.coerceIn(0.0, 1.0).pow(gamma[c]) } }, srgb.after(DoubleArray(9) { i -> m[3 * (i % 3) + i / 3] }))
        }

        override fun toRgb(components: DoubleArray): RgbColor {
            val a = components.getOrElse(0) { 0.0 }.coerceIn(0.0, 1.0).pow(gamma[0])
            val b = components.getOrElse(1) { 0.0 }.coerceIn(0.0, 1.0).pow(gamma[1])
            val c = components.getOrElse(2) { 0.0 }.coerceIn(0.0, 1.0).pow(gamma[2])
            val m = matrix ?: return RgbColor(a, b, c)
            return srgb.convert(
                m[0] * a + m[3] * b + m[6] * c,
                m[1] * a + m[4] * b + m[7] * c,
                m[2] * a + m[5] * b + m[8] * c,
            )
        }
    }

    /**
     * CIE 1976 L*a*b* colour space (§8.6.5.4). Components are actual L (0..100)
     * and a/b (per /Range), converted via XYZ to sRGB using the /WhitePoint.
     */
    public class Lab(
        private val whitePoint: DoubleArray,
        rangeAB: DoubleArray,
    ) : KiteColorSpace() {
        override val componentCount: Int = 3
        /** The /Range in order. A reversed pair is turned round, and a range that lacks a number counts as absent. */
        private val rangeAB: DoubleArray =
            if (rangeAB.size < 4 || rangeAB.any { it.isNaN() }) doubleArrayOf(-100.0, 100.0, -100.0, 100.0)
            else doubleArrayOf(
                minOf(rangeAB[0], rangeAB[1]), maxOf(rangeAB[0], rangeAB[1]),
                minOf(rangeAB[2], rangeAB[3]), maxOf(rangeAB[2], rangeAB[3]),
            )
        private val srgb = XyzToSrgb(whitePoint)
        override fun toRgb(components: DoubleArray): RgbColor {
            val L = components.getOrElse(0) { 0.0 }.coerceIn(0.0, 100.0)
            val a = components.getOrElse(1) { 0.0 }.coerceIn(rangeAB[0], rangeAB[1])
            val bb = components.getOrElse(2) { 0.0 }.coerceIn(rangeAB[2], rangeAB[3])
            val fy = (L + 16.0) / 116.0
            val fx = fy + a / 500.0
            val fz = fy - bb / 200.0
            fun g(t: Double): Double { val t3 = t * t * t; return if (t3 > 0.008856) t3 else (t - 16.0 / 116.0) / 7.787 }
            return srgb.convert(whitePoint[0] * g(fx), whitePoint[1] * g(fy), whitePoint[2] * g(fz))
        }

        // ISO 32000-1, Table 90: L spans 0 to 100, a and b their declared /Range.
        override fun componentMin(index: Int): Double = when (index) { 0 -> 0.0; 1 -> rangeAB[0]; else -> rangeAB[2] }
        override fun componentMax(index: Int): Double = when (index) { 0 -> 100.0; 1 -> rangeAB[1]; else -> rangeAB[3] }
    }

    /**
     * Fallback for spaces we don't fully model. Routes to grey.
     *
     * [patternBase] is the underlying space of `[/Pattern base]`: an uncoloured tiling
     * pattern takes its colour in that space from the operands before its name
     * (ISO 32000-1, 8.7.3.3). Null for every other space.
     */
    public class Unsupported(
        public val name: String,
        override val componentCount: Int,
        public val patternBase: KiteColorSpace?,
    ) : KiteColorSpace() {
        public constructor(name: String, componentCount: Int) : this(name, componentCount, null)

        override fun toRgb(components: DoubleArray): RgbColor {
            // Average the components as a rough grey approximation. No usable
            // component means black, never NaN, which no clamp catches (#151).
            val usable = components.take(componentCount).filter { it.isFinite() }
            val avg = if (usable.isEmpty()) 0.0 else usable.average().coerceIn(0.0, 1.0)
            return RgbColor(avg, avg, avg)
        }
    }

    public companion object {

        public fun resolve(obj: PdfObject?, refs: IndirectResolver): KiteColorSpace = resolve(obj, refs, 0)

        /** A space that names itself as its own base or alternate stops at this depth. */
        private const val MAX_NESTING = 8

        private fun resolve(obj: PdfObject?, refs: IndirectResolver, depth: Int): KiteColorSpace {
            if (depth > MAX_NESTING) return DeviceGray
            val resolved = obj?.resolve(refs) ?: return DeviceGray
            return when (resolved) {
                is PdfName -> resolveByName(resolved.value)
                is PdfArray -> resolveArray(resolved, refs, depth)
                else -> DeviceGray
            }
        }

        private fun resolveByName(name: String): KiteColorSpace = when (name) {
            "DeviceGray", "G" -> DeviceGray
            "DeviceRGB", "RGB" -> DeviceRGB
            // PDF Reference 1.7, 4.5.4: a reader renders CalCMYK as DeviceCMYK, as MuPDF does; it read as
            // DeviceGray, so its four operands painted one grey (#786).
            "DeviceCMYK", "CMYK", "CalCMYK" -> DeviceCMYK
            // Pattern / CalGray / CalRGB / Lab without alternates collapse to grey.
            else -> DeviceGray
        }

        private fun resolveArray(array: PdfArray, refs: IndirectResolver, depth: Int): KiteColorSpace {
            // A number or a name of the array may be a reference (ISO 32000-1, 7.3.10, #1075).
            val arr = array.withDirectValues(refs)
            val tag = (arr.firstOrNull() as? PdfName)?.value ?: return DeviceGray
            return when (tag) {
                "DeviceGray", "G" -> DeviceGray
                "DeviceRGB", "RGB" -> DeviceRGB
                "DeviceCMYK", "CMYK", "CalCMYK" -> DeviceCMYK
                "CalGray" -> {
                    val params = arr.getOrNull(1)?.resolve(refs).directDictionary(refs)
                    CalGray(
                        whitePoint = whitePointOf(params),
                        gamma = (params?.get("Gamma")?.resolve(refs)).let {
                            (it as? PdfReal)?.value ?: (it as? PdfInt)?.value?.toDouble() ?: 1.0
                        },
                    )
                }
                "CalRGB" -> {
                    val params = arr.getOrNull(1)?.resolve(refs).directDictionary(refs)
                    CalRGB(
                        whitePoint = whitePointOf(params),
                        gamma = numbersOf(params?.getArray("Gamma"), 3, 1.0),
                        matrix = params?.getArray("Matrix")?.let { numbersOf(it, 9, 0.0) },
                    )
                }
                "Lab" -> resolveLab(arr, refs)
                "ICCBased" -> {
                    // /ICCBased [/ICCBased <stream>]: the stream IS the profile,
                    // and its dict carries /N as the component count.
                    val streamObj = arr.getOrNull(1)?.resolve(refs) as? PdfStream
                    val n = streamObj?.dict?.withDirectValues(refs)?.getInt("N")?.toInt() ?: 3
                    val profile = streamObj?.let { st ->
                        val read = { runCatching { IccProfile.parse(FilterChain.decode(st)) }.getOrNull() }
                        val ref = arr.getOrNull(1) as? PdfReference
                        if (ref != null) refs.iccProfile(ref, read) else read()
                    }
                    // A matrix/TRC profile is applied. A profile that IS sRGB
                    // stays on the device path, where the colour passes through
                    // byte-exact instead of round-tripping. ISO 32000-1, 8.6.5.5:
                    // a profile that cannot be applied gives way to /Alternate,
                    // and the device guess by /N is only for a stream that
                    // names none (#84).
                    val applies = profile != null && profile.componentCount == n
                    val alternate = if (applies) null else streamObj?.dict?.get("Alternate")
                        ?.let { resolve(it, refs, depth + 1) }
                        ?.takeIf { it.componentCount == n && it !is Unsupported }
                    when {
                        profile != null && applies && !profile.isIdentity -> IccBased(profile)
                        alternate != null -> alternate
                        n == 1 -> DeviceGray
                        n == 4 -> DeviceCMYK
                        else -> DeviceRGB
                    }
                }
                // ISO 32000-1, 8.9.7, Table 94: /I abbreviates /Indexed in inline images (#115).
                "Indexed", "I" -> resolveIndexed(arr, refs, depth)
                "Separation" -> resolveSeparation(arr, refs, depth)
                "DeviceN" -> resolveDeviceN(arr, refs, depth)
                "Pattern" -> Unsupported(tag, 1, arr.getOrNull(1)?.let { resolve(it, refs, depth + 1) })
                else -> DeviceGray
            }
        }

        /** The parameters of a CIE-based space, with their numbers direct (#1075). */
        private fun PdfObject?.directDictionary(refs: IndirectResolver): PdfDictionary? = (this as? PdfDictionary)?.withDirectValues(refs)

        private fun resolveSeparation(arr: PdfArray, refs: IndirectResolver, depth: Int): KiteColorSpace {
            // [/Separation name alternateSpace tintTransform]
            val name = (arr.getOrNull(1)?.resolve(refs) as? PdfName)?.value ?: ""
            val alternate = resolve(arr.getOrNull(2), refs, depth + 1)
            val tint = KiteFunction.parse(arr.getOrNull(3), refs) ?: return Unsupported("Separation", 1)
            return DeviceN(1, alternate, tint, listOf(name))
        }

        private fun resolveDeviceN(arr: PdfArray, refs: IndirectResolver, depth: Int): KiteColorSpace {
            // [/DeviceN names alternateSpace tintTransform (attributes)]
            val namesArr = arr.getOrNull(1)?.resolve(refs) as? PdfArray ?: return Unsupported("DeviceN", 1)
            val names = namesArr.mapNotNull { (it as? PdfName)?.value }
            if (names.isEmpty()) return Unsupported("DeviceN", 1)
            val alternate = resolve(arr.getOrNull(2), refs, depth + 1)
            val tint = KiteFunction.parse(arr.getOrNull(3), refs) ?: return Unsupported("DeviceN", names.size)
            return DeviceN(names.size, alternate, tint, names)
        }

        /** `/WhitePoint` from a Cal/Lab parameter dict, defaulting to D65. */
        private fun whitePointOf(params: PdfDictionary?): DoubleArray =
            params?.getArray("WhitePoint")?.let { numbersOf(it, 3, 1.0) }
                ?: doubleArrayOf(0.9505, 1.0, 1.089)

        /** [count] numbers out of [arr], each defaulting to [fallback]. */
        private fun numbersOf(arr: PdfArray?, count: Int, fallback: Double): DoubleArray =
            DoubleArray(count) { i ->
                when (val v = arr?.getOrNull(i)) {
                    is PdfReal -> v.value
                    is PdfInt -> v.value.toDouble()
                    else -> fallback
                }
            }

        private fun resolveLab(arr: PdfArray, refs: IndirectResolver): KiteColorSpace {
            val params = arr.getOrNull(1)?.resolve(refs).directDictionary(refs)
            val wp = params?.getArray("WhitePoint")?.let { wpArr ->
                DoubleArray(3) { i -> (wpArr.getOrNull(i) as? PdfReal)?.value
                    ?: (wpArr.getOrNull(i) as? PdfInt)?.value?.toDouble() ?: 1.0 }
            } ?: doubleArrayOf(0.9505, 1.0, 1.089)   // D65 default
            val range = params?.getArray("Range")?.mapNotNull { (it as? PdfReal)?.value ?: (it as? PdfInt)?.value?.toDouble() }
                ?.toDoubleArray() ?: DoubleArray(0)
            return Lab(wp, range)
        }

        /** The largest index an Indexed space may have (ISO 32000-1, 8.6.6.3). */
        private const val MAX_HIVAL = 255

        private fun resolveIndexed(arr: PdfArray, refs: IndirectResolver, depth: Int): KiteColorSpace {
            // [/Indexed <base> <hival> <lookup>]
            val baseObj = arr.getOrNull(1)
            val base = resolve(baseObj, refs, depth + 1)
            // ISO 32000-1, 8.6.6.3: an integer from 0 to 255. MuPDF and PDFium clamp it there (#970).
            val hival = (arr.getOrNull(2)?.let {
                when (it) {
                    is PdfInt -> it.value.coerceIn(0L, MAX_HIVAL.toLong()).toInt()
                    is PdfReal -> if (it.value.isNaN()) 0 else it.value.coerceIn(0.0, MAX_HIVAL.toDouble()).toInt()
                    else -> 0
                }
            }) ?: 0
            val lookup = when (val lookupObj = arr.getOrNull(3)?.resolve(refs)) {
                is PdfString -> lookupObj.bytes
                // A lookup that does not decode reads as empty, so the indices draw as the base
                // space's zero colour and the page goes on (#647).
                is PdfStream -> runCatching { FilterChain.decode(lookupObj) }.getOrElse {
                    kiteWarn { "colour: an Indexed lookup stream does not decode (${it.message}); it reads as empty" }
                    ByteArray(0)
                }
                else -> ByteArray(0)
            }
            return Indexed(base, hival, lookup)
        }
    }
}

/** [base] with each colour mapped through [map], a reading theme's colour function (#1068). */
internal class RecolouredSpace(private val base: KiteColorSpace, private val map: (RgbColor) -> RgbColor) : KiteColorSpace() {
    override val componentCount: Int get() = base.componentCount
    override val paintsNothing: Boolean get() = base.paintsNothing
    override fun toRgb(components: DoubleArray): RgbColor = map(base.toRgb(components))
    override fun defaultColor(): RgbColor = map(base.defaultColor())
    override fun componentMin(index: Int): Double = base.componentMin(index)
    override fun componentMax(index: Int): Double = base.componentMax(index)
    override fun withIntent(intent: KiteRenderingIntent, blackPointCompensation: Boolean): KiteColorSpace {
        val space = base.withIntent(intent, blackPointCompensation)
        return if (space === base) this else RecolouredSpace(space, map)
    }

    override fun equals(other: Any?): Boolean = other is RecolouredSpace && base == other.base && map === other.map
    override fun hashCode(): Int = 31 * base.hashCode() + map.hashCode()
}

/**
 * A colour conversion in three parts: [curves] take each component to linear light,
 * [toLinearSrgb] is a row-major 3x3 matrix from those values to linear sRGB, and the
 * sRGB encoding follows.
 */
internal class CurveMatrix(val curves: List<(Double) -> Double>, val toLinearSrgb: DoubleArray)

/** The sRGB encoding of a linear value, clamped to 0..1 first (IEC 61966-2-1). */
internal fun srgbEncode(linear: Double): Double {
    val c = linear.coerceIn(0.0, 1.0)
    return if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1.0 / 2.4) - 0.055
}

/** The product of two row-major 3x3 matrices: [a] applied after [b]. */
internal fun times3(a: DoubleArray, b: DoubleArray): DoubleArray =
    DoubleArray(9) { i -> (0 until 3).sumOf { k -> a[3 * (i / 3) + k] * b[3 * k + i % 3] } }

/**
 * XYZ relative to a space's own white point to gamma-encoded sRGB, clamped.
 * ISO 32000-1, 8.6.5.4 makes the white point the diffuse white of the space,
 * so the XYZ is Bradford-adapted to D65 first and that white reproduces as
 * sRGB white whatever it is. A D65 white point adapts by the identity (#83).
 */
private class XyzToSrgb(white: DoubleArray) {
    private val m = DoubleArray(9)

    init {
        val cone = doubleArrayOf(0.8951, 0.2664, -0.1614, -0.7502, 1.7135, 0.0367, 0.0389, -0.0685, 1.0296)
        val coneInv = doubleArrayOf(0.9869929, -0.1470543, 0.1599627, 0.4323053, 0.5183603, 0.0492912, -0.0085287, 0.0400428, 0.9684867)
        fun response(v: DoubleArray, row: Int) = cone[3 * row] * v[0] + cone[3 * row + 1] * v[1] + cone[3 * row + 2] * v[2]
        val gain = DoubleArray(3) { row ->
            val src = response(white, row)
            if (src != 0.0 && src.isFinite()) response(D65, row) / src else 1.0
        }
        val toD65 = DoubleArray(9) { i ->
            (0 until 3).sumOf { k -> coneInv[3 * (i / 3) + k] * gain[k] * cone[3 * k + i % 3] }
        }
        for (i in 0 until 9) m[i] = (0 until 3).sumOf { k -> SRGB[3 * (i / 3) + k] * toD65[3 * k + i % 3] }
    }

    fun convert(x: Double, y: Double, z: Double): RgbColor = RgbColor(
        srgbEncode(m[0] * x + m[1] * y + m[2] * z),
        srgbEncode(m[3] * x + m[4] * y + m[5] * z),
        srgbEncode(m[6] * x + m[7] * y + m[8] * z),
    )

    /** This conversion's matrix after the row-major matrix [a]: XYZ to linear sRGB, as one step. */
    fun after(a: DoubleArray): DoubleArray = times3(m, a)

    private companion object {
        val D65 = doubleArrayOf(0.9505, 1.0, 1.089)
        val SRGB = doubleArrayOf(3.2406, -1.5372, -0.4986, -0.9689, 1.8758, 0.0415, 0.0557, -0.2040, 1.0570)
    }
}
