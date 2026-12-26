package io.github.yuroyami.kitepdf.document

import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.PdfViewerPreferences
import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.cbz.CbzManga
import io.github.yuroyami.kitepdf.cbz.CbzPageType
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.core.KiteDocumentPlan
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.KitePaperSize
import io.github.yuroyami.kitepdf.core.font.FontSpec
import io.github.yuroyami.kitepdf.core.font.OutlineFonts
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.svg.SvgOptions
import io.github.yuroyami.kitepdf.svg.SvgTextMode
import io.github.yuroyami.kitepdf.svg.toSvg
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.PdfDrawingOptions
import io.github.yuroyami.kitepdf.xps.XpsBuilder
import io.github.yuroyami.kitepdf.xps.XpsDocument
import io.github.yuroyami.kitepdf.xps.XpsDrawingOptions
import kotlin.coroutines.cancellation.CancellationException

/**
 * This document as a file of another [format].
 *
 * ```kotlin
 * val pdf = KiteDoc.open(bytes).convertTo(KiteDocFormat.Pdf)
 *
 * val result = book.convertTo(KiteDocFormat.Pdf, sink) {
 *     pages = 0..9
 *     paperSize = KitePaperSize.A5
 *     bookLayout = EpubSettings(fontSize = 11.0, margin = 48.0)
 *     pageNumber = { index, _ -> "${index + 1}" }
 *     onProgress = { done, total -> println("$done of $total") }
 * }
 * for (problem in result.problems) println(problem)
 * ```
 *
 * What goes along depends on the new format:
 *
 * - [KiteDocFormat.Pdf]: the text as text, shapes, images with their files, the page sizes, the links, the
 *   outline with its places, the title, the authors, the language and the reading direction, and the page
 *   labels of a PDF. [PdfBuilder.addDocument] does the work.
 * - [KiteDocFormat.Xps]: the same without page labels and reading direction. [KiteConvertOptions.xpsFlavor]
 *   chooses between `.oxps` and `.xps`.
 * - [KiteDocFormat.Cbz]: one image for each page. The outline becomes the bookmarks of the pages. Text and
 *   links do not go along.
 * - [KiteDocFormat.Epub]: a page of a fixed size for each page, with its text for search, selection and
 *   reading aloud, the links, the outline, a cover and the reading direction. A book of FB2, Kindle, HTML or
 *   plain text keeps its flowing text and becomes the book that [EpubDocument.edit] saves.
 * - [KiteDocFormat.Mobi]: a Kindle file in the KF8 format, an `.azw3`, with the same content as the EPUB.
 *   [KiteConvertOptions.kindleCompression] can make it smaller.
 * - [KiteDocFormat.Svg]: one page, so [KiteConvertOptions.pages] has to name one.
 *
 * The text of a scan, which a page has and does not draw, stays findable in PDF, XPS, EPUB and SVG. Form
 * fields, notes, scripts, sound, attachments and signatures do not go along, and an annotation goes as it
 * looks.
 *
 * A page that cannot be drawn becomes an empty page of its size, and the others go on. [KiteConvertOptions.onProblem]
 * hears of it, and of a link that is left out because it cannot be read or the new format does not take its
 * address. The permissions in an encrypted PDF are not looked at, as nowhere else in the library: they are in
 * [PdfDocument.permissions] for an app that wants to keep to them.
 *
 * @throws IllegalArgumentException for a format that KitePDF does not write, for the format that the
 *   document has already, whose editor the message names, and for options that do not fit.
 * @throws CancellationException when [KiteConvertOptions.cancellation] ended the work.
 */
public fun KiteDocument.convertTo(format: KiteDocFormat, options: KiteConvertOptions.() -> Unit = {}): ByteArray {
    val out = ByteArrayBuilder(64 * 1024)
    convertTo(format, { bytes, offset, length -> out.append(bytes, offset, length) }, options)
    return out.toByteArray()
}

/**
 * As above, with the file going to [sink], and with an account of what went wrong.
 *
 * PDF, CBZ and EPUB go out page by page, so a book of any length needs little memory. The pages of an XPS
 * document are in memory until the last one is done.
 */
public fun KiteDocument.convertTo(format: KiteDocFormat, sink: KiteByteSink, options: KiteConvertOptions.() -> Unit = {}): KiteConversionResult =
    Conversion(this, format, KiteConvertOptions().apply(options)).run(sink)

