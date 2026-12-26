# Creating and editing EPUBs

`EpubBuilder` makes a new EPUB 3 book, and `EpubEditor` changes one that exists. Both are common code in the `kitepdf-epub` artifact, so they run on every target that KitePDF supports. [Reading EPUBs](epub.md) covers the reader.

## A new book

```kotlin
import io.github.yuroyami.kitepdf.epub.EpubContributor
import io.github.yuroyami.kitepdf.epub.write.EpubBuilder

val epub: ByteArray = EpubBuilder()
    .metadata {
        title = "The Kite"
        language = "en"
        creators += EpubContributor("Ada Writer", role = "aut", sortName = "Writer, Ada")
    }
    .stylesheet("book.css", "p { text-indent: 1em }")
    .cover(jpegBytes)
    .chapter("One", "<h1>One</h1><p>It was windy.</p>")
    .textChapter("Two", "A paragraph.\n\nAnother one.")
    .build()
```

A book needs a title, a language and at least one chapter. Everything else has a sensible value when you leave it out:

- The identifier is a UUID made from the content, so the same input gives the same book.
- The date of the last change is the clock's. Set `modified` in the metadata to get the same bytes at every build.
- The table of contents has one entry for each chapter with a title. The landmarks name the cover and the start of the text.
- A `toc.ncx` goes in too, for old readers.

`buildTo(sink)` writes the book as it goes, and `resource(name) { ... }` loads a file only when it is written, so a book of many pictures does not have to fit in memory.

### Chapters

The content of a chapter is one of these:

- A piece of HTML. It goes into a page with the style sheets of the book. It may be careless HTML: KitePDF reads it as a browser does and writes XHTML that a validator accepts.
- A whole HTML or XHTML document, with a head of its own. The style sheets of the book do not apply to it.
- An SVG drawing, which is a chapter of its own.

`textChapter` takes plain text. An empty line starts a paragraph, and a single line break stays one.

The files stand in one folder. A chapter is `chapter-1.xhtml`, `chapter-2.xhtml` and so on, unless it says a `name`. Links and pictures use those names:

```kotlin
EpubBuilder()
    .metadata { title = "The Kite"; language = "en" }
    .resource("images/map.png", png)
    .chapter("Map", "<p><img src=\"images/map.png\" alt=\"The harbour\"/> See <a href=\"notes.xhtml#n1\">note 1</a>.</p>") {
        type = "chapter"        // epub:type, with the matching role
    }
    .chapter("Notes", "<aside id=\"n1\" epub:type=\"footnote\"><p>As it was in 1890.</p></aside>") {
        name = "notes.xhtml"
        linear = false          // not a part of the reading order
    }
    .build()
```

`build()` throws an `IllegalArgumentException` for a book that a validator would refuse, and the message says what to change. Examples are a link to a file or an id that is not there, a picture on the web, or a file of a type that EPUB does not know and that has no `fallback`.

### Navigation

`tableOfContents` takes entries in entries. An entry without a target is a heading over its children. The entries must have the order of the text.

```kotlin
builder
    .tableOfContents(listOf(
        EpubNavEntry("Part I", null, listOf(EpubNavEntry("The wind", "chapter-1.xhtml"), EpubNavEntry("The string", "chapter-1.xhtml#string"))),
        EpubNavEntry("Part II", "chapter-2.xhtml"),
    ))
    .pageList(listOf(EpubNavEntry("1", "chapter-1.xhtml"), EpubNavEntry("2", "chapter-1.xhtml#p2"))) // the pages of the print edition
    .landmark("bibliography", "Sources", "chapter-3.xhtml")
    .contentsPage()   // shows the table of contents as a page of the book too
```

### Fonts

`font("Kite.ttf", bytes)` adds a font, and an `@font-face` rule in a style sheet names it. `obfuscate = true` scrambles its first bytes with the method that EPUB defines, which some font licences ask for. It is no protection: every reader undoes it.

`packFonts()` stores the TrueType and OpenType fonts as WOFF2, which every EPUB 3 reader knows, and makes the style sheets name the packed files. It is off by default, because it takes time. `editor.packFonts()` does the same for a book that exists, and answers the new paths. No glyph changes. Three fonts, in bytes:

| Font | As it is | In the ZIP | As WOFF2 |
|---|---:|---:|---:|
| Noto Sans (OpenType) | 290,336 | 184,089 | 150,932 |
| Noto Nastaliq Urdu (OpenType) | 373,220 | 172,329 | 132,736 |
| Noto Emoji (TrueType) | 418,804 | 293,600 | 272,644 |

A font stays as it is when it does not get smaller, when it is obfuscated, damaged or a collection, and when it is WOFF or WOFF2 already.

