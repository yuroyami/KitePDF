package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * The values of SMIL animations at several times (SMIL 3 timing, SVG Animations 2).
 * Every number is what Chromium 159 gives for the same picture, with its clock set by `setCurrentTime`.
 * [AnimationChecks.table] says how a case is written.
 */
class SvgSmilAnimationTest {

    @Test
    fun a_value_moves_from_its_start_to_its_end_and_may_stay_there() = AnimationChecks.table(
        """
        # from_to: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="2s"/></rect>
        0 = 0
        0.5 = 25
        1 = 50
        1.999 = 99.95
        2 = 0
        3 = 0

        # from_to_freeze: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="2s" fill="freeze"/></rect>
        0 = 0
        1 = 50
        2 = 100
        9 = 100

        # base_and_by: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="7"><animate attributeName="x" by="50" dur="2s" fill="freeze"/></rect>
        0 = 7
        1 = 32
        2 = 57

        # from_by: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="7"><animate attributeName="x" from="10" by="50" dur="2s" fill="freeze"/></rect>
        0 = 10
        1 = 35
        2 = 60

        # to_alone: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="10"><animate attributeName="x" to="50" dur="2s" fill="freeze"/></rect>
        0 = 10
        1 = 30
        2 = 50

        # to_alone_discrete: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="10"><animate attributeName="x" to="50" dur="2s" calcMode="discrete" fill="freeze"/></rect>
        0 = 10
        0.9 = 10
        1 = 50
        1.5 = 50
        2 = 50

        # from_to_discrete: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="10"><animate attributeName="x" from="20" to="50" dur="2s" calcMode="discrete" fill="freeze"/></rect>
        0 = 20
        0.9 = 20
        1 = 50
        1.5 = 50
        2 = 50

        # values_linear: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;100" dur="2s"/></rect>
        0 = 0
        0.5 = 5
        1 = 10
        1.5 = 55

        # values_one: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="33" dur="2s"/></rect>
        0 = 33
        1 = 33
        2 = 0

        # values_trailing: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;" dur="2s"/></rect>
        0 = 0
        1 = 5
        1.5 = 7.5

        # to_over_animated: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="4s"/><animate attributeName="x" to="10" dur="4s"/></rect>
        1 = 21.25
        2 = 30
        3 = 26.25

        # inherit_value: r:css:fill
        <g fill="#ffff00"><rect id="r" fill="red"><animate attributeName="fill" from="inherit" to="blue" dur="2s"/></rect></g>
        0 = rgb(255, 255, 0)
        1 = rgb(128, 128, 128)

        # values_beats_from: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="50" to="60" values="0;10" dur="2s"/></rect>
        1 = 5

        # to_beats_by: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="50" to="60" by="100" dur="2s"/></rect>
        1 = 55

        # bad_value: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="a" to="60" dur="2s"/></rect>
        0.5 = 5
        1.5 = 5
        """,
    )

