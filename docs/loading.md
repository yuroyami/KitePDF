# Loading a document

`KiteDoc.open(bytes)` and the calls that take a file, a stream or a URL hold the whole document in memory as one array. A `KiteByteSource` does not: the reader takes the parts that it needs from it. Opening a big book is still quick, because KitePDF reads only the container, the package file and the table of contents at first, and lays out each chapter when the reader gets to it (see [Opening at a saved position](compose-viewer.md#opening-at-a-saved-position)). `PdfDocument.open`, `EpubDocument.open`, `CbzDocument.open` and `XpsDocument.open` also take a `KiteByteSource`, which reads the file at an offset when the reader needs it: each object and stream of a PDF, and each entry of an archive when a chapter, a page or a part needs it (see [Reading PDFs](reading.md#opening-a-file-larger-than-the-heap) and [EPUB](epub.md) for an example source over a file). `KiteDoc.open` takes a `KiteByteSource` too and picks the format from its first bytes. SVG, FB2, MOBI and HTML have no reader on a source, so `KiteDoc` reads those whole, up to `maxWholeBytes`. `KiteDoc.openUrlRanged` in `kitepdf-net` opens a URL the same way, by HTTP range requests (see [Remote URL](#remote-url)).

## When you know the format

Call the reader of that format directly. You don't need the `kitepdf` umbrella artifact for this.

```kotlin
// Each one throws on a file it cannot read
val pdf = PdfDocument.open(bytes)
val book = EpubDocument.open(bytes)
```

## When you don't

`KiteDoc` detects the format from the bytes and gives you a `KiteDocument`, which is what the Compose viewer and the shared search, selection and outline APIs take.

```kotlin
import io.github.yuroyami.kitepdf.document.KiteDoc

val doc = KiteDoc.open(bytes)
KiteDocView(doc, Modifier.fillMaxSize())
```

You can also check the format without opening anything:

```kotlin
when (KiteDoc.formatOf(bytes)) {
    KiteDocFormat.Pdf -> { }
    KiteDocFormat.Epub -> { }
    KiteDocFormat.Cbz -> { }
    KiteDocFormat.Svg -> { }
    KiteDocFormat.Xps -> { }
    KiteDocFormat.Fb2 -> { }
    KiteDocFormat.Mobi -> { }
    KiteDocFormat.Chm -> { }
    KiteDocFormat.Html -> { }
    KiteDocFormat.Text -> { } // never the answer: see below
    null -> { }
}
```

| Format | KitePDF detects it when |
| --- | --- |
| PDF | the first kilobyte holds a `%PDF-` marker (bytes before the marker are allowed) |
| EPUB | the file is a ZIP whose first entry is the OCF `mimetype`, or a ZIP that holds `META-INF/container.xml` |
| XPS and OpenXPS | the file is a ZIP whose package relationships lead to a fixed document sequence |
| CBZ | the file is any other ZIP whose entries are all images (hidden files and `ComicInfo.xml` do not count) |
| FB2 | the root element is `FictionBook`, or the file is a ZIP that holds such a file |
| MOBI and AZW3 | the file is a Palm database whose type is `BOOKMOBI` |
| CHM | the file starts with `ITSF` |
| HTML | the first kilobyte starts with an HTML doctype or an `<html>` element, after any XML prolog |
| SVG | the first 512 bytes hold an `<svg>` element, or the root element after the XML prolog, within the first 64 KiB, is `svg` |

Plain text has no signature, so `formatOf` never answers `KiteDocFormat.Text`. Open a text file by name, with `EpubDocument.openText`.

Comics in RAR, 7z, TAR and LHA archives open too, and so does a TAR in gzip, bzip2, xz or zstd. `formatOf` answers null for them, and `open` gives a `CbzDocument` (see [Comics](comics.md)).

KitePDF checks a ZIP for EPUB, then XPS, then FB2, then CBZ. It checks any other file for PDF, then MOBI, CHM, SVG, FB2 and HTML. When no format matches, `KiteDoc.open` still tries the bytes as a damaged PDF, because the PDF reader can rebuild a file that lost its header. [XPS and OpenXPS](xps.md) explains how an XPS package is found.

!!! note "Which artifact"
    `KiteDoc` is in the `kitepdf` umbrella artifact, because only that artifact sees every format. With `kitepdf-pdf`, `kitepdf-epub`, `kitepdf-cbz`, `kitepdf-svg` or `kitepdf-xps` alone, you open the document through the reader of that format.

Each format takes its own options and ignores the options of the others:

```kotlin
// The password of an encrypted PDF, or of a locked comic: a CBZ, a CBR or a CB7
KiteDoc.open(bytes, password = "secret")

// The layout settings of an EPUB
KiteDoc.open(bytes, epubSettings = EpubSettings(fontSize = 15.0))
```

## When a document does not open

`open` throws a `KiteFormatException` or a `KiteWrongPasswordException`. The `reason` of both says what an app can offer:

| Reason | What it means | What an app can offer |
| --- | --- | --- |
| `Damaged` | the file has the right format, and its data is wrong | nothing more than another copy of the file |
| `CutOff` | the file stops before its end, as a broken download does | a new download |
| `Unsupported` | KitePDF does not read this format, or a feature of it such as DRM | another app |
| `TooLarge` | the file, or one part of it, is over a limit | a larger `maxBytes` or `maxWholeBytes`, when the device has the memory |
| `PasswordNeeded` | the document is locked, and the password is missing or wrong | a field for the password. The exception is a `KiteWrongPasswordException` |
| `PartMissing` | the comic is split into several files, and one is not there. The message names it | the missing file (see [Comics](comics.md#split-comics)) |
| `ReadFailed` | the disk, the network or the server failed, and says nothing about the file | another try |

```kotlin
try {
    show(KiteDoc.open(source, password))
} catch (e: KiteWrongPasswordException) {
    askForPassword()
} catch (e: KiteFormatException) {
    when (e.reason) {
        KiteFailureReason.CutOff, KiteFailureReason.ReadFailed -> offerRetry()
        KiteFailureReason.PartMissing -> askForFile(e.message)
        else -> showError(e.message)
    }
}
```

### A file that is cut off

A CBZ, EPUB or XPS file without its end still opens when the part that is there holds a page. `isCutOff` of the document is then true. A comic has the pages whose data is whole, and a book has the chapters whose files are whole. `EpubDocument.missingChapters` lists the others:

```kotlin
val book = KiteDoc.open(bytes)
if (book.isCutOff) offerNewDownload((book as? EpubDocument)?.missingChapters)
```

A file that is cut off before the end of its first page throws, and the reason is `CutOff`.

## Every source

| Source | Call | Platforms |
| --- | --- | --- |
| Byte array | `KiteDoc.open(bytes)` | all |
| Base64 text or a `data:` URI | `KiteDoc.openBase64(text)` | all |
| File path | `KiteDoc.openFile(path)` | JVM, Android, Apple, Linux, Windows, Android Native |
| `java.io.File` | `KiteDoc.open(file)` | JVM, Android |
| `InputStream` | `KiteDoc.open(stream)` | JVM, Android |
| Android content `Uri` | `KiteDoc.open(context, uri)` | Android |
| `NSData` | `KiteDoc.open(data)` | Apple |
| `NSURL` | `KiteDoc.open(url)` | Apple |
| Remote URL | `KiteDoc.openUrl(url, client)` | with `kitepdf-net` |

A browser has no file system, so JS and Wasm have no file path call. Read the bytes with the browser's own API (a `File` from an `<input>`, `fetch` or OPFS) and pass them to `KiteDoc.open(bytes)`.

### Base64

`openBase64` takes a bare payload or a whole `data:` URI, in the standard or the URL-safe alphabet, with or without padding, and it ignores line breaks. That covers what a JSON API, an `<embed>` tag or a clipboard paste hands you.

```kotlin
KiteDoc.openBase64("JVBERi0xLjcKJc...")
KiteDoc.openBase64("data:application/pdf;base64,JVBERi0xLjcKJc...")
```

### Android file picker

`ACTION_OPEN_DOCUMENT` gives back a `content://` Uri, which has no file path, so KitePDF reads it through the content resolver:

```kotlin
val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    uri ?: return@registerForActivityResult
    val doc = KiteDoc.open(this, uri)
}
pick.launch(arrayOf("application/pdf", "application/epub+zip"))
```

!!! tip
    This call reads the whole document into memory. Call it off the main thread for a large file.

### Remote URL

Network loading is in its own artifact, so Ktor enters your build only when you add `kitepdf-net`.

!!! warning
    `kitepdf-net` needs a Ktor client engine. Without one, the build fails.

```kotlin
dependencies {
    implementation("io.github.yuroyami:kitepdf-net:0.16.1")

    // Or the OkHttp, Darwin or Js engine
    implementation("io.ktor:ktor-client-cio:3.6.3")
}
```

```kotlin
import io.github.yuroyami.kitepdf.net.openUrl

// Your engine, with your own configuration
val client = HttpClient()
val doc = KiteDoc.openUrl("https://example.com/book.epub", client)
```

`openUrl` downloads on the client's engine and parses on `Dispatchers.Default`, so you can call it from the main thread.

KitePDF keeps the whole download in memory, so it stops a download at 128 MiB. You can set a lower or a higher limit with `maxBytes`, which KitePDF checks against both the `Content-Length` header and the bytes it receives:

```kotlin
val doc = KiteDoc.openUrl(url, client, maxBytes = 32 * 1024 * 1024)
```

The client stays yours (KitePDF neither creates nor closes it), which keeps timeouts, retries, authentication and logging under your control. Headers for one request go in the trailing block:

```kotlin
KiteDoc.openUrl(url, client) { header("Authorization", "Bearer $token") }
```

For a large file, `openUrlRanged` fetches only the parts that KitePDF reads, by HTTP range requests, so page 1 of a large PDF shows before the rest of the file arrives, and a file larger than the heap opens:

```kotlin
import io.github.yuroyami.kitepdf.net.openUrlRanged

val doc = KiteDoc.openUrlRanged("https://example.com/manual.pdf", client)
```

It asks for the first 64 KiB with a `Range` header. When the server answers with that part and the file's size, KitePDF reads the document through requests of 64 KiB, each made when a page, an image or a chapter needs its bytes, on the thread that reads it. When the server ignores the header, `openUrlRanged` downloads the whole file as `openUrl` does. The file must not change while you read it. `openUrlRanged` is not on JS and Wasm, where a read cannot wait for a request.

For a comic, `openUrlArriving` shows the first page of a CBZ as soon as it has arrived, and goes on with the download. It needs nothing special of the server, and it runs on every target of `kitepdf-net`:

```kotlin
import io.github.yuroyami.kitepdf.net.openUrlArriving

val comic = KiteDoc.openUrlArriving("https://example.com/comic.cbz", client, scope = viewModelScope)
```

The viewer takes the other pages as they arrive, in the order of their names, and keeps the page that is on the screen. `isComplete` is false until the download ends. When it fails in the middle, the comic keeps the pages that arrived, and `arrivalFailure` has the error. `onRevision` calls you after each change. A document of another format opens after the download, as `openUrl` gives it. With a network client other than Ktor, hand the bytes to a `CbzArrival` of `kitepdf-cbz` yourself.

When you want the raw bytes (to cache or hash them first), `KiteDoc.downloadBytes(url, client)` gives you the body with the same limit. An error message never shows the user name, password, query or fragment of the URL, and cancelling the coroutine also stops the download.

A book can also name images and fonts by URL. `EpubResourceFetcher(client)` fetches them on the same client, over `https` only and up to 16 MiB each, once you put it in the book's settings (see [Resources on the web](epub.md#resources-on-the-web)):

```kotlin
val settings = EpubSettings(resourceFetcher = EpubResourceFetcher(client))
val doc = KiteDoc.openUrl("https://example.com/book.epub", client, epubSettings = settings)
```

Ktor does not ship for Android Native or WASI, so `kitepdf-net` does not either.

## Coming back to the same place

A `KiteBookmark` keeps the reading position, even when the font size, the page size or the margins change in between. [Opening at a saved position](compose-viewer.md#opening-at-a-saved-position) shows how the viewer opens a book at a bookmark. [Changing settings without losing the place](epub.md#changing-settings-without-losing-the-place) shows how to lay out a book again at a new size, without reading the file again.
