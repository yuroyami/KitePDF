package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PdfPermissions.Companion.toP
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfString

/**
 * Creates a brand-new PDF from scratch, the full (non-incremental) write path.
 *
 * ```
 * val bytes = PdfBuilder()
 *     .setInfo(title = "Demo", author = "KitePDF")
 *     .page { text(StandardFont.Helvetica, 24.0, 72.0, 700.0, "Hello, world!") }
 *     .build()
 * ```
 *
 * Builds the object graph (catalog → page tree → pages, each with an inlined
 * `/Resources` and a content stream), then serializes a complete file: header,
 * objects, a classic xref table, and a trailer. Page content is drawn with
 * [ContentStreamBuilder]; text uses a standard 14 font, or an [EmbeddedFont] that the
 * builder embeds, subset or whole.
 *
 * Content streams are FlateDecode-compressed by default (see [build]).
 */
public class PdfBuilder {

    private class PageSpec(val width: Double, val height: Double, val content: ByteArray, val resourceNames: Set<String>, val source: ContentStreamBuilder, val annotations: List<Pair<PdfNewAnnotation, PdfAnnotationInfo>>)

    private val pages = ArrayList<PageSpec>()
    private val fontResourceNames = LinkedHashMap<StandardFont, String>()
    private val embeddedFontNames = LinkedHashMap<EmbeddedFont, String>()
    private val embeddedUsage = LinkedHashMap<EmbeddedFont, EmbeddedFontUsage>()
    private val imageResourceNames = LinkedHashMap<PdfImage, String>()
    private val alphaResourceNames = LinkedHashMap<Pair<Double, Double>, String>()
    private val infoEntries = LinkedHashMap<String, PdfObject>()

    private class EncryptSpec(
        val userPassword: ByteArray,
        val ownerPassword: ByteArray,
        val permissions: Int,
        val encryptMetadata: Boolean,
        val random: kotlin.random.Random,
    )

    private var encryptSpec: EncryptSpec? = null

    private var languageTag: String? = null

    /** The language of the document as a tag such as `en-GB` (`/Lang`, ISO 32000-1, 14.9.2), which a reader that speaks goes by. */
    public fun language(tag: String): PdfBuilder {
        require(tag.split('-').all { part -> part.length in 1..8 && part.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }) {
            "a language tag is like \"en\" or \"pt-BR\", got \"$tag\""
        }
        return apply { languageTag = tag }
    }

    /**
     * Encrypt the document with the V5/AES-256 (R6, PDF 2.0) Standard Security
     * Handler. Every string and stream is encrypted; the file opens with either
     * password. [permissions] maps to the advisory `/P` flags. [random] feeds
     * the file key, salts and per-object IVs and must be backed by the caller's
     * platform CSPRNG. It is deliberately required: Kotlin's `Random.Default`
     * makes no cryptographic guarantee. A seeded random is appropriate only for
     * reproducible test fixtures. Only AES-256 is offered on the create path:
     * there is no reason to mint new documents with weaker legacy schemes.
     */
    public fun encrypt(
        userPassword: String,
        ownerPassword: String = userPassword,
        permissions: io.github.yuroyami.kitepdf.PdfPermissions = io.github.yuroyami.kitepdf.PdfPermissions.allowAll,
        encryptMetadata: Boolean = true,
        random: kotlin.random.Random,
    ): PdfBuilder {
        encryptSpec = EncryptSpec(
            userPassword.encodeToByteArray(),
            ownerPassword.encodeToByteArray(),
            permissionsToP(permissions),
            encryptMetadata,
            random,
        )
        return this
    }

    /**
     * `/P` from the typed permissions: bits 1-2 clear, bits 7-8 and 13-32 set
     * (reserved, "shall be 1"), permission bits from the flags (Table 22).
     */
    private fun permissionsToP(p: io.github.yuroyami.kitepdf.PdfPermissions): Int = p.toP()

    /** Map a font to its `/Resources` name, assigning F1, F2, … on first use. */
    private fun resolveFont(font: StandardFont): String =
        fontResourceNames.getOrPut(font) { "F${fontResourceNames.size + 1}" }

