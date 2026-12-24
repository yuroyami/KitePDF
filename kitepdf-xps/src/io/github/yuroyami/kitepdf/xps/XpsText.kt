package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.text.Bidi
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import kotlin.math.abs

/**
 * One glyph of a run to write, in the order of its text. Lengths are in hundredths of the font size,
 * along the direction of the text, as `Indices` has them (ECMA-388, 12.1.3).
 *
 * @property pen how far its origin is from the start of the run, exactly.
 * @property next how far the origin after it is.
 */
internal class XpsRunGlyph(val gid: Int, val text: String, val pen: Double, val next: Double, val u: Double = 0.0, val v: Double = 0.0)

/** What of [text] a document can hold: no character that XML forbids, no half of a pair, and a space for a tab or a line break. */
internal fun plainText(text: String): String {
    fun fits(i: Int): Boolean {
        val c = text[i]
        return when {
            c.isHighSurrogate() -> i + 1 < text.length && text[i + 1].isLowSurrogate()
            c.isLowSurrogate() -> i > 0 && text[i - 1].isHighSurrogate()
            else -> c >= ' ' && c < '\uFFFE' && c !in '\u007F'..'\u009F'
        }
    }
    if (text.indices.all(::fits)) return text
    return buildString { for (i in text.indices) if (fits(i)) append(text[i]) else if (text[i].isWhitespace()) append(' ') }
}

/** The attributes `UnicodeString` and `Indices` of a run in [font], each with the space before it. */
internal fun runAttributes(font: XpsFontPart, run: List<XpsRunGlyph>, bold: Boolean, sideways: Boolean): XpsMarkup {
    class Cluster(var text: String, var glyphs: Int)
    val clusters = ArrayList<Cluster>()
    for (g in run) {
        val text = plainText(g.text)
        val last = clusters.lastOrNull()
        when {
            // A glyph without text belongs to the text before it, or to the first text there is: 0 characters are no cluster (12.1.3.1).
            last == null || (text.isNotEmpty() && last.text.isNotEmpty()) -> clusters += Cluster(text, 1)
            else -> { last.glyphs++; if (last.text.isEmpty()) last.text = text }
        }
    }
    val unicode = clusters.joinToString("") { it.text }
    val out = XpsMarkup()
    if (unicode.isNotEmpty()) {
        // An opening brace at the start would be a markup extension (M5.7).
        out.add(" UnicodeString=\"").add(if (unicode[0] == '{') "{}" else "").add(XmlEscape.attribute(unicode)).add("\"")
    }
    class Entry(val before: String, val gid: Int, val after: String)
    val entries = ArrayList<Entry>(run.size)
    var pen = 0.0
    var at = 0
    for (cluster in clusters) {
        val one = cluster.text.length == 1 && cluster.glyphs == 1
        for (k in 0 until cluster.glyphs) {
            val g = run[at++]
            val u = g.u + g.pen - pen
            val natural = font.advanceOf(g.gid) + if (bold) 2.0 else 0.0
            // The exact place of the next glyph less what was written so far, so rounding does not add up (M5.6).
            val wanted = g.next - pen
            val advance = if (!sideways && abs(wanted - natural) < 5e-3) "" else wanted.coerceAtLeast(0.0).toPlainDecimal(2)
            pen += if (advance.isEmpty()) natural else advance.toDouble()
            // Less than the 1/30 of a hundredth of the size is the rounding of the advance before it, which nobody sees.
            val offsets = (if (abs(u) < 0.03) 0.0 else u).toPlainDecimal(3).let { x -> g.v.toPlainDecimal(3).let { y -> if (x == "0" && y == "0") "" else ",$x,$y" } }
            val before = if (k == 0 && !one && unicode.isNotEmpty()) "(${cluster.text.length}:${cluster.glyphs})" else ""
            val named = !(one && font.maps(cluster.text[0].code, g.gid))
            entries += Entry(before, if (named) g.gid else -1, if (advance.isEmpty() && offsets.isEmpty()) "" else ",$advance$offsets")
        }
    }
    while (entries.isNotEmpty() && entries.last().let { it.before.isEmpty() && it.gid < 0 && it.after.isEmpty() }) entries.removeAt(entries.lastIndex)
    if (entries.isEmpty()) return out
    return out.add(" Indices=\"").later {
        entries.joinToString(";") { e -> e.before + (if (e.gid < 0) "" else font.numberOf(e.gid).toString()) + e.after }
    }.add("\"")
}

/** The parts of a line of text that run one way, in the order that they stand on the page. */
internal class XpsTextRun(val rightToLeft: Boolean, val glyphs: List<XpsRunGlyph>, val width: Double)

/**
 * Lays out one line with the font's character map, its kerning, its positioning and its marks, and
 * the order that the Unicode Bidirectional Algorithm gives. Forms that a letter takes by its
 * neighbours, as in Arabic, need a shaper, whose glyphs [XpsPageScope.glyphs] takes.
 */
