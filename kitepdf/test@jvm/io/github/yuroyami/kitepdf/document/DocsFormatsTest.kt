package io.github.yuroyami.kitepdf.document

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The guide pages name every format of [KiteDocFormat]. A new format once left the sample of the
 * loading page without a branch, so it no longer compiled (#1046), and the About page without its
 * name (#1240).
 */
class DocsFormatsTest {

    private val docs: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs") }.first { File(it, "loading.md").isFile }

    @Test
    fun the_sample_of_the_loading_page_has_a_branch_for_each_format() {
        val sample = File(docs, "loading.md").readText().substringAfter("when (KiteDoc.formatOf(bytes)) {").substringBefore("\n}")
        val branches = Regex("""KiteDocFormat\.(\w+) ->""").findAll(sample).map { it.groupValues[1] }.toList()
        assertEquals(KiteDocFormat.entries.map { it.name }.sorted(), branches.sorted())
        assertEquals(true, "null ->" in sample)
    }

    @Test
    fun the_table_of_the_loading_page_has_a_row_for_each_format_that_is_detected() {
        val table = File(docs, "loading.md").readText().substringAfter("| Format | KitePDF detects it when |").substringBefore("\n\n")
        val rows = table.lines().drop(2).map { it.removePrefix("| ").substringBefore(" ").lowercase() }
        // Plain text has no signature, and the page says so under the table.
        val expected = KiteDocFormat.entries.filter { it != KiteDocFormat.Text }.map { it.name.lowercase() }
        assertEquals(expected.sorted(), rows.filter { it.isNotEmpty() }.sorted())
    }

    @Test
    fun the_about_page_names_each_format() {
        val row = File(docs, "about.md").readLines().single { it.startsWith("| Formats |") }.lowercase()
        assertEquals(emptyList(), KiteDocFormat.entries.map { it.name.lowercase() }.filter { it !in row })
    }
}
