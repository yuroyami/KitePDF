# Comics

`kitepdf-cbz` reads, creates and edits comic archives. A CBZ is a ZIP file with one image for each page, and often a `ComicInfo.xml` with the metadata. The module also opens a CBR, CB7 or CBT (RAR, 7z or TAR), and saves it as a CBZ.

| Archive | What opens |
| --- | --- |
| ZIP | every method from Shrink, Reduce and Implode of the first PKZIP versions to DEFLATE64, bzip2, LZMA, XZ and Zstandard, and the encryptions ZipCrypto and WinZip AES |
| RAR | versions 1.5 to 7, compressed, solid and split. A locked archive opens from RAR 3 on |
| 7z | solid, split and locked archives |
| TAR | plain, or in gzip, bzip2, xz or zstd |
| LHA | the `.lzh` and `.lha` files that were common in Japan |

## Open a comic

```kotlin
import io.github.yuroyami.kitepdf.cbz.CbzDocument

val comic = CbzDocument.open(bytes)
println("${comic.metadata.title}: ${comic.pageCount} pages")
```

A `CbzDocument` is a `KiteDocument`, so the viewer and the renderers show it as they show the other formats. `KiteDoc.open` gives one too ([Loading a document](loading.md)). The pages come in the natural order of their file names, so `page2` comes before `page10`.

## Locked comics

Pass the password to `open`. A locked comic without its password, or with a wrong one, throws a `KiteWrongPasswordException` before a page draws:

```kotlin
val comic = CbzDocument.open(bytes, password = "secret")
```

`KiteDoc.open(bytes, password)` does the same.

## Split comics

A large comic can come in several files, such as `comic.part1.rar` and `comic.part2.rar`, `comic.7z.001` and `comic.7z.002`, or `comic.z01` and `comic.zip`. KitePDF asks your app for the other files by their names, with `KiteFileParts`. The reader can pick any of the files.

```kotlin
val folder = File("comics")
val parts = KiteFileParts("comic.part1.rar") { name ->
    File(folder, name).takeIf { it.exists() }?.let(::KiteFileSource)
}
val comic = CbzDocument.open(KiteFileSource(File(folder, "comic.part1.rar")), password = "", parts = parts)
```

`KiteDoc.open(source, parts)` takes them too, for any document, so an app can always pass the folder of a file. When a part is not there, the exception has the reason `PartMissing` and names the part. Keep the sources open while you use the comic, and close them after.

## Solid comics

A 7z or a RAR can pack all pages into one block, and a page then unpacks only after the pages before it. KitePDF reads the sizes of the pages, and the thumbnails of `KiteThumbnailStrip`, in one run over the block, away from the UI thread. The first page draws without waiting for that run. The block itself can be of any size, because only the pages that you look at stay in memory.

## Read the metadata

`comicMetadata` has a property for every field of ComicInfo 2.0 and of the 2.1 draft. It is null when the comic has no `ComicInfo.xml` at its root.

```kotlin
val info = comic.comicMetadata
info?.series
info?.number              // a string: "0.5" and "1a" are valid
info?.writers             // a list
info?.ageRating?.label    // "Everyone 10+"
info?.fields?.get("rack") // a field that KitePDF does not know, by its lowercase name

info?.pages?.forEach { page -> println("${page.image}: ${page.types} ${page.bookmark}") }
val cover = comic.pages[comic.coverIndex]
```

`coverIndex` is the first page of the type `FrontCover`, or page 0. The bookmarks of the pages are the `outline` of the document.

## Create a comic

`CbzBuilder` takes the images in the order of the pages:

```kotlin
import io.github.yuroyami.kitepdf.cbz.CbzBuilder
import io.github.yuroyami.kitepdf.cbz.CbzManga
import io.github.yuroyami.kitepdf.cbz.CbzPageType

val cbz = CbzBuilder()
    .metadata {
        title = "The Storm"
        series = "Kite"
        number = "3"
        writers += "A. Writer"
        manga = CbzManga.YesAndRightToLeft
    }
    .page(cover, type = CbzPageType.FrontCover)
    .page(firstScan, bookmark = "Chapter 1")
    .page(spread, doublePage = true)
    .build()
```

