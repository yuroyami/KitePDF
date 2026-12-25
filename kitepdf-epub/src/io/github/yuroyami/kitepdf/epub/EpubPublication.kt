package io.github.yuroyami.kitepdf.epub

/**
 * A person or an organization that had a part in a book: a `dc:creator` or a `dc:contributor` with
 * what the package says about it (EPUB 3.3, D.3; OPF 2.0.1, 2.2.2).
 *
 * @property name the name as a reader shows it, such as `Ada Writer`.
 * @property roles what they did, as codes of the MARC relators, such as `aut` for an author, `ill`
 *   for an illustrator, `trl` for a translator and `nrt` for a narrator.
 * @property sortName the name as a list sorts it, such as `Writer, Ada`, or null.
 * @property language the language of [name], as a BCP 47 tag, or null when the package does not say.
 * @property rightToLeft whether [name] reads right to left, or null when the package does not say.
 * @property alternateNames the name in other scripts, by language tag. EPUB 2 has no place for them.
 */
public class EpubContributor(
    public val name: String,
    public val roles: List<String>,
    public val sortName: String? = null,
    public val language: String? = null,
    public val rightToLeft: Boolean? = null,
    public val alternateNames: Map<String, String> = emptyMap(),
) {
    /** A contributor with one [role], or with none. */
    public constructor(
        name: String,
        role: String? = null,
        sortName: String? = null,
        language: String? = null,
        rightToLeft: Boolean? = null,
        alternateNames: Map<String, String> = emptyMap(),
    ) : this(name, listOfNotNull(role), sortName, language, rightToLeft, alternateNames)

    /** The first of [roles], or null when the package gives none. */
    public val role: String? get() = roles.firstOrNull()

    override fun equals(other: Any?): Boolean = other is EpubContributor && name == other.name && roles == other.roles &&
        sortName == other.sortName && language == other.language && rightToLeft == other.rightToLeft && alternateNames == other.alternateNames

    override fun hashCode(): Int = name.hashCode() * 31 + roles.hashCode()

    override fun toString(): String = if (roles.isEmpty()) name else "$name (${roles.joinToString()})"
}

/**
 * An identifier of a book besides its unique one: a `dc:identifier`.
 *
 * @property value the identifier as the package writes it, such as `9780000000002` or `urn:isbn:9780000000002`.
 * @property scheme what kind it is, such as `ISBN`, `DOI` or `UUID`, or null when nothing tells.
 */
public class EpubIdentifier(public val value: String, public val scheme: String? = null) {
    override fun equals(other: Any?): Boolean = other is EpubIdentifier && value == other.value && scheme == other.scheme
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = if (scheme == null) value else "$scheme $value"
}

/**
 * The series that a book is part of: `belongs-to-collection` of EPUB 3 (D.3.9), or the
 * `calibre:series` that EPUB 2 books carry.
 *
 * @property name the name of the series.
 * @property position the number of the book in it, which can be a fraction such as 1.5, or null.
 */
public class EpubSeries(public val name: String, public val position: Double? = null) {
    override fun equals(other: Any?): Boolean = other is EpubSeries && name == other.name && position == other.position
    override fun hashCode(): Int = name.hashCode()
    override fun toString(): String = if (position == null) name else "$name, $position"
}

/**
 * What a book says about its accessibility: the discovery and conformance metadata of EPUB
 * Accessibility 1.1 (2.2 and 4).
 *
 * @property accessModes the senses the content needs: `textual`, `visual`, `auditory`, `tactile`.
 * @property sufficientAccessModes the sets of senses that are enough to read all of it, each a list
 *   with commas, such as `textual` or `textual,visual`.
 * @property features such as `tableOfContents`, `alternativeText` or `pageNavigation`.
 * @property hazards such as `flashing`, or `none`.
 * @property summary a description for people, or null.
 * @property conformsTo the standards that the book meets, such as `EPUB Accessibility 1.1 - WCAG 2.2 Level AA`.
 * @property certifiedBy who checked that, or null.
 */
public class EpubAccessibility(
    public val accessModes: List<String> = emptyList(),
    public val sufficientAccessModes: List<String> = emptyList(),
    public val features: List<String> = emptyList(),
    public val hazards: List<String> = emptyList(),
    public val summary: String? = null,
    public val conformsTo: List<String> = emptyList(),
    public val certifiedBy: String? = null,
) {
    override fun equals(other: Any?): Boolean = other is EpubAccessibility && accessModes == other.accessModes &&
        sufficientAccessModes == other.sufficientAccessModes && features == other.features && hazards == other.hazards &&
        summary == other.summary && conformsTo == other.conformsTo && certifiedBy == other.certifiedBy

    override fun hashCode(): Int = features.hashCode() * 31 + (summary?.hashCode() ?: 0)

    override fun toString(): String = "EpubAccessibility(features=$features, hazards=$hazards, conformsTo=$conformsTo)"
}

/**
 * A place that the publisher names, such as the cover or the start of the text: an entry of the
 * `landmarks` navigation, or of the `guide` of an EPUB 2 book (EPUB 3.3, 7.4.4; OPF 2.0.1, 2.6; #1219).
 *
 * @property type the `epub:type`, such as `cover`, `toc` or `bodymatter`. The types that a `guide`
 *   calls by another name have the EPUB 3 name here, so `text` reads as `bodymatter`.
 * @property label the text for a reader.
 * @property href the zip path of the document, as [EpubDocument.pageOf] and [EpubDocument.bookmarkOf]
 *   take it, without [fragment], or null for an entry without a link.
 * @property spineIndex the chapter, or -1 when the target is not one.
 * @property fragment the id of the element in it, or null.
 */
public class EpubLandmark internal constructor(
    public val type: String,
    public val label: String,
    public val href: String?,
    public val spineIndex: Int,
    public val fragment: String?,
)
