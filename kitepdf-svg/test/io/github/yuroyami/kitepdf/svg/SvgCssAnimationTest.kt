package io.github.yuroyami.kitepdf.svg

import kotlin.test.Test

/**
 * The values of CSS animations at several times (CSS Animations 1, CSS Easing 2, CSS Transforms 1).
 * Every number is what Chromium 159 gives for the same picture, with its clock set by `setCurrentTime` and `currentTime`.
 * [AnimationChecks.table] says how a case is written.
 */
class SvgCssAnimationTest {

    @Test
    fun easing_functions_shape_the_way() = AnimationChecks.table(
        """
        # ease: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        0.2 = 0.0947963
        0.5 = 0.408511
        1 = 0.802403
        1.5 = 0.960459
        2 = 1
        3 = 1

        # linear: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        0.5 = 0.25
        1 = 0.5

        # ease_in: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s ease-in}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.0934647
        1 = 0.315357

        # ease_out: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s ease-out}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.378138
        1 = 0.684643

        # ease_in_out: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s ease-in-out}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.129162
        1 = 0.5

        # bezier: r:ctm:
        <style>@keyframes a{to{transform:translateX(100px)}}#r{animation:a 2s cubic-bezier(.68,-.55,.265,1.55)}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 1 0 0 1 -8.2807 0
        1 = 1 0 0 1 60.668 0
        1.2 = 1 0 0 1 94.7542 0

        # steps: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s steps(4)}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        0.49 = 0
        0.5 = 0.25
        1.6 = 0.75
        1.99 = 0.75

        # steps_start: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s steps(4,start)}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.25
        0.49 = 0.25
        0.5 = 0.5
        1.6 = 1

        # steps_none: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s steps(5,jump-none)}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        0.39 = 0
        0.4 = 0.25
        1.7 = 1

        # steps_both: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s steps(4,jump-both)}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.2
        0.49 = 0.2
        0.5 = 0.4
        1.6 = 0.8

        # step_end: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s step-end}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        1.9 = 0

        # step_start: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s step-start}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 1
        1.9 = 1

        # linear_function: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear(0, .8 20%, .5 60%, 1)}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.2 = 0.4
        0.4 = 0.8
        0.8 = 0.65
        1.6 = 0.75

        # linear_function_two: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear(0, .5 25% 75%, 1)}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.2 = 0.2
        1 = 0.5
        1.8 = 0.8
        """,
    )

    @Test
    fun counts_directions_fills_and_delays_time_it() = AnimationChecks.table(
        """
        # infinite: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear infinite}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.5
        3 = 0.5
        41.5 = 0.75

        # count: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear 2.25 forwards}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.5
        3 = 0.5
        4.2 = 0.1
        9 = 0.25

        # count_zero: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear 0 forwards;opacity:.7}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        1 = 0

        # reverse: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s ease-in reverse}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 1
        0.5 = 0.621862
        1.5 = 0.0934647

        # alternate: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s ease-in infinite alternate}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.0934647
        1.5 = 0.621862
        2.5 = 0.621862
        3.5 = 0.0934647

        # alternate_reverse: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear infinite alternate-reverse}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.75
        1.5 = 0.25
        2.5 = 0.25
        3.5 = 0.75

        # alternate_forwards: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear 2 alternate forwards}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.25
        2.5 = 0.75
        4 = 0
        9 = 0

        # delay: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear 1s;opacity:.7}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.7
        0.9 = 0.7
        1 = 0
        2 = 0.5
        3 = 0.7

        # delay_backwards: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear 1s backwards;opacity:.7}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        0.9 = 0
        1 = 0
        2 = 0.5
        3 = 0.7

        # delay_both: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear 1s both;opacity:.7}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        0.9 = 0
        1 = 0
        2 = 0.5
        3 = 1

        # delay_backwards_reverse: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear 1s both reverse;opacity:.7}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 1
        0.9 = 1
        1 = 1
        2 = 0.5
        3 = 0

        # delay_negative: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear -.5s infinite}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.25
        1 = 0.75
        2 = 0.25
        """,
    )

