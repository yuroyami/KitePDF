package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubPage
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.svg.SvgDocument
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** The scripts of a standalone SVG run over the page that shows it, and those of an SVG in a book over the book's page (#1377). */
class SvgScriptRunnerTest {

    private val open = ArrayList<AutoCloseable>()

    @AfterTest
    fun closeRunners() {
        open.forEach { it.close() }
    }

    private fun svg(text: String) = SvgDocument.open(text.encodeToByteArray())

    private fun runner(
        svg: SvgDocument, policy: EpubScriptPolicy = EpubScriptPolicy(), console: MutableList<String>? = null,
        loadScript: ((String) -> ByteArray?)? = null, clock: (() -> Long)? = null,
    ) = SvgScriptRunner(svg, policy, onConsole = { _, m -> console?.add(m) }, loadScript = loadScript, clock = clock).also { open += it }

    private fun book(document: EpubDocument, console: MutableList<String>? = null, clock: (() -> Long)? = null) =
        EpubScriptRunner(document, onConsole = { _, m -> console?.add(m) }, clock = clock).also { open += it }

    private class Fill(val colour: String, val box: List<Int>)

    /** What [page] fills, by colour, with the box of each fill in tenths of a unit. */
    private fun fills(page: KitePage): List<Fill> = RecordingCanvas().also { page.renderTo(it) }.calls.filterIsInstance<RecordingCanvas.Call.Fill>().map { c ->
        val points = c.path.segments.flatMap { s ->
            when (s) {
                is KitePath.Segment.MoveTo -> listOf(s.x to s.y)
                is KitePath.Segment.LineTo -> listOf(s.x to s.y)
                else -> emptyList()
            }
        }.map { (x, y) -> c.ctm.transformX(x, y) to c.ctm.transformY(x, y) }
        fun v(d: Double) = kotlin.math.round(d * 10).toInt()
        val hex = listOf(c.color.r, c.color.g, c.color.b).joinToString("") { (it * 15).toInt().toString(16) }
        Fill(hex, if (points.isEmpty()) emptyList() else listOf(v(points.minOf { it.first }), v(points.minOf { it.second }), v(points.maxOf { it.first }), v(points.maxOf { it.second })))
    }

    private fun words(page: KitePage) = assertNotNull(page.textContent())

    private fun colours(page: KitePage) = fills(page).map { it.colour }

    private fun SvgScriptRunner.assertClean() = assertEquals(emptyList(), failures.map { it.message })

    /* ── the four files of the issue, alone ── */

    @Test
    fun an_onclick_changes_the_fill_of_the_shape_that_was_tapped(): TestResult = scriptTest {
        val document = svg(CLICK)
        val page = document.pages.single()
        val scripts = runner(document)
        scripts.chapterOpened(0)
        assertTrue(document.isScripted(0))
        assertEquals(listOf("f00", "00f"), colours(page))
        val before = page.contentVersion

        assertFalse(scripts.tap(page, 50.0, 50.0))
        assertEquals(listOf("0f0", "00f"), colours(page))
        assertTrue(page.contentVersion != before)
        assertEquals(document.chapterRevision, page.contentVersion)

        scripts.tap(page, 150.0, 50.0)
        assertEquals(listOf("0f0", "00f"), colours(page), "a tap beside the shape does not reach it")
        scripts.assertClean()
    }

    @Test
    fun a_script_builds_a_chart(): TestResult = scriptTest {
        val document = svg(CHART)
        val scripts = runner(document)
        assertEquals(0, fills(document.pages.single()).size)
        scripts.chapterOpened(0)
        assertEquals(listOf(listOf(100, 600, 300, 1000), listOf(400, 200, 600, 1000), listOf(700, 400, 900, 1000)), fills(document.pages.single()).map { it.box })
        assertEquals("four eight six", words(document.pages.single()).plainText.split(Regex("\\s+")).joinToString(" "))
        scripts.assertClean()
    }

    @Test
    fun a_timer_moves_a_shape(): TestResult = scriptTest {
        var now = 0L
        val document = svg(TIMER)
        val scripts = runner(document, clock = { now })
        var told = 0
        val stop = document.onRevision { told++ }
        scripts.chapterOpened(0)
        assertTrue(scripts.hasTimers)
        for (i in 1..3) { now += 100; scripts.pumpTimers(now) }
        assertEquals(listOf(300, 0, 400, 100), fills(document.pages.single()).single().box)
        assertEquals(3, told)
        stop()
        now += 100
        scripts.pumpTimers(now)
        assertEquals(3, told)
        scripts.assertClean()
    }

