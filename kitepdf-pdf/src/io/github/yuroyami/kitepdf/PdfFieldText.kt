package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteBlendMode
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.NoopCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.render.PageRenderer
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A text field with the caret, as a page draws it: where each letter of [text] is, so a viewer can
 * draw a caret and a selection in it and put the insertion point where the reader taps. The places
 * are those of the drawn appearance (ISO 32000-1, 12.7.3.3), whatever its font, its alignment, its
 * comb and its turn are. [PdfPage.fieldText] makes one.
 *
 * Every rectangle and point is in the page's own space, as [PdfAnnotation.rect] is.
 */
public class PdfFieldText private constructor(
    private val page: PdfPage,
    private val formState: PdfFormState?,
    /** The widget that shows the field. [renderTo] draws it, so [PdfPage.renderAnnotationsTo] can leave it out. */
    public val annotation: PdfAnnotation,
    /** The value the reader edits. */
    public val text: String,
    /** The colour of the text, which the caret takes. */
    public val color: RgbColor,
    /** False when the appearance that the page draws on its own shows [text] already. */
    private val redrawn: Boolean,
    private val axes: Axes,
    private val rows: List<Row>,
    /** The advance of a space, for the spaces that a line ends with, which are not drawn. */
    private val space: Double,
) {

    /** One drawn glyph: the part of the value it shows, and its place along and across the line. */
    internal class Cell(val start: Int, val end: Int, val from: Double, val to: Double, val across: Double)

    /** One line of the field: the insertion points on it, both ends counted, and its glyphs. */
    internal class Row(val start: Int, var end: Int, val across: Double, val origin: Double, val size: Double, val cells: List<Cell>)

    /** The direction of the text, and the one from its descenders to its ascenders, as unit vectors. */
    internal class Axes(val ux: Double, val uy: Double, val vx: Double, val vy: Double) {
        fun along(x: Double, y: Double): Double = x * ux + y * uy
        fun across(x: Double, y: Double): Double = x * vx + y * vy
    }

    /** The line before the letter at [offset] of [text], from the descenders to the ascenders, inside the widget. */
    public fun caretAt(offset: Int): KiteRectangle {
        val row = rowOf(offset)
        val at = place(row, offset)
        return box(row, at, at)
    }

    /** The boxes of the letters from [start] up to [end] of [text], one for each line. */
    public fun boxesOf(start: Int, end: Int): List<KiteRectangle> {
        val out = ArrayList<KiteRectangle>()
        for (row in rows) {
            val from = maxOf(row.start, minOf(start, end))
            val to = minOf(row.end, maxOf(start, end))
            if (from < to) out += box(row, place(row, from), place(row, to))
        }
        return out
    }

    /** The insertion point nearest to the point ([x], [y]): an offset into [text]. */
    public fun offsetAt(x: Double, y: Double): Int {
        val along = axes.along(x, y)
        val across = axes.across(x, y)
        val row = rows.minBy { abs(it.across + it.size * MIDDLE - across) }
        var best = row.start
        var distance = Double.MAX_VALUE
        fun offer(offset: Int, at: Double) {
            // Two offsets in one place, as at the end of a line, leave the first.
            if (abs(at - along) < distance && !splitsPair(offset)) {
                distance = abs(at - along)
                best = offset
            }
        }
        for (cell in row.cells) for (offset in cell.start until cell.end) offer(offset, place(cell, offset))
        for (offset in (row.cells.lastOrNull()?.end ?: row.start)..row.end) offer(offset, place(row, offset))
        return best
    }

    /** Draws the widget with [text] in it, and nothing else of the page. */
    public fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {
        draw(page, formState, annotation, text.takeIf { redrawn }, canvas, deviceCtm)
    }

    private fun rowOf(offset: Int): Row = rows.lastOrNull { it.start <= offset } ?: rows.first()

    /** Where the insertion point [offset] is along [row]. */
    private fun place(row: Row, offset: Int): Double {
        val at = offset.coerceIn(row.start, row.end)
        val cell = row.cells.firstOrNull { it.end > at }
            ?: return (row.cells.lastOrNull()?.to ?: row.origin) + (at - (row.cells.lastOrNull()?.end ?: row.start)) * space
        return place(cell, at)
    }

    private fun place(cell: Cell, offset: Int): Double =
        if (offset <= cell.start) cell.from else cell.from + (cell.to - cell.from) * (offset - cell.start) / (cell.end - cell.start)

    private fun splitsPair(offset: Int): Boolean =
        offset in 1 until text.length && text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate()

    /** The box of [row] between two places along it, kept inside the widget, so a caret at the end of a long value shows. */
    private fun box(row: Row, from: Double, to: Double): KiteRectangle {
        val low = row.across - row.size * DESCENT
        val high = row.across + row.size * ASCENT
        val xs = doubleArrayOf(from * axes.ux + low * axes.vx, to * axes.ux + high * axes.vx)
        val ys = doubleArrayOf(from * axes.uy + low * axes.vy, to * axes.uy + high * axes.vy)
        val rect = page.annotationArea(annotation)
        val left = minOf(rect.left, rect.right)
        val right = maxOf(rect.left, rect.right)
        val bottom = minOf(rect.bottom, rect.top)
        val top = maxOf(rect.bottom, rect.top)
        return KiteRectangle(
            xs.min().coerceIn(left, right), ys.min().coerceIn(bottom, top),
            xs.max().coerceIn(left, right), ys.max().coerceIn(bottom, top),
        )
    }

    /** One glyph that the appearance drew, before it is matched with the value. */
    private class Drawn(val text: String, val from: Double, val to: Double, val across: Double, val size: Double)

    /** Reads the glyphs of an appearance and draws nothing. */
    private class Reader : KiteCanvas by NoopCanvas {
        class Run(val glyphs: List<TextGlyph>, val fontSize: Double, val matrix: KiteMatrix, val color: RgbColor)

        val runs = ArrayList<Run>()
        override val resolvesGlyphOutlines: Boolean get() = false
        override fun drawGlyphs(
            glyphs: List<TextGlyph>, fontSize: Double, unitsPerEm: Int, hasOutlines: Boolean, fontSpec: FontSpec,
            textToDevice: KiteMatrix, color: RgbColor, alpha: Double, blendMode: KiteBlendMode,
        ) {
            if (glyphs.isNotEmpty()) runs += Run(glyphs, fontSize, textToDevice, color)
        }

        /** The directions of the first run, or null when it has none. */
        fun axes(): Axes? {
            val m = runs.firstOrNull()?.matrix ?: return null
            val length = hypot(m.a, m.b)
            if (!(length > 0.0) || !length.isFinite()) return null
            val ux = m.a / length
            val uy = m.b / length
            val up = if (m.c * -uy + m.d * ux < 0.0) -1.0 else 1.0
            return Axes(ux, uy, -uy * up, ux * up)
        }

        fun drawn(axes: Axes): List<Drawn> {
            val out = ArrayList<Drawn>()
            for (run in runs) {
                val m = run.matrix
                val size = run.fontSize * hypot(m.c, m.d)
                var pen = 0.0
                for (glyph in run.glyphs) {
                    val from = m.transformPoint(pen, 0.0)
                    pen += glyph.advanceWidth * run.fontSize / 1000.0 + glyph.advanceAdjust
                    val to = m.transformPoint(pen, 0.0)
                    out += Drawn(glyph.text, axes.along(from.first, from.second), axes.along(to.first, to.second), axes.across(from.first, from.second), size)
                }
            }
            return out
        }
    }

    internal companion object {

        /**
         * The layout of the widget [annotation] of [field] with [text] in it, or null when nothing
         * says where a letter of it would go, as for a widget with no size.
         */
        fun of(page: PdfPage, formState: PdfFormState?, annotation: PdfAnnotation, field: PdfFormField, text: String): PdfFieldText? {
            fun read(value: String?): Reader = Reader().also { draw(page, formState, annotation, value, it, KiteMatrix.IDENTITY) }
            // Two lines give the distance between two, and the places of a value that draws nothing.
            val sample = read(if (field.isMultiline) "x x\nx" else "x x x")
            val stored = read(null)
            val storedAxes = stored.axes()
            // What the page shows stays as it is while it spells the value, so a field keeps the look the
            // file gave it until the reader types. A line of its own for a break alone is not in the glyphs.
            val asDrawn = if (storedAxes == null || text.isEmpty() || LINE_BREAK.containsMatchIn(text)) null
            else match(text, stored.drawn(storedAxes), strict = true)
            val live = if (asDrawn != null) stored else read(text)
            val axes = (if (asDrawn != null) storedAxes else live.axes() ?: sample.axes()) ?: return null
            val drawn = live.drawn(axes)
            val probe = sample.drawn(sample.axes() ?: axes)
            val first = probe.firstOrNull() ?: drawn.firstOrNull() ?: return null
            // A field that fits its text to its box draws the value in another size than the sample.
            val size = drawn.firstOrNull()?.size?.takeIf { it > 0.0 } ?: first.size
            val scale = if (first.size > 0.0) size / first.size else 1.0
            val leading = probe.firstOrNull { it.across < first.across - LINE_SLACK }?.let { (first.across - it.across) * scale } ?: (size * LEADING)
            val line = probe.filter { abs(it.across - first.across) <= LINE_SLACK }
            val centred = field.quadding == 1 && field.combCells() == 0
            val right = field.quadding == 2 && field.combCells() == 0
            val origin = when {
                centred -> (first.from + line.last().to) / 2.0
                right -> line.last().to
                else -> first.from
            }
            // The spaces at the end of a line take no room when it is aligned.
            val space = if (centred || right || line.size < 3) 0.0 else (line[2].from - line[0].to) * scale
            val rows = rowsOf(
                text, asDrawn ?: match(text, drawn, strict = false).orEmpty(), field.isMultiline,
                first.across, origin, size, leading,
            )
            val color = (live.runs.firstOrNull() ?: sample.runs.firstOrNull())?.color ?: RgbColor(0.0, 0.0, 0.0)
            return PdfFieldText(page, formState, annotation, text, color, asDrawn == null, axes, rows, space)
        }

        private fun PdfFormField.combCells(): Int = io.github.yuroyami.kitepdf.writer.FieldAppearance.combCellsOf(flags, maxLength)

        private fun draw(page: PdfPage, formState: PdfFormState?, annotation: PdfAnnotation, value: String?, canvas: KiteCanvas, ctm: KiteMatrix) {
            val renderer = PageRenderer(canvas, page.internalDocument, formState)
            if (value != null) renderer.editedText = annotation to value
            renderer.renderAnnotations(page, ctm) { it === annotation }
        }

        /**
         * Which part of [text] each of the glyphs [drawn] shows, in order. The white space around a
         * line break is not drawn. Null when [strict] and the glyphs do not spell the text.
         */
        private fun match(text: String, drawn: List<Drawn>, strict: Boolean): List<Cell>? {
            val cells = ArrayList<Cell>(drawn.size)
            var i = 0
            var previous: Drawn? = null
            for (glyph in drawn) {
                val blank = glyph.text.isBlank()
                val newLine = previous == null || abs(glyph.across - previous.across) > LINE_SLACK
                if (newLine || !blank) {
                    var next = i
                    // The glyphs of a line start at a letter, or at the spaces its paragraph starts with.
                    var paragraph = i
                    while (next < text.length && text[next].isWhitespace()) if (text.isBreak(next++)) paragraph = next
                    i = if (blank) paragraph else next
                }
                previous = glyph
                if (i >= text.length) {
                    if (strict && !blank) return null
                    continue
                }
                val length = when {
                    glyph.text.isNotEmpty() && text.startsWith(glyph.text, i) -> glyph.text.length
                    blank && text.startsWith("\r\n", i) -> 2
                    strict && (!blank || !text[i].isWhitespace()) -> if (blank && glyph.text.isNotEmpty()) continue else return null
                    // A password shows one mark for each character, and one character may be two code units.
                    glyph.text == "*" && text[i].isHighSurrogate() && i + 1 < text.length -> 2
                    else -> 1
                }
                cells += Cell(i, i + length, minOf(glyph.from, glyph.to), maxOf(glyph.from, glyph.to), glyph.across)
                i += length
            }
            if (strict && text.substring(i).isNotBlank()) return null
            return cells
        }

        private fun String.isBreak(at: Int): Boolean = this[at] == '\n' || this[at] == '\r'

        /**
         * The lines of [text]: those with [cells], and the empty ones between and around them. The
         * first line of a field sits at [base], an empty one starts at [origin], and each is
         * [leading] under the one before.
         */
        private fun rowsOf(
            text: String, cells: List<Cell>, multiline: Boolean, base: Double, origin: Double, size: Double, leading: Double,
        ): List<Row> {
            val rows = ArrayList<Row>()
            // The parts of the white space from [from] to [to] that breaks part: a start and an end for each.
            fun parts(from: Int, to: Int): List<IntArray> {
                val out = arrayListOf(intArrayOf(from, to))
                var i = from
                while (multiline && i < to) {
                    val next = i + if (text.startsWith("\r\n", i)) 2 else 1
                    if (text.isBreak(i)) {
                        out.last()[1] = i
                        out += intArrayOf(next, to)
                    }
                    i = next
                }
                return out
            }
            // The first part ends the line before it, and each of the others is an empty line.
            fun emptyLines(parts: List<IntArray>) {
                for ((index, part) in parts.withIndex()) {
                    val before = rows.lastOrNull()
                    if (index == 0 && before != null) before.end = part[1]
                    else rows += Row(part[0], part[1], if (before == null) base else before.across - leading, origin, size, emptyList())
                }
            }
            var at = 0
            var c = 0
            while (c < cells.size) {
                val first = cells[c]
                var end = c + 1
                while (end < cells.size && abs(cells[end].across - first.across) <= LINE_SLACK) end++
                val parts = parts(at, first.start)
                emptyLines(parts.dropLast(1))
                // A wrapped line starts where the one before ends, and the space between them stays on that one.
                if (parts.size == 1) rows.lastOrNull()?.end = maxOf(at, first.start - 1)
                val start = if (rows.isEmpty()) 0 else if (parts.size == 1) first.start else parts.last()[0]
                rows += Row(start, cells[end - 1].end, first.across, first.from, size, cells.subList(c, end))
                at = cells[end - 1].end
                c = end
            }
            // Text past the last line that is drawn has no place of its own, so it keeps the end of that line.
            if (cells.isNotEmpty() && text.substring(at).isNotBlank()) rows.last().end = text.length
            else emptyLines(parts(at, text.length))
            return rows
        }

        private val LINE_BREAK = Regex("[\r\n]")

        /** How far apart two baselines of one line may be, in points. */
        private const val LINE_SLACK = 0.5

        /** The reach of a line under and over its baseline, its middle, and the distance between two lines, in em. */
        private const val DESCENT = 0.2
        private const val ASCENT = 0.8
        private const val MIDDLE = 0.3
        private const val LEADING = 1.15
    }
}
