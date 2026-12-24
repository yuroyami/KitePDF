package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The `vert` forms of an embedded font (CSS Writing Modes 3, 5.1.1; #1144): Noto Sans JP in the corpus book `kusamakura`. The ids are those of `hb-shape --direction=ttb`. */
class VerticalFormCorpusTest {

    private val name = "corpus/epub/kusamakura-embedded-vertical.epub"
    private fun file(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, name).exists()) dir = dir.parentFile
        return dir?.let { File(it, name) }.orSkip(name)
    }

    private val forms = mapOf("、" to 2563, "。" to 2564, "「" to 2569, "」" to 2570, "ー" to 2981, "っ" to 2867)

    private fun glyphs(doc: EpubDocument, pages: Int) = (0 until minOf(pages, doc.pageCount)).flatMap { p ->
        RecordingCanvas().also { doc.pages[p].renderTo(it, KiteMatrix.IDENTITY) }.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().flatMap { it.glyphs }
    }

    @Test
    fun the_book_draws_the_vertical_forms_of_its_font() {
        val doc = EpubDocument.open(file().readBytes(), EpubSettings(pageWidth = 400.0, pageHeight = 600.0))
        val drawn = glyphs(doc, 12).groupBy({ it.text }, { it.gid })
        for ((text, gid) in forms) assertEquals(setOf(gid), drawn[text].orSkip("$text on the first pages").toSet(), text)
    }

    @Test
    fun the_same_font_keeps_its_horizontal_glyphs_elsewhere() {
        val font = ZipFile(file()).use { zip -> zip.getInputStream(zip.getEntry("EPUB/fonts/NotoSansJP.ttf")).readBytes() }
        fun open(mode: String) = EpubDocument.open(
            EpubFixtures.epub("<style>@font-face{font-family:J;src:url(J.ttf)} html{writing-mode:$mode;font-family:J}</style><p>っ、AB(c)</p>", listOf("OEBPS/J.ttf" to font)),
        )
        val across = glyphs(open("horizontal-tb"), 1).associate { it.text to it.gid }
        val down = glyphs(open("vertical-rl"), 1).associate { it.text to it.gid }
        assertEquals(55, across["、"])
        assertEquals(2563, down["、"])
        for (letter in listOf("A", "B", "(", "c", ")")) assertEquals(across[letter], down[letter], letter)
        assertTrue(across.getValue("A") != 0)
    }
}
