package io.github.yuroyami.kitepdf.core.font

/**
 * The vertical presentation forms of Unicode, from MuPDF's table for a substitute font in
 * writing mode 1. A host face draws them in a column, where the text is the horizontal code
 * point, which extraction keeps: in a PDF, a CID such as Adobe-Japan1 7911 selects the vertical
 * form of its character (ISO 32000-1, 9.7.3, and Adobe TN 5078; #471), and in a book the
 * upright characters of vertical text take theirs (CSS Writing Modes 3, 5.1.1; #1144).
 */
public object VerticalForms {

    /** The code point of the vertical presentation form of [codePoint], or null when it has none. */
    public fun of(codePoint: Int): Int? = if (codePoint < 0x10000) FORMS[codePoint.toChar()]?.code else null

    /** [glyphs] with the text of each one replaced by its vertical presentation form, where it has one. */
    public fun of(glyphs: List<TextGlyph>): List<TextGlyph> {
        if (glyphs.none { g -> g.text.any { it in FORMS } }) return glyphs
        return glyphs.map { g ->
            if (g.text.none { it in FORMS }) g
            else g.copy(text = CharArray(g.text.length) { i -> FORMS[g.text[i]] ?: g.text[i] }.concatToString())
        }
    }

    private val FORMS: Map<Char, Char> = mapOf(
        '!' to '︕', '(' to '︵', ')' to '︶', ',' to '︐', ':' to '︓', ';' to '︔',
        '?' to '︖', '[' to '﹇', ']' to '﹈', '_' to '︳', '{' to '︷', '}' to '︸',
        '–' to '︲', '—' to '︱', '‥' to '︰', '…' to '︙',
        '、' to '︑', '。' to '︒', '〈' to '︿', '〉' to '﹀',
        '《' to '︽', '》' to '︾', '「' to '﹁', '」' to '﹂',
        '『' to '﹃', '』' to '﹄', '【' to '︻', '】' to '︼',
        '〔' to '︹', '〕' to '︺', '〖' to '︗', '〗' to '︘',
        'ー' to '︱',
        '！' to '︕', '（' to '︵', '）' to '︶', '，' to '︐',
        '－' to '︱', '：' to '︓', '；' to '︔', '？' to '︖',
        '［' to '﹇', '］' to '﹈', '＿' to '︳', '｛' to '︷', '｝' to '︸',
    )
}
