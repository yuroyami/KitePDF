package io.github.yuroyami.kitepdf.core.zip

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ZipStreamWriterTest {

    @Test
    fun it_writes_what_a_package_of_the_same_parts_writes() {
        val text = ByteArray(5000) { (it % 7).toByte() }
        val out = ByteArrayBuilder(64)
        ZipStreamWriter({ bytes, offset, length -> out.append(bytes, offset, length) }).apply {
            put("mimetype", "a/b".encodeToByteArray(), compress = false)
            put("folder/text", text)
            finish()
        }
        val whole = ZipPackage().apply { put("mimetype", "a/b".encodeToByteArray(), compress = false); put("folder/text", text) }.toByteArray()
        assertContentEquals(whole, out.toByteArray())
        assertContentEquals(text, ZipReader(out.toByteArray()).read("folder/text"))
    }

    @Test
    fun a_part_goes_out_when_it_is_put() {
        var written = 0
        val zip = ZipStreamWriter({ _, _, length -> written += length })
        zip.put("a", ByteArray(100), compress = false)
        assertEquals(true, written > 100)
        assertFailsWith<IllegalArgumentException> { zip.put("a", ByteArray(1)) }
        assertFailsWith<IllegalArgumentException> { zip.put("../b", ByteArray(1)) }
        zip.finish()
        assertFailsWith<IllegalStateException> { zip.put("c", ByteArray(1)) }
    }
}
