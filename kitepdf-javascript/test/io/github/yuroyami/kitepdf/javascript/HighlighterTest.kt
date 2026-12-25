package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** What the libraries of a book do with `TreeWalker`, `Range` and `MutationObserver` (#1262). */
class HighlighterTest {

    /** The script of a text highlighter: it finds [word] with a tree walker and puts a mark around it with a range. */
    private val highlighter = """
        function highlight(root, word) {
          var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null), node, found = [];
          while ((node = walker.nextNode())) { var at = node.data.indexOf(word); if (at >= 0) found.push([node, at]); }
          found.forEach(function (f) {
            var range = document.createRange(), mark = document.createElement('mark');
            range.setStart(f[0], f[1]); range.setEnd(f[0], f[1] + word.length); range.surroundContents(mark);
          });
          return found.length;
        }
        function unhighlight(root) {
          root.querySelectorAll('mark').forEach(function (mark) {
            while (mark.firstChild) mark.parentNode.insertBefore(mark.firstChild, mark);
            mark.remove();
          });
          root.normalize();
        }
    """.trimIndent()

    @Test
    fun a_word_gets_a_mark_and_loses_it_again(): TestResult = scriptTest {
        val markup = "<div id=\"text\"><p>A whale is no fish.</p><p>The <i>white whale</i> swims.</p></div>"
        val script = highlighter + """
            var root = $('#text'), before = root.innerHTML;
            log(highlight(root, 'whale')); log(root.innerHTML);
            unhighlight(root); log(root.innerHTML === before); log(root.firstChild.childNodes.length);
        """
        for (html in listOf(true, false)) assertEquals(
            listOf("2", "<p>A <mark>whale</mark> is no fish.</p><p>The <i>white <mark>whale</mark></i> swims.</p>", "true", "1"),
            logOf(scripted(markup, script, html)).map { it.replace(" xmlns=\"http://www.w3.org/1999/xhtml\"", "") }, "html $html",
        )
    }

    /** The rectangles of a range are those of the words it holds, on the page. */
    @Test
    fun the_rectangles_of_a_range_are_those_of_its_words(): TestResult = scriptTest {
        val script = """
            var p = $('#p'), text = p.firstChild, all = p.getBoundingClientRect();
            function box(from, to) { var r = document.createRange(); r.setStart(text, from); r.setEnd(text, to); return r.getBoundingClientRect(); }
            var one = box(0, 3), two = box(4, 7), whole = document.createRange(); whole.selectNodeContents(p);
            log(one.width > 0 && one.width < all.width && one.height > 0);
            log(two.left >= one.right && two.top === one.top && two.right <= all.right + 0.01);
            log(whole.getClientRects().length);
            log(Math.abs(whole.getBoundingClientRect().right - box(4, 13).right) < 0.01);
            var long = document.createRange(); long.selectNodeContents($('#long')); log(long.getClientRects().length > 1);
            log(box(2, 2).width + ' ' + box(3, 4).width);
            var around = document.createRange(); around.selectNode($('#p')); log(around.getBoundingClientRect().width === all.width);
        """.trimIndent()
        val log = logOf(scripted("<p id=\"p\">One two three</p><p id=\"long\">${"many words on lines ".repeat(12)}</p>", script))
        assertEquals(listOf("true", "true", "1", "true", "true", "0 0", "true"), log)
    }

    /** A widget library starts the parts that a script adds, in a microtask, and hears of a change of an attribute. */
    @Test
    fun an_observer_hears_of_the_parts_that_a_script_adds(): TestResult = scriptTest {
        val script = """
            var seen = new MutationObserver(function (list, o) {
              log(list.map(function (r) {
                return r.type + ' ' + (r.attributeName ? r.attributeName + '=' + r.oldValue : [].map.call(r.addedNodes, function (n) { return n.id; }).join('+'));
              }).join(', ') + ' ' + (this === o));
            });
            seen.observe($('#to'), { childList: true, subtree: true, attributes: true, attributeOldValue: true });
            $('#to').insertAdjacentHTML('beforeend', '<b id="x"></b><b id="y"></b>');
            $('#x').className = 'on'; $('#x').className = 'off';
            log('same task');
            Promise.resolve().then(function () { log('after'); seen.disconnect(); $('#x').remove(); log(seen.takeRecords().length); });
        """.trimIndent()
        assertEquals(
            listOf("same task", "childList x+y, attributes class=null, attributes class=on true", "after", "0"),
            logOf(scripted("<div id=\"to\"></div>", script)),
        )
    }

    /** `createContextualFragment` parses markup whose scripts run once the page takes them. */
    @Test
    fun a_script_of_a_contextual_fragment_runs_when_it_is_inserted(): TestResult = scriptTest {
        val script = """
            var f = document.createRange().createContextualFragment('<p id="new">x</p><script>log("ran");<\/script>');
            log(f.childNodes.length); document.body.appendChild(f); log($('#new').textContent);
        """.trimIndent()
        assertEquals(listOf("2", "ran", "x"), logOf(scripted("<p>a</p>", script)))
    }

    /** The host drops a range that the script dropped, and keeps the nodes of one that it holds (#885). */
    @Test
    fun a_range_keeps_its_nodes_through_a_sweep(): TestResult = scriptTest {
        val script = """
            var kept = document.createRange();
            (function () { var box = document.createElement('div'); box.innerHTML = '<p>kept words</p>'; kept.selectNodeContents(box.firstChild); })();
            for (var i = 0; i < 6000; i++) { var d = document.createElement('div'); d.innerHTML = '<p>gone</p>'; var r = document.createRange(); r.selectNodeContents(d); }
            log(kept.toString()); log(kept.startContainer.tagName);
        """.trimIndent()
        val log = logOf(scripted("<p>a</p>", script), policy = patient)
        assertTrue(log == listOf("kept words", "P"), "$log")
    }
}
