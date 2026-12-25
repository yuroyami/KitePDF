package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.core.*
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.encodePng
import io.github.yuroyami.kitepdf.core.render.toRgbaBytes
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.text.*
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.StandardFont
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One call for a page of any format: its image, its text and the search (#1387). The two star
 * imports are on purpose: an app that has both must not find `search` ambiguous.
 */
class AnyPageTest {

    private val blue = 0x0000FF

    private fun pdf() = PdfBuilder()
        .page(200.0, 100.0) {
            setFillRgb(0.0, 0.0, 1.0).rectangle(0.0, 0.0, 100.0, 50.0).fill()
            setFillGray(0.0).text(StandardFont.Helvetica, 20.0, 110.0, 70.0, "Whale one")
        }
        .page(200.0, 100.0) { text(StandardFont.Helvetica, 20.0, 10.0, 70.0, "whale and WHALE") }
        .build()

    private fun epub(): ByteArray {
        val container = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="p.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/><item id="b" href="b.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>"""
        fun chapter(body: String) = """<html xmlns="http://www.w3.org/1999/xhtml"><body style="margin:0">$body</body></html>""".encodeToByteArray()
        return storedZip(
            listOf(
                "mimetype" to "application/epub+zip".encodeToByteArray(),
                "META-INF/container.xml" to container.encodeToByteArray(),
                "p.opf" to opf.encodeToByteArray(),
                "a.xhtml" to chapter("""<div style="background:#0000ff;height:100pt"></div><p>The whale</p><p style="page-break-before:always">no hit</p>"""),
                "b.xhtml" to chapter("<p>Whale after whale</p>"),
            ),
        )
    }

    private fun svg() = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100"><rect y="50" width="100" height="50" fill="#00f"/><text x="110" y="30" font-size="20" font-family="sans-serif">Whale one</text></svg>""".encodeToByteArray()

    private fun cbz(): ByteArray {
        val picture = KiteRaster(200, 100)
        for (y in 0 until 100) for (x in 0 until 200) picture.pixels[y * 200 + x] = 0xFF000000.toInt() or (if (x < 100 && y >= 50) blue else 0xFFFFFF)
        return CbzBuilder().page(picture.encodePng()).build()
    }

    private fun xps(): ByteArray {
        val ns = "http://schemas.microsoft.com/xps/2005/06"
        return storedZip(
            listOf(
                "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="r" Type="$ns/fixedrepresentation" Target="/s.fdseq"/></Relationships>""",
                "s.fdseq" to """<FixedDocumentSequence xmlns="$ns"><DocumentReference Source="/d.fdoc"/></FixedDocumentSequence>""",
                "d.fdoc" to """<FixedDocument xmlns="$ns"><PageContent Source="/1.fpage"/></FixedDocument>""",
                // 96 units to the inch, so 400 by 200 units are 300 by 150 points.
                "1.fpage" to """<FixedPage xmlns="$ns" Width="400" Height="200" xml:lang="en"><Path Data="M 0,100 L 200,100 200,200 0,200 Z" Fill="#0000FF"/><Glyphs FontUri="/f.ttf" FontRenderingEmSize="30" OriginX="220" OriginY="60" UnicodeString="Whale one" Fill="#000000"/></FixedPage>""",
            ).map { it.first to it.second.encodeToByteArray() },
        )
    }

    /** The page as a PNG at twice its size, read back. */
    private class Read(page: KitePage) {
        private val image = checkNotNull(KiteImageData.fromEncodedImage(page.toPng(scale = 2.0)))
        private val rgba = checkNotNull(image.toRgbaBytes())
        val size = image.width to image.height
        operator fun get(x: Int, y: Int): Int = (0..2).fold(0) { sum, i -> sum shl 8 or (rgba[(y * image.width + x) * 4 + i].toInt() and 255) }
        fun ink(xs: IntRange, ys: IntRange): Int = ys.sumOf { y -> xs.count { x -> this[x, y] and 0xFF < 100 } }
    }

    private fun assertNear(expected: Int, actual: Int, what: String) = assertTrue(
        listOf(0, 8, 16).all { abs((expected shr it and 255) - (actual shr it and 255)) <= 2 }, "$what: ${actual.toString(16)}",
    )

    @Test
    fun a_page_of_each_format_is_a_png_of_the_expected_size_and_pixels() {
        val sizes = mapOf("pdf" to (400 to 200), "svg" to (300 to 150), "cbz" to (400 to 200), "xps" to (600 to 300))
        for ((name, bytes) in listOf("pdf" to pdf(), "svg" to svg(), "cbz" to cbz(), "xps" to xps())) {
            val png = Read(KiteDoc.open(bytes).pages[0])
            assertEquals(sizes[name], png.size, name)
            val (w, h) = png.size
            // Blue in the lower left quarter, white in the lower right one.
            assertNear(blue, png[w / 4, h * 3 / 4], "$name, blue")
            assertNear(0xFFFFFF, png[w * 3 / 4, h * 3 / 4], "$name, white")
            assertNear(0xFFFFFF, png[w / 4, h / 4], "$name, the paper")
            // The text of the PDF and of the SVG has no font in the file, so it comes from the bundled face.
            if (name == "pdf" || name == "svg") assertTrue(png.ink(w / 2 until w, 0 until h / 2) > 300, "$name draws its text")
        }
        val book = Read(KiteDoc.open(epub()).pages[0])
        assertEquals(800 to 1280, book.size)
        assertNear(blue, book[400, 100 + 72], "epub, blue")
        assertNear(0xFFFFFF, book[400, 1000], "epub, the paper")
        assertTrue(book.ink(72 until 400, 280 until 400) > 300, "epub draws its text")
    }

    @Test
    fun a_search_of_any_document_is_a_search_page_by_page() {
        for ((name, bytes, count) in listOf(Triple("pdf", pdf(), 3), Triple("svg", svg(), 1), Triple("xps", xps(), 1), Triple("epub", epub(), 3), Triple("cbz", cbz(), 0))) {
            val document: KiteDocument = KiteDoc.open(bytes)
            val expected = document.pages.flatMapIndexed { i, page ->
                page.textContent()?.search("whale", KiteSearchOptions(), i, document.locationOf(i)) ?: emptyList()
            }
            assertEquals(count, expected.size, name)
            assertEquals(expected.map(::describe), document.search("whale").map(::describe).toList(), name)
        }
    }

    @Test
    fun the_search_of_a_pdf_and_of_a_book_gives_the_hits_of_their_own_search() {
        val pdf: PdfDocument = PdfDocument.open(pdf())
        val book: EpubDocument = EpubDocument.open(epub())
        // Each of these three calls has one candidate that fits best, with both packages imported whole.
        val inPdf = pdf.search("whale").map(::describe).toList()
        val inBook = book.search("whale").map(::describe).toList()
        assertEquals(inPdf, (pdf as KiteDocument).search("whale").map(::describe).toList())
        assertEquals(inBook, (book as KiteDocument).search("whale").map(::describe).toList())
        val exact = KiteSearchOptions(ignoreCase = false, wholeWord = true)
        assertEquals(pdf.search("whale", exact).map(::describe).toList(), (pdf as KiteDocument).search("whale", exact).map(::describe).toList())
        assertEquals(book.search("whale", exact).map(::describe).toList(), (book as KiteDocument).search("whale", exact).map(::describe).toList())
        assertEquals(1, pdf.search("whale", ignoreCase = false).count())
    }

    @Test
    fun a_page_of_any_format_gives_its_text() {
        fun text(bytes: ByteArray) = KiteDoc.open(bytes).pages[0].extractText().trim()
        assertEquals("Whale one", text(pdf()))
        assertEquals("Whale one", text(svg()))
        assertEquals("Whale one", text(xps()))
        assertEquals("The whale", text(epub()))
        assertEquals("", text(cbz()))
    }

    private fun describe(hit: KiteSearchHit): String =
        "${hit.pageIndex} ${hit.location} ${hit.text} ${hit.quads.map { listOf(it.left, it.bottom, it.right, it.top) }}"
}
