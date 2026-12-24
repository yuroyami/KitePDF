package io.github.yuroyami.kitepdf.xps

/**
 * The two forms of an XPS package. They hold the same markup and differ in the names of its
 * namespaces and relationships.
 */
public enum class XpsFlavor(internal val namespace: String) {
    /** OpenXPS as ECMA-388 defines it, which Windows opens from Windows 8 on. Its files end in `.oxps`, and never in `.xps` (ECMA-388, annex D). */
    OpenXps("http://schemas.openxps.org/oxps/v1.0"),

    /** The first form, of Microsoft, which Windows has read since Vista. Its files end in `.xps`. */
    Microsoft("http://schemas.microsoft.com/xps/2005/06"),
    ;

    /** The extension of a file, without the dot. */
    public val extension: String get() = if (this == OpenXps) "oxps" else "xps"

    /** The media type of a file. */
    public val mediaType: String get() = if (this == OpenXps) "application/oxps" else "application/vnd.ms-xpsdocument"

    internal fun relationship(kind: String): String = "$namespace/$kind"

    internal val keyNamespace: String get() = "$namespace/resourcedictionary-key"
    internal val structureNamespace: String get() = "$namespace/documentstructure"

    internal val other: XpsFlavor get() = if (this == OpenXps) Microsoft else OpenXps
}

/** The names that both flavours take from OPC (ECMA-376 part 2) and the content types of the parts (ECMA-388, annex D). */
internal object XpsNames {
    const val TYPES = "http://schemas.openxmlformats.org/package/2006/content-types"
    const val RELATIONSHIPS = "http://schemas.openxmlformats.org/package/2006/relationships"
    const val CORE_PROPERTIES = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
    const val REL_CORE_PROPERTIES = "$RELATIONSHIPS/metadata/core-properties"

    /** The relationship is spelt under the office document namespaces as well by older writers, in one case or the other. */
    fun isCoreProperties(type: String?): Boolean = type != null && type.endsWith("/metadata/core-properties", ignoreCase = true)

    const val REL_THUMBNAIL = "$RELATIONSHIPS/metadata/thumbnail"
    const val REL_SIGNATURES = "$RELATIONSHIPS/digital-signature/"

    const val FIXED = "fixedrepresentation"
    const val RESOURCE = "required-resource"
    const val RESTRICTED_FONT = "restricted-font"
    const val PRINT_TICKET = "printticket"
    const val STRUCTURE = "documentstructure"
    const val FRAGMENTS = "storyfragments"

    /** How the types start of the parts that XPS itself defines. */
    const val TYPE_XPS = "application/vnd.ms-package.xps-"
    const val TYPE_RELATIONSHIPS = "application/vnd.openxmlformats-package.relationships+xml"
    const val TYPE_CORE = "application/vnd.openxmlformats-package.core-properties+xml"
    const val TYPE_TICKET = "application/vnd.ms-printing.printticket+xml"
    const val TYPE_FONT = "application/vnd.ms-package.obfuscated-opentype"
    const val TYPE_SIGNATURE = "application/vnd.openxmlformats-package.digital-signature-"
    fun typeOf(kind: String): String = "$TYPE_XPS$kind+xml"
}
