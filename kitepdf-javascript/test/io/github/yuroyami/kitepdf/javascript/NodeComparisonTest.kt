package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The comparisons and the namespace lookups of `Node` (DOM Standard, 4.4; #1260). */
class NodeComparisonTest {

    @Test
    fun positions_are_the_bits_of_the_standard(): TestResult = scriptTest {
        val script = """
            function p(a, b) { return a.compareDocumentPosition(b); }
            var a = $('#p1'), b = $('#p2'), t = a.firstChild, lone = document.createElement('i'), other = document.createElement('i');
            log([p(a, b), p(b, a), p(a, a), p(document.body, a), p(a, document.body), p(a, t), p(t, b), p(document, t)].join(' '));
            var one = p(lone, other), two = p(other, lone);
            log([one & 1, one & 32, (one & 6) !== (two & 6), one === p(lone, other), Node.DOCUMENT_POSITION_FOLLOWING].join(' '));
            try { p(a, null); } catch (e) { log(e.name); }
        """.trimIndent()
        assertEquals(
            listOf("4 2 0 20 10 20 4 20", "1 32 true true 4", "TypeError"),
            logOf(scripted("<p id=\"p1\">one</p><p id=\"p2\">two</p>", script)),
        )
    }

    @Test
    fun equal_nodes_have_the_same_names_data_attributes_and_children(): TestResult = scriptTest {
        val script = """
            var p = document.querySelectorAll('p');
            log([p[0].isEqualNode(p[1]), p[0].isEqualNode(p[2]), p[0].isEqualNode(p[3]), p[0].isEqualNode(null), p[0].isEqualNode(p[0].cloneNode(true)), p[0].isEqualNode(p[0].cloneNode(false))].join(' '));
            log(document.createTextNode('a').isEqualNode(document.createTextNode('a')) + ' ' + document.createTextNode('a').isEqualNode(document.createComment('a')));
        """.trimIndent()
        assertEquals(
            listOf("true false false false true false", "true false"),
            logOf(scripted("<p class=\"a\" title=\"b\">x<b>y</b></p><p title=\"b\" class=\"a\">x<b>y</b></p><p class=\"a\" title=\"c\">x<b>y</b></p><p class=\"a\" title=\"b\">x<b>z</b></p>", script)),
        )
    }

    @Test
    fun a_namespace_is_found_from_its_prefix_and_back(): TestResult = scriptTest {
        val script = """
            var XHTML = 'http://www.w3.org/1999/xhtml', d = $('#d'), t = d.firstChild;
            log([d.lookupNamespaceURI('x'), t.lookupNamespaceURI('x'), d.lookupNamespaceURI(null) === XHTML, d.lookupNamespaceURI('none')].join(' '));
            log([d.lookupPrefix('urn:x'), d.lookupPrefix('urn:none'), d.isDefaultNamespace(XHTML), d.isDefaultNamespace(null), document.isDefaultNamespace(XHTML)].join(' '));
            var e = document.createElementNS('urn:a', 'q:e');
            log([e.lookupPrefix('urn:a'), e.lookupNamespaceURI('q'), e.lookupNamespaceURI(''), e.lookupNamespaceURI('xml')].join(' '));
        """.trimIndent()
        assertEquals(
            listOf("urn:x urn:x true ", "x  true false true", "q urn:a  http://www.w3.org/XML/1998/namespace"),
            logOf(scripted("<div id=\"d\" xmlns:x=\"urn:x\">text</div>", script, html = false)),
        )
    }
}
