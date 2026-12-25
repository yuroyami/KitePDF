package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.render.RgbColor

/** Keeps the scopes of a [pdfDocument] apart, so a part goes where it is written and not to a scope around it. */
@DslMarker
@Target(AnnotationTarget.CLASS)
public annotation class PdfLayoutDsl

/**
 * Writes a PDF from a description of its content, which flows down the page and on to the next one
 * by itself (#1028). For full control of a page, use [PdfBuilder].
 *
 * ```kotlin
 * val bytes = pdfDocument(title = "Invoice 1042", language = "en") {
 *     footer { page, pages -> text("Page $page of $pages", style.copy(size = 9.0, align = TextAlign.Center)) }
 *     heading(1, "Invoice 1042")
 *     row {
 *         weight(1.0) { text("Sold to\nAda Lovelace") }
 *         weight(1.0) { text("12 March 2026", style.copy(align = TextAlign.End)) }
 *     }
 *     table(3.0, 1.0) {
 *         header("Item", "Price")
 *         for (item in items) row(item.name, item.price)
 *     }
 * }
 * ```
 *
 * The document is tagged, so a screen reader finds its headings, lists, tables and pictures, and its
 * headings make the outline. PDF/UA asks for an XMP packet too, which [PdfEditor.setXmpMetadata] sets
 * on the finished document. Lengths are in points, 1/72 of an inch. [margin] is the white edge on all
 * four sides, and [style] the text style that everything starts from.
 */
public fun pdfDocument(
    size: KitePaperSize = KitePaperSize.A4,
    margin: Double = 56.0,
    style: PdfTextStyle = PdfTextStyle(),
    title: String? = null,
    author: String? = null,
    language: String? = null,
    content: PdfDocumentScope.() -> Unit,
): ByteArray {
    require(margin >= 0.0 && 2 * margin < minOf(size.width, size.height)) { "A margin of $margin leaves nothing of a page of ${size.width} by ${size.height}" }
    val textStyle = if (style.language == null) style.copy(language = language) else style
    val document = PdfDocumentScope(textStyle).apply(content)
    val width = size.width - 2 * margin

    fun edge(part: PdfDocumentScope.Edge?, page: Int, pages: Int): Piece? = part?.let { edge ->
        PdfLayoutScope(textStyle).also { edge.content(it, page, pages) }.node().lay(width, size.height / 3, fresh = true)
    }
    // The room for the header and the footer is that of the first page.
    val header = edge(document.header, 1, 1)?.let { it.height + EDGE_GAP } ?: 0.0
    val footer = edge(document.footer, 1, 1)?.let { it.height + EDGE_GAP } ?: 0.0
    val room = size.height - 2 * margin - header - footer
    require(room > 0.0) { "The header and the footer leave no room on the page" }

    val pieces = ArrayList<Piece>()
    var rest: LayoutNode? = document.node()
    while (rest != null) {
        val piece = checkNotNull(rest.lay(width, room, fresh = true)) { "A part of the document fits no page" }
        pieces += piece
        rest = piece.rest
    }

    val builder = PdfBuilder()
    language?.let(builder::language)
    if (title != null || author != null) builder.setInfo(title = title, author = author)
    val bookmarks = ArrayList<LayoutPage.Bookmark>()
    for ((i, piece) in pieces.withIndex()) {
        val out = builder.newPageContent()
        val page = LayoutPage(out, i, tagged = true, bookmarks)
        document.background?.let { draw -> page.decoration { save(); draw(size.width, size.height); restore() } }
        edge(document.header, i + 1, pieces.size)?.let { page.decoration { it.draw(page, margin, size.height - margin) } }
        piece.draw(page, margin, size.height - margin - header)
        edge(document.footer, i + 1, pieces.size)?.let { page.decoration { it.draw(page, margin, margin + footer - EDGE_GAP) } }
        builder.addPage(size.width, size.height, out)
    }
    outlineOf(bookmarks).takeIf { it.isNotEmpty() }?.let { builder.outline(it) }
    return builder.build()
}

