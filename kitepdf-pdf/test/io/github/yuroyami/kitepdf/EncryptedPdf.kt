package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.crypto.Aes
import io.github.yuroyami.kitepdf.crypto.Encryptor
import io.github.yuroyami.kitepdf.crypto.Md5
import io.github.yuroyami.kitepdf.crypto.Rc4
import io.github.yuroyami.kitepdf.writer.PdfObjectWriter
import kotlin.random.Random

/**
 * Encrypted files with an encryption dictionary that no writer here makes: a crypt filter for one kind
 * of data only, a missing entry, or ciphertext with a wrong length. The key follows ISO 32000-1,
 * 7.6.3.3, Algorithm 2 for revisions 2 to 4, and ISO 32000-2, 7.6.4.4, for revision 6.
 *
 * [cryptEntries] is pasted into the dictionary: `/CF`, `/StmF`, `/StrF` and `/EFF`.
 */
internal class EncryptedPdf(private val v: Int, private val r: Int, private val cryptEntries: String, password: ByteArray = ByteArray(0), hasId: Boolean = true) {

    private val v5: PdfDictionary? = if (r == 6) Encryptor.createV5(password, "owner".encodeToByteArray(), -4, true, Random(SEED)) else null
    private val id = ByteArray(if (hasId) 16 else 0) { it.toByte() }
    private val o = ByteArray(32) { (it * 7).toByte() }
    private val key: ByteArray = if (r == 6) Random(SEED).nextBytes(32) else {
        var digest = Md5.hash(pad(password) + o + byteArrayOf(-4, -1, -1, -1) + id)
        val n = if (r == 2) 5 else 16
        if (r >= 3) repeat(50) { digest = Md5.hash(digest.copyOf(n)) }
        digest.copyOf(n)
    }

    private fun pad(password: ByteArray): ByteArray = (password + PAD).copyOf(32)

    private fun objectKey(number: Int, aes: Boolean): ByteArray {
        val input = key + byteArrayOf(number.toByte(), (number shr 8).toByte(), 0, 0, 0) + if (aes) "sAlT".encodeToByteArray() else ByteArray(0)
        return Md5.hash(input).copyOf(minOf(key.size + 5, 16))
    }

    /** [data] of object [number], encrypted with RC4. */
    fun rc4(number: Int, data: ByteArray): ByteArray = Rc4.process(objectKey(number, aes = false), data)

    /** [data] of object [number], encrypted with AES-128, or with AES-256 for revision 6, after its IV. */
    fun aes(number: Int, data: ByteArray): ByteArray =
        Aes.encryptCbc(if (r == 6) key else objectKey(number, aes = true), ByteArray(16) { (it + number).toByte() }, data)

    private fun encryptDictionary(): String {
        if (v5 != null) {
            val kept = v5.map.filterKeys { it !in listOf("CF", "StmF", "StrF") }
            val buf = ByteArrayBuilder()
            for ((k, value) in kept) {
                buf.append("/$k ".encodeToByteArray())
                write(value, buf)
            }
            return "<< ${buf.toByteArray().map { (it.toInt() and 0xFF).toChar() }.toCharArray().concatToString()} $cryptEntries >>"
        }
        val u = if (r == 2) Rc4.process(key, PAD) else {
            var data = Rc4.process(key, Md5.hash(PAD + id))
            for (round in 1..19) data = Rc4.process(ByteArray(key.size) { (key[it].toInt() xor round).toByte() }, data)
            data.copyOf(32)
        }
        return "<< /Filter /Standard /V $v /R $r /Length ${key.size * 8} /P -4 /O <${hex(o)}> /U <${hex(u)}> $cryptEntries >>"
    }

    private fun write(value: PdfObject, buf: ByteArrayBuilder) = PdfObjectWriter.writeObject(value, buf)

    /**
     * The file with [objects], numbered from 1, whose catalog is object 1 and whose /Info is [info].
     * The encryption dictionary comes last.
     */
    fun build(objects: List<Any>, info: String = ""): ByteArray {
        val buf = ByteArrayBuilder()
        val offsets = ArrayList<Int>()
        fun w(s: String) = buf.append(ByteArray(s.length) { s[it].code.toByte() })
        w("%PDF-1.7\n")
        for ((i, body) in (objects + encryptDictionary()).withIndex()) {
            offsets.add(buf.size())
            w("${i + 1} 0 obj\n")
            if (body is TestPdf.Stream) {
                w("<< /Length ${body.data.size} ${body.dict} >>\nstream\n")
                buf.append(body.data)
                w("\nendstream")
            } else {
                w("$body")
            }
            w("\nendobj\n")
        }
        val xref = buf.size()
        w("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (off in offsets) w("${off.toString().padStart(10, '0')} 00000 n \n")
        w("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R $info /Encrypt ${offsets.size} 0 R ${if (id.isEmpty()) "" else "/ID [<${hex(id)}> <${hex(id)}>]"} >>\nstartxref\n$xref\n%%EOF\n")
        return buf.toByteArray()
    }

    companion object {
        private const val SEED = 41

        private val PAD: ByteArray = intArrayOf(
            0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
            0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
        ).let { bytes -> ByteArray(32) { bytes[it].toByte() } }

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

        /** The first three objects of a one-page file whose content is object 4 and whose font is Helvetica. */
        val onePage: List<String> = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> >>",
        )
    }
}

/** A source over an array that counts how many bytes a document reads from it. */
internal class ArraySource(private val bytes: ByteArray) : io.github.yuroyami.kitepdf.core.KiteByteSource {
    var fetched = 0L

    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= bytes.size) return -1
        val n = minOf(length.toLong(), bytes.size - position).toInt()
        bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
        fetched += n
        return n
    }
}
