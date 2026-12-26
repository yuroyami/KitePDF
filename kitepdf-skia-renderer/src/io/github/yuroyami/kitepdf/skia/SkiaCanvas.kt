package io.github.yuroyami.kitepdf.skia

import io.github.yuroyami.kitepdf.core.render.paintComplexShading
import io.github.yuroyami.kitepdf.core.render.paintSeparateCircles
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.standardFaceGlyphs
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.HostTextPart
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteBitmapCache
import io.github.yuroyami.kitepdf.core.render.KiteImageSampling
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.KiteRasterScope
import io.github.yuroyami.kitepdf.core.render.KiteRasterStep
import io.github.yuroyami.kitepdf.core.render.KiteShading
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.SoftMask
import io.github.yuroyami.kitepdf.core.render.gridFitImage
import io.github.yuroyami.kitepdf.core.render.hostTextParts
import io.github.yuroyami.kitepdf.core.render.imageSampling
import io.github.yuroyami.kitepdf.core.render.sampleStops
import io.github.yuroyami.kitepdf.core.render.pdfStrokePen
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import io.github.yuroyami.kitepdf.core.render.toSampledRgbaBytes
import io.github.yuroyami.kitepdf.core.text.Bidi
import org.jetbrains.skia.BlendMode as SkiaBlendMode
import org.jetbrains.skia.Canvas as SkCanvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Typeface
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PathEffect
import org.jetbrains.skia.Path as SkPath
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathFillMode
import org.jetbrains.skia.PathVerb
import org.jetbrains.skia.Shader
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.impl.Managed
import org.jetbrains.skia.TextBlobBuilder
import org.jetbrains.skia.Point
import org.jetbrains.skia.shaper.FontRun
import org.jetbrains.skia.shaper.HbIcuScriptRunIterator
import org.jetbrains.skia.shaper.RunHandler
import org.jetbrains.skia.shaper.RunInfo
import org.jetbrains.skia.shaper.Shaper
import org.jetbrains.skia.shaper.ShapingOptions
import org.jetbrains.skia.shaper.TrivialBidiRunIterator
import org.jetbrains.skia.shaper.TrivialLanguageRunIterator
import org.jetbrains.skia.Gradient
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode

/**
 * [KiteCanvas] backed by a raw [org.jetbrains.skia.Canvas] (Skiko).
 *
 * Same rendering engine Compose Multiplatform rides on for JVM Desktop and
 * iOS, minus the Compose runtime. Pure-Skia means this adapter is the
 * right choice for:
 *
 *  - **Server-side rasterization**: PDF → PNG, headless thumbnail
 *    generation, CI pipelines.
 *  - **CLI tools**: anything that needs pixels without adding
 *    androidx.compose.runtime.
 *  - **Smaller dependency footprint**: Skiko alone is significantly less
 *    than Compose Multiplatform.
 *
 * Pair with [PdfPageRasterizer] for the common "give me a `ByteArray` of a
 * page's PNG" use case.
 */
public class SkiaCanvas(canvas: SkCanvas) : KiteCanvas {

    /** The canvas that paints go to: the host's, or the surface of a raster step's render. */
    private var canvas: SkCanvas = canvas

    /**
     * True when the host has a face of a spec's family, else the text draws from the bundled
     * standard faces (#593). A test can take the faces away, as a browser has none.
     */
    internal var hostFace: (FontSpec, FontStyle) -> Boolean = SkiaSystemFonts::hasFace

    /**
     * The native objects that the draw in progress made: its paints, path effects, fonts, text
     * blobs, shaders and colour filters. They close when the outermost draw returns, so none
     * waits for Skiko's cleaner (#881). A Skia paint or blob holds its own reference to what it
     * uses, so the order of the closes does not matter.
     */
    private val made = ArrayList<Managed>()
    private var drawDepth = 0

    private fun <M : Managed> M.owned(): M { made += this; return this }

    /** [block] with this object, which closes when it returns. */
    private inline fun <M : Managed, R> M.closing(block: (M) -> R): R {
        try {
            return block(this)
        } finally {
            close()
        }
    }

    private inline fun <R> drawing(block: () -> R): R {
        drawDepth++
        try {
            return block()
        } finally {
            if (--drawDepth == 0) {
                for (m in made) if (!m.isClosed) m.close()
                made.clear()
            }
        }
    }

    /** Count of open transparency groups + soft-mask layers, for endPage cleanup. */
    private var openLayers = 0

    /** The open layers of groups and soft masks alone. Skia reads back only the canvas under every layer. */
    private var layers = 0

    /** The device box of the page, and of each clip on it, since Skia does not tell the bounds of its clip. */
    private var pageBounds: DoubleArray? = null
    private val clipBounds = ArrayDeque<DoubleArray>()

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {
        dropKeptMask()
        lastMaskKey = null
        // The caller is responsible for sizing the surface; we don't clear.
        openLayers = 0
        layers = 0
        groups.clear()
        clipBounds.clear()
        val page = KitePath.Builder().apply { rectangle(0.0, 0.0, widthPt, heightPt) }.build()
        pageBounds = deviceBoxOf(page, deviceCtm)
    }

    /** The canvas's own matrix, which comes before every matrix a paint gives. */
    private fun localMatrix(): KiteMatrix {
        val m = canvas.localToDeviceAsMatrix33.mat
        return KiteMatrix(m[0].toDouble(), m[3].toDouble(), m[1].toDouble(), m[4].toDouble(), m[2].toDouble(), m[5].toDouble())
    }

    /** The device box of [path] under [ctm], as left, top, right and bottom, or null when it is not finite or empty. */
    private fun deviceBoxOf(path: KitePath, ctm: KiteMatrix): DoubleArray? {
        val m = localMatrix().concat(ctm)
        var left = Double.MAX_VALUE; var top = Double.MAX_VALUE; var right = -Double.MAX_VALUE; var bottom = -Double.MAX_VALUE
        fun add(px: Double, py: Double) {
            val dx = m.transformX(px, py); val dy = m.transformY(px, py)
            left = minOf(left, dx); right = maxOf(right, dx); top = minOf(top, dy); bottom = maxOf(bottom, dy)
        }
        for (seg in path.segments) when (seg) {
            is KitePath.Segment.MoveTo -> add(seg.x, seg.y)
            is KitePath.Segment.LineTo -> add(seg.x, seg.y)
            is KitePath.Segment.CurveTo -> { add(seg.x1, seg.y1); add(seg.x2, seg.y2); add(seg.x3, seg.y3) }
            is KitePath.Segment.QuadTo -> { add(seg.x1, seg.y1); add(seg.x2, seg.y2) }
            KitePath.Segment.Close -> {}
        }
        if (!(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) || right < left) return null
        return doubleArrayOf(left, top, right, bottom)
    }

