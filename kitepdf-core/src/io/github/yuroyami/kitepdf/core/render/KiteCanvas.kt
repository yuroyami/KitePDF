package io.github.yuroyami.kitepdf.core.render

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph

/**
 * High-level drawing target. Implement this to add a new render backend;
 * use [PdfPage.renderTo] to drive an existing one.
 *
 * The [PageRenderer] walks the content stream, maintains the graphics-state
 * stack, accumulates paths, and finally calls one of these device methods
 * with a complete, ready-to-paint primitive. Backends therefore don't need
 * to track the CTM, the current path, or text positioning. They receive only
 * the final geometry plus the transform to apply.
 *
 * Concrete implementations shipped:
 *   - `ComposeCanvas` (`:kitepdf-compose-viewer`): paints into a Compose `DrawScope`.
 *   - `SkiaCanvas` (`:kitepdf-skia-renderer`): paints into a Skia `Canvas`.
 *   - `AwtCanvas` / `AndroidNativeCanvas` / `CoreGraphicsCanvas` / `Canvas2dCanvas`
 *     (`:kitepdf-native-renderer`): host-platform raster backends.
 *
 * A canvas draws one page at a time, on the thread that drives it. Several canvases may draw
 * pages of one document at the same time on several threads: a viewer draws a Vectorized page
 * on the UI thread while it rasterizes other pages on a pool. So a canvas must not share mutable
 * state with another canvas without a lock.
 */
public interface KiteCanvas {

