package io.github.yuroyami.kitepdf.core.text

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock

/**
 * Finds the words of a text that puts no space between them (#1137). Thai, Lao, Khmer and Burmese
 * need a word list or a trained model for it (Unicode Standard Annex #14, class SA), which KitePDF
 * does not carry. An app registers one with [WordBreakers.register], such as the ICU of its platform:
 *
 * ```kotlin
 * WordBreakers.register({ text ->
 *     val words = java.text.BreakIterator.getWordInstance(java.util.Locale("th")).apply { setText(text) }
 *     generateSequence(words.next()) { words.next() }.takeWhile { it != java.text.BreakIterator.DONE }.toList()
 * }, WordScript.Thai)
 * ```
 */
public fun interface WordBreaker {
    /**
     * The indices into [text] at which one word ends and the next one starts. [text] is a run of one
     * script with no space in it. Its own start and end may be in the list or not. The call can come
     * from any thread.
     */
    public fun boundaries(text: String): List<Int>
}

/** The scripts that write words without spaces, for which a [WordBreaker] finds them. */
public enum class WordScript(internal val first: Char, internal val last: Char) {
    Thai('\u0E01', '\u0E7F'),
    Lao('\u0E81', '\u0EFF'),
    Khmer('\u1780', '\u17FF'),
    Myanmar('\u1000', '\u109F'),
}

/**
 * The [WordBreaker] of each script (#1137). The EPUB layout and shaped PDF paragraphs end a line at
 * the words it finds, and [io.github.yuroyami.kitepdf.core.KiteStructuredText.words] gives them one
 * by one. Without a breaker a phrase stays whole, and one too long for its line breaks between two
 * syllables.
 */
public object WordBreakers {

    private val lock = KiteLock()
    private var registered: Map<WordScript, WordBreaker> = emptyMap()

    /**
     * Uses [breaker] for the [scripts], all of them by default, in place of the one before it. Null
     * takes it away again. Register before you open a document, since a laid out page stays as it is.
     */
    public fun register(breaker: WordBreaker?, vararg scripts: WordScript) {
        val named = if (scripts.isEmpty()) WordScript.entries else scripts.asList()
        lock.withLock {
            val next = LinkedHashMap(registered)
            for (script in named) if (breaker == null) next.remove(script) else next[script] = breaker
            registered = next
        }
    }

