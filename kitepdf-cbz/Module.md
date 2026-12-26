# Module kitepdf-cbz

The reader and the writer for CBZ comic archives. A ZIP file of images becomes a document with one page for each image. A CBR, CB7 or CBT opens too.

- The pages come in natural file-name order, so `page2` comes before `page10`.
- The page sizes come from the image headers, so opening the archive decodes no image.
- A `ComicInfo.xml` at the root gives the title, the writers, the language, the reading direction and the page bookmarks to the common document API. `CbzDocument.comicMetadata` has every field of ComicInfo 2.0 and of the 2.1 draft, and also keeps the fields and page attributes that it does not know. The metadata loads when you first ask for it. A damaged or missing `ComicInfo.xml` does not stop the comic from opening.
- Packaging files, such as `Thumbs.db` and hidden files, are skipped.
- `CbzBuilder` makes a comic from images, with metadata, page types and bookmarks.
- `CbzDocument.edit()` gives a `CbzEditor`. It changes the metadata, adds, moves, replaces and removes pages, joins comics and splits them. What it does not change keeps its bytes. A CBR, CB7 or CBT is saved as a CBZ.

The module depends only on `kitepdf-core`. Add it with `kitepdf`, or on its own.
