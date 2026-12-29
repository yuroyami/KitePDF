package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.epub.css.CssFloat
import io.github.yuroyami.kitepdf.epub.css.CssPosition
import io.github.yuroyami.kitepdf.epub.css.Display

/** Everything to paint on one page: its document-space top plus the boxes on it. */
internal class PageRender(
    /** Document-space y of the page's top edge; subtract to map into page space. */
    val startY: Double,
    val lines: List<PositionedLine>,
    val images: List<ImageBox>,
    /** Boxes with a background or visible border intersecting this page. */
    val decoBoxes: List<LayoutBox>,
    /** This page's dimensions, per-page so fixed-layout spreads size independently. */
    val pageWidth: Double,
    val pageHeight: Double,
    val margin: Double,
    /**
     * Vertical writing: the layout's logical block axis maps to
     * physical columns advancing right-to-left, and its inline axis runs down
     * the page. [startY] is then the logical block offset of the page's FIRST
     * (rightmost) column.
     */
    val vertical: Boolean = false,
    /** Vertical writing whose columns advance LEFT to right (`vertical-lr`). */
    val verticalLr: Boolean = false,
    /** Blocks inside a link, clickable as a whole, that reach onto this page. */
    val linkBoxes: List<LayoutBox> = emptyList(),
    /** Boxes of embedded documents that reach onto this page (#40). */
    val embedBoxes: List<LayoutBox> = emptyList(),
    /** Boxes that paint through a group or a clip and reach onto this page (#28). */
    val effectBoxes: List<LayoutBox> = emptyList(),
    /** The boxes of elements that reach onto this page, in a chapter that scripts run in, for a tap to find (#41). */
    val hitBoxes: List<LayoutBox> = emptyList(),
    /** The `html` or `body` box whose background covers the whole page, margins included, or null (#1174). */
    val canvasBox: LayoutBox? = null,
) {
    /**
     * The elements that have a box, text or an image on this page, or one inside them. A script that asks where
     * each element of a chapter is reads this for the pages that do not show it, and not all their lines (#1262).
     */
    private val shown: Set<KiteXmlNode.Element> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val out = HashSet<KiteXmlNode.Element>()
        fun show(element: KiteXmlNode.Element?) {
            var e = element
            while (e != null && out.add(e)) e = e.parent
        }
        for (box in hitBoxes) show(box.source)
        for (line in lines) {
            for (run in line.runs) show(run.element)
            for (image in line.images) show(image.element)
        }
        out
    }

    fun shows(element: KiteXmlNode.Element): Boolean = element in shown
}

/**
 * Slices a positioned box tree into pages. Content units (lines, images) fill
 * pages greedily and never split. Honours page-break control on every block
 * around a unit, not only the text block that owns a line (CSS Fragmentation 3,
 * 3.1 and 3.2, #423): a forced `break-before`/`break-after` starts a new page;
 * `break-inside: avoid` moves a block whole to the next page when it fits there;
 * and `orphans` and `widows` keep a paragraph from leaving a few dangling
 * lines at a page edge (3.3, #1208).
 * Background/border boxes attach to every page that shows a part of them (clipped when
 * painted), and to no page before the one that their content starts on (#1216).
 */
internal object Paginator {

    /**
     * Fixed-layout: one spine document = one page at its declared viewport size, with
     * NO reflow splitting (the content is authored to fit). Collects the whole tree
     * onto a single [PageRender].
     */
    fun paginateFixed(root: BlockBox, pageWidth: Double, pageHeight: Double, hits: Boolean = false): PageRender {
        numberPaintOrder(root)
        setReadTops(root, null)
        numberText(root, 0)
        val canvasBox = pageBackground(root)
        val lines = ArrayList<PositionedLine>()
        val images = ArrayList<ImageBox>()
        val deco = ArrayList<LayoutBox>()
        val links = ArrayList<LayoutBox>()
        val embeds = ArrayList<LayoutBox>()
        val effects = ArrayList<LayoutBox>()
        val hitBoxes = if (hits) ArrayList<LayoutBox>() else null
        collect(root, lines, images, deco, links, embeds, effects, hitBoxes)
        return PageRender(
            0.0, lines, images, deco, pageWidth, pageHeight, margin = 0.0, linkBoxes = links, embedBoxes = embeds, effectBoxes = effects,
            hitBoxes = hitBoxes.orEmpty(), canvasBox = canvasBox,
        )
    }

