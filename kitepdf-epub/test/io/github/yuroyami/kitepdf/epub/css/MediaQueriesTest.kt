package io.github.yuroyami.kitepdf.epub.css

import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** An `@media` block applies only when its query matches the page (CSS Conditional Rules 3, 6; #841). 300 pt is 400 px. */
class MediaQueriesTest {

    @Test
    fun typesAndFeaturesMatchAScreenOfThePagesSize() {
        val w = 300.0
        val h = 500.0
        for (q in listOf("", "all", "screen", "only screen", "screen and (min-width: 200px)", "(max-width: 600px)",
            "(orientation: portrait)", "(prefers-color-scheme: light)", "print, screen", "not print", "(color)")) {
            assertTrue(MediaQueries.matches(q, w, h), q)
        }
        for (q in listOf("print", "speech", "amzn-kf8", "screen and (max-width: 300px)", "(min-width: 1000px)",
            "(orientation: landscape)", "(prefers-color-scheme: dark)", "not screen", "(unknown-feature: 1)", "screen and")) {
            assertFalse(MediaQueries.matches(q, w, h), q)
        }
    }

    /** The answers of [q] on a page of 700 px and one of 500 px, both 800 px tall (#1400). */
    private fun both(q: String): String = listOf(700, 500).joinToString(" ") { MediaQueries.matches(q, it * 0.75, 600.0).toString() }

    @Test
    fun aRangeOrAndNotReadAsTheSpecificationSays() {
        val cases = mapOf(
            "(width >= 600px)" to "true false", "(width > 700px)" to "false false", "(width>=700px)" to "true false", "(600px <= width)" to "true false",
            "(width < 600px)" to "false true", "(width = 500px)" to "false true", "(400px < width <= 600px)" to "false true", "(600px >= width > 400px)" to "false true",
            "(400px < width > 600px)" to "false false", "(400px = width = 400px)" to "false false", "(800px <= height)" to "true true",
            "(aspect-ratio > 3/4)" to "true false", "(aspect-ratio < 1/0)" to "true true", "(37.5em <= width)" to "true false",
            "(min-width: 600px) or (orientation: landscape)" to "true false", "(width < 600px) or (width > 650px)" to "true true",
            "((min-width: 600px) and (height > 1px)) or (print)" to "true false", "not (min-width: 600px)" to "false true",
            "screen and (not (width >= 600px))" to "false true", "screen and not (width >= 600px)" to "false true", "not screen and (min-width: 600px)" to "false true",
            // `or` does not go with a type or beside `and`.
            "screen or (width > 1px)" to "false false", "screen and (width > 1px) or (width > 2px)" to "false false", "(width > 1px) and (height > 1px) or (color)" to "false false",
            "(min-width >= 600px)" to "false false", "(orientation >= portrait)" to "false false", "(width => 600px)" to "false false", "(color >= 8)" to "true true",
        )
        assertEquals(cases, cases.mapValues { both(it.key) })
    }

    @Test
    fun aReadersScreenHasAFinePointerThatDoesNotHover() {
        for (q in listOf("(hover: none)", "(any-hover: none)", "(pointer: fine)", "(any-pointer: fine)", "(pointer)", "(prefers-reduced-motion: no-preference)",
            "not (hover)", "not (prefers-reduced-motion)", "not (prefers-reduced-motion: reduce)", "(grid: 0)")) assertEquals("true true", both(q), q)
        for (q in listOf("(hover)", "(hover: hover)", "(any-hover)", "(pointer: coarse)", "(any-pointer: none)", "(prefers-reduced-motion)", "(prefers-reduced-motion: reduce)")) {
            assertEquals("false false", both(q), q)
        }
    }

    /** What is unknown stays unknown under `not`, and an answer that does not hang on it is known (Media Queries 4, 3.1). */
    @Test
    fun anUnknownFeatureNeverMatches() {
        for (q in listOf("(unknown)", "not (unknown)", "not (unknown: 1)", "not (width: red)", "not (hover: maybe)", "not all and (unknown)", "not (not (unknown))",
            "(width > 1px) and (unknown)", "not ((width > 1px) and (unknown))", "not future(1)", "not (a b [c])")) assertEquals("false false", both(q), q)
        for (q in listOf("(width > 1px) or (unknown)", "not ((width < 1px) and (unknown))", "(unknown), screen", "not print and (unknown)")) assertEquals("true true", both(q), q)
    }

    /** A query comes from the book, and its length and its depth cost neither the stack nor much time. */
    @Test
    fun aLongOrDeepQueryIsRead() {
        val deep = "(".repeat(50_000) + "width" + ")".repeat(50_000)
        assertFalse(MediaQueries.matches(deep, 300.0, 400.0))
        assertFalse(MediaQueries.matches("not ".repeat(50_000) + deep, 300.0, 400.0))
        assertFalse(MediaQueries.matches("(width: " + "1".repeat(200_000) + "z)", 300.0, 400.0))
        assertTrue(MediaQueries.matches("(width > 1px) or ".repeat(20_000) + "(width)", 300.0, 400.0))
        assertTrue(MediaQueries.matches("(unknown), ".repeat(20_000) + "all", 300.0, 400.0))
    }

    @Test
    fun aBlockFollowsTheNewForms() {
        for (q in listOf("(width >= 600px)", "(hover)", "not (unknown)", "print or (color)")) assertEquals(1, lines("@media $q { p { display: none } }"), q)
        for (q in listOf("(width <= 600px)", "(width >= 600px) or (hover: none)", "(100px < width < 600px)", "(prefers-reduced-motion: no-preference)")) {
            assertEquals(0, lines("@media $q { p { display: none } }"), q)
        }
    }

    private fun lines(css: String, extra: String = "", files: List<Pair<String, ByteArray>> = emptyList()): Int {
        val body = "<head><style>$css</style>$extra</head><body><p>x</p></body>"
        val doc = EpubDocument.open(EpubFixtures.epub(body, files))
        return doc.pages.sumOf { p -> RecordingCanvas().also { p.renderTo(it) }.calls.count { it is RecordingCanvas.Call.Glyphs } }
    }

    @Test
    fun aPrintBlockAndAPrintSheetDoNotApply() {
        assertEquals(1, lines("p { color: black } @media print { p { display: none } }"))
        assertEquals(0, lines("p { color: black } @media screen { p { display: none } }"))
        val hide = listOf("OEBPS/hide.css" to "p { display: none }".encodeToByteArray())
        assertEquals(1, lines("", "<link rel=\"stylesheet\" href=\"hide.css\" media=\"print\"/>", hide))
        assertEquals(0, lines("", "<link rel=\"stylesheet\" href=\"hide.css\" media=\"screen\"/>", hide))
        assertEquals(1, lines("@import \"hide.css\" print;", files = hide))
        assertEquals(0, lines("@import \"hide.css\";", files = hide))
    }
}