    override fun endPage() {
        dropKeptMask()
        lastMaskKey = null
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
        drawing {
            val sk = toSkPath(path, ctm).apply {
                fillMode = if (evenOdd) PathFillMode.EVEN_ODD else PathFillMode.WINDING
            }
            val paint = Paint().owned().apply {
                this.color = color.toArgb(alpha)
                this.mode = PaintMode.FILL
                this.isAntiAlias = true
                this.blendMode = paintBlend(blendMode)
            }
            canvas.drawPath(sk, paint)
            sk.close()
        }
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double,
        alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double,
        lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        drawing {
            val pen = pdfStrokePen(ctm, lineWidth)
            val sk = toSkPath(path, pen.pathMatrix)
            val paint = Paint().owned().apply {
                this.color = color.toArgb(alpha)
                this.mode = PaintMode.STROKE
                this.strokeWidth = pen.width.toFloat()
                this.isAntiAlias = true
                this.blendMode = paintBlend(blendMode)
                this.strokeCap = when (lineCap) {
                    1 -> org.jetbrains.skia.PaintStrokeCap.ROUND
                    2 -> org.jetbrains.skia.PaintStrokeCap.SQUARE
                    else -> org.jetbrains.skia.PaintStrokeCap.BUTT
                }
                this.strokeJoin = when (lineJoin) {
                    1 -> org.jetbrains.skia.PaintStrokeJoin.ROUND
                    2 -> org.jetbrains.skia.PaintStrokeJoin.BEVEL
                    else -> org.jetbrains.skia.PaintStrokeJoin.MITER
                }
                this.strokeMiter = miterLimit.toFloat().coerceAtLeast(1f)
                // Dashed strokes: dash lengths are in user units, so scale them the
                // same way as the line width. Skia needs an even-length, positive
                // interval array.
                dashArray?.let { da ->
                    val scaled = da.map { (it * pen.dashScale).toFloat().coerceAtLeast(0f) }
                    val intervals = if (scaled.size % 2 == 0) scaled else scaled + scaled
                    if (intervals.isNotEmpty() && intervals.sum() > 0f) {
                        this.pathEffect = PathEffect.makeDash(intervals.toFloatArray(), (dashPhase * pen.dashScale).toFloat()).owned()
                    }
                }
            }
            val m = pen.strokeMatrix
            if (m == null) {
                canvas.drawPath(sk, paint)
            } else {
                // Skia strokes in local space under the matrix, which draws the elliptical pen.
                canvas.save()
                try {
                    canvas.concat(pdfMatrixToSkia(m))
                    canvas.drawPath(sk, paint)
                } finally {
                    canvas.restore()
                }
            }
            sk.close()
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
        drawing {
            if (glyphs.isEmpty()) return
            if (!hasOutlines) {
                // A family the host has no face of draws from the bundled face the layout measured
                // it with. Another face at those advances drew with uneven gaps (#593).
                val bundled = if (hostFace(fontSpec, styleOf(fontSpec))) null else standardFaceGlyphs(glyphs, fontSpec)
                if (bundled != null) {
                    drawGlyphs(bundled, fontSize, 1000, true, fontSpec, textToDevice, color, alpha, blendMode)
                } else {
                    drawTextViaSystemFont(glyphs, fontSize, fontSpec, textToDevice, color, alpha, blendMode)
                }
                return
            }

            val unitScale = fontSize / unitsPerEm  // glyph outlines: font units → text space
            val advanceScale = fontSize / 1000.0   // advances are 1/1000 em, not font units
            val argb = color.toArgb(alpha)
            val paint = Paint().owned().apply {
                this.color = argb
                mode = PaintMode.FILL
                isAntiAlias = true
                this.blendMode = paintBlend(blendMode)
            }
            // On a canvas that draws in whole device pixels, glyphs land on MuPDF's subpixel grid,
            // as on AWT, and their pixels come from the mask cache (#911). The host may have shifted
            // the canvas by whole pixels, which the masks are drawn at.
            val host = canvas.localToDeviceAsMatrix33.mat
            val onPixels = host[0] == 1f && host[1] == 0f && host[3] == 0f && host[4] == 1f && host[6] == 0f && host[7] == 0f &&
                host[2] == kotlin.math.floor(host[2]) && host[5] == kotlin.math.floor(host[5])
            val cache = glyphMasksEnabled && onPixels && blendMode == KiteBlendMode.Normal && !knockingOut
            var penX = 0.0
            for (glyph in glyphs) {
                val outline = glyph.outline
                if (outline != null && !outline.isEmpty()) {
                    val exact = textToDevice
                        .concat(KiteMatrix.translation(penX + glyph.xOffset * unitScale, glyph.yOffset * unitScale))
                        .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))
                    val glyphMatrix = if (onPixels) snapGlyph(exact, unitsPerEm, host[2].toDouble(), host[5].toDouble()) else exact
                    if (!cache || !drawCachedGlyph(outline, glyphMatrix, unitsPerEm, host[2].toDouble(), host[5].toDouble(), paint)) {
                        // The outline's native path, in font units, made once and drawn under the glyph's matrix.
                        canvas.save()
                        canvas.concat(pdfMatrixToSkia(glyphMatrix))
                        canvas.drawPath(glyphPath(outline), paint)
                        canvas.restore()
                    }
                }
                penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust
            }
        }
    }

    /**
     * System-font fallback for fonts without embedded outlines (Standard-14
     * Helvetica/Times/Courier etc). Decode to text, pick a host typeface by
     * family, and draw the run with the text matrix's scale/rotation applied
     * (baseline at the matrix origin). Each glyph starts where the document's
     * own advances put it, as on AWT.
     */
    private fun drawTextViaSystemFont(
        glyphs: List<TextGlyph>, fontSize: Double, fontSpec: FontSpec,
        textMatrix: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
    ) {
        if (glyphs.all { it.text.isEmpty() }) return
        val sy = kotlin.math.sqrt(textMatrix.c * textMatrix.c + textMatrix.d * textMatrix.d)
        val renderedSize = (fontSize * sy).toFloat()
        if (renderedSize <= 0f) return

        val argb = color.toArgb(alpha)
        val paint = Paint().owned().apply {
            this.color = argb
            mode = PaintMode.FILL
            isAntiAlias = true
            this.blendMode = paintBlend(blendMode)
        }
        // A null typeface would draw nothing at all, silently, so skip the run
        // instead and leave the warning trail a blank page never gives.
        val typeface = systemTypeface(fontSpec) ?: return
        val skFont = Font(typeface, renderedSize).owned()
        val advanceScale = renderedSize / 1000.0
        canvas.save()
        try {
            // The face draws at the device size of the em, and the rest of the whole text matrix, shear and
            // reflection included, maps its y-down space onto the y-up text space (ISO 32000-1, 9.4.4; #848).
            canvas.concat(
                org.jetbrains.skia.Matrix33(
                    (textMatrix.a / sy).toFloat(), (-textMatrix.c / sy).toFloat(), textMatrix.e.toFloat(),
                    (textMatrix.b / sy).toFloat(), (-textMatrix.d / sy).toFloat(), textMatrix.f.toFloat(),
                    0f, 0f, 1f,
                ),
            )
            // renderedSize already carries sy, so the text-space adjustment needs it too.
            for (part in hostTextParts(glyphs, advanceScale, sy)) {
                if (part.shaped) {
                    drawShapedPart(part, skFont, paint, fontSpec)
                    continue
                }
                val run = placedRun(part.glyphs, skFont, advanceScale, sy, fontSpec)?.owned() ?: continue
                canvas.drawTextBlob(run, part.x.toFloat(), 0f, paint)
            }
        } finally {
            canvas.restore()
        }
    }

    /**
     * [part] as one line that Skia's shaper shapes, so Arabic letters join (#588), in [font] or,
     * for the characters it lacks, a host face that has them, fitted to the width the document
     * gives its glyphs. The part's direction, script and language go to the shaper as runs of
     * their own: shaping a line with Skia's own bidi and font fallback costs some 4 ms a word.
     */
    private fun drawShapedPart(part: HostTextPart, font: Font, paint: Paint, spec: FontSpec) {
        val text = (if (part.rightToLeft) part.glyphs.asReversed() else part.glyphs).joinToString("") { it.text }
        val shaper = shaper ?: Shaper.makeShapeThenWrap().also { shaper = it }
        val handler = BlobRunHandler()
        val scripts = HbIcuScriptRunIterator(text)
        try {
            shaper.shape(
                text, fontRuns(text, font, spec).iterator(), TrivialBidiRunIterator(text, if (part.rightToLeft) 1 else 0),
                scripts, TrivialLanguageRunIterator(text, spec.language ?: ""), ShapingOptions.DEFAULT,
                Float.POSITIVE_INFINITY, handler,
            )
        } finally {
            scripts.close()
        }
        val blob = handler.builder.owned().build()?.owned() ?: return
        canvas.save()
        try {
            canvas.translate(part.x.toFloat(), 0f)
            if (handler.width > 0f && part.width > 0.0) canvas.scale((part.width / handler.width).toFloat(), 1f)
            canvas.drawTextBlob(blob, 0f, 0f, paint)
        } finally {
            canvas.restore()
        }
    }

    /** The shaper of [drawShapedPart], made when this canvas first shapes text. */
    private var shaper: Shaper? = null

    /**
     * [text] cut into runs by the face that draws them: the face of the run before where it has
     * the character, else [font], else a host face that has it (#587). A format character, such
     * as a joiner, stays in the run before, since the shaper draws it as nothing.
     */
    private fun fontRuns(text: String, font: Font, spec: FontSpec): List<FontRun> {
        val style = font.typeface?.fontStyle ?: FontStyle.NORMAL
        val runs = ArrayList<FontRun>()
        var current = font
        var i = 0
        while (i < text.length) {
            val pair = text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
            val cp = if (pair) 0x10000 + ((text[i].code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00) else text[i].code
            val face = when {
                current.getUTF32Glyph(cp) != 0.toShort() || Bidi.classify(cp) == Bidi.BN -> current
                font.getUTF32Glyph(cp) != 0.toShort() -> font
                else -> SkiaSystemFonts.fallback(spec, style, cp)?.let { Font(it, font.size).owned() } ?: current
            }
            if (face !== current) {
                if (i > 0) runs += FontRun(i, current)
                current = face
            }
            i += if (pair) 2 else 1
        }
        runs += FontRun(text.length, current)
        return runs
    }

    /** What Skia's shaper places on a line, as a text blob, and the line's [width]. */
    private class BlobRunHandler : RunHandler {
        val builder = TextBlobBuilder()
        var width = 0f
            private set

        override fun beginLine() {}
        override fun runInfo(info: RunInfo?) {}
        override fun commitRunInfo() {}
        override fun runOffset(info: RunInfo?): Point = Point(width, 0f)
        override fun commitRun(info: RunInfo?, glyphs: ShortArray?, positions: Array<Point?>?, clusters: IntArray?) {
            if (info == null) return
            if (glyphs != null && positions != null && glyphs.isNotEmpty()) {
                builder.appendRunPos(info.font, glyphs, Array(positions.size) { positions[it] ?: Point(0f, 0f) })
            }
            width += info.advanceX
        }
        override fun commitLine() {}
    }

    /**
     * The characters of [glyphs] in [font], each glyph placed where the document's own
     * advances put it (ISO 32000-1, 9.4.4), character and word spacing included (#121).
     * The characters of one glyph, such as a ligature, keep the host face's spacing. A
     * character that [font] lacks draws in a host face that has it (#472, #587).
     */
    private fun placedRun(
        glyphs: List<TextGlyph>, font: Font, advanceScale: Double, adjustScale: Double, spec: FontSpec,
    ): TextBlob? {
        val capacity = glyphs.sumOf { it.text.length }
        if (capacity == 0) return null
        val codePoints = IntArray(capacity)
        // The pen position of the glyph a character starts, or NaN for a later character of the same glyph.
        val origins = DoubleArray(capacity)
        var n = 0
        var penX = 0.0
        for (glyph in glyphs) {
            val t = glyph.text
            var i = 0
            while (i < t.length) {
                val pair = t[i].isHighSurrogate() && i + 1 < t.length && t[i + 1].isLowSurrogate()
                codePoints[n] = if (pair) 0x10000 + ((t[i].code - 0xD800) shl 10) + (t[i + 1].code - 0xDC00) else t[i].code
                origins[n] = if (i == 0) penX else Double.NaN
                n++
                i += if (pair) 2 else 1
            }
            penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust * adjustScale
        }
        val ids = font.getUTF32Glyphs(codePoints.copyOf(n))
        val widths = font.getWidths(ids)
        val fonts = fallbackFonts(font, codePoints, ids, widths, spec)
        val xs = FloatArray(n)
        var x = 0.0
        for (k in 0 until n) {
            x = if (origins[k].isNaN()) x + widths[k - 1] else origins[k]
            xs[k] = x.toFloat()
        }
        if (fonts == null) return TextBlob.makeFromPosH(ids, xs, 0f, font)
        val builder = TextBlobBuilder().owned()
        var start = 0
        for (k in 1..n) {
            if (k < n && fonts[k] === fonts[start]) continue
            builder.appendRunPosH(fonts[start], ids.copyOfRange(start, k), xs.copyOfRange(start, k), 0f)
            start = k
        }
        return builder.build()
    }

    /**
     * The font of each of the [ids] of [codePoints], or null when [font] draws them all. A
     * character that [font] has no glyph for takes a host face that has one, of [spec]'s
     * language when there is one, and its entries of [ids] and [widths] change to that face's.
     */
    private fun fallbackFonts(font: Font, codePoints: IntArray, ids: ShortArray, widths: FloatArray, spec: FontSpec): Array<Font>? {
        if (ids.none { it == 0.toShort() }) return null
        val style = font.typeface?.fontStyle ?: FontStyle.NORMAL
        val faces = HashMap<Int, Font?>()
        return Array(ids.size) { k ->
            if (ids[k] != 0.toShort()) return@Array font
            val fallback = faces.getOrPut(codePoints[k]) {
                SkiaSystemFonts.fallback(spec, style, codePoints[k])?.let { Font(it, font.size).owned() }
            } ?: return@Array font
            val id = fallback.getUTF32Glyphs(intArrayOf(codePoints[k]))[0]
            if (id == 0.toShort()) return@Array font
            ids[k] = id
            widths[k] = fallback.getWidths(shortArrayOf(id))[0]
            fallback
        }
    }

    /**
     * The outline of [text] in the host typeface [drawGlyphs] draws a font without
     * embedded outlines in, at 1000 units per em with y up (#85).
     */
    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? {
        return drawing {
            val typeface = systemTypeface(fontSpec) ?: return null
            val font = Font(typeface, 1000f).owned()
            val codePoints = text.codePointArray()
            val ids = font.getUTF32Glyphs(codePoints)
            val advances = font.getWidths(ids)
            val fonts = fallbackFonts(font, codePoints, ids, advances, fontSpec)
            val b = KitePath.Builder()
            var penX = 0.0
            for (k in ids.indices) {
                (fonts?.get(k) ?: font).getPath(ids[k])?.let { appendFlipped(b, it, penX) }
                penX += advances[k]
            }
            return b.build()
        }
    }

    /** The Unicode code points of this string, a surrogate pair read as one. */
    private fun String.codePointArray(): IntArray {
        val out = IntArray(length)
        var n = 0
        var i = 0
        while (i < length) {
            val pair = this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()
            out[n++] = if (pair) 0x10000 + ((this[i].code - 0xD800) shl 10) + (this[i + 1].code - 0xDC00) else this[i].code
            i += if (pair) 2 else 1
        }
        return out.copyOf(n)
    }

    /** Appends a Skia glyph path, whose y runs down, moved right by [dx] and with y up. */
    private fun appendFlipped(b: KitePath.Builder, path: SkPath, dx: Double) {
        fun x(p: org.jetbrains.skia.Point?) = dx + (p?.x ?: 0f)
        fun y(p: org.jetbrains.skia.Point?) = -(p?.y ?: 0f).toDouble()
        for (seg in path) {
            if (seg == null) continue
            when (seg.verb) {
                PathVerb.MOVE -> b.moveTo(x(seg.p0), y(seg.p0))
                PathVerb.LINE -> b.lineTo(x(seg.p1), y(seg.p1))
                // Glyph paths hold no conics; one would draw as its quadratic hull.
                PathVerb.QUAD, PathVerb.CONIC -> b.quadTo(x(seg.p1), y(seg.p1), x(seg.p2), y(seg.p2))
                PathVerb.CUBIC -> b.curveTo(x(seg.p1), y(seg.p1), x(seg.p2), y(seg.p2), x(seg.p3), y(seg.p3))
                PathVerb.CLOSE -> b.close()
                PathVerb.DONE -> {}
            }
        }
    }

    private fun systemTypeface(spec: FontSpec): Typeface? = SkiaSystemFonts.resolve(spec, styleOf(spec))

    private fun styleOf(spec: FontSpec): FontStyle = when {
        spec.bold && spec.italic -> FontStyle.BOLD_ITALIC
        spec.bold -> FontStyle.BOLD
        spec.italic -> FontStyle.ITALIC
        else -> FontStyle.NORMAL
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
            elementBlend = SkiaBlendMode.DST_OUT
            paint(1.0, KiteBlendMode.Normal)
            elementBlend = SkiaBlendMode.SRC_OVER
            paint(alpha, KiteBlendMode.Normal)
        } finally {
            elementBlend = null
        }
    }

    /** How the element that [asElement] paints now composites in a knockout group, null outside one. */
    private var elementBlend: SkiaBlendMode? = null

    private fun paintShading(
        shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        drawing {
            if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
            if (shading is KiteShading.Radial && paintSeparateCircles(shading, ctm, clipPath, alpha, blendMode)) return
            val stops = shading.sampleStops() ?: return

            // PDF /Extend [start end] controls whether the shading keeps painting
            // past t<0 (start) and t>1 (end) with the terminal colours. Skia's
            // gradient tile mode is a single flag covering both ends:
            //   CLAMP → both ends extend with the terminal colour (t outside [0,1]).
            //   DECAL → nothing is painted outside [0,1] (transparent).
            // We can express both-extend and neither-extend exactly. A one-sided
            // extend can't be captured by a single tile mode, so we approximate:
            // give the extending side its colour by adding a transparent stop just
            // past the non-extending end (so that end fades out) and keep CLAMP.
            // CLAMP then holds the extending end's colour and the injected
            // transparent stop suppresses the other end.
            val (extendStart, extendEnd) = when (shading) {
                is KiteShading.Axial -> shading.extendStart to shading.extendEnd
                is KiteShading.Radial -> shading.extendStart to shading.extendEnd
                is KiteShading.Unsupported -> return
                else -> return // complex shading types already handled by paintComplexShading
            }

            val offsets = ArrayList<Float>(stops.offsets.size + 2)
            val colors = ArrayList<Color4f>(stops.colors.size + 2)
            val tileMode: FilterTileMode = if (!extendStart && !extendEnd) {
                FilterTileMode.DECAL
            } else {
                FilterTileMode.CLAMP
            }
            // For a one-sided extend under CLAMP, inject a fully-transparent stop
            // just outside the non-extending end so CLAMP holds transparency there
            // instead of the terminal colour. Both-extend / both-decal need no pad.
            if (tileMode == FilterTileMode.CLAMP && !extendStart && extendEnd) {
                offsets += -0.0001f
                colors += Color4f(0f, 0f, 0f, 0f)
            }
            for (i in stops.offsets.indices) {
                offsets += stops.offsets[i].toFloat()
                colors += Color4f(stops.colors[i].toArgb(alpha))
            }
            if (tileMode == FilterTileMode.CLAMP && extendStart && !extendEnd) {
                offsets += 1.0001f
                colors += Color4f(0f, 0f, 0f, 0f)
            }

            // skiko 0.148 moved gradient colours/positions into Gradient(Gradient.Colors(...)),
            // taking Color4f[] (+ sRGB colour space by default).
            val gradient = Gradient(
                Gradient.Colors(
                    colors.toTypedArray(),
                    offsets.toFloatArray(),
                    tileMode,
                ),
            )

            // The gradient is built in shading space and the CTM maps it as a whole, so a
            // non-uniform or skewed CTM turns circles into ellipses and tilts the bands
            // (ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4). A CTM without an inverse paints nothing.
            val det = ctm.a * ctm.d - ctm.b * ctm.c
            if (det == 0.0 || !det.isFinite()) return
            // Skia has no shader for a matrix whose determinant is under about 1e-11, however large the shading
            // is in its own units. So the size goes into the coordinates, and the matrix keeps an area of 1 (#1416).
            val k = kotlin.math.sqrt(kotlin.math.abs(det)).takeIf { it < 1e-3 || it > 1e6 } ?: 1.0
            val toDevice = pdfMatrixToSkia(if (k == 1.0) ctm else ctm.concat(KiteMatrix.scaling(1 / k, 1 / k)))
            if (!hasInverse(toDevice)) return
            fun at(v: Double) = (v * k).toFloat()
            val shader: Shader = when (shading) {
                is KiteShading.Axial -> {
                    val c = shading.coords
                    if (c.any { !at(it).isFinite() }) return
                    Shader.makeLinearGradient(at(c[0]), at(c[1]), at(c[2]), at(c[3]), gradient, toDevice)
                }
                is KiteShading.Radial -> {
                    // True PDF two-circle radial via a two-point conical gradient.
                    // The outer radius is at least a tenth of a device pixel.
                    val c = shading.coords
                    if (c.any { !at(it).isFinite() }) return
                    val minRadius = 0.1 / kotlin.math.sqrt(kotlin.math.abs(det))
                    Shader.makeTwoPointConicalGradient(
                        at(c[0]), at(c[1]), at(c[2].coerceAtLeast(0.0)),
                        at(c[3]), at(c[4]), at(c[5].coerceAtLeast(minRadius)),
                        gradient, toDevice,
                    )
                }
                is KiteShading.Unsupported -> return
            }.owned()

            val paint = Paint().owned().apply {
                this.shader = shader
                this.mode = PaintMode.FILL
                this.isAntiAlias = true
                this.blendMode = paintBlend(blendMode)
            }
            if (clipPath != null) {
                val sk = toSkPath(clipPath, ctm).apply { fillMode = PathFillMode.WINDING }
                canvas.drawPath(sk, paint)
                sk.close()
            } else {
                // `sh` operator over the whole device area: paint a huge rect.
                canvas.drawPaint(paint)
            }
        }
    }

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        clipIds.addLast(++nextClipId)
        canvas.save()
        openLayers++
        val sk = toSkPath(path, ctm).apply {
            fillMode = if (evenOdd) PathFillMode.EVEN_ODD else PathFillMode.WINDING
        }
        // The clip keeps its own copy of the path.
        canvas.clipPath(sk, antiAlias = true)
        sk.close()
        val outer = clipBounds.lastOrNull() ?: pageBounds
        val inner = deviceBoxOf(path, ctm) ?: doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        clipBounds.addLast(
            if (outer == null) inner
            else doubleArrayOf(maxOf(inner[0], outer[0]), maxOf(inner[1], outer[1]), minOf(inner[2], outer[2]), minOf(inner[3], outer[3])),
        )
    }

    /**
     * The last clip's box, else the page's, in the space of the draw calls: Skia's canvas does
     * not tell its own clip (#795). Those boxes are in device pixels, so they map back through
     * the canvas's own matrix where it only scales and shifts; under a turn, and inside a raster
     * step, whose page box is in the pixels of the step's surface, this is null.
     */
    override fun clipDeviceBounds(): KiteRectangle? {
        if (stepDepth > 0) return null
        val box = clipBounds.lastOrNull() ?: pageBounds ?: return null
        val m = localMatrix()
        if (m.b != 0.0 || m.c != 0.0 || m.a == 0.0 || m.d == 0.0) return null
        val x0 = (box[0] - m.e) / m.a
        val x1 = (box[2] - m.e) / m.a
        val y0 = (box[1] - m.f) / m.d
        val y1 = (box[3] - m.f) / m.d
        return KiteRectangle(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
    }

    /**
     * The box of [bbox] under [ctm] in the canvas's local space, which a saved layer takes as its
     * bounds and cuts to the clip, or null when it is not finite (#824).
     */
    private fun layerBounds(bbox: KiteRectangle, ctm: KiteMatrix): org.jetbrains.skia.Rect? {
        val b = bbox.normalized()
        val xs = doubleArrayOf(ctm.transformX(b.left, b.bottom), ctm.transformX(b.right, b.bottom), ctm.transformX(b.left, b.top), ctm.transformX(b.right, b.top))
        val ys = doubleArrayOf(ctm.transformY(b.left, b.bottom), ctm.transformY(b.right, b.bottom), ctm.transformY(b.left, b.top), ctm.transformY(b.right, b.top))
        if (!(xs + ys).all { it.isFinite() && kotlin.math.abs(it) < 1e9 }) return null
        return org.jetbrains.skia.Rect.makeLTRB(xs.min().toFloat(), ys.min().toFloat(), xs.max().toFloat(), ys.max().toFloat())
    }

    /** How many raster steps are drawing their content now. */
    private var stepDepth = 0

    override fun popClip() {
        clipIds.removeLastOrNull()
        if (openLayers > 0) {
            canvas.restore()
            openLayers--
        }
        clipBounds.removeLastOrNull()
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) {
        drawImage(image, ctm, alpha, KiteBlendMode.Normal)
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode): Unit =
        asElement(alpha, blendMode) { a, mode -> paintImage(image, ctm, a, mode) }

    private fun paintImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        drawing {
            // One sampling policy on every canvas (#122, #123), read from the whole transform to device pixels.
            val m = canvas.localToDeviceAsMatrix33.makeConcat(pdfMatrixToSkia(ctm)).mat
            // The edges of an unrotated image move outwards onto whole pixels, as in MuPDF (#300).
            val device = gridFitImage(
                KiteMatrix(m[0].toDouble(), m[3].toDouble(), m[1].toDouble(), m[4].toDouble(), m[2].toDouble(), m[5].toDouble()),
            )
            val sampling = imageSampling(image.width, image.height, device, image.interpolate)
            // Only a RAW image draws; every other kind is a placeholder on every canvas (#184).
            val sk = images.getOrPut(image, sampling, { it.width.toLong() * it.height * 4 }) { imageFor(image, sampling) }
            if (sk == null) {
                drawPlaceholder(ctm)
                return
            }
            // PDF image space is the unit square (0,0)-(1,1) before the CTM; the
            // CTM maps that square to device coords. Below we lay the bitmap into
            // that unit square (upright) and let the concatenated CTM place it.
            canvas.save()
            openLayers++
            canvas.setMatrix(pdfMatrixToSkia(device))
            // Map the bitmap onto the PDF image unit square [0,1]². The bitmap's
            // row 0 is its top edge (v=1), last row is v=0. So translate up by 1
            // then flip Y (negative Y scale) to land the image upright inside the
            // unit square, matching AwtCanvas' documented mapping. The earlier
            // translate(0,-1)+positive-Y scale both mis-placed and flipped it.
            val paint = Paint().owned().apply {
                this.alpha = alpha.toFloat().coerceIn(0f, 1f).let { (it * 255).toInt() }
                this.blendMode = paintBlend(blendMode)
            }
            val mode = if (sampling.smooth) SamplingMode.LINEAR else SamplingMode.DEFAULT
            canvas.save()
            canvas.translate(0f, 1f)
            canvas.scale(1f / sk.width, -1f / sk.height)
            val bounds = Rect.makeWH(sk.width.toFloat(), sk.height.toFloat())
            canvas.drawImageRect(sk, bounds, bounds, mode, paint, false)
            canvas.restore()
            canvas.restore()
            openLayers--
            // An image too large to keep is this draw's alone.
            if (!images.holds(sk)) sk.close()
        }
    }

    /** Bitmaps built from images, so that an image drawn many times converts once (#117). */
    private val images = KiteBitmapCache<Image>(KiteBitmapCache.DEFAULT_BUDGET_BYTES) { it.close() }

    /** The image as a Skia image, averaged down when [sampling] shrinks it. Only a RAW image draws (#184). */
    private fun imageFor(image: KiteImageData, sampling: KiteImageSampling): Image? = try {
        if (image.kind != KiteImageData.Kind.RAW) {
            null
        } else {
            // An image drawn smaller than its pixels is averaged down first, so fine detail fades instead
            // of dropping out, and it converts and shrinks a band of rows at a time (#381).
            image.toSampledRgbaBytes(sampling)?.let { pixels ->
                val w = sampling.rasterWidth(image.width)
                val h = sampling.rasterHeight(image.height)
                // toRgbaBytes() emits straight R,G,B,A per pixel. Straight alpha keeps the SMask alpha and
                // the ImageMask stencil; an opaque image would draw masks as solid black.
                straightRgbaImage(pixels, w, h)
            }
        }
    } catch (t: Throwable) {
        null
    }

    private fun drawPlaceholder(ctm: KiteMatrix) {
        val sk = PathBuilder().apply {
            moveTo(0f, 0f); lineTo(1f, 0f); lineTo(1f, 1f); lineTo(0f, 1f); closePath()
        }.snapshot()
        canvas.save()
        canvas.concat(pdfMatrixToSkia(ctm))
        canvas.drawPath(sk, Paint().owned().apply { color = 0xFFE0E0E0.toInt() })
        canvas.drawPath(sk, Paint().owned().apply {
            color = 0xFF888888.toInt(); mode = PaintMode.STROKE; strokeWidth = 0.01f
        })
        canvas.restore()
    }

    /**
     * A non-isolated group at full alpha in Normal paints straight onto its backdrop, so its
     * blend modes see what lies under it (ISO 32000-1, 11.4.5, #125). Any other group paints
     * into a layer. A non-isolated group's layer starts as a copy of the backdrop, and at the
     * end mixes with it by [alpha], which is exact over an opaque backdrop. In a knockout
     * group (11.4.6) each paint replaces what lies under it inside its shape.
     */
    override fun beginTransparencyGroup(
        bbox: KiteRectangle, ctm: KiteMatrix,
        isolated: Boolean, knockout: Boolean,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        // A group nested in a knockout group gets a layer, so its own paints do not knock each other out.
        val nested = knockingOut
        if (nested && beginKnockoutElement(bbox, ctm, knockout, alpha, blendMode)) return
        val layered = isolated || knockout || nested || alpha < 1.0 || blendMode != KiteBlendMode.Normal
        groups.addLast(Group(layered, knockout))
        if (!layered) return
        // The layer keeps its own copy of the paint.
        Paint().closing { paint ->
            paint.alpha = (alpha.coerceIn(0.0, 1.0) * 255).toInt()
            paint.blendMode = blendMode.toSkia()
            // ISO 32000-1, 11.6.6: the group is clipped to its box, so its layer is no larger (#824).
            val bounds = layerBounds(bbox, ctm)
            if (!isolated && !knockout && !nested && blendMode == KiteBlendMode.Normal) {
                canvas.saveLayer(SkCanvas.SaveLayerRec(bounds, paint, null, null, SkCanvas.SaveLayerFlags(SkCanvas.SaveLayerFlagsSet.InitWithPrevious)))
            } else {
                canvas.saveLayer(bounds, paint)
            }
        }
        openLayers++
        layers++
    }

    /** An open group: whether it opened a layer, whether its paints knock out, and the surface of a knockout element. */
    private class Group(val layered: Boolean, val knockout: Boolean, val element: KnockoutElement? = null)

    /**
     * A group nested in a knockout group, which paints to its own [surface] at device pixel
     * ([x], [y]), and the state of the canvas it paints over, which [endKnockoutElement] restores.
     */
    private class KnockoutElement(
        val surface: org.jetbrains.skia.Surface, val x: Int, val y: Int,
        val alpha: Double, val blendMode: KiteBlendMode,
        val savedCanvas: SkCanvas, val savedOpen: Int, val savedLayers: Int,
        val savedGroups: List<Group>, val savedClips: List<DoubleArray>, val savedPage: DoubleArray?,
    )

    /**
     * ISO 32000-1, 11.4.4 and 11.4.6: a group nested in a knockout group is one element of it,
     * and composites with the parent's initial backdrop, not with its earlier paints. A saved
     * layer composites once, so the group paints to a surface of its own, and its end draws that
     * surface twice: to take the earlier paints away where the group's shape is, then with the
     * group's alpha and blend mode. Where the shape is 0 the earlier paints stay (#756). Returns
     * false when the group covers no device pixel, so it takes the plain layer.
     */
    private fun beginKnockoutElement(bbox: KiteRectangle, ctm: KiteMatrix, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode): Boolean {
        // The group's box on the device: what it can paint.
        val m = canvas.localToDeviceAsMatrix33.makeConcat(pdfMatrixToSkia(ctm)).mat
        val box = bbox.normalized()
        val xs = DoubleArray(4)
        val ys = DoubleArray(4)
        for ((i, corner) in listOf(box.left to box.bottom, box.right to box.bottom, box.left to box.top, box.right to box.top).withIndex()) {
            xs[i] = m[0] * corner.first + m[1] * corner.second + m[2]
            ys[i] = m[3] * corner.first + m[4] * corner.second + m[5]
        }
        if (!(xs + ys).all { it.isFinite() }) return false
        val left = kotlin.math.floor(xs.min()).toInt()
        val top = kotlin.math.floor(ys.min()).toInt()
        val width = kotlin.math.ceil(xs.max()).toInt() - left
        val height = kotlin.math.ceil(ys.max()).toInt() - top
        if (width <= 0 || height <= 0 || width.toLong() * height > KNOCKOUT_ELEMENT_PIXELS) return false
        val clip = org.jetbrains.skia.IRect.makeXYWH(left, top, width, height)
        val surface = org.jetbrains.skia.Surface.makeRaster(ImageInfo(width, height, ColorType.N32, ColorAlphaType.PREMUL))
        val offscreen = surface.canvas
        offscreen.translate(-clip.left.toFloat(), -clip.top.toFloat())
        offscreen.concat(canvas.localToDeviceAsMatrix33)
        val element = KnockoutElement(
            surface, clip.left, clip.top, alpha.coerceIn(0.0, 1.0), blendMode,
            canvas, openLayers, layers, groups.toList(), clipBounds.toList(), pageBounds,
        )
        canvas = offscreen
        openLayers = 0
        layers = 0
        // The surface has its own device pixels, so the boxes that a raster step is cut to move with it.
        fun onSurface(b: DoubleArray) = doubleArrayOf(b[0] - left, b[1] - top, b[2] - left, b[3] - top)
        for (i in clipBounds.indices) clipBounds[i] = onSurface(clipBounds[i])
        pageBounds = doubleArrayOf(0.0, 0.0, width.toDouble(), height.toDouble())
        groups.addLast(Group(layered = false, knockout = knockout, element = element))
        return true
    }

    private fun endKnockoutElement(element: KnockoutElement) {
        canvas.restoreToCount(1)
        canvas = element.savedCanvas
        openLayers = element.savedOpen
        layers = element.savedLayers
        groups.clear()
        groups.addAll(element.savedGroups)
        clipBounds.clear()
        clipBounds.addAll(element.savedClips)
        pageBounds = element.savedPage
        val image = element.surface.makeImageSnapshot()
        try {
            canvas.save()
            canvas.resetMatrix()
            Paint().closing { erase ->
                erase.blendMode = SkiaBlendMode.DST_OUT
                canvas.drawImage(image, element.x.toFloat(), element.y.toFloat(), erase)
            }
            Paint().closing { paint ->
                paint.alpha = (element.alpha * 255).toInt()
                paint.blendMode = element.blendMode.toSkia()
                canvas.drawImage(image, element.x.toFloat(), element.y.toFloat(), paint)
            }
            canvas.restore()
        } finally {
            image.close()
            element.surface.close()
        }
    }

    private val groups = ArrayDeque<Group>()

    /**
     * True while the paints go straight to the layer of a knockout group. Against the
     * group's transparent backdrop a paint in any blend mode is its own colour, so it
     * replaces what lies under it, and the anti-aliased edge mixes by coverage (#125).
     */
    private val knockingOut: Boolean get() = groups.lastOrNull()?.knockout == true

    private fun paintBlend(mode: KiteBlendMode): SkiaBlendMode = if (knockingOut) elementBlend ?: SkiaBlendMode.SRC else mode.toSkia()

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
        // blends with the real backdrop in its own mode. Skia reads back only the canvas under
        // every layer, the page's or a raster step's (#1340), so outside one the content paints
        // over a copy of the backdrop, and the mask mixes it in: backdrop x (1 - m) + content x m,
        // a DstOut of the page by the mask and the masked content added with Plus (#764). Inside a layer the content layer starts
        // transparent, where a blend mode sees no backdrop.
        val backdrop = if (layers == 0 && !knockingOut) readBackdrop(maskBBox, maskCtm) else null
        if (backdrop != null) {
            try {
                mask(SkiaBlendMode.DST_OUT)
                Paint().closing { it.blendMode = SkiaBlendMode.PLUS; canvas.saveLayer(bounds, it) }
                openLayers++
                layers++
                groups.addLast(Group(layered = false, knockout = false))
                try {
                    canvas.save()
                    canvas.resetMatrix()
                    Paint().closing { canvas.drawImage(backdrop.image, backdrop.x.toFloat(), backdrop.y.toFloat(), it.apply { blendMode = SkiaBlendMode.SRC }) }
                    canvas.restore()
                    render()
                    mask(SkiaBlendMode.DST_IN)
                } finally {
                    groups.removeLastOrNull()
                    canvas.restore()
                    openLayers--
                    layers--
                }
            } finally {
                backdrop.image.close()
            }
            return
        }
        // Outer layer captures the content. Inner layer paints the mask
        // group on top with DstIn so the mask's alpha clips the content.
        Paint().closing { canvas.saveLayer(bounds, it) }
        openLayers++
        layers++
        // The content and the mask composite as usual, also inside a knockout group.
        groups.addLast(Group(layered = false, knockout = false))
        try {
            render()
            mask(SkiaBlendMode.DST_IN)
        } finally {
            groups.removeLastOrNull()
            canvas.restore()
            openLayers--
            layers--
        }
    }

    /** The device pixels of a box, read back from the canvas, and where they go. */
    private class Backdrop(val image: Image, val x: Int, val y: Int)

    /** The pixels under [box] under [ctm], cut to the page or to the box of a raster step, or null where the canvas cannot read them. */
    private fun readBackdrop(box: KiteRectangle, ctm: KiteMatrix): Backdrop? {
        val b = box.normalized()
        val corners = KitePath.Builder().apply {
            moveTo(b.left, b.bottom); lineTo(b.right, b.bottom); lineTo(b.right, b.top); lineTo(b.left, b.top); close()
        }.build()
        val d = deviceBoxOf(corners, ctm) ?: return null
        val page = pageBounds ?: return null
        val left = kotlin.math.floor(maxOf(d[0], page[0], 0.0)).toInt()
        val top = kotlin.math.floor(maxOf(d[1], page[1], 0.0)).toInt()
        val right = kotlin.math.ceil(minOf(d[2], page[2])).toInt()
        val bottom = kotlin.math.ceil(minOf(d[3], page[3])).toInt()
        if (right <= left || bottom <= top || (right - left).toLong() * (bottom - top) > KNOCKOUT_ELEMENT_PIXELS) return null
        val info = ImageInfo(right - left, bottom - top, ColorType.N32, ColorAlphaType.PREMUL)
        val bitmap = org.jetbrains.skia.Bitmap()
        try {
            if (!bitmap.allocPixels(info) || !canvas.readPixels(bitmap, left, top)) return null
            // A copy of the pixels, which outlives the bitmap.
            return Backdrop(imageCopyOf(bitmap) ?: return null, left, top)
        } finally {
            bitmap.close()
        }
    }

    /** What a kept mask is kept by: everything that decides its device pixels (#912). */
    private data class MaskKey(
        val renderMask: (KiteCanvas) -> Unit,
        val kind: SoftMask.Kind,
        val transfer: KiteMaskTransfer?,
        val box: KiteRectangle,
        val maskCtm: KiteMatrix,
        val matrix: List<Float>,
        val clipVersion: Int,
        val device: List<Int>,
    )

    /** The mask that two paints in a row used, rendered once in device pixels at [keptX], [keptY], until the key or the page changes. */
    private var keptMask: Image? = null
    private var keptKey: MaskKey? = null
    private var keptX = 0
    private var keptY = 0

    /** The key of the last masked paint, so the second paint under one mask knows to keep it. */
    private var lastMaskKey: MaskKey? = null

    /**
     * An id for each clip on the stack, so a mask kept under one clip is not taken for another.
     * Pushes and pops that balance, such as a mask group's own box, leave the same id on top.
     */
    private val clipIds = ArrayDeque<Int>()
    private var nextClipId = 0
    private val clipVersion: Int get() = clipIds.lastOrNull() ?: 0

    /** False renders the mask again for every paint, as before #912, so a test can compare. */
    internal var keepMasks: Boolean = true

    /** How many times this canvas rendered a mask group, which a test counts (#912). */
    internal var maskRenders: Int = 0

    private fun dropKeptMask() {
        keptMask?.close()
        keptMask = null
        keptKey = null
    }

    /**
     * How a masked paint applies its mask with a blend mode: from the kept image when the same
     * mask, matrix and clip were kept, by rendering it once into an image when the paint before
     * used the same, else as a layer of the mask group, as before (#912). The renderer hands the
     * same [renderMask] for every paint under one mask in one coordinate system.
     */
    private fun maskFor(
        kind: SoftMask.Kind, transfer: KiteMaskTransfer?, bounds: org.jetbrains.skia.Rect?,
        box: KiteRectangle, maskCtm: KiteMatrix, renderMask: (KiteCanvas) -> Unit,
    ): (SkiaBlendMode) -> Unit {
        val layer: (SkiaBlendMode) -> Unit = { blend -> maskLayer(kind, transfer, bounds, blend, renderMask) }
        val device = if (keepMasks && stepDepth == 0 && bounds != null) maskDeviceBox(bounds) else null
        if (device == null) return layer
        val key = MaskKey(renderMask, kind, transfer, box, maskCtm, canvas.localToDeviceAsMatrix33.mat.toList(), clipVersion, device.toList())
        if (keptKey != key && lastMaskKey == key) keepMask(key, device, kind, transfer, bounds, renderMask)
        lastMaskKey = key
        val image = keptMask?.takeIf { keptKey == key } ?: return layer
        val x = keptX
        val y = keptY
        return { blend ->
            canvas.save()
            canvas.resetMatrix()
            Paint().closing { canvas.drawImage(image, x.toFloat(), y.toFloat(), it.apply { blendMode = blend }) }
            canvas.restore()
        }
    }

    /** The device pixels of [bounds] under the canvas's matrix, cut to the clip and the page, as left, top, right and bottom. */
    private fun maskDeviceBox(bounds: org.jetbrains.skia.Rect): IntArray? {
        val m = canvas.localToDeviceAsMatrix33.mat
        val xs = floatArrayOf(bounds.left, bounds.right, bounds.left, bounds.right)
        val ys = floatArrayOf(bounds.top, bounds.top, bounds.bottom, bounds.bottom)
        var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var r = -Double.MAX_VALUE; var b = -Double.MAX_VALUE
        for (i in 0 until 4) {
            val w = m[6] * xs[i] + m[7] * ys[i] + m[8]
            if (w == 0f) return null
            val dx = (m[0] * xs[i] + m[1] * ys[i] + m[2]) / w.toDouble()
            val dy = (m[3] * xs[i] + m[4] * ys[i] + m[5]) / w.toDouble()
            l = minOf(l, dx); r = maxOf(r, dx); t = minOf(t, dy); b = maxOf(b, dy)
        }
        val clip = clipBounds.lastOrNull() ?: pageBounds ?: return null
        val left = kotlin.math.floor(maxOf(l, clip[0], 0.0)).toInt()
        val top = kotlin.math.floor(maxOf(t, clip[1], 0.0)).toInt()
        val right = kotlin.math.ceil(minOf(r, clip[2])).toInt()
        val bottom = kotlin.math.ceil(minOf(b, clip[3])).toInt()
        if (right <= left || bottom <= top || (right - left).toLong() * (bottom - top) > KNOCKOUT_ELEMENT_PIXELS) return null
        return intArrayOf(left, top, right, bottom)
    }

    /** Renders the mask group once, through the layer [maskLayer] would make, into an image of [device]. */
    private fun keepMask(
        key: MaskKey, device: IntArray, kind: SoftMask.Kind, transfer: KiteMaskTransfer?,
        bounds: org.jetbrains.skia.Rect?, renderMask: (KiteCanvas) -> Unit,
    ) {
        dropKeptMask()
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(device[2] - device[0], device[3] - device[1])
        try {
            val off = surface.canvas
            off.setMatrix(org.jetbrains.skia.Matrix33.makeTranslate(-device[0].toFloat(), -device[1].toFloat()).makeConcat(canvas.localToDeviceAsMatrix33))
            SkiaCanvas(off).maskLayer(kind, transfer, bounds, SkiaBlendMode.SRC_OVER, renderMask)
            maskRenders++
            keptMask = surface.makeImageSnapshot()
            keptKey = key
            keptX = device[0]
            keptY = device[1]
        } finally {
            surface.close()
        }
    }

    /**
     * Paints the mask group in a layer that composites in [blend]: DstIn gates the content by
     * the mask, and DstOut takes the mask's share out of the page. For an Alpha mask the layer
     * uses the mask group's own alpha. For a Luminosity mask, the spec (ISO 32000-1, 11.6.5.2)
     * composites the group over an opaque black backdrop and derives the alpha from the result's
     * luminance, so unpainted areas mask fully out. A colour matrix maps each pixel's luminance
     * into its alpha, with the mask kind's weights: 0.30, 0.59 and 0.11 for PDF (10.3.2), as
     * every other canvas uses, and the CSS weights for an SVG mask (#799, #821). The /TR table
     * then maps the alpha, also where the group paints nothing.
     */
    private fun maskLayer(kind: SoftMask.Kind, transfer: KiteMaskTransfer?, bounds: org.jetbrains.skia.Rect?, blend: SkiaBlendMode, renderMask: (KiteCanvas) -> Unit) {
        if (blend != SkiaBlendMode.SRC_OVER) maskRenders++
        val table = transfer?.let { org.jetbrains.skia.ColorFilter.makeTableARGB(it.toByteArray(), null, null, null) }
        var luminance: org.jetbrains.skia.ColorFilter? = null
        var composed: org.jetbrains.skia.ColorFilter? = null
        val maskPaint = Paint().apply {
            blendMode = blend
            colorFilter = if (!kind.readsColor) table else {
                val lum = org.jetbrains.skia.ColorFilter.makeMatrix(
                    org.jetbrains.skia.ColorMatrix(
                        0f, 0f, 0f, 0f, 0f,
                        0f, 0f, 0f, 0f, 0f,
                        0f, 0f, 0f, 0f, 0f,
                        kind.red.toFloat(), kind.green.toFloat(), kind.blue.toFloat(), 0f, 0f,
                    ),
                )
                luminance = lum
                if (table != null) org.jetbrains.skia.ColorFilter.makeComposed(table, lum).also { composed = it } else lum
            }
        }
        canvas.saveLayer(bounds, maskPaint)
        // The layer keeps its own copy of the paint and its filter.
        maskPaint.close(); composed?.close(); luminance?.close(); table?.close()
        openLayers++
        layers++
        try {
            // Opaque black backdrop for the luminosity group: unpainted pixels stay luminance 0,
            // so alpha 0. Only for Luminosity, so an alpha mask's own colours are not tinted.
            if (kind.readsColor) canvas.clear(Color.BLACK)
            renderMask(this)
        } finally {
            canvas.restore()
            openLayers--
            layers--
        }
    }

    /**
     * The raster step (#209, #308): its box is [region] under the canvas's matrix, cut to the
     * device clip and rounded out to whole pixels. A render paints into a raster surface of the
     * box. Skia reads back only the canvas under every layer, so inside a group's or a soft
     * mask's layer the step gets no backdrop. Past [MAX_STEP_PIXELS] it works at a lower
     * resolution, and then reads no backdrop either.
     */
    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        val local = localMatrix()
        val toDevice = local.concat(ctm)
        val box = region.normalized()
        val xs = doubleArrayOf(
            toDevice.transformX(box.left, box.bottom), toDevice.transformX(box.right, box.bottom),
            toDevice.transformX(box.left, box.top), toDevice.transformX(box.right, box.top),
        )
        val ys = doubleArrayOf(
            toDevice.transformY(box.left, box.bottom), toDevice.transformY(box.right, box.bottom),
            toDevice.transformY(box.left, box.top), toDevice.transformY(box.right, box.top),
        )
        if (!xs.all { it.isFinite() } || !ys.all { it.isFinite() }) return false
        val clip = clipBounds.lastOrNull() ?: pageBounds
        val left = maxOf(kotlin.math.floor(xs.min()), clip?.let { kotlin.math.floor(it[0]) } ?: -Double.MAX_VALUE)
        val top = maxOf(kotlin.math.floor(ys.min()), clip?.let { kotlin.math.floor(it[1]) } ?: -Double.MAX_VALUE)
        val right = minOf(kotlin.math.ceil(xs.max()), clip?.let { kotlin.math.ceil(it[2]) } ?: Double.MAX_VALUE)
        val bottom = minOf(kotlin.math.ceil(ys.max()), clip?.let { kotlin.math.ceil(it[3]) } ?: Double.MAX_VALUE)
        if (right <= left || bottom <= top) return true
        val pixels = (right - left) * (bottom - top)
        if (pixels > MAX_STEP_PIXELS * 16.0) return false
        val scale = if (pixels > MAX_STEP_PIXELS) kotlin.math.sqrt(MAX_STEP_PIXELS / pixels) else 1.0
        return step.run(SkiaRasterScope(left.toInt(), top.toInt(), (right - left).toInt(), (bottom - top).toInt(), scale, local, toDevice))
    }

    /**
     * The scope of one raster step: the box of [boxWidth] by [boxHeight] device pixels from
     * ([x], [y]), at [scale]. [local] is the canvas's own matrix when the step began, and
     * [toDevice] maps the step's region to the device.
     */
    private inner class SkiaRasterScope(
        private val x: Int, private val y: Int, private val boxWidth: Int, private val boxHeight: Int,
        private val scale: Double, private val local: KiteMatrix, toDevice: KiteMatrix,
    ) : KiteRasterScope {
        private val target = canvas
        private val layersAtStart = layers
        override val width = maxOf(1, kotlin.math.ceil(boxWidth * scale).toInt())
        override val height = maxOf(1, kotlin.math.ceil(boxHeight * scale).toInt())
        override val toPixels: KiteMatrix = KiteMatrix.scaling(scale, scale)
            .concat(KiteMatrix.translation(-x.toDouble(), -y.toDouble())).concat(toDevice)

        private val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)

        override fun backdrop(): KiteRaster? {
            if (scale != 1.0 || layersAtStart > 0) return null
            val bitmap = org.jetbrains.skia.Bitmap()
            try {
                if (!bitmap.allocPixels(info) || !target.readPixels(bitmap, x, y)) return null
                return straightArgbOf(bitmap)?.let { KiteRaster(width, height, it) }
            } finally {
                bitmap.close()
            }
        }

        override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster {
            val surface = org.jetbrains.skia.Surface.makeRaster(ImageInfo(width, height, ColorType.N32, ColorAlphaType.PREMUL))
            try {
                val offscreen = surface.canvas
                if (initial != null) {
                    require(initial.width == width && initial.height == height) { "the initial raster has another size" }
                    val start = rasterImage(initial)
                    try {
                        Paint().closing { offscreen.drawImage(start, 0f, 0f, it.apply { blendMode = SkiaBlendMode.SRC }) }
                    } finally {
                        start.close()
                    }
                }
                offscreen.concat(pdfMatrixToSkia(KiteMatrix.scaling(scale, scale).concat(KiteMatrix.translation(-x.toDouble(), -y.toDouble())).concat(local)))
                val savedCanvas = canvas
                val savedOpen = openLayers
                val savedLayers = layers
                val savedGroups = groups.toList()
                val savedClips = clipBounds.toList()
                val savedPage = pageBounds
                try {
                    canvas = offscreen
                    openLayers = 0
                    layers = 0
                    groups.clear()
                    clipBounds.clear()
                    pageBounds = doubleArrayOf(0.0, 0.0, width.toDouble(), height.toDouble())
                    stepDepth++
                    content()
                } finally {
                    stepDepth--
                    // Saves the content left open end on the surface.
                    offscreen.restoreToCount(1)
                    canvas = savedCanvas
                    openLayers = savedOpen
                    layers = savedLayers
                    groups.clear()
                    groups.addAll(savedGroups)
                    clipBounds.clear()
                    clipBounds.addAll(savedClips)
                    pageBounds = savedPage
                }
                val bitmap = org.jetbrains.skia.Bitmap()
                try {
                    bitmap.allocPixels(info)
                    surface.readPixels(bitmap, 0, 0)
                    return KiteRaster(width, height, straightArgbOf(bitmap) ?: IntArray(width * height))
                } finally {
                    bitmap.close()
                }
            } finally {
                surface.close()
            }
        }

        override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
            require(raster.width == width && raster.height == height) { "the raster has another size" }
            val image = rasterImage(raster)
            val paint = Paint().apply {
                this.alpha = (alpha.coerceIn(0.0, 1.0) * 255).toInt()
                this.blendMode = blendMode.toSkia()
            }
            target.save()
            try {
                target.resetMatrix()
                val dst = Rect.makeXYWH(x.toFloat(), y.toFloat(), boxWidth.toFloat(), boxHeight.toFloat())
                val mode = if (scale == 1.0) SamplingMode.DEFAULT else SamplingMode.LINEAR
                target.drawImageRect(image, Rect.makeWH(width.toFloat(), height.toFloat()), dst, mode, paint, true)
            } finally {
                target.restore()
                image.close()
                paint.close()
            }
        }
    }

    private companion object {
        /** The most pixels a raster step works on before it drops to a lower resolution. */
        const val MAX_STEP_PIXELS = 40_000_000.0
    }

    /* ─── Helpers ─────────────────────────────────────────────────────────── */

    /**
     * One builder that every path reuses. [toSkPath] detaches each path from it, and the
     * caller closes the path once drawn, so no native object waits for its cleaner (#130).
     */
    private val builder = PathBuilder()

    /**
     * Native paths of glyph outlines in font units, the ones used last kept, up to
     * [GLYPH_PATHS]: a page of 3,000 glyphs converted each outline on every draw (#911). A font
     * gives each glyph one outline object, so a repeat finds it by identity before equality.
     */
    private val glyphPaths = LinkedHashMap<KitePath, SkPath>()

    /** The coverage of one glyph at one size and subpixel position, and where its corner goes; null for a glyph that covers nothing. */
    private class GlyphMask(val image: org.jetbrains.skia.Image?, val left: Int, val top: Int)

    /** Identifies a [GlyphMask]. Fonts keep one outline object for each glyph, so the outline compares by identity first. */
    private class GlyphKey(val outline: KitePath, val a: Double, val d: Double, val fx: Double, val fy: Double) {
        override fun equals(other: Any?): Boolean = other is GlyphKey && (other.outline === outline || other.outline == outline) &&
            other.a == a && other.d == d && other.fx == fx && other.fy == fy

        override fun hashCode(): Int {
            var h = outline.hashCode()
            h = 31 * h + a.hashCode()
            h = 31 * h + d.hashCode()
            h = 31 * h + fx.hashCode()
            return 31 * h + fy.hashCode()
        }
    }

    /**
     * Glyph coverage masks, as AWT, MuPDF and PDFium keep glyph rasters: a glyph is filled once
     * at a size and subpixel position and drawn as an alpha image in the paint's colour after
     * that, which takes about a third of a path fill (#911). The ones used last are kept, up to
     * [GLYPH_PATHS].
     */
    private val glyphMasks = LinkedHashMap<GlyphKey, GlyphMask>()

    /** False to fill every glyph's path, for a test that compares the two. */
    internal var glyphMasksEnabled: Boolean = true

    /** How many glyph masks this canvas has filled, for a test. */
    internal var glyphMaskFills: Int = 0
        private set

    /**
     * Draws [outline] under [m], which maps it to the local space, from the mask cache, on a
     * canvas shifted by ([hostX], [hostY]) whole device pixels. Returns false for a glyph the
     * cache does not hold: a turned or skewed one, or one whose em is larger than
     * [GLYPH_MASK_MAX_EM] pixels.
     */
    private fun drawCachedGlyph(outline: KitePath, m: KiteMatrix, unitsPerEm: Int, hostX: Double, hostY: Double, paint: Paint): Boolean {
        if (m.b != 0.0 || m.c != 0.0) return false
        if (kotlin.math.sqrt(kotlin.math.abs(m.a * m.d)) * unitsPerEm > GLYPH_MASK_MAX_EM) return false
        val e = m.e + hostX
        val f = m.f + hostY
        val ix = kotlin.math.floor(e)
        val iy = kotlin.math.floor(f)
        val key = GlyphKey(outline, m.a, m.d, e - ix, f - iy)
        val mask = glyphMasks.remove(key)?.also { glyphMasks[key] = it } ?: fillGlyphMask(outline, KiteMatrix(m.a, 0.0, 0.0, m.d, e - ix, f - iy)).also {
            glyphMasks[key] = it
            if (glyphMasks.size > GLYPH_PATHS) {
                val eldest = glyphMasks.entries.iterator()
                eldest.next().value.image?.close()
                eldest.remove()
            }
        }
        val image = mask.image ?: return true
        canvas.save()
        canvas.resetMatrix()
        canvas.drawImage(image, (ix + mask.left).toFloat(), (iy + mask.top).toFloat(), paint)
        canvas.restore()
        return true
    }

    /** The coverage of [outline] under [m], in an alpha image, and where its corner goes. */
    private fun fillGlyphMask(outline: KitePath, m: KiteMatrix): GlyphMask {
        glyphMaskFills++
        val path = glyphPath(outline)
        val bounds = path.bounds
        val xs = doubleArrayOf(m.a * bounds.left + m.e, m.a * bounds.right + m.e)
        val ys = doubleArrayOf(m.d * bounds.top + m.f, m.d * bounds.bottom + m.f)
        if (!(xs + ys).all { it.isFinite() }) return GlyphMask(null, 0, 0)
        val left = kotlin.math.floor(xs.min()).toInt() - 1
        val top = kotlin.math.floor(ys.min()).toInt() - 1
        val width = kotlin.math.ceil(xs.max()).toInt() - left + 1
        val height = kotlin.math.ceil(ys.max()).toInt() - top + 1
        if (width <= 0 || height <= 0 || bounds.right <= bounds.left || bounds.bottom <= bounds.top) return GlyphMask(null, 0, 0)
        val surface = org.jetbrains.skia.Surface.makeRaster(ImageInfo(width, height, ColorType.ALPHA_8, ColorAlphaType.PREMUL))
        return try {
            Paint().closing { fill ->
                fill.isAntiAlias = true
                fill.color = Color.BLACK
                surface.canvas.translate(-left.toFloat(), -top.toFloat())
                surface.canvas.concat(pdfMatrixToSkia(m))
                surface.canvas.drawPath(path, fill)
            }
            GlyphMask(surface.makeImageSnapshot(), left, top)
        } finally {
            surface.close()
        }
    }

    /**
     * [m], which maps a glyph to the local space of a canvas shifted by ([hostX], [hostY])
     * whole pixels, with its device origin on MuPDF's subpixel grid (`fz_subpixel_adjust`), as
     * AWT places it. Along the text, an em under 24 pixels lands on a quarter pixel, one under
     * 48 on half a pixel, and a larger one on a whole pixel. Across horizontal or vertical text,
     * an em of 8 pixels or more lands on a whole pixel.
     */
    private fun snapGlyph(m: KiteMatrix, unitsPerEm: Int, hostX: Double, hostY: Double): KiteMatrix {
        val size = kotlin.math.sqrt(kotlin.math.abs(m.a * m.d - m.b * m.c)) * unitsPerEm
        val (q, r) = when {
            size >= 48 -> 0 to 0.5
            size >= 24 -> 128 to 0.25
            else -> 192 to 0.125
        }
        val (qMin, rMin) = when {
            size >= 8 -> 0 to 0.5
            size >= 4 -> 128 to 0.25
            else -> 192 to 0.125
        }
        var hq = q
        var hr = r
        var vq = q
        var vr = r
        if (m.a == 0.0 && m.d == 0.0) { hq = qMin; hr = rMin }
        if (m.b == 0.0 && m.c == 0.0) { vq = qMin; vr = rMin }
        val e = m.e + hostX + hr
        val f = m.f + hostY + vr
        val pixE = kotlin.math.floor(e)
        val pixF = kotlin.math.floor(f)
        val subE = (((e - pixE) * 256).toInt() and hq) / 256.0
        val subF = (((f - pixF) * 256).toInt() and vq) / 256.0
        return KiteMatrix(m.a, m.b, m.c, m.d, pixE + subE - hostX, pixF + subF - hostY)
    }

    /** How many glyph outlines this canvas has converted to native paths, for a test. */
    internal var glyphPathConversions: Int = 0
        private set

    private fun glyphPath(outline: KitePath): SkPath {
        // Taken out and put back, so the map's order is the order of last use.
        glyphPaths.remove(outline)?.let { glyphPaths[outline] = it; return it }
        glyphPathConversions++
        val path = toSkPath(outline, KiteMatrix.IDENTITY).apply { fillMode = PathFillMode.WINDING }
        glyphPaths[outline] = path
        if (glyphPaths.size > GLYPH_PATHS) {
            val eldest = glyphPaths.entries.iterator()
            eldest.next().value.close()
            eldest.remove()
        }
        return path
    }

    private fun toSkPath(src: KitePath, ctm: KiteMatrix): SkPath {
        // skiko 0.148: Path is immutable; build via PathBuilder then detach().
        val b = builder.reset()
        for (seg in src.segments) {
            when (seg) {
                is KitePath.Segment.MoveTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    b.moveTo(x.toFloat(), y.toFloat())
                }
                is KitePath.Segment.LineTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    b.lineTo(x.toFloat(), y.toFloat())
                }
                is KitePath.Segment.CurveTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    val x3 = ctm.transformX(seg.x3, seg.y3)
                    val y3 = ctm.transformY(seg.x3, seg.y3)
                    b.cubicTo(
                        x1.toFloat(), y1.toFloat(),
                        x2.toFloat(), y2.toFloat(),
                        x3.toFloat(), y3.toFloat(),
                    )
                }
                is KitePath.Segment.QuadTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    b.quadTo(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
                }
                KitePath.Segment.Close -> b.closePath()
            }
        }
        return b.detach()
    }

    /** Whether Skia can turn [m] round. It takes a determinant under the cube of 1/4096, about 1.5e-11, for 0. */
    private fun hasInverse(m: Matrix33): Boolean {
        val v = m.mat
        val det = v[0].toDouble() * v[4] - v[1].toDouble() * v[3]
        return v.all { it.isFinite() } && det.isFinite() && kotlin.math.abs(det) > 1e-10
    }

    private fun pdfMatrixToSkia(m: KiteMatrix): Matrix33 = Matrix33(
        m.a.toFloat(), m.c.toFloat(), m.e.toFloat(),
        m.b.toFloat(), m.d.toFloat(), m.f.toFloat(),
        0f, 0f, 1f,
    )

    private fun RgbColor.toArgb(alpha: Double): Int {
        val a = (alpha.coerceIn(0.0, 1.0) * 255).toInt()
        val rr = (r.coerceIn(0.0, 1.0) * 255).toInt()
        val gg = (g.coerceIn(0.0, 1.0) * 255).toInt()
        val bb = (b.coerceIn(0.0, 1.0) * 255).toInt()
        return Color.makeARGB(a, rr, gg, bb)
    }

    /**
     * Map a PDF blend mode to its Skia equivalent. The PDF spec's 16 blend
     * modes have a 1:1 Skia counterpart, named the same way (with Skia's
     * SCREAMING_SNAKE_CASE convention).
     */
    private fun KiteBlendMode.toSkia(): SkiaBlendMode = when (this) {
        KiteBlendMode.Normal -> SkiaBlendMode.SRC_OVER
        KiteBlendMode.Multiply -> SkiaBlendMode.MULTIPLY
        KiteBlendMode.Screen -> SkiaBlendMode.SCREEN
        KiteBlendMode.Overlay -> SkiaBlendMode.OVERLAY
        KiteBlendMode.Darken -> SkiaBlendMode.DARKEN
        KiteBlendMode.Lighten -> SkiaBlendMode.LIGHTEN
        KiteBlendMode.ColorDodge -> SkiaBlendMode.COLOR_DODGE
        KiteBlendMode.ColorBurn -> SkiaBlendMode.COLOR_BURN
        KiteBlendMode.HardLight -> SkiaBlendMode.HARD_LIGHT
        KiteBlendMode.SoftLight -> SkiaBlendMode.SOFT_LIGHT
        KiteBlendMode.Difference -> SkiaBlendMode.DIFFERENCE
        KiteBlendMode.Exclusion -> SkiaBlendMode.EXCLUSION
        KiteBlendMode.Hue -> SkiaBlendMode.HUE
        KiteBlendMode.Saturation -> SkiaBlendMode.SATURATION
        KiteBlendMode.Color -> SkiaBlendMode.COLOR
        KiteBlendMode.Luminosity -> SkiaBlendMode.LUMINOSITY
        KiteBlendMode.Plus -> SkiaBlendMode.PLUS
    }
}

/** The largest surface a group nested in a knockout group paints to; a larger one takes a plain layer (#756). */
private const val KNOCKOUT_ELEMENT_PIXELS = 16_000_000L

/** The glyph outlines a [SkiaCanvas] keeps as native paths and as masks, the count AWT keeps glyph rasters for (#911). */
private const val GLYPH_PATHS = 4096

/** The largest em, in device pixels, whose glyphs draw from masks, as on AWT; a larger glyph fills its path. */
private const val GLYPH_MASK_MAX_EM = 256.0
