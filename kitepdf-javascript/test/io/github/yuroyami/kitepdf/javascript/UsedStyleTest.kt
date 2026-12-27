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

    /** A box that is taller than its height for its content has the height that the style sets (CSS 2.1, 10.6.3). */
    @Test
    fun a_set_size_does_not_follow_the_content(): TestResult = scriptTest {
        val css = """
            #a { height: 12px } #b { height: 0 } #c { height: 50px; max-height: 20px } #d { height: 5px; min-height: 9px; width: 60px; max-width: 40px }
            #e { box-sizing: border-box; height: 4px; padding: 5px } #f { width: 50%; height: 8px } #row { display: flex } #g { width: 4000px; height: 3px }
        """.trimIndent()
        val markup = "<style>$css</style>" + "abcdef".map { "<div id=\"$it\">Some text</div>" }.joinToString("") + "<div id=\"row\"><div id=\"g\">x</div></div>"
        val script = "abcdef".map { "log(getComputedStyle($('#$it')).height);" }.joinToString("\n") + """
            log(getComputedStyle($('#d')).width);
            log(parseFloat(getComputedStyle($('#g')).width) < 4000);
            // A box that a script closes a pixel at a time.
            var h = 30, n = 0; $('#a').style.height = '30px';
            while (parseFloat(getComputedStyle($('#a')).height) > 0 && n < 100) { $('#a').style.height = --h + 'px'; n++; }
            log(n);
        """.trimIndent()
        assertEquals(listOf("12px", "0px", "20px", "9px", "10px", "8px", "40px", "true", "30"), logOf(scripted(markup, script)))
    }

    @Test
    fun a_share_of_a_height_is_of_the_box_around(): TestResult = scriptTest {
        val markup = "<div style=\"height: 120px\"><p id=\"a\" style=\"height: 50%; margin: 0\">x</p></div>"
        assertEquals(listOf("60px"), logOf(scripted(markup, "log(getComputedStyle($('#a')).height);")))
    }

    /** A length that the style sets on its own takes no layout, so a loop that changes and reads stays in its budget. */
    @Test
    fun a_set_length_is_read_without_a_layout(): TestResult = scriptTest {
        val markup = "<style>p { margin: 3px 0; padding: 2px; height: 20px; width: 80px }</style>" + (1..3000).joinToString("") { "<p>Paragraph $it</p>" }
        val script = """
            var ps = document.querySelectorAll('p'), sum = 0;
            for (var r = 0; r < 60; r++) for (var i = 0; i < ps.length; i += 150) {
              ps[i].style.paddingTop = (r % 5) + 'px';
              var s = getComputedStyle(ps[i]);
              sum += parseFloat(s.height) + parseFloat(s.width) + parseFloat(s.marginTop) + parseFloat(s.paddingLeft);
            }
            log(sum);
        """.trimIndent()
        assertEquals(listOf((60 * 20 * 105).toString()), logOf(scripted(markup, script), policy = patient))
    }

    /** A style sheet that a script changes counts at once, for a length as for a colour (CSSOM View, 6; #1249). */
    @Test
    fun a_changed_style_sheet_counts_in_the_same_task(): TestResult = scriptTest {
        val script = """
            function read() { var s = getComputedStyle($('#a')); log([s.height, s.marginTop, s.paddingLeft, s.color].join(' ')); }
            read();
            $('style').textContent = '#a { height: 30px; margin: 4px; padding: 5px; color: rgb(1, 2, 3) }'; read();
            var more = document.createElement('style'); more.textContent = '#a { height: 40px }'; document.body.appendChild(more); read();
            more.firstChild.data = '#a { height: 50px }'; read();
            more.setAttribute('media', 'print'); read();
            more.removeAttribute('media'); $('style').remove(); more.remove(); $('#a').style.height = '7px'; read();
        """.trimIndent()
        assertEquals(
            listOf("20px 1px 2px rgb(0, 0, 0)", "30px 4px 5px rgb(1, 2, 3)", "40px 4px 5px rgb(1, 2, 3)", "50px 4px 5px rgb(1, 2, 3)", "30px 4px 5px rgb(1, 2, 3)", "7px 0px 0px rgb(0, 0, 0)"),
            logOf(scripted("<style>#a { height: 20px; margin: 1px; padding: 2px }</style><div id=\"a\">x</div>", script)),
        )
    }

    /** The size that a style sets for a control is the one it reads back, without the border and padding of its look. */
    @Test
    fun a_control_reads_its_set_size_back(): TestResult = scriptTest {
        val markup = "<style>.c { width: 80px; height: 30px }</style>" +
            "<input class=\"c\"/><textarea class=\"c\"></textarea><select class=\"c\"><option>a</option></select><button class=\"c\">b</button>"
        val script = "document.querySelectorAll('.c').forEach(function (e) { var s = getComputedStyle(e); log(e.localName + ' ' + s.width + ' ' + s.height); });"
        assertEquals(listOf("input", "textarea", "select", "button").map { "$it 80px 30px" }, logOf(scripted(markup, script)))
    }

    /** An svg on a line has its own box and not the line's. The places in its block are those of Chromium. */
    @Test
    fun a_picture_on_a_line_answers_its_own_box(): TestResult = scriptTest {
        fun svg(attrs: String) = "<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"s\" $attrs><rect width=\"60\" height=\"40\"/></svg>"
        val script = """
            var s = $('#s').getBoundingClientRect(), d = $('#d').getBoundingClientRect();
            log([s.left - d.left, s.top - d.top, s.width, s.height].map(Math.round).join(' '));
            var under = document.elementFromPoint(s.left + 5, s.bottom + 1); log(!under || under.id !== 's');
            var a = $('#a'); if (a) { a = a.getBoundingClientRect(); log([a.left - d.left, a.width].map(Math.round).join(' ')); log(document.elementFromPoint(a.left + 3, s.top + 5).id); }
        """.trimIndent()
        for ((html, expected) in listOf(
            svg("width=\"60\" height=\"40\"") to listOf("0 0 60 40", "true"),
            svg("viewBox=\"0 0 60 40\" width=\"100%\"") to listOf("0 0 200 133", "true"),
            svg("width=\"60\" height=\"40\" style=\"border:3px solid;padding:5px\"") to listOf("0 0 76 56", "true"),
            "<span id=\"a\" style=\"padding:0 20px;margin:0 7px\">${svg("width=\"60\" height=\"40\"")}</span>" to listOf("27 0 60 40", "true", "7 100", "a"),
        )) {
            assertEquals(expected, logOf(scripted("<div id=\"d\" style=\"width:200px;font-size:16px;line-height:20px\">$html</div>", script)), html)
        }
    }
}
