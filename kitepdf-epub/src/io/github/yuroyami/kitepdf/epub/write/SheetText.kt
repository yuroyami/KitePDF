package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.text.TextEncoding

/**
 * The text of a style sheet to change and write back in the encoding that it came in. A sheet that
 * is no UTF-8 has one character for each byte in [text], so what nobody changes keeps its bytes,
 * whatever they mean, and an `@charset` stays true. What an edit puts in is ASCII. UTF-16 becomes
 * UTF-8, which an `@charset` cannot contradict (CSS Syntax 3, 3.2).
 */
internal class SheetText(private val source: ByteArray) {

    private val whole: String? = if (TextEncoding.sniff(source).startsWith("UTF-16")) TextEncoding.decode(source)
        else try { source.decodeToString(throwOnInvalidSequence = true) } catch (_: CharacterCodingException) { null }

    val text: String = whole ?: CharArray(source.size) { (source[it].toInt() and 0xFF).toChar() }.concatToString()

    /** What [url], a URL that stands in [text], says to a reader. */
    fun urlOf(url: String): String =
        if (whole != null || url.all { it.code < 0x80 }) url else TextEncoding.decode(bytesOf(url), CHARSET.find(text)?.groupValues?.get(1))

    /** The sheet with the text [now]. */
    fun write(now: String): ByteArray = if (whole != null) now.encodeToByteArray() else bytesOf(now)

    private fun bytesOf(s: String) = ByteArray(s.length) { s[it].code.toByte() }

    private companion object {
        /** CSS Syntax 3, 3.2: the rule counts only at the very start and in this form. */
        val CHARSET = Regex("^@charset \"([^\"]*)\";")
    }
}
