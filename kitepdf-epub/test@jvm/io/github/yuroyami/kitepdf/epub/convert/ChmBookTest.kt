package io.github.yuroyami.kitepdf.epub.convert

import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFormatException
import java.io.ByteArrayOutputStream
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

    /* ── what a review of #1448 found ────────────────────────────────── */

    private class Listed(val name: ByteArray, val data: ByteArray?, val isPacked: Boolean = false)

    /** A help file whose files are not packed. A file without data shares the bytes of the one before it. */
    private fun chm(lcid: Int, vararg files: Listed): ByteArray {
        val out = ByteArrayOutputStream()
        fun u32(v: Int) { for (i in 0..3) out.write(v ushr (8 * i)) }
        fun number(v: Int, to: ByteArrayOutputStream) {
            for (shift in listOf(28, 21, 14, 7)) if (v ushr shift != 0) to.write((v ushr shift and 0x7F) or 0x80)
            to.write(v and 0x7F)
        }
        val data = ByteArrayOutputStream()
        val list = ByteArrayOutputStream()
        var at = 0
        var size = 0
        for (f in files) {
            if (f.data != null) { at = data.size(); size = f.data.size; data.write(f.data) }
            number(f.name.size, list); list.write(f.name)
            number(if (f.isPacked) 1 else 0, list); number(at, list); number(size, list)
        }
        val chunk = 1 shl 16
        out.write("ITSF".encodeToByteArray()); u32(3); u32(0x60); u32(1); u32(0); u32(lcid)
        out.write(ByteArray(0x48 - 0x18)); u32(0x60); u32(0); u32(0x54 + chunk); u32(0); u32(0x60 + 0x54 + chunk); u32(0)
        out.write("ITSP".encodeToByteArray()); u32(1); u32(0x54); u32(10); u32(chunk)
        out.write(ByteArray(0x2C - 0x14)); u32(1); out.write(ByteArray(0x54 - 0x30))
        out.write("PMGL".encodeToByteArray()); u32(chunk - 0x14 - list.size()); u32(0); u32(-1); u32(-1)
        out.write(list.toByteArray()); out.write(ByteArray(chunk - 0x14 - list.size()))
        out.write(data.toByteArray())
        return out.toByteArray()
    }

    private fun file(name: String, text: String, charset: Charset = Charsets.UTF_8) = Listed("/$name".toByteArray(charset), text.toByteArray(charset))

    private fun page(body: String) = "<html><body>$body</body></html>"

    private fun entry(name: String, local: String) = "<li><object type=\"text/sitemap\"><param name=\"Name\" value=\"$name\"><param name=\"Local\" value=\"$local\"></object>"

    @Test
    fun names_and_text_read_in_the_code_page_of_the_file() {
        for ((lcid, charset, words) in listOf(
            Triple(0x419, "windows-1251", listOf("глава", "слово")), Triple(0x43F, "windows-1251", listOf("анықтама", "сөз").map { it.replace('қ', 'к').replace('ө', 'о') }),
            Triple(0x281A, "windows-1251", listOf("Здраво", "свете")), Triple(0x804, "GBK", listOf("帮助文件", "目录")), Triple(0x404, "Big5", listOf("說明檔案", "目錄")),
            Triple(0x411, "Shift_JIS", listOf("ヘルプ", "目次")), Triple(0x412, "EUC-KR", listOf("도움말", "차례")),
        )) {
            val set = Charset.forName(charset)
            val book = EpubDocument.openChm(chm(
                lcid, *words.map { file("$it.htm", page("<p>$it ${words[0]}.</p>"), set) }.toTypedArray(),
                file("toc.hhc", words.reversed().joinToString("", "<ul>", "</ul>") { entry(it, "$it.htm") }, set),
            ))
            assertEquals(words.reversed(), book.outline.map { it.title }, charset)
            assertEquals(words.reversed().joinToString(" ") { "$it ${words[0]}." }, book.text, charset)
        }
        val declared = page("<p>帮助</p>").replace("<body>", "<head><meta charset=\"gb2312\"></head><body>")
        assertEquals("帮助", EpubDocument.openChm(chm(0x409, file("a.htm", declared, Charset.forName("GBK")))).text)
    }

    @Test
    fun contents_in_a_folder_name_their_pages_from_the_root() {
        val book = EpubDocument.openChm(chm(0x409, file("a.htm", page("A")), file("b.htm", page("B")), file("toc/t.hhc", "<ul>${entry("Second", "b.htm")}${entry("First", "a.htm")}</ul>")))
        assertEquals(listOf("Second", "First"), book.outline.map { it.title })
        assertEquals("B A", book.text)
    }

    @Test
    fun deep_contents_keep_their_levels() {
        val levels = 40
        val hhc = (1..levels).joinToString("") { "<ul>" + entry("L$it", "a.htm") } + "</ul>".repeat(levels - 1) + entry("Last", "a.htm") + "</ul>"
        val book = EpubDocument.openChm(chm(0x409, file("a.htm", page("A")), file("t.hhc", hhc)))
        assertEquals(listOf("L1", "Last"), book.outline.map { it.title })
        assertEquals(levels, generateSequence(book.outline[0]) { it.children.firstOrNull() }.count())
    }

    @Test
    fun a_page_named_as_the_navigation_file_keeps_the_contents() {
        val book = EpubDocument.openChm(chm(0x409, file("nav.xhtml", page("Mine")), file("t.hhc", "<ul>${entry("Entry", "nav.xhtml")}</ul>")))
        assertEquals("Mine", book.text)
        assertEquals(listOf("Entry"), book.outline.map { it.title })
    }

    @Test
    fun links_keep_to_their_own_help_file() {
        val system = ByteArray(4) + byteArrayOf(6, 0, 4, 0) + "own\u0000".encodeToByteArray()
        val links = listOf("ms-its:other.chm::/b.htm", "ms-its:own.chm::/B.htm", "mk:@MSITStore:C:\\x\\OWN.chm::/b.htm")
        val zip = ZipReader(ChmBook.convert(chm(
            0x409, Listed("/#SYSTEM".encodeToByteArray(), system), file("b.htm", page("B")),
            file("a.htm", page(links.joinToString("") { "<a title=\"x > y\" href=\"$it\">l</a>" })),
        )))
        val hrefs = Regex("href=\"([^\"]*)\"").findAll(zip.readText("OEBPS/a.htm")!!).map { it.groupValues[1] }.toList()
        assertEquals(listOf(links[0], "b.htm", "b.htm"), hrefs)
    }

    @Test
    fun a_file_whose_packed_bytes_are_gone_says_so() {
        val bytes = manual.copyOf()
        // The packed files are the end of the file, from here on.
        for (i in 8_885 until bytes.size) bytes[i] = 0
        val e = assertFailsWith<EpubFormatException> { EpubDocument.openChm(bytes) }
        assertEquals(KiteFailureReason.Damaged, e.reason, e.message)
    }

    @Test
    fun hostile_files_end_soon() {
        val shared = arrayOf(file("p.htm", page("x".repeat(1 shl 20)))) + (1..200).map { Listed("/p$it.htm".encodeToByteArray(), null) }
        assertEquals(KiteFailureReason.TooLarge, assertFailsWith<EpubFormatException> { ChmBook.convert(chm(0x409, *shared)) }.reason)
        val inside = Listed("/::DataSpace/Storage/MSCompressed/ControlData".encodeToByteArray(), ByteArray(32), isPacked = true)
        val e = assertFailsWith<EpubFormatException> { ChmBook.convert(chm(0x409, inside, Listed("/a.htm".encodeToByteArray(), ByteArray(9), isPacked = true))) }
        assertTrue("StackOverflow" !in e.message.orEmpty(), e.message)
        val clock = System.nanoTime()
        for (text in listOf("<a", "<a b=\"", "<a b='", "<a \"x")) ChmBook.convert(chm(0x409, file("a.htm", text.repeat(300_000))))
        for (css in listOf("url(", "url(\"", "url( ", "url(" + " ".repeat(200_000) + "(x)}")) ChmBook.convert(chm(0x409, file("a.htm", page("A")), file("a.css", (if (css.length > 99) css else css.repeat(300_000)))))
        val seconds = (System.nanoTime() - clock) / 1e9
        assertTrue(seconds < 20, "eight long texts took $seconds s")
    }
}
