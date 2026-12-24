# Module kitepdf

The umbrella artifact. It brings the readers, the builders and the editors of every format (PDF, EPUB, CBZ, SVG, and XPS or OpenXPS) in one dependency.

It adds `KiteDoc`, which opens a document when you do not know its format, and `convertTo`, which saves a document of one format as another. It also draws shaped text and paragraphs on the pages of `PdfBuilder` and `XpsBuilder`. See [Converting between formats](https://yuroyami.github.io/KitePDF/converting/). When you need one format only, add its artifact, such as `kitepdf-pdf` or `kitepdf-xps`, and call its own `open` function. See [Loading a document](https://yuroyami.github.io/KitePDF/loading/).
