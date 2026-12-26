package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.Chromium
import io.github.yuroyami.kitepdf.difftest.CorpusSelection
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import io.github.yuroyami.kitepdf.difftest.orSkip
import io.github.yuroyami.kitepdf.svg.SvgCanvas
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.svg.SvgOptions
import io.github.yuroyami.kitepdf.svg.SvgTextMode
import io.github.yuroyami.kitepdf.svg.SvgUnit
import io.github.yuroyami.kitepdf.svg.toSvg
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The SVG and XPS files that KitePDF writes, and the fonts in them, given to programs that are not KitePDF (#1429):
 * `xmllint`, the OpenType Sanitizer that browsers run on every font, Chromium and libgxps. Each check also gets a
 * file that is broken on purpose, because a check that takes everything says nothing.
 */
class WrittenFilesOracleTest {

    private class Sample(val name: String, val folder: String, val pages: List<Int>)

    /** An SVG file, the picture that KitePDF draws of what it was made from, and what its text is. */
    private class Written(val name: String, val file: File, val drawn: BufferedImage, val text: SvgTextMode)

    private companion object {
        val out = File("build/written-files").apply { mkdirs() }

        /** Different in what they need: LaTeX, blending, CMYK, form fields, upright Japanese, scripts from right to left, and books. */
        val samples = listOf(
            Sample("public-joss-10604", "pdf", listOf(0, 1)), Sample("public-joss-ogre-relativity", "pdf", listOf(0, 2)),
            Sample("public-pdfa-actualtext-ocr", "pdf", listOf(0)), Sample("public-pdfa-colorburn", "pdf", listOf(0)),
            Sample("public-verapdf-device-cmyk", "pdf", listOf(0)), Sample("public-verapdf-ua1-form", "pdf", listOf(0)),
            Sample("kusamakura-embedded-vertical", "pdf", listOf(0)), Sample("public-wikimedia-editing-arabic-wikipedia", "pdf", listOf(0, 4)),
            Sample("se-lewis-carroll-alices-adventures-in-wonderland", "epub", listOf(0, 3)), Sample("idpf-regime-anticancer-arabic", "epub", listOf(6)),
            Sample("gutenberg-11-alice", "mobi", listOf(2, 8)),
        )

        /** Pixels to the point in the pictures of written SVG files. */
        const val SCALE = 2.0

        /** Edges are smoothed another way in each program, which small text shows most. */
        const val CHROMIUM_LIMIT = 0.07

        /** Chromium puts the line of a text in a font on whole pixels, so its letters are up to half a pixel off. */
        const val CHROMIUM_TEXT_LIMIT = 0.09

        /** One dash has no length and stands on the very end of its line. KitePDF and librsvg draw its round caps, and Chromium does not. */
        const val CHROMIUM_DASH_LIMIT = 0.12
        const val GXPS_LIMIT = 0.062

        fun open(sample: Sample): KiteDocument {
            val file = CorpusSelection.repoCorpus(sample.folder)?.let { File(it, "${sample.name}.${sample.folder}") }?.takeIf { it.isFile }
            return KiteDoc.open(file.orSkip("${sample.name}.${sample.folder} of the corpus").readBytes())
        }

        /** The scenes that use each call of a canvas, and the pages of [samples] with their text as outlines and as text in a font. */
        val images: List<Written> by lazy {
            val scenes = CanvasScenes.all.map { scene ->
                val canvas = SvgCanvas(scene.width, scene.height, SvgOptions(unit = SvgUnit.Pixels))
                // The paper. A browser blends an image with nothing under it, and the page is white.
                canvas.fillPath(KitePath.Builder().apply { moveTo(0.0, 0.0); lineTo(scene.width, 0.0); lineTo(scene.width, scene.height); lineTo(0.0, scene.height); close() }.build(), KiteMatrix.IDENTITY, RgbColor.WHITE, false)
                scene.draw(canvas, KiteMatrix.IDENTITY)
                val svg = canvas.toByteArray()
                Written("scene-${scene.name}", File(out, "scene-${scene.name}.svg").apply { writeBytes(svg) }, CanvasScenes.drawn(SvgDocument.open(svg).pages.single(), SCALE), SvgTextMode.Outlines)
            }
            val pages = samples.flatMap { sample ->
                val document = open(sample)
                sample.pages.flatMap { index ->
                    val page = document.pages[index]
                    val drawn = CanvasScenes.drawn(page, SCALE)
                    listOf(SvgTextMode.Outlines, SvgTextMode.Text).map { text ->
                        val svg = page.toSvg(SvgOptions(text = text, unit = SvgUnit.Pixels, links = true))
                        Written("${sample.name}-$index-$text", File(out, "${sample.name}-$index-$text.svg").apply { writeBytes(svg) }, drawn, text)
                    }
                }
            }
            scenes + pages
        }
    }

    /** What is wrong with the picture [theirs] beside [ours], or null. A pair that differs is kept in the build folder. */
    private fun difference(name: String, ours: BufferedImage, theirs: BufferedImage, limit: Double, by: String): String? {
        val worst = ImageDiff.compare(ImageDiff.blurred(ours), ImageDiff.blurred(theirs)).largestTileError
        if (worst <= limit) return null
        ImageIO.write(ours, "png", File(out, "$name.kitepdf.png"))
        ImageIO.write(theirs, "png", File(out, "$name.$by.png"))
        return "$name: ${"%.3f".format(worst)}"
    }

    // ---- xmllint ----

    /** What `xmllint` says about [files], which is nothing when all of them are well-formed. */
    private fun xmllint(files: List<File>): String {
        val program = Oracles.program("xmllint").orOracle("xmllint of libxml2")
        val run = Oracles.run(program.path, "--noout", "--nonet", "--huge", *files.map { it.path }.toTypedArray())
        return if (run.exitCode == 0) run.errors else "exit ${run.exitCode}: ${run.errors}"
    }

    @Test
    fun xmllint_takes_every_written_svg() {
        assertEquals("", xmllint(images.map { it.file }))
        val broken = File(out, "broken.svg").apply { writeText(images.last().file.readText().replaceFirst("<svg ", "<svg title=\"a & b\" ")) }
        assertTrue("broken.svg" in xmllint(listOf(images[0].file, broken)))
    }

    // ---- The OpenType Sanitizer ----

    /** The files of [fonts] that the sanitizer refuses, each with what it says. */
    private fun refused(fonts: List<File>): List<String> {
        val python = Oracles.python("ots").orOracle("Python with opentype-sanitizer")
        val script = """
            |import sys, ots
            |for path in sys.argv[1:]:
            |    run = ots.sanitize(path, capture_output=True, text=True)
            |    said = (run.stdout + run.stderr).strip()
            |    if run.returncode or "ERROR" in said or "WARNING" in said: print(path, " ".join(said.split()) or "refused")
            |print("checked", len(sys.argv) - 1)
        """.trimMargin()
        val run = Oracles.run(python.path, "-I", "-c", script, *fonts.map { it.path }.toTypedArray())
        assertEquals(0, run.exitCode, run.errors)
        val lines = run.text.trim().lines()
        assertEquals("checked ${fonts.size}", lines.last())
        return lines.dropLast(1)
    }

    @Test
    fun the_opentype_sanitizer_takes_every_built_font() {
        val embedded = Regex("data:font/otf;base64,([^)\"']+)")
        val fonts = images.filter { it.text == SvgTextMode.Text }.flatMap { image ->
            embedded.findAll(image.file.readText()).mapIndexed { i, match -> File(out, "${image.name}-$i.otf").apply { writeBytes(Base64.decode(match.groupValues[1])) } }
        }
        assertTrue(fonts.size > 20, "only ${fonts.size} fonts were built")
        assertEquals(emptyList(), refused(fonts))
        // One byte off in the header of the CFF program, and the end missing.
        val good = fonts[0].readBytes()
        val directory = (12 until 12 + 16 * good[5]).step(16).first { good.decodeToString(it, it + 4) == "CFF " }
        val cff = (8..11).fold(0) { at, i -> at shl 8 or (good[directory + i].toInt() and 0xFF) }
        val header = File(out, "broken-header.otf").apply { writeBytes(good.copyOf().also { it[cff] = 9 }) }
        val short = File(out, "broken-short.otf").apply { writeBytes(good.copyOf(good.size / 2)) }
        val found = refused(listOf(header, fonts[0], short))
        assertEquals(listOf(header.path, short.path), found.map { it.substringBefore(' ') }, "$found")
    }

    // ---- Chromium ----

    private fun chromium(images: List<Written>): List<String> {
        val pictures = images.chunked(12).flatMapIndexed { i, some ->
            Chromium.sheet(some.map { Chromium.image(it.file, it.drawn.width, it.drawn.height) }, File(out, "sheet-${images.size}-$i.html"))
        }
        return images.zip(pictures).mapNotNull { (image, theirs) ->
            val limit = when {
                image.text == SvgTextMode.Text -> CHROMIUM_TEXT_LIMIT
                image.name == "scene-stroke-dashes" -> CHROMIUM_DASH_LIMIT
                else -> CHROMIUM_LIMIT
            }
            difference(image.name, image.drawn, theirs, limit, "chromium")
        }
    }

    @Test
    fun chromium_draws_the_written_svg_as_the_pages_are_drawn() {
        Chromium.require()
        assertEquals(emptyList(), chromium(images))
        // Pages whose files draw them a little lower, and one whose file does not parse.
        val broken = images.filter { it.name.startsWith("public-joss-10604-0") }.map { image ->
            val file = File(out, "moved-${image.text}.svg").apply { writeText(image.file.readText().replaceFirst("<svg ", "<svg style=\"transform:translate(0,1%)\" ")) }
            Written("moved-${image.text}", file, image.drawn, image.text)
        } + images.last().let { Written("cut", File(out, "cut.svg").apply { writeText(it.file.readText().dropLast(20)) }, it.drawn, it.text) }
        assertEquals(broken.map { it.name }, chromium(broken).map { it.substringBefore(':') })
    }

    // ---- libgxps ----

    /** The pages of [xps] as `xpstopng` of libgxps draws them, at 1.5 pixels to the point. */
    private fun gxps(name: String, xps: ByteArray): List<BufferedImage> {
        val program = Oracles.program("xpstopng").orOracle("xpstopng of libgxps")
        val file = File(out, "$name.xps").apply { writeBytes(xps) }
        val prefix = "$name-gxps"
        out.listFiles { f -> f.name.startsWith(prefix) }.orEmpty().forEach { it.delete() }
        val run = Oracles.run(program.path, "-r", "108", file.path, File(out, prefix).path)
        assertEquals(0 to "", run.exitCode to run.errors, name)
        val pages = out.listFiles { f -> f.name.startsWith(prefix) }.orEmpty().sortedBy { it.name }
        assertTrue(pages.isNotEmpty(), "libgxps drew no page of $name")
        return pages.map { ImageIO.read(it) }
    }

    @Test
    fun libgxps_draws_the_converted_documents_as_the_pages_are_drawn() {
        Oracles.program("xpstopng").orOracle("xpstopng of libgxps")
        val failures = samples.flatMap { sample ->
            val document = open(sample)
            // libgxps 0.3.2 draws the globe on the first page of the Arabic guide dark. MuPDF draws it as KitePDF does.
            val pages = if ("arabic-wikipedia" in sample.name) sample.pages - 0 else sample.pages
            val drawn = gxps(sample.name, document.convertTo(KiteDocFormat.Xps) { this.pages = pages })
            assertEquals(pages.size, drawn.size, sample.name)
            pages.zip(drawn).mapNotNull { (index, theirs) -> difference("${sample.name}-$index-xps", CanvasScenes.drawn(document.pages[index], 1.5), theirs, GXPS_LIMIT, "gxps") }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun libgxps_finds_a_broken_xps() {
        Oracles.program("xpstopng").orOracle("xpstopng of libgxps")
        val document = open(samples[0])
        val xps = document.convertTo(KiteDocFormat.Xps) { pages = listOf(0) }
        fun changed(change: (String) -> String) = ZipPackage(ZipReader(xps)).apply {
            val page = names.first { it.endsWith(".fpage") }
            put(page, change(read(page)!!.decodeToString()).encodeToByteArray())
        }.toByteArray()
        // Without the glyphs the page still opens, and its picture has to say it.
        val textless = gxps("broken-textless", changed { it.replace(Regex("<Glyphs [^>]*/>"), "") }).single()
        assertTrue(difference("broken-textless", CanvasScenes.drawn(document.pages[0], 1.5), textless, GXPS_LIMIT, "gxps") != null, "libgxps drew a page without its text like the page")
        assertFailsWith<AssertionError>("libgxps took a page that is no XML") { gxps("broken-markup", changed { it.dropLast(20) }) }
    }
}
