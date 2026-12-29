# Changelog

All notable changes to KitePDF are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- The `charOffset` of a word in an EPUB counts the text in the order of the document, so it stays the same at every font
  size and page size. Beside a float, around an inline-block that holds blocks, and in a table row that a page edge
  splits, a bookmark could go to other words after a reflow, and a highlight or a `KiteTextRange` had to look for its
  text again and could lose it. An offset that an earlier version saved can differ in a chapter with one of these, or
  with a box that is positioned, moved over other text or reordered.
- `KiteDocViewState.textRangeOf` gives a range for a selection that goes from one cell of a split table row to another
  cell on the next page.

## [0.16.1] - 2026-12-28

### Added

- `PdfEditor.redactHits` redacts what a search found. `PdfPage.displayToPage` and `pageToDisplay` convert a rectangle
  between display space, which a search hit counts in, and the user space of the page, which the editor counts in.
- `EpubScriptPolicy.documentMemoryLimitBytes` limits what the scripts of a book hold on the heap of the app, 96 MiB by
  default. A chapter that closed long ago and is not on screen then shows its own markup again, until it opens. A script
  that asks for more gets a `QuotaExceededError`.
- `KiteLinkAction.fromScript` and `KiteScriptHandler.onNavigationRequest` tell an address that a script opens on its own
  from one that the reader tapped.
- `EpubSettings.remoteResourcesFromScripts` lets the scripts of a book load from any address.

### Changed

- Once the scripts of a book run, only the web addresses that the files of the book name load through `resourceFetcher`
  or a media overlay.
- The viewer always asks before it opens an outside address that a script opens without a tap.
- A canvas of a book with thousands of drawings becomes one image. Without text outlines from the host, only the
  drawings between its texts do.

### Fixed

- `removeAnnotation` takes the popup of a comment along, and a widget takes its field out of the form.
- A form loses `/XFA` once a field of it is redacted, removed, flattened or gets a new value.
- An image blanked by a redaction keeps only the entries that draw it, and a redacted page loses its metadata. The
  structure element of redacted content loses its title, its alternative texts and its associated files too.
- A removed page takes its annotations and the text of its structure elements out of a tagged PDF, and no structure
  element keeps an object in the file that no page shows.
- A redaction takes the text that a form draws outside its `/BBox`, and a search hit in mirrored text that runs up the
  page has its box on its line.
- A path segment without a current point draws nothing on every canvas.
- Damaged PDF, FDF, ICC and Type 1 data opens and draws in time, and a Lab colour with a reversed range draws.
- `AwtCanvas` draws a curve that leads far off the page in time, and an SVG path that does not start with a move draws
  nothing.
- A chapter of an EPUB holds the files of its PNG, GIF, WebP and other images, and the pixels of the ones drawn last.
- The decoded content and text that the pages of a PDF keep have a limit of 16 MB.
- A Tibetan mark that the font splits into two parts stands under the mark before it again, not on the letter (#1474).
- A line of a book breaks at a `<wbr>` (#1472).
- A `translateZ()` in a `preserve-3d` box moves it, the depth of `transform-origin` counts, and a box scaled to no
  depth draws nothing. The back of a card shows when the card itself hides its own (#1472).
- `overflow: hidden` crops a picture that a transform moves inside it, a transform or an opacity reaches what its box
  holds on the next page, and a transformed box holds its absolute boxes (#1472).
- An item of a flex column shrinks to its content, so a caption under a plate of full height stays on its page (#1472).
- A note or a page number set in the margin shows when a box around it has `overflow: hidden` (#1472).
- `clientWidth` and `clientHeight` in the scripts of a book leave the borders out (#1472).

## [0.16.0] - 2026-12-27

The JS, Wasm and native code of each library is now one Kotlin Archive (KAR). KitePDF needs Gradle with Kotlin 2.5.0
or later, or the Kotlin Toolchain 0.15.0 or later. Depend on `kitepdf` and the other names in the README: the artifacts
of single platforms, such as `kitepdf-iosarm64`, are gone. The `-jvm` and `-android` artifacts stay.

### Added

- `EpubEditor.saveAsKindle` writes a book as a Kindle file, an `.azw3` in the KF8 format, with its styles, pictures,
  fonts, cover, contents, links and fixed layout, and `convertTo(KiteDocFormat.Mobi)` makes one from any format.
  `KindleCompression.HUFF_CDIC` makes the smaller file (#1442).
- Windows help files (`.chm`) open as books, by `KiteDoc.open` and `EpubDocument.openChm`: the pages in the order of the
  table of contents, with their pictures, style sheets and links. Text in an old code page reads in the code page of the
  language of the file (#1448).
- `KiteFormatException.reason` and `KiteWrongPasswordException.reason` say why a document does not open: damaged, cut
  off, not supported, too large, locked, a part missing, or a read that failed (#1449).
- Locked comics open with a password: ZIP with AES or ZipCrypto, 7z, and RAR from version 3 on. A locked comic
  without its password throws a `KiteWrongPasswordException`, where a CBZ opened with blank pages (#1431).
- Comics that are split into several files open, RAR, 7z and ZIP. `KiteFileParts` gives KitePDF the other files by
  their names, and an error names the one that is missing (#1432).
- Comics packed with RAR 1.5, RAR 2.0, or the ZIP methods Shrink, Reduce and Implode open (#1435), and so do LHA
  comics and a CBT in gzip, bzip2, xz or zstd (#1436).
- The sizes and the thumbnails of a solid CBR or CB7 come from one run over the archive. Before, each page
  unpacked everything in front of it again (#1433, #1434).
- A CBZ, EPUB or XPS file without its end, as a broken download leaves it, opens with the pages or chapters that are
  whole. `KiteDocument.isCutOff` says so, and `EpubDocument.missingChapters` names the chapters that are gone (#1438).
- `KiteDoc.openUrlArriving` in `kitepdf-net` shows the first page of a CBZ while the rest still downloads, and the
  viewer takes the other pages as they arrive. `CbzArrival` does the same for a network client of your own.
  `KiteDocument.arrivalFailure` says why the rest did not come (#1437).
- `saveInPlace` of the CBZ, EPUB and XPS editors writes only what changed behind the end of the file, so a new title of
  a 200 MB comic writes 11 KB. `KiteByteTarget` is what it writes to, and `KiteFileTarget` is one for a file on
  the JVM, Android and native targets (#1441).
- `EpubBuilder` makes an EPUB 3 book: chapters from HTML, XHTML, SVG or text, all metadata, navigation, fonts,
  fixed layout, right-to-left and vertical books, and narration (#1375).
- `EpubBuilder.packFonts` and `EpubEditor.packFonts` store the TrueType and OpenType fonts of an EPUB 3 book as
  WOFF2. Three Noto fonts got 7 to 23 percent smaller than in the ZIP (#1444).
- `EpubDocument.edit()` changes an EPUB 2 or 3 book: metadata, cover, chapters, files and navigation. It joins
  and splits books. What it does not change stays byte for byte (#1375).
- An FB2, Kindle, HTML or text book saves as an EPUB 3 book with `edit().save()` (#1375).
- `EpubMetadata` has the subtitle, the contributors with their roles, the identifiers, the publisher, the date,
  the description, the subjects, the rights, the series, the accessibility metadata and more (#1233).
  `EpubDocument.pageList`, `landmarks` and `printPageOf` give the page numbers of the printed edition and the
  parts of the book (#1219).
- `CbzBuilder` makes a CBZ comic from images, with ComicInfo metadata, page types and bookmarks.
  `CbzDocument.edit()` changes a comic: metadata, pages and cover. It joins comics, takes pages out as a comic
  of their own, and saves a CBR, CB7 or CBT as a CBZ. What it does not change keeps its bytes (#1374).
- `CbzMetadata` has a typed property for every field of ComicInfo 2.0 and the 2.1 draft, and
  `CbzDocument.coverIndex` gives the cover (#1374).
- `SvgBuilder` makes SVG images: shapes, text, images, gradients, patterns, clips, masks, markers, symbols and
  links. `SvgDocument.edit()` changes an image and keeps everything else byte for byte: find elements with CSS
  selectors, move, resize, crop, merge and edit the metadata (#1376).
- `KitePage.toSvg()` and `SvgCanvas` save a page of any format as SVG, with the text as outlines, as outlines
  with selectable text, or as text with its fonts. `.svgz` files open and can be written, and `KiteGzip` packs
  and unpacks gzip (#1376).
- SVG animations play, SMIL and CSS, in an image of its own and in a book. `KitePage.motion` gives the page at
  any time, for a player or an export (#1378).
- `SvgScriptRunner` in `kitepdf-javascript` runs the scripts of an SVG image over the DOM that the scripts of a
  book have: load events, taps, moves and keys, timers and animation frames. Scripts can begin, end, pause and
  seek its animations (#1377, #1378).
- The DOM for scripts has the SVG interfaces: lengths, lists, matrices and angles, `getBBox`, `getCTM`,
  `getTotalLength`, `getPointAtLength`, the text measuring methods, `isPointInFill` and `isPointInStroke`
  (#1377).
- A still SVG takes the transforms of CSS: every function and unit, `transform-origin`, `transform-box`, and the
  `translate`, `rotate` and `scale` properties, on shapes, clip paths, masks, gradients and patterns, and in the
  SVGs of a book (#1344).
- Style rules in an SVG can use attributes, combinators and pseudo-classes such as `:not()` and `:nth-child()`, and
  stand inside `@media`, `@supports` and `@layer`, so Mermaid diagrams draw in their colours (#1358).
- `XpsBuilder` makes an XPS or OpenXPS document: text in embedded fonts, paths, gradients, images, visual
  brushes, links, an outline, a reading order, thumbnails and print tickets. `XpsDocument.edit()` changes a
  document: metadata, outline, pages, page sizes, stamps, pages of other documents, and XPS to OpenXPS and back.
  What it does not change keeps its bytes (#1379).
- `XpsDocument.properties`, `flavor` and `isSigned` (#1379).
- `XpsDocument.signatures` checks digital signatures by OPC and by the signing policy of ECMA-388, and
  `XpsSigner` makes them with a key that stays in your app. A document can also ask for signatures, with
  `signatureRequest` (#1391).
- `EpubDocument.signatures` checks the signatures in `META-INF/signatures.xml` and says which files each one
  covers, and `EpubSigner` adds one (#1391).
- An encrypted PDF opens, draws and saves with the AES of the platform on the JVM and Android, about three times
  as fast for a scanned document. `KitePDF.crypto` takes another one, such as the AES of Apple platforms (#1447).
- `PdfAttachment.writeTo` writes an embedded file of any size a piece at a time, also out of an encrypted PDF, and
  says whether it was whole and matches its checksum. `PdfEditor.setAttachment` takes a `KiteByteSource`, and
  `saveIncremental` and `saveRewritten` write to a `KiteByteSink`, so a PDF larger than 2 GiB can be saved (#1440).
- PDF streams with Brotli (`BrotliDecode`, the 2026 extension of the PDF Association) read everywhere: page
  content, fonts, images and object streams. A damaged one keeps its readable part (#1443).
- `PdfEditor.saveRewritten` takes a `PdfSaveOptions`. `PdfCompression.Flate` writes the smallest file that every
  reader opens (#1445), `PdfCompression.Brotli` a smaller one for readers that know Brotli (#1443), and
  `PdfJpegPacking` packs the JPEG images again without changing a pixel (#1455).
- `PdfAttachment.portableFilename` is a name for saving the attachment that Windows, macOS and Linux accept: no
  folders, no character that Windows refuses, at most 255 bytes, and the extension stays (#1450).
- `convertTo` saves a document of any format as PDF, XPS, EPUB, CBZ or SVG, with progress, cancellation and a
  report of the problems page by page (#1380).
- `PdfBuilder.addPage` and `addDocument` take pages of any format that KitePDF opens, with their links, the
  outline and the metadata. Text stays text, shapes stay shapes, and a JPEG keeps its bytes. `XpsBuilder` has
  the same two calls (#1379, #1380).
- `PdfCanvas`, a `KiteCanvas` that writes a PDF page, with `PdfBuilder.drawnPage` and `newPageCanvas`, and
  `ContentStreamBuilder.drawing` for a page or a drawing inside a page (#1380).
- `PdfBuilder.write` and `CbzBuilder.write` send a document to a sink page by page, so a long book needs the
  memory of one page. `PdfBuilder` also has `link`, `language`, `viewerPreferences`, `pageLayout`, `pageMode`
  and `buildTo` (#1380).
- `shapedText` and `paragraph` on XPS pages, for Arabic, Indic and other scripts that need shaping (#1380).
- `KitePaperSize`, `KiteOutlineItem.targetY` and `PdfDestination.topOn` (#1380).
- `KitePage.toPng`, `toJpeg` and `toRaster` make the image of a page of any format in plain Kotlin, on every
  target. `KiteDocument.search` and `KitePage.extractText` work for every format. The platform renderers and the
  new `Canvas2dPageRasterizer` for the browser take a page of any format too (#1387).
- `readingOrder()` works on XPS, SVG and comic pages, so `KiteDocView` gives a screen reader their text and
  pictures. XPS follows the `StoryFragments` part, SVG follows SVG Accessibility API Mappings 1.0, and a comic
  page is a picture with the name of its bookmark (#1390).
- `KiteReadingItem.description` holds the longer description of a picture, which the viewer says after the name.
  `KiteViewerStrings.image` is what it says for a picture without a name (#1390).
- `XmlDocument` in `kitepdf-core`, an XML tree to read, change and write again. What nobody changed is written as
  it was, character for character: comments, white space, prefixes and the order of the attributes. `XmlWriter`
  writes new markup, and `XmlEscape` escapes text and attribute values (#1373).
- A video or an audio book of any length plays from its book without a copy of it in memory.
  `EpubDocument.openResource` and `ZipReader.open` give a file of the archive as a `KiteResourceSource`, which reads
  it piece by piece (#1439).
- The scripts of a document run on the JVM of Alpine Linux, on x64 and arm64, and of Windows for Arm. CI tests a
  PDF form there (#1460).
- Module scripts run in a book and in an SVG image: `<script type="module">`, imports between the files of the
  book, import maps, `import()` and `await` at the top level. A script with `nomodule` no longer runs.
  `KiteScriptEngine` has `runsModules` and `moduleLoader` for it (#1458).
- `KiteByteSink` in `kitepdf-core`, the write side of `KiteByteSource`: a document that is larger than the heap goes
  to a file or a socket in pieces (#1373).
- `KitePage.toWebp`, `toAvif` and `toJxl` make the image of a page as WebP with or without loss, as AVIF and as
  JPEG XL, and `KiteRaster` gains `encodeWebp`, `encodeWebpLossless`, `encodeAvif` and `encodeJxl`. A
  `KiteCancellation` stops them. A script in a book gets a WebP from `toDataURL` and `toBlob` (#1454).
- An animated image whose frames do not fit into 64 MiB plays in the viewer, where it showed its first frame. Its
  frames decode at the size at which they draw, and when those do not fit either, the next few decode while it
  plays. `KiteDocViewState.animationMemory` sets the limit. A player of your own calls
  `KiteImageAnimation.advanceTo` and `decodeAhead` (#1453).

### Fixed

- In a reflowable EPUB chapter, `white-space: nowrap` holds only while its line fits the page content box. A
  longer line wraps at its spaces as normal text, so a nowrap heading or a nowrap table cell no longer runs off
  the page or into the next cell. A block with a `width` or a `min-width` larger than its room takes the room. A
  pre-paginated chapter keeps its layout (#1039).
- A box with `clear` starts right below the float, without its top margin on top of that, and the margin
  of the last child of a box with a height no longer moves what follows.
- A new EPUB keeps an ISBN given in `identifiers`. The identifier of the book took its place (#1442).
- A Kindle book keeps a style sheet that another one imports (#1442).
- A table of a book counts its border and padding in its `width`, `max-width` and `min-width`, as browsers do (#1462).
- The `clip-path`, `mask` and `filter` of an outermost SVG count in the pixels of its box, not in the units of its `viewBox`.
- A `transform` applies in vertical writing, with the links and the text of its box, and one with `calc()` or a function
  of space such as `translate3d()` reads. A picture of a line that has one takes its link along.
- An inline SVG with no text beside it stands on a line, as in a browser, so two of them stand side by side and a margin
  works (#1467). The bottom margin of a picture on a line lifts it over the baseline.
- The margins above and below a picture that is a block, and of a table with its caption, count. Only the ones of other
  blocks did, so the title of many books stood too high.
- The `clip-path`, `mask` and `filter` of an inline SVG apply to its background, border and padding too, and count from its
  border box (#1468). A clip no longer cuts what the filter of the same element works on.
- The padding and the border of a link are in its area, and those of an inline element in what a script measures and taps (#1466).
- `max-width` and `max-height` make an inline SVG without a `viewBox` smaller, where they cut it off.
- The text of an inline SVG draws in the kind of font that the page takes for its `font-family`.
- An SVG `<switch>` in a chapter draws its child. It drew nothing.
- An inline SVG of a book moves once by its `transform`, also in a line of text, takes `clip-path`, `mask` and `filter`
  from a style sheet, and draws its text in the font around it (#1463).
- A download that breaks between two reads, or ends before its `Content-Length`, fails. The part that had arrived passed as the whole file.
- An inline SVG fits its `viewBox` into the box that a style or a percentage gives it, and one without a `viewBox` keeps the
  size of its content there. The content stretched to the box. What a script measures in it follows (`SvgImage.inUsedBox`).
- An encrypted PDF without an `/ID` opens after a save. Each save made one, and the key no longer fitted.
- `PdfAttachment.writeTo` reports a file that no filter reads as not complete. It threw.
- A damaged picture draws a gray box only as an element. As a background or inside an SVG it covered what is behind it (#1452).
- A book takes the CSS properties `translate`, `rotate` and `scale`.
- The functions of space of a `transform`, such as `rotateX()` and `translateZ()`, work together before the page shows
  them, `perspective()` reads, and `backface-visibility: hidden` hides a box that turns its back (#1471).
- `box-decoration-break: clone` gives each line of an inline element both of its sides (#1469).
- An inline element without text, or one that begins with a space or a line break, takes the room of its
  sides, and generated content with `content: ""` makes its rule, bullet or bar (#1470).
- A `height` in percent is that of the box around, and `auto` in a box without a height. It was that of the page in every box,
  so `::before{height:100%}` made a line as high as the page.
- A table, its rows and its cells take their `height`, and a cell with a height aligns its content by `vertical-align`, so a cover that a table centres stands in the middle of its page. The table was as high as its text.
- A flex or grid box with a `min-height` shares it out among its items, `margin: auto` centres an item downwards too, and an item that is a flex or grid box itself places its own items in the height that it stretches to.
- `place-items`, `place-content` and `place-self` work, so a title page that `place-items: center` centres stands in the middle of its page.
- An absolute box in a cell or in a flex or grid item follows the height that these get from their row, wherever it is in the text.
- A width, margin or padding in percent on a flex or grid item is that of the box around it. It was that of the page, so two items
  of 50% inside a margin took two lines (#838).
- A stretched flex or grid item keeps to its `max-height`, `align-content` moves the one line of a box that wraps, and the lines of `wrap-reverse` start at the bottom.
- A page break that a book asks for on a block without text, such as an empty `<div>` or an `<hr>`, breaks the page.
- The clearfixes of web pages, `::after{content:"."; height:0}` and `::after{content:" "; display:table}`, add no line.
- A box in a `transform-style: preserve-3d` parent hides its back as it turns with the parent, so a turned card shows its other face.
- A drawing in a Kindle book keeps its shape, its opacity and its size in `em` (#1442).
- A float or an absolute box after a line break stands on the line after it, also with no text before the break (#1465).
- The margin, border and padding of an inline element, such as a label or a key, take room in its line, and its border paints (#1466).
- SVG text takes the font sizes `small`, `larger` and so on, and a `tspan` is anchored by its own `direction`.
- `clip-path` of an SVG takes `circle()`, `ellipse()`, `inset()`, `polygon()`, `path()` and a box (#1464).
- Text after a `<` that nobody escaped, as in `x<5` or `I <3 you`, is no longer lost in an EPUB, an HTML page or
  another format in markup (#1412).
- A CBT comic made with `tar -c .` shows its metadata (#1374).
- A contents entry of an FB2 book goes to its section, not to the start of the chapter (#1375).
- A space with a position of its own separates two words in the text of an SVG (#1376). SVG text with both a
  fill and a stroke is once in the text of the page, not twice (#1390).
- A negative `stroke-dashoffset` in an SVG moves the dashes (#1378).
- The words of an `<a>` inside a `<text>` are drawn, and are in the text, the reading order and the links of the
  page (#1398).
- An `<image>` in an SVG shows another SVG, from a `data:` URL or a file of the book (#1399).
- An SVG `<ellipse>` with only one radius is a circle, and a rounded `<rect>` takes `auto` for a radius (#1392).
  Groups that use each other in a circle stop where the circle closes, as browsers draw them, and no longer take
  a second to draw (#1393).
- `isTrusted` of a PDF signature is false when a certificate of its chain was revoked, unless a trusted timestamp
  proves that the signature is older than the revocation, and `detail` names the certificate (#1397).
- `detail` of a trusted PDF signature says when the signature states no signing time, so that nothing checked the
  dates of its certificates. `isTrusted` stays true then, also with an expired certificate, and the documentation
  now says so (#1412).
- `extractText()` reads Arabic and Hebrew in logical order when the file gives each letter or word an `/ActualText`
  of its own, as LibreOffice does (#1394).
- `textContent()`, search and selection keep a word whole when the file draws one `/ActualText` as several runs,
  such as an Arabic letter and its mark, and each character keeps its box on its glyph (#1401).
- The style sheet of an SVG reads `:any-link`, `:link`, escapes such as `#\31 23` and the flag `s`. A pseudo-element or a
  state such as `:checked` matches nothing and leaves the rest of its rule alone. A selector or an `@media` that nests
  without end no longer overflows the stack, and a merge renames ids and classes that a sheet names with an escape (#1408).
- A link inside an inline `<svg>` of a book is a link of the page. `compareDocumentPosition` answers for every
  node (#1377).
- The viewer follows the size of a page that a script resized (#1377). A page with an animated image that takes
  long to draw no longer stands still (#1378).
- The outline of a PDF keeps its places on the page as `KiteOutlineItem.targetY`, and a stamp respects the
  `/UserUnit` of a source page (#1380).
- An entity that a document type declares under a name with an underscore, a hyphen or a period now reads as its
  text, in EPUB, SVG and XPS markup. Adobe Illustrator declares its namespaces as such entities (#1373).
- `KiteScriptError.columnNumber` has the column of an error that a script threw. It was 0 for every error but a
  `SyntaxError` (#1459).
- A script engine frees the memory of a large compiled script when it stops keeping it, without waiting for the
  garbage collector (#1461).
- A promise that is rejected and that no handler takes is in the `failures` of the runner, for a PDF and for a
  book, also when an `async` function made it and the script dropped it. A book gets `unhandledrejection` for it.
  `KiteScriptEngine.takeRejections` tells it to another host (#1267).
- An SVG or XPS path that goes on after a `z` without a new `m` closes its next figure too, and that figure starts
  where the closed one did (#1419).
- A child of an SVG `<clipPath>` that is not displayed or not visible no longer clips (#1415), and a `clip-path` on
  such a child cuts that child, also in a clip path of thousands of children (#1420).
- An inline SVG of a book applies its `opacity` once, clips what is outside its box unless its `overflow` is
  `visible`, and shows a translucent group whole when it is. A picture on a line of text has its `opacity` too (#1414).
- A length in `em` or `rem` in an inline SVG of a book counts from the font size of the text around it, and one that the
  SVG inherits counts from the element that declares it (#1421).
- A JPEG that its EXIF orientation turns decodes at the size it is drawn, as other JPEGs do. A thumbnail of a
  turned photo of 12 megapixels took 49 MB of pixels (#1451).
- A PNG and a WebP draw upright by their EXIF orientation in a book, a comic and an SVG, as a JPEG does. The page
  of a comic takes the shape of the upright picture, also for a large WebP, which keeps its orientation at its
  end (#1456).
- A damaged or cut PNG, GIF, BMP, WebP or TIFF draws the rows that can be read, where it drew nothing. One without a
  readable row draws a gray box of its size. A warning names the picture and the damage, also for a JPEG that is
  cut off. `KiteImageData.fromEncodedImage` takes the name for it (#1452).
- Text of an SVG gives each character the width that a standard font has for it, and a full em to an ideograph, a kana,
  a Hangul syllable or an emoji, so Chinese, Greek and Cyrillic letters no longer cover each other (#1353). A line of a
  book in a font that the book does not embed measures Polish, Greek and mathematical characters and emoji the same way.
- Hebrew and Arabic in an SVG read from right to left, and a text of two directions stands in the order of the Unicode
  Bidirectional Algorithm, with `direction` and `unicode-bidi` (#1341).
- Text of an SVG follows `letter-spacing`, `word-spacing`, `textLength` with `lengthAdjust`, `dominant-baseline`,
  `alignment-baseline`, `baseline-shift`, `text-decoration`, the `font` shorthand and `white-space` (#1372).
- `max-width` and `min-width` hold for a table of a book (#1427).
- An absolutely positioned box of a book with no offset stands after the indent and beside the float of its line, and a
  space that ends the line no longer moves it (#1428).

### Changed

- Compressed streams decode with the zlib of the system on iOS, macOS, tvOS and watchOS and in Node, as they do on the
  JVM and Android. In Node that takes a third to a sixth of the time. Browsers keep the Kotlin decoder (#1446).
- `KitePage.renderTo` without a matrix draws the page upright, at one pixel a point. The default was the identity
  matrix, which drew PDF and EPUB pages mirrored from top to bottom. A call that passes `KiteMatrix.IDENTITY` keeps
  its result (#1339).
- `KitePage.hyperlinks` is no longer empty for a PDF page: `PdfPage.hyperlinks` gives the links that lead to an
  address or to a page, as every other format does (#1380).
- A stamp of `PdfEditor.stampPage` takes images, embedded fonts, opacity and drawings, and the index of a page.
  It threw for them before (#1380).
- A PDF page longer than 14,400 points gets a `/UserUnit` (#1380).
- `SvgDocument.metadata`, `XpsDocument.metadata` and `XpsDocument.outline` give what the file says (#1376,
  #1379).
- `KitePage.readingOrder()` gives the blocks of text of a page whose source has no structure. The text and the
  named parts of an `<svg>` in a book follow the name of the `<svg>` (#1390).
- A tap in a book reaches the shape inside an inline SVG, not only the `svg` element (#1377).
  `KiteDocViewState.animateImages` also turns the animations of SVGs on and off (#1378).
- The cryptography behind signatures moved to `kitepdf-core`. `Sha256` and `Sha512` are type aliases now, and
  the constructors of `KiteReadingItem` and `KiteViewerStrings` have one more parameter, so a library built
  against an earlier KitePDF must be built again (#1390, #1391).
- `kitepdf-core` depends on ImageKodec 0.7.0, up from 0.4.0, and on ArchiveKodec 1.0.0-beta01, up from 0.2.0. A
  JPEG that is cut off draws its readable part, a damaged TIFF loses only the strips with the damage, a PNG decodes
  with about half the memory, and a fax with a damaged row keeps the rows after it when the
  data marks where rows start. An app that uses ArchiveKodec itself must move to 1.0.0-beta01 too, because both
  versions hold the same classes (#1430).
- `kitepdf-core` reads fonts with KiteFont 0.2.0, the font library of the Kite family, in place of its own copy of the
  same code. The API stays the same, and every other Kite library now shares one font engine. A few fonts draw better:
  a TrueType glyph starts at the left side bearing that the font gives, the parts of a scaled composite glyph keep their
  fractions of a unit, and the scale of an OpenType font with CFF outlines comes from its `head` table, as in FreeType (#1042).
- `TtfFormatException` is a `KiteFormatException`, so one `catch` takes every damaged font and document (#1042).
- `kitepdf-javascript` depends on KiteJS 0.9.1, up from 0.8.0. On JS and Wasm, an app adds
  `@js-joda/timezone` 3.2.1 in place of 2.23.0. The instruction budget now counts the work inside the built-in
  functions, so a script reaches its limit sooner. A host function gets a `Date` as an `Instant`, a `Map` as a Map
  and a `Set` as a List, which all came as an empty map before (#1430).
- `kitepdf-net` depends on Ktor 3.6.3, up from 3.6.2. `kitepdf-epub` depends on kotlinx.coroutines 1.12.0-rc01, up from 1.11.0.
- `kitepdf-core` uses the vector layer of KiteCanvas (`kitecanvas-vector` 0.4.0) for its geometry and its pure
  Kotlin rasterizer. KiteCanvas is the shared drawing library of the Kite libraries, and `kitepdf-core` exports
  it, because the public `KiteCanvas` interface takes its types.
  - `KiteMatrix`, `KitePath`, `KiteBlendMode` and `KiteStrokePen` moved to `io.github.yuroyami.kitecanvas.vector`.
    A deprecated type alias in `io.github.yuroyami.kitepdf.core.render` keeps each old name for this release
    cycle. Kotlin does not reach a nested class through a type alias, so `KitePath.Builder` and
    `KitePath.Segment` need the import of the new package.
  - `KiteBlendMode.parse` stays in `io.github.yuroyami.kitepdf.core.render` as an extension of the companion.
    A file outside that package imports it.
  - `strokePen` is now `pdfStrokePen`. `strokeOutline` with integer cap and join codes is deprecated: use the
    `strokeOutline` of KiteCanvas with `pdfStrokeStyle`.
  - `KiteRasterCanvas` keeps its constructor and its methods, and draws through the `RasterSurface` of
    KiteCanvas. The math is now in `Double`, so an anti-aliased edge can differ by one level.
  - A type alias keeps source compatibility only. The ABI of `kitepdf-core` changes, so a library built against
    an earlier KitePDF must be built again.

## [0.15.0] - 2026-12-19

### Added

- `KitePath.rectangleBounds()` in `kitepdf-core` returns the same `KiteRectangle?` as `KitePath.bounds()`
  (yuroyami/KiteCanvas#38).
- `EpubDocument.withSettings(settings, pageStart)` optionally anchors one reflow at a source-text cursor. Earlier
  content stays on preceding pages, and the default pagination is unchanged (#1030).

- `runCancellableDecodes` in `kitepdf-core`: an image decode inside it stops once its `KiteCancellation`
  reads true. PDF, EPUB, CBZ, SVG and XPS pages render inside it, so a cancelled render stops in the middle of a
  large image instead of after it. A cancelled decode caches nothing and logs nothing, so the next render
  decodes the image again (#905).
- `KiteApplePrint` in `kitepdf-native-renderer` prints on iOS and macOS. `printData` draws each page as it
  prints through `CoreGraphicsCanvas` into a PDF, and `print` hands that PDF to `UIPrintInteractionController`
  on iOS or to the print operation of PDFKit on macOS (#951).
- `KiteFileSource` in `kitepdf-core` on iOS, macOS, tvOS, watchOS, Linux, Windows and Android Native: a file on
  disk, opened by its path, as a `KiteByteSource` read at an offset (`pread` on Apple and Linux, `pread64` on
  Android Native, `ReadFile` on Windows). A native app no longer reads a whole book or PDF into memory to open
  it (#1029).
- `kitepdf-hyphenation`, a new artifact with the 71 hyphenation sets, one property each of `HyphenationSets`
  (`HyphenationSets.EnUs`, `HyphenationSets.De1996` and so on). `Hyphenator.register` in `kitepdf-epub` makes a
  set available to EPUB layout and to the text writer. A shrinker keeps only the sets that an app names. The
  `HyphenationSet` interface in `kitepdf-core` lets an app register a set that KitePDF does not bundle (#687).
- Members of `KiteDocument`, `KitePage` and `KiteLink` in `kitepdf-core` that a viewer reads to show a book
  without knowing its format: `readingFlow`, `spreadSideOf`, `isLinear`, `bookmarkOf(href)`, `resolvesHrefs`,
  `markupErrors`, `isScripted`, `setFragment`, `awaitLayoutResources`, `chapterRevision`, `resourceRevision`,
  `onRevision`, `KitePage.contentVersion`, `KiteLink.href` and `KiteLink.kind`. Each one has a default, so a
  `KiteDocument` of an app's own compiles as before. `EpubDocument` and `EpubPage` fill them in, and an EPUB page
  now gives its links as `hyperlinks` too (#693).
- `KiteScriptHandler` in `kitepdf-core`: the script handler that `KiteDocView` takes as `epubScripts` (#693).

### Changed

- `kitepdf-epub` hyphenates only with the sets that an app registers, and no longer carries the patterns. An
  app on the `kitepdf` artifact needs no change: its first use of `KiteDoc` or of the text writer registers
  every set. An app that depends on `kitepdf-epub` without `kitepdf` adds `kitepdf-hyphenation` and calls
  `Hyphenator.register(HyphenationSets.EnUs, ...)` with its languages, or `Hyphenator.register(HyphenationSets.all)`,
  before it opens a book. `Hyphenator.enUs()` throws `IllegalStateException` when no `en-us` set is registered
  (#687).
- `kitepdf-compose-viewer` no longer depends on `kitepdf-epub`, so an app that shows only PDFs in the viewer no
  longer ships the EPUB engine and `kitepdf-svg`. An app that shows EPUB books adds `kitepdf-epub`, or uses the
  `kitepdf` artifact as before. Three viewer APIs changed with it (#693):
  - `KiteLinkAction.Epub` holds `href` and `kind` in place of an `EpubLink`. Read `action.href` where code read
    `action.link.href`.
  - The `epubScripts` parameter of `KiteDocView` takes a `KiteScriptHandler`. `EpubScriptHandler` is now another
    name for it, so `EpubScriptRunner` and `EpubScriptSession` fit as before. A handler of an app's own
    overrides `tap(page: KitePage, x, y)` and casts the page to `EpubPage`.
- KitePDF is built with Kotlin 2.5.0 and Compose Multiplatform 1.13.0. The klibs for iOS, macOS, Linux,
  Windows, JS and Wasm now have ABI version 2.5.0, so a project that uses them needs Kotlin 2.5.0 or newer.
  The JVM and Android artifacts still work with Kotlin 2.4.
- `kitepdf-net` depends on Ktor 3.6.2.
- `kitepdf-compose-viewer`, `kitepdf-native-renderer` and `kitepdf-skia-renderer` depend on KiteCanvas 0.2.2.
- The Wasm artifacts end in `-wasm-js` and `-wasm-wasi` again, for example `kitepdf-core-wasm-js`. Kotlin
  Toolchain 0.15.0 builds this release and uses the names that the Kotlin Gradle plugin uses. Release 0.14.0
  published them with `-wasmjs` and `-wasmwasi`. A dependency on the module itself, such as
  `io.github.yuroyami:kitepdf-core`, does not change. A dependency that names a `-wasmjs` or `-wasmwasi`
  artifact directly gets no newer version, so move it to the new name.
- `KiteRectangle.fromPdfArray` is an extension function in `io.github.yuroyami.kitepdf.core.parser`. A call
  compiles after you add `import io.github.yuroyami.kitepdf.core.parser.fromPdfArray`. `KiteRectangle` and
  `RgbColor` no longer depend on the PDF parser (yuroyami/KiteCanvas#38).

### Removed

- `EpubView` and `rememberEpubViewState` of `kitepdf-compose-viewer`, deprecated since 0.13.0. Use `KiteDocView`
  and `rememberKiteDocViewState`, which take any `KiteDocument` (#693).
- The watchOS arm32 artifacts. Kotlin 2.5.0 no longer builds the `watchosArm32` target. Apple Watch Series 3
  and older used it.

### Fixed

- A page whose `/Contents` is a reference to an array of streams draws, and its text reads. The reference
  resolved only as a stream, so the page was empty with no warning. An edit of such a page now starts from
  its content too (#1026).
- On Windows, `KiteDoc.openFile` opens a path with a character outside ASCII, such as `C:\Users\Zoë\book.pdf`.
  The path now goes to `_wfopen` as UTF-16, because the C runtime reads a narrow name in the ANSI code page (#1027).
- A JPEG 2000 image of four components reads its ink in the `/ColorSpace` of its dictionary, such as
  `/DeviceCMYK`. The decoder read cyan, magenta and yellow as red, green and blue and black as opacity, or
  converted a CMYK JP2 with a formula of its own (#808).
- On CoreGraphics, a group nested in a knockout group replaces the earlier paints of its parent inside its
  shape. A transparency layer composited over them, so a red square showed through a translucent blue
  group as purple (#756).
- On CoreGraphics, a transparency group opens a layer of its own box, not of the whole clip, so a page of
  many small groups no longer costs a page-sized layer for each (#824).
- On CoreGraphics, a glyph outline becomes a path once and is placed by the glyph's matrix, and a soft
  mask that the paint before used is not rendered again (#911, #912).
- `KitePath.strokeOutline` draws a dash pattern as a solid line when its entries add up to infinity. With a
  negative phase, such a pattern made the stroke loop forever, so the render hung (#1031).
- `KiteRasterCanvas` throws the `IllegalArgumentException` of a canvas with too many pixels when one side is
  longer than 65,536 pixels. It checked only the pixel count, so a canvas of 1e9 by 0 pixels passed and then
  allocated two rows of that width (#1032).
- In `KiteRasterCanvas`, a curve that an elliptical pen strokes stays within 0.05 device pixels. The limit now
  holds under a matrix that stretches one axis far more than the other. Before, the tolerance came from the
  square root of the determinant, and the curve could stray by several device pixels (#1033).
- In `KiteRasterCanvas`, a contour with a point that is not finite adds no edges, and the other contours of the
  path still paint. Before, the rest of that contour stayed open and paired with other contours under the
  nonzero rule (#1034).
- In `KiteRasterCanvas`, a non-isolated group counts the pixels under it once. Before, it composited its layer,
  which already held those pixels, over them again, so an empty group over a pixel with alpha 128 left alpha 192.
  Over an opaque backdrop the result does not change (#1035).
- In a reflowable EPUB chapter, a font size or a line height that the book gives in `pt`, `px` or another absolute
  unit grows with `EpubSettings.fontSize`, by `fontSize / 12`. A book that fixed its text at 12pt kept that size
  at every reader size. The default size of 12 changes nothing, and a pre-paginated chapter keeps its sizes (#1036).
- In a reflowable EPUB chapter, a word that cannot fit a line of its own breaks at the edge of its line, as
  `overflow-wrap: break-word` does, also when the book's CSS sets `overflow-wrap: normal`. A long identifier or
  link ran past the page content box and was cut off. A word that fits a line of its own lays out as before
  (#1037).
- In a reflowable EPUB chapter, a table that is wider than its room narrows each column by one factor, and a word
  that is too long for its cell breaks there. The table ran past the page content box and its right part was cut
  off. A table that fits lays out as before, and a pre-paginated chapter keeps its tables as the book sets them
  (#1038).

## [0.14.0] - 2026-11-25

### Added

- `KiteByteSource` in `kitepdf-core`: bytes that a reader fetches at any offset, such as a file.
  `EpubDocument.open` and `openOrNull` take one as well as a `ByteArray`, and so does `ZipReader`.
  The book's `ZipReader` then reads the central directory once and each entry when layout needs
  it, so a book larger than the heap opens. A 210 MiB book with one large resource failed on a
  192 MB Android heap; it now holds only what its chapters read. Contributed by alvechy in #645.
  The PDF parser and `kitepdf-net` still read one array (#906).
- `PdfDocument.open` and `openOrNull` take a `KiteByteSource` too, with an optional password. The parser
  reads the trailer and the cross-reference from it, then each object at its offset when something asks for
  it, through 32 cached 16 KiB pages, and a stream keeps its offset and length instead of a copy and reads
  its body when it is decoded. A file with a 32 MiB stream that no page uses draws its first page after
  fetching 17 KB. Repair scans the source a page at a time, and saving or signing reads it back. `ByteReader`
  takes a source and gains `fork` and `byteAt`, and `PdfStream` takes a body that it reads on demand (#906).
- A PDF larger than 2 GiB opens from a `KiteByteSource`. Offsets in the parser, the cross-reference
  (classic tables, streams, `/Prev` and `/XRefStm`) and repair are `Long`. `ByteReader` gains `sizeLong`,
  `posLong`, and `Long` overloads of `seek`, `byteAt`, `matches`, `indexOf` and `lastIndexOf`; its `Int`
  members throw `PdfFormatException` past 2 GiB rather than wrap. `XrefEntry.InUse` gains `offset: Long`
  and a constructor that takes it, and `byteOffset`, `component3` and `copy` are deprecated. It is no longer
  a data class, but it keeps every member the data class had, so code built against it still links. A stream body
  must still fit an array to decode, and saving such a document throws `UnsupportedOperationException` (#906).
- `KiteXmlNode.Element.indexInParent()`: an element's index among its parent's children, remembered and
  checked on the next call, so the selector matcher's sibling steps cost O(1) (#990).
- `PdfScriptRunner.droppedFailures`: how many failures `failures` no longer holds, since it keeps the last
  100 (#960).
- `KiteXml.tokenizeHtml`, the token stream of a document served as `text/html`, whose numeric character references follow
  HTML's rules (#871).
- `CssValues.length` with a viewport width and height, which `vw`, `vh`, `vmin` and `vmax` resolve against (#849).
- `CbzDocument.open` and `KiteDoc.open` read comics in RAR, 7z and TAR archives (CBR, CB7, CBT) through
  ArchiveKodec, where they named the archive kind and refused it before. A RAR 4 archive opens only when its
  pages are stored, not compressed. `CbzDocument.archiveKindOf` also returns `"TAR"` (#952).

### Changed

- `kitepdf-core` depends on `io.github.yuroyami:imagekodec:0.4.0` instead of 0.3.0.
- `kitepdf-javascript` depends on KiteJS 0.8.0. On JS and Wasm, KiteJS imports the npm package
  `@js-joda/timezone` but cannot declare it, so an app adds it to its build. The JavaScript page of the
  docs shows how.
- `kitepdf-core`, `kitepdf-epub` and `kitepdf-cbz` depend on `io.github.yuroyami:archivekodec:0.2.0`.
  DEFLATE, zlib, CRC-32, Brotli, the `LZWDecode` and `RunLengthDecode` filters, the ZIP reader, the EPUB
  packager of the TXT, HTML, FB2 and MOBI converters, and the PalmDOC and HUFF/CDIC text of MOBI books now
  come from ArchiveKodec instead of KitePDF's own copies of that code. On the JVM and Android, `Zlib` and
  `Inflate.decodePlatform` still use the platform's zlib, now through ArchiveKodec's platform option.
- `ZipReader` keeps its API and its lenient contract. Two directory records that point at one local header
  must now agree on the method, the flags and the sizes, or the archive opens as an empty one.
- `Inflate.decode`, `Deflate.encode` and `Zlib.adler32` are deprecated. Use `Inflate.decodePlatform`,
  or ArchiveKodec's `Inflate`, `Deflate` and `Adler32`.
- KitePDF builds with the [Kotlin Toolchain](https://github.com/JetBrains/kotlin-toolchain) instead of
  Gradle: the `./kotlin` script, `project.yaml` and one `module.yaml` per module. CONTRIBUTING.md has the
  new commands. Kotlin stays at 2.4.21. The coordinates, the artifact IDs and the klib names stay the same,
  so code built against 0.13.0 links against the next release.
- The published files change in a few places that a consumer can see:
  - The wasmJs artifacts are named `<artifact>-wasmjs` instead of `<artifact>-wasm-js`, and the wasmWasi
    artifacts `<artifact>-wasmwasi` instead of `<artifact>-wasm-wasi`. Gradle finds them through the module
    metadata, so only a direct dependency on the old name breaks.
  - The root POM depends on `<artifact>-jvm`, so a plain Maven project can use the root artifact.
  - The AAR keeps its classes in `libs/<artifact>-jvm.jar` instead of `classes.jar`. It has no
    `aar-metadata.properties`, and its manifest sets `targetSdkVersion` to 37.
  - The javadoc jars are empty. The API reference is on the docs site.
  - The native targets have no `-metadata.jar` of their own. The shared native code is in the metadata jar
    of the root artifact.
  - `kitepdf-compose-viewer` and `kitepdf-media` also depend on
    `org.jetbrains.compose.components:components-resources`, which the Kotlin Toolchain adds to every
    Compose module.
  - The JS artifacts no longer depend on `org.jetbrains.kotlin:kotlin-dom-api-compat`, except
    `kitepdf-native-renderer`. The Kotlin Gradle plugin adds that library to every JS project anyway.
  - `kotlin-stdlib` is a runtime dependency now, not an API dependency. The Kotlin plugin of a consumer adds it
    to the compile classpath itself.
- The sample app is four modules: `sample` holds the shared code, and `sample-desktop`, `sample-android` and
  `sample-ios` start it. `sample-android` and `sample-ios` are new, so the Android and iOS versions no longer
  need a host app of your own.

### Fixed

- An EPUB inline-block of Japanese or Chinese text wraps at the edge of its line again. The min-content measure took a CJK sentence as one word, so since the inline-block cell of #840 such a box was as wide as its longest sentence and ran off a narrow page, and the W3C `css-epub-line-break` check failed.
- On Windows, a book's canvas rotates by the same sine and cosine as on the other targets and in Chromium:
  `rotate(Math.PI / 2)` followed by `getTransform()` read a cosine of 6.1230318e-17, where Chromium reads
  6.1232340e-17, because mingw-w64's `cos` is the x87 `fcos`. The angle is reduced by pi/2 in three parts first.

- A crafted PDF whose `/Length` references chain thousands of levels deep no longer ends the process on
  Windows with a stack overflow. The resolution depth cap is 32 levels, not 256: one level takes 10.6 KB of
  stack in a debug Kotlin/Native build, and the main thread of a Windows executable has 1 MB. A conforming
  file nests about four (ISO 32000-1, 7.5.7).

- A label that a page draws twice in one place reads once in `structuredText`, in search and selection, and
  in the reading order. Aeronautical charts make a label bold by filling it and then stroking it, or by
  filling it twice a fraction of a point apart. A second fill always read twice, and since 0.11.0 the text
  layer takes the runs of every render mode (#274), so a stroke read twice as well:
  `CHATEAUROUX, FRANCECHATEAUROUX, FRANCE`. A glyph drawn again within a tenth of an em of the same glyph,
  at the same size and in the same direction, now drops out, as MuPDF's test for fake bold drops it. A space
  never matches, and a pass in another font drops out only as a whole run (#642, #643).
- `extractText()` reads such a label once as well. It still reads the content stream in order, and it now
  moves a pen as the renderer does, through the CTM, the text matrix and the advance of each glyph. A string
  drops out when an earlier string drew the same text at the same size and in the same direction, with both
  of its ends less than a tenth of an em away. So a fill and a stroke, a second fill, a halo and a form drawn
  twice in one place read once. A string never matches the strings that it follows along a line, so double
  letters in tight type stay. The plain text of every page of the corpus stays the same (#644).

- A CFF or Type 1 glyph whose subroutines call each other over and over reads at most 200,000 charstring
  bytes, past which the glyph is empty. A program of 262 bytes ran 10^9 subroutine calls and filled the
  heap (#981). A Type 1 `seac` follows no `seac` of its base or accent, so a glyph that names itself no longer
  recurses until the stack runs out, which ends the process on a native target (#982).

- A TrueType composite glyph parses each component once per glyph, and collects at most 262,144 points,
  past which it is empty. A font of 1,220 bytes, within its own `maxp` limits, named one component ten
  times on each of eight levels and ran a page render out of a 512 MB heap (#980).

- A PDF function that refers to itself, through a function array or the `/Functions` of a stitching
  function, is unusable instead of recursing until the stack runs out, and so is one nested deeper than 32
  levels. A `/TR` cycle in a soft mask threw `StackOverflowError` out of the render and the text extraction.
  A type 4 calculator program nests at most 100 braces, and its operand stack holds at most 100 entries, as
  MuPDF's does, so `copy` can no longer fill the heap from a program of 250 bytes (#975, #976).

- A mesh shading whose `/BitsPerCoordinate`, `/BitsPerComponent` or `/BitsPerFlag` is not a width that
  ISO 32000-1 allows paints nothing. Widths of 0 read no bits, so a lattice-form mesh of an empty stream
  added triangles until memory ran out, and only had to sit in the page's resources. A lattice-form mesh
  stops at 65,536 triangles, as a free-form one does (#974).

- An `/Indexed` colour space clamps `hival` to 255, as ISO 32000-1, MuPDF and PDFium do. A page of a few
  hundred bytes sized a table of `hival + 1` colours at the `cs` operator, which asked for gigabytes or
  wrapped negative and threw out of the render (#970).

- One member of an object stream that points past the stream or does not parse resolves to null, and the
  other members still resolve. A bad font member made the catalog and the page tree in the same stream
  unreadable, so the file did not open (#804).
- An object stream's `/N` is checked against the decoded stream before anything is sized by it, so a
  600-byte file with `/N 300000000` no longer allocates 3.4 GB (#968). A cross-reference stream refuses a
  `/W` width outside 0 to 8 and an `/Index` count past the rows it holds: `/W [0 0 -1]` made the row size
  negative, and `/Index [0 N]` then made N entries from no data (#969).

- Every walk of a name tree, a number tree, the field tree and the page tree of a revision enters each node
  once. A node whose `/Kids` named itself overflowed the stack from `page.label`, `outline` and `formFields`,
  which ends the process on a native target and crashed the viewer's outline panel (#964), and one that named
  itself twice made `attachments`, `documentJavaScripts` and signature validation run for good (#967).

- A tiling pattern whose cell paints with itself, or a ring of patterns that name each other, paints nothing
  when it comes round again, and pattern cells count toward the form depth limit. The render and the text
  extraction threw `StackOverflowError`, which ends the process on a native target (#972). A soft mask
  group whose content sets its own mask again paints nothing the second time, and a mask group's renderer
  takes the page's form depth, operator budget and cancellation (#973).
- A tiling pattern fill weighs its lattice in `Double`, so a fill whose cell range spans nearly the whole
  `Int` range no longer wraps to a count of 1 and loops over 1.8e19 cells. The cell loop also stops once the
  operator budget is spent or the render is cancelled (#971).

- Every entity expansion of an XML document spends at least one unit of its budget, an external one too. An
  entity that expanded to nothing cost nothing, so a 600-byte SVG, or an EPUB whose `container.xml` carried
  the same subset, kept `open` busy for hours (#963).

- A table cell's `colspan` counts at most 1000 and its `rowspan` at most 65534, as HTML says, and a rowspan
  ends at the table's last row. A `span` of `col` or `colgroup` counts at most 1000. One attribute of a
  one-kilobyte book ran the layout out of memory, and a row past 100,000 columns put its cells in the next
  row's slots (#986).

- A WOFF table inflates to its declared length at most, a WOFF2 stream decodes to the sum of its table
  lengths at most, and a web font unpacks to at most 64 MiB. Both decoders used the 512 MiB cap of a PDF
  stream, so a 459-byte WOFF2 or a 510 KB WOFF made the layout of a chapter allocate about 2 GB, and four
  WOFF tables over one stream threw `OutOfMemoryError` out of `pageCountIn` (#988).

- A font's cmap format 12 and 13 group counts, CFF INDEX counts and kerning class counts are checked
  against the bytes they need before anything is sized by them: a 612-byte font asked for 1.2 GB (#983).
  A coverage or class definition whose ranges cover more than every glyph id twice over is dropped, so
  a GPOS table of 393 KB no longer keeps a book's font loading busy for minutes (#984). GSUB lookups run
  within a budget of operations and of buffer growth, as HarfBuzz's do, so a context lookup that applies
  itself no longer hangs the layout (#985).

- Repair finds the `endstream` of a stream whose `/Length` is wrong by a search of the offsets it collected
  in one pass, and resumes its scan after a stream it parsed, as MuPDF does. Each such stream scanned to
  the end of the file, so repair took time quadratic in the file and an 869 KB file blocked `open` for 13 s
  (#966).

- A content stream operator keeps at most 64 operands, the newest, with a warning, and the operation
  cache counts every operand. Five million numbers before one operator held 134 MB that the cache counted
  as 104 bytes, so an 11 KB file kept 874 MB after its six pages rendered (#977).

- The `url()` and `@import` rewrites of a book's style sheets take time linear in the sheet. Two regular
  expressions backtracked on text that almost matched, so a 160 KB sheet of `url(` repeated held up the
  layout of a chapter for 45 seconds (#989).

- The `~` and `+` combinators and the `:nth-` pseudo-classes find an element among its siblings in one
  step, not a scan from the first child. `h1 ~ p` over a chapter of 4,000 paragraphs took 23 seconds to lay
  out, and a crafted chapter of tens of thousands of siblings took hours (#990).

- `isScripted` reads each document that a chapter's frames reach once, breadth first, and a page paints at
  most 1,000 frames in all, as Chromium and WebKit stop at 1,000. A document that framed the next one k
  times, eight levels down, was read and painted k^7 times, so a 3 KB book with 20 frames a document asked
  for 10^9 reads (#987).

- An SVG `<use>` whose reference leads back to itself or to an ancestor renders nothing, as SVG 2, 5.6 says,
  and one render walks at most 500,000 elements, its `<use>` instances included, past which it stops with a
  warning. A 124-byte file drew millions of shapes, and its text and link passes could not be stopped (#991).

- An SVG filter over a large region shrinks its raster as integers before it becomes floats, and grows the
  result back as integers, so no float image is larger than the 4 million pixel budget: a 149-byte SVG
  needed more than 448 MB at 4000 by 4000 (#992). A named filter result is kept only until the last
  primitive that reads it, so 32 named floods no longer hold 512 MB (#993). A filter has at most 256
  primitives and a budget of pixel operations, past which it is in error and the element draws nothing,
  and its render's cancellation is polled between primitives (#994).

- The members of a page's `/Contents` array share one budget of 256 MiB, past which the rest of the page is
  dropped with a warning, and a member that the array names again decodes once. The 512 MiB cap applied to
  each member, so a 66 KB file that named one 64 MiB stream 16 times threw `OutOfMemoryError` (#1018).

- The viewer's guard around a document's script handler catches an `Error` too, and the script work it
  launches outside a composition runs in a scope whose failures are logged. A chapter that built a tree
  30,000 levels deep threw `StackOverflowError` past the guard, from a scope with no parent and no handler,
  which ends an Android app (#956).

- A book's `localStorage` and `sessionStorage` each hold up to 5 Mi UTF-16 code units of keys and values, and
  `setItem` throws `QuotaExceededError` past that, as the HTML Standard asks. A chapter script that stored in
  a loop filled the host's heap within its five-second budget (#957).

- A PDF document may set at most 1,000 timers, past which `app.setInterval` and `app.setTimeOut` throw, and
  one pump of the timers runs each due timer once within a slice of 50 ms, leaving the rest for the next
  pump, so a document cannot take the script thread for good (#959). The PDF runner keeps its last 100
  failures, as the EPUB session does, and both cut a failure's message to 2,000 characters and drop its
  cause, so a timer that throws a large message every frame cannot fill the heap (#960). The document
  budget counts the running event, and a grant of more time no longer erases time spent, so a document
  budget alone stops an endless loop (#961). A `calculateNow()` during a calculation round does nothing, as
  in PDFium and pdf.js, and a nested script no longer restarts the deadline of the event around it, so a
  calculate script that calls `calculateNow()` no longer runs without end (#962).

- A text field with the Password flag draws one asterisk a character, never its value, in the appearance
  that `setTextFieldValue` writes and on the page in the viewer, as ISO 32000-1, Table 228 asks (#954). Its
  accessibility node carries password semantics and no value, where a screen reader or any accessibility
  service read the password in clear (#953). `docs/editing.md` skips password fields when it saves.

- The tree that a book's script builds is laid out within the parser's limit of 32 levels: the snapshot that
  the layout reads moves deeper elements up to the last level, in order, as the parser does, and walks them
  with a stack of its own. A chapter whose script nested 30,000 elements made `chapterOpened` throw
  `StackOverflowError` (#955).

- On JS and wasm, a book's script can nest its tree past the call stack there: the walks that find a chapter's
  frames, images and scripts use a stack of their own, where a 30,000-level tree threw `RangeError: Maximum
  call stack size exceeded`. Each `innerHTML` finds the scripts it made in one host call, not four for each
  element, so setting 30,000 elements no longer takes 2.6 s of a script's five-second budget in a debug
  Kotlin/Native build, but 0.34 s (#955).

- A FlateDecode stream that ends early, lacks its Adler-32 trailer or has a corrupt block keeps what it
  inflated before the damage, with a warning, as MuPDF does. A page whose content had no trailer read as
  empty (#813). A PNG predictor decodes a short last row as far as it goes, reads an unknown row filter or
  an unknown `/Predictor` as none, and gives `/Columns`, `/Colors` and `/BitsPerComponent` outside Table 8
  their defaults, where each of these lost the whole stream and `/Columns 0` divided by zero (#814). For
  every `/Predictor` from 10 to 15 each row's own filter byte selects its function, as 7.4.4.4 says, so a
  stream whose rows are tagged otherwise than `/Predictor` names no longer decodes to garbage (#815). A
  `/Crypt` filter passes the data through, and a stream whose crypt filter is `/Identity` is not decrypted
  with the document's default filter, where both lost the stream (#817).

- One malformed token inside a dictionary or an array keeps the object, as MuPDF keeps it: a `#` without two
  hex digits in a name stays a literal `#`, a hex string byte that is no hex digit reads as 0, a keyword that
  is no value reads as null, and an integer past a `Long` holds at its limit instead of throwing or wrapping
  to an arbitrary value. A page dictionary with such a token became a blank page, and a catalog failed `open`
  (#806). A number with extra leading signs, a sign after its digits, or a lone sign or dot reads as one
  number, as MuPDF and pdf.js read it, so `--100` and the `0.000000000000-5684342` that Google Docs writes no
  longer split into an operator and the wrong operands (#809). The cross-reference `/Prev` chain is followed
  to its end, past the 32 sections at which a long-lived signed form lost its oldest objects silently (#810).

- An `/Encrypt /Length` below 40 reads as bytes, as MuPDF reads it, and one still outside 40 to 128 bits is
  a `PdfFormatException`; `/V 1` is always 40 bits. `/Length 5` threw `ArithmeticException` out of `open`,
  and a length given in bytes broke the empty password (#800). A `/Metadata` stream that does not decode
  reads as no XMP, so `metadata` falls back to `/Info`, where every read threw (#801). An attachment whose
  stream does not decode is an empty array, as its KDoc says, where `bytes` threw (#802). Repair keeps only a
  copy of an object that parses, so a later copy cut off by a partial download no longer replaces the
  complete one (#811), and between a direct copy and a copy in an object stream it keeps the one later in
  the file, the newer revision (#812).

- An encrypted file whose catalog, page tree or pages sit in an object stream opens: the object stream is
  decrypted as a whole before its filters run, and repair reads its members again once the password
  authenticates. Acrobat, qpdf and pikepdf write such files by default, and they failed with "Repair found no
  catalog that leads to a page tree" (#793). An AES-256 file whose `/StmF` or `/StrF` is `/Identity`, as
  Acrobat's "encrypt only file attachments" writes it, reads those streams or strings in clear, where they
  were decrypted into noise (#796).

- A `/BM` array takes the first blend mode that KitePDF recognizes, as ISO 32000-1, Table 58 says, where the
  first name alone made `[/Foo /Multiply]` blend as Normal (#782). A `CalCMYK` colour space renders as
  DeviceCMYK, as the PDF Reference and MuPDF say, where it read as DeviceGray and painted its four operands
  as one grey (#786). An image `/Decode` with a number that is not finite reads with its default range, where
  a NaN reached `roundToInt` and failed the page on several canvases (#805).

- A tiling pattern fill counts only the cells on the page, and paints up to 250,000 of them, where it painted
  nothing past 20,000: a fine hatch over a Letter page, or a fill that ran far past the page, left the area
  blank (#769). A negative `/XStep` or `/YStep` paints the same lattice as its absolute value, where the cells
  landed on the far side of the pattern origin and the fill clip cut them away (#771).

- A book that declares no language is not hyphenated automatically, as CSS Text 3, 5.4 asks: `hyphens: auto`
  breaks at soft hyphens alone there, where English patterns broke the words of a German or French book
  (#918). The `full-path` of `container.xml` is percent-decoded as the book's other URLs are, so a package
  document whose name has a space opens (#868).

- A document that declares ISO-8859-15 decodes as ISO-8859-15, where it read as windows-1252 and `œ` came out
  as `½` and `€` as `¤` (#878).
- The pure-Kotlin inflater reads a stored block that follows a dynamic block with a short end-of-block code. It
  dropped the whole bytes its symbol peek had buffered, so LEN and NLEN were read late and the stream failed on
  JS, Wasm and the native targets (#794).
- A TrueType composite component that sets `SCALED_COMPONENT_OFFSET` has its offset scaled with it, so a scaled
  accent lands where the font puts it (#816).
- Every contour of a CFF glyph is closed, not only the last. A Type 2 moveto now closes the open subpath, so
  outlined text keeps the closing edge of each contour (#778).
- A free-form triangle mesh cut off inside the padding of its last record keeps the triangles before the cut,
  where it painted nothing (#788).
- A mesh shading reads past 65,536 triangles or patches. The bound is now on the memory of the parsed mesh, the
  same for all three forms, and a mesh it cuts off says so through `kiteWarn` (#791).
- A WOFF font whose table length is 2^31 or more is skipped as invalid, where it threw and stopped every chapter
  of the book from laying out (#828).
- `rem` resolves against the computed font size of the root element, so `html { font-size: 62.5% } body { font-
  size: 1.6rem }` gives body text the reader's size, where it came out 1.6 times larger (#850).
- `white-space: nowrap` keeps its text on one line, on a block and on a span, where every space stayed a place to
  break (#845).
- `white-space: pre-line` collapses runs of spaces and tabs and keeps only the line breaks, where it kept every
  space as `pre` does (#846).
- A tab in preformatted text advances to the next tab stop, every `tab-size` spaces (8 by default), where it was
  one space wide. `tab-size` is read as a count of spaces or a length (#847).
- The content of `template`, `noembed`, `noframes`, `datalist` and a `dialog` without `open` no longer shows on
  an EPUB page or in its text, as the HTML Standard's rendering section hides them (#931).
- White space splits name the ASCII characters they mean, so `getPageNumWords`, `getPageNthWord`, ruby readings,
  note text and the SVG, XPS and CSS lists treat a no-break space the same on Kotlin/JS as on the JVM (#883).
- A unitless `line-height` inherits as the number, so a heading under `body { line-height: 1.5 }` gets lines 1.5
  times its own size, where it kept the body's points and its lines ran into each other (#831).
- A source line break between two Chinese or Japanese characters no longer becomes a space on the page or in its
  text, while one between Hangul syllables still does (#834).
- A dash pattern too fine to show strokes solid on the AWT canvas, as on the pure-Kotlin stroker, where it held a
  page for minutes or failed it with an `ArrayIndexOutOfBoundsException` from Java2D (#979).
- A stream inside an array or a dictionary finds its end by the `endstream` keyword instead of resolving an
  indirect `/Length`, so the parser's nesting cap and the resolution depth cap no longer multiply into a stack
  overflow (#965).
- `extractText()` decodes text after `Q` with the font that `q` saved, and text in a form with the font of its
  caller, as the renderer does. It kept the last `Tf` font, so a Helvetica word after a Symbol one read as Greek
  (#825).
- A simple font with an embedded CFF or Type 1 program and no `/Widths` advances each glyph by the width its
  charstring gives, as it already did for TrueType, where every glyph took the default width (#916).
- An `@font-face` tries its sources in the order the author wrote them, where they were sorted by file extension,
  so a remote first source is fetched again (#882).
- An `@font-face` whose first source is missing or no usable font goes on to its later sources, where the rule
  gave up (#880).
- A style sheet imported twice by sheets that form no cycle takes its place in the cascade at each import, where
  every import after the first expanded to nothing (#884).
- A numeric character reference in a `text/html` chapter follows HTML's rules: `&#150;` is an en dash through
  windows-1252, and `&#0;`, a surrogate or a number past U+10FFFF is U+FFFD. XHTML chapters keep XML's rules
  (#871).
- An `@media` block, and a `link`, `style` or `@import` with a media list, applies only when its query matches a
  screen of the page's size: `print`, `speech` and unknown types such as `amzn-kf8` no longer restyle the page,
  and `width`, `height`, `orientation` and `prefers-color-scheme` are read (#841).
- `vw` and `vh` measure the page's content area whatever the property, and `vmin` and `vmax` are read, where
  `font-size: 10vw` was a tenth of the parent's font size (#849).
- Search joins the lines of a reflowable block by how each line ended, as `copyText` does, so a Chinese word that
  wraps between two characters and a compound that wraps after its own hyphen are found (#919).
- A word hyphenates by the language of the element it is in, so a `<span lang="de">` in an English chapter breaks
  at German points, where the chapter's one language applied to all its text (#864).
- `text-transform` uses the full case mappings, so `Straße` uppercases to `STRASSE`, a capital sigma that ends a
  word lowercases to `ς`, and a Turkish or Azeri `i` keeps its dot as `İ` (#873).
- A simple font with `/Widths` but no `/FirstChar` keeps its widths, read from code 0 as Poppler reads them,
  where every glyph advanced by 500 (#657).
- `/MissingWidth` is read from the font descriptor, integer or real, so a code that `/Widths` does not cover
  advances by it instead of 0 (#655).
- A CFF font with the predefined Expert or ExpertSubset charset names its glyphs in that charset's order, where
  it took the ISOAdobe names and its old-style figures and small capitals drew nothing (#818).
- A simple TrueType font whose only cmap is the Macintosh (1,0) subtable finds its glyphs through Mac OS Roman
  codes, so WinAnsi `é` no longer draws as `È`, and a symbolic font with a (3,0) and a (1,0) subtable uses the
  (3,0) one (#677).
- Standard-font text that the writer creates names `/Encoding /WinAnsiEncoding` in its font dictionary, so `café`
  reads back as written in every reader, KitePDF included, where it read `cafØ` (#668).
- The writer encodes standard-font text through WinAnsiEncoding, so curly quotes, dashes and the euro sign draw
  instead of `?`, a C1 control is no longer passed through, and `stringWidth` measures what is drawn (#670).
- A text string without a byte order mark reads as PDFDocEncoding, so a title's em dash, euro sign, curly quotes
  and `fi` ligature come back as themselves instead of C1 controls; a UTF-8 mark is recognised, and a date stored
  as a UTF-16 text string is read (#690).
- `ContentStreamBuilder.restore()` brings back the font that `showText` encodes for, as `Q` restores the PDF
  font, where text after `restore()` was written in the encoding of the inner font (#733).
- A second `setInfo` call keeps the values of the first, where it undid them or orphaned their object (#686).
- Saving an edited document keeps the first `/ID` string and writes a new second one from the file as written,
  where both stayed as they were (#738).
- A page that is removed around, reordered, inserted, copied or grafted keeps the `/CropBox` it inherited from
  the page tree, where it showed its whole media box (#685).
- SVG path data reads arc flags without a separator and a number that starts with a dot after another, as SVGO
  writes them, and a command in error ends the path there, as SVG 2 asks (#696).
- An SVG arc that ends where it starts is left out, where it added a curve of NaN points that made Skia drop the
  whole shape (#701).
- An SVG `fill` or `stroke` colour with alpha, such as `rgba(255,0,0,0.5)` or `#ff000080`, paints with that
  alpha, and `fill="transparent"` paints nothing instead of the inherited fill (#723).
- An SVG filter list attribute with a number that is not finite, such as `1e400`, is in error and passes the
  input through, where it made NaN pixels that failed the page (#737).
- XPS gradient stops that share an offset are kept in markup order, so two of them draw a hard colour edge
  instead of a ramp (#749).
- An XPS dashed stroke takes `StrokeDashCap`, so XAML's dotted lines draw, and `StrokeEndLineCap` caps the end of
  each open figure where it differs from `StrokeStartLineCap` (#747).
- An XPS colour written as `ContextColor` paints, read by its channel count as gray, RGB or CMYK, where the path,
  stroke or glyph run painted nothing (#743).
- `util.printf` truncates `%d` and `%x` as Acrobat and PDFium do, writes `%x` unsigned, and prints six decimals
  for a bare `%f` (#763).
- `util.printf` with the `,2` or `,3` flag writes a comma as the decimal mark, and `,4` groups with an
  apostrophe, where `%,2.2f` of 1234.56 gave `1.234.56` (#761).
- `AFSimple_Calculate` counts an empty field as 0 and stores the result rounded to six decimals, as PDFium does,
  so an average with an empty field halves and 0.1 + 0.2 stores `0.3` (#772).
- `AFSpecial_Format` puts every phone number and SSN through its mask, as PDFium, MuPDF and pdf.js do, where a
  value of another length stayed as typed (#776).
- `AFNumber_Keystroke` refuses an exponent and the decimal mark of the other separator style, on a keystroke and
  on commit (#785).
- `getPageBox` answers the box a script names, Media, Crop, Bleed, Trim or Art, where it answered the crop box
  for every name (#787).
- Setting `this.calculate` or `app.calculate` to false stops a form's calculations, even midway through a round,
  until a script sets it back (#781).
- A field script that does not compile, or that the engine stops, answers its event with the event's own values,
  where it took the result of the event before it, often another field's value (#751).
- A script reaches a field that has kids: `getField` answers it by its own name, and `getArray` answers the
  terminal fields under it, so `AFSimple_Calculate("SUM", "amount")` sums `amount.0` and `amount.1` (#753).
- An SVG whose root element comes after a long XML prolog, such as an Illustrator export with entity
  declarations, is recognised by `KiteDoc.formatOf` and `open`, which read past the first 512 bytes to the root
  element (#740).
- A ZIP entry name without the UTF-8 flag reads as code page 437, or as the Unicode Path extra field gives it, so
  a comic whose names an older tool wrote opens instead of reading as empty; a name that is valid UTF-8 stays
  UTF-8 (#762).
- A shading, pattern, function or graphics state entry stored as an indirect object, such as `/Coords`, `/BBox`,
  `/C0` or `/ca`, is read, where it read as absent and a gradient or pattern fill painted nothing (#777).
- `KiteDoc.open` with a wrong password throws `KiteWrongPasswordException` for an encrypted PDF whose header is
  past the first kilobyte, and retries a non-ASCII password as Latin-1 there too, where it said the file was not
  readable (#823).
- An embedded TrueType font whose `hhea` metric count is above `maxp.numGlyphs`, or whose `numGlyphs` is past
  what `loca` holds, keeps its glyphs, where the whole program was dropped for a substitute face (#792).
- Search matches across the Latin ligatures U+FB00 to U+FB06, so "find" finds a page that draws `ﬁnd`, and
  `extractText()` writes a ligature as its letters, as PDFium and Poppler do (#807).
- A comic page whose TIFF header points its directory past `Int.MAX_VALUE` shows the placeholder, where it threw
  out of `displayWidth` and broke the comic's layout (#760).
- A comic's `.tif`, `.tiff`, `.avif`, `.jxl` and `.jfif` entries are pages, which the decoders already read, and
  `KiteDoc` recognises a comic that mixes them with other images (#755).
- An XPS image brush reads the resolution of a TIFF from its tags, and of a camera JPEG from its EXIF segment, so
  its `Viewbox` shows the right part of the image, where both counted as 96 dpi (#752).
- On Kotlin/Native each thread gets a lock owner id of its own from a counter, where a 32-bit hash of
  `pthread_self` let two threads share an id and enter one `KiteLock` together, and `unlock` from a thread that
  does not hold the lock fails, as on the JVM (#773).
- A `PageRenderer` that draws a second page draws a form without `/Resources` with that page's resources, where
  it kept the fonts, colour spaces and graphics states of the first page that drew it (#767).
- When a soft mask's content or mask callback, or a raster step's content, throws, `KiteRasterCanvas` drops the
  layer it opened and stays usable, where every later paint went into the lost layer (#765).
- A stencil mask drawn while the fill colour is a pattern paints the pattern through the mask, where it painted
  flat black (#780).
- The renderer applies one dash rule before every canvas: a negative phase wraps into the pattern, and an array
  with a negative entry strokes solid, where the canvases drew such lines three different ways (#770).
- A `/CIDToGIDMap` stream that does not decode reads as `/Identity`, and an Indexed lookup stream that does not
  decode reads as empty, each with a warning, where either failed the whole page (#646, #647).
- A Type 0 font whose ToUnicode CMap declares a one-byte codespace, or none, reads each code of its encoding
  whole, where `<0041>` came out as U+FFFD and `A` (#651).
- An accented letter that a CFF font builds with the `seac` form of `endchar` draws its base and its accent,
  where it drew nothing, so `café` in an embedded Type1C font lost its `é` (#649).
- An embedded Type 1 program whose `/Length1` is a few bytes off, or that has no `/Length2`, keeps its glyphs:
  the encrypted part starts after the `eexec` token, and a program that yields no charstrings counts as no
  program, so a host face stands in for it in every render mode (#672).
- An embedded `/Encoding` CMap that extends another through `usecmap` or `/UseCMap` keeps its base: the base
  splits the codes and maps the ones the override leaves out, and gives the writing mode, where every two-byte
  character drew as two wrong glyphs (#653).
- `setButtonValue` selects the radio button that an `/Opt` export value stands for, by its index name, and
  refuses a value that names no button with `IllegalArgumentException`, where both turned every button off
  (#695).
- `setInfo` sets `/ModDate` to the time of the edit and rewrites the catalog's XMP packet to match, `dc:title`,
  `dc:creator`, `dc:description`, `pdf:Keywords`, `xmp:CreatorTool`, `pdf:Producer` and the two XMP dates, where
  the packet kept the old title (#692).
- `PdfSigner.prepareSignature` keeps the page, form and catalog edits staged earlier in the same editor, where a
  stamp, a rotation or `/NeedAppearances` went back to the base (#680).
- `PdfSigner.prepareSignature` keeps every other field and annotation when `/AcroForm` is direct or `/Fields` or
  `/Annots` is an indirect array, where signing took them out of the form and off the page (#674).
- A `PdfScriptRunner` whose policy runs no script never opens a script engine, so a DENY runner stores form
  values where QuickJS cannot load or the event budget has passed, and an engine that fails to load with an
  `Error` is recorded as a failure instead of escaping (#894).
- A PDF runner whose first script comes long after it was made runs it, as the setup of the Acrobat API no longer
  counts against an event's budget; a setup that fails is recorded and leaves no half-made engine, so the next
  call tries again (#869).
- Where the QuickJS library of KiteJS cannot load, a PDF's or a book's first script is a recorded failure, where
  the `UnsatisfiedLinkError` or `NoClassDefFoundError` left the runner and could end the app (#830).
- The time an `app.alert` or `app.response` dialog waits for the reader no longer counts against a script's
  budget, where a reply after five seconds stopped the script that asked (#872).
- A book or a document that declares a legacy single-byte encoding of the WHATWG Encoding Standard, such as
  windows-1251, KOI8-R or ISO-8859-7, decodes with that encoding's own table, where it decoded as windows-1252
  (#878).
- The writer writes a name that holds a character above U+00FF as its UTF-8 bytes, where it kept each character's
  low byte, so `/€` came out as `/#AC` and two names could write the same bytes (#742).
- A field appearance writes the /DA font name with its escapes, as its resources write it, so a font named
  `/F#20A` no longer becomes `/F A`, an unknown operator before a `Tf` short of operands (#728).
- A signature is trusted only when the path from its signer to the trust anchor holds by RFC 5280, 6.1: each
  issuer below the anchor is a CA by its basicConstraints, with keyCertSign when it has a key usage, within its
  path length constraint, and no certificate below the anchor has a critical extension KitePDF does not process.
  A certificate issued by an end entity read as valid and trusted. `detail` names the rule a refused path breaks,
  and revocation data counts only from an issuer that may issue (#999).
- `PdfSignatureValidation.certificatesValidAtSigning` says whether every certificate of the chain below the trust
  anchor was inside its validity period at the signing time, null when the signature states no time. A chain that
  was not is no longer trusted: `isTrusted` is false and `detail` names the certificate. This changes `isTrusted`
  for a signature made with an expired certificate (#634).
- A document timestamp is trusted only when its signer's certificate is a time stamping authority's, with the one
  critical extended key usage id-kp-timeStamping (RFC 3161, 2.3), and a signature only when its certificate's key
  usage, if it has one, allows signing. Any trusted certificate could state a timestamp's time (#1000).
- Revocation data says `Good` only when it is current at the signing time, by its next update, and a CRL only
  when its issuing distribution point covers the certificate and it has no critical extension KitePDF does not
  process. A signer revoked in March could embed a CRL of the year before and read as good (#1001).
- A document opened with its owner password reports every permission, as ISO 32000-1, 7.6.3.1 gives the owner
  full access, with `rawFlags` still the document's `/P`. It reported the user's restrictions, so an app that
  follows them locked the owner out (#998).
- A page operation of the editor that throws leaves the page order as it was. A refused `removePage` of the last
  page emptied the tracked order, so the next page operation dropped that page (#736).
- `KiteZoomSpec` refuses an infinite `minZoom` or `maxZoom`, `KiteRenderSpec.Rasterized` an infinite `quality` or
  a negative `cacheBudgetBytes`, and `KiteRenderSpec.Vectorized` an infinite `hairlineWidthPx`, with
  `IllegalArgumentException`. An infinite zoom bound left the viewer at an infinite zoom (#667).
- An SVG `<clipPath>` applies its own `transform`, and is the union of its children, each under its own `clip-
  rule`: an even-odd child keeps its hole, and two children wound in opposite directions no longer cancel where
  they overlap (#727, #731).
- An SVG `<image>` of a raster picture fits its box by `preserveAspectRatio`, `xMidYMid meet` by default, where
  it always stretched the picture to the box, so photos and covers in SVG drew distorted (#710).
- A `<use>` of an SVG `<symbol>` draws it as a viewport of the use's width and height, fitting the symbol's
  `viewBox` by its `preserveAspectRatio` and clipping to it, and the symbol's presentation attributes reach its
  children. Icon sprites drew unscaled and black (#704).
- A single SVG shape or text with both a fill and a stroke composites once at its own `opacity`, as a group, so
  the inner half of the stroke no longer stacks on the translucent fill into a darker band (#720).
- GPOS pair kerning stored behind an Extension lookup (type 9), as large fonts store it, applies in EPUB layout.
  It was skipped, so such a font set with no kerning (#784).
- `PdfPage.extractText()` leaves out the text of an optional content group that the default configuration turns
  off, in marked content and in a form XObject whose `/OC` is off, by the renderer's own rules. It read that
  text, while the page, structured text and search left it out (#822).
- In a book, a character followed by a variation selector draws the glyph the font's cmap format 14 subtable maps
  the pair to, so ideographic variation sequences keep their variant forms. `TrueTypeFont.glyphIdForVariation`
  and `TtfCMap.variationGlyphIdFor` look a pair up (#914).
- Search takes `KiteSearchOptions`: `wholeWord` keeps only matches with no letter or digit beside them, and
  `ignoreDiacritics` folds the text and the needle by canonical decomposition without their non-spacing marks, so
  "resume" finds "résumé" in precomposed and decomposed form. `KiteStructuredText.search`, `EpubDocument.search`,
  `PdfPage.search` and `PdfDocument.search` each have an overload that takes it (#943).
- Every JVM and Android artifact is Java 11 bytecode, as ImageKodec and KiteJS are, where it was Java 21: an app
  on Java 17 failed with `UnsupportedClassVersionError` on the first class it loaded. The README and the platform
  page say Java 11 or newer, and the consumer check builds on Java 11 (#683).
- `PdfScriptRunner.keystroke` with `commit = true` runs the keystroke that ends the edit, with `event.willCommit`
  true, the whole value in `event.value` and no change, and stores nothing. It ignored `commit` (#779).
- In `KiteDocView`, a text field that the reader leaves without changing its value runs only its blur script. It
  was committed again, which ran its validate script, every calculation and every format script, as Acrobat,
  PDFium and pdf.js do not (#783).
- `setTextFieldValue` and `setChoiceValue` draw the value in the `/DR` font that the field's `/DA` names, when it
  is a simple font with WinAnsiEncoding, measured by its standard 14 metrics when it is one. They staged a
  Helvetica under that name, so a field that asked for Times drew in Helvetica (#707).
- `setTextFieldValue` and `setChoiceValue` redraw every widget of a field, each for its own `/Rect`, before they
  clear `/NeedAppearances`. A field shown on several pages showed the new value on the first only (#702).
- A field appearance that `setTextFieldValue` or `setChoiceValue` writes draws the widget's `/MK` background and
  border under the value, and every field appearance, the viewer's too, turns with `/MK /R` and puts one
  character in each cell of a comb field. `setTextFieldValue` cuts a value longer than `/MaxLen` to it (#715,
  #722, #719).
- `PdfEditor.setChoiceValue` draws the option's text in a combo box instead of its export value, and draws a list
  box's rows with the selected one highlighted (#700).
- `AFNumber_Format` negative style 1 writes no minus sign and turns the text red, as PDFium, MuPDF and pdf.js do.
  A script's `field.textColor` now lives in `PdfFormState.textColor` / `setTextColor`, and the live widget
  appearance draws the text in it (#766).
- A field with a format script shows the formatted text (`$1,234.50`) in the viewer and keeps its value raw;
  `PdfFormState.formattedValue` holds it. A commit now runs only the format scripts of fields whose value changed
  (#758).
- An embedded CMap finds a code's range by binary search when its ranges do not overlap, so a ToUnicode written
  as one `bfrange` per character no longer walks every range for every glyph (#797).
- Every canvas weighs a PDF luminosity soft mask by 0.30 R + 0.59 G + 0.11 B, the Skia canvas included, and an
  SVG `mask` by the CSS luminance weights through the new `SoftMask.Kind.CssLuminance` (#799, #821).
- A one- or three-component JPEG 2000 image keeps the `/ColorSpace` its dictionary names (Indexed, Separation,
  CalGray, ICC), as ISO 32000-1 Table 89 asks, and an Indexed one decodes in full (#808).
- `PdfImage.jpeg` reads the size and the colour space from the JPEG's frame header (grey, RGB or CMYK, with
  `/Decode [1 0 1 0 1 0 1 0]` for an Adobe CMYK file) and refuses a size that differs; the new `jpeg(bytes)`
  needs no size. `PdfImage.jpx` names no `/ColorSpace`, so the JPEG 2000 data's own applies, unless the new
  `colorSpace` overload asks for one (#745).
- An image in a DeviceN, calibrated or other general colour space converts each distinct sample tuple once
  instead of each pixel; a 2000 by 2000 duotone of noise went from about 1.5 s to 135 ms on the JVM (#798).
- An image whose colour space a page's `/DefaultGray`, `/DefaultRGB` or `/DefaultCMYK` replaces decodes once for
  every draw under the same defaults, and keeps one identity for the canvases' bitmap caches, instead of decoding
  on every draw (#803).
- A JPEG 2000 image of a PDF no longer decodes at an eighth when its page loads: the codestream and JP2 headers
  give its decoded space, and `ImageKodec.probe` its opacity channel (#744).
- A media overlay clip value with the SMIL `npt=` metric reads, and a clip whose value cannot be read goes
  without its audio instead of playing its whole file (#708).
- A keystroke whose call to the keystroke script is cancelled, because the field lost the caret or the view left,
  no longer writes its key into the form (#734).
- A keystroke answer no longer replaces a value that the host or a script wrote to the text field while the
  keystroke script ran; the input moves onto the new value. `PdfFormState.setValue` takes an expected revision
  for this (#735).
- When the host gives `KiteDocView` a new `scripts` handler while a text field has the caret, the field ends its
  edit on the old handler and takes the caret again under the new one, so its keys, the form the page draws and
  the commit go to one handler (#739).
- `KiteDocViewState.commitFocusedField` waits for the commit, the blur and every script call queued before them
  even when a call suspends, as a paused script on the web does (#741).
- A check box or radio button with `/MK /R` turns its box and mark with the widget, in the saved appearance and
  the viewer's own (#722).
- `ImageDecoder.decodeRaw` returns null for sides that are not positive or a pixel array shorter than `width *
  height * 4`, on every target, where Skia read past the array (#892).
- With `/NeedAppearances true`, a text or choice field draws from its value, `/DA` and `/MK` instead of from a
  stored appearance a server left stale (#910).
- `EpubDocument.isLinear(chapter)` reports a spine item's `linear="no"`, and
  `KiteDocViewState.skipsNonLinearChapters` (off by default) lets next and previous page step over such chapters;
  links, the table of contents and bookmarks still open them (#928).
- `AwtCanvas` draws through its own copy of the host's `Graphics2D`, so the host's font, colour, stroke, paint
  and rendering hints are the same after a page as before it (#866).
- `AwtCanvas` wraps an image's packed pixels in its bitmap instead of copying them one at a time through
  `setRGB`, which took 280 to 590 ms for 20 megapixels (#870).
- On a `Graphics2D` without a clip, `AwtCanvas` paints an unclipped `sh` across the whole surface, past 10,000
  pixels and at negative coordinates (#861).
- `image-rendering: pixelated` (and `crisp-edges`, `optimizeSpeed`) on an EPUB `<img>` or an SVG `<image>`, and
  `imageSmoothingEnabled = false` on a book's canvas, draw an enlarged image with hard pixel edges;
  `KiteImageData.withInterpolate` is public (#936).
- A book's CSS reads `calc()`, `min()`, `max()` and `clamp()` in lengths, percentages, numbers and line heights,
  with `+`, `-`, `*`, `/` and nesting; `CssValues.number` reads a number that one of them gives (#930).
- A book's CSS counters work: `counter-reset`, `counter-increment` and `counter-set` run in document order with
  CSS scoping, and `counter()` and `counters()` in `content` print them in the predefined counter styles (#934).
- The EPUB cascade maps the HTML presentational attributes of older books: `align` on blocks, table parts, images
  and `hr`, `bgcolor`, `font` colour, face and size, `width` and `height` on table parts and `hr`, and `center`
  is a centred block (#843).
- `@font-face` matches by numeric weight as CSS Fonts 4, 5.2 does, takes weight ranges such as `300 700`, and
  honours `unicode-range`, so a Thin face declared before the Regular one no longer draws normal text (#929).
- The reader's `justify` setting reaches body text only, so centred headings and table headers keep their
  alignment, and a reader font family leaves `pre`, `code`, `kbd`, `samp` and `tt` monospace (#855).
- A floated block without a width takes its shrink-to-fit width instead of half the column, so a drop cap or a
  short side note sits next to the text (#851).
- A line's leading splits in two around its text, half above and half below, with the ascent and descent of the
  text's face (`hhea`) or 0.8 and 0.2 em, so a large `line-height` no longer leaves the text at the top of its
  line (#852).
- EPUB, SVG and CBZ images draw upright by their EXIF orientation, and a CBZ page takes the upright size of its
  photo; `KiteImageData.fromEncodedImage(bytes, applyOrientation)` keeps the stored order when asked, as XPS
  image brushes do (#826).
- A canvas that a book's script drew paints in a document made by `withSettings` too, as its pixels now live with
  the shared chapter trees (#854).
- An EPUB page's text or links built while a script edit lays the chapter out again are no longer stored in the
  new layout's cache, so `textContent` cannot keep returning the old text (#890).
- The EPUB outline's page numbers follow a chapter that a script edit or a `:target` change lays out again
  (#888).
- A book's script that measures after each change lays the chapter out for the measurement without telling the
  viewers, and the call announces once when it ends, so a measuring loop no longer makes every viewer count its
  pages each time (#874).
- Redaction judges an annotation by the rectangle the renderer draws it at, with indirect entries resolved, and
  removes one whose `/Rect` cannot be read instead of keeping it over the black box (#630).
- Redaction reads the `/LW` and `/ML` that an ExtGState sets at `gs`, so a wide line whose ink reaches a region
  is removed as one widened by `w` is (#633).
- A redacted file attachment takes its file out of the catalog's `/Names /EmbeddedFiles` tree too, so the file no
  longer survives in the saved bytes (#632).
- Redaction redacts a soft mask group that paints into a region, in a copy of its own that the page's `gs` then
  names, so text a page draws only through a mask goes with the region (#631).
- A redaction box and a stamp land in default user space when the page content leaves a `q` open or has a `Q` too
  many (#1014).
- A redacted page loses its `/Thumb` and its `/PieceInfo`, and a redacted form XObject its `/PieceInfo`, as the
  editor cannot redact a picture of the old page or an application's private copy of it (#1011).
- A marked-content sequence whose content a redaction removes loses its `/ActualText`, `/Alt` and `/E`, inline or
  named, so `extractText` no longer reads the removed words from them (#1008).
- Redaction drops a font that only the removed text used from the page's or form's `/Resources /Font`, so its
  program, or the glyph pictures of a Type 3 font, no longer stay in the file (#1013).
- A redacted image leaves the file when the page inherits its resources from the page tree or shares them with
  pages that do not draw it; an image another page still draws stays (#1010).
- Redacting a form XObject on one page no longer changes what other pages or forms draw: the redacted place gets
  a copy, and the original loses its name only where nothing still draws it (#1007).
- A fill or stroke in a tiling pattern colour whose painted area meets a redaction region goes, as an image does,
  and the pattern leaves the resources when nothing else paints with it, so the cell's text and images no longer
  stay under the black box (#1012).
- In a tagged PDF, a structure element whose marked content a redaction removes loses its `/ActualText`, `/Alt`
  and `/E`, so `readingOrder` no longer returns the removed paragraph or the description of the removed picture
  (#1009).
- Redaction tests a text run by where its ink can reach: a font's `/FontBBox` (a Type 3 font's through its
  `/FontMatrix`) where it passes the usual band, and half the pen past the outlines for a render mode that
  strokes, so a high Type 3 glyph or wide stroked text in a region goes (#1017).
- `saveRewritten` leaves out a page that `removePage` or `setPageOrder` took out, even when a bookmark, a link,
  `/OpenAction` or another reference names it; those references are written as `null` (#1016).
- `graftPage`, `appendPage` and `mergeDocument` copy a page with what it draws or shows, not the source's other
  pages: a link to an uncopied page loses its destination, and a widget becomes a field of its own (#1015).
- Signature validation counts a choice field's `/I` and `/TI` and a rich text field's `/RV` as filling, so a
  certified form filled with a choice or rich text keeps its permitted changes (#997).
- A signature's changes are judged by the certification level and the field lock of the signed revision: a later
  revision can no longer raise the level with a signature of its own, loosen a signed field's lock, or re-point a
  signed field's /V (#1002).
- A signature's change report now compares the members of an object stream that a later revision writes again
  under its own number, so a font, page or field changed that way is no longer hidden (#1003).
- A signature's change report now sees an annotation taken off a page or put on one, a direct annotation added,
  and a form field removed from the form, which no longer pass as no change (#1004).
- A signature's change report now files a change to what a page draws with as page content, even where an
  appearance stream also reaches it, so page content shared with an appearance can no longer be replaced as a
  permitted change (#1005).
- redactRegion and redactRegions take RedactImages.Pixels, which keeps an image that a region meets and blanks
  only the pixels under the region, its soft mask too, so redacting a line of a scanned page no longer removes
  the scan (#926).
- saveRewritten keeps the encryption of an encrypted document, its password and its permissions, also with object
  streams and after a redaction; saveRewritten(useObjectStreams, keepEncryption = false) writes a decrypted copy
  (#1006).
- PdfEditor.encrypt sets new passwords and permissions on an existing document, and removeEncryption takes the
  encryption off; both apply at saveRewritten, and need the owner password or a user password that allows changes
  (#927).
- PdfSignatureValidation.timestamp reports the signature time-stamp token of a signer: its time, whether it is
  valid and trusted, and the authority's certificate; a trusted token's time is the time certificate dates and
  revocation are judged at (#925).
- PdfSigner.prepareSignature takes PdfSigner.Options: the signer's name, reason, location, contact and signing
  time, and the appearance of a visible signature, with a default that prints them; saveForSigning finds its
  placeholders only in the revision it wrote (#922).
- PdfSigner.Options.certificationLevel makes a certification signature at level 1, 2 or 3, with its DocMDP
  reference and the catalog's /Perms /DocMDP (#923).
- PdfSigner writes PAdES pieces: Options.subFilter takes ETSI.CAdES.detached, prepareDocumentTimestamp stages a
  document timestamp, and PdfEditor.addSecurityStore adds certificates, CRLs and OCSP responses with /VRI entries
  to the document security store (#924).
- PdfImage.raw embeds samples in DeviceGray, DeviceRGB, DeviceCMYK, an Indexed palette or an ICC profile, at 1,
  2, 4, 8 or 16 bits, with /Decode, /Interpolate and an alpha plane (#920).
- PdfEditor and PdfBuilder write attachments (with /AF associations), an outline, page labels and the XMP packet:
  setAttachment, removeAttachment, setOutline, setPageLabels and setXmpMetadata (#921).
- The JVM and Android local openers refuse a document past DEFAULT_MAX_LOCAL_DOCUMENT_BYTES (128 MiB) with
  KiteFormatException instead of running out of memory, and take a maxBytes to raise it (#829).
- On Apple platforms a file over 2 GB is refused with the documented format exception, instead of a negative size
  or the first bytes of the file opened as the file (#832).
- The open functions declare @Throws, so a Swift or Objective-C caller gets an error it can catch for a wrong
  password or a broken file instead of the app ending (#706).
- KiteDocViewState.zoomRange is public: the bounds setZoom clamps into after the layout's own rule, as snapshot
  state for a host's zoom slider (#900).
- KiteDocViewState.visiblePages lists every page at least partly on screen, as snapshot state, for reading
  progress and read marks (#901).
- KiteDocViewState.dropCaches frees the viewer's caches for a low-memory signal: the bitmaps of pages off screen,
  the vector images, the glyph masks, and the PDF's own caches (#903).
- Arabic and Hebrew text from a PDF reads in logical order: extractText, structured text lines, search and copied
  text turn a right-to-left line from the order its glyphs stand on the page into the order it is read in (#913).
- A book's page text holds right-to-left text in logical order, at the paragraph's own direction, so copying and
  searching Hebrew or Arabic in an EPUB works; Bidi.logicalOrder and logicalEdges are shared with PDF text
  (#933).
- EPUB layout honours inline direction: dir="auto", <bdi>, <bdo> and the unicode-bidi property open the
  embeddings, overrides and isolates of UAX #9 around their content (#932).
- PdfEditor.flatten draws the fields and annotations of a page or the whole document into the page content and
  takes them off, for what prints or what shows, as a final copy of a filled form (#949).
- PdfDocument.exportXfdf and exportFdf write a form's values as XFDF or FDF, and PdfEditor.importFormData applies
  such a file through the field setters, reporting the names it could not apply (#950).
- A document script's getAnnots, getAnnot, getLinks, getOCGs and getPageNthWordQuads answer from the document
  instead of returning nothing, and the docs list the calls that are still stubs (#937).
- PdfDocument.layers lets an app switch the layers that rendering and text extraction follow, with radio-button
  groups, locked groups, alternate configurations and print states; KiteDocViewState.setLayerVisible redraws the
  pages (#938).
- SVG markers draw: marker-start, marker-mid, marker-end and marker on paths, lines, polylines and polygons,
  sized by markerUnits and the viewBox, placed by refX and refY, turned by orient (#941).
- SVG text inside a textPath draws along its path, each glyph's middle at its distance from startOffset and
  turned to the tangent, and the page text and search find it (#940).
- FictionBook 2 books, HTML pages and plain text open as books through the EPUB engine: EpubDocument.openFb2,
  openHtml and openText, and KiteDoc recognises FB2 and HTML (#946, #947).
- Kindle books without DRM open as books (#948). `EpubDocument.openMobi` and `isMobi`, and `KiteDocFormat.Mobi`,
  which `KiteDoc.formatOf` sniffs from the `BOOKMOBI` database header. The reader decompresses PalmDOC and
  HUFF/CDIC text records and strips their trailing entries. A KF8 book (`.azw3`, or the KF8 half of a joint file)
  is rebuilt from its skeleton, fragment and FDST records, with its `kindle:embed`, `kindle:flow` and
  `kindle:pos` references, fonts and NCX table of contents. A MOBI 6 book is cut at its page breaks, with its
  `filepos` links, `recindex` images and legacy indents. A book with DRM throws with a message that says so. The
  corpus gains Project Gutenberg's Alice as AZW3, MOBI 6 and the EPUB they were made from, and the Kindle books
  read with the EPUB's text and contents.
- Shaped text and paragraphs in `PdfBuilder` (#945). In the `kitepdf` module, `ShapedFont`, `shapedText` and
  `paragraph` shape text as the EPUB layout does before writing it: GSUB with the shaper of each script, Arabic
  joining, GPOS marks and kerning, and UAX #9 ordering. `paragraph` breaks lines into a box, with hyphenation by
  language, alignment and line height, and returns the text that did not fit. `ContentStreamBuilder.showGlyphs`
  and `glyphs` write positioned `PdfGlyph` values with `TJ` and `Ts`. Their text goes into the `/ToUnicode` map,
  which now holds a whole cluster per glyph, and into an `/ActualText` where the map cannot give it back.
  `KiteShaper` in `kitepdf-epub` shapes a line in any font, and its glyphs and positions match `hb-shape` for
  Arabic and Devanagari.
- Highlights that follow their words through a reflow (#944). `KiteTextRange` in `kitepdf-core` holds a stretch
  of a reflowable book by its `KiteBookmark.Flow` offsets, with its quote and context. `encode` and `decode` save
  it as one line of text. `KiteDocument.textRangeOf` builds a range from a selection or from two positions, and
  `KiteDocument.locate(range)` gives its quads in the current layout, one hit for each page, across page breaks
  and chapters. When the text changed, `locate` finds it again by its quote and context, or returns null instead
  of moving to other words. `KiteHighlight(range)` and `KiteDocViewState.textRangeOf(selection)` use them in the
  viewer. `KiteTextLine.sourceOffsets` gives the chapter offset of each character of a page of a book.
- Animated GIF, APNG and WebP images play in the viewer (#939). `KiteImageData.animation` carries a
  `KiteImageAnimation` for an image whose header names several frames, and `KitePage.animations` lists those of
  an EPUB or CBZ page. The viewer decodes their frames off the main thread within a budget and plays them while
  the page is in the viewport. A loop count stops on the last frame. `KiteDocViewState.animateImages` turns
  playback on or off, and by default it follows the platform reduced-motion setting. Renders outside the viewer
  keep the first frame.
- A script element that a book's script inserts now runs (#935). One with a src runs in a task, as an async
  script, then fires `load`, or `error` when the book lacks the file, which then goes on the failure list. An
  inline one runs when it is inserted, and setting the `src` of an empty one runs it then. A script that
  `document.write` writes runs too. Scripts that `innerHTML` and its kin parse never run, as in a browser. The
  window's `load` waits for the inserted scripts. Parser scripts with `defer` run after the parse, in order,
  before `DOMContentLoaded`, and those with `async` right after them.
- `EmbeddedFont.load` embeds a font with only CFF2 outlines, such as a variable OpenType font with PostScript
  outlines, instead of throwing (#917). Its glyphs are written as CFF at the default instance by the new
  `Cff2Converter` of `kitepdf-core`, and embed as `CIDFontType0C` through the existing subsetter. KitePDF and
  Poppler draw it, and its text reads back.
- Paints under one soft mask share it (#912, in part). The PDF renderer hands the canvas the same mask callback
  while the same mask applies in the same coordinate system, and `KiteRasterCanvas` keeps the mask it rendered
  for that callback under the same clips. 100 squares under one luminosity mask render in 137 ms instead of 2.7 s
  there, with the same pixels.
- The graphics state transfer function, `/TR` and `/TR2` of an ExtGState, maps every painted colour (#909).
  `/TR2` wins over `/TR`, `/Identity` and `/Default` reset it, and an array gives each of red, green and blue its
  own function. The renderer paints under it through the canvas raster step and maps the result, so fills,
  strokes, text, images and shadings are all mapped, as Poppler maps them. `ExtGState.transfer`,
  `GraphicsState.transfer` and `KiteTransfer` hold it.
- An accented letter that an OpenType CFF font builds with `seac` keeps its base and its accent in a PDF that the
  writer embeds the font in, whole or subset (#902). The subsetter writes such a glyph from its outline, since
  the CID-keyed font it makes has no glyph names for `seac` to find the components by. Poppler drew nothing for
  it before.
- GPOS marks take the lookups of the language system of their text (#915): those of the `mark`, `mkmk`, `abvm`
  and `blwm` features for the script and the `lang` of the text, in lookup list order, as HarfBuzz takes them. A
  lookup flag now counts: a mark that `MarkAttachmentType`, `UseMarkFilteringSet` or `IgnoreMarks` leaves out is
  not placed by the lookup, and a mark-to-mark lookup stacks on the nearest mark it does not pass over.
  `OpenTypeMarks.plan` and `OpenTypeLanguage` are new, and `KiteShaper.shape` takes a language.
- Two reading themes whose colour functions share a hash code no longer share their recoloured line-art bitmaps
  (#844). A theme keys its images by the colours its function gives a set of greys and hues, not by the hash code
  of the function.
- A document can have its own warning listener, with the page each salvage warning came from (#899).
  `PdfDocument.warnings` and `EpubDocument.warnings` take a `KiteWarningListener`, which gets a `KiteWarning`
  with the message, the document, the page index and a coarse kind; `PdfDocument.open(bytes, password, warnings)`
  also reports the warnings of the open. Drawing a page and reading its text report there through a
  `KiteWarningScope` of the thread, and a document without a listener reports to `KiteWarnings.sink`, as before.
- A CBR or CB7 comic says what it is (#952): `CbzDocument.open` and `KiteDoc.open` throw "RAR archives are not
  supported" or "7z archives are not supported" for the RAR 4, RAR 5 and 7z signatures, in place of a ZIP without
  images or an unknown format. `CbzDocument.archiveKindOf` tells them.
- `KiteDoc.openUrl` and `openUrlOrNull` parse the download on `Dispatchers.Default`, so a call from the main
  thread no longer parses there (#827). A damaged PDF repaired for seconds on the UI thread before.
- An EPUB resource that `META-INF/encryption.xml` lists under an algorithm other than a font obfuscation now
  reads as a file the book does not hold, instead of laying out its ciphertext. When a content document of the
  spine is encrypted this way, `EpubDocument.open` throws an `EpubFormatException` that says the book is
  encrypted (#875).
- A book's `Event` keeps its state behind the read-only getters of `Event.prototype`, with `isTrusted` as its one
  own property, so a script can no longer forge `target` or `defaultPrevented`. `dispatchEvent` of an event that
  is already being dispatched throws an `InvalidStateError`, and a window's load event names the document as its
  target (#876).
- `SkiaCanvas` closes the native paints, path effects, fonts, text blobs, shaders and colour filters of each draw
  when the draw returns, and the images its bitmap cache drops, instead of leaving them to Skiko's cleaner.
  `KiteBitmapCache` takes an `onDrop` callback for the bitmaps it lets go of, and `holds` tells whether it kept
  one (#881).
- `CoreGraphicsCanvas` keeps the `CGImage` of a cached image, so an image drawn many times copies its pixels and
  builds its `CGImage` once, and the cache releases it when it drops it. The canvas also keeps one `CTFont` per
  host face for a page, instead of creating one for every run of host text (#886).
- `Canvas2dCanvas` gives back the pixels of each layer canvas once it has composited, and of each image canvas
  its cache drops. A null 2D context, which WebKit returns past its canvas memory limit, no longer throws out of
  the draw: a group or soft mask paints without its layer, and an image draws its placeholder (#889).
- On the desktop and Apple Compose viewers, the outline that host text strokes and clips by now comes from the
  face its fill draws in, so a fill-and-stroke run or SVG text with a stroke lines up with its fill (#891).
- The bytecode cache that the script engines of a process share no longer keeps a script larger than its whole 64
  MiB budget, which stayed in memory after its document closed and evicted every other entry (#896).
- On Apple platforms a soft mask in force at the `Do` of a transparency group applies once, to what the group
  composites, instead of to each of its paints, so two overlapping opaque shapes under a half mask show half
  their colour where they overlap too (#897).
- An XPS image brush whose `ImageSource` is `{ColorConvertedBitmap image profile}` reads its RGB samples through
  the ICC profile it names, instead of drawing them as sRGB. `KiteImageData.withIccProfile` gives an image the
  profile a container names for it (#895).
- At deep zoom on a large view with `quality` above 1, the tiles cover the whole view: the cap on tiles per page
  is 128, and a cap that still cuts leaves out the tiles farthest from the middle instead of the bottom rows
  (#898).
- `KiteCanvas.drawGlyphs` now says that a glyph of a host-font run draws at the pen and its `xOffset` and
  `yOffset` are not read, and `CoreGraphicsCanvas` and `KiteRasterCanvas` stop applying them there, as the other
  canvases already did (#904).
- The tests open encrypted PDFs that qpdf wrote: RC4-128, AES-128 and AES-256, each with a classic cross-
  reference and with object streams, unencrypted metadata, owner-only passwords, and `/StmF /Identity` files for
  R4 and R6. `tools/encrypted_fixtures.py` makes them (#908).
- `PdfScriptRunner.close()` and `EpubScriptRunner.close()` wait at most a second for a running script to let the
  engine close, so a host closing a runner on its main thread no longer freezes when a script sits in one long
  built-in call that the budget cannot interrupt. The engine closes when that call returns (#996).
- `PdfScriptRunner.close()` and `EpubScriptRunner.close()` return at once while one of their calls is running, so
  closing a runner on the UI thread while a script's alert or prompt waits for that thread no longer deadlocks.
  The engine closes when the call ends (#862).
- Closing a script runner from one of its own callbacks, such as `onRequest` for `this.closeDoc()`, no longer
  throws or leaks the engine: the engine closes when the call ends. A call that races `close()` fails with the
  runner's closed error and opens no engine, and `close()` is safe from two threads at once (#858, #860).
- The `suspend` event methods of `PdfScriptRunner` and `EpubScriptRunner` suspend their caller instead of
  blocking its thread, and they are cancellable: cancelling the caller stops the script at its next check, and
  nothing it would have written after lands (#865).
- On the web, a blocking method of `PdfScriptRunner` such as `run` or `setFieldValue`, called while a script is
  paused, throws an `IllegalStateException` that says so, instead of recording a failure and storing a value past
  the field's scripts (#879).
- A large document script that runs many times in one engine runs from one compiled copy, instead of loading a
  new one each run until some 6,000 runs filled the engine's memory limit (#837).
- `PdfScriptPolicy` and `EpubScriptPolicy` have a `memoryLimitBytes`, 64 MiB by default and 512 MiB under
  `PdfScriptPolicy.LONG_RUNNING`, and `KiteJsScriptEngine` takes the limit too. A book's live chapters thus hold
  a few hundred MiB of engine memory at most, not gigabytes (#958).
- A book's script can read and rewrite a tree it nested tens of thousands of levels deep: the DOM's own walks
  behind `textContent`, `innerHTML`, `XMLSerializer` and node moves use a stack of their own. A chapter tree that
  fails to lay out leaves the tree before it in place and is recorded in `failures` (#955).
- `KiteDocument` is `AutoCloseable`. `EpubDocument.close()` drops its chapters and, once the last document over
  the book has closed, cancels the remote fetches the book started; `PdfDocument.close()` drops its caches. The
  default `close` does nothing (#887).
- An EPUB table lays each cell's content out once instead of twice, so a paragraph inside six nested tables is
  laid out once, not 64 times (#859).
- The EPUB cascade indexes the style rules by the id, class or tag of their subject, so an element is tested only
  against the rules that can match it, and a book with thousands of rules no longer lays each chapter out seconds
  slower (#856).
- A run in an embedded font whose glyphs have no outlines now draws nothing on every canvas. The AWT, Android,
  CoreGraphics and Canvas2D canvases drew it in a host font, which hid fonts KitePDF could not read from the
  differential sweep (#853).
- Host-font text keeps the shear and the reflection of its text matrix on the AWT, Skia, Android and Canvas2D
  canvases, as on Compose: a slanted Verdana run slants, and a mirrored one mirrors (#848).
- `CoreGraphicsCanvas` and `Canvas2dCanvas` give host glyph outlines, so stroked and clipping text in a font
  without a program draws its letters instead of filled shapes or a box per glyph. CoreGraphics takes them from
  CoreText, and Canvas2D from the bundled standard faces for a Latin character (#857).
- `KiteRasterCanvas` sizes each clip mask, transparency group layer, soft mask layer and raster step by the
  device box it covers, cut to the clip, instead of the whole canvas: a 16 x 16 clip on a 2,048 x 2,048 canvas no
  longer allocates 16 MB (#842).
- A JPEG or JPEG 2000 file that is an image of its own, a comic page, an EPUB or SVG image or an XPS brush, stays
  encoded and decodes at the size it draws, as a PDF's does, so a large comic page drawn as a thumbnail no longer
  allocates hundreds of MB on every draw (#839).
- An image that is a file of its own, in an EPUB, a comic, an SVG or an XPS brush, draws in the colour it
  declares: its ICC profile, or a PNG's `sRGB`, `gAMA`, `cHRM` and `cICP` chunks, converted to sRGB as a browser
  draws it. `KiteImageData.fromEncodedImage` takes `convertColor`, which an XPS brush that names its own profile
  turns off (#833).
- `KiteRasterCanvas` honours the isolation and knockout of a transparency group, so a Multiply inside a non-
  isolated group blends with the page and a knockout group's later paints replace its earlier ones (#759). A
  soft-masked paint there keeps its blend mode (#764).
- An XPS path whose stroke is a gradient, image or visual brush draws its stroke: the brush fills the stroke's
  outline, with its caps, joins and dashes, where nothing drew before (#746).
- A tiling pattern fill replays only the cells that can touch it, and loads the cell's resources and operators
  once a render, so a page of many small pattern-filled boxes renders far faster (#774).
- An image above the 40 megapixel raster limit still draws when it is drawn at more than half its size: it
  averages down by one more power of two until it fits, where it drew as the grey placeholder box, so a large
  scan no longer turns grey when the reader zooms in (#748).
- A triangle or patch mesh painted with `sh` rasterizes over the page, not its whole box, and up to 8 megapixels
  at device resolution, so a mesh that runs past the page or covers a page at print resolution no longer comes
  out soft (#795).
- The stream objects a PDF document has resolved stay within 32 MB, the first resolved leaving first, and
  `PdfDocument.dropObjectCache()` frees them under memory pressure; each held a copy of its bytes for the life of
  the document (#820).
- A PDF document keeps the parsed content and text of the 32 pages it used last, not of every page it has ever
  drawn, and the new `PdfDocument.dropPageCaches()` frees them (#819).
- The document font cache counts what a font holds: a CFF font no longer keeps its program twice, and
  `PdfFont.retainedBytes` counts the glyph names, the CID-to-glyph map, the widths and the CMaps, so the cache
  keeps to its budget (#711).
- The `KiteRawApi` opt-in now covers all of the raw object model: `IndirectResolver.resolve`,
  `PdfDocument.catalog`, `PdfPage.reference`, `resources` and `annotationReferences`, and
  `PdfEditor.addFlateStream`. A call through the resolver interface or a helper that takes the document as a
  resolver warns too (#712).
- The platform page says how an Apple app uses KitePDF: a Kotlin Multiplatform app adds the klibs, and a Swift-
  only app links an XCFramework with `scripts/apple_frameworks.py` (#729).
- A new `KiteDocViewState` for the same document runs its own page scripts, chapter scripts and `:target`, where
  the script effects used to follow the first state shown (#714).
- A media element that could not play because `allowRemote` was false, or because `newPlayer` gave no player,
  tries again when the host changes either: the play button comes back, and an autoplay element starts (#716).
- An open media player follows the `session` and `place` that `EpubMediaPlayer` is composed with now: a new
  session takes the player over without closing it, and the player keeps its position under the new place (#717).
- In a Paged or Spread layout, a media element pauses when the reader turns its page away, and an autoplay
  element waits until its page is on screen. The new `KitePageOverlayScope.isOnScreen` tells an overlay whether
  its page is in the viewport, and `EpubMediaPlayer` takes it as `onScreen` (#709).
- `KiteThumbnailStrip` lets the previous document go when it gets a new `KiteDocViewState`: a new state gives it
  a new bitmap cache and rasterizer, where the old cache held the old pages and, through them, the old document
  (#684).
- `KiteMediaOverlay` no longer lays out a chapter that the layout budget dropped on the UI thread: it waits until
  the page has its content back, then shows the page's media (#681).
- On the web, going to a bookmark, a table of contents entry or a link with a fragment, and opening at a saved
  position, lay the target chapter out in slices with frames between them, as the chapter loader does, instead of
  in one task on the UI thread (#682).
- The accessibility nodes of a page follow its content: after a book's script changes the chapter on screen, a
  `:target` restyle or a layer change, the nodes of the old layout go, and the page's new text and links take
  their place (#673).
- A form that changes often no longer rebuilds every accessibility node of the pages on screen: their text and
  links are built once per content, and their field nodes at most four times a second, from one pass over the
  widgets. The new `PdfPage.visibleWidgets(formState)` lists the widgets that show (#666).
- `KiteViewerStrings` and `KiteChoiceStrings` compare by value, so a set built inline under
  `LocalKiteViewerStrings`, as the KDoc shows, no longer recomposes the whole viewer each time the composable
  around it recomposes (#675).
- A Vectorized page whose content does not come back, because its layout throws or the budget drops it at once,
  no longer loads it again on every frame: a failed load is not tried again for that page, and a dropped one
  again only when its slot comes on screen or leaves it (#679).
- `KiteThumbnailStrip` draws its thumbnails again when the font environment changes, as the page in the viewer
  does (#664).
- A read-only form field is a disabled node with no click action for a screen reader, as a read-only choice field
  already was, and it follows a script that makes it read-only or writable again (#671).
- A tap on a `KiteOutlinePanel` entry scrolls to its target even when `onNavigate` closes the panel, as the docs
  show: the scroll runs in the viewer's scope, not the panel's (#663).
- An animated navigation or zoom call from a main-thread coroutine that no composition started, such as
  `viewModelScope`, `lifecycleScope`, a Swing scope or `MainScope()`, moves the view instead of throwing for want
  of a frame clock, and `animateZoomTo` with no view applies its target (#659).
- In `Paged`, `Spread` and `SinglePage` layouts, a page that comes back is a hit in the page-bitmap cache instead
  of a new render: every slot of a layout shares one rasterizer, as the `Continuous` strip already did (#660).
- The deep-zoom tiles of a page follow the form layer and the font environment: turning a `scripts` handler on or
  off, or a new `LocalFontFamilyResolver`, drops the tiles drawn under the old ones instead of leaving their
  pixels over the page (#662).
- With `Rasterized(quality > 1)` and `preserveHairlines`, the deep-zoom tiles draw a zero-width stroke one screen
  pixel wide, where they drew it a quality's share of one (#665).
- With `userScrollEnabled = false`, no gesture turns the page: a drag past the edge of a page that overflows no
  longer turns it in `Paged` and `Spread`, while the wheel goes on panning such a page as the finger does (#650).
- With `KiteZoomSpec.panEnabled` false, a page that overflows a pager no longer locks its swipe, so touch can
  still turn it, and the wheel's pan follows the same flag. `KiteZoomSpec.Disabled` now keeps the pan on, so a
  `scrolled-doc` chapter fit to the width can still be read down at zoom 1 (#648).
- Two views of one book keep the chapters of both: the new `KiteDocument.keepChapters(owner, chapters)` keeps a
  set for each viewer, an EPUB keeps them all, and a view that leaves lets go of its own only (#658).
- `onPageRendered` reports a page that a `Continuous` strip draws ahead, once, when it is drawn; such a page was
  never reported, since its slot then finds it in the cache (#654).
- The docs and the KDoc say that a `KiteDocViewState` is shown by one `KiteDocView` at a time, and a second view
  of the same state logs a warning, since the two views overwrite each other's scroll container, zoom range and
  page geometry (#656).
- In a right-to-left app, `reverseLayout` keeps its meaning: a left-to-right book pages to the right and a right-
  to-left book to the left, and a spread reads and turns in that one direction. The pager used to mirror with the
  app, against the order inside a spread (#652).
- Page Down, Page Up, Space and the up and down arrows scroll a page that is taller than the view before they
  turn it, as in a browser: by about one view, or a step for the arrows. A vertical strip scrolls by a view, and
  a `scrolled-doc` chapter reads to its end from the keyboard (#661).
- A page turn while an EPUB still lays out, such as `nextPage()` from an edge tap, is no longer cancelled with
  `MutationInterruptedException` when a chapter lands: a turn that a page-table publication interrupts goes on
  against the new strip, and a newer navigation still wins. Read-aloud keeps track of where its own turn left the
  view, even an interrupted one, so it does not read a clip again (#629).
- The editor creates annotations: `PdfEditor.addAnnotation(page, PdfNewAnnotation...)` adds a highlight,
  underline, strike-out, squiggly, note, free text, ink, square, circle, line or link, each with its own
  appearance stream, and `removeAnnotation` takes one off the page (#638).
- The tag tree of a tagged PDF is public: `PdfDocument.structureTree` gives its root `PdfStructElement`s in
  logical order, each with its type, `/Alt`, `/ActualText`, `/Lang`, bounds and kids, and a marked-content kid
  names its page and MCID (#640).
- `KiteStructuredText.words()` gives the words of a page in reading order, each with its text, char range and
  bounds, and `wordAt(x, y)` the word under a point, by the rules of UAX #29 that need no dictionary. PDF, EPUB
  and XPS pages give them alike (#639).
- A long chapter whose style sheet has a rule such as `h1 ~ p` lays out in linear time: the subsequent-sibling
  combinator reuses the earlier sibling it found, and the first index lookup of a sibling gives every sibling its
  index, where n paragraphs still cost n² / 2 steps (#990).
- A rule such as `tr:nth-child(odd)` or `p:nth-of-type(2n)` lays out in linear time too: the style of a chapter
  counts each parent's children once for the `:nth-` pseudo-classes, where each element counted the siblings
  before it, and 20,000 paragraphs took 33 s in a debug Kotlin/Native build (#990).
- On the AWT, Skia and Canvas2D canvases, a transparency group nested in a knockout group replaces the earlier
  paints of its parent where it draws, as ISO 32000-1, 11.4.6 asks, where it composited over them (#756).
- EPUB layout joins Korean conjoining jamo into the precomposed syllable that the font has, as HarfBuzz's Hangul
  shaper does, and gives the jamo that stay apart the `ljmo`, `vjmo` and `tjmo` features, where each jamo drew as
  a letter of its own (#635).
- EPUB layout connects Arabic letters in a font that has no joining features: each letter takes the presentation
  form its cmap maps, and lam with alef the lam-alef ligature, as HarfBuzz's Arabic fallback does, where every
  letter drew isolated (#636).
- EPUB layout moves Thai tone marks and vowels in a font that has no GSUB for Thai: they take the Private Use
  Area variants that such fonts carry, lower or further left, and a consonant drops its descender before a lower
  vowel, as HarfBuzz does (#637).
- The consumer check takes the KitePDF modules from Maven Local only before a release, so a module that the local
  publish left out fails the check instead of coming from the last release on Maven Central (#676).
- CI gives the font, shaping and signature oracle tests what they read: the fonts of MuPDF's resources at the
  pinned oracle's commit, `hb-shape`, `pdfsig`, `opj_compress` and `woff2_compress`. With
  `KITEPDF_REQUIRE_ORACLES=1`, which CI sets, a missing font or tool fails such a test instead of skipping it
  (#688).
- A page whose decoded content is longer than 1 MiB is drawn as it is parsed, one operation at a time, and never
  becomes a list of operations, which took about 16 bytes for each byte of content, could not fit the operation
  cache and was built again at every render. Five million `0 0 m` operators, a 44 KB file, rendered with a live
  heap of about 800 MB and now about 170 MB, in a fifth of the time. A move right after a move replaces it in the
  current path, since a lone move paints nothing (#978).
- `KiteCanvas.clipDeviceBounds` tells the box that a paint can reach: the surface or layer cut to the clips.
  `KiteRasterCanvas`, the Skia canvas and the Compose canvas of a rasterizer answer it, and a mesh shading
  rasterizes only that box. A tile of a page zoomed 40 times rasterized the whole page at a third of a pixel to a
  pixel, with an edge 5.5 pixels wide, and now rasterizes the tile at full resolution (#795).
- The Skia canvas draws a glyph of an embedded font from a coverage mask that it fills once for each outline,
  size and subpixel position, as AWT does, and places glyphs on the same subpixel grid as AWT and MuPDF. Three
  thousand glyphs drew in 20 ms on every draw, and now in 8 to 10 ms once their masks are filled (#911).
- On the Compose canvas of the page rasterizer, a group nested in a knockout group takes the earlier paints of
  its parent away where it draws, as on AWT, Skia and Canvas2D. A half-transparent nested blue group over a red
  square showed purple, and now shows the half-transparent blue of a plain fill (#756).
- The Skia canvas sizes the layer of a transparency group and of a soft-masked paint to its box, not to the whole
  clip. 500 small transparency groups on a Letter page rendered at 300 dpi in 7.6 s and now in 0.45 s, and 500
  small masked paints, which took over a minute, in 0.3 s (#824).
- The Compose canvas counts the buffers of a raster step, about 36 bytes a pixel, against a quarter of the heap,
  or 256 MB on Apple platforms and 128 MB in a browser. A non-isolated group whose paints blend, which needed 227
  MB to rasterize at 2160 by 3056 and failed in a 192 MB heap, paints as a layer past that budget (#789).
- In EPUB layout a percentage width, min-width, max-width, margin, padding or text-indent is a share of its
  containing block, not of the page. Two nested `width: 50%` boxes on a 300 point page were both 150 points wide
  and are now 150 and 75, and a `width: 100%` table in a blockquote fills the blockquote instead of running past
  the page (#838).
- EPUB margins collapse as CSS 2.1, 8.3.1 has them: a block with its first and its last child, through an empty
  block, and with a negative margin to the largest positive one plus the most negative one. The first paragraph
  of a chapter starts at 12 points instead of 24, and seven corpus books lose one or two pages (#836).
- On Canvas2D a soft-masked paint keeps its blend mode: its layer starts as the pixels under it, and the mask
  mixes it into the page. A red Multiply paint on blue under an opaque mask is black, as on AWT and MuPDF, and no
  longer red (#764).
- On Skia a soft-masked paint outside a layer keeps its blend mode: it paints over a copy of the backdrop, and
  the mask mixes it into the page. A red Multiply paint on blue under an opaque mask is black, and no longer red
  (#764).
- On the Compose canvas of the page rasterizer a soft-masked paint outside a layer keeps its blend mode, as on
  Skia and Canvas2D (#764).
- AWT reads only the box that a paint under a soft mask can have touched, not its whole content layer, to find
  what to mask. 1,600 small squares under one luminosity mask rendered in 187 ms and now in 42 ms, with the same
  pixels (#912).
- PdfEditor.saveLinearized() writes a linearized file (ISO 32000-1, Annex F), with the first page section, its
  own cross-reference table and the page offset, shared object and outline hint tables, that qpdf --check-
  linearization passes (#907).
- The EPUB layout applies GPOS single adjustment, contextual and chained contextual positioning and cursive
  attachment (lookup types 1, 3, 7 and 8), so an Urdu Nastaliq word rises on its slope where HarfBuzz puts it. A
  mark that nothing attaches no longer becomes the base of the marks after it, and a mark on a ligature goes on
  the component it was typed after (#877).
- The hyphenation patterns and Hyphenator moved from kitepdf-core to kitepdf-epub, the only artifact that reads
  them, so an app that depends only on kitepdf-pdf no longer carries 3.1 MB of pattern classes; the kitepdf-core
  jar shrinks from 3.2 MB to 2.2 MB. Hyphenator keeps its package, so code that imports it and depends on
  kitepdf-epub or kitepdf still compiles (#687).
- A node that a chapter script made or removed, and that no script holds, is now let go, as in a browser: 60,000
  elements made on a timer and dropped kept 24 MB of Java heap, and now keep under 4 MB. A wrapper still lives
  while the document holds its node or while the script holds a wrapper of any node in its tree, so expandos and
  listeners on a detached tree survive until it is attached (#885).
- PdfPage.renderForPrint draws a page as it prints: annotations by their Print and Hidden flags, whatever NoView
  says, and layers in their print states. On the JVM, KitePrintable of kitepdf-native-renderer prints any
  document through java.awt.print, as vectors, fitted to the paper and turned for a wide page, with the PDF's
  /NumCopies, /Duplex and /PrintPageRange as the dialog's defaults (#951).
- In a web page, KiteBrowserPrint of kitepdf-native-renderer prints any document with the browser's print dialog:
  each page drawn as it prints onto a canvas at 150 dots per inch, laid out at its size in points with a page
  break after it (#951).
- The Compose rasterizer draws the opaque text runs of one colour in one bitmap while their box stays dense, not
  a bitmap for each run: a page set word by word with TJ made 701 bitmaps and now makes 3, with the same pixels
  to within a level, and rasterizes as fast as the same page set line by line (#790).
- AWT renders a soft mask once for all the paints under it: the second paint with the same mask, matrix, clip and
  box renders the mask over its whole box and keeps its coverage. 1,600 squares under one luminosity mask
  rendered in 42 ms and now in about 15 ms, with no page of the differential sweep moving (#912).
- Skia renders a soft mask once for all the paints under it, as AWT does: the second paint with the same mask
  keeps the mask group, filtered to its mask values, as an image, which the paints after it draw. 49 squares
  under one luminosity mask rendered the group 98 times and now 3 times (#912).
- The Compose canvas renders a soft mask once for all the paints under it, as AWT and Skia do: 49 squares under
  one luminosity mask rendered the mask group 98 times and now 3 times (#912).
- Canvas2D renders a soft mask once for all the paints under it, as AWT, Skia and Compose do: 49 squares under
  one luminosity mask rendered and converted the mask group 49 times and now 2 times (#912).
- An inline-block with inline content is one unit of its line, as CSS 2.1, 9.2.4 asks: no line breaks inside it,
  it takes its width or min-width, its horizontal padding, border and margins take room, and its background and
  border paint as one box behind its text. Its text still reads, searches and selects with the line. A percentage
  width, min-width, padding or margin is of the block that holds the line, not of the page (CSS 2.1, 10.2; #840).
  Its margin box is its height in the line, so vertical padding, border, margins and `height` make the line
  taller, and `vertical-align: baseline`, `super`, `sub`, `top`, `middle` and `bottom` move the box with its text
  (CSS 2.1, 10.8; #840).
- An inline-block that holds a block or a line break is a block formatting context of its own, placed as one cell
  of its line: shrink-to-fit or its width, as tall as its content, its baseline on its last line, its background and
  border painted around its content. Its text reads where it stands in the line. One taller than a page breaks
  between its lines. Before, its blocks were lifted out of the line and it laid out as inline text (#840).
- The differential sweep scores the mean error of the worst 24-pixel tile of each page too, so a page that loses
  or gains a small shape of any colour fails: a pale 40-pixel square that vanished from a Letter page moved the
  page scores by less than their margins and scores 0.15 in its tile (#775).
- `CbzDocument.open` and `XpsDocument.open`, and their `openOrNull`, take a `KiteByteSource` too, so a comic or
  an XPS package larger than the heap opens: the archive reader fetches the directory, each page image or part
  when it is drawn, and nothing else (#906).
- `KiteDoc.open` and `openOrNull` take a `KiteByteSource`: a PDF, an EPUB, a CBZ or an XPS package opens from it
  on demand, and SVG, FB2, MOBI and HTML are read whole up to `maxWholeBytes` (#906).
- `KiteDoc.openUrlRanged` in `kitepdf-net` opens a remote document by HTTP range requests, fetching only the
  parts a page or a chapter reads; a server that ignores ranges gets a whole download. Not on JS and Wasm (#906).
- `KiteFileSource` in `kitepdf-core` on the JVM and Android: a file on disk as a `KiteByteSource`, read at an
  offset with positional reads, for the source openers of every format (#906).
- `KitePrintAdapter` in `kitepdf-native-renderer` prints a document on Android through `PrintManager`: each page
  fitted and centred on the picked paper, as it prints (#951).
- A raster step on the Android canvas ends the groups and clips its content left open before it reads the step's
  bitmap, as on Skia. A group still open there drew nothing, because its layer had not composited yet. The canvas's
  soft masks, groups, image blends and sampling, stroke pen and raster steps now have host tests under
  Robolectric (#893).
- The Android canvas sizes the layer of a transparency group and of a soft-masked paint to its box, not to the
  whole clip, as the Skia canvas does. On a Letter page at 300 dpi under Robolectric, 500 small groups rendered in
  7 s and now in 0.4 s, and 500 small masked paints, which took 44 to 100 s, in 0.3 s (#824).
- On the Android canvas of `AndroidPdfBitmapRenderer`, a paint under a soft mask keeps its blend mode outside
  every layer, as on AWT, Skia, Compose and Canvas2D: an opaque mask over a red Multiply paint on blue gives black,
  where it gave red (#764).
- On the Android canvas, a group nested in a knockout group takes the earlier paints of its parent away where it
  draws, as on AWT, Skia, Compose and Canvas2D. A half-transparent nested blue group over a red square showed
  purple, (127, 0, 127), and now shows the half-transparent blue of a plain fill (#756).
- The Android canvas renders a soft mask once for the paints under it, as AWT, Skia, Compose and Canvas2D do: 49
  squares under one mask render its group 3 times instead of 98, and draw the same pixels. From API 35 the kept
  mask draws as alpha, and 400 such squares rendered under Robolectric in 0.65 s instead of 2.3 s. Below API 35
  it draws through the mask's colour filter, which keeps the pixels exact and saves only the group's render
  (#912).
- The Android canvas turns each embedded glyph outline into a native path once and keeps the 4,096 used last, as
  the Skia and Canvas2D canvases do, where it built a path segment by segment for every glyph on every draw. The
  pixels are the same (#911).

## [0.13.0] - 2026-10-09

### Added

- AVIF, JPEG XL and lossy WebP images decode through ImageKodec 0.3.0 on every
  platform. EPUB pages draw these images with their alpha, and CBZ pages also
  draw lossy WebP. The last three required W3C EPUB image tests pass (#513).

- `KiteDocLayout.Continuous` takes a `fit`. `KitePageFit.PAGE` shrinks each page of the strip
  until the whole page shows, centred across the strip. `KitePageFit.WIDTH`, the default, keeps
  the pages across the full width (#437).
- A continuous strip draws the pages next to the pages on screen into the bitmap cache once it
  rests, so a scroll to them shows their bitmap at once. `KiteDocLayout.Continuous.prefetchPages`
  sets how many on each side, 1 by default. Compose draws ahead on Android only, so the strip now
  does it on every platform. The slots of a strip share one rasterizer, so a slot also finds a
  page that another slot drew before it left the screen. The constructor and `copy` of
  `KiteDocLayout.Continuous` take `fit` and `prefetchPages` with defaults, so source compiles
  unchanged, while a binary built against 0.12.0 that constructs or copies one needs a rebuild
  (#437).
- Overprint mode 1 applies to a path fill or stroke in DeviceCMYK, or in the CMYK space of the
  output intent. An ink that the paint sets to zero keeps the ink under it, so cyan over yellow
  prints green, as mutool and a press print it. `ExtGState` and `GraphicsState` carry
  `overprintStroke`, `overprintFill` and `overprintMode`. Their constructors and `copy` take the
  three with defaults, so source compiles unchanged, while a binary built against 0.12.0 that
  constructs or copies one needs a rebuild (#201).
- Overprint also applies to filled and stroked text in DeviceCMYK or the CMYK output intent.
  Separation and DeviceN fills, strokes, text and images preserve the process inks they do not
  name in either overprint mode. Ink reconstruction on an RGB canvas remains approximate (#625).
- The public corpus adds 32 scientific PDFs and 31 complete EPUB publications, with licence
  evidence and checksums (#624). A Japanese novel embeds vertical font substitutions in EPUB
  and a seven-page PDF chapter (#620). An original arithmetic-coded JBIG2 halftone chart records
  the current rendering baseline and has a reproducible encoder recipe (#621).
- `ReaderTheme.withImages(ReaderImages.LineArt)` makes a reading theme recolour line art, as it
  does text: a grey symbol or equation drawn as an image, on white or on transparent paper. A
  black symbol on dark paper then keeps the contrast of black text. Photos and coloured artwork
  keep their colours, and a theme still leaves every image alone unless asked (#458).
- A video shows its subtitle and caption tracks. The track that the element marks `default`
  shows over the picture at once, and a menu on the transport bar picks another track or none.
  `EpubMedia.tracks` lists the `<track>` elements of a media element, with their kind, language
  and label. `KiteMediaLabels` gains `subtitles` and `subtitlesOff` (#483).
- The media elements of a book share a `KiteMediaSession`. An element keeps its place while its
  book is open, and shows that place, paused, when the page comes back. Starting one
  element pauses any other that plays. When the app leaves the screen on Android or iOS, a video
  pauses, and an audio element follows `KiteMediaSession.audioInBackground`. `KiteMediaOverlay`
  and `EpubMediaPlayer` take a `session`, and `EpubMediaPlayer` a `place` to keep (#481).
- The transport bar of a media element seeks: a tap on its line goes there, and a drag scrubs.
  A screen reader moves the line as a slider, five seconds a step. The bar shows the elapsed and
  the total time (#479).
- The transport bar of a media element has a mute button and a speed menu from 0.5× to 2×, which
  keeps the pitch. `KiteMediaLabels` sets the words that the controls say to a screen reader, so
  an app can translate them. `KiteMediaOverlay` and `EpubMediaPlayer` take them as `labels` (#484).
- `KiteReadAloud` speaks a media overlay clip that has no audio through the new `speak` parameter,
  which hands the app's speech engine the clip and its text with the book's pronunciation hints.
  A book that only speaks needs no player. `EpubDocument.readingOrderOf(href)` gives the text of
  any element in reading order. Two more W3C EPUB tests pass (#525).
- `EpubDocument.markNarration(href, playing)` gives an element the book's
  `media:active-class` and its chapter's root the `media:playback-active-class`, as EPUB Reading
  Systems 3.3, 9.2.3 asks. A chapter whose rules use one of the classes is laid out again (#525).

- A roll book, `rendition:layout roll` of EPUB 3.4, reads as one strip: each chapter is one page at
  the size its viewport sets, and the strip shows the pages across the full width with no gap
  between them. `EpubRendition.isRoll` is true for such a book, and also for a pre-paginated book
  whose flow is `scrolled-continuous`, as EPUB Reading Systems 3.4 asks. A roll ignores the layout
  overrides of its spine. `KiteDocLayout.forDocument` picks the strip. Four more W3C EPUB tests
  pass (#506).
- An image that the spine lists, a PNG, JPEG or GIF, shows as a page of its own at its pixel
  size. Its fallback document gives the image its alternative text. Before, the page showed the
  fallback document's text (#614).
- A book whose `rendition:flow` is `scrolled-continuous` or `scrolled-doc` now scrolls: each
  reflowable chapter is one page as tall as its content (EPUB 3.3). `EpubSettings.scrolled` turns
  this on or off for every book. `KiteDocLayout.forDocument` picks the layout the book asks for, and
  the new `KiteDocLayout.Paged.fit` option `KitePageFit.WIDTH` shows a chapter that fills the width
  and scrolls down. `KiteDocument.topOf` gives the height of a bookmark's place on its page, so a
  link to an element far down a tall page shows that element. Four more W3C EPUB tests pass (#505).
- The wheel moves a page that overflows the view, a zoomed page or a page fit to the width. Once the
  page is at its edge, the next wheel gesture turns it (#505).
- `EpubDocument.markupErrors(chapter)` lists where a chapter breaks the rules of XML: a tag that
  never closes, an invalid name, a value without quotes, an undeclared entity or prefix, and
  more. `KiteXml.wellFormednessErrors` in `kitepdf-core` does the check for any XML text, and
  gives each error as a `KiteXmlError` with a line and a column. `KiteDocView` shows the first
  error across the top of the chapter's first page, unless `showMarkupErrors` is false. The
  chapter still lays out what it can. Two more W3C EPUB tests pass. Before this change, such a
  chapter showed no sign of the error (#517).

- `KiteDocView` opens a web or mail address that `onLinkTap` does not take. It asks the reader
  in a small prompt first, then opens the address through Compose's `LocalUriHandler`. The new
  `externalLinks` parameter takes a `KiteExternalLinks`, which sets the schemes the viewer opens
  (`http`, `https` and `mailto` by default) and whether it asks first. Null opens nothing.
  `KiteViewerStrings` has three new strings for the prompt. Two more W3C EPUB tests pass. Before
  this change, such a link did nothing (#519).

- A frame's `contentWindow`, and a frame's `parent` and `top`, are windows of another origin:
  `postMessage` carries a structured clone between the two windows, and a `MessagePort` can
  move to another window and stay entangled. Any other member throws a `SecurityError`. A frame
  element gets its `load` event, and a frame that a script adds loads and runs its scripts.
  Before this change, `contentWindow` was null, a frame's `parent` was itself, and a frame that
  a script added ran no script (#613).

- An `<object>` whose `data` is an HTML or XHTML document of the book shows that document in
  place of its fallback, and the document's scripts run, as a frame's do. The fallback shows when
  the book does not hold the document. Before this change, the object always showed its
  fallback (#612).

- An `<iframe>` in a chapter shows the document of the book that it names, laid out at the
  frame's size, and the document's scripts run in a window of their own. That window has the
  book's origin and `navigator.epubReadingSystem`, and it cannot change the chapter or the
  frame's size. A tap on a frame goes to its document, and a chapter whose
  frames run scripts counts as scripted. Five more W3C EPUB tests pass. Before this change, a
  frame's box stayed empty and its scripts never ran (#528).

- An `<img>` in a book's scripts loads its picture as in a browser: `load` and `error` fire, and
  `complete`, `naturalWidth`, `naturalHeight` and `decode()` follow the load. A canvas draws an
  image once it has loaded, and throws for a broken one. Before this change, every image was
  complete at once, `load` never fired, and the natural size read the `width` and `height`
  attributes (#611).

- A book's scripts can read and write the pixels of a `<canvas>`: `ImageData`,
  `createImageData`, `getImageData`, `putImageData`, `toDataURL` and `toBlob` work, in sRGB or
  Display P3 and in 8-bit or float16 pixels. The pixels are the same on every target and round as
  Chromium rounds them. `EpubScriptRunner` and `EpubScriptSession` take `fontOutlines`, which the
  pixels of text need. Before this change, these methods were missing (#610).

- `KiteRasterCanvas` is a `KiteCanvas` in plain Kotlin that draws into memory, the same on
  every target. `KiteRaster` gains `encodePng`, `encodeJpeg` and `toImageData`.
  `SvgImage.fromElement` takes the images that an `<image>` names by its `href`.

- A book's scripts can draw on a `<canvas>`. `getContext('2d')` answers a
  `CanvasRenderingContext2D`, with `Path2D`, gradients, patterns, text, shadows, filters, every
  composite operation and every blend mode. The drawing shows on the page where the canvas sits,
  and a later drawing paints the page again. Before this change, `getContext` answered `null`
  (#501).

- SVG images take `mix-blend-mode` and `isolation`, and paint the stroke of text and a
  gradient or pattern fill of text through the outlines of the host font. Before this change,
  such text painted filled in black, and text with `fill="none"` painted black too.

- A gradient in an SVG image takes the `fr` radius of SVG 2, so its focal circle can have a size.

- A book's scripts have `DOMPoint`, `DOMPointReadOnly`, `DOMQuad`, `DOMMatrix`,
  `DOMMatrixReadOnly` and `WebKitCSSMatrix`. A `DOMMatrix` reads a CSS transform list, with 3D
  functions and `calc()`. `getComputedStyle` answers `transform` as a `matrix()` (#609).

- A book's scripts can move a `ReadableStream`, a `WritableStream` or a `TransformStream`
  through `postMessage` and `structuredClone` by naming it in the `transfer` list. The new
  stream reads from or writes to the original, which stays locked (#608).

- A book's scripts have the Streams Standard: `ReadableStream` with default and byte readers,
  `tee`, `pipeTo`, `pipeThrough`, async iteration and `ReadableStream.from`, `WritableStream`,
  `TransformStream`, `CountQueuingStrategy`, `ByteLengthQueuingStrategy`, `TextEncoderStream`
  and `TextDecoderStream`. `Blob.stream()` and `Blob.textStream()` work, so every File API test
  of web-platform-tests passes (#536).

- A book's scripts have `AbortController` and `AbortSignal`, with `AbortSignal.abort`, `timeout`
  and `any`. `addEventListener` takes a `signal`, and an abort removes the listener (#607).

- A book's scripts have `structuredClone`, `window.postMessage`, `MessageChannel`, `MessagePort`
  and `MessageEvent`. A clone keeps what HTML keeps, and a `transfer` list detaches buffers and
  moves ports. `postMessage` delivers to the chapter's own window in a task, when the target
  origin is `*`, `/` or the book's. A port holds its messages until it starts. Before this
  change, `postMessage` dropped every message (#534).

- `EpubScriptRunner` and `EpubScriptSession` take an `instanceKey`, a value the app keeps for its
  reader, which goes into the book's origin. Each reader's copy of a book gets an origin of its
  own, as EPUB 3.3 asks. Without a key each runner makes a random one, so a book no longer has
  one origin for every reader (#521).

- A book's scripts have `FormData`, `FormDataEvent` and `SubmitEvent`. `new FormData(form,
  submitter)` takes the entries of the form as HTML builds them, and fires `formdata` at the
  form. A click on a submit button and `requestSubmit` fire `submit` with its submitter and then
  `formdata`, as `submit()` fires `formdata` alone. A control in a disabled fieldset no longer
  activates (#531).

- `EpubDocument.setFragment` and `fragmentOf` hold the fragment the reader reached in each
  chapter. The element that the fragment names matches `:target` in the layout, so a book can
  style the note a link lands on. Only a chapter whose style sheets use `:target` is laid out
  again. `KiteDocView` calls `setFragment` for each link, table of contents entry and bookmark
  the reader follows (#550).

- A book's scripts have `DOMParser` and `XMLSerializer`. `parseFromString` makes an HTML document
  for `text/html` and an XML document for the four XML types, with a `parsererror` document for XML
  that is not well-formed, and the XML parser stops at the first well-formedness error as a
  browser's does. A parsed document keeps its document type, processing instructions and CDATA
  sections as `DocumentType`, `ProcessingInstruction` and `CDATASection` nodes. `serializeToString`
  writes a node as XML with the namespace declarations it needs. `KiteXml.htmlEntity` looks up one
  of HTML's named character references (#543).

- EPUB chapters set tate-chu-yoko: `text-combine-upright: all`, EPUB's
  `-epub-text-combine-horizontal: all` and its older `-epub-text-combine: horizontal`, and their
  `-webkit-` names. In vertical text the element's text stands upright and side by side in the
  space of one character, an em down the column, squeezed across the column when it is wider than
  an em, so a date's digits no longer run sideways one by one. Each element makes its own
  composition, a child that inherits the property included, a line never breaks inside one, and it
  takes one emphasis mark as one character would. The page text keeps its characters inside that
  em, and horizontal text is as it was (#508).

- EPUB chapters draw emphasis marks: `text-emphasis-style`, `text-emphasis-color`,
  `text-emphasis-position` and the `text-emphasis` shorthand, under their `-epub-` and `-webkit-`
  names too. Each letter takes its mark at half its size, from the book's font when the font has
  the mark, centred over it and lifted as ruby is, over or under a line and right or left of a
  column, outside the letter's own ruby, and the line makes room for the marks as it does for
  ruby. Spaces, punctuation other than the few symbols CSS names, controls and combining marks
  take none, a filled or open shape alone is a circle across a line and a sesame down a column,
  and a string draws its first character. The marks stay out of the page text (#508).

- EPUB chapters read `text-underline-position` and `-epub-text-underline-position`. `under` sets
  the underline below the descenders instead of just under the baseline where they cross it, and
  in vertical text `left` and `under` draw it clear of the column on the left while `right` draws
  it on the right, where it used to touch every column on the left. The value is the one of the
  element that draws the line, so a descendant's own value does not move it (#508).

- EPUB chapters read `text-orientation` and `-epub-text-orientation`, with EPUB's
  `vertical-right` and `sideways-right` as `mixed` and `sideways`. In vertical text `upright`
  stands every letter up, one an em down the column and set in the middle of it, with no
  ligature or kerning between them, and `sideways` turns the Japanese as well as the Latin text,
  where one fixed rule used to stand CJK characters up and turn everything else. The value
  inherits and leaves horizontal text as it was (#508).

- EPUB chapters read `line-break` and `-epub-line-break`, which used to share one table of the
  marks that may not start a line. `strict`, and `auto` with it as Unicode's default, keep small
  kana, the long vowel mark, iteration marks such as 々, middle dots, fullwidth `!` and `?`, wide
  suffixes such as `％` and the CJK hyphens off the start of a line; `normal` lets the small kana,
  the long vowel mark and the hyphens start one; `loose` lets everything but the closing marks
  start one and a wide prefix such as `￥` end one; and `anywhere` breaks between any two
  characters, inside a Latin word too, keeping only a letter and its marks together. The katakana
  middle dot used to start a line under every value. The value inherits (#508).

- EPUB chapters read `full-width` in `text-transform`, and EPUB's `-epub-fullwidth`, alone or
  beside a case: letters, digits and signs take their full-width forms and half-width katakana
  its ordinary width, so Latin text in a vertical chapter stands upright as the Japanese around it
  does. The table comes from Unicode's width pairs, through `tools/generate_full_width.py`, and a
  value with a word it does not know leaves the declaration out (#508).

- EPUB chapters read `word-break` and `-epub-word-break`. With `break-all` a line may end between
  any two letters of a word, so each line fills to its edge, with no hyphen and never just before
  a comma, a stop or a closing quote. With `keep-all` Chinese, Japanese and Korean letters stay
  together as a word does, so Korean breaks only at its spaces and Japanese after a closing mark
  or before an opening one. The value inherits (#508).

- EPUB chapters read `text-align-last` and `-epub-text-align-last`: the last line of a block,
  and each line that a `<br>` ends, align as it says, and with `auto` as `text-align` does but at
  the start when that justifies. `start` and `end` follow the text's direction, the value
  inherits, and the reader's justify setting puts it back to `auto` (#508).

- `EpubMetadata.titleRightToLeft` and `creatorsRightToLeft` give the base direction of the title
  and of each creator, so a host can show a right-to-left title or name in its own run of text the
  right way round. A value's own `dir` decides when it says `ltr` or `rtl`, else the package's
  does, and with `auto` or no direction at all its first strong character does, as EPUB 3.3 asks.
  Seven more W3C EPUB tests pass (#510).

- `KiteDocViewState.isScrollInProgress` says whether the view is scrolling or turning a page,
  by a gesture or an animation, and reads observe it, so a `snapshotFlow` can wait for the view to
  settle before it counts `currentLocation` as a place the reader went to (#524).

- `SvgImage.hasIntrinsicSize` is false for an SVG whose root gives only a viewBox, which has a
  ratio and no size of its own, so a layout can give it the width of its box (#569).

- `EpubScriptSession.unloadChapters()` closes the engine of every chapter and keeps the session
  open, as a reading system unloads chapters: each starts over from its markup when next used.
  `EpubScriptRunner` calls it to make room for another runner where engines share one thread (#553).

- A book's scripts have `Blob`, `File` and `FileReader` of the File API, and
  `URL.createObjectURL` and `URL.revokeObjectURL`. A `FileReader` reads in tasks of its own, with
  its events in the order the API gives, and `readAsText` takes the charset of the blob's type
  through a MIME type parser of the MIME Sniffing Standard, `WhatwgMimeType`, which the
  standard's web-platform-tests data checks. A `blob:` URL has the book's origin, and an image, a
  style sheet, an `@import` or a font loads from it as from a file of the book: the store sits on
  the book, so another document over it finds the blob too, and what a chapter shows keeps its
  blob after the script revokes the URL, while a chapter whose engine closes revokes the rest.
  339 tests of web-platform-tests in `FileAPI/` pass in a chapter; the rest wait on
  streams (#536) and KiteJS, for `async` functions and `Float16Array`
  (#533).

- A book's scripts have `TextEncoder` and `TextDecoder` of the Encoding Standard, with every
  encoding and label of its table: UTF-8, UTF-16, the 28 single-byte encodings, gb18030, GBK,
  Big5, EUC-JP, ISO-2022-JP, Shift_JIS, EUC-KR, `replacement` and `x-user-defined`, with `fatal`,
  `ignoreBOM`, streaming and `encodeInto` as the standard says, and `atob` and `btoa` of the HTML
  Standard. The decoders are `WhatwgEncoding` in `kitepdf-epub`, over the standard's indexes,
  which `tools/generate_encoding_tables.py` packs. 11,249 tests of web-platform-tests in
  `encoding/` pass in a chapter, and all of `atob`'s; the rest wait on KiteJS, for
  `SharedArrayBuffer`, `Float16Array` and a rest parameter in an arrow function (#532).

- A book's scripts have `URL` and `URLSearchParams` of the WHATWG URL Standard, over a URL
  parser of its own in `kitepdf-epub`: special schemes and their ports, `..` that stops at the
  root, so an address resolved against a chapter stays inside the book, IPv4 and IPv6 hosts, host
  names through UTS #46 and NFC of Unicode 17 with Punycode, and percent-encoding of each part.
  A URL of the book has the book's origin. The web-platform-tests of the standard run against
  it, its URL, setter and host data on the parser and its JavaScript tests in a chapter, and so
  do Unicode's IdnaTestV2 and NormalizationTest. The W3C tests `ocf-url_parse-leaking-relative`
  and `ocf-url_parse-path-absolute` pass (#520).

- `KiteDataUrl` in `kitepdf-core` decodes a `data:` URL as the WHATWG Fetch standard does: its
  media type, and its body percent-decoded, then Base64-decoded when it says so, forgiving white
  space and missing padding. `KiteDataUrl.isDataUrl` and `KiteDataUrl.essenceOf` answer without
  decoding. `SvgImage` uses it for an `<image>` and no longer boxes each byte (#514).

- An implementation report against the W3C EPUB 3 test suite (w3c/epub-tests at 54092b42),
  in the suite's own format (`docs/epub-conformance.json`), and a docs page that lists its 206
  tests by section and level with each result, how it is known and the issue for each gap.
  `EpubConformanceTest` packs every test book and decides 157 of the results through the API;
  CI checks the suite out and fails when a result moves away from the report. The page's
  summary gives the counts as the gaps close (#497).

- `KiteCanvas.rasterStep(region, ctm, step)` runs a `KiteRasterStep` on the device pixels
  of a region: the step reads the backdrop, has content painted into rasters of the box
  through the canvas, works on the pixels in plain Kotlin and draws the result back in a
  blend mode at an alpha, all through a `KiteRasterScope`. A `KiteRaster` holds straight
  ARGB pixels. The method has a default that returns false, so a canvas written before it
  still compiles and its caller draws without the step. Every shipped canvas implements it:
  `AwtCanvas`, `SkiaCanvas`, `ComposeCanvas`, `Canvas2dCanvas`, `AndroidNativeCanvas` and
  `CoreGraphicsCanvas`. Which of them can read the backdrop, and where, is in the rendering
  guide (#209, #308).

- `KiteDocView(epubScripts = EpubScriptRunner(book))` runs a book's scripts in the viewer: a
  scripted chapter's run when the reader first reaches it, a tap on one of its pages goes to the
  scripts first and a link there is followed only when no script prevented it, the timers are
  pumped a frame at a time, a change of `location` goes the way of a tapped link, and a chapter
  that a script changed is drawn again with the pages it has now. The new parameter comes last,
  so a call that names its arguments compiles as before (#41).

- `kitepdf-javascript` runs the scripts of an EPUB's chapters on KiteJS, over the library's own
  parse and layout, with no web engine: `EpubScriptRunner(book)` runs a chapter's scripts when
  it opens, sends a tap to the element under it as `pointerdown`, `mousedown`, `pointerup`,
  `mouseup` and `click`, says whether a script prevented it, pumps the timers and passes on a
  change of `location`. A chapter is a window of its own, with a DOM over its tree, events,
  timers, `console`, an in-memory `localStorage` and `navigator.epubReadingSystem`; nothing
  reaches outside the book. What a script changes is laid out again, with the pages the chapter
  gains or loses, and the changes belong to the book. Each chapter's engine opens on a thread of
  its own, and at most `EpubScriptRunner.LIVE_CHAPTERS` stay open, one on JavaScript and
  WebAssembly: the chapter used least recently closes its engine, and its scripts start over
  from its markup when it opens again (#495, #498). `EpubScriptPolicy` bounds each call. In
  `kitepdf-epub`, `EpubScriptSession` does the same over any `KiteScriptEngine`, with
  `liveChapters` for the bound, and `EpubScriptHandler` is what a viewer needs from it. Each
  book has an origin of its own, shared by its chapters (#500); a script that measures after a
  change gets the layout as the tree stands, as in a browser (#499); an element's `style`
  answers CSS property names only and writes numbers back as a browser does, so jQuery 1.7.1
  runs; and `failures` keeps the last `EpubScriptSession.MAX_FAILURES`. The scripted books of
  the public corpus, six W3C and IDPF samples, run in `ScriptedBookGateTest` (#496). `KiteXmlNode.Element.attrs` and `KiteXmlNode.Text.text` can be set, for
  the tree a script layer changes (#41).

- `EpubDocument.chapterChanges` counts the changes the book's scripts made to its chapters,
  for every document over the book, and `EpubPage.chapterVersion` says how many reached a
  page's chapter. A viewer takes the page counts again when the first moves, since a change
  can add or take pages, and draws a page again when the second does. A chapter that scripts
  run in keeps one page even when it has nothing to show, so that its scripts can fill it
  (#41).

- `EpubDocument.chapterPath(chapter)` names the zip path of a chapter's own document. `EpubLink` has a public
  constructor, for a link that comes from outside the page's markup. In `KiteDocView`, an
  element of the `pageOverlay` hands such a link to `KitePageOverlayScope.followLink(href,
  rect)`, and it goes the way of a tapped link: `onLinkTap` sees it first, then the viewer
  follows a link inside the book (#41).

- SVG draws `filter`: a `<filter>` with any of the seventeen primitives of Filter
  Effects 1, from `feGaussianBlur`, `feOffset`, `feFlood`, `feMerge`, `feBlend`,
  `feComposite`, `feColorMatrix`, `feComponentTransfer` and `feDropShadow` to
  `feMorphology`, `feTile`, `feImage`, `feTurbulence`, `feConvolveMatrix`,
  `feDisplacementMap` and the two lighting primitives with their three lights,
  with named results, subregions, both kinds of units and
  `color-interpolation-filters`; and the filter functions `blur()`,
  `drop-shadow()`, `grayscale()`, `sepia()`, `saturate()`, `hue-rotate()`,
  `invert()`, `opacity()`, `brightness()` and `contrast()`, alone or in a chain. The
  filter runs in plain Kotlin on the pixels of a raster step, so it draws on every
  canvas that implements `rasterStep`; another canvas draws the element unfiltered
  (#209).

- A book's images, fonts and backgrounds that it names by an `https` URL load through
  `EpubSettings.resourceFetcher`, an `EpubResourceFetcher` (EPUB 3.3, 3.6). `kitepdf-net`
  ships one on a Ktor client, `EpubResourceFetcher(client)`, capped at 16 MiB a resource.
  Nothing is fetched without a fetcher, and a plain `http` URL never is. An image with a
  declared size keeps its box and paints once its bytes land, which `EpubPage.remoteVersion`
  and `EpubDocument.remoteArrivals` announce; `KiteDocView` draws the page again then. An
  image without one, and a font, size the layout, so `EpubDocument.fetchRemoteResources`
  fetches them ahead of it. `EpubDocument.awaitLayoutResources` waits for them within a
  time limit, once per URL for the whole book, so a server that hangs delays one chapter
  and not each (#492); `KiteDocView` waits up to two seconds before it lays a chapter out.
  `EpubDocument.hasRemoteResources` reads the manifest's `remote-resources` property.
  `kitepdf-epub`, and with it the `kitepdf` artifact, now depends on
  `kotlinx-coroutines-core`. The `EpubSettings` constructor and `copy` take a
  thirteenth parameter with a default, so source compiles unchanged, while a binary built
  against 0.12.0 that constructs or copies an `EpubSettings` needs a rebuild (#38).

- `KiteDocument.prepareChapter(chapter, checkpoint)` lays a chapter out in steps and calls
  `checkpoint`, a suspend function, between two, so that a caller on a thread that must
  keep drawing frames can suspend there. An `EpubDocument` steps through each block as it
  builds the chapter's boxes and as it lays them out, then through the pages; any other
  document prepares the chapter at once. In a browser the viewer lays a chapter out in
  slices of 8 ms with a frame drawn between two, where a long chapter froze the page for
  its whole layout. A wrapper that overrides `prepareChapter(chapter)` with `by`
  delegation should override this one too (#389).

- `io.github.yuroyami:kitepdf-media`, a new optional artifact: `KiteMediaOverlay()` in
  the viewer's `pageOverlay` plays the `<video>` and `<audio>` elements of an EPUB page
  on their boxes, with KitePlayer, which decodes through FFmpeg. A tap or `autoplay`
  starts an element (autoplay muted, until the first touch of its controls), and
  `controls`, `muted` and `loop` work as in a browser. It plays the book's own files,
  and an `https` URL only with `allowRemote = true`; a source of any other scheme,
  `http` and `file` included, never plays (#491). It publishes Android (`minSdk` 26),
  iOS and the desktop JVM. Without it, nothing changes and no codec ships (#31).
  The bar of a video has a full-screen button, which shows the same player over the
  whole window in a `Dialog`, so the video goes on without a break; the button, a back
  gesture or Escape brings it back to its box. On Android, full screen hides the system
  bars and turns a landscape video to landscape in an activity that handles the turn
  itself, and on iOS 16 and later it asks the window scene for landscape (#482).
- `EpubPage.document`: the book a page belongs to, for the bytes of its media (#31).
- `KiteReadAloud(state, playing)` in `kitepdf-media` reads an EPUB aloud with its media
  overlays and follows the text in `KiteDocView`. It starts at the first clip on the
  reader's page, plays each clip from its `clipBegin` to its `clipEnd` out of the book's
  own audio, and goes on with the next chapter that has an overlay (EPUB Reading Systems
  3.3, 9.1 and 9.2.2). The text being read gets one entry in `KiteDocViewState.highlights`,
  with the id `READ_ALOUD_HIGHLIGHT_ID`, and the viewer turns to its page. The book's
  active class shows as that highlight and is never added to the element. A clip without
  audio, or with audio the player cannot open, is skipped (#36).

- `FontSpec.language` carries the BCP 47 tag of a substitute font's language, and
  `FontSpec.cjkScript`, `FontSpec.hostFaces` and `FontSpec.languageSample` tell a
  custom canvas which host faces draw it. A PDF CIDFont names its language through
  the Adobe character collection of its CIDSystemInfo or its predefined CMap. The
  constructor and `copy` take a fifth parameter with a default, so source compiles
  unchanged, while a binary built against 0.12.0 that constructs a `FontSpec` needs
  a rebuild (#472).
- EPUB hyphenation covers more than 60 languages: every set of the hyph-utf8 project whose
  licence an Apache-2.0 library can carry, 71 in all, with their exception lists. English uses
  the full `hyph-en-us` set instead of a list of about sixty patterns, and `en-GB` and the other
  British-spelling regions get `hyph-en-gb`. The rest of a language tag picks among a language's
  sets, such as `de-1901`, `el-polyton` and `sr-Latn`, and Serbian with no script hyphenates both
  alphabets. Only the sets a book asks for are read, into a trie of flat arrays.
  `tools/generate_hyphenation.py` writes the sets from a hyph-utf8 checkout, each with its
  copyright and licence in its header (#207).

### Fixed

- Raster diagrams reduced between power-of-two sizes use a filter that covers the source
  pixels contributing to each output pixel. PDF soft masks at the image's resolution filter
  separately from its colours when no matte is present. Thin lines and lettering in the two
  JOSS corpus diagrams now agree with MuPDF and PDFium (#626).
- In right-to-left text, a mark such as an Arabic vowel sign was drawn left of its base by the
  width of that base, so it sat over the next letter. Each mark now sits where HarfBuzz puts it
  (#622).
- A book in a language with no bundled hyphenation patterns, such as Czech, was hyphenated with
  the English patterns, so its words broke where English ones would. It is now not hyphenated,
  and soft hyphens still break (#615).
- A word with an `İ` in it had every later hyphenation point one place to the right, because
  lower-casing made that letter two characters (#616).
- A word with a combining mark, such as a vowel sign of Devanagari or a decomposed accent, was
  never hyphenated, and no break now goes before a mark (#617).
- A word with punctuation next to it, such as a comma, a full stop or a quotation mark, was never
  hyphenated, nor was a word with an apostrophe in it, such as `l’université` (#618).
- A number inside right-to-left text draws as a paragraph of the text draws it. A canvas without
  a layout of its own forced the digits right to left with the letters, so the text engine
  shaped them with the letters, and on macOS they drew differently from a paragraph of the same
  text. Such a part now goes to the engine in logical order (#600).
- A script reads an input's `value` sanitized by its type, as HTML says and Chromium does. A
  number that is not valid reads as empty, a range is clamped and rounded to its step, a colour
  reads as `#rrggbb`, and a date, month, week or time that is not valid reads as empty. A
  textarea's `value` has LF line breaks. `:placeholder-shown`, `:in-range`, `:out-of-range` and
  `:invalid` read the same value (#605).

- A colour written with `hsl()`, `hwb()`, `lab()`, `lch()`, `oklab()`, `oklch()` or `color()`
  paints, where KitePDF dropped the declaration. `rgb()` takes the space syntax with `none` and a
  slash before the alpha, and every CSS named colour is read. A colour outside sRGB is clipped to
  it, as in Chromium. A legacy `rgb()` that mixes numbers and percentages, or commas and spaces, is
  no colour, as CSS Color 4 says (#606).

- A chapter's scripts see the fragment the reader reached it at. `location.hash` gives it, the
  element it names matches `:target` once the chapter is parsed, and a move to another fragment
  fires `popstate` and then `hashchange`, as in Chromium. A script that sets `location.hash` or
  clicks a link of its own chapter moves at once. `HashChangeEvent` and `PopStateEvent` are new
  (#550).

- In an XHTML chapter, a script's `innerHTML`, `outerHTML` and `insertAdjacentHTML` read and write
  XML, as in a browser, where they used HTML. Each element they write declares its namespace, an
  empty element closes itself, and markup that is not well-formed throws a `SyntaxError`. An
  attribute value written as XML keeps its tabs and line breaks as character references, in
  `XMLSerializer` too (#548).
- A form control's checkedness, an option's selectedness, a control's value and its indeterminate
  flag are state that the host keeps beside the element, as HTML has them, where setting `checked`
  wrote the `checked` attribute. `outerHTML` and `[checked]` no longer see an attribute the author
  never wrote, an attribute set after a script changed the state no longer changes it, and `reset()`
  restores the state from the attributes. A script's selectors and the page's style sheets match
  `:checked`, `:placeholder-shown`, `:valid`, `:invalid`, `:in-range` and `:indeterminate` on that
  state, and an indeterminate checkbox does not match `:checked`, as in Blink (#552).
- An HTML chapter that leaves out `<html>`, `<head>` or `<body>` gets them, as HTML's parser makes
  them, so its scripts find `document.body` and `document.head`. The elements that belong in a head
  go into it, the rest into the body, a second `<html>` or `<body>` adds its attributes to the first,
  and comments and white space go where HTML puts them. `DOMParser` makes HTML documents the same
  way, and `innerHTML` on an `html` element makes a head and a body. The layout reads the same tree, so such a chapter now has the body's default margin, as in a
  browser (#547).
- A script's insert or replace that would make no valid document throws a `HierarchyRequestError`,
  as the DOM's pre-insert checks say, where it put text, a second root element or a misplaced
  document type into the document. `replaceChild` checks the replace rules, and `append`, `prepend`,
  `before`, `after`, `replaceWith` and `replaceChildren` check all their nodes at once, so a failed
  call inserts none of them (#604).
- A chapter's scripts see its document type, its processing instructions and its CDATA sections as
  `DocumentType`, `ProcessingInstruction` and `CDATASection` nodes, where the document began at its
  root element. White space beside the root element is no longer a text node of the document.
  `compatMode` is `BackCompat` for an HTML chapter or parsed HTML that a document type puts in quirks
  mode, as HTML's parser decides it. `createProcessingInstruction`, `createCDATASection` and
  `DOMImplementation.createDocumentType` make those nodes, `createDocument` takes a document type,
  and `createHTMLDocument` gives its document one (#546).
- In an XHTML chapter, `document.write`, `writeln`, `open` and `close` throw an `InvalidStateError`,
  as a browser's do in an XML document, where they wrote into the chapter. An HTML chapter is written
  as before (#603).
- A Type 1 font whose `/lenIV` is -1 runs its charstrings and subroutines as they are, as
  FreeType does, where every glyph threw while it was decrypted and drew nothing (#597).
- An embedded Type 1 font decrypts each of its subroutines before a glyph calls it, as it already
  decrypted each charstring. A subroutine ran still encrypted, so every letter that called one drew
  noise, and every flex drew its points as moves: 69 of the 132 glyphs of a pdfTeX CMR10 came out
  wrong, among them i, n, l, T, A and R, and all 132 now match fontTools (#596).
- `CoreGraphicsCanvas` draws host-font text through CoreText, so a letter that Times, Helvetica
  or Courier lacks draws from a face of the cascade that has it, and a run whose letters join or
  reorder, such as an Arabic word, draws as one shaped line fitted to the width the document
  gives it, as on the other canvases since #588. The canvas filled one character at a time from
  one of those faces, so every Arabic, Hebrew, Thai or Devanagari letter of a document without
  embedded fonts drew nothing on macOS and iOS, as did a letter outside the BMP and an emoji.
  Latin text keeps a pen per glyph, and a glyph with no outline, such as a colour emoji, draws
  through CoreText (#589).
- In a browser, a page draws again once Compose's text has downloaded the font for characters it
  drew as boxes. No face in a browser covers every script, so Compose fetches a fallback face for
  the code points that none of its faces has, and draws its own text again when the face lands,
  while `KiteDocView` kept the page it had drawn, with a box for each such character, in a PDF
  with a non-embedded Japanese font for example. Each page now keeps one paragraph for each face
  its host-font text asked for, made of the characters it drew in that face, which Compose marks
  stale with the rest when a font lands. The page then draws again in both render modes, as do its
  thumbnail, its form fields and a cached raster that comes back on screen. Other platforms draw
  host-font text without Compose's text and do not change (#595).
- The mouse wheel scrolls a `KiteDocLayout.Continuous` layout while text is selected. A selection
  holds the strip's scrolling for as long as it is on screen, so a finger cannot slide the page
  from under the words, and that hold stopped the wheel too: after a mouse selection on the
  desktop or the web the page did not move until a click cleared it. The hold now applies while
  the last pointer over the view was a finger or a pen, so a mouse keeps the wheel and the
  selection scrolls with its page, while a finger swipe still leaves the page in place (#594).
- In a browser, text in a generic font family draws in the bundled face of its family. Skia
  knows one face there, Roboto, so the text of a serif book drew in Roboto: `KiteDocView`
  stretched or squeezed each word to its Times width, so the words of one line looked like
  different sizes, and `EpubPageRasterizer` set each Roboto letter at its Times advance, with
  uneven gaps and no bold or italic. Where the host has no face of the family, `ComposeCanvas`
  and `SkiaCanvas` now draw the URW face of the standard 14 fonts that the layout measured the
  text with, so each glyph fills its own advance. A run with a character those faces lack keeps
  the host's text, and a host with a face of the family keeps drawing it. `standardFaceGlyphs`
  gives a run those outlines (#593).
- The mouse wheel turns the page of a horizontal `KiteDocLayout.Paged` or `Spread` layout on the
  desktop and the web. Its pager took only the sideways wheel, so a reader with a mouse could
  not page a book without the keyboard. Down goes forward and up goes back, one page or spread
  for each wheel gesture, so a trackpad flick and its slowing tail turn one page. A zoomed page
  keeps the wheel, and `userScrollEnabled` turns it off (#592).
- `AndroidNativeCanvas` keeps an off-centre radial shading where it is below API 31. Android
  draws a gradient between two circles from API 31 on, and below it the canvas drew one around
  the end circle only, so the highlight of a sphere moved to the end circle's centre on API 29
  and 30, in `AndroidPdfBitmapRenderer` as well. It now draws the pixels of the shading there,
  as the Compose canvas has since #413, and both share the solver in `twoCircleParameter`
  (#591).
- `SkiaCanvas` looks up the host face of a font once and keeps it. It asked the host again on
  every run of host text, walking the candidate families with a fontconfig match for each one the
  host lacks, 1.7 ms a run for serif and 5 ms for sans-serif on Linux, so eight pages of an Arabic
  book took 2.3 s, nine tenths of it in that lookup. They now take 80 ms (#590).

- `AwtCanvas`, `AndroidNativeCanvas`, `SkiaCanvas` and `Canvas2dCanvas` draw a run of host-font
  text whose letters join or reorder, such as an Arabic word or a Devanagari syllable, as one
  string that the platform's text engine shapes, fitted to the width the document gives it. Each
  letter used to draw alone at its own pen, so Arabic came out in isolated forms that never
  joined, while the Compose canvas already joined them. Latin, Greek, Cyrillic and CJK text keeps
  a pen per glyph. The cutting into parts is shared in `hostTextParts` of `kitepdf-core`, and the
  Android canvas is now tested under Robolectric's native graphics (#588).

- `SkiaCanvas` draws a character that its host face lacks in a host face that has it, whether
  or not the font names a language. Only a CJK language took a fallback face, so every letter of
  a script the Latin faces lack, such as the Arabic of a book without embedded fonts, drew
  nothing, and such a page showed only its punctuation and digits (#587).

- `PdfEditor.saveIncremental` of a PDF that opened through repair appends a cross-reference
  table that lists every object and names no `/Prev`, and writes out again the objects that
  lived inside an object stream, so the saved file opens without a repair in KitePDF and in
  mutool. It used to throw `PdfFormatException` when the file had no `startxref`, which also
  failed `PdfSigner`, and otherwise named the broken table as `/Prev` (#586).

- A kid of a PDF page tree that is no dictionary, such as a missing object or `null`, is a blank
  page, and a kid dictionary without `/Type /Page` is read as a page, as MuPDF reads both, where
  both used to drop out of the page list and move every later page to the index, label and
  destinations of the page before it. The blank page keeps the kid's reference, so
  `PdfEditor.removePage` can remove it (#585).

- `PdfDocument.open` throws `PdfFormatException`, and `openOrNull` returns null, for a damaged
  file in which no catalog leads to a page tree, as mutool refuses it, where it used to return a
  document whose `pageCount`, `pages`, `outline` and every other catalog read threw on first use.
  When the trailer names a broken catalog and the file holds another, repair takes the other, as
  pdf.js does (#584).

- A PDF page whose `/Contents` is null, as a file that `saveRewritten` wrote from a damaged source
  can have it, or of a type that no content can have is an empty page that still draws its
  annotations, where `renderTo`, `textContent()` and `contentBytes` used to throw (#583).

- A glyph of an embedded TrueType font that reads past the end of the font draws nothing, as a
  broken CFF or Type 1 glyph already did, where it used to fail the whole page with
  `PdfFormatException`, so one damaged glyph cost every other glyph, image and shape on the page
  (#582).

- A PDF reference to an object that the file does not hold reads as null, as ISO 32000-1 has it,
  where it used to fail the whole call. A page whose image, graphics state, font descriptor,
  embedded font program, ToUnicode map or marked content properties named a missing object drew
  nothing and had no text, and a missing outline, attachment tree or form field list failed
  `outline`, `attachments` and `acroForm`. Now the missing entry is skipped and the rest of the
  page draws (#581).

- An `<svg>` written in a sentence of an EPUB chapter flows on its line as an `<img>` does, where
  it used to break the paragraph, ending the line before it and starting a new one after it. An
  `<svg>` is inline unless a style sheet makes it a block or floats it, and one alone in its block
  keeps a box of its own, as a cover page has it (#580).

- The text that an SVG draws is part of its page text, in an SVG spine item of an EPUB, in an
  `<svg>` written in a chapter and in a standalone SVG document, so search and selection find it.
  The runs of glyphs along one baseline make a line, with a space where a `<tspan>` or a new run
  leaves a gap, and lines set one under another make a block, as a paragraph written as one
  `<text>` per line is. An element with an id inside such an SVG, a `<tspan>` included, is a
  fragment that a link or a media overlay reaches, at one rectangle per line of its text, or at
  the box of what it draws when it draws no text, where `locateFragment` used to answer null and
  a link went to the top of the chapter. An SVG file that an `<img>` shows stays a picture, and
  its text stays out of the page text, as in a browser. `SvgImage.textContent` gives the text of
  an SVG drawn under any matrix (#523).

- EPUB style sheets get the CSS-wide keywords `inherit`, `initial` and `unset` on every property,
  where only a few properties used to read them. `color: initial` no longer keeps the parent's
  colour, `margin-left: inherit` no longer leaves the margin at 0, `border-top: inherit` no
  longer draws a medium border of its own, and `unset` on an inherited property such as
  `word-break` or `text-transform` inherits instead of resetting it. On a shorthand such as
  `margin`, `border` or `font` the keyword sets each of its longhands (#579).

- EPUB chapters draw `text-decoration: overline`, which the style resolver used to drop, so an
  overline drew nothing and `underline overline` drew the underline alone. The line runs just over
  the text, with the colour and size of the element that draws it, and in vertical text it runs
  right of the column, or left of it when `text-underline-position: right` takes the right for the
  underline (#578).

- Text copied or searched from a `<pre>` block, or any element with `white-space: pre` or
  `pre-wrap`, keeps the spaces its layout kept: a run of spaces used to read as one and the
  indentation at the start of a line was lost, so a code listing came out flat. The line text now
  holds each space and the ones a line starts with, each spanning its share of their room, and
  this holds for the no-break spaces that indent a paragraph as well (#576).

- A no-break space no longer collapses into the space beside it or lets a line break there, so
  the run of them that a book converted from a word processor puts before a paragraph indents
  it, and a number stays on the line of its unit in `10&nbsp;km`, as it does with a narrow
  no-break or a figure space. An ideographic space indents a Japanese paragraph again, keeps its
  full width between two sentences, hangs at the end of a line and stretches like a character
  when the line is justified, and the em, en, thin and hair spaces keep their widths too. A
  zero-width space is now a place where a line may break, where it used to glue the words on its
  two sides into one (#577).

- A CSS declaration whose value KitePDF cannot read no longer undoes the one before it: the
  style resolver used to keep only the last value of each property and drop it when it could not
  read it, so `width: 90%; width: calc(...)` or a vendor keyword after a standard one lost both,
  and the property fell back to its inherited or initial value. Every declaration now applies in
  cascade order, which also puts a shorthand such as `background` or `columns` and its longhands
  in that order, where they met in the order of a hash map (#575).

- A word wider than the line, such as a long link, breaks after as many characters as fit and
  goes on at the next line, where it used to run off the right edge of the page and lose its end.
  The reader's style sheet sets `overflow-wrap: break-word` on the root, so a book need not ask
  for it, and a book's own `overflow-wrap`, `word-wrap` or `word-break: break-word` now takes
  effect, `normal` included. The break never parts a letter from its combining marks, and copied text joins the
  pieces with nothing between them (#574).

- A justified paragraph no longer stretches a line that a `<br>` ends, so a short line of verse
  or of an address keeps its natural width at the start of its line, as CSS asks of the last
  line and of every line before a forced break (#573).

- A right-to-left paragraph indents its first line from the right edge, where its lines start,
  and a justified one sets its last line, and any other line it does not stretch, at the right
  edge too. The indent used to sit at the left end of the first line, so an Arabic or Hebrew
  paragraph showed none, and the last line of justified text sat against the left edge (#572).

- A DOCTYPE with an internal subset ends after it, so a chapter whose DOCTYPE declares entities
  no longer shows `]>` at the top of its first page, and an SVG that Illustrator exported reads
  as it should. `KiteXml` reads the subset's general entities and expands a reference to one in
  text and attribute values, the first declaration of a name binding, as a non-validating XML
  reader must. An external entity is never fetched and stands for nothing. Expansion stops 16
  entities deep and after a million characters for the document, so nested entities cannot
  exhaust memory (#571).

- HTML's named character references decode in an EPUB chapter, an SVG and every other file
  `KiteXml` reads: all 2125 names that end in a semicolon, which hold every entity the XHTML 1.0
  and 1.1 DTDs declare. Before, only `&amp;`, `&lt;`, `&gt;`, `&quot;`, `&apos;` and `&nbsp;`
  decoded, so a book that writes `&mdash;`, `&rsquo;` or `&eacute;`, as its XHTML DOCTYPE lets it,
  showed the names on the page. A name the table does not have stays as text (#570).

- `KiteReadAloud` follows the reader to another place in the book. When the reader moves the
  viewer by a link, the table of contents, a page turn or a scroll, the reading goes on from the
  first clip at or after that place once the view settles, also while it is paused, as Media
  Overlays 3.3 asks for navigation during playback. Before, it read the rest of the chapter the
  reader had left, and turned the view back to it. The page turns the reading makes to follow its
  text do not count, and it turns no page while the reader moves the view (#524).

- A `<video>` without `controls` in `KiteMediaOverlay` can be paused: a tap pauses and plays it
  again, and shows the transport bar while it stays paused and for three seconds once it plays.
  Before, nothing on such a video took a tap once it played, so a looping one played until its
  page left the screen, and an `autoplay` one stayed muted for good. Its first tap now turns on
  the sound that autoplay muted, as the first touch of a video with controls does (#480).

- In `KiteDocLayout.Spread`, a page that asks for one side of a spread and has no partner sits in
  that half with the other half empty, such as an EPUB's `page-spread-right` first page or a
  `page-spread-left` last page, or the first page of a PDF whose `/PageLayout` puts it on the
  right. Only a page that asks for no side, or to be centred, shows in the middle (#504).

- A media overlay that several chapters of an EPUB share gives each chapter only the clips whose
  text is in it, so read-aloud reads each clip once, in the order of the book, instead of reading
  the whole overlay again for every chapter. Three W3C tests that need it now pass (#522).

- An EPUB image that is a block or floats, and has no `width` or `height`, takes its intrinsic
  size as an inline one does, 0.75 pt a pixel, or a user unit of an SVG that gives its own size,
  instead of the width of its column. A small ornament under `img { display: block }` no longer
  blows up to the column, and a floated one leaves the text room beside it. A larger picture still
  scales down to its column, and an SVG with only a viewBox still fills it (#569).

- Every layer of an EPUB `background-image` paints, the first on top, each with its own
  `background-size`, `background-position` and `background-repeat` from the comma lists of the
  longhands or the `background` shorthand. A `linear-gradient` tiles by its `background-size`,
  a stop may be `currentColor`, and stops that differ in alpha paint, blending in premultiplied
  space so a fade to `transparent` keeps its colour. Only the first layer painted, a gradient
  filled the whole box, and one with `currentColor` or a stop of another alpha painted nothing,
  so the grid idiom of two layered gradients left a page blank. A repeated layer now tiles only
  the part of its box on the page, so a long box past the tile budget still paints. Seven W3C
  EPUB tests of the viewport's grid now pass (#503).
- `EpubDocument.fetchRemoteResources` returns only once `remoteArrivals` counts what it waited
  for. A call that asked for a URL just as its bytes landed could find them and return while the
  count still lacked them (#567).
- An SVG that gives one of `width` and `height` and a `viewBox` takes the other side from the
  viewBox's aspect ratio. It took the viewBox's own extent, so `width="30"` with
  `viewBox="0 0 20 40"` made a 30 by 40 box and drew a third too small, on a line, in a block
  and through `img` alike (#566).
- An SVG placed straight in an EPUB block, such as a `p` or a `div`, takes the size its `width`
  and `height` attributes give. It filled the text column, so a 20 pixel icon drew 304 points
  square and two of them took two pages. A size in percent still fills the column (#565).
- An SVG written inline in an EPUB chapter takes the chapter's style sheets, as in a browser: a
  class rule of the document fills its paths, a selector reaches into it from its host, and a rule
  outranks a presentation attribute. The SVG's own `style` element, a `style` attribute and an
  `!important` keep the precedence of the cascade, and an SVG an `img` points at keeps only its
  own style. Paths styled by a document class painted plain black. `SvgImage.fromElement` takes
  the declarations a host document gives each element for it (#509).
- The EPUB `q` element draws quotation marks, chosen by the language its chapter declares, with
  the marks of each language from CLDR 48.2.0: “ ” for English, « » for French, „ “ for German,
  「 」 for Japanese, and the inner pair for a quotation inside one. `content` takes
  `open-quote`, `close-quote`, `no-open-quote` and `no-close-quote`, and the `quotes` property
  sets the marks. The package's `dc:language` picks none, as EPUB Reading Systems 3.3, 3.7
  requires (#511).
- `TocEntry.spineIndex` counts the chapters an EPUB keeps. It counted the spine's itemrefs, so an
  entry after a spine file missing from the zip pointed one chapter too far, and the last one past
  the end of the book (#563).
- An EPUB spine item whose fallback chain holds no XHTML or SVG document, and whose bytes are not
  markup, leaves the spine. Its bytes were laid out as text, so a disk image in the spine became
  23 pages of noise, and a book of nothing else now refuses to open with `EpubFormatException`.
  A document under the wrong media type still renders (#518).
- Each EPUB chapter lays out in its own writing mode. The book took the mode of its first
  chapter, so a vertical chapter after a horizontal one laid out horizontally, and a horizontal
  chapter after a vertical one laid out in columns (#507).
- A right-to-left page progression no longer turns a book's text right to left. The spine's
  `page-progression-direction` set the base direction of every chapter, so the English pages of
  a right-to-left book came out right-aligned with their periods at the front. A chapter that
  declares no direction now reads in its language's, from its own `lang` or `xml:lang` or the
  book's. And a book in a right-to-left language, Arabic, Hebrew or Persian among them, whose
  spine sets no direction now progresses right to left (#512).
- Hebrew and Arabic in a host font read the right way round in the Compose viewer. The layout
  hands the canvas each run in the order it draws, and the text engine ran the bidi algorithm on
  it again, so every right-to-left word showed its letters reversed, and Arabic letters took
  their joining forms from the wrong neighbours. A right-to-left part now goes to the engine in
  logical order under a right-to-left override (#486).
- An EPUB chapter decodes each picture once, however many elements name it. Each `<img>` held its
  own decoded copy, so a picture used all through a chapter cost its pixels once per use, and a
  page that named an 800 by 1158 picture 1,651 times ran a 3 GB heap out of memory (#560).

- An SVG `rect` with a negative width or height paints nothing, as SVG 2 says, instead of
  throwing out of the whole render, and one with no width or height paints no empty fill (#561).

- The budget of `EpubScriptPolicy` no longer counts the DOM the library sets up in a chapter's
  engine. That setup takes a few hundred milliseconds, and seconds on a slow device or the first
  time on the web, and when it outlived the budget the engine stopped it, so no script of the
  chapter ran, not even one that would have finished at once. The budget of opening a chapter
  now starts once the DOM is ready, and `EpubScriptSession` says that it evaluates its DOM
  first in each engine (#554).

- On JavaScript and WebAssembly two scripted documents can be open at once. The page's one
  thread holds one open KiteJS engine, and nothing made the runners share it, so while one runner
  had an engine open the next one's would not open: a second book's scripts never ran, and a
  second `PdfScriptRunner` threw out of each call. The runners now take turns there: one that
  needs an engine closes the one another runner has open, unless a script of that runner is
  running. A book's runner unloads its chapters, which start over from their markup when next
  used, and a PDF runner opens its engine again at its next script and runs the document's own
  scripts again first. A PDF engine that will not open is now a recorded failure, as a chapter's
  is, and not an exception (#553).

- An attribute in a book's scripts has the namespace, prefix and local name the DOM Standard
  gives it, where it had only the lower-cased local name the layout keys it by, so the
  `getAttribute('epub:type')` of a footnote script read nothing while `getAttribute('type')`
  answered for it, `svg.getAttribute('viewbox')` answered in an XHTML chapter, the `NS` methods
  ignored the namespace, an `Attr` had no prefix or namespace, and `[title]` matched `tItLe` in
  an XHTML chapter. An XHTML chapter names its attributes as XML does, a declared prefix to its
  namespace, and an HTML chapter as HTML's parser does, lower-cased, with the case table of SVG
  and the foreign attributes of `xlink:`, `xml:` and `xmlns`. `setAttribute`, `setAttributeNS`,
  `toggleAttribute`, the `Attr` of `getAttributeNode` and `createAttributeNS`, and
  `NamedNodeMap`, with its named properties, follow the standard, and `outerHTML` writes each
  name as the serializer of HTML does. The layout reads the attributes as before. The attribute
  tests of web-platform-tests' `dom/nodes` run in a chapter, and pass but for five that wait on
  fixes KiteJS made after 0.2.0 (#545).

- A checked radio button no longer matches `:indeterminate` when the other buttons of its group
  are unchecked, as the group it looked in for a checked button left the radio itself out (#551).

- A book's style sheets and its scripts read the selectors of Selectors 4, where `:not()` took
  one simple selector, a pseudo-class it did not know never matched instead of making the
  selector invalid, a script's query that a browser rejects answered, and `:is()` in a style
  sheet broke at its comma into two selectors. A selector is read from the tokens of CSS Syntax
  3, with escapes, and has `:is()`, `:where()` and `:-webkit-any()`, `:not()` and `:has()` of
  any selector list, `:nth-child()` and `:nth-last-child()` with `of S`, `:nth-of-type()`,
  `:nth-last-of-type()` and `:only-of-type`, the `i` and `s` flags of an attribute selector and a
  namespace prefix that `@namespace` declares, `:lang()` by the extended filtering of RFC 4647,
  `:dir()`, `:any-link`, `:defined`, `:open`, `:scope`, and the states of a form control, which
  it reads from the control's attributes. Specificity is that of Selectors 4, and `:where()`
  counts nothing. One invalid selector drops its whole rule, and a valid pseudo-class or
  pseudo-element that never holds in a paginated book, as `:hover` or `::selection`, keeps the
  rule and matches nothing. A chapter's query takes the case of names from the kind of its
  document, throws a `SyntaxError` where Chromium does, and has `:scope` as the DOM Standard
  gives it, `closest()` included. A query called without its argument throws a `TypeError`, and
  its errors name the method, as Chromium's do. A selector nested beyond 32 levels is dropped
  with a warning, so a hostile one cannot exhaust a thread's stack. The selector tests of
  web-platform-tests' `dom/nodes` run in a chapter, and pass but for the attribute case of #545
  and the `:target` of #550 (#549).

- The objects of a book's scripts have the interfaces a browser gives them, with their class
  strings, where `String(document.body)` was `[object Object]` and only sixteen element
  interfaces existed. Each element of HTML has the interface HTML names for its tag, and
  `HTMLUnknownElement` for a name HTML does not have, with every attribute HTML reflects read and
  written by the type, the default and the keywords HTML gives it; an element of SVG has its SVG
  interface and one of MathML is a `MathMLElement`. The document, the window, `location`,
  `navigator`, the storages, an element's `style`, its attributes and its rectangles have their
  interfaces too, each a property of the window that a `for`-`in` does not list. An element's
  `style` is a `CSSStyleDeclaration` with `cssText`, `setProperty` and its priority,
  `removeProperty` and custom properties, and the document has the members of HTML's `Document`,
  such as `URL`, `characterSet`, `compatMode`, `forms` and `createEvent`, with `new Document()`
  and `document.implementation`. The 59,683 reflection tests of web-platform-tests pass in a
  chapter, and so does its test of the element interfaces, but for the half of it that parses
  each element with `DOMParser` (#543) (#538).

- A book's scripts see the comments of their chapter, where the tree dropped them and
  `createComment` made a text node, so a script that walked `childNodes` to a comment, as a
  template engine or a lazy loader marks its places, found none. A comment is a `Comment`, a
  `CharacterData` of `nodeType` 8 and `nodeName` `#comment`, which `innerHTML`, `outerHTML`,
  `insertAdjacentHTML` and `document.write` parse and serialize, and an element's `textContent`
  leaves out. The page shows none of them: the tree of a chapter's scripts takes its comments
  from a second parse of the chapter that keeps them, and the tree it hands the layout drops them
  again (#544).

- `childNodes`, `children`, the collections of `getElementsByTagName`, `getElementsByClassName`
  and `getElementsByName`, and those of a form, a select, a table, a row, a map and the document
  are live in a book's scripts: each is the same object on each read and follows the tree as it
  changes, where each read made an array of the nodes there at that moment, so a loop that
  emptied a parent through the `childNodes` it held never ended, and a script that called `.map`
  on one worked here and in no browser. A `NodeList` and an `HTMLCollection` are legacy platform
  objects of Web IDL, with indexed properties and, for a collection, named ones, and
  `querySelectorAll` answers a static `NodeList` (#542).

- `tagName` and `nodeName` keep their case in an XHTML chapter, which a book's scripts now see as
  an `XMLDocument`, as a browser opens one, where every chapter had upper-case names. A chapter
  served as `text/html` is an `HTMLDocument`, whose HTML elements have upper-case names and whose
  `createElement` lowercases its argument. An element's namespace and local name are the ones a
  parser gives it, so an SVG element keeps the case of its name, such as `linearGradient`, and
  `createElementNS` keeps the prefix and name it is given (#541).

- An event handler of a book's scripts runs at its place among the listeners of its target, where
  it ran before every listener whatever their order. HTML gives a handler the place it took when
  it was first set: setting it again keeps the place, null or a removed attribute takes it out,
  and setting it once more puts it at the end, so a listener that stops the event now keeps a
  later handler from running. A handler of the markup takes its place when the parser would make
  its element, so a script adds its listeners ahead of the handlers of the elements after it. The
  handlers of an element are those of HTML's GlobalEventHandlers, the window's add
  WindowEventHandlers, the body's window handlers such as `onload` are the window's through
  `document.body` too, and the document has `onreadystatechange`. The code of an attribute sees
  the form of its control, as a browser compiles it, and a window handler no longer sees the
  document's names. A handler set to an object keeps it, and any other value is null (#539).

- The DOM of a book's scripts no longer runs what a script patched. It is JavaScript in the
  chapter's realm, and since a chapter's built-ins are writable (#537), a book that patched
  `Array.prototype.push`, `Map.prototype.get`, `Object.defineProperty` or the `next` of the
  generator prototype, or hung a getter on `Object.prototype`, changed what `appendChild`, an
  event's dispatch or `URLSearchParams` did, and could see the host functions on `__kite`. The
  DOM now takes every built-in it calls before the book's first script runs and calls them
  uncurried, as Node does with its primordials: its descriptors, dictionaries and tables have no
  prototype, its iterations step generators by the `next` it took, its checks of an interface
  read the prototype chain and not `Symbol.hasInstance`, its own algorithms call one another and
  not the public methods a script can replace, the host table is a frozen copy that no script
  can reach, and the entry points the reader calls cannot be replaced. A test runs one chapter
  with and without a script that replaces every method of every built-in the DOM could reach and
  checks the two logs are the same, and another reads the DOM's source and fails on a call of a
  method by name, as Node's `prefer-primordials` rule does (#540).

- A book's scripts can add to and wrap the built-in objects, as a browser's can, so a polyfill
  such as core-js, which Babel's output loads, no longer stops at its first line. A chapter's
  engine ran with the built-ins sealed, as a PDF's does, where the seal guarded nothing, since
  each chapter has an engine of its own and every check that matters is on the Kotlin side.
  `KiteJsScriptEngine` takes `sealBuiltins`, on by default, and `EpubScriptRunner` turns it off
  (#537).

- In a book's scripts, the promise jobs of a callback the reader calls run before its next
  callback, as HTML runs a microtask checkpoint after each one. Before, a timer's jobs waited for
  every timer due in the same round, and a listener's jobs for every listener of the tap or of
  the load events. Each such callback now runs in a call of its own into the engine. A script's
  own `dispatchEvent` still runs its listeners at once. An animation frame that an earlier
  callback of its frame cancels no longer runs (#535).

- `DOMException` in a book's scripts is the one of Web IDL: its `name`, `message` and `code` are
  getters of its prototype that refuse an object that is not one, `code` is the legacy code of
  the name, the 25 legacy constants sit on the constructor and the prototype, it must be called
  with `new`, and an instance is an `Error` underneath, with what the engine gives one. A script
  that tells errors apart by `e.code === DOMException.NOT_FOUND_ERR` now does. Its derived
  `QuotaExceededError`, with `quota` and `requested`, is there too, and an interface object is a
  property of `window` that a `for`-`in` does not list, as in a browser. The `DOMException`
  tests of web-platform-tests run in a chapter (#530).

- A tag whose quoted attribute value holds a `>`, such as `onclick="if (n > 0) next()"`, no
  longer ends at it, which spilled the rest of the tag into the text and broke the handler, and
  the code of a `<script>` or `<style>` keeps a `<` that opens no tag, as an HTML tokenizer reads
  them. `KiteXml` serves the EPUB, SVG, XPS and package parsers alike (#529).

- A resource that an EPUB document carries in a `data:` URL loads: an image source, a CSS
  background, a font of an `@font-face`, a stylesheet or an `@import`, a script and an SVG image
  draw from the bytes the URL holds, as EPUB 3.3 allows. `EpubDocument.resource` and
  `resourceType` answer for one. A script that sets `location` to a `data:` URL is refused with a
  failure, since EPUB Reading Systems 3.3 never opens one as a page (#514).

- A table of contents entry made of an image takes the image's text alternative as its label,
  its `alt` before its `title`, as EPUB Reading Systems 3.3 asks, where it had an empty one; an
  SVG gives its `title` and MathML its `alttext`, a link with nothing else gives its own `title`,
  and a label's white space collapses. A heading over a list of entries, `<li><span>Plates</span>
  <ol>...`, no longer takes the label and link of its first entry (#526).

- `EpubDocument.linkTarget` ignores an `epub:type` on the head, on an element in it, or on the
  html element, as EPUB 3.3 asks, so a link to a `<title epub:type="footnote">` is a place in the
  chapter, of kind `OTHER` with no text, and not an empty footnote (#527).

- A fixed-layout page reads its viewport tag as EPUB Reading Systems 3.3 asks: the first
  `<meta name="viewport">` of a chapter sizes it and a later one is ignored, the first `width`
  and `height` in it count, and a value is the number it starts with whatever unit follows, so
  `width=1000px, height=600mm` is 1000 by 600 pixels. A side given as `device-width` or
  `device-height`, or not given, comes from the reader's page, a lone width or height keeping
  its aspect ratio. Of two overrides of one property on a spine entry, such as
  `rendition:layout-reflowable rendition:layout-pre-paginated`, the first counts (#502).

- A package metadata value has the white space at its ends stripped and each run inside
  collapsed to one space, as EPUB 3.3 asks: `<dc:creator>  Dave    Cramer </dc:creator>` reads
  "Dave Cramer". A value split by a comment reads whole, and an element of white space alone,
  such as an empty `dc:creator`, is no value (#515).

- An element with the `hidden` attribute no longer shows, as in a browser: the user agent sheet
  now has `[hidden] { display: none }` (#41).

- An inline frame or an HTML object of an EPUB keeps to one page, as an image does. A frame
  that moved whole to the next page was listed on the page before it too, with a box that
  ran past its bottom, and an object split between two pages with its fallback. A chapter of
  one object without fallback had no page at all. `EpubEmbed.isWhole` is false only for an
  object taller than a page (#41).
- A non-isolated transparency group whose paints blend composites as ISO 32000-1,
  11.4.8 says wherever the canvas can read the page under it. Its paints blend with the
  page, and the page's part comes out of the group again before the group composites in
  its own alpha and blend mode, so a group with a blend mode of its own no longer paints
  as if it were isolated, nor does one at an alpha below 1 on Android and CoreGraphics.
  In a non-isolated knockout group, each object blends with the page and replaces what
  the objects before it left within its shape, where it blended against a transparent
  backdrop before. The group goes through a raster step: on AWT and Canvas2D always, on
  Skia outside a layer, on a CoreGraphics bitmap context, and on the bitmaps of
  `AndroidPdfBitmapRenderer` and `KitePageRasterizer`. Where the canvas cannot read the
  page, as a Compose canvas on screen cannot, the group paints as a layer, as before, and
  so does a knockout group whose objects would take more than 100 million pixels of
  renders, three of its box for each (#308).
- An EPUB image that gives both sizes and `object-fit: contain` keeps the box its markup
  asks for, and its picture fits inside it, centred. A block image shrank its box to the
  picture's aspect, so the text after it moved up, and an inline one stretched its
  picture over the box as `fill` does (#490).
- A non-embedded CJK font draws in a host face of its own language and style: a
  Japanese Mincho font draws in a Mincho face, not a Chinese Song face or a Gothic
  one. The Serif flag of the font descriptor picks Mincho over Gothic. On Skia and
  CoreGraphics such text lost its Han, kana and Hangul characters, since the Latin
  faces those canvases picked have none (#472).
- In a desktop Compose scene that draws on a thread other than the AWT event dispatch
  thread, such as the `ImageComposeScene` of a test, a screenshot tool or a server, a
  Vectorized page and the form layer draw their system-font text again. Since #428
  such a page showed no text, and an EPUB page none at all. Their canvas draws inside
  the scene's own draw pass, where Compose draws the scene's text (#464).

### Changed

- Built with Kotlin 2.4.21. The viewer depends on Compose Multiplatform 1.13.0-alpha02, and the
  Skia renderer on Skiko 0.153.0, the version that Compose release is built on. The media module
  plays through KitePlayer 0.3.0. The build uses Gradle 9.8.1, and the JavaScript and WebAssembly
  tests run on Node 26.11.1.
- Compose 1.13 sets up its text engine on the desktop JVM, Apple and web only when the first
  window or `ImageComposeScene` opens. `KiteDocViewState` and `KitePageRasterizer` set it up
  themselves, so they work before any window exists. A `TextMeasurer` that an app builds with
  `createFontFamilyResolver()` still needs a window or a scene first.
- The JavaScript module runs on KiteJS 0.7.0. In a document script, `toLocaleString` on a
  number formats like the en-US `Intl.NumberFormat` and reads its options argument.
  A Kotlin `Long` passed to a script keeps its exact value, and a Kotlin list or map that holds
  itself converts without overflowing the stack.
- KitePlayer 0.3.0 needs Android API 37.2 to compile against. An Android app that uses
  `kitepdf-media` therefore needs `compileSdk` 37.2 or newer.
- The default `newPlayer` of `KiteMediaOverlay`, `EpubMediaPlayer` and `KiteReadAloud` checks
  `KitePlayer.isAvailable` and builds its player with `KitePlayer()`. KitePlayer 0.3.0 deprecates
  `KitePlayerPlatform.createOrNull()`. The default still gives null where the platform cannot
  play.
- On Android and iOS, a media element that has started holds a KitePlayer media session while it
  is on the page. The session applies the background policy when the app leaves the screen, as
  before. A phone call pauses the player, and so does unplugging the headphones. The lock screen
  and the system media controls follow the element.
- Read-aloud tells the platform that its audio is speech. Android sets the speech content type,
  and iOS uses its spoken audio mode, where another app's spoken prompt pauses the narration
  instead of making it quieter.

- The image engine is now `io.github.yuroyami:imagekodec:0.3.0`. A CMYK or YCCK
  JPEG decodes its four components once, including reduced and progressive
  images, while PDF colour transforms and `/Decode` still apply (#473).
  Group 4 fax decoding is faster: a controlled JVM comparison on three 600 dpi
  pages measured 3.33 times the previous decoder's speed with identical output
  (#474). Arithmetic-coded JPEGs now decode through the shared engine too.
- An image that the shared decoders refuse draws as a placeholder on every canvas. This includes a
  JPEG whose data is damaged. Before, Skia, Android, Java's ImageIO, Apple's Image I/O and the
  browser each decoded what they could, so the same image could show on one platform and fail
  on another. A placeholder now marks a decoder gap of KitePDF itself. `ImageDecoder.decode` stays
  for apps, but KitePDF no longer calls it. On AWT, the placeholder was a solid mid-grey box one
  image height too low. It is now the light grey box with a thin outline that the other canvases
  draw (#184).
- `KiteReadAloud` now gives the element it reads the book's own active classes, so the text being
  read shows the style the book chose, and the rest of the chapter the style it sets while
  playing. Its own highlight now marks the text only where the book's rules do not style the
  active class. Pass `bookStyles = false` to keep the old behavior. The new parameters come before
  `onClip`, so a call that passes `onClip` by position must name it. One more W3C EPUB test
  passes (#525).
- A chapter without its own `dir`, CSS `direction` or `lang` now reads left to right. Before, it
  took its direction from the package's `dc:language`, so a chapter of an Arabic book read right to
  left. EPUB Reading Systems 3.3, 3.7 asks a reading system not to take a document's direction from
  the package. Hyphenation still falls back to `dc:language`, since it runs only when the book or
  the reader asks for it (#564).
- A file in the book's zip that the manifest does not list no longer loads: an image, a style
  sheet, a font, a frame or a media file that a chapter names there draws nothing, and
  `EpubDocument.resource` answers null for it. EPUB Reading Systems 3.3 asks a reading system not
  to use such a file. Each refusal goes to `KiteWarnings`. No book of the test corpus names such a
  file. One more W3C EPUB test passes (#516).

- Breaking: `EpubLayout` has a third value, `ROLL`. A `when` over it that lists every value needs
  a branch for it (#506).
- Breaking: every event method of `PdfScriptHandler` and `EpubScriptHandler` is a `suspend`
  function, such as `runAction`, `commit`, `chapterOpened`, `tap` and `pumpTimers`. A handler
  that overrides one adds `suspend`, and a caller outside a coroutine wraps the call in one.
  The synchronous helpers of `PdfScriptRunner`, such as `run`, `setFieldValue` and
  `formattedValue`, do not change (#489).

- On JavaScript and Wasm, a long document script no longer freezes the page. The script pauses
  about every 16 ms, so the page draws and runs its timers. A call that comes while a script is
  paused waits for it. The engine pauses only on a runtime with WebAssembly stack switching
  (Chrome 137 and newer, Node 25 and newer); on any other runtime the script runs in one go, as
  before. `KiteScriptEngine` has a new `evaluatePausing` for this. The synchronous helpers never
  pause. This needs `kitejs-api` and `kitejs-quickjs` 0.5.0 (#489).

- Binary data now crosses between an EPUB script and the library as bytes. Before, it crossed as
  a string with one character for each byte. `getImageData`, `putImageData`, `toBlob`,
  `TextEncoder`, `TextDecoder`, `FileReader` and blob URLs take about half the time they took.
  On a canvas of 500 by 500 pixels, `getImageData` took 56 ms where it took 123 ms, measured once
  on the JVM. This needs `kitejs-api` and `kitejs-quickjs` 0.6.0.
- Breaking: a function that `KiteScriptEngine.defineFunction` binds gets an `ArrayBuffer`, a typed
  array or a `DataView` as a `ByteArray` of the bytes it views. A `ByteArray` that the function
  returns reaches the script as a `Uint8Array`. An engine that implements `KiteScriptEngine` must
  convert binary data the same way, or EPUB scripts lose it.

- A scripted chapter opens two to six times faster after the first one. Each engine loads the
  bytecode of a large script that another engine of the process compiled, so the DOM of a
  chapter is parsed once per process. A warm chapter set up in 25 to 28 ms on the JVM, 34 to 38
  ms on Node, 31 to 33 ms on Wasm and 84 to 86 ms in a macOS debug build, and now sets up in 10
  to 13, 19 to 26, 14 to 16 and 13 to 15 ms. The first engine of a desktop JVM process also
  opens about 300 ms sooner. This needs `kitejs-api` and `kitejs-quickjs` 0.4.0 (#555).

- `kitepdf-javascript` runs document scripts on KiteJS's QuickJS engine, through `kitejs-api`
  and `kitejs-quickjs` 0.3.0, where it used KiteJS's Rhino engine. Scripts that Rhino could not
  run now run: `const` in a `for` head, async functions, `SharedArrayBuffer`, `Float16Array`,
  and strict code called from sloppy code. The script thread has 16 MiB of stack on the JVM,
  Android and Kotlin/Native, and a script may use 8 MiB of it. On JavaScript and Wasm the engine
  is a WebAssembly module that compiles before the first script runs (#598).

- `PdfScriptHandler` and `EpubScriptHandler` have a new `suspend fun prepare()`, which a
  viewer calls once before any other call. `KiteDocView` sends nothing to a script before it
  returns. A handler that does not override it keeps working (#598).

- `kitepdf-javascript` depends on `kitepdf-epub`, whose scripts it now runs (#41).

- `KiteXml.tokenize` and `KiteXml.parse` in `kitepdf-core` take `keepComments`, false by
  default, and give a comment as the new `KiteXmlToken.Comment` and `KiteXmlNode.Comment` when
  it is true. Without it they read a document as before, but a `when` over either sealed class
  needs a branch for the new kind (#544).

- `KiteXml.tokenize` in `kitepdf-core` takes `keepNames`, false by default, and keeps each
  attribute's name as the markup writes it, with its prefix and its case, when it is true, where
  it gives the lower-cased local name otherwise. Of two attributes with one name the first then
  wins, as in HTML's tokenizer (#545).

- `KitePageRasterizer` keeps the coverage of the glyphs it draws from their own outlines,
  up to 4 MB, as MuPDF keeps its glyph cache. It fills each glyph's path once for each size
  and position, adds a run of opaque text into one bitmap and draws that once, so a page of
  3,800 Helvetica glyphs spends about 60% less on its text, and a page drawn again fills no
  glyph. A glyph's origin rounds to a quarter of a pixel below 24 pixels to the em, so text
  in a raster can move by an eighth of a pixel at most. Vectorized pages still draw each
  glyph as a path, so that they stay sharp under a pinch (#382).

- `KitePageRasterizer.rasterizeOffMain` draws system-font text on its own thread, so a
  page with such text, as in a book without embedded fonts, renders off Main in one
  pass and takes no time on the UI thread. On the desktop JVM, iOS and macOS the text
  goes through Skia's paragraph engine with the family names, style and glyph
  rasterization that Compose's text uses (#131), and on Android through Android's own
  text stack with the paint Compose's text uses (#487), so it draws the same pixels,
  fallback faces included. On the desktop JVM a page of such a book at 1080 by 1728
  rasters in about 13 ms, where it took 17 ms, 16 of them on the UI thread. A
  `ComposeCanvas` made directly draws such text and host glyph outlines on any thread
  there too. The synchronous `rasterize` still requires the UI thread, and the browser
  keeps Compose's text on its one thread.

- A PDF's JPEG no longer decodes when it loads only to check the file, which took
  about a third of a page's render time; its first draw decodes it. A file whose
  headers KiteImageCodec reads and whose data it cannot decode now reaches a canvas
  as a `Kind.RAW` image whose decode fails, with the file in `encodedBytes`, and the
  built-in canvases hand it to the platform decoder there, as they do a `Kind.JPEG`
  image. A custom `KiteCanvas` that draws such a file through its platform should do
  the same (#475).

- A PDF image under a finer mask, as in a layered scan, keeps its own samples. A draw at a
  smaller size applies the mask block by block, so the full-size copy on the mask's grid no
  longer exists. A 300 dpi stencil over 150 dpi ink, drawn at half size, took 71 ms and 113 MB
  before and 29 ms and 17 MB now. Reading `pixelBytes` of such an image still gives the samples
  on the mask's grid, built on each read (#476).

- A media element without a poster paints a plain grey box. The play triangle on it
  promised playback that the engine does not do; `kitepdf-media` draws its own play
  button (#31).

- Vectorized pages share a bounded cache of converted image bitmaps across redraws
  and page recycling. `imageCacheBudgetBytes` defaults to 16 MiB per viewer state;
  zero disables reuse between draws. Image identities survive ordinary PDF, CBZ
  and EPUB source reconstruction without retaining decoded image buffers. Cold
  conversion still runs on the UI thread (#371).

- Compose synchronous `KitePageRasterizer.rasterize` calls now require the platform UI
  thread and throw before drawing on another thread. Direct `ComposeCanvas` host text
  has the same check. Migrate worker exports to `rasterizeOffMain`, which now also accepts
  live form state and copies it for a coherent export. Headless JVM exports dispatch host
  text asynchronously to the AWT event dispatch thread without a coroutine Main provider.
  Custom desktop Compose scenes must use that thread for their own text too (#428).

## [0.12.0] - 2026-09-29

This release checks the digital signatures of a signed PDF, gives every page a
reading order for screen readers, and lays out MathML, flex, grid and
multi-column pages in EPUB. It decodes a PDF's JPEG and JPEG 2000 images at the
size they draw, and moves the image engine to KiteImageCodec 0.2.0. It closes
127 issues. Most of them are Compose viewer bugs in threading, layout, gestures
and forms. Some API changes break source compatibility with 0.11.0. The Changed
section lists them.

### Added

- EPUB books render presentation MathML. A formula sits on its line, or centred
  on a line of its own with `display="block"`, with fractions, scripts, limits,
  radicals, tables, stretching fences, `mstyle`, `menclose` and the legacy
  `mfenced`. Scripts shrink by 0.71 a level down to half size, and operators take
  TeX's spaces. Text extraction, search and the reading order read a formula as
  its `alttext` or a linear form, in its place in the sentence. An `epub:switch`
  case for MathML now renders (#32).

- `KitePage.isContentLoaded` says whether a page's content is in memory, and
  `KitePage.loadContent` brings it back. An EPUB page answers false while the
  layout budget has dropped its chapter. `KiteDocView` uses them, so a Vectorized
  draw, a long press or a link tap on such a page no longer lays the chapter out
  on the UI thread. The page shows its paper until the content is back (#377).

- `PdfDocument.signatures` and `PdfSignature.validate` check the digital signatures
  of a signed PDF. A signature is `Valid`, `DigestMismatch`, `Invalid`,
  `Unsupported` or `Malformed`. The result names the signer, gives the certificate
  chain, says whether the chain reaches a trust anchor of the caller, and says
  whether the file changed after signing. KitePDF checks CMS, CAdES and PKCS #1
  signatures and document timestamps, with RSA (PKCS #1 v1.5 and PSS) and ECDSA on
  P-256, P-384 and P-521 (#203).
- `PdfCertificate.revocation` says whether each certificate of a signature's chain
  is `Good`, `Revoked` (with `revokedAt`) or `Unknown`. KitePDF reads the CRLs and
  OCSP responses of the document security store, of the signature, and of
  Acrobat's `adbe-revocationInfoArchival` attribute, and those that the caller
  passes to `validate` as `revocationData`. Only data that the issuer signed
  counts, or an OCSP responder that the issuer delegated to (#447).
- `PdfSignatureValidation.changes` lists what later revisions changed after a
  signature, such as a field value, an annotation, a signature, the document
  security store or page content, and says whether each change is permitted.
  `PdfSignature.certificationLevel` gives the DocMDP level of a certification
  signature, and a `/Lock` on the signature field applies too.
  `areChangesPermitted` sums it up (#448).

- `PdfDocument.fontCacheBudgetBytes` and `dropFontCache`: a document parses each
  font once for all the pages, thumbnails and text extractions that use it, within
  a budget of 32 MB by default. `PdfFont.retainedBytes` gives the estimate that
  the budget counts (#383).
- `KiteImageData.toShrunkRgbaBytes` converts an image and averages it down a band
  of rows at a time. Every canvas uses it, so a large scan drawn small no longer
  becomes one full-size RGBA array first, and a scan above 40 megapixels draws
  when it is drawn small (#381).
- `KiteDocument.keepChapters` names the chapters on screen, and `EpubDocument`
  keeps them laid out past its layout budget. `KiteDocView` calls it, so a long
  press, a link tap or a Vectorized draw on a visible page no longer lays a
  dropped chapter out again on the UI thread (#377).
- `KiteDocView.pageOverlay` draws over each page in the page's own frame.
  `KitePageOverlayScope.pageRect` and `displayRect` place an element on a
  rectangle of the page, and the element stays there at any zoom (#30).
- `KiteDocViewState.pageRectToViewport` and `displayRectToViewport` give the
  viewport rectangle of a rectangle on a page. They are `hitTest` and
  `hitTestDisplay` in reverse (#30).
- `EpubMetadata.rendition` and `EpubDocument.renditionOf` give the rendition
  properties of EPUB 3.3: layout, spread, orientation and flow for the book and
  for each chapter, and the side of a spread that a chapter's first page asks
  for (#37).
- `KiteDocLayout.Spread.firstPageAlone` shows the first page alone and pairs the
  pages after it (#37).
- `EpubDocument.isScripted` and `scriptedChapters` tell which chapters are
  scripted: the manifest marks them, or they have a `script` element (#40).
- An `<iframe>`, and an `<object>` of an HTML or XHTML type, keep a box on the
  page, 300 by 150 CSS pixels unless they set a size. An object's box shows its
  fallback children. `EpubPage.embeds` lists the boxes with the document that
  each one embeds (#40).
- `EpubReadingItem.pronunciation` and `alphabet` carry a book's `ssml:ph` and
  `ssml:alphabet`, and the reading order gives an element with a pronunciation
  an item of its own. `EpubMetadata.pronunciationLexicons` lists the book's
  pronunciation lexicons (#39).
- `EpubDocument.mediaOverlayOf` reads a chapter's media overlay into its clips,
  with nested sequences flattened, and `EpubMetadata.narration` gives the
  book's duration, narrators and active classes. `EpubDocument.locateFragment`
  gives the page and the line rectangles of the element that a fragment names,
  so an app can highlight the clip that plays (#36).
- EPUB pages paint `opacity`, `overflow` and `visibility`. A box below full
  opacity paints with its content as one group, an overflow other than
  `visible` clips the content to the padding box, and a hidden box keeps its
  room and paints nothing of its own (#28).
- EPUB pages paint `border-radius` on the background, the border, block images
  and overflow clips, and `box-shadow` as outer shadows whose blur fades in a
  few steps (#28).
- EPUB pages paint a `background-image`, a raster or SVG file or a
  `linear-gradient`, with its size, position and repeat. A `url()` in a
  stylesheet now resolves against that stylesheet's folder (#28).
- EPUB pages paint two-dimensional `transform`s about their `transform-origin`.
  Links and fragment rectangles move with the box, and so does the page text
  of a box that only moves and scales (#28).
- `KitePage.readingOrder()` gives the content of a page of any format in the
  order a screen reader says it, as `KiteReadingItem`s with a `KiteRole`. A PDF
  page reads its structure tree, with the role map, `/Alt`, `/ActualText` and
  `/Lang`, and leaves artifacts out; a page without tags reads its text blocks
  in layout order (#208).
- `KiteDocView` gives a screen reader each page's text in reading order, one node
  per item at its place, its links as buttons, and with a `scripts` handler its
  form fields with their state. A link or a field node acts as a tap does.
  `KiteReadingItem.bounds` gives an item's place on its page, and
  `KiteViewerStrings.link` names a link that has no words. A PDF figure takes its
  place from its layout `/BBox` attribute, or else from what it paints. A tagged
  PDF page that holds only figures now reads them, and content that a form draws
  inside a tagged sequence of the page joins that sequence (#427).
- `KitePage.hyperlinks` gives the links of an XPS or an SVG page as `KiteLink`s.
  Each covers the box of what it draws, and leads to an address outside the
  document or to a page and a height inside it. XPS reads `FixedPage.NavigateUri`
  and the `LinkTarget` names of its page references, and SVG reads `<a href>`.
  `KiteDocView` follows these links and names them to a screen reader.
  `KitePath.bounds` gives the box of a path under a matrix (#433).
- EPUB lays out `display: flex` (CSS Flexible Box Layout 1): rows and columns
  and their reversed forms, wrapping, `justify-content`, `align-items`,
  `align-self`, `align-content`, `gap`, `order`, `flex` and auto margins. A flex
  container kept its children stacked in one column before. A container that
  fits a page moves to the next page whole, and a link that is itself a block,
  such as a flex item or `a { display: block }`, now covers its box (#33).
- EPUB lays out columns (CSS Multi-column Layout 1): `column-count`,
  `column-width`, `columns`, `column-gap`, `column-rule` and
  `column-span: all`. The columns balance. A set that is taller than a page
  starts a page and fills whole pages of columns, so the text still reads column
  after column. A block with columns laid out as one column before (#34).
- EPUB lays out `display: grid` (CSS Grid Layout 1): track lists with lengths,
  percentages, `fr`, `auto`, `minmax()`, `repeat()` and `repeat(auto-fill)`,
  items placed by line numbers and spans or filled in row by row, `gap`, auto
  rows and columns, and the alignment properties. A grid kept its children
  stacked in one column before. In a flex or grid layout, an image without a
  size of its own counts at its natural size (#35).
- A rich text field draws its rich value (`/RV`, XHTML with `/DS` as the default
  style): paragraphs and spans with their font family, size, weight, style,
  colour, alignment and underline. A multi-line text field wraps its value and
  breaks it at line breaks, where it drew one line before. Filling a rich text
  field keeps `/RV` in step with the new value, and `PdfFormField.isRichText`
  says which fields have one (#204).
- SVG draws `<pattern>` paint servers and `mask`. A pattern tiles its content over
  a fill or a stroke with its units, `viewBox`, `patternTransform` and `href`
  chain. A mask shows the element by the luminance of its content, or by its
  alpha with `mask-type: alpha`, inside the mask's region (#209).

### Changed

- Breaking: the image engine is now KiteImageCodec 0.2.0, the new name of
  KiteImage, and `kitepdf-core` keeps it to itself. KitePDF's own API has no
  engine type in it, so an app that uses only KitePDF changes nothing. An app
  that calls the engine directly now adds `io.github.yuroyami:kiteimagecodec`
  itself, imports the package `io.github.yuroyami.kiteimagecodec`, and calls
  `KiteImageCodec.decode` where it called `KiteImage.decode`.
- `kitepdf-compose-viewer` passes Compose runtime, foundation and ui on to apps,
  because `KiteDocView`'s API takes and returns their types. An app that already
  declares Compose sees no change.
- A PDF's JPEG or JPEG 2000 image without a mask keeps only its encoded data,
  and a draw decodes it at the size it draws: at a half, a quarter or an eighth
  of its pixels, inside the JPEG's own transform or by dropping wavelet levels.
  A 3,000 by 2,000 JPEG loaded and drawn at an eighth allocates 2.3 MB, where
  the full decode alone took 24 MB. The image cache counts such an image as its
  file size, so a scan stays cached. `KiteImageData.retainedBytes` gives what an
  image holds (#381).

- Breaking: `KiteDocView.onLinkTap` receives every link that the reader taps, in
  every format, before the viewer acts on it. It used to get only the links the
  viewer could not follow. Return `true` to keep the viewer from acting, or
  `false` to let it follow the link, turn the page or run the script as before.
  A host can now show a note in place, or keep a history for a back button, in a
  PDF, an EPUB, an XPS or an SVG file alike (#444). A host that returns `true`
  for every link stops the viewer from following links inside the document.
- Breaking: `KiteLinkAction` gives `uri`, `target`, `kind`, `pageIndex` and
  `rect` for every format. `KiteLinkAction.Uri` is gone: an EPUB link arrives as
  `KiteLinkAction.Epub`, and an XPS or SVG link as `KiteLinkAction.Plain`. The
  new `KiteLinkKind` says whether a link refers to a note, a glossary entry or a
  bibliography entry.
- Breaking: `KiteDocView.onEpubReferenceTap` is removed. A reference now reaches
  `onLinkTap` with its `kind` set.
- In `KiteDocLayout.SinglePage`, a link inside an EPUB book that `onLinkTap` does
  not take now goes on to `onTap`, as a PDF link does. The view could not move,
  so the tap did nothing.

- The Compose viewer asks the platform decoder for a JPEG at 1/2, 1/4 or 1/8 of
  its size when it draws that small, and averages only the rest. That is the path
  for a JPEG that the core cannot decode, such as an arithmetic-coded one. Skia
  decodes straight to the smaller size, and Android passes it as `inSampleSize`.
  On Android, `ImageDecoder.decodeRaw` no longer copies the whole image into a
  second `IntArray` (#381).

- A page whose bitmap the `maxBitmapLongSide` cap cuts down now draws the part
  on screen again in tiles of 1,024 pixels at full resolution, over the capped
  bitmap. Deep zoom stays sharp at any zoom, and a very tall page is sharp at
  zoom 1. The tiles follow a pan once it rests, and they go through the bitmap
  cache, so panning back is a lookup (#375).

- Two pages rasterize at once, and a page on screen renders before the pages
  drawn ahead of it and before thumbnails. One process-wide lock used to render
  every page in arrival order, so thumbnails and prefetched pages could delay the
  page that the reader looks at. The page bitmap cache is now thread-safe (#370).

- In a browser, `KiteDocView` lays out an EPUB chapter away from the reader only
  after the view has rested for 400 ms, and it renders a page in one pass instead
  of two. The reader's chapter and its neighbours still lay out at once. A scroll
  or a pinch no longer stutters while a large book loads (#389).

- `EpubRole` and `EpubReadingItem` are now deprecated names of the shared
  `KiteRole` and `KiteReadingItem`, and `epubType` of `sourceType`. Code that
  uses the old names still compiles, and a library built against the old
  classes needs a rebuild (#208).

- `KitePage.drawsHostFontText` lets a page say that it draws text in a host
  font. `KitePageRasterizer.rasterizeOffMain` then renders the page on Main at
  once, and a page that drew such text renders there at once the next time.
  Such a page was drawn in full off Main first, and that bitmap was thrown
  away. An EPUB page answers from its layout, so a book without fonts of its
  own renders each page once, not twice (#131).

- `KiteDocLayout.Spread` pairs pages as the document declares: an EPUB's
  page-spread properties and `rendition:spread`, and a PDF's `/PageLayout` of
  TwoPageRight or TwoColumnRight. A document that declares nothing pairs as
  before (#37).
- An EPUB that mixes fixed-layout and reflowable chapters lays out each chapter
  its own way. `EpubDocument.isFixedLayout` is true only when every chapter is
  fixed (#37).

- A `PdfDocument` whose `/Count` declares more than 200 pages reports its one
  chapter as not ready until `prepareChapter(0)` builds the page list, and
  `isComplete` is false until then. `KiteDocView` builds the list off the main
  thread and shows `chapterPlaceholder` meanwhile, where the first frame built
  every page object (#387).
- `KiteSelectionMenu` places itself above the selection, or below it when there
  is no room above. Its `alignment` is now nullable, and null is the default; pass
  an alignment to pin the menu as before. A long press on a page without text no
  longer stops the page from panning (#408).
- `EpubPage`, `XpsPage` and `SvgPage` stop a render once its `KiteCancellation`
  reads true: a book page between two lines or boxes, an XPS or SVG page before
  its next element. They drew the whole page before (#370).
- `KiteDocView` turns the page for a PDF link that names NextPage, PrevPage,
  FirstPage or LastPage, and runs a script link in its `scripts` handler, once
  `onLinkTap` lets the link go. Both only went to `onLinkTap` before. A link to a place on a page
  (`/XYZ`, `/FitH`, `/FitBH`, `/FitR`) brings that place to the top of the
  viewport at the reader's zoom. A vertical `Continuous` strip scrolls there, and
  a horizontal strip or a pager pans across the page as far as the page lets it
  (#433).
- On the desktop and the web, Ctrl or Cmd with the wheel zooms `KiteDocView`, and
  the page keys and Ctrl or Cmd with plus, minus and 0 work once a press gives the
  view the focus. A mouse press and drag on text selects at once (#411).
- The pan of a zoomed page goes on after a quick release and slows down, and in
  `Paged` and `Spread` a drag past the edge of a zoomed page turns it (#410).
- `KiteDocViewState.selectionBounds` gives the box of the selection in viewport
  pixels (#408).
- A screen reader finds each page, the page buttons, the thumbnails, the colours
  of the selection menu and the input of a form field by name. `KiteViewerStrings`
  and `LocalKiteViewerStrings` let a host translate the names (#427).
- EPUB books follow the manifest fallback chain: a spine item that is not XHTML or
  SVG shows its fallback document, and an image that does not decode draws its
  fallback. An `epub:switch` shows one branch, where it painted all of them (#27).
- EPUB `<video>` and `<audio>` elements keep a box, painted with the poster or a
  placeholder. `EpubPage.media` lists them with their sources and flags, and
  `EpubDocument.resource` and `resourceType` read the book's files for a player
  (#29).

## [0.11.0] - 2026-09-25

This release adds `kitepdf-xps` for XPS and OpenXPS, runs the JavaScript inside
PDF forms, and shapes complex scripts in EPUB the way HarfBuzz does. It closes
156 issues. Most of them are rendering, font and colour bugs that a comparison of
pages with MuPDF and PDFium found. Some API changes break source compatibility
with 0.10.0. The Changed section lists them.

### Added

- `KiteDocView.onHighlightTap`, `KiteDocViewState.highlightAt`, and optional
  `KiteHighlight.id`: hosts can open edit/delete controls when a saved mark is tapped.
  Hit testing follows painted quads through zoom and pan, prefers the topmost mark,
  and excludes transient search hits. Returning false preserves normal link/page taps.
- `KiteDocLayout.Continuous.contentPadding` provides scrollable clearance for floating
  reader controls without cutting the document viewport off at the system safe area.
- `KiteDocView.onEpubReferenceTap` receives a tapped EPUB reference to a note, a
  glossary entry or a bibliography entry before the viewer scrolls to it. A host can
  show the note in place with `EpubDocument.linkTarget` and keep the reader on the
  page (#277).

### Changed

- Breaking: `PdfScriptRunner.onAlert` takes a `PdfScriptAlert` and returns the
  number of the button that the reader pressed. The new `formState` and `policy`
  parameters come right after `document`, so pass the other arguments by name (#234).
- Breaking: `KiteShading.FlatQuad` is removed. `KiteShading.PatchMesh.quads` is
  replaced by `patches` and `colorTable` (#196).
- Breaking: `PdfAnnotation` has a new `additionalActions` parameter before `raw`.
  Pass `raw` by name (#238).
- Breaking: `KiteDocFormat` has a new `Xps` value. A `when` over it without an
  `else` branch must handle `Xps` (#205).
- A `KiteCanvas` wrapper that delegates with `by` must override both overloads of
  `drawImage` and of `applySoftMask`. The renderer calls the new overloads for an
  image with a blend mode other than Normal and for a soft mask with a transfer
  function (#113, #68).
- `ExtGState`, `GraphicsState`, `SoftMask.MaskGroup`, `RecordingCanvas.Call.Image`,
  `PageRenderer`, `KiteJsScriptEngine`, `KiteDocView`, `KiteDocLayout.Continuous`,
  `KiteHighlight` and `KiteRenderSpec` have new parameters with default values.
  They are source compatible with 0.10.0, but not binary compatible.
- Compose Multiplatform 1.12.1 and Ktor 3.6.0. The build uses AGP 9.4.1,
  Gradle 9.8.0 and Dokka 2.3.0-Beta.

### Fixed

- A link or a fragment that names an image's `id` finds the image's page in an
  EPUB. The id was never an anchor, so the link went to the chapter start (#36).
- Viewer tap handlers now use current host callbacks after recomposition, so annotation
  actions do not retain the state from before a mark was created or edited.

### XPS and issue fixes

- Added the `kitepdf-xps` XPS/OpenXPS handler with OPC package discovery,
  fixed pages, paths, glyphs, obfuscated fonts, brushes and resource dictionaries.
  The umbrella opener recognizes XPS before the CBZ fallback. The module is
  unreleased; its documentation lists rendering and conformance limits (#205).
- Added lazy ComicInfo.xml metadata and page bookmarks for CBZ archives (#206).
- Added `KiteScrollPosition` and continuous viewport-offset save/restore in both
  scroll axes, including reopening and right-to-left layout direction (#251).
- EPUB font stacks try later embedded families before their generic fallback
  (#104). Underlines, strikethroughs and inline backgrounds paint across styled
  spaces and line wrapping (#103, #168).
- SVG percentage geometry resolves against the nearest viewport, including
  nested SVGs and viewBox user coordinates (#177).
- Android repeats odd-length PDF dash arrays before passing them to the native
  path effect (#105). Inline images resolve scoped colour-space resources and
  retain exact sample boundaries (#114). View usage rules hide print-only PDF
  layers in the default display configuration (#57).
- AWT soft masks preserve the existing backdrop and work on RGB destinations
  while retaining per-paint blend modes (#78, #80). Mask colours no longer
  paint over the page on AWT; the other backend work in #79 remains open.
- CI pins a colour-managed MuPDF oracle instead of using distribution packages
  whose colour configuration changes the differential result (#223).
- Platform documentation separates declared targets from tests, compile checks
  and targets with no CI verification (#193).
- Two generated EPUB sweep fixtures cover inline decorations and backgrounds,
  adding one page each without changing the existing fixture bytes.

### Additional reader fixes

- SVG embedded stylesheets support type, class, ID, universal and compound
  selectors with specificity, source order, inline styles and `!important`.
  Unsupported selectors and at-rules are skipped without leaking styles (#89).
- EPUB images stay upright in vertical writing and keep CSS width/height in
  physical axes. Block and inline `object-fit: cover` images crop to their
  frames in horizontal and vertical writing (#100, #170).
- Matrix scalar coordinate methods remove per-point `Pair` and boxed-number
  allocations from all six canvas backends, retaining `transformPoint` for
  existing callers (#185).
- `KiteCanvasDecorator` exposes the page paint pass through both viewer render
  specs and the public rasterizer. Replacing a decorator invalidates cached
  pixels; system-font retries use fresh wrappers (#132).
- Two additional EPUB sweep fixtures add one page each. All 26 existing books
  retain their page counts.

### Follow-up fixes

- A reference to a missing object no longer fails every page of a PDF with
  layers. Optional content reads it as null and hides nothing (#252).
- An inline image whose computed length does not end at `EI` no longer drops
  the rest of the page. Text extraction, the editor and redaction split inline
  images where the renderer does (#254, #266).
- The Deflate oracle test reads the CI oracle through `MUTOOL`, and reports
  skipped instead of passed when the oracle is absent (#260).
- AWT soft masks composite the masked content as one layer. Masked pages
  render faster than before #78, one blend mode survives the mask, and mixed
  blend modes keep the exact backdrop path (#256).
- An AWT soft mask whose `/BBox` cannot be read covers the page instead of
  erasing the content, and a mask past the raster budget applies at a lower
  resolution instead of being skipped (#255, #264).
- AWT blend modes work on RGB surfaces (#272).
- Inherited page boxes, resources and rotation, form and appearance geometry,
  annotation and widget rectangles, article beads and Type 3 font matrices may
  be indirect objects. A reference to a missing object reads as absent (#273).
- `CssValues.alpha` reads the alpha of a CSS colour. EPUB backgrounds keep
  their alpha, and a transparent one paints nothing. A forced reader text colour
  removes author backgrounds, and the Sepia theme keeps light fills light (#253).
- EPUB `system-ui` and the `ui-*` font families resolve to their generic face,
  and `font-family: inherit` keeps the parent's family (#257).
- A space between two inline elements no longer grows the line, and copied text
  keeps it (#259). An inline image in `vertical-lr` text sits in its own column
  (#261).
- Underlines and line-throughs skip inline blocks, floats and positioned boxes,
  and keep the colour and thickness of the element that draws them. EPUB reads
  `text-decoration-color` (#265, #271).
- An SVG `<image>` with an auto, empty or unreadable width or height takes its
  intrinsic size or ratio (#263). Clip path content inherits style from the clip
  path's own ancestors, not from the element that uses the clip (#269).
- XPS text with a gradient or image fill and a missing font paints in one colour
  of the brush instead of disappearing (#267). XPS clips leave out figures that
  are marked as unfilled (#268).
- CI uploads the XPS raster test output when that test fails (#270).
- The continuous viewer keeps the centre page as the reading position when it
  leaves the screen, and a start page past the end opens at the last page (#258,
  #262).

### More fixes

- SVG text reads its `x`, `y`, `dx`, `dy` and `rotate` lists per character, and
  `text-anchor` aligns each text chunk as one piece across its `<tspan>`s
  (#181).
- An image whose soft mask has a `/Matte` colour has that preblend undone, so its
  edges lose the matte-coloured fringe. `KiteImageData.softMaskMatte` carries
  the colour (#159).
- Text notes, file attachments, carets, stamps and free text annotations with no
  appearance stream get one: the note or attachment icon, the caret, the stamp
  name in a frame, and the free text in its `/DA` font and colour (#164).
- A shading pattern follows the space of the stream that paints it, so a pattern
  inside a form moves with the form, and the painted path clips it under the
  current matrix (#93). An uncoloured tiling pattern paints in the colour given
  with its name, and its cell cannot set a colour of its own (#94).
- Stroked and clipping text in a font without an embedded program uses the
  outlines of the host face on AWT, Skia, Compose and Android 14 or later. The
  new `KiteCanvas.hostGlyphOutline` supplies them. A canvas without host
  outlines fills stroked text in the stroke colour instead of drawing nothing
  (#85).
- Search and selection find text that fills nothing: invisible text such as an
  OCR layer, outlined and clipping text, and text in a colour that paints
  nothing. Type 3 text reaches the text layer too (#274).
- A block image with a border, padding or background paints them, and the picture
  sits inside them (#101).
- An SVG chapter reads as one image named by its `<title>`, else its `<desc>`, and
  a fixed-layout SVG chapter takes its page size from its `viewBox` (#26).
- An `<svg>` inside an inline element, such as a MathJax equation in a `<span>`,
  flows on the line like an `<img>`, sized by its `width` and `height` in the
  element's own font. An `<svg>` with `display: none` takes no space (#275).
- An `<svg>` written in a chapter loads its `<image>` from the chapter's folder,
  so cover pages in a folder, as Project Gutenberg books have them, draw their
  cover (#276).
- A JPEG keeps the colour space and `/Decode` array of its image, so an inverted,
  spot colour or ICC-tagged JPEG shows its own colours. Eight-bit images in a grey
  space, an ICC matrix profile or CalRGB convert through tables, about twenty times
  faster than before (#72).
- `EpubLink.kind` says whether a link is a note, glossary or bibliography
  reference. `EpubDocument.linkTarget` reads the text, kind and a reflow-safe
  bookmark of the element a link points at, so a reader can show a footnote in
  place (#227).
- Redaction finds text where the renderer draws it. Text could survive a region
  drawn over it when the page carried the font size in the text matrix, set
  leading or spacing before a text object, raised text with `Ts`, used a Type 3
  font or a font missing from the resources, or drew a form that inherits its
  font (#278).
- Vertical CJK text in a PDF, drawn with a Type 0 font in writing mode 1 such
  as `Identity-V`, stands in columns instead of one row across the page. Text
  extraction, search and redaction follow the columns. `PdfFont.isVertical` and
  `PdfFont.verticalMetrics` expose the writing mode and the `/W2` metrics (#124).
- An embedded Type 1 font keeps every glyph. The glyph count after `/CharStrings`
  was read as the length of a glyph program, so the first glyphs of the font drew
  nothing (#279).
- A CFF or Type 1 font draws at the size its own `FontMatrix` gives. A font of
  2048 units per em drew about twice too large (#140).
- A Type 0 font over a CID-keyed CFF program finds each glyph through the charset
  of the program (ISO 32000-1, 9.7.4.2). Text in such a font drew the wrong glyphs
  or fell back to a system font. This hit most CJK subset fonts and every OpenType
  CFF font that `PdfBuilder` embeds (#280).
- `PdfBuilder` embeds an OpenType CFF font at its true size when the font is not
  1000 units per em. `CffSubsetter.subset` takes the units per em in a new
  `unitsPerEm` parameter and writes them into the `FontMatrix` of the subset (#281).
- A font embedded as a whole OpenType file (`/FontFile3` with `/Subtype /OpenType`)
  draws from its own CFF or TrueType outlines instead of a system font. An OpenType
  CFF font without a `FontMatrix` takes its units per em from its `head` table, as in
  FreeType (#282).
- An SVG shape filled with a gradient shows the gradient inside the shape. The
  shape was transformed twice, so the gradient painted far from the shape, or off
  the page, and the shape stayed empty (#283).
- Axial and radial shadings keep their shape under a non-uniform or skewed
  transformation on every backend. A stretched radial shading drew circles instead
  of ellipses, and a skewed axial shading drew its bands at the wrong angle (#69).
- A radial shading keeps its start circle on AWT, Compose and Android. The
  highlight of a sphere or a button no longer turns into a plain fade around one
  centre. Android draws both circles from API 31 on; below that, only circles that
  share a centre draw exactly (#71).
- Compose, Android, CoreGraphics and Canvas2D honour the `/Extend` flags of axial
  and radial shadings. A gradient that the document confines to a band or a ring
  flooded the whole clip region (#70).
- Text filled in a pattern colour shows the pattern inside its glyphs. A title
  filled with a gradient drew as flat black type (#88).
- Mesh shadings (free-form, lattice, Coons and tensor) no longer show a grid of
  pale lines between their cells. Opaque cells now overlap by about half a device
  pixel, as the cells of a function shading already did (#126).
- A stroke in a pattern colour paints the pattern inside the stroke. A closed
  path was filled instead, an open line painted nothing, and stroked text used
  the fallback colour. The new `KitePath.strokeOutline` builds the area that a
  stroke paints, with its width, dashes, caps and joins (#284).
- SVG gradients honour `spreadMethod`, `stop-opacity` and the alpha of a stop
  colour, and a gradient stroke shows the gradient along the stroke instead of
  one flat colour. XPS gradient brushes honour `SpreadMethod`. The new
  `KiteShading.spreadOver` repeats or mirrors an axial or radial shading over a
  region (#179, #180, #286, #287).
- Every canvas samples an image the same way, by MuPDF's rules. An image drawn
  smaller than its pixels is averaged down first, so thin lines in a scanned page
  fade to grey instead of dropping out. An image enlarged more than twice keeps
  hard pixel edges unless its `/Interpolate` entry is true, and Compose no longer
  blurs it. Images from EPUB, SVG, XPS and CBZ files stay smooth, as in a browser.
  The new `imageSampling` holds the rules (#122, #123).
- A PDF keeps at most 32 MB of decoded images for reuse, and drops the image used
  least recently first. Before, it kept every image it had drawn, so a 40-page
  photo book held 230 MB, enough to run an Android app out of memory. Set
  `PdfDocument.imageCacheBudgetBytes` to change the budget, and call the now public
  `dropDecodedImageCache` when the app runs low on memory (#116).
- An image drawn many times on a page, such as a tiled background, a watermark or a
  row of icons, converts to a platform bitmap once instead of once per draw. On AWT,
  a page that stamps one image 32 times renders in 1.9 ms instead of 25 ms. Each
  canvas keeps at most 16 MB of these bitmaps (#117).
- AWT applies the constant alpha and blend mode of a transparency group once, to
  the whole group. The first paint in a group replaced the group's settings, so a
  half-transparent logo or shadow drew fully opaque and a Multiply group drew as
  a normal paint (#77).
- Text in a font that the document does not embed lands where the document puts
  it on Skia and Compose. Skia drew each run with the widths of the host face, so
  a line laid out to a fixed width ended far short of its place. Compose ignored
  character and word spacing (#121).
- A soft mask on CoreGraphics and Android gates the content by the alpha or the
  luminosity of its group. On CoreGraphics the group painted onto the page in its
  own colours, so a mask drawn in blue turned the masked artwork blue. Android read
  a luminosity mask as an alpha mask (#79).
- Canvas2D composites a transparency group once, with its alpha and blend mode, and
  gates a soft mask by the alpha or the luminosity of its group. Before, shapes that
  overlap in a translucent group drew darker where they overlap, and a Multiply group
  drew as a normal paint. A soft mask painted its own colours onto the page (#77, #161).
- EPUB tables with `border-collapse: collapse` resolve each shared border by the
  rules of CSS 2.1. A `hidden` border hides the edge, the wider border wins, and the
  style decides between equal widths. The table's own border joins the collapse
  instead of painting next to the outer cell borders, and a collapsed table has no
  padding (#210).
- A stroke under a matrix that scales x and y differently has an elliptical pen on
  every canvas, as ISO 32000-1, 8.4.3.2 requires. Before, each canvas drew a round
  pen of the mean scale, so a chart stretched to fit drew its vertical lines too thin
  and its horizontal lines too thick. Dash lengths now stretch with the matrix too.
  The new `strokePen` and `KiteMatrix.keepsCircles` hold the rule (#108).
- `onPageRendered` fires once for each fresh page bitmap. It could fire twice for one
  bitmap when the raster finished just as the viewer started to watch for it, which
  happens more often on a busy machine (#229).
- Images on CoreGraphics stand the same way as on the other canvases. Each image
  drew upside down, because the canvas flipped it for a y-down bitmap while
  CoreGraphics already draws the first row at the top of the image (#289).
- An image paints with the blend mode of the graphics state on every canvas, as
  ISO 32000-1, 11.3.5 requires. Before, an image under Multiply drew as a normal
  paint and hid what was under it. A new `KiteCanvas.drawImage` overload carries
  the blend mode. A canvas that does not override it paints the image alone in
  an isolated group with that blend mode (#113). The renderer calls the new
  overload only for an image with a blend mode other than Normal, so a canvas
  wrapper that overrides only the old overload still sees each Normal image (#290).
- `ApplePdfRasterizer.renderToPngData` returns a PNG with the page the right way up.
  It threw on every call, because it cast Objective-C objects to Core Foundation
  pointers, which Kotlin/Native checks at run time. It also drew the page upside
  down (#288).
- A soft mask reads its /BC backdrop colour and its /TR transfer function, as
  ISO 32000-1, 11.6.5.2 requires. A luminosity mask with a white backdrop hid the
  content outside its group instead of showing it, and an inverting transfer
  function swapped the parts that show and the parts that hide. A mask dictionary
  given as an indirect object was ignored. A new `KiteCanvas.applySoftMask`
  overload takes the transfer function as a `KiteMaskTransfer` table. Compose and
  Android apply it as the straight line closest to the table, which is exact for
  an inverter (#68).
- An image whose `/Mask` is a grey image of more than 1 bit per sample, without the
  stencil flag, is masked by it. Its grey levels become alpha, as in MuPDF. Before,
  the image painted unmasked. ISO 32000-1, 8.9.6 requires the flag, so the file is
  out of spec, and a 1-bit mask without the flag still reads as a stencil (#160).
- A page's DefaultGray, DefaultRGB and DefaultCMYK colour spaces replace the device
  spaces that its content selects, as ISO 32000-1, 8.6.5.6 requires. This covers
  `g`, `rg`, `k`, `cs`, images and shadings. Before, a calibrated document drew its
  device colours uncalibrated. The defaults of a form XObject come from its own
  resources, as the clause says. MuPDF also lets a form inherit the page's (#150).
- Each published module keeps a dump of its public API in its `api/` directory, and
  CI fails when the code and the dump differ. An API change now shows up as a diff
  in review (#202).
- Every backend gives a thin stroke the same weight. A line width of 0 is one device
  pixel, as ISO 32000-1, 8.4.3.2 requires. Any other line is at least a fifth of a
  pixel, as in MuPDF. Before, Skia and Compose drew every thin line one pixel wide,
  so an ECG grid of 0.15-unit lines turned black. AWT, Android, CoreGraphics and
  Canvas2D drew a zero-width line at a tenth of a pixel. `hairlineWidthPx` in the
  Compose viewer is now the width of a zero-width stroke, still 1 by default
  (#109, #110).
- An SVG `stroke-width` of 0 paints no stroke, as SVG 1.1, 11.4 requires. Before, it
  drew a thin outline (#292).
- Mesh shadings match MuPDF to within a few colour levels. Free-form and lattice
  meshes blend their vertex colours at every pixel, where each cell had one flat
  colour. Coons and tensor patches follow their curved surface, and a tensor patch
  uses its four interior points, which were read and then dropped. Each mesh draws
  as one image, so a translucent mesh has no darker seams where cells overlap. A
  mesh with a `/Function` blends the parametric value and then looks it up, as
  ISO 32000-1, 8.7.4.5.5 requires. `KiteShading.PatchMesh` holds `MeshPatch`
  control points in place of `FlatQuad` cells (#196).
- AWT anti-aliases the edges of a clip path, as MuPDF, Skia and Compose do. A
  gradient, an image, a mesh or a pattern stroke inside a curved clip had jagged
  edges, and so did text in a clipping render mode. A rectangular clip keeps every
  whole pixel that it touches, as in MuPDF (#285).
- The lexer reads a real number and an operator without building a String. On a
  dense page of 140,000 operators, a content stream parses in 21 ms instead of 28 ms
  and allocates 30 MB instead of 87 MB. On Kotlin/Wasm a real is now the nearest
  double: the String parse there can be one unit off in the last place (#119).
- The content stream parser lexes each token once. It lexed each operand twice, and
  an integer up to four times. On the same page, a content stream parses in 14 ms
  instead of 21 ms and allocates 24 MB instead of 30 MB. Arrays and dictionaries in
  the document body also stop lexing tokens twice. An integer operand is always a
  number, and a dictionary operand is never a stream, as ISO 32000-1, 7.8.2
  requires (#293).
- Text in one of the standard 14 fonts that a PDF does not embed, such as
  Helvetica, Times or Courier, draws from real outlines. KitePDF bundles the URW
  fonts that MuPDF uses, which have the metrics of the Adobe originals. Before,
  a system font drew the glyphs at the standard widths, so letters crowded or
  left gaps. Names that stand for a standard font, such as `Arial,Bold` or
  `Times,Italic`, find it too. The bundle adds about 500 KB. `PdfFont.hasOutlines`
  tells whether a font draws from outlines, embedded or bundled. The
  DifferentialTest mean falls from 0.0029 to 0.0017 (#298).
- Accented letters and many symbols in an embedded Type1C font draw again. The
  table of CFF standard strings stopped at `germandbls`, so é, ü, ©, ° and every
  other glyph from SID 150 up had no name (#303).
- An image drawn without rotation, or turned by a multiple of 90 degrees, covers
  every pixel it touches, as in MuPDF: its edges move outwards onto whole pixels
  before it is drawn. On AWT, an edge pixel was filled only when the image
  covered its centre, so image edges and scaled images sampled differently from
  MuPDF. Every canvas now applies `gridFitImage`. Three image fixtures match
  MuPDF to the pixel, and the DifferentialTest mean falls from 0.0017 to 0.0016
  (#300, #301).
- DeviceCMYK converts to the colours that PDFium and MuPDF draw. KitePDF used
  the polynomial of pdf.js, which was 5 to 10 times further from both engines
  than they are from each other. It now uses PDFium's table, which approximates
  the Adobe conversion from US Web Coated (SWOP) to sRGB. The initial colour of
  DeviceCMYK, black ink alone, is now the converted colour instead of pure black.
  The DifferentialTest mean falls from 0.0016 to 0.0010 (#299).
- ZapfDingbats codes from 128 up draw the right symbols. The built-in encoding put
  the bracket ornaments of codes 128 to 141 at code 161, so 121 codes named the
  wrong glyph (#304).
- Text extraction returns ZapfDingbats symbols, such as ✔ and ♠, through Adobe's
  ZapfDingbats glyph list. Before, it returned the raw byte (#305).
- On AWT, text renders about three times faster. Each glyph is filled once for
  each size, subpixel position and colour, and copied after that, as MuPDF and
  PDFium do. Glyphs also snap to MuPDF's subpixel grid, so a line of text sits on
  one pixel row. The DifferentialTest mean falls from 0.0010 to 0.0007 (#306).
- Every backend honours whether a transparency group is isolated, when a paint
  inside blends in a mode other than Normal. An isolated group blends against a
  transparent backdrop, and a non-isolated group against the page. AWT and
  Canvas2D painted every such group straight onto the page, and Skia, Compose,
  Android and CoreGraphics isolated every group (ISO 32000-1, 11.4.5, #125).
- A knockout group draws as ISO 32000-1, 11.4.6 describes: where two of its paints
  overlap, the later paint replaces the earlier one instead of compositing over it.
  No backend read the knockout flag before (#125).
- A non-isolated group with an alpha below 1 blends its paints with the page, and
  then mixes the result with the page by that alpha. Before, its paints blended
  against a transparent backdrop. Android and CoreGraphics cannot start a layer
  from the page, so there the group keeps the old result. #308 lists this and two
  rarer cases that are still approximate (#125).
- Every predefined CJK CMap of ISO 32000-1, Table 118 now maps codes to the right
  CIDs. The Unicode-keyed CMaps, such as UniJIS-UCS2-H and UniGB-UTF16-H, fell back
  to CID = code, so an embedded font drew the wrong glyphs. All CMap tables now use
  a compact encoding: with the new ones they take 212 KB, against 157 KB before
  (#198).
- Text in a CJK font that is not embedded and has no ToUnicode map draws and
  extracts. The text comes from the code of a Unicode-keyed CMap, or from the CID
  through Adobe's CID-to-Unicode table of the font's collection, as ISO 32000-1,
  9.10.2 describes. Before, such text drew nothing and extracted as U+FFFD. The
  four tables add 148 KB (#309).
- A page drawn again, at another zoom or after a scroll back, no longer parses its
  content again. `PdfDocument` keeps parsed content up to
  `operationCacheBudgetBytes`, 16 MB by default, and `dropOperationCache` frees it.
  A form XObject drawn many times, and a Type 3 glyph, now parse once instead of
  on every draw. On a dense magazine page of 113,000 operators, a render again on
  AWT takes 5 to 8 ms less, and the part before rasterization falls from 13 ms to
  2.5 ms (#118).
- Fills, strokes and glyphs no longer build a new path object for each paint. AWT,
  Compose and Android reuse one path per canvas, and size a new one from its
  segments. Skia reuses one path builder and frees each path once it is drawn.
  Canvas 2D draws into the context's own path, as CoreGraphics already did. A
  clip still keeps a path of its own. On the dense magazine page, a render at
  scale 2 on AWT allocates 16 MB instead of 22 to 25 MB (#130).
- An ICC profile made of lookup tables, which most CMYK press profiles are, now
  converts colours through its tables instead of the device fallback. KitePDF reads
  the `mft1`, `mft2` and `mAB ` tables, with the relative colorimetric intent and
  black point compensation, and interpolates as Little CMS does, as MuPDF converts
  them. A CMYK profile is read for the first time. Through Apple's Generic CMYK
  profile and MuPDF's own CMYK profile, twelve swatches match mutool within one
  level. D50 white now converts to exact sRGB white, which it missed by 0.04 percent
  in blue (#200).
- TrueType collections (`.ttc`) and CFF2 fonts are read. A collection gives its
  first face, or any face through `TrueTypeFont.parse(bytes, faceIndex)`, and
  `TrueTypeFont.faceCount` counts them. A CFF2 program, the outlines of an OpenType
  variable font, draws at its default instance. `EmbeddedFont.load` embeds a face
  of a collection as a font of its own, chosen with `faceIndex`. Before, a
  collection or a CFF2 font fell back to a substitute face, and the writer refused
  a collection (#199).
- A page render can be cancelled. `KitePage.renderTo` takes a `KiteCancellation`,
  which the PDF renderer reads every 32 operators; once it reads true, the page
  paints nothing more and returns with every clip and group closed. In the Compose
  viewer, cancelling the coroutine of `rasterizeOffMain` now stops a page and throws
  a `CancellationException`, so a page the reader scrolled past stops rendering
  instead of running to the end (#188).
- ICC colours convert through the rendering intent the document names: the `ri`
  operator, `/RI` in an extended graphics state, and the `/Intent` of an image. A
  lookup-table profile reads the table of that intent and compensates its black
  point, and the absolute colorimetric intent keeps the colour of the paper, as
  Little CMS converts them for MuPDF. `/UseBlackPtComp` turns the compensation on
  and off. A colour set before `ri` converts again, so the later intent paints it.
  Before, every paint used the relative colorimetric intent. On seven test pages,
  most of them in a press profile with a table per intent, all 68 swatches match
  mutool within one level. Overprint is still ignored (#201).
- An RGB lookup-table profile interpolates on a grid of 17 points a side, the grid
  MuPDF asks Little CMS for, instead of 33. The page of RGB swatches scores 0.00010
  against mutool instead of 0.00047 (#201).
- A CMYK output intent converts DeviceCMYK. The catalog of a PDF/X file names the
  profile of its press as its output intent, and DeviceCMYK now converts through that
  profile wherever the resources name no `/DefaultCMYK`, as MuPDF does. Before,
  DeviceCMYK always converted through a table for U.S. Web Coated (SWOP), so the
  black of a press profile measured #231f20 where mutool draws #111111. MuPDF also
  proofs RGB and grey content through the press, and KitePDF does not (#312).
- A grey ICC profile maps full grey to white, whatever its white point tag says.
  With a D65 tag, full grey drew as #ebffff and mid grey as #768295, where mutool
  draws #ffffff and #808080 (#311).
- Devanagari and Bengali text shapes: each syllable is reordered around its features,
  as HarfBuzz's Indic shaper does. The base consonant is found, a leading Ra and virama
  becomes a reph, consonants before the base take half forms, and a pre-base matra moves
  before them. Joiners are hidden, and a lone matra gets a dotted circle. Before, a
  Hindi word such as हिन्दी drew its i matra after the consonant and no conjuncts.
  Against `hb-shape`, all 60 test words in the two scripts give the same glyphs (#211).
- Gurmukhi, Gujarati, Oriya, Tamil, Telugu, Kannada and Malayalam text shapes. Each
  script places its reph and its matras as HarfBuzz's Indic shaper places them, and a
  Ra after a virama that the font forms into a pre-base shape moves before the base, as
  Malayalam needs. A font with only the old script tags, such as `deva`, shapes by the
  old specification. A font with no tag for the script that falls back to `DFLT` or
  `latn` is not reordered, as in HarfBuzz. The shaper also follows HarfBuzz 14.4 more
  closely in all nine scripts. It reads the category and position of each character
  from HarfBuzz's table for Unicode 17, and it splits syllables by the longest match. A
  vowel sequence that would draw like another vowel, such as अ and the aa matra, gets a
  dotted circle. Characters decompose and compose as HarfBuzz normalizes them: Bengali
  Rra stays whole, and Na with a nukta composes into Nnna when the font has it. A danda
  or a Vedic sign no longer decides the script of a word.
  GSUB matching passes over ZWJ, ZWNJ and the other default ignorable characters where
  HarfBuzz does, and the Hangul fillers draw instead of hiding. Against `hb-shape`, all
  208 test words and 3,575 random Indic words give the same glyphs (#211).
- Arabic and Syriac letters take the joining forms Unicode gives them. The joining types
  of U+0600 to U+08FF come from ArabicShaping.txt of Unicode 17, and a format character,
  such as a right-to-left mark, is transparent. Before, a hamza joined the letter before
  it, so the yeh of شيء drew in its medial form, and a direction mark broke the join
  between two letters. Syriac letters now join, and Alaph takes its fin2, fin3 and med2
  forms, as HarfBuzz's Arabic shaper gives them (#315).
- The marks of Syriac and of the Arabic extended blocks sort by their combining class,
  and the Arabic modifier marks of UTR #53, such as hamza below and small high seen, go
  first among the marks of their class, as HarfBuzz orders them. Against `hb-shape`,
  1,500 random Arabic, Urdu and Syriac words give the same glyphs (#318).
- A letter with combining marks draws with the glyph the font has for the whole letter,
  as HarfBuzz composes them. Before GSUB, a character decomposes when the font has no
  glyph for it or when marks follow it, the marks go into canonical order, and a mark
  composes with the letter before it when the font has a glyph for the result. So t
  with a combining diaeresis draws as ẗ, and alef with hamza above as أ. The data
  covers the Basic Multilingual Plane of Unicode 17, and the combining classes now cover
  every mark in it. Against `hb-shape`, 1,951 random Latin, Greek, Cyrillic and Hebrew
  words with marks give the same glyphs (#316).
- Thai and Lao sara am splits into nikhahit and sara aa, and the nikhahit moves back over
  the tone marks before it, as HarfBuzz and Uniscribe order them. The marks of a word now
  go into canonical order inside the shaper, after that step, instead of before shaping
  starts, as in HarfBuzz. So the text of the page keeps the order of the book. Against
  `hb-shape`, 985 random Thai and Lao words with marks give the same glyphs (#317).
- Khmer text shapes as HarfBuzz's Khmer shaper shapes it. A coeng and Ro move before the
  base and take `pref`, a pre-base vowel moves to the start of the syllable, a split vowel
  decomposes into U+17C1 and itself, and a broken syllable gets a dotted circle. Against
  `hb-shape`, 12 Khmer words and 798 random Khmer words give the same glyphs (#317).
- Myanmar text shapes as HarfBuzz's Myanmar shaper shapes it. A kinzi goes after the base,
  a medial Ra and a pre-base vowel go before it, and `rphf`, `pref`, `blwf` and `pstf` apply
  one at a time. A font made only for the `mymr` tag from before the Myanmar shaping spec
  keeps the default features, as in HarfBuzz. A dotted circle that a shaper inserts now
  has no glyph class until a lookup replaces it, as in HarfBuzz, so a lookup that passes
  over base glyphs stops at it. Against `hb-shape`, 10 Myanmar words and 799 random
  Myanmar words give the same glyphs (#317).
- Sinhala, Tibetan and the other scripts that HarfBuzz shapes with its Universal Shaping
  Engine shape as it does, for the Basic Multilingual Plane: Mongolian, Tagalog, Hanunoo,
  Buhid, Tagbanwa, Limbu, Tai Le, Buginese, Tai Tham, Balinese, Sundanese, Batak, Lepcha,
  Syloti Nagri, Phags-pa, Saurashtra, Kayah Li, Rejang, Javanese, Cham, Tai Viet, Meetei
  Mayek, Tifinagh, N'Ko and Mandaic. A repha moves after the base, a pre-base vowel moves
  before it, a broken cluster gets a dotted circle, and a joining script takes its joining
  forms. A font without GSUB now has its text reordered too, as in HarfBuzz. A ligature no
  longer joins marks that attach to different components of an earlier ligature, because
  the components of a ligature are now tracked as HarfBuzz tracks them. Against `hb-shape`,
  17 Sinhala and Tibetan words and 5,347 random words in 27 fonts give the same glyphs (#317).
- A character outside the Basic Multilingual Plane, such as a mathematical letter, a CJK
  Extension B ideograph or a letter of Adlam or Brahmi, is one character to the layout. It
  draws the glyph that the font gives it, where it drew two missing glyphs before, and its
  text on the page is the whole character. The shapers reach these characters too: the
  Universal Shaping Engine shapes Brahmi, Chakma, Grantha, Adlam and its other scripts
  outside that plane, and the script of each word, its marks, their classes and their
  decompositions come from tables of Unicode 17 for every plane. The ideographs of planes 2
  and 3 and Tangut break between characters, as CJK ideographs do. Against `hb-shape`,
  9,903 random words in 50 fonts of the Universal Shaping Engine and 5,427 random words in
  40 other fonts outside the plane give the same glyphs (#319).
- A bracket or another character with a mirror image, such as `(`, `«` or `≤`, draws as
  its mirror at a right-to-left bidi level when the font has it, as HarfBuzz mirrors it in a
  right-to-left run. The other right-to-left characters take the font's `rtlm` forms, and
  left-to-right characters take its `ltrm` forms, so an Old Hungarian font gives its
  left-to-right glyphs. Against `hb-shape`, 895 random right-to-left words with mirrored
  characters in six fonts give the same glyphs (#321).
- Bidirectional text follows the whole Unicode Bidirectional Algorithm of Unicode 17. Every
  character has its own bidi class, so Syriac, Thaana, N'Ko, Adlam and the other
  right-to-left scripts lay out right to left (#320). Explicit embeddings and isolates,
  nonspacing marks and paired brackets resolve as UAX #9 says, and each paragraph resolves
  as a whole before it breaks into lines. A bracket around right-to-left text in a
  left-to-right sentence keeps its glyph. All 91,707 tests of BidiCharacterTest.txt and all
  770,241 cases of BidiTest.txt pass (#323).
- `text-transform` and synthesized small caps change the case of letters outside the Basic
  Multilingual Plane, such as Adlam, Deseret and Osage, through the simple case mappings of
  Unicode 17. `capitalize` gives the first letter of a word its titlecase, as CSS asks, so
  a digraph such as ǆ becomes ǅ (#322).
- A page paints in the order of CSS 2.1, Appendix E. Lines and block images paint in
  document order, so text after an image paints over it where the two overlap. Positioned
  boxes paint after the flow, in the order of their `z-index`, and a float paints after the
  backgrounds of the flow (#172).
- Text in an embedded font shapes through every GSUB lookup type. Contextual and
  chained contextual substitution, multiple and alternate substitution, and reverse
  chaining now apply along with single and ligature substitution. The lookups run for the script
  of each word, in the stages HarfBuzz uses, and a lookup flag skips the glyphs its
  GDEF class excludes. Combining marks go into the order HarfBuzz normalizes them to.
  Before, a per-glyph table took single and ligature lookups of a few features, so
  Urdu Nastaliq and most contextual forms did not shape. Against `hb-shape`, all 57
  test words in Latin, Greek, Cyrillic, Arabic, Urdu, Hebrew and Thai now give the
  same glyphs. Indic scripts still need their own reordering (#211).
- In a book whose embedded font has ligatures, such as fi and ffi, the text of the
  page keeps every character a ligature draws. Before, a ligature kept only its first
  character, so search, selection and copy saw "fnd ofce" for "find office" (#314).
- The scene tests of the viewer wait for background work, such as a chapter layout
  or a page raster, on the wall clock instead of a count of frames. The count came to
  under four seconds, which a loaded CI runner can need for a twelve-chapter book.
  `IncrementalEpubSceneTest` runs in the default suite again, and its opening test
  waits until the chapter is laid out, not only until its placeholder shows (#294, #213).
- Three scene tests of text selection no longer fail on a loaded machine. A frame
  that ran past the long-press timeout while a test finger was down turned the
  gesture into a long press. The tests now send the first move with no frame after
  the press (#310).
- A finger held still on a selection handle before it drags keeps the selection.
  The long press under the handle reached its timeout and started a new selection
  at the handle, so a pause of half a second lost the words already chosen (#313).
- The differential test checks each page against its own recorded score, not only
  the mean of all pages. A page fails when its mean error, its fraction of changed
  pixels or its largest channel error gets clearly worse. A new fixture fails until
  its score is recorded, and a recorded score moves only in a run with
  `-Dkitepdf.diff.updateBaseline=true` (#195).

## [0.10.0] - 2026-09-13

A Chinese novel still ran a 192 MB Android heap out of memory after 0.9.0,
because each of its 41 chapters parsed its own copy of the book's font. This
release fixes that and more than 80 rendering and layout bugs found by
auditing PDF, SVG and EPUB output. It also adds `kitepdf-javascript`, which
runs the JavaScript inside PDFs.

### Added

- `PdfAnnotation.isInvisible` and `PdfAnnotation.isNoZoom` expose two more
  annotation flags, both of which the renderer now honours.
- `PdfAnnotation.borderStyle` and `borderDash` carry the border style and
  dash from `/BS`, or the dash from the older `/Border` array.
- `ExtGState.dashArray` and `dashPhase` carry a graphics state dictionary's
  `/D`, and `RecordingCanvas.Call.Stroke` records the dash it was given.
- `EpubSettings.hyphenate` turns hyphenation on or off for the whole book,
  whatever its CSS says. Each chapter uses the patterns of its own language,
  and the book itself is not changed.
- `GraphicsState.softMaskCtm` keeps the matrix a soft mask was set under.
- `KiteColorSpace.paintsNothing` is true for a colour space that paints
  nothing, such as a Separation named `/None`.
- `kitepdf-javascript`, a new artifact, runs the JavaScript that PDFs carry
  on KiteJS. `PdfScriptRunner` runs the document-level scripts and
  JavaScript actions under an instruction budget, so a script cannot hang
  the app. It covers the targets KiteJS builds for.
- `KiteScriptEngine` in `kitepdf-core` is the interface the rest of KitePDF
  talks to, so no other module depends on a script engine.
- `PdfPage.renderTo(canvas, deviceCtm, annotations)` draws only the
  annotations a filter accepts. `{ false }` renders the page without its
  markup, for printing, a clean thumbnail, or an editor that redraws its
  annotation layer on its own.

### Changed

- Built with Kotlin 2.4.20. The viewer now depends on Compose Multiplatform
  1.12.0, the stable release, instead of 1.12.0-beta02, and the Skia renderer
  on Skiko 0.150.1, the version that Compose release is built on. An app that
  uses both gets one Skiko, not two.
- `EpubSettings`, `PdfAnnotation`, `ExtGState`, `GraphicsState` and
  `RecordingCanvas.Call.Stroke` gained constructor parameters, and
  `PageRenderer.render` gained one. Source stays compatible, but anything
  compiled against 0.9.0 needs recompiling.

### Fixed

- A book whose chapters each declare the same `@font-face` in their own
  `<style>` block, which is how some converters write embedded fonts, parsed
  that font once per chapter and kept every copy, with its own glyph caches,
  for the life of the book. The layout budget never saw it: on a 41-chapter
  Chinese novel the budget reported 23 MB while the process held 340 MB, and
  a 192 MB Android heap died with `OutOfMemoryError` however small the budget
  was set. A font file is now parsed once per book and shared by every rule
  that names it. The same book now holds 32 MB.
- An embedded TrueType font kept two copies of every glyph it had drawn, the
  boxed points and the path built from them, about 4 KB per glyph for a glyf
  record of 200 bytes. Only the path is kept now.
- An indexed colour set by a colour operator picked the wrong palette entry:
  every index above zero became the last one, and selecting the space painted
  black instead of entry 0.
- An indexed palette over a Lab base, and a Lab image with no `/Decode`, were
  scaled 0 to 1 instead of Lab's own ranges and rendered near black.
- Painting in a Separation named `/None` covered the artwork with opaque
  white. It now paints nothing, as the specification requires.
- Lab, CalGray and CalRGB colours with a D50 white point had a yellow cast.
- An ICC profile that cannot be applied now falls back to the declared
  `/Alternate` space instead of a device space guessed from `/N`.
- A malformed PDF function aborted the whole page. It now degrades, and no
  function can produce a NaN colour.
- The PostScript calculator's `not` was logical only, and a stitching
  function took its output count from its first piece instead of its own
  `/Range`.
- A form, tiling cell, Type 3 glyph or annotation appearance that left a `q`,
  a clip or a marked-content section open leaked it into the rest of the
  page: the clip, the matrix or a hidden layer outlived the stream, and one
  malformed stamp displaced every annotation drawn after it.
- Past 64 nested `q`, every restore consumed a real saved state. The limit
  is now 4096, and saves and restores keep pairing past it.
- Reusing one `PageRenderer` for several pages painted a page black after a
  page with a stray `d1`.
- An unclosed hidden layer in the page content erased every annotation on
  the page, and an annotation on a switched-off layer was drawn anyway.
- A cyclic visibility expression overflowed the stack, a form with partial
  resources showed hidden layer content, and
  `PdfOptionalContent.isVisibleByDefault` disagreed with the renderer for the
  `/Unchanged` base state.
- A checkbox whose `/AS` names a missing state rendered checked, an indirect
  `/F` or `/AS` was ignored, an Invisible vendor annotation was drawn, a
  NoZoom stamp was stretched to its rectangle, and `/CA` was not applied to
  appearance streams.
- A synthesized highlight washed out the text under it and covered the
  bounding box of a rotated quadrilateral instead of the quadrilateral.
- Text in a font missing from the page resources painted nothing. It now
  paints in Helvetica, as other readers do.
- Invisible Type 3 text (render modes 3 and 7) was painted over the page,
  and a Type 3 font with a name for its `/Encoding` drew no glyphs.
- Arial, Times New Roman and Courier New without `/Widths` were measured at a
  flat half em. They now use the matching Standard 14 metrics.
- A pattern colour space with no pattern named painted black, `sh` ignored
  the active soft mask, and a tiling cell that drew past its box flooded the
  whole fill.
- A dash set through a graphics state dictionary drew solid.
- A line cap, join or miter operator with no operand reset the parameter to
  zero, and a curve after a close or a rectangle started from the wrong
  point.
- A zero-length stroke with square caps painted a square, and a move-then-close
  with round caps drew nothing on AWT but a dot on Skia.
- An inline image using the `/I` abbreviation for Indexed painted its raw
  indices as grey.
- Gradients are sampled at 256 stops instead of 32, so a gradient with many
  bands keeps them, and type 4 mesh shadings read their padded vertex
  records correctly.
- A standalone SVG file drew upside down in the viewer.
- An SVG whose viewBox has a different shape from its width and height was
  stretched. It now follows `preserveAspectRatio`, whose default scales
  evenly and centres, so a circle stays a circle. `slice` clips to the
  viewport.
- SVG lengths in `pt`, `pc`, `in`, `cm` and `mm` were read as points, so
  they came out at three quarters of their size, and `em` ignored the font
  size. They now use CSS pixels, 96 to the inch, as SVG requires. The
  file's own width and height follow the same rule, so a drawing that is
  `210mm` wide opens at its real size instead of its viewBox size.
- Dashed SVG strokes drew solid, and round caps and joins drew square. The
  miter limit now starts at 4, the SVG default.
- An SVG shape whose only paint is a gradient stroke drew nothing. It now
  strokes in the middle colour of the gradient.
- SVG text lost the space before a `<tspan>`, so a label read "Helloworld",
  and a `<tspan>` inside another `<tspan>` lost its text.
- An SVG group with `opacity` showed darker seams where its shapes overlap.
  The group is now composited once, as one layer.
- An SVG `<switch>` drew all of its children instead of the first one whose
  conditions pass.
- An SVG clip path made only of `<use>` or `<text>` elements, or with no
  shapes at all, let the content through unclipped, and a clip path in
  `objectBoundingBox` units clipped to almost nothing.
- An SVG `transform` written in a `style` attribute was ignored.
- An EPUB horizontal rule painted nothing, so scene breaks disappeared. It
  now draws a thin line across the column.
- A block image sized with the HTML `width` and `height` attributes drew a
  third too large.
- A fixed-layout page treated CSS pixels as points, so its content drew at
  75 percent of its authored size and drifted off the page art. The page size
  is now in points too: a viewport of 800 by 1200 pixels makes a page of 600
  by 900 points.
- An inline image right after a word, with no space between them, was never
  drawn.
- A block image was always centred. It now starts at the left edge, or the
  right edge in right-to-left text, unless both margins are `auto`, and its
  margins narrow the room it can fill.
- In a right-to-left list the marker stayed at the left edge, far from its
  item.
- An explicit `text-align: left` inside right-to-left text was flipped to
  the right.
- A link wrapped around a block had no clickable area over the block.
- A comic page did not call the canvas page begin and end hooks, unlike every
  other page type.
- A WebP comic page drew nothing and opened at 800 by 1200 whatever its real
  size. Page sizes now come from the WebP and TIFF headers, lossless WebP and
  TIFF images decode wherever an image is read (comics, EPUB and SVG), and a
  comic page that cannot decode shows a grey sheet instead of nothing. Lossy
  WebP still has no decoder.
- A `ReaderTheme` built inline in a composable was a new cache key on every
  recomposition, so the viewer rendered its pages again each time. Themes now
  compare by value.
- `KitePageRasterizer.rasterize` now says in its docs that the page fills the
  bitmap width, and logs a warning when the height does not match the page's
  aspect ratio. The docs of the vectorized render mode now say that it draws
  on the UI thread.
- Clipped text over a gradient or an image got a solid bar in every word gap.
  A space in a font with outlines now adds nothing to a text clip.
- A matrix change inside a clipping text object moved the clip, and stroked
  and clipping text ignored each glyph's own offset.
- A Type 3 glyph was not clipped to the box its `d1` declares.
- A dotted line (`[0 12] 0 d` with round caps) drew as dashes, and a line
  with a zero gap drew dashed, on AWT and Compose.
- On AWT, a clip and a transparency group that did not nest restored each
  other's state, and blending onto a transparent surface blended against
  black.
- A soft mask was applied to each object inside a transparency group instead
  of once to the group, so every overlap came out darker, and a soft mask
  moved with any `cm` after the `gs` that set it.
- Axial and radial shadings painted outside their `/BBox`, a shading
  pattern's `/Background` was never painted, and its own graphics state was
  ignored.
- A tiling pattern fill under a constant alpha or a blend mode painted
  opaque and unblended.
- A soft mask finer than its image was sampled down to the image's grid, so
  soft edges came out blocky. A soft mask stored as JPEG or JPEG 2000, or at
  2, 4 or 16 bits, was dropped and the image painted opaque, and a soft
  mask's `/Decode` was ignored.
- A square, circle, line, polygon or ink annotation without an appearance
  stream drew a 1-point solid line whatever its border said. It now strokes
  at its declared width and dash, and a square or circle stays inside its
  rectangle.
- A nested SVG `<svg>` element ignored its position, size and viewBox.

## [0.9.0] - 2026-09-08

A reader app that opened a normal-length EPUB on Android ran out of memory a
few seconds later and died. This release fixes that, along with the blank
base-14 text on Linux that had been waiting behind it.

### Added

- `EpubSettings.layoutCacheBytes`: a memory budget for laid-out chapters,
  48 MB by default. The chapters the reader has not used for the longest
  drop their pages and lay out again on the next visit; page counts, anchors
  and bookmarks survive the drop.

### Fixed

- Opening a reflowable book laid out every chapter in the background and
  kept all of them, about 165 bytes per character of text, so a
  normal-length novel filled a 192 MB Android heap within seconds and the
  host app died with `OutOfMemoryError`. Laid-out pages now stay within the
  budget above.
- Every visible EPUB page was rasterized again each time a chapter finished
  laying out, and faded in again, because the document handed the viewer a
  new page object per lookup and the viewer keys its bitmap cache on the
  object. On a 40-chapter book the two visible pages were rendered 30 times
  each. A location now answers the same page object for the life of the
  document.
- An `OutOfMemoryError` inside the rasterizer escaped the failure guard,
  which caught only `Exception`, and killed the host app instead of leaving
  the page placeholder in place.
- Each glyph in a laid-out chapter owned its own one-character `String`;
  glyphs for the same character now share one.
- The Skia renderer drew no text at all for a Standard-14 font on a host
  without Helvetica, Times New Roman or Courier New. It asked for those three
  by name, which macOS and Windows carry and a plain Linux box does not, and
  Skia answers a family it cannot find with a font that paints nothing and
  reports no error. A page of base-14 text came out blank on Linux while
  rendering correctly everywhere else. Each family now lists the
  metric-compatible stand-ins other systems ship (Liberation, Nimbus, DejaVu,
  Noto and friends), falls back to any face the host does have, and skips the
  run rather than drawing with a font that cannot paint.

## [0.8.2] - 2026-08-30

The second half of the 0.8.1 story, found by auditing rather than by a report.

### Fixed

- Structured text: the synthesised-space threshold (a quarter of the font
  size) had rescaled with 0.8.0's effective font size the same way the line
  tolerance had. On fonts that pad their em box it grew past real word gaps,
  so dense chart text glued words together (`HIRL(60m)`, `RVR150m`). The
  threshold is now a tenth of the font size, floored at 0.25pt, calibrated
  so that a normal document keeps its exact mutool-matching spacing and the
  0.8.0-regressed chart returns to its 0.7.0 spacing, byte for byte. Both
  the line text and the search/selection path share the rule.

## [0.8.1] - 2026-08-30

One fix, shipped fast because 0.8.0 broke real parsers.

### Fixed

- Structured text: 0.8.0's effective font size silently rescaled the
  line-clustering tolerance from an accidental 0.5pt to half the em box.
  On dense layouts (aeronautical charts, tables) whose fonts pad the em,
  distinct rows packed 1-1.4pt apart merged into one line and their spans
  interleaved in reading order (#23). A line is a shared baseline, so the
  tolerance is now a small slack around it: 5% of the font size, floored at
  0.5pt. This restores 0.7.0's grouping on the reported file exactly, while
  keeping 0.8.0's correct `fontSize` values.

## [0.8.0] - 2026-08-29

Two new formats. Comic archives and SVG each get their own artifact, and
`KiteDoc.open` recognises them the way it already recognised PDF and EPUB, so a
comic reader can pull `kitepdf-cbz` without the EPUB engine coming with it.

Text geometry got a pass as well. A span now reports the size a reader actually
sees rather than the number in the font operator, and character and word
spacing move the pen between glyphs on every backend instead of only at the
start of the next run.

The rest is hardening. Archive reading, remote downloads and page rasterizing
all gained ceilings and fail closed on malformed input, and creating an
encrypted document now demands a real platform random source instead of
quietly accepting a non-cryptographic one.

### Added

- Russian hyphenation patterns (hyph-utf8, contributed by ksokolovskiy in
  #7); a ru-tagged book with `hyphens: auto` now breaks long words instead
  of falling back to the inert en-US set.
- SVG, as a format of its own. A new `kitepdf-svg` module holds the renderer
  that was buried in the EPUB handler, and `SvgDocument` opens a standalone
  `.svg` as a one-page document at its own viewport, drawn as vectors.
  `KiteDoc` recognizes it as `KiteDocFormat.Svg`.
- SVG drawing catches up: `<use>` and `<symbol>` (with a cycle guard),
  `<image>` from a `data:` URI or a file the caller loads, `<text>` and
  `<tspan>` measured against standard-font metrics, linear and radial
  gradients as fill, `clip-path`, `display`, `visibility`, `fill-opacity`,
  `stroke-opacity`, and a `style=""` declaration outranking the matching
  attribute. A fixed-layout comic whose pages are an SVG wrapping one JPEG
  now draws.
- ICC colour. An `/ICCBased` space was resolved by component count alone, so a
  wide-gamut photo rendered as if it were sRGB. Matrix/TRC profiles (RGB and
  grey) are now read and applied. A profile that IS sRGB stays on the device
  path, where the colour passes through byte-exact.
- EPUB: `EpubPage.readingOrder()`, one page's content in the order a reader
  that speaks would say it, with the role each element declared. `aria-hidden`,
  `role="presentation"` and `alt=""` are left out; `aria-label` replaces the
  text; `aria-hidden` and `epub:type` inherit down the subtree.
- EPUB: `table-layout: fixed`, and real `position: absolute` / `fixed`
  placement (the nearest positioned ancestor is the containing block, and
  `right`, `bottom` and a height from `top`+`bottom` all resolve).
- EPUB: `writing-mode: vertical-lr` lays out, and selection, search and link
  rectangles follow the columns on any vertical page.
- Text: GPOS mark-to-mark and mark-to-ligature attachment, so two stacked
  diacritics sit one above the other instead of overprinting.
- Forms: a checkbox or radio widget with no `/AP` of its own gets one drawn
  from its `/MK` colours, so a ticked box actually looks ticked.
- `ZipReader` reads ZIP64 records and entries sized only by a trailing data
  descriptor, and verifies every entry's CRC-32 (lenient by default, strict on
  request, or ask with `verify`).
- `TextEncoding` in core: text is decoded by weighing a byte order mark, a
  UTF-16 NUL pattern, the document's own declaration, the caller's hint, and
  finally UTF-8 validity, falling back to Windows-1252. Books that ship
  1252 while claiming UTF-8 now read correctly.
- CBZ comic archives. A new `kitepdf-cbz` module reads a ZIP of images as a
  document, one page per image, in natural filename order (`page2` before
  `page10`). `KiteDoc.open` recognizes a CBZ on its own; `CbzDocument.open`
  is the direct route. Pages size themselves 1 px = 1 pt, sizes come from
  image headers so opening does not decode the archive, and packaging noise
  (`ComicInfo.xml`, `Thumbs.db`, hidden files) is ignored. WebP pages are
  detected but render blank until the image engine learns WebP.
- The full MacExpertEncoding vector. Expert-set fonts (old-style figures,
  small capitals) selected the right glyphs for only six codes before.
- CalGray and CalRGB colour spaces apply their gamma, whitepoint and matrix
  instead of collapsing to the device space.
- EPUB: each spine document hyphenates in its own language, so a bilingual
  anthology stops applying chapter one's patterns to everything.
- EPUB: a book whose OPF declares `primary-writing-mode: vertical-rl` and no
  `page-progression-direction` now reads right to left, as vertical books do.

### Changed

- Remote document loading now streams into a bounded buffer instead of calling
  an unbounded `bodyAsBytes`; the default ceiling is 128 MiB and every URL API
  has a `maxBytes` overload. ZIP entries likewise have configurable 128 MiB
  decompressed-size and 100,000-record ceilings.
- Page rasterizers reject non-finite scales and default to a 40-megapixel
  allocation ceiling, published once as
  `io.github.yuroyami.kitepdf.core.render.KITE_DEFAULT_MAX_RASTER_PIXELS`. The
  Compose viewer raises its rasterizer's ceiling to cover
  `maxBitmapLongSide` squared, so a larger configured cap keeps rendering.
  `EpubSettings` now rejects non-finite, negative, and geometrically
  impossible page settings at construction time.
- AES-256 creation now requires an explicitly supplied platform CSPRNG, and
  encrypted editing fails at startup without one. The write path no longer
  silently uses Kotlin's non-cryptographic `Random.Default` for keys or IVs.
- Pull requests now run the JVM, Apple and JS gates, CI jobs have least-privilege
  permissions and timeouts, and Android host tests are attached for modules
  with common tests.
- The XML reader and the CSS value parsers moved from `kitepdf-epub` to
  `kitepdf-core` as `KiteXml`, `KiteXmlNode` and `CssValues`, all public. The
  EPUB cascade and the SVG renderer read the same syntax, and the SVG module
  needed an XML parser that was not inside a book handler.
- `KiteTextLine` knows whether it is a vertical column, so its char edges run
  down the page and hit-testing swaps axes to match.
- `ZipReader` moved from `kitepdf-epub` to `kitepdf-core`
  (`io.github.yuroyami.kitepdf.core.zip`). The old name still compiles as a
  deprecated typealias for one release.
- `KiteDoc.open`'s unreadable-bytes error now names all three formats.
- `PdfDocument.bytes` returns a defensive copy, making the documented
  immutability true. Zero-copy access moved to `rawBytes` behind the
  `KiteRawApi` opt-in.

### Fixed

- Structured text: `PdfTextSpan.fontSize` now reports the effective rendered
  size (the `Tf` size times the text-matrix scale). Producers that write
  `/F1 1 Tf` and carry the size in `Tm` reported 1.0 for every span (#22),
  which also collapsed the line-clustering tolerance and the synthesised-space
  threshold that scale off it.
- Text rendering: `Tc` character spacing and `Tw` word spacing now move the pen
  between glyphs inside a run, on every backend. Before, only the start of the
  next run honoured them, so spaced text painted condensed and then jumped,
  and structured-text bounds and char edges came out narrow.
- `extractText`: the line-break and word-gap heuristics now scale with the
  effective (Tm-scaled) font size, so size-in-Tm documents stop growing
  spurious newlines and word breaks.
- Malformed ZIP offsets, truncated central records and ZIP64 extras now fail
  closed instead of indexing outside the archive. Stored entries are bounded,
  encrypted/header-mismatched entries are refused, false EOCD signatures in a
  comment are ignored, and hostile names cannot inject control characters into
  CRC warnings. A directory holding more records than it declares is refused,
  while a literal 65,535-entry archive and ZIP64 writers that sentinel the
  EOCD disk fields stay readable.
- PDF object parsing caps container nesting at 256 levels, so a hostile
  content stream of thousands of `[` tokens is skipped as garbage instead of
  overflowing the call stack.
- Remote `openUrlOrNull` no longer swallows coroutine cancellation. URL
  credentials, query tokens and fragments are redacted from HTTP status,
  size-limit and transport failures, including nested transport exceptions.
- Oversized Compose page bitmaps are no longer retained above the cache budget;
  byte accounting and raw-image row/pixel arithmetic cannot overflow, and
  truncated huge images are rejected before allocating an RGBA buffer.
- Cyclic SVG gradient references and deeply nested SVG trees no longer consume
  the call stack. Non-finite SVG viewports, gradient stops and coordinates are
  rejected or safely normalized.
- CBZ natural sorting compares arbitrarily long digit runs exactly, without
  overflowing `Long`. Base64 loading now rejects malformed padding, impossible
  tails and non-zero discarded bits without boxing every decoded byte.
- The umbrella artifact's custom POSIX source-set graph is attached after the
  default hierarchy, so Linux, Windows and Android Native receive the documented
  native file APIs instead of silently omitting those source sets. Its `stdio`
  actuals are separated into LP64, ILP32 and LLP64 families, preventing Kotlin
  metadata and Dokka from commonizing incompatible `CLong`/`size_t` signatures.
- Compose viewer: the Paged layout no longer jumps while background chapters
  land, opens directly at a saved Flow bookmark's chapter, keeps zoom and
  selection through landings, and no longer loses the bookmark if opening is
  interrupted. Navigating to a location that no longer exists now clamps to
  the nearest page instead of doing nothing (#5).
- EPUB: first lines of indented paragraphs no longer overflow the content box
  and clip at the page edge. The line breaker fitted every line against the
  full width and the `text-indent` was added afterwards at placement, so a
  packed first line stuck out by up to the indent width (#6).
- EPUB: Cyrillic fallback text is measured with the exact Standard-14 widths
  instead of a flat half-em, so Russian text no longer draws squeezed and
  line-fit decisions use real advances (#6).
- A form XObject or a Type3 char proc with no `/Resources` of its own now
  reads the page's, as the spec asks. Both were looking at an empty map, so
  every name they used resolved to nothing and the stream painted nothing.
- An out-of-flow inline box is blockified (CSS 9.7), which is what gives
  `<img style="position:absolute">` a box of its own instead of a line slot.
  The anonymous inline container also stopped inheriting its parent's
  `position`, which was shifting relative boxes twice.
- Redaction removes a shading (`sh`) whose visible region touches a redacted
  area. A shading paints its whole clipping region, so it is judged by the
  clip's boundary the same way vector paths are judged by their segments; a
  page-wide background shading survives under the black box like any other
  background.
- The Skia differential harness can no longer pass falsely: it runs on the
  same hardened MuPDF oracle as the AWT harness (new internal
  `kitepdf-difftest` module), a failed oracle render or a page-size mismatch
  now fails the test instead of scoring perfect, the drop-in corpus is the
  repo `corpus/pdf`, and the stale allowance for blank Standard-14 text is
  gone.
- The native (non-Skia) renderers reach content parity. Android and
  iOS/macOS draw decoded (RAW) images, which is what every successful JPEG,
  JPEG 2000 and JBIG2 decode produces; the browser Canvas2D backend paints
  them too instead of a placeholder for everything. iOS and macOS render
  Standard-14 (non-embedded) text through the system font instead of leaving
  it blank. The Android and CoreGraphics image transforms also placed the
  unit square wrong for the standard device transform, drawing outside the
  page; both now use the same mapping Skia does, proven by pixel tests.
- Compose no longer flattens a rotated, reflected or sheared image to its
  scale: the full transform reaches the bitmap.
- Filling a form field no longer resurrects a field an earlier redaction call
  in the same editor removed, and `/NeedAppearances` is cleared even when the
  form dictionary is written straight into the catalog.
- On iOS and macOS, an image drawn with an alpha value now actually renders
  translucent.

## [0.7.0] - 2026-08-24

Big EPUBs open at the page the reader left off, instead of paginating the whole
book first.

A reflowable book has no pages until it is laid out, and KitePDF laid out every
chapter before it would show one. On the local corpus that was 86% to 96% of
the time between opening a file and seeing a page: a 9.9 MB book spent 986 ms
there. A reader resuming at chapter 20 paid for chapters 0 to 19 as well.

Now each chapter is laid out on its own, on demand, and the one being read goes
first. Resuming at the last chapter, desktop JVM, local corpus:

| book | chapters | before | after |
|---|---|---|---|
| 6.epub (9.9 MB) | 26 | 986 ms | 3 ms |
| 11.epub (5.0 MB) | 11 | 2085 ms | 71 ms |
| 1.epub | 19 | 729 ms | 12 ms |
| 18.epub | 35 | 320 ms | 7 ms |

The rest of the book lays out in the background, nearest chapter first, and a
chapter landing above the reader does not move the page they are on. A reader
who scrolls ahead onto a chapter that is not ready yet waits on its
placeholder, and lands at the start of that chapter when it arrives.

Chapters are also read and parsed one at a time now. Opening a book reads the
container, the OPF and the table of contents, and nothing else. Two things paid
for that: a chapter's HTML is parsed when that chapter is first laid out, and a
stylesheet is parsed once per file instead of once per chapter that links it
(one corpus book was reading and parsing the same three sheets 42 times over
its 11 chapters).

| book | chapters | open before | open after |
|---|---|---|---|
| 11.epub (5.0 MB) | 11 | 26.2 ms | 0.4 ms |
| 13.epub (5.8 MB) | 7 | 18.9 ms | 0.4 ms |
| 16.epub (6.0 MB) | 8 | 18.6 ms | 0.2 ms |
| 6.epub (9.9 MB) | 26 | 10.2 ms | 0.1 ms |

End to end, opening a book and showing its last chapter: 6.epub 11.3 ms to
2.0 ms, 18.epub 12.1 ms to 4.3 ms, 11.epub 87.4 ms to 58.3 ms. Laying out a
whole book costs the same as before.

Closes the request in
[issue #3](https://github.com/yuroyami/KitePDF/issues/3).

EPUB footnote links land on the note. An inline element wrapping block
children (the shape FB2 conversions emit for footnotes) used to flatten into
one paragraph and anchor to the top of its document, so tapping a footnote
opened the start of the notes section. The inline now splits around its
blocks as CSS requires, the note keeps its own block structure, and the link
lands on the note itself. Reported in
[issue #4](https://github.com/yuroyami/KitePDF/issues/4).

Redaction stops leaving content behind.

`redactRegions` promised that redacted content is removed rather than covered.
In several shapes it was not, and each shape was a different route to the same
outcome: a file the caller ships believing it is clean.

**A second edit to a page discarded the first.** `editPageContent`, `stampPage`
and `redactRegions` each rebuilt from the page as it was opened, never from what
an earlier call had staged. Two stamps left only the second. Worst of all, two
`redactRegion` calls left the first region's content in the file. All three now
read what is already staged, so calls compose in the order they are made.

**A form drawn in several places was rewritten once.** One form XObject can be
invoked many times, and each place sees the redaction rectangle in a different
part of the form. Rewriting the shared stream once was wrong in both directions
at the same time: the other places were never tested against the region, and
because they draw the same object they lost content that was never in a region.
Each place that needs a different redaction now gets its own copy, and a place
no region touches keeps drawing the original untouched.

**A redacted widget's form field stayed reachable.** Dropping the widget from
the page's `/Annots` left `/AcroForm /Fields` and `/AcroForm /CO` pointing at
the same object, so its value, default value, name and appearance stream
survived the rewrite. The field is now detached from both.

**Vector paths in a region were left in the stream.** A signature or a chart
drawn as vector art *is* its coordinates, so painting a black box over it left
the shape recoverable. Paths whose ink reaches a region are now removed, with
the pen width accounted for, and a path that also sets a clip keeps its
construction and stops painting rather than disappearing and letting everything
after it escape the clip.

Underneath all of that, one change of approach: **redaction no longer relies on
the garbage collector to delete a secret.** An object taken off the page is
emptied as well as unlinked, so a reference somewhere the editor does not
rewrite cannot bring its contents back. That covers the paths nobody enumerated,
which is the only way this kind of guarantee holds.

`docs/editing.md` now lists what redaction removes and the limits that remain,
replacing three stated limitations of which two had already been fixed.

### Breaking changes and migration

- **Every spine item now starts on a fresh page.** A short chapter used to
  share its page with the next one, which no mainstream reader does and which
  is what made whole-book layout unavoidable. Page counts rise by roughly one
  per chapter boundary (6.epub 480 to 491, 18.epub 502 to 515).
- **`EpubDocument.outline` no longer paginates the book.** Entries carry a
  `target` bookmark instead, and `pageIndex` is filled in only once the book is
  fully laid out. `KiteOutlinePanel` navigates by `target`, so a table of
  contents opens instantly and a tap lays out that one chapter.
- **`KiteDocViewState.currentPage` counts slots, not pages.** For a PDF, and
  for a book that has finished laying out, it is still the page index. While a
  reflowable book is paginating, each chapter that is not ready holds one slot,
  so it reads low until they land. `currentLocation` is the exact answer.
- `KiteDocViewState.nextPage`/`previousPage` cross chapter boundaries and lay
  out the next chapter when they need to.
- **An `@font-face` inside a document's own `<style>` block now belongs to that
  document.** It used to reach every chapter in the book, which is not what a
  `<style>` block does anywhere else. Faces declared in a stylesheet are still
  the whole book's, which is where real books put them.

### Fixed

- A `url()` in a stylesheet resolves against that stylesheet's folder, as CSS
  says. It used to resolve against the folder of whichever document linked the
  sheet, so an `@font-face` in a book that keeps its CSS and its chapters at
  different depths silently fell back to a system font.
- A fixed-layout document with no `<meta name=viewport>` falls back to the
  reader's current page size. The fallback used to be frozen at whatever the
  book was first opened with, so `withPageSize` did not reach it.

### Added

- **`KiteLocation(chapter, page)`** for a position in the current layout, and
  **`KiteBookmark`** for one that survives a re-flow. Save a bookmark when the
  reader leaves, hand it back when they return, and they land in the same
  paragraph even if the font size changed.
- **`rememberKiteDocViewState(document, bookmark)`**, plus
  `state.currentLocation`, `state.currentBookmark()`, `state.scrollTo(location)`,
  `state.scrollTo(bookmark)`, `state.knownPageCount` and `state.isComplete`.
- **The chapter API on `KiteDocument`**: `chapterCount`, `prepareChapter`,
  `isChapterReady`, `pageCountIn`, `page(location)`, `pageIndexOf`,
  `locationOf`, `bookmarkOf`, `locate`, `isComplete`, `knownPageCount`. Every
  one has a one-chapter default, so `PdfDocument` and any third-party handler
  answer them without writing code.
- **`KiteDocView(chapterPlaceholder = ...)`** for what a chapter shows while it
  is still being laid out.
- **`EpubDocument.bookmarkOf(href)`**, which turns an internal link into a
  position without laying anything out.
- `KitePageIndicator` marks the total with `~` until the book is complete.

### Notes

- `pageCount` and `pages` still lay out every chapter and still return exactly
  what they did. Use `knownPageCount` with `isComplete` for a running total.
- `KiteDocLayout.Spread` pairs pages by index, so it lays the document out
  fully before composing. It is meant for fixed-layout content anyway.
- Laying out any chapter also reads chapter 1, because the writing mode and the
  hyphenation language are one decision per book and both come from it. That is
  two chapters, never the whole book.
- Byte-level streaming (reading parts of the file instead of all of it) is a
  separate problem. Reading the bytes was never what made a book slow to open:
  it is 0 to 11 ms on the corpus.

---

An API naming pass, earlier in the same cycle. Two things were wrong. The
viewer called itself PDF while serving both formats: the Compose viewer, its
state, its layouts and its widgets were all named `Pdf*` even though every one
of them drives an EPUB exactly as it drives a PDF. And six core types carried bare names that collide
with Compose, Android, Skia and AWT types, which forced aliased imports at
almost every call site.

The prefix now means what it says: `Kite*` for anything that serves both
formats, `Pdf*` and `Epub*` only where the type really is one format, and no
shared type left with a name a host app already uses.

### Breaking changes and migration

Every old name still resolves, deprecated, for this release cycle. Most are
`typealias`es or one-line wrappers, so `ReplaceWith` fixes call sites in the
IDE.

| old | new |
|---|---|
| `PdfView(state, ...)` | `KiteDocView(state, ...)` |
| `PdfView(document = pdf, ...)`, `EpubView(document = book, ...)` | `KiteDocView(document = anyKiteDocument, ...)` |
| `rememberPdfViewState(pdf)`, `rememberEpubViewState(book)` | `rememberKiteDocViewState(anyKiteDocument)` |
| `PdfViewState` | `KiteDocViewState` |
| `PdfViewColors` | `KiteDocViewColors` |
| `PdfLayout` | `KiteDocLayout` |
| `PdfZoomSpec` | `KiteZoomSpec` |
| `PdfRenderSpec` | `KiteRenderSpec` |
| `PdfHighlight` | `KiteHighlight` |
| `PdfMarkerSide` | `KiteMarkerSide` |
| `PdfSelectionMenu`, `PdfSelectionMenuItem`, `PdfSelectionMenuDefaults` | `KiteSelectionMenu`, `KiteSelectionMenuItem`, `KiteSelectionMenuDefaults` |
| `PdfSelectionHandleEdge`, `PdfSelectionHandlePainter`, `PdfSelectionHandleDefaults` | `KiteSelectionHandleEdge`, `KiteSelectionHandlePainter`, `KiteSelectionHandleDefaults` |
| `PdfRasterizer`, `rememberPdfRasterizer()` | `KitePageRasterizer`, `rememberKitePageRasterizer()` |
| `PdfPageIndicator`, `PdfNavigationControls`, `PdfThumbnailStrip`, `PdfOutlinePanel` | `KitePageIndicator`, `KiteNavigationControls`, `KiteThumbnailStrip`, `KiteOutlinePanel` |
| `PdfDocument.outlines` | `PdfDocument.bookmarks` |
| `WrongPasswordException` | `KiteWrongPasswordException` |
| `TrueTypeFont.GlyphOutline.toPdfPath()` | `toKitePath()` |

Six core types also lost bare names that collide with types every consumer
already imports. The codebase itself was the evidence: `Matrix` was imported
`as PdfMatrix` in fifteen files and `BlendMode` `as PdfBlendMode` in six,
purely to dodge the Compose, Android, Skia and AWT types of the same name.
Those aliases are gone now.

| old | new | collided with |
|---|---|---|
| `core.Rectangle`, `core.render.Rectangle` | `core.KiteRectangle` | `java.awt.Rectangle` |
| `core.render.Matrix` | `core.render.KiteMatrix` | `androidx.compose.ui.graphics.Matrix`, `android.graphics.Matrix` |
| `core.render.BlendMode` | `core.render.KiteBlendMode` | Compose, Android and Skia `BlendMode` |
| `core.render.ColorSpace` | `core.render.KiteColorSpace` | Compose and Android `ColorSpace` |
| `core.font.FontFamily` | `core.font.KiteFontFamily` | `androidx.compose.ui.text.font.FontFamily` |
| `core.render.ImageXObject` | `core.render.KiteImageData` | (PDF jargon; EPUB builds these too) |
| `compose.TextSelection` | `compose.KiteTextSelection` | |
| `compose.PageHit` | `compose.KitePageHit` | |

`Rectangle` was reachable from two packages; only `io.github.yuroyami.kitepdf.core.KiteRectangle`
remains. One caveat on the aliases: Kotlin expands a type alias for type
positions, constructors, companion members and enum entries, but not for
nested classifiers, so `ImageXObject.Kind` has to become `KiteImageData.Kind`
by hand.

`KitePDF.open(bytes)` is deprecated. It read as the entry point for the whole
library while only ever returning a `PdfDocument`; use `PdfDocument.open` for a
PDF or `KiteDoc.open` for either format. `KitePDF.VERSION` stays.

Two changes are more than a rename:

- **`onLinkTap` now receives a `KiteLinkAction`, not a `PdfAction`.** An EPUB
  href used to be wrapped in a fabricated `PdfAction.Uri` carrying an empty
  dictionary, so an EPUB-only app had to import PDF types to read a URL back
  out. EPUB links now arrive as `KiteLinkAction.Uri`; PDF links arrive as
  `KiteLinkAction.Pdf` with the parsed `PdfAction` untouched, so nothing is
  lost. Both answer `link.uri`, so opening web links needs no `when`. The
  deprecated `PdfView`/`EpubView` wrappers keep the old callback type.
- **`PdfDocument.outlines` is now `bookmarks`.** It sat one letter away from
  the format-neutral `PdfDocument.outline`, with a different element type.

Also removed, both long past the one cycle they were promised: the
`PdfCanvas`/`PdfPath`/`PdfShading`/`PdfPattern`/`PdfFunction` aliases from
0.2.0, and `IosPdfRasterizer` from 0.0.2 (use `ApplePdfRasterizer`).

`EpubPage.width`/`height` are deprecated in favour of `displayWidth`/
`displayHeight`, which every `KitePage` answers. They were the same numbers
under a name that means something else on `PdfPage`, where `width` is the
`/MediaBox` and ignores `/CropBox` and `/Rotate`.

### Added

- **`KiteDoc`, the format-neutral opener**, in `io.github.yuroyami.kitepdf.document`
  in the `kitepdf` umbrella artifact. `KiteDoc.open(bytes)` reads the format out
  of the bytes and returns a `KiteDocument`, and `KiteDoc.formatOf(bytes)` answers
  `Pdf`, `Epub` or null from the header alone. Both handlers' own `open` are
  unchanged and are still the direct route when you already know the format.
- **More ways in than a byte array.** Every one is a thin adapter that ends in
  the same `open(bytes)`, since the engine has no incremental reader.

  | source | call | targets |
  |---|---|---|
  | Base64 or a `data:` URI | `KiteDoc.openBase64(text)` | all |
  | file path | `KiteDoc.openFile(path)` | JVM, Android, Apple, Linux, Windows, Android NDK |
  | `java.io.File`, `InputStream` | `KiteDoc.open(file)` / `open(stream)` | JVM, Android |
  | Android content `Uri` | `KiteDoc.open(context, uri)` | Android |
  | `NSData`, `NSURL` | `KiteDoc.open(data)` / `open(url)` | Apple |
  | remote URL | `KiteDoc.openUrl(url, client)` | `kitepdf-net` |

  The Base64 reader takes a bare payload or a whole data URI, either alphabet,
  padded or not, and ignores line breaks.
- **`EpubDocument.openFile(path)`** on JVM, Android and Apple, matching the
  `PdfDocument` one that already existed.
- **`io.github.yuroyami:kitepdf-net`**, a new optional artifact: `KiteDoc.openUrl`
  and `KiteDoc.downloadBytes`. It is the only place Ktor enters the build, so
  the engine artifacts keep their kotlin-stdlib + KiteImage dependency set. You
  supply the `HttpClient`, so timeouts, auth, retries and logging stay yours.
  Ktor does not ship for `androidNative*` or `wasmWasi`, so neither does this.
- **`KiteDocView(document = ..., theme = ...)`.** The convenience overload takes
  a reading theme, which used to be reachable only through `EpubView` or by
  building `KiteDocViewColors` by hand. Themes have always worked for PDF too.

### Fixed

- Internal ticket codes (`T-14`, `T-80`, `T-32/T-82`, ...) are gone from the
  KDoc and comments. They meant nothing to anyone reading the published API.
- The Maven descriptions for `kitepdf-compose-viewer` and
  `kitepdf-skia-renderer` said "PDF" only. Both have handled EPUB since 0.2.0.

## [0.6.3] - 2026-08-19

A switch to turn text selection off, for viewers that show a document as a
picture rather than as prose.

### Added

- **`PdfView(selectionEnabled = ...)`**, on both the state-based composable and
  the `PdfView(document = ...)` shorthand. The default, `true`, is exactly the
  behaviour every existing caller already has. `false` removes text selection
  outright: the long-press gesture is not attached, so it cannot compete with
  panning; nothing anchors a selection; no wash and no thumbs are painted; and a
  selection already on screen is dropped, which hands back the pan and scroll
  locks it was holding. Zoom, pan, tap, links and page navigation are untouched.
  Intended for a chart, a scan, a trace, a generated report, where selecting a
  text label means nothing to the reader.

## [0.6.2] - 2026-08-19

Draggable selection thumbs. The two markers bounding a text selection were
paint only, which read as a broken control: they look exactly like the grab
handles every other reader has, and they did nothing.

### Changed

- **The selection thumbs are grab targets.** Pressing within 24.dp of either
  marker drags that end of the selection while the other end stays anchored,
  and hauling one past the other swaps the two ends instead of collapsing the
  selection. The gesture sits in front of the long-press detector and only
  claims a press that landed on a thumb, so long-press selection, tap, pan and
  pinch are unchanged everywhere else; the finger's offset from the boundary is
  captured on grab, so the selection does not jump when a thumb is touched. No
  new API and nothing to enable. A selection still lives on one page.
- The grab region is the boundary line, not whatever a custom
  `PdfSelectionHandlePainter` draws around it, so a replacement marker cannot
  paint itself out of reach. It is measured in screen pixels, which keeps the
  touch target one size at every zoom level while the marker itself keeps
  scaling with the text.

## [0.6.1] - 2026-08-08

Link annotations. A consumer reported that links inside a PDF were neither
visible nor clickable; all three causes below are additive fixes, so this is a
drop-in upgrade from 0.6.0.

### Fixed

- **Rectangle corners are normalised (§7.9.5).** A rectangle array holds two
  *diagonally opposite* corners in **any order**, and the consumer must sort
  them. `Rectangle.fromPdfArray`, `PdfAnnotation`'s `/Rect` and `PdfPage`'s box
  reader all took the four numbers positionally, so a producer writing
  `[x2 y2 x1 y1]` yielded an inside-out box: `width` and `height` went negative.
  A negative-size border painted nothing, and the viewer's containment test
  (`y < bottom || y > top`) could not be satisfied by any point at all, so every
  link on such a page was simultaneously invisible and untappable. The single
  annotation fixture used a well-ordered rect, which is why no test caught it.
  `Rectangle.normalized()` is public for callers holding a rectangle from
  elsewhere.
- **`/Border` and `/BS /W` are honoured (§12.5.4).** A link declaring
  `/Border [0 0 0]` asks for no visible frame, which is what a link styled as
  coloured text wants; the synthesized appearance drew a box around it anyway.
  `/BS` supersedes `/Border`, and an undeclared width still falls back to a
  hairline so nothing that used to be visible disappears.

### Added

- `PdfAnnotation.borderWidth`, the declared width in points, or null when the
  annotation declares neither `/BS /W` nor `/Border`.
- `onTap` and `onLinkTap` on the convenience `PdfView(document = …)` and
  `EpubView(document = …)` overloads. They were only on the state-based
  `PdfView`, so links were permanently inert in the shorthand form: the
  dispatcher reads `onLinkTap?.invoke(action) == true`, and a null callback
  makes that false, which sends the tap on to `onTap` as an ordinary page tap.
  Both default to null, so this is source- and binary-compatible.

## [0.6.0] - 2026-08-06

Thread-safety hardening across the engine, closing every confirmed finding of
a full concurrency audit. No public API changes; two behavioural changes are
called out below.

### Fixed

- The iOS text-cache crash is now fixed at the root instead of narrowed:
  skiko's text stack shares process-global state with the host UI
  thread, which no library lock can exclude. The off-main raster now probes a
  page on the pool with system-font text skipped and, only when that fallback
  engages (EPUB body text, PDFs without embedded outlines), re-renders the
  page on the main dispatcher. Pages whose glyphs all carry embedded outlines
  keep rendering entirely off-main.
- `Standard14Widths` and the predefined-CMap table cache are no longer
  mutable process-global maps: both are immutable maps of per-entry lazies
  built at init, so concurrent renders and main-thread text extraction can
  no longer corrupt them. This also fixes a waste bug where every lookup of
  an unbundled `Uni*` CMap name re-decoded and re-stored a null.
- `PdfDocument`'s cycle guard was rewritten: it now tracks every thread
  parsing an object (not just the first), covers the object-stream decode
  path (a crafted `/ObjStm` whose `/Length` pointed back into itself
  recursed without bound, an uncatchable crash on iOS), releases its claim
  on every exit path (an out-of-bounds xref offset used to leak it), and
  caps resolution depth as a backstop. New `ResolutionGuardTest` covers
  both crafted-file cases on all targets.
- `SvgImage.render` and TrueType glyph parsing are reentrant: the
  destination canvas and the file cursor now travel as parameters instead
  of instance fields, so concurrent renders of the same page or font no
  longer hijack each other's state.
- The glyph outline memo caches on `TrueTypeFont` and `CffFont` are guarded
  by a per-face lock (faces are shared across every `EpubDocument` derived
  from one parse via `withSettings`).
- `KiteLock`'s native spinlock yields after a bounded spin instead of
  busy-waiting forever, so a high-QoS waiter can no longer starve a
  lower-QoS lock holder on Darwin.
- `PdfThumbnailStrip` rasterization is routed through the same guarded
  helper as the main view: a page that fails to rasterize keeps its
  placeholder instead of aborting the host app.
- `KiteWarnings.sink` is `@Volatile`, so installing a sink mid-render is
  safely published to worker threads.
- Switching `PdfView` layouts (Continuous to Paged/Spread and back) now
  keeps the reading position: the incoming layout seeds from the live
  adapter position instead of a value the outgoing layout only publishes
  after composition, which lagged one switch behind.

### Changed

- `PdfImage.rgb`/`gray`/`jpeg`/`jpx` document their array ownership: the
  caller's array is referenced, not copied, and must stay untouched until
  `build()` returns. `rgba` is unaffected.

## [0.5.1] - 2026-08-01

Selection you can feel and see, and margin markers that pick a side. Published
to Maven Local only; the next Maven Central release carries these changes.

### Added

- Selection boundary handles: a caret down the boundary line plus a dot
  beneath it, at the leading edge of the first selected quad and the trailing
  edge of the last. They are indicators rather than drag targets; the
  selection still grows by the long-press drag that created it. Styled by the
  new `PdfViewColors.selectionHandle`, opaque by default where the selection
  wash is translucent, and sized against the boundary line's own height so
  they scale through thumbnails and deep zoom.
- Selection haptics, on every platform with a haptic engine: a long-press
  buzz when the selection anchors and one `TextHandleMove` tick each time the
  selected TEXT changes while dragging. Ticking on text rather than on pixels
  is what keeps a slow drag from rattling.
- `PdfHighlight.edgeMarkerSide` with `PdfMarkerSide.Start`/`End`. `End` (the
  right margin in display space) is the pre-0.5.1 behaviour and stays the
  default; `Start` mirrors the same clamp into the left margin, including the
  refusal to paint when text runs into it.

### Changed

- Nothing breaking. Both additions are defaulted parameters; 0.5.0 call sites
  compile and render identically.

## [0.5.0] - 2026-07-31

Scanned books stop rendering as black pages. An image in a PDF may nominate a
second image as its `/Mask`, the stencil that decides which of its pixels are
allowed to paint, and KitePDF never read that entry. Scanners write school
books that way: a photo of the paper underneath, a near-solid block of black
ink on top, and a stencil in the shape of the letters that lets the ink through.
Without the stencil the ink covered the page, and the only things left visible
were the small figures drawn after it. Twenty-three of the 95 real documents in
the verification corpus were unreadable for that reason and now render.

0.4.0 was published to Maven Local only and never reached Maven Central, so
0.5.0 is the release that carries both it and this fix.

### Added

- `/Mask` in both of its forms (ISO 32000-1 section 8.9.6). A stencil `/Mask`
  is a 1-bit image XObject, coded with JBIG2, CCITT or Flate, whose samples say
  which of the base image's pixels may paint: with the default `/Decode [0 1]`
  a 0 sample paints and a 1 sample is masked out, and `/Decode [1 0]` on the
  mask swaps the two. It is decoded into the same 8-bit alpha plane `/SMask`
  already produces, so both masking forms composite through one tested path.
- Colour-key `/Mask`, the array form: 2 x n bounds tested against the image's
  source samples, before `/Decode` and colour conversion as the specification
  requires, making every pixel that falls inside all of them transparent. The
  ranges are public as `ImageXObject.colorKeyMask`.
- Composite-grid alignment. A stencil is usually finer than the layer it masks:
  a scanned textbook page pairs a 300 dpi stencil with a 75 dpi block of ink.
  The image is resampled up onto the stencil's grid rather than the stencil
  down onto the image's, because the ink layer holds no detail of its own to
  lose while the stencil holds the letter shapes. Beyond a size ceiling, or for
  sample depths other than 8 bits, the mask is instead sampled onto the image's
  grid, which still paints the right pixels, just more coarsely.
- Regression coverage: stencil polarity in both directions, a stencil finer than
  its image and one coarser than it, colour-key masking and a colour-key array
  of the wrong arity, `/SMask` winning over `/Mask`, an undecodable mask and a
  truncated one. A synthetic PDF drives the whole path through the AWT
  rasterizer, so the raster gate needs no corpus file.

### Changed

- An image carrying a `/Mask` is no longer held in the per-document decoded
  image cache. Those are the ink layer of a scan, one use per page, and holding
  a page-sized composite for each page of a book would cost far more than the
  reuse it would save. `/ImageMask` stencils were already treated this way.

### Fixed

- `/SMask` takes precedence when an image carries both masks, which is what the
  specification asks for. Only one of the two is ever resolved.
- A mask that cannot be decoded, is the wrong shape, or declares an absurd size
  leaves its image painted unmasked. A renderer fed untrusted files must degrade
  to the old behaviour there, never blank the page and never throw.

### Measured

JVM suites: 791 tests across the six tested modules, 0 failures (compose-viewer
33, core 95, epub 269, native-renderer 72, pdf 318, skia-renderer 4). The
Compose viewer also compiles for Android, iOS device and simulator, macOS, JS,
and Wasm. On the 95-document verification corpus, the 23 affected books went
from 95 to 100 percent black pixels per page down to the 2 to 10 percent a page
of text should have, and pages were checked against `mutool` renders of the
same files.

## [0.4.0] - 2026-07-31

Three viewer features for apps that annotate what they display. Text selection
now holds the page still instead of competing with pan and scroll, highlights
can each carry their own colour, and a highlight can put a marker in the page
margin so a reader sees that a note exists without reading the page first.

### Added

- `PdfViewState.isSelectionActive`, the explicit signal that text selection owns
  the gesture. It is raised the instant the long press fires, which is before
  `selection` exists, and it survives the finger lifting, so the page also stays
  put while the user reaches for a copy button. `clearSelection()` lowers it,
  and so does a long press that anchored nothing, which keeps a stray press on
  a margin from freezing the viewer.
- `PdfViewState.highlights`, a second overlay channel taking `PdfHighlight`
  entries. Each carries a `KiteSearchHit` plus an optional `color`, so an app
  can paint notes by category. A null colour paints
  `PdfViewColors.searchHighlight`, exactly what the existing channel does, and
  `searchHighlights` itself is unchanged. `KiteSearchHit` deliberately gains no
  colour field; it stays a pure text-search result.
- `PdfHighlight.edgeMarker` and `PdfHighlight.edgeMarkerColor`, a rounded marker
  in the page's right margin, level with the highlighted text. Every dimension
  is a fraction of the rendered page width, so it keeps its proportions in a
  thumbnail and at deep zoom alike, and its inner edge is clamped past the
  highlighted quads so it never paints over the words.
- Regression coverage for all three: the selection lock across a whole gesture
  including the window before a selection object exists, a pointer-driven
  one-finger drag that must not pan a zoomed page under a selection, a
  pointer-driven strip drag that must not scroll under one, per-highlight
  colours against the unchanged default, and the marker's position, its
  clearance from the text and its scaling at 1x and 2x.

### Fixed

- A drag that started as a text selection no longer pans the page underneath
  it. Claiming the drag was never enough on its own: the pinch handler reads its
  pan on the Initial pointer pass, before the selection detector sees anything,
  and `calculatePan` ignores consumption, so both pan sites fired anyway. They
  now gate on `isSelectionActive`. Zoom is untouched, so a two-finger pinch
  still works mid-selection.
- The continuous strip and both pagers no longer scroll under an active
  selection. Suppressing pan alone still let the list carry the page away.

### Changed

- The private per-page overlay renderer is now `Modifier.highlightOverlay`
  rather than `searchHighlightOverlay`, since it paints three channels. No
  public API changed with it.
- Documentation: the Compose viewer guide gains "Highlights" and "Text
  selection" sections covering both channels, the margin marker and the
  selection lock.

### Measured

JVM suites: 778 tests across the six tested modules, 0 failures (compose-viewer
33, core 95, epub 269, native-renderer 68, pdf 309, skia-renderer 4). The
Compose viewer also compiles for Android, iOS device and simulator, macOS, JS,
and Wasm.

## [0.3.1] - 2026-07-26

Compose system-font fallback rendering now keeps the advance widths assigned by
PDF and EPUB layout.

### Fixed

- System-font runs are shaped once and then scaled to the document glyph
  advances. A host substitute font can have wider metrics than the requested
  font. The old renderer painted that wider run without adjustment, which made
  adjacent publisher-serif words collide at larger EPUB text sizes.
- The width correction preserves ligatures, right-to-left shaping, combining
  marks, and non-uniform text-matrix scaling. Invalid or degenerate dimensions
  retain the previous unscaled fallback.

### Added

- Regression coverage for exact metric scaling, invalid dimensions, and two
  adjacent serif runs at 21 and 29 pixels.

### Measured

JVM suites: 772 tests across the six tested modules, 0 failures. The Compose
viewer also compiles for Android, iOS device and simulator, macOS, JS, and Wasm.

## [0.3.0] - 2026-07-25

Rendering correctness and supply chain. Image decoding moves out to KiteImage,
function-based shadings lose their seams, embedded glyph outlines get their
transform order fixed on every canvas, and the differential harness loses every
way it could report a false green.

### Changed

- `:kitepdf-core` decodes images through KiteImage
  (`io.github.yuroyami:kiteimage:0.1.0`), declared `api`. This is the module's
  first runtime dependency beyond `kotlin-stdlib`; everything else in it stays
  stdlib-only. `JpegDecoder`, `PngDecoder`, `GifDecoder`, `JpxDecoder`,
  `Jbig2Decoder` and `MqDecoder` are gone, and `CcittFaxFilter` keeps its
  `PdfDictionary` parameter parsing while delegating the algorithm. All six were
  `internal` in 0.2.0, so no public API was removed, but KiteImage's public API
  now sits on the consumer compile classpath.
- Decoder coverage widens with the move. JPEG gains progressive SOF2, restart
  intervals, 4:1:1 and YCCK. PNG gains 1/2/4-bit depths, the Average and Paeth
  filters, and color-key `tRNS`. GIF gains complete LZW (KwKwK and deferred
  clear) and interlace. `ImageXObject.fromEncodedImage` sniffs the format and
  additionally accepts BMP and JP2 from EPUB and CBZ content.
- Android `compileSdk` moves from 36 to 37 in all eight modules, because Compose
  Multiplatform 1.12.0-beta02 requires it. Consumers of the published Android
  artifacts must compile against API 37 or later. `minSdk` is unchanged: 21 for
  the engine and the Skia renderer, 24 for the Compose viewer, 29 for the native
  renderer.
- Deprecated Kotlin Multiplatform configuration removed:
  `kotlin.mpp.androidSourceSetLayoutVersion` and the `js(IR)` target form.

### Fixed

- Function-based (type 1) shadings no longer show a hairline grid where the
  sampled cells meet. Adjacent cells now overlap by half a device pixel, applied
  only at full alpha under `BlendMode.Normal` with a finite non-singular CTM,
  capped at half a cell, and computed shear-aware so the overlap stays half a
  pixel in device space. The outer domain boundary is unchanged.
- Embedded glyph outlines composed their transform in the wrong order on all
  four canvases (Skia, Android, CoreGraphics and Canvas2D). Scale, then offset,
  then device space is now applied consistently.
- The shading-type dispatch in `paintComplexShading` is exhaustive again. The
  `else -> Unit` catch-all that silently swallowed unhandled types is gone.

### Added

- MuPDF oracle hardening. `pageCountDetailed` and `renderDetailed` return sealed
  results instead of nullables, carrying the reason a call failed. Both enforce a
  60 second timeout with escalating termination, capture the exit code, and
  validate the output rather than trusting a zero exit. Page-count parsing
  tolerates diagnostics printed before the count.
- The differential harness validates `kitepdf.diff.maxpages`, the DPI, the diff
  budget and the corpus path, and reports oracle and comparison failures in
  their own section instead of folding them into the score.
- Regression suites for the paths above: `MuPdfOracleTest`,
  `OracleFailureHandlingTest`, `DifferentialConfigurationTest`, `ImageDiffTest`,
  `EmbeddedGlyphTransformTest` and `FunctionShadingSeamTest`. The
  failure-handling suite pins the three false-green cases: a discovered but
  broken oracle cannot pass as a zero score, a page-geometry mismatch cannot be
  rescaled into a score, and a truncated page count cannot pass with finite
  scores.
- The EPUB PNG test fixture writes real per-chunk CRC-32 and Adler-32 values.
  The previous fixture used dummy values that the old decoder ignored and
  KiteImage rejects. The raster test now decodes the fixture and asserts the
  pixels it produces.

### Documentation

- README rewritten for newcomers, carrying the artifact map that was missing.
  Seven modules are published, the README listed four, and `:kitepdf-core`
  appeared on no page at all. It now documents the trap that breaks a first
  build, where all three renderer modules hold their engine dependency as
  `implementation` while exposing `PdfDocument` and `PdfPage` in their own
  signatures.
- The "no expect/actual" claim is dropped from the README and three docs pages.
  `:kitepdf-core` has three, and the JVM `PlatformFlate` actual is
  `java.util.zip`. Corrected alongside it: the sample app is a JVM entry point
  only, the engine does not compile for every Kotlin target, and the EPUB
  hyphenation language list.
- Shared Kite Dokka theme, `Module.md` for all seven modules, and an
  `mkdocs.yml` matching the other Kite libraries.
- Em dashes removed repo-wide, including 687 from Kotlin comments across 191
  files, verified comment-only.
- A long-standing packaging constraint is now written down: on Android,
  `kitepdf-skia-renderer` resolves `org.jetbrains.skiko:skiko-android`, which
  JetBrains publishes to the Compose dev repository rather than to Maven
  Central, so that repository has to be added. This has been true since the
  module first shipped and is unchanged in 0.3.0. Every other target and every
  other artifact resolves from Maven Central alone. On Android,
  `kitepdf-native-renderer` remains the recommended renderer.

### Build

- The vanniktech publish plugin is declared at the root with `apply false`.
  Applying it only to sibling modules loaded its shared build service under two
  classloaders and left `publishAndReleaseToMavenCentral` unable to configure.
- CI builds a multi-target matrix and publishes the documentation site.
  `kotlin-js-store/yarn.lock` was refreshed so the js job stops failing
  `kotlinStoreYarnLock` on lock drift.

### Measured

Differential run against `mutool` at 96 DPI: 36 pages, 0 render failures, 0 blank
pages, 0 oracle or comparison failures, mean MAE 0.0062 versus MuPDF. JVM suites:
769 tests across the six modules, 0 failures.

## [0.2.0] - 2026-07-11

The multi-format release: the engine becomes a MuPDF-style core + handlers
architecture, gains a complete EPUB reader, closes the PDF completeness gaps
(shadings, Type3, JPX, JBIG2, CJK CMaps, soft masks), and lands the breaking
API cleanup this release exists for.

### Breaking changes and migration

Explicit API mode is enabled everywhere, the format-neutral core types lost
their `Pdf` prefix, and every `:kitepdf-core` package moved under
`io.github.yuroyami.kitepdf.core.*` to eliminate split packages (which broke
JPMS consumers and confused R8). `:kitepdf-pdf` keeps the root package.

| old import | new import |
|---|---|
| `io.github.yuroyami.kitepdf.render.PdfCanvas` | `io.github.yuroyami.kitepdf.core.render.KiteCanvas` |
| `io.github.yuroyami.kitepdf.render.PdfPath` | `io.github.yuroyami.kitepdf.core.render.KitePath` |
| `io.github.yuroyami.kitepdf.render.PdfShading` | `io.github.yuroyami.kitepdf.core.render.KiteShading` |
| `io.github.yuroyami.kitepdf.render.PdfPattern` | `io.github.yuroyami.kitepdf.core.render.KitePattern` |
| `io.github.yuroyami.kitepdf.render.PdfFunction` | `io.github.yuroyami.kitepdf.core.render.KiteFunction` |
| `io.github.yuroyami.kitepdf.render.Matrix` | `io.github.yuroyami.kitepdf.core.render.Matrix` |
| `io.github.yuroyami.kitepdf.Rectangle` | `io.github.yuroyami.kitepdf.core.Rectangle` |
| `io.github.yuroyami.kitepdf.KitePage` (and `KiteDocument`, `KiteMetadata`, `KiteOutlineItem`, `KiteStructuredText`) | `io.github.yuroyami.kitepdf.core.*` |
| `io.github.yuroyami.kitepdf.parser.{Lexer, PdfObject, ...}` (core files) | `io.github.yuroyami.kitepdf.core.parser.*` |
| `io.github.yuroyami.kitepdf.font.*` | `io.github.yuroyami.kitepdf.core.font.*` |
| `io.github.yuroyami.kitepdf.{compression, filters, text}.*` | `io.github.yuroyami.kitepdf.core.{compression, filters, text}.*` |

Deprecated `typealias`es for the five renamed types ship in `:kitepdf-pdf`
(`PdfCanvas = KiteCanvas`, ...) for this release cycle only.

Other breaking changes:

- `EpubDocument.open` now returns a non-null document or throws
  `EpubFormatException` naming the first structural failure; use
  `EpubDocument.openOrNull` (and the new `PdfDocument.openOrNull`) for
  null-on-failure call sites. `PdfFormatException` and `EpubFormatException`
  share the new `KiteFormatException` supertype in core.
- `Parser`, `XrefParser` (pdf) and `LzwFilter`, `Predictors` (core) are now
  `internal`.
- The raw object-model surface (`PdfDocument.xref`/`trailer`/`resolve`,
  `PdfEditor.addObject`/`updateObject`/`allocateReference`/`setTrailerEntry`)
  now requires opting in to `@KiteRawApi` (a warning, not an error: stable
  file format, unstable Kotlin surface).
- `EpubDocument.metadata` was renamed `epubMetadata`; the format-neutral
  `metadata` (title/authors/language/cover) comes from `KiteDocument`.

### Added

- EPUB support: a second document handler, `:kitepdf-epub`, built on the shared
  core and proving the multi-format architecture.
  - Pure-Kotlin reflowable EPUB 2/3 reader: container/OPF parsing, metadata,
    table of contents, and pagination to fixed page sizes.
  - CSS engine: cascade with user-agent, author, and reader origins, selector
    matching including pseudo-classes and sibling combinators, and
    `::before`/`::after` generated content.
  - Box-model layout: block and inline flow, margins/borders/padding, tables,
    `float`/`clear` with exclusion bands, inline images on the baseline, and
    `position: relative`.
  - Typography: per-glyph font fallback, embedded fonts (TrueType,
    OpenType/CFF, WOFF, and WOFF2 via a from-scratch pure-Kotlin Brotli
    decoder), Unicode bidirectional text, Knuth-Liang hyphenation
    with bundled TeX patterns for English, German, French, Spanish, Italian,
    Portuguese, and Dutch, CJK inter-character justification with kinsoku
    line-break rules, ruby annotations, `text-transform`, letter and word
    spacing, and synthesized small-caps.
  - Structured text extraction and search over laid-out pages; anchors,
    internal links, and href-to-page navigation.
  - Reader settings (`EpubSettings`): font family, line-height scale, text and
    background colors, forced justification, and a publisher-CSS toggle,
    applied as a dedicated cascade origin that overrides author `!important`.
- Module taxonomy: the single `:kitepdf` module is split MuPDF-style into
  `:kitepdf-core` (the shared core: geometry, canvas, fonts, images,
  compression, text) and `:kitepdf-pdf` (the PDF handler), joined by
  `:kitepdf-epub`; the renderers are renamed to `:kitepdf-skia-renderer` and
  `:kitepdf-compose-viewer`, and `:kitepdf` remains as an umbrella artifact
  that pulls in everything.
- Pure-Kotlin image codecs in the core: PNG (decoder and encoder), JPEG, GIF,
  and JBIG2, replacing platform-specific decode paths so images render
  identically on every target.
- Robustness hardening against hostile documents: a 512 MiB decompression
  bomb guard across the Flate/LZW/RunLength filters and the PNG, EPUB-zip, and
  WOFF inflate sites, plus content-stream operation budgets (5 million parsed
  operators per stream, 20 million dispatched per page), so crafted inputs
  degrade to truncated output instead of exhausting memory or CPU.
- Custom font embedding in the writer: TrueType (`glyf`) and OpenType/CFF (`.otf`)
  programs are embedded as composite Type0 fonts (Identity-H) with a generated
  `/ToUnicode` map, so emitted text round-trips back to Unicode through the reader.
- From-scratch font subsetting for both formats, keeping only the glyphs a
  document actually draws:
  - TrueType subsetter with `glyf`/`loca` renumbering, a rebuilt SFNT, and a
    `/CIDToGIDMap` stream.
  - CFF subsetter that rewrites the CFF INDEX/DICT/charset/FDSelect structures
    and emits a bare `CIDFontType0C` `/FontFile3`.
  - Subset `/BaseFont` names carry the standard six-letter subset tag.

### Changed

- The renderer seam is format-neutral: `Canvas.drawText` is replaced by
  `Canvas.drawGlyphs`, which takes positioned glyph runs instead of
  PDF-specific text state, so non-PDF handlers drive the same canvas.
- Continuous integration now builds and tests the JVM target on every push and
  pull request, with `mupdf-tools` installed so the differential oracle tests
  run against `mutool` in CI.

### Fixed

- Trust-critical PDF fixes: encryption key authentication, explicit
  wrong-password signalling instead of garbage output, and a redaction leak
  where removed content could survive in the written file.
- Render correctness: page rotation, origin, and crop-box handling; image
  decode fixes; parser error recovery; embedded-glyph advances unified to
  1/1000 em; the default shading-fill path now paints unclipped `sh`
  operations instead of dropping them.
- Font subsystem hardening: CFF Type2 charstring edge cases, CJK CMap
  codespace ranges, and embedded CMap streams.
- EPUB pagination now compiles and runs on non-JVM targets: a JVM-only
  `putIfAbsent` call was replaced with the multiplatform `getOrPut`.
- Oracle tests that previously printed a message and returned early (reported as
  passing) when `mutool` or a test font was absent now use JUnit assumptions, so
  they report as skipped instead of silently green. No real assertion was weakened.

### Added later in the same cycle

- Viewer feature set: engine-level text search with per-page highlight quads,
  viewport hit testing, link taps (PDF link annotations and EPUB hrefs) with
  internal go-to-page handling, outline/TOC panels, text selection with
  long-press drag handles, page thumbnails, RTL reading progression, and
  two-page spreads.
- Format-neutral document seam: `KiteDocument` exposes metadata, outlines,
  structured text, and search for both handlers; `PdfPage.textContent()`
  adapts PDF structured text to it.
- Performance and concurrency: platform zlib fast paths on JVM/Android
  with a dynamic-Huffman pure-Kotlin deflate elsewhere, one glyph-layout pass
  per text run, a per-document decoded-image cache, thread-safe
  `PdfDocument` (concurrent page rendering), lazy `pageCount` from `/Count`,
  off-main-thread rasterization, and a page-bitmap LRU in the viewer. Corpus
  mean render time: 9.7ms/page on the reference machine.
- PDF completeness: text clipping modes 4-7; shading types 1, 4, 5 and
  6/7 (approximated); Type 3 fonts; luminosity soft masks; 47 predefined CJK
  CMaps; complete JBIG2 (MMR, Huffman symbol dictionaries and text regions,
  refinement, pattern/halftone regions); a from-scratch JPEG 2000 (JPX)
  decoder, byte-exact against OpenJPEG on lossless configurations; encrypted
  PDF creation and editing (AES-256/R6 write support in `PdfBuilder.encrypt`
  and `PdfEditor`); vertical writing (tategaki) for EPUB; and a digital
  signature scaffold (`PdfSigner`: prepare, ByteRange, embed; the CMS blob
  comes from the application).
- API cleanup: explicit API mode across all published modules;
  `KitePDF.VERSION` generated from the Gradle version; a `String` password
  overload with the documented UTF-8-then-Latin-1 rule; `KiteWarnings`, a
  process-global warning sink for the lenient salvage paths; CMYK color
  operators in the writer's content builder.
- Test hardening: a deterministic mutation fuzzer (2600 seeded mutants per
  run, wired into every build) and seeded writer round-trip property tests;
  CI now also tests iOS simulator, macOS, and JS(Node) targets on main.

### Fixed later in the same cycle

- A latent AWT soft-mask perf bug (an unclipped surface allocated a
  100-megapixel offscreen buffer per luminosity mask, ~1.1s per page).
- Non-exhaustive shading dispatch on the JS, Apple, and Android native
  canvases (they had not compiled since the shading work landed).
- A glyf-parser crash on fonts with non-monotonic contour end points (found
  by the mutation fuzzer).
- mocha's 2-second default timeout killing slow crypto tests on JS.

## [0.1.0] - 2026-06-17

- Initial public release, published to Maven Central under
  `io.github.yuroyami:kitepdf`.
- Pure-Kotlin PDF engine for Kotlin Multiplatform: parser, renderer, writer,
  editor, encryption, and font handling, callable from `commonMain` and running
  unchanged across Android, iOS, JVM, JS, Wasm, and Kotlin/Native.

[Unreleased]: https://github.com/yuroyami/KitePDF/compare/v0.16.1...HEAD
[0.16.1]: https://github.com/yuroyami/KitePDF/compare/v0.16.0...v0.16.1
[0.16.0]: https://github.com/yuroyami/KitePDF/compare/v0.15.0...v0.16.0
[0.15.0]: https://github.com/yuroyami/KitePDF/compare/v0.14.0...v0.15.0
[0.14.0]: https://github.com/yuroyami/KitePDF/compare/v0.13.0...v0.14.0
[0.13.0]: https://github.com/yuroyami/KitePDF/compare/v0.12.0...v0.13.0
[0.3.1]: https://github.com/yuroyami/KitePDF/compare/v0.3.0...v0.3.1
[0.3.0]: https://github.com/yuroyami/KitePDF/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/yuroyami/KitePDF/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/yuroyami/KitePDF/releases/tag/v0.1.0
