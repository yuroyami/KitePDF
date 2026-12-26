package io.github.yuroyami.kitepdf.core.filters

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.archivekodec.codec.brotli.BrotliOptions
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.compression.Brotli
import io.github.yuroyami.kitepdf.core.compression.BrotliSalvage
import io.github.yuroyami.kitepdf.core.compression.InflateException
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `/BrotliDecode`, the extension of the PDF Association, and what a damaged stream keeps (#1443). */
class BrotliFilterTest {

    @AfterTest
    fun tearDown() {
        KiteWarnings.sink = null
    }

    /** What the `brotli` 1.2.1 of Google made of [referenceText] at quality 11. It takes many words from the static dictionary. */
    private val reference = "1b3501e01c09362e718fc5b9451643a9ed6cad924cd26d6cfa856836ca970f9904518081ffd981436b45d696d0ef2596d8099e7a88d7159d546ad050006db8dfa8889b343658886bd5b733522985aa35d8e94896bc9631d2446ed9f7f27059ec005a07f839482a8561cfa15194bc0d8085cd64589f40".chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val referenceText = (
        "The government of the United States and the development of the international community. " +
            "It is said that all of the information should be available to the public, because the history of the world is different from that of the other countries. " +
            "BT /F1 12 Tf 72 720 Td (For example, this is the first time.) Tj ET\n"
        ).encodeToByteArray()

    /** Text of a page, with words of the dictionary, numbers that differ, and a part that does not compress. */
    private val text: ByteArray = buildString {
        val random = Random(7)
        for (i in 0 until 400) {
            append("BT /F1 ").append(random.nextInt(1000)).append(" Tf 72 ").append(random.nextInt(9999)).append(" Td (The Development of the ")
            append(listOf("Government", "international", "UNIVERSITY", "information, and", "<a href=\"http://")[random.nextInt(5)]).append(") Tj ET\n")
        }
    }.encodeToByteArray() + Random(3).nextBytes(3000)

    private fun brotli(data: ByteArray, quality: Int = 11, window: Int? = null, large: Boolean = false): ByteArray =
        Codecs.BROTLI.compress(data, BrotliOptions { this.quality = quality; this.window = window; largeWindow = large })

    private fun decode(data: ByteArray, vararg parms: Pair<String, Int>): ByteArray = FilterChain.decode(
        PdfStream(
            PdfDictionary(
                mapOf(
                    "Filter" to PdfName("BrotliDecode"),
                    "DecodeParms" to PdfDictionary(parms.associate { (key, value) -> key to PdfInt(value.toLong()) }),
                ),
            ),
            data,
        ),
    )

    private fun salvage(data: ByteArray, cap: Int = Int.MAX_VALUE) = BrotliSalvage(data, cap).decode()

    @Test
    fun a_stream_of_the_reference_encoder_decodes() {
        assertContentEquals(referenceText, decode(reference))
        assertContentEquals(ByteArray(0), decode(brotli(ByteArray(0))))
    }

    @Test
    fun the_predictors_of_flate_work() {
        // Two rows of four, the second as the difference from the first (PNG Up), and TIFF predictor 2.
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 2, 3, 4, 5), decode(brotli(byteArrayOf(0, 1, 2, 3, 4, 2, 1, 1, 1, 1)), "Predictor" to 12, "Columns" to 4))
        assertContentEquals(byteArrayOf(1, 2, 3, 4), decode(brotli(byteArrayOf(1, 1, 1, 1)), "Predictor" to 2, "Columns" to 4))
    }

    @Test
    fun the_decoder_for_damaged_streams_reads_whole_ones_as_well() {
        assertContentEquals(referenceText, salvage(reference).also { assertNull(it.damage) }.bytes)
        for (quality in 0..11) for (window in listOf(10, 16, 22, null)) {
            val result = salvage(brotli(text, quality, window))
            assertNull(result.damage, "quality $quality, window $window")
            assertContentEquals(text, result.bytes, "quality $quality, window $window")
        }
        assertContentEquals(text, salvage(brotli(text, 9, 26, large = true)).bytes)
        assertContentEquals(text, decode(brotli(text, 9, 26, large = true)))
    }

    @Test
    fun a_cut_stream_keeps_the_part_before_the_cut() {
        val whole = brotli(text)
        var kept = 0
        for (length in 0 until whole.size step 97) {
            val result = Brotli.decode(whole.copyOf(length), Int.MAX_VALUE)
            assertNotNull(result.damage)
            assertTrue(result.bytes.size >= kept && result.bytes.contentEquals(text.copyOf(result.bytes.size)), "cut at $length")
            kept = result.bytes.size
        }
        // Only the last bytes of the input are missing, so only the last bytes of the output are.
        assertTrue(kept > text.size - 200, "$kept of ${text.size}")

        val warned = ArrayList<String>()
        KiteWarnings.sink = { warned.add(it) }
        assertTrue(decode(whole.copyOf(whole.size / 2)).size > 1000)
        assertTrue(warned.single().startsWith("filter: BrotliDecode: "), warned.toString())
    }

    @Test
    fun a_changed_byte_never_throws_and_keeps_what_stands_before_it() {
        val whole = brotli(text)
        val random = Random(11)
        repeat(60) {
            val at = random.nextInt(whole.size)
            val broken = whole.copyOf().also { it[at] = (it[at] + 1 + random.nextInt(255)).toByte() }
            val before = Brotli.decode(whole.copyOf(at), 1 shl 22).bytes
            val result = try {
                Brotli.decode(broken, 1 shl 22).bytes
            } catch (_: InflateException) {
                return@repeat // More than the cap, as with Flate.
            }
            assertTrue(result.size >= before.size && result.copyOf(before.size).contentEquals(before), "byte $at")
        }
    }

    @Test
    fun bytes_after_the_end_do_not_matter() {
        KiteWarnings.sink = { throw AssertionError(it) }
        assertContentEquals(text, decode(brotli(text) + "\r\n".encodeToByteArray()))
    }

    @Test
    fun the_output_limit_holds() {
        val zeros = brotli(ByteArray(1 shl 20))
        assertFailsWith<InflateException> { Brotli.decode(zeros, (1 shl 20) - 1) }
        assertEquals(1 shl 20, Brotli.decode(zeros, 1 shl 20).bytes.size)
        // The same for a stream that the second decoder reads.
        assertFailsWith<InflateException> { Brotli.decode(zeros + 1, (1 shl 20) - 1) }
        assertEquals(1 shl 20, Brotli.decode(zeros + 1, 1 shl 20).bytes.size)
    }

    @Test
    fun unwrap_takes_the_byte_filters_off_and_refuses_damage() {
        fun stream(data: ByteArray, filters: List<String>, vararg params: PdfDictionary?) = PdfStream(
            PdfDictionary(mapOf("Filter" to PdfArray(filters.map { PdfName(it) }), "DecodeParms" to PdfArray(params.map { it ?: PdfNull }))),
            data,
        )
        val hex = (text.joinToString("") { it.toUByte().toString(16).padStart(2, '0') } + ">").encodeToByteArray()
        assertContentEquals(text, assertNotNull(FilterChain.unwrap(stream(brotli(hex), listOf("BrotliDecode", "ASCIIHexDecode")))).bytes)

        // The last filter keeps its predictor, without the parameters that are only for the filter.
        val up = PdfDictionary(mapOf("Predictor" to PdfInt(12), "Columns" to PdfInt(4), "EarlyChange" to PdfInt(0)))
        val predicted = assertNotNull(FilterChain.unwrap(stream(brotli(text), listOf("BrotliDecode"), up)))
        assertContentEquals(text, predicted.bytes)
        assertEquals(setOf("Predictor", "Columns"), predicted.predictor?.map?.keys)

        // The filter of an image stays, with its parameters.
        val image = PdfDictionary(mapOf("ColorTransform" to PdfInt(0)))
        val jpeg = assertNotNull(FilterChain.unwrap(stream(brotli(text), listOf("BrotliDecode", "DCTDecode"), null, image)))
        assertEquals(listOf("DCTDecode"), jpeg.filters)
        assertEquals(listOf<PdfDictionary?>(image), jpeg.filterParams)
        assertContentEquals(text, jpeg.bytes)

        KiteWarnings.sink = { throw AssertionError(it) }
        val whole = brotli(text)
        assertNull(FilterChain.unwrap(stream(whole.copyOf(whole.size / 2), listOf("BrotliDecode"))))
        assertNull(FilterChain.unwrap(stream("41 4! >".encodeToByteArray(), listOf("ASCIIHexDecode"))))
        for (name in listOf("Crypt", "ZstdDecode")) assertNull(FilterChain.unwrap(stream(whole, listOf(name))), name)
    }
}
