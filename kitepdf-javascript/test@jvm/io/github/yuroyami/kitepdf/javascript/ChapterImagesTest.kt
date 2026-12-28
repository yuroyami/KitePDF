package io.github.yuroyami.kitepdf.javascript

import io.github.yuroyami.kitepdf.core.render.KiteImageData
import io.github.yuroyami.kitepdf.epub.EpubDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestResult

/** The canvas images of a chapter go with the tree that shows them. */
class ChapterImagesTest {

    /** The hrefs of the canvas images that [book] holds, which no public call tells. */
    private fun imagesOf(book: EpubDocument): Set<String> {
        fun field(of: Any, name: String): Any = of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)
        @Suppress("UNCHECKED_CAST")
        return (field(field(field(book, "parsed"), "canvasImages"), "images") as Map<String, KiteImageData>).keys.toSet()
    }

    private fun book(count: Int) = ScriptBooks.book(
        items = (0 until count).map { ScriptBooks.Item("c$it.xhtml", "application/xhtml+xml", properties = "scripted", spine = true) },
        files = (0 until count).associate {
            "c$it.xhtml" to ScriptBooks.xhtml(
                body = "<canvas id=\"c\" width=\"400\" height=\"300\"></canvas><script><![CDATA[var x = document.getElementById('c').getContext('2d'); " +
                    "x.fillStyle = '#c80000'; x.fillRect(0, 0, 400, 300); x.putImageData(x.getImageData(0, 0, 400, 300), 0, 0);]]></script>",
            )
        },
    )

    @Test
    fun paging_back_and_forth_holds_one_image_for_each_chapter(): TestResult = scriptTest {
        // More chapters than a runner keeps open, so each one closes and opens again.
        val count = 12
        // With the limit of the policy, and without any.
        for (policy in listOf(patient, EpubScriptPolicy(budgetMillis = patient.budgetMillis, documentMemoryLimitBytes = 0))) {
            val book = book(count)
            EpubScriptRunner(book, policy).use { runner ->
                for (chapter in List(3) { (0 until count) + (count - 2 downTo 1) }.flatten()) {
                    runner.chapterOpened(chapter)
                    assertTrue(imagesOf(book).size <= count, "${imagesOf(book)}")
                }
                assertEquals(emptyList(), runner.failures.map { it.message })
            }
            assertEquals(count, imagesOf(book).size, "each chapter still shows its own")
        }
    }

    /** Two runners over one book: the tree of one takes the place of the other's, and the images follow. */
    @Test
    fun the_images_of_a_replaced_tree_go(): TestResult = scriptTest {
        val book = book(1)
        repeat(4) {
            val first = EpubScriptRunner(book, patient)
            val second = EpubScriptRunner(book, patient)
            first.chapterOpened(0)
            second.chapterOpened(0)
            second.close()
            first.close()
            assertEquals(1, imagesOf(book).size, "round $it")
        }
    }
}
