package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.parser.PdfArray
import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfReference
import io.github.yuroyami.kitepdf.writer.PdfEditor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a copied page and a merged document keep of their source (#1098 to #1102). */
class MergeDocumentTest {

    private fun page(content: String, entries: String = "") =
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> /Contents $content $entries >>"

    private fun words(text: String) = TestPdf.stream("BT /F1 12 Tf 20 100 Td ($text) Tj ET")

    private fun merged(target: ByteArray, source: ByteArray, edit: PdfEditor.(PdfDocument) -> Unit = { mergeDocument(it) }): PdfDocument {
        val bytes = PdfDocument.open(target).edit().apply { edit(PdfDocument.open(source)) }
        val rewritten = PdfDocument.open(bytes.saveRewritten())
        // Both ways to save hold the same document.
        assertEquals(rewritten.pages.map { it.extractText() }, PdfDocument.open(bytes.saveIncremental()).pages.map { it.extractText() })
        return rewritten
    }

    /* ─── Links and bookmarks (#1098) ─── */

    private fun linked(name: String, sections: String = "/Names << /Dests << /Names [(section.1) [4 0 R /XYZ 0 150 null]] >> >>") = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R $sections /Outlines 10 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            page("5 0 R", "/Annots [7 0 R 8 0 R 9 0 R]"), page("6 0 R"), words("$name one"), words("$name two"),
            "<< /Type /Annot /Subtype /Link /Rect [0 0 20 20] /P 3 0 R /Dest [4 0 R /FitH 90] >>",
            "<< /Type /Annot /Subtype /Link /Rect [0 0 20 20] /A << /S /GoTo /D (section.1) >> >>",
            "<< /Type /Annot /Subtype /Link /Rect [0 0 20 20] /A << /S /URI /URI (https://example.org/) /Next << /S /GoTo /D (section.1) >> >> >>",
            "<< /Type /Outlines /First 11 0 R /Last 12 0 R /Count 3 >>",
            "<< /Title ($name chapter) /Parent 10 0 R /Next 12 0 R /First 13 0 R /Last 13 0 R /Count 1 /C [1 0 0] /F 2 /Dest [3 0 R /Fit] >>",
            "<< /Title ($name end) /Parent 10 0 R /Prev 11 0 R /A << /S /GoTo /D (section.1) >> >>",
            "<< /Title ($name section) /Parent 11 0 R /Dest (section.1) >>",
        ),
    )

    private fun PdfDocument.linkTargets(page: Int): List<PdfDestination?> = pages[page].annotations.map { annot ->
        annot.rawDestination?.let(::resolveDestination) ?: (annot.action as? PdfAction.GoTo)?.let { resolveDestination(it.destination) }
    }

    @Test
    fun links_inside_a_merged_document_lead_to_its_own_pages() {
        for (target in listOf(TestPdf.onePage(""), linked("first"))) {
            val doc = merged(target, linked("second"))
            val start = doc.pageCount - 2
            assertEquals("second one", doc.pages[start].extractText().trim())
            val (explicit, named) = doc.linkTargets(start)
            assertEquals(start + 1, explicit?.pageIndex)
            assertEquals(PdfDestination.ViewFit.FitH(90.0), explicit?.view)
            assertEquals(start + 1, named?.pageIndex)
            assertEquals(PdfDestination.ViewFit.XYZ(0.0, 150.0, null), named?.view)
            assertEquals("https://example.org/", doc.pages[start].annotations[2].uri)
        }
    }

    @Test
    fun a_link_of_one_copied_page_leads_nowhere_in_the_target() {
        val doc = merged(linked("first"), linked("second")) { appendPage(it, 0) }
        assertEquals(listOf(null, null), doc.linkTargets(2).take(2))
        val raw = doc.pages[2].annotations.map { it.raw }
        assertTrue(raw.take(2).none { "Dest" in it || "A" in it }, "$raw")
        assertEquals("https://example.org/", doc.pages[2].annotations[2].uri)
    }

    @Test
    fun the_bookmarks_of_both_documents_are_in_the_result() {
        val doc = merged(linked("first"), linked("second"))
        assertEquals(listOf("first chapter", "first end", "second chapter", "second end"), doc.bookmarks.map { it.title })
        val chapter = doc.bookmarks[2]
        assertEquals(2, doc.resolveDestination(chapter.rawDestination)?.pageIndex)
        assertTrue(chapter.bold)
        assertEquals("second section", chapter.children.single().title)
        assertEquals(3, doc.resolveDestination(chapter.children.single().rawDestination)?.pageIndex)
        assertEquals(6, doc.catalog.getDict("Outlines", doc)?.getInt("Count"))

        val under = merged(linked("first"), linked("second")) { mergeDocument(it, "Second paper") }
        assertEquals(listOf("first chapter", "first end", "Second paper"), under.bookmarks.map { it.title })
        assertEquals(2, under.resolveDestination(under.bookmarks[2].rawDestination)?.pageIndex)
        assertEquals(listOf("second chapter", "second end"), under.bookmarks[2].children.map { it.title })

        assertEquals(listOf("second chapter", "second end"), merged(TestPdf.onePage(""), linked("second")).bookmarks.map { it.title })
    }

    /* ─── Shared objects (#1099) ─── */

    private val shared = TestPdf.build(
        listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [${(5..24).joinToString(" ") { "$it 0 R" }}] /Count 20 /MediaBox [0 0 200 200] /Resources << /XObject << /Im 3 0 R >> >> >>") +
            TestPdf.Stream("/Type /XObject /Subtype /Image /Width 40 /Height 40 /BitsPerComponent 8 /ColorSpace /DeviceGray", ByteArray(1600) { it.toByte() }) +
            "<< /Type /Annot /Subtype /Square /Rect [1 1 5 5] /Contents (note) >>" +
            List(20) { "<< /Type /Page /Parent 2 0 R /Annots [4 0 R] >>" },
    )

    private fun PdfDocument.imageCount() = Regex("/Subtype\\s*/Image").findAll(rawBytes.map { (it.toInt() and 0xFF).toChar() }.joinToString("")).count()

    @Test
    fun an_image_of_twenty_pages_goes_in_once() {
        assertEquals(1, merged(TestPdf.onePage(""), shared).imageCount())
        assertEquals(1, merged(TestPdf.onePage(""), shared) { source -> source.pages.indices.forEach { appendPage(source, it) } }.imageCount())
    }

    @Test
    fun a_page_that_is_copied_twice_has_two_of_each_annotation() {
        val doc = merged(TestPdf.onePage(""), shared) { appendPage(it, 0); appendPage(it, 0) }
        assertEquals(2, doc.pages.drop(1).map { it.reference }.distinct().size)
        val annots = doc.pages.drop(1).map { (it.dictionary["Annots"]?.resolve(doc) as PdfArray).single() as PdfReference }
        assertEquals(2, annots.distinct().size)
        val edited = PdfDocument.open(doc.edit().apply { removeAnnotation(doc.pages[1], annots[0]) }.saveRewritten())
        assertEquals(listOf(0, 1), edited.pages.drop(1).map { it.annotations.size })
        assertEquals(1, doc.imageCount())
    }

    /* ─── Structure (#1100) ─── */

    @Test
    fun a_copied_page_has_no_key_into_the_structure_tree_of_the_target() {
        fun tagged(name: String) = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /MarkInfo << /Marked true >> /StructTreeRoot 6 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                page("4 0 R", "/StructParents 0 /Annots [5 0 R]"),
                TestPdf.stream("/H1 << /MCID 0 >> BDC BT /F1 12 Tf 20 100 Td ($name) Tj ET EMC"),
                "<< /Type /Annot /Subtype /Square /Rect [1 1 5 5] /StructParent 1 >>",
                "<< /Type /StructTreeRoot /K 7 0 R /ParentTree << /Nums [0 [7 0 R] 1 7 0 R] >> /ParentTreeNextKey 2 >>",
                "<< /Type /StructElem /S /H1 /P 6 0 R /Pg 3 0 R /K 0 /Alt ($name alt) >>",
            ),
        )
        val doc = merged(tagged("AAA"), tagged("BBB"))
        assertEquals(0, doc.pages[0].dictionary.getInt("StructParents"))
        assertFalse("StructParents" in doc.pages[1].dictionary)
        assertFalse("StructParent" in doc.pages[1].annotations.single().raw)
        assertFalse("BBB alt" in doc.rawBytes.decodeToString())
    }

    /* ─── Forms (#1101) ─── */

    private fun form(value: String, da: String = "/DA (/Helv 9 Tf 1 0 0 rg)", font: String = "Helvetica") = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [6 0 R 7 0 R 10 0 R] /Q 1 $da /DR << /Font << /Helv 12 0 R >> >> >> >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            page("5 0 R", "/Annots [6 0 R 8 0 R 11 0 R]"), page("5 0 R", "/Annots [9 0 R]"), words("form"),
            "<< /Type /Annot /Subtype /Widget /F 4 /FT /Tx /T (name) /V ($value) /Rect [10 10 100 30] >>",
            "<< /FT /Tx /T (person) /V (Jane) /Kids [8 0 R 9 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /F 4 /Parent 7 0 R /Rect [10 40 100 60] >>",
            "<< /Type /Annot /Subtype /Widget /F 4 /Parent 7 0 R /Rect [10 40 100 60] >>",
            "<< /T (group) /Kids [11 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /F 4 /FT /Tx /T (kid) /V (inner) /Parent 10 0 R /DA (/Helv 7 Tf 0 g) /Rect [10 70 100 90] >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /$font /Encoding /WinAnsiEncoding >>",
        ),
    )

    private fun PdfDocument.form(): PdfDictionary? = catalog.getDict("AcroForm", this)

    /** Every widget that `/Fields` reaches. */
    private fun PdfDocument.reachedWidgets(): Set<PdfReference> {
        val out = HashSet<PdfReference>()
        fun visit(ref: PdfReference) {
            val dict = resolve(ref) as PdfDictionary
            if (dict.getName("Subtype") == "Widget") out += ref
            dict.getArray("Kids", this)?.forEach { visit(it as PdfReference) }
        }
        form()?.getArray("Fields", this)?.forEach { visit(it as PdfReference) }
        return out
    }

    private fun PdfDocument.widgets(): Set<PdfReference> =
        pages.flatMapTo(HashSet()) { p -> p.dictionary.getArray("Annots", this)?.items.orEmpty().map { it as PdfReference } }

    @Test
    fun a_form_joins_a_document_without_one() {
        val doc = merged(TestPdf.onePage(""), form("Ada"))
        assertEquals(4, doc.widgets().size)
        assertEquals(doc.widgets(), doc.reachedWidgets())
        assertNotNull(doc.form()?.getDict("DR", doc)?.getDict("Font", doc)?.getDict("Helv", doc))
        assertEquals(listOf("group.kid" to "inner", "name" to "Ada", "person" to "Jane"), doc.formFields.map { it.fullyQualifiedName to it.value }.sortedBy { it.first })
        assertEquals(2, doc.formField("person")?.widgets?.size)
        assertEquals("/Helv 9 Tf 1 0 0 rg", doc.formField("name")?.defaultAppearance)

        val filled = PdfDocument.open(doc.edit().apply { setTextFieldValue(doc.formField("name")!!, "Bob") }.saveRewritten())
        val look = filled.formField("name")!!.widgetDict.getDict("AP", filled)!!.get("N")!!.resolve(filled) as io.github.yuroyami.kitepdf.core.parser.PdfStream
        val drawn = io.github.yuroyami.kitepdf.core.filters.FilterChain.decode(look).decodeToString()
        assertTrue("1 0 0 rg" in drawn && " 9 Tf" in drawn, drawn)
    }

    @Test
    fun two_forms_with_one_field_name_keep_two_values() {
        val doc = merged(form("Ada"), form("Bob", font = "Courier"))
        assertEquals("Ada", doc.formField("name")?.value)
        assertEquals("Bob", doc.formField("name_2")?.value)
        assertEquals("inner", doc.formField("group_2.kid")?.value)
        assertEquals(doc.widgets(), doc.reachedWidgets())
        // The two fonts of one name are two fonts, and each field names its own.
        val fonts = doc.form()!!.getDict("DR", doc)!!.getDict("Font", doc)!!
        assertEquals("Helvetica", fonts.getDict("Helv", doc)?.getName("BaseFont"))
        assertEquals("Courier", fonts.getDict("Helv_2", doc)?.getName("BaseFont"))
        assertEquals("/Helv_2 9 Tf 1 0 0 rg", doc.formField("name_2")?.defaultAppearance)
        assertEquals("/Helv_2 7 Tf 0 g", doc.formField("group_2.kid")?.defaultAppearance)
        val filled = PdfDocument.open(doc.edit().apply { setTextFieldValue(doc.formField("name_2")!!, "Eve") }.saveRewritten())
        assertEquals(listOf("Ada", "Eve"), listOf("name", "name_2").map { filled.formField(it)?.value })

        val same = merged(form("Ada"), form("Bob"))
        assertEquals(setOf("Helv"), same.form()!!.getDict("DR", same)!!.getDict("Font", same)!!.keys)
    }

    @Test
    fun a_page_that_is_not_in_the_document_leaves_no_field() {
        assertNull(merged(TestPdf.onePage(""), form("Ada")) { graftPage(it, 0) }.form())
        val doc = merged(form("Ada"), form("Bob")) { source ->
            val ref = appendPage(source, 0)
            setPageOrder(PdfDocument.open(form("Ada")).pages.map { it.reference!! })
            assertNotNull(ref)
        }
        assertEquals(3, doc.form()!!.getArray("Fields", doc)!!.size)
        assertFalse("Bob" in doc.rawBytes.decodeToString())
    }

    /* ─── Layers (#1102) ─── */

    private fun layered(hidden: String, shown: String, config: String = "/OFF [6 0 R] /Order [6 0 R [7 0 R]] /Locked [7 0 R]", state: String = "") = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [6 0 R 7 0 R] /D << $config $state >> >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Annots [5 0 R] /Resources << /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> " +
                "/Properties << /MC0 6 0 R /MC1 7 0 R >> >> >>",
            TestPdf.stream("/OC /MC0 BDC BT /F1 12 Tf 20 100 Td ($hidden) Tj ET EMC /OC /MC1 BDC BT /F1 12 Tf 20 60 Td ($shown) Tj ET EMC"),
            "<< /Type /Annot /Subtype /Square /F 4 /Rect [1 1 5 5] /OC 6 0 R >>",
            "<< /Type /OCG /Name ($hidden) >>", "<< /Type /OCG /Name ($shown) >>",
        ),
    )

    private fun drawn(doc: PdfDocument, page: Int): List<String> =
        TestPdf.calls(doc.rawBytes, page).filterIsInstance<io.github.yuroyami.kitepdf.core.render.RecordingCanvas.Call.Glyphs>().map { it.text }

    @Test
    fun a_layer_keeps_the_state_of_its_source() {
        val source = layered("HIDDENLAYER", "SHOWNLAYER")
        val alone = merged(TestPdf.onePage(""), source)
        assertEquals(listOf("SHOWNLAYER"), drawn(alone, 1))
        assertEquals(listOf("HIDDENLAYER", "SHOWNLAYER"), alone.optionalContent?.groups?.map { it.name })
        val hidden = alone.optionalContent!!.offByDefault.single()
        assertEquals(hidden, (alone.pages[1].annotations.single().raw["OC"] as PdfReference).objectNumber.toString())
        assertEquals(1, alone.optionalContent!!.locked.size)

        for (config in listOf("/OFF [6 0 R]", "/BaseState /OFF /ON [7 0 R]")) {
            val doc = merged(layered("A", "B", config), source)
            assertEquals(listOf("B"), drawn(doc, 0), config)
            assertEquals(listOf("SHOWNLAYER"), drawn(doc, 1), config)
            assertEquals(listOf("A", "B", "HIDDENLAYER", "SHOWNLAYER"), doc.optionalContent!!.groups.map { it.name })
        }
    }

    /* ─── Appearances (#1404) ─── */

    /** Two fields whose appearances draw STALECITY, with the flag [need] that calls them old. */
    private fun staleForm(need: Boolean, city: String = "(NEWCITY)") = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R 5 0 R] /NeedAppearances $need /DA (/Helv 10 Tf 0 g) /DR << /Font << /Helv 7 0 R >> >> >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [4 0 R 5 0 R] >>",
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (city) /V $city /Rect [10 150 110 170] /F 4 /AP << /N 6 0 R >> >>",
            "<< /Type /Annot /Subtype /Widget /FT /Ch /Ff 131072 /T (choice) /Opt [[(b) (Beta)]] /V (b) /Rect [10 100 110 120] /F 4 /AP << /N 6 0 R >> >>",
            TestPdf.stream("BT /Helv 10 Tf 2 5 Td (STALECITY) Tj ET", "/Type /XObject /Subtype /Form /BBox [0 0 100 20] /Resources << /Font << /Helv 7 0 R >> >>"),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        ),
    )

    private fun PdfDocument.shown(page: Int) = PdfDocument.open(edit().apply { flatten() }.saveRewritten()).pages[page].extractText()

    private val PdfDocument.asksForAppearances get() = acroForm?.needAppearances == true

    @Test
    fun a_merged_field_whose_appearance_is_out_of_date_shows_its_value() {
        for (target in listOf(TestPdf.onePage(""), staleForm(need = false, city = "(TARGET)"))) {
            val doc = merged(target, staleForm(need = true))
            assertFalse(doc.asksForAppearances, "the flag would speak for the fields of the target")
            val text = doc.shown(1)
            assertTrue("NEWCITY" in text && "Beta" in text && "STALECITY" !in text, text)
            if (doc.formFields.size > 2) assertTrue("STALECITY" in doc.shown(0), "a field of the target keeps its look")
        }
        assertTrue("STALECITY" in merged(TestPdf.onePage(""), staleForm(need = false)).shown(1), "without the flag the look is right")
    }

    @Test
    fun a_merged_value_that_no_standard_font_can_draw_is_left_to_the_reader() {
        val doc = merged(TestPdf.onePage(""), staleForm(need = true, city = "<FEFF041F>"))
        assertTrue(doc.asksForAppearances)
        assertEquals("\u041F", doc.formField("city")!!.value)
        // A copy that is not in the document asks for nothing.
        val unplaced = merged(TestPdf.onePage(""), staleForm(need = true, city = "<FEFF041F>")) { graftPage(it, 0) }
        assertFalse(unplaced.asksForAppearances)
    }

    /* ─── Damaged and hostile sources ─── */

    /** One page whose link starts [action], object 5, with the objects of [more] after it. */
    private fun withAction(vararg more: String, catalog: String = "") = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R $catalog >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", page("4 0 R", "/Annots [<< /Type /Annot /Subtype /Link /Rect [0 0 20 20] /A 5 0 R >>]"), words("x"),
        ) + more,
    )

    @Test
    fun actions_that_share_their_rest_are_copied_once() {
        val levels = 30
        val chain = Array(levels) { "<< /S /URI /URI (https://example.org/$it) /Next [${6 + it} 0 R ${6 + it} 0 R] >>" } + "<< /S /URI /URI (https://example.org/end) >>"
        val doc = merged(TestPdf.onePage(""), withAction(*chain))
        assertTrue(doc.rawBytes.size < 20_000, "${doc.rawBytes.size} bytes")
        assertEquals("https://example.org/0", doc.pages[1].annotations.single().uri)
        assertEquals(1, Regex("example.org/end").findAll(doc.rawBytes.decodeToString()).count())
        // A chain that leads back to its start ends there, and an action to a page left behind gives way to the next one.
        val loop = merged(TestPdf.onePage(""), withAction("<< /S /URI /URI (a:b) /Next 6 0 R >>", "<< /S /URI /URI (c:d) /Next 5 0 R >>"))
        assertEquals("a:b", loop.pages[1].annotations.single().uri)
        val skipped = merged(TestPdf.onePage(""), withAction("<< /S /GoTo /D [99 0 R /Fit] /Next 6 0 R >>", "<< /S /URI /URI (c:d) >>"))
        assertEquals("c:d", skipped.pages[1].annotations.single().uri)
    }

    @Test
    fun an_array_of_actions_that_is_an_object_is_copied_once() {
        fun uri(name: String, next: String = "") = "<< /S /URI /URI (https://example.org/$name) $next >>"
        fun pair(name: String, next: Int) = "[${uri("$name/a", "/Next $next 0 R")} ${uri("$name/b", "/Next $next 0 R")}]"
        // Each level names the next one twice, and the last names itself.
        val levels = 40
        val doc = merged(TestPdf.onePage(""), withAction(uri("start", "/Next 6 0 R"), *Array(levels) { pair("$it", minOf(7 + it, 5 + levels)) }))
        assertTrue(doc.rawBytes.size < 20_000, "${doc.rawBytes.size} bytes")
        assertEquals("https://example.org/start", doc.pages[1].annotations.single().uri)
        val text = doc.rawBytes.decodeToString()
        for (level in 0 until levels) assertEquals(1, Regex("example.org/$level/b").findAll(text).count(), "level $level")
        val first = doc.pages[1].annotations.single().raw.getDict("A", doc)?.getArray("Next", doc)
        assertEquals(2, first?.items?.size)
        // An array cannot stand for an action to a page left behind, however it is written.
        val skipped = merged(TestPdf.onePage(""), withAction("<< /S /GoTo /D [99 0 R /Fit] /Next 6 0 R >>", "[${uri("next")}]"))
        assertNull(skipped.pages[1].annotations.single().action)
    }

    @Test
    fun an_order_of_layers_that_shares_its_parts_is_copied_once() {
        val levels = 30
        fun source() = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [5 0 R] /D << /Order 6 0 R >> >> >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                page("4 0 R", "/Annots [<< /Type /Annot /Subtype /Square /Rect [1 1 5 5] /OC 5 0 R >>]"), words("x"), "<< /Type /OCG /Name (Layer) >>",
            ) + List(levels) { "[${7 + it} 0 R ${7 + it} 0 R]" } + "[5 0 R]",
        )
        val doc = merged(TestPdf.onePage(""), source())
        assertTrue(doc.rawBytes.size < 20_000, "${doc.rawBytes.size} bytes")
        assertEquals(listOf("Layer"), doc.optionalContent?.groups?.map { it.name })
    }

    @Test
    fun a_field_below_thousands_of_others_is_copied() {
        val levels = 10_000
        val doc = merged(
            TestPdf.onePage(""),
            TestPdf.build(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [6 0 R] >> >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", page("4 0 R", "/Annots [5 0 R]"), words("x"),
                    "<< /Type /Annot /Subtype /Widget /FT /Tx /Rect [10 10 100 30] /Parent ${5 + levels} 0 R >>",
                ) + List(levels) { "<< /Kids [${if (it == levels - 1) 5 else 7 + it} 0 R] ${if (it == 0) "/T (deep)" else "/Parent ${5 + it} 0 R"} >>" },
            ),
        )
        assertEquals(1, doc.form()!!.getArray("Fields", doc)!!.size)
    }

    @Test
    fun a_document_without_pages_adds_nothing() {
        val empty = TestPdf.build(listOf("<< /Type /Catalog /Pages 2 0 R /Outlines << /First 3 0 R >> >>", "<< /Type /Pages /Kids [] /Count 0 >>", "<< /Title (x) >>"))
        assertEquals(1, merged(TestPdf.onePage(""), empty) { mergeDocument(it, "Empty") }.pageCount)
    }

    /* ─── Fields that belong together ─── */

    /** Two radio buttons, whose widgets are on the page in the other order than in `/Kids`, the second on page 2 when [apart]. */
    private fun radios(apart: Boolean) = TestPdf.build(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [6 0 R] >> >>", "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            page("5 0 R", if (apart) "/Annots [7 0 R]" else "/Annots [8 0 R 7 0 R]"), page("5 0 R", if (apart) "/Annots [8 0 R]" else ""), words("x"),
            "<< /FT /Btn /Ff 32768 /T (color) /Opt [(Red) (Blue)] /Kids [7 0 R 8 0 R] >>",
        ) + List(2) { "<< /Type /Annot /Subtype /Widget /F 4 /Parent 6 0 R /AS /Off /Rect [${10 + 40 * it} 10 ${30 + 40 * it} 30] /AP << /N << /$it 9 0 R /Off 9 0 R >> >> >>" } +
            TestPdf.stream("", "/Type /XObject /Subtype /Form /BBox [0 0 20 20]"),
    )

    private fun PdfDocument.choose(value: String): Map<Double, String?> {
        val doc = PdfDocument.open(edit().apply { setButtonValue(formField("color")!!, value) }.saveRewritten())
        return doc.pages.flatMap { it.annotations }.associate { it.rect.left to it.raw.getName("AS") }
    }

    @Test
    fun a_copied_radio_button_keeps_its_export_value() {
        val together = merged(TestPdf.onePage(""), radios(apart = false))
        assertEquals(mapOf(10.0 to "0", 50.0 to "Off"), together.choose("Red"))
        assertEquals(mapOf(10.0 to "Off", 50.0 to "1"), together.choose("Blue"))
        val second = merged(TestPdf.onePage(""), radios(apart = true)) { appendPage(it, 1) }
        assertEquals(mapOf(50.0 to "1"), second.choose("Blue"))
        assertEquals(1, second.formField("color")!!.fieldDict.getArray("Opt", second)!!.size)
    }

    @Test
    fun fields_that_share_a_name_in_the_source_share_the_new_one() {
        fun doc(vararg values: String) = TestPdf.build(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [${values.indices.joinToString(" ") { "${5 + it} 0 R" }}] >> >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                page("4 0 R", "/Annots [${values.indices.joinToString(" ") { "${5 + it} 0 R" }}]"), words("x"),
            ) + values.mapIndexed { i, v -> "<< /Type /Annot /Subtype /Widget /F 4 /FT /Tx /T (name) /V ($v) /Rect [10 ${10 + 30 * i} 100 ${30 + 30 * i}] >>" },
        )
        fun names(doc: PdfDocument) = doc.form()!!.getArray("Fields", doc)!!.map { (doc.resolve(it as PdfReference) as PdfDictionary).getText("T", doc) }
        assertEquals(listOf("name", "name", "name"), names(merged(TestPdf.onePage(""), doc("a", "a", "a"))))
        assertEquals(listOf("name", "name_2", "name_2"), names(merged(doc("b"), doc("a", "a"))))
        assertEquals(listOf("name", "name_2", "name_2", "name_3", "name_3"), names(merged(doc("b"), doc("a", "a")) { mergeDocument(it); mergeDocument(it) }))
    }
}
