package io.github.yuroyami.kitepdf.writer

/**
 * A font of the app that the value of a form field or a free text draws in (#1092):
 * [PdfEditor.setTextFieldValue], [PdfEditor.setChoiceValue], [PdfEditor.importFormData] and
 * [PdfNewAnnotation.FreeText] take one. The editor embeds the glyphs that it draws.
 *
 * An [EmbeddedFont] draws one glyph a character, in the order of the string, which is right for Latin,
 * Cyrillic, Greek and CJK text. Arabic, Hebrew, Indic and Thai text needs the `ShapedFont` of the
 * `kitepdf` module, which joins, places and orders the letters.
 */
public interface PdfTextFont {
    /** The font program that the document embeds. */
    public val embeddedFont: EmbeddedFont

    /** The glyphs of the line [text] in this font, in the order they stand on the page. */
    public fun layOut(text: String): PdfGlyphLine
}

/**
 * One line that a [PdfTextFont] laid out: its [glyphs] and its [width], in thousandths of an em.
 * [actualText] and [whenAmbiguous] are as in [ContentStreamBuilder.showGlyphs].
 */
public class PdfGlyphLine(
    public val glyphs: List<PdfGlyph>,
    public val width: Double,
    public val actualText: String? = null,
    public val whenAmbiguous: Boolean = false,
)

/** A [PdfTextFont] with the glyphs that an editor drew in it, for the subset to hold. */
internal class FieldFont(val font: PdfTextFont, val usage: EmbeddedFontUsage) {

    fun width(text: String, size: Double): Double = if (text.isEmpty()) 0.0 else font.layOut(text).width * size / 1000.0

    /**
     * Whether the font has every letter of [text]: glyph 0 is the box or the empty glyph that stands for
     * a missing one (ISO 32000-1, 9.7.6.3). A character that has no form of its own, such as a joiner, may be missing.
     */
    fun draws(text: String): Boolean = PdfText.spaced(text).split('\n').all { line ->
        line.isEmpty() || font.layOut(line).glyphs.none { g -> g.gid == 0 && g.text.any { it.category != CharCategory.FORMAT && it.category != CharCategory.CONTROL } }
    }

    /** Writes the `Tf` of this font as the resource [name] and the `TJ` of [text], in the text object that [out] has open. */
    fun show(text: String, name: String, size: Double, color: String, out: io.github.yuroyami.kitepdf.core.ByteArrayBuilder) {
        val line = font.layOut(text)
        val drawn = ContentStreamBuilder({ name }, embeddedResolver = { EmbeddedBinding(name, it, usage) })
        drawn.setFont(font.embeddedFont, size)
        drawn.raw(color)
        drawn.showGlyphs(line.glyphs, line.actualText, line.whenAmbiguous)
        out.append(drawn.toByteArray())
    }
}
