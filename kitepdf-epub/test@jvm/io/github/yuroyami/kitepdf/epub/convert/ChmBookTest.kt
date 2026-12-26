package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFormatException
import java.nio.charset.Charset
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A Windows help file as a book (#1448), on a file that Free Pascal's `chmcmd` made from the sources beside it. */
class ChmBookTest {

    private fun resource(name: String): ByteArray = assertNotNull(javaClass.getResourceAsStream("/chm/$name"), name).use { it.readBytes() }
    private val manual = resource("manual.chm")

    private val EpubDocument.text: String
        get() = pages.indices.joinToString(" ") { i -> pages[i].textContent().let { it.copyText(0, it.plainText.length) } }.replace(Regex("\\s+"), " ")

    @Test
    fun every_file_reads_as_the_source_that_it_was_made_from() {
        val file = ChmFile(manual)
        // The packed files have over 64 KiB, where the packing starts anew.
        val sources = listOf("start.htm", "extra.htm", "style.css", "pics/red.png", "chapters/first.htm") + (1..6).map { "chapters/long$it.htm" }
        for (name in sources) assertContentEquals(resource(name), file.read(name), name)
        assertContentEquals(resource("pics/red.png"), file.read("PICS/Red.PNG"), "a name ignores case")
        assertNull(file.read("nothing.htm"))
    }

    @Test
    fun the_pages_come_in_the_order_of_the_contents() {
        val book = EpubDocument.openChm(manual)
        assertEquals("Справка", book.metadata.title)
        assertEquals("ru", book.metadata.language)
        val text = book.text
        val places = listOf("Справка по программе.", "Конец раздела 3.", "Конец раздела 1.", "Конец раздела 2.", "Конец раздела 6.", "Файл открывается так.", "Этой страницы нет в содержании.")
            .map { text.indexOf(it).also { at -> assertTrue(at >= 0, "'$it' is missing") } }
        assertEquals(places.sorted(), places)
        // Each word of a page, so that a run of the packing that went wrong shows.
        val source = resource("chapters/long4.htm").toString(Charset.forName("windows-1251"))
        for (word in Regex("<p>([^<]*)</p>").findAll(source).flatMap { it.groupValues[1].split(' ') }) assertContains(text, word)
    }

    @Test
    fun the_contents_keep_their_levels_and_go_to_their_pages() {
        val book = EpubDocument.openChm(manual)
        // The outline knows the page of an entry once the book is laid out.
        assertTrue(book.pageCount > 7)
        assertEquals(listOf("Начало", "Главы"), book.outline.map { it.title })
        val chapters = book.outline[1].children
        assertEquals(listOf("Раздел 3", "Раздел 1", "Раздел 2", "Раздел 4", "Раздел 5", "Раздел 6", "Первая глава"), chapters.map { it.title })
        assertEquals(0, book.outline[0].pageIndex)
        val pages = chapters.map { assertNotNull(it.pageIndex, it.title) }
        assertEquals(pages.sorted(), pages)
        assertEquals(pages.first(), book.outline[1].pageIndex, "a chapter without a page goes to the first one in it")
    }

    @Test
    fun pictures_style_sheets_and_links_find_their_files_in_any_case() {
        val zip = ZipReader(ChmBook.convert(manual))
        val start = zip.read("OEBPS/start.htm")!!.decodeToString()
        assertContains(start, "href=\"style.css\"")
        assertContains(start, "src=\"pics/red.png\"")
        assertContains(start, "href=\"chapters/first.htm#mark\"")
        assertContains(zip.read("OEBPS/chapters/first.htm")!!.decodeToString(), "href=\"../start.htm\"")
        assertContentEquals(resource("pics/red.png"), zip.read("OEBPS/pics/red.png"))
        assertContains(zip.read("OEBPS/style.css")!!.decodeToString(), "url(\"pics/red.png\")")
        assertTrue(zip.names.none { it.endsWith(".hhc") || '#' in it.substringAfterLast('/').take(1) })
    }

    @Test
    fun a_file_that_is_cut_off_says_so_or_opens_what_is_there() {
        for (size in listOf(4, 40, 90, 200, 5_000)) {
            val e = assertFailsWith<EpubFormatException>("$size bytes") { EpubDocument.openChm(manual.copyOf(size)) }
            assertTrue(e.reason == KiteFailureReason.CutOff || e.reason == KiteFailureReason.Damaged, "$size bytes: ${e.message}")
        }
        assertFailsWith<EpubFormatException> { EpubDocument.openChm("no help file".encodeToByteArray()) }
    }

    @Test
    fun a_damaged_file_never_fails_with_anything_else() {
        val random = Random(1448)
        var opened = 0
        repeat(400) { round ->
            val bytes = manual.copyOf()
            repeat(1 + round % 8) { bytes[if (round % 2 == 0) random.nextInt(0x3000) else random.nextInt(bytes.size)] = random.nextInt().toByte() }
            try {
                ChmBook.convert(bytes)
                opened++
            } catch (_: EpubFormatException) {
            }
        }
        assertTrue(opened > 100, "only $opened of 400 damaged files opened")
    }

    @Test
    fun one_damaged_run_costs_only_its_own_pages() {
        val file = ChmFile(manual)
        val whole = file.names.associateWith { file.read(it) }
        // The last page that the packing holds, damaged near its end: the runs before it still read.
        val bytes = manual.copyOf()
        for (i in bytes.size - 9_000 until bytes.size - 8_000) bytes[i] = 0x55
        val damaged = ChmFile(bytes)
        val same = whole.count { (name, data) -> damaged.read(name).contentEquals(data) }
        assertTrue(same in whole.size / 2 until whole.size, "$same of ${whole.size} files read")
    }
}
