package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.content.Operation
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The data of an inline image is binary and can hold a space, `EI` and a space. The image ends where
 * page content follows its `EI` (ISO 32000-1, 8.9.7; #1078).
 */
class InlineImageEndTest {

    /** 4 by 4 RGB samples whose second row starts with the bytes of ` EI `. */
    private val samples = ByteArray(48) { (it * 5 + 3).toByte() }.also { " EI ".encodeToByteArray().copyInto(it, 12) }

    /** [data] as a zlib stream of one stored block, so its bytes stand in it as they are. */
    private fun stored(data: ByteArray): ByteArray {
        var a = 1; var b = 0
        for (x in data) { a = (a + (x.toInt() and 0xFF)) % 65521; b = (b + a) % 65521 }
        val n = data.size
        return byteArrayOf(0x78, 0x01, 1, n.toByte(), (n shr 8).toByte(), n.inv().toByte(), (n.inv() shr 8).toByte()) + data +
            byteArrayOf((b shr 8).toByte(), b.toByte(), (a shr 8).toByte(), a.toByte())
    }

    private fun assertWhole(what: String, dict: String, data: ByteArray, end: String = "\nEI\n") {
        val image = "BI /W 4 /H 4 /BPC 8 $dict ID ".encodeToByteArray() + data
        val ops = ContentStreamParser.parse("q ".encodeToByteArray() + image + (end + "0 0 1 rg 10 10 20 20 re f Q").encodeToByteArray())
        assertEquals(listOf("q", "BI", "rg", "re", "f", "Q"), ops.map(Operation::operator), what)
        val blob = ops[1].inlineImage!!
        assertContentEquals(image, blob.copyOf(image.size), what)
        assertEquals("EI", blob.copyOfRange(image.size, blob.size).decodeToString().trim(), what)
    }

    @Test
    fun ei_inside_the_data_does_not_end_the_image() {
        assertWhole("no filter", "/CS /RGB", samples)
        assertWhole("Flate", "/CS /RGB /F /Fl", stored(samples))
        assertWhole("Indexed array", "/CS [/I /RGB 255 <${"00".repeat(768)}>]", samples.copyOfRange(6, 22))
        assertWhole("Indexed array, long name", "/CS [/Indexed /DeviceRGB 255 <${"00".repeat(768)}>]", samples.copyOfRange(6, 22))
        assertWhole("printable bytes after it", "/CS /RGB /F /DCT", "\u0001ab EI abcdefghijkl mnop\u0002".encodeToByteArray())
        assertWhole("a length", "/CS /RGB /F /DCT /L 24", "\u0001ab EI Q q EI Q Q abcdef\u0002".encodeToByteArray().copyOf(24))
    }

    @Test
    fun an_image_still_ends_at_an_ei_flush_against_its_data_and_at_a_wrong_length() {
        assertWhole("no space before EI", "/CS /RGB /F /Fl", stored(ByteArray(48) { it.toByte() }), end = "EI\n")
        // The colour space says three components and the data holds one (#254).
        assertWhole("wrong length", "/CS /RGB", ByteArray(16) { (it + 100).toByte() })
        // The page ends with the image.
        val ops = ContentStreamParser.parse("BI /W 1 /H 1 /BPC 8 /CS /G /F /AHx ID 80> EI".encodeToByteArray())
        assertEquals(listOf("BI"), ops.map(Operation::operator))
    }

    @Test
    fun a_string_or_an_unknown_operator_after_the_image_does_not_lose_it() {
        val data = stored(samples)
        val image = "BI /W 4 /H 4 /BPC 8 /CS /RGB /F /Fl ID ".encodeToByteArray() + data
        val text = ContentStreamParser.parse(image + "\nEI BT (".encodeToByteArray() + byteArrayOf(-1, -2, 1) + ") Tj ET".encodeToByteArray())
        assertEquals(listOf("BI", "BT", "Tj", "ET"), text.map(Operation::operator))
        assertEquals(image.size + 3, text[0].inlineImage!!.size)
    }

    /** What follows the `EI` of the first image is odd, and the operators up to the next image still run. */
    @Test
    fun odd_content_after_an_image_does_not_join_it_to_the_next_one() {
        val image = "BI /W 2 /H 1 /BPC 8 /CS /G /F /AHx ID 8040>".encodeToByteArray()
        fun page(after: ByteArray) = image + "\nEI".encodeToByteArray() + after + "0 0 5 5 re f\n".encodeToByteArray() + image + "\nEI Q".encodeToByteArray()
        val high = byteArrayOf(-23)
        for ((what, after) in listOf(
            "NUL" to byteArrayOf(0),
            "unknown operator" to " 1 foo ".encodeToByteArray(),
            "comment" to " % caf".encodeToByteArray() + high + "\n".encodeToByteArray(),
            "name" to " /caf".encodeToByteArray() + high + " gs ".encodeToByteArray(),
        )) {
            val ops = ContentStreamParser.parse(page(after)).map(Operation::operator)
            assertEquals(listOf("BI", "re", "f", "BI", "Q"), ops.filterNot { it == "foo" || it == "gs" }, what)
        }
    }

    @Test
    fun many_images_before_an_unknown_operator_take_linear_time() {
        val one = "BI /W 1 /H 1 /BPC 8 /CS /G /F /AHx ID 80> EI foo\n"
        val start = kotlin.time.TimeSource.Monotonic.markNow()
        val ops = ContentStreamParser.parse(one.repeat(40_000).encodeToByteArray())
        assertEquals(40_000, ops.count { it.operator == "BI" })
        assertTrue(start.elapsedNow().inWholeSeconds < 20, "took ${start.elapsedNow()}")
    }
}
