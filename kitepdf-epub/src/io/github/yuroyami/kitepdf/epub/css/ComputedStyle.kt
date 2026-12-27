package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.render.RgbColor

internal enum class Display { BLOCK, INLINE, INLINE_BLOCK, LIST_ITEM, NONE, TABLE, TABLE_ROW, TABLE_CELL, TABLE_ROW_GROUP, TABLE_HEADER_GROUP, TABLE_FOOTER_GROUP, FLEX, GRID }
/** START and END follow the text direction. LEFT and RIGHT never flip (#169). */
internal enum class TextAlign { START, END, LEFT, RIGHT, CENTER, JUSTIFY }
internal enum class WhiteSpaceMode { NORMAL, PRE, NOWRAP, PRE_WRAP, PRE_LINE }
internal enum class GenericFont { SERIF, SANS, MONO }
/** The values of `vertical-align`. [LENGTH] raises the box by [ComputedStyle.raisePt], from a length or a percentage. */
internal enum class CssVAlign { BASELINE, SUPER, SUB, TOP, MIDDLE, BOTTOM, TEXT_TOP, TEXT_BOTTOM, LENGTH }
internal enum class ListType { DISC, CIRCLE, SQUARE, DECIMAL, LOWER_ROMAN, UPPER_ROMAN, LOWER_ALPHA, UPPER_ALPHA, NONE }
internal enum class Direction { LTR, RTL }

/** `line-height: normal`, as a factor of the font size. */
internal const val NORMAL_LINE_HEIGHT = 1.4

/** The values of `unicode-bidi` (CSS Writing Modes 3, 2.2). */
internal enum class UnicodeBidi { NORMAL, EMBED, ISOLATE, BIDI_OVERRIDE, ISOLATE_OVERRIDE, PLAINTEXT }
internal enum class CssPosition { STATIC, RELATIVE, ABSOLUTE, FIXED }
internal enum class ObjectFit { FILL, CONTAIN, COVER }
internal enum class WritingMode { HORIZONTAL, VERTICAL_RL, VERTICAL_LR }
internal enum class CssFloat { NONE, LEFT, RIGHT }
internal enum class CssClear { NONE, LEFT, RIGHT, BOTH }
internal enum class TextTransform { NONE, UPPERCASE, LOWERCASE, CAPITALIZE }

/** `word-break` (CSS Text 3, 5.2). BREAK_WORD is the legacy keyword that acts as `overflow-wrap: anywhere`. */
internal enum class WordBreak { NORMAL, BREAK_ALL, KEEP_ALL, BREAK_WORD }

/** The end of its line that a text field shows: the start, or the end while the reader types into it (#1423). */
internal enum class FieldLine { START, END }

/**
 * `line-break` (CSS Text 3, 5.3): how strictly CJK text keeps its small kana, marks and punctuation
 * off the start of a line. AUTO takes the STRICT rule, as Unicode's line breaking does by default.
 */
internal enum class LineBreak { AUTO, LOOSE, NORMAL, STRICT, ANYWHERE }

/**
 * `text-orientation` (CSS Writing Modes 3, 5.1): in vertical text, MIXED stands CJK characters
 * upright and turns the rest sideways, UPRIGHT stands every character up, SIDEWAYS turns them all.
 */
internal enum class TextOrientation { MIXED, UPRIGHT, SIDEWAYS }

/**
 * The `border-style` of one edge. Where two collapsed table borders of the same width
 * meet, the visible style listed first wins (CSS 2.1, 17.6.2.1).
 */
internal enum class BorderStyle { NONE, HIDDEN, DOUBLE, SOLID, DASHED, DOTTED, RIDGE, OUTSET, GROOVE, INSET }

/** One border edge. Painted only when [visible] (`border-style` not none/hidden). */
internal class Edge(val width: Double, val color: RgbColor, val style: BorderStyle, val alpha: Double = 1.0) {
    /** Whether the edge occupies space and paints. */
    val visible: Boolean get() = style != BorderStyle.NONE && style != BorderStyle.HIDDEN

    /** Width that actually occupies space and paints. */
    val effective: Double get() = if (visible) width else 0.0

    companion object {
        val NONE = Edge(0.0, RgbColor(0.0, 0.0, 0.0), BorderStyle.NONE)
    }
}

