package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** A step to a sibling costs the same in a short and in a long list (#1253). */
class LongListTest {

    @Test
    fun the_order_stays_right_through_inserts_moves_and_removals(): TestResult = scriptTest {
        // Every step goes by a neighbour and is checked against a plain array.
        val script = """
            var d = $('#d'), model = [], next = 7, i;
            function random(n) { next = (next * 1103515245 + 12345) % 2147483648; return Math.floor(next / 65536) % n; }
            for (i = 0; i < 60; i++) { var e = document.createElement('i'); e.id = 'n' + i; model.push(e); d.appendChild(e); if (i % 7 == 0) { var t = document.createTextNode('t' + i); model.push(t); d.appendChild(t); } }
            for (i = 0; i < 400; i++) {
              var at = random(model.length), node = model[at], to = random(model.length);
              if (i % 3 == 0) { d.removeChild(node); model.splice(at, 1); d.insertBefore(node, d.firstChild); model.unshift(node); }
              else if (at != to) { var ref = model[to]; d.insertBefore(node, ref); model.splice(at, 1); model.splice(model.indexOf(ref), 0, node); }
              var probe = random(model.length), p = model[probe];
              if (p.nextSibling !== (model[probe + 1] || null) || p.previousSibling !== (model[probe - 1] || null)) { log('wrong at ' + i); break; }
            }
            var walk = [], back = [], k;
            for (k = d.firstChild; k; k = k.nextSibling) walk.push(k);
            for (k = d.lastChild; k; k = k.previousSibling) back.unshift(k);
            log(walk.length === model.length && walk.every(function (n, i) { return n === model[i] && n === back[i]; }));
            var elements = []; for (k = d.firstElementChild; k; k = k.nextElementSibling) elements.push(k);
            log(elements.length + ' ' + (d.lastElementChild === elements[59]) + ' ' + (elements[0].previousElementSibling === null));
        """.trimIndent()
        assertEquals(listOf("true", "60 true true"), logOf(scripted("<div id=\"d\"></div>", script)))
    }

    /** Twenty thousand elements in the three loops, which took minutes when each step read every child. */
    @Test
    fun a_loop_over_a_long_list_ends_in_time(): TestResult = scriptTest {
        val script = """
            var d = $('#d'), n = 20000, i, e, seen = 0;
            for (i = 0; i < n; i++) d.insertBefore(document.createElement('p'), d.firstChild);
            for (e = d.firstChild; e; e = e.nextSibling) seen++;
            for (e = d.lastElementChild; e; e = e.previousElementSibling) seen++;
            while (d.firstChild) d.removeChild(d.firstChild);
            log(seen + ' ' + d.childNodes.length);
        """.trimIndent()
        val console = ArrayList<String>()
        EpubScriptRunner(scripted("<div id=\"d\"></div>", script), policy = EpubScriptPolicy(budgetMillis = 60_000), onConsole = { _, m -> console += m }).use {
            it.chapterOpened(0)
            assertTrue(it.failures.isEmpty(), "${it.failures}")
        }
        assertEquals(listOf("40000 0"), console)
    }
}