    /**
     * A scrolled chapter (EPUB 3.3 `rendition:flow`, #505): one page of [pageWidth], as tall as the
     * content with [margin] above and below it, and never shorter than [minHeight]. Breaks do not
     * cut it, as a browser ignores them on screen.
     */
    fun paginateScrolled(root: BlockBox, pageWidth: Double, minHeight: Double, margin: Double, hits: Boolean = false): PageRender {
        numberPaintOrder(root)
        setReadTops(root, null)
        numberText(root, 0)
        val canvasBox = pageBackground(root)
        val lines = ArrayList<PositionedLine>()
        val images = ArrayList<ImageBox>()
        val deco = ArrayList<LayoutBox>()
        val links = ArrayList<LayoutBox>()
        val embeds = ArrayList<LayoutBox>()
        val effects = ArrayList<LayoutBox>()
        val hitBoxes = if (hits) ArrayList<LayoutBox>() else null
        collect(root, lines, images, deco, links, embeds, effects, hitBoxes)
        val units = ArrayList<Unit_>()
        gatherUnits(root, emptyList(), units)
        // The content ends at the lowest box that paints, which a float or a positioned box can push past the root.
        var bottom = root.bottom
        for (u in units) if (hiderOf(u, pageWidth, margin) == null) bottom = maxOf(bottom, u.bottom)
        for (box in deco) bottom = maxOf(bottom, box.bottom)
        for (box in effects) bottom = maxOf(bottom, box.bottom)
        for (box in embeds) bottom = maxOf(bottom, box.bottom)
        val height = maxOf(minHeight, bottom + 2 * margin)
        return PageRender(
            0.0, lines, images, deco, pageWidth, height, margin, linkBoxes = links, embedBoxes = embeds, effectBoxes = effects,
            hitBoxes = hitBoxes.orEmpty(), canvasBox = canvasBox,
        )
    }

