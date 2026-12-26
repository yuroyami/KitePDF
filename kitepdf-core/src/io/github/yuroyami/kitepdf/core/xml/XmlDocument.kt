package io.github.yuroyami.kitepdf.core.xml

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.text.RawText
import io.github.yuroyami.kitepdf.core.text.TextEncoding

/**
 * An XML document to change and write back. Every node keeps the markup it was read from, so what
 * nobody changed is written as it was, character for character: comments, entity references, the
 * order and the quotes of attributes, and the white space between them.
 *
 * ```kotlin
 * val doc = XmlDocument.parse(bytes)
 * doc.byId("logo")?.set("fill", "teal")
 * doc.root.appendMarkup("<circle r='4'/>")
 * val saved = doc.toByteArray()
 * ```
 *
 * It reads damaged markup as [KiteXml] does, and writes the damage back where nobody touched it: a
 * tag that never closes, or an end tag that closes nothing. What is added is always well formed.
 *
 * [KiteXml] gives the tree that a renderer reads, with lowercased names and no prefixes. This one
 * is for editing. It is not safe to change from two threads at once.
 */
public class XmlDocument private constructor(
    private val top: MutableList<XmlNode>,
    /** The document element. */
    public val root: XmlElement,
    private val byteOrderMark: Boolean,
    /** Whether the encoding is not known, so that the characters above ASCII stand for bytes, as [RawText] has them. */
    private val keepsBytes: Boolean,
) {
    /** What stands at the top level, in order: the XML declaration, comments, the document type and [root]. */
    public val nodes: List<XmlNode> get() = top

    /** Every element in document order, [root] first. */
    public fun elements(): Sequence<XmlElement> = sequenceOf(root) + root.descendants()

    /** The first element whose `id` or `xml:id` is [id], or null. */
    public fun byId(id: String): XmlElement? = elements().firstOrNull { it["id"] == id || it["xml:id"] == id }

    /** The markup. */
    override fun toString(): String = RawText.readable(written())

    private fun written(): String = StringBuilder().also { out -> for (n in top) n.writeTo(out, resolve = false) }.toString()

    /**
     * The markup in UTF-8. When the document was in another encoding, its XML declaration and the
     * `meta` elements that name an encoding now say UTF-8. A byte order mark that was there stays.
     *
     * A document whose encoding cannot be told, because it names one that KitePDF does not read or
     * because its bytes are not in the one that it names, stays in it instead. Every byte that nobody
     * changed is written as it was, and a new character that is not ASCII as a character reference.
     *
     * @throws KiteFormatException when such a document got a character that is not ASCII in a place
     *   where a reference means nothing, such as a comment.
     */
    public fun toByteArray(): ByteArray {
        val bytes = if (keepsBytes) keptBytes(written()) else inUtf8().encodeToByteArray()
        return if (byteOrderMark) byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bytes else bytes
    }

    private fun inUtf8(): String {
        val undo = ArrayList<() -> Unit>()
        try {
            for (e in elements()) if (e.localName.equals("meta", ignoreCase = true)) {
                val charset = e["charset"]
                if (charset != null && !charset.trim().equals("utf-8", ignoreCase = true)) undo += e.setForNow("charset", "utf-8")
                val content = e["content"]
                if (content != null && e["http-equiv"]?.trim().equals("content-type", ignoreCase = true)) {
                    val now = CHARSET.replace(content) { it.groupValues[1] + "utf-8" }
                    if (!now.equals(content, ignoreCase = true)) undo += e.setForNow("content", now)
                }
            }
            val out = StringBuilder()
            var declared = false
            for (n in top) {
                if (n is XmlRaw && !declared && n.markup.startsWith("<?xml") && n.markup.getOrNull(5)?.isWhitespace() == true) {
                    declared = true
                    out.append(if (UTF_8.containsMatchIn(n.markup)) n.markup else n.markup.replace(ENCODING) { "${it.groupValues[1]}${it.groupValues[2]}UTF-8${it.groupValues[2]}" })
                } else n.writeTo(out, resolve = false)
            }
            return RawText.readable(out.toString())
        } finally {
            undo.forEach { it() }
        }
    }

    /** The bytes of [markup], whose characters above ASCII stand for one byte each or are new. */
    private fun keptBytes(markup: String): ByteArray {
        val out = ByteArrayBuilder(markup.length + 16)
        // What ends the part that is being written, where that part takes no references.
        var end: String? = null
        var i = 0
        while (i < markup.length) {
            val c = markup[i]
            if (end == null && c == '<') end = when {
                markup.startsWith("<!--", i) -> "-->"
                markup.startsWith(CDATA, i) -> CDATA_END
                markup.startsWith("<?", i) -> "?>"
                markup.startsWith("<!", i) -> ">"
                else -> null
            } else if (end != null && markup.startsWith(end, i)) end = null
            when {
                c.code < 0x80 -> out.append(c.code.toByte())
                RawText.isByte(markup, i) -> out.append(RawText.byteOf(c))
                end == null || end == CDATA_END -> {
                    val low = markup.getOrNull(i + 1)
                    val pair = c.isHighSurrogate() && low?.isLowSurrogate() == true
                    val code = if (pair) 0x10000 + ((c.code - 0xD800) shl 10) + (low!!.code - 0xDC00) else c.code
                    val reference = "&#x${code.toString(16).uppercase()};"
                    out.append((if (end == null) reference else CDATA_END + reference + CDATA).encodeToByteArray())
                    if (pair) i++
                }
                else -> throw KiteFormatException("The encoding of the document is not known, so '$c' cannot go into a comment or a declaration of it")
            }
            i++
        }
        return out.toByteArray()
    }

    public companion object {
        /**
         * Reads [text], which may be damaged.
         *
         * @throws KiteFormatException when there is no element in it.
         */
        public fun parse(text: String): XmlDocument {
            val mark = text.startsWith('\uFEFF')
            return of(XmlSource(if (mark) text.substring(1) else text).read(), mark, keepsBytes = false)
        }

        /**
         * As above, from bytes in the encoding that their byte order mark, their XML declaration or a
         * `meta` names. Valid UTF-8 is UTF-8, whatever a `meta` says. Where the encoding cannot be told,
         * the document reads as far as it can, and [toByteArray] keeps its bytes.
         */
        public fun parse(bytes: ByteArray): XmlDocument {
            val mark = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
            val text = TextEncoding.decodeCertain(bytes)
            return of(XmlSource(text ?: RawText.of(bytes, if (mark) 3 else 0)).read(), mark, keepsBytes = text == null)
        }

        private fun of(nodes: MutableList<XmlNode>, mark: Boolean, keepsBytes: Boolean): XmlDocument {
            val root = nodes.firstNotNullOfOrNull { it as? XmlElement } ?: throw KiteFormatException("The XML has no element")
            for (n in nodes) n.isTop = true
            return XmlDocument(nodes, root, mark, keepsBytes)
        }

        private val ENCODING = Regex("""(\sencoding\s*=\s*)(["'])[^"']*\2""")
        private val CHARSET = Regex("""(charset\s*=\s*)["']?[^\s;"']+["']?""", RegexOption.IGNORE_CASE)
        private const val CDATA = "<![CDATA["
        private const val CDATA_END = "]]>"
        private val UTF_8 = Regex("""\sencoding\s*=\s*["'][Uu][Tt][Ff]-8["']""")
    }
}