    /**
     * Map an embedded font to its `/Resources` name (CF1, CF2, …) and a usage
     * sink, registering both on first use. CF-prefixed so it can't collide with
     * the standard-14 F-names.
     */
    private fun resolveEmbedded(font: EmbeddedFont): EmbeddedBinding {
        val name = embeddedFontNames.getOrPut(font) { "CF${embeddedFontNames.size + 1}" }
        val usage = embeddedUsage.getOrPut(font) { EmbeddedFontUsage() }
        return EmbeddedBinding(name, font, usage)
    }

    /** Map a fill and stroke opacity to its `/ExtGState` name, assigning GS1, GS2, … on first use. */
    private fun resolveAlpha(fill: Double, stroke: Double): String =
        alphaResourceNames.getOrPut(fill to stroke) { "GS${alphaResourceNames.size + 1}" }

    /** Map an image to its `/Resources` name, assigning Im1, Im2, … on first use. */
    private fun resolveImage(image: PdfImage): String =
        imageResourceNames.getOrPut(image) { "Im${imageResourceNames.size + 1}" }

    /**
     * Append a page sized [width]×[height] points (default US Letter), drawn by
     * [block]. The block runs immediately, so fonts it uses are registered
     * before [build].
     */
    public fun page(
        width: Double = 612.0,
        height: Double = 792.0,
        block: ContentStreamBuilder.() -> Unit,
    ): PdfBuilder {
        val csb = newPageContent()
        csb.block()
        return addPage(width, height, csb)
    }

    /**
     * A fresh [ContentStreamBuilder] wired to this builder's font/image
     * resources. Pair with [addPage] when page drawing must be driven
     * imperatively, e.g. from a `suspend` layout routine that [page]'s
     * synchronous block can't host. Fonts/images used here are registered when
     * [addPage] commits the builder.
     */
    public fun newPageContent(): ContentStreamBuilder = ContentStreamBuilder(::resolveFont, ::resolveImage, ::resolveEmbedded, ::resolveAlpha)

    /**
     * Commit a page sized [width]×[height] points from [content] (obtained via
     * [newPageContent]). Pages appear in call order. The same content may make several pages, unless it
     * has [ContentStreamBuilder.tagged] parts: an element of the structure stands on one page (ISO
     * 32000-1, 14.7.4), so draw those anew for each page.
     */
    public fun addPage(width: Double = 612.0, height: Double = 792.0, content: ContentStreamBuilder): PdfBuilder {
        require(!content.committed || content.structure.isEmpty() && content.sequences == 0) { "Tagged content makes one page, so draw it anew for the next one" }
        content.committed = true
        pages.add(PageSpec(width, height, content.toByteArray(), content.resourceNames.toSet(), content, content.annotations.toList()))
        return this
    }

    /** Set document metadata (`/Info`). Only non-null fields are written. */
    public fun setInfo(
        title: String? = null,
        author: String? = null,
        subject: String? = null,
        keywords: String? = null,
        creator: String? = null,
        producer: String? = null,
    ): PdfBuilder {
        fun put(key: String, value: String?) {
            if (value != null) infoEntries[key] = PdfString(PdfText.encodeTextString(value))
        }
        put("Title", title)
        put("Author", author)
        put("Subject", subject)
        put("Keywords", keywords)
        put("Creator", creator)
        put("Producer", producer)
        return this
    }

    /** Document parts the editor writes once the pages are built (#921). */
    private val parts = ArrayList<PdfEditor.() -> Unit>()

    /** Embeds an attachment, as [PdfEditor.setAttachment] does. */
    public fun attach(
        name: String,
        bytes: ByteArray,
        mimeType: String? = null,
        description: String? = null,
        relationship: String? = null,
    ): PdfBuilder = apply { parts += { setAttachment(name, bytes, mimeType, description, relationship = relationship) } }

    /** Gives the document an outline, as [PdfEditor.setOutline] does; page indexes count the pages built. */
    public fun outline(items: List<PdfOutlineItem>): PdfBuilder = apply { parts += { setOutline(items) } }

    /** Labels the pages, as [PdfEditor.setPageLabels] does. */
    public fun pageLabels(labels: List<PdfPageLabel>): PdfBuilder = apply { parts += { setPageLabels(labels) } }

    /** Sets the XMP metadata packet, as [PdfEditor.setXmpMetadata] does. */
    public fun xmpMetadata(xml: String): PdfBuilder = apply { parts += { setXmpMetadata(xml) } }

