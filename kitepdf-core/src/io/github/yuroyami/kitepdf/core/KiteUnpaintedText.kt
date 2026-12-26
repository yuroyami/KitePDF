package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.KiteDisplayList
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.math.abs

/**
 * Draws the text of this page that nobody sees on [canvas], as glyphs without an outline: a canvas that
 * writes text writes them as text, and every other draws nothing. Such text is what a text recognition
 * put behind the picture of a scan, or letters that the page draws as shapes.
 *
 * [painted] is what the page drew on the same canvas, and each word that has its letters there is left
 * out, so no word comes twice. With null all the text is drawn, as a page that became one picture needs
 * it. [place] goes from the display space of the page to the space of [canvas].
 */
@KiteRawApi
public fun KitePage.drawUnpaintedText(canvas: KiteCanvas, painted: KiteDisplayList?, place: KiteMatrix = KiteMatrix.IDENTITY) {
    val blocks = try {
        textContent()?.blocks ?: return
    } catch (failure: Exception) {
        // The page itself is there, and a page without its hidden text is better than none.
        kiteWarn { "the text of a page cannot be read, so the text that it does not draw is left out: ${failure.message}" }
        return
    }
    if (blocks.isEmpty()) return
    val back = place.invert() ?: return
    // Taken now, because what is drawn here goes into the same list.
    val glyphs = painted?.let { PaintedGlyphs(it.items, back) }
    for (block in blocks) for (line in block.lines) for (part in unpainted(line, glyphs)) {
        val r = line.bounds.normalized()
        val middle = (line.charEdges[part.first] + line.charEdges[part.last + 1]) / 2
        val x = if (line.vertical) (r.left + r.right) / 2 else middle
        val y = if (line.vertical) middle else (r.bottom + r.top) / 2
        if (x > 0.0 && y > 0.0 && x < displayWidth && y < displayHeight) draw(line, r, part, canvas, place)
    }
}

/** The stretches of [line] whose words are not among [glyphs], each with the spaces inside it. */
private fun unpainted(line: KiteTextLine, glyphs: PaintedGlyphs?): List<IntRange> {
    val text = line.text
    val r = line.bounds.normalized()
    if (text.isBlank() || !(r.left + r.right + r.bottom + r.top).isFinite() || !(r.width > 0.0 || r.height > 0.0) || line.charEdges.any { !it.isFinite() }) return emptyList()
    val along = line.charEdges.let { e -> e.max() - e.min() }
    // Text at an angle has edges that say little, so there the line answers as a whole.
    val whole = along < 0.5 * (if (line.vertical) r.height else r.width)
    if (glyphs != null) {
        val letters = text.count { !it.isWhitespace() }
        // The edges of a word in a line of two directions can be off, so a line that is all there is asked first.
        if (glyphs.coverage(r) * (if (whole) 2 else 1) >= letters) return emptyList()
    }
    val out = ArrayList<IntRange>()
    var i = 0
    while (i < text.length) {
        if (text[i].isWhitespace()) { i++; continue }
        var end = i
        while (end < text.length && !text[end].isWhitespace()) end++
        if (glyphs == null || whole || !glyphs.hold(line, r, i, end)) {
            val before = out.lastOrNull()
            // The words after each other go together, so a reader finds the spaces between them.
            if (before != null && (before.last + 1 until i).all { text[it].isWhitespace() }) out[out.lastIndex] = before.first until end
            else out += i until end
        }
        i = end
    }
    return out
}

/** The middles of the glyphs that a page drew, for a quick look at an area. */
private class PaintedGlyphs(items: List<KiteDisplayList.Item>, private val back: KiteMatrix) {
    private class Mark(val x: Double, val y: Double, val letters: Int)

    private val marks = ArrayList<Mark>()

    init {
        collect(items)
        marks.sortBy { it.y }
    }

    private fun collect(items: List<KiteDisplayList.Item>) {
        for (item in items) when (item) {
            is KiteDisplayList.Item.Container -> collect(item.items)
            is KiteDisplayList.Item.Glyphs -> {
                var pen = 0.0
                for (g in item.glyphs) {
                    val advance = g.advanceWidth * item.fontSize / 1000.0
                    if (g.text.isNotBlank() || g.outline != null) {
                        val x = pen + advance / 2 + g.xOffset * item.fontSize / item.unitsPerEm
                        val y = item.fontSize * 0.3 + g.yOffset * item.fontSize / item.unitsPerEm
                        val m = back.concat(item.textToDevice)
                        // A glyph without a letter is a part of one, or a letter that the font does not name.
                        marks += Mark(m.transformX(x, y), m.transformY(x, y), g.text.count { !it.isWhitespace() }.coerceAtLeast(1))
                    }
                    pen += advance + g.advanceAdjust
                }
            }
            else -> {}
        }
    }

