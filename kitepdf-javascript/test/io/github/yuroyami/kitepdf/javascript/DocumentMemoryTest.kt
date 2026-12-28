package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** What scripts write outside their engine, into the tree and the canvases, has a limit of its own. */
class DocumentMemoryTest {

    private val small = EpubScriptPolicy(budgetMillis = patient.budgetMillis, documentMemoryLimitBytes = 8L * 1024 * 1024)

    /** Runs [body] over and over until it throws, and logs the error and whether the loop ended. */
    private fun untilRefused(body: String) = """
        var x = $('#c').getContext('2d'), text = 'x'.repeat(100000), kept = [];
        try { for (var n = 0; n < 1000000; n++) { $body } log('went on'); } catch (e) { log(e.name + ' ' + (e instanceof QuotaExceededError) + ' ' + (n > 0)); }
    """.trimIndent()

    private val loops = mapOf(
        "attributes" to "var p = document.createElement('p'); p.setAttribute('data-x', text + n); document.body.appendChild(p);",
        "text" to "document.body.appendChild(document.createTextNode(text + n));",
        "markup" to "document.body.insertAdjacentHTML('beforeend', '<b></b>'.repeat(100));",
        "clones" to "document.body.appendChild(document.body.cloneNode(true));",
        "states" to "x.save();",
        "gradients" to "kept.push(x.createLinearGradient(0, 0, n, 1));",
        "paths" to "x.lineTo(n % 60, 1);",
        "path data" to "kept.push(new Path2D('M0 0' + 'h1'.repeat(1000)));",
        "blobs" to "kept.push(URL.createObjectURL(new Blob([text])));",
    )

    @Test
    fun each_way_to_fill_the_memory_ends_with_an_error(): TestResult = scriptTest {
        for ((name, body) in loops) {
            val failures = ArrayList<String>()
            val log = logOf(scripted("<canvas id=\"c\" width=\"60\" height=\"60\"></canvas>", untilRefused(body)), failures, small)
            assertEquals(listOf("QuotaExceededError true true"), log, name)
            assertEquals(1, failures.count { "8388608 bytes" in it }, "$name: $failures")
        }
    }

    @Test
    fun a_script_that_lets_go_what_it_wrote_goes_on(): TestResult = scriptTest {
        val script = """
            var p = document.createElement('p'), text = 'x'.repeat(100000); document.body.appendChild(p);
            for (var n = 0; n < 400; n++) { p.setAttribute('data-x', text + n); p.textContent = text + n; }
            log(p.textContent.length);
        """.trimIndent()
        assertEquals(listOf("100003"), logOf(scripted("<p>a</p>", script), policy = small))
    }

    @Test
    fun a_script_that_was_refused_can_make_room(): TestResult = scriptTest {
        val script = """
            var text = 'x'.repeat(100000), n = 0;
            try { for (;;) { var p = document.createElement('p'); p.textContent = text + n++; document.body.appendChild(p); } } catch (e) { log(e.name); }
            document.querySelectorAll('p').forEach(function (p) { p.textContent = ''; });
            document.body.appendChild(document.createElement('div')).textContent = text; log($('div').textContent.length);
        """.trimIndent()
        val failures = ArrayList<String>()
        assertEquals(listOf("QuotaExceededError", "100000"), logOf(scripted("", script), failures, small))
        assertEquals(1, failures.size)
    }

    @Test
    fun a_table_of_five_thousand_rows_fits_in_the_default(): TestResult = scriptTest {
        val script = """
            var t = document.createElement('table');
            for (var i = 0; i < 5000; i++) { var r = t.insertRow(); for (var k = 0; k < 3; k++) r.insertCell().textContent = 'cell ' + i + ' ' + k; }
            document.body.appendChild(t); log(t.rows.length);
        """.trimIndent()
        assertEquals(listOf("5000"), logOf(scripted("<p>a</p>", script), policy = EpubScriptPolicy(budgetMillis = 120_000)))
    }

    /** An animation makes its gradients again for each frame, and lets them go. */
    @Test
    fun a_style_that_the_script_let_go_still_reads_back(): TestResult = scriptTest {
        val script = """
            var x = $('#c').getContext('2d');
            function set() { var g = x.createLinearGradient(0, 0, 60, 0); g.addColorStop(0, '#ff0000'); g.addColorStop(1, '#ff0000'); g.mark = 1; x.fillStyle = g; x.save(); }
            set(); x.fillStyle = '#000000';
            setTimeout(function () {
              x.restore(); var g = x.fillStyle; log(g instanceof CanvasGradient && x.fillStyle === g);
              g.addColorStop(0.5, '#ff0000'); x.fillRect(0, 0, 60, 60); log(x.getImageData(30, 30, 1, 1).data.join());
              x.fillStyle = '#00ff00'; x.fillStyle = g; log(x.fillStyle === g);
            }, 10);
        """.trimIndent()
        assertEquals(listOf("true", "255,0,0,255", "true"), logOf(scripted("<canvas id=\"c\" width=\"60\" height=\"60\"></canvas>", script)))
    }

    /** What a closed chapter keeps of its scripts counts for the next session over the book. */
    @Test
    fun the_changes_of_a_closed_session_count(): TestResult = scriptTest {
        val book = scripted("<p>a</p>", "var p = document.createElement('p'); p.textContent = 'x'.repeat(3500000); document.body.appendChild(p); log('wrote');")
        // The chapter's own scripts start over from its markup, so what they left before does not count twice.
        repeat(3) { assertEquals(listOf("wrote"), logOf(book, policy = small)) }
        assertTrue(book.pageCount > 0)
    }
}
