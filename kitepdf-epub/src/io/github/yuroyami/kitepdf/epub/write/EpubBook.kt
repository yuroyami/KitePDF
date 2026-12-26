package io.github.yuroyami.kitepdf.epub.write

import io.github.yuroyami.kitepdf.core.CivilTime
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteTarget
import io.github.yuroyami.kitepdf.core.KiteMediaType
import io.github.yuroyami.kitepdf.core.text.TextEncoding
import io.github.yuroyami.kitepdf.core.toPlainDecimal
import io.github.yuroyami.kitepdf.core.xml.XmlDocument
import io.github.yuroyami.kitepdf.core.xml.XmlElement
import io.github.yuroyami.kitepdf.core.zip.ZipPackage
import io.github.yuroyami.kitepdf.core.zip.ZipReader
import io.github.yuroyami.kitepdf.epub.CONTENT_TYPES
import io.github.yuroyami.kitepdf.epub.Deobfuscate
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.epub.EpubFormatException
import io.github.yuroyami.kitepdf.epub.EpubRendition
import io.github.yuroyami.kitepdf.epub.ImagePage
import io.github.yuroyami.kitepdf.epub.MAX_FALLBACK_HOPS
import io.github.yuroyami.kitepdf.epub.ParsedEpub
import io.github.yuroyami.kitepdf.epub.SmilClock

/** One `item` of the manifest, with the zip path that its `href` names. */
internal class BookItem(val element: XmlElement, val path: String) {
    val id: String get() = element["id"]?.trim().orEmpty()
    val mediaType: String get() = element["media-type"]?.trim()?.lowercase().orEmpty()
    var properties: List<String>
        get() = element["properties"].orEmpty().split(' ', '\t', '\n', '\r').filter { it.isNotEmpty() }
        set(value) { val now = value.joinToString(" ").ifEmpty { null }; if (now != element["properties"]) element["properties"] = now }
}

/** One chapter: its `itemref`, the item that names and the item whose document shows, which a fallback can make another one. */
internal class BookChapter(val itemref: XmlElement, val named: BookItem, val shown: BookItem)

/**
 * A book that is being changed: its files, its package document, and the steps that keep the two in
 * agreement. The files that nobody changes stay in [zip] as they came.
 */
internal class EpubBook(val zip: ZipPackage, val opfPath: String, val opf: XmlDocument) {

    val metadata = PackageMetadata(opf)
    val epub3: Boolean get() = metadata.epub3

    private fun section(name: String): XmlElement = opf.root.child(name)
        ?: XmlElement(if (opf.root.prefix.isEmpty()) name else "${opf.root.prefix}:$name").also { opf.root.append(it, ownLine = true) }

    val manifest: XmlElement = section("manifest")
    val spine: XmlElement = section("spine")

    private var opfText = opf.toString()

    /** Counts the changes of files. The package document has its own text to compare. */
    private var revision = 0
    private var savedRevision = 0

    /** Whether [zip] differs from the file that the book was read from, and the revision that [writeInPlace] put into that file. */
    private var isOffFile = false
    private var revisionInFile = -1

    /** The time of the last change that [write] stamped, and the time that the caller asked for. */
    private var stamp: Long? = null
    var modified: Long? = null

    /** The files that the caller gave, whose links [ContentCheck] follows before a save. */
    val touched = LinkedHashSet<String>()

    /** The files that an edit took something out of, whose manifest properties can be out of date. */
    val stale = LinkedHashSet<String>()

    /** Whether chapters came, went or moved since the last save. */
    var spineChanged = false

    fun changed() { revision++ }

    /* ── the other packages ──────────────────────────────────────────── */

    /**
     * The package documents besides [opfPath] that the container names: other renditions of the book
     * (EPUB 3.3, 4.2.6.3.1), which may share its files. An edit changes this rendition only, and
     * must leave them whole.
     */
    private val others: Map<String, XmlDocument> by lazy {
        val container = zip.read(PackageSkeleton.CONTAINER)?.let { runCatching { XmlDocument.parse(it) }.getOrNull() }
        container?.elements().orEmpty().filter { it.localName == "rootfile" }.mapNotNull { root ->
            val path = root["full-path"]?.let { raw -> stored(EpubDocument.resolvePath("", raw)).takeIf { it in zip } ?: raw } ?: return@mapNotNull null
            if (path == opfPath) return@mapNotNull null
            zip.read(path)?.let { runCatching { XmlDocument.parse(it) }.getOrNull() }?.let { path to it }
        }.toMap()
    }

