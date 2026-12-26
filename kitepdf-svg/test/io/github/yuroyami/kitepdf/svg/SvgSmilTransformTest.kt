package io.github.yuroyami.kitepdf.svg

import kotlin.test.Test

/**
 * The transforms that `animateTransform` and `animateMotion` give at several times (SVG Animations 2, 2.13 and 2.14).
 * Every number is what Chromium 159 gives for the same picture, with its clock set by `setCurrentTime`.
 * [AnimationChecks.table] says how a case is written.
 */
class SvgSmilTransformTest {

    @Test
    fun the_types_of_animate_transform_move_turn_scale_and_slant() = AnimationChecks.table(
        """
        # rotate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="rotate" from="0" to="90" dur="2s"/></rect>
        0 = 1 0 0 1 0 0
        1 = 0.7071 0.7071 -0.7071 0.7071 0 0

        # rotate_center: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="rotate" from="0 50 50" to="360 50 50" dur="2s"/></rect>
        0.25 = 0.7071 0.7071 -0.7071 0.7071 50 -20.7107
        1 = -1 0 0 -1 100 100

        # rotate_center_moves: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="rotate" values="0 50 50;90 20 10" dur="2s"/></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 31.4645 -15.9619

        # rotate_center_missing: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="rotate" values="0;90 20 10" dur="2s"/></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 6.4645 -5.6066

        # translate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="translate" values="0 0;100 10" dur="2s"/></rect>
        1 = 1 0 0 1 50 5

        # translate_one: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="translate" values="0;100" dur="2s"/></rect>
        1 = 1 0 0 1 50 0

        # default_type: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" values="0;100" dur="2s"/></rect>
        1 = 1 0 0 1 50 0

        # scale: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="scale" values="1;3" dur="2s"/></rect>
        1 = 2 0 0 2 0 0

        # scale_two: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="scale" values="1 2;3" dur="2s"/></rect>
        1 = 2 0 0 2.5 0 0

        # skewx: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="skewX" values="0;45" dur="2s"/></rect>
        1 = 1 0 0.4142 1 0 0

        # skewy: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="skewY" values="0;45" dur="2s"/></rect>
        1 = 1 0.4142 0 1 0 0

        # discrete_rotate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="rotate" values="0;30;60;90" calcMode="discrete" dur="2s"/></rect>
        0.4 = 1 0 0 1 0 0
        0.5 = 0.866 0.5 -0.5 0.866 0 0
        1.2 = 0.5 0.866 -0.866 0.5 0 0

        # css_transform_wins: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" style="transform:translate(5px,6px)"><animateTransform attributeName="transform" type="rotate" values="0;30" dur="2s"/></rect>
        1 = 1 0 0 1 5 6

        # set_transform: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><set attributeName="transform" to="translate(9 9)"/></rect>
        1 = 2 0 0 2 0 0

        # animate_transform_attr: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animate attributeName="transform" from="translate(0 0)" to="translate(9 9)" dur="2s"/></rect>
        1.5 = 2 0 0 2 0 0

        # origin_attr: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform-origin="25 50"><animateTransform attributeName="transform" type="rotate" values="0;90" dur="2s"/></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 42.6777 -3.033

        # origin_css_box: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" style="transform-origin:center;transform-box:fill-box"><animateTransform attributeName="transform" type="rotate" values="0;90" dur="2s"/></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 42.6777 -3.033

        # origin_list: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="translate(3 4)" transform-origin="25 50"><animateTransform attributeName="transform" type="rotate" values="0 5 5;90 5 5" additive="sum" dur="2s"/></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 50.6777 -1.1041

        # gradient_transform: g:gtm:
        <linearGradient id="g"><animateTransform attributeName="gradientTransform" type="rotate" values="0;90" dur="2s"/></linearGradient><rect id="r" x="20" y="30" width="10" height="40" fill="red"></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 0 0

        # use_target: r:ctm:
        <g id="q"><rect id="r" width="5" height="5"><animateTransform attributeName="transform" type="translate" values="0;100" dur="2s"/></rect></g><use href="#q" x="50"/>
        1 = 1 0 0 1 50 0
        """,
    )

