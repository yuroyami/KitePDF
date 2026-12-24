package io.github.yuroyami.kitepdf.xps

import io.github.yuroyami.kitepdf.core.KiteBookmark
import io.github.yuroyami.kitepdf.difftest.CanvasScenes
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The document of [XpsSample], in both flavours. */
class XpsSampleTest {
    private val folder = File("build/xps-export").apply { mkdirs() }

    @Test
    fun everything_that_was_written_is_read_again() {
        for (flavor in XpsFlavor.entries) {
            val bytes = XpsSample.build(flavor)
            File(folder, "sample.${flavor.extension}").writeBytes(bytes)
            assertContentEquals(bytes, XpsSample.build(flavor))
            val document = XpsDocument.open(bytes)
            document.pages.forEachIndexed { i, p -> ImageIO.write(CanvasScenes.drawn(p), "png", File(folder, "sample-$i.png")) }
            assertEquals(3, document.pageCount)
            assertEquals(flavor, document.flavor)
            assertEquals("Everything & more", document.metadata.title)
            assertEquals(listOf("Ada", "Lovelace, B."), document.metadata.authors)
            assertEquals("en-GB", document.metadata.language)
            assertEquals(1_700_000_000, document.properties.created)
            val text = document.pages[0].textContent().plainText
            for (part in listOf("AVAST To {braces} & <tags>", "{leading brace, ﬁne: é ü ß 😀", "Item 1", "r1 c1", "日")) assertContains(text, part)
            assertEquals(listOf("Front <page>", "Part without a target", "Last"), document.outline.map { it.title })
            assertEquals(listOf(0, 1, 2), document.outline.map { it.pageIndex })
            assertEquals(listOf("Title", "Picture"), document.outline[0].children.map { it.title })
            val links = document.pages[0].hyperlinks
            assertEquals("https://example.org/a%20b?q=%C3%A9&x=1", links[0].uri)
            assertEquals(listOf(null, KiteBookmark.Page(1), KiteBookmark.Page(1)), links.map { it.target })
            assertEquals(200.0, links[2].targetY!!, 0.01)
        }
    }

    @Test
    fun the_markup_is_valid_against_the_schemas() {
        assumeTrue("KITEPDF_XPS_SCHEMAS does not name the folder with the schemas of ECMA-388", XpsSchemas.isThere)
        for (flavor in XpsFlavor.entries) assertEquals(emptyList(), XpsSchemas.findings(XpsSample.build(flavor)))
    }
}
