package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitecanvas.pixels.toCGImage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteCjkScript
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS
import io.github.yuroyami.kitepdf.core.render.KiteBitmapCache
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageSampling
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.KiteRasterStep
import io.github.yuroyami.kitepdf.core.render.paintComplexShading
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.gridFitImage
import io.github.yuroyami.kitepdf.core.render.hostTextParts
import io.github.yuroyami.kitepdf.core.render.imageSampling
import io.github.yuroyami.kitepdf.core.render.sampleStops
import io.github.yuroyami.kitepdf.core.render.pdfStrokePen
import io.github.yuroyami.kitepdf.core.render.toSampledRgbaBytes
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cValue
import kotlinx.cinterop.cValuesOf
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pin
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toLong
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt
import cnames.structs.__CTFont
import cnames.structs.__CTRun
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFAttributedStringCreate
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRangeMake
import platform.CoreFoundation.CFStringCreateWithCharacters
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFRelease
import platform.CoreGraphics.CGAffineTransform
import platform.CoreGraphics.CGAffineTransformConcat
import platform.CoreGraphics.CGAffineTransformInvert
import platform.CoreGraphics.CGAffineTransformMake
import platform.CoreGraphics.CGAffineTransformMakeScale
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceGray
import platform.CoreGraphics.CGContextClipToMask
import platform.CoreGraphics.CGContextClipToRect
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextGetClipBoundingBox
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGBlendMode
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextAddLineToPoint
import platform.CoreGraphics.CGContextAddCurveToPoint
import platform.CoreGraphics.CGContextAddQuadCurveToPoint
import platform.CoreGraphics.CGContextBeginPath
import platform.CoreGraphics.CGContextBeginTransparencyLayer
import platform.CoreGraphics.CGContextBeginTransparencyLayerWithRect
import platform.CoreGraphics.CGContextClip
import platform.CoreGraphics.CGContextClosePath
import platform.CoreGraphics.CGContextConcatCTM
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextDrawLinearGradient
import platform.CoreGraphics.CGContextDrawRadialGradient
import platform.CoreGraphics.CGContextEOClip
import platform.CoreGraphics.CGContextSetLineDash
import platform.CoreGraphics.CGFloatVar
import platform.CoreGraphics.CGContextEOFillPath
import platform.CoreGraphics.CGContextEndTransparencyLayer
import platform.CoreGraphics.CGContextFillPath
import platform.CoreGraphics.CGContextGetUserSpaceToDeviceSpaceTransform
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.kCGInterpolationLow
import platform.CoreGraphics.kCGInterpolationNone
import platform.CoreGraphics.CGContextMoveToPoint
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRestoreGState
import platform.CoreGraphics.CGContextSaveGState
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGContextSetBlendMode
import platform.CoreGraphics.CGContextSetLineWidth
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGContextSetRGBStrokeColor
import platform.CoreGraphics.CGContextStrokePath
import platform.CoreGraphics.CGContextTranslateCTM
import platform.CoreGraphics.CGGradientCreateWithColorComponents
import platform.CoreGraphics.CGGradientDrawingOptions
import platform.CoreGraphics.CGGradientRelease
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGPathDrawingMode
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGGradientDrawsAfterEndLocation
import platform.CoreGraphics.kCGGradientDrawsBeforeStartLocation
import platform.CoreGraphics.CGContextAddPath
import platform.CoreGraphics.CGDataProviderCreateWithCFData
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGContextGetTextMatrix
import platform.CoreGraphics.CGContextSetTextMatrix
import platform.CoreGraphics.CGGlyph
import platform.CoreGraphics.CGGlyphVar
import platform.CoreGraphics.CGPathIsEmpty
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreate
import platform.CoreGraphics.CGImageGetBitmapInfo
import platform.CoreGraphics.CGImageGetBitsPerComponent
import platform.CoreGraphics.CGImageGetBitsPerPixel
import platform.CoreGraphics.CGImageGetBytesPerRow
import platform.CoreGraphics.CGImageGetColorSpace
import platform.CoreGraphics.CGImageGetDataProvider
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGPathRelease
import kotlinx.cinterop.UShortVar
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreText.CTFontCreatePathForGlyph
import platform.CoreText.CTFontDrawGlyphs
import platform.CoreText.CTFontRef
import platform.CoreText.CTLineCreateWithAttributedString
import platform.CoreText.CTLineGetGlyphRuns
import platform.CoreText.CTLineGetTypographicBounds
import platform.CoreText.CTLineRef
import platform.CoreText.CTRunGetAttributes
import platform.CoreText.CTRunGetGlyphCount
import platform.CoreText.CTRunGetGlyphs
import platform.CoreText.CTRunGetPositions
import platform.CoreText.kCTFontAttributeName
import platform.CoreText.kCTLanguageAttributeName
import platform.CoreText.CTFontCreateWithName
import platform.CoreText.CTFontGetGlyphsForCharacters

/**
 * [KiteCanvas] backed by an iOS / macOS [CGContextRef]. Pure CoreGraphics:
 * no Compose, no Skia. The natural choice for native iOS apps using UIKit
 * or SwiftUI; pass the context from your custom UIView's `drawRect:` or
 * the `UIGraphicsImageRenderer.image { ctx in … }` block straight in.
 *
 * Pair with [ApplePdfRasterizer] for the "give me a PNG" headless use case.
 *
 * Memory: every Core Foundation / Core Graphics ref we allocate (gradient,
 * colour space, image, CFData) is paired with a release call. Nothing
 * escapes. Kotlin/Native objects don't leak, and we never hand a CG ref
 * to caller code.
 */
@OptIn(ExperimentalForeignApi::class)
public class CoreGraphicsCanvas(ctx: CGContextRef) : KiteCanvas {

    /** The context that paints go to: the host's, or the bitmap of a raster step's render. */
    private var ctx: CGContextRef = ctx

    /** The host's context, whose device space [outputScale] refines. */
    private val hostCtx: CGContextRef = ctx

    /**
     * How many output pixels one unit of the host context's device space holds: 1 for a bitmap or a
     * screen, and the print resolution over 72 for a PDF context, whose device space is in points. Images,
     * masks and raster steps take their pixels from it (#1335).
     */
    internal var outputScale: Double = 1.0

    /** The transform from the user space of the current context to output pixels. */
    private fun toOutputPixels(): CValue<CGAffineTransform> {
        val toDevice = CGContextGetUserSpaceToDeviceSpaceTransform(ctx)
        // A bitmap of a raster step or a nested group already covers output pixels.
        if (outputScale == 1.0 || ctx != hostCtx) return toDevice
        return CGAffineTransformConcat(toDevice, CGAffineTransformMakeScale(outputScale, outputScale))
    }

    private var openLayers = 0

    /** The transparency layers open on [ctx], whose pixels CoreGraphics keeps to itself until they end. */
    private var layers = 0

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {
        openLayers = 0
        layers = 0
        groups.clear()
        dropKeptMask()
    }

    override fun endPage() {
        // A nested group the page left open ends on its own bitmap, so the host gets its context back.
        while (groups.any { it.nested != null }) endTransparencyGroup()
        while (openLayers > 0) {
            CGContextRestoreGState(ctx)
            openLayers--
        }
        layers = 0
        groups.clear()
        releaseCaches()
    }

    /** Releases what this canvas keeps between paints: host faces, glyph paths and a kept mask. */
    private fun releaseCaches() {
        releaseHostFonts()
        releaseGlyphPaths()
        dropKeptMask()
    }

    /**
     * The host faces this page drew text in, by name: a CTFont is immutable, so one serves every
     * run of its spec, and [endPage] releases them (#886).
     */
    private val hostFonts = HashMap<String, CTFontRef>()

    private fun hostFont(spec: FontSpec): CTFontRef? {
        val key = systemFontName(spec)
        hostFonts[key]?.let { return it }
        val font = createCFString(key)?.let { name -> CTFontCreateWithName(name, HOST_EM, null).also { CFRelease(name) } } ?: return null
        hostFonts[key] = font
        return font
    }

