package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.document.BundledHyphenation

/** The page that the parts of a [pdfDocument] draw on. [tagged] is false in what a screen reader passes over. */
internal class LayoutPage(val out: ContentStreamBuilder, val index: Int, var tagged: Boolean, val bookmarks: MutableList<Bookmark>) {
    class Bookmark(val level: Int, val title: String, val page: Int, val top: Double)

    inline fun decoration(crossinline draw: ContentStreamBuilder.() -> Unit) {
        if (!tagged) { out.draw(); return }
        tagged = false
        out.artifact { draw() }
        tagged = true
    }
}

/** What a part shows on one page: [height] points of it, and the [rest] for the next page, or null. */
internal class Piece(val height: Double, val rest: LayoutNode?, val draw: (page: LayoutPage, x: Double, top: Double) -> Unit)

/** A part of a document that lays itself out from the top of the room it gets, and goes on where a page ends (#1028). */
internal abstract class LayoutNode {
    /**
     * What fits [room] points of height at [width], or null when nothing does and the next page has
     * more room. On a [fresh] page nothing more comes, so a part that is too high draws what it can.
     */
    abstract fun lay(width: Double, room: Double, fresh: Boolean): Piece?

    /** A heading, which does not stay alone at the end of a page. */
    open val keepWithNext: Boolean get() = false

    /** The width that the part takes when it can have any, for a cell of a row that asks for no width. */
    open fun naturalWidth(): Double = 0.0
}

/** An element of the structure that a part draws into, page after page. */
internal class TagHandle(val tag: PdfTag, val alt: String? = null, val attributes: PdfTagAttributes? = null) {
    private var element: PdfTaggedElement? = null

    fun within(page: LayoutPage, attributes: PdfTagAttributes? = this.attributes, draw: () -> Unit) {
        if (!page.tagged) { draw(); return }
        val made = element
        if (made != null) page.out.continued(made) { draw() }
        else element = page.out.tagged(tag, alt = alt, attributes = attributes) { draw() }
    }
}

internal class TaggedNode(private val child: LayoutNode, private val handle: TagHandle) : LayoutNode() {
    override val keepWithNext: Boolean get() = child.keepWithNext
    override fun naturalWidth(): Double = child.naturalWidth()
    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        val piece = child.lay(width, room, fresh) ?: return null
        return Piece(piece.height, piece.rest?.let { TaggedNode(it, handle) }) { page, x, top -> handle.within(page) { piece.draw(page, x, top) } }
    }
}

/** Text in one style, broken into lines once for each width. */
internal class TextLines(private val text: String, val style: PdfTextStyle) {
    class Line(val text: String, val rightToLeft: Boolean, val endsParagraph: Boolean)

    private val shaped: ShapedFont? = style.family.shaped(style.bold, style.italic)
    private val standard: StandardFont = style.family.standard(style.bold, style.italic)
    private var width = Double.NaN
    private var lines: List<Line> = emptyList()

    val lineHeight: Double get() = style.lineHeight * style.size
    private val ascent get() = (shaped?.shaper?.ascent ?: 750.0) * style.size / 1000.0
    private val descent get() = (shaped?.shaper?.descent ?: 220.0) * style.size / 1000.0

    private fun measure(s: String, rtl: Boolean): Double =
        shaped?.shaper?.shape(s, rtl, style.language)?.let { it.width * style.size / 1000.0 } ?: standard.stringWidth(s, style.size)

    private fun rightToLeft(s: String): Boolean = shaped != null && Bidi.baseLevel(codePoints(s)) == 1

    fun naturalWidth(): Double = text.split('\n').maxOf { measure(it, rightToLeft(it)) } + 0.01

    fun at(width: Double): List<Line> {
        if (width == this.width) return lines
        val hyphenator = style.language?.takeIf { style.hyphenate }?.let {
            BundledHyphenation.ensure()
            Hyphenator.forLanguage(it)
        }
        lines = text.replace("\r\n", "\n").replace('\t', ' ').split('\n').flatMap { para ->
            val rtl = rightToLeft(para)
            val broken = breakLines(para, width.coerceAtLeast(1.0), hyphenator) { measure(it, rtl) }
            broken.mapIndexed { i, line -> Line(line.text, rtl, i == broken.lastIndex) }
        }
        this.width = width
        return lines
    }

