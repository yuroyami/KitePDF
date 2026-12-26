package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.Deobfuscate
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFixtures
import io.github.yuroyami.kitepdf.epub.EpubIdentifier
import io.github.yuroyami.kitepdf.epub.TocEntry
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Changes of a book with [EpubEditor] (#1375). */
class EpubEditorTest {

    private fun old() = EpubDocument.open(WriteFixtures.epub2()).edit()
    private fun ByteArray.entry(name: String): String = ZipReader(this).read(name)!!.decodeToString()
    private fun labels(e: List<TocEntry>): List<String> = e.flatMap { listOf(it.label) + labels(it.children) }

    @Test
    fun a_second_save_without_a_change_gives_the_same_bytes() {
        val editor = old()
        editor.metadata { title = "New" }
        assertContentEquals(editor.save(), editor.save())
        val three = EpubDocument.open(WriteFixtures.builder().chapter("One", "<p>a</p>").build()).edit()
        three.metadata { title = "New"; modified = 1_800_000_000 }
        assertEquals(1_800_000_000, EpubDocument.open(three.save()).epubMetadata.modified)
        assertContentEquals(three.save(), three.save())
    }

    @Test
    fun an_epub_2_book_stays_one() {
        val editor = old()
        editor.metadata { creators = creators.map { it }; publisher = "House" }
        editor.addChapter("Four", "<section><p>New <mark>text</mark></p></section>")
        val saved = editor.save()
        val opf = saved.entry("OPS/content.opf")
        assertTrue("version=\"2.0\"" in opf && "dcterms:modified" !in opf && "opf:file-as=\"Writer, Ada\"" in opf)
        val chapter = saved.entry(editor.chapterPath(3))
        assertTrue("XHTML 1.1" in chapter && "<section" !in chapter && "<mark" !in chapter, chapter)
        assertTrue("../css/main.css" in chapter, "the style sheet of its neighbour")
        assertTrue("playOrder=\"5\"" in saved.entry("OPS/toc.ncx"))
        assertFailsWith<IllegalArgumentException> { editor.rightToLeft = true }
    }

    @Test
    fun another_identifier_gives_the_fonts_another_key() {
        val editor = old()
        editor.metadata { identifier = "urn:uuid:99999999-4455-6677-8899-aabbccddeeff" }
        val saved = editor.save()
        assertContentEquals(WriteFixtures.font, Deobfuscate.adobe(ZipReader(saved).read("OPS/fonts/a.ttf")!!, "urn:uuid:99999999-4455-6677-8899-aabbccddeeff"))
        assertTrue("urn:uuid:99999999" in saved.entry("OPS/toc.ncx"))
        // An identifier without a UUID has no key for Adobe's method.
        val plain = old().also { it.metadata { identifier = "book" } }.save()
        assertTrue(Deobfuscate.IDPF_ALGORITHM in plain.entry("META-INF/encryption.xml"))
        assertContentEquals(WriteFixtures.font, EpubDocument.open(plain).edit().resource("OPS/fonts/a.ttf"))
    }

    @Test
    fun removing_a_chapter_leaves_no_trace_of_it() {
        val editor = old()
        editor.removeChapter(1)
        val saved = editor.save()
        val doc = EpubDocument.open(saved)
        assertEquals(2, doc.chapterCount)
        assertEquals(listOf("One", "Three"), labels(doc.tableOfContents.entries))
        assertTrue("<a>To part</a> and <a href=\"three.xhtml\">three</a>" in saved.entry("OPS/text/one.xhtml"))
        val ncx = saved.entry("OPS/toc.ncx")
        assertEquals(listOf("1", "2"), Regex("playOrder=\"(\\d+)\"").findAll(ncx).map { it.groupValues[1] }.toList())
        assertFalse("<guide" in saved.entry("OPS/content.opf"))
        assertNull(ZipReader(saved).read("OPS/text/two.xhtml"))
        editor.removeChapter(1)
        assertFailsWith<IllegalArgumentException> { editor.removeChapter(0) }
    }

    @Test
    fun a_rename_reaches_every_link_and_nothing_else() {
        val editor = old()
        editor.renameResource("OPS/images/pic\u00E9.png", "OPS/art/a&b.png")
        editor.renameResource("OPS/text/two.xhtml", "OPS/part/two.xhtml")
        editor.renameResource("OPS/fonts/a.ttf", "OPS/f.ttf")
        val saved = editor.save()
        val was = WriteFixtures.epub2().entry("OPS/text/one.xhtml")
        assertEquals(was.replace("../images/pic%C3%A9.png", "../art/a%26b.png").replace("\"two.xhtml#part", "\"../part/two.xhtml#part"), saved.entry("OPS/text/one.xhtml"))
        assertTrue("url(../f.ttf)" in saved.entry("OPS/css/main.css"))
        assertTrue("OPS/f.ttf" in saved.entry("META-INF/encryption.xml"))
        assertTrue("href=\"../css/main.css\"" in saved.entry("OPS/part/two.xhtml"))
        assertEquals(listOf("OPS/part/two.xhtml", "OPS/part/two.xhtml"), EpubDocument.open(saved).tableOfContents.entries[1].let { listOf(it.href, it.children[0].href) })
    }

    @Test
    fun moving_chapters_moves_their_entries() {
        val editor = old()
        editor.moveChapter(2, 0)
        val doc = EpubDocument.open(editor.save())
        assertEquals("OPS/text/three.xhtml", doc.chapterPath(0))
        assertEquals(listOf("Three", "One", "Two", "Part"), labels(doc.tableOfContents.entries))
        assertFailsWith<IllegalArgumentException> { editor.setChapterOrder(listOf(0, 1)) }
    }

    @Test
    fun keeping_a_chapter_drops_what_only_the_others_used() {
        val editor = old()
        editor.keepChapters(listOf(2))
        assertEquals(setOf("OPS/toc.ncx", "OPS/css/main.css", "OPS/fonts/a.ttf", "OPS/text/three.xhtml"), editor.resourceNames.toSet())
        assertEquals(1, EpubDocument.open(editor.save()).chapterCount)
    }

    @Test
    fun removing_a_picture_leaves_its_text() {
        val editor = old()
        editor.removeResource("OPS/images/pic\u00E9.png")
        assertTrue("<p><span>A pic</span></p>" in editor.save().entry("OPS/text/one.xhtml"))
    }

    @Test
    fun a_replaced_picture_of_another_type_gets_another_name() {
        val editor = old()
        val gif = "GIF89a".encodeToByteArray() + byteArrayOf(1, 0, 1, 0, 0, 0, 0, 0x3B)
        assertEquals("OPS/images/pic\u00E9.gif", editor.replaceResource("OPS/images/pic\u00E9.png", gif))
        val saved = editor.save()
        assertTrue("../images/pic%C3%A9.gif" in saved.entry("OPS/text/one.xhtml") && "image/gif" in saved.entry("OPS/content.opf"))
    }

    @Test
    fun another_book_goes_under_an_entry_of_its_own() {
        val editor = EpubDocument.open(WriteFixtures.builder().font("a.ttf", WriteFixtures.font, obfuscate = true).chapter("One", "<p>a</p>").build()).edit()
        editor.appendChapters(EpubDocument.open(WriteFixtures.epub2()), listOf(0, 1))
        val saved = editor.save()
        val doc = EpubDocument.open(saved)
        assertEquals(3, doc.chapterCount)
        assertEquals(listOf("One", "Old Book", "One", "Two", "Part"), labels(doc.tableOfContents.entries))
        assertContentEquals(WriteFixtures.font, doc.edit().resource("EPUB/book2/fonts/a.ttf"))
        assertTrue("<!DOCTYPE html>" in saved.entry("EPUB/book2/text/one.xhtml"))
    }

    @Test
    fun a_change_removes_the_signatures_and_a_locked_file_is_refused() {
        val zip = ZipReader(WriteFixtures.epub2())
        val lock = zip.read("META-INF/encryption.xml")!!.decodeToString().replace("http://ns.adobe.com/pdf/enc#RC", "http://www.w3.org/2001/04/xmlenc#aes256-cbc").replace("fonts/a.ttf", "images/pic%C3%A9.png")
        val bytes = EpubFixtures.storedZip(zip.names.map { it to if (it == "META-INF/encryption.xml") lock.encodeToByteArray() else zip.read(it)!! } + ("META-INF/signatures.xml" to "<signatures/>".encodeToByteArray()))
        val editor = EpubDocument.open(bytes).edit()
        assertTrue("META-INF/signatures.xml" in ZipReader(editor.save()).names)
        assertTrue("encrypted" in assertFailsWith<IllegalArgumentException> { editor.replaceResource("OPS/images/pic\u00E9.png", WriteFixtures.png(9, 9)) }.message!!)
        editor.removeChapter(2)
        assertFalse("META-INF/signatures.xml" in ZipReader(editor.save()).names)
    }

    @Test
    fun a_text_file_becomes_an_epub() {
        val doc = EpubDocument.openText("One.\n\nTwo & three.".encodeToByteArray(), title = "Notes")
        val saved = EpubDocument.open(doc.edit().save())
        assertEquals("Notes", saved.epubMetadata.title)
        assertTrue(saved.epubMetadata.identifier!!.startsWith("urn:uuid:"))
        assertEquals(doc.pageCount, saved.pageCount)
        assertEquals(doc.edit().also { it.metadata { modified = 5 } }.save().toList(), doc.edit().also { it.metadata { modified = 5 } }.save().toList())
    }

    @Test
    fun a_font_whose_key_is_no_unique_identifier_stays_whole() {
        // The unique identifier is an ISBN, and Adobe's key comes from the UUID after it.
        val zip = ZipPackage(ZipReader(WriteFixtures.epub2()))
        val uuid = "urn:uuid:00112233-4455-6677-8899-aabbccddeeff"
        val opf = zip.read("OPS/content.opf")!!.decodeToString()
            .replace("opf:scheme=\"UUID\">$uuid<", ">9780000000002</dc:identifier>\n    <dc:identifier>$uuid<")
        zip.put("OPS/content.opf", opf.encodeToByteArray())
        fun editor() = EpubDocument.open(zip.toByteArray()).edit()
        val font = "OPS/fonts/a.ttf"
        assertContentEquals(WriteFixtures.font, editor().resource(font))
        // The other identifiers go, or change, and the font follows.
        for (now in listOf(emptyList(), listOf(EpubIdentifier("urn:uuid:99999999-4455-6677-8899-aabbccddeeff")))) {
            val saved = editor().also { it.metadata { identifiers = now } }.save()
            assertContentEquals(WriteFixtures.font, EpubDocument.open(saved).edit().resource(font), "$now")
        }
    }

    /** A file in memory that a save changes in place. */
    private class Memory(var bytes: ByteArray) : KiteByteTarget {
        override val size: Long get() = bytes.size.toLong()
        override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
            this.bytes = this.bytes.copyOf(maxOf(this.bytes.size, position.toInt() + length)).also { bytes.copyInto(it, position.toInt(), offset, offset + length) }
        }
        override fun truncate(size: Long) { bytes = bytes.copyOf(size.toInt()) }
    }

    @Test
    fun a_save_in_place_keeps_the_book_where_it_is() {
        val before = WriteFixtures.epub2()
        val file = Memory(before)
        val editor = EpubDocument.open(before).edit()
        editor.saveInPlace(file)
        assertContentEquals(before, file.bytes, "nothing changed, so nothing is written")
        editor.metadata { title = "In place" }
        editor.saveInPlace(file)
        assertContentEquals(before, file.bytes.copyOf(before.size))
        // EPUB 3.3, 4.3: the type is the first file, and stored.
        assertEquals("mimetypeapplication/epub+zip", file.bytes.copyOfRange(30, 58).decodeToString())
        assertEquals("mimetype", ZipReader(file.bytes).names.first())
        assertEquals(0, ZipReader(file.bytes).entry("mimetype")!!.method)
        val saved = EpubDocument.open(file.bytes)
        assertEquals("In place", saved.metadata.title)
        val whole = EpubDocument.open(editor.save())
        assertEquals(whole.pages.map { it.extractText() }, saved.pages.map { it.extractText() })
    }

    @Test
    fun a_save_in_place_after_a_failed_one_or_after_another_save_writes_the_change() {
        val before = WriteFixtures.epub2()
        fun titleOf(file: Memory) = EpubDocument.open(file.bytes).metadata.title
        val file = Memory(before)
        val full = object : KiteByteTarget by file {
            var room = before.size + 100L
            override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
                check(position + length <= room) { "no space is left" }
                file.write(position, bytes, offset, length)
            }
        }
        val editor = EpubDocument.open(before).edit().apply { metadata { title = "New" } }
        assertFailsWith<IllegalStateException> { editor.saveInPlace(full) }
        assertContentEquals(before, file.bytes)
        full.room = Long.MAX_VALUE
        editor.saveInPlace(full)
        assertEquals("New", titleOf(file))
        val after = file.bytes
        editor.saveInPlace(full)
        assertContentEquals(after, file.bytes, "the change is in the file already")

        val other = Memory(before)
        val copied = EpubDocument.open(before).edit().apply { metadata { title = "New" } }
        copied.save()
        copied.saveInPlace(other)
        assertEquals("New", titleOf(other))
    }
}
