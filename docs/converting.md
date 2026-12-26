# Converting between formats

`convertTo` saves a document of one format as another. It is in the `kitepdf` module, because it needs all formats.

```kotlin
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.document.KiteDocFormat
import io.github.yuroyami.kitepdf.document.convertTo

val source = KiteDoc.open(bytes)
val pdf = source.convertTo(KiteDocFormat.Pdf)
```

## What can become what

| From | PDF | XPS | EPUB, Kindle | CBZ | SVG |
| --- | --- | --- | --- | --- | --- |
| PDF | `edit()` | Yes | Pages | Images | One page |
| XPS, OpenXPS | Yes | `edit()` | Pages | Images | One page |
| EPUB | Yes | Yes | EPUB pages, with `fixedLayout = true`; Kindle always | Images | One page |
| FB2, MOBI, AZW3, CHM, HTML, text | Yes | Yes | Flowing text | Images | One page |
| CBZ, CBR, CB7 | Yes | Yes | Pages | `CbzDocument.edit()` | One page |
| SVG | Yes | Yes | Pages | Images | `SvgDocument.edit()` |

A document does not convert to the format that it has. The exception names the editor that saves it. `KiteDocFormat.Mobi` stands for a Kindle file in the KF8 format, an `.azw3`, and `kindleCompression = KindleCompression.HUFF_CDIC` makes it smaller. KitePDF does not write FB2, CHM, HTML or plain text.

## What goes along

| | PDF | XPS | EPUB or Kindle file of pages | EPUB or Kindle file of flowing text | CBZ | SVG |
| --- | --- | --- | --- | --- | --- | --- |
| Text | Yes | Yes | Yes | Yes | No | Yes |
| Shapes | Sharp | Sharp | Sharp | As in the book | Pixels | Sharp |
| JPEG files | Same bytes | Same bytes | Same bytes | Same bytes | Same bytes, for a page that is one image | Same bytes |
| Page size | Yes | Yes | To a whole pixel | No pages | As pixels | Yes |
| Links | Yes | Yes | Yes | Yes | No | To addresses |
| Outline | With its places | With its places | To the page | Yes | As bookmarks | No |
| Title, authors, language | Yes | Yes | Yes | Yes | Yes | Title |
| Reading direction | Yes | No | Yes | Yes | As manga | No |
| Page labels of a PDF | Yes | No | As the page list | No pages | No | No |

Nothing takes these along: form fields as fields, notes as notes, scripts, sound, video, attachments and signatures. A field or a note goes as it looks on the page.

The text of a scan lies unseen under its image. It goes along unseen, so a search still finds it.

!!! note
    KitePDF does not look at the permissions of an encrypted PDF here, as `extractText` does not. An app that wants to keep to them reads `PdfDocument.permissions` first.

## Options and results

With a sink you also get an account of what went wrong:

```kotlin
import io.github.yuroyami.kitepdf.core.KiteCancellation

var stopped = false
val result = source.convertTo(KiteDocFormat.Xps, sink) {
    pages = 0..9
    title = "The first ten pages"
    onProgress = { done, total -> println("$done of $total") }
    cancellation = KiteCancellation { stopped }
}
println("${result.pageCount} pages")
for (problem in result.problems) println("${problem.kind} on page ${problem.pageIndex}: ${problem.message}")
```

- `pages` takes any indices in any order. A link or an outline entry that leads to another page is left out.
- A page that cannot be drawn becomes an empty page of its size, and the other pages go on. The result has a problem of the kind `PageFailed` for it.
- `MissingLetter` says that no font has a letter. This happens with text whose document embeds no font for it. Pass `hostOutlines` to take such letters from the fonts of the device. Only the first page that needs a letter reports it.
- `Changed` says that the new format cannot say something as the page does.
- `cancellation` ends the work between two pages and inside a page, with a `CancellationException`. What the sink has then is no whole file.
- PDF, CBZ and EPUB go to the sink page by page. An XPS document stays in memory until its last page is done.

## To PDF and XPS

Every page keeps its size. `paperSize` puts each page on a sheet, as large as it goes without stretching. `scale` makes the pages larger instead:

```kotlin
import io.github.yuroyami.kitepdf.core.KitePaperSize

val onPaper = source.convertTo(KiteDocFormat.Pdf) { paperSize = KitePaperSize.A4 }
val poster = source.convertTo(KiteDocFormat.Pdf) { scale = 4.0 }
```

A pixel of an SVG image is 1/96 inch, so an image of 100 pixels becomes 75 points wide at the scale 1. A PDF page longer than 14,400 points gets larger units (`/UserUnit`), so it keeps its size.

`pdf` and `xps` run on the builder before the first page:

```kotlin
import kotlin.random.Random

val secret = source.convertTo(KiteDocFormat.Pdf) {
    pdf { encrypt("password", random = Random.Default) }
}
```

`Random.Default` keeps the example short. Pass a cryptographically secure source in an app.

To put several documents into one file, use [`PdfBuilder.addDocument`](writing.md#pages-of-other-formats) or [`XpsBuilder.addDocument`](xps.md#save-a-page-of-another-format-as-xps).

### Print a book

A book whose text flows is laid out for the sheet, with the font size and the margin that you give:

```kotlin
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubSettings

val book = EpubDocument.open(bytes)
val printed = book.convertTo(KiteDocFormat.Pdf) {
    paperSize = KitePaperSize.A5
    bookLayout = EpubSettings(fontSize = 11.0, margin = 48.0)
    pageNumber = { index, count -> "${index + 1} / $count" }
}
```

- `pageNumber` writes into the bottom margin. A result of `null` leaves a page without a number.
- `pages` counts the pages of this layout, not those of the book that is open.

## To EPUB

A document made of pages becomes a book of a fixed layout (EPUB 3.3, 8.2). Each page is an SVG drawing with its text over it, so a reader can search, select and listen:

```kotlin
import io.github.yuroyami.kitepdf.epub.EpubSpread

val pages = source.convertTo(KiteDocFormat.Epub) {
    epub { spread = EpubSpread.LANDSCAPE }
}
val pictures = source.convertTo(KiteDocFormat.Epub) {
    epub { asImages = true }
    images { dpi = 200.0 }
}
```

`asImages` puts an image of each page into the book. It is heavier, and looks the same in every reading system. The first page is also the cover.

A book of FB2, MOBI, AZW3, CHM, HTML or text keeps its flowing text:

```kotlin
val flowing = EpubDocument.openFb2(bytes).convertTo(KiteDocFormat.Epub)
```

KitePDF does not make flowing text out of pages. An EPUB with flowing text is an EPUB already, so it needs `fixedLayout = true` to become a book of pages.

## To CBZ

```kotlin
val comic = source.convertTo(KiteDocFormat.Cbz) {
    rightToLeft = true
    images { height = 2000 }
}
```

- `dpi`, `width` and `height` set the size. The default is 150 dpi.
- `format` is `Auto`, `Png` or `Jpeg`. `Auto` takes PNG for text and drawings and JPEG for photographs.
- A page that is one image and nothing else gives its JPEG file as it is. Set `keepOriginals = false` to draw it at the size that you ask for.
- `renderer` draws the pages with something else. The renderers of the platforms are faster, and they are no part of the `kitepdf` module:

```kotlin
import io.github.yuroyami.kitepdf.core.KitePage

fun fast(page: KitePage, scale: Double): ByteArray = TODO("a PNG, JPEG or WebP file from the renderer of your platform")

val quick = source.convertTo(KiteDocFormat.Cbz) {
    images { renderer = ::fast }
}
```

## To SVG

An SVG image is one page, so name it when the document has more:

```kotlin
val picture = source.convertTo(KiteDocFormat.Svg) { pages = listOf(3) }
```

[`toSvg`](svg.md) of a page has more options.

## Limits

- An effect that the new format does not have, such as a blend mode in XPS, becomes a picture of its area. `pixelsPerPoint` says how fine.
- The text in a book of pages is set in a font of the reading system. It lies over the drawing without a color, and each line is as wide as the drawn one, but its letters can stand a little beside those of the drawing.
- An image that several pages of such a book use is in the file once for each page.
- The page list of a printed edition, which an EPUB can have, does not become the page labels of a PDF.
- A page number is drawn over the page. A document without a margin has no room for it.
