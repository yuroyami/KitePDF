package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KiteReadingItem
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteRole
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What a screen reader hears of an SVG, by SVG Accessibility API Mappings 1.0 (#1390). */
class SvgReadingOrderTest {
    private fun document(content: String, root: String = "") = SvgDocument.open(
        """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="200" height="100" $root>$content</svg>""".encodeToByteArray(),
    )

    private fun items(content: String, root: String = ""): List<KiteReadingItem> = document(content, root).pages.single().readingOrder()

    /** Each item as "ROLE text", with "/ description" when it has one. */
    private fun lines(content: String, root: String = "") = items(content, root).map { "${it.role} ${it.text}" + (it.description?.let { d -> " / $d" } ?: "") }

    private val box = """<rect x="10" y="10" width="20" height="20"/>"""
    private val text = """<text x="50" y="50">Words</text>"""

    @Test
    fun the_title_and_the_desc_name_an_element_and_what_is_inside_follows() {
        val items = items("<title>Network</title><desc> Four\n computers. </desc><g><title>Hub</title>$box</g>$text", """xml:lang="en-GB"""")
        assertEquals(listOf("Network", "Hub", "Words"), items.map { it.text })
        assertEquals(listOf(KiteRole.IMAGE, KiteRole.IMAGE, KiteRole.TEXT), items.map { it.role })
        assertEquals(listOf("Four computers.", null, null), items.map { it.description })
        assertTrue(items.all { it.language == "en-GB" })
        assertEquals(KiteRectangle(10.0, 10.0, 30.0, 30.0).toString(), items[1].bounds.toString())
        assertEquals(document(text).pages.single().textContent()!!.blocks.single().lines.single().bounds.toString(), items[2].bounds.toString())
    }

    @Test
    fun the_name_comes_from_the_first_source_that_has_one() {
        assertEquals(listOf("IMAGE Title and more / Title"), lines("""<g id="s" aria-labelledby="t s" aria-label="and more"><title id="t">Title</title>$box</g>"""))
        assertEquals(listOf("IMAGE Label / Title"), lines("""<g aria-labelledby="gone" aria-label=" Label "><title>Title</title>$box</g>"""))
        assertEquals(listOf("IMAGE Label / Elsewhere", "TEXT Elsewhere"), lines("""<g aria-label="Label" aria-describedby="d"><title>T</title><desc>D</desc>$box</g><text id="d" x="9" y="60">Elsewhere</text>"""))
        assertEquals(listOf("IMAGE Go home"), lines("""<a href="#x" xlink:title="Go home">$box</a>"""))
        assertEquals(listOf("IMAGE Title / Tip"), lines("""<a href="#x" xlink:title="Tip"><title>Title</title>$box</a>"""))
        assertEquals(listOf("IMAGE  / Only a description"), lines("<g><desc>Only a description</desc>$box</g>"))
        // Two elements that name each other end where the second reference begins.
        assertEquals(listOf("IMAGE B", "IMAGE A"), lines("""<g id="a" aria-labelledby="b"><title>A</title>$box</g><g id="b" aria-labelledby="a"><title>B</title>$box</g>""").map { it.substringBefore(" /") })
    }

    /** An `a` in a text is a span of it, and one around shapes is not (#1398). */
    @Test
    fun the_words_of_a_link_stand_in_their_sentence() {
        assertEquals(listOf("TEXT See the guide first"), lines("""<text x="5" y="50">See <a href="#x">the guide</a> first</text>"""))
        assertEquals(listOf("HEADING See the guide first"), lines("""<text x="5" y="50" role="heading">See <a href="#x">the <tspan>guide</tspan></a> first</text>"""))
        assertEquals(listOf("TEXT See page 9 first"), lines("""<text x="5" y="50">See <a href="#x" aria-label="page 9">the guide</a> first</text>"""))
        assertEquals(listOf("TEXT See first"), lines("""<text x="5" y="50">See <a href="#x" aria-hidden="true">the guide</a> first</text>""").map { it.replace(Regex(" +"), " ") })
    }

    @Test
    fun the_title_in_the_language_of_the_image_is_read() {
        val titles = """<title xml:lang="fr">Rouge</title><title lang="de-AT">Rot</title><title xml:lang="en">Red</title>"""
        fun named(language: String) = items("<g $language>$titles$box</g>").single().let { it.text to it.language }
        assertEquals("Rot" to "de-AT", named("""lang="de""""))
        assertEquals("Red" to "en", named(""))
        assertEquals("Red" to "en", named("""lang="ja""""))
        assertEquals(null, items("$text", """lang="und"""").single().language)
    }

    @Test
    fun an_image_role_hides_what_is_inside_and_a_group_role_does_not() {
        for (role in listOf("img", "graphics-symbol", "unknown img")) {
            assertEquals(listOf("IMAGE Sun"), lines("""<g role="$role" aria-label="Sun">$text<g><title>Ray</title>$box</g></g>"""))
        }
        assertEquals(listOf("IMAGE Sky", "TEXT Words"), lines("""<g role="graphics-object" aria-label="Sky">$text</g>"""))
        assertEquals(listOf("IMAGE Icon"), lines("<title>Icon</title>$text", """role="img""""))
    }

    @Test
    fun hidden_and_undrawn_elements_are_left_out() {
        assertEquals(listOf("TEXT Words"), lines("""<g aria-hidden="true"><title>Hidden</title>$text</g>$text"""))
        assertEquals(listOf("TEXT Words"), lines("""<g role="none"><title>Nothing</title>$text</g>"""))
        assertEquals(listOf("IMAGE Inner"), lines("""<g role="presentation" aria-label="Nothing"><g><title>Inner</title>$box</g></g>"""))
        assertEquals(
            emptyList(),
            lines(
                """<g display="none"><title>A</title>$text</g><g style="visibility:hidden"><title>B</title>$text</g>""" +
                    """<defs><g><title>C</title>$text</g></defs><symbol><title>D</title>$text</symbol><clipPath id="c"><rect width="9" height="9"><title>E</title></rect></clipPath>$box""",
            ),
        )
        // What shows in a hidden group is still there, and so is the group around it.
        assertEquals(listOf("IMAGE Group", "TEXT Seen"), lines("""<g visibility="hidden"><title>Group</title><text visibility="visible" y="20">Seen</text></g>"""))
    }

    @Test
    fun the_roles_of_text_come_through() {
        val items = items(
            """<text role="heading" aria-level="3" y="10">Deep</text><text role="heading" aria-level="x" y="20">Two</text><text role="heading" aria-level="12" y="30">Six</text>""" +
                """<g role="list"><g role="listitem"><circle r="2"/><text x="9" y="40">Item</text><text x="9" y="52">goes on</text></g></g>""" +
                """<text role="cell" y="70">Cell</text><text role="columnheader" y="80">Column</text><text role="rowheader" y="80" x="90">Row</text>""" +
                """<text role="code" y="90">x = 1</text><text role="blockquote" y="95">Quote</text><text role="figcaption" y="97">Figure</text><text role="caption" y="99">Table</text>""",
        )
        assertEquals(
            listOf(
                KiteRole.HEADING to "Deep", KiteRole.HEADING to "Two", KiteRole.HEADING to "Six", KiteRole.LIST_ITEM to "Item goes on",
                KiteRole.TABLE_CELL to "Cell", KiteRole.TABLE_CELL to "Column", KiteRole.TABLE_CELL to "Row", KiteRole.CODE to "x = 1",
                KiteRole.QUOTE to "Quote", KiteRole.CAPTION to "Figure", KiteRole.CAPTION to "Table",
            ),
            items.map { it.role to it.text },
        )
        assertEquals(listOf(3, 2, 6, 0), items.take(4).map { it.headingLevel })
        assertEquals("columnheader", items[5].sourceType)
        // Without text there are no words to have the role, so the name is that of a picture.
        assertEquals(listOf("IMAGE Apples, 5"), lines("""<g role="listitem" aria-label="Apples, 5">$box</g>"""))
    }

    @Test
    fun a_label_stands_for_the_words() {
        assertEquals(listOf("TEXT Kilometres"), lines("""<text x="5" y="50" aria-label="Kilometres">km</text>"""))
        assertEquals(listOf("TEXT 10 metres high"), lines("""<text x="5" y="50">10 <tspan aria-label="metres">m</tspan> high</text>"""))
        assertEquals(listOf("TEXT Words / Tip"), lines("""<text x="5" y="50"><title>Tip</title>Words</text>"""))
        assertEquals(listOf("TEXT Our site"), lines("""<a href="https://example.org" aria-label="Our site">$text</a>"""))
        assertEquals(listOf("TEXT 1 2"), lines("""<text x="5" y="50">1 <tspan aria-hidden="true">x</tspan> <tspan>2</tspan></text>"""))
    }

    @Test
    fun lines_go_together_as_in_the_text_of_the_page() {
        val lines = """<text x="10" y="20">One line</text><text x="10" y="34">and the next</text><text x="10" y="80">Far away</text>"""
        assertEquals(listOf("TEXT One line and the next", "TEXT Far away"), lines(lines))
        assertEquals(document(lines).pages.single().textContent()!!.blocks.size, items(lines).size)
        // An element with a name of its own keeps its line for itself.
        assertEquals(
            listOf("TEXT One line", "IMAGE Second", "TEXT and the next"),
            lines("""<text x="10" y="20">One line</text><g><title>Second</title><text x="10" y="34">and the next</text></g>"""),
        )
        val mixed = items("""<text y="20"><tspan xml:lang="fr">Bonjour tout le monde</tspan></text><text y="70">Hi</text>""", """lang="en"""")
        assertEquals(listOf("fr", "en"), mixed.map { it.language })
    }

    @Test
    fun a_picture_without_a_name_is_still_a_picture() {
        val items = items("""<image x="10" y="20" width="30" height="40" href="missing.png"/><image width="5" height="5" href="missing.png"><title>Photo</title></image>""")
        assertEquals(listOf("", "Photo"), items.map { it.text })
        // The file is not there, and the place of the picture is.
        assertEquals(KiteRectangle(10.0, 20.0, 40.0, 60.0).toString(), items[0].bounds.toString())
        assertNotNull(items("""<rect width="9" height="9" fill="none"><title>Area</title></rect>""").single().bounds)
    }

    @Test
    fun a_use_reads_what_it_shows() {
        val symbol = """<defs><symbol id="i"><title>Star</title>$box</symbol><g id="g"><text y="20">Shared</text></g></defs>"""
        assertEquals(listOf("IMAGE Star", "IMAGE Own", "IMAGE Star", "TEXT Shared"), lines("""$symbol<use href="#i"/><use href="#i"><title>Own</title></use><use href="#g"/>"""))
    }

    @Test
    fun tiles_and_markers_are_not_heard() {
        val pattern = """<defs><pattern id="p" width="10" height="10" patternUnits="userSpaceOnUse"><g><title>Dot</title><text y="8">x</text></g></pattern>""" +
            """<marker id="m" markerWidth="9" markerHeight="9"><g><title>Arrow</title><text y="5">y</text></g></marker></defs>"""
        val items = items("""$pattern<rect width="50" height="50" fill="url(#p)"><title>Dotted</title></rect><path d="M0 60h50" stroke="#000" marker-end="url(#m)"/>""")
        assertEquals(listOf("Dotted"), items.map { it.text })
        assertNotNull(items.single().bounds)
    }

    @Test
    fun a_diagram_as_mermaid_writes_it_says_its_title_and_its_nodes() {
        fun node(id: String, y: Int, label: String) = """<g class="node default" id="flowchart-$id-0" transform="translate(40, $y)"><rect class="basic label-container" x="-30" y="-15" width="60" height="30"/>""" +
            """<g class="label" transform="translate(0, 5)"><text text-anchor="middle"><tspan class="text-outer-tspan" x="0" y="0">$label</tspan></text></g></g>"""
        val content = """<title id="chart-title-g">Order flow</title><desc id="chart-desc-g">From cart to payment.</desc><g><defs><marker id="end" viewBox="0 0 10 10"><path d="M0 0L10 5L0 10z"/></marker></defs>""" +
            """<g class="edgePaths"><path d="M40 35V65" stroke="#333" marker-end="url(#end)"/></g><g class="nodes">${node("A", 20, "Cart")}${node("B", 80, "Payment")}</g></g>"""
        val root = """role="graphics-document document" aria-roledescription="flowchart-v2" aria-labelledby="chart-title-g" aria-describedby="chart-desc-g""""
        val items = items(content, root)
        assertEquals(listOf("Order flow", "Cart", "Payment"), items.map { it.text })
        assertEquals("From cart to payment.", items[0].description)
        assertEquals("flowchart-v2", items[0].sourceType)
        assertEquals(listOf(KiteRole.IMAGE, KiteRole.TEXT, KiteRole.TEXT), items.map { it.role })
    }

    @Test
    fun a_script_that_changes_the_picture_changes_what_is_heard() {
        val document = document(text)
        assertEquals(listOf("Words"), document.pages.single().readingOrder().map { it.text })
        document.replaceTree(KiteXml.parse("""<svg width="200" height="100"><title>Now</title></svg>"""))
        assertEquals(listOf("Now"), document.pages.single().readingOrder().map { it.text })
    }

    @Test
    fun a_file_of_the_builder_is_heard() {
        val svg = SvgBuilder(200.0, 100.0).title("Sales").description("Sales by month.").attribute("xml:lang", "en").draw {
            group { rect(10.0, 40.0, 20.0, 50.0) }.apply { title = "January"; description = "50 kites" }
            path("M0 0h9v9z")
            text("Months", x = 80.0, y = 20.0, fontSize = 12.0).let { it["role"] = "heading"; it["aria-level"] = "1" }
        }.build()
        val items = SvgDocument.open(svg).pages.single().readingOrder()
        assertEquals(listOf("Sales" to "Sales by month.", "January" to "50 kites", "Months" to null), items.map { it.text to it.description })
        assertEquals(1, items.last().headingLevel)
        assertTrue(items.all { it.language == "en" })
        assertEquals(emptyList(), SvgDocument.open(SvgBuilder(200.0, 100.0).build()).pages.single().readingOrder())
    }
}
