package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** `innerText` and `outerText` of a book's elements, which follow what the page shows (HTML, 3.2.7; #1258). */
class InnerTextTest {

    @Test
    fun the_text_is_the_text_that_the_page_shows(): TestResult = scriptTest {
        val cases = listOf(
            "<p>Two<br/>lines</p>" to "Two|lines",
            "a <b style=\"display: none\">hidden</b> b" to "a b",
            "<i style=\"visibility: hidden\">no <u style=\"visibility: visible\">yes</u></i>" to "yes",
            "<p>one</p><p>two</p>" to "one||two",
            "<div>one</div><div>two</div>three" to "one|two|three",
            "  a \n  b <i> c</i>  " to "a b c",
            "<pre>a\n  b</pre>" to "a|  b",
            "<table><tr><td>1</td><td>2</td></tr><tr><td>3</td><td>4</td></tr></table>" to "1\\t2|3\\t4",
            "<span style=\"text-transform: uppercase\">loud</span> quiet" to "LOUD quiet",
            "x<textarea>typed</textarea>y" to "xy",
            "<ruby>漢<rp>(</rp><rt>kan</rt><rp>)</rp></ruby>" to "漢kan",
        )
        for (html in listOf(true, false)) for ((markup, expected) in cases) {
            val script = "log($('#box').innerText.replace(/\\n/g, '|').replace(/\\t/g, '\\\\t'));"
            assertEquals(listOf(expected), logOf(scripted("<div id=\"box\">$markup</div>", script, html)), "$markup, html $html")
        }
    }

    @Test
    fun an_element_that_does_not_show_gives_all_its_text(): TestResult = scriptTest {
        val script = "log($('#box').innerText); var d = document.createElement('div'); d.innerHTML = 'a<br>b'; log(d.innerText); log(d.outerText);"
        assertEquals(listOf("a b", "ab", "ab"), logOf(scripted("<div id=\"box\" style=\"display: none\">a <i>b</i></div>", script)))
    }

    @Test
    fun a_line_break_that_a_script_sets_is_a_br(): TestResult = scriptTest {
        val script = """
            var d = document.createElement('div');
            ['a\nb', 'a\r\nb', 'a\rb', '\na\n\n', '<i>', '', null].forEach(function (t) { d.innerText = t; log(d.innerHTML + ' ' + d.childNodes.length); });
            log($('#p').innerText = 'x\ny'); log($('#p').innerText === 'x\ny');
        """.trimIndent()
        assertEquals(
            listOf("a<br>b 3", "a<br>b 3", "a<br>b 3", "<br>a<br><br> 4", "&lt;i&gt; 1", " 0", " 0", "x\ny", "true"),
            logOf(scripted("<p id=\"p\">old</p>", script)),
        )
    }

    /** The text that replaces an element joins the text around it. */
    @Test
    fun outer_text_joins_the_text_around_it(): TestResult = scriptTest {
        val script = """
            var p = $('#p'); $('#b').outerText = 'B\nC'; log(p.innerHTML + ' ' + p.childNodes.length);
            p.innerHTML = 'a<b>x</b>c'; p.children[0].outerText = ''; log(p.innerHTML + ' ' + p.childNodes.length);
            try { document.createElement('i').outerText = 'x'; } catch (e) { log(e.name); }
        """.trimIndent()
        assertEquals(listOf("aB<br>Cc 3", "ac 1", "NoModificationAllowedError"), logOf(scripted("<p id=\"p\">a<b id=\"b\">x</b>c</p>", script)))
    }
}
