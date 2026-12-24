package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.epub.EpubFlow
import io.github.yuroyami.kitepdf.epub.EpubLayout
import io.github.yuroyami.kitepdf.epub.EpubOrientation
import io.github.yuroyami.kitepdf.epub.EpubPageSpread
import io.github.yuroyami.kitepdf.epub.EpubSpread

/** How a chapter goes into a book, for the last block of [EpubBuilder.chapter] and [EpubEditor.addChapter]. */
public class EpubChapterOptions internal constructor() {

    /** The file name, with the folder where one is wanted, such as `text/one.xhtml`. By default it is counted. */
    public var name: String? = null

    /** The id of the chapter in the package document. By default it comes from the name. */
    public var id: String? = null

    /**
     * Whether the chapter is in the reading order. One that is not, such as a page of notes, needs a
     * link to it in another chapter or an entry in the contents.
     */
    public var linear: Boolean = true

    /** Whether the contents get an entry with the title of the chapter. */
    public var inContents: Boolean = true

    /** What the chapter is, in the EPUB vocabulary, such as `chapter`, `dedication` or `appendix`. */
    public var type: String? = null

    /** The language of the text, when it is not that of the book. */
    public var language: String? = null

    /** The side of a spread that the first page of the chapter goes on. */
    public var pageSpread: EpubPageSpread? = null

    /** Another layout than that of the book. */
    public var layout: EpubLayout? = null

    /** Another orientation than that of the book. */
    public var orientation: EpubOrientation? = null

    /** Another way to show spreads than that of the book. */
    public var spread: EpubSpread? = null

    /** Another flow than that of the book. */
    public var flow: EpubFlow? = null

    /** The script files that the chapter runs, by their names in the book. */
    public var scripts: List<String> = emptyList()

    /** What a narrator reads, in the order of the text. */
    public var narration: List<EpubNarrationClip> = emptyList()

    internal var viewport: Pair<Int, Int>? = null

    /** The size of the page in CSS pixels, which a page of a fixed layout needs. */
    public fun viewport(width: Int, height: Int) {
        require(width > 0 && height > 0) { "A page of $width by $height is no page" }
        viewport = width to height
    }
}

/**
 * One piece of a narration: while the piece of [audio] plays, the element with the id [fragment]
 * is lit (EPUB 3.3, 9).
 *
 * @property fragment the id of an element of the chapter.
 * @property audio the sound file, by its name in the book.
 * @property begin where the piece starts in the file, in seconds.
 * @property end where it ends, in seconds.
 */
public class EpubNarrationClip(public val fragment: String, public val audio: String, public val begin: Double, public val end: Double) {
    init {
        require(fragment.isNotBlank()) { "A clip needs the id of the element that it reads" }
        require(begin.isFinite() && end.isFinite() && begin >= 0 && end > begin) { "A clip from $begin to $end seconds is none" }
    }

    override fun toString(): String = "$fragment: $audio [$begin, $end]"
}