    @Test
    fun shorthand_and_longhands_say_which_animations_run() = AnimationChecks.table(
        """
        # longhands: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation-name:a;animation-duration:2000ms;animation-timing-function:linear;animation-delay:.5s;animation-iteration-count:2;animation-direction:alternate;animation-fill-mode:both}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        1 = 0.25
        3 = 0.75
        9 = 0

        # longhand_over: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear;animation-delay:1s}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 1
        2 = 0.5

        # two_animations: r:css:opacity r:css:fill
        <style>@keyframes a{from{opacity:0}to{opacity:1}}@keyframes b{to{fill:blue;opacity:.2}}#r{animation:a 2s linear,b 4s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.425 | rgb(191, 0, 64)
        2 = 0.6 | rgb(128, 0, 128)
        3 = 0.4 | rgb(64, 0, 191)

        # lists_cycle: r:css:opacity r:css:fill r:css:stroke-width
        <style>@keyframes a{from{opacity:0}to{opacity:1}}@keyframes b{to{fill:blue}}@keyframes c{to{stroke-width:9}}#r{animation-name:a,b,c;animation-duration:2s,4s;animation-timing-function:linear;stroke-width:1}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.5 | rgb(191, 0, 64) | 5px
        """,
    )

    @Test
    fun keyframes_are_read_and_filled_in() = AnimationChecks.table(
        """
        # no_from: r:css:opacity
        <style>@keyframes a{to{opacity:0}}#r{animation:a 2s linear;opacity:.8}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.8
        1 = 0.4

        # no_to: r:css:opacity
        <style>@keyframes a{from{opacity:0}}#r{animation:a 2s linear;opacity:.8}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        1 = 0.4

        # middle: r:css:opacity
        <style>@keyframes a{50%{opacity:0}}#r{animation:a 2s linear;opacity:.8}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.8
        0.5 = 0.4
        1 = 0
        1.5 = 0.4

        # percent_list: r:css:opacity
        <style>@keyframes a{0%,40%,to{opacity:0}20%{opacity:1}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0
        0.2 = 0.5
        0.4 = 1
        0.6 = 0.5
        1 = 0

        # keyframe_easing: r:css:opacity
        <style>@keyframes a{0%{opacity:0;animation-timing-function:steps(2)}50%{opacity:1;animation-timing-function:linear}to{opacity:0}}#r{animation:a 2s}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.4 = 0
        0.6 = 0.5
        1.5 = 0.5

        # last_keyframes_wins: r:css:opacity
        <style>@keyframes a{from{opacity:0}}@keyframes a{from{opacity:.5}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.5

        # keyframes_merge: r:css:opacity r:css:fill
        <style>@keyframes a{from{opacity:0}from{fill:blue}to{opacity:1}from{opacity:.4}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.4 | rgb(0, 0, 255)
        1 = 0.7 | rgb(128, 0, 128)

        # keyframes_important: r:css:opacity
        <style>@keyframes a{from{opacity:0 !important}to{opacity:1}}#r{animation:a 2s linear;opacity:.4}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.4
        1 = 0.7
        """,
    )

