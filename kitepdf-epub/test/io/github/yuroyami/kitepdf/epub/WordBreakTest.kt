package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteTextLine
import io.github.yuroyami.kitepdf.core.registerBundledHyphenation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `word-break` and `-epub-word-break`: `break-all` and `keep-all` (CSS Text 3, 5.2, #508). */
class WordBreakTest {

    init {
        registerBundledHyphenation()
    }

    private val settings = EpubSettings(pageWidth = 400.0, pageHeight = 2000.0)

    /** The text of the W3C test book's `break-all` sample, which is meant to fill each line to the edge. */
    private val austen = "In the society of his nephew and niece, and their children, the old Gentleman’s days were " +
        "comfortably spent. His attachment to them all increased. The constant attention of Mr. and Mrs. Henry " +
        "Dashwood to his wishes, which proceeded not merely from interest, but from goodness of heart, gave him " +
        "every degree of solid comfort which his age could receive; and the cheerfulness of the children added " +
        "a relish to his existence."

    private val korean = "한국어 문장은 띄어쓰기로 낱말을 나누므로 줄은 낱말 사이에서 바뀌어야 읽기 편합니다 ".repeat(6).trim()

    private val japanese = "日本語の文章です。".repeat(12)

    private fun text(body: String) = EpubDocument.open(EpubFixtures.epub(body), settings).pages[0].textContent()

    private fun lines(body: String): List<KiteTextLine> = text(body).blocks.single().lines

    /** Chromium breaks there in text that does not wrap too (#1472). */
    @Test
    fun a_line_breaks_at_a_wbr() {
        val halves = listOf("abcdefghijklmnopqrstuvwxyzabcdefghij", "klmnopqrstuvwxyzabcdefghijklmnopqrst")
        for (style in listOf("", "white-space:nowrap")) {
            assertEquals(halves, lines("<p style='$style'>${halves[0]}<wbr/>${halves[1]}</p>").map { it.text.trim() }, style)
        }
        assertEquals(listOf("one two"), lines("<p>one t<wbr/>wo</p>").map { it.text })
        assertEquals(listOf("one two"), lines("<p>one <wbr/>two</p>").map { it.text })
    }

    @Test
    fun a_wbr_leaves_the_text_around_it_alone() {
        fun box(html: String, css: String = "", width: Double = 100.0) = layoutOf(html, "p,div{margin:0} $css", width = width).all().filterIsInstance<TextBlockBox>().flatMap { it.lines }
        // The first line keeps its style.
        fun end(word: String, css: String) = box("<p>$word</p>", css, 300.0).single().right
        val first = "p::first-line{font-size:20pt}"
        assertEquals(end("abcdefgh", first), end("abcd<wbr/>efgh", first), 0.01)
        assertTrue(end("abcd<wbr/>efgh", first) > end("abcd<wbr/>efgh", "") * 1.5)
        // An inline-block is one unit of its line.
        fun lines(word: String) = box("<div>abcde fgh <span style='display:inline-block'>abcdefg${word}hijklm</span> xy</div>").map { it.text }
        assertEquals(lines(""), lines("<wbr/>"))
        // A space beside the place does not start the next line.
        for (text in listOf("abcdefghijklmn <wbr/>ijklmnopq rst", "abcdefghijklmn<wbr/> ijklmnopq rst")) {
            val found = box("<div style='white-space:nowrap'>$text</div>")
            assertEquals(2, found.size, text)
            assertEquals(found[0].left, found[1].left, 0.01, text)
        }
    }

    @Test
    fun break_all_fills_each_line_and_breaks_inside_words() {
        for (property in listOf("word-break", "-epub-word-break")) {
            val lines = lines("""<p style="$property:break-all">$austen</p>""")
            assertTrue(lines.size > 3, property)
            for (line in lines.dropLast(1)) {
                assertTrue(line.bounds.right <= 353.0, "$property: '${line.text}' ends at ${line.bounds.right}")
                assertTrue(line.bounds.right > 352.0 - 20.0, "$property: '${line.text}' fills its line, ends at ${line.bounds.right}")
            }
            val words = austen.split(' ').toSet()
            assertTrue(
                lines.any { l -> l.text.trim().split(' ').last() !in words },
                "$property: some line ends inside a word (${lines.map { it.text }})",
            )
        }
    }

    @Test
    fun break_all_never_starts_a_line_with_a_closing_mark_and_copies_whole() {
        // Many widths, so that some line would end just before a comma, a stop or an apostrophe.
        for (width in 200..420 step 3) {
            val text = EpubDocument.open(
                EpubFixtures.epub("""<p style="word-break:break-all">$austen</p>"""),
                EpubSettings(pageWidth = width.toDouble(), pageHeight = 4000.0, margin = 10.0),
            ).pages[0].textContent()
            for (line in text.blocks[0].lines) {
                val first = line.text.trimStart().first()
                assertTrue(first !in ".,;’", "width $width: '${line.text}' starts with a mark that closes the line before")
            }
            assertEquals(austen, text.copyText(0, text.charCount - 1), "width $width")
        }
    }

    @Test
    fun break_all_breaks_a_long_word_without_overflow_wrap() {
        val url = "https://example.com/a/very/long/path/that/never/ends/and/keeps/going/on/and/on/and/on/index.html"
        val lines = lines("""<p style="overflow-wrap:normal;word-break:break-all">$url</p>""")
        assertTrue(lines.size > 1, "${lines.map { it.text }}")
        for (line in lines) assertTrue(line.bounds.right <= 353.0, "'${line.text}' ends at ${line.bounds.right}")
    }

    @Test
    fun break_all_does_not_hyphenate() {
        val lines = lines("""<p lang="en" style="hyphens:auto;word-break:break-all">$austen</p>""")
        assertTrue(lines.none { it.text.trimEnd().endsWith("-") }, "${lines.map { it.text }}")
    }

    @Test
    fun keep_all_breaks_korean_only_between_words() {
        val words = korean.split(' ').toSet()
        val normal = lines("<p>$korean</p>")
        assertTrue(
            normal.any { l -> l.text.trim().split(' ').any { it !in words } },
            "without keep-all a Korean line breaks inside a word (${normal.map { it.text }})",
        )
        for (property in listOf("word-break", "-epub-word-break")) {
            val lines = lines("""<p style="$property:keep-all">$korean</p>""")
            assertTrue(lines.size > 2, property)
            for (line in lines) {
                assertTrue(line.text.trim().split(' ').all { it in words }, "$property: '${line.text}' holds a broken word")
                assertTrue(line.bounds.right <= 353.0, "$property: '${line.text}' ends at ${line.bounds.right}")
            }
        }
    }

    @Test
    fun keep_all_breaks_cjk_text_after_its_closing_marks() {
        val lines = lines("""<div style="word-break:keep-all"><p>$japanese</p></div>""")
        assertTrue(lines.size > 2, "${lines.map { it.text }}")
        for (line in lines) assertTrue(line.text.trimEnd().endsWith("。"), "'${line.text}' ends after a full stop")
    }

    @Test
    fun keep_all_breaks_before_an_opening_mark() {
        val sentence = "前の文です「引用の文です」"
        val lines = lines("""<p style="word-break:keep-all">${sentence.repeat(10)}</p>""")
        assertTrue(lines.size > 2)
        for (line in lines) {
            val t = line.text.trim()
            assertTrue(t.startsWith("前") || t.startsWith("「"), "'$t' starts at a word: a sentence or an opening bracket")
        }
    }

    @Test
    fun normal_sets_it_back() {
        val lines = lines("""<div style="word-break:break-all"><p style="word-break:normal">$austen</p></div>""")
        val words = austen.split(' ').toSet()
        assertTrue(lines.all { l -> l.text.trim().split(' ').all { it in words } }, "${lines.map { it.text }}")
    }
}
