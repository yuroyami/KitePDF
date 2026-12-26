package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlinx.coroutines.test.TestResult

/** The scripts of a book go on over another layout of it (#1271). */
class ReflowedBookTest {

    private val markup = "<p style=\"font-size:1em\">One line.</p><p><button id=\"b\" style=\"display:block; font-size:1em\">Go</button></p>"
    private val script = """
        var count = 0;
        addEventListener('resize', function (e) { log('resize ' + e.isTrusted + ' ' + (e.view === window)); });
        $('#b').addEventListener('click', function () {
          var r = this.getBoundingClientRect(); count++;
          log([innerWidth, innerHeight, outerWidth, screen.width, getComputedStyle(this).fontSize, Math.round(r.width), Math.round(r.top)].join(' '));
          log('count ' + count);
        });
        log('ready');
    """.trimIndent()

    @Test
    fun a_new_layout_is_measured_and_the_state_stays(): TestResult = scriptTest {
        val book = scripted(markup, script)
        val larger = book.withSettings(book.settings.copy(fontSize = 24.0, pageWidth = 500.0, pageHeight = 700.0))
        val fresh = logOf(scripted(markup, script).let { it.withSettings(larger.settings) }) { it.clickButton() }
        val log = logOf(book) { scripts ->
            scripts.clickButton()
            scripts.attach(larger)
            assertSame(larger, scripts.document)
            scripts.clickButton()
            // The same document again, and one of another book, change nothing.
            scripts.attach(larger)
            scripts.attach(scripted(markup, script))
            assertSame(larger, scripts.document)
        }
        assertEquals(listOf("ready", "count 1", "resize true true", "count 2"), log.filter { !it[0].isDigit() })
        val measured = log.filter { it[0].isDigit() }
        assertNotEquals(measured[0], measured[1])
        assertEquals(fresh.filter { it[0].isDigit() }, measured.drop(1))
    }

    @Test
    fun another_font_size_alone_fires_no_resize(): TestResult = scriptTest {
        val book = scripted(markup, script)
        val log = logOf(book) { scripts ->
            scripts.attach(book.withFontSize(book.settings.fontSize * 2))
            scripts.clickButton()
        }
        assertEquals(listOf("ready", "count 1"), log.filter { !it[0].isDigit() })
    }

    /** Taps the button of the first page that the runner's document shows it on. */
    private suspend fun EpubScriptRunner.clickButton() {
        val page = document.page(KiteLocation(0, 0))
        val quad = page.textContent().search("Go").first().quads.first()
        tap(page, (quad.left + quad.right) / 2, (quad.bottom + quad.top) / 2)
    }
}
