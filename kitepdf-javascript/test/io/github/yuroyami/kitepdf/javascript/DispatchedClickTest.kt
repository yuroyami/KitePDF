package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** A MouseEvent named click runs the activation behavior of its target, also when a script dispatches it (DOM Standard, 2.9; #1274). */
class DispatchedClickTest {

    private suspend fun run(markup: String, script: String): List<String> =
        logOf(scripted(markup, "function click(el, init) { return el.dispatchEvent(new MouseEvent('click', init || { bubbles: true, cancelable: true })); }\n$script"))

    @Test
    fun a_check_box_changes_before_the_listeners_run(): TestResult = scriptTest {
        assertEquals(
            listOf("click true", "change", "true true", "click false", "false true"),
            run(
                "<input type='checkbox' id='c'/>",
                """
                var c = $('#c');
                c.addEventListener('click', function (e) { log('click ' + c.checked); if (!c.checked) e.preventDefault(); });
                c.addEventListener('change', function () { log('change'); });
                log(click(c) + ' ' + c.checked);
                log(click(c) + ' ' + c.checked);
                """,
            ),
        )
    }

    @Test
    fun a_summary_a_label_and_a_submit_button_act(): TestResult = scriptTest {
        assertEquals(
            listOf("true", "true", "submit"),
            run(
                "<details id='d'><summary><b id='s'>More</b></summary>Text</details><label id='l'>Yes <input type='checkbox' id='c'/></label>" +
                    "<form id='f'><button id='go'>Go</button></form>",
                """
                click($('#s')); log($('#d').open);
                click($('#l')); log($('#c').checked);
                $('#f').addEventListener('submit', function (e) { log('submit'); e.preventDefault(); });
                click($('#go'));
                """,
            ),
        )
    }

    @Test
    fun other_events_activate_nothing(): TestResult = scriptTest {
        assertEquals(
            listOf("false", "false", "false", "disabled heard", "false"),
            run(
                "<input type='checkbox' id='c'/><details id='d'><summary><b id='s'>More</b></summary>Text</details><input type='checkbox' id='off' disabled='disabled'/>",
                """
                var c = $('#c'), off = $('#off');
                c.dispatchEvent(new Event('click', { bubbles: true })); log(c.checked);
                c.dispatchEvent(new MouseEvent('mouseup', { bubbles: true })); log(c.checked);
                // A click that does not bubble activates its target alone, and this one lands inside the summary.
                click($('#s'), {}); log($('#d').open);
                off.addEventListener('click', function () { log('disabled heard'); });
                click(off); log(off.checked);
                """,
            ),
        )
    }
}
