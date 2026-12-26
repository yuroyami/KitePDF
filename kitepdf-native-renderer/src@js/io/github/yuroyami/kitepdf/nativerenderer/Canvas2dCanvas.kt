@file:OptIn(ExperimentalKiteCanvasApi::class)

package io.github.yuroyami.kitepdf.nativerenderer

import io.github.yuroyami.kitepdf.core.render.paintComplexShading
import io.github.yuroyami.kitepdf.core.render.paintSeparateCircles
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.font.standardFaceGlyphs
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteBitmapCache
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteImageSampling
import io.github.yuroyami.kitepdf.core.render.KiteMaskTransfer
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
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
import io.github.yuroyami.kitepdf.core.render.toSampledRgbaBytes
import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.ExperimentalKiteCanvasApi
import io.github.yuroyami.kitecanvas.pixels.PixelLayout
import io.github.yuroyami.kitecanvas.pixels.browser.toImageData
import io.github.yuroyami.kitecanvas.pixels.browser.toPixelBuffer
import io.github.yuroyami.kitecanvas.pixels.converted
import kotlinx.browser.document
import kotlin.math.ceil
import kotlin.math.floor
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.ImageData
import org.w3c.dom.Path2D
import org.w3c.dom.url.URL
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag

/**
 * [KiteCanvas] backed by a browser-side `CanvasRenderingContext2D`. Pure
 * Kotlin/JS + DOM: no Compose for Web, no Skia/WASM bundle.
 *
 * The right choice for in-browser PDF viewers that want minimal bundle
 * size and to inherit whatever rendering acceleration the browser already
 * provides for `<canvas>`.
 *
 * Honest scope:
 *
 *  - Path operations, gradients, blend modes (all 16) and clipping use
 *    the standard Canvas2D API. A transparency group with an alpha or a
 *    blend mode, and a soft mask, paint into an offscreen canvas that
 *    composites onto the page once.
 *  - Embedded image XObjects: a RAW image, which is what the shared decoders
 *    produce, paints synchronously. Every other kind paints a placeholder, as
 *    on every canvas (#184).
 */
public class Canvas2dCanvas(ctx: CanvasRenderingContext2D) : KiteCanvas {

    /** The context that paints go to: the host's, or the offscreen canvas of an open layer. */
    private var ctx: CanvasRenderingContext2D = ctx

    /** The device pixel where the canvas of [ctx] starts: zero for the host's canvas. */
    private var originX = 0.0
    private var originY = 0.0

    /** Clips pushed on [ctx] and not popped yet. */
    private var openLayers = 0

    /** Open transparency groups, innermost last. */
    private val groups = ArrayDeque<Group>()

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {
        dropKeptMask()
        while (groups.isNotEmpty()) endTransparencyGroup()
        openLayers = 0
    }

    override fun endPage() {
        dropKeptMask()
        // Close any group left open, then roll back leftover clips (defensive).
        while (groups.isNotEmpty()) endTransparencyGroup()
        while (openLayers > 0) {
            ctx.restore(); openLayers--
        }
    }