    @Test
    fun the_cascade_finds_the_animation_of_an_element() = AnimationChecks.table(
        """
        # sheet_important: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear;opacity:.4 !important}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = 0.4
        1 = 0.4

        # inline_style: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" style="opacity:.3"/>
        0 = 0
        1 = 0.5

        # inline_animation: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" style="animation:a 2s linear"/>
        0 = 0
        1 = 0.5

        # webkit: r:css:opacity
        <style>@-webkit-keyframes a{from{opacity:0}to{opacity:1}}#r{-webkit-animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.5

        # quoted_name: r:css:opacity
        <style>@keyframes "a b"{from{opacity:0}to{opacity:1}}#r{animation:"a b" 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.5

        # media_reduce: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear}@media (prefers-reduced-motion: reduce){#r{animation:none}}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.5

        # media_no_preference: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}@media (prefers-reduced-motion: no-preference){#r{animation:a 2s linear}}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.5

        # selectors: r:css:opacity s:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}g > .d:nth-child(2){animation:a 2s linear}g .d:nth-child(2){animation-delay:.5s}</style><g><rect id="r" class="d"/><rect id="s" class="d"/></g>
        1 = 1 | 0.25

        # nth_of_type: r:css:opacity s:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}circle:nth-of-type(2n+1){animation:a 2s linear}</style><g><rect/><circle id="r"/><circle id="s"/></g>
        1 = 0.5 | 1

        # smil_below_css: r:css:opacity
        <style>@keyframes a{from{opacity:0}to{opacity:1}}#r{animation:a 2s linear}</style><rect id="r"><animate attributeName="opacity" from=".9" to=".8" dur="2s"/></rect>
        1 = 0.5
        """,
    )

    @Test
    fun transforms_turn_around_their_origin() = AnimationChecks.table(
        """
        # rotate: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 0 0
        1 = -1 0 0 -1 0 0

        # rotate_origin_center: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-origin:center}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 64.6447 -56.066

        # rotate_origin_percent: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-origin:25% 50%}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 50 -20.7107

        # rotate_origin_px: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-origin:25px 50px}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 42.6777 -3.033

        # rotate_fill_box: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-origin:center;transform-box:fill-box}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 42.6777 -3.033

        # rotate_fill_box_default: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-box:fill-box}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 27.0711 -5.3553

        # rotate_origin_right_bottom: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-origin:bottom right;transform-box:fill-box}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 58.2843 -0.7107

        # rotate_origin_top: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-origin:top;transform-box:fill-box}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 28.5355 -8.8909

        # rotate_origin_one: r:ctm:
        <style>@keyframes a{to{transform:rotate(360deg)}}#r{animation:a 2s linear;transform-origin:10px;transform-box:fill-box}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.25 = 0.7071 0.7071 -0.7071 0.7071 44.1421 -6.5685

        # origin_animated: r:ctm:
        <style>@keyframes a{from{transform:rotate(90deg);transform-origin:0 0}to{transform:rotate(90deg);transform-origin:100px 0}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0 1 -1 0 50 -50
        """,
    )

