package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.PageLabelRange
import io.github.yuroyami.kitepdf.PageLabelTree
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfPage
import io.github.yuroyami.kitepdf.core.parser.IndirectResolver
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.kiteWarn
import io.github.yuroyami.kitepdf.core.parser.fromPdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfBoolean
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfInt
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfNull
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.core.parser.PdfStream
import io.github.yuroyami.kitepdf.core.parser.PdfString
import io.github.yuroyami.kitepdf.crypto.Encryptor
import io.github.yuroyami.kitepdf.getInt
import io.github.yuroyami.kitepdf.getName
import io.github.yuroyami.kitepdf.getText
import io.github.yuroyami.kitepdf.missingAsNull
import io.github.yuroyami.kitepdf.resolved

/**
 * Copies pages of other documents into the document of [editor], as MuPDF's `pdf_graft_page` and its
 * graft map do. What a page draws with goes in once for each source, however many pages use it
 * (#1099). A page's annotations and actions belong to one copy of the page and go in with each.
 */
internal class PageGrafter(private val editor: PdfEditor) {

    /** One source document, and what of it is in the target already. */
    private class Source(val document: PdfDocument) {
        /** Source object number to target number of each object that all copies share. */
        val shared = HashMap<Long, Long>()

        /** The optional content groups among [shared] that the target's `/OCProperties` does not list yet, if the source lists any. */
        val unlistedLayers = LinkedHashMap<Long, Long>()
        val hasLayers = "OCProperties" in document.catalog
        val pageNumbers: Set<Long> = document.pages.mapNotNullTo(HashSet()) { it.reference?.objectNumber }
        val form: PdfDictionary? = document.catalog.dict("AcroForm", document)
        val labels: PageLabelTree? = document.catalog.dict("PageLabels", document)?.let { PageLabelTree.parse(it, document) }
    }

    /** A copied top-level form field: [nodes] is it and its children, [pages] where its widgets are. */
    private class Field(val top: PdfReference, val nodes: List<PdfReference>, val fonts: Map<String, PdfObject>, val name: String?, val siblings: Siblings) {
        val pages = HashSet<Long>()
        var attached = false

        /** The widgets of [nodes] whose value the editor could not draw, though the source asks for it. */
        val undrawn = ArrayList<PdfReference>()
    }

    /**
     * The fields that one copy brings, and the name that each name of the source has in the target. Two
     * top-level fields of one name are one field (12.7.3.2), in the source as in the target.
     */
    private class Siblings {
        val names = HashMap<String, String>()
        val attached = HashMap<String, Int>()
    }

    private val sources = ArrayList<Source>()
    private val sourceOfPage = HashMap<Long, Source>()
    private val labelOfPage = HashMap<Long, PageLabelRange>()
    private val fields = ArrayList<Field>()

    /** The number of every page that [graft] made, whether the document has it now or not. */
    val copiedPages: Set<Long> get() = sourceOfPage.keys

    /** The label that the page [number] of the target had in its source, or null. */
    fun labelOf(number: Long): PageLabelRange? = labelOfPage[number]

    /**
     * Copies the pages [indices] of [document] and returns the references of the copies. A link
     * between two of them leads to the copy; one to any other page loses its destination. With
     * [outline], the bookmarks of the document join the target's, below one item of the title
     * [outlineTitle] when it is not null.
     */
    fun graft(document: PdfDocument, indices: List<Int>, outline: Boolean = false, outlineTitle: String? = null): List<PdfReference> {
        val pages = indices.map { i ->
            val page = document.pages.getOrNull(i) ?: throw IllegalArgumentException("Source has no page $i")
            page.reference ?: throw IllegalArgumentException("Source page $i has no indirect reference")
            page
        }
        if (pages.isEmpty()) return emptyList()
        val source = sources.firstOrNull { it.document === document } ?: Source(document).also(sources::add)
        // The page tree may name a page twice. Links lead to the first copy, and each copy has its own annotations.
        val first = LinkedHashMap<Long, Long>()
        val refs = pages.map { page ->
            val number = page.reference!!.objectNumber
            editor.allocateReference().also { if (number !in first) first[number] = it.objectNumber }
        }
        val (once, again) = pages.zip(refs).partition { (page, ref) -> first[page.reference!!.objectNumber] == ref.objectNumber }
        val main = Copy(source, first)
        main.copyPages(once)
        if (outline) main.copyOutline(outlineTitle, refs.first())
        for (pair in again) Copy(source, first + (pair.first.reference!!.objectNumber to pair.second.objectNumber)).copyPages(listOf(pair))
        for ((page, ref) in pages.zip(refs)) {
            sourceOfPage[ref.objectNumber] = source
            source.labels?.rangeAt(page.index)?.let { labelOfPage[ref.objectNumber] = it }
        }
        return refs
    }

