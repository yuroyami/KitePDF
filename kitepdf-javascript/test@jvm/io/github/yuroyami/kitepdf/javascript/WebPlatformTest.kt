package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.epub.EpubDocument
import java.io.File
import kotlin.time.TimeSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Interfaces that a book's scripts see, against their JavaScript tests in web-platform-tests, run
 * in a chapter as a browser runs them in a page: the `URL` and `URLSearchParams` of the URL
 * Standard (#520), the `DOMException` of Web IDL (#530), the `TextEncoder` and `TextDecoder` of
 * the Encoding Standard and the `atob` and `btoa` of HTML (#532), the `Blob`, `File`,
 * `FileReader` and blob URLs of the File API (#533), and of the DOM Standard the selector queries
 * (#549), the attributes (#545), the text nodes, traversal, mutation observers and ranges (#1262).
 *
 * Each test file runs in a book of its own, after `harness.js`, a small stand-in for
 * testharness.js whose `fetch` answers from the test data that the URL parser's own test reads
 * in kitepdf-epub, and after the scripts its META lines name. The chapter's timers run on a clock
 * that skips the waits, until the harness logs the count once the page has loaded and every test
 * has completed. A file named with a query runs as that variant of it, the query in
 * `location.search`. A page whose markup the tests query runs as the chapter itself, and one
 * whose tests query the document of a frame it makes runs as that document.
 *
 * A test that a known gap fails is listed in [gaps] with the issue that tracks it, and a probe
 * that is true while the gap is there, as is a file that a gap keeps from running at all. While
 * the gap is there, the test has to fail; once it is not, the test has to pass, so the list stays
 * true.
 */
class WebPlatformTest {

    private val runners = ArrayList<EpubScriptRunner>()

    @AfterTest
    fun closeRunners() {
        runners.forEach { it.close() }
    }

    /**
     * A known gap: [probe] is a script expression that is true while it is there, and [tests] are
     * the names of the tests it fails and the paths of the files it keeps from running, as are the
     * names that [names] finds a match in.
     */
    private class Gap(val issue: String, val probe: String, val tests: Set<String> = emptySet(), val names: Regex? = null) {
        fun covers(test: String): Boolean = test in tests || names?.containsMatchIn(test) == true
    }

    private val gaps = listOf(
        // The HTML parser drops `<?data?>`, which HTML has parsed as a processing instruction since 2025.
        Gap(
            "HTML parser", "(function () { var d = document.implementation.createHTMLDocument('').body; d.innerHTML = '<?a b?>'; return d.childNodes.length === 0; })()",
            setOf("characterData ProcessingInstruction: data mutations"),
        ),
        // A frame has a window that runs scripts only when its document has scripts.
        Gap("frames", "true", setOf("new Text() should get the correct ownerDocument across globals")),
    )

    /** The URL tests that read their cases from the parser's own test data. */
    private val dataDriven = listOf("url-constructor.any.js", "url-origin.any.js", "url-setters.any.js", "urlsearchparams-foreach.any.js")
        .map { "url/$it" }

    private val urlFiles = listOf(
        "url-searchparams.any.js", "url-statics-canparse.any.js", "url-statics-parse.any.js", "url-tojson.any.js",
        "urlsearchparams-append.any.js", "urlsearchparams-constructor.any.js", "urlsearchparams-delete.any.js",
        "urlsearchparams-get.any.js", "urlsearchparams-getall.any.js", "urlsearchparams-has.any.js",
        "urlsearchparams-set.any.js", "urlsearchparams-size.any.js", "urlsearchparams-sort.any.js",
        "urlsearchparams-stringifier.any.js",
    ).map { "url/$it" }

    private val domExceptionFiles = listOf(
        "DOMException-constants.any.js", "DOMException-constructor-and-prototype.any.js",
        "DOMException-constructor-behavior.any.js", "DOMException-custom-bindings.any.js",
    ).map { "webidl/$it" }

    private val encodingFiles = listOf(
        "api-basics.any.js", "api-invalid-label.any.js", "api-replacement-encodings.any.js", "api-surrogates-utf8.any.js",
        "encodeInto.any.js", "iso-2022-jp-decoder.any.js", "single-byte-decoder.any.js?TextDecoder", "textdecoder-arguments.any.js",
        "textdecoder-byte-order-marks.any.js", "textdecoder-copy.any.js", "textdecoder-eof.any.js", "textdecoder-fatal-single-byte.any.js",
        "textdecoder-fatal-streaming.any.js", "textdecoder-fatal.any.js", "textdecoder-ignorebom.any.js", "textdecoder-labels.any.js",
        "textdecoder-mistakes.any.js", "textdecoder-streaming.any.js", "textdecoder-utf16-surrogates.any.js",
        "textencoder-constructor-non-utf.any.js", "textencoder-utf16-surrogates.any.js",
    ).map { "encoding/$it" }

    private val fileApiFiles = listOf(
        "blob/Blob-array-buffer.any.js", "blob/Blob-bytes.any.js", "blob/Blob-constructor-detached-buffer.any.js",
        "blob/Blob-constructor-endings.any.js", "blob/Blob-constructor.any.js", "blob/Blob-newobject.any.js",
        "blob/Blob-slice-overflow.any.js", "blob/Blob-slice.any.js", "blob/Blob-stream.any.js", "blob/Blob-text.any.js",
        "blob/Blob-textStream.any.js", "file/File-constructor-endings.any.js", "file/File-constructor.any.js",
        "fileReader.any.js", "unicode.any.js", "url/url-format.any.js",
        "reading-data-section/Determining-Encoding.any.js", "reading-data-section/FileReader-event-handler-attributes.any.js",
        "reading-data-section/FileReader-multiple-reads.any.js", "reading-data-section/filereader_abort.any.js",
        "reading-data-section/filereader_error.any.js", "reading-data-section/filereader_events.any.js",
        "reading-data-section/filereader_readAsArrayBuffer.any.js", "reading-data-section/filereader_readAsBinaryString.any.js",
        "reading-data-section/filereader_readAsDataURL.any.js", "reading-data-section/filereader_readAsText.any.js",
        "reading-data-section/filereader_readAsText_blob_type_charset.any.js", "reading-data-section/filereader_readystate.any.js",
        "reading-data-section/filereader_result.any.js",
    ).map { "FileAPI/$it" }

    private val reflectionFiles = listOf("embedded", "forms", "grouping", "metadata", "misc", "obsolete", "sections", "tabular", "text")
        .map { "html/dom/reflection-$it.html" }

    /** The tests of `querySelector`, `querySelectorAll`, `matches` and `closest` of the DOM Standard, with Selectors 4 (#549). */
    private val selectorFiles = listOf(
        "ParentNode-querySelector-All.html", "ParentNode-querySelector-All-xht.xht", "Element-matches.html",
        "Element-webkitMatchesSelector.html", "Element-closest.html", "Element-matches-namespaced-elements.html",
        "ParentNode-querySelector-case-insensitive.html", "ParentNode-querySelector-escapes.html", "ParentNode-querySelector-scope.html",
        "ParentNode-querySelectors-exclusive.html", "ParentNode-querySelectors-namespaces.html",
        "ParentNode-querySelectors-space-and-dash-attribute-value.html",
    ).map { "dom/nodes/$it" }

    /**
     * The tests of attributes of the DOM Standard: their names, namespaces and prefixes, `Attr`,
     * `NamedNodeMap`, and the methods of `Element` and `Document` that read and set them (#545).
     */
    private val attributeFiles = listOf(
        "attributes.html", "Attr-prefix.html", "Attr-prefix-xhtml.xhtml", "Document-createAttribute.html",
        "Element-hasAttribute.html", "Element-hasAttributes.html", "Element-removeAttribute.html",
        "Element-removeAttributeNS.html", "Element-setAttribute.html", "Element-setAttribute-crbug-1138487.html",
        "Element-setAttributeNodeNS.html", "attributes-namednodemap.html", "name-validation.html",
    ).map { "dom/nodes/$it" }

    /** The tests of `NodeIterator`, `TreeWalker` and `NodeFilter` of the DOM Standard (#1262). */
    private val traversalFiles = listOf(
        "NodeFilter-constants", "NodeIterator", "NodeIterator-removal", "TreeWalker", "TreeWalker-acceptNode-filter", "TreeWalker-basic",
        "TreeWalker-currentNode", "TreeWalker-previousNodeLastChildReject", "TreeWalker-previousSiblingLastChildSkip",
        "TreeWalker-traversal-reject", "TreeWalker-traversal-skip", "TreeWalker-traversal-skip-most", "TreeWalker-walking-outside-a-tree",
    ).map { "dom/traversal/$it.html" }

    /** The tests of the text nodes, and of the comparisons and namespace lookups of a node (#1262, #1260). */
    private val nodeFiles = listOf(
        "Text-splitText.html", "Text-wholeText.html", "Text-constructor.html", "Node-normalize.html", "Node-compareDocumentPosition.html",
        "Node-isEqualNode.html", "Node-lookupNamespaceURI.html", "Node-lookupPrefix.xhtml",
    ).map { "dom/nodes/$it" }

    /** The tests of `MutationObserver` but for those that watch the parser at work: a chapter is parsed whole before its scripts run. */
    private val mutationFiles = listOf(
        "attributes", "callback-arguments", "characterData", "childList", "disconnect", "inner-outer", "sanity", "takeRecords", "textContent",
    ).map { "dom/nodes/MutationObserver-$it.html" }

    /** The tests of `Range` that change what a range holds, each in a frame, which `range-frame.js` stands in for. */
    private val rangeFrameFiles = listOf("cloneContents", "deleteContents", "extractContents", "insertNode", "surroundContents")
        .map { "dom/ranges/Range-$it.html" }

    /** The tests of `Range` of the DOM Standard and of its `createContextualFragment` (#1262). */
    private val rangeFiles = listOf(
        "adopt-test", "attributes", "cloneRange", "collapse", "commonAncestorContainer", "commonAncestorContainer-2", "compareBoundaryPoints",
        "comparePoint", "comparePoint-2", "constructor", "detach", "intersectsNode", "intersectsNode-2", "intersectsNode-binding",
        "isPointInRange", "mutations-appendChild", "mutations-appendData", "mutations-dataChange", "mutations-deleteData",
        "mutations-insertBefore", "mutations-insertData", "mutations-removeChild", "mutations-replaceChild", "mutations-replaceData",
        "mutations-splitText", "selectNode", "set", "stringifier",
    ).map { "dom/ranges/Range-$it.html" } + "domparsing/createContextualFragment.html"

    /**
     * The pages whose markup is part of the test, which run as the chapter's own document. The
     * others run their scripts in a chapter of their own, as an HTML page that leaves out `<body>`
     * has no `document.body` until #547.
     */
    private val markupPages: Set<String> = (selectorFiles + attributeFiles + traversalFiles + nodeFiles + mutationFiles + rangeFrameFiles + rangeFiles).toSet()

    /**
     * A page whose tests run in a frame it makes, as [document], the page the frame loads; [start]
     * is the call the frame's `load` makes, with the frame or its event standing in as an object
     * that has the chapter's document.
     */
    private class Frame(val document: String, val start: String)

    private val frames = mapOf(
        "dom/nodes/ParentNode-querySelector-All.html" to Frame("dom/nodes/ParentNode-querySelector-All-content.html", "init({ contentDocument: document })"),
        "dom/nodes/ParentNode-querySelector-All-xht.xht" to Frame("dom/nodes/ParentNode-querySelector-All-content.xht", "init({ contentDocument: document })"),
        "dom/nodes/Element-matches.html" to
            Frame("dom/nodes/ParentNode-querySelector-All-content.html", "init({ target: { contentDocument: document } }, 'matches')"),
        "dom/nodes/Element-webkitMatchesSelector.html" to
            Frame("dom/nodes/ParentNode-querySelector-All-content.html", "init({ target: { contentDocument: document } }, 'webkitMatchesSelector')"),
    )

    /** The files of this folder that stand in for scripts of web-platform-tests that a test names, null where `harness.js` does. */
    private val standIns = mapOf(
        "/common/sab.js" to "sab.js",
        "/common/subset-tests-by-key.js" to null,
        "/FileAPI/support/Blob.js" to "blob-support.js",
    )

    /**
     * The scripts that the META lines of [source] name, as paths of `resources/wpt`: a path from
     * the root of web-platform-tests, or from the folder of the file at [path].
     */
    private fun metaScripts(path: String, source: String): List<String> = source.lines()
        .mapNotNull { Regex("^// META: script=(\\S+)").find(it)?.groupValues?.get(1) }
        .map { if (it.startsWith("/")) it else normalized("/" + path.substringBeforeLast('/', "") + "/" + it) }
        .mapNotNull { if (it in standIns) standIns[it] else it.removePrefix("/") }

    /** [path] without its `.` and `..` segments. */
    private fun normalized(path: String): String {
        val segments = ArrayList<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "." -> {}
                ".." -> segments.removeLast()
                else -> segments += segment
            }
        }
        return segments.joinToString("/")
    }

    /** A file of `resources/wpt`, by its path there. */
    private fun resource(path: String): String =
        checkNotNull(javaClass.getResourceAsStream("/wpt/$path")) { "no resource $path" }.readBytes().decodeToString()

    /** The test data of the URL parser, in kitepdf-epub, from the repository root, so any working directory works. */
    private val data: File = run {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "project.yaml").exists()) dir = dir.parentFile
        File(checkNotNull(dir) { "no repository root above ${System.getProperty("user.dir")}" }, "kitepdf-epub/testResources@jvm/wpt-url")
    }

    /** What the harness's `fetch` answers: each JSON file the tests load, as a JavaScript literal. */
    private val harnessData: String by lazy {
        val urlData = listOf("urltestdata.json", "urltestdata-javascript-only.json", "setters_tests.json").map {
            "\"resources/$it\": " + File(data, it).readText()
        }
        val base64 = "\"../../../fetch/data-urls/resources/base64.json\": " + resource("fetch/data-urls/resources/base64.json")
        (urlData + base64).joinToString(",\n", "var harnessData = {\n", "\n};")
    }

    /** The console of a chapter whose scripts are [files], in order, and the failures of its scripts, as [open] gives them. */
    private fun chapter(files: Map<String, String>, html: Boolean = false): Pair<List<String>, List<String>> =
        open(ScriptBooks.chapter(files.keys.joinToString("") { "<script src=\"$it\"></script>" }, extraFiles = files, html = html))

    /**
     * The console of the one chapter of [book], and the failures of its scripts, once the harness
     * logged its count or nothing is left to wait for. The chapter's clock runs as the real one
     * does and jumps over each wait for a timer, so a test that waits seconds takes none. A call
     * has a minute, as a reflection page runs thousands of tests in the one call that loads it.
     */
    private fun open(book: EpubDocument, fragment: String? = null): Pair<List<String>, List<String>> {
        // The reader reaches the chapter at [fragment], as a frame loads its document at one.
        fragment?.let { book.setFragment(0, it) }
        val console = ArrayList<String>()
        val started = TimeSource.Monotonic.markNow()
        var skipped = 0L
        val clock = { started.elapsedNow().inWholeMilliseconds + skipped }
        val runner = EpubScriptRunner(book, EpubScriptPolicy(budgetMillis = 60_000, memoryLimitBytes = KiteJsScriptEngine.MEMORY_LIMIT), onConsole = { level, message -> console += "$level: $message" }, clock = clock).also { runners += it }
        runBlocking { runner.chapterOpened(0) }
        while (runner.hasTimers && console.none { it.startsWith("log: DONE ") } && skipped < MAX_WAIT_MILLIS) {
            skipped += runBlocking { runner.pumpTimers(clock()) } ?: break
        }
        return console to runner.failures.map { it.message.orEmpty() }
    }

    /** Which of [gaps] the engine and the prelude still have. */
    private val openGaps: List<Gap> by lazy {
        if (gaps.isEmpty()) return@lazy emptyList()
        val probe = gaps.joinToString(", ", "console.log('PROBE ' + JSON.stringify([", "]));") { "!!(${it.probe})" }
        val (console, failures) = chapter(mapOf("probe.js" to probe))
        assertTrue(failures.isEmpty(), "the probes fail: $failures")
        val answers = console.single { it.startsWith("log: PROBE ") }.removePrefix("log: PROBE [").removeSuffix("]").split(',')
        assertEquals(gaps.size, answers.size)
        gaps.filterIndexed { i, _ -> answers[i] == "true" }
    }

    /** What a file did: the names of its tests that fail, the names of those that pass, and the failures of its scripts that did not run. */
    private class FileRun(val failing: List<String>, val passing: List<String>, val broken: List<String>)

    /** A `<script>` element of a page: its `src` in one of the first three groups, as the attribute is quoted, and its text in the fourth. */
    private val scriptElement = Regex("<script(?:\\s+src=(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

    private fun srcOf(m: MatchResult): String? = m.groupValues.drop(1).take(3).firstOrNull { it.isNotEmpty() }

    /** The path in `resources/wpt` of the script [src] that the page at [path] names, from the page's folder or the root of web-platform-tests. */
    private fun scriptPath(path: String, src: String): String =
        if (src.startsWith("/")) src.removePrefix("/") else normalized("/" + path.substringBeforeLast('/', "") + "/" + src).removePrefix("/")

    /**
     * The scripts of the page [source] at [path], in order, as names and sources: each `<script>`
     * element's file, from the folder of the page or the root of web-platform-tests, or its own
     * text, but for those of testharness.js, which `harness.js` stands in for.
     */
    private fun pageScripts(path: String, source: String): Map<String, String> {
        val scripts = LinkedHashMap<String, String>()
        for ((i, m) in scriptElement.findAll(source).withIndex()) {
            val src = srcOf(m)
            when {
                src == null -> scripts["inline-$i.js"] = m.groupValues[4].removeCData()
                src.startsWith("/resources/testharness") -> {}
                else -> scriptPath(path, src).let { scripts[it.replace('/', '-')] = resource(it) }
            }
        }
        return scripts
    }

    /** The text of an XHTML page's inline script, without the CDATA section that wraps it. */
    private fun String.removeCData(): String = trim().removePrefix("<![CDATA[").removeSuffix("]]>")

    /**
     * Runs the page [source] at [path] as the chapter's own document, served as text/html, or as
     * XHTML for a `.xht` page. The element that loads testharness.js loads `harness.js` and the
     * harness's data instead, the one that loads testharnessreport.js goes, and each other `src`
     * names its file as [scriptPath] finds it. A page of [frames] runs as the document its frame
     * loads instead: the page's scripts run at the end of that document's body, with `async_test`
     * a stub while they do, so the frame is never made, and then they leave the document, which
     * has none in the frame, and the frame's call starts the tests in an `async_test` of its own.
     * The chapter opens at `#target` and the call runs on `load`, as a frame loads its document at
     * that fragment and calls the page once it loaded, so `:target` matches there (#550).
     */
    private fun runPage(path: String, source: String): Pair<List<String>, List<String>> {
        val files = linkedMapOf("harness.js" to resource("harness.js"), "data.js" to harnessData)
        if (path in rangeFrameFiles) files["range-frame.js"] = "var rangeFrameCode = ${rangeFrameCode.asScript()};\n" + resource("range-frame.js")
        val frame = frames[path]
        if (frame == null) {
            val markup = scriptElement.replace(source) { m ->
                val src = srcOf(m)
                when {
                    src == null -> m.value
                    src == "/resources/testharness.js" -> files.keys.joinToString("") { "<script src=\"$it\"></script>" }
                    src.startsWith("/resources/testharness") -> ""
                    else -> scriptPath(path, src).replace('/', '-').also { files[it] = resource(scriptPath(path, src)) }
                        .let { "<script src=\"$it\"></script>" }
                }
            }
            return open(ScriptBooks.page(markup, files, html = !isXhtml(path)))
        }
        files["frame-before.js"] = "var harnessAsyncTest = async_test; async_test = function () {};"
        files += pageScripts(path, source)
        files["frame-after.js"] = """
            async_test = harnessAsyncTest;
            var harnessScripts = document.getElementsByTagName('script');
            while (harnessScripts.length) harnessScripts[0].parentNode.removeChild(harnessScripts[0]);
            async_test(function (t) { window.addEventListener('load', t.step_func_done(function () { ${frame.start}; })); }, 'the frame loads');
        """.trimIndent()
        val document = resource(frame.document)
        val scripts = files.keys.joinToString("") { "<script src=\"$it\"></script>" }
        val end = document.lastIndexOf("</body>")
        return open(ScriptBooks.page(document.substring(0, end) + scripts + document.substring(end), files, html = !isXhtml(frame.document)), fragment = "target")
    }

    /** The scripts of the page that the tests of [rangeFrameFiles] load into their frames. */
    private val rangeFrameCode: String by lazy { pageScripts("dom/ranges/Range-test-iframe.html", resource("dom/ranges/Range-test-iframe.html")).values.joinToString("\n") }

    /** This text as a string literal of a script. */
    private fun String.asScript(): String = buildString {
        append('"')
        for (c in this@asScript) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' || c > '~' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
        append('"')
    }

    /** Whether the page at [path] is served as XHTML, as web-platform-tests serves a `.xht` or `.xhtml` file. */
    private fun isXhtml(path: String): Boolean = path.endsWith(".xht") || path.endsWith(".xhtml")

    /** Runs the file at [path], a query after it naming the variant. A page, a `.html` file, runs in an HTML chapter with its scripts. */
    private fun run(path: String): FileRun {
        val file = path.substringBefore('?')
        val variant = path.substringAfter('?', "")
        val name = file.substringAfterLast('/')
        val source = resource(file)
        val page = file.endsWith(".html") || isXhtml(file)
        val scripts = linkedMapOf("harness.js" to resource("harness.js"), "data.js" to harnessData)
        if (variant.isNotEmpty()) scripts["variant.js"] = "Object.defineProperty(location, 'search', { value: '?$variant', configurable: true });"
        if (page) {
            scripts += pageScripts(file, source)
        } else {
            for (script in metaScripts(file, source)) scripts[script.replace('/', '-')] = resource(script)
            scripts[name] = source
        }
        val (console, failures) = if (file in markupPages) runPage(file, source) else chapter(scripts, html = page)
        val done = console.singleOrNull { it.startsWith("log: DONE ") }
        assertTrue(done != null, "$name did not finish: $failures\n" + console.takeLast(20).joinToString("\n"))
        val (passed, failed) = done.removePrefix("log: DONE ").split(' ').map { it.toInt() }
        val failing = console.filter { it.startsWith("log: FAIL ") }.map { it.removePrefix("log: FAIL ") }
        val passing = console.filter { it.startsWith("log: PASS ") }.map { it.removePrefix("log: PASS ") }
        assertEquals(failed, failing.size)
        assertEquals(passed, passing.size)
        return FileRun(failing, passing, failures)
    }

    /** Runs [paths], and fails on a test that fails without an open gap, or that passes while its gap is open. */
    private fun check(paths: List<String>, atLeast: Int) {
        fun expected(test: String) = openGaps.any { it.covers(test) }
        val unexpected = ArrayList<String>()
        val stale = ArrayList<String>()
        var passed = 0
        for (path in paths) {
            val run = run(path)
            passed += run.passing.size
            if (run.broken.isNotEmpty()) {
                if (!expected(path)) unexpected += "$path does not run: ${run.broken}"
            } else if (expected(path)) {
                stale += path
            }
            for (failure in run.failing) {
                if (!expected(failure.substringBefore(" :: "))) unexpected += "$path: $failure"
            }
            stale += run.passing.filter { expected(it) }
        }
        assertTrue(passed >= atLeast, "only $passed tests passed")
        assertTrue(unexpected.isEmpty(), "${unexpected.size} failures, $passed passed:\n" + unexpected.take(60).joinToString("\n"))
        assertTrue(stale.isEmpty(), "these pass although their gap is open, so its probe is wrong: $stale")
    }

    @Test
    fun the_url_tests_pass_but_for_known_gaps() = check(urlFiles, atLeast = 90)

    @Test
    fun the_data_driven_url_tests_pass() = check(dataDriven, atLeast = 1500)

    @Test
    fun the_dom_exception_tests_pass() = check(domExceptionFiles, atLeast = 100)

    @Test
    fun the_atob_and_btoa_tests_pass() = check(listOf("html/webappapis/atob/base64.any.js"), atLeast = 300)

    @Test
    fun the_encoding_tests_pass_but_for_known_gaps() = check(encodingFiles, atLeast = 1000)

    @Test
    fun the_file_api_tests_pass_but_for_known_gaps() = check(fileApiFiles, atLeast = 300)

    @Test
    fun the_reflection_tests_pass_but_for_known_gaps() = check(reflectionFiles, atLeast = 59_000)

    @Test
    fun the_interface_tests_pass_but_for_known_gaps() = check(listOf("html/semantics/interfaces.html"), atLeast = 300)

    @Test
    fun the_selector_tests_pass_but_for_known_gaps() = check(selectorFiles, atLeast = 5_300)

    @Test
    fun the_attribute_tests_pass_but_for_known_gaps() = check(attributeFiles, atLeast = 120)

    @Test
    fun the_traversal_tests_pass() = check(traversalFiles, atLeast = 700)

    @Test
    fun the_text_and_node_tests_pass() = check(nodeFiles, atLeast = 1500)

    @Test
    fun the_mutation_observer_tests_pass() = check(mutationFiles, atLeast = 100)

    @Test
    fun the_range_tests_pass() = check(rangeFiles, atLeast = 39_000)

    @Test
    fun the_tests_of_the_contents_of_a_range_pass() = check(rangeFrameFiles, atLeast = 4_000)

    private companion object {
        /** How long a chapter may wait on its timers in all, on its clock: past the harness's own ten seconds. */
        const val MAX_WAIT_MILLIS = 60_000L
    }
}
