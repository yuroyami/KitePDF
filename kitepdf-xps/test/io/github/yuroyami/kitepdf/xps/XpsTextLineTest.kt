package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteStructuredText
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The lines and the paragraphs that the `Glyphs` elements of a page make together. */
class XpsTextLineTest {

    private fun text(content: String): KiteStructuredText = XpsDocument.open(XpsFixtures.packageBytes(content)).pages.single().textContent()

    private fun glyphs(text: String, x: Double, y: Double, more: String = "") =
        """<Glyphs OriginX="$x" OriginY="$y" FontRenderingEmSize="10" UnicodeString="$text" Fill="#FF000000" $more/>"""

    /** How far a run of [text] goes, in units. */
    private fun width(text: String): Double = text(glyphs(text, 0.0, 10.0)).blocks.single().lines.single().charEdges.last() * 96 / 72

    /** [parts] one after another, each where the one before it ends. */
    private fun row(y: Double, vararg parts: String, x: Double = 10.0): String {
        var at = x
        return parts.joinToString("") { part -> glyphs(part, at, y).also { at += width(part) } }
    }

    /** Runs of one baseline are one line, and lines below each other one paragraph (#1145). */
    @Test
    fun runs_join_into_lines_and_paragraphs() {
        val page = text(row(20.0, "The quick ", "brown", " fox jumps") + row(34.0, "over the lazy "))
        assertEquals(listOf(listOf("The quick brown fox jumps", "over the lazy ")), page.blocks.map { b -> b.lines.map { it.text } })
        assertEquals("The quick brown fox jumps\nover the lazy ", page.plainText)
        assertEquals(1, page.search("quick brown fox").single().quads.size)
        assertEquals(2, page.search("jumps over").single().quads.size)
        val kerned = text(row(20.0, "T", "o the W", "orld"))
        assertEquals("To the World", kerned.plainText)
        assertEquals(1, kerned.search("World").size)
    }

    @Test
    fun a_gap_between_runs_reads_as_a_space() {
        val gap = glyphs("one", 10.0, 20.0) + glyphs("two", 10 + width("one") + 3, 20.0)
        val line = text(gap).blocks.single().lines.single()
        assertEquals("one two", line.text)
        assertEquals(line.text.length + 1, line.charEdges.size)
        // The order in the file is not the order on the line.
        assertEquals("one two", text(glyphs("two", 10 + width("one") + 3, 20.0) + glyphs("one", 10.0, 20.0)).plainText)
    }

    @Test
    fun columns_and_paragraphs_stay_apart() {
        // Each column in turn, with a gutter of one and a half letters.
        val left = row(20.0, "left one") + row(32.0, "left two")
        val x = 10 + width("left two") + 15
        val columns = text(left + row(20.0, "right one", x = x) + row(32.0, "right two", x = x))
        assertEquals(listOf(listOf("left one", "left two"), listOf("right one", "right two")), columns.blocks.map { b -> b.lines.map { it.text } })
        assertEquals(2, text(row(20.0, "first") + row(60.0, "second")).blocks.size)
        // A shadow under the text is no part of its line.
        assertEquals(2, text(glyphs("Title", 10.0, 20.0) + glyphs("Title", 10.4, 20.3)).blocks.flatMap { it.lines }.size)
    }

    @Test
    fun right_to_left_runs_join_from_the_right() {
        val rtl = """BidiLevel="1""""
        val first = "שלום"
        val second = "עולם"
        val at = 150.0
        val page = text(glyphs(first, at, 20.0, rtl) + glyphs(second, at - width(first) - 3, 20.0, rtl))
        assertEquals("$first $second", page.plainText)
        // A Latin word between them stands where it is read.
        val third = "12"
        val mixed = text(
            glyphs(first, at, 20.0, rtl) + glyphs(third, at - width(first) - 3 - width(third), 20.0) +
                glyphs(second, at - width(first) - width(third) - 6, 20.0, rtl),
        )
        assertEquals("$first $third $second", mixed.plainText)
    }

    /** A line down the page keeps the y of its letters, so a hit covers only what matches (#1132). */
    @Test
    fun a_hit_in_turned_text_covers_its_letters() {
        for ((name, turn) in listOf("down" to "0,1,-1,0,60,0", "up" to "0,-1,1,0,0,96")) {
            for (sideways in listOf("", """IsSideways="true"""")) {
                val page = text("""<Canvas RenderTransform="$turn">${glyphs("Landscape line one", 5.0, 20.0, sideways)}${glyphs("landscape line two", 5.0, 32.0, sideways)}</Canvas>""")
                val block = page.blocks.single()
                assertEquals(listOf(true, true), block.lines.map { it.vertical }, name)
                val hits = page.search("line").map { it.quads.single() }
                assertEquals(2, hits.size, name)
                for ((quad, line) in hits.zip(block.lines)) {
                    assertTrue(quad.width > 0 && quad.height > 0, "$name: $quad")
                    assertEquals(line.bounds.width, quad.width, 1e-6, name)
                    assertTrue(quad.height < line.bounds.height / 2, "$name: $quad of ${line.bounds}")
                }
                val word = page.search("Landscape").first().quads.single()
                assertTrue(!overlaps(word, hits[0]), "$name: $word and ${hits[0]}")
            }
        }
    }

    private fun overlaps(a: KiteRectangle, b: KiteRectangle): Boolean =
        minOf(a.top, b.top) - maxOf(a.bottom, b.bottom) > 0.01 && abs(a.left - b.left) < 0.01

    @Test
    fun text_at_a_slant_and_upside_down_still_reads() {
        assertEquals("slant", text("""<Canvas RenderTransform="0.8,0.6,-0.6,0.8,20,0">${glyphs("slant", 5.0, 20.0)}</Canvas>""").plainText)
        val turned = text("""<Canvas RenderTransform="-1,0,0,-1,190,90">${row(20.0, "one ", "two")}${row(32.0, "three")}</Canvas>""")
        assertEquals("one two\nthree", turned.plainText)
    }

    /** The size of a font is what the file says, so it bounds no search. */
    @Test
    fun a_huge_font_size_reads_at_once() {
        val start = TimeSource.Monotonic.markNow()
        for (size in listOf("1e6", "1e10", "1e30", "1e300")) {
            val huge = glyphs("huge", 5.0, 20.0).replace(Regex("FontRenderingEmSize=\"[^\"]*\""), "FontRenderingEmSize=\"$size\"")
            assertTrue("huge" in text(huge + glyphs("small", 5.0, 50.0)).plainText, size)
            assertTrue("small" in text(huge + glyphs("small", 5.0, 50.0)).plainText, size)
        }
        for (scale in listOf("1e10", "1e30")) assertTrue("scaled" in text("""<Canvas RenderTransform="$scale,0,0,$scale,0,0">${glyphs("scaled", 5.0, 20.0)}</Canvas>""").plainText, scale)
        assertTrue(start.elapsedNow() < 10.seconds, "it took ${start.elapsedNow()}")
    }
}
