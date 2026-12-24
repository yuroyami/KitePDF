package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The content of a `template` element (HTML, 4.12.3; #1275). */
class TemplateContentTest {

    private val markup = "<template id=\"t\"><p class=\"in\">x</p><template><i>deep</i></template></template><div id=\"to\"></div>"

    @Test
    fun a_template_of_the_markup_is_stamped(): TestResult = scriptTest {
        val script = """
            var t = $('#t');
            log([t.content instanceof DocumentFragment, t.content === t.content, t.childNodes.length, t.content.children.length, t.content.firstChild.isConnected].join(' '));
            log(document.querySelector('.in') + ' ' + document.getElementsByTagName('p').length + ' ' + t.content.querySelector('.in').textContent);
            $('#to').appendChild(t.content.cloneNode(true)); $('#to').appendChild(t.content.cloneNode(true));
            log(document.querySelectorAll('#to > .in').length + ' ' + t.content.children.length + ' ' + $('#to template').content.firstChild.textContent);
            log(t.innerHTML === '<p class="in">x</p><template><i>deep</i></template>');
            log(t.outerHTML === '<template id="t">' + t.innerHTML + '</template>');
        """.trimIndent()
        for (html in listOf(true, false)) {
            val log = logOf(scripted(markup, script, html))
            assertEquals(listOf("true true 0 2 false", "null 0 x", "2 2 deep"), log.take(3), "html $html")
            if (html) assertEquals(listOf("true", "true"), log.drop(3))
        }
    }

    @Test
    fun a_template_that_a_script_makes_is_stamped(): TestResult = scriptTest {
        val script = """
            var t = document.createElement('template');
            t.innerHTML = '<li>a</li><li>b</li>';
            log([t.childNodes.length, t.content.children.length, t.cloneNode(true).content.children.length, t.cloneNode(false).content.childNodes.length].join(' '));
            $('#to').appendChild(t.content);
            log($('#to').children.length + ' ' + t.content.childNodes.length + ' [' + t.innerHTML + ']');
            t.content.appendChild(document.createElement('b')); log(t.innerHTML);
            try { t.content.appendChild(t); } catch (e) { log(e.name); }
            log(document.createElement('p').content);
        """.trimIndent()
        assertEquals(
            listOf("0 2 2 0", "2 0 []", "<b></b>", "HierarchyRequestError", "undefined"),
            logOf(scripted(markup, script)),
        )
    }

    /** The nodes of a template keep their wrappers while the document holds the template (#885). */
    @Test
    fun a_property_of_a_node_in_a_template_outlives_the_sweep(): TestResult = scriptTest {
        val script = """
            $('#t').content.firstChild.mark = 'kept';
            for (var i = 0; i < 5000; i++) document.createElement('i');
            log($('#t').content.firstChild.mark);
        """.trimIndent()
        assertEquals(listOf("kept"), logOf(scripted(markup, script)))
    }

    @Test
    fun a_script_in_a_template_runs_when_its_copy_is_inserted(): TestResult = scriptTest {
        val page = "<template id=\"s\"><script>console.log('ran');</script></template><div id=\"to\"></div>"
        assertEquals(listOf("before", "ran"), logOf(scripted(page, "log('before'); $('#to').appendChild($('#s').content.cloneNode(true));")))
    }

    /** A copy of a script that ran does not run, nor one of a script that `innerHTML` made, in a template or not (HTML, 4.12.1). */
    @Test
    fun a_copy_of_a_started_script_does_not_run(): TestResult = scriptTest {
        val page = "<div id=\"from\"><script>console.log('ran');</script></div><div id=\"to\"></div>"
        val script = """
            document.createElement('script');
            $('#to').appendChild($('#from').cloneNode(true));
            $('#to').innerHTML = '<template><script>console.log("parsed");<\/script></template>';
            $('#to').appendChild($('#to template').content.cloneNode(true));
            log('end');
        """.trimIndent()
        assertEquals(listOf("ran", "end"), logOf(scripted(page, script)))
    }
}
