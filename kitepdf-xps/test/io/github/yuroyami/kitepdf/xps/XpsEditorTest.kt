package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Each edit is saved and opened again. */
class XpsEditorTest {
    private val ttf = XpsFixtures.squareTtf()
    private val red = XpsBrush.Solid(RgbColor(1.0, 0.0, 0.0))

    /** Four pages in two fixed documents. Page n is 100 + n points wide and has n + 1 letters. */
    private fun source(flavor: XpsFlavor = XpsFlavor.OpenXps): ByteArray = XpsBuilder(flavor).metadata { title = "Old"; authors += "Ada"; subject = "Kept" }
        .page(100.0, 200.0) {
            block(XpsBlock.Paragraph) { text("A", 10.0, 50.0, font(ttf), 20.0) }
            link(XpsLink.Page(2)) { path("M0 0h9v9z", fill = red) }
            link(XpsLink.Name("Place")) { path("M0 0h9v9z", fill = red) }
        }
        .page(101.0, 200.0) { image(XpsFixtures.bmp2x1(), 0.0, 0.0, 10.0, 10.0); text("AA", 10.0, 50.0, font(ttf), 20.0) }
        .newDocument()
        .page(102.0, 200.0) { block(XpsBlock.Paragraph) { text("AAA", 10.0, 50.0, font(ttf), 20.0, name = "Place") } }
        .page(103.0, 200.0) { block(XpsBlock.Paragraph) { text("AAAA", 10.0, 50.0, font(ttf), 20.0) }; link(XpsLink.Page(0)) { path("M0 0h9v9z", fill = red) } }
        .outline(listOf(XpsOutlineItem("Second", XpsLink.Page(1), listOf(XpsOutlineItem("Under", XpsLink.Page(3)))), XpsOutlineItem("Third", XpsLink.Name("Place")), XpsOutlineItem("First", XpsLink.Page(0))))
        .build()

    private fun edit(bytes: ByteArray = source(), change: XpsEditor.() -> Unit): XpsDocument {
        val editor = XpsDocument.open(bytes).edit().apply(change)
        val saved = editor.save()
        assertContentEquals(saved, editor.save(), "a second save gives the same")
        assertEquals(XpsDocument.open(saved).pageCount, editor.pageCount)
        return XpsDocument.open(saved)
    }

    private fun widths(document: XpsDocument): List<Int> = document.pages.map { (it.displayWidth + 0.01).toInt() - 100 }
    private fun letters(document: XpsDocument): List<Int> = document.pages.map { p -> p.textContent().plainText.count { it == 'A' } }

    @Test
    fun a_save_without_a_change_keeps_every_byte() {
        val bytes = source()
        assertContentEquals(bytes, XpsDocument.open(bytes).edit().save())
    }

    @Test
    fun metadata_changes_what_it_sets_only() {
        val bytes = source()
        val saved = edit(bytes) { metadata { title = "New & better"; authors += "Björn" } }
        assertEquals("New & better", saved.metadata.title)
        assertEquals(listOf("Ada", "Björn"), saved.metadata.authors)
        assertEquals("Kept", saved.properties.subject)
        val before = ZipReader(bytes)
        val after = ZipReader(XpsDocument.open(bytes).edit().apply { metadata { title = null } }.save())
        assertEquals(before.names, after.names)
        for (name in before.names) if (name != "docProps/core.xml") assertContentEquals(before.read(name), after.read(name), name)
        assertFalse("title" in after.readText("docProps/core.xml")!!)
        // A document without the part gets one.
        assertEquals("T", edit(XpsFixtures.packageBytes("")) { metadata { title = "T" } }.metadata.title)
    }

