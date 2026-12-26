package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.toJpeg
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.svg.SvgOptions
import io.github.yuroyami.kitepdf.svg.SvgTextMode
import io.github.yuroyami.kitepdf.svg.toSvg
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfOutlineItem
import io.github.yuroyami.kitepdf.writer.PdfPageLabel
import io.github.yuroyami.kitepdf.writer.StandardFont
import io.github.yuroyami.kitepdf.xps.XpsDocument
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** One format saved as another (#1380), checked by opening the result. */
class ConvertToTest {

    private val targets = listOf(KiteDocFormat.Pdf, KiteDocFormat.Xps, KiteDocFormat.Cbz, KiteDocFormat.Epub, KiteDocFormat.Mobi)

    /** The targets for a source that is a PDF. */
    private val others = targets - KiteDocFormat.Pdf

    private fun linked(): PdfDocument = PdfDocument.open(
        PdfBuilder()
            .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "First page") }
            .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Second page") }
            .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Third page") }
            .link(KiteRectangle(72.0, 690.0, 200.0, 730.0), toPage = 2, top = 500.0, page = 0)
            .link(KiteRectangle(72.0, 600.0, 200.0, 630.0), uri = "https://example.com/", page = 0)
            .link(KiteRectangle(72.0, 690.0, 200.0, 730.0), toPage = 0, page = 2)
            .outline(listOf(PdfOutlineItem("One", 0, children = listOf(PdfOutlineItem("Two", 1, 400.0))), PdfOutlineItem("Three", 2)))
            .pageLabels(listOf(PdfPageLabel(0, PdfPageLabel.Style.LowercaseRoman), PdfPageLabel(1, PdfPageLabel.Style.Decimal, start = 1)))
            .setInfo(title = "A title", author = "Ada")
            .language("en-GB")
            .viewerPreferences(PdfViewerPreferences(direction = PdfViewerPreferences.ReadingDirection.RightToLeft))
            .build(),
    )

    private fun targetsOf(doc: KiteDocument, page: Int): List<Any?> = doc.pages[page].hyperlinks.map { link ->
        link.uri ?: (link.target ?: link.href?.let(doc::bookmarkOf))?.let { doc.pageIndexOf(doc.locate(it)) }
    }

    private val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"120\" height=\"80\"><rect width=\"60\" height=\"80\" fill=\"#c00\"/><text x=\"10\" y=\"40\">Kite</text></svg>".encodeToByteArray()

    @Test
    fun every_format_becomes_every_other() {
        val pdf = samplePdf()
        val comic = CbzBuilder().page(PdfDocument.open(pdf).pages[0].toJpeg()).build()
        val sources = listOf(
            pdf, sampleEpub(), comic, svg, KiteDoc.open(pdf).convertTo(KiteDocFormat.Xps),
        )
        for (bytes in sources) {
            val from = KiteDoc.formatOf(bytes)
            for (to in targets) {
                if (to == from) continue
                val source = KiteDoc.open(bytes)
                val result = source.convertTo(to) { if (from == KiteDocFormat.Epub) epub { fixedLayout = true } }
                assertEquals(to, KiteDoc.formatOf(result), "$from to $to")
                assertEquals(source.pageCount, KiteDoc.open(result).pageCount, "$from to $to")
            }
            if (from != KiteDocFormat.Svg) assertIs<SvgDocument>(KiteDoc.open(KiteDoc.open(bytes).convertTo(KiteDocFormat.Svg) { pages = listOf(0) }))
        }
    }

    @Test
    fun links_outline_labels_and_metadata_of_a_pdf_go_along() {
        val source = linked()
        for (to in listOf(KiteDocFormat.Xps, KiteDocFormat.Epub)) {
            val doc = KiteDoc.open(source.convertTo(to))
            assertEquals(listOf(2, "https://example.com/"), targetsOf(doc, 0), "$to")
            assertEquals(listOf(0), targetsOf(doc, 2), "$to")
            fun index(item: KiteOutlineItem) = item.pageIndex ?: item.target?.let { doc.pageIndexOf(doc.locate(it)) }
            assertEquals(listOf("One" to 0, "Three" to 2), doc.outline.map { it.title to index(it) }, "$to")
            assertEquals(listOf("Two" to 1), doc.outline[0].children.map { it.title to index(it) }, "$to")
            assertEquals("A title", doc.metadata.title, "$to")
            assertEquals(listOf("Ada"), doc.metadata.authors, "$to")
            assertEquals("en-GB", doc.metadata.language, "$to")
            assertContains(doc.pages[1].extractText(), "Second page", message = "$to")
        }
        val book = EpubDocument.open(source.convertTo(KiteDocFormat.Epub))
        assertTrue(book.isFixedLayout)
        assertTrue(book.metadata.rightToLeft)
        assertEquals(listOf("i", "1", "2"), book.pageList.map { it.label })
        val comic = CbzDocument.open(source.convertTo(KiteDocFormat.Cbz))
        assertEquals(true, comic.comicMetadata?.rightToLeft)
        assertEquals("A title", comic.comicMetadata?.title)
        assertEquals(listOf("Ada"), comic.comicMetadata?.writers)
        assertEquals(listOf<String?>("One", "Two", "Three"), comic.comicMetadata?.pages?.map { it.bookmark })
    }

    @Test
    fun an_xps_becomes_a_pdf_with_its_links_and_places() {
        val xps = XpsDocument.open(linked().convertTo(KiteDocFormat.Xps))
        val doc = PdfDocument.open(xps.convertTo(KiteDocFormat.Pdf))
        assertEquals(listOf(2, "https://example.com/"), targetsOf(doc, 0))
        val two = doc.outline[0].children[0]
        assertEquals(1, two.pageIndex)
        assertEquals(792.0 - 400.0, two.targetY!!, 1.0)
        assertEquals("Second page", doc.pages[1].extractText().trim())
    }

    @Test
    fun the_links_inside_a_book_lead_to_its_pages() {
        val html = "<html><body><p><a href=\"#end\">To the end</a></p><p style=\"page-break-before: always\">Middle</p><p id=\"end\" style=\"page-break-before: always\">End</p></body></html>"
        val book = EpubDocument.openHtml(html.encodeToByteArray())
        assertEquals(3, book.pageCount)
        for (to in listOf(KiteDocFormat.Pdf, KiteDocFormat.Xps, KiteDocFormat.Epub)) {
            val doc = KiteDoc.open(book.convertTo(to) { epub { fixedLayout = true } })
            assertEquals(listOf<Any?>(2), targetsOf(doc, 0), "$to")
        }
    }

    @Test
    fun a_range_drops_what_leads_out_of_it() {
        val doc = PdfDocument.open(XpsDocument.open(linked().convertTo(KiteDocFormat.Xps)).convertTo(KiteDocFormat.Pdf) { pages = 0..1 })
        assertEquals(2, doc.pageCount)
        assertEquals(listOf<Any?>("https://example.com/"), targetsOf(doc, 0))
        assertEquals(listOf("One"), doc.outline.map { it.title })
        assertFailsWith<IllegalArgumentException> { linked().convertTo(KiteDocFormat.Xps) { pages = 0..3 } }
    }

    @Test
    fun the_options_win_over_the_metadata() {
        val doc = PdfDocument.open(KiteDoc.open(sampleEpub()).convertTo(KiteDocFormat.Pdf) { title = "Mine"; authors = listOf("A", "B"); language = "fr"; rightToLeft = true })
        assertEquals("Mine", doc.metadata.title)
        assertEquals("fr", doc.metadata.language)
        assertTrue(doc.metadata.rightToLeft)
        assertContains(doc.metadata.authors.joinToString(), "B")
    }

    @Test
    fun a_book_is_laid_out_for_the_paper_with_page_numbers() {
        val text = (1..400).joinToString(" ") { "word$it" }
        val book = EpubDocument.openText(text.encodeToByteArray(), EpubSettings())
        fun pages(size: Double, paper: KitePaperSize) = PdfDocument.open(
            book.convertTo(KiteDocFormat.Pdf) { paperSize = paper; bookLayout = EpubSettings(fontSize = size, margin = 40.0); pageNumber = { index, count -> "${index + 1} of $count" } },
        )
        val small = pages(9.0, KitePaperSize.A5)
        val large = pages(20.0, KitePaperSize.A5)
        assertTrue(large.pageCount > small.pageCount)
        assertEquals(KitePaperSize.A5.width, small.pages[0].displayWidth, 0.01)
        assertEquals(KitePaperSize.A5.height, small.pages[0].displayHeight, 0.01)
        assertContains(large.pages[1].extractText(), "2 of ${large.pageCount}")
        val read = large.pages.joinToString(" ") { it.extractText() }
        assertTrue((1..400).all { "word$it" in read })
    }

    @Test
    fun a_fixed_page_is_fitted_on_paper_that_turns_with_it() {
        val doc = PdfDocument.open(SvgDocument.open(svg).convertTo(KiteDocFormat.Pdf) { paperSize = KitePaperSize.A4 })
        assertEquals(KitePaperSize.A4.height, doc.pages[0].displayWidth, 0.01)
        val twice = PdfDocument.open(SvgDocument.open(svg).convertTo(KiteDocFormat.Pdf) { scale = 2.0 })
        assertEquals(180.0, twice.pages[0].displayWidth, 1e-6)
        assertEquals(120.0, twice.pages[0].displayHeight, 1e-6)
    }

    @Test
    fun a_page_that_is_an_image_keeps_its_file() {
        val jpeg = SvgDocument.open(svg).pages[0].toJpeg(scale = 4.0)
        val pdf = CbzDocument.open(CbzBuilder().page(jpeg).build()).convertTo(KiteDocFormat.Pdf)
        val comic = CbzDocument.open(PdfDocument.open(pdf).convertTo(KiteDocFormat.Cbz) { images { width = 20 } })
        val again = assertIs<ByteArray>(ZipReader(PdfDocument.open(pdf).convertTo(KiteDocFormat.Cbz)).read("00001.jpg"))
        assertContentEquals(jpeg, again)
        assertEquals(360, comic.comicMetadata?.pages?.single()?.imageWidth)
        val drawn = CbzDocument.open(PdfDocument.open(pdf).convertTo(KiteDocFormat.Cbz) { images { width = 20; keepOriginals = false } })
        assertEquals(20, drawn.comicMetadata?.pages?.single()?.imageWidth)
    }

    @Test
    fun an_app_can_draw_the_images_itself() {
        val scales = ArrayList<Double>()
        val own = SvgDocument.open(svg).pages[0].toJpeg()
        val comic = PdfDocument.open(samplePdf()).convertTo(KiteDocFormat.Cbz) { images { dpi = 144.0; renderer = { _, scale -> scales += scale; own } } }
        assertEquals(listOf(2.0, 2.0), scales)
        assertContentEquals(own, ZipReader(comic).read("00002.jpg"))
    }

    @Test
    fun text_that_flows_becomes_a_book_that_flows() {
        val html = "<html><head><title>T</title></head><body><h1>Head</h1><p>Some text.</p></body></html>".encodeToByteArray()
        val book = EpubDocument.open(EpubDocument.openHtml(html).convertTo(KiteDocFormat.Epub) { title = "Mine"; language = "en" })
        assertTrue(!book.isFixedLayout)
        assertEquals("Mine", book.metadata.title)
        assertContains(book.pages.joinToString { it.extractText() }, "Some text.")
        val fixed = EpubDocument.open(EpubDocument.openHtml(html).convertTo(KiteDocFormat.Epub) { epub { fixedLayout = true } })
        assertTrue(fixed.isFixedLayout)
    }

    @Test
    fun a_format_does_not_become_itself() {
        fun message(block: () -> Unit) = assertFailsWith<IllegalArgumentException> { block() }.message.orEmpty()
        val pdf = PdfDocument.open(samplePdf())
        assertContains(message { pdf.convertTo(KiteDocFormat.Pdf) }, "PdfEditor")
        assertContains(message { XpsDocument.open(pdf.convertTo(KiteDocFormat.Xps)).convertTo(KiteDocFormat.Xps) }, "XpsEditor")
        assertContains(message { CbzDocument.open(pdf.convertTo(KiteDocFormat.Cbz)).convertTo(KiteDocFormat.Cbz) }, "CbzEditor")
        assertContains(message { SvgDocument.open(svg).convertTo(KiteDocFormat.Svg) }, "SvgEditor")
        assertContains(message { KiteDoc.open(sampleEpub()).convertTo(KiteDocFormat.Epub) }, "fixedLayout = true")
        assertContains(message { EpubDocument.open(pdf.convertTo(KiteDocFormat.Epub)).convertTo(KiteDocFormat.Epub) { epub { fixedLayout = true } } }, "EpubEditor")
        assertContains(message { pdf.convertTo(KiteDocFormat.Fb2) }, "does not write")
        assertContains(message { pdf.convertTo(KiteDocFormat.Svg) }, "one page")
        assertContains(message { pdf.convertTo(KiteDocFormat.Epub) { epub { fixedLayout = false } } }, "flows")
    }

    /** [document] with a page that fails. */
    private class Broken(private val document: KiteDocument, private val at: Int) : KiteDocument by document {
        override fun page(location: KiteLocation): KitePage {
            val page = document.page(location)
            return if (document.pageIndexOf(location) != at) page else object : KitePage by page {
                override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) = error("no paint left")
            }
        }
    }

    @Test
    fun a_page_that_fails_is_empty_and_the_others_go_on() {
        for (to in targets) {
            val out = ArrayList<Byte>()
            val seen = ArrayList<Int>()
            val heard = ArrayList<KiteConversionProblem>()
            val result = Broken(linked(), 1).convertTo(to, { bytes, offset, length -> for (i in offset until offset + length) out += bytes[i] }) {
                onProgress = { done, total -> assertEquals(3, total); seen += done }
                onProblem = heard::add
            }
            assertEquals(3, result.pageCount)
            assertEquals(listOf<Any?>(1, KiteConversionProblem.Kind.PageFailed), result.problems.single().let { listOf(it.pageIndex, it.kind) }, "$to")
            assertContains(result.problems.single().message, "no paint left")
            assertEquals(result.problems, heard)
            assertEquals(listOf(1, 2, 3), seen)
            val doc = KiteDoc.open(out.toByteArray())
            assertEquals(3, doc.pageCount, "$to")
            if (to != KiteDocFormat.Cbz) {
                assertEquals("", doc.pages[1].extractText().trim(), "$to")
                assertContains(doc.pages[2].extractText(), "Third page", message = "$to")
                assertEquals(612.0, doc.pages[1].displayWidth, 0.5, "$to")
            }
        }
    }

    @Test
    fun an_address_without_its_scheme_is_repaired_and_one_that_leads_nowhere_is_reported() {
        val box = KiteRectangle(72.0, 690.0, 200.0, 730.0)
        val source = PdfDocument.open(
            PdfBuilder().page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Links") }
                .link(box, uri = "www.example.com/a b").link(box, uri = "https://example.com/c d").link(box, uri = "notes.html").build(),
        )
        for (to in listOf(KiteDocFormat.Xps, KiteDocFormat.Epub)) {
            val heard = ArrayList<KiteConversionProblem>()
            val doc = KiteDoc.open(source.convertTo(to) { onProblem = heard::add })
            assertEquals(listOf<Any?>("http://www.example.com/a%20b", "https://example.com/c%20d"), targetsOf(doc, 0), "$to")
            assertEquals(listOf<Any?>(0, KiteConversionProblem.Kind.Changed), heard.single().let { listOf(it.pageIndex, it.kind) }, "$to")
            assertContains(heard.single().message, "notes.html")
        }
    }

    /** [document] with a first page whose links [fail], or which has one good link and one that fails when somebody asks where it leads. */
    private class BrokenLinks(private val document: KiteDocument, private val all: Boolean, private val fail: () -> Nothing) : KiteDocument by document {
        override fun page(location: KiteLocation): KitePage {
            val page = document.page(location)
            return if (document.pageIndexOf(location) != 0) page else object : KitePage by page {
                override val hyperlinks: List<KiteLink>
                    get() = if (all) fail() else page.hyperlinks.take(1) + KiteLink(page.hyperlinks[0].rect, target = page.hyperlinks[0].target, targetY = { fail() })
            }
        }
    }

    @Test
    fun a_link_that_fails_costs_neither_its_page_nor_the_other_links() {
        for (to in listOf(KiteDocFormat.Pdf, KiteDocFormat.Xps, KiteDocFormat.Epub)) for (all in listOf(true, false)) {
            val heard = ArrayList<KiteConversionProblem>()
            val doc = KiteDoc.open(BrokenLinks(linked(), all) { error("no such object") }.convertTo(to) { onProblem = heard::add })
            assertContains(doc.pages[0].extractText(), "First page", message = "$to")
            assertEquals(if (all) emptyList() else listOf<Any?>(2), targetsOf(doc, 0), "$to")
            assertEquals(listOf<Any?>(0, KiteConversionProblem.Kind.Changed), heard.single().let { listOf(it.pageIndex, it.kind) }, "$to")
            assertContains(heard.single().message, "no such object")
            assertFailsWith<CancellationException> { BrokenLinks(linked(), all) { throw CancellationException("enough") }.convertTo(to) }
        }
        val picture = KiteDoc.open(BrokenLinks(linked(), all = true) { error("no such object") }.convertTo(KiteDocFormat.Svg) { pages = listOf(0) })
        assertContains(picture.pages[0].extractText(), "First page")
    }

    /** A PDF of Arabic can call its glyphs by the forms that they have. Nobody types those in a search (#1412). */
    @Test
    fun the_letters_of_a_new_file_are_those_that_somebody_types() {
        val shape = KitePath.Builder().apply { moveTo(0.0, 0.0); lineTo(400.0, 0.0); lineTo(400.0, 500.0); lineTo(0.0, 500.0); close() }.build()
        // From left to right as they stand: meem, lam with alef, seen.
        val glyphs = listOf("\uFEE1", "\uFEFC", "\uFEB3").mapIndexed { i, text -> TextGlyph(i, 1, i + 1, text, 500.0, shape, isWordSpace = false) }
        val empty = SvgDocument.open("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"120\" height=\"80\"/>".encodeToByteArray())
        val source = object : KiteDocument by empty {
            override fun page(location: KiteLocation): KitePage {
                val page = empty.pages[0]
                return object : KitePage by page {
                    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) =
                        canvas.drawGlyphs(glyphs, 20.0, 1000, hasOutlines = true, FontSpec(KiteFontFamily.Serif, bold = false, italic = false), deviceCtm.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, 10.0, 40.0)), RgbColor(0.0, 0.0, 0.0))
                    override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix, cancellation: KiteCancellation) = renderTo(canvas, deviceCtm)
                }
            }
        }
        val salam = "\u0633\u0644\u0627\u0645"
        for (to in listOf(KiteDocFormat.Pdf, KiteDocFormat.Xps)) assertEquals(salam, KiteDoc.open(source.convertTo(to)).pages[0].extractText().trim(), "$to")
        assertContains(source.page(empty.locate(KiteBookmark.Page(0))).toSvg(SvgOptions(text = SvgTextMode.OutlinesWithText)).decodeToString(), ">$salam<")
    }

    /** A CSS pixel is 1/96 inch, so an SVG keeps its size on paper and does not grow from file to file (#1412). */
    @Test
    fun an_svg_keeps_its_size_through_every_format() {
        val image = SvgDocument.open(svg)
        fun size(doc: KiteDocument) = doc.pages[0].let { (it.displayWidth * it.pointsPerUnit).toInt() to (it.displayHeight * it.pointsPerUnit).toInt() }
        assertEquals(90 to 60, size(image))
        for (to in listOf(KiteDocFormat.Pdf, KiteDocFormat.Xps)) {
            val copy = KiteDoc.open(image.convertTo(to))
            assertEquals(90 to 60, size(copy), "$to")
            assertEquals(90 to 60, size(KiteDoc.open(copy.convertTo(KiteDocFormat.Svg))), "$to and back")
        }
        val again = SvgDocument.open(image.pages[0].toSvg())
        assertEquals(120.0, again.pages[0].displayWidth, 1e-3)
    }

    @Test
    fun a_letter_that_no_font_has_is_reported_with_its_page() {
        val image = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"100\" height=\"50\"><text y=\"20\">a\u6F22</text></svg>".encodeToByteArray()
        for (to in targets) {
            val result = SvgDocument.open(image).convertTo(to, { _, _, _ -> })
            val problem = result.problems.single()
            assertEquals(KiteConversionProblem.Kind.MissingLetter, problem.kind, "$to")
            assertEquals(0, problem.pageIndex, "$to")
            assertContains(problem.message, "\u6F22")
        }
    }

    @Test
    fun a_conversion_stops_between_two_pages() {
        for (to in others) {
            var done = 0
            assertFailsWith<CancellationException> {
                linked().convertTo(to) { onProgress = { n, _ -> done = n }; cancellation = KiteCancellation { done == 1 } }
            }
            assertEquals(1, done, "$to")
        }
    }

    @Test
    fun the_same_document_gives_the_same_bytes() {
        for (to in others) assertContentEquals(linked().convertTo(to), linked().convertTo(to), "$to")
    }
}
