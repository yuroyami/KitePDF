package io.github.yuroyami.kitepdf.core.xml

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.xml.XmlWellFormedness.Companion.isNameChar
import io.github.yuroyami.kitepdf.core.xml.XmlWellFormedness.Companion.isNameStart
import io.github.yuroyami.kitepdf.core.xml.XmlWellFormedness.Companion.isXmlChar
import io.github.yuroyami.kitepdf.core.xml.XmlWellFormedness.Companion.isXmlCodePoint
import io.github.yuroyami.kitepdf.core.xml.XmlWellFormedness.Companion.isXmlSpace

/**
 * Why [XmlInfoset.parse] could not read a document. It is malformed, or it is [unsupported]: well
 * formed for all that KitePDF can tell, but with a part that it does not read, such as an entity
 * outside the document.
 */
@KiteRawApi
public class XmlInfosetException internal constructor(message: String, public val unsupported: Boolean) : Exception(message)

/**
 * An XML document as the data model of XPath 1.0 sees it: elements with their namespaces, attributes
 * with their normalized values and the defaults of the internal DTD subset, text, comments and
 * processing instructions. [XmlCanonicalizer] writes it, and digital signatures are read from it.
 *
 * The reading is strict, unlike that of [KiteXml] and [XmlDocument]. A signature may not depend on a
 * guess about broken markup, because another reader could guess otherwise and see other content.
 */