    /** One call of [graft]: the objects that belong to its copies of the pages alone. */
    private inner class Copy(private val source: Source, pages: Map<Long, Long>) {
        private val refs: IndirectResolver = source.document
        private val local = HashMap(pages)
        private val queue = ArrayDeque<Triple<PdfObject, Long, Boolean>>()
        private val siblings = Siblings()

        /** Each field dictionary above a copied widget, by source number, with the children that came along. */
        private val kids = LinkedHashMap<Long, LinkedHashSet<PdfObject>>()

        fun copyPages(pages: List<Pair<PdfPage, PdfReference>>) {
            // Each annotation gets its number first, so one that names another, on any copied page, names the copy.
            val annotations = pages.map { (page, _) ->
                (page.dictionary.resolved("Annots", refs) as? PdfArray)?.items.orEmpty().map { item ->
                    val dict = missingAsNull { item.resolve(refs) } as? PdfDictionary
                    if (item is PdfReference && dict != null) local.getOrPut(item.objectNumber) { editor.allocateReference().objectNumber }
                    item to dict
                }
            }
            val tops = LinkedHashMap<Long, HashSet<Long>>()
            val directTops = ArrayList<Pair<PdfReference, Long>>()
            for ((i, pair) in pages.withIndex()) {
                val (page, ref) = pair
                val annots = ArrayList<PdfObject>()
                val written = HashSet<Long>()
                for ((item, dict) in annotations[i]) {
                    if (dict == null) continue
                    val number = (item as? PdfReference)?.objectNumber
                    val widget = dict.getName("Subtype", refs) == "Widget"
                    // A field is named by reference, so a widget written into /Annots becomes an object.
                    val target = number?.let { PdfReference(local.getValue(it), 0) } ?: if (widget) editor.allocateReference() else null
                    val body = withOwnTargets(dict)
                    if (target == null) { annots += remap(body, true); continue }
                    annots += target
                    if (!written.add(target.objectNumber)) continue
                    if (!widget) { queue.addLast(Triple(body, target.objectNumber, true)); continue }
                    val top = if (number != null) climb(dict, item) else null
                    val alone = top == null || top == number
                    if (alone) {
                        if (number != null) tops.getOrPut(number) { HashSet() }.add(ref.objectNumber) else directTops += target to ref.objectNumber
                    } else {
                        tops.getOrPut(top) { HashSet() }.add(ref.objectNumber)
                    }
                    val parentless = if (dict["Parent"] != null && alone) PdfDictionary(body.map - "Parent") else body
                    queue.addLast(Triple(if (alone) withFormDefaults(parentless) else parentless, target.objectNumber, true))
                }
                val out = LinkedHashMap<String, PdfObject>()
                for ((key, value) in pageDict(page).map) when (key) {
                    // The page's key into the source's /ParentTree goes too (#1100).
                    "Annots", "StructParents" -> {}
                    "AA" -> out[key] = remap(ownActions(value), true)
                    else -> out[key] = remap(value, false)
                }
                if (annots.isNotEmpty()) out["Annots"] = PdfArray(annots)
                editor.updateObject(ref, PdfDictionary(out))
            }
            for ((number, children) in kids) {
                val dict = missingAsNull { refs.resolve(PdfReference(number, 0)) } as? PdfDictionary ?: continue
                val kept = LinkedHashMap(dict.map)
                // The entries of a button's /Opt go by the place of its widgets in /Kids (12.7.4.2.3), so both keep their order.
                val all = (dict.resolved("Kids", refs) as? PdfArray)?.items.orEmpty()
                kept["Kids"] = PdfArray(all.filter { it in children }.distinct() + (children - all.toSet()))
                val options = if (isButton(dict)) dict.resolved("Opt", refs) as? PdfArray else null
                if (options != null) kept["Opt"] = PdfArray(options.items.filterIndexed { i, _ -> all.getOrNull(i)?.let { it in children } == true })
                val own = withOwnTargets(PdfDictionary(kept))
                queue.addLast(Triple(if (number in tops) withFormDefaults(own) else own, local.getValue(number), true))
            }
            val found = tops.map { (number, on) ->
                val nodes = LinkedHashSet<PdfReference>()
                // A stack of its own, as a chain of thousands of parents overflows the one of the thread.
                val open = arrayListOf(number)
                while (open.isNotEmpty()) {
                    val n = open.removeAt(open.lastIndex)
                    if (nodes.add(PdfReference(local.getValue(n), 0))) kids[n]?.toList()?.asReversed()?.forEach { open += (it as PdfReference).objectNumber }
                }
                nodes.toList() to on
            } + directTops.map { (ref, on) -> listOf(ref) to hashSetOf(on) }
            drain()
            val fonts = source.form?.dict("DR", refs)?.dict("Font", refs)
            val added = ArrayList<Field>()
            for ((nodes, on) in found) {
                val used = LinkedHashMap<String, PdfObject>()
                for (node in nodes) {
                    val name = fontNameOf(editor.effectiveObject(node.objectNumber) as? PdfDictionary) ?: continue
                    fonts?.get(name)?.let { used[name] = remap(it, false) }
                }
                val name = (editor.effectiveObject(nodes.first().objectNumber) as? PdfDictionary)?.getText("T", editor.effective)
                fields += Field(nodes.first(), nodes, used, name, siblings).also { it.pages += on; added += it }
            }
            drain()
            if (missingAsNull { source.form?.get("NeedAppearances")?.resolve(refs) } == PdfBoolean(true)) added.forEach(::drawValues)
        }

        /**
         * Draws the text and choice fields of [field] from their values. The source says by its `/NeedAppearances`
         * that the appearances are out of date (ISO 32000-1, 12.7.2, Table 218), and the flag stays behind, as
         * it would speak for the fields of the target too (#1404).
         */
        private fun drawValues(field: Field) {
            for (node in field.nodes) {
                val widget = editor.effectiveObject(node.objectNumber) as? PdfDictionary ?: continue
                if (FieldAppearance.fieldTypeOf(widget, editor.effective).let { it != "Tx" && it != "Ch" }) continue
                val rect = (widget.resolved("Rect", editor.effective) as? PdfArray)?.takeIf { it.size >= 4 }?.let { KiteRectangle.fromPdfArray(it) } ?: continue
                val look = FieldAppearance.fromValue(widget, rect.width, rect.height, editor.effective, form = null)
                if (look == null) { field.undrawn += node; continue }
                editor.updateObject(node, editor.withEntry(widget, "AP", PdfDictionary(linkedMapOf("N" to (editor.addObject(look) as PdfObject)))))
            }
        }

        /** Whether the field type that [field] has, or takes from a field above it, is a button (12.7.3.1). */
        private fun isButton(field: PdfDictionary): Boolean {
            var at = field
            repeat(MAX_DEPTH) {
                at.getName("FT", refs)?.let { return it == "Btn" }
                at = missingAsNull { at.resolved("Parent", refs) } as? PdfDictionary ?: return false
            }
            return false
        }

        /** Notes [widget] and the fields above it for the copy, and returns the number of the topmost one (12.7.3.1). */
        private fun climb(widget: PdfDictionary, item: PdfObject): Long {
            var child = item as PdfReference
            var dict = widget
            val seen = hashSetOf(child.objectNumber)
            while (true) {
                val parent = dict["Parent"] as? PdfReference ?: return child.objectNumber
                val above = missingAsNull { refs.resolve(parent) } as? PdfDictionary ?: return child.objectNumber
                if (!seen.add(parent.objectNumber)) return child.objectNumber
                local.getOrPut(parent.objectNumber) { editor.allocateReference().objectNumber }
                kids.getOrPut(parent.objectNumber) { LinkedHashSet() }.add(child)
                child = parent
                dict = above
            }
        }

        /** [field] with the `/DA` and `/Q` that it takes from the form of the source, which stays behind (12.7.3.3). */
        private fun withFormDefaults(field: PdfDictionary): PdfDictionary {
            if (field.getName("FT", refs) == "Sig") return field
            val out = LinkedHashMap(field.map)
            for (key in listOf("DA", "Q")) if (key !in out) source.form?.get(key)?.let { out[key] = it }
            return PdfDictionary(out)
        }

        /** The entries of [page] with what it inherits, without what names a part of the source that stays behind. */
        private fun pageDict(page: PdfPage): PdfDictionary {
            val m = LinkedHashMap(page.dictionary.map)
            // The parent is the target's page tree, and an article bead means nothing without its thread.
            m.remove("Parent")
            m.remove("B")
            m["Type"] = PdfName("Page")
            if ("MediaBox" !in m) m["MediaBox"] = editor.rectToArray(page.mediaBox)
            if ("CropBox" !in m && page.cropBox != page.mediaBox) m["CropBox"] = editor.rectToArray(page.cropBox)
            if ("Resources" !in m) page.resources?.let { m["Resources"] = it }
            if ("Rotate" !in m && page.rotation != 0) m["Rotate"] = PdfInt(page.rotation.toLong())
            return PdfDictionary(m)
        }

        /* ─── Destinations (#1098) ─── */

        /** [dict] with each destination and GoTo action as an explicit destination, or without it when its page stays behind. */
        private fun withOwnTargets(dict: PdfDictionary): PdfDictionary {
            if ("Dest" !in dict && "A" !in dict && "AA" !in dict) return dict
            val out = LinkedHashMap(dict.map)
            if ("Dest" in out) explicit(out.remove("Dest"))?.let { out["Dest"] = it }
            if ("A" in out) out.remove("A")?.let { action(it, 0) }?.let { out["A"] = it }
            out["AA"]?.let { out["AA"] = ownActions(it) }
            return PdfDictionary(out)
        }

        private fun ownActions(actions: PdfObject): PdfObject {
            val dict = missingAsNull { actions.resolve(refs) } as? PdfDictionary ?: return PdfNull
            return PdfDictionary(dict.map.mapNotNull { (key, value) -> action(value, 0)?.let { key to it } }.toMap())
        }

        /**
         * Each action that the source names by reference, and each array of them, as this copy names it, or
         * null for one that is left out. The chains of many actions may share their rest, so each is copied
         * once, as an object of its own: written out at each place, 18 levels of two `/Next` entries each
         * gave 14 MB. The reference holds a number below zero, which no source has, and [local] leads it to
         * the object of the target.
         */
        private val actions = HashMap<Long, PdfObject?>()

        private fun action(value: PdfObject, depth: Int): PdfObject? {
            if (depth > MAX_DEPTH) return null
            return if (value is PdfReference) once(value.objectNumber) { ownAction(value, depth) } else ownAction(value, depth)
        }

        /** The `/Next` entry [raw]: one action, or an array of them, which may be an object that many actions name (12.6.2). */
        private fun nextActions(raw: PdfObject, depth: Int): PdfObject? {
            val list = missingAsNull { raw.resolve(refs) } as? PdfArray ?: return action(raw, depth)
            fun own() = PdfArray(list.items.mapNotNull { action(it, depth) }).takeIf { it.items.isNotEmpty() }
            return if (raw is PdfReference) once(raw.objectNumber) { own() } else own()
        }

        /** What [make] gives for the object [number] of the source, copied once. */
        private fun once(number: Long, make: () -> PdfObject?): PdfObject? {
            if (number in actions) return actions[number]
            actions[number] = null // an action that leads back to itself ends there
            val own = make()
            if (own !is PdfDictionary && own !is PdfArray) return own.also { actions[number] = it }
            val copy = PdfReference(-1L - number, 0)
            val target = editor.allocateReference().objectNumber
            local[copy.objectNumber] = target
            queue.addLast(Triple(own, target, true))
            actions[number] = copy
            return copy
        }

        private fun ownAction(value: PdfObject, depth: Int): PdfObject? {
            val dict = missingAsNull { value.resolve(refs) } as? PdfDictionary ?: return null
            val next = dict["Next"]?.let { nextActions(it, depth + 1) }
            val out = LinkedHashMap(dict.map)
            out.remove("Next")
            if (dict.getName("S", refs) == "GoTo") {
                // The structure destination names the structure tree, which stays behind.
                out.remove("SD")
                out["D"] = explicit(dict["D"]) ?: return next.takeIf { dict.resolved("Next", refs) !is PdfArray }
            }
            next?.let { out["Next"] = it }
            return PdfDictionary(out)
        }

        /** The explicit destination of [raw] on a page that this call copies, or null. */
        private fun explicit(raw: PdfObject?): PdfArray? {
            val array = missingAsNull { source.document.explicitDestination(raw) } ?: return null
            val page = when (val first = array.items.firstOrNull()) {
                is PdfReference -> first
                is PdfInt, is PdfReal -> first.asLongOrNull()?.let { source.document.pages.getOrNull(it.toInt()) }?.reference
                else -> null
            } ?: return null
            if (page.objectNumber !in source.pageNumbers || page.objectNumber !in local) return null
            return PdfArray(listOf(page) + array.items.drop(1))
        }

        /* ─── Copying ─── */

        /**
         * [obj] with each reference pointing into the target, and the objects behind them queued. With
         * [own], [obj] belongs to one page: a dictionary or an array it names is copied for it, and
         * a stream once for the source.
         */
        private fun remap(obj: PdfObject, own: Boolean): PdfObject = when (obj) {
            is PdfReference -> target(obj, own)?.let { PdfReference(it, 0) } ?: PdfNull
            is PdfArray -> PdfArray(obj.items.map { remap(it, own) })
            is PdfDictionary -> remapped(obj, own)
            is PdfStream -> PdfStream(remapped(obj.dict, own), obj.rawBytes)
            else -> obj
        }

        /** The keys into the source's `/ParentTree` (14.7.4.4) would name other elements in the target (#1100). */
        private fun remapped(dict: PdfDictionary, own: Boolean): PdfDictionary {
            val out = LinkedHashMap<String, PdfObject>()
            for ((key, value) in dict.map) if (key != "StructParents" && key != "StructParent") out[key] = remap(value, own)
            return PdfDictionary(out)
        }

        private fun target(ref: PdfReference, own: Boolean): Long? {
            val number = ref.objectNumber
            if (own) local[number]?.let { return it }
            source.shared[number]?.let { return it }
            if (number in source.pageNumbers) return null
            val obj = missingAsNull { refs.resolve(PdfReference(number, 0)) } ?: return null
            if (obj is PdfStream && source.document.isLocked(obj)) {
                // A copy of the ciphertext would pass for the file itself (#1149).
                kiteWarn { "merge: object $number is encrypted and its document was opened without the password, so it is left out" }
                return null
            }
            val dict = obj as? PdfDictionary
            val type = dict?.getName("Type", refs)
            if (type == "Pages" || type == "Catalog" || type == "StructTreeRoot" || type == "StructElem") return null
            // An annotation of a page that stays behind.
            if (dict != null && "Subtype" in dict && (dict["P"] as? PdfReference)?.objectNumber.let { it != null && it in source.pageNumbers && it !in local }) return null
            val mine = own && obj !is PdfStream && type != "OCG" && type != "OCMD" && type != "Font"
            val new = editor.allocateReference().objectNumber
            (if (mine) local else source.shared)[number] = new
            if (type == "OCG" && source.hasLayers) source.unlistedLayers[number] = new
            queue.addLast(Triple(obj, new, mine))
            return new
        }

        private fun drain() {
            while (true) {
                val (obj, number, own) = queue.removeFirstOrNull() ?: return
                // The crypt filter a stream names belongs to its own file (7.4.10; #1108).
                editor.updateObject(PdfReference(number, 0), remap(Encryptor.withoutCryptFilter(obj, refs), own))
            }
        }

        /* ─── Bookmarks (#1098) ─── */

        fun copyOutline(title: String?, firstPage: PdfReference) {
            val root = source.document.catalog.dict("Outlines", refs) ?: return
            val seen = HashSet<Long>()
            var items = level(root, seen, 0)
            if (items.isEmpty()) return
            if (title != null) {
                val top = PdfDictionary(mapOf("Title" to PdfString(PdfText.encodeTextString(title)), "Dest" to PdfArray(listOf(firstPage, PdfName("Fit")))))
                items = listOf(Bookmark(top, items, true))
            }
            editor.appendOutline(items)
            drain()
        }

        private fun level(parent: PdfDictionary, seen: HashSet<Long>, depth: Int): List<Bookmark> {
            val out = ArrayList<Bookmark>()
            var at = parent["First"] as? PdfReference
            while (at != null && depth <= MAX_DEPTH && seen.add(at.objectNumber)) {
                val dict = missingAsNull { refs.resolve(at) } as? PdfDictionary ?: break
                val own = withOwnTargets(PdfDictionary(dict.map.filterKeys { it in BOOKMARK_KEYS }))
                out += Bookmark(remap(own, true) as PdfDictionary, level(dict, seen, depth + 1), (dict.getInt("Count", refs) ?: 0) > 0)
                at = dict["Next"] as? PdfReference
            }
            return out
        }
    }