    @Test
    fun transforms_add_up_and_repeat() = AnimationChecks.table(
        """
        # replaces_base: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animateTransform attributeName="transform" type="translate" values="0;100" dur="2s"/></rect>
        1 = 1 0 0 1 50 0

        # adds_to_base: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animateTransform attributeName="transform" type="translate" values="0;100" additive="sum" dur="2s"/></rect>
        1 = 2 0 0 2 100 0

        # two_sums: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animateTransform attributeName="transform" type="translate" values="0;100" additive="sum" dur="2s"/><animateTransform attributeName="transform" type="rotate" values="0;90" additive="sum" dur="2s"/></rect>
        1 = 1.4142 1.4142 -1.4142 1.4142 100 0

        # replace_then_sum: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animateTransform attributeName="transform" type="rotate" values="0;90" dur="2s"/><animateTransform attributeName="transform" type="scale" values="1;2" additive="sum" dur="2s"/></rect>
        1 = 1.0607 1.0607 -1.0607 1.0607 0 0

        # by_translate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="translate(5 5)"><animateTransform attributeName="transform" type="translate" by="100 20" dur="2s"/></rect>
        1 = 1 0 0 1 55 15

        # by_scale: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="translate(5 5)"><animateTransform attributeName="transform" type="scale" by="2" dur="2s"/></rect>
        0 = 0 0 0 0 5 5
        1 = 1 0 0 1 5 5

        # by_rotate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="translate(5 5)"><animateTransform attributeName="transform" type="rotate" by="90" dur="2s"/></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 5 5

        # from_by_scale: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="scale" from="1" by="2" dur="2s" fill="freeze"/></rect>
        1 = 2 0 0 2 0 0
        2 = 3 0 0 3 0 0

        # to_translate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="translate(50 50)"><animateTransform attributeName="transform" type="translate" to="100 20" dur="2s"/></rect>
        0 = 1 0 0 1 50 50
        1 = 1 0 0 1 75 35

        # to_scale: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animateTransform attributeName="transform" type="scale" to="3" dur="2s"/></rect>
        0 = 2 0 0 2 0 0
        1 = 2.5 0 0 2.5 0 0

        # to_rotate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animateTransform attributeName="transform" type="rotate" to="90" dur="2s"/></rect>
        0 = 1 0 0 1 0 0
        1 = 0.7071 0.7071 -0.7071 0.7071 0 0

        # accumulate_rotate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="rotate" from="0" to="30" accumulate="sum" repeatCount="3" dur="1s" fill="freeze"/></rect>
        0.5 = 0.9659 0.2588 -0.2588 0.9659 0 0
        1.5 = 0.7071 0.7071 -0.7071 0.7071 0 0
        2.5 = 0.2588 0.9659 -0.9659 0.2588 0 0
        4 = 0 1 -1 0 0 0

        # accumulate_translate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="translate" from="0" to="30 10" accumulate="sum" repeatCount="3" dur="1s"/></rect>
        1.5 = 1 0 0 1 45 15
        2.5 = 1 0 0 1 75 25

        # accumulate_scale: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="scale" from="1" to="2" accumulate="sum" repeatCount="3" dur="1s"/></rect>
        1.5 = 3.5 0 0 3.5 0 0
        2.5 = 5.5 0 0 5.5 0 0

        # paced_translate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateTransform attributeName="transform" type="translate" values="0 0;30 40;30 90" calcMode="paced" dur="2s"/></rect>
        0.5 = 1 0 0 1 15 20
        1.5 = 1 0 0 1 30 65
        """,
    )

    @Test
    fun animate_motion_follows_a_path() = AnimationChecks.table(
        """
        # motion_path: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0L100 50" dur="3s"></animateMotion></rect>
        0 = 1 0 0 1 0 0
        1 = 1 0 0 1 50 0
        2.5 = 1 0 0 1 100 25

        # motion_path_linear: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0L100 50" calcMode="linear" dur="3s"></animateMotion></rect>
        0 = 1 0 0 1 0 0
        1 = 1 0 0 1 50 0
        2 = 1 0 0 1 100 0
        2.5 = 1 0 0 1 100 25

        # motion_path_discrete: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0L100 50" calcMode="discrete" dur="3s"></animateMotion></rect>
        0 = 1 0 0 1 0 0
        1 = 1 0 0 1 100 0
        2 = 1 0 0 1 100 50
        2.5 = 1 0 0 1 100 50

        ~ motion_curve: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0C0 100 100 100 100 0" dur="2s"></animateMotion></rect>
        0.3 = 1 0 0 1 3.4859 29.8511
        1 = 1 0 0 1 50 75

        ~ motion_auto: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0C0 100 100 100 100 0" rotate="auto" dur="2s"></animateMotion></rect>
        0 = 0 1 -1 0 0 0
        0.3 = 0.2485 0.9686 -0.9686 0.2485 3.4859 29.8511
        1 = 1 0 0 1 50 75
        1.9 = 0.0734 -0.9973 0.9973 0.0734 99.6323 10.2522

        # motion_auto_reverse: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L30 40" rotate="auto-reverse" dur="2s"></animateMotion></rect>
        1 = -0.6 -0.8 0.8 -0.6 15 20

        # motion_mpath: r:ctm:
        <path id="p" d="M0 0L100 0L100 50" transform="translate(9 9)"/><rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion dur="3s"><mpath href="#p"/></animateMotion></rect>
        1 = 1 0 0 1 50 0
        2.5 = 1 0 0 1 100 25

        # motion_mpath_wins: r:ctm:
        <path id="p" d="M0 0L100 0L100 50"/><rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion dur="3s" path="M0 0L10 10"><mpath xlink:href="#p"/></animateMotion></rect>
        1 = 1 0 0 1 50 0
        """,
    )

