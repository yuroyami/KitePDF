# About KitePDF

KitePDF is a Kotlin Multiplatform library for documents. It reads and shows PDF, EPUB 2 and 3, FB2, Kindle books without DRM, Windows help files (CHM), HTML, plain text, comic archives, SVG, and XPS or OpenXPS. It creates and edits PDF, EPUB, CBZ, SVG and XPS files, and it saves a document of one format as another.

## Design

Many Kotlin PDF libraries wrap the PDF engine of each platform: `PdfRenderer` on Android, PDFKit on iOS and PDF.js in the browser. Each platform then behaves differently, and a bug can come from any of these engines.

KitePDF has one engine for every platform:

- The parser, the renderer, the editor, the writer, the cryptography and the font code are in Kotlin, and almost all of that code is common.
- `kitepdf-core` has three `expect` declarations: a lock (`KiteLock`), a thread id (`currentThreadId`) and a hook for deflate compression (`PlatformFlate`).
- The only other platform code opens a document from a file or from a platform type, such as an Android `Uri`.
- The engine uses no JNI, no platform PDF engine and no web view.

Three optional artifacts use native code:

- `kitepdf-javascript` runs scripts with QuickJS, through KiteJS.
- `kitepdf-skia-renderer` draws with Skia, through Skiko, which loads a native library on the JVM and Android.
- `kitepdf-media` plays audio and video with FFmpeg, through KitePlayer.

The Compose viewer draws each page into a `DrawScope`. So the pages scroll, zoom and animate like any other composable.

## What works

KitePDF is not at version 1.0 yet, so its public API can change in a minor release. The release notes list each breaking change.

| Area | What works |
| --- | --- |
| Formats | PDF, EPUB 2 and 3, FB2 (`.fb2`, `.fb2.zip`), MOBI and AZW3 (Kindle books without DRM), CHM (Windows help files), HTML, plain text, CBZ, SVG, and XPS or OpenXPS. `KiteDoc.open` opens each of them but plain text, which has no signature and opens with `EpubDocument.openText`. `CbzDocument.open` also reads comics in RAR, 7z and TAR archives. |
| Viewing | Continuous and paged layouts, two-page spreads, right-to-left page order, pinch zoom, pan, double-tap zoom, text selection, search highlights, an outline panel and link taps |
| Text | Structured text with positions, search and selection, for every format that has text. Plain text extraction for PDF. |
| EPUB | Reflowable and fixed-layout books: the CSS cascade, embedded fonts (TTF, OTF, WOFF and WOFF2), hyphenation in more than 60 languages, CJK justification, ruby, vertical writing in both directions, floats, tables, absolute positioning, an accessible reading order and reader settings |
| Forms | Read and fill text, checkbox, radio and choice fields, import and export the data as FDF and XFDF, and flatten a form |
| Printing | The print dialog of the JVM, Android, iOS, macOS and the browser, with `kitepdf-native-renderer` |
| JavaScript | The scripts of PDF forms, EPUB books and SVG images, with `kitepdf-javascript` |
| Animation | SVG images with SMIL and CSS animations, and animated GIF, PNG and WebP images. For an export, `KitePage.motion` gives the page of an SVG at any time, and `KitePage.animations` the frames of an image. |
| Accessibility | A reading order for screen readers in every format: the tags of a PDF, the structure of an XPS page, the elements of a book or an SVG |
| Media | The audio and video of EPUB books and their media overlays, with `kitepdf-media` |
| Encryption | Open, edit and create PDF files with a password. New encryption uses AES-256 (revision 6). |
| Editing a PDF | Fill forms, add, change, remove and flatten annotations, stamp pages, insert, remove, rotate and reorder pages, merge documents, and redact content. A redaction removes the content, not only covers it. Edit the content of a page, or remove all of its text. Set attachments, the outline, page labels, the document information and the XMP metadata. Add or remove a password. Add the certificates and revocation data that validate a signature. Read, add and change the objects of the file and the entries of its trailer. Save incrementally, rewrite the whole file, or save it linearized for the web. |
| Editing the other formats | EPUB: metadata, chapters, contents, cover and files. CBZ: metadata and pages. SVG: elements, styles, size and crop. XPS: pages, stamps, outline and metadata. What you do not change keeps its bytes. |
| Creating | PDF, EPUB 3, CBZ, SVG, and XPS or OpenXPS documents, with text in embedded fonts (as a subset), shapes, images, gradients, links, an outline and metadata. A PDF also takes annotations and the tags that a screen reader follows. |
| Converting | A page of any format draws into a PDF, an SVG or an XPS page as vectors, and `convertTo` saves a whole document as PDF, XPS, EPUB, CBZ, SVG or a Kindle file (`.azw3`). A Kindle, FB2, HTML or text book becomes an EPUB. |
| Fonts | KiteFont, a pure-Kotlin font library, reads TrueType, OpenType and CFF fonts, with their kerning, ligatures, marks and right-to-left text |
| Images | ImageKodec, a pure-Kotlin codec library, decodes PNG, JPEG, GIF, BMP, TIFF, WebP, AVIF, JPEG XL, JPEG 2000 and JPEG XR images, and the JBIG2 and CCITT data of PDF files |
| Color | Device color spaces, CalGray and CalRGB, Lab, Indexed, Separation and DeviceN. ICC profiles for gray, RGB and CMYK, with matrix and TRC or with lookup tables, through the rendering intent of the document. A CMYK output intent converts DeviceCMYK. |
| Signing | PDF, XPS and EPUB. `PdfSigner`, `XpsSigner` and `EpubSigner` give your app the bytes to sign, then embed the signature that it makes with its own key. |
| Signature validation | PDF: CMS, CAdES and PKCS #1 signatures and document timestamps, with RSA, ECDSA and EdDSA. The result gives the signer, the certificate chain, the trust in the anchors that you give, and the changes made after signing. XPS and EPUB: XML signatures, with what each one covers. |

