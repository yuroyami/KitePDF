package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The elements of a chapter as properties of the document and of the window (HTML, 3.1.7 and 7.2.2.3; #1263). */
class NamedAccessTest {

    private val markup = "<form name=\"quiz\"><input name=\"q1\"/></form><div id=\"box\"></div><div id=\"taken\"></div><div id=\"fn\"></div>" +
        "<p id=\"twice\">a</p><p id=\"twice\">b</p><div id=\"addEventListener\"></div><div id=\"lex\"></div>"

    @Test
    fun a_form_and_an_id_are_names_and_a_declared_global_wins(): TestResult = scriptTest {
        val script = """
            var taken = 'mine'; function fn() { return 'fn'; } let lex = 'let';
            document.quiz.q1.value = 'a'; log(document.forms.quiz.q1.value + ' ' + (document.quiz === document.forms[0]) + ' ' + (quiz === document.quiz));
            box.title = 'red'; log(document.getElementById('box').title + ' ' + (window.box === box) + ' ' + ('box' in window));
            log(typeof missing + ' ' + window.missing + ' ' + document.missing);
            try { missing; } catch (e) { log(e.name); }
            log(taken + ' ' + fn() + ' ' + lex + ' ' + typeof addEventListener);
            log(twice.length + ' ' + twice[1].textContent + ' ' + (twice instanceof HTMLCollection));
            log(document.box);
            box = 5; log(box + ' ' + document.getElementById('box').title);
        """.trimIndent()
        for (html in listOf(true, false)) assertEquals(
            listOf("a true true", "red true true", "undefined undefined undefined", "ReferenceError", "mine fn let function", "2 b true", "undefined", "5 red"),
            logOf(scripted(markup, script, html)), "html $html",
        )
    }

    @Test
    fun the_names_follow_the_tree(): TestResult = scriptTest {
        val script = """
            var e = document.createElement('p'); e.id = 'later'; log(typeof later);
            document.body.appendChild(e); log(later === e);
            e.id = 'other'; log(typeof later + ' ' + (other === e));
            document.body.insertAdjacentHTML('beforeend', '<b id="parsed">x</b><img name="pic" id="picId">'); log(parsed.textContent + ' ' + (document.pic === document.picId) + ' ' + document.pic.tagName);
            parsed.remove(); log(typeof parsed);
            document.quiz.setAttribute('name', 'title'); log(document.title.tagName); document.title.remove(); log(document.title);
        """.trimIndent()
        assertEquals(listOf("undefined", "true", "undefined true", "x true IMG", "undefined", "FORM", "Scripted"), logOf(scripted(markup, script)))
    }

    /** The scope of an `on` attribute holds the document, whose names are not the ids of the window (HTML, 3.1.7). */
    @Test
    fun a_name_does_not_hide_a_global_from_a_handler(): TestResult = scriptTest {
        val markup = "<button id=\"go\" onclick=\"go()\">a</button><button id=\"add\" onclick=\"total++\">b</button><span id=\"total\">0</span>" +
            "<button id=\"btn\" onclick=\"btn.x = 1\">c</button><form name=\"count\"><input name=\"q\"/></form><button id=\"form\" onclick=\"log(count.q.name)\">d</button>" +
            "<button id=\"later\" onclick=\"count++\">e</button><img id=\"plain\"/><img id=\"named\" name=\"pic\"/>"
        val script = """
            var total = 5; function go() { log('went'); }
            $('#go').click(); $('#add').click(); log(total); $('#btn').click(); log($('#btn').x);
            log(['go', 'total', 'btn', 'plain', 'q', 'named', 'pic', 'count'].filter(function (n) { return n in document; }).join(' '));
            $('#form').click(); document.count.setAttribute('name', 'other'); window.count = 1; $('#later').click(); log(window.count + ' ' + other.q.name);
        """.trimIndent()
        for (html in listOf(true, false)) assertEquals(listOf("went", "6", "1", "named pic count", "q", "2 q"), logOf(scripted(markup, script, html)), "html $html")
    }

    /** A book with audio gives an id to each of its words. */
    @Test
    fun a_chapter_with_an_id_for_each_word_starts_its_scripts(): TestResult = scriptTest {
        for (words in listOf(50_000, 150_000)) {
            val markup = buildString { append("<div hidden=\"\">"); repeat(words) { append("<i id=\"w").append(it).append("\">w</i>") }; append("</div>") }
            val last = words - 1
            val script = "log(document.getElementById('w$last').id);" + if (words == 50_000) "log(w0.id + ' ' + w$last.id);" else ""
            assertEquals(listOf("w$last") + if (words == 50_000) listOf("w0 w$last") else emptyList(), logOf(scripted(markup, script)), "$words words")
        }
    }
}