    /**
     * Serialize the document. When [compress] is true (default), each page's
     * content stream is FlateDecode-compressed.
     */
    public fun build(compress: Boolean = true): ByteArray {
        val built = buildPages(compress)
        val structure = StructureWriter(pages.map { it.source })
        if (parts.isEmpty() && pages.all { it.annotations.isEmpty() } && structure.isEmpty) return built
        // The parts go in through the editor, which writes them as it writes them into any document.
        val spec = encryptSpec
        val doc = io.github.yuroyami.kitepdf.PdfDocument.open(built, password = spec?.userPassword ?: ByteArray(0))
        val editor = doc.edit(spec?.random)
        val annotations = pages.mapIndexed { i, page -> page.annotations.map { (annotation, info) -> editor.addAnnotation(doc.pages[i], annotation, info) } }
        structure.write(editor, doc.pages.map { it.reference!! }, annotations, showTitle = "Title" in infoEntries)
        for (part in parts) editor.part()
        return editor.saveRewritten()
    }

    private fun buildPages(compress: Boolean): ByteArray {
        require(pages.isNotEmpty()) { "A PDF must have at least one page." }

        val objects = ArrayList<Pair<Long, PdfObject>>()
        var next = 1L
        fun alloc(): Long = next++

        val catalogNum = alloc()
        val pagesNum = alloc()

        // One font object per used standard font.
        val fontNum = LinkedHashMap<StandardFont, Long>()
        for (font in fontResourceNames.keys) {
            val n = alloc()
            fontNum[font] = n
            objects.add(
                n to PdfDictionary(
                    linkedMapOf(
                        "Type" to PdfName("Font"),
                        "Subtype" to PdfName("Type1"),
                        "BaseFont" to PdfName(font.baseFont),
                    ).withTextEncoding(font),
                ),
            )
        }

        // One Type0 font subtree per used embedded font; the returned number is
        // the top-level Type0 dict that the resources dict references.
        val embeddedTypeNum = LinkedHashMap<EmbeddedFont, Long>()
        for (font in embeddedFontNames.keys) {
            embeddedTypeNum[font] = FontEmbedder.embed(
                font,
                embeddedUsage.getValue(font),
                ::alloc,
            ) { n, obj -> objects.add(n to obj) }
        }

        // One image XObject per used image (plus a /SMask sub-image when the
        // image carries an alpha channel). Allocated before the resources dict
        // so it can reference them.
        val imageNum = LinkedHashMap<PdfImage, Long>()
        val profileNum = ArrayList<Pair<PdfImageColorSpace.IccBased, Long>>()
        for (image in imageResourceNames.keys) {
            var smaskRef: PdfReference? = null
            if (image.alpha != null) {
                val smaskN = alloc()
                objects.add(
                    smaskN to PdfStreams.flate(
                        image.alpha,
                        linkedMapOf(
                            "Type" to PdfName("XObject"),
                            "Subtype" to PdfName("Image"),
                            "Width" to PdfInt(image.storedWidth.toLong()),
                            "Height" to PdfInt(image.storedHeight.toLong()),
                            "ColorSpace" to PdfName("DeviceGray"),
                            "BitsPerComponent" to PdfInt(8L),
                        ),
                    ),
                )
                smaskRef = PdfReference(smaskN, 0)
            }
            val extra = LinkedHashMap<String, PdfObject>()
            extra["Type"] = PdfName("XObject")
            extra["Subtype"] = PdfName("Image")
            extra["Width"] = PdfInt(image.storedWidth.toLong())
            extra["Height"] = PdfInt(image.storedHeight.toLong())
            image.colorSpace?.let { extra["ColorSpace"] = PdfName(it) }
            when (val space = image.space) {
                is PdfImageColorSpace.Indexed -> extra["ColorSpace"] = PdfArray(
                    listOf(PdfName("Indexed"), PdfName(space.base.name), PdfInt(space.entries - 1L), io.github.yuroyami.kitepdf.core.parser.PdfString(space.palette)),
                )
                is PdfImageColorSpace.IccBased -> {
                    // One stream serves every image with the same profile (#1097).
                    val iccN = profileNum.firstOrNull { (known, _) -> known.alternate === space.alternate && known.profile.contentEquals(space.profile) }?.second ?: alloc().also { n ->
                        profileNum += space to n
                        objects.add(n to PdfStreams.flate(space.profile, linkedMapOf("N" to PdfInt(space.components.toLong()), "Alternate" to PdfName(space.alternate.name))))
                    }
                    extra["ColorSpace"] = PdfArray(listOf(PdfName("ICCBased"), PdfReference(iccN, 0)))
                }
                else -> {}
            }
            extra["BitsPerComponent"] = PdfInt(image.bitsPerComponent.toLong())
            image.decode?.let { d ->
                extra["Decode"] = PdfArray(d.map { v -> if (v == kotlin.math.floor(v) && kotlin.math.abs(v) < 1e9) PdfInt(v.toLong()) else io.github.yuroyami.kitepdf.core.parser.PdfReal(v) })
            }
            if (image.interpolate) extra["Interpolate"] = io.github.yuroyami.kitepdf.core.parser.PdfBoolean(true)
            if (smaskRef != null) extra["SMask"] = smaskRef

            val n = alloc()
            val stream = if (image.filter == null) {
                // Raw samples → FlateDecode.
                PdfStreams.flate(image.samples, extra)
            } else {
                // Encoded passthrough (e.g. DCTDecode JPEG): store verbatim.
                extra["Filter"] = PdfName(image.filter)
                PdfStreams.raw(image.samples, extra)
            }
            objects.add(n to stream)
            imageNum[image] = n
        }

        // Every resource by its name, as references to the shared objects above. A page's own
        // dictionary holds the ones its content names (ISO 32000-1, 7.8.3), so the file grows with
        // the pages and not with their square (#1090).
        val fontDict = LinkedHashMap<String, PdfObject>()
        for ((font, resName) in fontResourceNames) {
            fontDict[resName] = PdfReference(fontNum.getValue(font), 0)
        }
        for ((font, resName) in embeddedFontNames) {
            fontDict[resName] = PdfReference(embeddedTypeNum.getValue(font), 0)
        }
        val xobjectDict = LinkedHashMap<String, PdfObject>()
        for ((image, resName) in imageResourceNames) {
            xobjectDict[resName] = PdfReference(imageNum.getValue(image), 0)
        }
        val states = LinkedHashMap<String, PdfObject>()
        for ((alpha, resName) in alphaResourceNames) {
            states[resName] = PdfDictionary(
                linkedMapOf("Type" to PdfName("ExtGState"), "ca" to PdfReal(alpha.first), "CA" to PdfReal(alpha.second)),
            )
        }
        // By the order of first use in the document, whatever order the set of a page has.
        val order = HashMap<String, Int>()
        for (dict in listOf(fontDict, xobjectDict, states)) for (name in dict.keys) order[name] = order.size
        fun resourcesOf(page: PageSpec): PdfDictionary {
            val names = page.resourceNames.filter { it in order }.sortedBy { order.getValue(it) }
            fun used(all: Map<String, PdfObject>): PdfDictionary {
                val entries = LinkedHashMap<String, PdfObject>()
                for (name in names) all[name]?.let { entries[name] = it }
                return PdfDictionary(entries)
            }
            val resources = linkedMapOf<String, PdfObject>("Font" to used(fontDict))
            used(xobjectDict).takeIf { it.map.isNotEmpty() }?.let { resources["XObject"] = it }
            used(states).takeIf { it.map.isNotEmpty() }?.let { resources["ExtGState"] = it }
            return PdfDictionary(resources)
        }

        val pageNums = ArrayList<Long>(pages.size)
        for (page in pages) {
            val stream = if (compress) PdfStreams.flate(page.content) else PdfStreams.raw(page.content)
            val contentNum = alloc()
            objects.add(contentNum to stream)
            val pageNum = alloc()
            pageNums.add(pageNum)
            objects.add(
                pageNum to PdfDictionary(
                    linkedMapOf(
                        "Type" to PdfName("Page"),
                        "Parent" to PdfReference(pagesNum, 0),
                        "MediaBox" to PdfArray(
                            listOf(PdfReal(0.0), PdfReal(0.0), PdfReal(page.width), PdfReal(page.height)),
                        ),
                        "Resources" to resourcesOf(page),
                        "Contents" to PdfReference(contentNum, 0),
                    ),
                ),
            )
        }

        objects.add(
            pagesNum to PdfDictionary(
                linkedMapOf(
                    "Type" to PdfName("Pages"),
                    "Kids" to PdfArray(pageNums.map { PdfReference(it, 0) }),
                    "Count" to PdfInt(pageNums.size.toLong()),
                ),
            ),
        )
        objects.add(
            catalogNum to PdfDictionary(
                linkedMapOf<String, PdfObject>(
                    "Type" to PdfName("Catalog"),
                    "Pages" to PdfReference(pagesNum, 0),
                ).also { catalog -> languageTag?.let { catalog["Lang"] = PdfString(PdfText.encodeTextString(it)) } },
            ),
        )

        var infoNum: Long? = null
        if (infoEntries.isNotEmpty()) {
            infoNum = alloc()
            objects.add(infoNum to PdfDictionary(LinkedHashMap(infoEntries)))
        }

        return serialize(objects, catalogNum, infoNum, maxObjNum = next - 1)
    }

