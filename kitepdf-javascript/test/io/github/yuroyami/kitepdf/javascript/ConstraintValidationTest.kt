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
            "<input required=\"\" disabled=\"\"/>" to "valid true false",
            "<input required=\"\" readonly=\"\"/>" to "valid true false",
            "<textarea required=\"\" disabled=\"\"></textarea>" to "valid true false",
            "<input type=\"checkbox\" required=\"\" disabled=\"\"/>" to "valueMissing true false",
            "<input pattern=\"a)(b\" value=\"x\"/>" to "valid true false",
            "<input type=\"email\" value=\"a@-b.org\"/>" to "typeMismatch false true",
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
            s.value = 'zz'; show(); s.replaceChildren(new Option('d'), new Option('e'), new Option('f')); show();
        """.trimIndent()
        assertEquals(
            listOf("0 [a] 1 1", "-1 [] 0 0", "1 [b] 1 1", "-1 [] 0 0", "1 [b] 1 1", "0 [a] 1 1", "0 [a] 1 1", "-1 [] 0 0", "0 [d] 1 1"),
            logOf(scripted("<select id=\"s\"><option>a</option><option>b</option></select>", script)),
        )
    }

    /** The host's matcher answers as the script's `RegExp` does, for the patterns that books have. */
    @Test
    fun a_pattern_matches_as_a_regular_expression_does(): TestResult = scriptTest {
        val script = """
            var patterns = ['[A-Z]{2}[0-9]{4}', '(a|b)*', '(?:(a)|b)*\\1c', '(a*)*b', '\\d{3}-?\\d{2,4}?', '.*\\S.*', '(?=.*\\d)(?=.*[a-z]).{4,}', '(?!ab).+', '(?<=a)b|ab',
              '.{2}(?<!a.)c?', '(?<x>.)\\k<x>', '(.)(.)\\2\\1', '[^\\s@]+@[^\\s@]+', '\\p{Lu}\\p{Ll}+', '[\\p{L}\\-]+', '\\w+\\b', '\\u{1F600}|\\ud83d\\ude01', '.', '[a-c&&b]', '[[a-c]&&[b-d]]',
              '[\\w--\\d]+', '[(]a', '[a-]', 'a{2}{3}', '*', 'a**', '\\-', '\\/', 'a/b', '{', 'x{,2}', '[b-a]', '\\1(a)', '(a', 'a|', '(|a)+', '^a${'$'}', 'a^b', '\\cA', '\\x41', '(?:a?){3}', '(a?)*?b',
              '(?<n>a)|(?<n>b)', '(?i:a)', '\\p{Script=Greek}+', '[^]', '[]', '\\0', '\\8', '(?<=(\\w){2})c|..c', '(?=(a+))a*b\\1', '(z)((a+)?(b+)?(c))*'];
            var values = ['AB1234', 'ab', 'aabb', 'abab', 'bc', 'aac', 'aaab', '123-45', '12345', ' x ', 'a1bcd', 'cd', 'b', 'bbc', 'abba', 'aa', 'a@b', 'Élan', 'Ab', 'a-b', '\u{1F600}', '\u{1F601}', 'c', 'x', '_y', '(a', '-', '/', 'a/b',
              'aaaaaa', 'a', '\x01', 'A', 'xyc', 'zaacbbbcac', 'aba', 'αβγ', '\u0000', 'á'];
            var i = document.createElement('input'), wrong = [];
            for (var p = 0; p < patterns.length; p++) {
              var re = null;
              ['v', 'u'].forEach(function (f) { if (re === null) try { new RegExp(patterns[p], f); re = new RegExp('^(?:' + patterns[p] + ')${'$'}', f); } catch (e) {} });
              i.setAttribute('pattern', patterns[p]);
              for (var k = 0; k < values.length; k++) {
                i.value = values[k];
                var off = re !== null && !re.test(values[k]);
                if (i.validity.patternMismatch !== off) wrong.push(patterns[p] + ' on ' + values[k] + ' is ' + !off);
              }
            }
            log(wrong.join('; '));
        """.trimIndent()
        assertEquals(listOf(""), logOf(scripted("<p>x</p>", script)))
    }

    /** The host's matcher gives up on a pattern that takes too much work, and the pattern then asks for nothing. */
    @Test
    fun a_pattern_that_takes_too_much_work_asks_for_nothing(): TestResult = scriptTest {
        val markup = "<style>input:invalid { color: red }</style><input id=\"a\" pattern=\"(.*a){20}b\"/><input id=\"b\" pattern=\"(a|b)*\"/><input id=\"c\" type=\"email\"/>"
        val script = """
            function many(s, n) { return new Array(n + 1).join(s); }
            $('#a').value = many('a', 50); $('#b').value = many('ab', 1000); $('#c').value = 'x@' + many('a.', 3000) + 'a';
            ['#a', '#b', '#c'].forEach(function (s) { log($(s).matches(':invalid') + ' ' + $(s).validity.valid); });
            $('#b').value += 'c'; log($('#b').matches(':invalid') + ' ' + $('#b').validity.valid);
        """.trimIndent()
        assertEquals(listOf("false true", "false true", "false true", "true false"), logOf(scripted(markup, script)))
    }

    /** A loop over the options of a long select reads each one's choice in the budget of one script. */
    @Test
    fun a_long_select_is_read_in_a_loop(): TestResult = scriptTest {
        val script = """
            var s = $('#s'), n = 0;
            for (var i = 0; i < 1000; i++) s.appendChild(new Option('o' + i, i));
            for (i = 0; i < s.options.length; i++) if (s.options[i].selected) n += i + 1;
            log(n); n = 0;
            for (i = 0; i < 1000; i += 10) { s.selectedIndex = i; n += s.options[i].selected ? 1 : 0; }
            log(n + ' ' + s.selectedIndex);
        """.trimIndent()
        assertEquals(listOf("1", "100 990"), logOf(scripted("<select id=\"s\"></select>", script), policy = patient))
    }

    /** A loop that checks each box of a form finds the boxes once, and the chosen options follow each choice. */
    @Test
    fun a_loop_over_the_controls_of_a_form_is_quick(): TestResult = scriptTest {
        val markup = "<form id=\"f\">" + (1..1500).joinToString("") { "<input type=\"checkbox\" name=\"c$it\"/>" } + "</form><select id=\"s\"><option>a</option><option>b</option></select>"
        val script = """
            var e = $('#f').elements, n = 0;
            for (var i = 0; i < e.length; i++) e[i].checked = true;
            for (i = 0; i < e.length; i++) if (e[i].checked) n++;
            log(n);
            var s = $('#s'), chosen = s.selectedOptions; log(chosen[0].text); s.value = 'b'; log(chosen[0].text); s.value = 'c'; log(chosen.length);
            var more = document.createElement('input'); $('#f').appendChild(more); log(e.length + ' ' + (e[1500] === more));
        """.trimIndent()
        assertEquals(listOf("1500", "a", "b", "0", "1501 true"), logOf(scripted(markup, script), policy = patient))
    }

    /** The value of a control is as long as a script makes it, and the page and its rules stay quick to work out. */
    @Test
    fun a_long_value_is_laid_out(): TestResult = scriptTest {
        val markup = "<style>input:invalid { color: red }</style><input id=\"n\" type=\"number\"/><input id=\"e\" type=\"email\" multiple=\"\" pattern=\"(a|b)*x\"/><p id=\"p\">x</p>"
        val script = """
            function many(s, n) { return new Array(n + 1).join(s); }
            $('#n').value = '0.' + many('1', 100000); $('#e').value = many('a@b,', 20000) + 'a@b'; $('#p').textContent = many('1', 100000);
            log($('#p').offsetHeight > 0); log($('#n').matches(':invalid') + ' ' + $('#e').matches(':invalid'));
        """.trimIndent()
        assertEquals(listOf("true", "true true"), logOf(scripted(markup, script), policy = patient))
    }

    /** A rule for the chosen option, for a radio button or for the default button asks one walk of the page, not one for each of them. */
    @Test
    fun rules_over_many_controls_are_quick(): TestResult = scriptTest {
        val markup = "<style>option:checked { color: red } input:invalid { color: red } button:default { color: red }</style><form>" + "<p>x</p>".repeat(3000) +
            (1..3000).joinToString("") { "<input type=\"radio\" required=\"\" name=\"r${it % 1000}\"/>" } + "<button>b</button>".repeat(2000) + "</form>" +
            "<select id=\"s\">" + "<option>a</option>".repeat(8000) + "</select>"
        val script = """
            function count(s) { return document.querySelectorAll(s).length; }
            log(count('input:invalid') + ' ' + count(':default') + ' ' + count('option:checked'));
            document.querySelector('input').checked = true; log(count('input:invalid')); $('#s').selectedIndex = 5; log($('option:checked') === $('#s').options[5]);
        """.trimIndent()
        assertEquals(listOf("3000 1 1", "2997", "true"), logOf(scripted(markup, script), policy = patient))
    }

    /** A step far smaller than the value leaves a range where it is. */
    @Test
    fun a_range_of_a_tiny_step_keeps_its_value(): TestResult = scriptTest {
        val script = "var r = $('#r'); log(r.value); r.step = 'any'; r.max = '1e+300'; r.step = '1'; log(r.value);"
        assertEquals(listOf("50", "5e+299"), logOf(scripted("<input id=\"r\" type=\"range\" step=\"1e-300\"/>", script)))
    }

    /** The elements of a form can nest deeper than the stack goes. */
    @Test
    fun a_deep_form_is_checked(): TestResult = scriptTest {
        val script = """
            var f = $('#f'), e = document.createElement('input'); e.required = true;
            for (var i = 0; i < 3000; i++) { var d = document.createElement('div'); d.appendChild(e); e = d; }
            f.appendChild(e); log(f.matches(':invalid')); f.remove();
        """.trimIndent()
        assertEquals(listOf("true"), logOf(scripted("<form id=\"f\"></form>", script), policy = patient))
    }
}
