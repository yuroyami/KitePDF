# Editing and redaction

`doc.edit()` gives a `PdfEditor` for a document that you [opened](reading.md#opening-a-pdf). The editor collects your changes and writes them when you save. The `PdfDocument` itself does not change.

```kotlin
val doc = PdfDocument.open(pdfBytes)
val editor = doc.edit()
editor.setInfo(title = "Processed")
editor.stampPage(doc.pages[0]) {
    setFillRgb(0.8, 0.1, 0.1)
    text(StandardFont.HelveticaBold, 48.0, 120.0, 400.0, "DRAFT")
}
val updated = editor.saveIncremental()
```

The editor saves in one of two ways:

| Save | What it writes | Use it for |
| --- | --- | --- |
| `saveIncremental()` | The original bytes, then the changes at the end | Form filling, stamps, metadata, page changes, signing |
| `saveRewritten()` | A new file with only the objects that the document still uses | Redaction, a smaller file |

[Save modes](#save-modes) tells more about each one.

## Forms

### Values that the reader is filling in

`PdfFormState` holds what a form shows now, while someone fills it in. It keeps the current value of each field, and the renderer draws from it. It does not change the file:

```kotlin
val state = PdfFormState(doc)
state.setValue("employee.name", "Jane Doe")
state.setHidden("manager_only", true)

// The box shows Jane Doe
page.renderTo(canvas, ctm, state)
// Still the value in the file
doc.formField("employee.name")?.value
```

- `state.onChange { }` tells you about each change, so a viewer can redraw only the fields that changed. It returns a function that stops the listening.
- `state.reset(name)` gives one field the value in the file again. `resetAll()` does this for every field.
- `state.resetForm()` gives fields their default values, as a reset button does.
- `setReadOnly` and `isReadOnly` change and read whether the reader can edit a field.

A form field that has no appearance of its own draws from its other entries: the background and the border from `/MK`, and the value in the font of `/DA`.

### Save the values to a file

The editor has one method for each type of field:

| Method | Field type |
| --- | --- |
| `setTextFieldValue(field, value)` | Text |
| `setCheckbox(field, checked)` | Check box |
| `setButtonValue(field, exportValue)` | Radio group. The value is a button's state name, or one of `field.options` for a group with `/Opt`, which selects the button at that index. `"Off"` clears the group, and a value that names no button throws `IllegalArgumentException`. |
| `setChoiceValue(field, value)` | Drop-down list and list box, one value |
| `setChoiceSelection(field, selection)` | List box with several selected options, from a `PdfChoiceSelection` |

!!! warning
    Each method throws `IllegalArgumentException` for a field of another type, or for a field that has no indirect reference. `setTextFieldValue` also throws for a field whose widget has no `/Rect`, because the editor needs the rectangle to draw the value.

```kotlin
val doc = PdfDocument.open(formBytes)
val editor = doc.edit()

for (field in doc.formFields) {
    if (field.type == PdfFormField.FieldType.Text) {
        val newValue = when (field.fullyQualifiedName) {
            "employee.name" -> "Alice Johnson"
            "employee.date" -> "2025-06-17"
            else -> null
        }
        if (newValue != null) {
            editor.setTextFieldValue(field, newValue)
        }
    }
}

val filled = editor.saveIncremental()
```

`setTextFieldValue` does these things:

- It sets the value of the field (`/V`).
- It draws a new appearance for the value, with the font size and the color from the field's `/DA`. A multiline field wraps the value at its width and starts at the top. A single-line field draws one line in its middle. `/Q` sets the alignment of each line.
- For a rich text field (`isRichText`), it also writes the value as the rich value (`/RV`), one paragraph for each line.
- When the form has `/NeedAppearances true`, the stored appearances can be old. The editor then draws the other fields too, from their own values, and sets the flag to false. A form without the flag keeps the appearances of its other fields.

!!! warning
    The new appearance draws in the font of the form's `/DR` that the field's `/DA` names, when that is a simple font with WinAnsiEncoding, and measures it with its standard 14 metrics when it is one of them. Any other font, such as a Type0 or a symbolic one, falls back to Helvetica through WinAnsiEncoding. Neither has letters outside WinAnsi (see [Standard fonts](writing.md#standard-fonts)). A field whose value needs them gets no appearance, and the form gets `/NeedAppearances true`, so that a reader draws the value in a font of its own. Give a font to draw it yourself.

`setTextFieldValue`, `setChoiceValue`, `setChoiceSelection`, `importFormData` and `applyFormState` take a `font` of the app, which the editor embeds. An `EmbeddedFont` draws one glyph a character, which is right for Cyrillic, Greek and Chinese. A `ShapedFont` of the `kitepdf` module also joins and orders the letters of Arabic, Hebrew, Indic and Thai text:

```kotlin
val font = ShapedFont.load(notoNaskhBytes)
editor.setTextFieldValue(doc.formField("name")!!, "مرحبا", font)
```

`PdfNewAnnotation.FreeText` has the same `font` parameter.

A check box or a radio button that has no appearance of its own gets one, from its `/MK` background and border and the mark that `/MK /CA` names. Without that appearance, a ticked box stays blank in a reader that does not draw appearances of its own. The editor draws a mark only where the file tells which button owns which value: a field with one button owns the value that you set, and the buttons of a radio group take their names from `/Opt`. A radio group that has neither keeps its appearances as they are.

`PdfFormState` does not write a file. `applyFormState` stores everything that the reader changed in it, with all the selected options of a list box:

```kotlin
val editor = doc.edit()
val skipped = editor.applyFormState(state)
val saved = editor.saveIncremental()
```

It returns the names of the fields that it did not store. A password field is always one of them, as the note to Table 228 advises.

A password field draws one asterisk a character, never its value, in the appearance that `setTextFieldValue` writes, on the page in the viewer, and in the viewer's accessibility tree. `setTextFieldValue` still stores the value in `/V` when you call it.

### Exchange form data

`exportXfdf()` and `exportFdf()` write the values of a form as XFDF or FDF, the formats Acrobat and back offices exchange form data in, and `importFormData` applies such a file to a form:

```kotlin
val xfdf = filled.exportXfdf(sourceFile = "application.pdf")

val skipped = template.edit().run {
    val names = importFormData(xfdf.encodeToByteArray())
    saveIncremental().also { /* ... */ }
    names
}
```

- Each value goes to the field of its fully qualified name through the field setters, so the appearances are written. A check box or radio button takes its export value, a list box several values.
- `importFormData` returns the names it could not apply: a field the form does not have, or a value that names no state of its button.
- XFDF annotations are not read.

### Flatten a form

`flatten()` draws the appearance of each field and annotation into the page content and takes it off the page, so a filled form is final and looks the same in every reader:

```kotlin
val out = doc.edit().apply {
    setTextFieldValue(doc.formField("Name")!!, "Ada")
    flatten()                       // every page, what prints
}.saveRewritten()
```

- `FlattenMode.Print`, the default, draws what prints; `FlattenMode.Display` draws what shows on screen. A hidden annotation, and one the mode leaves out, stays an annotation.
- `widgetsOnly = true` flattens only the form; links and popups always stay.
- A field whose widgets are all flattened leaves the form, and a form with no field left goes. An annotation with no appearance stays, since nothing would draw it.
- An `/XFA` entry, which repeats the values of the form in XML, goes once a field is flattened, redacted or removed or gets a new value, since the editor does not write that XML. The form works without it. For a signed form, `validate` counts the loss of `/XFA` as a part of filling the form in.
- `flatten()` also takes the pages that this editor added. `flatten(page)` flattens one page.
- An annotation on a layer stays on it, so it shows only while the layer does.

## Stamps and watermarks

`stampPage` draws over a page and keeps what the page already draws. The block uses the same drawing calls as [`PdfBuilder`](writing.md#shapes-and-colors), in the same coordinates:

```kotlin
// A watermark on every page
for (page in doc.pages) {
    editor.stampPage(page) {
        setFillGray(0.7)
        text(StandardFont.Helvetica, 20.0, 50.0, 50.0, "Confidential")
    }
}
```

A stamp can hold all that a new page can: standard and embedded fonts, images, see-through colours with `setAlpha`, and a page of any other format. This puts an SVG logo on every page, and the file holds the logo once:

```kotlin
val logo = KiteDoc.open(svgBytes).pages[0]
for (page in doc.pages) {
    editor.stampPage(page) {
        setAlpha(0.4)
        drawing(logo, x = 400.0, y = 30.0, width = 120.0)
    }
}
```

[Drawing with a canvas](writing.md#drawing-with-a-canvas) works in a stamp too, and `editor.drawingOptions` says how drawings go into the file. `stampPage` also takes the index of a page, counted from 0.

- The page content and the stamp each run between their own save and restore, so a setting of the page does not change the stamp.
- A second stamp on the same page goes over the first one. It does not replace it.
- The editor adds the fonts, images and drawings of the stamp to the resources of the page, with names that do not clash with the names of the page.

An approval box with a date:

```kotlin
val editor = doc.edit()
editor.stampPage(doc.pages[0]) {
    // The box
    setLineWidth(1.5)
    setStrokeRgb(0.0, 0.0, 0.0)
    rectangle(400.0, 700.0, 150.0, 80.0).stroke()

    // The text in the box
    setFillRgb(0.2, 0.2, 0.2)
    text(StandardFont.HelveticaBold, 12.0, 410.0, 760.0, "APPROVED")
    text(StandardFont.Helvetica, 10.0, 410.0, 740.0, "2025-06-17")
}
val stamped = editor.saveIncremental()
```

## Annotations

`addAnnotation` adds an annotation to a page and returns its reference, and `removeAnnotation` takes it off again. Each annotation gets its own appearance stream, so other viewers draw it as KitePDF does.

```kotlin
val editor = document.edit()
val page = document.pages[0]
// A quad is eight numbers: upper left, upper right, lower left, lower right, in page space.
val note = editor.addAnnotation(page, PdfNewAnnotation.Highlight(listOf(72.0, 700.0, 300.0, 700.0, 72.0, 686.0, 300.0, 686.0)))
editor.addAnnotation(page, PdfNewAnnotation.Text(KiteRectangle(20.0, 760.0, 40.0, 780.0), "Check this paragraph"))
editor.addAnnotation(page, PdfNewAnnotation.Link(KiteRectangle(72.0, 600.0, 200.0, 614.0), "https://example.com"))
editor.removeAnnotation(page, note)
val bytes = editor.saveRewritten()
```

The subtypes are `Highlight`, `Underline`, `StrikeOut`, `Squiggly`, `Text`, `FreeText`, `Ink`, `Square`, `Circle`, `Line`, `Polygon`, `PolyLine`, `Stamp`, `FileAttachment`, `Link` and `PageLink`, which is a link to another page. The `color` of a `FreeText` is its border and `background` fills it. A search hit's quads are in display space; turn each one into page space with `page.displayToPage(quad)` before you pass it.

`removeAnnotation` also takes the popup of a comment and its review states off the page. A reply stays, as a comment of its own. A form widget leaves the form with its field, or alone when the field has other widgets. As with a removed page, only `saveRewritten()` takes the content out of the file.

A comment can name its author, a date, an opacity and the comment it answers. `PdfAnnotation.info` reads them back:

```kotlin
val first = editor.addAnnotation(page, note, PdfAnnotationInfo(author = "Ada", opacity = 0.5))
editor.addAnnotation(page, reply, PdfAnnotationInfo(author = "Grace", replyTo = first))

// Draw another text or colour in place of an annotation. It keeps its author and its replies.
editor.updateAnnotation(first, changedNote)
```

## Page content

`editPageContent` gives you the operations of a page's content stream as a list. Your function returns the list to write back, so you can remove, reorder or keep operations:

```kotlin
// Remove all text from a page
editor.editPageContent(doc.pages[0]) { ops ->
    ops.filter { it.operator !in setOf("Tj", "TJ", "'", "\"") }
}

// The same, in one call
editor.removeAllText(doc.pages[0])
```

- Each call gets the content as the earlier calls on the same editor left it, so the calls add up in order.
- An operation that you add can use only the resources that the page already has. To draw with a new font, use [`stampPage`](#stamps-and-watermarks).
- `removeAllText` is not redaction. It removes every text operator of the page, and it keeps the images and the paths.

## Pages

The editor can rotate, remove, reorder and copy pages:

```kotlin
val editor = doc.edit()

// Turn page 1 by 90 degrees clockwise
editor.rotatePage(doc.pages[0], 90)

// Remove page 3
editor.removePage(doc.pages[2])

// Add page 1 of another document at the end
editor.appendPage(other, sourceIndex = 0)

// Add all pages of another document at the end
editor.mergeDocument(other)

val bytes = editor.saveIncremental()
```

| Method | What it does |
| --- | --- |
| `rotatePage(page, degrees)` | Sets the rotation of the page. The angle must be a multiple of 90. |
| `removePage(page)` | Removes the page. The last page cannot go. |
| `appendPage(source, sourceIndex)` | Copies a page of another document to the end. |
| `mergeDocument(source)` | Copies every page of another document to the end, with its bookmarks. |
| `graftPage(source, sourceIndex)` | Copies a page of another document and returns its reference, but does not add it to the pages. |
| `insertPageAt(position, pageRef)` | Puts a page reference from `graftPage` at a position, counted from 0. |
| `setPageOrder(refs)` | Makes the pages exactly this list of references. Leave a page out to remove it. |

A copied page looks as it does in its source, with one exception: the output intents of the source stay behind, so colors in `DeviceCMYK` that the source gives a profile for take the ones of this document. It brings what it uses (fonts, images, content, annotations and their appearances) and nothing else. An editor copies a font or an image of one source once, however many pages use it.

The page calls (`stampPage`, `rotatePage`, `editPageContent`, `redactRegions`, `addAnnotation`, `removeAnnotation`, `flatten`) also take the reference that `appendPage` and `graftPage` return, so you can change a page that you just added:

```kotlin
val added = editor.appendPage(other, sourceIndex = 0)
editor.rotatePage(added, 90)
```

- **Links.** `mergeDocument` keeps the links between the pages it copies, and the bookmarks. `mergeDocument(other, "Part 2")` puts them below one new bookmark. After `appendPage` or `graftPage`, a link to another page of the source has no destination.
- **Form fields.** The fields of a copied page join the form, with the look they had. A field whose name is taken gets a number at the end of its name, such as `name_2`, because two fields with one name share one value.
- **Layers.** A layer that the source hides stays hidden, and `optionalContent` lists it.
- **Tags.** The structure tree of the source stays behind, so a copied page is not tagged.
- **Page labels.** A page keeps its label when pages before it come or go. A copied page brings the label it had, or has none, and a document without page labels gets none.

After `saveIncremental()`, a removed page stays in the bytes of the file. `saveRewritten()` drops it, even when a bookmark, a link, an action, `/OpenAction`, a named destination or a structure element still names it: each such reference is written as `null`, which readers take as no destination. The form fields of the page go with it, and so does the text that a tagged PDF keeps for its content (`/Alt`, `/ActualText`, `/E` and `/T`).

## Metadata

`setInfo` changes only the values that you pass. It keeps every other entry of the document information:

```kotlin
editor.setInfo(
    title = "Annual Report",
    author = "Finance Dept",
    subject = "FY2025",
    keywords = "financial, annual",
    creator = "MyApp v1.0",
    producer = "KitePDF",
)
```

`setInfo` keeps the XMP packet in step. `setXmpMetadata(xml)` replaces the packet with your own.

## Attachments, outline and page labels

```kotlin
// An attachment, associated with the document as Factur-X asks
editor.setAttachment("factur-x.xml", xmlBytes, mimeType = "text/xml", relationship = "Data")
editor.removeAttachment("old.txt")

// The outline: titles and targets; the editor builds the links
editor.setOutline(listOf(
    PdfOutlineItem("Introduction", pageIndex = 0),
    PdfOutlineItem("Chapter 1", pageIndex = 2, top = 700.0, children = listOf(PdfOutlineItem("1.1", pageIndex = 3))),
))

// Page labels: i, ii, then 1, 2, 3
editor.setPageLabels(listOf(PdfPageLabel(0, PdfPageLabel.Style.LowercaseRoman), PdfPageLabel(2)))
```

- `setAttachment` replaces an attachment of the same name. The file gets its size, an MD5 checksum and an optional `modified` date. `relationship` also names it in the catalog's `/AF`.
- For a large file, give `setAttachment` a `KiteByteSource` in the place of the bytes, see [Large files](#large-files).
- `setOutline` replaces the whole outline. A page index counts the pages in the order the editor has them, so after `mergeDocument` an outline can point to each merged document. `open = false` folds an item.
- `setPageLabels` replaces the labels. The first range starts at page 0.

## Redaction

Redaction removes content from the file. It does not only paint a black box over it. The text, images and paths in a region go out of the content stream, so no tool can extract them:

```kotlin
val redactionRect = KiteRectangle(left = 100.0, bottom = 600.0, right = 300.0, top = 650.0)
editor.redactRegion(doc.pages[0], redactionRect)

// Several regions of one page
editor.redactRegions(
    doc.pages[0],
    listOf(
        KiteRectangle(100.0, 600.0, 300.0, 650.0),
        KiteRectangle(50.0, 400.0, 500.0, 450.0),
    ),
)

val bytes = editor.saveRewritten()
```

The rectangles are in the user space of the page, as `stampPage` and `addAnnotation` count: x to the right, y up, from the origin of the `/MediaBox`. `/Rotate`, `/CropBox` and `/UserUnit` play no part, so on a rotated, cropped or scaled page the corner you see is not (0, 0). The order of the corners does not matter.

What a search or a selection finds is in display space, with y down from the top left corner that you see. `redactHits` takes search hits as they are:

```kotlin
val page = doc.pages[0]
editor.redactHits(page, page.textContent().search("Jane Doe"))
```

The box of a hit is as tall as the font reaches, so in closely set text it touches the lines above and below. `redactHits` paints the whole box and removes the text of the line that was found, and the lines next to it stay. `redactRegions` with the same box takes them out too.

For any other rectangle, `page.displayToPage(rect)` and `page.pageToDisplay(rect)` convert between the two.

!!! warning
    Always save with `saveRewritten()` after a redaction. An incremental save keeps the original bytes, so the redacted content stays in the file. `saveIncremental()` throws `IllegalStateException` after a redaction.

### What redaction removes

- Text that meets a region. The text after it keeps its place.
- Images that meet a region, with their data. For a scanned page, which is one image, that removes the page, so pass `RedactImages.Pixels` to `redactRegion` or `redactRegions` to keep the image and blank only the pixels under each region. The copy is written with `/FlateDecode`, its soft mask loses the same pixels, and it keeps only the entries that draw it, not its `/Metadata`, `/Alternates` or `/PieceInfo`. An inline image, a stencil mask, an image with a stencil `/Mask`, a JPEG 2000 or JBIG2 image and a JPEG of four components are removed whole even then.
- Paths (fills, strokes and curves) whose ink reaches a region, with the width of the pen.
- Content in a form XObject, in the coordinates of each place that draws the form. When one form draws in several places, each place that needs a different redaction gets its own copy. A place that no region meets keeps the original form.
- Annotations that meet a region, with their text, appearance, actions and attached files.
- Form fields whose widget the redaction removes. The field leaves the form and loses its value, its default value, its options, its names and its appearance, and the form loses `/XFA`, which repeats the values. A dynamic XFA form has no fields on its pages, so a redaction cannot reach its content: do not redact such a file with KitePDF.

Then the editor paints an opaque black box over each region.

The editor empties each annotation and field that it takes off the page, and the rewrite leaves out the annotations. In a tagged PDF an element of the structure tree can name an image, a form or an annotation as its content. The rewrite keeps such a reference only where a page still shows the object, points it at the redacted copy where there is one, and takes the title, the alternative texts and the associated files off the element. The page also loses its thumbnail, its metadata, its page-piece data and its associated files (`/AF`).

Redaction removes too much rather than too little:

- A text run or a path that is partly in a region goes out whole.
- A path that also sets a clip keeps its shape and stops painting. The clip still cuts what comes after it.

Some large shapes stay under the black box, because they hide nothing that the box does not cover:

- A path is tested by its segments. So a background rectangle or a page border whose edges are outside every region stays. A fill or stroke in a tiling pattern colour is the exception: its cell paints everywhere inside the path, so it goes when its painted area meets a region, as an image does, and the pattern goes from the resources when nothing else paints with it.
- A shading (`sh`) paints its whole clip. It goes out when the edge of its clip meets a region or the clip is inside a region. A shading that covers the whole page stays.

A soft mask group (`/SMask` in an ExtGState) that paints into a region is redacted too, in a copy of its own that the page's `gs` then names, so the text a mask draws goes with the region.

!!! warning
    A tiling pattern that remaining content still paints with, such as text in that pattern colour elsewhere on the page, keeps its whole cell, the part under a region included. Check for it before you share a redacted file.

Redaction removes more than the region in some cases, as it removes too much rather than too little:

- An annotation whose `/Rect` the editor cannot read goes, as the renderer still draws it somewhere.
- A file attachment in a region takes its file out of the catalog's `/Names /EmbeddedFiles` tree too, so the document loses that attachment.
- A marked-content sequence that loses any of its content loses its `/ActualText`, `/Alt` and `/E` whole, inline or named, and so does every sequence around it, as that text spells out what the sequence drew.
- In a tagged PDF, the structure element that owns such a sequence, through the page's `/StructParents` and the `/ParentTree`, loses its `/ActualText`, `/Alt` and `/E` too, and so does every element above it that has them.
- A font that only the removed text used goes from the page or form's resources, with its program, or with every glyph procedure of a Type 3 font. A font the remaining text uses stays whole.
- A redacted page loses its thumbnail (`/Thumb`), which shows the page as it was, and its page-piece data (`/PieceInfo`), where an application such as Illustrator can keep the whole page, and its `/Metadata`. A redacted form XObject loses its `/PieceInfo` and `/Metadata` too.

### Several calls

The calls add up. A second region does not undo the first. A stamp or a content edit that you made before the redaction is redacted with the page. The black box of an earlier call is painted again with the new one, so a later call cannot uncover part of an earlier region.

## Save modes

### saveIncremental

`saveIncremental()` writes the original bytes, then the new and changed objects, a new cross-reference section and a trailer that points back to the original one (ISO 32000-1, 7.5.6).

- The original objects stay as they are.
- The file gets bigger with each save.
- A signature stays valid, because the bytes that it signs do not change.
- With no changes, it returns a copy of the original bytes.

### saveRewritten

`saveRewritten()` writes a new file. The file has only the objects that the catalog and the document information can reach, with new object numbers and no link to the original file.

- Objects that nothing uses any more, such as a replaced content stream, are dropped.
- A signature does not stay valid, because the signed bytes change.
- `saveRewritten(useObjectStreams = true)` packs the objects into compressed object streams.
- An encrypted document stays encrypted with its own password and permissions. `saveRewritten(useObjectStreams, keepEncryption = false)` writes a decrypted copy instead.

### The smallest file

`saveRewritten` takes a `PdfSaveOptions`. This writes the smallest file that every reader opens:

```kotlin
val bytes = editor.saveRewritten(PdfSaveOptions(PdfCompression.Flate, PdfJpegPacking.Progressive))
```

| Option | What it does |
| --- | --- |
| `compression = PdfCompression.Flate` | Compresses every stream again at the best level. Streams with no filter, LZW, run lengths or an ASCII filter become Flate streams. It also turns `useObjectStreams` on. |
| `compression = PdfCompression.Brotli` | The same with Brotli. See the warning below. |
| `jpegs = PdfJpegPacking.Baseline` | Packs the data of each JPEG image again. Every pixel stays the same. |
| `jpegs = PdfJpegPacking.Progressive` | The same, as a progressive JPEG where that is smaller. PDF has progressive JPEGs since version 1.3. |
| `useObjectStreams`, `keepEncryption` | As the parameters of the same name above. |

A stream or an image that does not get smaller keeps its bytes. So does a damaged one, and so do a metadata stream with no filter and a stream of more than 64 MiB.

A smaller file takes more time. Without an option, a save copies the streams and takes as long as before. A paper of 4.5 MB with photos (`public-joss-10131.pdf` of the test corpus), on the JVM on a busy machine:

| Save | Bytes | Time |
| --- | ---: | ---: |
| `saveRewritten()` | 4,551,688 | 0.1 s |
| `PdfJpegPacking.Baseline` | 4,306,995 | 0.4 s |
| `PdfJpegPacking.Progressive` | 4,163,070 | 0.9 s |
| `PdfCompression.Flate` | 4,441,445 | 6 s |
| `PdfCompression.Flate` and `PdfJpegPacking.Progressive` | 4,052,822 | 7 s |
| `PdfCompression.Brotli` and `PdfJpegPacking.Progressive` | 3,738,802 | 24 s |

!!! warning
    Few readers know Brotli. It is an extension of PDF 2.0 that the PDF Association published in 2026 ([BrotliDecode](https://pdfa.org/resource/extension-brotli/)). A reader without it shows empty pages or does not open the file. Use `PdfCompression.Brotli` only where you choose the reader, for example for files that your app shows with KitePDF. KitePDF reads Brotli streams everywhere, with no option.

### Large files

`saveIncremental` and `saveRewritten` also write to a `KiteByteSink`, one object after the other. With a document from a source and an attachment from a source, no array holds the file, which can then be larger than 2 GiB:

```kotlin
KiteFileSource(File("report.pdf")).use { report ->
    KiteFileSource(File("film.mp4")).use { film ->
        val editor = PdfDocument.open(report).edit()
        editor.setAttachment("film.mp4", film, mimeType = "video/mp4")
        FileOutputStream("report-with-film.pdf").use { out ->
            editor.saveIncremental { bytes, offset, length -> out.write(bytes, offset, length) }
        }
    }
}
```

`setAttachment` reads the source once, for the checksum, and the save reads it again. The file goes in with no filter. Do not write over the file that the document was opened from, because the save reads it.

## Encrypted documents

You can edit a document with AES encryption (AES-128 or AES-256) after you open it with its password. Pass a secure random source to `edit()`, because the editor encrypts each new object with a new random IV. `saveIncremental()` and `saveRewritten()` write the changes with the encryption of the document, so the same password opens the result:

```kotlin
import kotlin.random.asKotlinRandom

// On the JVM and Android
val secureRandom = java.security.SecureRandom().asKotlinRandom()

val doc = PdfDocument.open(encryptedBytes, password = "password")
val out = doc.edit(secureRandom).apply { setInfo(title = "Reviewed") }.saveIncremental()
```

`edit()` throws for a document with RC4 encryption, and for a document that did not open with its password. To make a new encrypted document, see [Password protection](writing.md#password-protection).

### Setting, changing and removing a password

`encrypt` gives a document new passwords and permissions, with AES-256, and `removeEncryption` takes the encryption off. Both apply at `saveRewritten()`, which writes every object again under the new key or in clear, and a new key gets a new `/ID`. `saveIncremental()` throws after either call, because the bytes already in the file keep their old encryption.

```kotlin
val doc = PdfDocument.open(bytes)
val restricted = PdfPermissions.allowAll.copy(canCopyContents = false)
val locked = doc.edit().apply { encrypt("user", "owner", restricted, random = secureRandom) }.saveRewritten()

val unlocked = PdfDocument.open(locked, password = "owner").edit(secureRandom).apply { removeEncryption() }.saveRewritten()
```

An encrypted document must have opened with its owner password, or with a user password whose permissions allow changes, or both calls throw. KitePDF enforces nothing else of the permissions: an app that opened a document with the user password decides what it lets the user do.

## Digital signatures

`PdfSigner` prepares a signature. KitePDF does no cryptography itself: your app makes the CMS signature (a DER `SignedData`), for example with `java.security` on the JVM:

```kotlin
val editor = doc.edit()
val signer = PdfSigner(doc, editor)

// Add an invisible signature field on the first page
signer.prepareSignature("Signature1")

// The file to sign, and the byte range that the signature covers
val target = signer.saveForSigning()
val cms = mySignedData(target.bytes, target.byteRange)

val signed = PdfSigner.embedSignature(target.bytes, target.byteRange, cms)
```

- `prepareSignature` takes a `rect` and a `pageIndex` for a visible field.
- When the form has an empty signature field of that name, `prepareSignature` signs it in its own place, and the signature takes over the `/Lock` of the field. It throws when the field is signed already or is of another type.
- `PdfSigner.Options` sets what the signature says about itself: `name`, `reason`, `location`, `contactInfo`, and `signingTime` as `/M`. Validators trust the signing time inside the CMS, so `/M` is optional.
- `certificationLevel` in the options makes a certification signature, which says what may change after it: 1 nothing, 2 filling in forms and signing, 3 also annotations. KitePDF writes the DocMDP reference and the catalog's `/Perms /DocMDP`, and refuses a certification for a document that is already signed, since it must be the first signature.
- A visible signature draws "Digitally signed by" the name, then the date, the reason and the location, in Helvetica. Pass `appearance` in the options to draw your own, in a box from (0, 0) to the width and height it gets:

```kotlin
val options = PdfSigner.Options(name = "Ada Lovelace", reason = "I approve", signingTime = PdfDate(2026, 9, 28, 12, 0, 0, 'Z', 0, 0))
signer.prepareSignature("Signature1", KiteRectangle(20.0, 20.0, 220.0, 80.0), pageIndex = 0, options = options)
```

- The CMS must fit in 16 KiB. For a bigger one, pass `placeholderSize` to `PdfSigner`.
- `prepareSignature` throws for an encrypted document.

### PAdES signatures

KitePDF writes the PDF side of the PAdES baseline levels; fetching from a timestamp authority, an OCSP responder or a CRL distribution point stays your app's job.

- B-B: pass `subFilter = "ETSI.CAdES.detached"` in `PdfSigner.Options`, and make a CAdES signature, with the ESS signing-certificate-v2 attribute.
- B-T: put the signature time-stamp token from your timestamp authority into the CMS as an unsigned attribute. `validate` reports it as `timestamp`.
- B-LT: `editor.addSecurityStore(certificates, crls, ocsps, signatures)` adds the validation data to the document security store, with a `/VRI` entry for each signature you pass, then save with `saveIncremental()`.
- B-LTA: `prepareDocumentTimestamp()` stages a document timestamp. `saveForSigning()` gives the bytes, your authority stamps their digest, and `embedSignature` takes its time-stamp token.

Each of these revisions leaves the signatures before it valid, and `validate` reports the store and the timestamp as permitted changes.

!!! warning
    Do not change the bytes between `saveForSigning()` and `embedSignature`. One changed byte makes the signature invalid.

To check a signed file, open it and call `validate` on its signature (see [Signatures](reading.md#signatures)).

## Raw objects

`allocateReference`, `addObject`, `updateObject` and `setTrailerEntry` change the objects of the file directly. They need an opt-in to `@KiteRawApi`, because a wrong object can make a file that readers refuse. `addFlateStream` adds a compressed stream and returns its reference, and takes the same opt-in.
