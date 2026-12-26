package io.github.yuroyami.kitepdf.epub.write

/**
 * Changes of a style sheet that leave everything else in it as it is written. Unlike the layout's
 * scanner, it skips comments and strings, since what stands in them is no reference.
 */
internal object CssEdit {

    /** One URL of a sheet: where its token stands, the URL without quotes, and whether an `@import` names it. */
    class Url(val start: Int, val end: Int, val url: String, val isImport: Boolean, val isString: Boolean)

    /** Every URL that [css] names, in order. */
    fun urls(css: String): List<Url> {
        val out = ArrayList<Url>()
        if (!css.contains("url(", ignoreCase = true) && !css.contains("@import", ignoreCase = true)) return out
        var i = 0
        var importing = false
        while (i < css.length) {
            val c = css[i]
            when {
                css.startsWith("/*", i) -> i = css.indexOf("*/", i + 2).let { if (it < 0) css.length else it + 2 }
                c == '\\' -> i += 2
                c == '"' || c == '\'' -> {
                    val end = stringEnd(css, i)
                    if (importing) { out.add(Url(i, end, unescape(css.substring(i + 1, maxOf(i + 1, end - 1))), isImport = true, isString = true)); importing = false }
                    i = end
                }
                c == '@' && css.startsWith("@import", i, ignoreCase = true) && !isNameChar(css.getOrNull(i + 7)) -> { importing = true; i += 7 }
                (c == 'u' || c == 'U') && css.startsWith("url(", i, ignoreCase = true) && !isNameChar(css.getOrNull(i - 1)) -> {
                    var j = i + 4
                    while (j < css.length && css[j].isWhitespace()) j++
                    val quoted = j < css.length && (css[j] == '"' || css[j] == '\'')
                    val close: Int
                    val raw: String
                    if (quoted) {
                        val end = stringEnd(css, j)
                        raw = css.substring(j + 1, maxOf(j + 1, end - 1))
                        close = css.indexOf(')', end)
                    } else {
                        var k = j
                        while (k < css.length && css[k] != ')') k += if (css[k] == '\\') 2 else 1
                        close = if (k < css.length) k else -1
                        raw = if (close < 0) "" else css.substring(j, close).trim()
                    }
                    if (close < 0) return out
                    out.add(Url(i, close + 1, unescape(raw), importing, isString = false))
                    importing = false
                    i = close + 1
                }
                c == ';' || c == '{' -> { importing = false; i++ }
                else -> i++
            }
        }
        return out
    }

    /** [css] with each URL that [map] gives a new value for. Null leaves one as it is. */
    fun rewrite(css: String, map: (Url) -> String?): String {
        var out: StringBuilder? = null
        var copied = 0
        for (u in urls(css)) {
            val to = map(u) ?: continue
            val sb = out ?: StringBuilder(css.length + 32).also { out = it }
            val quoted = u.isString || UNSAFE.containsMatchIn(to) || css.substring(u.start + 4, u.end).trimStart().let { it.startsWith('"') || it.startsWith('\'') }
            sb.append(css, copied, u.start).append(if (u.isString) quote(to) else if (quoted) "url(${quote(to)})" else "url($to)")
            copied = u.end
        }
        return out?.append(css, copied, css.length)?.toString() ?: css
    }

    /**
     * [css] with the format of WOFF2 for each source of an `@font-face` that [packed] accepts. The hint after
     * the URL says what the file is, and a reader skips a source whose format it does not know (CSS Fonts 4, 4.3.1).
     */
    fun asWoff2(css: String, packed: (Url) -> Boolean): String {
        var text = css
        // From the end, so that the places before a change stay right.
        for (u in urls(css).asReversed()) {
            if (u.isImport) continue
            val hint = FORMAT.matchAt(text, u.end) ?: continue
            if (packed(u)) text = text.replaceRange(
                u.end, u.end + hint.value.length,
                " format(\"" + (if (hint.value.contains("variations", ignoreCase = true)) "woff2-variations" else "woff2") + "\")",
            )
        }
        return text
    }

    /**
     * [css] without the URLs that [gone] accepts: an `@import` goes, a source of an `@font-face`
     * goes and the rule with its last one, and any other value becomes `none`.
     */
    fun without(css: String, gone: (Url) -> Boolean): String {
        var text = css
        // From the end, so that the places before a change stay right.
        for (u in urls(css).asReversed()) {
            if (!gone(u)) continue
            text = when {
                u.isImport -> {
                    val start = text.lastIndexOf('@', u.start).coerceAtLeast(0)
                    val end = text.indexOf(';', u.end).let { if (it < 0) text.length else it + 1 }
                    text.removeRange(start, end)
                }
                else -> withoutValue(text, u)
            }
        }
        return text
    }