    /** A copied outline item: its own entries, without the links to its neighbours. */
    internal class Bookmark(val entries: PdfDictionary, val children: List<Bookmark>, val open: Boolean) {
        /** The descendants that show when the item is open (ISO 32000-1, Table 153). */
        val shown: Int = children.size + children.sumOf { if (it.open) it.shown else 0 }
    }

    /**
     * Brings the form and the layers of the target in step with its pages, the numbers [order]: the
     * fields of a copied page are in `/AcroForm` while the page is in the document (#1101), and the
     * optional content groups of a copied page are in `/OCProperties` (#1102).
     */
    fun sync(order: Set<Long>) {
        val left = fields.filter { it.attached && it.pages.none(order::contains) }
        if (left.isNotEmpty()) {
            val nodes = left.flatMapTo(HashSet()) { it.nodes }
            editor.changeForm { form -> (PdfDictionary(form).resolved("Fields", editor.effective) as? PdfArray)?.let { form["Fields"] = PdfArray(it.items.filter { f -> f !in nodes }) } }
            for (field in left) {
                field.attached = false
                field.name?.let { field.siblings.attached[it] = field.siblings.attached.getValue(it) - 1 }
            }
        }
        val joining = fields.filter { !it.attached && it.pages.any(order::contains) }
        if (joining.isNotEmpty()) attach(joining)
        for (source in sources) if (source.unlistedLayers.isNotEmpty() && order.any { sourceOfPage[it] === source }) listLayers(source)
    }

