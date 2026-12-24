package io.github.yuroyami.kitepdf.svg

/**
 * The custom properties that an element can read with `var()`: its own and those it inherits (CSS
 * Variables 1, 2 and 3; #1345). A property that refers back to itself has no value, and neither has
 * one that grows past [MAX_LENGTH], since each of n properties can hold the one before it twice.
 */
internal class SvgVariables private constructor(private val values: Map<String, String>) {

    /** These properties with [own], whose values may use each other, on top. */
    fun with(own: Map<String, String>): SvgVariables {
        val out = HashMap(values)
        out -= own.keys
        val pending = HashMap(own)
        val open = ArrayList<String>()
        val cyclic = HashSet<String>()
        fun valueOf(name: String, depth: Int): String? {
            val raw = pending[name] ?: return out[name]
            val again = open.indexOf(name)
            if (again >= 0) { cyclic += open.subList(again, open.size); return null }
            if (depth > MAX_DEPTH) return null
            open += name
            val value = substitute(raw, depth + 1, ::valueOf)
            open.removeAt(open.lastIndex)
            // Each property is worked out once, so doubling ones cost no more than their text.
            pending -= name
            if (value == null || name in cyclic) return null
            out[name] = value
            return value
        }
        for (name in own.keys) valueOf(name, 0)
        return SvgVariables(out)
    }

    /** [value] with each `var()` replaced, or null when one has neither a value nor a fallback. */
    fun substitute(value: String): String? = substitute(value, 0) { name, _ -> values[name] }

    companion object {
        val NONE = SvgVariables(emptyMap())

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
