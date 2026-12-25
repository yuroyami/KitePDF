package io.github.yuroyami.kitepdf.core.filters

import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** TIFF predictor 2 for samples that share a byte (ISO 32000-1, 7.4.4.3, Table 8; TIFF 6.0, section 14; #1299). */
class TiffPredictorTest {

    /** [rows] of samples of [bits] bits, each row packed from the high bit down and filled up to a byte. */
    private fun pack(rows: List<IntArray>, bits: Int): ByteArray = rows.fold(ByteArray(0)) { all, row ->
        val out = ByteArray((row.size * bits + 7) / 8)
        for ((i, v) in row.withIndex()) {
            val at = i * bits
            out[at / 8] = (out[at / 8].toInt() or (v shl (8 - bits - at % 8))).toByte()
        }
        all + out
    }

    private fun decode(data: ByteArray, colors: Int, columns: Int, bits: Int): ByteArray = FilterChain.decode(
        PdfStream(
            PdfDictionary(
                mapOf(
                    "Filter" to PdfName("FlateDecode"),
                    "DecodeParms" to PdfDictionary(
                        mapOf(
                            "Predictor" to PdfInt(2), "Colors" to PdfInt(colors.toLong()),
                            "Columns" to PdfInt(columns.toLong()), "BitsPerComponent" to PdfInt(bits.toLong()),
                        ),
                    ),
                ),
            ),
            Zlib.encode(data),
        ),
    )

    private fun differences(row: IntArray, colors: Int, bits: Int) =
        IntArray(row.size) { i -> (row[i] - if (i >= colors) row[i - colors] else 0) and ((1 shl bits) - 1) }

    @Test
    fun packed_samples_come_back() {
        val random = Random(1299)
        // Columns whose bits fill the last byte of a row, and some whose bits do not.
        for (bits in listOf(1, 2, 4)) for (colors in listOf(1, 3)) for (columns in listOf(8, 13, 1)) {
            val rows = List(3) { IntArray(columns * colors) { random.nextInt(1 shl bits) } }
            val packed = pack(rows, bits)
            val got = decode(pack(rows.map { differences(it, colors, bits) }, bits), colors, columns, bits)
            // The bits past the last sample of a row are not a part of the picture.
            val used = pack(rows.map { IntArray(it.size) { (1 shl bits) - 1 } }, bits)
            assertContentEquals(packed, ByteArray(got.size) { (got[it].toInt() and used[it].toInt()).toByte() }, "$bits bits, $colors colours, $columns columns")
        }
    }

    @Test
    fun a_short_last_row_decodes_as_far_as_it_goes() {
        val row = IntArray(16) { it }
        val data = pack(listOf(differences(row, 1, 4), differences(row, 1, 4)), 4)
        val whole = pack(listOf(row, row), 4)
        assertContentEquals(whole.copyOf(11), decode(data.copyOf(11), colors = 1, columns = 16, bits = 4))
    }

    @Test
    fun an_absurd_colour_count_costs_nothing() {
        val data = byteArrayOf(0x12, 0x34)
        assertContentEquals(data, decode(data, colors = Int.MAX_VALUE, columns = 1, bits = 4))
    }
}
