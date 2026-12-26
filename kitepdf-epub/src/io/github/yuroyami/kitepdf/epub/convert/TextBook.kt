package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.epub.CssScan
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.HtmlParser
import io.github.yuroyami.kitepdf.epub.embeddedSource
import io.github.yuroyami.kitepdf.epub.pictureAddress
import io.github.yuroyami.kitepdf.epub.textContent

/**
 * A plain text file as a book (#947): decoded by its BOM, then as UTF-8, then by the WHATWG
 * fallback, each run of blank lines starting a paragraph. Other line breaks are kept, or joined
 * by a space with [joinLines]. A long file splits into chapters of about [CHAPTER_CHARS]
 * characters at paragraph ends, and a longer paragraph at a line end, so a reader lays out its
 * first page without the whole file.
 */
internal object TextBook {

    const val CHAPTER_CHARS = 100_000

    fun convert(bytes: ByteArray, title: String, joinLines: Boolean): ByteArray {
        val text = TextEncoding.decode(bytes).replace("\r\n", "\n").replace('\r', '\n')
        val paragraphs = text.split(Regex("\n[ \t]*\n+")).map { it.trim('\n') }.filter { it.isNotBlank() }
        val book = BookPackager(title)
        val current = StringBuilder()
        var count = 0
        fun flush() {
            if (current.isEmpty() && count > 0) return
            val file = "text${count + 1}.xhtml"
            book.chapter(BookPackager.Chapter(file, xhtml(title, current.toString())))
            count++
            current.clear()
        }
        for (p in paragraphs) {
            val parts = parts(if (joinLines) p.replace(Regex("[ \t]*\n[ \t]*"), " ") else p)
            parts.forEachIndexed { i, part ->
                current.append("<p>").append(part.split('\n').joinToString("<br/>") { BookPackager.text(it) }).append("</p>\n")
                if (current.length >= CHAPTER_CHARS || i < parts.lastIndex) flush()
            }
        }
        if (current.isNotEmpty() || count == 0) flush()
        return book.build()
    }

    /**
     * [paragraph] in parts of at most [CHAPTER_CHARS] characters: cut after a line end, which the
     * chapter end stands for, else after a space, which stays with the word before it, else anywhere
     * between two characters.
     */
    private fun parts(paragraph: String): List<String> {
        if (paragraph.length <= CHAPTER_CHARS) return listOf(paragraph)
        val out = ArrayList<String>()
        var from = 0
        while (paragraph.length - from > CHAPTER_CHARS) {
            val limit = from + CHAPTER_CHARS
            val line = paragraph.lastIndexOf('\n', limit)
            if (line > from) {
                out += paragraph.substring(from, line)
                from = line + 1
                continue
            }
            var end = limit
            while (end > from && paragraph[end - 1] != ' ' && paragraph[end - 1] != '\t') end--
            if (end == from) end = if (paragraph[limit].isLowSurrogate() && paragraph[limit - 1].isHighSurrogate()) limit - 1 else limit
            out += paragraph.substring(from, end)
            from = end
        }
        if (from < paragraph.length) out += paragraph.substring(from)
        return out
    }

    private fun xhtml(title: String, body: String): String =
        """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>${BookPackager.text(title)}</title>""" +
            """<style>p{margin:0 0 0.8em 0;white-space:pre-wrap}</style></head><body>$body</body></html>"""
}

/**
 * An HTML or XHTML file as a book of one chapter (#947), parsed as the EPUB engine parses a
 * `text/html` chapter. What the page shows from other files, a style sheet, a picture, a font, a
 * script or a frame, comes through [Resources]; the targets of its links do not (#1200).
 * Its headings are the table of contents and the `lang` of its `html` element is the language (#1229).
 */
internal object HtmlBook {