    fun paginate(
        root: BlockBox, pageWidth: Double, pageHeight: Double, margin: Double,
        vertical: Boolean = false,
        verticalLr: Boolean = false,
        /** Keep the boxes of elements for a tap to find, in a chapter that scripts run in (#41). */
        hits: Boolean = false,
    ): List<PageRender> {
        // In vertical mode pages are sliced along the logical block axis too,
        // but the per-page budget is the physical page WIDTH (columns).
        val pageContentHeight = (if (vertical) pageWidth else pageHeight) - 2 * margin
        numberPaintOrder(root)
        setReadTops(root, null)
        numberText(root, 0)
        val canvasBox = pageBackground(root)
        val lines = ArrayList<PositionedLine>()
        val images = ArrayList<ImageBox>()
        val deco = ArrayList<LayoutBox>()
        val links = ArrayList<LayoutBox>()
        val embeds = ArrayList<LayoutBox>()
        val effects = ArrayList<LayoutBox>()
        val hitBoxes = if (hits) ArrayList<LayoutBox>() else null
        collect(root, lines, images, deco, links, embeds, effects, hitBoxes)

        // In tree order, each unit with the blocks around it, so a break on any of them applies:
        // before the first unit of a block and after its last one.
        val all = ArrayList<Unit_>()
        gatherUnits(root, emptyList(), all, pageContentHeight)
        // A unit that no page can show opens none, and joins the page of the text around it.
        val hiders = HashMap<Unit_, LayoutBox>()
        for (u in all) if (u.line != null || u.image != null || u.owner.embed != null) hiderOf(u, if (vertical) pageHeight else pageWidth, margin)?.let { hiders[u] = it }
        val ordered = if (hiders.isEmpty()) all else all.filter { it !in hiders }
        val firstOf = HashMap<LayoutBox, Unit_>()
        val lastOf = HashMap<LayoutBox, Unit_>()
        for (u in ordered) for (b in u.chain) {
            if (b !in firstOf) firstOf[b] = u
            lastOf[b] = u
        }
        for ((b, u) in firstOf) {
            if (b.style.breakBefore || b.forcedBreakBefore) u.breakBefore = true
            if (b.forcedBreakBefore) u.columnStart = true
        }
        for ((b, u) in lastOf) if (b.style.breakAfter) u.breakAfter = true
        val units = ordered.sortedBy { it.top }
        // The first and the last unit of each box down the pages, by their places in [units].
        val spans = HashMap<LayoutBox, IntArray>()
        units.forEachIndexed { i, u ->
            u.place = i
            for (b in u.chain) spans.getOrPut(b) { intArrayOf(i, i) }[1] = i
        }

        /**
         * Where the page that starts with [first] starts, and holds [last] at least. A box that
         * starts there starts with its border and padding, which no break removes, and after a
         * break that the book asks for ([forced]) also with its margin (CSS Fragmentation 3, 5.2;
         * #1209). What does not fit above the units gives way, as a page starts at a unit at
         * the latest (#442). [closed] is the lowest line or picture of the page before.
         */
        fun startOf(first: Unit_, last: Unit_, forced: Boolean, closed: Double): Double {
            // Page-tall columns line up with the pages only when their page starts at them (#34).
            if (first.columnStart || first.line?.readerPageStart == true) return first.top
            val starting = first.chain.filter { spans.getValue(it)[0] >= first.place && it.y <= first.top }
            fun fits(y: Double) = last.bottom <= y + pageContentHeight + EPS
            for ((i, b) in starting.withIndex()) {
                if (b.y < closed - EPS || !fits(b.y)) continue
                if (!forced) return b.y
                // The margins of the boxes that start together collapsed into one.
                var up = 0.0
                var down = 0.0
                for (k in i until starting.size) {
                    val at = starting[k]
                    if (at.y != b.y || k > i && starting[k - 1].style.let { it.borderTop.effective > 0.0 || it.paddingTopPt > 0.0 }) break
                    if (at !is TextBlockBox) { up = maxOf(up, at.style.marginTopPt); down = minOf(down, at.style.marginTopPt) }
                }
                val top = maxOf(b.y - (up + down).coerceAtLeast(0.0), minOf(closed, b.y))
                return if (fits(top)) top else b.y
            }
            return first.top
        }

        val starts = ArrayList<Double>()
        val buckets = ArrayList<ArrayList<Unit_>>()
        var curStart = 0.0
        var cur = ArrayList<Unit_>()
        var forceNext = false

        // Whether the page has more than blocks that show nothing.
        var filled = false

        fun page(nextStart: Double, carry: List<Unit_>) {
            starts.add(curStart); buckets.add(cur)
            cur = ArrayList(carry); curStart = nextStart
            filled = cur.any { !it.isBlank }
        }

        for (u in units) {
            val forcedBefore = forceNext || u.breakBefore || u.line?.readerPageStart == true
            forceNext = false
            when {
                cur.isEmpty() -> {
                    // Only the first page starts above its first unit: every later page starts at
                    // one. When the margins, borders and padding above that unit push it past the
                    // page's end, the page starts lower, as a margin at a page break
                    // is dropped (CSS Fragmentation 3, 5.2, #442).
                    if (u.bottom > curStart + pageContentHeight || u.columnStart) curStart = startOf(u, u, forced = false, closed = curStart)
                    cur.add(u)
                }
                // No page holds only blocks that show nothing.
                forcedBefore && filled -> { page(startOf(u, u, forced = true, closed = cur.maxOf { it.bottom }), emptyList()); cur.add(u) }
                u.bottom > curStart + pageContentHeight -> {
                    val readerStart = cur.indexOfLast { it.line?.readerPageStart == true }
                    val pull = pullback(u, cur, pageContentHeight).let {
                        if (readerStart >= 0) minOf(it, cur.size - readerStart - 1) else it
                    }
                    val moved = ArrayList<Unit_>()
                    repeat(pull) { moved.add(0, cur.removeAt(cur.lastIndex)) }
                    page(startOf(moved.firstOrNull() ?: u, u, forced = false, closed = cur.maxOfOrNull { it.bottom } ?: curStart), moved)
                    cur.add(u)
                }
                else -> cur.add(u)
            }
            if (!u.isBlank) filled = true
            if (u.breakAfter) forceNext = true
        }
        // Nor is the last page one of them.
        if (!filled && buckets.isNotEmpty()) { buckets.last().addAll(cur); cur = ArrayList() }
        starts.add(curStart); buckets.add(cur)

        // Drop a trailing empty page: content ending exactly on a page boundary or a
        // final break-after would otherwise emit a spurious unit-less last page.
        while (buckets.size > 1 && buckets.last().isEmpty()) {
            buckets.removeAt(buckets.lastIndex); starts.removeAt(starts.lastIndex)
        }

        // The pages that show a part of each box: from the page of its first unit to that of its
        // last, or further where its own top or bottom reaches. The room at the end of a page
        // that the next page starts before is on neither (CSS Fragmentation 3, 3.1; #1216).
        val pageOfUnit = IntArray(units.size)
        buckets.forEachIndexed { p, us -> for (u in us) pageOfUnit[u.place] = p }
        val shown = HashMap<LayoutBox, IntRange>()
        fun pagesOf(b: LayoutBox): IntRange = shown.getOrPut(b) {
            val top = starts.indexOfLast { it <= b.y + EPS }.coerceAtLeast(0)
            val end = starts.indexOfLast { it < b.bottom - EPS }.coerceAtLeast(top)
            val span = spans[b] ?: return@getOrPut top..end
            minOf(top, pageOfUnit[span[0]])..maxOf(end, pageOfUnit[span[1]])
        }
        if (hiders.isNotEmpty()) placeHidden(all, hiders, buckets)

        return starts.indices.map { p ->
            val start = starts[p]; val end = start + pageContentHeight
            fun shows(b: LayoutBox) = b.y < end && b.bottom > start && p in pagesOf(b)
            // The pages fill from the top, but an absolute box that keeps its static position reads there.
            val us = buckets[p].sortedWith(compareBy<Unit_> { it.line?.readTop ?: it.image?.readTop ?: it.top }.thenBy { it.line?.readOrder ?: it.image?.readOrder ?: 0 })
            val pageLines = ArrayList<PositionedLine>()
            val pageImages = ArrayList<ImageBox>()
            for (u in us) {
                u.line?.let { if (u.holdsInner) withInner(it, pageLines, pageImages) else pageLines.add(it) }
                u.image?.let(pageImages::add)
            }
            val pageDeco = deco.filter(::shows)
            val ranks = (pageLines.map { it.paintRank } + pageImages.map { it.contentRank } + pageDeco.map { it.decoRank }).toIntArray().also { it.sort() }
            // An effect also reaches what its box holds on a page that the box itself is not on.
            fun holds(b: LayoutBox): Boolean {
                val at = ranks.asList().binarySearch(b.decoRank).let { if (it < 0) -it - 1 else it }
                return at < ranks.size && ranks[at] <= b.lastRank
            }
            PageRender(
                startY = start,
                lines = pageLines,
                images = pageImages,
                decoBoxes = pageDeco,
                pageWidth = pageWidth, pageHeight = pageHeight, margin = margin,
                vertical = vertical,
                verticalLr = verticalLr,
                linkBoxes = links.filter(::shows),
                // An embed is on the pages that its own units landed on (#41).
                embedBoxes = embeds.filter { e -> us.any { it.owner === e || e in it.chain } },
                effectBoxes = effects.filter { shows(it) || holds(it) },
                hitBoxes = hitBoxes?.filter(::shows).orEmpty(),
                canvasBox = canvasBox,
            )
        }
    }

