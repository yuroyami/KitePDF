package io.github.yuroyami.kitepdf.svg

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitepdf.core.KiteRectangle
import io.github.yuroyami.kitepdf.core.compression.KiteGzip
import io.github.yuroyami.kitepdf.core.render.KiteRasterCanvas
import io.github.yuroyami.kitepdf.core.render.RgbColor
import io.github.yuroyami.kitepdf.core.xml.KiteXml
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An image that is changed keeps everything that nobody changed (#1376). */
class SvgEditorTest {

    private val red = SvgPaint.of(RgbColor(1.0, 0.0, 0.0))
    private val ns = "xmlns=\"http://www.w3.org/2000/svg\""

    private fun edit(svg: String) = SvgDocument.open(svg.encodeToByteArray()).edit()

    private fun SvgEditor.text(): String = save().decodeToString().also { assertEquals(emptyList(), KiteXml.wellFormednessErrors(it), it) }

    private fun pixels(svg: ByteArray): (Int, Int) -> Long {
        val page = SvgDocument.open(svg).pages.single()
        val width = page.displayWidth.toInt()
        val canvas = KiteRasterCanvas(width, page.displayHeight.toInt())
        page.renderTo(canvas, page.displayToDeviceBase())
        val raster = canvas.toRaster().pixels
        return { x, y -> raster[y * width + x].toLong() and 0xFFFFFFFF }
    }

    /** What real programs write: a comment, a DOCTYPE with entities, namespaces of their own, CDATA, and quotes and spaces of every kind. */
    private val illustrator = """
        <?xml version="1.0" encoding="utf-8"?>
        <!-- Generator: a drawing program  -->
        <!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd" [
        	<!ENTITY ns_svg "http://www.w3.org/2000/svg">
        	<!ENTITY ns_x "http://example.com/x/">
        ]>
        <svg version="1.1" xmlns="&ns_svg;" xmlns:x="&ns_x;" xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape"
        	 width='40px' height="40px" viewBox="0 0 40 40" style="enable-background:new 0 0 40 40;" x:odd = "a&#x9;b">
        <style type="text/css"><![CDATA[
        	.st0{fill:#0000FF;} .st1 > path {fill:lime}
        ]]></style>
        <x:pgf  id="keep"><x:deep a='"'>&amp;&#233;</x:deep></x:pgf>
        <g inkscape:label="Layer 1" id='layer'  ><rect   id="r" class="st0" width="20" height="20"/><path id="p"
           d="M20 20h20v20h-20z" />  </g>
        </svg>
        <!-- end -->
    """.trimIndent() + "\r\n"

    /** A title is a child like the others, so a rule that counts them would find another element (#1412). */
    @Test
    fun a_new_title_does_not_move_what_a_style_rule_counts() {
        fun edited(rule: String) = SvgDocument.open("<svg $ns width='20' height='10'><style>$rule{fill:#f00}</style><rect width='9' height='9'/></svg>".encodeToByteArray()).edit()
        for (rule in listOf("rect:nth-child(2)", "svg :first-child + rect", ":Nth-Child(2)", "* + *", "* ~ rect")) {
            val out = edited(rule).also { it.title = "T"; it.description = "D" }.save().decodeToString()
            assertTrue(out.indexOf("<rect") < out.indexOf("<title>T"), out)
            assertTrue(out.indexOf("<title>") in 0 until out.indexOf("<desc>D"), out)
        }
        val plain = edited("rect").also { it.title = "T" }.save().decodeToString()
        assertTrue(plain.indexOf("<title>") in 0 until plain.indexOf("<rect"), plain)
    }

    @Test
    fun without_a_change_every_byte_stays() {
        for (source in listOf(illustrator, "<svg><rect/></svg>", "\uFEFF<svg $ns>\r\n</svg>", "<svg:svg xmlns:svg='http://www.w3.org/2000/svg'/>\n\n")) {
            val editor = edit(source)
            editor.select("*").forEach { it.fillCheck() }
            assertContentEquals(source.encodeToByteArray(), editor.save())
        }
    }

    private fun SvgElement.fillCheck() { style("fill"); classes; title; text; transform }

    @Test
    fun a_change_of_one_attribute_changes_its_start_tag_only() {
        val editor = edit(illustrator)
        editor.byId("r")!!["width"] = "10"
        assertEquals(illustrator.replace("""class="st0" width="20"""", """class="st0" width="10""""), editor.text())
        editor.byId("layer")!!["inkscape:label"] = "Zwei & drei"
        assertEquals(illustrator.replace("""class="st0" width="20"""", """class="st0" width="10"""").replace("Layer 1", "Zwei &amp; drei"), editor.text())
    }

    @Test
    fun another_encoding_stays_until_something_changes_and_then_the_declaration_changes_too() {
        val text = "<?xml version='1.0' encoding='windows-1252'?><svg $ns width='9' height='9'><title>Caf\u00E9</title></svg>"
        val latin = ByteArray(text.length) { text[it].code.toByte() }
        val wide = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><svg $ns width='9' height='9'><title>Caf\u00E9 \u0416</title></svg>"
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + ByteArray(wide.length * 2) { (wide[it / 2].code shr (8 * (it % 2))).toByte() }
        for ((bytes, title) in listOf(latin to "Caf\u00E9", utf16 to "Caf\u00E9 \u0416")) {
            val editor = SvgDocument.open(bytes).edit()
            assertEquals(title, editor.title)
            assertContentEquals(bytes, editor.save())
            editor.root["width"] = "10"
            val changed = editor.text()
            assertTrue(title in changed && Regex("encoding=['\"]UTF-8['\"]", RegexOption.IGNORE_CASE).containsMatchIn(changed), changed)
        }
    }

    @Test
    fun a_compressed_file_opens_and_saves_both_ways() {
        val packed = KiteGzip.encode(illustrator.encodeToByteArray())
        val editor = SvgDocument.open(packed).edit()
        assertContentEquals(illustrator.encodeToByteArray(), editor.save())
        assertContentEquals(packed, editor.save(compress = true))
        editor.byId("r")!!.setFill(red)
        assertContentEquals(editor.save(), KiteGzip.decode(editor.save(compress = true), 1 shl 20))
        assertContentEquals(editor.save(), editor.save(), "saving twice gives the same")
    }

    @Test
    fun the_document_does_not_change_with_its_editor() {
        val document = SvgDocument.open(illustrator.encodeToByteArray())
        val editor = document.edit()
        editor.remove(editor.byId("r")!!)
        assertNull(editor.byId("r"))
        assertNotNull(document.edit().byId("r"))
    }

    @Test
    fun elements_go_in_at_each_place() {
        val editor = edit("<svg $ns>\n  <rect id=\"a\"/>\n  <rect id=\"b\"/>\n</svg>")
        editor.insertBefore(editor.byId("b")!!) { circle(1.0, 2.0, 3.0).id = "before"; circle(4.0, 5.0, 6.0) }
        editor.insertAfter(editor.byId("a")!!) { raw("<g id=\"after\"/>") }
        val added = editor.append { text("End", 1.0, 2.0, 3.0) }
        assertEquals("text", added.single().tag)
        assertEquals(
            "<svg $ns>\n  <rect id=\"a\"/>\n  <g id=\"after\"/>\n  <circle cx=\"1\" cy=\"2\" r=\"3\" id=\"before\"/>\n  <circle cx=\"4\" cy=\"5\" r=\"6\"/>\n  <rect id=\"b\"/>\n" +
                "  <text x=\"1\" y=\"2\" font-size=\"3\">End</text>\n</svg>",
            editor.text(),
        )
    }

    @Test
    fun definitions_go_into_defs_once_and_with_ids_that_are_free() {
        val editor = edit("<svg $ns><g id=\"kite-gradient1\"/></svg>")
        repeat(2) { editor.append { rect(0.0, 0.0, 9.0, 9.0, fill = linearGradient(0.0, 0.0, 9.0, 0.0) { stop(0.0, RgbColor.BLACK) }) } }
        val text = editor.text()
        assertEquals(1, Regex("<linearGradient").findAll(text).count(), text)
        assertEquals(2, Regex("url\\(#kite-gradient2\\)").findAll(text).count(), text)
        assertEquals(1, editor.byTag("defs").size)
        editor.remove(editor.byTag("linearGradient").single())
        editor.append { rect(0.0, 0.0, 9.0, 9.0, fill = linearGradient(0.0, 0.0, 9.0, 0.0) { stop(0.0, RgbColor.BLACK) }) }
        assertEquals(1, editor.byTag("linearGradient").size, "one that was taken out is made again")
    }

    @Test
    fun a_file_with_prefixed_names_gets_prefixed_elements() {
        val editor = edit("<s:svg xmlns:s=\"http://www.w3.org/2000/svg\" width=\"20\" height=\"20\"><s:g/></s:svg>")
        editor.append {
            group { rect(0.0, 0.0, 20.0, 20.0, fill = linearGradient(0.0, 0.0, 9.0, 0.0) { stop(0.0, RgbColor(1.0, 0.0, 0.0)) }).title = "t" }
        }
        val text = editor.text()
        assertFalse(Regex("<[a-zA-Z]+[ />]").containsMatchIn(text), text)
        assertEquals(0xFFFF0000, pixels(editor.save())(10, 10))
    }

    @Test
    fun elements_move_wrap_and_go_away() {
        val editor = edit("<svg $ns><g id=\"x\"><a id=\"a\"/><b id=\"b\"/><c id=\"c\"/></g><g id=\"y\"/></svg>")
        editor.move(editor.byId("c")!!, editor.byId("y")!!)
        editor.move(editor.byId("b")!!, editor.byId("x")!!, before = editor.byId("a"))
        assertEquals("b a", editor.select("#x > *").map { it.id }.joinToString(" "))
        assertEquals("y", editor.byId("c")!!.parent!!.id)
        val group = editor.wrap(listOf(editor.byId("a")!!, editor.byId("b")!!))
        group.transform = KiteMatrix.translation(3.0, 0.0)
        assertEquals("b a", group.elements.map { it.id }.joinToString(" "))
        editor.remove(editor.byId("y")!!)
        assertEquals("<svg $ns><g id=\"x\"><g transform=\"translate(3 0)\"><b id=\"b\"/><a id=\"a\"/></g></g></svg>", editor.text())
        assertFailsWith<IllegalArgumentException> { editor.move(editor.byId("x")!!, group) }
        assertFailsWith<IllegalArgumentException> { editor.remove(editor.root) }
        assertFailsWith<IllegalArgumentException> { editor.remove(edit("<svg><g/></svg>").byTag("g").single()) }
    }

    @Test
    fun a_copy_gets_ids_of_its_own_and_its_references_follow() {
        val editor = edit(
            "<svg $ns xmlns:xlink=\"http://www.w3.org/1999/xlink\"><path id=\"out\"/><g id=\"g\" aria-labelledby=\"t out\"><title id=\"t\">T</title><linearGradient id=\"p\"/>" +
                "<rect fill=\"url(#p)\" style=\"stroke:url('#p')\"/><use xlink:href=\"#out\"/><use href=\"#p\"/><animate begin=\"g.click+1s;out.end\"/></g></svg>",
        )
        val copy = editor.copy(editor.byId("g")!!)
        assertEquals("g-1", copy.id)
        assertEquals(
            "<g id=\"g-1\" aria-labelledby=\"t-1 out\"><title id=\"t-1\">T</title><linearGradient id=\"p-1\"/><rect fill=\"url(#p-1)\" style=\"stroke:url(&#39;#p-1&#39;)\"/>" +
                "<use xlink:href=\"#out\"/><use href=\"#p-1\"/><animate begin=\"g-1.click+1s;out.end\"/></g>",
            copy.xml.markup,
        )
        editor.text()
    }

    @Test
    fun a_style_is_read_and_set_where_it_stands() {
        val editor = edit("<svg $ns><path style=\"fill : #fff !important; stroke:url(a;b)\" stroke=\"red\" fill=\"blue\"/><path fill=\"blue\"/></svg>")
        val (a, b) = editor.byTag("path")
        assertEquals("#fff", a.style("fill"))
        assertEquals("url(a;b)", a.style("stroke"))
        assertEquals("blue", b.style("fill"))
        assertNull(b.style("stroke"))
        a.setFill(red)
        b.setFill(red)
        assertEquals("#f00", a.style("fill"))
        assertEquals("#f00", b["fill"])
        assertNull(b["style"])
        editor.text()
    }

    @Test
    fun the_size_changes_with_the_drawing_in_it() {
        val plain = edit("<svg $ns width=\"20\" height=\"10\"><rect width=\"20\" height=\"10\"/></svg>")
        plain.resize(40.0, 20.0)
        assertEquals("<svg $ns width=\"40\" height=\"20\" viewBox=\"0 0 20 10\"><rect width=\"20\" height=\"10\"/></svg>", plain.text())
        val mm = edit("<svg $ns width=\"40mm\" height=\"20mm\" viewBox=\"0 0 400 200\"/>")
        mm.crop(KiteRectangle(100.0, 50.0, 200.0, 150.0))
        assertEquals("<svg $ns width=\"10mm\" height=\"10mm\" viewBox=\"100 50 100 100\"/>", mm.text())
        val fluid = edit("<svg $ns width=\"100%\" viewBox=\"0 0 400 200\"/>")
        fluid.crop(KiteRectangle(0.0, 0.0, 200.0, 200.0))
        assertEquals("<svg $ns width=\"100%\" viewBox=\"0 0 200 200\"/>", fluid.text())
        // Every other unit shrinks with the box, one that only the page around the image knows among them.
        for (unit in listOf("em", "rem", "vw", "EM", "pt", "")) {
            val sized = edit("<svg $ns width=\"40$unit\" height=\"20$unit\" viewBox=\"0 0 400 200\"/>")
            sized.crop(KiteRectangle(100.0, 50.0, 200.0, 150.0))
            assertEquals("<svg $ns width=\"10$unit\" height=\"10$unit\" viewBox=\"100 50 100 100\"/>", sized.text())
        }
        assertFailsWith<IllegalArgumentException> { fluid.crop(KiteRectangle(0.0, 0.0, 0.0, 5.0)) }
        assertFailsWith<IllegalArgumentException> { fluid.resize(-1.0, 5.0) }
    }

    @Test
    fun a_crop_to_the_drawing_leaves_no_edge() {
        val editor = edit("<svg $ns width=\"200\" height=\"200\" viewBox=\"0 0 100 100\"><rect x=\"20\" y=\"30\" width=\"10\" height=\"20\"/><circle cx=\"50\" cy=\"40\" r=\"5\" opacity=\"0\"/></svg>")
        assertTrue(editor.cropToDrawing(margin = 1.0))
        val box = editor.viewBox!!
        for ((want, got) in listOf(19.0 to box.left, 29.0 to box.bottom, 31.0 to box.right, 51.0 to box.top)) assertTrue(abs(want - got) < 0.01, "$box")
        assertTrue(abs(editor.width - 24.0) < 0.05 && abs(editor.height - 44.0) < 0.05, "${editor.width} by ${editor.height}")
        assertFalse(edit("<svg $ns><g/></svg>").cropToDrawing())
    }

    @Test
    fun another_image_goes_in_without_a_clash() {
        val host = edit(
            "<svg $ns width=\"40\" height=\"20\"><style>.a{fill:#f00}</style><linearGradient id=\"g\"><stop stop-color=\"#f00\"/></linearGradient>" +
                "<rect class=\"a\" width=\"10\" height=\"20\"/><rect x=\"10\" width=\"10\" height=\"20\" fill=\"url(#g)\"/></svg>",
        )
        val guest = SvgDocument.open(
            ("<svg $ns viewBox=\"0 0 20 20\" width=\"20\" height=\"20\"><style>/* .a{} */ .a{fill:#00f} * , .b:not(.a) > .c {x:y} @media screen{path{fill:#0f0}} @font-face{font-family:x.a}</style>" +
                "<linearGradient id=\"g\"><stop stop-color=\"#00f\"/></linearGradient><rect class=\"a\" width=\"5\" height=\"20\"/><rect x=\"5\" width=\"5\" height=\"20\" fill=\"url(#g)\"/>" +
                "<path d=\"M10 0H20V20H10Z\"/></svg>").encodeToByteArray(),
        )
        val part = host.merge(guest, x = 20.0, y = 0.0, width = 20.0)
        assertEquals("svg", part.tag)
        val text = host.text()
        val sheet = part.elements.first { it.tag == "style" }.text
        assertEquals("/* .a{} */ .part1.a-1{fill:#00f} *.part1 , .b:not(.a-1) > .part1.c {x:y} @media screen{path.part1{fill:#0f0}} @font-face{font-family:x.a}", sheet)
        val at = pixels(host.save())
        assertEquals(listOf(0xFFFF0000, 0xFFFF0000, 0xFF0000FF, 0xFF0000FF), listOf(at(5, 10), at(15, 10), at(22, 10), at(27, 10)), text)
        val all = host.select("[id]").map { it.id }
        assertEquals(all.distinct(), all)
        host.merge(guest, x = 0.0, y = 0.0, height = 5.0)
        host.text()
        assertEquals(host.select("[id]").size, host.select("[id]").map { it.id }.toSet().size)
    }

    /** A rule for `:root` means the `<svg>` of its own file, which is not the root any more. */
    @Test
    fun the_root_of_another_image_keeps_its_rules() {
        val guest = SvgDocument.open(
            ("<svg $ns width=\"10\" height=\"10\"><style>:root{--x:1} :ROOT , svg:root > g{fill:#f00} rect:not(:root){stroke:none} a[href=':root'], .b:rootless{x:y}</style>" +
                "<g><rect width=\"5\" height=\"10\"/></g><rect x=\"5\" width=\"5\" height=\"10\"/></svg>").encodeToByteArray(),
        )
        val host = edit("<svg $ns width=\"20\" height=\"10\"><rect width=\"10\" height=\"10\"/></svg>")
        val part = host.merge(guest, x = 10.0)
        assertEquals(
            ".part1.root1{--x:1} .part1.root1 , svg.root1 > g.part1{fill:#f00} rect.part1:not(.root1){stroke:none} a.part1[href=':root'], .part1.b:rootless{x:y}",
            part.elements.first { it.tag == "style" }.text,
        )
        assertEquals(listOf(part), host.byClass("root1"))

        // Without a rule for any element, no other element needs a class. The reader knows such a rule, so the colour shows it.
        val alone = edit("<svg $ns width=\"20\" height=\"10\"><rect width=\"10\" height=\"10\"/></svg>")
        val only = alone.merge(SvgDocument.open("<svg $ns width=\"9\" height=\"9\"><style>:root{fill:#f00}</style><rect width=\"9\" height=\"9\"/></svg>".encodeToByteArray()), x = 10.0)
        assertEquals("root1" to emptyList(), only.classes.single() to only.elements.last().classes)
        val at = pixels(alone.save())
        assertEquals(listOf(0xFF000000, 0xFFFF0000), listOf(at(5, 5), at(15, 5)))
    }

    @Test
    fun a_class_that_a_rule_only_excludes_does_not_hold_it_back() {
        val host = edit("<svg $ns width=\"20\" height=\"10\"><rect width=\"10\" height=\"10\"/></svg>")
        val part = host.merge(SvgDocument.open("<svg $ns width=\"10\" height=\"10\"><style>rect:not(.a){fill:#f00}</style><rect width=\"10\" height=\"10\"/></svg>".encodeToByteArray()), x = 10.0)
        assertEquals("rect.part1:not(.a){fill:#f00}", part.elements.first().text)
        assertEquals(listOf("part1"), part.elements.last().classes)
    }

    /** `marker` is short for three properties and no attribute (SVG 2, 6.6 and 13.7.3). */
    @Test
    fun marks_replace_the_one_for_all_points_and_follow_a_new_id() {
        val mark = "<marker id=\"m\"><path d=\"M0 0H1V1Z\"/></marker>"
        val host = edit("<svg $ns>$mark<path d=\"M0 0H5\" style=\"marker:url(#m);fill:none\"/></svg>")
        val line = host.selectFirst("svg > path")!!
        host.merge(SvgDocument.open("<svg $ns><style>path{marker-mid:url(#m)}</style>$mark<path marker-end=\"url(#m)\" style=\"marker:url('#m')\" d=\"M0 0H5\"/></svg>".encodeToByteArray()))
        val theirs = host.select("svg svg > path").single()
        assertEquals("url(#m-1)" to "marker:url('#m-1')", theirs["marker-end"] to theirs["style"])
        assertTrue("marker-mid:url(#m-1)" in host.byTag("style").single().text)
        line.setMarkers()
        assertEquals("fill:none", line["style"])
        line.setStyle("marker", "url(#m)")
        assertEquals("fill:none;marker:url(#m)" to null, line["style"] to line["marker"])
    }

    @Test
    fun a_merge_renames_what_a_sheet_names_with_an_escape() {
        fun image(color: String) = "<svg $ns width=\"9\" height=\"9\"><style>#a\\.b,#\\31 {fill:$color}.\\32 c{stroke:$color}</style><g id=\"a.b\"/><g id=\"1\"/><g class=\"2c\"/></svg>"
        val host = edit(image("#f00"))
        val part = host.merge(SvgDocument.open(image("#00f").encodeToByteArray()), x = 9.0)
        val ids = part.xml.descendants().mapNotNull { it["id"] }.toList()
        assertEquals(listOf("a.b-1", "1-1"), ids)
        for (id in ids) assertTrue(id !in listOf("a.b", "1"), id)
        val css = part.xml.descendants().single { it.localName == "style" }.text
        assertEquals(".part1#a\\.b-1,#\\31 -1.part1{fill:#00f}.\\32 c-1.part1{stroke:#00f}", css)
        assertEquals(listOf("a.b", "1"), host.root.xml.descendants().mapNotNull { it["id"] }.take(2).toList())
    }

    @Test
    fun a_sheet_with_blocks_inside_blocks_without_end_merges() {
        val guest = "<svg $ns width=\"9\" height=\"9\"><style>${"@media all{".repeat(20_000)}.a{fill:#f00}</style><g class=\"a\"/></svg>"
        val host = edit("<svg $ns width=\"9\" height=\"9\"><g class=\"a\"/></svg>")
        host.merge(SvgDocument.open(guest.encodeToByteArray()), x = 9.0)
        assertTrue(host.text().endsWith("</svg>"))
    }

    @Test
    fun an_image_without_a_namespace_opens_edits_and_merges() {
        val editor = edit("<svg width=\"9\" height=\"9\"><rect width=\"9\" height=\"9\"/></svg>")
        editor.byTag("rect").single().setFill(red)
        assertEquals("<svg width=\"9\" height=\"9\"><rect width=\"9\" height=\"9\" fill=\"#f00\"/></svg>", editor.text())
        val host = edit("<svg $ns width=\"9\" height=\"9\"/>")
        host.merge(SvgDocument.open(editor.save()))
        assertEquals(0xFFFF0000, pixels(host.save())(4, 4))
    }

    @Test
    fun the_metadata_of_inkscape_is_read_and_only_what_changes_is_written() {
        val source = """
            <svg $ns xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns:cc="http://creativecommons.org/ns#" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <title id="t">Old</title>
              <metadata>
                <rdf:RDF>
                  <cc:Work rdf:about="">
                    <dc:title>Old</dc:title>
                    <dc:creator><cc:Agent><dc:title>Ann</dc:title></cc:Agent></dc:creator>
                    <dc:subject><rdf:Bag><rdf:li>one</rdf:li></rdf:Bag></dc:subject>
                    <cc:license rdf:resource="http://example.com/l"/>
                  </cc:Work>
                </rdf:RDF>
              </metadata>
            </svg>
        """.trimIndent()
        val editor = edit(source)
        val read = editor.metadata()
        assertEquals(listOf("Old", "Ann"), listOf(read.title, read.creator))
        assertEquals(listOf("one"), read.keywords)
        assertEquals(source, editor.text())
        editor.metadata { title = "New"; creator = "Bo" }
        assertEquals(source.replace("Old", "New").replace("Ann", "Bo"), editor.text())
        editor.metadata { date = "2026"; keywords = emptyList(); creator = null }
        val again = SvgDocument.open(editor.save()).edit().metadata()
        assertEquals(listOf("New", null, "2026"), listOf(again.title, again.creator, again.date))
        assertEquals(emptyList(), again.keywords)
        assertTrue("cc:license" in editor.text())
        val bare = edit("<svg $ns><g/></svg>")
        bare.title = "One"
        bare.description = "Two"
        assertEquals("<svg $ns><title>One</title><desc>Two</desc><g/></svg>", bare.text())
        bare.title = null
        assertEquals("<svg $ns><desc>Two</desc><g/></svg>", bare.text())
    }

    @Test
    fun a_style_sheet_goes_after_those_that_are_there() {
        val editor = edit("<svg $ns><title>T</title><g/></svg>")
        editor.addStyle("g{}")
        editor.addStyle("path{}")
        assertEquals("<svg $ns><title>T</title><style>g{}</style><style>path{}</style><g/></svg>", editor.text())
    }
}
