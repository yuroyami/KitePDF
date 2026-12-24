package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The lengths that `getComputedStyle` answers, which are those that the page used (CSSOM, 9; #1249). */
class UsedStyleTest {

    private val css = """
        #outer { width: 200px; padding: 0 10px; margin: 0 auto }
        #p { padding: 3px 5px 7px 9px; margin: 10px 20px; border-left: 4px solid; border-right: 6px none; line-height: 30px }
        #half { width: 50%; margin-left: 10% }
        #gone { display: none; width: 40px; padding-left: 2px }
        #bare { margin: 0 }
    """.trimIndent()

    private val markup = "<style>$css</style><div id=\"outer\"><p id=\"p\">Some <i id=\"i\">text</i></p><div id=\"half\">half</div><p id=\"bare\">bare</p>" +
        "<div id=\"gone\">gone</div><div id=\"gone2\" hidden=\"\">gone</div></div>"

    private fun read(vararg reads: Pair<String, String>): String =
        reads.joinToString("\n") { (id, names) -> names.split(' ').joinToString("\n") { "log(getComputedStyle($('#$id')).$it);" } }

    @Test
    fun a_size_is_the_size_of_the_content_on_the_page(): TestResult = scriptTest {
        val script = read("outer" to "width", "p" to "width", "half" to "width marginLeft") + """
            var p = $('#p'), s = getComputedStyle(p);
            log(Math.abs(parseFloat(s.height) + 10 - p.getBoundingClientRect().height) < 0.02);
            log(Math.abs(parseFloat(s.width) + 18 - p.getBoundingClientRect().width) < 0.02);
            log(getComputedStyle($('#outer')).marginLeft === getComputedStyle($('#outer')).marginRight && parseFloat(getComputedStyle($('#outer')).marginLeft) > 0);
            p.style.paddingLeft = '19px'; log(s.width);
        """.trimIndent()
        assertEquals(listOf("200px", "142px", "100px", "20px", "true", "true", "true", "132px"), logOf(scripted(markup, script)))
    }

    @Test
    fun the_sides_are_lengths_in_pixels(): TestResult = scriptTest {
        val script = read(
            "p" to "paddingTop paddingRight paddingBottom paddingLeft padding marginTop marginLeft margin borderLeftWidth borderRightWidth borderTopWidth borderWidth lineHeight",
            "bare" to "paddingLeft marginTop borderLeftWidth padding lineHeight",
        )
        assertEquals(
            listOf("3px", "5px", "7px", "9px", "3px 5px 7px 9px", "10px", "20px", "10px 20px", "4px", "0px", "0px", "0px 0px 0px 4px", "30px") +
                listOf("0px", "0px", "0px", "0px", "normal"),
            logOf(scripted(markup, script)),
        )
    }

    @Test
    fun an_element_without_a_box_has_the_size_of_its_style(): TestResult = scriptTest {
        assertEquals(
            listOf("40px", "auto", "2px", "auto", "auto"),
            logOf(scripted(markup, read("gone" to "width height paddingLeft", "gone2" to "width", "i" to "width"))),
        )
    }

    /** The lengths of a vertical chapter are those of the page and not of the turned layout, and a border-box size holds the insets. */
    @Test
    fun the_sides_and_sizes_are_those_of_the_page(): TestResult = scriptTest {
        for ((mode, borders) in listOf("horizontal-tb" to "4px 1px 0px 2px", "vertical-rl" to "4px 1px 0px 2px", "vertical-lr" to "4px 1px 0px 2px")) {
            val css = "html { writing-mode: $mode } div { width: 80px; height: 60px; padding: 1px 2px 3px 4px; margin: 5px 6px 7px 8px; border: solid; border-width: $borders } #b { box-sizing: border-box }"
            val markup = "<style>$css</style><div id=\"a\">a</div><div id=\"b\">b</div>"
            assertEquals(
                listOf("80px", "60px", "1px 2px 3px 4px", "5px 6px 7px 8px", borders, "80px", "60px"),
                logOf(scripted(markup, read("a" to "width height padding margin borderWidth", "b" to "width height"))), mode,
            )
        }
    }
}
