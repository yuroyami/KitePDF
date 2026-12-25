package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteLink
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.font.TextGlyph
import io.github.yuroyami.kitepdf.core.font.standardFaceGlyphs
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.document.KiteDoc
import org.junit.Assume.assumeTrue
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Pages of an EPUB, a comic, an SVG image and an XPS file as pages of one PDF (#1380). */
class PagesToPdfTest {

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip -> for ((name, bytes) in entries) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() } }
        return out.toByteArray()
    }

    private val svg = """
        <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="200" height="160">
          <defs>
            <linearGradient id="g"><stop offset="0" stop-color="#d22"/><stop offset=".5" stop-color="#fd0" stop-opacity=".5"/><stop offset="1" stop-color="#22c"/></linearGradient>
            <radialGradient id="r"><stop offset="0" stop-color="white"/><stop offset="1" stop-color="black"/></radialGradient>
            <mask id="m" maskContentUnits="objectBoundingBox"><circle cx=".5" cy=".5" r=".5" fill="url(#r)"/></mask>
            <filter id="b"><feGaussianBlur stdDeviation="2"/></filter>
            <pattern id="p" width="8" height="8" patternUnits="userSpaceOnUse"><circle cx="4" cy="4" r="3" fill="#083"/></pattern>
          </defs>
          <rect x="5" y="5" width="90" height="40" rx="8" fill="url(#g)" stroke="#000" stroke-dasharray="6 3"/>
          <rect x="105" y="5" width="90" height="40" fill="url(#p)" opacity=".6"/>
          <rect x="5" y="55" width="50" height="50" fill="#c0c" mask="url(#m)"/>
          <circle cx="85" cy="80" r="18" fill="#06c" filter="url(#b)"/>
          <g style="mix-blend-mode:multiply"><rect x="110" y="55" width="40" height="40" fill="#ee0"/><rect x="130" y="65" width="40" height="40" fill="#0ee"/></g>
          <a xlink:href="https://example.com/"><text x="10" y="130" font-size="18">Drawing <tspan font-weight="bold">text</tspan></text></a><text x="10" y="150" font-size="12" transform="rotate(-3 10 150)">on a slope</text>
        </svg>
    """.trimIndent().encodeToByteArray()

    private fun comic(): ByteArray {
        val image = BufferedImage(60, 90, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 90) for (x in 0 until 60) image.setRGB(x, y, (x * 4 shl 16) or (y * 2 shl 8) or ((x * y) and 0xFF))
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        val jpeg = ByteArrayOutputStream()
        ImageIO.write(image, "jpg", jpeg)
        return zip("1.png" to out.toByteArray(), "2.jpg" to jpeg.toByteArray())
    }

    private fun xps(): ByteArray {
        val ns = "http://schemas.microsoft.com/xps/2005/06"
        return zip(
            "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="R1" Type="$ns/fixedrepresentation" Target="seq.fdseq"/></Relationships>""".encodeToByteArray(),
            "seq.fdseq" to """<FixedDocumentSequence xmlns="$ns"><DocumentReference Source="doc.fdoc"/></FixedDocumentSequence>""".encodeToByteArray(),
            "doc.fdoc" to """<FixedDocument xmlns="$ns"><PageContent Source="page.fpage"/></FixedDocument>""".encodeToByteArray(),
            "page.fpage" to """
                <FixedPage Width="192" Height="144" xmlns="$ns">
                  <Path Data="M 10,10 L 90,10 L 90,60 Z" Fill="#80FF0000" Stroke="#000080" StrokeThickness="3" FixedPage.NavigateUri="https://example.com/xps"/>
                  <Path Data="M 100,10 L 180,10 L 180,60 L 100,60 Z"><Path.Fill><LinearGradientBrush MappingMode="Absolute" StartPoint="100,0" EndPoint="180,0"><LinearGradientBrush.GradientStops><GradientStop Color="#FF0000" Offset="0"/><GradientStop Color="#0000FF" Offset="1"/></LinearGradientBrush.GradientStops></LinearGradientBrush></Path.Fill></Path>
                  <Canvas Opacity="0.5" RenderTransform="1,0,0,1,0,70"><Path Data="M 10,0 L 60,0 L 60,50 L 10,50 Z" Fill="#008000"/><Path Data="M 40,20 L 90,20 L 90,60 L 40,60 Z" Fill="#FFA500"/></Canvas>
                </FixedPage>
            """.trimIndent().encodeToByteArray(),
        )
    }

    private fun book(name: String = "se-lewis-carroll-alices-adventures-in-wonderland"): ByteArray {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "corpus/epub/$name.epub") }.firstOrNull { it.exists() }
        assumeTrue("the public corpus is not here; run ./kotlin check corpus", file != null)
        return file!!.readBytes()
    }

    private fun raster(page: KitePage, scale: Double): IntArray {
        // Text in a font of the host takes the bundled faces, as it does in the PDF.
        val scale = scale * page.pointsPerUnit
        val canvas = KiteRasterCanvas((page.displayWidth * scale).roundToInt(), (page.displayHeight * scale).roundToInt()) { text, spec ->
            standardFaceGlyphs(text.map { TextGlyph(0, 1, -1, it.toString(), 500.0, null, isWordSpace = false) }, spec)?.singleOrNull()?.outline
        }
        canvas.clear(RgbColor.WHITE)
        page.renderTo(canvas, KiteMatrix.scaling(scale, scale).concat(page.displayToDeviceBase()))
        return canvas.toRaster().pixels
    }

    private fun assertSame(name: String, page: KitePage, again: KitePage) {
        assertEquals(page.displayWidth * page.pointsPerUnit, again.displayWidth, 1e-3, name)
        assertEquals(page.displayHeight * page.pointsPerUnit, again.displayHeight, 1e-3, name)
        val expected = raster(page, 2.0)
        val actual = raster(again, 2.0)
        assertEquals(expected.size, actual.size, name)
        var sum = 0L
        var far = 0
        for (i in expected.indices) {
            val worst = (0..16 step 8).maxOf { abs((expected[i] ushr it and 0xFF) - (actual[i] ushr it and 0xFF)) }
            sum += worst
            if (worst > 64) far++
        }
        assertTrue(sum / 255.0 / expected.size < 0.004, "$name is off by ${sum / 255.0 / expected.size}")
        assertTrue(far < expected.size / 500, "$name: $far of ${expected.size} pixels are far off")
        fun text(p: KitePage) = p.textContent()?.plainText.orEmpty().filterNot(Char::isWhitespace)
        if ("vertical" !in name) return assertEquals(text(page), text(again), name)
        // The text of a book leaves the ruby out. It is painted, so the PDF has it between the letters.
        val letters = text(again).iterator()
        assertTrue(text(page).all { letter -> letters.asSequence().any { it == letter } }, name)
    }

    @Test
    fun pages_of_every_format_go_into_one_pdf() {
        val alice = KiteDoc.open(book())
        val sources: List<Pair<String, KitePage>> = listOf<Pair<String, KiteDocument>>("svg" to KiteDoc.open(svg), "cbz" to KiteDoc.open(comic()), "xps" to KiteDoc.open(xps()))
            .flatMap { (name, doc) -> doc.pages.mapIndexed { i, page -> "$name $i" to page } } +
            // Page 1 has a heading that its style sheet moves off the page. It is not painted, so it is not in the PDF.
            listOf(0, 3, 5, 12).map { "epub $it" to alice.pages[it] } +
            KiteDoc.open(book("kusamakura-embedded-vertical")).pages.let { pages -> listOf(0, 27, pages.size / 2).map { "vertical epub $it" to pages[it] } } +
            KiteDoc.open(book("idpf-regime-anticancer-arabic")).pages.let { pages -> listOf("arabic epub" to pages[pages.size / 2]) }
        val builder = PdfBuilder().language("en")
        for ((_, page) in sources) builder.addPage(page)
        val bytes = builder.build()
        val doc = PdfDocument.open(bytes)
        assertEquals(sources.size, doc.pageCount)
        for ((i, source) in sources.withIndex()) assertSame(source.first, source.second, doc.pages[i])
        assertEquals(listOf("https://example.com/"), doc.pages[0].annotations.map { it.uri })
        assertEquals(listOf("https://example.com/xps"), doc.pages[sources.indexOfFirst { it.first == "xps 0" }].annotations.map { it.uri })
        // The JPEG of the comic is the file that was in it.
        assertTrue(bytes.decodeToString(throwOnInvalidSequence = false).contains("/DCTDecode"))
    }

    @Test
    fun the_links_of_a_book_lead_to_its_pages() {
        val alice = KiteDoc.open(book())
        fun pageOf(link: KiteLink) = (link.target ?: link.href?.let(alice::bookmarkOf))?.let { alice.pageIndexOf(alice.locate(it)) }
        val from = alice.pages.indexOfFirst { page -> page.hyperlinks.any { it.uri == null && pageOf(it) != null } }
        assertTrue(from >= 0)
        val builder = PdfBuilder()
        for (page in alice.pages) builder.addPage(page, pageOf = ::pageOf)
        val doc = PdfDocument.open(builder.build())
        val expected = alice.pages[from].hyperlinks.map(::pageOf)
        assertEquals(expected, doc.pages[from].annotations.map { doc.resolveDestination(it.rawDestination)?.pageIndex })
    }

    @Test
    fun a_page_of_another_format_is_stamped_on_a_pdf() {
        val image = KiteDoc.open(svg).pages.single()
        val base = PdfBuilder().page { text(StandardFont.Helvetica, 12.0, 72.0, 700.0, "Letter") }.build()
        val editor = PdfDocument.open(base).edit()
        editor.stampPage(0) { drawing(image, x = 72.0, y = 300.0, width = 300.0) }
        for (saved in listOf(editor.saveIncremental(), editor.saveRewritten(), editor.saveLinearized())) {
            assertEquals("LetterDrawingtextonaslope", PdfDocument.open(saved).pages.single().extractText().filterNot(Char::isWhitespace))
        }
    }
}
