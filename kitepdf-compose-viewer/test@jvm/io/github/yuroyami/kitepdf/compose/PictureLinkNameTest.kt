package io.github.yuroyami.kitepdf.compose

import io.github.yuroyami.kitepdf.epub.EpubDocument
import kotlin.test.Test
import kotlin.test.assertEquals

/** A link that is only a picture is named by the picture's alternative text (#1206). */
class PictureLinkNameTest {

    @Test
    fun theAltOfThePictureNamesItsLink() {
        val svg = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='90' height='60'/%3E"
        val doc = EpubDocument.openHtml(
            """<p><a href="http://e.com/one"><img alt="A door" src="$svg"/></a></p><p><a href="http://e.com/two"><img alt="" src="$svg"/></a></p><p><a href="http://e.com/three">words</a></p>""".encodeToByteArray(),
        )
        val links = contentNodes(doc.pages[0], KiteViewerStrings()).filter { it.kind == AccessKind.LINK }
        assertEquals(listOf("A door", "http://e.com/two", "words"), links.map { it.label })
    }
}