    /**
     * Set up for a page render. The renderer calls this once before any draw
     * call, with the page dimensions (in PDF user units, 1pt = 1/72 inch) and
     * the desired device CTM (e.g. flip Y and scale to fit a target rectangle).
     */
    public fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix)
    public fun endPage()

    /**
     * Fill [path] under [ctm] with [color] at [alpha] (0..1) under the given
     * [blendMode]. The default `alpha = 1.0` + `blendMode = Normal` is the
     * plain over-paint that PDF assumes when no ExtGState modifies the state.
     */
    public fun fillPath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean,
        alpha: Double = 1.0, blendMode: KiteBlendMode = KiteBlendMode.Normal,
    )

    /**
     * Stroke [path] under [ctm] with [color] at [lineWidth] user-units, [alpha], [blendMode].
     * [lineCap] 0/1/2 = butt/round/square; [lineJoin] 0/1/2 = miter/round/bevel.
     *
     * The pen is round in user space, so a [ctm] that scales x and y differently makes it
     * an ellipse on the device (ISO 32000-1, 8.4.3.2). [strokePen] says how to draw it.
     */
    public fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double,
        alpha: Double = 1.0, blendMode: KiteBlendMode = KiteBlendMode.Normal,
        dashArray: List<Double>? = null, dashPhase: Double = 0.0,
        lineCap: Int = 0, lineJoin: Int = 0, miterLimit: Double = 10.0,
    )

    /**
     * Fill [clipPath] (under [ctm]) with the gradient defined by [shading].
     * If [clipPath] is `null` the shading covers the current clip region
     * (or the page, when no clip is active). That is the spec's `sh` operator.
     *
     * Default impl falls back to a flat-colour fill using the midpoint
     * sample; backends that can render real gradients override. For the
     * whole-clip case it fills a rectangle far larger than any page under
     * the identity matrix. The backend's active clip (or page bounds)
     * trims it, so `sh` still paints something rather than nothing.
     */
    public fun fillShading(
        shading: KiteShading, ctm: KiteMatrix, clipPath: KitePath?,
        alpha: Double = 1.0, blendMode: KiteBlendMode = KiteBlendMode.Normal,
    ) {
        // Complex shading types (function-based, meshes, patches) render through shared
        // fillPath emission; axial/radial fall through to the midpoint fill.
        if (paintComplexShading(shading, ctm, clipPath, alpha, blendMode)) return
        val stops = shading.sampleStops(2) ?: return
        val mid = stops.colors[stops.colors.size / 2]
        if (clipPath == null) {
            val huge = KitePath.Builder().apply {
                moveTo(-1e6, -1e6)
                lineTo(1e6, -1e6)
                lineTo(1e6, 1e6)
                lineTo(-1e6, 1e6)
                close()
            }.build()
            fillPath(huge, KiteMatrix.IDENTITY, mid, evenOdd = false, alpha = alpha, blendMode = blendMode)
            return
        }
        fillPath(clipPath, ctm, mid, evenOdd = false, alpha = alpha, blendMode = blendMode)
    }

    /**
     * True when this canvas needs resolved glyph outlines ([TextGlyph.outline]),
     * i.e. it actually paints (a render backend). Extraction canvases that only
     * read text + advances override this to `false`, letting the driver skip the
     * cost of resolving glyph outlines. Such a canvas gets every text run through
     * [drawGlyphs], also a run that paints nothing, such as invisible OCR text.
     */
    public val resolvesGlyphOutlines: Boolean get() = true

    /**
     * True when this canvas looks at the samples of an image. An extraction canvas that only needs
     * the place of an image overrides this to `false`, and a driver may then hand [drawImage] an
     * image of the right size that was never decoded, of [KiteImageData.Kind.UNKNOWN] (#1086). A
     * canvas that wraps another one passes the answer of that one on, as for [resolvesGlyphOutlines].
     */
    public val readsImageSamples: Boolean get() = true

    /**
     * True when this canvas paints in other colours than it is given, as the canvas that
     * [ReaderTheme.wrap] returns does. A driver that reads the pixels under a paint and works out
     * colours from them, as the PDF renderer does for overprint (ISO 32000-1, 8.6.7), would then
     * mix the colours of the page with those of the theme, so it paints plainly instead (#1067).
     * A wrapper that delegates with `by` keeps the answer of the canvas it wraps.
     */
    public val recolors: Boolean get() = false

    /**
     * Paint one text run, already laid out into [glyphs] by the document handler.
     * Format-neutral: no PDF (or other) font object crosses the seam, so every
     * handler (PDF, EPUB, and others) drives text the same way.
     *
     * Embedded fonts ([hasOutlines] = true) carry a resolved [TextGlyph.outline]
     * per glyph; a glyph without one draws nothing, on every canvas, also when no
     * glyph of the run has one (ISO 32000-1, 9.9; #853). Scale each by [fontSize]/[unitsPerEm], advance the pen by
     * `advanceWidth * fontSize / 1000 + advanceAdjust` (the adjust term carries
     * character/word spacing), and paint under [textToDevice].
     * Non-embedded fonts ([hasOutlines] = false) carry no outlines; render
     * [TextGlyph.text] through a host typeface chosen from [fontSpec]. The pen
     * still advances by the document's numbers above, not by the host face's
     * own metrics (ISO 32000-1, 9.4.4).
     *
     * [TextGlyph.xOffset] and [TextGlyph.yOffset] move the outline of a glyph of an
     * embedded font. A glyph of a host-font run draws at the pen on every canvas and its
     * offsets are not read: a caller that needs one in another place moves the run's
     * origin, as the EPUB layout does for an upright glyph (#508, #904).
     */
    public fun drawGlyphs(
        glyphs: List<TextGlyph>,
        fontSize: Double,
        unitsPerEm: Int,
        hasOutlines: Boolean,
        fontSpec: FontSpec,
        textToDevice: KiteMatrix,
        color: RgbColor,
        alpha: Double = 1.0,
        blendMode: KiteBlendMode = KiteBlendMode.Normal,
    )

    /**
     * The outline of [text] in the host face this canvas draws a font without
     * embedded outlines in, chosen from [fontSpec] as [drawGlyphs] chooses it. The
     * outline is in glyph space: 1000 units per em, y up, and the pen at the origin
     * on the baseline. A document handler strokes and clips such text with it, since
     * a missing font program does not excuse the stroke (ISO 32000-1, 9.3.6).
     *
     * The default is null: this canvas has no outlines for its host faces, and a
     * stroked run then paints filled in the stroke colour.
     */
    public fun hostGlyphOutline(text: String, fontSpec: FontSpec): KitePath? = null

    /** Push a clip to [path] under [ctm]. Matched 1:1 by [popClip]. */
    public fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean)
    public fun popClip()

    /**
     * Paint an XObject Image under [ctm]. PDF defines the image's bounds as
     * the unit square (0..1, 0..1); the CTM already encodes the scale +
     * position. A canvas paints the pixels of a [KiteImageData.Kind.RAW] image
     * and draws a placeholder for every other kind. It never throws (#184).
     */
    public fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double = 1.0) { /* opt-in default */ }

    /**
     * Paint an XObject Image as [drawImage] does, composited with [blendMode]. The blend
     * mode of the graphics state applies to an image as to every other paint
     * (ISO 32000-1, 11.3.5).
     *
     * The default paints the image with [drawImage] inside an isolated transparency group
     * that composites with [blendMode]. A group that holds one paint composites as that
     * paint does, so the result is the same, only slower. A canvas that blends images
     * itself overrides this, and its [drawImage] then calls this with [KiteBlendMode.Normal].
     *
     * The renderer calls this overload only for a blend mode other than Normal. A wrapper
     * that delegates with `by` must override both overloads: Kotlin sends an overload that
     * the wrapper does not override straight to the wrapped canvas.
     */
    public fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        if (blendMode == KiteBlendMode.Normal) return drawImage(image, ctm, alpha)
        beginTransparencyGroup(IMAGE_SPACE, ctm, isolated = true, knockout = false, alpha = 1.0, blendMode = blendMode)
        try {
            drawImage(image, ctm, alpha)
        } finally {
            endTransparencyGroup()
        }
    }

    /**
     * Open a transparency group (ISO 32000-1 §11.4). Subsequent paints
     * accumulate into an offscreen layer; [endTransparencyGroup] composites
     * the layer back onto the parent with [blendMode] + [alpha].
     *
     * - [isolated]: the paints composite onto a transparent backdrop, not onto
     *   what lies under the group (§11.4.5). The two differ only when a paint
     *   inside blends in a mode other than Normal. The PDF renderer passes true
     *   for a non-isolated group without such a paint when the group needs a
     *   layer anyway, because a transparent layer costs less.
     * - [knockout]: each paint replaces what the earlier paints of the group
     *   left inside its shape (§11.4.6). The canvases composite each paint
     *   against a transparent backdrop, which is exact unless a paint inside
     *   blends in a mode other than Normal.
     *
     * A non-isolated group with such a paint, which is a knockout group or has
     * an alpha below 1 or a blend mode of its own, does not come here when the
     * canvas's [rasterStep] can read the backdrop: the PDF renderer composites
     * it from rasters as §11.4.8 says, and draws the result in one step.
     *
     * Default implementation: a no-op pair so backends that don't model
     * groups still render their content (just without isolation). That's
     * incorrect for fancy compositing but produces something visible.
     */
    public fun beginTransparencyGroup(
        bbox: KiteRectangle, ctm: KiteMatrix,
        isolated: Boolean = false, knockout: Boolean = false,
        alpha: Double = 1.0, blendMode: KiteBlendMode = KiteBlendMode.Normal,
    ) { /* opt-in default */ }
    public fun endTransparencyGroup() { /* opt-in default */ }

    /**
     * Apply a soft mask to the content rendered inside [render] (ISO 32000-1
     * §11.6.5). The default implementation just calls [render]. Backends
     * without offscreen compositing fall back to painting through the mask.
     *
     * Concrete implementations: open a saveLayer for the content,
     * `render()` it, then over-paint via [renderMask] using `DstIn` blend
     * mode so the mask's alpha determines the visible region.
     *
     * The shipped backends implement both SMask kinds: `Alpha` uses the mask
     * group's own alpha, and `Luminosity` composites the group over an opaque
     * black backdrop and converts luminance to alpha (Skia's LUMA filter, a
     * Compose colour-matrix filter, a per-pixel pass on AWT) per §11.6.5.2.
     */
    public fun applySoftMask(
        kind: SoftMask.Kind,
        maskBBox: KiteRectangle, maskCtm: KiteMatrix,
        render: () -> Unit,
        renderMask: (KiteCanvas) -> Unit,
    ) {
        render()
    }

    /**
     * Applies a soft mask whose values pass through [transfer] before they gate the
     * content (ISO 32000-1, 11.6.5.2, Table 144, /TR). A null [transfer] is the identity.
     * The transfer applies to every mask value, also where the group paints nothing.
     *
     * The default implementation ignores [transfer] and calls the [applySoftMask]
     * above, so a canvas written before the transfer function still masks. The
     * renderer calls this overload only for a mask with a transfer function. A
     * wrapper that delegates with `by` must override both overloads: Kotlin sends
     * an overload that the wrapper does not override straight to the wrapped canvas.
     */
    public fun applySoftMask(
        kind: SoftMask.Kind,
        maskBBox: KiteRectangle, maskCtm: KiteMatrix,
        transfer: KiteMaskTransfer?,
        render: () -> Unit,
        renderMask: (KiteCanvas) -> Unit,
    ) {
        applySoftMask(kind, maskBBox, maskCtm, render, renderMask)
    }

    /**
     * Runs [step] on the pixels of [region] under [ctm], cut to the current clip. Some effects
     * work on what was drawn, not on shapes: an SVG filter blurs or moves the pixels of an
     * element (Filter Effects 1, 15), and a non-isolated transparency group takes the
     * backdrop's part out of its own pixels before it composites (ISO 32000-1, 11.4.8). The
     * step reads the backdrop, has content painted into rasters of the box through this canvas,
     * works on them in plain Kotlin, and draws the result back, all through [KiteRasterScope].
     *
     * Returns true when the step ran, and also when nothing of [region] can show, which runs no
     * step. Returns false when this canvas has no pixels to give or the step declined; the
     * caller then draws its content without the step. A canvas that draws no pixels, such as
     * one that collects text, keeps this default, which returns false, so it still sees the
     * content.
     *
     * Every paint the step makes through [KiteRasterScope.render] comes back through this
     * canvas, so a wrapper that delegates with `by` sees those paints without overriding this.
     */
    public fun rasterStep(region: KiteRectangle, ctm: KiteMatrix, step: KiteRasterStep): Boolean = false

    /**
     * A box that holds every pixel a paint can reach now: the surface, or the layer drawn into,
     * cut to the clips pushed so far, in the space that the `ctm` of a draw call maps to. Its
     * [KiteRectangle.left] and [KiteRectangle.bottom] hold the smaller x and y, whichever way y
     * runs. A paint that rasterizes in its own box, such as a mesh shading, cuts that box to it,
     * so a viewer tile at a high zoom rasterizes only the tile (#795).
     *
     * Null, the default, when the canvas does not know it; the paint then keeps its own box.
     */
    public fun clipDeviceBounds(): KiteRectangle? = null
}

