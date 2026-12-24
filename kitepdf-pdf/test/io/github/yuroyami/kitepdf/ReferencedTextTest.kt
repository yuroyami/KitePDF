package io.github.yuroyami.kitepdf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** A string that a dictionary stores as an object of its own reads as one written in place (ISO 32000-1, 7.3.10; #1164). */
class ReferencedTextTest {

    /** Collects values: written in place, as objects of their own, or as references to no object. */
    private enum class Form { DIRECT, REFERENCED, MISSING }

    private class Objects(val form: Form, val first: Int) {
        val extra = ArrayList<Any>()
        fun v(value: String): String = when (form) {
            Form.DIRECT -> value
            Form.REFERENCED -> { extra.add(value); "${first + extra.size - 1} 0 R" }
            Form.MISSING -> "999 0 R"
        }
    }

    private fun document(form: Form): PdfDocument {
        val o = Objects(form, first = 11)
        fun v(value: String) = o.v(value)
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R /Lang ${v("(en-GB)")} /PageMode ${v("/UseOC")} /PageLayout ${v("/OneColumn")} /Outlines 4 0 R /AcroForm << /Fields [5 0 R] /DA ${v("(/Helv 9 Tf)")} >> " +
                "/PageLabels << /Nums [0 << /S ${v("/D")} /P ${v("(A-)")} /St ${v("7")} >>] >> " +
                "/Names << /EmbeddedFiles << /Names [${v("(key)")} 7 0 R] >> >> /Threads [<< /I << /Title ${v("(Thread)")} >> >>] " +
                "/ViewerPreferences << /HideToolbar ${v("true")} /Direction ${v("/R2L")} /NumCopies ${v("3")} >> /MarkInfo << /Marked ${v("true")} >> " +
                "/OCProperties << /OCGs [8 0 R] /D << /Name ${v("(Config)")} /BaseState ${v("/OFF")} >> /Configs [<< /Name ${v("(Print)")} >>] >> >>",
            "<< /Type /Pages /Kids [3 0 R] /Count ${v("1")} >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [6 0 R 5 0 R 9 0 R] >>",
            "<< /First 10 0 R /Last 10 0 R /Count 1 >>",
            "<< /Type /Annot /Subtype /Widget /Rect [0 0 90 15] /FT ${v("/Tx")} /T ${v("(name)")} /DA ${v("(/Helv 7 Tf)")} /V ${v("(value)")} /TU ${v("(tip)")} /Ff ${v("2")} /MaxLen ${v("5")} >>",
            "<< /Type /Annot /Subtype /Link /Rect [0 0 9 9] /Contents ${v("(a note)")} /A << /S ${v("/URI")} /URI ${v("(https://example.org/)")} /IsMap ${v("true")} >> >>",
            "<< /Type /Filespec /UF ${v("(data.txt)")} /F ${v("(data.txt)")} /Desc ${v("(some data)")} >>",
            "<< /Type /OCG /Name ${v("(Layer)")} >>",
            "<< /Type /Annot /Subtype /Link /Rect [0 0 9 9] /A << /S /GoToR /F << /F ${v("(other.pdf)")} >> /D [0 /Fit] /NewWindow ${v("true")} >> >>",
            "<< /Title ${v("(Chapter one)")} /Parent 4 0 R /Count ${v("-2")} /F ${v("3")} /Dest [3 0 R /Fit] >>",
        )
        val info = "/Info << /Title ${v("(Indirect title)")} /Author ${v("(An author)")} /CreationDate ${v("(D:20240102030405Z)")} /Trapped ${v("/True")} /Custom ${v("(more)")} >>"
        val pdf = StringBuilder("%PDF-1.7\n")
        for ((i, body) in (objects + o.extra).withIndex()) pdf.append("${i + 1} 0 obj $body endobj\n")
        pdf.append("trailer << /Root 1 0 R $info >>\n")
        return PdfDocument.open(pdf.toString().encodeToByteArray())
    }

    private fun reads(doc: PdfDocument): Map<String, Any?> {
        val field = doc.formFields.single()
        val bookmark = doc.bookmarks.single()
        val file = doc.attachments.singleOrNull()
        val link = doc.pages[0].annotations[0]
        val remote = doc.pages[0].annotations[2].action as? PdfAction.GoToR
        val layers = doc.optionalContent!!
        return linkedMapOf(
            "title" to doc.info.title, "metadata title" to doc.metadata.title, "author" to doc.info.author, "date" to doc.info.creationDate?.toString(),
            "trapped" to doc.info.trapped, "custom" to doc.info.custom["Custom"], "language" to doc.language, "mode" to doc.pageMode, "layout" to doc.pageLayout,
            "bookmark" to bookmark.title, "bookmark count" to bookmark.count, "bold" to bookmark.bold,
            "field" to field.fullyQualifiedName, "DA" to field.defaultAppearance, "value" to field.value, "tooltip" to field.tooltip,
            "type" to field.type, "flags" to field.flags, "length" to field.maxLength, "form DA" to doc.acroForm?.defaultAppearance,
            "label" to doc.pages[0].label, "attachment" to file?.filename, "key" to file?.name, "description" to file?.description,
            "note" to link.contents, "uri" to link.uri, "map" to (link.action as? PdfAction.Uri)?.isMap,
            "remote file" to remote?.filename, "window" to remote?.newWindow,
            "layer" to layers.groups.single().name, "config" to layers.defaultConfigName, "configs" to layers.configurations, "off" to layers.offByDefault,
            "thread" to doc.articleThreads.single().title, "toolbar" to doc.viewerPreferences.hideToolbar, "direction" to doc.viewerPreferences.direction,
            "copies" to doc.viewerPreferences.numCopies, "marked" to doc.markInfo?.marked,
        )
    }

    @Test
    fun a_referenced_value_reads_as_a_direct_one() {
        val direct = reads(document(Form.DIRECT))
        assertEquals(direct, reads(document(Form.REFERENCED)))
        assertEquals("Indirect title", direct["title"])
        assertEquals("A-7", direct["label"])
        assertEquals("https://example.org/", direct["uri"])
        assertEquals("data.txt", direct["attachment"])
        assertEquals("Chapter one", direct["bookmark"])
        assertEquals("/Helv 7 Tf", direct["DA"])
        assertEquals("Layer", direct["layer"])
    }

    @Test
    fun a_reference_to_no_object_reads_as_absent() {
        val missing = reads(document(Form.MISSING))
        for (key in listOf("title", "author", "date", "custom", "language", "DA", "value", "tooltip", "length", "form DA", "attachment", "uri", "config", "thread")) {
            assertNull(missing[key], key)
        }
        assertEquals("", missing["bookmark"])
        assertEquals("", missing["note"])
        assertEquals(0, missing["flags"])
    }

    @Test
    fun the_entries_of_the_encryption_dictionary_may_be_references() {
        val pdf = EncryptedPdf(2, 3, "")
        val bytes = pdf.build(EncryptedPdf.onePage + TestPdf.Stream("", pdf.rc4(4, "BT /F1 12 Tf 20 100 Td (PAGE1) Tj ET".encodeToByteArray())))
        val text = bytes.map { (it.toInt() and 0xFF).toChar() }.toCharArray().concatToString()
        val o = Regex("/O (<[0-9a-f]+>)").find(text)!!.groupValues[1]
        val u = Regex("/U (<[0-9a-f]+>)").find(text)!!.groupValues[1]
        val moved = text.substringBefore("xref\n0").replace("/O $o", "/O 8 0 R").replace("/U $u", "/U 9 0 R") +
            "8 0 obj $o endobj\n9 0 obj $u endobj\ntrailer" + text.substringAfterLast("trailer").substringBefore("startxref")
        val doc = PdfDocument.open(ByteArray(moved.length) { moved[it].code.toByte() })
        assertEquals("PAGE1", doc.pages[0].extractText().trim())
    }

    @Test
    fun a_script_in_a_referenced_string_runs() {
        val doc = PdfDocument.open(TestPdf.onePage("", catalogEntries = "/OpenAction << /S /JavaScript /JS 5 0 R >>", extra = listOf("(app.alert(1))")))
        assertEquals("app.alert(1)", assertIs<PdfAction.JavaScript>(doc.openAction).script)
    }
}
