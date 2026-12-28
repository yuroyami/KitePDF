package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.core.KiteScriptHandler
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.script.KiteScriptException
import io.github.yuroyami.kitepdf.epub.SvgScriptBook
import io.github.yuroyami.kitepdf.svg.SvgDocument

/**
 * Runs the scripts of a standalone SVG on KiteJS, for `KiteDocView` or any other host (#1377).
 *
 * ```kotlin
 * val svg = SvgDocument.open(bytes)
 * val scripts = SvgScriptRunner(svg)
 * KiteDocView(state, epubScripts = scripts)
 * ```
 *
 * The scripts see the DOM that the scripts of a book see, with the `svg` element as the document
 * element: elements, events, timers, animation frames and the SVG DOM, whose `getBBox`, `getCTM`
 * and `getTotalLength` answer from the picture that the library draws. The window is as large as
 * the SVG, and a tap goes to the shape under it. A script that changes the tree changes what the
 * page of [document] shows, its links and its text.
 *
 * Nothing runs until a viewer or the app calls the runner, and nothing a script does leaves the
 * file: there is no `fetch` and no `XMLHttpRequest`, storage is in memory, and a link that a script
 * opens goes to [onNavigate]. A script in a file of its own runs only when [loadScript] gives it.
 *
 * A runner can be called from any thread, and runs one call after the other, as [EpubScriptRunner]
 * does. Close it when the document closes.
 *
 * @param policy what the scripts may do and for how long, as for a book.
 * @param onConsole gets what scripts print with `console`, and what `alert`, `confirm` and
 *   `prompt` would have shown, on one of the runner's threads.
 * @param loadScript the bytes of the script at an address, as the `href` of the `script` element
 *   writes it. Without it, or when it answers null, such a script does not run, and [failures] says so.
 * @param clock milliseconds on a clock that only goes forward, for the timers, the budget and
 *   `Date.now()`. Leave it unset for the real one.
 * @param fontOutlines the outline of a run of text in a host font, as [EpubScriptRunner] takes it.
 */
@OptIn(KiteRawApi::class)
public class SvgScriptRunner(
    public val document: SvgDocument,
    public val policy: EpubScriptPolicy = EpubScriptPolicy(),
    onConsole: (level: String, message: String) -> Unit = { _, _ -> },
    loadScript: ((href: String) -> ByteArray?)? = null,
    clock: (() -> Long)? = null,
    fontOutlines: ((text: String, font: FontSpec) -> KitePath?)? = null,
) : KiteScriptHandler, AutoCloseable {

    private val runner = EpubScriptRunner(
        SvgScriptBook.of(document, loadScript), if (document.isScripted(0)) policy else EpubScriptPolicy.DENY, onConsole, clock, fontOutlines = fontOutlines,
    )

    /** Every script that failed since the runner opened, newest last. */
    public val failures: List<KiteScriptException> get() = runner.failures

    override val hasTimers: Boolean get() = runner.hasTimers

    override suspend fun prepare(): Unit = runner.prepare()

    override suspend fun chapterOpened(chapter: Int): Unit = runner.chapterOpened(chapter)

    /** Sends a tap at the point, in the pixels of the SVG's page, to the shape there. True when a script prevented its default. */
    override suspend fun tap(page: KitePage, x: Double, y: Double): Boolean = runner.tap(page, x, y)

    override suspend fun pumpTimers(nowMillis: Long): Long? = runner.pumpTimers(nowMillis)

    override fun onTimersChanged(listener: () -> Unit): () -> Unit = runner.onTimersChanged(listener)

    override fun onNavigate(listener: (href: String) -> Unit): () -> Unit = runner.onNavigate(listener)

    override fun onNavigationRequest(listener: (href: String, byReader: Boolean) -> Unit): () -> Unit = runner.onNavigationRequest(listener)

    /** Stops the scripts and closes their engine. The page keeps what they made of it. Safe to call twice and from any thread. */
    override fun close() {
        runner.close()
        runner.document.close()
    }
}
