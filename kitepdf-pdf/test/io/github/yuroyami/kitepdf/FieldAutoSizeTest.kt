package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.filters.FilterChain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A field whose /DA has size 0 takes the size at which its value fits (ISO 32000-1, 12.7.3.3; #1089). */
class FieldAutoSizeTest {

    private val long = "This is a rather long value for an auto sized field that must shrink to fit ENDMARK"
    private val words = (1..30).joinToString(" ") { "word$it" }

    /** A document whose field "F" has the box [width] by [height], [flags], the size [size] and the value [value]. */
    private fun form(width: Int, height: Int, flags: Int = 0, size: Int = 0, value: String = "") = PdfDocument.open(
        TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 400] /Annots [4 0 R] >>",
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T (F) /F 4 /Ff $flags /Rect [100 100 ${100 + width} ${100 + height}] /DA (/Helv $size Tf 0 g) /V ($value) >>",
            ),
        ),
    )

    private fun filled(doc: PdfDocument, value: String) =
        PdfDocument.open(doc.edit().apply { setTextFieldValue(doc.formField("F")!!, value) }.saveIncremental())

    private fun sizeOf(doc: PdfDocument): Double {
        val content = FilterChain.decode(doc.pages[0].annotations.single().appearanceStream!!).decodeToString()
        return Regex("(\\S+) Tf").find(content)!!.groupValues[1].toDouble()
    }

    /** The right edge of the text that the page shows, its annotations too. */
    private fun rightEdge(doc: PdfDocument): Double = doc.pages[0].structuredText.blocks.maxOf { it.bounds.right }

    @Test
    fun a_long_value_shrinks_to_the_width_of_the_field() {
        val doc = filled(form(200, 20), long)
        assertTrue(sizeOf(doc) in 5.0..5.8, "${sizeOf(doc)}")
        val flat = PdfDocument.open(doc.edit().apply { flatten() }.saveRewritten())
        assertTrue("ENDMARK" in flat.pages[0].extractText())
        assertTrue(rightEdge(flat) <= 298.5, "${rightEdge(flat)}")
    }

    @Test
    fun a_field_with_no_appearance_draws_at_the_same_size() {
        val flat = PdfDocument.open(form(200, 20, value = long).edit().apply { flatten() }.saveRewritten())
        assertTrue(rightEdge(flat) in 290.0..299.5, "${rightEdge(flat)}")
    }

    @Test
    fun a_short_value_and_a_size_of_its_own_stay() {
        assertEquals(12.0, sizeOf(filled(form(200, 20), "Short")))
        assertEquals(8.0, sizeOf(filled(form(200, 10), "Short")))
        assertEquals(11.0, sizeOf(filled(form(200, 20, size = 11), long)))
    }

    @Test
    fun a_field_of_several_lines_shrinks_until_its_lines_fit() {
        val multiline = 1 shl 12
        val doc = filled(form(200, 44, multiline), words)
        val size = sizeOf(doc)
        assertTrue(size in 4.0..11.5, "$size")
        val content = FilterChain.decode(doc.pages[0].annotations.single().appearanceStream!!).decodeToString()
        assertTrue("word30" in content, content)
        val lowest = Regex("1 0 0 1 \\S+ (\\S+) Tm").findAll(content).minOf { it.groupValues[1].toDouble() }
        assertTrue(lowest >= 1.0, "$lowest")
        assertEquals(12.0, sizeOf(filled(form(200, 44, multiline), "one two")))
    }

    @Test
    fun a_word_wider_than_the_box_breaks_and_is_not_shrunk_to_one_line() {
        val multiline = 1 shl 12
        val doc = filled(form(200, 60, multiline), "x".repeat(120) + "END")
        assertTrue(sizeOf(doc) > 6.0, "${sizeOf(doc)}")
        val flat = PdfDocument.open(doc.edit().apply { flatten() }.saveRewritten())
        assertTrue("END" in flat.pages[0].extractText().filter { !it.isWhitespace() })
        assertTrue(rightEdge(flat) <= 298.5, "${rightEdge(flat)}")
        val fixed = filled(form(100, 60, multiline, size = 10), "W".repeat(30))
        assertTrue(FilterChain.decode(fixed.pages[0].annotations.single().appearanceStream!!).decodeToString().split(" Tj").size > 3)
    }
}
