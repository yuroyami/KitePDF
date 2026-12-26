package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** A script measures an inline `svg` by the font size of the text around it, as the page draws it (#1421). */
class InlineSvgFontTest {

    @Test
    fun an_em_in_an_inline_svg_follows_the_text_around_it(): TestResult = scriptTest {
        val markup = "<style>.big { font-size: 40px }</style><div id=\"d\" class=\"big\"><svg xmlns=\"http://www.w3.org/2000/svg\" width=\"100\" height=\"100\">" +
            "<rect id=\"r\" width=\"1em\" height=\"2em\"/></svg></div>"
        val script = """
            function size() { var b = $('#r').getBBox(); return b.width + ' ' + b.height; }
            log(size());
            $('#d').style.fontSize = '10px'; log(size());
        """.trimIndent()
        assertEquals(listOf("40 80", "10 20"), logOf(scripted(markup, script)))
    }
}