The README lists [a few limitations to know about](https://github.com/yuroyami/KitePDF#a-few-limitations-to-know-about). Missing features and known bugs are [open issues](https://github.com/yuroyami/KitePDF/issues).

## Report a rendering problem

If KitePDF renders a document wrong, [open an issue](https://github.com/yuroyami/KitePDF/issues/new) and attach the document.

If a document hangs KitePDF, runs it out of memory, crashes it, or keeps what a redaction should remove, it is a security problem. Report it privately, as [SECURITY.md](https://github.com/yuroyami/KitePDF/blob/main/SECURITY.md) explains, and do not attach the document to a public issue.

## Contributing

Read [CONTRIBUTING.md](https://github.com/yuroyami/KitePDF/blob/main/CONTRIBUTING.md) before you open a pull request. It has the rules of the project and the checks to run before each commit.

## License

KitePDF uses the Apache License 2.0. You can use, change and distribute it in commercial and open-source projects.

KitePDF bundles third-party data, and two pieces of its code follow other code closely, each under its own license:

- The URW base 35 fonts, which draw the 14 standard fonts, under the SIL Open Font License 1.1.
- The DeviceCMYK table of PDFium and a port of its conversion routine, under the BSD-style license of PDFium.
- Shapers that follow HarfBuzz's Indic, USE, Khmer and Myanmar shapers, with its category tables, under HarfBuzz's Old MIT license.
- Tables of the Unicode Character Database and CLDR, under the Unicode License v3.
- The Brotli static dictionary, under MIT, and the HTML named character references, under CC BY 4.0.
- The Adobe Glyph List, under the terms of Adobe.
- The ZapfDingbats glyph list and the CJK CMaps of Adobe, under BSD-3-Clause.
- The encoding indexes of the WHATWG Encoding Standard, under BSD-3-Clause.
- The hyphenation patterns of the hyph-utf8 project, each under the license in its file header.

The [NOTICE](https://github.com/yuroyami/KitePDF/blob/main/NOTICE) file lists each piece with its source.
