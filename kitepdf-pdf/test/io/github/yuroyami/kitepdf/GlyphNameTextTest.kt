package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals

/** The text of a simple font's codes from its glyph names (ISO 32000-1, 9.10.2; Adobe Glyph List Specification, 2; #1122). */
class GlyphNameTextTest {

    private fun textOf(name: String): String {
        val font = RawPdf.obj(6, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding << /Type /Encoding /Differences [65 /$name] >> >>")
        val pdf = RawPdf.page("BT /H 12 Tf 72 700 Td (A) Tj ET".encodeToByteArray(), resources = "<< /Font << /H 6 0 R >> >>", extra = listOf(font))
        return KitePDF.open(pdf).pages[0].extractText().trim()
    }

    @Test
    fun a_name_gives_the_text_of_its_parts() {
        val names = mapOf(
            "uni0416" to "\u0416", "f_f_i" to "ffi", "a.sc" to "a", "one.oldstyle" to "1", "u1F600" to "\uD83D\uDE00",
            "uni00660069" to "fi", "T_h" to "Th", "Eacute.sc" to "\u00C9", "fi" to "fi",
            // Not a name of the list, so the code is all there is. Lower-case digits after a single u make a word.
            "foo" to "A", "udead" to "A", "uniD83D" to "A",
        )
        for ((name, text) in names) assertEquals(text, textOf(name), name)
    }
}
