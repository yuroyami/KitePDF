package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

import io.github.yuroyami.kitepdf.core.font.GsubGlyph
import io.github.yuroyami.kitepdf.core.font.OpenTypeGsub
import io.github.yuroyami.kitepdf.core.font.OpenTypeLanguage
import io.github.yuroyami.kitepdf.core.font.OpenTypePositioning
import io.github.yuroyami.kitepdf.svg.SvgImage

import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.placedIn
import io.github.yuroyami.kitepdf.epub.css.within
import io.github.yuroyami.kitepdf.epub.css.CssColor
import io.github.yuroyami.kitepdf.epub.css.CssClear
import io.github.yuroyami.kitepdf.epub.css.CssFloat
import io.github.yuroyami.kitepdf.epub.css.CssPosition
import io.github.yuroyami.kitepdf.epub.css.CssVAlign
import io.github.yuroyami.kitepdf.epub.css.DecorationLine
import io.github.yuroyami.kitepdf.epub.css.Display
import io.github.yuroyami.kitepdf.epub.css.Edge
import io.github.yuroyami.kitepdf.epub.css.FieldLine
import io.github.yuroyami.kitepdf.epub.css.WritingMode
import io.github.yuroyami.kitepdf.epub.css.Emphasis
import io.github.yuroyami.kitepdf.epub.css.Direction
import io.github.yuroyami.kitepdf.epub.css.UnicodeBidi
import io.github.yuroyami.kitepdf.epub.css.FlexAlign
import io.github.yuroyami.kitepdf.epub.css.FlexBasis
import io.github.yuroyami.kitepdf.epub.css.FlexDirection
import io.github.yuroyami.kitepdf.epub.css.FlexJustify
import io.github.yuroyami.kitepdf.epub.css.FlexStyle
import io.github.yuroyami.kitepdf.epub.css.FlexWrap
import io.github.yuroyami.kitepdf.epub.css.GridLine
import io.github.yuroyami.kitepdf.epub.css.GridSize
import io.github.yuroyami.kitepdf.epub.css.GridStyle
import io.github.yuroyami.kitepdf.epub.css.GridTrack
import io.github.yuroyami.kitepdf.epub.css.GridTracks
import io.github.yuroyami.kitepdf.epub.css.LineBreak
import io.github.yuroyami.kitepdf.epub.css.NORMAL_LINE_HEIGHT
import io.github.yuroyami.kitepdf.epub.css.ObjectFit
import io.github.yuroyami.kitepdf.epub.css.GenericFont
import io.github.yuroyami.kitepdf.epub.css.TextAlign
import io.github.yuroyami.kitepdf.epub.css.TextOrientation
import io.github.yuroyami.kitepdf.epub.css.WhiteSpaceMode
import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.font.VerticalForms
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.core.text.WordBreakers
import io.github.yuroyami.kitepdf.core.KiteLineEnd
import kotlin.math.roundToInt

// GSUB ligature features, applied required-first: Arabic lam-alef (`rlig`) then
// discretionary Latin ligatures like fi/fl (`liga`).

/**
 * Vertical writing: offset (in em) from the mapped baseline axis to the em-box centre an upright
 * glyph is centred on, assuming the nominal 0.88/0.12 ascent/descent split: (0.88 - 0.12) / 2.
 */
internal const val UPRIGHT_CENTER = 0.38

/**
 * Positions the [LayoutBox] tree in document space (x from content-left, y down).
 * Resolves each block's box model: margin / border / padding / width (auto-fill,
 * explicit, max-width). Collapses adjacent sibling vertical margins, stacks
 * children, and lays inline content into line boxes honouring `text-align`
 * (incl. **justify**), first-line `text-indent`, `line-height`, and vertical-align.
 * Anonymous [TextBlockBox]es carry no box decorations (their parent [BlockBox]
 * owns the margin/border/padding/background).
 */
internal class BoxLayout(
    private val loadImage: (String) -> KiteImageData? = { null },
    private val loadSvg: (String) -> SvgImage? = { null },
    private val maxImageHeight: Double = Double.MAX_VALUE,
    private val fonts: FontRegistry = FontRegistry.EMPTY,
    /**
     * BCP-47 language tag of the spine document being laid out (its own
     * `xml:lang`/`lang`, else the OPF `dc:language`); selects the hyphenation
     * pattern set, so each spine item can hyphenate in its own language.
     * A null language, like a language with no bundled set, is not hyphenated
     * automatically, since English breaks would be wrong breaks in it (CSS
     * Text 3, 5.4, #615, #918).
     */
    private val language: String? = null,
    /**
     * Reader-settings multiplier on every line's height (leading), applied at
     * consumption so authored and default (`normal`) line heights both scale
     * and inherited computed values are never scaled twice. Ascent is
     * untouched: extra height is leading, as readers expect.
     */
    private val lineHeightScale: Double = 1.0,
    /**
     * Vertical writing (`writing-mode: vertical-rl`). Layout keeps its
     * logical axes (the "width" passed to [layout] is the page content
     * HEIGHT). Upright glyphs use the face's `vmtx` advance (else 1em), while
     * replaced images keep physical width/height and map them to logical axes.
     */
    private val vertical: Boolean = false,
    /** Whether an image's path names an SVG, by its name or by the type of a blob it names (#533). */
    private val isSvg: (String) -> Boolean = ::namesSvg,
    /**
     * True for a reflowable chapter, whose page draws nothing past its content box. A word that
     * cannot fit a line of its own then breaks at the line's edge, whatever the book's
     * `overflow-wrap` says (#1037), and a table wider than its room narrows its columns (#1038).
     */
    private val fitToWidth: Boolean = false,
    /** False on a pre-paginated page, where a line's picture keeps the size it has whatever its line adds below it (#1196). */
    private val inFlow: Boolean = true,
) {
    // CSS Text 3, 5.4: a UA hyphenates automatically only text whose language is known, so with none
    // `hyphens: auto` breaks at soft hyphens alone, as browsers do; English patterns broke German and
    // French words of a book that declared no language (#918).
    private val hyphenator by lazy { if (language.isNullOrBlank()) null else Hyphenator.forLanguage(language) }

    /** Logical pen advance of [gid] in 1/1000 em, honouring vertical mode for upright glyphs. */
    private fun penAdvance1000(face: EmbeddedFace, gid: Int, cp: Int, orientation: TextOrientation = TextOrientation.MIXED): Int =
        if (upright(cp, orientation)) face.advanceHeight1000(gid) ?: 1000
        else face.advance1000(gid)

    /** The bold and oblique faces that this layout made, so that a face stays one face. */
    private val syntheticFaces = HashMap<Triple<EmbeddedFace, Boolean, Boolean>, EmbeddedFace>()

    /** [face], or the bold or oblique one made from it that the text of [run] asks for (CSS Fonts 4, 2.8; #1185). */
    private fun synthesized(face: EmbeddedFace, run: InlineRun): EmbeddedFace {
        val bold = run.fontWeight >= 600 && run.synthesis.weight
        val oblique = run.italic && run.synthesis.style
        if (!bold && !oblique) return face
        return syntheticFaces.getOrPut(Triple(face, bold, oblique)) { face.synthesized(run.fontWeight, run.italic, bold, oblique) }
    }

    /** The glyphs of [localGid] by face, language and glyph. */
    private val localGids = HashMap<Pair<EmbeddedFace, String>, HashMap<Int, Int>>()

    /** The form that [face] has for the wide character [cp], glyph [gid], in [language], a BCP 47 tag, or [gid] (#1127). */
    private fun localGid(face: EmbeddedFace, gid: Int, cp: Int, language: String): Int = localGids.getOrPut(face to language) { HashMap() }.getOrPut(gid) {
        val gsub = face.gsub
        val tag = OpenTypeLanguage.tagOf(language)
        if (gsub == null || tag == null) gid else gsub.localForm(gid, TextShaper.script(intArrayOf(cp), gsub), tag) ?: gid
    }

    /** The glyphs of [verticalGid] by face. */
    private val verticalGids = HashMap<EmbeddedFace, HashMap<Int, Int>>()

    /**
     * The glyph that upright [cp], glyph [gid] of [face], has in vertical text (CSS Writing Modes
     * 3, 5.1.1; #1144): the font's own form under `vert`, or `vrt2` in a font that has only
     * that, else its glyph for the vertical presentation form. Null when it has neither.
     */
    private fun verticalGid(face: EmbeddedFace, gid: Int, cp: Int): Int? = verticalGids.getOrPut(face) { HashMap() }.getOrPut(gid) {
        face.gsub?.let { it.single("vert", gid) ?: it.single("vrt2", gid) } ?: VerticalForms.of(cp)?.let(face::gidFor) ?: 0
    }.takeIf { it != 0 }

    /** Whether [cp] stands upright in this layout's text: vertical text, as [orientation] says (#508). */
    private fun upright(cp: Int, orientation: TextOrientation): Boolean = vertical && when (orientation) {
        TextOrientation.MIXED -> FontMetrics.isWide(cp)
        TextOrientation.UPRIGHT -> true
        TextOrientation.SIDEWAYS -> false
    }

    /** True for a letter that stands upright where text-orientation alone puts it: it takes an em down the column (#508). */
    private fun uprightOnlyByStyle(cp: Int, orientation: TextOrientation): Boolean =
        upright(cp, orientation) && !FontMetrics.isWide(cp)

    /**
     * The margin box of a placed float: lines whose y-range overlaps it shorten on the float's
     * side, and later floats and formatting contexts keep clear of it (CSS 2.1, 9.5 and 9.5.1).
     * Two simplifications: a float does not reach past the bottom of its block, and pagination
     * treats a float as one unbreakable unit.
     */
    private class FloatBand(val left: Boolean, val xStart: Double, val xEnd: Double, var yTop: Double, var yBottom: Double)

    /**
     * The floats of the block formatting context the layout is in. A box that starts a context of
     * its own swaps in a list of its own, so a float outside does not touch the lines in it (9.4.1; #1193).
     */
    private var activeFloats = ArrayList<FloatBand>()

    /**
     * The rectangle an out-of-flow box measures its insets against: the padding
     * box of the nearest positioned ancestor, or the page for `position: fixed`
     * and for absolute boxes with no positioned ancestor at all. Filled once the
     * owning box knows its own size, which is why placement is deferred.
     */
    private class AbsContainingBlock {
        var left = 0.0; var top = 0.0; var width = 0.0; var height = 0.0

        /** The boxes placed in this block, which [follow] places again when it grows. */
        val placed = ArrayList<PendingAbs>()
    }

    /** The containing blocks with boxes in [AbsContainingBlock.placed], by the box that opened each. */
    private val containingBlocks = HashMap<LayoutBox, AbsContainingBlock>()

    /**
     * An out-of-flow box waiting for its containing block. Its static position (CSS 2.1, 10.3.7) is
     * [dx] and [dy] from the corner of [anchor], the box whose flow it left, which may still move;
     * [endX] is the same for the right edge of its room, where a box in right-to-left text ends.
     */
    private class PendingAbs(
        val box: LayoutBox, val cb: AbsContainingBlock,
        val anchor: LayoutBox, val dx: Double, val endX: Double, val dy: Double, val rtl: Boolean,
    )

    /** Queues [box], which leaves the flow of [anchor] at [x] and [y], in a line that ends at [end]. */
    private fun queueAbs(box: LayoutBox, anchor: LayoutBox, x: Double, end: Double, y: Double, rtl: Boolean) {
        val cb = if (box.style.position == CssPosition.FIXED) pageCb else currentCb
        // A box in content that is laid out again waits once, at its last place.
        pendingAbs.removeAll { it.box === box }
        pendingAbs.add(PendingAbs(box, cb, anchor, x - anchor.x, end - anchor.x, y - anchor.y, rtl))
    }

    private val pendingAbs = ArrayList<PendingAbs>()

    // What the measures of each box came to in this layout. A box is measured again at every level
    // of the boxes around it, so without these the time doubles with each level.
    private val measured = HashMap<LayoutBox, Needs>()
    private val unwrapped = HashMap<TextBlockBox, Double>()

    /** How high each box beside floats came out, where a second layout of it starts (see [layoutBeside]). */
    private val besideHeights = HashMap<LayoutBox, Double>()
    private var besideRetries = 0

    /** The inline-blocks that the text block being laid out has laid out, which a second pass over its lines keeps. */
    private var laidCells = HashMap<BlockBox, Pair<Double, BoxMetrics>>()

    /** Where a float or an absolute box reads inside a word of the text block in layout, which cuts the word's run in two (#1192). */
    private var textCuts: List<Int> = emptyList()

    /** What a percentage of a height counts from in the box being laid out. */
    private var heightBase = HeightBase.PAGE

    /**
     * What a percentage of a height counts from (CSS 2.1, 10.5): the height [of] the box around, or the page, whose height the
     * styles have resolved it against. In a box without a height of its own it is `auto`.
     */
    private class HeightBase private constructor(private val height: Double?, private val picture: Double? = height) {
        fun resolve(style: ComputedStyle, width: Double): ComputedStyle = if (this === PAGE) style.within(width) else style.placedIn(width, height)

        /** The same for a picture, which fills the page where the height around it is unknown, as a cover does in most readers. */
        fun resolvePicture(style: ComputedStyle, width: Double): ComputedStyle = if (picture == null) style.within(width) else style.placedIn(width, picture)

        /** Whether a share of a height is `auto`. */
        val unknown: Boolean get() = this !== PAGE && height == null

        fun same(other: HeightBase): Boolean = this === other || (this !== PAGE && other !== PAGE && height == other.height && picture == other.picture)

        companion object {
            val PAGE = HeightBase(null)
            val AUTO = HeightBase(null)

            fun of(height: Double?): HeightBase = if (height == null) AUTO else HeightBase(height)

            /** In an item whose content counts from no height: a picture keeps to [own], the height that the style gives the item, and does not cover what follows. */
            fun ofItem(own: Double?): HeightBase = if (own == null) AUTO else HeightBase(null, own)

            /** In a cell [height] high whose style gives it [own]: a picture keeps to that, and other boxes fill the row, as in browsers. */
            fun ofCell(height: Double, own: Double?): HeightBase = HeightBase(height, own ?: height)
        }
    }

    /** [style] with the percentages of a picture resolved. One whose surroundings are only being measured for their height has its own size. */
    private fun pictureStyle(style: ComputedStyle, width: Double): ComputedStyle =
        if (naturalPictures) heightBase.resolve(style, width) else heightBase.resolvePicture(style, width)

    private val pageCb = AbsContainingBlock()
    private var currentCb = pageCb

    /**
     * Lay out [root] to fill [contentWidth]; returns total document height.
     * [contentHeight] is the page box that `position: fixed` and bottom insets
     * measure against; without it the laid-out document height stands in.
     */
    fun layout(root: BlockBox, contentWidth: Double, contentHeight: Double? = null): Double {
        val run = start(root, contentWidth, contentHeight)
        while (!run.step()) Unit
        return root.borderBoxHeight
    }

    /**
     * [layout] as a [Run] of steps, each the next child of a block in normal flow or the end of a
     * block, so that a caller can stop between two steps and go on later (#389). Until the run
     * ends, this layout serves no other.
     */
    fun start(root: BlockBox, contentWidth: Double, contentHeight: Double? = null): Run {
        activeFloats = ArrayList()
        pendingAbs.clear()
        measured.clear(); unwrapped.clear(); besideHeights.clear(); besideRetries = 0
        pageCb.left = 0.0; pageCb.top = 0.0
        pageCb.width = contentWidth; pageCb.height = contentHeight ?: 0.0
        currentCb = pageCb
        heightBase = HeightBase.PAGE; root.onPage = true
        firstPasses.clear(); containingBlocks.clear(); provisional = false; naturalPictures = false; work = 0L; againWork = 0L; againFrom = -1L
        return Run(root, contentHeight)
    }

    /** One layout of [start], a step at a time. */
    inner class Run internal constructor(private val root: BlockBox, private val contentHeight: Double?) {
        private val frames = arrayListOf(BlockFrame(root, xLeft = 0.0, availWidth = pageCb.width, topY = 0.0, forcedWidth = null))

        /** Takes the next step, and returns true once the layout is done. */
        fun step(): Boolean {
            if (frames.isEmpty()) return true
            stepFrames(frames)
            if (frames.isNotEmpty()) return false
            if (contentHeight == null) pageCb.height = root.borderBoxHeight
            flushAbs(pageCb)
            applyRelativeOffsets(root, pageCb.width, contentHeight)
            return true
        }
    }

    /**
     * `position: relative` is a pure paint-time offset (CSS: the box's flow
     * position and its siblings are unaffected), applied after layout to the
     * box and its whole subtree. `left` wins over `right`, `top` over `bottom`. A percentage is of
     * the containing block, [cbWidth] by [cbHeight], and one of an auto height moves nothing
     * (CSS 2.1, 9.3.2; #1210).
     */
    private fun applyRelativeOffsets(box: LayoutBox, cbWidth: Double, cbHeight: Double?) {
        // A TextBlockBox is the anonymous inline container and borrows its
        // parent's style, so shifting it too would apply the offset twice.
        if (box !is TextBlockBox && box.style.position == CssPosition.RELATIVE) {
            val s = box.style.placedIn(cbWidth, cbHeight)
            val (dx, dy) = relativeOffset(s)
            if (dx != 0.0 || dy != 0.0) shiftSubtree(box, dx, dy)
        }
        when (box) {
            is BlockBox -> {
                val width = box.borderBoxWidth - horizontalInsets(box)
                val height = if (box.style.heightPt != null) box.borderBoxHeight - verticalInsets(box) else null
                for (c in box.children) applyRelativeOffsets(c, width, height)
            }
            is TableBox -> for (r in box.rows) for (cell in r.cells) applyRelativeOffsets(cell, r.borderBoxWidth, null)
            // An inline-block that holds blocks is a box of its own, which a relative offset moves too (#840).
            is TextBlockBox -> for (ln in box.lines) for (b in ln.boxes) applyRelativeOffsets(b, cbWidth, cbHeight)
            else -> {}
        }
    }

    /** How far a relative box of [s] moves along its lines and across them. Over-constrained in right-to-left text, it keeps its right offset (CSS 2.1, 9.4.3). */
    private fun relativeOffset(s: ComputedStyle): Pair<Double, Double> {
        val dx = (if (s.direction == Direction.RTL) null else s.leftPt) ?: s.rightPt?.let { -it } ?: s.leftPt ?: 0.0
        return dx to (s.topPt ?: s.bottomPt?.let { -it } ?: 0.0)
    }

    private fun shiftSubtree(box: LayoutBox, dx: Double, dy: Double) {
        box.x += dx; box.y += dy
        when (box) {
            is BlockBox -> for (c in box.children) shiftSubtree(c, dx, dy)
            is TableBox -> for (r in box.rows) shiftSubtree(r, dx, dy)
            is TableRowBox -> for (c in box.cells) shiftSubtree(c, dx, dy)
            is TextBlockBox -> for (ln in box.lines) moveLine(ln, dx, dy)
            is ImageBox -> {}
        }
    }

    /** Moves [line] and all it holds, the inline-blocks that hold blocks among them (#840). */
    private fun moveLine(line: PositionedLine, dx: Double, dy: Double) {
        line.yTop += dy
        for (r in line.runs) r.x += dx
        for (im in line.images) { im.x += dx; im.frame?.let { it.x += dx; it.y += dy } }
        for (m in line.maths) m.x += dx
        for (b in line.blocks) shiftSubtree(b, dx, dy)
        for (a in line.asides) { a.x += dx; shiftSubtree(a.box, dx, dy) }
    }

    /**
     * Lays out [box] at [topY] in a column [availWidth] wide from [xLeft]. A flex container that
     * places [box] as its item gives [forcedWidth], the border-box width it resolved; the box then
     * starts at [xLeft] and takes that width whatever its own width and margins say (#33).
     * [placed] is the style of a float or an absolute box, its percentages resolved by whoever
     * places it, since the room it gets there is not its containing block (#1191). [inside] is what
     * a percentage of a height in [box] counts from, when that is not the height it gets.
     */
    private fun layoutBlock(
        box: BlockBox, xLeft: Double, availWidth: Double, topY: Double, forcedWidth: Double? = null,
        placed: ComputedStyle? = null, forcedHeight: Double? = null, rtl: Boolean = false, inside: HeightBase? = null,
    ) {
        val frames = arrayListOf(BlockFrame(box, xLeft, availWidth, topY, forcedWidth, placed = placed, forcedHeight = forcedHeight, rtl = rtl, inside = inside))
        while (frames.isNotEmpty()) stepFrames(frames)
    }

    /**
     * One step of [frames]: the next child of the innermost block, or the end of that block. A
     * block child in normal flow opens a frame of its own instead of a call, so a block nested a
     * hundred deep costs no stack, and a [Run] can stop between any two steps (#389).
     */
    private fun stepFrames(frames: ArrayList<BlockFrame>) {
        val frame = frames.last()
        if (frame.next < frame.children.size) {
            frame.place(frame.children[frame.next++])?.let(frames::add)
            return
        }
        frames.removeAt(frames.lastIndex)
        frame.close()
        frames.lastOrNull()?.landed(frame.box, frame)
    }

    /**
     * A block whose children are laying out: what the box model resolved when it opened, and the
     * flow cursor its children move down. [layoutBlock] runs one to its end; a [Run] keeps one for
     * each block between the root and the child it is at.
     */
    private inner class BlockFrame(
        val box: BlockBox, xLeft: Double, availWidth: Double, topY: Double, forcedWidth: Double?,
        /** The collapsed margin the parent put above this box, when it can collapse with this box's first child (#836). */
        private val above: Margin? = null,
        /** The style with its percentages resolved, when the room is not the containing block. */
        placed: ComputedStyle? = null,
        /** The border-box height an absolute box takes between its `top` and its `bottom` (CSS 2.1, 10.6.4). */
        private val forcedHeight: Double? = null,
        /** The direction of the containing block, whose start edge the box keeps to (10.3.3; #1173, #1221). */
        rtl: Boolean = false,
        /** The frame of the parent while its top margin still collapses with this box's, so the two move down together. */
        private val collapsing: BlockFrame? = null,
        /** What a percentage of a height in this box counts from, when that is not [forcedHeight]. */
        inside: HeightBase? = null,
    ) {
        /** What a percentage of a height counts from for this box, which its children replace while they lay out. */
        private val heightAround = heightBase
        // Percentages of widths are of this box's containing block, the room it is given (#838).
        private val s = placed ?: heightAround.resolve(box.style, box.itemRoom ?: availWidth)
        // A positioned box is the containing block for its out-of-flow
        // descendants, so it opens one and fills it in once its size is known.
        private val savedCb = currentCb
        private val ownCb = if (s.holdsAbsolute) AbsContainingBlock() else null
        private val bL = s.borderLeft.effective
        private val contentW: Double
        private val contentLeft: Double
        private var contentTop: Double
        private var cursorY: Double
        /** The margin waiting below the last in-flow child, or above the first while [first] (CSS 2.1, 8.3.1; #836). */
        private var pending = Margin.ZERO
        private var first = true
        /** How far this box has moved down to let its top margin collapse with its children's. */
        private var shifted = 0.0
        private val floatsBefore: Int
        /** How much higher than its items need a flex or grid container is, because of a height that it has. */
        private var spare = 0.0
        /** The floats placed before the first in-flow child, which move down with the box while its top margin still collapses. */
        private val leadingFloats = ArrayList<LayoutBox>()

        /** The children that stack in this block's flow, and the index of the next one. */
        val children: List<LayoutBox>
        var next = 0

        /** The block child whose own frame is open above this one: its top and bottom margins, and where the flow stood. */
        private var openChildTop = Margin.ZERO
        private var openChildBottom = Margin.ZERO
        private var openCursor = 0.0
        private var openPending = Margin.ZERO
        private var openFirst = true

        /**
         * True when this box starts no new block formatting context and nothing separates its
         * margins from its children's: no border or padding there, and an auto height at the
         * bottom (CSS 2.1, 8.3.1).
         */
        private val opensContext: Boolean = forcedWidth != null || opensContext(box)
        /** A cell without a table around it, which the flow holds as a block. */
        private val looseCell = forcedWidth == null && s.display == Display.TABLE_CELL
        private val outerFloats = activeFloats
        private val topCollapses = above != null && !opensContext && s.borderTop.effective == 0.0 && s.paddingTopPt == 0.0
        val bottomCollapses: Boolean = above != null && !opensContext && s.borderBottom.effective == 0.0 && s.paddingBottomPt == 0.0 &&
            s.heightPt == null && (s.minHeightPt ?: 0.0) <= 0.0

        /** Whether the margins of this box meet when nothing is in it, as they do with a height of 0 too (CSS 2.1, 8.3.1). */
        private val emptyCollapses: Boolean get() = bottomCollapses || above != null && !opensContext && s.borderBottom.effective == 0.0 && s.paddingBottomPt == 0.0 &&
            s.heightPt == 0.0 && (s.minHeightPt ?: 0.0) <= 0.0

        /** The bottom margin of the last child that passes through this box's bottom, once [close] has run. */
        var escapedBottom: Margin = Margin.ZERO
            private set

        /** True once [close] finds no in-flow content and margins that collapse through the box. */
        var collapsedThrough: Boolean = false
            private set

        init {
            work++
            if (ownCb != null) currentCb = ownCb
            val bR = s.borderRight.effective
            val extra = s.marginLeftPt + s.marginRightPt + bL + bR + s.paddingLeftPt + s.paddingRightPt
            var width = s.widthPt ?: (availWidth - extra)
            s.maxWidthPt?.let { if (width > it) width = it }
            s.minWidthPt?.let { if (width < it) width = it } // min wins over max
            // An embedded document's default width never pushes it past its column (#40).
            if (box.embed != null) width = width.coerceAtMost(availWidth - extra)
            // A reflowable page draws nothing past its content box, so no width or min-width takes a block past its room (#1039).
            if (fitToWidth && forcedWidth == null) width = width.coerceAtMost(availWidth - extra)
            if (forcedWidth != null) width = forcedWidth - (bL + s.paddingLeftPt + s.paddingRightPt + bR)
            contentW = width.coerceAtLeast(0.0)

            box.borderBoxWidth = bL + s.paddingLeftPt + contentW + s.paddingRightPt + bR
            val leftMargin = if (forcedWidth != null) 0.0 else usedLeftMargin(s, availWidth - box.borderBoxWidth, rtl)
            box.x = xLeft + leftMargin
            box.y = topY
            contentLeft = box.x + bL + s.paddingLeftPt
            contentTop = box.y + s.borderTop.effective + s.paddingTopPt

            cursorY = contentTop
            val definite = definiteHeight(s, forcedHeight)
            heightBase = inside ?: if (box.onPage && definite == null) HeightBase.PAGE else HeightBase.of(definite)
            if (opensContext) activeFloats = ArrayList()
            floatsBefore = activeFloats.size
            // A flex or grid container places its children as items instead of stacking them (#33, #35),
            // and a block with columns moves them into its columns (#34).
            val itemLayout = s.display == Display.FLEX || s.display == Display.GRID
            val gap = if (s.flex.columnGapNormal) s.fontSizePt else s.flex.columnGap
            val columnCount = if (itemLayout || vertical) 1 else s.columns.countIn(contentW, gap)
            children = if (itemLayout || columnCount > 1) emptyList() else box.children
            if (itemLayout) {
                val least = if (definite == null) s.minHeightPt ?: 0.0 else 0.0
                itemsNeed = Double.MAX_VALUE
                cursorY += if (s.display == Display.GRID) layoutGrid(box, contentLeft, contentW, contentTop, definite, least)
                else layoutFlex(box, contentLeft, contentW, contentTop, definite, least)
                spare = (cursorY - contentTop - itemsNeed).coerceAtLeast(0.0)
            } else if (columnCount > 1) {
                cursorY += layoutColumns(box, contentLeft, contentW, contentTop, columnCount, gap)
            }
        }

        /**
         * Places [child] in the flow. A block child in normal flow comes back as the frame that
         * lays it out, and [landed] moves the cursor below it once that frame has closed.
         */
        fun place(child: LayoutBox): BlockFrame? {
            // Out-of-flow (position:absolute/fixed): queued now, placed once its
            // containing block knows its own size. It never advances the
            // normal-flow cursor. Fixed-layout pages use this to overlay panels.
            val pos = if (child is TextBlockBox) CssPosition.STATIC else child.style.position
            val below = if (first && topCollapses) 0.0 else pending.value
            if (pos == CssPosition.ABSOLUTE || pos == CssPosition.FIXED) {
                val rtl = s.direction == Direction.RTL
                val y = cursorY + below
                val x = if (child.style.fromLine) startOfEmptyLine(s, resolvedAlign(s), contentLeft, contentW, y, y, indented = true) else if (rtl) contentLeft + contentW else contentLeft
                queueAbs(child, box, if (rtl) contentLeft else x, if (rtl) x else contentLeft + contentW, y, rtl)
                return null
            }
            // An anonymous text box shares its block's style, so the block's own clear and float
            // must not apply to it again (#454).
            val anonymous = child is TextBlockBox
            // float:left/right leaves the flow: it goes to the edge of the content box, or beside the
            // floats there, no higher than the flow stands, and does not advance the flow cursor.
            if (!anonymous && child.style.cssFloat != CssFloat.NONE && child !is TableRowBox) {
                placeFloat(child, contentLeft, contentW, cursorY + below)
                if (first && topCollapses) leadingFloats += child
                return null
            }
            // Anonymous text boxes carry no margins. Blocks, pictures and tables do.
            val topMargin = Margin.of(if (anonymous) 0.0 else child.style.within(contentW).marginTopPt)
            val botMargin = Margin.of(if (anonymous) 0.0 else child.style.within(contentW).marginBottomPt)
            // Adjoining margins collapse to the largest positive one plus the most negative one (CSS 2.1, 8.3.1).
            val joined = pending.with(topMargin)
            // The first child's margin joins this box's own: the box moves down with it, and the child starts at its top.
            val extra = if (first && topCollapses) above!!.with(joined).value - (above.value + shifted) else 0.0
            val cleared = if (anonymous) null else clearance(child.style.clear, joined, extra)
            if (cleared != null) return placeCleared(child, contentLeft, cleared, topMargin, botMargin)
            val gap = if (first && topCollapses) {
                if (extra != 0.0) shiftTop(extra)
                0.0
            } else joined.value
            val childRtl = s.direction == Direction.RTL
            if (child !is TextBlockBox && (child !is BlockBox || opensContext(child)) && activeFloats.any { it.yBottom > cursorY + gap }) {
                layoutBeside(child, contentLeft, contentW, cursorY + gap, childRtl)
                cursorY = child.bottom
                pending = botMargin
                first = false
                return null
            }
            if (child is BlockBox) {
                openChildTop = joined
                openChildBottom = botMargin
                openCursor = cursorY
                openPending = pending
                openFirst = first
                return BlockFrame(child, contentLeft, contentW, cursorY + gap, forcedWidth = null, above = if (first && topCollapses) above!!.with(joined) else joined, rtl = childRtl, collapsing = if (first && topCollapses) this else null)
            }
            layoutChild(child, contentLeft, contentW, cursorY + gap, childRtl)
            cursorY = child.bottom
            pending = botMargin
            first = false
            return null
        }

        /**
         * The y below the floats that `clear` names, when a child would start above it with its margins [joined], or null.
         * The floats of a box whose top margin still collapses move down with it, by [extra] (CSS 2.1, 9.5.2).
         */
        private fun clearance(clear: CssClear, joined: Margin, extra: Double): Double? {
            if (clear == CssClear.NONE || activeFloats.isEmpty()) return null
            if (!(first && topCollapses)) return clearY(clear).takeIf { it > cursorY + joined.value + FLEX_EPSILON }
            val moving = generateSequence(this) { it.collapsing }.last().floatsBefore.coerceAtMost(activeFloats.size)
            val inside = clearY(clear, activeFloats.subList(moving, activeFloats.size))
            val outside = clearY(clear, activeFloats.subList(0, moving))
            return maxOf(inside, outside).takeIf { inside > cursorY + FLEX_EPSILON || outside > cursorY + extra + FLEX_EPSILON }
        }

        /** Places [child] with its border box at [y], below the floats: its top margin collapses with nothing above (CSS 2.1, 9.5.2). */
        private fun placeCleared(child: LayoutBox, contentLeft: Double, y: Double, topMargin: Margin, bottomMargin: Margin): BlockFrame? {
            // The room above the child, which the margin of its own first child can still outgrow.
            val room = Margin.of(maxOf(topMargin.value, y - cursorY))
            cursorY = y - topMargin.value
            pending = Margin.ZERO
            first = false
            val rtl = s.direction == Direction.RTL
            if (child is BlockBox && !(opensContext(child) && activeFloats.any { it.yBottom > y })) {
                openChildTop = topMargin
                openChildBottom = bottomMargin
                openCursor = cursorY
                openPending = pending
                openFirst = false
                return BlockFrame(child, contentLeft, contentW, y, forcedWidth = null, above = room, rtl = rtl)
            }
            if (activeFloats.any { it.yBottom > y }) layoutBeside(child, contentLeft, contentW, y, rtl) else layoutChild(child, contentLeft, contentW, y, rtl)
            cursorY = child.bottom
            pending = bottomMargin
            return null
        }

        /** Moves the cursor below [child], the block child of [place] whose frame has closed. */
        fun landed(child: BlockBox, frame: BlockFrame) {
            if (frame.collapsedThrough) {
                // An empty block's margins collapse through it, with the margins on either side (8.3.1).
                cursorY = openCursor
                pending = openChildTop.with(openChildBottom).with(frame.escapedBottom)
                first = openFirst
                return
            }
            cursorY = child.bottom
            pending = if (frame.bottomCollapses) openChildBottom.with(frame.escapedBottom) else openChildBottom
            first = false
        }

        /**
         * Moves this box, and the flow inside it, down by [dy], before any in-flow child has landed.
         * The boxes around it whose top margins collapse with its own move with it (CSS 2.1, 8.3.1).
         */
        private fun shiftTop(dy: Double) {
            var frame = this
            while (true) {
                frame.box.y += dy
                frame.contentTop += dy
                frame.cursorY += dy
                frame.openCursor += dy
                frame.shifted += dy
                for (f in frame.leadingFloats) shiftSubtree(f, 0.0, dy)
                frame = frame.collapsing ?: break
            }
            // The outermost box holds the floats of all of them.
            for (k in frame.floatsBefore until activeFloats.size) activeFloats[k].run { yTop += dy; yBottom += dy }
        }

        /** Sizes the block around its laid-out children and places what waited on its size. */
        fun close() {
            heightBase = heightAround
            // Where the last child ends. Its margin can go past a height of its own.
            var flowBottom = cursorY
            if (first && topCollapses && emptyCollapses && s.borderTop.effective == 0.0 && floatsBefore == activeFloats.size) {
                // No in-flow content: the box's own margins and those of its empty children collapse through it.
                collapsedThrough = true
                escapedBottom = pending
            } else if (bottomCollapses) {
                // The last child's bottom margin leaves through this box's bottom (8.3.1).
                escapedBottom = pending
            } else {
                cursorY += pending.value
            }
            // A float may extend below the last in-flow child; grow the block to
            // contain it so pagination never splits content across a float (CSS
            // lets floats overflow their block, a deliberate simplification here).
            for (k in floatsBefore until activeFloats.size) {
                cursorY = maxOf(cursorY, activeFloats[k].yBottom)
                flowBottom = maxOf(flowBottom, activeFloats[k].yBottom)
            }
            activeFloats = outerFloats

            val natural = cursorY - contentTop
            box.naturalHeight = natural - spare + verticalInsets(s)
            var contentH = natural
            s.heightPt?.let { contentH = it }
            s.maxHeightPt?.let { if (contentH > it) contentH = it }
            s.minHeightPt?.let { if (contentH < it) contentH = it } // min wins over max
            // Reflow safety: a declared height may GROW a box but never clip flowed
            // content. Clipping would make following siblings (and the next spine)
            // overlap the overflow at pagination, silently losing book content
            // (html,body{height:100%} is everywhere in real EPUB CSS).
            // A box that cuts what flows over and is no higher than a hairline shows no text in any
            // reader: it holds words for screen readers, and keeps its height.
            val hairline = s.clipsOverflow && contentH + verticalInsets(s) < HAIRLINE
            val least = minOf(natural, flowBottom - contentTop)
            // So does a hidden line of generated text without a height, as in the clearfix of many books.
            val unseen = !s.visible && s.heightPt == 0.0 && box.children.all { c -> c is TextBlockBox && c.runs.none { it.visible } }
            if (contentH < least && !hairline && !unseen) contentH = least
            forcedHeight?.let {
                val given = it - verticalInsets(s)
                // An item of a column can be less high than its style asks, but not than its content (CSS Flexbox 1, 4.5).
                contentH = if (s.heightPt != null && given < contentH) maxOf(given, least, s.minHeightPt ?: 0.0) else maxOf(contentH, given)
            }
            box.borderBoxHeight = s.borderTop.effective + s.paddingTopPt + contentH + s.paddingBottomPt + s.borderBottom.effective
            if (looseCell) alignCell(box)
            box.marker?.let { marker ->
                firstLine(box)?.let { line ->
                    markerRun(marker, s.fontSizePt, contentLeft, contentLeft + contentW, s.direction == Direction.RTL, box.markerColor)?.let { line.runs = listOf(it) + line.runs }
                }
            }

            if (ownCb != null) {
                // The padding box, which is what CSS measures absolute insets against.
                ownCb.left = box.x + bL
                ownCb.top = box.y + s.borderTop.effective
                ownCb.width = s.paddingLeftPt + contentW + s.paddingRightPt
                ownCb.height = box.borderBoxHeight - s.borderTop.effective - s.borderBottom.effective
                currentCb = savedCb
                flushAbs(ownCb)
                if (ownCb.placed.isEmpty()) containingBlocks.remove(box) else containingBlocks[box] = ownCb
            }
        }
    }

    /** The first line of [box] in normal flow, inside its blocks and tables, or null for none (#1214). */
    private fun firstLine(box: LayoutBox): PositionedLine? = when (box) {
        is TextBlockBox -> box.lines.firstOrNull()
        is BlockBox -> if (box.style.outOfFlow) null else box.children.firstNotNullOfOrNull(::firstLine)
        is TableBox -> if (box.style.outOfFlow) null else box.rows.firstNotNullOfOrNull { row -> row.cells.firstNotNullOfOrNull(::firstLine) }
        else -> null
    }

    /** Place every queued out-of-flow box whose containing block is [cb]. */
    private fun flushAbs(cb: AbsContainingBlock) {
        val saved = currentCb
        currentCb = cb
        while (true) {
            val i = pendingAbs.indexOfFirst { it.cb === cb }
            if (i < 0) break
            val pending = pendingAbs.removeAt(i)
            layoutAbsolute(pending, cb)
            if (cb !== pageCb) cb.placed += pending
        }
        currentCb = saved
    }

    /**
     * Places the absolute boxes of [box] again, once an item or a cell has its last height or has moved what is in it.
     * Only a box whose own height comes from that of [box] is laid out again. One without a vertical offset stays with the text.
     */
    private fun follow(box: LayoutBox) {
        if (provisional) return
        val cb = containingBlocks[box] ?: return
        val height = box.borderBoxHeight - box.style.borderTop.effective - box.style.borderBottom.effective
        val grown = height != cb.height
        cb.left = box.x + box.style.borderLeft.effective
        cb.top = box.y + box.style.borderTop.effective
        cb.height = height
        val saved = currentCb
        currentCb = cb
        for (pending in cb.placed) {
            val s = pending.box.style.placedIn(cb.width, height)
            val static = s.topPt == null && s.bottomPt == null
            val sized = grown && pending.box !is TextBlockBox && (hasHeightShare(pending.box.style) || !static && s.topPt != null && s.bottomPt != null && s.heightPt == null)
            if (static && !sized) continue
            val y = pending.box.y
            if (sized && roomForMore()) layAgain { layoutAbsolute(pending, cb) } else layoutAbsolute(pending, cb, lay = false)
            if (static) shiftSubtree(pending.box, 0.0, y - pending.box.y)
        }
        currentCb = saved
    }

    /**
     * Places a position:absolute/fixed box against [cb], as CSS 2.1, 10.3.7 and 10.6.4 say (#1170).
     * With no `width` the box takes the room between `left` and `right` when both are set, else it
     * shrinks to fit. An offset that is missing on both sides keeps the box at its static position,
     * the place it has in the flow. `auto` margins share the free room between two offsets.
     * Out of flow, so it never moves sibling content. Without [lay], the box is laid out already and only moves.
     */
    private fun layoutAbsolute(pending: PendingAbs, cb: AbsContainingBlock, lay: Boolean = true) {
        val box = pending.box
        val s = box.style.placedIn(cb.width, cb.height)
        val left = s.leftPt
        val right = s.rightPt
        val top = s.topPt
        val bottom = s.bottomPt
        val mL = if (s.marginLeftAuto) 0.0 else s.marginLeftPt
        val mR = if (s.marginRightAuto) 0.0 else s.marginRightPt
        val sides = s.borderLeft.effective + s.borderRight.effective + s.paddingLeftPt + s.paddingRightPt
        val staticX = pending.anchor.x + pending.dx
        val staticEnd = pending.anchor.x + pending.endX
        val x = cb.left + (left ?: 0.0) + mL
        val room = when {
            left != null || right != null -> cb.width - (left ?: 0.0) - (right ?: 0.0)
            pending.rtl -> staticEnd - cb.left
            else -> cb.left + cb.width - staticX
        } - mL - mR - sides
        val stretched = if (top != null && bottom != null && s.heightPt == null) {
            (cb.height - top - bottom - s.marginTopPt - s.marginBottomPt).coerceAtLeast(0.0)
        } else null
        val y = cb.top + (top ?: 0.0) + s.marginTopPt
        if (lay) when (box) {
            is BlockBox -> {
                val auto = if (left != null && right != null) room.coerceAtLeast(0.0) else shrinkToFit(box, room) ?: 0.0
                val content = withinLimits(s.widthPt ?: auto, s)
                layoutBlock(box, x - mL, content + mL + mR + sides, y, placed = s, forcedHeight = stretched)
            }
            is ImageBox -> layoutImage(box, x - mL, cb.width, y, s)
            is TableBox -> layoutTable(box, x - mL, (room + mL + mR + sides).coerceAtLeast(0.0), y, s)
            else -> layoutChild(box, x, room.coerceAtLeast(0.0), y)
        }
        val free = cb.width - (left ?: 0.0) - (right ?: 0.0) - box.borderBoxWidth
        val newX = when {
            left != null && right != null -> cb.left + left + usedLeftMargin(s, free, pending.rtl)
            left != null -> cb.left + left + mL
            right != null -> cb.left + cb.width - right - mR - box.borderBoxWidth
            pending.rtl -> staticEnd - mR - box.borderBoxWidth
            else -> staticX + mL
        }
        val freeHeight = cb.height - (top ?: 0.0) - (bottom ?: 0.0) - box.borderBoxHeight
        val newY = when {
            top != null && bottom != null && s.marginTopAuto && s.marginBottomAuto -> cb.top + top + freeHeight.coerceAtLeast(0.0) / 2
            top != null && bottom != null && s.marginTopAuto -> cb.top + top + freeHeight - s.marginBottomPt
            top != null -> cb.top + top + s.marginTopPt
            bottom != null -> cb.top + cb.height - bottom - s.marginBottomPt - box.borderBoxHeight
            else -> pending.anchor.y + pending.dy + s.marginTopPt
        }
        if (newX != box.x || newY != box.y) shiftSubtree(box, newX - box.x, newY - box.y)
        box.staticMargin = if (top == null && bottom == null) s.marginTopPt else null
    }

    /** The content width [width] between the `min-width` and the `max-width` of [s], of which the first wins (CSS 2.1, 10.4). */
    private fun withinLimits(width: Double, s: ComputedStyle): Double =
        width.coerceAtMost(s.maxWidthPt ?: width).let { maxOf(it, s.minWidthPt ?: it) }

    /**
     * The used left margin of a box of style [s] that leaves [free] points of its room beside its
     * border box (CSS 2.1, 10.3.3; #1173, #1221): two auto margins share them, one takes what the
     * other leaves, and with none the margin at the end edge gives way, which is the left one in a
     * right-to-left container ([rtl]).
     */
    private fun usedLeftMargin(s: ComputedStyle, free: Double, rtl: Boolean): Double = when {
        s.marginLeftAuto && s.marginRightAuto -> if (rtl && free < 0.0) free else maxOf(0.0, free / 2)
        s.marginLeftAuto -> maxOf(0.0, free - s.marginRightPt)
        s.marginRightAuto -> s.marginLeftPt
        rtl -> free - s.marginRightPt
        else -> s.marginLeftPt
    }

    /** The content height that a box of style [s] has before its content is laid out, with its limits, or null for none. */
    private fun definiteHeight(s: ComputedStyle, forced: Double?): Double? {
        val own = if (forced != null) forced - verticalInsets(s) else s.heightPt ?: return null
        return own.coerceAtMost(s.maxHeightPt ?: own).coerceAtLeast(s.minHeightPt ?: 0.0)
    }

    /** What this layout has laid out, in blocks and lines, how much of it in second passes, and where the outermost of these started, or -1. */
    private var work = 0L
    private var againWork = 0L
    private var againFrom = -1L

    /** The content height that the items of the flex or grid container laid out last need without a height of its own. */
    private var itemsNeed = 0.0

    /** True in a first pass, which only measures: a second one lays all of it out again, so the boxes in it need none of their own. */
    private var provisional = false

    /** True in a first pass whose second one has a height for the pictures with a share of it. */
    private var naturalPictures = false

    /** How high the first pass over an item was, at [width], under [base] and with or without [naturalPictures]. */
    private class FirstPass(val width: Double, val base: HeightBase, val natural: Boolean, val height: Double, val content: Double)
    private val firstPasses = HashMap<LayoutBox, FirstPass>()

    /**
     * Whether [b], an item that gets a height from outside, has something in it that depends on that height, so that it is
     * laid out twice: first for the height it asks for, then at the height it gets (CSS Flexbox 1, 9.4 and 9.8). The second
     * passes of a layout take no more than a fixed multiple of the work of the first ones.
     */
    private fun needsHeight(b: LayoutBox): Boolean {
        if (b !is BlockBox) return false
        val s = b.style
        val asks = s.display == Display.FLEX || s.display == Display.GRID || b.children.any(::sharesHeight) || s.holdsAbsolute &&
            b.children.any { it !is TextBlockBox && (it.style.position == CssPosition.ABSOLUTE || it.style.position == CssPosition.FIXED) }
        if (!asks) return false
        return provisional || roomForMore()
    }

    /** Whether the second passes so far leave room for one more. */
    private fun roomForMore(): Boolean {
        val again = againWork + if (againFrom >= 0) work - againFrom else 0L
        return again <= AGAIN_SHARE * (work - again) + AGAIN_ROOM
    }

    /** Runs [pass], which lays out again what was laid out before, and counts its work. */
    private inline fun layAgain(pass: () -> Unit) {
        val outermost = againFrom < 0
        if (outermost) againFrom = work
        pass()
        if (outermost) { againWork += work - againFrom; againFrom = -1L }
    }

    /**
     * Lays the item [b] out at [width] for its height. With [again] a second pass follows ([secondPass]), so a pass that
     * has measured the item like this before stands, and the time does not double at each level of nested items.
     * [known] says that the second pass has a height for the pictures in it.
     */
    private fun firstPass(b: LayoutBox, left: Double, top: Double, width: Double, again: Boolean, known: Boolean) {
        if (!again) { layoutFlexItem(b, left, top, width); return }
        val outerNatural = naturalPictures
        val natural = outerNatural || known
        val before = firstPasses[b]
        if (before != null && before.width == width && before.natural == natural && before.base.same(heightBase)) {
            b.x = left; b.y = top; b.borderBoxWidth = width; b.borderBoxHeight = before.height; (b as? BlockBox)?.naturalHeight = before.content
            return
        }
        val outer = provisional
        provisional = true
        naturalPictures = natural
        layoutFlexItem(b, left, top, width)
        provisional = outer
        naturalPictures = outerNatural
        firstPasses[b] = FirstPass(width, heightBase, natural, b.borderBoxHeight, (b as? BlockBox)?.naturalHeight ?: 0.0)
    }

    /** Lays [b] out where it is at the height it gets, or without one at the height of its style, unless this is a first pass itself. */
    private fun secondPass(b: LayoutBox, height: Double?, inside: HeightBase? = null) {
        if (provisional || b !is BlockBox) return
        layAgain { layoutBlock(b, b.x, b.borderBoxWidth, b.y, forcedWidth = b.borderBoxWidth, forcedHeight = height, inside = inside) }
    }

    /** Makes the item [b] [height] high, up to its `max-height`, or as high as it is, [again] with a second pass, in which shares of a height are of [inside]. */
    private fun stretch(b: LayoutBox, height: Double, again: Boolean, inside: HeightBase? = null) {
        val to = maxOf(b.borderBoxHeight, highest(b)?.let { minOf(it, height) } ?: height)
        if (again) secondPass(b, to, inside)
        b.borderBoxHeight = maxOf(b.borderBoxHeight, to)
        follow(b)
    }

    /** Makes the item [b] [height] high, which is less than its style asks and no less than its content, as [stretch] does. */
    private fun shrink(b: LayoutBox, height: Double, again: Boolean, inside: HeightBase?) {
        if (again) secondPass(b, height, inside)
        if (!again || provisional) b.borderBoxHeight = height
        follow(b)
    }

    /** The border-box height that the `max-height` of [b] allows, or null for any. */
    private fun highest(b: LayoutBox): Double? {
        if (b is TextBlockBox || b.style.maxHeightPt == null) return null
        val s = heightBase.resolve(b.style, b.borderBoxWidth)
        return s.maxHeightPt?.let { maxOf(it, s.minHeightPt ?: 0.0) + verticalInsets(b) }
    }

    /** Whether a height of [b], or of what is on its lines, is a share of the height around it. */
    private fun sharesHeight(b: LayoutBox): Boolean =
        if (b is TextBlockBox) b.runs.any { r -> hasHeightShare(r.box?.style) || hasHeightShare(r.picture?.style) || hasHeightShare(r.block?.style) || hasHeightShare(r.aside?.style) }
        else hasHeightShare(b.style)

    private fun hasHeightShare(s: ComputedStyle?): Boolean = s?.percents?.keys?.any { it == "height" || it == "min-height" || it == "max-height" } == true

    /** Whether [box] starts a block formatting context of its own (CSS 2.1, 9.4.1), which floats outside do not reach into (#1193). */
    private fun opensContext(box: BlockBox): Boolean {
        val s = box.style
        return s.display == Display.FLEX || s.display == Display.GRID || s.display == Display.INLINE_BLOCK ||
            s.display == Display.TABLE_CELL || s.display == Display.TABLE || s.clipsOverflow || s.outOfFlow || box.embed != null ||
            s.columns.count != null || s.columns.width != null
    }

    /**
     * Lays out [child], a table, a picture or a block with a formatting context of its own, at
     * [topY] or below, beside the floats there: its border box overlaps no float's margin box, so it
     * narrows to the room between them, or goes below a float that leaves it too little (CSS 2.1, 9.5; #1193).
     */
    private fun layoutBeside(child: LayoutBox, contentLeft: Double, contentW: Double, topY: Double, rtl: Boolean) {
        val s = heightBase.resolve(child.style, contentW)
        val mL = if (s.marginLeftAuto) 0.0 else s.marginLeftPt
        val mR = if (s.marginRightAuto) 0.0 else s.marginRightPt
        // The narrowest border box the child takes.
        val need = when (child) {
            is ImageBox -> { layoutImage(child, contentLeft, contentW, topY); child.borderBoxWidth }
            is TableBox -> maxOf(measureTable(child).hard - horizontalMargins(child), (s.widthPt?.let { withinLimits(it, s) } ?: s.minWidthPt)?.let { it + horizontalInsets(s) } ?: 0.0)
            is BlockBox -> s.widthPt?.let { it + horizontalInsets(s) } ?: (measureContent(child).hard + horizontalInsets(s))
            else -> 0.0
        }.coerceAtMost(contentW - mL - mR)
        var y = topY
        // A box that an outer box lays out again starts from the height it had, so the time does not double at each level.
        var height = besideHeights[child] ?: 0.0
        var guessed = height > 0.0
        while (true) {
            val bottom = y + maxOf(height, FLEX_EPSILON)
            val (l, r) = floatInsets(contentLeft, contentW, y, bottom)
            if ((l > 0.0 || r > 0.0) && need > contentW - maxOf(l, mL) - maxOf(r, mR) + FLEX_EPSILON) {
                if (guessed) { guessed = false; height = 0.0; continue }
                y = floatBottomAfter(y, bottom) ?: break
                height = 0.0
                continue
            }
            val shiftL = (l - mL).coerceAtLeast(0.0)
            val shiftR = (r - mR).coerceAtLeast(0.0)
            layoutChild(child, contentLeft + shiftL, contentW - shiftL - shiftR, y, rtl, s)
            val (l2, r2) = floatInsets(contentLeft, contentW, y, child.bottom)
            // A float lower down may reach further in than the ones at the top of the box.
            val clear = l2 <= l + FLEX_EPSILON && r2 <= r + FLEX_EPSILON
            // The guess may also have kept the box clear of a float that ends up below it.
            val narrowed = guessed && (l2 < l - FLEX_EPSILON || r2 < r - FLEX_EPSILON)
            if (clear && !narrowed || ++besideRetries > MAX_BESIDE_RETRIES) { besideHeights[child] = child.borderBoxHeight; return }
            height = if (narrowed) child.borderBoxHeight else maxOf(height, child.borderBoxHeight)
            guessed = false
        }
    }

    /** The y at which the first of the floats between [top] and [bottom] ends, or null when there is none. */
    private fun floatBottomAfter(top: Double, bottom: Double): Double? =
        activeFloats.filter { it.yBottom > top && it.yTop < bottom }.minOfOrNull { it.yBottom }

    /** y below every float matching [clear] (the current cursor if none do). */
    private fun clearY(clear: CssClear, floats: List<FloatBand> = activeFloats): Double {
        var y = Double.NEGATIVE_INFINITY
        for (f in floats) {
            val matches = clear == CssClear.BOTH || (clear == CssClear.LEFT && f.left) || (clear == CssClear.RIGHT && !f.left)
            if (matches && f.yBottom > y) y = f.yBottom
        }
        return y
    }

    /**
     * Places a floated child no higher than [topY] and no higher than an earlier float, its margin box
     * against the edge of the content box or the floats on its side, and lower when it does not fit
     * beside the floats there (CSS 2.1, 9.5.1, rules 2 to 7; #1190, #1223). Its width is its own, of
     * which a percentage is of the content box (#1191), else shrink-to-fit,
     * min(max(preferred minimum, available), preferred) (10.3.5; #851). An image floats at its draw size.
     */
    private fun placeFloat(child: LayoutBox, contentLeft: Double, contentW: Double, topY: Double) {
        layoutFloat(child, contentLeft, contentW, topY)?.let { dropFloat(it, contentLeft, contentW, topY) }
    }

    /** A float that is laid out and waits for its place: its margin box, and where its border box starts in it. */
    private class LaidFloat(val box: LayoutBox, val left: Boolean, val clear: CssClear, val width: Double, val height: Double, val dx: Double, val dy: Double)

    /** Lays out the float [child] of a content box [contentW] wide, at [topY] until [dropFloat] places it. */
    private fun layoutFloat(child: LayoutBox, contentLeft: Double, contentW: Double, topY: Double): LaidFloat? {
        val s = heightBase.resolve(child.style, contentW)
        val mL = if (s.marginLeftAuto) 0.0 else s.marginLeftPt
        val mR = if (s.marginRightAuto) 0.0 else s.marginRightPt
        val sides = horizontalInsets(s)
        when (child) {
            is ImageBox -> layoutImage(child, contentLeft, contentW, topY)
            is BlockBox -> {
                val room = contentW - mL - mR - sides
                var width = withinLimits(s.widthPt ?: shrinkToFit(child, room) ?: 0.0, s)
                // A reflowable page draws nothing past its content box (#1039).
                if (fitToWidth) width = width.coerceAtMost(room)
                layoutBlock(child, contentLeft, width.coerceAtLeast(0.0) + mL + mR + sides, topY, placed = s)
            }
            is TableBox -> layoutTable(child, contentLeft, contentW, topY)
            else -> return null
        }
        return LaidFloat(
            child, s.cssFloat == CssFloat.LEFT, s.clear,
            width = mL + child.borderBoxWidth + mR, height = s.marginTopPt + child.borderBoxHeight + s.marginBottomPt, dx = mL, dy = s.marginTopPt,
        )
    }

    /** Moves the laid-out [float] to its place, no higher than [topY], as [placeFloat] says. */
    private fun dropFloat(float: LaidFloat, contentLeft: Double, contentW: Double, topY: Double) {
        val outerW = float.width
        var y = topY
        if (float.clear != CssClear.NONE) y = maxOf(y, clearY(float.clear))
        for (f in activeFloats) y = maxOf(y, f.yTop)
        var insets: Pair<Double, Double>
        while (true) {
            insets = floatInsets(contentLeft, contentW, y, y + FLEX_EPSILON)
            val taken = insets.first + insets.second
            if (taken == 0.0 || outerW <= contentW - taken + FLEX_EPSILON) break
            y = floatBottomAfter(y, y + FLEX_EPSILON) ?: break
        }
        val outerX = if (float.left) contentLeft + insets.first else contentLeft + contentW - insets.second - outerW
        shiftSubtree(float.box, outerX + float.dx - float.box.x, y + float.dy - float.box.y)
        activeFloats.add(FloatBand(float.left, outerX, outerX + outerW, y, y + float.height))
    }

    /**
     * The shrink-to-fit content width of [box] in [available] points (CSS 2.1, 10.3.5): its
     * preferred width, but no wider than the room and no narrower than its longest word. A picture
     * wider than the room shrinks to it. A
     * hundredth of a point over the measure keeps rounding from wrapping the last word.
     * Null when the box has nothing to measure.
     */
    private fun shrinkToFit(box: LayoutBox, available: Double): Double? {
        val needs = measureContent(box)
        if (needs.preferred <= 0.0) return null
        return minOf(maxOf(needs.hard, available), needs.preferred) + SHRINK_SLACK
    }

    /**
     * Left/right insets carved out of `[contentLeft, contentLeft+contentW]`
     * by floats overlapping the y-range [yTop, yBottom].
     */
    private fun floatInsets(contentLeft: Double, contentW: Double, yTop: Double, yBottom: Double): Pair<Double, Double> {
        var left = 0.0
        var right = 0.0
        for (f in activeFloats) {
            if (f.yBottom <= yTop || f.yTop >= yBottom) continue
            if (f.left) left = maxOf(left, (f.xEnd - contentLeft).coerceAtLeast(0.0))
            else right = maxOf(right, (contentLeft + contentW - f.xStart).coerceAtLeast(0.0))
        }
        return left to right
    }

    private fun layoutChild(
        child: LayoutBox, contentLeft: Double, contentW: Double, topY: Double, rtl: Boolean = false, placed: ComputedStyle? = null,
    ): kotlin.Unit = when (child) {
        is BlockBox -> layoutBlock(child, contentLeft, contentW, topY, placed = placed, rtl = rtl)
        is TextBlockBox -> layoutTextBlock(child, contentLeft, contentW, topY)
        is ImageBox -> layoutImage(child, contentLeft, contentW, topY, placed)
        is TableBox -> layoutTable(child, contentLeft, contentW, topY, placed, rtl)
        is TableRowBox -> {} // rows are laid out by their table, never as a direct block child
    }

    /** Whether the text of [line] reaches past the content box that runs from [left] for [width]. */
    private fun overflows(line: PositionedLine, left: Double, width: Double): Boolean =
        line.runs.any { it.x < left - FLEX_EPSILON || it.x + it.paintWidth > left + width + FLEX_EPSILON }

    /** How many times this layout laid a text block out, which a test counts (#859). */
    internal var textBlockLayouts = 0

    private fun layoutTextBlock(box: TextBlockBox, contentLeft: Double, contentW: Double, topY: Double) {
        textBlockLayouts++
        work += 1 + box.runs.sumOf { it.text.length } / WORK_CHARS
        box.x = contentLeft; box.y = topY; box.borderBoxWidth = contentW
        val asides = asidesIn(box.runs)
        val outerCells = laidCells
        laidCells = HashMap()
        // Each float in the text is laid out once, and the lines give it its place as they come to it.
        for (a in asides) if (a.box.style.cssFloat != CssFloat.NONE) a.float = layoutFloat(a.box, contentLeft, contentW, topY)
        layoutAtoms(box.runs, contentW)
        layoutTextLines(box, asides, contentLeft, contentW, topY)
        laidCells = outerCells
    }

    /**
     * Sets the lines of [box], whose floats and inline-blocks are laid out. It stands apart from
     * [layoutTextBlock], whose frame each level of nested boxes keeps on the stack (#450).
     */
    private fun layoutTextLines(box: TextBlockBox, asides: List<Aside>, contentLeft: Double, contentW: Double, topY: Double) {
        fun lay(runs: List<InlineRun>) =
            layoutInline(runs, contentW, contentLeft, topY, box.style, box.marker, box.markerColor, box.pageStartOffset, asides, box.firstLineStyle)
        placeInWords(asides, box.runs)
        box.inner = innerBoxes(asides, box.runs)
        val floatsAround = activeFloats.size
        var lines = lay(box.runs)
        // A nowrap run holds its line only while the line fits: past the content box of a
        // reflowable page it wraps as normal text (#1039). An inline-block's own runs stay whole.
        if (fitToWidth && box.style.fieldLine == null && box.runs.any { it.noWrap && it.box == null && it.block == null } &&
            lines.any { overflows(it, contentLeft, contentW) }
        ) {
            while (activeFloats.size > floatsAround) activeFloats.removeAt(activeFloats.lastIndex)
            lines = lay(
                box.runs.map {
                    if (it.noWrap && it.box == null && it.block == null) it.copy(noWrap = false, firstLine = it.firstLine?.copy(noWrap = false)) else it
                },
            )
        }
        textCuts = emptyList()
        if (asides.isNotEmpty()) hangAsides(box, asides, lines, contentLeft, contentW)
        lines.forEachIndexed { i, ln -> ln.owner = box; ln.ownerIndex = i }
        box.lines = lines
        // A break that clears may leave room between two lines (#1176).
        box.borderBoxHeight = maxOf(lines.last().let { it.yTop + it.height } - topY, trailingClear(box.runs)?.let { clearY(it) - topY } ?: 0.0)
    }

    /** Gives each of [lines] the [asides] whose place is in its text, and queues the absolute ones at their static position. */
    private fun hangAsides(box: TextBlockBox, asides: List<Aside>, lines: List<PositionedLine>, contentLeft: Double, contentW: Double) {
        val rtl = box.style.direction == Direction.RTL
        val blocksAt = placesOfBlocks(box.runs)
        // What comes after a break that ends the text stands in a line of its own, which holds nothing.
        val end = box.runs.indexOfLast { it.aside == null }
        val belowAll = if (end >= 0 && box.runs[end].let { it.hardBreak || it.text.endsWith('\n') }) box.runs.drop(end + 1).mapNotNull { it.aside } else emptyList()
        for (a in asides) {
            val line = lines[a.line.coerceAtMost(lines.lastIndex)]
            val readAt = readingPlace(a, line)
            val x = xInLine(line, a.at, a.frame, contentLeft, contentW, rtl, blocksAt)
            val readX = if (readAt == a.at) x else xInLine(line, readAt, a.frame, contentLeft, contentW, rtl, blocksAt)
            line.asides = line.asides + LineAside(a.box, readX, a.before, a.after, leads = a.at == 0)
            if (a.box.style.cssFloat != CssFloat.NONE) continue
            // The static position of an absolute box: in the text for an inline one, below the text before it for a block (CSS 2.1, 10.3.7).
            if (a.box.style.fromLine && belowAll.any { it === a.box }) {
                val y = line.yTop + line.height
                val at = startOfEmptyLine(box.style, endAlign(box.style, line, line), contentLeft, contentW, y, y + line.height, indented = false)
                queueAbs(a.box, box, if (rtl) contentLeft else at, if (rtl) at else contentLeft + contentW, y, rtl)
            } else if (a.box.style.fromLine) {
                val at = when {
                    a.box.spaceBefore && a.at > line.sourceStart -> afterSpace(line, a.at, a.frame, x, rtl, blocksAt)
                    holdsNothing(line) -> startOfEmptyLine(box.style, endAlign(box.style, line, lines.last()), contentLeft, contentW, line.yTop, line.yTop + line.height, line === lines.first())
                    else -> x
                }
                queueAbs(a.box, box, if (rtl) contentLeft else at, if (rtl) at else contentLeft + contentW, line.yTop, rtl)
            } else {
                val y = if (a.at > line.sourceStart || belowAll.any { it === a.box }) line.yTop + line.height else line.yTop
                queueAbs(a.box, box, contentLeft, contentLeft + contentW, y, rtl)
            }
        }
    }

    /** Whether [line] has no text, no picture and no formula. The marker of a list item is none of its text. */
    private fun holdsNothing(line: PositionedLine): Boolean =
        line.images.isEmpty() && line.blocks.isEmpty() && line.maths.isEmpty() && line.runs.none { !it.isAnnotation && it.sources != null }

    /** How [line] of a block of style [s] aligns when nothing fills it, which `text-align-last` says of the [last] line and before a break. */
    private fun endAlign(s: ComputedStyle, line: PositionedLine, last: PositionedLine): TextAlign =
        s.textAlignLast?.takeIf { line === last || line.end == KiteLineEnd.HARD }?.let { resolvedAlign(it, s.direction) } ?: resolvedAlign(s)

    /**
     * Where the text of a line from [top] to [bottom] would start if it had some: beside the floats, where [align]
     * puts it, and after the indent when the line is [indented] (CSS 2.1, 10.3.7 and 16.1; #1428).
     */
    private fun startOfEmptyLine(
        s: ComputedStyle, align: TextAlign, contentLeft: Double, contentW: Double, top: Double, bottom: Double, indented: Boolean,
    ): Double {
        val (l, r) = floatInsets(contentLeft, contentW, top, maxOf(bottom, top + FLEX_EPSILON))
        val left = contentLeft + l
        val right = contentLeft + contentW - r
        val rtl = s.direction == Direction.RTL
        val at = when (align) {
            TextAlign.LEFT -> left
            TextAlign.RIGHT -> right
            TextAlign.CENTER -> (left + right) / 2
            else -> if (rtl) right else left
        }
        val indent = if (indented) s.percents?.get("text-indent")?.let { it * contentW } ?: s.textIndentPt else 0.0
        return if (rtl) at - indent else at + indent
    }

    /**
     * Where the white space of [line] that starts at [x], before the place [at] in its text, ends: at what comes
     * after it. With nothing there the space ends the line and collapses (CSS Text 3, 4.1.2; #1428).
     */
    private fun afterSpace(line: PositionedLine, at: Int, frame: InlineFrame?, x: Double, rtl: Boolean, blocksAt: Map<BlockBox, Int>): Double {
        val after = ArrayList<Double>()
        fun add(left: Double, right: Double) { if (if (rtl) right <= x else left >= x) after += if (rtl) right else left }
        for (run in line.runs) if (!run.isAnnotation && run.sources?.any { it >= at } == true) {
            add(run.x - room(run.opens, frame, inside = false), run.x + run.paintWidth + room(run.closes, frame, inside = false))
        }
        for (im in line.images) if (im.source >= at) add(im.x, im.x + im.width)
        for (b in line.blocks) if ((blocksAt[b] ?: -1) >= at) add(b.x, b.x + b.borderBoxWidth)
        return (if (rtl) after.maxOrNull() else after.minOrNull()) ?: x
    }

    /** Where each inline-block that holds blocks stands in the text of [runs], in code points. */
    private fun placesOfBlocks(runs: List<InlineRun>): Map<BlockBox, Int> {
        if (runs.none { it.block != null }) return emptyMap()
        val out = HashMap<BlockBox, Int>()
        var at = 0
        for (run in runs) {
            run.block?.let { out[it] = at }
            at += codePointCount(run.text)
        }
        return out
    }

    /** A float or an absolute box among the runs of a text block, and where it stands in the block's text, in code points. */
    private class Aside(val box: LayoutBox, val at: Int, val frame: InlineFrame?) {
        /** The float laid out, until its line gives it its place; null for an absolute box. */
        var float: LaidFloat? = null
        /** The index of the token it comes before, or that its word becomes, from [tokenize]. */
        var token = 0
        /** The index of the line that its place is on, from [wrap]. */
        var line = 0
        /** The word around its place, or the place itself between two words, in code points of the block's text. */
        var wordStart = at
        var wordEnd = at
        /** Whether it reads after that word instead of at its place. */
        var afterWord = false
        /** How the text before it joins its own text, and that the text after it (see [LineAside]). */
        var before = KiteLineEnd.SPACE
        var after = KiteLineEnd.SPACE
        /** Whether its place cuts a word in two that read apart from each other. */
        val cutsWord: Boolean get() = !afterWord && at in wordStart + 1 until wordEnd
    }

    private fun asidesIn(runs: List<InlineRun>): List<Aside> {
        if (runs.none { it.aside != null }) return emptyList()
        val out = ArrayList<Aside>()
        var at = 0
        for (run in runs) {
            run.aside?.let { out += Aside(it, at, run.frame) }
            at += codePointCount(run.text)
        }
        return out
    }

    /**
     * Finds where each of [asides] reads in the text of [runs] (#1192). A box between two words, or
     * where a word starts, as a drop cap, reads at its place, and so does one after opening
     * punctuation only and one between two East Asian characters, which need no space. A box inside
     * any other word, as a page number, reads after the whole word, which stays one.
     */
    private fun placeInWords(asides: List<Aside>, runs: List<InlineRun>) {
        if (asides.isEmpty()) return
        val text = ArrayList<Int>()
        // A break is no character, so at the place of a box the runs tell on which side of it the break is.
        val breaks = HashSet<Int>()
        val breakBefore = HashSet<LayoutBox>()
        val breakAfter = HashSet<LayoutBox>()
        val here = ArrayList<LayoutBox>()
        var broken = false
        for (run in runs) {
            if (run.hardBreak) { breaks += text.size; breakAfter += here; here.clear(); broken = true }
            run.aside?.let { here += it; if (broken) breakBefore += it }
            for (cp in codePointsOf(run.text)) { text += cp; here.clear(); broken = false }
        }
        fun inWord(cp: Int) = cp != 0xFFFC && !(cp < 0x10000 && cp.toChar().isWhitespace())
        for (a in asides) {
            var start = a.at
            while (start > 0 && (if (start == a.at) a.box !in breakBefore else start !in breaks) && inWord(text[start - 1])) start--
            var end = a.at
            while (end < text.size && (if (end == a.at) a.box !in breakAfter else end !in breaks) && inWord(text[end])) end++
            a.wordStart = start
            a.wordEnd = end
            val spaced = a.box.spaceBefore || a.box.spaceAfter
            val letters = (start until a.at).any { text[it] >= 0x10000 || text[it].toChar().isLetterOrDigit() }
            val wide = a.at > 0 && a.at > start && eastAsianNoSpace(text[a.at - 1]) || a.at < end && eastAsianNoSpace(text[a.at])
            a.afterWord = letters && !wide && !spaced && a.at < end
            val joinsBefore = if (start == a.at) a.at > 0 && text[a.at - 1] == 0xFFFC else !letters || wide
            a.before = if (joinsBefore && !a.box.spaceBefore) KiteLineEnd.NONE else KiteLineEnd.SPACE
            a.after = if (spaced || a.afterWord || a.at == end) KiteLineEnd.SPACE else KiteLineEnd.NONE
        }
        textCuts = asides.filter { it.cutsWord }.map { it.at }
    }

    /**
     * The boxes in [runs] that can hold text of their own, in the order in which they read: each of [asides]
     * where [placeInWords] put it, and each inline-block before the U+FFFC that stands for it, which is on the
     * baseline of the last line in the box (CSS 2.1, 10.8.1). No line break changes these places.
     */
    private fun innerBoxes(asides: List<Aside>, runs: List<InlineRun>): List<InnerBox> {
        val blocks = placesOfBlocks(runs).map { (block, at) -> InnerBox(at, block) }
        return (asides.map { InnerBox(if (it.afterWord) it.wordEnd else it.at, it.box) } + blocks).sortedBy { it.at }
    }

    /**
     * The place in the block's text where [a] reads on [line]. One inside a word that goes on in the
     * next line reads before the word, so the halves still join.
     */
    private fun readingPlace(a: Aside, line: PositionedLine): Int {
        if (!a.afterWord) return a.at
        val lineEnd = line.sourceStart + line.sourceLength
        val whole = a.wordEnd <= lineEnd || line.end == KiteLineEnd.SPACE || line.end == KiteLineEnd.HARD
        return if (whole) minOf(a.wordEnd, lineEnd) else a.wordStart
    }

    /** The `clear` of a break that ends [runs], with no line after it to go down, or null. */
    private fun trailingClear(runs: List<InlineRun>): CssClear? =
        runs.lastOrNull { it.aside == null }?.takeIf { it.hardBreak && it.clear != CssClear.NONE }?.clear

    /** The room of those of [sides] whose element [frame] is [inside], or not. */
    private fun room(sides: List<BoxSide>, frame: InlineFrame?, inside: Boolean): Double =
        if (sides.isEmpty()) 0.0 else sides.sumOf { s -> if (generateSequence(frame) { it.parent }.any { it === s.owner } == inside) s.width else 0.0 }

    /**
     * The x of the place [at] in the text of [line]: after the text before it, else where the line starts. A
     * place in the element [frame] is inside the sides of it and of those around it, and outside of others (#1466).
     */
    private fun xInLine(line: PositionedLine, at: Int, frame: InlineFrame?, contentLeft: Double, contentW: Double, rtl: Boolean, blocksAt: Map<BlockBox, Int>): Double {
        var x: Double? = null
        // The sides that start at the text after the place, with the place inside them.
        var into = 0.0
        for (run in line.runs) {
            if (run.isAnnotation) continue
            val sources = run.sources ?: continue
            if (sources.any { it >= 0 } && sources.minOf { if (it < 0) Int.MAX_VALUE else it } == at) into = room(if (rtl) run.closes else run.opens, frame, inside = true)
            var pen = run.x
            for ((k, g) in run.glyphs.withIndex()) {
                val width = g.advanceWidth * run.fontSize / 1000.0
                if ((sources.getOrNull(k) ?: -1) in 0 until at) x = if (rtl) minOf(x ?: pen, pen) else maxOf(x ?: (pen + width), pen + width)
                pen += width
            }
            // Past the sides that end with the text before the place.
            val end = if (rtl) run.x else run.x + run.paintWidth
            if (x != null && x == (if (rtl) end else pen) && sources.none { it >= at }) x = if (rtl) end - room(run.opens, frame, inside = false) else end + room(run.closes, frame, inside = false)
        }
        for (im in line.images) if (im.source in 0 until at) {
            x = if (rtl) minOf(x ?: im.x, im.x) else maxOf(x ?: (im.x + im.width), im.x + im.width)
        }
        for (b in line.blocks) if ((blocksAt[b] ?: -1) in 0 until at) {
            x = if (rtl) minOf(x ?: b.x, b.x) else maxOf(x ?: b.x, b.x + b.borderBoxWidth)
        }
        if (x != null) return if (rtl) x - into else x + into
        // Before everything on the line. The marker of a list item is none of its text.
        val texts = line.runs.filter { !it.isAnnotation && it.sources != null }
        val starts = if (rtl) {
            texts.map { it.x + it.paintWidth + room(it.closes, frame, inside = false) } + line.images.map { it.x + it.width } + line.blocks.map { it.x + it.borderBoxWidth }
        } else {
            texts.map { it.x - room(it.opens, frame, inside = false) } + line.images.map { it.x } + line.blocks.map { it.x }
        }
        return (if (rtl) starts.maxOrNull() else starts.minOrNull()) ?: if (rtl) contentLeft + contentW else contentLeft
    }

    private fun layoutImage(box: ImageBox, contentLeft: Double, contentW: Double, topY: Double, placed: ComputedStyle? = null,
        /** For a picture on a line, how far across the lines its border box may reach. */
        lineRoom: Double? = null,
        /** True while [contentW] is no room yet, but a measure of the content: an svg with a ratio and no size has its viewBox size then. */
        measuring: Boolean = false,
    ) {
        val st = placed ?: pictureStyle(box.style, contentW)
        val ew = st.pageWidthPt ?: st.attrWidth(box.attrWidth)
        val eh = st.pageHeightPt ?: st.attrHeight(box.attrHeight)
        // A remote picture whose box is sized on both sides keeps that box whether or not its
        // bytes have landed, and the page paints it once they have (#38).
        val remoteBox = if (box.svg == null && isRemoteUrl(box.zipPath) && ew != null && eh != null && ew > 0.0 && eh > 0.0) ew to eh else null
        // SVG (inline <svg> preset, or a .svg file reference) sizes from its intrinsic
        // viewport and paints as vectors; raster images decode to a KiteImageData.
        val svg = box.ownSvg ?: box.svg ?: if (remoteBox == null && isSvg(box.zipPath)) loadSvg(box.zipPath) else null
        box.ownSvg = svg
        val intrinsicW: Double; val intrinsicH: Double
        val media = box.media
        if (svg != null) {
            intrinsicW = svg.width; intrinsicH = svg.height
        } else {
            val img = if (box.zipPath.isEmpty() || remoteBox != null) null else loadImage(box.zipPath)
            if (img != null && img.width > 0 && img.height > 0) {
                box.image = img
                intrinsicW = img.width.toDouble(); intrinsicH = img.height.toDouble()
            } else if (remoteBox != null) {
                intrinsicW = remoteBox.first; intrinsicH = remoteBox.second
            } else if (media != null) {
                // A media element without a poster keeps its room: 16:9 for a video, a 40 pt bar
                // for an audio player, at the content width unless the element says otherwise (#29).
                if (media.kind == EpubMediaKind.VIDEO) { intrinsicW = 16.0; intrinsicH = 9.0 } else { intrinsicW = contentW; intrinsicH = 40.0 }
            } else if (box.embed != null) {
                // A frame keeps the room of a browser's frame unless it says otherwise (#40).
                intrinsicW = EMBED_DEFAULT_WIDTH_PT; intrinsicH = EMBED_DEFAULT_HEIGHT_PT
            } else {
                box.x = contentLeft; box.y = topY; box.borderBoxWidth = 0.0; box.borderBoxHeight = 0.0
                box.drawWidth = 0.0; box.drawHeight = 0.0
                return
            }
        }
        val aspect = intrinsicH / intrinsicW
        // Honour explicit CSS width/height (then the HTML width/height attributes),
        // deriving the missing dimension from the intrinsic aspect ratio; fall back
        // to the intrinsic size. Scale down proportionally past max-width / content /
        // max-height so the image never overflows its column.
        // Fixed margins narrow the room; auto ones only place the image (CSS 2.1, 10.3.3).
        val mL = if (st.marginLeftAuto) 0.0 else st.marginLeftPt
        val mR = if (st.marginRightAuto) 0.0 else st.marginRightPt
        // CSS 2.1, 8.1: border and padding surround a replaced element's content too (#101).
        val inset = imageInset(st)
        val room = (contentW - mL - mR - inset.inlineStart - inset.inlineEnd).coerceAtLeast(1.0)
        val blockRoom = ((lineRoom ?: maxImageHeight) - inset.blockStart - inset.blockEnd).coerceAtLeast(1.0)
        // CSS Writing Modes 4, 7.2: replaced width/height remain physical in
        // vertical flow. Only their inline/block allocation swaps (#100).
        val physicalRoomW = if (vertical) blockRoom else room
        val physicalRoomH = if (vertical) room else blockRoom
        // object-fit fits the picture into this box when it paints, and leaves the box as it is (CSS Images 3, 4.5, #490).
        // Without a size of its own, a picture takes its intrinsic size, a CSS pixel (0.75 pt) for
        // each of its pixels or an SVG's user units, block or floated as inline (CSS 2.1, 10.3.2).
        // An SVG with a ratio and no size, and a media element, fill the room (#569).
        val natural = when {
            box.embed != null -> intrinsicW
            svg != null -> if (svg.hasIntrinsicSize || measuring) svg.width * 0.75 else null
            media == null && box.image != null -> intrinsicW * 0.75
            else -> null
        }
        var w = ew ?: (eh?.let { it / aspect } ?: natural ?: physicalRoomW)
        var h = eh ?: (w * aspect)
        // What the page has no room for makes the whole picture smaller, and what the styles say only its box.
        var shrunk = 1.0
        // A smaller box would cut an svg without a viewBox, so its limits make the whole picture smaller too.
        val cuts = svg != null && !svg.hasViewBox
        st.pageMaxWidthPt?.let { if (w > it) { val s = it / w; w = it; h *= s; if (cuts) shrunk *= s } }
        if (w > physicalRoomW) { val s = physicalRoomW / w; w = physicalRoomW; h *= s; shrunk *= s }
        // Style clamps (proportional), then the hard page-height cap last.
        st.pageMaxHeightPt?.let { if (h > it) { val k = it / h; h = it; w *= k; if (cuts) shrunk *= k } }
        st.pageMinWidthPt?.let { if (w < it) { val k = it / w; w = it; h *= k } }
        st.pageMinHeightPt?.let { if (h < it) { val k = it / h; h = it; w *= k } }
        if (h > physicalRoomH) { val s = physicalRoomH / h; h = physicalRoomH; w *= s; shrunk *= s }
        box.drawWidth = w; box.drawHeight = h
        // object-fit places the picture in its own size.
        box.svg = if (svg == null || st.objectFit != ObjectFit.FILL || shrunk <= 0.0) svg
        else svg.inUsedBox(w / shrunk / 0.75, h / shrunk / 0.75)
        val inlineSize = (if (vertical) h else w) + inset.inlineStart + inset.inlineEnd
        val blockSize = (if (vertical) w else h) + inset.blockStart + inset.blockEnd
        box.x = contentLeft + imageOffset(st, (contentW - inlineSize).coerceAtLeast(0.0), mL, mR)
        box.y = topY
        box.borderBoxWidth = inlineSize; box.borderBoxHeight = blockSize
    }

    /**
     * Where a block image sits across its line (CSS 2.1, 10.3.3, #171): at the
     * start edge plus its margin, centred only when both margins are auto. An
     * inline `<svg>` lifted into its own box still follows `text-align`.
     */
    private fun imageOffset(s: ComputedStyle, leftover: Double, mL: Double, mR: Double): Double = when {
        s.display == Display.INLINE || s.display == Display.INLINE_BLOCK -> when (resolvedAlign(s)) {
            TextAlign.RIGHT -> leftover
            TextAlign.CENTER -> leftover / 2
            TextAlign.JUSTIFY -> if (s.direction == Direction.RTL) leftover else 0.0
            else -> 0.0
        }
        s.marginLeftAuto && s.marginRightAuto -> leftover / 2
        s.marginLeftAuto || s.direction == Direction.RTL -> leftover - mR
        else -> mL
    }.coerceIn(0.0, leftover)

    // ---- flex layout ---------------------------------------------------------

    /**
     * One flex item while its container lays it out (#33). The sizes are border-box sizes on the
     * main axis. The margins are those at the main-start and main-end sides, an auto one as 0.
     */
    private class FlexItem(val box: LayoutBox, val flex: FlexStyle) {
        var marginStart = 0.0
        var marginEnd = 0.0
        var autoStart = false
        var autoEnd = false
        /** Whether a second pass lays the item out at the height it gets. */
        var again = false
        var base = 0.0
        var min = 0.0
        var max = Double.MAX_VALUE
        var hypo = 0.0
        var target = 0.0
        var frozen = false
        /** The distance from the item's border-box top to its first baseline. */
        var baseline = 0.0
        val outer: Double get() = marginStart + target + marginEnd

        /** Its paddings and borders on the main axis, which take no part in the shrinking (9.7, step 4c). */
        var insets = 0.0
        val scaledShrink: Double get() = flex.shrink * (base - insets).coerceAtLeast(0.0)
    }

    /**
     * Places the children of the flex container [box] as flex items (CSS Flexible Box Layout 1,
     * 9) in its content box, [contentW] wide at [contentLeft] and [contentTop]. [definiteHeight] is
     * the container's content height when its style fixes one, and [least] its minimum when none does. Returns the content height the
     * items need.
     */
    private fun layoutFlex(box: BlockBox, contentLeft: Double, contentW: Double, contentTop: Double, definiteHeight: Double?, least: Double): Double {
        val items = ArrayList<FlexItem>()
        for (child in box.children) {
            val pos = if (child is TextBlockBox) CssPosition.STATIC else child.style.position
            if (pos == CssPosition.ABSOLUTE || pos == CssPosition.FIXED) {
                queueAbs(child, box, contentLeft, contentLeft + contentW, contentTop, box.style.direction == Direction.RTL)
                continue
            }
            if (child is TableRowBox) continue
            // An anonymous item around loose text has the initial flex values, not its container's.
            items += FlexItem(child, if (child is TextBlockBox) FlexStyle() else child.style.flex)
        }
        // `order` moves an item on the screen, a stable sort keeping the source order among equals (5.4).
        items.sortBy { it.flex.order }
        if (items.isEmpty()) return 0.0
        return if (box.style.flex.row) flexRow(box, items, contentLeft, contentW, contentTop, definiteHeight, least)
        else flexColumn(box, items, contentLeft, contentW, contentTop, definiteHeight, least)
    }

    /** The outer size that a `flex-basis` of [size] gives [b], whose paddings and borders are [insets]: `box-sizing` applies to it too (7.2.3; #1175). */
    private fun flexBase(b: LayoutBox, size: Double, insets: Double): Double =
        if (b !is TextBlockBox && b.style.borderBox != null) maxOf(size, insets) else size + insets

    private fun flexRow(box: BlockBox, items: List<FlexItem>, contentLeft: Double, contentW: Double, contentTop: Double, ownHeight: Double?, least: Double): Double {
        // What is laid out inside recurses through this, so the arithmetic is in functions of its own: its variables would
        // take stack at each level of nested boxes.
        val fs = box.style.flex
        val fromRight = rowFromRight(box.style)
        rowBases(items, fromRight, contentW)
        val lines = flexLines(items, contentW, fs.columnGap, fs.wrap != FlexWrap.NOWRAP)
        for (line in lines) {
            resolveFlexibleLengths(line, contentW - fs.columnGap * (line.size - 1))
            for (item in line) {
                item.again = stretches(item, fs, contentW) && needsHeight(item.box)
                firstPass(item.box, contentLeft, contentTop, item.target, item.again, known = ownHeight != null && lines.size == 1)
                // An image keeps its own size, which can be less than the room it was given.
                item.target = item.box.borderBoxWidth
            }
        }
        val laid = lines.map { rowLine(it, fs) }
        val need = laid.sumOf { it.cross } + fs.rowGap * (laid.size - 1)
        val used = placeLines(laid, fs, contentTop, ownHeight, least)
        for (l in laid) {
            for (item in l.items) if (stretches(item, fs, contentW)) stretch(item.box, l.cross - marginTop(item.box) - marginBottom(item.box), item.again)
            placeRowLine(l.items, fs, fromRight, contentLeft, contentW, fs.columnGap, l.top, l.cross, l.baseline)
        }
        itemsNeed = need
        return used
    }

    /** Main-start is the right side in a right-to-left row and in a left-to-right reversed one. */
    private fun rowFromRight(s: ComputedStyle): Boolean = (s.direction == Direction.RTL) != (s.flex.direction == FlexDirection.ROW_REVERSE)

    /** The margins, base sizes and limits of the [items] of a row (9.2 and 4.5). */
    private fun rowBases(items: List<FlexItem>, fromRight: Boolean, contentW: Double) {
        for (item in items) {
            val b = item.box
            b.itemRoom = contentW
            val s = styleOf(b)
            val anonymous = b is TextBlockBox
            val left = if (anonymous || s.marginLeftAuto) 0.0 else s.marginLeftPt
            val right = if (anonymous || s.marginRightAuto) 0.0 else s.marginRightPt
            item.marginStart = if (fromRight) right else left
            item.marginEnd = if (fromRight) left else right
            item.autoStart = !anonymous && (if (fromRight) s.marginRightAuto else s.marginLeftAuto)
            item.autoEnd = !anonymous && (if (fromRight) s.marginLeftAuto else s.marginRightAuto)
            val insets = horizontalInsets(b)
            item.insets = insets
            val width = if (anonymous || b is ImageBox) null else s.widthPt
            // 9.2.3: the flex base size, from flex-basis, else from the width, else from the content.
            item.base = when (val basis = item.flex.basis) {
                is FlexBasis.Length -> flexBase(b, basis.pt, insets)
                is FlexBasis.Percent -> flexBase(b, basis.fraction * contentW, insets)
                FlexBasis.Content -> maxContentWidth(b, contentW)
                FlexBasis.Auto -> width?.let { it + insets } ?: maxContentWidth(b, contentW)
            }
            // 4.5: an item does not shrink below its content, or below its width when that is smaller.
            var min = if (!anonymous && s.minWidthPt != null) s.minWidthPt + insets else minContentWidth(b, contentW)
            if (width != null && (anonymous || s.minWidthPt == null)) min = minOf(min, width + insets)
            item.min = min
            item.max = maxOf(min, if (!anonymous && s.maxWidthPt != null) s.maxWidthPt + insets else Double.MAX_VALUE)
            item.hypo = item.base.coerceIn(item.min, item.max)
        }
    }

    /** One line of a row container: how high it is, where its baseline is and where it starts. */
    private class RowLine(val items: List<FlexItem>) { var cross = 0.0; var baseline = 0.0; var top = 0.0 }

    /** 9.4: the line is as tall as its tallest item, baseline items aligned on their baselines. */
    private fun rowLine(line: List<FlexItem>, fs: FlexStyle): RowLine {
        val l = RowLine(line)
        for (item in line) item.baseline = firstBaseline(item.box) ?: item.box.borderBoxHeight
        val aligned = line.filter { alignOf(it, fs) == FlexAlign.BASELINE }
        l.baseline = aligned.maxOfOrNull { marginTop(it.box) + it.baseline } ?: 0.0
        l.cross = line.maxOf { item ->
            if (alignOf(item, fs) == FlexAlign.BASELINE) l.baseline - item.baseline + item.box.borderBoxHeight + marginBottom(item.box)
            else marginTop(item.box) + item.box.borderBoxHeight + marginBottom(item.box)
        }
        return l
    }

    /** Gives the lines [laid] of a row container their tops, and returns the content height of the container. */
    private fun placeLines(laid: List<RowLine>, fs: FlexStyle, contentTop: Double, ownHeight: Double?, least: Double): Double {
        val rowGap = fs.rowGap
        val definiteHeight = ownHeight ?: least.takeIf { it > laid.sumOf { l -> l.cross } + rowGap * (laid.size - 1) }
        // The line of a container that does not wrap fills its fixed height (9.4, step 8).
        if (fs.wrap == FlexWrap.NOWRAP && definiteHeight != null) laid[0].cross = maxOf(laid[0].cross, definiteHeight)
        val used = laid.sumOf { it.cross } + rowGap * (laid.size - 1)
        // 8.4: align-content shares out the height that a fixed container has left over.
        var lineTop = contentTop
        var between = 0.0
        if (definiteHeight != null && fs.wrap != FlexWrap.NOWRAP) {
            val free = definiteHeight - used
            val (offset, spacing) = distribute(fs.alignContent, free, laid.size)
            val stretched = fs.alignContent == FlexJustify.STRETCH && free > 0.0
            // The lines of wrap-reverse start at the bottom.
            // `start` and `end` are the sides of the container, whichever way its lines run.
            lineTop += if (fs.wrap == FlexWrap.WRAP_REVERSE && free > 0.0 && !stretched && !fs.contentBySide) free - offset - spacing * (laid.size - 1) else offset
            between = spacing
            if (stretched) for (l in laid) l.cross += free / laid.size
        }
        for (l in if (fs.wrap == FlexWrap.WRAP_REVERSE) laid.asReversed() else laid) {
            l.top = lineTop
            lineTop += l.cross + rowGap + between
        }
        return if (definiteHeight != null) maxOf(definiteHeight, used) else used
    }

    /** Whether a row of [fs] gives the height of its line to [item]: a box whose own is auto, between margins that are not (9.4). An image keeps its aspect ratio instead. */
    private fun stretches(item: FlexItem, fs: FlexStyle, contentW: Double): Boolean {
        val b = item.box
        if (b is ImageBox || alignOf(item, fs) != FlexAlign.STRETCH) return false
        return b is TextBlockBox || (!b.style.marginTopAuto && !b.style.marginBottomAuto && heightBase.resolve(b.style, contentW).heightPt == null)
    }

    /** How far the `auto` margins at the start and the end of a side move a box that has [free] points beside it there, or null when none is (8.1). */
    private fun autoShift(start: Boolean, end: Boolean, free: Double): Double? = when {
        !start && !end -> null
        !start || free <= 0.0 -> 0.0
        end -> free / 2
        else -> free
    }

    /** Places the items of one row line along the line and across it. */
    private fun placeRowLine(
        line: List<FlexItem>, fs: FlexStyle, fromRight: Boolean,
        contentLeft: Double, contentW: Double, gap: Double, lineTop: Double, cross: Double, baseline: Double,
    ) {
        var free = contentW - line.sumOf { it.outer } - gap * (line.size - 1)
        // 8.1: auto margins take the free space before justify-content does.
        val autos = line.sumOf { (if (it.autoStart) 1 else 0) + (if (it.autoEnd) 1 else 0) }
        val autoShare = if (free > 0.0 && autos > 0) free / autos else 0.0
        if (autoShare > 0.0) free = 0.0
        val justify = when (fs.justify) {
            FlexJustify.LEFT -> if (fromRight) FlexJustify.END else FlexJustify.START
            FlexJustify.RIGHT -> if (fromRight) FlexJustify.START else FlexJustify.END
            else -> fs.justify
        }
        val (offset, between) = distribute(justify, free, line.size)
        var m = offset
        for (item in line) {
            val b = item.box
            m += item.marginStart + (if (item.autoStart) autoShare else 0.0)
            val x = if (fromRight) contentLeft + contentW - m - item.target else contentLeft + m
            m += item.target + item.marginEnd + (if (item.autoEnd) autoShare else 0.0) + gap + between
            val top = marginTop(b)
            val outerCross = top + b.borderBoxHeight + marginBottom(b)
            val auto = if (b is TextBlockBox) null else autoShift(b.style.marginTopAuto, b.style.marginBottomAuto, cross - outerCross)
            val y = lineTop + if (auto != null) top + auto else when (alignOf(item, fs)) {
                FlexAlign.END -> cross - outerCross + top
                FlexAlign.CENTER -> (cross - outerCross) / 2 + top
                FlexAlign.BASELINE -> baseline - item.baseline
                else -> top
            }
            shiftSubtree(b, x - b.x, y - b.y)
        }
    }

    private fun flexColumn(box: BlockBox, items: List<FlexItem>, contentLeft: Double, contentW: Double, contentTop: Double, definiteHeight: Double?, least: Double): Double {
        val fs = box.style.flex
        // A height that comes only from a `min-height` is none that a share counts from, as in browsers.
        val open = definiteHeight == null || heightBase.unknown
        for (item in items) {
            val width = columnItemWidth(item, fs, contentW)
            item.again = (definiteHeight != null || (least > 0.0 && item.flex.grow > 0.0)) && needsHeight(item.box)
            firstPass(item.box, contentLeft, contentTop, width, item.again, known = !open)
        }
        val mainSize = columnHeights(items, fs, contentW, definiteHeight, least)
        for (item in items) {
            val inside = if (item.again) shareBase(item, contentW, open) else null
            if (item.target < item.box.borderBoxHeight - FLEX_EPSILON) shrink(item.box, item.target, item.again, inside)
            else stretch(item.box, item.target, item.again, inside)
            // A container in the second pass can need more than in the first, and what follows it comes after it.
            if (itemContainer(item.box)) item.target = maxOf(item.target, item.box.borderBoxHeight)
        }
        placeColumn(box.style, items, contentLeft, contentW, contentTop, mainSize)
        itemsNeed = items.sumOf { it.marginStart + it.hypo + it.marginEnd } + fs.rowGap * (items.size - 1)
        return maxOf(mainSize, items.sumOf { it.outer } + fs.rowGap * (items.size - 1))
    }

    /**
     * What a share of a height in the [item] of a column counts from: the height it flexes to, or its own when it does not
     * flex, which its content can outgrow (9.8). In an [open] column only an item with a height or a basis of its own has one.
     */
    private fun shareBase(item: FlexItem, contentW: Double, open: Boolean): HeightBase {
        val s = heightBase.resolve(item.box.style, contentW)
        val basis = item.flex.basis
        if (open && !(basis is FlexBasis.Length && basis.pt > 0.0) && !(basis === FlexBasis.Auto && s.heightPt != null)) return HeightBase.ofItem(definiteHeight(s, null))
        val flexed = kotlin.math.abs(item.target - item.hypo) > FLEX_EPSILON
        val own = s.heightPt != null && basis !is FlexBasis.Length && basis !is FlexBasis.Percent
        return HeightBase.of(definiteHeight(s, if (flexed || !own) item.target else item.base))
    }

    private fun itemContainer(b: LayoutBox): Boolean = b is BlockBox && (b.style.display == Display.FLEX || b.style.display == Display.GRID)

    /** The cross size of [item] in a column: the whole width when it stretches, else the width its content asks. */
    private fun columnItemWidth(item: FlexItem, fs: FlexStyle, contentW: Double): Double {
        val b = item.box
        b.itemRoom = contentW
        val s = styleOf(b)
        val anonymous = b is TextBlockBox
        val left = if (anonymous || s.marginLeftAuto) 0.0 else s.marginLeftPt
        val right = if (anonymous || s.marginRightAuto) 0.0 else s.marginRightPt
        val room = (contentW - left - right).coerceAtLeast(0.0)
        item.autoStart = !anonymous && (if (fs.reverse) s.marginBottomAuto else s.marginTopAuto)
        item.autoEnd = !anonymous && (if (fs.reverse) s.marginTopAuto else s.marginBottomAuto)
        return when {
            !anonymous && b !is ImageBox && s.widthPt != null -> s.widthPt + horizontalInsets(b)
            alignOf(item, fs) == FlexAlign.STRETCH && (anonymous || !s.marginLeftAuto && !s.marginRightAuto) -> room
            else -> maxContentWidth(b, room).coerceAtMost(room)
        }
    }

    /** The heights of the [items] of a column, which their first pass measured (9.7), and that of the column, which it returns. */
    private fun columnHeights(items: List<FlexItem>, fs: FlexStyle, contentW: Double, definiteHeight: Double?, least: Double): Double {
        val gap = fs.rowGap
        for (item in items) {
            val b = item.box
            val inHeight = heightBase.resolve(b.style, contentW)
            val anonymous = b is TextBlockBox
            item.marginStart = marginTop(b)
            item.marginEnd = marginBottom(b)
            val insets = verticalInsets(b)
            item.insets = insets
            val content = b.borderBoxHeight
            item.base = when (val basis = item.flex.basis) {
                is FlexBasis.Length -> flexBase(b, basis.pt, insets)
                is FlexBasis.Percent -> definiteHeight?.let { flexBase(b, basis.fraction * it, insets) } ?: content
                else -> if (!anonymous && b !is ImageBox && inHeight.heightPt != null) inHeight.heightPt + insets else content
            }
            // Laid-out content is never cut, so an item never shrinks below it, but it does below a height of its own (4.5).
            item.min = if (b !is BlockBox || definiteHeight == null || inHeight.heightPt == null || itemContainer(b) && !item.again) content
            else maxOf(b.naturalHeight, insets + (inHeight.minHeightPt ?: 0.0)).coerceAtMost(content)
            item.max = maxOf(content, if (!anonymous && inHeight.maxHeightPt != null) inHeight.maxHeightPt + insets else Double.MAX_VALUE)
            item.hypo = item.base.coerceIn(item.min, item.max)
        }
        val mainSize = definiteHeight ?: maxOf(least, items.sumOf { it.marginStart + it.hypo + it.marginEnd } + gap * (items.size - 1))
        resolveFlexibleLengths(items, mainSize - gap * (items.size - 1))
        return mainSize
    }

    /** Places the [items] of a column of style [s], [mainSize] high. */
    private fun placeColumn(s: ComputedStyle, items: List<FlexItem>, contentLeft: Double, contentW: Double, contentTop: Double, mainSize: Double) {
        val fs = s.flex
        val rtl = s.direction == Direction.RTL
        val gap = fs.rowGap
        var free = mainSize - items.sumOf { it.outer } - gap * (items.size - 1)
        // 8.1: auto margins take the free space before justify-content does.
        val autos = items.sumOf { (if (it.autoStart) 1 else 0) + (if (it.autoEnd) 1 else 0) }
        val autoShare = if (free > 0.0 && autos > 0) free / autos else 0.0
        if (autoShare > 0.0) free = 0.0
        val justify = when (fs.justify) {
            FlexJustify.LEFT, FlexJustify.RIGHT -> FlexJustify.START
            else -> fs.justify
        }
        val (offset, between) = distribute(justify, free, items.size)
        var m = offset
        for (item in items) {
            val b = item.box
            m += item.marginStart + (if (item.autoStart) autoShare else 0.0)
            val y = if (fs.reverse) contentTop + mainSize - m - item.target else contentTop + m
            m += item.target + item.marginEnd + (if (item.autoEnd) autoShare else 0.0) + gap + between
            val style = styleOf(b)
            val left = if (b is TextBlockBox || style.marginLeftAuto) 0.0 else style.marginLeftPt
            val right = if (b is TextBlockBox || style.marginRightAuto) 0.0 else style.marginRightPt
            val slack = contentW - left - b.borderBoxWidth - right
            // Across a column, start is the left side, or the right one in a right-to-left container.
            val auto = if (b is TextBlockBox) null else autoShift(b.style.marginLeftAuto, b.style.marginRightAuto, slack)
            val x = contentLeft + left + (auto ?: when (alignOf(item, fs)) {
                FlexAlign.CENTER -> slack / 2
                FlexAlign.END -> if (rtl) 0.0 else slack
                FlexAlign.STRETCH -> 0.0
                else -> if (rtl) slack else 0.0
            })
            shiftSubtree(b, x - b.x, y - b.y)
        }
    }

    /** The items in lines no longer than [room] with [gap] between them, or in one line when they do not wrap (9.3). */
    private fun flexLines(items: List<FlexItem>, room: Double, gap: Double, wrap: Boolean): List<List<FlexItem>> {
        if (!wrap) return listOf(items)
        val lines = ArrayList<List<FlexItem>>()
        var line = ArrayList<FlexItem>()
        var used = 0.0
        for (item in items) {
            val outer = item.marginStart + item.hypo + item.marginEnd
            if (line.isNotEmpty() && used + gap + outer > room + FLEX_EPSILON) {
                lines += line
                line = ArrayList()
                used = 0.0
            }
            used += if (line.isEmpty()) outer else gap + outer
            line += item
        }
        if (line.isNotEmpty()) lines += line
        return lines
    }

    /**
     * 9.7: grows or shrinks the [items] of one line to fill [room], by their grow and their
     * shrink scaled by base size, freezing each item that meets its min or max until none moves.
     */
    private fun resolveFlexibleLengths(items: List<FlexItem>, room: Double) {
        val growing = items.sumOf { it.marginStart + it.hypo + it.marginEnd } < room
        for (item in items) {
            item.target = item.hypo
            val factor = if (growing) item.flex.grow else item.flex.shrink
            item.frozen = factor == 0.0 || (growing && item.base > item.hypo) || (!growing && item.base < item.hypo)
        }
        fun freeSpace() = room - items.sumOf { it.marginStart + it.marginEnd + if (it.frozen) it.target else it.base }
        val initialFree = freeSpace()
        repeat(items.size + 1) {
            val open = items.filter { !it.frozen }
            if (open.isEmpty()) return
            var free = freeSpace()
            // A sum of factors below 1 hands out only that share of the space (9.7, step 4b).
            val factors = open.sumOf { if (growing) it.flex.grow else it.flex.shrink }
            if (factors < 1.0 && kotlin.math.abs(initialFree * factors) < kotlin.math.abs(free)) free = initialFree * factors
            val scaled = open.sumOf { it.scaledShrink }
            for (item in open) {
                item.target = when {
                    growing -> item.base + free * item.flex.grow / factors
                    scaled > 0.0 -> item.base + free * item.scaledShrink / scaled
                    else -> item.base
                }
            }
            var violation = 0.0
            val clamped = HashMap<FlexItem, Double>()
            for (item in open) {
                val c = item.target.coerceIn(item.min, item.max)
                violation += c - item.target
                clamped[item] = c
            }
            for (item in open) {
                val c = clamped.getValue(item)
                val freeze = when {
                    violation == 0.0 -> true
                    violation > 0.0 -> c > item.target
                    else -> c < item.target
                }
                item.target = c
                if (freeze) item.frozen = true
            }
        }
    }

    /**
     * Where the first of [count] items or lines starts, and the extra space between two of them,
     * when [justify] shares out [free]. Space that is not there falls back to the start (8.2).
     */
    private fun distribute(justify: FlexJustify, free: Double, count: Int): Pair<Double, Double> = when (justify) {
        FlexJustify.END -> free to 0.0
        FlexJustify.CENTER -> free / 2 to 0.0
        FlexJustify.SPACE_BETWEEN -> if (free > 0.0 && count > 1) 0.0 to free / (count - 1) else 0.0 to 0.0
        FlexJustify.SPACE_AROUND -> if (free > 0.0) free / count / 2 to free / count else 0.0 to 0.0
        FlexJustify.SPACE_EVENLY -> if (free > 0.0) free / (count + 1) to free / (count + 1) else 0.0 to 0.0
        else -> 0.0 to 0.0
    }

    private fun alignOf(item: FlexItem, container: FlexStyle): FlexAlign =
        item.flex.alignSelf.takeIf { it != FlexAlign.AUTO } ?: container.alignItems

    /** Lays [b] out as a flex item with its border box [width] wide from [left] at [top]. */
    private fun layoutFlexItem(b: LayoutBox, left: Double, top: Double, width: Double) {
        when (b) {
            is BlockBox -> layoutBlock(b, left, width, top, forcedWidth = width)
            is TextBlockBox -> layoutTextBlock(b, left, width, top)
            is ImageBox -> {
                // The image's own margins would narrow and move it, so they sit outside the room it gets.
                // The item's width already took in a width in percent of the container (#1203).
                layoutFlexPicture(b, left, top, width)
            }
            is TableBox -> layoutTable(b, left, width, top)
            is TableRowBox -> {}
        }
    }

    private fun layoutFlexPicture(b: ImageBox, left: Double, top: Double, width: Double) {
        val s = heightBase.resolve(b.style, b.itemRoom ?: width).let { if (b.style.percents?.containsKey("width") == true) it.copy(widthPt = (width - horizontalInsets(it)).coerceAtLeast(0.0)) else it }
        val mL = if (s.marginLeftAuto) 0.0 else s.marginLeftPt
        val mR = if (s.marginRightAuto) 0.0 else s.marginRightPt
        layoutImage(b, left - mL, width + mL + mR, top, s)
    }

    /**
     * The border-box width [b] takes when nothing wraps its text, its max-content width. [room]
     * is the width an image or a table is measured in.
     */
    private fun maxContentWidth(b: LayoutBox, room: Double): Double = when (b) {
        is TextBlockBox -> unwrapped[b] ?: textMaxContent(b).also { unwrapped[b] = it }
        is BlockBox -> {
            val s = styleOf(b)
            // A share of a grid column is none while the column takes its width from the item (CSS Sizing 3, 5.2.1).
            s.widthPt?.takeUnless { b.itemRoom == 0.0 && s.percents?.containsKey("width") == true }?.let { it + horizontalInsets(b) } ?: run {
                // An earlier layout may have left the room of another width.
                fun outer(c: LayoutBox): Double { c.itemRoom = null; return maxContentWidth(c, room) + horizontalMargins(c) }
                val inner = if (s.display == Display.FLEX && s.flex.row) {
                    val shown = b.children.filter { it !is TableRowBox && (it is TextBlockBox || (it.style.position != CssPosition.ABSOLUTE && it.style.position != CssPosition.FIXED)) }
                    shown.sumOf(::outer) + s.flex.columnGap * (shown.size - 1).coerceAtLeast(0)
                } else {
                    // Absolute boxes take no room, and floats stand side by side (CSS 2.1, 9.3 and 9.5.1).
                    val inFlow = b.children.filter { it is TextBlockBox || !it.style.outOfFlow }.maxOfOrNull(::outer) ?: 0.0
                    maxOf(inFlow, b.children.filter { it !is TextBlockBox && it.style.cssFloat != CssFloat.NONE }.sumOf(::outer))
                }
                inner + horizontalInsets(b)
            }
        }
        is ImageBox -> {
            layoutImage(b, 0.0, room, 0.0)
            val s = b.style
            val sized = s.widthPt != null || s.heightPt != null || b.attrWidth != null || b.attrHeight != null
            // Without a size of its own, an image's content is its natural size, a CSS pixel (0.75 pt)
            // for an image pixel, where an SVG with only a viewBox would fill its column (#35, #569).
            val natural = if (sized) null else ((b.ownSvg ?: b.svg)?.width ?: b.image?.width?.toDouble())?.times(0.75)
            if (natural == null) b.borderBoxWidth else minOf(b.borderBoxWidth, natural + horizontalInsets(b))
        }
        is TableBox -> room
        is TableRowBox -> 0.0
    }

    /**
     * The border-box width the content of [b] cannot go below without breaking a word, its
     * min-content width. The item's own width is not part of it (4.5).
     */
    private fun minContentWidth(b: LayoutBox, room: Double): Double = when (b) {
        is TextBlockBox -> measureContent(b).minimum
        is BlockBox -> measureContent(b).minimum + horizontalInsets(b)
        is ImageBox -> maxContentWidth(b, room)
        else -> 0.0
    }

    /** The longest line of [box]'s text, laid out with room enough that no line wraps. */
    private fun textMaxContent(box: TextBlockBox): Double {
        // The floats around the box say nothing about its own content.
        val around = activeFloats
        activeFloats = ArrayList()
        val cells = laidCells
        laidCells = HashMap()
        layoutAtoms(box.runs, FLEX_UNBOUNDED)
        val lines = layoutInline(box.runs, FLEX_UNBOUNDED, 0.0, 0.0, box.style, box.marker, box.markerColor, firstLineStyle = box.firstLineStyle)
        laidCells = cells
        activeFloats = around
        var widest = 0.0
        for ((i, ln) in lines.withIndex()) {
            var lo = Double.MAX_VALUE
            var hi = -Double.MAX_VALUE
            for (r in ln.runs) { lo = minOf(lo, r.x); hi = maxOf(hi, r.x + r.paintWidth) }
            for (im in ln.images) { lo = minOf(lo, im.x - im.before); hi = maxOf(hi, im.x + (if (vertical) im.height else im.width) + im.after) }
            for (b in ln.blocks) { lo = minOf(lo, b.x - b.style.marginLeftPt); hi = maxOf(hi, b.x + b.borderBoxWidth + b.style.marginRightPt) }
            if (hi > lo) widest = maxOf(widest, hi - lo + if (i == 0) box.style.textIndentPt.coerceAtLeast(0.0) else 0.0)
        }
        // The floats in the text stand beside its longest line.
        for (a in asidesIn(box.runs)) if (a.box.style.cssFloat != CssFloat.NONE) widest += maxContentWidth(a.box, pageCb.width) + horizontalMargins(a.box)
        // A hair more than the text keeps the final layout from breaking it on a rounding difference.
        return if (widest > 0.0) widest + FLEX_EPSILON else 0.0
    }

    /** The distance from [b]'s border-box top to its first line's baseline, or null when it has no line. */
    private fun firstBaseline(b: LayoutBox): Double? = when (b) {
        is TextBlockBox -> b.lines.firstOrNull()?.let { it.yTop + it.ascent - b.y }
        is BlockBox -> b.children.firstNotNullOfOrNull { c -> firstBaseline(c)?.let { it + c.y - b.y } }
        else -> null
    }

    /** The style of [b], with the percentages of widths of a flex or a grid item resolved. */
    private fun styleOf(b: LayoutBox): ComputedStyle = b.itemRoom?.let { b.style.within(it) } ?: b.style

    private fun horizontalInsets(b: LayoutBox): Double = if (b is TextBlockBox) 0.0 else horizontalInsets(styleOf(b))

    private fun horizontalInsets(s: ComputedStyle): Double = s.borderLeft.effective + s.paddingLeftPt + s.paddingRightPt + s.borderRight.effective

    private fun verticalInsets(b: LayoutBox): Double = if (b is TextBlockBox) 0.0 else verticalInsets(styleOf(b))

    private fun verticalInsets(s: ComputedStyle): Double = s.borderTop.effective + s.paddingTopPt + s.paddingBottomPt + s.borderBottom.effective

    private fun horizontalMargins(b: LayoutBox): Double = if (b is TextBlockBox) 0.0 else styleOf(b).let {
        (if (it.marginLeftAuto) 0.0 else it.marginLeftPt) + (if (it.marginRightAuto) 0.0 else it.marginRightPt)
    }

    private fun marginTop(b: LayoutBox): Double = if (b is TextBlockBox) 0.0 else styleOf(b).marginTopPt

    private fun marginBottom(b: LayoutBox): Double = if (b is TextBlockBox) 0.0 else styleOf(b).marginBottomPt

    // ---- multi-column layout ---------------------------------------------------

    /**
     * A piece of a set of columns that moves into a column whole: a line, a block image, or a
     * box kept together (#34). [move] shifts it and all it holds.
     */
    private class ColumnUnit(val top: Double, val bottom: Double, val move: (Double, Double) -> Unit) {
        var dx = 0.0
        var dy = 0.0
    }

    /**
     * Lays the children of [box] out in [count] columns with [gap] between them (CSS Multi-column
     * Layout 1). Each run of children between two that span the columns lays out in one column's
     * width, then moves into balanced columns. Returns the content height the columns take.
     */
    private fun layoutColumns(box: BlockBox, contentLeft: Double, contentW: Double, contentTop: Double, count: Int, gap: Double): Double {
        val colW = ((contentW - gap * (count - 1)) / count).coerceAtLeast(1.0)
        box.inColumns = true
        box.columnRules.clear()
        var y = contentTop
        var run = ArrayList<LayoutBox>()
        fun flush() {
            if (run.isNotEmpty()) y = columnRun(box, run, contentLeft, colW, gap, count, y)
            run = ArrayList()
        }
        for (child in box.children) {
            val pos = if (child is TextBlockBox) CssPosition.STATIC else child.style.position
            if (pos == CssPosition.ABSOLUTE || pos == CssPosition.FIXED) {
                queueAbs(child, box, contentLeft, contentLeft + contentW, contentTop, box.style.direction == Direction.RTL)
                continue
            }
            if (child !is TextBlockBox && child.style.columns.spanAll) {
                flush()
                // 6.1: a spanning element takes the whole width, between two sets of columns.
                layoutChild(child, contentLeft, contentW, y + marginTop(child))
                y = child.bottom + marginBottom(child)
            } else {
                run += child
            }
        }
        flush()
        return y - contentTop
    }

    /**
     * Lays [children] out in one column [colW] wide at [top], then moves them into [count]
     * columns. They balance (7.1) when they fit a page. A longer run starts a page, fills whole
     * pages of columns, and balances the last one, so the reading order stays column after column.
     * Returns the bottom of the columns.
     */
    private fun columnRun(box: BlockBox, children: List<LayoutBox>, left: Double, colW: Double, gap: Double, count: Int, top: Double): Double {
        var cursor = top
        var prevBottom = 0.0
        var first = true
        val rtl = box.style.direction == Direction.RTL
        for (child in children) {
            if (child !is TextBlockBox && child.style.cssFloat != CssFloat.NONE) {
                placeFloat(child, left, colW, cursor + prevBottom)
                continue
            }
            if (child !is TextBlockBox && child.style.clear != CssClear.NONE) cursor = maxOf(cursor, clearY(child.style.clear))
            val topMargin = marginTop(child)
            layoutChild(child, left, colW, cursor + if (first) topMargin else maxOf(prevBottom, topMargin), rtl)
            cursor = child.bottom
            prevBottom = marginBottom(child)
            first = false
        }
        val units = ArrayList<ColumnUnit>()
        val holders = ArrayList<Pair<LayoutBox, ColumnUnit>>()
        for (child in children) columnUnits(child, units, holders)
        if (units.isEmpty()) return cursor + prevBottom
        val pageHeight = maxImageHeight
        val longRun = columnsNeeded(units, 0, pageHeight) > count
        // A run that crosses a page starts one, so each page holds whole columns.
        if (longRun) children.first().forcedBreakBefore = true
        var i = 0
        var chunkTop = units.first().top
        var bottom = chunkTop
        while (i < units.size) {
            // Each page of columns is a page tall, and the last one balances.
            val height = if (columnsNeeded(units, i, pageHeight) > count) pageHeight else balancedHeight(units, i, count)
            var used = 0
            var chunkBottom = chunkTop
            for (col in 0 until count) {
                if (i >= units.size) break
                val colTop = units[i].top
                val start = i
                while (i < units.size && (i == start || units[i].bottom - colTop <= height + FLEX_EPSILON)) {
                    val u = units[i]
                    u.dx = col * (colW + gap)
                    u.dy = chunkTop + (u.top - colTop) - u.top
                    u.move(u.dx, u.dy)
                    chunkBottom = maxOf(chunkBottom, u.bottom + u.dy)
                    i++
                }
                used++
            }
            box.style.columns.rule?.let { rule ->
                for (col in 1 until used) {
                    val x = left + col * (colW + gap) - gap / 2 - rule.width / 2
                    columnRule(box, rule, x, chunkTop, chunkBottom - chunkTop)
                }
            }
            bottom = chunkBottom
            if (i < units.size) chunkTop += pageHeight
        }
        // A block that holds units moved with its first one, so its place and its anchors follow them.
        for ((holder, firstUnit) in holders) { holder.x += firstUnit.dx; holder.y += firstUnit.dy }
        return bottom
    }

    /** The units of [b], in order: its lines, or [b] whole when it is kept together. */
    private fun columnUnits(b: LayoutBox, out: MutableList<ColumnUnit>, holders: MutableList<Pair<LayoutBox, ColumnUnit>>) {
        when (b) {
            is TextBlockBox -> for (line in b.lines) out += ColumnUnit(line.yTop, line.yTop + line.height) { dx, dy -> moveLine(line, dx, dy) }
            is BlockBox -> if (keptTogether(b)) {
                out += ColumnUnit(b.y, b.bottom) { dx, dy -> shiftSubtree(b, dx, dy) }
            } else {
                val before = out.size
                for (c in b.children) columnUnits(c, out, holders)
                if (out.size > before) holders += b to out[before]
            }
            is TableRowBox -> {}
            else -> out += ColumnUnit(b.y, b.bottom) { dx, dy -> shiftSubtree(b, dx, dy) }
        }
    }

    /** True for a block that moves into a column whole: one that paints a box, keeps together or lays out its own items. */
    private fun keptTogether(b: BlockBox): Boolean {
        val s = b.style
        val painted = s.backgroundColor != null || s.backgroundLayers.isNotEmpty() || s.shadows.isNotEmpty() ||
            s.borderTop.effective > 0 || s.borderRight.effective > 0 || s.borderBottom.effective > 0 || s.borderLeft.effective > 0
        return painted || s.breakInsideAvoid || b.hasEffects || b.linkHref != null || b.embed != null || b.inColumns ||
            s.display == Display.FLEX || s.display == Display.GRID
    }

    /** How many columns of [height] the units from [from] fill, never splitting a unit. */
    private fun columnsNeeded(units: List<ColumnUnit>, from: Int, height: Double): Int {
        if (from >= units.size) return 0
        var columns = 1
        var colTop = units[from].top
        for (k in from + 1 until units.size) {
            val u = units[k]
            if (u.bottom - colTop > height + FLEX_EPSILON) {
                columns++
                colTop = u.top
            }
        }
        return columns
    }

    /** The least column height at which the units from [from] fit [count] columns (7.1). */
    private fun balancedHeight(units: List<ColumnUnit>, from: Int, count: Int): Double {
        val total = units.last().bottom - units[from].top
        var lo = total / count
        var hi = total
        if (columnsNeeded(units, from, lo) <= count) return lo
        repeat(40) {
            val mid = (lo + hi) / 2
            if (columnsNeeded(units, from, mid) <= count) hi = mid else lo = mid
        }
        return hi
    }

    /** Adds a rule [height] tall at [x] and [top] to [box]'s columns, as a box with a left border. */
    private fun columnRule(box: BlockBox, rule: Edge, x: Double, top: Double, height: Double) {
        if (height <= 0.0) return
        val style = ComputedStyle.initial(box.style.fontSizePt).copy(borderLeft = rule)
        box.columnRules += BlockBox(style, emptyList()).also {
            it.x = x
            it.y = top
            it.borderBoxWidth = rule.width
            it.borderBoxHeight = height
        }
    }

    // ---- grid layout ---------------------------------------------------------

    /** One grid item while its container lays it out: its area, in tracks counted from 0 (#35). */
    private class GridItem(val box: LayoutBox, val grid: GridStyle, val flex: FlexStyle) {
        var col = -1
        var colSpan = 1
        var row = -1
        var rowSpan = 1
        /** Whether the item takes the height of its area, and whether a second pass lays it out at that height. */
        var stretches = false
        var again = false
        /** The area of the item, from the content box of the grid, and whether its rows have a height of their own. */
        var areaX = 0.0
        var areaY = 0.0
        var areaW = 0.0
        var areaH = 0.0
        var fixedRows = false
    }

    /** One track while its container sizes it: its base size, its growth limit and its sizing functions. */
    private class GridTrackSize(val size: GridTrack) {
        var base = 0.0
        var limit = 0.0
        val fr: Double get() = (size.max as? GridSize.Fraction)?.fr ?: 0.0
        val flexible: Boolean get() = size.max is GridSize.Fraction
        val content: Boolean get() = size.min.intrinsic
    }

    /**
     * Places the children of the grid container [box] in its grid (CSS Grid Layout 1): it places
     * the items (8.5), sizes the columns, lays each item out at its area's width, sizes the rows
     * from the items (11), and aligns each item in its area. Returns the content height it needs.
     */
    private fun layoutGrid(box: BlockBox, contentLeft: Double, contentW: Double, contentTop: Double, ownHeight: Double?, least: Double): Double {
        // The arithmetic is in functions of its own, as in [flexRow]: this one takes stack at each level of nested boxes.
        val s = box.style
        val items = gridItems(box, contentLeft, contentW, contentTop)
        if (items.isEmpty()) { itemsNeed = 0.0; return ownHeight ?: 0.0 }
        val rows = placeInTracks(items, s, contentW, ownHeight, least)
        // The height of the area of an item is known only after the rows.
        val around = heightBase
        heightBase = HeightBase.AUTO
        for (item in items) {
            val width = gridItemWidth(item, s)
            item.again = item.box is BlockBox && hasHeightShare(item.box.style) || item.stretches && needsHeight(item.box)
            firstPass(item.box, contentLeft, contentTop, width, item.again, known = ownHeight != null || item.fixedRows)
        }
        heightBase = around
        val need = if (ownHeight == null) Double.MAX_VALUE else gridRowsNeed(rows, items, s.flex.rowGap)
        val height = gridRows(rows, items, s, ownHeight, least)
        for (item in items) {
            val b = item.box
            heightBase = HeightBase.of(item.areaH)
            if (b is ImageBox && hasHeightShare(b.style)) layoutFlexItem(b, contentLeft, contentTop, (item.areaW - horizontalMargins(b)).coerceAtLeast(0.0))
            else if (item.stretches) stretch(b, item.areaH - marginTop(b) - marginBottom(b), item.again)
            else if (item.again) { secondPass(b, null); follow(b) }
            heightBase = around
            placeInArea(item, s, contentLeft, contentW, contentTop)
        }
        itemsNeed = need
        return height
    }

    /** The height of the [rows] of a grid for its [items] when it has none of its own. */
    private fun gridRowsNeed(rows: List<GridTrackSize>, items: List<GridItem>, gap: Double): Double {
        sizeGridRows(rows, items, null, gap, false, null)
        return rows.sumOf { it.base } + gap * (rows.size - 1)
    }

    /** The items of the grid [box], in the order that they are placed in. */
    private fun gridItems(box: BlockBox, contentLeft: Double, contentW: Double, contentTop: Double): List<GridItem> {
        val items = ArrayList<GridItem>()
        for (child in box.children) {
            val pos = if (child is TextBlockBox) CssPosition.STATIC else child.style.position
            if (pos == CssPosition.ABSOLUTE || pos == CssPosition.FIXED) {
                queueAbs(child, box, contentLeft, contentLeft + contentW, contentTop, box.style.direction == Direction.RTL)
                continue
            }
            if (child is TableRowBox) continue
            // Loose text is an anonymous item with the initial values, not its container's.
            val anonymous = child is TextBlockBox
            items += GridItem(child, if (anonymous) GridStyle() else child.style.grid, if (anonymous) FlexStyle() else child.style.flex)
        }
        // order-modified document order places the items (8.5).
        items.sortBy { it.flex.order }
        return items
    }

    /** Gives [items] their places and the widths of their areas in a grid of style [s], and returns its rows, which have no height yet. */
    private fun placeInTracks(items: List<GridItem>, s: ComputedStyle, contentW: Double, ownHeight: Double?, least: Double): List<GridTrackSize> {
        val g = s.grid
        val colGap = s.flex.columnGap
        val columns = expandTracks(g.columns, contentW, colGap)
        val rows = expandTracks(g.rows, ownHeight ?: least.takeIf { it > 0.0 }, s.flex.rowGap)
        placeGridItems(items, columns.size, rows.size)
        val colCount = maxOf(columns.size, items.maxOf { it.col + it.colSpan })
        val rowCount = maxOf(rows.size, items.maxOf { it.row + it.rowSpan })
        val cols = List(colCount) { GridTrackSize(columns.getOrNull(it) ?: g.autoColumns) }
        sizeGridColumns(cols, items, contentW, colGap, stretch = s.flex.justify == FlexJustify.STRETCH)
        val (colStart, colBetween) = distribute(s.flex.justify, contentW - cols.sumOf { it.base } - colGap * (colCount - 1), colCount)
        val colX = trackStarts(cols, colStart, colGap + colBetween)
        val tracks = List(rowCount) { GridTrackSize(rows.getOrNull(it) ?: g.autoRows) }
        for (item in items) {
            item.areaX = colX[item.col]
            item.areaW = (item.col until item.col + item.colSpan).sumOf { cols[it].base } + (colGap + colBetween) * (item.colSpan - 1)
            item.fixedRows = (item.row until item.row + item.rowSpan).all { r -> tracks[r].size.let { it.min is GridSize.Fixed && it.max is GridSize.Fixed } }
        }
        return tracks
    }

    /** Where each of [tracks] starts, the first at [start], with [gap] between them. */
    private fun trackStarts(tracks: List<GridTrackSize>, start: Double, gap: Double): DoubleArray {
        val out = DoubleArray(tracks.size)
        var at = start
        for (i in tracks.indices) { out[i] = at; at += tracks[i].base + gap }
        return out
    }

    /** The border-box width that a table never goes below, that of the longest words of its columns, or 0 for any other box (CSS Tables 3, 3.9.1). */
    private fun leastTableWidth(b: LayoutBox): Double = if (b is TableBox) (measureTable(b).minimum - horizontalMargins(b)).coerceAtLeast(0.0) else 0.0

    /** The width that [item] is laid out at: that of its area, or its own when it does not stretch. */
    private fun gridItemWidth(item: GridItem, s: ComputedStyle): Double {
        val b = item.box
        val anonymous = b is TextBlockBox
        item.stretches = gridAlign(item, s) == FlexAlign.STRETCH && b !is ImageBox &&
            (anonymous || (b.style.heightPt == null && !b.style.marginTopAuto && !b.style.marginBottomAuto))
        b.itemRoom = item.areaW
        val style = styleOf(b)
        val left = if (anonymous || style.marginLeftAuto) 0.0 else style.marginLeftPt
        val right = if (anonymous || style.marginRightAuto) 0.0 else style.marginRightPt
        val room = (item.areaW - left - right).coerceAtLeast(0.0)
        val own = if (anonymous || b is ImageBox) null else style.widthPt
        return when {
            own != null -> maxOf(own + horizontalInsets(b), leastTableWidth(b).coerceAtMost(room))
            justifyOf(item, s.grid) == FlexAlign.STRETCH && (anonymous || !b.style.marginLeftAuto && !b.style.marginRightAuto) -> room
            else -> maxContentWidth(b, room).coerceAtMost(room)
        }
    }

    /** Sizes the [rows] for the [items], which are laid out, and gives these the heights of their areas. Returns the content height of the grid. */
    private fun gridRows(rows: List<GridTrackSize>, items: List<GridItem>, s: ComputedStyle, ownHeight: Double?, least: Double): Double {
        val rowGap = s.flex.rowGap
        val stretch = s.flex.alignContent == FlexJustify.STRETCH
        sizeGridRows(rows, items, ownHeight, rowGap, stretch, ownHeight)
        val definiteHeight = ownHeight ?: least.takeIf { it > rows.sumOf { t -> t.base } + rowGap * (rows.size - 1) }
        if (ownHeight == null && definiteHeight != null) sizeGridRows(rows, items, definiteHeight, rowGap, stretch, null)
        val used = rows.sumOf { it.base } + rowGap * (rows.size - 1)
        val (rowStart, rowBetween) = if (definiteHeight != null) distribute(s.flex.alignContent, definiteHeight - used, rows.size) else 0.0 to 0.0
        val rowY = trackStarts(rows, rowStart, rowGap + rowBetween)
        for (item in items) {
            item.areaY = rowY[item.row]
            item.areaH = (item.row until item.row + item.rowSpan).sumOf { rows[it].base } + (rowGap + rowBetween) * (item.rowSpan - 1)
        }
        return if (definiteHeight != null) maxOf(definiteHeight, used) else used
    }

    /** Moves [item] to its place in its area, in a grid of style [s]. */
    private fun placeInArea(item: GridItem, s: ComputedStyle, contentLeft: Double, contentW: Double, contentTop: Double) {
        val rtl = s.direction == Direction.RTL
        val b = item.box
        val anonymous = b is TextBlockBox
        val style = styleOf(b)
        val mL = if (anonymous || style.marginLeftAuto) 0.0 else style.marginLeftPt
        val mR = if (anonymous || style.marginRightAuto) 0.0 else style.marginRightPt
        val slackX = item.areaW - mL - b.borderBoxWidth - mR
        val startAuto = !anonymous && (if (rtl) b.style.marginRightAuto else b.style.marginLeftAuto)
        val endAuto = !anonymous && (if (rtl) b.style.marginLeftAuto else b.style.marginRightAuto)
        val dx = mL + (autoShift(startAuto, endAuto, slackX) ?: when (justifyOf(item, s.grid)) {
            FlexAlign.CENTER -> slackX / 2
            FlexAlign.END -> slackX
            else -> 0.0
        })
        // Columns run from the right edge in a right-to-left container.
        val x = if (rtl) contentLeft + contentW - item.areaX - dx - b.borderBoxWidth else contentLeft + item.areaX + dx
        val slackY = item.areaH - marginTop(b) - b.borderBoxHeight - marginBottom(b)
        val dy = marginTop(b) + (autoShift(!anonymous && b.style.marginTopAuto, !anonymous && b.style.marginBottomAuto, slackY) ?: when (gridAlign(item, s)) {
            FlexAlign.CENTER -> slackY / 2
            FlexAlign.END -> slackY
            else -> 0.0
        })
        shiftSubtree(b, x - b.x, contentTop + item.areaY + dy - b.y)
    }

    private fun gridAlign(item: GridItem, container: ComputedStyle): FlexAlign = item.flex.alignSelf.takeIf { it != FlexAlign.AUTO } ?: container.flex.alignItems

    private fun justifyOf(item: GridItem, container: GridStyle): FlexAlign {
        val own = item.grid.justifySelf.takeIf { it != FlexAlign.AUTO } ?: container.justifyItems
        // An image keeps its own size across its area (6.6, a replaced element's normal is start).
        return if (own == FlexAlign.STRETCH && item.box is ImageBox) FlexAlign.START else own
    }

    /**
     * The explicit tracks of [tracks], with an auto-fill group repeated as often as it fits
     * [room] with [gap] between, at least once. Without a room the group appears once (7.2.3.2).
     */
    private fun expandTracks(tracks: GridTracks, room: Double?, gap: Double): List<GridTrack> {
        if (tracks.fill.isEmpty()) return tracks.tracks
        fun fixed(t: GridTrack): Double? {
            val min = (t.min as? GridSize.Fixed)?.pt ?: (t.min as? GridSize.Percent)?.let { p -> room?.let { p.fraction * it } }
            val max = (t.max as? GridSize.Fixed)?.pt ?: (t.max as? GridSize.Percent)?.let { p -> room?.let { p.fraction * it } }
            return min ?: max
        }
        val others = tracks.tracks.sumOf { fixed(it) ?: 0.0 } + gap * tracks.tracks.size
        val group = tracks.fill.sumOf { fixed(it) ?: 0.0 }
        val count = if (room == null || group <= 0.0) 1 else {
            // n groups take n * group + (n * size - 1) gaps within the room left by the other tracks.
            val one = group + gap * tracks.fill.size
            ((room - others + gap) / one).toInt().coerceIn(1, GRID_MAX_TRACKS / tracks.fill.size.coerceAtLeast(1))
        }
        val expanded = ArrayList<GridTrack>()
        expanded.addAll(tracks.tracks.subList(0, tracks.fillAt.coerceAtMost(tracks.tracks.size)))
        repeat(count) { expanded.addAll(tracks.fill) }
        expanded.addAll(tracks.tracks.subList(tracks.fillAt.coerceAtMost(tracks.tracks.size), tracks.tracks.size))
        return expanded
    }

    /**
     * 8.5: gives every item its area. Items with a row and a column go first, then items with a
     * row, then the rest in order, row by row from a cursor that never goes back (sparse packing).
     */
    private fun placeGridItems(items: List<GridItem>, explicitCols: Int, explicitRows: Int) {
        // A line number counts from 1 at the start, and from -1 at the end of the explicit grid.
        fun index(n: Int, explicit: Int): Int = (if (n > 0) n - 1 else explicit + 1 + n).coerceIn(0, GRID_MAX_TRACKS - 1)
        fun resolve(start: GridLine, end: GridLine, explicit: Int): Pair<Int, Int> = when {
            start is GridLine.Line && end is GridLine.Line -> {
                val a = index(start.n, explicit)
                val b = index(end.n, explicit)
                if (a == b) a to 1 else minOf(a, b) to kotlin.math.abs(b - a)
            }
            start is GridLine.Line && end is GridLine.Span -> index(start.n, explicit) to end.n
            start is GridLine.Line -> index(start.n, explicit) to 1
            end is GridLine.Line && start is GridLine.Span -> (index(end.n, explicit) - start.n).coerceAtLeast(0) to start.n
            end is GridLine.Line -> (index(end.n, explicit) - 1).coerceAtLeast(0) to 1
            start is GridLine.Span -> -1 to start.n
            end is GridLine.Span -> -1 to end.n
            else -> -1 to 1
        }
        for (item in items) {
            val (c, cs) = resolve(item.grid.columnStart, item.grid.columnEnd, explicitCols)
            val (r, rs) = resolve(item.grid.rowStart, item.grid.rowEnd, explicitRows)
            item.col = c; item.colSpan = cs.coerceIn(1, GRID_MAX_TRACKS)
            item.row = r; item.rowSpan = rs.coerceIn(1, GRID_MAX_TRACKS)
        }
        // The columns auto-placement wraps at: the explicit ones, or as many as a fixed item or a span needs.
        val cols = maxOf(explicitCols, items.maxOf { if (it.col >= 0) it.col + it.colSpan else it.colSpan }, 1)
        val taken = HashSet<Long>()
        fun key(r: Int, c: Int) = r.toLong() * GRID_MAX_TRACKS + c
        fun free(r: Int, c: Int, w: Int, h: Int): Boolean {
            if (c + w > cols && c > 0) return false
            for (dr in 0 until h) for (dc in 0 until w) if (key(r + dr, c + dc) in taken) return false
            return true
        }
        fun take(item: GridItem) {
            for (dr in 0 until item.rowSpan) for (dc in 0 until item.colSpan) taken += key(item.row + dr, item.col + dc)
        }
        for (item in items) if (item.row >= 0 && item.col >= 0) take(item)
        for (item in items) if (item.row >= 0 && item.col < 0) {
            // A full row sends the item to a column after the explicit ones.
            item.col = (0 until cols).firstOrNull { c -> c + item.colSpan <= cols && free(item.row, c, item.colSpan, item.rowSpan) } ?: cols
            take(item)
        }
        var cursorRow = 0
        var cursorCol = 0
        for (item in items) {
            if (item.row >= 0) continue
            if (item.col >= 0) {
                // A fixed column: the next row at or after the cursor where the area is free.
                if (item.col < cursorCol) cursorRow++
                var r = cursorRow
                while (!free(r, item.col, item.colSpan, item.rowSpan) && r < GRID_MAX_TRACKS) r++
                item.row = r
                cursorRow = r
                cursorCol = item.col
            } else {
                var r = cursorRow
                var c = cursorCol
                while (r < GRID_MAX_TRACKS) {
                    if (c + item.colSpan > cols && c > 0) { r++; c = 0; continue }
                    if (free(r, c, item.colSpan, item.rowSpan)) break
                    c++
                }
                item.row = r
                item.col = c
                cursorRow = r
                cursorCol = c + item.colSpan
            }
            take(item)
        }
    }

    /**
     * 11.4 to 11.8, for the columns: fixed sizes first, then the content of the items in each
     * content-sized track, then free space up to each track's limit, then the fractions, and
     * last, when [stretch] allows it, the auto tracks share what is left.
     */
    private fun sizeGridColumns(tracks: List<GridTrackSize>, items: List<GridItem>, width: Double, gap: Double, stretch: Boolean) {
        fun fixed(size: GridSize): Double? = when (size) {
            is GridSize.Fixed -> size.pt
            is GridSize.Percent -> size.fraction * width
            else -> null
        }
        for (t in tracks) {
            t.base = fixed(t.size.min) ?: 0.0
            t.limit = fixed(t.size.max) ?: 0.0
        }
        for (item in items) {
            val b = item.box
            b.itemRoom = 0.0
            val margins = horizontalMargins(b)
            val own = if (b is TextBlockBox || b is ImageBox || b.style.percents?.containsKey("width") == true) null else b.style.widthPt
            val minContent = maxOf(own?.let { it + horizontalInsets(b) } ?: minContentWidth(b, width), leastTableWidth(b).coerceAtMost(width)) + margins
            val maxContent = maxContentWidth(b, width) + margins
            val span = tracks.subList(item.col, item.col + item.colSpan)
            val gaps = gap * (item.colSpan - 1)
            // A track's minimum grows to the content's min-content, its limit to the max-content.
            val growBase = span.filter { it.content }
            val needBase = when (span.firstOrNull { it.content }?.size?.min) {
                GridSize.MaxContent -> maxContent
                else -> minContent
            } - gaps - span.sumOf { it.base }
            if (needBase > 0.0 && growBase.isNotEmpty()) for (t in growBase) t.base += needBase / growBase.size
            val growLimit = span.filter { !it.flexible && it.size.max.intrinsic }
            val needLimit = (if (growLimit.any { it.size.max is GridSize.MinContent }) minContent else maxContent) - gaps - span.sumOf { maxOf(it.base, it.limit) }
            if (needLimit > 0.0 && growLimit.isNotEmpty()) for (t in growLimit) t.limit = maxOf(t.base, t.limit) + needLimit / growLimit.size
        }
        for (t in tracks) if (t.limit < t.base) t.limit = t.base
        val room = width - gap * (tracks.size - 1)
        // 11.6: free space grows each track that is not a fraction up to its limit.
        repeat(tracks.size + 1) {
            val free = room - tracks.sumOf { it.base }
            val open = tracks.filter { !it.flexible && it.base < it.limit }
            if (free <= FLEX_EPSILON || open.isEmpty()) return@repeat
            val share = free / open.size
            for (t in open) t.base = minOf(t.limit, t.base + share)
        }
        // 11.7: the fractions share what the other tracks leave, but none goes below its base.
        val flexible = tracks.filter { it.flexible && it.fr > 0.0 }
        if (flexible.isNotEmpty()) {
            val frozen = HashSet<GridTrackSize>()
            repeat(flexible.size + 1) {
                val open = flexible.filter { it !in frozen }
                if (open.isEmpty()) return@repeat
                val left = room - tracks.filter { !it.flexible || it in frozen }.sumOf { it.base } - tracks.filter { it.flexible && it.fr == 0.0 }.sumOf { it.base }
                val unit = (left / open.sumOf { it.fr }).coerceAtLeast(0.0)
                val under = open.filter { it.fr * unit < it.base }
                if (under.isEmpty()) {
                    for (t in open) t.base = t.fr * unit
                    return@repeat
                }
                frozen += under
            }
        } else if (stretch) {
            // 11.8: with no fraction, the auto tracks share the rest.
            val free = room - tracks.sumOf { it.base }
            val auto = tracks.filter { it.size.max is GridSize.Auto }
            if (free > 0.0 && auto.isNotEmpty()) for (t in auto) t.base += free / auto.size
        }
    }

    /** The rows, from their fixed sizes and the heights of the items laid out in them, to fill [height]. A percentage is of [whole]. */
    private fun sizeGridRows(tracks: List<GridTrackSize>, items: List<GridItem>, height: Double?, gap: Double, stretch: Boolean, whole: Double?) {
        fun fixed(size: GridSize): Double? = when (size) {
            is GridSize.Fixed -> size.pt
            is GridSize.Percent -> whole?.let { size.fraction * it }
            else -> null
        }
        for (t in tracks) {
            t.base = fixed(t.size.min) ?: 0.0
            t.limit = fixed(t.size.max) ?: 0.0
        }
        // A row whose size is not fixed takes the tallest item in it; a spanning item shares its extra height.
        // A fixed row grows too when nothing else can, instead of letting its item overlap the next row,
        // as a declared block height grows for its content. CSS lets the item overflow there.
        for (item in items.sortedBy { it.rowSpan }) {
            val outer = marginTop(item.box) + item.box.borderBoxHeight + marginBottom(item.box)
            val span = tracks.subList(item.row, item.row + item.rowSpan)
            val sized = span.filter { fixed(it.size.min) == null || fixed(it.size.max) == null }.ifEmpty { span }
            val need = outer - span.sumOf { it.base } - gap * (item.rowSpan - 1)
            if (need > 0.0 && sized.isNotEmpty()) for (t in sized) t.base += need / sized.size
        }
        if (height == null) return
        val room = height - gap * (tracks.size - 1)
        val flexible = tracks.filter { it.flexible && it.fr > 0.0 }
        val free = room - tracks.sumOf { it.base }
        if (free <= 0.0) return
        if (flexible.isNotEmpty()) {
            // A fraction row takes its share of what the others leave, and never less than its content.
            val unit = (room - tracks.filter { !it.flexible }.sumOf { it.base }) / flexible.sumOf { it.fr }
            for (t in flexible) t.base = maxOf(t.base, t.fr * unit)
        } else if (stretch) {
            val auto = tracks.filter { it.size.max is GridSize.Auto }
            if (auto.isNotEmpty()) for (t in auto) t.base += free / auto.size
        }
    }

    /** `start` and `end` resolve against the text direction; `left` and `right` never flip (#169). */
    private fun resolvedAlign(style: ComputedStyle): TextAlign = resolvedAlign(style.textAlign, style.direction)

    private fun resolvedAlign(align: TextAlign, direction: Direction): TextAlign = when (align) {
        TextAlign.START -> if (direction == Direction.RTL) TextAlign.RIGHT else TextAlign.LEFT
        TextAlign.END -> if (direction == Direction.RTL) TextAlign.LEFT else TextAlign.RIGHT
        else -> align
    }

    // ---- tables --------------------------------------------------------------

    private fun layoutTable(
        box: TableBox, contentLeft: Double, availWidth: Double, topY: Double, placed: ComputedStyle? = null, rtl: Boolean = false,
    ) {
        // The height of a row is known only after its cells.
        val around = heightBase
        val style = placed ?: around.resolve(box.style, box.itemRoom ?: availWidth)
        heightBase = HeightBase.AUTO
        layoutTableGrid(box, contentLeft, availWidth, topY, style, rtl)
        heightBase = around
    }

    private fun layoutTableGrid(box: TableBox, contentLeft: Double, availWidth: Double, topY: Double, s: ComputedStyle, rtl: Boolean) {
        val bL = s.borderLeft.effective; val bR = s.borderRight.effective
        // border-spacing (or the cellspacing hint) separates cells; collapse zeroes it.
        val spacing = if (s.borderCollapse) 0.0 else s.borderSpacingPt.coerceAtLeast(0.0)
        val avail = (availWidth - s.marginLeftPt - s.marginRightPt - bL - bR - s.paddingLeftPt - s.paddingRightPt).coerceAtLeast(0.0)

        val rowCount = box.rows.size
        val allCells = box.rows.flatMap { it.cells }
        val cols = allCells.maxOfOrNull { it.gridCol + it.colspan } ?: 0
        if (cols == 0 || rowCount == 0) {
            box.x = contentLeft + s.marginLeftPt; box.y = topY
            box.borderBoxWidth = bL + s.paddingLeftPt + avail + s.paddingRightPt + bR
            box.borderBoxHeight = s.borderTop.effective + s.paddingTopPt + s.paddingBottomPt + s.borderBottom.effective
            return
        }
        val gutters = spacing * (cols + 1)
        val availCells = (avail - gutters).coerceAtLeast(0.0)

        val widths = DoubleArray(cols)
        // The two limits are of the whole grid, and neither makes a column narrower than its longest word (CSS Tables 3, 3.9.1; #1427).
        fun limited(cells: Double): Double = (withinLimits(cells + gutters, s) - gutters).coerceAtLeast(0.0)
        val target = s.widthPt?.let { limited(it - gutters) }
        if (s.tableLayoutFixed) {
            fixedColumnWidths(box, cols, widths, target ?: limited(availCells))
        } else {
            autoColumnWidths(box, cols, widths, spacing, availCells, target, ::limited)
        }

        // A reflowable page draws nothing past its content box, so a table wider than its room
        // narrows each column by one factor, and a word too long for its cell breaks there (#1038).
        val used = widths.sum()
        if (fitToWidth && used > availCells && used > 0.0) {
            val k = availCells / used
            for (c in 0 until cols) widths[c] *= k
        }

        val tableW = widths.sum() + gutters
        layoutTableGrid(box, s, cols, widths, spacing, tableW, contentLeft, availWidth, topY, rtl)
    }

    /**
     * `table-layout: fixed`: `<col>` widths win, then the first row's declared
     * cell widths, then the rest is split equally. Cell content is never
     * measured, which is the point of the mode.
     */
    private fun fixedColumnWidths(box: TableBox, cols: Int, widths: DoubleArray, total: Double) {
        val pinned = BooleanArray(cols)
        for ((c, w) in box.colWidths) if (c in 0 until cols) { widths[c] = w; pinned[c] = true }
        for (cell in box.rows.firstOrNull()?.cells.orEmpty()) {
            val cs = cell.style
            val w = cs.widthPt ?: continue
            // CSS sizes a column from the declared width PLUS the cell's own
            // padding and border, so the content still fits inside the column.
            val outer = w + cs.paddingLeftPt + cs.paddingRightPt +
                cs.borderLeft.effective + cs.borderRight.effective
            val share = outer / cell.colspan
            for (c in cell.gridCol until (cell.gridCol + cell.colspan).coerceAtMost(cols)) {
                if (!pinned[c]) { widths[c] = share; pinned[c] = true }
            }
        }
        val free = (0 until cols).filter { !pinned[it] }
        val used = widths.sum()
        if (free.isNotEmpty()) {
            val each = ((total - used) / free.size).coerceAtLeast(0.0)
            for (c in free) widths[c] = each
        } else if (used in 0.0..total && used > 0.0) {
            // Every column is declared but they do not fill the table: widen
            // them proportionally rather than leaving a gap on the right.
            val k = total / used
            for (c in 0 until cols) widths[c] *= k
        }
    }

    /**
     * What the columns of a table ask for before the table shares out its width (CSS 2.1, 17.5.2.2;
     * CSS Tables 3, 4.1): the needs of their cells, a [share] of the table where a cell has a width in
     * percent, and [fixed] where a cell or a `<col>` has one in points.
     */
    private class ColumnNeeds(cols: Int) {
        val preferred = DoubleArray(cols)
        val minimum = DoubleArray(cols)
        val hard = DoubleArray(cols)
        val share = DoubleArray(cols)
        val fixed = BooleanArray(cols)

        /** The widest width in points that a cell of the column asks for. */
        val points = DoubleArray(cols)
    }

    private fun columnNeeds(box: TableBox, cols: Int, spacing: Double): ColumnNeeds {
        val out = ColumnNeeds(cols)
        val cells = box.rows.flatMap { it.cells }
        // Single-column cells set the base; spanning cells top up their columns, narrower ones first.
        for (cell in cells) if (cell.colspan == 1) {
            val c = cell.gridCol
            val needs = measureCell(cell)
            out.minimum[c] = maxOf(out.minimum[c], needs.minimum)
            out.hard[c] = maxOf(out.hard[c], needs.hard)
            val share = cell.style.percents?.get("width")
            val width = cell.style.widthPt
            when {
                share != null -> { out.share[c] = maxOf(out.share[c], share); out.preferred[c] = maxOf(out.preferred[c], needs.preferred) }
                // The width of a cell is the wanted width of its column, and its longest word the least one (#1226).
                width != null -> { out.fixed[c] = true; out.points[c] = maxOf(out.points[c], width + horizontalInsets(cell)) }
                else -> out.preferred[c] = maxOf(out.preferred[c], needs.preferred)
            }
        }
        // The width in points of one cell outweighs what the others hold on one line, but not their longest word.
        for (c in 0 until cols) if (out.fixed[c] && out.share[c] == 0.0) out.preferred[c] = maxOf(out.points[c], out.minimum[c])
        for (cell in cells.filter { it.colspan > 1 }.sortedBy { it.colspan }) {
            val needs = measureCell(cell)
            val gaps = spacing * (cell.colspan - 1)
            val share = cell.style.percents?.get("width")
            val width = if (share == null) cell.style.widthPt?.let { it + horizontalInsets(cell) } else null
            spread(out.minimum, cell.gridCol, cell.colspan, needs.minimum - gaps)
            spread(out.hard, cell.gridCol, cell.colspan, needs.hard - gaps)
            val span = cell.gridCol until (cell.gridCol + cell.colspan).coerceAtMost(cols)
            // What the cell wants past its columns goes to those without a width of their own.
            val loose = span.filter { !out.fixed[it] }
            val wanted = maxOf(width ?: needs.preferred, needs.minimum) - gaps
            if (loose.isEmpty() || loose.size == span.count()) {
                spread(out.preferred, cell.gridCol, cell.colspan, wanted)
            } else {
                val missing = wanted - span.sumOf { out.preferred[it] }
                if (missing > 0.0) for (c in loose) out.preferred[c] += missing / loose.size
            }
            if (width != null && span.none { out.share[it] > 0.0 }) for (c in span) out.fixed[c] = true
            if (share != null) {
                // The share that the columns below do not have goes to those without one.
                val open = span.filter { out.share[it] == 0.0 }
                val left = share - span.sumOf { out.share[it] }
                if (left > 0.0) for (c in open) out.share[c] = left / open.size
            }
        }
        // <col>/<colgroup> widths pin their columns.
        for ((c, w) in box.colWidths) if (c in 0 until cols) {
            out.preferred[c] = w; out.minimum[c] = w; out.hard[c] = minOf(out.hard[c], w); out.fixed[c] = true; out.share[c] = 0.0
        }
        // Shares past the whole table count no more.
        var given = 0.0
        for (c in 0 until cols) {
            out.share[c] = out.share[c].coerceAtMost((1.0 - given).coerceAtLeast(0.0))
            given += out.share[c]
            out.preferred[c] = maxOf(out.preferred[c], out.minimum[c])
        }
        return out
    }

    /** The width of all columns at which none of them wraps and each share is met, at most [room]. */
    private fun preferredTotal(needs: ColumnNeeds, room: Double): Double {
        var total = needs.preferred.sum()
        val given = needs.share.sum()
        if (given <= 0.0) return minOf(total, room)
        for (c in needs.share.indices) if (needs.share[c] > 0.0) total = maxOf(total, needs.preferred[c] / needs.share[c])
        val rest = needs.preferred.indices.sumOf { if (needs.share[it] > 0.0) 0.0 else needs.preferred[it] }
        if (rest > 0.0) total = if (given < 1.0) maxOf(total, rest / (1.0 - given)) else room
        return minOf(total, room)
    }

    /**
     * The default: measure every cell, then share the width out (CSS Tables 3, 4.4). The columns
     * grow in turn from their least widths: first those with a share of the table, then those with a
     * width in points, then the others up to their text on one line. What is left goes to the columns
     * that asked for no width. A picture gives way before a word does when even the least widths do
     * not fit.
     */
    private fun autoColumnWidths(
        box: TableBox,
        cols: Int,
        widths: DoubleArray,
        spacing: Double,
        availCells: Double,
        target: Double?,
        limited: (Double) -> Double,
    ) {
        val needs = columnNeeds(box, cols, spacing)
        val least = needs.minimum.sum()
        val total = when {
            target != null -> maxOf(target, if (least <= availCells) least else minOf(least, maxOf(needs.hard.sum(), availCells)))
            else -> maxOf(limited(preferredTotal(needs, availCells)), minOf(least, maxOf(needs.hard.sum(), availCells)))
        }
        if (least > total) {
            val firm = needs.hard.sum()
            val soft = least - firm
            for (c in 0 until cols) widths[c] = needs.hard[c] + if (soft > 0.0) (total - firm).coerceAtLeast(0.0) * (needs.minimum[c] - needs.hard[c]) / soft else 0.0
            return
        }
        val shared = DoubleArray(cols) { if (needs.share[it] > 0.0) maxOf(needs.share[it] * total, needs.minimum[it]) else needs.minimum[it] }
        val specified = DoubleArray(cols) { if (needs.share[it] == 0.0 && needs.fixed[it]) needs.preferred[it] else shared[it] }
        val full = DoubleArray(cols) { if (needs.share[it] == 0.0) needs.preferred[it] else shared[it] }
        val steps = listOf(needs.minimum, shared, specified, full)
        for (k in 1 until steps.size) {
            val from = steps[k - 1]
            val to = steps[k]
            if (to.sum() < total) continue
            val grown = to.sum() - from.sum()
            val part = if (grown > 0.0) ((total - from.sum()) / grown).coerceIn(0.0, 1.0) else 0.0
            for (c in 0 until cols) widths[c] = from[c] + (to[c] - from[c]) * part
            return
        }
        // Room to spare: to the columns with no width of their own, by what they hold, then to the others.
        val spare = total - full.sum()
        val open = (0 until cols).filter { needs.share[it] == 0.0 && !needs.fixed[it] }
            .ifEmpty { (0 until cols).filter { needs.share[it] == 0.0 && it !in box.colWidths } }
            .ifEmpty { (0 until cols).filter { needs.share[it] > 0.0 } }
            .ifEmpty { (0 until cols).toList() }
        val weight = open.sumOf { full[it] }
        for (c in 0 until cols) widths[c] = full[c]
        for (c in open) widths[c] += if (weight > 0.0) spare * full[c] / weight else spare / open.size
    }

    /** Place rows and cells once the column widths are settled. */
    private fun layoutTableGrid(
        box: TableBox,
        s: ComputedStyle,
        cols: Int,
        widths: DoubleArray,
        spacing: Double,
        tableW: Double,
        contentLeft: Double,
        availWidth: Double,
        topY: Double,
        rtl: Boolean,
    ) {
        val bL = s.borderLeft.effective; val bR = s.borderRight.effective
        val allCells = box.rows.flatMap { it.cells }
        val rowCount = box.rows.size
        // Column left offsets INCLUDING the leading + interior gutters.
        val colX = DoubleArray(cols + 1)
        colX[0] = spacing
        for (c in 0 until cols) colX[c + 1] = colX[c] + widths[c] + spacing
        fun spanWidth(col: Int, span: Int): Double {
            var w = 0.0
            for (c in col until (col + span).coerceAtMost(cols)) w += widths[c]
            return w + spacing * (span - 1).coerceAtLeast(0)
        }

        box.borderBoxWidth = bL + s.paddingLeftPt + tableW + s.paddingRightPt + bR
        val leftMargin = usedLeftMargin(s, availWidth - box.borderBoxWidth, rtl)
        box.x = contentLeft + leftMargin; box.y = topY
        val tContentLeft = box.x + bL + s.paddingLeftPt
        val tContentTop = box.y + s.borderTop.effective + s.paddingTopPt

        // Pass A: lay cells at their column width to measure heights. A cell is as wide as its
        // columns whatever its own width says, which the column widths took in already: a
        // `width: 20%` of the table taken again of a 60 point column left 12 points for a
        // speaker's name, and a play's acts wrapped a letter to a line (CSS 2.1, 17.5.2; #838).
        // The shares in a cell are of its height once that is known, when the table or the cell has one of its own (17.5.3).
        val definite = tableHeight(s) != null
        val again = allCells.map { (definite || it.style.heightPt != null && !shareOfHeight(it.style)) && needsHeight(it) }
        for ((i, cell) in allCells.withIndex()) {
            val span = spanWidth(cell.gridCol, cell.colspan)
            // The first column of a right-to-left table is at the right (CSS 2.1, 17.5; #1222).
            val x = if (s.direction == Direction.RTL) tableW - colX[cell.gridCol] - span else colX[cell.gridCol]
            firstPass(cell, tContentLeft + x, tContentTop, span, again[i], known = true)
        }
        // Row heights: single-row cells and the rows' own heights set the base; rowspan cells top up their last spanned row.
        val rowHeight = DoubleArray(rowCount)
        for (cell in allCells) if (cell.rowspan == 1 && cell.borderBoxHeight > rowHeight[cell.gridRow]) rowHeight[cell.gridRow] = cell.borderBoxHeight
        for ((r, row) in box.rows.withIndex()) if (!shareOfHeight(row.style)) rowHeight[r] = maxOf(rowHeight[r], row.style.heightPt ?: 0.0)
        for (cell in allCells) if (cell.rowspan > 1) {
            val last = (cell.gridRow + cell.rowspan - 1).coerceAtMost(rowCount - 1)
            val cur = (cell.gridRow..last).sumOf { rowHeight[it] }
            if (cell.borderBoxHeight > cur) rowHeight[last] += cell.borderBoxHeight - cur
        }
        growRows(box, tableHeight(s), rowHeight, spacing)
        // Row top offsets INCLUDING the leading + interior gutters.
        val rowY = DoubleArray(rowCount + 1)
        rowY[0] = spacing
        for (r in 0 until rowCount) rowY[r + 1] = rowY[r] + rowHeight[r] + spacing
        for ((r, row) in box.rows.withIndex()) {
            row.x = tContentLeft; row.y = tContentTop + rowY[r]; row.borderBoxWidth = tableW; row.borderBoxHeight = rowHeight[r]
        }

        // Pass B: move each cell to its final y, stretch it to its spanned rows,
        // then apply the cell's vertical-align by shifting its CONTENT down
        // within the stretched box (backgrounds/borders stay full-cell). Pass A
        // laid the cell out at its width already, so it moves as it is: laying it
        // out again doubled the layout at each level of nested tables (#859).
        for ((i, cell) in allCells.withIndex()) {
            val height = rowY[(cell.gridRow + cell.rowspan).coerceAtMost(rowCount)] - spacing - rowY[cell.gridRow]
            if (again[i]) secondPass(cell, height, cellBase(cell, height))
            shiftSubtree(cell, 0.0, rowY[cell.gridRow])
            cell.borderBoxHeight = height
            alignCell(cell)
            follow(cell)
        }

        val cellsBottom = rowY[rowCount] // includes the trailing gutter
        box.borderBoxHeight = s.borderTop.effective + s.paddingTopPt + cellsBottom + s.paddingBottomPt + s.borderBottom.effective
    }

    /** What a share of a height in [cell] counts from once its rows make it [height] high. */
    private fun cellBase(cell: BlockBox, height: Double): HeightBase =
        HeightBase.ofCell(definiteHeight(cell.style, height)!!, if (shareOfHeight(cell.style)) null else definiteHeight(cell.style, null))

    /** Moves what is in [cell], which has its height, down by its `vertical-align`. [follow] puts back the absolute boxes that the cell places by its insets. */
    private fun alignCell(cell: BlockBox) {
        val factor = when (cell.style.verticalAlign) {
            CssVAlign.MIDDLE -> 0.5
            CssVAlign.BOTTOM -> 1.0
            else -> return // top (and baseline approximated as top)
        }
        val slack = cell.borderBoxHeight - cell.naturalHeight
        if (slack <= 0.0) return
        for (c in cell.children) shiftSubtree(c, 0.0, slack * factor)
    }

    /** The height that a table of style [s] is to have at least, inside its paddings, or null: a table grows with its rows, so its `height` is a minimum too (CSS 2.1, 17.5.3). */
    private fun tableHeight(s: ComputedStyle): Double? = definiteHeight(s, null) ?: s.minHeightPt

    private fun shareOfHeight(s: ComputedStyle): Boolean = s.percents?.containsKey("height") == true

    /**
     * Grows the rows of [box], which are as high as they and their cells ask, to [whole], the height of the table
     * (CSS Tables 3, 3.10). What the table has left goes to the rows with a share of its height first, up to that share, then
     * to those without a height, by what they hold, and only then to the others. A cell speaks for its row.
     */
    private fun growRows(box: TableBox, whole: Double?, heights: DoubleArray, spacing: Double) {
        val room = whole?.let { it - spacing * (heights.size + 1) }
        val base = HeightBase.of(room)
        val shares = DoubleArray(heights.size)
        val set = BooleanArray(heights.size)
        for ((r, row) in box.rows.withIndex()) {
            fun ask(style: ComputedStyle) {
                val height = base.resolve(style, 0.0).heightPt ?: return
                if (shareOfHeight(style)) shares[r] = maxOf(shares[r], height) else set[r] = true
            }
            ask(row.style)
            for (cell in row.cells) if (cell.rowspan == 1) ask(cell.style)
        }
        var free = (room ?: return) - heights.sum()
        val growing = heights.indices.filter { box.rows[it].growing }.ifEmpty { heights.indices.toList() }
        val lack = growing.sumOf { maxOf(0.0, shares[it] - heights[it]) }
        if (free <= 0.0) return
        if (lack > 0.0) {
            val part = minOf(1.0, free / lack)
            for (r in growing) heights[r] += part * maxOf(0.0, shares[r] - heights[r])
            free -= part * lack
        }
        if (free <= 0.0) return
        val open = growing.filter { !set[it] && shares[it] == 0.0 }.ifEmpty { growing }
        val held = open.sumOf { heights[it] }
        for (r in open) heights[r] += if (held > 0.0) free * heights[r] / held else free / open.size
    }

    private fun spread(arr: DoubleArray, start: Int, span: Int, total: Double) {
        val end = (start + span).coerceAtMost(arr.size)
        if (end <= start) return
        val cur = (start until end).sumOf { arr[it] }
        if (total > cur) { val add = (total - cur) / (end - start); for (c in start until end) arr[c] += add }
    }

    /**
     * What a box asks for across: [preferred] with nothing wrapped, [minimum] with every break taken,
     * and [hard], the part of the minimum that words need, since a picture shrinks to the room it gets.
     */
    private class Needs(val preferred: Double, val minimum: Double, val hard: Double) {
        fun plus(sides: Double) = Needs(preferred + sides, minimum + sides, hard + sides)
        fun max(other: Needs) = Needs(maxOf(preferred, other.preferred), maxOf(minimum, other.minimum), maxOf(hard, other.hard))
        /** Side by side: the widths add up, and a break may fall between the two. */
        fun beside(other: Needs) = Needs(preferred + other.preferred, maxOf(minimum, other.minimum), maxOf(hard, other.hard))

        companion object { val NONE = Needs(0.0, 0.0, 0.0) }
    }

    private fun measureCell(cell: BlockBox): Needs = measureContent(cell).plus(horizontalInsets(cell))

    /** The needs of the content box of [box], or of the whole of a picture or a table (CSS 2.1, 10.3.5 and 17.5.2.2; #1201). */
    private fun measureContent(box: LayoutBox): Needs = measured[box] ?: freshNeeds(box).also { measured[box] = it }

    private fun freshNeeds(box: LayoutBox): Needs = when (box) {
        is TextBlockBox -> {
            // A share of a width that is not known yet counts as no indent (CSS Text 3, 7.1).
            val indent = if (box.style.percents?.containsKey("text-indent") == true) 0.0 else box.style.textIndentPt.coerceAtLeast(0.0)
            val all = measureRuns(box.runs, box.style, indent)
            // The first line may be longer or wider in its own style (#1188).
            box.firstLineStyle?.let { first -> all.max(measureRuns(box.runs.map { it.firstLine ?: it }, first, indent)) } ?: all
        }
        is BlockBox -> {
            val row = box.style.display == Display.FLEX && box.style.flex.row
            var flow = Needs.NONE
            var side = Needs.NONE
            for (c in box.children) {
                if (c is TextBlockBox) { flow = if (row) flow.beside(measureContent(c)) else flow.max(measureContent(c)); continue }
                if (c.style.position == CssPosition.ABSOLUTE || c.style.position == CssPosition.FIXED) continue
                val needs = measureOuter(c)
                when {
                    c.style.cssFloat != CssFloat.NONE -> side = side.beside(needs.plus(SHRINK_SLACK))
                    row -> flow = flow.beside(needs)
                    else -> flow = flow.max(needs)
                }
            }
            if (row) flow = Needs(flow.preferred + box.style.flex.columnGap * (box.children.size - 1).coerceAtLeast(0), flow.minimum, flow.hard)
            flow.max(side)
        }
        is ImageBox -> measurePicture(box)
        is TableBox -> measureTable(box)
        is TableRowBox -> Needs.NONE
    }

    /** The needs of the margin box of [box]. A width in points is all it needs; one in percent says nothing before its container has a width. */
    private fun measureOuter(box: LayoutBox): Needs {
        val s = box.style
        val margins = horizontalMargins(box)
        if (box !is BlockBox) return if (box is TableBox) measureTable(box) else measureContent(box).plus(margins)
        fun own(name: String, value: Double?): Double? = value.takeIf { s.percents?.containsKey(name) != true }
        val width = own("width", s.widthPt)
        var needs = if (width != null) Needs(width, width, width) else measureContent(box)
        own("max-width", s.maxWidthPt)?.let { needs = Needs(minOf(needs.preferred, it), minOf(needs.minimum, it), minOf(needs.hard, it)) }
        own("min-width", s.minWidthPt)?.let { needs = needs.max(Needs(it, it, it)) }
        return needs.plus(horizontalInsets(s) + margins)
    }

    /** The needs of a picture's border box: its own size, down to nothing when it has to shrink. */
    private fun measurePicture(box: ImageBox): Needs {
        val s = box.style
        val share = s.percents?.containsKey("width") == true
        val shareAtMost = s.percents?.containsKey("max-width") == true
        if (share || shareAtMost) {
            // A share of a width that is not known yet counts as auto, and as nothing for the least width (CSS Sizing 3, 5.2.1).
            val own = s.copy(widthPt = s.widthPt.takeIf { !share }, maxWidthPt = s.maxWidthPt.takeIf { !shareAtMost }, percents = null, borderBox = s.borderBox.takeIf { !share })
            layoutImage(box, 0.0, pageCb.width, 0.0, own)
            return Needs(box.borderBoxWidth, 0.0, 0.0)
        }
        val width = maxContentWidth(box, pageCb.width)
        return Needs(width, width, 0.0)
    }

    /** The needs of a table's margin box, from its columns as [autoColumnWidths] measures them. */
    private fun measureTable(box: TableBox): Needs {
        val s = box.style
        val cols = box.rows.maxOfOrNull { row -> row.cells.maxOfOrNull { it.gridCol + it.colspan } ?: 0 } ?: 0
        val spacing = if (s.borderCollapse) 0.0 else s.borderSpacingPt.coerceAtLeast(0.0)
        val sides = horizontalInsets(box) + horizontalMargins(box) + spacing * (cols + 1)
        if (cols == 0) return Needs.NONE.plus(sides)
        val needs = columnNeeds(box, cols, spacing)
        val least = needs.minimum.sum()
        // A share of a width that is not known yet counts as no width and no limit.
        fun own(name: String, value: Double?): Double? = value.takeIf { s.percents?.containsKey(name) != true }
        val gutters = spacing * (cols + 1)
        val atMost = own("max-width", s.maxWidthPt) ?: Double.MAX_VALUE
        val atLeast = own("min-width", s.minWidthPt) ?: 0.0
        fun limited(cells: Double): Double = (maxOf(minOf(cells + gutters, atMost), atLeast) - gutters).coerceAtLeast(0.0)
        val width = own("width", s.widthPt)?.let { it - gutters }
        return Needs(maxOf(limited(width ?: preferredTotal(needs, pageCb.width)), least), maxOf(limited(width ?: 0.0), least), needs.hard.sum()).plus(sides)
    }

    /**
     * Unwrapped content width (longest line) and minimum width (longest word). A CJK letter is a
     * word of its own, as the line layout breaks it, joined only where kinsoku holds it to the
     * letter before; a sentence of them was one word, so an inline-block of Japanese text was as
     * wide as its longest sentence and ran off a narrow page. [indent] stands before the first line.
     */
    private fun measureRuns(runs: List<InlineRun>, style: ComputedStyle, indent: Double): Needs {
        val unhyphenated = if (style.hyphensAuto) style.copy(hyphensAuto = false) else style
        // What is left to stand before the next thing on the first line.
        var lead = indent
        var line = 0.0; var maxLine = 0.0; var maxWord = 0.0
        // The widest thing that shrinks when it has to, a picture, and the room the floats in the text take.
        var maxPicture = 0.0
        var floats = Needs.NONE
        val room = pageCb.width.coerceAtLeast(1.0)
        // The space after the last word, which hangs at the end of a line.
        var space = 0.0
        fun endLine() { maxLine = maxOf(maxLine, line); line = 0.0; space = 0.0; lead = 0.0 }
        fun add(width: Double) { line += lead + space + width; space = 0.0 }
        // The elements at the place in the text that have both sides on each line.
        val held = LinkedHashMap<Any, Pair<BoxSide, BoxSide>>()
        fun hold(c: Cell) {
            for (o in c.opens) if (o.box.style.sidesOnEachLine) held[o.owner] = BoxSide.both(o.owner, boxContainingWidth(room))
            for (o in c.closes) held.remove(o.owner)
        }
        // The text between two things that are no text, measured as it will be set: in its faces, joined, kerned and spaced.
        val text = ArrayList<InlineRun>()
        val sides = frameSides(runs)
        // The places of its first and its last run among [runs].
        var from = 0
        var to = 0
        fun measureText() {
            if (text.isEmpty()) return
            for (tok in tokenize(text, unhyphenated, contentW = room, sides = { f, start -> sides[f]?.let { (if (start) it.first else it.last) in from..to } ?: false })) when (tok) {
                is Token.Break -> {
                    line += held.values.sumOf { it.second.width }
                    endLine()
                    line = held.values.sumOf { it.first.width }
                }
                is Token.PageStart -> {}
                is Token.Space -> space += tok.width
                is Token.Word -> {
                    add(tok.width)
                    val beside = held.values.sumOf { it.first.width + it.second.width }
                    // A line may break after a dash and a soft hyphen, and with break-all after any letter.
                    if (tok.breakAll) tok.cells.forEach { maxWord = maxOf(maxWord, it.room + lead + beside); lead = 0.0 }
                    else maxWord = maxOf(maxWord, longestPart(tok, lead + beside))
                    lead = 0.0
                    for (c in tok.cells) hold(c)
                }
            }
            text.clear()
        }
        for ((r, run) in runs.withIndex()) {
            val aside = run.aside
            if (aside != null) {
                if (aside.style.cssFloat != CssFloat.NONE) floats = floats.beside(measureOuter(aside).plus(SHRINK_SLACK))
                continue
            }
            // An inline-block that holds blocks is one unit as wide as its content and its sides (#840).
            val block = run.block
            fun sidesAt(r: Int): Double = sides.entries.sumOf { (f, at) ->
                val s = f.box.within(boxContainingWidth(room))
                val rtl = s.direction == Direction.RTL
                (if (f.hasStart && at.first == r) (if (rtl) s.boxAfter else s.boxBefore) else 0.0) + if (f.hasEnd && at.last == r) (if (rtl) s.boxBefore else s.boxAfter) else 0.0
            }
            when {
                run.picture != null -> {
                    measureText()
                    val box = run.picture
                    val m = inlinePicture(box, room, Double.MAX_VALUE, run.fontSizePt, withoutShares(box.style), measuring = true) ?: continue
                    val w = box.borderBoxWidth + m.marginLeft + m.marginRight + sidesAt(r)
                    add(w)
                    // A share of a width that is not known yet counts as nothing for the least width (CSS Sizing 3, 5.2.1).
                    if (box.style.percents?.let { "width" in it || "max-width" in it } != true) maxPicture = maxOf(maxPicture, w + lead)
                    lead = 0.0
                }
                run.math != null -> {
                    measureText()
                    val w = MathLayout(run.family, run.fontSizePt).layout(run.math).width + sidesAt(r)
                    add(w)
                    maxWord = maxOf(maxWord, w + lead)
                    lead = 0.0
                }
                block != null -> {
                    measureText()
                    val around = horizontalInsets(block) + horizontalMargins(block) + sidesAt(r)
                    val needs = block.style.widthPt?.let { Needs(it, it, it) } ?: measureContent(block)
                    add(needs.preferred + around)
                    maxWord = maxOf(maxWord, needs.hard + around + lead)
                    maxPicture = maxOf(maxPicture, needs.minimum + around + lead)
                    lead = 0.0
                }
                else -> { if (text.isEmpty()) from = r; to = r; text += run }
            }
        }
        measureText()
        endLine()
        // A hair more than the text keeps the final layout from breaking it on a rounding difference.
        if (maxLine > 0.0) maxLine += FLEX_EPSILON
        if (maxWord > 0.0) maxWord += FLEX_EPSILON
        return Needs(maxLine + floats.preferred, maxOf(maxWord, maxPicture, floats.minimum), maxOf(maxWord, floats.hard))
    }

    // ---- inline layout -------------------------------------------------------

    /**
     * How many characters of the block's text each of [lines] stands for, in code points: from
     * its first character to the next line's. A space dropped at a break counts for the line
     * before it and an added hyphen for none, so the lines add up to the text of [runs] in every
     * layout, and a reading position survives a change of font or width (#434).
     */
    private fun sourceLengths(lines: List<List<Cell>>, runs: List<InlineRun>): IntArray {
        val total = runs.sumOf { codePointCount(it.text) }
        val starts = sourceStarts(lines, total)
        return IntArray(lines.size) { i -> (if (i + 1 < lines.size) starts[i + 1] else total) - starts[i] }
    }

    /** The origins of the text of [runs], one after the other, or null when none has any (#1262). */
    private fun originsOf(runs: List<InlineRun>): IntArray? {
        if (runs.none { it.origins != null }) return null
        val out = IntArray(runs.sumOf { codePointCount(it.text) }) { -1 }
        var at = 0
        for (run in runs) {
            run.origins?.copyInto(out, at)
            at += codePointCount(run.text)
        }
        return out
    }

    /** Where each of [lines] starts in its block's text of [total] code points, as [sourceLengths] counts (#944). */
    private fun sourceStarts(lines: List<List<Cell>>, total: Int): IntArray {
        val starts = IntArray(lines.size)
        var next = total
        for (i in lines.indices.reversed()) {
            val first = lines[i].minOfOrNull { if (it.src >= 0) it.src else Int.MAX_VALUE } ?: Int.MAX_VALUE
            starts[i] = minOf(first, next)
            next = starts[i]
        }
        if (starts.isNotEmpty()) starts[0] = 0
        return starts
    }

    /**
     * Sets [runs] in lines [contentW] wide from [contentLeft], shortened by the floats beside them.
     * The height of a line decides which floats those are, so a line with a picture or ruby in it takes
     * a second pass that knows the heights of the first. [asides] are the boxes in the text itself, of
     * which the floats go to their places as the lines reach them.
     */
    private fun layoutInline(
        runs: List<InlineRun>, contentW: Double, contentLeft: Double, topY: Double,
        style: ComputedStyle, marker: String?, markerColor: CssColor,
        pageStartOffset: Int? = null, asides: List<Aside> = emptyList(), firstLineStyle: ComputedStyle? = null,
    ): List<PositionedLine> {
        val around = activeFloats.size
        var heights: List<Double> = emptyList()
        var passes = 0
        while (true) {
            val lines = layoutLines(runs, contentW, contentLeft, topY, style, marker, markerColor, pageStartOffset, heights, asides, firstLineStyle)
            if (activeFloats.isEmpty() || passes == MAX_FLOAT_PASSES || lines.all { it.insetsHold }) return lines
            passes++
            heights = lines.map { it.height }
            while (activeFloats.size > around) activeFloats.removeAt(activeFloats.lastIndex)
        }
    }

    /** The height of the line that holds some cells, its baseline from its top, and where its inline-blocks stand (CSS 2.1, 10.8). */
    private class LineBox(val height: Double, val ascent: Double, val boxes: Map<Any, BoxMetrics>)

    /** The [LineBox] of [cells] in a block of [style] [contentW] wide, whose line is no lower than [strut] says. It lifts the text in an inline-block to where the block stands. */
    private fun lineBox(cells: List<Cell>, style: ComputedStyle, contentW: Double, strut: ComputedStyle): LineBox {
        // An inline-block's content sits in a line of its own inside the box, and only the box's
        // margin box stands in this line (CSS 2.1, 10.8; #840).
        val own = when {
            cells.none { it.box != null || it.block != null || it.picture != null } -> cells
            else -> cells.filter { it.box == null && it.block == null && it.picture == null }
        }
        // How far the readings and the emphasis marks reach over the baseline, and under it. They
        // take the leading of the line first, and it grows by what does not fit there (CSS Ruby 1,
        // 3.4, and CSS Text Decoration 3, 3.3; #508, #1383).
        var reachOver = 0.0
        var reachUnder = 0.0
        val topOfEm = if (vertical) UPRIGHT_CENTER + 0.5 else DEFAULT_ASCENT
        for (c in cells) {
            val read = c.rubyGroup >= 0
            val mark = if (c.emphasis != null && takesMark(c.cp)) c.fontSize * EMPHASIS_SIZE else 0.0
            if (!read && mark == 0.0) continue
            // A reading and a mark stand on the em box of their base, each as high as its own ascent.
            if (read) reachOver = maxOf(reachOver, c.shift + c.fontSize * (topOfEm + RUBY_SIZE * DEFAULT_ASCENT))
            if (mark > 0.0 && marksOver(c)) {
                val base = c.fontSize * (topOfEm + if (read) RUBY_SIZE else 0.0)
                reachOver = maxOf(reachOver, c.shift + base + mark * if (vertical) 1.0 else DEFAULT_ASCENT)
            } else if (mark > 0.0) reachUnder = maxOf(reachUnder, c.fontSize * DEFAULT_DESCENT + mark - c.shift)
        }
        // CSS 2.1, 10.8.1: the line holds the inline box of the block, the strut, and that of
        // each inline element on it, as high as their line heights (#1213), and the baseline
        // sits half of the leading and the ascent below its top (#852).
        val text = lineExtent(own, strut)
        var ascent = maxOf(text.above, reachOver)
        var lineHeight = ascent + maxOf(text.below, reachUnder)
        // A formula grows the line by its height above the baseline and its depth below it (#32).
        val mathAscent = own.maxOfOrNull { it.math?.ascent ?: 0.0 } ?: 0.0
        val mathDescent = own.maxOfOrNull { it.math?.descent ?: 0.0 } ?: 0.0
        if (mathAscent > ascent) {
            lineHeight += mathAscent - ascent
            ascent = mathAscent
        }
        if (mathDescent > lineHeight - ascent) lineHeight = ascent + mathDescent
        // Each inline-block's margin box, placed by its vertical-align (CSS 2.1, 10.8 and 10.8.1; #840).
        val boxes = if (own === cells) emptyMap() else boxMetrics(cells, contentW)
        // The inline elements that stand at the top or the bottom of the line, once it has its height (10.8.1; #1204).
        val hung = own.mapNotNullTo(LinkedHashSet()) { hungSpan(it.span) }
        if (boxes.isNotEmpty() || hung.isNotEmpty()) {
            var under = lineHeight - ascent
            for (m in boxes.values) {
                if (m.style.verticalAlign == CssVAlign.TOP || m.style.verticalAlign == CssVAlign.BOTTOM) continue
                m.raise = m.lift + raiseIn(m, style)
                ascent = maxOf(ascent, m.up + m.raise)
                under = maxOf(under, m.down - m.raise)
            }
            lineHeight = ascent + under
            // A box aligned to the line's top or bottom grows the line away from that edge, once
            // the boxes on the baseline have set its height.
            for (m in boxes.values) when (m.style.verticalAlign) {
                CssVAlign.TOP -> lineHeight = maxOf(lineHeight, m.up + m.down)
                CssVAlign.BOTTOM -> if (m.up + m.down > lineHeight) { ascent += m.up + m.down - lineHeight; lineHeight = m.up + m.down }
                else -> {}
            }
            for (span in hung) {
                val extent = extentOf(span.style)
                val height = extent.above + extent.below
                if (height > lineHeight) { if (span.style.verticalAlign == CssVAlign.BOTTOM) ascent += height - lineHeight; lineHeight = height }
            }
            for (c in own) hungSpan(c.span)?.let { span ->
                val extent = extentOf(span.style)
                c.shift += if (span.style.verticalAlign == CssVAlign.TOP) ascent - extent.above else ascent - lineHeight + extent.below
            }
            for (m in boxes.values) when (m.style.verticalAlign) {
                CssVAlign.TOP -> m.raise = ascent - m.up
                CssVAlign.BOTTOM -> m.raise = ascent - (lineHeight - m.down)
                else -> {}
            }
            // The box's content moves with it: its text, images and decorations.
            for (c in cells) c.box?.let { b -> boxes[b]?.let { c.shift += it.raise } }
        }
        for (c in cells) c.shift += offsetOf(c.span, contentW).second
        return LineBox(lineHeight, ascent, boxes)
    }
    private fun layoutLines(
        runs: List<InlineRun>, contentW: Double, contentLeft: Double, topY: Double,
        style: ComputedStyle, marker: String?, markerColor: CssColor,
        pageStartOffset: Int?, heights: List<Double>, asides: List<Aside>,
        /** The style of the first line, which then sets the [InlineRun.firstLine] of [runs] (CSS 2.1, 5.12.1; #1188). */
        firstLineStyle: ComputedStyle?,
    ): List<PositionedLine> {
        val preserve = style.whiteSpace != WhiteSpaceMode.NORMAL && style.whiteSpace != WhiteSpaceMode.NOWRAP
        // A percentage indent is of the block's width, which is the width of its lines here (CSS 2.1, 16.1; #838).
        val textIndent = style.percents?.get("text-indent")?.let { it * contentW } ?: style.textIndentPt
        val baseLevel = if (style.direction == Direction.RTL) 1 else 0
        val rtl = baseLevel == 1
        val align = resolvedAlign(style)
        // The last line, and a line that a forced break ends, align as text-align-last says, and
        // with its auto as text-align does, but at the start where that justifies (#508, #573).
        val lastAlign = style.textAlignLast?.let { resolvedAlign(it, style.direction) }
            ?: if (align == TextAlign.JUSTIFY) resolvedAlign(TextAlign.START, style.direction) else align
        // The tops of the lines while they wrap, from the heights of the lines above them. A line that is
        // not full yet has the height it had in the pass before, else the authored line height. A break
        // that clears moves the line after it below its floats (#1176).
        val estH = (style.lineHeightPt ?: style.fontSizePt * 1.4) * lineHeightScale
        val hasFloats = activeFloats.isNotEmpty() || asides.any { it.float != null }
        val boxed = ArrayList<LineBox>()
        val insets = ArrayList<Pair<Double, Double>>()
        val clears = HashMap<Int, CssClear>()
        val tops = ArrayList<Double>()
        fun heightOf(i: Int): Double = boxed.getOrNull(i)?.height ?: heights.getOrNull(i) ?: estH
        fun topOf(i: Int): Double {
            while (tops.size <= i) {
                val k = tops.size
                val y = if (k == 0) topY else tops[k - 1] + heightOf(k - 1)
                tops += clears[k]?.let { maxOf(y, clearY(it)) } ?: y
            }
            return tops[i]
        }
        // A line that nothing fits in beside its floats goes down until something does, or no float is there (CSS 2.1, 9.5; #1193).
        fun lower(i: Int, need: Double) {
            val indent = if (i == 0) textIndent.coerceAtLeast(0.0) else 0.0
            while (true) {
                val top = topOf(i)
                val (l, r) = floatInsets(contentLeft, contentW, top, top + heightOf(i))
                if (l + r <= 0.0 || need + indent <= contentW - l - r + FLEX_EPSILON) return
                val below = floatBottomAfter(top, top + heightOf(i)) ?: return
                tops[i] = below
            }
        }
        // Every word asks for the room of its line, so the last answer stays until a float or the line moves.
        var askedTop = Double.NaN
        var askedHeight = 0.0
        var askedFloats = -1
        var answer = 0.0 to 0.0
        fun insetsFor(i: Int): Pair<Double, Double> {
            if (activeFloats.isEmpty()) return 0.0 to 0.0
            val top = topOf(i)
            val height = heightOf(i)
            if (top != askedTop || height != askedHeight || activeFloats.size != askedFloats) {
                askedTop = top; askedHeight = height; askedFloats = activeFloats.size
                answer = floatInsets(contentLeft, contentW, top, top + height)
            }
            return answer
        }
        // The floats that wait for the line they are in to end, to go below it.
        val below = ArrayList<LaidFloat>()
        // A float goes to the top of the line its place is on when it fits beside the text before it
        // there, else below that line (CSS 2.1, 9.5.1, rules 5 and 6). The text after it wraps around it.
        fun drop(aside: Aside, i: Int, before: Double) {
            aside.line = i
            val float = aside.float ?: return
            val (l, r) = insetsFor(i)
            val indent = if (i == 0) textIndent.coerceAtLeast(0.0) else 0.0
            if (below.isEmpty() && (before <= 0.0 || indent + before + float.width <= contentW - l - r + FLEX_EPSILON)) {
                dropFloat(float, contentLeft, contentW, topOf(i))
            } else below += float
        }
        var strutOfFirst = style
        fun ended(i: Int, cells: List<Cell>) {
            insets += insetsFor(i)
            boxed += lineBox(cells, style, contentW, strut = if (i == 0) strutOfFirst else style)
            for (f in below) dropFloat(f, contentLeft, contentW, topOf(i) + heightOf(i))
            below.clear()
        }
        val availAt: ((Int) -> Double)? = if (!hasFloats) null else { i ->
            val (l, r) = insetsFor(i)
            (contentW - l - r).coerceAtLeast(1.0)
        }
        val ends = ArrayList<KiteLineEnd>()
        val readerStarts = HashMap<Int, Int>()
        val levels = bidiLevels(runs, baseLevel)
        val tokens = tokenize(runs, style, contentW, levels, inlineImageRoom(style), pageStartOffset, asides)
        // The first line breaks as if the whole block had its style, and the text after it goes on in the block's own.
        val firstLine = if (firstLineStyle == null) null else tokenize(
            runs.map { it.firstLine ?: it }, firstLineStyle.copy(hyphensAuto = style.hyphensAuto), contentW, levels, inlineImageRoom(style), pageStartOffset,
        ).takeIf { it.size == tokens.size }
        if (firstLine != null) strutOfFirst = firstLineStyle!!
        val cellLines = wrap(
            tokens, contentW, preserve, availAt,
            firstLine = firstLine,
            // Negative (hanging) indents keep today's behaviour: only a
            // positive indent eats into the first line's budget.
            firstLineIndent = textIndent.coerceAtLeast(0.0),
            ends = ends,
            readerStarts = readerStarts,
            clears = clears,
            startLine = if (hasFloats) ::lower else null,
            asides = asides,
            drop = ::drop,
            endLine = ::ended,
        )
        val lengths = sourceLengths(cellLines, runs)
        val starts = sourceStarts(cellLines, runs.sumOf { codePointCount(it.text) })
        // A cursor on collapsed space still belongs to the new page, even
        // though its first painted cell follows that space in the source.
        // The first line owns the block's leading invisible characters.
        for ((i, offset) in readerStarts) if (i in starts.indices && i > 0) {
            val delta = starts[i] - offset
            starts[i] = offset
            lengths[i] += delta
            lengths[i - 1] -= delta
        }
        val origins = originsOf(runs)
        val visualLines = bidiLines(cellLines, baseLevel) // logical → visual order (UAX #9)
        for (line in visualLines) turnSides(line)
        val out = ArrayList<PositionedLine>(cellLines.size)
        visualLines.forEachIndexed { i, cells ->
            val lineHeight = boxed[i].height
            val ascent = boxed[i].ascent
            val boxes = boxed[i].boxes
            val y = topOf(i)
            val (leftInset, rightInset) = insets[i]
            val lineAvail = (contentW - leftInset - rightInset).coerceAtLeast(1.0)
            val (lineWidth, interiorSpaces) = measure(cells)
            val firstIndent = if (i == 0) textIndent else 0.0
            val slack = (lineAvail - lineWidth - firstIndent).coerceAtLeast(0.0)
            // An empty element that hangs out at the end of a right-to-left line does so on the left.
            val hanging = if (rtl && lineWidth + firstIndent > lineAvail) cellLines[i].takeLastWhile { it.hangs }.sumOf { it.room } else 0.0
            val lastOfRun = i == cellLines.lastIndex || ends.getOrNull(i) == KiteLineEnd.HARD ||
                i + 1 in readerStarts
            val lineAlign = if (lastOfRun) lastAlign else align
            val justify = lineAlign == TextAlign.JUSTIFY && interiorSpaces > 0
            val extraPerSpace = if (justify) slack / interiorSpaces else 0.0
            // Spaceless CJK lines justify between characters: with no interior
            // spaces to stretch, the slack spreads across the inter-cell gaps
            // (JIS-style inter-character expansion). Latin-only spaceless lines
            // (one long word) are left ragged, as every real reader does.
            val stretched = justify ||
                lineAlign == TextAlign.JUSTIFY && interiorSpaces == 0 && justifyCjk(cells, slack)
            // A justified line that cannot stretch sits at the start edge, the right one in
            // right-to-left text (#572).
            val past = lineWidth + firstIndent - lineAvail
            val alignOffset = when {
                // The line of a text field that is wider than the field goes past its start or its end (#1423).
                style.fieldLine != null && past > 0.0 -> if ((style.fieldLine == FieldLine.END) != rtl) -past else 0.0
                hanging > 0.0 -> -minOf(hanging, past)
                stretched -> 0.0
                lineAlign == TextAlign.RIGHT -> slack
                lineAlign == TextAlign.CENTER -> slack / 2
                lineAlign == TextAlign.JUSTIFY && rtl -> slack
                else -> 0.0
            }
            // The first line's indent sits at its start edge, which is the right one in right-to-left
            // text, where the slack before the line already leaves it room (#572).
            val xStart = contentLeft + leftInset + (if (rtl) 0.0 else firstIndent) + alignOffset

            val placed = ArrayList<PlacedRun>()
            val images = ArrayList<PlacedImage>()
            val maths = ArrayList<PlacedMath>()
            if (i == 0 && marker != null) {
                markerRun(marker, style.fontSizePt, contentLeft, contentLeft + contentW, rtl, markerColor)?.let(placed::add)
            }
            val blocks = ArrayList<Pair<Double, BlockBox>>()
            placed.addAll(placeRuns(cells, xStart, extraPerSpace, contentW, boxes, style, images, maths, blocks))
            // An inline-block that holds blocks moves, with all it holds, to where its cell stands:
            // its baseline lifted as its vertical-align says (CSS 2.1, 10.8.1; #840).
            for ((x, b) in blocks) {
                val m = boxes.getValue(b)
                val top = if (b.style.flow == WritingMode.VERTICAL_LR) y + lineHeight - ascent + m.raise - m.below else y + ascent - m.raise - m.above
                shiftSubtree(b, x + m.marginLeft - b.x, top - b.y)
            }
            // The painted box of a picture stands where its image does; the lines of vertical-lr have their over side at their end.
            for (im in images) im.frame?.let { frame ->
                val under = im.rise - if (vertical && frame.style.flow == WritingMode.VERTICAL_LR) imageInset(frame.style).blockStart else imageInset(frame.style).blockEnd
                frame.y = if (frame.style.flow == WritingMode.VERTICAL_LR) y + lineHeight - ascent + under else y + ascent - under - frame.borderBoxHeight
            }
            out.add(PositionedLine(placed, y, lineHeight, ascent, images, lengths[i], ends[i], maths, starts[i], blocks.map { it.second }, origins = origins).also {
                it.readerPageStart = i in readerStarts
                it.insetsHold = !hasFloats || floatInsets(contentLeft, contentW, y, y + lineHeight) == leftInset to rightInset
            })
        }
        if (out.isEmpty()) {
            val h = (style.lineHeightPt ?: style.fontSizePt * 1.4) * lineHeightScale
            val own = marker?.let { markerRun(it, style.fontSizePt, contentLeft, contentLeft + contentW, rtl, markerColor) }
            out.add(PositionedLine(listOfNotNull(own), topY, h, style.fontSizePt * 0.8))
        }
        return out
    }

    /**
     * The bidi level of each char of each run, or null when a left-to-right paragraph has nothing
     * that reorders (#323). UAX #9 resolves each paragraph as a whole, before shaping, so that a
     * bracket mirrors by its own level. A forced line break ends a paragraph, as in browsers. An
     * inline image stands for U+FFFC.
     */
    private fun bidiLevels(runs: List<InlineRun>, baseLevel: Int): List<IntArray>? {
        if (baseLevel == 0 && runs.none { it.picture == null && reorders(it.text) || it.bidi.isNotEmpty() }) return null
        val out = runs.map { IntArray(if (it.picture != null || it.anchor) 1 else it.text.length) { baseLevel } }
        val cps = ArrayList<Int>()
        val owners = ArrayList<Long>()
        fun resolve() {
            if (cps.isEmpty()) return
            val levels = Bidi.resolveLevels(cps.toIntArray(), baseLevel)
            for ((k, owner) in owners.withIndex()) {
                if (owner < 0L) continue
                val levelsOfRun = out[(owner ushr 32).toInt()]
                val at = owner.toInt()
                levelsOfRun[at] = levels[k]
                if (cps[k] >= 0x10000) levelsOfRun[at + 1] = levels[k]
            }
            cps.clear()
            owners.clear()
        }
        // The scopes open in the paragraph so far. Where a run's scopes differ from them, the
        // controls of UAX #9 close the ones it left and open the ones it entered, as a browser
        // inserts them for unicode-bidi (CSS Writing Modes 3, 2.4.2; #932). They own no char.
        var open: List<BidiScope> = emptyList()
        fun control(cp: Int) { cps += cp; owners += -1L }
        fun enter(scopes: List<BidiScope>) {
            var common = 0
            while (common < open.size && common < scopes.size && open[common] === scopes[common]) common++
            for (k in open.size - 1 downTo common) closeScope(open[k], ::control)
            for (k in common until scopes.size) openScope(scopes[k], ::control)
            open = scopes
        }
        for ((r, run) in runs.withIndex()) {
            if (!run.hardBreak) enter(run.bidi)
            when {
                run.hardBreak -> { resolve(); open = emptyList() }
                run.picture != null -> { cps += 0xFFFC; owners += r.toLong() shl 32 }
                else -> {
                    var at = 0
                    while (at < run.text.length) {
                        val cp = codePointAt(run.text, at)
                        if (cp == '\n'.code) resolve() else if (cp != '\r'.code) { cps += cp; owners += (r.toLong() shl 32) or at.toLong() }
                        at += charCount(cp)
                    }
                }
            }
        }
        resolve()
        // A place without text goes with the text after it, as in Chromium.
        for (r in runs.indices.reversed()) if (runs[r].anchor && r < runs.lastIndex) out[r + 1].firstOrNull()?.let { out[r][0] = it }
        return out
    }

    /** The controls that open [scope]: an embedding, an override, an isolate or both (UAX #9, 2.1 to 2.4). */
    private fun openScope(scope: BidiScope, add: (Int) -> Unit) {
        when (scope.kind) {
            UnicodeBidi.EMBED -> add(if (scope.rtl) 0x202B else 0x202A)
            UnicodeBidi.BIDI_OVERRIDE -> add(if (scope.rtl) 0x202E else 0x202D)
            UnicodeBidi.ISOLATE -> add(if (scope.rtl) 0x2067 else 0x2066)
            UnicodeBidi.ISOLATE_OVERRIDE -> { add(if (scope.rtl) 0x2067 else 0x2066); add(if (scope.rtl) 0x202E else 0x202D) }
            UnicodeBidi.PLAINTEXT -> add(0x2068)
            UnicodeBidi.NORMAL -> {}
        }
    }

    /** The controls that close [scope]: PDF for an embedding or override, PDI for an isolate. */
    private fun closeScope(scope: BidiScope, add: (Int) -> Unit) {
        when (scope.kind) {
            UnicodeBidi.EMBED, UnicodeBidi.BIDI_OVERRIDE -> add(0x202C)
            UnicodeBidi.ISOLATE, UnicodeBidi.PLAINTEXT -> add(0x2069)
            UnicodeBidi.ISOLATE_OVERRIDE -> { add(0x202C); add(0x2069) }
            UnicodeBidi.NORMAL -> {}
        }
    }

    /** True when [text] has a character that can move in a left-to-right paragraph. */
    private fun reorders(text: String): Boolean {
        var at = 0
        while (at < text.length) {
            val cp = codePointAt(text, at)
            if (Bidi.classify(cp) in REORDERING) return true
            at += charCount(cp)
        }
        return false
    }

    /** Reorders each line from logical to visual order with the levels of its cells, by rules L1 and L2 (#323). */
    private fun bidiLines(lines: List<List<Cell>>, baseLevel: Int): List<List<Cell>> = lines.map { line ->
        if (baseLevel == 0 && line.all { it.level == 0 }) line
        else {
            val levels = Bidi.lineLevels(IntArray(line.size) { line[it].cp }, IntArray(line.size) { line[it].level }, baseLevel)
            Bidi.reorderVisually(levels).map { line[it] }
        }
    }

    /**
     * Inter-character justification for a spaceless line with at least two
     * CJK cells: distribute [slack] evenly over the gaps between content
     * cells by folding it into each cell's advance, exactly the mechanism
     * letter-spacing and kerning use, so wrap width and drawn pen agree.
     * True when the line now fills its width.
     */
    private fun justifyCjk(cells: List<Cell>, slack: Double): Boolean {
        if (slack <= 0.0) return true
        var last = cells.size - 1
        while (last >= 0 && isGap(cells[last].cp)) last--
        if (last < 1) return false
        if (cells.subList(0, last + 1).count { FontMetrics.isWide(it.cp) } < 2) return false
        val extra = slack / last // `last` = gap count between content cells
        for (k in 0 until last) {
            val c = cells[k]
            if (c.fontSize <= 0.0) continue
            val e1000 = (extra / c.fontSize * 1000.0).roundToInt()
            c.kernAfter1000 += e1000
            c.width += e1000 * c.fontSize / 1000.0
        }
        return true
    }

    /**
     * How many of [cells] to keep on a line [budget] wide when the word breaks between its
     * characters (#574): the most that fit, ending between two characters that [joined] does not
     * hold together, and, when [atLeastOne], one character at least. Zero when nothing fits or
     * the word has no such place. Without a rule of its own, which `word-break: break-all` brings,
     * a phrase of Thai and its like ends between two syllables where one fits (#1137).
     */
    private fun longestFit(
        cells: List<Cell>,
        budget: Double,
        atLeastOne: Boolean = true,
        joined: ((Int, Int) -> Boolean)? = null,
    ): Int {
        if (joined != null) return longestFitAt(cells, budget, atLeastOne) { k -> cells[k - 1].opensText || joined(cells[k - 1].cp, cells[k].cp) }
        val tied = { k: Int -> cells[k - 1].opensText || tiedToPrevious(cells[k - 1].cp, cells[k].cp) }
        // Only the cells that fit and the few after them that a syllable at the cut may need, as the
        // rest of a long word comes here once for each line of it.
        var room = budget
        var near = cells.indexOfFirst { room -= it.room; room < 0.0 }
        near = if (near < 0) cells.size else minOf(cells.size, near + SYLLABLE_CELLS)
        val starts = charStarts(cells.subList(0, near))
        val syllables = WordBreakers.syllableStarts(starts.first)
        if (syllables != null) {
            val at = starts.second
            val cut = longestFitAt(cells.subList(0, near), budget, atLeastOne = false) { k -> tied(k) || at[k] == at[k - 1] || !syllables[at[k]] }
            if (cut > 0) return cut
        }
        return longestFitAt(cells, budget, atLeastOne, tied)
    }

    private inline fun longestFitAt(cells: List<Cell>, budget: Double, atLeastOne: Boolean, joined: (Int) -> Boolean): Int {
        var best = 0
        var width = 0.0
        for (k in 1 until cells.size) {
            width += cells[k - 1].room
            if (joined(k)) continue
            if (width > budget + FIT_SLACK) return if (best == 0 && atLeastOne) k else best
            best = k
        }
        return best
    }

    /** The text of [cells], and where in it the text of each one starts. */
    private fun charStarts(cells: List<Cell>): Pair<String, IntArray> {
        val text = StringBuilder()
        val at = IntArray(cells.size)
        for ((k, cell) in cells.withIndex()) {
            at[k] = text.length
            val own = cell.text
            if (own != null) text.append(own) else appendCodePoint(text, cell.cp)
        }
        // A glyph without text of its own at the end belongs to the last character.
        if (text.isNotEmpty()) for (k in at.indices) at[k] = minOf(at[k], text.length - 1)
        return text.toString() to at
    }

    /**
     * [cells] up to where [longestFit] ends a line, and the rest, or null when no line may end in
     * them. A ligature at the end of the line comes apart, so that the line holds the letters it
     * would hold without the ligature (#1113).
     */
    private fun breakAnywhere(
        cells: List<Cell>,
        budget: Double,
        atLeastOne: Boolean,
        language: String?,
        joined: ((Int, Int) -> Boolean)? = null,
    ): Pair<List<Cell>, List<Cell>>? {
        val cut = longestFit(cells, budget, atLeastOne, joined)
        fun fits(head: List<Cell>) = widthOf(head) <= budget + FIT_SLACK
        // The first cell that the line has no room for.
        val at = if (cut > 0 && fits(cells.subList(0, cut))) cut else 0
        val parts = cells[at].parts?.takeIf { it.size == charsOf(cells[at]) }
        var least: Pair<List<Cell>, List<Cell>>? = null
        if (parts != null) for (inside in parts.size - 1 downTo 1) {
            if ((joined ?: ::tiedToPrevious)(parts[inside - 1].cp, parts[inside].cp)) continue
            val split = splitAt(cells, BreakPoint(at, inside, false, language))
            if (fits(split.first)) return split
            least = split
        }
        if (at == 0 && atLeastOne && least != null) return least
        return if (cut > 0) cells.cut(0, cut) to cells.cut(cut, cells.size) else null
    }

    /**
     * True when `word-break: break-all` may not break between [prev] and [cp] (#508): one grapheme
     * cluster, a closing or joining mark that must not start a line, or an opening one that must
     * not end it (UAX 14, LB 13, 16, 19 and 21), as [rule] has them. `line-break: anywhere` keeps
     * only the grapheme clusters whole.
     */
    private fun heldTogether(prev: Int, cp: Int, rule: LineBreak = LineBreak.AUTO): Boolean =
        if (rule == LineBreak.ANYWHERE) tiedToPrevious(prev, cp)
        else tiedToPrevious(prev, cp) || isCloser(cp, rule) || isOpener(prev, rule) || cp in NO_BREAK_BEFORE ||
            prev in NO_BREAK_AFTER || isGlueSpace(cp) || isGlueSpace(prev)

    /** True when no break may fall between [prev] and [cp]: they make one grapheme cluster. */
    private fun tiedToPrevious(prev: Int, cp: Int): Boolean =
        Normalizer.isMark(cp) || cp == 0x200D || prev == 0x200D || cp == 0x200C ||
            cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF || cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F ||
            jamoJoin(prev, cp)

    /** Whether two conjoining jamo, or a syllable and a jamo, belong to one syllable (UAX #29, GB6 to GB8; #1118). */
    private fun jamoJoin(prev: Int, cp: Int): Boolean {
        val vowel = cp in 0x1160..0x11A7 || cp in 0xD7B0..0xD7C6
        val tail = cp in 0x11A8..0x11FF || cp in 0xD7CB..0xD7FB
        return when (prev) {
            in 0x1100..0x115F, in 0xA960..0xA97C -> vowel || cp in 0x1100..0x115F || cp in 0xA960..0xA97C || cp in 0xAC00..0xD7A3
            in 0x1160..0x11A7, in 0xD7B0..0xD7C6 -> vowel || tail
            in 0xAC00..0xD7A3 -> tail || (vowel && (prev - 0xAC00) % 28 == 0)
            in 0x11A8..0x11FF, in 0xD7CB..0xD7FB -> tail
            else -> false
        }
    }

    /** The one character that [cluster] composes into, such as a syllable of jamo or a kana and its voicing mark, or null. */
    private fun composed(cluster: IntArray): Int? {
        var cps = TextShaper.composeHangul(cluster) { true }?.codePoints ?: cluster
        while (cps.size > 1) {
            val joined = Normalizer.composition(cps[0], cps[1]) ?: return null
            cps = intArrayOf(joined) + cps.copyOfRange(2, cps.size)
        }
        return cps.singleOrNull()
    }

    /**
     * Whether a line may break between [prev] and [cp] because one of them is a hyphen or a dash
     * that the author wrote (UAX #14; #1120): after a hyphen that no digit follows and that starts
     * no word (LB20a, LB25), after an en dash, and on both sides of an em dash (class B2). Not at a
     * quotation mark (LB19), nor before a mark that ends a clause (LB13). [first] when nothing but
     * dashes comes before [cp] in its word.
     */
    private fun breaksAtDash(prev: Int, cp: Int, first: Boolean): Boolean {
        val after = when (CharText.of(cp).let { if (it.length == 1) it[0].category else CharCategory.OTHER_LETTER }) {
            CharCategory.DECIMAL_DIGIT_NUMBER -> prev != '-'.code && prev != 0x2010
            CharCategory.UPPERCASE_LETTER, CharCategory.LOWERCASE_LETTER, CharCategory.TITLECASE_LETTER, CharCategory.MODIFIER_LETTER,
            CharCategory.OTHER_LETTER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER, CharCategory.OTHER_SYMBOL,
            CharCategory.START_PUNCTUATION,
            -> true
            else -> false
        }
        return when {
            cp in EM_DASHES -> prev !in EM_DASHES && prev !in NO_BREAK_AFTER && !isGap(prev) && prev != 0x2011 && prev != 0x2060
            prev in EM_DASHES -> after
            prev in HYPHENS -> after && !(first && (prev == '-'.code || prev == 0x2010))
            else -> false
        }
    }

    /**
     * Line content width (trailing spaces excluded, as they hang) + interior word separator count
     * (for justify). A no-break space stretches like a space; the fixed-width spaces do not (#577).
     */
    private fun measure(cells: List<Cell>): Pair<Double, Int> {
        var last = cells.size - 1
        while (last >= 0 && isGap(cells[last].cp)) last--
        var w = 0.0; var spaces = 0
        for (k in 0..last) {
            w += cells[k].width + cells[k].padBefore + cells[k].padAfter
            if (isWordSeparator(cells[k].cp)) spaces++
        }
        return w to spaces
    }

    /** A list marker hangs outside the start edge: left of the text, or right of it in right-to-left text (#167). */
    private fun markerRun(
        marker: String, fontSize: Double, contentLeft: Double, contentRight: Double, rtl: Boolean, color: CssColor,
    ): PlacedRun? {
        val spec = FontSpec(KiteFontFamily.Serif, bold = false, italic = false)
        var w = 0.0
        val glyphs = ArrayList<TextGlyph>(marker.length)
        for (cp in codePointsOf(marker)) { glyphs.add(glyph(cp, spec)); w += FontMetrics.advancePt(cp, fontSize) }
        if (glyphs.isEmpty()) return null
        val gap = 0.4 * fontSize
        val x = if (rtl) contentRight + gap else (contentLeft - w - gap).coerceAtLeast(0.0)
        return PlacedRun(glyphs, x, fontSize, spec, color.color, alpha = color.alpha)
    }

    /** A cell that paints an image rather than a glyph, or a remote one whose page paints it once it lands (#38). */
    private val Cell.isImage: Boolean get() = picture != null

    private class Cell(
        // The character of the cell, as a code point: a character outside the BMP is one cell (#319).
        val cp: Int, var width: Double, val fontSize: Double,
        val spec: FontSpec, val color: CssColor, var shift: Double, val underline: DecorationLine?,
        val face: EmbeddedFace? = null, var gid: Int = -1,
        // Kerning to the next glyph (1/1000 em), folded into this glyph's advance.
        var kernAfter1000: Int = 0,
        // GPOS mark attachment offset in font design units (0 for non-marks).
        var glyphXOffset: Double = 0.0, var glyphYOffset: Double = 0.0,
        // Ruby: the group id + reading shared by every cell of one <ruby> base.
        val rubyGroup: Int = -1, val rubyText: String? = null, val rubyShown: List<Boolean>? = null,
        // Link target when inside <a href> (see InlineRun.href).
        val href: String? = null,
        // The pronunciation of the element the character belongs to (see InlineRun.speech).
        val speech: SpeechHint? = null,
        // The ids of the elements around the character (see InlineRun.ids).
        val ids: List<String> = emptyList(),
        // The element the character belongs to, in a chapter that scripts run in (see InlineRun.element).
        val element: KiteXmlNode.Element? = null,
        // Inline image cell (cp = U+FFFC): natural draw size + decoded
        // payload. `width` is the pen advance (justification may stretch it);
        // `imageWidth` is what the image actually draws at.
        val imageWidth: Double = 0.0,
        val imageHeight: Double = 0.0,
        val picture: ImageBox? = null,
        val imageAlt: String? = null,
        // A formula cell (cp = U+FFFC): its layout and what the reading order says for it (#32).
        val math: MathBox? = null,
        val mathText: String = "",
        // How many glyphs a ligature cell replaced; 1 for everything else.
        var ligComponents: Int = 1,
        // For a mark that a ligature passed over, the component it goes on, from 1, as HarfBuzz's lig_comp counts (#877).
        var ligComponent: Int = 0,
        // The text of a cell that stands for several characters, such as a ligature; null means [cp].
        var text: String? = null,
        // The cells of the characters that a ligature joined, which a line break inside it shapes again (#1113).
        var parts: List<Cell>? = null,
        // A hidden default ignorable, such as a ZWJ: it draws nothing and takes no advance.
        var invisible: Boolean = false,
        // Envelope padding when the reading is wider than its base (pt). Only the
        // group's first/last cells carry it; it widens wrap/measure and the pen
        // walk in placeRuns without entering the glyph advance stream.
        var padBefore: Double = 0.0, var padAfter: Double = 0.0,
        val lineThrough: DecorationLine? = null,
        val overline: DecorationLine? = null,
        val emphasis: Emphasis? = null,
        val backgroundColor: CssColor? = null,
        // The inline-block this cell is inside, which lays out as one unit (#840).
        val box: InlineBox? = null,
        // The nearest inline element around the cell that paints a box or takes room beside its text (#1466).
        val frame: InlineFrame? = null,
        // The left and right sides of those elements and of the inline-block that stand before and
        // after the cell, outermost first. The pads above count their widths.
        var opens: List<BoxSide> = emptyList(), var closes: List<BoxSide> = emptyList(),
        // The inline element the cell belongs to, when it has a size or a place of its own (#1204, #1213).
        val span: InlineSpan? = null,
        // A place without text, which the sides of an element stand beside (#1470).
        val anchor: Boolean = false,
        // Whether an element goes on there, so the text after it stays on its line.
        val opensText: Boolean = false,
        // An inline-block that holds blocks (cp = U+FFFC), laid out as its own block formatting
        // context, and where its margin box, or a picture's, stands around its baseline (#840).
        val block: BlockBox? = null,
        val atom: BoxMetrics? = null,
        // The bidi level of the character, from [bidiLevels]; odd for right to left.
        val level: Int = 0,
        // Where the cell's character sits in the block's text, in code points. A ligature keeps
        // its first character's. -1 for a space and for a cell the layout adds, such as a
        // hyphen, so a line starts at its first other character.
        var src: Int = -1,
        // text-orientation of the character's element, which vertical text reads (#508).
        val orientation: TextOrientation = TextOrientation.MIXED,
        // A tate-chu-yoko composition (cp = U+FFFC, text its characters): what it draws (#508).
        val combined: Combined? = null,
        // False for `visibility: hidden` (see InlineRun.visible).
        val visible: Boolean = true,
    ) {
        /** Whether it is an element without text, which may hang out at the end of a line. One in an inline-block is part of that box. */
        val hangs: Boolean get() = anchor && box == null

        /** What the line keeps free for the end sides of the elements that start in the cell, less those that end in it (#1469). */
        val held: Double get() = if (opens.isEmpty() && closes.isEmpty()) 0.0 else opens.sumOf { it.held } + closes.sumOf { it.held }

        /** What the cell asks for on its line: its advance, the sides beside it, and [held]. */
        val room: Double get() = width + padBefore + padAfter + held
    }

    /** A tate-chu-yoko composition's glyphs at their own advances across the column, in [face] or the generic font. */
    private class Combined(val glyphs: List<TextGlyph>, val face: EmbeddedFace?)

    /**
     * A place where a line may break inside a word: before the cell [at], or, when a ligature
     * covers it, after the first [inside] characters of that cell (#1113). [hyphen] when the
     * layout draws a hyphen there, as at a soft hyphen and not at a dash of the author (#1120).
     * [language] is that of the word, for the two parts of a ligature.
     */
    private class BreakPoint(val at: Int, val inside: Int, val hyphen: Boolean, val language: String?)

    /** How many characters [c] stands for: 0 for a later glyph of a cluster. */
    private fun charsOf(c: Cell): Int = c.text?.let(::codePointCount) ?: 1

    /** The break point after the first [chars] characters of [cells], or null where the cells do not come apart. */
    private fun breakPoint(cells: List<Cell>, chars: Int, hyphen: Boolean, language: String?): BreakPoint? {
        var before = 0
        for ((k, c) in cells.withIndex()) {
            val n = charsOf(c)
            if (n == 0) continue
            if (before == chars) return if (k > 0) BreakPoint(k, 0, hyphen, language) else null
            if (chars < before + n) return if (c.parts?.size == n) BreakPoint(k, chars - before, hyphen, language) else null
            before += n
        }
        return null
    }

    /** [cells] before and after [point]. The two parts of a ligature are shaped on their own, as browsers do. */
    private fun splitAt(cells: List<Cell>, point: BreakPoint): Pair<List<Cell>, List<Cell>> {
        val ligature = cells[point.at]
        val parts = ligature.parts
        if (point.inside == 0 || parts == null) return cells.cut(0, point.at) to cells.cut(point.at, cells.size)
        fun shaped(from: Int, to: Int): List<Cell> {
            val out = parts.subList(from, to).mapTo(ArrayList()) { likeCell(it, it.gid, it.kernAfter1000).also { c -> c.src = it.src } }
            shapeWord(out, point.language)
            positionWord(out, point.language)
            return out
        }
        val head = shaped(0, point.inside)
        val tail = shaped(point.inside, parts.size)
        head.first().let { it.padBefore = ligature.padBefore; it.opens = ligature.opens }
        tail.last().let { it.padAfter = ligature.padAfter; it.closes = ligature.closes }
        return (cells.subList(0, point.at) + head) to (tail + cells.subList(point.at + 1, cells.size))
    }

    /** Those of [points] of [cells] that lie after its first cells, [head], as places of the cells [rest] that follow them. */
    private fun pointsAfter(points: List<BreakPoint>, cells: List<Cell>, head: List<Cell>, rest: List<Cell>): List<BreakPoint> {
        if (points.isEmpty()) return points
        val out = ArrayList<BreakPoint>(points.size)
        // The points are in order, so one walk over the cells finds the places of all of them.
        var chars = -head.sumOf(::charsOf)
        var from = 0
        var at = 0
        var before = 0
        for (p in points) {
            while (from < p.at) chars += charsOf(cells[from++])
            val place = chars + p.inside
            if (place <= 0) continue
            while (at < rest.size) {
                val n = charsOf(rest[at])
                if (n > 0 && place < before + n) break
                before += n
                at++
            }
            if (at == rest.size) break
            val inside = place - before
            if (inside == 0 && at > 0 || inside > 0 && rest[at].parts?.size == charsOf(rest[at])) out += BreakPoint(at, inside, p.hyphen, p.language)
        }
        return out
    }

    /** The room that [cells] ask for on a line: what they take, and what the elements that go on after them hold for their end side (#1469). */
    private fun widthOf(cells: List<Cell>): Double = cells.sumOf { it.room }

    /** The width of the longest part of [word] that no line break divides, with [lead] points before the first part. */
    private fun longestPart(word: Token.Word, lead: Double): Double {
        var cells = word.cells
        var points = word.breaks
        var longest = 0.0
        var before = lead
        while (true) {
            val p = points.firstOrNull() ?: return maxOf(longest, before + widthOf(cells))
            val (head, tail) = splitAt(cells, p)
            longest = maxOf(longest, before + widthOf(head) + if (p.hyphen) hyphenWidth(head.last()) else 0.0)
            points = pointsAfter(points.drop(1), cells, head, tail)
            cells = tail
            before = 0.0
        }
    }

    private sealed class Token {
        /**
         * [overflowWrap]: the word may break between two characters when it cannot fit a line of
         * its own (#574). [breakAll]: a line may break between two of its letters wherever it
         * ends, `word-break: break-all` or `line-break: anywhere` (#508).
         */
        class Word(
            val cells: List<Cell>,
            val width: Double,
            val breaks: List<BreakPoint> = emptyList(),
            val overflowWrap: Boolean = false,
            val breakAll: Boolean = false,
            /** The `line-break` of the word's text, which says where [breakAll] may break it (#508). */
            val lineBreak: LineBreak = LineBreak.AUTO,
            /** The language of the text, for the two parts of a ligature that a line break divides. */
            val language: String? = null,
        ) : Token()
        /**
         * [tab]: for a tab, the distance between tab stops, so where white space is kept its width is
         * what reaches the next stop, known only once the line is placed (CSS Text 3, 4.2; #847).
         */
        class Space(val cell: Cell, val tab: Double = 0.0) : Token() {
            val width: Double get() = cell.width
        }
        /** A forced break; the line after it goes below the floats that [clear] names (#1176). */
        class Break(val clear: CssClear = CssClear.NONE) : Token()
        /** A reader's page cursor, not a character or an authored hard line break. */
        class PageStart(val offset: Int) : Token()
    }

    /**
     * Joins the start of an element that goes on, a word without text, to the word after it, so that no line ends between them, and
     * an empty element at the start of a line to the text after it too (#1470).
     */
    private fun joinAnchors(tokens: ArrayList<Token>, asides: List<Aside>) {
        fun isPlace(token: Token) = token is Token.Word && token.cells.all { it.hangs }
        if (tokens.none(::isPlace)) return
        val out = ArrayList<Token>(tokens.size)
        // Where each token has gone.
        val places = IntArray(tokens.size + 1)
        // The cells of the places that wait for the word after them.
        val held = ArrayList<Cell>()
        for ((i, token) in tokens.withIndex()) {
            places[i] = out.size
            if (isPlace(token) && i < tokens.lastIndex && tokens[i + 1] is Token.Word &&
                ((token as Token.Word).cells.last().opensText || held.isNotEmpty() || out.lastOrNull().let { it == null || it is Token.Break })
            ) {
                held += token.cells
            } else if (held.isNotEmpty() && token is Token.Word) {
                val n = held.size
                out += Token.Word(
                    held + token.cells, widthOf(held) + token.width, token.breaks.map { BreakPoint(it.at + n, it.inside, it.hyphen, it.language) },
                    token.overflowWrap, token.breakAll, token.lineBreak, token.language,
                )
                held.clear()
            } else out += token
        }
        places[tokens.size] = out.size
        for (a in asides) a.token = places[a.token.coerceAtMost(tokens.size)]
        tokens.clear()
        tokens += out
    }

    /**
     * How tall a horizontal inline image may be: the page's content height, less what its line
     * adds below the image, so the image and its line fit one page (#426). An inline image sits on
     * the baseline, so its line is the image plus the part of the line box below the baseline. In
     * vertical text it may be as wide as the page.
     */
    private fun inlineImageRoom(style: ComputedStyle): Double {
        if (maxImageHeight == Double.MAX_VALUE || !inFlow || vertical) return maxImageHeight
        val lineHeight = (style.lineHeightPt ?: style.fontSizePt * 1.4) * lineHeightScale
        val below = (lineHeight - style.fontSizePt * 0.8).coerceAtLeast(0.0)
        return (maxImageHeight - below).coerceAtLeast(1.0)
    }

    /** This style with every size that is a share of an unknown width left out, as an intrinsic size reads it (CSS Sizing 3, 5.2.1). */
    private fun withoutShares(s: ComputedStyle): ComputedStyle {
        val p = s.percents ?: return s
        fun kept(name: String, v: Double?): Double? = v.takeIf { name !in p }
        return s.copy(
            widthPt = kept("width", s.widthPt), minWidthPt = kept("min-width", s.minWidthPt), maxWidthPt = kept("max-width", s.maxWidthPt),
            percents = null,
            borderBox = s.borderBox?.run { copy(width = kept("width", width), minWidth = kept("min-width", minWidth), maxWidth = kept("max-width", maxWidth)) },
        )
    }

    /**
     * Sizes [box], a picture on a line [contentW] long, at most [imageRoom] across the lines, as a
     * block picture is sized (CSS 2.1, 10.4 and 10.7; #1203), and measures its margin box, whose
     * under edge stands on the baseline (10.8.1). Null when it has no picture to show.
     */
    private fun inlinePicture(
        box: ImageBox, contentW: Double, imageRoom: Double, parentFontSize: Double,
        style: ComputedStyle = if (boxContainingWidth(contentW) > 0.0) pictureStyle(box.style, contentW) else withoutShares(box.style),
        measuring: Boolean = contentW >= FLEX_UNBOUNDED,
    ): BoxMetrics? {
        val over = if (style.flow == WritingMode.VERTICAL_LR) style.marginBottomPt else style.marginTopPt
        val under = if (style.flow == WritingMode.VERTICAL_LR) style.marginTopPt else style.marginBottomPt
        layoutImage(box, 0.0, contentW, 0.0, style, lineRoom = if (imageRoom == Double.MAX_VALUE) imageRoom else imageRoom - over - under, measuring = measuring)
        if (box.drawWidth <= 0.0 || box.drawHeight <= 0.0) return null
        return BoxMetrics(
            style, above = box.borderBoxHeight, below = 0.0, marginTop = over, marginBottom = under,
            marginLeft = style.marginLeftPt, marginRight = style.marginRightPt, parentFontSize = parentFontSize, picture = true,
        )
    }

    /**
     * A tate-chu-yoko composition (CSS Writing Modes 3, 9.1, #508): [text] side by side in one cell
     * an em long down the column, which [placeRuns] makes a run of its own and the painter squeezes
     * into an em across the column. It takes the run's face when that has every character, else a
     * face that does. Letter-spacing goes after it, as after one character, and not inside it.
     */
    private fun combinedCell(run: InlineRun, text: String, face: EmbeddedFace?, spec: FontSpec, shift: Double, level: Int, src: Int): Cell {
        val fs = run.fontSizePt
        val cps = codePointsOf(text)
        val f = face?.let { own -> own.takeIf { cps.all { own.gidFor(it) != 0 } } ?: fonts.coveringAll(cps)?.let { synthesized(it, run) } }
        val glyphs = cps.map { cp ->
            if (f == null) glyph(cp, spec)
            else f.gidFor(cp).let { gid -> TextGlyph(0, 1, gid, CharText.of(cp), f.advance1000(gid).toDouble(), f.outline(gid), cp == ' '.code) }
        }
        val spacing = if (run.letterSpacingPt != 0.0 && fs > 0.0) (run.letterSpacingPt / fs * 1000.0).roundToInt() else 0
        return Cell(
            0xFFFC, fs + spacing * fs / 1000.0, fs, spec, run.ink, shift, run.underline,
            kernAfter1000 = spacing,
            rubyGroup = run.rubyGroup, rubyText = run.rubyText, rubyShown = run.rubyShown, href = run.href, speech = run.speech, ids = run.ids,
            element = run.element, text = text,
            lineThrough = run.lineThrough, overline = run.overline, emphasis = run.emphasis, backgroundColor = run.backgroundColor, visible = run.visible, span = run.span, box = run.box, frame = run.frame,
            level = level, src = src, combined = Combined(glyphs, f),
        )
    }

    private fun tokenize(
        runs: List<InlineRun>,
        /** The style of the block that holds the text. */
        style: ComputedStyle,
        contentW: Double = Double.MAX_VALUE,
        levels: List<IntArray>? = null,
        imageRoom: Double = Double.MAX_VALUE,
        pageStartOffset: Int? = null,
        asides: List<Aside> = emptyList(),
        /** Whether the first or, for false, the last text of an inline element is among [runs], when they are not all of the block. */
        sides: (InlineFrame, Boolean) -> Boolean = { _, _ -> true },
    ): List<Token> {
        val tokens = ArrayList<Token>()
        var word = ArrayList<Cell>()
        var wordW = 0.0
        var softHyphens = ArrayList<Int>()
        // Where a line may break in the word at a dash that the author wrote (#1120).
        var dashes = ArrayList<Int>()
        // Whether a run that the word's characters come from lets it break anywhere (#574).
        var wordWraps = false
        // Whether a run that the word's characters come from lets a line break between its letters (#508).
        var wordBreaksAll = false
        // The `line-break` of the word's characters (#508).
        var wordLineBreak = LineBreak.AUTO
        // Whether a nowrap run gave the word a character, so it is not hyphenated (#845).
        var wordNoWrap = false
        // The language of the run that gave the word its first character, which picks its patterns (#864).
        var wordLang: String? = null
        var wordLangSet = false
        // A nowrap run keeps its line, here as in the book (#1037).
        fun breaksLongWord(run: InlineRun) = run.overflowWrap || (fitToWidth && !run.noWrap)
        fun joined(run: InlineRun) {
            wordNoWrap = wordNoWrap || run.noWrap
            if (!wordLangSet) { wordLang = run.language; wordLangSet = true }
        }
        // The next character's place in the block's text; it counts what draws nothing too.
        var srcAt = 0
        fun addWord() {
            if (word.isNotEmpty()) {
                val isRuby = word.first().rubyGroup >= 0
                // The places where a line may break, by the characters before them, and whether a hyphen is
                // drawn there. A ruby base has none, and break-all applies no hyphenation (CSS Text 3,
                // 5.2). Nor does a word that a nowrap run keeps on one line (#845).
                val places = if (isRuby || wordBreaksAll || wordNoWrap) emptyList() else {
                    val at = LinkedHashMap<Int, Boolean>()
                    softHyphens.associateWithTo(at) { true }
                    val h = if (wordLangSet && wordLang != null) Hyphenator.forLanguage(wordLang) else hyphenator
                    if (style.hyphensAuto && h != null) hyphenPoints(word, h).associateWithTo(at) { true }
                    dashes.associateWithTo(at) { false }
                    at.entries.map { (k, hyphen) -> word.subList(0, k).sumOf(::charsOf) to hyphen }.sortedBy { it.first }
                }
                // Letters stood upright one per em neither join nor kern (#508).
                if (word.none { uprightOnlyByStyle(it.cp, it.orientation) }) shapeWord(word, wordLang)
                positionWord(word, wordLang)
                val pts = places.mapNotNull { (chars, hyphen) -> breakPoint(word, chars, hyphen, wordLang) }
                // A reading wider than its base pads the base's envelope
                // symmetrically so the overlay never collides with neighbours.
                if (isRuby) {
                    val rt = word.first().rubyText
                    if (rt != null) {
                        val rubyW = rubyGlyphs(rt, word.first()).width
                        val baseW = word.sumOf { it.width }
                        if (rubyW > baseW) {
                            val pad = (rubyW - baseW) / 2
                            word.first().padBefore += pad
                            word.last().padAfter += pad
                        }
                    }
                }
                val w = word.sumOf { it.width + it.padBefore + it.padAfter }
                val last = tokens.lastOrNull()
                // Kinsoku no-break-after: a word following an opener token
                // (e.g. （word) merges into it; hyphen indices shift past the
                // opener prefix.
                if (last is Token.Word && last.cells.isNotEmpty() && isOpener(last.cells.last().cp, last.lineBreak)) {
                    tokens[tokens.lastIndex] =
                        Token.Word(
                            last.cells + word, last.width + w, pts.map { BreakPoint(it.at + last.cells.size, it.inside, it.hyphen, it.language) },
                            last.overflowWrap || wordWraps, last.breakAll || wordBreaksAll, wordLineBreak, wordLang,
                        )
                } else {
                    tokens.add(Token.Word(word, w, pts, wordWraps, wordBreaksAll, wordLineBreak, wordLang))
                }
                word = ArrayList(); wordW = 0.0; softHyphens = ArrayList(); dashes = ArrayList(); wordWraps = false; wordBreaksAll = false
                wordNoWrap = false; wordLang = null; wordLangSet = false
                wordLineBreak = LineBreak.AUTO
            }
        }
        fun endWord() {
            // A phrase of Thai and its like is one token for each of its words, when the app has a breaker (#1137).
            val starts = if (word.size < 2 || wordNoWrap || word.first().rubyGroup >= 0 || wordBreaksAll) emptyList() else {
                val (text, at) = charStarts(word)
                var k = 0
                WordBreakers.wordStarts(text).mapNotNull { start ->
                    while (k < at.size && at[k] < start) k++
                    k.takeIf { it > 0 && it < at.size && at[it] == start }
                }
            }
            if (starts.isEmpty()) { addWord(); return }
            val phrase = word
            val hyphens = softHyphens
            val wraps = wordWraps; val rule = wordLineBreak; val lang = wordLang; val langSet = wordLangSet
            for ((from, to) in (listOf(0) + starts).zip(starts + phrase.size)) {
                word = ArrayList(phrase.subList(from, to))
                softHyphens = hyphens.filterTo(ArrayList()) { it in from + 1..to }.mapTo(ArrayList()) { it - from }
                wordWraps = wraps; wordLineBreak = rule; wordLang = lang; wordLangSet = langSet
                addWord()
            }
        }
        // The last run that a tate-chu-yoko composition has taken (#508).
        var combinedTo = -1
        // Whether a `<wbr>` has ended a word. A space after it is no part of the next one.
        var broken = false
        var nextAside = 0
        for ((r, run) in runs.withIndex()) {
            if (r <= combinedTo) continue
            val levelsOfRun = levels?.get(r)
            // A float in a word does not end it: its letters still meet (#1192).
            if (run.aside != null) {
                if (nextAside < asides.size) asides[nextAside++].token = tokens.size
                continue
            }
            if (run.hardBreak) { endWord(); tokens.add(Token.Break(run.clear)); continue }
            if (run.wordBreak) {
                // An inline-block is one unit of its line (#840).
                if (run.box == null) { endWord(); broken = true }
                continue
            }
            if (run.anchor) {
                val cell = Cell(
                    WORD_JOINER, 0.0, run.fontSizePt, fontSpec(run.family, run.bold, run.italic), run.ink, raiseOf(run.span, run.box?.style ?: style), null,
                    href = run.href, ids = run.ids, element = run.element, visible = run.visible, span = run.span, box = run.box, frame = run.frame,
                    level = levelsOfRun?.get(0) ?: 0, anchor = true, opensText = run.opensText,
                )
                // Between two letters it does not part the word. After a space it can stay on the line without what follows.
                if (word.isEmpty()) tokens.add(Token.Word(listOf(cell), 0.0)) else word.add(cell)
                continue
            }
            // Inline image: one unbreakable single-cell token, sized from CSS
            // width/height (or the HTML attributes, both already in points),
            // else the intrinsic pixel size at 0.75pt/px, capped to the
            // content width. Undecodable images are skipped like block ones.
            if (run.picture != null) {
                endWord()
                val src = srcAt
                srcAt += codePointCount(run.text)
                val picture = run.picture ?: continue
                val metrics = inlinePicture(picture, contentW, imageRoom, run.fontSizePt) ?: continue
                metrics.lift = raiseOf(run.span, run.box?.style ?: style)
                val inlineSize = metrics.marginLeft + picture.borderBoxWidth + metrics.marginRight
                val cell = Cell(
                    0xFFFC, inlineSize, run.fontSizePt, fontSpec(run.family, run.bold, run.italic),
                    run.ink, 0.0, null, visible = run.visible,
                    href = run.href, element = run.element, imageWidth = picture.drawWidth, imageHeight = picture.drawHeight, picture = picture, atom = metrics,
                    imageAlt = run.imageAlt, span = run.span, box = run.box, frame = run.frame, level = levelsOfRun?.get(0) ?: 0, src = src,
                )
                tokens.add(Token.Word(listOf(cell), inlineSize))
                continue
            }
            // An inline-block that holds blocks: one unbreakable cell as wide as its margin box (#840).
            val block = run.block
            if (block != null) {
                endWord()
                val src = srcAt
                srcAt += codePointCount(run.text)
                val cell = blockCell(block, run, contentW, levelsOfRun?.get(0) ?: 0, src)
                cell.atom?.lift = raiseOf(run.span, run.box?.style ?: style)
                tokens.add(Token.Word(listOf(cell), cell.width))
                continue
            }
            // A formula: one unbreakable cell as wide as its layout (#32).
            if (run.math != null) {
                endWord()
                val src = srcAt
                srcAt += codePointCount(run.text)
                val box = MathLayout(run.family, run.fontSizePt).layout(run.math)
                tokens.add(
                    Token.Word(
                        listOf(
                            Cell(
                                0xFFFC, box.width, run.fontSizePt, fontSpec(run.family, run.bold, run.italic), run.ink, 0.0, null, visible = run.visible,
                                href = run.href, speech = run.speech, ids = run.ids, element = run.element, frame = run.frame, math = box, mathText = run.math.readingText,
                                level = levelsOfRun?.get(0) ?: 0, src = src,
                            ),
                        ),
                        box.width,
                    ),
                )
                continue
            }
            // Never mix ruby groups (or ruby and plain text) inside one word: the
            // group must stay one unbreakable token with a single overlay.
            if (word.isNotEmpty() && word.last().rubyGroup != run.rubyGroup) endWord()
            val fs = run.fontSizePt
            val shift = raiseOf(run.span, run.box?.style ?: style)
            val spec = fontSpec(run.family, run.bold, run.italic)
            val firstChar = run.text.firstOrNull()?.code ?: -1
            // CSS Fonts 4, 5.2 by weight, and the face whose unicode-range holds the run's first character (#929).
            val face = (run.fontFamilyNames.firstNotNullOfOrNull { fonts.match(it, run.fontWeight, run.italic, firstChar) }
                ?: run.fontFamilyNames.firstNotNullOfOrNull { fonts.match(it, run.fontWeight, run.italic) })?.let { synthesized(it, run) }
            // Tate-chu-yoko: the text of one element, which may come as several runs, is one cell an
            // em long down the column, set as an ideograph is between its neighbours. A space or a
            // line break at either end of it is dropped (#508).
            if (vertical && run.combineGroup >= 0) {
                var end = r
                while (end + 1 < runs.size && runs[end + 1].combineGroup == run.combineGroup &&
                    !runs[end + 1].hardBreak && runs[end + 1].picture == null && runs[end + 1].math == null
                ) end++
                val all = buildString { for (k in r..end) append(runs[k].text) }
                val lead = all.length - all.trimStart(' ', '\n', '\r').length
                val core = all.trim(' ', '\n', '\r').filter { it != '\n' && it != '\r' }
                if (core.isNotEmpty()) {
                    val cell = combinedCell(run, core, face, spec, shift, levelsOfRun?.getOrNull(lead) ?: 0, srcAt + lead)
                    srcAt += codePointCount(all)
                    combinedTo = end
                    if (run.rubyGroup >= 0) {
                        // A ruby base stays one word.
                        word.add(cell); wordW += cell.width; joined(run)
                    } else {
                        endWord()
                        val last = tokens.lastOrNull()
                        if (last is Token.Word && last.cells.isNotEmpty() && isOpener(last.cells.last().cp, last.lineBreak)) {
                            tokens[tokens.lastIndex] = Token.Word(last.cells + cell, last.width + cell.width, lineBreak = run.lineBreak)
                        } else {
                            tokens.add(Token.Word(listOf(cell), cell.width, lineBreak = run.lineBreak))
                        }
                    }
                    continue
                }
            }
            fun cellFor(cp: Int, level: Int, src: Int): Cell {
                // font-variant: small-caps. Prefer the face's real `smcp` glyph;
                // otherwise synthesize: the UPPERCASE form at 0.8x size (the cell
                // then carries the uppercase char, a documented extraction quirk).
                var c = cp
                var cellFs = fs
                var smcpGid = -1
                if (run.smallCaps && CaseMapping.isLowercase(cp)) {
                    val g0 = face?.gidFor(cp) ?: 0
                    val s = if (g0 != 0) face!!.substSingle("smcp", g0) else 0
                    if (g0 != 0 && s != g0) smcpGid = s
                    else if (run.synthesis.smallCaps) { c = CaseMapping.uppercase(cp); cellFs = fs * SMALL_CAPS_SCALE }
                }
                // Per-glyph fallback: a codepoint missing from the matched face
                // (cmap -> gid 0, `.notdef`) must not paint tofu. Try any other
                // registered face that has it; failing that, the generic
                // FontMetrics cell (face null) rides the system-font path.
                // Mixed-face words degrade gracefully: the shaping passes skip
                // multi-face words and placeRuns splits runs on a face change.
                val f = when {
                    face == null -> null
                    smcpGid >= 0 -> face
                    // A character outside the face's unicode-range goes to the face of the family
                    // list that has it in range, before any other fallback (CSS Fonts 4, 4.5; #929).
                    !face.inRange(c) -> run.fontFamilyNames.firstNotNullOfOrNull { fonts.match(it, run.fontWeight, run.italic, c) }
                        ?.takeIf { it.gidFor(c) != 0 }.let { it ?: fonts.fallbackFor(c, run.bold, run.italic) }?.let { synthesized(it, run) }
                    face.gidFor(c) != 0 -> face
                    // A variation selector stays with its base's face, so the word shapes as one and
                    // the selector picks the base's variant glyph there (#914).
                    TextShaper.isVariationSelector(c) -> face
                    else -> fonts.fallbackFor(c, run.bold, run.italic)?.let { synthesized(it, run) }
                }
                val cell = if (f != null) {
                    var gid = if (smcpGid >= 0) smcpGid else f.gidFor(c)
                    if (run.language != null && run.rubyGroup < 0 && FontMetrics.isWide(c)) gid = localGid(f, gid, c, run.language)
                    var orientation = run.textOrientation
                    if (upright(c, orientation)) {
                        val form = verticalGid(f, gid, c)
                        if (form != null) gid = form else if (orientation == TextOrientation.MIXED && turnsWithoutForm(c)) orientation = TextOrientation.SIDEWAYS
                    }
                    Cell(c, penAdvance1000(f, gid, c, orientation) * cellFs / 1000.0, cellFs, spec, run.ink, shift, run.underline, f, gid,
                        rubyGroup = run.rubyGroup, rubyText = run.rubyText, rubyShown = run.rubyShown, href = run.href, speech = run.speech, ids = run.ids,
                        element = run.element,
                        lineThrough = run.lineThrough, overline = run.overline, emphasis = run.emphasis, backgroundColor = run.backgroundColor, visible = run.visible, span = run.span, box = run.box, frame = run.frame, level = level, src = src,
                        orientation = orientation)
                } else {
                    // An upright letter of the generic font takes one em down the column (#508).
                    val advance = if (uprightOnlyByStyle(c, run.textOrientation)) cellFs
                    else FontMetrics.advancePt(c, cellFs, run.bold, run.italic, run.family)
                    Cell(c, advance, cellFs, spec, run.ink, shift, run.underline,
                        rubyGroup = run.rubyGroup, rubyText = run.rubyText, rubyShown = run.rubyShown, href = run.href, speech = run.speech, ids = run.ids,
                        element = run.element,
                        lineThrough = run.lineThrough, overline = run.overline, emphasis = run.emphasis, backgroundColor = run.backgroundColor, visible = run.visible, span = run.span, box = run.box, frame = run.frame, level = level, src = src,
                        orientation = run.textOrientation)
                }
                // letter-spacing: added to every glyph advance, kept in sync
                // between the wrap width and the drawn advance (like kerning).
                if (run.letterSpacingPt != 0.0) {
                    val ls1000 = (run.letterSpacingPt / cellFs * 1000.0).roundToInt()
                    cell.kernAfter1000 += ls1000
                    cell.width += ls1000 * cellFs / 1000.0
                }
                return cell
            }
            // A space that keeps its width: the face's own advance for it, else its width by Unicode (#577).
            // It holds the face's space glyph, so a word around a no-break space still shapes and kerns.
            fun spaceCell(cp: Int, level: Int, src: Int): Cell {
                val own = face?.gidFor(cp) ?: 0
                val em = spaceEm(cp)
                val stand = spaceStandIn(cp)
                val w = when {
                    face != null && own != 0 -> penAdvance1000(face, own, cp) * fs / 1000.0
                    em != null -> em * fs
                    face != null -> face.advance1000(face.gidFor(stand)) * fs / 1000.0
                    else -> FontMetrics.advancePt(stand, fs, run.bold, run.italic, run.family)
                }
                // word-spacing adds to the no-break space, a word separator; letter-spacing to every advance.
                val spacing = run.letterSpacingPt + if (isWordSeparator(cp)) run.wordSpacingPt else 0.0
                return Cell(
                    cp, w + spacing, fs, spec, run.ink, shift, run.underline, face, face?.gidFor(' '.code) ?: -1,
                    rubyGroup = run.rubyGroup, rubyText = run.rubyText, rubyShown = run.rubyShown, href = run.href, speech = run.speech, ids = run.ids,
                    element = run.element,
                    lineThrough = run.lineThrough, overline = run.overline, emphasis = run.emphasis, backgroundColor = run.backgroundColor, visible = run.visible, span = run.span, box = run.box, frame = run.frame, level = level, src = src,
                )
            }
            var at = 0
            while (at < run.text.length) {
                val cp = codePointAt(run.text, at)
                val level = levelsOfRun?.get(at) ?: 0
                val src = srcAt++
                at += charCount(cp)
                // A wide character with the marks, jamo and selectors that make one grapheme cluster with it (#1118).
                val wide = FontMetrics.isWide(cp)
                var clusterEnd = at
                if (wide) {
                    var prev = cp
                    while (clusterEnd < run.text.length) {
                        val next = codePointAt(run.text, clusterEnd)
                        if (!tiedToPrevious(prev, next)) break
                        clusterEnd += charCount(next)
                        prev = next
                    }
                }
                val cluster: List<Cell>? = if (clusterEnd == at) null else {
                    val text = run.text.substring(at - charCount(cp), clusterEnd)
                    val cps = codePointsOf(text)
                    at = clusterEnd
                    srcAt += cps.size - 1
                    val alone = cellFor(cp, level, src)
                    val whole = composed(cps)?.let { cellFor(it, level, src) }?.takeIf { it.face != null || alone.face == null }
                    when {
                        // The font has the composed character. The text stays that of the book.
                        whole != null -> listOf(whole.also { if (it.face != null) it.text = text })
                        // A host font draws the cluster as it does in any other text.
                        alone.face == null -> listOf(alone.also { it.text = text })
                        else -> cps.mapIndexed { k, c -> if (k == 0) alone else cellFor(c, level, src + k) }
                    }
                }
                when {
                    cp == '\n'.code -> { endWord(); tokens.add(Token.Break()) }
                    cp == '\r'.code -> {}
                    cp == 0x00AD -> softHyphens.add(word.size) // soft hyphen: a break point, drawn only if used
                    // A zero-width space is a place to break and nothing more (#577).
                    cp == 0x200B -> endWord()
                    // A no-break space joins the characters on its two sides into one word (#577),
                    // and so does every space of a nowrap run (#845).
                    isGlueSpace(cp) || (run.noWrap && cp == ' '.code && !(broken && word.isEmpty())) -> {
                        val c = spaceCell(cp, level, src); word.add(c); wordW += c.width; joined(run)
                        wordWraps = wordWraps || breaksLongWord(run)
                        wordBreaksAll = wordBreaksAll || run.breakAll || run.lineBreak == LineBreak.ANYWHERE
                        wordLineBreak = run.lineBreak
                    }
                    // The other spaces keep their width and end the word they follow: a line may break
                    // after one, and one at the end of a line hangs past it (#577).
                    isFixedSpace(cp) -> {
                        endWord()
                        val c = spaceCell(cp, level, src)
                        val last = tokens.lastOrNull()
                        if (last is Token.Word) {
                            tokens[tokens.lastIndex] = Token.Word(last.cells + c, last.width + c.width, last.breaks, last.overflowWrap, last.breakAll)
                        } else {
                            tokens.add(Token.Word(listOf(c), c.width))
                        }
                    }
                    isWhitespace(cp) -> {
                        endWord()
                        val sw = if (face != null) face.advance1000(face.gidFor(' '.code)) * fs / 1000.0
                        else FontMetrics.advancePt(' '.code, fs, run.bold, run.italic, run.family)
                        // word-spacing adds to spaces; letter-spacing to every advance.
                        val spaceW = sw + run.wordSpacingPt + run.letterSpacingPt
                        val tab = if (cp == '\t'.code) run.tabLengthPt ?: (run.tabSpaces * spaceW) else 0.0
                        tokens.add(Token.Space(Cell(
                            ' '.code, spaceW, fs, spec, run.ink, shift, run.underline,
                            href = run.href, speech = run.speech, ids = run.ids, element = run.element,
                            lineThrough = run.lineThrough, overline = run.overline, backgroundColor = run.backgroundColor, visible = run.visible, span = run.span, box = run.box, frame = run.frame, level = level,
                        ), tab))
                    }
                    // keep-all: CJK letters join the word like Latin ones. A break may still come
                    // before an opener and after a closer (#508).
                    wide && run.rubyGroup < 0 && (run.keepAll || run.noWrap) && run.lineBreak != LineBreak.ANYWHERE -> {
                        if (isOpener(cp, run.lineBreak)) endWord()
                        for (c in cluster ?: listOf(cellFor(cp, level, src))) { word.add(c); wordW += c.width }
                        joined(run)
                        wordWraps = wordWraps || breaksLongWord(run)
                        wordLineBreak = run.lineBreak
                        if (isCloser(cp, run.lineBreak)) endWord()
                    }
                    // Ruby bases do not split per CJK char: the whole base is one token.
                    wide && run.rubyGroup < 0 -> {
                        // CJK ideographs break per character; kinsoku merges: a closer
                        // stays with the char before it, and anything after an opener
                        // stays with the opener (an opener must not end a line).
                        endWord()
                        val cells = cluster?.toMutableList() ?: mutableListOf(cellFor(cp, level, src))
                        if (cells.size > 1) { shapeWord(cells, run.language); positionWord(cells, run.language) }
                        val width = cells.sumOf { it.width }
                        val last = tokens.lastOrNull()
                        // Which marks bind is the `line-break` rule of the text (#508).
                        val bindsBack = last is Token.Word && last.cells.isNotEmpty() &&
                            (isCloser(cp, run.lineBreak) || isOpener(last.cells.last().cp, last.lineBreak))
                        if (bindsBack) {
                            val lw = last as Token.Word
                            tokens[tokens.lastIndex] = Token.Word(lw.cells + cells, lw.width + width, lineBreak = run.lineBreak)
                        } else {
                            tokens.add(Token.Word(cells, width, lineBreak = run.lineBreak))
                        }
                    }
                    else -> {
                        val before = word.lastOrNull()
                        if (before != null && !run.keepAll && breaksAtDash(before.cp, cp, first = word.all { it.cp in HYPHENS || it.cp in EM_DASHES })) dashes.add(word.size)
                        for (c in cluster ?: listOf(cellFor(cp, level, src))) { word.add(c); wordW += c.width }
                        joined(run)
                        wordWraps = wordWraps || breaksLongWord(run)
                        // line-break: anywhere breaks a word wherever its line ends, as break-all does (#508).
                        wordBreaksAll = wordBreaksAll || run.breakAll || run.lineBreak == LineBreak.ANYWHERE
                        wordLineBreak = run.lineBreak
                    }
                }
            }
        }
        endWord()
        joinAnchors(tokens, asides)
        padBoxes(tokens, contentW, sides)
        if (pageStartOffset != null) {
            val source = runs.flatMap { codePointsOf(it.text).asList() }
            var offset = pageStartOffset
            while (offset > 0 && offset < source.size && tiedToPrevious(source[offset - 1], source[offset])) offset--
            // Insert the break outside the shaped word. A bookmark can point into
            // a hyphenated word, a ligature or a grapheme split across style runs.
            for ((i, token) in tokens.withIndex()) {
                if (token !is Token.Word) continue
                val first = token.cells.minOfOrNull { if (it.src < 0) Int.MAX_VALUE else it.src } ?: continue
                if (first == Int.MAX_VALUE) continue
                val end = token.cells.maxOf { it.src + (it.text?.let(::codePointCount) ?: 1) }
                if (offset < end) {
                    tokens.add(i, Token.PageStart(minOf(offset, first)))
                    break
                }
            }
        }
        return tokens
    }

    /**
     * The first and the last of [runs] that an inline element with sides has something on a line in (#1466).
     * White space at its start or end does not count, as it may go away with the end of a line.
     */
    private fun frameSides(runs: List<InlineRun>): Map<InlineFrame, IntRange> {
        if (runs.none { it.frame != null }) return emptyMap()
        val out = HashMap<InlineFrame, IntRange>()
        for ((r, run) in runs.withIndex()) {
            if (run.aside != null || run.hardBreak || !run.anchor && run.text.all { it.code < 0x80 && it.isWhitespace() }) continue
            var f = run.frame
            while (f != null) { out[f] = (out[f]?.first ?: r)..r; f = f.parent }
        }
        return out
    }

    /** What an [InlineBox] or an [InlineFrame] is as a box. */
    private fun boxOf(owner: Any): InlineBox = if (owner is InlineFrame) owner.box else owner as InlineBox

    /** The inline-block and the inline elements with sides that [c] is in, outermost first. */
    private fun ownersOf(c: Cell): List<Any> {
        if (c.frame == null) return if (c.box == null) emptyList() else listOf(c.box)
        val out = ArrayList<Any>()
        var f = c.frame
        var box = c.box
        while (f != null) {
            if (box != null && f.inside !== box) { out += box; box = null }
            out += f
            f = f.parent
        }
        if (box != null) out += box
        return out.asReversed()
    }

    /**
     * Gives each inline-block (#840) and each inline element its room (#1466): the margin, border and
     * padding of its start side before its first cell, and those of its end side after its last. The end of an inline-block
     * has what its text lacks of its `width` or `min-width` too. The words then measure what the boxes
     * take on the line. A percentage is of [containingWidth], the width of the block that holds the
     * line (CSS 2.1, 10.2 and 10.3.9). [sides] says which sides of an inline element are in [tokens].
     *
     * A space at the start or the end of the element is outside its sides, because it goes away at the
     * end of a line. The text and the box stand where they would with the space inside.
     */
    private fun padBoxes(tokens: MutableList<Token>, containingWidth: Double, sides: (InlineFrame, Boolean) -> Boolean) {
        class Reach(val first: Cell, var last: Cell)
        val reach = LinkedHashMap<Any, Reach>()
        val content = HashMap<InlineBox, Double>()
        var known: Cell? = null
        var owners = emptyList<Any>()
        for (t in tokens) {
            val cells = when (t) {
                is Token.Word -> t.cells
                is Token.Space -> listOf(t.cell)
                is Token.Break, is Token.PageStart -> emptyList()
            }
            for (c in cells) {
                if (c.box == null && c.frame == null) continue
                c.box?.let { content[it] = (content[it] ?: 0.0) + c.width + c.padBefore + c.padAfter }
                if (t is Token.Space) continue
                if (known == null || known.box !== c.box || known.frame !== c.frame) { owners = ownersOf(c); known = c }
                for (o in owners) reach.getOrPut(o) { Reach(c, c) }.last = c
            }
        }
        if (reach.isEmpty()) return
        val width = boxContainingWidth(containingWidth)
        // The width of an inline-block counts the sides of the elements in it, so they come first.
        for ((o, r) in reach.entries.sortedBy { it.key is InlineBox }) {
            val both = BoxSide.both(o, width) { s ->
                if (o !is InlineBox) 0.0 else content.getValue(o).let { maxOf(0.0, (s.widthPt ?: 0.0) - it, (s.minWidthPt ?: 0.0) - it) }
            }
            val start = both.first.takeUnless { o is InlineFrame && !(o.hasStart && sides(o, true)) }
            val end = both.second.takeUnless { o is InlineFrame && !(o.hasEnd && sides(o, false)) }
            if (start != null) { r.first.opens += start; r.first.padBefore += start.width }
            if (end != null) { r.last.closes += end; r.last.padAfter += end.width }
            if (o is InlineFrame && o.inside != null) content[o.inside] = (content[o.inside] ?: 0.0) + (start?.width ?: 0.0) + (end?.width ?: 0.0)
        }
        for (o in reach.values) { o.first.opens = outermostFirst(o.first, o.first.opens); o.last.closes = outermostFirst(o.last, o.last.closes) }
        for (i in tokens.indices) {
            val t = tokens[i]
            if (t is Token.Word && t.cells.any { it.box != null || it.frame != null }) {
                tokens[i] = Token.Word(t.cells, t.cells.sumOf { it.width + it.padBefore + it.padAfter }, t.breaks, t.overflowWrap, t.breakAll, t.lineBreak, t.language)
            }
        }
    }

    private fun outermostFirst(c: Cell, sides: List<BoxSide>): List<BoxSide> {
        if (sides.size < 2) return sides
        val owners = ownersOf(c)
        return sides.sortedBy { s -> owners.indexOfFirst { it === s.owner } }
    }

    /**
     * Moves the sides of the boxes on [line], whose cells are in the order that they stand in, to the
     * ends of their boxes there: the left side to the leftmost cell of the box and the right side to
     * the rightmost one. Only text that runs from right to left, or a box of that direction, has them elsewhere.
     */
    private fun turnSides(line: List<Cell>) {
        if (line.none { it.opens.isNotEmpty() || it.closes.isNotEmpty() }) return
        if (line.all { c -> c.level == 0 && c.opens.all { it.left } && c.closes.none { it.left } }) return
        val sides = ArrayList<BoxSide>()
        for (c in line) {
            c.padBefore -= c.opens.sumOf { it.width }
            c.padAfter -= c.closes.sumOf { it.width }
            sides += c.opens
            sides += c.closes
            c.opens = emptyList()
            c.closes = emptyList()
        }
        val owners = line.map(::ownersOf)
        for (s in sides) {
            fun holds(k: Int) = !(isGap(line[k].cp) && line[k].src < 0) && owners[k].any { it === s.owner }
            if (s.left) line[line.indices.first(::holds)].let { it.opens += s; it.padBefore += s.width }
            else line[line.indices.last(::holds)].let { it.closes += s; it.padAfter += s.width }
        }
        for (c in line) { c.opens = outermostFirst(c, c.opens); c.closes = outermostFirst(c, c.closes) }
    }

    /**
     * Runs a word through the GSUB table of its face (#211): the features HarfBuzz applies by
     * default for the script of the word, in its stages, with the joining forms of Arabic
     * across the whole word, and the forms that the font has for [language] (#1127). Cells of one
     * paint, link and ruby group shape together.
     */
    private fun shapeWord(cells: MutableList<Cell>, language: String?) {
        val face = cells.firstOrNull { !it.anchor }?.face ?: return
        if (cells.any { it.face !== face && !it.anchor }) return
        // A font without GSUB still has its syllables reordered, as HarfBuzz reorders them.
        val gsub = face.gsub ?: OpenTypeGsub.EMPTY
        val cps = IntArray(cells.size) { cells[it].cp }
        val script = TextShaper.script(cps, gsub)
        val forms = if (ArabicJoining.hasArabic(cps)) ArabicJoining.forms(cps) else null
        val optionalLigatures = cells.none { it.kernAfter1000 != 0 }
        val out = ArrayList<Cell>(cells.size)
        var changed = false
        var start = 0
        while (start < cells.size) {
            var end = start + 1
            while (end < cells.size && shapesWith(cells[start], cells[end])) end++
            val run = cells.subList(start, end)
            if (run.any { it.gid < 0 }) {
                out.addAll(run)
            } else {
                val runForms = forms?.copyOfRange(start, end)
                val glyphs = TextShaper.shape(
                    face, gsub, script, cps.copyOfRange(start, end), IntArray(run.size) { run[it].gid }, runForms, optionalLigatures,
                    BooleanArray(run.size) { run[it].level % 2 == 1 }, language,
                )
                if (rebuild(run, glyphs, face, out)) changed = true
            }
            start = end
        }
        if (changed) { cells.clear(); cells.addAll(out) }
    }

    /** Cells that GSUB may join: a ligature never spans a change of paint, link or ruby group. */
    private fun shapesWith(a: Cell, b: Cell): Boolean =
        !a.anchor && !b.anchor && samePaint(a, b) && a.frame === b.frame && a.href == b.href && a.speech === b.speech && a.ids === b.ids && a.rubyGroup == b.rubyGroup

    /**
     * Appends the cells of the shaped [glyphs] of [run] to [out]. A glyph that still stands for
     * its own character keeps its cell. Otherwise the first glyph of each cluster carries the
     * text of every character in the cluster, and the other glyphs of it carry none, so the
     * text of the page stays the text of the book (#314). True when the cells changed shape.
     */
    private fun rebuild(run: List<Cell>, glyphs: List<GsubGlyph>, face: EmbeddedFace, out: MutableList<Cell>): Boolean {
        if (glyphs.size == run.size && glyphs.indices.all { glyphs[it].cluster == it }) {
            for ((k, g) in glyphs.withIndex()) {
                val c = run[k]
                if (g.shaperData and TextShaper.INVISIBLE != 0) {
                    c.gid = g.gid; c.invisible = true; c.width = 0.0
                } else if (g.gid != c.gid) {
                    c.gid = g.gid
                    c.width = (penAdvance1000(face, g.gid, c.cp, c.orientation) + c.kernAfter1000) * c.fontSize / 1000.0
                }
                out.add(c)
            }
            return false
        }
        for ((j, g) in glyphs.withIndex()) {
            val first = j == 0 || glyphs[j - 1].cluster != g.cluster
            var next = run.size
            for (k in j + 1 until glyphs.size) if (glyphs[k].cluster > g.cluster) { next = glyphs[k].cluster; break }
            val base = run[g.cluster]
            val text = if (first) (g.cluster until next).joinToString("") { k -> run[k].text ?: CharText.of(run[k].cp) } else ""
            // Letter-spacing rides on the first glyph of the cluster, as it did on its character.
            val spacing = if (first) base.kernAfter1000 else 0
            out.add(
                likeCell(base, g.gid, spacing).also {
                    it.src = base.src
                    it.ligComponents = g.components; it.ligComponent = g.component; it.text = text
                    if (g.components > 1 && first && next - g.cluster > 1) it.parts = run.subList(g.cluster, next).toList()
                    if (g.shaperData and TextShaper.INVISIBLE != 0) { it.invisible = true; it.width = 0.0 }
                },
            )
        }
        return true
    }

    /** A cell of glyph [gid] for the character of [base], in its paint, with [spacing] after it. */
    private fun likeCell(base: Cell, gid: Int, spacing: Int): Cell {
        val face = base.face
        val pen = if (face != null) penAdvance1000(face, gid, base.cp, base.orientation) else 0
        return Cell(
            base.cp, (pen + spacing) * base.fontSize / 1000.0, base.fontSize,
            base.spec, base.color, base.shift, base.underline, face, gid, kernAfter1000 = spacing,
            rubyGroup = base.rubyGroup, rubyText = base.rubyText, rubyShown = base.rubyShown, href = base.href, speech = base.speech, ids = base.ids,
            element = base.element,
            lineThrough = base.lineThrough, overline = base.overline, emphasis = base.emphasis, backgroundColor = base.backgroundColor, visible = base.visible, span = base.span, box = base.box, frame = base.frame, level = base.level,
            orientation = base.orientation,
        )
    }

    private data class PlanKey(val face: EmbeddedFace, val script: String, val language: String?, val vertical: Boolean)
    private val positioningPlans = HashMap<PlanKey, OpenTypePositioning.Plan>()

    /**
     * Places the glyphs of a word by the GPOS or `kern` table of their faces, as
     * [OpenTypePositioning] computes it for each run of one face and direction: pair kerning, marks
     * on their letters, and single, cursive and contextual positioning (#877). The offsets of a
     * glyph count from the pen, and what its advance gains or loses goes into its drawn and its
     * wrap width alike. Letters that stand upright in a column keep an em each, so only their marks move.
     */
    private fun positionWord(cells: List<Cell>, language: String?) {
        var start = 0
        while (start < cells.size) {
            val first = cells[start]
            val face = first.face
            val rtl = first.level % 2 == 1
            var end = start + 1
            while (end < cells.size && cells[end].face === face && cells[end].gid >= 0 && (cells[end].level % 2 == 1) == rtl) end++
            val run = cells.subList(start, end)
            start = end
            if (face == null || first.gid < 0) continue
            val gsub = face.gsub ?: OpenTypeGsub.EMPTY
            val script = TextShaper.script(IntArray(run.size) { run[it].cp }, gsub)
                .takeIf { it != "DFLT" || run.size == cells.size } ?: TextShaper.script(IntArray(cells.size) { cells[it].cp }, gsub)
            val vertical = run.any { upright(it.cp, it.orientation) }
            val plan = positioningPlans.getOrPut(PlanKey(face, script, language, vertical)) { face.positioning.plan(script, language, vertical) }
            val glyphs = run.map { c ->
                OpenTypePositioning.Glyph(
                    c.gid, if (c.invisible) 0 else face.advanceRaw(c.gid), isMark = c.ligComponents == 1 && TextShaper.isMark(c.cp),
                    components = c.ligComponents, component = c.ligComponent, ignorable = c.invisible,
                )
            }
            val marks = if (vertical) OpenTypePositioning.MarkAdvance.KEPT else TextShaper.markAdvance(script, gsub)
            val placement = face.positioning.position(glyphs, rtl, plan, marks)
            for ((k, c) in run.withIndex()) {
                c.glyphXOffset = placement.xOffset[k] + face.slantAt(placement.yOffset[k].toDouble())
                c.glyphYOffset = placement.yOffset[k].toDouble()
                if (c.invisible || placement.xAdvance[k] == glyphs[k].advance) continue
                val gained = face.to1000(placement.xAdvance[k]) - face.advance1000(c.gid)
                // Accumulate: the cell may already carry letter-spacing.
                c.kernAfter1000 += gained
                c.width += gained * c.fontSize / 1000.0
            }
        }
    }

    /**
     * [availAt] (when given) supplies each line's available width by line
     * index, the float-exclusion path. Null keeps the single-width fast
     * path, byte-identical to the pre-float behaviour.
     */
    private fun wrap(
        after: List<Token>,
        avail: Double,
        preserve: Boolean,
        availAt: ((Int) -> Double)? = null,
        /** `text-indent` of the block's first line; that line's budget shrinks to match. */
        firstLineIndent: Double = 0.0,
        /** Receives how each line ends, one entry per line, for copied text (#438). */
        ends: MutableList<KiteLineEnd>? = null,
        readerStarts: MutableMap<Int, Int>? = null,
        /** Receives the `clear` of the break before a line, by the line's index (#1176). */
        clears: MutableMap<Int, CssClear>? = null,
        /** Told, before a word starts a line, the line's index and the least width the line has to have for it. */
        startLine: ((Int, Double) -> Unit)? = null,
        /** The floats and the absolute boxes in the text, in its order. */
        asides: List<Aside> = emptyList(),
        /** Told, when a line comes to one of them, the line's index and the width of the text before the box on it. */
        drop: (Aside, Int, Double) -> Unit = { _, _, _ -> },
        /** Told the index and the cells of each line that is full. */
        endLine: (Int, List<Cell>) -> Unit = { _, _ -> },
        /** The same tokens as [after] in the style of the first line, whose text comes from them, or null (#1188). */
        firstLine: List<Token>? = null,
    ): List<List<Cell>> {
        val lines = ArrayList<List<Cell>>()
        var line = ArrayList<Cell>()
        var lineW = 0.0
        var pendingSpaces = ArrayList<Cell>()
        // The elements that go on after the text on the line and have both of their sides on each line (#1469),
        // and those of them whose start side the line still needs.
        val sided = after.any { t -> t is Token.Word && t.cells.any { c -> c.opens.any { it.box.style.sidesOnEachLine } } }
        val going = LinkedHashSet<Any>()
        var toOpen = emptyList<Any>()
        fun open(c: Cell) {
            for (o in toOpen) BoxSide.both(o, boxContainingWidth(avail)).first.let { c.opens += it; c.padBefore += it.width }
            if (toOpen.isNotEmpty()) c.opens = outermostFirst(c, c.opens)
            toOpen = emptyList()
        }
        fun closeSides() {
            if (!sided || line.isEmpty()) return
            for (c in line) {
                for (o in c.opens) if (o.box.style.sidesOnEachLine) going += o.owner
                for (o in c.closes) going -= o.owner
            }
            val last = line.last()
            for (o in going) BoxSide.both(o, boxContainingWidth(avail)).second.let { last.closes += it; last.padAfter += it.width }
            last.closes = outermostFirst(last, last.closes)
            toOpen = going.toList()
        }
        fun commit(end: KiteLineEnd) {
            // The space at the end of a line goes away before an element without text too.
            if (!preserve && line.lastOrNull()?.anchor == true) {
                val at = line.indexOfLast { !it.anchor }
                if (at >= 0 && isGap(line[at].cp) && line[at].src < 0) line.removeAt(at)
            }
            closeSides()
            endLine(lines.size, line)
            lines.add(line); ends?.add(end)
            line = ArrayList(); lineW = 0.0; pendingSpaces = ArrayList()
        }
        // Placement shifts the first line by the indent, so the budget must
        // shrink by the same amount or the packed line overflows the content
        // edge by up to the indent width (issue #6). Composes with float
        // insets because it subtracts AFTER availAt.
        fun lineAvail(): Double {
            val base = availAt?.invoke(lines.size) ?: avail
            return if (lines.isEmpty()) (base - firstLineIndent).coerceAtLeast(1.0) else base
        }
        var nextAside = 0
        fun textWidth(): Double = lineW - line.asReversed().takeWhile { isGap(it.cp) }.sumOf { it.width }
        // Gives the floats before the token [t] their places beside the text that the line has.
        fun dropBefore(t: Int) {
            while (nextAside < asides.size && asides[nextAside].token <= t) drop(asides[nextAside++], lines.size, textWidth())
        }
        // Gives the next float its place when it stands before or in [cells], which the line would take
        // next after [leading] points of space. The float may leave them too little room, so they are tried again.
        fun dropsIn(t: Int, cells: List<Cell>, leading: Double): Boolean {
            val a = asides.getOrNull(nextAside) ?: return false
            val last = cells.maxOf { it.src }
            if (if (last < 0) a.token > t else a.at > last) return false
            nextAside++
            val before = cells.sumOf { if (it.src in 0 until a.at) it.width + it.padBefore + it.padAfter else 0.0 }
            drop(a, lines.size, if (before > 0.0) lineW + leading + before else textWidth())
            return true
        }
        // A break has no text, and what comes after it waits for its line (#1465).
        while (nextAside < asides.size && asides[nextAside].let { it.at == 0 && it.token == 0 }) drop(asides[nextAside++], 0, 0.0)
        for ((t, plain) in after.withIndex()) when (val tok = if (firstLine != null && lines.isEmpty()) firstLine[t] else plain) {
            is Token.Break -> {
                dropBefore(t)
                commit(KiteLineEnd.HARD)
                if (tok.clear != CssClear.NONE) clears?.set(lines.size, tok.clear)
            }
            is Token.PageStart -> {
                dropBefore(t)
                if (line.isNotEmpty()) {
                    commit(if (pendingSpaces.isNotEmpty() || isGap(line.last().cp)) KiteLineEnd.SPACE else KiteLineEnd.NONE)
                }
                readerStarts?.set(lines.size, tok.offset)
            }
            is Token.Space -> { dropBefore(t); when {
                preserve -> {
                    open(tok.cell)
                    if (tok.tab > 0.0) {
                        // What the line holds for the end of an element is no text before the tab.
                        val lineW = lineW + tok.cell.padBefore - line.sumOf { it.held }
                        // The next stop at least half a space on, as CSS Text 3, 4.2 asks.
                        val half = tok.cell.width / 2
                        var to = (kotlin.math.floor(lineW / tok.tab) + 1) * tok.tab
                        if (to - lineW < half) to += tok.tab
                        tok.cell.width = to - lineW
                    }
                    line.add(tok.cell); lineW += tok.cell.room
                }
                line.isNotEmpty() -> pendingSpaces.add(tok.cell)
            } }
            is Token.Word -> {
                var cells: List<Cell> = tok.cells
                var points: List<BreakPoint> = tok.breaks
                // What of the word is not on the first line, which has ended with [head] of it, is the text of the other lines.
                fun continueAfter(head: List<Cell>) {
                    if (tok === plain || lines.size != 1 || plain !is Token.Word) return
                    val chars = head.sumOf(::charsOf)
                    val at = if (chars == 0) null else breakPoint(plain.cells, chars, false, plain.breaks.firstOrNull()?.language)
                    cells = plain.cells; points = plain.breaks
                    if (at == null) return
                    val (before, rest) = splitAt(plain.cells, at)
                    cells = rest; points = pointsAfter(plain.breaks, plain.cells, before, rest)
                }
                val spaces = pendingSpaces
                var space = spaces.sumOf { it.width }
                pendingSpaces = ArrayList()
                while (true) {
                    open(cells.first())
                    val leading = if (line.isNotEmpty()) space else 0.0
                    // Spaces at the end of the word may hang past the end of the line (#577).
                    val hang = cells.asReversed().takeWhile { isGap(it.cp) }.sumOf { it.width }
                    val whole = line.isEmpty() && points.isEmpty() && !tok.overflowWrap && !tok.breakAll
                    // What is left of a word of many lines is not added up to its end for each of them.
                    fun width(): Double {
                        val enough = if (whole || cells.size < LONG_WORD) Double.POSITIVE_INFINITY else lineAvail() - lineW - leading + hang + 1.0
                        var sum = 0.0
                        for (c in cells) { sum += c.room; if (sum > enough) break }
                        return sum
                    }
                    var w = width()
                    if (startLine != null && line.isEmpty() && w > hang) {
                        val part = if (tok.breakAll) cells.subList(0, 1) else points.firstOrNull()?.let { splitAt(cells, it).first }
                        startLine(lines.size, if (part == null) w - hang else widthOf(part))
                        // The line may be a wider one now.
                        w = width()
                    }
                    // An element without text ends the line that it follows, and its sides hang out of it when they do not fit.
                    val fits = lineW + leading + w - hang <= lineAvail() + FIT_SLACK || cells.all { it.hangs } && line.isNotEmpty()
                    if (fits || whole) {
                        if (dropsIn(t, cells, leading)) continue
                        if (line.isNotEmpty() && space > 0.0) { line.addAll(spaces); lineW += space }
                        line.addAll(cells); lineW += w
                        break
                    }
                    // break-all: as many letters as fit the rest of the line, or, on a line of its own,
                    // one letter at least; a closing mark stays with the letter before it (#508).
                    if (tok.breakAll) {
                        val cut = breakAnywhere(cells, lineAvail() - lineW - leading, line.isEmpty(), tok.language) { a, b -> heldTogether(a, b, tok.lineBreak) }
                        if (cut != null) {
                            val (prefix, rest) = cut
                            if (dropsIn(t, prefix, leading)) continue
                            if (line.isNotEmpty() && space > 0.0) { line.addAll(spaces); lineW += space }
                            line.addAll(prefix); lineW += widthOf(prefix)
                            commit(KiteLineEnd.NONE)
                            points = pointsAfter(points, cells, prefix, rest)
                            cells = rest
                            continueAfter(prefix)
                            space = 0.0
                            continue
                        }
                    }
                    // The last break point whose part, with its hyphen, still fits the current line.
                    var split: BreakPoint? = null
                    val budget = lineAvail() - lineW - leading
                    for (p in points) {
                        val head = splitAt(cells, p).first
                        val before = widthOf(head)
                        if (before > budget + FIT_SLACK) break
                        if (!p.hyphen || before + hyphenWidth(head.last()) <= budget + FIT_SLACK) split = p
                    }
                    // overflow-wrap: a word that cannot fit a line of its own breaks after as many
                    // characters as fit, one at least, with no hyphen (#574).
                    val cut = if (split == null && line.isEmpty() && tok.overflowWrap) breakAnywhere(cells, lineAvail(), true, tok.language) else null
                    // A part that no line holds overflows alone.
                    if (split == null && cut == null && line.isEmpty()) split = points.firstOrNull()
                    if (split != null) {
                        if (dropsIn(t, splitAt(cells, split).first, leading)) continue
                        if (line.isNotEmpty() && space > 0.0) { line.addAll(spaces); lineW += space }
                        val (prefix, rest) = splitAt(cells, split)
                        line.addAll(prefix); lineW += widthOf(prefix)
                        if (split.hyphen) { val hyphen = hyphenCell(prefix.last()); line.add(hyphen); lineW += hyphen.width }
                        commit(if (split.hyphen) KiteLineEnd.HYPHEN else KiteLineEnd.NONE)
                        points = pointsAfter(points, cells, prefix, rest)
                        cells = rest
                        continueAfter(prefix)
                        space = 0.0
                    } else if (line.isEmpty()) {
                        if (dropsIn(t, cut?.first ?: cells, leading)) continue
                        if (cut == null) {
                            line.addAll(cells); lineW += widthOf(cells) // unsplittable + nothing before: overflow rather than loop
                            break
                        }
                        val (prefix, rest) = cut
                        line.addAll(prefix); lineW += widthOf(prefix)
                        commit(KiteLineEnd.NONE)
                        points = pointsAfter(points, cells, prefix, rest)
                        cells = rest
                        continueAfter(prefix)
                        space = 0.0
                    } else {
                        // The spaces before the word, dropped here or kept on the line, are the break.
                        val atSpace = spaces.isNotEmpty() || isGap(line.last().cp)
                        commit(if (atSpace) KiteLineEnd.SPACE else KiteLineEnd.NONE); space = 0.0 // retry on a fresh line
                        continueAfter(emptyList())
                    }
                }
            }
        }
        dropBefore(after.size)
        if (line.isNotEmpty() || lines.isEmpty()) commit(KiteLineEnd.HARD)
        return lines
    }

    /**
     * The hyphenation points of [word], as cell indices: those of the letters between its leading
     * and trailing punctuation, so that `Krankenhaus,` and `«Bonjour»` hyphenate (#618). A letter
     * here is also a combining mark, such as an Indic vowel sign (#617), and an apostrophe or a
     * joiner may stand between two. Points index chars, so a word outside the BMP is not hyphenated.
     */
    private fun hyphenPoints(word: List<Cell>, hyphenator: Hyphenator): List<Int> {
        if (word.any { it.cp >= 0x10000 }) return emptyList()
        var from = 0
        var to = word.size
        while (from < to && !isWordLetter(word[from].cp)) from++
        while (to > from && !isWordLetter(word[to - 1].cp)) to--
        if (to - from < 5) return emptyList()
        for (i in from until to) {
            if (!isWordLetter(word[i].cp) && word[i].cp !in WORD_JOINERS) return emptyList()
        }
        val text = buildString { for (i in from until to) append(word[i].cp.toChar()) }
        return hyphenator.hyphenate(text).map { it + from }
    }

    private fun isWordLetter(cp: Int): Boolean {
        val c = cp.toChar()
        return c.isLetter() || when (c.category) {
            CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
            else -> false
        }
    }

    private fun hyphenWidth(c: Cell): Double = c.face?.let { it.advance1000(it.gidFor('-'.code)) * c.fontSize / 1000.0 }
        ?: FontMetrics.advancePt('-'.code, c.fontSize, c.spec.bold, c.spec.italic, genericOf(c.spec))

    private fun hyphenCell(c: Cell): Cell {
        val face = c.face
        return Cell(
            '-'.code, hyphenWidth(c), c.fontSize, c.spec, c.color, c.shift, c.underline, face, face?.gidFor('-'.code) ?: -1,
            href = c.href, speech = c.speech, ids = c.ids, element = c.element,
            lineThrough = c.lineThrough, overline = c.overline, emphasis = c.emphasis, backgroundColor = c.backgroundColor, visible = c.visible, span = c.span, box = c.box, frame = c.frame, level = c.level, orientation = c.orientation,
        )
    }

    private fun genericOf(spec: FontSpec): GenericFont = when (spec.family) {
        KiteFontFamily.Monospace -> GenericFont.MONO
        KiteFontFamily.SansSerif -> GenericFont.SANS
        else -> GenericFont.SERIF
    }

    /** The width an inline-block's percentages are of: 0 while the layout measures at an unbounded width (#840). */
    private fun boxContainingWidth(contentW: Double): Double = if (contentW.isFinite() && contentW < FLEX_UNBOUNDED) contentW else 0.0

    /**
     * An inline-block on a line, measured from its baseline (#840): its border box reaches [above]
     * over that baseline and [below] under it, and its margins lie beyond. [raise] is how far the
     * layout lifts that baseline over the line's to honour the `vertical-align` of [style].
     * [marginLeft] is where the border box starts in the margin box of a block one.
     */
    private class BoxMetrics(
        val style: ComputedStyle,
        val above: Double, val below: Double, val marginTop: Double, val marginBottom: Double,
        val marginLeft: Double = 0.0,
        val marginRight: Double = 0.0,
        /** The font size of the element around the box, whose letters `middle`, `text-top` and `text-bottom` name; null for the block's. */
        val parentFontSize: Double? = null,
        /** True for a picture, which has no baseline of its own. */
        val picture: Boolean = false,
    ) {
        /** The margin box over the box's baseline, and under it. */
        val up: Double get() = above + marginTop
        val down: Double get() = below + marginBottom
        var raise: Double = 0.0
        /** How far the inline elements around the box raise it already. */
        var lift: Double = 0.0
    }

    /** How far some text reaches over its baseline and under it. */
    private class Extent(val above: Double, val below: Double)

    /** The inline box of an element of [s]: its line height around the ascent [a] and the descent [d] of its text (CSS 2.1, 10.8.1). */
    private fun extentOf(s: ComputedStyle, a: Double = ascentOf(s), d: Double = descentOf(s), fontSize: Double = s.fontSizePt): Extent {
        val lineHeight = (s.lineHeightPt ?: (fontSize * NORMAL_LINE_HEIGHT)) * lineHeightScale
        val above = (lineHeight - (a + d)) / 2 + a
        return Extent(above, lineHeight - above)
    }

    private fun faceOf(s: ComputedStyle): EmbeddedFace? = s.fontFamilyNames.firstNotNullOfOrNull { fonts.match(it, s.fontWeight, s.italic) }
    private fun ascentOf(s: ComputedStyle): Double = (faceOf(s)?.ascentEm ?: DEFAULT_ASCENT) * s.fontSizePt
    private fun descentOf(s: ComputedStyle): Double = (faceOf(s)?.descentEm ?: DEFAULT_DESCENT) * s.fontSizePt

    /**
     * The room the text among [cells] takes in a line of a block, or of an inline-block, of [strut]
     * (CSS 2.1, 10.8; #1213): the box of [strut], which is there without text too, and the box of
     * each inline element. An element that is no larger than the strut and stands on the baseline
     * adds nothing, and a `sub` or a `sup` counts as if it stood there, so a note number leaves the
     * pitch of the lines as it is.
     */
    private fun textExtent(cells: List<Cell>, strut: ComputedStyle): Extent {
        val text = cells.filter { it.fontSize > 0.0 && it.picture == null && it.math == null && it.block == null }
        fun extent(s: ComputedStyle, own: List<Cell>): Extent = if (own.isEmpty()) extentOf(s) else extentOf(
            s, own.maxOf { (it.face?.ascentEm ?: DEFAULT_ASCENT) * it.fontSize }, own.maxOf { (it.face?.descentEm ?: DEFAULT_DESCENT) * it.fontSize },
            maxOf(s.fontSizePt, own.maxOf { it.fontSize }),
        )
        val bySpan = text.groupBy { it.span }
        val root = extent(strut, bySpan[null].orEmpty())
        var above = root.above
        var below = root.below
        for ((span, own) in bySpan) {
            if (span == null || hungSpan(span) != null) continue
            val e = extent(span.style, own)
            val raise = raiseOf(span, strut, forHeight = true)
            if (raise == 0.0 && span.style.fontSizePt <= strut.fontSizePt && e.above + e.below <= root.above + root.below + FLEX_EPSILON) continue
            above = maxOf(above, e.above + raise)
            below = maxOf(below, e.below - raise)
        }
        return Extent(above, below)
    }

    /** [textExtent], with the leading of a vertical column half on each side of the em box of its glyphs, which stand on its middle. */
    private fun lineExtent(cells: List<Cell>, strut: ComputedStyle): Extent {
        val text = textExtent(cells, strut)
        if (!vertical) return text
        val size = cells.maxOfOrNull { it.fontSize }?.takeIf { it > 0.0 } ?: strut.fontSizePt
        val above = (text.above + text.below) / 2 + UPRIGHT_CENTER * size
        return Extent(above, text.above + text.below - above)
    }

    /**
     * How far the elements around the text of [span] raise it over the baseline of the block or
     * the inline-block of [root] (CSS 2.1, 10.8.1; #1204). `top` and `bottom` wait for the height
     * of the line. With [forHeight], a `sub` or a `sup` counts as on the baseline.
     */
    private fun raiseOf(span: InlineSpan?, root: ComputedStyle, forHeight: Boolean = false): Double {
        var raise = 0.0
        var at = span
        while (at != null) {
            val s = at.style
            val outer = at.parent?.style ?: root
            raise += when (s.verticalAlign) {
                CssVAlign.BASELINE, CssVAlign.TOP, CssVAlign.BOTTOM -> 0.0
                CssVAlign.SUPER, CssVAlign.SUB -> if (forHeight) 0.0 else scriptRaise(s)
                CssVAlign.LENGTH -> s.raisePt
                CssVAlign.MIDDLE -> extentOf(s).let { outer.fontSizePt * X_HEIGHT / 2 - (it.above - it.below) / 2 }
                CssVAlign.TEXT_TOP -> ascentOf(outer) - extentOf(s).above
                CssVAlign.TEXT_BOTTOM -> extentOf(s).below - descentOf(outer)
            }
            at = at.parent
        }
        return raise
    }

    private fun scriptRaise(s: ComputedStyle): Double = if (s.verticalAlign == CssVAlign.SUPER) s.fontSizePt * 0.33 else -s.fontSizePt * 0.16

    /** The same for the margin box of [m], an inline-block or a picture, in a block of [root]; not for `top` and `bottom`. */
    private fun raiseIn(m: BoxMetrics, root: ComputedStyle): Double {
        val parentSize = m.parentFontSize ?: root.fontSizePt
        // The baseline of a vertical column is its middle, where the middle of a picture stands (CSS Writing Modes 4, 4.2 and 4.3).
        // In a horizontal line the under edge of its margin box stands on the baseline (CSS 2.1, 10.8.1; #1467).
        val own = if (!m.picture) 0.0 else if (vertical) UPRIGHT_CENTER * parentSize - (m.up - m.down) / 2 else m.down
        return when (m.style.verticalAlign) {
            CssVAlign.BASELINE -> own
            CssVAlign.TOP, CssVAlign.BOTTOM -> 0.0
            CssVAlign.SUPER, CssVAlign.SUB -> own + scriptRaise(m.style)
            CssVAlign.LENGTH -> own + m.style.raisePt
            // The box's midpoint on the parent's baseline plus half its x-height, taken as half an em.
            CssVAlign.MIDDLE -> parentSize * X_HEIGHT / 2 - (m.up - m.down) / 2
            CssVAlign.TEXT_TOP -> (faceOf(root)?.ascentEm ?: DEFAULT_ASCENT) * parentSize - m.up
            CssVAlign.TEXT_BOTTOM -> m.down - (faceOf(root)?.descentEm ?: DEFAULT_DESCENT) * parentSize
        }
    }

    /** The outermost element around the text of [span] that hangs from the top or the bottom of its line, or null. */
    private fun hungSpan(span: InlineSpan?): InlineSpan? {
        var out: InlineSpan? = null
        var at = span
        while (at != null) {
            if (at.style.verticalAlign == CssVAlign.TOP || at.style.verticalAlign == CssVAlign.BOTTOM) out = at
            at = at.parent
        }
        return out
    }

    /**
     * How far the relatively positioned elements around the text of [span] move it along the line
     * and over its baseline, in a block [contentW] wide (CSS 2.1, 9.4.3; #1204). The room it takes stays.
     */
    private fun offsetOf(span: InlineSpan?, contentW: Double): Pair<Double, Double> {
        var dx = 0.0
        var up = 0.0
        var at = span
        while (at != null) {
            if (at.style.position == CssPosition.RELATIVE) offsetOf(at.style, contentW).let { (x, y) -> dx += x; up += y }
            at = at.parent
        }
        return dx to up
    }

    private fun offsetOf(style: ComputedStyle, contentW: Double): Pair<Double, Double> {
        val (dx, dy) = relativeOffset(style.placedIn(boxContainingWidth(contentW), null))
        return dx to if (style.flow == WritingMode.VERTICAL_LR) dy else -dy
    }

    private fun movedBy(span: InlineSpan?): InlineSpan? {
        var at = span
        while (at != null && at.style.position != CssPosition.RELATIVE) at = at.parent
        return at
    }

    /**
     * The metrics of each inline-block among [cells] (CSS 2.1, 10.6.6, 10.8 and 10.8.1; #840), by
     * its [InlineBox], or by its [BlockBox] for one that holds blocks, which [blockCell] measured.
     * The content of an [InlineBox] is one line box, as its text does not wrap: the line-height of
     * its text with the half-leading around its ascent and descent, as [layoutInline] sets a line,
     * grown by an image that stands on its baseline. A `height` sets the content box below the
     * line's top instead, and a `min-height` keeps it from being shorter. The box's baseline is that
     * line's, and its padding and border go around the content box.
     */
    private fun boxMetrics(cells: List<Cell>, contentW: Double): Map<Any, BoxMetrics> {
        val byBox = LinkedHashMap<InlineBox, ArrayList<Cell>>()
        val out = LinkedHashMap<Any, BoxMetrics>()
        for (c in cells) {
            c.box?.let { byBox.getOrPut(it) { ArrayList() }.add(c) }
            val block = c.block
            if (block != null) c.atom?.let { out[block] = it }
            if (c.picture != null && c.box == null) c.atom?.let { out[c.picture] = it }
        }
        for ((b, own) in byBox) {
            val s = heightBase.resolve(b.style, boxContainingWidth(contentW))
            val text = lineExtent(own, s)
            // The lines of vertical-lr have their over side at their end, so a size over that of the text goes there.
            val turned = s.flow == WritingMode.VERTICAL_LR
            var above = text.above
            var below = text.below
            // A picture in the box, placed by its own vertical-align; top and bottom stand on the baseline there.
            for (m in own.mapNotNull { if (it.picture != null) it.atom else null }) {
                m.raise = m.lift + raiseIn(m, s)
                above = maxOf(above, m.up + m.raise)
                below = maxOf(below, m.down - m.raise)
            }
            fun resize(to: Double) { if (turned) above = to - below else below = to - above }
            s.heightPt?.let(::resize)
            s.minHeightPt?.let { if (above + below < it) resize(it) }
            val start = s.paddingTopPt + s.borderTop.effective
            val end = s.paddingBottomPt + s.borderBottom.effective
            out[b] = if (turned) BoxMetrics(b.style, above + end, below + start, s.marginBottomPt, s.marginTopPt)
            else BoxMetrics(b.style, above + start, below + end, s.marginTopPt, s.marginBottomPt)
        }
        return out
    }

    /**
     * An inline-block that holds blocks, as one cell of its line (#840). It establishes a block
     * formatting context (CSS 2.1, 9.2.4), which lays out here at the origin, apart from the floats
     * around the line, as wide as its `width`, else shrink-to-fit in the line's width (10.3.9 and
     * 10.3.5), and as tall as its content (10.6.6). Its baseline is the baseline of its last line box
     * in normal flow, or its bottom margin edge when it has none or clips its overflow (10.8.1).
     * The line moves the laid-out box to where the cell lands.
     */
    private fun blockCell(block: BlockBox, inline: InlineRun, contentW: Double, level: Int, src: Int): Cell {
        val s = heightBase.resolve(block.style, boxContainingWidth(contentW))
        val margins = s.marginLeftPt + s.marginRightPt
        val atom = atomOf(block, contentW)
        return Cell(
            0xFFFC, block.borderBoxWidth + margins, inline.fontSizePt, fontSpec(inline.family, inline.bold, inline.italic), inline.ink, 0.0, null,
            href = inline.href, element = inline.element, frame = inline.frame, block = block, atom = atom, level = level, src = src,
        )
    }

    /**
     * Lays the inline-blocks of [runs] that hold blocks out before the lines that take them. Nested ones would
     * otherwise put the large frames of the line layout on the stack once for each level (#450).
     */
    private fun layoutAtoms(runs: List<InlineRun>, contentW: Double) {
        for (run in runs) if (run.block != null) atomOf(run.block, contentW)
    }

    /** The metrics of [block], laid out for a line [contentW] wide, once for each text block that holds it. */
    private fun atomOf(block: BlockBox, contentW: Double): BoxMetrics {
        laidCells[block]?.let { (width, atom) -> if (width == contentW) return atom }
        val cw = boxContainingWidth(contentW)
        val s = heightBase.resolve(block.style, cw)
        val insets = s.borderLeft.effective + s.paddingLeftPt + s.paddingRightPt + s.borderRight.effective
        val margins = s.marginLeftPt + s.marginRightPt
        var width = s.widthPt ?: (
            minOf(maxOf(minContentWidth(block, cw) - insets, contentW - insets - margins), maxContentWidth(block, cw) - insets) + SHRINK_SLACK
        )
        s.maxWidthPt?.let { if (width > it) width = it }
        s.minWidthPt?.let { if (width < it) width = it }
        layoutBlock(block, s.marginLeftPt, cw, 0.0, forcedWidth = insets + width.coerceAtLeast(0.0))
        // From the box's own over side to the baseline. The lines of vertical-lr have their over side at their end.
        val turned = s.flow == WritingMode.VERTICAL_LR
        val over = if (turned) s.marginBottomPt else s.marginTopPt
        val under = if (turned) s.marginTopPt else s.marginBottomPt
        val baseline = if (s.clipsOverflow) null else lastBaseline(block)?.let { if (turned) block.bottom - it else it - block.y }
        return BoxMetrics(
            block.style,
            above = baseline ?: (block.borderBoxHeight + under),
            below = if (baseline != null) block.borderBoxHeight - baseline else -under,
            marginTop = over, marginBottom = under, marginLeft = s.marginLeftPt,
        ).also { laidCells[block] = contentW to it }
    }

    /** The document y of the baseline of the last line box in normal flow under [b], or null when it has none (CSS 2.1, 10.8.1). */
    private fun lastBaseline(b: LayoutBox): Double? = when (b) {
        is TextBlockBox -> b.lines.lastOrNull { it.runs.isNotEmpty() || it.images.isNotEmpty() || it.blocks.isNotEmpty() || it.maths.isNotEmpty() }
            ?.let { if (b.style.flow == WritingMode.VERTICAL_LR) it.yTop + it.height - it.ascent else it.yTop + it.ascent }
        is BlockBox -> b.children.asReversed().firstNotNullOfOrNull { c ->
            val inFlow = c is TextBlockBox || c.style.cssFloat == CssFloat.NONE &&
                c.style.position != CssPosition.ABSOLUTE && c.style.position != CssPosition.FIXED
            if (inFlow) lastBaseline(c) else null
        }
        else -> null
    }

    /**
     * The box of each inline-block (#840) and of each inline element that has one (#1466) on the
     * line, the outer ones first, before the text in [out], so that they paint behind it: from its first cell to its last,
     * without its margins, each cell placed as [placeRuns] places it.
     */
    private fun boxRuns(
        cells: List<Cell>, xStart: Double, extraPerSpace: Double, containingWidth: Double, boxes: Map<Any, BoxMetrics>, blockStyle: ComputedStyle,
        out: MutableList<PlacedRun>,
    ) {
        if (cells.none { it.box != null || it.frame != null }) return
        class Reach(val owner: Any, val depth: Int, val start: Double) {
            var left = start
            var right = start
            /** The room from the box to the text after it, once its right side has come. Its spaces come after that, see [padBoxes]. */
            var outside = 0.0
            var hasLeft = false
            var hasRight = false
            /** A cell of the element's own text, else any in it. */
            var cell: Cell? = null
        }
        // Text of two directions can divide the box of an element, so that other text stands in it.
        val open = LinkedHashMap<Any, Reach>()
        val met = ArrayList<Reach>()
        var x = xStart
        for (c in cells) {
            val end = x + c.padBefore + c.width + c.padAfter + if (isWordSeparator(c.cp)) extraPerSpace else 0.0
            val owners = ownersOf(c)
            if (open.isNotEmpty()) open.keys.retainAll { o -> owners.any { it === o } }
            for ((depth, o) in owners.withIndex()) {
                val r = open.getOrPut(o) { Reach(o, depth, x).also(met::add) }
                // The sides of the boxes around this one stand outside it.
                fun edge(sides: List<BoxSide>): Double {
                    var room = 0.0
                    for (s in sides) if (s.owner === o) return room + s.margin else room += s.width
                    return room
                }
                if (r.right == r.left && !r.hasLeft) r.left = x + if (c.opens.any { s -> owners.indexOfFirst { it === s.owner } <= depth }) edge(outer(c.opens, owners, depth)) else 0.0
                if (c.opens.any { it.owner === o }) {
                    r.hasLeft = true
                    // The spaces that begin the element came before its side.
                    r.left = r.start + edge(outer(c.opens, owners, depth))
                }
                if (c.closes.isNotEmpty()) r.outside = edge(outer(c.closes, owners, depth)) else if (!isGap(c.cp)) r.outside = 0.0
                r.right = end - r.outside
                if (c.closes.any { it.owner === o }) r.hasRight = true
                if (r.cell == null || o is InlineFrame && r.cell?.span !== o.span && c.span === o.span) r.cell = c
            }
            x = end
        }
        for (r in met.sortedBy { it.depth }) {
            val c = r.cell ?: continue
            if (r.right <= r.left) continue
            val b = boxOf(r.owner)
            if (r.owner is InlineBox) {
                // The border box around the box's own line, from its metrics.
                val m = boxes.getValue(b)
                out.add(PlacedRun(
                    emptyList(), r.left, c.fontSize, c.spec, c.color.color, m.raise, null, backgroundColor = b.background, paintWidth = r.right - r.left, box = b,
                    boxBottom = -m.below, boxHeight = m.above + m.below, boxLeft = r.hasLeft, boxRight = r.hasRight,
                ))
                continue
            }
            val frame = r.owner as InlineFrame
            val s = b.within(boxContainingWidth(containingWidth))
            if (s.backgroundColor == null && listOf(s.borderTop, s.borderRight, s.borderBottom, s.borderLeft).all { it.effective <= 0.0 }) continue
            // The text of the element says where its baseline is. A picture or an inline-block says nothing of it.
            val shift = if (c.span === frame.span && c.picture == null && c.math == null && c.block == null) c.shift else {
                raiseOf(frame.span, frame.inside?.style ?: blockStyle) + (frame.inside?.let { boxes[it]?.raise } ?: 0.0) + offsetOf(frame.span, containingWidth).second
            }
            // The height of the content area is that of the font, whatever the line height is (CSS 2.1, 10.6.1).
            var above = ascentOf(s)
            var below = descentOf(s)
            if (vertical) {
                val half = (above + below) / 2
                above = half + UPRIGHT_CENTER * s.fontSizePt
                below = 2 * half - above
            }
            val over = s.paddingTopPt + s.borderTop.effective
            val under = s.paddingBottomPt + s.borderBottom.effective
            val turned = s.flow == WritingMode.VERTICAL_LR
            above += if (turned) under else over
            below += if (turned) over else under
            out.add(PlacedRun(
                emptyList(), r.left + offsetOf(frame.span, containingWidth).first, c.fontSize, c.spec, c.color.color, shift, null,
                backgroundColor = b.background, paintWidth = r.right - r.left, box = b,
                boxBottom = -below, boxHeight = above + below, boxLeft = r.hasLeft, boxRight = r.hasRight,
            ))
        }
    }

    /** Those of [sides] that belong to the boxes of [owners] down to [depth]. */
    private fun outer(sides: List<BoxSide>, owners: List<Any>, depth: Int): List<BoxSide> = sides.filter { s -> owners.indexOfFirst { it === s.owner } in 0..depth }

    private fun placeRuns(
        cells: List<Cell>,
        xStart: Double,
        extraPerSpace: Double,
        /** The width of the block that holds the line, which an inline-block's percentages are of (#840). */
        containingWidth: Double,
        /** Where each inline-block on the line sits, from [boxMetrics] (#840). */
        boxes: Map<Any, BoxMetrics>,
        /** The style of the block that holds the line. */
        blockStyle: ComputedStyle,
        imageSink: MutableList<PlacedImage>? = null,
        mathSink: MutableList<PlacedMath>? = null,
        /** Each inline-block that holds blocks, with where its margin box starts on the line (#840). */
        blockSink: MutableList<Pair<Double, BlockBox>>? = null,
    ): List<PlacedRun> {
        val out = ArrayList<PlacedRun>()
        boxRuns(cells, xStart, extraPerSpace, containingWidth, boxes, blockStyle, out)
        var x = xStart
        var i = 0
        // Ruby envelope tracking: a group's overlay is centered over
        // [groupStart, x-at-group-end], which spans every run of the group (a
        // group may split into several runs on a face change) plus its padding.
        // Groups are assumed contiguous on the line; bidi reordering of a ruby
        // base inside RTL text is out of scope.
        var openGroup = -1
        var groupStart = 0.0
        var groupCell: Cell? = null
        // The spaces since the last run, a formula or an image, for the line's text (#576).
        var spaces = 0
        var spacesWidth = 0.0
        fun closeGroup(end: Double) {
            val gc = groupCell
            if (openGroup >= 0 && gc?.rubyText != null) out.addAll(rubyRuns(gc, groupStart, end))
            openGroup = -1; groupCell = null
        }
        while (i < cells.size) {
            val c = cells[i]
            if (isGap(c.cp)) {
                closeGroup(x)
                val width = c.width + if (isWordSeparator(c.cp)) extraPerSpace else 0.0
                if (c.underline != null || c.lineThrough != null || c.overline != null || c.backgroundColor != null) {
                    out.add(PlacedRun(
                        emptyList(), x + c.padBefore + offsetOf(c.span, containingWidth).first, c.fontSize, c.spec, c.color.color, c.shift, c.underline, alpha = c.color.alpha,
                        lineThrough = c.lineThrough, overline = c.overline, backgroundColor = c.backgroundColor, visible = c.visible, paintWidth = width, element = c.element,
                    ))
                }
                spaces++; spacesWidth += width
                x += c.padBefore + width + c.padAfter; i++; continue
            }
            // An inline-block that holds blocks: its own boxes paint it, once the line moves it here (#840).
            val block = c.block
            if (block != null) {
                closeGroup(x)
                blockSink?.add(x + c.padBefore to block)
                x += c.padBefore + c.width + c.padAfter
                spaces = 0; spacesWidth = 0.0
                i++
                continue
            }
            // A formula cell: emit a PlacedMath and advance the pen (#32).
            if (c.math != null) {
                closeGroup(x)
                mathSink?.add(PlacedMath(x + c.padBefore, c.math, c.color.color, c.mathText, alpha = c.color.alpha, visible = c.visible, speech = c.speech, ids = c.ids, href = c.href))
                x += c.padBefore + c.width + c.padAfter
                spaces = 0; spacesWidth = 0.0
                i++
                continue
            }
            // Inline image cell: emit a PlacedImage and advance the pen.
            if (c.isImage) {
                closeGroup(x)
                val picture = c.picture
                val m = c.atom
                if (picture != null && m != null) {
                    val s = m.style
                    val inset = imageInset(s)
                    val framed = s.backgroundColor != null || s.backgroundLayers.isNotEmpty() || s.shadows.isNotEmpty() || s.radii != null ||
                        s.borderTop.effective + s.borderRight.effective + s.borderBottom.effective + s.borderLeft.effective > 0.0 ||
                        inset.blockStart + inset.blockEnd + inset.inlineStart + inset.inlineEnd > 0.0 || picture.svg?.hasBoxEffect == true
                    val (dx, up) = if (picture.style.position == CssPosition.RELATIVE) offsetOf(picture.style, containingWidth) else 0.0 to 0.0
                    val left = x + c.padBefore + m.marginLeft + offsetOf(c.span, containingWidth).first + dx
                    if (framed) picture.x = left
                    imageSink?.add(
                        PlacedImage(
                            left + inset.inlineStart, c.imageWidth, c.imageHeight, picture.image, picture.svg, c.imageAlt, s.objectFit, picture.zipPath, c.element,
                            smooth = s.smoothImages, rise = c.shift + m.raise + up + if (s.flow == WritingMode.VERTICAL_LR) inset.blockStart else inset.blockEnd,
                            visible = c.visible, opacity = s.opacity, moved = s.takeIf { it.transform != null }, source = c.src, frame = picture.takeIf { framed },
                            before = m.marginLeft + inset.inlineStart, after = m.marginRight + inset.inlineEnd, href = c.href,
                            margins = m.marginLeft to m.marginRight, opens = c.opens, closes = c.closes,
                        ),
                    )
                }
                x += c.padBefore + c.width + c.padAfter
                spaces = 0; spacesWidth = 0.0
                i++
                continue
            }
            if (c.anchor) {
                out.add(PlacedRun(
                    emptyList(), x + c.padBefore + offsetOf(c.span, containingWidth).first, c.fontSize, c.spec, c.color.color, c.shift, null,
                    href = c.href, ids = c.ids, visible = c.visible, paintWidth = 0.0, element = c.element, opens = c.opens, closes = c.closes,
                ))
                x += c.padBefore + c.padAfter
                i++
                continue
            }
            if (c.rubyGroup != openGroup) closeGroup(x)
            if (c.rubyGroup >= 0 && openGroup < 0) { openGroup = c.rubyGroup; groupStart = x; groupCell = c }
            x += c.padBefore
            val dx = offsetOf(c.span, containingWidth).first
            val startX = x + dx
            val comb = c.combined
            if (comb != null) {
                // A composition is a run of its own: its glyphs as drawn, and spread over its em for
                // the page text, so a search or a selection finds them inside it (#508).
                val natural = comb.glyphs.sumOf { it.advanceWidth }
                val n = comb.glyphs.size
                val spread = comb.glyphs.mapIndexed { k, g ->
                    val share = if (natural > 0.0) g.advanceWidth * 1000.0 / natural else 1000.0 / n
                    g.copy(advanceWidth = share + if (k == n - 1) c.kernAfter1000 else 0)
                }
                out.add(PlacedRun(
                    spread, startX, c.fontSize, c.spec, c.color.color, c.shift, c.underline, alpha = c.color.alpha,
                    hasOutlines = comb.face != null, unitsPerEm = comb.face?.unitsPerEm ?: 1000,
                    href = c.href, speech = c.speech, ids = c.ids, lineThrough = c.lineThrough, overline = c.overline, backgroundColor = c.backgroundColor, visible = c.visible,
                    paintWidth = c.width, element = c.element, spacesBefore = spaces, spacesWidth = spacesWidth,
                    combined = comb.glyphs, sources = IntArray(spread.size) { k -> if (c.src >= 0) c.src + k else -1 },
                ))
                // One emphasis mark for the composition, as for one character.
                if (c.emphasis != null && codePointsOf(c.text ?: "").any { takesMark(it) }) markRun(c, startX + c.fontSize / 2)?.let(out::add)
                x += c.width + c.padAfter; i++
                spaces = 0; spacesWidth = 0.0
                continue
            }
            val spec = c.spec; val fs = c.fontSize; val col = c.color; val sh = c.shift; val ul = c.underline; val face = c.face
            val glyphs = ArrayList<TextGlyph>()
            val sources = ArrayList<Int>()
            val marks = ArrayList<PlacedRun>()
            fun cutBefore(k: Int): Boolean = glyphs.isNotEmpty() && textCuts.isNotEmpty() && cells[k - 1].src >= 0 && cells[k].src >= 0 &&
                textCuts.any { (cells[k - 1].src < it) != (cells[k].src < it) }
            // An image cell always ends a text run, even when glued to a word (#99).
            while (i < cells.size && !isGap(cells[i].cp) && !cells[i].isImage && !cells[i].anchor && cells[i].math == null && cells[i].combined == null && cells[i].rubyGroup == c.rubyGroup &&
                cells[i].href == c.href && cells[i].speech === c.speech && cells[i].ids === c.ids && cells[i].element === c.element &&
                samePaint(cells[i], c) && cells[i].orientation == c.orientation && !cutBefore(i) &&
                (glyphs.isEmpty() || cells[i].opens.isEmpty() && cells[i - 1].closes.isEmpty())
            ) {
                glyphs.add(glyphFor(cells[i]))
                sources.add(cells[i].src)
                // One mark over each letter a ligature stands for.
                val n = cells[i].ligComponents
                if (cells[i].emphasis != null && takesMark(cells[i].cp)) {
                    for (k in 0 until n) markRun(cells[i], x + dx + cells[i].width * (k + 0.5) / n)?.let(marks::add)
                }
                x += cells[i].width + cells[i].padAfter; i++
            }
            out.add(PlacedRun(
                glyphs, startX, fs, spec, col.color, sh, ul, alpha = col.alpha,
                hasOutlines = face != null, unitsPerEm = face?.unitsPerEm ?: 1000,
                href = c.href, speech = c.speech, ids = c.ids, lineThrough = c.lineThrough, overline = c.overline, backgroundColor = c.backgroundColor, visible = c.visible,
                paintWidth = x + dx - startX - cells[i - 1].closes.sumOf { it.width }, element = c.element, spacesBefore = spaces, spacesWidth = spacesWidth,
                orientation = c.orientation, sources = sources.toIntArray(), opens = c.opens, closes = cells[i - 1].closes,
            ))
            out.addAll(marks)
            spaces = 0; spacesWidth = 0.0
        }
        closeGroup(x)
        return out
    }

    /** Whether [c]'s emphasis marks go over its line, or right of its column, the line-over side. */
    private fun marksOver(c: Cell): Boolean = c.emphasis?.position?.let { if (vertical) it.right else it.over } ?: true

    /**
     * The emphasis mark over one letter (CSS Text Decoration 3, 3, #508), drawn as the letter's ruby
     * would be: at half its size, in its face when the face has the mark, centred on [centre], over
     * or under the line, or right or left of the column, and outside the letter's own ruby. Down a
     * column the mark stands upright and its em clears the letter's em box.
     */
    private fun markRun(c: Cell, centre: Double): PlacedRun? {
        val e = c.emphasis ?: return null
        val mark = e.style.mark(vertical && c.orientation != TextOrientation.SIDEWAYS)
        if (mark.isEmpty()) return null
        val r = rubyGlyphs(mark, c)
        val m = c.fontSize * EMPHASIS_SIZE
        val over = marksOver(c)
        val ruby = if (over && c.rubyText != null) c.fontSize * RUBY_SIZE else 0.0
        val lift = when {
            vertical && over -> c.fontSize * (UPRIGHT_CENTER + 0.5) + m * (0.5 - UPRIGHT_CENTER) + ruby
            vertical -> -c.fontSize * 0.2 - m * (0.5 + UPRIGHT_CENTER)
            over -> c.fontSize * 0.8 + ruby
            else -> -c.fontSize * 0.2 - m * 0.8
        }
        val ink = e.color ?: c.color
        return PlacedRun(
            r.glyphs, centre - r.width / 2, m, c.spec, ink.color, alpha = ink.alpha, visible = c.visible,
            baselineShift = c.shift + lift,
            hasOutlines = r.face != null, unitsPerEm = r.face?.unitsPerEm ?: 1000,
            isAnnotation = true, orientation = TextOrientation.UPRIGHT,
        )
    }

    /**
     * Whether [cp] takes an emphasis mark (CSS Text Decoration 3, 3.1): not a separator, a control,
     * a format or an unassigned character, nor a combining mark, which shares the mark of its base,
     * nor punctuation other than the symbols the spec names.
     */
    private fun takesMark(cp: Int): Boolean = cp in MARKED_PUNCTUATION || when (GeneralCategory.of(cp)) {
        CharCategory.SPACE_SEPARATOR, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
        CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.UNASSIGNED, CharCategory.SURROGATE,
        CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK,
        CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
        CharCategory.CONNECTOR_PUNCTUATION, CharCategory.OTHER_PUNCTUATION,
        CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
        -> false
        else -> true
    }

    /**
     * The reading overlay for one ruby group, centered over its base envelope: one run, or one for
     * each part that a change of `visibility` in the reading makes.
     */
    private fun rubyRuns(base: Cell, envStart: Double, envEnd: Double): List<PlacedRun> {
        val r = rubyGlyphs(base.rubyText!!, base)
        val size = base.fontSize * RUBY_SIZE
        // An upright glyph of a column reaches further over its baseline than the ascent of a letter.
        val topOfEm = if (vertical) UPRIGHT_CENTER + 0.5 else DEFAULT_ASCENT
        var x = ((envStart + envEnd) / 2 - r.width / 2).coerceAtLeast(0.0)
        fun shown(i: Int) = base.rubyShown?.getOrNull(i) ?: true
        val out = ArrayList<PlacedRun>(1)
        var from = 0
        while (from < r.glyphs.size) {
            var to = from + 1
            while (to < r.glyphs.size && shown(to) == shown(from)) to++
            val part = r.glyphs.subList(from, to)
            out += PlacedRun(
                part, x, size, base.spec, base.color.color, alpha = base.color.alpha, visible = shown(from),
                // Reading baseline sits on the base text's ascent line: the overlay's
                // own ascent then exactly fills the rubyExtra the line grew by.
                baselineShift = base.fontSize * (topOfEm + RUBY_SIZE * (DEFAULT_ASCENT - topOfEm)) + offsetOf(base.span, 0.0).second,
                underline = null,
                hasOutlines = r.face != null, unitsPerEm = r.face?.unitsPerEm ?: 1000,
                isAnnotation = true,
            )
            x += part.sumOf { it.advanceWidth } * size / 1000.0
            from = to
        }
        return out
    }

    private class RubyGlyphs(val glyphs: List<TextGlyph>, val width: Double, val face: EmbeddedFace?)

    /**
     * Shape the reading at [RUBY_SIZE] of the base size. Single-face
     * simplification: the base's own face when it covers the whole reading,
     * else any registered face that does, else the generic system-font path.
     */
    private fun rubyGlyphs(reading: String, base: Cell): RubyGlyphs {
        val fs = base.fontSize * RUBY_SIZE
        val cps = codePointsOf(reading)
        val face = base.face?.takeIf { f -> cps.all { f.gidFor(it) != 0 } }
            ?: fonts.coveringAll(cps)
        var w = 0.0
        val glyphs = ArrayList<TextGlyph>(cps.size)
        for (cp in cps) {
            if (face != null) {
                val gid = face.gidFor(cp).let { if (upright(cp, TextOrientation.MIXED)) verticalGid(face, it, cp) ?: it else it }
                val adv = penAdvance1000(face, gid, cp).toDouble()
                glyphs.add(TextGlyph(0, 1, gid, CharText.of(cp), adv, face.outline(gid), cp == ' '.code))
                w += adv * fs / 1000.0
            } else {
                val g = glyph(cp, base.spec)
                glyphs.add(g)
                w += g.advanceWidth * fs / 1000.0
            }
        }
        return RubyGlyphs(glyphs, w, face)
    }

    private fun samePaint(c: Cell, other: Cell): Boolean =
        c.spec == other.spec && c.fontSize == other.fontSize && c.color == other.color && c.visible == other.visible &&
            c.shift == other.shift && movedBy(c.span) === movedBy(other.span) && c.underline == other.underline && c.face === other.face &&
            c.lineThrough == other.lineThrough && c.overline == other.overline && c.backgroundColor == other.backgroundColor

    private fun glyphFor(c: Cell): TextGlyph {
        // A letter stood upright by text-orientation advances an em down the column and sits in the
        // middle of it: xOffset moves it by half of what its own width leaves of that em (#508).
        val stacked = uprightOnlyByStyle(c.cp, c.orientation)
        val face = c.face ?: return glyph(c.cp, c.spec).let { g ->
            // Generic cells fold letter-spacing (kernAfter1000) into the drawn
            // advance the same way embedded-face cells do below.
            if (stacked) g.copy(advanceWidth = 1000.0 + c.kernAfter1000, xOffset = (1000.0 - g.advanceWidth) / 2)
            else if (c.kernAfter1000 != 0 || c.text != null) g.copy(advanceWidth = g.advanceWidth + c.kernAfter1000, text = c.text ?: g.text) else g
        }
        val pen = penAdvance1000(face, c.gid, c.cp, c.orientation)
        val centring = if (stacked) (pen - face.advance1000(c.gid)) / 2.0 * face.unitsPerEm / 1000.0 else 0.0
        return TextGlyph(
            byteOffset = 0, byteCount = 1, gid = c.gid, text = c.text ?: CharText.of(c.cp),
            // Pair kerning to the next glyph is folded into this glyph's advance so
            // the drawn pen movement matches the wrap width.
            advanceWidth = if (c.invisible) 0.0 else (pen + c.kernAfter1000).toDouble(),
            outline = face.outline(c.gid), isWordSpace = c.cp == ' '.code,
            xOffset = c.glyphXOffset + centring, yOffset = c.glyphYOffset,
        )
    }

    private fun fontSpec(family: GenericFont, bold: Boolean, italic: Boolean) = FontSpec(
        when (family) {
            GenericFont.MONO -> KiteFontFamily.Monospace
            GenericFont.SANS -> KiteFontFamily.SansSerif
            GenericFont.SERIF -> KiteFontFamily.Serif
        },
        bold, italic,
    )

    private fun glyph(cp: Int, spec: FontSpec): TextGlyph {
        val fam = when (spec.family) {
            KiteFontFamily.Monospace -> GenericFont.MONO
            KiteFontFamily.SansSerif -> GenericFont.SANS
            KiteFontFamily.Serif -> GenericFont.SERIF
        }
        return TextGlyph(
            byteOffset = 0, byteCount = 1, gid = -1, text = CharText.of(cp),
            advanceWidth = FontMetrics.advance1000(cp, spec.bold, spec.italic, fam).toDouble(),
            outline = null, isWordSpace = cp == ' '.code,
        )
    }

    /** Whitespace, which no character outside the BMP is. */
    private fun isWhitespace(cp: Int): Boolean = cp < 0x10000 && cp.toChar().isWhitespace()

    /** A space that holds the characters on its two sides on one line: no-break, narrow no-break and figure (#577). */
    private fun isGlueSpace(cp: Int): Boolean = cp == 0xA0 || cp == 0x202F || cp == 0x2007

    /** A space separator other than U+0020 that keeps its width and lets a line break after it (#577). */
    private fun isFixedSpace(cp: Int): Boolean =
        cp == 0x1680 || (cp in 0x2000..0x200A && cp != 0x2007) || cp == 0x205F || cp == 0x3000

    /** A cell that draws nothing and only moves the pen: U+0020 and the other space separators (#577). */
    private fun isGap(cp: Int): Boolean = cp == ' '.code || isGlueSpace(cp) || isFixedSpace(cp)

    /** A space that justification stretches and word-spacing widens (CSS Text 3, 7.1 and 8.1). */
    private fun isWordSeparator(cp: Int): Boolean = cp == ' '.code || cp == 0xA0

    /** The width of a space of [isGap] in em, for a face that lacks it; null for one as wide as [spaceStandIn]. */
    private fun spaceEm(cp: Int): Double? = when (cp) {
        0x2000, 0x2002 -> 0.5
        0x2001, 0x2003, 0x3000 -> 1.0
        0x2004 -> 1.0 / 3
        0x2005, 0x1680 -> 0.25
        0x2006 -> 1.0 / 6
        0x2009, 0x202F -> 0.2
        0x200A -> 0.1
        0x205F -> 4.0 / 18
        else -> null
    }

    /** The character whose width a space of [isGap] takes when [spaceEm] has none: a digit, a full stop or a space. */
    private fun spaceStandIn(cp: Int): Int = when (cp) {
        0x2007 -> '0'.code
        0x2008 -> '.'.code
        else -> ' '.code
    }

    /**
     * A CJK mark that must not start a line under [rule] (kinsoku, no-break-before; CSS Text 3,
     * 5.3): the closing marks always, the centered ones, iteration marks and suffixes unless
     * `loose`, and the small kana and the CJK hyphens only for `strict`.
     */
    private fun isCloser(cp: Int, rule: LineBreak = LineBreak.AUTO): Boolean = when (rule) {
        LineBreak.ANYWHERE -> false
        LineBreak.LOOSE -> cp in CJK_CLOSERS
        LineBreak.NORMAL -> cp in CJK_CLOSERS || cp in CJK_CENTERED || cp in CJK_ITERATION || cp in CJK_POSTFIXES
        LineBreak.STRICT, LineBreak.AUTO ->
            cp in CJK_CLOSERS || cp in CJK_CENTERED || cp in CJK_ITERATION || cp in CJK_POSTFIXES || cp in CJK_SMALL_KANA ||
                cp in CJK_HYPHENS
    }

    /** A CJK mark that must not end a line under [rule] (kinsoku, no-break-after): openings, and prefixes unless `loose`. */
    private fun isOpener(cp: Int, rule: LineBreak = LineBreak.AUTO): Boolean = when (rule) {
        LineBreak.ANYWHERE -> false
        LineBreak.LOOSE -> cp in CJK_OPENERS
        else -> cp in CJK_OPENERS || cp in CJK_PREFIXES
    }

    private companion object {
        /** How many cells after a place in a phrase tell whether a syllable starts there (see [longestFit]). */
        const val SYLLABLE_CELLS = 16

        /** How much a shrink-to-fit width takes past its measure, so rounding does not wrap its last word (#851). */
        const val SHRINK_SLACK = 0.01

        /** The cells from which a word is long enough that its width is added up only as far as a line goes. */
        const val LONG_WORD = 1_000

        /** The ascent and descent of text whose face gives none, in ems (#852). */
        const val DEFAULT_ASCENT = 0.8
        const val DEFAULT_DESCENT = 0.2

        /** The x-height `vertical-align: middle` centres on, in ems, which CSS gives as 0.5 em where it is not known (CSS Values 3, 5.1.1). */
        const val X_HEIGHT = 0.5

        /** A width no line of text reaches, to measure text that does not wrap (#33). */
        const val FLEX_UNBOUNDED = 1.0e6

        /** Room for a rounding difference between a measure and the layout after it, in points (#33). */
        const val FLEX_EPSILON = 0.01

        /** How far text may reach past its line, so a rounding difference does not break a word that fits exactly. */
        const val FIT_SLACK = 0.005

        /** How often the lines of a block beside floats are set again before a last pass takes what comes. */
        const val MAX_FLOAT_PASSES = 4

        /** How often one layout sets boxes beside floats again, before it takes them as they come. */
        const val MAX_BESIDE_RETRIES = 10_000

        /** How much of the work of a layout its second passes over items may take: a multiple of the rest of it, and some more. */
        const val AGAIN_SHARE = 8L
        const val AGAIN_ROOM = 2_000L

        /** The characters of text that count as one step of [work]. */
        const val WORK_CHARS = 64

        /** The most tracks a grid has on either axis, which bounds a hostile line number or span (#35). */
        const val GRID_MAX_TRACKS = 1000

        val EMPTY_SPEC = FontSpec(KiteFontFamily.Serif, bold = false, italic = false)
        /** Ruby reading size as a fraction of its base's font size. */
        const val RUBY_SIZE = 0.5
        /** An emphasis mark's size as a fraction of its letter's (CSS Text Decoration 3, 3.1). */
        const val EMPHASIS_SIZE = 0.5
        /**
         * The punctuation that takes an emphasis mark all the same (CSS Text Decoration 3, 3.1):
         * number sign, percent and per mille signs, ampersand, at sign, section and pilcrow signs,
         * the reversed pilcrow, the swung dash and the part alternation mark.
         */
        val MARKED_PUNCTUATION = setOf(
            0x23, 0x25, 0x2030, 0x2031, 0x066A, 0x0609, 0x060A, 0x26, 0x204A, 0x40, 0xA7, 0xB6, 0x204B, 0x2053, 0x303D,
        )
        /** Synthesized small-caps size (uppercase form scaled down). */
        const val SMALL_CAPS_SCALE = 0.8
        /** The bidi classes that can move a character in a left-to-right paragraph. */
        val REORDERING = setOf(Bidi.R, Bidi.AL, Bidi.AN, Bidi.RLE, Bidi.RLO, Bidi.RLI, Bidi.FSI)
        /** Marks a line does not start with: closing, stops, quotes and hyphens (UAX 14, LB 13, 16, 19, 21). */
        val NO_BREAK_BEFORE = setOf(
            '.'.code, ','.code, ';'.code, ':'.code, '!'.code, '?'.code, ')'.code, ']'.code, '}'.code, '%'.code,
            '\''.code, '"'.code, '-'.code, 0x2019, 0x201D, 0x2018, 0x201C, 0x00BB, 0x00AB, 0x2010, 0x2013, 0x2026,
        )

        /** Marks a line does not end with: openings and quotes (UAX 14, LB 14, 19). */
        val NO_BREAK_AFTER = setOf(
            '('.code, '['.code, '{'.code, '\''.code, '"'.code, 0x2018, 0x201C, 0x2019, 0x201D, 0x00AB, 0x00BB, '$'.code,
        )

        // JIS X 4051 no-break-before set, split by the `line-break` rule that lets each part start
        // a line (CSS Text 3, 5.3, #508). Together they are MuPDF's kinsoku table and a little more.
        // Closing punctuation: no line starts with it under any rule but `anywhere`.
        val CJK_CLOSERS = setOf(
            0x3001, 0x3002, // 、 。
            0xFF0C, 0xFF0E, // fullwidth , .
            0x300D, 0x300F, 0x3011, 0x3015, 0x3009, 0x300B, 0x3017, // 」 』 】 〕 〉 》 〗
            0xFF09, 0xFF3D, 0xFF5D, // ） ］ ｝
        )
        // Centered punctuation, which `loose` lets start a line.
        val CJK_CENTERED = setOf(
            0x30FB, 0xFF65, // ・ ･
            0xFF1A, 0xFF1B, 0xFF01, 0xFF1F, // fullwidth : ; ! ?
            0x203C, 0x2047, 0x2048, 0x2049, // ‼ ⁇ ⁈ ⁉
        )
        /** The hyphens and dashes that a line may break after (UAX #14, classes HY and BA; #1120). */
        val HYPHENS = setOf('-'.code, 0x2010, 0x2012, 0x2013)
        /** The dashes that a line may break before and after (class B2). */
        val EM_DASHES = setOf(0x2014, 0x2E3A, 0x2E3B)
        // Iteration marks, which `loose` lets start a line.
        val CJK_ITERATION = setOf(
            0x3005, 0x303B, // 々 〻
            0x309D, 0x309E, 0x30FD, 0x30FE, // ゝ ゞ ヽ ヾ
        )
        // Wide suffixes (line breaking class PO), which `loose` lets start a line.
        val CJK_POSTFIXES = setOf(0xFF05, 0xFFE0, 0x2103) // ％ ￠ ℃
        // Small kana and the prolonged sound mark (class CJ), which only `strict` keeps off the start.
        val CJK_SMALL_KANA = setOf(
            0x30FC, // ー prolonged sound mark
            0x3041, 0x3043, 0x3045, 0x3047, 0x3049, // small ぁぃぅぇぉ
            0x3063, 0x3083, 0x3085, 0x3087, 0x308E, 0x3095, 0x3096, // small っゃゅょゎゕゖ
            0x30A1, 0x30A3, 0x30A5, 0x30A7, 0x30A9, // small ァィゥェォ
            0x30C3, 0x30E3, 0x30E5, 0x30E7, 0x30EE, // small ッャュョヮ
            0x30F5, 0x30F6, // small ヵヶ
        ) + (0x31F0..0x31FF) // small katakana extensions ㇰ to ㇿ
        // The CJK hyphens, which only `strict` keeps off the start.
        val CJK_HYPHENS = setOf(0x301C, 0x30A0) // 〜 ゠
        // What may stand between two letters of a word that hyphenates: the apostrophes, which the
        // French, Italian and Ukrainian patterns know, and the joiners of the Indic scripts (#618).
        const val WORD_JOINER = 0x2060
        val WORD_JOINERS = setOf(0x0027, 0x2019, 0x200C, 0x200D)
        // JIS X 4051 no-break-after set: an opener binds to what follows it.
        val CJK_OPENERS = setOf(
            0x300C, 0x300E, 0x3010, 0x3014, 0x3008, 0x300A, 0x3016, // 「 『 【 〔 〈 《 〖
            0xFF08, 0xFF3B, 0xFF5B, // （ ［ ｛
        )
        // Wide prefixes (class PR), which bind to what follows them unless `loose`.
        val CJK_PREFIXES = setOf(0xFF04, 0xFFE1, 0xFFE5) // ＄ ￡ ￥
    }
}

/** True for a track size that the content decides (CSS Grid Layout 1, 7.2). */
private val GridSize.intrinsic: Boolean
    get() = this is GridSize.Auto || this is GridSize.MinContent || this is GridSize.MaxContent

/**
 * A collapsed margin: the largest positive margin and the most negative one that take part, whose
 * sum is the margin (CSS 2.1, 8.3.1; #836).
 */
internal class Margin private constructor(val positive: Double, val negative: Double) {
    val value: Double get() = positive + negative

    fun with(other: Margin): Margin = Margin(maxOf(positive, other.positive), minOf(negative, other.negative))

    companion object {
        val ZERO: Margin = Margin(0.0, 0.0)
        fun of(margin: Double): Margin = if (!margin.isFinite()) ZERO else Margin(maxOf(0.0, margin), minOf(0.0, margin))
    }
}

/**
 * Whether upright [cp] lies on its side in a font without a vertical form for it: a character
 * of the class Tr of UAX #50, such as a bracket, the wave dash or the long vowel mark.
 */
private fun turnsWithoutForm(cp: Int): Boolean = when (cp) {
    in 0x3008..0x3011, in 0x3014..0x301F, 0x3030, 0x30A0, 0x30FC, 0xFF08, 0xFF09, 0xFF0D, 0xFF1A, 0xFF1B, 0xFF3B, 0xFF3D, 0xFF3F,
    in 0xFF5B..0xFF60, 0xFFE3,
    -> true
    else -> false
}
