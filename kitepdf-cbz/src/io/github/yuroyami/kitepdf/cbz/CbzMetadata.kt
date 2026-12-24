package io.github.yuroyami.kitepdf.cbz

import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode

/**
 * What `ComicInfo.xml` says about a comic: the fields of ComicInfo 2.0 and of the 2.1 draft of the
 * Anansi Project, each as its type. A field that the file leaves out, or whose value is not of its
 * type, is null or an empty list. `-1`, which the schema uses for a number that is not known, is
 * null too.
 *
 * [fields] retains every declared scalar field under its lowercase XML name, including fields a
 * newer schema adds, exactly as the file has it.
 * https://anansi-project.github.io/docs/comicinfo/schemas/v2.1
 */
public class CbzMetadata internal constructor(
    public val fields: Map<String, String>,
    public val pages: List<CbzPageMetadata>,
) {
    public val title: String? get() = fields["title"]
    public val series: String? get() = fields["series"]
    /** Issue numbers are strings: values such as "0.5" and "1a" are valid. */
    public val number: String? get() = fields["number"]
    /** How many issues the series has. */
    public val count: Int? get() = ComicFields.int(fields["count"])
    /** The volume of the series, which some publishers count and others name by its year. */
    public val volume: Int? get() = ComicFields.int(fields["volume"])
    /** Another series that this issue is part of, such as a crossover. */
    public val alternateSeries: String? get() = fields["alternateseries"]
    /** The number in [alternateSeries], a string as [number] is. */
    public val alternateNumber: String? get() = fields["alternatenumber"]
    /** How many issues [alternateSeries] has. */
    public val alternateCount: Int? get() = ComicFields.int(fields["alternatecount"])
    public val summary: String? get() = fields["summary"]
    /** Free text, where a program often says that it wrote the file. */
    public val notes: String? get() = fields["notes"]
    /** The year of release. */
    public val year: Int? get() = ComicFields.int(fields["year"])
    /** The month of release, from 1 to 12. */
    public val month: Int? get() = ComicFields.int(fields["month"])?.takeIf { it in 1..12 }
    /** The day of release, from 1 to 31. */
    public val day: Int? get() = ComicFields.int(fields["day"])?.takeIf { it in 1..31 }
    public val writers: List<String> get() = ComicFields.names(fields["writer"])
    public val pencillers: List<String> get() = ComicFields.names(fields["penciller"])
    public val inkers: List<String> get() = ComicFields.names(fields["inker"])
    public val colorists: List<String> get() = ComicFields.names(fields["colorist"])
    public val letterers: List<String> get() = ComicFields.names(fields["letterer"])
    public val coverArtists: List<String> get() = ComicFields.names(fields["coverartist"])
    public val editors: List<String> get() = ComicFields.names(fields["editor"])
    /** The translators, a field of the 2.1 draft. */
    public val translators: List<String> get() = ComicFields.names(fields["translator"])
    public val publisher: String? get() = fields["publisher"]
    /** The label of [publisher] that the comic appeared under. */
    public val imprint: String? get() = fields["imprint"]
    public val genres: List<String> get() = ComicFields.names(fields["genre"])
    /** Free keywords, a field of the 2.1 draft. */
    public val tags: List<String> get() = ComicFields.names(fields["tags"])
    /** Web addresses about the comic. The field separates them with spaces. */
    public val web: List<String> get() = ComicFields.words(fields["web"])
    /** The page count that the file claims. [CbzDocument.pageCount] is how many pages there are. */
    public val pageCount: Int? get() = ComicFields.int(fields["pagecount"])
    /** The language as a BCP 47 tag, such as `en` or `pt-BR`. */
    public val language: String? get() = fields["languageiso"]
    /** The kind of publication, such as `Trade Paperback` or `Web`. */
    public val format: String? get() = fields["format"]
    /** Whether the comic is in black and white, or null when the file does not know. */
    public val blackAndWhite: Boolean? get() = ComicFields.yesNo(fields["blackandwhite"])
    /** Whether the comic is a manga, and which way it reads. */
    public val manga: CbzManga? get() = ComicFields.manga(fields["manga"])
    public val characters: List<String> get() = ComicFields.names(fields["characters"])
    public val teams: List<String> get() = ComicFields.names(fields["teams"])
    public val locations: List<String> get() = ComicFields.names(fields["locations"])
    /** Who scanned the comic, and how. */
    public val scanInformation: String? get() = fields["scaninformation"]
    /** The story arcs or reading lists that this issue belongs to. */
    public val storyArcs: List<String> get() = ComicFields.names(fields["storyarc"])
    /** The place of this issue in each of [storyArcs], in the same order. A field of the 2.1 draft. */
    public val storyArcNumbers: List<String> get() = ComicFields.names(fields["storyarcnumber"])
    /** The groups that the series belongs to. */
    public val seriesGroups: List<String> get() = ComicFields.names(fields["seriesgroup"])
    public val ageRating: CbzAgeRating? get() = ComicFields.ageRating(fields["agerating"])
    /** What readers think of the comic, from 0 to 5. */
    public val communityRating: Double? get() = ComicFields.rating(fields["communityrating"])
    /** The one character or team that the issue is about most. */
    public val mainCharacterOrTeam: String? get() = fields["maincharacterorteam"]
    public val review: String? get() = fields["review"]
    /** The number under the bar code, such as an ISBN or an EAN. A field of the 2.1 draft. */
    public val gtin: String? get() = fields["gtin"]
    public val rightToLeft: Boolean get() = manga == CbzManga.YesAndRightToLeft
}

