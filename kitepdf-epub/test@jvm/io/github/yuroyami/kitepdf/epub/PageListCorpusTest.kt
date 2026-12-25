package io.github.yuroyami.kitepdf.epub

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The page list of a real fixed-layout book, whose marks are one for each page (#1219). */
class PageListCorpusTest {

    private fun corpus(name: String): ByteArray {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "corpus/epub/$name").exists()) d = d.parentFile
        return d?.let { File(it, "corpus/epub/$name") }.orSkip("corpus/epub/$name").readBytes()
    }

    @Test
    fun going_to_a_page_opens_the_page_with_its_mark() {
        val doc = EpubDocument.open(corpus("idpf-page-blanche.epub"))
        assertTrue(doc.pageList.isNotEmpty(), "the book has a page list")
        for (mark in doc.pageList) {
            val href = mark.href + (mark.fragment?.let { "#$it" } ?: "")
            val at = doc.locate(doc.bookmarkOf(href)!!)
            assertEquals(mark.href, doc.chapterPath(at.chapter))
            assertEquals(mark.label, doc.printPageOf(at), href)
        }
    }
}
