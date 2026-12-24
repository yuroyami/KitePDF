package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.PageLayout
import io.github.yuroyami.kitepdf.PageMode
import io.github.yuroyami.kitepdf.PdfAnnotation
import io.github.yuroyami.kitepdf.PdfDestination
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.KiteFontFamily
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pages of other documents and drawings of an app as pages of a PDF (#1380). */
class PdfCanvasTest {

    private fun box(x: Double, y: Double, w: Double, h: Double): KitePath =
        KitePath.Builder().apply { moveTo(x, y); lineTo(x + w, y); lineTo(x + w, y + h); lineTo(x, y + h); close() }.build()

    private val red = RgbColor(1.0, 0.0, 0.0)

    private fun KiteCanvas.write(text: String, x: Double, y: Double, ctm: KiteMatrix) {
        val glyphs = text.map { TextGlyph(0, 1, -1, it.toString(), 500.0, null, isWordSpace = it == ' ') }
        drawGlyphs(glyphs, 12.0, 1000, false, FontSpec(KiteFontFamily.SansSerif, bold = false, italic = false, name = "Helvetica"), ctm.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, x, y)), red, 1.0, KiteBlendMode.Normal)
    }

    /** A page that is not of a PDF: a red box at the top left, a word, and [hyperlinks]. */
    private inner class Sheet(
        override val displayWidth: Double = 200.0,
        override val displayHeight: Double = 100.0,
        override val hyperlinks: List<KiteLink> = emptyList(),
    ) : KitePage {
        var drawn = 0
        override fun displayToDeviceBase(): KiteMatrix = KiteMatrix.IDENTITY
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {
            drawn++
            canvas.fillPath(box(0.0, 0.0, 20.0, 10.0), deviceCtm, red, evenOdd = false)
            canvas.write("Hello", 50.0, 50.0, deviceCtm)
        }
    }

    private fun content(pdf: ByteArray, page: Int = 0): String =
        PdfDocument.open(pdf).pages[page].contentBytes.decodeToString()

    private fun forms(doc: PdfDocument): Int = doc.xref.keys.count { n ->
        (doc.resolve(PdfReference(n, 0)) as? PdfStream)?.dict?.getName("Subtype") == "Form"
    }

    @Test
    fun a_page_keeps_its_size_and_its_text() {
        val pdf = PdfBuilder().addPage(Sheet()).build()
        val page = PdfDocument.open(pdf).pages.single()
        assertEquals(200.0 to 100.0, page.displayWidth to page.displayHeight)
        assertEquals("Hello", page.extractText().trim())
        assertTrue("0 0 20 10 re" in content(pdf), content(pdf))
    }

    @Test
    fun a_page_is_fitted_into_a_size_without_stretching() {
        // 200 by 100 into 400 by 400: twice as large, 100 points from the lower edge.
        val pdf = PdfBuilder().addPage(Sheet(), width = 400.0, height = 400.0).build()
        assertTrue(content(pdf).startsWith("0 100 400 200 re\nW n\n2 0 0 -2 0 300 cm\n"), content(pdf))
        val wide = PdfDocument.open(PdfBuilder().addPage(Sheet(), width = 50.0).build()).pages.single()
        assertEquals(50.0 to 25.0, wide.displayWidth to wide.displayHeight)
        val high = PdfDocument.open(PdfBuilder().addPage(Sheet(), height = 50.0).build()).pages.single()
        assertEquals(100.0 to 50.0, high.displayWidth to high.displayHeight)
    }

    @Test
    fun a_page_drawn_twice_is_in_the_file_once() {
        val sheet = Sheet()
        val doc = PdfDocument.open(
            PdfBuilder()
                .page { drawing(sheet, x = 72.0, y = 600.0, width = 100.0); drawing(sheet, x = 72.0, y = 400.0, width = 100.0) }
                .page { drawing(sheet, x = 0.0, y = 0.0, width = 100.0, height = 100.0) }
                .build(),
        )
        assertEquals(1, forms(doc))
        assertEquals("Hello", doc.pages[1].extractText().trim())
        assertTrue(".5 0 0 -.5 72 650 cm" in doc.pages[0].contentBytes.decodeToString())
    }

    @Test
    fun the_same_drawing_gives_the_same_bytes_and_so_does_a_second_build() {
        fun builder() = PdfBuilder().addPage(Sheet()).drawnPage(50.0, 50.0) { canvas, ctm -> canvas.write("More", 5.0, 20.0, ctm) }
        val first = builder()
        val bytes = first.build()
        assertContentEquals(bytes, builder().build())
        assertContentEquals(bytes, first.build())
        // A page that is added after a build brings glyphs that the fonts did not have.
        first.drawnPage(50.0, 50.0) { canvas, ctm -> canvas.write("xyz", 5.0, 20.0, ctm) }
        val doc = PdfDocument.open(first.build())
        assertEquals(listOf("Hello", "More", "xyz"), doc.pages.map { it.extractText().trim() })
    }

    @Test
    fun awkward_drawings_make_pages_too() {
        val nan = Double.NaN
        val pdf = PdfBuilder()
            .drawnPage(10.0, 10.0) { _, _ -> }
            .drawnPage(10.0, 10.0) { canvas, ctm ->
                canvas.fillPath(box(nan, 0.0, 5.0, 5.0), ctm, red, evenOdd = false)
                canvas.fillPath(box(-1e300, -1e300, 2e300, 2e300), ctm, RgbColor(nan, 2.0, -1.0), evenOdd = true)
                canvas.strokePath(box(1.0, 1.0, 5.0, 5.0), ctm, red, 0.0)
                canvas.pushClip(KitePath.Builder().build(), ctm, evenOdd = false)
                canvas.fillPath(box(0.0, 0.0, 5.0, 5.0), ctm, red, evenOdd = false)
                canvas.popClip()
            }
            .drawnPage(0.01, 20000.0) { canvas, ctm -> canvas.fillPath(box(0.0, 0.0, 0.005, 9.0), ctm, red, evenOdd = false) }
            .build()
        val doc = PdfDocument.open(pdf)
        assertEquals(3, doc.pageCount)
        assertEquals("1 0 0 -1 0 10 cm\n", content(pdf, 0))
        assertFalse("NaN" in content(pdf, 1) || "Infinity" in content(pdf, 1) || "E" in content(pdf, 1), content(pdf, 1))
        assertFailsWith<IllegalArgumentException> { PdfBuilder().drawnPage(0.0, 10.0) { _, _ -> } }
        assertFailsWith<IllegalArgumentException> { PdfBuilder().addPage(Sheet(), width = nan) }
    }

    @Test
    fun a_ligature_of_a_right_to_left_line_reads_in_order() {
        val lamAlef = TextGlyph(0, 1, 7, "\u0644\u0627", 500.0, box(0.0, 0.0, 400.0, 500.0), isWordSpace = false)
        val meem = TextGlyph(0, 1, 8, "\u0645", 500.0, box(0.0, 0.0, 300.0, 300.0), isWordSpace = false)
        val pdf = PdfBuilder().drawnPage(100.0, 50.0) { canvas, ctm ->
            canvas.drawGlyphs(listOf(meem, lamAlef), 20.0, 1000, true, FontSpec(KiteFontFamily.SansSerif, bold = false, italic = false, name = "Amiri"), ctm.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, 10.0, 30.0)), red, 1.0, KiteBlendMode.Normal)
        }.build()
        assertEquals("\u0644\u0627\u0645", PdfDocument.open(pdf).pages.single().extractText().trim())
    }

    @Test
    fun a_character_alone_in_its_run_belongs_to_the_column_it_stands_in() {
        // As a book draws vertical text: glyph by glyph, and the reading of a character right after it.
        fun KiteCanvas.column(text: String, x: Double, y: Double, size: Double, ctm: KiteMatrix) = text.forEachIndexed { i, c ->
            drawGlyphs(
                listOf(TextGlyph(0, 1, -1, c.toString(), 1000.0, null, isWordSpace = false)), size, 1000, false,
                FontSpec(KiteFontFamily.Serif, bold = false, italic = false, name = "Mincho"),
                ctm.concat(KiteMatrix(1.0, 0.0, 0.0, -1.0, x, y + i * size)), red, 1.0, KiteBlendMode.Normal,
            )
        }
        val pdf = PdfBuilder().drawnPage(200.0, 200.0) { canvas, ctm ->
            canvas.write("Title", 20.0, 15.0, ctm)
            // The first character of the text, one at the top of a later column, and one with nothing after it.
            canvas.column("装", 150.0, 40.0, 12.0, ctm)
            canvas.column("よそおい", 162.0, 34.0, 6.0, ctm)
            canvas.column("をして歩く", 150.0, 52.0, 12.0, ctm)
            canvas.column("智", 130.0, 40.0, 12.0, ctm)
            canvas.column("ち", 142.0, 36.0, 6.0, ctm)
            canvas.column("に働けば", 130.0, 52.0, 12.0, ctm)
            canvas.column("角", 110.0, 40.0, 12.0, ctm)
            // A dash is turned to lie along the column, and is a line of its own space there.
            val turned = ctm.concat(KiteMatrix(0.0, 1.0, 1.0, 0.0, 112.4, 41.44))
            canvas.drawGlyphs(
                listOf(TextGlyph(0, 1, -1, "\u2014", 1000.0, null, isWordSpace = false)), 12.0, 1000, false,
                FontSpec(KiteFontFamily.Serif, bold = false, italic = false, name = "Mincho"), turned, red, 1.0, KiteBlendMode.Normal,
            )
            canvas.column("が", 110.0, 64.0, 12.0, ctm)
        }.build()
        val lines = PdfDocument.open(pdf).pages.single().textContent()!!.plainText.lines().filter { it.isNotBlank() }
        assertEquals(setOf("Title", "装をして歩く", "よそおい", "智に働けば", "ち", "角\u2014が"), lines.toSet(), lines.toString())
    }

    @Test
    fun characters_alone_on_a_line_stay_on_the_line() {
        val pdf = PdfBuilder().drawnPage(200.0, 200.0) { canvas, ctm ->
            canvas.write("この不思議な", 20.0, 40.0, ctm)
            canvas.write("装", 56.0, 40.0, ctm)
            canvas.write("をして", 62.0, 40.0, ctm)
        }.build()
        assertEquals("この不思議な装をして", PdfDocument.open(pdf).pages.single().textContent()!!.plainText.trim())
        assertFalse("Identity-V" in pdf.decodeToString())
    }

    @Test
    fun a_letter_that_no_font_has_is_reported() {
        val warnings = ArrayList<String>()
        PdfBuilder().drawingOptions(PdfDrawingOptions(onWarning = { warnings += it })).drawnPage(50.0, 50.0) { canvas, ctm -> canvas.write("a\u7e26\u7e26", 5.0, 20.0, ctm) }.build()
        assertEquals(1, warnings.size, warnings.toString())
        assertTrue("\u7e26" in warnings.single())
        assertFailsWith<IllegalArgumentException> { PdfDrawingOptions(pixelsPerPoint = 0.0) }
        assertFailsWith<IllegalArgumentException> { PdfDrawingOptions(jpegQuality = 0) }
    }

    @Test
    fun links_of_a_page_come_along() {
        val place = KiteBookmark.Page(1)
        val elsewhere = KiteBookmark.Page(7)
        val area = KiteRectangle(10.0, 20.0, 60.0, 40.0)
        val links = listOf(
            KiteLink(area, uri = "https://example.com/caf\u00e9"),
            KiteLink(area, target = place, targetY = { 25.0 }),
            KiteLink(area, target = elsewhere),
        )
        val doc = PdfDocument.open(
            PdfBuilder()
                .addPage(Sheet(hyperlinks = links), width = 400.0) { link -> if (link.target == place) 1 else null }
                .addPage(Sheet(), width = 100.0)
                .build(),
        )
        val (web, inside) = doc.pages[0].annotations.also { assertEquals(2, it.size) }
        assertEquals("https://example.com/caf%C3%A9", web.uri)
        assertEquals(KiteRectangle(20.0, 120.0, 120.0, 160.0), web.rect)
        assertEquals(PdfAnnotation.Subtype.Link, inside.subtype)
        val to = doc.resolveDestination(inside.rawDestination)!!
        assertEquals(1, to.pageIndex)
        // 25 points below the top of a page of 100 points that is half as large here.
        assertEquals(37.5, (to.view as PdfDestination.ViewFit.XYZ).top)
        // Without the function, the links between pages stay out.
        assertEquals(1, PdfDocument.open(PdfBuilder().addPage(Sheet(hyperlinks = links)).build()).pages[0].annotations.size)
    }

    @Test
    fun links_of_a_page_of_a_pdf_come_along() {
        val area = KiteRectangle(10.0, 20.0, 60.0, 40.0)
        val source = PdfDocument.open(
            PdfBuilder().page { }.link(area, "https://example.com/").link(area, toPage = 1, top = 500.0).page { }.build(),
        )
        val builder = PdfBuilder().page { }
        for (page in source.pages) builder.addPage(page) { link -> (link.target as? KiteBookmark.Page)?.let { it.pageIndex + 1 } }
        val doc = PdfDocument.open(builder.build())
        val (address, place) = doc.pages[1].hyperlinks
        assertEquals("https://example.com/", address.uri)
        assertEquals(source.pages[0].hyperlinks[0].rect, address.rect)
        assertEquals(KiteBookmark.Page(2), place.target)
        assertEquals(source.pages[0].hyperlinks[1].targetY!!, place.targetY!!, 1e-3)
    }

    @Test
    fun links_can_be_put_on_any_page() {
        val area = KiteRectangle(72.0, 700.0, 200.0, 720.0)
        val builder = PdfBuilder().page { }.link(area, "https://example.com/").link(area, toPage = 1)
        assertFailsWith<IllegalArgumentException> { builder.build() }
        val doc = PdfDocument.open(builder.page { }.link(area, toPage = 0, top = 500.0).link(area, "mailto:a@example.com", page = 0).build())
        assertEquals(listOf("https://example.com/", null, "mailto:a@example.com"), doc.pages[0].annotations.map { it.uri })
        assertEquals(0 to 500.0, doc.resolveDestination(doc.pages[1].annotations.single().rawDestination)!!.let { it.pageIndex to (it.view as PdfDestination.ViewFit.XYZ).top })
        assertFailsWith<IllegalArgumentException> { PdfBuilder().link(area, "https://example.com/") }
    }

    @Test
    fun the_document_says_how_to_open_it() {
        val preferences = PdfViewerPreferences(
            displayDocTitle = true, direction = PdfViewerPreferences.ReadingDirection.RightToLeft, numCopies = 2, printPageRange = listOf(1..3, 5..5),
            nonFullScreenPageMode = PageMode.UseOutlines, duplex = PdfViewerPreferences.Duplex.DuplexFlipLongEdge, printScaling = PdfViewerPreferences.PrintScaling.None,
        )
        val builder = PdfBuilder().page { }.language("ar-EG").viewerPreferences(preferences).pageLayout(PageLayout.TwoPageRight).pageMode(PageMode.UseOutlines)
        for (pdf in listOf(builder.build(), builder.outline(listOf(PdfOutlineItem("Start", pageIndex = 0))).build())) {
            val doc = PdfDocument.open(pdf)
            assertEquals("ar-EG", doc.language)
            assertEquals(preferences, doc.viewerPreferences)
            assertEquals(PageLayout.TwoPageRight to PageMode.UseOutlines, doc.pageLayout to doc.pageMode)
        }
        assertFailsWith<IllegalArgumentException> { builder.pageMode(PageMode.Other) }
        assertFailsWith<IllegalArgumentException> { builder.pageLayout(PageLayout.Other) }
        assertFailsWith<IllegalArgumentException> { builder.language("not a language") }
        assertFailsWith<IllegalArgumentException> { builder.viewerPreferences(PdfViewerPreferences(numCopies = 0)) }
    }

    @Test
    fun an_encrypted_file_holds_the_drawings_too() {
        val pdf = PdfBuilder().addPage(Sheet()).page { drawing(Sheet(), 0.0, 0.0, 100.0) }.encrypt("pw", random = Random(1)).build()
        assertEquals(listOf("Hello", "Hello"), PdfDocument.open(pdf, password = "pw".encodeToByteArray()).pages.map { it.extractText().trim() })
    }

    @Test
    fun buildTo_writes_what_build_returns() {
        val builder = PdfBuilder().addPage(Sheet())
        var got = ByteArray(0)
        builder.buildTo { bytes, offset, length -> got += bytes.copyOfRange(offset, offset + length) }
        assertContentEquals(builder.build(), got)
    }

    @Test
    fun a_stamp_can_hold_drawings_images_and_opacity_and_is_shared_by_the_pages() {
        val base = PdfBuilder().page { text(StandardFont.Helvetica, 12.0, 72.0, 700.0, "One") }.page { text(StandardFont.Helvetica, 12.0, 72.0, 700.0, "Two") }.build()
        val sheet = Sheet()
        val image = PdfImage.rgb(byteArrayOf(1, 2, 3), 1, 1)
        val editor = PdfDocument.open(base).edit()
        for (i in 0..1) editor.stampPage(i) {
            setAlpha(0.5)
            drawing(sheet, x = 72.0, y = 300.0, width = 200.0)
            drawImage(image, 10.0, 10.0, 20.0, 20.0)
        }
        // New glyphs in a later stamp must not take the earlier ones their font.
        editor.stampPage(1) { drawing(72.0, 100.0, 100.0, 50.0) { canvas, ctm -> canvas.write("xyz", 0.0, 20.0, ctm) } }
        assertFailsWith<IllegalArgumentException> { editor.stampPage(2) { } }
        for ((name, saved) in listOf("incremental" to editor.saveIncremental(), "rewritten" to editor.saveRewritten(), "linearized" to editor.saveLinearized())) {
            val doc = PdfDocument.open(saved)
            val texts = doc.pages.map { page -> page.extractText().split(Regex("\\s+")).filter { it.isNotEmpty() } }
            assertEquals(listOf(listOf("One", "Hello"), listOf("Two", "Hello", "xyz")), texts, name)
            assertEquals(2, forms(doc), name)
        }
        assertEquals(1, sheet.drawn)
    }

    @Test
    fun a_content_stream_without_resources_refuses_a_drawing() {
        assertFailsWith<UnsupportedOperationException> { ContentStreamBuilder({ "F1" }).drawing(Sheet(), 0.0, 0.0, 10.0) }
    }
}
