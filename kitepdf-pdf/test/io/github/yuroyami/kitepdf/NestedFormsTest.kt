package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.KiteWarningSink
import io.github.yuroyami.kitepdf.core.KiteWarnings
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A page that nests [levels] times, in turn a transparency group, a tiling cell, a Type 3 glyph and a soft mask
 * group, each inside the one before, and then paints a red square: the nesting that takes the most stack.
 */
internal fun deeplyNestedPage(levels: Int): ByteArray {
    // Level n is drawn by object 5 + 2 n; a glyph also takes a font, and a mask a group to paint under it.
    val objects = ArrayList<Any>()
    val gray = "/Group << /S /Transparency /CS /DeviceGray >>"
    fun resources(next: Int): String {
        val n = 5 + 2 * next
        return "/XObject << /X $n 0 R >> /Pattern << /P $n 0 R >> /Font << /T ${n + 1} 0 R >> /ExtGState << /G << /SMask << /S /Luminosity /G $n 0 R >> >> >>"
    }
    fun draw(next: Int): String = when {
        next >= levels -> "1 0 0 rg 0 0 100 100 re f"
        next % 4 == 0 -> "/X Do"
        next % 4 == 1 -> "/Pattern cs /P scn 0 0 100 100 re f"
        next % 4 == 2 -> "BT /T 100 Tf (a) Tj ET"
        else -> "/G gs 1 g 0 0 100 100 re f"
    }
    for (i in 0 until levels) {
        val inner = resources(i + 1)
        objects += when (i % 4) {
            0 -> form(draw(i + 1), "$gray /Resources << $inner >>")
            1 -> tilingPattern(draw(i + 1), 100, inner)
            2 -> TestPdf.stream("1000 0 d0 10 0 0 10 0 0 cm ${draw(i + 1)}")
            else -> form(draw(i + 1), "$gray /Resources << $inner >>")
        }
        objects += if (i % 4 == 2) type3Font(5 + 2 * i, "/Resources << $inner >>") else "null"
    }
    return smallPage(draw(0), resources(0), objects)
}

/** Forms nested in forms: each paints, one that draws itself paints once, and the depth limit warns (#1069). */
class NestedFormsTest {

    /** [count] forms, each inside the one before; form n paints a stripe at x = 4 n. */
    private fun nestedForms(count: Int, group: String = ""): ByteArray = smallPage(
        "/X Do", "/XObject << /X 5 0 R >>",
        List(count) { i ->
            val inner = if (i + 1 < count) "/Resources << /XObject << /X ${6 + i} 0 R >> >>" else "/Resources << >>"
            form("${4 * (i + 1) - 4} 0 2 100 re f" + if (i + 1 < count) " /X Do" else "", "$inner $group")
        },
    )

    @Test
    fun twenty_five_nested_forms_all_paint() {
        for (group in listOf("", "/Group << /S /Transparency >>")) {
            val fills = TestPdf.calls(nestedForms(25, group)).count { it is RecordingCanvas.Call.Fill }
            assertEquals(25, fills, "with '$group'")
        }
    }

    @Test
    fun a_form_that_draws_itself_paints_once() {
        val pdf = smallPage("/X Do 0 0 1 rg 0 0 5 5 re f", "/XObject << /X 5 0 R >>", listOf(form("10 10 5 5 re f /X Do", "/Resources << /XObject << /X 5 0 R >> >>")))
        assertEquals(2, TestPdf.calls(pdf).count { it is RecordingCanvas.Call.Fill })
        // Two forms that draw each other end after one round as well.
        val ring = smallPage("/X Do 0 0 1 rg 0 0 5 5 re f", "/XObject << /X 5 0 R >>", listOf(
            form("10 10 5 5 re f /Y Do", "/Resources << /XObject << /Y 6 0 R >> >>"),
            form("20 10 5 5 re f /X Do", "/Resources << /XObject << /X 5 0 R >> >>"),
        ))
        assertEquals(3, TestPdf.calls(ring).count { it is RecordingCanvas.Call.Fill })
    }

    @Test
    fun a_form_drawn_twice_side_by_side_paints_twice() {
        val pdf = smallPage("/X Do /X Do", "/XObject << /X 5 0 R >>", listOf(form("10 10 5 5 re f")))
        assertEquals(2, TestPdf.calls(pdf).count { it is RecordingCanvas.Call.Fill })
    }

    @Test
    fun nesting_past_the_limit_is_cut_with_one_warning() {
        val warnings = ArrayList<String>()
        val before = KiteWarnings.sink
        KiteWarnings.sink = KiteWarningSink { warnings += it }
        try {
            val fills = TestPdf.calls(nestedForms(200)).count { it is RecordingCanvas.Call.Fill }
            assertTrue(fills in 25 until 200, "$fills forms painted")
        } finally {
            KiteWarnings.sink = before
        }
        assertEquals(1, warnings.count { "nested" in it }, warnings.toString())
    }

    @Test
    fun a_soft_mask_shares_the_one_warning() {
        val warnings = ArrayList<String>()
        val before = KiteWarnings.sink
        KiteWarnings.sink = KiteWarningSink { warnings += it }
        try {
            RasterPage(deeplyNestedPage(40), scale = 1)
            // Two paints under one mask, whose group nests past the limit.
            RasterPage(smallPage(
                "/G gs 0 0 40 40 re f /X Do 50 50 40 40 re f",
                "/ExtGState << /G << /SMask << /S /Luminosity /G 5 0 R >> >> >> /XObject << /X 5 0 R >>",
                List(40) { i -> form(if (i < 39) "/X Do" else "1 g 0 0 100 100 re f", "/Group << /S /Transparency /CS /DeviceGray >> /Resources << /XObject << /X ${6 + i} 0 R >> >>") },
            ), scale = 1)
        } finally {
            KiteWarnings.sink = before
        }
        assertEquals(2, warnings.count { "nested" in it }, "one for each page: $warnings")
    }
}