    @Test
    fun a_removed_page_takes_its_parts_its_links_and_its_entries_along() {
        val bytes = source()
        val saved = edit(bytes) { removePage(1) }
        assertEquals(listOf(0, 2, 3), widths(saved))
        // The entry of the page leads to the one under it now.
        assertEquals(listOf("Second" to 2, "Third" to 1, "First" to 0), saved.outline.map { it.title to it.pageIndex })
        val names = ZipReader(XpsDocument.open(bytes).edit().apply { removePage(1) }.save()).names
        assertFalse("Documents/1/Pages/2.fpage" in names)
        assertTrue(names.none { it.startsWith("Resources/Images") }, "the picture was on that page only")
        assertTrue(names.any { it.endsWith(".odttf") }, "the font is on the others too")

        val other = edit(bytes) { removePage(2) }
        assertEquals(emptyList(), other.pages[0].hyperlinks.map { it.target })
        assertEquals(listOf("Second", "First"), other.outline.map { it.title })
        assertEquals(listOf(0), other.pages[2].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
    }

    @Test
    fun a_fixed_document_without_pages_goes() {
        val bytes = source()
        val editor = XpsDocument.open(bytes).edit().apply { keepPages(listOf(1, 0)) }
        val saved = XpsDocument.open(editor.save())
        assertEquals(listOf(1, 0), widths(saved))
        assertEquals(listOf("Second", "First"), saved.outline.map { it.title })
        assertTrue(ZipReader(editor.save()).names.none { it.startsWith("Documents/2") })
        assertFailsWith<IllegalArgumentException> { editor.keepPages(emptyList()) }
        assertFailsWith<IllegalArgumentException> { editor.keepPages(listOf(0, 0)) }
        editor.removePage(0)
        assertFailsWith<IllegalArgumentException> { editor.removePage(0) }
    }

    @Test
    fun links_and_outline_follow_pages_that_move() {
        val bytes = source()
        val moved = edit(bytes) { setPageOrder(listOf(3, 2, 1, 0)) }
        assertEquals(listOf(3, 2, 1, 0), widths(moved))
        assertEquals(listOf(4, 3, 2, 1), letters(moved))
        assertEquals(listOf(1, 1), moved.pages[3].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
        assertNotNull(moved.pages[3].hyperlinks[1].targetY)
        assertEquals(listOf(3), moved.pages[0].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
        assertEquals(mapOf("Second" to 2, "Third" to 1, "First" to 3), moved.outline.associate { it.title to it.pageIndex })

        // Page 0 goes into the second document, between its two pages.
        val mixed = edit(bytes) { movePage(0, 2) }
        assertEquals(listOf(1, 2, 0, 3), widths(mixed))
        assertEquals(listOf(1, 1), mixed.pages[2].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
        assertEquals(listOf(2), mixed.pages[3].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
        assertEquals(mapOf("Second" to 0, "Third" to 1, "First" to 2), mixed.outline.associate { it.title to it.pageIndex })
        assertFailsWith<IllegalArgumentException> { edit(bytes) { setPageOrder(listOf(0, 1, 2)) } }
    }

    @Test
    fun the_reading_order_counts_the_pages_where_they_are() {
        fun stories(change: XpsEditor.() -> Unit, document: Int): List<String?> =
            ZipReader(XpsDocument.open(source()).edit().apply(change).save()).let { zip ->
                val text = zip.readText("Documents/$document/Structure/DocumentStructure.struct") ?: return emptyList()
                Regex("Page=\"(\\d+)\"").findAll(text).map { it.groupValues[1] }.toList()
            }
        assertEquals(listOf<String?>("1", "2"), stories({}, 2))
        assertEquals(listOf<String?>("2", "1"), stories({ movePage(2, 3) }, 2))
        assertEquals(listOf<String?>("1"), stories({ removePage(2) }, 2))
        assertEquals(listOf<String?>("1", "2", "3"), stories({ insertPage(3) { block(XpsBlock.Paragraph) { path("M0 0h9v9z", fill = red) } } }, 2))
    }

    @Test
    fun new_pages_go_where_they_are_put() {
        val saved = edit {
            insertPage(0, 150.0, 90.0) { text("AAAAA", 5.0, 40.0, font(ttf), 10.0); link(XpsLink.Page(0)) { path("M0 0h9v9z", fill = red) } }
            addPage(160.0, 90.0) { link(XpsLink.Name("Place")) { path("M0 0h9v9z", fill = red) } }
            insertPage(2, XpsDocument.open(source()).pages[1])
        }
        assertEquals(listOf(50, 0, 1, 1, 2, 3, 60), widths(saved))
        assertEquals(listOf(5, 1, 2, 2, 3, 4, 0), letters(saved))
        // An index means the document at that call: page 0 was the first of the old pages then.
        assertEquals(KiteBookmark.Page(1), saved.pages[0].hyperlinks.single().target)
        assertEquals(KiteBookmark.Page(4), saved.pages[6].hyperlinks.single().target)
        assertFailsWith<IllegalArgumentException> { edit { insertPage(9) { } } }
        assertFailsWith<IllegalArgumentException> { edit { addPage { path("M0 0h9v9z", fill = red, name = "Place") } } }
    }

    @Test
    fun pages_of_another_document_come_over_as_they_are() {
        val other = source(XpsFlavor.Microsoft)
        val saved = edit { appendPages(XpsDocument.open(other), listOf(2, 0)); insertPages(0, XpsDocument.open(other), listOf(3)) }
        assertEquals(listOf(3, 0, 1, 2, 3, 2, 0), widths(saved))
        assertEquals(listOf(4, 1, 2, 3, 4, 3, 1), letters(saved))
        // The links between the pages that came lead to the copies, and those to others are gone.
        assertEquals(listOf(5, 5), saved.pages[6].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
        assertEquals(37.6, saved.pages[6].hyperlinks[1].targetY!!, 20.0)
        assertEquals(emptyList(), saved.pages[0].hyperlinks)
        assertEquals(listOf(3, 3), saved.pages[1].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
        val zip = ZipReader(XpsDocument.open(source()).edit().apply { appendPages(XpsDocument.open(other)) }.save())
        for (name in zip.names) if (name.endsWith(".fpage") || name.endsWith(".rels") || name.endsWith(".frag")) assertFalse("microsoft" in zip.readText(name)!!, name)
        assertEquals(1, zip.names.count { it.endsWith(".odttf") }, "the same font goes in once")
    }

    @Test
    fun a_page_can_come_from_the_document_itself() {
        val saved = edit { appendPages(XpsDocument.open(source())) }
        assertEquals(listOf(0, 1, 2, 3, 0, 1, 2, 3), widths(saved))
        assertEquals(listOf(6, 6), saved.pages[4].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
        assertEquals(listOf(2, 2), saved.pages[0].hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex })
    }

    @Test
    fun relative_references_of_a_foreign_page_keep_their_meaning() {
        val guid = "00112233-4455-6677-8899-aabbccddeeff.odttf"
        fun with(font: ByteArray) = XpsFixtures.packageBytes(
            """<Glyphs Fill="#000000" FontUri="../../Resources/$guid" FontRenderingEmSize="20" OriginX="8" OriginY="40" UnicodeString="A"/>""",
            listOf("Resources/$guid" to font),
        )
        val mine = deobfuscateFont(ttf, guid)!!
        // Another font under the same name: the key is in the name, so only the folder may change.
        val theirs = mine.copyOf().also { it[it.size - 1] = 1 }
        val bytes = XpsDocument.open(with(mine)).edit().apply { appendPages(XpsDocument.open(with(theirs))) }.save()
        val zip = ZipReader(bytes)
        val fonts = zip.names.filter { it.endsWith(guid) }
        assertEquals(2, fonts.size)
        assertContentEquals(theirs, zip.read(fonts[1]))
        assertEquals(listOf(1, 1), letters(XpsDocument.open(bytes)))
        assertContains(zip.readText("Documents/Pages/Kite1.fpage")!!, "FontUri=\"/${fonts[1]}\"")
    }

    @Test
    fun stamps_go_over_and_under_the_content() {
        val bytes = source()
        val saved = XpsDocument.open(bytes).edit().apply {
            stampAbove(0) { text("AAAAA", 5.0, 40.0, font(ttf), 10.0) }
            stampBelow(0) { path("M0 0h50v50h-50z", fill = shared(XpsBrush.LinearGradient(0.0, 0.0, 50.0, 0.0, listOf(XpsGradientStop(0.0, RgbColor.BLACK), XpsGradientStop(1.0, RgbColor.WHITE)))), name = "Mark") }
            outline(listOf(XpsOutlineItem("Mark", XpsLink.Name("Mark"))))
        }.save()
        val zip = ZipReader(saved)
        val page = zip.readText("Documents/1/Pages/1.fpage")!!
        assertTrue(page.indexOf("LinearGradientBrush") < page.indexOf("UnicodeString=\"A\""))
        assertTrue(page.indexOf("UnicodeString=\"A\"") < page.indexOf("UnicodeString=\"AAAAA\""))
        assertEquals(listOf(6, 2, 3, 4), letters(XpsDocument.open(saved)))
        assertEquals(listOf("Mark" to 0), XpsDocument.open(saved).outline.map { it.title to it.pageIndex })
        val before = ZipReader(bytes)
        assertContentEquals(before.read("Documents/1/Pages/2.fpage"), zip.read("Documents/1/Pages/2.fpage"))
        assertFailsWith<IllegalArgumentException> { edit(bytes) { stampAbove(2) { path("M0 0h9", fill = red, name = "Place") } } }
        assertFailsWith<IllegalArgumentException> { edit(bytes) { stampAbove(4) { } } }
    }

    @Test
    fun a_page_changes_its_size_and_its_content_with_it() {
        val saved = edit { resizePage(0, 50.0, 100.0, KiteMatrix.scaling(0.5, 0.5)); resizePage(1, 400.0, 400.0) }
        assertEquals(50.0, saved.pages[0].displayWidth, 0.01)
        assertEquals(400.0, saved.pages[1].displayHeight, 0.01)
        assertEquals(4.5, saved.pages[0].hyperlinks[0].rect.right, 0.01)
        assertEquals(listOf(1, 2, 3, 4), letters(saved))
        assertFailsWith<IllegalArgumentException> { edit { resizePage(0, 0.0, 1.0) } }
    }

    @Test
    fun the_flavour_changes_in_every_part() {
        for (from in XpsFlavor.entries) {
            val bytes = source(from)
            val editor = XpsDocument.open(bytes).edit().apply { flavor = from.other }
            val zip = ZipReader(editor.save())
            for (name in zip.names) if (!name.endsWith(".odttf") && !name.endsWith(".png")) assertFalse(from.namespace in zip.readText(name)!!, name)
            val saved = XpsDocument.open(editor.save())
            assertEquals(from.other, saved.flavor)
            assertEquals(listOf(1, 2, 3, 4), letters(saved))
            assertEquals(3, saved.outline.size)
            // There and back is the same document again.
            assertContentEquals(bytes, saved.edit().apply { flavor = from }.save().let { back -> ZipPackage(ZipReader(back)).toByteArray() })
        }
    }

    @Test
    fun a_signature_goes_and_the_rest_stays() {
        val zip = ZipPackage(ZipReader(source()))
        val rels = zip.read("_rels/.rels")!!.decodeToString()
        zip.put("_rels/.rels", rels.replace("</Relationships>", "<Relationship Type=\"http://schemas.openxmlformats.org/package/2006/relationships/digital-signature/origin\" Target=\"/Signs/origin.psdsor\" Id=\"S1\"/></Relationships>").encodeToByteArray())
        zip.put("Signs/origin.psdsor", ByteArray(0))
        zip.put("Signs/_rels/origin.psdsor.rels", "<Relationships xmlns=\"${XpsNames.RELATIONSHIPS}\"><Relationship Type=\"http://schemas.openxmlformats.org/package/2006/relationships/digital-signature/signature\" Target=\"one.psdsxs\" Id=\"S1\"/></Relationships>".encodeToByteArray())
        zip.put("Signs/one.psdsxs", "<Signature/>".encodeToByteArray())
        val types = zip.read(CONTENT_TYPES)!!.decodeToString()
        zip.put(CONTENT_TYPES, types.replace("</Types>", "<Default Extension=\"psdsor\" ContentType=\"${XpsNames.TYPE_SIGNATURE}origin\"/><Default Extension=\"psdsxs\" ContentType=\"${XpsNames.TYPE_SIGNATURE}xmlsignature+xml\"/></Types>").encodeToByteArray())
        val signed = XpsDocument.open(zip.toByteArray())
        assertTrue(signed.isSigned)
        val editor = signed.edit()
        assertTrue(editor.isSigned)
        val saved = editor.save()
        assertFalse(XpsDocument.open(saved).isSigned)
        assertContentEquals(source(), saved)
    }

    @Test
    fun a_part_in_pieces_becomes_whole_when_it_changes() {
        val zip = ZipPackage(ZipReader(source()))
        for (name in listOf("Documents/1/Pages/1.fpage", "Documents/1/Pages/2.fpage")) {
            val bytes = zip.read(name)!!
            zip.remove(name)
            zip.put("$name/[0].piece", bytes.copyOfRange(0, 100))
            zip.put("$name/[1].piece", bytes.copyOfRange(100, 200))
            zip.put("$name/[2].last.piece", bytes.copyOfRange(200, bytes.size))
        }
        val document = XpsDocument.open(zip.toByteArray())
        assertEquals(listOf(1, 2, 3, 4), letters(document))
        val saved = document.edit().apply { stampAbove(0) { text("A", 0.0, 9.0, font(ttf), 9.0) } }.save()
        assertEquals(listOf(2, 2, 3, 4), letters(XpsDocument.open(saved)))
        val names = ZipReader(saved).names
        assertTrue("Documents/1/Pages/1.fpage" in names)
        assertTrue(names.none { it.startsWith("Documents/1/Pages/1.fpage/") })
        assertEquals(3, names.count { it.startsWith("Documents/1/Pages/2.fpage/") })
    }

    @Test
    fun part_names_are_compared_without_their_case() {
        val zip = ZipPackage(ZipReader(source()))
        zip.rename("Documents/1/Pages/1.fpage", "DOCUMENTS/1/pages/1.FPAGE")
        val document = XpsDocument.open(zip.toByteArray())
        val saved = document.edit().apply { stampAbove(0) { text("A", 0.0, 9.0, font(ttf), 9.0) } }.save()
        assertEquals(listOf(2, 2, 3, 4), letters(XpsDocument.open(saved)))
        assertEquals(1, ZipReader(saved).names.count { it.equals("Documents/1/Pages/1.fpage", ignoreCase = true) })
        assertEquals(listOf(1, 2, 3), widths(XpsDocument.open(document.edit().apply { removePage(0) }.save())))
    }

    @Test
    fun a_font_for_preview_and_print_forbids_a_change_of_its_document() {
        val zip = ZipPackage(ZipReader(XpsBuilder().page { text("A", 0.0, 9.0, font(ttf), 9.0) }.build()))
        val font = zip.names.single { it.endsWith(".odttf") }
        zip.put("Documents/1/_rels/FixedDocument.fdoc.rels", "<Relationships xmlns=\"${XpsNames.RELATIONSHIPS}\"><Relationship Type=\"${XpsFlavor.OpenXps.namespace}/restricted-font\" Target=\"/$font\" Id=\"R1\"/></Relationships>".encodeToByteArray())
        val editor = XpsDocument.open(zip.toByteArray()).edit()
        assertFailsWith<IllegalStateException> { editor.stampAbove(0) { } }
        assertFailsWith<IllegalStateException> { editor.addPage { } }
        // The properties are of the package, not of the fixed document.
        editor.metadata { title = "T" }
        assertEquals("T", XpsDocument.open(editor.save()).metadata.title)
        assertFailsWith<IllegalStateException> { edit { appendPages(XpsDocument.open(zip.toByteArray())) } }
    }

    @Test
    fun a_file_with_faults_can_still_be_edited() {
        // No types for the parts, no namespace in the document, and no relationships of the page.
        val bytes = XpsFixtures.packageBytes("""<Path Data="M0,0 L9,9 0,9z" Fill="#000000" FixedPage.NavigateUri="nowhere.fpage"/>""")
        val saved = edit(bytes) { stampAbove(0) { text("A", 0.0, 9.0, font(ttf), 9.0) }; addPage(120.0, 90.0) { } }
        assertEquals(2, saved.pageCount)
        assertEquals(1, letters(saved)[0])
        assertNull(XpsDocument.openOrNull(ByteArray(30)))
    }

    @Test
    fun a_name_with_markup_in_it_stays_a_name() {
        // No producer may write such names (ECMA-388, 14.5), and a file can have them all the same.
        val zip = ZipPackage(ZipReader(XpsFixtures.packageBytes("""<Path Data="M0,0 L9,9 0,9z" Fill="#000000" FixedPage.NavigateUri="Page%201.fpage#c&quot;d"/>""")))
        zip.put(
            "Documents/One.fdoc",
            """<FixedDocument><PageContent Source="Pages/Page%201.fpage"><PageContent.LinkTargets><LinkTarget Name="a&quot;&lt;b"/></PageContent.LinkTargets></PageContent></FixedDocument>""".encodeToByteArray(),
        )
        val editor = XpsDocument.open(source()).edit().apply { appendPages(XpsDocument.open(zip.toByteArray())) }
        val bytes = editor.save()
        assertEquals(4, XpsDocument.open(bytes).pages.last().hyperlinks.map { (it.target as KiteBookmark.Page).pageIndex }.single())
        val markup = ZipReader(bytes).readText("Documents/2/FixedDocument.fdoc")!!
        for (name in listOf("a&quot;&lt;b", "c&quot;d")) assertContains(markup, " Name=\"$name\"/>")
    }

    /** What lies below the levels that are kept is a flat row, which cost the square of its length. */
    @Test
    fun an_outline_that_only_goes_down_is_read_in_one_go() {
        fun read(entries: List<Triple<String, String, String>>) {
            var made = 0
            assertEquals(listOf(65), outlineTree(entries) { _, _, children: List<Int> -> made++; 1 + (children.maxOrNull() ?: 0) })
            assertEquals(entries.size, made)
        }
        fun entries(count: Int) = List(count) { Triple("${it + 1}", "$it", "#n") }
        val quarter = entries(75_000)
        val all = entries(300_000)
        endsWithin(10.seconds, reference = { read(quarter) }) { read(all) }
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
    fun a_save_in_place_keeps_the_document_where_it_is() {
        val before = source()
        val file = Memory(before)
        val editor = XpsDocument.open(before).edit()
        editor.metadata { title = "In place" }
        editor.saveInPlace(file)
        assertContentEquals(before, file.bytes.copyOf(before.size))
        val saved = XpsDocument.open(file.bytes)
        assertEquals("In place", saved.metadata.title)
        assertEquals(widths(XpsDocument.open(before)), widths(saved))
        assertEquals(letters(XpsDocument.open(before)), letters(saved))
    }
}
