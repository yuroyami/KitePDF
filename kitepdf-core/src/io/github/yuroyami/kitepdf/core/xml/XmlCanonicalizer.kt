package io.github.yuroyami.kitepdf.core.xml

import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * The canonical forms of XML that digital signatures are computed over. Two documents that differ only
 * in what XML does not count, such as the order of attributes, have the same canonical form.
 */
@KiteRawApi
public enum class XmlCanonicalForm(
    /** The identifier of the form in a signature. */
    public val uri: String,
    /** Whether comments stay. */
    public val withComments: Boolean,
) {
    /** Canonical XML 1.0 without comments. */
    Xml10("http://www.w3.org/TR/2001/REC-xml-c14n-20010315", false),

    /** Canonical XML 1.0 with comments. */
    Xml10WithComments("http://www.w3.org/TR/2001/REC-xml-c14n-20010315#WithComments", true),

    /** Canonical XML 1.1 without comments. */
    Xml11("http://www.w3.org/2006/12/xml-c14n11", false),

    /** Canonical XML 1.1 with comments. */
    Xml11WithComments("http://www.w3.org/2006/12/xml-c14n11#WithComments", true),

    /** Exclusive XML Canonicalization 1.0 without comments. */
    Exclusive("http://www.w3.org/2001/10/xml-exc-c14n#", false),

    /** Exclusive XML Canonicalization 1.0 with comments. */
    ExclusiveWithComments("http://www.w3.org/2001/10/xml-exc-c14n#WithComments", true);

    internal val isExclusive: Boolean get() = this == Exclusive || this == ExclusiveWithComments

    @KiteRawApi
    public companion object {
        /** The form that [uri] names, or null. */
        public fun of(uri: String?): XmlCanonicalForm? = entries.firstOrNull { it.uri == uri }
    }
}

/**
 * Writes the canonical form of a document, or of one element with everything inside it. That covers
 * every use in the signatures of documents: other subsets of a document need XPath, which KitePDF does not run.
 */
@KiteRawApi
public object XmlCanonicalizer {

    /**
     * The canonical form of the whole [document]. [comments] false leaves the comments out whatever
     * [form] says, as a signature's reference to its own document does. [without] is an element to leave
     * out, as the enveloped signature transform does. [inclusivePrefixes] is the PrefixList of the
     * exclusive form, with `#default` for the default namespace.
     *
     * Throws an [XmlInfosetException] when the document has no canonical form, or one of more than [limit] characters.
     */
    public fun canonicalize(
        document: XmlInfoset,
        form: XmlCanonicalForm,
        inclusivePrefixes: Set<String> = emptySet(),
        comments: Boolean = true,
        without: XmlInfoset.Element? = null,
        limit: Int = DEFAULT_LIMIT,
    ): ByteArray {
        val writer = Writer(document, form, inclusivePrefixes, comments && form.withComments, without, limit)
        var rootSeen = false
        for (node in document.nodes) {
            if (node === without || node is XmlInfoset.Comment && !writer.comments) continue
            if (node is XmlInfoset.Element) {
                writer.subtree(node)
                rootSeen = true
            } else {
                // 2.3: one line feed after each node before the root element, and before each one after it.
                if (rootSeen) writer.line()
                writer.leaf(node)
                if (!rootSeen) writer.line()
            }
        }
        return writer.bytes()
    }

    /** The canonical form of [element] of [document] with everything inside it. The parameters are those of [canonicalize]. */
    public fun canonicalizeElement(
        document: XmlInfoset,
        element: XmlInfoset.Element,
        form: XmlCanonicalForm,
        inclusivePrefixes: Set<String> = emptySet(),
        comments: Boolean = true,
        without: XmlInfoset.Element? = null,
        limit: Int = DEFAULT_LIMIT,
    ): ByteArray {
        val writer = Writer(document, form, inclusivePrefixes, comments && form.withComments, without, limit)
        if (element !== without) writer.subtree(element)
        return writer.bytes()
    }

    private const val DEFAULT_LIMIT = 256 shl 20
    private const val MAX_BASE = 4096