/** A part of an [XmlDocument]: an element, text, or markup of another kind. */
public sealed class XmlNode {
    /** The element that holds this node, or null at the top of a document and for a node that is in none. */
    public var parent: XmlElement? = null
        internal set

    /** Where this last stood among the children of [parent]. It is near there still, since a change moves the others by a few places. */
    internal var slot: Int = 0

    /** Whether this stands at the top of a document. */
    internal var isTop: Boolean = false

    /** The node that follows this one in its element, or null for the last one and for a node that is in none. */
    @KiteRawApi
    public val nextSibling: XmlNode? get() = parent?.let { it.kids.getOrNull(it.indexOf(this) + 1) }

    /** The node as it is written. */
    public val markup: String get() = RawText.readable(StringBuilder().also { writeTo(it, resolve = false) }.toString())

    /** Appends the markup. With [resolve], a reference to an entity of the document type becomes its text. */
    internal abstract fun writeTo(out: StringBuilder, resolve: Boolean)

    /**
     * Takes this node out of its element. With [ownLine], the line break and the indentation before
     * it go too, so that no empty line stays behind. Nothing happens to a node without a parent.
     */
    public fun remove(ownLine: Boolean = false) {
        val home = parent?.kids ?: return
        val at = parent!!.indexOf(this)
        home.removeAt(at)
        parent = null
        if (ownLine && at > 0) {
            val before = home[at - 1]
            if (before is XmlText && before.isLineBreak) {
                home.removeAt(at - 1)
                before.parent = null
            }
        }
    }

