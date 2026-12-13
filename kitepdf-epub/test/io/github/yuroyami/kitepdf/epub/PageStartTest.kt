package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteLineEnd
import io.github.yuroyami.kitepdf.core.registerBundledHyphenation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Reader-selected fragmentation keeps the source intact and the first visible text at the cursor. */
class PageStartTest {
    init { registerBundledHyphenation() }

    private val prefix = (0 until 90).joinToString(" ") { "prefix${it.toString().padStart(3, '0')}" } + " "
    private val target = "ReaderCursorHere emoji 😀 styled bold text continues with the same source identity. "
    private val suffix = (0 until 120).joinToString(" ") { "suffix${it.toString().padStart(3, '0')}" }
    private val text = prefix + target + suffix
    private val anchor = KiteBookmark.Flow(0, codePointCount(prefix))
    private val bytes = EpubFixtures.epubMultiSpine(listOf(
        "<p style=\"margin:0\">$prefix<strong>ReaderCursorHere</strong> emoji 😀 styled <em>bold text</em> continues with the same source identity. $suffix</p>",
        "<p>Other chapter must remain unlaid.</p>",
    ))
    private val settings = EpubSettings(pageWidth = 240.0, pageHeight = 250.0, margin = 12.0, fontSize = 14.0, hyphenate = false)
    private fun anchored(bytes: ByteArray, mark: KiteBookmark.Flow): EpubDocument {
        val base = EpubDocument.open(bytes, settings)
        try { return base.withSettings(settings, mark) } finally { base.close() }
    }

    private fun compact(s: String) = s.replace(Regex("\\s+"), "")
    private fun allText(doc: EpubDocument): String = (0 until doc.pageCountIn(0)).joinToString("") { p ->
        doc.page(KiteLocation(0, p)).textContent().blocks.flatMap { it.lines }.joinToString("") { it.text }
    }
    private fun firstText(doc: EpubDocument, mark: KiteBookmark.Flow): String = doc.page(doc.locate(mark))
        .textContent().blocks.flatMap { it.lines }.joinToString("") { it.text }.trimStart()

    @Test fun cursor_starts_a_real_page_without_losing_prefix_or_suffix() {
        val doc = anchored(bytes, anchor)
        try {
            assertFalse(doc.isChapterReady(0))
            assertFalse(doc.isChapterReady(1))
            val location = doc.locate(anchor)
            assertTrue(location.page > 0, "The prefix belongs to real preceding pages")
            assertEquals(anchor, doc.bookmarkOf(location))
            assertTrue(firstText(doc, anchor).startsWith("ReaderCursorHere"))
            assertEquals(compact(text), compact(allText(doc)), "Every source character appears once in forward/backward adjacency")
            assertFalse(doc.isChapterReady(1), "Resolving the cursor must not lay out another chapter")
            for (p in 0 until doc.pageCountIn(0)) {
                val here = KiteLocation(0, p)
                assertEquals(here, doc.locate(doc.bookmarkOf(here)))
            }
        } finally { doc.close() }
    }

    @Test fun repeated_width_and_font_changes_keep_the_same_first_text_and_range() {
        val base = EpubDocument.open(bytes, settings)
        val expectedRange = base.textRangeOf(anchor, KiteBookmark.Flow(0, anchor.charOffset + 15))!!
        try {
            for ((geometry, font) in listOf(240.0 to 250.0 to 14.0, 540.0 to 190.0 to 14.0, 240.0 to 250.0 to 18.0, 240.0 to 250.0 to 14.0)) {
                val doc = base.withSettings(settings.copy(pageWidth = geometry.first, pageHeight = geometry.second, fontSize = font), anchor)
                try {
                    assertEquals(anchor, doc.bookmarkOf(doc.locate(anchor)))
                    assertTrue(firstText(doc, anchor).startsWith("ReaderCursorHere"))
                    assertEquals(compact(text), compact(allText(doc)))
                    val located = doc.locate(expectedRange)!!
                    assertFalse(located.repaired, "Range identity must survive reader pagination")
                    assertEquals(compact(expectedRange.text), compact(located.hits.joinToString("") { it.text }))
                } finally { doc.close() }
            }
        } finally { base.close() }
    }

    @Test fun a_mid_word_cursor_after_non_bmp_text_moves_to_the_word_start() {
        val own = "before 😀 abcdEFGH after " + suffix
        val at = codePointCount("before 😀 abcd")
        val mark = KiteBookmark.Flow(0, at)
        val doc = anchored(EpubFixtures.epub("<p>$own</p>"), mark)
        try {
            assertEquals(KiteBookmark.Flow(0, codePointCount("before 😀 ")), doc.bookmarkOf(doc.locate(mark)))
            assertTrue(firstText(doc, mark).startsWith("abcdEFGH"))
            assertEquals(compact(own), compact(allText(doc)))
        } finally { doc.close() }
    }

