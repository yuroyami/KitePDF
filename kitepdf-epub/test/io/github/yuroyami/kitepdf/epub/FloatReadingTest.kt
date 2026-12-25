package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A float in the text reads at its place there, in copied text, search, words and the reading order (#1192). */
class FloatReadingTest {

    private fun page(body: String) = EpubDocument.open(EpubFixtures.epub(body), EpubSettings()).page(KiteLocation(0, 0))

    private fun copied(body: String): String = page(body).textContent().let { it.copyText(0, it.charCount - 1) }

    private val cap = """<p><span style="float:left;font-size:40pt">T</span>he first paragraph runs on.</p><p>Next.</p>"""

    @Test
    fun a_float_in_a_float_keeps_its_text() {
        assertEquals("a b c d e", copied("""<p>a <span style="float:left">b <span style="float:right">c</span> d</span> e</p>"""))
        assertEquals("a b c e", copied("""<p>a <span style="float:left">b <span style="float:right">c</span></span> e</p>"""))
    }

    @Test
    fun a_float_in_an_inline_block_keeps_its_text() {
        val text = copied("""<p>a <span style="display:inline-block">b <span style="float:right">note</span> d</span> e</p>""")
        for (word in listOf("a", "b", "note", "d", "e")) assertTrue(word in text.split(Regex("\\s+")), text)
        val canvas = RecordingCanvas()
        page("""<p>a <span style="display:inline-block">b <span style="float:right">note</span> d</span> e</p>""").renderTo(canvas)
        assertTrue(canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().any { it.text == "note" }, "the float is drawn")
    }

    @Test
    fun a_line_from_the_right_is_cut_from_the_right() {
        val html = """<p dir="rtl"><span style="float:right">ב</span>ראשית ברא</p>"""
        assertEquals("בראשית ברא", copied(html))
        assertEquals(1, page(html).textContent().search("בראשית").size)
        assertEquals("אחת שתים שלוש", copied("""<p dir="rtl">אחת <span style="float:left">שתים</span> שלוש</p>"""))
    }

    @Test
    fun a_float_after_an_inline_block_reads_after_it() {
        assertEquals("a b note", copied("""<p>a <span style="display:inline-block"><b style="display:block">b</b></span><span style="float:right">note</span></p>""").replace(Regex("\\s+"), " "))
    }

    @Test
    fun a_drop_cap_and_its_word_are_one_word() {
        val text = page(cap).textContent()
        assertEquals(listOf("The", "first", "paragraph"), text.words().take(3).map { it.text })
        val word = text.words().first()
        assertEquals("The", text.copyText(word.start, word.endInclusive))
    }

    @Test
    fun the_reading_order_has_one_item_for_the_paragraph() {
        assertEquals(listOf("The first paragraph runs on.", "Next."), page(cap).readingOrder().map { it.text })
        val note = page("""<p>one two <span style="float:right">note</span> three four</p>""").readingOrder()
        assertEquals(listOf("one two note three four"), note.map { it.text })
    }

    @Test
    fun white_space_before_a_drop_cap_does_not_split_its_word() {
        val cap = """<span style="float:left;font-size:30pt">T</span>he man was born"""
        for (body in listOf("<p>\n  $cap</p>", """<p><a id="x"></a> $cap</p>""", "<p>\n<em>$cap</em></p>", "<p>One<br/> $cap</p>")) {
            val text = page(body).textContent()
            assertTrue(text.copyText(0, text.charCount - 1).endsWith("The man was born"), body)
            assertTrue("The" in text.words().map { it.text }, body)
            assertEquals(1, text.search("The man").size, body)
            assertTrue(page(body).readingOrder().last().text.endsWith("The man was born"), body)
        }
    }

    @Test
    fun a_hidden_drop_cap_stays_silent() {
        val html = """<p><span aria-hidden="true" style="float:left">T</span>he first.</p>"""
        assertEquals(listOf("he first."), page(html).readingOrder().map { it.text })
    }
}
