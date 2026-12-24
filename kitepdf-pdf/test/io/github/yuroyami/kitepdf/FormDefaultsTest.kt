package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A field that is drawn without an appearance stream takes its text style from the form: the /DA and
 * /Q of /AcroForm are the defaults of its fields (ISO 32000-1, 12.7.2, Table 218), and the font that
 * /DA names is in its /DR (12.7.3.3, #1071).
 */
class FormDefaultsTest {

    private val da = "/DA (1 0 0 rg /F 30 Tf)"

    /** A text field of 80 by 40 points with the value Hi and no /AP, with [entries] of its own and [form] in /AcroForm. */
    private fun pdf(form: String, entries: String = "", font: String = "Helvetica", type: String = "/FT /Tx /V (Hi)", encoding: String = "/Encoding /WinAnsiEncoding") = smallPage(
        "", pageEntries = "/Annots [5 0 R]",
        catalogEntries = "/AcroForm << /Fields [5 0 R] /DR << /Font << /F 6 0 R >> >> $form >>",
        extra = listOf(
            "<< /Type /Annot /Subtype /Widget $type /T (a) /Rect [10 30 90 70] /F 4 $entries >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /$font $encoding >>",
        ),
    )

    private fun raster(pdf: ByteArray): KiteRaster = RasterPage(pdf).raster

    /** The points of the page that the text marks, as the left and the right end of its red ink. */
    private fun inkSpan(raster: KiteRaster): Pair<Int, Int> {
        val columns = (0 until raster.width).filter { x -> (0 until raster.height).any { y -> raster[x, y] and 0xFFFF < 0x8080 } }
        assertTrue(columns.isNotEmpty(), "the value shows in red")
        return columns.first() / 2 to columns.last() / 2
    }

    @Test
    fun the_style_of_the_form_is_the_style_of_a_field_without_its_own() {
        for (type in listOf("/FT /Tx /V (Hi)", "/FT /Ch /Ff 131072 /Opt [(Hi) (Ho)] /V (Hi)", "/FT /Ch /Opt [(Hi) (Ho)] /V (Hi)")) {
            for (needs in listOf("", "/NeedAppearances true")) for (q in 0..2) {
                val fromForm = raster(pdf("$needs $da /Q $q", type = type))
                val fromField = raster(pdf(needs, "$da /Q $q", type = type))
                assertContentEquals(fromField.pixels, fromForm.pixels, "$type, '$needs', /Q $q")
                inkSpan(fromForm)
            }
        }
    }

    @Test
    fun the_quadding_of_the_form_moves_the_value() {
        val spans = (0..2).map { inkSpan(raster(pdf("$da /Q $it"))) }
        assertTrue(spans[0].first < 20 && spans[1].first in 25..45 && spans[2].second in 80..90, "$spans")
    }

    @Test
    fun a_field_keeps_its_own_style() {
        val own = raster(pdf("/DA (0 0 1 rg /F 8 Tf) /Q 2", "$da /Q 0"))
        assertContentEquals(raster(pdf("", "$da /Q 0")).pixels, own.pixels)
    }

    @Test
    fun the_value_draws_in_the_font_of_the_form() {
        for (needs in listOf("", "/NeedAppearances true")) for (encoding in listOf("/Encoding /WinAnsiEncoding", "")) {
            // Times gives H 722 and i 278 units, Helvetica 722 and 222 (the Adobe metrics of the standard 14 fonts).
            val canvas = RecordingCanvas()
            PdfDocument.open(pdf("$needs $da", font = "Times-Roman", encoding = encoding)).pages[0].renderTo(canvas)
            val glyphs = canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
            assertEquals(listOf(722.0, 278.0), glyphs.glyphs.map { it.advanceWidth }, "'$needs', '$encoding'")
            // Right-aligned text ends at the same place only when it is measured in its own font.
            val times = inkSpan(raster(pdf("$needs $da /Q 2", font = "Times-Roman", encoding = encoding)))
            assertTrue(times.second in 84..90, "$times")
        }
    }

    @Test
    fun a_flattened_field_shows_the_same() {
        val doc = PdfDocument.open(pdf("/NeedAppearances true $da /Q 1", font = "Times-Roman"))
        val shown = raster(pdf("/NeedAppearances true $da /Q 1", font = "Times-Roman"))
        assertContentEquals(shown.pixels, raster(doc.edit().apply { flatten() }.saveRewritten()).pixels)
    }
}