    private fun attach(joining: List<Field>) = editor.changeForm { form ->
        val effective = editor.effective
        val list = (PdfDictionary(form).resolved("Fields", effective) as? PdfArray)?.items.orEmpty().toMutableList()
        val names = list.mapNotNullTo(HashSet()) { (missingAsNull { it.resolve(effective) } as? PdfDictionary)?.getText("T", effective) }
        val resources = LinkedHashMap(PdfDictionary(form).dict("DR", effective)?.map ?: emptyMap())
        val fonts = LinkedHashMap(PdfDictionary(resources).dict("Font", effective)?.map ?: emptyMap())
        for (field in joining) {
            field.attached = true
            list += field.top
            val top = editor.effectiveObject(field.top.objectNumber) as? PdfDictionary ?: continue
            // Two fields of one name are one field and share a value (12.7.3.2), so a taken name gets a number.
            // Fields that were one in the source stay one, so they take the same number.
            field.name?.let { name ->
                val siblings = field.siblings
                val given = siblings.names[name] ?: name
                val shared = siblings.attached[name] ?: 0
                val free = if (shared > 0 || given !in names) given else generateSequence(2) { it + 1 }.map { "${name}_$it" }.first { it !in names }
                names += free
                siblings.names[name] = free
                siblings.attached[name] = shared + 1
                if (free != top.getText("T", effective)) editor.updateObject(field.top, editor.withEntry(top, "T", PdfString(PdfText.encodeTextString(free))))
            }
            for ((name, font) in field.fonts) {
                val there = fonts[name]
                if (there == null || sameFont(there, font)) { if (there == null) fonts[name] = font; continue }
                val free = generateSequence(2) { it + 1 }.map { "${name}_$it" }.first { n -> fonts[n].let { it == null || sameFont(it, font) } }
                fonts[free] = font
                for (node in field.nodes) {
                    val dict = editor.effectiveObject(node.objectNumber) as? PdfDictionary ?: continue
                    if (fontNameOf(dict) != name) continue
                    val da = dict.getText("DA", effective) ?: continue
                    editor.updateObject(node, editor.withEntry(dict, "DA", PdfString(PdfText.encodeTextString(da.replace(DA_FONT) { "/$free${it.groupValues[2]}" }))))
                }
            }
        }
        form["Fields"] = PdfArray(list)
        // What the editor cannot draw is left to the reader, as for a value that it stores itself.
        val undrawn = joining.flatMap { it.undrawn }
        if (undrawn.isNotEmpty()) {
            editor.undrawnFields += undrawn.map { it.objectNumber }
            form["NeedAppearances"] = PdfBoolean(true)
        }
        if (fonts.isNotEmpty()) { resources["Font"] = PdfDictionary(fonts); form["DR"] = PdfDictionary(resources) }
    }