    private fun withoutValue(css: String, u: Url): String {
        val open = css.lastIndexOf('{', u.start)
        val rule = maxOf(css.lastIndexOf('}', open), css.lastIndexOf(';', open), -1) + 1
        val inFontFace = open >= 0 && css.substring(rule, open).contains("@font-face", ignoreCase = true)
        if (!inFontFace) return css.replaceRange(u.start, u.end, "none")
        val valueStart = maxOf(css.lastIndexOf(':', u.start), css.lastIndexOf(',', u.start)) + 1
        var end = u.end
        while (end < css.length && css[end] != ',' && css[end] != ';' && css[end] != '}') end++
        val first = css[valueStart - 1] == ':'
        val last = end >= css.length || css[end] != ','
        if (first && last) {
            // The only source of this declaration. Another src declaration keeps the rule alive.
            val declaration = maxOf(css.lastIndexOf(';', valueStart), open) + 1
            val without = css.removeRange(declaration, if (end < css.length && css[end] == ';') end + 1 else end)
            val close = without.indexOf('}', declaration).let { if (it < 0) without.length else it }
            if (without.substring(open + 1, close).contains(Regex("\\bsrc\\s*:", RegexOption.IGNORE_CASE))) return without
            val at = without.lastIndexOf('@', open)
            return without.removeRange(at.coerceAtLeast(0), (close + 1).coerceAtMost(without.length))
        }
        return if (first) css.removeRange(valueStart, end + 1) else css.removeRange(valueStart - 1, end)
    }

    private fun stringEnd(css: String, start: Int): Int {
        var i = start + 1
        while (i < css.length) {
            if (css[i] == '\\') { i += 2; continue }
            if (css[i] == css[start]) return i + 1
            // A string ends at a line break, as a damaged one does (CSS Syntax 3, 4.3.5).
            if (css[i] == '\n') return i
            i++
        }
        return css.length
    }

    private fun isNameChar(c: Char?): Boolean = c != null && (c.isLetterOrDigit() || c == '-' || c == '_')

