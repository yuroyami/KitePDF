package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.OutlineFont
import io.github.yuroyami.kitepdf.core.font.OutlineRun
import io.github.yuroyami.kitepdf.core.text.plainLetters
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import kotlin.io.encoding.Base64
import kotlin.math.abs

/** A run of glyphs, and the font that the drawing asked for. */
internal class SvgTextRunPart(val run: OutlineRun, val spec: FontSpec)

/**
 * Writes runs of glyphs as `<text>`, each character at the place of its glyph: invisible over the
 * outlines, for a reader to select, or in fonts made of the glyphs.
 */
internal class SvgTextWriter(private val mode: SvgTextMode, private val ids: SvgIds) {

    /** One character, and where it starts on the baseline. A [mark] sits on the character before it. */
    private class Cell(val text: String, val x: Double, val end: Double, val mark: Boolean)

    private val families = LinkedHashMap<OutlineFont, String>()

    /** The fonts of the text so far, as a style sheet. Empty when there are none. */
    fun fontFaces(): String {
        if (families.isEmpty()) return ""
        return buildString {
            append("<style>")
            for ((font, name) in families) {
                append("@font-face{font-family:").append(name).append(";src:url(data:font/otf;base64,").append(Base64.encode(font.toOpenType())).append(")}\n")
            }
            append("</style>\n")
        }
    }

    /** Writes [parts] with [paint], the attributes that colour them. Runs that go on along one baseline share an element. */
    fun write(out: StringBuilder, parts: List<SvgTextRunPart>, paint: String) {
        var i = 0
        while (i < parts.size) {
            val first = parts[i]
            val m = first.run.textToDevice
            val back = m.invert()
            val cells = LinkedHashMap<Double, ArrayList<Cell>>()
            var next = i
            while (next < parts.size) {
                val part = parts[next]
                val run = part.run
                var dx = 0.0
                if (next > i) {
                    if (back == null || run.fontSize != first.run.fontSize || part.spec != first.spec || (mode == SvgTextMode.Text && run.font !== first.run.font)) break
                    val t = run.textToDevice
                    if (t.a != m.a || t.b != m.b || t.c != m.c || t.d != m.d) break
                    dx = back.transformX(t.e, t.f)
                    if (abs(back.transformY(t.e, t.f)) > 0.001 * run.fontSize) break
                }
                for (glyph in run.glyphs) {
                    // Text to select stays one line, in the order it is read, with a mark next to its letter.
                    val level = if (abs(glyph.y) < run.fontSize * (if (mode == SvgTextMode.Text) 0.001 else 0.6)) 0.0 else glyph.y
                    val row = cells.getOrPut(level) { ArrayList() }
                    cellsOf(run.font, glyph.gid, dx + glyph.x, dx + glyph.x + glyph.advance, row)
                }
                next++
            }
            for ((y, row) in cells) writeRow(out, first, m, y, row, paint)
            i = next
        }
    }

    private fun cellsOf(font: OutlineFont, gid: Int, from: Double, to: Double, into: ArrayList<Cell>) {
        if (mode == SvgTextMode.Text) {
            into.add(cell(codePointText(font.codePointOf(gid)), from, to))
            return
        }
        val characters = ArrayList<String>()
        val text = plainLetters(font.textOf(gid))
        if (XmlEscape.text(text).isEmpty()) return
        // The letters of a ligature that reads from right to left stay in their order.
        if (text.length > 1 && text.all { it.isRightToLeft() }) { into.add(cell(text, from, to)); return }
        var k = 0
        while (k < text.length) {
            val n = if (text[k].isHighSurrogate() && k + 1 < text.length && text[k + 1].isLowSurrogate()) 2 else 1
            text.substring(k, k + n).let { if (XmlEscape.text(it).isNotEmpty()) characters.add(it) }
            k += n
        }
        // A ligature stands for many characters, which share its room.
        for ((n, c) in characters.withIndex()) {
            into.add(cell(c, from + (to - from) * n / characters.size, from + (to - from) * (n + 1) / characters.size))
        }
    }