    fun draw(out: ContentStreamBuilder, line: Line, x: Double, top: Double, width: Double, link: String?) {
        val baseline = top - (lineHeight - ascent - descent) / 2 - ascent
        val own = measure(line.text, line.rightToLeft)
        val extra = (width - own).coerceAtLeast(0.0)
        val start = if (line.rightToLeft) extra else 0.0
        val justified = style.align == TextAlign.Justify && !line.endsParagraph && ' ' in line.text
        val offset = when (style.align) {
            TextAlign.Left -> 0.0
            TextAlign.Right -> extra
            TextAlign.Center -> extra / 2
            TextAlign.Start -> start
            TextAlign.End -> extra - start
            TextAlign.Justify -> if (justified) 0.0 else start
        }
        out.setFillRgb(style.color.r, style.color.g, style.color.b)
        val left = x + offset
        if (line.text.isNotEmpty()) {
            if (shaped != null) {
                out.drawLine(shaped, style.size, left, baseline, shaped.shaper.shape(line.text, line.rightToLeft, style.language), if (justified) extra * 1000.0 / style.size else 0.0)
            } else {
                val spacing = if (justified) extra / line.text.count { it == ' ' } else 0.0
                out.beginText()
                out.setFont(standard, style.size)
                if (spacing != 0.0) out.setWordSpacing(spacing)
                out.moveText(left, baseline)
                out.showText(line.text)
                if (spacing != 0.0) out.setWordSpacing(0.0)
                out.endText()
            }
        }
        val drawn = if (justified) width else own
        if (style.underline && drawn > 0.0) out.rectangle(left, baseline - style.size * 0.12, drawn, style.size * 0.05).fill()
        if (link != null && drawn > 0.0) out.link(KiteRectangle(left, baseline - descent, left + drawn, baseline + ascent), link)
    }
}

internal class TextNode(
    private val lines: TextLines,
    private val link: String?,
    private val from: Int = 0,
    override val keepWithNext: Boolean = false,
    private val linkTag: TagHandle? = link?.let { TagHandle(PdfTag.Link, attributes = null) },
) : LayoutNode() {
    override fun naturalWidth(): Double = lines.naturalWidth()

    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        val all = lines.at(width)
        val left = all.size - from
        val height = lines.lineHeight
        var fit = ((room + 0.001) / height).toInt().coerceAtMost(left)
        if (fit < left) {
            // Two lines at least stay together at the end of a page and at the top of the next (CSS 2.1, 13.3.2).
            if (left - fit < 2) fit = left - 2
            if (fit < 2) {
                if (!fresh) return null
                fit = 1
            }
        }
        val to = from + fit
        val rest = if (to < all.size) TextNode(lines, link, to, keepWithNext, linkTag) else null
        return Piece(fit * height, rest) { page, x, top ->
            val draw = { for (i in from until to) lines.draw(page.out, all[i], x, top - (i - from) * height, width, link) }
            if (linkTag != null) linkTag.within(page, draw = draw) else draw()
        }
    }
}

internal class SpacerNode(private val height: Double) : LayoutNode() {
    override fun lay(width: Double, room: Double, fresh: Boolean): Piece = Piece(minOf(height, room), null) { _, _, _ -> }
}

/** Ends the page, unless nothing stands on it. */
internal object PageBreakNode : LayoutNode() {
    override fun lay(width: Double, room: Double, fresh: Boolean): Piece = Piece(0.0, null) { _, _, _ -> }
}

internal class ColumnNode(private val children: List<LayoutNode>, private val spacing: Double) : LayoutNode() {
    override fun naturalWidth(): Double = children.maxOfOrNull { it.naturalWidth() } ?: 0.0

    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        class Placed(val piece: Piece, val at: Double, val keep: Boolean)

        val placed = ArrayList<Placed>()
        var y = 0.0
        var i = 0
        var rest: List<LayoutNode>? = null
        while (i < children.size) {
            val child = children[i]
            if (child === PageBreakNode) {
                i++
                if (placed.isEmpty() && fresh) continue
                rest = children.subList(i, children.size)
                break
            }
            val gap = if (placed.isEmpty()) 0.0 else spacing
            val alone = fresh && placed.isEmpty()
            val piece = if (room - y - gap <= 0.0 && !alone) null else child.lay(width, room - y - gap, alone)
            if (piece == null) {
                // A heading goes to the next page with what it heads.
                var keep = placed.size
                while (keep > 0 && placed[keep - 1].keep) keep--
                if (keep == 0 && fresh) keep = placed.size
                while (placed.size > keep) { placed.removeAt(placed.lastIndex); i-- }
                if (placed.isEmpty()) return null
                rest = children.subList(i, children.size)
                break
            }
            placed += Placed(piece, y + gap, child.keepWithNext)
            y += gap + piece.height
            i++
            if (piece.rest != null) {
                rest = listOf<LayoutNode>(piece.rest) + children.subList(i, children.size)
                break
            }
        }
        val height = placed.lastOrNull()?.let { it.at + it.piece.height } ?: 0.0
        return Piece(height, rest?.takeIf { it.isNotEmpty() }?.let { ColumnNode(it, spacing) }) { page, x, top ->
            for (p in placed) p.piece.draw(page, x, top - p.at)
        }
    }
}

