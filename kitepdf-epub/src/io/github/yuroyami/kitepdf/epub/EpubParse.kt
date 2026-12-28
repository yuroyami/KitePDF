package io.github.yuroyami.kitepdf.epub

import io.github.yuroyami.kitepdf.core.KiteDataUrl
import io.github.yuroyami.kitepdf.core.KiteResourceSource
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import io.github.yuroyami.kitepdf.core.xml.KiteXmlError
import io.github.yuroyami.kitepdf.core.xml.KiteXmlNode
import io.github.yuroyami.kitepdf.core.xml.KiteXmlToken
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.epub.write.CssEdit
import io.github.yuroyami.kitepdf.epub.write.EpubMetadataEditor
import io.github.yuroyami.kitepdf.epub.write.PackageMetadata

import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteFailureReason
import io.github.yuroyami.kitepdf.core.zip.ZipReader

import io.github.yuroyami.kitepdf.core.KiteLock
import io.github.yuroyami.kitepdf.core.withLock
import io.github.yuroyami.kitepdf.core.render.KiteImageIdentity
import io.github.yuroyami.kitepdf.epub.css.CssParser
import io.github.yuroyami.kitepdf.epub.css.FontFaceRule
import io.github.yuroyami.kitepdf.epub.css.Origin
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.yuroyami.kitepdf.epub.css.StyleRule

/**
 * The initial containing block that a fixed-layout document declares, in points. A side that the
 * document does not give as a number is null, for the reader to supply (#502).
 */
internal class DeclaredIcb(val width: Double?, val height: Double?) {
    /**
     * The page size on a reader whose page is [pageWidth] by [pageHeight]. A missing side keeps the
     * reader's aspect ratio, as a browser sizes a layout viewport whose tag gives one side, and a
     * tag that gives neither, as `width=device-width, height=device-height` does, is the reader's page.
     */
    fun resolve(pageWidth: Double, pageHeight: Double): Pair<Double, Double> = when {
        width != null && height != null -> width to height
        width != null -> width to width * pageHeight / pageWidth
        height != null -> height * pageWidth / pageHeight to height
        else -> pageWidth to pageHeight
    }
}

/**
 * One spine document's font-size-independent parse: its DOM, author CSS rules,
 * base dir and declared viewport. Built on demand by [ParsedEpub.spine].
 */
internal class ParsedSpine(
    val tree: KiteXmlNode.Element,
    val rules: List<StyleRule>,
    val docDir: String,
    /** The fixed-layout size the document declares, or null when it declares none. */
    val viewport: DeclaredIcb?,
    /** Zip path of this spine document, the key for href -> page navigation. */
    val path: String,
    /** Faces from this document's own inline `<style>` blocks. Almost always empty. */
    val localFaces: List<EmbeddedFace>,
    /**
     * Every `@font-face` of this document's inline `<style>` blocks, with the folder its urls
     * resolve against. A rule whose first source is remote is resolved by each document, not in
     * [localFaces] (#38).
     */
    val faceRules: List<Pair<FontFaceRule, String>> = emptyList(),
    /** A path as the zip spells it ([ParsedEpub.storedPath]). */
    private val storedPath: (String) -> String = { it },
) {
    /** Whether this document has a `script` element, at any depth (#41). */
    val hasScript: Boolean by lazy { containsScript(tree) }

    /** What each note, glossary and bibliography link in this document is for, by href (#227). */
    val linkKinds: Map<String, EpubLinkKind> by lazy {
        linkKindsIn(tree) { href -> resolveLinkHref(href, path) { storedPath(EpubDocument.resolvePath(docDir, it)) } }
    }
}

/**
 * The reusable, font-size-independent parse of a book. One [ParsedEpub] backs any
 * number of [EpubDocument]s at different [EpubSettings], so re-flowing on a
 * settings change is a re-layout, never a re-parse.
 *
 * Opening reads only the container, the OPF and the TOC. Spine documents parse
 * one at a time, when a chapter is first laid out, and stylesheets parse once per
 * file instead of once per chapter that links them.
 */
