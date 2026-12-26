package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** A promise that is rejected with no handler reaches the window and the failures (HTML, 8.1.4.7; #1267). */
class UnhandledRejectionTest {

    private val listen = "addEventListener('unhandledrejection', function (e) { log('told ' + e.reason.message); e.preventDefault(); });\n"

    /** What the chapter's [script] logs, its console and its failures, without the chapter's name. */
    private suspend fun run(script: String): Pair<List<String>, List<String>> {
        val failures = ArrayList<String>()
        val log = logOf(scripted("<p id=\"p\">Text</p>", script), failures)
        return log to failures.map { it.substringAfter(": ") }
    }

    @Test
    fun a_rejection_without_a_handler_is_listed_once(): TestResult = scriptTest {
        val (log, failures) = run("Promise.reject(new Error('r1'));\nlog('end');\n(async function () { null.x; })();")
        assertEquals(listOf("end", "error: Uncaught (in promise) Error: r1", "error: Uncaught (in promise) TypeError: cannot read property 'x' of null"), log)
        assertEquals(listOf("unhandled rejection: Error: r1", "unhandled rejection: TypeError: cannot read property 'x' of null"), failures)
    }

    /** The promise of an async function in the middle of a script, which nothing but the engine sees. */
    @Test
    fun a_promise_that_a_script_drops_is_listed_once(): TestResult = scriptTest {
        val script = "Promise.reject(new Error('r1'));\n(async function () { null.x; })();\nnew Promise(function () { throw 'r3'; });\nlog('end');"
        val x = "cannot read property 'x' of null"
        val (log, failures) = run(script)
        assertEquals(listOf("end", "error: Uncaught (in promise) Error: r1", "error: Uncaught (in promise) TypeError: $x", "error: Uncaught (in promise) r3"), log)
        assertEquals(listOf("unhandled rejection: Error: r1", "unhandled rejection: TypeError: $x", "unhandled rejection: r3"), failures)
        val event = "addEventListener('unhandledrejection', function (e) {\n" +
            "  e.preventDefault(); e.promise.catch(function (r) { log((r.message || r) + ' ' + (r === e.reason)); });\n});\n"
        val (told, listed) = run(event + script)
        assertEquals(setOf("end", "r1 true", "$x true", "r3 true"), told.toSet())
        assertEquals(4, told.size, "$told")
        assertEquals(3, listed.size, "$listed")
    }

    @Test
    fun a_dropped_promise_that_gets_a_handler_in_its_task_is_not_listed(): TestResult = scriptTest {
        val (log, failures) = run(
            """
            var p = (async function () { null.x; })(), q = new Promise(function (resolve, reject) { reject(1); });
            Promise.resolve().then(function () { p.catch(function (e) { log('caught ' + e.name); }); });
            (async function () { try { await q; } catch (e) { log('awaited ' + e); } })();
            """.trimIndent(),
        )
        assertEquals(setOf("caught TypeError", "awaited 1"), log.toSet())
        assertEquals(emptyList(), failures)
    }

    @Test
    fun a_handler_in_the_same_task_keeps_it_out(): TestResult = scriptTest {
        val (log, failures) = run(
            """
            var p = Promise.reject(new Error('r1'));
            p.catch(function (e) { log('caught ' + e.message); });
            var q = Promise.reject(new Error('r2'));
            Promise.resolve().then(function () { q.catch(function (e) { log('later ' + e.message); }); });
            (async function () { try { await Promise.reject(new Error('r3')); } catch (e) { log('awaited ' + e.message); } })();
            Promise.all([Promise.reject(new Error('r4'))]).catch(function (e) { log('all ' + e.message); });
            Promise.allSettled([Promise.reject(new Error('r5'))]).then(function (r) { log('settled ' + r[0].status); });
            Promise.reject(new Error('r6')).finally(function () {}).then(null, function (e) { log('finally ' + e.message); });
            """.trimIndent(),
        )
        assertEquals(setOf("caught r1", "later r2", "awaited r3", "all r4", "settled rejected", "finally r6"), log.toSet())
        assertEquals(6, log.size)
        assertEquals(emptyList(), failures)
    }

    @Test
    fun the_window_hears_of_it_and_can_keep_it_out_of_the_console(): TestResult = scriptTest {
        val (log, failures) = run(
            """
            var p = Promise.reject(new TypeError('r1'));
            onunhandledrejection = function (e) {
              log([e instanceof PromiseRejectionEvent, e.type, e.promise === p, e.reason.message, e.cancelable, e.isTrusted].join(' '));
              return false;
            };
            onrejectionhandled = function (e) { log(e.type + ' ' + (e.promise === p) + ' ' + e.reason.message + ' ' + e.cancelable); };
            setTimeout(function () { p.catch(function () { log('late'); }); }, 0);
            """.trimIndent(),
        )
        assertEquals(listOf("true unhandledrejection true r1 true true", "late", "rejectionhandled true r1 false"), log)
        assertEquals(listOf("unhandled rejection: TypeError: r1"), failures)
    }

    @Test
    fun the_promise_of_each_callback_is_watched(): TestResult = scriptTest {
        val (log, failures) = run(
            listen + """
            addEventListener('zz', async function () { throw new Error('listener'); });
            document.body.onclick = async function () { throw new Error('handler'); };
            dispatchEvent(new Event('zz'));
            document.body.dispatchEvent(new Event('click'));
            queueMicrotask(async function () { throw new Error('microtask'); });
            Promise.resolve().then(function () { throw new Error('then'); });
            Promise.all([Promise.reject(new Error('all'))]);
            setTimeout(async function () { await 1; throw new Error('timer'); }, 0);
            requestAnimationFrame(async function () { throw new Error('frame'); });
            """.trimIndent(),
        )
        val each = listOf("listener", "handler", "microtask", "then", "all", "timer", "frame")
        assertEquals(each.map { "told $it" }.toSet(), log.toSet())
        assertEquals(each.size, log.size, "$log")
        assertEquals(each.map { "unhandled rejection: Error: $it" }.toSet(), failures.toSet())
        assertEquals(each.size, failures.size, "$failures")
    }

    @Test
    fun a_rejection_in_the_handler_waits_for_its_own_task(): TestResult = scriptTest {
        val (log, failures) = run(
            "var n = 0;\naddEventListener('unhandledrejection', function (e) { e.preventDefault(); log(e.reason); if (++n < 3) Promise.reject(n); });\nPromise.reject(0);",
        )
        assertEquals(listOf("0", "1", "2"), log)
        assertEquals(3, failures.size)
    }

    @Test
    fun a_promise_looks_as_it_did(): TestResult = scriptTest {
        val (log, failures) = run(
            """
            class Own extends Promise {}
            var own = Own.resolve(1);
            var d = Object.getOwnPropertyDescriptor(Promise.prototype, 'then');
            log([Promise.resolve(1).constructor === Promise, (async function () {})() instanceof Promise, own.constructor === Own,
              own.then(function () {}) instanceof Own, Promise.resolve(own) === own, Promise.prototype.then.name, Promise.prototype.then.length,
              Promise.reject.name, Promise.all.length, d.enumerable, Object.keys(Promise.prototype).length].join(' '));
            var order = [];
            Promise.resolve().then(function () { order.push('a1'); }).then(function () { order.push('a2'); }).then(function () { order.push('a3'); });
            (async function () { await null; order.push('b1'); await null; order.push('b2'); await null; order.push('b3'); })();
            setTimeout(function () { log(order.join(' ')); }, 0);
            """.trimIndent(),
        )
        assertEquals(listOf("true true true true false then 2 reject 1 false 0", "a1 b1 a2 b2 a3 b3"), log)
        assertEquals(emptyList(), failures)
    }
}
