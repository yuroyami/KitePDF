package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A `clip-path` that is a basic shape, a box or both (CSS Masking 1, 5.1; CSS Shapes 1, 3; #1464): `circle()`,
 * `ellipse()`, `inset()`, `polygon()` and `path()`.
 */
internal class SvgClipShape private constructor(
    /** The word for the box that the shape counts from, or null for the one of the element with its stroke. */
    val box: String?,
    private val name: String?,
    private val arguments: String,
    /** The value that it was read from. */
    val text: String,
) {
    /** The shape in the space where [on] is its box, with its fill rule, or null for one that does not read. */
    fun path(on: SvgBox, units: SvgUnits, image: SvgImage): SvgImage.ClipRegion? = Reader(on, units).run {
        when (name) {
            null -> rounded(0.0, 0.0, on.width, on.height, null)
            "circle" -> round(circle = true)
            "ellipse" -> round(circle = false)
            "inset" -> inset()
            "polygon" -> polygon()
            else -> drawn(image)
        }
    }

    private inner class Reader(private val on: SvgBox, private val units: SvgUnits) {
        private fun length(raw: String, reference: Double): Double? = SvgImage.lengthIn(raw, units, reference)?.takeIf { it.isFinite() }

        fun round(circle: Boolean): SvgImage.ClipRegion? {
            val words = SvgStyles.words(arguments)
            val at = words.indexOfFirst { it.equals("at", ignoreCase = true) }
            val sizes = if (at < 0) words else words.take(at)
            val (x, y) = (if (at < 0) on.width / 2 to on.height / 2 else position(words.drop(at + 1))) ?: return null
            fun side(word: String?, near: Double, far: Double, reference: Double): Double? = when (word?.lowercase()) {
                null, "closest-side" -> minOf(abs(near), abs(far))
                "farthest-side" -> maxOf(abs(near), abs(far))
                else -> length(word, reference)?.takeIf { it >= 0 }
            }
            val (rx, ry) = if (circle) {
                if (sizes.size > 1) return null
                val across = side(sizes.firstOrNull(), x, on.width - x, sqrt((on.width * on.width + on.height * on.height) / 2)) ?: return null
                val down = side(sizes.firstOrNull(), y, on.height - y, sqrt((on.width * on.width + on.height * on.height) / 2)) ?: return null
                (if (sizes.firstOrNull().equals("farthest-side", ignoreCase = true)) maxOf(across, down) else minOf(across, down)).let { it to it }
            } else {
                if (sizes.size != 0 && sizes.size != 2) return null
                (side(sizes.getOrNull(0), x, on.width - x, on.width) ?: return null) to (side(sizes.getOrNull(1), y, on.height - y, on.height) ?: return null)
            }
            return SvgImage.ClipRegion(oval(on.x + x, on.y + y, rx, ry), evenOdd = false)
        }

        /** A position of one to four words (CSS Values 4, 9.3). */
        private fun position(words: List<String>): Pair<Double, Double>? {
            val w = words.map { it.lowercase() }
            fun edge(word: String): Double? = when (word) { "left", "top" -> 0.0; "right", "bottom" -> 1.0; "center" -> 0.5; else -> null }
            fun place(word: String, reference: Double) = edge(word)?.let { it * reference } ?: length(word, reference)
            fun across(word: String) = word == "left" || word == "right"
            fun down(word: String) = word == "top" || word == "bottom"
            return when (w.size) {
                1 -> if (down(w[0])) on.width / 2 to place(w[0], on.height)!! else (place(w[0], on.width) ?: return null) to on.height / 2
                2 -> {
                    // Only two words may stand the other way round.
                    val swapped = down(w[0]) || across(w[1])
                    if (swapped && w.any { edge(it) == null }) return null
                    val (a, b) = if (swapped) w[1] to w[0] else w[0] to w[1]
                    if (down(a) || across(b)) return null
                    (place(a, on.width) ?: return null) to (place(b, on.height) ?: return null)
                }
                4 -> {
                    val (h, v) = if (across(w[0])) w.take(2) to w.drop(2) else w.drop(2) to w.take(2)
                    if (!across(h[0]) || !down(v[0])) return null
                    val dx = length(h[1], on.width) ?: return null
                    val dy = length(v[1], on.height) ?: return null
                    (if (h[0] == "left") dx else on.width - dx) to (if (v[0] == "top") dy else on.height - dy)
                }
                else -> null
            }
        }

        fun inset(): SvgImage.ClipRegion? {
            val words = SvgStyles.words(arguments.replace("/", " / "))
            val at = words.indexOfFirst { it.equals("round", ignoreCase = true) }
            val sides = sides(if (at < 0) words else words.take(at)) { word, i -> length(word, if (i % 2 == 0) on.height else on.width) } ?: return null
            val radii = if (at < 0) null else {
                val rest = words.drop(at + 1)
                val slash = rest.indexOf("/")
                fun of(part: List<String>, reference: Double) = sides(part) { word, _ -> length(word, reference)?.takeIf { it >= 0 } }
                val across = of(if (slash < 0) rest else rest.take(slash), on.width) ?: return null
                across to (of(if (slash < 0) rest else rest.drop(slash + 1), on.height) ?: return null)
            }
            return rounded(sides[3], sides[0], on.width - sides[1], on.height - sides[2], radii)
        }

        /** One to four values as the four sides or corners that they stand for (CSS Box 3, 4.2). */
        private fun sides(words: List<String>, read: (String, Int) -> Double?): List<Double>? {
            if (words.size !in 1..4) return null
            return (0..3).map { i -> read(words.getOrNull(i) ?: words.getOrNull(i - 2) ?: words[0], i) ?: return null }
        }

        /** The rectangle between two corners, its own corners rounded by [radii], across and down (CSS Backgrounds 3, 4). */
        fun rounded(x0: Double, y0: Double, x1: Double, y1: Double, radii: Pair<List<Double>, List<Double>>?): SvgImage.ClipRegion {
            val b = KitePath.Builder()
            val w = x1 - x0
            val h = y1 - y0
            if (w <= 0 || h <= 0) return SvgImage.ClipRegion(b.build(), evenOdd = false)
            val (rx, ry) = radii ?: (ZERO to ZERO)
            // Corners that meet shrink together.
            val fit = listOf(w / (rx[0] + rx[1]), w / (rx[2] + rx[3]), h / (ry[0] + ry[3]), h / (ry[1] + ry[2]), 1.0).filter { !it.isNaN() }.min()
            fun x(i: Int) = if (ry[i] > 0) rx[i] * fit else 0.0
            fun y(i: Int) = if (rx[i] > 0) ry[i] * fit else 0.0
            val l = on.x + x0; val t = on.y + y0; val r = on.x + x1; val m = on.y + y1
            val k = 1 - CURVE
            b.moveTo(l + x(0), t)
            b.lineTo(r - x(1), t); b.curveTo(r - x(1) * k, t, r, t + y(1) * k, r, t + y(1))
            b.lineTo(r, m - y(2)); b.curveTo(r, m - y(2) * k, r - x(2) * k, m, r - x(2), m)
            b.lineTo(l + x(3), m); b.curveTo(l + x(3) * k, m, l, m - y(3) * k, l, m - y(3))
            b.lineTo(l, t + y(0)); b.curveTo(l, t + y(0) * k, l + x(0) * k, t, l + x(0), t)
            b.close()
            return SvgImage.ClipRegion(b.build(), evenOdd = false)
        }

        fun polygon(): SvgImage.ClipRegion? {
            var points = commas(arguments)
            val rule = ruleOf(points[0])
            if (rule != null) points = points.drop(1)
            if (points.isEmpty()) return null
            val b = KitePath.Builder()
            for ((i, point) in points.withIndex()) {
                val words = SvgStyles.words(point).takeIf { it.size == 2 } ?: return null
                val x = on.x + (length(words[0], on.width) ?: return null)
                val y = on.y + (length(words[1], on.height) ?: return null)
                if (i == 0) b.moveTo(x, y) else b.lineTo(x, y)
            }
            b.close()
            return SvgImage.ClipRegion(b.build(), rule ?: false)
        }

        fun drawn(image: SvgImage): SvgImage.ClipRegion? {
            val rule = if (arguments.trim().startsWith('"') || arguments.trim().startsWith('\'')) null else ruleOf(arguments.substringBefore(',')) ?: return null
            val text = (if (rule == null) arguments else arguments.substringAfter(',')).trim()
            if (text.length < 2 || text[0] != '"' && text[0] != '\'' || text.last() != text[0]) return null
            val path = SvgImage.parsePathData(text.substring(1, text.length - 1)).takeIf { it.segments.isNotEmpty() } ?: return null
            return SvgImage.ClipRegion(image.transformPath(path, KiteMatrix.translation(on.x, on.y)), rule ?: false)
        }

        /** Whether the fill rule that [word] names is evenodd, or null for no rule. */
        private fun ruleOf(word: String): Boolean? = when (word.trim().lowercase()) { "evenodd" -> true; "nonzero" -> false; else -> null }
    }

    companion object {
        private const val CURVE = 0.5522847498
        private val ZERO = listOf(0.0, 0.0, 0.0, 0.0)
        private val SHAPES = setOf("circle", "ellipse", "inset", "polygon", "path")
        private val BOXES = setOf("border-box", "padding-box", "content-box", "margin-box", "fill-box", "stroke-box", "view-box")

        /** The shape of the value [raw], or null for `none`, a `url()` and a value of another kind. */
        fun of(raw: String?): SvgClipShape? {
            val s = raw?.trim() ?: return null
            val open = s.indexOf('(')
            if (open < 0) return s.lowercase().takeIf { it in BOXES }?.let { SvgClipShape(it, null, "", s) }
            // The end of a style closes what is open (CSS Syntax 3, 5.4.9).
            val close = s.lastIndexOf(')').takeIf { it > open } ?: s.length
            val head = s.substring(0, open).trim().lowercase().split(' ')
            val rest = s.drop(close + 1).trim().lowercase()
            val name = head.last().takeIf { it in SHAPES } ?: return null
            val box = (if (head.size > 1) head[0] else rest.ifEmpty { null })
            if (head.size > 2 || box != null && box !in BOXES || head.size > 1 && rest.isNotEmpty()) return null
            return SvgClipShape(box, name, s.substring(open + 1, close), s)
        }

        /** The parts of [s] between the commas that stand in no parentheses. */
        private fun commas(s: String): List<String> {
            val out = ArrayList<String>()
            var from = 0
            var depth = 0
            for ((i, c) in s.withIndex()) when (c) {
                '(' -> depth++
                ')' -> depth--
                ',' -> if (depth == 0) { out += s.substring(from, i); from = i + 1 }
            }
            out += s.substring(from)
            return out
        }

        private fun oval(cx: Double, cy: Double, rx: Double, ry: Double): KitePath {
            val b = KitePath.Builder()
            if (rx <= 0 || ry <= 0) return b.build()
            val x = rx * CURVE
            val y = ry * CURVE
            b.moveTo(cx + rx, cy)
            b.curveTo(cx + rx, cy + y, cx + x, cy + ry, cx, cy + ry)
            b.curveTo(cx - x, cy + ry, cx - rx, cy + y, cx - rx, cy)
            b.curveTo(cx - rx, cy - y, cx - x, cy - ry, cx, cy - ry)
            b.curveTo(cx + x, cy - ry, cx + rx, cy - y, cx + rx, cy)
            b.close()
            return b.build()
        }
    }
}
