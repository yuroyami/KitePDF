package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubPageSpread
import io.github.yuroyami.kitepdf.epub.EpubSeries
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Books that [EpubBuilder] makes, read again (#1375). */
class EpubBuilderTest {

    private fun EpubDocument.text(chapter: Int): String =
        (0 until pageCountIn(chapter)).joinToString("\n") { page(KiteLocation(chapter, it)).textContent().plainText }.replace(Regex("\\s+"), " ").trim()

    private fun ByteArray.entry(name: String): String = ZipReader(this).read(name)!!.decodeToString()

    @Test
    fun a_book_reads_back_as_it_was_made() {
        val cover = WriteFixtures.png(6, 8)
        val bytes = WriteFixtures.builder().metadata {
            subtitle = "A Story"; creators += EpubContributor("Ada Writer", role = "aut", sortName = "Writer, Ada"); series = EpubSeries("Winds", position = 2.0)
            publisher = "House"; subjects += "Fiction"; accessibility { features += "tableOfContents" }
        }
            .stylesheet("book.css", "p { color: #112233 }")
            .cover(cover)
            .chapter("One", "<p id=\"p\">It was windy.</p>")
            .textChapter("Two", "First line\nsecond line\n\nAnother & more")
            .chapter("Map", WriteFixtures.SVG.encodeToByteArray())
            .tableOfContents(listOf(EpubNavEntry("Part", null, listOf(EpubNavEntry("One!", "chapter-1.xhtml#p"), EpubNavEntry("Two!", "chapter-2.xhtml"))), EpubNavEntry("Map!", "chapter-3.svg")))
            .pageList(listOf(EpubNavEntry("7", "chapter-1.xhtml#p")))
            .build()
        val doc = EpubDocument.open(bytes)
        assertEquals("The Kite", doc.epubMetadata.title)
        assertEquals("A Story", doc.epubMetadata.subtitle)
        assertEquals("Writer, Ada", doc.epubMetadata.creatorDetails.single().sortName)
        assertEquals(EpubSeries("Winds", 2.0), doc.epubMetadata.series)
        assertEquals(1_700_000_000, doc.epubMetadata.modified)
        assertContentEquals(cover, doc.resource(doc.epubMetadata.coverImagePath!!))
        assertEquals(4, doc.chapterCount)
        assertEquals("It was windy.", doc.text(1))
        assertEquals("First line second line Another & more", doc.text(2))
        assertTrue("Harbour" in doc.text(3))
        assertEquals(listOf("Part", "Map!"), doc.tableOfContents.entries.map { it.label })
        assertEquals("p", doc.tableOfContents.entries[0].children[0].fragment)
        assertEquals("7", doc.printPageOf(KiteLocation(1, 0)))
        assertEquals(listOf("cover" to 0, "bodymatter" to 1), doc.landmarks.map { it.type to it.spineIndex })
    }

    @Test
    fun the_same_input_gives_the_same_bytes_and_another_text_another_identifier() {
        fun build(text: String) = WriteFixtures.builder().chapter("One", text).build()
        assertContentEquals(build("<p>a</p>"), build("<p>a</p>"))
        val builder = WriteFixtures.builder().chapter("One", "<p>a</p>")
        assertContentEquals(builder.build(), builder.build(), "a builder builds twice")
        assertNotEquals(EpubDocument.open(build("<p>a</p>")).epubMetadata.identifier, EpubDocument.open(build("<p>b</p>")).epubMetadata.identifier)
    }

    @Test
    fun the_mimetype_is_first_and_stored() {
        val bytes = WriteFixtures.builder().chapter("One", "<p>a</p>").build()
        assertEquals("mimetypeapplication/epub+zip", bytes.decodeToString(30, 58))
        assertEquals(0, bytes[8].toInt() or bytes[28].toInt(), "neither compression nor an extra field")
    }

    @Test
    fun the_manifest_says_what_the_documents_hold() {
        val opf = WriteFixtures.builder()
            .chapter("S", "<p><svg xmlns=\"http://www.w3.org/2000/svg\"/></p>").chapter("M", "<math xmlns=\"http://www.w3.org/1998/Math/MathML\"/>")
            .chapter("J", "<p onclick=\"x()\">a</p>").chapter("R", "<audio src=\"https://example.com/a.mp3\">x</audio>").chapter("P", "<p>plain</p>")
            .build().entry("EPUB/package.opf")
        fun properties(chapter: String) = Regex("<item [^>]*href=\"$chapter\"[^>]*>").find(opf)!!.value.let { Regex("properties=\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
        assertEquals(listOf("svg", "mathml", "scripted", "remote-resources", null), (1..5).map { properties("chapter-$it.xhtml") })
        assertTrue("href=\"https://example.com/a.mp3\"" in opf)
    }

    @Test
    fun an_obfuscated_font_has_the_key_of_the_book() {
        val bytes = WriteFixtures.builder().font("a.ttf", WriteFixtures.font, obfuscate = true).font("b.ttf", WriteFixtures.font).chapter("One", "<p>a</p>").build()
        val zip = ZipReader(bytes)
        assertTrue(!zip.read("EPUB/a.ttf")!!.contentEquals(WriteFixtures.font))
        assertContentEquals(WriteFixtures.font, zip.read("EPUB/b.ttf"))
        assertContentEquals(WriteFixtures.font, EpubDocument.open(bytes).edit().resource("EPUB/a.ttf"))
    }

    @Test
    fun a_fixed_layout_book_keeps_its_pages_and_spreads() {
        val doc = EpubDocument.open(
            WriteFixtures.builder().rendition(EpubLayout.PRE_PAGINATED).rightToLeft()
                .chapter("1", "<p>a</p>") { viewport(300, 400); pageSpread = EpubPageSpread.RIGHT }.chapter("2", "<p>b</p>") { layout = EpubLayout.REFLOWABLE }.build(),
        )
        assertEquals(true, doc.epubMetadata.rightToLeft)
        assertEquals(EpubPageSpread.RIGHT, doc.renditionOf(0).pageSpread)
        assertEquals(listOf(EpubLayout.PRE_PAGINATED, EpubLayout.REFLOWABLE), (0..1).map { doc.renditionOf(it).layout })
    }

    @Test
    fun what_a_validator_would_refuse_is_refused_with_a_reason() {
        fun refused(part: String, build: EpubBuilder.() -> Unit) {
            val e = assertFailsWith<IllegalArgumentException> { WriteFixtures.builder().apply(build).build() }
            assertTrue(part in e.message!!, "'${e.message}' says $part")
        }
        refused("needs a chapter") {}
        refused("none.png") { chapter("One", "<img src=\"none.png\" alt=\"\"/>") }
        refused("#x") { chapter("One", "<p id=\"y\"><a href=\"#x\">a</a></p>") }
        refused("is no chapter") { resource("a.png", WriteFixtures.png()).chapter("One", "<a href=\"a.png\">a</a>") }
        refused("outside the book") { chapter("One", "<img src=\"https://example.com/a.png\" alt=\"\"/>") }
        refused("fallback") { resource("a.tif", byteArrayOf(0x49, 0x49, 42, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0)).chapter("One", "<img src=\"a.tif\" alt=\"\"/>") }
        refused("already") { resource("a.css", ByteArray(0)).stylesheet("A.css", "") }
        refused("a space") { resource("a b.png", WriteFixtures.png()) }
        refused("viewport") { rendition(EpubLayout.PRE_PAGINATED).chapter("One", "<p>a</p>") }
        refused("outside the reading order") { chapter("One", "<p>a</p>").chapter("Two", "<p>b</p>") { linear = false; inContents = false } }
        refused("order of the text") { chapter("One", "<p>a</p>").chapter("Two", "<p>b</p>").tableOfContents(listOf(EpubNavEntry("2", "chapter-2.xhtml"), EpubNavEntry("1", "chapter-1.xhtml"))) }
        assertTrue("title" in assertFailsWith<IllegalArgumentException> { EpubBuilder().chapter("One", "a").build() }.message!!)
    }
}
