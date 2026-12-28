package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/** `offsetParent` and the offsets in it (CSSOM View, 7.1; #1264). */
class OffsetParentTest {

    @Test
    fun a_walk_over_offset_parents_ends(): TestResult = scriptTest {
        val script = """
            var el = $('#pic'), n = 0, x = 0;
            while (el && n < 100) { x += el.offsetLeft; el = el.offsetParent; n++; }
            log(n + ' ' + (x === Math.round($('#pic').getBoundingClientRect().left)));
            log([document.body.offsetParent, document.documentElement.offsetParent, $('#hidden').offsetParent, $('#inHidden').offsetParent, $('#fixed').offsetParent, document.createElement('p').offsetParent].join(' '));
        """.trimIndent()
        assertEquals(
            listOf("2 true", "     "),
            logOf(scripted("<p id=\"pic\">x</p><div id=\"hidden\" style=\"display:none\"><p id=\"inHidden\">y</p></div><p id=\"fixed\" style=\"position:fixed\">z</p>", script)),
        )
    }

    @Test
    fun the_offsets_start_in_the_padding_box_of_the_offset_parent(): TestResult = scriptTest {
        val script = """
            var a = $('#a'), cell = $('td'), b = $('#b'), c = $('#c');
            log(a.offsetParent.id + ' ' + a.offsetLeft + ' ' + a.offsetTop);
            log(b.offsetParent.tagName + ' ' + (cell.offsetParent === $('table')) + ' ' + ($('table').offsetParent === document.body));
            log(c.offsetParent.id);
            log($('#box').clientLeft + ' ' + $('#box').clientTop + ' ' + document.documentElement.clientTop);
        """.trimIndent()
        val markup = "<div id=\"box\" style=\"position:relative; margin:30px; border:5px solid; padding:7px\"><div><p id=\"a\" style=\"margin:0\">x</p></div>" +
            "</div><div id=\"over\" style=\"position:relative\"><div style=\"position:static\"><div id=\"c\" style=\"position:absolute; left:0; top:0\">y</div></div></div>" +
            "<table><tr><td><p id=\"b\">cell</p></td></tr></table>"
        assertEquals(listOf("box 7 7", "TD true true", "over", "5 5 0"), logOf(scripted(markup, script)))
    }

    @Test
    fun a_transformed_box_is_an_offset_parent(): TestResult = scriptTest {
        val script = "var a = $('#a'); log(a.offsetParent.id + ' ' + a.offsetLeft + ' ' + a.offsetTop);"
        for (style in listOf("transform:rotate(0deg)", "transform-style:preserve-3d")) {
            val markup = "<div style=\"padding:50px 40px\"><div id=\"h\" style=\"$style;width:80px;height:40px\"><div id=\"a\" style=\"position:absolute;left:5px;top:10px\">b</div></div></div>"
            assertEquals(listOf("h 5 10"), logOf(scripted(markup, script)), style)
        }
    }

    /** The numbers of Chromium (#1472). */
    @Test
    fun the_client_size_leaves_the_borders_out(): TestResult = scriptTest {
        val script = """
            log(['#box', 'td'].map(function (q) { var e = $(q); return [e.clientWidth, e.clientHeight, e.scrollWidth, e.offsetWidth - e.clientWidth].join(' '); }).join(', '));
            log($('table').clientWidth === $('table').offsetWidth);
            log([$('form').scrollHeight === $('form').offsetHeight, $('form').scrollHeight > 0, document.documentElement.clientWidth === document.documentElement.offsetWidth].join(' '));
        """.trimIndent()
        val markup = "<div id=\"box\" style=\"border:5px solid;border-left-width:9px;padding:3px;width:100px;height:50px\"></div><style>html{border:5px solid}</style><form><div>ab</div><div>cd</div></form>" +
            "<table style=\"border:6px solid;border-spacing:0\"><tr><td style=\"border:2px solid;padding:1px;width:30px;height:20px\"></td></tr></table>"
        assertEquals(listOf("106 56 106 14, 32 22 32 4", "true", "true true true"), logOf(scripted(markup, script)))
    }

    @Test
    fun a_box_that_leaves_the_flow_is_no_part_of_the_one_it_left(): TestResult = scriptTest {
        val script = """
            function high(q) { return Math.round($(q).getBoundingClientRect().height); }
            log([high('#a') === high('#plain'), high('#f') === high('#plain'), high('#b') > high('#plain')].join(' '));
        """.trimIndent()
        val markup = "<p id=\"plain\">x</p><p id=\"a\">x <span id=\"b\" style=\"position:absolute;top:50px;font-size:40px\"><b>y</b></span></p>" +
            "<p><i id=\"f\">x <span style=\"float:right\">y<br/>z<br/>w</span></i></p>"
        assertEquals(listOf("true true true"), logOf(scripted(markup, script)))
    }

    @Test
    fun the_box_of_an_inline_element_has_its_padding_and_border_and_not_its_margin(): TestResult = scriptTest {
        val script = """
            var w = function (q) { return $(q).getBoundingClientRect(); }, text = w('#plain').width;
            var a = w('#a'), b = w('#b'), y = (a.top + a.bottom) / 2;
            log([a.width - text, b.width - text, w('#c').width - text].map(Math.round).join(' '));
            log(Math.round(b.left - a.left) + ' ' + $('#a').offsetWidth);
            log([a.left - 2, a.left + 2, b.left + 2, b.left + 12, b.right - 2, a.right - 2, a.right + 2].map(function (x) { return document.elementFromPoint(x, y).id; }).join(' '));
        """.trimIndent()
        val markup = "<style>p{font:20px serif}</style><p id=\"p\">xx<span id=\"a\" style=\"margin:0 9px;padding:0 20px;border:3px solid\">" +
            "<b id=\"b\" style=\"font-weight:normal;margin:0 5px;padding:0 10px\">cd</b></span>yy <span id=\"plain\">cd</span></p>" +
            "<p><i id=\"c\" style=\"font-style:normal\"><span style=\"margin:0 4px\">cd</span></i></p>"
        // The text is 18.88 pixels wide.
        assertEquals(listOf("76 20 8", "28 95", "p a b b b a p"), logOf(scripted(markup, script)))
    }

    /** Each read ran the cascade of every element above, so a script went past its time in a chapter that nests its text deep. */
    @Test
    fun a_script_measures_every_paragraph_of_a_deep_chapter(): TestResult = scriptTest {
        val rules = (0 until 600).joinToString("") { ".c$it div, div .d$it { margin-top: 1px }" }
        val markup = "<style>$rules</style>" + "<div>".repeat(100) + "<p>x</p>".repeat(1_000) + "</div>".repeat(100)
        val script = """
            var all = document.querySelectorAll('p'), down = 0;
            for (var i = 0; i < all.length; i++) if (all[i].offsetTop >= 0) down++;
            log(down);
            var before = all[1].offsetLeft; document.body.style.paddingLeft = '40px'; log(all[1].offsetLeft - before);
            all[1].parentNode.style.position = 'relative'; log(all[1].offsetParent === all[1].parentNode); all[1].parentNode.style.display = 'none'; log(all[1].offsetParent);
        """.trimIndent()
        assertEquals(listOf("1000", "40", "true", "null"), logOf(scripted(markup, script), policy = patient))
    }
}