internal class ParsedEpub(
    val zip: ZipReader,
    private val opf: OpfPackage,
    /** Zip paths of the spine documents, in reading order. Reading this parses nothing. */
    val spinePaths: List<String>,
    val metadata: EpubMetadata,
    /** The contents, the pages of the print edition and the landmarks. */
    val navigation: BookNavigation,
    /** How each spine document asks to be shown, parallel to [spinePaths] (#37). */
    val renditions: List<EpubRendition>,
    /** Whether the manifest marks each spine document `scripted`, parallel to [spinePaths] (#40). */
    private val manifestScripted: List<Boolean> = List(spinePaths.size) { false },
    /** The zip path of each spine document's media overlay, and its duration, parallel to [spinePaths] (#36). */
    private val overlays: List<Pair<String, Double?>?> = List(spinePaths.size) { null },
    /** Whether the manifest marks each spine document `remote-resources`, parallel to [spinePaths] (#38). */
    private val manifestRemote: List<Boolean> = List(spinePaths.size) { false },
    /** Whether each spine document is in the linear reading order, parallel to [spinePaths] (#928). */
    val linear: List<Boolean> = List(spinePaths.size) { true },
    /**
     * For each spine entry that is an image shown as a page, the zip path of its fallback document,
     * or an empty string without one, parallel to [spinePaths]; null for a document (#614).
     */
    private val imageFallbacks: List<String?> = List(spinePaths.size) { null },
    /** Zip paths that encryption.xml lists under an algorithm other than a font obfuscation, which no read returns (#875). */
    private val encrypted: Set<String> = emptySet(),
    /** The documents of the reading order that the archive does not hold (#1438). */
    val missing: List<String> = emptyList(),
) {

    val spineCount: Int get() = spinePaths.size

    /** The same immutable image resources survive chapter eviction and settings changes (#371). */
    val imageIdentities = KiteImageIdentity()

    /** The blobs that the book's scripts named with blob URLs, which the reader loads as files of the book (#533). */
    val blobs = BlobUrlStore()

    /** What the scripts of closed chapters left in the trees and the canvases of the book. */
    val scriptLeftovers = io.github.yuroyami.kitepdf.epub.script.ScriptLeftovers()

    /**
     * The pixels that scripts wrote into canvases, which the chapter trees here name: with the
     * trees, so every document over the book, whatever its settings, paints them (#610, #854).
     */
    val canvasImages = io.github.yuroyami.kitepdf.epub.script.CanvasImages()

    /** Whether [chapter] keeps the fixed pages its author set, rather than reflowing. */
    fun isFixed(chapter: Int): Boolean = renditions.getOrNull(chapter)?.let(::keepsSize) == true

    /** Whether every chapter keeps fixed pages. */
    val allFixed: Boolean = renditions.isNotEmpty() && renditions.all(::keepsSize)

    /** A pre-paginated chapter keeps the size its author set, and so does each chapter of a roll (#506). */
    private fun keepsSize(rendition: EpubRendition): Boolean =
        rendition.layout == EpubLayout.PRE_PAGINATED || rendition.layout == EpubLayout.ROLL

    private val overlayLock = KiteLock()
    private val overlayCache = arrayOfNulls<EpubMediaOverlay>(spinePaths.size)

    /**
     * [chapter]'s media overlay, parsed on first use and kept, or null when it has none (#36). An
     * overlay that several chapters share holds the clips of each, so a chapter keeps those whose
     * text is in no other chapter (EPUB Media Overlays 3.3, 3.1, #522).
     */
    fun mediaOverlay(chapter: Int): EpubMediaOverlay? {
        val (path, duration) = overlays[chapter] ?: return null
        overlayLock.withLock { overlayCache[chapter] }?.let { return it }
        val clips = SmilParser.clips(zip.readText(path).orEmpty(), path)
        val shared = overlays.count { it?.first == path } > 1
        val own = if (!shared) clips else clips.filter { clip ->
            spinePaths.indexOf(storedPath(clip.textHref.substringBefore('#'))).let { it < 0 || it == chapter }
        }
        val overlay = EpubMediaOverlay(own, duration)
        return overlayLock.withLock { overlayCache[chapter] ?: overlay.also { overlayCache[chapter] = it } }
    }

    private val scriptLock = KiteLock()
    private val scriptFound = arrayOfNulls<Boolean>(spinePaths.size)

    /**
     * Whether [chapter] is scripted: the manifest marks it, or its document has a `script`
     * element (#40), or one of its frames shows a document of the book whose scripts run (#528).
     * Reads the markup once, without building a tree.
     */
    fun isScripted(chapter: Int): Boolean {
        if (manifestScripted[chapter]) return true
        scriptLock.withLock { scriptFound[chapter] }?.let { return it }
        val path = spinePaths[chapter]
        val found = runsScripts(chapterText(chapter), path)
        scriptLock.withLock { scriptFound[chapter] = found }
        return found
    }

    /** Whether [chapter]'s own document runs scripts: the manifest marks it, or it has a `script` element (#528). */
    fun hasOwnScripts(chapter: Int): Boolean = manifestScripted[chapter] || spine(chapter).hasScript

    /**
     * Whether the markup [text] of the document at [path] has a `script` element, or an `iframe` or
     * an `object` whose document in the book is marked `scripted` or runs scripts itself, within
     * [MAX_FRAME_NESTING] levels. The frames are walked breadth first, and each distinct document is
     * read once: a list of every path through the frames read the last document once for each path,
     * k^7 times for k frames a document, so a 3 KB book asked for 10^9 reads (#987).
     */
    private fun runsScripts(text: String, path: String): Boolean {
        val visited = HashSet<String>().apply { add(path) }
        var level = listOf(text to path)
        var depth = 1
        while (level.isNotEmpty()) {
            val next = ArrayList<Pair<String, String>>()
            for ((markup, at) in level) {
                val dir = dirOf(at)
                for (token in KiteXml.tokenize(markup)) {
                    if (token !is KiteXmlToken.Open) continue
                    val name = token.name.substringAfterLast(':')
                    if (name.equals("script", ignoreCase = true)) return true
                    val src = embeddedSource(name.lowercase(), token.attrs)?.takeIf { !URL_SCHEME.containsMatchIn(it) } ?: continue
                    val framed = storedPath(EpubDocument.resolvePath(dir, src).substringBefore('#'))
                    if (depth >= MAX_FRAME_NESTING || !visited.add(framed)) continue
                    if (itemsByPath[framed]?.hasProperty("scripted") == true) return true
                    zip.readText(framed)?.let { next.add(it to framed) }
                }
            }
            level = next
            depth++
        }
        return false
    }

    val spineIndices: IntRange get() = spinePaths.indices

    /** The bytes of the book's remote resources, for every document over this parse (#38). */
    val remote = RemoteResources(spinePaths.size)

    private val remoteLock = KiteLock()
    private val remoteRefCache = arrayOfNulls<RemoteRefs>(spinePaths.size)

    /**
     * Whether [chapter] names a resource outside the container: the manifest marks it
     * `remote-resources` (EPUB 3.3, D.6.4), or its markup or styles name an http or https URL (#38).
     */
    fun hasRemoteResources(chapter: Int): Boolean = manifestRemote[chapter] || remoteRefs(chapter).all.isNotEmpty()

    /**
     * The http and https URLs that [chapter] names, found in its markup and its styles without a
     * layout (#38). The layout needs an image whose markup gives no width or no height, since its
     * bytes size its box, and a font. The rest only paint: an image whose markup gives both, a
     * background, and a picture inside an `<svg>`. A rule of a style sheet counts whether or not
     * an element matches it.
     */
    fun remoteRefs(chapter: Int): RemoteRefs {
        remoteLock.withLock { remoteRefCache[chapter] }?.let { return it }
        val sp = spine(chapter)
        val layout = LinkedHashSet<String>()
        val all = LinkedHashSet<String>()
        fun px(value: String?) = value?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.takeIf { it > 0.0 }
        fun walk(el: KiteXmlNode.Element, inSvg: Boolean) {
            val src = when (el.tag) {
                "img", "image" -> pictureAddress(el)
                "video" -> el.attrs["poster"]
                else -> null
            }?.let { EpubDocument.resolvePath(sp.docDir, it) }
            if (src != null && isRemoteUrl(src)) {
                all += src
                // An `<svg>` paints its own pictures, and a box whose markup gives both sides keeps them.
                if (!inSvg && (px(el.attrs["width"]) == null || px(el.attrs["height"]) == null)) layout += src
            }
            el.attrs["style"]?.let { remoteCssUrls(it, all) }
            for (c in el.children) if (c is KiteXmlNode.Element) walk(c, inSvg || el.tag == "svg")
        }
        walk(sp.tree, inSvg = false)
        for (rule in sp.rules) for (declaration in rule.declarations) remoteCssUrls(declaration.value, all)
        for ((rule, _) in fontFaceRules + sp.faceRules) for (url in remoteSourcesOf(rule)) {
            layout += url
            all += url
        }
        val refs = RemoteRefs(layout.toList(), all.toList())
        return remoteLock.withLock { remoteRefCache[chapter] ?: refs.also { remoteRefCache[chapter] = it } }
    }

    /** True once a script of the book had a window, so an address may come from a script and not from the book. */
    @kotlin.concurrent.Volatile
    var scriptsRan: Boolean = false

    /**
     * Whether the files of the book name the remote [url] as a resource: a manifest item, a picture, a media
     * source or a track of a document, or an `url()` of a style. A script cannot add to it, so an address
     * that is not here carries what the script put into it.
     */
    fun namesRemote(url: String): Boolean = url in namedRemotes || normalRemote(url) in namedRemotes

    /** [url] as a script reads it back from the book: the URL parser writes hosts, spaces and letters its own way. */
    private fun normalRemote(url: String): String =
        io.github.yuroyami.kitepdf.epub.script.WhatwgUrl.parse(url)?.href(excludeFragment = true) ?: url.substringBefore('#')

    /** Read once, and only for a book whose scripts ran and that shows a remote address. */
    private val namedRemotes: Set<String> by lazy {
        val out = HashSet<String>()
        val read = HashSet<String>()
        /** The remote address [value], or what a `data:` address names in its turn. */
        fun add(value: String?, sheet: Boolean = false) {
            val url = value?.trim() ?: return
            if (isRemoteUrl(url)) out += url.substringBefore('#')
            else if (KiteDataUrl.isDataUrl(url) && read.size < MAX_NAMING_FILES && read.add(url)) {
                val type = KiteDataUrl.essenceOf(url)
                if (sheet || type == "text/css") readTextAt(url)?.let { remoteCssUrls(it, out) }
                else if (type != null && isDocument(type)) readTextAt(url)?.let { document(it, out, ::add) }
            }
        }
        fun css(path: String) { if (read.add(path)) readTextAt(path)?.let { remoteCssUrls(it, out) } }
        for ((path, item) in itemsByPath) {
            if (isRemoteUrl(path)) { add(path); continue }
            val type = item.mediaType?.substringBefore(';')?.trim()?.lowercase()
            when {
                type == "text/css" || path.endsWith(".css", ignoreCase = true) -> css(path)
                type != null && isDocument(type) -> readTextAt(path)?.let { text ->
                    // A sheet that a document links is one whatever type the manifest gives it.
                    document(text, out) { value, sheet -> if (sheet && !KiteDataUrl.isDataUrl(value.orEmpty()) && !isRemoteUrl(value.orEmpty())) css(EpubDocument.resolvePath(dirOf(path), value.orEmpty())) else add(value, sheet) }
                }
            }
        }
        for (chapter in spinePaths.indices) if (spinePaths[chapter] !in itemsByPath) document(chapterText(chapter), out, ::add)
        HashSet(out).mapTo(out, ::normalRemote)
        out
    }

    private fun isDocument(type: String) = type == "application/xhtml+xml" || type == "text/html" || type == "image/svg+xml"

    /**
     * Gives [add] each address that the markup [text] names as a resource, and whether it is that of a style
     * sheet, and [out] each one in its styles. A `data-` attribute counts, where a book keeps the address of a
     * picture that its script loads late.
     */
    private fun document(text: String, out: MutableSet<String>, add: (value: String?, sheet: Boolean) -> Unit) {
        // Without one of these there is no such address, except in a style sheet that the head links.
        val named = listOf("https:", "data:", "&#", "&colon;").any { text.contains(it, ignoreCase = true) }
        if (!named && !text.contains("stylesheet", ignoreCase = true)) return
        var style = false
        for (token in KiteXml.tokenize(if (named) text else text.substringBefore("<body"))) when (token) {
            is KiteXmlToken.Open -> {
                val name = token.name.substringAfterLast(':').lowercase()
                style = name == "style" && !token.selfClose
                for ((key, value) in token.attrs) when (val attr = key.substringAfterLast(':').lowercase()) {
                    "src", "poster" -> if (name != "script") add(value, false)
                    "href" -> when (name) {
                        "image", "feimage", "img" -> add(value, false)
                        "link" -> if (token.attrs.any { (k, v) -> k.equals("rel", ignoreCase = true) && v.contains("stylesheet", ignoreCase = true) }) add(value, true)
                    }
                    "srcset" -> for (part in value.split(SRCSET_SPACE)) add(part.trim(','), false)
                    "style", "fill", "stroke", "filter", "mask" -> remoteCssUrls(value, out)
                    else -> if (attr == "background") add(value, false) else if (attr.startsWith("data-")) for (part in value.split(SRCSET_SPACE)) add(part.trim(','), false)
                }
            }
            is KiteXmlToken.Close -> style = false
            is KiteXmlToken.Text -> if (style) remoteCssUrls(token.text, out)
            else -> {}
        }
    }

    /** Whether a font of [chapter] may come from a remote source, so each document resolves its faces (#38). */
    fun hasRemoteFonts(chapter: Int): Boolean =
        fontFaceRules.any { (rule, _) -> remoteFirst(rule) } || spine(chapter).faceRules.any { (rule, _) -> remoteFirst(rule) }

    private val spineLock = KiteLock()
    private val spineCache = arrayOfNulls<ParsedSpine>(spinePaths.size)

    private val sheetLock = KiteLock()
    private val sheetCache = HashMap<String, List<StyleRule>>()
    private var sheetCount = 0

    /**
     * [chapter]'s DOM and CSS, parsed on first use and kept. Parsing runs outside
     * the lock; if two threads race, the first to publish wins and both get that
     * instance, so the book never holds two trees for one chapter.
     */
    fun spine(chapter: Int): ParsedSpine {
        spineLock.withLock { spineCache[chapter] }?.let { return it }
        val built = buildSpine(chapter)
        return spineLock.withLock { spineCache[chapter] ?: built.also { spineCache[chapter] = it } }
    }

    /** The text of [chapter]'s document, which a chapter's scripts parse again for what the layout's tree drops (#544, #546). */
    fun chapterText(chapter: Int): String {
        val fallback = imageFallbacks[chapter] ?: return zip.readText(spinePaths[chapter]) ?: ""
        return imagePageText(chapter, fallback)
    }

    private val imagePages = arrayOfNulls<String>(spinePaths.size)

    /**
     * The document of [chapter], an image that the spine lists: the image alone at its own size,
     * with the text of [fallback], its fallback document, as its alternative text (#614). Built on
     * first use, so opening a book reads no image.
     */
    private fun imagePageText(chapter: Int, fallback: String): String {
        spineLock.withLock { imagePages[chapter] }?.let { return it }
        val path = spinePaths[chapter]
        // A JPEG can hold a long header before its frame, so a short prefix that misses it reads the whole file.
        val size = zip.readPrefix(path, IMAGE_HEADER_BYTES)?.let(ImagePage::size) ?: zip.read(path)?.let(ImagePage::size)
        val alt = fallback.takeIf { it.isNotEmpty() }?.let { readTextAt(it) }
            ?.let { plainText(HtmlParser.parse(it, html = mediaTypeOf(fallback)?.lowercase() == "text/html")) }.orEmpty()
        val text = ImagePage.document(path.substringAfterLast('/'), size?.first, size?.second, alt)
        return spineLock.withLock { imagePages[chapter] ?: text.also { imagePages[chapter] = it } }
    }

    /** The text of [root]'s body, its white space folded. */
    private fun plainText(root: KiteXmlNode.Element): String {
        val out = StringBuilder()
        fun walk(el: KiteXmlNode.Element) {
            if (el.tag == "head" || el.tag == "script" || el.tag == "style") return
            for (c in el.children) when (c) {
                is KiteXmlNode.Element -> walk(c)
                is KiteXmlNode.Text -> out.append(c.text).append(' ')
                is KiteXmlNode.Comment -> {}
            }
        }
        walk(root)
        return out.toString().split(Regex("[ \\t\\n\\u000B\\u000C\\r]+")).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Whether [chapter]'s document has been parsed yet. For tests and diagnostics. */
    fun isSpineParsed(chapter: Int): Boolean =
        chapter in spinePaths.indices && spineLock.withLock { spineCache[chapter] } != null

    /** A tree that scripts made for each chapter, which the layout reads in place of the document's own (#41). */
    private val scriptedSpines = arrayOfNulls<ParsedSpine>(spinePaths.size)

    /** How many times scripts gave each chapter a new tree (#41). */
    private val treeVersions = IntArray(spinePaths.size)

    /** How many times scripts gave any chapter a new tree, counted when it happens (#41). */
    val treeRevision: Int get() = spineLock.withLock { revision }
    private var revision = 0

    /**
     * Whether the layout of [chapter] keeps the element of each run and box, so that a tap finds
     * the element under it: in a chapter the manifest marks `scripted` or whose document has a
     * script, and in one whose scripts gave it a tree (#41). Every other chapter lays out as it did.
     */
    fun tracksElements(chapter: Int): Boolean =
        manifestScripted[chapter] || treeVersion(chapter) > 0 || spine(chapter).hasScript

    private val treeChanges = MutableStateFlow(0)

    /** How many times scripts gave any chapter a new tree, for every document over this parse (#41). */
    val chapterChanges: StateFlow<Int> = treeChanges.asStateFlow()

    /**
     * What the layout reads for [chapter]: the tree and rules that scripts gave it last, else its
     * document's own parse (#41).
     */
    fun layoutSpine(chapter: Int): ParsedSpine = spineLock.withLock { scriptedSpines[chapter] } ?: spine(chapter)

    /** How many times scripts gave [chapter] a new tree: 0 while it shows its document as parsed (#41). */
    fun treeVersion(chapter: Int): Int = spineLock.withLock { treeVersions[chapter] }

    /** What a script made [chapter], or null while it shows its own markup, which [restoreTree] puts back (#955). */
    fun scriptedSpine(chapter: Int): ParsedSpine? = spineLock.withLock { scriptedSpines[chapter] }

    /** Makes [spine], an earlier [scriptedSpine], what the layout reads for [chapter] again, as after a layout that failed (#955). */
    fun restoreTree(chapter: Int, spine: ParsedSpine?): Int = spineLock.withLock {
        scriptedSpines[chapter] = spine
        revision++
        ++treeVersions[chapter]
    }

    /**
     * Makes the layout read the document of [chapter] itself again, or of the frame of it that shows
     * [frame], as it was before its scripts ran, and tells the viewers.
     */
    fun dropTree(chapter: Int, frame: String?) {
        spineLock.withLock {
            if (frame == null) {
                if (scriptedSpines[chapter] == null) return
                scriptedSpines[chapter] = null
                ++treeVersions[chapter]
            } else {
                val key = chapter to frame
                if (scriptedFrames.remove(key) == null) return
                frameVersions[key] = (frameVersions[key] ?: 0) + 1
                chapterFrameVersions[chapter]++
            }
            revision++
        }
        announceTreeChange()
    }

    /**
     * Makes [tree] what the layout reads for [chapter] from now on, with the rules of its own style
     * elements and links, and returns the chapter's new tree version (#41). A document over this
     * parse lays the chapter out again when it next needs it. [announceTreeChange] tells the
     * viewers, once the caller has the new pages ready.
     */
    fun replaceTree(chapter: Int, tree: KiteXmlNode.Element): Int {
        val built = buildSpine(chapter, tree)
        return spineLock.withLock {
            scriptedSpines[chapter] = built
            revision++
            ++treeVersions[chapter]
        }
    }

    private val frameSpines = HashMap<String, ParsedSpine?>()
    private val scriptedFrames = HashMap<Pair<Int, String>, ParsedSpine>()
    private val frameVersions = HashMap<Pair<Int, String>, Int>()
    private val chapterFrameVersions = IntArray(spinePaths.size)

    /**
     * The parse of the document at [path] that a frame shows, or null when the book has no
     * document there (#528). A path in the zip, a data URL or a blob URL; parsed once and kept.
     */
    fun frameSpine(path: String): ParsedSpine? {
        spineLock.withLock { if (path in frameSpines) return frameSpines[path] }
        val text = readTextAt(path)
        val type = mediaTypeOf(path)?.lowercase()
        val built = text?.let { HtmlParser.parse(it, html = type == "text/html").also(::resolveSwitches) }?.let { buildSpine(path, it) }
        return spineLock.withLock { if (path in frameSpines) frameSpines[path] else built.also { frameSpines[path] = it } }
    }

    /** The text of the document at [path] that a frame shows, which its scripts' DOM reads (#528). */
    fun frameText(path: String): String = readTextAt(path).orEmpty()

    /** What the layout reads for the frame of [chapter] that shows [path]: the tree its scripts gave it last, else the document (#528). */
    fun frameLayoutSpine(chapter: Int, path: String): ParsedSpine? =
        spineLock.withLock { scriptedFrames[chapter to path] } ?: frameSpine(path)

    /** How many times scripts gave the frame of [chapter] that shows [path] a new tree (#528). */
    fun frameVersion(chapter: Int, path: String): Int = spineLock.withLock { frameVersions[chapter to path] ?: 0 }

    /** How many times scripts gave any frame of [chapter] a new tree (#528). */
    fun framesVersion(chapter: Int): Int = spineLock.withLock { chapterFrameVersions[chapter] }

    /** Makes [tree] what the layout reads for the frame of [chapter] that shows [path], as [replaceTree] does for a chapter (#528). */
    fun replaceFrameTree(chapter: Int, path: String, tree: KiteXmlNode.Element) {
        val built = buildSpine(path, tree)
        spineLock.withLock {
            scriptedFrames[chapter to path] = built
            frameVersions[chapter to path] = (frameVersions[chapter to path] ?: 0) + 1
            chapterFrameVersions[chapter]++
            revision++
        }
    }

    /** Whether the document at [path] has a `script` element, or the manifest marks it `scripted` (#528). */
    fun isScriptedFrame(path: String): Boolean =
        itemsByPath[path]?.hasProperty("scripted") == true || frameSpine(path)?.hasScript == true

    /** Tells every document's viewers that a chapter has a new tree (#41). */
    fun announceTreeChange() {
        treeChanges.update { it + 1 }
    }

    /** The fragment of each chapter's URL, normalized, or null before the reader reached one (#550). */
    private val fragments = arrayOfNulls<String>(spinePaths.size)

    /** How many script sessions hold each chapter's live tree, where they mark the target themselves (#550). */
    private val treeHolders = IntArray(spinePaths.size)

    fun fragment(chapter: Int): String? = spineLock.withLock { fragments[chapter] }

    /** Sets [chapter]'s fragment, and answers whether it changed. */
    fun setFragment(chapter: Int, fragment: String): Boolean = spineLock.withLock {
        if (fragments[chapter] == fragment) false else { fragments[chapter] = fragment; true }
    }

    fun holdTree(chapter: Int, held: Boolean) {
        spineLock.withLock { treeHolders[chapter] += if (held) 1 else -1 }
    }

    fun treeHeld(chapter: Int): Boolean = spineLock.withLock { treeHolders[chapter] > 0 }

    /** Keeps one change of [narrationMark], and of the trees it marks, at a time (#525). */
    val narrationLock = KiteLock()

    /** The element that a reading aloud marks, or null. Read and written under [narrationLock]. */
    var narrationMark: NarrationMark? = null

    /** How many stylesheet files have been parsed. One per file, never one per chapter. */
    val sheetsParsed: Int get() = sheetLock.withLock { sheetCount }

    private val programLock = KiteLock()

    /**
     * Parsed font programs by zip path, null for a file that would not parse.
     * One per file, however many `@font-face` rules name it: a converter that
     * repeats the book's font in every chapter's own `<style>` otherwise gave
     * the book one parsed font per chapter, each with its own bytes and glyph
     * caches, and no budget counted them (#224).
     */
    private val programCache = HashMap<String, FontProgram?>()
    private var programCount = 0

    /** How many font files have been read and parsed. One per file, never one per chapter. */
    val fontFilesParsed: Int get() = programLock.withLock { programCount }

    /**
     * Every `@font-face` declared by a stylesheet in the OPF manifest, with the
     * folder its urls resolve against. Read once, on the first chapter layout,
     * not at open time.
     *
     * `url()` resolves against the stylesheet's own directory, which is what CSS
     * says and what a book with its CSS and its documents in different folders
     * needs. Faces declared inside a document's inline `<style>` are not here;
     * they belong to that one document (see [ParsedSpine.localFaces]).
     */
    val fontFaceRules: List<Pair<FontFaceRule, String>> by lazy {
        val found = ArrayList<Pair<FontFaceRule, String>>()
        for (item in opf.items) {
            if (item.mediaType != "text/css" && !item.href.endsWith(".css", ignoreCase = true)) continue
            val path = storedPath(EpubDocument.resolvePath(opf.baseDir, item.href))
            if (path in encrypted) continue
            val text = zip.readText(path) ?: continue
            if ("@font-face" !in text) continue // cheap reject: most books have none
            for (rule in CssParser.parseAll(text, Origin.AUTHOR).fontFaces) found.add(rule to dirOf(path))
        }
        found
    }

    /**
     * The faces of [fontFaceRules], loaded from the zip. A rule whose first source is remote takes
     * its next one here; a document whose fonts may be remote resolves its own faces (#38).
     */
    val fonts: FontRegistry by lazy {
        val found = fontFaceRules
        if (found.isEmpty()) FontRegistry.EMPTY
        else FontRegistry(found.mapNotNull { (rule, dir) -> loadFace(rule, dir) { null } })
    }

    /** Obfuscated zip path -> algorithm URI, for the mangled fonts some retailers ship. */
    private val obfuscation: Map<String, String> by lazy { parseEncryption(zip) }

    private fun buildSpine(chapter: Int): ParsedSpine =
        // An entry that will not inflate becomes an empty document: the chapter
        // yields no pages, which is what skipping it used to do.
        buildSpine(chapter, HtmlParser.parse(chapterText(chapter), html = isHtmlChapter(chapter)).also(::resolveSwitches))

    /** Each chapter's well-formedness errors, once they were asked for (#517). */
    private val markupErrorsOf = arrayOfNulls<List<KiteXmlError>>(spinePaths.size)

    /** Where [chapter]'s document breaks the rules of XML; empty for one served as `text/html` (#517). */
    fun markupErrors(chapter: Int): List<KiteXmlError> = markupErrorsOf[chapter]
        ?: (if (isHtmlChapter(chapter)) emptyList() else KiteXml.wellFormednessErrors(chapterText(chapter), MARKUP_ERROR_LIMIT))
            .also { markupErrorsOf[chapter] = it }

    /** Whether the manifest serves [chapter] as `text/html`, which HTML's parser reads, where XHTML's is XML (#547). */
    fun isHtmlChapter(chapter: Int): Boolean = mediaTypeOf(spinePaths[chapter])?.lowercase() == "text/html"

    /** [chapter]'s parse with [tree] as its document: the rules and faces of its style elements and links. */
    private fun buildSpine(chapter: Int, tree: KiteXmlNode.Element): ParsedSpine = buildSpine(spinePaths[chapter], tree)

    /** The parse of the document at [path] with [tree] as its document: the rules and faces of its style elements and links. */
    private fun buildSpine(path: String, tree: KiteXmlNode.Element): ParsedSpine {
        val docDir = path.substringBeforeLast('/', "")
        val rules = ArrayList<StyleRule>()
        val faces = ArrayList<EmbeddedFace>()
        val faceRules = ArrayList<Pair<FontFaceRule, String>>()
        walkStyleSources(
            tree, docDir,
            onLink = { sheet, media -> rules.addAll(withMedia(sheetRules(storedPath(sheet)), media)) },
            onInline = { text, media ->
                val css = CssParser.parseAll(absoluteUrls(inlineImports(text, docDir, 0, HashSet()), docDir), Origin.AUTHOR)
                rules.addAll(withMedia(css.rules, media))
                for (rule in css.fontFaces) {
                    faceRules += rule to docDir
                    if (!remoteFirst(rule)) loadFace(rule, docDir) { null }?.let(faces::add)
                }
            },
        )
        return ParsedSpine(tree, rules, docDir, parseViewport(tree), path, faces, faceRules, ::storedPath)
    }

    /** Manifest items by their zip path, for the fallback of a resource that a document names by path. */
    private val itemsByPath: Map<String, OpfItem> by lazy {
        opf.items.associateBy { storedPath(EpubDocument.resolvePath(opf.baseDir, it.href)) }
    }

    /** [path] as the zip spells it: a book may name a file in another case than the file has (#1177). */
    fun storedPath(path: String): String = if (KiteDataUrl.isDataUrl(path)) path else zip.stored(path)

    /**
     * The media type that the manifest gives the file at [path], or that a data URL declares, or
     * the type of the blob a blob URL names (#533), or null.
     */
    fun mediaTypeOf(path: String): String? =
        if (isBlobUrl(path)) blobs.resolve(path)?.essence else KiteDataUrl.essenceOf(path) ?: itemsByPath[storedPath(path)]?.mediaType

    /** The time of the scripts that run in each chapter, which every layout of the book moves on (#1378). A new map for each change. */
    @kotlin.concurrent.Volatile
    private var scriptClocks: Map<Int, () -> Long> = emptyMap()

    fun setScriptClock(chapter: Int, clock: () -> Long) {
        scriptClocks = scriptClocks + (chapter to clock)
    }

    fun scriptTime(chapter: Int): Long? = scriptClocks[chapter]?.invoke()

    /** True when [path] names an SVG file, by its name or the type it declares, a blob's included (#533). */
    fun namesSvg(path: String): Boolean =
        if (isBlobUrl(path)) blobs.resolve(path)?.essence == "image/svg+xml" else io.github.yuroyami.kitepdf.epub.namesSvg(path)

    /** The bytes of the file at [path], of the data URL [path] is (#514), or of the blob a blob URL names (#533). A fragment is ignored. */
    fun read(path: String): ByteArray? = readAt(path)

    /** What [read] answers for [path], as a source that reads a file of the book piece by piece (#1439). */
    fun open(path: String): KiteResourceSource? = when {
        KiteDataUrl.isDataUrl(path) || isBlobUrl(path) -> readAt(path)?.let(::HeldResource)
        else -> storedPath(path.substringBefore('#')).takeIf { it !in encrypted && listed(it) }?.let(zip::open)
    }

    /** The bytes of a URL that carries them. */
    private class HeldResource(private val bytes: ByteArray) : KiteResourceSource {
        override val size: Long get() = bytes.size.toLong()

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= size) return -1
            val n = minOf(length.toLong(), size - position).toInt()
            bytes.copyInto(into, offset, position.toInt(), position.toInt() + n)
            return n
        }

        override fun close() {}
    }

    /** Whether [read] answers bytes for [path], without reading them (#612). */
    fun hasFile(path: String): Boolean = when {
        KiteDataUrl.isDataUrl(path) -> true
        isBlobUrl(path) -> blobs.resolve(path) != null
        else -> zip.entry(path.substringBefore('#'))?.name?.let { it !in encrypted && listed(it) } == true
    }

    /** The size in bytes of what [read] answers for [path], without reading it; for a data URL, the length of the URL. */
    fun sizeOf(path: String): Long = when {
        KiteDataUrl.isDataUrl(path) -> path.length.toLong()
        isBlobUrl(path) -> blobs.resolve(path)?.bytes?.size?.toLong() ?: 0L
        else -> zip.entry(path.substringBefore('#'))?.uncompressedSize?.coerceAtLeast(0L) ?: 0L
    }

    /**
     * The zip paths of the items that the fallback chain of the item at [path] names after it,
     * in order. Empty for a path that is not in the manifest or has no fallback (#27).
     */
    fun fallbackPaths(path: String): List<String> {
        val item = itemsByPath[storedPath(path)] ?: return emptyList()
        return opf.fallbackChain(item.id).drop(1).map { storedPath(EpubDocument.resolvePath(opf.baseDir, it.href)) }
    }

    /** One stylesheet's rules, parsed once however many chapters link it. */
    private fun sheetRules(path: String): List<StyleRule> {
        sheetLock.withLock { sheetCache[path] }?.let { return it }
        val text = readTextAt(path) ?: ""
        val rules = CssParser.parse(absoluteUrls(inlineImports(text, dirOf(path), 0, hashSetOf(path)), dirOf(path)), Origin.AUTHOR)
        return sheetLock.withLock { sheetCache.getOrPut(path) { sheetCount++; rules } }
    }

    /**
     * The face of [rule], from the first of its sources that gives a usable font: one in the book,
     * or a remote one whose bytes [remoteBytes] has (#38). A source that is missing, unreadable or
     * no font yields to the next, as a browser tries the list in turn (CSS Fonts 4, 4.3; #880).
     */
    fun loadFace(rule: FontFaceRule, dir: String, remoteBytes: (String) -> ByteArray?): EmbeddedFace? {
        for (url in sourceOrder(rule)) {
            val program = (if (isRemoteUrl(url)) remoteProgram(url, remoteBytes(url)) else programAt(fontPath(dir, url))) ?: continue
            return EmbeddedFace(rule.family, rule.bold, rule.italic, program, rule.weights, rule.unicodeRanges)
        }
        return null
    }

    /**
     * [rule]'s sources in the author's order: `src` is a prioritized list, and its sources need
     * not hold the same font (CSS Fonts 4, 4.3; #882).
     */
    private fun sourceOrder(rule: FontFaceRule): List<String> = rule.srcUrls

    /** Whether [rule] tries a remote source before any source in the book (#38). */
    private fun remoteFirst(rule: FontFaceRule): Boolean = sourceOrder(rule).firstOrNull()?.let(::isRemoteUrl) == true

    /** The remote sources that [rule] tries before its first source in the book, in order (#38). */
    private fun remoteSourcesOf(rule: FontFaceRule): List<String> = sourceOrder(rule).takeWhile(::isRemoteUrl)

    /**
     * The program of the remote font [url] whose bytes are [bytes], parsed once per URL. Null
     * without bytes, even once another chapter has parsed it: a chapter laid out before the font
     * landed keeps laying out without it.
     */
    private fun remoteProgram(url: String, bytes: ByteArray?): FontProgram? {
        if (bytes == null) return null
        programLock.withLock { if (programCache.containsKey(url)) return programCache[url] }
        val parsed = FontProgram.parse(bytes)
        return programLock.withLock {
            if (programCache.containsKey(url)) programCache[url]
            else { programCount++; programCache[url] = parsed; parsed }
        }
    }

    /** The program of the font file at [path], parsed on first use and shared by every face after. */
    private fun programAt(path: String): FontProgram? {
        programLock.withLock { if (programCache.containsKey(path)) return programCache[path] }
        val raw = readAt(path) ?: return null
        val bytes = obfuscation[path]?.let { algorithm ->
            Deobfuscate.deobfuscate(raw, algorithm, opf.uniqueId ?: "", opf.identifiers)
                .also { if (it == null) kiteWarn { "epub: the font '$path' is scrambled with a key from a UUID, and the package has no identifier that is one" } }
        } ?: raw
        val parsed = FontProgram.parse(bytes)
        // Parsing ran outside the lock; the first to publish wins, as for chapters.
        return programLock.withLock {
            if (programCache.containsKey(path)) programCache[path]
            else { programCount++; programCache[path] = parsed; parsed }
        }
    }

    /** The sheet's own folder, falling back to the OPF's for books with wrong urls. */
    private fun fontPath(dir: String, url: String): String {
        val own = EpubDocument.resolvePath(dir, url)
        zip.entry(own)?.let { return it.name }
        return zip.entry(EpubDocument.resolvePath(opf.baseDir, url))?.name ?: own
    }

    /**
     * Replace `@import url(...)` / `@import "..."` with the imported sheet's
     * content, resolved zip-relative, recursively (depth cap 8, visited-set
     * cycle guard). Media conditions after the target are ignored, matching
     * the parser's always-on `@media` flattening.
     */
    private fun inlineImports(
        css: String,
        baseDir: String,
        depth: Int,
        visited: MutableSet<String>,
        budget: IntArray = intArrayOf(MAX_IMPORTED_CHARS),
    ): String {
        if (depth >= 8 || "@import" !in css) return css
        return CssScan.replaceImports(css) { target, conditions ->
            val path = storedPath(EpubDocument.resolvePath(baseDir, target))
            // [visited] holds the sheets on the way here, so only an import of one of them is a
            // cycle; a sheet imported again elsewhere takes its place in the cascade there too
            // (CSS Cascading 4, 2; #884). The budget bounds what repeated imports may add.
            if (budget[0] <= 0 || !visited.add(path)) ""
            else try {
                val text = readTextAt(path)?.let { absoluteUrls(inlineImports(it, dirOf(path), depth + 1, visited, budget), dirOf(path)) } ?: ""
                budget[0] -= text.length
                // A media query list after the target scopes the sheet as an @media block would (#841).
                val media = conditions.takeIf { it.isNotEmpty() && !it.equals("all", true) && !it.startsWith("supports(", true) && !it.startsWith("layer", true) }
                if (budget[0] < 0) "" else if (media != null && text.isNotEmpty()) "@media $media {\n$text\n}" else text
            } finally {
                visited.remove(path)
            }
        }
    }

    /** The bytes of the file at [path] in the zip, of the data URL [path] is (#514), or of the blob a blob URL names (#533). */
    private fun readAt(path: String): ByteArray? = when {
        KiteDataUrl.isDataUrl(path) -> KiteDataUrl.decode(path)?.bytes
        isBlobUrl(path) -> blobs.resolve(path)?.bytes
        else -> storedPath(path.substringBefore('#')).takeIf { it !in encrypted && listed(it) }?.let(zip::read)
    }

    /** The text of the file at [path] in the zip, of the data URL [path] is (#514), or of the blob a blob URL names (#533). */
    private fun readTextAt(path: String): String? = when {
        KiteDataUrl.isDataUrl(path) -> KiteDataUrl.decode(path)?.let { TextEncoding.decode(it.bytes) }
        isBlobUrl(path) -> blobs.resolve(path)?.let { TextEncoding.decode(it.bytes) }
        else -> storedPath(path).takeIf { it !in encrypted && listed(it) }?.let(zip::readText)
    }

    /**
     * Whether the book's documents may read the file at [path]: the manifest lists every resource
     * of the book, and a reading system does not use one it leaves out (EPUB Reading Systems 3.3,
     * 3.1). A file the zip does not hold is not refused here, so it stays a plain miss (#516).
     */
    private fun listed(path: String): Boolean {
        if (path in itemsByPath || zip.entry(path) == null) return true
        kiteWarn { "epub: '$path' is not in the manifest, so the book does not use it" }
        return false
    }

    companion object {
        /** How many well-formedness errors of a chapter the book keeps. */
        const val MARKUP_ERROR_LIMIT = 20


        /**
         * Read [bytes] far enough to know what the book is: container, OPF, TOC.
         * Spine documents and fonts stay unparsed until something asks for them.
         *
         * @throws EpubFormatException when the bytes are not a readable EPUB.
         */
        fun parse(bytes: ByteArray): ParsedEpub = parse(ZipReader(bytes))

        /** [parse] over a container that reads its entries from [source] as they are asked for. */
        fun parse(source: KiteByteSource): ParsedEpub = parse(ZipReader(source))

        /** [parse] over a container that [zip] has listed already. */
        fun parse(zip: ZipReader): ParsedEpub {
            zip.failure?.let { throw EpubFormatException(it.message ?: "the archive cannot be read", it.reason, it) }
            if (zip.names.isEmpty()) throw EpubFormatException("the archive of this book is empty")
            // A package file that is not there is one the missing end of the file took with it.
            fun lacks(what: String) = EpubFormatException(if (zip.isCutOff) "the file is cut off: $what" else what, if (zip.isCutOff) KiteFailureReason.CutOff else KiteFailureReason.Damaged)
            val opfPath = containerOpfPath(zip)
                ?: throw lacks("META-INF/container.xml missing or unreadable")
            val opf = Opf.parse(zip, opfPath)
                ?: throw lacks("OPF not found at $opfPath")
            fun pathOf(item: OpfItem) = zip.stored(EpubDocument.resolvePath(opf.baseDir, item.href))
            // A spine item of a type this engine does not render shows its fallback document (#27).
            // A chain without one shows its first file that is markup, which is a document under
            // the wrong media type, and else nothing: its bytes are not a document (#518).
            // Each document keeps the index of its spine entry, whose properties it takes (#37).
            val chains = opf.spineIdrefs.map { opf.fallbackChain(it) }
            if (chains.all { it.isEmpty() }) throw EpubFormatException("spine is empty in $opfPath")
            val spine = chains.indices.mapNotNull { index ->
                // An image that every target decodes shows as itself, and its fallback gives its alternative text (#614).
                val image = chains[index].firstOrNull()?.takeIf { it.mediaType?.lowercase() in ImagePage.TYPES }
                if (image != null) {
                    val fallback = opf.contentDocument(opf.spineIdrefs[index])
                        ?: chains[index].drop(1).firstOrNull { looksLikeMarkup(zip.readPrefix(pathOf(it), MARKUP_SNIFF_BYTES)) }
                    return@mapNotNull SpineDocument(pathOf(image), index, image, fallback?.let(::pathOf).orEmpty())
                }
                val item = opf.contentDocument(opf.spineIdrefs[index])
                    ?: chains[index].firstOrNull { looksLikeMarkup(zip.readPrefix(pathOf(it), MARKUP_SNIFF_BYTES)) }
                    ?: return@mapNotNull null
                SpineDocument(pathOf(item), index, item)
            }
            val present = spine.filter { document ->
                (document.path in zip.names).also { if (!it) kiteWarn { "epub: the archive has no file '${document.path}', so that chapter is left out" } }
            }
            // A resource encrypted with anything but a font obfuscation is ciphertext this engine
            // cannot undo, so it is a file the book does not hold (OCF 3.3, 4.4 and 4.5; #875).
            // A content document of the spine encrypted so means the book is under DRM.
            val encrypted = parseEncryption(zip).filterValues { it !in Deobfuscate.ALGORITHMS }.keys
            present.firstOrNull { it.path in encrypted }?.let {
                throw EpubFormatException(
                    "this book is encrypted: META-INF/encryption.xml lists '${it.path}' under " +
                        "an algorithm KitePDF cannot decrypt, so it opens only with that encryption removed",
                    KiteFailureReason.Unsupported,
                )
            }
            if (present.isEmpty()) throw lacks("spine has no readable documents")
            // The table of contents counts the chapters the book keeps, so an entry after a
            // missing file still finds its chapter (#563).
            val spinePaths = present.map { it.path }
            val navigation = TocParser.parse(zip, opf, spinePaths) { base, href -> zip.stored(EpubDocument.resolvePath(base, href)) }

            return ParsedEpub(
                zip = zip,
                opf = opf,
                spinePaths = spinePaths,
                metadata = buildMetadata(opf, zip) { zip.read(opfPath) },
                navigation = navigation,
                renditions = present.map { opf.renditionAt(it.index) },
                manifestScripted = present.map { it.item.hasProperty("scripted") },
                manifestRemote = present.map { it.item.hasProperty("remote-resources") },
                overlays = present.map { document ->
                    val overlayId = document.item.mediaOverlay ?: return@map null
                    val item = opf.itemsById[overlayId] ?: return@map null
                    pathOf(item) to opf.overlayDurations[overlayId]
                },
                imageFallbacks = present.map { it.imageFallback },
                linear = present.map { opf.spineLinear.getOrElse(it.index) { true } },
                encrypted = encrypted,
                missing = spine.map { it.path }.filter { it !in zip.names },
            )
        }

        /**
         * The file a spine entry shows: its zip [path], the [index] of the entry, and the manifest
         * [item]. For an image shown as a page, [imageFallback] is the zip path of its fallback
         * document, or an empty string without one (#614).
         */
        private class SpineDocument(val path: String, val index: Int, val item: OpfItem, val imageFallback: String? = null)

        /** [path] as the archive spells it, or unchanged when it holds no such file. */
        private fun ZipReader.stored(path: String): String = entry(path)?.name ?: path

        /** How far into a spine file without a document type [looksLikeMarkup] reads. */
        private const val MARKUP_SNIFF_BYTES = 512

        /** How much of a spine image [ImagePage.size] reads first for its size. */
        private const val IMAGE_HEADER_BYTES = 65_536

        /**
         * Whether [bytes] begin as markup does: past a byte order mark and white space, a `<`, in
         * UTF-8 or in UTF-16 of either byte order. A file of another kind, an image or a disk image,
         * does not, so it is not laid out as text (#518).
         */
        internal fun looksLikeMarkup(bytes: ByteArray?): Boolean {
            if (bytes == null) return false
            fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
            var i = 0
            var width = 1
            // In UTF-16 a character of ASCII sits in one byte of its two and the other is zero.
            var low = 0
            when {
                at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> i = 3
                at(0) == 0xFE && at(1) == 0xFF -> { i = 2; width = 2; low = 1 }
                at(0) == 0xFF && at(1) == 0xFE -> { i = 2; width = 2 }
                at(0) == 0 && at(1) > 0 -> { width = 2; low = 1 }
                at(0) > 0 && at(1) == 0 -> width = 2
            }
            while (i + width <= bytes.size) {
                if (width == 2 && at(i + 1 - low) != 0) return false
                when (at(i + low)) {
                    0x20, 0x09, 0x0A, 0x0D, 0x0C -> i += width
                    else -> return at(i + low) == '<'.code
                }
            }
            return false
        }

        private fun buildMetadata(opf: OpfPackage, zip: ZipReader, opfBytes: () -> ByteArray?): EpubMetadata {
            val coverHref = opf.items.firstOrNull { it.hasProperty("cover-image") }?.href
                ?: opf.metaCoverId?.let { opf.itemsById[it]?.href }
            return EpubMetadata(
                title = opf.title,
                creators = opf.creators,
                language = opf.language,
                identifier = opf.uniqueId,
                coverImagePath = coverHref?.let { zip.stored(EpubDocument.resolvePath(opf.baseDir, it)) },
                // A spine without a direction of its own, or with "default", progresses as a
                // vertical-rl book or a book in a right-to-left language reads (#512).
                rightToLeft = when (opf.direction?.trim()?.lowercase()) {
                    "rtl" -> true
                    "ltr" -> false
                    else -> opf.primaryWritingMode?.lowercase() == "vertical-rl" || isRightToLeftLanguage(opf.language)
                },
                rendition = opf.rendition,
                pronunciationLexicons = opf.items.filter { it.mediaType?.lowercase() == "application/pls+xml" }
                    .map { zip.stored(EpubDocument.resolvePath(opf.baseDir, it.href)) },
                narration = opf.narration,
                titleRightToLeft = opf.title?.let { readsRightToLeft(it, opf.titleDir, opf.packageDir) } == true,
                creatorsRightToLeft = opf.creators.mapIndexed { i, name -> readsRightToLeft(name, opf.creatorDirs.getOrNull(i), opf.packageDir) },
                more = {
                    opfBytes()?.let { bytes ->
                        runCatching { PackageMetadata(XmlDocument.parse(bytes)).read() }
                            .onFailure { kiteWarn { "epub: the package metadata does not read: ${it.message}" } }.getOrNull()
                    } ?: EpubMetadataEditor()
                },
            )
        }

        /** META-INF/encryption.xml -> obfuscated zip path -> algorithm URI. */
        private fun parseEncryption(zip: ZipReader): Map<String, String> {
            val xml = zip.readText("META-INF/encryption.xml") ?: return emptyMap()
            val map = HashMap<String, String>()
            var algo: String? = null
            for (t in KiteXml.tokenize(xml)) if (t is KiteXmlToken.Open) when (t.name) {
                "encrypteddata" -> algo = null
                "encryptionmethod" -> algo = t.attrs["algorithm"]
                "cipherreference" -> {
                    val uri = t.attrs["uri"]; val a = algo
                    if (uri != null && a != null) map[zip.stored(EpubDocument.resolvePath("", uri))] = a
                }
            }
            return map
        }

        /** META-INF/container.xml -> the OPF package path. */
        internal fun containerOpfPath(zip: ZipReader): String? {
            val xml = zip.readText("META-INF/container.xml") ?: return null
            for (t in KiteXml.tokenize(xml)) {
                // EPUB 3.3, the container file: full-path is a URL string relative to the root, so it
                // is percent-decoded as the book's other URLs are, and the zip holds the decoded name.
                // A name written as it is stored, which a URL string may not be, still opens (#868).
                if (t is KiteXmlToken.Open && t.name == "rootfile") t.attrs["full-path"]?.let { raw ->
                    val decoded = EpubDocument.resolvePath("", raw)
                    return if (zip.entry(decoded) != null || zip.entry(raw) == null) decoded else raw
                }
            }
            return null
        }

        /**
         * [rules] under the `media` attribute of the `link` or `style` element that brought them,
         * which means what an `@media` block around them would (HTML, 4.2.4 and 4.2.6; #841).
         */
        private fun withMedia(rules: List<StyleRule>, media: String?): List<StyleRule> {
            val m = media?.trim()?.takeIf { it.isNotEmpty() && !it.equals("all", ignoreCase = true) } ?: return rules
            return rules.map { StyleRule(it.selectors, it.declarations, it.origin, listOf(m) + it.media) }
        }

        /**
         * Visit the author CSS that applies in a document, in document order: linked sheets and
         * `<style>` blocks. A `title` names a style sheet set, of which a document shows one: the
         * first that a sheet names which is not an alternate one. A sheet without a title always
         * applies, and an alternate sheet waits for a reader to choose it, which no setting does
         * (HTML, 4.2.4 and 4.2.6; CSSOM, 6.2; #1172).
         */
        private fun walkStyleSources(
            tree: KiteXmlNode.Element,
            docDir: String,
            onLink: (String, String?) -> Unit,
            onInline: (String, String?) -> Unit,
        ) {
            var preferred: String? = null
            fun applies(el: KiteXmlNode.Element): Boolean {
                val title = el.attrs["title"]?.takeIf { it.isNotEmpty() } ?: return true
                return title == (preferred ?: title.also { preferred = it })
            }
            fun walk(el: KiteXmlNode.Element) {
                when (el.tag) {
                    "link" -> {
                        val rel = el.attrs["rel"].orEmpty().lowercase().split(' ', '\t', '\n', '\r', '\u000C')
                        val href = el.attrs["href"]
                        if ("stylesheet" in rel && "alternate" !in rel && href != null && applies(el)) {
                            onLink(EpubDocument.resolvePath(docDir, href), el.attrs["media"])
                        }
                    }
                    "style" -> if (applies(el)) onInline(buildString { for (c in el.children) if (c is KiteXmlNode.Text) append(c.text) }, el.attrs["media"])
                    else -> for (c in el.children) if (c is KiteXmlNode.Element) walk(c)
                }
            }
            walk(tree)
        }

        private fun dirOf(path: String): String = path.substringBeforeLast('/', "")

        /**
         * [css] with every relative `url()` made absolute against [baseDir], with a leading slash,
         * so a rule keeps the folder of its own sheet in whichever document it applies (#28).
         */
        internal fun absoluteUrls(css: String, baseDir: String): String {
            if (!css.contains("url(", ignoreCase = true)) return css
            return CssScan.replaceUrls(css) { whole, content ->
                val raw = content.trim()
                if (raw.isEmpty() || raw.startsWith('/') || raw.startsWith('#') || URL_SCHEME.containsMatchIn(raw)) whole
                else "url(\"/" + EpubDocument.resolvePath(baseDir, raw) + "\")"
            }
        }

        /** Adds each http or https `url()` of the CSS [text] to [into] (#38). */
        private fun remoteCssUrls(text: String, into: MutableSet<String>) {
            if (!text.contains("url(", ignoreCase = true)) return
            CssScan.replaceUrls(text) { whole, content ->
                val url = CssEdit.unescape(content.trim())
                if (isRemoteUrl(url)) into += url.substringBefore('#')
                whole
            }
        }

        /** The most `data:` addresses that are read for the remote ones in them. */
        private const val MAX_NAMING_FILES = 10_000

        private val SRCSET_SPACE = Regex("\\s+")

        private val URL_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

        private val VIEWBOX_SEPARATOR = Regex("[ \\t\\n\\u000B\\u000C\\r,]+")


        /**
         * Fixed-layout page size. An SVG document gives it in its root `viewBox` (EPUB 3.3,
         * 8.2.2.6, #26). An XHTML document gives it in `<meta name=viewport>`, else in the
         * width and height of its first `<svg>`.
         *
         * Of the viewport tag, EPUB Reading Systems 3.3 (8.1.2) asks for the first tag in document
         * order and the first `width` and `height` in it, and reads the number a value starts with
         * as pixels whatever unit follows. A value with no number, such as `device-width`, is the
         * reader's to supply (#502).
         */
        private fun parseViewport(tree: KiteXmlNode.Element): DeclaredIcb? {
            val root = tree.children.firstOrNull { it is KiteXmlNode.Element } as KiteXmlNode.Element?
            if (root != null && root.tag.equals("svg", true)) {
                // The parser lower-cases attribute names, as SvgImage.fromElement notes.
                val box = (root.attrs["viewBox"] ?: root.attrs["viewbox"])?.trim()?.split(VIEWBOX_SEPARATOR)?.mapNotNull { it.toDoubleOrNull() }
                if (box != null && box.size == 4 && box[2] > 0 && box[3] > 0) return DeclaredIcb(box[2] * 0.75, box[3] * 0.75)
            }
            var tag: DeclaredIcb? = null
            var tagSeen = false
            var svgSize: DeclaredIcb? = null
            // EPUB 3.3 gives the viewport in CSS pixels, 0.75pt each, the unit the layout uses (#111).
            fun px(s: String?) = s?.trim()?.removeSuffix("px")?.toDoubleOrNull()?.times(0.75)
            fun walk(el: KiteXmlNode.Element) {
                if (!tagSeen && el.tag == "meta" && el.attrs["name"]?.trim()?.lowercase() == "viewport") {
                    tagSeen = true
                    val content = el.attrs["content"].orEmpty()
                    // The first value of each key, found even in a tag whose syntax is wrong.
                    fun first(key: String) = VIEWPORT_ENTRY.findAll(content).firstOrNull { it.groupValues[1].lowercase() == key }
                        ?.groupValues?.get(2)?.let { VIEWPORT_NUMBER.find(it)?.value?.toDoubleOrNull() }
                        ?.takeIf { it > 0 }?.times(0.75)
                    val w = first("width"); val h = first("height")
                    if (w != null || h != null) tag = DeclaredIcb(w, h)
                }
                if (svgSize == null && el.tag.equals("svg", true)) {
                    val w = px(el.attrs["width"]); val h = px(el.attrs["height"])
                    if (w != null && h != null && w > 0 && h > 0) svgSize = DeclaredIcb(w, h)
                }
                for (c in el.children) if (c is KiteXmlNode.Element) walk(c)
            }
            walk(tree)
            return tag ?: svgSize
        }

        /** A `key=value` entry of a viewport tag; a key inside a longer name, such as `min-width`, does not count. */
        private val VIEWPORT_ENTRY = Regex("""(?<![\w-])(width|height)\s*=\s*([^,;\s]*)""", RegexOption.IGNORE_CASE)

        /** The number a viewport value starts with. */
        private val VIEWPORT_NUMBER = Regex("""^\+?(?:\d+(?:\.\d*)?|\.\d+)""")
    }
}

