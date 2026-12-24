# XPS and OpenXPS

`kitepdf-xps` reads, creates and edits Microsoft XPS and OpenXPS packages, which are fixed-page documents. It also saves a page of any format that KitePDF reads as XPS. An `XpsDocument` is a `KiteDocument` with `KitePage` pages, so the Compose viewer, the headless renderers, search and text selection work on it as on the other formats.

## Open a document

```kotlin
import io.github.yuroyami.kitepdf.document.KiteDoc
import io.github.yuroyami.kitepdf.xps.XpsDocument

// When you do not know the format
val document = KiteDoc.open(bytes)

// When you know that the file is XPS
val xps = XpsDocument.open(bytes)
val firstPage = xps.pages.first()
println("${firstPage.displayWidth} x ${firstPage.displayHeight} points")
val text = firstPage.textContent().plainText
```

Add `io.github.yuroyami:kitepdf:0.15.0` for every format, or `io.github.yuroyami:kitepdf-xps:0.15.0` for XPS alone. `KiteDoc` checks a ZIP file for an XPS package before it tries the file as a comic archive, see [Loading a document](loading.md).

## Package and pages

- The pages follow the order of the package's fixed document sequence, also when the sequence has several documents.
- Relationships and part references resolve inside the package.
- KitePDF joins split OPC parts in order. It does not get resources from outside the package.
- KitePDF loads page markup and fonts when it needs them.

XPS markup uses units of 1/96 inch. The page API converts them to points (1/72 inch), as the other formats use. So rendering, text extraction, search and the viewer use the same coordinates for XPS as for PDF.

KitePDF skips each damaged drawing element on its own. A page that KitePDF cannot read keeps its place as an empty page, so the numbers of the later pages do not change. A package that has no sequence or page references that KitePDF can recover does not open.

## Links

`XpsPage.hyperlinks` gives each element that has a `FixedPage.NavigateUri` as a `KiteLink`. The `rect` of the link is the box of what the element draws, inside its clips, in points from the top-left corner of the page. A path counts when it has a fill or a stroke.

- A URI with a scheme (such as `https://`) goes outside the document. It is in `uri`.
- A relative URI goes to a place inside the package. It can name a page part, a fixed document, or an element by its `Name`, as the `LinkTarget` entries of the page references list it. `target` gives the page, and `targetY` gives the top of the named element on that page.

```kotlin
for (link in page.hyperlinks) {
    val uri = link.uri
    if (uri != null) {
        println("${link.rect} opens $uri")
    } else {
        println("${link.rect} goes to ${link.target} at ${link.targetY}")
    }
}
```

`KiteDocView` follows these links as it follows PDF links.

## What KitePDF renders

- Abbreviated and expanded path geometry.
- Glyph runs, with embedded TrueType and OpenType CFF fonts, TTC faces and obfuscated font resources.
- Resource dictionaries.
- Solid color brushes, gradient brushes with each spread method (pad, reflect and repeat), image brushes and visual brushes, with transforms and clipping.
- An image brush whose `ImageSource` names an ICC profile with `{ColorConvertedBitmap image profile}` reads its RGB samples through that profile. A profile for grey or CMYK samples is not applied yet.

