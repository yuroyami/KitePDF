package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.rectangleBounds

/**
 * Draws nothing and notes where the links of an SVG are (#433): the box of what each `<a>` with
 * an `href` draws, and the box of what each element with an `id` draws, cut by the clips open at
 * the time. The walk opens and closes each such element around its content.
 *
 * It also keeps the text the SVG draws, each run with the ids of the elements around it (#523).
 * A run that a clip hides is not kept, nor one inside a pattern tile, which repeats it as paint.
 */
internal class SvgLinkCanvas : KiteCanvas {
    val links = ArrayList<Pair<String, KiteRectangle>>()
    val ids = HashMap<String, KiteRectangle>()
    val texts = ArrayList<SvgTextRun>()

    /** The elements that the walk passes, for the reading order (#1390). */
    val reading = SvgReadingPass()

    /** Which characters of a `<text>` the next glyphs are, while the walk draws one. */
    var order: SvgTextOrder? = null

    /** How many pattern tiles the walk is inside. */
    var tiles = 0

    private class Marked(val href: String?, val id: String?) {
        var linkBox: KiteRectangle? = null
        var idBox: KiteRectangle? = null
    }
    private val marked = ArrayList<Marked>()
    // The box of each open clip, cut by the ones outside it. Null is empty.
    private val clips = ArrayList<KiteRectangle?>()

    fun open(href: String?, id: String?) {
        marked += Marked(href, id)
    }

    fun close() {
        val m = marked.removeLastOrNull() ?: return
        m.href?.let { href -> m.linkBox?.let { links += href to it } }
        m.id?.let { id -> m.idBox?.let { ids.getOrPut(id) { it } } }
    }

    /** Leaves the element that [reading] entered last. One that drew nothing takes [area], its own shape, for its place. */
    fun leave(area: () -> KiteRectangle?) {
        if (reading.isBare) shown(area())?.let(reading::drew)
        reading.leave()
    }

    /** [box] cut by the open clips, or null when they hide all of it. */
    private fun shown(box: KiteRectangle?): KiteRectangle? {
        box ?: return null
        return if (clips.isEmpty()) box else clips.last()?.let { cut(box, it) }
    }

    /** Adds [box] to the innermost open link and to every open element with an id. */
    private fun mark(box: KiteRectangle?) {
        val shown = shown(box) ?: return
        reading.drew(shown)
        var linked = false
        for (i in marked.indices.reversed()) {
            val m = marked[i]
            if (m.href != null && !linked) {
                m.linkBox = m.linkBox?.union(shown) ?: shown
                linked = true
            }
            if (m.id != null) m.idBox = m.idBox?.union(shown) ?: shown
        }
    }

    private fun cut(a: KiteRectangle, b: KiteRectangle): KiteRectangle? =
        KiteRectangle(maxOf(a.left, b.left), maxOf(a.bottom, b.bottom), minOf(a.right, b.right), minOf(a.top, b.top))
            .takeIf { it.left <= it.right && it.bottom <= it.top }

    override fun beginPage(widthPt: Double, heightPt: Double, deviceCtm: KiteMatrix) {}
    override fun endPage() {}

    override fun fillPath(path: KitePath, ctm: KiteMatrix, color: RgbColor, evenOdd: Boolean, alpha: Double, blendMode: KiteBlendMode) =
        mark(path.rectangleBounds(ctm))

    // A stroke reaches half its width past the path on each side.
    override fun strokePath(
        path: KitePath, ctm: KiteMatrix, color: RgbColor, lineWidth: Double, alpha: Double, blendMode: KiteBlendMode,
        dashArray: List<Double>?, dashPhase: Double, lineCap: Int, lineJoin: Int, miterLimit: Double,
    ) {
        val box = path.rectangleBounds() ?: return
        val half = lineWidth.coerceAtLeast(0.0) / 2
        mark(rectangle(box.left - half, box.bottom - half, box.right + half, box.top + half).rectangleBounds(ctm))
    }

    // Each glyph's advance, from 0.2 em below the baseline to 0.8 em above it, as text boxes are.
    override fun drawGlyphs(
        glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean,
        fontSpec: FontSpec, textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
    ) {
        var advance = 0.0
        for (g in glyphs) advance += g.advanceWidth * fontSize / 1000.0 + g.advanceAdjust
        val box = rectangle(0.0, -fontSize * 0.2, advance, fontSize * 0.8).rectangleBounds(textToDevice)
        mark(box)
        if (tiles == 0 && box != null && shown(box) != null) {
            texts += SvgTextRun(glyphs, fontSize, textToDevice, box, marked.mapNotNull { it.id }, order).also(reading::text)
        }
    }

    override fun drawImage(image: KiteImageData, ctm: KiteMatrix, alpha: Double) = mark(rectangle(0.0, 0.0, 1.0, 1.0).rectangleBounds(ctm))

    override fun pushClip(path: KitePath, ctm: KiteMatrix, evenOdd: Boolean) {
        val box = path.rectangleBounds(ctm)
        clips += when {
            clips.isEmpty() -> box
            box == null -> null
            else -> clips.last()?.let { cut(box, it) }
        }
    }

    override fun popClip() {
        clips.removeLastOrNull()
    }

    private fun rectangle(left: Double, bottom: Double, right: Double, top: Double): KitePath =
        KitePath.Builder().apply { rectangle(left, bottom, right - left, top - bottom) }.build()
}
