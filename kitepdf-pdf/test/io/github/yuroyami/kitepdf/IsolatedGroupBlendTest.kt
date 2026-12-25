package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Nothing inside an isolated group blends with the page, wherever its blend mode comes from (ISO 32000-1, 11.4.5, #1079). */
class IsolatedGroupBlendTest {

    private val orange = "1 0.6 0.2 rg 0 0 100 100 re f"

    private val multiply = "/ExtGState << /M << /BM /Multiply >> >>"
    private val green = "/M gs 0 0.8 0 rg 0 0 100 100 re f"
    private val isolated = "/Group << /S /Transparency /I true >>"

    @Test
    fun a_blend_mode_anywhere_inside_an_isolated_group_stays_inside() {
        val nested = smallPage("$orange /X Do", "/XObject << /X 5 0 R >> $multiply", listOf(
            form("/Y Do", "$isolated /Resources << /XObject << /Y 6 0 R >> >>"), form(green),
        ))
        RasterPage(nested).expect(0x00CC00, 50, 50, "a nested form with the page's resources")

        val cell = "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 100 100] /XStep 100 /YStep 100 /Resources << $multiply >>"
        val tiled = smallPage("$orange /X Do", "/XObject << /X 5 0 R >>", listOf(
            form("/Pattern cs /P scn 0 0 100 100 re f", "$isolated /Resources << /Pattern << /P 6 0 R >> >>"), TestPdf.stream(green, cell),
        ))
        RasterPage(tiled).expect(0x00CC00, 50, 50, "a tiling pattern cell")

        val glyph = smallPage("$orange /X Do", "/XObject << /X 5 0 R >>", listOf(
            form("BT /T 100 Tf (a) Tj ET", "$isolated /Resources << /Font << /T 6 0 R >> >>"), type3Font(7, "/Resources << $multiply >>"),
            TestPdf.stream("1000 0 d0 /M gs 0 0.8 0 rg 0 0 1000 1000 re f"),
        ))
        RasterPage(glyph).expect(0x00CC00, 50, 50, "a Type 3 glyph")

        val shading = smallPage("$orange /X Do", "/XObject << /X 5 0 R >>", listOf(
            form(
                "/Pattern cs /S scn 0 0 100 100 re f",
                "$isolated /Resources << /Pattern << /S << /PatternType 2 /ExtGState << /BM /Multiply >> /Shading << /ShadingType 2 /ColorSpace /DeviceRGB " +
                    "/Coords [0 0 100 0] /Function << /FunctionType 2 /Domain [0 1] /C0 [0 0.8 0] /C1 [0 0.8 0] /N 1 >> >> >> >> >>",
            ),
        ))
        RasterPage(shading).expect(0x00CC00, 50, 50, "the state of a shading pattern")
    }

    @Test
    fun an_isolated_group_without_a_blend_mode_opens_no_layer() {
        val calls = TestPdf.calls(smallPage("$orange /X Do", "/XObject << /X 5 0 R >> $multiply", listOf(
            form("0 0.8 0 rg 0 0 100 100 re f", "$isolated /Resources << /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>"),
        )))
        assertEquals(listOf(false), calls.filterIsInstance<RecordingCanvas.Call.PushGroup>().map { it.isolated })
    }

    /**
     * Groups that share one resource dictionary are each looked into once, not once for each group. The calls
     * are recorded and not painted, since 4,000 layers take minutes in a debug build.
     */
    @Test
    fun a_shared_dictionary_is_scanned_once() {
        val count = 4000
        val shared = "<< /XObject << ${(0 until count).joinToString(" ") { "/X$it ${6 + it} 0 R" }} >> >>"
        val page = smallPage(
            (0 until count).joinToString(" ") { "/X$it Do" }, "/XObject << ${(0 until count).joinToString(" ") { "/X$it ${6 + it} 0 R" }} >>",
            listOf(shared) + List(count) { form("0 0.8 0 rg 0 0 100 100 re f", "$isolated /Resources 5 0 R") },
        )
        val start = TimeSource.Monotonic.markNow()
        val groups = TestPdf.calls(page).filterIsInstance<RecordingCanvas.Call.PushGroup>()
        assertEquals(List(count) { false }, groups.map { it.isolated }, "groups")
        assertTrue(start.elapsedNow().inWholeSeconds < 20, "took ${start.elapsedNow()}")
    }

    /** The same with a blend mode in the dictionary, which every group that shares it reaches. */
    @Test
    fun a_shared_dictionary_with_a_blend_mode_isolates_every_group() {
        val count = 50
        val names = (0 until count).joinToString(" ") { "/X$it ${6 + it} 0 R" }
        val page = smallPage(
            (0 until count).joinToString(" ") { "/X$it Do" }, "/XObject << $names >>",
            listOf("<< /XObject << $names >> $multiply >>") + List(count) { form("0 0.8 0 rg 0 0 100 100 re f", "$isolated /Resources 5 0 R") },
        )
        val groups = TestPdf.calls(page).filterIsInstance<RecordingCanvas.Call.PushGroup>()
        assertEquals(count, groups.count { it.isolated && it.bbox.right <= 100.0 }, "isolated groups")
    }

    /** In a broken file, a font and the resources of a form can have one number. The form still borrows from the page. */
    @Test
    fun resources_with_the_number_of_another_object_do_not_hide_a_blend_mode() {
        fun page(own: String, inner: String) = smallPage("$orange /X Do", "/XObject << /X 5 0 R >> $multiply", listOf(
            form("/Y Do", "$isolated /Resources << $own /XObject << /Y 6 0 R >> >>"), form(green, inner),
        ))
        RasterPage(page("/Font << /F 9 0 R >>", "/Resources 9 0 R")).expect(0x00CC00, 50, 50, "a missing object")
        RasterPage(page("", "/Resources 6 0 R")).expect(0x00CC00, 50, 50, "a form that is its own resources")
    }

    /** A font that is written in the dictionary that its own resources name holds no number, so only a count ends the ring. */
    @Test
    fun a_ring_of_direct_resources_ends() {
        val font = "/Subtype /Type3 /FontMatrix [0.001 0 0 0.001 0 0] /FontBBox [0 0 1 1] /CharProcs << >> /Encoding << >> /Resources << /Font 5 0 R >>"
        val page = smallPage("$orange /X Do", "/Font 5 0 R /XObject << /X 6 0 R >>", listOf(
            "<< /T << /Type /Font $font >> >>", form("0 0.8 0 rg 0 0 100 100 re f", isolated),
        ))
        RasterPage(page).expect(0x00CC00, 50, 50, "the form")
    }

    /** The mode is found at the end of a chain, and each group of the chain is isolated by it. */
    @Test
    fun a_blend_mode_at_the_end_of_a_chain_counts_for_every_group_of_it() {
        val chain = List(20) { form("/Y Do", "$isolated /Resources << /XObject << /Y ${6 + it} 0 R >> >>") }
        val page = smallPage("$orange /X Do", "/XObject << /X 5 0 R >>", chain + form(green, "/Resources << $multiply >>"))
        RasterPage(page).expect(0x00CC00, 50, 50, "the chain")
    }
}
