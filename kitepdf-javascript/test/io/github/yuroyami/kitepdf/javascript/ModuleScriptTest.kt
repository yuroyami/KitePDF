package io.github.yuroyami.kitepdf.javascript

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.test.TestResult

/** Module scripts, import maps and `import()` in a book (HTML, 4.12.1.1 and 8.1.5; #1458). */
class ModuleScriptTest {

    private val prologue = "<script>function log(s) { console.log(String(s)); }\n" +
        "onerror = function (m, file, line) { log('onerror ' + m + ' ' + file.substring(origin.length) + ' ' + line); };</script>"

    private suspend fun run(
        body: String,
        files: Map<String, String> = emptyMap(),
        failures: MutableList<String>? = null,
        html: Boolean = true,
    ): List<String> = logOf(ScriptBooks.chapter(prologue + body, extraFiles = files, html = html), failures)

    @Test
    fun modules_run_after_the_parse_in_the_order_of_the_document(): TestResult = scriptTest {
        val body = """
            <script type="module">log('inline ' + document.getElementById('last').textContent + ' ' + document.currentScript + ' ' + typeof this);</script>
            <script type="module" src="js/main.js" onload="log('loaded')"></script>
            <script defer="" src="deferred.js"></script>
            <script nomodule="">log('nomodule');</script>
            <script nomodule="" src="old.js"></script>
            <script>log('classic'); addEventListener('DOMContentLoaded', function () { log('ready'); });</script>
            <script type="module">import { count } from './js/count.js'; log('second ' + count());</script>
            <p id="last">end</p>
        """.trimIndent()
        val files = mapOf(
            "js/main.js" to "import { count } from './count.js';\nimport def, * as all from '../lib/all.js';\nlog('main ' + count() + ' ' + def + ' ' + all.name + ' ' + import.meta.url.substring(origin.length));",
            "js/count.js" to "log('count runs'); let n = 0; export function count() { return ++n; }",
            "lib/all.js" to "export * from './names.js'; export default 'default';",
            "lib/names.js" to "export const name = 'named';",
            "deferred.js" to "log('deferred');",
            "old.js" to "log('old');",
        )
        for (html in listOf(true, false)) {
            assertEquals(
                listOf(
                    "classic", "inline end null undefined", "count runs", "main 1 default named /OEBPS/js/main.js", "loaded",
                    "deferred", "second 2", "ready",
                ),
                run(body, files, html = html),
            )
        }
    }

    @Test
    fun an_import_map_gives_names_to_files(): TestResult = scriptTest {
        val map = """{
            "imports": { "app": "./js/app.js", "lib/": "./vendor/lib/", "lib/special": "./js/special.js", "./js/old.js": "./js/new.js", "none": null },
            "scopes": { "./vendor/": { "app": "./vendor/app.js" } }
        }"""
        val body = """
            <script type="importmap">$map</script>
            <script type="module">
              import app from 'app';
              import { a } from 'lib/a.js';
              import special from 'lib/special';
              import old from './js/old.js';
              log([app, a, special, old].join(' '));
              for (const name of ['none', 'bare', 'lib/../../x.js']) await import(name).catch(e => log(e.name + ' ' + e.message.split('"')[1]));
            </script>
        """.trimIndent()
        val files = mapOf(
            "js/app.js" to "export default 'app';",
            "js/special.js" to "export default 'special';",
            "js/new.js" to "export default 'new';",
            "js/old.js" to "export default 'old';",
            "vendor/lib/a.js" to "import app from 'app'; export const a = 'a+' + app;",
            "vendor/app.js" to "export default 'vendored';",
        )
        assertEquals(listOf("app a+vendored special new", "TypeError none", "TypeError bare", "TypeError lib/../../x.js"), run(body, files))
    }

    @Test
    fun a_second_import_map_adds_names_and_a_broken_one_is_an_error(): TestResult = scriptTest {
        val failures = ArrayList<String>()
        val log = run(
            """
            <script type="importmap">{ "imports": { "a": "./a.js" } }</script>
            <script type="importmap">{ "imports": { "a": "./other.js", "b": "./b.js" } }</script>
            <script type="importmap">[]</script>
            <script type="importmap">{ "imports": </script>
            <script type="importmap" src="map.json" onerror="log('no src')"></script>
            <script type="module">import a from 'a'; import b from 'b'; log(a + b);</script>
            """.trimIndent(),
            mapOf("a.js" to "export default 'a';", "b.js" to "export default 'b';"),
            failures,
        )
        assertEquals("ab", log.last())
        assertTrue(log.any { it.startsWith("onerror Uncaught TypeError: Failed to parse import map") && it.endsWith("/OEBPS/chapter.html 0") }, "$log")
        assertTrue(log.any { it.startsWith("onerror Uncaught SyntaxError") && "/OEBPS/chapter.html" in it }, "$log")
        assertTrue("no src" in log, "$log")
        assertEquals(2, failures.size, "$failures")
    }

