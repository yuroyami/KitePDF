package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlElement

/** What a selector asks about an element [T] of some tree. */
internal interface SelectorTree<T : Any> {
    /** Whether the name of [e] without its prefix is [type]. */
    fun isNamed(e: T, type: String): Boolean

    /** The name that the typed places of the siblings of [e] are counted by. */
    fun nameOf(e: T): String
    fun hasId(e: T, id: String): Boolean
    fun hasClass(e: T, name: String): Boolean

    /** The attribute [name], which has its prefix before a colon. */
    fun attribute(e: T, name: String): String?
    fun parent(e: T): T?

    /** The elements under the parent of [e] in order, [e] itself among them. */
    fun siblings(e: T): List<T>
    fun isEmpty(e: T): Boolean

    /** Whether [e] is a link, as `:any-link` asks (Selectors 4, 8.1). */
    fun isLink(e: T): Boolean

    /**
     * Whether the selectors are those of a style sheet. A sheet names states and pseudo-elements that a
     * picture never has, which match nothing, and its `:is()` and `:where()` leave out what is in error
     * (Selectors 4, 19.1). To someone who looks for elements, all of that is a mistake.
     */
    val isSheet: Boolean get() = false
}

/**
 * What a run over a tree that does not change found out about it, so that each question is answered
 * once: where an element stands among its siblings, and which nested lists it matches.
 */
internal class SelectorRound<T : Any>(private val tree: SelectorTree<T>) {

    /** Where one element stands among [all] of its siblings, counted from 0, and among the [namesakes] of its name. */
    class Place<T>(val all: List<T>, val index: Int, val typed: Int, private val names: Map<String, Int>, private val name: String) {
        val namesakes: Int get() = names.getValue(name)
    }

    private val places = HashMap<T, Place<T>>()
    private val answers = HashMap<SvgSelector<T>, HashMap<T, Boolean>>()

    fun placeOf(e: T): Place<T> = places[e] ?: run {
        val all = tree.siblings(e)
        val names = HashMap<String, Int>()
        for ((i, one) in all.withIndex()) {
            val name = tree.nameOf(one)
            val typed = names[name] ?: 0
            names[name] = typed + 1
            places[one] = Place(all, i, typed, names, name)
        }
        places.getValue(e)
    }

    /** Whether [e] matches the nested [list]. One that looks around can be asked for the same element from many others. */
    fun matches(list: SvgSelector<T>, e: T): Boolean =
        if (list.looksAround) answers.getOrPut(list) { HashMap() }.getOrPut(e) { list.matches(e, this) } else list.matches(e, this)
}