    private class Writer(
        document: XmlInfoset,
        private val form: XmlCanonicalForm,
        prefixes: Set<String>,
        val comments: Boolean,
        private val without: XmlInfoset.Element?,
        private val limit: Int,
    ) {
        private val out = StringBuilder()
        private val inclusive = prefixes.mapTo(HashSet()) { if (it == "#default") "" else it }

        /** The namespaces that the open elements of the output declare, by prefix. */
        private val rendered = HashMap<String, String>()

        init {
            document.relativeNamespace?.let {
                throw XmlInfosetException("the namespace $it is no absolute URI, so the document has no canonical form", unsupported = true)
            }
        }

        fun bytes(): ByteArray = out.toString().encodeToByteArray()

        fun line() {
            out.append('\n')
        }

        private class Open(val element: XmlInfoset.Element, val before: List<Pair<String, String?>>) {
            var next = 0
        }

        fun subtree(apex: XmlInfoset.Element) {
            val open = arrayListOf(start(apex, isApex = true))
            while (open.isNotEmpty()) {
                val top = open.last()
                val child = top.element.children.getOrNull(top.next++)
                when {
                    child == null -> {
                        out.append("</").name(top.element).append('>')
                        for ((prefix, uri) in top.before) if (uri == null) rendered.remove(prefix) else rendered[prefix] = uri
                        open.removeAt(open.lastIndex)
                    }
                    child === without -> Unit
                    child is XmlInfoset.Element -> open += start(child, isApex = false)
                    else -> leaf(child)
                }
                if (out.length > limit) throw XmlInfosetException("the canonical form is too large", unsupported = true)
            }
        }

        fun leaf(node: XmlInfoset.Node) {
            when (node) {
                is XmlInfoset.Text -> text(node.value)
                is XmlInfoset.Comment -> if (comments) out.append("<!--").append(node.value).append("-->")
                is XmlInfoset.Instruction -> {
                    out.append("<?").append(node.target)
                    if (node.data.isNotEmpty()) out.append(' ').append(node.data)
                    out.append("?>")
                }
                is XmlInfoset.Element -> error("an element is no leaf")
            }
        }

        private fun start(e: XmlInfoset.Element, isApex: Boolean): Open {
            out.append('<').name(e)
            val namespaces = (if (form.isExclusive) exclusive(e, isApex) else inclusive(e, isApex))
                .filter { (prefix, uri) -> prefix != "xml" && rendered[prefix].orEmpty() != uri }
            val before = namespaces.map { (prefix, uri) -> prefix to rendered.put(prefix, uri) }
            for ((prefix, uri) in namespaces.sortedWith { a, b -> compareCodePoints(a.first, b.first) }) {
                out.append(if (prefix.isEmpty()) " xmlns" else " xmlns:").append(prefix).append("=\"")
                attributeValue(uri)
                out.append('"')
            }
            val attributes = if (isApex && !form.isExclusive && e.parent != null) withInherited(e) else e.attributes
            for (a in if (attributes.size > 1) attributes.sortedWith(BY_NAME) else attributes) {
                out.append(' ')
                if (a.prefix.isNotEmpty()) out.append(a.prefix).append(':')
                out.append(a.name).append("=\"")
                attributeValue(a.value)
                out.append('"')
            }
            out.append('>')
            return Open(e, before)
        }

        /** The namespaces of the inclusive forms: all that are in scope at the apex, and below it what each element declares. */
        private fun inclusive(e: XmlInfoset.Element, isApex: Boolean): Collection<Pair<String, String>> =
            if (isApex) inScope(e).toList() else e.declarations

        private fun inScope(e: XmlInfoset.Element): Map<String, String> {
            val all = HashMap<String, String>()
            var at: XmlInfoset.Element? = e
            while (at != null) {
                for ((prefix, uri) in at.declarations) if (prefix !in all) all[prefix] = uri
                at = at.parent
            }
            return all
        }

        /** The namespaces of the exclusive forms: those that the start tag uses, and those of the PrefixList as the inclusive forms have them. */
        private fun exclusive(e: XmlInfoset.Element, isApex: Boolean): Collection<Pair<String, String>> {
            val used = LinkedHashMap<String, String>()
            used[e.prefix] = e.namespace
            for (a in e.attributes) if (a.prefix.isNotEmpty()) used[a.prefix] = a.namespace
            if (inclusive.isNotEmpty()) {
                for ((prefix, uri) in if (isApex) inScope(e).toList() else e.declarations) if (prefix in inclusive) used[prefix] = uri
            }
            return used.toList()
        }

        /**
         * The attributes of the apex with those it takes from the ancestors which the output leaves out.
         * Canonical XML 1.0, 2.4 takes the nearest of each attribute of the xml namespace. Version 1.1
         * takes only xml:lang and xml:space, and joins the values of xml:base.
         */
        private fun withInherited(e: XmlInfoset.Element): List<XmlInfoset.Attribute> {
            val own = e.attributes.filter { it.namespace == XmlWellFormedness.XML_NAMESPACE }.mapTo(HashSet()) { it.name }
            val v11 = form == XmlCanonicalForm.Xml11 || form == XmlCanonicalForm.Xml11WithComments
            val found = LinkedHashMap<String, XmlInfoset.Attribute>()
            var base = e.attribute("base", XmlWellFormedness.XML_NAMESPACE)
            var joined = false
            var at = e.parent
            while (at != null) {
                for (a in at.attributes) {
                    if (a.namespace != XmlWellFormedness.XML_NAMESPACE) continue
                    if (v11 && a.name == "base") {
                        base = base?.let { joinUriReferences(a.value, it) } ?: a.value
                        joined = true
                        if (base.length > MAX_BASE) throw XmlInfosetException("xml:base is too long", unsupported = true)
                    } else if (a.name !in own && a.name !in found && (!v11 || a.name == "lang" || a.name == "space")) {
                        found[a.name] = a
                    }
                }
                at = at.parent
            }
            if (!joined) return e.attributes + found.values
            val rest = e.attributes.filter { it.name != "base" || it.namespace != XmlWellFormedness.XML_NAMESPACE } + found.values
            if (base.isNullOrEmpty()) return rest
            return rest + XmlInfoset.Attribute("xml", "base", XmlWellFormedness.XML_NAMESPACE, base, isId = false)
        }

        private fun text(s: String) = escaped(s) {
            when (it) {
                '&' -> "&amp;"
                '<' -> "&lt;"
                '>' -> "&gt;"
                '\r' -> "&#xD;"
                else -> null
            }
        }

        private fun attributeValue(s: String) = escaped(s) {
            when (it) {
                '&' -> "&amp;"
                '<' -> "&lt;"
                '"' -> "&quot;"
                '\t' -> "&#x9;"
                '\n' -> "&#xA;"
                '\r' -> "&#xD;"
                else -> null
            }
        }

        private inline fun escaped(s: String, reference: (Char) -> String?) {
            var from = 0
            for (k in s.indices) {
                val r = reference(s[k]) ?: continue
                out.append(s, from, k).append(r)
                from = k + 1
            }
            out.append(s, from, s.length)
        }

        private fun StringBuilder.name(e: XmlInfoset.Element): StringBuilder {
            if (e.prefix.isNotEmpty()) append(e.prefix).append(':')
            return append(e.name)
        }
    }

