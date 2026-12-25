package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteGradientSpread
import io.github.yuroyami.kitepdf.core.render.RgbColor

/**
 * What fills a path, a stroke or text (ECMA-388, 13). Every number is in points on the page, from the
 * top left with y down, whatever the brush fills. [transform] changes that space for the brush alone.
 */
public sealed class XpsBrush {
    /** From 0, which draws nothing, to 1. */
    public abstract val opacity: Double
    public abstract val transform: KiteMatrix?

    /** One colour. */
    public class Solid(public val color: RgbColor, override val opacity: Double = 1.0) : XpsBrush() {
        override val transform: KiteMatrix? get() = null
    }

    /**
     * Colours along the line from ([x0], [y0]) to ([x1], [y1]).
     *
     * @param linearLight whether colours mix as light does, in scRGB, in place of the usual sRGB.
     */
    public class LinearGradient(
        public val x0: Double, public val y0: Double, public val x1: Double, public val y1: Double,
        public val stops: List<XpsGradientStop>,
        public val spread: KiteGradientSpread = KiteGradientSpread.Pad,
        public val linearLight: Boolean = false,
        override val opacity: Double = 1.0,
        override val transform: KiteMatrix? = null,
    ) : XpsBrush() { init { requireStops(stops) } }

    /** Colours from the point ([focusX], [focusY]) out to the ellipse around ([centerX], [centerY]). */
    public class RadialGradient(
        public val centerX: Double, public val centerY: Double, public val radiusX: Double, public val radiusY: Double,
        public val stops: List<XpsGradientStop>,
        public val focusX: Double = centerX, public val focusY: Double = centerY,
        public val spread: KiteGradientSpread = KiteGradientSpread.Pad,
        public val linearLight: Boolean = false,
        override val opacity: Double = 1.0,
        override val transform: KiteMatrix? = null,
    ) : XpsBrush() {
        init {
            requireStops(stops)
            require(radiusX > 0 && radiusY > 0) { "A radial gradient needs radii above 0, not $radiusX and $radiusY" }
        }
    }

    /**
     * A picture, once or as tiles.
     *
     * @param viewport where one tile goes on the page.
     * @param viewbox the part of the picture that fills a tile, in its pixels, or null for all of it.
     */
    public class Image(
        public val image: XpsImage,
        public val viewport: KiteRectangle,
        public val viewbox: KiteRectangle? = null,
        public val tile: XpsTileMode = XpsTileMode.None,
        override val opacity: Double = 1.0,
        override val transform: KiteMatrix? = null,
    ) : XpsBrush() { init { requireBox(viewport); viewbox?.let(::requireBox) } }

    /**
     * A drawing of its own, once or as tiles.
     *
     * @param viewbox the part of the drawing that fills a tile, in points of the drawing.
     * @param viewport where one tile goes on the page.
     */
    public class Visual(
        public val viewbox: KiteRectangle,
        public val viewport: KiteRectangle,
        public val tile: XpsTileMode = XpsTileMode.None,
        override val opacity: Double = 1.0,
        override val transform: KiteMatrix? = null,
        internal val draw: XpsPageScope.() -> Unit,
    ) : XpsBrush() { init { requireBox(viewport); requireBox(viewbox) } }

    /** A brush in the resource dictionary of one page, as [XpsPageScope.shared] gives it. */
    internal class Shared(val page: XpsPageDraft, val key: String, val brush: XpsBrush) : XpsBrush() {
        override val opacity: Double get() = brush.opacity
        override val transform: KiteMatrix? get() = brush.transform
    }

    public companion object {
        /** Opaque black. */
        public val Black: XpsBrush = Solid(RgbColor.BLACK)

        private fun requireStops(stops: List<XpsGradientStop>) = require(stops.size >= 2) { "A gradient needs two colours or more, not ${stops.size}" }

        private fun requireBox(box: KiteRectangle) {
            val b = box.normalized()
            require(b.width > 0 && b.height > 0 && (b.width + b.height + b.left + b.bottom).isFinite()) { "A viewbox or viewport needs a width and a height above 0, not $box" }
        }
    }
}

/** The [color] of a gradient at [offset], from 0 to 1 along it, with an [alpha] of its own. */
public class XpsGradientStop(public val offset: Double, public val color: RgbColor, public val alpha: Double = 1.0) {
    init { require(offset in 0.0..1.0) { "The offset of a gradient stop goes from 0 to 1, not $offset" } }
}

/** How a brush goes on past its first tile (ECMA-388, 13.4.2). */
public enum class XpsTileMode {
    /** One tile, and nothing around it. */
    None,
    Tile,

    /** Every second column is a mirror image. */
    FlipX,

    /** Every second row is a mirror image. */
    FlipY,

    /** Both. */
    FlipXY,
}

/** The end of a line or of a dash. */
public enum class XpsLineCap { Flat, Square, Round, Triangle }

/** The corner of a line. */
public enum class XpsLineJoin { Miter, Bevel, Round }

