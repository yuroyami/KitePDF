package io.github.yuroyami.kitepdf.core.xml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The examples of Canonical XML 1.0, section 3, of version 1.1 and of Exclusive XML Canonicalization, and the strict reading below them. */
class XmlCanonicalizerTest {

    private fun canonical(xml: String, form: XmlCanonicalForm = XmlCanonicalForm.Xml10, prefixes: Set<String> = emptySet()): String =
        XmlCanonicalizer.canonicalize(XmlInfoset.parse(xml.encodeToByteArray()), form, prefixes).decodeToString()

    /** The canonical form of the element [name] of [xml] with everything inside it. */
    private fun element(xml: String, name: String, form: XmlCanonicalForm = XmlCanonicalForm.Xml10, prefixes: Set<String> = emptySet()): String {
        val document = XmlInfoset.parse(xml.encodeToByteArray())
        return XmlCanonicalizer.canonicalizeElement(document, document.root.descendants().first { it.name == name }, form, prefixes).decodeToString()
    }

    @Test
    fun instructions_and_comments_around_the_root_stand_on_lines_of_their_own() {
        val xml = """<?xml version="1.0"?>

<?xml-stylesheet   href="doc.xsl"
   type="text/xsl"   ?>

<!DOCTYPE doc SYSTEM "doc.dtd">

<doc>Hello, world!<!-- Comment 1 --></doc>

<?pi-without-data     ?>

<!-- Comment 2 -->

<!-- Comment 3 -->"""
        assertEquals(
            """<?xml-stylesheet href="doc.xsl"
   type="text/xsl"   ?>
<doc>Hello, world!</doc>
<?pi-without-data?>""",
            canonical(xml),
        )
        assertEquals(
            """<?xml-stylesheet href="doc.xsl"
   type="text/xsl"   ?>
<doc>Hello, world!<!-- Comment 1 --></doc>
<?pi-without-data?>
<!-- Comment 2 -->
<!-- Comment 3 -->""",
            canonical(xml, XmlCanonicalForm.Xml10WithComments),
        )
    }

    @Test
    fun white_space_in_the_content_stays() {
        val xml = "<doc>\n   <clean>   </clean>\n   <dirty>   A   B   </dirty>\n   <mixed>\n      A\n      <clean>   </clean>\n      B\n" +
            "      <dirty>   A   B   </dirty>\n      C\n   </mixed>\n</doc>"
        assertEquals(xml, canonical(xml))
        assertEquals(xml, canonical(xml.replace("\n", "\r\n")))
    }

    @Test
    fun start_tags_sort_their_namespaces_and_attributes_and_take_defaults() {
        val xml = """<!DOCTYPE doc [<!ATTLIST e9 attr CDATA "default">]>
<doc>
   <e1   />
   <e2   ></e2>
   <e3   name = "elem3"   id="elem3"   />
   <e4   name="elem4"   id="elem4"   ></e4>
   <e5 a:attr="out" b:attr="sorted" attr2="all" attr="I'm"
      xmlns:b="http://www.ietf.org"
      xmlns:a="http://www.w3.org"
      xmlns="http://example.org"/>
   <e6 xmlns="" xmlns:a="http://www.w3.org">
      <e7 xmlns="http://www.ietf.org">
         <e8 xmlns="" xmlns:a="http://www.w3.org">
            <e9 xmlns="" xmlns:a="http://www.ietf.org"/>
         </e8>
      </e7>
   </e6>
</doc>"""
        assertEquals(
            """<doc>
   <e1></e1>
   <e2></e2>
   <e3 id="elem3" name="elem3"></e3>
   <e4 id="elem4" name="elem4"></e4>
   <e5 xmlns="http://example.org" xmlns:a="http://www.w3.org" xmlns:b="http://www.ietf.org" attr="I'm" attr2="all" b:attr="sorted" a:attr="out"></e5>
   <e6 xmlns:a="http://www.w3.org">
      <e7 xmlns="http://www.ietf.org">
         <e8 xmlns="">
            <e9 xmlns:a="http://www.ietf.org" attr="default"></e9>
         </e8>
      </e7>
   </e6>
</doc>""",
            canonical(xml),
        )
    }

    @Test
    fun references_and_attribute_values_are_normalized() {
        val xml = """<!DOCTYPE doc [
<!ATTLIST normId id ID #IMPLIED>
<!ATTLIST normNames attr NMTOKENS #IMPLIED>
]>
<doc>
   <text>First line&#x0d;&#10;Second line</text>
   <value>&#x32;</value>
   <compute><![CDATA[value>"0" && value<"10" ?"valid":"error"]]></compute>
   <compute expr='value>"0" &amp;&amp; value&lt;"10" ?"valid":"error"'>valid</compute>
   <norm attr=' &apos;   &#x20;&#13;&#xa;&#9;   &apos; '/>
   <normNames attr='   A   &#x20;&#13;&#xa;&#9;   B   '/>
   <normId id=' &apos;   &#x20;&#13;&#xa;&#9;   &apos; '/>
</doc>"""
        assertEquals(
            """<doc>
   <text>First line&#xD;
Second line</text>
   <value>2</value>
   <compute>value&gt;"0" &amp;&amp; value&lt;"10" ?"valid":"error"</compute>
   <compute expr="value>&quot;0&quot; &amp;&amp; value&lt;&quot;10&quot; ?&quot;valid&quot;:&quot;error&quot;">valid</compute>
   <norm attr=" '    &#xD;&#xA;&#x9;   ' "></norm>
   <normNames attr="A &#xD;&#xA;&#x9; B"></normNames>
   <normId id="' &#xD;&#xA;&#x9; '"></normId>
</doc>""",
            canonical(xml),
        )
    }

