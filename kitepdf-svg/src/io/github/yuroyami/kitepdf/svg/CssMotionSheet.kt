package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * What the style sheets of an SVG say about motion: the `@keyframes`, and the `animation` and
 * `transform-origin` of each element, which [SvgStyles] does not keep because no still picture
 * needs them.
 *
 * It takes more selectors than [SvgStyles] does, because loaders tell their parts apart with them:
 * types, classes, ids, attributes, combinators, `:nth-child()` and its relatives, and `:not()`.
 */
internal class CssMotionSheet(texts: List<String>, private val width: Double, private val height: Double) {

    /** One keyframe: where it is between 0 and 1, and its declarations in order. */
    class Keyframe(val offset: Double, val declarations: List<Pair<String, String>>)

    private class Declared(val name: String, val value: String, val important: Boolean)
    private class Rule(val selectors: List<Selector>, val declarations: List<Declared>)

    private val rules = ArrayList<Rule>()

    /** The keyframes by the name of their rule. The last rule of a name counts (CSS Animations 1, 3). */
    val keyframes = HashMap<String, List<Keyframe>>()

    init {
        for (text in texts) read(withoutComments(text), 0)
    }

    private fun read(s: String, depth: Int) {
        blocks(s) { prelude, body ->
            if (!prelude.startsWith('@')) {
                val declared = motion(declarations(body))
                if (declared.isNotEmpty()) selectors(prelude)?.let { rules += Rule(it, declared) }
                return@blocks
            }
            val name = prelude.drop(1).takeWhile { it.isLetterOrDigit() || it == '-' }.lowercase()
            val rest = prelude.drop(1 + name.length).trim()
            when {
                name.endsWith("keyframes") -> rest.trim('"', '\'').takeIf { it.isNotEmpty() }?.let { keyframes[it] = frames(body) }
                depth > MAX_NESTING -> Unit
                name == "media" -> if (mediaMatches(rest, width, height)) read(body, depth + 1)
                name == "supports" || name == "layer" -> read(body, depth + 1)
            }
        }
    }

    private fun frames(body: String): List<Keyframe> {
        val out = ArrayList<Keyframe>()
        blocks(body) { prelude, inner ->
            // An important declaration in a keyframe is in error (CSS Animations 1, 3).
            val declared = declarations(inner).filter { !it.important }.flatMap { if (it.name == "offset") offset(it) else listOf(it) }.map { it.name to it.value }
            val offsets = prelude.split(',').map { raw ->
                when (val s = raw.trim().lowercase()) {
                    "from" -> 0.0
                    "to" -> 1.0
                    else -> if (s.endsWith('%')) s.dropLast(1).toDoubleOrNull()?.div(100)?.takeIf { it in 0.0..1.0 } else null
                }
            }
            if (null !in offsets) for (o in offsets) out += Keyframe(o!!, declared)
        }
        return out.sortedBy { it.offset }
    }

    /**
     * What applies to [el] of the properties this class keeps: [host], the declarations that the
     * document around the SVG gives it, then the rules, then its own `style`.
     */
    fun of(el: KiteXmlNode.Element, host: String?): Map<String, String> {
        val values = HashMap<String, String>()
        val weights = HashMap<String, Long>()
        fun offer(d: Declared, weight: Long) {
            val w = if (d.important) weight + IMPORTANT else weight
            if (w >= (weights[d.name] ?: -1)) { weights[d.name] = w; values[d.name] = d.value }
        }
        fun own(text: String, weight: Long) { if (mentions(text)) for (d in motion(declarations(withoutComments(text)))) offer(d, weight) }
        el.attrs["transform-origin"]?.let { values["transform-origin"] = it; weights["transform-origin"] = 0 }
        if (host != null) own(host, 1)
        for (rule in rules) {
            var specificity = -1
            for (s in rule.selectors) if (s.specificity > specificity && s.matches(el)) specificity = s.specificity
            if (specificity >= 0) for (d in rule.declarations) offer(d, 2L + specificity)
        }
        el.attrs["style"]?.let { own(it, INLINE) }
        return values
    }