    /**
     * Puts [node] in the place of this node, which is out of the document after that.
     *
     * @throws IllegalArgumentException when [node] is in a document already, or this node is in no element.
     */
    public fun replaceWith(node: XmlNode) {
        val home = requireNotNull(parent) { "The node is in no element" }
        home.replace(this, node)
    }
}

/** Text of an element, or a CDATA section. */
public class XmlText internal constructor(internal var raw: String, internal var cdata: Boolean, private val entities: KiteXml.DeclaredEntities?) : XmlNode() {

    /** Text that is not in a document yet. */
    public constructor(text: String) : this(XmlEscape.text(text), false, null)

    /** The characters, with every reference read. Setting it writes them again, in a CDATA section where there was one. */
    public var text: String
        get() = if (cdata) RawText.readable(raw.removePrefix("<![CDATA[").removeSuffix("]]>")) else valueOf(raw, entities)
        set(value) {
            cdata = cdata && "]]>" !in value
            raw = if (cdata) "<![CDATA[$value]]>" else XmlEscape.text(value)
        }

    /** Whether this is the white space that puts what follows on a line of its own. */
    internal val isLineBreak: Boolean get() = !cdata && '\n' in raw && raw.isBlank()

    /** What puts a sibling on a line like the one that follows this text: its last line break and the indentation. */
    internal fun lastLine(): String {
        val feed = raw.lastIndexOf('\n')
        return raw.substring(if (feed > 0 && raw[feed - 1] == '\r') feed - 1 else feed)
    }

    override fun writeTo(out: StringBuilder, resolve: Boolean) {
        out.append(if (resolve && !cdata && entities != null && '&' in raw) XmlEscape.text(KiteXml.decodeEntities(raw, entities)) else raw)
    }
}

/** A comment, a processing instruction, a declaration, or an end tag that closes nothing. It is kept and written as it was. */
public class XmlRaw internal constructor(private val source: String) : XmlNode() {
    /** Whether this is a comment. */
    public val isComment: Boolean get() = source.startsWith("<!--")

    override fun writeTo(out: StringBuilder, resolve: Boolean) {
        out.append(source)
    }

    public companion object {
        /** A comment that says [text]. Two hyphens in a row, which a comment cannot hold, get a space between them. */
        public fun comment(text: String): XmlRaw {
            val safe = text.replace("--", "- -").replace("--", "- -").let { if (it.endsWith('-')) "$it " else it }
            return XmlRaw("<!--$safe-->")
        }
    }
}

/**
 * An element of an [XmlDocument]. Attributes and names are as the markup writes them, prefix and
 * case included.
 */
public class XmlElement internal constructor(private var tag: String, private val entities: KiteXml.DeclaredEntities?) : XmlNode() {

