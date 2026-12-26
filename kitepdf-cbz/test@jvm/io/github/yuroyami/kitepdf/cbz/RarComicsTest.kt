package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.ArraySource
import io.github.yuroyami.kitepdf.cbz.ArchiveFixtures.bmp
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.KiteFileParts
import io.github.yuroyami.kitepdf.core.KiteFormatException
import io.github.yuroyami.kitepdf.core.KiteWrongPasswordException
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** CBR comics of each RAR version that rarlab's program wrote, and a locked RAR 5 built by hand. */
class RarComicsTest {

    private fun file(name: String): ByteArray = checkNotNull(RarComicsTest::class.java.getResourceAsStream("/comics/$name")) { "no fixture $name" }.readBytes()

    private fun folder(picked: String, without: String? = null) = KiteFileParts(picked) { name ->
        name.takeIf { it != without && RarComicsTest::class.java.getResource("/comics/$it") != null }?.let { ArraySource(file(it)) }
    }

    /** The scan that each of the archives holds: 40,372 bytes with this CRC-32 (the listing of ArchiveKodec's tests). */
    private fun check(comic: CbzDocument, what: String) {
        assertEquals(1, comic.pageCount, what)
        val bytes = checkNotNull(comic.archive.read(comic.entryNames[0])) { what }
        assertEquals(40372, bytes.size, what)
        assertEquals(0x088814e3L, CRC32().apply { update(bytes) }.value, what)
        val images = RecordingCanvas().also { comic.pages[0].renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Image>()
        assertEquals(comic.pages[0].displayWidth, images.single().image.width.toDouble(), what)
    }

    @Test
    fun a_comic_of_rar_1_5_and_of_rar_2_0_opens() {
        check(CbzDocument.open(file("Rar15.rar")), "RAR 1.5")
        check(CbzDocument.open(file("Rar2.rar")), "RAR 2.0")
    }

    @Test
    fun a_locked_comic_of_an_old_rar_names_the_encryption() {
        for (name in listOf("Rar15.rar", "Rar2.rar")) {
            val bytes = file(name)
            // Each file header (type 0x74) gets the flag 0x04, "encrypted", and its new CRC-16.
            var at = 7
            fun le(o: Int, n: Int) = (0 until n).sumOf { (bytes[at + o + it].toInt() and 0xFF) shl (8 * it) }
            while (at + 7 <= bytes.size) {
                val size = le(5, 2)
                val data = if (le(3, 2) and 0x8000 != 0) le(7, 4) else 0
                if (le(2, 1) == 0x74) {
                    bytes[at + 3] = (bytes[at + 3].toInt() or 4).toByte()
                    val crc = CRC32().apply { update(bytes, at + 2, size - 2) }.value.toInt()
                    bytes[at] = crc.toByte(); bytes[at + 1] = (crc ushr 8).toByte()
                }
                at += size + data
            }
            for (password in listOf("", "any")) {
                val e = assertFailsWith<RuntimeException> { CbzDocument.open(bytes, password) }
                assertTrue("encrypt" in e.message.orEmpty(), "$name with '$password': $e")
                if (e is KiteFormatException) assertEquals(KiteFailureReason.Unsupported, e.reason)
            }
        }
    }

    @Test
    fun a_split_rar_opens_from_any_of_its_files() {
        for (picked in listOf("Rar2.multi.rar", "Rar2.multi.r03")) check(CbzDocument.open(file(picked), "", folder(picked)), picked)
        for (picked in listOf("Rar.EncryptedParts.part01.rar", "Rar.EncryptedParts.part04.rar")) check(CbzDocument.open(ArraySource(file(picked)), "test", folder(picked)), picked)
    }

    @Test
    fun a_split_rar_names_the_part_that_is_missing() {
        for ((picked, missing) in listOf("Rar2.multi.rar" to "Rar2.multi.r04", "Rar2.multi.rar" to "Rar2.multi.r05", "Rar.EncryptedParts.part01.rar" to "Rar.EncryptedParts.part06.rar")) {
            val e = assertFailsWith<KiteFormatException>("$picked without $missing") { CbzDocument.open(file(picked), "test", folder(picked, without = missing)) }
            assertEquals(KiteFailureReason.PartMissing, e.reason, "$picked: ${e.message}")
            assertTrue(missing in e.message!!, "$picked: ${e.message}")
        }
        // Without the other files at hand, the first one says that it is not alone.
        assertEquals(KiteFailureReason.PartMissing, assertFailsWith<KiteFormatException> { CbzDocument.open(file("Rar2.multi.rar")) }.reason)
    }

    @Test
    fun a_locked_rar_opens_with_its_password_alone() {
        val rar3 = "Rar.EncryptedParts.part01.rar"
        for (password in listOf("", "wrong")) assertFailsWith<KiteWrongPasswordException> { CbzDocument.open(file(rar3), password, folder(rar3)) }
        val rar5 = lockedRar5("1.bmp" to bmp(9, 7, 40), "2.bmp" to bmp(5, 11, 90), password = "sésame")
        val comic = CbzDocument.open(rar5, "sésame")
        assertEquals(listOf(9.0 to 7.0, 5.0 to 11.0), comic.pages.map { it.displayWidth to it.displayHeight })
        for (page in comic.pages) assertEquals(1, RecordingCanvas().also { page.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Image>().size)
        for (password in listOf("", "wrong")) assertFailsWith<KiteWrongPasswordException>("with '$password'") { CbzDocument.open(rar5, password) }
    }

    /** A RAR 5 archive of stored files, each encrypted with AES-256 (RAR 5.0 archive format, "File encryption record"). */
    private fun lockedRar5(vararg files: Pair<String, ByteArray>, password: String): ByteArray {
        class Out : ByteArrayOutputStream() {
            fun vint(v: Long) { var x = v; while (x >= 0x80) { write((x and 0x7F).toInt() or 0x80); x = x ushr 7 }; write(x.toInt()) }
            fun le(v: Long) { for (i in 0 until 4) write((v ushr (8 * i)).toInt()) }
        }
        fun crc(b: ByteArray) = CRC32().apply { update(b) }.value
        val out = Out()
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))
        fun block(data: ByteArray?, body: Out.() -> Unit) {
            val content = Out().apply(body).toByteArray()
            val sized = Out().apply { vint(content.size.toLong()); write(content) }.toByteArray()
            out.le(crc(sized)); out.write(sized)
            if (data != null) out.write(data)
        }
        val log = 4
        val salt = ByteArray(16) { (it * 7).toByte() }
        // PBKDF2 with HMAC-SHA256; the check value comes 32 rounds after the key, folded to eight bytes.
        fun derive(rounds: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password.encodeToByteArray(), "HmacSHA256")) }
            var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
            val sum = u.copyOf()
            repeat(rounds - 1) { u = mac.doFinal(u); for (i in sum.indices) sum[i] = (sum[i].toInt() xor u[i].toInt()).toByte() }
            return sum
        }
        val key = derive(1 shl log)
        val folded = ByteArray(8).also { check -> derive((1 shl log) + 32).forEachIndexed { i, b -> check[i % 8] = (check[i % 8].toInt() xor b.toInt()).toByte() } }
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest(folded).copyOf(4)
        block(null) { vint(1); vint(0); vint(0) }
        for ((n, entry) in files.withIndex()) {
            val (name, data) = entry
            val iv = ByteArray(16) { (it + n).toByte() }
            val cipher = Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
            val locked = cipher.doFinal(data.copyOf((data.size + 15) / 16 * 16))
            val record = Out().apply { vint(1); vint(0); vint(1); write(log); write(salt); write(iv); write(folded); write(sum) }.toByteArray()
            val extra = Out().apply { vint(record.size.toLong()); write(record) }.toByteArray()
            block(locked) {
                vint(2); vint(3); vint(extra.size.toLong()); vint(locked.size.toLong())
                vint(4); vint(data.size.toLong()); vint(0); le(crc(data)); vint(0); vint(1)
                vint(name.length.toLong()); write(name.encodeToByteArray()); write(extra)
            }
        }
        block(null) { vint(5); vint(0); vint(0) }
        return out.toByteArray()
    }
}