- An image is a JPEG, PNG, GIF, BMP, WebP, TIFF, AVIF or JPEG XL file. It goes into the archive byte for byte. The bytes say what it is, so a JPEG that was called `scan.png` gets the right extension.
- The pages are called `001.jpg`, `002.jpg` and so on. To give them names of your own, pass a `name` with every page, such as `"Chapter 1/01"`. The names must sort in the order of the pages. When they do not, or when a page has none, KitePDF puts a number in front: `001-cover.jpg`.
- `ComicInfo.xml` gets the page count, and the size of each image in bytes and pixels. Without `metadata`, it says nothing else.
- The same calls give the same bytes.

## Metadata

The fields are the same in the builder and in the editor.

| Type | Fields |
| --- | --- |
| Text | `title`, `series`, `number`, `alternateSeries`, `alternateNumber`, `summary`, `notes`, `publisher`, `imprint`, `language`, `format`, `scanInformation`, `mainCharacterOrTeam`, `review`, `gtin`* |
| Whole number | `count`, `volume`, `alternateCount`, `year`, `month`, `day` |
| List of names | `writers`, `pencillers`, `inkers`, `colorists`, `letterers`, `coverArtists`, `editors`, `translators`*, `genres`, `tags`*, `characters`, `teams`, `locations`, `storyArcs`, `storyArcNumbers`*, `seriesGroups` |
| List of web addresses | `web` |
| Other | `blackAndWhite` (yes, no or null), `manga`, `ageRating`, `communityRating` (0 to 5) |

The fields with a star are in the 2.1 draft only. A program that validates against 2.0 refuses a file that has them.

!!! note
    ComicInfo separates names with commas, and has no way to write a comma inside a name. A name such as `"Doe, Jane"` throws `IllegalArgumentException`. Write `"Jane Doe"`.

The rating is rounded to one digit after the point, because the 2.1 draft allows no more.

## Accessibility

A page of a comic is a scan, so a screen reader finds one picture and no text. Its name is the bookmark that `ComicInfo.xml` gives the page, and `page.readingOrder()` also has the type of the page and the language of the comic. In `KiteDocView`, a page without a bookmark says "Image".

Give the pages that matter a bookmark, and set the language. The bookmark is in the outline as well:

```kotlin
val editor = CbzDocument.open(bytes).edit()
editor.metadata { language = "en" }
editor.pageMetadata(0) { type = CbzPageType.FrontCover; bookmark = "Cover: a red kite over the sea" }
```

## Edit a comic

`edit()` gives a `CbzEditor`. The document itself does not change.

```kotlin
val editor = CbzDocument.open(bytes).edit()

editor.metadata { summary = "A kite in a storm." }

editor.removePage(0)
editor.insertPage(4, image, bookmark = "Chapter 2")
editor.addPage(backCover, type = CbzPageType.BackCover)
editor.replacePage(2, betterScan)
editor.movePage(from = 3, to = 1)
editor.pageMetadata(5) { doublePage = true }
editor.setCover(1)

val saved = editor.save()
```

An index means the comic as it is at that call, after the calls before it. `setPageOrder(order)` puts all pages into a new order at once.

### Join and split

```kotlin
// All pages of another comic, or some of them, after the last page
editor.appendPages(secondIssue)
editor.appendPages(thirdIssue, 0..9)

// Pages 10 to 19 as a comic of their own
val part = comic.edit()
part.keepPages(10..19)
part.metadata { title = "Chapter 2" }
val chapter = part.save()
```

A page brings its type, its bookmark and the rest of its record along. The front cover of the other comic becomes an inner cover, so that the comic keeps its own cover.

