package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.svg.SvgDocument
import kotlin.math.round
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/**
 * Scripts and the animations of an SVG (#1378). The expected lines are what headless Chromium 159
 * logs for the same files, except for two:
 * - `begun`: the animation that a script has just begun has its value at once. Chromium answers the
 *   value from before until it makes the next frame.
 * - The `detail` of an event, which Chromium leaves out: SMIL 3, 5.4.1 gives a `repeatEvent` the
 *   count of the iteration there.
 */
class SvgAnimationScriptTest {

    private val open = ArrayList<AutoCloseable>()
    private var now = 0L

    @AfterTest
    fun closeRunners() {
        open.forEach { it.close() }
    }

    private fun svg(body: String) = SvgDocument.open(
        ("<svg xmlns='http://www.w3.org/2000/svg' id='top' width='200' height='100'>" + body + "</svg>").encodeToByteArray(),
    )

    private fun runner(document: SvgDocument, console: MutableList<String>? = null) =
        SvgScriptRunner(document, onConsole = { _, m -> console?.add(m) }, clock = { now }).also { open += it }

    private suspend fun logged(file: String): List<String> {
        val console = ArrayList<String>()
        val runner = runner(SvgDocument.open(file.encodeToByteArray()), console)
        runner.chapterOpened(0)
        while (console.none { it.startsWith("SVG") } && now < 3_000) {
            now += 10
            runner.pumpTimers(now)
        }
        assertEquals(emptyList(), runner.failures.map { it.message })
        return console.last().lines().drop(1)
    }