### Fixed layout, right to left and vertical books

```kotlin
EpubBuilder()
    .metadata { title = "Pictures"; language = "ja" }
    .rendition(layout = EpubLayout.PRE_PAGINATED)
    .rightToLeft()
    .chapter("1", "<img src=\"p1.jpg\" alt=\"\"/>") { viewport(1200, 1600); pageSpread = EpubPageSpread.RIGHT }
```

Each page of a fixed layout needs its size. `rightToLeft()` turns the pages from right to left. `vertical()` also sets the text of the chapters that KitePDF makes in vertical lines.

### Narration

A chapter can be read aloud in step with its text. Each clip names an element of the chapter and a part of a sound file, in seconds. KitePDF writes the media overlays and their durations.

```kotlin
EpubBuilder()
    .metadata { title = "The Kite"; language = "en" }
    .narration(narrator = "Vera Voice", activeClass = "read")
    .resource("one.mp3", mp3)
    .chapter("One", "<p id=\"a\">It was windy.</p><p id=\"b\">Very.</p>") {
        narration = listOf(EpubNarrationClip("a", "one.mp3", 0.0, 1.8), EpubNarrationClip("b", "one.mp3", 1.8, 2.4))
    }
```

## Editing a book

`edit()` opens an editor on a book, and `save()` gives the new file:

```kotlin
val editor = EpubDocument.open(bytes).edit()
editor.metadata {
    title = "A better title"
    series = EpubSeries("Winds", position = 2.0)
}
editor.setCover(newCover)
editor.moveChapter(from = 4, to = 1)
editor.removeChapter(7)
val changed: ByteArray = editor.save()
```

The editor changes what you ask for and keeps the rest byte for byte, also what KitePDF does not know. A save without a change gives every file of the book back as it was. An edit that reaches a file in another encoding than UTF-8 writes it in UTF-8, or keeps its bytes when KitePDF does not know the encoding. `chapterMarkup` refuses such a chapter. A changed book gets a new date of change, and loses `META-INF/signatures.xml`, since its signatures no longer hold.

An EPUB 2 book stays an EPUB 2 book. Its metadata, its NCX and its guide are written the way EPUB 2 writes them, and a new chapter becomes XHTML 1.1. What EPUB 2 has no place for, such as a reading direction or a narration, throws an `IllegalArgumentException`.

| To change | Use |
|---|---|
| Title, authors, identifier, series, accessibility and the rest | `metadata { }` |
| The cover | `setCover` |
| Chapters | `addChapter`, `insertChapter`, `replaceChapter`, `removeChapter`, `moveChapter`, `setChapterOrder`, `keepChapters` |
| The text of a chapter | `chapterMarkup(index)`, then `replaceChapter(index, markup)` |
| Pictures, fonts and other files | `resourceNames`, `resource`, `addResource`, `replaceResource`, `removeResource`, `renameResource` |
| Style | `addStylesheet` |
| Navigation | `tableOfContents`, `pageList`, `setTocLabel`, `setLandmark` |
| Files that nothing uses | `removeUnusedResources` |
| Smaller fonts | `packFonts` |

Paths are those of the zip file, such as `EPUB/images/map.png`. That goes for the targets in the navigation too.

- A chapter that goes takes its entries in every list with it. A link to it becomes plain text.
- `renameResource` corrects every link to the file and every link in it.
- An `identifier` that changes gives obfuscated fonts their new key.
- `replaceResource` answers the name of the file, which changes when the new bytes are of another type: a PNG in the place of a JPEG cannot be called `.jpg`.

`saveTo` writes the book in pieces, for one larger than the heap. Do not write over the file that the book was opened from: its files are read while the new one is written, so both would be lost.

### Save a small change in place

`saveInPlace` writes only what changed, behind the end of the file that the book was opened from. A new title for a file of hundreds of megabytes then takes a few kilobytes:

```kotlin
KiteFileTarget(file).use { editor.saveInPlace(it) }
```

No byte that is there now changes. When a write fails, KitePDF cuts the file to its old length, and it opens as before. What you replaced or removed stays in the file until the next `saveTo` into a new file: no reader shows it, but a tool can find it. So use `saveTo` when you take out something private.

A file that is cut off or damaged cannot be changed in place. `KiteFileTarget` is on the JVM, Android and the native targets. On another target, or for a file that your app reaches another way, implement `KiteByteTarget`.

### Joining and splitting books

```kotlin
val both = first.edit().apply { appendChapters(second) }.save()
val part = book.edit().apply { keepChapters((0..4).toList()) }.save()
```

