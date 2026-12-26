package io.github.yuroyami.kitepdf.text

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.text.Bidi
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The runs drawn inside one `/ActualText` sequence, as one run that carries its text (ISO 32000-1,
 * 14.9.4, #468).
 *
 * A producer can draw one replacement as several runs, such as a letter and its mark, in any order
 * along the line. The run that stays covers the place of all of them that stand on the line of the
 * first, so the gap to the next word is the one on the page (#1401). The text of a sequence that goes
 * on over other lines divides at the space nearest to where each of them starts (#1114). Without a
 * space there it stays on the line before.
 */
internal object ReplacedRuns {

    /**
     * [runs], one or more runs of a sequence in the order they were drawn, as the runs that stand
     * for them, one for each line. [text] is the replacement, in logical order.
     */
    fun merge(runs: List<TextCollectorCanvas.TextRun>, text: String): List<TextCollectorCanvas.TextRun> {
        val lines = ArrayList<ArrayList<TextCollectorCanvas.TextRun>>()
        for (run in runs) {
            if (run.glyphs.isEmpty()) continue
            (lines.firstOrNull { sharesLine(it[0], run) } ?: ArrayList<TextCollectorCanvas.TextRun>().also { lines += it }) += run
        }
        if (lines.isEmpty()) return listOf(runs[0])
        val parts = codePoints(text)
        val drawn = lines.map { line -> line.sumOf { run -> run.glyphs.sumOf { maxOf(1, it.text.length) } } }
        val out = ArrayList<TextCollectorCanvas.TextRun>(lines.size)
        var on = 0
        var from = 0
        var before = 0
        for (k in 0 until lines.lastIndex) {
            before += drawn[k]
            val cut = spaceNear(parts, (parts.size.toLong() * before / drawn.sum()).toInt(), from) ?: continue
            out += place(lines[on], parts.subList(from, cut))
            from = cut
            on = k + 1
        }
        out += place(lines[on], parts.subList(from, parts.size))
        return out
    }

    /** The place after the space of [parts] nearest to [at] and past [from], or null when none is close. */
    private fun spaceNear(parts: List<String>, at: Int, from: Int): Int? {
        for (d in 0..parts.size / 8) for (cut in intArrayOf(at + d, at - d)) {
            if (cut in from + 1 until parts.size && parts[cut - 1] == " ") return cut
        }
        return null
    }

    /**
     * [line] with [text], a part of the replacement. It joins a line of visual characters, which reads in
     * logical order when it ends, so it stands in visual order meanwhile (#913).
     */
    private fun place(line: List<TextCollectorCanvas.TextRun>, text: List<String>): TextCollectorCanvas.TextRun {
        val parts = codePoints(LogicalOrder.toVisual(text.joinToString("")))
        return (if (line.size > 1 && parts.isNotEmpty()) cover(line, parts) else null) ?: spread(line[0], parts)
    }

    /** [run] with [parts] spread evenly over its glyphs. */
    private fun spread(run: TextCollectorCanvas.TextRun, parts: List<String>): TextCollectorCanvas.TextRun {
        val n = run.glyphs.size
        return run.copy(glyphs = run.glyphs.mapIndexed { k, g ->
            g.copy(text = parts.subList(parts.size * k / n, parts.size * (k + 1) / n).joinToString(""))
        })
    }

    /**
     * Whether [run] shares the line of [first]: the same direction, and a baseline less than half an
     * em away, so a raised mark stays with its letter and the next line of the text does not. The text
     * rise keeps a letter on its line, however high it stands (#1134).
     */
    private fun sharesLine(first: TextCollectorCanvas.TextRun, run: TextCollectorCanvas.TextRun): Boolean {
        val m = first.textMatrix
        val t = run.textMatrix
        val length = lengthOf(m)
        val along = lengthOf(t)
        if (!length.isFinite() || length <= 0.0 || !along.isFinite() || along <= 0.0) return false
        val ux = m.a / length
        val uy = m.b / length
        val dx = t.e - t.c * run.rise - (m.e - m.c * first.rise)
        val dy = t.f - t.d * run.rise - (m.f - m.d * first.rise)
        return (t.a * ux + t.b * uy) / along >= RedrawnText.SAME_DIRECTION && abs(dy * ux - dx * uy) < 0.5 * max(sizeOf(first), sizeOf(run))
    }

    /** The length of the x basis of [m]. */
    private fun lengthOf(m: KiteMatrix): Double = sqrt(m.a * m.a + m.b * m.b)

    private fun sizeOf(run: TextCollectorCanvas.TextRun): Double = abs(run.fontSize) * run.textMatrix.scaleY()

    private fun advanceOf(run: TextCollectorCanvas.TextRun, g: TextGlyph): Double = g.advanceWidth * run.fontSize / 1000.0 + g.advanceAdjust

    /** The place of one glyph along the line, in the direction it runs, and how many letters its own text has. */
    private class Place(val start: Double, val end: Double, val letters: Int, val isBlank: Boolean)

    /**
     * One run over the place of all runs of [line], or null when they have none. It takes the
     * baseline and the size of the widest, since a mark can sit above or below its letter.
     */
    private fun cover(line: List<TextCollectorCanvas.TextRun>, parts: List<String>): TextCollectorCanvas.TextRun? {
        val base = line.maxByOrNull { run -> abs(run.glyphs.sumOf { advanceOf(run, it) }) * lengthOf(run.textMatrix) } ?: return null
        val sense = if (base.glyphs.sumOf { advanceOf(base, it) } < 0.0) -1.0 else 1.0
        val m = base.textMatrix
        val length = lengthOf(m)
        val ux = sense * m.a / length
        val uy = sense * m.b / length
        val gap = max(StructuredTextTuning.SPACE_GAP_MIN_PT, sizeOf(base) * StructuredTextTuning.SPACE_GAP)

        val places = ArrayList<Place>()
        for (run in line) {
            val t = run.textMatrix
            var pen = 0.0
            for (g in run.glyphs) {
                val from = pen
                pen += advanceOf(run, g)
                fun along(x: Double) = (t.transformX(x, 0.0) - m.e) * ux + (t.transformY(x, 0.0) - m.f) * uy
                val a = along(from)
                val b = along(pen)
                if (!a.isFinite() || !b.isFinite()) return null
                val letters = codePoints(g.text).count { !isMark(it) }
                // A mark, or a glyph of no width, takes no place of its own.
                if (abs(b - a) < NO_WIDTH * sizeOf(run) || g.text.isNotEmpty() && letters == 0) continue
                places += Place(minOf(a, b), maxOf(a, b), letters, isBlank = g.text.isNotEmpty() && g.text.isBlank())
            }
        }
        places.sortBy { it.start }
        // A space at an end that the replacement does not have belongs to the gap beside it.
        if (parts.firstOrNull()?.isBlank() != true) while (places.firstOrNull()?.isBlank == true) places.removeAt(0)
        if (parts.lastOrNull()?.isBlank() != true) while (places.lastOrNull()?.isBlank == true) places.removeAt(places.lastIndex)
        if (places.isEmpty()) return null

        val first = places[0].start
        val glyph = base.glyphs[0]
        fun glyphOf(text: String, width: Double) =
            glyph.copy(text = text, advanceWidth = 0.0, advanceAdjust = sense * width / length, isWordSpace = false, xOffset = 0.0, yOffset = 0.0)
        // When nothing but marks is there, each of them takes a share.
        val onlyMarks = parts.all { isMark(it) }
        val edges = edgesOf(places, parts.count { onlyMarks || !isMark(it) }, gap)
        var k = 0
        val glyphs = parts.map { part ->
            if (!onlyMarks && isMark(part)) glyphOf(part, 0.0) else glyphOf(part, edges[k + 1] - edges[k]).also { k++ }
        }
        return base.copy(glyphs = glyphs, textMatrix = m.concat(KiteMatrix.translation(sense * first / length, 0.0)), mcid = line[0].mcid)
    }

    /**
     * Where each of [count] letters starts and the last one ends, over [places] in their order. When
     * the glyphs have as many letters in their own text, a wide gap counted as a space or not, each
     * letter stands on its glyph. If not, the letters share the glyphs evenly.
     */
    private fun edgesOf(places: List<Place>, count: Int, gap: Double): DoubleArray {
        val spaced = ArrayList<Place>(places.size)
        for (p in places) {
            val end = spaced.lastOrNull()?.end
            if (end != null && p.start - end > gap) spaced += Place(end, p.start, letters = 1, isBlank = true)
            spaced += p
        }
        val own = listOf(spaced, places).firstOrNull { list -> list.sumOf { it.letters } == count }
        val on = own ?: places
        val edges = DoubleArray(count + 1)
        edges[0] = on[0].start
        var k = 0
        for ((i, p) in on.withIndex()) {
            val n = if (own != null) p.letters else ((i + 1).toLong() * count / on.size - i.toLong() * count / on.size).toInt()
            // A letter starts where the one before it ended, as the characters of a line do.
            val from = edges[k]
            val to = max(from, p.end)
            for (j in 1..n) edges[k + j] = from + (to - from) * j / n
            k += n
        }
        if (count > 0) edges[count] = max(edges[count], places.maxOf { it.end })
        return edges
    }

    /** Whether [part], one code point, is a combining mark, which stands on the letter beside it. */
    private fun isMark(part: String): Boolean {
        val pair = part.length == 2
        val code = if (pair) 0x10000 + ((part[0].code - 0xD800) shl 10) + (part[1].code - 0xDC00) else part[0].code
        return Bidi.classify(code) == Bidi.NSM
    }

    /** [text] split into code points, a surrogate pair kept whole. */
    private fun codePoints(text: String): List<String> {
        val out = ArrayList<String>(text.length)
        var i = 0
        while (i < text.length) {
            val pair = text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
            out += text.substring(i, if (pair) i + 2 else i + 1)
            i += if (pair) 2 else 1
        }
        return out
    }

    /** A glyph narrower than this part of an em has no width of its own. */
    private const val NO_WIDTH = 0.001
}
