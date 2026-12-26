package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlText

/** Gives ids and classes new names in a part of an image, and in everything there that names them. */
internal object SvgReferences {

    /** The attributes of WAI-ARIA 1.2 that hold a list of ids. */
    private val ID_LISTS = setOf(
        "aria-labelledby", "aria-describedby", "aria-details", "aria-controls", "aria-owns", "aria-flowto", "aria-activedescendant", "aria-errormessage",
    )
    private val URL = Regex("""url\(\s*(["']?)#([^"')]+)\1\s*\)""")
    private val WHITE = Regex("\\s+")

    /** Renames the ids of [ids] in [part] and what refers to them. What names none of them is not touched. */
    fun renameIds(part: XmlElement, ids: Map<String, String>) {
        if (ids.isEmpty()) return
        for (e in sequenceOf(part) + part.descendants()) {
            for ((name, value) in e.attributes) {
                val local = name.substringAfter(':')
                val now = when {
                    name == "id" || name == "xml:id" -> ids[value] ?: value
                    local == "href" -> value.trim().let { v -> if (v.startsWith("#")) ids[v.substring(1)]?.let { "#$it" } else null } ?: value
                    name in ID_LISTS -> if (value.split(WHITE).any { it in ids }) value.split(WHITE).joinToString(" ") { ids[it] ?: it } else value
                    // SMIL 3.0, 5.4.3: `logo.click+2s` is a time that starts with the id of an element.
                    name == "begin" || name == "end" -> value.split(';').joinToString(";") { part -> ids.entries.fold(part) { t, (old, new) -> renameEvent(t, old, new) } }
                    "url(" in value -> renameUrls(value, ids)
                    else -> value
                }
                if (now != value) e[name] = now
            }
            if (e.localName == "style") changeText(e) { css -> renameUrls(SvgCss.mapSelectors(css) { s -> SvgCss.mapNames(s, '#') { ids[it] ?: it } }, ids) }
        }
    }

    private fun renameEvent(time: String, old: String, new: String): String {
        val start = time.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        return if (time.startsWith("$old.", start)) time.substring(0, start) + new + time.substring(start + old.length) else time
    }

    private fun renameUrls(value: String, ids: Map<String, String>): String =
        URL.replace(value) { m -> ids[m.groupValues[2].trim()]?.let { "url(${m.groupValues[1]}#$it${m.groupValues[1]})" } ?: m.value }

    /** Changes the text of a `<style>` where [change] does, and keeps a CDATA section one. */
    fun changeText(style: XmlElement, change: (String) -> String) {
        for (node in style.children) if (node is XmlText) change(node.text).let { if (it != node.text) node.text = it }
    }
}

/** The parts of a style sheet that a merge has to change. Everything else stays as it is written. */
internal object SvgCss {

    private val COUNTING = Regex(":(first|nth|only)-child|[+~]", RegexOption.IGNORE_CASE)

    /** Whether a style sheet around [element] counts children from the front, or looks at the one before, as in `* + *`. */
    fun countsChildren(element: XmlElement): Boolean {
        val top = generateSequence(element) { it.parent }.last()
        return top.descendants().any { it.localName == "style" && COUNTING.containsMatchIn(it.text) }
    }

    /** [css] with each selector list through [change], those inside `@media` and the like too, as deep as [SvgStyles] reads them. */
    fun mapSelectors(css: String, depth: Int = 0, change: (String) -> String): String {
        val out = StringBuilder(css.length + 16)
        var i = 0
        while (i < css.length) {
            // White space and comments before a rule.
            val c = css[i]
            if (c.isWhitespace() || c == '}') { out.append(c); i++; continue }
            if (css.startsWith("/*", i)) { val e = css.indexOf("*/", i + 2).let { if (it < 0) css.length else it + 2 }; out.append(css, i, e); i = e; continue }
            if (css.startsWith("<!--", i)) { out.append("<!--"); i += 4; continue }
            if (css.startsWith("-->", i)) { out.append("-->"); i += 3; continue }
            val end = find(css, i, "{;")
            if (end >= css.length) { out.append(css, i, css.length); break }
            if (css[end] == ';') { out.append(css, i, end + 1); i = end + 1; continue }
            val prelude = css.substring(i, end)
            val close = closing(css, end + 1)
            val inside = css.substring(end + 1, close)
            when {
                !prelude.startsWith("@") -> out.append(change(prelude)).append('{').append(inside)
                depth < SvgStyles.MAX_NESTING && GROUPS.any { prelude.startsWith(it, ignoreCase = true) } ->
                    out.append(prelude).append('{').append(mapSelectors(inside, depth + 1, change))
                else -> out.append(prelude).append('{').append(inside)
            }
            if (close < css.length) out.append('}')
            i = close + 1
        }
        return out.toString()
    }