    @Test
    fun calc_mode_key_times_and_splines_shape_the_way() = AnimationChecks.table(
        """
        # discrete: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;100" dur="3s" calcMode="discrete" repeatCount="indefinite"/></rect>
        0 = 0
        0.99 = 0
        1 = 10
        2 = 100
        2.9 = 100
        3 = 0
        4 = 10

        # discrete_keytimes: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;100" keyTimes="0;.1;.5" dur="2s" calcMode="discrete"/></rect>
        0 = 0
        0.19 = 0
        0.2 = 10
        0.9 = 10
        1 = 100
        1.9 = 100

        # keytimes_linear: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;100" keyTimes="0;.1;1" dur="2s"/></rect>
        0 = 0
        0.1 = 5
        0.2 = 10
        1.1 = 55

        # keytimes_not_one: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" values="0;10;100" keyTimes="0;.1;.5" dur="2s"/></rect>
        0 = 5
        0.1 = 5
        0.2 = 5
        1.1 = 5

        # keytimes_not_zero: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" values="0;10;100" keyTimes=".1;.2;1" dur="2s"/></rect>
        0 = 5
        0.1 = 5
        1.1 = 5

        # keytimes_count: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" values="0;10;100" keyTimes="0;1" dur="2s"/></rect>
        0 = 5
        0.5 = 5
        1.1 = 5

        # keytimes_order: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" values="0;10;100;5" keyTimes="0;.6;.3;1" dur="2s"/></rect>
        0 = 5
        0.5 = 5
        1.1 = 5

        # keytimes_semicolon: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" values="0;10;100" keyTimes="0;.1;1;" dur="2s"/></rect>
        0 = 0
        0.1 = 5
        1.1 = 55

        # paced: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;100" calcMode="paced" dur="2s"/></rect>
        0 = 0
        0.1 = 5
        0.5 = 25
        1.5 = 75

        # paced_keytimes: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;100" calcMode="paced" keyTimes="0;.9;1" dur="2s"/></rect>
        0 = 0
        0.1 = 5
        0.5 = 25
        1.5 = 75

        # spline: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;100;0" calcMode="spline" keySplines=".5 0 .5 1;0 .75 .25 1" dur="2s"/></rect>
        0.1 = 1.4622
        0.25 = 10.5893
        0.5 = 50
        0.75 = 89.4107
        1.1 = 39.1023
        1.5 = 5.8657

        # spline_keytimes: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;100;0" calcMode="spline" keyTimes="0;.2;1" keySplines=".5,0,.5,1; 0,.75,.25,1" dur="2s"/></rect>
        0.1 = 10.5893
        0.3 = 89.4107
        1 = 10.7731
        1.5 = 1.8791

        # spline_count: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" values="0;100;0" calcMode="spline" keySplines=".5 0 .5 1" dur="2s"/></rect>
        0.1 = 5
        1 = 5

        # spline_range: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" calcMode="spline" keySplines=".5 0 1.5 1" dur="2s"/></rect>
        0.1 = 5
        1 = 5

        # spline_no_splines: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" calcMode="spline" dur="2s"/></rect>
        0.1 = 5
        1 = 5
        """,
    )

    @Test
    fun sums_and_accumulation_build_on_what_is_below() = AnimationChecks.table(
        """
        # additive: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="7"><animate attributeName="x" from="0" to="100" additive="sum" dur="2s" fill="freeze"/></rect>
        0 = 7
        1 = 57
        2 = 107

        # accumulate: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="7"><animate attributeName="x" from="0" to="10" accumulate="sum" dur="1s" repeatCount="3" fill="freeze"/></rect>
        0 = 0
        0.5 = 5
        1.5 = 15
        2.5 = 25
        3 = 30
        4 = 30

        # accumulate_values: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="7"><animate attributeName="x" values="0;20;5" accumulate="sum" dur="1s" repeatCount="3" fill="freeze"/></rect>
        0 = 0
        0.5 = 20
        1.5 = 25
        2.5 = 30
        3 = 15
        4 = 15

        # accumulate_by: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="7"><animate attributeName="x" by="10" accumulate="sum" dur="1s" repeatCount="3" fill="freeze"/></rect>
        0 = 7
        0.5 = 12
        1.5 = 22
        2.5 = 32
        3 = 37
        4 = 37

        # accumulate_to: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="4"><animate attributeName="x" to="10" accumulate="sum" dur="1s" repeatCount="3" fill="freeze"/></rect>
        0 = 4
        0.5 = 7
        1.5 = 7
        2.5 = 7
        3 = 10
        4 = 10

        # priority_later_begin: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="4s" begin="1s"/><animate attributeName="x" from="500" to="900" dur="4s" begin="0s"/></rect>
        0.5 = 550
        2 = 25
        4.5 = 87.5
        5 = 0

        # priority_document: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="4s"/><animate attributeName="x" from="500" to="900" dur="4s"/></rect>
        2 = 700

        # priority_freeze: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="1s" begin="1s" fill="freeze"/><animate attributeName="x" from="500" to="900" dur="4s" begin="0s" fill="freeze"/></rect>
        0.5 = 550
        1.5 = 50
        3 = 100
        9 = 100

        # stack_sum: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="4s"/><animate attributeName="x" from="0" to="10" dur="4s" additive="sum"/><animate attributeName="x" by="8" dur="4s"/></rect>
        2 = 59
        3 = 88.5
        """,
    )

