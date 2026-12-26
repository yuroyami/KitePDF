package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.svg.SvgImage.TextChar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** One `unicode-bidi` around the characters of an element (CSS Writing Modes 4, 2.2). */
internal class SvgBidiScope(val kind: String, private val rtl: Boolean) {
    /** Hands [add] the controls that open the scope, as a browser inserts them (UAX #9, 2.1 to 2.4). */
    fun open(add: (Int) -> Unit) {
        when (kind) {
            "embed" -> add(if (rtl) 0x202B else 0x202A)
            "bidi-override" -> add(if (rtl) 0x202E else 0x202D)
            "isolate" -> add(if (rtl) 0x2067 else 0x2066)
            "isolate-override" -> { add(if (rtl) 0x2067 else 0x2066); add(if (rtl) 0x202E else 0x202D) }
            "plaintext" -> add(0x2068)
        }
    }

    fun close(add: (Int) -> Unit) {
        when (kind) {
            "embed", "bidi-override" -> add(0x202C)
            "isolate", "plaintext" -> add(0x2069)
            "isolate-override" -> { add(0x202C); add(0x2069) }
        }
    }

    companion object {
        val KINDS = setOf("embed", "bidi-override", "isolate", "isolate-override", "plaintext")
    }
}

/** The `textLength` of one element, which holds the characters from [first] on up to [end]. */
internal class SvgTextFit(val first: Int, val end: Int, val length: Double, val stretches: Boolean)

/**
 * Puts the characters of one `<text>` at their places: the text layout algorithm of SVG 2, 11.5. The characters come
 * in logical order with their positions from the markup, and the bidi algorithm orders those of each text chunk.
 */
internal class SvgTextPlacing(private val chars: List<TextChar>, private val rtl: Boolean, private val plaintext: Boolean) {

    fun place(fits: List<SvgTextFit>) {
        measure()
        fit(fits)
        resolveLevels()
        var penX = 0.0
        var penY = 0.0
        var i = 0
        var chunk = 0
        while (i < chars.size) {
            val first = chars[i]
            var j = i + 1
            val path = first.onPath
            // Each absolute position starts a chunk, and so does the text after a textPath.
            while (j < chars.size && chars[j].onPath === path && (path != null || !chars[j].startsChunk)) j++
            val line = order(i, j, chunk++)
            // Which end of a chunk is its start says the element of its first character, as in browsers.
            val rtl = first.paint.rightToLeft
            if (path == null) {
                val x = first.x ?: penX
                val y = first.y ?: penY
                // The start of right-to-left text is its right end.
                val origin = x + (first.dx ?: 0.0) - if (rtl) line.end else line.start
                val shift = origin + line.anchor(first.paint.textAnchor, rtl)
                for (k in i until j) chars[k].let { it.penX += shift; it.penY += y }
                penX = origin + if (rtl) line.start else line.pen
                penY = y + line.dy
            } else {
                // The midpoint of each character at its distance along the path from startOffset, and the
                // character turned to the tangent there. One whose midpoint lies off the path is not
                // drawn (SVG 1.1, 10.13.3).
                val shift = path.start + (if (rtl) -line.end else 0.0) + line.anchor(first.paint.textAnchor, rtl, line.pen)
                for (k in i until j) {
                    val c = chars[k]
                    val at = path.path.at(shift + c.penX + c.advance / 2)
                    if (at == null) { c.pathHidden = true; continue }
                    val (px, py, angle) = at
                    val r = angle * PI / 180.0
                    c.penX = px - cos(r) * c.advance / 2 - sin(r) * c.shift
                    c.penY = py - sin(r) * c.advance / 2 + cos(r) * c.shift
                    c.rotate = angle
                    c.alone = true
                }
                // The text after it goes on where the path's text ends.
                val end = path.path.at(shift + line.pen)?.let { (x, y, _) -> x to y } ?: path.path.end()
                penX = end.first
                penY = end.second
            }
            i = j
        }
        // The rest of a cluster is where its first character is.
        for (k in 1 until chars.size) {
            val c = chars[k]
            if (!c.joined) continue
            val head = chars[k - 1]
            c.penX = head.penX; c.penY = head.penY; c.advance = head.advance; c.level = head.level
            c.rotate = head.rotate; c.pathHidden = head.pathHidden
        }
    }

    private fun measure() {
        for (c in chars) {
            if (c.joined) continue
            c.width = SvgText.advance1000(c.codePoint, c.paint.fontSpec)
            // The spacing follows each character, the last one too, as browsers have it (CSS Text 3, 8.2).
            c.spacing = c.paint.letterSpacing + if (c.char == ' ' || c.char == '\u00A0') c.paint.wordSpacing else 0.0
            c.advance = c.width * c.paint.fontSize / 1000.0 + c.spacing
        }
    }