    private fun itemsOf(path: String, other: XmlDocument): List<BookItem> = other.root.child("manifest")?.childrenNamed("item").orEmpty()
        .mapNotNull { e -> e["href"]?.let { href -> resolve(path, href) }?.let { BookItem(e, it) } }

    /** Whether another package of the container lists the file at [path]. */
    fun isShared(path: String): Boolean = others.any { (home, other) -> itemsOf(home, other).any { it.path == path } }

    /* ── the manifest ────────────────────────────────────────────────── */

    private var itemList: List<BookItem>? = null
    private var itemPaths: Map<String, BookItem> = emptyMap()
    private var itemIds: Map<String, BookItem> = emptyMap()

    /** The items, in the order of the manifest. An item without an id or an href is none. */
    fun items(): List<BookItem> = itemList ?: manifest.childrenNamed("item")
        .filter { it["href"] != null && it["id"] != null }
        .map { BookItem(it, resolve(opfPath, it["href"]!!) ?: it["href"]!!.trim()) }
        .also { list ->
            itemList = list
            itemPaths = list.asReversed().associateBy { it.path }
            itemIds = list.asReversed().associateBy { it.id }
        }

    fun manifestChanged() { itemList = null }

    fun itemAt(path: String): BookItem? { items(); return itemPaths[path] }
    fun itemWithId(id: String): BookItem? { items(); return itemIds[id] }

    private val takenIds: HashSet<String> by lazy { opf.elements().mapNotNull { it["id"]?.trim() }.toHashSet() }