    @Test
    fun repeats_durations_and_limits_end_an_animation() = AnimationChecks.table(
        """
        # partial_repeat: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="2s" repeatCount="1.25" fill="freeze"/></rect>
        0 = 0
        1 = 50
        2.2 = 10
        2.5 = 24.9999
        4 = 24.9999

        # partial_discrete: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" values="0;10;20;30" calcMode="discrete" dur="2s" repeatCount="1.5" fill="freeze"/></rect>
        0 = 0
        1 = 20
        2.2 = 0
        2.9 = 10
        3 = 10
        4 = 10

        # repeat_dur: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="2s" repeatDur="3s" fill="freeze"/></rect>
        1 = 50
        2.5 = 25
        3 = 50
        4 = 50

        # repeat_both: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="2s" repeatCount="5" repeatDur="3s" fill="freeze"/></rect>
        1 = 50
        2.5 = 25
        3 = 50
        4 = 50

        # repeat_dur_long: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="2s" repeatCount="2" repeatDur="9s" fill="freeze"/></rect>
        1 = 50
        2.5 = 25
        4 = 100
        5 = 100

        # repeat_dur_ind: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0" to="100" dur="2s" repeatDur="indefinite"/></rect>
        1 = 50
        2.5 = 25
        41 = 50

        # repeat_zero: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="2s" repeatCount="0"/></rect>
        1 = 50
        2.5 = 5

        # min_longer: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="1s" min="3s" fill="freeze"/></rect>
        0.5 = 50
        2 = 100
        4 = 100

        # min_longer_remove: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="1s" min="3s"/></rect>
        0.5 = 50
        2 = 5
        4 = 5

        # max_shorter: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" max="1s" fill="freeze"/></rect>
        0.5 = 12.5
        1 = 25
        4 = 25

        # min_over_max: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" min="3s" max="1s" fill="freeze"/></rect>
        0.5 = 12.5
        1 = 25
        2 = 50
        4 = 100

        # end_cuts: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" end="1s" fill="freeze"/></rect>
        0.5 = 12.5
        1 = 25
        4 = 25

        # end_before_begin: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="2s" end="1s" fill="freeze"/></rect>
        0.5 = 5
        1 = 5
        3 = 5
        7 = 5

        # end_event_after: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="2s" end="1s;click" fill="freeze"/></rect>
        0.5 = 5
        1 = 5
        3 = 25
        7 = 100

        # end_min: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" end="1s" min="2s" fill="freeze"/></rect>
        0.5 = 12.5
        1 = 25
        1.5 = 37.5
        2 = 50
        4 = 50

        # clock_values: r:len:x s:len:x t:len:x u:len:x v:len:x
        <rect id="r"><animate id="a" attributeName="x" from="0" to="100" dur="00:00:02.5" begin="00:01"/></rect><rect id="s"><animate attributeName="x" from="0" to="100" dur="0.05min"/></rect><rect id="t"><animate attributeName="x" from="0" to="100" dur="2500ms"/></rect><rect id="u"><animate attributeName="x" from="0" to="100" dur="4"/></rect><rect id="v"><animate attributeName="x" from="0" to="100" dur="0.001h" begin="+1s"/></rect>
        1.5 = 20 | 50 | 60 | 37.5 | 13.8889
        2 = 40 | 66.6667 | 80 | 50 | 27.7778

        # no_dur: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><animate attributeName="x" from="20" to="100"/></rect>
        0 = 20
        1 = 20
        100 = 20

        # no_dur_to: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><animate attributeName="x" to="100"/></rect>
        0 = 3
        1 = 3
        100 = 3

        # no_dur_repeat: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><animate attributeName="x" from="20" to="100" repeatCount="3"/></rect>
        0 = 20
        1 = 20
        100 = 20

        # no_dur_repeatdur: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><animate attributeName="x" from="20" to="100" repeatDur="3s" fill="freeze"/></rect>
        0 = 20
        1 = 20
        100 = 20

        # dur_zero: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><animate attributeName="x" from="20" to="100" dur="0s" fill="freeze"/></rect>
        0 = 20
        1 = 20
        100 = 20

        # dur_indefinite_values: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><animate attributeName="x" values="20;30;50" dur="indefinite" calcMode="discrete"/></rect>
        0 = 20
        1 = 20
        100 = 20
        """,
    )

