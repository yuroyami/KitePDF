package io.github.yuroyami.kitepdf

import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [PdfPage.images] finds the images of the corpus files that Poppler's `pdfimages -list` finds (#1241). */
class PageImagesPopplerTest {

    @Test
    fun the_corpus_images_agree_with_pdfimages() {
        val tool = listOf("/opt/homebrew/bin/pdfimages", "/usr/local/bin/pdfimages", "/usr/bin/pdfimages").map(::File).firstOrNull { it.canExecute() }
        assumeTrue("Poppler's pdfimages is not installed", tool != null)
        val files = listOf("corpus/pdf", "../corpus/pdf").map(::File).firstOrNull { it.isDirectory }?.listFiles { f -> f.extension == "pdf" && f.length() < 8_000_000 }?.sorted().orEmpty()
        assumeTrue("the corpus is not here", files.isNotEmpty())
        val wrong = ArrayList<String>()
        var compared = 0
        for (file in files) {
            val document = runCatching { PdfDocument.open(file.readBytes()) }.getOrNull() ?: continue
            val process = ProcessBuilder(tool!!.path, "-list", "-l", "$PAGES", file.path).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val rows = process.inputStream.readBytes().decodeToString().lines().drop(2).map { it.trim().split(Regex("\\s+")) }
            process.waitFor(60, TimeUnit.SECONDS)
            val theirs = rows.filter { it.size > 10 && it[2] in setOf("image", "stencil") }.groupBy({ it[0].toInt() }) { "${it[2]} ${it[3]}x${it[4]}" }
            for (page in document.pages.take(PAGES)) {
                // Poppler lists what the annotations and the tiling patterns draw too.
                if (page.annotations.isNotEmpty() || page.resources?.getDict("Pattern", document) != null) continue
                val ours = page.images().map { "${if (it.isStencil) "stencil" else "image"} ${it.width}x${it.height}" }
                val expected = theirs[page.index + 1].orEmpty()
                compared += expected.size
                if (ours.sorted() != expected.sorted()) wrong += "${file.name} page ${page.index + 1}: ${ours.size} $ours and ${expected.size} $expected"
            }
        }
        assertEquals("", wrong.joinToString("\n") { it.take(400) })
        assertTrue(compared > 20, "$compared images compared")
    }

    private companion object {
        const val PAGES = 10
    }
}