    /**
     * The indices of [text] where a registered breaker starts a new word inside a run of its script,
     * in order. None stands before a mark or a sign that belongs to the text before it.
     */
    public fun wordStarts(text: String): List<Int> {
        if (text.none { it in FIRST_LETTER..LAST_LETTER }) return emptyList()
        val breakers = lock.withLock { registered }
        if (breakers.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        forEachRun(text) { script, from, to ->
            val breaker = breakers[script] ?: return@forEachRun
            // A breaker of an app that fails on a text leaves the phrase whole.
            val found = runCatching { breaker.boundaries(text.substring(from, to)) }.getOrDefault(emptyList())
            for (b in found.toSet().sorted()) if (b in 1 until to - from && !clings(text[from + b])) out += from + b
        }
        return out
    }

    /**
     * For a [text] with a phrase of these scripts, whether a line may break before each character when
     * no breaker is there: not inside a syllable, as far as the spelling shows one. Outside the
     * phrases every place is free. Null when the text has no such phrase.
     */
    public fun syllableStarts(text: String): BooleanArray? {
        if (text.none { it in FIRST_LETTER..LAST_LETTER }) return null
        var out: BooleanArray? = null
        forEachRun(text) { script, from, to ->
            val free = out ?: BooleanArray(text.length) { true }.also { out = it }
            for (i in from + 1 until to) free[i] = when (script) {
                WordScript.Thai -> startsThai(text, i, from, to, 0)
                WordScript.Lao -> startsThai(text, i, from, to, LAO_SHIFT)
                WordScript.Khmer -> startsKhmer(text, i, to)
                WordScript.Myanmar -> startsMyanmar(text, i, to)
            }
        }
        return out
    }

    private inline fun forEachRun(text: String, run: (WordScript, Int, Int) -> Unit) {
        var i = 0
        while (i < text.length) {
            val script = scriptOf(text[i])
            if (script == null) { i++; continue }
            var end = i + 1
            while (end < text.length && (text[end] in script.first..script.last || text[end] == '\u200D' || text[end] == '\u200C')) end++
            run(script, i, end)
            i = end
        }
    }

    private fun scriptOf(c: Char): WordScript? =
        if (c !in FIRST_LETTER..LAST_LETTER) null else WordScript.entries.firstOrNull { c in it.first..it.last }

    /** A mark, or a sign that ends a word: a repetition sign, an abbreviation sign, a full stop. */
    private fun clings(c: Char): Boolean =
        c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.COMBINING_SPACING_MARK ||
            c in "\u0E2F\u0E46\u0E5A\u0E5B\u0EAF\u0EC6\u17D4\u17D5\u17D6\u17D7\u17DA\u104A\u104B" || c == '\u200C' || c == '\u200D'

    /**
     * Thai, and Lao, whose block has the same letters [shift] code points on. A syllable starts at a
     * vowel that is written before its consonant, after a vowel that takes no final consonant, and at a
     * consonant that has a vowel or a tone of its own. The second letter of an initial cluster and a
     * consonant that may be the final one of the syllable before it start none.
     */
    private fun startsThai(text: String, i: Int, from: Int, to: Int, shift: Int): Boolean {
        fun at(k: Int): Int = if (k in from until to) text[k].code - shift else 0
        fun consonant(c: Int) = c in 0x0E01..0x0E2E || (shift != 0 && c in 0x0E5C..0x0E5D)
        fun leading(c: Int) = c in 0x0E40..0x0E44
        if (clings(text[i])) return false
        val c = at(i)
        val before = at(i - 1)
        if (leading(before)) return false // its consonant follows
        if (leading(c)) return true
        if (!consonant(c) || silent(::at, i) || closesVowel(::at, i)) return false
        if (before == 0x0E30 || before == 0x0E33) return true // sara a and sara am end a syllable
        // Mai han-akat, and the Lao vowel o, take a final consonant.
        if (before == 0x0E31 || (shift != 0 && before == 0x0E3B)) return false
        if (consonant(before)) {
            if ((c == 0x0E23 || c == 0x0E25 || c == 0x0E27) && before in CLUSTER_FIRST) return false
            if (before == 0x0E2B && c in LED_BY_HO) return false
            // Such as the consonants of a word that starts with a vowel written before both.
            if (leading(at(i - 2))) return false
        }
        if (c in NEVER_FINAL) return true
        // A silent ho before the consonant that has the vowel starts the syllable for both.
        var k = if (c == 0x0E2B && at(i + 1) in LED_BY_HO) i + 2 else i + 1
        if (at(k) == 0x0E3C || at(k) == 0x0E3D) k++ // a Lao subjoined letter
        var tone = false
        while (at(k) in 0x0E48..0x0E4B) { k++; tone = true }
        return when (at(k)) {
            0x0E30, 0x0E31, 0x0E32, 0x0E33 -> true
            // A vowel under the sign of a silent letter is silent with it.
            in 0x0E34..0x0E39, 0x0E47, 0x0E3B -> at(k + 1) != 0x0E4C
            0x0E4C -> false
            else -> tone
        }
    }

    /** Whether a thanthakhat silences the consonant at [i], alone or with the vowel sign on it. */
    private inline fun silent(at: (Int) -> Int, i: Int): Boolean = at(if (at(i + 1) in 0x0E34..0x0E39) i + 2 else i + 1) == 0x0E4C

    /** Whether the letter at [i] is a part of the vowel of its syllable: the last one of เ◌ียะ, ◌ัวะ and เ◌อะ before their sara a. */
    private inline fun closesVowel(at: (Int) -> Int, i: Int): Boolean {
        if (at(i + 1) != 0x0E30) return false
        var k = i - 1
        while (at(k) in 0x0E48..0x0E4B) k-- // the tone of the syllable
        return when (at(i)) {
            0x0E22 -> at(k) == 0x0E35
            0x0E27 -> at(k) == 0x0E31
            // One or two consonants stand between the parts of the vowel.
            0x0E2D -> at(k) in 0x0E01..0x0E2E && (at(k - 1) == 0x0E40 || (at(k - 1) in 0x0E01..0x0E2E && at(k - 2) == 0x0E40))
            else -> false
        }
    }

    /**
     * Khmer: a syllable starts at a consonant or an independent vowel that has a vowel sign of its own.
     * One that has only a subscript may start a syllable or be the end of the one before it, as in
     * មិត្ត, and the spelling does not show which.
     */
    private fun startsKhmer(text: String, i: Int, to: Int): Boolean {
        if (text[i] !in '\u1780'..'\u17B3' || text[i - 1] == KHMER_COENG) return false
        var k = i + 1
        while (k < to) k += when (text[k]) {
            KHMER_COENG -> 2 // and the letter that it puts below
            in '\u17C9'..'\u17CA' -> 1 // a sign that changes the series of the consonant
            else -> break
        }
        return k < to && text[k] in '\u17B6'..'\u17C8'
    }

    /** Burmese: a syllable starts at each letter that is not stacked and not a final one, which the asat marks. */
    private fun startsMyanmar(text: String, i: Int, to: Int): Boolean {
        if (text[i] !in '\u1000'..'\u102A' && text[i] != '\u103F') return false
        if (text[i - 1] == MYANMAR_VIRAMA) return false
        var k = i + 1
        while (k < to && text[k] == '\u1037') k++
        return !(k < to && (text[k] == '\u103A' || text[k] == MYANMAR_VIRAMA))
    }

    private const val FIRST_LETTER = '\u0E01'
    private const val LAST_LETTER = '\u17FF'
    private const val LAO_SHIFT = 0x80
    private const val KHMER_COENG = '\u17D2'
    private const val MYANMAR_VIRAMA = '\u1039'

    /** The consonants that a ro, lo or wo can follow at the start of a syllable. */
    private val CLUSTER_FIRST = setOf(
        0x0E01, 0x0E02, 0x0E04, 0x0E06, 0x0E08, 0x0E0B, 0x0E14, 0x0E15, 0x0E17, 0x0E18, 0x0E1A, 0x0E1B, 0x0E1C, 0x0E1E, 0x0E1F,
        0x0E28, 0x0E2A, 0x0E2B,
    )

    /** Cho ching, pho phueng, fo fa and ho nok huk, which end no syllable. */
    private val NEVER_FINAL = setOf(0x0E09, 0x0E1C, 0x0E1D, 0x0E2E)

    /** The consonants whose tone a silent ho before them sets. */
    private val LED_BY_HO = setOf(0x0E07, 0x0E0D, 0x0E19, 0x0E21, 0x0E22, 0x0E23, 0x0E25, 0x0E27)
}