@KiteRawApi
public class XmlInfoset internal constructor(
    /** The comments and the instructions around the root element, and the element itself, in order. */
    internal val nodes: List<Node>,
    /** The document element. */
    public val root: Element,
    /** Whether the document has a document type declaration. */
    public val hasDoctype: Boolean,
    /** A namespace name that is no absolute URI, which has no canonical form (Canonical XML 1.0, 1.3), or null. */
    internal val relativeNamespace: String?,
    /** How many characters the document has. */
    internal val length: Int,
) {
    /** One node of the tree. */
    @KiteRawApi
    public sealed class Node

    /** An element with the local name [name] in the namespace [namespace], which is empty for none. */
    @KiteRawApi
    public class Element internal constructor(
        internal val prefix: String,
        public val name: String,
        public val namespace: String,
        /** The attributes, without the namespace declarations. */
        public val attributes: List<Attribute>,
        /** The prefixes that this start tag declares, each with its namespace. The prefix is empty for the default one. */
        internal val declarations: List<Pair<String, String>>,
        /** The element around this one, or null for the root. */
        public val parent: Element?,
    ) : Node() {
        internal val children = ArrayList<Node>()

        /** The elements directly inside, in order. */
        public val elements: List<Element> get() = children.filterIsInstance<Element>()

        /** The text directly inside, without that of child elements. */
        public val text: String get() = buildString { for (c in children) if (c is Text) append(c.value) }

        /** Whether text other than white space is directly inside. */
        public val hasText: Boolean get() = children.any { c -> c is Text && c.value.any { !it.isXmlSpace() } }

        /** The value of the attribute [name] in [namespace], or null. */
        public fun attribute(name: String, namespace: String = ""): String? =
            attributes.firstOrNull { it.name == name && it.namespace == namespace }?.value

        /** Whether this is the element [name] of [namespace]. */
        public fun isNamed(namespace: String, name: String): Boolean = this.name == name && this.namespace == namespace

        /** The child elements [name] of [namespace], in order. */
        public fun elements(namespace: String, name: String): List<Element> = elements.filter { it.isNamed(namespace, name) }

        /** Every element from this one down, in document order. */
        public fun descendants(): Sequence<Element> = sequence {
            val stack = arrayListOf(this@Element)
            while (stack.isNotEmpty()) {
                val e = stack.removeAt(stack.lastIndex)
                yield(e)
                for (i in e.children.indices.reversed()) (e.children[i] as? Element)?.let { stack += it }
            }
        }

        /** The namespace that [prefix] stands for here, or null when it is not declared. */
        public fun namespaceOf(prefix: String): String? {
            if (prefix == "xml") return XmlWellFormedness.XML_NAMESPACE
            var e: Element? = this
            while (e != null) {
                e.declarations.firstOrNull { it.first == prefix }?.let { return it.second }
                e = e.parent
            }
            return null
        }
    }

    /** An attribute with the local name [name] in the namespace [namespace], which is empty for none. */
    @KiteRawApi
    public class Attribute internal constructor(
        internal val prefix: String,
        public val name: String,
        public val namespace: String,
        /** The normalized value. */
        public val value: String,
        /** Whether the document type declares the attribute as an ID. */
        internal val isId: Boolean,
    )

    internal class Text(val value: String) : Node()

    internal class Comment(val value: String) : Node()

    internal class Instruction(val target: String, val data: String) : Node()

    @KiteRawApi
    public companion object {
        /** The document in [bytes]. Throws an [XmlInfosetException] when they do not hold one that KitePDF reads. */
        public fun parse(bytes: ByteArray): XmlInfoset = InfosetParser(decode(bytes)).run()

        /** [text] as a document, whatever encoding its declaration names. */
        public fun parse(text: String): XmlInfoset = InfosetParser(text).run()

        /** The text of [b] in the encoding that its byte order mark or its XML declaration names, strictly. */
        private fun decode(b: ByteArray): String {
            fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else -1
            val little = at(0) == 0xFF && at(1) == 0xFE
            if (little || at(0) == 0xFE && at(1) == 0xFF) {
                if (b.size % 2 != 0) throw XmlInfosetException("half a character at the end of the document", unsupported = false)
                return CharArray(b.size / 2 - 1) { i ->
                    val first = at(2 * i + 2)
                    val second = at(2 * i + 3)
                    (if (little) second shl 8 or first else first shl 8 or second).toChar()
                }.concatToString()
            }
            val marked = at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF
            val head = CharArray(minOf(b.size, 200)) { at(it).toChar() }.concatToString()
            val name = if (marked) "utf-8" else DECLARED_ENCODING.find(head)?.groupValues?.get(1)?.lowercase() ?: "utf-8"
            return when (name) {
                "utf-8", "utf8" -> try {
                    val from = if (marked) 3 else 0
                    b.decodeToString(from, b.size, throwOnInvalidSequence = true)
                } catch (_: CharacterCodingException) {
                    throw XmlInfosetException("the document is not in UTF-8", unsupported = false)
                }
                "us-ascii", "ascii", "iso-8859-1", "latin1" -> CharArray(b.size) { i ->
                    if (at(i) > 0x7F && name.endsWith("ascii")) throw XmlInfosetException("the document is not in ASCII", unsupported = false)
                    at(i).toChar()
                }.concatToString()
                else -> throw XmlInfosetException("the document is in $name, which KitePDF does not read strictly", unsupported = true)
            }
        }

        private val DECLARED_ENCODING = Regex("""^(?:\u00EF\u00BB\u00BF)?<\?xml[^>]*?\sencoding\s*=\s*["']([A-Za-z][A-Za-z0-9._\-]*)["']""")
    }
}

/** Reads one document for [XmlInfoset]. No step recurses into elements, so nesting has no limit. */
private class InfosetParser(document: String) {

    /** The text being read: the document, or the replacement text of an entity inside it. */
    private class Source(val text: String, val entity: String?, val depth: Int) {
        var at = 0
    }

    private class Open(val element: XmlInfoset.Element, val name: String, val before: List<Pair<String, String?>>)

    private class Default(val value: String?, val type: String)

    // XML 1.0, 2.11: a line ends in one line feed, whatever the file has.
    private val document = if ('\r' in document) document.replace("\r\n", "\n").replace('\r', '\n') else document

    private var s = this.document
    private var i = 0
    private var source = Source(s, null, 0)
    private val sources = ArrayList<Source>()