    /**
     * [line], then the lines and block images of the inline-blocks on it that hold blocks, which
     * are part of the line's unit and land on its page (#840), the floats in their text among them (#1192).
     */
    private fun withInner(line: PositionedLine, lines: MutableList<PositionedLine>, images: MutableList<ImageBox>) {
        lines.add(line)
        fun inner(box: LayoutBox) {
            when (box) {
                is BlockBox -> for (c in box.children) inner(c)
                is TableBox -> for (r in box.rows) for (cell in r.cells) inner(cell)
                is TableRowBox -> {}
                is TextBlockBox -> for (l in box.lines) { for (a in l.asides) inner(a.box); withInner(l, lines, images) }
                is ImageBox -> images.add(box)
            }
        }
        for (b in line.blocks) inner(b)
    }

    /**
     * The box that keeps every page from showing [u], or null. That is an absolute box wholly
     * beside a page of [inlineSize] points, as a heading for screen readers at `left: -999em` is, or
     * a box that cuts what flows over and ends above the unit, as one of a pixel with such text does.
     */
    private fun hiderOf(u: Unit_, inlineSize: Double, margin: Double): LayoutBox? {
        // An absolute box inside another has a place of its own.
        val placed = u.chain.lastOrNull { it !is TextBlockBox && it.style.outOfPlace }
        for (b in u.chain) {
            // A transform may bring the box back.
            if (b is TextBlockBox) continue
            if (b.style.transform != null) return null
            if (b === placed && (b.x + b.borderBoxWidth <= EPS - margin || b.x >= inlineSize - margin - EPS)) return b
            if (b in u.cutters && (b.borderBoxHeight < HAIRLINE || u.top >= b.bottom - EPS)) return b
        }
        return null
    }

    /**
     * Puts each unit of [all] that a box hides, from [hiders], into one of the pages [buckets]: with
     * the part of its box that shows, else with the text after it in the document, else with the
     * text before it.
     */
    private fun placeHidden(all: List<Unit_>, hiders: Map<Unit_, LayoutBox>, buckets: List<MutableList<Unit_>>) {
        val pageOf = HashMap<Unit_, Int>()
        buckets.forEachIndexed { p, us -> for (u in us) pageOf[u] = p }
        // The page of the first shown unit from each place on.
        val after = arrayOfNulls<Int>(all.size)
        for (i in all.indices.reversed()) after[i] = pageOf[all[i]] ?: after.getOrNull(i + 1)
        var shown: Unit_? = null
        all.forEachIndexed { i, u ->
            val hider = hiders[u]
            val before = shown
            if (hider == null) shown = u
            else buckets[(if (before != null && hider in before.chain) pageOf[before] else null) ?: after[i] ?: before?.let { pageOf[it] } ?: 0] += u
        }
    }

