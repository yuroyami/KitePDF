package sample

import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.write.EpubBuilder

/**
 * Builds a small EPUB in memory, chapter by chapter, so the sample has a
 * reflowable book to open without shipping someone else's novel.
 *
 * It is deliberately long enough to matter: 24 chapters is enough that laying
 * the whole thing out would be visible, which is what the incremental reader
 * exists to avoid.
 */
object DemoEpub {

    val book: ByteArray by lazy { build(chapters = 24) }

    private const val CSS = """
        body { margin: 0; font-family: serif; line-height: 1.5 }
        h1 { font-size: 1.6em; margin: 0 0 0.6em; text-align: center }
        p { margin: 0 0 0.7em; text-indent: 1.2em; text-align: justify }
        p.first { text-indent: 0 }
        blockquote { margin: 1em 2em; font-style: italic }
    """

    private fun chapterBody(index: Int): String {
        val n = index + 1
        val paragraphs = (0 until 14).joinToString("") { p ->
            val cls = if (p == 0) " class=\"first\"" else ""
            "<p$cls>${sentence(index, p)}</p>"
        }
        val quote = if (index % 4 == 0) {
            "<blockquote>A page is not a thing a reflowable book has. " +
                "It is a thing a reader's screen makes.</blockquote>"
        } else {
            ""
        }
        return "<h1 id=\"start\">Chapter $n</h1>$quote$paragraphs"
    }

    /** Filler with enough variation that pages are visibly different. */
    private fun sentence(chapter: Int, paragraph: Int): String {
        val words = listOf(
            "The reader opens the book somewhere in the middle and expects a page.",
            "Nothing about a chapter's text tells you which page it lands on.",
            "Change the font size and every page boundary in the book moves.",
            "So a position worth saving is a place in the text, not a page number.",
            "This paragraph exists to take up room and to wrap onto several lines.",
            "Chapter ${chapter + 1}, paragraph ${paragraph + 1}, saying very little at some length.",
        )
        return (0 until 5).joinToString(" ") { words[(chapter * 7 + paragraph * 3 + it) % words.size] }
    }

    private fun build(chapters: Int): ByteArray {
        val book = EpubBuilder()
            .metadata {
                title = "A Book About Pages"
                language = "en"
                creators += EpubContributor("The KitePDF sample")
            }
            .stylesheet("Styles/book.css", CSS)
        for (i in 0 until chapters) {
            book.chapter("Chapter ${i + 1}", chapterBody(i)) { name = "Text/chapter${i + 1}.xhtml" }
        }
        return book.build()
    }
}
