package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.archivekodec.archive.EntrySpec
import io.github.yuroyami.archivekodec.archive.zip.ZipWriter
import io.github.yuroyami.archivekodec.base.ArchiveException
import io.github.yuroyami.archivekodec.codec.CodecId
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.epub.write.EpubMetadataEditor
import io.github.yuroyami.kitepdf.epub.write.NavNode
import io.github.yuroyami.kitepdf.epub.write.PackageMetadata
import io.github.yuroyami.kitepdf.epub.write.PackageSkeleton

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

    /**
     * What the book says about itself. A field that the source file gets wrong, such as a language
     * that is no language tag, reads back as it stands there, and `edit()` repairs it.
     */
    val metadata = EpubMetadataEditor().also {
        it.title = title
        it.languages = listOfNotNull(language?.trim()?.takeIf { l -> l.isNotEmpty() })
        it.identifier = CONVERTED_ID
    }

    /** Whether each chapter is one page of a fixed size (#1205). */
    var fixedLayout: Boolean = false

    /** The `page-progression-direction` of the book, `rtl` or `ltr`, or null when it says nothing. */
    var direction: String? = null
    var coverImage: String? = null
    private val chapters = ArrayList<Chapter>()
    private val resources = ArrayList<Triple<String, ByteArray, String>>()
    private val nav = ArrayList<NavEntry>()

    /** The names that are taken, those of the package's own files among them, which a page may ask for too. */
    private val paths = hashSetOf("mimetype", PackageSkeleton.CONTAINER, "OEBPS/content.opf", "OEBPS/nav.xhtml")

    fun chapter(c: Chapter) {
        chapters += c
        val path = "OEBPS/${c.file}"
        if (!paths.add(path)) resources.removeAll { it.first == path }
    }
    fun resource(path: String, bytes: ByteArray, mediaType: String) = resourceAt("OEBPS/$path", bytes, mediaType)

    /** [resource], with its [path] from the root of the package. */
    fun resourceAt(path: String, bytes: ByteArray, mediaType: String) { if (paths.add(path)) resources += Triple(path, bytes, mediaType) }
    fun nav(entry: NavEntry) { nav += entry }

    fun build(): ByteArray {
        val opf = PackageSkeleton.opf()
        PackageMetadata(opf).apply(EpubMetadataEditor(), metadata, fresh = true, lenient = true)
        if (fixedLayout) opf.root.child("metadata")!!.append(XmlElement("meta", "property" to "rendition:layout").apply { text = "pre-paginated" }, ownLine = true)
        val manifest = opf.root.child("manifest")!!
        val spine = opf.root.child("spine")!!
        direction?.let { spine["page-progression-direction"] = it }
        fun item(id: String, href: String, type: String, properties: String? = null) =
            manifest.append(XmlElement("item", "id" to id, "href" to href, "media-type" to type, "properties" to properties), ownLine = true)
        chapters.forEachIndexed { i, c ->
            item("c$i", c.file, c.mediaType)
            spine.append(XmlElement("itemref", "idref" to "c$i"), ownLine = true)
        }
        resources.forEachIndexed { i, r -> item("r$i", url(r.first), r.third, "cover-image".takeIf { r.first == "OEBPS/$coverImage" }) }
        item("nav", "nav.xhtml", "application/xhtml+xml", "nav")
        fun node(e: NavEntry): NavNode = NavNode(e.label, e.href, e.children.map(::node))
        val contents = nav.map(::node)
        val entries = ArrayList<Pair<String, ByteArray>>()
        entries += "mimetype" to PackageSkeleton.MIMETYPE.encodeToByteArray()
        entries += PackageSkeleton.CONTAINER to PackageSkeleton.container("OEBPS/content.opf").encodeToByteArray()
        entries += "OEBPS/content.opf" to opf.toByteArray()
        entries += "OEBPS/nav.xhtml" to PackageSkeleton.nav(title, null, contents).encodeToByteArray()
        // The mark says UTF-8 over a declaration of the page's old encoding, which it was decoded from (#1199).
        for (c in chapters) entries += "OEBPS/${c.file}" to ("\uFEFF" + c.markup.removePrefix("\uFEFF")).encodeToByteArray()
        for (r in resources) entries += r.first to r.second
        return storedZip(entries)
    }

    companion object {
        /** The identifier of a book that was not saved as an EPUB yet. Saving gives it one from its content. */
        const val CONVERTED_ID = "urn:kitepdf:converted"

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

        /** The file at [path], from the root of the package, as a URL of the package document in `OEBPS/`. */
        private fun url(path: String): String = buildString {
            if (!path.startsWith("OEBPS/")) append("../")
            for (c in path.removePrefix("OEBPS/")) when (c) {
                '%' -> append("%25")
                ' ' -> append("%20")
                '#' -> append("%23")
                '?' -> append("%3F")
                else -> append(c)
            }
        }

        /**
         * A ZIP of stored entries that the EPUB reader reads, written by ArchiveKodec's [ZipWriter].
         * An entry whose name the writer refuses (a `..` part from an HTML link, for example) is
         * left out with a warning, so one bad link does not lose the book.
         */
        fun storedZip(entries: List<Pair<String, ByteArray>>): ByteArray {
            fun spec(entry: Pair<String, ByteArray>) = EntrySpec.file(entry.first, entry.second) { method = CodecId.STORE }
            return try {
                ZipWriter.write(entries.map(::spec))
            } catch (e: Exception) {
                if (e !is ArchiveException && e !is IllegalArgumentException) throw e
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
