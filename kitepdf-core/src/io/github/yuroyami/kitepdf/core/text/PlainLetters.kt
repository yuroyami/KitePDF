package io.github.yuroyami.kitepdf.core.text

import io.github.yuroyami.kitepdf.core.KiteRawApi

/**
 * [text] with the letters themselves in place of the forms that they take on a page: those of Arabic
 * (U+FB50 to U+FBFF and U+FE70 to U+FEFC) and those of vertical text, as the compatibility mappings of
 * Unicode have them. A font can call its glyphs by these forms, and nobody types them in a search. So
 * the files that KitePDF writes say `lam` and `alef` for the ligature of the two (#1412).
 */
@KiteRawApi
public fun plainLetters(text: String): String {
    if (text.none { it in '\uFB50'..'\uFBFF' || it in '\uFE10'..'\uFEFC' }) return text
    return buildString(text.length + 4) { for (c in text) append(LETTERS[c] ?: c) }
}

/** The first form of a run, the letters, and how many forms in a row are theirs: isolated, final, initial, medial. */
private const val ARABIC =
    "FB50 0671.2 067B.4 067E.4 0680.4 067A.4 067F.4 0679.4 06A4.4 06A6.4 0684.4 0683.4 0686.4 0687.4 068D.2 068C.2 068E.2 " +
        "0688.2 0698.2 0691.2 06A9.4 06AF.4 06B3.4 06B1.4 06BA.2 06BB.4 06C0.2 06C1.4 06BE.4 06D2.2 06D3.2;" +
        "FBD3 06AD.4 06C7.2 06C6.2 06C8.2 0677.1 06CB.2 06C5.2 06C9.2 06D0.4 0649.2 06260627.2 062606D5.2 06260648.2 " +
        "062606C7.2 062606C6.2 062606C8.2 062606D0.3 06260649.3 06CC.4;" +
        "FE76 064E.2 064F.2 0650.2 0651.2 0652.2 0621.1 0622.2 0623.2 0624.2 0625.2 0626.4 0627.2 0628.4 0629.2 062A.4 " +
        "062B.4 062C.4 062D.4 062E.4 062F.2 0630.2 0631.2 0632.2 0633.4 0634.4 0635.4 0636.4 0637.4 0638.4 0639.4 063A.4 " +
        "0641.4 0642.4 0643.4 0644.4 0645.4 0646.4 0647.4 0648.2 0649.2 064A.4 06440622.2 06440623.2 06440625.2 06440627.2"

private val LETTERS: Map<Char, String> by lazy {
    val out = HashMap<Char, String>()
    for (block in ARABIC.split(';')) {
        val runs = block.split(' ')
        var form = runs[0].toInt(16)
        for (run in runs.drop(1)) {
            val letters = run.substringBefore('.').chunked(4) { it.toString().toInt(16).toChar() }.toCharArray().concatToString()
            repeat(run.substringAfter('.').toInt()) { out[form++.toChar()] = letters }
        }
    }
    // The forms for vertical text.
    fun put(first: Char, letters: String) = letters.forEachIndexed { i, c -> out[first + i] = c.toString() }
    put('\uFE10', ",\u3001\u3002:;!?\u3016\u3017\u2026")
    put('\uFE30', "\u2025\u2014\u2013__(){}\u3014\u3015\u3010\u3011\u300A\u300B\u3008\u3009\u300C\u300D\u300E\u300F")
    put('\uFE47', "[]")
    out
}