    private fun cell(text: String, from: Double, to: Double): Cell {
        val c = text.singleOrNull()
        return Cell(if (c != null && c.isWhitespace() && c != '\u00A0') " " else text, from, to, c != null && c.category in MARKS)
    }

    private fun writeRow(out: StringBuilder, part: SvgTextRunPart, m: KiteMatrix, y: Double, row: List<Cell>, paint: String) {
        // White space folds in SVG as in HTML, and what folds away has no place in the list of positions.
        var line = ArrayList<Cell>(row.size)
        for (cell in if (mode == SvgTextMode.Text) row else spaced(row, part.run.fontSize)) if (cell.text != " " || (line.isNotEmpty() && line.last().text != " ")) line.add(cell)
        if (line.lastOrNull()?.text == " ") line.removeAt(line.lastIndex)
        if (line.isEmpty()) return
        if (mode == SvgTextMode.Text) {
            // The place of a mark in a list is ignored, because a browser keeps it with the character before
            // it (SVG 2, 11.5). In an element of its own it stands where the drawing has it.
            val marks = line.filter { it.mark }
            if (marks.isNotEmpty() && marks.size < line.size) {
                line = line.filterTo(ArrayList()) { !it.mark }
                for (mark in marks) writeText(out, part, m, y, listOf(mark), paint)
            }
        }
        writeText(out, part, m, y, line, paint)
    }

    /** [row] with a space in each gap that only a movement made, so that two words do not become one. */
    private fun spaced(row: List<Cell>, fontSize: Double): List<Cell> {
        val out = ArrayList<Cell>(row.size + 8)
        for (cell in row) {
            val last = out.lastOrNull()
            // A stretch that is read from right to left goes back, and starts its gap at its left edge.
            val gap = if (last == null) 0.0 else if (cell.x >= last.x) cell.x - last.end else last.x - cell.end
            if (gap > GAP * fontSize && !cell.mark && cell.text != " " && last!!.text != " ") out.add(Cell(" ", minOf(last.end, cell.x), maxOf(last.end, cell.x), false))
            out.add(cell)
        }
        return out
    }

