package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.render.encodeJpeg
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Each document is opened again with the reader. */
class XpsBuilderTest {
    private val red = XpsBrush.Solid(RgbColor(1.0, 0.0, 0.0))

    private fun XpsPageScope.square() = path("M10 10h20v20h-20z", fill = red)

    @Test
    fun a_page_has_its_size_and_its_text() {
        for (flavor in XpsFlavor.entries) {
            val bytes = XpsBuilder(flavor).page(300.0, 200.5) { text("AAA", 20.0, 50.0, font(XpsFixtures.squareTtf()), 24.0) }.build()
            val document = XpsDocument.open(bytes)
            assertEquals(flavor, document.flavor)
            assertFalse(document.isSigned)
            assertEquals(300.0, document.pages[0].displayWidth, 1e-3)
            assertEquals(200.5, document.pages[0].displayHeight, 1e-3)
            assertEquals("AAA", document.pages[0].textContent().plainText.trim())
        }
    }

    @Test
    fun the_same_calls_give_the_same_bytes() {
        fun build() = XpsBuilder().metadata { title = "T" }.page { square(); text("A", 0.0, 9.0, font(XpsFixtures.squareTtf()), 9.0) }
        val builder = build()
        val first = builder.build()
        assertContentEquals(first, build().build())
        assertContentEquals(first, builder.build())
        assertEquals("[Content_Types].xml", ZipReader(first).names.first())
    }

    @Test
    fun the_core_properties_come_back() {
        val document = XpsDocument.open(
            XpsBuilder().metadata {
                title = "<Ünï> & 漢"; authors += listOf("Ada", "Lovelace, B."); keywords += listOf("a", "b"); language = "ar-EG"
                created = 1_000_000_000; subject = "S"; contentStatus = "Draft"
            }.page { }.build(),
        )
        assertEquals("<Ünï> & 漢", document.metadata.title)
        assertEquals(listOf("Ada", "Lovelace, B."), document.metadata.authors)
        assertEquals("ar-EG", document.metadata.language)
        val all = document.properties
        assertEquals(listOf("a", "b"), all.keywords)
        assertEquals(1_000_000_000, all.created)
        assertEquals("S", all.subject)
        assertEquals("Draft", all.contentStatus)
        assertEquals(null, all.modified)
    }

    @Test
    fun links_lead_to_addresses_pages_and_names() {
        val document = XpsDocument.open(
            XpsBuilder().page(100.0, 100.0) {
                link("https://example.org/ü?a=1&b=2") { square() }
                link(XpsLink.Page(1)) { square() }
                link(XpsLink.Name("Place")) { square() }
            }.page(100.0, 100.0) { path("M10 40h20v20h-20z", fill = red, name = "Place") }
                .outline(listOf(XpsOutlineItem("One", XpsLink.Page(0), listOf(XpsOutlineItem("Two", XpsLink.Name("Place")))), XpsOutlineItem("Group", null, listOf(XpsOutlineItem("Last", XpsLink.Page(1))))))
                .build(),
        )
        val links = document.pages[0].hyperlinks
        assertEquals("https://example.org/%C3%BC?a=1&b=2", links[0].uri)
        assertEquals(10.0, links[0].rect.left, 0.01)
        assertEquals(KiteBookmark.Page(1), links[1].target)
        assertEquals(null, links[1].targetY)
        assertEquals(40.0, links[2].targetY!!, 0.01)
        assertEquals(listOf("One" to 0, "Group" to 1), document.outline.map { it.title to it.pageIndex })
        assertEquals("Two" to 1, document.outline[0].children.single().let { it.title to it.pageIndex })
    }

    @Test
    fun text_with_awkward_characters_keeps_what_xml_can_hold() {
        val face = XpsFixtures.squareTtf()
        for ((given, wanted) in listOf("{A" to "{A", "A & <A>" to "A & <A>", "A\tA" to "A A", "A\u0001\uD800A" to "AA", "😀A" to "😀A", "\"'" to "\"'")) {
            val page = XpsDocument.open(XpsBuilder().page { text(given, 10.0, 50.0, font(face), 20.0) }.build()).pages[0]
            assertEquals(wanted, page.textContent().plainText.trim(), "for $given")
        }
    }

    @Test
    fun a_right_to_left_line_reads_in_its_order() {
        val page = XpsDocument.open(XpsBuilder().page { text("אבג A דה", 100.0, 50.0, font(XpsFixtures.squareTtf()), 20.0) }.build()).pages[0]
        val said = page.textContent().plainText.filterNot { it.isWhitespace() }
        assertEquals("אבגAדה".toSet(), said.toSet())
        assertContains(said, "אבג")
        assertContains(said, "דה")
    }

