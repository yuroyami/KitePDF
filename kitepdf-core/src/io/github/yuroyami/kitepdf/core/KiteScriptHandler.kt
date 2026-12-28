package io.github.yuroyami.kitepdf.core

/**
 * What a viewer needs from a document's own scripts, such as the scripts of an EPUB book, without
 * knowing how they run (#41, #693).
 *
 * `EpubScriptSession` of `kitepdf-epub` runs a book's scripts over any `KiteScriptEngine`, and
 * `EpubScriptRunner` of `kitepdf-javascript` over KiteJS on a thread of its own. `EpubScriptHandler`
 * is another name for this interface. Every method may do nothing: a handler that runs no scripts
 * is a valid handler, and a viewer without one shows the document as its markup does.
 *
 * A viewer calls these methods off its drawing thread, one at a time and in the order the
 * reader acts, but not always from the same thread. A handler whose engine belongs to one thread
 * moves each call there itself, as `EpubScriptRunner` does. [hasTimers] is the exception: a
 * viewer reads it on its drawing thread every frame, so it must answer at once.
 *
 * The calls that run scripts suspend. On the web a handler may pause a long script in them and
 * let the page draw before it goes on (#489), so a viewer waits for each call before it makes
 * the next. Everywhere else they run to the end before they return.
 *
 * A script that changes its chapter changes the document: the chapter is laid out again, and
 * [KiteDocument.chapterRevision] tells the viewer to take the page counts again and draw.
 */
public interface KiteScriptHandler {

    /**
     * Gets the script engine ready. A viewer calls it once, before any other call: an engine that
     * compiles itself on the web does so here, as a browser compiles only asynchronously. Until
     * it returns, a call that needs the engine runs no script.
     */
    public suspend fun prepare() {}

    /**
     * The viewer shows [document] from now on, another layout of the document whose scripts this runs,
     * such as one at another font size. The scripts go on as they are, measure the new layout, and
     * hear of a window of another size. A document over another book changes nothing. A viewer calls
     * it when its document changes, before any call for the new one.
     */
    public suspend fun attach(document: KiteDocument) {}

    /**
     * The reader reached a page of [chapter]: run its scripts, the first time only, then fire
     * `DOMContentLoaded` and `load`. A viewer calls this for a chapter that
     * [KiteDocument.isScripted] says has scripts.
     */
    public suspend fun chapterOpened(chapter: Int) {}

    /**
     * The reader tapped [page] at ([x], [y]), in display space: the scripts of its chapter get a
     * `click` on the element there, after `pointerdown`, `mousedown`, `pointerup` and `mouseup`.
     * Runs the chapter's scripts first when it has not opened. Returns true when a script
     * prevented the default of the click, so that the viewer does not follow a link there.
     * A page that is not of the handler's document gets no click and returns false.
     */
    public suspend fun tap(page: KitePage, x: Double, y: Double): Boolean = false

    /**
     * The text field or list with the focus, when the reader can change it, or null. A viewer asks
     * after each [tap], and shows its keyboard or its list of options (#1280).
     */
    public suspend fun focusedControl(): KiteScriptControl? = null

    /**
     * The reader changed the text of the control [key] to [text]. Unless a script prevents the
     * `beforeinput` event, the control takes the text and an `input` event follows. Returns the
     * control after the scripts ran, or null when it has the focus no more.
     */
    public suspend fun typeText(key: String, text: String): KiteScriptControl? = null

    /**
     * The reader chose the options at [indices] of the list [key]. When that changes the choice, the
     * scripts get `input` and `change`. Returns the control as [typeText] does.
     */
    public suspend fun chooseOptions(key: String, indices: List<Int>): KiteScriptControl? = null

    /**
     * The control [key] loses the focus: the scripts get `change` when the reader changed its text,
     * then `blur`. Does nothing when the focus is on another control.
     */
    public suspend fun blurControl(key: String) {}

    /**
     * Runs the timers and animation frames that scripts set and that are due, and answers how
     * long to wait before the next one in milliseconds, or null when none waits. [nowMillis] is
     * the viewer's frame time; a handler may measure its timers on a clock of its own.
     */
    public suspend fun pumpTimers(nowMillis: Long): Long? = null

    /** True when a script waits on a timer or an animation frame. */
    public val hasTimers: Boolean get() = false

    /**
     * Calls [listener] when a script sets or clears a timer, from the thread the script runs on,
     * and returns a function that stops the listening.
     */
    public fun onTimersChanged(listener: () -> Unit): () -> Unit = {}

    /**
     * Calls [listener] when a script asks to go somewhere: it set `location`, called `open`, or
     * clicked a link itself. A place in the document comes as a path with its fragment, as
     * [KiteLink.href] gives one, and anything else as written. Returns a function that stops the
     * listening.
     */
    public fun onNavigate(listener: (href: String) -> Unit): () -> Unit = {}

    /**
     * Calls [listener] as [onNavigate] does, and says with `byReader` whether the script asked while it
     * handled something the reader did, such as a tap. A timer or a script that runs as its chapter
     * opens is not that, and neither is a second address outside the document from one tap. A viewer
     * opens no such address before it asks the reader, since the address can carry what the script knows.
     *
     * A handler that only has [onNavigate] cannot tell, so its requests all count as the script's own.
     */
    public fun onNavigationRequest(listener: (href: String, byReader: Boolean) -> Unit): () -> Unit = onNavigate { listener(it, false) }
}