    @Test
    fun a_label_is_centred_by_its_box(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val document = svg(LABEL)
        val scripts = runner(document, console = console)
        scripts.chapterOpened(0)
        val line = words(document.pages.single()).blocks.single().lines.single()
        assertTrue(abs((line.bounds.left + line.bounds.right) / 2 - 100) < 0.5, "the middle is at ${(line.bounds.left + line.bounds.right) / 2}")
        assertEquals(listOf("centred 100"), console)
        scripts.assertClean()
    }

    /* ── the same files in a book ── */

    private fun inline(svg: String): EpubDocument = ScriptBooks.chapter("<p>Above</p>" + svg.replace("<svg ", """<svg id="pic" style="display:block" """))

    /** Where the inline image of [page] has the point of its own pixels, in the space of the page. */
    private suspend fun at(scripts: EpubScriptRunner, console: List<String>, page: EpubPage, x: Double, y: Double): Pair<Double, Double> {
        // The script of the page wrote where the image is.
        val (left, top) = console.last { it.startsWith("place ") }.substring(6).split(" ").map { it.toDouble() }
        assertTrue(scripts.failures.isEmpty(), "${scripts.failures}")
        assertTrue(page.displayWidth > 0)
        return (left + x) * 0.75 to (top + y) * 0.75
    }

    private val placed = "<script>var pic = document.getElementById('pic').getBoundingClientRect(); console.log('place ' + pic.left + ' ' + pic.top);</script>"

    @Test
    fun a_tap_in_a_book_reaches_the_shape_in_an_inline_svg(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val document = ScriptBooks.chapter(
            "<p>Above</p><div id='around'>" + CLICK.replace("<svg ", """<svg id="pic" style="display:block" """) + "</div>" + placed +
                "<script>document.getElementById('around').addEventListener('click', function (e) { console.log('at ' + e.target.id + ' ' + e.target.ownerSVGElement.id); });</script>",
        )
        val scripts = book(document, console)
        scripts.chapterOpened(0)
        val page = document.page(KiteLocation(0, 0))
        val (x, y) = at(scripts, console, page, 50.0, 50.0)
        assertTrue("f00" in colours(page))
        scripts.tap(page, x, y)
        assertEquals(listOf("0f0", "00f"), colours(page))
        assertEquals("at shape pic", console.last())
    }

    @Test
    fun the_other_files_run_in_a_book(): TestResult = scriptTest {
        val chart = inline(CHART)
        book(chart).chapterOpened(0)
        val bars = fills(chart.page(KiteLocation(0, 0))).map { it.box }
        assertEquals(listOf(150, 150, 150), bars.map { it[2] - it[0] })
        assertEquals(listOf(300, 600, 450), bars.map { it[3] - it[1] })

        var now = 0L
        val timer = inline(TIMER)
        val moving = book(timer, clock = { now })
        moving.chapterOpened(0)
        val start = fills(timer.page(KiteLocation(0, 0))).single().box
        for (i in 1..2) { now += 100; moving.pumpTimers(now) }
        assertEquals(start[0] + 150, fills(timer.page(KiteLocation(0, 0))).single().box[0])

        val console = ArrayList<String>()
        val label = inline(LABEL)
        book(label, console).chapterOpened(0)
        assertEquals(listOf("centred 100"), console)
    }

    @Test
    fun a_book_script_finds_the_shape_at_a_point_and_its_box_in_the_window(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val document = ScriptBooks.chapter(
            """<p>Above</p><svg xmlns="http://www.w3.org/2000/svg" id="pic" style="display:block;width:200px;height:100px" viewBox="0 0 100 50">""" +
                """<g id="g" transform="translate(10 10)"><rect id="r" width="20" height="10"/></g></svg><p id="after">After</p>""" +
                """<script>
                function $(id) { return document.getElementById(id); }
                var p = $('pic').getBoundingClientRect(), r = $('r').getBoundingClientRect(), m = $('r').getScreenCTM(), c = $('r').getCTM();
                console.log([r.left - p.left, r.top - p.top, r.width, r.height].map(Math.round).join());
                console.log([m.a, m.e - p.left, m.f - p.top].map(Math.round).join() + ' ' + [c.a, c.e, c.f].map(Math.round).join());
                console.log(document.elementFromPoint(r.left + 1, r.top + 1).id + ' ' + document.elementFromPoint(p.left + 1, p.top + 1).id);
                console.log(document.elementsFromPoint(r.left + 1, r.top + 1).map(function (e) { return e.id || e.localName; }).join());
                var a = $('after').getBoundingClientRect(); console.log(document.elementFromPoint(a.left + 5, a.top + 5).id);
                console.log(document.elementFromPoint(-5, -5));
                </script>""".replace("&", "&amp;"),
        )
        val scripts = book(document, console)
        scripts.chapterOpened(0)
        assertEquals(emptyList(), scripts.failures.map { it.message })
        assertEquals(listOf("20,20,40,20", "2,20,20 2,20,20", "r pic", "r,pic,body,html", "after", "null"), console)
    }

