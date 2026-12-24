package io.github.yuroyami.kitepdf.core.parser

/*
 * Any value of a dictionary or an array may be an indirect reference (ISO 32000-1, 7.3.10). A cast of
 * the raw value reads such a one as absent, so these resolve first. A reference to a missing object is absent.
 */

private fun PdfObject.resolvedOrNull(refs: IndirectResolver): PdfObject? =
    if (this is PdfReference) runCatching { resolve(refs) }.getOrNull()?.takeIf { it != PdfNull } else this

internal fun PdfDictionary.nameAt(key: String, refs: IndirectResolver): String? = (this[key]?.resolvedOrNull(refs) as? PdfName)?.value

internal fun PdfDictionary.intAt(key: String, refs: IndirectResolver): Long? = this[key]?.resolvedOrNull(refs)?.asLongOrNull()

/** The array at [key] with its own elements resolved, those of an array inside it too when [deep]. */
internal fun PdfDictionary.arrayAt(key: String, refs: IndirectResolver, deep: Boolean = false): PdfArray? =
    (this[key]?.resolvedOrNull(refs) as? PdfArray)?.withResolvedItems(refs, deep)

private fun PdfArray.withResolvedItems(refs: IndirectResolver, deep: Boolean): PdfArray {
    if (none { it is PdfReference || deep && it is PdfArray }) return this
    return PdfArray(
        map { item ->
            val value = item.resolvedOrNull(refs) ?: PdfNull
            if (deep && value is PdfArray) value.withResolvedItems(refs, deep = false) else value
        },
    )
}
