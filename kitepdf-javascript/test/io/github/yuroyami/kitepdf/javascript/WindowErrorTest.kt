package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** An error that no script catches reaches the window (HTML, 8.1.4.3; #1281). */
class WindowErrorTest {

    private val listen = """
        window.onerror = function (message, file, line, column, error) {
          console.log('onerror ' + message + ' ' + file.substring(origin.length) + ' ' + line + ' ' + (column > 0) + ' ' + (error && error.message));
          return true;
        };
    """.trimIndent()

    @Test
    fun an_error_reaches_the_handler_from_each_place(): TestResult = scriptTest {
        val files = mapOf(
            "listen.js" to listen,
            "top.js" to "var a = 1;\n\nthrow new Error('t0');",
            "syntax.js" to "var a = 1;\nvar = 3;",
            "later.js" to """
                setTimeout(function () { throw new Error('t1'); }, 0);
                document.addEventListener('zz', function () {
                  null.x;
                });
                document.dispatchEvent(new Event('zz'));
                reportError(new Error('r1'));
            """.trimIndent(),
        )
        for (html in listOf(true, false)) {
            val failures = ArrayList<String>()
            val log = logOf(ScriptBooks.chapter(files.keys.joinToString("") { "<script src=\"$it\"></script>" }, extraFiles = files, html = html), failures)
            assertEquals(
                listOf(
                    "onerror Uncaught Error: t0 /OEBPS/top.js 3 true t0",
                    "onerror Uncaught SyntaxError: variable name expected /OEBPS/syntax.js 2 true variable name expected",
                    "onerror Uncaught TypeError: cannot read property 'x' of null /OEBPS/later.js 3 true cannot read property 'x' of null",
                    "onerror Uncaught Error: r1 /OEBPS/later.js 6 true r1",
                    "onerror Uncaught Error: t1 /OEBPS/later.js 1 true t1",
                ),
                log, "html $html",
            )
            assertEquals(5, failures.size, "$failures")
        }
    }

    @Test
    fun a_listener_gets_the_event_and_the_thrown_value(): TestResult = scriptTest {
        val failures = ArrayList<String>()
        val script = """
            var own = { own: true };
            addEventListener('error', function (e) {
              log([e instanceof ErrorEvent, e.message, e.lineno, e.error === own, e.cancelable, e.defaultPrevented, e.isTrusted].join(' '));
              e.preventDefault();
            });
            var s = document.createElement('script'); s.text = '\nthrow new Error("inserted");'; document.body.appendChild(s);
            throw own;
        """.trimIndent()
        assertEquals(
            listOf("true Uncaught Error: inserted 2 false true false true", "true Uncaught [object Object] 0 true true false true"),
            logOf(scripted("<p>Text</p>", script), failures),
        )
        assertEquals(2, failures.size, "$failures")
    }

    @Test
    fun an_error_in_the_handler_does_not_call_it_again(): TestResult = scriptTest {
        val failures = ArrayList<String>()
        val log = logOf(scripted("<p>Text</p>", "onerror = function (m) { log(m); throw new Error('again'); };\nsetTimeout(function () { throw new Error('two'); }, 0);\nthrow new Error('one');"), failures)
        assertEquals(listOf("Uncaught Error: one", "Uncaught Error: two"), log)
        assertEquals(4, failures.size, "$failures")
    }

    @Test
    fun a_script_that_the_budget_stops_reaches_no_handler(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val book = scripted("<p>Text</p>", "onerror = function (m) { log(m); };\nwhile (true) {}")
        EpubScriptRunner(book, policy = EpubScriptPolicy(budgetMillis = 200), onConsole = { _, m -> console += m }).use { scripts ->
            scripts.chapterOpened(0)
            assertEquals(emptyList(), console)
            assertTrue(scripts.failures.isNotEmpty())
        }
    }

    /** In a minified script the line says nothing, and the column says where (#1459). */
    @Test
    fun the_column_is_where_a_long_line_threw(): TestResult = scriptTest {
        val before = "var a = 1;".repeat(100)
        val files = mapOf(
            "listen.js" to "onerror = function (m, f, line, column) { console.log(line + ':' + column); };\naddEventListener('error', function (e) { console.log(e.lineno + ':' + e.colno); });",
            "thrown.js" to before + "null.x;" + before,
            "syntax.js" to before + "var = 3;" + before,
        )
        val failures = ArrayList<String>()
        val log = logOf(ScriptBooks.chapter(files.keys.joinToString("") { "<script src=\"$it\"></script>" }, extraFiles = files), failures)
        val places = log.map { it.substringBefore(':') to it.substringAfter(':').toInt() }
        assertEquals(4, places.size, "$log")
        for ((line, column) in places) {
            assertEquals("1", line)
            assertTrue(column in 1001..1008, "$log")
        }
    }
}
