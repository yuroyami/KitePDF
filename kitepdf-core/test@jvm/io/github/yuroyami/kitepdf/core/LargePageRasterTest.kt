package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** An app may raise the pixel limit of [toRaster] over its default of 40 million (#1387). */
class LargePageRasterTest {

    @Test
    fun a_page_over_the_default_limit_draws_when_the_limit_is_raised() {
        val page = object : KitePage {
            override val displayWidth = 7000.0
            override val displayHeight = 6000.0
            override fun displayToDeviceBase() = KiteMatrix.IDENTITY
            override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {}
        }
        assertFailsWith<IllegalArgumentException> { page.toRaster() }
        assertEquals(42_000_000, page.toRaster(maxPixels = 42_000_000).pixels.size)
    }
}
