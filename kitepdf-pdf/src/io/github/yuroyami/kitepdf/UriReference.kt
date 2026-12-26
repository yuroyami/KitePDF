package io.github.yuroyami.kitepdf

/**
 * An address split as RFC 3986, 3 splits it. [UriReference.resolve] joins a relative one to a base (5.2),
 * for the links of a document whose catalog has a `/URI /Base` (ISO 32000-1, 12.6.4.7, Table 207; #1162).
 */
internal class UriReference private constructor(
    private val scheme: String?,
    private val authority: String?,
    private val path: String,
    private val query: String?,
    private val fragment: String?,
) {
    /** The address of this reference seen from [base] (RFC 3986, 5.2.2). */
    private fun from(base: UriReference): UriReference = when {
        scheme != null -> this
        authority != null -> UriReference(base.scheme, authority, withoutDots(path), query, fragment)
        path.isEmpty() -> UriReference(base.scheme, base.authority, base.path, query ?: base.query, fragment)
        path.startsWith('/') -> UriReference(base.scheme, base.authority, withoutDots(path), query, fragment)
        else -> {
            val folder = if (base.authority != null && base.path.isEmpty()) "/" else base.path.substring(0, base.path.lastIndexOf('/') + 1)
            UriReference(base.scheme, base.authority, withoutDots(folder + path), query, fragment)
        }
    }

    override fun toString(): String = buildString {
        if (scheme != null) append(scheme).append(':')
        if (authority != null) append("//").append(authority)
        append(path)
        if (query != null) append('?').append(query)
        if (fragment != null) append('#').append(fragment)
    }

    companion object {

        /** [address] seen from [base], or [address] as it is when [base] is no absolute address itself. */
        fun resolve(address: String, base: String): String {
            val from = parse(base.trim())
            val to = parse(address)
            // A base like "mailto:" has no path to be relative to.
            if (from.scheme == null || (from.authority == null && !from.path.startsWith('/')) || to.scheme != null) return address
            return to.from(from).toString()
        }

        private fun parse(text: String): UriReference {
            val (beforeFragment, fragment) = cut(text, '#')
            val (beforeQuery, query) = cut(beforeFragment, '?')
            val colon = beforeQuery.indexOf(':')
            val named = colon > 0 && beforeQuery[0].isAsciiLetter() &&
                (1 until colon).all { beforeQuery[it].let { c -> c.isAsciiLetter() || c in '0'..'9' || c == '+' || c == '-' || c == '.' } }
            val scheme = if (named) beforeQuery.substring(0, colon) else null
            val rest = if (named) beforeQuery.substring(colon + 1) else beforeQuery
            if (!rest.startsWith("//")) return UriReference(scheme, null, rest, query, fragment)
            val end = rest.indexOf('/', 2).let { if (it < 0) rest.length else it }
            return UriReference(scheme, rest.substring(2, end), rest.substring(end), query, fragment)
        }

        private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

        private fun cut(text: String, at: Char): Pair<String, String?> {
            val i = text.indexOf(at)
            return if (i < 0) text to null else text.substring(0, i) to text.substring(i + 1)
        }

        /** [path] without its `.` and `..` segments (RFC 3986, 5.2.4). */
        private fun withoutDots(path: String): String {
            val rooted = path.startsWith('/')
            val segments = path.removePrefix("/").split('/')
            val out = ArrayList<String>()
            for ((i, segment) in segments.withIndex()) {
                val last = i == segments.lastIndex
                when (segment) {
                    "." -> if (last) out += ""
                    ".." -> { out.removeLastOrNull(); if (last) out += "" }
                    else -> out += segment
                }
            }
            return (if (rooted) "/" else "") + out.joinToString("/")
        }
    }
}
