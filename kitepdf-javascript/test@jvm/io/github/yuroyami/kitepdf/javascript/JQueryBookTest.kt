package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** The jQuery releases that books ship, in a chapter, on calls that failed there. */
class JQueryBookTest {

    private fun jquery(version: String): String =
        checkNotNull(javaClass.getResource("/jquery/jquery-$version.min.js")) { "no jQuery $version" }.readText()

    private fun run(version: String, markup: String, script: String): List<String> = runBlocking {
        // The page's own script comes after the library, which takes the name $.
        val book = ScriptBooks.chapter(
            "$markup<script src=\"jquery.js\"></script><script>function log(s) { console.log(String(s)); }\n$script</script>",
            extraFiles = mapOf("jquery.js" to jquery(version)), html = true,
        )
        logOf(book)
    }

    /** jQuery 3.7 sorts elements by `compareDocumentPosition` alone (#1260). */
    @Test
    fun elements_come_in_the_order_of_the_document() {
        val markup = "<ul id=\"u\"><li id=\"l1\">1</li><li id=\"l2\"><b id=\"b1\">b</b></li></ul><p id=\"p1\"><b id=\"b2\">c</b></p><p id=\"p2\">q</p>"
        val script = """
            function ids(set) { return ${'$'}.map(set.get(), function (e) { return e.id || e.tagName; }).join(' '); }
            log(ids(${'$'}('p, ul').find('b, li')));
            log(ids(${'$'}('#p2').add('#p1')));
            log(ids(${'$'}('b, li').parents()));
            log(ids(${'$'}('#p1').siblings().addBack()));
        """.trimIndent()
        for (version in listOf("1.12.4", "2.1.4", "3.7.1")) {
            assertEquals(
                listOf("l1 l2 b1 b2", "p1 p2", "p1 l2 u BODY HTML", "u p1 p2"),
                run(version, markup, script).map { it.replace(" SCRIPT", "") }, "jQuery $version",
            )
        }
    }

    /** jQuery 1 and 2 walk `offsetParent` up to null in `position()` (#1264). */
    @Test
    fun position_ends_and_is_relative_to_the_positioned_box() {
        val markup = "<div id=\"box\" style=\"position: relative; margin: 20px; border: 4px solid; padding: 10px\">" +
            "<div id=\"pic\" style=\"width: 30px; height: 30px\">x</div></div>"
        val script = """
            var p = ${'$'}('#pic').position(); log(Math.round(p.left) + ' ' + Math.round(p.top));
            log(${'$'}('#pic').offsetParent()[0].id);
            log(isFinite(${'$'}('#box').position().left));
        """.trimIndent()
        for (version in listOf("1.12.4", "2.1.4", "3.7.1")) assertEquals(listOf("10 10", "box", "true"), run(version, markup, script), "jQuery $version")
    }
}
