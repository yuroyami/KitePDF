package io.github.yuroyami.kitepdf.writer

import io.github.yuroyami.kitepdf.core.parser.PdfDictionary
import io.github.yuroyami.kitepdf.core.parser.PdfName
import io.github.yuroyami.kitepdf.core.parser.PdfObject
import io.github.yuroyami.kitepdf.core.parser.PdfReal
import io.github.yuroyami.kitepdf.core.parser.PdfReference

/** What the stamps of one [PdfEditor] share: an image, an embedded font or a drawing on many pages is in the file once. */
internal class StampParts(private val editor: PdfEditor) {

    private val alloc: () -> Long = { editor.allocateReference().objectNumber }
    private val emit: (Long, PdfObject) -> Unit = { number, value -> editor.updateObject(PdfReference(number, 0), value) }

    val pool: DrawingPool = DrawingPool(alloc, emit)
    val drawings: PlacedDrawings = PlacedDrawings(pool)

    private class Embedded {
        val usage = EmbeddedFontUsage()
        val numbers = ArrayList<Long>()
        var top: Long? = null
        var written = -1
    }

    private val images = HashMap<PdfImage, PdfReference>()
    private val fonts = LinkedHashMap<EmbeddedFont, Embedded>()

    private val profiles = ImageObjects.Profiles()
    fun image(image: PdfImage): PdfReference = images.getOrPut(image) { PdfReference(ImageObjects.write(image, profiles, alloc, emit), 0) }

    fun usage(font: EmbeddedFont): EmbeddedFontUsage = fonts.getOrPut(font) { Embedded() }.usage

    /**
     * [font] as it stands with every glyph that the stamps used up to now. A later stamp that uses
     * more of them writes the same objects again, so the pages before it keep their font.
     */
    fun font(font: EmbeddedFont): PdfReference {
        val embedded = fonts.getValue(font)
        val used = embedded.usage.usedGids.size + embedded.usage.gidToUnicode.size
        if (used != embedded.written) {
            var next = 0
            embedded.top = FontEmbedder.embed(font, embedded.usage, {
                if (next == embedded.numbers.size) embedded.numbers += alloc()
                embedded.numbers[next++]
            }, emit = emit)
            embedded.written = used
        }
        return PdfReference(embedded.top!!, 0)
    }
}

/** The resources that one stamp adds to a page, under names that the page does not use yet. */
internal class StampResources(private val parts: StampParts, private val pageResources: (category: String) -> PdfDictionary?) {

    private val taken = HashMap<String, HashSet<String>>()

    private fun fresh(category: String, prefix: String): String {
        val used = taken.getOrPut(category) { HashSet(pageResources(category)?.keys ?: emptySet()) }
        var i = 1
        while ("$prefix$i" in used) i++
        return "$prefix$i".also { used += it }
    }

    val fonts: LinkedHashMap<StandardFont, String> = LinkedHashMap()
    private val embedded = LinkedHashMap<EmbeddedFont, String>()
    private val images = LinkedHashMap<PdfImage, String>()
    private val states = LinkedHashMap<Pair<Double, Double>, String>()
    private val drawings = NamedDrawings(parts.drawings) { fresh("XObject", "KX") }

    fun content(): ContentStreamBuilder = ContentStreamBuilder(
        fontResolver = { font -> fonts.getOrPut(font) { fresh("Font", "KF") } },
        imageResolver = { image -> images.getOrPut(image) { fresh("XObject", "KX") } },
        embeddedResolver = { font -> EmbeddedBinding(embedded.getOrPut(font) { fresh("Font", "KF") }, font, parts.usage(font)) },
        alphaResolver = { fill, stroke -> states.getOrPut(fill to stroke) { fresh("ExtGState", "KG") } },
        drawings = drawings,
    )

    /** The entries that go into the resources of the page, by category. The fonts of [fonts] are the editor's. */
    fun entries(): Map<String, Map<String, PdfObject>> {
        parts.pool.fonts.finish()
        val all = LinkedHashMap<String, Map<String, PdfObject>>()
        if (embedded.isNotEmpty()) all["Font"] = embedded.entries.associateTo(LinkedHashMap()) { (font, name) -> name to parts.font(font) }
        val forms = LinkedHashMap<String, PdfObject>()
        for ((image, name) in images) forms[name] = parts.image(image)
        for ((form, name) in drawings.names) forms[name] = form
        if (forms.isNotEmpty()) all["XObject"] = forms
        if (states.isNotEmpty()) all["ExtGState"] = states.entries.associateTo(LinkedHashMap()) { (alpha, name) -> name to alphaState(alpha.first, alpha.second) }
        return all
    }
}

/** The graphics state of [ContentStreamBuilder.setAlpha] (ISO 32000-1, 11.6.4.4). */
internal fun alphaState(fill: Double, stroke: Double): PdfDictionary =
    PdfDictionary(linkedMapOf("Type" to PdfName("ExtGState"), "ca" to PdfReal(fill), "CA" to PdfReal(stroke)))