    /** At-rules that hold rules (CSS Conditional 3). */
    private val GROUPS = listOf("@media", "@supports", "@layer", "@container", "@scope", "@-moz-document")

    /** [selector] with every name after [marker], `.` for a class and `#` for an id, through [change], which takes and gives it without escapes. */
    fun mapNames(selector: String, marker: Char, change: (String) -> String): String {
        val out = StringBuilder(selector.length + 8)
        walk(selector, { from, to -> out.append(selector, from, to) }) { i, _ ->
            if (selector[i] == marker) {
                val name = StringBuilder()
                val end = readName(selector, i + 1, false, name)
                if (end > i + 1) {
                    val now = change(name.toString())
                    out.append(marker).append(if (now.contentEquals(name)) selector.substring(i + 1, end) else identifier(now))
                    return@walk end
                }
            }
            out.append(selector[i])
            i + 1
        }
        return out.toString()
    }

    /** [selector] with the class [name] for every `:root`, which weighs the same (Selectors 4, 17). */
    fun rootAs(selector: String, name: String): String {
        val out = StringBuilder(selector.length + 8)
        walk(selector, { from, to -> out.append(selector, from, to) }) { i, _ ->
            val end = i + ROOT.length
            if (selector.startsWith(ROOT, i, ignoreCase = true) && nameEnd(selector, i + 1) == end) { out.append('.').append(name); return@walk end }
            out.append(selector[i])
            i + 1
        }
        return out.toString()
    }

    private const val ROOT = ":root"

    /** Every class that the selectors of [css] name. */
    fun classesOf(css: String): Set<String> = HashSet<String>().also { all -> mapSelectors(css) { s -> mapNames(s, '.') { all.add(it); it } } }

    /** Whether a selector of [css] ends in an element without a class or an id, and so can take any element. */
    fun reachesAll(css: String): Boolean {
        var found = false
        mapSelectors(css) { list ->
            eachSubject(list) { subject ->
                // What stands in brackets, as in `path:not(.a)`, is no class that the element has to have.
                var named = false
                walk(subject, { _, _ -> }) { i, depth -> if (depth == 0 && subject[i] in ".#") named = true; i + 1 }
                if (!named) found = true
                ""
            }
            list
        }
        return found
    }

    /** [css] where every selector asks for the class [name] too. All selectors gain the same weight, so none of them wins where it lost before. */
    fun narrow(css: String, name: String): String = mapSelectors(css) { list -> eachSubject(list) { ".$name" } }

