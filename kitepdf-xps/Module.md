# Module kitepdf-xps

Reads, creates and edits XPS and OpenXPS packages, the fixed-page format of [ECMA-388](https://ecma-international.org/publications-and-standards/standards/ecma-388/). It knows the Microsoft XPS namespace of 2005 and the OpenXPS namespace.

`XpsDocument.open(bytes)` opens a package, and `KiteDoc` of the umbrella artifact recognizes it as `KiteDocFormat.Xps`. An `XpsDocument` is a `KiteDocument`, so the viewer, the renderers, search and text selection work on it as on the other formats.

`XpsBuilder` creates a document, and also saves pages of any `KiteDocument` as XPS. `XpsDocument.edit()` gives an `XpsEditor`, which changes pages, metadata and the outline and keeps the rest of the file as it is. `XpsCanvas` is the canvas behind both, for an app that draws by itself.

`XpsDocument.signatures` checks the digital signatures of a document, and `XpsSigner` signs one with a key that stays in your app.

See [XPS and OpenXPS](https://yuroyami.github.io/KitePDF/xps/) for what it renders and writes.
