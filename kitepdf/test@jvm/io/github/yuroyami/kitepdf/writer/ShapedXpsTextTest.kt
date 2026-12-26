package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.XpsSchemas
import io.github.yuroyami.kitepdf.difftest.orOracle
import io.github.yuroyami.kitepdf.xps.XpsBuilder
import io.github.yuroyami.kitepdf.xps.XpsDocument
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Shaped text on an XPS page looks as on a PDF page and reads back in its own order (#1380). */
class ShapedXpsTextTest {

    private fun bytes(name: String): ByteArray = Oracles.font(name).orOracle(name).readBytes()

    private val mixed = "\u0627\u0644\u0633\u0644\u0627\u0645 \u0639\u0644\u064A\u0643\u0645 123 \u0645\u0631\u062D\u0628\u0627"
    private val vowels = "\u0628\u0650\u0633\u0652\u0645\u0650 \u0627\u0644\u0644\u0651\u064E\u0647\u0650"
    private val devanagari = "\u0928\u092E\u0938\u094D\u0924\u0947 \u0939\u093F\u0928\u094D\u0926\u0940 \u0915\u094D\u0937\u0947\u0924\u094D\u0930"

    private fun check(name: String, xps: KitePage, pdf: KitePage) {
        val a = CanvasScenes.drawn(xps, 3.0)
        val b = CanvasScenes.drawn(pdf, 3.0)
        System.getenv("KITEPDF_CONVERT_OUT")?.let { ImageIO.write(a, "png", File(it, "shaped-$name-xps.png")); ImageIO.write(b, "png", File(it, "shaped-$name-pdf.png")) }
        val error = ImageDiff.compare(a, b).largestTileError
        assertTrue(error < 0.03, "$name: a tile is off by $error")
    }

    private fun line(name: String, file: String, text: String) {
        val data = bytes(file)
        val x = ShapedXpsFont.load(data)
        val p = ShapedFont.load(data)
        var width = 0.0
        val xps = XpsBuilder().page(400.0, 100.0) { width = shapedText(x, 30.0, 20.0, 60.0, text) }.build()
        val pdf = PdfBuilder().page(400.0, 100.0) { assertEquals(width, shapedText(p, 30.0, 20.0, 40.0, text), 1e-9) }.build()
        val page = XpsDocument.open(xps).pages[0]
        check(name, page, PdfDocument.open(pdf).pages[0])
        // A stretch of another direction is an element of its own, which the reader can set on a line of its own.
        assertEquals(text, page.extractText().trim().replace(Regex("\\s+"), " "), name)
        if (XpsSchemas.isThere) assertEquals(emptyList(), XpsSchemas.findings(xps), name)
    }

    @Test
    fun latin_with_ligatures_and_kerning() = line("latin", "NotoSans-Regular.otf", "office AVATAR")

    @Test
    fun arabic_joins_and_reads_in_its_order() = line("arabic", "NotoNaskhArabic-Regular.otf", "\u0633\u0644\u0627\u0645")

    @Test
    fun arabic_with_a_number_inside() = line("mixed", "NotoNaskhArabic-Regular.otf", mixed)

    @Test
    fun arabic_marks_sit_on_their_letters() = line("vowels", "NotoNaskhArabic-Regular.otf", vowels)

    @Test
    fun devanagari_clusters_keep_their_text() = line("devanagari", "NotoSerifDevanagari-Regular.otf", devanagari)

    @Test
    fun a_justified_paragraph_breaks_as_in_a_pdf_and_gives_back_the_rest() {
        val data = bytes("NotoSans-Regular.otf")
        val x = ShapedXpsFont.load(data)
        val p = ShapedFont.load(data)
        val text = "Reading systems justify paragraphs by widening the spaces between words, hyphenating extraordinarily long words. ".repeat(8).trim()
        lateinit var one: XpsParagraph
        lateinit var two: PdfParagraph
        val xps = XpsBuilder().page(300.0, 200.0) { one = paragraph(x, 11.0, 20.0, 20.0, 220.0, 150.0, text, align = TextAlign.Justify, language = "en-US") }.build()
        val pdf = PdfBuilder().page(300.0, 200.0) { two = paragraph(p, 11.0, 20.0, 30.0, 220.0, 150.0, text, align = TextAlign.Justify, language = "en-US") }.build()
        assertTrue(one.overflow.isNotEmpty())
        assertEquals(two.overflow, one.overflow)
        assertEquals(two.lines, one.lines)
        assertEquals(two.height, one.height, 1e-9)
        assertEquals(200.0 - two.lastBaseline, one.lastBaseline, 1e-9)
        val page = XpsDocument.open(xps).pages[0]
        check("paragraph", page, PdfDocument.open(pdf).pages[0])
        fun words(s: String) = s.replace(Regex("-\\s+"), "").replace(Regex("\\s+"), "")
        assertEquals(words(text.removeSuffix(one.overflow)), words(page.extractText()).removeSuffix("-"))
    }
}
