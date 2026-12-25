package io.github.yuroyami.kitepdf.core.xml

/**
 * Writes an XML document from its start to its end. It escapes what it is given, closes what was
 * opened, and refuses a name that is not one, so what comes out is always well formed:
 *
 * ```kotlin
 * val xml = XmlWriter(indent = "  ")
 * xml.declaration()
 * xml.element("container", "version" to "1.0") {
 *     empty("rootfile", "full-path" to "EPUB/package.opf")
 * }
 * val text = xml.toString()
 * ```
 *
 * To change a document that exists, use [XmlDocument], which keeps the rest of it as it was.
 *
 * @param out where the markup goes. A caller that writes a large document can hand in its own.
 * @param indent the white space of one level, or null to write no white space of its own. An
 *   element that holds text stays on one line, because white space inside it would change the text.
 */
public class XmlWriter(private val out: StringBuilder = StringBuilder(), private val indent: String? = null) {

    private class Open(val name: String, val mixed: Boolean) {
        var hasText = mixed
        var hasChildren = false
    }

    private val open = ArrayList<Open>()

    /** Whether the last start tag still waits for its `>` or `/>`. */
    private var pending = false

    /** The XML declaration, for UTF-8, which is what the bytes of [toString] should be encoded as. */
    public fun declaration(): XmlWriter {
        check(out.isEmpty()) { "An XML declaration comes first" }
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        return this
    }

    /** Opens the element [name]. An attribute whose value is null is left out. */
    public fun start(name: String, vararg attributes: Pair<String, String?>): XmlWriter {
        require(XmlEscape.isName(name)) { "$name is not an XML name" }
        closeTag()
        newLine()
        open.lastOrNull()?.hasChildren = true
        out.append('<').append(name)
        open.add(Open(name, mixed = open.lastOrNull()?.hasText == true))
        pending = true
        for ((key, value) in attributes) attribute(key, value)
        return this
    }

    /** One more attribute of the element that [start] just opened. A null [value] writes nothing. */
    public fun attribute(name: String, value: String?): XmlWriter {
        if (value == null) return this
        check(pending) { "The start tag is closed already" }
        require(XmlEscape.isName(name)) { "$name is not an XML name" }
        out.append(' ').append(name).append("=\"").append(XmlEscape.attribute(value)).append('"')
        return this
    }

    /** Closes the innermost open element. One without content closes as an empty-element tag. */
    public fun end(): XmlWriter {
        val element = open.removeAt(open.lastIndex)
        if (pending) {
            out.append("/>")
            pending = false
        } else {
            if (element.hasChildren && !element.hasText) lineBreak()
            out.append("</").append(element.name).append('>')
        }
        if (open.isEmpty() && indent != null) out.append('\n')
        return this
    }

    /** An element with what [content] writes in it. */
    public inline fun element(name: String, vararg attributes: Pair<String, String?>, content: XmlWriter.() -> Unit): XmlWriter {
        start(name, *attributes)
        content()
        return end()
    }

    /** An element that holds [text]. */
    public fun element(name: String, text: String, vararg attributes: Pair<String, String?>): XmlWriter {
        start(name, *attributes)
        text(text)
        return end()
    }

    /** An element without content. */
    public fun empty(name: String, vararg attributes: Pair<String, String?>): XmlWriter {
        start(name, *attributes)
        return end()
    }

    /** Text inside the open element. */
    public fun text(text: String): XmlWriter {
        if (text.isEmpty()) return this
        closeTag()
        open.lastOrNull()?.hasText = true
        out.append(XmlEscape.text(text))
        return this
    }

    /** [markup] as it is, which the caller vouches for. It counts as text when an indent is wanted. */
    public fun raw(markup: String): XmlWriter {
        if (markup.isEmpty()) return this
        closeTag()
        open.lastOrNull()?.hasText = true
        out.append(markup)
        return this
    }

    /** A comment. Two hyphens in a row, which a comment cannot hold, get a space between them. */
    public fun comment(text: String): XmlWriter {
        closeTag()
        newLine()
        open.lastOrNull()?.hasChildren = true
        out.append(XmlRaw.comment(text).markup)
        if (open.isEmpty() && indent != null) out.append('\n')
        return this
    }

    /** What was written so far. Complete once every element is closed. */
    override fun toString(): String = out.toString()

    private fun closeTag() {
        if (pending) out.append('>')
        pending = false
    }

    /** A new line before a child of the open element, unless the element holds text. */
    private fun newLine() {
        val parent = open.lastOrNull() ?: return
        if (!parent.hasText) lineBreak()
    }

    private fun lineBreak() {
        if (indent == null) return
        out.append('\n')
        repeat(open.size) { out.append(indent) }
    }
}
