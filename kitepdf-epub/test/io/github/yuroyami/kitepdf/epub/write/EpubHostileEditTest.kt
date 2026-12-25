package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Damaged and hostile books, and markup that a converter or a caller gets wrong, in the EPUB writer (#1412). */
class EpubHostileEditTest {

    private fun ByteArray.entry(name: String): String = ZipReader(this).read(name)!!.decodeToString()
    private fun EpubEditor.chapter(index: Int): String = save().entry(chapterPath(index))

    private fun html(markup: String) = EpubDocument.openHtml(markup.encodeToByteArray())

    private fun fb2(info: String, body: String = "<p>x</p>") =
        """<?xml version="1.0" encoding="UTF-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><book-title>T</book-title><lang>en</lang></title-info>
<publish-info>$info</publish-info></description><body><section>$body</section></body></FictionBook>""".encodeToByteArray()

    @Test
    fun a_converted_book_with_a_wrong_uuid_opens_and_saves() {
        for ((written, repaired) in listOf(
            "urn:uuid:12345" to "12345",
            "URN:UUID:{00112233-4455-6677-8899-AABBCCDDEEFF}" to "urn:uuid:00112233-4455-6677-8899-AABBCCDDEEFF",
        )) {
            val book = EpubDocument.openFb2(fb2("<isbn>$written</isbn>"))
            assertEquals(listOf(written), book.epubMetadata.identifiers.map { it.value })
            assertEquals(listOf(repaired), EpubDocument.open(book.edit().save()).epubMetadata.identifiers.map { it.value })
        }
    }

    @Test
    fun metadata_that_refines_itself_in_a_circle_can_go() {
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="u"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="u">x</dc:identifier><dc:title>T</dc:title><dc:language>en</dc:language>
<dc:creator id="c" refines="#r">Ada</dc:creator><meta id="r" refines="#c" property="file-as">Writer</meta></metadata>
<manifest><item id="n" href="n.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine><itemref idref="n"/></spine></package>"""
        val book = EpubFixtures.storedZip(
            listOf(
                "mimetype" to "application/epub+zip".encodeToByteArray(),
                "META-INF/container.xml" to PackageSkeleton.container("content.opf").encodeToByteArray(),
                "content.opf" to opf.encodeToByteArray(),
                "n.xhtml" to PackageSkeleton.nav("T", null, listOf(NavNode("A", "n.xhtml", emptyList()))).encodeToByteArray(),
            ),
        )
        val now = EpubDocument.open(book).edit().also { it.metadata { creators = emptyList() } }.save().entry("content.opf")
        assertFalse("Ada" in now || "Writer" in now, now)
    }

    @Test
    fun a_converted_book_keeps_no_link_that_runs_code() {
        val markup = """<html><body><p><a href="java&#10;script:alert(1)">a</a><a href="&#1; JavaScript:alert(2)">b</a><a href="https://example.com/">c</a></p>
<svg viewBox="0 0 9 9"><a xlink:href="javascript:alert(3)"><text>d</text></a><a href="java&#9;script:alert(4)"><text>e</text></a>
<a id="t" href="#x"><set attributeName="href" to="javascript:alert(5)"/><text>f</text></a><rect id="x" width="1" height="1"/></svg>
<math><mi href="vbscript:alert(6)">x</mi></math></body></html>"""
        val now = html(markup).edit().chapter(0)
        assertFalse("script:" in now.lowercase(), now)
        assertTrue("https://example.com/" in now && "href=\"#x\"" in now, now)
    }

    @Test
    fun very_many_comments_before_the_root_do_not_overflow_the_stack() {
        val editor = WriteFixtures.builder().chapter("One", "<p>a</p>").build().let { EpubDocument.open(it).edit() }
        editor.replaceChapter(0, "<?xml version=\"1.0\"?><!DOCTYPE html [<!ENTITY a \"]>\">]>" + "<!-- x -->\n".repeat(20_000) + "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Whole</title></head><body><p>b</p></body></html>")
        assertTrue("<title>Whole</title>" in editor.chapter(0))
        editor.replaceChapter(0, "<!-- x -->\n".repeat(20_000) + WriteFixtures.SVG)
        assertTrue(editor.chapterPath(0).endsWith(".svg"))
    }

    @Test
    fun very_many_empty_lines_and_a_long_language_do_not_overflow_the_stack() {
        assertEquals(2, BookChanges(EpubBook.empty("EPUB/package.opf")).paragraphs("a" + "\n \t".repeat(50_000) + "\n\nb").split("\n").size)
        assertTrue(PackageMetadata.isLanguageTag("en" + "-x".repeat(50_000)))
        for (tag in listOf("en", "zh-Hant-TW", "zh-yue-HK", "i-klingon", "x-mine", "de-1996", "abcd")) assertTrue(PackageMetadata.isLanguageTag(tag), tag)
        for (tag in listOf("", "e", "en-", "en--US", "en-abcdefghi", "english word", "12", "toolongname")) assertFalse(PackageMetadata.isLanguageTag(tag), tag)
    }

    @Test
    fun a_less_than_sign_in_a_chapter_is_text() {
        val editor = WriteFixtures.builder().chapter("One", "<p>a</p>").build().let { EpubDocument.open(it).edit() }
        for ((given, kept) in listOf(
            "<p>if x<5 and y>3 then</p>" to "<p>if x&lt;5 and y&gt;3 then</p>",
            "<p>I <3 you<br>and more</p>" to "<p>I &lt;3 you<br/>and more</p>",
            "<p>a < b and c > d</p>" to "<p>a &lt; b and c &gt; d</p>",
        )) {
            editor.replaceChapter(0, given)
            val now = editor.chapter(0)
            assertTrue(kept in now || kept.replace("&gt;", ">") in now, now)
            val shown = html("<html><body>$given</body></html>").edit().chapter(0)
            assertTrue(kept in shown || kept.replace("&gt;", ">") in shown, shown)
        }
    }

    @Test
    fun wrapping_very_many_loose_parts_takes_time_in_proportion() {
        val start = TimeSource.Monotonic.markNow()
        val loose = html("<html><body><ul>" + "x<li>y</li>".repeat(80_000) + "</ul></body></html>").edit()
        assertTrue("<li style=\"list-style-type: none\">x</li><li>y</li>" in loose.chapter(0))
        val nested = html("<html><body>" + "<ul><li>".repeat(80_000) + "x</body></html>").edit()
        assertTrue("x" in nested.chapter(0))
        assertTrue(start.elapsedNow().inWholeSeconds < 90, "took ${start.elapsedNow()}")
    }

    @Test
    fun moving_very_many_parts_one_by_one_takes_time_in_proportion() {
        val start = TimeSource.Monotonic.markNow()
        for (markup in listOf("<li>a</li><p>b</p>", "<style>a { color: red }</style><p>x</p>", "<a id=\"x \">x</a>")) html("<html><body><div>" + markup.repeat(60_000) + "</div></body></html>").edit()
        assertTrue(start.elapsedNow().inWholeSeconds < 90, "took ${start.elapsedNow()}")
    }
}