    private fun serialize(
        objects: List<Pair<Long, PdfObject>>,
        catalogNum: Long,
        infoNum: Long?,
        maxObjNum: Long,
    ): ByteArray {
        // Encryption: derive the V5 material, then round-trip it through the
        // read-side handler. Authenticating our own dictionary both validates
        // the creation math and hands back the object-encryption machinery.
        val spec = encryptSpec
        var encryptNum: Long? = null
        var encryptDict: PdfDictionary? = null
        var encryptor: io.github.yuroyami.kitepdf.crypto.Encryptor? = null
        if (spec != null) {
            encryptDict = io.github.yuroyami.kitepdf.crypto.Encryptor.createV5(
                spec.userPassword, spec.ownerPassword, spec.permissions, spec.encryptMetadata, spec.random,
            )
            val handler = io.github.yuroyami.kitepdf.crypto.StandardSecurityHandler(
                encryptDict, fileIdFirst = byteArrayOf(), userPassword = spec.userPassword,
            )
            check(handler.isAuthenticated) { "freshly created /Encrypt material failed to authenticate" }
            encryptor = io.github.yuroyami.kitepdf.crypto.Encryptor(handler, spec.random)
            encryptNum = maxObjNum + 1
        }

        val out = ByteArrayBuilder(1024)
        out.append("%PDF-1.7\n".encodeToByteArray())
        // Binary marker comment: four bytes >= 0x80 so tools treat the file as
        // binary and don't mangle it with text-mode newline translation.
        out.append('%'.code.toByte())
        out.append(byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte()))
        out.append('\n'.code.toByte())

