package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PageLabelRange
import io.github.yuroyami.kitepdf.PageLabelTree
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.core.KiteByteSink
import io.github.yuroyami.kitepdf.core.KiteByteSource
import io.github.yuroyami.kitepdf.core.KiteRawApi
import io.github.yuroyami.kitepdf.PdfFormField
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.KiteSearchHit
import io.github.yuroyami.kitepdf.content.ContentStreamParser
import io.github.yuroyami.kitepdf.content.Operation
import io.github.yuroyami.kitepdf.core.ByteArrayBuilder
import io.github.yuroyami.kitepdf.core.Sha1
import io.github.yuroyami.kitepdf.core.font.PdfFont
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.getBoolean
import io.github.yuroyami.kitepdf.getName
import io.github.yuroyami.kitepdf.parser.XrefEntry
import io.github.yuroyami.kitepdf.parser.XrefParser
import kotlin.math.abs

/**
 * Writer for edits to an existing PDF. Open one with [PdfDocument.edit].
 *
 * ```
 * val editor = doc.edit()
 * editor.setInfo(title = "New Title")
 * editor.stampPage(doc.pages[0]) {
 *     setFillRgb(0.8, 0.1, 0.1)
 *     text(StandardFont.HelveticaBold, 48.0, 120.0, 400.0, "DRAFT")
 * }
 * val bytes = editor.saveIncremental()
 * ```
 *
 * Two save modes:
 *
 *  - [saveIncremental] **appends** changes to the original bytes (ISO 32000-1
 *    §7.5.6). The original content is preserved verbatim, only the new/changed
 *    objects, a fresh xref section and a trailer pointing back via `/Prev` are
 *    written at the end. This is the right mode for ordinary edits and the
 *    foundation for digital signing (which signs the appended byte range).
 *  - [saveRewritten] writes a fresh, garbage-collected file containing only
 *    objects reachable from the catalog, with edits applied and unreachable
 *    objects dropped. Required for **redaction**, since removed content is
 *    truly gone rather than retained in the original byte prefix.
 *
 * **Encrypted** documents (V4 AES-128 and V5 AES-256) are supported when the
 * password authenticated: every staged object is encrypted with the SAME
 * parameters as the base document at [saveIncremental] time and the trailer
 * keeps the original `/Encrypt`. Legacy RC4 documents are refused (read-only).
 * [saveRewritten] keeps the encryption too, every object encrypted again under its
 * new number; its overload with `keepEncryption = false` writes a decrypted copy.
 */
