package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import io.github.yuroyami.kitepdf.xps.XpsDocument
import org.junit.Assume.assumeTrue
import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A page of another format, and an SVG image, saved as SVG and opened again, looks as it did (#1376). */
class SvgPageRoundTripTest {

    private val out = File("build/svg-pages")

    private fun save(page: KitePage, name: String, text: SvgTextMode): ByteArray {
        val svg = page.toSvg(SvgOptions(text = text, unit = SvgUnit.Pixels, pixelsPerPoint = 2.0, links = true))
        out.mkdirs()
        File(out, "$name-$text.svg").writeBytes(svg)
        return svg
    }

    /** Saves [page], and says how far the worst tile of the picture is off. */
    private fun difference(page: KitePage, name: String, text: SvgTextMode = SvgTextMode.Outlines): Double {
        val again = SvgDocument.open(save(page, name, text)).pages.single()
        val expected = CanvasScenes.drawn(page)
        val actual = CanvasScenes.drawn(again)
        if (actual.width != expected.width || actual.height != expected.height) return 1.0
        val worst = ImageDiff.compare(actual, expected).largestTileError
        if (worst > LIMIT) {
            ImageIO.write(expected, "png", File(out, "$name-drawn.png"))
            ImageIO.write(actual, "png", File(out, "$name-$text.png"))
        }
        return worst
    }

    @Test
    fun the_images_of_the_reader_tests_come_back() {
        val sources = File("test")
        assumeTrue("the sources of the tests are not here", sources.isDirectory)
        val markup = Regex("<svg.*?</svg>", RegexOption.DOT_MATCHES_ALL)
        val images = sources.walk().filter { it.name.endsWith("Test.kt") }.sortedBy { it.name }.toList()
            .flatMap { file -> markup.findAll(file.readText()).map { file.name.removeSuffix("Test.kt") to it.value }.toList() }
            .filter { (_, svg) -> '$' !in svg && "\\\"" !in svg }.distinctBy { it.second }
        var tried = 0
        val failures = images.withIndex().mapNotNull { (i, image) ->
            val page = SvgDocument.openOrNull(image.second.encodeToByteArray())?.pages?.single() ?: return@mapNotNull null
            if (page.displayWidth * page.displayHeight > 1e6) return@mapNotNull null
            tried++
            val d = difference(page, "fixture-${image.first}-$i")
            if (d > LIMIT) "${image.first} $i: $d\n${image.second}" else null
        }
        assertEquals(emptyList(), failures)
        assertTrue(tried > 60, "only $tried images were tried")
    }

    @Test
    fun pages_of_pdf_files_come_back() {
        val corpus = CorpusSelection.repoCorpus("pdf")
        assumeTrue("the corpus is not here", corpus != null)
        val failures = PAGES.flatMap { name ->
            val page = PdfDocument.open(File(corpus, "$name.pdf").readBytes()).pages[0]
            // A browser draws the third kind, with the fonts in the file. Here it only has to open.
            SvgDocument.open(save(page, name, SvgTextMode.Text))
            listOf(SvgTextMode.Outlines, SvgTextMode.OutlinesWithText).mapNotNull { text ->
                difference(page, name, text).let { if (it > LIMIT) "$name $text: $it" else null }
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun the_text_of_a_pdf_page_reads_the_same_from_its_image() {
        val corpus = CorpusSelection.repoCorpus("pdf")
        assumeTrue("the corpus is not here", corpus != null)
        for (name in listOf("public-joss-10076", "public-joss-ogre-relativity", "public-pdfa-column-reading-order", "public-verapdf-ua1-form")) {
            val page = PdfDocument.open(File(corpus, "$name.pdf").readBytes()).pages[0]
            val expected = words(page.textContent().plainText)
            val read = words(SvgDocument.open(save(page, name, SvgTextMode.OutlinesWithText)).pages.single().textContent()?.plainText)
            val lost = expected.toMutableList().also { left -> read.forEach(left::remove) }
            assertTrue(lost.size <= expected.size / 50, "$name lost ${lost.size} of ${expected.size} words: ${lost.take(20)}")
        }
    }

    private fun words(text: String?): List<String> = text.orEmpty().split(Regex("\\s+")).filter { it.isNotEmpty() }

    @Test
    fun an_xps_page_comes_back() {
        val ns = "http://schemas.microsoft.com/xps/2005/06"
        val page = """
            <FixedPage Width="400" Height="300" xmlns="$ns">
              <Path Data="M 20,20 L 180,20 L 180,120 L 20,120 Z"><Path.Fill>
                <LinearGradientBrush StartPoint="20,20" EndPoint="60,20" MappingMode="Absolute" SpreadMethod="Reflect"><LinearGradientBrush.GradientStops>
                  <GradientStop Offset="0" Color="#FF0000"/><GradientStop Offset="1" Color="#800000FF"/></LinearGradientBrush.GradientStops></LinearGradientBrush>
              </Path.Fill></Path>
              <Path Data="M 200,20 L 380,20 L 380,120 L 200,120 Z"><Path.Fill>
                <RadialGradientBrush Center="290,70" GradientOrigin="260,60" RadiusX="80" RadiusY="40" MappingMode="Absolute"><RadialGradientBrush.GradientStops>
                  <GradientStop Offset="0" Color="#FFFF00"/><GradientStop Offset="1" Color="#008000"/></RadialGradientBrush.GradientStops></RadialGradientBrush>
              </Path.Fill></Path>
              <Canvas Opacity="0.5" Clip="M 20,140 L 200,140 L 110,290 Z" RenderTransform="1,0,0,1,10,0">
                <Path Data="M 20,140 L 120,140 L 120,290 L 20,290 Z" Fill="#2040A0"/><Path Data="M 80,160 L 200,160 L 200,260 L 80,260 Z" Fill="#F08020"/>
              </Canvas>
              <Path Data="M 230,150 C 280,300 330,150 370,280" Stroke="#A000A0" StrokeThickness="9" StrokeDashArray="2 1.5" StrokeDashCap="Round"/>
            </FixedPage>""".trimIndent()
        val relationships = "http://schemas.openxmlformats.org/package/2006/relationships"
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { z ->
            for ((part, text) in listOf(
                "[Content_Types].xml" to """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>""",
                "_rels/.rels" to """<Relationships xmlns="$relationships"><Relationship Id="R1" Type="$ns/fixedrepresentation" Target="/All.fdseq"/></Relationships>""",
                "All.fdseq" to """<FixedDocumentSequence xmlns="$ns"><DocumentReference Source="/One.fdoc"/></FixedDocumentSequence>""",
                "One.fdoc" to """<FixedDocument xmlns="$ns"><PageContent Source="/One.fpage"/></FixedDocument>""",
                "One.fpage" to page,
            )) { z.putNextEntry(ZipEntry(part)); z.write(text.encodeToByteArray()); z.closeEntry() }
        }
        val xps = XpsDocument.open(zip.toByteArray()).pages.single()
        val drawn = CanvasScenes.drawn(xps)
        assertTrue((0 until drawn.width * drawn.height).count { drawn.getRGB(it % drawn.width, it / drawn.width) != Color.WHITE.rgb } > 10_000, "the page is empty")
        for (text in listOf(SvgTextMode.Outlines, SvgTextMode.OutlinesWithText)) assertTrue(difference(xps, "xps", text) <= LIMIT, "$text")
    }

    /** librsvg reads the files on its own, so an error that writing and reading share shows here. */
    @Test
    fun librsvg_draws_the_files_as_the_pages_are_drawn() {
        rsvg.orOracle("rsvg-convert of librsvg")
        val corpus = CorpusSelection.repoCorpus("pdf")
        val pages = CanvasScenes.all.map { s ->
            val canvas = SvgCanvas(s.width, s.height, SvgOptions(unit = SvgUnit.Pixels, pixelsPerPoint = 2.0))
            s.draw(canvas, KiteMatrix.IDENTITY)
            Triple(s.name, canvas.toByteArray(), SvgDocument.open(canvas.toByteArray()).pages.single())
        } + if (corpus == null) emptyList() else PAGES.map { name ->
            val page = PdfDocument.open(File(corpus, "$name.pdf").readBytes()).pages[0]
            Triple(name, save(page, name, SvgTextMode.Outlines), page as KitePage)
        }
        val failures = pages.mapNotNull { (name, svg, page) ->
            val expected = CanvasScenes.drawn(page)
            val drawn = rsvg(name, svg, expected.width, expected.height)
            val worst = ImageDiff.compare(blurred(drawn), blurred(expected)).largestTileError
            if (worst > RSVG_LIMIT) "$name: $worst" else null
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun librsvg_draws_random_drawings_too() {
        rsvg.orOracle("rsvg-convert of librsvg")
        val failures = ((0 until 120) + 245).mapNotNull { seed ->
            val svg = RandomDrawing.svg(seed, rsvgModes)
            val direct = picture(seed)
            val worst = ImageDiff.compare(blurred(rsvg("random-$seed", svg, direct.width, direct.height)), blurred(direct)).largestTileError
            if (worst > 0.02) "$seed: ${"%.3f".format(worst)}" else null
        }
        assertEquals(emptyList(), failures)
    }

    private fun picture(seed: Int): BufferedImage {
        val raster = KiteRasterCanvas(RandomDrawing.WIDTH, RandomDrawing.HEIGHT).apply(RandomDrawing.of(seed, rsvgModes)).toRaster()
        return BufferedImage(raster.width, raster.height, BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, raster.width, raster.height, raster.pixels, 0, raster.width) }
    }

    /** librsvg knows the modes of Compositing and Blending 1, and not plus-lighter of level 2. */
    private val rsvgModes = KiteBlendMode.entries - KiteBlendMode.Plus

    private val rsvg: File? = Oracles.program("rsvg-convert")

    /** The mean of 3 by 3 pixels, so that two ways to smooth an edge count for little. */
    private fun blurred(image: BufferedImage): BufferedImage {
        val flat = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        flat.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, image.width, image.height); drawImage(image, 0, 0, null); dispose() }
        return ConvolveOp(Kernel(3, 3, FloatArray(9) { 1f / 9 }), ConvolveOp.EDGE_NO_OP, null).filter(flat, null)
    }

    private fun rsvg(name: String, svg: ByteArray, width: Int, height: Int): BufferedImage {
        val dir = File("build/svg-rsvg").apply { mkdirs() }
        val source = File(dir, "$name.svg").apply { writeBytes(svg) }
        val picture = File(dir, "$name.png").apply { delete() }
        val run = Oracles.run(rsvg!!.path, "--unlimited", "-w", "$width", "-h", "$height", "-b", "white", "-o", picture.path, source.path)
        assertEquals(0, run.exitCode, "$name: ${run.errors}")
        return ImageIO.read(picture)
    }

    private companion object {
        const val LIMIT = 0.02
        /**
         * Small text: its edges are smoothed another way there. Pictures too: librsvg draws one between pixels,
         * and KitePDF moves its edges out to whole pixels as MuPDF does, which the logo of a JOSS paper shows.
         */
        const val RSVG_LIMIT = 0.062

        /** Different in what they need: halftones, upright Japanese, LaTeX, blending, CMYK, form fields, right-to-left text. */
        val PAGES = listOf(
            "kitepdf-jbig2-arithmetic-halftone", "kusamakura-embedded-vertical", "public-joss-10076", "public-joss-10383", "public-joss-ogre-relativity",
            "public-pdfa-colorburn", "public-pdfa-column-reading-order", "public-pdfa-pdf20-black-point-compensation", "public-verapdf-device-cmyk",
            "public-verapdf-ua1-form", "public-wikimedia-editing-arabic-wikipedia",
        )
    }
}
