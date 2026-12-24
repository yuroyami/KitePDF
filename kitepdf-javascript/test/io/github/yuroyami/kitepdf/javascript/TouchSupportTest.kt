package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** Whatever a script asks about touch, the answer is that there is none, since no touch event comes (#1277). */
class TouchSupportTest {

    @Test
    fun every_test_for_touch_answers_no(): TestResult = scriptTest {
        assertEquals(
            listOf("false false 0 undefined false false NotSupportedError"),
            logOf(
                scripted(
                    "<p>Text</p>",
                    """
                    var made;
                    try { document.createEvent('TouchEvent'); made = 'made'; } catch (e) { made = e.name; }
                    log(['ontouchstart' in window, 'ontouchstart' in document.documentElement, navigator.maxTouchPoints, typeof TouchEvent,
                      matchMedia('(pointer: coarse)').matches, navigator.epubReadingSystem.hasFeature('touch-events'), made].join(' '));
                    """,
                ),
            ),
        )
    }

    @Test
    fun a_script_that_tests_for_touch_first_hears_a_tap(): TestResult = scriptTest {
        val book = ScriptBooks.buttonPage(
            button = """<button id="go" type="button">Go</button>""",
            script = "var tap = 'ontouchstart' in window ? 'touchstart' : 'click'; document.getElementById('go').addEventListener(tap, function () { console.log('answer'); });",
        )
        assertEquals(listOf("answer"), logOf(book) { it.tap(book.page(KiteLocation(0, 0)), 52.5, 90.0) })
    }
}