private typealias Test<T> = (T, SelectorRound<T>) -> Boolean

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
    private class Step<T : Any>(val combinator: Char, val tests: List<Test<T>>)
    private class Complex<T : Any>(val steps: List<Step<T>>, val specificity: Int)

    /** Whether [e] matches. Many questions about a tree that stays as it is share one [round]. */
    fun matches(e: T, round: SelectorRound<T> = SelectorRound(tree)): Boolean = alternatives.any { matches(e, it.steps, round) }

    /** The specificity of the strongest alternative that matches [e], or -1 when none does (Selectors 4, 17): ids, then classes, then types, ten bits each. */
    fun specificityFor(e: T, round: SelectorRound<T> = SelectorRound(tree)): Int {
        var best = -1
        for (c in alternatives) if (c.specificity > best && matches(e, c.steps, round)) best = c.specificity
        return best
    }

    private fun passes(e: T, step: Step<T>, round: SelectorRound<T>): Boolean {
        for (test in step.tests) if (!test(e, round)) return false
        return true
    }

    /**
     * Goes from the last compound to the first with all elements that the part so far can start at. Each
     * element is tried once for each compound, so a long chain in a deep document stays cheap, and the
     * call stack does not grow with it.
     */
    private fun matches(e: T, steps: List<Step<T>>, round: SelectorRound<T>): Boolean {
        if (!passes(e, steps.last(), round)) return false
        var starts: List<T> = listOf(e)
        for (at in steps.lastIndex downTo 1) {
            val step = steps[at - 1]
            val tried = HashSet<T>()
            val found = ArrayList<T>()
            for (start in starts) when (steps[at].combinator) {
                '>' -> tree.parent(start)?.let { if (tried.add(it) && passes(it, step, round)) found += it }
                '+' -> round.placeOf(start).run { all.getOrNull(index - 1) }?.let { if (passes(it, step, round)) found += it }
                '~' -> {
                    val place = round.placeOf(start)
                    var i = place.index - 1
                    // What was tried before had all of its own earlier siblings tried as well.
                    while (i >= 0 && tried.add(place.all[i])) { if (passes(place.all[i], step, round)) found += place.all[i]; i-- }
                }
                else -> {
                    var up = tree.parent(start)
                    while (up != null && tried.add(up)) { if (passes(up, step, round)) found += up; up = tree.parent(up) }
                }
            }
            if (found.isEmpty()) return false
            starts = found
        }
        return true
    }

    private class Parser<T : Any>(private val s: String, private val tree: SelectorTree<T>) {
        private var i = 0
        private var weight = 0
        private var around = false
        private var depth = 0

        /** Whether the compound that was read last ends in a pseudo-element. */
        private var isPseudoElement = false
        private val attributes = HashSet<String>()

        fun fail(why: String): Nothing = throw IllegalArgumentException("\"$s\" is no selector: $why at ${i + 1}")

        private fun space(): Boolean {
            val from = i
            while (i < s.length && s[i].isWhitespace()) i++
            return i > from
        }

        fun all(): SvgSelector<T> = list().also { if (i < s.length) fail("there is a \"${s[i]}\"") }

        /** A list, which leaves out what is in error when it is [forgiving] (Selectors 4, 19.1). */
        private fun list(forgiving: Boolean = false): SvgSelector<T> {
            val level = depth
            val out = ArrayList<Complex<T>>()
            while (true) {
                weight = 0
                val from = i
                try {
                    val steps = complex()
                    out.add(Complex(steps, weight))
                } catch (e: IllegalArgumentException) {
                    if (!forgiving) throw e
                    depth = level
                    i = from
                    skip()
                }
                if (i < s.length && s[i] == ',') i++ else return SvgSelector(tree, out, around, attributes)
            }
        }

        /** Goes on to the comma or the bracket that ends one selector of a nested list. */
        private fun skip() {
            var open = 0
            var quote: Char? = null
            while (i < s.length) {
                val c = s[i]
                if (c == '\\') i++
                else if (quote != null) { if (c == quote) quote = null }
                else if (c == '"' || c == '\'') quote = c
                else if (c == '(' || c == '[') open++
                else if (open == 0 && (c == ',' || c == ')')) return
                else if (c == ')' || c == ']') open--
                i++
            }
            i = s.length
        }

        /** A pseudo-element ends its selector (Selectors 4, 3.6.4). */
        private fun alone() { if (isPseudoElement) fail("nothing can follow a pseudo-element") }

        private fun complex(): List<Step<T>> {
            isPseudoElement = false
            space()
            val steps = arrayListOf(Step(' ', compound()))
            while (true) {
                val gap = space()
                val c = s.getOrNull(i)
                if (c == null || c == ',' || c == ')') return steps
                around = true
                if (c == '>' || c == '+' || c == '~') { i++; space(); alone(); steps.add(Step(c, compound())) }
                else if (gap) { alone(); steps.add(Step(' ', compound())) }
                else fail("there is a \"$c\"")
            }
        }

        private fun name(colon: Boolean = false): String {
            val out = StringBuilder()
            i = SvgCss.readName(s, i, colon, out)
            if (out.isEmpty()) fail("a name is missing")
            return out.toString()
        }

        private fun compound(): List<Test<T>> {
            val tests = ArrayList<Test<T>>()
            val from = i
            if (i < s.length && s[i] == '*') i++
            else if (i < s.length && (s[i].isLetter() || s[i] == '_' || s[i] == '\\' || s[i] == '-')) name().let { type -> weight += TYPE; tests.add { e, _ -> tree.isNamed(e, type) } }
            while (i < s.length) {
                when (s[i]) {
                    '#' -> { i++; weight += ID; attributes += "id"; name().let { id -> tests.add { e, _ -> tree.hasId(e, id) } } }
                    '.' -> { i++; weight += CLASS; attributes += "class"; name().let { c -> tests.add { e, _ -> tree.hasClass(e, c) } } }
                    '[' -> { weight += CLASS; tests.add(attribute()) }
                    ':' -> tests.add(pseudo())
                    else -> break
                }
            }
            if (i == from) fail("an element is missing")
            return tests
        }

        private fun attribute(): Test<T> {
            i++
            space()
            // CSS writes a prefix with a bar, and the markup with a colon. Both are taken.
            var name = name(colon = true)
            if (i + 1 < s.length && s[i] == '|' && s[i + 1] != '=') { i++; name += ":" + name() }
            attributes += name.substringAfterLast(':').lowercase()
            space()
            if (i < s.length && s[i] == ']') { i++; return { e, _ -> tree.attribute(e, name) != null } }
            val operator = if (i < s.length && s[i] in "~|^$*") s[i++] else '='
            if (i >= s.length || s[i] != '=') fail("a = is missing")
            i++
            space()
            val wanted = if (i < s.length && (s[i] == '"' || s[i] == '\'')) {
                val quote = s[i++]
                val out = StringBuilder()
                while (i < s.length && s[i] != quote) if (s[i] == '\\') i = SvgCss.readEscape(s, i, out) else out.append(s[i++])
                if (i >= s.length) fail("a quote is missing")
                i++
                out.toString()
            } else name(colon = true)
            // 6.3: `i` compares without case and `s` with it, which is what the markup of an SVG asks for anyway.
            space()
            val flag = s.getOrNull(i)?.lowercaseChar()
            val any = flag == 'i'
            if (any || flag == 's') { i++; space() }
            if (i >= s.length || s[i] != ']') fail("a ] is missing")
            i++
            // 6.2: an empty value is in nothing.
            return { e, _ ->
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

        private fun pseudo(): Test<T> {
            i++
            if (tree.isSheet && s.getOrNull(i) == ':') { i++; return pseudoElement(name().lowercase()) }
            val name = name().lowercase()
            // CSS 2 wrote four of them with one colon.
            if (tree.isSheet && name in OLD_PSEUDO_ELEMENTS) return pseudoElement(name)
            if (name in setOf("not", "is", "where", "nth-child", "nth-last-child", "nth-of-type", "nth-last-of-type")) {
                if (i >= s.length || s[i] != '(') fail("a ( is missing")
                i++
                val test: Test<T> = if (name.startsWith("nth")) {
                    weight += CLASS
                    around = true
                    val (a, b) = nth()
                    place(a, b, last = "last" in name, typed = name.endsWith("type"))
                } else {
                    val before = weight
                    if (++depth > MAX_DEPTH) fail("a list is more than $MAX_DEPTH deep")
                    val inner = list(forgiving = tree.isSheet && name != "not")
                    depth--
                    isPseudoElement = false
                    // Selectors 4, 17: the strongest of the list counts, and `:where()` counts for nothing.
                    weight = before + if (name == "where") 0 else (inner.alternatives.maxOfOrNull { it.specificity } ?: 0)
                    if (name == "not") { e, round -> !round.matches(inner, e) } else { e, round -> round.matches(inner, e) }
                }
                if (i >= s.length || s[i] != ')') fail("a ) is missing")
                i++
                return test
            }
            weight += CLASS
            val state = tree.isSheet && name in STATES
            if (name == "link" || name == "any-link") attributes += "href" else if (name != "root" && !state) around = true
            return when (name) {
                "root" -> { e, _ -> tree.parent(e) == null }
                "empty" -> { e, _ -> tree.isEmpty(e) }
                "link", "any-link" -> { e, _ -> tree.isLink(e) }
                "first-child" -> place(0, 1, last = false, typed = false)
                "last-child" -> place(0, 1, last = true, typed = false)
                "only-child" -> { e, round -> round.placeOf(e).all.size == 1 }
                "first-of-type" -> place(0, 1, last = false, typed = true)
                "last-of-type" -> place(0, 1, last = true, typed = true)
                "only-of-type" -> { e, round -> round.placeOf(e).namesakes == 1 }
                else -> if (state) { _, _ -> false } else fail("the pseudo-class :$name is not known")
            }
        }

        /** A pseudo-element, which is valid and which no picture has (Selectors 4, 3.6). */
        private fun pseudoElement(name: String): Test<T> {
            if (name !in PSEUDO_ELEMENTS && !name.startsWith("-webkit-")) fail("the pseudo-element ::$name is not known")
            // 3.6.4: it stands in no nested list.
            if (depth > 0) fail("a pseudo-element is in a list")
            if (s.getOrNull(i) == '(') {
                i++
                while (i < s.length && s[i] != ')') { skip(); if (s.getOrNull(i) == ',') i++ }
                if (i >= s.length) fail("a ) is missing")
                i++
            }
            isPseudoElement = true
            return { _, _ -> false }
        }

        /** Whether an element is one of the places a·n+b, from the end when [last], among those of its name when [typed]. */
        private fun place(a: Int, b: Int, last: Boolean, typed: Boolean): Test<T> = { e, round ->
            val place = round.placeOf(e)
            val at = if (typed) place.typed else place.index
            val n = (if (last) (if (typed) place.namesakes else place.all.size) - at else at + 1) - b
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

        /** How deep `:not()` and its kind nest. The parser and the matcher call themselves once for each level. */
        private const val MAX_DEPTH = 8

        private val OLD_PSEUDO_ELEMENTS = setOf("before", "after", "first-line", "first-letter")

        private val PSEUDO_ELEMENTS = OLD_PSEUDO_ELEMENTS + setOf(
            "selection", "target-text", "spelling-error", "grammar-error", "highlight", "marker", "placeholder", "file-selector-button",
            "backdrop", "cue", "cue-region", "part", "slotted", "details-content", "view-transition", "view-transition-group",
            "view-transition-image-pair", "view-transition-old", "view-transition-new",
        )

        /** What only a user or a form gives an element. Nothing is under a pointer, has the focus or takes an entry in a picture. */
        private val STATES = setOf(
            "hover", "active", "focus", "focus-within", "focus-visible", "target", "visited", "checked", "enabled", "disabled",
            "indeterminate", "default", "required", "optional", "valid", "invalid", "user-valid", "user-invalid", "in-range", "out-of-range",
            "read-write", "placeholder-shown", "autofill", "fullscreen", "modal", "popover-open",
        )

        /** The selector that [text] writes. Throws [IllegalArgumentException] with the place of what is wrong. */
        fun <T : Any> of(text: String, tree: SelectorTree<T>): SvgSelector<T> = Parser(text, tree).all()

        /** [of], but null for a selector in error, which a style sheet leaves out with its whole rule (Selectors 4, 3.9). */
        fun <T : Any> orNull(text: String, tree: SelectorTree<T>): SvgSelector<T>? = try { of(text, tree) } catch (_: IllegalArgumentException) { null }
    }
}

/** The elements of a file that an editor changes. Names match with their case, as in every XML document. */
internal object XmlTree : SelectorTree<XmlElement> {
    override fun isNamed(e: XmlElement, type: String): Boolean = e.localName == type
    override fun nameOf(e: XmlElement): String = e.localName
    override fun isLink(e: XmlElement): Boolean = e.localName == "a" && (e["href"] != null || e["xlink:href"] != null)
    override fun hasId(e: XmlElement, id: String): Boolean = e["id"] == id || e["xml:id"] == id
    override fun hasClass(e: XmlElement, name: String): Boolean = name in SvgElement(e).classes
    override fun attribute(e: XmlElement, name: String): String? = e[name]
    override fun parent(e: XmlElement): XmlElement? = e.parent
    override fun siblings(e: XmlElement): List<XmlElement> = e.parent?.elements ?: listOf(e)
    override fun isEmpty(e: XmlElement): Boolean = e.elements.isEmpty() && e.text.isEmpty()
}

/**
 * The elements that a style sheet of an SVG applies to. Their reader wrote every name in lower case
 * and without its prefix.
 */
internal object StyledTree : SelectorTree<KiteXmlNode.Element> {
    override fun isNamed(e: KiteXmlNode.Element, type: String): Boolean = e.tag.equals(type, ignoreCase = true)
    override fun nameOf(e: KiteXmlNode.Element): String = e.tag
    override fun isLink(e: KiteXmlNode.Element): Boolean = e.tag.equals("a", ignoreCase = true) && "href" in e.attrs
    override val isSheet: Boolean get() = true
    override fun hasId(e: KiteXmlNode.Element, id: String): Boolean = e.attrs["id"] == id
    override fun attribute(e: KiteXmlNode.Element, name: String): String? = e.attrs[name.substringAfterLast(':').lowercase()]
    override fun parent(e: KiteXmlNode.Element): KiteXmlNode.Element? = e.parent?.takeUnless { it.tag.startsWith('#') }
    override fun siblings(e: KiteXmlNode.Element): List<KiteXmlNode.Element> = e.parent?.children?.filterIsInstance<KiteXmlNode.Element>() ?: listOf(e)
    override fun isEmpty(e: KiteXmlNode.Element): Boolean = e.children.none { it is KiteXmlNode.Element || (it is KiteXmlNode.Text && it.text.isNotEmpty()) }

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
