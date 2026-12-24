package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.toPlainDecimal
import kotlin.reflect.KProperty

/**
 * The metadata of a comic to write, for [CbzBuilder.metadata] and [CbzEditor.metadata]. It has the
 * fields that [CbzMetadata] reads, with the same names:
 *
 * ```kotlin
 * metadata {
 *     title = "The Storm"
 *     number = "3"
 *     writers += "A. Writer"
 *     manga = CbzManga.YesAndRightToLeft
 * }
 * ```
 *
 * In an editor each field starts with what the comic says. A field that nobody sets stays as it is
 * in the file, also when its value is not one that the schema allows. Null, an empty text or an
 * empty list takes a field out.
 *
 * ComicInfo separates the names in a list with commas and has no way to write a comma inside one,
 * so a name with a comma throws [IllegalArgumentException]. The page count is not here: it always
 * comes from the pages.
 */
public class CbzMetadataBuilder internal constructor(fields: Map<String, String>) {

    /** The values as the file writes them, by lowercase element name. */
    internal val fields: MutableMap<String, String> = LinkedHashMap(fields)

    public var title: String? by TextField("title")
    public var series: String? by TextField("series")

    /** The number of the issue in [series]. A string, because "0.5" and "1a" are numbers of real issues. */
    public var number: String? by TextField("number")

    /** How many issues the series has. */
    public var count: Int? by IntField("count", 0..Int.MAX_VALUE)

    /** The volume of the series, which some publishers count and others name by its year. */
    public var volume: Int? by IntField("volume", 0..Int.MAX_VALUE)

    /** Another series that this issue is part of, such as a crossover. */
    public var alternateSeries: String? by TextField("alternateseries")

    /** The number in [alternateSeries]. */
    public var alternateNumber: String? by TextField("alternatenumber")

    /** How many issues [alternateSeries] has. */
    public var alternateCount: Int? by IntField("alternatecount", 0..Int.MAX_VALUE)
    public var summary: String? by TextField("summary")

    /** Free text, where a program often says that it wrote the file. */
    public var notes: String? by TextField("notes")

    /** The year of release. */
    public var year: Int? by IntField("year", 1..9999)

    /** The month of release, from 1 to 12. */
    public var month: Int? by IntField("month", 1..12)

    /** The day of release, from 1 to 31. */
    public var day: Int? by IntField("day", 1..31)
    public var writers: List<String> by NamesField("writer")
    public var pencillers: List<String> by NamesField("penciller")
    public var inkers: List<String> by NamesField("inker")
    public var colorists: List<String> by NamesField("colorist")
    public var letterers: List<String> by NamesField("letterer")
    public var coverArtists: List<String> by NamesField("coverartist")
    public var editors: List<String> by NamesField("editor")

    /** The translators. A field of the 2.1 draft, which a validator for 2.0 refuses. */
    public var translators: List<String> by NamesField("translator")
    public var publisher: String? by TextField("publisher")

    /** The label of [publisher] that the comic appeared under. */
    public var imprint: String? by TextField("imprint")
    public var genres: List<String> by NamesField("genre")

    /** Free keywords. A field of the 2.1 draft, which a validator for 2.0 refuses. */
    public var tags: List<String> by NamesField("tags")

    /**
     * Web addresses about the comic. The field separates them with spaces, so an address must
     * write a space as `%20`.
     */
    public var web: List<String>
        get() = ComicFields.words(fields["web"])
        set(value) {
            if (value == web) return
            for (address in value) {
                require(address.isNotEmpty() && address.none { it.isWhitespace() }) {
                    "The web address \"$address\" is empty or has white space in it. Write a space as %20"
                }
            }
            put("web", value.joinToString(" "))
        }

    /** The language as a BCP 47 tag, such as `en` or `pt-BR`. */
    public var language: String? by TextField("languageiso")

    /** The kind of publication, such as `Trade Paperback` or `Web`. */
    public var format: String? by TextField("format")

    /** Whether the comic is in black and white, or null when that is not known. */
    public var blackAndWhite: Boolean?
        get() = ComicFields.yesNo(fields["blackandwhite"])
        set(value) { if (value != blackAndWhite) put("blackandwhite", value?.let { if (it) "Yes" else "No" }) }

    /** Whether the comic is a manga. [CbzManga.YesAndRightToLeft] makes a viewer turn the pages the other way. */
    public var manga: CbzManga?
        get() = ComicFields.manga(fields["manga"])
        set(value) { if (value != manga) put("manga", value?.name) }
    public var characters: List<String> by NamesField("characters")
    public var teams: List<String> by NamesField("teams")
    public var locations: List<String> by NamesField("locations")

    /** Who scanned the comic, and how. */
    public var scanInformation: String? by TextField("scaninformation")

    /** The story arcs or reading lists that this issue belongs to. */
    public var storyArcs: List<String> by NamesField("storyarc")

    /**
     * The place of this issue in each of [storyArcs], in the same order. A field of the 2.1 draft,
     * which a validator for 2.0 refuses.
     */
    public var storyArcNumbers: List<String> by NamesField("storyarcnumber")

