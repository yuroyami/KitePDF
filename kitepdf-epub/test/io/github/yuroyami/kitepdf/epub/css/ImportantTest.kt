package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals

/** `!important` takes white space and comments after its `!`, in any case (CSS Syntax 3, 5.4.6; #1225). */
class ImportantTest {

    private val red = RgbColor(1.0, 0.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)

    private val forms = listOf("!important", "! important", "!  IMPORTANT", "!\n\tImportant ", "!/* a */important", "! /* a */ important")

    @Test
    fun in_a_style_sheet() {
        for (form in forms) {
            assertEquals(red, StyleFixtures.ofP("", "p{color:#f00 $form} #x{color:#00f}").color, form)
            assertEquals(red, StyleFixtures.ofP("", "p{color:#f00$form} #x{color:#00f}").color, form)
        }
    }

    @Test
    fun in_a_style_attribute() {
        for (form in forms) assertEquals(red, StyleFixtures.ofP("color:#f00 $form", "p{color:#00f !important}").color, form)
    }

    @Test
    fun a_priority_that_is_not_one_drops_the_declaration() {
        for (form in listOf("!importantly", "!", "!ie", "important")) {
            assertEquals(blue, StyleFixtures.ofP("", "p{color:#00f} p{color:#f00 $form}").color, form)
        }
    }

    @Test
    fun the_words_inside_a_string_are_no_priority() {
        val s = StyleFixtures.ofP("", "p{font-family:'a !important', serif} #x{font-family:b, serif}")
        assertEquals(listOf("b"), s.fontFamilyNames)
    }
}