    private val nodes = ArrayList<XmlInfoset.Node>()
    private val open = ArrayList<Open>()
    private var root: XmlInfoset.Element? = null
    private var hasDoctype = false
    private var relativeNamespace: String? = null

    /** The namespaces in scope, by prefix. */
    private val scope = HashMap<String, String>()
    private val text = StringBuilder()

    /** The replacement text of each internal entity, and null for one that lies outside the document. */
    private val entities = HashMap<String, String?>()
    private val attributeLists = HashMap<String, LinkedHashMap<String, Default>>()

    /** How much text entities and default attributes may still add, so that a small file cannot grow without end. */
    private var budget = 1_000_000L + this.document.length

    fun run(): XmlInfoset {
        if (s.startsWith('\uFEFF')) i = 1
        declaration()
        while (true) {
            if (i >= s.length) {
                if (sources.isEmpty()) break
                leaveEntity()
                continue
            }
            when (s[i]) {
                '<' -> markup()
                '&' -> if (open.isEmpty()) fail("a reference outside the root element") else contentReference()
                else -> characters()
            }
        }
        if (open.isNotEmpty()) fail("the element <${open.last().name}> is never closed")
        return XmlInfoset(nodes, root ?: fail("the document has no root element"), hasDoctype, relativeNamespace, document.length)
    }

    private fun fail(message: String): Nothing = throw XmlInfosetException(message, unsupported = false)

    private fun unsupported(message: String): Nothing = throw XmlInfosetException(message, unsupported = true)

    private fun declaration() {
        if (!s.startsWith("<?xml", i) || s.getOrNull(i + 5)?.isXmlSpace() != true) return
        val end = s.indexOf("?>", i)
        val declared = if (end < 0) null else DECLARATION.matchEntire(s.substring(i, end + 2))
        declared ?: fail("the XML declaration does not read")
        if (declared.groupValues[1] == "1.1") unsupported("the document is in XML 1.1")
        i = end + 2
    }

    private fun markup() {
        when {
            s.startsWith("<!--", i) -> {
                val body = upTo("-->", i + 4, "comment")
                if ("--" in body || body.endsWith('-')) fail("-- inside a comment")
                node(XmlInfoset.Comment(body))
            }
            s.startsWith("<![CDATA[", i) -> {
                if (open.isEmpty()) fail("a CDATA section outside the root element")
                text.append(upTo("]]>", i + 9, "CDATA section"))
            }
            s.startsWith("<!DOCTYPE", i) -> doctype()
            s.startsWith("<?", i) -> instruction()
            s.startsWith("</", i) -> endTag()
            else -> startTag()
        }
    }

    /** The characters from [from] to [end], which it reads past. */
    private fun upTo(end: String, from: Int, what: String): String {
        val at = s.indexOf(end, from)
        if (at < 0) fail("the $what never ends")
        val body = s.substring(from, at)
        requireCharacters(body)
        i = at + end.length
        return body
    }

    private fun requireCharacters(body: String) {
        for (k in body.indices) if (!body[k].isXmlChar(body, k)) fail("the character U+${body[k].code.toString(16)} may not appear in XML")
    }

    private fun node(node: XmlInfoset.Node) {
        flush()
        if (open.isEmpty()) nodes += node else open.last().element.children += node
    }

    private fun flush() {
        if (text.isEmpty()) return
        open.last().element.children += XmlInfoset.Text(text.toString())
        text.clear()
    }

    private fun characters() {
        val start = i
        while (i < s.length && s[i] != '<' && s[i] != '&') {
            val c = s[i]
            if (!c.isXmlChar(s, i)) fail("the character U+${c.code.toString(16)} may not appear in XML")
            if (c == ']' && s.startsWith("]]>", i)) fail("]]> in text")
            if (open.isEmpty() && !c.isXmlSpace()) fail("text outside the root element")
            i++
        }
        if (open.isNotEmpty()) text.append(s, start, i)
    }

