package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

import io.github.yuroyami.kitepdf.epub.css.CssClear
import io.github.yuroyami.kitepdf.epub.css.CssColor
import io.github.yuroyami.kitepdf.epub.css.CssVAlign
import io.github.yuroyami.kitepdf.epub.css.DecorationLine
import io.github.yuroyami.kitepdf.epub.css.Direction
import io.github.yuroyami.kitepdf.epub.css.Emphasis
import io.github.yuroyami.kitepdf.epub.css.FontSynthesis
import io.github.yuroyami.kitepdf.epub.css.GenericFont
import io.github.yuroyami.kitepdf.epub.css.LineBreak
import io.github.yuroyami.kitepdf.epub.css.TextOrientation
import io.github.yuroyami.kitepdf.epub.css.ObjectFit
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.svg.SvgImage
import io.github.yuroyami.kitepdf.epub.css.Edge
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.WritingMode
import io.github.yuroyami.kitepdf.epub.css.within

/**
 * An element of `display: inline-block` whose content is inline (CSS 2.1, 9.2.4; #840): its text
 * stays runs of the line, so it reads, searches and selects as before, but the runs form one unit
 * that no line breaks inside. The unit takes the element's `width` or `min-width` when its text
 * is narrower, its padding, border and margins as room around it, and paints its background and
 * border as one box behind its text. Its margin box is its height in the line, and its
 * `vertical-align` places that box (CSS 2.1, 10.8 and 10.8.1).
 *
 * One object for each element, compared by identity. An inline-block with a block inside it is an
 * [InlineRun.block] instead, a block formatting context of its own.
 */
internal class InlineBox(
    /** The element's computed style, whose width percentages [within] resolves. */
    val style: ComputedStyle,
    /** The element, in a chapter that scripts run in. */
    val element: KiteXmlNode.Element? = null,
    /** The link that the box is in, and whether the element is that link. */
    val href: String? = null,
    val isLink: Boolean = false,
) {
    val borderTop: Edge get() = style.borderTop
    val borderRight: Edge get() = style.borderRight
    val borderBottom: Edge get() = style.borderBottom
    val borderLeft: Edge get() = style.borderLeft
    /** The block-side borders by where they stand to the line: over it and under it, which are turned in `vertical-lr`, whose lines have their over side at their end. */
    val lineOver: Edge get() = if (style.flow == WritingMode.VERTICAL_LR) borderBottom else borderTop
    val lineUnder: Edge get() = if (style.flow == WritingMode.VERTICAL_LR) borderTop else borderBottom
    val background: CssColor? get() = style.backgroundColor

    /**
     * The box's sizes, padding and margins in a containing block [containingWidth] wide: a
     * percentage is of that width (CSS 2.1, 8.3, 8.4, 10.2 and 10.3.9). The layout passes 0 for a
     * width it does not know, as when it measures text at an unbounded width, which leaves a
     * percentage width as narrow as `auto` and a percentage of the rest 0, as an intrinsic size does.
     */
    fun within(containingWidth: Double): ComputedStyle = style.within(containingWidth)
}

/**
 * An inline element that paints a background or a border, or takes room before and after its text:
 * its left margin, border and padding come before its first character, and the right ones after its
 * last, on whichever lines those are (CSS 2.1, 9.4.2 and 10.3.1; #1466). In an element whose direction
 * is right to left the sides change places (8.6). It paints a box for each line that it is on, behind its text.
 *
 * One object for each part of an element between the blocks inside it, compared by identity.
 */
