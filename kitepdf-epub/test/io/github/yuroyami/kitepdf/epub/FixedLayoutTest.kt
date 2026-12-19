package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Fixed-layout (pre-paginated) EPUB: `rendition:layout=pre-paginated` in the OPF →
 * one page per spine document at that document's own `<meta name=viewport>` size,
 * with no reflow. (The dominant fixed-layout case: comics / children's / textbooks,
 * a full-bleed image or SVG per page.)
 */
class FixedLayoutTest {

    private fun page(name: String, w: Int, h: Int, fill: String): Pair<String, ByteArray> {
        val xhtml = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml">
            <head><meta name="viewport" content="width=$w, height=$h"/></head>
            <body><svg width="$w" height="$h"><rect width="$w" height="$h" fill="$fill"/></svg></body>
            </html>""".trimIndent()
        return "OEBPS/$name" to xhtml.encodeToByteArray()
    }

    private fun fixedEpub(
        pages: List<Pair<String, ByteArray>> = listOf(
            page("p1.xhtml", 800, 1200, "#112233"),
            page("p2.xhtml", 800, 1200, "#445566"),
        ),
    ): ByteArray {
        val container = """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>""".trimIndent()
        val opf = """<?xml version="1.0"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">x</dc:identifier>
                <meta property="rendition:layout">pre-paginated</meta>
              </metadata>
              <manifest>${pages.indices.joinToString("") { i ->
                    """<item id="p${i + 1}" href="${pages[i].first.removePrefix("OEBPS/")}" media-type="application/xhtml+xml"/>"""
                }}</manifest>
              <spine>${pages.indices.joinToString("") { """<itemref idref="p${it + 1}"/>""" }}</spine>
            </package>""".trimIndent()
        return EpubFixtures.storedZip(
            listOf(
                "mimetype" to "application/epub+zip".encodeToByteArray(),
                "META-INF/container.xml" to container.encodeToByteArray(),
                "OEBPS/content.opf" to opf.encodeToByteArray(),
            ) + pages,
        )
    }

    @Test
    fun pre_paginated_book_is_one_page_per_spine_at_the_viewport_size() {
        val doc = EpubDocument.open(fixedEpub())
        assertNotNull(doc)
        assertTrue(doc.isFixedLayout, "rendition:layout=pre-paginated is detected")
        assertEquals(2, doc.pageCount, "one page per spine document")
        // The viewport is in CSS pixels, 0.75pt each.
        assertEquals(600.0, doc.pages[0].width, 1e-6, "page width comes from the viewport meta")
        assertEquals(900.0, doc.pages[0].height, 1e-6, "page height comes from the viewport meta")
    }

    @Test
    fun the_first_viewport_tag_and_its_first_width_and_height_size_the_page() {
        // EPUB Reading Systems 3.3, 8.1.2: the first viewport tag counts, and the first width and
        // height in it; a value is the number it starts with, in pixels, whatever unit follows;
        // and a side that is not a number is the reader's to supply (#502).
        fun headed(name: String, vararg contents: String) = "OEBPS/$name" to """<?xml version="1.0"?>
            <html xmlns="http://www.w3.org/1999/xhtml"><head>${contents.joinToString("") { """<meta name="viewport" content="$it"/>""" }}</head>
            <body><p>page</p></body></html>""".trimIndent().encodeToByteArray()
        val doc = EpubDocument.open(
            fixedEpub(
                listOf(
                    headed("p1.xhtml", "width=1000, height=600", "width=500, height=300"),
                    headed("p2.xhtml", "width=900, height=600, width=1000, height=1000"),
                    headed("p3.xhtml", "width=1000px, height=600mm"),
                    headed("p4.xhtml", "width=device-width, height=device-height"),
                    headed("p5.xhtml", "width=800"),
                    headed("p6.xhtml", "min-width=50 width = 400 height = 200"),
                ),
            ),
            pageWidth = 400.0, pageHeight = 640.0,
        )
        fun size(i: Int) = doc.pages[i].width to doc.pages[i].height
        assertEquals(750.0 to 450.0, size(0), "the second tag is ignored")
        assertEquals(675.0 to 450.0, size(1), "a repeated width and height are ignored")
        assertEquals(750.0 to 450.0, size(2), "the unit after the number is ignored")
        assertEquals(400.0 to 640.0, size(3), "device-width and device-height are the reader's page")
        assertEquals(600.0 to 960.0, size(4), "a missing height keeps the reader's aspect ratio")
        assertEquals(300.0 to 150.0, size(5), "a tag with spaces for commas still gives its size")
    }

    @Test
    fun each_fixed_page_paints_its_own_content() {
        val doc = EpubDocument.open(fixedEpub())
        assertNotNull(doc)
        val p0Fills = RecordingCanvas().also { doc.pages[0].renderTo(it) }.calls
            .filterIsInstance<RecordingCanvas.Call.Fill>()
        // The first page's dark-blue rect is painted (#112233 -> b≈0.2 > r,g).
        assertTrue(p0Fills.any { it.color.b > it.color.r && it.color.b > 0.1 }, "page 1 SVG rect painted")
    }

    @Test
    fun a_pixel_offset_lands_where_it_was_authored() {
        // left:400px is the middle of an 800px viewport, so it must be the middle of the page.
        val xhtml = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml">
            <head><meta name="viewport" content="width=800, height=1200"/></head>
            <body><div style="position:absolute;left:400px;top:600px;width:100px;height:100px">
            <svg width="100" height="100"><rect width="100" height="100" fill="#00ff00"/></svg></div></body>
            </html>""".trimIndent()
        val page = EpubDocument.open(fixedEpub(listOf("OEBPS/p1.xhtml" to xhtml.encodeToByteArray()))).pages[0]
        val green = RecordingCanvas().also { page.renderTo(it) }.calls
            .filterIsInstance<RecordingCanvas.Call.Fill>().single { it.color.g > 0.9 && it.color.r < 0.1 }
        assertEquals(0.5, green.ctm.e / page.displayWidth, 1e-9, "the box starts at the horizontal centre")
        assertEquals(0.75, green.ctm.a, 1e-9, "100px of SVG fills the 75pt box")
    }