    @Test
    fun begin_lists_and_sync_bases_start_it() = AnimationChecks.table(
        """
        # begin_negative: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="-1s" fill="freeze"/></rect>
        0 = 25
        1 = 50
        3 = 100

        # begin_negative_over: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="1s" begin="-3s" fill="freeze"/></rect>
        0 = 5
        1 = 5
        3 = 5

        # begin_negative_two: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="2s" begin="-3s;-1s" fill="freeze"/></rect>
        0 = 50
        0.5 = 75
        3 = 100

        # begin_negative_cut: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="-3s;-1s" fill="freeze"/></rect>
        0 = 75
        0.5 = 87.5
        3 = 100

        # begin_list: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="2s" begin="0;3s;4s"/></rect>
        0 = 0
        1 = 50
        2 = 5
        3.5 = 25
        4 = 0
        5.5 = 75
        6 = 5

        # begin_list_restart_never: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="2s" begin="0;3s;4s" restart="never"/></rect>
        1 = 50
        2 = 5
        3.5 = 5
        4 = 5
        5.5 = 5
        6 = 5

        # begin_list_restart_inactive: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="2s" begin="0;3s;4s;6s" restart="whenNotActive"/></rect>
        1 = 50
        2 = 5
        3.5 = 25
        4.5 = 75
        5.5 = 5
        6.5 = 25

        # begin_unsorted: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="1s" begin="4s;1s"/></rect>
        0.5 = 5
        1.5 = 50
        3 = 5
        4.5 = 50

        # begin_list_end_list: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="0;5s" end="1s;6s"/></rect>
        0.5 = 12.5
        1.5 = 5
        5.5 = 12.5
        6.5 = 5

        # begin_indefinite: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="indefinite"/></rect>
        0 = 5
        2 = 5

        # begin_bad: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="rubbish"/></rect>
        0 = 5
        2 = 5

        # begin_bad_one: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="5"><animate attributeName="x" from="0" to="100" dur="4s" begin="rubbish+;1s"/></rect>
        0 = 5
        2 = 25

        # sync_end: r:len:x s:len:x t:len:x u:len:x v:len:x
        <rect id="r" x="1"><animate id="a" attributeName="x" from="0" to="100" dur="1s"/></rect><rect id="s" x="2"><animate attributeName="x" from="0" to="100" dur="1s" begin="a.end"/></rect><rect id="t" x="3"><animate attributeName="x" from="0" to="100" dur="1s" begin="a.end+0.5s"/></rect><rect id="u" x="4"><animate attributeName="x" from="0" to="100" dur="1s" begin="a.begin + 250ms"/></rect><rect id="v" x="5"><animate attributeName="x" from="0" to="100" dur="1s" begin="a.end - .5s"/></rect>
        0.3 = 30 | 2 | 3 | 5 | 5
        0.6 = 60 | 2 | 3 | 35 | 10
        1.2 = 1 | 20 | 3 | 95 | 70
        1.7 = 1 | 70 | 20 | 4 | 5
        2.4 = 1 | 2 | 90 | 4 | 5

        # sync_cycle: r:len:x s:len:x
        <rect id="r" x="1"><animate id="a" attributeName="x" from="0" to="100" dur="1s" begin="0s;b.end"/></rect><rect id="s" x="2"><animate id="b" attributeName="x" from="0" to="100" dur="2s" begin="a.end"/></rect>
        0.5 = 50 | 2
        1.5 = 1 | 25
        3.5 = 50 | 2
        5 = 1 | 50
        30.5 = 50 | 2
        32 = 1 | 50

        # sync_self_only: r:len:x s:len:x
        <rect id="r" x="1"><animate id="a" attributeName="x" from="0" to="100" dur="1s" begin="b.end"/></rect><rect id="s" x="2"><animate id="b" attributeName="x" from="0" to="100" dur="2s" begin="a.end"/></rect>
        0.5 = 1 | 2
        1.5 = 1 | 2
        3.5 = 1 | 2

        # sync_end_attr: r:len:x s:len:x
        <rect id="r" x="1"><animate id="a" attributeName="x" from="0" to="100" dur="1s"/></rect><rect id="s" x="2"><animate id="b" attributeName="x" from="0" to="100" dur="4s" end="a.end+1s" fill="freeze"/></rect>
        0.5 = 50 | 12.5
        1.5 = 1 | 37.5
        3 = 1 | 50
        3.9 = 1 | 50

        # sync_chain_restart: r:len:x s:len:x
        <rect id="r" x="1"><animate id="a" attributeName="x" from="0" to="100" dur="2s" begin="0;1s"/></rect><rect id="s" x="2"><animate id="b" attributeName="x" from="0" to="100" dur="1s" begin="a.end"/></rect>
        0.5 = 25 | 2
        1.5 = 25 | 50
        3.5 = 1 | 50
        4.5 = 1 | 2
        """,
    )

