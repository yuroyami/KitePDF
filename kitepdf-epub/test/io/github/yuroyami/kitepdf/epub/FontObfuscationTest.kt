package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.Sha1
import io.github.yuroyami.kitepdf.core.KiteWarningSink
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** SHA-1 + IDPF/Adobe font de-obfuscation. */
class FontObfuscationTest {

    private fun ByteArray.hex() = joinToString("") { ((it.toInt() and 0xFF) + 0x100).toString(16).substring(1) }

    @Test
    fun sha1_known_vectors() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", Sha1.hash("".encodeToByteArray()).hex())
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Sha1.hash("abc".encodeToByteArray()).hex())
        assertEquals(
            "84983e441c3bd26ebaae4aa1f95129e5e54670f1",
            Sha1.hash("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()).hex(),
        )
    }

    private fun font(size: Int) = ByteArray(size) { (it * 37 + 11 and 0xFF).toByte() }

    @Test
    fun idpf_xors_prefix_and_round_trips() {
        val id = "urn:uuid:9a0ca9dd-6ea1-49b1-a76c-7c5d3d5f3f4f"
        val original = font(2000)
        val obf = Deobfuscate.idpf(original, id)
        assertTrue(!obf.take(1040).toByteArray().contentEquals(original.take(1040).toByteArray()), "prefix changed")
        assertContentEquals(original.copyOfRange(1040, 2000), obf.copyOfRange(1040, 2000), "bytes past 1040 untouched")
        assertContentEquals(original, Deobfuscate.idpf(obf, id), "XOR is its own inverse")
        assertEquals((original[0].toInt() xor Sha1.hash(id.encodeToByteArray())[0].toInt()) and 0xFF, obf[0].toInt() and 0xFF)
    }

    @Test
    fun idpf_strips_whitespace_from_id() {
        val a = Deobfuscate.idpf(font(64), "urn:uuid:1234")
        val b = Deobfuscate.idpf(font(64), "  urn:uuid:1234\n")
        assertContentEquals(a, b, "whitespace in the identifier is ignored")
    }

    @Test
    fun adobe_key_from_uuid_hex() {
        val id = "urn:uuid:00112233-4455-6677-8899-aabbccddeeff"
        val original = font(1200)
        val obf = Deobfuscate.adobe(original, id)
        // key = 00 11 22 ... ff, repeating every 16 bytes over the first 1024.
        assertEquals(original[0].toInt() and 0xFF, obf[0].toInt() and 0xFF, "byte 0 XOR 0x00 unchanged")
        assertEquals((original[1].toInt() xor 0x11) and 0xFF, obf[1].toInt() and 0xFF)
        assertEquals((original[15].toInt() xor 0xFF) and 0xFF, obf[15].toInt() and 0xFF)
        assertContentEquals(original.copyOfRange(1024, 1200), obf.copyOfRange(1024, 1200), "past 1024 untouched")
        assertContentEquals(original, Deobfuscate.adobe(obf, id), "round trip")
    }

    @Test
    fun dispatch_by_algorithm() {
        val f = font(64)
        assertContentEquals(Deobfuscate.idpf(f, "x"), Deobfuscate.deobfuscate(f, Deobfuscate.IDPF_ALGORITHM, "x"))
        assertContentEquals(f, Deobfuscate.deobfuscate(f, "unknown-algo", "x"), "unknown algorithm passes through")
    }

    // ---- the key of Adobe's method (#1171) ----

    private val uuid = "12345678-9abc-def0-1234-56789abcdef0"

    /** Whether the font of a book with [identifiers] loads, the first of them the unique one, and what the book warns about. */
    private fun loads(vararg identifiers: String, algorithm: String = Deobfuscate.ADOBE_ALGORITHM): Pair<Boolean, List<String>> {
        val ttf = EpubFixtures.squareTtf()
        val scrambled = if (algorithm == Deobfuscate.ADOBE_ALGORITHM) Deobfuscate.adobe(ttf, uuid) else Deobfuscate.idpf(ttf, "urn:isbn:9780306406157")
        val rest = identifiers.drop(1).joinToString("") { "</dc:identifier><dc:identifier opf:scheme=\"UUID\">$it" }
        val encryption = """<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><EncryptedData><EncryptionMethod Algorithm="$algorithm"/>""" +
            """<CipherData><CipherReference URI="OEBPS/square.ttf"/></CipherData></EncryptedData></encryption>"""
        val warnings = ArrayList<String>()
        val previous = KiteWarnings.sink
        KiteWarnings.sink = KiteWarningSink { warnings += it }
        try {
            val book = EpubDocument.open(
                EpubFixtures.epub(
                    "<style>@font-face{font-family:X;src:url(square.ttf)}</style><p style=\"font-family:X\">AAA</p>",
                    listOf("OEBPS/square.ttf" to scrambled),
                    uniqueId = identifiers[0] + rest,
                    unlisted = listOf("META-INF/encryption.xml" to encryption.encodeToByteArray()),
                ),
            )
            val canvas = RecordingCanvas()
            book.pages[0].renderTo(canvas)
            return canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().single().hasOutlines to warnings
        } finally {
            KiteWarnings.sink = previous
        }
    }

    @Test
    fun the_key_comes_from_the_identifier_that_is_a_uuid() {
        assertTrue(loads("urn:uuid:$uuid").first, "the unique identifier")
        assertTrue(loads("urn:isbn:9780306406157", "urn:uuid:$uuid").first, "another one")
        assertTrue(loads("urn:isbn:9780306406157", "a note", uuid.uppercase()).first, "without the prefix")
    }

    @Test
    fun a_font_with_no_key_is_reported() {
        val (loaded, warnings) = loads("urn:isbn:9780306406157")
        assertFalse(loaded)
        assertTrue(warnings.any { "OEBPS/square.ttf" in it }, "$warnings")
    }

    @Test
    fun the_idpf_key_stays_with_the_unique_identifier() {
        assertTrue(loads("urn:isbn:9780306406157", "urn:uuid:$uuid", algorithm = Deobfuscate.IDPF_ALGORITHM).first)
        assertFalse(loads("urn:uuid:$uuid", "urn:isbn:9780306406157", algorithm = Deobfuscate.IDPF_ALGORITHM).first)
    }
}
