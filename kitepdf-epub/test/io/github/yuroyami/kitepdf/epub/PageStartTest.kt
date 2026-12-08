package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Reader-selected fragmentation keeps the source intact and the first visible text at the cursor. */
class PageStartTest {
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
    private fun compact(s: String) = s.replace(Regex("\\s+"), "")
    private fun allText(doc: EpubDocument): String = (0 until doc.pageCountIn(0)).joinToString("") { p ->
        doc.page(KiteLocation(0, p)).textContent().blocks.flatMap { it.lines }.joinToString("") { it.text }
    }
    private fun firstText(doc: EpubDocument, mark: KiteBookmark.Flow): String = doc.page(doc.locate(mark))
        .textContent().blocks.flatMap { it.lines }.joinToString("") { it.text }.trimStart()

    @Test fun cursor_starts_a_real_page_without_losing_prefix_or_suffix() {
        val doc = EpubDocument.open(bytes, settings.copy(pageStart = anchor))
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
                val doc = base.withSettings(settings.copy(pageWidth = geometry.first, pageHeight = geometry.second, fontSize = font, pageStart = anchor))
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

    @Test fun a_mid_word_and_non_bmp_cursor_does_not_split_utf16_or_change_offsets() {
        val own = "before 😀 abcdEFGH after " + suffix
        val at = codePointCount("before 😀 abcd")
        val mark = KiteBookmark.Flow(0, at)
        val doc = EpubDocument.open(EpubFixtures.epub("<p>$own</p>"), settings.copy(pageStart = mark))
        try {
            assertEquals(mark, doc.bookmarkOf(doc.locate(mark)))
            assertTrue(firstText(doc, mark).startsWith("EFGH"))
            assertEquals(compact(own), compact(allText(doc)))
        } finally { doc.close() }
    }

    @Test fun collapsed_space_cursor_and_paragraph_boundary_keep_source_identity() {
        val boundary = codePointCount(prefix.trimEnd())
        val mark = KiteBookmark.Flow(0, boundary)
        val doc = EpubDocument.open(bytes, settings.copy(pageStart = mark))
        try {
            assertEquals(mark, doc.bookmarkOf(doc.locate(mark)))
            assertTrue(firstText(doc, mark).startsWith("ReaderCursorHere"))
            assertEquals(compact(text), compact(allText(doc)))
        } finally { doc.close() }
        val paragraphs = EpubFixtures.epub("<p>${prefix.trimEnd()}</p><p>$target$suffix</p>")
        val next = EpubDocument.open(paragraphs, settings.copy(pageStart = mark))
        try {
            assertEquals(mark, next.bookmarkOf(next.locate(mark)))
            assertTrue(firstText(next, mark).startsWith("ReaderCursorHere"))
        } finally { next.close() }
    }

    @Test fun default_and_out_of_range_settings_keep_original_pagination() {
        val base = EpubDocument.open(bytes, settings)
        val off = base.withSettings(settings.copy(pageStart = KiteBookmark.Flow(0, Int.MAX_VALUE)))
        try {
            assertEquals(base.pageCountIn(0), off.pageCountIn(0))
            assertEquals(allText(base), allText(off))
            assertEquals(compact(text), compact(allText(base)))
        } finally { off.close(); base.close() }
    }

    @Test fun sibling_documents_do_not_share_reader_boundaries() {
        val base = EpubDocument.open(bytes, settings)
        val secondAnchor = KiteBookmark.Flow(0, anchor.charOffset + codePointCount(target))
        val first = base.withSettings(settings.copy(pageStart = anchor))
        val second = base.withSettings(settings.copy(pageWidth = 540.0, pageStart = secondAnchor))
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
            val anchored = base.withSettings(settings.copy(pageStart = anchor))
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
        val anchoredScroll = scrolled.withSettings(settings.copy(scrolled = true, pageStart = anchor))
        val fragment = scrolled.withSettings(settings.copy(pageStart = anchor.copy(fragment = "target")))
        val normal = scrolled.withSettings(settings)
        try {
            assertEquals(scrolled.pageCountIn(0), anchoredScroll.pageCountIn(0))
            assertEquals(allText(scrolled), allText(anchoredScroll))
            assertEquals(normal.pageCountIn(0), fragment.pageCountIn(0))
            assertEquals(allText(normal), allText(fragment))
        } finally { normal.close(); fragment.close(); anchoredScroll.close(); scrolled.close() }
    }
}