    /** Puts what [add] gives into the last compound of each selector of [list], after its type. */
    private fun eachSubject(list: String, add: (String) -> String): String {
        val places = ArrayList<Pair<Int, String>>()
        var subject = 0
        fun close(end: Int) {
            val text = list.substring(subject, end)
            val from = subject + (text.indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 } ?: return)
            val at = if (list[from] == '*') from + 1 else nameEnd(list, from)
            places.add(at to add(text.trim()))
        }
        walk(list, { _, _ -> }) { i, depth ->
            if (depth == 0) {
                if (list[i] == ',') { close(i); subject = i + 1 }
                else if (list[i] in ">+~") subject = i + 1
                else if (list[i].isWhitespace()) {
                    // A space between two compounds is the descendant combinator.
                    val next = (i until list.length).firstOrNull { !list[it].isWhitespace() }
                    if (next != null && list[next] != ',' && list.substring(subject, i).isNotBlank()) subject = next
                }
            }
            i + 1
        }
        close(list.length)
        val out = StringBuilder(list)
        for ((at, text) in places.asReversed()) out.insert(at, text)
        return out.toString()
    }

    private fun nameEnd(s: String, from: Int): Int = readName(s, from, false, StringBuilder())

    /** Reads the name at [from] of [s] into [out] and gives where it ends (CSS Syntax 3, 4.3.11). A [colon] can be part of it. */
    fun readName(s: String, from: Int, colon: Boolean, out: StringBuilder): Int {
        var i = from
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) { i = readEscape(s, i, out); continue }
            if (!(c.isLetterOrDigit() || c == '-' || c == '_' || c > '\u007F' || (colon && c == ':'))) break
            out.append(c)
            i++
        }
        return i
    }

    /**
     * Reads the backslash at [from] of [s] with what it escapes into [out] and gives where it ends: up to
     * six hexadecimal digits with a white space after them, or a character as it is (CSS Syntax 3, 4.3.7).
     */
    fun readEscape(s: String, from: Int, out: StringBuilder): Int {
        var i = from + 1
        if (i >= s.length) return i
        var code = 0
        while (i < s.length && i < from + 7 && s[i].digitToIntOrNull(16) != null) code = code * 16 + s[i++].digitToInt(16)
        if (i == from + 1) { if (s[i] != '\n') out.append(s[i]); return i + 1 }
        when {
            code == 0 || code > 0x10FFFF || code in 0xD800..0xDFFF -> out.append('\uFFFD')
            code > 0xFFFF -> out.append(((code - 0x10000 shr 10) + 0xD800).toChar()).append(((code - 0x10000 and 0x3FF) + 0xDC00).toChar())
            else -> out.append(code.toChar())
        }
        if (s.startsWith("\r\n", i)) i++
        return if (i < s.length && s[i].isWhitespace()) i + 1 else i
    }

    /** [name] as a selector writes it, with an escape for what is no part of a name (CSSOM, 2.1). */
    private fun identifier(name: String): String = buildString {
        for ((i, c) in name.withIndex()) when {
            c in '0'..'9' && (i == 0 || i == 1 && name[0] == '-') -> append('\\').append(c.code.toString(16)).append(' ')
            c.isLetterOrDigit() || c == '-' || c == '_' || c > '\u007F' -> append(c)
            c < ' ' -> append('\\').append(c.code.toString(16)).append(' ')
            else -> append('\\').append(c)
        }
    }

    /**
     * Calls [at] for each place of [s] outside strings, comments and attribute tests, with how many round
     * brackets are open. It returns where to go on. The rest goes to [other].
     */
    private inline fun walk(s: String, other: (from: Int, to: Int) -> Unit, at: (index: Int, depth: Int) -> Int) {
        var i = 0
        var depth = 0
        while (i < s.length) {
            if (s[i] == '[' || s[i] == '"' || s[i] == '\'' || s.startsWith("/*", i)) {
                val end = skip(s, i)
                other(i, end)
                i = end
            } else {
                if (s[i] == '(') depth++ else if (s[i] == ')') depth--
                i = at(i, depth)
            }
        }
    }

    private fun skip(s: String, from: Int): Int = when {
        s.startsWith("/*", from) -> s.indexOf("*/", from + 2).let { if (it < 0) s.length else it + 2 }
        s[from] == '[' -> {
            var i = from + 1
            while (i < s.length && s[i] != ']') i = if (s[i] == '"' || s[i] == '\'') skip(s, i) else i + 1
            minOf(i + 1, s.length)
        }
        else -> {
            var i = from + 1
            while (i < s.length && s[i] != s[from]) i += if (s[i] == '\\') 2 else 1
            minOf(i + 1, s.length)
        }
    }

    /** Where one of [ends] is from [from] on, outside strings, comments and brackets. */
    private fun find(s: String, from: Int, ends: String): Int {
        var i = from
        var depth = 0
        while (i < s.length) {
            when {
                s[i] == '[' || s[i] == '"' || s[i] == '\'' || s.startsWith("/*", i) -> { i = skip(s, i); continue }
                s[i] == '(' -> depth++
                s[i] == ')' -> depth--
                depth <= 0 && s[i] in ends -> return i
            }
            i++
        }
        return s.length
    }

    private fun closing(s: String, from: Int): Int {
        var i = from
        var depth = 1
        while (true) {
            i = find(s, i, "{}")
            if (i >= s.length) return s.length
            if (s[i] == '{') depth++ else if (--depth == 0) return i
            i++
        }
    }
}
