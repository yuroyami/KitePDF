package io.github.yuroyami.kitepdf.epub.script

import io.github.yuroyami.kitepdf.core.script.KiteModuleLoader
import io.github.yuroyami.kitepdf.core.script.KiteScriptException

/**
 * The modules of one window (#1458): what a specifier names, by the import map of the window and the
 * URL of the file that asks (HTML, 8.1.5.2 and 8.1.5.3), and the text behind each name.
 *
 * The name of a module is its URL, which `import.meta.url` answers. The scripts of the book run by
 * `import()` too, through a small module that [entry] names: it tells the DOM that the graph of the
 * script loaded and starts to run, which sets a file that is missing apart from a module that throws.
 *
 * @param base the URL of the window's document.
 * @param read the text of the module at a URL. Throws a [KiteScriptException] for one that does not load.
 */
internal class ScriptModules(private val base: String, private val read: (url: String) -> String) : KiteModuleLoader {

    /** The URL of each classic script that ran, by the name that the engine has for it. */
    private val scripts = HashMap<String, String>()

    /** The text of each inline module that did not load yet, by its URL. */
    private val inline = HashMap<String, String>()

    /** The URL that each script element of a module starts with. */
    private val entries = ArrayList<String>()

    /** Why modules did not load, as [KiteScriptException] says it. */
    private val refusals = HashSet<String>()

    /** What each specifier was in each file, which an import map that comes later does not change. */
    private val resolved = HashMap<Pair<String, String>, String>()

    /** The import map of the window: names, and by the start of the URL of the file that asks, more names. */
    private var imports: Map<String, String?> = emptyMap()
    private var scopes: Map<String, Map<String, String?>> = emptyMap()

    /** Notes that the engine knows the classic script at [url] as [name], so an `import()` in it starts from there. */
    fun ran(name: String, url: String) {
        scripts[name] = url
    }

    /** The specifier that runs the module at [url], whose text is [source] for an inline one. */
    fun entry(url: String, source: String? = null): Int {
        if (source != null) inline[url] = source
        entries.add(url)
        return entries.lastIndex
    }

    /** Whether [message] is why a module did not load, and not what a module threw. */
    fun refused(message: String): Boolean = message in refusals

    override fun load(name: String): String {
        if (name.startsWith(RUN)) name.substring(RUN.length).let { return "import '$STARTED$it'; import '$ENTRY$it';" }
        if (name.startsWith(STARTED)) return "__kite_module_started(${name.substring(STARTED.length)});"
        inline.remove(name)?.let { return it }
        try {
            return read(name)
        } catch (refusal: KiteScriptException) {
            refusals.add(refusal.message.orEmpty())
            throw refusal
        }
    }

    override fun resolve(specifier: String, referrer: String): String {
        if (specifier.startsWith(PRIVATE)) {
            if (!specifier.startsWith(ENTRY)) return specifier
            entries.getOrNull(specifier.substring(ENTRY.length).toIntOrNull() ?: -1)?.let { return it }
        }
        return resolved.getOrPut(specifier to referrer) { lookUp(specifier, scripts[referrer] ?: WhatwgUrl.parse(referrer)?.href() ?: base) }
    }

    /** "Resolve a module specifier" (HTML, 8.1.5.2). */
    private fun lookUp(specifier: String, from: String): String {
        val url = urlLike(specifier, from)
        val name = url?.href() ?: specifier
        for ((prefix, names) in scopes) {
            if (prefix == from || prefix.endsWith("/") && from.startsWith(prefix)) match(name, url, names)?.let { return it }
        }
        match(name, url, imports)?.let { return it }
        return url?.href() ?: throw KiteScriptException(
            "Failed to resolve module specifier \"$specifier\". Relative references must start with either \"/\", \"./\", or \"../\".",
        )
    }

    /** "Resolve an imports match" of [name] in [names], which has the longer names first. */
    private fun match(name: String, url: WhatwgUrl?, names: Map<String, String?>): String? {
        for ((key, address) in names) {
            val isPrefix = key != name
            if (isPrefix && !(key.endsWith("/") && name.startsWith(key) && (url == null || url.isSpecial || url.scheme == BOOK_SCHEME))) continue
            if (address == null) throw KiteScriptException("Failed to resolve module specifier \"$name\": the import map has no address for \"$key\".")
            if (!isPrefix) return address
            val at = WhatwgUrl.parse(name.substring(key.length), address)?.href()
            if (at == null || !at.startsWith(address)) {
                throw KiteScriptException("Failed to resolve module specifier \"$name\": it leaves \"$address\", where the import map puts \"$key\".")
            }
            return at
        }
        return null
    }

    /**
     * Adds the import map [parsed], the value of its JSON, behind what the maps before it say (HTML,
     * 8.1.5.3 and 8.1.5.4). Answers why it is none, or null. An entry that is not right is left out.
     */
    fun addImportMap(parsed: Any?): String? {
        if (parsed !is Map<*, *>) return "Failed to parse import map: the top level must be an object."
        val names = parsed["imports"] ?: if ("imports" in parsed) NOT_A_MAP else emptyMap<Any?, Any?>()
        if (names !is Map<*, *>) return "Failed to parse import map: \"imports\" must be an object."
        val scoped = parsed["scopes"] ?: if ("scopes" in parsed) NOT_A_MAP else emptyMap<Any?, Any?>()
        if (scoped !is Map<*, *>) return "Failed to parse import map: \"scopes\" must be an object."
        if (scoped.values.any { it !is Map<*, *> }) return "Failed to parse import map: each value of \"scopes\" must be an object."
        val merged = scopes.toMutableMap()
        for ((prefix, inner) in scoped) {
            val at = WhatwgUrl.parse(prefix.toString(), base)?.href() ?: continue
            merged[at] = longestFirst(namesOf(inner as Map<*, *>) + merged[at].orEmpty())
        }
        imports = longestFirst(namesOf(names) + imports)
        scopes = longestFirst(merged)
        return null
    }

    /** "Sort and normalize a module specifier map", without the sorting. */
    private fun namesOf(map: Map<*, *>): Map<String, String?> {
        val out = HashMap<String, String?>()
        for ((key, value) in map) {
            val name = key.toString().ifEmpty { null } ?: continue
            val address = (value as? String)?.let { urlLike(it, base) }?.href()
            out[urlLike(name, base)?.href() ?: name] = address?.takeIf { !name.endsWith("/") || it.endsWith("/") }
        }
        return out
    }

    /** In descending order of code units, so that a name comes before those it starts with. */
    private fun <T> longestFirst(map: Map<String, T>): Map<String, T> {
        val out = LinkedHashMap<String, T>()
        for (key in map.keys.sortedDescending()) out[key] = map.getValue(key)
        return out
    }

    /** "Resolve a URL-like module specifier": a path is one only when it starts with a slash or a dot. */
    private fun urlLike(specifier: String, from: String): WhatwgUrl? =
        if (specifier.startsWith("/") || specifier.startsWith("./") || specifier.startsWith("../")) WhatwgUrl.parse(specifier, from)
        else WhatwgUrl.parse(specifier)

    companion object {
        /** The scheme of a book's origin. Its URLs have a hierarchy, as those of a special scheme do. */
        private const val BOOK_SCHEME = "epub"
        private const val NOT_A_MAP = ""

        /** The names of the modules that run a script element, which [entry] numbers. */
        private const val PRIVATE = "kite-module:"
        const val RUN: String = PRIVATE + "run/"
        private const val STARTED = PRIVATE + "started/"
        private const val ENTRY = PRIVATE + "entry/"
    }
}
