# Headless rendering

Headless rendering turns a page into an image without a UI: for thumbnails, server previews or test screenshots.

## Any page, on every target

`toPng` gives the image of a page of any format, in common code. It needs no renderer artifact and no platform code:

```kotlin
import io.github.yuroyami.kitepdf.core.toPng
import io.github.yuroyami.kitepdf.document.KiteDoc

val document = KiteDoc.open(bytes)                      // PDF, EPUB, comic, SVG or XPS
val png: ByteArray = document.pages[0].toPng(scale = 2.0)
```

| Call | Returns |
| --- | --- |
| `page.toRaster(scale)` | A `KiteRaster`: the pixels as ARGB ints |
| `page.toPng(scale)` | PNG bytes |
| `page.toJpeg(scale, quality)` | JPEG bytes. JPEG has no alpha, so the image is opaque. |
| `page.toWebp(scale, quality)` | WebP bytes. `lossless = true` keeps every pixel. A side has at most 16,383 pixels. |
| `page.toAvif(scale, quality)` | AVIF bytes |
| `page.toJxl(scale, quality)` | JPEG XL bytes |
| `page.rasterGeometry(scale)` | The size in pixels and the matrix, for a canvas of your own |

- `scale` is in pixels for each point, so it is the resolution divided by 72. An SVG counts in CSS pixels, of which 96 make an inch: `scale = 96.0 / 72.0` gives its image at its own size in pixels.
- `background` is an `RgbColor` and is white unless you pass one. Null gives a transparent image.
- `theme` draws the page in a [reader theme](compose-viewer.md#colors-and-themes), such as `ReaderTheme.Dark`, on the paper of the theme.
- Text in a font that the document does not carry draws in the bundled faces of the standard 14 PDF fonts, which cover the Latin script. A character that they lack stays blank. Pass `hostOutlines` to give the outlines of a font of your own, or use the renderer of the platform, which has the fonts of the system.
- `cancellation` stops a long page (see [Cancel a render](#cancel-a-render)).

The page draws in plain Kotlin, on the thread that calls. It takes two to four times as long as `AwtPdfRasterizer` on the JVM. At `scale = 2.0`, a page of text took 76 ms against 19 ms, an A4 scan at 300 dpi 240 ms against 95 ms, and a dense map 383 ms against 152 ms. For many pages, use the renderer of the platform.

One page of text in each format, 800 x 1280 pixels, a page of *Pride and Prejudice* at `scale = 2.0`, with the quality that each call has by default:

| Format | Size | Time to draw and encode |
| --- | --- | --- |
| PNG | 207 KB | 0.2 s |
| JPEG, quality 90 | 203 KB | 0.1 s |
| JPEG XL, quality 90 | 142 KB | 1.1 s |
| WebP without loss | 101 KB | 1.2 s |
| WebP, quality 80 | 89 KB | 0.7 s |
| AVIF, quality 50 | 70 KB | 1.4 s |

The times are from one machine that did other work too. The numbers of the qualities do not mean the same in two formats. When `cancellation` reads true, `toWebp`, `toAvif` and `toJxl` throw a `CancellationException`, because a large image takes long to encode.

## Choose a renderer

| Renderer | Artifact | Targets | Takes |
| --- | --- | --- | --- |
| `KitePage.toPng`, `toJpeg`, `toRaster` | Every format artifact | Every target | Any `KitePage` |
| `AwtPdfRasterizer` | `kitepdf-native-renderer` | JVM | Any `KitePage` |
| `AndroidPdfBitmapRenderer` | `kitepdf-native-renderer` | Android | Any `KitePage` |
| `ApplePdfRasterizer` | `kitepdf-native-renderer` | iOS, macOS, tvOS | Any `KitePage` |
| `Canvas2dPageRasterizer` | `kitepdf-native-renderer` | JS | Any `KitePage` |
| `PdfPageRasterizer` | `kitepdf-skia-renderer` | JVM, Android, iOS, macOS, Linux, JS, Wasm | Any `KitePage` |
| `KitePageRasterizer` | `kitepdf-compose-viewer` | Every Compose target | Any `KitePage` |

`kitepdf-native-renderer` draws with the canvas of each platform, so it adds no graphics library to your app. `kitepdf-skia-renderer` draws with Skia, so the output is the same on every target. In a Compose app, use [`KitePageRasterizer`](compose-viewer.md#render-a-page-yourself).

The rasterizers share these rules:

- `scale` is pixels per point. `1.0` gives 72 dpi and `2.0` gives 144 dpi. For a given dpi, pass `dpi / 72.0`.
- The size of the image comes from the shown box of the page. For a PDF page, its crop box, its rotation and its user unit count. `page.rasterGeometry(scale)` gives the size before you render.
- An image of more than 40 million pixels throws `IllegalArgumentException` before the rasterizer allocates memory. A `scale` that is not finite or not positive throws too. Pass `maxPixels` for another limit.
- `theme` draws a page of any format in a [reader theme](compose-viewer.md#colors-and-themes), on the paper of the theme instead of `background`.

!!! warning
    Keep a pixel limit when you render documents that you do not trust. A page can declare any size, and a large raster can stop your process.

## JVM: AWT

`AwtPdfRasterizer` uses AWT and ImageIO, which the JDK has, so it needs no native library:

```kotlin
dependencies {
    implementation("io.github.yuroyami:kitepdf-native-renderer:0.16.0")
}
```

```kotlin
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.nativerenderer.AwtPdfRasterizer
import io.github.yuroyami.kitepdf.openFile
import java.io.File

val pdf = PdfDocument.openFile("sample.pdf")
val pngBytes = AwtPdfRasterizer.encodeToPng(pdf.pages[0], scale = 2.0)
File("preview.png").writeBytes(pngBytes)
```

| Method | Returns |
| --- | --- |
| `renderToImage(page, scale, background)` | A `BufferedImage` of type `TYPE_INT_ARGB`, to change or to draw somewhere else |
| `encodeToPng(page, scale, background)` | PNG bytes |
| `encodeToJpeg(page, scale, background)` | JPEG bytes. JPEG has no alpha, so the image is opaque. |

`background` is a `java.awt.Color` and is white unless you pass one. `Color(255, 255, 255, 0)` gives a transparent PNG.

## Android: Bitmap

`AndroidPdfBitmapRenderer` returns an `ARGB_8888` `Bitmap`. Render off the main thread:

```kotlin
import android.graphics.Bitmap
import android.graphics.Color
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.nativerenderer.AndroidPdfBitmapRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun thumbnail(page: KitePage): Bitmap = withContext(Dispatchers.Default) {
    AndroidPdfBitmapRenderer.renderToBitmap(page, scale = 1.5, background = Color.WHITE)
}
```

- `background` is an Android color int (`0xAARRGGBB`).
- In Compose, `bitmap.asImageBitmap()` shows the result in an `Image`.
- The bitmap is yours. Call `recycle()` on bitmaps that you no longer need when you render many pages.

## Apple: CoreGraphics

`ApplePdfRasterizer` renders with CoreGraphics and encodes with ImageIO:

```kotlin
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.nativerenderer.ApplePdfRasterizer
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.writeToURL

fun savePreview(page: KitePage) {
    val pngData = ApplePdfRasterizer.renderToPngData(page, scale = 2.0) ?: return
    val documents = NSFileManager.defaultManager
        .URLsForDirectory(NSDocumentDirectory, NSUserDomainMask)
        .first() as NSURL
    val fileUrl = documents.URLByAppendingPathComponent("preview.png") ?: return
    pngData.writeToURL(fileUrl, atomically = true)
}
```

- `renderToPngData` returns PNG bytes as `NSData`. It returns null when CoreGraphics cannot make the bitmap or the encoder.
- `backgroundR`, `backgroundG`, `backgroundB` and `backgroundA` set the background, each from 0.0 to 1.0. `backgroundA = 0.0` gives a transparent PNG.
- To draw into a view, make a `CoreGraphicsCanvas` over the current `CGContext` instead.

## Skia on every platform

`kitepdf-skia-renderer` draws with Skia through Skiko, the Kotlin binding of Skia:

```kotlin
dependencies {
    implementation("io.github.yuroyami:kitepdf-skia-renderer:0.16.0")
}
```

!!! warning "Android needs an extra repository"
    On Android, this artifact needs `org.jetbrains.skiko:skiko-android`. JetBrains publishes it to the Compose dev repository, not to Maven Central. Without the repository, the build fails with `Could not find org.jetbrains.skiko:skiko-android`. Add it:

    ```kotlin
    repositories {
        maven("https://packages.jetbrains.team/maven/p/cmp/dev")
    }
    ```

    On Android, `kitepdf-native-renderer` needs no extra repository and adds no Skia library.

!!! warning "The JVM needs the native Skia library"
    On the JVM, Skiko loads a native library for each operating system and processor. A Compose Desktop app has it already. Without Compose, add the runtime for each system that runs your app, or `skiko-awt-runtime-all` for all of them. Use the Skiko version of KitePDF (0.156.1 for KitePDF 0.15.0):

    ```kotlin
    dependencies {
        implementation("org.jetbrains.skiko:skiko-awt-runtime-linux-x64:0.156.1")
    }
    ```

```kotlin
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.openFile
import io.github.yuroyami.kitepdf.skia.PdfPageRasterizer
import java.io.File

val pdf = PdfDocument.openFile("sample.pdf")
val page = pdf.pages[0]

// PNG bytes in one call
val pngBytes = PdfPageRasterizer.encodeToPng(page, scale = 2.0)
File("preview.png").writeBytes(pngBytes)

// A Skia Image, which holds memory outside the Java heap
val image = PdfPageRasterizer.renderToImage(page, scale = 2.0)
image.close()
```

- `renderToImage` returns a Skia `Image`. Call `close()` on it when you are done, because the garbage collector does not see its memory. `encodeToPng` closes its image itself.
- `background` is a Skia color int (`0xAARRGGBB`) and is white unless you pass one. `0` gives a transparent image.

The same methods take a page of any format, with a `theme`:

```kotlin
val png = PdfPageRasterizer.encodeToPng(bookPage, scale = 2.0, theme = ReaderTheme.Dark)
```

`EpubPageRasterizer` has these methods for an `EpubPage` only, and gives the same image.

### Skia on Linux native

On `linuxX64` and `linuxArm64`, Skia's library draws text with the system's fontconfig and FreeType and needs libGL, and a program must link them itself. Without them, the link of the program fails with undefined symbols such as `FcPatternGetString`. Install their development packages (`libfontconfig-dev`, `libfreetype-dev` and `libgl1` on Debian and Ubuntu) and pass the libraries to the linker, as kitepdf-skia-renderer's own tests do:

```yaml
settings@linuxX64:
  kotlin:
    freeCompilerArgs: [ -linker-option, -L/usr/lib/x86_64-linux-gnu, -linker-option, -lfontconfig, -linker-option, -lfreetype, -linker-option, -l:libGL.so.1 ]
```

### Skia on the web

On JS and Wasm, the API is the same. Skia adds its WebAssembly module, `skiko.wasm`, to your app: about 9 MB before compression. When a small download matters more than the same output on every platform, use [Canvas2D](#web-canvas2d).

## Web: Canvas2D

`Canvas2dPageRasterizer` draws a page onto an HTML canvas of its own, with no extra download:

```kotlin
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.nativerenderer.Canvas2dPageRasterizer
import kotlinx.browser.document

fun showPage(page: KitePage) {
    val canvas = Canvas2dPageRasterizer.renderToCanvas(page, scale = 2.0)
    document.body?.appendChild(canvas)
}
```

To draw on a canvas that you have, use `Canvas2dCanvas` with its 2D context:

```kotlin
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.rasterGeometry
import io.github.yuroyami.kitepdf.nativerenderer.Canvas2dCanvas
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement

fun drawPage(page: KitePage, element: HTMLCanvasElement) {
    val geometry = page.rasterGeometry(scale = 2.0)
    element.width = geometry.widthPx
    element.height = geometry.heightPx
    val context = element.getContext("2d") as CanvasRenderingContext2D
    page.renderTo(Canvas2dCanvas(context), geometry.deviceCtm)
}
```

To save the result as a PNG, use the browser's `toBlob()` or `toDataURL()` on the canvas.

An image that the decoders of KitePDF cannot read draws as a gray box, as on every canvas. A damaged or cut JPEG, PNG, GIF, BMP or WebP draws the part that can be read. The rest of a JPEG is gray, and the rest of the other formats is transparent. The log names the picture and the damage.

## Many pages

Each page can render on its own thread, so you can render the pages of one document in parallel:

```kotlin
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.nativerenderer.AwtPdfRasterizer
import io.github.yuroyami.kitepdf.openFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.File

suspend fun renderThumbnails(pdfPath: String, outputDir: String) {
    val pdf = PdfDocument.openFile(pdfPath)
    val outDir = File(outputDir).apply { mkdirs() }

    coroutineScope {
        pdf.pages.forEachIndexed { index, page ->
            launch(Dispatchers.Default) {
                // Half size, for quick previews
                val pngBytes = AwtPdfRasterizer.encodeToPng(page, scale = 0.5)
                File(outDir, "page_$index.png").writeBytes(pngBytes)
            }
        }
    }
}
```

The memory of an image grows with its area. At `scale = 0.5`, an image has a quarter of the pixels that it has at `scale = 1.0`.

## Cancel a render

Pass a `KiteCancellation` to `renderTo` to stop a long page. When the cancellation returns true, the page paints nothing more and returns with the canvas closed. What the page painted before stays on the canvas:

```kotlin
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteCancellation
import io.github.yuroyami.kitepdf.core.KitePage
import io.github.yuroyami.kitepdf.core.render.KiteCanvas
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

suspend fun renderOrStop(page: KitePage, canvas: KiteCanvas, ctm: KiteMatrix) {
    val job = currentCoroutineContext().job
    page.renderTo(canvas, ctm, KiteCancellation { !job.isActive })
    // A cancelled render leaves a part of the page. Do not show it.
    job.ensureActive()
}
```

Every format checks the cancellation:

- A PDF page checks it every 32 operators.
- An EPUB page checks it before each box or line that it draws.
- An XPS or SVG page checks it before each element.
- A comic page checks it after it reads its image and before it decodes the image.

## Annotations and forms

`PdfPage.renderTo` takes a filter, so a page can render with only some of its annotations, or none:

```kotlin
// The page content only
page.renderTo(canvas, deviceCtm) { false }

// Everything except highlights
page.renderTo(canvas, deviceCtm) { it.subtype != PdfAnnotation.Subtype.Highlight }
```

Use the filter to print or export without markup, for a clean thumbnail, or in an editor that renders the page once and then redraws only its annotations.

To draw a form with the values that the reader filled in, pass a `PdfFormState` (see [Forms](editing.md#forms)):

```kotlin
page.renderTo(canvas, deviceCtm, formState)
```

## Print

A page prints differently from how it shows. `PdfPage.renderForPrint` draws an annotation when its Print flag is set and its Hidden flag is not, whatever its NoView flag. It also gives each layer its print state, unless you set `PdfDocument.layers` yourself:

```kotlin
page.renderForPrint(canvas, deviceCtm, formState)
```

An overload takes a cancellation and an annotation filter, so a print dialog can offer to leave out the comments:

```kotlin
page.renderForPrint(canvas, deviceCtm, formState, { job.isCancelled }) { it.subtype == PdfAnnotation.Subtype.Widget }
```

`renderAnnotationsForPrint` draws the annotations alone, as they print.

On the JVM, `KitePrintable` of `kitepdf-native-renderer` prints any document with `java.awt.print`. It draws each page onto the printer's own `Graphics2D`, so text and paths stay vector. Each page is centred in the printable area of the paper that the reader picks in the print dialog, turned to landscape when it is wider than tall, and scaled to fit, unless the PDF asks for `/PrintScaling /None`. The print dialog starts from the file's `/NumCopies`, `/Duplex` and `/PrintPageRange`:

```kotlin
KitePrintable.print(document)                       // the print dialog, then the printer

val job = PrinterJob.getPrinterJob()                // or drive the job yourself
val attributes = KitePrintable.attributesOf(document)
if (job.printDialog(attributes)) {
    // After the dialog, which writes the paper and its margins into the attributes.
    job.setPageable(KitePrintable(document, KitePrintable.pageFormatOf(job, attributes), formState))
    job.print(attributes)
}
```

In a web page, `KiteBrowserPrint` of `kitepdf-native-renderer` draws each page onto a canvas through `Canvas2dCanvas`, at 150 dots per inch unless you ask for another resolution, and opens the browser's print dialog when the last page is drawn. The browser gets a turn between two pages, so a long document does not freeze the web page. The print asks for a sheet of each page's own size, and a page shrinks to fit smaller paper, unless the PDF asks for `/PrintScaling /None`. While the dialog is open the web page shows only the document:

```kotlin
KiteBrowserPrint.print(document)
```

A document script that asks to print sends a `PdfScriptRequest.Print` to its runner's `onRequest`, which can call either of these (see [Requests to the host](javascript.md#requests-to-the-host)). On Android, `KitePrintAdapter` of `kitepdf-native-renderer` is a `PrintDocumentAdapter`. It draws each page through `AndroidNativeCanvas` onto a sheet of the paper the reader picks, centred inside its margins and scaled to fit it unless the PDF asks for `/PrintScaling /None`, and hands the print service the result as a PDF. The pages draw on a thread of the adapter's own, so keep the document open until the print ends:

```kotlin
KitePrintAdapter.print(context, document, jobName = "Statement")   // Android's print dialog
```

On iOS and macOS, `KiteApplePrint` of `kitepdf-native-renderer` draws each page through `CoreGraphicsCanvas` into a PDF, one sheet a page at the page's own size, and hands that PDF to the system's print dialog. On iOS the dialog is `UIPrintInteractionController`, and the PDF's `/Duplex` sets the default sides. On macOS it is the print operation of PDFKit, which scales each page to fit the paper unless the PDF asks for `/PrintScaling /None`, and the PDF's `/NumCopies` sets the default copies. In both PDFs an image, a soft mask or a mesh has 300 dots per inch. Call it on the main thread. `print` draws every page before the dialog opens, and the `suspend` function `printInBackground` draws them on a background thread:

```kotlin
KiteApplePrint.print(document, jobName = "Statement")   // the print dialog of iOS or macOS
KiteApplePrint.printInBackground(document, jobName = "Statement")   // the same, for a long document
val pdf: NSData? = KiteApplePrint.printData(document)    // or only the PDF, for a dialog of your own
```

tvOS cannot print, so it has `printData` and `printDataInBackground` only.

## Memory

A `PdfDocument` keeps three caches, so that a page that draws again (at another zoom or after a scroll back) costs less:

| Cache | Budget property | Default | What it keeps |
| --- | --- | --- | --- |
| Decoded images | `imageCacheBudgetBytes` | 32 MiB | An image on many pages decodes once. |
| Parsed content | `operationCacheBudgetBytes` | 16 MiB | A page drawn again, or a form drawn many times, parses its content once. |
| Parsed fonts | `fontCacheBudgetBytes` | 32 MiB | A font parses once for all the pages, thumbnails and text extractions that use it. |

- Each cache drops the item that it used least recently first.
- An item larger than its whole budget is not kept, so it decodes or parses again each time.
- A JPEG or JPEG 2000 image without a mask keeps only its encoded data, so a scan counts as its file size. Each draw decodes it at the size that it draws, at a half, a quarter or an eighth of its pixels where it can. So a 600 dpi scan on a phone screen never exists at its full size.
- The content cache counts about 12 MB for a dense page of 100,000 operators. The font cache counts a font as about twice its embedded program, so a 10 MB CJK font counts as about 20 MB.

For a small heap, lower the budgets. When the app runs low on memory, call `dropDecodedImageCache()`, `dropOperationCache()` and `dropFontCache()`:

```kotlin
val doc = PdfDocument.open(bytes)
doc.imageCacheBudgetBytes = 16L * 1024 * 1024
doc.operationCacheBudgetBytes = 8L * 1024 * 1024
doc.fontCacheBudgetBytes = 16L * 1024 * 1024
```

## How the renderers draw

### Thin lines

Every renderer gives a thin stroke the same weight, so a page looks the same on each one:

- A line width of 0 is one device pixel wide, as ISO 32000-1, 8.4.3.2 asks.
- Any other line thinner than a fifth of a pixel widens to a fifth of a pixel. MuPDF does the same, so the thin grid of an ECG report stays light gray and does not turn black.

In print, one device pixel is one dot of the printer, or 1/300 inch in the PDFs of `KitePrintAdapter` and `KiteApplePrint`.

MuPDF draws a width of 0 at a fifth of a pixel too, so a zero-width line is darker here than in `mutool draw`. In the Compose viewer, `hairlineWidthPx` sets the width of a zero-width stroke (see [Compose viewer](compose-viewer.md)).

### Clip edges on AWT

Java2D does not smooth the edges of a clip. So the AWT renderer applies a clip as MuPDF does:

- A rectangular clip keeps every whole pixel that the rectangle touches.
- Any other clip sends the paints inside it to a layer. When the clip ends, the layer goes onto the page through the smoothed edge of the clip.

So a gradient, an image or a pattern inside a curved clip has smooth edges, as in `mutool draw`. Each curved clip costs one layer the size of the clip, so a page with hundreds of curved clips renders more slowly than a page with rectangular clips.

### Glyphs on AWT

The AWT renderer places and caches glyphs as MuPDF does:

- A glyph snaps to a grid of part pixels. Along the text, an em under 24 pixels lands on a quarter pixel, an em under 48 pixels lands on half a pixel, and a larger em lands on a whole pixel. Across the text, an em of 8 pixels or more lands on a whole pixel, so a line of text sits on one pixel row.
- The renderer fills each glyph once for each size, position on the grid and color. It copies those pixels for every other use on the page.

Turned or skewed text, a glyph with an em over 256 pixels, and text in a blend mode other than Normal are filled as paths. They still snap to the same grid.

### Raster steps

Some effects work on pixels, not on shapes. For example, an SVG filter blurs, moves or recolors the pixels of an element. A canvas gives such an effect a raster step (`KiteCanvas.rasterStep`): the canvas paints the content into a raster of its box, the effect changes the pixels in plain Kotlin, and the canvas draws the result back.

Every canvas of KitePDF has raster steps. A step can also read the backdrop (the pixels under its box), but only some canvases can give it:

| Canvas | Gives the backdrop |
| --- | --- |
| `AwtCanvas` | Always, also in a group or under a curved clip |
| `Canvas2dCanvas` | Always, because each of its layers is a canvas of its own |
| `SkiaCanvas` | Outside every group and soft mask layer, on a canvas that Skia can read back |
| `CoreGraphicsCanvas` | On a bitmap context, outside every group layer |
| `AndroidNativeCanvas` | In `AndroidPdfBitmapRenderer`, outside every group and soft mask layer |
| `ComposeCanvas` | In `KitePageRasterizer`, outside every group and soft mask layer |
| `KiteRasterCanvas` | Always, also in a group, because it draws into memory in plain Kotlin |

A PDF transparency group that is not isolated, and whose paints blend, needs the backdrop (ISO 32000-1, 11.4.8). The renderer paints such a group over a copy of the backdrop and alone, and works out the group from the two rasters. A knockout group of that kind (11.4.6) costs three renders of its box for each of its objects. A knockout group that would render more than 100 million pixels paints as a plain layer instead.

The page is an isolated group too (11.4.7), so the paper takes no part in a blend: an object in Screen on bare paper shows in its own colour. The renderer opens a layer for the page only when the page or an annotation can use a mode other than Normal, Multiply and Darken. It opens none when an overprint or a group that is not isolated needs the backdrop and the canvas cannot give it inside a layer. The paper then takes part in those blends.

A paint under a soft mask also blends with the pixels under it (11.6.4.3). A canvas that gives the backdrop only outside layers can still read the pixels of a raster step, because the step paints into a bitmap of its own. So the renderer paints an isolated group that has both a soft mask and a blend mode through a step. Inside a layer, such as the one of a knockout group, a masked paint on these canvases blends in Normal.

When an effect needs a backdrop that the canvas cannot give, the group paints as a plain layer. An SVG filter needs no backdrop: as in a browser, it reads `BackgroundImage` as transparent. A box larger than the pixel budget of the canvas works at a lower resolution and reads no backdrop. A canvas of your own runs no step unless you add one, and its caller then draws the content without the effect.

## See also

- [Reading PDFs](reading.md)
- [Creating PDFs](writing.md)
- [Compose viewer](compose-viewer.md)
