# Module kitepdf-svg

SVG support. It opens a standalone `.svg` or `.svgz` file as a document with one page, drawn as vectors at the viewport of the file.

It writes too. `SvgBuilder` makes an image, `SvgDocument.edit()` changes one and keeps what it does not change byte for byte, and `KitePage.toSvg()` saves a page of any format as SVG. `SvgCanvas` is the canvas behind that.

An SVG with SMIL or CSS animations moves: `KitePage.motion` gives its page at any time.

It also holds the SVG renderer that the EPUB reader uses for the SVG in a book. The renderer covers `<use>`, `<symbol>`, `<image>`, `<text>`, gradients, patterns, `clip-path`, `mask` and `filter`. A filter needs a canvas with raster steps. A canvas without raster steps draws the element without its filter.

A page gives a screen reader its named parts and its text in order, by SVG Accessibility API Mappings 1.0. `SvgSemantics` gives the name, the description and the role of one element.

`SvgDocument.isScripted` tells whether an SVG carries scripts. `SvgScriptRunner` of `kitepdf-javascript` runs them, and the page then shows what they made of the picture.

Add it with `kitepdf`, or on its own.