    /**
     * The outline of [text] in the face host text draws in, from CTFontCreatePathForGlyph, at
     * 1000 units to the em with y up, each character after the advance of the one before. Text in a
     * font without a program then strokes, clips and fills with a pattern by its letters, not by a
     * box per glyph (ISO 32000-1, 9.3.6; #857). Null when the face has no glyph for any character.
     */
    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? {
        if (text.isEmpty()) return null
        // The page's face is made at HOST_EM points, so its units are 1000 to the em.
        val font = hostFont(fontSpec) ?: return null
        val b = KitePath.Builder()
        var pen = 0.0
        var any = false
        memScoped {
            val chars = allocArray<UShortVar>(2)
            val ids = allocArray<CGGlyphVar>(2)
            var i = 0
            while (i < text.length) {
                val pair = text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
                val n = if (pair) 2 else 1
                for (k in 0 until n) chars[k] = text[i + k].code.toUShort()
                i += n
                if (!CTFontGetGlyphsForCharacters(font, chars, ids, n.toLong())) continue
                val advance = platform.CoreText.CTFontGetAdvancesForGlyphs(
                    font, platform.CoreText.kCTFontOrientationHorizontal, ids, null, 1,
                )
                val path = CTFontCreatePathForGlyph(font, ids[0], null)
                if (path != null) {
                    val dx = pen
                    platform.CoreGraphics.CGPathApplyWithBlock(path) { element ->
                        val e = element?.pointed ?: return@CGPathApplyWithBlock
                        val p = e.points
                        when (e.type) {
                            platform.CoreGraphics.CGPathElementType.kCGPathElementMoveToPoint ->
                                b.moveTo(p!![0].x + dx, p[0].y)
                            platform.CoreGraphics.CGPathElementType.kCGPathElementAddLineToPoint ->
                                b.lineTo(p!![0].x + dx, p[0].y)
                            platform.CoreGraphics.CGPathElementType.kCGPathElementAddQuadCurveToPoint ->
                                b.quadTo(p!![0].x + dx, p[0].y, p[1].x + dx, p[1].y)
                            platform.CoreGraphics.CGPathElementType.kCGPathElementAddCurveToPoint ->
                                b.curveTo(p!![0].x + dx, p[0].y, p[1].x + dx, p[1].y, p[2].x + dx, p[2].y)
                            platform.CoreGraphics.CGPathElementType.kCGPathElementCloseSubpath -> b.close()
                            else -> {}
                        }
                    }
                    CGPathRelease(path)
                    any = true
                }
                pen += advance
            }
        }
        return if (any) b.build() else null
    }

    /**
     * Glyph outlines as paths in font units, the ones used last kept, up to [GLYPH_PATHS], as the
     * Android canvas keeps them (#911). A font gives each glyph one outline object. [endPage]
     * releases them.
     */
    private val glyphPaths = LinkedHashMap<KitePath, platform.CoreGraphics.CGMutablePathRef>()

    /** How many glyph outlines this canvas has turned into a path, for a test. */
    internal var glyphPathConversions: Int = 0
        private set

    private fun glyphPath(outline: KitePath): platform.CoreGraphics.CGPathRef {
        // Taken out and put back, so the map's order is the order of last use.
        glyphPaths.remove(outline)?.let { glyphPaths[outline] = it; return it }
        glyphPathConversions++
        val path = platform.CoreGraphics.CGPathCreateMutable()!!
        for (seg in outline.segments) {
            when (seg) {
                is KitePath.Segment.MoveTo -> platform.CoreGraphics.CGPathMoveToPoint(path, null, seg.x, seg.y)
                is KitePath.Segment.LineTo -> platform.CoreGraphics.CGPathAddLineToPoint(path, null, seg.x, seg.y)
                is KitePath.Segment.CurveTo ->
                    platform.CoreGraphics.CGPathAddCurveToPoint(path, null, seg.x1, seg.y1, seg.x2, seg.y2, seg.x3, seg.y3)
                is KitePath.Segment.QuadTo -> platform.CoreGraphics.CGPathAddQuadCurveToPoint(path, null, seg.x1, seg.y1, seg.x2, seg.y2)
                KitePath.Segment.Close -> platform.CoreGraphics.CGPathCloseSubpath(path)
            }
        }
        glyphPaths[outline] = path
        if (glyphPaths.size > GLYPH_PATHS) {
            val oldest = glyphPaths.keys.first()
            glyphPaths.remove(oldest)?.let { CGPathRelease(it) }
        }
        return path
    }

    private fun releaseGlyphPaths() {
        for (path in glyphPaths.values) CGPathRelease(path)
        glyphPaths.clear()
    }

    private fun releaseHostFonts() {
        for (font in hostFonts.values) CFRelease(font)
        hostFonts.clear()
    }