    @Test
    fun entities_inside_the_document_are_replaced_and_others_refused() {
        val dtd = """<!DOCTYPE doc [
<!ATTLIST doc attrExtEnt ENTITY #IMPLIED>
<!ENTITY ent1 "Hello">
<!ENTITY ent2 SYSTEM "world.txt">
<!ENTITY tagged "<b>&ent1;</b>&#38;#60;">
<!ENTITY entExt SYSTEM "earth.gif" NDATA gif>
<!NOTATION gif SYSTEM "viewgif.exe">
]>
"""
        assertEquals("<doc attrExtEnt=\"entExt\">\n   Hello, <b>Hello</b>&lt;!\n</doc>", canonical("$dtd<doc attrExtEnt=\"entExt\">\n   &ent1;, &tagged;!\n</doc>\n\n"))
        val outside = assertFailsWith<XmlInfosetException> { canonical("$dtd<doc>&ent2;</doc>") }
        assertTrue(outside.unsupported, "nothing is fetched")
    }

    @Test
    fun the_output_is_utf_8() {
        val latin = """<?xml version="1.0" encoding="ISO-8859-1"?><doc>&#169;${'\u00E9'}</doc>"""
        val bytes = ByteArray(latin.length) { latin[it].code.toByte() }
        assertEquals("<doc>\u00A9\u00E9</doc>", XmlCanonicalizer.canonicalize(XmlInfoset.parse(bytes), XmlCanonicalForm.Xml10).decodeToString())
    }

    @Test
    fun an_element_takes_the_namespaces_and_xml_attributes_around_it() {
        val xml = """<!DOCTYPE doc [
<!ATTLIST e2 xml:space (default|preserve) 'preserve'>
<!ATTLIST e3 id ID #IMPLIED>
]>
<doc xmlns="http://www.ietf.org" xmlns:w3c="http://www.w3.org" xml:base="something/else">
   <e1>
      <e2 xmlns="" xml:id="abc" xml:base="bar/">
         <e3 id="E3" xml:base="foo"/>
      </e2>
   </e1>
</doc>"""
        assertEquals("""<e3 xmlns:w3c="http://www.w3.org" id="E3" xml:base="foo" xml:id="abc" xml:space="preserve"></e3>""", element(xml, "e3"))
        assertEquals(
            """<e3 xmlns:w3c="http://www.w3.org" id="E3" xml:base="something/bar/foo" xml:space="preserve"></e3>""",
            element(xml, "e3", XmlCanonicalForm.Xml11),
        )
        assertEquals("""<e3 id="E3" xml:base="foo"></e3>""", element(xml, "e3", XmlCanonicalForm.Exclusive))
    }

    @Test
    fun xml_base_values_join_as_version_1_1_says() {
        fun join(vararg values: String) = values.reduceRight { base, reference -> XmlCanonicalizer.joinUriReferences(base, reference) }
        assertEquals("../../x", join("..", "..", "x"))
        assertEquals("something/bar/foo", join("something/else", "bar/", "foo"))
        assertEquals("http://a.example/b/d?q", join("http://a.example/b/c", "./d?q#part"))
        assertEquals("http://b.example/", join("http://a.example/b/c", "http://b.example/"))
        assertEquals("/d", join("/a/b/c", "../../../d"))
        assertEquals("a/b/", join("a//b/c", "."))
    }

    @Test
    fun the_exclusive_form_declares_only_what_it_uses() {
        // Exclusive XML Canonicalization 1.0, 2.2.
        val xml = """<n0:local xmlns:n0="foo:bar" xmlns:n3="ftp://example.org">
  <n1:elem2 xmlns:n1="http://example.net" xml:lang="en">
    <n3:stuff xmlns:n3="ftp://example.org"/>
  </n1:elem2>
</n0:local>"""
        assertEquals(
            """<n1:elem2 xmlns:n1="http://example.net" xml:lang="en">
    <n3:stuff xmlns:n3="ftp://example.org"></n3:stuff>
  </n1:elem2>""",
            element(xml, "elem2", XmlCanonicalForm.Exclusive),
        )
        assertEquals(
            """<n1:elem2 xmlns:n0="foo:bar" xmlns:n1="http://example.net" xmlns:n3="ftp://example.org" xml:lang="en">
    <n3:stuff></n3:stuff>
  </n1:elem2>""",
            element(xml, "elem2"),
        )
        assertEquals(
            """<n1:elem2 xmlns:n0="foo:bar" xmlns:n1="http://example.net" xml:lang="en">
    <n3:stuff xmlns:n3="ftp://example.org"></n3:stuff>
  </n1:elem2>""",
            element(xml, "elem2", XmlCanonicalForm.Exclusive, setOf("n0")),
        )
    }

