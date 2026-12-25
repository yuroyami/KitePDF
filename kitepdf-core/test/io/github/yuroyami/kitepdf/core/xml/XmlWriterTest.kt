package io.github.yuroyami.kitepdf.core.xml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Markup written from start to end (#1373). */
class XmlWriterTest {

    @Test
    fun elements_nest_and_escape() {
        val xml = XmlWriter()
        xml.declaration()
        xml.element("a", "x" to "1 < \"2\"", "none" to null) {
            text("5 > 4 & so on")
            empty("b", "y" to "")
            element("c", "text", "z" to "3")
        }
        assertEquals(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<a x=\"1 &lt; &quot;2&quot;\">5 &gt; 4 &amp; so on<b y=\"\"/><c z=\"3\">text</c></a>",
            xml.toString(),
        )
    }

    @Test
    fun an_indent_never_changes_text() {
        val xml = XmlWriter(indent = "  ")
        xml.element("a") {
            comment("note")
            element("title", "one")
            element("p") { text("a "); element("b", "bold"); text(" word") }
            element("list") { empty("item"); empty("item") }
            element("nothing") {}
        }
        assertEquals(
            """
            <a>
              <!--note-->
              <title>one</title>
              <p>a <b>bold</b> word</p>
              <list>
                <item/>
                <item/>
              </list>
              <nothing/>
            </a>

            """.trimIndent(),
            xml.toString(),
        )
    }

    @Test
    fun what_would_break_the_markup_is_refused() {
        val xml = XmlWriter()
        assertFailsWith<IllegalArgumentException> { xml.start("a b") }
        assertFailsWith<IllegalArgumentException> { xml.start("a", "b=" to "c") }
        assertFailsWith<IllegalArgumentException> { xml.start("") }
        val open = XmlWriter().start("a").text("x")
        assertFailsWith<IllegalStateException> { open.attribute("late", "1") }
        assertFailsWith<IllegalStateException> { open.declaration() }
    }

    @Test
    fun raw_markup_and_a_buffer_of_the_caller() {
        val out = StringBuilder()
        val xml = XmlWriter(out)
        xml.element("a") { raw("<b/>") }
        assertEquals("<a><b/></a>", out.toString())
        assertEquals("<c>x</c>", XmlWriter().start("c").text("x").end().toString())
    }

    @Test
    fun names_follow_the_grammar_of_xml() {
        for (name in listOf("a", "_x", "a1", "dc:title", "xml:lang", "\u00E9t\u00E9", "\u65E5\u672C", "a-b.c")) assertTrue(XmlEscape.isName(name), name)
        for (name in listOf("", "1a", "-a", "a b", "a:b:c", ":a", "a:", "a>", "a=\"", "a\u00D7")) assertFalse(XmlEscape.isName(name), name)
    }
}