    override fun fillPath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        CGContextSaveGState(ctx)
        try {
            CGContextSetBlendMode(ctx, paintBlend(blendMode))
            CGContextSetRGBFillColor(ctx, color.r, color.g, color.b, alpha)
            buildPath(path, ctm)
            if (evenOdd) CGContextEOFillPath(ctx) else CGContextFillPath(ctx)
        } finally {
            CGContextRestoreGState(ctx)
        }
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double,
        alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double,
        lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        val pen = pdfStrokePen(ctm, lineWidth)
        CGContextSaveGState(ctx)
        try {
            // An elliptical pen strokes in user space: Core Graphics applies the CTM to the
            // line width and the dashes when it strokes.
            pen.strokeMatrix?.let { CGContextConcatCTM(ctx, it.toCGAffine()) }
            CGContextSetBlendMode(ctx, paintBlend(blendMode))
            CGContextSetRGBStrokeColor(ctx, color.r, color.g, color.b, alpha)
            CGContextSetLineWidth(ctx, pen.width)
            // PDF cap/join codes match Core Graphics' enum ordinals (butt/round/square,
            // miter/round/bevel).
            platform.CoreGraphics.CGContextSetLineCap(ctx, when (lineCap) {
                1 -> platform.CoreGraphics.CGLineCap.kCGLineCapRound
                2 -> platform.CoreGraphics.CGLineCap.kCGLineCapSquare
                else -> platform.CoreGraphics.CGLineCap.kCGLineCapButt
            })
            platform.CoreGraphics.CGContextSetLineJoin(ctx, when (lineJoin) {
                1 -> platform.CoreGraphics.CGLineJoin.kCGLineJoinRound
                2 -> platform.CoreGraphics.CGLineJoin.kCGLineJoinBevel
                else -> platform.CoreGraphics.CGLineJoin.kCGLineJoinMiter
            })
            platform.CoreGraphics.CGContextSetMiterLimit(ctx, miterLimit.coerceAtLeast(1.0))
            if (!dashArray.isNullOrEmpty()) {
                // Dash lengths are user-space units; device px = unit × scale.
                memScoped {
                    val lengths = allocArray<CGFloatVar>(dashArray.size)
                    for (i in dashArray.indices) lengths[i] = (dashArray[i] * pen.dashScale)
                    CGContextSetLineDash(ctx, dashPhase * pen.dashScale, lengths, dashArray.size.toULong())
                }
            }
            buildPath(path, pen.pathMatrix)
            CGContextStrokePath(ctx)
        } finally {
            CGContextRestoreGState(ctx)
        }
    }

    override fun drawGlyphs(
        glyphs: List<TextGlyph>,
        fontSize: Double,
        unitsPerEm: Int,
        hasOutlines: Boolean,
        fontSpec: FontSpec,
        textToDevice: KiteMatrix,
        color: RgbColor,
        alpha: Double,
        blendMode: KiteBlendMode,
    ) {
        if (glyphs.isEmpty()) return
        if (!hasOutlines) {
            drawTextViaSystemFont(glyphs, fontSize, fontSpec, textToDevice, color, alpha, blendMode)
            return
        }

        val unitScale = fontSize / unitsPerEm  // glyph outlines: font units → text space
        val advanceScale = fontSize / 1000.0   // advances are 1/1000 em, not font units
        CGContextSaveGState(ctx)
        try {
            CGContextSetBlendMode(ctx, paintBlend(blendMode))
            CGContextSetRGBFillColor(ctx, color.r, color.g, color.b, alpha)
            var penX = 0.0
            for (glyph in glyphs) {
                val outline = glyph.outline
                if (outline != null && !outline.isEmpty()) {
                    val glyphMatrix = textToDevice
                        .concat(KiteMatrix.translation(penX + glyph.xOffset * unitScale, glyph.yOffset * unitScale))
                        .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))
                    val path = glyphPath(outline)
                    // The current path is not part of the graphics state, so the restore keeps it for the fill.
                    CGContextSaveGState(ctx)
                    CGContextConcatCTM(ctx, glyphMatrix.toCGAffine())
                    CGContextBeginPath(ctx)
                    CGContextAddPath(ctx, path)
                    CGContextRestoreGState(ctx)
                    CGContextFillPath(ctx)
                }
                penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust
            }
        } finally {
            CGContextRestoreGState(ctx)
        }
        // A glyph that the embedded program gives no outline draws nothing, on every canvas: the
        // program is the source of the glyphs (ISO 32000-1, 9.9), and a host face in its place
        // hid a font that KitePDF could not read (#280, #853).
    }

    /**
     * Standard-14 and other non-embedded fonts, in the face of [systemFontName]. Pen positions
     * use PDF's 1/1000 em advances, so layout matches what the document assigned rather than the
     * substitute face's metrics. The glyphs go as the parts of [hostTextParts] (#588). A glyph
     * alone fills its outline in that face. A glyph the face lacks, and a part whose letters join
     * or reorder, draw as a CoreText line, which shapes them and takes each character the face
     * lacks from a face of its cascade that has it. One character at a time in Times, Helvetica
     * or Courier drew nothing for every letter those faces lack, such as all of an Arabic page,
     * and never joined the letters it drew (#589).
     */
    private fun drawTextViaSystemFont(
        glyphs: List<TextGlyph>,
        fontSize: Double,
        fontSpec: FontSpec,
        textToDevice: KiteMatrix,
        color: RgbColor,
        alpha: Double,
        blendMode: KiteBlendMode,
    ) {
        if (glyphs.all { it.text.isBlank() }) return
        val font = hostFont(fontSpec) ?: return
        val language = fontSpec.language?.let { createCFString(it) }
        CGContextSaveGState(ctx)
        try {
            CGContextSetBlendMode(ctx, paintBlend(blendMode))
            CGContextSetRGBFillColor(ctx, color.r, color.g, color.b, alpha)
            // Text space, y up. The face is laid out at HOST_EM units to the em, em text units each.
            CGContextConcatCTM(ctx, textToDevice.toCGAffine())
            val em = fontSize / HOST_EM
            val advanceScale = fontSize / 1000.0
            for (part in hostTextParts(glyphs, advanceScale, 1.0)) {
                if (part.shaped) {
                    drawHostLine(part.text, font, language, part.x, 0.0, em, part.width)
                    continue
                }
                var x = part.x
                for (glyph in part.glyphs) {
                    val text = glyph.text
                    // A host-font glyph draws at the pen: its offsets are for outlines (KiteCanvas.drawGlyphs, #904).
                    if (text.isNotBlank() && !fillFaceGlyph(font, text, x, 0.0, em)) drawHostLine(text, font, language, x, 0.0, em, null)
                    x += glyph.advanceWidth * advanceScale
                }
            }
        } finally {
            CGContextRestoreGState(ctx)
            if (language != null) CFRelease(language)
        }
    }

    /**
     * Fills the glyph of [text], one character, from [font], with its origin at ([x], [y]) in
     * text space and [em] text units to a font unit. False when [font] has no glyph for it, or
     * [text] is more than one character.
     */
    private fun fillFaceGlyph(font: CTFontRef, text: String, x: Double, y: Double, em: Double): Boolean {
        val n = text.length
        if (n != 1 && !(n == 2 && text[0].isHighSurrogate() && text[1].isLowSurrogate())) return false
        val glyph = memScoped {
            val chars = allocArray<UShortVar>(2)
            for (i in 0 until n) chars[i] = text[i].code.toUShort()
            val ids = allocArray<CGGlyphVar>(2)
            if (CTFontGetGlyphsForCharacters(font, chars, ids, n.toLong())) ids[0] else null
        } ?: return false
        fillGlyph(font, glyph, CGAffineTransformMake(em, 0.0, 0.0, em, x, y))
        return true
    }

    /**
     * [text] as a CoreText line in [font], with its origin at ([x], [y]) in text space and [em]
     * text units to a font unit. CoreText shapes the line and takes each character that [font]
     * lacks from a face of its cascade that has it, for [language] when the font names one. A
     * [width] stretches the line to the width the document gives its glyphs.
     */
    private fun drawHostLine(
        text: String, font: CTFontRef, language: CFStringRef?, x: Double, y: Double, em: Double, width: Double?,
    ) {
        val line = createHostLine(text, font, language) ?: return
        try {
            val natural = CTLineGetTypographicBounds(line, null, null, null) * em
            val sx = if (width != null && natural > 0.0 && width > 0.0) em * width / natural else em
            val runs = CTLineGetGlyphRuns(line) ?: return
            for (r in 0L until CFArrayGetCount(runs)) {
                val run = CFArrayGetValueAtIndex(runs, r)?.reinterpret<__CTRun>() ?: continue
                // The face CoreText chose for the run, which is another than [font] for a character it lacks.
                val runFont = CTRunGetAttributes(run)?.let { CFDictionaryGetValue(it, kCTFontAttributeName) }?.reinterpret<__CTFont>() ?: font
                val count = CTRunGetGlyphCount(run)
                if (count <= 0L) continue
                memScoped {
                    val ids = allocArray<CGGlyphVar>(count)
                    val positions = allocArray<CGPoint>(count)
                    CTRunGetGlyphs(run, CFRangeMake(0, 0), ids)
                    CTRunGetPositions(run, CFRangeMake(0, 0), positions)
                    for (k in 0 until count.toInt()) {
                        val at = positions[k]
                        fillGlyph(runFont, ids[k], CGAffineTransformMake(sx, 0.0, 0.0, em, x + at.x * sx, y + at.y * em))
                    }
                }
            }
        } finally {
            CFRelease(line)
        }
    }

    /** A CoreText line of [text] in [font], tagged with [language] when it is not null. The caller releases it. */
    private fun createHostLine(text: String, font: CTFontRef, language: CFStringRef?): CTLineRef? {
        val string = createCFString(text) ?: return null
        val attributes = CFDictionaryCreateMutable(null, 2, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        if (attributes == null) {
            CFRelease(string)
            return null
        }
        CFDictionarySetValue(attributes, kCTFontAttributeName, font)
        if (language != null) CFDictionarySetValue(attributes, kCTLanguageAttributeName, language)
        val attributed = CFAttributedStringCreate(null, string, attributes)
        CFRelease(attributes)
        CFRelease(string)
        if (attributed == null) return null
        return CTLineCreateWithAttributedString(attributed).also { CFRelease(attributed) }
    }

    /**
     * Fills [glyph] of [font], its outline taken through [transform] from font units to text
     * space. A glyph without an outline, such as the bitmap of a colour emoji, draws through
     * CoreText under the same transform.
     */
    private fun fillGlyph(font: CTFontRef, glyph: CGGlyph, transform: CValue<CGAffineTransform>) {
        val path = CTFontCreatePathForGlyph(font, glyph, transform)
        if (path != null) {
            val outlined = !CGPathIsEmpty(path)
            if (outlined) {
                CGContextBeginPath(ctx)
                CGContextAddPath(ctx, path)
                CGContextFillPath(ctx)
            }
            CGPathRelease(path)
            if (outlined) return
        }
        // CoreText draws a glyph through the text matrix as well, which the graphics state does not hold.
        val textMatrix = CGContextGetTextMatrix(ctx)
        CGContextSaveGState(ctx)
        try {
            CGContextConcatCTM(ctx, transform)
            CGContextSetTextMatrix(ctx, CGAffineTransformMake(1.0, 0.0, 0.0, 1.0, 0.0, 0.0))
            CTFontDrawGlyphs(font, cValuesOf(glyph), cValue<CGPoint>(), 1u, ctx)
        } finally {
            CGContextRestoreGState(ctx)
            CGContextSetTextMatrix(ctx, textMatrix)
        }
    }

    /**
     * The PostScript name of the face a non-embedded font draws in. Times, Helvetica and Courier
     * have no Han, kana or Hangul glyphs, and the face that the cascade takes for a Han character
     * need not draw it in the form of the font's language, so a font of a CJK language takes a
     * face of that language that macOS and iOS ship (#472).
     */
    private fun systemFontName(spec: FontSpec): String = cjkFontName(spec) ?: when (spec.family) {
        io.github.yuroyami.kitepdf.core.font.KiteFontFamily.Serif -> when {
            spec.bold && spec.italic -> "Times-BoldItalic"
            spec.bold -> "Times-Bold"
            spec.italic -> "Times-Italic"
            else -> "Times-Roman"
        }
        io.github.yuroyami.kitepdf.core.font.KiteFontFamily.Monospace -> when {
            spec.bold && spec.italic -> "Courier-BoldOblique"
            spec.bold -> "Courier-Bold"
            spec.italic -> "Courier-Oblique"
            else -> "Courier"
        }
        io.github.yuroyami.kitepdf.core.font.KiteFontFamily.SansSerif -> when {
            spec.bold && spec.italic -> "Helvetica-BoldOblique"
            spec.bold -> "Helvetica-Bold"
            spec.italic -> "Helvetica-Oblique"
            else -> "Helvetica"
        }
    }

    /** The Hiragino, Songti, PingFang or Apple Korean face of [spec]'s language, or null for another language. */
    private fun cjkFontName(spec: FontSpec): String? {
        val serif = spec.family == io.github.yuroyami.kitepdf.core.font.KiteFontFamily.Serif
        return when (spec.cjkScript) {
            KiteCjkScript.Japanese -> if (serif) {
                if (spec.bold) "HiraMinProN-W6" else "HiraMinProN-W3"
            } else {
                if (spec.bold) "HiraKakuProN-W6" else "HiraKakuProN-W3"
            }
            KiteCjkScript.SimplifiedChinese -> if (serif) {
                if (spec.bold) "STSongti-SC-Bold" else "STSongti-SC-Regular"
            } else {
                if (spec.bold) "PingFangSC-Semibold" else "PingFangSC-Regular"
            }
            KiteCjkScript.TraditionalChinese -> if (serif) {
                if (spec.bold) "STSongti-TC-Bold" else "STSongti-TC-Regular"
            } else {
                if (spec.bold) "PingFangTC-Semibold" else "PingFangTC-Regular"
            }
            KiteCjkScript.Korean -> if (serif) "AppleMyungjo" else if (spec.bold) "AppleSDGothicNeo-Bold" else "AppleSDGothicNeo-Regular"
            null -> null
        }
    }

    override fun fillShading(shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?, alpha: Double, blendMode: KiteBlendMode): Unit =
        asElement(alpha, blendMode) { a, mode -> paintShading(shading, ctm, clipPath, a, mode) }

    /**
     * Runs [paint], which paints in the alpha and the blend mode it gets, as one element of a knockout
     * group when one is open. Such an element replaces the earlier paints by its own shape, and the
     * transparent pixels of an image, a gradient end that is not extended and a part outside a mesh have
     * no shape (ISO 32000-1, 11.4.6 and 8.7.4.5.3). A replacing paint would erase there too, so the element
     * paints twice: it takes the earlier paints away at full strength, then paints over the place (#1072, #1395).
     */
    private inline fun asElement(alpha: Double, blendMode: KiteBlendMode, paint: (alpha: Double, blendMode: KiteBlendMode) -> Unit) {
        // A shading can draw as an image, which is a part of the same element.
        if (!knockingOut || elementBlend != null) return paint(alpha, blendMode)
        try {
            elementBlend = CGBlendMode.kCGBlendModeDestinationOut
            paint(1.0, KiteBlendMode.Normal)
            elementBlend = CGBlendMode.kCGBlendModeNormal
            paint(alpha, KiteBlendMode.Normal)
        } finally {
            elementBlend = null
        }
    }

    /** How the element that [asElement] paints now composites in a knockout group, null outside one. */
    private var elementBlend: CGBlendMode? = null

    private fun paintShading(
        shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
        val stops = shading.sampleStops() ?: return
        // The gradient is drawn in shading space under the whole CTM, so a non-uniform
        // or skewed CTM turns circles into ellipses and tilts the bands (ISO 32000-1,
        // 8.7.4.5.3 and 8.7.4.5.4). A CTM without an inverse paints nothing.
        val det = ctm.a * ctm.d - ctm.b * ctm.c
        if (det == 0.0 || !det.isFinite()) return

        CGContextSaveGState(ctx)
        try {
            CGContextSetBlendMode(ctx, paintBlend(blendMode))

            // Clip to the fill region if requested.
            if (clipPath != null) {
                clipTo(clipPath, ctm, evenOdd = false)
            }
            CGContextConcatCTM(ctx, ctm.toCGAffine())

            val space = CGColorSpaceCreateDeviceRGB()
            try {
                memScoped {
                    val nStops = stops.colors.size
                    val components = allocArray<DoubleVar>(nStops * 4)
                    val locations = allocArray<DoubleVar>(nStops)
                    for (i in 0 until nStops) {
                        components[i * 4] = stops.colors[i].r
                        components[i * 4 + 1] = stops.colors[i].g
                        components[i * 4 + 2] = stops.colors[i].b
                        components[i * 4 + 3] = alpha
                        locations[i] = stops.offsets[i]
                    }
                    val gradient = CGGradientCreateWithColorComponents(
                        space, components, locations, nStops.toULong(),
                    ) ?: return@memScoped
                    try {
                        // The two draw options are the two extend flags (ISO 32000-1,
                        // 8.7.4.5.3 and 8.7.4.5.4): an end that is not extended paints nothing past it.
                        val (extendStart, extendEnd) = when (shading) {
                            is KiteShading.Axial -> shading.extendStart to shading.extendEnd
                            is KiteShading.Radial -> shading.extendStart to shading.extendEnd
                            else -> true to true
                        }
                        val drawOpts: CGGradientDrawingOptions =
                            (if (extendStart) kCGGradientDrawsBeforeStartLocation else 0u) or
                                (if (extendEnd) kCGGradientDrawsAfterEndLocation else 0u)
                        when (shading) {
                            is KiteShading.Axial -> {
                                val c = shading.coords
                                val start = cValue<CGPoint> { x = c[0]; y = c[1] }
                                val end = cValue<CGPoint> { x = c[2]; y = c[3] }
                                CGContextDrawLinearGradient(ctx, gradient, start, end, drawOpts)
                            }
                            is KiteShading.Radial -> {
                                // True PDF two-circle radial. Core Graphics takes both circles.
                                // The outer radius is at least a tenth of a device pixel.
                                val c = shading.coords
                                val r0 = c[2].coerceAtLeast(0.0)
                                val r1 = c[5].coerceAtLeast(0.1 / kotlin.math.sqrt(kotlin.math.abs(det)))
                                val startC = cValue<CGPoint> { x = c[0]; y = c[1] }
                                val endC = cValue<CGPoint> { x = c[3]; y = c[4] }
                                CGContextDrawRadialGradient(
                                    ctx, gradient, startC, r0, endC, r1, drawOpts,
                                )
                            }
                            is KiteShading.Unsupported -> Unit
                            else -> Unit // complex shading types already handled by paintComplexShading
                        }
                    } finally {
                        CGGradientRelease(gradient)
                    }
                }
            } finally {
                CGColorSpaceRelease(space)
            }
        } finally {
            CGContextRestoreGState(ctx)
        }
    }

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        CGContextSaveGState(ctx)
        openLayers++
        clipTo(path, ctm, evenOdd)
    }

    /**
     * Clips to [path]. CoreGraphics ignores a clip to an empty path and to one with a coordinate
     * that is not a finite number, which would leave everything visible, so those clip to nothing,
     * as they do on the other canvases (CSS Masking 1, 6.1; #1330).
     */
    private fun clipTo(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        if (path.segments.isEmpty() || !path.isFiniteUnder(ctm)) {
            CGContextClipToRect(ctx, CGRectMake(0.0, 0.0, 0.0, 0.0))
            return
        }
        buildPath(path, ctm)
        if (evenOdd) CGContextEOClip(ctx) else CGContextClip(ctx)
    }

    private fun KitePath.isFiniteUnder(ctm: KiteMatrix): Boolean {
        fun finite(x: Double, y: Double) = ctm.transformX(x, y).isFinite() && ctm.transformY(x, y).isFinite()
        return segments.all { seg ->
            when (seg) {
                is KitePath.Segment.MoveTo -> finite(seg.x, seg.y)
                is KitePath.Segment.LineTo -> finite(seg.x, seg.y)
                is KitePath.Segment.CurveTo -> finite(seg.x1, seg.y1) && finite(seg.x2, seg.y2) && finite(seg.x3, seg.y3)
                is KitePath.Segment.QuadTo -> finite(seg.x1, seg.y1) && finite(seg.x2, seg.y2)
                KitePath.Segment.Close -> true
            }
        }
    }

    override fun popClip() {
        if (openLayers > 0) {
            CGContextRestoreGState(ctx)
            openLayers--
        }
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) {
        drawImage(image, ctm, alpha, KiteBlendMode.Normal)
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        try {
            asElement(alpha, blendMode) { a, mode -> drawCachedImage(image, ctm, a, mode) }
        } finally {
            for (bitmap in uncached) bitmap.release()
            uncached.clear()
        }
    }

    private fun drawCachedImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        // One sampling policy on every canvas (#122, #123), read from the whole transform to device pixels.
        val userToDevice = toOutputPixels().useContents { KiteMatrix(a, b, c, d, tx, ty) }
        // The edges of an unrotated image move outwards onto whole pixels, as in MuPDF (#300).
        val device = gridFitImage(userToDevice.concat(ctm))
        val local = userToDevice.invert()?.concat(device) ?: ctm
        val sampling = imageSampling(image.width, image.height, device, image.interpolate)
        val cgImage = decodeImage(image, sampling)
        if (cgImage == null) {
            drawPlaceholder(ctm)
            return
        }
        val a = alpha.coerceIn(0.0, 1.0)
        if (a <= 0.0) return
        run {
            CGContextSaveGState(ctx)
            try {
                // PDF image space is the unit square under the CTM, with the first row
                // of the image at v = 1 (ISO 32000-1, 8.9.4). CGContextDrawImage draws
                // the first row at the top of its rectangle, so no flip is needed (#289).
                CGContextSetBlendMode(ctx, paintBlend(blendMode))
                CGContextConcatCTM(ctx, local.toCGAffine())
                // The image was averaged down in decodeImage when it draws smaller.
                val quality = if (sampling.smooth) kCGInterpolationLow else kCGInterpolationNone
                CGContextSetInterpolationQuality(ctx, quality)
                if (a < 1.0) platform.CoreGraphics.CGContextSetAlpha(ctx, a)
                CGContextDrawImage(ctx, CGRectMake(0.0, 0.0, 1.0, 1.0), cgImage)
            } finally {
                CGContextRestoreGState(ctx)
            }
        }
    }

    private fun decodeImage(image: KiteImageData, sampling: KiteImageSampling): platform.CoreGraphics.CGImageRef? {
        // Only a RAW image draws; every other kind is a placeholder on every canvas (#184).
        if (image.kind != KiteImageData.Kind.RAW) return null
        return rawCgImage(image, sampling)
    }

    /**
     * Decoded samples: what every successful JPEG / JPX / JBIG2 decode
     * produces, plus plain Flate images. The CGImage holds a copy of the
     * pixels, so it stays valid after the Kotlin array is gone.
     * An image drawn smaller than its pixels is averaged down first (#122).
     * The CGImage is the cache's, which keeps it for the next draw of the image (#886).
     */
    private fun rawCgImage(image: KiteImageData, sampling: KiteImageSampling): platform.CoreGraphics.CGImageRef? {
        val bitmap = cgImages.getOrPut(image, sampling, { it.bytes }) {
            // An image drawn smaller converts and shrinks a band of rows at a time (#381).
            val rgba = image.toSampledRgbaBytes(sampling) ?: return@getOrPut null
            val width = sampling.rasterWidth(image.width)
            val height = sampling.rasterHeight(image.height)
            val first = runCatching { straightRgba(rgba, width, height).toCGImage(interpolate = sampling.smooth) }.getOrNull()
                ?: return@getOrPut null
            CgBitmap(first, sampling.smooth, rgba.size.toLong())
        } ?: return null
        // An image too large to keep, or one a concurrent miss built, is not the cache's: release it after this draw.
        if (!cgImages.holds(bitmap)) uncached += bitmap
        return bitmap.image(sampling.smooth)
    }

    /**
     * The CGImage of one image's straight RGBA pixels for each interpolation flag a draw asked for.
     * [release] lets go of all of them.
     */
    private class CgBitmap(first: platform.CoreGraphics.CGImageRef, firstSmooth: Boolean, val bytes: Long) {
        private var smooth: platform.CoreGraphics.CGImageRef? = if (firstSmooth) first else null
        private var sharp: platform.CoreGraphics.CGImageRef? = if (firstSmooth) null else first

        fun image(interpolate: Boolean): platform.CoreGraphics.CGImageRef? {
            (if (interpolate) smooth else sharp)?.let { return it }
            // A twin over the same data provider, as a second toCGImage would copy the pixels again.
            val source = smooth ?: sharp ?: return null
            val img = CGImageCreate(
                CGImageGetWidth(source), CGImageGetHeight(source),
                CGImageGetBitsPerComponent(source), CGImageGetBitsPerPixel(source), CGImageGetBytesPerRow(source),
                CGImageGetColorSpace(source), CGImageGetBitmapInfo(source),
                CGImageGetDataProvider(source), null, interpolate, CGColorRenderingIntent.kCGRenderingIntentDefault,
            )
            if (interpolate) smooth = img else sharp = img
            return img
        }

        fun release() {
            smooth?.let { CGImageRelease(it) }
            sharp?.let { CGImageRelease(it) }
            smooth = null
            sharp = null
        }
    }

    /**
     * CGImages built from RAW images, so that an image drawn many times converts and copies its
     * pixels once (#117, #886). The cache releases an image it drops.
     */
    private val cgImages = KiteBitmapCache<CgBitmap>(KiteBitmapCache.DEFAULT_BUDGET_BYTES) { it.release() }

    /** Images the cache did not keep, released once the draw that made them returns. */
    private val uncached = ArrayList<CgBitmap>()

    private fun drawPlaceholder(ctm: KiteMatrix) {
        CGContextSaveGState(ctx)
        try {
            CGContextConcatCTM(ctx, ctm.toCGAffine())
            CGContextSetRGBFillColor(ctx, 0.88, 0.88, 0.88, 1.0)
            CGContextSetRGBStrokeColor(ctx, 0.53, 0.53, 0.53, 1.0)
            CGContextSetLineWidth(ctx, 0.01)
            // The CTM maps the unit square (0,0)-(1,1); same frame as drawImage.
            val rect = CGRectMake(0.0, 0.0, 1.0, 1.0)
            platform.CoreGraphics.CGContextFillRect(ctx, rect)
            platform.CoreGraphics.CGContextStrokeRect(ctx, rect)
        } finally {
            CGContextRestoreGState(ctx)
        }
    }

    /**
     * A non-isolated group at full alpha in Normal paints straight onto its backdrop, so its
     * blend modes see what lies under it (ISO 32000-1, 11.4.5, #125). Any other group paints
     * into a transparency layer. A transparency layer always starts transparent, which is
     * exact for a non-isolated group only when no paint inside blends. In a knockout group
     * (11.4.6) each paint replaces what lies under it inside its shape.
     */
    override fun beginTransparencyGroup(
        bbox: KiteRectangle, ctm: KiteMatrix,
        isolated: Boolean, knockout: Boolean,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        // A group nested in a knockout group gets a layer, so its own paints do not knock each other out.
        // A group straight under a soft mask gets one too: the mask applies once, to what the group
        // composites, not to each of its paints (ISO 32000-1, 11.6.6; #897).
        val masked = groups.lastOrNull()?.masked == true
        val layered = isolated || knockout || knockingOut || masked || alpha < 1.0 || blendMode != KiteBlendMode.Normal
        if (!layered) {
            groups.addLast(Group(layered = false, knockout = knockout))
            return
        }
        if (knockingOut) {
            beginNestedGroup(bbox, ctm, knockout, alpha, blendMode)?.let { groups.addLast(it); return }
        }
        groups.addLast(Group(layered = true, knockout = knockout))
        CGContextSaveGState(ctx)
        platform.CoreGraphics.CGContextSetAlpha(ctx, alpha)
        CGContextSetBlendMode(ctx, blendMode.toCG())
        // The layer covers the group's box only, so a small group does not cost a page-sized layer (#824).
        val box = userBounds(bbox, ctm)
        if (box != null) {
            CGContextBeginTransparencyLayerWithRect(ctx, CGRectMake(box[0], box[1], box[2] - box[0], box[3] - box[1]), null)
        } else {
            CGContextBeginTransparencyLayer(ctx, null)
        }
        openLayers++
        layers++
    }

    /** The bounds of [bbox] under [ctm] as left, bottom, right and top in user space, or null when not finite. */
    private fun userBounds(bbox: KiteRectangle, ctm: KiteMatrix): DoubleArray? {
        val b = bbox.normalized()
        return deviceBounds(b.left, b.bottom, b.right, b.top, ctm)?.takeIf { it[2] - it[0] < 1e9 && it[3] - it[1] < 1e9 }
    }

    /**
     * A group nested in a knockout group paints into a bitmap context of its own box. A
     * transparency layer composites once, over the parent's earlier paints, but in a knockout
     * group the nested group replaces them inside its shape (ISO 32000-1, 11.4.6 and 11.4.4,
     * #756). [endTransparencyGroup] draws the bitmap twice: first with destination-out at full
     * strength, which takes the earlier paints away under its shape, then with the group's alpha
     * and blend mode. Null when the box is empty, not finite or too large, which keeps a layer.
     */
    private fun beginNestedGroup(
        bbox: KiteRectangle, ctm: KiteMatrix, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode,
    ): Group? {
        val toDevice = toOutputPixels()
        val userToDevice = toDevice.useContents { KiteMatrix(a, b, c, d, tx, ty) }
        val area = maskArea(bbox, userToDevice.concat(ctm), userToDevice) ?: return null
        val width = area[2] - area[0]
        val height = area[3] - area[1]
        if (width <= 0 || height <= 0 || width.toLong() * height > MASK_PIXEL_BUDGET) return null
        val pixels = ByteArray(width * height * 4)
        val pinned = pixels.pin()
        val space = CGColorSpaceCreateDeviceRGB()
        val bitmap = CGBitmapContextCreate(
            pinned.addressOf(0), width.toULong(), height.toULong(), 8u, (width * 4).toULong(), space,
            CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
        )
        CGColorSpaceRelease(space)
        if (bitmap == null) {
            pinned.unpin()
            return null
        }
        // The bitmap's pixel (0, 0) is device pixel (x0, y0) of the host, as for a soft mask's group.
        CGContextTranslateCTM(bitmap, -area[0].toDouble(), -area[1].toDouble())
        CGContextConcatCTM(bitmap, toDevice)
        val nested = NestedGroup(bitmap, pinned, ctx, toDevice, area, alpha, blendMode, openLayers, layers)
        ctx = bitmap
        openLayers = 0
        layers = 0
        return Group(layered = true, knockout = knockout, nested = nested)
    }

    /** The bitmap a group nested in a knockout group paints into, and what goes back when it ends (#756). */
    private class NestedGroup(
        val bitmap: CGContextRef,
        val pixels: kotlinx.cinterop.Pinned<ByteArray>,
        val host: CGContextRef,
        val toDevice: CValue<CGAffineTransform>,
        val area: IntArray,
        val alpha: Double,
        val blendMode: KiteBlendMode,
        val hostOpenLayers: Int,
        val hostLayers: Int,
    )

    /** Ends [nested] on its bitmap and draws the bitmap onto the host: the shape out, then the group in. */
    private fun endNestedGroup(nested: NestedGroup) {
        while (layers > 0) { CGContextEndTransparencyLayer(ctx); layers-- }
        while (openLayers > 0) { CGContextRestoreGState(ctx); openLayers-- }
        ctx = nested.host
        openLayers = nested.hostOpenLayers
        layers = nested.hostLayers
        val image = CGBitmapContextCreateImage(nested.bitmap)
        CGContextRelease(nested.bitmap)
        nested.pixels.unpin()
        if (image == null) return
        val a = nested.area
        val rect = CGRectMake(a[0].toDouble(), a[1].toDouble(), (a[2] - a[0]).toDouble(), (a[3] - a[1]).toDouble())
        CGContextSaveGState(ctx)
        try {
            CGContextConcatCTM(ctx, CGAffineTransformInvert(nested.toDevice))
            CGContextSetInterpolationQuality(ctx, kCGInterpolationNone)
            CGContextSetBlendMode(ctx, CGBlendMode.kCGBlendModeDestinationOut)
            CGContextDrawImage(ctx, rect, image)
            CGContextSetBlendMode(ctx, nested.blendMode.toCG())
            platform.CoreGraphics.CGContextSetAlpha(ctx, nested.alpha.coerceIn(0.0, 1.0))
            CGContextDrawImage(ctx, rect, image)
        } finally {
            CGContextRestoreGState(ctx)
            CGImageRelease(image)
        }
    }

    /**
     * An open group: whether it opened a layer, and whether its paints knock out. [masked] marks
     * the entry of a soft mask's content, which a single paint keeps as a clip, so that it keeps
     * its blend mode against the page (#79), and a group inside paints into a layer (#897).
     */
    private class Group(val layered: Boolean, val knockout: Boolean, val masked: Boolean = false, val nested: NestedGroup? = null)

    private val groups = ArrayDeque<Group>()

    /**
     * True while the paints go straight to the layer of a knockout group. Against the
     * group's transparent backdrop a paint in any blend mode is its own colour, so it
     * replaces what lies under it, and the anti-aliased edge mixes by coverage (#125).
     */
    private val knockingOut: Boolean get() = groups.lastOrNull()?.knockout == true

    private fun paintBlend(mode: KiteBlendMode): CGBlendMode = if (knockingOut) elementBlend ?: CGBlendMode.kCGBlendModeCopy else mode.toCG()

    override fun endTransparencyGroup() {
        val group = groups.removeLastOrNull() ?: return
        if (!group.layered) return
        group.nested?.let { endNestedGroup(it); return }
        if (openLayers > 0) {
            CGContextEndTransparencyLayer(ctx)
            CGContextRestoreGState(ctx)
            openLayers--
            layers--
        }
    }

    /**
     * The raster step (#209, #308): its box is [region] under [ctm] in device pixels, cut to the
     * clip. A render paints into a bitmap context of the box, as a soft mask's group does. The
     * backdrop is a snapshot of the host when it is a bitmap context with no transparency layer
     * open. Past [MASK_PIXEL_BUDGET] the step works at a lower resolution, and then reads no
     * backdrop. A raster's first row is the top of the box. Quartz's base space runs up, but a
     * context's device space can run either way, and a bitmap context's runs down, so the
     * step reads which way from the context (#308).
     */
    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        val toDevice = toOutputPixels()
        val userToDevice = toDevice.useContents { KiteMatrix(a, b, c, d, tx, ty) }
        val area = maskArea(region, userToDevice.concat(ctm), userToDevice) ?: return false
        val width = area[2] - area[0]
        val height = area[3] - area[1]
        if (width <= 0 || height <= 0) return true
        val pixels = width.toLong() * height
        if (pixels > MASK_PIXEL_BUDGET * UNBOUNDED_MASK_FACTOR) return false
        val scale = if (pixels > MASK_PIXEL_BUDGET) sqrt(MASK_PIXEL_BUDGET.toDouble() / pixels) else 1.0
        val userToBase = platform.CoreGraphics.CGContextGetCTM(ctx).useContents { KiteMatrix(a, b, c, d, tx, ty) }
        val baseToDevice = userToDevice.concat(userToBase.invert() ?: return false)
        return step.run(CoreGraphicsRasterScope(area[0], area[1], width, height, scale, userToDevice, baseToDevice, ctm))
    }

    /**
     * One raster step over the box of [boxWidth] by [boxHeight] device pixels whose corner of
     * least x and y is ([x0], [y0]), at [scale]. [userToDevice] is the host's own transform, and
     * [baseToDevice] maps its base space, which runs up, to device space.
     */
    private inner class CoreGraphicsRasterScope(
        private val x0: Int, private val y0: Int, private val boxWidth: Int, private val boxHeight: Int,
        private val scale: Double, private val userToDevice: KiteMatrix, private val baseToDevice: KiteMatrix,
        ctm: KiteMatrix,
    ) : KiteRasterScope {
        private val host = ctx
        private val layered = layers > 0
        override val width = maxOf(1, ceil(boxWidth * scale).toInt())
        override val height = maxOf(1, ceil(boxHeight * scale).toInt())

        /**
         * Device pixels to raster pixels, whose rows run down. Where device space runs up, as
         * the base space does, the map ends with a flip; a bitmap context's runs down already.
         */
        private val deviceToRaster: KiteMatrix = KiteMatrix.scaling(scale, scale)
            .concat(KiteMatrix.translation(-x0.toDouble(), -y0.toDouble()))
            .let { if (baseToDevice.d < 0) it else flip(height).concat(it) }

        override val toPixels: KiteMatrix = deviceToRaster.concat(userToDevice).concat(ctm)

        /** A bitmap context runs up and keeps its top row first, so raster row r is its y of [height] - r. */
        private fun flip(height: Int) = KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, height.toDouble())

        override fun backdrop(): KiteRaster? {
            if (layered || scale != 1.0) return null
            // Null for a context that is not a bitmap, such as a PDF or a window's.
            val snapshot = CGBitmapContextCreateImage(host) ?: return null
            try {
                val fullWidth = platform.CoreGraphics.CGImageGetWidth(snapshot).toDouble()
                val fullHeight = platform.CoreGraphics.CGImageGetHeight(snapshot).toDouble()
                return paintInBitmap(null) { bitmap ->
                    // The snapshot covers the host's base space, one unit a pixel, top row first.
                    CGContextConcatCTM(bitmap, flip(height).concat(deviceToRaster).concat(baseToDevice).toCGAffine())
                    CGContextSetBlendMode(bitmap, CGBlendMode.kCGBlendModeCopy)
                    CGContextSetInterpolationQuality(bitmap, kCGInterpolationNone)
                    CGContextDrawImage(bitmap, CGRectMake(0.0, 0.0, fullWidth, fullHeight), snapshot)
                }
            } finally {
                CGImageRelease(snapshot)
            }
        }

        override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster {
            if (initial != null) require(initial.width == width && initial.height == height) { "the initial raster has another size" }
            return paintInBitmap(initial) { bitmap ->
                CGContextConcatCTM(bitmap, flip(height).concat(deviceToRaster).concat(userToDevice).toCGAffine())
                val savedCtx = ctx
                val savedOpen = openLayers
                val savedLayers = layers
                val savedGroups = groups.toList()
                try {
                    ctx = bitmap
                    openLayers = 0
                    layers = 0
                    groups.clear()
                    content()
                } finally {
                    // Layers the content left open end on the bitmap.
                    while (layers > 0) { CGContextEndTransparencyLayer(bitmap); layers-- }
                    ctx = savedCtx
                    openLayers = savedOpen
                    layers = savedLayers
                    groups.clear()
                    groups.addAll(savedGroups)
                }
            } ?: KiteRaster(width, height)
        }

        override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
            require(raster.width == width && raster.height == height) { "the raster has another size" }
            val image = runCatching { raster.asPixelBuffer().toCGImage() }.getOrNull() ?: return
            try {
                CGContextSaveGState(host)
                try {
                    // Undo the host's own transform, then go from the image, which runs up with its
                    // top row first, through raster pixels to device pixels.
                    val toDevice = deviceToRaster.invert() ?: return
                    CGContextConcatCTM(host, CGAffineTransformInvert(userToDevice.toCGAffine()))
                    CGContextConcatCTM(host, toDevice.concat(flip(height)).toCGAffine())
                    CGContextSetBlendMode(host, blendMode.toCG())
                    platform.CoreGraphics.CGContextSetAlpha(host, alpha.coerceIn(0.0, 1.0))
                    CGContextSetInterpolationQuality(host, if (scale == 1.0) kCGInterpolationNone else kCGInterpolationLow)
                    CGContextDrawImage(host, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
                } finally {
                    CGContextRestoreGState(host)
                }
            } finally {
                CGImageRelease(image)
            }
        }

        /**
         * A premultiplied RGBA bitmap context of the step's size, which starts as [initial] or
         * transparent, given to [paint]; then its pixels as straight ARGB. Null when CoreGraphics
         * cannot make the context.
         */
        private fun paintInBitmap(initial: KiteRaster?, paint: (CGContextRef) -> Unit): KiteRaster? {
            val rgba = ByteArray(width * height * 4)
            if (initial != null) {
                for (i in initial.pixels.indices) {
                    val p = initial.pixels[i]
                    val a = p ushr 24
                    rgba[4 * i] = (((p ushr 16) and 0xFF) * a / 255).toByte()
                    rgba[4 * i + 1] = (((p ushr 8) and 0xFF) * a / 255).toByte()
                    rgba[4 * i + 2] = ((p and 0xFF) * a / 255).toByte()
                    rgba[4 * i + 3] = a.toByte()
                }
            }
            rgba.usePinned { pinned ->
                val space = CGColorSpaceCreateDeviceRGB()
                val bitmap = CGBitmapContextCreate(
                    pinned.addressOf(0), width.toULong(), height.toULong(), 8u, (width * 4).toULong(), space,
                    CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
                )
                CGColorSpaceRelease(space)
                if (bitmap == null) return null
                try {
                    paint(bitmap)
                } finally {
                    CGContextRelease(bitmap)
                }
            }
            return KiteRaster(width, height, IntArray(width * height) { i ->
                val a = rgba[4 * i + 3].toInt() and 0xFF
                if (a == 0) return@IntArray 0
                fun straight(k: Int) = minOf(255, ((rgba[4 * i + k].toInt() and 0xFF) * 255 + a / 2) / a)
                (a shl 24) or (straight(0) shl 16) or (straight(1) shl 8) or straight(2)
            })
        }
    }

    override fun applySoftMask(
        kind: SoftMask.Kind,
        maskBBox: KiteRectangle, maskCtm: KiteMatrix,
        render: () -> Unit,
        renderMask: (KiteCanvas) -> Unit,
    ) {
        applySoftMask(kind, maskBBox, maskCtm, null, render, renderMask)
    }

    /**
     * ISO 32000-1, 11.6.5.2: the mask group draws into a bitmap of its own. Its alpha, or
     * its luminosity over a black backdrop, becomes a grey mask that the content paints
     * through with CGContextClipToMask. So the mask group's colours never reach the page,
     * and each paint keeps its own blend mode against the page (#79). The [transfer]
     * table maps each value of the grey mask.
     */
    override fun applySoftMask(
        kind: SoftMask.Kind,
        maskBBox: KiteRectangle, maskCtm: KiteMatrix,
        transfer: KiteMaskTransfer?,
        render: () -> Unit,
        renderMask: (KiteCanvas) -> Unit,
    ) {
        val toDevice = toOutputPixels()
        val userToDevice = toDevice.useContents { KiteMatrix(a, b, c, d, tx, ty) }
        val area = maskArea(maskBBox, userToDevice.concat(maskCtm), userToDevice)
        if (area == null) {
            render() // Malformed geometry: keep the paint without its unusable mask.
            return
        }
        val (x0, y0) = area[0] to area[1]
        val width = area[2] - x0
        val height = area[3] - y0
        // The mask is zero wherever the content could show.
        if (width <= 0 || height <= 0) return
        val pixels = width.toLong() * height
        if (pixels > MASK_PIXEL_BUDGET * UNBOUNDED_MASK_FACTOR) {
            render() // An unclipped box far past any page: keep the paint without its mask.
            return
        }
        // Past the raster budget the mask applies at a lower resolution instead of being dropped.
        val scale = if (pixels > MASK_PIXEL_BUDGET) sqrt(MASK_PIXEL_BUDGET.toDouble() / pixels) else 1.0
        val w = maxOf(1, ceil(width * scale).toInt())
        val h = maxOf(1, ceil(height * scale).toInt())
        // A mask that the paint before used, under the same matrix and in the same pixels, is not
        // rendered again: 49 squares under one mask rendered its group 49 times (#912).
        val key = MaskKey(renderMask, kind, transfer, maskBBox, maskCtm, ctx.toLong(), userToDevice, area.toList(), scale)
        val mask = keptMask?.takeIf { keptKey == key } ?: run {
            val values = maskValues(kind, w, h, x0, y0, scale, toDevice, renderMask)
            if (values != null && transfer != null) {
                for (i in values.indices) values[i] = transfer[values[i].toInt() and 255].toByte()
            }
            dropKeptMask()
            values?.let { greyImage(it, w, h) }?.also {
                keptMask = it
                keptKey = key
            }
        }
        if (mask == null) {
            render()
            return
        }
        CGContextSaveGState(ctx)
        // The content composites as usual, also inside a knockout group.
        groups.addLast(Group(layered = false, knockout = false, masked = true))
        try {
            // Clip in device pixels, then return to the user space the content paints in.
            CGContextConcatCTM(ctx, CGAffineTransformInvert(toDevice))
            CGContextClipToMask(ctx, CGRectMake(x0.toDouble(), y0.toDouble(), width.toDouble(), height.toDouble()), mask)
            CGContextConcatCTM(ctx, toDevice)
            render()
        } finally {
            groups.removeLastOrNull()
            CGContextRestoreGState(ctx)
        }
    }

    /** What a kept mask is kept by: everything that decides its pixels (#912). */
    private data class MaskKey(
        val renderMask: (KiteCanvas) -> Unit,
        val kind: SoftMask.Kind,
        val transfer: KiteMaskTransfer?,
        val box: KiteRectangle,
        val maskCtm: KiteMatrix,
        val context: Long,
        val userToDevice: KiteMatrix,
        val area: List<Int>,
        val scale: Double,
    )

    /** The grey mask the last masked paint used, until the key or the page changes. */
    private var keptMask: CGImageRef? = null
    private var keptKey: MaskKey? = null

    /** How many mask groups this canvas has rendered, for a test. */
    internal var maskRenders: Int = 0
        private set

    private fun dropKeptMask() {
        keptMask?.let { CGImageRelease(it) }
        keptMask = null
        keptKey = null
    }

    /**
     * The device pixels that [box] covers under [boxToDevice], inside the clip, as
     * left, bottom, right and top. Null when the geometry is not finite.
     */
    private fun maskArea(box: KiteRectangle, boxToDevice: KiteMatrix, userToDevice: KiteMatrix): IntArray? {
        val b = box.normalized()
        val bounds = deviceBounds(b.left, b.bottom, b.right, b.top, boxToDevice) ?: return null
        val clip = CGContextGetClipBoundingBox(ctx).useContents {
            deviceBounds(origin.x, origin.y, origin.x + size.width, origin.y + size.height, userToDevice)
        }
        // A context without a finite clip box leaves the mask box as it is.
        if (clip != null) {
            bounds[0] = maxOf(bounds[0], clip[0])
            bounds[1] = maxOf(bounds[1], clip[1])
            bounds[2] = minOf(bounds[2], clip[2])
            bounds[3] = minOf(bounds[3], clip[3])
        }
        return intArrayOf(floor(bounds[0]).toInt(), floor(bounds[1]).toInt(), ceil(bounds[2]).toInt(), ceil(bounds[3]).toInt())
    }

    /** The bounds of a rectangle under [m] as left, bottom, right and top, or null when not finite. */
    private fun deviceBounds(left: Double, bottom: Double, right: Double, top: Double, m: KiteMatrix): DoubleArray? {
        val xs = doubleArrayOf(m.transformX(left, bottom), m.transformX(right, bottom), m.transformX(left, top), m.transformX(right, top))
        val ys = doubleArrayOf(m.transformY(left, bottom), m.transformY(right, bottom), m.transformY(left, top), m.transformY(right, top))
        if (!xs.all { it.isFinite() } || !ys.all { it.isFinite() }) return null
        // Keep the bounds within what an Int can hold: the clip cuts them down anyway.
        fun c(v: Double) = v.coerceIn(-1e9, 1e9)
        return doubleArrayOf(c(xs.min()), c(ys.min()), c(xs.max()), c(ys.max()))
    }

    /**
     * One mask value per pixel, from the top row down, for [w] by [h] pixels whose bottom
     * left corner is device pixel ([x0], [y0]) at [scale]. The value is the mask group's
     * alpha, or for a luminosity mask its luminosity over black (ISO 32000-1, 11.5.3).
     */
    private fun maskValues(
        kind: SoftMask.Kind, w: Int, h: Int, x0: Int, y0: Int, scale: Double,
        toDevice: CValue<CGAffineTransform>, renderMask: (KiteCanvas) -> Unit,
    ): ByteArray? {
        maskRenders++
        val rgba = ByteArray(w * h * 4)
        rgba.usePinned { pinned ->
            val space = CGColorSpaceCreateDeviceRGB()
            val maskCtx = CGBitmapContextCreate(
                pinned.addressOf(0), w.toULong(), h.toULong(), 8u, (w * 4).toULong(), space,
                CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
            )
            CGColorSpaceRelease(space)
            if (maskCtx == null) return null
            try {
                if (kind.readsColor) {
                    // Unpainted pixels show the black backdrop, whose luminosity is zero.
                    CGContextSetRGBFillColor(maskCtx, 0.0, 0.0, 0.0, 1.0)
                    CGContextFillRect(maskCtx, CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()))
                }
                CGContextScaleCTM(maskCtx, scale, scale)
                CGContextTranslateCTM(maskCtx, -x0.toDouble(), -y0.toDouble())
                CGContextConcatCTM(maskCtx, toDevice)
                // The mask group's canvas paints no page, so what it kept goes with it.
                val maskCanvas = CoreGraphicsCanvas(maskCtx)
                try {
                    renderMask(maskCanvas)
                } finally {
                    maskCanvas.releaseCaches()
                }
            } finally {
                CGContextRelease(maskCtx)
            }
        }
        if (kind == SoftMask.Kind.Alpha) return ByteArray(w * h) { rgba[it * 4 + 3] }
        // Opaque over black, so the premultiplied colour is the colour itself.
        return ByteArray(w * h) { i ->
            val r = rgba[i * 4].toInt() and 255
            val g = rgba[i * 4 + 1].toInt() and 255
            val b = rgba[i * 4 + 2].toInt() and 255
            kind.levelOf(r, g, b).toByte()
        }
    }

    /** A DeviceGray image of [values], [w] by [h] pixels, for CGContextClipToMask. */
    private fun greyImage(values: ByteArray, w: Int, h: Int): CGImageRef? {
        val cfData = values.toCFData() ?: return null
        val provider = CGDataProviderCreateWithCFData(cfData)
        CFRelease(cfData)   // the provider holds its own reference
        if (provider == null) return null
        val cs = CGColorSpaceCreateDeviceGray()
        val img = CGImageCreate(
            w.toULong(), h.toULong(), 8u, 8u, w.toULong(), cs,
            CGImageAlphaInfo.kCGImageAlphaNone.value,
            provider, null, true, CGColorRenderingIntent.kCGRenderingIntentDefault,
        )
        CGColorSpaceRelease(cs)
        CGDataProviderRelease(provider)
        return img
    }

    /* ─── Helpers ─────────────────────────────────────────────────────────── */

    private fun buildPath(src: KitePath, ctm: KiteMatrix) {
        CGContextBeginPath(ctx)
        for (seg in src.segments) {
            when (seg) {
                is KitePath.Segment.MoveTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    CGContextMoveToPoint(ctx, x, y)
                }
                is KitePath.Segment.LineTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    CGContextAddLineToPoint(ctx, x, y)
                }
                is KitePath.Segment.CurveTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    val x3 = ctm.transformX(seg.x3, seg.y3)
                    val y3 = ctm.transformY(seg.x3, seg.y3)
                    CGContextAddCurveToPoint(ctx, x1, y1, x2, y2, x3, y3)
                }
                is KitePath.Segment.QuadTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    CGContextAddQuadCurveToPoint(ctx, x1, y1, x2, y2)
                }
                KitePath.Segment.Close -> CGContextClosePath(ctx)
            }
        }
    }

    private fun KiteMatrix.toCGAffine(): CValue<platform.CoreGraphics.CGAffineTransform> =
        CGAffineTransformMake(a, b, c, d, e, f)

    private fun KiteBlendMode.toCG(): CGBlendMode = when (this) {
        KiteBlendMode.Normal -> CGBlendMode.kCGBlendModeNormal
        KiteBlendMode.Multiply -> CGBlendMode.kCGBlendModeMultiply
        KiteBlendMode.Screen -> CGBlendMode.kCGBlendModeScreen
        KiteBlendMode.Overlay -> CGBlendMode.kCGBlendModeOverlay
        KiteBlendMode.Darken -> CGBlendMode.kCGBlendModeDarken
        KiteBlendMode.Lighten -> CGBlendMode.kCGBlendModeLighten
        KiteBlendMode.ColorDodge -> CGBlendMode.kCGBlendModeColorDodge
        KiteBlendMode.ColorBurn -> CGBlendMode.kCGBlendModeColorBurn
        KiteBlendMode.HardLight -> CGBlendMode.kCGBlendModeHardLight
        KiteBlendMode.SoftLight -> CGBlendMode.kCGBlendModeSoftLight
        KiteBlendMode.Difference -> CGBlendMode.kCGBlendModeDifference
        KiteBlendMode.Exclusion -> CGBlendMode.kCGBlendModeExclusion
        KiteBlendMode.Hue -> CGBlendMode.kCGBlendModeHue
        KiteBlendMode.Saturation -> CGBlendMode.kCGBlendModeSaturation
        KiteBlendMode.Color -> CGBlendMode.kCGBlendModeColor
        KiteBlendMode.Luminosity -> CGBlendMode.kCGBlendModeLuminosity
        KiteBlendMode.Plus -> CGBlendMode.kCGBlendModePlusLighter
    }

    private companion object {
        /** The size a host face is laid out at, in units to the em, before the scale to the font size. */
        const val HOST_EM = 1000.0

        /** Glyph outline paths one canvas keeps, the count AWT keeps glyph rasters for (#911). */
        const val GLYPH_PATHS = 4096

        /** Pixels one soft mask may use before it drops to a lower resolution, as on AWT. */
        const val MASK_PIXEL_BUDGET = KITE_DEFAULT_MAX_RASTER_PIXELS

        /** A mask area this many budgets wide cannot be a page render; it keeps the paint unmasked. */
        const val UNBOUNDED_MASK_FACTOR = 16L
    }
}

/** [text] as a CFString of the same UTF-16 units, which the caller releases. */
@OptIn(ExperimentalForeignApi::class)
private fun createCFString(text: String): CFStringRef? = memScoped {
    val chars = allocArray<UShortVar>(text.length.coerceAtLeast(1))
    for (i in text.indices) chars[i] = text[i].code.toUShort()
    CFStringCreateWithCharacters(null, chars, text.length.toLong())
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toCFData(): CFDataRef? = usePinned { pinned ->
    CFDataCreate(null, pinned.addressOf(0).reinterpret(), size.toLong())
}

@OptIn(ExperimentalForeignApi::class)
private typealias DoubleVar = kotlinx.cinterop.DoubleVar
