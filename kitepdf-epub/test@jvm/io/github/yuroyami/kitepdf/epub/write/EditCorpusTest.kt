package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.difftest.EpubCheck
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSeries
import io.github.yuroyami.kitepdf.epub.TocEntry
import io.github.yuroyami.kitepdf.epub.orSkip
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Edits of the real books of the corpus (#1375). */
class EditCorpusTest {

    private val books: List<File> by lazy {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "corpus/epub").isDirectory) d = d.parentFile
        d?.let { root -> File(root, "corpus/epub").listFiles()!!.filter { it.extension == "epub" }.sortedBy { it.name } }.orSkip("corpus/epub")
    }

    private fun entries(book: ByteArray): Map<String, ByteArray> = ZipReader(book).let { zip -> zip.names.associateWith { zip.read(it) ?: ByteArray(0) } }

    @Test
    fun a_save_without_a_change_gives_every_entry_back() {
        for (file in books) {
            val bytes = file.readBytes()
            val saved = EpubDocument.open(bytes).edit().save()
            val was = entries(bytes)
            val now = entries(saved)
            assertEquals(was.keys.toList(), now.keys.toList(), file.name)
            for ((name, content) in was) assertContentEquals(content, now[name], "${file.name}: $name")
        }
    }

    @Test
    fun setting_a_field_changes_the_lines_of_that_field_only() {
        val fields = listOf<Pair<String, EpubMetadataEditor.() -> Unit>>(
            "title" to { title = "Changed" }, "publisher" to { publisher = "Changed" }, "description" to { description = "Changed" },
            "subject" to { subjects += "Changed" }, "creator" to { creators += EpubContributor("Changed") },
        )
        for (file in books) for ((field, change) in fields) {
            val bytes = file.readBytes()
            val was = entries(bytes)
            val editor = EpubDocument.open(bytes).edit()
            editor.metadata(change)
            val now = entries(editor.save())
            val changed = was.keys.filter { !was.getValue(it).contentEquals(now[it]) }
            assertEquals(1, changed.size, "${file.name}: $field changed $changed")
            fun lines(b: ByteArray) = b.decodeToString().lines().map { it.trimEnd() } // blanks after the last line go to the new last line
            val old = lines(was.getValue(changed[0]))
            val new = lines(now.getValue(changed[0]))
            for (line in new - old.toSet()) assertTrue("Changed" in line || "dcterms:modified" in line || field == "creator" && "display-seq" in line, "${file.name}: $field wrote '$line'")
            val own = Regex("<dc:$field[\\s\\S]*?</dc:$field>").findAll(was.getValue(changed[0]).decodeToString()).joinToString("\n") { it.value }
            for (line in old - new.toSet()) assertTrue(line.trim() in own || ":$field" in line || "dcterms:modified" in line, "${file.name}: $field lost '$line'")
        }
    }

    /** The first rule of EPUB 3 that a chapter breaks and the cleaner mends, or null for a valid chapter. */
    private fun fault(text: String): String? {
        KiteXml.wellFormednessErrors(text, 1).firstOrNull()?.let { return it.toString() }
        val type = Regex("<!DOCTYPE[^>]*>", RegexOption.IGNORE_CASE).find(text)?.value
        if (type != null && !Regex("<!DOCTYPE\\s+html\\s*(SYSTEM\\s+[\"']about:legacy-compat[\"']\\s*)?>", RegexOption.IGNORE_CASE).matches(type)) return "the document type $type"
        val head = XmlDocument.parse(text).root.child("head")!!
        if (head.child("title")?.text.isNullOrBlank()) return "no title"
        val encoding = head.elements.firstOrNull { it.name == "meta" && it["http-equiv"].equals("content-type", ignoreCase = true) }?.get("content") ?: return null
        return if (Regex("text/html;\\s*charset=utf-8", RegexOption.IGNORE_CASE).matches(encoding)) null else "the content type $encoding"
    }

    /** A chapter that breaks a rule, as in an EPUB 2 book, comes out valid, and a second time changes nothing. */
    @Test
    fun the_cleaner_leaves_every_valid_chapter_as_it_is() {
        fun clean(text: String) = XhtmlCleaner(converted = false).clean(text, html = false, title = "x", language = "en").toString()
        var count = 0
        for (file in books) {
            val editor = EpubDocument.open(file.readBytes()).edit()
            for (i in 0 until editor.chapterCount) {
                if (KiteMediaType.of(editor.chapterPath(i), editor.resource(editor.chapterPath(i))!!) != KiteMediaType.XHTML) continue
                val text = editor.chapterMarkup(i)
                val name = "${file.name}: ${editor.chapterPath(i)}"
                val fault = fault(text)
                val valid = if (fault == null) text else clean(text)
                if (fault != null) assertNull(fault(valid), "$name, which had $fault")
                assertEquals(valid, clean(valid), name)
                if (fault == null) count++
            }
        }
        assertTrue(count > 300, "$count chapters")
    }

    private val edits = linkedMapOf<String, EpubEditor.(EpubDocument) -> Unit>(
        "metadata" to {
            metadata {
                title = "New title"; subtitle = "Sub"; creators += EpubContributor("New Author", role = "aut", sortName = "Author, New"); identifier = "urn:uuid:11112222-3333-4444-5555-666677778888"
                series = EpubSeries("S", 1.5); description = "New"; accessibility { summary = "New" }
            }
        },
        "cover" to { setCover(WriteFixtures.png(60, 80)) },
        "remove" to { removeChapter(if (chapterCount > 1) chapterCount / 2 else return@to) },
        "move" to { moveChapter(chapterCount - 1, 0) },
        "rename" to { for (name in resourceNames) renameResource(name, "moved/" + EpubPaths.dirOf(name).length + "/x-" + EpubPaths.nameOf(name)) },
        "append" to { doc -> appendChapters(doc) },
        "keep" to { keepChapters((0 until chapterCount).filter { it % 3 == 0 }) },
        "add" to { insertChapter(chapterCount / 2, "New chapter", "<p>New &amp; short.</p>") { viewport(600, 800) }; addStylesheet("extra-new.css", "p { color: black }") },
        "toc" to { doc -> tableOfContents = listOf(EpubNavEntry("All", null, doc.tableOfContents.entries.map { EpubNavEntry(it) })); setTocLabel(0, "Everything") },
    )

    /**
     * Every book gets a few of the edits, and all of them when `KITEPDF_EPUBCHECK_ALL` is set, which
     * takes some minutes.
     */
    @Test
    fun epubcheck_accepts_every_edit() {
        EpubCheck.require()
        val all = System.getenv("KITEPDF_EPUBCHECK_ALL") != null
        val names = edits.keys.toList()
        val wrong = ArrayList<String>()
        books.forEachIndexed { b, file ->
            val bytes = file.readBytes()
            val before by lazy { EpubCheck.findings(bytes).map { it.substringBefore(" [") }.toSet() }
            for ((k, name) in names.withIndex()) {
                if (!all && k != b % names.size) continue
                val doc = EpubDocument.open(bytes)
                val editor = doc.edit()
                val saved = runCatching { editor.(edits.getValue(name))(doc); editor.save() }.getOrElse { wrong += "${file.name} $name: $it"; null } ?: continue
                val found = EpubCheck.findings(saved)
                if (found.isNotEmpty()) (found.filter { it.substringBefore(" [") !in before }).take(3).forEach { wrong += "${file.name} $name: $it" }
                val again = EpubDocument.open(saved)
                if (again.chapterCount != editor.chapterCount) wrong += "${file.name} $name: ${again.chapterCount} chapters, not ${editor.chapterCount}"
            }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun a_renamed_and_reordered_book_reads_the_same_text() {
        val file = books.first { "ethan-frome" in it.name }
        val doc = EpubDocument.open(file.readBytes())
        val editor = doc.edit()
        editor.(edits.getValue("rename"))(doc)
        val order = editor.chapterCount.let { n -> (0 until n).reversed().toList() }
        editor.setChapterOrder(order)
        val now = EpubDocument.open(editor.save())
        for (i in order.indices) {
            fun EpubDocument.text(c: Int) = (0 until pageCountIn(c)).joinToString(" ") { page(io.github.yuroyami.kitepdf.core.KiteLocation(c, it)).textContent().plainText }
            assertEquals(doc.text(order[i]), now.text(i), "chapter $i")
        }
        fun labels(e: List<TocEntry>): List<String> = e.flatMap { listOf(it.label) + labels(it.children) }
        assertEquals(labels(doc.tableOfContents.entries).sorted(), labels(now.tableOfContents.entries).sorted())
        assertEquals(TextEncoding.decode(doc.resource(doc.epubMetadata.coverImagePath ?: doc.chapterPath(0)!!)!!).length, TextEncoding.decode(now.resource(now.epubMetadata.coverImagePath ?: now.chapterPath(0)!!)!!).length)
    }
}
