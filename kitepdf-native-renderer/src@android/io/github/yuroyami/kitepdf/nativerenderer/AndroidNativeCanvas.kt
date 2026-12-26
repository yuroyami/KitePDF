package io.github.yuroyami.kitepdf.nativerenderer

import android.graphics.BlendMode as AndroidBlendMode
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteBitmapCache
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kitecanvas.pixels.toAndroidBitmap
import io.github.yuroyami.kitepdf.core.render.KiteImageSampling
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitepdf.core.render.gridFitImage
import io.github.yuroyami.kitepdf.core.render.hostTextParts
import io.github.yuroyami.kitepdf.core.render.imageSampling
import io.github.yuroyami.kitepdf.core.render.pdfStrokePen
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.KiteRasterStep
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.paintComplexShading
import io.github.yuroyami.kitepdf.core.render.paintSeparateCircles
import io.github.yuroyami.kitepdf.core.render.sampleStops
import io.github.yuroyami.kitepdf.core.render.toSampledRgbaBytes
import io.github.yuroyami.kitepdf.core.render.twoCircleParameter

/**
 * [KiteCanvas] backed by [android.graphics.Canvas].
 *
 * This is the right choice on Android when you don't want Compose: pass a
 * `Canvas` from your custom View's `onDraw(Canvas)` override straight into
 * the constructor and the renderer paints into it.
 *
 * Pair with [AndroidPdfBitmapRenderer] for the "render a PDF page into a
 * Bitmap" use case.
 *
 * Blend modes require API 29+ (`Paint.setBlendMode`). The module's minSdk
 * is 29 to match. See kitepdf-native-renderer/module.yaml.
 */
public class AndroidNativeCanvas(canvas: AndroidCanvas) : KiteCanvas {

    /** The canvas that paints go to: the host's, or the bitmap of a raster step's render. */
    private var canvas: AndroidCanvas = canvas

    /** Open layers from clip pushes + transparency groups. */
    private var openLayers = 0

    /** The open layers of groups and soft masks alone, whose pixels Android keeps to itself. */
    private var layers = 0

    /**
     * The bitmap the host canvas draws into, as [AndroidPdfBitmapRenderer]'s does, so a raster
     * step can read the backdrop from it. Null for a canvas on screen.
     */
    internal var target: android.graphics.Bitmap? = null

    /**
     * How many output pixels the host canvas's own matrix leaves in one: 1 for a bitmap or a screen, and
     * the print resolution over 72 for a page of a PDF, whose matrix ends in points. What this canvas
     * rasterizes in the pixels of that matrix, a kept mask or a knockout element, takes it in (#1335).
     */
    internal var outputScale: Double = 1.0

    /** The matrix from the units of a draw call to output pixels. */
    private fun toOutputPixels(): Matrix = Matrix().also {
        @Suppress("DEPRECATION")
        canvas.getMatrix(it)
        if (outputScale != 1.0 && canvas === hostCanvas) it.postScale(outputScale.toFloat(), outputScale.toFloat())
    }

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {
        dropKeptMask()
        lastMaskKey = null
        clipIds.clear()
        openLayers = 0
        layers = 0
        groups.clear()
    }

    override fun endPage() {
        // Defensive: well-formed PDFs always pair pushes with pops. A knockout element left open
        // ends first, which puts back the canvas it painted over.
        groups.firstOrNull { it.element != null }?.element?.let { endKnockoutElement(it) }
        dropKeptMask()
        lastMaskKey = null
        clipIds.clear()
        while (openLayers > 0) {
            canvas.restore()
            openLayers--
        }
        layers = 0
        groups.clear()
    }

    override fun fillPath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        val p = toAndroidPath(path, ctm, scratchPath).apply {
            fillType = if (evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
        }
        val paint = Paint().apply {
            isAntiAlias = true
            style = Paint.Style.FILL
            this.color = color.toArgb(alpha)
            applyPaintBlend(blendMode)
        }
        canvas.drawPath(p, paint)
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double,
        alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double,
        lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        val pen = pdfStrokePen(ctm, lineWidth)
        val p = toAndroidPath(path, pen.pathMatrix, scratchPath)
        val paint = Paint().apply {
            isAntiAlias = true
            style = Paint.Style.STROKE
            this.color = color.toArgb(alpha)
            strokeWidth = pen.width.toFloat()
            strokeCap = when (lineCap) { 1 -> Paint.Cap.ROUND; 2 -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
            strokeJoin = when (lineJoin) { 1 -> Paint.Join.ROUND; 2 -> Paint.Join.BEVEL; else -> Paint.Join.MITER }
            strokeMiter = miterLimit.toFloat().coerceAtLeast(1f)
            if (!dashArray.isNullOrEmpty()) {
                // Dash lengths are user-space units; device px = unit × scale.
                val intervals = scaledDashIntervals(dashArray, pen.dashScale)
                pathEffect = DashPathEffect(intervals, (dashPhase * pen.dashScale).toFloat())
            }
            applyPaintBlend(blendMode)
        }
        val m = pen.strokeMatrix
        if (m == null) {
            canvas.drawPath(p, paint)
        } else {
            // The canvas strokes in local space under the matrix, which draws the elliptical pen.
            canvas.save()
            try {
                canvas.concat(pdfMatrixToAndroid(m))
                canvas.drawPath(p, paint)
            } finally {
                canvas.restore()
            }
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
        val paint = Paint().apply {
            isAntiAlias = true
            style = Paint.Style.FILL
            this.color = color.toArgb(alpha)
            applyPaintBlend(blendMode)
        }
        var penX = 0.0
        for (glyph in glyphs) {
            val outline = glyph.outline
            if (outline != null && !outline.isEmpty()) {
                val glyphMatrix = textToDevice
                    .concat(KiteMatrix.translation(penX + glyph.xOffset * unitScale, glyph.yOffset * unitScale))
                    .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))
                // The outline's path, in font units, made once, where a page of 3,000 glyphs built
                // a path segment by segment for each glyph on every draw (#911). One native call
                // maps it to the device: filled under the glyph's matrix instead, with a save
                // and a restore of the canvas, it drew the same pixels a fifth slower.
                glyphPath(outline).transform(pdfMatrixToAndroid(glyphMatrix), scratchPath)
                canvas.drawPath(scratchPath, paint)
            }
            penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust
        }
        // A glyph that the embedded program gives no outline draws nothing, on every canvas: the
        // program is the source of the glyphs (ISO 32000-1, 9.9), and a host face in its place
        // hid a font that KitePDF could not read (#280, #853).
    }

    /**
     * Glyph outlines as paths in font units, the ones used last kept, up to [GLYPH_PATHS], the
     * count AWT keeps glyph rasters for (#911). A font gives each glyph one outline object.
     */
    private val glyphPaths = LinkedHashMap<KitePath, Path>()

    /** How many glyph outlines this canvas has turned into a path, for a test. */
    internal var glyphPathConversions: Int = 0
        private set

    private fun glyphPath(outline: KitePath): Path {
        // Taken out and put back, so the map's order is the order of last use.
        glyphPaths.remove(outline)?.let { glyphPaths[outline] = it; return it }
        glyphPathConversions++
        val path = toAndroidPath(outline, KiteMatrix.IDENTITY).apply { fillType = Path.FillType.WINDING }
        glyphPaths[outline] = path
        if (glyphPaths.size > GLYPH_PATHS) glyphPaths.remove(glyphPaths.keys.first())
        return path
    }

