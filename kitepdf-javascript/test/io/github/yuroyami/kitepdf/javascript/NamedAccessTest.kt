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
}