    @Test
    fun set_changes_a_value_for_a_while() = AnimationChecks.table(
        """
        # set: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><set attributeName="x" to="50" begin="1s" dur="1s"/></rect>
        0 = 3
        1 = 50
        1.9 = 50
        2 = 3

        # set_no_dur: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><set attributeName="x" to="50" begin="1s"/></rect>
        0 = 3
        1 = 50
        100 = 50

        # set_freeze: r:len:x
        <rect id="r" width="10" height="10" fill="red" x="3"><set attributeName="x" to="50" begin="1s" dur="1s" fill="freeze"/></rect>
        0 = 3
        1 = 50
        100 = 50

        # set_display: r:css:display
        <rect id="r" width="10" height="10" fill="red"><set attributeName="display" to="none" begin="1s"/></rect>
        0 = inline
        1 = none
        """,
    )

    @Test
    fun lengths_and_numbers_mix_in_their_units() = AnimationChecks.table(
        """
        # lengths_units: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="1cm" to="100px" dur="2s"/></rect>
        0 = 37.7953
        1 = 68.8976

        # lengths_percent: r:len:x
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="x" from="0%" to="50%" dur="2s"/></rect>
        0 = 0
        1 = 50

        # lengths_em: r:len:x
        <rect id="r" width="10" height="10" fill="red" font-size="20"><animate attributeName="x" from="1em" to="100" dur="2s"/></rect>
        0 = 20
        1 = 60

        # length_width: r:len:width
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="width" values="10;30" dur="2s"/></rect>
        0 = 10
        1 = 20

        # opacity: r:css:opacity
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="opacity" values="0;1;0" dur="2s"/></rect>
        0 = 0
        0.5 = 0.5
        1 = 1

        # opacity_base_css: r:css:opacity
        <style>#r{opacity:.5}</style><rect id="r" width="10" height="10" fill="red"><animate attributeName="opacity" by=".3" dur="2s"/></rect>
        0 = 0.5
        1 = 0.65

        # opacity_over: r:css:opacity
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="opacity" from="0" to="2" dur="2s"/></rect>
        0.5 = 0.5
        1.5 = 1

        # stroke_width: r:css:stroke-width
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="stroke-width" values="1;5" dur="2s"/></rect>
        0 = 1px
        1 = 3px

        # dasharray: r:css:stroke-dasharray
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="stroke-dasharray" values="0 100;50 50" dur="2s"/></rect>
        0 = 0px, 100px
        1 = 25px, 75px

        # dasharray_uneven: r:css:stroke-dasharray
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="stroke-dasharray" values="1,150;90,150,2" dur="2s"/></rect>
        0 = 1px, 150px
        0.9 = 1px, 150px
        1 = 90px, 150px, 2px
        1.5 = 90px, 150px, 2px

        # dashoffset: r:css:stroke-dashoffset
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="stroke-dashoffset" values="0;-35;-124" dur="2s"/></rect>
        0 = 0px
        0.5 = -17.5px
        1.5 = -79.5px

        # transition_text_x: r:css:font-size
        <text id="r" x="10" y="20">a<animate attributeName="font-size" from="10" to="30" dur="2s"/></text>
        1 = 20px
        """,
    )