/** [child] in a frame. Where a page ends inside it, each part has a frame of its own. */
internal class FrameNode(
    private val child: LayoutNode, private val padding: Double, private val background: RgbColor?, private val border: RgbColor?, private val borderWidth: Double,
) : LayoutNode() {
    override fun naturalWidth(): Double = child.naturalWidth() + 2 * padding

    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        if (room <= 2 * padding && !fresh) return null
        val inner = child.lay((width - 2 * padding).coerceAtLeast(1.0), (room - 2 * padding).coerceAtLeast(1.0), fresh) ?: return null
        val height = inner.height + 2 * padding
        return Piece(height, inner.rest?.let { FrameNode(it, padding, background, border, borderWidth) }) { page, x, top ->
            if (background != null || border != null) page.decoration { frame(x, top, width, height, background, border, borderWidth) }
            inner.draw(page, x + padding, top - padding)
        }
    }
}

private fun ContentStreamBuilder.frame(x: Double, top: Double, width: Double, height: Double, background: RgbColor?, border: RgbColor?, borderWidth: Double) {
    if (background != null) {
        setFillRgb(background.r, background.g, background.b)
        rectangle(x, top - height, width, height).fill()
    }
    if (border != null && borderWidth > 0.0) {
        setStrokeRgb(border.r, border.g, border.b)
        setLineWidth(borderWidth)
        rectangle(x + borderWidth / 2, top - height + borderWidth / 2, width - borderWidth, height - borderWidth).stroke()
    }
}

/** A cell of a row: [width] points wide, or a share of what the others leave, or as wide as its content when both are null. */
internal class RowCell(val node: LayoutNode, val width: Double?, val weight: Double?)

/** Parts side by side. With [grid] each cell stands in a frame as high as the row. */
internal class RowNode(private val cells: List<RowCell>, private val spacing: Double, private val grid: Grid? = null) : LayoutNode() {
    class Grid(val padding: Double, val background: RgbColor?, val border: RgbColor?, val borderWidth: Double)

    override fun naturalWidth(): Double =
        cells.sumOf { it.width ?: (it.node.naturalWidth() + 2 * (grid?.padding ?: 0.0)) } + spacing * (cells.size - 1).coerceAtLeast(0)

    private fun widths(width: Double): List<Double> {
        val room = (width - spacing * (cells.size - 1)).coerceAtLeast(0.0)
        val set = cells.sumOf { it.width ?: 0.0 }
        val free = (room - set).coerceAtLeast(0.0)
        val taken = arrayOfNulls<Double>(cells.size)
        val open = cells.indices.filter { cells[it].width == null }
        for (i in cells.indices) taken[i] = cells[i].width?.let { if (set > room) it * room / set else it }
        // A cell with a weight takes what is left, but for its content no less than an even share.
        var ownWidth = 0.0
        if (open.any { cells[it].weight == null }) {
            val wanted = open.associateWith { i -> cells[i].node.naturalWidth().let { if (cells[i].weight != null) minOf(it, free / open.size) else it } }
            if (wanted.values.sum() <= free) for (i in open) taken[i] = wanted.getValue(i)
            else {
                // The narrow cells keep their width, and the others share the rest evenly.
                var left = free
                open.sortedBy { wanted.getValue(it) }.forEachIndexed { k, i -> taken[i] = minOf(wanted.getValue(i), left / (open.size - k)).also { left -= it } }
            }
            ownWidth = open.sumOf { i -> if (cells[i].weight == null) taken[i]!! else 0.0 }
        }
        val weights = cells.sumOf { it.weight ?: 0.0 }
        return cells.mapIndexed { i, cell -> if (cell.width != null || cell.weight == null) taken[i]!! else (free - ownWidth).coerceAtLeast(0.0) * cell.weight / weights }
    }

    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        val widths = widths(width)
        val pad = grid?.padding ?: 0.0
        if (room <= 2 * pad && !fresh) return null
        val pieces = cells.mapIndexed { i, cell ->
            cell.node.lay((widths[i] - 2 * pad).coerceAtLeast(1.0), (room - 2 * pad).coerceAtLeast(1.0), fresh) ?: return null
        }
        val height = (pieces.maxOfOrNull { it.height } ?: 0.0) + 2 * pad
        val rest = if (pieces.all { it.rest == null }) null else
            RowNode(cells.indices.map { i -> RowCell(pieces[i].rest ?: SpacerNode(0.0), widths[i], null) }, spacing, grid)
        return Piece(height, rest) { page, x, top ->
            var at = x
            for ((i, piece) in pieces.withIndex()) {
                if (grid != null && (grid.background != null || grid.border != null)) {
                    val left = at
                    page.decoration { frame(left, top, widths[i], height, grid.background, grid.border, grid.borderWidth) }
                }
                piece.draw(page, at + pad, top - pad)
                at += widths[i] + spacing
            }
        }
    }
}

