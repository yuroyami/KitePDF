package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteBookmark
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Runtime re-flow: changing reader settings (font size, margin, page size) via
 * [EpubDocument.withSettings] re-lays-out from the cached parse instead of
 * re-opening the book.
 */
class ReflowTest {

    private val longBook = EpubFixtures.epub("<p>" + "word ".repeat(400) + "</p>", uniqueId = "urn:x:reflow")

    @Test
    fun larger_font_paginates_into_more_pages() {
        val small = EpubDocument.open(longBook, fontSize = 10.0)
        assertNotNull(small)
        val large = small.withFontSize(24.0)
        assertTrue(
            large.pageCount > small.pageCount,
            "bigger font should need more pages (small=${small.pageCount}, large=${large.pageCount})",
        )
    }

    @Test
    fun narrower_page_wraps_into_at_least_as_many_pages() {
        val wide = EpubDocument.open(longBook, pageWidth = 600.0, pageHeight = 800.0)
        assertNotNull(wide)
        val narrow = wide.withPageSize(220.0, 800.0)
        assertTrue(narrow.pageCount >= wide.pageCount, "narrower column wraps more (wide=${wide.pageCount}, narrow=${narrow.pageCount})")
    }

    @Test
    fun withSettings_reuses_the_parse_and_keeps_metadata() {
        val doc = EpubDocument.open(longBook)
        assertNotNull(doc)
        val reflowed = doc.withMargin(8.0)
        // Same ParsedEpub backs both, so metadata is the very same instance.
        assertSame(doc.epubMetadata, reflowed.epubMetadata, "re-flow must reuse the parse, not re-parse")
        assertSame(doc.tableOfContents, reflowed.tableOfContents)
        assertEquals(8.0, reflowed.settings.margin)
        assertEquals(doc.settings.fontSize, reflowed.settings.fontSize, "only margin changed")
    }

    @Test
    fun convenience_reflow_clears_old_page_start_but_explicit_settings_keep_it() {
        val cursor = KiteBookmark.Flow(chapter = 0, charOffset = 20)
        val doc = EpubDocument.open(longBook, EpubSettings(pageStart = cursor))
        assertNotNull(doc)

        val larger = doc.withFontSize(24.0)
        val narrower = doc.withPageSize(220.0, 800.0)
        val inset = doc.withMargin(8.0)
        assertEquals(null, larger.settings.pageStart)
        assertEquals(null, narrower.settings.pageStart)
        assertEquals(null, inset.settings.pageStart)
        assertEquals(24.0, larger.settings.fontSize)
        assertEquals(220.0, narrower.settings.pageWidth)
        assertEquals(8.0, inset.settings.margin)
        assertEquals(cursor, doc.settings.pageStart, "helpers must not mutate the source settings")

        val explicit = doc.withSettings(doc.settings.copy(fontSize = 24.0))
        assertEquals(cursor, explicit.settings.pageStart, "explicit settings retain the requested cursor")
        val nextCursor = KiteBookmark.Flow(chapter = 0, charOffset = 80)
        val moved = doc.withSettings(doc.settings.copy(pageStart = nextCursor))
        assertEquals(nextCursor, moved.settings.pageStart)
    }

}