internal class InlineFrame(
    val box: InlineBox,
    /** The nearest such element around it, or null. */
    val parent: InlineFrame?,
    /** Where the text of the element stands (see [InlineRun.span]). */
    val span: InlineSpan?,
    /** The inline-block that the element is inside, or null. */
    val inside: InlineBox?,
    /** False for a part that goes on after a block inside the element (CSS 2.1, 9.2.1.1). */
    val starts: Boolean = true,
) {
    /** False when the element goes on after a block inside it. */
    var ends: Boolean = true

    /** True until something of the element is in the text. */
    var isFresh: Boolean = starts

    /** Which run of the text is the place without text that stands for the start of the element, or -1. */
    var anchoredAt: Int = -1

    /** Whether the element takes room beside its text, which it does without text too. */
    val hasSides: Boolean = box.style.let { s -> s.boxBefore != 0.0 || s.boxAfter != 0.0 || s.percents?.keys.orEmpty().any { it in SIDE_SHARES } }

    /** Whether the first text of this part has the start side before it, and the last one the end side after it. */
    val hasStart: Boolean get() = starts || box.style.sidesOnEachLine
    val hasEnd: Boolean get() = ends || box.style.sidesOnEachLine

    companion object {
        private val SIDE_SHARES = setOf("margin-left", "margin-right", "padding-left", "padding-right")

        /** Whether an inline element of [style] is one. */
        fun of(style: ComputedStyle): Boolean = style.backgroundColor != null ||
            style.marginLeftPt != 0.0 || style.marginRightPt != 0.0 ||
            style.paddingLeftPt != 0.0 || style.paddingRightPt != 0.0 || style.paddingTopPt != 0.0 || style.paddingBottomPt != 0.0 ||
            style.borderLeft.effective > 0.0 || style.borderRight.effective > 0.0 || style.borderTop.effective > 0.0 || style.borderBottom.effective > 0.0 ||
            style.percents?.keys.orEmpty().any { it.startsWith("margin") || it.startsWith("padding") }
    }
}

/**
 * The margin, border and padding on one side of [owner], an [InlineBox] or an [InlineFrame], [width] wide with its [margin].
 * A line that has an element with both sides on each line (#1469) keeps room for the end side from the start of
 * the element to its end: [held] is that room at the start side, and the same less than nothing at the end side.
 */
internal class BoxSide(val owner: Any, val left: Boolean, val width: Double, val margin: Double, val held: Double = 0.0) {
    val box: InlineBox get() = owner as? InlineBox ?: (owner as InlineFrame).box

    companion object {
        /** The start side and the end side of [owner], which lacks [more] of its width, in a block [containingWidth] wide. */
        fun both(owner: Any, containingWidth: Double, more: (ComputedStyle) -> Double = { 0.0 }): Pair<BoxSide, BoxSide> {
            val s = (owner as? InlineBox ?: (owner as InlineFrame).box).within(containingWidth)
            val rtl = s.direction == Direction.RTL
            val end = (if (rtl) s.boxBefore else s.boxAfter) + more(s)
            val held = if (owner is InlineFrame && s.sidesOnEachLine) end else 0.0
            return BoxSide(owner, !rtl, if (rtl) s.boxAfter else s.boxBefore, if (rtl) s.marginRightPt else s.marginLeftPt, held) to
                BoxSide(owner, rtl, end, if (rtl) s.marginLeftPt else s.marginRightPt, -held)
        }
    }
}

/**
 * How far a box reaches past its text into [this], the sides right beside it, outermost first: those of the
 * outermost element that is [part] and of all in it. The margin of an element that is [itself] the box is outside.
 */
internal inline fun List<BoxSide>.reach(part: (InlineBox) -> Boolean, itself: (InlineBox) -> Boolean): Double {
    val from = indexOfFirst { part(it.box) }
    if (from < 0) return 0.0
    var room = if (itself(this[from].box)) -this[from].margin else 0.0
    for (i in from until size) room += this[i].width
    return room
}

/** The room before the box's text: its left margin, border and padding. */
internal val ComputedStyle.boxBefore: Double get() = marginLeftPt + borderLeft.effective + paddingLeftPt

/** The room after the box's text, without the shortfall from its width: its right padding, border and margin. */
internal val ComputedStyle.boxAfter: Double get() = paddingRightPt + borderRight.effective + marginRightPt

