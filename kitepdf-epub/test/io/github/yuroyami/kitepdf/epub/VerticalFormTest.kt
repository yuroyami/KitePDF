package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Upright characters of vertical text take their vertical forms (CSS Writing Modes 3, 5.1.1; #1144). Here without a font in the book. */
class VerticalFormTest {

    private fun open(mode: String, body: String) = EpubDocument.open(EpubFixtures.epub("<style>html{writing-mode:$mode}</style>$body"))
    private fun glyphs(doc: EpubDocument) =
        RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>()

    @Test
    fun a_host_font_draws_the_vertical_forms() {
        for (mode in listOf("vertical-rl", "vertical-lr")) {
            val doc = open(mode, "<p>「コーヒー」、と（彼）。</p>")
            assertEquals("﹁コ︱ヒ︱﹂︑と︵彼︶︒", glyphs(doc).joinToString("") { it.text }, mode)
            assertEquals("「コーヒー」、と（彼）。", doc.pages[0].textContent().plainText.trim(), "the text stays what the book says")
        }
        assertEquals("「コーヒー」、", glyphs(open("horizontal-tb", "<p>「コーヒー」、</p>")).joinToString("") { it.text })
    }

    @Test
    fun letters_that_lie_on_their_side_keep_their_own() {
        val calls = glyphs(open("vertical-rl", "<p>彼 (abc)!</p>"))
        val letters = calls.filter { "abc" in it.text }
        assertEquals("(abc)!", letters.single().text)
        assertTrue(letters.single().textToDevice.b != 0.0, "they are turned")
    }
}
