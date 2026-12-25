package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import kotlin.test.Test
import kotlin.test.assertEquals

/** The umbrella sniffing an `.svg` file and opening it. */
class KiteDocSvgTest {

    private val svg = """
        <?xml version="1.0" encoding="UTF-8"?>
        <svg xmlns="http://www.w3.org/2000/svg" width="64" height="32">
          <circle cx="32" cy="16" r="10" fill="teal"/>
        </svg>
    """.trimIndent().encodeToByteArray()

    @Test
    fun an_svg_file_is_recognised() {
        assertEquals(KiteDocFormat.Svg, KiteDoc.formatOf(svg))
    }

    @Test
    fun an_svg_file_opens_as_one_page() {
        val doc = KiteDoc.open(svg)
        assertEquals(1, doc.pageCount)
        assertEquals(64.0, doc.pages.single().displayWidth)
    }

    /** An `.svgz` (#1376). A gzip of anything else, such as the `.tar.gz` of a comic, is none. */
    @OptIn(KiteRawApi::class)
    @Test
    fun a_compressed_svg_file_opens_and_another_gzip_does_not() {
        val packed = KiteGzip.encode(svg)
        val source = object : KiteByteSource {
            override val size: Long = packed.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                val n = minOf(length, packed.size - position.toInt())
                packed.copyInto(into, offset, position.toInt(), position.toInt() + n)
                return n
            }
        }
        assertEquals(KiteDocFormat.Svg, KiteDoc.formatOf(packed))
        assertEquals(64.0, KiteDoc.open(packed).pages.single().displayWidth)
        assertEquals(64.0, KiteDoc.open(source).pages.single().displayWidth)
        assertEquals(null, KiteDoc.formatOf(KiteGzip.encode("hello there".encodeToByteArray())))
        assertEquals(null, KiteDoc.formatOf(packed.copyOf(9)))
    }

    @Test
    fun plain_text_is_still_no_format_at_all() {
        assertEquals(null, KiteDoc.formatOf("hello there".encodeToByteArray()))
    }
}