/** A colour and its alpha, 0 for `transparent` (CSS Color 4, 4.2 and 6.4; #253, #1231). */
internal data class CssColor(val color: RgbColor, val alpha: Double = 1.0) {
    companion object {
        val BLACK = CssColor(RgbColor(0.0, 0.0, 0.0))
    }
}

/**
 * One decoration line and the element that draws it. CSS Text Decoration 3 keeps that
 * element's colour across its descendants (2.3), and one thickness and position on each
 * line (2.5), so the line takes its size from that element too (#271). [raised] is true
 * when that element has its own `vertical-align`: its lines then follow its shifted text.
 */
internal data class DecorationLine(
    val color: RgbColor,
    val sizePt: Double,
    val raised: Boolean = false,
    /** The decorating element's `text-underline-position`; a descendant's own value does not move the line. */
    val position: UnderlinePosition = UnderlinePosition.AUTO,
    val alpha: Double = 1.0,
)

/**
 * `text-underline-position` or `-epub-text-underline-position` (CSS Text Decoration 3, 3.4, #508).
 * [under] sets the line below the descenders. In vertical text [side] puts it on that side of the
 * column, as for `under`; horizontal text ignores [side].
 */
internal data class UnderlinePosition(val under: Boolean = false, val side: UnderlineSide? = null) {
    companion object {
        val AUTO = UnderlinePosition()
    }
}

internal enum class UnderlineSide { LEFT, RIGHT }

/**
 * `text-emphasis-style` or `-epub-text-emphasis-style` (CSS Text Decoration 3, 3.1, #508): a
 * [shape], [filled] or open, or a [custom] character. With no shape the mark is a circle across a
 * line and a sesame down a column.
 */
internal data class EmphasisStyle(val filled: Boolean = true, val shape: EmphasisShape? = null, val custom: String? = null) {
    fun mark(vertical: Boolean): String =
        custom ?: (shape ?: if (vertical) EmphasisShape.SESAME else EmphasisShape.CIRCLE).let { if (filled) it.filled else it.open }
}

/** The shapes of `text-emphasis-style`, by keyword, and the characters that draw them filled and open. */
internal enum class EmphasisShape(val keyword: String, val filled: String, val open: String) {
    DOT("dot", "\u2022", "\u25E6"),
    CIRCLE("circle", "\u25CF", "\u25CB"),
    DOUBLE_CIRCLE("double-circle", "\u25C9", "\u25CE"),
    TRIANGLE("triangle", "\u25B2", "\u25B3"),
    SESAME("sesame", "\uFE45", "\uFE46"),
}

/** `text-emphasis-position` (3.3): marks [over] a line or under it, and on the [right] of a column or its left. */
internal data class EmphasisPosition(val over: Boolean = true, val right: Boolean = true)

/** The emphasis marks of a run of text: their style, their colour or null for the text's own, and where they go (#508). */
internal data class Emphasis(val style: EmphasisStyle, val color: CssColor?, val position: EmphasisPosition)

/**
 * The sizes a rule gives a `box-sizing: border-box` element, which are of its border box (CSS Box
 * Sizing 3, 3.3; #1175). [ComputedStyle] holds the sizes of the content that these leave.
 */
internal data class BorderBoxSizes(
    val width: Double?, val minWidth: Double?, val maxWidth: Double?,
    val height: Double?, val minHeight: Double?, val maxHeight: Double?,
)

/**
 * The fully-resolved style of one element: the cascade's output. Lengths are in
 * absolute points; inherited properties already carry the parent's value.
 * Box-model fields (margins/padding/background) are computed here; the layout
 * engine applies the subset it supports.
 */
