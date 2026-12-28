package io.github.yuroyami.kitepdf

import io.github.yuroyami.kitepdf.core.render.RecordingCanvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Damaged files cost about as much as whole ones of their size. */
class DamagedInputTest {

    private fun damaged(size: Int, body: String, header: Boolean = true): ByteArray {
        val sb = StringBuilder("%PDF-1.4\n1 0 obj\n<</Type/Catalog/Pages 2 0 R>>\nendobj\n2 0 obj\n<</Type/Pages/Kids[3 0 R]/Count 1>>\nendobj\n" +
            "3 0 obj\n<</Type/Page/Parent 2 0 R/MediaBox[0 0 9 9]>>\nendobj\n")
        var i = 10
        while (sb.length < size) { if (header) sb.append(i++).append(" 0 obj"); sb.append(body) }
        return sb.toString().encodeToByteArray()
    }

    private fun millis(block: () -> Unit): Long = TimeSource.Monotonic.markNow().also { block() }.elapsedNow().inWholeMilliseconds

    @Test
    fun unclosed_strings_and_comments_do_not_read_the_file_again_for_each_object() {
        for (body in listOf("(\n", "<\n", "% ", " 5 (\n", "<</A 1>> (\n", " (\nstream ", "[(\n")) {
            val file = damaged(400_000, body)
            val took = millis { assertEquals(1, PdfDocument.open(file).pageCount, body) }
            assertTrue(took < 5_000, "$body took $took ms")
        }
        val trailers = damaged(400_000, "trailer(\n", header = false)
        assertTrue(millis { assertEquals(1, PdfDocument.open(trailers).pageCount) } < 5_000)
    }

    @Test
    fun an_object_after_cut_off_ones_is_still_found() {
        val rest = "9000 0 obj\n<</Type/Catalog/Pages 9001 0 R>>\nendobj\n9001 0 obj\n<</Type/Pages/Kids[9002 0 R 3 0 R]/Count 2>>\nendobj\n" +
            "9002 0 obj\n<</Type/Page/Parent 9001 0 R/MediaBox[0 0 9 9]/Contents 9003 0 R>>\nendobj\n" +
            "9003 0 obj\n<</Length 4>>\nstream\nq  Q\nendstream\nendobj\ntrailer\n<</Root 9000 0 R>>\n"
        // One cut-off object, and enough of them to spend what a repair reads freely.
        for (size in listOf(210, 100_000)) {
            val doc = PdfDocument.open(damaged(size, "(\n") + "\n$rest".encodeToByteArray())
            assertEquals(2, doc.pageCount, "$size")
            assertEquals("q  Q", doc.pages[0].contentBytes.decodeToString(), "$size")
        }
    }

    /** The words of the format can stand in the strings of the objects after the damage. */
    @Test
    fun a_string_with_a_keyword_in_it_does_not_cut_its_object_off() {
        val rest = "9000 0 obj\n<</Type/Catalog/Pages 9001 0 R/A(a stream of <<obj>> stream )>>\nendobj\n" +
            "9001 0 obj\n<</Type/Pages/Kids[9002 0 R 3 0 R]/Count 2/B(an obj here)>>\nendobj\n" +
            "9002 0 obj\n<</Type/Page/Parent 9001 0 R/MediaBox[0 0 9 9]/T(>>stream\n)/Contents 9003 0 R>>\nendobj\n" +
            "9003 0 obj\n<</X(no stream )/Length 9>>\nstream\nq 1 0 obj Q\nendstream\nendobj\ntrailer\n<</Root 9000 0 R>>\n"
        for (size in listOf(210, 100_000)) {
            val doc = PdfDocument.open(damaged(size, "(\n") + "\n$rest".encodeToByteArray())
            assertEquals(2, doc.pageCount, "$size")
            assertEquals("q 1 0 obj Q", doc.pages[0].contentBytes.decodeToString(), "$size")
        }
    }

    /* ─── Form data ─── */

    private val form = TestPdf.onePage(
        "q Q", pageEntries = "/Annots [5 0 R]", catalogEntries = "/AcroForm << /Fields [5 0 R] /DA (/Helv 12 Tf 0 g) >>",
        extra = listOf("<< /Type /Annot /Subtype /Widget /FT /Tx /T (name) /Rect [20 100 120 120] /F 4 /P 3 0 R >>"),
    )

    /** The names an import could not place, and the value of the field `name` after it. */
    private fun imported(fdf: String): Pair<List<String>, String?> {
        val editor = PdfDocument.open(form).edit()
        val missing = editor.importFormData(fdf.encodeToByteArray())
        return missing to PdfDocument.open(editor.saveIncremental()).formField("name")!!.value
    }

    private fun fdf(fields: String, objects: String) = "%FDF-1.2\n1 0 obj << /FDF << /Fields [$fields] >> >> endobj\n$objects trailer << /Root 1 0 R >>"

