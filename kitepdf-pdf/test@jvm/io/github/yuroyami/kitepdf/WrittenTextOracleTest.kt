package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.writer.ContentStreamBuilder
import io.github.yuroyami.kitepdf.writer.EmbeddedFont
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.StandardFont
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Assume.assumeTrue

/** Poppler and PDFium read back the text that the writer wrote. */
class WrittenTextOracleTest {

    private fun run(vararg command: String): String {
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        p.waitFor(60, TimeUnit.SECONDS)
        assertEquals(0, p.exitValue(), out)
        return out
    }

    /** The lines that each installed reader finds on a page of [block], by the name of the reader. */
    private fun read(block: ContentStreamBuilder.() -> Unit): Map<String, List<String>> {
        val file = File.createTempFile("written", ".pdf").apply { deleteOnExit(); writeBytes(PdfBuilder().page(width = 500.0, height = 200.0, block = block).build()) }
        val readers = LinkedHashMap<String, String>()
        listOf("/opt/homebrew/bin/pdftotext", "/usr/local/bin/pdftotext", "/usr/bin/pdftotext").firstOrNull { File(it).canExecute() }
            ?.let { readers["Poppler"] = run(it, "-enc", "UTF-8", "-layout", file.path, "-") }
        System.getenv("PDFIUM_PYTHON")?.takeIf { File(it).canExecute() }?.let { python ->
            val script = "import sys, pypdfium2\n" +
                "sys.stdout.buffer.write(pypdfium2.PdfDocument(sys.argv[1])[0].get_textpage().get_text_range().encode('utf-8'))"
            readers["PDFium"] = run(python, "-c", script, file.path)
        }
        assumeTrue("Poppler or PDFium", readers.isNotEmpty())
        return readers.mapValues { (_, text) -> text.replace("\u000C", "").lines().map { it.trim() }.filter { it.isNotEmpty() } }
    }

    /** The two symbol fonts take the signs themselves (#1111). */
    @Test
    fun the_signs_of_the_symbol_fonts_read_back() {
        val read = read {
            text(StandardFont.Symbol, 20.0, 50.0, 150.0, "\u03B1 \u2264 \u03B2")
            text(StandardFont.ZapfDingbats, 20.0, 50.0, 100.0, "\u2714 4")
        }
        // Poppler writes no space between single signs, though it reports each as a word of its own.
        for ((reader, lines) in read) {
            val expected = listOf("\u03B1 \u2264 \u03B2", "\u2714 \u2714")
            if (reader == "Poppler") assertEquals(expected.map { it.replace(" ", "") }, lines.map { it.replace(" ", "") }, reader)
            else assertEquals(expected, lines, reader)
        }
    }

    /** The box of a character that the font lacks copies as that character (#1091). */
    @Test
    fun a_character_without_a_glyph_reads_back() {
        val font = EmbeddedFont.load(TestFonts.squareAndSpaceTtf(500))
        val read = read { text(font, 20.0, 50.0, 100.0, "A\u4E00A\u3042A\u0E01A") }
        assertEquals(listOf("A\u4E00A\u3042A\u0E01A"), read["Poppler"] ?: read.getValue("PDFium"))
    }
}
