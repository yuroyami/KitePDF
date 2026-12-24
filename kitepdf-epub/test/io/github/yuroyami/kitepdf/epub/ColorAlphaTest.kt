package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The alpha of a colour reaches the text, its lines, the borders and the markers (CSS Color 4, 4.2; #1231). */
class ColorAlphaTest {

    private val red = RgbColor(1.0, 0.0, 0.0)

    private fun open(body: String, mode: String, settings: EpubSettings = EpubSettings()) =
        EpubDocument.open(EpubFixtures.epub("<body style='writing-mode:$mode'>$body</body>"), settings)

    private fun calls(body: String, mode: String = "horizontal-tb", settings: EpubSettings = EpubSettings()) =
        RecordingCanvas().also { open(body, mode, settings).pages[0].renderTo(it, KiteMatrix.IDENTITY) }.calls

    private fun List<RecordingCanvas.Call>.glyphs() = filterIsInstance<RecordingCanvas.Call.Glyphs>()
    private fun List<RecordingCanvas.Call>.fills() = filterIsInstance<RecordingCanvas.Call.Fill>()

    private val modes = listOf("horizontal-tb", "vertical-rl")

    @Test
    fun text_and_its_lines() {
        for (mode in modes) {
            val c = calls("<p style='color:rgba(255,0,0,0.5);text-decoration:underline'>word</p>", mode)
            assertEquals(listOf(red to 0.5), c.glyphs().map { it.color to it.alpha }.distinct(), mode)
            assertEquals(listOf(red to 0.5), c.fills().map { it.color to it.alpha }.distinct(), "$mode: a line takes the colour of its element")
        }
        val own = calls("<p style='text-decoration:line-through;text-decoration-color:#ff000040'>word</p>")
        assertEquals(64 / 255.0, own.fills().single().alpha, 1e-6)
        assertEquals(1.0, own.glyphs().first().alpha)
    }

    @Test
    fun borders_and_current_colour() {
        for (mode in modes) {
            val c = calls("<div style='border:2pt solid rgba(255,0,0,0.25)'>word</div>", mode)
            assertEquals(4, c.fills().size, mode)
            assertTrue(c.fills().all { it.color == red && it.alpha == 0.25 }, mode)
        }
        val current = calls("<div style='color:rgba(255,0,0,0.5);border-top:2pt solid'>word</div>").fills().single()
        assertEquals(red to 0.5, current.color to current.alpha)
        val round = calls("<div style='border-radius:4pt;border:2pt solid rgba(255,0,0,0.25)'>word</div>").fills().single()
        assertEquals(0.25, round.alpha)
    }

    @Test
    fun transparent_paints_nothing_and_stays_in_the_text() {
        for (mode in modes) {
            val body = "<p style='color:transparent;text-decoration:underline'>secret</p><div style='border:2pt solid transparent'>word</div>"
            val c = calls(body, mode)
            assertTrue(c.glyphs().filter { "secret" in it.text }.all { it.alpha == 0.0 }, mode)
            assertTrue(c.fills().all { it.alpha == 0.0 }, mode)
            assertTrue("secret" in open(body, mode).pages[0].textContent().plainText, mode)
        }
    }

    @Test
    fun the_space_of_a_transparent_border_stays() {
        fun x(border: String) = calls("<div style='border:$border'>word</div>").glyphs().first().textToDevice.e
        assertEquals(x("9pt solid red"), x("9pt solid transparent"))
    }

    @Test
    fun list_markers_and_inherited_text() {
        val c = calls("<ul style='color:rgba(255,0,0,0.5)'><li>word <b>bold</b></li></ul>")
        assertTrue(c.glyphs().size >= 3)
        assertTrue(c.glyphs().all { it.color == red && it.alpha == 0.5 })
    }

    @Test
    fun an_opaque_colour_after_a_clear_one_is_opaque() {
        assertEquals(1.0, calls("<p style='color:transparent'><span style='color:red'>word</span></p>").glyphs().first().alpha)
    }

    @Test
    fun background_takes_current_colour() {
        val fill = calls("<div style='color:rgba(255,0,0,0.5);background-color:currentColor'>word</div>").fills().single()
        assertEquals(red to 0.5, fill.color to fill.alpha)
    }

    @Test
    fun emphasis_marks_keep_their_alpha() {
        val c = calls("<p style='text-emphasis:dot rgba(255,0,0,0.5)'>word</p>").glyphs()
        assertTrue(c.any { it.color == red && it.alpha == 0.5 })
        assertEquals(1.0, c.first { "word" in it.text }.alpha)
    }
}
