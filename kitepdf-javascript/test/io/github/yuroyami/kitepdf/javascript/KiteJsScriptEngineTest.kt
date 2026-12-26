package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.core.script.KiteScriptException
import kotlin.test.Test
import kotlinx.coroutines.test.TestResult
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KiteJsScriptEngineTest {

    @Test
    fun a_script_result_comes_back_as_text(): TestResult = scriptTest {
        KiteJsScriptEngine().use { js ->
            assertEquals("5", js.evaluate("2 + 3"))
            assertEquals("a,b", js.evaluate("['a', 'b'].join()"))
            assertNull(js.evaluate("undefined"))
        }
    }

    @Test
    fun a_dotted_host_function_is_callable_from_a_script(): TestResult = scriptTest {
        KiteJsScriptEngine().use { js ->
            var got: List<Any?>? = null
            js.defineFunction("app.alert") { args -> got = args; 1 }
            js.defineValue("app.viewerType", "KitePDF")
            assertEquals("1", js.evaluate("app.alert('hi')"))
            assertEquals(listOf<Any?>("hi"), got)
            assertEquals("KitePDF", js.evaluate("app.viewerType"))
        }
    }

    @Test
    fun a_script_that_never_returns_is_stopped(): TestResult = scriptTest {
        KiteJsScriptEngine(instructionBudget = 100_000).use { js ->
            assertFailsWith<KiteScriptException> { js.evaluate("while (true) {}", "loop") }
            assertEquals("3", js.evaluate("1 + 2"), "the engine still works after the stop")
        }
    }

    @Test
    fun a_thrown_error_and_a_syntax_error_become_script_exceptions(): TestResult = scriptTest {
        KiteJsScriptEngine().use { js ->
            val thrown = assertFailsWith<KiteScriptException> { js.evaluate("throw new Error('boom')", "t") }
            assertTrue("boom" in (thrown.message ?: ""), "the message carries the script's own text: ${thrown.message}")
            assertFailsWith<KiteScriptException> { js.evaluate("var = ;", "s") }
        }
    }

    /** The place of an error, which in a minified script only the column gives (#1459). */
    @Test
    fun an_error_has_the_column_where_the_script_threw(): TestResult = scriptTest {
        KiteJsScriptEngine().use { js ->
            val before = "var a = 1; ".repeat(50)
            val thrown = assertFailsWith<KiteScriptException> { js.evaluate("\n${before}throw new Error('boom')", "t.js") }.error
            assertEquals(listOf<Any?>("t.js", 2), listOf(thrown?.fileName, thrown?.lineNumber))
            // The place is where the error was made: inside "throw new Error('boom')".
            assertTrue((thrown?.columnNumber ?: 0) in before.length + 1..before.length + 23, "${thrown?.columnNumber}")
            val syntax = assertFailsWith<KiteScriptException> { js.evaluate(before + "var = ;", "s.js") }.error
            assertTrue((syntax?.columnNumber ?: 0) in before.length + 1..before.length + 7, "${syntax?.columnNumber}")
            assertEquals(0, assertFailsWith<KiteScriptException> { js.evaluate("throw 'text'", "v.js") }.error?.columnNumber)
        }
    }

    /**
     * An engine keeps the large scripts it ran last compiled, and frees the memory of one it drops at
     * once, not when a GC of the host finds it (#1461). All of them together do not fit in the engine.
     */
    @Test
    fun a_thousand_large_scripts_run_in_a_small_engine(): TestResult = scriptTest {
        KiteJsScriptEngine(memoryLimitBytes = 24L shl 20).use { js ->
            val work = "x += 1; ".repeat(8192)
            repeat(1000) { run ->
                assertEquals("${8192 + run}", js.evaluate("(function () { var x = $run; $work return x })()", "s$run"), "script ${run + 1}")
            }
        }
    }

    @Test
    fun a_large_script_that_calls_for_more_than_the_engine_keeps_runs_to_its_end(): TestResult = scriptTest {
        KiteJsScriptEngine().use { js ->
            val work = "x += 1; ".repeat(4096)
            js.defineFunction("more") { repeat(20) { js.evaluate("(function () { var x = $it; $work return x })()", "s$it") }; "back" }
            repeat(2) { assertEquals("back 4096", js.evaluate("(function () { var x = 0, b = more(); $work return b + ' ' + x })()", "outer")) }
        }
    }

    @Test
    fun a_script_that_recurses_without_end_gets_a_range_error(): TestResult = scriptTest {
        KiteJsScriptEngine().use { js ->
            val thrown = assertFailsWith<KiteScriptException> { js.evaluate("(function f() { return f() + 1; })()", "r") }
            assertTrue("RangeError" in (thrown.message ?: ""), "${thrown.message}")
            assertEquals("3", js.evaluate("1 + 2"), "the engine still works after the overflow")
        }
    }

    @Test
    fun a_runner_thread_takes_a_deep_recursion_as_well(): TestResult = scriptTest {
        val book = ScriptBooks.buttonPage(script = "var d = 0; function g() { d++; g(); } try { g(); } catch (e) { console.log(e.name + ' ' + d); }")
        val console = ArrayList<String>()
        EpubScriptRunner(book, onConsole = { _, message -> console += message }).use { scripts ->
            scripts.chapterOpened(0)
            val depth = console.single { it.startsWith("RangeError ") }.substringAfter(' ').toInt()
            // An own thread lets a script use 8 MiB, about 8,400 calls; the web caps it at about 800.
            val floor = if (startScriptThread().let { thread -> thread.isOwnThread.also { thread.close() } }) 5_000 else 700
            assertTrue(depth > floor, "a script recursed only $depth calls deep")
        }
    }

    @Test
    fun a_large_script_runs_the_same_in_each_engine_that_runs_it(): TestResult = scriptTest {
        // Large enough that engines after the first load the first one's bytecode (#555).
        val source = buildString {
            append("var runs = (typeof runs === 'undefined' ? 0 : runs) + 1;\n")
            repeat(1200) { append("function f$it(a) { return a + $it; }\n") }
            append("function fail() { throw new Error('from the large script'); }\n")
            append("f1199(1) + ':' + runs")
        }
        assertTrue(source.length > 32 * 1024)
        repeat(3) {
            KiteJsScriptEngine().use { js ->
                assertEquals("1200:1", js.evaluate(source, "large.js"), "each engine starts from nothing")
                assertEquals("1200:2", js.evaluate(source, "large.js"))
                val failure = assertFailsWith<KiteScriptException> { js.evaluate("fail()", "call") }
                assertTrue("from the large script" in failure.message.orEmpty(), failure.message)
            }
        }
        // A large script that does not parse fails in every engine, and caches nothing.
        repeat(2) {
            KiteJsScriptEngine().use { js -> assertFailsWith<KiteScriptException> { js.evaluate("$source (", "broken.js") } }
        }
    }

    @Test
    fun a_script_larger_than_the_whole_cache_is_not_kept_for_the_process() {
        // The source counts two bytes a character, so this one alone is past the ceiling (#896).
        val huge = "x".repeat((KiteJsScriptEngine.MAX_CACHED_BYTES / 2 + 1).toInt())
        val small = "y".repeat(40 * 1024)
        KiteJsScriptEngine.Bytecodes.keep(small, "small.js", ByteArray(16))
        val before = KiteJsScriptEngine.Bytecodes.size
        KiteJsScriptEngine.Bytecodes.keep(huge, "huge.js", ByteArray(16))
        assertEquals(before, KiteJsScriptEngine.Bytecodes.size, "the huge entry is neither kept nor evicts the others")
        assertTrue(KiteJsScriptEngine.Bytecodes.find(huge, "huge.js") == null)
        assertTrue(KiteJsScriptEngine.Bytecodes.find(small, "small.js") != null)
    }
}