    private fun writeText(out: StringBuilder, part: SvgTextRunPart, m: KiteMatrix, y: Double, line: List<Cell>, paint: String) {
        val size = part.run.fontSize
        val near = 1e-6 * (abs(m.a) + abs(m.d))
        val upright = abs(m.b) <= near && abs(m.c) <= near && m.a > 0.0 && abs(m.a + m.d) <= near
        val scale = if (upright) m.a else 1.0
        val left = if (upright) m.e else 0.0
        val digits = if (upright) 2 else digitsUnder(maxOf(abs(m.a), abs(m.b))).coerceAtLeast(2)
        fun x(v: Double) = (left + v * scale).toPlainDecimal(digits)
        val base = if (upright) m.f + y * m.d else -y

        out.append("<text").append(paint).append(" font-family=\"").append(familyOf(part, line)).append("\" font-size=\"").append((size * scale).toPlainDecimal(digits + 1)).append('"')
        if (mode != SvgTextMode.Text) {
            if (part.spec.bold) out.append(" font-weight=\"bold\"")
            if (part.spec.italic) out.append(" font-style=\"italic\"")
        } else if (line.any { it.text[0].isRightToLeft() }) {
            // The glyphs come from left to right as they stand, and a browser must not turn them around again.
            out.append(" direction=\"ltr\" unicode-bidi=\"bidi-override\"")
        }
        if (!upright) out.append(" transform=\"").append(m.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, 0.0)).toTransform()).append('"')
        base.toPlainDecimal(digits).let { if (it != "0") out.append(" y=\"").append(it).append('"') }

        val pieces = if (mode == SvgTextMode.Text) split(line) else split(logical(line))
        val single = pieces.singleOrNull()
        if (single != null) out.append(positions(single, ::x)).append('>').append(XmlEscape.text(single.joinToString("") { it.text }))
        else {
            out.append('>')
            for (piece in pieces) out.append("<tspan").append(positions(piece, ::x)).append('>').append(XmlEscape.text(piece.joinToString("") { it.text })).append("</tspan>")
        }
        out.append("</text>\n")
    }

    private fun positions(piece: List<Cell>, x: (Double) -> String): String = piece.joinToString(" ", " x=\"", "\"") { x(it.x) }

    /**
     * Breaks before and after a character outside the basic plane, which some programs count as one
     * position and others as two.
     */
    private fun split(line: List<Cell>): List<List<Cell>> {
        if (line.none { it.text.length > 1 }) return listOf(line)
        val out = ArrayList<ArrayList<Cell>>()
        var open = false
        for (cell in line) {
            val alone = cell.text.length > 1
            if (alone || !open) out.add(arrayListOf(cell)) else out.last().add(cell)
            open = !alone
        }
        return out
    }

    /**
     * [line] with each stretch of right-to-left letters as it is read, in one cell at its left edge.
     * The glyphs of a page come in the order they stand, and text that is to be found has to come in
     * the order it is read. A browser then lays the stretch out from right to left by itself.
     */
    private fun logical(line: List<Cell>): List<Cell> {
        if (line.none { it.text[0].isRightToLeft() }) return line
        val out = ArrayList<Cell>()
        var i = 0
        while (i < line.size) {
            if (!line[i].text[0].isRightToLeft() && !line[i].mark) { out.add(line[i++]); continue }
            var end = i
            for (k in i until line.size) {
                if (line[k].text[0].isRightToLeft()) end = k
                else if (line[k].text != " " && !line[k].mark) break
            }
            if (!(i..end).any { line[it].text[0].isRightToLeft() }) { out.add(line[i++]); continue }
            while (end + 1 < line.size && line[end + 1].mark) end++
            val stretch = line.subList(i, end + 1)
            // A page that draws in reading order moves to the left as it goes.
            val visual = stretch.last().x >= stretch.first().x
            val text = StringBuilder()
            if (!visual) for (c in stretch) text.append(c.text)
            else {
                var k = stretch.size
                while (k > 0) {
                    // A mark follows its letter in both orders.
                    var from = k - 1
                    while (from > 0 && stretch[from].mark) from--
                    for (c in stretch.subList(from, k)) text.append(c.text)
                    k = from
                }
            }
            out.add(Cell(text.toString(), stretch.minOf { minOf(it.x, it.end) }, stretch.maxOf { maxOf(it.x, it.end) }, false))
            i = end + 1
        }
        return out
    }

    private fun familyOf(part: SvgTextRunPart, line: List<Cell>): String = if (mode == SvgTextMode.Text) {
        families.getOrPut(part.run.font) { ids.next("font") }
    } else if (hasOneWidth(line)) {
        "monospace"
    } else {
        when (part.spec.family) {
            KiteFontFamily.Serif -> "serif"
            KiteFontFamily.SansSerif -> "sans-serif"
            KiteFontFamily.Monospace -> "monospace"
        }
    }

    /** Whether the letters of [line] are all as wide, which many a name of a font does not say. Then a selection fits them better. */
    private fun hasOneWidth(line: List<Cell>): Boolean {
        val letters = line.filter { it.text != " " && !it.mark }
        val width = (letters.firstOrNull() ?: return false).let { it.end - it.x }
        return letters.distinctBy { it.text }.size > 3 && letters.all { it.text[0] < '\u3000' && abs(it.end - it.x - width) < 0.001 * abs(width) }
    }

    private companion object {
        /** The part of the em from which a gap is a space, as in the text of a PDF page. */
        const val GAP = 0.10
        val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK)

        /** Hebrew, Arabic, Syriac, Thaana, N'Ko and their presentation forms. */
        fun Char.isRightToLeft(): Boolean = (this in '\u0590'..'\u08FF' || this in '\uFB1D'..'\uFDFF' || this in '\uFE70'..'\uFEFC') &&
            category !in MARKS && this !in '\u0660'..'\u0669' && this !in '\u06F0'..'\u06F9'

        fun codePointText(codePoint: Int): String =
            if (codePoint < 0x10000) codePoint.toChar().toString()
            else charArrayOf((0xD800 + ((codePoint - 0x10000) shr 10)).toChar(), (0xDC00 + ((codePoint - 0x10000) and 0x3FF)).toChar()).concatToString()
    }
}
