package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFixtures
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** An edit keeps the text of the files that it changes, whatever encoding they are in (#1412). */
class EpubEditEncodingTest {

    /** The bytes of [s], one for each character, so `\u00E9` is the byte E9. */
    private fun raw(s: String) = ByteArray(s.length) { s[it].code.toByte() }

    private fun chapter(head: String, body: String, declaration: String = "") =
        "$declaration<html xmlns=\"http://www.w3.org/1999/xhtml\"><head>$head<title>T</title><link rel=\"stylesheet\" href=\"s.css\"/></head>" +
            "<body><p>$body <a href=\"b.xhtml\">next</a> <img src=\"pic.png\" alt=\"\"/></p></body></html>"

    private fun book(first: ByteArray, css: ByteArray = "p { color: red }".encodeToByteArray()): EpubEditor {
        val items = listOf("nav.xhtml" to "application/xhtml+xml", "a.xhtml" to "application/xhtml+xml", "b.xhtml" to "application/xhtml+xml", "s.css" to "text/css", "pic.png" to "image/png")
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="u"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="u">x</dc:identifier><dc:title>T</dc:title><dc:language>en</dc:language></metadata><manifest>
""" + items.mapIndexed { i, (name, type) -> "<item id=\"i$i\" href=\"$name\" media-type=\"$type\"${if (i == 0) " properties=\"nav\"" else ""}/>" }.joinToString("\n") +
            "\n</manifest><spine><itemref idref=\"i1\"/><itemref idref=\"i2\"/></spine></package>"
        return EpubDocument.open(
            EpubFixtures.storedZip(
                listOf(
                    "mimetype" to "application/epub+zip".encodeToByteArray(),
                    "META-INF/container.xml" to PackageSkeleton.container("content.opf").encodeToByteArray(),
                    "content.opf" to opf.encodeToByteArray(),
                    "nav.xhtml" to PackageSkeleton.nav("T", null, listOf(NavNode("A", "a.xhtml", emptyList()), NavNode("B", "b.xhtml", emptyList()))).encodeToByteArray(),
                    "a.xhtml" to first,
                    "b.xhtml" to chapter("", "Second").encodeToByteArray(),
                    "s.css" to css,
                    "pic.png" to WriteFixtures.png(),
                ),
            ),
        ).edit()
    }

    private fun EpubEditor.saved(name: String): ByteArray = ZipReader(save()).read(name)!!

    /** The edits that change a chapter which the caller did not name. */
    private val edits: List<Pair<String, (EpubEditor) -> Unit>> = listOf(
        "rename" to { it.renameResource("pic.png", "img/pic.png") },
        "remove chapter" to { it.removeChapter(1) },
        "remove resource" to { it.removeResource("pic.png") },
        "add style sheet" to { it.addStylesheet("more.css", "p { margin: 0 }") },
    )

    /** Each edit leaves [text] readable in the first chapter. */
    private fun keeps(first: ByteArray, text: String) {
        for ((name, edit) in edits) {
            val now = book(first).also(edit).saved("a.xhtml")
            val read = TextEncoding.decode(now)
            assertTrue(text in read, "$name: $read")
            assertTrue(!now.contentEquals(first), "$name did not reach the chapter")
        }
    }

    /** Each edit leaves every byte of [part] in the first chapter, and what declares its encoding. */
    private fun keepsBytes(first: ByteArray, part: ByteArray, declaration: String) {
        for ((name, edit) in edits) {
            val now = book(first).also(edit).saved("a.xhtml")
            val hex = now.toHexString()
            assertTrue(part.toHexString() in hex, "$name: ${now.decodeToString()}")
            assertTrue(raw(declaration).toHexString() in hex, "$name: ${now.decodeToString()}")
            assertTrue(!now.contentEquals(first), "$name did not reach the chapter")
        }
    }

    @Test
    fun a_latin_1_chapter_that_a_meta_declares_keeps_its_letters() {
        keeps(raw(chapter("<meta charset=\"windows-1252\"/>", "Caf\u00E9 \u0093quoted\u0094")), "Caf\u00E9 \u201Cquoted\u201D")
        keeps(raw(chapter("<meta http-equiv=\"Content-Type\" content=\"text/html; charset=iso-8859-1\"/>", "Caf\u00E9")), "Caf\u00E9")
    }

    @Test
    fun a_stale_meta_does_not_encode_a_utf_8_chapter_twice() {
        keeps(chapter("<meta charset=\"iso-8859-1\"/>", "Caf\u00E9 \u65E5").encodeToByteArray(), "Caf\u00E9 \u65E5")
        // The caller reads and writes that chapter as it is, too.
        val editor = book(chapter("<meta charset=\"iso-8859-1\"/>", "Caf\u00E9 \u65E5").encodeToByteArray())
        assertTrue("Caf\u00E9 \u65E5" in editor.chapterMarkup(0), editor.chapterMarkup(0))
    }

    @Test
    fun a_chapter_in_an_encoding_that_the_library_cannot_read_keeps_its_bytes() {
        val nihongo = raw("\u0093\u00FA\u0096\u007B\u008C\u00EA \u0095\u005C")
        for (label in listOf("Shift_JIS", "gb2312")) {
            val declaration = "<?xml version=\"1.0\" encoding=\"$label\"?>"
            val first = raw(chapter("", nihongo.map { (it.toInt() and 0xFF).toChar() }.joinToString(""), declaration))
            keepsBytes(first, nihongo, declaration)
            // The text cannot be shown to the caller, so an edit of it is refused, and not saved as garbage.
            val message = assertFailsWith<IllegalArgumentException> { book(first).chapterMarkup(0) }.message.orEmpty()
            assertTrue("a.xhtml" in message && label.lowercase() in message.lowercase(), message)
            assertFailsWith<IllegalArgumentException> { book(first).addChapter("More", first) }
        }
    }

    @Test
    fun a_utf_8_chapter_with_one_bad_byte_keeps_the_others() {
        val first = chapter("", "Caf\u00E9 \u65E5\u672C").encodeToByteArray() + raw("<!-- \u00E9 -->")
        keepsBytes(first, "Caf\u00E9 \u65E5\u672C".encodeToByteArray(), "<!-- \u00E9 -->")
        val editor = book(first)
        assertTrue("Caf\u00E9 \u65E5\u672C" in editor.chapterMarkup(0), editor.chapterMarkup(0))
    }

    @Test
    fun a_new_link_text_of_a_chapter_with_a_bad_byte_is_written_in_ascii() {
        val nav = raw("<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>T</title></head><body>\u00E9</body></html>")
        val editor = book(nav)
        editor.renameResource("b.xhtml", "b\u00E9.xhtml")
        assertTrue("<a href=\"b%C3%A9.xhtml\"" in book(raw(chapter("", "\u00E9"))).also { it.renameResource("b.xhtml", "b\u00E9.xhtml") }.saved("a.xhtml").decodeToString())
        assertContentEquals(nav, editor.saved("a.xhtml"), "nothing in it names the file")
    }

    @Test
    fun a_style_sheet_keeps_its_encoding() {
        val css = raw("@charset \"iso-8859-1\";\n.caf\u00E9::before { content: \"\u00E9\" }\np { background: url(pic.png) }\n")
        val renamed = book(chapter("", "x").encodeToByteArray(), css).also { it.renameResource("pic.png", "img/pic.png") }.saved("s.css")
        assertContentEquals(raw("@charset \"iso-8859-1\";\n.caf\u00E9::before { content: \"\u00E9\" }\np { background: url(img/pic.png) }\n"), renamed)
        val removed = book(chapter("", "x").encodeToByteArray(), css).also { it.removeResource("pic.png") }.saved("s.css")
        assertContentEquals(raw("@charset \"iso-8859-1\";\n.caf\u00E9::before { content: \"\u00E9\" }\np { background: none }\n"), removed)
        // Without an @charset, one byte that is no UTF-8 does not change the rest of the sheet either.
        val mixed = ".caf\u00E9 { background: url(pic.png) }".encodeToByteArray() + raw("/* \u00E9 */")
        val now = book(chapter("", "x").encodeToByteArray(), mixed).also { it.renameResource("pic.png", "p.png") }.saved("s.css")
        assertContentEquals(".caf\u00E9 { background: url(p.png) }".encodeToByteArray() + raw("/* \u00E9 */"), now)
    }

    @Test
    fun a_link_in_latin_1_follows_the_file_that_it_names() {
        val css = raw("p { background: url(\"b\u00E9.png\") }")
        val editor = book(chapter("", "x").encodeToByteArray(), css)
        editor.addResource("b\u00E9.png", WriteFixtures.png())
        editor.renameResource("b\u00E9.png", "c.png")
        assertEquals("p { background: url(\"c.png\") }", editor.saved("s.css").decodeToString())
    }

    @Test
    fun a_chapter_of_an_unknown_encoding_is_refused_where_it_has_to_be_written_again() {
        val first = raw(chapter("", "\u0093\u00FA", "<?xml version=\"1.0\" encoding=\"Shift_JIS\"?>"))
        val old = EpubDocument.open(WriteFixtures.epub2()).edit()
        val before = old.chapterCount
        assertFailsWith<IllegalArgumentException> { old.appendChapters(EpubDocument.open(book(first).save())) }
        assertEquals(before, old.chapterCount)
    }
}
