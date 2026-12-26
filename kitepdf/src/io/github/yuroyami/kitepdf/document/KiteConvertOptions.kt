package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.epub.EpubSettings
import io.github.yuroyami.kitepdf.epub.EpubSpread
import io.github.yuroyami.kitepdf.epub.write.KindleCompression
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.xps.XpsBuilder
import io.github.yuroyami.kitepdf.xps.XpsFlavor

/** Something that a converted document does not have as its source has it. */
public class KiteConversionProblem(
    /** The index of the page in the source, counted from 0, or null for the whole document. */
    public val pageIndex: Int?,
    public val kind: Kind,
    /** What is wrong, in a sentence. */
    public val message: String,
    public val cause: Throwable? = null,
) {
    public enum class Kind {
        /** The page could not be drawn, and an empty page of its size stands in its place. */
        PageFailed,

        /** No font has a letter of the page, so its place stays blank. The first page that needs the letter reports it. */
        MissingLetter,

        /** The new format cannot say something as the page does, or not at the size that was asked for. */
        Changed,
    }

    override fun toString(): String = "$kind" + (pageIndex?.let { " on page $it" } ?: "") + ": $message"
}

/** What [convertTo] did. */
public class KiteConversionResult(
    /** How many pages were written, or how many chapters in a book whose text flows. */
    public val pageCount: Int,
    /** What went wrong, in the order it was found. Empty when all went well. */
    public val problems: List<KiteConversionProblem>,
) {
    override fun toString(): String = "$pageCount pages, ${problems.size} problems"
}

/** How an image of a page is stored. */
public enum class KitePageImageFormat {
    /** PNG for a page of few colours, such as text and drawings, and JPEG for one with photographs. */
    Auto,

    /** Every pixel as it was drawn. */
    Png,

    /** Smaller for photographs, with traces around letters. */
    Jpeg,
}

/**
 * How [convertTo] works. Everything has a default. What a format has no use for is not looked at.
 */
public class KiteConvertOptions internal constructor() {

    /**
     * The indices of the pages to take, in this order, such as `0..9`, or null for all. A link and an
     * entry of the outline that lead to another page are left out. The pages of a reflowable book are
     * those that it has on the [paperSize] and with the [bookLayout] given here.
     */
    public var pages: Iterable<Int>? = null

    /** Runs after each page, with how many pages are done and how many there are. */
    public var onProgress: ((done: Int, total: Int) -> Unit)? = null

    /** Gets each problem when it is found. [KiteConversionResult.problems] has them all at the end. */
    public var onProblem: ((KiteConversionProblem) -> Unit)? = null

    /**
     * Ends the conversion with a `CancellationException` once it reads true, between two pages and inside
     * a page. What went to a sink until then is no whole file.
     */
    public var cancellation: KiteCancellation? = null

    /** The title of the new document. Null keeps the one of the source. */
    public var title: String? = null

    /** The authors of the new document. Null keeps those of the source. */
    public var authors: List<String>? = null

    /** The language of the new document as a BCP 47 tag, such as `en`. Null keeps the one of the source. */
    public var language: String? = null

    /** Whether the pages turn from right to left. Null keeps what the source says. XPS has no word for it. */
    public var rightToLeft: Boolean? = null

    /**
     * The sheet for every page. A reflowable book is laid out for it. The page of another document is made
     * as large as it goes on it and stands in the middle, and the sheet is turned for a page that is wider
     * than high. Null keeps the size of each page. Images of pages and SVG do not look at it.
     */
    public var paperSize: KitePaperSize? = null

    /**
     * How a reflowable book is laid out: the font size, the margin and the rest of the settings of a
     * reader. Null takes those that the book is open with. The size of [paperSize] wins over the one here.
     */
    public var bookLayout: EpubSettings? = null

    /**
     * How many times larger the pages get, where [paperSize] is null. A point of the source is a point of
     * the new page at 1, and so is a pixel of an SVG image. Images of pages and SVG do not look at it.
     */
    public var scale: Double = 1.0