    /** What a script measures counts in the box that the page gives the `<svg>`, once by its transform. The numbers are those of Chromium. */
    @Test
    fun a_script_measures_an_svg_that_a_style_sizes_or_moves(): TestResult = scriptTest {
        for ((svg, expected) in listOf(
            """width="100" height="100" viewBox="0 0 50 50" style="transform:translate(20px,10px) scale(2);transform-origin:0 0"""" to "2 0 0 2 0 0|4 0 0 4 20 10|60 50 100 40|10 10 25 10|r",
            """width="100" height="100" style="translate:20px 10px"""" to "1 0 0 1 0 0|1 0 0 1 20 10|30 20 50 10|10 10 50 10|r",
            """viewBox="0 0 50 50" style="width:200px;height:100px"""" to "2 0 0 2 50 0|2 0 0 2 50 0|70 20 50 20|10 10 25 10|r",
            """width="100" height="100" viewBox="0 0 50 50" transform="translate(20 10)"""" to "2 0 0 2 0 0|2 0 0 2 20 10|40 30 50 20|10 10 25 10|r",
            """width="50" height="50" style="width:200px;height:100px"""" to "1 0 0 1 0 0|1 0 0 1 0 0|10 10 100 10|10 10 100 10|r",
            """width="50%" viewBox="0 0 50 50"""" to "6 0 0 6 0 0|6 0 0 6 0 0|60 60 150 60|10 10 25 10|r",
            """class="w" width="50" height="50" viewBox="0 0 50 50"""" to "2 0 0 2 50 0|2 0 0 2 50 0|70 20 50 20|10 10 25 10|r",
            """class="m" width="400" height="400" viewBox="0 0 50 50"""" to "2 0 0 2 0 0|2 0 0 2 0 0|20 20 50 20|10 10 25 10|r",
            """width="100" height="100" viewBox="0 0 50 50" style="scale:2;transform-origin:0 0"""" to "2 0 0 2 0 0|4 0 0 4 0 0|40 40 100 40|10 10 25 10|r",
        )) {
            val console = ArrayList<String>()
            val document = ScriptBooks.book(
                items = listOf(ScriptBooks.Item("a.xhtml", "application/xhtml+xml", properties = "scripted", spine = true)),
                files = mapOf("a.xhtml" to ScriptBooks.xhtml(head = "<style>body{margin:0} svg{display:block} .w{width:200px;height:100px} .m{max-width:100px;max-height:100px}</style>", body = """<svg xmlns="http://www.w3.org/2000/svg" $svg>""" +
                    """<rect id="r" x="10" y="10" width="50%" height="10"/></svg><script>
                    function f(m) { return [m.a, m.b, m.c, m.d, m.e, m.f].map(Math.round).join(' '); }
                    var r = document.getElementById('r'), c = r.getBoundingClientRect(), b = r.getBBox();
                    console.log([f(r.getCTM()), f(r.getScreenCTM()), [c.left, c.top, c.width, c.height].map(Math.round).join(' '),
                        [b.x, b.y, b.width, b.height].join(' '), document.elementFromPoint(c.left + 1, c.top + 1).id].join('|'));
                    </script>""")),
                settings = EpubSettings(pageWidth = 450.0, pageHeight = 450.0, margin = 0.0),
            )
            book(document, console).chapterOpened(0)
            assertEquals(listOf(expected), console, svg)
        }
    }

