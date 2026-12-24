package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Custom properties and `var()` (CSS Custom Properties 1; #1180). */
class CustomPropertyTest {

    private val black = RgbColor(0.0, 0.0, 0.0)
    private val red = RgbColor(1.0, 0.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)

    private fun p(css: String, attrs: String = "") =
        StyleFixtures.byId("""<html><body><p id="x" $attrs>x</p></body></html>""", css).getValue("x")

    @Test
    fun a_value_from_the_root_inherits() {
        val s = p(":root{--accent:#f00;--pad:1em} p{color:var(--accent);padding-left:var( --pad )}")
        assertEquals(red, s.color)
        assertEquals(12.0, s.paddingLeftPt)
    }

    @Test
    fun a_nearer_element_overrides_it() {
        val css = ":root{--accent:#f00} .night{--accent:#00f} p{color:var(--accent)}"
        assertEquals(red, p(css).color)
        assertEquals(blue, p(css, """class="night"""").color)
        assertEquals(blue, p(css, """style="--accent:blue"""").color)
        assertEquals(red, p(":root{--accent:#f00 !important} :root{--accent:#00f} p{color:var(--accent)}").color)
    }

    @Test
    fun the_names_are_case_sensitive() {
        assertEquals(blue, p(":root{--A:#f00;--a:#00f} p{color:var(--a)}").color)
        assertEquals(red, p(":root{--A:#f00;--a:#00f} p{color:VAR(--A)}").color)
    }

    @Test
    fun a_fallback_stands_in_for_a_missing_property() {
        assertEquals(red, p("p{color:var(--no, #f00)}").color)
        assertEquals(red, p("p{color:var(--no, var(--nor, #f00))}").color)
        assertEquals(blue, p("p{--yes:#00f;color:var(--yes, #f00)}").color)
        assertEquals(red, p("p{color:var(--no, rgb(255, 0, 0))}").color)
        assertEquals(listOf("a", "b"), p("p{font-family:var(--no, a, b)}").fontFamilyNames, "a fallback keeps its commas")
    }

    @Test
    fun a_value_that_does_not_resolve_is_unset() {
        assertEquals(red, StyleFixtures.byId("""<div style="color:#f00"><p id="x">x</p></div>""", "p{color:#00f;color:var(--no)}").getValue("x").color, "color inherits")
        assertEquals(0.0, p("p{margin-top:5pt;margin-top:var(--no)}").marginTopPt, "a margin does not")
        val shorthand = p("p{margin:5pt;margin:1pt var(--no)}")
        assertEquals(0.0, shorthand.marginTopPt)
        assertEquals(0.0, shorthand.marginLeftPt)
        assertNull(p("p{background:red;background:var(--no)}").backgroundColor)
        assertEquals(12.0, p("p{font-size:30pt;font-size:var(--no)}").fontSizePt)
        assertEquals(0.0, p("p{margin-top:5pt;--m:red;margin-top:var(--m)}").marginTopPt, "a value the property cannot take")
    }

    @Test
    fun a_cycle_is_no_value() {
        assertEquals(black, p("p{--a:var(--b);--b:var(--a);color:var(--a)}").color)
        assertEquals(red, p("p{--a:var(--b);--b:var(--a);color:var(--a, #f00)}").color)
        assertEquals(red, p("p{--a:var(--a);color:var(--a, #f00)}").color)
        assertEquals(red, p("p{--a:var(--a, blue);color:var(--a, #f00)}").color, "a fallback does not break a cycle")
    }

    @Test
    fun a_shorthand_takes_var_in_any_part() {
        val s = p(":root{--w:3pt;--c:#f00} p{border:var(--w) solid var(--c)}")
        assertEquals(3.0, s.borderLeft.effective)
        assertEquals(red, s.borderLeft.color)
        val m = p(":root{--m:1pt 2pt} p{margin:var(--m) 3pt}")
        assertEquals(listOf(1.0, 2.0, 3.0, 2.0), listOf(m.marginTopPt, m.marginRightPt, m.marginBottomPt, m.marginLeftPt))
        assertEquals(24.0, p(":root{--k:2} p{padding-left:calc(var(--k) * 1em)}").paddingLeftPt)
    }

    @Test
    fun a_later_longhand_still_wins_over_a_shorthand_with_var() {
        assertEquals(9.0, p(":root{--m:1pt} p{margin:var(--m);margin-left:9pt}").marginLeftPt)
        assertEquals(1.0, p(":root{--m:1pt} p{margin-left:9pt;margin:var(--m)}").marginLeftPt)
    }

    @Test
    fun the_wide_keywords_and_an_empty_value() {
        val outer = """<div style="--c:#f00"><p id="x">x</p></div>"""
        fun inner(css: String) = StyleFixtures.byId(outer, css).getValue("x").color
        assertEquals(blue, inner("p{--c:initial;color:var(--c, #00f)}"))
        assertEquals(red, inner("p{--c:inherit;color:var(--c, #00f)}"))
        assertEquals(red, inner("p{--c:unset;color:var(--c, #00f)}"))
        assertEquals(red, p("p{--e:;color:var(--e) #f00}").color, "an empty value is a value")
    }

    @Test
    fun a_string_that_says_var_stays() {
        assertEquals(listOf("var(--a)"), p("p{--a:b;font-family:'var(--a)'}").fontFamilyNames)
    }

    @Test
    fun a_value_that_doubles_at_each_step_stops() {
        val css = buildString {
            append("p{--v0:red red red red red red red red;")
            for (i in 1..200) append("--v$i:var(--v${i - 1}) var(--v${i - 1});")
            append("color:#f00;font-family:var(--v200);background:var(--v30, #00f)}")
        }
        val s = p(css)
        assertEquals(red, s.color)
        assertTrue(s.fontFamilyNames.isEmpty() || s.fontFamilyNames.first().length < 100_000)
    }

    @Test
    fun important_and_the_generated_content() {
        assertEquals(red, p(":root{--c:#f00} p{color:var(--c) !important} #x{color:#00f}").color)
        assertFalse(p(":root{--w:bold} p{font-weight:var(--x, 400)}").bold)
    }

    @Test
    fun a_document_of_many_elements_shares_one_budget() {
        val css = buildString {
            append(":root{--c:#f00} p{--a0:${"x".repeat(64)};")
            for (i in 1..9) append("--a$i:var(--a${i - 1})var(--a${i - 1});")
            for (i in 0..99) append("--b$i:var(--a9);")
            append("color:#f00}")
        }
        val body = (0 until 400).joinToString("", "<html><body>", "</body></html>") { "<p id='p$it'>x</p>" }
        val styles = StyleFixtures.byId(body, css)
        val held = styles.values.sumOf { s -> s.customProperties.values.filter { it.length > 64 }.sumOf { it.length } }
        assertTrue(held <= CustomProperties.MAX_DOCUMENT, "$held characters")
        assertEquals(red, styles.getValue("p399").color, "a value without a reference still applies")
    }

    @Test
    fun the_budget_leaves_an_ordinary_chapter_alone() {
        val body = (0 until 5000).joinToString("", "<html><body>", "</body></html>") { "<p id='p$it' style='--own:var(--c)'>x</p>" }
        assertEquals(red, StyleFixtures.byId(body, ":root{--c:#f00} p{color:var(--own)}").getValue("p4999").color)
    }

    @Test
    fun an_ordinary_value_takes_nothing_from_the_budget() {
        val budget = CustomProperties.Budget(5000)
        val custom = mapOf("--c" to "#f00", "--big" to "x".repeat(4000))
        repeat(10_000) { assertEquals("#f00", CustomProperties.substitute("var(--c)", custom, budget)) }
        assertEquals(4000, CustomProperties.substitute("var(--big)", custom, budget)?.length, "2976 characters past the free ones")
        assertNull(CustomProperties.substitute("var(--big)", custom, budget), "the rest does not hold them again")
        assertEquals("#f00", CustomProperties.substitute("var(--c)", custom, budget), "a short one still reads")
        val own = CustomProperties.Budget(10)
        assertEquals(mapOf("--c" to "#f00", "--a" to "#f00 #f00"), CustomProperties.of(mapOf("--c" to "#f00"), listOf("--a" to "var(--c) var(--c)"), own))
        assertEquals(mapOf("--c" to "#f00"), CustomProperties.of(mapOf("--c" to "#f00"), listOf("--a" to "var(--c)"), own), "a custom property takes all it has")
    }

    @Test
    fun a_value_that_comes_to_nothing_takes_from_the_budget() {
        val custom = mapOf("--big" to "x".repeat(CustomProperties.MAX_VALUE / 2))
        for (value in listOf("var(--big)".repeat(100), "var(--big) var(--no)")) {
            val budget = CustomProperties.Budget(1_000_000)
            var tries = 0
            while (budget.holds(1) && tries < 1000) { assertNull(CustomProperties.substitute(value, custom, budget)); tries++ }
            assertTrue(tries < 40, "$tries values")
        }
    }
}