    /** How many trailing units of [u]'s block to push to the next page (widows/orphans/avoid). */
    private fun pullback(u: Unit_, cur: List<Unit_>, pageContentHeight: Double): Int {
        // break-inside: avoid on a block around the unit, outermost first: the block's units on
        // this page move with it when the whole block fits a page and something precedes it here.
        for (b in u.chain) {
            // A flex or grid container keeps its items together, as break-inside: avoid does (#33, #35).
            // So does a set of columns, which fits a page whenever the layout did not split it (#34).
            val atomic = b.style.display == Display.FLEX || b.style.display == Display.GRID || b.inColumns
            if (!(b.style.breakInsideAvoid || atomic) || b is TextBlockBox) continue
            var onPage = 0
            var k = cur.lastIndex
            while (k >= 0 && b in cur[k].chain) { onPage++; k-- }
            if (onPage in 1 until cur.size && b.borderBoxHeight <= pageContentHeight) return onPage
        }
        // The layout already placed the lines of a set of columns page by page, so none moves back (#34).
        if (u.chain.any { it.inColumns }) return 0
        val line = u.line ?: return 0
        val owner = u.owner as? TextBlockBox ?: return 0
        var last = 0
        var k = cur.lastIndex
        while (k >= 0 && cur[k].owner === owner) { last++; k-- }
        val onPage = last + (0..k).count { cur[it].owner === owner }
        // With nothing before the block on the page, moving all of it would just leave the page blank.
        val canMove = onPage < cur.size

        if (owner.style.breakInsideAvoid) return if (canMove && owner.borderBoxHeight <= pageContentHeight) last else 0
        if (onPage == 0) return 0

        // CSS Fragmentation 3, 3.3: as many lines stay on this page as `orphans` says, and as many
        // go to the next as `widows` says, this line and the rest among them. When both cannot be,
        // the whole block moves (#1208).
        val pull = (owner.style.widows - (u.ownerCount - line.ownerIndex)).coerceAtLeast(0)
        val all = if (canMove) onPage else 0
        val want = if (onPage - pull >= owner.style.orphans) pull else all
        // Lines of the block beside those of others, as in two cells of a row, stay.
        return if (want <= last) want else 0
    }

    private val ComputedStyle.outOfPlace: Boolean get() = position == CssPosition.ABSOLUTE || position == CssPosition.FIXED

    /**
     * The boxes of [chain], from the root down, that cut what flows over them for what the last one holds. An absolute
     * box is cut by its containing block and those around it, not by a static box in between (CSS Overflow 3, 3).
     */
    private fun cuttersOf(chain: List<LayoutBox>): List<LayoutBox> {
        if (chain.none { it !is TextBlockBox && it.style.clipsOverflow }) return emptyList()
        val out = ArrayList<LayoutBox>()
        // The position of the box that the containing block is still to come for.
        var free: CssPosition? = null
        for (b in chain.asReversed()) {
            if (b is TextBlockBox) continue
            val s = b.style
            if (s.transform != null || free == CssPosition.ABSOLUTE && s.position != CssPosition.STATIC) free = null
            if (free == null && s.clipsOverflow) out.add(b)
            if (free == null && s.outOfPlace) free = s.position
        }
        return out
    }

    private class Unit_(
        val top: Double, bottom: Double,
        val line: PositionedLine?, val image: ImageBox?,
        val owner: LayoutBox, val ownerIndex: Int, val ownerCount: Int,
        /** The boxes around the unit, from the root down to [owner]. */
        val chain: List<LayoutBox>,
    ) {
        /** The boxes around the unit that cut it where they end. */
        val cutters: List<LayoutBox> = cuttersOf(chain)

        /** Where the unit ends, or the first box around it that cuts what flows over. */
        val bottom: Double = cutters.fold(bottom) { end, b -> minOf(end, maxOf(b.bottom, top)) }

        /** A block this unit starts forces a page break before it. */
        var breakBefore = false

        /** A block this unit ends forces a page break after it. */
        var breakAfter = false

        /** This unit starts page-tall columns, so its page starts at its top (#34). */
        var columnStart = false

        /** A block that shows nothing, which fills no page of its own. */
        var isBlank = false

        /** The place of the unit down the pages. */
        var place = 0

        /** The unit's line takes the inline-blocks on it to its page; false when they are units of their own (#840). */
        var holdsInner = true
    }

