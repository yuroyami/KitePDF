# SVG images

KitePDF opens an SVG image, draws it, changes it and makes new ones. It also saves a page of any document as SVG. All of it is common Kotlin in `kitepdf-svg`, which comes with `kitepdf`.

## Open and draw

An image is a document with one page. An `.svgz` file, which is an SVG in gzip, opens the same way.

```kotlin
val document = SvgDocument.open(bytes)          // or KiteDoc.open(bytes) for any format
val page = document.pages.single()
page.renderTo(canvas, page.displayToDeviceBase())
```

An `<image>` shows a PNG, JPEG, GIF, WebP or another SVG, from a `data:` URL or from a file of the book that the image is in. The other SVG is drawn as shapes, so it stays sharp. As in browsers, it stands still and loads no file of its own.

A picture moves its shapes as CSS Transforms says, in a style sheet or in a `style` attribute. That covers every function and unit, such as `translateX(60px)`, `rotate(.25turn)` and `scale(50%)`, with `transform-origin`, `transform-box` and the properties `translate`, `rotate` and `scale`. Clip paths, masks, gradients and patterns take them too.

## Make an image

`SvgBuilder` takes a size and draws with functions. The origin is at the top left and y runs down.

```kotlin
val svg: ByteArray = SvgBuilder(width = 200.0, height = 100.0)
    .title("A kite")
    .description("A red kite over a hill")
    .draw {
        val sky = linearGradient(0.0, 0.0, 0.0, 100.0) {
            stop(0.0, RgbColor.WHITE)
            stop(1.0, RgbColor(0.3, 0.5, 1.0), opacity = 0.5)
        }
        rect(0.0, 0.0, 200.0, 100.0, fill = sky)
        group(transform = KiteMatrix.translation(20.0, 10.0), opacity = 0.8) {
            path("M0 0L40 20L0 40Z", fill = SvgPaint.of(RgbColor(0.8, 0.0, 0.0)), stroke = SvgStroke(RgbColor.BLACK, width = 2.0))
        }
        link("https://example.org") {
            text("Fly", x = 10.0, y = 90.0, fontSize = 14.0) { span(" high", bold = true) }
        }
    }
    .build()
```

- **Shapes:** `rect`, `circle`, `ellipse`, `line`, `polyline`, `polygon` and `path`, which takes path data or a `KitePath`.
- **Text and images:** `text` with `span`, `link` and `onPath` inside, and `image`, which puts the bytes of a file into the SVG.
- **Structure:** `group`, `link`, `symbol` and `use`.
- **Definitions:** `linearGradient`, `radialGradient`, `pattern`, `clipPath`, `mask` and `marker`. Each gives a value for `fill`, `stroke`, `clip` or `mask`. It gets an id by itself and stands in the file once.
- **Everything else:** `raw(markup)` puts markup in after a check that it is well formed. `canvas { }` gives a `KiteCanvas`, so whatever draws a page of a document can draw into the image.

Every function returns the new element. Set there what the function has no parameter for:

```kotlin
rect(0.0, 0.0, 50.0, 50.0).apply {
    id = "card"
    classes = listOf("warm")
    blendMode = KiteBlendMode.Multiply
    this["data-price"] = "12"
}
```

The builder refuses what no reader can draw, such as a number that is not finite, path data with a mistake or an id that is there twice, with an `IllegalArgumentException` that says why. `buildCompressed()` gives an `.svgz`.

## Accessibility

`page.readingOrder()` gives what a screen reader says of an image, and `KiteDocView` gives it to the screen reader. It follows SVG Accessibility API Mappings 1.0, as browsers do. Give the image a title, a description and a language, and name the parts that mean something:

```kotlin
val svg = SvgBuilder(width = 200.0, height = 100.0)
    .title("Sales by month")
    .description("Sales rise from 10 kites in January to 50 in May.")
    .attribute("xml:lang", "en")
    .draw {
        text("Sales", x = 10.0, y = 16.0, fontSize = 14.0).also { it["role"] = "heading"; it["aria-level"] = "1" }
        group { rect(10.0, 80.0, 20.0, 10.0) }.title = "January: 10 kites"
        group { rect(40.0, 40.0, 20.0, 50.0) }.title = "May: 50 kites"
        // A frame that only decorates
        rect(0.0, 0.0, 200.0, 100.0, fill = SvgPaint.None, stroke = SvgStroke(RgbColor.BLACK))
    }
    .build()
```

- An element with a name or a description is a picture. The name is its `aria-labelledby`, `aria-label` or `<title>`, and the description its `aria-describedby` or `<desc>`. A shape without either is not heard.
- What is inside follows, unless the role of the element is `img` or `graphics-symbol`. Give the root `role="img"` when the title says it all.
- Text is heard as it stands in the image. `role` makes it a heading, a list item, a table cell, code, a quote or a caption, and `aria-label` replaces its words.
- `aria-hidden="true"` leaves an element out, with all that is inside it.

For an image that a script changes, the order is that of the image as it is now.

## Change an image

`edit()` opens an editor. What you do not change stays as it was, byte for byte: elements of other programs, comments, white space and the order of attributes. A new value for an attribute changes only the start tag that it is in.