    /** An element called [name] that is not in a document yet, with no content. An attribute whose value is null is left out. */
    public constructor(name: String, vararg attributes: Pair<String, String?>) : this("<$name/>", null) {
        requireName(name)
        for ((key, value) in attributes) set(key, value)
    }

    internal val kids: MutableList<XmlNode> = ArrayList(0)

    /** The end tag as written, or empty when there is none. */
    internal var endTag: String = ""

    /** The start tag in pieces, read when something asks for an attribute. */
    private var pieces: StartTag? = null

    private fun pieces(): StartTag = pieces ?: StartTag(tag).also { pieces = it }

    /** The name as written, such as `dc:title`. Setting it renames both tags. */
    public var name: String
        get() = pieces?.name ?: StartTag.nameOf(tag)
        set(value) {
            requireName(value)
            pieces().name = value
            tag = pieces().join()
            if (endTag.isNotEmpty()) endTag = "</$value>"
        }

    /** The prefix of [name] without its colon, or an empty string. */
    public val prefix: String get() = name.substringBefore(':', "")

    /** [name] without its prefix. */
    public val localName: String get() = name.substringAfter(':')

    /** The namespace that the element is in, or null for none and for a prefix that nothing declares. */
    public val namespace: String? get() = namespaceOf(prefix)

    /** The namespace that [prefix] stands for here, the default one for an empty prefix, or null when nothing declares it. */
    public fun namespaceOf(prefix: String): String? {
        if (prefix == "xml") return "http://www.w3.org/XML/1998/namespace"
        val declaration = if (prefix.isEmpty()) "xmlns" else "xmlns:$prefix"
        var e: XmlElement? = this
        while (e != null) {
            e[declaration]?.let { return it.ifEmpty { null } }
            e = e.parent
        }
        return null
    }

    /** The attributes in the order of the markup, by their written names and with every reference read. */
    public val attributes: Map<String, String>
        get() {
            val out = LinkedHashMap<String, String>()
            for (a in pieces().attributes) if (a.name !in out) out[a.name] = valueOf(a.raw, entities)
            return out
        }

    /** The value of the attribute written as [name], such as `href` or `xlink:href`, or null when it is not there. */
    public operator fun get(name: String): String? =
        pieces().attributes.firstOrNull { it.name == name }?.let { valueOf(it.raw, entities) }

    /**
     * Gives the attribute [name] a [value], or takes it out when that is null. The other attributes
     * stay as they are written, and a new one goes last.
     */
    public operator fun set(name: String, value: String?) {
        val p = pieces()
        val existing = p.attributes.firstOrNull { it.name == name }
        when {
            value == null -> p.attributes.removeAll { it.name == name }
            existing != null -> {
                if (existing.quote.isEmpty()) { existing.quote = "\""; existing.sign = "=" }
                existing.raw = XmlEscape.attribute(value)
            }
            else -> {
                requireName(name)
                p.attributes.add(Attribute(" ", name, "=", "\"", XmlEscape.attribute(value)))
            }
        }
        tag = p.join()
    }

    /** The value of the attribute [localName] in [namespace], whatever prefix the document gives it, or null. */
    public fun attribute(namespace: String, localName: String): String? = pieces().attributes.firstOrNull {
        it.name.substringAfter(':') == localName && ':' in it.name && namespaceOf(it.name.substringBefore(':')) == namespace
    }?.let { valueOf(it.raw, entities) }

    /** What the element holds, in order. It follows every change. */
    public val children: List<XmlNode> get() = kids

    /** The elements among [children]. */
    public val elements: List<XmlElement> get() = kids.filterIsInstance<XmlElement>()

    /** The first child element with this [localName], whatever its prefix, or null. */
    public fun child(localName: String): XmlElement? = kids.firstOrNull { it is XmlElement && it.localName == localName } as XmlElement?

    /** The child elements with this [localName], whatever their prefix. */
    public fun childrenNamed(localName: String): List<XmlElement> = elements.filter { it.localName == localName }

