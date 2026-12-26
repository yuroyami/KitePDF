package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** The `style` object of a book's element: which values it takes, and what its shorthands read (CSSOM, 6.6.1; #1257). */
class InlineStyleTest {

    /** Runs [cases], each a script on the style `s` of a new `div`, whose last expression is what it logs. */
    private suspend fun check(vararg cases: Pair<String, String>) {
        val script = cases.joinToString("\n") { (code, _) ->
            val last = code.substringAfterLast("; ")
            val before = code.removeSuffix(last)
            "(function () { var d = document.createElement('div'), s = d.style; $before log($last); })();"
        }
        val log = logOf(scripted("<p>x</p>", script))
        assertEquals(cases.joinToString("\n") { (code, expected) -> "$code => $expected" }, cases.zip(log).joinToString("\n") { (c, answer) -> "${c.first} => $answer" })
    }

    @Test
    fun a_value_that_css_rejects_changes_nothing(): TestResult = scriptTest {
        check(
            "s.width = '100px'; s.width = 'garbage'; s.width" to "100px",
            "s.width = '100px'; s.width = 50; s.width" to "100px",
            "s.width = '100px'; s.width = -5 + 'px'; s.width" to "100px",
            "s.width = '100px'; s.width = 0; s.width" to "0px",
            "s.width = 'CALC(1px + 2%)'; s.width" to "CALC(1px + 2%)",
            "s.color = 'red'; s.color = 'notacolor'; s.color" to "red",
            "s.color = 'red'; s.color = 'var(--c)'; s.color" to "var(--c)",
            "s.display = 'grid'; s.display" to "grid",
            "s.display = 'gridd'; s.display" to "",
            "s.margin = '1px 2px'; s.margin = '1px red'; s.margin" to "1px 2px",
            "s.fontWeight = 700; s.fontWeight" to "700",
            "s.opacity = .5; s.zIndex = 3; s.lineHeight = 1.5; s.opacity + ' ' + s.zIndex + ' ' + s.lineHeight" to "0.5 3 1.5",
            "s.backgroundImage = 'url(\"data:image/png;base64,AA==\")'; s.backgroundImage" to "url(\"data:image/png;base64,AA==\")",
            "s.transform = 'rotate(5deg) translate(1px, 2px)'; s.transform = 'spin'; s.transform" to "rotate(5deg) translate(1px, 2px)",
            "s.setProperty('width', '5px', 'important'); s.width = 'x'; s.cssText" to "width: 5px !important;",
        )
    }

    @Test
    fun a_shorthand_sets_and_reads_its_longhands(): TestResult = scriptTest {
        check(
            "s.margin = '1px 2px'; s.marginLeft" to "2px",
            "s.margin = '1px 2px'; s.length + ' ' + s[0]" to "4 margin-top",
            "s.margin = '1px 2px'; s.marginLeft = '3px'; s.margin" to "1px 2px 1px 3px",
            "s.margin = '1px 2px'; s.marginLeft = ''; s.cssText" to "margin-top: 1px; margin-right: 2px; margin-bottom: 1px;",
            "s.border = '1px solid red'; s.borderWidth" to "1px",
            "s.border = '1px solid red'; s.borderTopColor + ' ' + s.borderStyle + ' ' + s.borderLeft + ' ' + s.border" to "red solid 1px solid red 1px solid red",
            "s.border = 'none'; s.cssText" to "border: none;",
            "s.background = 'blue'; s.backgroundColor + ' ' + s.background + ' ' + s.backgroundImage" to "blue blue none",
            "s.background = 'url(a.png) no-repeat 50% 0 / cover, red'; s.backgroundSize + ' ' + s.backgroundColor + ' ' + s.background" to
                "cover, auto red url(a.png) 50% 0px / cover no-repeat, red",
            "s.font = 'italic bold 12px/1.5 Georgia, serif'; s.fontSize + ' ' + s.lineHeight + ' ' + s.fontFamily + ' ' + s.font" to
                "12px 1.5 Georgia, serif italic bold 12px/1.5 Georgia, serif",
            "s.flex = 1; s.flexBasis + ' ' + s.flex" to "0% 1 1 0%",
            "s.overflow = 'hidden'; s.overflowX" to "hidden",
            "s.textDecoration = 'underline'; s.textDecorationLine" to "underline",
            "s.listStyle = 'none'; s.listStyleType + ' ' + s.listStyle" to "none none",
            "s.listStyle = 'disc'; s.listStyle" to "disc",
            "s.background = 'none'; s.background" to "none",
            "s.borderRadius = '4px 2px'; s.borderTopRightRadius + ' ' + s.borderRadius" to "2px 4px 2px",
            "s.inset = '1px'; s.left + ' ' + s.cssText" to "1px top: 1px; right: 1px; bottom: 1px; left: 1px;",
            "s.padding = 'inherit'; s.paddingTop + ' ' + s.padding" to "inherit inherit",
            "s.margin = '1px'; s.removeProperty('margin') + ' ' + d.hasAttribute('style')" to "1px false",
            "d.setAttribute('style', 'margin: 5px; width: garbage'); parseInt(s.marginLeft) + s.width" to "5",
            "d.setAttribute('style', 'Color: red !important; color: blue; --My-X: a;'); s.color + ' ' + s.getPropertyValue('--My-X') + ' ' + s.length" to "red a 2",
            "s.cssText = 'color:red;;width:x;margin:0 auto'; d.getAttribute('style')" to "color: red; margin: 0px auto;",
        )
    }

    /** The page keeps the last good width, and the layout reads the text that the object writes. */
    @Test
    fun the_page_follows_the_declarations(): TestResult = scriptTest {
        val script = """
            var s = $('#p').style, c = getComputedStyle($('#p'));
            s.width = '100px'; s.width = 'garbage'; log(c.width);
            s.border = '2px solid red'; s.padding = '3px'; s.background = 'blue'; s.paddingLeft = '9px';
            log(c.borderLeftWidth + ' ' + c.paddingLeft + ' ' + c.paddingRight + ' ' + c.backgroundColor);
            s.border = 'none'; log(c.borderLeftWidth);
        """.trimIndent()
        assertEquals(listOf("100px", "2px 9px 3px rgb(0, 0, 255)", "0px"), logOf(scripted("<p id=\"p\">x</p>", script)))
    }
}
