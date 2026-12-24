package io.github.yuroyami.kitepdf.epub.css

/**
 * Media Queries 4 for a reader that shows its pages on a screen: whether a media query list
 * matches a viewport of [widthPt] by [heightPt] (CSS Conditional Rules 3, 6; #841).
 *
 * `all` and `screen` match, and `print`, `speech` and every other type do not, such as
 * `amzn-kf8`. The features read are `width`, `height`, `aspect-ratio`, `color` and `monochrome` as
 * a range or with `min-` and `max-`, and `orientation`, `grid`, `prefers-color-scheme` (light),
 * `hover` and `any-hover` (none, as `:hover` never matches), `pointer` and `any-pointer` (fine, as
 * a script gets mouse events and no touch events, #1277), and `prefers-reduced-motion` (no-preference) (#1400). Any other feature
 * and a value that a feature does not have are unknown, and so is `not` of them (3.1). A query whose
 * answer is unknown or that does not parse matches nothing, and an empty list matches. A height of
 * 0 means none is known, so a query of it is unknown.
 */
internal object MediaQueries {

    fun matches(list: String, widthPt: Double, heightPt: Double): Boolean {
        val text = collapsed(list)
        if (text.isEmpty()) return true
        return split(text).any { q -> parse(q)?.matches(Viewport(widthPt, heightPt)) == true }
    }

    /**
     * [list] as CSSOM, 4.2 serializes a media query list, which `MediaQueryList.media` answers (#1261):
     * lowercased, with one space after each colon and comma, and `not all` for a query that does not parse.
     */
    fun serialize(list: String): String {
        val text = collapsed(list)
        if (text.isEmpty()) return ""
        return split(text).joinToString(", ") { parse(it)?.text() ?: "not all" }
    }

    private class Viewport(val width: Double, val height: Double)

    private class Query(val negated: Boolean, val only: Boolean, val type: String?, val condition: Condition?) {
        fun matches(at: Viewport): Boolean {
            val holds = condition?.holds(at)
            if (type == null) return holds == true
            val typed = type == "all" || type == "screen"
            val all = if (condition == null) typed else if (!typed || holds == false) false else holds
            return all != null && all != negated
        }

        fun text(): String {
            val prefix = if (negated) "not " else if (only) "only " else ""
            if (condition == null) return prefix + type
            return if (type == null || (type == "all" && prefix.isEmpty())) condition.text() else "$prefix$type and ${condition.text()}"
        }
    }

    /** A condition is true, false, or unknown, which is null (Media Queries 4, 3.1). */
    private sealed class Condition {
        abstract fun holds(at: Viewport): Boolean?
        abstract fun text(): String

        class Not(val of: Condition) : Condition() {
            override fun holds(at: Viewport) = of.holds(at)?.not()
            override fun text() = "not ${of.text()}"
        }

        /** Every one of [parts], or one of them for [any]. */
        class Join(val parts: List<Condition>, val any: Boolean) : Condition() {
            override fun holds(at: Viewport): Boolean? {
                val answers = parts.map { it.holds(at) }
                return if (any in answers) any else if (null in answers) null else !any
            }

            override fun text() = parts.joinToString(if (any) " or " else " and ") { it.text() }
        }

        class Group(val of: Condition) : Condition() {
            override fun holds(at: Viewport) = of.holds(at)
            override fun text() = "(${of.text()})"
        }

        /** A feature: [name] alone for no [tests], or against each of them. */
        class Feature(val name: String, val tests: List<Pair<String, String>>, val source: String) : Condition() {
            override fun holds(at: Viewport): Boolean? {
                if (tests.isEmpty()) return alone(name, at)
                var all: Boolean? = true
                for ((sign, value) in tests) {
                    val one = compare(name, sign, value, at) ?: return null
                    if (!one) all = false
                }
                return all
            }

            override fun text() = "($source)"
        }

        /** What a later level of the specification may give a meaning (3, "general-enclosed"). */
        class Unknown(val source: String) : Condition() {
            override fun holds(at: Viewport): Boolean? = null
            override fun text() = source
        }
    }

    /** What the feature [name] says with no value: whether it is anything but zero or none (2.4.2). */
    private fun alone(name: String, at: Viewport): Boolean? = when (name) {
        "width" -> at.width > 0.0
        "height", "aspect-ratio" -> if (at.height > 0.0) true else null
        "orientation", "color", "prefers-color-scheme" -> true
        "monochrome", "grid" -> false
        in KEYWORDS -> KEYWORDS.getValue(name).let { (_, here) -> here != "none" && here != "no-preference" }
        else -> null
    }

