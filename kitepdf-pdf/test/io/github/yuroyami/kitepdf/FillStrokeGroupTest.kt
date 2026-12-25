package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A fill and the stroke of the same operator are a knockout group: the stroke replaces the fill under it (ISO 32000-1, 11.7.4.4, #1072). */
class FillStrokeGroupTest {

    private val orange = "1 0.6 0.2 rg 0 0 100 100 re f"

    private fun filledAndStroked(state: String, paint: String) =
        RasterPage(smallPage("$orange /A gs 1 0 0 rg 0 0.6 0 RG 20 w $paint", "/ExtGState << /A << $state >> >>"))

    @Test
    fun a_transparent_stroke_replaces_the_fill_under_it() {
        for (paint in listOf("20 20 60 60 re B", "20 20 60 60 re B*", "20 20 m 80 20 l 80 80 l 20 80 l b", "20 20 m 80 20 l 80 80 l 20 80 l b*")) {
            val page = filledAndStroked("/ca 0.5 /CA 0.5", paint)
            page.expect(0x809919, 15, 50, "$paint, outer half")
            page.expect(0x809919, 25, 50, "$paint, inner half")
            page.expect(0xFF4D19, 50, 50, "$paint, fill")
        }
    }

    @Test
    fun a_multiplied_stroke_replaces_the_fill_under_it() {
        val page = filledAndStroked("/BM /Multiply", "20 20 60 60 re B")
        page.expect(0x005C00, 15, 50, "outer half")
        page.expect(0x005C00, 25, 50, "inner half")
        page.expect(0xFF0000, 50, 50, "fill")
    }

    @Test
    fun each_part_keeps_its_own_alpha() {
        val page = filledAndStroked("/ca 0.5 /CA 1", "20 20 60 60 re B")
        page.expect(0x009900, 25, 50, "opaque stroke")
        page.expect(0xFF4D19, 50, 50, "fill")
    }

    @Test
    fun a_pattern_fill_is_one_object_of_the_group() {
        // Two overlapping paints of one cell, in a state whose fill is opaque and whose stroke is not.
        val cell = TestPdf.stream(
            "1 0 0 rg 0 0 100 100 re f /H gs 0 0 1 rg 0 0 100 100 re f",
            "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 100 100] /XStep 100 /YStep 100 /Resources << /ExtGState << /H << /ca 0.5 >> >> >>",
        )
        val page = RasterPage(smallPage(
            "$orange /A gs /Pattern cs /P scn 0 0.6 0 RG 20 w 20 20 60 60 re B",
            "/ExtGState << /A << /CA 0.5 >> >> /Pattern << /P 5 0 R >>", listOf(cell),
        ))
        page.expect(0x800080, 50, 50, "the cell composites in itself")
        page.expect(0x809919, 25, 50, "the stroke replaces it")
    }

    @Test
    fun text_that_fills_and_strokes_is_a_knockout_group_too() {
        val glyph = "/F 100 Tf 2 Tr 10 w 0 20 Td (I) Tj"
        val box = KitePath.Builder().apply { rectangle(300.0, 0.0, 400.0, 600.0) }.build()
        val page = RasterPage(
            smallPage(
                "$orange /A gs 1 0 0 rg 0 0.6 0 RG BT $glyph ET",
                "/ExtGState << /A << /ca 0.5 /CA 0.5 >> >> /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /HostSans >> >>",
            ),
            hostOutlines = { _, _ -> box },
        )
        // The glyph is the box from (30, 20) to (70, 80), and the stroke covers 25 to 35.
        page.expect(0x809919, 27, 50, "outer half")
        page.expect(0x809919, 33, 50, "inner half")
        page.expect(0xFF4D19, 50, 50, "fill")
    }

    /** The mask is the group's, so it cannot show the fill under an opaque stroke (#1396). */
    @Test
    fun an_opaque_stroke_under_a_soft_mask_replaces_the_fill() {
        val mask = form("0.5 g 0 0 100 100 re f", "/Group << /S /Transparency /CS /DeviceGray >>")
        val page = RasterPage(smallPage(
            "$orange /A gs 1 0 0 rg 0 0.6 0 RG 20 w 20 20 60 60 re B",
            "/ExtGState << /A << /SMask << /S /Luminosity /G 5 0 R >> >> >>", listOf(mask),
        ))
        page.expect(0x809919, 15, 50, "outer half")
        page.expect(0x809919, 25, 50, "inner half")
        page.expect(0xFF4D19, 50, 50, "fill")
    }

    @Test
    fun an_opaque_fill_and_stroke_opens_no_group() {
        val calls = TestPdf.calls(smallPage("1 0 0 rg 20 20 60 60 re B"))
        assertEquals(0, calls.count { it is RecordingCanvas.Call.PushGroup })
    }

    /** An opaque stroke covers the fill under it, group or not. */
    @Test
    fun an_opaque_stroke_opens_no_group_over_a_transparent_fill() {
        val calls = TestPdf.calls(smallPage("/A gs 1 0 0 rg 20 20 60 60 re B", "/ExtGState << /A << /ca 0.5 >> >>"))
        assertEquals(0, calls.count { it is RecordingCanvas.Call.PushGroup })
    }

    /** What the page cuts off needs no layer. */
    @Test
    fun the_group_covers_no_more_than_the_page() {
        val calls = TestPdf.calls(smallPage("/A gs 2 w -9000 -9000 20000 20000 re B", "/ExtGState << /A << /CA 0.5 >> >>"))
        val box = calls.filterIsInstance<RecordingCanvas.Call.PushGroup>().single().bbox
        assertTrue(box.left >= -5 && box.bottom >= -5 && box.right <= 105 && box.top <= 105, "$box")
    }
}
