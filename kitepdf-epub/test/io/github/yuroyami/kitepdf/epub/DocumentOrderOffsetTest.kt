package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An offset counts a chapter's text in the order of the document, not in the order in which the
 * pages show it. The two differ beside a float and in a table row that a page edge splits, and the
 * second one changes with the font size and the page (#1475).
 */
class DocumentOrderOffsetTest {

    /** Words of six letters that are nowhere else in a chapter. */
    private fun words(name: String, count: Int): String =
        (0 until count).joinToString(" ") { name + it.toString().padStart(3, '0') }

    /** The markup of a chapter, and its text in the order of the document, with U+FFFC for an inline-block or a picture. */
    private class Chapter(val html: String, val text: String)

    private val before = words("bef", 30)
    private val after = words("aft", 90)
    private val float = words("flo", 12)

    private val floatWithMargin = Chapter(
        "<p>$before</p><div style=\"float:left;width:90pt;margin-top:22pt\">$float</div><p>$after</p>",
        before + float + after,
    )
    private val floatInParagraph = Chapter(
        "<p>$before<span style=\"float:left;width:90pt;margin-top:9pt\">$float</span> $after</p>",
        "$before$float $after",
    )
    private val splitRow = Chapter(
        "<p>$before</p><table><tr><td>${words("one", 60)}</td><td>${words("two", 80)}</td></tr>" +
            "<tr><td>${words("thr", 9)}</td><td>${words("fou", 9)}</td></tr></table><p>$after</p>",
        before + words("one", 60) + words("two", 80) + words("thr", 9) + words("fou", 9) + after,
    )

    /** The first cell stands at the foot of the row, on a later page than the start of the second one. */
    private val footCell = Chapter(
        "<table><tr><td style=\"vertical-align:bottom\">${words("one", 3)}</td><td>$after</td></tr></table>",
        words("one", 3) + after,
    )

    private val narrow = EpubSettings(pageWidth = 260.0, pageHeight = 300.0, margin = 15.0, hyphenate = false)
    private val sizes = listOf(10.0, 14.0, 16.0, 18.0, 20.0)
    private val paged = sizes.map { narrow.copy(fontSize = it) } + sizes.map { narrow.copy(fontSize = it, pageWidth = 620.0) }
    private val layouts = paged + sizes.map { narrow.copy(fontSize = it, scrolled = true) }

    private val picture = listOf("OEBPS/pic.bmp" to EpubFixtures.bmp2x1())

    private fun open(html: String, settings: EpubSettings = narrow): EpubDocument =
        EpubDocument.open(EpubFixtures.epub(html, picture), settings)

    private fun EpubDocument.locations(): List<KiteLocation> = (0 until pageCountIn(0)).map { KiteLocation(0, it) }

    /** The words that a page shows, each with the offset of its first letter. */
    private fun wordsOn(doc: EpubDocument, location: KiteLocation): Map<String, Int> =
        doc.page(location).textContent().blocks.flatMap { it.lines }.flatMap { line ->
            Regex("\\S+").findAll(line.text).map { it.value to assertNotNull(line.sourceOffsets)[it.range.first] }
        }.toMap()

    private fun wordsOf(doc: EpubDocument): Map<String, Int> = doc.locations().map { wordsOn(doc, it) }.fold(emptyMap()) { all, page -> all + page }

    /** Checks every word and every page of [chapter] in [layouts]. */
    private fun assertCountsInDocumentOrder(chapter: Chapter) {
        val places = Regex("[a-z]{3}\\d{3}").findAll(chapter.text).associate { it.value to it.range.first }
        for (settings in layouts) {
            val at = "${settings.fontSize} pt on a page ${settings.pageWidth} wide" + if (settings.scrolled == true) ", scrolled" else ""
            val doc = open(chapter.html, settings)
            val shown = wordsOf(doc)
            assertEquals(places.keys, shown.keys.filter { it in places }.toSet(), "every word shows at $at")
            assertEquals(emptyList(), places.filter { (word, place) -> shown[word] != place }.map { (word, place) -> "$word is at ${shown[word]}, not $place" }, at)
            assertEquals(chapter.text.length, doc.bookmarkOf(KiteLocation(0, doc.pageCountIn(0))).charOffset, "the length of the text at $at")
            for (location in doc.locations()) {
                val offsets = wordsOn(doc, location).values
                if (offsets.isEmpty()) continue
                assertEquals(location, doc.locate(doc.bookmarkOf(location)), "the bookmark of page ${location.page} at $at")
                for (offset in offsets) if (offset > 0) assertEquals(location, doc.locate(KiteBookmark.Flow(0, offset)), "offset $offset at $at")
            }
        }
    }

    @Test
    fun a_float_with_a_margin_moves_no_offset() = assertCountsInDocumentOrder(floatWithMargin)

    @Test
    fun a_float_in_a_paragraph_moves_no_offset() = assertCountsInDocumentOrder(floatInParagraph)

    @Test
    fun a_table_row_that_a_page_edge_splits_moves_no_offset() {
        // What the layouts must hold, or the test proves nothing.
        val split = paged.count { settings ->
            val doc = open(splitRow.html, settings)
            doc.locations().zipWithNext().any { (page, next) -> wordsOn(doc, page).keys.any { it.startsWith("two") } && wordsOn(doc, next).keys.any { it.startsWith("one") } }
        }
        assertTrue(split >= 5, "a page edge splits the row in $split layouts")
        assertCountsInDocumentOrder(splitRow)
    }

    @Test
    fun the_text_of_a_box_in_a_paragraph_counts_where_it_reads() {
        val note = words("not", 6)
        fun span(style: String) = "<span style=\"$style\">$note</span>"
        for (style in listOf("position:absolute;left:0", "position:absolute;bottom:0;left:20pt", "float:right;width:70pt", "float:left;width:70pt;margin-top:40pt")) {
            // Inside a word it reads after the word, which stays one (#1192).
            assertCountsInDocumentOrder(Chapter("<p>$before xy${span(style)}z001 $after</p>", "$before xyz001$note $after"))
            // A box that starts the paragraph, as a drop cap does.
            assertCountsInDocumentOrder(Chapter("<p>$before</p><p>${span(style)}$after</p>", before + note + after))
        }
        // An inline-block that holds blocks, with a float in it, before the character that stands for it (#840).
        assertCountsInDocumentOrder(
            Chapter(
                "<div>$before <span style=\"display:inline-block;width:110pt\"><div>${words("inn", 5)}<span style=\"float:right;margin-top:12pt\">flo001</span></div><div>${words("low", 5)}</div></span> $after</div>",
                "$before ${words("inn", 5)}flo001${words("low", 5)}\uFFFC $after",
            ),
        )
    }

    @Test
    fun a_page_starts_with_the_text_of_an_inline_block_that_goes_on() {
        // The character that stands for the box is on the page of the box's last line.
        val tail = "<div>$before <span style=\"display:inline-block;width:110pt\"><div>$after</div></span></div>"
        val doc = open(tail, narrow.copy(fontSize = 16.0))
        val starts = doc.locations().map { doc.bookmarkOf(it).charOffset }
        assertTrue(starts.size > 2, "the box goes over a page edge")
        assertEquals(starts.sorted(), starts)
    }

    @Test
    fun boxes_that_stand_beside_or_over_the_text_move_no_offset() {
        val side = words("sid", 14)
        for (style in listOf("position:absolute;top:30pt;left:10pt", "position:absolute;left:-999em", "position:relative;top:90pt")) {
            assertCountsInDocumentOrder(Chapter("<p>$before</p><div style=\"$style\">$side</div><p>$after</p>", before + side + after))
        }
        assertCountsInDocumentOrder(
            Chapter("<div style=\"display:flex\"><div style=\"order:2;width:50%\">$before</div><div style=\"width:50%\">$after</div></div>", before + after),
        )
        assertCountsInDocumentOrder(Chapter("<div style=\"column-count:2\"><p>$before</p><p>$after</p></div><p>$side</p>", before + after + side))
        assertCountsInDocumentOrder(Chapter("<style>html{writing-mode:vertical-rl}</style>" + floatWithMargin.html, floatWithMargin.text))
    }

    @Test
    fun a_page_that_shows_the_first_character_after_other_text_keeps_its_bookmark() {
        val doc = open(footCell.html, narrow.copy(fontSize = 16.0))
        val last = doc.locations().last()
        assertTrue(last.page > 0 && "one000" in wordsOn(doc, last), "the first cell is on the last page")
        assertEquals(KiteLocation(0, 0), doc.locate(KiteBookmark.Flow(0, 0)), "the chapter starts on its first page")
        assertCountsInDocumentOrder(footCell)
    }

    /** The page of [doc] that shows the last word of a tall float, and the words on it that start with each of [names]. */
    private fun restOfFloat(doc: EpubDocument, last: String, vararg names: String): Pair<KiteLocation, List<Map<String, Int>>> {
        val page = doc.locations().single { last in wordsOn(doc, it) }
        val shown = names.map { name -> wordsOn(doc, page).filterKeys { it.startsWith(name) } }
        assertTrue(page.page > 0 && shown.none { it.isEmpty() }, "page ${page.page} shows ${wordsOn(doc, page).keys}")
        return page to shown
    }

    @Test
    fun a_page_with_the_rest_of_a_float_starts_with_the_text_beside_it() {
        // A block in the float is out of the flow too.
        for (float in listOf(words("flo", 40), "<p>${words("flo", 40)}</p>")) {
            val doc = open("<div style=\"float:left;width:90pt\">$float</div><p>$after</p>")
            val (page, shown) = restOfFloat(doc, "flo039", "aft")
            assertEquals(shown.single().values.min(), doc.bookmarkOf(page).charOffset)
        }
    }

    @Test
    fun a_page_with_the_rest_of_a_float_and_the_text_after_it_starts_with_the_float() {
        // The note goes on to the next page, so the text after it is a stretch of its own on this one.
        val note = "<span style=\"float:right;width:90pt\">${words("not", 25)}</span>"
        val doc = open("<div style=\"float:left;width:90pt\">${words("flo", 40)}</div><p style=\"clear:both\">${words("nea", 3)}$note $after</p>")
        val (page, shown) = restOfFloat(doc, "flo039", "flo", "nea", "aft")
        assertFalse("not024" in wordsOn(doc, page), "the note goes on to the next page")
        assertEquals(shown.first().values.min(), doc.bookmarkOf(page).charOffset)
    }

    @Test
    fun a_page_without_text_has_the_offset_of_the_next_text() {
        // The picture fills a page of its own, after the float and its text.
        val html = floatWithMargin.html + "<img src=\"pic.bmp\" style=\"display:block;clear:both;width:200pt;height:265pt\"/><p>${words("end", 9)}</p>"
        for (settings in paged) {
            val doc = open(html, settings)
            val blank = doc.locations().single { wordsOn(doc, it).isEmpty() }
            val next = KiteLocation(0, blank.page + 1)
            assertEquals(KiteBookmark.Flow(0, floatWithMargin.text.length), doc.bookmarkOf(blank))
            assertEquals(doc.bookmarkOf(blank), doc.bookmarkOf(next))
            assertEquals(next, doc.locate(doc.bookmarkOf(blank)))
        }
    }

    @Test
    fun a_range_covers_the_same_words_in_every_layout() {
        val ends = mapOf(
            floatWithMargin to listOf("bef025" to "flo004", "flo002" to "flo009", "flo009" to "aft030", "aft050" to "aft060"),
            floatInParagraph to listOf("bef025" to "flo004", "flo002" to "flo009", "flo009" to "aft030", "aft050" to "aft060"),
            splitRow to listOf("one030" to "one059", "two060" to "two079", "one050" to "two010", "bef020" to "fou003"),
        )
        for ((chapter, ranges) in ends) for ((first, last) in ranges) {
            val from = chapter.text.indexOf(first)
            val until = chapter.text.indexOf(last) + last.length
            val range = assertNotNull(open(chapter.html).textRangeOf(KiteBookmark.Flow(0, from), KiteBookmark.Flow(0, until)))
            val words = Regex("[a-z]{3}\\d{3}").findAll(chapter.text.substring(from, until)).map { it.value }.toSet()
            for (settings in layouts) {
                val found = assertNotNull(open(chapter.html, settings).locate(range))
                assertFalse(found.repaired, "$first to $last at ${settings.fontSize} pt")
                assertEquals(words, found.hits.flatMap { it.text.split(Regex("\\s+")) }.toSet(), "$first to $last at ${settings.fontSize} pt")
                assertEquals(found.hits.map { it.location }.distinct(), found.hits.map { it.location }.sortedBy { it?.page }, "one hit a page, in order")
            }
        }
    }

    @Test
    fun a_reader_page_start_takes_its_character_after_a_float_and_a_table() {
        for (chapter in listOf(floatWithMargin, splitRow)) {
            val mark = KiteBookmark.Flow(0, chapter.text.indexOf("aft040"))
            for (settings in paged) {
                val doc = open(chapter.html).withSettings(settings, mark)
                val page = doc.locate(mark)
                assertEquals("aft040", wordsOn(doc, page).keys.first { it.startsWith("aft") }, "at ${settings.fontSize} pt")
                assertEquals(mark, doc.bookmarkOf(page))
            }
        }
    }

    @Test
    fun a_fixed_layout_page_counts_its_text_in_the_order_of_the_document() {
        // The first box in the document is the lowest on the page.
        val page = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><meta name=\"viewport\" content=\"width=400, height=400\"/></head><body>" +
            "<div style=\"position:absolute;top:300px;left:10px\">low001</div><div style=\"position:absolute;top:20px;left:10px\">top001</div></body></html>"
        val doc = EpubDocument.open(PrePaginatedFixture.epub(page))
        assertEquals(mapOf("low001" to 0, "top001" to 6), wordsOf(doc))
    }

    /**
     * The numbers are those of 0.16.1, which counted the lines of the pages one after the other. The pages
     * show this chapter in the order of the document, so both ways give the same.
     */
    @Test
    fun a_chapter_that_its_pages_show_in_order_keeps_the_offsets_of_older_versions() {
        val html = "<h1>${words("hea", 3)}</h1><p>$before</p><ul><li>${words("ite", 9)}</li><li>${words("lis", 30)}</li></ul>" +
            "<p><img src=\"pic.bmp\" style=\"width:150pt;height:260pt\"/></p>" +
            "<p><span style=\"float:left;font-size:3em\">D</span>${words("dro", 40)}</p>" +
            "<table><tr><td>${words("one", 4)}</td><td>${words("two", 4)}</td></tr></table><p>$after</p>"
        val places = mapOf(
            "hea000" to 0, "bef000" to 20, "ite000" to 229, "lis000" to 291, "D" to 501, "dro000" to 502, "one000" to 781, "two000" to 808, "aft000" to 835,
        )
        val pages = mapOf(
            narrow to listOf(0, 291, 500, 501, 961, 1464),
            narrow.copy(fontSize = 17.0, pageWidth = 400.0) to listOf(0, 229, 500, 501, 835, 1374, 1464),
        )
        for ((settings, starts) in pages) {
            val doc = open(html, settings)
            assertEquals(places, wordsOf(doc).filterKeys { it in places })
            // The last number is the length of the text.
            assertEquals(starts, (0..doc.pageCountIn(0)).map { doc.bookmarkOf(KiteLocation(0, it)).charOffset })
        }
    }
}
