package io.github.yuroyami.kitepdf.core.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The words of a breaker that an app registers, and the syllables that stand in for them (#1137). */
class WordBreakersTest {

    private fun syllables(text: String): String {
        val free = WordBreakers.syllableStarts(text)!!
        return buildString { for ((i, c) in text.withIndex()) { if (i > 0 && free[i]) append('|'); append(c) } }
    }

    @Test
    fun thai_breaks_at_syllables_and_never_before_a_final_consonant() {
        assertEquals("ประ|เทศ|ไทย", syllables("ประเทศไทย"))
        // The spelling does not say whether the kho kai of the third word starts one, so no line breaks there.
        assertEquals("ระ|ดับ|เสียงของ|คำ", syllables("ระดับเสียงของคำ"))
        assertEquals("เช่น|เดียว|กับ|ภา|ษา|จีน", syllables("เช่นเดียวกับภาษาจีน"))
        assertEquals("กล้วย|น้ำ|ว้า", syllables("กล้วยน้ำว้า"))
        assertEquals("ห้า|หมื่น", syllables("ห้าหมื่น"))
    }

    @Test
    fun a_silent_letter_and_the_end_of_a_vowel_start_no_thai_syllable() {
        assertEquals("การ|วิ|เคราะห์|ข้อ|มูล", syllables("การวิเคราะห์ข้อมูล"))
        assertEquals("พระ|สงฆ์", syllables("พระสงฆ์"))
        assertEquals("เปียะ", syllables("เปียะ"))
        assertEquals("เปี๊ยะ", syllables("เปี๊ยะ"))
        assertEquals("จั๊วะ", syllables("จั๊วะ"))
        assertEquals("เปรอะ", syllables("เปรอะ"))
        assertEquals("เลอะ|เทอะ", syllables("เลอะเทอะ"))
        // Ya and wo before a sara a of their own start a syllable.
        assertEquals("ข|ยะ", syllables("ขยะ"))
        assertEquals("ชี|วะ", syllables("ชีวะ"))
    }

    @Test
    fun a_final_khmer_cluster_stays_with_its_syllable() {
        for (word in listOf("មិត្ត", "រដ្ឋ", "ពុទ្ធ", "ចិត្ត")) assertEquals(word, syllables(word))
        assertEquals("ភា|សា|ស្រី", syllables("ភាសាស្រី"))
    }

    @Test
    fun lao_khmer_and_burmese_break_at_syllables() {
        assertEquals("ພາ|ສາ|ລາວ", syllables("ພາສາລາວ"))
        assertEquals("ភា|សា|ខ្មែរ", syllables("ភាសាខ្មែរ"))
        assertEquals("မြန်|မာ|စ|ကား", syllables("မြန်မာစကား"))
        assertEquals("မန္တ|လေး", syllables("မန္တလေး"))
    }

    @Test
    fun other_text_has_no_syllables_and_stays_free_around_a_phrase() {
        assertNull(WordBreakers.syllableStarts("plain text"))
        assertEquals("a|b| |ไทย| |c", syllables("ab ไทย c"))
    }

    @Test
    fun a_registered_breaker_gives_the_words_of_its_script() {
        try {
            WordBreakers.register({ text -> listOf(0, 3, 4, text.length) }, WordScript.Thai)
            // 3 is a mark, which stays with its letter.
            assertEquals(listOf(6), WordBreakers.wordStarts("a กขคิง ພາສາ"))
            WordBreakers.register({ error("no data") }, WordScript.Thai)
            assertEquals(emptyList(), WordBreakers.wordStarts("กขคง"), "a breaker that fails leaves the phrase whole")
        } finally {
            WordBreakers.register(null)
        }
        assertEquals(emptyList(), WordBreakers.wordStarts("กขคง"))
    }
}