    /**
     * Gives each element with a `textLength` that length (SVG 2, 11.5, step 5): between its characters, or in
     * them too when it stretches. An element inside that has a length of its own counts as one character.
     */
    private fun fit(fits: List<SvgTextFit>) {
        // The outermost element so far that starts at a character, since the inner ones come first.
        val done = HashMap<Int, SvgTextFit>()
        for (fit in fits) {
            val end = minOf(fit.end, chars.size)
            // The last character of each unit.
            val units = ArrayList<Int>()
            var total = 0.0
            var i = fit.first
            while (i < end) {
                val stop = done[i]?.let { minOf(it.end, end) }?.takeIf { it > i } ?: (i + 1)
                var last = -1
                for (k in i until stop) {
                    val c = chars[k]
                    if (c.joined) continue
                    last = k
                    total += c.advance + c.after + if (k == fit.first) 0.0 else c.dx ?: 0.0
                }
                if (last >= 0) units += last
                i = stop
            }
            done[fit.first] = fit
            if (units.isEmpty() || total <= 0.0) continue
            if (fit.stretches) {
                val k = fit.length / total
                for (at in fit.first until end) chars[at].let { c -> c.advance *= k; c.after *= k; c.stretch *= k; if (at != fit.first) c.dx = c.dx?.times(k) }
            } else if (units.size > 1) {
                val gap = (fit.length - total) / (units.size - 1)
                for (at in units.dropLast(1)) chars[at].after += gap
            }
        }
    }

    private var paragraph = if (rtl) 1 else 0
    private var ordered = false

    private fun resolveLevels() {
        if (!rtl && !plaintext && chars.all { it.scopes.isEmpty() && (it.joined || Bidi.classify(it.codePoint) !in REORDERING) }) return
        ordered = true
        val cps = ArrayList<Int>()
        val owners = ArrayList<TextChar?>()
        fun control(cp: Int) { cps += cp; owners += null }
        var open: List<SvgBidiScope> = emptyList()
        for (c in chars) {
            if (c.joined) continue
            if (c.scopes !== open) {
                var common = 0
                while (common < open.size && common < c.scopes.size && open[common] === c.scopes[common]) common++
                for (k in open.size - 1 downTo common) open[k].close(::control)
                for (k in common until c.scopes.size) c.scopes[k].open(::control)
                open = c.scopes
            }
            cps += c.codePoint
            owners += c
        }
        val points = cps.toIntArray()
        if (plaintext) paragraph = Bidi.baseLevel(points)
        val levels = Bidi.resolveLevels(points, paragraph)
        for ((k, c) in owners.withIndex()) c?.level = levels[k]
    }

    /** What the characters of a chunk span, from [start] to [end], where the pen is after them, and how far they went down. */
    private inner class Line(val start: Double, val end: Double, val pen: Double, val dy: Double) {
        fun anchor(anchor: String?, rtl: Boolean, width: Double = end - start): Double = SvgText.anchorShift(anchor, width).let { if (rtl) -it else it }
    }

    /** Places the characters from [from] up to [to] along one line that starts at 0, in the order in which they are seen. */
    private fun order(from: Int, to: Int, chunk: Int): Line {
        val heads = (from until to).filter { !chars[it].joined }
        val visual = if (!ordered) null else {
            val cps = IntArray(heads.size) { chars[heads[it]].codePoint }
            Bidi.reorderVisually(Bidi.lineLevels(cps, IntArray(heads.size) { chars[heads[it]].level }, paragraph))
        }
        var pen = 0.0
        for (v in heads.indices) {
            val c = chars[heads[visual?.get(v) ?: v]]
            // The space after a character is on its left where the text runs that way.
            if (c.isRtl) pen += c.after
            c.penX = pen
            c.visual = v
            c.chunk = chunk
            pen += c.advance
            if (!c.isRtl) pen += c.after
        }
        var dx = 0.0
        var dy = 0.0
        var start = Double.POSITIVE_INFINITY
        var end = Double.NEGATIVE_INFINITY
        for (h in heads) {
            val c = chars[h]
            dx += c.dx ?: 0.0
            dy += c.dy ?: 0.0
            c.moved = dx
            c.penX += dx
            c.penY = dy + if (c.onPath == null) c.shift else 0.0
            start = minOf(start, c.penX)
            end = maxOf(end, c.penX + c.advance)
        }
        return Line(start, end, pen + dx, dy)
    }

    private companion object {
        val REORDERING = setOf(Bidi.R, Bidi.AL, Bidi.AN, Bidi.LRE, Bidi.LRO, Bidi.RLE, Bidi.RLO, Bidi.LRI, Bidi.RLI, Bidi.FSI)
    }
}
