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

    /** [css] with each selector list through [change], those inside `@media` and the like too. */
    fun mapSelectors(css: String, change: (String) -> String): String {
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
                GROUPS.any { prelude.startsWith(it, ignoreCase = true) } -> out.append(prelude).append('{').append(mapSelectors(inside, change))
                else -> out.append(prelude).append('{').append(inside)
            }
            if (close < css.length) out.append('}')
            i = close + 1
        }
        return out.toString()
    }

    /** At-rules that hold rules (CSS Conditional 3). */
    private val GROUPS = listOf("@media", "@supports", "@layer", "@container", "@scope", "@-moz-document")

    /** [selector] with every name after [marker], `.` for a class and `#` for an id, through [change]. */
    fun mapNames(selector: String, marker: Char, change: (String) -> String): String {
        val out = StringBuilder(selector.length + 8)
        walk(selector, { from, to -> out.append(selector, from, to) }) { i, _ ->
            if (selector[i] == marker) {
                val end = nameEnd(selector, i + 1)
                if (end > i + 1) { out.append(marker).append(change(selector.substring(i + 1, end))); return@walk end }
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

    private fun nameEnd(s: String, from: Int): Int {
        var i = from
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) i += 2
            else if (s[i].isLetterOrDigit() || s[i] == '-' || s[i] == '_' || s[i] > '\u007F') i++
            else break
        }
        return i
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
