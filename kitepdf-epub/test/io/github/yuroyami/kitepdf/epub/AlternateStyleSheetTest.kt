package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which style sheets of a document apply: alternate sets stay off (HTML, 4.2.4 and CSSOM, 6.2; #1172). */
class AlternateStyleSheetTest {

    private val black = RgbColor(0.0, 0.0, 0.0)
    private val red = RgbColor(1.0, 0.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)

    private val sheets = listOf(
        "OEBPS/red.css" to "p{color:#f00}".encodeToByteArray(),
        "OEBPS/blue.css" to "p{color:#00f}".encodeToByteArray(),
    )

    private fun colour(head: String): RgbColor {
        val chapter = """<html xmlns="http://www.w3.org/1999/xhtml"><head>$head</head><body><p>word</p></body></html>"""
        val doc = EpubDocument.open(EpubFixtures.epub("", extraEntries = sheets, chapterBytes = chapter.encodeToByteArray()))
        val canvas = RecordingCanvas().also { doc.pages[0].renderTo(it, KiteMatrix.IDENTITY) }
        return canvas.calls.filterIsInstance<RecordingCanvas.Call.Glyphs>().first { it.text == "word" }.color
    }

    @Test
    fun an_alternate_sheet_does_not_apply() {
        assertEquals(red, colour("""<link rel="stylesheet" href="red.css"/><link rel="alternate stylesheet" title="Night" href="blue.css"/>"""))
        assertEquals(black, colour("""<link rel="Stylesheet Alternate" title="Night" href="blue.css"/>"""))
    }

    @Test
    fun the_first_title_names_the_set_that_applies() {
        val two = """<link rel="stylesheet" title="Day" href="red.css"/><link rel="stylesheet" title="Night" href="blue.css"/>"""
        assertEquals(red, colour(two))
        assertEquals(blue, colour(two + """<style title="Day">p{color:#00f}</style>"""), "the rest of the set applies")
        assertEquals(red, colour(two + """<style title="Night">p{color:#00f}</style>"""))
    }

    @Test
    fun a_sheet_without_a_title_always_applies() {
        assertEquals(blue, colour("""<link rel="stylesheet" title="Day" href="red.css"/><link rel="stylesheet" href="blue.css"/>"""))
        assertEquals(blue, colour("""<link rel="stylesheet" title="Day" href="red.css"/><link rel="stylesheet" title="" href="blue.css"/>"""))
    }

    @Test
    fun rel_is_a_list_of_words() {
        assertEquals(black, colour("""<link rel="nostylesheet" href="red.css"/>"""))
        assertEquals(red, colour("""<link rel="prefetch StyleSheet" href="red.css"/>"""))
    }
}