    /**
     * Fallback for non-embedded fonts (e.g. the Standard-14). Renders with a
     * platform logical font: zero bundled bytes, since Android already ships
     * Serif / SansSerif / Monospace faces that are metric-compatible stand-ins
     * for Times / Helvetica / Courier. Mirrors AwtCanvas / ComposeCanvas.
     */
    private fun drawTextViaSystemFont(
        glyphs: List<TextGlyph>,
        fontSize: Double,
        fontSpec: FontSpec,
        textMatrix: KiteMatrix,
        color: RgbColor,
        alpha: Double,
        blendMode: KiteBlendMode,
    ) {
        val text = glyphs.joinToString("") { it.text }
        if (text.isBlank()) return

        // The face draws at the device size of the em, sy, and the rest of the whole text matrix,
        // shear and reflection included, maps its y-down space onto the y-up text space: a
        // decomposition into a rotation and two lengths drew a slanted run upright and a mirrored
        // one unmirrored (ISO 32000-1, 9.4.4; #848), as the Compose canvas no longer does (#416).
        val sy = kotlin.math.sqrt(textMatrix.c * textMatrix.c + textMatrix.d * textMatrix.d)
        if (sy == 0.0) return
        val renderedSize = (fontSize * sy).coerceAtLeast(0.01)

        canvas.save()
        openLayers++
        try {
            canvas.concat(
                android.graphics.Matrix().apply {
                    setValues(
                        floatArrayOf(
                            (textMatrix.a / sy).toFloat(), (-textMatrix.c / sy).toFloat(), textMatrix.e.toFloat(),
                            (textMatrix.b / sy).toFloat(), (-textMatrix.d / sy).toFloat(), textMatrix.f.toFloat(),
                            0f, 0f, 1f,
                        ),
                    )
                },
            )
            val paint = Paint().apply {
                isAntiAlias = true
                style = Paint.Style.FILL
                this.color = color.toArgb(alpha)
                typeface = systemFontFor(fontSpec)
                textSize = renderedSize.toFloat()
                fontSpec.language?.let { textLocale = java.util.Locale.forLanguageTag(it) }
                applyPaintBlend(blendMode)
            }
            // Position each glyph by the PDF's OWN advance widths (1/1000 em),
            // not the substitute font's natural metrics, otherwise spacing
            // drifts and glyphs crowd together / overlap. advScale already carries
            // sy (renderedSize), so the text-space spacing adjust needs it too.
            val advScale = renderedSize / 1000.0
            for (part in hostTextParts(glyphs, advScale, sy)) {
                if (part.shaped) {
                    // One string, which Android shapes and orders, so Arabic letters join (#588),
                    // fitted to the width the document gives its glyphs.
                    val natural = paint.measureText(part.text)
                    canvas.save()
                    canvas.translate(part.x.toFloat(), 0f)
                    if (natural > 0f && part.width > 0.0) canvas.scale((part.width / natural).toFloat(), 1f)
                    canvas.drawText(part.text, 0f, 0f, paint)
                    canvas.restore()
                    continue
                }
                var x = part.x
                for (glyph in part.glyphs) {
                    val t = glyph.text
                    if (t.isNotEmpty() && t != " ") canvas.drawText(t, x.toFloat(), 0f, paint)
                    x += glyph.advanceWidth * advScale
                }
            }
        } finally {
            canvas.restore()
            openLayers--
        }
    }