    @Test
    fun a_link_inside_an_inline_svg_is_the_viewers_unless_a_script_prevents_it(): TestResult = scriptTest {
        val console = ArrayList<String>()
        fun page(handler: String) = ScriptBooks.chapter(
            """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" id="pic" width="100" height="100" style="display:block">""" +
                """<a xlink:href="next.xhtml"><rect id="shape" width="100" height="100" $handler/></a></svg>$placed""",
            extraFiles = mapOf("next.xhtml" to ScriptBooks.xhtml(body = "<p>Next.</p>")),
        )
        val plain = page("")
        val scripts = book(plain, console)
        scripts.chapterOpened(0)
        val first = plain.page(KiteLocation(0, 0))
        val (x, y) = at(scripts, console, first, 50.0, 50.0)
        assertFalse(scripts.tap(first, x, y), "a plain link is the viewer's to follow")
        assertEquals(1, first.hyperlinks.size)
        val held = page("""onclick="return false" """)
        val holding = book(held)
        holding.chapterOpened(0)
        assertTrue(holding.tap(held.page(KiteLocation(0, 0)), x, y), "a handler that returns false prevents the link")
    }

    @Test
    fun an_svg_chapter_takes_taps_and_an_image_stays_closed(): TestResult = scriptTest {
        val document = ScriptBooks.book(
            items = listOf(ScriptBooks.Item("a.svg", "image/svg+xml", properties = "scripted", spine = true), ScriptBooks.Item("b.xhtml", "application/xhtml+xml", properties = "scripted", spine = true)),
            files = mapOf("a.svg" to CLICK, "b.xhtml" to ScriptBooks.xhtml(body = """<img src="a.svg" onclick="this.title = 'x'"/><script>console.log(document.querySelectorAll('rect').length);</script>""")),
        )
        val console = ArrayList<String>()
        val scripts = book(document, console)
        scripts.chapterOpened(0)
        val page = document.page(KiteLocation(0, 0))
        val red = fills(page).first { it.colour == "f00" }.box
        val (x, y) = (red[0] + red[2]) / 20.0 to (red[1] + red[3]) / 20.0
        scripts.tap(page, x, y)
        assertEquals(listOf("0f0", "00f"), colours(page))
        scripts.chapterOpened(1)
        assertEquals(listOf("0"), console)
    }

    /* ── events ── */

    @Test
    fun an_event_has_the_shape_as_its_target_and_bubbles_to_the_root(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val document = svg(
            """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200" onclick="note('root', evt)">
            <g id="g" onclick="note('g', evt)"><rect id="r" x="10" y="10" width="50" height="50" onclick="note('r', evt)" onpointerdown="note('down', evt)"/></g>
            <use id="u" href="#r" x="100" onclick="note('u', evt)"/>
            <script>function note(name, e) { console.log(name + ' ' + e.type + ' ' + (e.target.id || e.target.nodeName) + ' ' + e.eventPhase + ' ' + e.clientX + ',' + e.clientY + ' ' + (e.view === window)); }</script></svg>""",
        )
        val scripts = runner(document, console = console)
        val page = document.pages.single()
        scripts.chapterOpened(0)
        scripts.tap(page, 20.0, 30.0)
        assertEquals(
            listOf("down pointerdown r 2 20,30 true", "r click r 2 20,30 true", "g click r 3 20,30 true", "root click r 3 20,30 true"), console,
        )
        console.clear()
        // SVG 2, 5.6: what a use shows is no part of the tree, so the use is the target outside of it.
        scripts.tap(page, 120.0, 30.0)
        assertEquals(listOf("u click u 2 120,30 true", "root click u 3 120,30 true"), console)
        console.clear()
        scripts.tap(page, 190.0, 190.0)
        assertEquals(listOf("root click svg 2 190,190 true"), console)
        scripts.assertClean()
    }

    @Test
    fun links_and_text_and_size_follow_the_changed_tree(): TestResult = scriptTest {
        val went = ArrayList<String>()
        val document = svg(
            """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><a id="a" href="https://example.org/one"><rect width="50" height="50"/></a><text id="t" y="90">Old</text>
            <rect id="b" x="50" width="50" height="50" onclick="document.getElementById('a').setAttribute('href', 'https://example.org/two'); document.getElementById('t').textContent = 'New'; document.documentElement.setAttribute('width', 150)"/>
            <rect y="50" width="50" height="20" onclick="location.href = 'page two.html#x'"/></svg>""",
        )
        val page = document.pages.single()
        val scripts = runner(document)
        scripts.onNavigate { went += it }
        scripts.chapterOpened(0)
        assertEquals("https://example.org/one", page.hyperlinks.single().uri)
        scripts.tap(page, 75.0, 25.0)
        assertEquals("https://example.org/two", page.hyperlinks.single().uri)
        assertEquals("New", words(page).plainText.trim())
        assertEquals(150.0, page.displayWidth)
        assertFalse(scripts.tap(page, 25.0, 25.0), "a plain link is the viewer's to follow")
        assertEquals(emptyList(), went)
        scripts.tap(page, 10.0, 60.0)
        assertEquals(1, went.size)
        assertTrue(went.single().endsWith("page%20two.html#x") || went.single() == "page two.html#x", went.single())
        scripts.assertClean()
    }