private class Conversion(private val source: KiteDocument, private val format: KiteDocFormat, private val options: KiteConvertOptions) {

    private val problems = ArrayList<KiteConversionProblem>()
    private val fonts = OutlineFonts(options.hostOutlines)
    private var plan: KiteDocumentPlan? = null

    /** The letters that no font had, on the page that is being drawn. */
    private val missing = LinkedHashSet<String>()
    private val reported = HashSet<String>()

    /** Whether the text of the source flows, so that it has pages only once it is laid out. */
    private val flows = source is EpubDocument && !source.isFixedLayout

    /** The place of a page on its new sheet, or null to keep its size. */
    private val sizeOf: ((KitePage) -> KitePaperSize)? = when {
        options.paperSize != null -> { page ->
            val sheet = options.paperSize!!
            if (page.displayWidth > page.displayHeight) sheet.landscape() else sheet
        }
        options.scale != 1.0 -> { page -> KitePaperSize(page.displayWidth * page.pointsPerUnit * options.scale, page.displayHeight * page.pointsPerUnit * options.scale) }
        else -> null
    }

    fun run(sink: KiteByteSink): KiteConversionResult {
        require(options.scale.isFinite() && options.scale > 0.0) { "scale is ${options.scale}, and it has to be above 0" }
        requirePair()
        if (options.cancellation?.isCancelled() == true) throw CancellationException("The conversion was cancelled")
        BundledHyphenation.ensure()
        if (format == KiteDocFormat.Mobi) return kindle(sink)
        if (format == KiteDocFormat.Epub && source is EpubDocument && options.epub.fixedLayout != true) return flowing(source, sink)

        val laidOut = laidOut()
        try {
            val plan = plan(laidOut)
            this.plan = plan
            require(plan.size > 0) { "The document has no pages to convert" }
            when (format) {
                KiteDocFormat.Pdf -> pdf(plan, sink)
                KiteDocFormat.Xps -> xps(plan, sink)
                KiteDocFormat.Cbz -> cbz(plan, sink)
                KiteDocFormat.Epub -> book(plan, sink)
                else -> svg(plan, sink)
            }
            reportMissing()
            return KiteConversionResult(plan.size, problems.toList())
        } finally {
            if (laidOut !== source) laidOut.close()
        }
    }

    private fun requirePair() {
        require(format !in READ_ONLY) { "KitePDF reads $format and does not write it. EPUB is the format for a book whose text flows" }
        val same = when (source) {
            is PdfDocument -> if (format == KiteDocFormat.Pdf) "PdfEditor, or saveRewritten for a clean copy," else null
            is XpsDocument -> if (format == KiteDocFormat.Xps) "XpsEditor, which changes the flavour too," else null
            is CbzDocument -> if (format == KiteDocFormat.Cbz) "CbzEditor" else null
            is SvgDocument -> if (format == KiteDocFormat.Svg) "SvgEditor" else null
            is EpubDocument -> when {
                format != KiteDocFormat.Epub || source.isConverted -> null
                options.epub.fixedLayout != true -> "EpubEditor"
                source.isFixedLayout -> "EpubEditor"
                else -> null
            }
            else -> null
        }
        val hint = if (source is EpubDocument && flows) ". For pages of a fixed size, set fixedLayout = true in epub { }" else ""
        require(same == null) { "The document is $format already. $same changes and saves it$hint" }
        if (format == KiteDocFormat.Epub && options.epub.fixedLayout == false) {
            require(source is EpubDocument) { "The pages of this document have no text that flows, so the book has pages of a fixed size" }
        }
    }

    /** The source, or the same book laid out as the options ask. */
    private fun laidOut(): KiteDocument {
        if (source !is EpubDocument || !flows || (options.paperSize == null && options.bookLayout == null)) return source
        val settings = options.bookLayout ?: source.settings
        val sheet = options.paperSize ?: return source.withSettings(settings)
        return source.withSettings(settings.copy(pageWidth = sheet.width, pageHeight = sheet.height, scrolled = false))
    }

