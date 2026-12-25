package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.OutlineFonts

/** What the text of a drawing becomes when it is written as SVG. */
public enum class SvgTextMode {
    /** Shapes: each glyph once, used wherever it stands. It looks the same in every program, and it is no text. */
    Outlines,

    /**
     * Shapes, as [Outlines], with the text over them in an invisible `<text>`, so that a browser
     * selects, searches and copies it. For most pages that go on a web site.
     */
    OutlinesWithText,

    /**
     * Real `<text>` in fonts that the file carries, made from the glyphs of the drawing. Browsers draw
     * it. librsvg, Inkscape and most programs that are not browsers ignore a font in the file, and
     * draw the text in another one.
     */
    Text,
}

/** The unit of the width and the height of an SVG image that is written. */
public enum class SvgUnit(internal val suffix: String) {
    /** `width="612pt"`: the size that the page has on paper. */
    Points("pt"),

    /**
     * `width="612"`: one CSS pixel for each unit of the page. That is a point in most formats, so the image has
     * three quarters of the size on paper. The page of an SVG has CSS pixels already and keeps its size.
     */
    Pixels(""),
}

/**
 * How [toSvg] and [SvgCanvas] write a drawing.
 *
 * @property text what text becomes.
 * @property unit the unit of the size of the image.
 * @property pixelsPerPoint how fine the few parts are that SVG cannot say, such as a mesh of colours, and
 *   that become pixels. 72 pixels to the inch for each unit of it.
 * @property jpegQuality null keeps every image without loss: a JPEG as the bytes it came in, others as
 *   PNG. From 1 to 100, an image that is no JPEG yet becomes one of this quality where that is smaller.
 * @property compressed writes `.svgz`, which is the same markup in gzip.
 * @property links puts an `<a>` over each link of the page that has an address. [SvgCanvas] knows no links.
 * @property hostOutlines the outlines of text in a font that the document names and does not hold:
 *   1000 units to the em, y up. Null, for a text or as a whole, takes the bundled faces of the
 *   standard 14 fonts.
 */
public class SvgOptions(
    public val text: SvgTextMode = SvgTextMode.Outlines,
    public val unit: SvgUnit = SvgUnit.Points,
    public val pixelsPerPoint: Double = 3.0,
    public val jpegQuality: Int? = null,
    public val compressed: Boolean = false,
    public val links: Boolean = false,
    public val hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null,
) {
    init {
        require(pixelsPerPoint > 0.0 && pixelsPerPoint <= 100.0) { "pixelsPerPoint is $pixelsPerPoint, and it has to be above 0 and at most 100" }
        require(jpegQuality == null || jpegQuality in 1..100) { "jpegQuality is $jpegQuality, and it has to be from 1 to 100" }
    }

    /** The outlines of host text, from the caller or the bundled faces. One of these for each image keeps what it asked for. */
    internal fun outlines(): (text: String, spec: FontSpec) -> KitePath? = OutlineFonts(hostOutlines)::hostOutline
}