    /**
     * The outline of [text] in the logical font [drawGlyphs] draws a font without
     * embedded outlines in, at 1000 units per em with y up (#85). Null before API 34,
     * which has no way to walk a path.
     */
    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val path = Path()
        Paint().apply {
            typeface = systemFontFor(fontSpec)
            textSize = 1000f
            fontSpec.language?.let { textLocale = java.util.Locale.forLanguageTag(it) }
        }.getTextPath(text, 0, text.length, 0f, 0f, path)
        val b = KitePath.Builder()
        val it = path.pathIterator
        val p = FloatArray(8)
        while (true) {
            when (it.next(p, 0)) {
                android.graphics.PathIterator.VERB_MOVE -> b.moveTo(p[0].toDouble(), -p[1].toDouble())
                android.graphics.PathIterator.VERB_LINE -> b.lineTo(p[2].toDouble(), -p[3].toDouble())
                // Glyph paths hold no conics; one would draw as its quadratic hull.
                android.graphics.PathIterator.VERB_QUAD, android.graphics.PathIterator.VERB_CONIC ->
                    b.quadTo(p[2].toDouble(), -p[3].toDouble(), p[4].toDouble(), -p[5].toDouble())
                android.graphics.PathIterator.VERB_CUBIC -> b.curveTo(
                    p[2].toDouble(), -p[3].toDouble(), p[4].toDouble(), -p[5].toDouble(), p[6].toDouble(), -p[7].toDouble(),
                )
                android.graphics.PathIterator.VERB_CLOSE -> b.close()
                else -> break
            }
        }
        return b.build()
    }

    /**
     * Map a non-embedded PDF font to an Android logical font (mirrors AwtCanvas's family/style
     * choice). The paint's text locale then picks the CJK fallback face of the font's language,
     * since the logical serif face draws Han characters in the fallback of the device locale (#472).
     */
    private fun systemFontFor(spec: FontSpec): Typeface {
        val base = when (spec.family) {
            KiteFontFamily.Serif -> Typeface.SERIF
            KiteFontFamily.Monospace -> Typeface.MONOSPACE
            KiteFontFamily.SansSerif -> Typeface.SANS_SERIF
        }
        val style = when {
            spec.bold && spec.italic -> Typeface.BOLD_ITALIC
            spec.bold -> Typeface.BOLD
            spec.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return Typeface.create(base, style)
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
            elementBlend = AndroidBlendMode.DST_OUT
            paint(1.0, KiteBlendMode.Normal)
            elementBlend = AndroidBlendMode.SRC_OVER
            paint(alpha, KiteBlendMode.Normal)
        } finally {
            elementBlend = null
        }
    }

    /** How the element that [asElement] paints now composites in a knockout group, null outside one. */
    private var elementBlend: AndroidBlendMode? = null

    private fun paintShading(
        shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
        if (shading is KiteShading.Radial) {
            val b = android.graphics.Rect()
            if (!canvas.getClipBounds(b)) return
            val surface = KiteRectangle(b.left.toDouble(), b.top.toDouble(), b.right.toDouble(), b.bottom.toDouble())
            if (paintSeparateCircles(shading, ctm, clipPath, alpha, blendMode, surface)) return
        }
        val stops = shading.sampleStops() ?: return
        // An end that is not extended paints nothing past it (ISO 32000-1, 8.7.4.5.3 and
        // 8.7.4.5.4). A transparent stop on that end makes the clamp past it transparent.
        val (extendStart, extendEnd) = when (shading) {
            is KiteShading.Axial -> shading.extendStart to shading.extendEnd
            is KiteShading.Radial -> shading.extendStart to shading.extendEnd
            else -> true to true
        }
        val start = if (extendStart) 0 else 1
        val count = stops.colors.size + start + (if (extendEnd) 0 else 1)
        val colors = IntArray(count) { i ->
            val k = i - start
            if (k in stops.colors.indices) stops.colors[k].toArgb(alpha) else Color.TRANSPARENT
        }
        val positions = FloatArray(count) { i ->
            val k = i - start
            if (k in stops.offsets.indices) stops.offsets[k].toFloat() else if (k < 0) 0f else 1f
        }

        // The gradient is built in shading space and the CTM maps it as a whole, so a
        // non-uniform or skewed CTM turns circles into ellipses and tilts the bands
        // (ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4). A CTM without an inverse paints nothing.
        val det = ctm.a * ctm.d - ctm.b * ctm.c
        if (det == 0.0 || !det.isFinite()) return
        val c = when (shading) {
            is KiteShading.Axial -> shading.coords
            is KiteShading.Radial -> shading.coords
            else -> return // complex shading types already handled by paintComplexShading
        }
        val shader: Shader = if (shading is KiteShading.Axial) {
            LinearGradient(
                c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat(),
                colors, positions, Shader.TileMode.CLAMP,
            )
        } else {
            // A radial shading runs between two circles (ISO 32000-1, 8.7.4.5.4), which
            // Android draws from API 31 on. The end radius is at least a tenth of a device pixel.
            val r0 = c[2].coerceAtLeast(0.0)
            val r1 = c[5].coerceAtLeast(0.1 / kotlin.math.sqrt(kotlin.math.abs(det)))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                RadialGradient(
                    c[0].toFloat(), c[1].toFloat(), r0.toFloat(), c[3].toFloat(), c[4].toFloat(), r1.toFloat(),
                    LongArray(colors.size) { Color.pack(colors[it]) }, positions, Shader.TileMode.CLAMP,
                )
            } else if (c[0] == c[3] && c[1] == c[4]) {
                concentricGradient(c, r0, r1, colors, positions)
            } else {
                // One gradient around the end circle would move an off-centre shading, so draw
                // its pixels (#591).
                drawTwoCircles(c, r0, r1, colors, positions, ctm, clipPath, blendMode)
                return
            }
        }
        shader.setLocalMatrix(pdfMatrixToAndroid(ctm))
        val paint = Paint().apply {
            isAntiAlias = true
            style = Paint.Style.FILL
            this.shader = shader
            applyPaintBlend(blendMode)
        }
        if (clipPath != null) {
            val cp = toAndroidPath(clipPath, ctm, scratchPath).apply { fillType = Path.FillType.WINDING }
            canvas.drawPath(cp, paint)
        } else {
            canvas.drawPaint(paint)
        }
    }

    /** One circle standing in for a radial shading between two circles that share a centre, below API 31. */
    private fun concentricGradient(c: DoubleArray, r0: Double, r1: Double, colors: IntArray, positions: FloatArray): Shader {
        // Offset s lies on the circle of radius r0 + s (r1 - r0), as a fraction of the larger radius.
        val outer = maxOf(r0, r1)
        val mapped = FloatArray(positions.size) { ((r0 + positions[it] * (r1 - r0)) / outer).toFloat() }
        val ordered = colors.copyOf()
        if (r1 < r0) { mapped.reverse(); ordered.reverse() }
        return RadialGradient(c[3].toFloat(), c[4].toFloat(), outer.toFloat(), ordered, mapped, Shader.TileMode.CLAMP)
    }

    /**
     * A radial shading between two circles drawn as an image of the pixels of the region it
     * fills, [clipPath] or the whole canvas, below API 31, where Android has no such gradient
     * (#591). Each pixel takes the colour at the [twoCircleParameter] of its centre, from
     * [colors] at [positions], each end held past it. A large region is drawn at a lower
     * resolution and scaled up, which a smooth gradient hides.
     */
    private fun drawTwoCircles(
        c: DoubleArray, r0: Double, r1: Double, colors: IntArray, positions: FloatArray,
        ctm: KiteMatrix, clipPath: KitePath?, blendMode: KiteBlendMode,
    ) {
        val toShading = ctm.invert() ?: return
        val bounds = android.graphics.Rect()
        if (!canvas.getClipBounds(bounds)) return
        val region = clipPath?.let { toAndroidPath(it, ctm, scratchPath).apply { fillType = Path.FillType.WINDING } }
        if (region != null) {
            val r = android.graphics.RectF().also { region.computeBounds(it, true) }
            val left = kotlin.math.floor(r.left).toInt()
            val top = kotlin.math.floor(r.top).toInt()
            if (!bounds.intersect(left, top, kotlin.math.ceil(r.right).toInt(), kotlin.math.ceil(r.bottom).toInt())) return
        }
        if (bounds.isEmpty) return
        val area = bounds.width().toDouble() * bounds.height()
        val pixelSize = if (area <= TWO_CIRCLE_MAX_PIXELS) 1.0 else kotlin.math.sqrt(area / TWO_CIRCLE_MAX_PIXELS)
        val width = kotlin.math.ceil(bounds.width() / pixelSize).toInt()
        val height = kotlin.math.ceil(bounds.height() / pixelSize).toInt()
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val y = bounds.top + (row + 0.5) * pixelSize
            for (col in 0 until width) {
                val x = bounds.left + (col + 0.5) * pixelSize
                val s = twoCircleParameter(
                    toShading.transformX(x, y), toShading.transformY(x, y), c[0], c[1], r0, c[3], c[4], r1,
                ) ?: continue
                pixels[row * width + col] = argbAt(colors, positions, s)
            }
        }
        val image = PixelBuffer.ofInts(pixels, width, height, AlphaKind.Straight).toAndroidBitmap()
        val paint = Paint().apply {
            isFilterBitmap = true
            applyPaintBlend(blendMode)
        }
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        val dst = android.graphics.RectF(left, top, left + (width * pixelSize).toFloat(), top + (height * pixelSize).toFloat())
        canvas.save()
        if (region != null) canvas.clipPath(region)
        canvas.drawBitmap(image, null, dst, paint)
        canvas.restore()
        image.recycle()
    }

    /** The colour of [colors] at [positions] at [s], each end held past it. At an offset two share, the later one wins. */
    private fun argbAt(colors: IntArray, positions: FloatArray, s: Double): Int {
        val t = s.toFloat()
        if (t <= positions.first()) return colors.first()
        if (t >= positions.last()) return colors.last()
        // The first position past t, which there is, since t is before the last.
        var lo = 1
        var hi = positions.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (positions[mid] > t) hi = mid else lo = mid + 1
        }
        val start = positions[lo - 1]
        val end = positions[lo]
        val f = if (end > start) (t - start) / (end - start) else 1f
        val from = colors[lo - 1]
        val to = colors[lo]
        fun mix(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return kotlin.math.round(a + (b - a) * f).toInt() shl shift
        }
        return mix(24) or mix(16) or mix(8) or mix(0)
    }

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        clipIds.addLast(++nextClipId)
        canvas.save()
        openLayers++
        val p = toAndroidPath(path, ctm).apply {
            fillType = if (evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
        }
        canvas.clipPath(p)
    }

    override fun popClip() {
        clipIds.removeLastOrNull()
        if (openLayers > 0) {
            canvas.restore()
            openLayers--
        }
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) {
        drawImage(image, ctm, alpha, KiteBlendMode.Normal)
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode): Unit =
        asElement(alpha, blendMode) { a, mode -> paintImage(image, ctm, a, mode) }

    private fun paintImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        // One sampling policy on every canvas (#122, #123). The ctm maps to this canvas's pixels,
        // and the edges of an unrotated image move outwards onto whole pixels, as in MuPDF (#300).
        val device = gridFitImage(ctm)
        val sampling = imageSampling(image.width, image.height, device, image.interpolate)
        val bm = bitmaps.getOrPut(image, sampling, { it.width.toLong() * it.height * 4 }) { decodeImage(image, sampling) }
        if (bm == null) {
            drawPlaceholder(ctm)
            return
        }
        canvas.save()
        openLayers++
        canvas.concat(pdfMatrixToAndroid(device))
        canvas.save()
        // Unit square (0,0)-(1,1), bitmap row 0 on the top edge (v = 1): the
        // Skia mapping. The old (0,-1) square with a positive Y scale drew
        // outside the CTM's image of the unit square, upside down.
        canvas.translate(0f, 1f)
        canvas.scale(1f / bm.width, -1f / bm.height)
        val paint = Paint().apply {
            this.alpha = (alpha.coerceIn(0.0, 1.0) * 255).toInt()
            // Set both ways: the default of this flag differs between Android versions.
            isFilterBitmap = sampling.smooth
            applyPaintBlend(blendMode)
        }
        canvas.drawBitmap(bm, 0f, 0f, paint)
        canvas.restore()
        canvas.restore()
        openLayers--
    }

    /** Bitmaps built from images, so that an image drawn many times converts once (#117). */
    private val bitmaps = KiteBitmapCache<android.graphics.Bitmap>()

    /** The image as a bitmap, averaged down when [sampling] shrinks it, so fine detail fades instead of dropping out (#122). */
    private fun decodeImage(image: KiteImageData, sampling: KiteImageSampling): android.graphics.Bitmap? = try {
        // Only a RAW image draws; every other kind is a placeholder on every canvas (#184). Its
        // samples come from core as straight-alpha RGBA, a band of rows at a time when the image
        // draws smaller (#381).
        if (image.kind != KiteImageData.Kind.RAW) {
            null
        } else {
            image.toSampledRgbaBytes(sampling)?.let { rgba ->
                rgbaBitmap(rgba, sampling.rasterWidth(image.width), sampling.rasterHeight(image.height))
            }
        }
    } catch (t: Throwable) {
        null
    }

    /** Straight RGBA as a premultiplied bitmap, which is what Canvas wants. */
    private fun rgbaBitmap(rgba: ByteArray, width: Int, height: Int): android.graphics.Bitmap =
        straightRgba(rgba, width, height).toAndroidBitmap()

    private fun drawPlaceholder(ctm: KiteMatrix) {
        canvas.save()
        canvas.concat(pdfMatrixToAndroid(ctm))
        val fill = Paint().apply { color = 0xFFE0E0E0.toInt(); style = Paint.Style.FILL }
        val stroke = Paint().apply {
            color = 0xFF888888.toInt(); style = Paint.Style.STROKE; strokeWidth = 0.01f
        }
        val rect = Path().apply {
            moveTo(0f, 0f); lineTo(1f, 0f); lineTo(1f, 1f); lineTo(0f, 1f); close()
        }
        canvas.drawPath(rect, fill)
        canvas.drawPath(rect, stroke)
        canvas.restore()
    }

    /**
     * A non-isolated group at full alpha in Normal paints straight onto its backdrop, so its
     * blend modes see what lies under it (ISO 32000-1, 11.4.5, #125). Any other group paints
     * into a layer. An Android layer always starts transparent, which is exact for a
     * non-isolated group only when no paint inside blends. In a knockout group (11.4.6)
     * each paint replaces what lies under it inside its shape.
     */
    override fun beginTransparencyGroup(
        bbox: KiteRectangle, ctm: KiteMatrix,
        isolated: Boolean, knockout: Boolean,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        // A group nested in a knockout group gets a bitmap, or else a layer, so its own paints do
        // not knock each other out.
        val nested = knockingOut
        if (nested && beginKnockoutElement(bbox, ctm, knockout, alpha, blendMode)) return
        val layered = isolated || knockout || nested || alpha < 1.0 || blendMode != KiteBlendMode.Normal
        groups.addLast(Group(layered, knockout))
        if (!layered) return
        val paint = Paint().apply {
            this.alpha = (alpha.coerceIn(0.0, 1.0) * 255).toInt()
            applyBlendMode(blendMode)
        }
        // ISO 32000-1, 11.6.6: the group is clipped to its box, so its layer is no larger (#824).
        canvas.saveLayer(layerBounds(bbox, ctm), paint)
        openLayers++
        layers++
    }

    /** An open group: whether it opened a layer, whether its paints knock out, and the bitmap of a knockout element. */
    private class Group(val layered: Boolean, val knockout: Boolean, val element: KnockoutElement? = null)

    private val groups = ArrayDeque<Group>()

    /**
     * A group nested in a knockout group, which paints to its own [bitmap] at pixel ([x], [y]),
     * pixels that [fromPixels] maps back to the canvas, and the state of the canvas it paints
     * over, which [endKnockoutElement] restores.
     */
    private class KnockoutElement(
        val bitmap: android.graphics.Bitmap, val x: Int, val y: Int, val fromPixels: Matrix,
        val alpha: Double, val blendMode: KiteBlendMode,
        val savedCanvas: AndroidCanvas, val savedOpen: Int, val savedLayers: Int, val savedGroups: List<Group>,
        val savedClipIds: List<Int>,
    )

    /**
     * ISO 32000-1, 11.4.4 and 11.4.6: a group nested in a knockout group is one element of it,
     * and composites with the parent's initial backdrop, not with its earlier paints. A saved
     * layer composites once, so the group paints to a bitmap of its own, as on Skia, and its end
     * draws that bitmap twice: to take the earlier paints away where the group's shape is, then
     * with the group's alpha and blend mode. Where the shape is 0 the earlier paints stay (#756).
     * Returns false when the group covers no pixel or too many, so it takes the plain layer.
     */
    private fun beginKnockoutElement(bbox: KiteRectangle, ctm: KiteMatrix, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode): Boolean {
        val local = layerBounds(bbox, ctm) ?: return false
        // The canvas's own matrix maps the group's box to the pixels it paints. On a hardware
        // canvas that matrix may be relative to a layer of the host's, so the end draws back
        // through its inverse rather than in absolute pixels.
        val toPixels = toOutputPixels()
        val back = Matrix()
        if (!toPixels.invert(back)) return false
        val box = android.graphics.RectF(local)
        toPixels.mapRect(box)
        val left = kotlin.math.floor(box.left).toInt()
        val top = kotlin.math.floor(box.top).toInt()
        val width = kotlin.math.ceil(box.right).toInt() - left
        val height = kotlin.math.ceil(box.bottom).toInt() - top
        if (width <= 0 || height <= 0 || width.toDouble() * height > STEP_MAX_PIXELS) return false
        val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val offscreen = AndroidCanvas(bitmap)
        offscreen.translate(-left.toFloat(), -top.toFloat())
        offscreen.concat(toPixels)
        val element = KnockoutElement(bitmap, left, top, back, alpha.coerceIn(0.0, 1.0), blendMode, canvas, openLayers, layers, groups.toList(), clipIds.toList())
        canvas = offscreen
        openLayers = 0
        layers = 0
        groups.addLast(Group(layered = false, knockout = knockout, element = element))
        return true
    }

    private fun endKnockoutElement(element: KnockoutElement) {
        // The clips and layers the group left open end on its bitmap.
        canvas.restoreToCount(1)
        canvas = element.savedCanvas
        openLayers = element.savedOpen
        layers = element.savedLayers
        groups.clear()
        groups.addAll(element.savedGroups)
        clipIds.clear()
        clipIds.addAll(element.savedClipIds)
        try {
            canvas.save()
            canvas.concat(element.fromPixels)
            val x = element.x.toFloat()
            val y = element.y.toFloat()
            canvas.drawBitmap(element.bitmap, x, y, Paint().apply { blendMode = AndroidBlendMode.DST_OUT })
            canvas.drawBitmap(
                element.bitmap, x, y,
                Paint().apply {
                    this.alpha = (element.alpha * 255).toInt()
                    applyBlendMode(element.blendMode)
                },
            )
            canvas.restore()
        } finally {
            element.bitmap.recycle()
        }
    }

    /**
     * True while the paints go straight to the layer of a knockout group. Against the
     * group's transparent backdrop a paint in any blend mode is its own colour, so it
     * replaces what lies under it, and the anti-aliased edge mixes by coverage (#125).
     */
    private val knockingOut: Boolean get() = groups.lastOrNull()?.knockout == true

    private fun Paint.applyPaintBlend(mode: KiteBlendMode) {
        if (knockingOut) blendMode = elementBlend ?: AndroidBlendMode.SRC else applyBlendMode(mode)
    }

    override fun endTransparencyGroup() {
        val ended = groups.removeLastOrNull()
        ended?.element?.let { endKnockoutElement(it); return }
        if (ended?.layered != true) return
        if (openLayers > 0) {
            canvas.restore()
            openLayers--
            layers--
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

    override fun applySoftMask(
        kind: SoftMask.Kind,
        maskBBox: KiteRectangle, maskCtm: KiteMatrix,
        transfer: KiteMaskTransfer?,
        render: () -> Unit,
        renderMask: (KiteCanvas) -> Unit,
    ) {
        // Outside the mask's box the mask is its backdrop's value, and the renderer passes the
        // page box when that is not 0 (ISO 32000-1, 11.6.5.2, #384), so both layers stop at the box (#824).
        val bounds = layerBounds(maskBBox, maskCtm)
        val mask = maskFor(kind, transfer, bounds, maskBBox, maskCtm, renderMask)
        // ISO 32000-1, 11.6.4.3 and 11.3.5: the mask scales the shape of each paint, which still
        // blends with the real backdrop in its own mode. Where the canvas can read the page under
        // the mask, the content paints over a copy of it, and the mask mixes it in:
        // backdrop x (1 - m) + content x m, a DstOut of the page by the mask and the masked
        // content added with Plus (#764). Elsewhere the content layer starts transparent, where a
        // blend mode sees no backdrop.
        val backdrop = readBackdrop(maskBBox, maskCtm)
        if (backdrop != null) {
            try {
                mask(AndroidBlendMode.DST_OUT)
                canvas.saveLayer(bounds, Paint().apply { blendMode = AndroidBlendMode.PLUS })
                openLayers++
                layers++
                groups.addLast(Group(layered = false, knockout = false))
                try {
                    canvas.drawBitmap(backdrop.bitmap, backdrop.x.toFloat(), backdrop.y.toFloat(), Paint().apply { blendMode = AndroidBlendMode.SRC })
                    render()
                    mask(AndroidBlendMode.DST_IN)
                } finally {
                    groups.removeLastOrNull()
                    canvas.restore()
                    openLayers--
                    layers--
                }
            } finally {
                backdrop.bitmap.recycle()
            }
            return
        }
        canvas.saveLayer(bounds, Paint())
        openLayers++
        layers++
        // The content and the mask composite as usual, also inside a knockout group.
        groups.addLast(Group(layered = false, knockout = false))
        try {
            render()
            mask(AndroidBlendMode.DST_IN)
        } finally {
            groups.removeLastOrNull()
            canvas.restore()
            openLayers--
            layers--
        }
    }

    /** The device pixels of a box, read from [target], and where they go. */
    private class Backdrop(val bitmap: android.graphics.Bitmap, val x: Int, val y: Int)

    /** The bitmap that the canvas [on] of a raster step paints into at full size, whose first pixel is ([x], [y]). */
    private class StepBitmap(val on: AndroidCanvas, val bitmap: android.graphics.Bitmap, val x: Int, val y: Int)

    /** The bitmap of the raster step whose content paints now (#1340). */
    private var stepBitmap: StepBitmap? = null

    /**
     * The pixels of [target] or of the raster step's bitmap under [box] under [ctm], cut to the
     * clip, or null where the canvas cannot read the backdrop of a paint: on a canvas without a
     * target, inside a layer, whose pixels Android keeps to itself, in a step at a lower
     * resolution, and in a knockout group, where a paint's backdrop is the group's own (ISO
     * 32000-1, 11.4.6).
     */
    private fun readBackdrop(box: KiteRectangle, ctm: KiteMatrix): Backdrop? {
        if (layers > 0 || knockingOut) return null
        val step = stepBitmap?.takeIf { it.on === canvas }
        val bitmap = step?.bitmap ?: target?.takeIf { canvas === hostCanvas } ?: return null
        val x = step?.x ?: 0
        val y = step?.y ?: 0
        val r = layerBounds(box, ctm) ?: return null
        val clip = android.graphics.Rect()
        if (!canvas.getClipBounds(clip)) return null
        val left = maxOf(kotlin.math.floor(r.left).toInt(), clip.left, x)
        val top = maxOf(kotlin.math.floor(r.top).toInt(), clip.top, y)
        val right = minOf(kotlin.math.ceil(r.right).toInt(), clip.right, x + bitmap.width)
        val bottom = minOf(kotlin.math.ceil(r.bottom).toInt(), clip.bottom, y + bitmap.height)
        if (right <= left || bottom <= top || (right - left).toDouble() * (bottom - top) > STEP_MAX_PIXELS) return null
        // A copy, which the canvas recycles: createBitmap may hand back its source when the box is all of it.
        val copy = android.graphics.Bitmap.createBitmap(bitmap, left - x, top - y, right - left, bottom - top)
            .let { if (it === bitmap) bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else it }
        return Backdrop(copy, left, top)
    }

    /** What a kept mask is kept by: everything that decides its pixels (#912). */
    private data class MaskKey(
        val renderMask: (KiteCanvas) -> Unit,
        val kind: SoftMask.Kind,
        val transfer: KiteMaskTransfer?,
        val box: KiteRectangle,
        val maskCtm: KiteMatrix,
        val canvas: AndroidCanvas,
        val matrix: List<Float>,
        val clipVersion: Int,
        val device: List<Int>,
    )

    /** The mask that two paints in a row used, rendered once in pixels at [keptX], [keptY], until the key or the page changes. */
    private var keptMask: android.graphics.Bitmap? = null
    private var keptKey: MaskKey? = null
    private var keptX = 0
    private var keptY = 0

    /** Whether [keptMask] holds the mask as alpha, or the mask group's pixels that the mask paint turns to alpha. */
    private var keptAsAlpha = false

    /** The key of the last masked paint, so the second paint under one mask knows to keep it. */
    private var lastMaskKey: MaskKey? = null

    /**
     * An id for each clip on the stack, so a mask kept under one clip is not taken for another.
     * Pushes and pops that balance, such as a mask group's own box, leave the same id on top.
     */
    private val clipIds = ArrayDeque<Int>()
    private var nextClipId = 0

    /** False renders the mask again for every paint, as before #912, so a test can compare. */
    internal var keepMasks: Boolean = true

    /** How many times this canvas rendered a mask group, which a test counts (#912). */
    internal var maskRenders: Int = 0

    private fun dropKeptMask() {
        keptMask?.recycle()
        keptMask = null
        keptKey = null
    }

    /**
     * How a masked paint applies its mask with a blend mode: from the kept bitmap when the same
     * mask, canvas, matrix and clip were kept, by rendering it once into a bitmap when the paint
     * before used the same, else as a layer of the mask group, as before (#912). The renderer
     * hands the same [renderMask] for every paint under one mask in one coordinate system. A
     * transfer that only a table gives keeps the layer, whose pixel gate works in the canvas's
     * own units.
     */
    private fun maskFor(
        kind: SoftMask.Kind, transfer: KiteMaskTransfer?, bounds: android.graphics.RectF?,
        box: KiteRectangle, maskCtm: KiteMatrix, renderMask: (KiteCanvas) -> Unit,
    ): (AndroidBlendMode) -> Unit {
        val layer: (AndroidBlendMode) -> Unit = { blend -> maskLayer(kind, transfer, bounds, blend, renderMask) }
        if (!keepMasks || bounds == null || (transfer != null && !transfer.isNearlyLinear)) return layer
        val toPixels = toOutputPixels()
        val fromPixels = Matrix()
        // A turn would resample the kept bitmap on the way back.
        if (!toPixels.rectStaysRect() || !toPixels.invert(fromPixels)) return layer
        val device = maskDeviceBox(bounds, toPixels) ?: return layer
        val values = FloatArray(9).also { toPixels.getValues(it) }
        val key = MaskKey(renderMask, kind, transfer, box, maskCtm, canvas, values.toList(), clipIds.lastOrNull() ?: 0, device.toList())
        if (keptKey != key && lastMaskKey == key) keepMask(key, device, toPixels, kind, transfer, bounds, renderMask)
        lastMaskKey = key
        val kept = keptMask?.takeIf { keptKey == key } ?: return layer
        val x = keptX.toFloat()
        val y = keptY.toFloat()
        val asAlpha = keptAsAlpha
        return { blend ->
            canvas.save()
            canvas.concat(fromPixels)
            canvas.drawBitmap(kept, x, y, if (asAlpha) Paint().apply { blendMode = blend } else maskPaint(kind, transfer, blend))
            canvas.restore()
        }
    }

    /** The pixels of [bounds] cut to the clip, under [toPixels], as left, top, right and bottom. */
    private fun maskDeviceBox(bounds: android.graphics.RectF, toPixels: Matrix): IntArray? {
        val clip = android.graphics.Rect()
        if (!canvas.getClipBounds(clip)) return null
        val r = android.graphics.RectF(bounds)
        if (!r.intersect(android.graphics.RectF(clip))) return null
        toPixels.mapRect(r)
        val left = kotlin.math.floor(r.left).toInt()
        val top = kotlin.math.floor(r.top).toInt()
        val right = kotlin.math.ceil(r.right).toInt()
        val bottom = kotlin.math.ceil(r.bottom).toInt()
        if (right <= left || bottom <= top || (right - left).toDouble() * (bottom - top) > STEP_MAX_PIXELS) return null
        return intArrayOf(left, top, right, bottom)
    }

    /**
     * Renders the mask group once into a bitmap of [device]. From API 35 the bitmap holds the
     * mask as alpha, through the layer [maskLayer] would make, and draws as it is. Below, it
     * holds the pixels that layer would hold and draws with the paint the layer composites with,
     * colour filter and all, so each mask value is the layer's to the bit: on API 29 a mask kept
     * as 8-bit alpha took a level off the page under the whole mask box each time a paint took
     * its share out and added it back, where the layer's own mask leaves the page as it was.
     * API 30 to 34 were not measured, so they keep the exact form.
     */
    private fun keepMask(
        key: MaskKey, device: IntArray, toPixels: Matrix, kind: SoftMask.Kind, transfer: KiteMaskTransfer?,
        bounds: android.graphics.RectF, renderMask: (KiteCanvas) -> Unit,
    ) {
        dropKeptMask()
        val bitmap = android.graphics.Bitmap.createBitmap(device[2] - device[0], device[3] - device[1], android.graphics.Bitmap.Config.ARGB_8888)
        val off = AndroidCanvas(bitmap)
        val asAlpha = Build.VERSION.SDK_INT >= KEPT_ALPHA_SDK
        // Unpainted parts of the group show the black backdrop, whose luminosity is zero.
        if (!asAlpha && kind.readsColor) off.drawColor(Color.BLACK)
        off.translate(-device[0].toFloat(), -device[1].toFloat())
        off.concat(toPixels)
        if (asAlpha) {
            AndroidNativeCanvas(off).maskLayer(kind, transfer, bounds, AndroidBlendMode.SRC_OVER, renderMask)
        } else {
            renderMask(AndroidNativeCanvas(off))
        }
        maskRenders++
        keptAsAlpha = asAlpha
        keptMask = bitmap
        keptKey = key
        keptX = device[0]
        keptY = device[1]
    }

    /** The paint a layer of the mask group composites with: [blend], and the colour matrix that turns the group into alpha. */
    private fun maskPaint(kind: SoftMask.Kind, transfer: KiteMaskTransfer?, blend: AndroidBlendMode): Paint = Paint().apply {
        blendMode = blend
        if (kind.readsColor || transfer != null) colorFilter = ColorMatrixColorFilter(maskToAlpha(kind, transfer))
    }

    /**
     * Paints the mask group in a layer that composites in [blend]: DstIn gates the content by the
     * mask, and DstOut takes the mask's share out of the page. A luminosity mask gates by the
     * group's brightness over an opaque black backdrop, so the layer's luminosity becomes its
     * alpha when it composites (ISO 32000-1, 11.6.5.2, #79). A [transfer] that a colour matrix
     * cannot give goes through the mask group's pixels (#445).
     */
    private fun maskLayer(
        kind: SoftMask.Kind, transfer: KiteMaskTransfer?, bounds: android.graphics.RectF?,
        blend: AndroidBlendMode, renderMask: (KiteCanvas) -> Unit,
    ) {
        if (blend != AndroidBlendMode.SRC_OVER) maskRenders++
        if (transfer != null && !transfer.isNearlyLinear) {
            // Android has no table colour filter, and the closest line would bend the mask.
            gateByMaskPixels(kind, transfer, bounds, blend, renderMask)
            return
        }
        canvas.saveLayer(bounds, maskPaint(kind, transfer, blend))
        openLayers++
        layers++
        try {
            // Unpainted parts of the group show the black backdrop, whose luminosity is zero.
            if (kind.readsColor) canvas.drawColor(Color.BLACK)
            renderMask(this)
        } finally {
            canvas.restore()
            openLayers--
            layers--
        }
    }

    /**
     * The raster step (#209, #308): its box is [region] under [ctm], which maps to this canvas's
     * pixels, cut to the clip. A render paints into a bitmap of the box. Only a canvas over a
     * known [target] bitmap reads a backdrop, and only outside every layer. Past
     * [STEP_MAX_PIXELS] the step works at a lower resolution, and then reads no backdrop.
     */
    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        val b = region.normalized()
        val xs = doubleArrayOf(ctm.transformX(b.left, b.bottom), ctm.transformX(b.right, b.bottom), ctm.transformX(b.left, b.top), ctm.transformX(b.right, b.top))
        val ys = doubleArrayOf(ctm.transformY(b.left, b.bottom), ctm.transformY(b.right, b.bottom), ctm.transformY(b.left, b.top), ctm.transformY(b.right, b.top))
        if (!xs.all { it.isFinite() } || !ys.all { it.isFinite() }) return false
        val clip = android.graphics.Rect()
        val clipped = canvas.getClipBounds(clip)
        if (!clipped) return true
        val left = maxOf(kotlin.math.floor(xs.min()), clip.left.toDouble())
        val top = maxOf(kotlin.math.floor(ys.min()), clip.top.toDouble())
        val right = minOf(kotlin.math.ceil(xs.max()), clip.right.toDouble())
        val bottom = minOf(kotlin.math.ceil(ys.max()), clip.bottom.toDouble())
        if (right <= left || bottom <= top) return true
        val pixels = (right - left) * (bottom - top)
        if (pixels > STEP_MAX_PIXELS * 16) return false
        val scale = if (pixels > STEP_MAX_PIXELS) kotlin.math.sqrt(STEP_MAX_PIXELS / pixels) else 1.0
        return step.run(AndroidRasterScope(left.toInt(), top.toInt(), (right - left).toInt(), (bottom - top).toInt(), scale, ctm))
    }

    /** One raster step over the box of [boxWidth] by [boxHeight] pixels from ([x], [y]), at [scale]. */
    private inner class AndroidRasterScope(
        private val x: Int, private val y: Int, private val boxWidth: Int, private val boxHeight: Int,
        private val scale: Double, ctm: KiteMatrix,
    ) : KiteRasterScope {
        private val host = canvas
        private val layered = layers > 0
        override val width = maxOf(1, kotlin.math.ceil(boxWidth * scale).toInt())
        override val height = maxOf(1, kotlin.math.ceil(boxHeight * scale).toInt())
        override val toPixels: KiteMatrix = KiteMatrix.scaling(scale, scale)
            .concat(KiteMatrix.translation(-x.toDouble(), -y.toDouble())).concat(ctm)

        override fun backdrop(): KiteRaster? {
            val bitmap = target ?: return null
            if (layered || scale != 1.0 || host !== hostCanvas || x < 0 || y < 0 || x + width > bitmap.width || y + height > bitmap.height) return null
            val argb = IntArray(width * height)
            bitmap.getPixels(argb, 0, width, x, y, width, height)
            return KiteRaster(width, height, argb)
        }

        override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster {
            if (initial != null) require(initial.width == width && initial.height == height) { "the initial raster has another size" }
            val bitmap = initial?.asPixelBuffer()?.toAndroidBitmap()
                ?: android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                val offscreen = AndroidCanvas(bitmap)
                offscreen.scale(scale.toFloat(), scale.toFloat())
                offscreen.translate(-x.toFloat(), -y.toFloat())
                val savedCanvas = canvas
                val savedOpen = openLayers
                val savedLayers = layers
                val savedGroups = groups.toList()
                val savedClipIds = clipIds.toList()
                val savedStep = stepBitmap
                try {
                    canvas = offscreen
                    stepBitmap = if (scale == 1.0) StepBitmap(offscreen, bitmap, x, y) else null
                    openLayers = 0
                    layers = 0
                    groups.clear()
                    content()
                } finally {
                    // The clips and layers the content left open end on the bitmap, so a group
                    // still open composites into it before its pixels are read (#893).
                    offscreen.restoreToCount(1)
                    canvas = savedCanvas
                    stepBitmap = savedStep
                    openLayers = savedOpen
                    layers = savedLayers
                    groups.clear()
                    groups.addAll(savedGroups)
                    clipIds.clear()
                    clipIds.addAll(savedClipIds)
                }
                val argb = IntArray(width * height)
                bitmap.getPixels(argb, 0, width, 0, 0, width, height)
                return KiteRaster(width, height, argb)
            } finally {
                bitmap.recycle()
            }
        }

        override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
            require(raster.width == width && raster.height == height) { "the raster has another size" }
            // The hand-off premultiplies the straight pixels on the way in, as Canvas wants.
            val bitmap = raster.asPixelBuffer().toAndroidBitmap()
            try {
                val paint = Paint().apply {
                    this.alpha = (alpha.coerceIn(0.0, 1.0) * 255).toInt()
                    isFilterBitmap = scale != 1.0
                    applyBlendMode(blendMode)
                }
                host.drawBitmap(bitmap, null, android.graphics.Rect(x, y, x + boxWidth, y + boxHeight), paint)
            } finally {
                bitmap.recycle()
            }
        }
    }

    /** The canvas this one was made with, which draws into [target] when there is one. */
    private val hostCanvas: AndroidCanvas = canvas

    /**
     * Gates the open layer by a soft mask whose [transfer] only a table gives: draws the mask
     * group into a bitmap of everything the clip leaves, turns its pixels into mask values through the
     * table (see [KiteMaskTransfer.toMaskAlpha]), and draws that bitmap in [blend], DstIn to keep
     * the layer only where the mask is, DstOut to take the mask's share out of the page. The
     * whole of it, because the mask outside its group is the value of the backdrop, cut to the
     * mask layer's [bounds], beyond which the mask draws nothing either way (#824). A large
     * area draws the mask at a lower resolution and scales it up.
     */
    private fun gateByMaskPixels(
        kind: SoftMask.Kind, transfer: KiteMaskTransfer, bounds: android.graphics.RectF?,
        blend: AndroidBlendMode, renderMask: (KiteCanvas) -> Unit,
    ) {
        val luminosity = kind.readsColor
        // What the clip leaves of this canvas, in its own units: the bitmap of a knockout element, of a
        // raster step or of a printed sheet does not start at (0, 0) or counts in other units (#1411).
        val area = android.graphics.Rect()
        if (!canvas.getClipBounds(area)) return
        val width = area.width()
        val height = area.height()
        if (width <= 0 || height <= 0) return
        val pixels = width.toDouble() * height
        val scale = if (pixels <= MASK_MAX_PIXELS) 1f else kotlin.math.sqrt(MASK_MAX_PIXELS / pixels).toFloat()
        val w = kotlin.math.ceil(width * scale).toInt()
        val h = kotlin.math.ceil(height * scale).toInt()
        val group = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val offscreen = AndroidCanvas(group)
            // Unpainted parts of a luminosity group show the black backdrop, whose luminosity is zero.
            if (luminosity) offscreen.drawColor(Color.BLACK)
            offscreen.scale(scale, scale)
            offscreen.translate(-area.left.toFloat(), -area.top.toFloat())
            renderMask(AndroidNativeCanvas(offscreen))
            val argb = IntArray(w * h)
            group.getPixels(argb, 0, w, 0, 0, w, h)
            transfer.toMaskAlpha(argb, kind)
            PixelBuffer.ofInts(argb, w, h, AlphaKind.Straight).toAndroidBitmap(reuse = group)
            canvas.save()
            if (bounds != null) canvas.clipRect(bounds)
            canvas.translate(area.left.toFloat(), area.top.toFloat())
            canvas.scale(1f / scale, 1f / scale)
            canvas.drawBitmap(group, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = blend })
            canvas.restore()
        } finally {
            group.recycle()
        }
    }

    /* ─── Helpers ─────────────────────────────────────────────────────────── */

    /**
     * The box of [bbox] under [ctm] in the canvas's local space, which a saved layer takes as its
     * bounds and Android cuts to the clip, or null, an unbounded layer, when it is not finite (#824).
     */
    private fun layerBounds(bbox: KiteRectangle, ctm: KiteMatrix): android.graphics.RectF? {
        val b = bbox.normalized()
        val xs = doubleArrayOf(ctm.transformX(b.left, b.bottom), ctm.transformX(b.right, b.bottom), ctm.transformX(b.left, b.top), ctm.transformX(b.right, b.top))
        val ys = doubleArrayOf(ctm.transformY(b.left, b.bottom), ctm.transformY(b.right, b.bottom), ctm.transformY(b.left, b.top), ctm.transformY(b.right, b.top))
        if (!(xs + ys).all { it.isFinite() && kotlin.math.abs(it) < 1e9 }) return null
        return android.graphics.RectF(xs.min().toFloat(), ys.min().toFloat(), xs.max().toFloat(), ys.max().toFloat())
    }

    /**
     * One path that fills, strokes, glyphs and shadings reuse, since a draw copies the path it
     * paints. A clip builds its own (#130). A glyph maps its outline's kept path into it (#911).
     */
    private val scratchPath = Path()

    /** [src] under [ctm], rewound into [into] or in a new path. */
    private fun toAndroidPath(src: KitePath, ctm: KiteMatrix, into: Path? = null): Path {
        val out = into?.apply { rewind() } ?: Path()
        for (seg in src.segments) {
            when (seg) {
                is KitePath.Segment.MoveTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    out.moveTo(x.toFloat(), y.toFloat())
                }
                is KitePath.Segment.LineTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    out.lineTo(x.toFloat(), y.toFloat())
                }
                is KitePath.Segment.CurveTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    val x3 = ctm.transformX(seg.x3, seg.y3)
                    val y3 = ctm.transformY(seg.x3, seg.y3)
                    out.cubicTo(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), x3.toFloat(), y3.toFloat())
                }
                is KitePath.Segment.QuadTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    out.quadTo(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
                }
                KitePath.Segment.Close -> out.close()
            }
        }
        return out
    }

    private fun pdfMatrixToAndroid(m: KiteMatrix): Matrix = Matrix().apply {
        setValues(
            floatArrayOf(
                m.a.toFloat(), m.c.toFloat(), m.e.toFloat(),
                m.b.toFloat(), m.d.toFloat(), m.f.toFloat(),
                0f, 0f, 1f,
            ),
        )
    }

    private fun RgbColor.toArgb(alpha: Double): Int = Color.argb(
        (alpha.coerceIn(0.0, 1.0) * 255).toInt(),
        (r.coerceIn(0.0, 1.0) * 255).toInt(),
        (g.coerceIn(0.0, 1.0) * 255).toInt(),
        (b.coerceIn(0.0, 1.0) * 255).toInt(),
    )

    private fun Paint.applyBlendMode(mode: KiteBlendMode) {
        // API 29+: minSdk for :kitepdf-native is 29, so this is unconditional.
        blendMode = when (mode) {
            KiteBlendMode.Normal -> AndroidBlendMode.SRC_OVER
            KiteBlendMode.Multiply -> AndroidBlendMode.MULTIPLY
            KiteBlendMode.Screen -> AndroidBlendMode.SCREEN
            KiteBlendMode.Overlay -> AndroidBlendMode.OVERLAY
            KiteBlendMode.Darken -> AndroidBlendMode.DARKEN
            KiteBlendMode.Lighten -> AndroidBlendMode.LIGHTEN
            KiteBlendMode.ColorDodge -> AndroidBlendMode.COLOR_DODGE
            KiteBlendMode.ColorBurn -> AndroidBlendMode.COLOR_BURN
            KiteBlendMode.HardLight -> AndroidBlendMode.HARD_LIGHT
            KiteBlendMode.SoftLight -> AndroidBlendMode.SOFT_LIGHT
            KiteBlendMode.Difference -> AndroidBlendMode.DIFFERENCE
            KiteBlendMode.Exclusion -> AndroidBlendMode.EXCLUSION
            KiteBlendMode.Hue -> AndroidBlendMode.HUE
            KiteBlendMode.Saturation -> AndroidBlendMode.SATURATION
            KiteBlendMode.Color -> AndroidBlendMode.COLOR
            KiteBlendMode.Luminosity -> AndroidBlendMode.LUMINOSITY
            KiteBlendMode.Plus -> AndroidBlendMode.PLUS
        }
    }
}

