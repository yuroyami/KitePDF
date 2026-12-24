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

    /**
     * How much text the references of one document may stand for, all its elements together. Each
     * element holds its own custom properties, so a bound on one value alone still lets a page of
     * many elements fill the memory. A value past the budget is no value. The value of an ordinary
     * property is read and dropped, so it takes only what it has past [FREE], for the time it costs.
     */
    class Budget(private var left: Int = MAX_DOCUMENT) {
        /** Whether [chars] more characters fit. */
        fun holds(chars: Int): Boolean = chars <= left

        /** Takes [chars], or all that is left. Returns whether they fit. */
        fun take(chars: Int): Boolean {
            val fits = chars <= left
            left = if (fits) left - chars else 0
            return fits
        }
    }

    /** The characters of a [Budget]. */
    const val MAX_DOCUMENT = 4 * 1024 * 1024

    /** The characters that the value of an ordinary property may have without taking from the budget. */
    const val FREE = 1024

    /** How deep references and fallbacks may nest, for the stack of a secondary thread on Apple platforms (#451). */
    private const val MAX_NESTING = 32

    fun isCustom(property: String): Boolean = property.startsWith("--")

    /** Whether [value] may hold a `var()` reference. */
    fun hasReference(value: String): Boolean = value.contains("var(", ignoreCase = true)

    /** The custom properties of an element that declares [declared], in cascade order, under a parent with [inherited]. */
    fun of(inherited: Map<String, String>, declared: List<Pair<String, String>>, budget: Budget): Map<String, String> {
        val own = LinkedHashMap<String, String>()
        for ((name, value) in declared) if (isCustom(name)) own[name] = value
        if (own.isEmpty()) return inherited
        val resolver = Resolver(inherited, own, budget)
        val out = LinkedHashMap(inherited)
        for (name in own.keys) {
            val value = resolver.valueOf(name, 0)
            if (value == null) out.remove(name) else out[name] = value
        }
        return out
    }

    /** [value] with each `var()` replaced from [properties], or null when one has no value and no fallback. */
    fun substitute(value: String, properties: Map<String, String>, budget: Budget): String? =
        if (!hasReference(value)) value else replace(value, 0, budget, FREE) { name, _ -> properties[name] }

    /** Resolves the properties an element declares, [own], against each other. */
    private class Resolver(private val inherited: Map<String, String>, private val own: Map<String, String>, private val budget: Budget) {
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
                    val replaced = replace(raw, depth, budget, 0, ::valueOf)
                    open.removeAt(open.lastIndex)
                    replaced.takeIf { name !in cyclic }
                }
            }
            done[name] = value
            return value
        }
    }

    /**
     * [value] with its references replaced by [valueOf], which takes a name and a depth, or null when
     * it has no value. What the result has past [free] characters comes out of [budget].
     */
    private fun replace(value: String, depth: Int, budget: Budget, free: Int, valueOf: (String, Int) -> String?): String? {
        if (depth >= MAX_NESTING || !budget.holds(1 - free)) return null
        val out = StringBuilder(value.length)
        // A value that comes to nothing took its time too, so it counts as one that holds.
        fun end(text: CharSequence?): String? = if (budget.take((out.length - free).coerceAtLeast(0))) text?.toString() else null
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
                    val text = reference(value.substring(i + 4, close), depth, budget, free, valueOf) ?: return end(null)
                    // What stands beside a reference is another token, never more of the same one.
                    if (out.isNotEmpty() && text.isNotEmpty() && isNameChar(out.last()) && isNameChar(text[0])) out.append(' ')
                    // Text that does not fit is not even copied, so a spent budget ends the work too.
                    val length = out.length + text.length
                    if (length > MAX_VALUE) return end(null)
                    if (!budget.holds(length - free)) { budget.take(length - free); return null }
                    out.append(text)
                    i = close + 1
                    if (i < value.length && out.isNotEmpty() && isNameChar(out.last()) && (isNameChar(value[i]) || value[i] == '%')) out.append(' ')
                }
                else -> { out.append(c); i++ }
            }
            if (out.length > MAX_VALUE) return end(null)
        }
        return end(out)
    }

    /** What a `var()` with the arguments [args] stands for: its property's value, else its fallback, else null. */
    private fun reference(args: String, depth: Int, budget: Budget, free: Int, valueOf: (String, Int) -> String?): String? {
        val comma = args.indexOf(',')
        val name = (if (comma < 0) args else args.substring(0, comma)).trim()
        if (!isCustom(name) || !name.all(::isNameChar)) return null
        val value = valueOf(name, depth + 1)
        // The fallback is read even when it is not used, because a cycle through it counts (2.3).
        val fallback = if (comma < 0) null else replace(args.substring(comma + 1), depth + 1, budget, free, valueOf)?.trim()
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
