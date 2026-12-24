package io.github.yuroyami.kitepdf.nativerenderer.difftest

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.nativerenderer.AwtPdfRasterizer
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.xps.XpsDocument
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assume.assumeTrue

/** Pages of every format, from the corpus and from files made of its parts, for the tests of the calls that take any page (#1387). */
internal object AnyPages {

    class Named(val name: String, val page: KitePage)

    /** Up to [perDocument] pages of each PDF of the corpus, evenly spaced. */
    fun pdf(perDocument: Int): Sequence<Named> = corpus("pdf").asSequence().flatMap { pages("pdf/${it.name}", PdfDocument.open(it.file.readBytes()), perDocument) }

    /** Up to [perDocument] pages of each book of the corpus, evenly spaced. */
    fun epub(perDocument: Int): Sequence<Named> = corpus("epub").asSequence().flatMap { pages("epub/${it.name}", EpubDocument.open(it.file.readBytes()), perDocument) }

    /** The drawings of a book of the corpus, each as a file of its own, and the logo of the project. */
    fun svg(): List<Named> {
        val logo = File(checkNotNull(CorpusSelection.repoCorpus("epub")).parentFile.parentFile, "art/kitepdf-logo.svg")
        val inBook = ZipFile(book("idpf-svg-in-spine")).use { zip ->
            zip.entries().asSequence().filter { it.name.endsWith(".svg") }
                .map { it.name.substringAfterLast('/').substringBeforeLast('.') to zip.getInputStream(it).readBytes() }.toList()
        }
        return (listOf("logo" to logo.readBytes()) + inBook).map { (name, bytes) -> Named("svg/$name", SvgDocument.open(bytes).pages.single()) }
    }

    /** A comic whose pages are pictures of PDF pages, one as a PNG and one as a JPEG. */
    fun cbz(): List<Named> {
        val page = PdfDocument.open(corpus("pdf").first { it.name == "public-joss-10076" }.file.readBytes()).pages[0]
        val comic = CbzBuilder()
            .page(AwtPdfRasterizer.encodeToPng(page, scale = 1.5))
            .page(AwtPdfRasterizer.encodeToJpeg(page, scale = 2.0))
            .build()
        return pages("cbz/made", CbzDocument.open(comic), 2).toList()
    }

    /** One XPS page with text in a font of its own, a gradient, a stroke, a tiled picture and a part that shows through. */
    fun xps(): List<Named> {
        val font = ZipFile(book("kusamakura-embedded-vertical")).use { zip -> zip.getInputStream(zip.getEntry("EPUB/fonts/NotoSansJP.ttf")).readBytes() }
        val ns = "http://schemas.microsoft.com/xps/2005/06"
        val markup = """
            <FixedPage xmlns="$ns" Width="400" Height="300" xml:lang="en">
              <Path Data="M 20,20 L 380,20 380,120 20,120 Z"><Path.Fill><LinearGradientBrush MappingMode="Absolute" StartPoint="20,20" EndPoint="380,120">
                <LinearGradientBrush.GradientStops><GradientStop Color="#1040C0" Offset="0"/><GradientStop Color="#F0A020" Offset="1"/></LinearGradientBrush.GradientStops>
              </LinearGradientBrush></Path.Fill></Path>
              <Path Data="M 40,140 C 120,60 240,280 360,150" Stroke="#C02020" StrokeThickness="5" StrokeDashArray="3 1"/>
              <Path Data="M 20,180 L 140,180 140,280 20,280 Z"><Path.Fill><ImageBrush ImageSource="/Quadrants.png" Viewbox="0,0,40,20" ViewboxUnits="Absolute" Viewport="20,180,60,50" ViewportUnits="Absolute" TileMode="Tile"/></Path.Fill></Path>
              <Path Data="M 100,200 L 200,170 260,280 Z" Fill="#208040" Opacity="0.5"/>
              <Glyphs FontUri="/Font.ttf" FontRenderingEmSize="26" OriginX="160" OriginY="230" UnicodeString="Any page 草枕" Fill="#101010"/>
              <Glyphs FontUri="/Font.ttf" FontRenderingEmSize="11" OriginX="160" OriginY="256" UnicodeString="small letters on a line" Fill="#404040"/>
            </FixedPage>"""
        val document = XpsDocument.open(
            EpubCorpus.storedZip(
                listOf(
                    "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="r1" Type="$ns/fixedrepresentation" Target="/Doc.fdseq"/></Relationships>""".encodeToByteArray(),
                    "Doc.fdseq" to """<FixedDocumentSequence xmlns="$ns"><DocumentReference Source="/Doc.fdoc"/></FixedDocumentSequence>""".encodeToByteArray(),
                    "Doc.fdoc" to """<FixedDocument xmlns="$ns"><PageContent Source="/1.fpage"/></FixedDocument>""".encodeToByteArray(),
                    "1.fpage" to markup.trim().encodeToByteArray(),
                    "Quadrants.png" to EpubCorpus.quadrantPng(),
                    "Font.ttf" to font,
                ),
            ),
        )
        return pages("xps/made", document, 1).toList()
    }

    private fun pages(name: String, document: KiteDocument, count: Int): Sequence<Named> =
        CorpusSelection.Pages(maxPages = count).indices(document.pageCount).asSequence().map { Named("$name#$it", document.pages[it]) }

    private fun corpus(extension: String): List<CorpusSelection.Document> =
        CorpusSelection.configuredDocuments(extension).also { assumeTrue("the $extension corpus is not here", it.isNotEmpty()) }

    private fun book(name: String): File {
        val found = corpus("epub").firstOrNull { it.name == name }
        assumeTrue("$name.epub is not in the corpus", found != null)
        return found!!.file
    }
}