    /** Every element below this one, in document order. A change of the tree during the walk is not seen reliably. */
    public fun descendants(): Sequence<XmlElement> = sequence {
        // A stack of its own, since markup can nest deeper than the call stack of a phone allows.
        val stack = ArrayList<Iterator<XmlNode>>()
        stack.add(kids.iterator())
        while (stack.isNotEmpty()) {
            val it = stack.last()
            if (!it.hasNext()) { stack.removeAt(stack.lastIndex); continue }
            val e = it.next() as? XmlElement ?: continue
            yield(e)
            stack.add(e.kids.iterator())
        }
    }

    /** The text of the element and of every element in it. Setting it replaces everything that the element holds. */
    public var text: String
        get() {
            val out = StringBuilder()
            val stack = ArrayList<Iterator<XmlNode>>()
            stack.add(kids.iterator())
            while (stack.isNotEmpty()) {
                val it = stack.last()
                if (!it.hasNext()) { stack.removeAt(stack.lastIndex); continue }
                when (val n = it.next()) {
                    is XmlText -> out.append(n.text)
                    is XmlElement -> stack.add(n.kids.iterator())
                    is XmlRaw -> {}
                }
            }
            return out.toString()
        }
        set(value) {
            clear()
            if (value.isNotEmpty()) append(XmlText(value))
        }

    /** Takes out everything that the element holds. */
    public fun clear() {
        for (n in kids) n.parent = null
        kids.clear()
    }

    /**
     * Puts [node] after everything else in this element. With [ownLine], it goes on a line of its
     * own with the indentation of the elements before it, in a document that is written that way.
     *
     * @throws IllegalArgumentException when [node] is in a document already. Take it out with
     *   [remove], or add a [copy].
     */
    public fun append(node: XmlNode, ownLine: Boolean = false) {
        if (ownLine) {
            val last = kids.lastOrNull { it is XmlElement }
            if (last != null) return insertAfter(node, last, ownLine = true)
            val outer = lineBefore(this)
            if (outer != null && kids.all { it is XmlText && it.raw.isBlank() }) {
                clear()
                insert(node, 0)
                insert(XmlText("$outer  ", false, null), 0)
                insert(XmlText(outer, false, null), kids.size)
                return
            }
        }
        insert(node, kids.size)
    }

    /** Puts [node] in front of [sibling], a child of this element. [ownLine] is as in [append]. */
    public fun insertBefore(node: XmlNode, sibling: XmlNode, ownLine: Boolean = false) {
        val line = if (ownLine) lineBefore(sibling) else null
        val at = placeOf(sibling)
        insert(node, at)
        if (line != null) insert(XmlText(line, false, null), at + 1)
    }

    /** Puts [node] right after [sibling], a child of this element. [ownLine] is as in [append]. */
    public fun insertAfter(node: XmlNode, sibling: XmlNode, ownLine: Boolean = false) {
        val line = if (ownLine) lineBefore(sibling) else null
        val at = placeOf(sibling) + 1
        insert(node, at)
        if (line != null) insert(XmlText(line, false, null), at)
    }

    /** Parses [markup] as content of this element and puts it after everything else. Its prefixes read as they do here. */
    public fun appendMarkup(markup: String): List<XmlNode> {
        val nodes = XmlSource(markup, entities).read()
        for (n in nodes) insert(n, kids.size)
        return nodes
    }

    /**
     * A copy that stands on its own, to put in this document again or in another one. It carries the
     * namespace declarations that it takes from the elements around this one, and the text of any
     * entity that the document type declares.
     */
    public fun copy(): XmlElement {
        val copy = XmlSource(StringBuilder().also { writeTo(it, resolve = true) }.toString()).read().first { it is XmlElement } as XmlElement
        val used = HashSet<String>()
        for (e in sequenceOf(this) + descendants()) {
            used += e.prefix
            for (a in e.pieces().attributes) if (':' in a.name) used += a.name.substringBefore(':')
        }
        for (p in used) {
            if (p == "xml" || p == "xmlns") continue
            val declaration = if (p.isEmpty()) "xmlns" else "xmlns:$p"
            if (copy[declaration] == null) namespaceOf(p)?.let { copy[declaration] = it }
        }
        return copy
    }

