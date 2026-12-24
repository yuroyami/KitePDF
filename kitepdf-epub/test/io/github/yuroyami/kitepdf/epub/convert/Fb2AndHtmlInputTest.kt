package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.epub.EpubDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** FictionBook 2 files with several bodies (#1186); FictionBook 2 files with odd beginnings (#1187); HTML files that declare an encoding (#1199). */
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
}