    @Test
    fun a_circle_of_imports_and_a_top_level_await_work(): TestResult = scriptTest {
        val log = run(
            """<script type="module">
                import { even } from './even.js';
                import { late } from './late.js';
                log(even(10) + ' ' + late);
                const { odd } = await import('./odd.js');
                log(odd(3));
                await new Promise(resolve => setTimeout(resolve, 5));
                log('after the timer');
            </script>
            <script type="module">log('the next one does not wait');</script>""",
            mapOf(
                "even.js" to "import { odd } from './odd.js'; export function even(n) { return n === 0 || odd(n - 1); }",
                "odd.js" to "import { even } from './even.js'; export function odd(n) { return n !== 0 && even(n - 1); }",
                "late.js" to "export let late = 'early'; await null; late = 'late';",
            ),
        )
        assertEquals(setOf("true late", "true", "after the timer", "the next one does not wait"), log.toSet())
        assertEquals(4, log.size)
        assertTrue(log.indexOf("the next one does not wait") < log.indexOf("after the timer"))
    }

    @Test
    fun a_classic_script_imports_from_its_own_folder(): TestResult = scriptTest {
        val log = run(
            """<script src="js/classic.js"></script>
            <script>
              import('./js/value.js').then(m => log('inline ' + m.default));
              var s = document.createElement('script');
              s.src = 'js/inserted.js';
              s.onload = function () { log('loaded ' + (document.currentScript === null)); };
              document.body.appendChild(s);
            </script>
            <p id="p" onclick="import('./js/value.js').then(function (m) { log('handler ' + m.default); })">p</p>
            <script>document.getElementById('p').click();</script>""",
            mapOf(
                "js/classic.js" to "import('./value.js').then(m => log('classic ' + m.default));",
                "js/inserted.js" to "var global1 = 1; import('./value.js').then(m => log('inserted ' + m.default + ' ' + window.global1));",
                "js/value.js" to "log('value runs'); export default 'value';",
            ),
        )
        assertEquals(1, log.count { it == "value runs" })
        assertEquals(setOf("value runs", "classic value", "inline value", "handler value", "inserted value 1", "loaded true"), log.toSet(), "$log")
    }

    @Test
    fun a_file_that_is_missing_or_outside_the_book_fires_error(): TestResult = scriptTest {
        val failures = ArrayList<String>()
        val log = run(
            """<script type="module" src="missing.js" onload="log('load')" onerror="log('error 1 ' + event.type)"></script>
            <script type="module" src="chain.js" onload="log('load')" onerror="log('error 2')"></script>
            <script type="module" src="https://example.org/a.js" onload="log('load')" onerror="log('error 3')"></script>
            <script type="module" onerror="log('error 4')">import './missing.js'; log('runs');</script>
            <script type="module" src="" onerror="log('error 5')"></script>
            <script type="module" onerror="log('error')">import('./gone.js').catch(e => log(e.name)); await import('./gone.js').catch(e => log(e.message));</script>""",
            mapOf("chain.js" to "import './link.js'; log('chain runs');", "link.js" to "import './lost.js';"),
            failures,
        )
        assertEquals(listOf("error 1 error", "error 2", "error 3", "error 4", "error 5", "TypeError", "OEBPS/gone.js is not in the book"), log)
        assertEquals(
            listOf(
                "OEBPS/missing.js is not in the book", "OEBPS/lost.js is not in the book",
                "https://example.org/a.js is outside the book, so it does not run", "OEBPS/missing.js is not in the book",
                "a module script has no address in its src: ",
            ).map { "chapter 0: $it" },
            failures,
        )
    }

