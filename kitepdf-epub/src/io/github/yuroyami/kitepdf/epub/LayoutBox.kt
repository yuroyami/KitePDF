package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.svg.SvgImage

import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.CssColor
import io.github.yuroyami.kitepdf.epub.css.DecorationLine
import io.github.yuroyami.kitepdf.epub.css.ObjectFit
import io.github.yuroyami.kitepdf.epub.css.TextOrientation
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.KiteLineEnd
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * The CSS box tree the layout engine positions and paints. Unlike a flat
 * block list, it preserves nesting so a container's background, border and
 * padding wrap all its descendants.
 *
 * Coordinates are filled by [BoxLayout] in *document space*: x grows right from
 * the page content-left edge (0..contentWidth), y grows DOWN from the top of the
 * whole document flow (across all pages). (x, y) is the border-box top-left.
 */
internal sealed class LayoutBox {
    abstract val style: ComputedStyle

    var x: Double = 0.0
    var y: Double = 0.0
    var borderBoxWidth: Double = 0.0
    var borderBoxHeight: Double = 0.0

    /** What the source element says this content IS; null when it says nothing. */
    var semantics: BoxSemantics? = null

    /** For a float or an absolute box in a block's text: whether white space stands on either side of it there, which copied text keeps (#1192). */
    var spaceBefore: Boolean = false
    var spaceAfter: Boolean = false

    /** For an absolute box with no `top` or `bottom`: its top margin, which its static position, where it reads, stands above (#1170). */
    var staticMargin: Double? = null

    /** For an item of a flex or a grid container: the width that its percentages count from, which is not the width it is laid out at (#838). */
    var itemRoom: Double? = null

    /** The target of an inline `<a href>` this block was lifted out of (#214). */
    var linkHref: String? = null

    /** The facts of an `<iframe>` or an HTML `<object>` that this box stands for, else null (#40). */
    var embed: EmbedInfo? = null

    /** The element this box stands for, so a tap finds the element a script listens on; null for an anonymous box (#41). */
    var source: KiteXmlNode.Element? = null

    /** `html` or `body` for the box of the document's own element of that name, whose background the page may take (#1174). */
    var pageElement: String? = null

    /** True when the page paints the background of this box, so the box does not (CSS Backgrounds 3, 2.11.1; #1174). */
    var backgroundOnPage: Boolean = false

    /** When the background and border of this box paint, from [Paginator] (#172). */
    var decoRank: Int = 0

    /** The last paint rank of this box's own group, for a box that paints as one group, else -1 (#28). */
    var lastRank: Int = -1

    /**
     * True when the layout starts a page at this box: a set of columns taller than a page does,
     * so that each page holds whole columns (#34).
     */
    var forcedBreakBefore: Boolean = false

    /** True for a block whose content the layout moved into columns (#34). */
    var inColumns: Boolean = false

    /**
     * True when this box paints through an effect: a transparency group for an [ComputedStyle.opacity]
     * below 1, a clip for [ComputedStyle.clipsOverflow], or a [ComputedStyle.transform]. Such a box
     * paints as one group (#28).
     */
    val hasEffects: Boolean get() = this !is TextBlockBox && (style.opacity < 1.0 || style.clipsOverflow || style.transform != null)

    val bottom: Double get() = y + borderBoxHeight
}

/** A block container: stacks [children] vertically (block formatting context). */
internal class BlockBox(
    override val style: ComputedStyle,
    val children: List<LayoutBox>,
) : LayoutBox() {
    // Table-cell grid placement (only meaningful when this box is a cell).
    var colspan: Int = 1
    var rowspan: Int = 1
    var gridRow: Int = 0
    var gridCol: Int = 0

    /**
     * Anchor ids reachable at this box: the element's own `id` (plus legacy
     * `<a name>`) and the ids of its INLINE descendants, which get no box of
     * their own. Drives href-fragment -> page navigation.
     */
    val anchors = ArrayList<String>()

    /** The marker of a list item whose first line is inside a child block, beside which the layout puts it (#1214). */
    var marker: String? = null
    var markerColor: CssColor = CssColor.BLACK

    /** Whether the page itself holds the box, so that a share of a height in it is of the page (CSS 2.1, 10.5). */
    var onPage = false

    /** The border-box height that what is in the box asks for, whatever height the box has. */
    var naturalHeight = 0.0

    /** The rules between this block's columns, one box each with a left border, when it has columns (#34). */
    val columnRules = ArrayList<BlockBox>()
}