/** The white between the header or the footer and the content. */
private const val EDGE_GAP = 14.0

/**
 * The faces of one design. The three families of the standard fonts need no file and have the
 * characters of Western European languages. For other languages, and for a document that must look the
 * same everywhere, load the files of a font; a face that is left out is drawn in [regular].
 */
public class PdfFontFamily private constructor(private val faces: List<ShapedFont?>, private val standard: List<StandardFont>) {
    public constructor(regular: ShapedFont, bold: ShapedFont? = null, italic: ShapedFont? = null, boldItalic: ShapedFont? = null) :
        this(listOf(regular, bold ?: regular, italic ?: regular, boldItalic ?: bold ?: italic ?: regular), HELVETICA)

    internal fun shaped(bold: Boolean, italic: Boolean): ShapedFont? = faces.getOrNull(index(bold, italic))
    internal fun standard(bold: Boolean, italic: Boolean): StandardFont = standard[index(bold, italic)]
    private fun index(bold: Boolean, italic: Boolean) = (if (bold) 1 else 0) + (if (italic) 2 else 0)

    public companion object {
        public val Helvetica: PdfFontFamily = PdfFontFamily(emptyList(), HELVETICA)
        public val Times: PdfFontFamily = PdfFontFamily(
            emptyList(), listOf(StandardFont.TimesRoman, StandardFont.TimesBold, StandardFont.TimesItalic, StandardFont.TimesBoldItalic),
        )
        public val Courier: PdfFontFamily = PdfFontFamily(
            emptyList(), listOf(StandardFont.Courier, StandardFont.CourierBold, StandardFont.CourierOblique, StandardFont.CourierBoldOblique),
        )
    }
}

private val HELVETICA = listOf(StandardFont.Helvetica, StandardFont.HelveticaBold, StandardFont.HelveticaOblique, StandardFont.HelveticaBoldOblique)

/**
 * How text looks in a [pdfDocument]. [lineHeight] is a multiple of [size]. [language] is a BCP 47 tag
 * and picks the hyphenation, which [hyphenate] turns on.
 */
public class PdfTextStyle(
    public val size: Double = 11.0,
    public val family: PdfFontFamily = PdfFontFamily.Helvetica,
    public val bold: Boolean = false,
    public val italic: Boolean = false,
    public val color: RgbColor = RgbColor.BLACK,
    public val align: TextAlign = TextAlign.Start,
    public val lineHeight: Double = 1.35,
    public val underline: Boolean = false,
    public val language: String? = null,
    public val hyphenate: Boolean = false,
) {
    init {
        require(size > 0.0 && lineHeight > 0.0) { "Text of size $size with lines $lineHeight high has no height" }
    }

    /** This style with the values that you name changed. */
    public fun copy(
        size: Double = this.size,
        family: PdfFontFamily = this.family,
        bold: Boolean = this.bold,
        italic: Boolean = this.italic,
        color: RgbColor = this.color,
        align: TextAlign = this.align,
        lineHeight: Double = this.lineHeight,
        underline: Boolean = this.underline,
        language: String? = this.language,
        hyphenate: Boolean = this.hyphenate,
    ): PdfTextStyle = PdfTextStyle(size, family, bold, italic, color, align, lineHeight, underline, language, hyphenate)
}

/**
 * Parts one below the other, [PdfDocumentScope] for a whole document. Each call adds one. [style] is
 * the text style of the parts that name none.
 */
@PdfLayoutDsl
public open class PdfLayoutScope internal constructor(public val style: PdfTextStyle, private val spacing: Double = 8.0) {
    internal val parts = ArrayList<LayoutNode>()

    internal fun node(): LayoutNode = ColumnNode(parts.toList(), spacing)

