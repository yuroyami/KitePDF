package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A table of contents that nests thousands of levels deep, on the stack of a phone's second thread (#1412). */
class DeepContentsTest {

    private val levels = 5_000

    private fun page(title: String) = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>$title</title></head><body><p id=\"a\">$title</p></body></html>"

    private fun book(epub3: Boolean): ByteArray {
        fun file(i: Int) = if (i % 2 == 0) "a.xhtml" else "b.xhtml"
        val ncx = "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><head><meta name=\"dtb:depth\" content=\"1\"/></head><docTitle><text>T</text></docTitle><navMap>" +
            (0 until levels).joinToString("") { "<navPoint id=\"n$it\" playOrder=\"${it + 1}\"><navLabel><text>L$it</text></navLabel><content src=\"${file(it)}\"/>" } + "</navPoint>".repeat(levels) + "</navMap></ncx>"
        val nav = "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>T</title></head><body><nav epub:type=\"toc\"><ol>" +
            (0 until levels).joinToString("<ol>") { "<li><a href=\"${file(it)}\">L$it</a>" } + "</li></ol>".repeat(levels) + "</nav></body></html>"
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" version="${if (epub3) "3.0" else "2.0"}" unique-identifier="u"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="u">x</dc:identifier><dc:title>T</dc:title><dc:language>en</dc:language></metadata>
<manifest>${if (epub3) "<item id=\"n\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>" else "<item id=\"n\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>"}
<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/><item id="b" href="b.xhtml" media-type="application/xhtml+xml"/></manifest>
<spine${if (epub3) "" else " toc=\"n\""}><itemref idref="a"/><itemref idref="b"/></spine></package>"""
        return EpubFixtures.storedZip(
            listOf(
                "mimetype" to "application/epub+zip", "META-INF/container.xml" to PackageSkeleton.container("content.opf"), "content.opf" to opf,
                (if (epub3) "nav.xhtml" to nav else "toc.ncx" to ncx), "a.xhtml" to page("A"), "b.xhtml" to page("B"),
            ).map { (n, t) -> n to t.encodeToByteArray() },
        )
    }

    private fun onSmallStack(run: () -> Unit) {
        var failure: Throwable? = null
        val thread = Thread(null, { try { run() } catch (e: Throwable) { failure = e } }, "small", 512 * 1024)
        thread.start()
        thread.join()
        failure?.let { throw AssertionError("${it::class.simpleName} at ${it.stackTrace.take(3)}", it) }
    }

    private fun count(entries: List<EpubNavEntry>): Int = entries.sumOf { 1 + count(it.children) }

    @Test
    fun every_edit_of_deep_contents_fits_a_small_stack() {
        for (epub3 in listOf(false, true)) {
            val bytes = book(epub3)
            onSmallStack {
                val editor = EpubDocument.open(bytes).edit()
                assertEquals(levels, count(editor.tableOfContents), "every entry is there, though not as deep")
                editor.setTocLabel(levels - 1, "Last")
                editor.moveChapter(0, 1)
                editor.addChapter("C", "<p>c</p>")
                editor.tableOfContents = editor.tableOfContents
                editor.save()
            }
            onSmallStack {
                val editor = EpubDocument.open(bytes).edit()
                editor.removeChapter(1)
                val saved = editor.save()
                val file = if (epub3) "nav.xhtml" else "toc.ncx"
                assertTrue("b.xhtml" !in ZipReader(saved).read(file)!!.decodeToString())
                assertEquals(levels - 1, count(editor.tableOfContents), "an entry with others under it stays as a heading")
            }
            onSmallStack {
                val editor = EpubDocument.open(WriteFixtures.epub2()).edit()
                editor.appendChapters(EpubDocument.open(bytes))
                editor.save()
            }
        }
    }
}
