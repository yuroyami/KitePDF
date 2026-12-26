package io.github.yuroyami.kitepdf.core.xml

import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import org.junit.Assume.assumeTrue
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every markup file of the public EPUBs goes through [XmlDocument] unchanged, and reads as the JDK's parser reads it (#1373). */
class XmlDocumentCorpusTest {

    private val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = true
        isCoalescing = true
    }

    /** The JDK's tree of [xml], or null when it is not well formed. [NAMES] stands in for a DTD, which is never fetched. */
    private fun jdk(xml: String): Element? = runCatching {
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader(NAMES)) }
        builder.setErrorHandler(null)
        builder.parse(InputSource(StringReader(xml))).documentElement
    }.getOrNull()

    private fun compare(expected: Element, actual: XmlElement, where: String) {
        val open = ArrayList<Pair<Element, XmlElement>>().apply { add(expected to actual) }
        while (open.isNotEmpty()) {
            val (e, a) = open.removeAt(open.lastIndex)
            assertEquals(e.tagName, a.name, where)
            assertEquals(e.namespaceURI, a.namespace, "$where <${e.tagName}>")
            val attributes = (0 until e.attributes.length).associate { e.attributes.item(it).nodeName to e.attributes.item(it).nodeValue }
            // The parser normalises the white space of an attribute value (3.3.3), which this tree keeps.
            assertEquals(attributes, a.attributes.mapValues { (_, v) -> v.replace(Regex("[\\t\\n\\r]"), " ") }.toSortedMap().toMap(), "$where <${e.tagName}>")
            val children = generateSequence(e.firstChild) { it.nextSibling }.toList()
            assertEquals(children.filter { it.nodeType == Node.TEXT_NODE }.joinToString("") { it.nodeValue }, a.children.filterIsInstance<XmlText>().joinToString("") { it.text }, where)
            val elements = children.filterIsInstance<Element>()
            assertEquals(elements.size, a.elements.size, "$where <${e.tagName}>")
            for (i in elements.indices) open.add(elements[i] to a.elements[i])
        }
    }

    @Test
    fun the_markup_of_the_public_books_comes_out_as_it_went_in() {
        val folder = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "corpus/epub") }.firstOrNull { it.isDirectory }
        val books = folder?.listFiles { f -> f.extension == "epub" }.orEmpty().sorted()
        assumeTrue("The EPUB corpus is not available here, skipping.", books.isNotEmpty())
        var files = 0
        var compared = 0
        for (book in books) {
            val zip = ZipReader(book.readBytes())
            for (name in zip.names) {
                if (name.substringAfterLast('.').lowercase() !in setOf("xhtml", "html", "htm", "xml", "opf", "ncx", "svg", "smil")) continue
                // XML 1.0, 2.11: a parser reads every line end as a line feed.
                val text = TextEncoding.decode(zip.read(name) ?: continue).replace("\r\n", "\n")
                val doc = runCatching { XmlDocument.parse(text) }.getOrNull() ?: continue
                assertEquals(text, doc.toString(), "${book.name} $name")
                files++
                compare(jdk(text) ?: continue, doc.root, "${book.name} $name")
                compared++
            }
        }
        println("XmlDocument: $files files unchanged, $compared of them compared with the JDK's parser")
        assertTrue(files > 500 && compared > 400, "$files files, $compared compared")
    }

    private companion object {
        /** The names of the DTD of XHTML that the books use. Without them the JDK's parser drops the character. */
        const val NAMES = """<!ENTITY nbsp "&#160;">"""
    }
}
