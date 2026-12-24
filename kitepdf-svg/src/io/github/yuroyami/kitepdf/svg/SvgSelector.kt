package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlElement

/** What a selector asks about an element [T] of some tree. */
internal interface SelectorTree<T : Any> {
    /** Whether the name of [e] without its prefix is [type]. */
    fun isNamed(e: T, type: String): Boolean
    fun sameName(a: T, b: T): Boolean
    fun hasId(e: T, id: String): Boolean
    fun hasClass(e: T, name: String): Boolean

    /** The attribute [name], which has its prefix before a colon. */
    fun attribute(e: T, name: String): String?
    fun parent(e: T): T?

    /** The elements under the parent of [e] in order, [e] itself among them. */
    fun siblings(e: T): List<T>
    fun isEmpty(e: T): Boolean

    /** The pseudo-classes that no element of this tree is ever in. Any other name that is not known is an error. */
    val never: Set<String> get() = emptySet()
}

/**
 * A list of CSS selectors (Selectors 4): types, `*`, `#id`, `.class`, the attribute tests, the four
 * combinators, and the pseudo-classes about where an element stands. The editor finds elements with
 * it ([XmlTree]), and so do the style sheets of an SVG ([StyledTree]).
 */
internal class SvgSelector<T : Any> private constructor(
    private val tree: SelectorTree<T>,
    private val alternatives: List<Complex<T>>,
    /** Whether an element can match because of another one: its parent, its siblings or what is in it. */
    val looksAround: Boolean,
    /** The attributes that it reads, in lower case and without a prefix. */
    val attributes: Set<String>,
) {

    /** A compound, and the combinator between it and the compound before it: ` `, `>`, `+` or `~`. */
    private class Step<T>(val combinator: Char, val tests: List<(T) -> Boolean>)
    private class Complex<T>(val steps: List<Step<T>>, val specificity: Int)

    fun matches(e: T): Boolean = alternatives.any { matches(e, it.steps, it.steps.lastIndex) }

    /** The specificity of the strongest alternative that matches [e], or -1 when none does (Selectors 4, 17): ids, then classes, then types, ten bits each. */
    fun specificityFor(e: T): Int {
        var best = -1
        for (c in alternatives) if (c.specificity > best && matches(e, c.steps, c.steps.lastIndex)) best = c.specificity
        return best
    }

    private fun matches(e: T, steps: List<Step<T>>, at: Int): Boolean {
        val step = steps[at]
        for (test in step.tests) if (!test(e)) return false
        if (at == 0) return true
        when (step.combinator) {
            '>' -> return tree.parent(e)?.let { matches(it, steps, at - 1) } == true
            '+' -> return tree.siblings(e).let { all -> all.getOrNull(all.indexOfFirst { it === e } - 1) }?.let { matches(it, steps, at - 1) } == true
            '~' -> return tree.siblings(e).takeWhile { it !== e }.any { matches(it, steps, at - 1) }
            else -> {
                var up = tree.parent(e)
                while (up != null) {
                    if (matches(up, steps, at - 1)) return true
                    up = tree.parent(up)
                }
                return false
            }
        }
    }

    private class Parser<T : Any>(private val s: String, private val tree: SelectorTree<T>) {
        private var i = 0
        private var weight = 0
        private var around = false
        private val attributes = HashSet<String>()

        fun fail(why: String): Nothing = throw IllegalArgumentException("\"$s\" is no selector: $why at ${i + 1}")

        private fun space(): Boolean {
            val from = i
            while (i < s.length && s[i].isWhitespace()) i++
            return i > from
        }

        fun all(): SvgSelector<T> = list().also { if (i < s.length) fail("there is a \"${s[i]}\"") }

        private fun list(): SvgSelector<T> {
            val out = ArrayList<Complex<T>>()
            while (true) {
                weight = 0
                val steps = complex()
                out.add(Complex(steps, weight))
                if (i < s.length && s[i] == ',') i++ else return SvgSelector(tree, out, around, attributes)
            }
        }

        private fun complex(): List<Step<T>> {
            space()
            val steps = arrayListOf(Step(' ', compound()))
            while (true) {
                val gap = space()
                val c = s.getOrNull(i)
                if (c == null || c == ',' || c == ')') return steps
                around = true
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

        private fun compound(): List<(T) -> Boolean> {
            val tests = ArrayList<(T) -> Boolean>()
            val from = i
            if (i < s.length && s[i] == '*') i++
            else if (i < s.length && (s[i].isLetter() || s[i] == '_' || s[i] == '\\' || s[i] == '-')) name().let { type -> weight += TYPE; tests.add { tree.isNamed(it, type) } }
            while (i < s.length) {
                when (s[i]) {
                    '#' -> { i++; weight += ID; attributes += "id"; name().let { id -> tests.add { tree.hasId(it, id) } } }
                    '.' -> { i++; weight += CLASS; attributes += "class"; name().let { c -> tests.add { tree.hasClass(it, c) } } }
                    '[' -> { weight += CLASS; tests.add(attribute()) }
                    ':' -> tests.add(pseudo())
                    else -> break
                }
            }
            if (i == from) fail("an element is missing")
            return tests
        }

        private fun attribute(): (T) -> Boolean {
            i++
            space()
            // CSS writes a prefix with a bar, and the markup with a colon. Both are taken.
            var name = name(colon = true)
            if (i + 1 < s.length && s[i] == '|' && s[i + 1] != '=') { i++; name += ":" + name() }
            attributes += name.substringAfterLast(':').lowercase()
            space()
            if (i < s.length && s[i] == ']') { i++; return { tree.attribute(it, name) != null } }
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
                val v = tree.attribute(e, name)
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

        private fun pseudo(): (T) -> Boolean {
            i++
            val name = name().lowercase()
            if (name in setOf("not", "is", "where", "nth-child", "nth-last-child", "nth-of-type", "nth-last-of-type")) {
                if (i >= s.length || s[i] != '(') fail("a ( is missing")
                i++
                val test: (T) -> Boolean = if (name.startsWith("nth")) {
                    weight += CLASS
                    around = true
                    val (a, b) = nth()
                    place(a, b, last = "last" in name, typed = name.endsWith("type"))
                } else {
                    val before = weight
                    val inner = list()
                    // Selectors 4, 17: the strongest of the list counts, and `:where()` counts for nothing.
                    weight = before + if (name == "where") 0 else inner.alternatives.maxOf { it.specificity }
                    if (name == "not") { e -> !inner.matches(e) } else { e -> inner.matches(e) }
                }
                if (i >= s.length || s[i] != ')') fail("a ) is missing")
                i++
                return test
            }
            weight += CLASS
            if (name != "root" && name !in tree.never) around = true
            return when (name) {
                "root" -> { e -> tree.parent(e) == null }
                "empty" -> { e -> tree.isEmpty(e) }
                "first-child" -> place(0, 1, last = false, typed = false)
                "last-child" -> place(0, 1, last = true, typed = false)
                "only-child" -> { e -> tree.siblings(e).size == 1 }
                "first-of-type" -> place(0, 1, last = false, typed = true)
                "last-of-type" -> place(0, 1, last = true, typed = true)
                "only-of-type" -> { e -> tree.siblings(e).count { tree.sameName(it, e) } == 1 }
                in tree.never -> { _ -> false }
                else -> fail("the pseudo-class :$name is not known")
            }
        }

        /** Whether an element is one of the places a·n+b, from the end when [last], among those of its name when [typed]. */
        private fun place(a: Int, b: Int, last: Boolean, typed: Boolean): (T) -> Boolean = { e ->
            val all = tree.siblings(e)
            var n = 1 - b
            var at = if (last) all.lastIndex else 0
            while (at in all.indices && all[at] !== e) { if (!typed || tree.sameName(all[at], e)) n++; at += if (last) -1 else 1 }
            if (a == 0) n == 0 else n % a == 0 && n / a >= 0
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
        private const val TYPE = 1
        private const val CLASS = 1 shl 10
        private const val ID = 1 shl 20

        /** The selector that [text] writes. Throws [IllegalArgumentException] with the place of what is wrong. */
        fun <T : Any> of(text: String, tree: SelectorTree<T>): SvgSelector<T> = Parser(text, tree).all()

        /** [of], but null for a selector in error, which a style sheet leaves out with its whole rule (Selectors 4, 3.9). */
        fun <T : Any> orNull(text: String, tree: SelectorTree<T>): SvgSelector<T>? = try { of(text, tree) } catch (_: IllegalArgumentException) { null }
    }
}

/** The elements of a file that an editor changes. Names match with their case, as in every XML document. */
internal object XmlTree : SelectorTree<XmlElement> {
    override fun isNamed(e: XmlElement, type: String): Boolean = e.localName == type
    override fun sameName(a: XmlElement, b: XmlElement): Boolean = a.localName == b.localName
    override fun hasId(e: XmlElement, id: String): Boolean = e["id"] == id || e["xml:id"] == id
    override fun hasClass(e: XmlElement, name: String): Boolean = name in SvgElement(e).classes
    override fun attribute(e: XmlElement, name: String): String? = e[name]
    override fun parent(e: XmlElement): XmlElement? = e.parent
    override fun siblings(e: XmlElement): List<XmlElement> = e.parent?.elements ?: listOf(e)
    override fun isEmpty(e: XmlElement): Boolean = e.elements.isEmpty() && e.text.isEmpty()
}

/**
 * The elements that a style sheet of an SVG applies to. Their reader wrote every name in lower case
 * and without its prefix. Nothing is under a pointer or has the focus in a picture.
 */
internal object StyledTree : SelectorTree<KiteXmlNode.Element> {
    override fun isNamed(e: KiteXmlNode.Element, type: String): Boolean = e.tag.equals(type, ignoreCase = true)
    override fun sameName(a: KiteXmlNode.Element, b: KiteXmlNode.Element): Boolean = a.tag == b.tag
    override fun hasId(e: KiteXmlNode.Element, id: String): Boolean = e.attrs["id"] == id
    override fun attribute(e: KiteXmlNode.Element, name: String): String? = e.attrs[name.substringAfterLast(':').lowercase()]
    override fun parent(e: KiteXmlNode.Element): KiteXmlNode.Element? = e.parent?.takeUnless { it.tag.startsWith('#') }
    override fun siblings(e: KiteXmlNode.Element): List<KiteXmlNode.Element> = e.parent?.children?.filterIsInstance<KiteXmlNode.Element>() ?: listOf(e)
    override fun isEmpty(e: KiteXmlNode.Element): Boolean = e.children.none { it is KiteXmlNode.Element || (it is KiteXmlNode.Text && it.text.isNotEmpty()) }
    override val never: Set<String> = setOf("hover", "active", "focus", "focus-within", "focus-visible", "target", "visited")

    /** Whether [name] is one of the words of the class, without a list for each question: a sheet asks for every element and rule. */
    override fun hasClass(e: KiteXmlNode.Element, name: String): Boolean {
        val all = e.attrs["class"] ?: return false
        var at = all.indexOf(name)
        while (at >= 0) {
            val end = at + name.length
            if ((at == 0 || all[at - 1] in SPACE) && (end == all.length || all[end] in SPACE)) return true
            at = all.indexOf(name, at + 1)
        }
        return false
    }

    private const val SPACE = " \t\n\r\u000C"
}