/** Rows under a [header] that each page repeats. */
internal class TableNode(private val header: LayoutNode?, private val rows: ColumnNode, private val continues: Boolean = false) : LayoutNode() {
    override fun naturalWidth(): Double = maxOf(header?.naturalWidth() ?: 0.0, rows.naturalWidth())

    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        val head = header?.lay(width, room, fresh = true)
        // A header that leaves no room for a row does not repeat.
        if (head != null && (head.rest != null || head.height > room / 2)) {
            if (!fresh) return null
            return ColumnNode(if (continues) listOf(rows) else listOf(header, rows), 0.0).lay(width, room, fresh)
        }
        val above = head?.height ?: 0.0
        val body = rows.lay(width, room - above, fresh = false) ?: (if (fresh) rows.lay(width, room - above, fresh = true) else null) ?: return null
        return Piece(above + body.height, body.rest?.let { TableNode(header, it as ColumnNode, continues = true) }) { page, x, top ->
            if (head != null) if (continues) page.decoration { head.draw(page, x, top) } else head.draw(page, x, top)
            body.draw(page, x, top - above)
        }
    }
}

/** A part of a size of its own, which moves to the next page when it does not fit and is made smaller when no page can hold it. */
internal class DrawingNode(
    private val ownWidth: Double, private val ownHeight: Double, private val align: TextAlign, private val alt: String?, private val fill: Boolean,
    private val draw: ContentStreamBuilder.(x: Double, y: Double, width: Double, height: Double) -> Unit,
) : LayoutNode() {
    override fun naturalWidth(): Double = ownWidth

    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        val fitted = if (fill) 1.0 else minOf(1.0, width / ownWidth)
        if (ownHeight * fitted > room + 0.001 && !fresh) return null
        val scale = minOf(fitted, maxOf(room, 1.0) / ownHeight)
        val w = if (fill) width else ownWidth * scale
        val h = ownHeight * scale
        val offset = when (align) {
            TextAlign.Right, TextAlign.End -> width - w
            TextAlign.Center -> (width - w) / 2
            else -> 0.0
        }
        return Piece(h, null) { page, x, top ->
            val left = x + offset
            if (alt == null) page.decoration { draw(left, top - h, w, h) }
            else TagHandle(PdfTag.Figure, alt).within(page, PdfTagAttributes(bounds = KiteRectangle(left, top - h, left + w, top))) { page.out.draw(left, top - h, w, h) }
        }
    }
}

/** [child] whole on one page, where a page can hold it. */
internal class KeepNode(private val child: LayoutNode) : LayoutNode() {
    override fun naturalWidth(): Double = child.naturalWidth()
    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? = child.lay(width, room, fresh)?.takeIf { it.rest == null || fresh }
}

/** [child] with a bookmark to the place where it starts. */
internal class BookmarkNode(private val child: LayoutNode, private val level: Int, private val title: String) : LayoutNode() {
    override val keepWithNext: Boolean get() = child.keepWithNext
    override fun naturalWidth(): Double = child.naturalWidth()
    override fun lay(width: Double, room: Double, fresh: Boolean): Piece? {
        val piece = child.lay(width, room, fresh) ?: return null
        return Piece(piece.height, piece.rest) { page, x, top ->
            // A heading that each page repeats, as in its header, is no part of the outline.
            if (page.tagged) page.bookmarks += LayoutPage.Bookmark(level, title, page.index, top)
            piece.draw(page, x, top)
        }
    }
}

/** The bookmarks of a document, each under the last one of a higher level before it. */
internal fun outlineOf(bookmarks: List<LayoutPage.Bookmark>): List<PdfOutlineItem> {
    var i = 0
    fun under(level: Int): List<PdfOutlineItem> {
        val out = ArrayList<PdfOutlineItem>()
        while (i < bookmarks.size && bookmarks[i].level > level) {
            val b = bookmarks[i++]
            out += PdfOutlineItem(b.title, pageIndex = b.page, top = b.top, children = under(b.level))
        }
        return out
    }
    return under(0)
}
