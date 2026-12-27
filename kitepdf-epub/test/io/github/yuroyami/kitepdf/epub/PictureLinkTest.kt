package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A picture or a formula in a link is part of the link (#1206). */
class PictureLinkTest {

    private val img = """<img src="a.bmp" alt="A door" style="width:60pt;height:30pt"/>"""

    private fun open(body: String) = EpubDocument.open(EpubFixtures.epub("<style>body,p{margin:0}</style>$body", listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1())))

    private fun link(content: String, css: String = "") = "<div style='$css'><p>x</p><p><a href='http://e.com/'>$content</a></p></div>"

    @Test
    fun a_picture_in_a_link_is_the_link() {
        for (content in listOf(
            img, img.replace("width:60pt", "display:block;width:60pt"), img.replace("width:60pt", "float:left;width:60pt"),
            img.replace("width:60pt", "position:absolute;width:60pt"), "<em>$img</em>",
            """<svg xmlns="http://www.w3.org/2000/svg" style="width:60pt;height:30pt" viewBox="0 0 2 1"><rect width="2" height="1"/></svg>""",
        )) {
            val page = open(link(content)).pages[0]
            val rect = page.links.single().also { assertEquals("http://e.com/", it.href) }.rect
            assertEquals(60.0, rect.right - rect.left, 1e-6, content)
            assertEquals(30.0, rect.top - rect.bottom, 1e-6, content)
            // The screen reader's picture is in the link, which takes its name from it.
            page.readingOrder().firstOrNull { it.role == KiteRole.IMAGE && it.text == "A door" }?.let { assertEquals(it.bounds!!.left, rect.left, 1e-6, content) }
        }
    }

    @Test
    fun a_picture_beside_text_is_in_one_link_with_it() {
        val page = open("<p><a href='http://e.com/'>go $img now</a> <a href='http://f.com/'>$img</a></p>").pages[0]
        assertEquals(listOf("http://e.com/", "http://f.com/"), page.links.map { it.href })
        val (first, second) = page.links.map { it.rect }
        assertTrue(first.right - first.left > 60.0 + 20.0)
        assertTrue(second.left > first.right)
    }

    @Test
    fun a_formula_in_a_link_is_the_link() {
        for (display in listOf("inline", "block")) {
            val math = """<math xmlns="http://www.w3.org/1998/Math/MathML" display="$display"><mi>x</mi><mo>+</mo><mi>y</mi></math>"""
            val rect = open(link(math)).pages[0].links.single().rect
            assertTrue(rect.right - rect.left > 10.0 && rect.top - rect.bottom > 5.0, display)
        }
    }

    @Test
    fun a_picture_in_a_link_of_vertical_text() {
        for (mode in listOf("vertical-rl", "vertical-lr")) {
            val doc = EpubDocument.open(EpubFixtures.epub("<style>html{writing-mode:$mode}</style><p>x</p><p><a href='http://e.com/'>$img</a></p>", listOf("OEBPS/a.bmp" to EpubFixtures.bmp2x1())))
            val rect = doc.pages[0].links.single().rect
            val picture = doc.pages[0].readingOrder().single { it.role == KiteRole.IMAGE }.bounds!!
            assertEquals(listOf(picture.left, picture.bottom, picture.right, picture.top), listOf(rect.left, rect.bottom, rect.right, rect.top), mode)
        }
    }

    @Test
    fun a_hidden_picture_is_no_link() {
        assertEquals(0, open(link(img.replace("width:60pt", "visibility:hidden;width:60pt"))).pages[0].links.size)
    }

    @Test
    fun the_padding_of_a_link_around_a_picture_is_in_the_link() {
        val html = "<p><a href='http://e.com/' style='padding:0 10pt;margin:0 5pt'>${img.replace("width:60pt", "margin:0 2pt;width:60pt")}</a></p>"
        val rect = open(html).pages[0].let { page -> page.links.single().rect.let { it.right - it.left to it.top - it.bottom } }
        assertEquals(84.0, rect.first, 1e-6)
        assertEquals(30.0, rect.second, 1e-6)
    }
}
