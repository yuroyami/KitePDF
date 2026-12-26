package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The reading order of an XPS page follows its StoryFragments part, then its markup (ECMA-388, 16.4.1, #1390). */
class XpsReadingOrderTest {
    private val black = XpsBrush.Solid(RgbColor.BLACK)

    /** A page of 192 by 96 units with [content], the structure [story] and the outline entries [outline]. */
    private fun page(content: String, story: String? = null, outline: String? = null, openXps: Boolean = false, language: String = "en"): List<KiteReadingItem> {
        val ns = if (openXps) "http://schemas.openxps.org/oxps/v1.0" else "http://schemas.microsoft.com/xps/2005/06"
        fun relationship(type: String, target: String) = """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="R1" Type="$ns/$type" Target="$target"/></Relationships>"""
        val named = Regex(""" Name="(\w+)"""").findAll(content).joinToString("") { """<LinkTarget Name="${it.groupValues[1]}"/>""" }
        val parts = arrayListOf(
            "_rels/.rels" to relationship("fixedrepresentation", "S.fdseq"),
            "[Content_Types].xml" to "<Types/>",
            "S.fdseq" to """<FixedDocumentSequence xmlns="$ns"><DocumentReference Source="D/One.fdoc"/></FixedDocumentSequence>""",
            "D/One.fdoc" to """<FixedDocument xmlns="$ns"><PageContent Source="P/1.fpage"><PageContent.LinkTargets>$named</PageContent.LinkTargets></PageContent></FixedDocument>""",
            "D/P/1.fpage" to """<FixedPage xmlns="$ns" Width="192" Height="96" xml:lang="$language">$content</FixedPage>""",
        )
        if (story != null) {
            parts += "D/P/_rels/1.fpage.rels" to relationship("storyfragments", "../Structure/1.frag")
            parts += "D/Structure/1.frag" to story
        }
        if (outline != null) {
            parts += "D/_rels/One.fdoc.rels" to relationship("documentstructure", "Structure/D.struct")
            parts += "D/Structure/D.struct" to """<DocumentStructure xmlns="$ns/documentstructure"><DocumentStructure.Outline><DocumentOutline xml:lang="en">$outline</DocumentOutline></DocumentStructure.Outline></DocumentStructure>"""
        }
        val files = parts.map { it.first to it.second.encodeToByteArray() } + listOf("F.ttf" to XpsFixtures.squareTtf(), "I.bmp" to XpsFixtures.bmp2x1())
        return XpsDocument.open(XpsFixtures.storedZip(files)).pages.single().readingOrder()
    }

    private fun glyphs(text: String, y: Int = 20, more: String = "") =
        """<Glyphs OriginX="8" OriginY="$y" FontRenderingEmSize="10" FontUri="/F.ttf" Fill="#000" UnicodeString="$text" $more/>"""

    private fun image(more: String = "") = """<Path Data="M8 40h40v20h-40z" $more><Path.Fill><ImageBrush ImageSource="/I.bmp" Viewbox="0 0 2 1" Viewport="8 40 40 20" ViewboxUnits="Absolute" ViewportUnits="Absolute"/></Path.Fill></Path>"""

    private fun story(fragments: String) = """<StoryFragments xmlns="http://schemas.microsoft.com/xps/2005/06/documentstructure">$fragments</StoryFragments>"""
    private fun fragment(blocks: String, type: String = "Content") = """<StoryFragment StoryName="S" FragmentType="$type">$blocks</StoryFragment>"""
    private fun paragraph(vararg names: String) = "<ParagraphStructure>${names.joinToString("") { """<NamedElement NameReference="$it"/>""" }}</ParagraphStructure>"

    /** Each item as "type role text". */
    private fun List<KiteReadingItem>.lines() = map { "${it.sourceType} ${it.role} ${it.text}" }

    @Test
    fun the_structure_of_the_page_gives_the_order_and_the_roles() {
        val items = page(
            glyphs("cell two", more = """Name="C2"""") + glyphs("loose") + glyphs("page foot", more = """Name="F"""") +
                glyphs("1.", more = """Name="M1"""") + glyphs("first", more = """Name="L1"""") +
                glyphs("inner", more = """Name="L2"""") + glyphs("a)", more = """Name="M2"""") +
                glyphs("•", more = """Name="M3"""") + glyphs("last", more = """Name="L3"""") +
                glyphs("body", more = """Name="B1"""") + glyphs("text", more = """Name="B2"""") +
                glyphs("cell one", more = """Name="C1"""") + glyphs("page head", more = """Name="H"""") +
                """<Canvas Name="Fig">${image("""AutomationProperties.Name="A dog" AutomationProperties.HelpText="It sits on a mat."""")}${glyphs("Figure 1")}</Canvas>""",
            story(
                fragment(paragraph("H"), "Header") +
                    fragment(
                        "<StoryBreak/><SectionStructure>" + paragraph("B1", "Nowhere", "B2") +
                            """<ListStructure><ListItemStructure Marker="M1">${paragraph("L1")}""" +
                            """<ListStructure><ListItemStructure Marker="M2">${paragraph("M2", "L2")}</ListItemStructure></ListStructure></ListItemStructure>""" +
                            """<ListItemStructure Marker="M3">${paragraph("L3")}</ListItemStructure></ListStructure>""" +
                            "<TableStructure><TableRowGroupStructure><TableRowStructure><TableCellStructure>${paragraph("C1")}</TableCellStructure>" +
                            "<TableCellStructure>${paragraph("C2")}</TableCellStructure></TableRowStructure></TableRowGroupStructure></TableStructure>" +
                            """<FigureStructure><NamedElement NameReference="Fig"/></FigureStructure></SectionStructure>""",
                    ) + fragment(paragraph("F") + paragraph("Nowhere"), "Footer"),
            ),
        )
        assertEquals(
            listOf(
                "Header TEXT page head", "Paragraph TEXT body text", "ListItem LIST_ITEM 1. first", "ListItem LIST_ITEM a) inner", "ListItem LIST_ITEM • last",
                "TableCell TABLE_CELL cell one", "TableCell TABLE_CELL cell two", "Figure IMAGE A dog", "Figure TEXT Figure 1", "Footer TEXT page foot",
                "null TEXT loose",
            ),
            items.lines(),
        )
        val figure = items.single { it.role == KiteRole.IMAGE }
        assertEquals("It sits on a mat.", figure.description)
        assertEquals("en", figure.language)
        // Units of 1/96 inch, in points.
        assertBox(KiteRectangle(6.0, 30.0, 36.0, 45.0), figure.bounds)
    }

    @Test
    fun the_words_and_the_boxes_are_those_of_the_text_of_the_page() {
        val content = glyphs("one", y = 20, more = """Name="A"""") + glyphs("two  three", y = 60, more = """Name="B"""")
        val item = page(content, story(fragment(paragraph("A", "B")))).single()
        val document = XpsDocument.open(XpsFixtures.packageBytes(content.replace("/F.ttf", "/Resources/font.ttf"), listOf("Resources/font.ttf" to XpsFixtures.squareTtf())))
        val lines = document.pages.single().textContent().blocks.flatMap { it.lines }
        assertEquals(lines.joinToString(" ") { it.text.trim() }, item.text)
        assertBox(lines.map { it.bounds }.reduce { a, b -> a.union(b) }, item.bounds)
    }

    @Test
    fun a_page_without_structure_goes_by_its_markup() {
        val items = page(
            glyphs("before") + image() + glyphs("between", more = """xml:lang="fr"""") +
                """<Path Data="M0 0h9" Stroke="#000"/>""" +
                """<Canvas AutomationProperties.Name="A chart" xml:lang="de"><Path Data="M10 10h30v10h-30z" Fill="#F00"/>${glyphs("Jan")}</Canvas>""" +
                """<Path Data="M0 0h9v9z" Fill="#F00" AutomationProperties.Name="Logo" xml:lang="und"/>""",
        )
        assertEquals(
            listOf("null TEXT before", "null IMAGE ", "null TEXT between", "null IMAGE A chart", "null TEXT Jan", "null IMAGE Logo"),
            items.lines(),
        )
        assertEquals(listOf("en", "en", "fr", "de", "de", null), items.map { it.language })
        assertTrue(items.all { it.bounds != null })
        assertEquals(emptyList(), page("""<Path Data="M0 0h9" Stroke="#000"/>"""))
    }

    @Test
    fun a_clip_cuts_the_box_of_a_picture() {
        val item = page("""<Canvas Clip="M8 40h20v10h-20z">${image("""AutomationProperties.Name="Cut"""")}</Canvas>""").single()
        assertBox(KiteRectangle(6.0, 30.0, 21.0, 37.5), item.bounds)
    }

    @Test
    fun a_group_leaves_an_element_that_the_structure_names_to_its_own_place() {
        val content = """<Canvas Name="All">${glyphs("one")}${glyphs("two", more = """Name="Two"""")}${glyphs("three")}</Canvas>"""
        val items = page(content, story(fragment(paragraph("Two") + paragraph("All", "All"))))
        assertEquals(listOf("two", "one three"), items.map { it.text })
    }

    @Test
    fun an_item_that_starts_with_a_list_says_its_marker_first() {
        val items = page(
            glyphs("A.", more = """Name="M"""") + glyphs("in", more = """Name="In""""),
            story(fragment("""<ListStructure><ListItemStructure Marker="M"><ListStructure><ListItemStructure>${paragraph("In")}</ListItemStructure></ListStructure></ListItemStructure></ListStructure>""")),
        )
        assertEquals(listOf("ListItem LIST_ITEM A.", "ListItem LIST_ITEM in"), items.lines())
    }

    @Test
    fun an_outline_entry_with_the_same_words_makes_a_heading() {
        for (openXps in listOf(false, true)) {
            val items = page(
                glyphs("Chapter", more = """Name="H1"""") + glyphs("one", more = """Name="H2"""") + glyphs("Body", more = """Name="B"""") + glyphs("Later", more = """Name="L""""),
                story(fragment(paragraph("H1", "H2") + paragraph("B") + paragraph("L"))),
                """<OutlineEntry OutlineLevel="2" Description="Chapter  one" OutlineTarget="../One.fdoc#H1"/>""" +
                    """<OutlineEntry OutlineLevel="1" Description="Something else" OutlineTarget="../One.fdoc#B"/>""" +
                    """<OutlineEntry OutlineLevel="9" Description="Later" OutlineTarget="../One.fdoc#L"/>""",
                openXps,
            )
            assertEquals(listOf(KiteRole.HEADING to 2, KiteRole.TEXT to 0, KiteRole.HEADING to 6), items.map { it.role to it.headingLevel })
            assertEquals("Chapter one", items[0].text)
        }
    }

    /** A producer starts a new `Glyphs` element at each change of font or kerning (#1145). */
    @Test
    fun a_word_in_two_pieces_is_one_word() {
        fun at(text: String, x: Int, y: Int, name: String) = glyphs(text, y, """Name="$name"""").replace("OriginX=\"8\"", "OriginX=\"$x\"")
        // Each letter of the fixture font is 6 units wide at this size.
        val content = at("Wo", 8, 20, "A") + at("rd", 20, 20, "B") + at("next", 35, 20, "C") + at("line", 8, 32, "D")
        assertEquals(listOf("Word next line"), page(content).map { it.text })
        assertEquals(listOf("Word next", "line"), page(content, story(fragment(paragraph("A", "B", "C") + paragraph("D")))).map { it.text })
        val headed = page(content, outline = """<OutlineEntry OutlineLevel="1" Description="Word next" OutlineTarget="../One.fdoc#A"/>""")
        assertEquals(listOf(KiteRole.HEADING to "Word next", KiteRole.TEXT to "line"), headed.map { it.role to it.text })
    }

    @Test
    fun a_structure_that_does_not_read_gives_the_order_of_the_markup() {
        val content = glyphs("one", more = """Name="A"""") + glyphs("two", more = """Name="B"""")
        val deep = "<SectionStructure>".repeat(5_000) + paragraph("B") + "</SectionStructure>".repeat(5_000)
        for (broken in listOf("", "no markup", "<Other>${paragraph("B")}</Other>", story(""), story(fragment(deep)))) {
            assertEquals(listOf("one", "two"), page(content, broken).map { it.text })
        }
    }

    @Test
    fun the_blocks_of_the_builder_come_back() {
        for (flavor in XpsFlavor.entries) {
            val xps = XpsBuilder(flavor).page(300.0, 300.0) {
                language = "en-GB"
                val font = font(XpsFixtures.squareTtf())
                fun words(count: Int, y: Double, name: String? = null) = text("A".repeat(count), 10.0, y, font, 10.0, name = name)
                // Drawn from the bottom up, and read from the top down.
                block(XpsBlock.Header) { words(1, 10.0) }
                block(XpsBlock.Paragraph) { words(2, 30.0, "Start"); words(3, 45.0) }
                block(XpsBlock.List) { for (n in 4..5) block(XpsBlock.ListItem) { words(n, 20.0 * n) } }
                block(XpsBlock.Table) { block(XpsBlock.TableRow) { for (n in 6..7) block(XpsBlock.TableCell) { words(n, 20.0 * n) } } }
                block(XpsBlock.Figure) { image(XpsFixtures.bmp2x1(), 10.0, 200.0, 40.0, 20.0, "A flag", longDescription = "Red and blue.") }
                block(XpsBlock.Figure) {
                    group(description = "A chart", longDescription = "It goes up.") { path("M100 200h50v20h-50z", fill = black); words(8, 215.0) }
                }
                path("M10 240h50v10h-50z", fill = black, description = "A bar", longDescription = "It is black.")
                path("M10 260h50", stroke = XpsStroke(RgbColor.BLACK, 1.0))
                block(XpsBlock.Footer) { words(9, 290.0) }
            }.outline(listOf(XpsOutlineItem("AA AAA", XpsLink.Name("Start")))).build()
            val items = XpsDocument.open(xps).pages.single().readingOrder()
            assertEquals(
                listOf(
                    "Header TEXT A", "Paragraph HEADING AA AAA", "ListItem LIST_ITEM AAAA", "ListItem LIST_ITEM AAAAA", "TableCell TABLE_CELL AAAAAA",
                    "TableCell TABLE_CELL AAAAAAA", "Figure IMAGE A flag", "Figure IMAGE A chart", "Figure TEXT AAAAAAAA", "Footer TEXT AAAAAAAAA", "null IMAGE A bar",
                ),
                items.lines(),
            )
            assertEquals(listOf("Red and blue.", "It goes up.", "It is black."), items.mapNotNull { it.description })
            assertTrue(items.all { it.language == "en-GB" })
            assertBox(KiteRectangle(10.0, 200.0, 50.0, 220.0), items[6].bounds)
        }
    }

    @Test
    fun a_long_description_is_written_as_help_text() {
        val xps = XpsBuilder().page(100.0, 100.0) { image(XpsFixtures.bmp2x1(), 0.0, 0.0, 10.0, 10.0, "Short", longDescription = "Long & \"quoted\"") }.build()
        val markup = ZipReader(xps).let { zip -> zip.read(zip.names.single { it.endsWith(".fpage") })!!.decodeToString() }
        assertContains(markup, """AutomationProperties.Name="Short" AutomationProperties.HelpText="Long &amp; &quot;quoted&quot;"""")
        val plain = XpsBuilder().page(100.0, 100.0) { image(XpsFixtures.bmp2x1(), 0.0, 0.0, 10.0, 10.0) }.build()
        assertNull(XpsDocument.open(plain).pages.single().readingOrder().single().description)
    }

    private fun assertBox(expected: KiteRectangle, actual: KiteRectangle?) {
        val got = requireNotNull(actual)
        for ((want, has) in listOf(expected.left to got.left, expected.bottom to got.bottom, expected.right to got.right, expected.top to got.top)) {
            assertEquals(want, has, 0.01, "$got is not $expected")
        }
    }
}
