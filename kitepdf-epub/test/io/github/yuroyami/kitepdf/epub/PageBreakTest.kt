package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.epub.css.ComputedStyle
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Page-break control. Widows/orphans/`break-inside` are unit-tested against the
 * [Paginator] with synthetic line boxes (deterministic geometry); forced
 * `break-before`/`break-after` are tested end-to-end through the document.
 */
class PageBreakTest {

    private val base = ComputedStyle.initial(12.0)

    /** A paragraph of [count] lines of height [h], stacked from [yStart]. */
    private fun para(style: ComputedStyle, count: Int, h: Double, yStart: Double): Pair<TextBlockBox, Double> {
        val box = TextBlockBox(style, emptyList())
        var y = yStart
        val lines = (0 until count).map { PositionedLine(emptyList(), y, h, h * 0.8).also { y += h } }
        lines.forEachIndexed { i, l -> l.owner = box; l.ownerIndex = i }
        box.lines = lines; box.y = yStart; box.borderBoxWidth = 100.0; box.borderBoxHeight = count * h
        return box to y
    }

    private fun build(blocks: List<Pair<ComputedStyle, Int>>, h: Double = 10.0): Pair<BlockBox, List<TextBlockBox>> {
        var y = 0.0
        val kids = ArrayList<TextBlockBox>()
        for ((style, count) in blocks) { val (box, ny) = para(style, count, h, y); kids.add(box); y = ny }
        return BlockBox(base, kids) to kids
    }

    @Test
    fun orphans_push_a_lone_first_line() {
        // Filler(1) + P(4); page fits filler + 1 P line. That lone P line is pushed.
        val (root, ps) = build(listOf(base to 1, base to 4))
        val pages = Paginator.paginate(root, 1000.0, 25.0, 0.0)
        assertTrue(pages[0].lines.all { it.owner === ps[0] }, "page 0 holds only the filler")
        assertEquals(0, pages[1].lines.first().ownerIndex, "P starts fresh on page 2")
    }

    @Test
    fun widows_keep_two_lines_together() {
        // Filler(1) + P(3); a naive break would leave 1 widow. Pull one more line over.
        val (root, ps) = build(listOf(base to 1, base to 3))
        val pages = Paginator.paginate(root, 1000.0, 35.0, 0.0)
        assertTrue(pages[1].lines.count { it.owner === ps[1] } >= 2, "at least 2 widow lines on page 2")
    }

    @Test
    fun break_inside_avoid_moves_block_whole() {
        // Filler(1) + D(3, avoid); D would split (onPage=2, no orphan/widow pull) but avoid moves all of it.
        val (root, ps) = build(listOf(base to 1, base.copy(breakInsideAvoid = true) to 3))
        val pages = Paginator.paginate(root, 1000.0, 35.0, 0.0)
        assertTrue(pages[0].lines.none { it.owner === ps[1] }, "avoid block wholly on the next page")
        assertEquals(3, pages[1].lines.count { it.owner === ps[1] })
    }

    @Test
    fun break_inside_avoid_too_tall_still_splits() {
        // A block taller than a page can't be kept whole. It must still split (no infinite loop).
        val (root, _) = build(listOf(base to 1, base.copy(breakInsideAvoid = true) to 12))
        val pages = Paginator.paginate(root, 1000.0, 35.0, 0.0)
        assertTrue(pages.size >= 3, "oversized avoid block splits across pages")
    }

    // ---- forced breaks, end-to-end -----------------------------------------

    private fun pageTexts(bytes: ByteArray): List<String> {
        val doc = EpubDocument.open(bytes, pageHeight = 2000.0)
        return doc.pages.map { page ->
            RecordingCanvas().also { page.renderTo(it) }.calls
                .filterIsInstance<RecordingCanvas.Call.Glyphs>().joinToString("") { it.text }
        }
    }

