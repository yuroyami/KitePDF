# Module kitepdf-javascript

Runs the JavaScript of PDF forms, EPUB books and SVG images on the QuickJS engine of KiteJS.

- `PdfScriptRunner` runs the scripts of a PDF document: its form actions, calculations, formats and validations. `PdfScriptPolicy` sets its limits.
- `EpubScriptRunner` runs the scripts of an EPUB chapter against the DOM of `kitepdf-epub`. `EpubScriptPolicy` sets its limits.
- `SvgScriptRunner` runs the scripts of a standalone SVG against the same DOM, with the limits of `EpubScriptPolicy`.
- `KiteJsScriptEngine` wraps a KiteJS engine. A runner opens one itself, unless you pass an engine of your own.

See [JavaScript](https://yuroyami.github.io/KitePDF/javascript/).