    @Test
    fun the_exclusive_form_undeclares_the_default_namespace() {
        val xml = """<a xmlns="urn:a"><b xmlns=""><c xmlns="urn:a"/></b><p:d xmlns:p="urn:p"><e/></p:d></a>"""
        assertEquals(
            """<a xmlns="urn:a"><b xmlns=""><c xmlns="urn:a"></c></b><p:d xmlns:p="urn:p"><e></e></p:d></a>""",
            canonical(xml, XmlCanonicalForm.Exclusive),
        )
        assertEquals("""<p:d xmlns:p="urn:p"><e xmlns="urn:a"></e></p:d>""", element(xml, "d", XmlCanonicalForm.Exclusive))
        assertEquals("""<p:d xmlns="urn:a" xmlns:p="urn:p"><e></e></p:d>""", element(xml, "d", XmlCanonicalForm.Exclusive, setOf("#default")))
    }

    @Test
    fun names_past_the_basic_plane_sort_after_the_others() {
        // U+10000 is written with surrogates, which UTF-16 puts before U+FFFD.
        assertTrue(XmlCanonicalizer.compareCodePoints("\uD800\uDC00", "\uFFFD") > 0)
        assertTrue(XmlCanonicalizer.compareCodePoints("a", "ab") < 0)
    }

    @Test
    fun an_enveloped_element_can_be_left_out() {
        val document = XmlInfoset.parse("<a>x<s><t/></s>y</a>")
        val without = document.root.elements.single()
        assertEquals("<a>xy</a>", XmlCanonicalizer.canonicalize(document, XmlCanonicalForm.Xml10, without = without).decodeToString())
    }

    @Test
    fun broken_markup_is_refused() {
        val broken = listOf(
            "", "<a>", "<a></b>", "<a/><b/>", "<a/>x", "<a b='1' b='2'/>", "<p:a/>", "<a xmlns:p='u:1' xmlns:q='u:1' p:x='' q:x=''/>",
            "<a>&nope;</a>", "<a>&#0;</a>", "<a>&#xD800;</a>", "<a>]]></a>", "<a b='<'/>", "<a><!-- -- --></a>", "<a b=1/>", "<a b='1'c='2'/>",
            "<a xmlns:p=''/>", "<a xmlns:xml='urn:x'/>", "<a>\u0001</a>", "<!DOCTYPE a [<!ENTITY e '<b>'>]><a>&e;</b></a>",
            "<!DOCTYPE a [<!ENTITY e '&e;'>]><a>&e;</a>", "<a><?xml version='1.0'?></a>", "<!DOCTYPE a [<!ENTITY e '</a><a>'>]><a>&e;</a>",
        )
        for (xml in broken) {
            val e = assertFailsWith<XmlInfosetException>(xml) { XmlInfoset.parse(xml.encodeToByteArray()) }
            assertFalse(e.unsupported, "$xml: ${e.message}")
        }
        assertFailsWith<XmlInfosetException> { XmlInfoset.parse(byteArrayOf('<'.code.toByte(), 'a'.code.toByte(), '>'.code.toByte(), 0xFF.toByte())) }
    }

    @Test
    fun a_small_file_cannot_grow_without_end() {
        val bomb = buildString {
            append("<!DOCTYPE a [<!ENTITY e0 'xxxxxxxxxx'>")
            for (i in 1..12) append("<!ENTITY e$i '").append("&e${i - 1};".repeat(10)).append("'>")
            append("]><a>&e12;</a>")
        }
        assertTrue(assertFailsWith<XmlInfosetException> { XmlInfoset.parse(bomb) }.unsupported)
        // The exclusive form repeats a namespace on each element that uses it.
        val wide = "<r xmlns:p='urn:" + "x".repeat(2000) + "'>" + "<p:b/>".repeat(2000) + "</r>"
        assertTrue(assertFailsWith<XmlInfosetException> {
            XmlCanonicalizer.canonicalize(XmlInfoset.parse(wide), XmlCanonicalForm.Exclusive, limit = 1_000_000)
        }.unsupported)
    }

    @Test
    fun deep_nesting_reads_and_writes() {
        val deep = "<a>".repeat(100_000) + "</a>".repeat(100_000)
        assertEquals(deep, canonical(deep))
    }

    @Test
    fun a_namespace_that_is_no_absolute_uri_has_no_canonical_form() {
        assertFailsWith<XmlInfosetException> { canonical("<a xmlns='relative'/>") }
    }
}