    @Test
    fun colours_mix_by_their_parts() = AnimationChecks.table(
        """
        # color: r:css:fill
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" from="red" to="blue" dur="2s"/></rect>
        0 = rgb(255, 0, 0)
        0.5 = rgb(191, 0, 64)
        1 = rgb(128, 0, 128)

        # color_values: r:css:fill
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" values="#ff0;#0ff;#f0f" dur="2s"/></rect>
        0 = rgb(255, 255, 0)
        0.5 = rgb(128, 255, 128)
        1 = rgb(0, 255, 255)
        1.3 = rgb(76, 179, 255)

        # color_by: r:css:fill
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" from="#102030" by="#101010" dur="2s"/></rect>
        0 = rgb(16, 32, 48)
        1 = rgb(24, 40, 56)
        1.9 = rgb(31, 47, 63)

        # color_sum: r:css:fill
        <rect id="r" width="10" height="10" fill="red" style="fill:#010203"><animate attributeName="fill" from="#102030" to="#304050" additive="sum" dur="2s"/></rect>
        0 = rgb(17, 34, 51)
        1 = rgb(33, 50, 67)
        1.9 = rgb(47, 64, 81)

        # color_rgba: r:css:fill
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" from="rgba(255,0,0,0)" to="rgba(0,0,255,1)" dur="2s"/></rect>
        0 = rgba(255, 0, 0, 0)
        0.5 = rgba(191, 0, 64, 0.25)
        1 = rgba(128, 0, 128, 0.5)

        # color_current: r:css:fill
        <g color="#00ff00"><rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" from="currentColor" to="blue" dur="2s"/></rect></g>
        0 = rgb(0, 255, 0)
        1 = rgb(0, 128, 128)

        # color_to: r:css:fill
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" to="blue" dur="2s"/></rect>
        0 = rgb(255, 0, 0)
        1 = rgb(128, 0, 128)

        # color_to_inherited: r:css:fill
        <g fill="#ffff00"><rect id="r"><animate attributeName="fill" to="blue" dur="2s"/></rect></g>
        0 = rgb(255, 255, 0)
        1 = rgb(128, 128, 128)

        # color_hsl: r:css:fill
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" from="hsl(0,100%,50%)" to="hsl(120,100%,50%)" dur="2s"/></rect>
        0 = rgb(255, 0, 0)
        1 = rgb(128, 128, 0)

        # paced_color: r:css:fill
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill" values="#000;#f00;#ff0;#fff" calcMode="paced" dur="2s"/></rect>
        0.2 = rgb(76, 0, 0)
        1 = rgb(255, 127, 0)
        1.5 = rgb(255, 255, 64)
        """,
    )

    @Test
    fun points_and_paths_change_their_shape() = AnimationChecks.table(
        """
        # points: r:points:
        <polygon id="r" points="0,0 10,0 10,10"><animate attributeName="points" values="0,0 10,0 10,10; 0,0 20,0 20,30" dur="2s"/></polygon>
        0 = 0,0 10,0 10,10
        1 = 0,0 15,0 15,20

        # points_uneven: r:points:
        <polygon id="r" points="0,0 10,0 10,10"><animate attributeName="points" values="0,0 10,0 10,10; 0,0 20,0 20,30 40,40" dur="2s"/></polygon>
        0 = 0,0 10,0 10,10
        0.9 = 0,0 10,0 10,10
        1 = 0,0 20,0 20,30 40,40
        1.5 = 0,0 20,0 20,30 40,40

        # path: r:css:d
        <path id="r" d="M0 0L10 10"><animate attributeName="d" values="M0 0L10 10H5;M10 10L30 40H9" dur="2s"/></path>
        0 = path("M 0 0 L 10 10 H 5")
        1 = path("M 5 5 L 20 25 H 7")

        # path_relative: r:css:d
        <path id="r" d="M0 0L10 10"><animate attributeName="d" values="M10 10l10 10h5z;M10 10L30 40H9Z" dur="2s"/></path>
        0 = path("M 10 10 L 20 20 H 25 Z")
        0.5 = path("M 10 10 L 22.5 25 H 21 Z")
        1 = path("M 10 10 L 25 30 H 17 Z")

        # path_other: r:css:d
        <path id="r" d="M0 0L10 10"><animate attributeName="d" values="M0 0L10 10;M10 10L30 40L9 9" dur="2s"/></path>
        0 = path("M 0 0 L 10 10")
        0.9 = path("M 0 0 L 10 10")
        1 = path("M 10 10 L 30 40 L 9 9")
        1.5 = path("M 10 10 L 30 40 L 9 9")

        # path_arc: r:css:d
        <path id="r" d="M0 0"><animate attributeName="d" values="M0 0A10 10 0 0 1 20 0;M0 0A20 10 30 1 1 40 0" dur="2s"/></path>
        0 = path("M 0 0 A 10 10 0 0 1 20 0")
        0.5 = path("M 0 0 A 12.5 10 7.5 0 1 25 0")
        1 = path("M 0 0 A 15 10 15 1 1 30 0")
        1.5 = path("M 0 0 A 17.5 10 22.5 1 1 35 0")

        # path_sum: r:css:d
        <path id="r" d="M1 2L10 10"><animate attributeName="d" from="M0 0L10 10" to="M10 10L30 40" additive="sum" dur="2s"/></path>
        0 = path("M 1 2 L 20 20")
        1 = path("M 6 7 L 30 35")

        # path_accumulate: r:css:d
        <path id="r" d="M1 2L10 10"><animate attributeName="d" from="M0 0L10 10" to="M10 10L30 40" accumulate="sum" repeatCount="2" dur="1s"/></path>
        0.5 = path("M 5 5 L 20 25")
        1.5 = path("M 15 15 L 50 65")

        # fill_rule: r:css:fill-rule
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="fill-rule" values="nonzero;evenodd" dur="2s"/></rect>
        0 = nonzero
        1 = evenodd
        """,
    )

