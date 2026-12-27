package io.github.yuroyami.kitepdf

import io.github.yuroyami.archivekodec.Codecs
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.compression.Zlib
import io.github.yuroyami.kitepdf.crypto.Aes
import io.github.yuroyami.kitepdf.crypto.CipherSource
import io.github.yuroyami.kitepdf.crypto.Md5
import io.github.yuroyami.kitepdf.crypto.Rc4
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfCompression
import io.github.yuroyami.kitepdf.writer.PdfEditor
import io.github.yuroyami.kitepdf.writer.PdfSaveOptions
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An attachment goes to its target, and into a PDF, a piece at a time (#1440). */
@OptIn(KiteRawApi::class)
class AttachmentStreamTest {

    private val random = Random(5)
    private val file = ByteArray(200_000) { (it % 251 * (it / 1000)).toByte() }

    private class Memory(val bytes: ByteArray, val piece: Int = Int.MAX_VALUE) : KiteByteSource {
        override val size: Long get() = bytes.size.toLong()
        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= size) return -1
            val n = minOf(length, piece, bytes.size - position.toInt())
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }

    private fun PdfAttachment.copied(): Pair<ByteArray, PdfAttachmentCopy> {
        val out = ByteArrayBuilder(1024)
        val copy = writeTo { bytes, offset, length -> out.append(bytes, offset, length) }
        assertEquals(out.size().toLong(), copy.size)
        return out.toByteArray() to copy
    }

    /** A PDF whose attachment has the raw bytes [raw] and [entries] in its dictionary. */
    private fun pdf(raw: ByteArray, entries: String, checksum: ByteArray? = Md5.hash(file)): ByteArray {
        val out = ByteArrayBuilder(raw.size + 1000)
        val offsets = ArrayList<Int>()
        fun obj(text: String, body: ByteArray? = null) {
            offsets += out.size()
            out.append("${offsets.size} 0 obj\n$text\n".encodeToByteArray())
            if (body != null) { out.append("stream\n".encodeToByteArray()); out.append(body); out.append("\nendstream\n".encodeToByteArray()) }
            out.append("endobj\n".encodeToByteArray())
        }
        out.append("%PDF-1.7\n".encodeToByteArray())
        obj("<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles << /Names [(a.bin) 4 0 R] >> >> >>")
        obj("<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>")
        obj("<< /Type /Filespec /F (a.bin) /EF << /F 5 0 R >> >>")
        val sum = checksum?.joinToString("", "/CheckSum <", ">") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }.orEmpty()
        obj("<< /Type /EmbeddedFile $entries /Params << /Size ${file.size} $sum >> /Length ${raw.size} >>", raw)
        val xref = out.size()
        out.append("xref\n0 6\n0000000000 65535 f \n".encodeToByteArray())
        for (at in offsets) out.append("${at.toString().padStart(10, '0')} 00000 n \n".encodeToByteArray())
        out.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n".encodeToByteArray())
        return out.toByteArray()
    }

    /** The document of [bytes] from an array and from a source. */
    private fun opened(bytes: ByteArray, password: String = ""): List<PdfDocument> =
        listOf(PdfDocument.open(bytes, password), PdfDocument.open(Memory(bytes), password))

    @Test
    fun each_filter_gives_the_whole_file() {
        val hex = file.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } + ">"
        val flate = Zlib.encode(file)
        val cases = listOf(
            "no filter" to pdf(file, ""),
            "Flate" to pdf(flate, "/Filter /FlateDecode"),
            "Flate with bytes after it" to pdf(flate + byteArrayOf(13, 10, 7, 7, 7), "/Filter [/FlateDecode]"),
            "Flate without its checksum" to pdf(flate.copyOf(flate.size - 4), "/Filter /Fl"),
            "Brotli" to pdf(Codecs.BROTLI.compress(file), "/Filter /BrotliDecode"),
            "hex" to pdf(hex.encodeToByteArray(), "/Filter /ASCIIHexDecode"),
            "two filters" to pdf(Zlib.encode(hex.encodeToByteArray()), "/Filter [/FlateDecode /AHx]"),
        )
        for ((what, bytes) in cases) for (doc in opened(bytes)) {
            val attachment = doc.attachments.single()
            val (copy, result) = attachment.copied()
            assertContentEquals(file, copy, what)
            assertTrue(result.isComplete, what)
            assertEquals(true, result.checksumMatches, what)
            assertContentEquals(file, attachment.bytes, what)
        }
    }

    @Test
    fun damage_gives_the_readable_part_and_says_so() {
        val flate = Zlib.encode(file)
        for ((what, raw, entries) in listOf(
            Triple("cut Flate", flate.copyOf(flate.size / 2), "/Filter /FlateDecode"),
            Triple("cut Brotli", Codecs.BROTLI.compress(file).let { it.copyOf(it.size / 2) }, "/Filter /BrotliDecode"),
        )) for (doc in opened(pdf(raw, entries))) {
            val attachment = doc.attachments.single()
            val (copy, result) = attachment.copied()
            assertContentEquals(attachment.bytes, copy, what)
            assertTrue(copy.isNotEmpty() && copy.size < file.size, "$what: ${copy.size}")
            assertContentEquals(file.copyOf(copy.size), copy, what)
            assertFalse(result.isComplete, what)
            assertEquals(false, result.checksumMatches, what)
        }
        val other = PdfDocument.open(pdf(file, "", checksum = ByteArray(16))).attachments.single().copied().second
        assertTrue(other.isComplete)
        assertEquals(false, other.checksumMatches)
        assertNull(PdfDocument.open(pdf(file, "", checksum = null)).attachments.single().copied().second.checksumMatches)
    }

    @Test
    fun what_the_target_throws_reaches_the_caller() {
        class Full : Exception()
        for (entries in listOf("" to file, "/Filter /FlateDecode" to Zlib.encode(file), "/Filter /BrotliDecode" to Codecs.BROTLI.compress(file))) {
            var taken = 0L
            assertFailsWith<Full> {
                PdfDocument.open(pdf(entries.second, entries.first)).attachments.single().writeTo { _, _, length ->
                    taken += length
                    if (taken > 100_000) throw Full()
                }
            }
        }
    }

    @Test
    fun the_ciphers_give_the_same_in_pieces() {
        val iv = random.nextBytes(16)
        for (size in listOf(0, 1, 15, 16, 17, 31, 32, 33, 65_535, 65_536, 65_537, 65_552, 150_000)) for (piece in listOf(Int.MAX_VALUE, 7919)) {
            val data = random.nextBytes(size)
            fun all(source: KiteByteSource): ByteArray {
                val out = ByteArray(source.size.toInt())
                var at = 0
                while (at < out.size) at += source.read(at.toLong(), out, at, out.size - at).also { assertTrue(it > 0) }
                assertEquals(-1, source.read(source.size, ByteArray(1), 0, 1))
                return out
            }
            for (key in listOf(random.nextBytes(16), random.nextBytes(32))) {
                val sealed = Aes.encryptCbc(key, iv, data)
                assertContentEquals(sealed, all(CipherSource.aesEncrypted(key, iv, Memory(data, piece))), "$size")
                assertContentEquals(data, all(CipherSource.aesDecrypted(key, Memory(sealed, piece))), "$size")
                // A line end that counts as data, and data whose last byte counts no padding.
                assertContentEquals(data, all(CipherSource.aesDecrypted(key, Memory(sealed + 10, piece))), "$size")
                assertContentEquals(Aes.decryptCbc(key, data), all(CipherSource.aesDecrypted(key, Memory(data, piece))), "$size")
            }
            val key = random.nextBytes(10)
            assertContentEquals(Rc4.process(key, data), all(CipherSource.rc4(key, Memory(data, piece))), "$size")
        }
        val source = CipherSource.rc4(byteArrayOf(1, 2, 3, 4, 5), Memory(file))
        val whole = Rc4.process(byteArrayOf(1, 2, 3, 4, 5), file)
        for (at in listOf(150_000, 3, 70_000)) {
            val out = ByteArray(1)
            source.read(at.toLong(), out, 0, 1)
            assertEquals(whole[at], out[0], "a read that goes back")
        }
    }

    private fun page() = PdfBuilder().page(200.0, 200.0) {}.build()

    private fun PdfEditor.saves(): List<ByteArray> {
        fun taken(save: ((ByteArray, Int, Int) -> Unit) -> Unit): ByteArray =
            ByteArrayBuilder(1024).also { out -> save { bytes, offset, length -> out.append(bytes, offset, length) } }.toByteArray()
        val modern = PdfSaveOptions(PdfCompression.Flate, useObjectStreams = true)
        val pairs = listOf(
            saveIncremental() to taken { saveIncremental(it) },
            saveRewritten(PdfSaveOptions()) to taken { saveRewritten(PdfSaveOptions(), it) },
            saveRewritten(modern) to taken { saveRewritten(modern, it) },
        )
        for ((array, pieces) in pairs) assertContentEquals(array, pieces)
        return pairs.map { it.second }
    }

    @Test
    fun a_file_from_a_source_reads_back_from_every_save() {
        for (piece in listOf(Int.MAX_VALUE, 1000)) {
            val editor = PdfDocument.open(page()).edit()
            editor.setAttachment("film.mp4", Memory(file, piece), mimeType = "video/mp4", description = "A film", relationship = "Data")
            for (saved in editor.saves()) for (doc in opened(saved)) {
                val attachment = doc.attachments.single()
                assertEquals("film.mp4", attachment.name)
                assertEquals("video/mp4", attachment.mimeType)
                assertEquals("A film", attachment.description)
                assertEquals(file.size.toLong(), attachment.size)
                val (copy, result) = attachment.copied()
                assertContentEquals(file, copy)
                assertTrue(result.isComplete)
                assertEquals(true, result.checksumMatches)
            }
        }
        val empty = PdfDocument.open(page()).edit().apply { setAttachment("empty", Memory(ByteArray(0))) }
        for (saved in empty.saves()) for (doc in opened(saved)) {
            val result = doc.attachments.single().copied().second
            assertEquals(0L, result.size)
            assertTrue(result.isComplete)
        }
    }

    @Test
    fun a_file_from_a_source_goes_into_an_encrypted_pdf() {
        val editor = PdfDocument.open(page()).edit()
        editor.setAttachment("film.mp4", Memory(file, 5000))
        editor.encrypt("user", "owner", random = Random(3))
        val out = ByteArrayBuilder(1024)
        editor.saveRewritten(PdfSaveOptions()) { bytes, offset, length -> out.append(bytes, offset, length) }
        val saved = out.toByteArray()
        for (doc in opened(saved, "user")) {
            val (copy, result) = doc.attachments.single().copied()
            assertContentEquals(file, copy)
            assertTrue(result.isComplete)
            assertEquals(true, result.checksumMatches)
            // Another one goes in with an update, under the key of the file.
            val more = ByteArrayBuilder(1024)
            doc.edit(Random(9)).apply { setAttachment("b.bin", Memory(file.copyOf(70_000))) }.saveIncremental { bytes, offset, length -> more.append(bytes, offset, length) }
            val both = PdfDocument.open(more.toByteArray(), "user").attachments.associateBy { it.name }
            assertContentEquals(file, both.getValue("film.mp4").copied().first)
            assertContentEquals(file.copyOf(70_000), both.getValue("b.bin").copied().first)
        }
        val locked = PdfDocument.open(saved, "wrong", allowInvalidPassword = true)
        for (attachment in locked.attachments) assertFailsWith<KiteWrongPasswordException> { attachment.writeTo { _, _, _ -> } }
    }

    @Test
    fun a_source_that_gets_shorter_stops_the_save() {
        var size = file.size.toLong()
        val shrinking = object : KiteByteSource {
            override val size: Long get() = file.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int =
                if (position >= size) -1 else Memory(file).read(position, into, offset, minOf(length.toLong(), size - position).toInt())
        }
        val editor = PdfDocument.open(page()).edit().apply { setAttachment("a", shrinking) }
        size = 1000
        assertFailsWith<io.github.yuroyami.kitepdf.core.PdfFormatException> { editor.saveIncremental { _, _, _ -> } }
    }

    @Test
    fun a_file_that_no_filter_reads_says_that_it_is_not_complete() {
        for ((raw, entries) in listOf(
            byteArrayOf(1, 2, 3, 4) to "/Filter /FlateDecode", ByteArray(0) to "/Filter /FlateDecode",
            byteArrayOf(1, 2, 3, 4) to "/Filter /FooDecode", byteArrayOf(1, 2, 3, 4) to "/Filter /DCTDecode", byteArrayOf(1, 2, 3, 4) to "/Filter (x)",
        )) {
            val attachment = PdfDocument.open(pdf(raw, entries)).attachments.single()
            val (written, copy) = attachment.copied()
            assertFalse(copy.isComplete, "$entries ${raw.size}")
            assertContentEquals(attachment.bytes, written, "$entries ${raw.size}")
        }
        // What the sink throws still reaches the caller.
        assertFailsWith<IllegalStateException> { PdfDocument.open(pdf(file, "")).attachments.single().writeTo { _, _, _ -> error("full") } }
    }
}
