package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitepdf.core.text.Hyphenator
import io.github.yuroyami.kitepdf.hyphenation.HyphenationSets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** An app on the `kitepdf` artifact hyphenates every bundled language with no setup (#687). */
class KiteDocHyphenationTest {

    @Test
    fun the_first_use_of_kitedoc_registers_every_bundled_set() {
        KiteDoc.formatOf(ByteArray(0))
        for (tag in listOf("en-US", "de", "fr", "ru", "sr-Latn", "hu")) {
            assertNotNull(Hyphenator.forLanguage(tag), "tag $tag")
        }
        assertEquals(listOf(2, 4), Hyphenator.forLanguage("de")!!.hyphenate("Autobahn"))
        assertEquals(71, HyphenationSets.all.size)
    }
}