/**
 * A block that directly holds inline content, an inline formatting context.
 * Anonymous ones (from mixed block+inline content) reuse the parent's style for
 * text but carry no box decorations. [marker] is a list-item bullet/number.
 */
internal class TextBlockBox(
    override val style: ComputedStyle,
    val runs: List<InlineRun>,
    val marker: String? = null,
    val markerColor: CssColor = CssColor.BLACK,
) : LayoutBox() {
    var lines: List<PositionedLine> = emptyList()
    /** The style of the first line, when the block has a `::first-line`, whose text is [InlineRun.firstLine] (#1188). */
    var firstLineStyle: ComputedStyle? = null
    /** Reader-origin source offset at which a fresh page begins, without changing the text. */
    var pageStartOffset: Int? = null
    /** The ids of the inline elements in the text, each with where in [runs] it starts, in code points (#1202, #1219). */
    var marks: List<Pair<String, Int>> = emptyList()
    /** The boxes in the text that can hold text of their own, in the order in which they read. */
    var inner: List<InnerBox> = emptyList()
    /** Where the block's text starts in its chapter's text, in code points, from [Paginator]. */
    var textStart: Int = 0
    /** False in a float or an absolute box, which are out of the flow (CSS 2.1, 9.3), from [Paginator]. */
    var inFlow: Boolean = true

    /** How many characters of the chapter's text the block holds itself, without those of its [inner] boxes. */
    val sourceLength: Int get() = lines.lastOrNull()?.let { it.sourceStart + it.sourceLength } ?: 0

    /** Where the character [at] of the block's own text is in its chapter's text. */
    fun chapterOffset(at: Int): Int {
        val before = innerUpTo(at)
        return textStart + at + if (before == 0) 0 else inner[before - 1].textEnd
    }

    /**
     * Gives [sink] where each stretch of the chapter's text in [line] starts. The text of an inner box,
     * which can be on another page, stands between two of them.
     */
    fun stretchesOf(line: PositionedLine, sink: (Int) -> Unit) {
        sink(chapterOffset(line.sourceStart))
        var i = innerUpTo(line.sourceStart)
        while (i < inner.size && inner[i].at < line.sourceStart + line.sourceLength) sink(chapterOffset(inner[i++].at))
    }

    /** How many of the [inner] boxes read before the character [at]. */
    private fun innerUpTo(at: Int): Int = if (inner.isEmpty()) 0 else -inner.binarySearch { if (it.at <= at) -1 else 1 } - 1
}

/**
 * A box in the text of a block: an inline-block that holds blocks (#840), a float or an absolute box
 * (#1192). It reads before the character [at] of that text, in code points.
 */
internal class InnerBox(val at: Int, val box: LayoutBox) {
    /** How many characters this box and the ones before it in the same block hold, from [Paginator]. */
    var textEnd: Int = 0
}

/** A block-level image, scaled to fit its content width. */
internal class ImageBox(
    override val style: ComputedStyle,
    val zipPath: String,
    /** Pre-parsed inline `<svg>` content; null for raster images / `.svg` file refs. */
    var svg: SvgImage? = null,
    /** Presentational `width`/`height` HTML attributes in px (CSS width/height wins over these). */
    val attrWidth: Double? = null,
    val attrHeight: Double? = null,
) : LayoutBox() {
    var image: KiteImageData? = null
    /** [svg] in its own size, which a layout starts from. [svg] then has the size that the layout gave it. */
    var ownSvg: SvgImage? = null
    /** The facts of a `<video>` or an `<audio>` element that this box stands for, else null (#29). */
    var media: MediaInfo? = null
    /** When the picture itself paints, after the background and border (#172). */
    var contentRank: Int = 0
    /** See [PositionedLine.readTop] and [PositionedLine.readOrder]. */
    var readTop: Double = 0.0
    var readOrder: Int = 0
    /** The ids inside an `<svg>` written in the chapter, which a link or an overlay can name (#523). */
    val anchors = ArrayList<String>()
    /** Physical image dimensions; the border box uses the layout's logical axes. */
    var drawWidth: Double = 0.0
    var drawHeight: Double = 0.0
}