`appendChapters` takes the files that the chapters use into a folder of their own, so nothing collides, and puts the contents of the other book under one entry. `keepChapters` also drops the files that only the other chapters used.

## Saving other formats as EPUB

A book that `openFb2`, `openMobi`, `openChm`, `openHtml` or `openText` opened saves as an EPUB 3 book in the same way:

```kotlin
val epub = EpubDocument.openFb2(fb2Bytes).edit().save()
val kindle = EpubDocument.openMobi(mobiBytes).edit().apply { metadata { language = "en" } }.save()
```

The metadata, the cover, the contents, the pictures and the style go over. The markup becomes strict XHTML, with CSS for what HTML has no element for any more, such as `font` and `center`. Scripts and forms do not go over, a link that leads nowhere becomes text, and a picture that the file does not hold is left out.

## Saving a book as a Kindle file

`saveAsKindle` writes a KF8 file, an `.azw3`, which Kindle devices from 2011 on open:

```kotlin
import io.github.yuroyami.kitepdf.epub.write.KindleCompression

val azw3 = EpubDocument.open(epubBytes).edit().saveAsKindle()
val smaller = EpubDocument.open(epubBytes).edit().saveAsKindle(KindleCompression.HUFF_CDIC)
```

The chapters, styles, pictures, fonts, cover, contents, links, metadata and a fixed layout go along. `HUFF_CDIC` makes a smaller file and takes longer.

KF8 holds JPEG, PNG and GIF pictures and TrueType and OpenType fonts, so other pictures and fonts are converted. It has no scripts, sound or video, and shows the text inside a player in its place. A drawing in a chapter becomes a picture of its own, so its text cannot be searched on the device.

## Signatures

A book can carry digital signatures in `META-INF/signatures.xml`. `signatures` lists them, and `validate` checks one against the files of the book:

```kotlin
// DER certificates that your app trusts
val anchors = listOf(rootCertificateDer)

for (signature in book.signatures) {
    val result = signature.validate(anchors)
    println("${result.signer?.commonName}: ${result.status}")
    if (!result.coversWholeBook) println("Not signed: ${result.uncoveredFiles}")
}
```

`status` is `Valid`, `DigestMismatch`, `Invalid`, `Unsupported` or `Malformed`, as for a [PDF signature](reading.md#signatures). A signer chooses the files to sign, so look at `coversWholeBook` as well: a file that was added later leaves a signature valid, and shows in `uncoveredFiles`. `isTrusted` says whether the certificate leads to one of your anchors, was valid at the signing time and was not revoked. When the signature states no time, `certificatesValidAtSigning` is null, an expired certificate can be trusted, and `detail` says that the dates were not checked. `changedFiles` and `missingFiles` name what is not as it was signed. KitePDF gets nothing from the network, and you can pass CRLs and OCSP responses as `revocationData`.

`EpubSigner` gives you the bytes to sign, and takes the signature back. The private key stays in your app. This is the whole way with `java.security`:

```kotlin
import java.io.FileInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature

val keyStore = KeyStore.getInstance("PKCS12").apply { load(FileInputStream("ada.p12"), password) }
val privateKey = keyStore.getKey("ada", password) as PrivateKey
val certificates = keyStore.getCertificateChain("ada").map { it.encoded }

val signer = EpubSigner(EpubDocument.open(epubBytes), certificates, signingTime = System.currentTimeMillis() / 1000)
val value = Signature.getInstance("SHA256withRSA").run {
    initSign(privateKey)
    update(signer.signedBytes)
    sign()
}
val signedBook: ByteArray = signer.embed(value)
```

- `signer.method` says how to sign. By default it is `RsaSha256`, or for an elliptic curve key `EcdsaSha256`, `EcdsaSha384` or `EcdsaSha512` by its curve. An ECDSA value can be in the ASN.1 form that `java.security` gives.
- Every file is signed. Pass `files` with the zip paths of some files to sign only those.
- `signingTime` is optional. EPUB defines no place for it, so KitePDF writes a `dc:date` that other programs may not show.
- Sign the signed book again to add a second signature. The first one stays valid.
- Do all edits first: a change by `edit()` takes the signatures out.
- Few reading apps show signatures, so do not count on a reader to see that a book was changed.

## Limits

- KitePDF does not write encrypted books. A file under DRM cannot be read or changed. A book whose chapters are encrypted does not open.
- The text of a style sheet is yours: KitePDF checks the files it names, not its rules.
- A landmark to the table of contents needs `contentsPage()`, because EPUB allows a link only to a page of the reading order.
- `appendChapters` cannot take over a reading direction that differs, since a book has one.
- A new title of the book does not change the heading of a contents page.
