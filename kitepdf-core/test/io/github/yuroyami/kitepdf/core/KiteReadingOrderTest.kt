package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A page of a format without a structure is heard as its blocks of text (#1390). */
class KiteReadingOrderTest {
    private fun line(text: String, y: Double) =
        KiteTextLine(text, KiteRectangle(10.0, y, 60.0, y + 12.0), DoubleArray(text.length + 1) { 10.0 + it })

    private fun page(text: KiteStructuredText?) = object : KitePage {
        override val displayWidth = 100.0
        override val displayHeight = 100.0
        override fun displayToDeviceBase() = KiteMatrix.IDENTITY
        override fun renderTo(canvas: KiteCanvas, deviceCtm: KiteMatrix) {}
        override fun textContent() = text
    }

    private val text = KiteStructuredText(
        listOf(KiteTextBlock(listOf(line(" one ", 10.0), line("two", 25.0))), KiteTextBlock(listOf(line("  ", 40.0))), KiteTextBlock(listOf(line("three", 60.0)))),
    )

    @Test
    fun each_block_is_one_item_with_its_words_and_its_box() {
        val items = page(text).readingOrder()
        assertEquals(listOf("one two", "three"), items.map { it.text })
        val first = items[0]
        assertEquals(KiteRole.TEXT, first.role)
        assertEquals(KiteRectangle(10.0, 10.0, 60.0, 37.0).toString(), first.bounds.toString())
        assertNull(first.language)
        assertNull(first.description)
        assertEquals(listOf<String?>("fr", "fr"), text.readingItems("fr").map { it.language })
    }

    @Test
    fun a_page_without_text_says_nothing() {
        assertEquals(emptyList(), page(null).readingOrder())
        assertEquals(emptyList(), page(KiteStructuredText(emptyList())).readingOrder())
    }
}
