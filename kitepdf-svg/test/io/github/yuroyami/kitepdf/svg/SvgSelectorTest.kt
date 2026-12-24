package io.github.yuroyami.kitepdf.svg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The selectors that find elements to edit (#1376). */
class SvgSelectorTest {

    private val editor = SvgDocument.open(
        """
        <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" id="root">
          <g id="a" class="warm big"><path id="b" lang="en-GB"/><rect id="c" fill="red"/><path id="d" class="warm"/></g>
          <g id="e"><g id="f"><path id="g" d="M0 0"/></g><!-- note --><use id="h" xlink:href="#g"/></g>
          <text id="i">Hi</text><path id="j.k"/>
        </svg>""".encodeToByteArray(),
    ).edit()

    private fun ids(selector: String) = editor.select(selector).map { it.id }.joinToString(" ")

    @Test
    fun each_selector_takes_the_elements_that_css_says() {
        for ((selector, expected) in listOf(
            "path" to "b d g j.k", "*" to "root a b c d e f g h i j.k", "#c" to "c", ".warm" to "a d", "path.warm" to "d", ".warm.big" to "a", "#j\\.k" to "j.k",
            "g path" to "b d g", "g > path" to "b d g", "#e path" to "g", "#e > path" to "", "rect + path" to "d", "path + path" to "", "path ~ path" to "d", "svg > g > *" to "b c d f h",
            "path, rect" to "b c d g j.k", "[fill]" to "c", "[fill=red]" to "c", "[fill='RED' i]" to "c", "[id^=\"j\"]" to "j.k", "[id$=k]" to "j.k", "[id*='.']" to "j.k", "[class~=big]" to "a", "[lang|=en]" to "b",
            "[xlink:href='#g']" to "h", "[xlink|href]" to "h", "path:first-child" to "b g", "path:last-child" to "d g j.k", ":only-child" to "root g", "g > :nth-child(2)" to "c h", "g > :nth-child(odd)" to "b d f g",
            "g > :nth-child(-n+1)" to "b f g", "path:not(.warm)" to "b g j.k", "g:not(#a, #e)" to "f", ":is(rect, use)" to "c h", "path:first-of-type" to "b g j.k", "path:nth-of-type(2)" to "d", ":nth-last-of-type(2)" to "a b", "rect:only-of-type" to "c", ":root" to "root", "text:empty" to "", "svg text" to "i",
        )) assertEquals(expected, ids(selector), selector)
    }

    @Test
    fun what_is_no_selector_is_refused_with_its_place() {
        for (bad in listOf("", "path >", "[a", "[a=", ":hover", "a b,", "g:not(", ".", "#", "a!", ":nth-child(x)")) assertFailsWith<IllegalArgumentException>(bad) { ids(bad) }
        assertEquals("\":hover\" is no selector: the pseudo-class :hover is not known at 7", assertFailsWith<IllegalArgumentException> { ids(":hover") }.message)
    }
}