internal fun layoutText(face: XpsTypeface, line: String, kerning: Boolean, rightToLeft: Boolean?, bold: Boolean): List<XpsTextRun> {
    val text = plainText(line)
    val starts = ArrayList<Int>()
    var i = 0
    while (i < text.length) { starts += i; i += if (text[i].isHighSurrogate()) 2 else 1 }
    if (starts.isEmpty()) return emptyList()
    val codes = IntArray(starts.size) { codePointAt(text, starts[it]) }
    val base = Bidi.baseLevel(codes, rightToLeft?.let { if (it) 1 else 0 })
    val levels = Bidi.resolveLevels(codes, base)
    val runs = ArrayList<IntRange>()
    for (k in codes.indices) if (k == 0 || levels[k] != levels[k - 1]) runs += k..k else runs[runs.lastIndex] = runs.last().first..k
    val order = Bidi.reorderVisually(IntArray(runs.size) { levels[runs[it].first] })
    return order.map { layoutRun(face, text, codes, starts, runs[it], levels[runs[it].first] % 2 == 1, kerning, bold) }
}

private fun layoutRun(
    face: XpsTypeface, text: String, codes: IntArray, starts: List<Int>, range: IntRange, rtl: Boolean, kerning: Boolean, bold: Boolean,
): XpsTextRun {
    val em = 100.0 / face.ttf.unitsPerEm
    val n = range.last - range.first + 1
    val gids = IntArray(n) { k ->
        val code = codes[range.first + k]
        // A bracket in right-to-left text opens the other way (UAX 9, L4), and a consumer of XPS does not turn it.
        (if (rtl) mirrored(code).let { face.glyphOf(it).takeIf { g -> g != 0 } } else null) ?: face.glyphOf(code)
    }
    val natural = IntArray(n) { face.ttf.advanceWidth(gids[it]) }
    val moved = face.positioning?.takeIf { it.moves(null) }?.position(gids, natural, rtl)
    val glyphs = ArrayList<XpsRunGlyph>(n)
    var pen = 0.0
    var letter = -1
    var letterX = 0.0
    var letterY = 0.0
    for (k in 0 until n) {
        val gid = gids[k]
        val code = codes[range.first + k]
        val own = natural[k] * em
        val x = (moved?.xOffset?.get(k) ?: 0) * em
        var advance = (moved?.xAdvance?.get(k) ?: natural[k]) * em
        if (kerning && k + 1 < n) advance += (face.kern?.between(gid, gids[k + 1]) ?: 0) * em
        if (bold && natural[k] > 0) advance += 2.0
        // Where the origin of the glyph is on the page, from the start of the run: to the right, or to the left when that is negative.
        var left = if (rtl) -(pen + advance) + x else pen + x
        var up = (moved?.yOffset?.get(k) ?: 0) * em
        val attached = if (letter >= 0 && isMark(code)) face.marks?.offset(gids[letter], gid) else null
        if (attached != null) {
            left = letterX + attached.first * em
            up = letterY + attached.second * em
        } else if (!isMark(code)) {
            letter = k; letterX = left; letterY = up
        }
        val u = if (rtl) -pen - own - left else left - pen
        val start = starts[range.first + k]
        glyphs += XpsRunGlyph(gid, text.substring(start, start + if (code > 0xFFFF) 2 else 1), pen, pen + advance, u, up)
        pen += advance
    }
    return XpsTextRun(rtl, glyphs, pen)
}

private fun isMark(code: Int): Boolean = code < 0x10000 && code.toChar().category.let { it == CharCategory.NON_SPACING_MARK || it == CharCategory.ENCLOSING_MARK }

internal fun codePointAt(s: String, i: Int): Int {
    val c = s[i]
    return if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) 0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00) else c.code
}

/** The bracket or the arrow that [code] becomes in right-to-left text, or [code] itself (Unicode, BidiMirroring.txt, the common ones). */
private fun mirrored(code: Int): Int {
    val at = if (code < 0x10000) MIRRORED.indexOf(code.toChar()) else -1
    return if (at < 0) code else MIRRORED[at xor 1].code
}

private const val MIRRORED = "()[]{}<>\u00AB\u00BB\u2039\u203A\u2264\u2265\u2045\u2046\u207D\u207E\u208D\u208E\u2208\u220B\u226A\u226B\u2308\u2309\u230A\u230B\u27E8\u27E9\u27EA\u27EB\u3008\u3009\u300A\u300B\u300C\u300D\u300E\u300F\u3010\u3011\u3014\u3015\u3016\u3017\u3018\u3019\u301A\u301B\uFF08\uFF09\uFF1C\uFF1E\uFF3B\uFF3D\uFF5B\uFF5D\uFF5F\uFF60\uFF62\uFF63"