    /** Whether two font resources draw the same: one object, or the same standard font in the same encoding. */
    private fun sameFont(a: PdfObject, b: PdfObject): Boolean {
        if (a == b) return true
        val (x, y) = listOf(a, b).map { missingAsNull { it.resolve(editor.effective) } as? PdfDictionary ?: return false }
        if (x["FontDescriptor"] != null || y["FontDescriptor"] != null || x["DescendantFonts"] != null) return false
        return x.getName("BaseFont", editor.effective) == y.getName("BaseFont", editor.effective) &&
            x.resolved("Encoding", editor.effective) == y.resolved("Encoding", editor.effective)
    }

    private fun fontNameOf(field: PdfDictionary?): String? =
        field?.getText("DA", editor.effective)?.let { DA_FONT.find(it)?.groupValues?.get(1) }

    /** Adds the copied groups of [source] to the target's `/OCProperties`, in the state they have there (ISO 32000-1, 8.11.4). */
    private fun listLayers(source: Source) {
        val document = source.document
        val groups = LinkedHashMap(source.unlistedLayers)
        source.unlistedLayers.clear()
        val from = document.catalog.dict("OCProperties", document)?.dict("D", document)
        val off = missingAsNull { document.optionalContent }?.offByDefault.orEmpty()
        editor.changeCatalogDict("OCProperties") { properties ->
            val effective = editor.effective
            val config = LinkedHashMap(PdfDictionary(properties).dict("D", effective)?.map ?: emptyMap())
            fun add(map: LinkedHashMap<String, PdfObject>, key: String, more: List<PdfObject>) {
                if (more.isNotEmpty()) map[key] = PdfArray((PdfDictionary(map).resolved(key, effective) as? PdfArray)?.items.orEmpty() + more)
            }
            // Each array that is an object of its own counts once, as nested ones that share their parts would grow by a power of two per level.
            fun mapped(value: PdfObject?, depth: Int = 0, entered: HashSet<Long> = HashSet()): List<PdfObject> {
                if (value is PdfReference && !entered.add(value.objectNumber)) return emptyList()
                val array = value?.let { missingAsNull { it.resolve(document) } } as? PdfArray ?: return emptyList()
                return array.items.mapNotNull { item ->
                    val nested = if (item is PdfReference) groups[item.objectNumber]?.let { return@mapNotNull PdfReference(it, 0) } ?: item else item
                    when {
                        nested is PdfString -> nested
                        depth < MAX_DEPTH -> mapped(nested, depth + 1, entered).takeIf { inner -> inner.any { it !is PdfString } }?.let(::PdfArray)
                        else -> null
                    }
                }
            }
            add(properties, "OCGs", groups.values.map { PdfReference(it, 0) })
            val (hidden, shown) = groups.entries.partition { it.key.toString() in off }
            if (PdfDictionary(config).resolved("BaseState", effective) == PdfName("OFF")) add(config, "ON", shown.map { PdfReference(it.value, 0) })
            add(config, "OFF", hidden.map { PdfReference(it.value, 0) })
            add(config, "Order", mapped(from?.get("Order")).takeIf { order -> order.any { it !is PdfString } }.orEmpty())
            add(config, "Locked", mapped(from?.get("Locked")))
            add(config, "RBGroups", mapped(from?.get("RBGroups")))
            // The usage applications switch layers for the screen and for a print (8.11.4.4, Table 103).
            add(config, "AS", (from?.resolved("AS", document) as? PdfArray)?.items.orEmpty().mapNotNull { item ->
                val application = missingAsNull { item.resolve(document) } as? PdfDictionary ?: return@mapNotNull null
                val targets = mapped(application["OCGs"]).ifEmpty { return@mapNotNull null }
                val out = linkedMapOf<String, PdfObject>("OCGs" to PdfArray(targets))
                for (key in listOf("Event", "Category")) application.resolved(key, document)?.let { out[key] = it }
                PdfDictionary(out)
            })
            properties["D"] = PdfDictionary(config)
        }
    }

    private companion object {
        const val MAX_DEPTH = 64
        val BOOKMARK_KEYS = setOf("Title", "Dest", "A", "C", "F")

        /** The font name of a default appearance: `/Helv 12 Tf` (12.7.3.3). */
        val DA_FONT = Regex("""/([^\s/\[\]()<>]+)(\s+[-+.\d]+\s+Tf)""")

        fun PdfDictionary.dict(key: String, refs: IndirectResolver): PdfDictionary? = resolved(key, refs) as? PdfDictionary
    }
}