internal data class ComputedStyle(
    val display: Display,
    val fontSizePt: Double,
    val bold: Boolean,
    val italic: Boolean,
    val fontFamily: GenericFont,
    val color: RgbColor,
    val backgroundColor: CssColor?,
    val textAlign: TextAlign,
    val textIndentPt: Double,
    /** Resolved line height in points, or null for `normal`. */
    val lineHeightPt: Double?,
    val marginTopPt: Double,
    val marginRightPt: Double,
    val marginBottomPt: Double,
    val marginLeftPt: Double,
    val paddingTopPt: Double,
    val paddingRightPt: Double,
    val paddingBottomPt: Double,
    val paddingLeftPt: Double,
    val whiteSpace: WhiteSpaceMode,
    val listType: ListType,
    val verticalAlign: CssVAlign,
    /** Propagated underline (CSS Text Decoration 3, 2.1). */
    val underline: DecorationLine?,
    val borderTop: Edge,
    val borderRight: Edge,
    val borderBottom: Edge,
    val borderLeft: Edge,
    /** Explicit sizes, or null for `auto`/`none`. */
    val widthPt: Double?,
    val heightPt: Double?,
    val maxWidthPt: Double?,
    /** Forced page break before/after this block; avoid splitting it across pages. */
    val breakBefore: Boolean,
    val breakAfter: Boolean,
    val breakInsideAvoid: Boolean,
    /** `margin-left`/`margin-right: auto` centers a width-constrained box. */
    val marginLeftAuto: Boolean,
    val marginRightAuto: Boolean,
    /** Ordered `font-family` names before the first generic, for matching embedded faces. */
    val fontFamilyNames: List<String>,
    /** Inline base direction (from `direction`/`dir`), for the bidi algorithm. */
    val direction: Direction,
    /** `hyphens: auto` allows the line-breaker to hyphenate long words. */
    val hyphensAuto: Boolean,
    /** `position` + insets (px→pt), for out-of-flow placement (mainly fixed-layout). */
    val position: CssPosition,
    val leftPt: Double?,
    val topPt: Double?,
    val rightPt: Double?,
    val bottomPt: Double?,
    /** `object-fit` for replaced content (images/SVG) in a fixed box. */
    val objectFit: ObjectFit,
    /** `box-decoration-break: clone`: each line of an inline element has both of its sides (#1469). */
    val sidesOnEachLine: Boolean = false,
    /** `backface-visibility: hidden`: a box that a `transform` turns its back to the reader shows nothing (#1471). */
    val hidesBack: Boolean = false,
    /** `writing-mode`: vertical CJK text lays out in columns right-to-left / left-to-right. */
    val writingMode: WritingMode,
    /** `text-transform`, applied when inline runs are built. Inherited. */
    val textTransform: TextTransform = TextTransform.NONE,
    /** `letter-spacing` in points, added to every glyph advance. Inherited. */
    val letterSpacingPt: Double = 0.0,
    /** `word-spacing` in points, added to every space advance. Inherited. */
    val wordSpacingPt: Double = 0.0,
    /** `font-variant: small-caps` (smcp GSUB when the face has it, else synthesized). Inherited. */
    val smallCaps: Boolean = false,
    /** Size clamps, or null when unset. Min wins over max per CSS. */
    val minWidthPt: Double? = null,
    val minHeightPt: Double? = null,
    val maxHeightPt: Double? = null,
    /** `border-collapse: collapse` (inherited; read on the table box). */
    val borderCollapse: Boolean = false,
    /** `border-spacing` / `cellspacing` in points (inherited; 0 under collapse). */
    val borderSpacingPt: Double = 0.0,
    /** `float`: the box leaves the flow and text lines wrap beside it. Not inherited. */
    val cssFloat: CssFloat = CssFloat.NONE,
    /** `clear`: flow resumes below matching floats. Not inherited. */
    val clear: CssClear = CssClear.NONE,
    /**
     * `table-layout: fixed`: columns are sized by `<col>` and the first row's
     * declared widths alone, never by cell content. Not inherited.
     */
    val tableLayoutFixed: Boolean = false,
    /** Propagated line-through (CSS Text Decoration 3, 2.1). */
    val lineThrough: DecorationLine? = null,
    /** `z-index` of a positioned box, null for `auto` (CSS 2.1, 9.9.1, #172). Not inherited. */
    val zIndex: Int? = null,
    /** `opacity`, 0 to 1; below 1 the box and its content paint as one group (CSS Color 4, 14, #28). Not inherited. */
    val opacity: Double = 1.0,
    /** False for `visibility: hidden` or `collapse`: the box keeps its room and paints nothing of its own. Inherited. */
    val visible: Boolean = true,
    /** True for an `overflow` other than `visible`: the content is clipped to the padding box (#28). Not inherited. */
    val clipsOverflow: Boolean = false,
    /** `border-radius` and its longhands, or null for square corners (#28). Not inherited. */
    val radii: CornerRadii? = null,
    /** `box-shadow`, in the order the rule lists them, the first on top (#28). Not inherited. */
    val shadows: List<BoxShadow> = emptyList(),
    /**
     * The layers of `background-image` that paint, each with its size, position and repeat, the
     * first on top (#28, #503). Not inherited.
     */
    val backgroundLayers: List<CssBackgroundLayer> = emptyList(),
    /** `translate`, `rotate` and `scale`, then `transform`, applied right to left, or null for none. It moves paint, not layout (#28). Not inherited. */
    val transform: List<CssTransform>? = null,
    /** `transform-origin`, x then y, in the border box. Not inherited. */
    val transformOrigin: Pair<CssOffset, CssOffset> = CssOffset.HALF to CssOffset.HALF,
    /** The flex properties, as a container and as an item (#33). Not inherited. */
    val flex: FlexStyle = FlexStyle(),
    /** The grid properties, as a container and as an item (#35). Not inherited. */
    val grid: GridStyle = GridStyle(),
    /** The multi-column properties (#34). Not inherited. */
    val columns: Columns = Columns(),
    /**
     * `quotes`: the opening and closing mark of each level of quotation, an empty list for
     * `none`, or null for `auto`, which takes the marks of the content language (#511). Inherited.
     */
    val quotes: List<String>? = null,
    /**
     * `text-align-last`: how the last line of a block, and a line that a forced break ends, align,
     * or null for `auto`, which follows [textAlign] and sets a justified block's last line at the
     * start (CSS Text 3, 7.2, #508). Inherited.
     */
    val textAlignLast: TextAlign? = null,
    /**
     * True when a word that cannot fit a line of its own may break between any two characters:
     * `overflow-wrap` (or `word-wrap`) `break-word` or `anywhere` (CSS Text 3, 5.5, #574).
     * Inherited. `word-break: break-word` has the same effect, through [wordBreak].
     */
    val overflowWrap: Boolean = false,
    /** Which end of its one line a text field shows when the line is wider than the field, or null outside one (#1423). Inherited. */
    val fieldLine: FieldLine? = null,
    /** `word-break` or `-epub-word-break` (CSS Text 3, 5.2, #508). Inherited. */
    val wordBreak: WordBreak = WordBreak.NORMAL,
    /** `full-width` (or EPUB's `-epub-fullwidth`) in `text-transform`, beside its case (CSS Text 3, 2.1, #508). Inherited. */
    val fullWidth: Boolean = false,
    /** `line-break` or `-epub-line-break` (CSS Text 3, 5.3, #508). Inherited. */
    val lineBreak: LineBreak = LineBreak.AUTO,
    /** `text-orientation` or `-epub-text-orientation` (CSS Writing Modes 3, 5.1, #508). Inherited. */
    val textOrientation: TextOrientation = TextOrientation.MIXED,
    /** `text-underline-position` or `-epub-text-underline-position` (CSS Text Decoration 3, 3.4, #508). Inherited. */
    val underlinePosition: UnderlinePosition = UnderlinePosition.AUTO,
    /** Propagated overline (CSS Text Decoration 3, 2.1, #578). */
    val overline: DecorationLine? = null,
    /** `text-emphasis-style` or `-epub-text-emphasis-style`, null for `none` (CSS Text Decoration 3, 3.1, #508). Inherited. */
    val emphasisStyle: EmphasisStyle? = null,
    /** `text-emphasis-color`, null for `currentcolor`, which each element reads as its own `color` (3.2). Inherited. */
    val emphasisColor: CssColor? = null,
    /** `text-emphasis-position` (3.3). Inherited. */
    val emphasisPosition: EmphasisPosition = EmphasisPosition(),
    /**
     * `text-combine-upright: all`, or EPUB's `-epub-text-combine-horizontal`: vertical text sets the
     * element's text side by side in the space of one character, tate-chu-yoko (CSS Writing Modes 3,
     * 9.1, #508). Inherited.
     */
    val textCombineUpright: Boolean = false,
    /**
     * `tab-size` (CSS Text 3, 4.2): the distance between tab stops, as a count of spaces, or as
     * [tabLengthPt] when that is set. Inherited.
     */
    val tabSpaces: Double = 8.0,
    /**
     * `image-rendering`: false for `pixelated`, `crisp-edges` and SVG 1.1's `optimizeSpeed`, which
     * draw an enlarged image with hard pixel edges (CSS Images 3; #936). Inherited.
     */
    val smoothImages: Boolean = true,
    /**
     * The width percentages of this style by property, as shares of 1: `width`, `min-width`,
     * `max-width`, the margins, the paddings and `text-indent`. The fields above hold them
     * resolved against the page's content width; [within] resolves them against the containing
     * block the layout puts the box in (CSS 2.1, 8.3, 8.4, 10.2 and 16.1; #838). Null when none.
     */
    val percents: Map<String, Double>? = null,
    /** `font-weight` as a number from 1 to 1000, which an `@font-face` weight matches (CSS Fonts 4, 2.2; #929). Inherited. */
    val fontWeight: Int = 400,
    /** `font-synthesis` (CSS Fonts 4, 2.8). Inherited. */
    val synthesis: FontSynthesis = FontSynthesis.ALL,
    val tabLengthPt: Double? = null,
    /**
     * A unitless `line-height`: the number is what computes and inherits, and each element's
     * [lineHeightPt] is it times its own font size (CSS 2.1, 10.8.1; #831). Null for a length,
     * a percentage or `normal`.
     */
    val lineHeightFactor: Double? = null,
    /**
     * The language of the element, from its own `lang` or `xml:lang` or its nearest ancestor's
     * (HTML, 3.2.6.2), or null where the chapter says none. Inherited. Hyphenation reads it (#864).
     */
    val language: String? = null,
    /**
     * `unicode-bidi` (CSS Writing Modes 3, 2.2), not inherited: the embedding, override or isolate
     * that an inline element opens around its content for the bidi algorithm (#932).
     */
    val unicodeBidi: UnicodeBidi = UnicodeBidi.NORMAL,
    /** The custom properties, `--name` to value, with their own references replaced (CSS Custom Properties 1, 2; #1180). Inherited. */
    val customProperties: Map<String, String> = emptyMap(),
    /**
     * The writing mode of the chapter, whose axes the sides and the sizes above are in: in a vertical
     * one, [widthPt] is the length along a column and [marginTopPt] the gap before the block's first
     * column. [FlowSides] turns them, and the names below turn them back (#1237).
     */
    val flow: WritingMode = WritingMode.HORIZONTAL,
    /** The declared sizes under `box-sizing: border-box`, or null under `content-box`. Not inherited. */
    val borderBox: BorderBoxSizes? = null,
    /** `transform-style: preserve-3d`: the boxes inside turn with this one, front and back. */
    val keepsSpace: Boolean = false,
    /** The transforms of the boxes around this one that keep it in their space, outermost first. */
    val transformsAround: List<CssTransform> = emptyList(),
    /** The alpha of [color] (CSS Color 4, 4.2; #1231). Inherited with it. */
    val colorAlpha: Double = 1.0,
    /** `margin-top: auto` and `margin-bottom: auto`, which only an absolute box reads: they share its free height (CSS 2.1, 10.6.4; #1170). */
    val marginTopAuto: Boolean = false,
    val marginBottomAuto: Boolean = false,
    /** True for a floated or absolute box whose own `display` was inline, so it stands in the text of its line (CSS 2.1, 9.7; #1192). */
    val fromLine: Boolean = false,
    /** How far a `vertical-align` in a length or a percentage raises the box over its baseline (CSS 2.1, 10.8.1; #1204). */
    val raisePt: Double = 0.0,
    /** `caption-side: bottom`: a caption stands below its table (CSS 2.1, 17.4.1; #1228). */
    val captionBottom: Boolean = false,
    /** The fewest lines of the block that a page break leaves before it and after it (CSS Fragmentation 3, 3.3; #1208). Both inherit. */
    val orphans: Int = 2,
    val widows: Int = 2,
    /** `translate`, `rotate` and `scale`, those that are set also being the first of [transform], or empty for none of them. Not inherited. */
    val placed: List<CssTransform?> = emptyList(),
    /** The third value of `transform-origin`: how far the origin stands before the page, in points. */
    val transformOriginZ: Double = 0.0,
) {
    /** True for a positioned or a transformed box, which its absolute boxes count their offsets from (CSS 2.1, 10.1; CSS Transforms 1, 3). */
    val holdsAbsolute: Boolean get() = position != CssPosition.STATIC || transform != null || keepsSpace

    /** True for a float or an absolute box, which leaves the flow of its container (CSS 2.1, 9.3). */
    val outOfFlow: Boolean get() = cssFloat != CssFloat.NONE || position == CssPosition.ABSOLUTE || position == CssPosition.FIXED

    /** `color` with its alpha, which is `currentColor`. */
    val ink: CssColor get() = CssColor(color, colorAlpha)

    /** The paddings and borders at the two ends of a line of the box, and on its block sides. */
    private val inlineInsets: Double get() = paddingLeftPt + paddingRightPt + borderLeft.effective + borderRight.effective
    private val blockInsets: Double get() = paddingTopPt + paddingBottomPt + borderTop.effective + borderBottom.effective

    /**
     * This style with the content sizes that its [borderBox] sizes leave inside its paddings and
     * borders, none below 0. Whoever changes a padding or a border calls it again.
     */
    fun withContentSizes(): ComputedStyle {
        val b = borderBox ?: return this
        fun inline(v: Double?) = v?.let { (it - inlineInsets).coerceAtLeast(0.0) }
        fun block(v: Double?) = v?.let { (it - blockInsets).coerceAtLeast(0.0) }
        return copy(
            widthPt = inline(b.width), minWidthPt = inline(b.minWidth), maxWidthPt = inline(b.maxWidth),
            heightPt = block(b.height), minHeightPt = block(b.minHeight), maxHeightPt = block(b.maxHeight),
        )
    }

    /** The content width or height of a picture whose `width` or `height` attribute, a hint for the property, is [attr]. */
    fun attrWidth(attr: Double?): Double? = attr?.let { if (borderBox == null) it else (it - if (flow == WritingMode.HORIZONTAL) inlineInsets else blockInsets).coerceAtLeast(0.0) }
    fun attrHeight(attr: Double?): Double? = attr?.let { if (borderBox == null) it else (it - if (flow == WritingMode.HORIZONTAL) blockInsets else inlineInsets).coerceAtLeast(0.0) }

    /** The CSS `width` and `height`, the sizes across and down the page, which a picture keeps in every writing mode. */
    val pageWidthPt: Double? get() = if (flow == WritingMode.HORIZONTAL) widthPt else heightPt
    val pageHeightPt: Double? get() = if (flow == WritingMode.HORIZONTAL) heightPt else widthPt
    val pageMinWidthPt: Double? get() = if (flow == WritingMode.HORIZONTAL) minWidthPt else minHeightPt
    val pageMinHeightPt: Double? get() = if (flow == WritingMode.HORIZONTAL) minHeightPt else minWidthPt
    val pageMaxWidthPt: Double? get() = if (flow == WritingMode.HORIZONTAL) maxWidthPt else maxHeightPt
    val pageMaxHeightPt: Double? get() = if (flow == WritingMode.HORIZONTAL) maxHeightPt else maxWidthPt

    /** The CSS `width` and `height` as the rules declare them, of the box that `box-sizing` names. */
    val pageDeclaredWidthPt: Double? get() = borderBox?.run { if (flow == WritingMode.HORIZONTAL) width else height } ?: pageWidthPt
    val pageDeclaredHeightPt: Double? get() = borderBox?.run { if (flow == WritingMode.HORIZONTAL) height else width } ?: pageHeightPt

    /** The CSS `left` and `top`, from the page's own left and top. */
    val pageLeftPt: Double? get() = when (flow) {
        WritingMode.HORIZONTAL -> leftPt
        WritingMode.VERTICAL_RL -> bottomPt
        WritingMode.VERTICAL_LR -> topPt
    }
    val pageTopPt: Double? get() = if (flow == WritingMode.HORIZONTAL) topPt else leftPt

    val mono: Boolean get() = fontFamily == GenericFont.MONO

    companion object {
        /** The initial (root) style before any rule applies. [direction] is the publication base. */
        fun initial(rootFontSizePt: Double, color: RgbColor = RgbColor(0.0, 0.0, 0.0), direction: Direction = Direction.LTR) = ComputedStyle(
            display = Display.BLOCK,
            fontSizePt = rootFontSizePt,
            bold = false, italic = false, fontFamily = GenericFont.SERIF,
            color = color, backgroundColor = null,
            textAlign = TextAlign.START, textIndentPt = 0.0, lineHeightPt = null,
            marginTopPt = 0.0, marginRightPt = 0.0, marginBottomPt = 0.0, marginLeftPt = 0.0,
            paddingTopPt = 0.0, paddingRightPt = 0.0, paddingBottomPt = 0.0, paddingLeftPt = 0.0,
            whiteSpace = WhiteSpaceMode.NORMAL, listType = ListType.DISC,
            verticalAlign = CssVAlign.BASELINE, underline = null,
            borderTop = Edge.NONE, borderRight = Edge.NONE, borderBottom = Edge.NONE, borderLeft = Edge.NONE,
            widthPt = null, heightPt = null, maxWidthPt = null,
            breakBefore = false, breakAfter = false, breakInsideAvoid = false,
            marginLeftAuto = false, marginRightAuto = false,
            fontFamilyNames = emptyList(),
            direction = direction,
            hyphensAuto = false,
            position = CssPosition.STATIC,
            leftPt = null, topPt = null, rightPt = null, bottomPt = null,
            objectFit = ObjectFit.FILL,
            writingMode = WritingMode.HORIZONTAL,
        )
    }
}