    private fun plan(document: KiteDocument): KiteDocumentPlan {
        val number = options.pageNumber
        val margin = (document as? EpubDocument)?.takeIf { flows }?.settings?.margin?.takeIf { it > 0.0 } ?: MARGIN
        lateinit var plan: KiteDocumentPlan
        plan = KiteDocumentPlan(
            document, options.pages?.toList(), options.cancellation,
            change = number?.let { text -> { at, page -> text(at, plan.size)?.takeIf(String::isNotBlank)?.let { NumberedPage(page, it, margin / page.pointsPerUnit) } ?: page } },
            onFailure = { at, failure -> report(plan.indices[at], KiteConversionProblem.Kind.PageFailed, "The page cannot be drawn: ${failure.message ?: failure::class.simpleName}", failure) },
            onDone = { done ->
                reportMissing()
                options.onProgress?.invoke(done, plan.size)
            },
            onLoss = { at, what, failure -> report(plan.indices[at], KiteConversionProblem.Kind.Changed, what, failure) },
        )
        return plan
    }

    private fun report(page: Int?, kind: KiteConversionProblem.Kind, message: String, cause: Throwable? = null) {
        val problem = KiteConversionProblem(page, kind, message, cause)
        problems += problem
        options.onProblem?.invoke(problem)
    }

    /** The outline of text without a font: from the caller, or else from the bundled faces. */
    private fun outline(text: String, spec: FontSpec): KitePath? {
        val found = fonts.hostOutline(text, spec)
        if (found == null && text.any { !it.isWhitespace() && !it.isISOControl() && it.category != CharCategory.FORMAT }) missing += text
        return found
    }

    private fun reportMissing() {
        val now = missing.filter(reported::add)
        missing.clear()
        if (now.isEmpty()) return
        val shown = now.take(MOST_LETTERS).joinToString(" ")
        report(
            plan?.let { it.indices.getOrNull(it.current) }, KiteConversionProblem.Kind.MissingLetter,
            "No font has the letters $shown${if (now.size > MOST_LETTERS) " and ${now.size - MOST_LETTERS} more" else ""}, so they stay blank. Give their shapes with hostOutlines",
        )
    }

    private fun changed(message: String) = report(plan?.let { it.indices.getOrNull(it.current) }, KiteConversionProblem.Kind.Changed, message)

    private fun pdf(plan: KiteDocumentPlan, sink: KiteByteSink) = PdfBuilder.write(sink) {
        drawingOptions(PdfDrawingOptions(options.textAsOutlines, options.pixelsPerPoint, options.jpegQuality, ::outline))
        options.title?.let { setInfo(title = it) }
        options.authors?.let { setInfo(author = it.joinToString(", ")) }
        options.language?.let(::language)
        options.rightToLeft?.let {
            viewerPreferences(PdfViewerPreferences(direction = if (it) PdfViewerPreferences.ReadingDirection.RightToLeft else PdfViewerPreferences.ReadingDirection.LeftToRight))
        }
        options.beforePdf?.invoke(this)
        addDocument(plan, sizeOf)
    }

    private fun xps(plan: KiteDocumentPlan, sink: KiteByteSink) {
        val builder = XpsBuilder(options.xpsFlavor, XpsDrawingOptions(options.pixelsPerPoint.coerceIn(0.5, 20.0), options.jpegQuality, ::outline))
        builder.metadata {
            options.title?.let { title = it }
            options.authors?.let { authors += it }
            options.language?.let { language = it }
        }
        options.beforeXps?.invoke(builder)
        builder.addDocument(plan, sizeOf).buildTo(sink)
    }

    private fun images(): PageImages = PageImages(options.images, options.jpegQuality, ::outline, options.cancellation, ::changed)

    private fun cbz(plan: KiteDocumentPlan, sink: KiteByteSink) = CbzBuilder.write(sink) {
        val said = plan.document.metadata
        metadata {
            title = (options.title ?: said.title)?.takeIf { it.isNotBlank() }
            writers = (options.authors ?: said.authors).filter { it.isNotBlank() }
            language = (options.language ?: said.language)?.takeIf { it.isNotBlank() }
            if (options.rightToLeft ?: said.rightToLeft) manga = CbzManga.YesAndRightToLeft
        }
        val images = images()
        val bookmarks = HashMap<Int, String>()
        fun note(entries: List<KiteDocumentPlan.Entry>) {
            for (e in entries) {
                val at = e.place?.position
                if (at != null && at !in bookmarks && e.title.isNotBlank()) bookmarks[at] = e.title.trim()
                note(e.children)
            }
        }
        note(plan.outline)
        for (at in 0 until plan.size) {
            val image = plan.take(at, images::of)
                ?: plan.sizeAt(at).let { images.blank(it.width, it.height) }
            page(image.bytes, type = if (plan.indices[at] == 0) CbzPageType.FrontCover else null, bookmark = bookmarks[at])
        }
    }