    /**
     * The lines and images under [box], in tree order, each with the boxes around it. A line and
     * the inline-blocks on it that hold blocks are one unit (#840). A line taller than
     * [pageHeight] would lose what does not fit its page, so then the lines of its inline-blocks
     * are units of their own, and its own unit is the band of its own text around its baseline.
     */
    private fun gatherUnits(box: LayoutBox, around: List<LayoutBox>, out: MutableList<Unit_>, pageHeight: Double = Double.MAX_VALUE) {
        val chain = around + box
        when (box) {
            is BlockBox -> {
                // An HTML object's document shows over its whole box, so the box is one unit, as
                // an image is, and its fallback stays on the page it starts (#41).
                if (box.embed != null) out.add(Unit_(box.y, box.bottom, null, null, box, 0, 1, chain))
                val held = out.size
                for (c in box.children) gatherUnits(c, chain, out, pageHeight)
                if (out.size == held) gatherBreak(box, chain, out)
            }
            is TableBox -> {
                val held = out.size
                for (r in box.rows) {
                    val before = out.size
                    for (cell in r.cells) gatherUnits(cell, chain + r, out, pageHeight)
                    if (out.size == before) gatherBreak(r, chain + r, out)
                }
                if (out.size == held) gatherBreak(box, chain, out)
            }
            is TableRowBox -> {}
            is TextBlockBox -> for (l in box.lines) l.owner?.let { o ->
                // A float is a unit of its own, as one beside the block is, so it moves to the next page when it does not fit (#1192).
                for (a in l.asides) gatherUnits(a.box, chain, out, pageHeight)
                if (l.blocks.isEmpty() || l.height <= pageHeight) {
                    out.add(Unit_(l.yTop, l.yTop + l.height, l, null, o, l.ownerIndex, o.lines.size, chain))
                    return@let
                }
                val baseline = l.yTop + l.ascent
                val size = l.runs.filter { it.glyphs.isNotEmpty() }.maxOfOrNull { it.fontSize } ?: 0.0
                out.add(Unit_(baseline - size, baseline + size * 0.25, l, null, o, l.ownerIndex, o.lines.size, chain).also { it.holdsInner = false })
                for (b in l.blocks) gatherUnits(b, chain, out, pageHeight)
            }
            is ImageBox -> out.add(Unit_(box.y, box.bottom, null, box, box, 0, 1, chain))
        }
    }

    /** A unit for [box], which holds none, when the book asks for a page break there. Only the flow of the page breaks it. */
    private fun gatherBreak(box: LayoutBox, chain: List<LayoutBox>, out: MutableList<Unit_>) {
        if (!box.style.breakBefore && !box.style.breakAfter) return
        if (chain.any { it !is TextBlockBox && (it.style.outOfFlow || it.inColumns) }) return
        out.add(Unit_(box.y, box.y, null, null, box, 0, 1, chain).also { it.isBlank = !decorated(box) })
    }

    /**
     * The box whose background the whole page takes: that of `html`, or of `body` when `html` has
     * none (CSS Backgrounds 3, 2.11.1 and 2.11.2; #1174). The box itself then paints none.
     */
    private fun pageBackground(root: BlockBox): LayoutBox? {
        fun named(name: String, under: BlockBox): BlockBox? {
            if (under.pageElement == name) return under
            return under.children.firstNotNullOfOrNull { c -> (c as? BlockBox)?.takeIf { it.pageElement == name || it.pageElement == null && it.source == null }?.let { named(name, it) } }
        }
        fun painted(b: BlockBox?) = b?.takeIf { it.style.visible && (it.style.backgroundColor != null || it.style.backgroundLayers.isNotEmpty()) }
        val html = named("html", root)
        return (painted(html) ?: painted(named("body", html ?: root)))?.also { it.backgroundOnPage = true }
    }

