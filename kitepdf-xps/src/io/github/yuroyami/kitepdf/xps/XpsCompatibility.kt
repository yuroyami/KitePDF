package io.github.yuroyami.kitepdf.xps

/**
 * The markup compatibility rules of ECMA-376, Part 3, which ECMA-388, 9.3.1 asks a reader to apply (#1363).
 * They run over the text of a part, before its names lose their prefixes:
 *
 * - `mc:AlternateContent` gives its first `Choice` whose `Requires` names only namespaces that this reader
 *   knows, else its `Fallback`, else nothing, wherever it stands.
 * - An element of a namespace that `mc:Ignorable` lists goes, with what it holds, unless `mc:ProcessContent`
 *   names it, which keeps what it holds. An attribute of such a namespace goes too.
 *
 * An unknown namespace that no `Ignorable` lists is an error of the file, whose elements are read as before.
 */
internal object XpsCompatibility {

    private const val COMPATIBILITY = "http://schemas.openxmlformats.org/markup-compatibility/2006"

    private val KNOWN = setOf(
        "http://schemas.microsoft.com/xps/2005/06", "http://schemas.openxps.org/oxps/v1.0",
        "http://schemas.microsoft.com/xps/2005/06/resourcedictionary-key", "http://schemas.openxps.org/oxps/v1.0/resourcedictionary-key",
        "http://schemas.microsoft.com/winfx/2006/xaml", "http://www.w3.org/XML/1998/namespace",
    )

    private enum class Role { Element, Alternatives, Branch }

    /** An open element. [shows] is whether what it holds is read, and [written] whether its own tags are. */
    private class Open(
        val name: String,
        val role: Role,
        val shows: Boolean,
        val written: Boolean,
        /** The namespace of each prefix, the default one under "". */
        val spaces: Map<String, String>,
        val ignorable: Set<String>,
        /** The elements that `ProcessContent` names, as a namespace and a name, or `*` for each. */
        val processed: Set<Pair<String, String>>,
    ) {
        /** For [Role.Alternatives], whether one of them was taken. */
        var taken = false
    }

    private class Attribute(val name: String, val value: String, val source: String) {
        val prefix: String get() = name.substringBefore(':', "")
        val local: String get() = name.substringAfter(':')
    }

    /** [xml] with the rules applied, or [xml] itself when it names no markup compatibility. */
    fun apply(xml: String): String {
        if (COMPATIBILITY !in xml) return xml
        val out = StringBuilder(xml.length)
        val stack = arrayListOf(Open("", Role.Element, shows = true, written = false, emptyMap(), emptySet(), emptySet()))
        var i = 0
        while (i < xml.length) {
            val top = stack.last()
            if (xml[i] != '<') {
                val end = xml.indexOf('<', i).let { if (it < 0) xml.length else it }
                if (top.shows) out.append(xml, i, end)
                i = end
                continue
            }
            val special = SPECIALS.firstOrNull { xml.startsWith(it.first, i) }
            val end = if (special == null) tagEnd(xml, i + 1) else xml.indexOf(special.second, i + special.first.length).let { if (it < 0) xml.length else it + special.second.length }
            when {
                special != null -> if (top.shows) out.append(xml, i, end)
                xml.startsWith("</", i) -> {
                    val name = xml.substring(i + 2, end).trimEnd('>').trim()
                    val at = stack.indexOfLast { it.name == name }
                    if (at > 0) {
                        if (stack[at].written) out.append(xml, i, end)
                        while (stack.size > at) stack.removeAt(stack.lastIndex)
                    }
                }
                else -> {
                    val opened = open(xml.substring(i, end), top, out)
                    if (opened != null && stack.size < MAX_DEPTH) stack += opened
                }
            }
            i = end
        }
        return out.toString()
    }

