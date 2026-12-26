package io.github.yuroyami.kitepdf.core.script

/**
 * A JavaScript engine for the scripts that documents carry: PDF JavaScript
 * actions and document-level scripts today, EPUB scripting later.
 *
 * KitePDF ships no engine of its own. Add `kitepdf-javascript` for one that runs
 * on KiteJS, or implement this interface over another engine. Code that only
 * needs to run scripts should take this interface, so it never depends on an
 * engine directly.
 */
public interface KiteScriptEngine : AutoCloseable {

    /**
     * Runs [source] and returns its result as text, or null when the result is
     * `undefined` or `null`. [name] labels the script in error messages.
     *
     * @throws KiteScriptException when the script throws, does not parse, or runs
     *   past the engine's limits.
     */
    public fun evaluate(source: String, name: String = "<script>"): String?

    /**
     * Runs [source] as [evaluate] does, but an engine that can pause in the middle of a script
     * gives the thread back now and then, so a long script does not freeze a page on the web.
     * The default runs [evaluate].
     *
     * @throws KiteScriptException as [evaluate] does.
     */
    public suspend fun evaluatePausing(source: String, name: String = "<script>"): String? = evaluate(source, name)

    /**
     * The promise that the script which ran last ended with, as the engine holds it, or null when
     * it ended with anything else. A function of [defineFunction] can return it to a script of the
     * same engine, which can then ask how it settles: the script itself may have left a rejection
     * without a handler. The default answers null. The next script replaces it.
     */
    public val lastPromise: Any? get() = null

    /**
     * What promises were rejected with that no handler took by the time the promise jobs of the
     * call that rejected them had run, the oldest first (HTML, 8.1.4.7), and forgets them. Each
     * error holds the reason as its [KiteScriptError.value], and an empty name for a reason that
     * is no object. The host asks after each call that runs a document's code, so that an `async`
     * function that failed does not look like one that worked. The default knows of none.
     */
    public fun takeRejections(): List<KiteScriptError> = emptyList()

    /**
     * Whether scripts can use modules: `import()`, and in a module `import` and `export`. An engine
     * that answers true takes a [moduleLoader]. The default answers false.
     */
    public val runsModules: Boolean get() = false

    /**
     * What finds the modules that a script of this engine imports, or null, the default, for none:
     * every import then fails. Set it before the first script that imports. An engine that does not
     * run modules ignores it.
     */
    public var moduleLoader: KiteModuleLoader?
        get() = null
        set(_) {}

    /**
     * Makes [function] callable from scripts under [name], which may be a dotted
     * path such as `app.alert`: missing objects on the way are created. Arguments
     * arrive as Kotlin values (String, Double, Boolean, List, Map or null), and
     * the return value goes back the same way. Binary data crosses as a ByteArray:
     * an `ArrayBuffer`, a typed array or a `DataView` arrives as a copy of the
     * bytes it views, and a returned ByteArray reaches the script as a `Uint8Array`. KiteJS also
     * gives a `Date` as an `Instant`, a `Map` as a Map and a `Set` as a List.
     */
    public fun defineFunction(name: String, function: (List<Any?>) -> Any?)

    /** Sets [name], a plain or dotted path, to [value]: a string, number, boolean, list, map or null. */
    public fun defineValue(name: String, value: Any?)
}

/**
 * Finds the modules that a script imports (ECMA-262, 16.2.1.10). The engine calls it on its own
 * thread while the script waits, and asks once for each module, which it keeps by its name.
 */
public interface KiteModuleLoader {

    /**
     * The name of the module that [specifier] means in the script or the module [referrer], for
     * [load] and for the engine to keep it by. [referrer] is a name that this answered, or that
     * [KiteScriptEngine.evaluate] was given. A module reads its name as `import.meta.url`.
     *
     * @throws KiteScriptException when it means none: the import fails with a `TypeError` of that message.
     */
    public fun resolve(specifier: String, referrer: String): String

    /**
     * The source of the module [name].
     *
     * @throws KiteScriptException when it does not load: the import fails with a `TypeError` of that message.
     */
    public fun load(name: String): String
}

/** A script failed: it threw, did not parse, or ran past the engine's limits. */
public class KiteScriptException(message: String, cause: Throwable? = null) : Exception(message, cause) {

    /** What the script threw or why it did not parse, or null when a limit stopped it or the engine does not say. */
    public var error: KiteScriptError? = null
        private set

    /** A failure of a script that threw [error], or that did not parse. */
    public constructor(message: String, cause: Throwable?, error: KiteScriptError?) : this(message, cause) {
        this.error = error
    }
}

/**
 * An error that a script threw and did not catch, or that its source gives an engine that reads it.
 *
 * @property name the name of the error, such as `TypeError` or `SyntaxError`.
 * @property message the message of the error, without its name.
 * @property fileName the name that [KiteScriptEngine.evaluate] was given for the script, or empty when unknown.
 * @property lineNumber the line in that script, the first being 1, or 0 when unknown.
 * @property columnNumber the column in that line, the first being 1, or 0 when unknown.
 * @property value the thrown value as the engine holds it, which a function of
 *   [KiteScriptEngine.defineFunction] can return to a script of the same engine. Null when the
 *   source did not parse, since no script threw then. It is alive only as long as the engine.
 */
public class KiteScriptError(
    public val name: String,
    public val message: String,
    public val fileName: String = "",
    public val lineNumber: Int = 0,
    public val columnNumber: Int = 0,
    public val value: Any? = null,
)