    private fun instruction() {
        i += 2
        val target = name()
        if (target.equals("xml", ignoreCase = true)) fail("an XML declaration that is not at the start of the document")
        if (':' in target) fail("$target is no name for a processing instruction")
        val spaced = skipSpace()
        if (!spaced && !s.startsWith("?>", i)) fail("a character in the name of a processing instruction")
        node(XmlInfoset.Instruction(target, upTo("?>", i, "processing instruction")))
    }

    /** Reads an XML Name. */
    private fun name(): String {
        val start = i
        if (i >= s.length || !isNameStart(s[i])) fail("a name is missing")
        i++
        while (i < s.length && isNameChar(s[i])) i++
        return s.substring(start, i)
    }

    private fun skipSpace(): Boolean {
        val start = i
        while (i < s.length && s[i].isXmlSpace()) i++
        return i > start
    }

    /** The prefix of [name], empty for none, and its local part (Namespaces in XML 1.0, 4). */
    private fun qualified(name: String): Pair<String, String> {
        val colon = name.indexOf(':')
        if (colon < 0) return "" to name
        val local = name.substring(colon + 1)
        if (colon == 0 || local.isEmpty() || ':' in local || !isNameStart(local[0])) fail("$name is not a name with a namespace prefix")
        return name.substring(0, colon) to local
    }

    private fun startTag() {
        i++
        val name = name()
        flush()
        if (open.isEmpty() && root != null) fail("a second root element")
        val defaults = attributeLists[name]
        val written = LinkedHashMap<String, Pair<String, Boolean>>()
        var empty = false
        while (true) {
            val spaced = skipSpace()
            if (s.startsWith("/>", i)) {
                empty = true
                i += 2
                break
            }
            if (i < s.length && s[i] == '>') {
                i++
                break
            }
            if (!spaced) fail("no white space before an attribute of <$name>")
            val attribute = name()
            skipSpace()
            if (s.getOrNull(i) != '=') fail("the attribute $attribute has no value")
            i++
            skipSpace()
            val type = defaults?.get(attribute)?.type ?: "CDATA"
            val value = normalized(literal("the value of $attribute"), type)
            if (written.put(attribute, value to (type == "ID")) != null) fail("the attribute $attribute appears twice in <$name>")
        }
        if (defaults != null) for ((attribute, default) in defaults) {
            if (default.value == null || attribute in written) continue
            spend(attribute.length + default.value.length + 16L)
            written[attribute] = default.value to (default.type == "ID")
        }
        val declarations = ArrayList<Pair<String, String>>()
        for ((attribute, value) in written) {
            if (attribute == "xmlns") declarations += "" to value.first
            else if (attribute.startsWith("xmlns:")) declarations += qualified(attribute).second to value.first
        }
        val before = declarations.map { (prefix, uri) ->
            declare(prefix, uri)
            prefix to scope.put(prefix, uri)
        }
        val attributes = ArrayList<XmlInfoset.Attribute>(written.size - declarations.size)
        for ((attribute, value) in written) {
            if (attribute == "xmlns" || attribute.startsWith("xmlns:")) continue
            val (prefix, local) = qualified(attribute)
            attributes += XmlInfoset.Attribute(prefix, local, if (prefix.isEmpty()) "" else namespaceOf(prefix), value.first, value.second)
        }
        if (attributes.size > 1) {
            val seen = HashSet<Pair<String, String>>()
            for (a in attributes) if (!seen.add(a.namespace to a.name)) fail("the attribute ${a.name} appears twice in <$name>")
        }
        val (prefix, local) = qualified(name)
        val namespace = if (prefix.isEmpty()) scope[""].orEmpty() else namespaceOf(prefix)
        val element = XmlInfoset.Element(prefix, local, namespace, attributes, declarations, open.lastOrNull()?.element)
        node(element)
        if (open.isEmpty()) root = element
        if (empty) undeclare(before) else open += Open(element, name, before)
    }

