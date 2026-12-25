package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.epub.EpubDocument
import kotlin.test.assertEquals

/**
 * What the first chapter of [book] logs, its tasks run through and then [then] and its tasks. The
 * failures go into [failures], and without it there must be none.
 */
internal suspend fun logOf(
    book: EpubDocument,
    failures: MutableList<String>? = null,
    policy: EpubScriptPolicy = EpubScriptPolicy(),
    then: suspend (EpubScriptRunner) -> Unit = {},
): List<String> {
    val console = ArrayList<String>()
    EpubScriptRunner(book, policy, onConsole = { level, message -> console += if (level == "log") message else "$level: $message" }).use { scripts ->
        suspend fun pump() {
            var rounds = 0
            while (scripts.hasTimers && rounds++ < 20) scripts.pumpTimers(0L)
        }
        scripts.chapterOpened(0)
        pump()
        then(scripts)
        pump()
        val failed = scripts.failures.map { it.message.orEmpty() }
        if (failures == null) assertEquals(emptyList(), failed) else failures += failed
    }
    return console
}

/** The policy of a test that works for seconds in a debug build for Kotlin/Native, which the default budget stops. */
internal val patient: EpubScriptPolicy = EpubScriptPolicy(budgetMillis = 120_000)

/** A chapter whose body is [markup] and then a script of [script], in which `log` prints and `$` finds by selector. */
internal fun scripted(markup: String, script: String, html: Boolean = true, files: Map<String, String> = emptyMap()): EpubDocument {
    val code = "function log(s) { console.log(String(s)); } function $(s) { return document.querySelector(s); }\n$script"
    return ScriptBooks.chapter(
        markup + "<script>" + (if (html) code else code.replace("&", "&amp;").replace("<", "&lt;")) + "</script>",
        extraFiles = files, html = html,
    )
}
