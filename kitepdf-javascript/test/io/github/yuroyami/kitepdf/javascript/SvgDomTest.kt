package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.svg.SvgDocument
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.TestResult

/**
 * The SVG DOM in the scripts of a standalone SVG (#1377). Each expected line is what headless
 * Chromium 159 logs for the same file, except for five where it leaves SVG 2:
 * - `bbox type` and `ctm type`: `SVGRect`, `SVGMatrix` and `SVGPoint` are other names of `DOMRect`,
 *   `DOMMatrix` and `DOMPoint` (4.5.3 and 8.13). Chromium keeps interfaces of its own.
 * - `consolidate`: the attribute follows the list (8.15.4). Chromium leaves the old text.
 * - `hrefs`: a new value goes to `xlink:href` where the element has only that (4.5.6). Chromium keeps the old text there.
 * - `points clear`: the attribute of an empty list is an empty string (4.5.1). Chromium removes it.
 */
class SvgDomTest {

    private val runners = ArrayList<SvgScriptRunner>()

    @AfterTest
    fun closeRunners() {
        runners.forEach { it.close() }
    }

    @Test
    fun the_svg_dom_answers_as_a_browser_does(): TestResult = scriptTest {
        assertEquals(CHROMIUM.joinToString("\n"), logged(FILE).joinToString("\n"))
    }

    /** Chromium runs a deferred script of an SVG at once. SVG 2, 15.4 gives it the order it has in HTML. */
    @Test
    fun scripts_run_in_document_order_and_then_the_load_events(): TestResult = scriptTest {
        val expected = listOf(
            "first true loading", "ext a true", "ext b true", "ecma", "cdata", "made", "after made", "deferred true loading", "module", "ready",
            "onload load true true true complete", "window load true", "timer",
        )
        val files = mapOf(
            "ext.js" to "log.push('ext ' + (document.currentScript ? document.currentScript.getAttribute('id') : null) + ' ' + !!document.getElementById('late'));",
            "deferred.js" to "log.push('deferred ' + !!document.getElementById('late') + ' ' + document.readyState);",
        )
        assertEquals(expected.joinToString("\n"), logged(ORDER) { files[it]?.encodeToByteArray() }.joinToString("\n"))
    }

    /** The DOM reads a value with what it took before the script ran, and never past the end of an array (#540). */
    @Test
    fun a_script_that_replaces_built_ins_changes_no_value(): TestResult = scriptTest {
        val out = logged(
            """<svg xmlns="http://www.w3.org/2000/svg" id="s" width="100" height="100" preserveAspectRatio="xMinYMin">
            <rect id="r" width=" 2IN " height="1e1" transform=" translate(1 2) , rotate(30)"/><marker id="m" orient="0.5turn"/><clipPath id="c"/>
            <script>
            RegExp.prototype.exec = RegExp.prototype[Symbol.replace] = function () { throw new Error('replaced'); };
            String.prototype.trim = String.prototype.charAt = String.prototype.indexOf = function () { throw new Error('replaced'); };
            Array.prototype.indexOf = Array.prototype.push = function () { throw new Error('replaced'); };
            Array.prototype[1] = 'slice'; Array.prototype[2] = '2';
            function get(id) { return document.getElementById(id); }
            var out = 'SVG', r = get('r'), t = r.transform.baseVal, ratio = get('s').preserveAspectRatio.baseVal;
            out += '\n' + (r.width.baseVal.value + ' ' + r.height.baseVal.value + ' ' + t.numberOfItems + ' ' + t.getItem(1).angle);
            out += '\n' + (ratio.align + ' ' + ratio.meetOrSlice + ' ' + get('c').clipPathUnits.baseVal + ' ' + get('m').orientAngle.baseVal.value);
            try { r.x.baseVal.valueAsString = '1 2'; } catch (e) { out += '\n' + e.name; }
            console.log(out);
            </script></svg>""",
        )
        assertEquals(listOf("192 10 2 30", "2 1 1 180", "SyntaxError"), out)
    }