    /** How many letters stand in [r]. */
    fun coverage(r: KiteRectangle): Int {
        var from = marks.binarySearch { it.y.compareTo(r.bottom) }.let { if (it < 0) -it - 1 else it }
        while (from > 0 && marks[from - 1].y >= r.bottom) from--
        var count = 0
        var i = from
        while (i < marks.size && marks[i].y <= r.top) {
            if (marks[i].x >= r.left && marks[i].x <= r.right) count += marks[i].letters
            i++
        }
        return count
    }

    /** Whether the page drew the word of [line] from [start] until [end]: half of its letters, whatever the page calls them. */
    fun hold(line: KiteTextLine, r: KiteRectangle, start: Int, end: Int): Boolean {
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        for (i in start..end) { low = minOf(low, line.charEdges[i]); high = maxOf(high, line.charEdges[i]) }
        val slackAlong = 0.05 * (if (line.vertical) r.width else r.height)
        val slackAcross = 0.25 * (if (line.vertical) r.width else r.height)
        val box = if (line.vertical) KiteRectangle(r.left - slackAcross, low - slackAlong, r.right + slackAcross, high + slackAlong)
        else KiteRectangle(low - slackAlong, r.bottom - slackAcross, high + slackAlong, r.top + slackAcross)
        return coverage(box) * 2 >= end - start
    }
}

private fun draw(line: KiteTextLine, r: KiteRectangle, part: IntRange, canvas: KiteCanvas, place: KiteMatrix) {
    val edges = line.charEdges
    val size = (if (line.vertical) r.width else r.height).takeIf { it > 0.0 } ?: return
    val backwards = edges[part.last + 1] < edges[part.first]
    if (line.vertical && !backwards && part.any { line.text[it] >= '\u2E80' }) {
        eachCharacter(line.text, part) { from, to ->
            if (line.text[from].isWhitespace()) return@eachCharacter
            val base = KiteMatrix(1.0, 0.0, 0.0, -1.0, r.left, minOf(edges[from], edges[to]) + size * ASCENT)
            canvas.drawGlyphs(listOf(hidden(line.text.substring(from, to), 1000.0)), size, 1000, true, SPEC, place.concat(base), RgbColor.BLACK)
        }
        return
    }
    // A line that runs up or down the page is a line on its side, and one that runs to the left is right-to-left
    // text, whose glyphs a canvas gets from left to right as those of any other.
    val turned = if (backwards && line.vertical) -1.0 else 1.0
    val cells = ArrayList<Cell>()
    eachCharacter(line.text, part) { from, to ->
        val a = edges[from] * turned
        val b = edges[to] * turned
        cells += Cell(minOf(a, b), abs(b - a), line.text.substring(from, to))
    }
    if (backwards && !line.vertical) cells.reverse()
    val start = cells.minOf { it.from }
    var pen = start
    val glyphs = cells.mapIndexed { i, cell ->
        val next = cells.getOrNull(i + 1)?.from ?: (cell.from + cell.width)
        hidden(cell.text, (next - pen) * 1000.0 / size).also { pen = next }
    }
    val base = when {
        !line.vertical -> KiteMatrix(1.0, 0.0, 0.0, -1.0, start, r.bottom + size * ASCENT)
        backwards -> KiteMatrix(0.0, -1.0, -1.0, 0.0, r.left + size * ASCENT, -start)
        else -> KiteMatrix(0.0, 1.0, 1.0, 0.0, r.right - size * ASCENT, start)
    }
    canvas.drawGlyphs(glyphs, size, 1000, true, SPEC, place.concat(base), RgbColor.BLACK)
}

private class Cell(val from: Double, val width: Double, val text: String)

private fun hidden(text: String, advance: Double) =
    TextGlyph(byteOffset = 0, byteCount = 1, gid = 0, text = if (text.isBlank()) " " else text, advanceWidth = advance, outline = null, isWordSpace = text == " ")

/** Each character of [text] in [range], the two halves of one outside the basic plane together. */
private inline fun eachCharacter(text: String, range: IntRange, action: (from: Int, to: Int) -> Unit) {
    var i = range.first
    while (i <= range.last) {
        val to = if (text[i].isHighSurrogate() && i < range.last && text[i + 1].isLowSurrogate()) i + 2 else i + 1
        action(i, to)
        i = to
    }
}

/** The part of a line above its baseline, near enough for text that has no shape. */
private const val ASCENT = 0.8

private val SPEC = FontSpec(KiteFontFamily.SansSerif, bold = false, italic = false, name = "Hidden Text")