    @Test
    fun properties_targets_and_styles_are_found() = AnimationChecks.table(
        """
        # css_important: r:css:opacity
        <style>#r{opacity:.5 !important}</style><rect id="r" width="10" height="10" fill="red"><animate attributeName="opacity" from="0" to="1" dur="2s"/></rect>
        0 = 0.5
        1 = 0.5

        # css_inline: r:css:opacity
        <rect id="r" width="10" height="10" fill="red" style="opacity:.5"><animate attributeName="opacity" from="0" to="1" dur="2s"/></rect>
        0 = 0
        1 = 0.5

        # visibility: r:css:visibility
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="visibility" values="hidden;visible;hidden" dur="3s"/></rect>
        0 = hidden
        1 = visible
        1.4 = visible
        2 = hidden

        # display: r:css:display
        <rect id="r" width="10" height="10" fill="red"><animate attributeName="display" values="none;inline;none" keyTimes="0;.2;.5" dur="2s"/></rect>
        0 = inline
        0.4 = inline
        1.2 = inline

        # href_target: r:len:x
        <rect id="r" x="1"/><animate href="#r" attributeName="x" from="0" to="100" dur="2s"/>
        1 = 50

        # xlink_target: r:len:x
        <rect id="r" x="1"/><animate xlink:href="#r" attributeName="x" from="0" to="100" dur="2s"/>
        1 = 50

        # href_missing: r:len:x
        <rect id="r" x="1"><animate href="#q" attributeName="x" from="0" to="100" dur="2s"/></rect>
        1 = 1

        # attribute_type: r:len:x r:css:fill
        <rect id="r" x="1" fill="red"><animate attributeType="CSS" attributeName="x" from="0" to="100" dur="2s"/><animate attributeType="XML" attributeName="fill" from="#000" to="#fff" dur="2s"/></rect>
        1 = 50 | rgb(128, 128, 128)
        """,
    )

    /** Two hundred thousand times cost a sort and a walk: looking through all of them for each took minutes. */
    @Test
    fun a_very_long_list_of_begins_is_read_once() {
        val element = KiteXmlNode.Element("animate", emptyMap(), mutableListOf())
        val times = List(200_000) { SmilCondition.At(-1_000_000L * (it + 1)) } + SmilCondition.At(3_000_000)
        fun animation(begins: List<SmilCondition>) = SmilTimed(element, begins, emptyList(), 1_000, null, null, 0, SMIL_INDEFINITE, SmilTimed.Restart.ALWAYS, freeze = false)
        val took = measureTime {
            val past = SmilSchedule(listOf(animation(times)))
            assertEquals(3_000_000, past.startTime(0, 0))
            val ahead = SmilSchedule(listOf(animation(times.map { SmilCondition.At(-it.time) })))
            ahead.advance(60_000_000_000)
            assertEquals(60_000_000_000, ahead.intervalAt(0, 60_000_000_000)?.begin)
            assertTrue(ahead.intervals(0).size <= 2_000, "what is long past goes")
        }
        assertTrue(took < 20.seconds, "$took")
    }
}