    /** 2.2: attributes sort by the name of their namespace, then by their local name. */
    private val BY_NAME = Comparator<XmlInfoset.Attribute> { a, b ->
        compareCodePoints(a.namespace, b.namespace).let { if (it != 0) it else compareCodePoints(a.name, b.name) }
    }

    /** The order of [a] and [b] by code point, which UTF-16 breaks for the characters past U+FFFF. */
    public fun compareCodePoints(a: String, b: String): Int {
        for (k in 0 until minOf(a.length, b.length)) {
            val x = a[k]
            val y = b[k]
            if (x == y) continue
            return if (x.isSurrogate() != y.isSurrogate()) (if (x.isSurrogate()) 1 else -1) else x.compareTo(y)
        }
        return a.length.compareTo(b.length)
    }

    /** The "join-URI-References" function of Canonical XML 1.1, 2.4: RFC 3986, 5.2 for a base that may be relative. */
    internal fun joinUriReferences(base: String, reference: String): String {
        val b = URI.matchEntire(base)!!.groupValues
        val r = URI.matchEntire(reference)!!.groupValues
        val basePath = if (b[5] == ".." || b[5].endsWith("/..")) b[5] + "/" else b[5]
        val (scheme, authority) = when {
            r[1].isNotEmpty() -> r[1] to r[3]
            r[3].isNotEmpty() -> b[1] to r[3]
            else -> b[1] to b[3]
        }
        val absolute = r[1].isNotEmpty() || r[3].isNotEmpty()
        val path = when {
            absolute || r[5].startsWith('/') -> withoutDots(r[5])
            r[5].isEmpty() -> basePath
            b[3].isNotEmpty() && basePath.isEmpty() -> withoutDots("/" + r[5])
            else -> withoutDots(basePath.substring(0, basePath.lastIndexOf('/') + 1) + r[5])
        }
        val query = if (r[6].isNotEmpty() || absolute || r[5].isNotEmpty()) r[6] else b[6]
        return scheme + authority + path + query
    }

    /** "Remove Dot Segments" as Canonical XML 1.1 changes it: leading `../` stays in a relative path, and `//` becomes `/`. */
    private fun withoutDots(path: String): String {
        if (path.isEmpty()) return path
        val out = ArrayList<String>()
        val absolute = path.startsWith('/')
        val segments = path.split('/')
        for (segment in segments) when (segment) {
            "", "." -> Unit
            ".." -> if (out.isNotEmpty() && out.last() != "..") out.removeAt(out.lastIndex) else if (!absolute) out += ".."
            else -> out += segment
        }
        val folder = segments.last().let { it.isEmpty() || it == "." || it == ".." }
        return (if (absolute) "/" else "") + out.joinToString("/") + (if (folder && out.isNotEmpty()) "/" else "")
    }

    /** RFC 3986, appendix B: the scheme with its colon, the authority with its slashes, the path and the query with its mark. */
    private val URI = Regex("""^(([^:/?#]+):)?(//([^/?#]*))?([^?#]*)(\?[^#]*)?(?:#[\s\S]*)?$""")
}
