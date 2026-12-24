package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver

/** A picture of 400 by 300 pixels, 300 by 225 points, with the attributes [attrs]. */
internal fun picture(attrs: String = "") = """<svg width="400" viewBox="0 0 400 300" $attrs><rect width="9" height="9"/></svg>"""

/** The box tree of [html] laid out in a column [width] wide on a page [height] tall. */
internal fun layoutOf(html: String, css: String = "", width: Double = 300.0, height: Double = 600.0, reflow: Boolean = true): BlockBox {
    val rules = CssParser.parse(css, Origin.AUTHOR)
    val root = BoxBuilder(StyleResolver(rules, 12.0, width, refHeightPt = height)) { it }.build(HtmlParser.parse(html))
    BoxLayout(maxImageHeight = 10_000.0, fitToWidth = reflow).layout(root, width, height)
    return root
}

/** Every box under this one in the order of the tree, the ones in the text of a line among them. */
internal fun LayoutBox.all(): List<LayoutBox> = listOf(this) + when (this) {
    is BlockBox -> children.flatMap { it.all() }
    is TableBox -> rows.flatMap { it.all() }
    is TableRowBox -> cells.flatMap { it.all() }
    is TextBlockBox -> lines.flatMap { line -> line.boxes.flatMap { it.all() } }
    is ImageBox -> emptyList()
}

/** The box of the element whose `id` is [id]. */
internal fun BlockBox.byId(id: String): LayoutBox = all().first { it.source?.attrs?.get("id") == id }

internal fun LayoutBox.textLines(): List<PositionedLine> = all().filterIsInstance<TextBlockBox>().flatMap { it.lines }

internal val PositionedLine.text: String get() = runs.filter { !it.isAnnotation }.sortedBy { it.x }.joinToString(" ") { run -> run.glyphs.joinToString("") { it.text } }

/** Where the line that holds [word] starts, and its top. */
internal fun BlockBox.lineOf(word: String): PositionedLine = textLines().first { word in it.text }

internal val PositionedLine.left: Double get() = runs.minOf { it.x }
internal val PositionedLine.right: Double get() = runs.maxOf { it.x + it.paintWidth }
