package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteScriptControl
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** The form controls of a book with scripts: what the page shows, and what the reader does to them (#1280, #1270). */
class BookControlTest {

    private fun textOf(book: EpubDocument): String =
        (0 until book.pageCountIn(0)).joinToString("\n") { book.page(KiteLocation(0, it)).textContent().plainText }.replace('\u00A0', ' ')

    /** Where the middle of each control is on its page, in points, as [ready] logs it. */
    private val places = HashMap<String, Pair<Double, Double>>()

    /** Logs the place of each control, once the chapter has loaded. */
    private val ready = """
        ;window.addEventListener('load', function () { document.querySelectorAll('input, select').forEach(function (e) {
          var r = e.getBoundingClientRect(); console.info(e.id + ' ' + (r.left + r.right) / 2 + ' ' + (r.top + r.bottom) / 2); }); });
    """.trimIndent()

    private suspend fun tap(scripts: EpubScriptRunner, id: String) {
        val (x, y) = assertNotNull(places[id])
        scripts.tap(scripts.document.page(KiteLocation(0, 0)), x * 0.75, y * 0.75)
    }

    /** Opens [book], runs [then], and answers what its script logged. */
    private suspend fun played(book: EpubDocument, then: suspend (EpubScriptRunner) -> Unit): List<String> {
        val log = ArrayList<String>()
        EpubScriptRunner(book, onConsole = { level, message ->
            if (level == "log") log += message
            else message.split(' ').let { (id, x, y) -> places[id] = x.toDouble() to y.toDouble() }
        }).use { scripts ->
            scripts.chapterOpened(0)
            then(scripts)
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
        return log
    }

    @Test
    fun the_page_shows_the_value_of_each_control(): TestResult = scriptTest {
        val markup = "<p><input value=\"typed\"/><input type=\"password\" value=\"abc\"/><input placeholder=\"hint\"/><input type=\"submit\"/>" +
            "<input type=\"hidden\" value=\"secret\"/><textarea>two\nlines</textarea><select id=\"s\"><option>one</option><option selected=\"\">two!</option></select></p>"
        for (html in listOf(true, false)) {
            val book = scripted(markup, "", html)
            logOf(book)
            val text = textOf(book)
            for (part in listOf("typed", "\u2022\u2022\u2022", "hint", "Submit", "lines", "two!")) assertTrue(part in text, "$part in $text")
            for (part in listOf("secret", "one", "abc")) assertTrue(part !in text, "$part not in $text")
        }
    }

    @Test
    fun a_select_without_a_choice_shows_no_text(): TestResult = scriptTest {
        val book = scripted("<p>[<select id=\"s\"><option>alpha</option><option>beta</option></select>]</p>", "setTimeout(function () { $('#s').value = 'zz'; }, 1);")
        logOf(book)
        val text = textOf(book)
        assertTrue("alpha" !in text && "beta" !in text && "[" in text, text)
    }

    private val events = "['beforeinput', 'input', 'change', 'focus', 'blur'].forEach(function (n) { document.addEventListener(n, function (e) { " +
        "if (e.target.id) log(n + ' ' + e.target.id + ' ' + e.target.value + (e.inputType ? ' ' + e.inputType + ' ' + e.data : '') + ' ' + e.isTrusted); }, true); });"

    @Test
    fun the_reader_types_into_a_field(): TestResult = scriptTest {
        val book = scripted("<p><label for=\"a\">Name</label> <input id=\"a\" maxlength=\"3\"/></p><p><input id=\"b\" readonly=\"\"/></p>", events + ready)
        val log = played(book) { scripts ->
            assertNull(scripts.focusedControl())
            tap(scripts, "a")
            val field = assertNotNull(scripts.focusedControl())
            assertEquals(listOf(KiteScriptControl.Kind.TextField, "", "text", 3, "Name", KiteLocation(0, 0)), listOf(field.kind, field.value, field.inputType, field.maxLength, field.label, field.location))
            assertTrue(field.rect.right - field.rect.left > 50 && field.rect.top - field.rect.bottom > 8, "${field.rect}")
            assertEquals("h", scripts.typeText(field.key, "h")?.value)
            assertEquals("hi", scripts.typeText(field.key, "hi")?.value)
            assertEquals("hi", scripts.typeText(field.key, "hiya")?.value, "past the limit")
            assertTrue("hi" in textOf(book))
            assertEquals("i", scripts.typeText(field.key, "i")?.value)
            assertNull(scripts.typeText("other", "x"))
            // The read-only field takes the focus and no keys.
            tap(scripts, "b")
            assertNull(scripts.focusedControl())
            scripts.blurControl(field.key)
        }
        assertEquals(
            listOf(
                "focus a  true", "beforeinput a  insertText h true", "input a h insertText h true", "beforeinput a h insertText i true", "input a hi insertText i true",
                "beforeinput a hi deleteContentBackward null true", "input a i deleteContentBackward null true", "change a i true", "blur a i true", "focus b  true",
            ),
            log,
        )
    }

    @Test
    fun a_script_can_refuse_a_key_and_change_the_text(): TestResult = scriptTest {
        val script = "$('#a').addEventListener('beforeinput', function (e) { if (e.data === 'x') e.preventDefault(); }); $('#a').oninput = function () { this.value = this.value.toUpperCase(); };"
        val book = scripted("<p><input id=\"a\"/></p>", script + ready)
        played(book) { scripts ->
            tap(scripts, "a")
            val key = assertNotNull(scripts.focusedControl()).key
            assertEquals("A", scripts.typeText(key, "a")?.value)
            assertEquals("A", scripts.typeText(key, "Ax")?.value)
            assertEquals("AB", scripts.typeText(key, "Ab")?.value)
            scripts.blurControl(key)
            assertNull(scripts.focusedControl())
        }
    }

    @Test
    fun the_reader_picks_an_option(): TestResult = scriptTest {
        val book = scripted("<p><select id=\"s\"><option>a</option><option disabled=\"\">b</option><option label=\"See\">c</option></select></p>", events + ready)
        val log = played(book) { scripts ->
            tap(scripts, "s")
            val list = assertNotNull(scripts.focusedControl())
            assertEquals(KiteScriptControl.Kind.Choice, list.kind)
            assertEquals(listOf("a true true", "b false false", "See false true"), list.options.map { "${it.label} ${it.isSelected} ${it.isEnabled}" })
            assertEquals("See", scripts.chooseOptions(list.key, listOf(2))?.value)
            scripts.chooseOptions(list.key, listOf(2))
            assertTrue("See" in textOf(book))
        }
        assertEquals(listOf("focus s a true", "input s c true", "change s c true"), log)
    }

    /** A tap in a frame takes the focus from a control of the chapter, which gets its change and its blur first (HTML, 6.6.4). */
    @Test
    fun a_tap_in_another_window_blurs_the_control(): TestResult = scriptTest {
        val frame = ScriptBooks.xhtml(
            head = "<style>body { margin: 0 } input { width: 200px; height: 60px }</style>",
            body = "<input id=\"f\"/><script>document.getElementById('f').onfocus = function () { console.log('focus f'); };</script>",
        )
        val markup = "<p><input id=\"a\"/></p><p><iframe src=\"f.xhtml\" width=\"200\" height=\"60\"></iframe></p>"
        val script = "['change', 'blur'].forEach(function (n) { $('#a').addEventListener(n, function () { log(n + ' ' + this.value); }); });"
        val book = scripted(markup, script + ready, files = mapOf("f.xhtml" to frame))
        val log = played(book) { scripts ->
            tap(scripts, "a")
            scripts.typeText(assertNotNull(scripts.focusedControl()).key, "hi")
            val page = book.page(KiteLocation(0, 0)) as EpubPage
            val rect = page.embeds.single().rect
            scripts.tap(page, rect.left + 20, rect.bottom + 15)
            assertEquals("", assertNotNull(scripts.focusedControl()).value)
        }
        assertEquals(listOf("change hi", "blur hi", "focus f"), log)
    }

    /** A timer of the chapter is due when its turn comes, however long it waits. */
    @Test
    fun a_test_waits_for_its_timers(): TestResult = scriptTest {
        assertEquals(listOf("late", "later"), logOf(scripted("", "setTimeout(function () { log('late'); setTimeout(function () { log('later'); }, 9000); }, 5000);")))
    }

    /** A control that the style places by itself is there, on the page and for a tap (CSS 2.1, 9.7). */
    @Test
    fun a_positioned_control_is_where_its_style_puts_it(): TestResult = scriptTest {
        val markup = "<style>body, p { margin: 0 } input, select { position: absolute; left: 30px; width: 120px; height: 24px } #a { top: 20px } #s { top: 60px }</style>" +
            "<p>Text</p><input id=\"a\"/><select id=\"s\"><option>one</option></select>"
        val script = "['#a', '#s'].forEach(function (s) { var r = $(s).getBoundingClientRect(), b = document.body.getBoundingClientRect(); log(Math.round(r.left - b.left) + ' ' + Math.round(r.top - b.top)); });$ready"
        val log = played(scripted(markup, script)) { scripts ->
            tap(scripts, "a")
            assertEquals(KiteScriptControl.Kind.TextField, scripts.focusedControl()?.kind)
        }
        assertEquals(listOf("30 20", "30 60"), log)
    }

    /** A tap in a frame of a chapter that has no script of its own, and one in a chapter without scripts, blur the control too (#1422). */
    @Test
    fun a_tap_where_no_script_runs_blurs_the_control(): TestResult = scriptTest {
        val frame = ScriptBooks.xhtml(
            head = "<style>body { margin: 0 } input { width: 200px; height: 60px }</style>",
            body = "<input id=\"f\"/><script>['change', 'blur'].forEach(function (n) { document.getElementById('f').addEventListener(n, function () { console.log(n + ' ' + this.value); }); });</script>",
        )
        val body = "<style>body, p { margin: 0 }</style><p><iframe src=\"f.xhtml\" width=\"200\" height=\"60\"></iframe></p><p>Text beside the frame</p>"
        for (other in listOf(false, true)) {
            val book = ScriptBooks.chapter(body, extraFiles = mapOf("f.xhtml" to frame, "plain.xhtml" to ScriptBooks.xhtml(body = "<p>A chapter without scripts</p>")))
            val log = played(book) { scripts ->
                val page = book.page(KiteLocation(0, 0)) as EpubPage
                val rect = page.embeds.single().rect
                scripts.tap(page, rect.left + 20, rect.bottom + 15)
                scripts.typeText(assertNotNull(scripts.focusedControl()).key, "hi")
                if (other) scripts.tap(book.page(KiteLocation(2, 0)) as EpubPage, 30.0, 150.0) else scripts.tap(page, rect.left + 20, rect.top + 15)
                assertNull(scripts.focusedControl(), "other chapter $other")
            }
            assertEquals(listOf("change hi", "blur hi"), log, "other chapter $other")
        }
    }

    /** A script that prevents the press keeps the focus where it is, and one that prevents the click does not (UI Events, 3.4.1; #1425). */
    @Test
    fun a_prevented_press_does_not_move_the_focus(): TestResult = scriptTest {
        for ((name, moves) in listOf("mousedown" to false, "click" to true)) {
            val script = "$('#b').addEventListener('$name', function (e) { e.preventDefault(); });$events$ready"
            val log = played(scripted("<p><input id=\"a\"/></p><p><input id=\"b\"/></p>", script)) { scripts ->
                tap(scripts, "a")
                val key = assertNotNull(scripts.focusedControl()).key
                tap(scripts, "b")
                assertEquals(moves, assertNotNull(scripts.focusedControl()).key != key, name)
            }
            assertEquals(listOf("focus a  true") + if (moves) listOf("blur a  true", "focus b  true") else emptyList(), log, name)
        }
    }

    /** Text of the reader that is no number is a bad input, with an empty value and the text still on the page (HTML, 4.10.5.1.12; #1426). */
    @Test
    fun text_that_is_no_number_is_a_bad_input(): TestResult = scriptTest {
        val script = "$('#n').oninput = function () { log([this.value, this.validity.badInput, this.validity.valid, this.matches(':invalid'), this.checkValidity(), this.validationMessage !== ''].join()); };"
        val book = scripted("<p><input id=\"n\" type=\"number\"/></p>", script + ready)
        val log = played(book) { scripts ->
            tap(scripts, "n")
            val key = assertNotNull(scripts.focusedControl()).key
            for (text in listOf("-", "-5", "12abc", "1e", "")) assertEquals(text, scripts.typeText(key, text)?.value)
            scripts.typeText(key, "12abc")
            assertTrue("12abc" in textOf(book))
        }
        val bad = ",true,false,true,false,true"
        assertEquals(listOf(bad, "-5,false,true,false,true,false", bad, bad, ",false,true,false,true,false", bad), log)
    }

    /** A field keeps its line however long its text is: the start of it, and the end while the reader types (#1423). */
    @Test
    fun a_long_value_stays_on_the_line_of_its_field(): TestResult = scriptTest {
        for (long in listOf("start" + "x".repeat(60) + "end", "start of a  long line of words that ends with the end")) {
            val book = scripted("<p><input id=\"a\" value=\"$long\"/></p><p><input id=\"b\"/></p>", "log($('#a').offsetHeight - $('#b').offsetHeight);$ready")
            fun line() = (book.page(KiteLocation(0, 0)) as EpubPage).textContent().blocks.flatMap { it.lines }.first { "start" in it.text }
            val log = played(book) { scripts ->
                val closed = line()
                tap(scripts, "a")
                val field = assertNotNull(scripts.focusedControl())
                val open = line()
                assertTrue(open.bounds.left < closed.bounds.left - 20, "the end shows: ${open.bounds} after ${closed.bounds}")
                assertTrue(open.bounds.right <= field.rect.right + 0.5 && closed.bounds.left >= field.rect.left - 0.5, "${open.bounds} in ${field.rect}")
                scripts.typeText(field.key, long + "more")
                assertTrue(line().bounds.right <= field.rect.right + 0.5)
                scripts.blurControl(field.key)
                assertEquals(closed.bounds.left, line().bounds.left, 0.01)
            }
            assertEquals(listOf("0"), log)
        }
    }

    /** A control is never cut in two by the end of a page (CSS Fragmentation 3, 4.1; #1424). */
    @Test
    fun a_control_stays_whole_at_the_end_of_a_page(): TestResult = scriptTest {
        val rows = (1..4).joinToString("\n") { "row $it" }
        for (display in listOf("inline-block", "block")) for (lines in 1..9) {
            val markup = "<style>textarea { display: $display }</style>" + (1..lines).joinToString("") { "<p>line $it</p>" } + "<textarea id=\"t\">$rows</textarea>"
            val book = scripted(markup, "log('ran');")
            logOf(book)
            val pages = (0 until book.pageCountIn(0)).filter { "row " in book.page(KiteLocation(0, it)).textContent().plainText }
            assertEquals(1, pages.size, "$display after $lines lines: pages $pages")
        }
    }
}
