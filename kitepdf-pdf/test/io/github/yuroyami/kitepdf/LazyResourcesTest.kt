package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteWarningSink
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An entry of a resource dictionary is read when an operator names it, and once (ISO 32000-1, 7.8.3).
 * Writers such as FPDF give all pages one dictionary of every font and image of the file (#1055, #1088).
 */
class LazyResourcesTest {

    private val pages = 6

    /** [pages] pages with one shared resource dictionary [resources]; page n draws [content] of n. The dictionary's objects start at [first]. */
    private fun shared(resources: String, objects: List<Any>, content: (Int) -> String): ByteArray = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Count $pages /Kids [${(0 until pages).joinToString(" ") { "${3 + it} 0 R" }}] /MediaBox [0 0 100 100] /Resources << $resources >> >>",
        ) + List(pages) { "<< /Type /Page /Parent 2 0 R /Contents ${3 + pages + it} 0 R >>" } +
            List(pages) { TestPdf.stream(content(it)) } + objects,
    )

    private val first = 3 + 2 * pages

    private fun PdfDocument.draw(page: Int) = RecordingCanvas().also { pages[page].renderTo(it, KiteMatrix.IDENTITY) }

    @Test
    fun a_page_parses_the_fonts_it_names_and_no_others() {
        val ttf = TestFonts.squareAndSpaceTtf()
        val fonts = List(pages) { i ->
            "<< /Type /Font /Subtype /TrueType /BaseFont /Font$i /FirstChar 65 /LastChar 65 /Widths [600] /Encoding /WinAnsiEncoding " +
                "/FontDescriptor << /Type /FontDescriptor /FontName /Font$i /Flags 32 /FontBBox [0 0 500 500] /ItalicAngle 0 /Ascent 500 " +
                "/Descent 0 /CapHeight 500 /StemV 80 /FontFile2 ${first + pages} 0 R >> >>"
        }
        val entries = (0 until pages).joinToString(" ") { "/F$it ${first + it} 0 R" }
        val pdf = shared("/Font << $entries >>", fonts + TestPdf.Stream("", ttf)) { "BT /F$it 20 Tf 10 10 Td (A) Tj ET" }

        val drawn = PdfDocument.open(pdf)
        assertTrue(drawn.draw(0).calls.any { it is RecordingCanvas.Call.Glyphs }, "page 1 draws its letter")
        assertEquals(1, drawn.fontParseCount, "page 1 names one font")
        repeat(2) { for (page in 0 until pages) drawn.draw(page) }
        assertEquals(pages, drawn.fontParseCount, "each font parses once for all renders")

        val read = PdfDocument.open(pdf)
        assertEquals("A", read.pages[0].extractText().trim())
        assertEquals(1, read.fontParseCount, "the text of page 1 needs one font")
    }

    private class CountingSource(private val bytes: ByteArray) : KiteByteSource {
        var fetched = 0L
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            fetched += n
            return n
        }
    }

    @Test
    fun a_page_reads_the_image_it_draws_and_no_others() {
        val side = 400
        val count = 60
        val images = List(count) { i ->
            TestPdf.Stream("/Type /XObject /Subtype /Image /Width $side /Height $side /ColorSpace /DeviceGray /BitsPerComponent 8", ByteArray(side * side) { i.toByte() })
        }
        val entries = (0 until count).joinToString(" ") { "/I$it ${first + it} 0 R" }
        val pdf = shared("/XObject << $entries >>", images) { "100 0 0 100 0 0 cm /I$it Do" }
        val source = CountingSource(pdf)
        val doc = PdfDocument.open(source)
        val opened = source.fetched
        assertEquals(1, doc.draw(0).calls.count { it is RecordingCanvas.Call.Image }, "page 1 draws its image")
        val drawn = source.fetched - opened
        // One image is 160 KB; all of them are 9.6 MB.
        assertTrue(drawn < 4L * side * side, "page 1 fetched $drawn bytes")
        assertEquals(1, doc.imageDecodeCount)
    }

    /** How often the colour space of the page is resolved: its lookup stream does not decode, and each resolve says so. */
    private fun resolvesFor(letters: Int, fontResources: String): Int {
        val space = "/ColorSpace << /Bad [/Indexed /DeviceRGB 1 7 0 R] >>"
        val pdf = smallPage(
            "BT /T 10 Tf 0 50 Td (${"a".repeat(letters)}) Tj ET", "/Font << /T 6 0 R >> $space",
            listOf(
                TestPdf.stream("1000 0 d0 /Bad cs 0 sc 0 0 500 500 re f"),
                type3Font(5, fontResources),
                TestPdf.stream("not zlib data", "/Filter /NoSuchFilter"),
            ),
        )
        var warnings = 0
        val before = KiteWarnings.sink
        KiteWarnings.sink = KiteWarningSink { if ("Indexed lookup" in it) warnings++ }
        try {
            val fills = TestPdf.calls(pdf).count { it is RecordingCanvas.Call.Fill }
            assertEquals(letters, fills, "each letter paints")
        } finally {
            KiteWarnings.sink = before
        }
        return warnings
    }

    @Test
    fun the_letters_of_a_type_3_font_share_one_set_of_resources() {
        for ((what, resources) in listOf(
            "the page's" to "",
            "its own" to "/Resources << /ColorSpace << /Bad [/Indexed /DeviceRGB 1 7 0 R] >> >>",
        )) {
            assertEquals(1, resolvesFor(1, resources), "one letter with $what resources")
            assertEquals(1, resolvesFor(100, resources), "a hundred letters with $what resources")
        }
    }

    @Test
    fun an_entry_that_no_operator_names_is_not_read() {
        var warnings = 0
        val before = KiteWarnings.sink
        KiteWarnings.sink = KiteWarningSink { if ("Indexed lookup" in it) warnings++ }
        try {
            val calls = TestPdf.calls(smallPage(
                "1 0 0 rg 0 0 10 10 re f", "/ColorSpace << /Bad [/Indexed /DeviceRGB 1 5 0 R] >>",
                listOf(TestPdf.stream("not zlib data", "/Filter /NoSuchFilter")),
            ))
            assertEquals(1, calls.count { it is RecordingCanvas.Call.Fill })
        } finally {
            KiteWarnings.sink = before
        }
        assertEquals(0, warnings)
    }
}