/** The unit square that an image fills in its own space (ISO 32000-1, 8.9.4). */
private val IMAGE_SPACE = KiteRectangle(0.0, 0.0, 1.0, 1.0)

/** Backend that ignores everything, useful for benchmarks and content-stream sanity tests. */
public object NoopCanvas : KiteCanvas {
    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}
    override fun endPage() {}
    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {}
    override fun strokePath(path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode, dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double) {}
    override fun drawGlyphs(glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean, fontSpec: FontSpec, textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode) {}
    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {}
    override fun popClip() {}
}

/** Records every device call, useful for tests + verifying operator dispatch. */
public class RecordingCanvas : KiteCanvas {
    public sealed class Call {
        public data class BeginPage(val w: Double, val h: Double, val ctm: KiteMatrix) : Call()
        public data object EndPage : Call()
        public data class Fill(
            val path: KitePath, val ctm: KiteMatrix, val color: RgbColor, val evenOdd: Boolean,
            val alpha: Double = 1.0, val blendMode: KiteBlendMode = KiteBlendMode.Normal,
        ) : Call()
        public data class Stroke(
            val path: KitePath, val ctm: KiteMatrix, val color: RgbColor, val lineWidth: Double,
            val alpha: Double = 1.0, val blendMode: KiteBlendMode = KiteBlendMode.Normal,
            val lineCap: Int = 0, val lineJoin: Int = 0, val miterLimit: Double = 10.0,
            val dashArray: List<Double>? = null, val dashPhase: Double = 0.0,
        ) : Call()
        public data class Glyphs(
            val glyphs: List<TextGlyph>, val fontSize: Double, val unitsPerEm: Int,
            val hasOutlines: Boolean, val fontSpec: FontSpec, val textToDevice: KiteMatrix,
            val color: RgbColor, val alpha: Double = 1.0, val blendMode: KiteBlendMode = KiteBlendMode.Normal,
        ) : Call() {
            /** Decoded text of the run: the concatenated per-glyph unicode. */
            val text: String get() = glyphs.joinToString("") { it.text }
            override fun equals(other: Any?): Boolean =
                other is Glyphs && text == other.text &&
                    fontSize == other.fontSize && textToDevice == other.textToDevice && color == other.color &&
                    alpha == other.alpha && blendMode == other.blendMode
            override fun hashCode(): Int {
                var h = text.hashCode()
                h = 31 * h + fontSize.hashCode()
                h = 31 * h + textToDevice.hashCode()
                h = 31 * h + color.hashCode()
                h = 31 * h + alpha.hashCode()
                h = 31 * h + blendMode.hashCode()
                return h
            }
        }
        public data class PushClip(val path: KitePath, val ctm: KiteMatrix, val evenOdd: Boolean) : Call()
        public data object PopClip : Call()
        public data class Image(
            val image: KiteImageData, val ctm: KiteMatrix, val alpha: Double = 1.0,
            val blendMode: KiteBlendMode = KiteBlendMode.Normal,
        ) : Call()
        public data class PushGroup(val bbox: KiteRectangle, val ctm: KiteMatrix, val isolated: Boolean, val knockout: Boolean, val alpha: Double, val blendMode: KiteBlendMode) : Call()
        public data object PopGroup : Call()
    }

