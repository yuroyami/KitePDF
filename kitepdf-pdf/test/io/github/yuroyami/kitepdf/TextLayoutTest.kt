package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.text.search
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How runs of text form lines, words and blocks, by their place on the page. */
class TextLayoutTest {

    private fun page(content: String, extra: String = ""): PdfPage =
        KitePDF.open(RawPdf.page(content.encodeToByteArray(), annots = extra)).pages[0]

    // --- #1114

    @Test
    fun a_replacement_covers_every_run_of_its_sequence() {
        val page = page("BT /F1 12 Tf 72 700 Td /Span << /ActualText (difficult) >> BDC (di) Tj (ffi) Tj (cult) Tj EMC ( word) Tj ET")
        assertEquals("difficult word", page.structuredText.plainText)
        assertEquals(1, page.search("difficult word").size)
        val quad = page.search("cult").single().quads.single()
        assertEquals(90.7, quad.left, 0.1)
        assertEquals(109.3, quad.right, 0.1)
    }

    @Test
    fun a_replacement_of_two_lines_reads_on_both() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td /Span << /ActualText (one two three four) >> BDC (ono two) Tj 0 -14 Td (threo four) Tj EMC 0 -14 Td (after) Tj ET",
        )
        assertEquals("one two\nthree four\nafter", page.structuredText.plainText.lines().joinToString("\n") { it.trim() })
        assertEquals(1, page.search("three four").size)
    }

    // --- #1119

    @Test
    fun a_double_spaced_paragraph_is_one_block() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td (A thesis about com-) Tj 0 -27.6 Td (pression of the text) Tj 0 -27.6 Td (that is double spaced) Tj ET",
        )
        assertEquals(1, page.structuredText.blocks.size)
        assertEquals(1, page.search("compression").size)
        assertEquals(1, page.search("text that is").size)
    }

    @Test
    fun an_empty_line_parts_two_single_spaced_paragraphs() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td (one) Tj 0 -14 Td (two) Tj 0 -14 Td (three) Tj 0 -28 Td (four) Tj 0 -14 Td (five) Tj 0 -14 Td (six) Tj ET",
        )
        assertEquals(listOf(3, 3), page.structuredText.blocks.map { it.lines.size })
    }

    // --- #1126

    @Test
    fun a_page_turned_any_way_reads_the_same_lines() {
        val lines = listOf("First line of the page", "Second line of the page", "Third line is longer than others", "Fourth")
        // The matrix of each quarter turn, with the lines 14 points apart towards the foot of the page as it shows.
        val pages = mapOf(
            0 to { i: Int -> "1 0 0 1 72 ${700 - 14 * i}" },
            90 to { i: Int -> "0 1 -1 0 ${92 + 14 * i} 72" },
            180 to { i: Int -> "-1 0 0 -1 540 ${92 + 14 * i}" },
            270 to { i: Int -> "0 -1 1 0 ${520 - 14 * i} 720" },
        )
        val quads = pages.map { (turn, at) ->
            val content = lines.withIndex().joinToString(" ") { (i, line) -> "BT /F1 12 Tf ${at(i)} Tm ($line) Tj ET" }
            val page = page(content, "/Rotate $turn")
            assertEquals(lines, page.structuredText.plainText.lines(), "at $turn")
            assertEquals(lines, page.textContent().plainText.lines(), "at $turn")
            page.search("Second line").single().quads.single()
        }
        for (quad in quads) {
            assertEquals(12.0, abs(quad.top - quad.bottom), 0.5, "$quads")
            assertEquals(quads[0].left, quad.left, 0.5, "$quads")
            assertEquals(quads[0].right, quad.right, 0.5, "$quads")
            assertEquals(quads[0].top, quad.top, 0.5, "$quads")
        }
    }

    // --- #1135

    @Test
    fun scripts_stay_on_the_line_of_their_text() {
        val page = page(
            "BT /F1 12 Tf 72 700 Td (E = mc) Tj /F1 8 Tf 5 Ts (2) Tj 0 Ts /F1 12 Tf ( and H) Tj /F1 8 Tf -3 Ts (2) Tj 0 Ts " +
                "/F1 12 Tf (O are known) Tj ET",
        )
        assertEquals("E = mc2 and H2O are known", page.structuredText.plainText)
        assertEquals("E = mc2 and H2O are known", page.extractText())
        for (word in listOf("mc2", "H2O")) assertEquals(1, page.search(word).size, word)
    }

    @Test
    fun small_text_of_another_line_stays_there() {
        // The caption starts under the end of the title, and its rows keep their own lines.
        val page = page("BT /F1 12 Tf 72 700 Td (Title) Tj /F1 8 Tf 25 -9 Td (caption) Tj 0 -1.5 Td (caption) Tj ET")
        assertTrue(page.structuredText.plainText.lines().filter { it.isNotBlank() }.size == 3, page.structuredText.plainText)
    }

    // --- #1142

    @Test
    fun text_on_its_head_reads_in_order_with_and_without_a_page_rotation() {
        val content = "BT /F1 12 Tf -1 0 0 -1 540 100 Tm (Upside down text) Tj 0 -14 Td (second line here) Tj ET"
        for (turn in listOf(0, 180)) {
            val page = page(content, "/Rotate $turn")
            assertEquals("Upside down text\nsecond line here", page.structuredText.plainText, "at $turn")
            val quad = page.search("Upside").single().quads.single()
            // Six letters of Helvetica from the start of the line, which lies right on the unturned page.
            assertEquals(if (turn == 0) 540.0 else 72.0, if (turn == 0) quad.right else quad.left, 0.5)
            assertEquals(37.4, quad.right - quad.left, 1.0, "at $turn")
        }
    }

    // --- #1139

    @Test
    fun a_tilted_scan_keeps_its_lines() {
        val lines = listOf("This scanned page is a little", "tilted because the paper went", "through the feeder at an angle")
        for (degrees in listOf(-1.0, 0.3, 1.0, 3.0)) {
            val angle = degrees * kotlin.math.PI / 180
            val cos = kotlin.math.cos(angle)
            val sin = kotlin.math.sin(angle)
            val content = lines.withIndex().joinToString(" ") { (i, line) ->
                var along = 0.0
                line.split(' ').joinToString(" ") { word ->
                    val x = 72 + along * cos + 16 * i * sin
                    val y = 600 + along * sin - 16 * i * cos
                    along += word.length * 7 + 4
                    "BT /F1 12 Tf $cos $sin ${-sin} $cos $x $y Tm ($word) Tj ET"
                }
            }
            val page = page(content)
            assertEquals(lines, page.structuredText.plainText.lines(), "at $degrees degrees")
            assertEquals(1, page.search("scanned page").size, "at $degrees degrees")
        }
    }

    // --- #1141

    private fun column(x: Int, lines: List<String>, top: Int = 700) =
        lines.withIndex().joinToString(" ") { (i, line) -> "BT /F1 11 Tf $x ${top - 14 * i} Td ($line) Tj ET" }

    private val left = listOf("Left column line one talks", "of apples and pears that", "grow on the hill where")
    private val right = listOf("Right column line one is", "about boats and rivers", "that run to the sea and")

    @Test
    fun two_columns_read_one_after_the_other() {
        // On one grid of baselines, and with the right column seven points lower.
        for (top in listOf(700, 693)) {
            val page = page(column(72, left) + " " + column(320, right, top))
            assertEquals(left + right, page.structuredText.plainText.lines().filter { it.isNotEmpty() }, "at $top")
            assertEquals(2, page.search("apples and pears that grow").single().quads.size)
            // A drag from the start of the left column to its end copies the left column alone.
            val text = page.textContent()
            assertEquals(left.joinToString("\n"), text.textRange(0, left.sumOf { it.length } - 1))
        }
    }

    @Test
    fun a_heading_and_a_footer_stay_around_the_columns() {
        val head = "BT /F1 11 Tf 72 740 Td (A heading that runs across both of the columns of this page of text) Tj ET "
        val foot = " BT /F1 11 Tf 72 640 Td (A footer that runs across both of the columns of this page of text too) Tj ET"
        val lines = page(head + column(72, left) + " " + column(320, right) + foot).structuredText.plainText.lines().filter { it.isNotEmpty() }
        assertEquals(left + right, lines.drop(1).dropLast(1))
    }

    @Test
    fun the_rows_of_a_table_stay_whole() {
        val table = column(72, listOf("Item", "Blue pencil", "Paper", "Ink")) + " " + column(250, listOf("Price", "1.20", "4.00", "7.50")) + " " +
            column(400, listOf("Total", "2.40", "8.00", "7.50"))
        assertEquals("Item Price Total\nBlue pencil 1.20 2.40\nPaper 4.00 8.00\nInk 7.50 7.50", page(table).structuredText.plainText)
    }

    /** The rows of a table, drawn row by row, with the cells of each at [xs]. */
    private fun rows(xs: List<Int>, cells: List<List<String>>, top: Int = 700) = cells.withIndex().joinToString(" ") { (i, row) ->
        row.withIndex().joinToString(" ") { (k, cell) -> "BT /F1 11 Tf ${xs[k]} ${top - 14 * i} Td ($cell) Tj ET" }
    }

    @Test
    fun a_table_with_long_cells_stays_whole() {
        val prices = listOf(
            listOf("Blue pencil with a soft core", "1.20 euro for each box of ten"),
            listOf("Drawing paper of heavy weight", "4.00 euro for each pack of fifty"),
            listOf("Black ink in a glass bottle", "7.50 euro for each full bottle"),
            listOf("A brush of the finest hair", "9.10 euro for each brush alone"),
        )
        assertEquals(prices.map { it.joinToString(" ") }, page(rows(listOf(72, 320), prices)).structuredText.plainText.lines())
        val form = listOf(
            listOf("Full name of the applicant", "Maria Lopez de la Cruz"),
            listOf("Street and number of the house", "14 Long Road at the lake"),
            listOf("Reason for this new request", "The old card was lost"),
        )
        assertEquals(form.map { it.joinToString(" ") }, page(rows(listOf(72, 320), form)).structuredText.plainText.lines())
        // A gap in one long row is no gutter either when its neighbours leave it open.
        val years = List(12) { listOf("${2001 + it} to ${2002 + it}", "Engineer for bridges and roads", "at the office of the city") }
        assertEquals(years.map { it.joinToString(" ") }, page(rows(listOf(72, 180, 380), years)).structuredText.plainText.lines())
    }

    @Test
    fun a_table_whose_cells_hold_several_lines_stays_whole() {
        val content = (0 until 4).joinToString(" ") { column(72, left, 700 - 60 * it) + " " + column(320, right, 700 - 60 * it) }
        val lines = left.zip(right) { a, b -> "$a $b" }
        assertEquals(List(4) { lines }.flatten(), page(content).structuredText.plainText.lines().filter { it.isNotEmpty() })
    }

    @Test
    fun a_table_under_two_columns_keeps_its_rows() {
        val cells = listOf(listOf("Item", "Price"), listOf("Pencil", "1.20"), listOf("Paper", "4.00"), listOf("Ink", "7.50"))
        val content = column(72, left) + " " + column(320, right) + " " + rows(listOf(72, 320), cells, top = 658)
        assertEquals(left + right + cells.map { it.joinToString(" ") }, page(content).structuredText.plainText.lines().filter { it.isNotEmpty() })
    }

    // --- #1135

    @Test
    fun letters_with_a_rise_of_their_own_stay_on_the_line() {
        // As a shaped word of Nastaliq climbs (#1134).
        val page = page("BT /F1 12 Tf 72 700 Td 14 Ts (ab) Tj 7 Ts (cd) Tj 0 Ts (ef) Tj 0 -30 Td (next) Tj ET")
        assertEquals(listOf("abcdef", "next"), page.structuredText.plainText.lines().filter { it.isNotEmpty() })
        assertEquals("abcdef\nnext", page.extractText())
    }

    @Test
    fun a_big_first_letter_leaves_the_lines_beside_it_apart() {
        val beside = listOf("he first line stands high", "second line stands below", "third line stands on it")
        // Three lines beside an initial on the baseline of the third, then two beside a number between them.
        val capital = "BT /F1 44 Tf 72 672 Td (T) Tj ET " + column(100, beside)
        val read = page(capital).structuredText.plainText.lines().filter { it.isNotEmpty() }
        assertEquals(3, read.size, "$read")
        for (line in beside) assertEquals(1, read.count { line in it }, "$line in $read")
        val number = "BT /F1 30 Tf 72 690 Td (42) Tj ET BT /F1 11 Tf 106 703 Td (goals in one season) Tj ET BT /F1 11 Tf 106 684 Td (and no red card at all) Tj ET"
        assertEquals(setOf("42", "goals in one season", "and no red card at all"), page(number).structuredText.plainText.lines().filter { it.isNotEmpty() }.toSet())
    }

    @Test
    fun lines_beside_a_letter_or_a_number_twice_their_size_stay_apart() {
        fun read(content: String) = page(content).structuredText.plainText.lines().filter { it.isNotEmpty() }
        // An initial of 2 em, near the baseline of the second line and on it, with the text in one show or in one a word.
        val apart = read("BT /F1 22 Tf 72 688 Td (T) Tj ET ${column(87, listOf("he first line stands high", "second line stands below"))}")
        assertEquals(listOf("he first line stands high", "T", "second line stands below"), apart)
        val words = "BT /F1 11 Tf 87 700 Td (he) Tj 15 0 Td (first) Tj 22 0 Td (line) Tj 20 0 Td (stands) Tj ET BT /F1 11 Tf 87 688 Td (second) Tj 40 0 Td (line) Tj ET"
        assertEquals(listOf("he first line stands", "Tsecond line"), read("BT /F1 22 Tf 72 688 Td (T) Tj ET $words"))
        val number = read("BT /F1 24 Tf 72 690 Td (42) Tj ET BT /F1 11 Tf 101 699 Td (goals in one season) Tj ET BT /F1 11 Tf 101 684 Td (and no red card at all) Tj ET")
        assertEquals(setOf("42", "goals in one season", "and no red card at all"), number.toSet())
        // A superscript over a subscript joins, and so does a long subscript alone.
        assertEquals(1, read("BT /F1 12 Tf 72 700 Td (T) Tj /F1 8 Tf 7.4 5 Td (n+1) Tj 0 -8 Td (critical) Tj ET").size)
        assertEquals(1, read("BT /F1 12 Tf 72 700 Td (T) Tj /F1 8 Tf 7.4 -3 Td (equilibrium) Tj ET").size)
    }

    @Test
    fun indices_and_exponents_at_one_base_join_it() {
        fun read(content: String) = page(content).structuredText.plainText.lines().filter { it.isNotEmpty() }
        for (advance in listOf(14.0, 16.5, 20.0)) {
            val powers = (1..5).joinToString(" ") { i ->
                "BT /F1 10 Tf ${72 + (i - 1) * advance} 700 Td (p) Tj /F1 7 Tf 5.56 -2 Td ($i) Tj 0 6 Td (12) Tj ET"
            }
            assertEquals(listOf("p121 p122 p123 p124 p125"), read(powers), "$advance")
        }
        assertEquals(1, read("BT /F1 12 Tf 72 700 Td (E) Tj /F1 8 Tf 8 5 Td (2) Tj 0 -8 Td (interaction) Tj ET").size)
    }

    @Test
    fun columns_with_an_initial_or_a_page_number_by_the_gutter_stay_apart() {
        // The gutter is 24 points wide, less than the size of the initials.
        fun initial(letter: Char, x: Int) = "BT /F1 33 Tf $x 677 Td ($letter) Tj ET "
        val one = column(72, left) + " " + initial('R', 230) + column(256, right)
        for (content in listOf(one, initial('L', 40) + one)) {
            val lines = page(content).structuredText.plainText.lines()
            for (text in left + right) assertTrue(text in lines, "$lines")
            assertTrue(lines.indexOf(left[2]) < lines.indexOf(right[0]), "$lines")
        }
        for (y in listOf(650, 658)) {
            val lines = page(column(72, left) + " " + column(320, right) + " BT /F1 11 Tf 250 $y Td (12) Tj ET").structuredText.plainText.lines()
            assertEquals(left + right, lines.filter { it.isNotEmpty() && it != "12" }, "$y")
        }
    }

    @Test
    fun a_word_of_a_tilted_scan_is_found_at_its_place() {
        val lines = listOf("This scanned page is a little", "tilted because the paper went", "through the feeder at an angle", "and nobody turned it back again")
        for (degrees in listOf(-3.0, 2.0, 3.0)) for (turn in listOf(0, 90)) {
            val angle = degrees * kotlin.math.PI / 180
            val cos = kotlin.math.cos(angle)
            val sin = kotlin.math.sin(angle)
            val middles = ArrayList<Triple<String, Double, Double>>()
            val content = lines.withIndex().joinToString(" ") { (i, line) ->
                var along = 0.0
                line.split(' ').joinToString(" ") { word ->
                    fun at(a: Double, up: Double) = (72 + a * cos + (16 * i - up) * sin) to (600 + a * sin - (16 * i - up) * cos)
                    val (x, y) = at(along, 0.0)
                    at(along + word.length * 2.5, 3.0).let { middles += Triple(word, it.first, it.second) }
                    along += word.length * 7 + 4
                    "BT /F1 12 Tf $cos $sin ${-sin} $cos $x $y Tm ($word) Tj ET"
                }
            }
            val page = page(content, "/Rotate $turn")
            val text = page.textContent()
            for ((word, x, y) in middles) {
                val (dx, dy) = if (turn == 0) x to 792 - y else y to x
                assertEquals(word, text.wordAt(dx, dy)?.text, "at $degrees degrees, turned $turn")
            }
            val quad = page.search("scanned").single().quads.single()
            val high = minOf(abs(quad.top - quad.bottom), abs(quad.right - quad.left))
            assertTrue(high < 18.0, "a quad $high points high at $degrees degrees")
        }
    }

    @Test
    fun a_page_of_many_words_takes_a_time_that_grows_with_their_number() {
        // Each second word is a script beside its base, in lines of 100.
        fun time(lines: Int): Long {
            val content = (0 until lines).joinToString(" ") { i ->
                "BT 1 0 0 1 20 ${40000 - 14 * i} Tm " + List(50) { "/F1 10 Tf (ab) Tj /F1 6 Tf 3 Ts (2) Tj 0 Ts 16 0 Td" }.joinToString(" ") + " ET"
            }
            return (0 until 3).minOf {
                val page = page(content)
                val start = kotlin.time.TimeSource.Monotonic.markNow()
                assertEquals(lines, page.structuredText.blocks.sumOf { it.lines.size })
                start.elapsedNow().inWholeMilliseconds
            }
        }
        time(20)
        val few = time(40)
        val many = time(200)
        assertTrue(many < 13 * maxOf(few, 10L), "five times the words took $many ms after $few ms")
    }
}
