package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteByteSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * The pages of a document on a source are found by the `/Count` of the tree (ISO 32000-1, 7.7.3.2),
 * and are the pages that a walk of the whole tree finds; a wrong count ends in blank pages (#1058).
 */
class CountedPagesTest {

    private class Source(private val bytes: ByteArray) : KiteByteSource {
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(length.toLong(), bytes.size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }

    /** A file of [bodies], object 1 the catalog, with a table that names each one. */
    private fun file(vararg bodies: String): PdfDocument {
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = bodies.mapIndexed { i, body -> out.length.also { out.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 ${bodies.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.append("${o.toString().padStart(10, '0')} 00000 n \n")
        out.append("trailer\n<< /Size ${bodies.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(Source(out.toString().encodeToByteArray()))
    }

    private fun page(width: Int) = "<< /Type /Page /MediaBox [0 0 $width 100] >>"

    /** A page of 10, a node of 20 and 30, a broken kid, and a page that takes the root's box. */
    private fun mixed(count: Int, nodeCount: String = "/Count 2") = file(
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Count $count /MediaBox [0 0 50 100] /Kids [3 0 R 4 0 R 7 0 R 8 0 R] >>",
        page(10), "<< /Type /Pages $nodeCount /Rotate 180 /Kids [5 0 R 6 0 R] >>", page(20), page(30),
        "(no dictionary)", "<< /Type /Page >>",
    )

    @Test
    fun each_page_is_the_one_the_whole_tree_gives() {
        for (order in listOf(0..4, 4 downTo 0)) {
            val doc = mixed(5)
            val byCount = order.associateWith { doc.pages[it] }
            assertEquals(listOf(10.0, 20.0, 30.0, 50.0, 50.0), (0..4).map { byCount.getValue(it).displayWidth })
            assertEquals(listOf(0, 180, 180, 0, 0), (0..4).map { byCount.getValue(it).rotation })
            assertEquals((0..4).toList(), (0..4).map { byCount.getValue(it).index })
            for ((i, page) in doc.pages.toList().withIndex()) assertSame(byCount.getValue(i), page, "page $i")
            for (i in 0..4) assertSame(byCount.getValue(i), doc.pages[i], "page $i after the walk")
        }
    }

    @Test
    fun a_node_without_a_count_falls_back_to_the_whole_tree() {
        val doc = mixed(5, nodeCount = "")
        assertEquals(listOf(50.0, 30.0, 10.0), listOf(4, 2, 0).map { doc.pages[it].displayWidth })
    }

    @Test
    fun a_count_that_is_too_large_ends_in_a_blank_page() {
        val doc = mixed(7)
        val pages = doc.pages
        assertEquals(7, pages.size)
        assertEquals(7, doc.pageCountIn(0))
        assertEquals("", pages[6].extractText())
        assertEquals(50.0, pages[4].displayWidth)
        assertFailsWith<IndexOutOfBoundsException> { pages[7] }
        assertEquals(5, doc.pages.size, "the walk found the pages that are there")
    }

    @Test
    fun a_count_that_equals_the_kids_by_chance_still_finds_each_page() {
        // Four kids and a count of four, but one kid is a node of two: the page of 10, 20, 30 and a broken one.
        val doc = mixed(4)
        assertEquals(listOf(10.0, 20.0), listOf(0, 1).map { doc.pages[it].displayWidth })
    }
}
