# Creating PDFs

`PdfBuilder` makes a new PDF in common code, so it runs on every target that KitePDF supports. It is in the `kitepdf-pdf` artifact, which the `kitepdf` artifact includes. [Getting started](getting-started.md) shows how to add it.

```kotlin
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.StandardFont

val pdf: ByteArray = PdfBuilder()
    .setInfo(title = "My Report", author = "Kotlin App")
    .page {
        text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Hello, world!")
    }
    .build()
```

`build()` returns the whole file. Save it or send it as it is.

## Documents that lay themselves out

`pdfDocument` takes a description of the content, as a Compose layout does, and wraps the text, shares out the columns and starts new pages by itself. It is in the `kitepdf` artifact:

```kotlin
import io.github.yuroyami.kitepdf.writer.TextAlign
import io.github.yuroyami.kitepdf.writer.pdfDocument

val bytes = pdfDocument(title = "Invoice 1042", language = "en") {
    footer { page, pages -> text("Page $page of $pages", style.copy(size = 9.0, align = TextAlign.Center)) }

    heading(1, "Invoice 1042")
    row {
        weight(1.0) { text("Sold to\nAda Lovelace") }
        weight(1.0) { text("12 March 2026", style.copy(align = TextAlign.End)) }
    }
    table(3.0, 1.0) {
        align = listOf(TextAlign.Start, TextAlign.End)
        header("Item", "Price")
        for (item in items) row(item.name, item.price)
    }
    column(padding = 12.0, background = RgbColor.gray(0.95)) {
        text("Pay within 30 days.")
        text("Pay online", style.copy(underline = true), link = "https://example.com/pay")
    }
}
```