    @Test
    fun an_animation_frame_runs_when_the_viewer_pumps(): TestResult = scriptTest {
        var now = 0L
        val document = svg("""<svg width="100" height="100"><rect id="r" width="10" height="10"/><script>var n = 0; requestAnimationFrame(function f() { document.getElementById('r').setAttribute('x', n += 5); if (n &lt; 20) requestAnimationFrame(f); });</script></svg>""")
        val scripts = runner(document, clock = { now })
        scripts.chapterOpened(0)
        while (scripts.hasTimers && now < 1_000) { now += 17; scripts.pumpTimers(now) }
        assertEquals(200, fills(document.pages.single()).single().box[0])
        assertTrue(now < 200)
    }

    /** Raphael paints with `url(<document.location>#id)`, which names an element of the document itself (CSS Values 4, 4.5). */
    @Test
    fun a_paint_by_the_documents_own_address_is_found(): TestResult = scriptTest {
        val document = svg(
            """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><linearGradient id="g"><stop stop-color="lime"/></linearGradient><rect id="r" width="10" height="10"/>
            <script>var r = document.getElementById('r'), v = "url('" + document.location + "#g')"; r.setAttribute('fill', v); if (r.getAttribute('fill') !== v) throw new Error(r.getAttribute('fill'));</script></svg>""",
        )
        val scripts = runner(document)
        scripts.chapterOpened(0)
        assertTrue("000" !in colours(document.pages.single()), "${colours(document.pages.single())}")
        scripts.assertClean()
    }

    /* ── what a script may do ── */

    @Test
    fun nothing_runs_without_a_runner_or_under_a_policy_that_denies_it(): TestResult = scriptTest {
        val document = svg(CHART)
        assertEquals(0, fills(document.pages.single()).size)
        val scripts = runner(document, EpubScriptPolicy.DENY)
        scripts.chapterOpened(0)
        scripts.tap(document.pages.single(), 10.0, 10.0)
        assertEquals(0, fills(document.pages.single()).size)
        assertEquals(0, document.chapterRevision)
        val still = svg("""<svg width="10" height="10"><rect width="10" height="10"/></svg>""")
        assertFalse(still.isScripted(0))
        val idle = runner(still)
        idle.chapterOpened(0)
        assertFalse(idle.tap(still.pages.single(), 5.0, 5.0))
        assertEquals(0, still.chapterRevision)
    }

    @Test
    fun a_script_reaches_no_network_no_file_and_no_other_document(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val asked = ArrayList<String>()
        val document = svg(
            """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100"><script href="https://example.org/lib.js"/><script><![CDATA[
            console.log(['fetch', 'XMLHttpRequest', 'WebSocket', 'EventSource', 'Worker', 'indexedDB', 'require', 'process', 'std', 'os', 'java', 'Packages', 'importScripts']
              .filter(function (n) { return typeof window[n] !== 'undefined'; }).join() + '|');
            console.log(typeof navigator.sendBeacon + ' ' + document.cookie + '|' + (window.parent === window) + (window.top === window) + ' ' + window.open);
            localStorage.setItem('a', 'b'); console.log(localStorage.getItem('a'));
            ]]></script></svg>""",
        )
        val scripts = runner(document, console = console, loadScript = { asked += it; null })
        scripts.chapterOpened(0)
        assertEquals("|", console[0])
        assertTrue(console[1].startsWith("undefined |truetrue"), console[1])
        assertEquals("b", console[2])
        assertEquals(listOf("https://example.org/lib.js"), asked, "the app is asked, and only the app")
        assertEquals(1, scripts.failures.size)
        // Storage lasts as long as the runner, and no longer.
        val again = ArrayList<String>()
        runner(svg("""<svg width="1" height="1"><script>console.log(localStorage.getItem('a'));</script></svg>"""), console = again).chapterOpened(0)
        assertEquals(listOf("null"), again)
    }

