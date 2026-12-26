package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.JpegEncodeOptions
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitepdf.EncryptedPdf
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.TestPdf
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [PdfSaveOptions]: the smallest file (#1445), JPEG images packed again (#1455) and Brotli streams (#1443). */
class PackedSaveTest {

    private val content = (0 until 60).joinToString("\n") { "BT /F1 12 Tf 20 ${10 + it * 3} Td (Line $it of the page) Tj ET" }.encodeToByteArray()

    private fun hex(data: ByteArray) = (EncryptedPdf.hex(data) + ">").encodeToByteArray()

    /** Rows of ten bytes under PNG Up, the first as it is. */
    private fun up(data: ByteArray): ByteArray = data.toList().chunked(10).let { rows ->
        rows.flatMapIndexed { r, row -> listOf<Byte>(2) + row.mapIndexed { c, b -> (b - (if (r > 0) rows[r - 1][c] else 0)).toByte() } }.toByteArray()
    }

    private val jpeg: ByteArray by lazy {
        val pixels = IntArray(96 * 64) { i ->
            val x = i % 96
            val y = i / 96
            fun channel(c: Int) = (x * c + y * y / 3 + (x * y) % 23) and 0xFF
            (0xFF shl 24) or (channel(1) shl 16) or (channel(2) shl 8) or channel(3)
        }
        ImageKodec.encodeJpeg(KiteBitmap(96, 64, pixels), JpegEncodeOptions { quality = 85 })
    }

    /** A document whose catalog names [streams] as `/S1`, `/S2` and so on, which a rewrite keeps. */
    private fun document(streams: List<TestPdf.Stream>, catalog: String = ""): ByteArray = TestPdf.onePage(
        "", catalogEntries = streams.indices.joinToString(" ") { "/S${it + 1} ${it + 5} 0 R" } + " " + catalog, extra = streams,
    )

    private fun saved(pdf: ByteArray, options: PdfSaveOptions): Pair<PdfDocument, List<PdfStream>> {
        val doc = PdfDocument.open(PdfDocument.open(pdf).edit().saveRewritten(options))
        val streams = generateSequence(1) { it + 1 }.map { doc.catalog["S$it"] }.takeWhile { it != null }.map { doc.resolve(it as PdfReference) as PdfStream }.toList()
        return doc to streams
    }

    private fun filters(stream: PdfStream): List<String> = when (val filter = stream.dict["Filter"]) {
        is PdfName -> listOf(filter.value)
        is PdfArray -> filter.map { (it as PdfName).value }
        else -> emptyList()
    }

    private fun byteStreams(): List<TestPdf.Stream> = listOf(
        TestPdf.Stream("", content),
        TestPdf.Stream("/Filter /FlateDecode", Zlib.encode(content)),
        TestPdf.Stream("/Filter /ASCIIHexDecode", hex(content)),
        TestPdf.Stream("/Filter [/ASCIIHexDecode /FlateDecode]", hex(Zlib.encode(content))),
        // Runs of one byte each: the length byte 0, then the byte. 128 ends the data.
        TestPdf.Stream("/Filter /RL", content.flatMap { listOf(0, it) }.toByteArray() + byteArrayOf(-128)),
        TestPdf.Stream("/Filter /FlateDecode /DecodeParms << /Predictor 12 /Columns 10 /Mine true >>", Zlib.encode(up(content))),
        TestPdf.Stream("/Filter [/FlateDecode /ASCIIHexDecode] /DecodeParms [<< /Predictor 12 /Columns 10 >> null]", Zlib.encode(up(hex(content).copyOf(content.size * 2)))),
    )

    @Test
    fun every_byte_filter_becomes_flate() {
        val original = byteStreams()
        val (_, streams) = saved(document(original), PdfSaveOptions(PdfCompression.Flate))
        assertEquals(original.size, streams.size)
        for ((i, stream) in streams.withIndex()) {
            assertEquals(listOf("FlateDecode"), filters(stream), "stream $i")
            assertContentEquals(content, FilterChain.decode(stream), "stream $i")
            assertTrue(stream.rawBytes.size <= original[i].data.size, "stream $i")
        }
        // The rows keep the predictor of their last filter, and nothing else of its parameters.
        assertEquals(setOf("Predictor", "Columns"), streams[5].dict.getDict("DecodeParms")!!.keys)
        assertNull(streams[6].dict["DecodeParms"])
    }

    @Test
    fun brotli_is_named_in_the_file_and_never_on_its_own() {
        val pdf = document(byteStreams(), "/Extensions << /ADBE << /BaseVersion /1.7 /ExtensionLevel 3 >> /PDFa << /BaseVersion /2.0 /ExtensionLevel 7 >> >>")
        for (packed in listOf(PdfSaveOptions(PdfCompression.Brotli), PdfSaveOptions(PdfCompression.Brotli, useObjectStreams = false))) {
            val (doc, streams) = saved(pdf, packed)
            for ((i, stream) in streams.withIndex()) {
                assertEquals(listOf("BrotliDecode"), filters(stream), "stream $i")
                assertContentEquals(content, FilterChain.decode(stream), "stream $i")
            }
            assertEquals("2.0", doc.version)
            val extensions = doc.catalog.getDict("Extensions", doc)!!
            assertEquals(3L, extensions.getDict("ADBE")!!.getInt("ExtensionLevel"))
            val (other, brotli) = (extensions["PDFa"] as PdfArray).map { it as PdfDictionary }
            assertEquals(7L, other.getInt("ExtensionLevel"))
            assertEquals("2.0", brotli.getName("BaseVersion"))
            assertEquals(1L, brotli.getInt("ExtensionLevel"))
            assertTrue((brotli["URL"] as PdfString).bytes.decodeToString().endsWith("/extension-brotli/"))

            // A second save names the extension once.
            val again = PdfDocument.open(doc.edit().saveRewritten(packed))
            assertEquals(2, (again.catalog.getDict("Extensions", again)!!["PDFa"] as PdfArray).size)
        }
        for (options in listOf(PdfSaveOptions(), PdfSaveOptions(PdfCompression.Flate, PdfJpegPacking.Progressive))) {
            val bytes = PdfDocument.open(document(byteStreams())).edit().saveRewritten(options)
            assertTrue("BrotliDecode" !in bytes.decodeToString() && "/Extensions" !in bytes.decodeToString())
        }
    }

    @Test
    fun object_streams_come_with_the_compression() {
        val pdf = document(byteStreams())
        for ((options, packed) in listOf(
            PdfSaveOptions() to false,
            PdfSaveOptions(PdfCompression.Flate) to true,
            PdfSaveOptions(PdfCompression.Brotli) to true,
            PdfSaveOptions(PdfCompression.Flate, useObjectStreams = false) to false,
        )) {
            assertEquals(packed, "/ObjStm" in PdfDocument.open(pdf).edit().saveRewritten(options).decodeToString())
        }
    }

    @Test
    fun the_defaults_write_what_a_plain_save_writes() {
        val pdf = document(byteStreams() + TestPdf.Stream("/Filter /DCTDecode", jpeg))
        assertContentEquals(PdfDocument.open(pdf).edit().saveRewritten(), PdfDocument.open(pdf).edit().saveRewritten(PdfSaveOptions()))
    }

    @Test
    fun what_must_not_change_keeps_its_bytes() {
        val whole = Zlib.encode(content)
        val random = kotlin.random.Random(5).nextBytes(500)
        val original = listOf(
            "a damaged stream" to TestPdf.Stream("/Filter /FlateDecode", whole.copyOf(whole.size / 2)),
            "a damaged ASCII stream" to TestPdf.Stream("/Filter /ASCIIHexDecode", hex(content).also { it[400] = '!'.code.toByte() }),
            "a filter of the future" to TestPdf.Stream("/Filter /ZstdDecode", content),
            "metadata in clear" to TestPdf.Stream("/Type /Metadata /Subtype /XML", content),
            "the data of another file" to TestPdf.Stream("/F (data.bin)", content),
            "data that does not compress" to TestPdf.Stream("", random),
            "a JPEG" to TestPdf.Stream("/Filter /DCTDecode", jpeg),
        )
        for (compression in listOf(PdfCompression.Flate, PdfCompression.Brotli)) {
            val (_, streams) = saved(document(original.map { it.second }), PdfSaveOptions(compression))
            for ((i, stream) in streams.withIndex()) {
                assertContentEquals(original[i].second.data, stream.rawBytes, original[i].first)
                assertEquals("/Filter" in original[i].second.dict, stream.dict["Filter"] != null, original[i].first)
            }
        }
    }

    @Test
    fun a_jpeg_gets_smaller_and_keeps_its_pixels() {
        val pixels = ImageKodec.decode(jpeg).argb
        val original = listOf(
            TestPdf.Stream("/Type /XObject /Subtype /Image /Filter /DCTDecode /DecodeParms << /ColorTransform 1 >>", jpeg),
            TestPdf.Stream("/Type /XObject /Subtype /Image /Filter [/ASCIIHexDecode /DCTDecode] /DecodeParms [null << /ColorTransform 1 >>]", hex(jpeg)),
            TestPdf.Stream("/Type /XObject /Subtype /Image /Filter [/FlateDecode /DCTDecode]", Zlib.encode(jpeg)),
        )
        val sizes = listOf(PdfJpegPacking.Baseline, PdfJpegPacking.Progressive).map { packing ->
            for (compression in PdfCompression.entries) {
                val (_, streams) = saved(document(original), PdfSaveOptions(compression, packing))
                for ((i, stream) in streams.withIndex()) {
                    assertEquals("DCTDecode", filters(stream).last(), "image $i")
                    val bytes = FilterChain.decodeToTerminal(stream).bytes
                    assertTrue(bytes.size < jpeg.size && stream.rawBytes.size < original[i].data.size, "image $i: ${jpeg.size} -> ${bytes.size}")
                    assertContentEquals(pixels, ImageKodec.decode(bytes).argb, "image $i")
                }
                assertEquals(1L, streams[0].dict.getDict("DecodeParms")!!.getInt("ColorTransform"))
                assertEquals(1L, streams[1].dict.getDict("DecodeParms")!!.getInt("ColorTransform"))
            }
            saved(document(original), PdfSaveOptions(jpegs = packing)).second[0].rawBytes.size
        }
        assertTrue(sizes[1] <= sizes[0], "$sizes")
    }

    @Test
    fun a_damaged_jpeg_keeps_its_bytes() {
        val cut = jpeg.copyOf(jpeg.size * 2 / 3)
        val broken = jpeg.copyOf().also { for (i in jpeg.size / 2 until jpeg.size / 2 + 40) it[i] = -1 }
        val none = "not a JPEG".encodeToByteArray()
        val original = listOf(cut, broken, none)
        for (packing in PdfJpegPacking.entries) {
            val (_, streams) = saved(document(original.map { TestPdf.Stream("/Filter /DCTDecode", it) }), PdfSaveOptions(jpegs = packing))
            for ((i, stream) in streams.withIndex()) assertContentEquals(original[i], stream.rawBytes, "image $i")
        }
    }

    @Test
    fun an_encrypted_document_packs_and_stays_encrypted() {
        val source = PdfDocument.open(document(byteStreams() + TestPdf.Stream("/Filter /DCTDecode", jpeg)))
        val encrypted = source.edit().apply { encrypt("secret", "owner", random = kotlin.random.Random(1)) }.saveRewritten()
        for (compression in PdfCompression.entries) {
            val doc = PdfDocument.open(encrypted, "secret")
            val packed = doc.edit(kotlin.random.Random(2)).saveRewritten(PdfSaveOptions(compression, PdfJpegPacking.Baseline))
            assertTrue(packed.size < encrypted.size)
            assertTrue(PdfDocument.open(packed, "secret").let { it.resolve(it.catalog["S1"] as PdfReference) as PdfStream }.let(FilterChain::decode).contentEquals(content))
            val open = PdfDocument.open(doc.edit(kotlin.random.Random(2)).saveRewritten(PdfSaveOptions(compression, keepEncryption = false)))
            assertNull(open.trailer["Encrypt"])
        }
    }
}