    private fun namespaceOf(prefix: String): String =
        if (prefix == "xml") XmlWellFormedness.XML_NAMESPACE else scope[prefix] ?: fail("the prefix $prefix is not declared")

    /** Checks a namespace declaration (Namespaces in XML 1.0, 3). */
    private fun declare(prefix: String, uri: String) {
        if (prefix == "xmlns" || uri == "http://www.w3.org/2000/xmlns/") fail("the prefix xmlns may not be declared")
        if ((prefix == "xml") != (uri == XmlWellFormedness.XML_NAMESPACE)) fail("the prefix xml and its namespace belong together")
        if (prefix.isNotEmpty() && uri.isEmpty()) fail("the prefix $prefix is declared with an empty name")
        if (uri.isNotEmpty() && !SCHEME.containsMatchIn(uri)) relativeNamespace = uri
    }

    private fun undeclare(before: List<Pair<String, String?>>) {
        for ((prefix, uri) in before) if (uri == null) scope.remove(prefix) else scope[prefix] = uri
    }

    private fun endTag() {
        i += 2
        val name = name()
        skipSpace()
        if (s.getOrNull(i) != '>') fail("the end tag </$name> holds more than its name")
        i++
        if (open.isEmpty() || open.last().name != name) fail("the end tag </$name> matches no start tag")
        if (open.size <= source.depth) fail("an element that starts outside an entity ends in it")
        flush()
        undeclare(open.removeAt(open.lastIndex).before)
    }

    /** The characters between two quotes. */
    private fun literal(what: String): String {
        val quote = s.getOrNull(i)
        if (quote != '"' && quote != '\'') fail("$what is not in quotes")
        val end = s.indexOf(quote, i + 1)
        if (end < 0) fail("$what never ends")
        val value = s.substring(i + 1, end)
        i = end + 1
        return value
    }

    /** The code point that the character reference [body], such as `x41`, names. */
    private fun character(body: String): String {
        val hex = body.startsWith('x')
        val digits = if (hex) body.substring(1) else body
        val ok = digits.isNotEmpty() && digits.length <= 12 && digits.all { it in '0'..'9' || hex && (it in 'a'..'f' || it in 'A'..'F') }
        val code = if (ok) digits.toLong(if (hex) 16 else 10) else -1
        if (!isXmlCodePoint(code)) fail("the reference &#$body; names no character of XML")
        if (code < 0x10000) return code.toInt().toChar().toString()
        val rest = code.toInt() - 0x10000
        return charArrayOf((0xD800 + (rest shr 10)).toChar(), (0xDC00 + (rest and 0x3FF)).toChar()).concatToString()
    }

    /** The body of the reference that starts at [at] of [from]: `#60` or a name. */
    private fun referenceAt(from: String, at: Int): String {
        val end = from.indexOf(';', at)
        val body = if (end < 0) "" else from.substring(at + 1, end)
        if (body.isEmpty() || body[0] != '#' && !(isNameStart(body[0]) && body.all(::isNameChar))) fail("an & that starts no reference")
        return body
    }

    private fun replacement(entity: String): String {
        if (entity !in entities) {
            if (hasDoctype) unsupported("the entity &$entity; is not declared in the document")
            fail("the entity &$entity; is not declared")
        }
        val value = entities[entity] ?: unsupported("the entity &$entity; lies outside the document")
        spend(value.length + 1L)
        return value
    }

    private fun spend(characters: Long) {
        budget -= characters
        if (budget < 0) unsupported("the entities of the document grow too large")
    }

    private fun contentReference() {
        val body = referenceAt(s, i)
        i += body.length + 2
        val simple = if (body[0] == '#') character(body.substring(1)) else PREDEFINED[body]
        if (simple != null) {
            text.append(simple)
            return
        }
        val value = replacement(body)
        if (source.entity == body || sources.any { it.entity == body }) fail("the entity &$body; contains itself")
        source.at = i
        sources += source
        source = Source(value, body, open.size)
        s = value
        i = 0
    }