    /** Reads the start [tag] inside [parent] and writes what is left of it to [out]. Null when nothing is open after it. */
    private fun open(tag: String, parent: Open, out: StringBuilder): Open? {
        val closes = tag.endsWith("/>")
        val body = tag.substring(1, tag.length - if (closes) 2 else if (tag.endsWith('>')) 1 else 0)
        val name = body.takeWhile { !it.isWhitespace() }
        val attributes = attributes(body, name.length)
        val spaces = attributes.filter { it.prefix == "xmlns" || it.name == "xmlns" }
            .associate { (if (it.name == "xmlns") "" else it.local) to it.value }
            .let { own -> if (own.all { (prefix, space) -> parent.spaces[prefix] == space }) parent.spaces else parent.spaces + own }
        fun rule(local: String): List<String> = attributes.filter { it.local == local && it.prefix.isNotEmpty() && spaces[it.prefix] == COMPATIBILITY }
            .flatMap { it.value.split(SPACE) }.filter { it.isNotEmpty() }
        // Most elements have no rule of their own, and a copy of a long list for each of them costs the square of the page.
        fun <T> Set<T>.with(own: List<T>): Set<T> = if (own.all { it in this }) this else this + own
        val ignorable = parent.ignorable.with(rule("Ignorable").mapNotNull { spaces[it] }.filter { it !in KNOWN && it != COMPATIBILITY })
        val processed = parent.processed.with(rule("ProcessContent").mapNotNull { q -> spaces[q.substringBefore(':', "")]?.let { it to q.substringAfter(':') } })
        fun opened(role: Role, shows: Boolean, written: Boolean): Open? =
            if (closes) null else Open(name, role, shows, written, spaces, ignorable, processed)

        val local = name.substringAfter(':')
        // An undeclared prefix has no namespace, so it is not one that can be ignored.
        val space = spaces[name.substringBefore(':', "")]
        if (space == COMPATIBILITY) {
            if (local == "AlternateContent") return opened(Role.Alternatives, parent.shows, written = false)
            if (parent.role == Role.Alternatives && (local == "Choice" || local == "Fallback")) {
                val fits = local == "Fallback" || attributes.firstOrNull { it.name == "Requires" }?.value.orEmpty()
                    .split(SPACE).filter { it.isNotEmpty() }.let { needed -> needed.isNotEmpty() && needed.all { spaces[it] in KNOWN } }
                val takes = parent.shows && !parent.taken && fits
                if (takes) parent.taken = true
                return opened(Role.Branch, takes, written = false)
            }
        }
        // Between the branches of an AlternateContent nothing else is read.
        if (!parent.shows || parent.role == Role.Alternatives) return opened(Role.Element, shows = false, written = false)
        if (space != null && space in ignorable) {
            return opened(Role.Element, shows = (space to local) in processed || (space to "*") in processed, written = false)
        }
        val dropped = attributes.filter { it.prefix.isNotEmpty() && spaces[it.prefix].let { s -> s != null && (s in ignorable || s == COMPATIBILITY) } }
        if (dropped.isEmpty()) {
            out.append(tag)
        } else {
            out.append('<').append(name)
            for (a in attributes) if (a !in dropped) out.append(' ').append(a.source)
            out.append(if (closes) "/>" else ">")
        }
        return opened(Role.Element, shows = true, written = true)
    }

    private fun attributes(body: String, from: Int): List<Attribute> {
        val out = ArrayList<Attribute>()
        var i = from
        while (true) {
            while (i < body.length && body[i].isWhitespace()) i++
            if (i >= body.length) return out
            val start = i
            while (i < body.length && body[i] != '=' && !body[i].isWhitespace()) i++
            val name = body.substring(start, i)
            while (i < body.length && body[i].isWhitespace()) i++
            if (i >= body.length || body[i] != '=') {
                if (name.isEmpty()) i++ else out += Attribute(name, "", name)
                continue
            }
            i++
            while (i < body.length && body[i].isWhitespace()) i++
            val quote = body.getOrNull(i)?.takeIf { it == '"' || it == '\'' }
            val value = if (quote == null) i else i + 1
            i = value
            while (i < body.length && if (quote == null) !body[i].isWhitespace() else body[i] != quote) i++
            val text = body.substring(value, i)
            if (quote != null && i < body.length) i++
            out += Attribute(name, text, body.substring(start, i))
        }
    }

    /** The index after the `>` that ends the tag whose name starts at [from], past the ones in its quotes. */
    private fun tagEnd(xml: String, from: Int): Int {
        var quote = '\u0000'
        for (i in from until xml.length) {
            val c = xml[i]
            if (quote != '\u0000') { if (c == quote) quote = '\u0000' } else if (c == '"' || c == '\'') quote = c else if (c == '>') return i + 1
        }
        // A quote that never closes is a typo, so the tag ends at the first >.
        return xml.indexOf('>', from).let { if (it < 0) xml.length else it + 1 }
    }

    /** What starts and ends the parts of a file that hold no tags. */
    private val SPECIALS = listOf("<!--" to "-->", "<![CDATA[" to "]]>", "<?" to "?>", "<!" to ">")

    private val SPACE = Regex("[ \\t\\r\\n]+")

    /** Elements nested deeper than this are read as if they were beside each other. */
    private const val MAX_DEPTH = 1024
}
