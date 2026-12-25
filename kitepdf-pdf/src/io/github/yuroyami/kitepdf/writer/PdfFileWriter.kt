package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.core.write
import io.github.yuroyami.kitepdf.crypto.Encryptor
import io.github.yuroyami.kitepdf.crypto.Md5
import io.github.yuroyami.kitepdf.crypto.StandardSecurityHandler

/** What [PdfBuilder.encrypt] was given. */
internal class EncryptSpec(
    val userPassword: ByteArray,
    val ownerPassword: ByteArray,
    val permissions: Int,
    val encryptMetadata: Boolean,
    val random: kotlin.random.Random,
)

/**
 * Writes a new PDF to [sink], one object after the other, and keeps only where each of them starts.
 * The objects can come in any order, and each once.
 */
internal class PdfFileWriter(private val sink: KiteByteSink, spec: EncryptSpec?) {

    private val offsets = ArrayList<ClassicXrefWriter.Entry>()
    private val digest = Md5.State()
    private var written = 0L
    private val encryptDict: PdfDictionary?
    private val encryptor: Encryptor?

    init {
        val head = ByteArrayBuilder(16)
        head.append("%PDF-1.7\n".encodeToByteArray())
        // Binary marker comment: four bytes >= 0x80 so tools treat the file as
        // binary and don't mangle it with text-mode newline translation.
        head.append('%'.code.toByte())
        head.append(byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte()))
        head.append('\n'.code.toByte())
        // Encryption: derive the V5 material, then round-trip it through the
        // read-side handler. Authenticating our own dictionary both validates
        // the creation math and hands back the object-encryption machinery.
        encryptDict = spec?.let { Encryptor.createV5(it.userPassword, it.ownerPassword, it.permissions, it.encryptMetadata, it.random) }
        encryptor = encryptDict?.let {
            val handler = StandardSecurityHandler(it, fileIdFirst = byteArrayOf(), userPassword = spec.userPassword)
            check(handler.isAuthenticated) { "freshly created /Encrypt material failed to authenticate" }
            Encryptor(handler, spec.random)
        }
        put(head.toByteArray())
    }

    fun write(number: Long, value: PdfObject): Unit = writePlain(number, encryptor?.encryptIndirect(number, 0, value) ?: value)

    private fun writePlain(number: Long, value: PdfObject) {
        offsets += ClassicXrefWriter.Entry(number, written, 0)
        val out = ByteArrayBuilder(1024)
        out.append("$number 0 obj\n".encodeToByteArray())
        PdfObjectWriter.writeObject(value, out)
        out.append("\nendobj\n".encodeToByteArray())
        put(out.toByteArray())
    }

    /** Ends the file. [last] is the highest object number. */
    fun finish(catalog: Long, info: Long?, last: Long) {
        // The /Encrypt dictionary itself is never encrypted.
        encryptDict?.let { writePlain(last + 1, it) }
        val xref = written
        val table = ByteArrayBuilder(1024)
        ClassicXrefWriter.write(table, offsets)
        put(table.toByteArray())
        val trailer = LinkedHashMap<String, PdfObject>()
        trailer["Size"] = PdfInt(last + if (encryptDict != null) 2 else 1)
        trailer["Root"] = PdfReference(catalog, 0)
        if (info != null) trailer["Info"] = PdfReference(info, 0)
        if (encryptDict != null) trailer["Encrypt"] = PdfReference(last + 1, 0)
        // A fingerprint of the body so the file carries a /ID (validators expect
        // one, and encrypted files require it).
        digest.finish()
        val id = PdfString(digest.digest())
        trailer["ID"] = PdfArray(listOf(id, id))
        val end = ByteArrayBuilder(256)
        end.append("trailer\n".encodeToByteArray())
        PdfObjectWriter.writeObject(PdfDictionary(trailer), end)
        end.append("\nstartxref\n$xref\n%%EOF\n".encodeToByteArray())
        sink.write(end.toByteArray())
    }

    private fun put(bytes: ByteArray) {
        digest.update(bytes)
        sink.write(bytes)
        written += bytes.size
    }
}