/** A URL with a scheme, which names nothing in the book for a frame (#528). */
private val URL_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

/** How deep frames nest before [ParsedEpub.isScripted] stops looking, as the page stops painting them (#528). */
private const val MAX_FRAME_NESTING = 8

/**
 * Replaces each `epub:switch` in [el] with the children of its first `case` whose required
 * namespace this engine renders, else with those of its `default` (EPUB 3.0.1 Content Documents,
 * 5.1). The switch is deprecated in EPUB 3.3, but books still carry it, and painting every branch
 * showed the content twice (#27).
 */
internal fun resolveSwitches(el: KiteXmlNode.Element) {
    var i = 0
    while (i < el.children.size) {
        val child = el.children[i]
        if (child !is KiteXmlNode.Element) {
            i++
            continue
        }
        val branches = child.children.filterIsInstance<KiteXmlNode.Element>()
        // The `switch` of SVG has neither a `case` nor a `default`, and the SVG picks its child.
        if (child.tag != "switch" || branches.none { it.tag == "case" || it.tag == "default" }) {
            resolveSwitches(child)
            i++
            continue
        }
        val chosen = branches.firstOrNull { it.tag == "case" && requiredNamespace(it)?.trim() in SWITCH_NAMESPACES }
            ?: branches.firstOrNull { it.tag == "default" }
        val replacement = chosen?.children.orEmpty()
        el.children.removeAt(i)
        el.children.addAll(i, replacement)
        for (node in replacement) if (node is KiteXmlNode.Element) node.parent = el
        // The branch may hold a switch of its own, so the loop reads the new children too.
    }
}

/**
 * The `required-namespace` of [case], in a tree whose attribute names are lowercased without their
 * prefix or in one that keeps them as written (#545): the last attribute whose name is that once
 * lowercased without its prefix, as the first tree keeps it, so both trees take the same branch.
 */
private fun requiredNamespace(case: KiteXmlNode.Element): String? =
    case.attrs.entries.lastOrNull { it.key.substringAfterLast(':').lowercase() == "required-namespace" }?.value

/** The namespaces a `case` may require for this engine to render it: XHTML, SVG and MathML (#32). */
private val SWITCH_NAMESPACES = setOf("http://www.w3.org/1999/xhtml", "http://www.w3.org/2000/svg", "http://www.w3.org/1998/Math/MathML")

/** Whether [el] or an element under it is a `script` element (#41). */
internal fun containsScript(el: KiteXmlNode.Element): Boolean =
    el.tag.substringAfterLast(':') == "script" || el.children.any { it is KiteXmlNode.Element && containsScript(it) }

/**
 * The most text one style sheet's imports may add. A sheet may be imported in many places, and a
 * tree of imports eight deep that names each sheet twice would otherwise grow 256-fold (#884).
 */
private const val MAX_IMPORTED_CHARS = 8 shl 20
