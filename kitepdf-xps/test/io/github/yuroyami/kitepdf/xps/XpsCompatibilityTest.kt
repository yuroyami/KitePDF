package io.github.yuroyami.kitepdf.xps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Markup compatibility, ECMA-376, Part 3, as ECMA-388, 9.3.1 asks for (#1363). */
class XpsCompatibilityTest {

    private val names = """xmlns:x="http://schemas.microsoft.com/xps/2005/06" xmlns:o="http://schemas.openxps.org/oxps/v1.0"
        xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" xmlns:v2="http://example.com/v2" xmlns:v3="http://example.com/v3""""

    private fun box(color: String, prefix: String = "") = """<${prefix}Path Data="M0,0 L192,0 192,96 0,96 Z" Fill="#FF$color"/>"""

    /** The colour of a page whose canvas has [attributes] and holds [content]. */
    private fun color(content: String, attributes: String = """mc:Ignorable="v2""""): Int =
        rasterPage("""<Canvas $names $attributes>$content</Canvas>""").rgb(96, 48)

    private fun choose(vararg choices: String, fallback: String? = null) = "<mc:AlternateContent>" + choices.joinToString("") +
        (if (fallback == null) "" else "<mc:Fallback>$fallback</mc:Fallback>") + "</mc:AlternateContent>"

    private fun choice(requires: String, color: String) = """<mc:Choice Requires="$requires">${box(color)}</mc:Choice>"""

    @Test
    fun the_first_choice_that_the_reader_knows_is_taken() {
        assertEquals(0x00AA00, color(choose(choice("x", "00AA00"), fallback = box("FF0000"))))
        assertEquals(0x00AA00, color(choose(choice("v2", "FF0000"), choice("x o", "00AA00"), choice("x", "0000FF"), fallback = box("FF0000"))))
        assertEquals(0x0000FF, color(choose(choice("v2", "FF0000"), choice("x v3", "FF0000"), fallback = box("0000FF"))))
        assertEquals(0xFFFFFF, color(choose(choice("v2", "FF0000"))))
        // A choice inside a choice.
        assertEquals(0x00AA00, color(choose("""<mc:Choice Requires="x">${choose(choice("v3", "FF0000"), fallback = box("00AA00"))}</mc:Choice>""", fallback = box("FF0000"))))
    }

    @Test
    fun a_choice_inside_a_brush_and_a_dictionary_is_taken() {
        val brush = choose("""<mc:Choice Requires="x"><SolidColorBrush Color="#FF00AA00"/></mc:Choice>""", fallback = """<SolidColorBrush Color="#FFFF0000"/>""")
        assertEquals(0x00AA00, color("""<Path Data="M0,0 L192,0 192,96 0,96 Z"><Path.Fill>$brush</Path.Fill></Path>"""))
        val keyed = brush.replace("<SolidColorBrush", """<SolidColorBrush k:Key="b" xmlns:k="http://schemas.microsoft.com/winfx/2006/xaml"""")
        assertEquals(
            0x00AA00,
            color("""<Canvas.Resources><ResourceDictionary>$keyed</ResourceDictionary></Canvas.Resources><Path Data="M0,0 L192,0 192,96 0,96 Z" Fill="{StaticResource b}"/>"""),
        )
    }

    @Test
    fun an_ignorable_element_goes_and_processed_content_stays() {
        assertEquals(0xFFFFFF, color(box("FF0000", "v2:")))
        assertEquals(0xFFFFFF, color("<v2:Group>${box("FF0000")}</v2:Group>"))
        assertEquals(0x00AA00, color("<v2:Group>${box("00AA00")}</v2:Group>", """mc:Ignorable="v2" mc:ProcessContent="v2:Group""""))
        assertEquals(0x00AA00, color("<v2:Any>${box("00AA00")}</v2:Any>", """mc:Ignorable="v2" mc:ProcessContent="v2:*""""))
        // An element that the reader does not know and that nothing lets it ignore reads as before.
        assertEquals(0xFF0000, color(box("FF0000", "v3:")))
        // The rule ends with the element that has it.
        assertEquals(0xFF0000, color("""<Canvas mc:Ignorable="v3"/>""" + box("FF0000", "v3:")))
    }

    @Test
    fun an_ignorable_attribute_goes() {
        assertEquals(0x00AA00, color(box("00AA00").replace("/>", """ v2:Opacity="0" v2:Note='a > b'/>""")))
    }

    @Test
    fun markup_without_the_rules_is_untouched_and_comments_stay_whole() {
        val plain = """<FixedPage a="1>2"><!-- <x> --><Path/></FixedPage>"""
        assertSame(plain, XpsCompatibility.apply(plain))
        val marked = """<a xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"><!-- </a> --><b c="1>2">t</b><![CDATA[<d>]]></a>"""
        assertEquals(marked, XpsCompatibility.apply(marked))
        // Damaged markup ends too.
        for (cut in marked.indices) XpsCompatibility.apply(marked.substring(0, cut))
    }

    /** An element without a rule of its own shares the one around it. */
    @Test
    fun a_long_list_of_ignorable_names_costs_its_length_once() {
        val prefixes = (0 until 10_000).joinToString(" ") { "p$it" }
        val spaces = (0 until 10_000).joinToString(" ") { "xmlns:p$it='urn:p$it'" }
        val start = TimeSource.Monotonic.markNow()
        val color = color("<Canvas $spaces mc:Ignorable='$prefixes'>" + """<Path Data="M0,0"/>""".repeat(100_000) + box("FF0000", "p9999:") + "</Canvas>" + box("00AA00"))
        assertTrue(start.elapsedNow() < 20.seconds, "it took ${start.elapsedNow()}")
        assertEquals(0x00AA00, color)
    }
}