    /** A paragraph, which wraps and goes on over a page. A line feed starts a new line. [link] is an address that it opens. */
    public fun text(text: String, style: PdfTextStyle = this.style, link: String? = null) {
        parts += TaggedNode(TextNode(TextLines(text, style), link), TagHandle(PdfTag.P))
    }

    /** A heading of [level] 1 to 6, which stays with what follows it and makes a bookmark. */
    public fun heading(level: Int, text: String, style: PdfTextStyle = headingStyle(level)) {
        require(level in 1..6) { "A heading has a level from 1 to 6, not $level" }
        val tag = listOf(PdfTag.H1, PdfTag.H2, PdfTag.H3, PdfTag.H4, PdfTag.H5, PdfTag.H6)[level - 1]
        parts += BookmarkNode(TaggedNode(TextNode(TextLines(text, style), null, keepWithNext = true), TagHandle(tag)), level, text.replace('\n', ' '))
    }

    private fun headingStyle(level: Int): PdfTextStyle =
        style.copy(size = style.size * (HEADING_SIZES.getOrNull(level - 1) ?: 1.0), bold = true, lineHeight = 1.2)

    /**
     * A picture at [width] by [height] points. With one of them the other follows the picture, and with
     * none a pixel is 1/96 of an inch. It is made smaller where it is wider than its place or higher
     * than the page. [alt] says in words what it shows; leave it null only for a decoration.
     */
    public fun image(image: PdfImage, alt: String?, width: Double? = null, height: Double? = null, align: TextAlign = TextAlign.Start) {
        val ratio = image.height.toDouble() / image.width
        val w = width ?: height?.let { it / ratio } ?: (image.width * 0.75)
        val h = height ?: (w * ratio)
        require(w > 0.0 && h > 0.0) { "A picture of $w by $h points shows nothing" }
        parts += DrawingNode(w, h, align, alt, fill = false) { x, y, dw, dh -> drawImage(image, x, y, dw, dh) }
    }

    /**
     * A drawing over the whole width and [height] points high, such as a chart. [draw] gets the width
     * and the height, with the origin in the lower left corner. [alt] is as for [image].
     */
    public fun canvas(height: Double, alt: String?, draw: ContentStreamBuilder.(width: Double, height: Double) -> Unit) {
        require(height > 0.0) { "A canvas $height points high shows nothing" }
        parts += DrawingNode(1.0, height, TextAlign.Start, alt, fill = true) { x, y, w, h ->
            save()
            transform(1.0, 0.0, 0.0, 1.0, x, y)
            draw(w, h)
            restore()
        }
    }

    /** White space, on top of the space between any two parts. */
    public fun spacer(height: Double) {
        parts += SpacerNode(height)
    }

    /** A line over the whole width. */
    public fun divider(color: RgbColor = RgbColor.gray(0.75), thickness: Double = 0.75) {
        parts += DrawingNode(1.0, thickness, TextAlign.Start, null, fill = true) { x, y, w, h ->
            setFillRgb(color.r, color.g, color.b)
            rectangle(x, y, w, h).fill()
        }
    }

    /** What follows starts on a new page. */
    public fun pageBreak() {
        parts += PageBreakNode
    }

    /** Parts one below the other with [spacing] between them, in a frame when [padding], [background] or [border] ask for one. */
    public fun column(
        spacing: Double = 8.0,
        padding: Double = 0.0,
        background: RgbColor? = null,
        border: RgbColor? = null,
        borderWidth: Double = 0.75,
        style: PdfTextStyle = this.style,
        content: PdfLayoutScope.() -> Unit,
    ) {
        val node = PdfLayoutScope(style, spacing).apply(content).node()
        parts += if (padding == 0.0 && background == null && border == null) node else FrameNode(node, padding, background, border, borderWidth)
    }

    /** Parts side by side, with [spacing] between them. */
    public fun row(spacing: Double = 12.0, content: PdfRowScope.() -> Unit) {
        parts += RowNode(PdfRowScope(style).apply(content).cells, spacing)
    }