```kotlin
val editor = SvgDocument.open(bytes).edit()

editor.selectFirst("#logo > path.mark")?.setFill(SvgPaint.of(RgbColor(0.0, 0.5, 0.5)))
editor.byTag("text").forEach { it.setStyle("font-family", "Georgia, serif") }
editor.byId("draft")?.let(editor::remove)
editor.append { text("Final", x = 10.0, y = 20.0, fontSize = 12.0) }

val changed = editor.save()                     // or save(compress = true) for an .svgz
```

- **Find:** `byId`, `byTag`, `byClass`, and `select` with a CSS selector.
- **Change the tree:** `append`, `insertBefore`, `insertAfter`, `remove`, `move`, `copy` and `wrap`. A copy gets ids of its own, and the references inside it follow.
- **Size:** `resize(width, height)` scales the drawing, `crop(box)` cuts it, and `cropToDrawing(margin)` cuts the empty edge away.
- **Metadata:** `title`, `description` and `metadata { creator = "Ann" }`, in the form that Inkscape writes.

`merge` puts another image into this one, at a place and in a size. Ids and classes that both images use get new names in the part that comes in, so neither changes the look of the other:

```kotlin
editor.merge(SvgDocument.open(logo), x = 150.0, y = 5.0, width = 40.0)
```

One thing still reaches it: a rule in the style sheet of the first image that names neither a class nor an id, such as `path { fill: red }`.

## Animations

An animated SVG plays in the Compose viewer, on its own and in a book. Both kinds of animation work, SMIL and CSS, and they need no script.

- **SMIL:** `animate`, `set`, `animateTransform`, `animateMotion` and `discard`, with their timing: begin lists, clicks and other events, the begin or end of another animation, repeats, restarts and `fill="freeze"`.
- **CSS:** `@keyframes` with the `animation` properties, on what KitePDF draws: colours, opacity, sizes, dashes, paths, `transform`, `translate`, `rotate`, `scale` and motion along an `offset-path`.

`page.motion` holds the animations of a page. It is null for a page that stands still. It gives the page at any time, so an export takes the frames it wants:

```kotlin
val page = SvgDocument.open(bytes).pages.single()
val motion = page.motion
if (motion != null) {
    val length = motion.durationMillis ?: 4_000L   // null: it never ends
    for (millis in 0L..length step 40L) {
        val png: ByteArray = motion.at(millis).toPng(scale = 2.0)
    }
}
```

The page itself, without `motion`, draws the picture without its animations: a thumbnail, `toPng` and `toSvg` show that. For a picture that starts empty and draws itself, take a later time instead, such as `motion.at(motion.durationMillis ?: 0)`.

`motion.nextChange(millis)` says when the picture looks different next, so a player of your own sleeps until then. `motion.tapped(x, y, millis)` gives the motion after a tap, for an animation that waits for a click.

In the viewer, `state.animateImages = false` turns the animations off: see [Animated images](compose-viewer.md#animated-images). A script can start and stop them: see [Scripts in an SVG](javascript.md#scripts-in-an-svg).

## Save a page as SVG

`toSvg` works for a page of every format:

```kotlin
val page = KiteDoc.open(bytes).pages[0]
val svg = page.toSvg()
val forTheWeb = page.toSvg(SvgOptions(text = SvgTextMode.OutlinesWithText, unit = SvgUnit.Pixels, links = true))
```

Shapes, gradients, clips, masks, blend modes and images stay what they are. A glyph stands in the file once, however often the page has it. `SvgCanvas` does the same for what you draw yourself.

Choose what text becomes:

| `SvgTextMode` | In the file | Take it when |
|---|---|---|
| `Outlines` | The shapes of the letters | It has to look the same in every program |
| `OutlinesWithText` | The shapes, and the text over them without a colour | People also search, select and copy |
| `Text` | Text, and the fonts it needs | A browser shows it, and the text is to be changed |

The fonts of the third kind are inside the file as `@font-face`. Browsers read those. Inkscape and librsvg do not, and show the text in a font of the computer.

## Limits

- SVG has no colours by function or by mesh, no knockout groups, and no group that blends with what is under it as a whole. Those parts of a page become an image. `pixelsPerPoint` sets how fine it is.
- A page is written in RGB. The CMYK values and the profiles of a PDF are not in the SVG.
- The editor finds and changes elements. It does not work out which rule of a style sheet wins: `style("fill")` reads the element's own `style` and attributes. Where such a rule hides a new colour, write it with `setStyle("fill", "teal", inStyle = true)`, which wins.
- librsvg does not draw text on a path (`onPath`). Browsers do.
- KitePDF draws at most 32 elements inside each other. The editor keeps deeper files whole, and other programs draw them.
- The reader knows style rules for types, classes, ids and their combinations, such as `path.mark` or `g > path`, for attributes, and for places, such as `:not()` and `:nth-child()`. It skips a rule with anything else, such as `:has()` or `:hover`.
- The `transform` attribute takes the functions and units of CSS too, and other programs do not: they leave out an attribute with `translateX(60px)` in it. Write such a transform in a style.
- A `transform` attribute of the outermost `<svg>` counts from the corner of its viewBox, as in librsvg. A transform in a style turns that `<svg>` around its middle, as in browsers.
- CSS transitions do not run, and an `offset-path` that changes in a keyframe stays as it is.
- An SVG that takes an element from another SVG of the same page draws that element without its animations.
- Scripts run when you ask for them: see [Scripts in an SVG](javascript.md#scripts-in-an-svg). The editor keeps them, and the animations.
