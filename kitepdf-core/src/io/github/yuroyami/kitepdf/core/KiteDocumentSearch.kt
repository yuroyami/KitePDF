package io.github.yuroyami.kitepdf.core

/**
 * Finds [needle] in a document of any format, page by page, by the rules of
 * [KiteStructuredText.search]. Each hit carries the index of its page in the whole document and its
 * chapter and page. A document without text, as a comic is, gives no hits.
 *
 * ```kotlin
 * for (hit in document.search("whale")) println("page ${hit.pageIndex + 1}: ${hit.text}")
 * ```
 *
 * The sequence is lazy: it lays a chapter out and reads a page only when it gets there, so a UI can
 * show the first hits of a long book while the rest is still to come. For a PDF and for a book it
 * gives the hits of `PdfDocument.search` and `EpubDocument.search`.
 */
public fun KiteDocument.search(
    needle: String,
    options: KiteSearchOptions = KiteSearchOptions(),
): Sequence<KiteSearchHit> = sequence {
    if (needle.isEmpty()) return@sequence
    // Every chapter before the present one is laid out by now, so the count is the global index.
    var pageIndex = 0
    for (chapter in 0 until chapterCount) {
        for (page in 0 until pageCountIn(chapter)) {
            val location = KiteLocation(chapter, page)
            page(location).textContent()?.let { yieldAll(it.search(needle, options, pageIndex, location)) }
            pageIndex++
        }
    }
}