/**
 * The border plus padding around an image's content box, on each logical side. Top and
 * bottom are the block sides and left and right the inline sides, as the box painter
 * reads them in both writing modes.
 */
internal class ImageInset(val blockStart: Double, val blockEnd: Double, val inlineStart: Double, val inlineEnd: Double)

internal fun imageInset(s: ComputedStyle): ImageInset = ImageInset(
    blockStart = s.borderTop.effective + s.paddingTopPt,
    blockEnd = s.borderBottom.effective + s.paddingBottomPt,
    inlineStart = s.borderLeft.effective + s.paddingLeftPt,
    inlineEnd = s.borderRight.effective + s.paddingRightPt,
)

/** A table box: a grid of [rows] with auto column widths plus `<col>` pins. */
internal class TableBox(
    override val style: ComputedStyle,
    val rows: List<TableRowBox>,
    /** Column index -> pinned width in points, from `<col>`/`<colgroup>` widths. */
    val colWidths: Map<Int, Double> = emptyMap(),
) : LayoutBox() {
    /** The ids that lead to the table's top edge (see [BlockBox.anchors]). */
    val anchors = ArrayList<String>()
}

/** One table row; its [cells] are block containers laid out at their column widths. */
internal class TableRowBox(
    override val style: ComputedStyle,
    val cells: List<BlockBox>,
    /** The ids of the row, and of the row group it starts (#1227). */
    val anchors: ArrayList<String> = ArrayList(0),
    /** False for the rows of a head or a foot beside a body, which take none of the height that their table has left (CSS Tables 3, 3.10). */
    val growing: Boolean = true,
) : LayoutBox()

/** One inline run positioned on a line: glyphs + paint + document-space left [x]. */
internal class PlacedRun(
    val glyphs: List<TextGlyph>,
    /** Mutable only for the post-layout `position:relative` shift pass. */
    var x: Double,
    val fontSize: Double,
    val fontSpec: FontSpec,
    val color: RgbColor,
    val baselineShift: Double = 0.0,
    val underline: DecorationLine? = null,
    /** True when [glyphs] carry embedded outlines; then [unitsPerEm] is the face's. */
    val hasOutlines: Boolean = false,
    val unitsPerEm: Int = 1000,
    /**
     * True for decoration runs that are not part of the reading text: a ruby
     * reading overlay. Text extraction and search skip them.
     */
    val isAnnotation: Boolean = false,
    /** Link target when the run is inside `<a href>` (see [InlineRun.href]). */
    val href: String? = null,
    val lineThrough: DecorationLine? = null,
    val overline: DecorationLine? = null,
    val backgroundColor: CssColor? = null,
    /** The box of an inline-block or of another inline element (#1466), which this run of no glyphs paints behind its text, with its padding and border (#840). */
    val box: InlineBox? = null,
    /** For a [box] run: where the border box's bottom edge is, up from the run's baseline, and how tall the border box is. */
    val boxBottom: Double = 0.0,
    val boxHeight: Double = 0.0,
    /** For a [box] run: whether the left and the right side of the box are on this line (#1466). */
    val boxLeft: Boolean = true,
    val boxRight: Boolean = true,
    /** The sides of the boxes around the text that stand right before the run and right after it, outermost first (#1466). */
    val opens: List<BoxSide> = emptyList(),
    val closes: List<BoxSide> = emptyList(),
    /** Includes justified spaces, even when no glyph is painted for them. */
    val paintWidth: Double = glyphs.sumOf { it.advanceWidth } * fontSize / 1000.0,
    /** The pronunciation of the element the run's text belongs to (see [InlineRun.speech]). */
    val speech: SpeechHint? = null,
    /** The ids of the elements around the run's text (see [InlineRun.ids]). */
    val ids: List<String> = emptyList(),
    /** The innermost element the run's text belongs to (see [InlineRun.element]). */
    val element: KiteXmlNode.Element? = null,
    /**
     * How many spaces the line has right before the run, and how wide they are together, so its
     * text can hold every space of preserved white space and the ones a line starts with (#576).
     */
    val spacesBefore: Int = 0,
    val spacesWidth: Double = 0.0,
    /** Which of the run's glyphs stand upright in vertical text (CSS Writing Modes 3, 5.1, #508). */
    val orientation: TextOrientation = TextOrientation.MIXED,
    /**
     * A tate-chu-yoko composition's glyphs at their own advances, which the painter sets upright and
     * side by side in the column's em; [glyphs] then hold the same glyphs spread over that em (#508).
     */
    val combined: List<TextGlyph>? = null,
    /**
     * Where each glyph's text starts in its block's text, in code points, or -1 for one the layout
     * added; null for a run with no text of the book. A page's text maps each char back to its
     * chapter through these, so a text range follows its words through a reflow (#944).
     */
    val sources: IntArray? = null,
    /** The alpha of [color] (#1231). */
    val alpha: Double = 1.0,
    /** False for `visibility: hidden` (see [InlineRun.visible]). */
    val visible: Boolean = true,
)