    @Test
    fun break_before_page_starts_new_page() {
        val pages = pageTexts(EpubFixtures.epub("""<p>Alpha</p><p style="break-before:page">Beta</p>"""))
        assertEquals(2, pages.size)
        assertTrue("Alpha" in pages[0] && "Beta" !in pages[0], "Alpha alone on page 1")
        assertTrue("Beta" in pages[1], "Beta forced to page 2")
    }

    @Test
    fun page_break_after_starts_new_page() {
        val pages = pageTexts(EpubFixtures.epub("""<p style="page-break-after:always">Alpha</p><p>Beta</p>"""))
        assertEquals(2, pages.size)
        assertTrue("Alpha" in pages[0] && "Beta" in pages[1])
    }

    private fun small(body: String) = EpubDocument.open(EpubFixtures.epub(body), EpubSettings(pageWidth = 300.0, pageHeight = 260.0))

    private fun lines(n: Int) = (1..n).joinToString("") { """<p style="margin:0">line $it</p>""" }

    @Test
    fun a_heading_moved_off_the_page_opens_no_page() {
        for (n in 1..14) {
            val bare = small(lines(n)).pageCount
            for (style in listOf("left:-999em", "left:100%;margin-left:200pt", "right:999em", "left:-999em;top:0")) {
                val doc = small(lines(n) + """<h2 style="position:absolute;$style;margin-top:3em">The heading</h2>""")
                assertEquals(bare, doc.pageCount, "$style after $n lines")
                assertEquals(1, doc.pages.flatMap { it.readingOrder() }.count { it.text == "The heading" }, "$style after $n lines")
            }
        }
    }

    @Test
    fun a_break_before_a_section_holds_when_a_hidden_heading_starts_it() {
        val doc = small(lines(3) + """<div style="page-break-before:always"><h2 style="position:absolute;left:-999em">The heading</h2><p>Next.</p></div>""")
        assertEquals(2, doc.pageCount)
        assertEquals(listOf("The heading", "Next."), doc.pages[1].readingOrder().map { it.text })
    }

    @Test
    fun text_for_screen_readers_opens_no_page() {
        val note = "A long description of the picture above, in many words for those who do not see it on the page."
        val box = "width:1px;height:1px;overflow:hidden"
        for (style in listOf(box, "position:absolute;$box", "position:absolute;margin:-1px;clip:rect(0,0,0,0);$box", "height:0;overflow:hidden")) {
            for (n in listOf(5, 13, 30)) {
                val bare = small(lines(n)).pageCount
                val doc = small(lines(n) + """<div style="$style">$note</div>""")
                assertEquals(bare, doc.pageCount, "$style after $n lines")
                assertEquals(note, doc.pages.flatMap { it.readingOrder() }.first { "description" in it.text }.text, style)
            }
        }
    }

    @Test
    fun a_static_box_does_not_hide_an_absolute_one_that_it_does_not_contain() {
        // The containing block of the note is the page, so the box of 30 points does not cut it (CSS Overflow 3, 3).
        fun doc(around: String) = small("""<div style="overflow:hidden;height:30pt;$around"><p>inside</p><div style="position:absolute;top:400pt">visible</div></div><p>after</p>""")
        fun shown(doc: EpubDocument) = doc.pages.map { page -> RecordingCanvas().also { page.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().joinToString("") { it.text } }
        val free = doc("")
        assertEquals(2, free.pageCount)
        assertTrue("visible" in shown(free)[1], "${shown(free)}")
        // A box that contains it does.
        assertEquals(1, doc("position:relative").pageCount)
    }

    @Test
    fun the_overflow_of_the_body_cuts_no_text() {
        val text = "<div>" + lines(60) + "</div>"
        val bare = small(text).pageCount
        assertTrue(bare > 2)
        val doc = small("<style>html,body{height:100%;overflow:hidden}</style>$text")
        assertEquals(bare, doc.pageCount)
        assertTrue("line 60" in doc.pages.last().readingOrder().joinToString("|") { it.text })
    }
}
