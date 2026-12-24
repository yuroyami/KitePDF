package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.XmlElement

/**
 * A list of CSS selectors (Selectors 4) that finds elements to edit: types, `*`, `#id`, `.class`, the
 * attribute tests, the four combinators, and the pseudo-classes about where an element stands. Names
 * match with their case, as in every XML document. A type matches without its prefix.
 */
internal class SvgSelector private constructor(private val alternatives: List<List<Step>>) {

    /** A compound, and the combinator between it and the compound before it: ` `, `>`, `+` or `~`. */
    private class Step(val combinator: Char, val tests: List<(XmlElement) -> Boolean>)

    fun matches(e: XmlElement): Boolean = alternatives.any { matches(e, it, it.lastIndex) }

    private fun matches(e: XmlElement, steps: List<Step>, at: Int): Boolean {
        val step = steps[at]
        if (!step.tests.all { it(e) }) return false
        if (at == 0) return true
        when (step.combinator) {
            '>' -> return e.parent?.let { matches(it, steps, at - 1) } == true
            '+' -> return siblings(e).let { all -> all.getOrNull(all.indexOfFirst { it === e } - 1) }?.let { matches(it, steps, at - 1) } == true
            '~' -> return siblings(e).takeWhile { it !== e }.any { matches(it, steps, at - 1) }
            else -> {
                var up = e.parent
                while (up != null) {
                    if (matches(up, steps, at - 1)) return true
                    up = up.parent
                }
                return false
            }
        }
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun fail(why: String): Nothing = throw IllegalArgumentException("\"$s\" is no selector: $why at ${i + 1}")

        private fun space(): Boolean {
            val from = i
            while (i < s.length && s[i].isWhitespace()) i++
            return i > from
        }

        fun all(): SvgSelector = list().also { if (i < s.length) fail("there is a \"${s[i]}\"") }

        private fun list(): SvgSelector {
            val out = ArrayList<List<Step>>()
            while (true) {
                out.add(complex())
                if (i < s.length && s[i] == ',') i++ else return SvgSelector(out)
            }
        }

        private fun complex(): List<Step> {
            space()
            val steps = arrayListOf(Step(' ', compound()))
            while (true) {
                val gap = space()
                val c = s.getOrNull(i)
                if (c == null || c == ',' || c == ')') return steps
                if (c == '>' || c == '+' || c == '~') { i++; space(); steps.add(Step(c, compound())) }
                else if (gap) steps.add(Step(' ', compound()))
                else fail("there is a \"$c\"")
            }
        }

        /** An identifier (CSS Syntax 3, 4.3.11), where a backslash takes the next character as it is. */
        private fun name(colon: Boolean = false): String {
            val out = StringBuilder()
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) { out.append(s[i + 1]); i += 2; continue }
                if (!(c.isLetterOrDigit() || c == '-' || c == '_' || c > '\u007F' || (colon && c == ':'))) break
                out.append(c)
                i++
            }
            if (out.isEmpty()) fail("a name is missing")
            return out.toString()
        }

        private fun compound(): List<(XmlElement) -> Boolean> {
            val tests = ArrayList<(XmlElement) -> Boolean>()
            val from = i
            if (i < s.length && s[i] == '*') { i++; tests.add { true } }
            else if (i < s.length && (s[i].isLetter() || s[i] == '_' || s[i] == '\\')) name().let { type -> tests.add { it.localName == type } }
            while (i < s.length) {
                when (s[i]) {
                    '#' -> { i++; name().let { id -> tests.add { it["id"] == id || it["xml:id"] == id } } }
                    '.' -> { i++; name().let { c -> tests.add { c in SvgElement(it).classes } } }
                    '[' -> tests.add(attribute())
                    ':' -> tests.add(pseudo())
                    else -> break
                }
            }
            if (i == from) fail("an element is missing")
            return tests
        }

        private fun attribute(): (XmlElement) -> Boolean {
            i++
            space()
            // CSS writes a prefix with a bar, and the markup with a colon. Both are taken.
            var name = name(colon = true)
            if (i + 1 < s.length && s[i] == '|' && s[i + 1] != '=') { i++; name += ":" + name() }
            space()
            if (i < s.length && s[i] == ']') { i++; return { it[name] != null } }
            val operator = if (i < s.length && s[i] in "~|^$*") s[i++] else '='
            if (i >= s.length || s[i] != '=') fail("a = is missing")
            i++
            space()
            val wanted = if (i < s.length && (s[i] == '"' || s[i] == '\'')) {
                val quote = s[i++]
                val out = StringBuilder()
                while (i < s.length && s[i] != quote) { if (s[i] == '\\' && i + 1 < s.length) i++; out.append(s[i++]) }
                if (i >= s.length) fail("a quote is missing")
                i++
                out.toString()
            } else name(colon = true)
            val any = space() && i < s.length && (s[i] == 'i' || s[i] == 'I')
            if (any) { i++; space() }
            if (i >= s.length || s[i] != ']') fail("a ] is missing")
            i++
            // 6.2: an empty value is in nothing.
            return { e ->
                val v = e[name]
                v != null && when (operator) {
                    '=' -> v.equals(wanted, any)
                    '~' -> wanted.isNotEmpty() && v.split(' ', '\t', '\n', '\r').any { it.equals(wanted, any) }
                    '|' -> v.equals(wanted, any) || v.startsWith("$wanted-", any)
                    '^' -> wanted.isNotEmpty() && v.startsWith(wanted, any)
                    '$' -> wanted.isNotEmpty() && v.endsWith(wanted, any)
                    else -> wanted.isNotEmpty() && v.contains(wanted, any)
                }
            }
        }

        private fun pseudo(): (XmlElement) -> Boolean {
            i++
            val name = name().lowercase()
            if (name in setOf("not", "is", "where", "nth-child", "nth-last-child")) {
                if (i >= s.length || s[i] != '(') fail("a ( is missing")
                i++
                val test: (XmlElement) -> Boolean = if (name.startsWith("nth")) {
                    val (a, b) = nth()
                    val last = name == "nth-last-child"
                    { e ->
                        val all = siblings(e)
                        val n = all.indexOfFirst { it === e }.let { if (last) all.size - it else it + 1 } - b
                        if (a == 0) n == 0 else n % a == 0 && n / a >= 0
                    }
                } else {
                    val inner = list()
                    if (name == "not") { e -> !inner.matches(e) } else { e -> inner.matches(e) }
                }
                if (i >= s.length || s[i] != ')') fail("a ) is missing")
                i++
                return test
            }
            return when (name) {
                "root" -> { e -> e.parent == null }
                "empty" -> { e -> e.elements.isEmpty() && e.text.isEmpty() }
                "first-child" -> { e -> siblings(e).firstOrNull() === e }
                "last-child" -> { e -> siblings(e).lastOrNull() === e }
                "only-child" -> { e -> siblings(e).size == 1 }
                "first-of-type" -> { e -> siblings(e).first { it.localName == e.localName } === e }
                "last-of-type" -> { e -> siblings(e).last { it.localName == e.localName } === e }
                else -> fail("the pseudo-class :$name is not known")
            }
        }

        /** `odd`, `even`, `3` or `2n+1` (CSS Syntax 3, 6). */
        private fun nth(): Pair<Int, Int> {
            val end = s.indexOf(')', i)
            if (end < 0) fail("a ) is missing")
            val text = s.substring(i, end).filterNot { it.isWhitespace() }.lowercase()
            i = end
            if (text == "odd") return 2 to 1
            if (text == "even") return 2 to 0
            val n = text.indexOf('n')
            fun int(t: String) = t.removePrefix("+").toIntOrNull() ?: fail("\"$text\" is no position")
            if (n < 0) return 0 to int(text)
            val a = when (val t = text.substring(0, n)) { "", "+" -> 1; "-" -> -1; else -> int(t) }
            return a to if (n + 1 == text.length) 0 else int(text.substring(n + 1))
        }
    }

    companion object {
        fun of(text: String): SvgSelector = Parser(text).all()

        private fun siblings(e: XmlElement): List<XmlElement> = e.parent?.elements ?: listOf(e)
    }
}
