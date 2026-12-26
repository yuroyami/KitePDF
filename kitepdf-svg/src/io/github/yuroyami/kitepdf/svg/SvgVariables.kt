package io.github.yuroyami.kitepdf.svg

/**
 * The custom properties that an element can read with `var()`: its own and those it inherits (CSS
 * Variables 1, 2 and 3; #1345). A property that refers back to itself has no value, and neither has
 * one that grows past [MAX_LENGTH], since each of n properties can hold the one before it twice.
 */
internal class SvgVariables private constructor(
    /** The properties declared here. A null value hides the one that would inherit. */
    private val own: Map<String, String?>,
    private val parent: SvgVariables?,
    private val depth: Int,
) {
    /**
     * How much text the values of many scopes may take together, since one variable can stand for
     * thousands of characters at every element. A value past it is no value.
     */
    class Budget(private var left: Int = MAX_TEXT) {
        fun take(chars: Int): Boolean {
            val fits = chars <= left
            left = if (fits) left - chars else 0
            return fits
        }

        /** Gives back [chars] that were taken for nothing. */
        fun give(chars: Int) { left += chars }
    }

    private operator fun get(name: String): String? {
        var at: SvgVariables? = this
        while (at != null) {
            if (name in at.own) return at.own[name]
            at = at.parent
        }
        return null
    }

    /**
     * These properties with [declared], whose values may use each other, on top. The ones here are shared and not
     * copied, so only what [declared] changes takes memory.
     */
    fun with(declared: Map<String, String>, budget: Budget): SvgVariables {
        if (declared.isEmpty() || depth >= MAX_SCOPES) return this
        val done = HashMap<String, String?>()
        val open = ArrayList<String>()
        val cyclic = HashSet<String>()
        fun valueOf(name: String, nesting: Int): String? {
            val raw = declared[name] ?: return this[name]
            if (name in done) return done[name]
            val again = open.indexOf(name)
            if (again >= 0) { cyclic += open.subList(again, open.size); return null }
            if (nesting > MAX_DEPTH) return null
            // The keywords of every property hold for these too (CSS Variables 1, 2).
            when (raw.lowercase()) {
                "inherit", "unset" -> return this[name]
                "initial" -> return null
            }
            open += name
            val value = substitute(raw, nesting + 1, ::valueOf)
            open.removeAt(open.lastIndex)
            // Each property is worked out once, so doubling ones cost no more than their text.
            return value?.takeIf { name !in cyclic && budget.take(it.length) }.also { done[name] = it }
        }
        val own = HashMap<String, String?>()
        for (name in declared.keys) {
            val value = valueOf(name, 0)
            // A rule for every element gives each of them what its parent has already.
            if (value == this[name]) done[name]?.let { budget.give(it.length) }
            else own[name] = value?.takeIf { budget.take(ENTRY) }
        }
        return if (own.isEmpty()) this else SvgVariables(own, this, depth + 1)
    }

    private val hash = own.hashCode() * 31 + parent.hashCode()

    /** Two scopes with the same properties are the same, so what was measured in one holds in the other. */
    override fun equals(other: Any?): Boolean =
        this === other || (other is SvgVariables && hash == other.hash && own == other.own && parent == other.parent)

    override fun hashCode(): Int = hash

    /** [value] with each `var()` replaced, or null when one has neither a value nor a fallback. */
    fun substitute(value: String): String? = substitute(value, 0) { name, _ -> this[name] }

    companion object {
        val NONE = SvgVariables(emptyMap(), null, 0)

        /** The properties [values], which hold no `var()` any more. */
        fun of(values: Map<String, String>): SvgVariables = SvgVariables(values, null, 0)

        /** The characters of a [Budget]. */
        private const val MAX_TEXT = 4 * 1024 * 1024

        /** What one property of a scope takes beside its text, in characters. */
        private const val ENTRY = 32

        /** How many elements with properties of their own may nest, more than a render goes deep. */
        private const val MAX_SCOPES = 256

        /** The most characters a value grows to. */
        private const val MAX_LENGTH = 16_384

        /** How deep variables may name each other, and fallbacks nest. */
        private const val MAX_DEPTH = 64

        private fun substitute(raw: String, depth: Int, valueOf: (String, Int) -> String?): String? {
            var from = find(raw, 0)
            if (from < 0) return raw
            if (depth > MAX_DEPTH) return null
            val out = StringBuilder()
            var at = 0
            while (from >= 0) {
                out.append(raw, at, from)
                val open = from + "var(".length
                val close = end(raw, open, ')') ?: return null
                val comma = end(raw, open, ',')?.takeIf { it < close }
                val name = raw.substring(open, comma ?: close).trim()
                if (!name.startsWith("--")) return null
                val value = valueOf(name, depth) ?: comma?.let { substitute(raw.substring(it + 1, close).trim(), depth + 1, valueOf) } ?: return null
                out.append(value)
                if (out.length > MAX_LENGTH) return null
                at = close + 1
                from = find(raw, at)
            }
            return out.append(raw, at, raw.length).toString()
        }

        /** Where the next `var(` starts that no longer name ends in. */
        private fun find(s: String, from: Int): Int {
            var i = s.indexOf("var(", from, ignoreCase = true)
            while (i > 0 && (s[i - 1].isLetterOrDigit() || s[i - 1] == '-' || s[i - 1] == '_')) i = s.indexOf("var(", i + 1, ignoreCase = true)
            return i
        }

        /** The first [wanted] from [from] outside strings and nested brackets, or null. */
        private fun end(s: String, from: Int, wanted: Char): Int? {
            var depth = 0
            var quote: Char? = null
            for (i in from until s.length) {
                val c = s[i]
                when {
                    quote != null -> if (c == quote) quote = null
                    c == '"' || c == '\'' -> quote = c
                    c == wanted && depth == 0 -> return i
                    c == '(' -> depth++
                    c == ')' -> if (--depth < 0) return null
                }
            }
            return null
        }
    }
}
