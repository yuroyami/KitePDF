package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.Origin
import io.github.yuroyami.kitepdf.epub.css.StyleResolver

/** A picture of 400 by 300 pixels, 300 by 225 points, with the attributes [attrs]. */
internal fun picture(attrs: String = "") = """<svg width="400" viewBox="0 0 400 300" $attrs><rect width="9" height="9"/></svg>"""

/** A 24-bit BMP of [width] by [height] black pixels. */
internal fun bmp(width: Int, height: Int): ByteArray {
    val stride = (width * 3 + 3) / 4 * 4
    val out = ByteArray(54 + stride * height)
    fun le32(at: Int, v: Int) { for (k in 0..3) out[at + k] = (v ushr (8 * k)).toByte() }
    out[0] = 'B'.code.toByte(); out[1] = 'M'.code.toByte()
    le32(2, out.size); le32(10, 54); le32(14, 40); le32(18, width); le32(22, height)
    out[26] = 1; out[28] = 24
    le32(34, stride * height)
    return out
}

/** The box tree of [html] laid out in a column [width] wide on a page [height] tall, in the writing mode [mode], with the picture files [images]. */
internal fun layoutOf(
    html: String, css: String = "", width: Double = 300.0, height: Double = 600.0, reflow: Boolean = true,
    mode: String = "horizontal-tb", images: Map<String, KiteImageData> = emptyMap(),
): BlockBox {
    val vertical = mode != "horizontal-tb"
    val rules = CssParser.parse(if (vertical) "html{writing-mode:$mode} body{margin:0} $css" else css, Origin.AUTHOR)
    val markup = if (vertical) "<html><body>$html</body></html>" else html
    val root = BoxBuilder(StyleResolver(rules, 12.0, width, refHeightPt = height), showsPicture = { it in images }) { it }.build(HtmlParser.parse(markup))
    val across = if (vertical) width else height
    BoxLayout(images::get, maxImageHeight = if (vertical) across else 10_000.0, vertical = vertical, fitToWidth = reflow)
        .layout(root, if (vertical) height else width, across)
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