/** The most pixels the bitmap of a mask group has when the canvas gates by pixels: 4 MB of them. */
private const val MASK_MAX_PIXELS = 1_048_576.0

/** The most pixels a radial shading between two circles draws below API 31: 4 MB of them, scaled up past it. */
private const val TWO_CIRCLE_MAX_PIXELS = 1_048_576.0

/** The glyph outlines an [AndroidNativeCanvas] keeps as paths, the count AWT keeps glyph rasters for (#911). */
private const val GLYPH_PATHS = 4096

/** The first API level on which a mask kept as alpha was measured to draw what the mask group's layer draws (#912). */
private const val KEPT_ALPHA_SDK = 35

/** The most pixels a raster step works on before it drops to a lower resolution: 16 MB of them. */
private const val STEP_MAX_PIXELS = 4_194_304.0

/**
 * A colour matrix that turns the mask layer into alpha: the luminosity with the weights of [kind]
 * when it reads colour, or else the alpha itself. A matrix can only scale and offset, so
 * [transfer] applies as the straight line closest to its table, which the canvas uses only when
 * that line is within a level of the table. The offset is in levels from 0 to 255.
 */
private fun maskToAlpha(kind: SoftMask.Kind, transfer: KiteMaskTransfer?): FloatArray {
    val slope = (transfer?.slope ?: 1.0).toFloat()
    val offset = ((transfer?.offset ?: 0.0) * 255).toFloat()
    return if (kind.readsColor) {
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            kind.red.toFloat() * slope, kind.green.toFloat() * slope, kind.blue.toFloat() * slope, 0f, offset,
        )
    } else {
        floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, slope, offset,
        )
    }
}