    override fun writeTo(out: StringBuilder, resolve: Boolean) {
        val stack = ArrayList<Pair<XmlElement, Iterator<XmlNode>>>()
        fun open(e: XmlElement) {
            out.append(if (resolve) e.resolvedTag() else e.tag)
            stack.add(e to e.kids.iterator())
        }
        open(this)
        while (stack.isNotEmpty()) {
            val (e, it) = stack.last()
            if (!it.hasNext()) {
                out.append(e.endTag)
                stack.removeAt(stack.lastIndex)
                continue
            }
            val n = it.next()
            if (n is XmlElement) open(n) else n.writeTo(out, resolve)
        }
    }

    /** Gives the attribute [name] a [value] until the answer is called, which puts the tag back as it was written. */
    internal fun setForNow(name: String, value: String): () -> Unit {
        val was = tag
        set(name, value)
        return { tag = was; pieces = null }
    }

    private fun resolvedTag(): String {
        if (entities == null || '&' !in tag) return tag
        val p = StartTag(tag)
        for (a in p.attributes) if ('&' in a.raw) a.raw = XmlEscape.attribute(KiteXml.decodeEntities(a.raw, entities))
        return p.join()
    }

    /** Puts [node] where [child] is. No other child moves, so many of these take time in proportion. */
    internal fun replace(child: XmlNode, node: XmlNode) {
        requireFree(node)
        val at = placeOf(child)
        child.parent = null
        node.parent = this
        node.slot = at
        kids[at] = node
    }

    private fun requireFree(node: XmlNode) {
        require(node.parent == null && !node.isTop) { "The node is in a document. Take it out first, or add a copy" }
        var e: XmlElement? = this
        while (e != null) {
            require(e !== node) { "An element cannot hold itself" }
            e = e.parent
        }
    }

    private fun insert(node: XmlNode, index: Int) {
        requireFree(node)
        if (StartTag.isEmpty(tag)) {
            tag = tag.substring(0, tag.lastIndexOf('/')).trimEnd() + ">"
            pieces = null
        }
        // Also for an element that the document never closes, or what is added would end up outside it.
        if (endTag.isEmpty()) endTag = "</$name>"
        node.parent = this
        node.slot = index
        kids.add(index, node)
    }

    /** How far the child that was last looked for had moved. The one after it has most likely moved as far. */
    private var drift = 0

    /** Where [child] stands in this element, or -1. The search goes both ways from where it should be by now. */
    internal fun indexOf(child: XmlNode): Int {
        if (child.parent !== this) return -1
        if (kids.getOrNull(child.slot) === child) return child.slot
        var low = (child.slot + drift).coerceIn(0, kids.lastIndex)
        var high = low + 1
        while (low >= 0 || high < kids.size) {
            val at = if (low >= 0 && kids[low] === child) low else if (high < kids.size && kids[high] === child) high else -1
            if (at >= 0) { drift = at - child.slot; child.slot = at; return at }
            low--
            high++
        }
        return -1
    }

    private fun placeOf(child: XmlNode): Int {
        val at = indexOf(child)
        require(at >= 0) { "The sibling is not a child of this element" }
        return at
    }

    /** The line break and the indentation in front of [node], or null when it does not start a line. */
    private fun lineBefore(node: XmlNode): String? {
        val home = node.parent ?: return null
        val before = home.kids.getOrNull(home.indexOf(node) - 1)
        return (before as? XmlText)?.takeIf { it.isLineBreak }?.lastLine()
    }

    private fun requireName(name: String) {
        require(XmlEscape.isName(name)) { "$name is not an XML name" }
    }
}