    @Test
    fun a_field_that_is_its_own_child_is_read_once() {
        assertEquals(emptyList<String>() to "x", imported(fdf("2 0 R << /T (name) /V (x) >>", "2 0 obj << /T (a) /Kids [2 0 R] >> endobj\n")))
        val doubled = (2..40).joinToString("\n") { "$it 0 obj << /T (a) /Kids [${it + 1} 0 R ${it + 1} 0 R] >> endobj" }
        assertEquals(emptyList<String>() to "x", imported(fdf("2 0 R << /T (name) /V (x) >>", "$doubled\n")))
        assertEquals(listOf("a.v"), imported(fdf("2 0 R 3 0 R", "2 0 obj << /T (a) /Kids [4 0 R] >> endobj 3 0 obj << /T (b) /Kids [4 0 R] >> endobj 4 0 obj << /T (v) /V (y) >> endobj\n")).first)
    }

    @Test
    fun deeply_nested_fields_do_not_fill_the_stack() {
        val chain = (2..20_000).joinToString("\n") { "$it 0 obj << /T (a) /Kids [${it + 1} 0 R] >> endobj" }
        assertEquals("x", imported(fdf("2 0 R << /T (name) /V (x) >>", "$chain\n")).second)
        val open = "<field name=\"a\">".repeat(20_000)
        val text = "<b>".repeat(20_000) + "x" + "</b>".repeat(20_000)
        val xfdf = "<xfdf><fields><field name=\"name\"><value>$text</value></field>$open${"</field>".repeat(20_000)}</fields></xfdf>"
        assertEquals(emptyList<String>() to "x", imported(xfdf))
    }

    @Test
    fun form_data_with_unclosed_strings_is_read_in_time() {
        for (body in listOf("(\n", "<</A 1>>stream\n")) {
            val sb = StringBuilder(fdf("<< /T (name) /V (x) >>", ""))
            var i = 10
            while (sb.length < 400_000) sb.append("\n").append(i++).append(" 0 obj").append(body)
            val took = millis { assertEquals(emptyList<String>() to "x", imported(sb.toString())) }
            assertTrue(took < 5_000, "$body took $took ms")
        }
    }

    /** Fields that repeat one long name or share one long value cost what the file holds, and not that for each field. */
    @Test
    fun a_long_name_or_value_over_many_fields_is_not_copied_for_each() {
        val kids = (0 until 20_000).joinToString("") { "<</T(k$it)/V 4 0 R>>" }
        for ((name, value) in listOf("n".repeat(60_000) to "v", "n" to "v".repeat(300_000))) {
            val file = fdf("2 0 R", "2 0 obj << /T ($name) /Kids [$kids] >> endobj 4 0 obj ($value) endobj\n")
            val values = FormData.parse(file.encodeToByteArray())
            assertTrue(values.isNotEmpty())
            assertTrue(values.sumOf { it.first.length.toLong() } <= (1L shl 24) + 16L * file.length)
            assertEquals(1, values.map { it.second.single() }.fold(ArrayList<String>()) { seen, v -> if (seen.none { it === v }) seen.add(v); seen }.size)
        }
    }

    @Test
    fun a_shared_list_of_values_is_read_once() {
        val kids = (0 until 20_000).joinToString("") { "<</T(k$it)/V 4 0 R>>" }
        val file = fdf("2 0 R", "2 0 obj << /T (n) /Kids [$kids] >> endobj 4 0 obj [${"(a)".repeat(10_000)}] endobj\n")
        val values = FormData.parse(file.encodeToByteArray())
        assertEquals(20_000, values.size)
        assertTrue(values.all { it.second === values[0].second } && values[0].second.size == 10_000)
    }

    @Test
    fun many_long_names_all_come_through() {
        val fields = (0 until 100_000).joinToString("") { "<</T(${"n".repeat(163)}${it.toString().padStart(7, '0')})/V(x)>>" }
        assertEquals(100_000, FormData.parse(fdf(fields, "").encodeToByteArray()).size)
    }

    /* ─── Paths ─── */

    @Test
    fun a_segment_without_a_point_before_it_draws_nothing() {
        for (path in listOf("90 10 l", "1 2 3 4 5 6 c", "1 2 3 4 v", "1 2 3 4 y", "h", "h h 5 5 l")) for (paint in listOf("f", "S", "s", "b", "B*", "W n")) {
            val calls = TestPdf.calls(TestPdf.onePage("0 0 1 rg 60 60 30 30 re f 1 0 0 rg $path $paint"))
            val drawn = calls.filter { it is RecordingCanvas.Call.Fill || it is RecordingCanvas.Call.Stroke }
            assertEquals(1, drawn.size, "$path $paint")
        }
    }
}