/**
 * How the outline of a path is drawn (ECMA-388, 11.1).
 *
 * @param width in points.
 * @param dashes the lengths of a dash and the gap after it, in points, over and over. An odd number
 *   of them runs twice. Null or empty for a solid line.
 * @param dashOffset how far into the dashes the line starts, in points.
 * @param miterLimit how long the point of a sharp corner may be, in line widths, from 1 up.
 */
public class XpsStroke(
    public val brush: XpsBrush,
    public val width: Double = 1.0,
    public val dashes: List<Double>? = null,
    public val dashOffset: Double = 0.0,
    public val startCap: XpsLineCap = XpsLineCap.Flat,
    public val endCap: XpsLineCap = startCap,
    public val dashCap: XpsLineCap = startCap,
    public val join: XpsLineJoin = XpsLineJoin.Miter,
    public val miterLimit: Double = 10.0,
) {
    /** A line of one [color], with [cap] at each of its ends and those of its dashes. */
    public constructor(
        color: RgbColor, width: Double = 1.0, dashes: List<Double>? = null, cap: XpsLineCap = XpsLineCap.Flat, join: XpsLineJoin = XpsLineJoin.Miter,
        miterLimit: Double = 10.0,
    ) : this(XpsBrush.Solid(color), width, dashes, startCap = cap, join = join, miterLimit = miterLimit)

    init {
        require(width > 0.0 && width.isFinite()) { "A line needs a width above 0, not $width" }
        require(miterLimit >= 1.0) { "A miter limit starts at 1, not $miterLimit" }
        require(dashes == null || dashes.all { it >= 0.0 && it.isFinite() }) { "A dash cannot be shorter than 0" }
    }
}

/** Where a link or an entry of the outline leads. */
public sealed class XpsLink {
    /** An address outside the document, with its scheme, such as `https://example.org`. */
    public class Address(public val uri: String) : XpsLink() {
        init { require(SCHEME.containsMatchIn(uri)) { "$uri is not an address with a scheme, such as https://" } }
    }

    /** The top of page number [index], counted from 0 over the whole file. */
    public class Page(public val index: Int) : XpsLink() {
        init { require(index >= 0) { "There is no page $index" } }
    }

    /** The place that has the name [name]: a page, or something drawn on one. */
    public class Name(public val name: String) : XpsLink() {
        init { requireXpsName(name) }
    }

    internal class Entry(val page: XpsPageEntry, val name: String?) : XpsLink()

    private companion object {
        val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.")
    }
}

/** One line of the outline, with the lines under it. */
public class XpsOutlineItem(
    public val title: String,
    /** Where it leads. A line without a target of its own leads where the first line under it does, because XPS asks for one. */
    public val target: XpsLink?,
    public val children: List<XpsOutlineItem> = emptyList(),
)

/** How text is made bolder or slanted when its font has no such face (ECMA-388, 12.1.5). */
public enum class XpsStyleSimulation(internal val markup: String?) {
    None(null), Bold("BoldSimulation"), Italic("ItalicSimulation"), BoldItalic("BoldItalicSimulation"),
    ;
    internal val isBold: Boolean get() = this == Bold || this == BoldItalic
}

/**
 * One glyph that the caller has shaped, for [XpsPageScope.glyphs]. All lengths are in thousandths of
 * the font size, as a shaper gives them for a font of 1000 units.
 *
 * @param gid its number in the font.
 * @param text the characters that it stands for. A ligature has several. When several glyphs stand
 *   for one piece of text, the first has the text and the others have none.
 * @param advance how far the next glyph is, in the direction of the text.
 * @param xOffset how far to move this glyph alone, in the direction of the text.
 * @param yOffset how far to raise this glyph alone.
 */
public class XpsGlyph(
    public val gid: Int,
    public val text: String,
    public val advance: Double,
    public val xOffset: Double = 0.0,
    public val yOffset: Double = 0.0,
)

/** What a part of a page is for a reader that goes through it in order (ECMA-388, 16.1). */
public enum class XpsBlock(internal val tag: String) {
    Section("SectionStructure"),
    Paragraph("ParagraphStructure"),
    Figure("FigureStructure"),
    List("ListStructure"),
    ListItem("ListItemStructure"),
    Table("TableStructure"),
    TableRow("TableRowStructure"),
    TableCell("TableCellStructure"),

    /** What repeats at the top of each page. */
    Header("StoryFragment"),

    /** What repeats at the bottom of each page. */
    Footer("StoryFragment"),
}

/** The name of an element: a letter or `_`, then letters, digits, marks and `_` (ECMA-388, 14.5). */
internal fun requireXpsName(name: String) {
    require(name.isNotEmpty() && (name[0].isLetter() || name[0] == '_') && name.all(::isXpsNameCharacter)) {
        "\"$name\" is not a name for XPS: it takes a letter first, then letters, digits and _"
    }
}

internal fun isXpsNameCharacter(c: Char): Boolean =
    c.isLetterOrDigit() || c == '_' || c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.COMBINING_SPACING_MARK
