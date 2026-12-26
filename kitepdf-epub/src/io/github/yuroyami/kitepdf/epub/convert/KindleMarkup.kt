package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.xml.XmlEscape
import io.github.yuroyami.kitepdf.core.xml.XmlNode
import io.github.yuroyami.kitepdf.core.xml.XmlText

/**
 * One XHTML document of a KF8 book as UTF-8, and how it is cut. A Kindle loads the text around a place
 * only, so the document lies in the file as a skeleton, which is the document without the contents of its large
 * elements, and as chunks of up to 8 KB that go back into it. The chunks are pieces of [bytes].
 */
internal class KindleMarkup(root: XmlElement, private val fileNumber: Int) {

    /** A piece of [bytes] from [start] to [end], and the element that it stands in or behind. */
    class Chunk(val start: Int, val end: Int, val selector: String)

    /** Where an element lies: its start tag from [start] to [open], and its end tag from [close] to [end]. */
    private class Span(val start: Int, val parent: Span?, val aid: String?) {
        var open = 0
        var close = 0
        var end = 0
        val children = ArrayList<Span>()
    }

    val bytes: ByteArray
    val chunks: List<Chunk>

    /** Where the start tag of each id is. */
    val places = HashMap<String, Int>()

    private var aids = 0

    init {
        val out = ByteArrayBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n".encodeToByteArray())
        val body = write(root, out)
        out.append('\n'.code.toByte())
        bytes = out.toByteArray()
        chunks = ArrayList<Chunk>().also { if (body != null) cut(body, it) }
    }

    /** The document without its chunks, and then the chunks: the order in which they lie in the file. */
    fun writeTo(out: ByteArrayBuilder) {
        var at = 0
        for (c in chunks) { out.append(bytes, at, c.start - at); at = c.end }
        out.append(bytes, at, bytes.size - at)
        for (c in chunks) out.append(bytes, c.start, c.end - c.start)
    }

    val skeletonSize: Int get() = bytes.size - chunks.sumOf { it.end - it.start }

    /** Writes [root] and answers the span of its `body`. */
    private fun write(root: XmlElement, out: ByteArrayBuilder): Span? {
        class Open(val e: XmlElement, val span: Span, val name: String, val nodes: Iterator<XmlNode>, val inTable: Boolean, val namespace: String?)
        val stack = ArrayList<Open>()
        var body: Span? = null
        fun start(e: XmlElement, parent: Open?) {
            // The default namespace comes down with the walk, because a search upward from each element takes the depth of the page.
            val default = e["xmlns"]?.ifEmpty { null } ?: if (parent == null || e["xmlns"] != null) null else parent.namespace
            val namespace = if (e.prefix.isEmpty()) default else e.namespace
            val html = namespace == null || namespace == XHTML
            val name = if (html) e.localName else e.name
            val inTable = parent?.inTable == true || name == "table"
            // A large table with this attribute stops the pages of a Kindle. It has no use on what is not in the body.
            val aid = if (html && !inTable && name !in PLAIN && (body != null || name == "body")) (fileNumber * 1_000_000L + aids++).toString(32).uppercase() else null
            val span = Span(out.size(), parent?.span, aid)
            parent?.span?.children?.add(span)
            val tag = StringBuilder("<").append(name)
            if (parent == null && e["xmlns"] == null) tag.append(" xmlns=\"$XHTML\"")
            for ((attribute, value) in e.attributes) {
                if (attribute == "aid" || parent == null && attribute == "xmlns" && value != XHTML) continue
                tag.append(' ').append(attribute).append("=\"").append(XmlEscape.attribute(value)).append('"')
            }
            if (aid != null) tag.append(" aid=\"").append(aid).append('"')
            (e["id"] ?: e["name"]?.takeIf { name == "a" })?.let { if (it !in places) places[it] = out.size() }
            val isEmpty = e.children.isEmpty()
            if (isEmpty && (name in VOID || !html)) tag.append("/>") else tag.append('>')
            out.append(tag.toString().encodeToByteArray())
            span.open = out.size()
            if (body == null && name == "body") body = span
            if (isEmpty) {
                span.close = out.size()
                if (html && name !in VOID) out.append("</$name>".encodeToByteArray())
                span.end = out.size()
            } else stack += Open(e, span, name, e.children.iterator(), inTable, default)
        }
        start(root, null)
        while (stack.isNotEmpty()) {
            val top = stack.last()
            if (!top.nodes.hasNext()) {
                top.span.close = out.size()
                out.append("</${top.name}>".encodeToByteArray())
                top.span.end = out.size()
                stack.removeAt(stack.lastIndex)
                continue
            }
            when (val node = top.nodes.next()) {
                is XmlElement -> start(node, top)
                is XmlText -> out.append(XmlEscape.text(node.text.replace("\r\n", "\n").replace('\r', '\n')).encodeToByteArray())
                else -> {}
            }
        }
        return body
    }

    /** Cuts the contents of [body]. An element that is too large for a chunk stays in the skeleton, and its contents are cut. */
    private fun cut(body: Span, into: MutableList<Chunk>) {
        class Open(val span: Span, var next: Int, var from: Int, var selector: String)
        val stack = arrayListOf(Open(body, 0, body.open, "P-//*[@aid='${body.aid}']"))
        fun chunk(o: Open, to: Int) { if (to > o.from) into += Chunk(o.from, to, o.selector); o.from = to }
        while (stack.isNotEmpty()) {
            val o = stack.last()
            val child = o.span.children.getOrNull(o.next++)
            // The text in front of the child, or behind the last one.
            val text = child?.start ?: o.span.close
            while (text - o.from > CHUNK) {
                // What came before the text goes out first, and then as much text as a chunk takes.
                val textStart = maxOf(o.from, o.span.children.getOrNull(o.next - 2)?.end ?: o.from)
                chunk(o, if (textStart > o.from) textStart else textEnd(o.from, o.from + CHUNK))
            }
            if (child == null) { chunk(o, text); stack.removeAt(stack.lastIndex); continue }
            if (child.end - child.start > CHUNK && child.aid != null && child.close > child.open) {
                chunk(o, child.start)
                o.from = child.end
                o.selector = "S-//*[@aid='${child.aid}']"
                stack += Open(child, 0, child.open, "P-//*[@aid='${child.aid}']")
            } else if (child.end - o.from > CHUNK) {
                chunk(o, child.start)
            }
        }
    }

    /** The last place up to [at] where the text from [start] can be cut: between two characters and in no reference. */
    private fun textEnd(start: Int, at: Int): Int {
        val end = KindleIndex.charStart(bytes, at)
        for (i in end - 1 downTo maxOf(start + 1, end - 12)) {
            if (bytes[i] == ';'.code.toByte()) break
            if (bytes[i] == '&'.code.toByte()) return i
        }
        return end
    }

    companion object {
        const val XHTML = "http://www.w3.org/1999/xhtml"
        private const val CHUNK = 8192

        /** The elements that have no end tag. */
        private val VOID = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")
        private val PLAIN = setOf("br", "wbr", "col", "source", "track", "param", "rp", "rt")
    }
}
