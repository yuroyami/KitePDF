package io.github.yuroyami.kitepdf.core

import io.github.yuroyami.kitepdf.core.text.HyphenationSet
import io.github.yuroyami.kitepdf.core.text.Hyphenator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * [Hyphenator.forLanguage] reads only the sets passed to [Hyphenator.register] (#687). The tests
 * use the private-use language codes `qaa` to `qac` (ISO 639-2), which no bundled set and no other
 * test names, because the registry lives for the whole test run.
 */
class HyphenatorRegistryTest {

    private class TestSet(override val id: String, override val patterns: String) : HyphenationSet {
        override val minPrefix: Int get() = 1
        override val minSuffix: Int get() = 1
        override val exceptions: String get() = ""
    }

    @Test
    fun a_language_with_no_registered_set_has_no_hyphenator() {
        assertNull(Hyphenator.forLanguage("qaa"))
    }

    @Test
    fun a_registered_set_of_the_app_hyphenates_its_language() {
        Hyphenator.register(TestSet("qab", "a1b\n"))
        val h = assertNotNull(Hyphenator.forLanguage("qab-ZZ"), "the region does not change the set")
        assertEquals(listOf(2), h.hyphenate("cab"))
    }

    @Test
    fun a_set_registered_again_replaces_the_one_before() {
        Hyphenator.register(TestSet("qac", "a1b\n"))
        assertEquals(listOf(2), Hyphenator.forLanguage("qac")!!.hyphenate("cabcd"))
        Hyphenator.register(TestSet("qac", "c1d\n"))
        assertEquals(listOf(4), Hyphenator.forLanguage("qac")!!.hyphenate("cabcd"), "the cached hyphenator is dropped")
    }
}