    fun freshId(wanted: String): String {
        var base = wanted.map { if (it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' || it == '.') it else '-' }.joinToString("").trimStart('-', '.')
        if (base.isEmpty() || !(base[0].isLetter() || base[0] == '_')) base = "x$base"
        var id = base
        var n = 2
        while (!takenIds.add(id)) id = "$base-${n++}"
        return id
    }

    fun freshPath(wanted: String): String {
        val dot = wanted.lastIndexOf('.').takeIf { it > wanted.lastIndexOf('/') } ?: wanted.length
        val taken = foldedNames()
        var path = wanted
        var n = 2
        while (EpubPaths.fold(path) in taken) path = wanted.substring(0, dot) + "-${n++}" + wanted.substring(dot)
        return path
    }

    private var folded: HashSet<String>? = null
    private fun namesChanged() { folded = null; anyCase = null }

    private fun foldedNames(): Set<String> = folded ?: zip.names.map(EpubPaths::fold).toHashSet().also { folded = it }

    /** The one name for each name in lower case, or null for several. */
    private var anyCase: Map<String, String?>? = null

    /** [path] as the archive writes it: a name that no file has means the one file whose name differs only in case, as [ZipReader] reads it. */
    private fun stored(path: String): String {
        if (path in zip) return path
        val names = anyCase ?: HashMap<String, String?>().also { map ->
            for (name in zip.names) name.lowercase().let { map[it] = if (it in map) null else name }
            anyCase = map
        }
        return names[path.lowercase()]?.takeIf { it in zip } ?: path
    }

    /** The zip path of the file that [href] in the file at [from] shows, or null for one outside the container. */
    fun resolve(from: String, href: String): String? = EpubPaths.resolve(from, href)?.let(::stored)

    /** Adds the file at [path] to the manifest, after [after] or at the end. The bytes are in [zip] already. */
    fun addItem(path: String, mediaType: String, properties: String? = null, after: BookItem? = null, id: String? = null): BookItem {
        folded?.add(EpubPaths.fold(path))
        anyCase = null
        val prefix = manifest.prefix
        val e = XmlElement(
            if (prefix.isEmpty()) "item" else "$prefix:item", "id" to (id ?: freshId(EpubPaths.nameOf(path))),
            "href" to EpubPaths.relative(opfPath, path), "media-type" to mediaType, "properties" to properties,
        )
        if (after != null) manifest.insertAfter(e, after.element, ownLine = true) else manifest.append(e, ownLine = true)
        manifestChanged()
        changed()
        return itemAt(path)!!
    }

    /** Lists the file at [url], which stays outside the book (EPUB 3.3, 3.6). */
    fun addRemote(url: String, mediaType: String) {
        manifest.append(XmlElement(if (manifest.prefix.isEmpty()) "item" else "${manifest.prefix}:item", "id" to freshId("remote"), "href" to url, "media-type" to mediaType), ownLine = true)
        manifestChanged()
        changed()
    }

    /** Refuses a new file name that the book cannot hold. */
    fun requireFree(path: String) {
        EpubPaths.requireName(path)
        require(EpubPaths.fold(path) !in foldedNames()) { "The book has a file called $path already, or one whose name differs only in case" }
    }

    /**
     * Takes the file at [path] out of the archive and the manifest. What names it is the caller's to
     * change. A file that another package of the container lists only leaves this manifest.
     */
    fun dropFile(path: String) {
        val item = itemAt(path)
        if (item != null) {
            metadata.forget(item.id)
            for (e in manifest.elements + opf.root.child("bindings")?.elements.orEmpty()) {
                if (e["fallback"]?.trim() == item.id) e["fallback"] = null
                if (e["media-overlay"]?.trim() == item.id) e["media-overlay"] = null
                if (e["handler"]?.trim() == item.id) e.remove(ownLine = true)
            }
            opf.root.child("bindings")?.takeIf { it.elements.isEmpty() }?.remove(ownLine = true)
            if (metadata.bookMeta("cover") == item.id) metadata.setCoverId(null)
            if (spine["toc"]?.trim() == item.id) spine["toc"] = null
            item.element.remove(ownLine = true)
            manifestChanged()
        }
        if (!isShared(path)) {
            encryptedData(path)?.let { it.remove(ownLine = true); storeEncryption() }
            zip.remove(path)
            dropEmptyFolder(path)
        }
        namesChanged()
        docs.remove(path)
        touched.remove(path)
        stale.remove(path)
        changed()
    }

    /** Gives the file at [from] the name [to], and every link to it and in it what they need for that. */
    fun rename(from: String, to: String) {
        if (from == to) return
        requireUnlocked(from)
        rewriteLinks(EpubPaths.nameOf(from)) { home, url -> if (url.startsWith("#") || resolve(home, url) != from) null else EpubPaths.relative(if (home == from) to else home, to) + suffixOf(url) }
        if (EpubPaths.dirOf(from) != EpubPaths.dirOf(to)) itemAt(to)?.let { item ->
            rewriteFile(item, readAs = from) { _, url ->
                if (url.startsWith("#")) return@rewriteFile null
                val target = resolve(from, url) ?: return@rewriteFile null
                if (target == from || target == to) null else EpubPaths.relative(to, target) + suffixOf(url)
            }
        }
        zip.rename(from, to)
        dropEmptyFolder(from)
        namesChanged()
        docs.remove(from)?.let { docs[to] = it }
        if (touched.remove(from)) touched += to
        if (stale.remove(from)) stale += to
        changed()
    }

    /** Takes out the entries of the folders that hold nothing since the file at [path] left. */
    private fun dropEmptyFolder(path: String) {
        var folder = EpubPaths.dirOf(path)
        while (folder.isNotEmpty()) {
            val entry = "$folder/"
            if (entry in zip && zip.names.none { it.length > entry.length && it.startsWith(entry) }) zip.remove(entry)
            folder = EpubPaths.dirOf(folder)
        }
    }

    /** The query and the fragment of [url]. */
    private fun suffixOf(url: String): String = url.trim().let { it.substring(it.indexOfFirst { c -> c == '?' || c == '#' }.let { i -> if (i < 0) it.length else i }) }

    /* ── the bytes ───────────────────────────────────────────────────── */

    private var encryption: XmlDocument? = null
    private var encryptionRead = false

    private fun encryptionDoc(): XmlDocument? {
        if (!encryptionRead) {
            encryptionRead = true
            encryption = zip.read(ENCRYPTION)?.let { runCatching { XmlDocument.parse(it) }.getOrNull() }
        }
        return encryption
    }

    /** The files that `META-INF/encryption.xml` lists, with their algorithms and their elements. */
    private fun encrypted(): Map<String, Pair<String, XmlElement>> {
        val doc = encryptionDoc() ?: return emptyMap()
        return doc.root.childrenNamed("EncryptedData").mapNotNull { data ->
            val algorithm = data.child("EncryptionMethod")?.get("Algorithm") ?: return@mapNotNull null
            val uri = data.descendants().firstOrNull { it.localName == "CipherReference" }?.get("URI") ?: return@mapNotNull null
            stored(EpubDocument.resolvePath("", uri)) to (algorithm to data)
        }.toMap()
    }

    private fun encryptedData(path: String): XmlElement? = encrypted()[path]?.second

    /** The font obfuscation of the file at [path], or null for a plain one. */
    fun obfuscation(path: String): String? = encrypted()[path]?.first?.takeIf { it in Deobfuscate.ALGORITHMS }

    fun isLocked(path: String): Boolean = encrypted()[path]?.first?.let { it !in Deobfuscate.ALGORITHMS } == true

    fun requireUnlocked(path: String) {
        require(!isLocked(path)) { "$path is encrypted. KitePDF does not remove protection, so it cannot change that file" }
    }

    private fun storeEncryption() {
        val doc = encryption
        if (doc == null || doc.root.childrenNamed("EncryptedData").isEmpty() && doc.root.child("EncryptedKey") == null) {
            zip.remove(ENCRYPTION)
            encryption = null
        } else zip.put(ENCRYPTION, doc.toByteArray())
        namesChanged()
        changed()
    }

    /** The bytes of the file at [path], with a font as it was before its obfuscation, or null. */
    fun read(path: String): ByteArray? {
        val bytes = zip.read(path) ?: return null
        val algorithm = obfuscation(path) ?: return bytes
        return Deobfuscate.deobfuscate(bytes, algorithm, metadata.uniqueId.orEmpty(), metadata.allIdentifiers) ?: bytes
    }

    /** Gives the file at [path] new [bytes], obfuscated where they were. Nothing happens when they are the same. */
    fun write(path: String, bytes: ByteArray) {
        val algorithm = obfuscation(path)
        val stored = if (algorithm == null) bytes else obfuscated(bytes, algorithm, encryptedData(path)!!)
        if (zip.read(path)?.contentEquals(stored) == true) return
        zip.put(path, stored)
        folded?.add(EpubPaths.fold(path))
        anyCase = null
        docs.remove(path)
        changed()
    }

    /**
     * The [plain] font under the key of this book. [data] is its entry of the encryption. Adobe's method takes its
     * key from a UUID, so in a book that has none the font goes over to the method of the standard.
     */
    private fun obfuscated(plain: ByteArray, algorithm: String, data: XmlElement): ByteArray {
        Deobfuscate.deobfuscate(plain, algorithm, metadata.uniqueId.orEmpty(), metadata.allIdentifiers)?.let { return it }
        data.child("EncryptionMethod")!!["Algorithm"] = Deobfuscate.IDPF_ALGORITHM
        storeEncryption()
        return Deobfuscate.idpf(plain, metadata.uniqueId.orEmpty())
    }

    /** Marks the font at [path], whose bytes are plain, as obfuscated in the way of the IDPF, and obfuscates it (EPUB 3.3, 4.4). */
    fun obfuscate(path: String) {
        val plain = zip.read(path) ?: return
        val doc = encryptionDoc() ?: XmlDocument.parse(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<encryption xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" xmlns:enc=\"http://www.w3.org/2001/04/xmlenc#\">\n</encryption>\n",
        ).also { encryption = it }
        if (doc.root.namespaceOf("enc") != XMLENC) doc.root["xmlns:enc"] = XMLENC
        val data = XmlElement("enc:EncryptedData")
        data.append(XmlElement("enc:EncryptionMethod", "Algorithm" to Deobfuscate.IDPF_ALGORITHM))
        data.append(XmlElement("enc:CipherData").also { it.append(XmlElement("enc:CipherReference", "URI" to EpubPaths.encode(path))) })
        doc.root.append(data, ownLine = true)
        zip.put(path, Deobfuscate.idpf(plain, metadata.uniqueId.orEmpty()))
        storeEncryption()
    }

    /** Does [change], which can give the book other identifiers, and gives every obfuscated font the key of the new one. */
    fun keepingFonts(change: () -> Unit) {
        val old = metadata.uniqueId.orEmpty()
        val all = metadata.allIdentifiers
        change()
        if (metadata.uniqueId.orEmpty() == old && metadata.allIdentifiers == all) return
        for ((path, entry) in encrypted()) {
            val (algorithm, data) = entry
            if (algorithm !in Deobfuscate.ALGORITHMS) continue
            val stored = zip.read(path) ?: continue
            // A font that had no key does not show, and stays as it is.
            val now = obfuscated(Deobfuscate.deobfuscate(stored, algorithm, old, all) ?: continue, algorithm, data)
            if (now.contentEquals(stored)) continue
            zip.put(path, now)
            changed()
        }
    }

    /** The parsed files of the navigation, which many steps of an edit change. */
    private val docs = HashMap<String, XmlDocument>()

    fun document(path: String): XmlDocument? = docs[path] ?: zip.read(path)?.let { bytes ->
        runCatching { XmlDocument.parse(bytes) }.getOrNull()?.also { docs[path] = it }
    }

    /** Puts the changes of [document] at [path] into the archive. */
    fun store(path: String) {
        val doc = docs[path] ?: return
        val bytes = doc.toByteArray()
        if (zip.read(path)?.contentEquals(bytes) == true) return
        zip.put(path, bytes)
        changed()
    }

    fun text(path: String): String? = zip.read(path)?.let { TextEncoding.decode(it) }

    /**
     * The text of the content document at [path], for a step that writes all of it again, or null
     * when it cannot be read.
     *
     * @throws IllegalArgumentException when it is in an encoding that KitePDF cannot read, since the
     *   text would be lost.
     */
    fun textForEdit(path: String): String? = zip.read(path)?.let { bytes ->
        requireNotNull(TextEncoding.decodeForEdit(bytes)) { "$path is in the encoding ${TextEncoding.encodingOf(bytes)}, which KitePDF cannot read, so its text would be lost. Convert the file to UTF-8 first" }
    }

    /* ── the spine ───────────────────────────────────────────────────── */

    private fun chain(item: BookItem): List<BookItem> {
        val out = ArrayList<BookItem>()
        var next: BookItem? = item
        while (next != null && next !in out && out.size <= MAX_FALLBACK_HOPS) { out += next; next = next.element["fallback"]?.trim()?.let(::itemWithId) }
        return out
    }

    /** The chapters, counted as [EpubDocument.chapterCount] counts them: a spine entry whose document is missing is none. */
    fun chapters(): List<BookChapter> = spine.childrenNamed("itemref").mapNotNull { ref ->
        val chain = chain(ref["idref"]?.trim()?.let(::itemWithId) ?: return@mapNotNull null)
        val shown = chain.first().takeIf { it.mediaType in ImagePage.TYPES }
            ?: chain.firstOrNull { it.mediaType in CONTENT_TYPES }
            ?: chain.firstOrNull { ParsedEpub.looksLikeMarkup(zip.readPrefix(it.path, 512)) }
        shown?.takeIf { it.path in zip }?.let { BookChapter(ref, chain.first(), it) }
    }

    /** The items that stand in for [item], in order, without itself. */
    fun fallbacksOf(item: BookItem): List<BookItem> = chain(item).drop(1)

    /** The rendition that the package gives the whole book. */
    fun rendition(): EpubRendition =
        EpubRendition.ofBook(listOf("layout", "orientation", "spread", "flow").mapNotNull { name -> metadata.bookMeta("rendition:$name")?.let { name to it } }.toMap())

    fun renditionOf(chapter: BookChapter): EpubRendition = EpubRendition.ofChapter(rendition(), chapter.itemref["properties"])

    /* ── links ───────────────────────────────────────────────────────── */

    fun isMarkup(item: BookItem): Boolean = item.mediaType in MARKUP

    /** Whether one of [names], or any file when it is null, can stand in [bytes]. */
    fun mayNameAny(bytes: ByteArray, names: Collection<String>?): Boolean = names == null || names.any { mayName(bytes, it) }

    private fun small(b: Byte): Int = if (b in 'A'.code..'Z'.code) b + 32 else b.toInt()

    /** Whether a file whose text is [bytes] can name [name], in any case. A quick look that spares the parse of most files. */
    private fun mayName(bytes: ByteArray, name: String): Boolean {
        val run = PLAIN.findAll(name).maxByOrNull { it.value.length }?.value ?: return true
        if (run.length < 2 || bytes.size >= 2 && (bytes[0].toInt() == 0 || bytes[1].toInt() == 0 || bytes[0].toInt() == -1)) return true
        val find = run.encodeToByteArray()
        outer@ for (i in 0..bytes.size - find.size) {
            for (k in find.indices) if (small(bytes[i + k]) != small(find[k])) continue@outer
            return true
        }
        return false
    }

    /**
     * Gives every URL in the files of the book, those of the package document and the navigation
     * too, the value that [map] has for it, from the file that holds it. Null leaves a URL as it
     * is. With [name], only files that hold that file name are read.
     */
    fun rewriteLinks(name: String? = null, map: (from: String, url: String) -> String?) {
        for (item in items().distinctBy { it.path }) if (item.path in zip && !isLocked(item.path)) rewriteFile(item, name, map = map)
        for ((home, other) in others) {
            for (item in itemsOf(home, other).distinctBy { it.path }) if (itemAt(item.path) == null && item.path in zip && !isLocked(item.path)) rewriteFile(item, name, map = map)
            if (MarkupLinks.rewrite(other) { map(home, it.url) }) { zip.put(home, other.toByteArray()); changed() }
        }
        MarkupLinks.rewrite(opf) { map(opfPath, it.url) }
        manifestChanged()
        encryptionDoc()?.let { doc -> if (MarkupLinks.rewrite(doc) { map("", it.url) }) storeEncryption() }
    }

    /** The files that a URL in the markup and the style sheets names, for each use that [counts] accepts. */
    fun links(names: Collection<String>?, counts: (from: String, use: LinkUse) -> Boolean): Set<String> {
        val out = LinkedHashSet<String>()
        for (item in items().distinctBy { it.path }) {
            val css = item.mediaType == "text/css"
            if (item.path !in zip || isLocked(item.path) || !css && !isMarkup(item)) continue
            val bytes = zip.read(item.path) ?: continue
            if (!mayNameAny(bytes, names)) continue
            fun visit(use: LinkUse) { if (counts(item.path, use)) resolve(item.path, use.url)?.let(out::add) }
            if (css) SheetText(bytes).let { sheet -> for (u in CssEdit.urls(sheet.text)) visit(LinkUse(null, null, sheet.urlOf(u.url), u.isImport)) }
            else runCatching { XmlDocument.parse(bytes) }.getOrNull()?.let { MarkupLinks.all(it, ::visit) }
        }
        return out
    }

    fun rewriteFile(item: BookItem, name: String? = null, readAs: String? = null, map: (from: String, url: String) -> String?) {
        val path = readAs ?: item.path
        if (item.mediaType == "text/css") {
            val bytes = zip.read(path) ?: return
            if (name != null && !mayName(bytes, name)) return
            val sheet = SheetText(bytes)
            val now = CssEdit.rewrite(sheet.text) { map(path, sheet.urlOf(it.url)) }
            if (now != sheet.text) write(path, sheet.write(now))
        } else if (isMarkup(item)) {
            val known = docs[path]
            val bytes = if (known == null) zip.read(path) ?: return else ByteArray(0)
            if (known == null && name != null && !mayName(bytes, name)) return
            val doc = known ?: runCatching { XmlDocument.parse(bytes) }.getOrNull() ?: return
            if (MarkupLinks.rewrite(doc) { map(path, it.url) }) { if (known != null) store(path) else write(path, doc.toByteArray()) }
        }
    }

    /** Gives the font at [path], which is a WOFF2 file now, that format in every style that names it. */
    fun nameWoff2(path: String) {
        val name = listOf(EpubPaths.nameOf(path))
        for (item in items().distinctBy { it.path }) {
            val css = item.mediaType == "text/css"
            if (item.path !in zip || isLocked(item.path) || !css && !isMarkup(item)) continue
            val bytes = zip.read(item.path) ?: continue
            if (!mayNameAny(bytes, name)) continue
            if (css) {
                val sheet = SheetText(bytes)
                val now = CssEdit.asWoff2(sheet.text) { resolve(item.path, sheet.urlOf(it.url)) == path }
                if (now != sheet.text) write(item.path, sheet.write(now))
            } else edit(item.path) { doc ->
                var changed = false
                for (style in doc.elements().filter { it.localName == "style" }.toList()) {
                    val text = style.text
                    val now = CssEdit.asWoff2(text) { resolve(item.path, it.url) == path }
                    if (now != text) { style.text = now; changed = true }
                }
                changed
            }
        }
    }

    /** Changes the content document at [path] as a tree with [change], which answers whether it did. */
    fun edit(path: String, change: (XmlDocument) -> Boolean) {
        val known = docs[path]
        val doc = known ?: zip.read(path)?.let { runCatching { XmlDocument.parse(it) }.getOrNull() } ?: return
        if (change(doc)) { if (known != null) store(path) else write(path, doc.toByteArray()) }
    }

    /* ── media overlays ──────────────────────────────────────────────── */

    /** Sums the durations of the overlays again (Media Overlays 3.3, 3.3.1), when the book gives any. */
    fun sumDurations() {
        if (!epub3) return
        val parts = items().filter { it.mediaType == SMIL }.mapNotNull { metadata.refined(it.id, "media:duration") }.mapNotNull { SmilClock.seconds(it) }
        if (parts.isEmpty()) { if (metadata.bookMeta("media:duration") != null) metadata.setBookMeta("media:duration", null); return }
        metadata.setBookMeta("media:duration", parts.sum().toPlainDecimal(3) + "s")
    }

    /* ── saving ──────────────────────────────────────────────────────── */

    private val isChanged: Boolean get() = revision != savedRevision || opf.toString() != opfText

    /** Writes the book to [sink]. One that nobody changed goes out with the entries that it came with. */
    fun write(sink: KiteByteSink) {
        finish()
        zip.write(sink, stamp)
    }

    /** Writes what changed into the file that the book was read from. */
    fun writeInPlace(target: KiteByteTarget) {
        // A change that went out through [write], or whose write here failed, is still not in the file.
        if (!isChanged && (!isOffFile || revision == revisionInFile)) return
        finish()
        zip.writeInPlace(target, stamp)
        revisionInFile = revision
    }

    private fun finish() {
        if (isChanged) {
            val time = modified ?: CivilTime.now().let { PackageMetadata.epochSecondsOf(it.toString()) }
            stamp = time
            if (time != null) metadata.setModified(time)
            // The signatures were made over the files as they were (OCF 4.2.6.3.5).
            zip.remove("META-INF/signatures.xml")
            zip.put(opfPath, opf.toByteArray())
            zip.put("mimetype", PackageSkeleton.MIMETYPE.encodeToByteArray(), compress = false, index = 0)
            opfText = opf.toString()
            savedRevision = revision
            isOffFile = true
            revisionInFile = -1
        }
    }

    companion object {
        const val ENCRYPTION = "META-INF/encryption.xml"
        const val SMIL = "application/smil+xml"
        const val NCX = "application/x-dtbncx+xml"
        private const val XMLENC = "http://www.w3.org/2001/04/xmlenc#"
        private val PLAIN = Regex("[A-Za-z0-9]+")
        private val MARKUP = setOf(KiteMediaType.XHTML, "text/html", KiteMediaType.SVG, SMIL, NCX)

        /** The book in [base], as it stands. */
        fun open(base: ZipReader): EpubBook {
            val path = ParsedEpub.containerOpfPath(base) ?: throw EpubFormatException("not an EPUB: META-INF/container.xml names no package")
            val bytes = base.read(path) ?: throw EpubFormatException("OPF not found at $path")
            return EpubBook(ZipPackage(base), path, XmlDocument.parse(bytes))
        }

        /** A new EPUB 3 book without files, whose package document is at [opfPath]. */
        fun empty(opfPath: String): EpubBook {
            val zip = ZipPackage()
            zip.put("mimetype", PackageSkeleton.MIMETYPE.encodeToByteArray(), compress = false)
            zip.put(PackageSkeleton.CONTAINER, PackageSkeleton.container(opfPath).encodeToByteArray())
            val opf = PackageSkeleton.opf()
            zip.put(opfPath, opf.toByteArray())
            return EpubBook(zip, opfPath, opf).also { it.changed() }
        }
    }
}