### What an edit leaves alone

- A page that keeps its image keeps its compressed bytes, also when it moves or gets a new name. A change of the metadata compresses no page again.
- Files that are not pages stay as they are. That includes what a system left there, such as `Thumbs.db` and the `__MACOSX` folder, and the comment of the archive.
- Fields, attributes and comments in `ComicInfo.xml` that KitePDF does not know stay in their places. A field that you do not set stays as the file has it. A damaged `ComicInfo.xml` is written well formed, with what can be read of it.

### What an edit changes on its own

- **File names.** The file names give the order of the pages. A page that is added or moved gets a name between its neighbours, such as `page07_1.jpg`, in the folder of the page before it. The other pages keep their names. Only where no name fits between two pages do more of them get new ones.
- **The page list.** `PageCount`, and the `Pages` list when the file has one, follow the pages.
- **A new `ComicInfo.xml`.** A comic without one gets it when you set metadata, or give a page a type, a bookmark, a key or a double page. Adding, moving or removing pages alone does not add it.

## Convert a CBR to a CBZ

Open it, and save it:

```kotlin
val cbz = CbzDocument.open(cbrBytes).edit().save()
```

This also works for CB7 and CBT, and you can edit on the way. All files of the archive come along. Only the entries of empty folders are left out. A file that cannot be decoded ends the save with a `KiteFormatException` that names it, so a comic never loses a page in silence.

## Large comics

A comic from a `KiteByteSource` is read when a page is needed, and `saveTo` writes in pieces. So a comic larger than the heap can be edited:

```kotlin
val editor = CbzDocument.open(source).edit()
editor.removePage(0)
FileOutputStream(target).use { out ->
    editor.saveTo { bytes, offset, length -> out.write(bytes, offset, length) }
}
```

Do not write over the file that you opened, because its pages are read while the new file is written. Save to another file, then replace the first one.

`CbzBuilder.write` sends each image to a sink when its page is added, so the builder keeps none of them:

```kotlin
CbzBuilder.write({ bytes, offset, length -> out.write(bytes, offset, length) }) {
    metadata { title = "Scans" }
    for (file in scans) page(file.readBytes())
}
```

To save a document of another format as a comic, see [Converting between formats](converting.md#to-cbz).

The builder takes an image as a source too, or as a function that loads it. It calls the function once to check the image, and once more when it writes the comic:

```kotlin
val builder = CbzBuilder()
for (file in scans) builder.page { file.readBytes() }
builder.buildTo { bytes, offset, length -> out.write(bytes, offset, length) }
```

### Save a small change in place

`saveInPlace` writes only what changed, behind the end of the file that the comic was opened from. A new title for a file of hundreds of megabytes then takes a few kilobytes:

```kotlin
KiteFileTarget(file).use { editor.saveInPlace(it) }
```

No byte that is there now changes. When a write fails, KitePDF cuts the file to its old length, and it opens as before. What you replaced or removed stays in the file until the next `saveTo` into a new file: no reader shows it, but a tool can find it. So use `saveTo` when you take out something private.

A comic that is split, cut off or damaged, and one in a RAR, 7z, TAR or LHA archive, cannot be changed in place. `KiteFileTarget` is on the JVM, Android and the native targets. On another target, or for a file that your app reaches another way, implement `KiteByteTarget`.

## Limits

- KitePDF checks the header of an image, and does not decode all of it. An image that is damaged further on goes into the comic. Its page shows the rows that can be read, or a grey box when there are none.
- An image file can have up to 128 MiB, which is also what the reader takes.
- `KiteDoc` takes a ZIP for a comic when it has images and a `ComicInfo.xml` at its root, or when all its files are images, apart from `Thumbs.db`, `desktop.ini` and hidden files. A ZIP with a `readme.txt` and without a `ComicInfo.xml` opens with `CbzDocument.open` and not with `KiteDoc.open`.
- KitePDF does not write RAR, 7z or TAR.
