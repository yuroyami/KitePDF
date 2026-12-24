package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A float inside a line of text leaves the line, and the text wraps around it (CSS 2.1, 9.5 and 9.7; #1192). */
class InlineFloatTest {

    private val rest = "his is the first paragraph of the chapter and it runs over several lines of the page because it has many words in it, and more of them follow, so that some lines are below the letter."
    private val cap = "float:left;font-size:40pt;line-height:30pt"

    private fun page(body: String) = EpubDocument.open(EpubFixtures.epub(body), EpubSettings()).page(KiteLocation(0, 0))

    @Test
    fun a_drop_cap_stands_beside_the_first_lines() {
        for (html in listOf(
            """<p style="margin:0"><span style="$cap">T</span>$rest</p>""",
            """<p style="margin:0"><em><span style="$cap">T</span>${rest.take(40)}</em>${rest.drop(40)}</p>""",
        )) {
            val root = layoutOf(html)
            val lines = root.textLines().filter { it.text != "T" }
            val letter = root.lineOf("T")
            assertEquals(0.0, letter.left, 0.05)
            assertEquals(0.0, letter.yTop, 0.05)
            assertEquals(30.0, letter.height, 0.05)
            assertEquals(letter.right, lines[0].left, 0.1)
            assertEquals(letter.right, lines[1].left, 0.1)
            assertEquals(0.0, lines[2].left, 0.05)
            assertEquals(16.8, lines[0].height, 0.05, "the letter does not grow the line")
        }
    }

    @Test
    fun the_text_stays_one_block() {
        val text = page("""<p><span style="$cap">T</span>$rest</p>""").textContent()
        assertTrue(text.copyText(0, text.charCount - 1).startsWith("This is the first paragraph"), text.plainText)
        assertEquals(1, text.blocks.size)
        val spaced = page("""<p>one two <span style="float:right">note</span> three four</p>""").textContent()
        assertEquals("one two note three four", spaced.plainText.replace(Regex("\\s+"), " ").trim())
    }

    @Test
    fun a_float_in_the_middle_does_not_split_the_line() {
        val root = layoutOf("""<p style="margin:0">one two <span id="f" style="float:left;width:40pt">x</span>three four</p>""")
        assertEquals("one two three four", root.lineOf("three").text)
        assertEquals(40.0, root.lineOf("three").left, 0.05)
        assertEquals(0.0, root.byId("f").y, 0.05)
    }

    @Test
    fun a_float_that_does_not_fit_goes_below_its_line() {
        val root = layoutOf("""<p style="margin:0">$rest <span id="f" style="float:left;width:280pt">x</span>end</p>""")
        val line = root.textLines().last { "letter." in it.text }
        assertEquals(line.yTop + line.height, root.byId("f").y, 0.05)
    }

    @Test
    fun a_floated_picture_in_a_link() {
        val root = layoutOf("""<p style="margin:0"><a href="x.xhtml">${picture("id=\"f\" style=\"float:left;width:50pt\"")}</a>text</p>""")
        val f = root.byId("f")
        assertEquals("x.xhtml", f.linkHref?.substringAfterLast('/'))
        assertEquals(50.0, root.lineOf("text").left, 0.05)
        assertEquals(16.8, root.lineOf("text").height, 0.05)
        val links = page("""<p><a href="https://example.org/">${picture("style=\"float:left;width:50pt\"")}</a>text</p>""").links
        assertTrue(links.any { it.rect.right - it.rect.left > 49.0 }, links.toString())
    }

    @Test
    fun a_floated_pseudo_element() {
        val root = layoutOf("""<p style="margin:0">body text</p>""", css = "p::before{content:'>>';float:right}")
        assertTrue(root.lineOf(">>").left > 200.0)
        assertEquals(0.0, root.lineOf("body").left, 0.05)
    }

    @Test
    fun lines_below_a_float_are_whole_whatever_the_heights_above() {
        // The first line is tall, so the second one already stands below the float.
        val root = layoutOf("""<div style="float:left;width:60pt;height:30pt"></div><p style="margin:0">${picture("style=\"width:40pt;height:40pt\"")} $rest</p>""")
        val lines = root.textLines()
        assertEquals(60.0, lines[0].images.single().x, 0.05)
        assertEquals(0.0, lines[1].left, 0.05)
    }
}