    private fun leaveEntity() {
        if (open.size != source.depth) fail("an element that starts in an entity does not end in it")
        source = sources.removeAt(sources.lastIndex)
        s = source.text
        i = source.at
    }

    /** The value of an attribute from its [literal] (XML 1.0, 3.3.3): white space becomes spaces, and references are replaced. */
    private fun normalized(literal: String, type: String): String {
        val plain = literal.none { it == '&' || it == '<' || it < ' ' || it >= '\uD800' }
        val value = if (plain) literal else StringBuilder().also { append(it, literal, emptyList()) }.toString()
        if (type == "CDATA") return value
        return value.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun append(out: StringBuilder, literal: String, inside: List<String>) {
        var k = 0
        while (k < literal.length) {
            val c = literal[k]
            when {
                c == '<' -> fail("< in the value of an attribute")
                c == '&' -> {
                    val body = referenceAt(literal, k)
                    k += body.length + 2
                    val simple = if (body[0] == '#') character(body.substring(1)) else PREDEFINED[body]
                    if (simple != null) out.append(simple) else {
                        if (body in inside) fail("the entity &$body; contains itself")
                        if (inside.size >= MAX_ENTITY_DEPTH) unsupported("the entities of the document nest too deep")
                        append(out, replacement(body), inside + body)
                    }
                    continue
                }
                c.isXmlSpace() -> out.append(' ')
                c.isXmlChar(literal, k) -> out.append(c)
                else -> fail("the character U+${c.code.toString(16)} may not appear in XML")
            }
            k++
        }
    }

    private fun doctype() {
        if (hasDoctype || root != null) fail("a DOCTYPE where none may be")
        hasDoctype = true
        i += 9
        if (!skipSpace()) fail("a DOCTYPE without a name")
        name()
        skipSpace()
        externalId()
        skipSpace()
        if (s.getOrNull(i) == '[') {
            i++
            subset()
            skipSpace()
        }
        if (s.getOrNull(i) != '>') fail("the DOCTYPE does not read")
        i++
    }

    /** Reads past `SYSTEM "..."` or `PUBLIC "..." "..."`, and says whether one was there. */
    private fun externalId(): Boolean {
        val public = s.startsWith("PUBLIC", i)
        if (!public && !s.startsWith("SYSTEM", i)) return false
        i += 6
        repeat(if (public) 2 else 1) {
            if (!skipSpace() && it == 0) fail("an external identifier does not read")
            literal("an external identifier")
        }
        return true
    }

    /** Reads the internal subset, past its `]`. */
    private fun subset() {
        while (true) {
            skipSpace()
            when {
                i >= s.length -> fail("the internal subset of the DOCTYPE never ends")
                s[i] == ']' -> {
                    i++
                    return
                }
                s[i] == '%' -> unsupported("the DOCTYPE uses a parameter entity")
                s.startsWith("<!--", i) -> if ("--" in upTo("-->", i + 4, "comment")) fail("-- inside a comment")
                s.startsWith("<?", i) -> upTo("?>", i + 2, "processing instruction")
                s.startsWith("<!ENTITY", i) -> entity()
                s.startsWith("<!ATTLIST", i) -> attributeList()
                s.startsWith("<!ELEMENT", i) || s.startsWith("<!NOTATION", i) -> skipDeclaration()
                else -> fail("a declaration of the DOCTYPE does not read")
            }
        }
    }

    private fun skipDeclaration() {
        while (i < s.length && s[i] != '>') {
            when (s[i]) {
                '"', '\'' -> literal("a literal of the DOCTYPE")
                '%' -> unsupported("the DOCTYPE uses a parameter entity")
                else -> i++
            }
        }
        endDeclaration()
    }

    private fun endDeclaration() {
        skipSpace()
        if (s.getOrNull(i) != '>') fail("a declaration of the DOCTYPE does not read")
        i++
    }

    private fun entity() {
        i += 8
        if (!skipSpace()) fail("an entity without a name")
        if (s.getOrNull(i) == '%') {
            // A parameter entity counts only where the DOCTYPE uses it, which subset() refuses.
            i++
            return skipDeclaration()
        }
        val name = name()
        if (!skipSpace()) fail("the entity $name has no value")
        val value: String?
        if (externalId()) {
            value = null
            if (skipSpace() && s.startsWith("NDATA", i)) {
                i += 5
                skipSpace()
                name()
            }
        } else {
            value = entityValue(literal("the entity $name"))
        }
        endDeclaration()
        // The first declaration of an entity is the one that binds (XML 1.0, 4.2).
        if (name !in entities) entities[name] = value
    }

    /** The replacement text of an entity (XML 1.0, 4.5): character references are replaced, the others wait. */
    private fun entityValue(literal: String): String {
        requireCharacters(literal)
        if ('%' in literal) unsupported("the DOCTYPE uses a parameter entity")
        if ("&#" !in literal) return literal
        return buildString {
            var k = 0
            while (k < literal.length) {
                if (literal.startsWith("&#", k)) {
                    val body = referenceAt(literal, k)
                    append(character(body.substring(1)))
                    k += body.length + 2
                } else {
                    append(literal[k++])
                }
            }
        }
    }

    private fun attributeList() {
        i += 9
        if (!skipSpace()) fail("an ATTLIST without an element")
        val list = attributeLists.getOrPut(name()) { LinkedHashMap() }
        while (true) {
            val spaced = skipSpace()
            if (s.getOrNull(i) == '>') break
            if (s.getOrNull(i) == '%') unsupported("the DOCTYPE uses a parameter entity")
            if (!spaced) fail("an ATTLIST does not read")
            val attribute = name()
            if (!skipSpace()) fail("the attribute $attribute has no type")
            val type = if (s.getOrNull(i) == '(') enumeration() else name().also {
                if (it !in ATTRIBUTE_TYPES) fail("the attribute $attribute has no known type")
                if (it == "NOTATION") {
                    skipSpace()
                    enumeration()
                }
            }
            if (!skipSpace()) fail("the attribute $attribute has no default")
            var value: String? = null
            when {
                s.startsWith("#REQUIRED", i) -> i += 9
                s.startsWith("#IMPLIED", i) -> i += 8
                else -> {
                    if (s.startsWith("#FIXED", i)) {
                        i += 6
                        skipSpace()
                    }
                    value = normalized(literal("the default of $attribute"), type)
                }
            }
            // The first declaration of an attribute is the one that binds (XML 1.0, 3.3).
            if (attribute !in list) list[attribute] = Default(value, type)
        }
        i++
    }

    private fun enumeration(): String {
        val end = s.indexOf(')', i)
        if (s.getOrNull(i) != '(' || end < 0) fail("an enumeration of the DOCTYPE does not read")
        i = end + 1
        return "enumeration"
    }

    private companion object {
        const val MAX_ENTITY_DEPTH = 32
        val PREDEFINED = mapOf("lt" to "<", "gt" to ">", "amp" to "&", "apos" to "'", "quot" to "\"")
        val ATTRIBUTE_TYPES = setOf("CDATA", "ID", "IDREF", "IDREFS", "ENTITY", "ENTITIES", "NMTOKEN", "NMTOKENS", "NOTATION")
        val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:")
        val DECLARATION = Regex(
            """<\?xml\s+version\s*=\s*["'](1\.[0-9]+)["'](?:\s+encoding\s*=\s*["'][A-Za-z][A-Za-z0-9._\-]*["'])?""" +
                """(?:\s+standalone\s*=\s*["'](?:yes|no)["'])?\s*\?>""",
        )
    }
}