public class PdfEditor internal constructor(
    internal val base: PdfDocument,
    random: kotlin.random.Random?,
) {

    private class Staged(val generation: Int, val value: PdfObject)

    /** objectNumber → staged (new or replacement) object, in insertion order. */
    private val staged = LinkedHashMap<Long, Staged>()

    /** Trailer entries to set/replace in the appended section's trailer. */
    internal val trailerOverrides = LinkedHashMap<String, PdfObject>()

    /**
     * Set once a redaction is staged. Incremental save is then refused: it would
     * append the new content while leaving the original (unredacted) bytes in the
     * file, where they remain recoverable, defeating redaction.
     */
    private var redactionStaged = false

    private var nextObjectNumber: Long

    /** Re-encrypts staged objects for an encrypted base document; null for plain docs. */
    private val encryptor: io.github.yuroyami.kitepdf.crypto.Encryptor?

    init {
        val handler = base.securityHandler
        encryptor = if (handler == null) {
            null
        } else {
            require(handler.isAuthenticated) {
                "Cannot edit an encrypted PDF that did not authenticate; reopen it with the password."
            }
            require(handler.supportsWrite) {
                "Editing RC4-encrypted PDFs is not supported (legacy write support is intentionally absent); " +
                    "AES-128 (V4) and AES-256 (V5) documents can be edited."
            }
            requireNotNull(random) {
                "Editing an encrypted PDF requires a cryptographically secure Random."
            }
            io.github.yuroyami.kitepdf.crypto.Encryptor(handler, random)
        }
        val maxInXref = base.xref.keys.maxOrNull() ?: 0L
        val sizeFloor = (base.trailer.getInt("Size") ?: 0L) - 1
        nextObjectNumber = maxOf(maxInXref, sizeFloor, 0L) + 1
    }

    /** Reserve the next free object number (generation 0). */
    @KiteRawApi
    public fun allocateReference(): PdfReference = PdfReference(nextObjectNumber++, 0)

    /** Stage a brand-new indirect object; returns the reference to it. */
    @KiteRawApi
    public fun addObject(value: PdfObject): PdfReference {
        val ref = allocateReference()
        staged[ref.objectNumber] = Staged(ref.generation, value)
        return ref
    }

    /** Stage a replacement for an existing object (keeps [ref]'s generation). */
    @KiteRawApi
    public fun updateObject(ref: PdfReference, value: PdfObject) {
        staged[ref.objectNumber] = Staged(ref.generation, value)
    }

    /**
     * Stage a new `/FlateDecode`-compressed stream from uncompressed [data]
     * (see [PdfStreams.flate]); returns the reference to it.
     */
    @KiteRawApi
    public fun addFlateStream(data: ByteArray, extra: Map<String, PdfObject> = emptyMap()): PdfReference =
        addObject(PdfStreams.flate(data, extra))

    /** Set or replace a trailer entry (e.g. `/Root`, `/Info`) in the new section. */
    @KiteRawApi
    public fun setTrailerEntry(key: String, value: PdfObject) {
        trailerOverrides[key] = value
    }

    /** Number of objects staged for writing. */
    public val pendingObjectCount: Int get() = staged.size

    /* ─── Attachments, outline, page labels and XMP (#921) ──────────────── */

    private fun catalogRef(): PdfReference = ((trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference)
        ?: throw IllegalStateException("Trailer /Root is not an indirect reference")

    private fun currentCatalog(): LinkedHashMap<String, PdfObject> =
        LinkedHashMap((effectiveObject(catalogRef().objectNumber) as? PdfDictionary)?.map ?: base.catalog.map)

    private fun pageRefAt(index: Int): PdfReference {
        val order = pageOrderState ?: base.pages.mapNotNull { it.reference }
        return order.getOrNull(index) ?: throw IllegalArgumentException("No page $index")
    }

    private fun text(s: String) = PdfString(PdfText.encodeTextString(s))

    /** The page [pageIndex] with [top] at the top of the window, or the whole page (ISO 32000-1, 12.3.2.2). */
    private fun destination(pageIndex: Int, top: Double?): PdfObject {
        val page = pageRefAt(pageIndex)
        val nul = io.github.yuroyami.kitepdf.core.parser.PdfNull
        return io.github.yuroyami.kitepdf.core.parser.PdfArray(
            if (top != null) listOf(page, PdfName("XYZ"), nul, PdfReal(top), nul) else listOf(page, PdfName("Fit")),
        )
    }

    /**
     * Embeds [bytes] as the attachment [name] in the catalog's `/Names /EmbeddedFiles` tree (ISO
     * 32000-1, 7.11.4), replacing one of the same name. The embedded file stream has [mimeType] as
     * its `/Subtype`, and `/Params` with its size, its MD5 checksum and [modified] (Table 46); the
     * file specification has [description] as `/Desc`. A [relationship], such as `Data`, `Source`
     * or `Alternative`, also names the file in the catalog's `/AF` with that `/AFRelationship`
     * (ISO 32000-2, 14.13), as PDF/A-3 and Factur-X ask.
     */
    public fun setAttachment(
        name: String,
        bytes: ByteArray,
        mimeType: String? = null,
        description: String? = null,
        modified: io.github.yuroyami.kitepdf.PdfDate? = null,
        relationship: String? = null,
    ) {
        rewriteAttachments(name, fileSpecification(name, bytes, mimeType, description, modified, relationship), relationship != null)
    }

    /**
     * [setAttachment] for a large file, such as a video on disk, which stays in [source]. This call reads it once, for
     * its checksum, and each save reads it again, so keep the source open and its bytes the same until the last save.
     * With a save to a [KiteByteSink], no array of its size is made.
     *
     * The file goes into the PDF as it is, with no filter, because a video, a photo or an archive does not get
     * smaller. For a file that does, compress it first or give the other overload its bytes.
     */
    public fun setAttachment(
        name: String,
        source: KiteByteSource,
        mimeType: String? = null,
        description: String? = null,
        modified: io.github.yuroyami.kitepdf.PdfDate? = null,
        relationship: String? = null,
    ) {
        val hash = io.github.yuroyami.kitepdf.crypto.Md5.State()
        SaveOutput({ bytes, offset, length -> hash.update(bytes, offset, length) }, ByteArray(0)).append(source)
        hash.finish()
        val file = embeddedFile(source.size, hash.digest(), mimeType, modified) { dict ->
            PdfStream(PdfDictionary(dict), body = { SaveOutput.bytesOf(source) }, pieces = { source })
        }
        rewriteAttachments(name, fileSpecification(name, file, description, relationship), relationship != null)
    }

    /** A file specification with [bytes] embedded in it (ISO 32000-1, 7.11.3 and 7.11.4). */
    private fun fileSpecification(
        name: String,
        bytes: ByteArray,
        mimeType: String?,
        description: String?,
        modified: io.github.yuroyami.kitepdf.PdfDate?,
        relationship: String?,
    ): PdfReference {
        val file = embeddedFile(bytes.size.toLong(), io.github.yuroyami.kitepdf.crypto.Md5.hash(bytes), mimeType, modified) { PdfStreams.flate(bytes, it) }
        return fileSpecification(name, file, description, relationship)
    }

    /** The stream of a file of [size] bytes with the MD5 [checksum] (Tables 45 and 46), which [stream] makes from its dictionary. */
    private fun embeddedFile(
        size: Long,
        checksum: ByteArray,
        mimeType: String?,
        modified: io.github.yuroyami.kitepdf.PdfDate?,
        stream: (Map<String, PdfObject>) -> PdfStream,
    ): PdfReference {
        val params = linkedMapOf<String, PdfObject>("Size" to PdfInt(size), "CheckSum" to PdfString(checksum))
        modified?.let { params["ModDate"] = PdfString(it.toString().encodeToByteArray()) }
        val streamDict = linkedMapOf<String, PdfObject>("Type" to PdfName("EmbeddedFile"), "Params" to PdfDictionary(params))
        mimeType?.let { streamDict["Subtype"] = PdfName(it) }
        return addObject(stream(streamDict))
    }

    private fun fileSpecification(name: String, file: PdfReference, description: String?, relationship: String?): PdfReference {
        val spec = linkedMapOf<String, PdfObject>(
            "Type" to PdfName("Filespec"),
            "F" to text(name),
            "UF" to text(name),
            "EF" to PdfDictionary(linkedMapOf("F" to file, "UF" to file)),
        )
        description?.let { spec["Desc"] = text(it) }
        relationship?.let { spec["AFRelationship"] = PdfName(it) }
        return addObject(PdfDictionary(spec))
    }

    /** Removes the attachment [name] from the `/EmbeddedFiles` tree and from the catalog's `/AF`, if it is there. */
    public fun removeAttachment(name: String) {
        rewriteAttachments(name, null, false)
    }

    /** The `/EmbeddedFiles` tree with [name] set to [spec], or removed when [spec] is null, written flat and sorted (7.9.6). */
    private fun rewriteAttachments(name: String, spec: PdfReference?, associate: Boolean) {
        val catalog = currentCatalog()
        val names = LinkedHashMap((catalog["Names"]?.resolve(effective) as? PdfDictionary)?.map ?: emptyMap())
        val tree = names["EmbeddedFiles"]?.resolve(effective) as? PdfDictionary
        val entries = tree?.let { io.github.yuroyami.kitepdf.parser.NameTreeWalker.collect(it, effective) } ?: LinkedHashMap()
        val old = entries.remove(name)
        if (spec != null) entries[name] = spec
        val flat = entries.entries.sortedWith { a, b -> compareBytes(PdfText.encodeTextString(a.key), PdfText.encodeTextString(b.key)) }
            .flatMap { listOf(text(it.key), it.value) }
        if (flat.isEmpty()) names.remove("EmbeddedFiles")
        else names["EmbeddedFiles"] = addObject(PdfDictionary(linkedMapOf("Names" to io.github.yuroyami.kitepdf.core.parser.PdfArray(flat))))
        val namesRef = catalog["Names"] as? PdfReference
        if (namesRef != null) updateObject(namesRef, PdfDictionary(names))
        else if (names.isEmpty()) catalog.remove("Names") else catalog["Names"] = PdfDictionary(names)
        // The catalog's /AF names the files associated with the document (ISO 32000-2, 14.13.2).
        val af = (catalog["AF"]?.resolve(effective) as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.items.orEmpty()
            .filter { it != old }
            .let { if (associate && spec != null) it + spec else it }
        if (af.isEmpty()) catalog.remove("AF") else catalog["AF"] = io.github.yuroyami.kitepdf.core.parser.PdfArray(af)
        updateObject(catalogRef(), PdfDictionary(catalog))
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    /**
     * Replaces the document outline with [items] (ISO 32000-1, 12.3.3): the editor builds the
     * `/First`, `/Last`, `/Next`, `/Prev`, `/Parent` and `/Count` links, and each item's
     * destination (12.3.2.2: `/XYZ` at its top, or `/Fit`). An empty list removes the outline.
     */
    public fun setOutline(items: List<PdfOutlineItem>) {
        val catalog = currentCatalog()
        if (items.isEmpty()) {
            catalog.remove("Outlines")
            updateObject(catalogRef(), PdfDictionary(catalog))
            return
        }
        catalog["Outlines"] = writeOutline(items, ::allocateReference, ::pageRefAt, ::updateObject)
        updateObject(catalogRef(), PdfDictionary(catalog))
    }

    /**
     * Replaces the page labels with [labels] (ISO 32000-1, 12.4.2): the catalog's `/PageLabels`
     * number tree, one entry a range. The ranges are sorted by their first page, which must differ,
     * and the first must start at page 0, as the tree needs a value for it. An empty list removes
     * the labels, so the pages are numbered 1, 2, 3.
     */
    public fun setPageLabels(labels: List<PdfPageLabel>) {
        val catalog = currentCatalog()
        if (labels.isEmpty()) {
            catalog.remove("PageLabels")
        } else {
            catalog["PageLabels"] = addObject(pageLabelsOf(labels))
        }
        updateObject(catalogRef(), PdfDictionary(catalog))
    }

    /**
     * Sets the document's XMP metadata to [xml], a whole XMP packet, as the catalog's `/Metadata`
     * stream, uncompressed so a reader that does not decode filters reads it (ISO 32000-1,
     * 14.3.2). A later [setInfo] keeps its title, authors, dates and the rest in step.
     */
    public fun setXmpMetadata(xml: String) {
        val body = xml.encodeToByteArray()
        val stream = PdfStreams.raw(body, linkedMapOf("Type" to PdfName("Metadata"), "Subtype" to PdfName("XML")))
        val catalog = currentCatalog()
        val existing = catalog["Metadata"] as? PdfReference
        if (existing != null) {
            updateObject(existing, stream)
        } else {
            catalog["Metadata"] = addObject(stream)
            updateObject(catalogRef(), PdfDictionary(catalog))
        }
    }

    /**
     * Adds validation data to the document security store, `/DSS` in the catalog (ISO 32000-2,
     * 12.8.4.3), for long-term validation (PAdES B-LT): [certificates], [crls] and [ocsps], each a
     * DER encoding that the app fetched. Each joins the store's `/Certs`, `/CRLs` or `/OCSPs` as
     * a stream, after what the store holds already. Each of [signatures] gets a `/VRI` entry, keyed
     * by the upper-case hexadecimal SHA-1 of its `/Contents` (12.8.4.4), that names the new data.
     * Save with [saveIncremental], so the signatures before stay valid: a signature's change report
     * permits a store that grows (#924).
     */
    public fun addSecurityStore(
        certificates: List<ByteArray> = emptyList(),
        crls: List<ByteArray> = emptyList(),
        ocsps: List<ByteArray> = emptyList(),
        signatures: List<io.github.yuroyami.kitepdf.PdfSignature> = emptyList(),
    ) {
        val rootRef = (trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference
            ?: throw IllegalStateException("Trailer /Root is not an indirect reference")
        val catalog = LinkedHashMap((effectiveObject(rootRef.objectNumber) as? PdfDictionary)?.map ?: base.catalog.map)
        val dssRef = catalog["DSS"] as? PdfReference
        val dss = LinkedHashMap((catalog["DSS"]?.resolve(effective) as? PdfDictionary)?.map ?: emptyMap())
        fun streams(items: List<ByteArray>) = items.map { addObject(PdfStreams.flate(it)) }
        val added = mapOf("Certs" to streams(certificates), "CRLs" to streams(crls), "OCSPs" to streams(ocsps))
        for ((key, refs) in added) {
            if (refs.isEmpty()) continue
            val old = (dss[key]?.resolve(effective) as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.items.orEmpty()
            dss[key] = io.github.yuroyami.kitepdf.core.parser.PdfArray(old + refs)
        }
        if (signatures.isNotEmpty()) {
            val vri = LinkedHashMap((dss["VRI"]?.resolve(effective) as? PdfDictionary)?.map ?: emptyMap())
            for (signature in signatures) {
                val contents = signature.contents ?: continue
                val key = Sha1.hash(contents).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }.uppercase()
                val entry = LinkedHashMap<String, PdfObject>()
                if (added.getValue("Certs").isNotEmpty()) entry["Cert"] = io.github.yuroyami.kitepdf.core.parser.PdfArray(added.getValue("Certs"))
                if (added.getValue("CRLs").isNotEmpty()) entry["CRL"] = io.github.yuroyami.kitepdf.core.parser.PdfArray(added.getValue("CRLs"))
                if (added.getValue("OCSPs").isNotEmpty()) entry["OCSP"] = io.github.yuroyami.kitepdf.core.parser.PdfArray(added.getValue("OCSPs"))
                vri[key] = PdfDictionary(entry)
            }
            dss["VRI"] = PdfDictionary(vri)
        }
        if (dssRef != null) {
            updateObject(dssRef, PdfDictionary(dss))
        } else {
            catalog["DSS"] = addObject(PdfDictionary(dss))
            updateObject(rootRef, PdfDictionary(catalog))
        }
    }

    /** A change of the document's security that [saveRewritten] applies, or null to keep it (#927). */
    private var securityChange: Encryption? = null
    private var removesEncryption = false

    /**
     * Encrypts the document at the next [saveRewritten] with AES-256 (ISO 32000-2, 7.6.4, revision
     * 6), with new passwords and [permissions], as [PdfBuilder.encrypt] encrypts a new document.
     * Every string and stream is written again under the new key, and the file gets a new `/ID`,
     * since its key is new (ISO 32000-1, 14.4). [random] must be cryptographically secure.
     *
     * An encrypted document must have opened with its owner password, or with a user password
     * whose `/P` allows changing the document; otherwise the call throws, so it cannot strip an
     * owner's restrictions. That is all KitePDF enforces: an app that opened a document with the
     * user password is trusted to honour the other permissions, as [PdfPermissions] says.
     * [saveIncremental] cannot change the security of the bytes already written, so it throws
     * after this call.
     */
    public fun encrypt(
        userPassword: String,
        ownerPassword: String = userPassword,
        permissions: io.github.yuroyami.kitepdf.PdfPermissions = io.github.yuroyami.kitepdf.PdfPermissions.allowAll,
        encryptMetadata: Boolean = true,
        random: kotlin.random.Random,
    ) {
        requireSecurityChange()
        val user = userPassword.encodeToByteArray()
        val dict = io.github.yuroyami.kitepdf.crypto.Encryptor.createV5(
            user, ownerPassword.encodeToByteArray(), with(io.github.yuroyami.kitepdf.PdfPermissions) { permissions.toP() }, encryptMetadata, random,
        )
        val handler = io.github.yuroyami.kitepdf.crypto.StandardSecurityHandler(dict, fileIdFirst = byteArrayOf(), userPassword = user)
        check(handler.isAuthenticated) { "freshly created /Encrypt material failed to authenticate" }
        securityChange = Encryption(io.github.yuroyami.kitepdf.crypto.Encryptor(handler, random), dict, newId = true)
        removesEncryption = false
    }

    /**
     * Writes the document without encryption at the next [saveRewritten], so it opens with no
     * password and with every permission. The same rule as [encrypt] decides who may call it.
     */
    public fun removeEncryption() {
        requireSecurityChange()
        securityChange = null
        removesEncryption = true
    }

    private fun requireSecurityChange() {
        if (!base.isEncrypted) return
        require(base.permissions.canModifyContents) {
            "The document opened with a user password whose permissions forbid changes; open it with the owner password to change its security."
        }
    }

    /**
     * Set document metadata (`/Info`). Only non-null fields are changed; any
     * existing `/Info` entries (standard or custom) are preserved. Updates the
     * existing `/Info` object in place if the trailer references one, otherwise
     * creates a new `/Info` object and points the trailer at it. Returns the
     * reference to the (possibly newly created) `/Info` dictionary.
     */
    public fun setInfo(
        title: String? = null,
        author: String? = null,
        subject: String? = null,
        keywords: String? = null,
        creator: String? = null,
        producer: String? = null,
    ): PdfReference {
        // The /Info as it stands in this editor: an earlier call's object and values count, so each
        // call changes only the entries it is given (ISO 32000-1, 14.3.3; #686).
        val raw = trailerOverrides["Info"] ?: base.trailer["Info"]
        val existingRef = raw as? PdfReference
        val existing = when (raw) {
            is PdfReference -> effectiveObject(raw.objectNumber) as? PdfDictionary
            is PdfDictionary -> raw
            else -> null
        }
        val merged = LinkedHashMap<String, PdfObject>()
        existing?.map?.let { merged.putAll(it) }

        fun put(key: String, value: String?) {
            if (value != null) merged[key] = PdfString(PdfText.encodeTextString(value))
        }
        put("Title", title)
        put("Author", author)
        put("Subject", subject)
        put("Keywords", keywords)
        put("Creator", creator)
        put("Producer", producer)
        // ISO 32000-1, 14.3.3, Table 317: the date of the most recent change (#692).
        val now = XmpSync.now()
        merged["ModDate"] = PdfString(now.toString().encodeToByteArray())
        syncXmp(title, author, subject, keywords, creator, producer, now)

        val dict = PdfDictionary(merged)
        return if (existingRef != null) {
            updateObject(existingRef, dict)
            existingRef
        } else {
            val ref = addObject(dict)
            setTrailerEntry("Info", ref)
            ref
        }
    }

    /**
     * Rewrites the catalog's XMP packet with the values that [setInfo] was given, so it agrees
     * with `/Info` (ISO 32000-2, 14.3.3; #692). A packet that does not decode is left as it is.
     */
    private fun syncXmp(
        title: String?, author: String?, subject: String?, keywords: String?, creator: String?, producer: String?,
        date: io.github.yuroyami.kitepdf.PdfDate,
    ) {
        val rootRef = (trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference ?: return
        val catalog = effectiveObject(rootRef.objectNumber) as? PdfDictionary ?: return
        val raw = catalog["Metadata"] ?: return
        val stream = (if (raw is PdfReference) effectiveObject(raw.objectNumber) else raw) as? PdfStream ?: return
        val bytes = runCatching { io.github.yuroyami.kitepdf.core.filters.FilterChain.decode(stream) }.getOrNull() ?: return
        val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        val xml = bytes.decodeToString(start)
        val updated = XmpSync.update(xml, title, author, subject, keywords, creator, producer, date)
        if (updated == xml) return
        // A metadata stream stays uncompressed, so a reader that does not decode filters reads it (14.3.2).
        val dict = LinkedHashMap(stream.dict.map).apply {
            remove("Filter"); remove("DecodeParms")
            this["Type"] = PdfName("Metadata"); this["Subtype"] = PdfName("XML")
        }
        val body = updated.encodeToByteArray()
        dict["Length"] = PdfInt(body.size.toLong())
        val newStream = PdfStream(PdfDictionary(dict), body)
        if (raw is PdfReference) updateObject(raw, newStream)
        else updateObject(rootRef, PdfDictionary(LinkedHashMap(catalog.map).apply { this["Metadata"] = newStream }))
    }

    /* ─── Page content editing ───────────────────────────────────────────── */

    /**
     * Adds [annotation] to [page] and returns the reference of its new annotation dictionary
     * (ISO 32000-1, 12.5). The annotation gets its own `/AP /N` appearance stream (12.5.5), so
     * another viewer draws it as KitePDF does, the Print flag, and `/P` naming the page. It goes
     * last in the page's `/Annots`, so it draws above the annotations already there (#638).
     * `/M` and `/CreationDate` are the current time.
     */
    public fun addAnnotation(page: PdfPage, annotation: PdfNewAnnotation): PdfReference =
        addAnnotation(page, annotation, PdfAnnotationInfo())

    /**
     * [addAnnotation] with an author, dates, a name, an opacity and the annotation it answers, as
     * [info] has them. A date that [info] leaves out is the current time (#1103).
     */
    public fun addAnnotation(page: PdfPage, annotation: PdfNewAnnotation, info: PdfAnnotationInfo): PdfReference =
        addAnnotation(pageReference(page), annotation, info)

    /** The same for the page [page] names, such as one that [appendPage] or [graftPage] made (#1096). */
    public fun addAnnotation(page: PdfReference, annotation: PdfNewAnnotation, info: PdfAnnotationInfo = PdfAnnotationInfo()): PdfReference {
        val pageRef = page
        val now = XmpSync.now()
        val dict = LinkedHashMap(annotationDict(annotation, info.opacity).map)
        dict["P"] = pageRef
        dict["M"] = PdfString((info.modified ?: now).toString().encodeToByteArray())
        dict["CreationDate"] = PdfString((info.created ?: info.modified ?: now).toString().encodeToByteArray())
        info.author?.let { dict["T"] = text(it) }
        info.name?.let { dict["NM"] = text(it) }
        info.replyTo?.let { dict["IRT"] = it }
        val ref = addObject(PdfDictionary(dict))
        val pageDict = effectivePageDict(pageRef)
        val existing = (pageDict["Annots"]?.resolve(effective) as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.items.orEmpty()
        updateObject(pageRef, withEntry(pageDict, "Annots", io.github.yuroyami.kitepdf.core.parser.PdfArray(existing + ref)))
        return ref
    }

    /**
     * Draws [annotation] in place of the annotation [ref] of the document, which keeps its reference and
     * its place on the page: use it to change the text, the colour or the rectangle (#1103). What
     * [info] gives replaces what the annotation had. With null it keeps its author, name, date of
     * creation, opacity and the annotation it answers. `/M` becomes the date of [info] or the current time.
     */
    public fun updateAnnotation(ref: PdfReference, annotation: PdfNewAnnotation, info: PdfAnnotationInfo? = null) {
        val old = effectiveObject(ref.objectNumber) as? PdfDictionary
            ?: throw IllegalArgumentException("Object ${ref.objectNumber} is no annotation")
        val opacity = (info ?: PdfAnnotationInfo.of(old, effective)).opacity
        val dict = LinkedHashMap(old.map.filterKeys { it !in AnnotationWriter.OWN_KEYS && it != "CA" })
        dict.putAll(annotationDict(annotation, opacity).map)
        dict["M"] = PdfString((info?.modified ?: XmpSync.now()).toString().encodeToByteArray())
        info?.created?.let { dict["CreationDate"] = PdfString(it.toString().encodeToByteArray()) }
        info?.author?.let { dict["T"] = text(it) }
        info?.name?.let { dict["NM"] = text(it) }
        info?.replyTo?.let { dict["IRT"] = it }
        updateObject(ref, PdfDictionary(dict))
    }

    /** The dictionary of [annotation] with its appearance at [opacity] and what it points to. */
    private fun annotationDict(annotation: PdfNewAnnotation, opacity: Double): PdfDictionary {
        val dict = AnnotationWriter.dictionary(annotation)
        val font = (annotation as? PdfNewAnnotation.FreeText)?.font?.let { faceOf(FieldAppearance.parseDA(null), it, emptyList()) }
        val drawn = AnnotationWriter.appearance(annotation, dict, effective, translucent = opacity < 1.0, custom = font?.custom?.let { it to font.ref })
        var look = addObject(drawn)
        // An appearance stream states its own transparency, and /CA is for a reader that makes one (12.5.6.2).
        if (opacity < 1.0) look = addObject(AnnotationWriter.translucent(look, drawn.dict.getValue("BBox"), opacity, annotation is PdfNewAnnotation.Highlight))
        val map = LinkedHashMap(dict.map)
        map["AP"] = PdfDictionary(linkedMapOf("N" to look))
        if (opacity < 1.0) map["CA"] = PdfReal(opacity)
        when (annotation) {
            is PdfNewAnnotation.PageLink -> map["Dest"] = destination(annotation.pageIndex, annotation.top)
            is PdfNewAnnotation.FileAttachment -> map["FS"] = fileSpecification(annotation.filename, annotation.bytes, annotation.mimeType, null, null, null)
            else -> {}
        }
        return PdfDictionary(map)
    }

    /**
     * Removes the annotation [annotation] from [page]'s `/Annots`, and returns false when the
     * page does not list it (#638). Its popup goes with it, and so does a reply that only gives it
     * a review state (ISO 32000-1, 12.5.6.3). Another reply stays, as a comment of its own: it
     * loses `/IRT`. A widget takes its field out of the form, or only itself out of a field that
     * has other widgets.
     *
     * [saveRewritten] leaves out what was removed, whatever still names it. An incremental update
     * keeps the original bytes of the file, so the annotation can still be read from them.
     */
    public fun removeAnnotation(page: PdfPage, annotation: PdfReference): Boolean = removeAnnotation(pageReference(page), annotation)

    /** The same for the page [page] names, such as one that [appendPage] or [graftPage] made (#1096). */
    public fun removeAnnotation(page: PdfReference, annotation: PdfReference): Boolean {
        val pageRef = page
        val pageDict = effectivePageDict(pageRef)
        val existing = (pageDict["Annots"]?.resolve(effective) as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.items ?: return false
        if (existing.none { it == annotation }) return false
        fun dictOf(item: PdfObject) = runCatching { item.resolve(effective) }.getOrNull() as? PdfDictionary
        fun number(dict: PdfDictionary, key: String) = (dict[key] as? PdfReference)?.objectNumber

        // The popup of a comment that goes, and the review states of one, which can have both in turn.
        val gone = LinkedHashSet<Long>()
        val waiting = ArrayDeque(listOf(annotation.objectNumber))
        while (waiting.isNotEmpty()) {
            val at = waiting.removeFirst()
            if (!gone.add(at)) continue
            for (item in existing) {
                val dict = (item as? PdfReference)?.let(::dictOf) ?: continue
                val popup = dict.getName("Subtype", effective) == "Popup" && number(dict, "Parent") == at
                if (popup || (dict["StateModel"] != null && number(dict, "IRT") == at)) waiting.add(item.objectNumber)
            }
            val popup = dictOf(PdfReference(at, 0))?.get("Popup") as? PdfReference ?: continue
            if (dictOf(popup)?.getName("Subtype", effective) == "Popup") waiting.add(popup.objectNumber)
        }
        val kept = existing.filter { (it as? PdfReference)?.objectNumber !in gone }
        val removed = existing.filterIsInstance<PdfReference>().filter { it.objectNumber in gone }
        updateObject(pageRef, withEntry(pageDict, "Annots", io.github.yuroyami.kitepdf.core.parser.PdfArray(kept)))
        for (item in kept) {
            val ref = item as? PdfReference ?: continue
            val dict = dictOf(ref) ?: continue
            val keys = buildList {
                if (number(dict, "IRT") in gone) { add("IRT"); add("RT") }
                if (number(dict, "Popup") in gone) add("Popup")
            }
            if (keys.isNotEmpty()) updateObject(ref, withoutKeys(dict, keys))
        }
        removedAnnotations += gone
        val widgets = removed.filter { dictOf(it)?.getName("Subtype", effective) == "Widget" }
        if (widgets.isNotEmpty() && listedAnnotations(widgets.mapTo(HashSet()) { it.objectNumber }).isEmpty()) {
            detachRedactedFields(widgets, strict = false)
            dropXfa()
            dropEmptyForm()
        }
        return true
    }

    /** What [removeAnnotation] took off a page, by object number. A rewrite leaves out those that no page lists. */
    private val removedAnnotations = HashSet<Long>()

    /** Those of the annotations [numbers] that a page of the document lists now. */
    private fun listedAnnotations(numbers: Set<Long>): Set<Long> {
        val out = HashSet<Long>()
        if (numbers.isEmpty()) return out
        for (page in currentOrder().distinct()) {
            val annots = runCatching { effectivePageDict(page).getArray("Annots", effective) }.getOrNull()?.items ?: continue
            for (item in annots) (item as? PdfReference)?.objectNumber?.let { if (it in numbers) out.add(it) }
        }
        return out
    }

    /**
     * Takes `/XFA` off the form. It repeats the values of the form in XML of its own (ISO 32000-1, 12.7.8),
     * which this editor does not write, so it goes once a value or a field changed. The form works without it.
     */
    private fun dropXfa() {
        val form = currentCatalog()["AcroForm"]?.resolve(effective) as? PdfDictionary ?: return
        if (form["XFA"] != null) changeForm { it.remove("XFA") }
    }

    /** True when [before], the items of an `/Annots`, has a form widget that [after] does not. */
    private fun lostWidget(before: List<PdfObject>, after: List<PdfObject>): Boolean {
        if (before.size == after.size) return false
        val left = after.toHashSet()
        return before.any { it !in left && (runCatching { it.resolve(effective) }.getOrNull() as? PdfDictionary)?.getName("Subtype", effective) == "Widget" }
    }

    private fun annotsOf(page: PdfDictionary): List<PdfObject> = runCatching { page.getArray("Annots", effective) }.getOrNull()?.items.orEmpty()

    /**
     * Rewrite [page]'s content stream by [transform]ing its parsed operations.
     * The page's decoded content is parsed (see [ContentStreamParser]), passed
     * to [transform], re-serialized, written as a new compressed stream, and
     * the page's `/Contents` is repointed at it. The original content objects
     * are left in place (orphaned) per incremental-update semantics.
     *
     * [transform] receives the page's content as it stands after any earlier
     * edit in this editor, so successive calls compose in call order.
     *
     * Note: [transform] only reorders/removes/keeps existing operations. It
     * doesn't introduce new resource dependencies. To overlay new content (with
     * its own fonts), use [stampPage].
     */
    public fun editPageContent(page: PdfPage, transform: (List<Operation>) -> List<Operation>): Unit =
        editPageContent(pageReference(page), transform)

    /** The same for the page [page] names, such as one that [appendPage] or [graftPage] made (#1096). */
    public fun editPageContent(page: PdfReference, transform: (List<Operation>) -> List<Operation>) {
        val colorSpaces = ContentStreamParser.colorSpaces(effectiveResources(page), effective)
        val ops = ContentStreamParser.parse(effectiveContentBytes(page), colorSpaces)
        val newContent = ContentStreamWriter.serialize(transform(ops))
        val streamRef = addObject(PdfStreams.flate(newContent))
        updateObject(page, withEntry(effectivePageDict(page), "Contents", streamRef))
    }

    /**
     * Remove all text-showing operations (`Tj`, `TJ`, `'`, `"`) from [page].
     *
     * This is a text-stripping primitive, NOT secure region redaction: it drops
     * every show-text operator on the page (not images, not a chosen rectangle).
     * True redaction (removing only content within an area, including images)
     * needs text-position tracking and is a later feature.
     */
    public fun removeAllText(page: PdfPage) {
        editPageContent(page) { ops -> ops.filter { it.operator !in TEXT_SHOW_OPERATORS } }
    }

    /** How the drawings of later [stampPage] calls go into the file. */
    public var drawingOptions: PdfDrawingOptions
        get() = stampParts.pool.options
        set(value) { stampParts.pool.options = value }

    private val stampParts: StampParts by lazy { StampParts(this) }

    /** [stampPage] of the page at [pageIndex], counted from 0 in the document as it was opened. */
    public fun stampPage(pageIndex: Int, block: ContentStreamBuilder.() -> Unit) {
        require(pageIndex in base.pages.indices) { "there is no page $pageIndex: the document has ${base.pages.size}" }
        stampPage(base.pages[pageIndex], block)
    }

    /**
     * Overlay content onto an existing [page] (a stamp/watermark) drawn by
     * [block]. The existing content is preserved (wrapped in `q`/`Q` so its
     * graphics state can't leak into the overlay), the overlay is appended in
     * its own `q`/`Q`, and what it uses (fonts, images, opacities and drawings)
     * is merged into the page's `/Resources` under fresh, non-colliding names.
     *
     * Stamps compose: a second stamp overlays the first rather than replacing
     * it, and gets its own resource names. An image, an embedded font or a page
     * of another document that many stamps use is in the file once.
     */
    public fun stampPage(page: PdfPage, block: ContentStreamBuilder.() -> Unit): Unit = stampPage(pageReference(page), block)

    /** The same for the page [page] names, such as one that [appendPage] or [graftPage] made (#1096). */
    public fun stampPage(page: PdfReference, block: ContentStreamBuilder.() -> Unit) {
        val ref = page
        val pageDict = effectivePageDict(ref)
        val pageResources = effectiveResources(ref)
        val contentBytes = effectiveContentBytes(ref)

        val stamp = StampResources(stampParts) { category -> pageResources?.getDict(category, effective) }
        val csb = stamp.content()
        csb.block()
        val stampBytes = csb.toByteArray()

        val merged = ByteArrayBuilder(contentBytes.size + stampBytes.size + 16)
        // The content's own q and Q may not balance, so the wrap opens and closes enough of
        // them that the stamp starts in default user space whatever it did (#1014).
        val wrap = SaveRestoreWrap.of(runCatching { ContentStreamParser.parse(contentBytes) }.getOrDefault(emptyList()))
        merged.append(wrap.open.encodeToByteArray())
        merged.append(contentBytes)
        merged.append("\n${wrap.close}q\n".encodeToByteArray())
        merged.append(stampBytes)
        merged.append("Q\n".encodeToByteArray())
        val streamRef = addObject(PdfStreams.flate(merged.toByteArray()))

        // Merge what the overlay uses into the page's resources.
        val fontDict = LinkedHashMap<String, PdfObject>()
        pageResources?.getDict("Font", effective)?.map?.let { fontDict.putAll(it) }
        for ((font, name) in stamp.fonts) {
            fontDict[name] = addObject(
                PdfDictionary(
                    linkedMapOf(
                        "Type" to PdfName("Font"),
                        "Subtype" to PdfName("Type1"),
                        "BaseFont" to PdfName(font.baseFont),
                    ).withTextEncoding(font),
                ),
            )
        }
        val resources = LinkedHashMap<String, PdfObject>()
        pageResources?.map?.let { resources.putAll(it) }
        resources["Font"] = PdfDictionary(fontDict)
        for ((category, entries) in stamp.entries()) {
            resources[category] = PdfDictionary((resources[category]?.resolve(effective) as? PdfDictionary)?.map.orEmpty() + entries)
        }

        var newPage = withEntry(pageDict, "Contents", streamRef)
        newPage = withEntry(newPage, "Resources", PdfDictionary(resources))
        updateObject(ref, newPage)
        for ((annotation, info) in csb.annotations) addAnnotation(page, annotation, info)
    }

    /**
     * Applies [data], an XFDF (ISO 19444-1) or FDF (ISO 32000-1, 12.7.7) file, to the form (#950):
     * each value goes to the field of its fully qualified name through [setTextFieldValue],
     * [setButtonValue] (a check box or radio button takes its export value, `Off` clears it) or
     * [setChoiceValue], several values to a list box, so the appearances are written as a fill
     * writes them. Returns the names it could not apply: a field the form does not have, or a
     * value that names no state of its button. Neither is an error.
     */
    public fun importFormData(data: ByteArray): List<String> = importFormData(data, null)

    /** [importFormData] with the values drawn in a [font] of the app, as in [setTextFieldValue] (#1092). */
    public fun importFormData(data: ByteArray, font: PdfTextFont?): List<String> {
        val skipped = ArrayList<String>()
        for ((name, values) in io.github.yuroyami.kitepdf.FormData.parse(data)) {
            val field = base.formField(name)
            if (field == null || values.isEmpty()) { skipped += name; continue }
            val applied = runCatching {
                when (field.type) {
                    PdfFormField.FieldType.Text -> setTextFieldValue(field, values.first(), font)
                    PdfFormField.FieldType.Button -> setButtonValue(field, values.first())
                    PdfFormField.FieldType.Choice -> setChoiceValues(field, values, font)
                    else -> throw IllegalArgumentException("a ${field.type} field takes no value")
                }
            }.isSuccess
            if (!applied) skipped += name
        }
        return skipped
    }

    /**
     * Stores what the reader changed in [state], such as the form state of the viewer, and returns the
     * names of the fields that it did not store (#1109): a password field, whose value ISO 32000-1, 12.7.4.3,
     * Table 228 advises never to keep in a file, and a value that its field cannot hold. A text field shows
     * the text that a format script made of its value, as the viewer does. [font] draws the values, as in
     * [setTextFieldValue].
     */
    public fun applyFormState(state: io.github.yuroyami.kitepdf.PdfFormState, font: PdfTextFont? = null): List<String> {
        val skipped = ArrayList<String>()
        for (name in state.changedFields) {
            val field = base.formField(name)
            val stored = field != null && (field.flags and FieldAppearance.PASSWORD == 0 || field.type != PdfFormField.FieldType.Text) && runCatching {
                when (field.type) {
                    PdfFormField.FieldType.Text -> setText(field, state.value(name) ?: "", state.formattedValue(name), font)
                    PdfFormField.FieldType.Button -> setButtonValue(field, state.value(name)?.takeIf { it.isNotEmpty() } ?: "Off")
                    PdfFormField.FieldType.Choice -> setChoiceSelection(field, requireNotNull(state.choiceSelection(name)), font)
                    else -> throw IllegalArgumentException("a ${field.type} field takes no value")
                }
            }.isSuccess
            if (!stored) skipped += name
        }
        return skipped
    }

    /* ─── Flattening (#949) ──────────────────────────────────────────────── */

    /** [flatten] on every page that the document has now, the ones that this editor added too (#1096). */
    public fun flatten(mode: FlattenMode = FlattenMode.Print, widgetsOnly: Boolean = false) {
        for (ref in currentOrder().distinct()) flatten(ref, mode, widgetsOnly)
    }

    /**
     * Draws the normal appearance of each annotation of [page] that [mode] selects into the page
     * content and takes the annotation off the page, so the result looks the same in every reader
     * and its fields can no longer be edited. With [widgetsOnly] only form widgets go; otherwise
     * every annotation does, except links and popups, which stay.
     *
     * The appearance is drawn where the renderer draws it (ISO 32000-1, 12.5.5): its `/BBox`
     * through its `/Matrix`, fitted to `/Rect`, at its own size for NoZoom, and the `/AS` state of a
     * check box or radio button. `/CA` plays no part, since it "shall not be used if the annotation
     * has an appearance stream" (12.5.6.2, Table 170). The appearance becomes a form XObject
     * of the page's resources, drawn with `q cm Do Q` after the page's own content, which stays as
     * it was. With the form's `/NeedAppearances` set, a text or choice widget is drawn from its
     * value rather than from its stored appearance (12.7.2). An annotation that has no appearance
     * stays on the page, since nothing would draw it.
     *
     * An annotation of a layer (`/OC`) stays on that layer, so it shows when the layer does (#1095).
     *
     * A widget that goes takes its field with it, as a redaction does, and a form left with no
     * field loses `/AcroForm`. The form loses `/XFA` too, which holds the values once more.
     */
    public fun flatten(page: PdfPage, mode: FlattenMode = FlattenMode.Print, widgetsOnly: Boolean = false): Unit =
        flatten(pageReference(page), mode, widgetsOnly)

    /** The same for the page [page] names, such as one that [appendPage] or [graftPage] made (#1096). */
    public fun flatten(page: PdfReference, mode: FlattenMode = FlattenMode.Print, widgetsOnly: Boolean = false) {
        val ref = page
        val pageDict = effectivePageDict(ref)
        val annots = runCatching { pageDict.getArray("Annots", effective) }.getOrNull()?.items ?: return
        val rotation = shownRotation(ref, pageDict)
        val needs = needsAppearances
        val resources = LinkedHashMap(effectiveResources(ref)?.map ?: emptyMap())
        val xobjects = LinkedHashMap((resources["XObject"]?.resolve(effective) as? PdfDictionary)?.map ?: emptyMap())
        val drawn = StringBuilder()
        val kept = ArrayList<PdfObject>()
        val flattened = ArrayList<PdfReference>()
        fun fresh(prefix: String, taken: Map<String, PdfObject>): String {
            var i = 1
            while ("$prefix$i" in taken) i++
            return "$prefix$i"
        }
        for (item in annots) {
            val dict = runCatching { item.resolve(effective) }.getOrNull() as? PdfDictionary
            if (dict == null) { kept += item; continue }
            val annot = runCatching { io.github.yuroyami.kitepdf.PdfAnnotation.parse(dict, effective) }.getOrNull()
            if (annot == null) { kept += item; continue }
            val flags = annot.flags
            val selected = when {
                annot.subtype == io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Link || annot.subtype == io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Popup -> false
                widgetsOnly && annot.subtype != io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Widget -> false
                flags and FLAG_HIDDEN != 0 -> false
                mode == FlattenMode.Print -> flags and FLAG_PRINT != 0
                else -> flags and FLAG_NOVIEW == 0
            }
            if (!selected) { kept += item; continue }
            val current = (item as? PdfReference)?.objectNumber in drawnFields
            val appearance = flattenAppearance(annot, dict, needs && !current)
            if (appearance == null) {
                // A state-keyed appearance whose /AS names no entry draws nothing, and goes; one with none at all stays.
                if (dict.getDict("AP", effective)?.get("N")?.resolve(effective) is PdfDictionary) {
                    (item as? PdfReference)?.let(flattened::add)
                } else {
                    kept += item
                }
                continue
            }
            val name = fresh("KFl", xobjects)
            xobjects[name] = appearance
            val stream = appearance.resolve(effective) as PdfStream
            val m = io.github.yuroyami.kitepdf.render.AppearancePlacement.matrix(stream, annot, annot.isNoZoom, rotation, effective)
            drawn.append("q ")
            drawn.append("${fmtNum(m.a)} ${fmtNum(m.b)} ${fmtNum(m.c)} ${fmtNum(m.d)} ${fmtNum(m.e)} ${fmtNum(m.f)} cm /$name Do Q\n")
            (item as? PdfReference)?.let(flattened::add)
        }
        if (drawn.isEmpty() && flattened.isEmpty()) return

        val content = effectiveContentBytes(ref)
        val out = ByteArrayBuilder(content.size + drawn.length + 16)
        val wrap = SaveRestoreWrap.of(runCatching { ContentStreamParser.parse(content) }.getOrDefault(emptyList()))
        out.append(wrap.open.encodeToByteArray())
        out.append(content)
        out.append("\n${wrap.close}".encodeToByteArray())
        out.append(drawn.toString().encodeToByteArray())
        resources["XObject"] = PdfDictionary(xobjects)
        var newPage = withEntry(pageDict, "Contents", addObject(PdfStreams.flate(out.toByteArray())))
        newPage = withEntry(newPage, "Resources", PdfDictionary(resources))
        newPage = if (kept.isEmpty()) withoutKeys(newPage, listOf("Annots")) else withEntry(newPage, "Annots", io.github.yuroyami.kitepdf.core.parser.PdfArray(kept))
        updateObject(ref, newPage)
        // A flattened widget takes its field along, and a form with no field left goes (12.7.2).
        detachRedactedFields(flattened.filter { (effectiveObject(it.objectNumber) as? PdfDictionary)?.getName("Subtype") == "Widget" })
        if (lostWidget(annots, kept)) dropXfa()
        dropEmptyForm()
    }

    /** The appearance [flatten] draws for [annot], as an indirect stream, or null when it has none. */
    private fun flattenAppearance(annot: io.github.yuroyami.kitepdf.PdfAnnotation, dict: PdfDictionary, needs: Boolean): PdfReference? {
        if (needs && annot.subtype == io.github.yuroyami.kitepdf.PdfAnnotation.Subtype.Widget) {
            // A value that no standard font has the letters of keeps the look it has, or stays in the form (#1092).
            FieldAppearance.fromValue(dict, annot.rect.width, annot.rect.height, effective, acroFormDict())?.let { return addObject(it) }
        }
        val n = dict.getDict("AP", effective)?.get("N") ?: return null
        val chosen = when (val resolved = n.resolve(effective)) {
            is PdfStream -> n
            is PdfDictionary -> dict.getName("AS")?.let { resolved[it] } ?: return null
            else -> return null
        }
        val stream = chosen.resolve(effective) as? PdfStream ?: return null
        // `Do` knows a form by its /Subtype, and needs its /BBox (8.10.2, Table 95), which an appearance
        // draws without. The layer of the annotation goes onto the form too (8.11.3.3; #1094, #1095).
        val layer = dict["OC"]?.takeIf { it.resolve(effective) is PdfDictionary }
        if (chosen is PdfReference && layer == null && stream.dict.getName("Subtype") == "Form" && "BBox" in stream.dict) return chosen
        val entries = LinkedHashMap(stream.dict.map)
        entries["Type"] = PdfName("XObject")
        entries["Subtype"] = PdfName("Form")
        if ("BBox" !in entries) entries["BBox"] = rectToArray(KiteRectangle(0.0, 0.0, annot.rect.width, annot.rect.height))
        if (layer != null && "OC" in entries) {
            // The form has a layer of its own, and one entry holds one layer, so a second form around it has the other.
            val outer = LinkedHashMap(entries.filterKeys { it in FORM_PLACE_KEYS })
            entries.remove("Matrix")
            val inner = addObject(PdfStream(PdfDictionary(entries), stream.rawBytes))
            outer["OC"] = layer
            outer["Resources"] = PdfDictionary(linkedMapOf("XObject" to PdfDictionary(linkedMapOf("Fm" to inner as PdfObject))))
            return addObject(PdfStreams.flate("/Fm Do\n".encodeToByteArray(), outer))
        }
        if (layer != null) entries["OC"] = layer
        return addObject(PdfStream(PdfDictionary(entries), stream.rawBytes))
    }

    /** How far the page [ref] shows turned now, in `{0, 90, 180, 270}`: [pageDict] holds what this editor changed. */
    private fun shownRotation(ref: PdfReference, pageDict: PdfDictionary): Int {
        val degrees = pageDict["Rotate"]?.resolve(effective)?.asLongOrNull() ?: basePages[ref.objectNumber]?.rotation?.toLong() ?: 0L
        return (((degrees % 360 + 360) % 360 + 45) / 90 * 90 % 360).toInt()
    }

    /** Takes `/AcroForm` out of the catalog once its `/Fields` is empty. */
    private fun dropEmptyForm() {
        val rootRef = (trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference ?: return
        val catalog = effectiveObject(rootRef.objectNumber) as? PdfDictionary ?: return
        val form = catalog["AcroForm"]?.resolve(effective) as? PdfDictionary ?: return
        val fields = (form["Fields"]?.resolve(effective) as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.items.orEmpty()
        if (fields.isNotEmpty()) return
        updateObject(rootRef, withoutKeys(catalog, listOf("AcroForm")))
    }

    /**
     * Runs [write], a save, with the fonts staged, and with the form fields off the form whose widgets are only
     * on pages that left the document. `/AcroForm` leads to a field without its page (ISO 32000-1, 12.7.2), so its
     * value and its appearance stayed in the file. A full [rewrite] also drops the text of the structure
     * elements of those pages. The objects are as they were afterwards, since the caller may put the page back in.
     */
    private fun <T> withoutPartsOfRemovedPages(rewrite: Boolean, write: () -> T): T {
        stageEmbeddedFonts()
        val order = currentOrder().mapTo(LinkedHashSet()) { it.objectNumber }
        fun annotsOn(page: Long) = runCatching { effectivePageDict(PdfReference(page, 0)).getArray("Annots", effective) }.getOrNull()
            ?.items.orEmpty().filterIsInstance<PdfReference>()
        fun isWidget(ref: PdfReference) = (effectiveObject(ref.objectNumber) as? PdfDictionary)?.getName("Subtype", effective) == "Widget"
        val removed = originalPlaces.filterNotNull().map { it.objectNumber }.filterTo(LinkedHashSet()) { it !in order }
        val cleans = rewrite && (removed.isNotEmpty() || removedAnnotations.isNotEmpty() || redactionStaged)
        if (removed.isEmpty() && !cleans) return write()
        val goneAnnots = removed.flatMap(::annotsOn).distinct()
        val left = goneAnnots.filter(::isWidget)
        val shown = order.flatMapTo(HashSet()) { page -> annotsOn(page).map { it.objectNumber } }
        val before = LinkedHashMap(staged)
        try {
            val gone = left.filter { it.objectNumber !in shown }
            // A broken field tree keeps no other field in the file, and no save from being written.
            runCatching { detachRedactedFields(gone, strict = false) }
                .onFailure { for (widget in gone) runCatching { detachRedactedFields(listOf(widget), strict = false) } }
            if (gone.isNotEmpty()) dropXfa()
            if (left.isNotEmpty()) dropEmptyForm()
            if (cleans) {
                goneAnnots.mapNotNullTo(leftOut) { ref -> ref.objectNumber.takeIf { it !in shown } }
                leftOut += removedAnnotations - shown
                shownContentOnly = true
                stripStructure(removed, reachableObjects())
            }
            return write()
        } finally {
            leftOut.clear()
            shownContentOnly = false
            staged.clear()
            staged.putAll(before)
        }
    }

    /** The annotations that no page lists any more, which the rewrite now running writes nowhere. */
    private val leftOut = HashSet<Long>()

    /**
     * Whether the rewrite now running keeps what a structure element names as its content only where a page
     * shows it too, so that no element brings back what a redaction or a removed page took away.
     */
    private var shownContentOnly = false

    private fun fmtNum(v: Double): String = PdfObjectWriter.formatComputed(v)

    /* ─── Form filling ───────────────────────────────────────────────────── */

    /**
     * Fill a text form field: set its value (`/V`) and regenerate the widget's
     * normal appearance (`/AP /N`) so the value is visible in any viewer. The
     * appearance honours the field's `/DA` (font, size, colour): the font of the form's `/DR` that it
     * names when the writer can encode for it, a simple font with WinAnsiEncoding, else Helvetica. It is clipped
     * to the field rectangle. It draws over the widget's `/MK` background and border, turns with
     * its `/MK /R`, and puts one character in each cell of a comb field. A value longer than the
     * field's `/MaxLen` is cut to it. A form with `/NeedAppearances true` gets new appearances for
     * its other fields too, and then the flag is cleared, so viewers use what was generated (#1093).
     *
     * Only `/Tx` (text) fields are supported: see [setButtonValue] and [setChoiceValue] for the others.
     *
     * A password field (`/Ff` bit 14) draws one asterisk a character, never its value, as ISO
     * 32000-1, 12.7.4.3, Table 228 asks. Its `/V` still takes [value], since the caller asked for it;
     * the note to the same entry advises a reader never to store a password, so an app that saves
     * what its reader typed skips such fields (#954).
     */
    public fun setTextFieldValue(field: PdfFormField, value: String): Unit = setTextFieldValue(field, value, null)

    /**
     * [setTextFieldValue] in a [font] of the app, which the editor embeds, for a value that no standard
     * font has the letters of, such as Cyrillic, Arabic or Chinese text (#1092).
     *
     * With null, or with a font that lacks a letter of the value, the font of the field draws a value that
     * WinAnsiEncoding can write. A value that it cannot write leaves the field without an appearance and
     * the form with `/NeedAppearances true`, so that a reader draws the value in a font of its own
     * (ISO 32000-1, 12.7.2, Table 218). It is never drawn as question marks.
     */
    public fun setTextFieldValue(field: PdfFormField, value: String, font: PdfTextFont?): Unit =
        setText(field, value, shown = null, font)

    /** Stores [value] in the text field and draws [shown], what a format script made of it, or the value. */
    private fun setText(field: PdfFormField, value: String, shown: String?, font: PdfTextFont?) {
        require(field.type == PdfFormField.FieldType.Text) {
            "setTextFieldValue supports text (/Tx) fields only, not ${field.type}"
        }
        // ISO 32000-1, 12.7.4.3, Table 229: /MaxLen is the longest value the field holds, so a longer
        // one is cut to it, as a viewer's input stops there (#719).
        val kept = field.maxLength?.takeIf { it >= 0 && value.length > it }?.let { value.take(it) } ?: value
        val fieldRef = field.fieldReference
            ?: throw IllegalArgumentException("Field '${field.fullyQualifiedName}' has no indirect reference")
        val widgets = buttonWidgets(field)
        require(widgets.any { rectOf(it.second) != null }) {
            "Field '${field.fullyQualifiedName}' has no widget /Rect for an appearance"
        }
        val entries = LinkedHashMap<String, PdfObject?>()
        entries["V"] = PdfString(PdfText.encodeTextString(kept))
        // A rich text field keeps its rich value in step with the plain one, so a reader that
        // shows the rich value shows the new text too (ISO 32000-1, 12.7.3.4, #204).
        if (field.isRichText) entries["RV"] = PdfString(PdfText.encodeTextString(richBodyOf(kept)))
        val draw = textDrawing(field, shown ?: kept, font)
        writeFieldValue(field, fieldRef, widgets, entries, draw)
        valueWritten(field, drawn = draw != null)
    }

    /** What draws [value] in a widget of the text field [field], or null when no font at hand has its letters. */
    private fun textDrawing(field: PdfFormField, value: String, font: PdfTextFont?): WidgetDrawing? {
        // A password field draws asterisks, never its value (ISO 32000-1, 12.7.4.3, Table 228, #954).
        val shown = if ((field.flags and FieldAppearance.PASSWORD) != 0) FieldAppearance.masked(value) else value
        val da = FieldAppearance.parseDA(field.defaultAppearance)
        val face = faceOf(da, font, listOf(shown)) ?: return null
        return { w, h, widget ->
            val look = FieldAppearance.lookOf(widget, base, field.flags, field.maxLength)
            FieldAppearance.build(shown, w, h, da, face.ref, field.isMultiline, field.quadding, face.metrics, look, face.custom)
        }
    }

    /** The font that a value draws in: its object, the metrics of a standard font, and the font of the app. */
    private class FieldFace(val ref: PdfReference, val metrics: StandardFont, val custom: FieldFont? = null)

    /** [font], or else the one that [da] names, the first that has the letters of all of [texts], or null (#1092). */
    private fun faceOf(da: FieldAppearance.DefaultAppearance, font: PdfTextFont?, texts: List<String>): FieldFace? {
        if (font != null && (texts.all(FieldFont(font, EmbeddedFontUsage())::draws))) {
            return embeddedFonts.getOrPut(font.embeddedFont) { EmbeddedUse(allocateReference(), EmbeddedFontUsage()) }
                .let { FieldFace(it.ref, StandardFont.Helvetica, FieldFont(font, it.usage)) }
        }
        if (!texts.all(PdfText::drawable)) return null
        return appearanceFont(da).let { (ref, metrics) -> FieldFace(ref, metrics) }
    }

    /** An embedded font of the editor: the number it has from the start, and the glyphs drawn in it so far. */
    private class EmbeddedUse(val ref: PdfReference, val usage: EmbeddedFontUsage) {
        var written = -1
    }

    private val embeddedFonts = LinkedHashMap<EmbeddedFont, EmbeddedUse>()

    /** Stages the fonts of [embeddedFonts] with the glyphs that the appearances use. A save calls it first. */
    private fun stageEmbeddedFonts() {
        for ((font, use) in embeddedFonts) {
            if (use.written == use.usage.usedGids.size) continue
            FontEmbedder.embed(font, use.usage, { allocateReference().objectNumber }, use.ref.objectNumber) { n, obj -> updateObject(PdfReference(n, 0), obj) }
            use.written = use.usage.usedGids.size
        }
    }

    /**
     * Stores [entries] on the field and gives each of [widgets] an appearance [draw]s for its own
     * `/Rect`. ISO 32000-1, 12.7.3.1: a field shown in several places has a widget for each place,
     * and all of them show its value, so the editor redraws every one before it clears
     * `/NeedAppearances` (#702). A merged field and widget takes both in one dictionary.
     */
    private fun writeFieldValue(
        field: PdfFormField,
        fieldRef: PdfReference,
        widgets: List<Pair<PdfReference, PdfDictionary>>,
        entries: Map<String, PdfObject?>,
        draw: WidgetDrawing?,
    ) {
        fun withEntries(dict: PdfDictionary) = LinkedHashMap(dict.map).apply {
            for ((key, value) in entries) if (value == null) remove(key) else put(key, value)
        }
        var merged = false
        for ((ref, widget) in widgets) {
            val rect = rectOf(widget)
            val d = if (ref == fieldRef) withEntries(field.fieldDict).also { merged = true } else LinkedHashMap(widget.map)
            if (draw == null) d.remove("AP")
            else if (rect != null) d["AP"] = PdfDictionary(linkedMapOf("N" to addObject(draw(abs(rect[2] - rect[0]), abs(rect[3] - rect[1]), widget)) as PdfObject))
            if (d != widget.map) updateObject(ref, PdfDictionary(d))
        }
        if (!merged) updateObject(fieldRef, PdfDictionary(withEntries(field.fieldDict)))
    }

    /** The fields and widgets whose appearances this editor saw to, and those whose value no font at hand could draw. */
    private val drawnFields = HashSet<Long>()
    internal val undrawnFields = HashSet<Long>()
    private var othersDrawn = false

    /**
     * Sets `/NeedAppearances` after the value of [field] was stored. It tells a reader whether to make the
     * appearances of all the fields (ISO 32000-1, 12.7.2, Table 218), so it goes to false only when every
     * field has a current one. A form that came with true can hold old appearances, so the first value that
     * the editor stores draws the other fields too, from their own values (#1093).
     */
    private fun valueWritten(field: PdfFormField, drawn: Boolean) {
        dropXfa()
        fun mark(field: PdfFormField, drawn: Boolean) {
            val numbers = (buttonWidgets(field).map { it.first } + listOfNotNull(field.fieldReference)).map { it.objectNumber }
            drawnFields += numbers
            if (drawn) undrawnFields -= numbers.toSet() else undrawnFields += numbers
        }
        mark(field, drawn)
        val asked = needsAppearances
        // The editor's own flag says nothing about the other fields.
        if (asked && !othersDrawn && runCatching { base.acroForm?.needAppearances == true }.getOrDefault(false)) {
            othersDrawn = true
            for (other in base.formFields) {
                val ref = other.fieldReference ?: continue
                // What the editor changed itself, as a redaction does, no longer has the value of the file.
                if (ref.objectNumber in drawnFields || ref.objectNumber in staged || other.widgets.any { it.reference?.objectNumber in staged }) continue
                mark(other, runCatching { redraw(other, ref) }.getOrDefault(true))
            }
        }
        if (undrawnFields.isEmpty()) clearNeedAppearances() else if (!asked) changeForm { it["NeedAppearances"] = PdfBoolean(true) }
    }

    /** Draws the value that [field] has, and returns false when no font at hand has its letters. */
    private fun redraw(field: PdfFormField, ref: PdfReference): Boolean {
        val widgets = buttonWidgets(field)
        when (field.type) {
            PdfFormField.FieldType.Text -> {
                if (field.isRichText && field.fieldDict["RV"] != null) {
                    writeFieldValue(field, ref, widgets, emptyMap()) { w, h, widget ->
                        FieldAppearance.synthesize(widget, w, h, base, acroFormDict()) ?: PdfStreams.flate(ByteArray(0), emptyMap())
                    }
                    return true
                }
                val draw = textDrawing(field, field.value ?: "", null) ?: return false
                writeFieldValue(field, ref, widgets, emptyMap(), draw)
            }
            PdfFormField.FieldType.Choice -> {
                val draw = choiceDrawing(field, field.choiceSelection, null) ?: return false
                writeFieldValue(field, ref, widgets, emptyMap(), draw)
            }
            // The state that /V names shows, and a state without an appearance gets one. A push button has no value.
            PdfFormField.FieldType.Button -> if ((field.flags and (1 shl 16)) == 0) field.value?.takeIf { it.isNotEmpty() }?.let { storeButtonValue(field, it) }
            else -> {}
        }
        return true
    }

    /** [value] as the XHTML body of a rich text value, one paragraph a line, with no style of its own. */
    private fun richBodyOf(value: String): String {
        fun escape(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val paragraphs = value.split("\r\n", "\r", "\n").joinToString("") { "<p>${escape(it)}</p>" }
        return """<?xml version="1.0"?><body xmlns="http://www.w3.org/1999/xhtml" xmlns:xfa="http://www.xfa.org/schema/xfa-data/1.0/" """ +
            """xfa:APIVersion="Acroform:2.7.0.0" xfa:spec="2.1">$paragraphs</body>"""
    }

    /**
     * Set a button field (`/Btn`) to a named export value, the mechanism behind
     * checkboxes and radio groups. [exportValue] is the on-state name of a widget,
     * or, for a field with `/Opt`, one of [PdfFormField.options], which selects the
     * kid at its index. The field's `/V` becomes that on-state name; every widget's
     * `/AS` is set to it when the widget defines it as an appearance state, or to
     * `/Off` otherwise (so sibling radios in the group are cleared). Pass `"Off"`
     * to clear the field. A value that names no state throws
     * [IllegalArgumentException].
     *
     * A widget that ships no appearance for the state gets one drawn for it,
     * from its own `/MK` colours, so a ticked box actually looks ticked.
     */
    public fun setButtonValue(field: PdfFormField, exportValue: String) {
        require(field.type == PdfFormField.FieldType.Button) {
            "setButtonValue supports button (/Btn) fields only, not ${field.type}"
        }
        storeButtonValue(field, exportValue)
        valueWritten(field, drawn = true)
    }

    private fun storeButtonValue(field: PdfFormField, exportValue: String) {
        val fieldRef = field.fieldReference
            ?: throw IllegalArgumentException("Field '${field.fullyQualifiedName}' has no indirect reference")

        // Stage per-object overrides, merging so a merged field+widget gets both
        // /V and /AS in one updated dictionary.
        val pending = LinkedHashMap<Long, Pair<PdfReference, LinkedHashMap<String, PdfObject>>>()
        fun put(ref: PdfReference, baseDict: PdfDictionary, key: String, value: PdfObject) {
            val e = pending.getOrPut(ref.objectNumber) { ref to LinkedHashMap(baseDict.map) }
            e.second[key] = value
        }

        // /Ff bit 16: the button is a radio, so its widgets draw round.
        val radio = (field.flags and (1 shl 15)) != 0
        val widgets = buttonWidgets(field)
        // ISO 32000-1, 12.7.4.2.1 and Table 227: with /Opt, the on-state names may be each kid's
        // index in /Kids, and /Opt holds the export values. Without /Opt or a state of its own
        // there is no way to tell which radio owns which value, so a lone widget owns the name
        // that the caller asked for, and the others keep the appearances the file shipped.
        val optNames = field.fieldDict.getArray("Opt", base)?.map {
            (it.resolve(base) as? PdfString)?.asText()
        }
        val onNames = widgets.mapIndexed { i, (_, wdict) ->
            appearanceStateNames(wdict).firstOrNull { it != "Off" }
                ?: if (optNames != null) i.toString() else if (widgets.size == 1) exportValue else null
        }
        // The on state that /V and /AS take: a widget's own state name, or the one of the kid that
        // /Opt puts the export value at (12.7.4.2.3; #695).
        val target = when {
            exportValue == "Off" -> "Off"
            exportValue in onNames -> exportValue
            optNames != null && exportValue in optNames -> onNames.getOrNull(optNames.indexOf(exportValue))
            else -> null
        } ?: throw IllegalArgumentException(
            "'$exportValue' is no state or /Opt value of button field '${field.fullyQualifiedName}'",
        )
        put(fieldRef, field.fieldDict, "V", PdfName(target))
        for ((i, entry) in widgets.withIndex()) {
            val (wref, wdict) = entry
            var states = appearanceStateNames(wdict)
            val ownName = onNames[i]
            // A synthesized appearance is keyed by the same name that /V and /AS use.
            if (states.isEmpty() && ownName != null && ownName != "Off") {
                toggleAppearance(wdict, ownName, radio)?.let { ap ->
                    put(wref, wdict, "AP", ap)
                    states = setOf(ownName, "Off")
                }
            }
            val asName = if (target in states) target else "Off"
            put(wref, wdict, "AS", PdfName(asName))
        }
        for ((_, e) in pending) updateObject(e.first, PdfDictionary(e.second))
    }

    /**
     * Check or uncheck a checkbox field. The "on" state name is taken from the
     * widget's `/AP /N` keys (the non-`Off` one, e.g. `/Yes`), so the value
     * matches whatever the document author defined.
     */
    public fun setCheckbox(field: PdfFormField, checked: Boolean) {
        val on = checkboxOnState(field) ?: "On"
        setButtonValue(field, if (checked) on else "Off")
    }

    /**
     * Set a choice field (`/Ch`: combo box or list box) to [value]. Sets `/V`,
     * sets `/I` (selected index) when the value is found in `/Opt`, and
     * regenerates the widget appearance so the selection is visible.
     */
    public fun setChoiceValue(field: PdfFormField, value: String): Unit = setChoiceValue(field, value, null)

    /** [setChoiceValue] in a [font] of the app, as [setTextFieldValue] takes one (#1092). */
    public fun setChoiceValue(field: PdfFormField, value: String, font: PdfTextFont?): Unit = setChoiceValues(field, listOf(value), font)

    /**
     * Sets a choice field to [selection], such as [PdfFormState.choiceSelection] gives, with all the
     * options of a list box that the reader chose (#1109): `/V` their export values, an array when there are
     * several, and `/I` their indices (ISO 32000-1, 12.7.4.4, Table 231). An empty selection takes both out.
     * Throws [IllegalArgumentException] for a selection that the field cannot hold, as
     * [PdfFormField.validateChoiceSelection] says.
     */
    public fun setChoiceSelection(field: PdfFormField, selection: io.github.yuroyami.kitepdf.PdfChoiceSelection, font: PdfTextFont? = null) {
        require(field.type == PdfFormField.FieldType.Choice) { "setChoiceSelection supports choice (/Ch) fields only, not ${field.type}" }
        val valid = requireNotNull(field.validateChoiceSelection(selection)) { "Field '${field.fullyQualifiedName}' cannot hold that selection" }
        val exports = field.choiceOptions.filter { it.index in valid.indices }.map { it.exportValue }
        storeChoice(field, valid, valid.freeText?.let(::listOf) ?: exports, font)
    }

    /** Sets a choice field to [values], one or more: each the export value or the text of an option, or any other string. */
    private fun setChoiceValues(field: PdfFormField, values: List<String>, font: PdfTextFont?) {
        require(field.type == PdfFormField.FieldType.Choice) {
            "setChoiceValue supports choice (/Ch) fields only, not ${field.type}"
        }
        val selection = values.singleOrNull()?.let { field.choiceSelectionForValue(it) } ?: io.github.yuroyami.kitepdf.PdfChoiceSelection(
            values.map { optionIndex(field, it) }.filter { it >= 0 }.distinct().sorted(),
            unresolvedValues = values.filter { optionIndex(field, it) < 0 },
        )
        storeChoice(field, selection, values, font)
    }

    private fun storeChoice(field: PdfFormField, selection: io.github.yuroyami.kitepdf.PdfChoiceSelection, values: List<String>, font: PdfTextFont?) {
        val fieldRef = field.fieldReference
            ?: throw IllegalArgumentException("Field '${field.fullyQualifiedName}' has no indirect reference")
        val strings = values.map { PdfString(PdfText.encodeTextString(it)) }
        val entries = linkedMapOf<String, PdfObject?>(
            "V" to when (strings.size) {
                0 -> null
                1 -> strings[0]
                else -> io.github.yuroyami.kitepdf.core.parser.PdfArray(strings)
            },
            // An index that the file had goes, since it names the options that were selected before.
            "I" to selection.indices.takeIf { it.isNotEmpty() }?.let { all -> io.github.yuroyami.kitepdf.core.parser.PdfArray(all.map { PdfInt(it.toLong()) }) },
        )
        val draw = choiceDrawing(field, selection, font)
        writeFieldValue(field, fieldRef, buttonWidgets(field), entries, draw)
        valueWritten(field, drawn = draw != null)
    }

    /** What draws [selection] in a widget of the choice field [field], or null when no font at hand has its letters. */
    private fun choiceDrawing(field: PdfFormField, selection: io.github.yuroyami.kitepdf.PdfChoiceSelection, font: PdfTextFont?): WidgetDrawing? {
        // ISO 32000-1, 12.7.4.4: /V holds the export value, but the widget shows the option's text,
        // and a list box shows its rows with the selected ones highlighted (#700).
        val label = selection.freeText ?: field.choiceOptions.firstOrNull { it.index in selection.indices }?.label
            ?: selection.unresolvedValues.firstOrNull() ?: ""
        val da = FieldAppearance.parseDA(field.defaultAppearance)
        val face = faceOf(da, font, if (field.isCombo) listOf(label) else field.choiceOptions.map { it.label } + selection.unresolvedValues) ?: return null
        return { w, h, widget ->
            val rows = if (field.isCombo) null else io.github.yuroyami.kitepdf.render.ChoiceAppearance.build(
                field, selection, widget, w, h, base, acroFormDict(), face.custom, face.ref.takeIf { face.custom != null },
            )
            rows ?: FieldAppearance.build(label, w, h, da, face.ref, metrics = face.metrics, look = FieldAppearance.lookOf(widget, base, field.flags, null), custom = face.custom)
        }
    }

    /**
     * An `/AP` dictionary with both states drawn for a toggle widget, or null
     * when the widget has no rectangle to draw in.
     */
    private fun toggleAppearance(widget: PdfDictionary, onState: String, radio: Boolean): PdfDictionary? {
        val rect = rectOf(widget) ?: return null
        val w = abs(rect[2] - rect[0])
        val h = abs(rect[3] - rect[1])
        if (w <= 0.0 || h <= 0.0) return null
        val mk = widget.getDict("MK", base)
        val background = FieldAppearance.colorOps(mk?.getArray("BG", base), stroking = false)
        val border = FieldAppearance.colorOps(mk?.getArray("BC", base), stroking = true)
        val borderWidth = (widget.getDict("BS", base)?.get("W")?.resolve(base)).let {
            (it as? PdfReal)?.value ?: (it as? PdfInt)?.value?.toDouble() ?: 1.0
        }
        // /MK /CA names the mark; a radio's default is the filled circle.
        val mark = (mk?.get("CA")?.resolve(base) as? PdfString)?.asText()?.firstOrNull()
            ?: if (radio) 'l' else '4'
        val da = FieldAppearance.parseDA(acroFormDefaultAppearance())
        val zapf = addObject(
            PdfDictionary(
                linkedMapOf(
                    "Type" to PdfName("Font"),
                    "Subtype" to PdfName("Type1"),
                    "BaseFont" to PdfName("ZapfDingbats"),
                ),
            ),
        )
        fun state(on: Boolean) = addObject(
            FieldAppearance.buildToggle(
                w, h, on, radio, mark, background, border, borderWidth, da.colorOps, zapf,
                rotation = FieldAppearance.rotationOf(mk, base),
            ),
        ) as PdfObject
        return PdfDictionary(
            linkedMapOf(
                "N" to PdfDictionary(linkedMapOf(onState to state(true), "Off" to state(false))),
            ),
        )
    }

    /** A widget's `/Rect` as [x0, y0, x1, y1], or null. */
    private fun rectOf(widget: PdfDictionary): DoubleArray? {
        val arr = widget.getArray("Rect", base) ?: return null
        if (arr.size < 4) return null
        val v = DoubleArray(4) { i ->
            when (val o = arr.getOrNull(i)?.resolve(base)) {
                is PdfReal -> o.value
                is PdfInt -> o.value.toDouble()
                else -> return null
            }
        }
        return v
    }

    /** The font a field appearance draws in, as an indirect object, and the metrics it is measured with. */
    private fun appearanceFont(da: FieldAppearance.DefaultAppearance): Pair<PdfReference, StandardFont> {
        val font = FieldAppearance.fontOf(da.fontName, acroFormDict(), effective)
        (font.resource as? PdfReference)?.let { return it to font.metrics }
        return standardFontRefs.getOrPut(font.metrics) { addObject(font.resource) } to font.metrics
    }

    /** The standard fonts that the appearances of this editor share. */
    private val standardFontRefs = LinkedHashMap<StandardFont, PdfReference>()

    private fun acroFormDict(): PdfDictionary? {
        val rootRef = (trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference ?: return null
        val catalog = effectiveObject(rootRef.objectNumber) as? PdfDictionary ?: return null
        val acroRef = catalog["AcroForm"] as? PdfReference
        return (if (acroRef != null) effectiveObject(acroRef.objectNumber) else catalog["AcroForm"]) as? PdfDictionary
    }

    /** The form-wide `/DA`, which is where a mark's colour usually comes from. */
    private fun acroFormDefaultAppearance(): String? {
        val rootRef = (trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference ?: return null
        val catalog = effectiveObject(rootRef.objectNumber) as? PdfDictionary ?: return null
        val acroRef = catalog["AcroForm"] as? PdfReference
        val acro = (if (acroRef != null) effectiveObject(acroRef.objectNumber) else catalog["AcroForm"])
            as? PdfDictionary ?: return null
        return (acro["DA"]?.resolve(base) as? PdfString)?.asText()
    }

    /** Widget annotations of a button field: its /Kids, or the merged field itself. */
    private fun buttonWidgets(field: PdfFormField): List<Pair<PdfReference, PdfDictionary>> {
        val kids = field.fieldDict.getArray("Kids", base)
        if (kids != null && kids.isNotEmpty()) {
            return kids.mapNotNull { k ->
                val r = k as? PdfReference ?: return@mapNotNull null
                val d = base.resolve(r) as? PdfDictionary ?: return@mapNotNull null
                r to d
            }
        }
        val ref = field.widgetReference ?: field.fieldReference ?: return emptyList()
        return listOf(ref to field.widgetDict)
    }

    /** The appearance-state names declared under a widget's /AP /N. */
    private fun appearanceStateNames(widget: PdfDictionary): Set<String> {
        val n = widget.getDict("AP", base)?.get("N")?.resolve(base) as? PdfDictionary ?: return emptySet()
        return n.keys
    }

    /** The checkbox "on" state, the first non-Off /AP /N appearance name. */
    private fun checkboxOnState(field: PdfFormField): String? {
        for ((_, w) in buttonWidgets(field)) {
            appearanceStateNames(w).firstOrNull { it != "Off" }?.let { return it }
        }
        return null
    }

    /** Index of [value] within the field's /Opt array, or -1. /Opt entries may be
     *  strings or [export, display] pairs. */
    private fun optionIndex(field: PdfFormField, value: String): Int {
        val opt = field.fieldDict.getArray("Opt", base) ?: return -1
        opt.forEachIndexed { i, entry ->
            val text = when (val e = entry.resolve(base)) {
                is PdfString -> e.asText()
                is io.github.yuroyami.kitepdf.core.parser.PdfArray ->
                    (e.getOrNull(0)?.resolve(base) as? PdfString)?.asText() ?: (e.getOrNull(1)?.resolve(base) as? PdfString)?.asText()
                else -> null
            }
            if (text == value) return i
        }
        return -1
    }

    /**
     * If the AcroForm has `/NeedAppearances true`, flip it false so our `/AP`
     * is used. Reads the staged-or-base view (an earlier edit may have staged
     * the form), and accepts an `/AcroForm` written straight into the catalog.
     */
    private fun clearNeedAppearances() {
        val rootRef = (trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference ?: return
        val catalog = effectiveObject(rootRef.objectNumber) as? PdfDictionary ?: return
        val acroRef = catalog["AcroForm"] as? PdfReference
        val acro = (if (acroRef != null) effectiveObject(acroRef.objectNumber) else catalog["AcroForm"])
            as? PdfDictionary ?: return
        if (acro.getBoolean("NeedAppearances", base) != true) return
        val cleared = withEntry(acro, "NeedAppearances", PdfBoolean(false))
        if (acroRef != null) {
            updateObject(acroRef, cleared)
        } else {
            updateObject(rootRef, withEntry(catalog, "AcroForm", cleared))
        }
    }

    /* ─── Page operations ────────────────────────────────────────────────── */

    /** Tracked page order, seeded from the base document on first structural op. */
    private var pageOrderState: MutableList<PdfReference>? = null

    /**
     * The reference in the page order that stands for each page of the opened document. Each is an
     * object of its own, so two places that name one page (ISO 32000-1, 7.7.3) stay apart by identity
     * after other pages went (#1159).
     */
    private val originalPlaces: List<PdfReference?> by lazy {
        base.pages.map { page -> page.reference?.let { PdfReference(it.objectNumber, it.generation) } }
    }

    private fun currentOrder(): MutableList<PdfReference> =
        pageOrderState ?: originalPlaces.filterNotNullTo(ArrayList()).also { pageOrderState = it }

    /**
     * Set the page `/Rotate` (clockwise, must be a multiple of 90). Normalised to
     * 0/90/180/270.
     */
    public fun rotatePage(page: PdfPage, degrees: Int): Unit = rotatePage(pageReference(page), degrees)

    /** The same for the page [page] names, such as one that [appendPage] or [graftPage] made (#1096). */
    public fun rotatePage(page: PdfReference, degrees: Int) {
        require(degrees % 90 == 0) { "Rotation must be a multiple of 90, got $degrees" }
        val ref = page
        val norm = ((degrees % 360) + 360) % 360
        updateObject(ref, withEntry(effectivePageDict(ref), "Rotate", PdfInt(norm.toLong())))
    }

    /**
     * Replace the document's page order with exactly [orderedPageRefs]. Rebuilds a
     * single flat `/Pages` node (kids + /Count), re-parents every page to it, and
     * keeps the catalog pointing at it. This is the engine behind delete, reorder,
     * insert and merge: omit a ref to delete, permute to reorder, append a grafted
     * ref to insert. Pages no longer referenced are dropped by [saveRewritten].
     */
    public fun setPageOrder(orderedPageRefs: List<PdfReference>) {
        require(orderedPageRefs.isNotEmpty()) { "A document must have at least one page" }
        changePageOrder { order ->
            order.clear()
            // The n-th mention of a page is its n-th place in the document.
            val places = originalPlaces.filterNotNull().groupBy { it }.mapValues { it.value.iterator() }
            orderedPageRefs.mapTo(order) { ref -> places[ref]?.takeIf { it.hasNext() }?.next() ?: ref }
        }
    }

    /**
     * Applies [change] to a copy of the tracked page order and keeps it only when it leaves a page
     * and the catalog's /Pages can be rebuilt, so a call that throws leaves the editor as it was.
     * The tracked order used to change first, and a refused removal of the last page lost that page
     * at the next page operation (#736).
     */
    private inline fun changePageOrder(change: (MutableList<PdfReference>) -> Unit) {
        val before = currentOrder().toList()
        val next = before.toMutableList()
        change(next)
        require(next.isNotEmpty()) { "Cannot remove the last page" }
        base.catalog.getRef("Pages")
            ?: throw IllegalStateException("Catalog /Pages is not an indirect reference; cannot reorganise pages")
        pageOrderState = next
        applyPageOrder()
        movePageLabels(before, next)
        grafter.sync(next.mapTo(HashSet()) { it.objectNumber })
    }

    /** Remove [page] from the document. */
    public fun removePage(page: PdfPage) {
        val target = page.reference?.objectNumber
            ?: throw IllegalArgumentException("Page ${page.index} has no indirect reference")
        // The page tree may name one page more than once (ISO 32000-1, 7.7.3), and only the place of
        // this one goes (#1159). Without it, a mention that is no place of the document goes, such as
        // one that [insertPageAt] added.
        val own = originalPlaces.getOrNull(page.index)
        changePageOrder { order ->
            var at = order.indexOfFirst { it === own }
            if (at < 0) at = order.indexOfLast { ref -> ref.objectNumber == target && originalPlaces.none { it === ref } }
            if (at >= 0) order.removeAt(at)
        }
    }

    /** Append a page deep-copied from [source] (see [graftPage]); returns its new ref. */
    public fun appendPage(source: PdfDocument, sourceIndex: Int): PdfReference {
        val ref = graftPage(source, sourceIndex)
        changePageOrder { it.add(ref) }
        return ref
    }

    /** Insert a (grafted) page reference at zero-based [position]. */
    public fun insertPageAt(position: Int, pageRef: PdfReference) {
        changePageOrder { order -> order.add(position.coerceIn(0, order.size), pageRef) }
    }

    /**
     * Appends every page of [source] to this document, as [graftPage] copies each. A link between two
     * of its pages leads to the copy of that page, and its bookmarks go after the ones of this document.
     */
    public fun mergeDocument(source: PdfDocument): Unit = mergeDocument(source, null)

    /**
     * [mergeDocument] with the bookmarks of [source] below one new bookmark [bookmark], which goes to its
     * first page. With null they go after the bookmarks of this document, at the top level.
     */
    public fun mergeDocument(source: PdfDocument, bookmark: String?) {
        val refs = grafter.graft(source, source.pages.indices.toList(), outline = true, outlineTitle = bookmark)
        changePageOrder { it.addAll(refs) }
    }

    /** Rebuild the flat `/Pages` node + re-parent from the tracked order. */
    private fun applyPageOrder() {
        val order = currentOrder()
        val pagesRef = base.catalog.getRef("Pages")
            ?: throw IllegalStateException("Catalog /Pages is not an indirect reference; cannot reorganise pages")
        updateObject(
            pagesRef,
            PdfDictionary(linkedMapOf(
                "Type" to PdfName("Pages"),
                "Kids" to io.github.yuroyami.kitepdf.core.parser.PdfArray(order.toList()),
                "Count" to PdfInt(order.size.toLong()),
            )),
        )
        // Flattening to one /Pages node can strip attributes a leaf page inherited
        // from an intermediate node, so bake the resolved MediaBox/Resources/Rotate
        // onto each base page that doesn't carry its own, with /CropBox, the fourth inheritable entry.
        val baseByNum = base.pages.mapNotNull { p -> p.reference?.let { it.objectNumber to p } }.toMap()
        for (pref in order) {
            val pd = effectiveObject(pref.objectNumber) as? PdfDictionary ?: continue
            val m = LinkedHashMap(pd.map)
            m["Parent"] = pagesRef
            baseByNum[pref.objectNumber]?.let { bp ->
                if ("MediaBox" !in m) m["MediaBox"] = rectToArray(bp.mediaBox)
                // /CropBox inherits too (ISO 32000-1, 7.7.3.4, Table 30; #685).
                if ("CropBox" !in m && bp.cropBox != bp.mediaBox) m["CropBox"] = rectToArray(bp.cropBox)
                if ("Resources" !in m) bp.resources?.let { r -> m["Resources"] = r }
                if ("Rotate" !in m && bp.rotation != 0) m["Rotate"] = PdfInt(bp.rotation.toLong())
            }
            updateObject(pref, PdfDictionary(m))
        }
    }

    /**
     * Copies one page of [source], with everything it draws or shows, under fresh object numbers and
     * returns the reference of the copy. [insertPageAt] puts it into the document. Mirrors MuPDF's
     * `pdf_graft_page`.
     *
     * - Fonts, images and other resources go in once for each source document, however many of its
     *   pages this editor copies. Each copy of a page has annotations of its own.
     * - A link or an action that goes to another page of the source, by reference or by name, loses
     *   its destination. [mergeDocument] keeps the links between the pages it copies.
     * - The form fields of the page join `/AcroForm` while the page is in the document, with the
     *   default appearance and the fonts of the form they came from. A top-level name that the target
     *   uses already gets a number at its end, such as `name_2`, because two fields of one name would
     *   share a value (ISO 32000-1, 12.7.3.2).
     * - The layers of the page keep the state that the source gives them (8.11.4).
     * - The copy is not tagged: the structure tree of the source stays behind (14.7).
     */
    public fun graftPage(source: PdfDocument, sourceIndex: Int): PdfReference = grafter.graft(source, listOf(sourceIndex)).single()

    private val grafter by lazy(LazyThreadSafetyMode.NONE) { PageGrafter(this) }

    /** Rewrites `/AcroForm`, or makes one, wherever it is stored. */
    internal fun changeForm(change: (LinkedHashMap<String, PdfObject>) -> Unit) = changeCatalogDict("AcroForm", change)

    /** Sets the entry [key] of the catalog. */
    internal fun setCatalogEntry(key: String, value: PdfObject): Unit =
        updateObject(catalogRef(), PdfDictionary(currentCatalog().also { it[key] = value }))

    /** Rewrites the dictionary [key] of the catalog, or makes one, wherever it is stored. */
    internal fun changeCatalogDict(key: String, change: (LinkedHashMap<String, PdfObject>) -> Unit) {
        val catalog = currentCatalog()
        val ref = catalog[key] as? PdfReference
        val dict = LinkedHashMap((catalog[key]?.resolve(effective) as? PdfDictionary)?.map ?: emptyMap())
        change(dict)
        if (ref != null) { updateObject(ref, PdfDictionary(dict)); return }
        catalog[key] = PdfDictionary(dict)
        updateObject(catalogRef(), PdfDictionary(catalog))
    }

    /** Puts [items] after the last top-level bookmark (ISO 32000-1, 12.3.3), or makes the outline. */
    internal fun appendOutline(items: List<PageGrafter.Bookmark>) {
        val catalog = currentCatalog()
        val old = (catalog["Outlines"]?.resolve(effective) as? PdfDictionary)?.map ?: emptyMap()
        val root = catalog["Outlines"] as? PdfReference ?: allocateReference()
        // The last item by /Next, since a damaged /Last would lose the new ones.
        var last: PdfReference? = null
        val seen = HashSet<Long>()
        var at = old["First"] as? PdfReference
        while (at != null && seen.add(at.objectNumber)) {
            val item = effectiveObject(at.objectNumber) as? PdfDictionary ?: break
            if (item["Parent"] != root) updateObject(at, withEntry(item, "Parent", root))
            last = at
            at = item["Next"] as? PdfReference
        }
        fun write(level: List<PageGrafter.Bookmark>, parent: PdfReference, before: PdfReference?): List<PdfReference> {
            val refs = level.map { allocateReference() }
            for ((i, item) in level.withIndex()) {
                val dict = LinkedHashMap(item.entries.map)
                dict["Parent"] = parent
                (refs.getOrNull(i - 1) ?: before)?.let { dict["Prev"] = it }
                refs.getOrNull(i + 1)?.let { dict["Next"] = it }
                if (item.children.isNotEmpty()) {
                    val below = write(item.children, refs[i], null)
                    dict["First"] = below.first()
                    dict["Last"] = below.last()
                    dict["Count"] = PdfInt(if (item.open) item.shown.toLong() else -item.shown.toLong())
                }
                updateObject(refs[i], PdfDictionary(dict))
            }
            return refs
        }
        val added = write(items, root, last)
        last?.let { updateObject(it, withEntry(effectiveObject(it.objectNumber) as PdfDictionary, "Next", added.first())) }
        val dict = LinkedHashMap(old)
        dict["Type"] = PdfName("Outlines")
        if (last == null) { dict["First"] = added.first(); dict.remove("Count") }
        dict["Last"] = added.last()
        val more = items.sumOf { 1 + if (it.open) it.shown else 0 }
        dict["Count"] = PdfInt((PdfDictionary(dict).getInt("Count") ?: 0L).coerceAtLeast(0L) + more)
        updateObject(root, PdfDictionary(dict))
        catalog["Outlines"] = root
        updateObject(catalogRef(), PdfDictionary(catalog))
    }

    /** The label of each page that an edit took out, for one that puts it back. */
    private val removedLabels = HashMap<PdfReference, PageLabelRange>()

    /**
     * Moves the page labels with their pages (ISO 32000-1, 12.4.2; #1105), from the page order
     * [before] to [after]: a page keeps the label it had, and one of another document takes the label
     * of its source, or none. MuPDF does the same in `pdf_adjust_page_labels`.
     */
    private fun movePageLabels(before: List<PdfReference>, after: List<PdfReference>) {
        val catalog = currentCatalog()
        val labels = catalog["PageLabels"]?.resolve(effective) as? PdfDictionary ?: return
        val tree = PageLabelTree.parse(labels, effective)
        val places = HashMap<PdfReference, ArrayDeque<Int>>()
        for ((i, ref) in before.withIndex()) places.getOrPut(ref) { ArrayDeque() }.addLast(i)
        val ranges = ArrayList<PageLabelRange>()
        for ((i, ref) in after.withIndex()) {
            // A page that has several places keeps the label of its own one.
            val was = places[ref]?.let { left -> left.indexOfFirst { before[it] === ref }.let { if (it >= 0) left.removeAt(it) else left.removeFirstOrNull() } }
            val label = (if (was != null) tree.rangeAt(was) else removedLabels[ref] ?: grafter.labelOf(ref.objectNumber)) ?: PageLabelRange(i, null, "", 1)
            if (ranges.lastOrNull()?.let { it.continuesIn(label, i - it.firstPageIndex) } != true) ranges += label.copy(firstPageIndex = i)
        }
        for ((page, left) in places) left.firstOrNull()?.let(tree::rangeAt)?.let { removedLabels[page] = it }
        val ref = catalog["PageLabels"] as? PdfReference ?: allocateReference()
        updateObject(ref, PdfDictionary(linkedMapOf("Nums" to io.github.yuroyami.kitepdf.core.parser.PdfArray(ranges.flatMap { range ->
            val dict = LinkedHashMap<String, PdfObject>()
            range.style?.let { dict["S"] = PdfName(it.code) }
            if (range.prefix.isNotEmpty()) dict["P"] = text(range.prefix)
            if (range.style != null && range.start != 1) dict["St"] = PdfInt(range.start.toLong())
            listOf(PdfInt(range.firstPageIndex.toLong()), PdfDictionary(dict))
        }))))
        catalog["PageLabels"] = ref
        updateObject(catalogRef(), PdfDictionary(catalog))
    }

    internal fun rectToArray(r: KiteRectangle): io.github.yuroyami.kitepdf.core.parser.PdfArray =
        io.github.yuroyami.kitepdf.core.parser.PdfArray(listOf(
            io.github.yuroyami.kitepdf.core.parser.PdfReal(r.left),
            io.github.yuroyami.kitepdf.core.parser.PdfReal(r.bottom),
            io.github.yuroyami.kitepdf.core.parser.PdfReal(r.right),
            io.github.yuroyami.kitepdf.core.parser.PdfReal(r.top),
        ))

    /** The pages of the document as it was opened, by object number. A page that this editor added has its own resources. */
    private val basePages: Map<Long, PdfPage> by lazy {
        base.pages.mapNotNull { p -> p.reference?.let { it.objectNumber to p } }.toMap()
    }

    /** Whether the form asks a reader for new appearances (12.7.2). */
    private val needsAppearances: Boolean get() = acroFormDict()?.getBoolean("NeedAppearances", effective) == true

    /** Effective (staged-or-base) page dictionary for [ref]. */
    private fun effectivePageDict(ref: PdfReference): PdfDictionary =
        effectiveObject(ref.objectNumber) as? PdfDictionary
            ?: throw IllegalArgumentException("Page ${ref.objectNumber} did not resolve to a dictionary")

    /**
     * Decoded page content as it stands AFTER any staged edit, so a second edit
     * composes with the first instead of replacing it.
     *
     * Shares [io.github.yuroyami.kitepdf.PageContents] with
     * [PdfPage.contentBytes]; only the resolve step differs (staged-or-base
     * here, the base document there).
     */
    private fun effectiveContentBytes(ref: PdfReference): ByteArray =
        io.github.yuroyami.kitepdf.PageContents.concatenated(effectivePageDict(ref)["Contents"]) {
            effectiveObject(it.objectNumber)
        } ?: ByteArray(0)

    /**
     * Resource dictionary as it stands after any staged edit. A staged page dict
     * always carries its own `/Resources`; an untouched page may inherit them
     * from an ancestor `/Pages` node, which [PdfPage.resources] already walks.
     */
    internal fun effectiveResources(ref: PdfReference): PdfDictionary? =
        when (val resources = effectivePageDict(ref)["Resources"]) {
            is PdfDictionary -> resources
            // A reference that fails to resolve to a dictionary returns null here,
            // it does not fall back to inheritance like the absent-key case below;
            // every call site already null-checks this result.
            is PdfReference -> effectiveObject(resources.objectNumber) as? PdfDictionary
            else -> basePages[ref.objectNumber]?.resources
        }

    /* ─── Redaction ──────────────────────────────────────────────────────── */

    /**
     * Takes the images [dropped] out of the resource dictionaries that [pageRef] (whose dictionary
     * before the rewrite was [pageDict]) shared or inherited: its own indirect `/Resources` and the
     * `/Resources` of its `/Pages` ancestors (ISO 32000-1, 7.7.3.4), once no other page draws them,
     * so the rewrite does not keep image data that nothing draws (#1010). A page that names one of
     * them and holds a form XObject or a pattern, which could draw it unnamed in its content,
     * counts as drawing it.
     */
    private fun unnameUndrawnXObjects(pageRef: PdfReference, pageDict: PdfDictionary, dropped: Set<PdfReference>) {
        if (dropped.isEmpty()) return
        val stillDrawn = HashSet<PdfReference>()
        // The pages of the file, the ones that this editor added, and copies that no place names yet.
        val others = originalPlaces.filterNotNull().map { it.objectNumber } + currentOrder().map { it.objectNumber } + grafter.copiedPages
        for (number in others.toSet()) {
            val otherRef = PdfReference(number, 0)
            if (number == pageRef.objectNumber) continue
            val res = runCatching { effectiveResources(otherRef) }.getOrNull() ?: continue
            val xobjects = runCatching { res.getDict("XObject", effective) }.getOrNull() ?: continue
            val named = xobjects.map.filterValues { it is PdfReference && it in dropped }
            if (named.isEmpty()) continue
            val indirect = xobjects.map.values.any { v ->
                (runCatching { v.resolve(effective) }.getOrNull() as? PdfStream)?.dict?.getName("Subtype") == "Form"
            } || runCatching { res.getDict("Pattern", effective) }.getOrNull()?.map?.isNotEmpty() == true
            val drawn = if (indirect) named.keys else {
                val ops = runCatching { ContentStreamParser.parse(effectiveContentBytes(otherRef)) }.getOrDefault(emptyList())
                ops.filter { it.operator == "Do" }.mapNotNull { (it.operands.firstOrNull() as? PdfName)?.value }.toSet().intersect(named.keys)
            }
            for (name in drawn) (named[name] as? PdfReference)?.let(stillDrawn::add)
        }
        val gone = dropped - stillDrawn
        if (gone.isEmpty()) return

        fun pruned(resources: PdfDictionary): PdfDictionary? {
            val xobjects = runCatching { resources.getDict("XObject", effective) }.getOrNull() ?: return null
            val kept = xobjects.map.filterValues { !(it is PdfReference && it in gone) }
            if (kept.size == xobjects.map.size) return null
            return withEntry(resources, "XObject", PdfDictionary(LinkedHashMap(kept)))
        }
        // The page's own resources, when another object holds them.
        (pageDict["Resources"] as? PdfReference)?.let { r ->
            (effectiveObject(r.objectNumber) as? PdfDictionary)?.let(::pruned)?.let { updateObject(r, it) }
        }
        // The /Pages ancestors, whose resources every page below them inherits.
        var parent = pageDict["Parent"] as? PdfReference
        val seen = HashSet<Long>()
        while (parent != null && seen.add(parent.objectNumber)) {
            val node = effectiveObject(parent.objectNumber) as? PdfDictionary ?: break
            when (val res = node["Resources"]) {
                is PdfReference -> (effectiveObject(res.objectNumber) as? PdfDictionary)?.let(::pruned)?.let { updateObject(res, it) }
                is PdfDictionary -> pruned(res)?.let { updateObject(parent!!, withEntry(node, "Resources", it)) }
                else -> {}
            }
            parent = node["Parent"] as? PdfReference
        }
    }

    /** Redact a single rectangular region of [page] (see [redactRegions]). */
    public fun redactRegion(page: PdfPage, rectangle: KiteRectangle): Unit = redactRegions(page, listOf(rectangle))

    /** Redact a single rectangular region of [page], with [images] deciding what an image in it loses (see [redactRegions]). */
    public fun redactRegion(page: PdfPage, rectangle: KiteRectangle, images: RedactImages): Unit = redactRegions(page, listOf(rectangle), images)

    /** Redact rectangular regions of [page], taking every image a region meets off the page (see the overload with [RedactImages]). */
    public fun redactRegions(page: PdfPage, rectangles: List<KiteRectangle>): Unit = redactRegions(page, rectangles, RedactImages.Remove)

    /**
     * Redact rectangular regions of [page]. The rectangles are in the user space of the page, before
     * `/Rotate`, `/CropBox` and `/UserUnit` (ISO 32000-1, 8.3.2.3). What a search or a selection gives is in
     * display space: pass a search hit to [redactHits], or turn a rectangle with [PdfPage.displayToPage].
     *
     * This is **true** redaction: text whose box intersects a region has its
     * bytes REMOVED from the content stream (so it can't be extracted or
     * recovered), surviving text keeps its position, intersecting images are
     * dropped from the page (or, with [RedactImages.Pixels], lose the pixels
     * under the regions), and an opaque black box is painted over each
     * region. It does not merely paint over still-present content.
     *
     * **[images] decides what an image XObject in a region loses.** [RedactImages.Remove]
     * takes it off the page. [RedactImages.Pixels] keeps it, in a copy whose samples under
     * the regions (mapped into the image, rounded outward) take the darkest value of its
     * colour space, written again with `/FlateDecode`; its `/SMask` loses the same pixels,
     * so no alpha outline survives, and the original goes from the page as a removed image
     * does. What it cannot blank safely is taken off the page as with `Remove`: an inline
     * image, a stencil mask, an image with a stencil `/Mask`, a JPEG 2000 or JBIG2 image, a
     * JPEG of four components, and one whose colour space or data does not read. An image
     * that another page, or a form drawn outside every region, also draws keeps its original
     * there.
     *
     * Calls compose: redacting a second region does not undo the first, and a
     * stamp or content edit staged earlier is redacted along with the original
     * page content. The black box from an earlier call is repainted along with
     * the new one even when the two regions overlap, so a later call cannot
     * uncover part of an earlier redaction (see [redactedRegionsByPage]).
     *
     * Conservative by design. A run touching a region is removed wholesale, so
     * partial overlaps over-remove. Content inside referenced form XObjects IS
     * recursed into (redacted in the form's own coordinate space); a dropped
     * image's XObject entry is pruned from `/Resources /XObject` so
     * [saveRewritten]'s reachability GC drops the image stream; and annotations
     * whose `/Rect` intersects a region are removed from the page `/Annots`.
     *
     * **A removed widget takes its form field with it.** A widget annotation is
     * usually the field dictionary too (ISO 32000-1, 12.7.3.3), so it is also
     * detached from `/AcroForm /Fields` and `/CO` (12.7.2), or from its parent
     * field's `/Kids` when it is one of several. Otherwise the field's `/V`, `/DV`,
     * `/T` and appearance stream stay reachable from the catalog and survive the
     * rewrite. A field that still has a widget outside every region keeps that
     * widget and its place in the form.
     *
     * **An annotation removed from the page keeps nothing.** Reachability is not the
     * only thing keeping redacted content out of the rewrite, so the object itself is
     * emptied: text (`/Contents`, `/RC`), appearance (`/AP`), attached file (`/FS`),
     * sound, movie, and the actions and appearance characteristics that reach the
     * rest (`/A`, `/AA`, `/MK`) all go, and a detached field loses its value, its
     * appearance state and its names on top of that. A structure this editor does
     * not rewrite (a tagged document's `/StructTreeRoot`) then cannot ship the content by
     * keeping the object alive. A form that loses a field loses `/XFA` too, which holds the values of the
     * fields once more. A dynamic XFA form has no fields on its pages, so no region meets one and its
     * `/XFA` stays: do not redact such a form here. A file attachment's file also
     * goes from the catalog's `/Names /EmbeddedFiles` tree when the tree names it, so the
     * document loses that attachment, as the engine removes too much rather than too
     * little (#632).
     *
     * **The page may come out with more XObjects than it went in with.** One form
     * XObject can be drawn in several places (ISO 32000-1, 8.10), and each place
     * sees the region in a different part of the form. One rewritten stream cannot
     * be right for all of them, so each place that needs a different redaction gets
     * its OWN copy of the form, `/Resources /XObject` gains a generated name for it
     * (the original name plus `R1`, `R2`, ...), and that one `Do` is repointed.
     * Places that no region touches are left alone and keep drawing the original.
     *
     * **A vector path in a region is removed, not covered.** A signature or a chart
     * drawn as line art IS its coordinates, so the path's construction operators go
     * with its painting operator, and the pen's width counts towards the ink a
     * stroke lays down (ISO 32000-1, 8.4.3.2). A stroke inside a form XObject that
     * sets no `w` or `M` of its own is judged by the invoking stream's, the same
     * way `PageRenderer` draws it (8.10.2): the form does not restart the pen at
     * the 1.0/10.0 defaults. One exception ([RedactionEngine]): a path that also
     * sets a clip (`W`) keeps its coordinates and loses only its paint, because
     * everything up to the matching `Q` is clipped by it (8.5.4) and dropping it
     * would let all of that paint over the rest of the page.
     */
    public fun redactRegions(page: PdfPage, rectangles: List<KiteRectangle>, images: RedactImages): Unit =
        redactRegions(pageReference(page), rectangles, images)

    /** The same for the page [page] names, such as one that [appendPage] or [graftPage] made (#1096). */
    public fun redactRegions(page: PdfReference, rectangles: List<KiteRectangle>, images: RedactImages = RedactImages.Remove): Unit =
        redactRegions(page, rectangles, images, ofLines = false)

    /** [redactRegions], where [ofLines] says that each rectangle is the box of a line of text, see [RedactionEngine.ofLines]. */
    private fun redactRegions(page: PdfReference, rectangles: List<KiteRectangle>, images: RedactImages, ofLines: Boolean) {
        if (rectangles.isEmpty()) return
        redactionImages = images
        redactionOfLines = ofLines
        redactionLinesMet.clear()
        redactionPage = page.objectNumber
        // ISO 32000-1, 7.9.5: a rectangle is two opposite corners in EITHER order and
        // the consumer normalises. Read positionally, an inverted one is inside out,
        // so every intersection test below would match nothing and the caller would
        // get a file they believe is redacted.
        val regions = rectangles.map { it.normalized() }
        beginRedactionCall()
        val ref = page
        val pageDict = effectivePageDict(ref)
        val pageResources = effectiveResources(ref)
        redactionPageResources = pageResources
        // Split inline images at the renderer's bytes, or a redaction can miss drawn text (#266).
        val ops = ContentStreamParser.parse(effectiveContentBytes(ref), ContentStreamParser.colorSpaces(pageResources, effective))

        val engine = RedactionEngine(
            loadPageFonts(pageResources),
            loadImageXObjectNames(pageResources),
            loadFormXObjectNames(pageResources),
            regions,
            type3Fonts = loadType3Fonts(pageResources),
        )
        engine.formMatrices = loadFormMatrices(pageResources)
        engine.formBBoxes = loadFormBBoxes(pageResources)
        engine.reachesOutside = { reachesOutside(pageResources, it) }
        engine.extGStates = loadExtGStates(pageResources)
        engine.tilingPatternNames = loadTilingPatternNames(pageResources)
        engine.namedPropertyLists = loadPropertyLists(pageResources)
        engine.fontBands = loadFontBands(pageResources)
        engine.stateFonts = loadStateFonts(pageResources)
        engine.imagePixels = images == RedactImages.Pixels
        engine.ofLines = ofLines
        engine.linesMet = redactionLinesMet
        engine.removedBefore = removedLines[ref.objectNumber].orEmpty()
        val filtered = engine.run(ops)
        removedLines[ref.objectNumber] = engine.removedBefore + engine.removedLines
        noteDropped(pageResources, engine.droppedImageNames)
        // Recurse into every intersecting form XObject first: it decides which `Do`
        // operands point at a redacted clone and which leave the stream altogether,
        // so it has to run before the body is serialized.
        val formRedaction = recurseIntoForms(pageResources, engine.formXObjectHits)
        // An image drawn into a region under RedactImages.Pixels is repointed at a blanked copy (#926).
        redactImagePixels(pageResources, engine.imageHits, formRedaction, engine.droppedImageNames)
        // Soft mask groups, which no Do reaches, redact into copies of their own (#631).
        val maskRedaction = redactSoftMasks(pageResources, engine.softMaskHits)
        // A sequence that lost content loses its replacement text, a named list through a copy (#1008).
        val (marked, markedResources) = stripNamedPropertyLists(pageResources, engine.namedPropertyStrips, applySoftMaskRedaction(filtered, maskRedaction))
        val finalOps = applyFormRedaction(marked, formRedaction)
        // Rebuild the page dict: new /Contents, pruned /XObject, filtered /Annots. The thumbnail
        // is a picture of the page before the redaction (ISO 32000-1, 12.3.4), and page-piece
        // data belongs to the application that wrote it, which can keep the whole page there
        // (14.5), as its metadata can: the editor cannot redact them, so a redacted page loses all three (#1011).
        var newPage = withoutKeys(pageDict, UNREDACTABLE_KEYS)
        // Resources may be inherited from an ancestor /Pages node rather than present
        // on the leaf dict. Bake the effective resources (plus any form clones) onto
        // the page before pruning so the image XObject entry is actually removed
        // (pruning a missing local /Resources no-ops and the image stream survives).
        val resourcesWithClones = withSoftMaskAdditions(withFormAdditions(markedResources, formRedaction) ?: markedResources, maskRedaction, finalOps)
        if (resourcesWithClones != null) newPage = withEntry(newPage, "Resources", resourcesWithClones)
        newPage = prunePageResourceXObjects(newPage, engine.droppedImageNames, engine.survivingImageNames)
        newPage = prunePageResourceXObjects(newPage, formRedaction.droppedNames, namesStillDrawn(finalOps))
        // A font that only the redacted text used goes, Type 3 glyph pictures and all (#1013).
        var written = finalOps
        newPage.getDict("Resources", effective)?.let { res ->
            val pruned = withoutUnpaintedPatterns(withoutUnshownFonts(res, finalOps, keepAll = lendsFonts(res)), finalOps, engine.tilingPatternNames)
            val (ops, left) = withoutTfOfPrunedFonts(finalOps, res, pruned)
            if (left != null && left !== res) newPage = withEntry(newPage, "Resources", left)
            written = ops
        }
        val body = ContentStreamWriter.serialize(written)

        val out = ByteArrayBuilder(body.size + 64)
        // The boxes go in default user space, whatever q and Q the content leaves unbalanced (#1014).
        val wrap = SaveRestoreWrap.of(finalOps)
        out.append(wrap.open.encodeToByteArray())
        out.append(body)
        out.append("\n${wrap.close}".encodeToByteArray())
        // This call's own regions always repaint (their content is new). An
        // EARLIER region only needs repainting if it overlaps one of them: only
        // an overlap could have sent that box's construction back through the
        // engine above and had it judged (and possibly dropped) as an ordinary
        // filled path, same as any other content (see [redactedRegionsByPage]).
        // A non-overlapping earlier box was never at risk, so its own box from
        // its own call is still sitting in [body] untouched, and painting it
        // again here would only be a second, identical rectangle.
        val allRegionsOnPage = redactedRegionsByPage.getOrPut(ref.objectNumber) { ArrayList() }
        val earlierAtRisk = allRegionsOnPage.filter { old -> regions.any { rectsIntersect(old, it) } }
        for (new in regions) if (new !in allRegionsOnPage) allRegionsOnPage.add(new)
        for (r in (earlierAtRisk + regions).distinct()) {
            val box = "q 0 g ${fmt(r.left)} ${fmt(r.bottom)} ${fmt(r.width)} ${fmt(r.height)} re f Q\n"
            out.append(box.encodeToByteArray())
        }
        val streamRef = addObject(PdfStreams.flate(out.toByteArray()))
        newPage = withEntry(newPage, "Contents", streamRef)
        // The images whose Do went, and the forms whose Do now names a redacted copy, which a shared
        // or inherited resource dictionary still names (#1010, #1007).
        val drawnNow = namesStillDrawn(finalOps)
        val renamedAway = formRedaction.renames.values.map { it.from }.toSet() - drawnNow
        newPage = prunePageResourceXObjects(newPage, renamedAway, drawnNow)
        val droppedImages = ((engine.droppedImageNames - engine.survivingImageNames) + renamedAway).mapNotNull { name ->
            pageResources?.getDict("XObject", effective)?.get(name) as? PdfReference
        }.toSet()
        val droppedAnnots = ArrayList<PdfReference>()
        val annotsBefore = annotsOf(newPage)
        newPage = pruneIntersectingAnnots(newPage, shownRotation(ref, pageDict), regions, droppedAnnots)
        // Stage the page first: what follows reads effective objects, and a widget's
        // field is only reachable through the /Annots this call just rewrote.
        updateObject(ref, newPage)
        unnameUndrawnXObjects(ref, pageDict, droppedImages)
        stripStructureText(pageDict, engine.lostMcids)
        // Set before the field detach, which raises on a malformed /Parent chain: the
        // page is already rewritten, so a caller that catches must still be refused an
        // incremental save (it would leave the original bytes in the file).
        redactionStaged = true
        // Content first, fields second: anything taken off the page loses its content
        // whatever else still names it, and that must not depend on the field walk
        // below, which can raise.
        // A removed attachment's file goes from the catalog's /EmbeddedFiles tree too, before
        // the scrub takes /FS: the document loses that attachment (ISO 32000-1, 7.7.4; #632).
        removeEmbeddedFilesOf(droppedAnnots)
        scrub(droppedAnnots, SCRUBBED_ANNOT_KEYS)
        droppedAnnots.mapTo(removedAnnotations) { it.objectNumber }
        if (lostWidget(annotsBefore, annotsOf(newPage))) dropXfa()
        detachRedactedFields(droppedAnnots)
        forgetForms()
    }

    /**
     * Redacts what a search found on [page]: the quads of [hits], which are in display space, are turned
     * into page space (see [PdfPage.displayToPage]) and go to [redactRegions]. A hit that names another
     * page is left out. The boxes cover the quads whole, and the text that goes is what stands on the
     * lines of the hits: the box of a line reaches into the lines next to it, which stay.
     */
    public fun redactHits(page: PdfPage, hits: List<KiteSearchHit>, images: RedactImages = RedactImages.Remove) {
        val here = hits.filter { it.pageIndex < 0 || it.pageIndex == page.index }
        val ref = pageReference(page)
        val boxes = here.flatMap { hit -> hit.quads.map(page::displayToPage) }.distinct()
        val earlier = redactedRegionsByPage[ref.objectNumber]?.toList().orEmpty()
        redactRegions(ref, boxes, images, ofLines = true)
        // A box that met no line, as the box of turned text without a thickness can, takes all that it touches,
        // unless an earlier call covered it or took its line already.
        val unmet = boxes.filterIndexed { i, box ->
            i !in redactionLinesMet && earlier.none { it.left <= box.left && it.right >= box.right && it.bottom <= box.bottom && it.top >= box.top }
        }
        redactRegions(ref, unmet, images, ofLines = false)
    }

    /** [RedactionEngine.ofLines] of the redaction now running. */
    internal var redactionOfLines = false

    /** [RedactionEngine.linesMet] of the redaction now running, over the page and its forms. */
    internal val redactionLinesMet = HashSet<Int>()

    /** [RedactionEngine.removedBefore] of each page and form, by object number. */
    internal val removedLines = HashMap<Long, List<KiteRectangle>>()

    /** The page that the redaction now running works on, by object number. */
    internal var redactionPage = 0L

    /** An image or a form that a redaction took off [pages], with the copies that took its place. */
    internal class RedactedObject {
        val pages = HashSet<Long>()
        val copies = ArrayList<PdfReference>()
    }

    /** What the redactions took off the pages, by object number. */
    internal val redactedObjects = HashMap<Long, RedactedObject>()

    /**
     * Form object numbers on the CURRENT recursion descent. A form reached again
     * while it is still on this stack is a genuine cycle: ISO 32000-1, 8.10.1 says
     * a form XObject shall not invoke itself, directly or indirectly, so a file
     * that does is malformed and the descent stops there (R6). A form invoked twice
     * by the same parent is NOT a cycle, which is why this cannot be a plain
     * visited set.
     */
    internal val formDescent = ArrayDeque<Long>()

    /** The copy each form on [formDescent] is being redacted into, so a form that draws itself names its copy (#1007). */
    internal val descentTargets = HashMap<Long, PdfReference>()

    /** Form object numbers whose ORIGINAL object is already spoken for. */
    internal val claimedForms = HashSet<Long>()

    /** Form identity, [formKey] of object number plus rectangles plus pen, to the object holding that redaction. */
    internal val redactedFormCache = LinkedHashMap<String, PdfReference>()

    /** What the redaction now running read of each form that is not too long to keep, by object number. */
    internal val formReads = HashMap<Long, FormRead>()

    /** The forms that show no text and draw no other form, or do not read, as the redaction now running found them. */
    internal val textlessForms = HashSet<Long>()

    /** The answers of [reachesOutside] in the redaction now running, by [formKey]. */
    internal val outsideForms = HashMap<String, Boolean>()

    /** The forms that [reachesOutside] is inside of. */
    internal val outsideDescent = HashSet<Long>()

    /** A number per font a form inherits, for [formKey]. A [PdfFont] compares by identity. */
    internal val redactionFontIds = HashMap<PdfFont, Int>()

    /**
     * Form streams as they stood when the CURRENT redaction call began. The first
     * invocation of a form stages its rewrite over the original object, so a
     * sibling invocation that read the staged state would redact an already
     * redacted stream and lose content only the first invocation's region covered.
     */
    internal val formSources = LinkedHashMap<Long, PdfStream>()

    /**
     * The page being redacted, for the fallback a form with no `/Resources` of
     * its own takes (7.8.3). Mirrors `PageRenderer.pageResources`: both use the
     * PAGE rather than the immediate invoker, because both cache a rewritten
     * form by object number and share it across invocations.
     */
    internal var redactionPageResources: PdfDictionary? = null

    /** What the current redaction call does to an image that meets a region (#926). */
    internal var redactionImages: RedactImages = RedactImages.Remove

    /**
     * Resolver that sees STAGED objects, not only the ones in the base document.
     * A clone minted by an earlier redaction lives in the staging map and nowhere
     * else, so a lookup through [base] alone finds nothing: the next call would not
     * recognise the clone as a form, would not record its `Do`, and would leave the
     * second region's content inside it untouched.
     */
    internal val effective = IndirectResolver { effectiveObject(it.objectNumber) }

    /**
     * Regions already redacted on a page, across every [redactRegions] call this
     * editor has made so far. Keyed by page object number.
     *
     * Every OVERLAPPING earlier region is repainted alongside this call's own, so
     * an earlier call's black box survives even when the content rewrite (which
     * re-parses that box as an ordinary filled path, like any other) drops all or
     * part of it because a later region overlaps it. A non-overlapping earlier
     * region is not repainted: nothing in this call's rewrite could have touched
     * its box, so it is still sitting in the stream from whichever call painted
     * it, and painting it again would only add a second, identical rectangle.
     * Deliberately NOT cleared by [beginRedactionCall]:
     * unlike the per-call form bookkeeping below, this has to survive between
     * calls to do its job.
     */
    private val redactedRegionsByPage = LinkedHashMap<Long, MutableList<KiteRectangle>>()

    private fun fmt(d: Double): String = PdfObjectWriter.formatComputed(d)

    private fun pageReference(page: PdfPage): PdfReference = page.reference
        ?: throw IllegalArgumentException("Page ${page.index} has no indirect reference and cannot be edited")

    internal fun withEntry(dict: PdfDictionary, key: String, value: PdfObject): PdfDictionary =
        PdfDictionary(LinkedHashMap(dict.map).apply { put(key, value) })

    /**
     * Produce the updated document bytes: original + appended objects + new
     * xref section + trailer. When nothing was staged or overridden this is a
     * verbatim copy of the original.
     *
     * When the document opened through repair, its own table is the broken part, so
     * the appended table stands alone: it lists every object at the offset repair found
     * and names no `/Prev`, and the objects that lived inside an object stream, which a
     * classic table cannot point into, are written out again (#586).
     *
     * The result is one array, so for a document opened from a source larger than an array holds
     * this and [saveRewritten] throw [UnsupportedOperationException] (#906). Save it to a
     * [KiteByteSink] instead.
     */
    public fun saveIncremental(): ByteArray {
        requireIncremental()
        return withoutPartsOfRemovedPages(rewrite = false) {
            // Without a change it is the file itself.
            if (staged.isEmpty() && trailerOverrides.isEmpty()) base.bytes else inOneArray(incrementalSaveCapacity(base.fileSize), ::incrementalSave)
        }
    }

    /**
     * [saveIncremental] to [sink], one object after the other, so a large document or a large attachment needs no array
     * of its size, and the file may pass 2 GiB (#1440):
     *
     * ```kotlin
     * FileOutputStream(target).use { out -> editor.saveIncremental { bytes, offset, length -> out.write(bytes, offset, length) } }
     * ```
     *
     * Do not write over the file that the document was opened from, because the save reads it.
     */
    public fun saveIncremental(sink: KiteByteSink) {
        requireIncremental()
        withoutPartsOfRemovedPages(rewrite = false) { incrementalSave(sink) }
    }

    private fun requireIncremental() {
        check(securityChange == null && !removesEncryption) {
            "The security of the document was changed; call saveRewritten() instead. An incremental save " +
                "keeps the bytes already written under the old encryption."
        }
        check(!redactionStaged) {
            "Redaction was staged; call saveRewritten() instead. An incremental save " +
                "would leave the original, unredacted content recoverable in the file."
        }
    }

    /** What [write] writes, as one array that starts with room for [capacity] bytes. */
    private fun inOneArray(capacity: Int, write: (KiteByteSink) -> Unit): ByteArray {
        val out = ByteArrayBuilder(capacity)
        write { bytes, offset, length -> out.append(bytes, offset, length) }
        return out.toByteArray()
    }

    private fun incrementalSave(sink: KiteByteSink) {
        val firstId = firstId(keepsKey = base.trailer["Encrypt"] != null)
        val out = SaveOutput(sink, firstId.bytes)
        out.append(base.fileSource())
        if (staged.isEmpty() && trailerOverrides.isEmpty()) return
        // The appended section must start on its own line so byte offsets and
        // the "N G obj" header parse cleanly regardless of how the original ended.
        val last = base.fileByteAt(out.size - 1)
        if (last != -1 && last != '\n'.code && last != '\r'.code) out.append("\n")

        val entries = ArrayList<ClassicXrefWriter.Entry>()
        fun append(num: Long, generation: Int, value: PdfObject) {
            entries.add(ClassicXrefWriter.Entry(num, out.size, generation))
            out.writeObject(num, generation, value)
        }
        for ((num, s) in staged.entries.sortedBy { it.key }) {
            // Staged objects live in plain text; an encrypted base document
            // needs them encrypted with its own parameters on the way out.
            append(num, s.generation, encryptor?.encryptIndirect(num, s.generation, s.value) ?: s.value)
        }
        // Read once: a lookup may correct the table meanwhile, and the entries and the trailer must agree (#1169).
        val repaired = base.isRepaired
        if (repaired) {
            // The encryption dictionary is never encrypted, wherever a broken file keeps it.
            val encryptNum = (base.trailer["Encrypt"] as? PdfReference)?.objectNumber
            for ((num, entry) in base.xref.entries.sortedBy { it.key }) {
                if (num <= 0L || num in staged) continue
                when (entry) {
                    is XrefEntry.InUse -> entries.add(ClassicXrefWriter.Entry(num, entry.offset, entry.generation))
                    is XrefEntry.Compressed -> {
                        val value = base.resolve(PdfReference(num, 0)) ?: continue
                        append(num, 0, if (num == encryptNum) value else encryptor?.encryptIndirect(num, 0, value) ?: value)
                    }
                    is XrefEntry.Free -> Unit
                }
            }
        }

        val xrefOffset = out.size
        out.append { ClassicXrefWriter.write(it, entries) }
        writeTrailer(out, xrefOffset, repaired, firstId)
    }

    /**
     * The first string of the `/ID`, which an update keeps: the file key of an encrypted document is made from it (ISO
     * 32000-1, 14.4; #738). A file without one gets the MD5 of its bytes, or an empty string when the save [keepsKey],
     * because the key was made without one.
     */
    private fun firstId(keepsKey: Boolean): PdfString =
        ((base.trailer["ID"] as? io.github.yuroyami.kitepdf.core.parser.PdfArray)?.getOrNull(0) as? PdfString)
            ?: if (keepsKey) PdfString(ByteArray(0)) else PdfString(SaveOutput({ _, _, _ -> }, ByteArray(0)).also { it.append(base.fileSource()) }.digest())

    /* ─── xref + trailer ─────────────────────────────────────────────────── */

    /**
     * The trailer of an incremental section. Its `/Prev` names the file's last table, which
     * fills in the objects this section does not list; a repaired file's section lists them
     * all and names none.
     */
    private fun writeTrailer(out: SaveOutput, xrefOffset: Long, repaired: Boolean, firstId: PdfString) {
        val prevXref = if (repaired) null else XrefParser.findStartXref(base.fileReader())
        val maxNum = maxOf(
            base.xref.keys.maxOrNull() ?: 0L,
            staged.keys.maxOrNull() ?: 0L,
        )

        val dict = LinkedHashMap<String, PdfObject>()
        dict["Size"] = PdfInt(maxNum + 1)
        base.trailer["Root"]?.let { dict["Root"] = it }
        base.trailer["Info"]?.let { dict["Info"] = it }
        base.trailer["Encrypt"]?.let { dict["Encrypt"] = it }
        // The second string is a new one, as an update writes it (14.4).
        dict["ID"] = io.github.yuroyami.kitepdf.core.parser.PdfArray(listOf(firstId, PdfString(out.digest())))
        prevXref?.let { dict["Prev"] = PdfInt(it) }
        for ((k, v) in trailerOverrides) dict[k] = v

        out.append("trailer\n")
        out.append { PdfObjectWriter.writeObject(PdfDictionary(dict), it) }
        out.append("\nstartxref\n$xrefOffset\n%%EOF\n")
    }

    /* ─── Full rewrite (garbage-collected) ───────────────────────────────── */

    /**
     * Serialize a fresh, self-contained PDF containing only the objects
     * reachable from the catalog (and `/Info`), with staged edits applied and
     * objects renumbered densely. Unlike [saveIncremental], the original bytes
     * are NOT retained and unreachable objects (e.g. content streams replaced by
     * an edit) are dropped, which is what makes it the correct method for
     * **redaction** (the removed content is truly gone, not just superseded).
     *
     * An encrypted document stays encrypted, as [saveIncremental] keeps it: the same security
     * handler and file key, every string and stream encrypted again with a new IV under its new
     * object number, the encryption dictionary written in clear and named by `/Encrypt`, and the
     * first `/ID` string kept, because the file key of a V4 handler is made from it (ISO 32000-1,
     * 7.6.1 and 7.6.3.3). With [useObjectStreams], the object stream is encrypted as one stream and
     * the cross-reference stream is not (7.5.8.2). Pass `keepEncryption = false` to the other
     * overload for a decrypted copy (#1006).
     */
    public fun saveRewritten(useObjectStreams: Boolean = false): ByteArray = saveRewritten(useObjectStreams, keepEncryption = true)

    /**
     * [saveRewritten], with [keepEncryption] deciding whether an encrypted document stays
     * encrypted. False writes every object in clear, with no `/Encrypt`, so the copy opens with
     * no password and loses its permissions.
     */
    public fun saveRewritten(useObjectStreams: Boolean, keepEncryption: Boolean): ByteArray =
        saveRewritten(PdfSaveOptions(useObjectStreams = useObjectStreams, keepEncryption = keepEncryption))

    /**
     * [saveRewritten] with every choice in [options], such as the smallest file (#1445), JPEG images packed again
     * without loss (#1455) and Brotli streams (#1443).
     */
    public fun saveRewritten(options: PdfSaveOptions): ByteArray = withoutPartsOfRemovedPages(rewrite = true) {
        inOneArray(base.fileSize) { rewrite(options, it) }
    }

    /**
     * [saveRewritten] to [sink], one object after the other, so a large attachment needs no array of its size and the
     * file may pass 2 GiB (#1440). Do not write over the file that the document was opened from, because the save reads it.
     */
    public fun saveRewritten(options: PdfSaveOptions, sink: KiteByteSink): Unit = withoutPartsOfRemovedPages(rewrite = true) { rewrite(options, sink) }

    private fun rewrite(options: PdfSaveOptions, sink: KiteByteSink) {
        val (ordered, encryption) = rewritePlan(options.keepEncryption)
        val remap = HashMap<Long, Long>(ordered.size)
        ordered.forEachIndexed { i, old -> remap[old] = (i + 1).toLong() }
        val rewrite = Rewrite(ordered, remap, encryption, options)
        val firstId = if (encryption?.newId == true) null else firstId(keepsKey = encryption != null)
        val out = SaveOutput(sink, firstId?.bytes ?: ByteArray(0))
        if (options.useObjectStreams) writeWithObjectStreams(rewrite, out, firstId) else writeWithClassicXref(rewrite, out, firstId)
    }

    /** What a full rewrite writes, as [rewritePlan] lists it, and how. */
    private inner class Rewrite(val ordered: List<Long>, val remap: Map<Long, Long>, val encryption: Encryption?, options: PdfSaveOptions) {
        private val packer = StreamPacker(options.compression, options.jpegs)
        private val brotli = options.compression == PdfCompression.Brotli
        private val catalog = ((trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference)?.objectNumber

        /** The version of the header. The Brotli extension is one of PDF 2.0. */
        fun version(usual: String): String = if (brotli) "2.0" else usual

        /** The object that was number [old], with its references renumbered and its stream packed, or null for one that is not there. */
        fun objectOf(old: Long): PdfObject? {
            val value = effectiveObject(old) ?: return null
            val catalogued = if (brotli && old == catalog && value is PdfDictionary) withBrotliExtension(value, value.getDict("Extensions", effective)) else value
            return packed(remapReferences(catalogued, remap))
        }

        fun packed(value: PdfObject): PdfObject = if (value is PdfStream) packer.pack(value) else value
    }

    /**
     * A full rewrite, as [saveRewritten] writes it, laid out as a linearized file (ISO 32000-1,
     * Annex F): the catalog, the hint stream and the first page with everything it uses come
     * first, with their own cross-reference section, so a viewer that reads the file as it
     * arrives can show page one before the rest is in, and asks for each later page by the hint
     * tables (#907). The layout is the one `qpdf --linearize` writes, and `qpdf
     * --check-linearization` passes it. Each page gets the attributes it inherited from the page
     * tree. An encrypted document stays encrypted, as in [saveRewritten]; [keepEncryption] false
     * writes it in clear.
     *
     * A linearized file stays linearized only until it is changed: an incremental save after this
     * one keeps the old first page section in front, and readers then take the file as an
     * ordinary one, as the standard says they must (F.2).
     */
    public fun saveLinearized(keepEncryption: Boolean = true): ByteArray = withoutPartsOfRemovedPages(rewrite = true) {
        val (ordered, encryption) = rewritePlan(keepEncryption)
        val catalog = ((trailerOverrides["Root"] ?: base.trailer["Root"]) as? PdfReference)?.objectNumber
            ?: throw IllegalStateException("Cannot write document with no /Root")
        val info = ((trailerOverrides["Info"] ?: base.trailer["Info"]) as? PdfReference)?.objectNumber
        val objects = LinkedHashMap<Long, PdfObject>()
        for (old in ordered) effectiveObject(old)?.let { objects[old] = it }
        LinearizedWriter(
            source = objects,
            catalog = catalog,
            info = info?.takeIf { it in objects },
            encrypt = { num, obj -> sealed(num, obj, encryption) },
            encryptionDictionary = encryption?.dictionary,
            id = { contents -> rewriteId(encryption, contents) },
        ).write()
    }

    /** The objects a full rewrite keeps: those that the catalog and the document information lead to. */
    private fun reachableObjects(): Set<Long> {
        val roots = buildList {
            for (key in listOf("Root", "Info")) {
                ((trailerOverrides[key] ?: base.trailer[key]) as? PdfReference)?.let { add(it) }
            }
        }

        // A page taken out of the page tree is not written, whatever still names it: an outline
        // item, a link, an action, /OpenAction, a named destination or a structure element's /Pg.
        // A destination names a page of the document (ISO 32000-1, 12.3.2), so each reference to
        // the removed page is written as null, which readers take as no destination (#1016).
        val removedPages = pageOrderState?.let { order ->
            val kept = order.mapTo(HashSet()) { it.objectNumber }
            base.pages.mapNotNull { it.reference?.objectNumber }.filterNot { it in kept }.toHashSet()
        } ?: emptySet()
        // The same for an annotation that was removed, in [leftOut], which a structure element or an action may name.

        // Reachability BFS over effective (staged-or-original) objects.
        val reachable = LinkedHashSet<Long>()
        val queue = ArrayDeque<Long>()
        for (r in roots) if (effectiveObject(r.objectNumber) != null && reachable.add(r.objectNumber)) {
            queue.addLast(r.objectNumber)
        }
        while (queue.isNotEmpty()) {
            val obj = effectiveObject(queue.removeFirst()) ?: continue
            collectReferences(obj) { refNum ->
                if (refNum !in removedPages && refNum !in leftOut && effectiveObject(refNum) != null && reachable.add(refNum)) queue.addLast(refNum)
            }
        }
        return reachable
    }

    /** What a full rewrite writes: the objects it keeps, by their numbers now, and how it encrypts them. */
    private fun rewritePlan(keepEncryption: Boolean): Pair<List<Long>, Encryption?> {
        val ordered = reachableObjects().sorted()
        val encryption = if (securityChange != null || removesEncryption) {
            securityChange
        } else if (keepEncryption && encryptor != null) {
            // The encryption dictionary goes in clear (7.6.1), and never in an object stream (7.5.7).
            // As the file stores it: the document's own resolver would decrypt its strings.
            base.securityHandler?.encryptDictionary?.let { Encryption(encryptor, it) }
        } else {
            null
        }
        return ordered to encryption
    }

    /** What a rewrite of an encrypted document encrypts with, and the encryption dictionary it writes. */
    private class Encryption(val encryptor: io.github.yuroyami.kitepdf.crypto.Encryptor, val dictionary: PdfDictionary, val newId: Boolean = false)

    /** [value] as object [number] of a rewrite: encrypted as [encryption] says, or in clear without it. */
    private fun sealed(number: Long, value: PdfObject, encryption: Encryption?): PdfObject {
        // A new security handler has other crypt filters, and a decrypted file none, so no stream may name one.
        val kept = if (encryption != null && !encryption.newId || base.securityHandler == null) value
        else io.github.yuroyami.kitepdf.crypto.Encryptor.withoutCryptFilter(value, effective)
        return encryption?.encryptor?.encryptIndirect(number, 0, kept) ?: kept
    }

    /** The `/ID` of a rewrite: a new one when the key is new, else the first string kept (ISO 32000-1, 14.4). */
    private fun rewriteId(encryption: Encryption?, contents: ByteArray): io.github.yuroyami.kitepdf.core.parser.PdfArray =
        if (encryption?.newId == true) DocumentId.generate(contents) else DocumentId.updated(firstId(keepsKey = encryption != null), contents)

    /** The `/ID` of the file in [out]: [firstId] kept, or without one two new strings, for a new key. */
    private fun rewriteId(firstId: PdfString?, out: SaveOutput) =
        PdfString(out.digest()).let { io.github.yuroyami.kitepdf.core.parser.PdfArray(listOf(firstId ?: it, it)) }

    private fun fileHeader(out: SaveOutput, version: String) {
        out.append("%PDF-$version\n%")
        out.append(byteArrayOf(0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte()))
        out.append("\n")
    }

    private fun newRootRef(remap: Map<Long, Long>, key: String): PdfReference? {
        val ref = (trailerOverrides[key] ?: base.trailer[key]) as? PdfReference ?: return null
        return remap[ref.objectNumber]?.let { PdfReference(it, 0) }
    }

    /** Full rewrite with a classic xref table (PDF 1.4-shaped output). */
    private fun writeWithClassicXref(rewrite: Rewrite, out: SaveOutput, firstId: PdfString?) {
        val ordered = rewrite.ordered
        val remap = rewrite.remap
        val encryption = rewrite.encryption
        fileHeader(out, rewrite.version("1.7"))

        val xrefEntries = ArrayList<ClassicXrefWriter.Entry>(ordered.size)
        for (old in ordered) {
            val obj = rewrite.objectOf(old) ?: continue
            val newNum = remap.getValue(old)
            xrefEntries.add(ClassicXrefWriter.Entry(newNum, out.size, 0))
            out.writeObject(newNum, 0, sealed(newNum, obj, encryption))
        }
        val encryptNum = ordered.size + 1L
        if (encryption != null) {
            xrefEntries.add(ClassicXrefWriter.Entry(encryptNum, out.size, 0))
            out.writeObject(encryptNum, 0, encryption.dictionary)
        }

        val xrefOffset = out.size
        out.append { ClassicXrefWriter.write(it, xrefEntries) }

        val trailer = LinkedHashMap<String, PdfObject>()
        trailer["Size"] = PdfInt(if (encryption != null) encryptNum + 1 else ordered.size + 1L)
        newRootRef(remap, "Root")?.let { trailer["Root"] = it }
        newRootRef(remap, "Info")?.let { trailer["Info"] = it }
        if (encryption != null) trailer["Encrypt"] = PdfReference(encryptNum, 0)
        trailer["ID"] = rewriteId(firstId, out)
        out.append("trailer\n")
        out.append { PdfObjectWriter.writeObject(PdfDictionary(trailer), it) }
        out.append("\nstartxref\n$xrefOffset\n%%EOF\n")
    }

    /**
     * Full rewrite with object streams + a cross-reference stream (PDF 1.5+
     * compact output): non-stream objects are packed into one `/ObjStm`, stream
     * objects stay in-file, and a single `/Type /XRef` stream replaces the
     * classic table and trailer.
     */
    private fun writeWithObjectStreams(rewrite: Rewrite, out: SaveOutput, firstId: PdfString?) {
        val ordered = rewrite.ordered
        val remap = rewrite.remap
        val encryption = rewrite.encryption
        // Partition: stream objects must stay in-file; everything else is packable.
        val streamObjs = ArrayList<Long>()
        val packable = ArrayList<Long>()
        for (old in ordered) {
            if (effectiveObject(old) is PdfStream) streamObjs.add(old) else packable.add(old)
        }
        val maxNew = (ordered.size).toLong()
        val objStmNum = maxNew + 1
        val xrefStmNum = maxNew + 2
        val encryptNum = maxNew + 3
        val encryptor = encryption?.encryptor

        fileHeader(out, rewrite.version("1.5"))
        val entries = ArrayList<XRefStreamWriter.XEntry>(ordered.size + 3)
        entries.add(XRefStreamWriter.XEntry(0, 0, 0, 0))   // free-list head

        // In-file (type 1) stream objects.
        for (old in streamObjs) {
            val obj = rewrite.objectOf(old) ?: continue
            val newNum = remap.getValue(old)
            entries.add(XRefStreamWriter.XEntry(newNum, 1, out.size, 0))
            out.writeObject(newNum, 0, sealed(newNum, obj, encryption))
        }

        // Pack the remaining objects into one ObjStm (type 2 entries).
        if (packable.isNotEmpty()) {
            val members = packable.map { old ->
                remap.getValue(old) to rewrite.objectOf(old)!!
            }
            members.forEachIndexed { index, (newNum, _) ->
                entries.add(XRefStreamWriter.XEntry(newNum, 2, objStmNum, index.toLong()))
            }
            // The object stream is encrypted as one stream, and its members are not encrypted again (7.6.1).
            val objStm = rewrite.packed(ObjectStreamWriter.build(members))
            entries.add(XRefStreamWriter.XEntry(objStmNum, 1, out.size, 0))
            out.writeObject(objStmNum, 0, encryptor?.encryptIndirect(objStmNum, 0, objStm) ?: objStm)
        }
        if (encryption != null) {
            entries.add(XRefStreamWriter.XEntry(encryptNum, 1, out.size, 0))
            out.writeObject(encryptNum, 0, encryption.dictionary)
        }

        // The cross-reference stream is itself an in-file object.
        val xrefOffset = out.size
        entries.add(XRefStreamWriter.XEntry(xrefStmNum, 1, xrefOffset, 0))
        val root = newRootRef(remap, "Root")
            ?: throw IllegalStateException("Cannot write document with no /Root")
        // Its data stays Flate in a Brotli file too, so that every reader finds the objects and can say what it lacks.
        val xrefStream = XRefStreamWriter.build(
            entries, size = if (encryption != null) encryptNum + 1 else xrefStmNum + 1, root = root, info = newRootRef(remap, "Info"), prev = null,
            id = rewriteId(firstId, out),
            encrypt = if (encryption != null) PdfReference(encryptNum, 0) else null,
        )
        out.writeObject(xrefStmNum, 0, xrefStream)
        out.append("startxref\n$xrefOffset\n%%EOF\n")
    }

    /** Staged override if present, else the original object; null for free/missing. */
    internal fun effectiveObject(num: Long): PdfObject? =
        staged[num]?.value ?: base.resolve(PdfReference(num, 0))

    /** True for an entry of a structure element's `/K` that names an object or marked content (ISO 32000-1, 14.7.4), `/Type` or not. */
    internal fun isStructureContent(dict: PdfDictionary): Boolean =
        when ((runCatching { dict["Type"]?.resolve(effective) }.getOrNull() as? PdfName)?.value) {
            "OBJR", "MCR" -> true
            null -> dict.keys.all { it in STRUCTURE_CONTENT_KEYS } && ("Obj" in dict.map || "MCID" in dict.map)
            else -> false
        }

    private fun collectReferences(obj: PdfObject, visit: (Long) -> Unit) {
        when (obj) {
            is PdfReference -> visit(obj.objectNumber)
            is io.github.yuroyami.kitepdf.core.parser.PdfArray -> obj.items.forEach { collectReferences(it, visit) }
            is PdfDictionary -> {
                val content = shownContentOnly && ("Obj" in obj.map || "Stm" in obj.map) && isStructureContent(obj)
                obj.map.forEach { (key, value) -> if (!content || key != "Obj" && key != "Stm") collectReferences(value, visit) }
            }
            is PdfStream -> obj.dict.map.values.forEach { collectReferences(it, visit) }
            else -> {}
        }
    }

    private fun remapReferences(obj: PdfObject, remap: Map<Long, Long>): PdfObject = when (obj) {
        is PdfReference -> remap[obj.objectNumber]?.let { PdfReference(it, 0) }
            ?: io.github.yuroyami.kitepdf.core.parser.PdfNull
        is io.github.yuroyami.kitepdf.core.parser.PdfArray ->
            io.github.yuroyami.kitepdf.core.parser.PdfArray(obj.items.map { remapReferences(it, remap) })
        is PdfDictionary -> PdfDictionary(
            LinkedHashMap<String, PdfObject>().also { m -> obj.map.forEach { (k, v) -> m[k] = remapReferences(v, remap) } },
        )
        is PdfStream -> obj.withDictionary(remapReferences(obj.dict, remap) as PdfDictionary)
        else -> obj
    }

    internal companion object {
        /** The field entries a widget takes from its field when it becomes a field of its own (ISO 32000-1, Tables 220 and 222). */
        private val INHERITED_FIELD_KEYS = listOf("FT", "Ff", "V", "DV", "DA", "Q", "DS", "RV", "MaxLen", "Opt", "TI", "I", "TU", "TM", "AA")
        /** The annotation flags [flatten] reads (ISO 32000-1, 12.5.3, Table 165). */
        private const val FLAG_HIDDEN = 1 shl 1
        private const val FLAG_PRINT = 1 shl 2
        private const val FLAG_NOVIEW = 1 shl 5

        /** The entries that place a form XObject, which a form wrapped around it takes over (8.10.2, Table 95). */
        private val FORM_PLACE_KEYS = setOf("Type", "Subtype", "BBox", "Matrix")

        /** Text-showing operators (§9.4.3). */
        val TEXT_SHOW_OPERATORS = setOf("Tj", "TJ", "'", "\"")

        /**
         * What an annotation carries: its text (§12.5.2, Table 168), the same text as
         * rich content (§12.5.6.2), the stream that draws it, the file it attaches
         * (§12.5.6.15), its sound (§12.5.6.16), its movie (§12.5.6.17), and the
         * action, additional actions and appearance characteristics that reach the
         * rest (a rendition action's media clip, §12.5.6.18, and a caption in
         * `/MK /CA`). One removed from the page has no use for any of them, so this
         * closes the class instead of chasing one subtype at a time.
         */
        val SCRUBBED_ANNOT_KEYS = listOf("Contents", "RC", "AP", "FS", "Sound", "Movie", "A", "AA", "MK")

        /**
         * What a form field carries on top of that: the value and its default
         * (§12.7.3.3), the value as rich text (§12.7.3.4), the appearance state that IS
         * the value for a check box or radio button (§12.7.4.2.1), the selected indices
         * of a list box (§12.7.4.4), the options of a choice field, its scripts, and the three names that identify the field
         * (§12.7.3.1). `/AP` repeats so a non-annotation parent field carrying one
         * loses it too.
         */
        val SCRUBBED_FIELD_KEYS = listOf("V", "DV", "RV", "AS", "I", "T", "TU", "TM", "AP", "Opt", "AA")

        private val STRUCTURE_CONTENT_KEYS = setOf("Type", "Pg", "Obj", "MCID", "Stm", "StmOwn")
    }
}

/** Draws the appearance of a widget as large as its `/Rect`. */
private typealias WidgetDrawing = (width: Double, height: Double, widget: PdfDictionary) -> PdfStream

/**
 * The first capacity of an incremental save's output: the original file and 1 KiB for the update,
 * clamped to the largest array, as [fileSize] + 1024 overflowed to a negative capacity for a file
 * within 1 KiB of 2 GiB and the save failed before it wrote a byte.
 */
internal fun incrementalSaveCapacity(fileSize: Int): Int = minOf(fileSize.toLong() + 1024L, Int.MAX_VALUE.toLong() - 8L).toInt()
