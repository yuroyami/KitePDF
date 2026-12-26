package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFixtures
import io.github.yuroyami.kitepdf.epub.EpubPage
import io.github.yuroyami.kitepdf.epub.nestedFb2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * FictionBook 2 files with several bodies (#1186) and odd beginnings (#1187), HTML files that declare an
 * encoding (#1199) or name other files (#1200), and long text files without a blank line (#1230).
 */
class Fb2AndHtmlInputTest {

    private fun textOf(book: EpubDocument): String =
        book.pages.joinToString(" ") { it.textContent().plainText }.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    private fun utf16(s: String, mark: Boolean = true): ByteArray {
        val text = if (mark) "\uFEFF$s" else s
        return ByteArray(text.length * 2) { i -> (text[i / 2].code ushr (if (i % 2 == 0) 0 else 8)).toByte() }
    }

    // ---- #1186 ----

    private fun fb2(bodies: String) =
        """<?xml version="1.0" encoding="UTF-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">$bodies</FictionBook>""".encodeToByteArray()

    @Test
    fun a_deeply_nested_book_opens_and_keeps_its_text() {
        for ((name, book) in nestedFb2()) {
            assertTrue(EpubDocument.openFb2(book).pages.any { "deep words" in it.textContent().plainText }, name)
        }
    }

    @Test
    fun elements_past_the_depth_limit_keep_their_order() {
        val inner = "<p id=\"one\">one <emphasis>two</emphasis> three</p><p>four</p>"
        val book = EpubDocument.openFb2(fb2("<body>" + "<section>".repeat(40) + inner + "</section>".repeat(40) + "</body>"))
        val words = book.pages.joinToString(" ") { it.textContent().plainText }.split(Regex("\\s+")).filter { it.isNotEmpty() }
        assertEquals(listOf("one", "two", "three", "four"), words)
    }

    @Test
    fun every_body_is_in_the_book() {
        val book = EpubDocument.openFb2(
            fb2(
                """<body><section><title><p>One</p></title><p>Main<a l:href="#n1" type="note">1</a> text<a l:href="#c1" type="note">2</a>.</p></section></body>""" +
                    """<body name="notes"><title><p>Footnotes</p></title><section id="n1"><p>A note.</p></section></body>""" +
                    """<body name="comments"><section id="c1"><p>A comment.</p></section></body>""" +
                    """<body><title><p>Part Two</p></title><section><title><p>More</p></title><p>Second body.</p></section></body>""",
            ),
        )
        val text = textOf(book)
        val at = listOf("Main", "A note.", "A comment.", "Part Two", "Second body.").map { text.indexOf(it) }
        assertTrue(at.all { it >= 0 } && at == at.sorted(), "$at $text")
        assertEquals(listOf("One", "Footnotes", "Comments", "Part Two"), book.outline.map { it.title })
        assertEquals(listOf("More"), book.outline.last().children.map { it.title })
        val notes = book.pages.flatMap { it.links }.map { book.linkTarget(it.href)?.text?.trim() }
        assertEquals(listOf("A note.", "A comment."), notes)
    }

    @Test
    fun a_second_body_with_another_name() {
        val book = EpubDocument.openFb2(fb2("""<body><section><p>First body.</p></section></body><body name="footnotes"><section id="c1"><p>Second body.</p></section></body>"""))
        assertEquals("First body. Second body.", textOf(book))
    }

    // ---- #1187 ----

    @Test
    fun an_fb2_file_is_known_by_its_root_element() {
        val book = """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><body><section><p>a b</p></section></body></FictionBook>"""
        val prefixed = """<fb:FictionBook xmlns:fb="http://www.gribuser.ru/xml/fictionbook/2.0"><fb:body><fb:section><fb:p>a b</fb:p></fb:section></fb:body></fb:FictionBook>"""
        val files = mapOf(
            "utf-16" to utf16("""<?xml version="1.0" encoding="utf-16"?>$book"""),
            "utf-16 without a mark" to utf16("""<?xml version="1.0" encoding="utf-16"?>$book""", mark = false),
            "a long comment" to """<?xml version="1.0"?><!-- ${"licence > text ".repeat(9000)} -->$book""".encodeToByteArray(),
            "a document type" to """<?xml version="1.0"?><!DOCTYPE FictionBook [ <!ENTITY nbsp "&#160;"> <!-- a > b --> ] >$book""".encodeToByteArray(),
            "a prefix" to """<?xml version="1.0"?>$prefixed""".encodeToByteArray(),
        )
        for ((name, bytes) in files) {
            assertTrue(EpubDocument.isFb2(bytes), name)
            assertEquals("a b", textOf(EpubDocument.openFb2(bytes)), name)
        }
        for (other in listOf("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>&lt;p> and <![CDATA[<FictionBook>]]></p></body></html>""", "a text on <FictionBook >", "<!-- <FictionBook>", "", "<")) {
            assertFalse(EpubDocument.isFb2(other.encodeToByteArray()), other)
        }
    }

    // ---- #1199 ----

    @Test
    fun an_html_file_reads_in_the_encoding_it_declares() {
        fun latin1(s: String) = ByteArray(s.length) { s[it].code.toByte() }
        val body = "<body><p>café déjà</p></body></html>"
        val files = listOf(
            latin1("<!DOCTYPE html><html><head><meta charset='iso-8859-1'><title>t</title></head>$body"),
            latin1("<?xml version='1.0' encoding='ISO-8859-1'?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head>$body"),
            latin1("<!DOCTYPE html><html><head><title>t</title></head>$body"),
            "<!DOCTYPE html><html><head><meta charset='utf-8'><title>t</title></head>$body".encodeToByteArray(),
            utf16("<!DOCTYPE html><html><head><meta charset=\"utf-16\"><title>t</title></head>$body"),
        )
        for ((i, bytes) in files.withIndex()) assertEquals("café déjà", textOf(EpubDocument.openHtml(bytes)), "file $i")
        // "Привет мир" in windows-1251.
        val russian = latin1("<!DOCTYPE html><html><head><meta charset=windows-1251></head><body><p>\u00CF\u00F0\u00E8\u00E2\u00E5\u00F2 \u00EC\u00E8\u00F0</p></body></html>")
        assertEquals("Привет мир", textOf(EpubDocument.openHtml(russian)))
    }

    // ---- #1200 ----

    /** The addresses that [html] asks for, in order, and the book made of them. */
    private fun fetched(html: String, files: Map<String, ByteArray> = emptyMap()): Pair<List<String>, EpubDocument> {
        val asked = ArrayList<String>()
        val book = EpubDocument.openHtml(html.encodeToByteArray()) { url -> asked += url; files[url] ?: EpubFixtures.bmp2x1() }
        return asked to book
    }

    private fun page(body: String, head: String = "") = "<!DOCTYPE html><html><head>$head</head><body>$body</body></html>"

    private fun calls(book: EpubDocument) = book.pages.flatMap { page -> RecordingCanvas().also { page.renderTo(it) }.calls }

    @Test
    fun a_picture_shows_whatever_its_address_looks_like() {
        val rows = mapOf(
            """<img src="my pic.bmp">""" to "my pic.bmp",
            """<img src="my%20pic.bmp">""" to "my%20pic.bmp",
            """<img src="./up.bmp">""" to "./up.bmp",
            """<img src="../up.bmp">""" to "../up.bmp",
            """<img src=unq.bmp>""" to "unq.bmp",
            """<img src="q.bmp?a=1&amp;b=2">""" to "q.bmp?a=1&b=2",
            """<img src="100%25.bmp">""" to "100%25.bmp",
            """<img src="a.bmp" srcset="b.bmp 2x">""" to "a.bmp",
            """<img srcset="a.bmp 1x, b.bmp 2x">""" to "a.bmp",
        )
        for ((markup, address) in rows) {
            val (asked, book) = fetched(page("<p>x</p>$markup"))
            assertEquals(listOf(address), asked, markup)
            assertEquals(1, calls(book).filterIsInstance<RecordingCanvas.Call.Image>().size, markup)
        }
    }

    @Test
    fun the_targets_of_links_are_not_fetched() {
        val links = (1..100).joinToString("") { """<a href="page$it.html">$it</a> """ } + """<a href="film.mp4">film</a>"""
        assertEquals(emptyList(), fetched(page(links, """<link rel="next" href="page2.html"><link rel="alternate" href="feed.xml">""")).first)
    }

    @Test
    fun the_files_of_a_style_sheet() {
        val css = """@import "more.css"; p{font-family:X} body{background:url('../pics/back%20ground.bmp') no-repeat} @font-face{font-family:X;src:url(square.ttf)}"""
        val (asked, book) = fetched(
            page("<p>AAA</p>", """<link rel="stylesheet" href="my%20css/main.css">"""),
            mapOf(
                "my%20css/main.css" to css.encodeToByteArray(), "my%20css/more.css" to "p{font-size:40px}".encodeToByteArray(),
                "my%20css/square.ttf" to EpubFixtures.squareTtf(),
            ),
        )
        assertEquals(setOf("my%20css/main.css", "my%20css/more.css", "my%20css/../pics/back%20ground.bmp", "my%20css/square.ttf"), asked.toSet())
        assertEquals(4, asked.size)
        val text = calls(book).filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        assertTrue(text.hasOutlines, "the font of the sheet")
        assertEquals(30.0, text.fontSize, 0.01)
        assertTrue(calls(book).any { it is RecordingCanvas.Call.Image }, "the background of the sheet")
    }

    // ---- #1230 ----

    private val words = "Every line of this file is one paragraph, and no line is blank between them."

    @Test
    fun a_text_file_without_blank_lines_is_cut_at_line_ends() {
        val lines = 2_000_000 / (words.length + 1)
        val bytes = List(lines) { words }.joinToString("\n").encodeToByteArray()
        val book = EpubDocument.openText(bytes)
        assertTrue(book.chapterCount in 20..25, "${book.chapterCount} chapters")
        assertTrue(EpubDocument.openText(bytes.copyOf(bytes.size / 2)).chapterCount in 10..13)
        // The first page lays out its own chapter alone.
        assertTrue(textOf(book.page(KiteLocation(0, 0))).startsWith(words))
        for (chapter in listOf(0, 1)) {
            val text = (0 until book.pageCountIn(chapter)).joinToString(" ") { textOf(book.page(KiteLocation(chapter, it))) }
            assertTrue(text.startsWith(words) && text.endsWith(words), "chapter $chapter")
        }
    }

    @Test
    fun one_long_line_is_cut_at_spaces() {
        val bytes = List(2_000_000 / (words.length + 1)) { words }.joinToString(" ").encodeToByteArray()
        assertTrue(EpubDocument.openText(bytes).chapterCount in 20..25)
        assertEquals(3, EpubDocument.openText(ByteArray(250_000) { 'x'.code.toByte() }).chapterCount)
    }

    @Test
    fun joined_lines_lose_no_word_and_no_space() {
        val text = (0 until 20_000).joinToString("\n") { "word$it and" }
        val zip = ZipReader(TextBook.convert(text.encodeToByteArray(), "t", joinLines = true))
        val chapters = zip.names.filter { it.startsWith("OEBPS/text") }
        assertTrue(chapters.size > 1)
        val joined = chapters.joinToString("") { zip.readText(it)!!.substringAfter("<p>").substringBefore("</p>") }
        assertEquals(text.replace('\n', ' '), joined)
    }

    @Test
    fun a_page_may_name_a_file_as_the_package_names_its_own() {
        val (asked, book) = fetched(page("<p>a b</p><img src=\"nav.xhtml\"/><img src=\"content.opf\"/>"))
        assertEquals(listOf("nav.xhtml", "content.opf"), asked)
        assertEquals("a b", textOf(book).substringBefore(" \uFFFC"))
        assertEquals(1, book.chapterCount)
    }

    private fun textOf(page: EpubPage): String = page.textContent().plainText.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
}