    /** What [content] adds stays on one page, unless it is higher than a page. */
    public fun keepTogether(content: PdfLayoutScope.() -> Unit) {
        parts += KeepNode(PdfLayoutScope(style, spacing).apply(content).node())
    }

    /** A list with a bullet before each item. */
    public fun bulletList(vararg texts: String) {
        list("\u2022") { for (line in texts) item { text(line) } }
    }

    /** A list with a number before each item. */
    public fun numberedList(vararg texts: String) {
        list(null) { for (line in texts) item { text(line) } }
    }

    /**
     * A list whose items hold any parts, with [marker] before each one, or its number when that is null.
     * The items stand [indent] points in, or further where the widest marker needs it.
     */
    public fun list(marker: String?, indent: Double = 18.0, spacing: Double = 4.0, content: PdfListScope.() -> Unit) {
        val contents = PdfListScope(style).apply(content).items
        val labels = contents.indices.map { i -> TextLines(marker ?: "${i + 1}.", style.copy(align = TextAlign.Start)) }
        val room = maxOf(indent, (labels.maxOfOrNull { it.naturalWidth() } ?: 0.0) + style.size * 0.3)
        val items = contents.mapIndexed { i, item ->
            val label = TaggedNode(TextNode(labels[i], null), TagHandle(PdfTag.Lbl))
            val row = RowNode(listOf(RowCell(label, room, null), RowCell(TaggedNode(item, TagHandle(PdfTag.LBody)), null, 1.0)), 0.0)
            TaggedNode(row, TagHandle(PdfTag.LI))
        }
        parts += TaggedNode(ColumnNode(items, spacing), TagHandle(PdfTag.L))
    }

    /**
     * A table with one column for each of [columns], which share the width by these weights. A page
     * break falls between two rows where it can, and the header comes again on each page.
     */
    public fun table(
        vararg columns: Double,
        padding: Double = 5.0,
        border: RgbColor? = RgbColor.gray(0.75),
        headerBackground: RgbColor? = RgbColor.gray(0.93),
        content: PdfTableScope.() -> Unit,
    ) {
        require(columns.isNotEmpty() && columns.all { it > 0.0 }) { "A table has one column or more, each with a weight above 0" }
        val scope = PdfTableScope(style, columns.toList(), RowNode.Grid(padding, null, border, 0.5), RowNode.Grid(padding, headerBackground, border, 0.5)).apply(content)
        parts += TaggedNode(TableNode(scope.header, ColumnNode(scope.rows, 0.0)), TagHandle(PdfTag.Table))
    }
}

private val HEADING_SIZES = listOf(2.0, 1.5, 1.25, 1.1, 1.0, 0.9)

/** The content of a [pdfDocument] and what each of its pages repeats. */
public class PdfDocumentScope internal constructor(style: PdfTextStyle) : PdfLayoutScope(style) {
    internal class Edge(val content: PdfLayoutScope.(page: Int, pages: Int) -> Unit)

    internal var header: Edge? = null
    internal var footer: Edge? = null
    internal var background: (ContentStreamBuilder.(width: Double, height: Double) -> Unit)? = null

    /**
     * The top of each page, which gets the number of the page, from 1, and of all pages. A screen reader
     * passes over it, so a heading there makes no bookmark. PDF/UA allows no link in it.
     */
    public fun header(content: PdfLayoutScope.(page: Int, pages: Int) -> Unit) {
        header = Edge(content)
    }

    /** As [header], at the bottom of each page. */
    public fun footer(content: PdfLayoutScope.(page: Int, pages: Int) -> Unit) {
        footer = Edge(content)
    }

    /** Draws behind the content of each page, such as a letterhead. It gets the size of the page, with the origin in its lower left corner. */
    public fun pageBackground(draw: ContentStreamBuilder.(width: Double, height: Double) -> Unit) {
        background = draw
    }
}

