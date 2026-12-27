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
import kotlin.test.assertFalse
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

    private fun html(head: String, body: String) = "<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>1</title>$head</head><body>$body</body></html>"

    private fun kindle(epub: ByteArray) = ZipReader(MobiBook.convert(EpubDocument.open(epub).edit().saveAsKindle()))

    private fun ZipReader.texts(extension: String) = names.filter { it.endsWith(".$extension") }.map { readText(it)!! }

    /** On its page an inline drawing takes the rules, the colour and the symbols of the page, and its file has them all. */
    @Test
    fun a_drawing_keeps_what_the_page_gives_it() {
        val css = "p { color: #123456 } .bar { fill: #abcdef } svg { width: 7em; transform: rotate(5deg) }"
        val zip = kindle(WriteFixtures.builder().stylesheet("a.css", css).chapter("One",
            "<p><svg xmlns=\"http://www.w3.org/2000/svg\" width=\"0\" height=\"0\"><symbol id=\"kite\"><path d=\"M0 0L9 9\"/></symbol></svg>" +
                "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 9 9\" height=\"3ex\"><rect class=\"bar\" width=\"9\" height=\"9\"/><use href=\"#kite\" fill=\"currentColor\"/></svg></p>").build())
        val drawing = zip.texts("svg").single { "bar" in it }
        assertTrue("#abcdef" in drawing && "#123456" in drawing && "M0 0L9 9" in drawing, drawing)
        assertTrue("rotate" !in drawing, drawing)
        val page = zip.texts("xhtml").single { "<img" in it }
        val img = Regex("<img[^>]*>").findAll(page).last().value
        assertTrue("width:7em" in img.replace(": ", ":") && "height:3ex" in img && "rotate" in img && "height=" !in img, img)
    }

    /** Only a picture that is all of a drawing takes its place. */
    @Test
    fun a_drawing_with_a_picture_and_more_stays_a_drawing() {
        fun svg(attributes: String) = "<p><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 40 60\"><image href=\"map.png\" $attributes/></svg></p>"
        fun drawings(attributes: String) = kindle(WriteFixtures.builder().resource("map.png", png).chapter("One", svg(attributes)).build()).texts("svg").size
        assertEquals(0, drawings("width=\"40\" height=\"60\""))
        assertEquals(1, drawings("width=\"20\" height=\"30\""))
        assertEquals(1, drawings("width=\"40\" height=\"60\" transform=\"rotate(9)\""))
        assertEquals(1, drawings("x=\"5\" width=\"40\" height=\"60\""))
    }

    /** A cover of 1200 by 1800 units on a page of 600 by 900 pixels fills the page and no more. */
    @Test
    fun the_picture_of_a_fixed_page_has_the_size_of_the_page() {
        val page = html("<meta name=\"viewport\" content=\"width=600, height=900\"/>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"100%\" height=\"100%\" viewBox=\"0 0 1200 1800\"><image href=\"map.png\" width=\"1200\" height=\"1800\"/></svg>")
        val read = kindle(WriteFixtures.builder().rendition(EpubLayout.PRE_PAGINATED).resource("map.png", png).chapter("One", page).build())
        val img = read.texts("xhtml").firstNotNullOf { Regex("<img[^>]*>").find(it)?.value }
        assertTrue("width:600px;height:900px" in img, img)
    }

    @Test
    fun one_chapter_that_flows_makes_the_book_flow() {
        val fixed = html("<meta name=\"viewport\" content=\"width=300, height=400\"/>", "<p>Page</p>")
        val epub = WriteFixtures.builder().rendition(EpubLayout.PRE_PAGINATED).chapter("One", fixed)
            .chapter("Two", "<p>Flows.</p>") { layout = EpubLayout.REFLOWABLE }.build()
        assertTrue(!EpubDocument.openMobi(EpubDocument.open(epub).edit().saveAsKindle()).isFixedLayout)
    }

    @Test
    fun a_style_sheet_goes_along_whatever_its_type_and_keeps_its_media() {
        val zip = kindle(WriteFixtures.builder().resource("odd.png", png).resource("odd.txt", "p { color: #010203 }".encodeToByteArray(), fallback = "odd.png")
            .chapter("One", html("<link rel=\"stylesheet\" href=\"odd.txt\"/><link rel=\"stylesheet\" href=\"data:text/css,p%7Bcolor:%23040506%7D\"/><style media=\"print\">p { color: #070809 }</style>", "<p>One</p>")).build())
        val css = zip.texts("css").joinToString("\n")
        for (color in listOf("#010203", "#040506", "#070809")) assertTrue(color in css, "$color in $css")
        val page = zip.texts("xhtml").single { "One" in it && "<link" in it }
        assertEquals(1, Regex("<link[^>]*media=\"print\"").findAll(page).count(), page)
    }

    @Test
    fun a_chapter_without_content_and_a_font_without_bytes_do_not_stop_the_file() {
        for (body in listOf("", "<!-- nothing -->", "<?none?>", " ")) {
            val epub = WriteFixtures.builder().resource("a.ttf", ByteArray(0)).stylesheet("a.css", "@font-face { font-family: A; src: url(a.ttf) }")
                .chapter("One", html("", body)).chapter("Two", "<p>Text</p>").build()
            assertEquals(listOf("Text"), words(EpubDocument.openMobi(EpubDocument.open(epub).edit().saveAsKindle())), body)
        }
    }

    /** An `img` stretches a picture to its box, and a drawing keeps the shape of its viewBox. */
    @Test
    fun a_drawing_of_another_shape_than_its_view_box_stays_a_drawing() {
        fun drawings(attributes: String, css: String = "") = kindle(WriteFixtures.builder().resource("map.png", png).stylesheet("a.css", css).chapter("One",
            "<p><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 40 60\" $attributes><image href=\"map.png\" width=\"40\" height=\"60\"/></svg></p>").build()).texts("svg").size
        for (same in listOf("", "width=\"80\"", "width=\"80\" height=\"120\"", "width=\"100%\" height=\"100%\"")) assertEquals(0, drawings(same), same)
        for (other in listOf("width=\"80\" height=\"40\"", "width=\"100%\" height=\"60\"", "opacity=\".3\"")) assertEquals(1, drawings(other), other)
        assertEquals(1, drawings("", "svg { width: 150px; height: 50px }"), "a rule")
    }

    @Test
    fun the_font_size_and_the_place_of_a_drawing_stay_with_its_box() {
        val book = kindle(WriteFixtures.builder().stylesheet("a.css", "svg { font-size: 30px; translate: 30px 10px }").chapter("One",
            "<p><svg xmlns=\"http://www.w3.org/2000/svg\" width=\"2em\" height=\"2em\"><rect width=\"9\" height=\"9\"/></svg></p>").build())
        val page = book.texts("xhtml").single { "<img" in it }
        assertTrue("font-size:30px" in page && "translate:30px 10px" in page, page)
        assertFalse("translate" in book.texts("svg").single())
    }

    /** The file of the drawing has no text around it, so it names the size that its own lengths and text count from. */
    @Test
    fun a_drawing_names_the_size_of_its_text() {
        val book = kindle(WriteFixtures.builder().stylesheet("a.css", "p { font-size: 2em } svg { font-size: .5em }").chapter("One",
            "<p><svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"90\"><text y=\"20\">A</text></svg></p>").build())
        val style = Regex("<svg[^>]*style=\"([^\"]*)").find(book.texts("svg").single())!!.groupValues[1]
        assertEquals("font-size: 16.0px", style.split(';').last().trim(), style)
    }

    /** Each of many drawings may name one big symbol, and the file does not grow with their product. */
    @Test
    fun many_drawings_that_share_a_big_symbol_stay_small() {
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"9\" height=\"9\">"
        val symbol = "$svg<symbol id=\"s\">${"<g/>".repeat(2000)}</symbol></svg>"
        val book = kindle(WriteFixtures.builder().chapter("One", "<p>$symbol${"$svg<use href=\"#s\"/></svg>".repeat(1000)}</p>").build())
        assertTrue(book.texts("svg").sumOf { it.length } < 2_000_000)
    }

    @Test
    fun a_long_chain_of_imports_ends() {
        val builder = WriteFixtures.builder().chapter("One", "<p>Text</p>")
        for (i in 0 until 3000) builder.resource("s$i.css", "${if (i < 2999) "@import \"s${i + 1}.css\";" else ""} p { color: red }".encodeToByteArray())
        assertTrue("Text" in kindle(builder.stylesheet("a.css", "@import \"s0.css\";").build()).texts("xhtml").joinToString())
    }
}