/**
 * One inline element whose text has a size, a line height or a place of its own. The layout reads
 * its `line-height` for the height of the line (CSS 2.1, 10.8; #1213), its `vertical-align` against
 * the element around it (10.8.1), and its offsets when it is relatively positioned (9.4.3; #1204).
 * [parent] is the nearest such element around it, or null in the text of the block or of an
 * inline-block. One object for each element, compared by identity.
 */
internal class InlineSpan(val style: ComputedStyle, val parent: InlineSpan?)

/**
 * A maximal span of text sharing one computed inline style. Everything the layout
 * needs to size and paint the run is resolved here: its own [fontSizePt] (CSS can
 * size inline text independently of its block), emphasis, colour, and baseline
 * shift. A [hardBreak] run is a `<br>` -- its [text] is empty and it forces a new
 * line within the block.
 */
internal data class InlineRun(
    val text: String,
    val fontSizePt: Double,
    val bold: Boolean = false,
    /** The numeric `font-weight`, which picks among `@font-face` weights (#929). */
    val fontWeight: Int = if (bold) 700 else 400,
    val italic: Boolean = false,
    val family: GenericFont = GenericFont.SERIF,
    val color: RgbColor = BLACK,
    /** The inline element the text belongs to, when it differs from its block in size or in place, or null (#1204, #1213). */
    val span: InlineSpan? = null,
    val underline: DecorationLine? = null,
    val hardBreak: Boolean = false,
    /** Ordered CSS families before the first generic, matched against embedded faces. */
    val fontFamilyNames: List<String> = emptyList(),
    /**
     * Ruby membership: runs of one `<ruby>` base share a group id (>= 0) and
     * carry the collected `<rt>` reading. The layout keeps a group unbreakable,
     * pads a base narrower than its reading, and paints the reading centered
     * above it at [io.github.yuroyami.kitepdf.epub.BoxLayout] RUBY_SIZE em.
     */
    val rubyGroup: Int = -1,
    val rubyText: String? = null,
    /** Which code points of the reading paint, by the `visibility` of their own element and not of the base (CSS 2.1, 11.2; #1197), or null for all. */
    val rubyShown: List<Boolean>? = null,
    /**
     * Link target when this run sits inside `<a href>`: an external URL kept
     * verbatim, or an internal target resolved to `zip/path.xhtml#fragment`.
     */
    val href: String? = null,
    /** `letter-spacing` in points, added to every glyph advance. */
    val letterSpacingPt: Double = 0.0,
    /** `word-spacing` in points, added to every space advance. */
    val wordSpacingPt: Double = 0.0,
    /** `font-variant: small-caps`. */
    val smallCaps: Boolean = false,
    /** `font-synthesis`: what the layout may make for a face that lacks it (#1185). */
    val synthesis: FontSynthesis = FontSynthesis.ALL,
    /** A word of this run that cannot fit a line of its own may break between two characters (#574). */
    val overflowWrap: Boolean = false,
    /** `word-break: break-all`: a line may break between any two letters of a word (#508). */
    val breakAll: Boolean = false,
    /** `word-break: keep-all`: CJK letters join into words, as Latin ones do (#508). */
    val keepAll: Boolean = false,
    /**
     * `white-space: nowrap`: the run's spaces and the letters around them are no place to break,
     * so the run's text stays on one line (CSS Text 3, 3; #845).
     */
    val noWrap: Boolean = false,
    /** `tab-size` of the run's text: a count of spaces, or a length when [tabLengthPt] is set (#847). */
    val tabSpaces: Double = 8.0,
    val tabLengthPt: Double? = null,
    /** The language of the run's element, or null for the chapter's, which hyphenation reads (#864). */
    val language: String? = null,
    /** `line-break` (CSS Text 3, 5.3, #508). */
    val lineBreak: LineBreak = LineBreak.AUTO,
    /** `text-orientation`, which only vertical text reads (CSS Writing Modes 3, 5.1, #508). */
    val textOrientation: TextOrientation = TextOrientation.MIXED,
    /**
     * An inline `<img>`, `<svg>` or `<canvas>`: the picture this run stands for, with its own
     * computed style, which the layout sizes and places on the line (#1203). [text] is then a
     * single U+FFFC, the object-replacement character.
     */
    val picture: ImageBox? = null,
    /** The image's `alt`, for the reading order. Empty string means decorative. */
    val imageAlt: String? = null,
    val lineThrough: DecorationLine? = null,
    val overline: DecorationLine? = null,
    /** The emphasis marks over the run's letters, or null for none (CSS Text Decoration 3, 3, #508). */
    val emphasis: Emphasis? = null,
    /**
     * Tate-chu-yoko: runs of one element with `text-combine-upright: all` share a group id (>= 0),
     * and vertical text sets their text side by side in one em (CSS Writing Modes 3, 9.1, #508).
     */
    val combineGroup: Int = -1,
    /** The background of a first line of its own style, where the element's [frame] paints another. */
    val backgroundColor: CssColor? = null,
    /** The inline-block this run's text is inside, which lays out as one unit on its line, or null (#840). */
    val box: InlineBox? = null,
    /** The nearest inline element around the text that paints a box or takes room beside it, or null (#1466). */
    val frame: InlineFrame? = null,
    /** The pronunciation of the element this run's text belongs to, or null (#39). */
    val speech: SpeechHint? = null,
    /**
     * The ids of the elements around this run's text, outermost first, so a fragment finds its
     * lines (#36). One list per element, so runs of one element share it.
     */
    val ids: List<String> = emptyList(),
    /** A `<math>` element: one U+FFFC run that the layout sets as a formula (#32). */
    val math: MathRoot? = null,
    /** An inline-block that holds blocks: one U+FFFC run whose block formatting context the layout places as one cell of its line (#840). */
    val block: BlockBox? = null,
    /**
     * The innermost element this run's text belongs to, in a chapter that scripts run in, so a
     * tap finds the element under it (#41). Null in every other chapter, so runs there split
     * exactly where they did.
     */
    val element: KiteXmlNode.Element? = null,
    /**
     * Where each code point of [text] comes from: the UTF-16 offset in the text of [element]'s own text
     * nodes, one after the other, or -1 for a space that stands for white space. Null where the text
     * is not the element's, such as generated content, and where [element] is (#1262).
     */
    val origins: IntArray? = null,
    /**
     * The inline elements around the text that open an embedding, override or isolate
     * (`unicode-bidi`), outermost first (#932). Each scope is one element, by identity.
     */
    val bidi: List<BidiScope> = emptyList(),
    /**
     * True for a place in [frame] without text, which its sides stand beside: an element that is empty, or that
     * begins with white space or a line break, has no letter of its own there (#1470). The [text] is empty.
     */
    val anchor: Boolean = false,
    /** For an [anchor]: an element whose sides stand there goes on, so no line may end between it and the text after it. */
    val opensText: Boolean = false,
    /** The alpha of [color] (#1231). */
    val colorAlpha: Double = 1.0,
    /** False for `visibility: hidden`: the run keeps its room and paints nothing (CSS 2.1, 11.2; #1197). */
    val visible: Boolean = true,
    /**
     * A floated or absolute box whose place is in the text here. The run has no text and takes no
     * room on its line (CSS 2.1, 9.5; #1192).
     */
    val aside: LayoutBox? = null,
    /** For a [hardBreak]: the floats that the text after the break goes below (HTML, 15.3.4; #1176). */
    val clear: CssClear = CssClear.NONE,
    /** This run as it is on the first line of a block with a `::first-line`, with as many code points of text (#1188). */
    val firstLine: InlineRun? = null,
    /** A `<wbr>`: a place to break the line, without text. */
    val wordBreak: Boolean = false,
) {
    /** [color] with its alpha, one object for the run's cells to share. */
    val ink: CssColor = CssColor(color, colorAlpha)

    companion object {
        val BLACK = RgbColor(0.0, 0.0, 0.0)
    }
}

/** One inline element's `unicode-bidi` scope and its direction, compared by identity (#932). */
internal class BidiScope(val kind: io.github.yuroyami.kitepdf.epub.css.UnicodeBidi, val rtl: Boolean)
