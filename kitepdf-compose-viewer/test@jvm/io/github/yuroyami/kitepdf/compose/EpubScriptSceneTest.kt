package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yuroyami.kitepdf.compose.EdtImageComposeScene as ImageComposeScene
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import io.github.yuroyami.kitepdf.core.KiteLocation
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubPage
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.javascript.EpubScriptRunner
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A book's scripts in `KiteDocView` (#41): a tap on a scripted fixed-layout page runs its
 * button's script and the screen shows the change, a script that shows a hidden section gives
 * the view more pages, a link that a script prevents is not followed, and a timer runs by itself.
 */
@OptIn(ExperimentalComposeUiApi::class)
class EpubScriptSceneTest {

    private val runners = ArrayList<EpubScriptRunner>()

    @AfterTest
    fun closeRunners() {
        runners.forEach { it.close() }
    }

    private fun runner(book: EpubDocument) = EpubScriptRunner(book).also { runners += it }

    /**
     * A fixed-layout page of 300 by 200 CSS pixels: a red band 60 pixels tall across the top, and
     * a button at (10, 100), 120 by 40, whose click runs `paint()` from `page.js`, which turns the
     * band blue. [script] runs at the end of the body.
     */
    private fun buttonBook(script: String = ""): EpubDocument {
        val page = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head>
            <meta name="viewport" content="width=300, height=200"/><script type="text/javascript" src="page.js"></script>
            <style type="text/css">body { margin: 0; } h1 { margin: 0; height: 60px; background: rgb(255, 0, 0); color: rgb(255, 0, 0); }
            #go { display: block; position: absolute; left: 10px; top: 100px; width: 120px; height: 40px; margin: 0; }</style></head>
            <body><h1 id="band">Band</h1><button id="go" type="button" onclick="paint()">Go</button>${if (script.isEmpty()) "" else "<script>$script</script>"}</body></html>"""
        return book(
            fixed = true,
            items = listOf("page.xhtml" to "application/xhtml+xml", "page.js" to "text/javascript"),
            files = mapOf(
                "page.xhtml" to page,
                "page.js" to "function paint() { document.getElementById('band').style.background = 'rgb(0, 0, 255)'; }",
            ),
        )
    }

    private fun book(fixed: Boolean, items: List<Pair<String, String>>, files: Map<String, String>, settings: EpubSettings = EpubSettings()): EpubDocument {
        val container = """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val layout = if (fixed) """<meta property="rendition:layout">pre-paginated</meta>""" else ""
        val manifest = items.mapIndexed { i, (href, type) ->
            val scripted = if (type == "application/xhtml+xml") """ properties="scripted"""" else ""
            """<item id="i$i" href="$href" media-type="$type"$scripted/>"""
        }.joinToString("")
        val spine = items.mapIndexedNotNull { i, (_, type) -> if (type == "application/xhtml+xml") """<itemref idref="i$i"/>""" else null }.joinToString("")
        val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">scripted</dc:identifier>$layout</metadata>
            <manifest>$manifest</manifest><spine>$spine</spine></package>"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setMethod(ZipOutputStream.STORED)
            val entries = listOf("mimetype" to "application/epub+zip", "META-INF/container.xml" to container, "OEBPS/content.opf" to opf) +
                files.map { (name, text) -> "OEBPS/$name" to text }
            for ((name, text) in entries) {
                val data = text.encodeToByteArray()
                zip.putNextEntry(
                    ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        compressedSize = data.size.toLong()
                        crc = CRC32().apply { update(data) }.value
                    },
                )
                zip.write(data)
                zip.closeEntry()
            }
        }
        return EpubDocument.open(out.toByteArray(), settings)
    }

    private fun tap(scene: ImageComposeScene, at: Offset) {
        scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch)
        scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Touch)
    }

    private fun isRed(pixels: PixelMap, at: Offset): Boolean = pixels[at.x.toInt(), at.y.toInt()].let { it.red > 0.8f && it.green < 0.2f && it.blue < 0.2f }
    private fun isBlue(pixels: PixelMap, at: Offset): Boolean = pixels[at.x.toInt(), at.y.toInt()].let { it.blue > 0.8f && it.red < 0.2f && it.green < 0.2f }

    /** Every name and text that the semantics tree of [scene] gives. */
    private fun spoken(scene: ImageComposeScene): List<String> = onTestUiThread {
        val out = ArrayList<String>()
        fun walk(node: androidx.compose.ui.semantics.SemanticsNode) {
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.let(out::addAll)
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.forEach { out += it.text }
            node.children.forEach(::walk)
        }
        scene.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) }
        return@onTestUiThread out
    }

    /** A script's change to the chapter on screen reaches the accessibility nodes, as it reaches the pixels (#673). */
    @Test
    fun the_accessibility_nodes_follow_a_scripts_change() = forBothEffectOrders { queued ->
        val page = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head>
            <meta name="viewport" content="width=300, height=200"/></head>
            <body><p><a id="link" href="c2.xhtml">Old link</a></p>
            <script>setTimeout(function () { var a = document.getElementById('link'); a.textContent = 'New link'; a.setAttribute('href', 'c3.xhtml'); }, 300);</script></body></html>"""
        val doc = book(fixed = true, items = listOf("page.xhtml" to "application/xhtml+xml"), files = mapOf("page.xhtml" to page))
        val scripts = runner(doc)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { spoken(scene).any { "Old link" in it } || spoken(scene).any { "New link" in it } }
            driver.pumpUntilState { spoken(scene).any { "New link" in it } }
            driver.pumpFrames(5)
            assertTrue(spoken(scene).none { "Old link" in it }, "the nodes keep the old link: ${spoken(scene)}")
        }
    }

    @Test
    fun a_tap_on_a_scripted_fixed_layout_page_runs_its_script_on_screen() = forBothEffectOrders { queued ->
        val doc = buttonBook()
        val scripts = runner(doc)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            // The band is the top 45 of the page's 150 points, the button 7.5 to 97.5 across and 75 to 105 down.
            val band = assertNotNull(state.displayRectToViewport(0, KiteRectangle(0.0, 0.0, 225.0, 45.0))).center
            val button = assertNotNull(state.displayRectToViewport(0, KiteRectangle(7.5, 75.0, 97.5, 105.0))).center
            driver.pumpUntil { isRed(it, band) }

            tap(scene, button)

            driver.pumpUntil { isBlue(it, band) }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
    }

    /** A fixed-layout page of 300 by 200 CSS pixels with [body], whose elements stand where their styles say. */
    private fun controlBook(body: String): EpubDocument = book(
        fixed = true,
        items = listOf("page.xhtml" to "application/xhtml+xml"),
        files = mapOf(
            "page.xhtml" to """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head><meta name="viewport" content="width=300, height=200"/>
                <style type="text/css">body { margin: 0 } #a, #b, #go, #s { position: absolute; left: 10px; top: 20px; width: 120px; height: 24px } #b { top: 60px } #go { top: 100px }
                #out { position: absolute; left: 10px; top: 150px }</style></head><body>$body</body></html>""",
        ),
    )

    /** The middle of the element of [controlBook] that starts [top] pixels down. */
    private fun middle(state: KiteDocViewState, top: Double): Offset =
        assertNotNull(state.displayRectToViewport(0, KiteRectangle(7.5, top * 0.75, 97.5, (top + 24) * 0.75))).center

    /** Whether the scene has an input for text that has the focus. */
    private fun typing(scene: ImageComposeScene): Boolean = onTestUiThread {
        fun walk(node: androidx.compose.ui.semantics.SemanticsNode): Boolean =
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Focused) == true &&
                node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText) != null || node.children.any { walk(it) }
        return@onTestUiThread scene.semanticsOwners.any { walk(it.unmergedRootSemanticsNode) }
    }

    /** Where the option [label] of the open list is, or null while no list shows it. */
    private fun optionPlace(scene: ImageComposeScene, label: String): Offset? = onTestUiThread {
        fun walk(node: androidx.compose.ui.semantics.SemanticsNode): Offset? =
            // The page says the text of the select too, which is not an option of the list.
            if (node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role).let { it == androidx.compose.ui.semantics.Role.RadioButton || it == androidx.compose.ui.semantics.Role.Checkbox } &&
                node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == label } == true
            ) node.boundsInRoot.center
            else node.children.firstNotNullOfOrNull { walk(it) }
        return@onTestUiThread scene.semanticsOwners.firstNotNullOfOrNull { walk(it.unmergedRootSemanticsNode) }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun type(scene: ImageComposeScene, text: String) {
        for (char in text) {
            val awt = java.awt.event.KeyEvent(
                javax.swing.JLabel(), java.awt.event.KeyEvent.KEY_TYPED, 0L, 0, java.awt.event.KeyEvent.VK_UNDEFINED, char,
            )
            scene.sendKeyEvent(
                androidx.compose.ui.input.key.KeyEvent(
                    androidx.compose.ui.input.key.Key.Unknown, androidx.compose.ui.input.key.KeyEventType.Unknown, codePoint = char.code, nativeEvent = awt,
                ),
            )
        }
    }

    /** The reader types an answer into a field, taps the button, and the page shows what the script says of it (#1280). */
    @Test
    fun the_reader_types_into_a_field_of_a_book() = forBothEffectOrders { queued ->
        val doc = controlBook(
            """<input id="a" aria-label="Answer"/><button id="go" type="button" onclick="check()">Check</button><p id="out">nothing</p>
            <script>var changes = 0; document.getElementById('a').onchange = function () { changes++; };
            function check() { document.getElementById('out').textContent = 'said ' + document.getElementById('a').value + changes; }</script>""",
        )
        val scripts = runner(doc)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            driver.pumpFrames(5)
            tap(scene, middle(state, 20.0))
            driver.pumpUntilState { typing(scene) }
            assertTrue(spoken(scene).any { it == "Answer" }, "the input has the name of the field: ${spoken(scene)}")
            driver.pumpFrames(2)
            type(scene, "four")
            // The tap comes at once, and the scripts still get every key before it.
            tap(scene, middle(state, 100.0))
            driver.pumpUntilState { "said four1" in doc.page(KiteLocation(0, 0)).textContent().plainText }
            driver.pumpUntilState { !typing(scene) }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
    }

    /** The reader picks an option of a select, and the script gets one change event (#1280). */
    @Test
    fun the_reader_picks_an_option_of_a_book() = forBothEffectOrders { queued ->
        val doc = controlBook(
            """<select id="s"><option>red</option><option>green</option><option>blue</option></select><p id="out">nothing</p>
            <script>var changes = 0; document.getElementById('s').onchange = function () { changes++; document.getElementById('out').textContent = 'got ' + this.value + changes; };</script>""",
        )
        val scripts = runner(doc)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            driver.pumpFrames(5)
            tap(scene, middle(state, 20.0))
            driver.pumpUntilState { optionPlace(scene, "blue") != null }
            driver.pumpFrames(2)
            tap(scene, optionPlace(scene, "blue")!!)
            driver.pumpUntilState { "got blue1" in doc.page(KiteLocation(0, 0)).textContent().plainText }
            driver.pumpUntilState { optionPlace(scene, "blue") == null }
            driver.pumpFrames(10)
            assertTrue("got blue1" in doc.page(KiteLocation(0, 0)).textContent().plainText)
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
    }

    /** A page of [body] in a view, whose scripts log to the list that [then] gets. The document can change with [then]'s setter. */
    private fun controls(
        body: String,
        then: (ImageComposeScene, SceneTestDriver, () -> KiteDocViewState, () -> List<String>, (EpubDocument?, Boolean) -> Unit) -> Unit,
    ) = forBothEffectOrders { queued ->
        val log = ArrayList<String>()
        val book = controlBook(body)
        val scripts = EpubScriptRunner(book, onConsole = { _, message -> synchronized(log) { log += message } }).also { runners += it }
        var doc by mutableStateOf(book)
        var scripted by mutableStateOf(true)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false), epubScripts = scripts.takeIf { scripted })
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            driver.pumpFrames(5)
            then(scene, driver, { state }, { synchronized(log) { log.toList() } }) { next, on -> driver.runOnUi { if (next != null) doc = next; scripted = on } }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
    }

    private val changes = "<script>document.addEventListener('change', function (e) { console.log('change ' + e.target.value); }, true);</script>"

    /** The scripts get the last keys and the change of a field that leaves the screen at once, as at a new font size (#1280). */
    @Test
    fun a_field_that_leaves_gives_its_last_keys() {
        controls("<input id=\"a\"/>$changes") { scene, driver, state, log, show ->
            tap(scene, middle(state(), 20.0))
            driver.pumpUntilState { typing(scene) }
            driver.pumpFrames(2)
            type(scene, "four")
            show((state().document as EpubDocument).withSettings(EpubSettings(fontSize = 20.0)), true)
            driver.pumpUntilState { log().isNotEmpty() }
            assertEquals(listOf("change four"), log())
        }
    }

    /** A script that moves the focus as the reader types, as the boxes of a code do, opens the next field (#1280). */
    @Test
    fun the_focus_that_a_script_moves_keeps_the_keyboard() {
        val script = "<script>var a = document.getElementById('a'), b = document.getElementById('b'); a.oninput = function () { b.focus(); }; b.oninput = function () { console.log(a.value + b.value); };</script>"
        controls("<input id=\"a\" maxlength=\"1\"/><input id=\"b\" aria-label=\"Second\" maxlength=\"1\"/>$script") { scene, driver, state, log, _ ->
            tap(scene, middle(state(), 20.0))
            driver.pumpUntilState { typing(scene) }
            driver.pumpFrames(2)
            type(scene, "x")
            driver.pumpUntilState { typing(scene) && "Second" in spoken(scene) }
            driver.pumpFrames(2)
            type(scene, "y")
            driver.pumpUntilState { log().isNotEmpty() }
            assertEquals(listOf("xy"), log())
        }
    }

    /** The keys that the reader types while a script moves the focus go to the field that has it, as the boxes of a code need (#1422). */
    @Test
    fun quick_keys_follow_the_focus_that_a_script_moves() {
        val script = "<script>var boxes = Array.from(document.querySelectorAll('input')); boxes.forEach(function (b, i) { b.oninput = function () { if (i < 2) boxes[i + 1].focus(); console.log(boxes.map(function (x) { return x.value; }).join('-')); }; });</script>"
        for (limit in listOf(" maxlength=\"1\"", "")) controls("<input id=\"a\"$limit/><input id=\"b\"$limit/><input id=\"go\"$limit/>$script") { scene, driver, state, log, _ ->
            tap(scene, middle(state(), 20.0))
            driver.pumpUntilState { typing(scene) }
            driver.pumpFrames(2)
            type(scene, "xyz")
            driver.pumpUntilState { log().size == 3 }
            assertEquals(listOf("x--", "x-y-", "x-y-z"), log())
        }
    }

    /** A tap that no script gets, and a book that loses its scripts, close the open field (#1280). */
    @Test
    fun a_field_closes_without_a_script_to_take_its_keys() {
        for (byTap in listOf(true, false)) controls("<input id=\"a\"/>$changes") { scene, driver, state, log, show ->
            tap(scene, middle(state(), 20.0))
            driver.pumpUntilState { typing(scene) }
            driver.pumpFrames(2)
            type(scene, "k")
            if (byTap) tap(scene, Offset(150f, 395f)) else show(null, false)
            driver.pumpUntilState { !typing(scene) && state().bookControl == null && log().isNotEmpty() }
            assertEquals(listOf("change k"), log())
        }
    }

    /** Two quick choices in a list of many both count (#1280). */
    @Test
    fun quick_choices_in_a_list_of_many_all_count() {
        val list = "<select id=\"s\" multiple=\"\"><option>red</option><option>green</option><option>blue</option></select>"
        val script = "<script>document.getElementById('s').onchange = function () { console.log(Array.from(this.selectedOptions).map(function (o) { return o.text; }).join()); };</script>"
        controls(list + script) { scene, driver, state, log, _ ->
            tap(scene, middle(state(), 20.0))
            driver.pumpUntilState { optionPlace(scene, "green") != null }
            driver.pumpFrames(2)
            val green = optionPlace(scene, "green")!!
            val blue = optionPlace(scene, "blue")!!
            tap(scene, green)
            tap(scene, blue)
            driver.pumpUntilState { log().lastOrNull() == "green,blue" }
            driver.pumpFrames(5)
            tap(scene, green)
            driver.pumpUntilState { log().lastOrNull() == "blue" }
        }
    }

    @Test
    fun a_script_that_shows_a_hidden_section_gives_the_view_more_pages() = forBothEffectOrders { queued ->
        val extra = (0 until 40).joinToString("") { "<p>Extra paragraph $it, which the button shows.</p>" }
        val doc = book(
            fixed = false,
            items = listOf("chapter.xhtml" to "application/xhtml+xml"),
            files = mapOf(
                "chapter.xhtml" to """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body>
                    <p>Intro.</p><p><button id="more" type="button">More</button></p><div id="extra" hidden="hidden">$extra</div>
                    <script>document.getElementById('more').onclick = function () { document.getElementById('extra').hidden = false; };</script>
                    </body></html>""",
            ),
            settings = EpubSettings(pageWidth = 300.0, pageHeight = 400.0, margin = 20.0),
        )
        val scripts = runner(doc)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() && state.isComplete }
            assertEquals(1, state.itemCount, "the hidden section takes no room")
            val page = doc.page(KiteLocation(0, 0))
            val line = page.textContent().blocks.flatMap { it.lines }.first { "More" in it.text }
            val more = assertNotNull(state.displayRectToViewport(0, line.bounds)).center

            tap(scene, more)

            driver.pumpUntilState { state.itemCount > 1 }
            assertEquals(doc.pageCountIn(0), state.itemCount, "the view shows every page the chapter has now")
        }
    }

    @Test
    fun a_link_that_a_script_prevents_is_not_followed_and_a_plain_one_is() {
        val doc = book(
            fixed = false,
            items = listOf("chapter.xhtml" to "application/xhtml+xml", "next.xhtml" to "application/xhtml+xml"),
            files = mapOf(
                "chapter.xhtml" to """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body>
                    <p><a href="next.xhtml" onclick="return false;">Stay here</a></p><p><a href="next.xhtml">Go on</a></p>
                    <script>var ready = true;</script></body></html>""",
                "next.xhtml" to """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body><p>Next.</p></body></html>""",
            ),
            settings = EpubSettings(pageWidth = 300.0, pageHeight = 400.0, margin = 20.0),
        )
        val scripts = runner(doc)
        val offered = ArrayList<String>()
        lateinit var state: KiteDocViewState
        ImageComposeScene(width = 300, height = 400, density = Density(1f)) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(
                state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false),
                onLinkTap = { offered += (it as KiteLinkAction.Epub).href; true },
                epubScripts = scripts,
            )
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            val page = doc.page(KiteLocation(0, 0)) as EpubPage
            fun centreOf(text: String) = assertNotNull(
                state.displayRectToViewport(0, page.textContent().blocks.flatMap { it.lines }.first { text in it.text }.bounds),
            ).center

            tap(scene, centreOf("Stay here"))
            driver.pumpFrames(20)
            assertEquals(emptyList(), offered, "the script took the tap")

            tap(scene, centreOf("Go on"))
            driver.pumpUntilState { offered.isNotEmpty() }
            assertEquals(listOf("OEBPS/next.xhtml"), offered)
        }
    }

    /** One fixed page of a script and a button, whose click runs [onTap]. */
    private fun navigatingBook(script: String, onTap: String): EpubDocument = book(
        fixed = true,
        items = listOf("page.xhtml" to "application/xhtml+xml"),
        files = mapOf(
            "page.xhtml" to """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head><meta name="viewport" content="width=300, height=200"/></head>
                <body><p id="go" style="position: absolute; left: 0; top: 0; width: 300px; height: 200px">Go</p>
                <script>document.getElementById('go').onclick = function () { $onTap };
                $script</script></body></html>""",
        ),
    )

    @Test
    fun an_address_that_a_script_opens_with_no_tap_says_so() {
        val doc = navigatingBook("setTimeout(function () { location.href = 'https://example.com/timer'; }, 0);", "location.href = 'https://example.com/tap'; location.href = 'https://example.com/second';")
        val scripts = runner(doc)
        val offered = ArrayList<Pair<String?, Boolean>>()
        lateinit var state: KiteDocViewState
        ImageComposeScene(width = 300, height = 200, density = Density(1f)) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(
                state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false),
                onLinkTap = { offered += it.uri to it.fromScript; true }, epubScripts = scripts,
            )
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntilState { offered.isNotEmpty() }
            assertEquals(listOf<Pair<String?, Boolean>>("https://example.com/timer" to true), offered.toList())
            tap(scene, Offset(150f, 100f))
            driver.pumpUntilState { offered.size == 3 }
            assertEquals(listOf<Pair<String?, Boolean>>("https://example.com/tap" to false, "https://example.com/second" to true), offered.drop(1))
        }
    }

    @Test
    fun the_viewer_asks_once_about_an_address_that_a_script_opens_with_no_tap() {
        val doc = navigatingBook("var n = 0; setInterval(function () { location.href = 'https://example.com/' + (++n); console.log(n); }, 5);", "")
        val rounds = java.util.concurrent.atomic.AtomicInteger()
        val scripts = EpubScriptRunner(doc, onConsole = { _, _ -> rounds.incrementAndGet() })
        lateinit var state: KiteDocViewState
        try {
            ImageComposeScene(width = 300, height = 200, density = Density(1f)) {
                state = rememberKiteDocViewState(doc)
                KiteDocView(
                    state = state, modifier = Modifier.fillMaxSize(), zoomSpec = KiteZoomSpec(doubleTapEnabled = false),
                    externalLinks = KiteExternalLinks(askFirst = false), epubScripts = scripts,
                )
            }.use { scene ->
                val driver = SceneTestDriver(scene)
                driver.pumpUntilState { state.pendingExternalLink != null }
                val asked = state.pendingExternalLink
                fun moreRounds() { val from = rounds.get(); driver.pumpUntilState { rounds.get() > from + 5 } }
                moreRounds()
                assertEquals(asked, state.pendingExternalLink, "a later request does not take the place of the first")
                state.pendingExternalLink = null
                moreRounds()
                assertEquals(null, state.pendingExternalLink, "the reader said no, and did not tap the page since")
                tap(scene, Offset(150f, 100f))
                driver.pumpUntilState { state.pendingExternalLink != null }
            }
        } finally {
            scripts.close()
        }
    }

    /** A first chapter, then a chapter of notes that styles and logs its target. */
    private fun notesBook(): EpubDocument = book(
        fixed = false,
        items = listOf("first.xhtml" to "application/xhtml+xml", "notes.xhtml" to "application/xhtml+xml"),
        files = mapOf(
            "first.xhtml" to """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body><p>First.</p></body></html>""",
            "notes.xhtml" to """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head>
                <style type="text/css">:target { background: rgb(255, 0, 0); }</style></head><body>
                <p id="n">Note n.</p><p id="m">Note m.</p>
                <script>window.onload = function () { console.log('load ' + location.hash + ' ' + document.querySelector(':target').id); };
                window.onhashchange = function () { console.log('hashchange ' + location.hash + ' ' + document.querySelector(':target').id); };</script>
                </body></html>""",
        ),
        settings = EpubSettings(pageWidth = 300.0, pageHeight = 400.0, margin = 20.0),
    )

    @Test
    fun the_view_gives_a_chapter_and_its_scripts_the_fragment_the_reader_goes_to() = forBothEffectOrders { queued ->
        val doc = notesBook()
        val log = ArrayList<String>()
        val scripts = EpubScriptRunner(doc, onConsole = { _, message -> synchronized(log) { log += message } }).also { runners += it }
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            driver.runOnUi { state.scrollTo(assertNotNull(doc.bookmarkOf("OEBPS/notes.xhtml#n"))) }
            driver.pumpUntilState { synchronized(log) { "load #n n" in log } }
            assertEquals("n", doc.fragmentOf(1))

            driver.runOnUi { state.scrollTo(assertNotNull(doc.bookmarkOf("OEBPS/notes.xhtml#m"))) }
            driver.pumpUntilState { synchronized(log) { "hashchange #m m" in log } }
            assertEquals(emptyList(), scripts.failures.map { it.message })
        }
    }

    @Test
    fun a_view_without_scripts_gives_the_book_the_fragment_the_reader_goes_to() = forBothEffectOrders { queued ->
        val doc = notesBook()
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize())
        }
        scene.use {
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            driver.runOnUi { state.scrollTo(assertNotNull(doc.bookmarkOf("OEBPS/notes.xhtml#m"))) }
            driver.pumpUntilState { doc.fragmentOf(1) == "m" }
        }
    }

    @Test
    fun a_timer_that_a_script_set_runs_and_shows() {
        val doc = buttonBook(script = "setTimeout(paint, 200);")
        val scripts = runner(doc)
        lateinit var state: KiteDocViewState
        ImageComposeScene(width = 300, height = 400, density = Density(1f)) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), epubScripts = scripts)
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
            val band = assertNotNull(state.displayRectToViewport(0, KiteRectangle(0.0, 0.0, 225.0, 45.0))).center
            driver.pumpUntil { isBlue(it, band) }
            assertTrue(!scripts.hasTimers, "nothing waits once the timer ran")
        }
    }

    /** A reflowed chapter of [body] on pages of 240 by 400 points. */
    private fun flowBook(body: String): EpubDocument = book(
        fixed = false, items = listOf("page.xhtml" to "application/xhtml+xml"),
        files = mapOf("page.xhtml" to "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title></head><body>$body</body></html>"),
        settings = EpubSettings(pageWidth = 240.0, pageHeight = 400.0, fontSize = 14.0, margin = 16.0),
    )

    /** The scripts go on over a document of another page size, measure it and get `resize` (#1271). */
    @Test
    fun the_scripts_follow_the_state_to_a_new_layout() = forBothEffectOrders { queued ->
        val doc = flowBook("<p id=\"out\">start</p><script>var n = 0; addEventListener('resize', function () { n++; document.getElementById('out').textContent = 'resized ' + n + ' to ' + Math.round(innerWidth); });</script>")
        val scripts = runner(doc)
        var shown by mutableStateOf(doc)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(300, 400, queued) {
            state = rememberKiteDocViewState(shown)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), epubScripts = scripts)
        }
        scene.use {
            driver.pumpUntilState { spoken(scene).any { "start" in it } && !scripts.hasTimers }
            // The chapter's scripts have run once their engine answers a call after them.
            kotlinx.coroutines.runBlocking { scripts.chapterOpened(0) }
            onTestUiThread { shown = doc.withPageSize(300.0, 400.0) }
            driver.pumpUntilState { spoken(scene).any { "resized 1 to" in it } }
            assertTrue(spoken(scene).any { "resized 1 to ${Math.round((300.0 - 32.0) / 0.75)}" in it }, "${spoken(scene)}")
        }
    }

    /** A highlight on a range follows its words when a script moves them, and finds words that a script adds (#1309). */
    @Test
    fun a_highlighted_range_follows_the_changes_of_a_script() = forBothEffectOrders { queued ->
        fun rangeOf(doc: EpubDocument, words: String): io.github.yuroyami.kitepdf.core.KiteTextRange {
            val location = KiteLocation(0, 0)
            val at = doc.page(location).textContent().blocks.flatMap { it.lines }.joinToString("") { it.text }.indexOf(words)
            assertTrue(at >= 0, "$words is on the page")
            return assertNotNull(doc.textRangeOf(location, at, at + words.length - 1))
        }
        val moving = "<p id=\"a\">First words.</p><p>The marked sentence stays here.</p><p id=\"b\"></p>"
        val script = "<script>function go() { document.getElementById('a').textContent = 'Many more words that push the marked sentence down the page. '.repeat(6); document.getElementById('b').textContent = 'Words that came late.'; }</script>"
        val button = "<p onclick=\"go()\">Press</p>"
        val doc = flowBook(moving + button + script)
        val marked = rangeOf(doc, "The marked")
        // The range of the words that come late, from a book that has them from the start.
        val late = flowBook(moving.replace("<p id=\"b\"></p>", "<p id=\"b\">Words that came late.</p>") + button + script)
            .let { rangeOf(it, "came late") }
        val scripts = runner(doc)
        lateinit var state: KiteDocViewState
        val (scene, driver) = drivenScene(240, 400, queued) {
            state = rememberKiteDocViewState(doc)
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), epubScripts = scripts)
        }
        scene.use {
            onTestUiThread { state.highlights = listOf(KiteHighlight(marked, id = "moved"), KiteHighlight(late, id = "late")) }
            fun marks(id: String) = onTestUiThread { state.highlightsByPage.values.flatten().filter { it.id == id }.map { it.hit.location to it.hit.quads } }
            driver.pumpUntilState { marks("moved").isNotEmpty() }
            val before = marks("moved")
            assertTrue(marks("late").isEmpty())
            val page = doc.page(KiteLocation(0, 0))
            val press = page.textContent().search("Press").first().quads.first()
            kotlinx.coroutines.runBlocking { scripts.tap(page, (press.left + press.right) / 2, (press.bottom + press.top) / 2) }
            driver.pumpUntilState { marks("late").isNotEmpty() && marks("moved") != before }
            assertEquals(assertNotNull(doc.locate(marked)).hits.map { it.location to it.quads }, marks("moved"))
            assertEquals(assertNotNull(doc.locate(late)).hits.map { it.location to it.quads }, marks("late"))
        }
    }

    /**
     * The pages of every chapter stay in the view while the scripts of later chapters take the memory
     * of those the reader left, and the chapter on screen keeps what its scripts made.
     */
    @Test
    fun chapters_that_make_room_keep_their_pages_in_the_view() {
        val words = (0 until 60).joinToString("") { "<p>Paragraph $it of the chapter, with some words in it.</p>" }
        fun chapter(i: Int) = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body><h1 id="h">Own $i</h1>$words
            <script>document.getElementById('h').textContent = 'Made $i'; document.body.setAttribute('title', new Array(200001).join('x'));</script></body></html>"""
        for (layout in listOf(KiteDocLayout.Default, KiteDocLayout.Paged())) {
            val doc = book(
                fixed = false,
                items = (0 until 5).map { "c$it.xhtml" to "application/xhtml+xml" },
                files = (0 until 5).associate { "c$it.xhtml" to chapter(it) },
                settings = EpubSettings(pageWidth = 300.0, pageHeight = 400.0, margin = 20.0),
            )
            val scripts = EpubScriptRunner(doc, io.github.yuroyami.kitepdf.javascript.EpubScriptPolicy(documentMemoryLimitBytes = 1_500_000)).also { runners += it }
            lateinit var state: KiteDocViewState
            val (scene, driver) = drivenScene(300, 400, true) {
                state = rememberKiteDocViewState(doc)
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = layout, epubScripts = scripts)
            }
            scene.use {
                fun heading(chapter: Int) = doc.page(KiteLocation(chapter, 0)).textContent().plainText
                driver.pumpUntilState { state.isComplete && "Made 0" in heading(0) }
                driver.pumpFrames(5)
                val count = state.itemCount
                assertTrue(count > 15, "$layout: $count pages")
                val seen = ArrayList<Int>()
                for (chapter in listOf(1, 2, 3, 4, 3, 2, 1, 0)) {
                    driver.runOnUi { state.scrollTo(KiteLocation(chapter, 0)) }
                    driver.pumpUntilState { seen += state.itemCount; state.currentLocation.chapter == chapter && "Made $chapter" in heading(chapter) }
                    repeat(5) { driver.pumpFrames(1); seen += state.itemCount }
                    assertTrue("Made $chapter" in heading(chapter), "$layout: chapter $chapter on screen")
                }
                assertEquals(setOf(count), seen.toSet(), "$layout: the number of pages")
                assertEquals(emptyList(), scripts.failures.map { it.message })
            }
        }
    }
}
