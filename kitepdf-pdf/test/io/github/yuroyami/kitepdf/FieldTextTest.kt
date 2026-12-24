package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Where [PdfPage.fieldText] says the letters of a text field are (#1305). */
class FieldTextTest {

    /** A page with one text field with [entries], in [rect]. [extra] is a last object, number 5. */
    private fun page(entries: String, rect: String = "20 100 220 120", extra: String = "null"): PdfPage {
        val bodies = listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 200] /Annots [4 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (f) /Rect [$rect] /DA (/Helv 10 Tf 1 0 0 rg) $entries >>",
            extra,
        )
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = bodies.mapIndexed { i, body -> out.length.also { out.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 ${bodies.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) out.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        out.append("trailer\n<< /Size ${bodies.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(out.toString().encodeToByteArray()).pages[0]
    }

    private fun PdfPage.layout(text: String, state: PdfFormState? = null) = assertNotNull(fieldText(visibleWidgets().single(), text, state))

    /** A tap on the caret of each offset gives that offset back, but for those that share a place with the one before. */
    private fun assertRoundTrip(layout: PdfFieldText) {
        var last = Double.NaN to Double.NaN
        for (offset in 0..layout.text.length) {
            val caret = layout.caretAt(offset)
            val place = (caret.left + caret.right) / 2 to (caret.bottom + caret.top) / 2
            if (place != last) assertEquals(offset, layout.offsetAt(place.first, place.second), "the caret of $offset in \"${layout.text}\" at $caret")
            last = place
        }
    }

    @Test
    fun a_line_has_a_caret_at_each_letter() {
        val layout = page("/V (abc def)").layout("abc def")
        // Helvetica: a, b, d and e are 556, c is 500, f and the space 278. The text starts one point inside the widget.
        val widths = listOf(556, 556, 500, 278, 556, 556, 278)
        for (offset in 0..7) assertEquals(21.0 + widths.take(offset).sum() * 0.01, layout.caretAt(offset).left, 0.01, "caret $offset")
        assertRoundTrip(layout)
        assertEquals(0, layout.offsetAt(0.0, 110.0))
        assertEquals(7, layout.offsetAt(200.0, 110.0))
        val caret = layout.caretAt(0)
        assertEquals(10.0, caret.top - caret.bottom, 0.01)
        assertTrue(caret.bottom >= 100.0 && caret.top <= 120.0, "$caret")
        val box = layout.boxesOf(2, 5).single()
        assertEquals(layout.caretAt(2).left, box.left)
        assertEquals(layout.caretAt(5).left, box.right)
        assertEquals(1.0, layout.color.r)
    }

    @Test
    fun the_alignment_moves_the_carets() {
        for ((q, start) in listOf(0 to 21.0, 1 to 120.0 - 16.12 / 2, 2 to 219.0 - 16.12)) {
            val page = page("/Q $q")
            assertEquals(start, page.layout("abc").caretAt(0).left, 0.01)
            assertRoundTrip(page.layout("abc"))
            assertEquals(listOf(21.0, 120.0, 219.0)[q], page.layout("").caretAt(0).left, 0.01, "an empty field")
        }
        // A space at the end of the line has a place of its own, although nothing draws it.
        val typed = page("").layout("ab  ")
        assertEquals(typed.caretAt(2).left + 5.56, typed.caretAt(4).left, 0.01)
        assertRoundTrip(typed)
    }

    @Test
    fun lines_of_a_field_with_several_lines() {
        val page = page("/Ff 4096", rect = "20 20 220 180")
        for (text in listOf("ab\n\ncd", "ab\r\n\r\ncd", "\n\nab", "ab\n\n", "\n", "  ab\n  cd\n \nx", "ab cd ".repeat(40))) {
            val layout = page.layout(text)
            assertRoundTrip(layout)
            val tops = (0..text.length).map { layout.caretAt(it).top }
            assertEquals(tops.sortedDescending(), tops, "a later letter of \"$text\" is not lower")
            assertEquals(178.0 + 0.5, tops.first(), 1.0, "the first line of \"$text\"")
        }
        val blank = page.layout("ab\n\ncd")
        assertEquals(blank.caretAt(3).top, (blank.caretAt(0).top + blank.caretAt(4).top) / 2, 0.01)
        assertEquals(21.0, blank.caretAt(3).left, 0.01)
        assertEquals(2, blank.boxesOf(0, 6).size)
        assertEquals(blank.caretAt(1).top - 11.5, page.layout("ab\n").caretAt(3).top, 0.01)
    }

    @Test
    fun a_password_a_comb_and_a_turned_widget() {
        val password = page("/Ff 8192").layout("a\uD83D\uDE00c")
        val canvas = RecordingCanvas()
        password.renderTo(canvas, KiteMatrix.IDENTITY)
        assertEquals("***", canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().joinToString("") { c -> c.glyphs.joinToString("") { it.text } })
        assertEquals(listOf(21.0, 24.89, 28.78, 32.67), listOf(0, 1, 3, 4).map { password.caretAt(it).left }.map { kotlin.math.round(it * 100) / 100 })
        assertEquals(1, password.offsetAt(26.0, 110.0))

        // Ten cells of 20 points, a letter in the middle of each.
        val comb = page("/Ff 16777216 /MaxLen 10").layout("abc")
        assertEquals(20.0 + 20.0 + (20.0 - 5.56) / 2, comb.caretAt(1).left, 0.01)
        assertEquals(2, comb.offsetAt(65.0, 110.0))

        for (turn in listOf(90, 180, 270)) {
            val turned = page("/MK << /R $turn >>", rect = "20 20 220 180").layout("abc")
            assertRoundTrip(turned)
            val (first, last) = turned.caretAt(0) to turned.caretAt(3)
            when (turn) {
                90 -> assertTrue(last.bottom > first.bottom + 15 && last.left == first.left, "$first $last")
                180 -> assertTrue(last.left < first.left - 15 && last.bottom == first.bottom, "$first $last")
                else -> assertTrue(last.bottom < first.bottom - 15 && last.left == first.left, "$first $last")
            }
        }
    }

    /** The appearance of the file stays while it shows the value, and gives the places. After a key, the field draws the value. */
    @Test
    fun the_appearance_of_the_file_gives_the_places_while_it_shows_the_value() {
        val content = "/Tx BMC BT /F 20 Tf 50 5 Td (abc) Tj ET EMC"
        val form = "<< /Type /XObject /Subtype /Form /BBox [0 0 200 20] /Length ${content.length} " +
            "/Resources << /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >> >> >> >>\nstream\n$content\nendstream"
        val page = page("/V (abc) /AP << /N 5 0 R >>", extra = form)
        assertEquals(70.0, page.layout("abc").caretAt(0).left, 0.01)
        assertEquals(70.0 + 11.12, page.layout("abc").caretAt(1).left, 0.01)
        assertRoundTrip(page.layout("abc"))
        assertEquals(21.0, page.layout("abcd").caretAt(0).left, 0.01)
    }

    @Test
    fun a_field_that_shows_no_text_has_no_layout() {
        assertNull(page("/F 2").let { page -> page.fieldText(PdfWidgetHit(page.internalDocument.formFields.single(), page.internalDocument.formFields.single().widgets.single(), 0), "a") })
        // The caret of a value that is longer than its box stays in the box.
        val long = page("").layout("w".repeat(500))
        assertEquals(220.0, long.caretAt(500).right)
        // Letters that the font lacks still have a place each.
        assertRoundTrip(page("").layout("\u4E00\u4E01a"))
    }

    @Test
    fun a_long_value_lays_out_in_time() {
        val page = page("/Ff 4096", rect = "20 20 220 180")
        for (text in listOf("word ".repeat(40_000), "\n".repeat(200_000), "w".repeat(200_000))) {
            val start = TimeSource.Monotonic.markNow()
            val layout = page.layout(text)
            layout.caretAt(text.length)
            layout.offsetAt(100.0, 30.0)
            layout.boxesOf(0, text.length)
            assertTrue(start.elapsedNow() < 20.seconds, "a value of ${text.length} characters took ${start.elapsedNow()}")
        }
    }
}