    @Test
    fun font_size_leaves_the_text_sizes_of_a_fixed_layout_page_alone() {
        // A fixed-layout page places its text by coordinates, so a larger reader size must not move it (#1036).
        val xhtml = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml">
            <head><meta name="viewport" content="width=800, height=1200"/></head>
            <body><p style="font-size:12pt">Fixed text</p></body></html>""".trimIndent()
        val book = fixedEpub(listOf("OEBPS/p1.xhtml" to xhtml.encodeToByteArray()))
        val canvas = RecordingCanvas()
        assertNotNull(EpubDocument.open(book, EpubSettings(fontSize = 24.0))).pages[0].renderTo(canvas, io.github.yuroyami.kitepdf.core.render.KiteMatrix.IDENTITY)
        val glyphs = canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertTrue(glyphs.isNotEmpty())
        assertTrue(glyphs.all { it.fontSize == 12.0 }, "sizes: ${glyphs.map { it.fontSize }}")
    }

    @Test
    fun a_fixed_layout_page_keeps_a_long_word_and_a_wide_table_as_authored() {
        // A fixed-layout page places its content by coordinates, so the fit to the page of a
        // reflowable chapter does not apply, and the book's `overflow-wrap: normal` holds (#1037, #1038).
        val word = "ID_" + "0123456789abcdef".repeat(5)
        val cells = listOf("Measurement", "Specification", "Tolerance", "Calibration", "Verification")
            .joinToString("") { "<td style=\"border:1px solid black\">$it</td>" }
        val xhtml = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml">
            <head><meta name="viewport" content="width=300, height=400"/></head>
            <body style="overflow-wrap:normal"><p><b>$word</b></p><table><tr>$cells</tr></table></body></html>""".trimIndent()
        val page = assertNotNull(EpubDocument.open(fixedEpub(listOf("OEBPS/p1.xhtml" to xhtml.encodeToByteArray())))).pages[0]
        val lines = page.textContent().blocks.flatMap { it.lines }
        val wordLine = lines.single { word.take(20) in it.text }
        assertEquals(word, wordLine.text.trim(), "the word stays on one line")
        assertTrue(wordLine.bounds.right > 300.0, "the word runs past the page as authored: ${wordLine.bounds.right}")
        assertTrue(lines.maxOf { it.bounds.right } > 300.0 && lines.any { "Verification" in it.text && it.bounds.left > 250.0 },
            "the table keeps its width: ${lines.map { it.text to it.bounds.left }}")
    }

    @Test
    fun a_fixed_layout_page_keeps_nowrap_text_and_wide_blocks_as_authored() {
        // The fit of a reflowable page to its width leaves a fixed-layout page alone (#1039).
        val xhtml = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml">
            <head><meta name="viewport" content="width=300, height=400"/></head>
            <body><p style="white-space:nowrap">one line of nowrap text that is much wider than the page it is set on</p>
            <div style="width:500px; text-align:right">right edge</div></body></html>""".trimIndent()
        val page = assertNotNull(EpubDocument.open(fixedEpub(listOf("OEBPS/p1.xhtml" to xhtml.encodeToByteArray())))).pages[0]
        val lines = page.textContent().blocks.flatMap { it.lines }
        assertEquals("one line of nowrap text that is much wider than the page it is set on", lines.first().text.trim())
        assertTrue(lines.first().bounds.right > 300.0, "the nowrap line runs past the page as authored")
        assertTrue(lines.single { "right edge" in it.text }.bounds.right > 300.0, "the block keeps its 500px")
    }
}
