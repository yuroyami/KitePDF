package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteRectangle
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/**
 * Tagged documents against the PDF/UA-1 profile of veraPDF, which `$VERAPDF` names (#1112). Without
 * veraPDF the tests report as skipped.
 */
class AccessibleDocumentOracleTest {

    private fun font(name: String): ByteArray {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "mupdf-master/resources/fonts/noto/$name").exists()) d = d.parentFile
        assumeTrue("the font $name of mupdf-master/resources", d != null)
        return File(d, "mupdf-master/resources/fonts/noto/$name").readBytes()
    }

    private fun assertAccessible(pdf: ByteArray) {
        val tool = (listOfNotNull(System.getenv("VERAPDF")) + listOf("/opt/homebrew/bin/verapdf", "/usr/local/bin/verapdf", "/usr/bin/verapdf"))
            .firstOrNull { File(it).canExecute() }
        assumeTrue("veraPDF", tool != null)
        val file = Files.createTempFile("kitepdf-ua", ".pdf").toFile()
        try {
            file.writeBytes(pdf)
            val process = ProcessBuilder(tool, "--flavour", "ua1", "--format", "xml", file.path).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val report = process.inputStream.readBytes().decodeToString()
            process.waitFor()
            assertTrue("isCompliant=\"true\"" in report, report)
        } finally {
            file.delete()
        }
    }

    /** An XMP packet with the title and the mark of PDF/UA-1 (ISO 14289-1, 5). */
    private fun xmp(title: String) = """
        <?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
        <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
        <rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:pdfuaid="http://www.aiim.org/pdfua/ns/id/" pdfuaid:part="1">
        <dc:title><rdf:Alt><rdf:li xml:lang="x-default">$title</rdf:li></rdf:Alt></dc:title>
        </rdf:Description></rdf:RDF></x:xmpmeta>
        <?xpacket end="w"?>
    """.trimIndent()

    private val body = "The quick brown fox jumps over the lazy dog and runs along the river until the evening. ".repeat(12)
    private val chart = PdfImage.rgb(ByteArray(40 * 30 * 3) { (it * 5).toByte() }, 40, 30)

    @Test
    fun an_invoice_of_two_pages_drawn_by_hand() {
        val font = EmbeddedFont.load(font("NotoSans-Regular.otf"))
        val shaped = ShapedFont.load(font("NotoSans-Regular.otf"))
        val arabic = ShapedFont.load(font("NotoNaskhArabic-Regular.otf"))
        val devanagari = ShapedFont.load(font("NotoSerifDevanagari-Regular.otf"))
        lateinit var table: PdfTaggedElement
        fun ContentStreamBuilder.row(y: Double, tag: PdfTag, item: String, price: String) {
            tagged(PdfTag.TR) { tagged(tag) { text(font, 11.0, 72.0, y, item) }; tagged(tag) { text(font, 11.0, 272.0, y, price) } }
        }
        assertAccessible(
            PdfBuilder().apply { language = "en" }.setInfo(title = "Invoice 1042").xmpMetadata(xmp("Invoice 1042")).outline(listOf(PdfOutlineItem("Invoice", 0)))
                .page {
                    tagged(PdfTag.H1) { text(font, 24.0, 72.0, 760.0, "Invoice 1042") }
                    tagged(PdfTag.P) { paragraph(shaped, 11.0, x = 72.0, y = 500.0, width = 450.0, height = 230.0, text = body) }
                    tagged(PdfTag.Figure, alt = "Bar chart", attributes = PdfTagAttributes(bounds = KiteRectangle(72.0, 300.0, 472.0, 450.0))) {
                        drawImage(chart, 72.0, 300.0, 400.0, 150.0)
                    }
                    tagged(PdfTag.L) {
                        tagged(PdfTag.LI) { tagged(PdfTag.Lbl) { text(font, 11.0, 72.0, 280.0, "1.") }; tagged(PdfTag.LBody) { text(font, 11.0, 90.0, 280.0, "An item") } }
                    }
                    table = tagged(PdfTag.Table) { row(180.0, PdfTag.TH, "Item", "Price"); row(160.0, PdfTag.TD, "Paper", "12.00") }
                    tagged(PdfTag.P) {
                        text(font, 11.0, 72.0, 130.0, "See ")
                        tagged(PdfTag.Link, alt = "The site") { text(font, 11.0, 100.0, 130.0, "the site"); link(KiteRectangle(100.0, 125.0, 150.0, 141.0), "https://example.com") }
                    }
                    artifact { text(font, 9.0, 300.0, 30.0, "1") }
                }
                .page {
                    continued(table) { row(700.0, PdfTag.TD, "Ink", "9.00") }
                    tagged(PdfTag.P, language = "ar") { shapedText(arabic, 20.0, 72.0, 560.0, "سلام") }
                    tagged(PdfTag.P, language = "hi") { shapedText(devanagari, 20.0, 72.0, 520.0, "नमस्ते दुनिया कि") }
                    tagged(PdfTag.P) { text(font, 11.0, 72.0, 450.0, "Total"); tagged(PdfTag.Note) { text(font, 8.0, 100.0, 455.0, "1") }; tagged(PdfTag.Note) { text(font, 8.0, 110.0, 455.0, "2") } }
                    artifact { text(font, 9.0, 300.0, 30.0, "2") }
                }
                .build(),
        )
    }

    @Test
    fun a_document_that_lays_itself_out() {
        fun style(name: String, language: String) = PdfTextStyle(family = PdfFontFamily(ShapedFont.load(font(name))), language = language)
        val pdf = pdfDocument(title = "Report", language = "en", style = style("NotoSans-Regular.otf", "en")) {
            header { page, _ -> text("Report, page $page") }
            footer { page, pages -> divider(); text("Page $page of $pages") }
            heading(1, "Report")
            text(body)
            heading(2, "Lists")
            bulletList("one", "two $body")
            list("-") { item { text("outer"); numberedList("inner", "inner two") }; item { text("next") } }
            image(chart, alt = "A chart", width = 200.0)
            image(chart, alt = null, width = 20.0)
            canvas(40.0, alt = "A bar") { width, height -> setFillGray(0.5); rectangle(0.0, 0.0, width, height); fill() }
            row { weight(1.0) { text("left") }; weight(1.0) { text("right") } }
            text("Our site", link = "https://example.com")
            table(2.0, 1.0) {
                header("Item", "Price")
                for (i in 1..70) row("Thing $i", "$i.00")
                row { cell { text("a") }; cell { bulletList("x", "y") } }
            }
            text("السلام عليكم", style("NotoNaskhArabic-Regular.otf", "ar"))
            text("नमस्ते दुनिया कि", style("NotoSerifDevanagari-Regular.otf", "hi"))
            text("สวัสดีชาวโลก", style("NotoSerifThai-Regular.otf", "th"))
            text("你好世界，再见。", style("../droid/DroidSansFallbackFull.ttf", "zh"))
        }
        assertAccessible(PdfDocument.open(pdf).edit().apply { setXmpMetadata(xmp("Report")) }.saveRewritten())
    }
}