    @Test
    fun an_error_in_a_module_reaches_the_window(): TestResult = scriptTest {
        val failures = ArrayList<String>()
        val log = run(
            """<script type="module" src="throws.js" onload="log('load 1')" onerror="log('error')"></script>
            <script type="module" src="syntax.js" onload="log('load 2')" onerror="log('error')"></script>
            <script type="module" onerror="log('error')">
              import 'bare';</script>
            <script type="module" src="nested.js" onload="log('load 3')" onerror="log('error')"></script>
            <script type="module">await null; throw new Error('late');</script>""",
            mapOf(
                "throws.js" to "export var a = 1;\nnull.x;",
                "syntax.js" to "var a = 1;\n\nvar = 3;",
                "nested.js" to "await import('./gone.js');",
            ),
            failures,
        )
        assertEquals(3, log.count { it.startsWith("load ") }, "$log")
        assertTrue("error" !in log, "$log")
        assertTrue(log.any { it == "onerror Uncaught TypeError: cannot read property 'x' of null /OEBPS/throws.js 2" }, "$log")
        assertTrue(log.any { it.startsWith("onerror Uncaught SyntaxError") && it.endsWith("/OEBPS/syntax.js 3") }, "$log")
        assertTrue(log.any { it.startsWith("onerror Uncaught TypeError: Failed to resolve module specifier \"bare\"") }, "$log")
        assertTrue(log.any { it.startsWith("onerror Uncaught TypeError: OEBPS/gone.js is not in the book") }, "$log")
        assertTrue(log.any { it.startsWith("onerror Uncaught Error: late") }, "$log")
        for (line in log) if ("onerror" in line) assertTrue(" /OEBPS/" in line, line)
        assertEquals(5, failures.size, "$failures")
    }

    @Test
    fun a_module_that_a_script_inserts_runs_before_the_load_event(): TestResult = scriptTest {
        val log = run(
            """<script>
                addEventListener('load', function () { log('window load'); });
                function add(text, src, type) {
                  var s = document.createElement('script');
                  s.type = type || 'module';
                  if (src) s.src = src; else s.textContent = text;
                  s.onload = function () { log('load ' + src); };
                  s.onerror = function () { log('error ' + src); };
                  document.body.appendChild(s);
                }
                add('{ "imports": { "v": "./value.js" } }', null, 'importmap');
                add("import v from 'v'; log('inline ' + v);");
                add(null, 'value.js');
                add(null, 'gone.js');
                log('added ' + HTMLScriptElement.supports('module') + ' ' + HTMLScriptElement.supports('importmap'));
            </script>""",
            mapOf("value.js" to "log('value runs'); export default 'value';"),
            failures = ArrayList(),
        )
        assertEquals(listOf("added true true", "value runs", "inline value", "load value.js", "error gone.js", "window load"), log)
    }

    /** A data URL and a blob are files that the book itself carries. */
    @Test
    fun a_module_comes_from_a_data_url_or_a_blob(): TestResult = scriptTest {
        val log = run(
            """<script type="module">
                import d from 'data:text/javascript,export default "data"';
                const url = URL.createObjectURL(new Blob(['export default "blob"'], { type: 'text/javascript' }));
                log(d + ' ' + (await import(url)).default);
            </script>""",
        )
        assertEquals(listOf("data blob"), log)
    }

    @Test
    fun the_time_limit_stops_a_module(): TestResult = scriptTest {
        val console = ArrayList<String>()
        val book = ScriptBooks.chapter(
            "<p>Text</p><script type=\"module\" src=\"loop.js\"></script>",
            extraFiles = mapOf("loop.js" to "import './first.js'; while (true) {}", "first.js" to "console.log('first');"),
        )
        EpubScriptRunner(book, policy = EpubScriptPolicy(budgetMillis = 300), onConsole = { _, m -> console += m }).use { scripts ->
            scripts.chapterOpened(0)
            assertEquals(listOf("first"), console)
            assertTrue(scripts.failures.any { "interrupted" in it.message.orEmpty() }, "${scripts.failures.map { it.message }}")
        }
    }

    @Test
    fun a_script_that_catches_the_stop_of_an_import_cannot_go_on(): TestResult = scriptTest {
        for (type in listOf("module", "text/javascript")) {
            val loop = "let i = 0; while (true) { await import('data:text/javascript,while(true){}//' + i++).catch(() => 0); }"
            val book = ScriptBooks.chapter(html = true, body = "<p>Text</p><script type=\"$type\">${if (type == "module") loop else "(async () => { $loop })();"}</script>")
            EpubScriptRunner(book, policy = EpubScriptPolicy(budgetMillis = 300)).use { scripts ->
                val took = measureTime { scripts.chapterOpened(0) }
                // Without the refusal it took half a minute, until the memory of the engine was full.
                assertTrue(took < 10.seconds, "$type took $took")
            }
        }
    }
}
