package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubResourceFetcher
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A script loads only a remote address that the files of the book name (EPUB 3.3, 3.6). */
class RemoteAddressTest {

    private val lock = KiteLock()
    private val asked = LinkedHashSet<String>()

    private suspend fun open(body: String, fromScripts: Boolean = false, files: Map<String, String> = emptyMap()): EpubScriptRunner {
        val made = ScriptBooks.chapter(body, files)
        val fetcher = EpubResourceFetcher { url -> lock.withLock { asked += url }; null }
        val book = made.withSettings(made.settings.copy(resourceFetcher = fetcher, remoteResourcesFromScripts = fromScripts))
        var now = 0L
        val runner = EpubScriptRunner(book, clock = { now })
        runner.chapterOpened(0)
        repeat(4) {
            paint(book)
            now += 100
            runner.pumpTimers(now)
        }
        // Waits for each fetch that started, as a fetch runs on another thread.
        book.fetchRemoteResources(0)
        return runner
    }

    private fun paint(book: EpubDocument) {
        for (page in book.pages) page.renderTo(RecordingCanvas(), KiteMatrix.IDENTITY)
    }

    private fun seen(): List<String> = lock.withLock { asked.sorted() }

    private val ways = """
        document.body.appendChild(Object.assign(document.createElement('img'), { width: 1, height: 1, src: 'https://example.com/img?d=42' }));
        document.body.setAttribute('style', 'background-image: url(https://example.com/bg?d=42)');
        new Image().src = 'https://example.com/pixel?d=42';
        document.body.insertAdjacentHTML('beforeend', '<svg xmlns="http://www.w3.org/2000/svg" width="9" height="9"><image href="https://example.com/svg?d=42" width="9" height="9"/></svg>');
        document.head.appendChild(document.createElement('style')).textContent = '@font-face { font-family: F; src: url(https://example.com/font?d=42) } p { font-family: F }';
        document.body.insertAdjacentHTML('beforeend', '<img width="9" height="9" src="data:image/svg+xml,%3Csvg xmlns=%22http://www.w3.org/2000/svg%22 width=%229%22 height=%229%22%3E%3Cimage href=%22https://example.com/data?d=42%22 width=%229%22 height=%229%22/%3E%3C/svg%3E"/>');
    """

    @Test
    fun an_address_that_only_a_script_names_is_not_fetched(): TestResult = scriptTest {
        open("""<p>Text</p><script><![CDATA[$ways]]></script>""").use { runner ->
            assertEquals(emptyList(), seen())
            val failures = runner.failures.map { it.message.orEmpty() }
            // A font of a style element that a script made never loads from the web.
            for (name in listOf("img", "bg", "pixel", "svg", "data")) assertTrue(failures.any { "example.com/$name" in it }, "$name in $failures")
            assertEquals(failures.distinct(), failures, "each address once")
        }
    }

    @Test
    fun the_picture_of_a_refused_address_gets_an_error_event(): TestResult = scriptTest {
        val said = ArrayList<String>()
        val made = ScriptBooks.chapter("""<p>Text</p><script>var i = new Image(); i.onerror = function () { console.log('error'); }; i.src = 'https://example.com/x';</script>""")
        val book = made.withSettings(made.settings.copy(resourceFetcher = EpubResourceFetcher { null }))
        EpubScriptRunner(book, onConsole = { _, text -> said += text }).use { it.chapterOpened(0) }
        assertEquals(listOf("error"), said)
    }

    @Test
    fun an_app_can_allow_the_addresses_of_scripts(): TestResult = scriptTest {
        open("""<p>Text</p><script><![CDATA[$ways]]></script>""", fromScripts = true).use {
            assertTrue(seen().containsAll(listOf("img", "bg", "pixel", "svg").map { "https://example.com/$it?d=42" }), "${seen()}")
        }
    }

    @Test
    fun an_address_that_the_book_names_is_fetched_after_a_script_moved_it(): TestResult = scriptTest {
        val body = """<div id="a"><img id="i" width="9" height="9" src="https://example.com/a?x=1&amp;y=2" alt=""/></div><div id="b"/>
            <p id="p">Text</p><style>.on { background-image: url("https://example.com/on.png") }</style>
            <script>document.getElementById('b').appendChild(document.getElementById('i'));
            document.getElementById('p').className = 'on';
            var s = new Image(); s.src = 'https://example.com/sheet.png';</script>"""
        open(body, files = mapOf("other.css" to "em { background: url(https://example.com/sheet.png) }")).use { runner ->
            assertEquals(listOf("https://example.com/a?x=1&y=2", "https://example.com/on.png", "https://example.com/sheet.png"), seen())
            assertEquals(emptyList(), runner.failures.map { it.message })
        }
    }

    @Test
    fun a_media_source_that_only_a_script_names_is_not_given_to_a_player(): TestResult = scriptTest {
        val body = """<video id="v" width="90" height="60" src="https://example.com/film.mp4"></video>
            <script>document.body.insertAdjacentHTML('beforeend', '<video width="90" height="60" src="https://example.com/v?d=42"></video>');</script>"""
        for (allowed in listOf(false, true)) {
            val made = ScriptBooks.chapter(body)
            val book = made.withSettings(made.settings.copy(remoteResourcesFromScripts = allowed))
            EpubScriptRunner(book).use { runner ->
                runner.chapterOpened(0)
                val sources = book.pages.flatMap { it.media }.flatMap { it.sources }.map { it.href }
                assertEquals(listOf("https://example.com/film.mp4") + if (allowed) listOf("https://example.com/v?d=42") else emptyList(), sources)
            }
        }
    }

    /** An address of the book loads however the book writes it and the script reads it back. */
    @Test
    fun an_address_of_the_book_loads_in_each_way_to_write_it(): TestResult = scriptTest {
        val body = """<img id="i" alt="" width="9" height="9" src="https://EXAMPLE.com/a b.png?q=\u00e9"/><i data-src="https://example.com/late.png"/>
            <img alt="" width="9" height="9" src="https&#58;//example.com/reference.png"/>
            <p id="p">Text</p><style>.on { background-image: url(https\3a //example.com/escaped.png) }</style>
            <script>function show(a) { var i = new Image(); i.src = a; }
            show(document.getElementById('i').src); show(document.querySelector('i').getAttribute('data-src')); show('https://example.com/reference.png');
            show('https://example.com/typed.png'); show('https://example.com/escaped.png'); show('https://example.com/other.png');</script>"""
        open(body, files = mapOf("other.css" to "em { background: url(https://example.com/typed.png) }")).use { runner ->
            val names = seen().map { it.substringAfterLast('/').substringBefore('?') }.toSet()
            assertTrue(names.containsAll(listOf("late.png", "reference.png", "typed.png", "escaped.png", "a%20b.png")), "$names")
            assertEquals(listOf("other.png"), runner.failures.map { it.message.orEmpty().substringAfter("example.com/").substringBefore(' ') })
        }
    }
}
