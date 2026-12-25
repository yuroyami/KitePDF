package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteWarningScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** What bounds the work of a page: its own markup for the plain elements, and counts for what a file can multiply (#1364). */
class XpsLimitTest {

    private val last = """<Path Data="M100,0 L192,0 192,96 100,96 Z" Fill="#FFFF0000"/>"""

    @Test
    fun a_page_of_200000_paths_draws_the_last_one() {
        val many = """<Path Data="M10,10 h2 v2 h-2 z" Fill="#FF000000"/>""".repeat(200_000)
        val page = rasterPage(many + last)
        assertEquals(0, page.rgb(11, 11))
        assertEquals(0xFF0000, page.rgb(150, 50))
    }

    @Test
    fun hatched_shapes_leave_the_text_its_place() {
        val hatch = """<Path Data="M0,0 L192,0 192,90 0,90 Z"><Path.Fill><VisualBrush Viewbox="0,0,2,2" Viewport="0,0,2,2" ViewboxUnits="Absolute"
            ViewportUnits="Absolute" TileMode="Tile"><VisualBrush.Visual><Path Data="M0,0 L1,0 1,2 0,2 Z" Fill="#FF00FF00"/></VisualBrush.Visual></VisualBrush></Path.Fill></Path>"""
        val font = "Resources/00112233-4455-6677-8899-aabbccddeeff.odttf"
        val line = """<Glyphs OriginX="10" OriginY="80" FontRenderingEmSize="400" UnicodeString="A" FontUri="/$font" Fill="#FF0000FF"/>"""
        val content = hatch.repeat(30) + line
        val data = listOf(font to deobfuscateFont(XpsFixtures.squareTtf(), font.substringAfter('/'))!!)
        val page = rasterPage(content, data)
        assertEquals(0x0000FF, page.rgb(30, 60), "the letter")
        assertEquals(0x00FF00, page.rgb(100, 88), "the hatch")
        assertEquals("A", XpsDocument.open(XpsFixtures.packageBytes(content, data)).pages.single().textContent().plainText)
    }

    @Test
    fun visual_brushes_that_multiply_end_and_say_so() {
        fun use(key: Int, x: Int) = """<Path Data="M$x,0 h10 v90 h-10 z"><Path.Fill><VisualBrush Visual="{StaticResource v$key}" Viewbox="0,0,192,96"
            Viewport="$x,0,10,90" ViewboxUnits="Absolute" ViewportUnits="Absolute"/></Path.Fill></Path>"""
        val visuals = (0 until 12).joinToString("") { level ->
            val inside = if (level == 0) """<Path Data="M0,0 h192 v96 h-192 z" Fill="#FF00FF00"/>""" else (0 until 9).joinToString("") { use(level - 1, it * 20) }
            """<Canvas x:Key="v$level">$inside</Canvas>"""
        }
        val content = "<FixedPage.Resources><ResourceDictionary>$visuals</ResourceDictionary></FixedPage.Resources>${use(11, 0)}$last"
        val messages = ArrayList<String>()
        val start = TimeSource.Monotonic.markNow()
        val page = KiteWarningScope.with({ messages += it.message }, null, null) { rasterPage(content) }
        assertTrue(start.elapsedNow() < 60.seconds, "it took ${start.elapsedNow()}")
        assertEquals(0xFF0000, page.rgb(150, 50), "what follows still draws")
        assertEquals(1, messages.size, messages.toString())
    }

    /** A tile costs what its markup is long, so a long path in a fine pattern ends too. */
    @Test
    fun a_long_path_in_many_tiles_ends_and_says_so() {
        val data = "M0,0 " + (1..20_000).joinToString(" ") { "L${it % 7},${it % 5}" }
        val fine = """<Path Data="M0,0 L192,0 192,96 0,96 Z"><Path.Fill><VisualBrush Viewbox="0,0,8,8" Viewport="0,0,0.6,0.6" ViewboxUnits="Absolute"
            ViewportUnits="Absolute" TileMode="Tile"><VisualBrush.Visual>VISUAL</VisualBrush.Visual></VisualBrush></Path.Fill></Path>"""
        val shape = """<Path Data="$data" Fill="#FF00FF00"/>"""
        val named = """<Path Data="{StaticResource g}" Fill="#FF00FF00"/>"""
        val resources = """<FixedPage.Resources><ResourceDictionary><PathGeometry x:Key="g" Figures="$data"/></ResourceDictionary></FixedPage.Resources>"""
        for ((name, content) in listOf("inline" to fine.replace("VISUAL", shape), "a resource" to resources + fine.replace("VISUAL", named))) {
            val messages = ArrayList<String>()
            val start = TimeSource.Monotonic.markNow()
            val page = KiteWarningScope.with({ messages += it.message }, null, null) { rasterPage(content + last) }
            assertTrue(start.elapsedNow() < 30.seconds, "$name took ${start.elapsedNow()}")
            assertEquals(0xFF0000, page.rgb(150, 50), "$name: what follows still draws")
            assertEquals(1, messages.size, messages.toString())
        }
    }

    /** A canvas shares the resources of the elements around it, and its own win inside it (ECMA-388, 14.2.4). */
    @Test
    fun many_canvases_with_a_dictionary_share_the_one_of_the_page() {
        fun brush(key: String, color: String) = """<SolidColorBrush x:Key="$key" Color="#FF$color"/>"""
        fun named(tag: String, content: String) = "<$tag.Resources><ResourceDictionary>$content</ResourceDictionary></$tag.Resources>"
        val box = """<Path Data="M0,0 h50 v96 h-50 z" Fill="{StaticResource b7}"/><Path Data="M50,0 h50 v96 h-50 z" Fill="{StaticResource own}"/>"""
        val content = named("FixedPage", (0 until 30_000).joinToString("") { brush("b$it", "00FF00") } + brush("own", "FF0000")) +
            """<Canvas>${named("Canvas", brush("own", "0000FF"))}</Canvas>""".repeat(30_000) + """<Canvas>${named("Canvas", brush("own", "0000FF"))}$box</Canvas>"""
        val start = TimeSource.Monotonic.markNow()
        val page = rasterPage(content)
        assertTrue(start.elapsedNow() < 15.seconds, "it took ${start.elapsedNow()}")
        assertEquals(0x00FF00, page.rgb(25, 50), "a resource of the page")
        assertEquals(0x0000FF, page.rgb(75, 50), "a resource of the canvas")
    }

    @Test
    fun a_dictionary_part_that_many_canvases_name_ends() {
        val part = "Resources/d.dict"
        val dictionary = """<ResourceDictionary xmlns="http://schemas.microsoft.com/xps/2005/06" xmlns:x="http://schemas.microsoft.com/xps/2005/06/resourcedictionary-key">""" +
            (0 until 20_000).joinToString("") { """<SolidColorBrush x:Key="b$it" Color="#FF00FF00"/>""" } + "</ResourceDictionary>"
        val use = """<Canvas><Canvas.Resources><ResourceDictionary Source="/$part"/></Canvas.Resources><Path Data="M0,0 h50 v96 h-50 z" Fill="{StaticResource b7}"/></Canvas>"""
        val start = TimeSource.Monotonic.markNow()
        val page = rasterPage(use.repeat(20_000) + last, listOf(part to dictionary.encodeToByteArray()))
        assertTrue(start.elapsedNow() < 30.seconds, "it took ${start.elapsedNow()}")
        assertEquals(0x00FF00, page.rgb(25, 50))
        assertEquals(0xFF0000, page.rgb(150, 50))
    }
}