/** The value that the markup [raw] of a text or an attribute stands for. */
private fun valueOf(raw: String, entities: KiteXml.DeclaredEntities?): String = RawText.readable(KiteXml.decodeEntities(raw, entities))

/** One attribute as written: the white space before it, its name, the equals sign with its white space, and its raw value. */
private class Attribute(val lead: String, val name: String, var sign: String, var quote: String, var raw: String)

/** A start tag in pieces that join to what it was read from. */
private class StartTag(source: String) {
    var name: String = nameOf(source)
    val attributes = ArrayList<Attribute>()
    private var tail = ""

    /** What ends it: `>` or `/>`, which damaged markup writes with white space in it. */
    private val close = source.substring(closeAt(source))

    init {
        val end = source.length - close.length
        var i = 1 + name.length
        while (true) {
            val lead = i
            // Anything that cannot start a name is passed over with the white space, and kept with it.
            while (i < end && (source[i].isWhitespace() || source[i] == '=' || source[i] == '/' || source[i] == '"' || source[i] == '\'')) i++
            if (i >= end) { tail = source.substring(lead, end); break }
            val nameAt = i
            while (i < end && source[i] != '=' && !source[i].isWhitespace()) i++
            val nameEnd = i
            while (i < end && source[i].isWhitespace()) i++
            if (i >= end || source[i] != '=') {
                i = nameEnd
                attributes.add(Attribute(source.substring(lead, nameAt), source.substring(nameAt, nameEnd), "", "", ""))
                continue
            }
            i++
            while (i < end && source[i].isWhitespace()) i++
            val sign = source.substring(nameEnd, i)
            val quote = if (i < end && (source[i] == '"' || source[i] == '\'')) source.substring(i, i + 1) else ""
            val valueAt = i + quote.length
            var valueEnd = if (quote.isEmpty()) valueAt else source.indexOf(quote[0], valueAt)
            if (quote.isEmpty()) {
                while (valueEnd < end && !source[valueEnd].isWhitespace()) valueEnd++
            } else if (valueEnd < 0 || valueEnd >= end) {
                // A quote that never closes: the value runs to the end of the tag, and stays damaged until it is set.
                attributes.add(Attribute(source.substring(lead, nameAt), source.substring(nameAt, nameEnd), sign + quote, "", source.substring(valueAt, end)))
                break
            }
            attributes.add(Attribute(source.substring(lead, nameAt), source.substring(nameAt, nameEnd), sign, quote, source.substring(valueAt, valueEnd)))
            i = valueEnd + quote.length
        }
    }

    fun join(): String {
        val out = StringBuilder().append('<').append(name)
        for (a in attributes) out.append(a.lead).append(a.name).append(a.sign).append(a.quote).append(a.raw).append(a.quote)
        return out.append(tail).append(close).toString()
    }

    companion object {
        fun nameOf(tag: String): String {
            val end = closeAt(tag)
            var i = 1
            while (i < end && !tag[i].isWhitespace()) i++
            return tag.substring(1, i)
        }

        /** Whether [tag] is an empty-element tag. */
        fun isEmpty(tag: String): Boolean = tag[closeAt(tag)] == '/'

        /** Where the `>` or `/>` that ends [tag] starts. */
        private fun closeAt(tag: String): Int {
            var i = tag.length - 2
            while (i > 1 && tag[i].isWhitespace()) i--
            return if (i > 1 && tag[i] == '/') i else tag.length - 1
        }
    }
}

/**
 * Reads markup into nodes whose sources join to [s]. It ends tags, document types and the text of
 * scripts where [KiteXml] ends them.
 */
private class XmlSource(private val s: String, private var entities: KiteXml.DeclaredEntities? = null) {
    private val top = ArrayList<XmlNode>()
    private val open = ArrayList<XmlElement>()

    /** Where the open elements of each name stand in [open], the innermost last. */
    private val places = HashMap<String, ArrayList<Int>>()

    /** Where an end tag of each raw text element was last looked for in vain: none follows from there on. */
    private val noEndTagFrom = HashMap<String, Int>()

