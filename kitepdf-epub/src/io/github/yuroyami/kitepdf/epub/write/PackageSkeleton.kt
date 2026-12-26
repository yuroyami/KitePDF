package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlWriter

/** The files that every new EPUB 3 package starts with (EPUB 3.3, 4.2.6 and 5). */
internal object PackageSkeleton {

    const val MIMETYPE = "application/epub+zip"
    const val CONTAINER = "META-INF/container.xml"

    /** `META-INF/container.xml` for a package document at [opfPath]. */
    fun container(opfPath: String): String = XmlWriter(indent = "  ").declaration()
        .element("container", "version" to "1.0", "xmlns" to "urn:oasis:names:tc:opendocument:xmlns:container") {
            element("rootfiles") { empty("rootfile", "full-path" to EpubPaths.encode(opfPath), "media-type" to "application/oebps-package+xml") }
        }.toString() + "\n"

    /** A package document without metadata, files or chapters. */
    fun opf(): XmlDocument = XmlDocument.parse(
        """
        |<?xml version="1.0" encoding="UTF-8"?>
        |<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="pub-id">
        |  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
        |  </metadata>
        |  <manifest>
        |  </manifest>
        |  <spine>
        |  </spine>
        |</package>
        |""".trimMargin(),
    )

    /**
     * A navigation document (EPUB 3.3, 7) with a table of [contents], and with [landmarks] and a
     * [pages] list when there are any. An entry whose href is null is a heading over its children.
     */
    fun nav(title: String, language: String?, contents: List<NavNode>, landmarks: List<NavNode> = emptyList(), pages: List<NavNode> = emptyList(), rightToLeft: Boolean = false): String {
        val xml = XmlWriter(indent = "  ").declaration()
        xml.raw("\n<!DOCTYPE html>")
        fun list(entries: List<NavNode>) {
            xml.element("ol") {
                for (e in entries) element("li") {
                    if (e.href != null) element("a", e.label, "epub:type" to e.type, "href" to e.href) else element("span", e.label)
                    if (e.children.isNotEmpty()) list(e.children)
                }
            }
        }
        xml.element("html", "xmlns" to XHTML, "xmlns:epub" to OPS, "lang" to language, "xml:lang" to language, "dir" to if (rightToLeft) "rtl" else null) {
            element("head") { element("title", title) }
            element("body") {
                element("nav", "epub:type" to "toc", "id" to "toc") { element("h1", title); list(contents) }
                if (landmarks.isNotEmpty()) element("nav", "epub:type" to "landmarks", "id" to "landmarks", "hidden" to "hidden") { list(landmarks) }
                if (pages.isNotEmpty()) element("nav", "epub:type" to "page-list", "id" to "page-list", "hidden" to "hidden") { list(pages) }
            }
        }
        return xml.toString() + "\n"
    }

    /** An NCX without entries (OPF 2.0.1, 2.4.1) for the book with the unique identifier [id]. */
    fun ncx(id: String, title: String): String = XmlWriter(indent = "  ").declaration()
        .element("ncx", "xmlns" to "http://www.daisy.org/z3986/2005/ncx/", "version" to "2005-1") {
            element("head") {
                for ((name, value) in listOf("dtb:uid" to id, "dtb:depth" to "1", "dtb:totalPageCount" to "0", "dtb:maxPageNumber" to "0")) empty("meta", "name" to name, "content" to value)
            }
            element("docTitle") { element("text", title) }
            element("navMap") {}
        }.toString() + "\n"

    const val XHTML = "http://www.w3.org/1999/xhtml"
    const val OPS = "http://www.idpf.org/2007/ops"
}

/** One entry to write into a navigation: [href] as the file has it, relative and encoded, and [type] for a landmark. */
internal class NavNode(val label: String, val href: String?, val children: List<NavNode> = emptyList(), val type: String? = null)