/**
 * This style with every percentage resolved against a containing block [width] by [height]: the
 * offsets and the heights besides what [within] resolves. A share of an unknown [height] is `auto`
 * (CSS 2.1, 9.3.2 and 10.5; #1210).
 */
internal fun ComputedStyle.placedIn(width: Double, height: Double?): ComputedStyle {
    val p = percents ?: return this
    fun of(name: String, base: Double?, own: Double?): Double? {
        val share = p[name] ?: return own
        return base?.let { it * share }
    }
    return copy(
        leftPt = of("left", width, leftPt), rightPt = of("right", width, rightPt),
        topPt = of("top", height, topPt), bottomPt = of("bottom", height, bottomPt),
        heightPt = of("height", height, heightPt), minHeightPt = of("min-height", height, minHeightPt), maxHeightPt = of("max-height", height, maxHeightPt),
        borderBox = borderBox?.run {
            copy(height = of("height", height, this.height), minHeight = of("min-height", height, minHeight), maxHeight = of("max-height", height, maxHeight))
        },
    ).within(width)
}

/**
 * This style with its width percentages resolved against [containingWidth], the content width of
 * the containing block: `width: 50%` in a box 150 points wide is 75 points (CSS 2.1, 10.2; #838).
 */
internal fun ComputedStyle.within(containingWidth: Double): ComputedStyle {
    val p = percents ?: return this
    if (!containingWidth.isFinite() || containingWidth < 0.0) return this
    fun of(name: String, fallback: Double): Double = p[name]?.let { it * containingWidth } ?: fallback
    fun ofNullable(name: String, fallback: Double?): Double? = p[name]?.let { it * containingWidth } ?: fallback
    return copy(
        widthPt = ofNullable("width", widthPt), minWidthPt = ofNullable("min-width", minWidthPt), maxWidthPt = ofNullable("max-width", maxWidthPt),
        textIndentPt = of("text-indent", textIndentPt),
        marginTopPt = of("margin-top", marginTopPt), marginRightPt = of("margin-right", marginRightPt),
        marginBottomPt = of("margin-bottom", marginBottomPt), marginLeftPt = of("margin-left", marginLeftPt),
        paddingTopPt = of("padding-top", paddingTopPt), paddingRightPt = of("padding-right", paddingRightPt),
        paddingBottomPt = of("padding-bottom", paddingBottomPt), paddingLeftPt = of("padding-left", paddingLeftPt),
        borderBox = borderBox?.run {
            copy(width = ofNullable("width", width), minWidth = ofNullable("min-width", minWidth), maxWidth = ofNullable("max-width", maxWidth))
        },
    ).withContentSizes()
}

/**
 * `font-synthesis` (CSS Fonts 4, 2.8): whether bold, oblique and small-capital letters may be made
 * from a face that does not have them.
 */
internal data class FontSynthesis(val weight: Boolean, val style: Boolean, val smallCaps: Boolean) {
    companion object {
        val ALL = FontSynthesis(weight = true, style = true, smallCaps = true)

        /** The value [v] of `font-synthesis`, or null for one that CSS does not have. */
        fun of(v: String): FontSynthesis? {
            val words = v.trim().lowercase().split(' ', '\t', '\n').filter { it.isNotEmpty() }
            if (words == listOf("none")) return FontSynthesis(weight = false, style = false, smallCaps = false)
            if (words.isEmpty() || words.any { it !in setOf("weight", "style", "small-caps", "position") } || words.distinct().size != words.size) return null
            return FontSynthesis("weight" in words, "style" in words, "small-caps" in words)
        }
    }
}