/**
 * A ComicInfo Pages/Page record. [image] indexes the natural filename order,
 * starting at zero; [attributes] retains the declared lowercase XML attributes.
 */
public class CbzPageMetadata internal constructor(
    public val image: Int,
    public val attributes: Map<String, String>,
) {
    public val bookmark: String? get() = attributes["bookmark"]?.takeIf { it.isNotBlank() }
    /** The `Type` attribute as the file has it. [types] reads it. */
    public val type: String? get() = attributes["type"]
    /** What the page is. The schema lets one page be several things, and a page that says nothing is part of the story. */
    public val types: List<CbzPageType> get() = ComicFields.pageTypes(attributes["type"])
    public val doublePage: Boolean get() = attributes["doublepage"] == "1" ||
        attributes["doublepage"].equals("true", ignoreCase = true)
    /** A free text that a program uses to know the page again. */
    public val key: String? get() = attributes["key"]?.takeIf { it.isNotBlank() }
    /** The size of the image file in bytes, as the record claims. */
    public val imageSize: Long? get() = attributes["imagesize"]?.trim()?.toLongOrNull()?.takeIf { it > 0 }
    /** The width of the image in pixels, as the record claims. */
    public val imageWidth: Int? get() = ComicFields.int(attributes["imagewidth"])?.takeIf { it > 0 }
    /** The height of the image in pixels, as the record claims. */
    public val imageHeight: Int? get() = ComicFields.int(attributes["imageheight"])?.takeIf { it > 0 }
}

internal fun parseComicInfo(bytes: ByteArray, pageCount: Int): CbzMetadata? {
    val root = KiteXml.parse(TextEncoding.decode(bytes)).children.filterIsInstance<KiteXmlNode.Element>()
        .firstOrNull { it.tag == "comicinfo" } ?: return null
    val fields = LinkedHashMap<String, String>()
    val pages = ArrayList<CbzPageMetadata>()
    for (child in root.children.filterIsInstance<KiteXmlNode.Element>()) {
        if (child.tag == "pages") {
            for (page in child.children.filterIsInstance<KiteXmlNode.Element>()) {
                if (page.tag != "page") continue
                val index = page.attrs["image"]?.toIntOrNull() ?: continue
                if (index !in 0 until pageCount) continue
                pages.add(CbzPageMetadata(index, page.attrs.toMap()))
            }
        } else {
            val text = child.children.filterIsInstance<KiteXmlNode.Text>()
                .joinToString("") { it.text }.trim()
            if (text.isNotEmpty()) fields[child.tag] = text
        }
    }
    return CbzMetadata(fields.toMap(), pages.toList())
}
