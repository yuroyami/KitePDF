package io.github.yuroyami.kitepdf.epub.css

/**
 * Custom properties and `var()` (CSS Custom Properties for Cascading Variables 1; #1180).
 *
 * An element's custom properties are those of its parent under the ones it declares, each with its
 * own `var()` references replaced (2.2). A property that is part of a cycle, that names a missing
 * property with no fallback, or whose value grows past [MAX_VALUE] holds no value, as if no rule
 * had declared it (2.3 and 3.1).
 */
internal object CustomProperties {

    /**
     * The most characters a value may have once its references are replaced, so a list of
     * properties that each hold the last one twice stops before it fills the memory (3.3).
     */
    const val MAX_VALUE = 64 * 1024

    /** How deep references and fallbacks may nest, for the stack of a secondary thread on Apple platforms (#451). */
    private const val MAX_NESTING = 32

    fun isCustom(property: String): Boolean = property.startsWith("--")

    /** Whether [value] may hold a `var()` reference. */
    fun hasReference(value: String): Boolean = value.contains("var(", ignoreCase = true)

    /** The custom properties of an element that declares [declared], in cascade order, under a parent with [inherited]. */
    fun of(inherited: Map<String, String>, declared: List<Pair<String, String>>): Map<String, String> {
        val own = LinkedHashMap<String, String>()
        for ((name, value) in declared) if (isCustom(name)) own[name] = value
        if (own.isEmpty()) return inherited
        val resolver = Resolver(inherited, own)
        val out = LinkedHashMap(inherited)
        for (name in own.keys) {
            val value = resolver.valueOf(name, 0)
            if (value == null) out.remove(name) else out[name] = value
        }
        return out
    }

    /** [value] with each `var()` replaced from [properties], or null when one has no value and no fallback. */
    fun substitute(value: String, properties: Map<String, String>): String? =
        if (!hasReference(value)) value else replace(value, 0) { name, _ -> properties[name] }

    /** Resolves the properties an element declares, [own], against each other. */
    private class Resolver(private val inherited: Map<String, String>, private val own: Map<String, String>) {
        private val done = HashMap<String, String?>()
        private val open = ArrayList<String>()
        private val cyclic = HashSet<String>()

        fun valueOf(name: String, depth: Int): String? {
            val raw = own[name] ?: return inherited[name]
            if (name in done) return done[name]
            val at = open.indexOf(name)
            if (at >= 0) {
                // Every property from its first use to here refers to itself, whatever its fallbacks say.
                for (k in at until open.size) cyclic += open[k]
                return null
            }
            val value = when (raw.lowercase()) {
                "initial" -> null
                "inherit", "unset", "revert", "revert-layer" -> inherited[name]
                else -> if (!hasReference(raw)) raw else {
                    open += name
                    val replaced = replace(raw, depth, ::valueOf)
                    open.removeAt(open.lastIndex)
                    replaced.takeIf { name !in cyclic }
                }
            }
            done[name] = value
            return value
        }
    }

    /** [value] with its references replaced by [valueOf], which takes a name and a depth, or null when it has no value. */
    private fun replace(value: String, depth: Int, valueOf: (String, Int) -> String?): String? {
        if (depth >= MAX_NESTING) return null
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                c == '"' || c == '\'' -> {
                    val end = stringEnd(value, i)
                    out.append(value, i, end)
                    i = end
                }
                c == '\\' && i + 1 < value.length -> { out.append(c).append(value[i + 1]); i += 2 }
                value.startsWith("var(", i, ignoreCase = true) && (i == 0 || !isNameChar(value[i - 1])) -> {
                    val close = closing(value, i + 3)
                    val text = reference(value.substring(i + 4, close), depth, valueOf) ?: return null
                    // What stands beside a reference is another token, never more of the same one.
                    if (out.isNotEmpty() && text.isNotEmpty() && isNameChar(out.last()) && isNameChar(text[0])) out.append(' ')
                    out.append(text)
                    i = close + 1
                    if (i < value.length && out.isNotEmpty() && isNameChar(out.last()) && (isNameChar(value[i]) || value[i] == '%')) out.append(' ')
                }
                else -> { out.append(c); i++ }
            }
            if (out.length > MAX_VALUE) return null
        }
        return out.toString()
    }

    /** What a `var()` with the arguments [args] stands for: its property's value, else its fallback, else null. */
    private fun reference(args: String, depth: Int, valueOf: (String, Int) -> String?): String? {
        val comma = args.indexOf(',')
        val name = (if (comma < 0) args else args.substring(0, comma)).trim()
        if (!isCustom(name) || !name.all(::isNameChar)) return null
        val value = valueOf(name, depth + 1)
        // The fallback is read even when it is not used, because a cycle through it counts (2.3).
        val fallback = if (comma < 0) null else replace(args.substring(comma + 1), depth + 1, valueOf)?.trim()
        return value ?: fallback
    }

    private fun isNameChar(c: Char): Boolean = c.isLetterOrDigit() || c == '-' || c == '_' || c.code >= 0x80

    /** The index past the string that starts at [from]. */
    private fun stringEnd(s: String, from: Int): Int {
        var i = from + 1
        while (i < s.length && s[i] != s[from]) i += if (s[i] == '\\') 2 else 1
        return minOf(i + 1, s.length)
    }

    /** The index of the `)` that closes the `(` at [open], or the end of [s], which closes it too. */
    private fun closing(s: String, open: Int): Int {
        var depth = 0
        var i = open
        while (i < s.length) {
            when (s[i]) {
                '"', '\'' -> { i = stringEnd(s, i); continue }
                '\\' -> i++
                '(' -> depth++
                ')' -> if (--depth == 0) return i
            }
            i++
        }
        return s.length
    }
}