- The parts are `text`, `heading`, `image`, `canvas`, `divider`, `spacer`, `bulletList`, `numberedList`, `list`, `table`, `row`, `column`, `keepTogether` and `pageBreak`. A cell, an item and a column hold any of them. `canvas` gives you the operators of a page for a drawing of your own.
- A part that does not fit goes on over the page. A paragraph leaves two lines at least on each side, a heading stays with what follows, a table repeats its header, and a picture moves as a whole.
- `header`, `footer` and `pageBackground` draw on each page. The first two get the number of the page and of all pages.
- `PdfTextStyle` holds the size, the font, the color, the alignment and the height of a line. A scope passes its `style` on to the parts inside.
- The default font is Helvetica, which has Western European characters only. For other languages, pass a `PdfFontFamily` of your own font files, whose text is shaped as `paragraph` shapes it: `PdfTextStyle(family = PdfFontFamily(ShapedFont.load(regular), bold = ShapedFont.load(bold)))`.
- The document is [tagged](#tagged-documents), and its headings make the outline. For PDF/UA, embed the fonts and add the XMP packet to the finished document: `PdfDocument.open(bytes).edit().apply { setXmpMetadata(packet) }.saveRewritten()`.
- `size` takes a `KitePaperSize`, such as `KitePaperSize.Letter.landscape()`. The default is A4.

The rest of this page is about `PdfBuilder`, which gives you each page to draw on yourself.

## Pages

Each `page` call adds one page and runs its block at once. The pages keep the order of the calls. A page is US Letter unless you pass a width and a height in points (1/72 inch):

```kotlin
PdfBuilder()
    .page {
        text(StandardFont.Helvetica, 14.0, 50.0, 750.0, "This page is US Letter")
    }
    .page(width = 595.0, height = 842.0) {
        text(StandardFont.Helvetica, 14.0, 50.0, 750.0, "This page is A4")
    }
    .build()
```

| Size | Width × height in points |
| --- | --- |
| US Letter | 612 × 792 |
| A4 | 595 × 842 |
| A5 | 420 × 595 |

### Pages drawn outside a block

The block of `page` cannot suspend. When your drawing code is a suspend function, get a content builder from `newPageContent()`, draw into it, then add it with `addPage()`:

```kotlin
suspend fun addTitlePage(builder: PdfBuilder) {
    val content = builder.newPageContent()
    val title = loadTitle()
    content.text(StandardFont.Helvetica, 14.0, 50.0, 750.0, title)
    builder.addPage(content = content)
}
```

## Coordinates

Positions are in the user space of the page. On a page that `PdfBuilder` makes, the origin (0, 0) is the bottom-left corner. X grows to the right and y grows up, in points. A page of an existing file can start at another point, or be cropped or rotated, and then the corner you see is not (0, 0): see [redaction](editing.md#redaction) for how to convert. So text drawn at y = 700 on a US Letter page has its baseline 700 points above the bottom edge, or 92 points below the top edge.

To measure from the top, as on Android or on the web, subtract from the height of the page:

```kotlin
val pageHeight = 792.0
fun fromTop(y: Double) = pageHeight - y

PdfBuilder()
    .page {
        text(StandardFont.Helvetica, 12.0, 72.0, fromTop(100.0), "100 points below the top")
    }
    .build()
```

## Metadata

`setInfo` writes the document information that most readers show in their document properties. It writes only the values that you pass:

```kotlin
PdfBuilder()
    .setInfo(
        title = "Q4 Report",
        author = "Finance Team",
        subject = "Financial Results",
        keywords = "quarterly, revenue, forecast",
        creator = "MyApp/1.0",
        producer = "KitePDF",
    )
```

The builder also takes the parts that the editor writes into any document (see [Attachments, outline and page labels](editing.md#attachments-outline-and-page-labels)):

```kotlin
PdfBuilder()
    .page { text(StandardFont.Helvetica, 12.0, 72.0, 720.0, "Invoice") }
    .attach("factur-x.xml", xmlBytes, mimeType = "text/xml", relationship = "Data")
    .outline(listOf(PdfOutlineItem("Invoice", pageIndex = 0)))
    .pageLabels(listOf(PdfPageLabel(0)))
    .xmpMetadata(packet)
    .build()
```

## Text

`text` draws one line of text with its baseline at (x, y):

```kotlin
text(StandardFont.Helvetica, 14.0, 100.0, 700.0, "Hello, world!")
```

### Standard fonts

The 14 standard fonts need no font file, because every PDF reader has them:

| Family | `StandardFont` values |
| --- | --- |
| Helvetica | `Helvetica`, `HelveticaBold`, `HelveticaOblique`, `HelveticaBoldOblique` |
| Times | `TimesRoman`, `TimesBold`, `TimesItalic`, `TimesBoldItalic` |
| Courier | `Courier`, `CourierBold`, `CourierOblique`, `CourierBoldOblique` |
| Symbols | `Symbol`, `ZapfDingbats` |

A Latin standard font has the characters of WinAnsiEncoding: Latin-1 from U+00A0 on, and the curly quotes, the dashes, the euro sign, the ellipsis, `Œ`, `Š`, `Ž` and the other characters that WinAnsi places at 0x80 to 0x9F. The builder names `/WinAnsiEncoding` in the font dictionary, so "café" reads back as written in every reader, and writes a question mark for each character that WinAnsi lacks. To write other scripts, [embed a font](#embedded-fonts).

`Symbol` and `ZapfDingbats` have signs in place of letters. Write the sign itself:

```kotlin
text(StandardFont.Symbol, 14.0, 72.0, 700.0, "α ≤ β")
text(StandardFont.ZapfDingbats, 14.0, 72.0, 680.0, "✔")
```

A character that is no sign of the font draws the sign at its WinAnsi code, so `"4"` in `ZapfDingbats` is a tick too. Where the font has no sign at that code either, `Symbol` draws a question mark and `ZapfDingbats` a space.

### Text width

`stringWidth` measures a string in a standard font, so you can center it, fit it in a column or cut it short:

```kotlin
import io.github.yuroyami.kitepdf.writer.stringWidth

val width = StandardFont.Helvetica.stringWidth("Hello", fontSize = 14.0)
// About 31.9 points, so this x centers the word on a US Letter page
val x = (612.0 - width) / 2
```

### Text line by line

For several lines in one font, use the text operators. `nextLine` moves down by the leading that `setLeading` sets:

```kotlin
PdfBuilder()
    .page {
        beginText()
        setFont(StandardFont.TimesRoman, 18.0)
        setLeading(22.0)
        moveText(100.0, 700.0)
        showText("Line 1")
        nextLine()
        showText("Line 2")
        endText()
    }
    .build()
```

`setCharSpacing` adds space after each character. `setWordSpacing` adds space after each space character, in standard fonts only.

### Embedded fonts

Load a TrueType (`.ttf`) or OpenType CFF (`.otf`) font, then draw with it as with a standard font:

```kotlin
import io.github.yuroyami.kitepdf.writer.EmbeddedFont

val notoSans = EmbeddedFont.load(fontBytes)

val pdf = PdfBuilder()
    .page {
        text(notoSans, 16.0, 72.0, 700.0, "你好世界")
    }
    .build()
```

- The PDF gets only the glyphs that the document draws. Pass `subset = false` to embed the whole font.
- The PDF also gets a map from each glyph back to its character, so a reader can copy and search the text.
- A character that the font lacks draws the empty box of the font. It still copies and searches as itself. `font.hasGlyph(codePoint)` tells you beforehand, so you can choose another font.
- A tab or a line break in `text` draws as a space.
- `text` and `showText` map each character to one glyph, in the order of the string. They do not shape text, so Arabic letters do not join and right-to-left text runs left to right. Use `shapedText` or `paragraph` below for such scripts.
- A font with only CFF2 outlines, such as a variable OpenType font with PostScript outlines, embeds at its default instance: its glyphs are written as CFF without hints. The other values of its axes are out of reach.

A TrueType collection (`.ttc`) gives its first font. Pass `faceIndex` for another one. `TrueTypeFont.faceCount(bytes)` tells how many fonts a collection has:

```kotlin
val mincho = EmbeddedFont.load(ttcBytes, faceIndex = 1)
```

### Shaped text and paragraphs

The `kitepdf` module shapes text with the EPUB engine's shaper before the builder writes it. Load the font as a `ShapedFont`, which holds the `EmbeddedFont` and its shaper:

```kotlin
import io.github.yuroyami.kitepdf.writer.ShapedFont
import io.github.yuroyami.kitepdf.writer.TextAlign
import io.github.yuroyami.kitepdf.writer.paragraph
import io.github.yuroyami.kitepdf.writer.shapedText

val naskh = ShapedFont.load(notoNaskhBytes)

PdfBuilder().page {
    shapedText(naskh, 24.0, 72.0, 700.0, "سلام")         // one line; returns its width
    val result = paragraph(
        naskh, 11.0, x = 72.0, y = 72.0, width = 300.0, height = 600.0,
        text = article, align = TextAlign.Justify, lineHeight = 1.3, language = "ar",
    )
    // result.overflow is the text that did not fit: continue it on the next page.
}
```

- Each word runs through the font's GSUB with the shaper of its script: Arabic joining forms, Indic, Khmer, Myanmar and the Universal Shaping Engine. Marks attach by their GPOS anchors, and pairs kern.
- A line is put in display order by the Unicode bidi algorithm (UAX #9). `direction` sets the paragraph direction; by default it comes from the first strong character.
- Each glyph maps to the characters it stands for in the font's `/ToUnicode`, so `pdftotext` and KitePDF read the text back in logical order. A line that the map cannot give back gets an `/ActualText`, for example when one glyph id stands for two clusters.
- `paragraph` breaks lines after spaces, after a zero width space (U+200B), which draws nothing, after hyphens and dashes, and around CJK ideographs, and starts a paragraph at each line feed. A word wider than the line breaks at its hyphenation points for `language`, with a hyphen added, or else between its characters.
- `align` is `Start` (the default), `End`, `Left`, `Right`, `Center` or `Justify`. `Start` and `End` follow the paragraph direction, and `Justify` leaves the last line of each paragraph at its start.
- The result gives the number of lines, the height they took, the last baseline and the overflow.

For glyphs that another shaper positioned, `showGlyphs(glyphs)` and `glyphs(font, size, x, y, glyphs)` write `PdfGlyph` values: a glyph id, its place in thousandths of an em, and its text. `KiteShaper` in `kitepdf-epub` gives such glyphs for any font.

## Shapes and colors

### Colors

Each color component goes from 0.0 to 1.0. The fill color paints areas and text. The stroke color paints lines:

```kotlin
// Red fill, blue stroke
setFillRgb(1.0, 0.0, 0.0)
setStrokeRgb(0.0, 0.0, 1.0)

// 50% gray fill, black stroke
setFillGray(0.5)
setStrokeGray(0.0)

// CMYK, for print
setFillCmyk(0.0, 0.1, 0.9, 0.0)
setStrokeCmyk(0.0, 0.0, 0.0, 1.0)
```

### Paths

Build a path with `moveTo`, `lineTo`, `rectangle` and `closePath`. Then paint it with `stroke`, `fill` or `fillAndStroke`. Each call returns the content builder, so you can chain the calls:

```kotlin
// A stroked square, 2 points wide
setLineWidth(2.0)
moveTo(100.0, 100.0)
    .lineTo(200.0, 100.0)
    .lineTo(200.0, 200.0)
    .lineTo(100.0, 200.0)
    .closePath()
    .stroke()

// A filled rectangle with an outline
setFillRgb(1.0, 1.0, 0.0)
setStrokeRgb(0.0, 0.0, 0.0)
rectangle(100.0, 100.0, 200.0, 200.0).fillAndStroke()
```

### Clipping

`clip` cuts all later drawing to the current path, by the nonzero winding rule. `clipEvenOdd` uses the even-odd rule. A clip needs a painting call after it. Call `endPath` to clip without painting the path:

```kotlin
rectangle(100.0, 100.0, 300.0, 300.0).clip().endPath()
```

Only `restore` can remove a clip.

### Save and restore

!!! tip
    Wrap a few drawing calls in `save()` and `restore()` to keep their settings to themselves. Anything you change in between (a color, a line width, a clip or a rotation) goes back to how it was after `restore()`.

    Without them, each setting stays for the rest of the page:

    - A fill color paints every later shape in that color.
    - A rotation turns everything that you draw after it.
    - A clip cuts off everything that you draw after it.

    Always use them as a pair. A `save()` without a `restore()` keeps the settings for the rest of the page. A `restore()` without a `save()` before it breaks the PDF rules.

`transform` multiplies the current matrix by `[a b c d e f]`. This draws a red square turned 45 degrees around the point (450, 300):

```kotlin
save()
transform(0.7071, 0.7071, -0.7071, 0.7071, 450.0, 300.0)
setFillRgb(1.0, 0.0, 0.0)
rectangle(0.0, 0.0, 50.0, 50.0).fill()
restore()
```

### Other operators

`raw` adds content stream operators that the builder has no method for, such as a dash pattern:

```kotlin
raw("[6 3] 0 d")
moveTo(72.0, 540.0).lineTo(523.0, 540.0).stroke()
```

!!! warning
    The builder does not check the text of `raw`. A mistake in it makes a page that readers draw wrong or refuse.

## Images

### Make an image

`PdfImage` takes 8-bit pixels, top row first, or the bytes of an encoded file:

```kotlin
import io.github.yuroyami.kitepdf.writer.PdfImage

// 4 bytes per pixel: R, G, B, A
val logo = PdfImage.rgba(rgbaPixels, width = 100, height = 100)

// 3 bytes per pixel: R, G, B
val photo = PdfImage.rgb(rgbPixels, width = 100, height = 100)

// 1 byte per pixel
val scan = PdfImage.gray(grayPixels, width = 100, height = 100)

// The JPEG file as it is, with no new encoding
val picture = PdfImage.jpeg(jpegBytes)

// A JPEG 2000 file as it is
val map = PdfImage.jpx(jp2Bytes, width = 2000, height = 1500)
```

- `rgba` puts the alpha channel in a soft mask. When every pixel is opaque, the image gets no mask.
- `jpeg` reads the size and the colour space from the JPEG: grey, RGB or CMYK. An Adobe CMYK JPEG gets the `/Decode` its inverted samples need. The overload with `width` and `height` checks them against the file and throws when they differ.
- A photo from a phone or a camera comes upright: `jpeg` reads the EXIF orientation of the file, `drawImage` turns the picture, and `width` and `height` are its size as shown. An ICC profile in the file, such as Display P3, becomes the colour space of the image.
- `jpx` does not read the size from the file, so pass the real size of the image. It names no colour space, so the one inside the JPEG 2000 file applies; pass `colorSpace` to override it.

`PdfImage.raw` takes samples in any colour space a PDF image has, at 1, 2, 4, 8 or 16 bits per component, each row padded to a whole byte:

```kotlin
import io.github.yuroyami.kitepdf.writer.PdfImageColorSpace

// CMYK artwork, 4 bytes per pixel
val artwork = PdfImage.raw(cmykSamples, width, height, PdfImageColorSpace.DeviceCMYK)

// A fax page, 1 bit per pixel: an eighth of its 8-bit size
val fax = PdfImage.raw(bits, width, height, PdfImageColorSpace.DeviceGray, bitsPerComponent = 1)

// A palette of four RGB colours, 2 bits per pixel
val chart = PdfImage.raw(indices, width, height, PdfImageColorSpace.Indexed(PdfImageColorSpace.DeviceRGB, palette), bitsPerComponent = 2)
```

- `PdfImageColorSpace.IccBased(profile, components)` embeds an ICC profile, with a device space of as many components as its alternate.
- `decode` maps the lowest and highest sample of each component, for example `listOf(1.0, 0.0)` for inverted grey.
- `interpolate = true` asks a reader to smooth the image when it draws it larger. It is only a hint, which a reader may ignore. KitePDF follows it.
- `alpha` is an 8-bit plane of `width * height` bytes, written as a soft mask.
- `raw` checks the sample size, the bits (at most 8 for a palette) and the length of `decode`, and throws when they do not match.

!!! warning
    `rgb`, `gray`, `raw`, `jpeg` and `jpx` keep your array and do not copy it. The builder reads the array only when `build()` runs. Do not change or reuse the array until `build()` returns. If you decode frames into one buffer, every page shows the last frame. `rgba` copies the pixels, so you can reuse its array at once.

### Draw an image

`drawImage` fills a rectangle with the image. (x, y) is the bottom-left corner of the rectangle:

```kotlin
PdfBuilder()
    .page {
        drawImage(photo, x = 100.0, y = 500.0, width = 200.0, height = 200.0)
    }
    .build()
```

When several pages draw the same `PdfImage` object, the PDF holds the image once.

## Pages of other formats

`addDocument` takes the pages of any document that KitePDF opens: an EPUB, an XPS file, a comic, an SVG image or another PDF. Text stays text, shapes stay shapes, and a JPEG goes in as the file it was. To turn one document into a PDF, [`convertTo`](converting.md) is shorter.

```kotlin
import io.github.yuroyami.kitepdf.document.KiteDoc

val book = KiteDoc.open(epubBytes)
val pdf = PdfBuilder()
    .addDocument(book)
    .addDocument(KiteDoc.open(svgBytes), pages = listOf(0))
    .build()
```

The links between the pages, the outline, the page labels of a PDF, the title, the authors, the language and the reading direction come along. A title that you set first stays.

`addPage` takes one page:

```kotlin
val cover = PdfBuilder().addPage(book.pages[0]) { link ->
    val target = link.target ?: link.href?.let(book::bookmarkOf)
    target?.let { book.pageIndexOf(book.locate(it)) }
}
```

- The page keeps its own size. Pass a `width`, a `height` or both to change it: `addPage(page, width = 595.0, height = 842.0)` puts it on A4 as large as it goes, without stretching, in the middle.
- Links to addresses come along. The block says what page of the new PDF a link inside the document leads to, counted from 0, or `null` for no link. Without the block those links stay out.
- Pages of several documents can go into one PDF, and pages of your own can stand between them.
- The PDF holds each font, image and gradient once, however many pages use it, and only the glyphs that the pages draw.
- An effect that works on pixels, such as a blur filter of an SVG, becomes an image. So does what sits inside more than 24 transparency groups.
- A page of a PDF comes as it looks: its form fields and notes are part of the picture. To copy such a page with all that it has, use [`graftPage`](editing.md#pages).

A page longer or wider than 14,400 points gets larger units (`/UserUnit`), so it keeps its size on paper. You still give all numbers in points.

`drawing` puts such a page inside a page of your own. The rectangle starts at its lower left corner, and the height follows from the width:

```kotlin
val logo = KiteDoc.open(svgBytes).pages[0]
val builder = PdfBuilder()
repeat(3) { i ->
    builder.page {
        drawing(logo, x = 72.0, y = 720.0, width = 90.0)
        text(StandardFont.Helvetica, 12.0, 72.0, 690.0, "Page ${i + 1}")
    }
}
```

The logo is in the file once.

## Large documents

`PdfBuilder.write` sends each page to a sink when it is done. A long book then needs the memory of one page and of the fonts:

```kotlin
import java.io.FileOutputStream

FileOutputStream(target).use { out ->
    PdfBuilder.write({ bytes, offset, length -> out.write(bytes, offset, length) }) {
        setInfo(title = "All of it")
        addDocument(book)
    }
}
```

Call `encrypt` before the first page. `attach`, `xmpMetadata`, and the tags and annotations of a page need the whole file and are not available here. The `link` of the builder works.

## Drawing with a canvas

`KiteCanvas` is what every KitePDF renderer draws on. `drawnPage` gives you one that writes a page, so code that draws on a screen can also make a PDF. Its origin is the top left corner and y runs down:

```kotlin
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitepdf.core.render.RgbColor

builder.drawnPage(width = 400.0, height = 300.0) { canvas, ctm ->
    val triangle = KitePath.Builder().apply { moveTo(200.0, 50.0); lineTo(350.0, 250.0); lineTo(50.0, 250.0); close() }.build()
    canvas.fillPath(triangle, ctm, RgbColor(0.8, 0.1, 0.1), evenOdd = false, alpha = 0.5)
}
```

- `drawing(x, y, width, height) { canvas, ctm -> }` does the same for a part of a page. A blend mode there mixes with what the page painted under the drawing, not with the white paper.
- When a block cannot hold the drawing, for example in a suspend function, get a canvas from `newPageCanvas(width, height)`, draw on it, and add it with `addPage(canvas)`.

`drawingOptions` says how drawings and pages of other formats go into the file. It counts for what you add after it:

```kotlin
builder.drawingOptions(
    PdfDrawingOptions(
        textAsOutlines = false,   // true writes the shapes of the letters, which nobody can search or copy
        pixelsPerPoint = 3.0,     // the resolution of what can only be an image: 3.0 is 216 dpi
        jpegQuality = 85,         // JPEG for those images; without it they keep every pixel
        onWarning = { println(it) },
    ),
)
```

!!! note
    Text without a font of its own, as in many EPUB files, takes the fonts that KitePDF brings. A letter that they do not have, such as an Arabic one, does not show, and `onWarning` tells you. Pass `hostOutlines` to take the shapes of such letters from the fonts of the device.

## Links and annotations

`link` makes a rectangle of the page open an address or another page of the document, counted from 0. The rectangle is in points from the lower left corner. `annotate` adds any [annotation](editing.md#annotations):

```kotlin
import io.github.yuroyami.kitepdf.core.KiteRectangle

PdfBuilder()
    .page {
        text(StandardFont.Helvetica, 12.0, 72.0, 700.0, "Chapter 2")
        link(KiteRectangle(72.0, 696.0, 130.0, 712.0), toPage = 1)
        link(KiteRectangle(72.0, 660.0, 200.0, 676.0), "https://example.com")
    }
    .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Chapter 2") }
    .build()
```

A link draws nothing of its own. `toPage` can be a page that you add later, but it must be there when `build()` runs.

The builder has `link` too, for a page that another document or a canvas drew. It puts the link on the last page, or on the one that `page` names:

```kotlin
builder.addPage(book.pages[0]).link(KiteRectangle(72.0, 696.0, 135.0, 712.0), "https://example.com/")
```

## Tagged documents

A screen reader follows the structure of a PDF: which text is a heading, what a picture shows, which cells make a row. `tagged` gives what its block draws a place in that structure, and `artifact` marks what is no part of the document, such as a rule or a page number:

```kotlin
val bytes = PdfBuilder()
    .language("en")
    .setInfo(title = "Invoice 1042")
    .page {
        tagged(PdfTag.H1) { text(font, 24.0, 72.0, 760.0, "Invoice 1042") }
        tagged(PdfTag.P) { paragraph(shaped, 11.0, x = 72.0, y = 400.0, width = 450.0, height = 330.0, text = body) }
        tagged(PdfTag.Figure, alt = "Bar chart of the monthly cost") { drawImage(chart, 72.0, 200.0, 400.0, 150.0) }
        tagged(PdfTag.Table) {
            tagged(PdfTag.TR) {
                tagged(PdfTag.TH) { text(font, 11.0, 72.0, 180.0, "Item") }
                tagged(PdfTag.TH) { text(font, 11.0, 272.0, 180.0, "Price") }
            }
            tagged(PdfTag.TR) {
                tagged(PdfTag.TD) { text(font, 11.0, 72.0, 160.0, "Paper") }
                tagged(PdfTag.TD) { text(font, 11.0, 272.0, 160.0, "12.00") }
            }
        }
        artifact { text(font, 9.0, 300.0, 30.0, "1") }
    }
    .build()
```

- Elements read in the order of the calls, wherever they stand on the page. They nest, so a row holds its cells.
- `tagged` returns the element. `continued(element) { }` draws more of it, on a later page too, for a paragraph or a table that a page break cuts.
- A `link` inside `tagged(PdfTag.Link)` belongs to that element.
- `PdfTagAttributes` says which cells a header cell is for, how many rows and columns a cell spans, and where a figure stands.
- Tag everything, or mark it as an artifact: what is neither has no place in the reading order.

For PDF/UA-1, a document needs five more things, and KitePDF writes what the standard asks of the rest:

- Every font is embedded, so use `EmbeddedFont` or `ShapedFont` and no `StandardFont`. The fonts have every character of the text: the empty box that stands for a missing one is not allowed.
- `setInfo` gives a title, and `language` the language.
- Every `Figure` and `Formula` has an `alt`.
- Every `link` stands inside `tagged(PdfTag.Link)`, so an artifact, such as the header or the footer of `pdfDocument`, has none.
- `xmpMetadata` sets a packet with the title and the mark `pdfuaid:part` 1 of the namespace `http://www.aiim.org/pdfua/ns/id/`.

KitePDF does not check a document against PDF/UA. Use [veraPDF](https://verapdf.org) for that: `verapdf --flavour ua1 invoice.pdf`.

## How the document opens

```kotlin
import io.github.yuroyami.kitepdf.PageLayout
import io.github.yuroyami.kitepdf.PageMode
import io.github.yuroyami.kitepdf.PdfViewerPreferences

builder
    .language("ar")                        // what a screen reader goes by
    .pageLayout(PageLayout.TwoPageRight)   // two pages side by side, the first one alone
    .pageMode(PageMode.UseOutlines)        // with the outline open
    .viewerPreferences(PdfViewerPreferences(direction = PdfViewerPreferences.ReadingDirection.RightToLeft))
```

## Password protection

`encrypt` protects the new document with AES-256. The user password and the owner password both open the file. The permissions ask readers not to print, copy or change the document, but a reader can ignore them (see [Permissions](reading.md#permissions)).

!!! warning
    Pass a random source that is secure for cryptography. The builder makes the file key from it. `Random.Default` is not secure. A seeded `Random(seed)` is good only for test files.

```kotlin
import io.github.yuroyami.kitepdf.PdfPermissions
import kotlin.random.asKotlinRandom

// On the JVM and Android
val secureRandom = java.security.SecureRandom().asKotlinRandom()

val bytes = PdfBuilder()
    .page {
        text(StandardFont.Helvetica, 12.0, 72.0, 700.0, "Confidential")
    }
    .encrypt(
        userPassword = "user-pass",
        ownerPassword = "owner-pass",
        permissions = PdfPermissions.allowAll.copy(canModifyContents = false),
        random = secureRandom,
    )
    .build()
```

## Compression

`build()` compresses the content stream of each page. `build(compress = false)` leaves the content streams as plain text, so you can read them in a text editor. Images, embedded fonts and drawings inside a page are compressed either way.

`buildTo(sink)` writes the file into a `KiteByteSink` instead of an array.

## A complete page

An invoice page with a colored header, a line and a small table:

```kotlin
import io.github.yuroyami.kitepdf.writer.PdfBuilder
import io.github.yuroyami.kitepdf.writer.StandardFont
import java.io.File

fun main() {
    val pdf = PdfBuilder()
        .setInfo(title = "Invoice 123", author = "Example Shop", creator = "MyApp/1.0")
        .page {
            // A blue header box
            setFillRgb(0.2, 0.4, 0.8)
            rectangle(0.0, 650.0, 612.0, 142.0).fill()

            // The title in white
            setFillRgb(1.0, 1.0, 1.0)
            text(StandardFont.HelveticaBold, 36.0, 50.0, 730.0, "INVOICE")
            text(StandardFont.Helvetica, 14.0, 50.0, 690.0, "Invoice 123")

            // The customer in black
            setFillRgb(0.0, 0.0, 0.0)
            text(StandardFont.Helvetica, 12.0, 50.0, 600.0, "Bill to:")
            text(StandardFont.Helvetica, 11.0, 50.0, 580.0, "Jane Doe")

            // A gray line
            setStrokeRgb(0.8, 0.8, 0.8)
            setLineWidth(1.0)
            moveTo(50.0, 540.0).lineTo(562.0, 540.0).stroke()

            // The table header on a light gray band
            setFillRgb(0.95, 0.95, 0.95)
            rectangle(50.0, 520.0, 512.0, 20.0).fill()
            setFillRgb(0.0, 0.0, 0.0)
            text(StandardFont.HelveticaBold, 11.0, 60.0, 528.0, "Description")
            text(StandardFont.HelveticaBold, 11.0, 350.0, 528.0, "Unit price")
            text(StandardFont.HelveticaBold, 11.0, 450.0, 528.0, "Qty")
            text(StandardFont.HelveticaBold, 11.0, 500.0, 528.0, "Total")

            // One row
            text(StandardFont.Helvetica, 10.0, 60.0, 500.0, "Consulting")
            text(StandardFont.Helvetica, 10.0, 350.0, 500.0, "$150.00")
            text(StandardFont.Helvetica, 10.0, 450.0, 500.0, "8")
            text(StandardFont.Helvetica, 10.0, 500.0, 500.0, "$1,200.00")
        }
        .build()

    // JVM only. On other targets, save the bytes with the platform's file API.
    File("invoice.pdf").writeBytes(pdf)
}
```

## See also

- [Reading PDFs](reading.md)
- [Editing and redaction](editing.md)
- [Headless rendering](rendering.md), to turn a page into an image
