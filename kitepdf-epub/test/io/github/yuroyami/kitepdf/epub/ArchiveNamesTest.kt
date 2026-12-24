package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Names that the archive of a book lists twice (#1184). */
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
        val cut = bytes.copyOf(bytes.size - 40)
        assertTrue("central directory" in assertFailsWith<EpubFormatException> { EpubDocument.open(cut) }.message.orEmpty())
    }
}
