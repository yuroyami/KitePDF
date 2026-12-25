package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** Where a range of text is on the page (CSSOM View, 8; #1262), and what ranges and records cost. */
class RangeRectsTest {

    /**
     * The rectangle of `word` as a range of the text [before]`word after` in an element of [open], against
     * that of a span around the same word in a copy of the element.
     */
    private suspend fun check(what: String, css: String, before: String, open: String = "p") {
        val close = open.substringBefore(' ')
        val markup = "<style>.t { margin: 0 } $css</style><$open class=\"t\" id=\"a\">${before}word after</$close>" +
            "<$open class=\"t\" id=\"b\">$before<span id=\"s\">word</span> after</$close>"
        val script = """
            var t = $('#a').lastChild, at = t.data.indexOf('word'), r = document.createRange();
            r.setStart(t, at); r.setEnd(t, at + 4);
            var x = r.getBoundingClientRect(), y = $('#s').getBoundingClientRect(), a = $('#a').getBoundingClientRect(), b = $('#b').getBoundingClientRect();
            log([x.left - a.left - y.left + b.left, x.top - a.top - y.top + b.top, x.width - y.width].map(function (d) { return Math.abs(d) < 0.05; }) + ' ' + (x.width > 5));
        """.trimIndent()
        assertEquals(listOf("true,true,true true"), logOf(scripted(markup, script)), what)
    }

    @Test
    fun a_range_is_where_its_words_are(): TestResult = scriptTest {
        check("plain", "", "Some text and a ")
        check("a soft hyphen and a zero-width space", "", "ex\u00ADtra\u00ADor\u00ADdi\u00ADnary zero\u200Bwidth\u200Bspace ")
        check("generated content", ".t::before { content: 'Generated: ' }", "Some text and a ")
        check("a letter that becomes two", ".t { text-transform: uppercase }", "gro\u00DF stra\u00DFe flei\u00DFig ")
        check("preserved white space", ".t { white-space: pre-line }", "Some   text\n  and a ")
        check("a child before it", "", "One <i>two</i> three ")
        check("a letter outside the first plane", "", "\uD835\uDC00\uD835\uDC01 two ")
    }

    /** The columns of a block come one after the other, and its lines in the order of the page. */
    @Test
    fun a_range_in_columns_is_in_its_column(): TestResult = scriptTest {
        val text = (1..60).joinToString(" ") { "w$it" }
        val markup = "<style>#a { margin: 0; column-count: 2 }</style><div id=\"a\">$text</div>"
        val script = """
            var t = $('#a').firstChild, a = $('#a').getBoundingClientRect();
            function at(w) { var i = t.data.indexOf(w), r = document.createRange(); r.setStart(t, i); r.setEnd(t, i + w.length); return r.getBoundingClientRect(); }
            var first = at('w1 '), last = at('w60');
            log(Math.abs(first.left - a.left) < 1 && Math.abs(first.top - a.top) < 5);
            log(last.left >= a.left + a.width / 2 && last.width > 5 && last.width < 60);
        """.trimIndent()
        assertEquals(listOf("true", "true"), logOf(scripted(markup, script), policy = patient))
    }

    /** A change of the tree looks at the ranges in what changed, and not at every one that a script made. */
    @Test
    fun ranges_that_a_script_dropped_do_not_slow_the_tree(): TestResult = scriptTest {
        val script = """
            for (var i = 0; i < 50000; i++) document.createRange();
            setTimeout(function () {
              var p = $('#p');
              for (var i = 0; i < 2000; i++) { var n = document.createTextNode('x'); p.appendChild(n); p.removeChild(n); }
              log(p.childNodes.length);
            }, 10);
        """.trimIndent()
        assertEquals(listOf("1"), logOf(scripted("<p id=\"p\">x</p>", script), policy = patient))
    }

    @Test
    fun places_move_with_their_tree(): TestResult = scriptTest {
        val markup = "<div id=\"d\"><p>one</p><p>two<b>bold</b></p><p>three</p></div>"
        val script = """
            var d = $('#d'), p = d.children, r = document.createRange(), s = document.createRange(), it = document.createNodeIterator(d);
            r.setStart(p[1].lastChild.firstChild, 2); r.setEnd(d, 3); s.setStart(d, 2); s.setEnd(p[2].firstChild, 3);
            while (it.nextNode() !== p[1].lastChild.firstChild);
            function show() { log([r, s].map(function (x) { return x.startContainer.nodeName + x.startOffset + '-' + x.endContainer.nodeName + x.endOffset; }) + ' ' + it.referenceNode.nodeName); }
            show(); p[1].remove(); show(); d.insertBefore(document.createElement('i'), p[0]); show();
            p[2].firstChild.splitText(2); show(); p[2].normalize(); show(); p[2].firstChild.deleteData(0, 2); show(); d.textContent = ''; show();
        """.trimIndent()
        assertEquals(
            listOf(
                "#text2-DIV3,DIV2-#text3 #text", "DIV1-DIV2,DIV1-#text3 #text", "DIV2-DIV3,DIV2-#text3 #text", "DIV2-DIV3,DIV2-#text1 #text",
                "DIV2-DIV3,DIV2-#text3 #text", "DIV2-DIV3,DIV2-#text1 #text", "DIV0-DIV0,DIV0-DIV0 DIV",
            ),
            logOf(scripted(markup, script), policy = patient),
        )
    }

    /** Many changes in one task make as many records, whose node lists come when a script reads them. */
    @Test
    fun an_observer_takes_twenty_thousand_changes(): TestResult = scriptTest {
        val script = """
            var p = $('#p'), kept;
            new MutationObserver(function (records, observer) {
              observer.disconnect();
              var n = 0;
              for (var i = 0; i < records.length; i++) n += records[i].addedNodes.length;
              log(records.length + ' ' + n + ' ' + (records[5].addedNodes === records[5].addedNodes) + ' ' + records[7].type + ' ' + (records[7].target === p));
              kept = records[9];
            }).observe(p, { childList: true });
            for (var i = 0; i < 20000; i++) p.appendChild(document.createTextNode('x'));
            setTimeout(function () { p.textContent = ''; log(kept.addedNodes[0].data + kept.previousSibling.data + kept.nextSibling); }, 10);
        """.trimIndent()
        assertEquals(listOf("20000 20000 true childList true", "xxnull"), logOf(scripted("<p id=\"p\">y</p>", script), policy = patient))
    }

    /** A range over a whole chapter looks for each element on the page that shows it. */
    @Test
    fun a_range_over_a_long_chapter_is_quick(): TestResult = scriptTest {
        val markup = "<div id=\"d\">" + "<p>x</p>".repeat(6000) + "</div>"
        val script = """
            document.body.offsetHeight;
            setTimeout(function () { var r = document.createRange(); r.selectNodeContents($('#d')); log(r.getClientRects().length); }, 10);
        """.trimIndent()
        assertEquals(listOf("6000"), logOf(scripted(markup, script), policy = patient))
    }
}