    private fun collect(
        box: LayoutBox, lines: ArrayList<PositionedLine>, images: ArrayList<ImageBox>,
        deco: ArrayList<LayoutBox>, links: ArrayList<LayoutBox>, embeds: ArrayList<LayoutBox>, effects: ArrayList<LayoutBox>,
        hits: ArrayList<LayoutBox>?,
    ) {
        if (box.linkHref != null) links.add(box)
        if (hits != null && box.source != null) hits.add(box)
        if (box.embed != null) embeds.add(box)
        if (box.hasEffects) effects.add(box)
        when (box) {
            is BlockBox -> {
                if (decorated(box)) deco.add(box)
                // A column rule paints with its block's background and border (#34).
                for (rule in box.columnRules) { rule.decoRank = box.decoRank; deco.add(rule) }
                for (c in box.children) collect(c, lines, images, deco, links, embeds, effects, hits)
            }
            is TableBox -> {
                if (decorated(box)) deco.add(box)
                for (r in box.rows) { if (decorated(r)) deco.add(r); for (cell in r.cells) collect(cell, lines, images, deco, links, embeds, effects, hits) }
            }
            is TableRowBox -> {}
            is TextBlockBox -> for (line in box.lines) {
                for (a in line.asides) collect(a.box, lines, images, deco, links, embeds, effects, hits)
                lines.add(line)
                // An inline-block that holds blocks paints and reads right after its line (#840).
                for (b in line.blocks) collect(b, lines, images, deco, links, embeds, effects, hits)
            }
            // An image paints its own background and border (CSS 2.1, 14.2, #101).
            is ImageBox -> { if (decorated(box)) deco.add(box); images.add(box) }
        }
    }

    /**
     * Sets where the lines and the block images under [box] read, from the top of the document, and
     * numbers them in the order of the document, which decides between those at one height. An
     * absolute box with no `top` or `bottom` reads whole at its static position, without its own
     * margin, so a heading moved off the page still reads before the text after it (#1170). [at] is
     * that position of the box around [box], if any. What stands side by side reads one thing after
     * the other: the columns of a block, the cells of a row, the items of a flex or grid container
     * and a float beside the text each read whole, so [at] is then the top of what holds them. So does
     * a box too low for a line, which holds text for screen readers. An absolute box with a `top` or a
     * `bottom` reads at its own height wherever it is. [next] is the first free number. Two places a
     * rounding apart are one.
     */
    private fun setReadTops(box: LayoutBox, at: Double?, next: Int = 0): Int {
        fun rounded(y: Double) = kotlin.math.floor(y * 1000 + 0.5) / 1000
        val st = box.style
        val whole = box is BlockBox &&
            (box.inColumns || st.display == Display.FLEX || st.display == Display.GRID || st.clipsOverflow && box.borderBoxHeight < st.fontSizePt) ||
            box !is TextBlockBox && st.cssFloat != CssFloat.NONE
        val placed = box !is TextBlockBox && (st.position == CssPosition.ABSOLUTE || st.position == CssPosition.FIXED) && box.staticMargin == null
        val top = at.takeIf { !placed } ?: box.staticMargin?.let { box.y - it } ?: if (whole) box.y else null
        var n = next
        when (box) {
            is BlockBox -> for (c in box.children) n = setReadTops(c, top, n)
            is TableBox -> for (r in box.rows) {
                val row = top ?: r.cells.minOfOrNull { it.y }
                for (cell in r.cells) n = setReadTops(cell, row, n)
            }
            is TableRowBox -> {}
            is TextBlockBox -> for (l in box.lines) {
                // A box that the text starts with reads before the text.
                for (a in l.asides) if (a.leads) n = setReadTops(a.box, top, n)
                l.readTop = rounded(top ?: l.yTop)
                l.readOrder = n++
                for (b in l.blocks) n = setReadTops(b, top, n)
                for (a in l.asides) if (!a.leads) n = setReadTops(a.box, top, n)
            }
            is ImageBox -> { box.readTop = rounded(top ?: box.y); box.readOrder = n++ }
        }
        return n
    }

    /**
     * Sets where the text of each block under [box] starts in the chapter's text, of which [from]
     * characters come before [box], and returns where the text goes on after it. The text counts in the
     * order of the document, not of the pages: a float moves up or down beside the text around it
     * (CSS 2.1, 9.5.1), and a page edge can cut the cells of a row, so the order in which the pages show
     * their lines changes with the font and the page (#1475). The order of the document is the box tree's,
     * where a caption below its table comes after the rows and the foot rows come last. [inFlow] says whether
     * the flow holds the box around [box].
     */
    private fun numberText(box: LayoutBox, from: Int, inFlow: Boolean = true): Int {
        val flows = inFlow && !box.style.outOfFlow
        return when (box) {
            is BlockBox -> box.children.fold(from) { at, child -> numberText(child, at, flows) }
            is TableBox -> box.rows.fold(from) { at, row -> numberText(row, at, flows) }
            is TableRowBox -> box.cells.fold(from) { at, cell -> numberText(cell, at, flows) }
            is TextBlockBox -> {
                box.textStart = from
                box.inFlow = flows
                var held = 0
                for (inner in box.inner) {
                    val start = from + inner.at + held
                    held += numberText(inner.box, start, flows) - start
                    inner.textEnd = held
                }
                from + box.sourceLength + held
            }
            is ImageBox -> from
        }
    }

