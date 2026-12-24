package io.github.yuroyami.kitepdf.core.filters

import io.github.yuroyami.kitepdf.core.PdfFormatException
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** A damaged stream keeps its first part, but a stream past the size limit is an attack and still throws (#1148). */
class DecodedSizeLimitTest {

    @Test
    fun output_past_the_limit_throws() {
        val runs = FilterChain.MAX_DECODED_STREAM / 128 + 1
        val bomb = ByteArray(runs * 2) { if (it % 2 == 0) -127 else 0 }
        assertFailsWith<PdfFormatException> { RunLengthFilter.decode(bomb, null) }
    }
}
