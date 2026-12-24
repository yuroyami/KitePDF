# KitePDF

A pure-Kotlin document engine for Kotlin Multiplatform. You can read, create, edit and render PDF files, EPUB 2 and 3 books (audio and video included), CBZ comics, SVG images, and XPS or OpenXPS documents, and save a document of one format as another, all from `commonMain`. PDF forms, EPUB books and SVG images run their own JavaScript.

```kotlin
val doc = PdfDocument.open(bytes)

// Read
val text = doc.pages[0].extractText()

// Edit
val redacted = doc.edit().apply {
    redactRegion(doc.pages[0], KiteRectangle(72.0, 700.0, 320.0, 720.0))
}.saveRewritten()

// Create
val fresh = PdfBuilder()
    .page { text(StandardFont.Helvetica, 24.0, 72.0, 720.0, "Hello, world!") }
    .build()
```

<div class="grid cards" markdown>

- :material-rocket-launch: **New here?** [Get started](getting-started.md)
- :material-book-open-variant: **Reading EPUBs?** [Reflowable EPUB 2 and 3](epub.md)
- :material-code-braces: **Looking for a signature?** [API reference](https://yuroyami.github.io/KitePDF/api/)

</div>

## Why KitePDF

KitePDF is a single engine written in Kotlin from the parser up. Its parser, layout and text engine are the same common Kotlin on Android, iOS, the desktop JVM, macOS, Linux, Windows and the web, with no platform PDF engine or web view. The pixels depend on the canvas a page draws on, as [How the renderers draw](rendering.md#how-the-renderers-draw) explains, and three optional artifacts load native code: `kitepdf-javascript` (QuickJS), `kitepdf-skia-renderer` (Skiko) and `kitepdf-media` (FFmpeg).

That means the logic lives in `commonMain` instead of being handed off to a different engine on each platform through expect/actual, which in many cases leads to inconsistent behavior.

| Format | View in Compose | Render to image | Edit | Create | JavaScript |
| --- | :---: | :---: | :---: | :---: | :---: |
| **PDF** | ✓ | ✓ | ✓ | ✓ | ✓ |
| **EPUB 2 and 3** | ✓ | ✓ | ✓ | ✓ | ✓ |
| **CBZ** | ✓ | ✓ | ✓ | ✓ | n/a |
| **SVG** | ✓ | ✓ | ✓ | ✓ | ✓ |
| **XPS and OpenXPS** | ✓ | ✓ | ✓ | ✓ | n/a |

## Install

```kotlin
commonMain.dependencies {
    implementation("io.github.yuroyami:kitepdf:0.15.0")
}
```

The `kitepdf` artifact holds every format. [Getting started](getting-started.md) lists the optional artifacts (the Compose viewer, the headless renderers, JavaScript, media playback and network loading) with what each one needs.

!!! note "Not using Kotlin Multiplatform?"
    The same artifacts work in a plain Android or JVM project. Add them to your normal `dependencies { }` block.

## Guides

| Guide | What it covers |
| --- | --- |
| [Getting started](getting-started.md) | Install, open a first document and show it |
| [Loading a document](loading.md) | Every source KitePDF can open, and how it detects the format |
| [Compose viewer](compose-viewer.md) | `KiteDocView`: layouts, zoom, render modes, navigation, export |
| [Reading PDFs](reading.md) | Text, metadata, outlines, annotations, forms, encryption |
| [Reading EPUBs](epub.md) | Pagination, reader settings, search, typography |
| [EPUB audio and video](media.md) | Playback of `<audio>`, `<video>` and media overlays |
| [Creating PDFs](writing.md) | The builder DSL, fonts, images, and pages of any other format |
| [Editing and redaction](editing.md) | Forms, stamps, page changes, redaction, saving |
| [Creating and editing EPUBs](writing-epub.md) | A new book, changes to a book, FB2, Kindle and HTML books as EPUB |
| [Comics](comics.md) | CBZ: `ComicInfo.xml`, a new comic, changes to a comic, CBR and CB7 as CBZ |
| [SVG](svg.md) | A new image, changes to an image, any page as SVG, animation |
| [XPS and OpenXPS](xps.md) | Read, create and edit XPS documents |
| [Converting between formats](converting.md) | Any document as PDF, XPS, CBZ, EPUB or SVG |
| [Headless rendering](rendering.md) | A page of any format to PNG, JPEG, `Bitmap` or `NSData` without a UI |
| [JavaScript](javascript.md) | The scripts of PDF forms, EPUB books and SVG images |
| [Recipes](recipes.md) | Short patterns for common tasks |
| [Platform support](platforms.md) | What runs where |
