package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** CSS expected values come from SVG 1.1, 6.4/6.6 and CSS 2.2, 5/6, not mutool (#89). */
class SvgStylesTest {
    private val red = RgbColor(1.0, 0.0, 0.0)
    private val green = RgbColor(0.0, 1.0, 0.0)
    private val blue = RgbColor(0.0, 0.0, 1.0)

    private fun calls(body: String): List<RecordingCanvas.Call> {
        val image = assertNotNull(SvgImage.parse("<svg width='100' height='100'>$body</svg>".encodeToByteArray()))
        val canvas = RecordingCanvas()
        image.render(canvas, KiteMatrix.IDENTITY)
        return canvas.calls
    }

    private fun fills(body: String) = calls(body).filterIsInstance<RecordingCanvas.Call.Fill>()
    private fun rect(attrs: String = "") = "<rect width='10' height='10' $attrs/>"

    @Test
    fun embedded_class_rule_paints_the_issue_fixture_green() {
        val fill = fills("<style>.cls-1 { fill: #00ff00; }</style>" + rect("class='cls-1'")).single()
        assertEquals(green, fill.color)
    }

    @Test
    fun selectors_match_type_id_and_whole_case_sensitive_class_tokens() {
        val drawn = fills("""
            <style>rect { fill: red } .color { fill: lime } #chosen { fill: blue }</style>
            ${rect("class='other color another'")}
            ${rect("class='colored'")}
            ${rect("class='COLOR'")}
            ${rect("id='chosen' class='color'")}
            <circle r='4'/>
        """.trimIndent())
        assertEquals(listOf(green, red, red, blue, RgbColor.BLACK), drawn.map { it.color })
    }

    @Test
    fun comma_lists_and_compound_selectors_require_all_components() {
        val drawn = fills("""
            <style>.a, circle { fill: red } rect.a.b#chosen { fill: lime }</style>
            ${rect("id='chosen' class='b a'")}
            ${rect("id='chosen' class='a'")}
            <circle class='b' r='4'/>
            ${rect("class='b'")}
        """.trimIndent())
        assertEquals(listOf(green, red, red, RgbColor.BLACK), drawn.map { it.color })
    }

    @Test
    fun specificity_precedes_source_order_and_only_matching_list_members_count() {
        val drawn = fills("""
            <style>
              #chosen { fill: lime } rect.a.b { fill: blue } .a { fill: red } rect { fill: black }
              #not-this-one, .a { stroke: red } .a.b { stroke: blue }
            </style>
            ${rect("id='chosen' class='a b'")}
            ${rect("class='a b'")}
        """.trimIndent())
        assertEquals(listOf(green, blue), drawn.map { it.color })
        val stroke = calls("""
            <style>#absent, .a { stroke: red } .a.b { stroke: blue }</style>
            ${rect("class='a b'")}
        """.trimIndent()).filterIsInstance<RecordingCanvas.Call.Stroke>().single()
        assertEquals(blue, stroke.color)
    }

    @Test
    fun presentation_hints_lose_to_universal_rules_and_inline_beats_normal_rules() {
        val drawn = fills("""
            <style>* { fill: lime } #chosen { fill: blue }</style>
            ${rect("fill='red'")}
            ${rect("id='chosen' fill='red' style='fill:lime'")}
        """.trimIndent())
        assertEquals(listOf(green, green), drawn.map { it.color })
    }

    @Test
    fun later_rules_sheets_and_duplicate_declarations_win_equal_specificity() {
        val drawn = fills("""
            <style>.a { fill: red; fill: lime } .a { fill: blue }</style>
            ${rect("class='a'")}
            <style>.a { fill: red; fill: lime }</style>
            ${rect("style='fill:red; fill:blue'")}
        """.trimIndent())
        assertEquals(listOf(green, blue), drawn.map { it.color }, "all style elements apply to the whole SVG")
    }

    @Test
    fun important_precedes_inline_normal_but_inline_important_wins() {
        val drawn = fills("""
            <style>#chosen { fill: red } .a { fill: lime ! important; fill: blue }</style>
            ${rect("id='chosen' class='a' style='fill:red'")}
            ${rect("class='a' style='fill:blue !IMPORTANT; fill:red'")}
            ${rect("class='a' style='fill:red !important; fill:blue !important'")}
        """.trimIndent())
        assertEquals(listOf(green, blue, blue), drawn.map { it.color })
    }

    @Test
    fun importance_is_compared_per_property_and_does_not_inherit_as_priority() {
        val drawn = calls("""
            <style>.parent { fill: blue !important; stroke: red } rect { fill: lime; stroke: blue !important }</style>
            <g class='parent'>${rect("style='stroke:red; stroke-width:3'")}</g>
        """.trimIndent())
        assertEquals(green, drawn.filterIsInstance<RecordingCanvas.Call.Fill>().single().color)
        val stroke = drawn.filterIsInstance<RecordingCanvas.Call.Stroke>().single()
        assertEquals(blue, stroke.color)
        assertEquals(3.0, stroke.lineWidth)
    }

    @Test
    fun inherited_paint_and_explicit_inherit_keep_computed_lengths() {
        val drawn = calls("""
            <style>.parent { fill: lime; stroke: blue; font-size: 10px; stroke-width: 2em } .child { fill: inherit; stroke-width: inherit; font-size: 30px }</style>
            <g class='parent'>${rect("class='child' fill='red' stroke-width='1'")}</g>
        """.trimIndent())
        assertEquals(green, drawn.filterIsInstance<RecordingCanvas.Call.Fill>().single().color)
        val stroke = drawn.filterIsInstance<RecordingCanvas.Call.Stroke>().single()
        assertEquals(blue, stroke.color)
        assertEquals(20.0, stroke.lineWidth, "inherit uses the parent's computed width, not 2em at the child's font size")
    }

    @Test
    fun explicit_inherit_keeps_the_parents_gradient_reference() {
        val drawn = fills("""
            <style>.parent { fill: url(#gradient) } rect { fill: inherit }</style>
            <defs><linearGradient id='gradient'><stop stop-color='lime'/></linearGradient></defs>
            <g class='parent'>${rect("fill='red'")}</g>
        """.trimIndent())
        assertEquals(green, drawn.single().color)
    }

    @Test
    fun styles_reach_tspans_and_inherited_current_color() {
        val drawn = calls("""
            <style>text { color: blue; fill: currentColor; font-size: 12px } .word { fill: lime; font-weight: bold }</style>
            <text y='20'>one<tspan class='word'>two</tspan></text>
        """.trimIndent()).filterIsInstance<RecordingCanvas.Call.Glyphs>()
        assertEquals(listOf(blue, green), drawn.map { it.color })
        assertEquals(listOf(12.0, 12.0), drawn.map { it.fontSize })
        assertTrue(drawn[1].fontSpec.bold)
    }

    @Test
    fun display_hides_the_subtree_but_visibility_can_be_overridden() {
        val drawn = fills("""
            <style>.gone { display:none } .hidden { visibility:hidden } .shown { visibility:visible; fill:lime }</style>
            <g class='gone'>${rect("class='shown'")}</g>
            <g class='hidden'>${rect()}${rect("class='shown'")}</g>
        """.trimIndent())
        assertEquals(listOf(green), drawn.map { it.color })
    }

    @Test
    fun definitions_gradient_stops_transform_and_clip_use_the_cascade() {
        val drawn = calls("""
            <style>.ink { fill: url(#gradient); transform: translate(7,9); clip-path: url(#clip) } stop { stop-color: lime }</style>
            <defs>
              <linearGradient id='gradient'><stop offset='0' stop-color='red'/><stop offset='1' stop-color='blue'/></linearGradient>
              <clipPath id='clip'>${rect()}</clipPath>
              <rect id='shape' class='ink' width='10' height='10'/>
            </defs>
            <use href='#shape'/>
        """.trimIndent())
        assertEquals(green, drawn.filterIsInstance<RecordingCanvas.Call.Fill>().single().color)
        val clip = drawn.filterIsInstance<RecordingCanvas.Call.PushClip>().single()
        val bounds = clip.path.segments.filterIsInstance<KitePath.Segment.MoveTo>().first()
        assertEquals(7.0, bounds.x)
        assertEquals(9.0, bounds.y)
    }

    @Test
    fun comments_cdata_and_property_case_preserve_declaration_boundaries() {
        val drawn = calls("""
            <defs><style type='text/css'><![CDATA[
              /* before */ .a { FiLl: rgb(0, 255, 0); /* inside */ STROKE: blue; stroke-width: 2 }
            ]]></style></defs>
            ${rect("class='a' style='font-family: &quot;a;b:c&quot;; fill:lime'")}
        """.trimIndent())
        assertEquals(green, drawn.filterIsInstance<RecordingCanvas.Call.Fill>().single().color)
        assertEquals(blue, drawn.filterIsInstance<RecordingCanvas.Call.Stroke>().single().color)
    }

    @Test
    fun quoted_semicolons_colons_and_comment_markers_stay_inside_a_value() {
        val glyphs = calls("""
            <style>text { font-family: "a;b:c/*d*/"; fill: lime }</style>
            <text y='20'>word</text>
        """.trimIndent()).filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        assertEquals("\"a;b:c/*d*/\"", glyphs.fontSpec.name)
        assertEquals(green, glyphs.color)
    }

    /** Chromium 159 fills the eight squares with these colours (#1358). */
    @Test
    fun combinators_attributes_and_places_select() {
        val drawn = fills("""
            <style>
              g rect { fill:#010101 } svg > rect { fill:#020202 } rect + rect { fill:#030303 } g ~ rect { fill:#040404 }
              [data-n="5"] { fill:#050505 } rect:nth-child(4) { fill:#060606 } g > rect:not(.x):last-child { fill:#070707 }
              g .x { fill:#080808 } .x { fill:#090909 } :is(#q, circle).y { fill:#0a0a0a } #none, :hover { fill:red }
            </style>
            ${rect()}<g>${rect()}${rect()}${rect("class='x'")}${rect("data-n='5'")}${rect()}</g>${rect("class='x'")}${rect("id='q' class='y'")}
        """.trimIndent())
        assertEquals(listOf(2, 1, 3, 8, 6, 7, 6, 10), drawn.map { (it.color.r * 255 + 0.5).toInt() })
    }

    @Test
    fun unsupported_selectors_and_at_rules_that_do_not_hold_cannot_leak_styles() {
        val drawn = fills("""
            <style>
              @import url('anything.css');
              @media print { rect { fill: red !important } @supports (display:grid) { .a { fill: red } } }
              @supports not (display:grid) { rect { fill:red !important } } @font-face { rect { fill:red } } @page { rect { fill:red } }
              g ! rect { fill:red } g >> rect { fill:red } rect::before { fill:red }
              [class!=a] { fill:red } .a:hover { fill:red } svg|rect { fill:red }
              .a, :unknown { fill:red } .a, { fill:red } .a\:b { fill:red }
              .a { fill:lime }
            </style>
            <g>${rect("class='a'")}${rect()}</g>
        """.trimIndent())
        assertEquals(listOf(green, RgbColor.BLACK), drawn.map { it.color })
    }

    @Test
    fun a_valid_selector_that_matches_nothing_does_not_take_its_rule_along() {
        for (selector in listOf(
            "rect, rect::before", "rect, rect:after", "rect, rect::-webkit-scrollbar", "rect, ::part(a, b)", "rect, rect::selection:hover", "rect:not(:checked)", "rect:not(:enabled, :disabled)",
            ":is(rect, :unheard-of)", ":where(::before, rect)", ":is(!, 'a)', rect)", "#\\31 23", "[id='123' s]", "a:link > rect", "a:any-link rect",
        )) assertEquals(green, fills("<style>$selector { fill: lime }</style><a href='#'>${rect("id='123'")}</a>").single().color, selector)
        for (selector in listOf("rect, rect::unheard-of", "rect, :not(::before)", "rect, rect::before g", "rect, :not(:unheard-of)", "rect::before", ":is()", "rect:checked")) {
            assertEquals(RgbColor.BLACK, fills("<style>$selector { fill: lime }</style><a href='#'>${rect("id='123'")}</a>").single().color, selector)
        }
    }

    @Test
    fun a_sheet_that_nests_without_end_costs_its_own_rule_only() {
        for (open in listOf(":not(", ":is(", ":where(:not(", "@media screen {", "g ")) {
            val sheet = "rect { fill: lime } ${open.repeat(100_000)} rect { fill: red }"
            assertEquals(green, fills("<style>$sheet</style>" + rect()).single().color, open)
        }
    }

    @Test
    fun unsupported_stylesheet_types_and_media_do_not_apply() {
        val drawn = fills("""
            <style type='text/other'>rect { fill:red }</style>
            <style media='print'>rect { fill:red }</style>
            <style media='screen and (min-width:9999px)'>rect { fill:red }</style>
            <style media='screen, print'>rect { fill:lime }</style>
            ${rect()}
        """.trimIndent())
        assertEquals(green, drawn.single().color)
    }

    @Test
    fun the_rules_inside_a_media_block_that_holds_apply() {
        fun colour(condition: String) = fills("<style>rect { fill:lime } $condition { rect { fill:blue } }</style>${rect()}").single().color
        val holds = listOf(
            "@media screen", "@media all", "@MEDIA Screen", "@media only screen and (min-width: 10px)", "@media print, screen", "@media not print",
            "@media (prefers-color-scheme: light)", "@media (prefers-reduced-motion: no-preference)", "@media screen { @media (max-width: 9999px)",
            "@supports (display: grid)", "@layer base",
        )
        for (c in holds) assertEquals(RgbColor(0.0, 0.0, 1.0), colour(c), c)
        for (c in listOf("@media print", "@media (prefers-color-scheme: dark)", "@media not screen", "@media (unheard-of)", "@media not (unheard-of)", "@media (min-width: 9999px)")) {
            assertEquals(green, colour(c), c)
        }
    }

    /** The style sheet and the shapes of a flowchart as Mermaid 11 writes them, with the labels left out (#1358). */
    @Test
    fun a_mermaid_flowchart_draws_its_boxes_in_colour_and_its_edges_as_lines() {
        val chart = """<svg id="m" xmlns="http://www.w3.org/2000/svg" width="100" height="100" class="flowchart"><style>
            #m{font-family:"trebuchet ms",verdana,arial,sans-serif;font-size:16px;fill:#333;}@keyframes edge-animation-frame{from{stroke-dashoffset:0;}}
            #m .edge-thickness-normal{stroke-width:1px;}#m .edge-pattern-solid{stroke-dasharray:0;}#m .marker{fill:#333333;stroke:#333333;}
            #m .node rect,#m .node circle,#m .node ellipse,#m .node polygon,#m .node path{fill:#ECECFF;stroke:#9370DB;stroke-width:1px;}
            #m .flowchart-link{stroke:#333333;fill:none;}#m :root{--mermaid-font-family:"trebuchet ms",verdana,arial,sans-serif;}</style>
            <g><g class="edgePaths"><path d="M50 30L70 50L50 70" id="L_A_B_0" class="edge-thickness-normal edge-pattern-solid flowchart-link"/></g>
            <g class="nodes"><g class="node default" transform="translate(50, 20)"><rect class="basic label-container" x="-30" y="-10" width="60" height="20"/></g>
            <g class="node default" transform="translate(50, 80)"><rect class="basic label-container" x="-30" y="-10" width="60" height="20"/></g></g></g></svg>"""
        val calls = RecordingCanvas().also { SvgImage.parse(chart.encodeToByteArray())!!.render(it, KiteMatrix.IDENTITY) }.calls
        val boxes = calls.filterIsInstance<RecordingCanvas.Call.Fill>()
        assertEquals(listOf(0xECECFF, 0xECECFF), boxes.map { rgb(it.color) }, "the edge has no fill")
        assertEquals(listOf(0x333333, 0x9370DB, 0x9370DB), calls.filterIsInstance<RecordingCanvas.Call.Stroke>().map { rgb(it.color) })
    }

    private fun rgb(c: RgbColor) = listOf(c.r, c.g, c.b).fold(0) { sum, v -> sum * 256 + (v * 255 + 0.5).toInt() }

    @Test
    fun invalid_declarations_do_not_displace_valid_fallbacks_or_hide_siblings() {
        val drawn = fills("""
            <style>.a { fill:lime; fill:nonsense; fill:; fill:blue !not-important; unknown:x } .b { fill:blue }</style>
            ${rect("class='a'")}${rect("class='b'")}
        """.trimIndent())
        assertEquals(listOf(green, blue), drawn.map { it.color })
    }

    @Test
    fun a_slant_with_an_angle_is_a_slant_and_a_text_of_no_size_shows_nothing() {
        val (slanted, wrong, none) = listOf("font-style:oblique 10deg", "font-style:oblique ten", "font-size:0").map { style ->
            calls("<text y='20' style='$style'>a</text>").filterIsInstance<RecordingCanvas.Call.Glyphs>().single()
        }
        assertEquals(listOf(true, false), listOf(slanted, wrong).map { it.fontSpec.italic })
        assertTrue(none.fontSize < 0.001)
    }
}
