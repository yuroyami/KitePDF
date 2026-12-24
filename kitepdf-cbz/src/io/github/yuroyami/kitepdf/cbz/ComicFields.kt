package io.github.yuroyami.kitepdf.cbz

/** Whether a comic is a manga, as ComicInfo says it. */
public enum class CbzManga {
    Unknown,
    No,

    /** A manga that reads from left to right, as a translation can. */
    Yes,

    /** A manga that reads from right to left. A viewer turns its pages the other way. */
    YesAndRightToLeft,
}

/** What a page of a comic is, as the `Type` of its ComicInfo record says it. */
public enum class CbzPageType {
    FrontCover,

    /** A second cover inside the comic. */
    InnerCover,

    /** A summary of the issues before. */
    Roundup,

    /** Part of the story, which a page without a type is too. */
    Story,
    Advertisement,
    Editorial,

    /** Letters of readers. */
    Letters,

    /** A look at another comic. */
    Preview,
    BackCover,

    /** Anything that no other type names. */
    Other,

    /** A page that a reader should not show, though its image is still in the archive. */
    Deleted,
}

/** The age ratings of ComicInfo. [label] is how the file writes one. */
public enum class CbzAgeRating(public val label: String) {
    Unknown("Unknown"),
    AdultsOnly18Plus("Adults Only 18+"),
    EarlyChildhood("Early Childhood"),
    Everyone("Everyone"),
    Everyone10Plus("Everyone 10+"),
    G("G"),
    KidsToAdults("Kids to Adults"),
    M("M"),
    MA15Plus("MA15+"),
    Mature17Plus("Mature 17+"),
    PG("PG"),
    R18Plus("R18+"),
    RatingPending("Rating Pending"),
    Teen("Teen"),
    X18Plus("X18+"),
}

/** The values of ComicInfo as types, for the reader and for the writer. A value that is not of its type is null. */
internal object ComicFields {

    /**
     * The elements of `ComicInfo` in the order of the 2.1 draft. The schema makes them a sequence,
     * so an element in another place fails validation. The draft only adds elements to 2.0, which
     * makes this the order of 2.0 too.
     */
    val ORDER: List<String> = listOf(
        "Title", "Series", "Number", "Count", "Volume", "AlternateSeries", "AlternateNumber", "AlternateCount", "Summary", "Notes",
        "Year", "Month", "Day", "Writer", "Penciller", "Inker", "Colorist", "Letterer", "CoverArtist", "Editor", "Translator",
        "Publisher", "Imprint", "Genre", "Tags", "Web", "PageCount", "LanguageISO", "Format", "BlackAndWhite", "Manga", "Characters",
        "Teams", "Locations", "ScanInformation", "StoryArc", "StoryArcNumber", "SeriesGroup", "AgeRating", "Pages", "CommunityRating",
        "MainCharacterOrTeam", "Review", "GTIN",
    )

    fun int(raw: String?): Int? = raw?.trim()?.toIntOrNull()?.takeIf { it >= 0 }

    fun names(raw: String?): List<String> = raw?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    fun words(raw: String?): List<String> = raw?.split(' ', '\t', '\r', '\n')?.filter { it.isNotEmpty() } ?: emptyList()

    fun rating(raw: String?): Double? = raw?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..5.0 }

    fun yesNo(raw: String?): Boolean? = when (raw?.lowercase()) {
        "yes" -> true
        "no" -> false
        else -> null
    }

    fun manga(raw: String?): CbzManga? = raw?.let { v -> CbzManga.entries.firstOrNull { it.name.equals(v, ignoreCase = true) } }

    fun ageRating(raw: String?): CbzAgeRating? = raw?.let { v -> CbzAgeRating.entries.firstOrNull { it.label.equals(v, ignoreCase = true) } }

    fun pageTypes(raw: String?): List<CbzPageType> =
        words(raw).mapNotNull { v -> CbzPageType.entries.firstOrNull { it.name.equals(v, ignoreCase = true) } }
}