    private fun add(node: XmlNode) {
        val e = open.lastOrNull()
        if (e == null) top.add(node) else { node.parent = e; node.slot = e.kids.size; e.kids.add(node) }
    }

    fun read(): MutableList<XmlNode> {
        val n = s.length
        var i = 0
        while (i < n) {
            if (s[i] != '<') {
                val end = s.indexOf('<', i).let { if (it < 0) n else it }
                add(XmlText(s.substring(i, end), false, entities))
                i = end
                continue
            }
            i = when {
                s.startsWith("<!--", i) -> raw(i, s.indexOf("-->", i + 2).let { if (it < 0) n else it + 3 })
                s.startsWith("<![CDATA[", i) -> {
                    val end = s.indexOf("]]>", i)
                    val stop = if (end < 0) n else end + 3
                    add(XmlText(s.substring(i, stop), true, entities))
                    stop
                }
                s.startsWith("<?", i) -> raw(i, s.indexOf("?>", i).let { if (it < 0) n else it + 2 })
                s.startsWith("<!DOCTYPE", i, ignoreCase = true) -> {
                    val doctype = KiteXml.readDoctype(s, i + 9)
                    if (entities == null) entities = doctype?.entities
                    raw(i, doctype?.end ?: s.indexOf('>', i).let { if (it < 0) n else it + 1 })
                }
                s.startsWith("<!", i) -> raw(i, s.indexOf('>', i).let { if (it < 0) n else it + 1 })
                else -> tag(i)
            }
        }
        return top
    }

    private fun raw(from: Int, to: Int): Int {
        add(XmlRaw(s.substring(from, to)))
        return to
    }

    private fun tag(from: Int): Int {
        // Told apart before the search for the >, which would go through the same text again for each < in it.
        if (s.getOrNull(from + 1)?.isWhitespace() == true || !KiteXml.opensTag(s, from, html = false)) { add(XmlText(s.substring(from, from + 1), false, entities)); return from + 1 }
        val last = KiteXml.tagEnd(s, from + 1)
        // A lone < that no > follows is text.
        if (last < 0) { add(XmlText(s.substring(from), false, entities)); return s.length }
        val source = s.substring(from, last + 1)
        if (source.length > 1 && source[1] == '/') return endTag(source, last + 1)
        if (source.length < 3 || source[1].isWhitespace() || StartTag.nameOf(source).isEmpty()) {
            add(XmlText(s.substring(from, from + 1), false, entities))
            return from + 1
        }
        val element = XmlElement(source, entities)
        add(element)
        if (StartTag.isEmpty(source)) return last + 1
        val name = element.name
        val local = element.localName.lowercase()
        // The code of a script may hold a lone <, which opens nothing, as KiteXml reads it.
        if (local in KiteXml.RAW_TEXT && last < (noEndTagFrom[local] ?: s.length) && KiteXml.hasEndTag(s, last, local).also { if (!it) noEndTagFrom[local] = last }) {
            var end = s.indexOf('<', last + 1)
            while (end >= 0 && !KiteXml.opensInRawText(s, end, local, raw = false)) end = s.indexOf('<', end + 1)
            if (end > last + 1) {
                push(element, name)
                add(XmlText(s.substring(last + 1, end), false, entities))
                return end
            }
        }
        push(element, name)
        return last + 1
    }

    private fun push(element: XmlElement, name: String) {
        places.getOrPut(name) { ArrayList(1) }.add(open.size)
        open.add(element)
    }

    private fun endTag(source: String, next: Int): Int {
        val name = source.substring(2, source.length - 1).trim()
        val at = places[name]?.lastOrNull()
        if (at == null) { add(XmlRaw(source)); return next }
        while (open.size > at) {
            val closed = open.removeAt(open.lastIndex)
            places.getValue(closed.name).let { it.removeAt(it.lastIndex) }
            if (open.size == at) closed.endTag = source
        }
        return next
    }
}