    public val calls: MutableList<Call> = mutableListOf()

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix): Unit =
        calls.add(Call.BeginPage(widthPt, heightPt, deviceCtm)).let { }
    override fun endPage() { calls.add(Call.EndPage) }
    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        calls.add(Call.Fill(path, ctm, color, evenOdd, alpha, blendMode))
    }
    override fun strokePath(path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode, dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double) {
        calls.add(Call.Stroke(path, ctm, color, lineWidth, alpha, blendMode, lineCap, lineJoin, miterLimit, dashArray, dashPhase))
    }
    override fun drawGlyphs(glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean, fontSpec: FontSpec, textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode) {
        calls.add(Call.Glyphs(glyphs, fontSize, unitsPerEm, hasOutlines, fontSpec, textToDevice, color, alpha, blendMode))
    }
    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        calls.add(Call.PushClip(path, ctm, evenOdd))
    }
    override fun popClip() { calls.add(Call.PopClip) }
    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) {
        calls.add(Call.Image(image, ctm, alpha))
    }
    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double, blendMode: KiteBlendMode) {
        calls.add(Call.Image(image, ctm, alpha, blendMode))
    }
    override fun beginTransparencyGroup(bbox: KiteRectangle, ctm: KiteMatrix, isolated: Boolean, knockout: Boolean, alpha: Double, blendMode: KiteBlendMode) {
        calls.add(Call.PushGroup(bbox, ctm, isolated, knockout, alpha, blendMode))
    }
    override fun endTransparencyGroup() { calls.add(Call.PopGroup) }
}