    @Test
    fun transform_lists_mix_function_by_function() = AnimationChecks.table(
        """
        # scale: r:ctm:
        <style>@keyframes a{0%,100%{transform:scale(0)}50%{transform:scale(1)}}#r{animation:a 2s linear;transform-origin:50% 50%}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.5 0 0 0.5 50 25

        # scale_y: r:ctm:
        <style>@keyframes a{0%{transform:scaleY(.4)}100%{transform:scaleY(1)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1 0 0 0.7 0 0

        # translate_units: r:ctm:
        <style>@keyframes a{to{transform:translate(1em,50%)}}#r{animation:a 2s linear;font-size:20px;transform-box:fill-box}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1 0 0 1 10 10

        # translate_percent_view: r:ctm:
        <style>@keyframes a{to{transform:translateX(50%)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1 0 0 1 50 0

        # translate_y: r:ctm:
        <style>@keyframes a{to{transform:translateY(-30px)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1 0 0 1 0 -15

        # list_same: r:ctm:
        <style>@keyframes a{from{transform:rotate(0) translate(10px)}to{transform:rotate(90deg) translate(20px)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.7071 0.7071 -0.7071 0.7071 10.6066 10.6066

        # list_prefix: r:ctm:
        <style>@keyframes a{from{transform:rotate(90deg)}to{transform:rotate(90deg) translate(20px)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0 1 -1 0 0 10

        # list_other: r:ctm:
        <style>@keyframes a{from{transform:rotate(90deg)}to{transform:translate(20px) scale(2)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1.0607 1.0607 -1.0607 1.0607 10 0

        # list_other_after: r:ctm:
        <style>@keyframes a{from{transform:translate(5px,6px) rotate(90deg)}to{transform:translate(20px) skewX(20deg) scale(2)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.6 = 0.5902 1.1583 -1.0939 0.7167 9.5 4.2
        1 = 1.0607 1.0607 -0.8676 1.2537 12.5 3

        # matrix: r:ctm:
        <style>@keyframes a{from{transform:matrix(1,0,0,1,0,0)}to{transform:matrix(0,2,-2,0,10,20)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1.0607 1.0607 -1.0607 1.0607 5 10

        # none_to: r:ctm:
        <style>@keyframes a{from{transform:none}to{transform:scale(3)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 2 0 0 2 0 0

        # turn_rad: r:ctm:
        <style>@keyframes a{from{transform:rotate(.25turn)}to{transform:rotate(3.14159265rad)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = -0.7071 0.7071 -0.7071 -0.7071 0 0

        # translate_pair: r:ctm:
        <style>@keyframes a{from{transform:translateX(10px)}to{transform:translate(20px,20px)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1 0 0 1 15 10

        # base_attribute: r:ctm:
        <style>@keyframes a{to{transform:translate(20px,20px)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="translate(10 0)"/>
        1 = 1 0 0 1 15 10

        # base_attribute_rotate: r:ctm:
        <style>@keyframes a{to{transform:rotate(90deg)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="rotate(30 10 10)"/>
        1 = 0.5 0.866 -0.866 0.5 3.1699 -1.8301

        # three_d: r:ctm:
        <style>@keyframes a{to{transform:translate3d(20px,10px,0) scale3d(2,2,1) rotateZ(90deg)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1.0607 1.0607 -1.0607 1.0607 10 5

        # skew: r:ctm:
        <style>@keyframes a{to{transform:skew(20deg,10deg)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1 0.0875 0.1763 1 0 0
        """,
    )

    /** Such a matrix has no parts to mix, though its rounding leaves it a little room, so the two change over half way. Not from Chromium. */
    @Test
    fun a_turn_that_ends_on_its_edge_does_not_blow_up_on_the_way() = AnimationChecks.table(
        """
        # edge: r:ctm:
        <style>@keyframes a{from{rotate:20deg}to{rotate:1 1 0 90deg}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 0.939693 0.34202 -0.34202 0.939693 0 0
        """,
    )

    @Test
    fun the_transform_properties_and_the_offset_path_place_an_element() = AnimationChecks.table(
        """
        # rotate_property: r:ctm:
        <style>@keyframes a{to{rotate:90deg}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 0.7071 0.7071 -0.7071 0.7071 0 0

        # translate_property: r:ctm:
        <style>@keyframes a{to{translate:20px 10px;scale:2}}#r{animation:a 2s linear;transform-origin:10px 10px}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 1.5 0 0 1.5 5 0

        # offset: r:ctm:
        <style>@keyframes a{from{offset-distance:0%}to{offset-distance:100%}}#r{animation:a 2s linear;offset-path:path("M0 0L100 0L100 100")}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 1 0 0 1 50 0
        1.5 = 0 1 -1 0 100 50

        # offset_no_rotate: r:ctm:
        <style>@keyframes a{from{offset-distance:0%}to{offset-distance:100%}}#r{animation:a 2s linear;offset-rotate:0deg;offset-path:path("M0 0L100 0L100 100")}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1.5 = 1 0 0 1 100 50

        # offset_shorthand: r:ctm:
        <style>@keyframes a{to{offset-distance:100%}}#r{animation:a 2s linear;offset:path("M0 0L100 0L100 100") 20% 0deg}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red"/>
        0 = 1 0 0 1 40 0
        1 = 1 0 0 1 100 20
        2 = 1 0 0 1 40 0

        # offset_shorthand_auto: r:ctm:
        <style>@keyframes a{to{offset-distance:100%}}#r{animation:a 2s linear;offset-rotate:0deg;offset:path("M0 0L100 0L100 100")}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red"/>
        0.5 = 1 0 0 1 50 0
        1.5 = 0 1 -1 0 100 50
        """,
    )