    @Test
    fun a_font_goes_in_once_with_its_name_as_its_key() {
        val ttf = XpsFixtures.squareTtf()
        val zip = ZipReader(XpsBuilder().page { text("A", 0.0, 9.0, font(ttf), 9.0) }.page { text("AA", 0.0, 9.0, font(ttf), 9.0) }.build())
        val font = zip.names.single { it.endsWith(".odttf") }
        val plain = deobfuscateFont(zip.read(font)!!, font)!!
        assertEquals(0x00010000, (plain[0].toInt() shl 24) or (plain[1].toInt() shl 16) or (plain[2].toInt() shl 8) or plain[3].toInt())
        assertContains(zip.readText("Documents/1/Pages/_rels/2.fpage.rels")!!, font)
    }

    @Test
    fun a_font_that_may_not_be_embedded_is_refused() {
        assertFailsWith<IllegalArgumentException> { XpsTypeface.load(ByteArray(40)) }
        assertFailsWith<IllegalArgumentException> { XpsTypeface.load(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { XpsTypeface.load(without("hhea")) }
        assertFailsWith<IllegalArgumentException> { XpsTypeface.load(without("head")) }
    }

    /** The font of the tests with another name for its table [tag], so that nobody finds it. */
    private fun without(tag: String): ByteArray {
        val font = XpsFixtures.squareTtf()
        val at = (12 until 200).first { i -> tag.indices.all { font[i + it].toInt() == tag[it].code } }
        return font.also { it[at] = 'z'.code.toByte() }
    }

    @Test
    fun a_page_with_a_damaged_font_goes_over_all_the_same() {
        val markup = """<Path Data="M0,0 L9,9 0,9z" Fill="#000000"/><Glyphs Fill="#000000" FontUri="/f.ttf" FontRenderingEmSize="20" OriginX="8" OriginY="40" UnicodeString="AA"/>"""
        for (tag in listOf("head", "hhea", "hmtx", "cmap", "glyf")) {
            val page = XpsDocument.open(XpsFixtures.packageBytes(markup, listOf("f.ttf" to without(tag)))).pages[0]
            val saved = XpsDocument.open(XpsBuilder().addPage(page).build())
            assertEquals(1, saved.pageCount, tag)
            assertEquals(page.textContent().plainText.isBlank(), saved.pages[0].textContent().plainText.isBlank(), tag)
        }
    }

    @Test
    fun every_mistake_of_a_caller_says_what_is_wrong() {
        fun fails(part: String, draw: XpsPageScope.() -> Unit) {
            val message = assertFailsWith<IllegalArgumentException> { XpsBuilder().page(draw = draw).build() }.message.orEmpty()
            assertTrue(part in message, "$message does not say $part")
        }
        fails("no page") { throw IllegalArgumentException("no page") }
        fails("page 7") { link(XpsLink.Page(7)) { square() } }
        fails("nothing has that name") { link(XpsLink.Name("Gone")) { square() } }
        fails("already") { path("M0 0h1", stroke = XpsStroke(RgbColor.BLACK), name = "A"); path("M0 0h1", stroke = XpsStroke(RgbColor.BLACK), name = "A") }
        fails("path data") { path("hello", fill = red) }
        fails("content box") { contentBox = KiteRectangle(-1.0, 0.0, 10.0, 10.0) }
        fails("flattens") { group(transform = KiteMatrix(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)) { square() } }
        fails("ListItem") { block(XpsBlock.ListItem) { square() } }
        fails("has no place") { rectangle(0.0, 0.0, 9.0, 9.0, XpsBrush.Visual(KiteRectangle(0.0, 0.0, 9.0, 9.0), KiteRectangle(0.0, 0.0, 9.0, 9.0)) { link("https://a.b") { square() } }) }
        assertFailsWith<IllegalArgumentException> { XpsBuilder().build() }
        assertFailsWith<IllegalArgumentException> { XpsBuilder().page(0.0, 10.0) { } }
        assertFailsWith<IllegalArgumentException> { XpsBuilder().printTicket("<a/>".encodeToByteArray()) }
        assertFailsWith<IllegalArgumentException> { XpsLink.Address("no scheme") }
        assertFailsWith<IllegalArgumentException> { XpsLink.Name("1 2") }
        assertFailsWith<IllegalArgumentException> { XpsDrawingOptions(jpegQuality = 0) }
    }

    @Test
    fun the_reading_order_names_what_it_covers() {
        val zip = ZipReader(
            XpsBuilder().page {
                block(XpsBlock.Paragraph) { path("M0 0h9v9z", fill = red, name = "Mine"); square() }
                block(XpsBlock.Table) { block(XpsBlock.TableRow) { block(XpsBlock.TableCell, columnSpan = 2) { group { square(); square() } }; block(XpsBlock.TableCell) { } } }
                block(XpsBlock.Footer) { square() }
            }.build(),
        )
        val story = XmlDocument.parse(zip.read("Documents/1/Structure/Fragments/1.frag")!!)
        val page = XmlDocument.parse(zip.read("Documents/1/Pages/1.fpage")!!)
        val named = page.elements().mapNotNull { it["Name"] }.toList()
        assertEquals(named, story.elements().mapNotNull { it["NameReference"] }.toList())
        assertEquals("Mine", named[0])
        assertEquals(listOf("Content", "Footer"), story.root.elements.map { it["FragmentType"] })
        assertEquals(2, story.elements().count { it.localName == "TableCellStructure" })
        val structure = zip.readText("Documents/1/Structure/DocumentStructure.struct")!!
        assertContains(structure, "<Story StoryName=\"Footer\"><StoryFragmentReference Page=\"1\"/></Story>")
    }

    @Test
    fun a_page_of_another_document_brings_its_links_and_outline() {
        val source = XpsDocument.open(
            XpsBuilder(XpsFlavor.Microsoft).metadata { title = "Source" }
                .page(100.0, 100.0) { link(XpsLink.Name("There")) { square() }; link("https://example.org") { square() }; link(XpsLink.Page(1)) { square() } }
                .page(100.0, 100.0) { square() }
                .page(100.0, 100.0) { path("M10 40h20v20h-20z", fill = red, name = "There") }
                .outline(listOf(XpsOutlineItem("Third", XpsLink.Page(2)), XpsOutlineItem("Second", XpsLink.Page(1)))).build(),
        )
        val taken = XpsDocument.open(XpsBuilder().page { }.addDocument(source, listOf(2, 0)).build())
        assertEquals(3, taken.pageCount)
        assertEquals("Source", taken.metadata.title)
        // The second page did not come, so neither the link nor the entry to it did.
        assertEquals(listOf("Third" to 1), taken.outline.map { it.title to it.pageIndex })
        val links = taken.pages[2].hyperlinks
        assertEquals(listOf(null, "https://example.org"), links.map { it.uri })
        assertEquals(KiteBookmark.Page(1), links[0].target)
        assertEquals(40.0, links[0].targetY!!, 0.01)
    }

    /** Photoshop writes the resolution into a block of its own, which some readers prefer (#1412). */
    @Test
    fun a_jpeg_keeps_no_resolution_of_photoshop() {
        val jpeg = KiteRasterCanvas(16, 16).toRaster().encodeJpeg(80)
        // 8BIM 0x03ED, an empty name, 16 bytes: 300 dots to the inch both ways.
        val resolution = "Photoshop 3.0\u0000".encodeToByteArray() + "8BIM".encodeToByteArray() + byteArrayOf(3, 0xED.toByte(), 0, 0, 0, 0, 0, 16, 1, 44, 0, 0, 0, 1, 0, 1, 1, 44, 0, 0, 0, 1, 0, 1)
        val size = resolution.size + 2
        val marked = jpeg.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xED.toByte(), (size shr 8).toByte(), size.toByte()) + resolution + jpeg.copyOfRange(2, jpeg.size)
        val image = XpsImage.of(marked)
        assertEquals("jpg", image.extension)
        assertFalse("8BIM" in image.bytes.decodeToString())
        assertEquals(16, KiteImageData.fromEncodedImage(image.bytes)?.width)
    }

    @Test
    fun a_picture_that_became_pixels_is_a_jpeg_when_asked() {
        fun build(quality: Int?) = ZipReader(
            XpsBuilder(options = XpsDrawingOptions(jpegQuality = quality)).page(100.0, 100.0) {
                canvas { c ->
                    c.fillPath(XpsPaths.parse("M0 0h50v50h-50z").path, KiteMatrix.IDENTITY, RgbColor(1.0, 0.0, 0.0), false)
                    c.fillPath(XpsPaths.parse("M0 0h50v50h-50z").path, KiteMatrix.IDENTITY, RgbColor(0.0, 1.0, 0.5), false, 1.0, io.github.yuroyami.kitecanvas.vector.KiteBlendMode.Difference)
                }
            }.build(),
        ).names.filter { it.startsWith("Resources/Images/") }.map { it.substringAfterLast('.') }
        assertEquals(listOf("png"), build(null))
        assertEquals(listOf("jpg"), build(80))
    }
}
