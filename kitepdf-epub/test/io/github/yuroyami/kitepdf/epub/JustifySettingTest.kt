package io.github.yuroyami.kitepdf.epub

import kotlin.test.Test
import kotlin.test.assertEquals

/** `EpubSettings.justify` changes body text and leaves a centred or an end-aligned block as the book sets it (#1212). */
class JustifySettingTest {

    private val long = "word ".repeat(40)

    /** Where the first and the last line of [body] start, and where the first line ends. */
    private fun lines(body: String, justify: Boolean?): List<Pair<Double, Double>> {
        val doc = EpubDocument.open(EpubFixtures.epub(body), EpubSettings(pageWidth = 300.0, pageHeight = 400.0, margin = 0.0, justify = justify))
        return doc.pages[0].textContent().blocks.flatMap { it.lines }.map { it.bounds.left to it.bounds.right }
    }

    @Test
    fun a_centred_or_right_block_keeps_its_alignment() {
        for (tag in listOf("p", "li", "blockquote")) for (align in listOf("center", "right", "end")) {
            val html = "<$tag style='text-align:$align'>short</$tag>"
            for (justify in listOf(true, false)) assertEquals(lines(html, null), lines(html, justify), "$tag $align $justify")
        }
        val inherited = "<div style='text-align:center'><p>one</p><p>two</p></div>"
        assertEquals(lines(inherited, null), lines(inherited, true))
        val rtl = "<div dir='rtl'><p style='text-align:left'>אבג</p></div>"
        assertEquals(lines(rtl, null), lines(rtl, true))
    }

    @Test
    fun body_text_follows_the_setting() {
        for (align in listOf("left", "start", "justify")) {
            val html = "<p style='text-align:$align'>$long</p>"
            assertEquals(lines("<p style='text-align:justify'>$long</p>", null), lines(html, true), align)
            assertEquals(lines("<p style='text-align:left'>$long</p>", null), lines(html, false), align)
        }
    }
}
