package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFileSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfSaveOptions
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** An attachment larger than the heap goes into a PDF and out of it, in a JVM of its own with 64 MiB (#1440). */
class LargeAttachmentTest {

    private fun child(step: String) {
        val log = File.createTempFile("kite-attachment", ".log")
        try {
            val java = File(System.getProperty("java.home"), "bin/java").path
            val process = ProcessBuilder(java, "-Xmx64m", "-cp", System.getProperty("java.class.path"), LargeAttachmentSteps::class.java.name, step)
                .redirectErrorStream(true).redirectOutput(log).start()
            if (!process.waitFor(20, TimeUnit.MINUTES)) { process.destroyForcibly(); throw AssertionError("$step did not end: ${log.readText()}") }
            println(log.readText())
            assertEquals(0, process.exitValue(), "$step: ${log.readText().take(3000)}")
        } finally {
            log.delete()
        }
    }

    @Test
    fun it_goes_in_and_out_in_the_clear(): Unit = child("clear")

    @Test
    fun it_goes_in_and_out_encrypted(): Unit = child("encrypted")

    /** The file has more bytes than KitePDF decodes into an array, so [PdfAttachment.bytes] cannot hold it. */
    @Test
    fun a_packed_file_of_more_than_512_MiB_comes_out_whole(): Unit = child("packed")
}

/** What the child JVM of [LargeAttachmentTest] runs. */
internal object LargeAttachmentSteps {

    /** Bytes made on the fly, a new block of noise for each MiB. */
    private class Noise(override val size: Long) : KiteByteSource {
        private var number = -1L
        private var block = ByteArray(0)
        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= size) return -1
            if (position / MIB != number) { number = position / MIB; block = Random(number).nextBytes(MIB) }
            val from = (position % MIB).toInt()
            val n = minOf(length.toLong(), (MIB - from).toLong(), size - position).toInt()
            block.copyInto(into, offset, from, from + n)
            return n
        }
    }

    private fun md5(source: KiteByteSource): String {
        val hash = MessageDigest.getInstance("MD5")
        val piece = ByteArray(1 shl 16)
        var at = 0L
        while (at < source.size) { val n = source.read(at, piece, 0, piece.size); hash.update(piece, 0, n); at += n }
        return hash.digest().toHexString()
    }

    private fun OutputStream.asSink() = KiteByteSink { bytes, offset, length -> write(bytes, offset, length) }

    private fun check(pdf: File, password: String, size: Long, md5: String) {
        println("${pdf.length()} bytes of PDF in a heap of ${Runtime.getRuntime().maxMemory()}")
        check(size > Runtime.getRuntime().maxMemory()) { "the file would fit the heap" }
        KiteFileSource(pdf).use { source ->
            val hash = MessageDigest.getInstance("MD5")
            val copy = PdfDocument.open(source, password).attachments.single().writeTo { bytes, offset, length -> hash.update(bytes, offset, length) }
            check(copy.size == size && copy.isComplete && copy.checksumMatches != false) { "${copy.size} of $size, ${copy.isComplete}, ${copy.checksumMatches}" }
            check(hash.digest().toHexString() == md5) { "another file" }
        }
    }

    @OptIn(KiteRawApi::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val pdf = File.createTempFile("kite-attachment", ".pdf")
        val raw = File.createTempFile("kite-attachment", ".bin")
        try {
            val editor = PdfDocument.open(PdfBuilder().page(200.0, 200.0) {}.build()).edit()
            if (args[0] == "packed") {
                val size = 600L * MIB
                val hash = MessageDigest.getInstance("MD5")
                val zeros = ByteArray(MIB)
                DeflaterOutputStream(raw.outputStream()).use { out -> repeat(600) { out.write(zeros); hash.update(zeros) } }
                editor.setAttachment("zeros.bin", byteArrayOf(1))
                val saved = editor.saveRewritten()
                val doc = PdfDocument.open(saved)
                val number = (1L..20L).first { ((doc.resolve(PdfReference(it, 0)) as? PdfStream)?.dict?.get("Type") as? PdfName)?.value == "EmbeddedFile" }
                val dict = mapOf("Type" to PdfName("EmbeddedFile"), "Filter" to PdfName("FlateDecode"), "Params" to PdfDictionary(mapOf("Size" to PdfInt(size))))
                doc.edit().apply { updateObject(PdfReference(number, 0), PdfStream(PdfDictionary(dict), raw.readBytes())) }
                    .let { update -> pdf.outputStream().buffered().use { update.saveIncremental(it.asSink()) } }
                check(pdf, "", size, hash.digest().toHexString())
                return
            }
            val file = Noise(200L * MIB + 5)
            editor.setAttachment("film.mp4", file)
            if (args[0] == "encrypted") {
                editor.encrypt("user", random = Random(1))
                pdf.outputStream().buffered().use { editor.saveRewritten(PdfSaveOptions(), it.asSink()) }
            } else {
                pdf.outputStream().buffered().use { editor.saveIncremental(it.asSink()) }
            }
            check(pdf, if (args[0] == "encrypted") "user" else "", file.size, md5(Noise(file.size)))
        } finally {
            pdf.delete()
            raw.delete()
        }
    }

    private const val MIB = 1 shl 20
}
