package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteWarningSink
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Names of files that the book spells in another case (EPUB 3.3, 4.2.3; #1177), and names that the archive lists twice (#1184). */
class ArchiveNamesTest {

    private val container = """<container version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""

    private fun page(body: String, head: String = "") = """<html xmlns="http://www.w3.org/1999/xhtml"><head>$head</head><body>$body</body></html>"""

    /** A book of [files] whose manifest names [items] as written, the documents among them being the spine. */
    private fun book(items: List<String>, files: List<Pair<String, ByteArray>>, opf: String = "OEBPS/content.opf"): ByteArray {
        val manifest = items.mapIndexed { i, href ->
            val type = when (href.substringAfterLast('.')) { "css" -> "text/css"; "bmp" -> "image/bmp"; else -> "application/xhtml+xml" }
            """<item id="i$i" href="$href" media-type="$type"/>"""
        }.joinToString("")
        val spine = items.indices.filter { items[it].endsWith("xhtml") }.joinToString("") { """<itemref idref="i$it"/>""" }
        val packageFile = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><manifest>$manifest</manifest><spine>$spine</spine></package>"""
        return EpubFixtures.storedZip(
            listOf("mimetype" to "application/epub+zip".encodeToByteArray(), "META-INF/container.xml" to container.encodeToByteArray(), opf to packageFile.encodeToByteArray()) + files,
        )
    }

    private fun texts(book: EpubDocument) = book.pages.map { it.textContent().plainText.trim() }

    private fun calls(book: EpubDocument) = book.pages.flatMap { page -> RecordingCanvas().also { page.renderTo(it) }.calls }

    private fun warningsOf(block: () -> Unit): List<String> {
        val warnings = ArrayList<String>()
        val previous = KiteWarnings.sink
        KiteWarnings.sink = KiteWarningSink { warnings += it }
        try { block() } finally { KiteWarnings.sink = previous }
        return warnings
    }

    @Test
    fun a_chapter_a_picture_and_a_style_sheet_in_another_case() {
        val one = page("""<p>one <a href="CH2.xhtml">two</a></p><img src="../images/red.bmp" alt=""/>""", """<link rel="stylesheet" href="../Styles/Main.css"/>""")
        val bytes = book(
            listOf("text/ch1.xhtml", "Text/ch2.xhtml", "images/Red.bmp", "styles/main.css"),
            listOf(
                "OEBPS/Text/Ch1.xhtml" to one.encodeToByteArray(),
                "OEBPS/Text/ch2.xhtml" to page("<p>two</p>").encodeToByteArray(),
                "OEBPS/Images/red.bmp" to EpubFixtures.bmp2x1(),
                "OEBPS/styles/main.CSS" to "p{font-size:40px}".encodeToByteArray(),
            ),
        )
        val doc = EpubDocument.open(bytes)
        assertEquals(listOf("one two", "two"), texts(doc))
        assertEquals(1, calls(doc).filterIsInstance<RecordingCanvas.Call.Image>().size)
        assertEquals(30.0, calls(doc).filterIsInstance<RecordingCanvas.Call.Glyphs>().first().fontSize, 0.01)
        assertEquals("OEBPS/Text/Ch1.xhtml", doc.chapterPath(0))
        assertEquals(1, doc.pageIndexOfHref(doc.pages[0].links.single().href))
    }

    @Test
    fun an_opf_in_another_case() {
        val bytes = book(listOf("a.xhtml"), listOf("OEBPS/a.xhtml" to page("<p>one</p>").encodeToByteArray()), opf = "oebps/Content.opf")
        assertEquals(listOf("one"), texts(EpubDocument.open(bytes)))
    }

    @Test
    fun a_chapter_that_is_not_there_is_reported() {
        val bytes = book(listOf("a.xhtml", "b.xhtml"), listOf("OEBPS/a.xhtml" to page("<p>one</p>").encodeToByteArray()))
        val warnings = warningsOf { assertEquals(listOf("one"), texts(EpubDocument.open(bytes))) }
        assertTrue(warnings.any { "OEBPS/b.xhtml" in it }, "$warnings")
    }

    @Test
    fun the_last_of_two_entries_with_one_name_counts() {
        val twice = book(
            listOf("a.xhtml", "red.bmp"),
            listOf(
                "OEBPS/a.xhtml" to page("<p>old</p>").encodeToByteArray(),
                "OEBPS/red.bmp" to "no picture".encodeToByteArray(),
                "OEBPS/a.xhtml" to page("""<p>new</p><img src="red.bmp" alt=""/>""").encodeToByteArray(),
                "OEBPS/red.bmp" to EpubFixtures.bmp2x1(),
            ),
        )
        val doc = EpubDocument.open(twice)
        assertEquals(listOf("new"), texts(doc))
        assertEquals(1, calls(doc).filterIsInstance<RecordingCanvas.Call.Image>().size)
    }

    @Test
    fun a_damaged_directory_is_named() {
        val bytes = book(listOf("a.xhtml"), listOf("OEBPS/a.xhtml" to page("<p>one</p>").encodeToByteArray()))
        // The signature of the first record of the list, which the end record still points to.
        val list = (0..bytes.size - 4).first { bytes[it] == 0x50.toByte() && bytes[it + 1] == 0x4B.toByte() && bytes[it + 2].toInt() == 1 && bytes[it + 3].toInt() == 2 }
        val damaged = bytes.copyOf().also { it[list] = 0 }
        assertTrue("list of files" in assertFailsWith<EpubFormatException> { EpubDocument.open(damaged) }.message.orEmpty())
        // Without its end the file is only cut off, and its chapters are whole (#1438).
        assertTrue(EpubDocument.open(bytes.copyOf(bytes.size - 40)).isCutOff)
    }

    @Test
    fun an_edit_counts_a_chapter_in_another_case() {
        val bytes = book(
            listOf("Text/One.xhtml", "text/two.xhtml", "text/three.xhtml"),
            listOf(
                "OEBPS/text/one.xhtml" to page("<p>one</p>").encodeToByteArray(),
                "OEBPS/text/two.xhtml" to page("<p>two</p>").encodeToByteArray(),
                "OEBPS/text/three.xhtml" to page("""<p>three <a href="ONE.xhtml#x">back</a></p>""").encodeToByteArray(),
            ),
        )
        val shorter = EpubDocument.open(bytes).edit().also { it.removeChapter(1) }.save()
        assertEquals(listOf("one", "three back"), texts(EpubDocument.open(shorter)))
        // A new name reaches the links that write the old one in another case.
        val renamed = EpubDocument.open(bytes).edit().also { it.renameResource("OEBPS/text/one.xhtml", "OEBPS/text/first.xhtml") }.save()
        val doc = EpubDocument.open(renamed)
        assertEquals("OEBPS/text/first.xhtml", doc.chapterPath(0))
        assertEquals(0, doc.pageIndexOfHref(doc.pages[2].links.single().href))
    }
}
