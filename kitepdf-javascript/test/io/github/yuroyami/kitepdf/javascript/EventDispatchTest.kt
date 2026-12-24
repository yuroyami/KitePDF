package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The two loops of an event's dispatch, over the capture listeners and then the others (DOM Standard, 2.9; #1246). */
class EventDispatchTest {

    private suspend fun run(script: String): List<String> = logOf(scripted("<div id='a'><p id='b'>Text</p></div>", "var a = \$('#a'), b = \$('#b');\n$script"))

    @Test
    fun capture_listeners_of_the_target_run_before_the_others(): TestResult = scriptTest {
        assertEquals(
            listOf("a capture 1", "b capture 2", "b capture too 2", "b bubble 2", "a bubble 3"),
            run(
                """
                function on(el, name, capture) { el.addEventListener('zz', function (e) { log(name + ' ' + e.eventPhase); }, capture); }
                on(b, 'b bubble', false); on(b, 'b capture', true); on(a, 'a bubble', false); on(a, 'a capture', true); on(b, 'b capture too', true);
                b.dispatchEvent(new Event('zz', { bubbles: true }));
                """,
            ),
        )
    }

    @Test
    fun a_capture_listener_of_the_target_stops_the_others(): TestResult = scriptTest {
        assertEquals(
            listOf("capture", "capture too"),
            run(
                """
                b.addEventListener('zz', function () { log('bubble'); });
                b.addEventListener('zz', function (e) { log('capture'); e.stopPropagation(); }, true);
                b.addEventListener('zz', function () { log('capture too'); }, true);
                b.dispatchEvent(new Event('zz'));
                """,
            ),
        )
    }

    @Test
    fun a_passive_listener_cannot_prevent_the_default(): TestResult = scriptTest {
        assertEquals(
            listOf("passive true false", "returnValue true false", "active false true"),
            run(
                """
                function send(name, fn, options) {
                  b.addEventListener(name, fn, options);
                  var e = new Event(name, { cancelable: true }), answer = b.dispatchEvent(e);
                  log(name + ' ' + answer + ' ' + e.defaultPrevented);
                }
                send('passive', function (e) { e.preventDefault(); }, { passive: true });
                send('returnValue', function (e) { e.returnValue = false; }, { passive: true });
                b.addEventListener('active', function () {}, { passive: true });
                send('active', function (e) { e.preventDefault(); }, { passive: false });
                """,
            ),
        )
    }

    @Test
    fun the_path_is_empty_once_the_dispatch_ended(): TestResult = scriptTest {
        assertEquals(
            listOf("0", "6 true true", "0"),
            run(
                """
                var e = new Event('zz');
                log(e.composedPath().length);
                b.addEventListener('zz', function (e) { var p = e.composedPath(); log(p.length + ' ' + (p[0] === b) + ' ' + (p[5] === window)); });
                b.dispatchEvent(e);
                log(e.composedPath().length);
                """,
            ),
        )
    }
}
