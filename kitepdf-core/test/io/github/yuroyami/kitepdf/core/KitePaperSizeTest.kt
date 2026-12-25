package io.github.yuroyami.kitepdf.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class KitePaperSizeTest {

    @Test
    fun the_sizes_are_those_of_the_standards() {
        assertEquals(595.276, KitePaperSize.A4.width, 0.001)
        assertEquals(841.890, KitePaperSize.A4.height, 0.001)
        assertEquals(KitePaperSize(612.0, 792.0), KitePaperSize.Letter)
    }

    @Test
    fun a_sheet_turns() {
        val wide = KitePaperSize.Letter.landscape()
        assertEquals(KitePaperSize(792.0, 612.0), wide)
        assertEquals(wide, wide.landscape())
        assertEquals(KitePaperSize.Letter, wide.portrait())
    }

    @Test
    fun a_sheet_without_a_size_is_refused() {
        for (side in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertFailsWith<IllegalArgumentException> { KitePaperSize(side, 10.0) }
    }
}