    @Test fun collapsed_space_cursor_and_paragraph_boundary_keep_source_identity() {
        val boundary = codePointCount(prefix.trimEnd())
        val mark = KiteBookmark.Flow(0, boundary)
        val doc = anchored(bytes, mark)
        try {
            assertEquals(mark, doc.bookmarkOf(doc.locate(mark)))
            assertTrue(firstText(doc, mark).startsWith("ReaderCursorHere"))
            assertEquals(compact(text), compact(allText(doc)))
        } finally { doc.close() }
        val paragraphs = EpubFixtures.epub("<p>${prefix.trimEnd()}</p><p>$target$suffix</p>")
        val next = anchored(paragraphs, mark)
        try {
            assertEquals(mark, next.bookmarkOf(next.locate(mark)))
            assertTrue(firstText(next, mark).startsWith("ReaderCursorHere"))
        } finally { next.close() }
    }

    @Test fun default_and_out_of_range_settings_keep_original_pagination() {
        val base = EpubDocument.open(bytes, settings)
        val off = base.withSettings(settings, KiteBookmark.Flow(0, Int.MAX_VALUE))
        try {
            assertEquals(base.pageCountIn(0), off.pageCountIn(0))
            assertEquals(allText(base), allText(off))
            assertEquals(compact(text), compact(allText(base)))
        } finally { off.close(); base.close() }
    }

    @Test fun sibling_documents_do_not_share_reader_boundaries() {
        val base = EpubDocument.open(bytes, settings)
        val secondAnchor = KiteBookmark.Flow(0, anchor.charOffset + codePointCount(target))
        val first = base.withSettings(settings, anchor)
        val second = base.withSettings(settings.copy(pageWidth = 540.0), secondAnchor)
        try {
            val normalPages = base.pageCountIn(0)
            val normalText = allText(base)
            assertEquals(anchor, first.bookmarkOf(first.locate(anchor)))
            assertTrue(firstText(first, anchor).startsWith("ReaderCursorHere"))
            assertEquals(secondAnchor, second.bookmarkOf(second.locate(secondAnchor)))
            assertTrue(firstText(second, secondAnchor).startsWith("suffix000"))
            assertEquals(anchor, first.bookmarkOf(first.locate(anchor)), "Laying out a sibling must not move this boundary")
            assertEquals(normalPages, base.pageCountIn(0))
            assertEquals(normalText, allText(base), "The shared parsed DOM must remain unchanged")
            assertEquals(compact(text), compact(allText(first)))
            assertEquals(compact(text), compact(allText(second)))
        } finally { second.close(); first.close(); base.close() }
    }

    @Test fun unsupported_layout_targets_keep_their_normal_pages() {
        val bodies = listOf(
            "<style>html{writing-mode:vertical-rl}</style><p>$text</p>",
            "<table><tr><td><p>$text</p></td></tr></table>",
            "<div style=\"float:left;width:180pt\"><p>$text</p></div>",
            "<div style=\"column-count:2\"><p>$text</p></div>",
            "<p><span style=\"display:inline-block\">$text</span></p>",
        )
        for ((index, body) in bodies.withIndex()) {
            val base = EpubDocument.open(EpubFixtures.epub(body), settings)
            val anchored = base.withSettings(settings, anchor)
            try {
                assertEquals(base.pageCountIn(0), anchored.pageCountIn(0), "Fallback case $index")
                assertEquals(allText(base), allText(anchored), "Fallback text case $index")
                for (page in 0 until base.pageCountIn(0)) {
                    val location = KiteLocation(0, page)
                    assertEquals(base.bookmarkOf(location), anchored.bookmarkOf(location), "Fallback source case $index page $page")
                }
            } finally { anchored.close(); base.close() }
        }
        val scrolled = EpubDocument.open(bytes, settings.copy(scrolled = true))
        val anchoredScroll = scrolled.withSettings(settings.copy(scrolled = true), anchor)
        val fragment = scrolled.withSettings(settings, anchor.copy(fragment = "target"))
        val normal = scrolled.withSettings(settings)
        try {
            assertEquals(scrolled.pageCountIn(0), anchoredScroll.pageCountIn(0))
            assertEquals(allText(scrolled), allText(anchoredScroll))
            assertEquals(normal.pageCountIn(0), fragment.pageCountIn(0))
            assertEquals(allText(normal), allText(fragment))
        } finally { normal.close(); fragment.close(); anchoredScroll.close(); scrolled.close() }
    }

    @Test fun the_line_before_a_reader_boundary_is_not_justified() {
        val before = "Two words "
        val markup = "<p style=\"margin:0;text-align:justify\">$before$target$suffix</p>"
        val mark = KiteBookmark.Flow(0, codePointCount(before))
        val doc = anchored(EpubFixtures.epub(markup), mark)
        val reference = EpubDocument.open(EpubFixtures.epub("<p style=\"margin:0;text-align:justify\">Two words</p>"), settings)
        fun paintedEnd(line: PositionedLine) = line.runs.filter { !it.isAnnotation }.maxOf { run ->
            run.x + run.glyphs.sumOf { it.advanceWidth } * run.fontSize / run.unitsPerEm
        }
        try {
            val location = doc.locate(mark)
            assertTrue(location.page > 0)
            val last = doc.render(0, location.page - 1).lines.last()
            val expected = reference.render(0, 0).lines.single()
            assertEquals(paintedEnd(expected), paintedEnd(last), 0.01,
                "A reader boundary must leave the preceding two-word line as ragged as a paragraph ending")
            assertTrue(paintedEnd(last) < settings.pageWidth - settings.margin - 20.0,
                "The fixture must leave visible room rather than accidentally fill the line")
        } finally { reference.close(); doc.close() }
    }