    private fun book(plan: KiteDocumentPlan, sink: KiteByteSink) {
        val said = plan.document.metadata
        val language = (options.language ?: said.language)?.trim()?.takeIf(::isLanguageTag)
        val facts = BookFacts(
            title = (options.title ?: said.title)?.trim()?.takeIf { it.isNotEmpty() } ?: "Untitled",
            authors = options.authors ?: said.authors,
            language = language ?: "und",
            rightToLeft = options.rightToLeft ?: said.rightToLeft,
            spread = options.epub.spread,
            modified = options.epub.modified ?: START_OF_1980,
        )
        val labels = (plan.document as? PdfDocument)?.pages?.takeIf { pages -> pages.withIndex().any { (i, page) -> page.label != "${i + 1}" } }
        FixedPagesWriter(
            sink, plan, facts, sizeOf, images(), options.epub.asImages, withText = !options.textAsOutlines,
            svgInPages(options.pixelsPerPoint, options.jpegQuality, ::outline), ::outline,
            labelOf = { at -> (labels?.get(plan.indices[at]) as PdfPage?)?.label ?: "${plan.indices[at] + 1}" },
        ).write()
    }

    private fun svg(plan: KiteDocumentPlan, sink: KiteByteSink) {
        require(plan.size == 1) { "An SVG image holds one page, and this is ${plan.size}. Name one with pages = listOf(0), or call KitePage.toSvg for each" }
        val mode = if (options.textAsOutlines) SvgTextMode.Outlines else SvgTextMode.OutlinesWithText
        val image = plan.take(0) { page ->
            page.toSvg(SvgOptions(mode, pixelsPerPoint = options.pixelsPerPoint, jpegQuality = options.jpegQuality, links = true, hostOutlines = ::outline))
        } ?: plan.sizeAt(0).let { "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"${it.width}pt\" height=\"${it.height}pt\"/>\n".encodeToByteArray() }
        sink.write(image, 0, image.size)
    }

    /** A book of FB2, Kindle, HTML or text as the EPUB that its editor saves. */
    private fun flowing(book: EpubDocument, sink: KiteByteSink): KiteConversionResult {
        require(options.pages == null) { "A book whose text flows has no pages to choose from. Take chapters out with EpubDocument.edit()" }
        val editor = book.edit()
        editor.metadata {
            options.title?.let { title = it }
            options.authors?.let { names -> creators = names.map { EpubContributor(it, role = "aut") } }
            options.language?.let { language = it }
            options.epub.modified?.let { modified = it }
        }
        options.rightToLeft?.let { editor.rightToLeft = it }
        editor.saveTo(sink)
        options.onProgress?.invoke(editor.chapterCount, editor.chapterCount)
        return KiteConversionResult(editor.chapterCount, problems.toList())
    }

    /** The book as [KiteDocFormat.Epub] makes it, written again as a Kindle file. */
    private fun kindle(sink: KiteByteSink): KiteConversionResult {
        val book = ByteArrayBuilder(64 * 1024)
        val asBook = KiteByteSink { bytes, offset, length -> book.append(bytes, offset, length) }
        val result = if (source is EpubDocument && (source.isFixedLayout || options.epub.fixedLayout != true)) flowing(source, asBook)
            else Conversion(source, KiteDocFormat.Epub, options).run(asBook)
        val file = EpubDocument.open(book.toByteArray()).edit().saveAsKindle(options.kindleCompression)
        sink.write(file, 0, file.size)
        return result
    }

    private fun isLanguageTag(tag: String) = tag.split('-').all { part -> part.length in 1..8 && part.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }

    private companion object {
        val READ_ONLY = setOf(KiteDocFormat.Fb2, KiteDocFormat.Html, KiteDocFormat.Text, KiteDocFormat.Chm)
        const val MOST_LETTERS = 20

        /** The height of the margin that a page number stands in, on a page that tells none. */
        const val MARGIN = 36.0
        const val START_OF_1980 = 315_532_800L
    }
}