    /** Whether the feature [name] is [sign] [value], or null for a feature or a value that is not known. */
    private fun compare(name: String, sign: String, value: String, at: Viewport): Boolean? {
        KEYWORDS[name]?.let { (values, here) -> return if (sign == "=" && value in values) value == here else null }
        val (actual, target) = when (name) {
            "width" -> at.width to length(value)
            "height" -> at.height.takeIf { it > 0.0 } to length(value)
            "aspect-ratio" -> (if (at.height > 0.0) at.width / at.height else null) to ratio(value)
            "color" -> COLOR_BITS to whole(value)
            "monochrome" -> 0.0 to whole(value)
            "grid" -> if (sign == "=") 0.0 to whole(value)?.takeIf { it <= 1.0 } else return null
            "orientation" -> return when {
                sign != "=" -> null
                value == "portrait" -> at.height <= 0.0 || at.height >= at.width
                value == "landscape" -> at.height > 0.0 && at.width > at.height
                else -> null
            }
            else -> return null
        }
        if (actual == null || target == null) return null
        return when (sign) {
            "<" -> actual < target - EPSILON
            "<=" -> actual <= target + EPSILON
            ">" -> actual > target + EPSILON
            ">=" -> actual >= target - EPSILON
            else -> kotlin.math.abs(actual - target) <= EPSILON
        }
    }

    // ---- the syntax ----

    private fun parse(q: String): Query? {
        if (q.isEmpty()) return null
        Parser(q).run { condition(orAllowed = true, 0)?.takeIf { atEnd() } }?.let { return Query(negated = false, only = false, type = null, it) }
        val p = Parser(q)
        val negated = p.word("not")
        val only = !negated && p.word("only")
        val type = p.ident()?.takeIf { it !in NOT_TYPES } ?: return null
        if (p.atEnd()) return Query(negated, only, type, null)
        if (!p.word("and")) return null
        val condition = p.condition(orAllowed = false, 0)?.takeIf { p.atEnd() } ?: return null
        return Query(negated, only, type, condition)
    }

    /** Reads [s], which has single spaces and is lowercase. */
    private class Parser(private val s: String) {
        private var at = 0

        fun atEnd(): Boolean { space(); return at == s.length }

        private fun space() { while (at < s.length && s[at] == ' ') at++ }

        /** Takes the word [w], which no parenthesis follows, as that makes a function of it. */
        fun word(w: String): Boolean {
            space()
            if (!s.startsWith(w, at) || at + w.length >= s.length || s[at + w.length] != ' ') return false
            at += w.length
            return true
        }

        fun ident(): String? {
            space()
            val from = at
            while (at < s.length && isName(s[at])) at++
            val word = s.substring(from, at)
            return word.takeIf { it.isNotEmpty() && !it[0].isDigit() && (at == s.length || s[at] != '(') && word != "-" }
        }

        fun condition(orAllowed: Boolean, depth: Int): Condition? {
            if (word("not")) return inParens(depth)?.let { Condition.Not(it) }
            val first = inParens(depth) ?: return null
            val parts = arrayListOf(first)
            val joint = if (word("and")) "and" else if (orAllowed && word("or")) "or" else return first
            do { parts += inParens(depth) ?: return null } while (word(joint))
            return Condition.Join(parts, any = joint == "or")
        }

        private fun inParens(depth: Int): Condition? {
            space()
            val from = at
            while (at < s.length && isName(s[at])) at++
            if (at == s.length || s[at] != '(') { at = from; return null }
            val named = at > from
            val open = at
            var level = 0
            while (at < s.length) {
                val c = s[at++]
                if (c == '(') level++
                if (c == ')' && --level == 0) break
            }
            if (level != 0) return null
            val source = s.substring(from, at)
            // Deeper than any style sheet goes: a level takes stack, and the text comes from the book.
            if (named || depth >= MAX_DEPTH) return Condition.Unknown(source)
            val inner = s.substring(open + 1, at - 1).trim()
            if (inner.isEmpty()) return null
            Parser(inner).run { condition(orAllowed = true, depth + 1)?.takeIf { atEnd() } }?.let { return Condition.Group(it) }
            return feature(inner) ?: Condition.Unknown(source)
        }

