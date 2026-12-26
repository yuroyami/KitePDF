package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.filters.AsciiHexFilter
import io.github.yuroyami.kitepdf.core.filters.Ascii85Filter
import io.github.yuroyami.kitepdf.core.filters.RunLengthFilter
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** A damaged ASCII85, ASCIIHex, RunLength or LZW stream keeps what it holds before the damage (#1148). */
class DamagedFilterPageTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    private val content = "BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET\n".encodeToByteArray()

    private fun hex(data: ByteArray) = EncryptedPdf.hex(data).encodeToByteArray()

    private fun ascii85(data: ByteArray): ByteArray = data.toList().chunked(4).joinToString("") { group ->
        var n = 0L
        for (i in 0 until 4) n = n * 256 + ((group.getOrNull(i)?.toInt() ?: 0) and 0xFF)
        val digits = CharArray(5)
        for (i in 4 downTo 0) { digits[i] = '!' + (n % 85).toInt(); n /= 85 }
        digits.concatToString().take(group.size + 1)
    }.encodeToByteArray()

    /** Codes of 9 bits, MSB first: a clear, then each byte as itself, then [last]. */
    private fun lzw(data: ByteArray, last: Int): ByteArray {
        val codes = listOf(256) + data.map { it.toInt() } + last
        val bits = codes.joinToString("") { it.toString(2).padStart(9, '0') }
        return bits.chunked(8).map { it.padEnd(8, '0').toInt(2).toByte() }.toByteArray()
    }

    private fun assertPage(what: String, filter: String, data: ByteArray, warnings: Int = 1) {
        val pdf = TestPdf.build(EncryptedPdf.onePage + TestPdf.Stream("/Filter $filter", data))
        val warned = ArrayList<String>()
        KiteWarnings.sink = { warned.add(it) }
        assertEquals("PAGE1", PdfDocument.open(pdf).pages[0].extractText().trim(), what)
        assertEquals(warnings, warned.count { it.startsWith("filter: ") }, "$what: $warned")
    }

    @Test
    fun the_part_before_the_damage_draws_its_text() {
        val garbage = byteArrayOf(-1) + "more".encodeToByteArray()
        assertPage("ASCII85", "/ASCII85Decode", ascii85(content) + garbage)
        assertPage("ASCII85, z inside a group", "/ASCII85Decode", ascii85(content + ByteArray(3) { 32 }) + "!z".encodeToByteArray())
        assertPage("ASCIIHex", "/ASCIIHexDecode", hex(content) + garbage)
        val run = byteArrayOf((content.size - 1).toByte()) + content
        assertPage("RunLength", "/RunLengthDecode", run + byteArrayOf(20, 32, 32))
        assertPage("LZW, a code past the table", "/LZWDecode", lzw(content, 500))
        assertPage("LZW, whole", "/LZWDecode", lzw(content, 257), warnings = 0)
        assertPage("a chain", "[/ASCII85Decode /ASCIIHexDecode]", ascii85(hex(content) + "  ".encodeToByteArray()) + garbage)
    }

    @Test
    fun each_filter_gives_the_bytes_before_the_bad_one() {
        assertContentEquals(byteArrayOf(1, 2, 0x30), AsciiHexFilter.decode("01 02 3*45".encodeToByteArray(), null))
        assertContentEquals("abcdef".encodeToByteArray(), Ascii85Filter.decode(ascii85("abcdef".encodeToByteArray()) + "\u007F!!!!!".encodeToByteArray(), null))
        // Two rows of a picture whose third is cut.
        assertContentEquals(ByteArray(8) { 5 }, RunLengthFilter.decode(byteArrayOf(-3, 5, -3, 5, -3), null))
    }
}
