package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import io.github.yuroyami.kitepdf.compose.EdtImageComposeScene as ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import io.github.yuroyami.kitepdf.PdfAction
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.PdfFormState
import io.github.yuroyami.kitepdf.PdfScriptHandler
import io.github.yuroyami.kitepdf.cbz.CbzDocument
import io.github.yuroyami.kitepdf.core.KiteDocument
import io.github.yuroyami.kitepdf.difftest.Oracles
import io.github.yuroyami.kitepdf.difftest.orSkip
import io.github.yuroyami.kitepdf.svg.SvgDocument
import io.github.yuroyami.kitepdf.xps.XpsBlock
import io.github.yuroyami.kitepdf.xps.XpsBuilder
import io.github.yuroyami.kitepdf.xps.XpsDocument
import io.github.yuroyami.kitepdf.xps.XpsLink
import io.github.yuroyami.kitepdf.xps.XpsOutlineItem
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A screen reader finds a page's text, its links and its form fields, each with a name and a
 * role at its place, and a link or a field node acts as a tap on it does (#427).
 */
class PageSemanticsSceneTest {

    /** A 200 x 300 page: a line of text, a web link over its own words, a text field and a check box. */
    private fun pdf(): PdfDocument {
        val sb = StringBuilder("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        fun add(body: String) {
            offsets.add(sb.length)
            sb.append("${offsets.size} 0 obj\n$body\nendobj\n")
        }
        val content = "BT /F1 18 Tf 20 260 Td (Opening words) Tj ET BT /F1 12 Tf 20 200 Td (Visit site) Tj ET"
        add("<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [6 0 R 7 0 R] >> >>")
        add("<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 200 300] >>")
        add("<< /Type /Page /Parent 2 0 R /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R /Annots [8 0 R 6 0 R 7 0 R] >>")
        add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        add("<< /Length ${content.length} >>\nstream\n$content\nendstream")
        add("<< /Type /Annot /Subtype /Widget /FT /Tx /T (email) /TU (Email address) /V () /Rect [20 120 180 145] /DA (/Helv 12 Tf 0 g) >>")
        add(
            "<< /Type /Annot /Subtype /Widget /FT /Btn /T (agree) /TU (I agree) /V /Off /AS /Off /Rect [20 80 40 100] " +
                "/AP << /N << /Yes 9 0 R /Off 10 0 R >> >> >>",
        )
        add("<< /Type /Annot /Subtype /Link /Rect [18 195 90 215] /A << /S /URI /URI (https://example.com/site) >> >>")
        add("<< /Type /XObject /Subtype /Form /BBox [0 0 20 20] /Length 16 >>\nstream\n0 g 4 4 12 12 re f\nendstream")
        add("<< /Type /XObject /Subtype /Form /BBox [0 0 20 20] /Length 0 >>\nstream\n\nendstream")
        val xref = sb.length
        sb.append("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) sb.append("${offset.toString().padStart(10, '0')} 00000 n \n")
        sb.append("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return PdfDocument.open(sb.toString().encodeToByteArray())
    }

    /** Keeps every key, as a field with no keystroke script does. */
    private class Scripts(document: PdfDocument) : PdfScriptHandler {
        override val formState: PdfFormState = PdfFormState(document)
        override suspend fun keystroke(fieldName: String, change: String, selectionStart: Int, selectionEnd: Int): String = change
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = onTestUiThread {
        val out = ArrayList<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            out += node
            node.children.forEach(::walk)
        }
        scene.semanticsOwners.forEach { walk(it.unmergedRootSemanticsNode) }
        return@onTestUiThread out
    }

    private fun described(scene: ImageComposeScene, name: String): SemanticsNode? =
        nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { d -> d == name } }

    private fun texted(scene: ImageComposeScene, words: String): SemanticsNode? =
        nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == words } }

    @Test
    fun a_page_gives_its_text_links_and_fields_with_names_roles_and_actions() {
        for (render in listOf(KiteRenderSpec.Rasterized(), KiteRenderSpec.Vectorized())) {
            val doc = pdf()
            val scripts = Scripts(doc)
            val state = KiteDocViewState(doc)
            val tapped = ArrayList<KiteLinkAction>()
            ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
                KiteDocView(
                    state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), renderSpec = render,
                    scripts = scripts, onLinkTap = { tapped += it; true },
                )
            }.use { scene ->
                val driver = SceneTestDriver(scene)
                driver.pumpUntilState { texted(scene, "Opening words") != null }
                val text = texted(scene, "Opening words")!!
                // The node sits over its words, near the top of the page.
                assertTrue(
                    text.boundsInRoot.top < 60f && text.boundsInRoot.height in 5f..40f && text.boundsInRoot.left in 10f..30f,
                    "$render: the text node is at ${text.boundsInRoot}",
                )

                val link = assertNotNull(described(scene, "Visit site"), "$render: no node names the link")
                assertEquals(Role.Button, link.config.getOrNull(SemanticsProperties.Role))
                onTestUiThread { link.config[SemanticsActions.OnClick].action!!.invoke() }
                driver.pumpUntilState { tapped.isNotEmpty() }
                assertEquals("https://example.com/site", ((tapped.single() as KiteLinkAction.Pdf).action as PdfAction.Uri).uri)

                val email = assertNotNull(described(scene, "Email address"), "$render: no node names the text field")
                onTestUiThread { email.config[SemanticsActions.OnClick].action!!.invoke() }
                driver.pumpUntilState { state.focusedField == "email" }

                val agree = assertNotNull(described(scene, "I agree"), "$render: no node names the check box")
                assertEquals(Role.Checkbox, agree.config.getOrNull(SemanticsProperties.Role))
                assertEquals(ToggleableState.Off, agree.config.getOrNull(SemanticsProperties.ToggleableState))
                onTestUiThread { agree.config[SemanticsActions.OnClick].action!!.invoke() }
                driver.pumpUntilState {
                    described(scene, "I agree")?.config?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
                }
            }
        }
    }

    private fun heard(document: KiteDocument, strings: KiteViewerStrings = KiteViewerStrings(), last: ImageComposeScene.() -> SemanticsNode?, check: ImageComposeScene.() -> Unit) {
        val state = KiteDocViewState(document)
        ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
            CompositionLocalProvider(LocalKiteViewerStrings provides strings) {
                KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged())
            }
        }.use { scene ->
            SceneTestDriver(scene).pumpUntilState { scene.last() != null }
            scene.check()
        }
    }

    private fun SemanticsNode?.isPicture() = assertEquals(Role.Image, assertNotNull(this).config.getOrNull(SemanticsProperties.Role))

    /** XPS, SVG and comics give a screen reader their pictures and their text as well (#1390). */
    @Test
    fun a_page_of_every_format_gives_its_pictures_and_its_text() {
        val font = Oracles.font("DejaVuSans.ttf", "DroidSansFallbackFull.ttf").orSkip("A font").readBytes()
        val pixel = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(20, 30, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val xps = XpsBuilder().page(200.0, 300.0) {
            block(XpsBlock.Paragraph) { text("Chapter", 20.0, 40.0, font(font), 14.0, name = "Top") }
            block(XpsBlock.Figure) { image(pixel, 20.0, 100.0, 60.0, 60.0, "A kite.", longDescription = "It is red.") }
        }.outline(listOf(XpsOutlineItem("Chapter", XpsLink.Name("Top")))).build()
        heard(XpsDocument.open(xps), last = { texted(this, "Chapter") }) {
            assertTrue(texted(this, "Chapter")!!.config.contains(SemanticsProperties.Heading))
            // The name ends with a full stop already.
            described(this, "A kite. It is red.").isPicture()
        }

        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="300"><g><title>Sun</title><desc>It rises.</desc><circle cx="50" cy="50" r="20"/></g><text x="20" y="200">Morning</text></svg>"""
        heard(SvgDocument.open(svg.encodeToByteArray()), last = { texted(this, "Morning") }) {
            val sun = described(this, "Sun. It rises.")
            sun.isPicture()
            assertTrue(sun!!.boundsInRoot.width < 100f, "the picture is at ${sun.boundsInRoot}")
        }

        fun comic(info: String?) = CbzDocument.open(
            ByteArrayOutputStream().also { bytes ->
                ZipOutputStream(bytes).use { zip ->
                    for ((name, data) in listOfNotNull("1.png" to pixel, info?.let { "ComicInfo.xml" to it.encodeToByteArray() })) { zip.putNextEntry(ZipEntry(name)); zip.write(data) }
                }
            }.toByteArray(),
        )
        heard(comic("""<ComicInfo><Pages><Page Image="0" Bookmark="The start"/></Pages></ComicInfo>"""), last = { described(this, "The start") }) { described(this, "The start").isPicture() }
        // A picture that nobody named still says that it is there, in the words of the host.
        heard(comic(null), last = { described(this, "Image") }) { described(this, "Image").isPicture() }
        heard(comic(null), KiteViewerStrings(image = "Bild"), last = { described(this, "Bild") }) { described(this, "Bild").isPicture() }
    }

    /** A form that changes at frame rate rebuilds the field nodes a few times, and the text and link nodes not at all (#666). */
    @Test
    fun a_form_that_keeps_changing_rebuilds_only_its_field_nodes_and_seldom() {
        val doc = pdf()
        val scripts = Scripts(doc)
        val state = KiteDocViewState(doc)
        ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), scripts = scripts)
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntilState { described(scene, "Email address") != null && texted(scene, "Opening words") != null }
            val content = state.accessNodeBuilds
            val fields = state.widgetNodeBuilds
            // Twenty changes, one every 50 ms, as a script timer would make them.
            repeat(20) { i ->
                onTestUiThread { scripts.formState.setValue("email", "a$i@example.com") }
                driver.pumpFrames(1)
                Thread.sleep(50)
            }
            driver.pumpUntilState {
                described(scene, "Email address")?.config?.getOrNull(SemanticsProperties.StateDescription) == "a19@example.com"
            }
            assertEquals(content, state.accessNodeBuilds, "the text and link nodes were built again for a form change")
            val rebuilt = state.widgetNodeBuilds - fields
            assertTrue(rebuilt in 1..8, "the field nodes were built $rebuilt times for 20 changes in a second")
        }
    }

    /** A read-only field is a disabled node with no click, and a field a script makes writable again takes clicks (#671). */
    @Test
    fun a_read_only_field_is_disabled_and_has_no_click() {
        val doc = pdf()
        val scripts = Scripts(doc)
        val state = KiteDocViewState(doc)
        ImageComposeScene(width = 200, height = 300, density = Density(1f)) {
            KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = KiteDocLayout.Paged(), scripts = scripts)
        }.use { scene ->
            val driver = SceneTestDriver(scene)
            driver.pumpUntilState { described(scene, "Email address") != null }
            fun locked(name: String) = described(scene, name)?.config?.let { it.contains(SemanticsProperties.Disabled) && !it.contains(SemanticsActions.OnClick) } == true
            onTestUiThread {
                scripts.formState.setReadOnly("email", true)
                scripts.formState.setReadOnly("agree", true)
            }
            driver.pumpUntilState { locked("Email address") && locked("I agree") }
            onTestUiThread { scripts.formState.setReadOnly("email", false) }
            driver.pumpUntilState { described(scene, "Email address")?.config?.contains(SemanticsActions.OnClick) == true }
            assertTrue(locked("I agree"))
        }
    }
}
