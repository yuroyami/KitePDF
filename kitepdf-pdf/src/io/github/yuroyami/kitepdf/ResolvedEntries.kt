package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.filters.FilterChain
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString

/*
 * Any value of a dictionary may be an indirect reference (ISO 32000-1, 7.3.10). macOS writes each
 * string of /Info as an object of its own, and a cast of the raw value read all of them as absent
 * (#1164). These reads resolve first; a reference to a missing object is absent.
 */

/** The value at [key], resolved, or null when it is absent, the null object or unreadable. */
internal fun PdfDictionary.resolved(key: String, refs: IndirectResolver): PdfObject? =
    this[key]?.let { raw -> missingAsNull { raw.resolve(refs) } }?.takeIf { it != PdfNull }

internal fun PdfDictionary.getText(key: String, refs: IndirectResolver): String? = (resolved(key, refs) as? PdfString)?.asText()

internal fun PdfDictionary.getInt(key: String, refs: IndirectResolver): Long? = resolved(key, refs)?.asLongOrNull()

internal fun PdfDictionary.getName(key: String, refs: IndirectResolver): String? = (resolved(key, refs) as? PdfName)?.value

internal fun PdfDictionary.getBoolean(key: String, refs: IndirectResolver): Boolean? = (resolved(key, refs) as? PdfBoolean)?.value

/**
 * The text of a field value: a text string, or since PDF 1.5 a stream whose bytes are one (ISO
 * 32000-1, 7.9.3 and 12.7.4.3). Null for any other object, and with a warning for a stream that does
 * not decode, so the other fields of the form stay (#1165).
 */
internal fun fieldTextOf(value: PdfObject?): String? = when (value) {
    is PdfString -> value.asText()
    is PdfStream -> try {
        PdfString(FilterChain.decode(value)).asText()
    } catch (e: Exception) {
        kiteWarn { "form: a value in a stream cannot be decoded: ${e.message}" }
        null
    }
    else -> null
}