/** The cells of a [PdfLayoutScope.row]. */
@PdfLayoutDsl
public class PdfRowScope internal constructor(public val style: PdfTextStyle) {
    internal val cells = ArrayList<RowCell>()

    /** A cell that takes a share of the width that the other cells leave, by its [weight]. */
    public fun weight(weight: Double, content: PdfLayoutScope.() -> Unit) {
        require(weight > 0.0) { "A cell of weight $weight has no width" }
        cells += RowCell(PdfLayoutScope(style).apply(content).node(), null, weight)
    }

    /** A cell [width] points wide. */
    public fun width(width: Double, content: PdfLayoutScope.() -> Unit) {
        require(width > 0.0) { "A cell $width points wide shows nothing" }
        cells += RowCell(PdfLayoutScope(style).apply(content).node(), width, null)
    }

    /** A cell as wide as its content needs. */
    public fun cell(content: PdfLayoutScope.() -> Unit) {
        cells += RowCell(PdfLayoutScope(style).apply(content).node(), null, null)
    }
}

/** The items of a [PdfLayoutScope.list]. */
@PdfLayoutDsl
public class PdfListScope internal constructor(public val style: PdfTextStyle) {
    internal val items = ArrayList<LayoutNode>()

    /** An item, which holds any parts. */
    public fun item(content: PdfLayoutScope.() -> Unit) {
        items += PdfLayoutScope(style, spacing = 4.0).apply(content).node()
    }
}

/** The rows of a [PdfLayoutScope.table]. */
@PdfLayoutDsl
public class PdfTableScope internal constructor(
    public val style: PdfTextStyle, private val columns: List<Double>, private val grid: RowNode.Grid, private val headerGrid: RowNode.Grid,
) {
    internal var header: LayoutNode? = null
    internal val rows = ArrayList<LayoutNode>()

    /** How the text of each column stands, from the first; a column without one follows [style]. */
    public var align: List<TextAlign> = emptyList()

    /** The names of the columns, in bold. */
    public fun header(vararg cells: String) {
        header = rowOf(PdfTag.TH, headerGrid, cells.map { text -> { style: PdfTextStyle -> PdfLayoutScope(style.copy(bold = true)).apply { text(text) }.node() } })
    }

    /** A row of texts, one for each column. */
    public fun row(vararg cells: String) {
        rows += rowOf(PdfTag.TD, grid, cells.map { text -> { style: PdfTextStyle -> PdfLayoutScope(style).apply { text(text) }.node() } })
    }

    /** A row whose cells hold any parts. */
    public fun row(content: PdfCellScope.() -> Unit) {
        rows += rowOf(PdfTag.TD, grid, PdfCellScope().apply(content).cells.map { cell -> { style: PdfTextStyle -> PdfLayoutScope(style).apply(cell).node() } })
    }

    private fun rowOf(tag: PdfTag, grid: RowNode.Grid, cells: List<(PdfTextStyle) -> LayoutNode>): LayoutNode {
        require(cells.size <= columns.size) { "The row has ${cells.size} cells and the table ${columns.size} columns" }
        // Whole on a page where one can hold it.
        val row = TaggedNode(
            RowNode(
                columns.mapIndexed { i, weight ->
                    val cell = cells.getOrNull(i)?.invoke(align.getOrNull(i)?.let { style.copy(align = it) } ?: style) ?: SpacerNode(0.0)
                    RowCell(TaggedNode(cell, TagHandle(tag)), null, weight)
                },
                0.0, grid,
            ),
            TagHandle(PdfTag.TR),
        )
        return KeepNode(row)
    }
}

/** The cells of one row of a [PdfTableScope]. */
@PdfLayoutDsl
public class PdfCellScope internal constructor() {
    internal val cells = ArrayList<PdfLayoutScope.() -> Unit>()

    /** The next cell of the row, from the first column on, which holds any parts. */
    public fun cell(content: PdfLayoutScope.() -> Unit) {
        cells += content
    }
}
