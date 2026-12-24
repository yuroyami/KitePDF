package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.PdfDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The box methods of a field act on the widget that their first parameter names (#1247). */
class CheckThisBoxTest {

    private val on = "[0, 1, 2].map(function (i) { return getField('choice').isBoxChecked(i) }).join()"

    @Test
    fun a_radio_button_is_chosen_by_its_index(): TestResult = scriptTest {
        PdfScriptRunner(PdfDocument.open(buttonsPdf(listOf("A", "B", "C")))).use { runner ->
            runner.js("getField('choice').checkThisBox(2, true)")
            assertEquals("C", runner.formState.value("choice"))
            assertEquals("false,false,true", runner.js(on))
            runner.js("getField('choice').value = 'B'")
            assertEquals("false,true,false", runner.js(on))
            for (index in listOf(3, -1)) runner.js("getField('choice').checkThisBox($index, true)")
            assertEquals("B", runner.formState.value("choice"), "an index out of range changes nothing")
            assertEquals("false", runner.js("getField('choice').isBoxChecked(7)"))
            assertEquals(emptyList(), runner.failures.map { it.message })
        }
    }

    @Test
    fun a_check_box_with_two_widgets_turns_on_and_off(): TestResult = scriptTest {
        PdfScriptRunner(PdfDocument.open(buttonsPdf(listOf("One", "Two"), flags = 0, value = "Two"))).use { runner ->
            assertEquals("false,true,false", runner.js(on))
            assertEquals("false,true,false", runner.js(on.replace("isBoxChecked", "isDefaultChecked")))
            runner.js("getField('choice').checkThisBox(0, false)")
            assertEquals("Two", runner.formState.value("choice"), "box 0 is off already")
            runner.js("getField('choice').checkThisBox(1, false)")
            assertEquals("Off", runner.formState.value("choice"))
            runner.js("getField('choice').checkThisBox(0)")
            assertEquals("One", runner.formState.value("choice"), "on unless the second parameter says otherwise")
            assertEquals("true,false,false", runner.js(on))
        }
    }
}
