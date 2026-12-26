package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubIdentifier
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.write.EpubNavEntry
import io.github.yuroyami.kitepdf.epub.write.KindleCompression
import io.github.yuroyami.kitepdf.epub.write.WriteFixtures
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A book saved as a Kindle file reads back as the same book (#1442). */
class KindleBookTest {

    private val png = WriteFixtures.png()

    /** Paragraphs that no record and no chunk holds alone, with characters of two, three and four bytes across every cut. */
    private fun long(name: String) = (1..700).joinToString("") { "<p id=\"$name$it\">$name $it: the wind — vent d’été — 風 \uD83E\uDE81 &amp; <i>more</i>.</p>" }

    private fun book() = WriteFixtures.builder("The Kite & the Wind").metadata {
        identifiers += EpubIdentifier("9780000000002", "ISBN"); publisher = "House"; subjects += listOf("Wind", "Kites"); published = "2026-12"
    }
        .stylesheet("css/book.css", "@import 'more.css'; @font-face { font-family: Kite; src: url(../Kite.ttf) format('truetype') } p { background: url(../images/map.png) }")
        .resource("css/more.css", "i { color: red }".encodeToByteArray())
        .font("Kite.ttf", WriteFixtures.font, obfuscate = true)
        .cover(png)
        .chapter("One", "<h1>One</h1><p><img src=\"images/map.png\" alt=\"map\"/> <a href=\"two.xhtml#b650\">far</a> <a href=\"https://example.com/\">out</a> <a href=\"#end\">down</a></p>${long("a")}<p id=\"end\">End</p>") { name = "one.xhtml" }
        .chapter("Two", "<div><div>${long("b")}</div></div><p>Behind.</p>") { name = "two.xhtml" }
        .chapter("Three", "<table><tr><td id=\"cell\">Cell</td></tr></table><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 9 9\"><rect width=\"9\" height=\"9\"/></svg><audio src=\"wind.mp3\">No sound.</audio>") { name = "three.xhtml" }
        .resource("wind.mp3", byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 0, 0))
        .resource("images/map.png", png)
        .tableOfContents(listOf(
            EpubNavEntry("One", "one.xhtml", listOf(EpubNavEntry("One, early", "one.xhtml#a30", listOf(EpubNavEntry("Deep", "one.xhtml#a31"))), EpubNavEntry("One, late", "one.xhtml#end"))),
            EpubNavEntry("Two", "two.xhtml", listOf(EpubNavEntry("Two, late", "two.xhtml#b690"))),
            EpubNavEntry("Cell", "three.xhtml#cell"),
        ))
        .build()

    private fun words(d: EpubDocument) = d.pages.flatMap { it.extractText().split(' ', '\n') }.filter { it.isNotEmpty() }

    private fun tree(items: List<KiteOutlineItem>): List<Any> = items.map { listOf(it.title, tree(it.children)) }

    @Test
    fun a_book_reads_back_with_its_text_contents_and_metadata() {
        val source = EpubDocument.open(book())
        assertEquals(listOf(EpubIdentifier("9780000000002", "ISBN")), source.epubMetadata.identifiers)
        for (compression in KindleCompression.entries) {
            val file = source.edit().saveAsKindle(compression)
            assertTrue(EpubDocument.isMobi(file))
            val read = EpubDocument.openMobi(file)
            assertEquals(source.chapterCount, read.chapterCount, "$compression")
            // A Kindle has no player, so the text inside it stands there.
            assertEquals(words(source) + listOf("No", "sound."), words(read), "$compression")
            assertEquals(tree(source.outline), tree(read.outline), "$compression")
            assertEquals(source.metadata.title, read.metadata.title)
            assertEquals("en", read.metadata.language)
            assertEquals("House", read.epubMetadata.publisher)
            assertEquals(listOf("Wind", "Kites"), read.epubMetadata.subjects)
            assertTrue(EpubIdentifier("9780000000002", "ISBN") in read.epubMetadata.identifiers, "${read.epubMetadata.identifiers} of ${source.epubMetadata.identifiers}")
        }
    }

    @Test
    fun each_link_and_each_entry_of_the_contents_goes_to_its_own_place() {
        val zip = ZipReader(MobiBook.convert(EpubDocument.open(book()).edit().saveAsKindle()))
        val parts = zip.names.filter { "part" in it }.associateWith { zip.readText(it)!! }
        val names = parts.keys.map { it.substringAfterLast('/') }
        val links = parts.values.flatMap { t -> Regex("<a href=\"([^\"]*)\"").findAll(t).map { it.groupValues[1] } }
        // The cover page is the first part.
        assertEquals(listOf("${names[2]}#b650", "https://example.com/", "${names[1]}#end"), links)
        val nav = zip.names.first { it.endsWith("nav.xhtml") || it.endsWith(".ncx") }.let { zip.readText(it)!! }
        for (id in listOf("a30", "a31", "end", "b690", "cell")) assertTrue("#$id\"" in nav, "$id: $nav")
    }

    @Test
    fun pictures_styles_drawings_and_fonts_go_along() {
        val zip = ZipReader(MobiBook.convert(EpubDocument.open(book()).edit().saveAsKindle()))
        fun files(extension: String) = zip.names.filter { it.endsWith(".$extension") }
        // The picture and the cover, which are the same bytes under two names.
        for (name in files("png")) assertContentEquals(png, zip.read(name))
        assertTrue(files("png").isNotEmpty())
        assertContentEquals(WriteFixtures.font, zip.read(files("ttf").single()))
        val css = files("css").map { zip.readText(it)!! }
        val main = css.first { "Kite" in it }
        assertTrue("@import" in main && ".css" in main.substringBefore("@font-face"), "the import: $main")
        assertTrue(files("ttf").single().substringAfterLast('/') in main && files("png").any { it.substringAfterLast('/') in main }, main)
        assertTrue("format" !in main, main)
        assertTrue(css.any { "color: red" in it }, css.joinToString("\n----\n") + zip.names)
        assertTrue(zip.readText(files("svg").single())!!.contains(Regex("<(\\w+:)?rect")), files("svg").toString())
        val opf = zip.readText("OEBPS/content.opf")!!
        assertTrue("cover-image" in opf, opf)
        assertTrue(zip.names.none { zip.readText(it).orEmpty().contains("kindle:") })
    }

    @Test
    fun a_fixed_layout_that_reads_from_right_to_left_stays_one() {
        val page = "<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>1</title><meta name=\"viewport\" content=\"width=300, height=400\"/></head><body><p>Page</p></body></html>"
        val source = WriteFixtures.builder().rendition(EpubLayout.PRE_PAGINATED).rightToLeft().chapter("One", page).chapter("Two", page).build()
        val read = EpubDocument.openMobi(EpubDocument.open(source).edit().saveAsKindle())
        assertTrue(read.isFixedLayout && read.metadata.rightToLeft)
        assertEquals(EpubDocument.open(source).pages.map { it.displayWidth to it.displayHeight }, read.pages.map { it.displayWidth to it.displayHeight })
    }

    /** Each text record decodes by itself to 4096 bytes, and the parts of the file lie where the header says. */
    @Test
    fun the_records_are_where_the_header_says() {
        val file = EpubDocument.open(book()).edit().saveAsKindle(KindleCompression.HUFF_CDIC)
        fun u16(at: Int) = (file[at].toInt() and 0xFF shl 8) or (file[at + 1].toInt() and 0xFF)
        fun u32(at: Int) = (u16(at) shl 16) or u16(at + 2)
        val count = u16(76)
        val starts = (0 until count).map { u32(78 + 8 * it) } + file.size
        fun sign(record: Int) = file.decodeToString(starts[record], starts[record] + 4)
        val head = starts[0]
        assertEquals("BOOKMOBI", file.decodeToString(60, 68))
        assertEquals("MOBI", file.decodeToString(head + 16, head + 20))
        assertEquals("EXTH", file.decodeToString(head + 280, head + 284))
        assertEquals((u32(head + 4) + 4095) / 4096, u16(head + 8))
        for ((at, name) in listOf(112 to "HUFF", 192 to "FDST", 200 to "FCIS", 208 to "FLIS", 244 to "INDX", 248 to "INDX", 252 to "INDX")) assertEquals(name, sign(u32(head + at)), "$at")
        assertEquals("CDIC", sign(u32(head + 112) + 1))
        assertEquals("The Kite & the Wind", file.decodeToString(head + u32(head + 84), head + u32(head + 84) + u32(head + 88)))
        assertContentEquals(byteArrayOf(0xE9.toByte(), 0x8E.toByte(), 13, 10), file.copyOfRange(starts[count - 1], file.size))
    }

    @Test
    fun huff_and_cdic_make_the_smaller_file() {
        val text = WriteFixtures.builder().chapter("One", long("a") + long("b") + long("c")).build()
        val sizes = KindleCompression.entries.map { EpubDocument.open(text).edit().saveAsKindle(it).size }
        assertTrue(sizes[1] < sizes[0], "$sizes")
    }
}