    private suspend fun logged(svg: String, load: ((String) -> ByteArray?)? = null): List<String> {
        val console = ArrayList<String>()
        var now = 0L
        val runner = SvgScriptRunner(SvgDocument.open(svg.encodeToByteArray()), onConsole = { _, m -> console += m }, loadScript = load, clock = { now })
            .also { runners += it }
        runner.chapterOpened(0)
        while (console.none { it.startsWith("SVG") } && now < 1_000) {
            now += 10
            runner.pumpTimers(now)
        }
        assertEquals(emptyList(), runner.failures.map { it.message })
        return console.last().lines().drop(1)
    }

    private companion object {
        const val FILE = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" id="top" width="400" height="300" viewBox="0 0 800 600">
<defs><linearGradient id="grad" gradientTransform="rotate(9)"><stop offset="0.5"/></linearGradient><clipPath id="clip"><rect width="5" height="5"/></clipPath>
<marker id="mk" orient="45deg" markerUnits="userSpaceOnUse"/></defs>
<g id="g" transform="translate(10 20) scale(2)"><rect id="r" x="10" y="20" width="50%" height="2cm" fill="red" stroke="blue" stroke-width="4"/>
<circle id="c" cx="100" cy="100" r="30"/></g>
<polygon id="poly" points="1,2 3,4 5 6"/>
<path id="p" d="M0 300H100V400"/>
<path id="none"/>
<text id="t" x="10 20 30" y="500" dx="1 2px" rotate="0 45">abcdef</text>
<svg id="inner" x="400" y="300" width="200" height="200" viewBox="0 0 100 100" preserveAspectRatio="xMinYMax slice"><rect id="ir" width="50" height="50" fill="green"/></svg>
<use id="u" xlink:href="#c" x="300"/>
<a id="link" xlink:href="#there" target="_top"><rect id="lr" x="700" width="50" height="50"/></a>
<script type="text/javascript"><![CDATA[
var out = [];
function D_(id) { return document.getElementById(id); }
function n(v) { return typeof v === 'number' ? Math.round(v * 100) / 100 : String(v); }
function box(b) { return [b.x, b.y, b.width, b.height].map(n).join(' '); }
function mx(m) { return m && [m.a, m.b, m.c, m.d, m.e, m.f].map(n).join(' '); }
function pt(p) { return n(p.x) + ',' + n(p.y); }
function log(name, f) { var v; try { v = f(); } catch (e) { v = 'throws ' + e.name; } out.push(name + ' = ' + v); }
log('root', function () { return [document.rootElement === document.documentElement, document.documentElement.id, document.documentElement.nodeName, window.innerWidth, window.innerHeight].join(); });
log('script', function () { return document.currentScript.type + ' ' + document.currentScript.nodeName; });
log('bbox', function () { return box(D_('r').getBBox()) + ' | ' + box(D_('g').getBBox()) + ' | ' + box(D_('none').getBBox()); });
log('bbox type', function () { return D_('r').getBBox() instanceof DOMRect && SVGRect === DOMRect; });
log('ctm', function () { return mx(D_('r').getCTM()) + ' | ' + mx(D_('ir').getCTM()) + ' | ' + mx(D_('g').getScreenCTM()); });
log('ctm type', function () { return D_('r').getCTM() instanceof DOMMatrix && SVGMatrix === DOMMatrix && SVGPoint === DOMPoint; });
log('client', function () { return box(D_('c').getBoundingClientRect()) + ' | ' + box(D_('ir').getBoundingClientRect()) + ' | ' + box(D_('top').getBoundingClientRect()); });
log('length', function () { return [D_('p').getTotalLength(), Math.floor(D_('c').getTotalLength()), D_('none').getTotalLength()].join(); });
log('point', function () { return pt(D_('p').getPointAtLength(150)) + ' ' + pt(D_('p').getPointAtLength(-5)) + ' ' + pt(D_('p').getPointAtLength(1e6)); });
log('point of nothing', function () { return D_('none').getPointAtLength(0); });
log('point of no number', function () { return D_('p').getPointAtLength(NaN); });
log('fill', function () { return [D_('c').isPointInFill(new DOMPoint(100, 100)), D_('c').isPointInFill({ x: 1, y: 1 }), D_('r').isPointInStroke({ x: 11, y: 21 }), D_('r').isPointInFill()].join(); });
log('text', function () { return [D_('t').getNumberOfChars(), pt(D_('t').getStartPositionOfChar(1)), n(D_('t').getRotationOfChar(1))].join(' '); });
log('text beyond', function () { return D_('t').getStartPositionOfChar(6); });
log('text sub', function () { return D_('t').getSubStringLength(6, 1); });
log('viewports', function () { return [D_('ir').nearestViewportElement.id, D_('ir').farthestViewportElement.id, D_('ir').ownerSVGElement.id, D_('top').ownerSVGElement].join(); });
log('hit', function () { return [[60, 60], [105, 110], [210, 160], [360, 10], [390, 290], [500, 10]].map(function (p) { var e = document.elementFromPoint(p[0], p[1]); return e && e.id; }).join(); });
log('hits', function () { return Array.from(document.elementsFromPoint(105, 110)).map(function (e) { return e.id; }).join(); });
log('length list', function () { var l = D_('t').x.baseVal; return [l.numberOfItems, l.length, l.getItem(1).value, l[2].value, D_('t').dx.baseVal.getItem(1).unitType, l instanceof SVGLengthList].join(); });
log('lengths', function () { var r = D_('r'); return [r.width.baseVal.value, r.width.baseVal.unitType, r.width.baseVal.valueInSpecifiedUnits, n(r.height.baseVal.value), r.height.baseVal.valueAsString, r.rx.baseVal.value, r.width.animVal.value].join(); });
log('set length', function () { var r = D_('r'); r.x.baseVal.value = 12; r.width.baseVal.valueAsString = '30px'; r.height.baseVal.convertToSpecifiedUnits(SVGLength.SVG_LENGTHTYPE_PX); r.y.baseVal.newValueSpecifiedUnits(7, 3); return [r.getAttribute('x'), r.getAttribute('width'), r.getAttribute('height').slice(0, 6), r.getAttribute('y'), box(r.getBBox())].join(); });
log('bad length', function () { D_('r').x.baseVal.valueAsString = 'wide'; });
log('bad unit', function () { D_('r').x.baseVal.newValueSpecifiedUnits(0, 3); });
log('same object', function () { var r = D_('r'), w = r.width; r.setAttribute('width', '44'); return [w === r.width, w.baseVal === r.width.baseVal, w.baseVal.value].join(); });
log('transform', function () { var l = D_('g').transform.baseVal; return [l.numberOfItems, l.getItem(0).type, l.getItem(1).type, mx(l.getItem(1).matrix)].join(); });
log('transform edits', function () {
  var g = D_('g'), l = g.transform.baseVal, t = D_('top').createSVGTransform();
  t.setRotate(30, 4, 5); l.appendItem(t); var a = g.getAttribute('transform');
  l.getItem(0).setTranslate(7, 8); var b = g.getAttribute('transform');
  l.getItem(1).matrix.e = 3; var c = g.getAttribute('transform') + ' ' + l.getItem(1).type;
  l.removeItem(2); l.insertItemBefore(t, 0); return [a, b, c, g.getAttribute('transform'), t.angle].join(' | '); });
log('consolidate', function () { var g = D_('g'); g.setAttribute('transform', 'translate(7 8)scale(2 3)'); return mx(g.transform.baseVal.consolidate().matrix) + ' ' + g.getAttribute('transform'); });
log('bad transform', function () { var g = D_('c'); g.setAttribute('transform', 'translate(1 2) spin(4)'); var k = g.transform.baseVal.numberOfItems; g.removeAttribute('transform'); return k; });
log('initialize', function () { var g = D_('g'); g.transform.baseVal.initialize(D_('top').createSVGTransformFromMatrix(D_('top').createSVGMatrix().translate(10, 20).scale(2))); return g.getAttribute('transform'); });
log('points', function () { var p = D_('poly'), l = p.points, q = D_('top').createSVGPoint(); q.x = 9; q.y = 8; l.appendItem(q); l.getItem(0).x = 1.5; q.y = 7; return p.getAttribute('points') + ' ' + l.numberOfItems + ' ' + l[3].y; });
log('points out', function () { return D_('poly').points.getItem(9); });
log('points clear', function () { var p = D_('poly'); p.points.clear(); return '[' + p.getAttribute('points') + '] ' + p.points.length; });
log('viewBox', function () { var v = D_('top').viewBox; v.baseVal.width = 801; var a = D_('top').getAttribute('viewBox'); v.baseVal.width = 800; return a + ' ' + box(v.baseVal); });
log('ratio', function () { var r = D_('inner').preserveAspectRatio.baseVal, a = r.align + ' ' + r.meetOrSlice; r.align = SVGPreserveAspectRatio.SVG_PRESERVEASPECTRATIO_XMAXYMID; r.meetOrSlice = 1; return a + ' ' + D_('inner').getAttribute('preserveAspectRatio'); });
log('enumerations', function () { var c = D_('clip').clipPathUnits, a = c.baseVal; c.baseVal = SVGUnitTypes.SVG_UNIT_TYPE_OBJECTBOUNDINGBOX; return [a, D_('clip').getAttribute('clipPathUnits'), D_('grad').gradientUnits.baseVal, D_('grad').spreadMethod.baseVal, D_('mk').markerUnits.baseVal, D_('mk').orientType.baseVal, D_('mk').orientAngle.baseVal.value].join(); });
log('bad enumeration', function () { D_('clip').clipPathUnits.baseVal = 9; });
log('numbers', function () { var s = document.querySelector('stop'), a = s.offset.baseVal; s.offset.baseVal = 0.25; return [a, s.getAttribute('offset'), D_('p').pathLength.baseVal, D_('t').rotate.baseVal.getItem(1).value].join(); });
log('hrefs', function () { var u = D_('u'), a = u.href.baseVal; u.href.baseVal = '#r'; return [a, u.getAttribute('href'), u.getAttribute('xlink:href'), D_('link').href.baseVal, D_('link').target.baseVal].join(); });
log('class', function () { var r = D_('r'); r.setAttribute('class', 'a b'); r.classList.add('c'); return r.className.baseVal; });
log('svg makes', function () { var s = D_('top'); return [s.createSVGNumber().value, s.createSVGLength().value, s.createSVGAngle().unitType, box(s.createSVGRect()), mx(s.createSVGMatrix()), s.createSVGTransform().type, s.suspendRedraw(5), s.currentScale, pt(s.currentTranslate), s.getElementById('ir').id, s.getElementById('zzz')].join(); });
log('areas', function () { var s = D_('top'), q = s.createSVGRect(); q.x = 345; q.y = -1; q.width = 60; q.height = 60; return [Array.from(s.getIntersectionList(q, null)).map(function (e) { return e.id; }).join(' '), s.checkIntersection(D_('lr'), q), s.checkEnclosure(D_('lr'), q), s.checkEnclosure(D_('p'), q)].join(); });
log('style', function () { var s = getComputedStyle(D_('r')); return [s.fill, s.getPropertyValue('stroke'), s.strokeWidth].join(); });
log('inherited style', function () { D_('g').setAttribute('fill', '#0f0'); return getComputedStyle(D_('c')).fill; });
log('new shape', function () { var e = document.createElementNS('http://www.w3.org/2000/svg', 'rect'); e.setAttribute('width', 20); var a = box(e.getBBox()); e.setAttribute('height', 10); document.rootElement.appendChild(e); return a + ' | ' + box(e.getBBox()) + ' ' + (e instanceof SVGRectElement); });
log('names', function () { return ['SVGAnimatedLength', 'SVGAnimatedTransformList', 'SVGTransform', 'SVGPointList', 'SVGAngle', 'SVGNumber', 'SVGPreserveAspectRatio'].map(function (k) { return typeof window[k] + Object.prototype.toString.call(window[k].prototype); }).join(); });
log('construct', function () { return new SVGLength(); });
log('no network', function () { return typeof SVGElement; });
console.log('SVG\n' + out.join('\n'));
]]></script>
</svg>"""

        val CHROMIUM = listOf(
        "root = true,top,svg,400,300",
        "script = text/javascript script",
        "bbox = 10 20 400 75.59 | 10 20 400 110 | 0 0 0 0",
        "bbox type = true",
        "ctm = 1 0 0 1 5 10 | 2 0 0 2 400 300 | 1 0 0 1 5 10",
        "ctm type = true",
        "client = 75 80 60 60 | 200 150 50 50 | 0 0 400 300",
        "length = 200,188,0",
        "point = 100,350 0,300 100,400",
        "point of nothing = throws InvalidStateError",
        "point of no number = throws TypeError",
        "fill = true,false,true,false",
        "text = 6 22,500 45",
        "text beyond = throws IndexSizeError",
        "text sub = throws IndexSizeError",
        "viewports = inner,top,inner,",
        "hit = r,c,ir,lr,top,",
        "hits = c,top",
        "length list = 3,3,20,30,5,true",
        "lengths = 400,2,50,75.59,2cm,0,400",
        "set length = 12,30px,75.590,3mm,12 11.34 30 75.59",
        "bad length = throws SyntaxError",
        "bad unit = throws NotSupportedError",
        "same object = true,true,44",
        "transform = 2,2,3,2 0 0 2 0 0",
        "transform edits = translate(10 20) scale(2 2) rotate(30 4 5) | translate(7 8) scale(2 2) rotate(30 4 5) | translate(7 8) matrix(2 0 0 2 3 0) rotate(30 4 5) 1 | rotate(30 4 5) translate(7 8) matrix(2 0 0 2 3 0) | 30",
        "consolidate = 2 0 0 3 7 8 matrix(2 0 0 3 7 8)",
        "bad transform = 0",
        "initialize = matrix(2 0 0 2 10 20)",
        "points = 1.5 2 3 4 5 6 9 7 4 7",
        "points out = throws IndexSizeError",
        "points clear = [] 0",
        "viewBox = 0 0 801 600 0 0 800 600",
        "ratio = 8 2 xMaxYMid meet",
        "enumerations = 1,objectBoundingBox,2,1,1,2,45",
        "bad enumeration = throws TypeError",
        "numbers = 0.5,0.25,0,45",
        "hrefs = #c,,#r,#there,_top",
        "class = a b c",
        "svg makes = 0,0,1,0 0 0 0,1 0 0 1 0 0,1,1,1,0,0,ir,",
        "areas = lr,true,true,false",
        "style = rgb(255, 0, 0),rgb(0, 0, 255),4px",
        "inherited style = rgb(0, 255, 0)",
        "new shape = 0 0 0 0 | 0 0 20 10 true",
        "names = function[object SVGAnimatedLength],function[object SVGAnimatedTransformList],function[object SVGTransform],function[object SVGPointList],function[object SVGAngle],function[object SVGNumber],function[object SVGPreserveAspectRatio]",
        "construct = throws TypeError",
        "no network = function",
        )

        const val ORDER = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100" height="100" onload="log.push('onload ' + evt.type + ' ' + (evt === event) + ' ' + (evt.target === document.documentElement) + ' ' + (this === evt.currentTarget) + ' ' + document.readyState)">
<script>var log = ['first ' + !!document.getElementById('late') + ' ' + document.readyState];
document.addEventListener('DOMContentLoaded', function () { log.push('ready'); });
window.addEventListener('load', function (e) { log.push('window load ' + (e.target === document)); });
setTimeout(function () { log.push('timer'); console.log('SVG\n' + log.join('\n')); }, 50);</script>
<script id="a" href="ext.js"/>
<script id="b" xlink:href="ext.js"/>
<script id="c" defer="defer" href="deferred.js"/>
<script type="application/ecmascript">log.push('ecma');</script>
<script type="text/plain">log.push('plain');</script>
<script type="module">log.push('module');</script>
<script><![CDATA[ if (1 < 2 && 3 > 2) log.push('cdata'); ]]></script>
<rect id="late" width="10" height="10"/>
<script>var made = document.createElementNS('http://www.w3.org/2000/svg', 'script'); made.textContent = "log.push('made')"; document.documentElement.appendChild(made); log.push('after made');</script>
</svg>"""
    }
}