    /**
     * What stands in the bottom margin of each page, such as `{ index, _ -> "${index + 1}" }`, or null for
     * nothing. It is drawn over the page, so it is meant for a book, which has a margin. The index counts
     * the pages of the new document. A result of null leaves a page without.
     */
    public var pageNumber: ((index: Int, count: Int) -> String?)? = null

    /** True to write the shapes of the letters in place of text, in a PDF, in an SVG image and in a book of pages. Nobody can search it. */
    public var textAsOutlines: Boolean = false

    /** How many pixels a point gets where the new format cannot say what a page draws, and a part of it becomes a picture. */
    public var pixelsPerPoint: Double = 3.0

    /**
     * The JPEG quality from 1 to 100 of what becomes pixels. Null stores parts of a page without loss, and
     * takes 85 for an image of a whole page. A JPEG image of the source is never encoded again.
     */
    public var jpegQuality: Int? = null

    /**
     * The outline of a text in a font that a page names and does not carry, in 1000 units to the em with y
     * up. Null, and a result of null, take the bundled faces of the standard 14 fonts, which have the
     * letters of Latin scripts.
     */
    public var hostOutlines: ((text: String, spec: FontSpec) -> KitePath?)? = null

    /** Which of its two forms an XPS document gets. */
    public var xpsFlavor: XpsFlavor = XpsFlavor.OpenXps

    /** How the text of a Kindle file is compressed. */
    public var kindleCompression: KindleCompression = KindleCompression.PALM_DOC

    internal val images = KitePageImageOptions()
    internal val epub = KiteEpubPageOptions()
    internal var beforePdf: (PdfBuilder.() -> Unit)? = null
    internal var beforeXps: (XpsBuilder.() -> Unit)? = null

    /** How a page becomes an image, for CBZ and for a book of [images][KiteEpubPageOptions.asImages]. */
    public fun images(block: KitePageImageOptions.() -> Unit) { images.block() }

    /** What only EPUB has. */
    public fun epub(block: KiteEpubPageOptions.() -> Unit) { epub.block() }

    /** Runs [block] on the new PDF before its first page, for `encrypt`, `pageMode` or a title page. */
    public fun pdf(block: PdfBuilder.() -> Unit) { beforePdf = block }

    /** Runs [block] on the new XPS document before its first page, for a thumbnail or more metadata. */
    public fun xps(block: XpsBuilder.() -> Unit) { beforeXps = block }
}

/** How a page becomes an image. */
public class KitePageImageOptions internal constructor() {

    /** Pixels to the inch. [width] and [height] win over it. */
    public var dpi: Double = 150.0

    /** The width of every image in pixels. The height follows, and with [height] the image fits in both. */
    public var width: Int? = null

    /** The height of every image in pixels. */
    public var height: Int? = null

    public var format: KitePageImageFormat = KitePageImageFormat.Auto

    /**
     * Whether a page that is one image and nothing else gives that image as it is: a JPEG with the bytes of
     * its file, whatever the size asked for here, and any other without loss.
     */
    public var keepOriginals: Boolean = true

    /**
     * Draws a page at a scale, in pixels to the point, and gives a PNG, a JPEG or a WebP file, in place of
     * the renderer of KitePDF. The renderers of the platforms, such as `kitepdf-native-renderer`, fit here.
     * They are no part of this library, so an app adds the one it wants.
     */
    public var renderer: ((page: KitePage, scale: Double) -> ByteArray)? = null
}

/** What only an EPUB made of pages has. */
public class KiteEpubPageOptions internal constructor() {

    /**
     * True for pages of a fixed size and false for text that flows. Null, the default, takes text that flows
     * for a book of FB2, Kindle, HTML or plain text, which has it, and pages for everything else. An EPUB
     * whose text flows needs true here to become a book of pages.
     */
    public var fixedLayout: Boolean? = null

    /** True for an image of each page in place of a drawing: heavier, and the same in every reading system. */
    public var asImages: Boolean = false

    /** When a reading system shows two pages side by side. */
    public var spread: EpubSpread = EpubSpread.AUTO

    /**
     * The time of the last change, in seconds since 1970 UTC, which EPUB 3 asks for. Null writes the start
     * of 1980 into a book of pages, so that the same document gives the same bytes, and the time of the
     * conversion into a book whose text flows.
     */
    public var modified: Long? = null
}
