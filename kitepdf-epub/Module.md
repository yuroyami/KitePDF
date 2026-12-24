# Module kitepdf-epub

The reader and writer for EPUB 2 and 3 books, on the same core as the PDF engine.

It reads the container and the package, applies the HTML and CSS cascade with web fonts (WOFF and WOFF2), and lays out the chapters into pages, with hyphenation, CJK text and vertical writing. A fixed-layout chapter keeps its own page size. A reflowable chapter flows over pages of the size that the reader picks. The module also holds the DOM that the scripts of a book use with `kitepdf-javascript`.

`EpubBuilder` makes a new EPUB 3 book, and `EpubDocument.edit()` changes one: its metadata, cover, chapters, files and navigation. A book opened from FB2, Kindle, HTML or text saves as an EPUB the same way.

`EpubDocument.signatures` checks the digital signatures of a book, and `EpubSigner` signs one with a key that stays in your app.

See [Reading EPUBs](https://yuroyami.github.io/KitePDF/epub/) and [Creating and editing EPUBs](https://yuroyami.github.io/KitePDF/writing-epub/).
