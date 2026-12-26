package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import io.github.yuroyami.kitepdf.difftest.ImageDiff
import io.github.yuroyami.kitepdf.difftest.MuPdfOracle
import io.github.yuroyami.kitepdf.difftest.MutoolAcceptance
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orOracle
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What other programs say to the drawings that [PdfCanvas] writes: every scene on a page of its own (#1380). */
class PdfCanvasToolsTest {

    private fun builder() = PdfBuilder().apply {
        for (scene in CanvasScenes.all) drawnPage(scene.width, scene.height) { canvas, ctm -> scene.draw(canvas, ctm) }
    }

    private fun file(bytes: ByteArray): File = File.createTempFile("kite-canvas", ".pdf").apply { deleteOnExit(); writeBytes(bytes) }

    /** Every scene as [draw] draws it, against KitePDF. Readers smooth edges in ways of their own, so the average counts and not a tile. */
    private fun compare(allowed: Map<String, Double>, draw: (page: Int) -> BufferedImage) {
        val failures = ArrayList<String>()
        for ((i, scene) in CanvasScenes.all.withIndex()) {
            val expected = CanvasScenes.drawn(scene)
            val actual = draw(i + 1)
            assertEquals(expected.width to expected.height, actual.width to actual.height, scene.name)
            val error = ImageDiff.compare(actual, expected).meanAbsError
            if (error > (allowed[scene.name] ?: 0.02)) failures += "${scene.name}: %.4f".format(error)
        }
        assertEquals("", failures.joinToString("\n"))
    }

    @Test
    fun mutool_draws_every_scene_without_a_warning() {
        val mutool = MuPdfOracle.binary.orOracle("mutool")
        val pdf = file(builder().build())
        MutoolAcceptance.assertAccepted(MutoolAcceptance.run(mutool, "show", pdf.path, "grep"), "the scenes")
        compare(emptyMap()) { page -> MutoolAcceptance.render(pdf, page, 144) }
    }

    @Test
    fun poppler_draws_every_scene_without_a_warning() {
        Oracles.program("pdftoppm").orOracle("pdftoppm of Poppler")
        val pdf = file(builder().build())
        // Poppler shows a letter through the one that overlaps it, which text knockout forbids (9.3.8).
        compare(mapOf("blend-strokes-and-text" to 0.03)) { page ->
            val run = Oracles.run("pdftoppm", "-r", "144", "-f", "$page", "-l", "$page", "-png", pdf.path)
            assertEquals("", run.errors, CanvasScenes.all[page - 1].name)
            ImageIO.read(ByteArrayInputStream(run.output))
        }
    }

    @Test
    fun poppler_finds_every_font_embedded_and_reads_the_text() {
        Oracles.program("pdffonts").orOracle("pdffonts of Poppler")
        val pdf = file(builder().build())
        val fonts = Oracles.run("pdffonts", pdf.path)
        assertEquals("", fonts.errors)
        val rows = fonts.text.trim().lines().drop(2)
        assertTrue(rows.isNotEmpty())
        // name, type, encoding, embedded, subset, with a map to Unicode.
        for (row in rows) assertTrue(Regex("CID Type 0C +Identity-H +yes yes yes").containsMatchIn(row), row)
        for ((i, scene) in CanvasScenes.all.withIndex()) {
            val text = scene.text ?: continue
            // In the order of the file. Without -raw, Poppler sorts by place and can put an accent before its letter.
            val read = Oracles.run("pdftotext", "-raw", "-f", "${i + 1}", "-l", "${i + 1}", pdf.path, "-").text
            // Poppler puts marks of direction around a line that runs right to left.
            assertEquals(text.filterNot(Char::isWhitespace), read.filterNot { it.isWhitespace() || it in '\u200E'..'\u200F' || it in '\u202A'..'\u202E' }, scene.name)
        }
    }

    @Test
    fun qpdf_finds_nothing_wrong() {
        Oracles.program("qpdf").orOracle("qpdf")
        fun check(name: String, bytes: ByteArray, vararg options: String) {
            val run = Oracles.run("qpdf", *options, "--check", file(bytes).path)
            assertEquals(0 to "", run.exitCode to run.errors, name)
        }
        check("scenes", builder().build())
        check("encrypted", builder().encrypt("pw", random = Random(3)).build(), "--password=pw")
        val editor = PdfDocument.open(PdfBuilder().page { text(StandardFont.Helvetica, 12.0, 72.0, 700.0, "One") }.build()).edit()
        for (scene in CanvasScenes.all) editor.stampPage(0) { drawing(72.0, 72.0, scene.width, scene.height, scene.draw) }
        check("incremental", editor.saveIncremental())
        check("rewritten", editor.saveRewritten())
        check("linearized", editor.saveLinearized())
    }

    @Test
    fun pdfium_draws_every_scene() {
        val python = Oracles.python("pypdfium2", "PIL").orOracle("a Python with pypdfium2 and Pillow")
        val pdf = file(builder().build())
        val dir = File.createTempFile("kite-pdfium", "").apply { delete(); mkdirs() }
        try {
            val script = "import sys, pypdfium2 as p\nd = p.PdfDocument(sys.argv[1])\nfor i in range(len(d)): d[i].render(scale=2).to_pil().convert('RGB').save(sys.argv[2] + '/%d.png' % (i + 1))"
            val run = Oracles.run(python.path, "-I", "-c", script, pdf.path, dir.path)
            assertEquals(0 to "", run.exitCode to run.errors)
            // PDFium samples a gradient with sharp steps at 256 places, so its stripes stand a little beside ours.
            compare(mapOf("axial-steps" to 0.04)) { page -> ImageIO.read(File(dir, "$page.png")) }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** fontTools reads each font program, and finds an outline for every glyph that the program counts. */
    @Test
    fun fontTools_reads_the_font_programs() {
        val python = Oracles.python("fontTools").orOracle("a Python with fontTools")
        val doc = PdfDocument.open(builder().build())
        val programs = doc.xref.keys.mapNotNull { doc.resolve(PdfReference(it, 0)) as? PdfStream }.filter { it.dict["Subtype"] == PdfName("CIDFontType0C") }
        assertTrue(programs.isNotEmpty())
        val script = """
            |import sys, io
            |from fontTools.cffLib import CFFFontSet
            |from fontTools.pens.basePen import NullPen
            |f = CFFFontSet(); f.decompile(open(sys.argv[1], 'rb'), None)
            |top = f[0]
            |names = top.charset
            |for n in names: top.CharStrings[n].draw(NullPen())
            |print(len(names), hasattr(top, 'ROS'))
        """.trimMargin()
        for (program in programs) {
            val cff = File.createTempFile("kite-font", ".cff").apply { deleteOnExit(); writeBytes(FilterChain.decode(program)) }
            val run = Oracles.run(python.path, "-I", "-c", script, cff.path)
            assertEquals(0 to "", run.exitCode to run.errors)
            assertTrue(Regex("\\d+ True").matches(run.text.trim()), run.text)
        }
    }
}
