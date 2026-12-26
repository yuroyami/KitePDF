package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.encodePng
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [CbzBuilder.write], which keeps no image (#1380). */
class CbzStreamTest {

    private fun png(width: Int) = KiteRaster(width, 10, IntArray(width * 10) { -1 }).encodePng()

    @Test
    fun each_image_goes_out_with_its_page_and_is_loaded_once() {
        val out = ByteArrayBuilder(64)
        val sizes = ArrayList<Int>()
        var loads = 0
        CbzBuilder.write({ bytes, offset, length -> out.append(bytes, offset, length) }) {
            metadata { title = "Scans" }
            page(png(20), bookmark = "One")
            sizes += out.size()
            page(name = "folder/last") { loads++; png(30) }
            sizes += out.size()
        }
        assertEquals(true, sizes[0] > 0 && sizes[1] > sizes[0])
        assertEquals(1, loads)
        val comic = CbzDocument.open(out.toByteArray())
        assertEquals("Scans", comic.comicMetadata?.title)
        assertEquals(listOf<Int?>(20, 30), comic.comicMetadata?.pages?.map { it.imageWidth })
        assertEquals("One", comic.comicMetadata?.pages?.first()?.bookmark)
    }

    @Test
    fun what_a_stream_cannot_do_is_refused() {
        assertFailsWith<IllegalArgumentException> { CbzBuilder.write({ _, _, _ -> }) {} }
        val source = object : KiteByteSource {
            private val bytes = png(5)
            override val size: Long get() = bytes.size.toLong()
            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                val n = minOf(length.toLong(), size - position).toInt()
                bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
                return n
            }
        }
        assertFailsWith<IllegalArgumentException> { CbzBuilder.write({ _, _, _ -> }) { page(source) } }
        assertFailsWith<IllegalStateException> { CbzBuilder.write({ _, _, _ -> }) { page(png(5)); build() } }
    }
}