Sideways text, synthetic font styles and the text boxes of extracted text are approximations. Transparency and gradients also depend on what the renderer of each platform can do. The [API reference of `kitepdf-xps`](https://yuroyami.github.io/KitePDF/api/kitepdf-xps/index.html) describes each brush.

KitePDF does not claim full XPS conformance. The open issues with the [`area:xps` label](https://github.com/yuroyami/KitePDF/issues?q=is%3Aissue+is%3Aopen+label%3Aarea%3Axps) list the parts of the format that it does not render yet. The format reference is [ECMA-388, Open XML Paper Specification](https://ecma-international.org/publications-and-standards/standards/ecma-388/).

## Create a document

```kotlin
val bytes = XpsBuilder()
    .metadata { title = "Report"; authors += "Ada"; language = "en" }
    .page(595.0, 842.0) {
        val face = font(ttfBytes)
        block(XpsBlock.Paragraph) { text("Results", 72.0, 90.0, face, 24.0) }
        rectangle(72.0, 100.0, 200.0, 2.0, fill = XpsBrush.Solid(RgbColor(0.8, 0.1, 0.1)))
        path("M72 130h100v60h-100z", stroke = XpsStroke(RgbColor.BLACK, width = 1.5, dashes = listOf(6.0, 3.0)))
        image(photo, 72.0, 220.0, 200.0, 150.0, description = "The test setup")
        link("https://example.org") { text("Read more", 72.0, 400.0, face, 11.0) }
    }
    .outline(listOf(XpsOutlineItem("Results", XpsLink.Page(0))))
    .build()
```

All measures are points from the top left of the page, with y down. The y of a text is its baseline. The same calls give the same bytes: KitePDF writes no time on its own, so set `created` and `modified` when you want them.

### The two flavours

| `XpsFlavor` | File | Opens in |
| --- | --- | --- |
| `OpenXps`, the default | `.oxps` | Windows 8 and later. It is the ECMA-388 standard. |
| `Microsoft` | `.xps` | Windows Vista and later, and older viewers. |

Pass it as `XpsBuilder(XpsFlavor.Microsoft)`. The markup is the same in both, in other namespaces. MuPDF 1.27 opens an OpenXPS file with pictures as a comic, so take the Microsoft flavour for that program.

### What a page can hold

| Call | What it does |
| --- | --- |
| `text`, `textWidth` | One line of text, in a font that you load. Kerning and marks come from the font, and a line can mix directions. `style` makes a bold or slanted face out of a plain one. |
| `glyphs` | Glyphs that your own shaper chose and placed. |
| `path`, `rectangle` | A shape with a fill, a stroke or both. A path is a string of path data or a `KitePath`. |
| `image` | A PNG, JPEG or TIFF, whose file goes in as it is, or another format that KitePDF decodes, which goes in as a PNG. |
| `group` | Content with a transform, a clip, an opacity or an opacity mask of its own. |
| `link` | Content that leads to an address, a page or a name. |
| `block` | A part of the reading order: a paragraph, a section, a list, a table, a figure, a header or a footer. Screen readers and copying use it. |
| `page` | A page of any other document, such as an SVG logo. |
| `canvas` | An `XpsCanvas`, for an app that draws by itself. |

A brush is a color, a linear or radial gradient, an image or a drawing (`XpsBrush.Visual`), and the last two can repeat as tiles. `shared(brush)` writes a brush once for all its uses on the page.

`contentBox`, `bleedBox`, `language`, `name` and `printTicket` are properties of the page. The builder takes a thumbnail and a print ticket for the whole file, and `newDocument()` starts a new fixed document in it, which a printer can treat as a job of its own.

### Fonts

`font(bytes)` takes a TrueType or OpenType font. `XpsTypeface.load` also takes a face of a collection. KitePDF embeds only the glyphs that the document uses, obfuscated as the standard says.

KitePDF follows the embedding rights of the font. A font whose licence forbids embedding is refused, and one that forbids subsets goes in whole. A font for preview and print only marks the file, and nobody may edit that document afterwards. KitePDF then refuses to edit it too.

!!! note
    `text` does not join Arabic letters or choose the forms that Indic scripts need. Shape such text yourself and give the result to `glyphs`, or draw it from a document that is laid out already, such as an EPUB.

## Save a page of another format as XPS

```kotlin
// All of a PDF, with its links and its outline
val xps = XpsBuilder().addDocument(pdf).build()

// Some pages, one after the other
val some = XpsBuilder().addDocument(pdf, pages = listOf(4, 0)).addPage(svg.pages[0]).build()
```

This works for every `KitePage`. Text stays text and can be searched, with an embedded font made of the letters that were drawn. Lines and gradients stay sharp, and a JPEG keeps its bytes.

XPS has no blend modes, no knockout groups and no color meshes. The area of such a drawing becomes a picture. `XpsDrawingOptions` says how:

- `pixelsPerPoint` is how many pixels each point of the page gets there. 3 is the default.
- `jpegQuality` from 1 to 100 makes those pictures JPEG files, and also the images that are no JPEG yet and have no transparency. The default, null, loses nothing.
- `hostOutlines` gives the outlines of text whose document embeds no font for it.

```kotlin
val small = XpsBuilder(options = XpsDrawingOptions(pixelsPerPoint = 2.0, jpegQuality = 80)).addDocument(pdf).build()
```

## Edit a document

`edit()` gives an `XpsEditor`. The document itself does not change.

```kotlin
val editor = XpsDocument.open(bytes).edit()

editor.metadata { title = "Final report" }
editor.removePage(3)
editor.movePage(from = 0, to = 2)
editor.insertPage(0, 595.0, 842.0) { text("Cover", 72.0, 200.0, font(ttfBytes), 40.0) }
editor.appendPages(KiteDoc.open(otherBytes))
editor.stampAbove(1) { group(opacity = 0.3) { text("DRAFT", 100.0, 400.0, font(ttfBytes), 90.0) } }

val saved = editor.save()
```

| Call | What it does |
| --- | --- |
| `metadata`, `outline(items)`, `flavor` | Change what the file says about itself, its outline and its form. |
| `addPage`, `insertPage` | Add a page that you draw, or a page of any document. |
| `appendPages`, `insertPages` | Add pages of another document. Pages of an XPS document come over as they are, with their fonts and links. |
| `removePage`, `keepPages`, `movePage`, `setPageOrder` | Take pages out or put them in another order. |
| `resizePage` | Change the size of a page, and with a transform its content too. |
| `stampAbove`, `stampBelow` | Draw over or under the content of a page. |

An index means the document as it is at that call, after the calls before it. Links and the outline follow the pages. A link to a page that is gone goes away. An outline entry with entries under it stays, and leads to the first of them.

Every part that no change touches keeps its bytes. In a part that changes, KitePDF keeps what it does not know. Fonts and images that no page uses any more are left out.

### Signatures

KitePDF does not check digital signatures and does not make them. `XpsDocument.isSigned` tells that a file has one. A signature does not survive a change, so `save()` leaves it out.

## Limits of writing

- The text of a scan that a PDF holds under its image does not go over, because it draws nothing.
- Vertical text looks right, but each character is an element of its own, so a search finds single characters only.
- The outline of a document that `appendPages` adds does not come along. `XpsBuilder.addDocument` takes it.
- A stamp is not in the reading order of the page.
- A fixed document whose fonts are for preview and print only throws `IllegalStateException` on an edit of its pages.
