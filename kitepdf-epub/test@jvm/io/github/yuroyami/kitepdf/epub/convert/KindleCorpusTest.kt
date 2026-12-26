package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteOutlineItem
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.orSkip
import io.github.yuroyami.kitepdf.epub.write.KindleCompression
import io.github.yuroyami.kitepdf.epub.write.XhtmlCleaner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every book of the corpus as a Kindle file (#1442): KitePDF reads the same text and contents from it. */
class KindleCorpusTest {

    private val books: List<File> by lazy {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "corpus/epub").isDirectory) d = d.parentFile
        d?.let { root -> File(root, "corpus/epub").listFiles()!!.filter { it.extension == "epub" }.sortedBy { it.name } }.orSkip("corpus/epub")
    }

    /** The text of each chapter without white space, and without what a Kindle does not have. */
    private fun letters(doc: EpubDocument): List<String> = (0 until doc.chapterCount).map { chapter ->
        val text = doc.chapterText(chapter)
        val root = (runCatching { XmlDocument.parse(text) }.getOrNull() ?: XhtmlCleaner(converted = true).clean(text, html = true, title = "", language = null)).root
        val body = root.child("body") ?: return@map ""
        for (e in body.descendants().filter { it.localName in GONE }.toList()) e.remove()
        body.text.filterNot { it.isWhitespace() }
    }

    private companion object { val GONE = setOf("script", "style", "svg", "iframe", "object", "video", "audio") }

    /** Each entry with its level. */
    private fun flat(items: List<KiteOutlineItem>, level: Int = 0): List<String> = items.flatMap { listOf("$level ${it.title.trim()}") + flat(it.children, level + 1) }

    @Test
    fun the_books_of_the_corpus_keep_their_text_and_contents() {
        val wrong = ArrayList<String>()
        for ((i, file) in books.withIndex()) {
            val source = EpubDocument.open(file.readBytes())
            val saved = source.edit().saveAsKindle(if (i % 2 == 0) KindleCompression.PALM_DOC else KindleCompression.HUFF_CDIC)
            // For a look at the files with other tools.
            System.getenv("KITEPDF_KEEP_BOOKS")?.let { File(it).mkdirs(); File(it, file.nameWithoutExtension + ".azw3").writeBytes(saved) }
            val read = EpubDocument.openMobi(saved)
            if (source.chapterCount != read.chapterCount) { wrong += "${file.name}: ${source.chapterCount} chapters became ${read.chapterCount}"; continue }
            for ((n, pair) in letters(source).zip(letters(read)).withIndex()) {
                val (was, now) = pair
                if (was != now) { val at = was.commonPrefixWith(now).length; wrong += "${file.name}, chapter $n at $at of ${was.length}: '${was.drop(at).take(40)}' became '${now.drop(at).take(40)}'" }
            }
            val contents = listOf(source, read).map { d -> flat(d.outline) }
            if (contents[0] != contents[1]) wrong += "${file.name}: the contents ${contents[0].take(5)} became ${contents[1].take(5)}"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }
}