    @Test
    fun colours_and_paints_mix() = AnimationChecks.table(
        """
        # color: r:css:fill
        <style>@keyframes a{to{fill:blue}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = rgb(191, 0, 64)
        1 = rgb(128, 0, 128)

        # color_alpha: r:css:fill
        <style>@keyframes a{from{fill:rgba(255,0,0,0)}to{fill:rgba(0,0,255,1)}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = rgba(0, 0, 255, 0.25)
        1 = rgba(0, 0, 255, 0.5)

        # color_url: r:css:fill
        <style>@keyframes a{from{fill:url(#g)}to{fill:blue}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = url("#g")
        1.5 = rgb(0, 0, 255)

        # color_transparent: r:css:fill
        <style>@keyframes a{from{fill:transparent}to{fill:blue}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = rgba(0, 0, 255, 0.5)

        # current_color: r:css:fill
        <style>@keyframes a{from{fill:currentColor}to{fill:blue}}#r{animation:a 2s linear;color:lime}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = rgb(0, 128, 128)
        """,
    )

    @Test
    fun lengths_paths_and_keywords_change() = AnimationChecks.table(
        """
        # stroke_dash: r:css:stroke-dasharray r:css:stroke-dashoffset
        <style>@keyframes a{0%{stroke-dasharray:1,150;stroke-dashoffset:0}50%{stroke-dasharray:90,150;stroke-dashoffset:-35}100%{stroke-dasharray:90,150;stroke-dashoffset:-124}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = 45.5px, 150px | -17.5px
        1.5 = 90px, 150px | -79.5px

        # dash_uneven: r:css:stroke-dasharray
        <style>@keyframes a{0%{stroke-dasharray:10 20 30}100%{stroke-dasharray:20 40}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 15px, 30px, 25px, 25px, 20px, 35px

        # dash_none: r:css:stroke-dasharray
        <style>@keyframes a{0%{stroke-dasharray:none}100%{stroke-dasharray:20 40}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.5 = none
        1.5 = 20px, 40px

        # stroke_width: r:css:stroke-width
        <style>@keyframes a{0%{stroke-width:1px}100%{stroke-width:5}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        1 = 3px

        # geometry_base: r:css:r
        <style>@keyframes a{100%{r:15px}}#r{animation:a 2s linear}</style><circle id="r" cx="20" cy="20" r="3"/>
        1 = 9px

        # d: r:css:d
        <style>@keyframes a{to{d:path("M10 10L20 20")}}#r{animation:a 2s linear}</style><path id="r" d="M0 0L10 0"/>
        1 = path("M 5 5 L 15 10")

        # visibility: r:css:visibility
        <style>@keyframes a{from{visibility:hidden}to{visibility:visible}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0 = hidden
        0.1 = visible
        1.9 = visible

        # fill_rule: r:css:fill-rule
        <style>@keyframes a{from{fill-rule:evenodd}to{fill-rule:nonzero}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.9 = evenodd
        1.1 = nonzero

        # clamped: r:css:opacity
        <style>@keyframes a{from{opacity:-1}to{opacity:3}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red" />
        0.6 = 0.2
        1 = 1
        1.5 = 1

        # clip_rule: r:css:clip-rule
        <style>@keyframes a{from{clip-rule:evenodd}to{clip-rule:nonzero}}#r{animation:a 2s linear}</style><rect id="r" x="20" y="30" width="10" height="40" fill="red"/>
        0.9 = evenodd
        1.1 = nonzero

        # markers: r:css:marker-start r:css:marker-end
        <style>@keyframes a{to{marker:url(#m)}}#r{animation:a 2s linear;marker-end:url(#n)}</style><path id="r" d="M0 0L10 0"/>
        0.9 = none | url("#n")
        1.1 = url("#m") | url("#m")

        # overflow: r:css:overflow
        <style>@keyframes a{to{overflow:visible}}#r{animation:a 2s linear}</style><svg id="r" width="50" height="50"/>
        0.9 = hidden
        1.1 = visible
        """,
    )
}
