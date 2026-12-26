package io.github.yuroyami.kitepdf.core.parser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A real with no fraction reads as the integer it is (ISO 32000-1, 7.3.3; #1154). */
class WholeRealTest {

    @Test
    fun a_whole_real_is_an_integer_and_any_other_is_not() {
        assertEquals(90L, PdfReal(90.0).asLongOrNull())
        assertEquals(-1L, PdfReal(-1.0).asLongOrNull())
        assertEquals(0L, PdfReal(-0.0).asLongOrNull())
        assertEquals(7L, PdfInt(7).asLongOrNull())
        assertEquals(Long.MIN_VALUE, PdfReal(-9.223372036854775808E18).asLongOrNull())
        for (v in listOf(90.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 9.223372036854775808E18, 1e300, 1e-300)) {
            assertNull(PdfReal(v).asLongOrNull(), "$v")
        }
        for (o in listOf(PdfNull, PdfName("90"), PdfBoolean(true), PdfReference(1, 0))) assertNull(o.asLongOrNull(), "$o")
        assertEquals(90L, PdfDictionary(mapOf("Rotate" to PdfReal(90.0))).getInt("Rotate"))
    }
}