    override fun fillPath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        ctx.save()
        try {
            ctx.fillStyle = color.toCssRgba(alpha)
            emitPath(path, ctm)
            // fill(fillRule): fillRule is "evenodd" or "nonzero"
            paint(blendMode) { ctx.asDynamic().fill(if (evenOdd) "evenodd" else "nonzero") }
        } finally {
            ctx.restore()
        }
    }

    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double,
        alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double,
        lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        val pen = pdfStrokePen(ctm, lineWidth)
        ctx.save()
        try {
            // An elliptical pen strokes in user space: the canvas applies its transform to
            // the path, the line width and the dashes when it strokes.
            pen.strokeMatrix?.let { setDeviceTransform(it) }
            ctx.strokeStyle = color.toCssRgba(alpha)
            ctx.lineWidth = pen.width
            // lineCap/lineJoin are JS string-union types; assign the raw strings.
            ctx.asDynamic().lineCap = when (lineCap) { 1 -> "round"; 2 -> "square"; else -> "butt" }
            ctx.asDynamic().lineJoin = when (lineJoin) { 1 -> "round"; 2 -> "bevel"; else -> "miter" }
            ctx.miterLimit = miterLimit.coerceAtLeast(1.0)
            if (!dashArray.isNullOrEmpty()) {
                // Dash lengths are user-space units; device px = unit × scale.
                ctx.setLineDash(dashArray.map { it * pen.dashScale }.toTypedArray())
                ctx.lineDashOffset = dashPhase * pen.dashScale
            }
            // The points go in under the pen's transform, as the stroke reads them.
            emitPath(path, pen.pathMatrix)
            paint(blendMode) { ctx.stroke() }
        } finally {
            ctx.restore()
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

        val unitScale = fontSize / unitsPerEm   // glyph outlines: font units → text space
        val advanceScale = fontSize / 1000.0    // advances are 1/1000 em, not font units
        ctx.save()
        try {
            ctx.fillStyle = color.toCssRgba(alpha)
            var penX = 0.0
            for (glyph in glyphs) {
                val outline = glyph.outline
                if (outline != null && !outline.isEmpty()) {
                    val glyphMatrix = textToDevice
                        .concat(KiteMatrix.translation(penX + glyph.xOffset * unitScale, glyph.yOffset * unitScale))
                        .concat(KiteMatrix(unitScale, 0.0, 0.0, unitScale, 0.0, 0.0))
                    // The outline's Path2D, in font units, made once and filled under the glyph's
                    // matrix: a page of 3,000 glyphs emitted each outline's commands on every draw (#911).
                    val path = glyphPath(outline)
                    ctx.save()
                    ctx.transform(glyphMatrix.a, glyphMatrix.b, glyphMatrix.c, glyphMatrix.d, glyphMatrix.e, glyphMatrix.f)
                    paint(blendMode) { ctx.asDynamic().fill(path, "nonzero") }
                    ctx.restore()
                }
                penX += glyph.advanceWidth * advanceScale + glyph.advanceAdjust
            }
        } finally {
            ctx.restore()
        }
        // A glyph that the embedded program gives no outline draws nothing, on every canvas: the
        // program is the source of the glyphs (ISO 32000-1, 9.9), and a host face in its place
        // hid a font that KitePDF could not read (#280, #853).
    }

    /**
     * Fallback for non-embedded fonts (e.g. the Standard-14). Renders with a
     * platform logical font via a CSS `font` string: zero bundled bytes, since
     * the browser already ships serif / sans-serif / monospace faces that are
     * metric-compatible stand-ins for Times / Helvetica / Courier. Mirrors the
     * AWT / Compose backends.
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

        ctx.save()
        try {
            ctx.transform(textMatrix.a / sy, textMatrix.b / sy, -textMatrix.c / sy, -textMatrix.d / sy, textMatrix.e, textMatrix.f)
            ctx.fillStyle = color.toCssRgba(alpha)
            ctx.font = systemFontFor(fontSpec, renderedSize)
            // Position each glyph by the PDF's OWN advance widths (1/1000 em),
            // not the substitute font's natural metrics, otherwise spacing
            // drifts and glyphs crowd together / overlap. A part whose letters
            // join or reorder draws as one string, fitted to its width (#588).
            val advScale = renderedSize / 1000.0
            // advScale already carries sy (renderedSize), so the text-space
            // spacing adjust needs the same factor to stay in step.
            for (part in hostTextParts(glyphs, advScale, sy)) {
                if (part.shaped) {
                    val natural = ctx.measureText(part.text).width
                    ctx.save()
                    try {
                        ctx.translate(part.x, 0.0)
                        if (natural > 0.0 && part.width > 0.0) ctx.scale(part.width / natural, 1.0)
                        paint(blendMode) { ctx.fillText(part.text, 0.0, 0.0) }
                    } finally {
                        ctx.restore()
                    }
                    continue
                }
                var penX = part.x
                for (glyph in part.glyphs) {
                    val t = glyph.text
                    if (t.isNotEmpty() && t != " ") paint(blendMode) { ctx.fillText(t, penX, 0.0) }
                    penX += glyph.advanceWidth * advScale
                }
            }
        } finally {
            ctx.restore()
        }
    }

    /**
     * Map a non-embedded PDF font to a CSS `font` string (mirrors AwtCanvas's family/style choice).
     * A font of a CJK language lists the faces of that language before the generic family, which
     * the browser would fill from a CJK face of its own locale (#472).
     */
    private fun systemFontFor(spec: FontSpec, sizePx: Double): String {
        val generic = when (spec.family) {
            KiteFontFamily.Serif -> "serif"
            KiteFontFamily.Monospace -> "monospace"
            KiteFontFamily.SansSerif -> "sans-serif"
        }
        // CSS Fonts 4, 5.1: a family name in quotes is never read as a generic family or keyword.
        val family = (spec.hostFaces.map { "\"$it\"" } + generic).joinToString(", ")
        val bold = if (spec.bold) "bold " else ""
        val italic = if (spec.italic) "italic " else ""
        return "$italic$bold${sizePx}px $family"
    }

    /**
     * A shading in a knockout group replaces the earlier paints by its own shape, and a gradient end that
     * is not extended, or a part outside a mesh, has no shape (ISO 32000-1, 11.4.6 and 8.7.4.5.3). A
     * replacing paint would erase there too, so the shading paints twice: it takes the earlier paints
     * away at full strength, then paints over the place (#1072).
     */
    override fun fillShading(
        shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        if (!knockingOut || shadingOperation != null) return paintShading(shading, ctm, clipPath, alpha, blendMode)
        try {
            shadingOperation = "destination-out"
            paintShading(shading, ctm, clipPath, 1.0, KiteBlendMode.Normal)
            shadingOperation = "source-over"
            paintShading(shading, ctm, clipPath, alpha, KiteBlendMode.Normal)
        } finally {
            shadingOperation = null
        }
    }

    /** How the shading that [fillShading] paints now composites in a knockout group, null outside one. */
    private var shadingOperation: String? = null

    private fun paintShading(
        shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
        if (shading is KiteShading.Radial) {
            val surface = KiteRectangle(originX, originY, originX + ctx.canvas.width, originY + ctx.canvas.height)
            if (paintSeparateCircles(shading, ctm, clipPath, alpha, blendMode, surface)) return
        }
        val stops = shading.sampleStops() ?: return
        // The gradient is built and filled in shading space under the whole CTM, so a
        // non-uniform or skewed CTM turns circles into ellipses and tilts the bands
        // (ISO 32000-1, 8.7.4.5.3 and 8.7.4.5.4). A CTM without an inverse paints nothing.
        val det = ctm.a * ctm.d - ctm.b * ctm.c
        if (det == 0.0 || !det.isFinite()) return

        val gradient = when (shading) {
            is KiteShading.Axial -> {
                val c = shading.coords
                ctx.createLinearGradient(c[0], c[1], c[2], c[3])
            }
            is KiteShading.Radial -> {
                // True PDF two-circle radial. Canvas2D supports both circles.
                // The outer radius is at least a tenth of a device pixel.
                val c = shading.coords
                val minRadius = 0.1 / kotlin.math.sqrt(kotlin.math.abs(det))
                ctx.createRadialGradient(c[0], c[1], c[2].coerceAtLeast(0.0), c[3], c[4], c[5].coerceAtLeast(minRadius))
            }
            is KiteShading.Unsupported -> return
            else -> return // complex shading types already handled by paintComplexShading
        }
        // An end that is not extended paints nothing past it (ISO 32000-1, 8.7.4.5.3 and
        // 8.7.4.5.4). A canvas gradient always pads with the colour of its outermost stop,
        // so a transparent stop on that end, added first or last, makes the pad transparent.
        val (extendStart, extendEnd) = when (shading) {
            is KiteShading.Axial -> shading.extendStart to shading.extendEnd
            is KiteShading.Radial -> shading.extendStart to shading.extendEnd
            else -> true to true
        }
        if (!extendStart) gradient.addColorStop(0.0, "rgba(0,0,0,0)")
        for (i in stops.colors.indices) {
            gradient.addColorStop(stops.offsets[i], stops.colors[i].toCssRgba(alpha))
        }
        if (!extendEnd) gradient.addColorStop(1.0, "rgba(0,0,0,0)")

        ctx.save()
        try {
            setDeviceTransform(ctm)
            ctx.fillStyle = gradient
            // Without a region the shading covers the whole canvas, taken back into shading space.
            val region = clipPath ?: KitePath.Builder().apply {
                val x0 = originX
                val y0 = originY
                val x1 = originX + ctx.canvas.width
                val y1 = originY + ctx.canvas.height
                fun corner(x: Double, y: Double, first: Boolean) {
                    val sx = (ctm.d * (x - ctm.e) - ctm.c * (y - ctm.f)) / det
                    val sy = (ctm.a * (y - ctm.f) - ctm.b * (x - ctm.e)) / det
                    if (first) moveTo(sx, sy) else lineTo(sx, sy)
                }
                corner(x0, y0, true); corner(x1, y0, false); corner(x1, y1, false); corner(x0, y1, false)
                close()
            }.build()
            emitPath(region, KiteMatrix.IDENTITY)
            paint(blendMode) { ctx.asDynamic().fill("nonzero") }
        } finally {
            ctx.restore()
        }
    }

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        ctx.save()
        openLayers++
        val p = toPath2D(path, ctm)
        ctx.asDynamic().clip(p, if (evenOdd) "evenodd" else "nonzero")
    }

    override fun popClip() {
        if (openLayers > 0) {
            ctx.restore(); openLayers--
        }
    }

    /**
     * A browser gives Canvas2D no glyph outlines, so the outline of one character of host text
     * comes from the bundled standard face of [fontSpec]'s family (#593), at 1000 units to the em
     * with y up. Text in a font without a program then strokes and clips by its letters, not by a
     * box per glyph (ISO 32000-1, 9.3.6; #857). Null for more than one character, or one the
     * bundled face lacks, such as a CJK character, which keeps the box.
     */
    override fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? =
        standardFaceGlyphs(listOf(TextGlyph(0, 1, 0, text, 0.0, null, false)), fontSpec)?.single()?.outline

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) {
        drawImage(image, ctm, alpha, KiteBlendMode.Normal)
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        // Only a RAW image draws; every other kind is a placeholder on every canvas (#184).
        // One sampling policy on every canvas (#122, #123). setTransform below makes the ctm the device
        // transform, and the edges of an unrotated image move outwards onto whole pixels, as in MuPDF (#300).
        val device = gridFitImage(ctm)
        val sampling = imageSampling(image.width, image.height, device, image.interpolate)
        val off = offscreens.getOrPut(image, sampling, { it.width.toLong() * it.height * 4 }) { offscreenFor(image, sampling) }
        if (off == null) {
            drawPlaceholder(ctm, alpha)
            return
        }
        ctx.save()
        try {
            setDeviceTransform(device)
            ctx.globalAlpha = alpha.coerceIn(0.0, 1.0)
            ctx.imageSmoothingEnabled = sampling.smooth
            // Unit square, bitmap row 0 on the top edge (v = 1): the Skia
            // mapping, translate up one unit and flip Y.
            ctx.translate(0.0, 1.0)
            ctx.scale(1.0 / off.width, -1.0 / off.height)
            paint(blendMode) { ctx.drawImage(off, 0.0, 0.0) }
        } finally {
            ctx.restore()
            // An image too large to keep is this draw's alone.
            if (!offscreens.holds(off)) releaseCanvas(off)
        }
    }

    /**
     * Offscreen canvases that hold images, so that an image drawn many times converts once (#117).
     * A canvas the cache drops gives its pixels back at once (#889).
     */
    private val offscreens = KiteBitmapCache<HTMLCanvasElement>(KiteBitmapCache.DEFAULT_BUDGET_BYTES) { releaseCanvas(it) }

    /**
     * The image on an offscreen canvas, averaged down when [sampling] shrinks it, so fine
     * detail fades instead of dropping out. putImageData ignores the transform, so the
     * image waits here to be drawn under the CTM. Null for a kind that core did not decode.
     */
    private fun offscreenFor(image: KiteImageData, sampling: KiteImageSampling): HTMLCanvasElement? {
        if (image.kind != KiteImageData.Kind.RAW) return null
        // An image drawn smaller converts and shrinks a band of rows at a time (#381).
        val rgba = image.toSampledRgbaBytes(sampling) ?: return null
        val width = sampling.rasterWidth(image.width)
        val height = sampling.rasterHeight(image.height)
        val off = document.createElement("canvas") as HTMLCanvasElement
        off.width = width
        off.height = height
        // Past the browser's canvas memory a context is null, and the image draws its placeholder (#184, #889).
        val offCtx = context2d(off) ?: run { releaseCanvas(off); return null }
        offCtx.putImageData(straightRgba(rgba, width, height).toImageData(), 0.0, 0.0)
        return off
    }

    private fun drawPlaceholder(ctm: KiteMatrix, alpha: Double) {
        ctx.save()
        try {
            setDeviceTransform(ctm)
            ctx.globalAlpha = alpha.coerceIn(0.0, 1.0)
            ctx.fillStyle = "#E0E0E0"
            // The CTM maps the unit square (0,0)-(1,1); same frame as drawImage.
            ctx.fillRect(0.0, 0.0, 1.0, 1.0)
            ctx.strokeStyle = "#888888"
            ctx.lineWidth = 0.01
            ctx.strokeRect(0.0, 0.0, 1.0, 1.0)
        } finally {
            ctx.restore()
        }
    }

    /**
     * An open transparency group. A group with a constant alpha below 1 or a blend mode
     * other than Normal paints into its own [layer], which composites onto the page once
     * when the group ends. Otherwise [layer] is null and the group paints straight onto
     * the page, which gives the same pixels.
     */
    private class Group(
        val saved: Saved?, val layer: Layer?, val alpha: Double, val blendMode: KiteBlendMode, val knockout: Boolean = false,
        /** True for a group nested in a knockout group, which replaces its parent's earlier paints (#756). */
        val inKnockout: Boolean = false,
    )

    /** An offscreen canvas whose top left corner is device pixel ([x], [y]). */
    private class Layer(val canvas: HTMLCanvasElement, val x: Double, val y: Double)

    /** The context state from before a layer opened. */
    private class Saved(val ctx: CanvasRenderingContext2D, val originX: Double, val originY: Double, val openLayers: Int)

    /**
     * ISO 32000-1, 11.4.5: a group's constant alpha and blend mode apply once, when the
     * group composites onto its backdrop. So a group that has them paints into a layer
     * first (#77). An isolated group's layer starts transparent. A non-isolated group's
     * layer starts as a copy of the backdrop, so a paint inside blends with the page, and
     * at the end the layer mixes with the page by [alpha]. That is exact over an opaque
     * backdrop. A non-isolated group with a blend mode of its own starts transparent,
     * which is exact when no paint inside blends (#125).
     *
     * In a knockout group (11.4.6) each paint replaces what lies under it inside its
     * shape. A group nested in a knockout group gets a layer, so its own paints do not
     * knock each other out.
     */
    override fun beginTransparencyGroup(
        bbox: KiteRectangle, ctm: KiteMatrix,
        isolated: Boolean, knockout: Boolean,
        alpha: Double, blendMode: KiteBlendMode,
    ) {
        val a = alpha.coerceIn(0.0, 1.0)
        val nested = knockingOut
        // A plain group, or one with malformed geometry, paints straight onto the page. An isolated
        // group needs a layer, so its blend modes see a transparent backdrop (ISO 32000-1, 11.4.5, #125).
        val layered = a < 1.0 || blendMode != KiteBlendMode.Normal || isolated || knockout || nested
        val area = if (layered) deviceArea(bbox, ctm) else null
        if (area == null) {
            groups.addLast(Group(null, null, 1.0, KiteBlendMode.Normal))
            return
        }
        val saved = Saved(ctx, originX, originY, openLayers)
        // A layer the browser cannot give paints straight onto the page, without its alpha and blend (#889).
        val layer = openLayer(area) ?: run {
            groups.addLast(Group(null, null, 1.0, KiteBlendMode.Normal))
            return
        }
        if (!isolated && !knockout && !nested && blendMode == KiteBlendMode.Normal && area[2] > 0 && area[3] > 0) {
            // The layer starts as the page under it, read from the canvas of the context outside.
            ctx.save()
            ctx.setTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            ctx.drawImage(saved.ctx.canvas, layer.x - saved.originX, layer.y - saved.originY, area[2].toDouble(), area[3].toDouble(),
                0.0, 0.0, area[2].toDouble(), area[3].toDouble())
            ctx.restore()
        }
        groups.addLast(Group(saved, layer, a, blendMode, knockout, inKnockout = nested))
    }

    /**
     * True while the paints go to the layer of a knockout group. Canvas 2D has no
     * operation that replaces only inside a shape, so [paint] erases the shape first.
     */
    private val knockingOut: Boolean get() = groups.lastOrNull()?.knockout == true

    /**
     * Runs [draw] in the composite operation of [mode]. In a knockout group [draw] first
     * erases its own shape at full strength, so the paint then lands on the group's
     * transparent backdrop, where any blend mode gives the paint's own colour (#125).
     */
    private inline fun paint(mode: KiteBlendMode, draw: () -> Unit) {
        val shading = shadingOperation
        if (knockingOut && shading != null) {
            ctx.globalCompositeOperation = shading
        } else if (knockingOut) {
            val fill = ctx.fillStyle
            val stroke = ctx.strokeStyle
            val alpha = ctx.globalAlpha
            ctx.fillStyle = "black"
            ctx.strokeStyle = "black"
            ctx.globalAlpha = 1.0
            ctx.globalCompositeOperation = "destination-out"
            draw()
            ctx.fillStyle = fill
            ctx.strokeStyle = stroke
            ctx.globalAlpha = alpha
            ctx.globalCompositeOperation = "source-over"
        } else {
            ctx.globalCompositeOperation = mode.toCanvas()
        }
        draw()
    }

    override fun endTransparencyGroup() {
        val group = groups.removeLastOrNull() ?: return
        val layer = group.layer ?: return
        closeLayer(group.saved ?: return)
        // ISO 32000-1, 11.4.4 and 11.4.6: a group nested in a knockout group is one element of it,
        // so it takes the parent's earlier paints away where its shape is before it composites (#756).
        if (group.inKnockout) composite(layer, 1.0, "destination-out")
        composite(layer, group.alpha, group.blendMode.toCanvas())
        releaseCanvas(layer.canvas)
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
     * ISO 32000-1, 11.6.5.2: the content and the mask group each paint into a layer of
     * their own. The mask layer's alpha, or for a luminosity mask its luminosity over a
     * black backdrop, gates the content layer, which then composites onto the page. The
     * mask group's colours never reach the page (#161). The [transfer] table maps each
     * mask value.
     */
    override fun applySoftMask(
        kind: SoftMask.Kind,
        maskBBox: KiteRectangle, maskCtm: KiteMatrix,
        transfer: KiteMaskTransfer?,
        render: () -> Unit,
        renderMask: (KiteCanvas) -> Unit,
    ) {
        val area = deviceArea(maskBBox, maskCtm)
        if (area == null) {
            render() // Malformed geometry: keep the paint without its unusable mask.
            return
        }
        // The mask is zero wherever the content could show.
        if (area[2] == 0 || area[3] == 0) return
        // ISO 32000-1, 11.6.4.3: the mask scales the shape of each paint, which still blends with
        // the real backdrop in its own mode (11.3.5). So the content layer starts as the pixels
        // under it, and the mask mixes the layer in: backdrop x (1 - m) + layer x m (#764). In a
        // knockout group a paint's backdrop is the group's own, so it keeps a transparent layer.
        val exact = !knockingOut
        // The content and the mask composite as usual, also inside a knockout group.
        groups.addLast(Group(null, null, 1.0, KiteBlendMode.Normal))
        // The renderer hands the same callback for every paint under one mask in one coordinate
        // system, so a second paint in a row with the same mask over the same pixels keeps its
        // mask layer, turned to alpha, and the paints after it use that (#912).
        val key = MaskKey(renderMask, kind, transfer, maskBBox, maskCtm, area.toList(), ctx, originX, originY)
        val kept = keptMask?.takeIf { keepMasks && keptKey == key }
        val keep = kept == null && keepMasks && lastMaskKey == key
        lastMaskKey = key
        val content: Layer?
        val mask: Layer?
        try {
            content = paintInLayer(area, fromBackdrop = exact, paint = render)
            // Without a layer for the content it paints straight onto the page, without its mask (#889).
            if (content == null) {
                render()
                return
            }
            mask = kept ?: paintInLayer(area) {
                maskRenders++
                if (kind.readsColor) {
                    // Unpainted parts of the group show the black backdrop, whose luminosity is zero.
                    ctx.save()
                    ctx.setTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                    ctx.fillStyle = "black"
                    ctx.fillRect(0.0, 0.0, ctx.canvas.width.toDouble(), ctx.canvas.height.toDouble())
                    ctx.restore()
                }
                renderMask(this)
            }
        } finally {
            groups.removeLastOrNull()
        }
        if (mask != null && kept == null && (kind.readsColor || transfer != null)) maskToAlpha(mask.canvas, kind, transfer)
        if (keep && mask != null) {
            dropKeptMask()
            keptMask = mask
            keptKey = key
        }
        try {
            val contentCtx = context2d(content.canvas)
            if (mask != null && contentCtx != null) {
                contentCtx.setTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                contentCtx.globalCompositeOperation = "destination-in"
                contentCtx.drawImage(mask.canvas, 0.0, 0.0)
                if (exact) {
                    // The page keeps 1 - m of itself, and the masked layer, which holds the backdrop's
                    // part already, adds to it.
                    composite(mask, 1.0, "destination-out")
                    composite(content, 1.0, "lighter")
                    return
                }
            }
            composite(content, 1.0, "source-over")
        } finally {
            releaseCanvas(content.canvas)
            mask?.let { if (it !== keptMask) releaseCanvas(it.canvas) }
        }
    }

    /** What a kept mask layer is kept by: everything that decides its pixels (#912). */
    private data class MaskKey(
        val renderMask: (KiteCanvas) -> Unit,
        val kind: SoftMask.Kind,
        val transfer: KiteMaskTransfer?,
        val box: KiteRectangle,
        val maskCtm: KiteMatrix,
        val area: List<Int>,
        val ctx: CanvasRenderingContext2D,
        val originX: Double,
        val originY: Double,
    )

    /** The mask layer, as alpha, that two paints in a row used, until the key or the page changes. */
    private var keptMask: Layer? = null
    private var keptKey: MaskKey? = null

    /** The key of the last masked paint, so the second paint under one mask knows to keep it. */
    private var lastMaskKey: MaskKey? = null

    /** False renders the mask again for every paint, as before #912, so a test can compare. */
    internal var keepMasks: Boolean = true

    /** How many times this canvas rendered a mask group, which a test counts (#912). */
    internal var maskRenders: Int = 0

    private fun dropKeptMask() {
        keptMask?.let { releaseCanvas(it.canvas) }
        keptMask = null
        keptKey = null
        lastMaskKey = null
    }

    /**
     * The raster step (#209, #308): its box is [region] under [ctm] in device pixels, cut to the
     * canvas that paints go to now. A render paints into an offscreen canvas of the box, as a
     * group's layer does, and the backdrop comes from the canvas under the step, a layer or the
     * page, through getImageData.
     */
    override fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean {
        val area = deviceArea(region, ctm) ?: return false
        if (area[2] == 0 || area[3] == 0) return true
        return step.run(Canvas2dRasterScope(area, ctm))
    }

    /** One raster step over [area], left, top, width and height in device pixels. */
    private inner class Canvas2dRasterScope(private val area: IntArray, ctm: KiteMatrix) : KiteRasterScope {
        private val target = ctx
        private val targetX = originX
        private val targetY = originY
        override val width = area[2]
        override val height = area[3]
        override val toPixels: KiteMatrix = KiteMatrix.translation(-area[0].toDouble(), -area[1].toDouble()).concat(ctm)

        override fun backdrop(): KiteRaster = rasterOf(target.getImageData(area[0] - targetX, area[1] - targetY, width.toDouble(), height.toDouble()))

        override fun render(initial: KiteRaster?, content: () -> Unit): KiteRaster {
            // The content composites as usual, also inside a knockout group.
            groups.addLast(Group(null, null, 1.0, KiteBlendMode.Normal))
            val layer = try {
                paintInLayer(area) {
                    if (initial != null) {
                        require(initial.width == width && initial.height == height) { "the initial raster has another size" }
                        ctx.putImageData(initial.asPixelBuffer().toImageData(), 0.0, 0.0)
                    }
                    content()
                }
            } finally {
                groups.removeLastOrNull()
            }
            // Without a layer the step paints nothing, from its start (#889).
            val blank = initial ?: KiteRaster(width, height, IntArray(width * height))
            if (layer == null) return blank
            val layerCtx = context2d(layer.canvas) ?: run { releaseCanvas(layer.canvas); return blank }
            try {
                return rasterOf(layerCtx.getImageData(0.0, 0.0, width.toDouble(), height.toDouble()))
            } finally {
                releaseCanvas(layer.canvas)
            }
        }

        override fun draw(raster: KiteRaster, alpha: Double, blendMode: KiteBlendMode) {
            require(raster.width == width && raster.height == height) { "the raster has another size" }
            val canvas = document.createElement("canvas") as HTMLCanvasElement
            canvas.width = width
            canvas.height = height
            try {
                val canvasCtx = context2d(canvas) ?: return
                canvasCtx.putImageData(raster.asPixelBuffer().toImageData(), 0.0, 0.0)
                composite(Layer(canvas, area[0].toDouble(), area[1].toDouble()), alpha.coerceIn(0.0, 1.0), blendMode.toCanvas())
            } finally {
                releaseCanvas(canvas)
            }
        }

        /** The straight RGBA of an ImageData as a raster of straight 0xAARRGGBB pixels. */
        private fun rasterOf(image: ImageData): KiteRaster =
            KiteRaster(width, height, image.toPixelBuffer().converted(PixelLayout.ArgbInt, AlphaKind.Straight).ints)
    }

    /** A layer over [area] that [paint] draws into, through this canvas, or null, painting nothing, when the browser gives no layer. */
    private fun paintInLayer(area: IntArray, fromBackdrop: Boolean = false, paint: () -> Unit): Layer? {
        val saved = Saved(ctx, originX, originY, openLayers)
        val openGroups = groups.size
        val layer = openLayer(area) ?: return null
        if (fromBackdrop && area[2] > 0 && area[3] > 0) {
            // The layer starts as the pixels under it, read from the canvas of the context outside.
            ctx.save()
            ctx.setTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            ctx.drawImage(saved.ctx.canvas, layer.x - saved.originX, layer.y - saved.originY, area[2].toDouble(), area[3].toDouble(),
                0.0, 0.0, area[2].toDouble(), area[3].toDouble())
            ctx.restore()
        }
        try {
            paint()
        } finally {
            // Groups the paint left open close inside the layer.
            while (groups.size > openGroups) endTransparencyGroup()
            closeLayer(saved)
        }
        return layer
    }

    /**
     * The device pixels that [box] covers under [toDevice], inside the canvas of [ctx], as
     * left, top, width and height. Null when the geometry is not finite.
     */
    private fun deviceArea(box: KiteRectangle, toDevice: KiteMatrix): IntArray? {
        val b = box.normalized()
        val xs = doubleArrayOf(
            toDevice.transformX(b.left, b.bottom), toDevice.transformX(b.right, b.bottom),
            toDevice.transformX(b.left, b.top), toDevice.transformX(b.right, b.top),
        )
        val ys = doubleArrayOf(
            toDevice.transformY(b.left, b.bottom), toDevice.transformY(b.right, b.bottom),
            toDevice.transformY(b.left, b.top), toDevice.transformY(b.right, b.top),
        )
        if (!xs.all { it.isFinite() } || !ys.all { it.isFinite() }) return null
        val left = floor(maxOf(xs.min(), originX)).toInt()
        val top = floor(maxOf(ys.min(), originY)).toInt()
        val right = ceil(minOf(xs.max(), originX + ctx.canvas.width)).toInt()
        val bottom = ceil(minOf(ys.max(), originY + ctx.canvas.height)).toInt()
        return intArrayOf(left, top, maxOf(0, right - left), maxOf(0, bottom - top))
    }

    /**
     * Opens an offscreen canvas over [area] and sends the paints that follow to it. Null, and the
     * paints stay where they go, when the browser gives the canvas no context: WebKit returns
     * null once the canvases alive pass its memory limit (#889).
     */
    private fun openLayer(area: IntArray): Layer? {
        val canvas = document.createElement("canvas") as HTMLCanvasElement
        canvas.width = area[2]
        canvas.height = area[3]
        val layer = Layer(canvas, area[0].toDouble(), area[1].toDouble())
        ctx = context2d(canvas) ?: run { releaseCanvas(canvas); return null }
        originX = layer.x
        originY = layer.y
        openLayers = 0
        ctx.setTransform(1.0, 0.0, 0.0, 1.0, -originX, -originY)
        return layer
    }

    /** Drops the clips left on the current layer and sends paints back to the context in [saved]. */
    private fun closeLayer(saved: Saved) {
        while (openLayers > 0) {
            ctx.restore(); openLayers--
        }
        ctx = saved.ctx
        originX = saved.originX
        originY = saved.originY
        openLayers = saved.openLayers
    }

    /** Draws [layer] onto [ctx] where it belongs, with [alpha] and the composite operation [mode]. */
    private fun composite(layer: Layer, alpha: Double, mode: String) {
        // A canvas without pixels cannot be drawn, and shows nothing anyway.
        if (layer.canvas.width == 0 || layer.canvas.height == 0) return
        ctx.save()
        try {
            ctx.setTransform(1.0, 0.0, 0.0, 1.0, layer.x - originX, layer.y - originY)
            ctx.globalAlpha = alpha
            ctx.globalCompositeOperation = mode
            ctx.drawImage(layer.canvas, 0.0, 0.0)
        } finally {
            ctx.restore()
        }
    }

    /**
     * Replaces the alpha of every pixel of [canvas] with its mask value: the luminosity with the
     * weights of [kind] when it reads colour, or else the alpha, then mapped through [transfer].
     */
    private fun maskToAlpha(canvas: HTMLCanvasElement, kind: SoftMask.Kind, transfer: KiteMaskTransfer?) {
        val luminosity = kind.readsColor
        if (canvas.width == 0 || canvas.height == 0) return
        val maskCtx = context2d(canvas) ?: return
        val image = maskCtx.getImageData(0.0, 0.0, canvas.width.toDouble(), canvas.height.toDouble())
        val data = image.data.asDynamic()
        val length = canvas.width * canvas.height * 4
        var i = 0
        while (i < length) {
            val level = if (luminosity) {
                kind.levelOf(data[i] as Int, data[i + 1] as Int, data[i + 2] as Int)
            } else {
                data[i + 3] as Int
            }
            data[i + 3] = transfer?.get(level) ?: level
            i += 4
        }
        maskCtx.putImageData(image, 0.0, 0.0)
    }

    /** The 2D context of [canvas], or null where the browser gives none. */
    private fun context2d(canvas: HTMLCanvasElement): CanvasRenderingContext2D? =
        canvas.getContext("2d").unsafeCast<CanvasRenderingContext2D?>()

    /**
     * Gives the pixels of an offscreen canvas this canvas is done with back to the browser: a
     * dropped canvas keeps its backing store until it is collected, and WebKit counts every live
     * one against a single budget (#889). pdf.js does the same.
     */
    private fun releaseCanvas(canvas: HTMLCanvasElement) {
        canvas.width = 0
        canvas.height = 0
    }

    /** Sets [m], a transform to device pixels, on [ctx], whose canvas starts at the layer origin. */
    private fun setDeviceTransform(m: KiteMatrix) {
        ctx.setTransform(m.a, m.b, m.c, m.d, m.e - originX, m.f - originY)
    }

    /* ─── Helpers ─────────────────────────────────────────────────────────── */

    /**
     * Makes [src] under [ctm] the current path of [ctx], under the transform that [ctx] has
     * now. A paint then fills or strokes it with no Path2D object for each paint (#130). A
     * clip keeps a Path2D of its own.
     */
    private fun emitPath(src: KitePath, ctm: KiteMatrix) {
        ctx.beginPath()
        for (seg in src.segments) {
            when (seg) {
                is KitePath.Segment.MoveTo -> ctx.moveTo(ctm.transformX(seg.x, seg.y), ctm.transformY(seg.x, seg.y))
                is KitePath.Segment.LineTo -> ctx.lineTo(ctm.transformX(seg.x, seg.y), ctm.transformY(seg.x, seg.y))
                is KitePath.Segment.CurveTo -> ctx.bezierCurveTo(
                    ctm.transformX(seg.x1, seg.y1), ctm.transformY(seg.x1, seg.y1),
                    ctm.transformX(seg.x2, seg.y2), ctm.transformY(seg.x2, seg.y2),
                    ctm.transformX(seg.x3, seg.y3), ctm.transformY(seg.x3, seg.y3),
                )
                is KitePath.Segment.QuadTo -> ctx.quadraticCurveTo(
                    ctm.transformX(seg.x1, seg.y1), ctm.transformY(seg.x1, seg.y1),
                    ctm.transformX(seg.x2, seg.y2), ctm.transformY(seg.x2, seg.y2),
                )
                KitePath.Segment.Close -> ctx.closePath()
            }
        }
    }

    /** Glyph outlines as Path2D objects in font units, the ones used last kept, up to [GLYPH_PATHS] (#911). */
    private val glyphPaths = LinkedHashMap<KitePath, Path2D>()

    /** How many glyph outlines this canvas has turned into a Path2D, for a test. */
    internal var glyphPathConversions: Int = 0
        private set

    private fun glyphPath(outline: KitePath): Path2D {
        // Taken out and put back, so the map's order is the order of last use.
        glyphPaths.remove(outline)?.let { glyphPaths[outline] = it; return it }
        glyphPathConversions++
        val path = toPath2D(outline, KiteMatrix.IDENTITY)
        glyphPaths[outline] = path
        if (glyphPaths.size > GLYPH_PATHS) glyphPaths.remove(glyphPaths.keys.first())
        return path
    }

    private fun toPath2D(src: KitePath, ctm: KiteMatrix): Path2D {
        val p = Path2D()
        for (seg in src.segments) {
            when (seg) {
                is KitePath.Segment.MoveTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    p.moveTo(x, y)
                }
                is KitePath.Segment.LineTo -> {
                    val x = ctm.transformX(seg.x, seg.y)
                    val y = ctm.transformY(seg.x, seg.y)
                    p.lineTo(x, y)
                }
                is KitePath.Segment.CurveTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    val x3 = ctm.transformX(seg.x3, seg.y3)
                    val y3 = ctm.transformY(seg.x3, seg.y3)
                    p.bezierCurveTo(x1, y1, x2, y2, x3, y3)
                }
                is KitePath.Segment.QuadTo -> {
                    val x1 = ctm.transformX(seg.x1, seg.y1)
                    val y1 = ctm.transformY(seg.x1, seg.y1)
                    val x2 = ctm.transformX(seg.x2, seg.y2)
                    val y2 = ctm.transformY(seg.x2, seg.y2)
                    p.quadraticCurveTo(x1, y1, x2, y2)
                }
                KitePath.Segment.Close -> p.closePath()
            }
        }
        return p
    }

    private fun RgbColor.toCssRgba(alpha: Double): String {
        val r8 = (r.coerceIn(0.0, 1.0) * 255).toInt()
        val g8 = (g.coerceIn(0.0, 1.0) * 255).toInt()
        val b8 = (b.coerceIn(0.0, 1.0) * 255).toInt()
        val a = alpha.coerceIn(0.0, 1.0)
        return "rgba($r8, $g8, $b8, $a)"
    }

    private fun KiteBlendMode.toCanvas(): String = when (this) {
        KiteBlendMode.Normal -> "source-over"
        KiteBlendMode.Multiply -> "multiply"
        KiteBlendMode.Screen -> "screen"
        KiteBlendMode.Overlay -> "overlay"
        KiteBlendMode.Darken -> "darken"
        KiteBlendMode.Lighten -> "lighten"
        KiteBlendMode.ColorDodge -> "color-dodge"
        KiteBlendMode.ColorBurn -> "color-burn"
        KiteBlendMode.HardLight -> "hard-light"
        KiteBlendMode.SoftLight -> "soft-light"
        KiteBlendMode.Difference -> "difference"
        KiteBlendMode.Exclusion -> "exclusion"
        KiteBlendMode.Hue -> "hue"
        KiteBlendMode.Saturation -> "saturation"
        KiteBlendMode.Color -> "color"
        KiteBlendMode.Luminosity -> "luminosity"
        KiteBlendMode.Plus -> "lighter"
    }
}

/** The glyph outlines a [Canvas2dCanvas] keeps as Path2D objects, the count AWT keeps glyph rasters for (#911). */
private const val GLYPH_PATHS = 4096