    /** The groups that the series belongs to. */
    public var seriesGroups: List<String> by NamesField("seriesgroup")
    public var ageRating: CbzAgeRating?
        get() = ComicFields.ageRating(fields["agerating"])
        set(value) { if (value != ageRating) put("agerating", value?.label) }

    /** What readers think of the comic, from 0 to 5. It is rounded to one digit after the point, which is what the 2.1 draft allows. */
    public var communityRating: Double?
        get() = ComicFields.rating(fields["communityrating"])
        set(value) {
            if (value == communityRating) return
            require(value == null || value in 0.0..5.0) { "A community rating is from 0 to 5, not $value" }
            put("communityrating", value?.toPlainDecimal(1))
        }

    /** The one character or team that the issue is about most. */
    public var mainCharacterOrTeam: String? by TextField("maincharacterorteam")
    public var review: String? by TextField("review")

    /** The number under the bar code, such as an ISBN or an EAN. A field of the 2.1 draft, which a validator for 2.0 refuses. */
    public var gtin: String? by TextField("gtin")

    internal fun put(key: String, value: String?) {
        // The reader trims a value and reads an empty one as absent, so neither is written.
        val text = value?.trim()
        if (text.isNullOrEmpty()) fields.remove(key) else fields[key] = text
    }
}

// A value that reads as it did before is not set, so that the file keeps its own way to write it.

private class TextField(private val key: String) {
    operator fun getValue(owner: CbzMetadataBuilder, property: KProperty<*>): String? = owner.fields[key]
    operator fun setValue(owner: CbzMetadataBuilder, property: KProperty<*>, value: String?) = owner.put(key, value)
}

private class IntField(private val key: String, private val allowed: IntRange) {
    operator fun getValue(owner: CbzMetadataBuilder, property: KProperty<*>): Int? = ComicFields.int(owner.fields[key])?.takeIf { it in allowed }
    operator fun setValue(owner: CbzMetadataBuilder, property: KProperty<*>, value: Int?) {
        if (value == getValue(owner, property)) return
        require(value == null || value in allowed) {
            if (allowed.last == Int.MAX_VALUE) "$key cannot be negative, and is $value" else "$key is from ${allowed.first} to ${allowed.last}, not $value"
        }
        owner.put(key, value?.toString())
    }
}

private class NamesField(private val key: String) {
    operator fun getValue(owner: CbzMetadataBuilder, property: KProperty<*>): List<String> = ComicFields.names(owner.fields[key])
    operator fun setValue(owner: CbzMetadataBuilder, property: KProperty<*>, value: List<String>) {
        if (value == getValue(owner, property)) return
        for (name in value) {
            require(name.isNotBlank()) { "A name in the list $key is empty" }
            require(',' !in name) { "\"$name\" has a comma, which ComicInfo reads as the end of a name. Add each name on its own, or write it without the comma" }
        }
        owner.put(key, value.joinToString(", ") { it.trim() })
    }
}

/**
 * What ComicInfo says about one page, for [CbzEditor.pageMetadata]. It starts with what the page
 * has now. What nobody sets stays as it is, and null takes a value out.
 */
public class CbzPageMetadataBuilder internal constructor(private val current: (String) -> String?) {

    internal val changes: MutableMap<String, String?> = LinkedHashMap()

    private fun get(name: String): String? = if (name in changes) changes[name] else current(name)

    /** What the page is. A page of several types, which the schema allows, reads as the first and is set to one. */
    public var type: CbzPageType?
        get() = ComicFields.pageTypes(get(PAGE_TYPE)).firstOrNull()
        set(value) { if (value != type) changes[PAGE_TYPE] = value?.name }

    /** Whether the image is two pages side by side. */
    public var doublePage: Boolean
        get() = get(PAGE_DOUBLE).let { it == "1" || it.equals("true", ignoreCase = true) }
        set(value) { if (value != doublePage) changes[PAGE_DOUBLE] = if (value) "true" else null }

    /** The entry that the page has in the outline of the comic. */
    public var bookmark: String?
        get() = get(PAGE_BOOKMARK)?.takeIf { it.isNotBlank() }
        set(value) { if (value != bookmark) changes[PAGE_BOOKMARK] = value?.takeIf { it.isNotBlank() } }

    /** A free text that a program uses to know the page again. */
    public var key: String?
        get() = get(PAGE_KEY)?.takeIf { it.isNotBlank() }
        set(value) { if (value != key) changes[PAGE_KEY] = value?.takeIf { it.isNotBlank() } }
}

// The attributes of a Page record.
internal const val PAGE_IMAGE = "Image"
internal const val PAGE_TYPE = "Type"
internal const val PAGE_DOUBLE = "DoublePage"
internal const val PAGE_SIZE = "ImageSize"
internal const val PAGE_KEY = "Key"
internal const val PAGE_BOOKMARK = "Bookmark"
internal const val PAGE_WIDTH = "ImageWidth"
internal const val PAGE_HEIGHT = "ImageHeight"