    fun convert(bytes: ByteArray, title: String?, resources: ((String) -> ByteArray?)?): ByteArray {
        val text = TextEncoding.decode(bytes)
        val xhtml = !text.trimStart().startsWith("<!doctype html", ignoreCase = true) && text.contains("http://www.w3.org/1999/xhtml")
        val name = title ?: Regex("<title[^>]*>([^<]*)</title>", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: "Untitled"
        val file = if (xhtml) "index.xhtml" else "index.html"
        val page = HtmlHeadings.read(text, xhtml)
        val book = BookPackager(name, page.language)
        page.contents(file).forEach(book::nav)
        book.chapter(BookPackager.Chapter(file, page.markup, if (xhtml) "application/xhtml+xml" else "text/html"))
        if (resources != null) Resources(book, resources).page(text, "", !xhtml)
        return book.build()
    }

    /**
     * Puts into [book] each file that a page needs, asking [resolve] once for each address. A file
     * goes under the path that the layout looks for, which has no `.` or `%20`, while [resolve] gets
     * the address as the page writes it, or, for one that a style sheet or a frame names, the same
     * address seen from the page.
     */
    private class Resources(private val book: BookPackager, private val resolve: (String) -> ByteArray?) {
        private val asked = HashSet<String>()

        /** How many files on the way here name the next one: sheets that import sheets, and frames in frames. */
        private var depth = 0

        /** The files of the document [text], which stands in the folder [dir]. */
        fun page(text: String, dir: String, html: Boolean) = walk(HtmlParser.parse(text, html = html), dir)

        private fun walk(el: KiteXmlNode.Element, dir: String) {
            when (el.tag) {
                "img", "image" -> pictureAddress(el)?.let { fetch(dir, it) }
                "video", "audio", "source", "track" -> { el.attrs["src"]?.let { fetch(dir, it) }; el.attrs["poster"]?.let { fetch(dir, it) } }
                "object" -> el.attrs["data"]?.let { fetch(dir, it, frame = embeddedSource(el) != null) }
                "iframe" -> el.attrs["src"]?.let { fetch(dir, it, frame = true) }
                "script" -> el.attrs["src"]?.let { fetch(dir, it) }
                "link" -> if ("stylesheet" in el.attrs["rel"].orEmpty().lowercase().split(' ', '\t', '\n', '\r', '\u000C')) el.attrs["href"]?.let { fetch(dir, it, sheet = true) }
                "style" -> styles(el.textContent(), dir)
            }
            el.attrs["style"]?.let { styles(it, dir) }
            for (c in el.children) if (c is KiteXmlNode.Element) walk(c, dir)
        }

        /** The files that the CSS [css] names: its imports, and the fonts and pictures of its `url()`. */
        private fun styles(css: String, dir: String) {
            val rest = CssScan.replaceImports(css) { target -> fetch(dir, target, sheet = true); "" }
            CssScan.replaceUrls(rest) { whole, content -> fetch(dir, content.trim()); whole }
        }

        private fun fetch(dir: String, address: String, sheet: Boolean = false, frame: Boolean = false) {
            val url = address.trim()
            if (url.isEmpty() || url.startsWith("#") || url.startsWith("/") || SCHEME.containsMatchIn(url)) return
            val seen = if (dir.isEmpty()) url else "$dir/$url"
            val path = EpubDocument.resolvePath(ROOT, seen)
            if (path.isEmpty() || depth >= MAX_NESTED_FILES || !asked.add(path)) return
            val data = runCatching { resolve(seen) }.getOrNull() ?: return
            val type = if (sheet) "text/css" else mediaTypeOf(path)
            book.resourceAt(path, data, type)
            // A name with a query holds the folder too, so the folder comes from the address without it.
            val folder = seen.substringBefore('#').substringBefore('?').substringBeforeLast('/', "")
            depth++
            when {
                sheet -> styles(TextEncoding.decode(data), folder)
                frame || type == "image/svg+xml" -> page(TextEncoding.decode(data), folder, html = type == "text/html")
            }
            depth--
        }
    }

    /** The folder of the page in the package. */
    private const val ROOT = "OEBPS"

    /** As deep as the layout follows imports. */
    private const val MAX_NESTED_FILES = 8

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    fun mediaTypeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "css" -> "text/css"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "webp" -> "image/webp"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "js" -> "text/javascript"
        "html", "htm" -> "text/html"
        "xhtml", "xht" -> "application/xhtml+xml"
        "bmp" -> "image/bmp"
        "avif" -> "image/avif"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "ogg", "oga" -> "audio/ogg"
        "wav" -> "audio/wav"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "vtt" -> "text/vtt"
        else -> "application/octet-stream"
    }
}