        val xrefEntries = ArrayList<ClassicXrefWriter.Entry>(objects.size)
        for ((num, value) in objects.sortedBy { it.first }) {
            xrefEntries.add(ClassicXrefWriter.Entry(num, out.size(), 0))
            out.append("$num 0 obj\n".encodeToByteArray())
            PdfObjectWriter.writeObject(encryptor?.encryptIndirect(num, 0, value) ?: value, out)
            out.append("\nendobj\n".encodeToByteArray())
        }
        // The /Encrypt dictionary itself is never encrypted.
        if (encryptNum != null && encryptDict != null) {
            xrefEntries.add(ClassicXrefWriter.Entry(encryptNum, out.size(), 0))
            out.append("$encryptNum 0 obj\n".encodeToByteArray())
            PdfObjectWriter.writeObject(encryptDict, out)
            out.append("\nendobj\n".encodeToByteArray())
        }

        val xrefOffset = out.size()
        ClassicXrefWriter.write(out, xrefEntries)

        val trailer = LinkedHashMap<String, PdfObject>()
        trailer["Size"] = PdfInt((encryptNum ?: maxObjNum) + 1)
        trailer["Root"] = PdfReference(catalogNum, 0)
        if (infoNum != null) trailer["Info"] = PdfReference(infoNum, 0)
        if (encryptNum != null) trailer["Encrypt"] = PdfReference(encryptNum, 0)
        // A fingerprint of the body so the file carries a /ID (validators expect
        // one, and encrypted files require it).
        trailer["ID"] = DocumentId.generate(out.toByteArray())
        out.append("trailer\n".encodeToByteArray())
        PdfObjectWriter.writeObject(PdfDictionary(trailer), out)
        out.append("\nstartxref\n$xrefOffset\n%%EOF\n".encodeToByteArray())
        return out.toByteArray()
    }
}
