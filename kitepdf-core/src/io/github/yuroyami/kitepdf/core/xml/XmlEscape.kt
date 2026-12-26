package io.github.yuroyami.kitepdf.core.xml

/** The characters and names of XML 1.0, for what writes markup. */
public object XmlEscape {

    /**
     * [text] as element content: `&`, `<` and `>` become references, and so does a carriage return,
     * which a parser would otherwise read as a line feed (2.11). A character that XML 1.0 cannot
     * hold in any form, such as U+0000 or half of a surrogate pair, is left out (2.2).
     */
    public fun text(text: String): String = escape(text) { c ->
        when (c) {
            '&' -> "&amp;"
            '<' -> "&lt;"
            '>' -> "&gt;"
            '\r' -> "&#13;"
            else -> null
        }
    }

    /**
     * [value] as an attribute value for either kind of quote. A tab and a line break become
     * references too, because a parser turns the characters themselves into spaces (3.3.3).
     */
    public fun attribute(value: String): String = escape(value) { c ->
        when (c) {
            '&' -> "&amp;"
            '<' -> "&lt;"
            '>' -> "&gt;"
            '"' -> "&quot;"
            '\'' -> "&#39;"
            '\t' -> "&#9;"
            '\n' -> "&#10;"
            '\r' -> "&#13;"
            else -> null
        }
    }

    /** Whether [name] is a name of XML 1.0 with at most one prefix, as Namespaces in XML 1.0 asks for (4). */
    public fun isName(name: String): Boolean {
        val colon = name.indexOf(':')
        if (colon < 0) return isPart(name)
        return isPart(name.substring(0, colon)) && isPart(name.substring(colon + 1))
    }

    private fun isPart(s: String): Boolean = s.isNotEmpty() && isStart(s[0]) && s.all(::isNameCharacter)

    /** 2.3, NameStartChar without the colon. A surrogate stands for a character from U+10000 to U+EFFFF. */
    private fun isStart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c == '_' ||
        c in '\u00C0'..'\u00D6' || c in '\u00D8'..'\u00F6' || c in '\u00F8'..'\u02FF' || c in '\u0370'..'\u037D' ||
        c in '\u037F'..'\u1FFF' || c in '\u200C'..'\u200D' || c in '\u2070'..'\u218F' || c in '\u2C00'..'\u2FEF' ||
        c in '\u3001'..'\uD7FF' || c in '\uD800'..'\uDFFF' || c in '\uF900'..'\uFDCF' || c in '\uFDF0'..'\uFFFD'

    /** 2.3, NameChar without the colon. */
    internal fun isNameCharacter(c: Char): Boolean = isStart(c) || c == '-' || c == '.' || c in '0'..'9' || c == '\u00B7' ||
        c in '\u0300'..'\u036F' || c in '\u203F'..'\u2040'

    private inline fun escape(s: String, reference: (Char) -> String?): String {
        var out: StringBuilder? = null
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val pair = c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
            val replacement = when {
                pair -> null
                c.isSurrogate() || c == '\uFFFE' || c == '\uFFFF' || (c < ' ' && c != '\t' && c != '\n' && c != '\r') -> ""
                else -> reference(c)
            }
            if (replacement != null && out == null) out = StringBuilder(s.length + 16).append(s, 0, i)
            if (out != null) {
                if (replacement != null) out.append(replacement) else {
                    out.append(c)
                    if (pair) out.append(s[i + 1])
                }
            }
            i += if (pair) 2 else 1
        }
        return out?.toString() ?: s
    }
}
