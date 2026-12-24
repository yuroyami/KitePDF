package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.archivekodec.archive.zip.ZipMethod
import io.github.yuroyami.archivekodec.archive.zip.ZipWriter
import io.github.yuroyami.kitepdf.core.kiteWarn

/**
 * Builds an EPUB 3 package in memory from chapters and resources, so a format that is one file of
 * text or markup (plain text, HTML, FictionBook) opens through the EPUB engine and gets its layout,
 * search, selection and bookmarks (#946, #947). Entries are stored, not compressed. A book whose
 * file names no [language] and has no table of contents gets none: a made-up one reads like a real
 * one to an app (#1229).
 */
internal class BookPackager(private val title: String, private val language: String? = null) {

    /** One chapter: its file name in the package, its XHTML or HTML, and its media type. */
    class Chapter(val file: String, val markup: String, val mediaType: String = "application/xhtml+xml")

    /** One table of contents entry and the entries under it. */
    class NavEntry(val label: String, val href: String, val children: List<NavEntry> = emptyList())

    var authors: List<String> = emptyList()
    var description: String? = null
    var coverImage: String? = null
    private val chapters = ArrayList<Chapter>()
    private val resources = ArrayList<Triple<String, ByteArray, String>>()
    private val nav = ArrayList<NavEntry>()

    fun chapter(c: Chapter) { chapters += c }
    fun resource(path: String, bytes: ByteArray, mediaType: String) { if (resources.none { it.first == path }) resources += Triple(path, bytes, mediaType) }
    fun nav(entry: NavEntry) { nav += entry }

    fun build(): ByteArray {
        val manifest = StringBuilder()
        chapters.forEachIndexed { i, c -> manifest.append("""<item id="c$i" href="${attr(c.file)}" media-type="${c.mediaType}"/>""") }
        resources.forEachIndexed { i, r ->
            val props = if (r.first == coverImage) """ properties="cover-image"""" else ""
            manifest.append("""<item id="r$i" href="${attr(r.first)}" media-type="${r.third}"$props/>""")
        }
        manifest.append("""<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
        val spine = chapters.indices.joinToString("") { """<itemref idref="c$it"/>""" }
        val creators = authors.joinToString("") { "<dc:creator>${text(it)}</dc:creator>" }
        val lang = language?.trim()?.takeIf { it.isNotEmpty() }?.let { "<dc:language>${text(it)}</dc:language>" } ?: ""
        val desc = description?.let { "<dc:description>${text(it)}</dc:description>" } ?: ""
        val opf = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">""" +
            """<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:kitepdf:converted</dc:identifier>""" +
            """<dc:title>${text(title)}</dc:title>$lang$creators$desc</metadata>""" +
            """<manifest>$manifest</manifest><spine>$spine</spine></package>"""
        fun list(entries: List<NavEntry>): String = if (entries.isEmpty()) "" else
            "<ol>" + entries.joinToString("") { """<li><a href="${attr(it.href)}">${text(it.label)}</a>${list(it.children)}</li>""" } + "</ol>"
        val navDoc = """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">""" +
            """<head><title>${text(title)}</title></head><body><nav epub:type="toc">${list(nav)}</nav></body></html>"""
        val container = """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">""" +
            """<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val entries = ArrayList<Pair<String, ByteArray>>()
        entries += "mimetype" to "application/epub+zip".encodeToByteArray()
        entries += "META-INF/container.xml" to container.encodeToByteArray()
        entries += "OEBPS/content.opf" to opf.encodeToByteArray()
        entries += "OEBPS/nav.xhtml" to navDoc.encodeToByteArray()
        for (c in chapters) entries += "OEBPS/${c.file}" to c.markup.encodeToByteArray()
        for (r in resources) entries += "OEBPS/${r.first}" to r.second
        return storedZip(entries)
    }

    companion object {
        /** [s] as XML character data. */
        fun text(s: String): String = buildString(s.length) {
            for (c in s) when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(c)
            }
        }

        /** [s] as an XML attribute value in double quotes. */
        fun attr(s: String): String = text(s).replace("\"", "&quot;")

        /**
         * A ZIP of stored entries that the EPUB reader reads, written by ArchiveKodec's [ZipWriter].
         * An entry whose name the writer refuses (a `..` part from an HTML link, for example) is
         * left out with a warning, so one bad link does not lose the book.
         */
        fun storedZip(entries: List<Pair<String, ByteArray>>): ByteArray {
            fun spec(entry: Pair<String, ByteArray>) = ZipWriter.FileSpec(entry.first, entry.second, ZipMethod.STORED)
            return try {
                ZipWriter.write(entries.map(::spec))
            } catch (_: IllegalArgumentException) {
                val kept = entries.filter { entry ->
                    runCatching { ZipWriter.write(listOf(spec(entry.first to ByteArray(0)))) }.isSuccess.also { ok ->
                        if (!ok) kiteWarn { "book: the entry name '${entry.first}' cannot go in a ZIP and is left out" }
                    }
                }
                ZipWriter.write(kept.map(::spec))
            }
        }
    }
}
