package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The object number in the header of an object stream decides, not the index of the cross-reference stream (ISO 32000-1, 7.5.7; #1160). */
@OptIn(KiteRawApi::class)
class ObjectStreamIndexTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    private val font = "/Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>"

    /** Object 1 is the object stream with members 2 to 5, objects 6 and 7 the page contents, and 8 the cross-reference stream. */
    private fun pdf(
        members: List<Pair<Int, String>> = listOf(
            2 to "<< /Type /Catalog /Pages 3 0 R >>",
            3 to "<< /Type /Pages /Kids [4 0 R 5 0 R] /Count 2 >>",
            4 to "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 200 200] $font /Contents 6 0 R >>",
            5 to "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 200 200] $font /Contents 7 0 R >>",
        ),
        extraEntry: Boolean = false,
        index: (Int) -> Int,
    ): ByteArray {
        var at = 0
        val header = members.joinToString(" ", postfix = " ") { (n, m) -> "$n $at".also { at += m.length + 1 } }
        val body = header + members.joinToString("\n") { it.second } + "\n"
        val sb = StringBuilder("%PDF-1.5\n")
        val rows = ArrayList<Triple<Int, Int, Int>>()
        rows.add(Triple(0, 0, 0))
        fun stream(number: Int, dict: String, data: String) {
            rows.add(Triple(1, sb.length, 0))
            sb.append("$number 0 obj\n<< $dict /Length ${data.length} >>\nstream\n$data\nendstream\nendobj\n")
        }
        stream(1, "/Type /ObjStm /N ${members.size} /First ${header.length}", body)
        for (n in 2..5) rows.add(Triple(2, 1, index(n - 2)))
        stream(6, "", "BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET")
        stream(7, "", "BT /F1 12 Tf 20 100 Td (PAGE2) Tj ET")
        val xref = sb.length
        rows.add(Triple(1, xref, 0))
        if (extraEntry) rows.add(Triple(2, 1, 0))
        val table = rows.joinToString("") { (a, b, c) -> a.toString(16).padStart(2, '0') + b.toString(16).padStart(4, '0') + c.toString(16).padStart(4, '0') }
        sb.append("8 0 obj\n<< /Type /XRef /Size ${rows.size} /W [1 2 2] /Root 2 0 R /Filter /ASCIIHexDecode /Length ${table.length} >>\nstream\n$table\nendstream\nendobj\nstartxref\n$xref\n%%EOF\n")
        return sb.toString().encodeToByteArray()
    }

    @Test
    fun every_wrong_index_gives_both_pages_in_order() {
        val cases = mapOf<String, (Int) -> Int>(
            "right" to { it },
            "0 everywhere" to { 0 },
            "pages swapped" to { if (it >= 2) 5 - it else it },
            "counted from 1" to { it + 1 },
            "65535 everywhere" to { 65535 },
        )
        for ((what, index) in cases) {
            val warned = ArrayList<String>()
            KiteWarnings.sink = { warned.add(it) }
            val doc = PdfDocument.open(pdf(index = index))
            assertEquals(listOf("PAGE1", "PAGE2"), doc.pages.map { it.extractText().trim() }, what)
            assertFalse(doc.isRepaired, what)
            assertEquals(if (what == "right") 0 else 1, warned.size, "$what: $warned")
        }
    }

    @Test
    fun an_object_that_the_stream_does_not_hold_is_null() {
        val doc = PdfDocument.open(pdf(extraEntry = true) { it })
        assertNull(doc.resolve(PdfReference(9, 0)))
        assertEquals(2, doc.pages.size)
    }

    @Test
    fun of_two_members_with_one_number_the_index_picks() {
        val page = "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 200 200] $font /Contents"
        val members = listOf(
            2 to "<< /Type /Catalog /Pages 3 0 R >>",
            3 to "<< /Type /Pages /Kids [4 0 R 5 0 R] /Count 2 >>",
            4 to "$page 6 0 R >>",
            5 to "$page 6 0 R /First true >>",
            5 to "$page 7 0 R >>",
        )
        fun fifth(index: Int) = PdfDocument.open(pdf(members) { if (it == 3) index else it }).resolve(PdfReference(5, 0)) as PdfDictionary
        assertEquals(false, "First" in fifth(4))
        assertEquals(true, "First" in fifth(3))
        assertEquals(true, "First" in fifth(0))
    }
}