/**
 * An inline image placed on a line, parallel to [PlacedRun]: document-space
 * inline position [x], its physical draw size, and the decoded payload.
 * Its under edge sits [rise] above the line's baseline.
 */
internal class PlacedImage(
    /** Mutable only for the post-layout `position:relative` shift pass. */
    var x: Double,
    val width: Double,
    val height: Double,
    val image: KiteImageData?,
    val svg: SvgImage?,
    /** The `alt` text, for the reading order. Empty means decorative. */
    val alt: String? = null,
    val objectFit: ObjectFit = ObjectFit.FILL,
    /** The image's file in the archive; empty for an `<svg>` written in the chapter. */
    val zipPath: String = "",
    /** The `<img>` or `<svg>` element, in a chapter that scripts run in (see [InlineRun.element]). */
    val element: KiteXmlNode.Element? = null,
    /** False when the image's `image-rendering` asks for hard pixel edges (#936). */
    val smooth: Boolean = true,
    /** How far above the line's baseline the image's under edge sits, from its `vertical-align`, its border and the boxes around it (#840, #1203). */
    val rise: Double = 0.0,
    /** False for `visibility: hidden` (see [InlineRun.visible]). */
    val visible: Boolean = true,
    /** `opacity` of the picture's own box, which is no box of the page's effects (see [LayoutBox.hasEffects]). */
    val opacity: Double = 1.0,
    /** The style of the picture when it has a `transform`, which is no effect of the page's boxes either (#1463). */
    val moved: ComputedStyle? = null,
    /** Where the image stands in its block's text, in code points, or -1. */
    val source: Int = -1,
    /** The picture's own box, when it paints a background, a border or rounded corners around the image (#1203). */
    val frame: ImageBox? = null,
    /** The room before and after the image on its line, from the picture's margins, border and padding. */
    val before: Double = 0.0,
    val after: Double = 0.0,
    /** The target of the link around the image, or null (#1206). */
    val href: String? = null,
    /** The part of [before] and [after] that is margin. */
    val margins: Pair<Double, Double> = 0.0 to 0.0,
    /** The sides of the elements around the image that stand right beside it, outermost first, as [PlacedRun] has them. */
    val opens: List<BoxSide> = emptyList(),
    val closes: List<BoxSide> = emptyList(),
)

