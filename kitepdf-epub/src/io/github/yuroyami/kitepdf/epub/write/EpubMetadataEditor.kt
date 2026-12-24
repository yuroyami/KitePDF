package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.epub.EpubAccessibility
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.EpubIdentifier
import io.github.yuroyami.kitepdf.epub.EpubSeries

/**
 * What a book says about itself, for [EpubBuilder.metadata] and [EpubEditor.metadata].
 *
 * ```kotlin
 * metadata {
 *     title = "The Kite"
 *     creators += EpubContributor("Ada Writer", role = "aut", sortName = "Writer, Ada")
 *     series = EpubSeries("Winds", position = 2.0)
 * }
 * ```
 *
 * In an editor each field starts with what the book has, and a field that nobody sets stays as it
 * is in the file. A null or an empty list takes the field out. A value is plain text; a reading
 * system folds the white space in it (EPUB 3.3, 5.5).
 */
public class EpubMetadataEditor internal constructor() {

    /** The title. A book must have one. */
    public var title: String? = null

    /** The language of [title] as a BCP 47 tag, when it is not that of the book. */
    public var titleLanguage: String? = null

    /** Whether [title] reads right to left. Null leaves it to its characters. */
    public var titleRightToLeft: Boolean? = null

    /** [title] as a list sorts it, such as `Kite, The`. */
    public var titleSortName: String? = null

    /** [title] in other scripts, by language tag. EPUB 2 has no place for them. */
    public var alternateTitles: Map<String, String> = emptyMap()

    /** A second line under [title]. In an EPUB 2 book, which has no word for it, it is a second title. */
    public var subtitle: String? = null

    /** The languages of the text as BCP 47 tags, the main one first. A book must have one. */
    public var languages: List<String> = emptyList()

    /** The main one of [languages]. Setting it keeps the others. */
    public var language: String?
        get() = languages.firstOrNull()
        set(value) { languages = listOfNotNull(value) + languages.drop(1).filter { it != value } }

    /** Who made the book, in the order to show them. */
    public var creators: List<EpubContributor> = emptyList()

    /** Who helped, such as a translator or an editor. */
    public var contributors: List<EpubContributor> = emptyList()

    /**
     * The unique identifier. A new book without one gets a UUID made from its content, so the same
     * content gives the same one. The key of obfuscated fonts comes from it, so the fonts are
     * written again when it changes.
     */
    public var identifier: String? = null

    /** The identifiers besides [identifier], such as an ISBN. */
    public var identifiers: List<EpubIdentifier> = emptyList()

    /** The publisher. */
    public var publisher: String? = null

    /** The date of publication, as `2026`, `2026-12` or `2026-12-24`. */
    public var published: String? = null

    /** What the book is about. Where the file has HTML here, it reads as its text. */
    public var description: String? = null

    /** The subjects, such as `Fiction`. */
    public var subjects: List<String> = emptyList()

    /** The statement of rights. */
    public var rights: String? = null

    /** The work that the book comes from, such as the ISBN of the print edition. */
    public var source: String? = null

    /** The series and the number in it. */
    public var series: EpubSeries? = null

    /** What the book says about its accessibility. [accessibility] with a block changes a part of it. */
    public var accessibility: EpubAccessibility = EpubAccessibility()

    /** Whether the caller gave [modified], for one who gives the time that the book had already. */
    internal var modifiedGiven = false

    /**
     * When the book was changed last, in seconds since 1970 UTC, which EPUB 3 requires. Without it,
     * the time of the save is written. Set it for a build that gives the same bytes each time.
     */
    public var modified: Long? = null
        set(value) { field = value; modifiedGiven = value != null }

    /** Changes a part of [accessibility]. */
    public fun accessibility(block: EpubAccessibilityEditor.() -> Unit) {
        accessibility = EpubAccessibilityEditor(accessibility).apply(block).build()
    }

    /** The other `meta` values of the package, by property. */
    internal val others = LinkedHashMap<String, String>()

    /** The prefixes to declare, with their URLs. */
    internal val prefixes = LinkedHashMap<String, String>()

    /**
     * The value of any other `meta` of the package, such as `schema:genre`, or null when it has none.
     * In an EPUB 2 book, [property] is the `name`.
     */
    public fun meta(property: String): String? = others[property]

    /**
     * Sets any other `meta` of the package, or takes it out with a null [value]. A prefix that EPUB
     * does not reserve needs [prefix].
     *
     * @throws IllegalArgumentException when [property] has a field of its own here.
     */
    public fun meta(property: String, value: String?) {
        require(property.isNotBlank() && property.none { it.isWhitespace() }) { "'$property' is not a property" }
        require(property !in PackageMetadata.OWN_PROPERTIES) { "$property has a field of its own" }
        if (value.isNullOrBlank()) others.remove(property) else others[property] = value
    }

    /** Declares [name] as the prefix of the vocabulary at [url], for the properties of [meta]. */
    public fun prefix(name: String, url: String) {
        require(name.isNotEmpty() && name != "_" && name.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }) { "'$name' is not a prefix" }
        require(url.isNotBlank() && url.none { it.isWhitespace() }) { "'$url' is not a URL" }
        prefixes[name] = url
    }
}

/** The fields of [EpubAccessibility], to change in [EpubMetadataEditor.accessibility]. */
public class EpubAccessibilityEditor internal constructor(from: EpubAccessibility) {
    /** The senses the content needs, such as `textual` and `visual`. */
    public var accessModes: List<String> = from.accessModes

    /** The sets of senses that are enough, such as `textual`. */
    public var sufficientAccessModes: List<String> = from.sufficientAccessModes

    /** Such as `tableOfContents`, `alternativeText` or `readingOrder`. */
    public var features: List<String> = from.features

    /** Such as `flashing`, or `none`. */
    public var hazards: List<String> = from.hazards

    /** A description for people. */
    public var summary: String? = from.summary

    /** Such as `EPUB Accessibility 1.1 - WCAG 2.2 Level AA`. */
    public var conformsTo: List<String> = from.conformsTo

    /** Who checked that the book conforms. */
    public var certifiedBy: String? = from.certifiedBy

    internal fun build() = EpubAccessibility(accessModes, sufficientAccessModes, features, hazards, summary, conformsTo, certifiedBy)
}
