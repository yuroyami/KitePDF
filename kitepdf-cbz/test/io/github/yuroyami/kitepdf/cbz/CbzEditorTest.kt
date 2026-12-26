package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.tar.TarWriter
import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.ArraySource
import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.bmp
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What [CbzEditor] changes, and what it leaves alone (#1374). The width of a page tells which one it is. */
class CbzEditorTest {

    private val info = """
        <?xml version="1.0"?>
        <!-- by hand -->
        <ComicInfo xmlns:x='urn:x'>
          <Title>Old</Title>
          <x:Rack  a = '1'>kept &amp; safe</x:Rack>
          <Month>99</Month>
          <Writer>A,B</Writer>
          <PageCount>4</PageCount>
          <Pages>
            <Page Image='0' Type="FrontCover" x:mark="zero"/>
            <Page Image="1"/>
            <!-- the middle -->
            <Page Image="2" Bookmark="Two" Unknown="u2"/>
            <Page Image="3" Type="Letters"/>
            <Page Image="4" Bookmark="Nowhere"/>
          </Pages>
        </ComicInfo>
    """.trimIndent()

    /** Four pages of the widths 1 to 4, with junk and metadata between them. */
    private fun comic(xml: String? = info, vararg names: String = arrayOf("p1.bmp", "p2.bmp", "p3.bmp", "p4.bmp")): ByteArray = CbzFixtures.storedZip(
        names.mapIndexed { i, n -> n to bmp(i + 1) } + listOf("Thumbs.db" to byteArrayOf(9), "__MACOSX/._p1.bmp" to byteArrayOf(8)) +
            listOfNotNull(xml?.let { "comicinfo.XML" to it.encodeToByteArray() }),
    )

    private fun edited(bytes: ByteArray = comic(), block: CbzEditor.() -> Unit): ByteArray = CbzDocument.open(bytes).edit().apply(block).save()
    private fun widths(doc: CbzDocument) = doc.pages.map { it.displayWidth.toInt() }
    private fun widths(bytes: ByteArray) = widths(CbzDocument.open(bytes))
    private fun text(bytes: ByteArray) = ZipReader(bytes).read("comicinfo.XML")!!.decodeToString()

    @Test
    fun a_change_of_the_metadata_alone_leaves_every_other_byte_equal() {
        val before = comic()
        val after = edited(before) { metadata { title = "New & better"; genres += "Drama"; year = 2026 } }
        val a = ZipReader(before); val b = ZipReader(after)
        assertEquals(a.names.toList(), b.names.toList())
        for (n in a.names) if (n != "comicinfo.XML") assertContentEquals(a.read(n), b.read(n), n)
        val expected = info.replace("<Title>Old</Title>", "<Title>New &amp; better</Title>\n  <Year>2026</Year>")
            .replace("<Writer>A,B</Writer>", "<Writer>A,B</Writer>\n  <Genre>Drama</Genre>")
        assertEquals(expected, text(after))
        assertEquals(2026, CbzDocument.open(after).comicMetadata!!.year)
    }

    @Test
    fun a_save_without_a_change_gives_the_same_archive() {
        val before = comic()
        assertContentEquals(before, edited(before) { metadata { title = "Old"; writers = listOf("A", "B") } })
        assertContentEquals(before, edited(before) {})
    }

    @Test
    fun the_comment_of_the_archive_stays() {
        // Some programs keep metadata as JSON there. The last two bytes of the archive are the length of the comment.
        val comment = "{\"appID\":\"x\"}".encodeToByteArray()
        val plain = comic()
        val before = plain.copyOf(plain.size - 2) + byteArrayOf(comment.size.toByte(), 0) + comment
        val after = edited(before) { removePage(0); metadata { title = "T" } }
        assertContentEquals(comment, after.copyOfRange(after.size - comment.size, after.size))
        assertEquals(listOf(2, 3, 4), widths(after))
    }

    @Test
    fun a_removed_page_takes_its_record_along_and_the_others_follow() {
        val out = edited { removePage(1) }
        val doc = CbzDocument.open(out)
        assertEquals(listOf(1, 3, 4), widths(doc))
        assertEquals(listOf("p1.bmp", "p3.bmp", "p4.bmp"), doc.entryNames)
        assertEquals("Two" to 1, doc.outline.single().let { it.title to it.pageIndex })
        assertEquals("3", doc.comicMetadata!!.fields["pagecount"])
        assertEquals("u2", doc.comicMetadata!!.pages[1].attributes["unknown"])
        assertTrue("<!-- the middle -->" in text(out) && "<x:Rack  a = '1'>kept &amp; safe</x:Rack>" in text(out) && "<Month>99</Month>" in text(out))
        assertFalse("Nowhere" in text(out), "a record of a page that is not there would name the next page to come")
        assertNull(ZipReader(out).read("p2.bmp"))
        assertContentEquals(byteArrayOf(9), ZipReader(out).read("Thumbs.db"))
        assertContentEquals(byteArrayOf(8), ZipReader(out).read("__MACOSX/._p1.bmp"))
    }

    @Test
    fun moved_pages_carry_their_records_and_only_they_get_new_names() {
        val out = edited { movePage(2, 0) }
        val doc = CbzDocument.open(out)
        assertEquals(listOf(3, 1, 2, 4), widths(doc))
        assertEquals(listOf("p0.bmp", "p1.bmp", "p2.bmp", "p4.bmp"), doc.entryNames)
        assertEquals(listOf(0, 1, 2, 3), doc.comicMetadata!!.pages.map { it.image })
        assertEquals("u2", doc.comicMetadata!!.pages[0].attributes["unknown"])
        assertEquals("zero", doc.comicMetadata!!.pages[1].attributes.entries.first { "mark" in it.key }.value)
        assertEquals(1, doc.coverIndex)
        assertContentEquals(bmp(3), ZipReader(out).read("p0.bmp"))
        assertEquals(listOf(4, 3, 2, 1), widths(edited { setPageOrder(listOf(3, 2, 1, 0)) }))
        assertEquals(listOf(2, 1, 3, 4), widths(edited { movePage(0, 1) }))
    }

    @Test
    fun an_inserted_page_goes_between_the_names_of_its_neighbours() {
        val out = edited {
            insertPage(2, bmp(20), type = CbzPageType.Advertisement)
            insertPage(3, bmp(21))
            insertPage(0, bmp(22), bookmark = "Front")
            addPage(bmp(23), name = "z last")
        }
        val doc = CbzDocument.open(out)
        assertEquals(listOf(22, 1, 2, 20, 21, 3, 4, 23), widths(doc))
        assertEquals(listOf("p0.bmp", "p1.bmp", "p2.bmp", "p2_1.bmp", "p2_2.bmp", "p3.bmp", "p4.bmp", "z last.bmp"), doc.entryNames)
        val m = doc.comicMetadata!!
        assertEquals((0..7).toList(), m.pages.map { it.image })
        assertEquals(20, m.pages[3].imageWidth)
        assertEquals("Advertisement", m.pages[3].type)
        assertEquals(listOf(0 to "Front", 5 to "Two"), doc.outline.map { it.pageIndex to it.title })
        assertEquals(8, m.pageCount)
    }

    @Test
    fun pages_stay_in_their_folder_and_names_without_room_are_numbered_again() {
        val folders = CbzDocument.open(edited(comic(null, "c1/a.bmp", "c1/b.bmp", "c2/a.bmp", "c2/b.bmp")) { insertPage(1, bmp(9)); movePage(0, 4) })
        assertEquals(listOf(9, 2, 3, 4, 1), widths(folders))
        assertEquals("c2/b_1.bmp", folders.entryNames.last())
        assertTrue(folders.entryNames.first().startsWith("c1/"))
        val tight = CbzDocument.open(edited(comic(null, "0.bmp", "0_1.bmp", "0_2.bmp", "0_3.bmp")) { repeat(3) { insertPage(0, bmp(10 + it)) } })
        assertEquals(listOf(12, 11, 10, 1, 2, 3, 4), widths(tight))
    }

    @Test
    fun many_random_edits_keep_the_order_that_a_list_has() {
        var seed = 7
        fun next(n: Int): Int { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return (seed ushr 8) % n }
        var bytes = comic(info, "a/01.bmp", "a/2.bmp", "b.bmp", "b10.bmp")
        var expected = mutableListOf(1, 2, 3, 4)
        assertEquals(expected, widths(bytes))
        repeat(12) { round ->
            val editor = CbzDocument.open(bytes).edit()
            repeat(6) { step ->
                when (next(4)) {
                    0, 1 -> { val at = next(expected.size + 1); val w = 100 + round * 10 + step; editor.insertPage(at, bmp(w)); expected.add(at, w) }
                    2 -> { val f = next(expected.size); val t = next(expected.size); editor.movePage(f, t); expected.add(t, expected.removeAt(f)) }
                    else -> if (expected.size > 2) { val at = next(expected.size); editor.removePage(at); expected.removeAt(at) }
                }
            }
            bytes = editor.save()
            val doc = CbzDocument.open(bytes)
            assertEquals(expected, widths(doc), "round $round")
            assertEquals(expected.size, doc.comicMetadata!!.pageCount)
            val measured = doc.comicMetadata!!.pages.filter { it.imageWidth != null }
            assertEquals(measured.map { expected[it.image] }, measured.map { it.imageWidth!! })
        }
    }

    @Test
    fun a_replaced_page_keeps_its_place_and_record_and_changes_its_extension() {
        val doc = CbzDocument.open(edited { replacePage(2, CbzFixtures.webpLossless6x4()) })
        assertEquals(listOf("p1.bmp", "p2.bmp", "p3.webp", "p4.bmp"), doc.entryNames)
        assertEquals(listOf(1, 2, 6, 4), widths(doc))
        assertEquals("Two", doc.outline.single().title)
        assertEquals(6 to 4, doc.comicMetadata!!.pages[2].let { it.imageWidth to it.imageHeight })
    }

    @Test
    fun a_cover_is_the_only_front_cover() {
        val doc = CbzDocument.open(edited { setCover(2) })
        assertEquals(2, doc.coverIndex)
        assertEquals(listOf(2), doc.comicMetadata!!.pages.filter { CbzPageType.FrontCover in it.types }.map { it.image })
        assertEquals("zero", doc.comicMetadata!!.pages[0].attributes.entries.first { "mark" in it.key }.value)
        assertEquals("Two", doc.comicMetadata!!.pages[2].bookmark)
        assertEquals(0, CbzDocument.open(comic(null)).coverIndex)
    }

    @Test
    fun page_metadata_starts_with_what_the_page_has() {
        val doc = CbzDocument.open(edited {
            pageMetadata(2) { assertEquals("Two", bookmark); assertNull(type); bookmark = null; doublePage = true }
            pageMetadata(3) { assertEquals(CbzPageType.Letters, type); key = "k & <" }
        })
        assertTrue(doc.outline.isEmpty())
        assertTrue(doc.comicMetadata!!.pages[2].doublePage)
        assertEquals("k & <", doc.comicMetadata!!.pages[3].key)
        assertEquals("Letters", doc.comicMetadata!!.pages[3].type)
    }

    @Test
    fun another_comic_is_appended_with_its_records() {
        val other = CbzDocument.open(comic(info.replace("Two", "Other two"), "x1.bmp", "x2.bmp", "x3.bmp", "x4.bmp"))
        val doc = CbzDocument.open(edited { appendPages(other); appendPages(other, 2..2) })
        assertEquals(listOf(1, 2, 3, 4, 1, 2, 3, 4, 3), widths(doc))
        assertEquals(listOf(2 to "Two", 6 to "Other two", 8 to "Other two"), doc.outline.map { it.pageIndex to it.title })
        assertEquals("InnerCover", doc.comicMetadata!!.pages[4].type)
        assertEquals("u2", doc.comicMetadata!!.pages[6].attributes["unknown"])
        assertEquals("Old", doc.metadata.title)
        assertEquals(0, doc.coverIndex)
    }

    @Test
    fun a_range_becomes_a_comic_of_its_own() {
        val editor = CbzDocument.open(comic()).edit()
        editor.keepPages(2..3)
        val doc = CbzDocument.open(editor.save())
        assertEquals(listOf(3, 4), widths(doc))
        assertEquals(listOf(0 to "Two"), doc.outline.map { it.pageIndex to it.title })
        editor.removePage(0); editor.removePage(0)
        assertFailsWith<IllegalArgumentException> { editor.save() }
        editor.addPage(bmp(5))
        assertEquals(listOf(5), widths(editor.save()), "a save that failed leaves the editor usable")
    }

    @Test
    fun a_comic_without_comicinfo_gets_one_only_when_there_is_something_to_say() {
        assertNull(CbzDocument.open(edited(comic(null)) { removePage(0); addPage(bmp(8)) }).comicMetadata)
        val titled = CbzDocument.open(edited(comic(null)) { metadata { title = "T" } })
        assertEquals("T", titled.metadata.title)
        assertEquals(listOf(1, 2, 3, 4), titled.comicMetadata!!.pages.map { it.imageWidth })
        val marked = CbzDocument.open(edited(comic(null)) { setCover(1) })
        assertEquals(1, marked.coverIndex)
        assertNull(marked.metadata.title)
        assertEquals(4, marked.comicMetadata!!.pageCount)
    }

    @Test
    fun a_file_called_comicinfo_that_is_something_else_stays_until_metadata_is_set() {
        val odd = comic("<other/>")
        assertEquals("<other/>", text(edited(odd) { removePage(0) }))
        assertEquals("T", CbzDocument.open(edited(odd) { metadata { title = "T" } }).metadata.title)
    }

    @Test
    fun damaged_metadata_is_written_well_formed_and_loses_nothing_readable() {
        val broken = "<ComicInfo><Title>A &amp; B</Title></Oops><Series a=1 b='2>S</Series><Notes>x & y</Notes><Pages><Page Image='bad' Type='Story'/></Pages>"
        val out = edited(comic(broken)) { metadata { number = "4" } }
        val xml = text(out)
        assertEquals(emptyList(), KiteXml.wellFormednessErrors(xml), xml)
        val m = assertNotNull(CbzDocument.open(out).comicMetadata)
        assertEquals("A & B" to "4", m.title to m.number)
        assertEquals(emptyList(), KiteXml.wellFormednessErrors(text(edited(comic("<ComicInfo><Title>T")) { metadata { title = "U" } })))
    }

    @Test
    fun an_index_that_is_not_there_is_refused() {
        val editor = CbzDocument.open(comic()).edit()
        val calls = listOf<CbzEditor.() -> Unit>(
            { removePage(4) }, { removePage(-1) }, { insertPage(5, bmp(1)) }, { movePage(0, 4) }, { setPageOrder(listOf(0, 1, 2)) },
            { setPageOrder(listOf(0, 1, 2, 2)) }, { keepPages(3..4) }, { keepPages(emptyList()) }, { setCover(9) }, { pageMetadata(4) {} },
            { replacePage(0, "no".encodeToByteArray()) }, { appendPages(CbzDocument.open(comic()), 0..4) },
        )
        for (call in calls) assertFailsWith<IllegalArgumentException> { editor.call() }
        assertEquals(listOf(1, 2, 3, 4), widths(editor.save()))
    }

    @Test
    fun a_rar_a_7z_and_a_tar_comic_are_edited_and_saved_as_cbz() {
        val files = arrayOf("p10.bmp" to bmp(10), "p2.bmp" to bmp(2), "notes.txt" to "hello".encodeToByteArray(), "ComicInfo.xml" to info.encodeToByteArray())
        val archives = mapOf(
            "RAR" to ArchiveFixtures.rar5(*files), "7z" to ArchiveFixtures.sevenZip(*files),
            "TAR" to TarWriter.write(files.map { EntrySpec.file(it.first, it.second) }),
        )
        for ((kind, bytes) in archives) {
            assertEquals(kind, CbzDocument.archiveKindOf(bytes))
            for (doc in listOf(CbzDocument.open(bytes), CbzDocument.open(ArraySource(bytes)))) {
                val out = doc.edit().apply { insertPage(1, bmp(5)); metadata { title = kind } }.save()
                assertNull(CbzDocument.archiveKindOf(out))
                val zip = ZipReader(out)
                assertEquals(files.map { it.first }.toSet() + "p3.bmp", zip.names, kind)
                assertContentEquals(bmp(10), zip.read("p10.bmp"))
                assertEquals("hello", zip.read("notes.txt")!!.decodeToString())
                assertEquals(listOf(2, 5, 10), widths(out), kind)
                assertEquals(kind, CbzDocument.open(out).metadata.title)
                assertEquals("kept & safe", CbzDocument.open(out).comicMetadata!!.fields.entries.first { "rack" in it.key }.value)
            }
        }
    }

    @Test
    fun a_tar_with_dots_and_roots_in_its_names_becomes_a_clean_zip() {
        val tar = TarWriter.write(listOf("./b/1.bmp", "./b/2.bmp", "./ComicInfo.xml").mapIndexed { i, n ->
            EntrySpec.file(n, if (n.endsWith("xml")) "<ComicInfo><Title>Dot</Title></ComicInfo>".encodeToByteArray() else bmp(i + 1))
        })
        val doc = CbzDocument.open(tar)
        val out = CbzDocument.open(doc.edit().apply { metadata { series = "S" } }.save())
        assertEquals(listOf("b/1.bmp", "b/2.bmp"), out.entryNames)
        assertEquals("Dot", out.metadata.title)
        assertEquals("S", out.comicMetadata!!.series)
    }

    @Test
    fun a_page_that_does_not_decode_ends_the_save_with_a_message() {
        val rar = ArchiveFixtures.rar5("p1.bmp" to bmp(1), "p2.bmp" to bmp(2), damaged = "p2.bmp")
        val doc = CbzDocument.open(rar)
        val e = assertFailsWith<KiteFormatException> { doc.edit().save() }
        assertTrue("p2.bmp" in e.message!!, e.message)
        assertEquals(listOf(1), widths(doc.edit().apply { removePage(1) }.save()))
    }

    @Test
    fun a_large_comic_is_saved_from_a_source_to_a_sink_in_pieces() {
        val big = bmp(1000, 1000, 7)
        val source = ArraySource(CbzFixtures.storedZip(listOf("1.bmp" to big, "2.bmp" to bmp(2))))
        var largest = 0
        var total = 0L
        CbzDocument.open(source).edit().apply { movePage(0, 1); addPage(ArraySource(big)) }.saveTo { _, _, length -> largest = maxOf(largest, length); total += length }
        assertTrue(total > 6_000_000)
        assertTrue(largest <= 64 * 1024, "a piece of $largest bytes")
    }
}
