package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The constraint validation of a book's form controls (HTML, 4.10.21; #1255), and the choice of a select (#1270). */
class ConstraintValidationTest {

    /** What is wrong with the value of a control, by the names of its `ValidityState`. */
    private val bad = """
        function bad(el) {
          return ['valueMissing', 'typeMismatch', 'patternMismatch', 'tooLong', 'tooShort', 'rangeUnderflow', 'rangeOverflow', 'stepMismatch', 'badInput', 'customError']
            .filter(function (n) { return el.validity[n]; }).join('+') + (el.validity.valid ? 'valid' : '') + ' ' + el.checkValidity() + ' ' + el.matches(':invalid');
        }
    """.trimIndent()

    private suspend fun check(vararg cases: Pair<String, String>) {
        val markup = cases.withIndex().joinToString("") { (i, c) -> "<form id=\"f$i\">${c.first}</form>" }
        val script = bad + "\n" + cases.indices.joinToString("\n") { "log(bad($('#f$it').elements[0])); " }
        for (html in listOf(true, false)) assertEquals(
            cases.joinToString("\n") { "${it.first} => ${it.second}" },
            logOf(scripted(markup, script, html)).let { log -> cases.zip(log).joinToString("\n") { (c, answer) -> "${c.first} => $answer" } },
        )
    }

    @Test
    fun each_constraint_follows_the_value_and_the_attributes(): TestResult = scriptTest {
        check(
            "<input required=\"\"/>" to "valueMissing false true",
            "<input required=\"\" value=\"x\"/>" to "valid true false",
            "<input required=\"\" disabled=\"\"/>" to "valueMissing true false",
            "<input type=\"checkbox\" required=\"\"/>" to "valueMissing false true",
            "<select required=\"\"><option value=\"\">Pick</option><option>a</option></select>" to "valueMissing false true",
            "<textarea required=\"\"></textarea>" to "valueMissing false true",
            "<input pattern=\"[a-c]+\" value=\"abc\"/>" to "valid true false",
            "<input pattern=\"[a-c]+\" value=\"abcd\"/>" to "patternMismatch false true",
            "<input pattern=\"a|b\" value=\"ab\"/>" to "patternMismatch false true",
            "<input pattern=\"[\" value=\"x\"/>" to "valid true false",
            "<input type=\"number\" min=\"2\" max=\"5\" value=\"1\"/>" to "rangeUnderflow false true",
            "<input type=\"number\" min=\"2\" max=\"5\" value=\"6\"/>" to "rangeOverflow false true",
            "<input type=\"number\" step=\"0.1\" value=\"0.3\"/>" to "valid true false",
            "<input type=\"number\" min=\"0\" value=\"1.5\"/>" to "stepMismatch false true",
            "<input type=\"number\" step=\"any\" value=\"1.5\"/>" to "valid true false",
            "<input type=\"date\" min=\"2026-02-28\" value=\"2026-02-27\"/>" to "rangeUnderflow false true",
            "<input type=\"time\" min=\"22:00\" max=\"02:00\" value=\"23:30\"/>" to "valid true false",
            "<input type=\"week\" value=\"2026-W01\"/>" to "valid true false",
            "<input type=\"email\" value=\"a@b.org\"/>" to "valid true false",
            "<input type=\"email\" value=\"a at b\"/>" to "typeMismatch false true",
            "<input type=\"email\" multiple=\"\" value=\"a@b.org, c@d.org\"/>" to "valid true false",
            "<input type=\"url\" value=\"page.html\"/>" to "typeMismatch false true",
            // A value that no reader typed is not too long, as in a browser.
            "<input maxlength=\"2\" value=\"long\"/>" to "valid true false",
            "<button type=\"button\">b</button>" to "valid true false",
        )
    }

    @Test
    fun a_custom_message_makes_a_control_invalid(): TestResult = scriptTest {
        val script = bad + """
            var i = $('#i');
            log(i.willValidate + ' [' + i.validationMessage + ']');
            i.setCustomValidity('Wrong'); log(bad(i) + ' ' + i.validationMessage); log($('form').checkValidity());
            i.setCustomValidity(''); log(bad(i) + ' [' + i.validationMessage + ']');
            i.required = true; log(i.validationMessage.length > 0);
        """.trimIndent()
        assertEquals(
            listOf("true []", "customError false true Wrong", "false", "valid true false []", "true"),
            logOf(scripted("<form><input id=\"i\"/></form>", script)),
        )
    }

    @Test
    fun a_form_checks_each_control(): TestResult = scriptTest {
        val markup = "<form id=\"f\"><input id=\"a\" required=\"\"/><input id=\"b\" value=\"ok\"/><input id=\"c\" type=\"number\" max=\"3\" value=\"9\"/></form>"
        val script = """
            var f = $('#f'), heard = [];
            f.addEventListener('invalid', function (e) { heard.push(e.target.id + e.bubbles + e.cancelable); }, true);
            log(f.checkValidity() + ' ' + heard + ' ' + document.activeElement.tagName); heard = [];
            log(f.reportValidity() + ' ' + document.activeElement.id);
            f.addEventListener('submit', function () { log('submit'); });
            f.requestSubmit(); log('not sent');
            $('#a').value = 'x'; $('#c').value = '3'; log(f.checkValidity()); f.requestSubmit();
            $('#a').value = ''; f.noValidate = true; f.requestSubmit();
        """.trimIndent()
        assertEquals(listOf("false afalsetrue,cfalsetrue BODY", "false a", "not sent", "true", "submit", "submit"), logOf(scripted(markup, script)))
    }

    @Test
    fun a_value_that_no_option_has_clears_the_choice(): TestResult = scriptTest {
        val script = """
            var s = $('#s');
            function show() { log(s.selectedIndex + ' [' + s.value + '] ' + s.selectedOptions.length + ' ' + s.querySelectorAll(':checked').length); }
            show(); s.value = 'zz'; show(); s.value = 'b'; show(); s.selectedIndex = -1; show();
            s.options[1].selected = true; show(); s.options[1].selected = false; show();
            s.value = ''; s.add(new Option('c')); show();
        """.trimIndent()
        assertEquals(
            listOf("0 [a] 1 1", "-1 [] 0 0", "1 [b] 1 1", "-1 [] 0 0", "1 [b] 1 1", "0 [a] 1 1", "0 [a] 1 1"),
            logOf(scripted("<select id=\"s\"><option>a</option><option>b</option></select>", script)),
        )
    }
}
