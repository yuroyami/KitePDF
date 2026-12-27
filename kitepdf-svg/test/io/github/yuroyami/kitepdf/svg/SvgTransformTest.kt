package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.KiteRaster
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.toRaster
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The transforms of CSS on a still SVG (CSS Transforms 1 and 2, SVG 2, 8.5; #1344). The numbers are the
 * box of the red pixels, left, top, right and bottom, in the picture that Chromium 159 draws.
 */
class SvgTransformTest {

    @Test
    fun shapes_turn_around_their_origin_with_every_function_and_unit() = check("""
        # origin_css: 20 40 60 60
        <rect x="40" y="40" width="20" height="40" fill="#f00" style="transform:rotate(90deg);transform-origin:50px 50px"/>
        # origin_attr: 20 40 60 60
        <rect x="40" y="40" width="20" height="40" fill="#f00" transform="rotate(90)" transform-origin="50 50"/>
        # origin_attr_units: 20 40 60 60
        <rect x="40" y="40" width="20" height="40" fill="#f00" transform="rotate(90)" transform-origin="50px 50px"/>
        # origin_css_nounit: empty
        <rect x="40" y="40" width="20" height="40" fill="#f00" style="transform:rotate(90deg);transform-origin:50 50"/>
        # translatex: 60 0 80 100
        <rect width="20" height="100" fill="#f00" style="transform:translateX(60px)"/>
        # turn: 0 40 50 60
        <g transform="translate(50 50)"><rect x="-10" width="20" height="50" fill="#f00" style="transform:rotate(.25turn)"/></g>
        # css_error_fallback: 60 0 80 100
        <rect width="20" height="100" fill="#f00" transform="translate(60)" style="transform:foo(3)"/>
        # fillbox: 70 0 80 30
        <rect x="60" y="10" width="30" height="10" fill="#f00" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/>
        # fillbox_noorigin: 30 40 40 70
        <rect x="40" y="40" width="30" height="10" fill="#f00" style="transform:rotate(90deg);transform-box:fill-box"/>
        # fillbox_attr: 80 60 90 90
        <rect x="60" y="10" width="30" height="10" fill="#f00" transform="rotate(90)" transform-origin="center" transform-box="fill-box"/>
        # viewbox_center: 80 60 90 90
        <rect x="60" y="10" width="30" height="10" fill="#f00" style="transform:rotate(90deg);transform-origin:center"/>
        # percent: 50 35 80 45
        <rect x="0" y="10" width="30" height="10" fill="#f00" style="transform:translate(50%,25%)"/>
        # percent_fill: 15 20 45 30
        <rect x="0" y="10" width="30" height="10" fill="#f00" style="transform:translate(50%,100%);transform-box:fill-box"/>
        # separate: 40 20 50 80
        <rect x="10" y="10" width="30" height="10" fill="#f00" style="translate:20px 10px;rotate:90deg;scale:2 1;transform:translateX(5px);transform-origin:20px 20px"/>
        # separate_attr: 10 10 40 20
        <rect x="10" y="10" width="30" height="10" fill="#f00" translate="20 10" rotate="90" scale="2"/>
        # rotate_nounit: 20 20 80 40
        <rect x="10" y="10" width="30" height="10" fill="#f00" style="rotate:20;translate:30 30;scale:2"/>
        # rotate_axis: 5 10 20 20
        <rect x="10" y="10" width="30" height="10" fill="#f00" style="rotate:y 60deg"/>
        # em: 20 96 40 100
        <g font-size="10"><rect width="20" height="20" fill="#f00" style="transform:translate(2em,1in)"/></g>
        # grad: 1 8 35 42
        <rect x="10" width="40" height="10" fill="#f00" style="transform:rotate(50grad)"/>
        # important: empty
        <rect x="40" y="40" width="20" height="40" fill="#f00" transform-origin="50 50" transform="rotate(90)" style="transform-origin:0 0"/>
        # inherit: 40 0 60 20
        <g style="transform:translate(20px,0)"><rect width="20" height="20" fill="#f00" style="transform:inherit"/></g>
        # group_fillbox: 82 7 87 37
        <g style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"><rect x="60" y="10" width="30" height="5" fill="#f00"/><circle cx="70" cy="30" r="4" transform="translate(5)" fill="#00f"/></g>
        # group_nested_fillbox: 54 10 84 20
        <g style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"><rect x="50" y="10" width="30" height="10" fill="#f00" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/><circle cx="70" cy="30" r="4" fill="#00f"/></g>
        # line_fillbox: 47 0 53 60
        <line x1="20" y1="30" x2="80" y2="30" stroke="#f00" stroke-width="6" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/>
        # nested_svg: 52 40 60 60
        <svg x="20" y="20" width="40" height="40" viewBox="0 0 10 10"><rect x="5" width="5" height="2" fill="#f00" style="transform:rotate(90deg);transform-origin:center"/></svg>
        # nested_svg_self: 70 20 80 50
        <svg x="20" y="20" width="40" height="20" style="transform:rotate(90deg);transform-origin:center"><rect width="30" height="10" fill="#f00"/></svg>
        # matrix3d: 30 10 57 50
        <rect width="20" height="20" fill="#f00" style="transform:translate3d(30px,10px,5px) scaleY(2) skewX(20deg)"/>
        # keyword_right: empty
        <rect x="40" y="40" width="20" height="40" fill="#f00" style="transform:rotate(90deg);transform-origin:right 40px top 10px"/>
        # keyword_top: 70 20 80 40
        <rect x="40" y="40" width="20" height="40" fill="#f00" style="transform:scale(.5);transform-origin:top right"/>
        # use_fillbox_g: 10 10 50 60
        <g style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"><use href="#r" x="20" y="30"/></g><rect id="r" x="10" y="10" width="30" height="10" fill="#f00"/>
        # use_target_fillbox: 20 0 70 60
        <rect id="r" x="10" y="10" width="30" height="10" fill="#f00" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/><use href="#r" x="40" y="30"/>
        # use_plain: 40 30 50 60
        <defs><rect id="r" x="10" y="10" width="30" height="10" fill="#f00"/></defs><use href="#r" x="20" y="30" style="transform:rotate(90deg);transform-origin:45px 45px"/>
        # content_box: 52 12 58 38
        <rect x="60" y="10" width="30" height="10" fill="#f00" stroke="#00f" stroke-width="4" style="transform:rotate(90deg);transform-origin:0 0;transform-box:content-box"/>
        # border_box: 48 12 54 38
        <rect x="60" y="10" width="30" height="10" fill="#f00" stroke="#00f" stroke-width="4" style="transform:rotate(90deg);transform-origin:0 0;transform-box:border-box"/>
        # group_strokebox: 48 12 54 38
        <g style="transform:rotate(90deg);transform-origin:0 0;transform-box:stroke-box"><rect x="60" y="10" width="30" height="10" fill="#f00" stroke="#00f" stroke-width="4"/></g>
        # rotate_vec: 20 10 30 40
        <rect x="10" y="10" width="30" height="10" fill="#f00" style="rotate:0 0 1 90deg;transform-origin:20px 20px"/>
        # scale_percent: 20 5 80 10
        <rect x="10" y="10" width="30" height="10" fill="#f00" style="scale:200% 50%"/>
        # image_fill_box: 30 10 50 50
        <image x="20" y="20" width="40" height="20" preserveAspectRatio="none" href="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAYAAACp8Z5+AAAAHklEQVR4AYTIsQkAAADCsOL/P+sqLha6RAb3YvoQAAAA///DVnJmAAAABklEQVQDANvLCAFlE5bJAAAAAElFTkSuQmCC" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/>
        # use_fill_box: 40 30 50 60
        <defs><rect id="r" x="10" y="10" width="30" height="10" fill="#f00"/></defs><use href="#r" x="20" y="30" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/>
    """)

    /** The functions of space work together before the page shows them (#1471). */
    @Test
    fun shapes_turn_in_space_and_by_math_functions() = check("""
        # space_back: 40 30 70 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:rotateX(60deg) rotateX(-60deg)"/>
        # space_twice: 40 35 70 45
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:rotateX(45deg) rotateX(15deg)"/>
        # space_lift: 65 30 80 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:rotateY(60deg) translateZ(20px)"/>
        # space_axis: 41 29 69 51
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:rotate3d(1,1,0,60deg)"/>
        # space_scale: 29 30 81 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:rotateY(60deg) scaleZ(2) rotateY(-60deg)"/>
        # space_matrix3d: 65 30 80 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:matrix3d(.5,0,-.866,0,0,1,0,0,.866,0,.5,0,0,0,0,1) translateZ(20px)"/>
        # space_separate: 65 30 80 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;rotate:y 60deg;transform:translateZ(20px)"/>
        # space_eye: 45 25 65 55
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:perspective(400px) rotate(90deg)"/>
        # space_percent: 40 30 70 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:translate3d(10px,20px,10%)"/>
        # calc_angle: 45 25 65 55
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:rotate(calc(45deg * 2))"/>
        # calc_length: 50 40 80 60
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:translate(calc(50% - 5px),calc(5px + 5px))"/>
        # calc_least: 45 40 75 60
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:translate(min(50%,5px),max(50%,5px))"/>
        # calc_scale: 32 30 78 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:scale(calc(1 + .5),calc(50% * 2))"/>
        # calc_rotate: 45 25 65 55
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;rotate:calc(45deg + 45deg)"/>
        # calc_translate: 50 45 80 65
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;translate:calc(5px * 2) calc(50% + 5px)"/>
        # calc_origin: 50 20 70 50
        <rect x="40" y="30" width="30" height="20" fill="#f00" style="transform-box:fill-box;transform-origin:center;transform:rotate(90deg);transform-origin:calc(100% - 10px) calc(5px + 5px)"/>
    """)

    @Test
    fun clip_paths_and_masks_turn_as_the_shapes_do() = check("""
        # clip: 20 40 60 60
        <clipPath id="c"><rect x="40" y="40" width="20" height="40" style="transform:rotate(90deg);transform-origin:50px 50px"/></clipPath><rect width="100" height="100" fill="#f00" clip-path="url(#c)"/>
        # clip_fillbox: 70 0 80 30
        <clipPath id="c"><rect x="60" y="10" width="30" height="10" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/></clipPath><rect width="100" height="100" fill="#f00" clip-path="url(#c)"/>
        # clippath_origin: 20 40 60 60
        <clipPath id="c" style="transform:rotate(90deg);transform-origin:50px 50px"><rect x="40" y="40" width="20" height="40"/></clipPath><rect width="100" height="100" fill="#f00" clip-path="url(#c)"/>
        # clippath_fillbox: 70 0 80 30
        <clipPath id="c" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"><rect x="60" y="10" width="30" height="10"/></clipPath><rect width="100" height="100" fill="#f00" clip-path="url(#c)"/>
        # clip_use: 70 20 80 50
        <defs><rect id="r" x="60" y="10" width="30" height="10" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/></defs><clipPath id="c"><use href="#r" y="20"/></clipPath><rect width="100" height="100" fill="#f00" clip-path="url(#c)"/>
        # mask: 70 0 80 30
        <mask id="c" maskUnits="userSpaceOnUse" width="100" height="100"><rect x="60" y="10" width="30" height="10" fill="#fff" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/></mask><rect width="100" height="100" fill="#f00" mask="url(#c)"/>
        # group_clip_obb: 45 15 50 75
        <clipPath id="c" clipPathUnits="objectBoundingBox"><rect width=".5" height="1"/></clipPath><g clip-path="url(#c)"><rect x="20" y="40" width="60" height="10" fill="#f00" style="transform:rotate(90deg);transform-origin:center;transform-box:fill-box"/></g>
    """)

    @Test
    fun gradients_and_patterns_have_an_origin_of_their_own() = check("""
        # grad_attr_origin: 50 0 100 100
        <linearGradient id="g" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="rotate(180)" transform-origin="40 40"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect width="100" height="100" fill="url(#g)"/>
        # grad_css: 50 0 100 100
        <linearGradient id="g" gradientUnits="userSpaceOnUse" x1="0" x2="100" style="transform:rotate(180deg);transform-origin:40px 40px"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect width="100" height="100" fill="url(#g)"/>
        # grad_css_over_attr: 50 0 100 100
        <linearGradient id="g" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="translate(20)" style="transform:rotate(180deg);transform-origin:40px 40px"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect width="100" height="100" fill="url(#g)"/>
        # grad_css_sep: 30 0 100 100
        <linearGradient id="g" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="translate(20)" style="rotate:180deg;transform-origin:40% 50%"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect width="100" height="100" fill="url(#g)"/>
        # grad_fillbox: 10 0 70 100
        <linearGradient id="g" gradientUnits="userSpaceOnUse" x1="0" x2="100" style="transform:rotate(180deg);transform-origin:center;transform-box:fill-box"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect x="10" width="60" height="100" fill="url(#g)"/>
        # grad_obb: 50 0 80 100
        <linearGradient id="g"  gradientTransform="rotate(180)" transform-origin=".4 .5"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect x="20" width="60" height="100" fill="url(#g)"/>
        # grad_obb_percent: 50 0 80 100
        <linearGradient id="g"  gradientTransform="rotate(180)" style="transform-origin:.4% 50%"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect x="20" width="60" height="100" fill="url(#g)"/>
        # grad_transform_attr: 0 0 30 100
        <linearGradient id="g" gradientUnits="userSpaceOnUse" x1="0" x2="100" transform="translate(30)"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><rect width="100" height="100" fill="url(#g)"/>
        # grad_href: 50 0 100 100
        <linearGradient id="h" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="rotate(180)" transform-origin="40 50"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><linearGradient id="g" href="#h" /><rect width="100" height="100" fill="url(#g)"/>
        # grad_href_origin: 0 0 100 100
        <linearGradient id="h" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="rotate(180)"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><linearGradient id="g" href="#h" transform-origin="40 50"/><rect width="100" height="100" fill="url(#g)"/>
        # grad_href_origin2: 10 0 100 100
        <linearGradient id="h" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="rotate(180)" transform-origin="20 50"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><linearGradient id="g" href="#h" transform-origin="40 50"/><rect width="100" height="100" fill="url(#g)"/>
        # grad_href_css: 0 0 60 100
        <linearGradient id="h" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="rotate(180)" transform-origin="40 50"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><linearGradient id="g" href="#h" style="transform:translate(30px)"/><rect width="100" height="100" fill="url(#g)"/>
        # grad_href_cssorigin: 50 0 100 100
        <linearGradient id="h" gradientUnits="userSpaceOnUse" x1="0" x2="100" style="transform:rotate(180deg);transform-origin:40px 50px"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><linearGradient id="g" href="#h" /><rect width="100" height="100" fill="url(#g)"/>
        # grad_href_sep: 0 0 60 100
        <linearGradient id="h" gradientUnits="userSpaceOnUse" x1="0" x2="100" gradientTransform="rotate(180)" transform-origin="40 50"><stop offset=".3" stop-color="#f00"/><stop offset=".3" stop-color="#00f"/></linearGradient><linearGradient id="g" href="#h" style="translate:30px"/><rect width="100" height="100" fill="url(#g)"/>
        # pattern_origin: 50 0 80 100
        <pattern id="g" patternUnits="userSpaceOnUse" width="100" height="100" patternTransform="rotate(180)" transform-origin="40 40"><rect width="30" height="100" fill="#f00"/></pattern><rect width="100" height="100" fill="url(#g)"/>
        # pattern_css: 50 0 80 100
        <pattern id="g" patternUnits="userSpaceOnUse" width="100" height="100" style="transform:rotate(180deg);transform-origin:40px 40px"><rect width="30" height="100" fill="#f00"/></pattern><rect width="100" height="100" fill="url(#g)"/>
    """)

    /**
     * The attribute takes what a style takes. Browsers and librsvg read only plain numbers there and drop the
     * rest. A function in error does nothing, and the others in the list go on.
     */
    @Test
    fun the_attribute_takes_the_functions_and_units_of_css() {
        for ((transform, expected) in listOf(
            "translateX(60px)" to listOf(70, 10, 80, 20), "translateY(.25in)" to listOf(10, 34, 20, 44), "translate(50% 10%)" to listOf(60, 20, 70, 30),
            "rotate(.25turn 50 50)" to listOf(80, 10, 90, 20), "rotate(100grad,50,50)" to listOf(80, 10, 90, 20), "scaleX(3)" to listOf(30, 10, 60, 20),
            "scale(200% 1)" to listOf(20, 10, 40, 20), "translate(1e1-5)" to listOf(20, 5, 30, 15), "matrix(1,0 0,1 5,6)" to listOf(15, 16, 25, 26),
            "foo(1) translate(60)" to listOf(70, 10, 80, 20), "translate(60,,5,7)" to listOf(70, 15, 80, 25), "translate(20) translate(" to listOf(30, 10, 40, 20),
        )) {
            val page = SvgDocument.open(svg("<rect x='10' y='10' width='10' height='10' fill='#f00' transform='$transform'/>")).pages.single()
            assertEquals(expected, redBox(page), transform)
        }
    }

    /** A script that moves what is in a group moves the middle that the group turns around. */
    @Test
    fun the_geometry_measures_again_after_a_change() {
        val root = assertNotNull(SvgImage.parse(svg("<g id='g' style='transform:scale(2);transform-origin:center;transform-box:fill-box'><rect id='r' x='30' y='30' width='10' height='10'/></g>"))).root
        val geometry = SvgGeometry(root)
        val rect = all(root).single { it.tag == "rect" }
        fun box() = assertNotNull(geometry.imageBox(rect)).let { listOf(it.left, it.bottom, it.right, it.top) }
        assertEquals(listOf(25.0, 25.0, 45.0, 45.0), box())
        rect.attrs = rect.attrs + ("x" to "60")
        geometry.attributeChanged(rect, "x")
        assertEquals(listOf(55.0, 25.0, 75.0, 45.0), box())
        assertEquals(listOf("rect", null), listOf(geometry.elementAt(56.0, 26.0)?.tag, geometry.elementAt(26.0, 26.0)?.tag))
    }

    /** The outermost svg is a box of CSS: a style turns it around its middle, outside of its viewBox (CSS Transforms 1, 6). */
    @Test
    fun the_outermost_svg_turns_as_a_box() = check("""
        # r_css: 51 22 85 56
        <svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" viewBox="0 0 50 50" style="transform:rotate(45deg)"><rect x="20" y="10" width="15" height="10" fill="#f00"/></svg>
        # r_css_origin: 1 43 35 77
        <svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" viewBox="0 0 50 50" style="transform:rotate(45deg);transform-origin:0 0"><rect x="20" y="10" width="15" height="10" fill="#f00"/></svg>
        # r_translate: 60 20 90 40
        <svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" viewBox="0 0 50 50" style="transform:translate(20px,0)"><rect x="20" y="10" width="15" height="10" fill="#f00"/></svg>
        # r_attr_origin: 1 43 35 77
        <svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" viewBox="0 0 50 50" transform="rotate(45)" transform-origin="0 0"><rect x="20" y="10" width="15" height="10" fill="#f00"/></svg>
    """)

    /** A frame writes the whole matrix of what moves, so an origin or a separate property must not count again on top of it. */
    @Test
    fun a_frame_applies_each_part_once() {
        val style = "translate:10px 0;rotate:90deg;scale:.5;transform-origin:40px 50px !important;transform-box:fill-box !important"
        val box = "<rect id='r' x='20' y='30' width='20' height='10' transform='translate(5 5)' fill='#f00' style='$style'"
        val still = SvgDocument.open(svg("$box/>")).pages.single()
        val moves = SvgDocument.open(svg("<style>@keyframes a{from,to{transform:translate(5px,5px)}}#r{animation:a 1s infinite}</style>$box/>")).pages.single()
        assertTrue(near(assertNotNull(redBox(still)), assertNotNull(redBox(assertNotNull(moves.motion).at(500)))))
        val pushed = SvgDocument.open(svg("$box><animateMotion from='0 0' to='-40 0' dur='1s' fill='freeze'/></rect>")).pages.single()
        val before = assertNotNull(redBox(still))
        assertTrue(near(before.mapIndexed { i, v -> if (i % 2 == 0) v - 40 else v }, assertNotNull(redBox(assertNotNull(pushed.motion).at(1_000)))))
    }

    /** Groups in each other ask for each other's boxes, and none is measured twice. */
    @Test
    fun boxes_in_boxes_are_measured_once() {
        val turn = "style='transform:rotate(1deg);transform-origin:center;transform-box:fill-box'"
        val deep = "<g $turn>".repeat(28) + "<rect width='9' height='9' fill='#f00'/>".repeat(50) + "</g>".repeat(28)
        val loop = "<g id='a' $turn><use href='#b' $turn/></g><g id='b' $turn><use href='#a' $turn/></g>"
        val calls = RecordingCanvas().also { SvgDocument.open(svg(deep + loop)).pages.single().renderTo(it) }.calls
        assertEquals(50, calls.filterIsInstance<RecordingCanvas.Call.Fill>().size)
    }

    private fun svg(inner: String): ByteArray = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100">$inner</svg>""".encodeToByteArray()

    private fun check(cases: String) {
        val lines = cases.trim().lines().map { it.trim() }
        for (i in lines.indices step 2) {
            val (name, expected) = lines[i].removePrefix("# ").split(": ")
            val whole = lines[i + 1].startsWith("<svg xmlns")
            val markup = lines[i + 1]
            val bytes = if (whole) markup.encodeToByteArray() else svg(markup)
            assertBox(name, expected, redBox(SvgDocument.open(bytes).pages.single()))
            // The same picture as the frame of another animation, which draws a copy of the tree.
            val other = "<rect width='0' height='0'><animate attributeName='x' to='9' dur='9s'/></rect>"
            val moving = SvgDocument.open(if (whole) markup.replace("</svg>", "$other</svg>").encodeToByteArray() else svg(markup + other)).pages.single()
            assertBox("$name in a frame", expected, redBox(assertNotNull(moving.motion).at(500)))
            if (!whole) measured(bytes, name, expected)
        }
    }

    /** The geometry for scripts puts the only red shape where the picture has it. */
    private fun measured(bytes: ByteArray, name: String, expected: String) {
        val root = assertNotNull(SvgImage.parse(bytes)).root
        val shapes = all(root).filter { it.attrs["fill"] == "#f00" }
        // What a use shows again, a clip path cuts or a pattern repeats has more than one box, or another.
        val shape = shapes.singleOrNull()?.takeIf { e -> e.tag == "rect" && listOf("clip-path", "mask", "stroke").none { it in e.attrs } } ?: return
        if (expected == "empty" || all(root).any { it.tag == "use" || it.tag == "pattern" || "clip-path" in it.attrs }) return
        val box = assertNotNull(SvgGeometry(root).imageBox(shape), name)
        val shown = listOf(box.left, box.bottom, box.right, box.top).map { round(it.coerceIn(0.0, 100.0)).toInt() }
        // A slanted edge loses the pixels that it covers in part.
        assertTrue(near(expected.split(' ').map(String::toInt), shown, 3), "$name: the geometry says $shown and not $expected")
    }

    private fun all(el: KiteXmlNode.Element): List<KiteXmlNode.Element> = listOf(el) + el.children.filterIsInstance<KiteXmlNode.Element>().flatMap(::all)

    private fun assertBox(name: String, expected: String, found: List<Int>?) {
        if (expected == "empty") return assertEquals(null, found, name)
        assertTrue(found != null && near(expected.split(' ').map(String::toInt), found), "$name: $found and not $expected")
    }

    private fun near(a: List<Int>, b: List<Int>, by: Int = 1): Boolean = a.zip(b).all { (x, y) -> abs(x - y) <= by }

    /** The left, top, right and bottom of the red pixels of [page], or null for none. */
    private fun redBox(page: KitePage): List<Int>? {
        val raster: KiteRaster = page.toRaster(scale = 96.0 / 72.0)
        val xs = ArrayList<Int>()
        val ys = ArrayList<Int>()
        for (y in 0 until raster.height) for (x in 0 until raster.width) {
            val p = raster[x, y]
            if ((p shr 16 and 0xFF) > 200 && (p shr 8 and 0xFF) < 60 && (p and 0xFF) < 60) { xs += x; ys += y }
        }
        return if (xs.isEmpty()) null else listOf(xs.min(), ys.min(), xs.max() + 1, ys.max() + 1)
    }
}