    /** The app gives the modules of an image too, by the address that the SVG writes and by the path from there (#1458). */
    @Test
    fun a_module_of_an_image_comes_from_the_app(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val asked = ArrayList<String>()
        val files = mapOf("../js/main.js" to "import v from './lib/value.js'; import w from 'https://example.org/w.js'; console.log(v + w);",
            "js/lib/value.js" to "export default 'value';", "https://example.org/w.js" to "export default ' of the web';")
        val scripts = runner(
            svg("""<svg width="10" height="10"><script type="module" href="../js/main.js"/></svg>"""), console = console,
            loadScript = { asked += it; files[it]?.encodeToByteArray() },
        )
        scripts.chapterOpened(0)
        assertEquals(emptyList(), scripts.failures.map { it.message })
        assertEquals(listOf("value of the web"), console)
        assertEquals(files.keys, asked.toSet())
    }

    @Test
    fun a_script_that_never_returns_stops_at_the_budget(): TestResult = scriptTest {
        val document = svg("""<svg width="100" height="100"><rect id="r" width="10" height="10" fill="red" onclick="while (true) {}"/><rect y="50" width="10" height="10" onclick="document.getElementById('r').setAttribute('fill', 'lime')"/></svg>""")
        val scripts = runner(document, EpubScriptPolicy(budgetMillis = 200))
        scripts.chapterOpened(0)
        scripts.tap(document.pages.single(), 5.0, 5.0)
        assertEquals(1, scripts.failures.size)
        scripts.tap(document.pages.single(), 5.0, 55.0)
        assertEquals("0f0", colours(document.pages.single()).first())
    }

    @Test
    fun a_closed_runner_leaves_the_page_as_it_is(): TestResult = scriptTest {
        val document = svg(CLICK)
        val scripts = runner(document)
        scripts.chapterOpened(0)
        scripts.tap(document.pages.single(), 50.0, 50.0)
        scripts.close()
        assertFalse(scripts.tap(document.pages.single(), 50.0, 50.0))
        assertEquals(listOf("0f0", "00f"), colours(document.pages.single()))
    }

    @Test
    fun a_script_that_removes_the_svg_leaves_an_empty_page(): TestResult = scriptTest {
        val document = svg("""<svg width="100" height="80"><rect width="10" height="10"/><script>document.documentElement.remove();</script></svg>""")
        val scripts = runner(document)
        scripts.chapterOpened(0)
        assertEquals(0, fills(document.pages.single()).size)
        assertEquals(100.0 to 80.0, document.pages.single().let { it.displayWidth to it.displayHeight })
        assertFalse(scripts.tap(document.pages.single(), 5.0, 5.0))
        scripts.assertClean()
    }

    private companion object {
        const val CLICK = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100"><rect id="shape" x="20" y="20" width="60" height="60" fill="red" onclick="this.setAttribute('fill', 'lime')"/><rect x="120" y="10" width="10" height="10" fill="blue"/></svg>"""

        const val CHART = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="120"><g id="bars"/><script><![CDATA[
            var data = [['four', 4], ['eight', 8], ['six', 6]], bars = document.getElementById('bars'), ns = bars.namespaceURI;
            data.forEach(function (d, i) {
              var bar = document.createElementNS(ns, 'rect'), label = document.createElementNS(ns, 'text');
              bar.x.baseVal.value = 10 + i * 30; bar.y.baseVal.value = 100 - d[1] * 10;
              bar.setAttribute('width', 20); bar.setAttribute('height', d[1] * 10);
              label.setAttribute('x', 10 + i * 30); label.setAttribute('y', 112); label.setAttribute('font-size', 8); label.textContent = d[0];
              bars.appendChild(bar); bars.appendChild(label);
            });]]></script></svg>"""

        const val TIMER = """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="20"><rect id="mover" width="10" height="10"/><script>
            var x = 0; setInterval(function () { document.getElementById('mover').setAttribute('transform', 'translate(' + (x += 10) + ' 0)'); }, 100);</script></svg>"""

        const val LABEL = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="60"><text id="label" y="30" font-size="20">A label</text><script>
            var label = document.getElementById('label'), box = label.getBBox();
            label.setAttribute('x', 100 - box.width / 2 - box.x);
            box = label.getBBox(); console.log('centred ' + Math.round(box.x + box.width / 2));</script></svg>"""
    }
}