    /** The left side of each shape that [page] fills [millis] into the clock of its scripts, in tenths. */
    private fun lefts(page: KitePage, millis: Long = now): List<Int> {
        val shown = page.motion?.at(millis) ?: page
        return RecordingCanvas().also { shown.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Fill>()
            .map { c -> (c.path.segments.first() as KitePath.Segment.MoveTo).let { round(c.ctm.transformX(it.x, it.y) * 10).toInt() } }
    }

    @Test
    fun the_animation_dom_answers_as_a_browser_does(): TestResult = scriptTest {
        assertEquals(DOM_WANTED, logged(DOM_FILE).joinToString("\n"))
    }

    @Test
    fun the_events_of_an_animation_reach_its_listeners_and_handlers(): TestResult = scriptTest {
        assertEquals(EVENTS_WANTED, logged(EVENTS_FILE).joinToString("\n"))
    }

    @Test
    fun the_page_moves_on_the_clock_of_its_scripts(): TestResult = scriptTest {
        val document = svg("<rect id='r' width='10' height='10'><animate id='a' attributeName='x' from='0' to='100' dur='1s' fill='freeze'/></rect><script>var x = 1;</script>")
        now = 5_000
        val runner = runner(document)
        runner.chapterOpened(0)
        val page = document.pages.single()
        val motion = assertNotNull(page.motion)
        assertEquals(5_000L, motion.currentMillis)
        assertEquals(listOf(0), lefts(page))
        assertEquals(listOf(500), lefts(page, 5_500))
        assertEquals(6_000L, generateSequence(5_000L) { motion.nextChange(it) }.last())
    }

    /** A script that changes the tree makes a new picture, and the time of the document goes on. */
    @Test
    fun a_change_of_the_tree_does_not_start_the_clock_again(): TestResult = scriptTest {
        val document = svg(
            "<rect id='r' width='10' height='10'><animate attributeName='x' from='0' to='100' dur='1s' fill='freeze'/></rect>" +
                "<script>setTimeout(function () { var c = document.createElementNS('http://www.w3.org/2000/svg', 'rect');" +
                "c.setAttribute('width', 5); c.setAttribute('height', 5); c.setAttribute('x', 150); document.documentElement.appendChild(c); }, 400);</script>",
        )
        val runner = runner(document)
        runner.chapterOpened(0)
        val page = document.pages.single()
        val before = page.contentVersion
        now = 300
        runner.pumpTimers(now)
        assertEquals(before, page.contentVersion, "a frame of an animation is no change of the document")
        assertEquals(listOf(300), lefts(page))
        now = 400
        runner.pumpTimers(now)
        assertTrue(page.contentVersion != before)
        assertEquals(listOf(400, 1500), lefts(page))
        assertEquals(listOf(600, 1500), lefts(page, 600))
    }

    @Test
    fun a_script_starts_pauses_and_sets_what_the_page_shows(): TestResult = scriptTest {
        val document = svg(
            "<rect id='r' width='10' height='10'><animate id='a' attributeName='x' begin='indefinite' from='0' to='100' dur='1s'/></rect>" +
                "<rect id='go' y='50' width='10' height='10' onclick='document.getElementById(\"a\").beginElement()'/>" +
                "<rect id='stop' x='50' y='50' width='10' height='10' onclick='document.documentElement.pauseAnimations()'/>" +
                "<rect id='set' x='100' y='50' width='10' height='10' onclick='document.documentElement.setCurrentTime(0.75)'/>",
        )
        val runner = runner(document)
        runner.chapterOpened(0)
        val page = document.pages.single()
        now = 500
        assertEquals(0, lefts(page).first())
        assertNull(assertNotNull(page.motion).nextChange(now), "nothing moves before the script starts it")
        runner.tap(page, 5.0, 55.0)
        assertEquals(listOf(0, 200), listOf(500L, 700L).map { lefts(page, it).first() })
        now = 800
        runner.tap(page, 55.0, 55.0)
        assertEquals(listOf(300, 300), listOf(800L, 2_000L).map { lefts(page, it).first() })
        assertNull(assertNotNull(page.motion).nextChange(now), "a paused clock asks for no frame")
        now = 2_000
        runner.tap(page, 105.0, 55.0)
        assertEquals(250, lefts(page).first(), "0.75 s is a quarter of a second after the call")
        assertEquals(emptyList(), runner.failures.map { it.message })
    }

    @Test
    fun a_link_to_an_animation_starts_it_and_leads_nowhere(): TestResult = scriptTest {
        val document = svg(
            "<rect width='10' height='10'><animate id='a' attributeName='x' begin='indefinite' from='0' to='100' dur='1s'/></rect>" +
                "<a href='#a'><rect y='50' width='10' height='10'/></a><script>var x;</script>",
        )
        val runner = runner(document)
        runner.chapterOpened(0)
        val page = document.pages.single()
        assertEquals(0, page.hyperlinks.size)
        now = 200
        assertTrue(runner.tap(page, 5.0, 55.0))
        assertEquals(400, lefts(page, 600).first())
    }

    /** A shape is hit where the animation has it, not where its attributes put it. */
    @Test
    fun a_tap_reaches_a_shape_where_it_is_now(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val document = svg("<rect width='10' height='10' onclick='console.log(\"hit\")'><animate attributeName='x' from='0' to='100' dur='1s'/></rect>")
        val runner = runner(document, console)
        runner.chapterOpened(0)
        now = 500
        runner.tap(document.pages.single(), 5.0, 5.0)
        assertEquals(emptyList(), console)
        runner.tap(document.pages.single(), 55.0, 5.0)
        assertEquals(listOf("hit"), console)
    }

    @Test
    fun the_svg_of_a_scripted_book_moves_and_answers_its_scripts(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val document = ScriptBooks.chapter(
            "<svg xmlns='http://www.w3.org/2000/svg' id='s' width='200' height='100'>" +
                "<rect id='r' width='10' height='10'><animate id='a' attributeName='x' from='0' to='100' dur='1s' fill='freeze'/></rect></svg>" +
                "<script>document.getElementById('a').onend = function () { console.log('end ' + document.getElementById('r').x.animVal.value); };</script>",
        )
        val runner = EpubScriptRunner(document, onConsole = { _, m -> console += m }, clock = { now }).also { open += it }
        runner.chapterOpened(0)
        val page = document.page(KiteLocation(0, 0))
        val start = lefts(page).last()
        now = 400
        runner.pumpTimers(now)
        assertEquals(start + 300, lefts(page).last(), "40 pixels are 30 points")
        assertTrue(runner.hasTimers)
        assertEquals(600L, runner.pumpTimers(now))
        now = 1_000
        assertNull(runner.pumpTimers(now))
        assertEquals(listOf("end 100"), console)
    }

    private companion object {
        const val DOM_FILE = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" id="top" width="200" height="100">
<rect id="r" x="7" width="10" height="10"><animate id="a" attributeName="x" begin="indefinite" from="0" to="100" dur="2s" fill="freeze"/></rect>
<rect id="q" x="5" y="20" width="10" height="10" fill="red"><animate id="b" attributeName="x" begin="1s" values="0;40" dur="4s" repeatCount="2"/><set id="c" attributeName="fill" to="blue" begin="2s"/></rect>
<g id="g" transform="translate(3)"><animateTransform id="t" attributeName="transform" type="rotate" from="0" to="90" dur="10s"/></g>
<polygon id="p" points="0,0 10,0 10,10"><animate attributeName="points" from="0,0 10,0 10,10" to="0,0 20,0 20,20" dur="10s"/></polygon>
<path id="cls" class="one"><set attributeName="class" to="two"/></path>
<script><![CDATA[
var out = [];
function D(id) { return document.getElementById(id); }
function n(v) { return typeof v === 'number' ? Math.round(v * 100) / 100 : String(v); }
function log(name, f) { var v; try { v = f(); } catch (e) { v = 'throws ' + e.name; } out.push(name + ' = ' + v); }
var top_ = D('top');
log('before load', function () { return top_.getCurrentTime() + ' ' + top_.animationsPaused(); });
log('types', function () { return [D('a'), D('t'), D('c')].map(function (e) { return e instanceof SVGAnimationElement; }).join(); });
log('target', function () { return D('a').targetElement.id; });
log('handler', function () { return typeof D('a').onbegin + ' ' + ('onend' in D('a')) + ' ' + ('onrepeat' in D('a')); });
function run() {
  top_.pauseAnimations();
  log('paused', function () { return top_.animationsPaused(); });
  top_.setCurrentTime(2);
  log('time', function () { return n(top_.getCurrentTime()) + ' ' + n(D('a').getCurrentTime()); });
  log('values', function () { return D('q').x.animVal.value + ' ' + D('q').x.baseVal.value + ' ' + D('q').getAttribute('x'); });
  log('same', function () { return D('q').x.animVal === D('q').x.animVal; });
  log('style', function () { return getComputedStyle(D('q')).fill; });
  log('start b', function () { return D('b').getStartTime(); });
  log('start a', function () { return D('a').getStartTime(); });
  log('simple', function () { return D('a').getSimpleDuration() + ' ' + D('b').getSimpleDuration(); });
  log('simple c', function () { return D('c').getSimpleDuration(); });
  log('transform', function () { var m = D('g').transform.animVal; return m.numberOfItems + ' ' + m.getItem(0).type + ' ' + n(m.getItem(0).angle) + ' ' + D('g').transform.baseVal.getItem(0).type; });
  log('points', function () { var l = D('p').animatedPoints; return l.numberOfItems + ' ' + n(l.getItem(1).x) + ' ' + n(D('p').points.getItem(1).x); });
  log('class', function () { return D('cls').className.animVal + ' ' + D('cls').className.baseVal; });
  D('a').beginElement();
  log('begun', function () { return D('r').x.animVal.value + ' ' + D('a').getStartTime(); });
  top_.setCurrentTime(3);
  log('half', function () { return D('r').x.animVal.value; });
  D('a').endElement();
  top_.setCurrentTime(3.5);
  log('ended', function () { return D('r').x.animVal.value; });
  D('a').beginElementAt(1);
  top_.setCurrentTime(4.25);
  log('waiting', function () { return D('r').x.animVal.value + ' ' + D('a').getStartTime(); });
  top_.setCurrentTime(5);
  log('later', function () { return D('r').x.animVal.value; });
  var added = document.createElementNS('http://www.w3.org/2000/svg', 'animate');
  added.setAttribute('attributeName', 'width'); added.setAttribute('from', '10'); added.setAttribute('to', '110'); added.setAttribute('dur', '10s');
  D('q').appendChild(added);
  top_.setCurrentTime(6);
  log('added', function () { return D('q').width.animVal.value; });
  added.setAttribute('to', '210');
  top_.setCurrentTime(6);
  log('changed', function () { return D('q').width.animVal.value; });
  D('b').remove();
  top_.setCurrentTime(6);
  log('removed', function () { return D('q').x.animVal.value; });
  log('arguments', function () { return top_.setCurrentTime(); });
  log('not a number', function () { return D('a').beginElementAt('x'); });
  top_.unpauseAnimations();
  log('unpaused', function () { return top_.animationsPaused(); });
  console.log('SVG\n' + out.join('\n'));
}
window.addEventListener('load', function () { setTimeout(run, 20); });
]]></script></svg>
"""
        val DOM_WANTED = """
before load = 0 false
types = true,true,true
target = r
handler = object true true
paused = true
time = 2 2
values = 10 5 5
same = true
style = rgb(0, 0, 255)
start b = 1
start a = throws InvalidStateError
simple = 2 4
simple c = throws NotSupportedError
transform = 1 4 18 2
points = 3 12 10
class = two one
begun = 0 2
half = 50
ended = 50
waiting = 50 4.5
later = 25
added = 70
changed = 130
removed = 5
arguments = throws TypeError
not a number = throws TypeError
unpaused = false
""".trim()

        const val EVENTS_FILE = """<svg xmlns="http://www.w3.org/2000/svg" id="top" width="200" height="100">
<rect id="r" x="7" width="10" height="10"><animate id="a" attributeName="x" from="0" to="100" dur="0.2s" repeatCount="3" onbegin="log('onbegin', evt)" onrepeat="log('onrepeat', evt)"/>
<set id="s" attributeName="fill" to="red" begin="a.end" dur="0.1s"/></rect>
<script><![CDATA[
var out = [];
function log(name, e) { out.push(name + ' ' + e.type + ' ' + e.target.id + ' ' + e.detail + ' ' + e.bubbles + ' ' + e.cancelable + ' ' + (e instanceof Event)); }
var a = document.getElementById('a'), s = document.getElementById('s');
a.addEventListener('repeatEvent', function (e) { log('listener', e); });
a.onend = function (e) { log('onend', e); };
s.addEventListener('beginEvent', function (e) { log('chained', e); });
s.addEventListener('endEvent', function (e) { log('chained', e); console.log('SVG\n' + out.join('\n')); });
document.documentElement.addEventListener('beginEvent', function (e) { log('root', e); });
]]></script></svg>
"""
        val EVENTS_WANTED = """
onbegin beginEvent a 0 false false true
onrepeat repeatEvent a 1 false false true
listener repeatEvent a 1 false false true
onrepeat repeatEvent a 2 false false true
listener repeatEvent a 2 false false true
onend endEvent a 0 false false true
chained beginEvent s 0 false false true
chained endEvent s 0 false false true
""".trim()
    }
}
