package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The small helpers that every writer shares: numbers, times, hashes, identifiers and media types (#1373). */
class WriterHelpersTest {

    private fun ByteArray.hex() = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun a_number_never_has_an_exponent() {
        assertEquals("0.000001", 1e-6.toPlainDecimal())
        assertEquals("0", 1e-7.toPlainDecimal())
        assertEquals("0", (-1e-7).toPlainDecimal(), "no sign without a digit")
        assertEquals("-0.5", (-0.5).toPlainDecimal())
        assertEquals("12", 12.0.toPlainDecimal())
        assertEquals("12.35", 12.345678.toPlainDecimal(2))
        assertEquals("12", 12.345678.toPlainDecimal(0))
        assertEquals("1.1", 1.1.toPlainDecimal(9))
        assertEquals("10", 9.9999.toPlainDecimal(3))
        assertEquals("123456789012345", 123456789012345.0.toPlainDecimal())
        assertEquals("0", Double.NaN.toPlainDecimal())
        assertEquals("0", Double.NEGATIVE_INFINITY.toPlainDecimal())
    }

    @Test
    fun a_time_reads_as_its_calendar_date() {
        assertEquals("1970-01-01T00:00:00Z", CivilTime.of(0).toString())
        assertEquals("2000-02-29T23:59:59Z", CivilTime.of(951_868_799).toString())
        assertEquals("1969-12-31T23:59:59Z", CivilTime.of(-1).toString())
        assertEquals("2026-12-24T09:30:42Z", CivilTime.of(1_798_104_642).toString())
        assertTrue(CivilTime.now().year >= 2026)
    }

    @Test
    fun sha1_takes_its_input_in_pieces() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", Sha1.hash(ByteArray(0)).hex())
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Sha1.hash("abc".encodeToByteArray()).hex())
        for (size in listOf(55, 56, 63, 64, 65, 119, 120, 128, 1000)) {
            val data = ByteArray(size) { (it * 7).toByte() }
            val whole = Sha1.hash(data).hex()
            val pieces = Sha1().apply { var at = 0; var n = 1; while (at < size) { val m = minOf(n, size - at); update(data, at, m); at += m; n = n * 2 + 1 } }
            assertEquals(whole, pieces.digest().hex(), "$size bytes")
        }
    }

    @Test
    fun the_same_content_has_the_same_uuid() {
        val a = "one".encodeToByteArray()
        val b = "two".encodeToByteArray()
        val id = contentUuid(a, b)
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(id), id)
        assertEquals(id, contentUuid(a, b))
        assertNotEquals(id, contentUuid(b, a))
        assertNotEquals(id, contentUuid("onetwo".encodeToByteArray()))
        assertNotEquals(id, contentUuid("onet".encodeToByteArray(), "wo".encodeToByteArray()))
    }

    @Test
    fun the_bytes_of_a_file_say_its_type() {
        val picture = KiteBitmap(3, 2, IntArray(6) { 0xFF336699.toInt() })
        assertEquals("image/png", KiteMediaType.of("cover.jpg", ImageKodec.encodePng(picture)))
        assertEquals("image/jpeg", KiteMediaType.of("cover.png", ImageKodec.encodeJpeg(picture, 80)))
        assertEquals("image/webp", KiteMediaType.ofBytes(ImageKodec.encodeWebp(picture)))
        assertEquals("font/ttf", KiteMediaType.ofBytes(bytes(0, 1, 0, 0) + ByteArray(20)))
        assertEquals("font/otf", KiteMediaType.ofBytes("OTTO".encodeToByteArray() + ByteArray(20)))
        assertEquals("font/woff2", KiteMediaType.ofBytes("wOF2".encodeToByteArray() + ByteArray(20)))
        assertEquals("audio/mpeg", KiteMediaType.ofBytes("ID3".encodeToByteArray() + ByteArray(20)))
        assertEquals("audio/mpeg", KiteMediaType.ofBytes(bytes(0xFF, 0xFB, 0x90, 0) + ByteArray(20)))
        assertEquals("audio/mp4", KiteMediaType.ofBytes(bytes(0, 0, 0, 32) + "ftypM4A ".encodeToByteArray() + ByteArray(20)))
        assertEquals("video/mp4", KiteMediaType.ofBytes(bytes(0, 0, 0, 32) + "ftypisom".encodeToByteArray() + ByteArray(20)))
        assertEquals("audio/ogg; codecs=opus", KiteMediaType.ofBytes("OggS".encodeToByteArray() + ByteArray(24) + "OpusHead".encodeToByteArray()))
        assertEquals("application/pdf", KiteMediaType.ofBytes("%PDF-1.7\n%....".encodeToByteArray()))
        assertNull(KiteMediaType.ofBytes("just some text".encodeToByteArray()))
        assertNull(KiteMediaType.ofBytes(ByteArray(0)))
    }

    @Test
    fun markup_is_told_apart_by_its_first_element() {
        fun type(s: String) = KiteMediaType.ofBytes(s.encodeToByteArray())
        assertEquals("image/svg+xml", type("<?xml version='1.0'?><!-- <html> --><!DOCTYPE svg [ <!ENTITY a \"<b>\"> ]>\n<svg:svg xmlns:svg='x'/>"))
        assertEquals("application/xhtml+xml", type("<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head/></html>"))
        assertEquals("text/html", type("\uFEFF  <!doctype html>\n<html><body>"))
        assertEquals("application/oebps-package+xml", type("<package version='3.0'>"))
        assertEquals("application/xml", type("<?xml version='1.0'?><other/>"))
        assertNull(type("<other/>"))
        assertNull(type("<!-- never closed"))
    }

    @Test
    fun names_and_extensions_stand_in_when_the_bytes_say_nothing() {
        assertEquals("text/css", KiteMediaType.of("css/Main.CSS", "p {}".encodeToByteArray()))
        assertEquals("application/octet-stream", KiteMediaType.of("a.b/no-extension", byteArrayOf(1)))
        assertEquals("jpg", KiteMediaType.extensionOf("image/jpeg"))
        assertEquals("ogg", KiteMediaType.extensionOf("audio/ogg; codecs=opus"))
        assertEquals("xhtml", KiteMediaType.extensionOf("Application/XHTML+XML"))
        assertNull(KiteMediaType.extensionOf("x/y"))
    }

    @Test
    fun the_header_of_an_image_gives_its_size() {
        val picture = KiteBitmap(30, 20, IntArray(600) { 0x80336699.toInt() + it * 991 })
        val png = KiteImageInfo.of(ImageKodec.encodePng(picture))!!
        assertEquals(listOf(30, 20, "image/png", "png", true, false), listOf(png.width, png.height, png.mediaType, png.extension, png.hasAlpha, png.isAnimated))
        val jpeg = KiteImageInfo.of(ImageKodec.encodeJpeg(picture, 80).copyOf(700))!!
        assertEquals(listOf(30, 20, "image/jpeg", "jpg", false), listOf(jpeg.width, jpeg.height, jpeg.mediaType, jpeg.extension, jpeg.hasAlpha))
        assertNull(KiteImageInfo.of("no image at all".encodeToByteArray()))
        assertNull(KiteImageInfo.of(ByteArray(0)))
    }
}
