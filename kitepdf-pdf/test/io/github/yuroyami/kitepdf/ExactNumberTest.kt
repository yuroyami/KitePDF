package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.parser.Parser
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfObjectWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A number that an edit does not change goes out with its value (ISO 32000-1, 7.3.3; #1106). */
class ExactNumberTest {

    private val content = "q 0.0000123456 0 0 0.0000123456 0 0 cm 1 0 0 rg 32400207 32400207 8100052 8100052 re f Q\n" +
        "q 0.0000001 0 0 0.0000001 0 0 cm 0 0 1 rg 1000000000 1000000000 1000000000 1000000000 re f Q /Fm Do"

    private val doc = PdfDocument.open(
        TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /XObject << /Fm 5 0 R >> >> >>",
                TestPdf.stream(content),
                TestPdf.stream("0 0 1 1 re f", "/Type /XObject /Subtype /Form /BBox [0 0 1 1] /Matrix [0.0000123456 0 0 0.0000123456 0.3333333333333333 1234567.875]"),
            ),
        ),
    )

    private fun value(o: PdfObject): Any = when (o) {
        is PdfInt -> o.value.toDouble()
        is PdfReal -> o.value
        else -> o
    }

    private fun operands(doc: PdfDocument): List<List<Any>> =
        ContentStreamParser.parse(doc.pages[0].contentBytes).map { op -> op.operands.map(::value) + op.operator }

    @Test
    fun an_edit_keeps_the_numbers_of_the_content() {
        val before = operands(doc)
        assertEquals(before, operands(PdfDocument.open(doc.edit().apply { editPageContent(doc.pages[0]) { it } }.saveRewritten())))
        val redacted = PdfDocument.open(doc.edit().apply { redactRegion(doc.pages[0], KiteRectangle(0.0, 780.0, 5.0, 785.0)) }.saveRewritten())
        assertTrue(operands(redacted).containsAll(before), "${operands(redacted)}")
    }

    @Test
    fun a_rewrite_keeps_the_matrix_of_a_form() {
        val saved = PdfDocument.open(doc.edit().saveRewritten())
        val form = saved.pages[0].resources!!.getDict("XObject", saved)!!["Fm"]!!.resolve(saved) as PdfStream
        assertEquals(
            listOf<Any>(0.0000123456, 0.0, 0.0, 0.0000123456, 0.3333333333333333, 1234567.875),
            form.dict.getArray("Matrix", saved)!!.map(::value),
        )
    }

    @Test
    fun every_number_reads_back_and_none_has_an_exponent() {
        val numbers = listOf(1e-7, 1.5e-7, 0.1, 1.0 / 3.0, 123456.789, 1e12, 1.25e15, 1e20, 1.0e-20, 5e-324, 1.7976931348623157e308, 100.0, 0.30000000000000004)
        for (d in numbers.flatMap { listOf(it, -it) }) {
            val text = PdfObjectWriter.formatReal(d)
            assertTrue(text.all { it in "-.0123456789" }, text)
            assertEquals(d, value(Parser(text.encodeToByteArray()).readObject()), text)
        }
        assertEquals("0.0000001", PdfObjectWriter.formatReal(1e-7))
        assertEquals("0.0000123456", PdfObjectWriter.formatReal(0.0000123456))
        assertEquals("1000000000000", PdfObjectWriter.formatReal(1e12))
    }

    @Test
    fun the_builder_writes_a_small_factor_and_rounds_what_it_computes() {
        val built = PdfDocument.open(PdfBuilder().page { transform(0.0000004, 0.0, 0.0, 0.0000004, 0.0, 0.0); rectangle(100.0 / 3.0, 0.1 + 0.2, 6.1e-17, 1.0); fill() }.build())
        val text = built.pages[0].contentBytes.decodeToString()
        assertTrue("0.0000004 0 0 0.0000004 0 0 cm" in text, text)
        assertTrue("33.333333 0.3 0 1 re" in text, text)
    }
}
