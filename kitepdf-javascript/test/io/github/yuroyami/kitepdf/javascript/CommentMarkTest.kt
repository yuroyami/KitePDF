package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The marks that hid a script from old browsers are comments of one line each (ECMAScript, Annex B.1.1; #1268). */
class CommentMarkTest {

    private val files = mapOf(
        "x.js" to "<!-- hide\nfunction go() { console.log('x ran'); }\ngo(); // -->",
        "y.js" to "function go2() { console.log('y ran'); } go2(); // -->",
        "z.js" to "<!--\nconsole.log('z ran');\n-->\n",
        "w.js" to "<!-- console.log('hidden');\nconsole.log('w ran');\n  --> console.log('hidden too');",
    )
    private val tags = files.keys.joinToString("") { "<script src=\"$it\"></script>" }

    @Test
    fun the_code_beside_the_marks_runs(): TestResult = scriptTest {
        for (html in listOf(true, false)) {
            assertEquals(listOf("x ran", "y ran", "z ran", "w ran"), logOf(ScriptBooks.chapter(tags, extraFiles = files, html = html)), "html $html")
        }
    }

    @Test
    fun an_inline_script_of_an_html_chapter_keeps_its_text(): TestResult = scriptTest {
        val body = "<script><!--\nvar a = 1 && 2, s = '&amp;';\nconsole.log('inline ' + a + ' ' + s);\n// --></script>" +
            "<script>console.log(document.scripts[0].text.indexOf('<!--'));</script>"
        assertEquals(listOf("inline 2 &amp;", "0"), logOf(ScriptBooks.chapter(body, html = true)))
    }

    @Test
    fun a_script_that_a_script_inserts_keeps_its_last_line(): TestResult = scriptTest {
        val script = "var s = document.createElement('script'); s.text = '<!--\\nconsole.log(1);\\nconsole.log(2); // -->'; document.body.appendChild(s);"
        assertEquals(listOf("1", "2"), logOf(ScriptBooks.chapter("<script>$script</script>", html = true)))
    }
}