    /** Whether [el] may have motion of its own, apart from what the rules say. */
    val hasRules: Boolean get() = rules.isNotEmpty()

    companion object {
        private const val INLINE = 1L shl 40
        private const val IMPORTANT = 1L shl 41
        private const val MAX_NESTING = 16
        private val ANGLES = listOf("deg", "grad", "rad", "turn")

        /** The properties that are kept beside the parts of `animation`. */
        private val KEPT = setOf("transform-origin", "transform-box", "offset", "offset-path", "offset-rotate", "offset-distance", "translate", "rotate", "scale")

        /** The parts of the `animation` shorthand, with what each is when it is not said. */
        val PARTS: Map<String, String> = mapOf(
            "animation-name" to "none", "animation-duration" to "0s", "animation-timing-function" to "ease", "animation-delay" to "0s",
            "animation-iteration-count" to "1", "animation-direction" to "normal", "animation-fill-mode" to "none", "animation-play-state" to "running",
        )

        fun mentions(text: String): Boolean = "animation" in text || KEPT.any { it in text }

        private fun standard(name: String): String = when {
            name.startsWith("-webkit-") -> name.substring(8)
            name.startsWith("-moz-") -> name.substring(5)
            name.startsWith("-o-") -> name.substring(3)
            name.startsWith("-ms-") -> name.substring(4)
            else -> name
        }

        private fun motion(all: List<Declared>): List<Declared> = all.flatMap { d ->
            when {
                d.name == "animation" -> shorthand(d.value)?.map { (name, value) -> Declared(name, value, d.important) }.orEmpty()
                d.name == "offset" -> offset(d)
                d.name in PARTS || d.name in KEPT -> listOf(d)
                else -> emptyList()
            }
        }

        /** The parts of an `offset` value: the path, how far along it, and the turn. What comes after a `/` is the anchor (Motion Path 1, 2.7). */
        private fun offset(d: Declared): List<Declared> {
            val found = linkedMapOf("offset-path" to "none", "offset-distance" to "0px", "offset-rotate" to "auto")
            var turns = ""
            for (word in split(split(d.value, '/').firstOrNull() ?: return emptyList(), ' ')) {
                val w = word.lowercase()
                when {
                    w == "auto" || w == "reverse" || ANGLES.any { w.endsWith(it) && w.dropLast(it.length).toDoubleOrNull() != null } -> turns += " $word"
                    CssLength.parse(w, 16.0) != null -> found["offset-distance"] = word
                    w == "none" || '(' in w -> found["offset-path"] = word
                }
            }
            if (turns.isNotEmpty()) found["offset-rotate"] = turns.trim()
            return found.map { (name, value) -> Declared(name, value, d.important) }
        }

        /** The parts that an `animation` value gives, each a list with an entry for each animation, or null when it is in error (CSS Animations 1, 4.10). */
        private fun shorthand(raw: String): Map<String, String>? {
            val lists = PARTS.keys.associateWith { ArrayList<String>() }
            for (entry in split(raw, ',')) {
                val found = HashMap<String, String>()
                for (word in split(entry.trim(), ' ')) {
                    val w = word.lowercase()
                    fun put(name: String): Boolean = if (name in found) false else { found[name] = word; true }
                    val taken = when {
                        time(w) != null && w.last().isLetter() -> put("animation-duration") || put("animation-delay")
                        AnimationEasing.parse(w) != null -> put("animation-timing-function")
                        w == "infinite" || w.toDoubleOrNull() != null -> put("animation-iteration-count")
                        w in setOf("normal", "reverse", "alternate", "alternate-reverse") -> put("animation-direction")
                        w in setOf("forwards", "backwards", "both") -> put("animation-fill-mode")
                        w in setOf("running", "paused") -> put("animation-play-state")
                        else -> false
                    }
                    if (!taken && !put("animation-name")) return null
                }
                for ((name, list) in lists) list += found[name] ?: PARTS.getValue(name)
            }
            return lists.mapValues { it.value.joinToString(",") }
        }

        /** A CSS time in milliseconds, or null. */
        fun time(raw: String): Double? {
            val s = raw.trim().lowercase()
            return when {
                s.endsWith("ms") -> s.dropLast(2).toDoubleOrNull()
                s.endsWith("s") -> s.dropLast(1).toDoubleOrNull()?.times(1000)
                else -> null
            }?.takeIf { it.isFinite() }
        }

        /** The parts of [s] between [by], which does not count inside brackets and quotes. No part is empty. */
        fun split(s: String, by: Char): List<String> {
            val out = ArrayList<String>()
            var from = 0
            var at = 0
            fun part(to: Int) { s.substring(from, to).trim().let { if (it.isNotEmpty()) out += it } }
            while (at < s.length) {
                val c = if (s[at].isWhitespace()) ' ' else s[at]
                if (c == by) { part(at); at++; from = at } else at = skip(s, at)
            }
            part(s.length)
            return out
        }

        /** The place after the character at [at], or after the whole bracket or string that it opens. */
        private fun skip(s: String, at: Int): Int {
            var i = at
            var depth = 0
            do {
                when (val c = s[i]) {
                    '\\' -> i++
                    '"', '\'' -> { i++; while (i < s.length && s[i] != c) { if (s[i] == '\\') i++; i++ } }
                    '(', '[' -> depth++
                    ')', ']' -> depth--
                }
                i++
            } while (depth > 0 && i < s.length)
            return minOf(i, s.length)
        }

        private fun declarations(body: String): List<Declared> = split(body, ';').mapNotNull { part ->
            val colon = part.indexOf(':')
            if (colon <= 0) return@mapNotNull null
            var value = part.substring(colon + 1).trim()
            val bang = value.lastIndexOf('!')
            val important = bang >= 0 && value.substring(bang + 1).trim().equals("important", ignoreCase = true)
            if (important) value = value.substring(0, bang).trim()
            if (value.isEmpty()) null else Declared(standard(part.substring(0, colon).trim().lowercase()), value, important)
        }

        /** Calls [each] with the text before and in every block of [s]. */
        private inline fun blocks(s: String, each: (String, String) -> Unit) {
            var at = 0
            var from = 0
            while (at < s.length) {
                when (s[at]) {
                    ';' -> { at++; from = at }
                    '{' -> {
                        var depth = 1
                        var end = at + 1
                        while (end < s.length) {
                            if (s[end] == '{') depth++ else if (s[end] == '}' && --depth == 0) break
                            end = if (s[end] == '{' || s[end] == '}') end + 1 else skip(s, end)
                        }
                        val prelude = s.substring(from, at).replace("<!--", "").replace("-->", "").trim()
                        each(prelude, s.substring(at + 1, minOf(end, s.length)))
                        at = end + 1
                        from = at
                    }
                    '}' -> { at++; from = at }
                    else -> at = skip(s, at)
                }
            }
        }

        private fun withoutComments(s: String): String {
            if ("/*" !in s) return s
            return buildString(s.length) {
                var at = 0
                while (at < s.length) {
                    val open = s.indexOf("/*", at)
                    if (open < 0) { append(s, at, s.length); break }
                    append(s, at, open).append(' ')
                    at = s.indexOf("*/", open + 2).let { if (it < 0) s.length else it + 2 }
                }
            }
        }

        /**
         * Whether a media query list holds for a picture on a screen that may move (Media Queries 5).
         * A sheet for reduced motion does not: a viewer that follows that wish plays nothing at all.
         */
        private fun mediaMatches(raw: String, width: Double, height: Double): Boolean = split(raw.lowercase(), ',').any { query ->
            val negated = query.startsWith("not ")
            val holds = query.removePrefix("not ").removePrefix("only ").split(" and ").all { part ->
                val p = part.trim()
                if (!p.startsWith('(')) return@all p == "screen" || p == "all"
                val name = p.trim('(', ')', ' ').substringBefore(':').trim()
                val value = p.trim('(', ')', ' ').substringAfter(':', "").trim()
                fun length() = SvgImage.lengthOrNull(value, 16.0) ?: Double.NaN
                when (name) {
                    "prefers-reduced-motion" -> value == "no-preference"
                    "prefers-color-scheme" -> value == "light"
                    "min-width" -> width >= length()
                    "max-width" -> width <= length()
                    "min-height" -> height >= length()
                    "max-height" -> height <= length()
                    "orientation" -> value == if (width > height) "landscape" else "portrait"
                    else -> false
                }
            }
            holds != negated
        }

        /* ── selectors ─────────────────────────────────────────────────── */

        private class Selector(val compounds: List<Compound>, val specificity: Int) {
            fun matches(el: KiteXmlNode.Element): Boolean = matches(el, compounds.lastIndex)

            private fun matches(el: KiteXmlNode.Element, at: Int): Boolean {
                val c = compounds[at]
                if (!c.tests.all { it(el) }) return false
                if (at == 0) return true
                when (c.combinator) {
                    '>' -> return parentOf(el)?.let { matches(it, at - 1) } == true
                    '+' -> return siblings(el).let { s -> s.getOrNull(s.indexOf(el) - 1) }?.let { matches(it, at - 1) } == true
                    '~' -> return siblings(el).takeWhile { it !== el }.any { matches(it, at - 1) }
                    else -> {
                        var p = parentOf(el)
                        while (p != null) { if (matches(p, at - 1)) return true; p = parentOf(p) }
                        return false
                    }
                }
            }
        }

        private class Compound(val combinator: Char, val tests: List<(KiteXmlNode.Element) -> Boolean>)

        private fun parentOf(el: KiteXmlNode.Element): KiteXmlNode.Element? = el.parent?.takeUnless { it.tag.startsWith('#') }

        private fun siblings(el: KiteXmlNode.Element): List<KiteXmlNode.Element> =
            el.parent?.children?.filterIsInstance<KiteXmlNode.Element>() ?: listOf(el)

        private fun selectors(raw: String): List<Selector>? = split(raw, ',').map { selector(it) ?: return null }.takeIf { it.isNotEmpty() }

        private fun selector(raw: String): Selector? {
            val compounds = ArrayList<Compound>()
            var weight = 0
            var i = 0
            var combinator = ' '
            val s = raw.trim()
            while (i < s.length) {
                val tests = ArrayList<(KiteXmlNode.Element) -> Boolean>()
                val start = i
                while (i < s.length && !s[i].isWhitespace() && s[i] !in ">+~") {
                    fun ident(): String? {
                        val from = i
                        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '-' || s[i] == '_' || s[i] == '\\' || s[i].code >= 0x80)) i++
                        return s.substring(from, i).replace("\\", "").takeIf { it.isNotEmpty() }
                    }
                    when (s[i]) {
                        '*' -> i++
                        '.' -> { i++; val name = ident() ?: return null; weight += 1 shl 10; tests += { e -> e.attrs["class"]?.let { c -> name in c.split(' ', '\t', '\n', '\r') } == true } }
                        '#' -> { i++; val name = ident() ?: return null; weight += 1 shl 20; tests += { e -> e.attrs["id"] == name } }
                        '[' -> {
                            val end = s.indexOf(']', i)
                            if (end < 0) return null
                            tests += attribute(s.substring(i + 1, end)) ?: return null
                            weight += 1 shl 10
                            i = end + 1
                        }
                        ':' -> {
                            i++
                            val name = ident()?.lowercase() ?: return null
                            var argument = ""
                            if (i < s.length && s[i] == '(') { val end = skip(s, i); argument = s.substring(i + 1, maxOf(i + 1, end - 1)); i = end }
                            tests += pseudo(name, argument) ?: return null
                            weight += if (name == "not") selector(argument)?.specificity ?: 0 else 1 shl 10
                        }
                        else -> { if (i != start) return null; val name = ident()?.lowercase() ?: return null; weight += 1; tests += { e -> e.tag == name } }
                    }
                }
                if (i == start) return null
                compounds += Compound(combinator, tests)
                combinator = ' '
                while (i < s.length && (s[i].isWhitespace() || s[i] in ">+~")) { if (!s[i].isWhitespace()) { if (combinator != ' ') return null; combinator = s[i] }; i++ }
            }
            return if (compounds.isEmpty() || combinator != ' ') null else Selector(compounds, weight)
        }

        private fun attribute(raw: String): ((KiteXmlNode.Element) -> Boolean)? {
            val name = raw.takeWhile { it.isLetterOrDigit() || it in "-_:" }.substringAfterLast(':').lowercase()
            if (name.isEmpty()) return null
            val rest = raw.substring(raw.takeWhile { it.isLetterOrDigit() || it in "-_:" }.length).trim()
            if (rest.isEmpty()) return { e -> name in e.attrs }
            val operator = rest.takeWhile { it in "~|^$*=" }
            val value = rest.substring(operator.length).trim().trim('"', '\'')
            return when (operator) {
                "=" -> { e -> e.attrs[name] == value }
                "~=" -> { e -> e.attrs[name]?.split(' ')?.contains(value) == true }
                "|=" -> { e -> e.attrs[name].let { it == value || it?.startsWith("$value-") == true } }
                "^=" -> { e -> value.isNotEmpty() && e.attrs[name]?.startsWith(value) == true }
                "$=" -> { e -> value.isNotEmpty() && e.attrs[name]?.endsWith(value) == true }
                "*=" -> { e -> value.isNotEmpty() && e.attrs[name]?.contains(value) == true }
                else -> null
            }
        }

        private fun pseudo(name: String, argument: String): ((KiteXmlNode.Element) -> Boolean)? {
            fun nth(raw: String, last: Boolean, typed: Boolean): ((KiteXmlNode.Element) -> Boolean)? {
                val (a, b) = step(raw) ?: return null
                return { e ->
                    val list = siblings(e).let { s -> if (typed) s.filter { it.tag == e.tag } else s }
                    val n = (if (last) list.size - list.indexOf(e) else list.indexOf(e) + 1) - b
                    if (a == 0) n == 0 else n % a == 0 && n / a >= 0
                }
            }
            return when (name) {
                "nth-child" -> nth(argument, last = false, typed = false)
                "nth-last-child" -> nth(argument, last = true, typed = false)
                "nth-of-type" -> nth(argument, last = false, typed = true)
                "nth-last-of-type" -> nth(argument, last = true, typed = true)
                "first-child" -> nth("1", last = false, typed = false)
                "last-child" -> nth("1", last = true, typed = false)
                "first-of-type" -> nth("1", last = false, typed = true)
                "last-of-type" -> nth("1", last = true, typed = true)
                "only-child" -> { e -> siblings(e).size == 1 }
                "root" -> { e -> parentOf(e) == null }
                "not" -> selector(argument)?.takeIf { it.compounds.size == 1 }?.let { inner -> { e -> !inner.matches(e) } }
                // Nothing is under a pointer or has the focus in a picture that plays by itself.
                "hover", "active", "focus", "focus-within", "focus-visible", "target" -> { _ -> false }
                else -> null
            }
        }

        /** `an+b` (CSS Syntax 3, 6): the step and the offset. */
        private fun step(raw: String): Pair<Int, Int>? {
            val s = raw.lowercase().filter { !it.isWhitespace() }
            if (s == "odd") return 2 to 1
            if (s == "even") return 2 to 0
            val n = s.indexOf('n')
            if (n < 0) return s.toIntOrNull()?.let { 0 to it }
            val a = when (val t = s.substring(0, n)) { "", "+" -> 1; "-" -> -1; else -> t.toIntOrNull() ?: return null }
            val b = s.substring(n + 1).let { if (it.isEmpty()) 0 else it.toIntOrNull() ?: return null }
            return a to b
        }
    }
}