    /** CSS Syntax 3, 4.3.7. */
    private fun unescape(s: String): String {
        if ('\\' !in s) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] != '\\' || i + 1 >= s.length) { out.append(s[i++]); continue }
            i++
            var n = 0
            var code = 0
            while (n < 6 && i < s.length) { val d = s[i].digitToIntOrNull(16) ?: break; code = code * 16 + d; i++; n++ }
            if (n == 0) { if (s[i] != '\n') out.append(s[i]); i++; continue }
            if (i < s.length && s[i].isWhitespace()) i++
            if (code in 1..0xD7FF || code in 0xE000..0xFFFF) out.append(code.toChar())
            else if (code in 0x10000..0x10FFFF) { val v = code - 0x10000; out.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar()) }
        }
        return out.toString()
    }

    private fun quote(url: String): String = "\"" + url.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "") + "\""

    /** One rule or declaration block of a sheet for [clean]. */
    private val FORBIDDEN = setOf("direction", "unicode-bidi")

    /**
     * [css] as a validator takes it, for a sheet that a converter made or a Kindle book carried:
     * whole rules and declarations only. A declaration without a colon or a value goes, a rule
     * without a selector goes, and so do `direction` and `unicode-bidi`, which an EPUB must not set
     * (EPUB 3.3, 6.3.1.1), an `@charset`, and an `@font-face` that names no source.
     */
    fun clean(css: String): String {
        val out = StringBuilder(css.length)
        cleanBlock(removeComments(css), 0, out, topLevel = true)
        return out.toString().trim()
    }

    private fun removeComments(css: String): String {
        val s = css.replace("<!--", "").replace("-->", "").replace("\uFEFF", "")
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) when {
            s.startsWith("/*", i) -> i = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 }
            s[i] == '"' || s[i] == '\'' -> { val e = stringEnd(s, i); out.append(s, i, e); if (s[e - 1] != s[i] || e == i + 1) out.append(s[i]); i = e }
            s[i].code < 0x20 && !s[i].isWhitespace() -> i++
            else -> out.append(s[i++])
        }
        return out.toString()
    }

    /** Where the block that starts at [from] ends, past strings and inner blocks, or the length. */
    private fun scanTo(s: String, from: Int, stops: String): Int {
        var i = from
        var round = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' || c == '\'' -> { i = stringEnd(s, i); continue }
                c == '\\' -> { i += 2; continue }
                c == '(' || c == '[' -> round++
                c == ')' || c == ']' -> if (round > 0) round--
                c in stops && (round == 0 || c == '}' || c == '{') -> return i
            }
            i++
        }
        return s.length
    }

    private fun cleanBlock(s: String, from: Int, out: StringBuilder, topLevel: Boolean): Int {
        var i = from
        while (i < s.length) {
            while (i < s.length && (s[i].isWhitespace() || s[i] == ';')) i++
            if (i >= s.length) break
            if (s[i] == '}') { if (topLevel) { i++; continue } else return i + 1 }
            val stop = scanTo(s, i, "{;}")
            val prelude = s.substring(i, stop).trim()
            if (stop >= s.length) break
            if (s[stop] == ';' || s[stop] == '}') {
                val keep = topLevel && (prelude.startsWith("@import", ignoreCase = true) || prelude.startsWith("@namespace", ignoreCase = true))
                if (keep) out.append(prelude).append(";\n")
                i = if (s[stop] == ';') stop + 1 else stop
                continue
            }
            val name = if (prelude.startsWith("@")) prelude.drop(1).takeWhile { it.isLetterOrDigit() || it == '-' }.lowercase() else null
            if (name == "media" || name == "supports" || name == "layer" || name == "container" || name?.endsWith("keyframes") == true) {
                val inner = StringBuilder()
                i = cleanBlock(s, stop + 1, inner, topLevel = false)
                if (inner.isNotBlank()) out.append(prelude).append(" {\n").append(inner).append("}\n")
                continue
            }
            val declarations = ArrayList<String>()
            i = declarations(s, stop + 1, declarations)
            val selector = name != null || isSelector(prelude)
            if (declarations.isEmpty() || !selector) continue
            if (name == "font-face" && declarations.none { it.startsWith("src:") }) continue
            if (name != null && name !in setOf("font-face", "page")) continue
            out.append(prelude).append(" { ").append(declarations.joinToString("; ")).append(" }\n")
        }
        return i
    }

    /** Reads the declarations up to the end of a block into [into], and gives the place past it. */
    private fun declarations(s: String, from: Int, into: MutableList<String>): Int {
        var i = from
        while (i < s.length) {
            val stop = scanTo(s, i, "{;}")
            declaration(s.substring(i, stop))?.let(into::add)
            if (stop >= s.length) return s.length
            if (s[stop] == '}') return stop + 1
            i = stop + 1
            // A block where a declaration should be: a brace too many. Skip what it holds.
            if (s[stop] == '{') i = scanTo(s, i, "}").let { if (it >= s.length) it else it + 1 }
        }
        return i
    }

    /** One declaration as `name: value`, or null for one that says nothing a validator takes. */
    private fun declaration(raw: String): String? {
        val colon = raw.indexOf(':')
        if (colon <= 0) return null
        val name = raw.substring(0, colon).trim().lowercase()
        val value = raw.substring(colon + 1).trim().replace('\n', ' ').replace('\r', ' ')
        if (value.isEmpty() || name in FORBIDDEN) return null
        if (!NAME.matches(name)) return null
        if (value.count { it == '(' } != value.count { it == ')' } || ':' in value.substringBefore("url(").substringBefore('"').substringBefore('\'') && !value.startsWith("progid")) return null
        if (value.startsWith("progid") || "expression(" in value || value.trimStart('!').isEmpty() || '\\' in value && '"' !in value && '\'' !in value) return null
        if (value.replace(IMPORTANT, "").isBlank()) return null
        if ('!' in value.replace(IMPORTANT, "").replace(STRING, "")) return null
        return "$name: $value"
    }

    /** Whether every part of a `style` attribute has the form of a declaration. */
    fun isStyle(style: String): Boolean {
        val s = COMMENT.replace(style, "")
        var i = 0
        while (i < s.length) {
            val stop = scanTo(s, i, "{;}")
            if (stop < s.length && s[stop] != ';') return false
            val part = s.substring(i, stop)
            if (part.isNotBlank() && !DECLARATION.containsMatchIn(part)) return false
            i = stop + 1
        }
        return true
    }

    /** The declarations of a `style` attribute, cleaned as [clean] does. */
    fun cleanStyle(style: String): String {
        val list = ArrayList<String>()
        declarations(removeComments(style).replace("{", "").replace("}", ""), 0, list)
        return list.joinToString("; ")
    }

    private fun isSelector(s: String): Boolean =
        s.isNotEmpty() && !s.endsWith(',') && !s.startsWith(',') && ",," !in s && s.count { it == '[' } == s.count { it == ']' } &&
            s.count { it == '(' } == s.count { it == ')' } && !BAD_SELECTOR.containsMatchIn(s)

    /** What a URL without quotes cannot hold (CSS Syntax 3, 4.3.6). */
    private val FORMAT = Regex("""\s*format\([^)]*\)""", RegexOption.IGNORE_CASE)
    private val UNSAFE = Regex("[\\s\"'()\\\\]|^$")
    private val COMMENT = Regex("""/\*[\s\S]*?\*/""")
    private val DECLARATION = Regex("""^\s*-{0,2}[a-zA-Z_][\w-]*\s*:\s*\S""")
    private val NAME = Regex("-{0,2}[a-z_][a-z0-9_-]*")
    private val IMPORTANT = Regex("""!\s*important\s*$""", RegexOption.IGNORE_CASE)
    private val STRING = Regex(""""[^"]*"|'[^']*'""")
    private val BAD_SELECTOR = Regex("""[.#]\s|[.#]\d|[.#]$|[;{}!%&$?]|^\d|\\$""")
}