/** A formula placed on a line, its baseline on the line's, at document-space inline position [x] (#32). */
internal class PlacedMath(
    /** Mutable only for the post-layout `position:relative` shift pass. */
    var x: Double,
    val box: MathBox,
    val color: RgbColor,
    /** What the reading order says for the formula: its `alttext`, or a linear form of it. */
    val text: String,
    /** The alpha of [color] (#1231). */
    val alpha: Double = 1.0,
    /** False for `visibility: hidden` (see [InlineRun.visible]). */
    val visible: Boolean = true,
    /** The pronunciation and the ids of the elements around the formula, as [PlacedRun] has them (#1195). */
    val speech: SpeechHint? = null,
    val ids: List<String> = emptyList(),
    /** The target of the link around the formula, or null (#1206). */
    val href: String? = null,
)

/**
 * A float or an absolute box in the text of a line, which reads at [x] there (#1192). [before] says how the
 * text before it joins its own, and [after] how its own joins the text after it.
 */
internal class LineAside(
    val box: LayoutBox,
    /** Mutable as [PlacedRun.x] is. */
    var x: Double,
    val before: KiteLineEnd = KiteLineEnd.SPACE,
    val after: KiteLineEnd = KiteLineEnd.SPACE,
    /** Whether the text of its block starts with it. */
    val leads: Boolean = false,
)

/** A laid-out line inside a [TextBlockBox]; [yTop] is absolute document-down. */
internal class PositionedLine(
    /** Mutable for the marker of a list item around the block, which the item adds once it is laid out (#1214). */
    var runs: List<PlacedRun>,
    /** Mutable only for the post-layout `position:relative` shift pass. */
    var yTop: Double,
    val height: Double,
    val ascent: Double,
    /** Inline images on this line (bottom on the baseline). */
    val images: List<PlacedImage> = emptyList(),
    /** How many characters of its block's text the line stands for; reading positions count these (#434). */
    val sourceLength: Int = 0,
    /** How the layout broke the line, which copied text follows (#438). */
    val end: KiteLineEnd = KiteLineEnd.HARD,
    /** Formulas on this line, their baselines on the line's (#32). */
    val maths: List<PlacedMath> = emptyList(),
    /** Where the line's [sourceLength] characters start in its block's text, in code points (#944). */
    val sourceStart: Int = 0,
    /**
     * The inline-blocks on this line that hold blocks, in the line's visual order: each a block
     * formatting context of its own that the line placed as one cell, whose boxes and lines paint
     * and read with this line (CSS 2.1, 9.2.4; #840).
     */
    val blocks: List<BlockBox> = emptyList(),
    /** The floats and absolute boxes whose place is in this line's text, in the text's order (#1192). */
    var asides: List<LineAside> = emptyList(),
    /** The [InlineRun.origins] of the whole block's text, by code point, in a chapter that scripts run in (#1262). */
    val origins: IntArray? = null,
) {
    /** False when the floats beside the line at its real height leave it another width than it was set in. */
    var insetsHold: Boolean = true

    /** Every box that hangs on the line: its inline-blocks and its floats and absolute boxes. */
    val boxes: List<LayoutBox> get() = if (asides.isEmpty()) blocks else blocks + asides.map { it.box }

    /** Owning box + line index, filled after layout, for the paginator's widows/orphans. */
    var owner: TextBlockBox? = null
    var ownerIndex: Int = 0

    /** When this line paints, from [Paginator] (#172). */
    var paintRank: Int = 0

    /** The height the line reads at: its top, or the static position of the absolute box around it, from [Paginator] (#1170). */
    var readTop: Double = 0.0

    /** The place of the line among the lines and the block images of the document, from [Paginator]. */
    var readOrder: Int = 0
    /** Reader-origin page boundary, stronger than a paragraph's orphan/widow preference. */
    var readerPageStart: Boolean = false
}

/** A box below this height, in points, that cuts what flows over shows no text: it holds words for screen readers. */
internal const val HAIRLINE = 2.0
