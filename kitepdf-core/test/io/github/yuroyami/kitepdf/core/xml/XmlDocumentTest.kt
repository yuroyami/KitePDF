package io.github.yuroyami.kitepdf.core.xml

import kotlin.time.TimeSource
import io.github.yuroyami.kitepdf.core.KiteFormatException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The tree that the EPUB, SVG and XPS editors change: what nobody touches stays as it was (#1373). */
class XmlDocumentTest {

    private fun lossless(xml: String): XmlDocument = XmlDocument.parse(xml).also { assertEquals(xml, it.toString()) }

    private val opf = """<?xml version='1.0' encoding="utf-8" standalone = 'no' ?>
<!-- made by hand -- almost -->
<package xmlns="http://www.idpf.org/2007/opf"   version="3.0"
         unique-identifier='id'>
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title id="t">Alice&#x2019;s &amp; more</dc:title>
    <dc:language>en</dc:language >
  </metadata>
  <manifest>
    <item id="a" href='a.xhtml' media-type="application/xhtml+xml"/>
    <item id="b" href='b.xhtml' media-type="application/xhtml+xml" />
  </manifest>
  <spine/>
</package>
"""

    @Test
    fun what_nobody_changed_is_written_as_it_was() {
        lossless(opf)
        lossless("<a b = '1'\n\tc=\"2\" ><![CDATA[ <x> ]]><?pi some thing?><b/><c  /></a  >\n<!-- end -->\n")
        lossless("<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"svg11.dtd\" [ <!ENTITY ns \"http://x/>\"> ]>\n<svg xmlns:a=\"&ns;\"/>")
        lossless("\r\n<a>\r\n</a>\r\n")
    }

    @Test
    fun damaged_markup_is_written_as_it_was() {
        lossless("<a><b>one<c>two</a>")
        lossless("<a>one</b>two</a>tail")
        lossless("<a x=1 y z='&nope;' x=2 / >text</a>")
        lossless("<a><b attr=\"never closed><c/></a>")
        lossless("<a>5 < 6 && 7 <8</a>")
        lossless("<a><!-- open")
        lossless("<a><![CDATA[ open")
        lossless("<a><b")
        lossless("<a><script>if (a < b) { x = '</p>'; }</script><p>1</p></a>")
        lossless("<a><>x</ ></a>")
        lossless("<a \"b\" ='c'/>")
        lossless("<a href=x/y/>")
    }

    @Test
    fun a_document_without_an_element_is_refused() {
        assertFailsWith<KiteFormatException> { XmlDocument.parse("just text") }
        assertFailsWith<KiteFormatException> { XmlDocument.parse(ByteArray(0)) }
    }

    @Test
    fun attributes_read_with_their_references_and_keep_their_written_names() {
        val e = XmlDocument.parse("<svg viewBox='0 0 1 1' xlink:href=\"a&amp;b&#10;c&eacute;\" bare = x ViewBox='no'/>").root
        assertEquals("0 0 1 1", e["viewBox"])
        assertEquals("a&b\nc\u00E9", e["xlink:href"])
        assertEquals("x", e["bare"])
        assertNull(e["viewbox"])
        assertEquals(listOf("viewBox", "xlink:href", "bare", "ViewBox"), e.attributes.keys.toList())
    }

    @Test
    fun a_changed_attribute_leaves_its_neighbours_as_written() {
        val doc = XmlDocument.parse("<a  one='1'\n two = \"2\"  three=3 four/>")
        doc.root["two"] = "x \"y\" & <z>"
        assertEquals("<a  one='1'\n two = \"x &quot;y&quot; &amp; &lt;z&gt;\"  three=3 four/>", doc.toString())
        assertEquals("x \"y\" & <z>", doc.root["two"])
        doc.root["three"] = "33"
        doc.root["four"] = "it's"
        doc.root["one"] = null
        doc.root["five"] = "5"
        assertEquals("<a\n two = \"x &quot;y&quot; &amp; &lt;z&gt;\"  three=\"33\" four=\"it&#39;s\" five=\"5\"/>", doc.toString())
        doc.root["missing"] = null
        assertFailsWith<IllegalArgumentException> { doc.root["not a name"] = "x" }
        assertFailsWith<IllegalArgumentException> { doc.root["a><b"] = "x" }
    }

    @Test
    fun an_attribute_that_was_written_twice_goes_out_with_both() {
        val doc = XmlDocument.parse("<a x='1' x='2' y='3'/>")
        assertEquals("1", doc.root["x"])
        doc.root["x"] = null
        assertEquals("<a y='3'/>", doc.toString())
    }

    @Test
    fun a_white_space_character_in_a_value_comes_back_from_a_parser() {
        val doc = XmlDocument.parse("<a/>")
        doc.root["v"] = "one\ntwo\tthree\r"
        assertEquals("<a v=\"one&#10;two&#9;three&#13;\"/>", doc.toString())
    }

    @Test
    fun characters_that_xml_cannot_hold_are_left_out() {
        val doc = XmlDocument.parse("<a/>")
        val lone = charArrayOf('x', 0xD800.toChar(), 'y').concatToString()
        val pair = charArrayOf(0xD83D.toChar(), 0xDE00.toChar()).concatToString()
        doc.root.text = "a\u0000b\u0008c\uFFFE$lone$pair"
        assertEquals("<a>abcxy$pair</a>", doc.toString())
    }

    @Test
    fun an_empty_element_opens_when_something_goes_in() {
        val doc = XmlDocument.parse("<a><b  x='1' /></a>")
        val b = doc.root.elements.single()
        b.append(XmlText("1 < 2"))
        assertEquals("<a><b  x='1'>1 &lt; 2</b></a>", doc.toString())
        assertEquals("1", b["x"])
    }

    @Test
    fun an_element_that_never_closed_gets_its_end_tag_before_what_comes_after() {
        val doc = XmlDocument.parse("<a><b>one<c>two</a>")
        val c = doc.elements().first { it.name == "c" }
        c.append(XmlElement("d"))
        assertEquals("<a><b>one<c>two<d/></c></a>", doc.toString())
    }

    @Test
    fun new_elements_go_on_lines_of_their_own() {
        val doc = XmlDocument.parse(opf)
        val manifest = doc.root.child("manifest")!!
        manifest.append(XmlElement("item", "id" to "c", "href" to "c.xhtml", "media-type" to null), ownLine = true)
        doc.root.child("spine")!!.append(XmlElement("itemref", "idref" to "c"), ownLine = true)
        val expected = opf
            .replace("  </manifest>", "    <item id=\"c\" href=\"c.xhtml\"/>\n  </manifest>")
            .replace("  <spine/>", "  <spine>\n    <itemref idref=\"c\"/>\n  </spine>")
        assertEquals(expected, doc.toString())
        manifest.elements[1].remove(ownLine = true)
        assertEquals(expected.replace("    <item id=\"b\" href='b.xhtml' media-type=\"application/xhtml+xml\" />\n", ""), doc.toString())
    }

    @Test
    fun a_document_on_one_line_stays_on_one_line() {
        val doc = XmlDocument.parse("<a><b/></a>")
        doc.root.append(XmlElement("c"), ownLine = true)
        doc.root.insertBefore(XmlElement("d"), doc.root.elements[0], ownLine = true)
        assertEquals("<a><d/><b/><c/></a>", doc.toString())
    }

    @Test
    fun nodes_go_before_and_after_their_siblings() {
        val doc = XmlDocument.parse("<a>\r\n\t<b/>\r\n\t<c/>\r\n</a>")
        val (b, c) = doc.root.elements
        doc.root.insertBefore(XmlElement("x"), b, ownLine = true)
        doc.root.insertAfter(XmlElement("y"), b, ownLine = true)
        doc.root.insertBefore(XmlRaw.comment("a -- b-"), c)
        assertEquals("<a>\r\n\t<x/>\r\n\t<b/>\r\n\t<y/>\r\n\t<!--a - - b- --><c/>\r\n</a>", doc.toString())
        assertFailsWith<IllegalArgumentException> { b.insertAfter(XmlElement("z"), c) }
    }

    @Test
    fun a_node_stands_in_one_place_only() {
        val doc = XmlDocument.parse("<a><b><c/></b></a>")
        val b = doc.root.elements[0]
        val c = b.elements[0]
        assertFailsWith<IllegalArgumentException> { doc.root.append(c) }
        assertFailsWith<IllegalArgumentException> { c.append(doc.root) }
        b.remove()
        assertNull(b.parent)
        assertFailsWith<IllegalArgumentException> { c.append(b) }
        c.remove()
        doc.root.append(c)
        assertSame(doc.root, c.parent)
        assertEquals("<a><c/></a>", doc.toString())
        doc.root.append(b.copy())
        assertEquals("<a><c/><b></b></a>", doc.toString())
    }

    @Test
    fun text_reads_through_the_tree_and_replaces_it() {
        val doc = XmlDocument.parse("<a>one <b>&lt;two&gt;</b><!-- no --><![CDATA[ & three]]></a>")
        assertEquals("one <two> & three", doc.root.text)
        val cdata = doc.root.children.filterIsInstance<XmlText>().last()
        cdata.text = "x < y"
        assertEquals("<a>one <b>&lt;two&gt;</b><!-- no --><![CDATA[x < y]]></a>", doc.toString())
        cdata.text = "x ]]> y"
        assertEquals("<a>one <b>&lt;two&gt;</b><!-- no -->x ]]&gt; y</a>", doc.toString())
        doc.root.text = "new"
        assertEquals("<a>new</a>", doc.toString())
    }

    @Test
    fun prefixes_resolve_where_they_are_used() {
        val doc = XmlDocument.parse("<a xmlns='urn:d' xmlns:p='urn:p'><p:b xmlns:p='urn:q' p:x='1' x='2'><c xmlns=''/></p:b><u:v/></a>")
        val b = doc.root.elements[0]
        assertEquals("urn:d", doc.root.namespace)
        assertEquals("urn:q", b.namespace)
        assertEquals("p", b.prefix)
        assertEquals("b", b.localName)
        assertEquals("1", b.attribute("urn:q", "x"))
        assertNull(b.attribute("urn:d", "x"), "an attribute without a prefix is in no namespace")
        assertNull(b.elements[0].namespace)
        assertNull(doc.root.elements[1].namespace)
        assertEquals("http://www.w3.org/XML/1998/namespace", b.namespaceOf("xml"))
    }

    @Test
    fun the_entities_of_the_document_type_read_as_their_text() {
        // Adobe Illustrator declares its namespaces this way.
        val xml = "<!DOCTYPE svg [ <!ENTITY ns_svg \"http://www.w3.org/2000/svg\"> <!ENTITY who \"A&amp;B\"> ]><svg xmlns=\"&ns_svg;\"><t k='&who;'>&who;</t></svg>"
        val doc = lossless(xml)
        assertEquals("http://www.w3.org/2000/svg", doc.root.namespace)
        assertEquals("A&B", doc.root.text)
        val copy = doc.root.elements[0].copy()
        assertEquals("<t k='A&amp;B' xmlns=\"http://www.w3.org/2000/svg\">A&amp;B</t>", copy.markup)
    }

    @Test
    fun a_copy_takes_the_namespaces_it_needs_with_it() {
        val doc = XmlDocument.parse("<a xmlns='urn:d' xmlns:x='urn:x' xmlns:unused='urn:u'><b x:k='1'><x:c/></b></a>")
        val copy = doc.root.elements[0].copy()
        assertEquals("urn:d", copy.namespace)
        assertEquals("1", copy.attribute("urn:x", "k"))
        assertNull(copy["xmlns:unused"])
        assertEquals("<a xmlns='urn:d' xmlns:x='urn:x' xmlns:unused='urn:u'><b x:k='1'><x:c/></b></a>", doc.toString())
    }

    @Test
    fun markup_can_be_added_as_a_string() {
        val doc = XmlDocument.parse("<svg><g/></svg>")
        val added = doc.root.elements[0].appendMarkup("<circle r='4'/> and <!-- a note -->")
        assertEquals(3, added.size)
        assertEquals("<svg><g><circle r='4'/> and <!-- a note --></g></svg>", doc.toString())
        assertEquals("4", doc.root.descendants().first { it.name == "circle" }["r"])
    }

    @Test
    fun an_element_can_be_renamed() {
        val doc = XmlDocument.parse("<a><b x='1'>t</b><c/></a>")
        doc.root.elements[0].name = "x:d"
        doc.root.elements[1].name = "e"
        assertEquals("<a><x:d x='1'>t</x:d><e/></a>", doc.toString())
        assertFailsWith<IllegalArgumentException> { doc.root.name = "1a" }
    }

    @Test
    fun elements_are_found_by_id() {
        val doc = XmlDocument.parse("<a><b id='x'/><c xml:id='y'/></a>")
        assertEquals("b", doc.byId("x")?.name)
        assertEquals("c", doc.byId("y")?.name)
        assertNull(doc.byId("z"))
        assertEquals(listOf("a", "b", "c"), doc.elements().map { it.name }.toList())
    }

    @Test
    fun deep_markup_needs_no_deep_stack() {
        val n = 100_000
        val xml = "<a>".repeat(n) + "x" + "</a>".repeat(n)
        val doc = lossless(xml)
        assertEquals("x", doc.root.text)
        assertEquals(n, doc.elements().count())
        assertEquals(xml, doc.root.copy().markup)
    }

    @Test
    fun many_unclosed_and_stray_tags_read_in_linear_time() {
        lossless("<r>" + "<b>".repeat(50_000) + "</i>".repeat(50_000) + "</r>")
    }

    @Test
    fun the_encoding_of_the_declaration_follows_the_bytes() {
        fun utf16(s: String) = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + ByteArray(s.length * 2) { (s[it / 2].code ushr (8 * (it % 2))).toByte() }
        val doc = XmlDocument.parse(utf16("<?xml version='1.0' encoding='UTF-16'?><a>\u65E5</a>"))
        assertEquals("<?xml version='1.0' encoding='UTF-8'?><a>\u65E5</a>", doc.toByteArray().decodeToString())
        val plain = "<?xml version='1.0' encoding='utf-8'?><a>\u65E5</a>".encodeToByteArray()
        assertContentEquals(plain, XmlDocument.parse(plain).toByteArray())
        val marked = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + plain
        assertContentEquals(marked, XmlDocument.parse(marked).toByteArray())
    }

    @Test
    fun a_self_closing_tag_with_white_space_in_it_is_still_one() {
        val doc = lossless("<a><b / ><c/></a>")
        assertEquals(listOf("b", "c"), doc.root.elements.map { it.name })
        doc.root.elements[0].text = "x"
        assertTrue(doc.toString().startsWith("<a><b>x</b><c/>"), doc.toString())
    }

    private fun raw(s: String) = ByteArray(s.length) { s[it].code.toByte() }

    @Test
    fun a_document_in_a_single_byte_encoding_becomes_utf_8_and_says_so() {
        val declared = XmlDocument.parse(raw("\n<?xml version='1.0' encoding='windows-1251'?><a>\u00C6</a>"))
        assertEquals("\n<?xml version='1.0' encoding='UTF-8'?><a>\u0416</a>", declared.toByteArray().decodeToString())
        val meta = XmlDocument.parse(raw("<html><head><meta charset='iso-8859-1'/><meta http-equiv='content-type' content='text/html;charset=iso-8859-1'/></head><p>\u00E9</p></html>"))
        assertEquals("<html><head><meta charset='utf-8'/><meta http-equiv='content-type' content='text/html;charset=utf-8'/></head><p>\u00E9</p></html>", meta.toByteArray().decodeToString())
        // A document of nobody knows which encoding, but all in ASCII, is UTF-8 as well.
        assertContentEquals("<a>x</a>".encodeToByteArray(), XmlDocument.parse("<a>x</a>".encodeToByteArray()).toByteArray())
    }

    @Test
    fun a_document_whose_encoding_nobody_knows_keeps_its_bytes() {
        val head = "<?xml version='1.0' encoding='Shift_JIS'?>"
        val doc = XmlDocument.parse(raw("$head<a><!--\u0095\u005C--><b c='\u0093\u00FA'>\u0096\u007B</b><d/></a>"))
        doc.root.child("d")!!["e"] = "\u65E5"
        doc.root.child("d")!!.text = "Caf\u00E9 \uD83D\uDE00"
        doc.root.appendMarkup("<f><![CDATA[1 \u00E9]]></f>")
        assertContentEquals(
            raw("$head<a><!--\u0095\u005C--><b c='\u0093\u00FA'>\u0096\u007B</b><d e=\"&#x65E5;\">Caf&#xE9; &#x1F600;</d><f><![CDATA[1 ]]>&#xE9;<![CDATA[]]></f></a>"),
            doc.toByteArray(),
        )
        doc.root.append(XmlRaw.comment("\u00E9"))
        assertFailsWith<KiteFormatException> { doc.toByteArray() }
    }

    @Test
    fun one_bad_byte_does_not_change_how_the_rest_of_a_document_reads() {
        val bytes = "<a b=\"\u65E5\">Caf\u00E9 ".encodeToByteArray() + raw("\u00E9</a>")
        val doc = XmlDocument.parse(bytes)
        assertEquals("\u65E5", doc.root["b"])
        assertEquals("Caf\u00E9 \u00E9", doc.root.text)
        assertEquals("<a b=\"\u65E5\">Caf\u00E9 \u00E9</a>", doc.toString())
        assertContentEquals(bytes, doc.toByteArray())
        // In a document of its own, a copy is text like any other.
        val other = XmlDocument.parse("<r/>".encodeToByteArray())
        other.root.append(doc.root.copy())
        assertEquals("<r><a b=\"\u65E5\">Caf\u00E9 \u00E9</a></r>", other.toByteArray().decodeToString())
    }

    @Test
    fun very_many_less_than_signs_in_text_read_in_linear_time() {
        val start = TimeSource.Monotonic.markNow()
        lossless("<r>" + "a < b ".repeat(200_000) + "</r>")
        lossless("<r>" + "x <5 ".repeat(200_000) + "</r>")
        assertTrue(start.elapsedNow().inWholeSeconds < 30, "took ${start.elapsedNow()}")
    }

    @Test
    fun a_node_takes_the_place_of_another() {
        val document = XmlDocument.parse("<a><b/>x<c>y</c></a>")
        val b = document.root.elements.first()
        val d = XmlElement("d")
        b.replaceWith(d)
        d.append(b)
        assertEquals("<a><d><b/></d>x<c>y</c></a>", document.toString())
        assertFailsWith<IllegalArgumentException> { d.replaceWith(b) }
        assertFailsWith<IllegalArgumentException> { b.replaceWith(d) }
        assertFailsWith<IllegalArgumentException> { XmlElement("e").replaceWith(XmlElement("f")) }
        assertEquals("<a><d><b/></d>x<c>y</c></a>", document.toString())
    }
}