    @Test
    fun animate_motion_goes_through_values() = AnimationChecks.table(
        """
        # motion_values: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion values="0,0;100,0;100,50" dur="3s"></animateMotion></rect>
        1 = 1 0 0 1 50 0
        2.5 = 1 0 0 1 100 25

        # motion_values_linear: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion values="0,0;100,0;100,50" calcMode="linear" dur="3s"></animateMotion></rect>
        1 = 1 0 0 1 66.6667 0
        2 = 1 0 0 1 100 16.6667
        2.5 = 1 0 0 1 100 33.3333

        # motion_values_auto: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion values="0,0;100,0;100,50" rotate="auto" dur="3s"></animateMotion></rect>
        1 = 1 0 0 1 50 0
        2.5 = 0 1 -1 0 100 25

        # motion_from_to: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion from="10,10" to="50,30" dur="2s"></animateMotion></rect>
        0 = 1 0 0 1 10 10
        1 = 1 0 0 1 30 20

        # motion_from_to_auto: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion from="10,10" to="50,30" rotate="auto" dur="2s"></animateMotion></rect>
        0 = 0.8944 0.4472 -0.4472 0.8944 10 10
        1 = 0.8944 0.4472 -0.4472 0.8944 30 20

        # motion_by: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion by="50,30" dur="2s"></animateMotion></rect>
        1 = 1 0 0 1 25 15

        # motion_from_by: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion from="10,10" by="50,30" dur="2s"></animateMotion></rect>
        1 = 1 0 0 1 35 25

        # motion_to: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion to="50,30" dur="2s"></animateMotion></rect>
        1 = 1 0 0 1 25 15
        """,
    )

    @Test
    fun key_points_say_how_far_along_the_path() = AnimationChecks.table(
        """
        # motion_keypoints: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" keyPoints="0;.2;1" keyTimes="0;.5;1" calcMode="linear" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 10 0
        1 = 1 0 0 1 20 0
        1.5 = 1 0 0 1 60 0

        # motion_keypoints_paced: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" keyPoints="0;.2;1" keyTimes="0;.5;1" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 10 0
        1 = 1 0 0 1 20 0
        1.5 = 1 0 0 1 60 0

        # motion_keypoints_back: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" keyPoints="1;0" keyTimes="0;1" calcMode="linear" rotate="auto" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 75 0

        # motion_keypoints_spline: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" keyPoints="0;1" keyTimes="0;1" calcMode="spline" keySplines=".5 0 .5 1" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 10.5893 0

        # motion_keypoints_count: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" keyPoints="0;.5;1" keyTimes="0;1" calcMode="linear" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 0 0

        # motion_keypoints_no_times: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" keyPoints="0;.2;1" calcMode="linear" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 0 0
        1.5 = 1 0 0 1 0 0

        # motion_keypoints_discrete: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" keyPoints="0;.2;1" keyTimes="0;.5;.8" calcMode="discrete" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 0 0
        1.2 = 1 0 0 1 20 0
        1.8 = 1 0 0 1 100 0
        """,
    )

    @Test
    fun a_motion_meets_the_transform_of_its_element() = AnimationChecks.table(
        """
        # motion_transform: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red" transform="scale(2)"><animateMotion path="M0 0L100 0" dur="2s"></animateMotion></rect>
        1 = 2 0 0 2 50 0

        # motion_transform_animated: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" dur="2s"></animateMotion><animateTransform attributeName="transform" type="rotate" values="0;90" dur="2s"/></rect>
        1 = 0.7071 0.7071 -0.7071 0.7071 50 0

        # motion_sum: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" dur="2s"></animateMotion><animateMotion path="M0 0L0 100" additive="sum" dur="2s"></animateMotion></rect>
        1 = 1 0 0 1 50 50

        # motion_replace: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" dur="2s"></animateMotion><animateMotion path="M0 0L0 100" dur="2s"></animateMotion></rect>
        1 = 1 0 0 1 0 50

        # motion_accumulate: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L100 0" accumulate="sum" repeatCount="3" dur="1s" fill="freeze"></animateMotion></rect>
        1.5 = 1 0 0 1 150 0
        2.5 = 1 0 0 1 250 0
        5 = 1 0 0 1 300 0

        # motion_moves: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L50 0M100 100L150 100" dur="2s"></animateMotion></rect>
        0.5 = 1 0 0 1 25 0
        1.5 = 1 0 0 1 125 100

        # motion_freeze: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M0 0L50 0" dur="2s" fill="freeze"></animateMotion></rect>
        3 = 1 0 0 1 50 0

        # motion_freeze_closed: r:ctm:
        <rect id="r" x="20" y="30" width="10" height="40" fill="red"><animateMotion path="M10 10L50 10L50 50z" rotate="auto" dur="2s" fill="freeze"></animateMotion></rect>
        1.5 = -0.7071 -0.7071 0.7071 -0.7071 34.1421 34.1421
        3 = -0.7071 -0.7071 0.7071 -0.7071 10 10
        """,
    )
}
