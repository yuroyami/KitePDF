package io.github.yuroyami.kitepdf.text

import io.github.yuroyami.kitepdf.core.KiteStructuredText
import io.github.yuroyami.kitepdf.core.KiteTextBlock
import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import kotlin.math.abs

/**
 * Maps [PdfStructuredText] (page user-space, y-up) onto the
 * format-neutral [KiteStructuredText] (display space, y-down, rotation
 * folded in), so search / selection / copy built on the core model work
 * for PDF pages exactly as they do for EPUB.
 *
 * Blocks and lines map 1:1. Line text is rebuilt with the same rules
 * [PdfTextLine.text] uses (gap-synthesised spaces, trailing whitespace
 * trimmed) while tracking a user-space boundary point per char, so the
 * produced [KiteTextLine.charEdges] stay aligned with the text.
 *
 * The Kite line model is one-dimensional: x edges within a horizontal
 * line, or y edges within a vertical one. For a line whose display-space
 * baseline runs left-to-right (all /Rotate 0 and most /Rotate 180 content)
 * the edges are exact glyph boundaries. A baseline that runs up or down the
 * display, such as vertical CJK text or a page turned by /Rotate 90, makes a
 * vertical line with exact y edges. On a line that stands on its head in the
 * display the edges fall from right to left, as its glyphs do.
 */
internal object KiteTextAdapter {

    fun toKite(st: PdfStructuredText, display: KiteMatrix): KiteStructuredText =
        KiteStructuredText(st.blocks.map { b -> KiteTextBlock(b.lines.map { toLine(it, display) }) })

    private class Ch(val c: Char, val end: Pair<Double, Double>)

    private fun toLine(line: PdfTextLine, display: KiteMatrix): KiteTextLine =
        if (line.isFlipped) uprightLine(line.flipped(), display.concat(KiteMatrix(-1.0, 0.0, 0.0, -1.0, 0.0, 0.0))) else uprightLine(line, display)

    /** [line], whose text runs right or down, or left in right-to-left script. */
    private fun uprightLine(line: PdfTextLine, display: KiteMatrix): KiteTextLine {
        // Rebuild the text char-by-char, keeping each char's user-space end
        // boundary (its start is the previous entry's end).
        val chars = ArrayList<Ch>()
        var lineStart: Pair<Double, Double>? = null
        var prev: PdfTextSpan? = null
        val down = line.spans.isNotEmpty() && line.spans.all { it.runsDown }
        for (s in line.spans) {
            // A span whose glyphs stand right to left joins the line in the order of the page (#913).
            val left = s.runsLeft
            val edges = (s.charEdgePoints ?: evenEdges(s)).let { if (left) it.reversed() else it }
            val spanText = if (left) s.text.reversed() else s.text
            if (prev != null) {
                val gap = prev.gapTo(s, down)
                val threshold = kotlin.math.max(
                    StructuredTextTuning.SPACE_GAP_MIN_PT,
                    prev.fontSize * StructuredTextTuning.SPACE_GAP,
                )
                if (gap > threshold && chars.isNotEmpty() && chars.last().c != ' ') {
                    chars.add(Ch(' ', edges.first())) // the joiner space ends where the next span starts
                }
            }
            if (lineStart == null) lineStart = edges.first()
            for (k in spanText.indices) chars.add(Ch(spanText[k], edges[k + 1]))
            prev = s
        }
        while (chars.isNotEmpty() && chars.last().c.isWhitespace()) chars.removeAt(chars.size - 1)
        val visual = buildString { for (c in chars) append(c.c) }
        // A right-to-left line reads in logical order, as PdfTextLine.text does (#913).
        val logical = LogicalOrder.of(visual)
        val text = if (logical == null) visual else buildString { for (i in logical.first) append(visual[i]) }

        // Display-space bounds: the user-space hull mapped corner-wise.
        val corners = listOf(
            display.transformPoint(line.bounds.left, line.bounds.bottom),
            display.transformPoint(line.bounds.right, line.bounds.bottom),
            display.transformPoint(line.bounds.right, line.bounds.top),
            display.transformPoint(line.bounds.left, line.bounds.top),
        )
        val bounds = KiteRectangle(
            left = corners.minOf { it.first },
            bottom = corners.minOf { it.second },
            right = corners.maxOf { it.first },
            top = corners.maxOf { it.second },
        )

        val edges = DoubleArray(text.length + 1)
        if (text.isEmpty() || lineStart == null) {
            edges.fill(bounds.left)
            return KiteTextLine(text, bounds, edges)
        }
        val first = display.transformPoint(lineStart.first, lineStart.second)
        val lastPt = chars.last().end
        val last = display.transformPoint(lastPt.first, lastPt.second)
        val dx = last.first - first.first
        val dy = last.second - first.second
        // The lean of the line, by its longest span, since a script at its end stands off the baseline (#1139).
        val lean = line.spans.maxBy { it.text.length }.takeIf { abs(it.skew ?: 0.0) >= StructuredTextTuning.LEVEL }?.charEdgePoints?.let { points ->
            val a = display.transformPoint(points.first().first, points.first().second)
            val b = display.transformPoint(points.last().first, points.last().second)
            if (abs(dy) > abs(dx)) (b.first - a.first) / (b.second - a.second) else (b.second - a.second) / (b.first - a.first)
        } ?: 0.0
        if (abs(dy) > abs(dx)) {
            // Up or down the display: y edges, coerced monotonic the way the line runs.
            var y = first.second
            edges[0] = y
            for (i in chars.indices) {
                val p = display.transformY(chars[i].end.first, chars[i].end.second)
                if (if (dy > 0) p > y else p < y) y = p
                edges[i + 1] = y
            }
            return KiteTextLine(text, bounds, edges, vertical = true, slope = lean)
        }
        if (dx != 0.0) {
            // Horizontal: exact edges, coerced monotonic the way the line runs.
            var x = first.first
            edges[0] = x
            for (i in chars.indices) {
                val p = display.transformPoint(chars[i].end.first, chars[i].end.second)
                if (if (dx > 0) p.first > x else p.first < x) x = p.first
                edges[i + 1] = x
            }
            if (logical != null) {
                // The edges follow the logical order: a character of a right-to-left run starts at
                // its right edge. Inside a run each character ends where the next starts (#913).
                io.github.yuroyami.kitepdf.core.text.Bidi.logicalEdges(edges, logical.first, logical.second).copyInto(edges)
            }
        } else {
            for (i in 0..text.length) {
                edges[i] = bounds.left + (bounds.right - bounds.left) * i / text.length
            }
        }
        return KiteTextLine(text, bounds, edges, slope = lean)
    }

    /** Even split of the span box for spans without recorded glyph geometry. */
    private fun evenEdges(s: PdfTextSpan): List<Pair<Double, Double>> {
        val n = maxOf(1, s.text.length)
        val y = (s.bounds.top + s.bounds.bottom) / 2
        return (0..s.text.length).map { k ->
            (s.bounds.left + (s.bounds.right - s.bounds.left) * k / n) to y
        }
    }
}