    /**
     * Numbers the paint of every box and line under [root] in the order of CSS 2.1, Appendix E
     * (#172). In each stacking context: the positioned boxes with a negative `z-index`, the
     * backgrounds and borders of the blocks in tree order, the floats, the lines and block images
     * in tree order, the positioned boxes with `z-index` auto or 0, and those with a positive one.
     * A float or a positioned box paints as a whole at its place in that order, and a text block
     * always belongs to the flow of its block, whose style it shares.
     */
    private fun numberPaintOrder(root: LayoutBox) {
        var rank = 0
        fun children(b: LayoutBox): List<LayoutBox> = when (b) {
            is BlockBox -> b.children
            is TableBox -> b.rows
            is TableRowBox -> b.cells
            else -> emptyList()
        }
        // The absolute boxes that a static box with a clip holds in the document, but does not cut: they paint after it.
        val escaped = HashSet<LayoutBox>()
        fun escapesOf(clip: LayoutBox): List<LayoutBox> {
            val out = ArrayList<LayoutBox>()
            fun look(b: LayoutBox) {
                fun meet(c: LayoutBox) {
                    val s = c.style
                    when {
                        c is TextBlockBox -> for (line in c.lines) for (a in line.asides) meet(a.box)
                        s.outOfPlace -> if (escaped.add(c)) out += c
                        !s.holdsAbsolute && s.opacity >= 1.0 -> look(c)
                    }
                }
                for (c in children(b)) meet(c)
            }
            look(clip)
            return out
        }
        fun group(box: LayoutBox) {
            box.decoRank = rank++
            val negative = ArrayList<LayoutBox>()
            val zero = ArrayList<LayoutBox>()
            val positive = ArrayList<LayoutBox>()
            val blocks = ArrayList<LayoutBox>()
            val floats = ArrayList<LayoutBox>()
            val flow = ArrayList<Any>()
            fun content(b: LayoutBox) {
                if (b is TextBlockBox) flow.addAll(b.lines) else if (b is ImageBox) flow.add(b)
            }
            val moved = HashSet<LayoutBox>()
            fun walk(b: LayoutBox) {
                fun place(c: LayoutBox) {
                    fun lift(clip: LayoutBox) {
                        val s = clip.style
                        if (s.clipsOverflow && !s.holdsAbsolute && s.opacity >= 1.0) for (a in escapesOf(clip)) { moved += a; place(a) }
                    }
                    val z = c.style.zIndex ?: 0
                    if (c in escaped && c !in moved) return
                    when {
                        c is TextBlockBox -> {
                            // The floats and the absolute boxes in the text take their own layers (#1192).
                            for (line in c.lines) for (a in line.asides) place(a.box)
                            content(c)
                        }
                        c.style.position != CssPosition.STATIC -> (if (z < 0) negative else if (z > 0) positive else zero) += c
                        c.style.cssFloat != CssFloat.NONE -> { floats += c; lift(c) }
                        // An opacity below 1, like a clip of the overflow here, paints the box as one group,
                        // in the layer of a positioned box with z-index 0 (CSS Color 4, 14; #28).
                        c.hasEffects -> { zero += c; lift(c) }
                        else -> { blocks += c; content(c); walk(c) }
                    }
                }
                for (c in children(b)) place(c)
            }
            content(box)
            walk(box)
            for (c in negative.sortedBy { it.style.zIndex }) group(c)
            for (b in blocks) b.decoRank = rank++
            for (f in floats) group(f)
            for (item in flow) if (item is PositionedLine) {
                item.paintRank = rank++
                // An inline-block paints as a whole where its line does, as if it were a stacking context (Appendix E; #840).
                for (b in item.blocks) group(b)
            } else (item as ImageBox).contentRank = rank++
            for (c in zero) group(c)
            for (c in positive.sortedBy { it.style.zIndex }) group(c)
            box.lastRank = rank - 1
        }
        group(root)
    }

    private fun decorated(box: LayoutBox): Boolean {
        val s = box.style
        return !box.backgroundOnPage && (s.backgroundColor != null || s.backgroundLayers.isNotEmpty()) || s.shadows.isNotEmpty() ||
            s.borderTop.effective > 0 || s.borderRight.effective > 0 ||
            s.borderBottom.effective > 0 || s.borderLeft.effective > 0
    }

    /** How far two places may differ and still be one, in points. */
    private const val EPS = 1e-6
}
