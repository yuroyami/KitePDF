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

Add `io.github.yuroyami:kitepdf:0.16.1` for every format, or `io.github.yuroyami:kitepdf-xps:0.16.1` for XPS alone. `KiteDoc` checks a ZIP file for an XPS package before it tries the file as a comic archive, see [Loading a document](loading.md).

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
- Markup compatibility: `mc:AlternateContent` gives the first `mc:Choice` that names only XPS and OpenXPS namespaces, or else the `mc:Fallback`. `mc:Ignorable` and `mc:ProcessContent` apply to elements and attributes of other namespaces.
- Solid color brushes, gradient brushes with each spread method (pad, reflect and repeat), image brushes and visual brushes, with transforms and clipping.
- An image brush whose `ImageSource` names an ICC profile with `{ColorConvertedBitmap image profile}` reads its RGB samples through that profile. A profile for grey or CMYK samples is not applied yet.

Sideways text, synthetic font styles and the text boxes of extracted text are approximations. Transparency and gradients also depend on what the renderer of each platform can do. The [API reference of `kitepdf-xps`](https://yuroyami.github.io/KitePDF/api/kitepdf-xps/index.html) describes each brush.

### Limits

The size of the markup is the only limit on the elements of a page. What a small file can multiply has limits, so a hostile file ends in a short time:

- 250,000 tiles for one image or visual brush, and 500,000 for all the brushes of a page. Only the tiles inside the page box count. KitePDF draws a fine image pattern in blocks of many tiles, and each block counts as one tile.
- 500,000 steps for what the visual brushes of a page draw (an element, a brush or a glyph is one step) and for its resource dictionaries.
- 64 levels of nested elements and brushes, and 32 levels of nested resource dictionaries.

What is past a limit is left out, and `KiteWarnings` gets one message for each limit that a page reaches.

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
| `block` | A part of the reading order: a paragraph, a section, a list, a table, a figure, a header or a footer. See [Accessibility](#accessibility). |
| `page` | A page of any other document, such as an SVG logo. |
| `canvas` | An `XpsCanvas`, for an app that draws by itself. |

A brush is a color, a linear or radial gradient, an image or a drawing (`XpsBrush.Visual`), and the last two can repeat as tiles. `shared(brush)` writes a brush once for all its uses on the page.

`contentBox`, `bleedBox`, `language`, `name` and `printTicket` are properties of the page. The builder takes a thumbnail and a print ticket for the whole file, and `newDocument()` starts a new fixed document in it, which a printer can treat as a job of its own.

### Fonts

`font(bytes)` takes a TrueType or OpenType font. `XpsTypeface.load` also takes a face of a collection. KitePDF embeds only the glyphs that the document uses, obfuscated as the standard says.

KitePDF follows the embedding rights of the font. A font whose licence forbids embedding is refused, and one that forbids subsets goes in whole. A font for preview and print only marks the file, and nobody may edit that document afterwards. KitePDF then refuses to edit it too.

!!! note
    `text` does not join Arabic letters or choose the forms that Indic scripts need. Use `shapedText` or `paragraph` for such scripts.

### Shaped text and paragraphs

The `kitepdf` module shapes text for XPS as it does [for PDF](writing.md#shaped-text-and-paragraphs), with the same line breaks. Load the font as a `ShapedXpsFont`:

```kotlin
import io.github.yuroyami.kitepdf.writer.ShapedXpsFont
import io.github.yuroyami.kitepdf.writer.TextAlign
import io.github.yuroyami.kitepdf.writer.paragraph
import io.github.yuroyami.kitepdf.writer.shapedText

val naskh = ShapedXpsFont.load(ttfBytes)

XpsBuilder().page(595.0, 842.0) {
    shapedText(naskh, 24.0, 72.0, 100.0, "سلام")         // one line; returns its width
    val result = paragraph(
        naskh, 11.0, x = 72.0, y = 130.0, width = 300.0, height = 600.0,
        text = article, align = TextAlign.Justify, language = "ar",
    )
    // result.overflow is the text that did not fit: continue it on the next page.
}
```

- `y` of `shapedText` is the baseline, and `y` of `paragraph` is the top of the box. Both run down the page.
- An element of XPS runs in one direction, so a line that mixes directions becomes several elements. They follow the order of the text.

## Accessibility

`page.readingOrder()` gives what a screen reader says, and `KiteDocView` gives it to the screen reader. To make a document that reads well, say what each part of a page is:

```kotlin
XpsBuilder()
    .metadata { language = "en" }
    .page(595.0, 842.0) {
        val font = font(ttfBytes)
        block(XpsBlock.Paragraph) { text("Sales", 72.0, 72.0, font, 24.0, name = "Sales") }
        block(XpsBlock.List) {
            block(XpsBlock.ListItem) { text("May was the best month", 72.0, 110.0, font, 12.0) }
        }
        block(XpsBlock.Figure) {
            image(
                chart, 72.0, 140.0, 300.0, 200.0,
                description = "Sales by month",
                longDescription = "Sales rise from 10 kites in January to 50 in May.",
            )
        }
    }
    .outline(listOf(XpsOutlineItem("Sales", XpsLink.Name("Sales"))))
    .build()
```

- The blocks are heard in the order of the calls, whatever they cover on the page. What is in no block comes after them.
- A paragraph, a list item and a table cell are one item each. A figure is a picture, and the text in it follows.
- `description` is the name of a picture, and `longDescription` is heard after it. `path`, `image` and `group` take both. Describe a drawing of several paths once, on the `group` around them. A line or a frame needs no description, and is not heard.
- XPS has no headings. Text is a heading when an entry of the outline leads to it with the same words, and the level of the entry is that of the heading.
- `language` of the page, or of a run of `glyphs`, tells the screen reader which voice to use.

A document without this structure reads in the order of its markup, each `Glyphs` element as text of its own.

## Save a page of another format as XPS

```kotlin
// All of a PDF, with its links and its outline
val xps = XpsBuilder().addDocument(pdf).build()

// Some pages, one after the other
val some = XpsBuilder().addDocument(pdf, pages = listOf(4, 0)).addPage(svg.pages[0]).build()
```

[`convertTo`](converting.md) does this for a whole document, with a report of what went wrong. Pass `sizeOf` to `addDocument` to put each page on a sheet of another size.

This works for every `KitePage`. Text stays text and can be searched, with an embedded font made of the letters that were drawn. The text of a scan, which a PDF holds unseen under its image, goes along unseen. Lines and gradients stay sharp, and a JPEG keeps its bytes.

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

A digital signature does not survive a change, so `save()` leaves the signatures out. `XpsDocument.isSigned` tells that a file has one. Sign the saved file again.

### Save a small change in place

`saveInPlace` writes only what changed, behind the end of the file that the document was opened from. A new title for a file of hundreds of megabytes then takes a few kilobytes:

```kotlin
KiteFileTarget(file).use { editor.saveInPlace(it) }
```

No byte that is there now changes. When a write fails, KitePDF cuts the file to its old length, and it opens as before. What you replaced or removed stays in the file until the next `saveTo` into a new file: no reader shows it, but a tool can find it. So use `saveTo` when you take out something private.

A file that is cut off or damaged cannot be changed in place. `KiteFileTarget` is on the JVM, Android and the native targets. On another target, or for a file that your app reaches another way, implement `KiteByteTarget`.

## Signatures

`XpsDocument.signatures` lists the digital signatures of a document. `validate` checks one against the file:

```kotlin
// DER certificates that your app trusts
val anchors = listOf(rootCertificateDer)

for (signature in document.signatures) {
    val result = signature.validate(anchors)
    println("${result.signer?.commonName}: ${result.state}")
    result.detail?.let { println(it) }
}
```

`validate` calculates the hash of every signed part, so call it off the main thread. It gets nothing from the network.

`state` is what to show a reader. ECMA-388 defines the four states:

| State | Meaning |
| --- | --- |
| `Valid` | Nothing changed, the signature covers the whole document, and the signer is trusted. |
| `Questionable` | Nothing changed, but the certificate is not trusted or was revoked, or the document has something in it that KitePDF does not understand. Without trust anchors, a good signature gets this state. |
| `Broken` | Something changed, or the signature leaves out a part of the document, or KitePDF cannot check it. |
| `Incompliant` | Nothing changed, but the signature covers something that a signature of an XPS document must not cover. |

The result also gives:

- `status`: `Valid`, `DigestMismatch`, `Invalid`, `Unsupported` or `Malformed`, as for a [PDF signature](reading.md#signatures). It says only whether the signed parts are unchanged. Go by `state`: a signature can be sound and leave out a page.
- `changedParts`, `missingParts` and `unsignedParts`: which parts of the package changed, are gone, or belong to the document without being signed.
- `signer`, `chain`, `isTrusted` and `certificatesValidAtSigning`. Pass CRLs and OCSP responses as `revocationData` to get the `revocation` of each certificate. When the signature states no signing time that can be read, `certificatesValidAtSigning` is null, and the dates of the certificates do not count: an expired one can be trusted.
- `detail`: what is wrong. For a valid signature it says when SHA-1 was used, which no longer proves much, or that the dates of the certificates were not checked because there is no signing time.

Print tickets are not part of what must be signed, so a change of one leaves a signature valid.

### Signing a document

`XpsSigner` gives you the bytes to sign, and takes the signature back. The private key stays in your app. This is the whole way with `java.security`:

```kotlin
import java.io.FileInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature

val keyStore = KeyStore.getInstance("PKCS12").apply { load(FileInputStream("ada.p12"), password) }
val privateKey = keyStore.getKey("ada", password) as PrivateKey
val certificates = keyStore.getCertificateChain("ada").map { it.encoded }

val signer = XpsSigner(XpsDocument.open(xpsBytes), certificates, signingTime = System.currentTimeMillis() / 1000)
val value = Signature.getInstance("SHA256withRSA").run {
    initSign(privateKey)
    update(signer.signedBytes)
    sign()
}
val signedXps: ByteArray = signer.embed(value)
```

- `signer.method` says how to sign. By default it is `RsaSha256`, or for an elliptic curve key `EcdsaSha256`, `EcdsaSha384` or `EcdsaSha512` by its curve. Pass `method` for another, such as `RsaPssSha256`. An ECDSA value can be in the ASN.1 form that `java.security` gives.
- The signature covers all pages with their fonts, pictures and reading order, the outline and the signature requests. The title and the other core properties are signed too, unless you pass `signCoreProperties = false`.
- `signingTime` is needed, because every signature in this kind of file states a time. The signer states it, and nobody confirms it.
- A document can have several signatures. Sign the signed file again, and the first signature stays valid. `allowMoreSignatures = false` makes a signature the last one. `signer.brokenSignatures` lists the signatures that the new one breaks for that reason.
- `embed` checks the value against the certificate, and throws an `IllegalArgumentException` when it does not fit.
- The constructor throws an `IllegalStateException` when the document cannot be signed: when a part is missing, or when a page uses an extension of the format that KitePDF does not know.

### Asking for a signature

A document can ask for signatures, each with a name, a purpose and a place on a page. Add the requests before anybody signs, because they are signed too:

```kotlin
val asking = XpsDocument.open(xpsBytes).edit().apply {
    signatureRequest(XpsSignatureRequest(id = "Approval", signerName = "Ada Lovelace", intent = "I approve", pageIndex = 0, x = 72.0, y = 700.0))
}.save()

val open = XpsDocument.open(asking)
val request = open.signatureRequests.first { it.id == "Approval" }
val answer = XpsSigner(open, certificates, signingTime, request = request)
```

`XpsBuilder` has `signatureRequest` too. `signature.request` tells which request a signature answers. KitePDF draws nothing at the place of a request: draw a line or a field there yourself.

## Limits of writing

- Vertical text looks right, but each character is an element of its own, so a search finds single characters only.
- The outline of a document that `appendPages` adds does not come along. `XpsBuilder.addDocument` takes it.
- A stamp is not in the reading order of the page.
- A fixed document whose fonts are for preview and print only throws `IllegalStateException` on an edit of its pages.
