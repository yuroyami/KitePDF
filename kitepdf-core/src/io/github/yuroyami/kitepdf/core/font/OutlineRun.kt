package io.github.yuroyami.kitepdf.core.font

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteRawApi

/** One glyph of an [OutlineRun]. */
@KiteRawApi
public class PlacedGlyph(
    /** Its number in the font of the run. */
    public val gid: Int,
    /** Where its origin is on the line of the run, spacing and kerning included. */
    public val x: Double,
    /** How far above the line its origin is. Zero for all but marks and the like. */
    public val y: Double,
    /** How far the pen moves for it, spacing included. */
    public val advance: Double,
)

/** A run of text with its glyphs in a font that can be written to a file. */
@KiteRawApi
public class OutlineRun(
    public val font: OutlineFont,
    /** The font size, always positive. */
    public val fontSize: Double,
    /** From text space, where the baseline is the x axis and y runs up, to the space of the canvas. */
    public val textToDevice: KiteMatrix,
    public val glyphs: List<PlacedGlyph>,
) {
    /** The text of the run, in the order that its glyphs draw. */
    public val text: String get() = glyphs.joinToString("") { font.textOf(it.gid) }
}

/**
 * The fonts of a document that a canvas writes, filled by the runs it draws. Runs of one face share
 * a font, so a document has about as many as it had before.
 *
 * Text in a host font has no outlines. It gets them from [hostOutlines], as
 * [KiteCanvas.hostGlyphOutline][io.github.yuroyami.kitepdf.core.render.KiteCanvas.hostGlyphOutline]
 * gives them, then from the bundled faces of the standard 14 fonts. A character that neither has
 * keeps its place and its text and draws nothing.
 */
@KiteRawApi
public class OutlineFonts(private val hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null) {

    private data class Key(val name: String, val family: KiteFontFamily, val bold: Boolean, val italic: Boolean, val unitsPerEm: Int)

    private val open = HashMap<Key, OutlineFont>()
    private val all = ArrayList<OutlineFont>()
    private val asked = HashMap<Pair<String, FontSpec>, KitePath?>()

    /** Every font so far, in the order of their first use. */
    public val fonts: List<OutlineFont> get() = all

    /**
     * Puts the glyphs of one `drawGlyphs` call into a font and says where each goes. The parameters
     * are those of [KiteCanvas.drawGlyphs][io.github.yuroyami.kitepdf.core.render.KiteCanvas.drawGlyphs].
     * Null for a run without glyphs and for one of size zero. An advance or an offset of a damaged font
     * that is no finite number counts as 0, so that the rest of the run keeps its place.
     *
     * A glyph that [OutlineFont.holds] is false for draws nothing in the font, so its outline has to go
     * into the document as a path.
     */
    public fun place(glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean, fontSpec: FontSpec, textToDevice: KiteMatrix): OutlineRun? {
        if (glyphs.isEmpty() || fontSize == 0.0 || !fontSize.isFinite()) return null
        val units = if (hasOutlines) unitsPerEm else 1000
        val font = fontFor(fontSpec, units, glyphs.size)
        val scale = fontSize / units
        // Outside what an OpenType font can say, the outlines go in at 1000 units.
        val fit = if (font.unitsPerEm == units) 1.0 else font.unitsPerEm.toDouble() / units
        // A negative size turns the text by half a turn, which a format with positive sizes says in the matrix.
        val sign = if (fontSize < 0) -1.0 else 1.0
        var pen = 0.0
        val placed = glyphs.map { g ->
            val outline = if (hasOutlines) g.outline else hostOutline(g.text, fontSpec)
            val gid = font.glyph(if (fit == 1.0) outline else outline?.scaled(fit), g.advanceWidth, g.text)
            val advance = (g.advanceWidth * fontSize / 1000.0).orZero() + g.advanceAdjust.orZero()
            val x = pen + if (hasOutlines) (g.xOffset * scale).orZero() else 0.0
            val y = if (hasOutlines) (g.yOffset * scale).orZero() else 0.0
            pen += advance
            PlacedGlyph(gid, x * sign, y * sign, advance * sign)
        }
        return OutlineRun(font, fontSize * sign, if (sign > 0) textToDevice else textToDevice.concat(KiteMatrix(-1.0, 0.0, 0.0, -1.0, 0.0, 0.0)), placed)
    }

    private fun fontFor(spec: FontSpec, units: Int, glyphs: Int): OutlineFont {
        val key = Key(spec.name, spec.family, spec.bold, spec.italic, units)
        open[key]?.takeIf { it.hasRoomFor(glyphs) }?.let { return it }
        // A subset prefix of a PDF, ABCDEF+, is not a part of the name (ISO 32000-1, 9.6.4).
        val name = spec.name.replace(SUBSET, "").substringBefore('-').trim().ifEmpty {
            when (spec.family) {
                KiteFontFamily.Serif -> "Kite Serif"
                KiteFontFamily.SansSerif -> "Kite Sans"
                KiteFontFamily.Monospace -> "Kite Mono"
            }
        }
        return OutlineFont(if (units in 16..16384) units else 1000, name, spec.bold, spec.italic).also { open[key] = it; all.add(it) }
    }

    /**
     * The outline of [text] in a host font, 1000 units to the em with y up, from the first source that
     * has one. A canvas that answers `hostGlyphOutline` with it strokes and shades the same letters that it writes.
     */
    public fun hostOutline(text: String, spec: FontSpec): KitePath? {
        if (text.isBlank()) return null
        return asked.getOrPut(text to spec) { hostOutlines?.invoke(text, spec) ?: standardFaceOutline(text, spec) }
    }

    private fun KitePath.scaled(by: Double): KitePath = KitePath(segments.map { s ->
        when (s) {
            is KitePath.Segment.MoveTo -> KitePath.Segment.MoveTo(s.x * by, s.y * by)
            is KitePath.Segment.LineTo -> KitePath.Segment.LineTo(s.x * by, s.y * by)
            is KitePath.Segment.QuadTo -> KitePath.Segment.QuadTo(s.x1 * by, s.y1 * by, s.x2 * by, s.y2 * by)
            is KitePath.Segment.CurveTo -> KitePath.Segment.CurveTo(s.x1 * by, s.y1 * by, s.x2 * by, s.y2 * by, s.x3 * by, s.y3 * by)
            KitePath.Segment.Close -> s
        }
    })

    private fun Double.orZero(): Double = if (isFinite()) this else 0.0

    private companion object {
        val SUBSET = Regex("^[A-Z]{6}\\+")
    }
}
