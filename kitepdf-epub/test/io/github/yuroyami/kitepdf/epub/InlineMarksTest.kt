package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The places of the ids inside a text, for a book that puts one on every sentence (#1219). */
class InlineMarksTest {

    /** A list that counts how often one of its elements is read. */
    private class Counting<T>(private val of: List<T>) : AbstractList<T>() {
        var reads = 0
        override val size: Int get() = of.size
        override fun get(index: Int): T { reads++; return of[index] }
    }

    @Test
    fun marking_every_run_of_a_long_text_reads_each_run_once() {
        val texts = ArrayList<InlineRun>()
        val runs = Counting(texts)
        val marks = InlineMarks()
        repeat(COUNT) { marks.add("s$it", runs, waiting = 0); texts.add(InlineRun("ab\uD83D\uDE00", fontSizePt = 12.0)) }
        assertEquals((0 until COUNT).map { "s$it" to it * 3 }, marks.take(runs, beforeBlock = true))
        assertTrue(runs.reads <= COUNT, "${runs.reads} reads of $COUNT runs")
        assertTrue(marks.take(runs, beforeBlock = false).isEmpty(), "taken marks are gone")
    }

    @Test
    fun placing_the_marks_walks_the_lines_once() {
        val lines = Counting(List(COUNT / 4) { PositionedLine(emptyList(), yTop = it * 10.0, height = 10.0, ascent = 8.0, sourceStart = it * 40) })
        val placed = ArrayList<Double>()
        InlineMarks.place(List(COUNT) { "s$it" to it * 10 }, lines) { _, y -> placed.add(y) }
        assertEquals(List(COUNT) { it / 4 * 10.0 }, placed)
        assertTrue(lines.reads <= COUNT + COUNT / 4 + 1, "${lines.reads} reads of ${COUNT / 4} lines")
    }

    @Test
    fun a_mark_one_ahead_of_the_next_takes_the_line_before_again() {
        val lines = listOf(0, 10, 20).map { PositionedLine(emptyList(), yTop = it.toDouble(), height = 10.0, ascent = 8.0, sourceStart = it) }
        val placed = ArrayList<Pair<String, Double>>()
        InlineMarks.place(listOf("a" to 10, "b" to 9, "c" to 25), lines) { id, y -> placed.add(id to y) }
        assertEquals(listOf("a" to 10.0, "b" to 0.0, "c" to 20.0), placed)
    }

    @Test
    fun a_chapter_of_one_paragraph_with_an_id_on_every_sentence_lays_out() {
        val sentences = (0 until COUNT).joinToString(" ") { """<span class="koboSpan" id="k$it">Say w$it.</span>""" }
        val doc = book("<p>$sentences</p>")
        val pages = doc.pageCountIn(0)
        assertTrue(pages > 100, "$pages pages")
        for (k in listOf(0, 1, COUNT / 2, COUNT - 1)) {
            val at = doc.locate(doc.bookmarkOf("OEBPS/chapter1.xhtml#k$k")!!)
            assertTrue("w$k." in doc.page(at).textContent().plainText, "k$k is on page ${at.page}")
        }
        assertEquals(KiteLocation(0, 0), doc.locate(doc.bookmarkOf("OEBPS/chapter1.xhtml#k0")!!))
    }

    @Test
    fun a_paragraph_without_ids_shares_one_empty_list() {
        val texts = listOf(InlineRun("text", fontSizePt = 12.0))
        val runs = Counting(texts)
        assertTrue(InlineMarks().take(runs, beforeBlock = true) === emptyList<Pair<String, Int>>())
        val lines = Counting(listOf(PositionedLine(emptyList(), yTop = 0.0, height = 10.0, ascent = 8.0)))
        InlineMarks.place(emptyList(), lines) { _, _ -> error("no mark") }
        assertEquals(0, runs.reads + lines.reads)
    }

    private fun book(body: String): EpubDocument {
        val container = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><manifest><item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>"""
        return EpubDocument.open(
            EpubFixtures.storedZip(
                listOf(
                    "META-INF/container.xml" to container,
                    "OEBPS/content.opf" to opf,
                    "OEBPS/chapter1.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body>$body</body></html>""",
                ).map { it.first to it.second.encodeToByteArray() },
            ),
        )
    }

    private companion object {
        const val COUNT = 20_000
    }
}