    @Test fun invisible_prefixes_do_not_shorten_the_source_or_repair_later_ranges() {
        for (invisible in listOf("\u200B", "\u00AD")) {
            val first = invisible + "Visible opening words remain in the source. "
            val later = "Later range remains exact."
            val base = EpubDocument.open(EpubFixtures.epub("<p>$first</p><p>$later</p>"), settings)
            val mark = KiteBookmark.Flow(0, 1)
            val rangeStart = KiteBookmark.Flow(0, codePointCount(first))
            val saved = base.textRangeOf(rangeStart, KiteBookmark.Flow(0, rangeStart.charOffset + codePointCount(later)))!!
            val restored = base.withSettings(settings, mark)
            fun sourceLength(doc: EpubDocument) = (0 until doc.pageCountIn(0)).sumOf { page ->
                doc.render(0, page).lines.sumOf { it.sourceLength }
            }
            try {
                assertEquals(sourceLength(base), sourceLength(restored), "Invisible prefix must retain its source position")
                val located = restored.locate(saved)!!
                assertFalse(located.repaired, "A range after a leading invisible character must retain its exact offsets")
                assertEquals(saved.text, located.hits.joinToString("") { it.text })
                assertTrue(firstText(restored, mark).startsWith("Visible"))
            } finally { restored.close(); base.close() }
        }
    }
    @Test fun a_hyphenated_bookmark_keeps_a_whole_word_with_or_without_width_or_font_changes() {
        val original = settings.copy(pageWidth = 120.0, pageHeight = 75.0, margin = 10.0, hyphenate = true)
        val words = "hyphenation representation extraordinary typography ".repeat(30)
        val book = EpubDocument.open(EpubFixtures.epub("<p style=\"margin:0;hyphens:auto\">$words</p>", language = "en"), original)
        try {
            val page = (1 until book.pageCountIn(0)).first { p ->
                book.render(0, p - 1).lines.last().end == KiteLineEnd.HYPHEN
            }
            val mark = book.bookmarkOf(KiteLocation(0, page))
            val wordStart = words.lastIndexOf(' ', mark.charOffset - 1) + 1
            val expected = words.substring(wordStart).substringBefore(' ')
            assertTrue(wordStart < mark.charOffset)
            for (geometry in listOf(120.0, 150.0, 180.0, 240.0).map { original.copy(pageWidth = it) } + original.copy(fontSize = 12.0)) {
                val reflowed = book.withSettings(geometry, mark)
                try {
                    val at = reflowed.locate(mark)
                    assertEquals(KiteBookmark.Flow(0, wordStart), reflowed.bookmarkOf(at), "$geometry")
                    assertTrue(firstText(reflowed, mark).startsWith(expected.take(4)), "The page must start at the word even if it wraps again: \$geometry")
                } finally { reflowed.close() }
            }
        } finally { book.close() }
    }

    @Test fun a_cursor_before_a_combining_accent_keeps_the_grapheme_intact() {
        val opening = "Before cafe\u0301 after. "
        val mark = KiteBookmark.Flow(0, codePointCount("Before cafe"))
        val book = EpubDocument.open(EpubFixtures.epub("<p>Before cafe<span style=\"color:red\">\u0301</span> after. $suffix</p>"), settings)
        val reflowed = book.withSettings(settings.copy(pageWidth = 180.0), mark)
        try {
            assertEquals(KiteBookmark.Flow(0, codePointCount("Before ")), reflowed.bookmarkOf(reflowed.locate(mark)))
            assertTrue(firstText(reflowed, mark).startsWith("cafe\u0301"))
            assertEquals(compact(opening + suffix), compact(allText(reflowed)))
        } finally { reflowed.close(); book.close() }
    }
    @Test fun a_cursor_in_a_word_spanning_many_pages_resolves_to_its_start() {
        val before = "Before this word "
        val word = "representation".repeat(16)
        val mark = KiteBookmark.Flow(0, codePointCount(before + word.take(120)))
        val narrow = settings.copy(pageWidth = 90.0, pageHeight = 55.0)
        val base = EpubDocument.open(EpubFixtures.epub("<p style=\"overflow-wrap:anywhere\">$before$word</p>"), narrow)
        val reflowed = base.withSettings(narrow, mark)
        try {
            val at = reflowed.locate(mark)
            assertTrue(at.page > 0)
            assertEquals(KiteBookmark.Flow(0, codePointCount(before)), reflowed.bookmarkOf(at))
            assertTrue(firstText(reflowed, mark).startsWith("rep"))
            assertEquals(compact(before + word), compact(allText(reflowed)))
        } finally { reflowed.close(); base.close() }
    }
}