        private fun feature(inner: String): Condition.Feature? {
            val colon = inner.indexOf(':')
            if (colon >= 0) {
                val given = inner.substring(0, colon).trim()
                val value = inner.substring(colon + 1).trim()
                val name = given.removePrefix("min-").removePrefix("max-")
                if (given != name && name !in RANGES) return null
                if (value.isEmpty() || !name.all(::isName)) return null
                val sign = if (given == name) "=" else if (given.startsWith("min-")) ">=" else "<="
                return Condition.Feature(name, listOf(sign to value), "$given: $value")
            }
            val parts = ArrayList<String>()
            val signs = ArrayList<String>()
            var from = 0
            var i = 0
            while (i < inner.length) {
                if (inner[i] !in "<>=") { i++; continue }
                val sign = if (inner[i] != '=' && i + 1 < inner.length && inner[i + 1] == '=') inner.substring(i, i + 2) else inner[i].toString()
                parts += inner.substring(from, i).trim()
                signs += sign
                i += sign.length
                from = i
            }
            parts += inner.substring(from).trim()
            if (parts.any { it.isEmpty() }) return null
            val source = parts.indices.joinToString(" ") { if (it < signs.size) "${parts[it]} ${signs[it]}" else parts[it] }
            fun turned(sign: String) = when (sign[0]) { '<' -> sign.replace('<', '>'); '>' -> sign.replace('>', '<'); else -> sign }
            return when (signs.size) {
                0 -> if (parts[0].all(::isName)) Condition.Feature(parts[0], emptyList(), source) else null
                1 -> if (parts[0] in RANGES) Condition.Feature(parts[0], listOf(signs[0] to parts[1]), source)
                else if (parts[1] in RANGES) Condition.Feature(parts[1], listOf(turned(signs[0]) to parts[0]), source) else null
                // A feature between two values, which both signs point the same way from (2.4.3).
                2 -> if (parts[1] in RANGES && signs[0][0] == signs[1][0] && signs[0] != "=") {
                    Condition.Feature(parts[1], listOf(turned(signs[0]) to parts[0], signs[1] to parts[2]), source)
                } else {
                    null
                }
                else -> null
            }
        }

        private fun isName(c: Char): Boolean = c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c.code >= 128
    }

    /** [text] lowercased, with one space for each run of white space and none around it. */
    private fun collapsed(text: String): String = buildString(text.length) {
        for (c in text.lowercase()) if (!c.isWhitespace()) append(c) else if (isNotEmpty() && last() != ' ') append(' ')
    }.trimEnd()

    /** The queries of [text], between the commas outside parentheses. */
    private fun split(text: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var from = 0
        for ((i, c) in text.withIndex()) when (c) {
            '(' -> depth++
            ')' -> depth--
            ',' -> if (depth == 0) { out.add(text.substring(from, i).trim()); from = i + 1 }
        }
        out.add(text.substring(from).trim())
        return out
    }

    /** A length in points: CSS px are 3/4 pt, and em and rem are the initial 16 px (Media Queries 4, 1.3). */
    private fun length(v: String): Double? {
        val at = v.indexOfLast { it in '0'..'9' || it == '.' } + 1
        val n = number(v.substring(0, at)) ?: return null
        return when (v.substring(at)) {
            "" -> if (n == 0.0) 0.0 else null
            "px" -> n * 0.75
            "pt" -> n
            "pc" -> n * 12.0
            "in" -> n * 72.0
            "cm" -> n * 72.0 / 2.54
            "mm" -> n * 72.0 / 25.4
            "q" -> n * 72.0 / 101.6
            "em", "rem" -> n * 12.0
            else -> null
        }
    }

    /** A number of CSS, which Kotlin reads too, but not each of the texts that Kotlin takes for one. */
    private fun number(v: String): Double? =
        v.takeIf { it.isNotEmpty() && it.last() != '.' && it.all { c -> c in '0'..'9' || c in ".+-e" } }?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun whole(v: String): Double? = number(v)?.takeIf { it >= 0.0 && it % 1.0 == 0.0 }

    /** A ratio such as `16/9` or `1.5`; one over zero is endless (2.4.4 and CSS Values 4, 5.7). */
    private fun ratio(v: String): Double? {
        val parts = v.split('/').map { number(it.trim())?.takeIf { n -> n >= 0.0 } ?: return null }
        return when (parts.size) {
            1 -> parts[0]
            2 -> if (parts[1] == 0.0 && parts[0] == 0.0) null else parts[0] / parts[1]
            else -> null
        }
    }

    /** The features that have a range, which alone take `min-` and `max-` and a sign (2.4.3). */
    private val RANGES = setOf("width", "height", "aspect-ratio", "color", "monochrome")

    /** The features that have one of some words, each with the one here. */
    private val KEYWORDS = mapOf(
        "prefers-color-scheme" to (setOf("light", "dark") to "light"),
        "hover" to (setOf("none", "hover") to "none"),
        "any-hover" to (setOf("none", "hover") to "none"),
        "pointer" to (setOf("none", "coarse", "fine") to "fine"),
        "any-pointer" to (setOf("none", "coarse", "fine") to "fine"),
        "prefers-reduced-motion" to (setOf("no-preference", "reduce") to "no-preference"),
    )
    private const val COLOR_BITS = 8.0
    private const val EPSILON = 1e-6
    private const val MAX_DEPTH = 32
    private val NOT_TYPES = setOf("and", "or", "not", "only", "layer")
}
